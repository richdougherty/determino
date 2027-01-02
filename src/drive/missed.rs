//! Notifications that came too early: a thread called `notify` while nobody waited, and another has waited on that object since.
//!
//! For monitors this is always noted, as it costs next to nothing: a run that comes to rest can say so at once. The `signal` of a
//! `Condition` has no request of its own, so for that the history is done again ([`crate::drive::History::missed_notifications`]).
//! `LockSupport.unpark` isn't looked at: a thread that parks later finds the permit.

use super::{Origin, ThreadState, Who};
use crate::guest::{Answer, Request};
use crate::jvm::heap::Serial;
use crate::os::{Body, Process};
use crate::world::World;
use std::collections::BTreeMap;
use std::sync::Arc;

/// A thread waits, and the last notification of what it waits for came before.
#[derive(Clone, PartialEq, Debug)]
pub struct MissedNotification {
    pub who: Who,
    /// The name of the thread that waits.
    pub thread: String,
    /// What it waits on, as `shop.Till@4711`.
    pub on: String,
    /// Where the program's own code waits, as `shop.Till.await:15`.
    pub waits_at: String,
    /// The program's own code called `wait` or `await` itself. If not, it waits within something of the JDK, such as a queue: a
    /// worker without work, often.
    pub is_direct: bool,
    /// `notify`, for `notifyAll` too, or `signal`.
    pub does: &'static str,
    /// By whom, and when.
    pub origin: Origin,
    pub notified_by: String,
    pub location: String,
}

#[derive(Clone, Debug)]
struct Unheard {
    does: &'static str,
    origin: Origin,
}

/// By process and the object's number.
#[derive(Clone, Debug, Default)]
pub struct Notices {
    unheard: BTreeMap<((u32, u32), Serial), Unheard>,
    /// Who is telling the threads that wait for an object one after the other, with `notifyAll`, and has told one at least.
    tells: BTreeMap<Who, Serial>,
    /// Those of `Condition`s too.
    has_signals: bool,
}

/// So many are kept. Of more, the oldest object's goes.
const KEPT: usize = 1000;
/// The JVM's part of `notifyAll`: it tells one after the other until none is left.
const TO_ALL: &str = "the JVM's notice to all";
/// Both the one of `AbstractQueuedSynchronizer` and that of `AbstractQueuedLongSynchronizer`.
const CONDITION: &str = "Synchronizer$ConditionObject.signal";

impl World {
    /// From now on `signal` is noted too. The world takes the same steps, more slowly.
    pub fn log_signals(&mut self) {
        self.runtime.notes.notices = Some(Arc::new(Notices { has_signals: true, ..Notices::default() }));
    }

    pub(super) fn logs_signals(&self) -> bool {
        self.runtime.notes.notices.as_ref().is_some_and(|n| n.has_signals)
    }

    /// Whether what a thread asks for may be a notification.
    pub(crate) fn may_notify(&self, r: &Request) -> bool {
        matches!(r, Request::Notify { .. }) || matches!(r, Request::Load { .. }) && self.logs_signals()
    }

    /// After a thread's request was answered, and before the thread goes on.
    pub(crate) fn notes_notice(&mut self, who: Who, r: &Request, answer: &Answer) {
        let of = (who.0, who.1);
        let Some(process) = self.process_of(of) else { return };
        let (at, does, is_heard) = match (r, answer) {
            (Request::Notify { at, .. }, Answer::Words(told)) => (*at, "notify", !told.is_empty()),
            // Its first look is at who waits first.
            (Request::Load { at, .. }, Answer::Read(first, _)) if process.looks_for_first_waiter(who.2, *at) => {
                (*at, "signal", *first != 0)
            }
            _ => return,
        };
        let Some(number) = process.jvm().and_then(|j| j.serial(at as i64)) else { return };
        let key = (of, number);
        let tells_all = process.frames(who.2).next().is_some_and(|m| process.method_name(m) == TO_ALL);
        let has_told = self.runtime.notes.notices.as_ref().is_some_and(|n| n.tells.get(&who) == Some(&number));
        if is_heard || tells_all && has_told {
            let notices = Arc::make_mut(self.runtime.notes.notices.get_or_insert_default());
            notices.unheard.remove(&key);
            if is_heard && tells_all {
                notices.tells.insert(who, number);
            } else {
                notices.tells.remove(&who);
            }
            return;
        }
        // Without the JVM's own part of it.
        let place = process.own_below(who.2, usize::from(does == "notify"));
        let origin = Origin { who, step: self.runtime.steps + 1, place, thread: process.thread_object(who.2) };
        let notices = Arc::make_mut(self.runtime.notes.notices.get_or_insert_default());
        notices.unheard.insert(key, Unheard { does, origin });
        if notices.unheard.len() > KEPT {
            // The oldest goes.
            let oldest = notices.unheard.iter().min_by_key(|(_, u)| u.origin.step).map(|(key, _)| *key);
            oldest.map(|key| notices.unheard.remove(&key));
        }
    }

    /// The threads that wait without a time limit for a notification, where the last one came before they waited: for monitors, and
    /// since [`World::log_signals`] for conditions.
    pub fn missed_notifications(&self) -> Vec<MissedNotification> {
        let Some(notices) = &self.runtime.notes.notices else { return vec![] };
        let mut all = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                let Some(jvm) = process.jvm() else { continue };
                for (t, status, what, owner) in process.threads_waits() {
                    let who = (m, p, t);
                    if ThreadState::of(status) != ThreadState::Waiting || what == 0 || owner.is_some() {
                        continue;
                    }
                    let Some(u) = jvm.serial(what).and_then(|o| notices.unheard.get(&((m, p), o))) else { continue };
                    let shown = |at: Option<(u32, u32)>| at.and_then(|at| process.place_shown(at)).unwrap_or_default();
                    all.push(MissedNotification {
                        who,
                        thread: self.own_name(who).unwrap_or_default(),
                        on: process.place(what as u64),
                        waits_at: shown(process.stands_in_own(t)),
                        is_direct: process.waits_itself(t),
                        does: u.does,
                        origin: u.origin,
                        notified_by: self.name_then(u.origin).unwrap_or_default(),
                        location: shown(u.origin.place),
                    });
                }
            }
        }
        all
    }
}

impl MissedNotification {
    /// One line: `main is waiting on Till@12, which clerk notified before that at Till.close:9`.
    pub fn told(&self) -> String {
        let does = if self.does == "signal" { "signalled" } else { "notified" };
        let at = if self.location.is_empty() { String::new() } else { format!(" at {}", self.location) };
        let MissedNotification { thread, on, notified_by, .. } = self;
        format!("{thread} is waiting on {on}, last {does} by {notified_by}{at} while no thread was waiting")
    }
}

/// What is between a program's `wait` or `await` and where the thread then stands.
const WAITS: [&str; 5] = [
    "java/lang/Object.wait",
    "java/util/concurrent/locks/LockSupport.",
    "java/util/concurrent/locks/Abstract",
    "java/util/concurrent/ForkJoinPool.",
    "jdk/internal/misc/Unsafe.",
];

impl Process {
    fn frames(&self, t: u32) -> impl Iterator<Item = u32> + '_ {
        let body = self.threads.get(t).map(|t| &t.body);
        let frames = if let Some(Body::Jvm(b)) = body { &b.frames[..] } else { &[] };
        frames.iter().rev().map(|f| f.method)
    }

    /// Whether this load is that of `firstWaiter` in a condition's `signal` or `signalAll`.
    fn looks_for_first_waiter(&self, t: u32, at: u64) -> bool {
        let is_signal = || self.frames(t).next().is_some_and(|m| self.method_name(m).contains(CONDITION));
        is_signal() && self.place(at).ends_with(".firstWaiter")
    }

    /// Whether the program's own code called `wait` or `await`, not something of the JDK's that waits in it.
    fn waits_itself(&self, t: u32) -> bool {
        let caller = self.frames(t).map(|m| self.method_name(m)).find(|m| !WAITS.iter().any(|w| m.starts_with(w)));
        caller.is_some_and(|m| self.is_programs(m.split('.').next().unwrap_or(m)))
    }
}

#[cfg(test)]
mod tests {
    use crate::drive::history::History;
    use crate::drive::{java_machine, started, Run, Wanted};
    use crate::memory::Memory;
    use crate::world::World;

    fn ran(how: &str) -> History {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut machine = java_machine("m0", Memory::named("plain").unwrap(), &classes, "EarlyNotify").unwrap();
        machine.set_arguments(&[how.into()]);
        let mut world = World::default();
        world.add(started(machine).unwrap());
        let mut h = History::new(world);
        h.run(&Run::default()).unwrap();
        h
    }

    #[test]
    fn a_notify_before_the_wait_is_told_when_the_run_rests() {
        let mut h = ran("monitor");
        let all = h.world().missed_notifications();
        assert_eq!(all.len(), 1);
        let n = &all[0];
        let on = n.on.split('@').next().unwrap();
        assert_eq!((&*n.thread, on, n.does, &*n.notified_by), ("main", "java.lang.Object", "notify", "ringer"));
        assert_eq!((&*n.waits_at, &*n.location), ("EarlyNotify.listens:19", "EarlyNotify.rings:13"));
        assert!(n.is_direct && n.origin.step < h.steps());
        let told = n.told();
        assert!(told.ends_with("notified by ringer at EarlyNotify.rings:13 while no thread was waiting"), "{told}");
        assert!(h
            .world()
            .diagnostics(&Run::default(), crate::drive::Ended::Rests, &crate::drive::Told::default())
            .contains(&told));
        assert!(h.world().rest_shown().unwrap().contains(&told));
        assert_eq!(h.missed_notifications(false).unwrap(), all);
    }

    #[test]
    fn a_signal_before_the_await_is_found_in_the_history() {
        let mut h = ran("condition");
        assert_eq!(h.world().missed_notifications(), []);
        let found = h.missed_notifications(false).unwrap();
        assert_eq!(found.len(), 1);
        let n = &found[0];
        assert_eq!((n.does, &*n.notified_by, &*n.location), ("signal", "signaller", "EarlyNotify.signals:26"));
        assert_eq!(n.waits_at, "EarlyNotify.awaits:35");
        let mut a = h.analyze(&Wanted { signals: true, ..Wanted::default() }).unwrap();
        a.advance(u64::MAX).unwrap();
        assert_eq!(a.result().missed_notifications(false).unwrap(), found);
    }

    #[test]
    fn whoever_heard_the_last_one_missed_nothing() {
        assert_eq!(ran("heard").missed_notifications(true).unwrap(), []);
    }

    /// Whoever waits for work in a queue does so within the JDK.
    #[test]
    fn a_wait_within_a_queue_is_listed_only_if_asked_for() {
        let mut h = ran("queue");
        assert_eq!(h.missed_notifications(false).unwrap(), []);
        let all = h.missed_notifications(true).unwrap();
        assert_eq!(
            all.iter().map(|n| (&*n.waits_at, n.is_direct)).collect::<Vec<_>>(),
            [("EarlyNotify.main:75", false)]
        );
    }
}
