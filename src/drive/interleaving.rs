//! What threads do with one another, in the order of the steps: the locks that they acquire and release, the waits and parks that end,
//! the threads that they start, and the accesses to the places that somebody asks for. All the rest of a run is left out.
//!
//! The accesses come from the [`super::AccessLog`], and as with that the history is done again for it.

use super::differs::shown_value;
use super::ledgers::{ByHand, Origin};
use super::point::touched;
use super::{LoggedAccess, Who};
use crate::guest::{Answer, Request};
use crate::world::World;

/// Of one step.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Event {
    pub step: u64,
    /// None: whoever drives the world did it between two steps. Then `step` is the one before.
    pub who: Option<Who>,
    pub name: String,
    pub location: String,
    /// `load`, `store`, `swap`, `lock`, `try-lock`, `unlock`, `wait`, `wake`, `relock`, `notify`, `notify-all`, `park`, `unpark`,
    /// `interrupt`, `start`, `exit`, or `change`.
    pub does: &'static str,
    /// The place, the lock, or the other thread.
    pub subject: Option<String>,
    pub loaded: Option<String>,
    pub stored: Option<String>,
    pub is_stale: bool,
}

const OF_THE_JVM: &str = "the JVM's ";

/// Its methods for `notify` and `notifyAll`.
const NOTIFIES: &str = "the JVM's notice";

const NOTIFIES_ALL: &str = "the JVM's notice to all";

const INITIALIZATION: &str = "'s initialization";

/// What a run has noted so far, but for the accesses.
#[derive(Clone, Debug, Default)]
pub struct Interleaving {
    all: Vec<Event>,
}

impl World {
    /// From now on what threads do with one another is noted. The world takes the same steps, more slowly.
    pub(crate) fn log_interleaving(&mut self) {
        self.outside.notes.order = Some(Box::default());
    }

    /// Those and the accesses, in order.
    pub(crate) fn interleaving(&self) -> Vec<Event> {
        let mut all = self.outside.notes.order.as_ref().map_or(vec![], |o| o.all.clone());
        all.extend(self.logged_accesses().iter().map(of_access));
        // What was changed by hand comes after the step that it was done behind.
        all.sort_by_key(|e| (e.step, e.who.is_none()));
        all
    }

    /// A value that was put into memory by hand.
    pub(super) fn notes_change_in_order(&mut self, c: &ByHand) {
        if self.outside.notes.order.is_none() || c.is_object {
            return;
        }
        let Some((view, process)) = self.views(c.of, c.at).zip(self.process_of(c.of)) else { return };
        let event = Event {
            step: c.steps,
            who: None,
            name: String::new(),
            location: String::new(),
            does: "change",
            stored: Some(shown_value(process, &view.in_memory)),
            subject: Some(view.name),
            loaded: None,
            is_stale: false,
        };
        self.outside.notes.order.as_mut().expect("it is there").all.push(event);
    }

    pub(super) fn sees_order(&self, who: Who, r: &Request) -> Option<Event> {
        self.outside.notes.order.as_ref()?;
        let process = self.process_of((who.0, who.1))?;
        let other = |t: u32| {
            let other = (who.0, who.1, t);
            self.thread_name(other).or_else(|| Some(format!("{}/{}/{t}", who.0, who.1)))
        };
        let (does, subject) = match r {
            // Its own steps are the JVM's.
            Request::Lock(_)
            | Request::TryLock(..)
            | Request::Unlock(..)
            | Request::Wait { .. }
            | Request::Woken { .. } => {
                let (does, at) = touched(r)?;
                let does = match does {
                    "try lock" => "try-lock",
                    "woken" => "wake",
                    does => does,
                };
                (does, Some(process.place(at)))
            }
            Request::Again(at) | Request::TryAgain { at, .. } => ("relock", Some(process.place(*at))),
            Request::Notify { at, all } => (if *all { "notify-all" } else { "notify" }, Some(process.place(*at))),
            Request::Park(_) => ("park", None),
            Request::Unpark(t) => ("unpark", other(*t)),
            Request::Interrupt(t) => ("interrupt", other(*t)),
            Request::Spawn(_) => ("start", None),
            Request::Exit => ("exit", None),
            _ => return None,
        };
        // `notifyAll` is the JVM's own method, with a step for each thread that it wakes.
        let within = process.accesses_in(who.2).map_or("", |at| process.method_name(at.0));
        let notifies = within.starts_with(NOTIFIES);
        let (does, own) = match does {
            "notify" if within == NOTIFIES_ALL => ("notify-all", process.own_below(who.2, 1)),
            _ if notifies => (does, process.own_below(who.2, 1)),
            _ => (does, process.stands_in_own(who.2)),
        };
        // So are the locks of a class's initialization, and that of a thread that ends.
        if !notifies && within.starts_with(OF_THE_JVM) || subject.as_ref().is_some_and(|s| s.ends_with(INITIALIZATION))
        {
            return None;
        }
        // Who ends wakes those who wait for that.
        let own = own.filter(|at| !process.method_name(at.0).starts_with(OF_THE_JVM));
        // The JDK's own threads, and what the JVM does before the program begins or to make a class ready.
        if !matches!(r, Request::Exit) && (own.is_none() || process.prepares_classes(who.2)) {
            return None;
        }
        let origin = Origin {
            who,
            step: self.outside.steps + 1,
            place: if notifies { own } else { process.accesses_in(who.2) },
            thread: process.thread_object(who.2),
        };
        Some(Event {
            step: origin.step,
            who: Some(who),
            name: self.name_then(origin).unwrap_or_default(),
            location: self.location_shown((who.0, who.1), origin.place, own),
            does,
            subject,
            loaded: None,
            stored: None,
            is_stale: false,
        })
    }

    pub(super) fn notes_order(&mut self, mut event: Event, answer: &Answer) {
        match (event.does, answer) {
            (_, Answer::Asleep | Answer::Error(_)) => return,
            ("try-lock", Answer::Word(1)) => event.does = "lock",
            // It goes into the queue of those that wait for the lock.
            ("relock", Answer::Word(0)) => return,
            ("start", Answer::Word(t)) => {
                let (m, p, _) = event.who.expect("a thread's");
                let new = (m, p, *t as u32);
                event.subject = self.thread_name(new).or_else(|| Some(format!("{m}/{p}/{t}")));
            }
            _ => {}
        }
        if let Some(order) = &mut self.outside.notes.order {
            let last = order.all.iter().rev().find(|e| e.who == event.who);
            let is_same =
                |e: &Event| (e.does, &e.subject, &e.location) == (event.does, &event.subject, &event.location);
            if event.does == "notify-all" && last.is_some_and(is_same) {
                return;
            }
            order.all.push(event);
        }
    }
}

fn of_access(l: &LoggedAccess) -> Event {
    Event {
        step: l.origin.step,
        who: Some(l.origin.who),
        name: l.name.clone(),
        location: l.location.clone(),
        does: l.kind,
        subject: Some(l.place.clone()),
        loaded: l.loaded.clone(),
        stored: l.stored.clone(),
        is_stale: l.is_stale,
    }
}

#[cfg(test)]
mod tests {
    use crate::drive::history::History;
    use crate::drive::{java_machine, started, Point, Run};
    use crate::memory::Memory;
    use crate::world::World;
    use serde_json::Value;

    fn ran(guest: &str, how: &str) -> History {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut world = World::default();
        let mut machine = java_machine("m0", Memory::named("plain").unwrap(), &classes, guest).unwrap();
        machine.set_arguments(&[how.into()]);
        world.add(started(machine).unwrap());
        let mut h = History::new(world);
        h.run(&Run::default()).unwrap();
        h
    }

    fn rows(h: &mut History, options: &str) -> Vec<Value> {
        let all: Value = serde_json::from_str(&h.report("interleaving", options).unwrap()).unwrap();
        all["events"].as_array().unwrap().clone()
    }

    #[test]
    fn locks_and_the_places_asked_for_are_shown_in_the_order_of_the_steps() {
        let mut h = ran("EarlyNotify", "heard");
        let all = rows(&mut h, r#"{"places": ["EarlyNotify.bell"]}"#);
        let steps: Vec<u64> = all.iter().map(|e| e["step"].as_u64().unwrap()).collect();
        assert!(steps.is_sorted() && !steps.is_empty());
        let text = |v: &Value| v.as_str().unwrap_or_default().to_string();
        let said: Vec<String> = all.iter().map(|e| format!("{} {}", text(&e["name"]), text(&e["operation"]))).collect();
        assert_eq!(
            said.join(", "),
            "main store, main load, main lock, main load, main notify-all, main unlock, \
             main lock, main start, main unlock, \
             listener load, listener lock, listener load, listener wait, \
             main load, main lock, main load, main notify-all, main unlock, \
             listener wake, listener relock, listener unlock, \
             listener load, listener lock, listener load, listener wait"
        );
        assert!(all.iter().filter(|e| e["operation"] == "notify-all").all(|e| e["location"] == "EarlyNotify.rings:13"));
        let some = rows(&mut h, &format!(r#"{{"from": {}, "to": {}}}"#, steps[2], steps[2]));
        assert!(some.iter().all(|e| e["step"] == steps[2]) && !some.is_empty());
        assert!(h.report("interleaving", r#"{"form": 1}"#).is_err());
    }

    #[test]
    fn a_step_of_a_thread_about_a_thread_is_a_point() {
        let points = |guest: &str, points: &[&str]| {
            let mut h = ran(guest, "park");
            h.back_by(u64::MAX).unwrap();
            let all: Vec<_> = points.iter().map(|p| (vec![], Point::read(p).unwrap())).collect();
            let mut at = vec![];
            h.for_each_hit(&all, &mut |w, who, i, _| at.push(format!("{} {}", w.thread_name(who).unwrap(), points[i])))
                .unwrap();
            at
        };
        let wanted = ["starts Thread-0", "interrupts Thread-0", "starts main", "parks main"];
        assert_eq!(points("HandsOver", &wanted), ["main starts Thread-0", "main interrupts Thread-0"]);
        assert_eq!(points("Parks", &["parks x", "parks", "starts", "unparks"]), ["main parks"]);
        assert_eq!(points("Parks", &["parks main"]), ["main parks main"]);
    }

    /// Of 104 rows, 84 were of that.
    #[test]
    fn what_the_jvm_locks_to_make_a_class_ready_is_left_out() {
        let all = rows(&mut ran("Modes", ""), "{}");
        let location = |e: &Value| e["location"].as_str().unwrap_or_default().to_string();
        let of_the_jvm: Vec<String> = all
            .iter()
            .map(location)
            .filter(|l| l.contains("initialization of ") || l.contains("the linking of "))
            .collect();
        assert!(!all.is_empty() && of_the_jvm.is_empty(), "{of_the_jvm:?}");
    }
}
