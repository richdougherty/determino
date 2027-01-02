//! Everything that notes what the steps of a world do, in one place. A world calls it before a step and after it, and before a
//! thread's request is answered and after it. None of it is a part of what a world is, and with none on, each call is one look.

use super::access_log::Logged;
use super::interleaving::Event;
use super::ledgers::{ByHand, Place, Seen};
use super::races::Looks;
use super::stale_loads::Before;
use super::unsynced::Sees;
use super::{AccessLog, Interleaving, Ledgers, Notices, OpenFiles, Races, StaleLoads, Unsynced, Who};
use crate::guest::{Answer, Request};
use crate::step::Carried;
use crate::world::{Step, World};
use std::sync::Arc;

/// What is noted while a world is observed in one way or another. Each is there while it is asked for.
#[derive(Clone, Default)]
pub struct Recorders {
    pub(crate) ledgers: Option<Box<Ledgers>>,
    pub(crate) races: Option<Arc<Races>>,
    pub(crate) accesses: Option<Box<AccessLog>>,
    pub(crate) stale: Option<Box<StaleLoads>>,
    pub(crate) files: Option<Box<OpenFiles>>,
    pub(crate) unsynced: Option<Box<Unsynced>>,
    /// Notifications that nobody waited for.
    pub(crate) notices: Option<Arc<Notices>>,
    pub(crate) order: Option<Box<Interleaving>>,
    /// What came of the last step's access.
    pub(crate) carried: Carried,
}

/// What was seen before a step.
pub(crate) struct BeforeStep {
    seen: Option<Seen>,
    looks: Option<Looks>,
    who: Option<Who>,
    collections: Collections,
}

/// How many there were, and how often a JVM began to use addresses again after one.
#[derive(Clone, Copy, PartialEq, Default)]
struct Collections {
    all: u64,
    used_again: u64,
}

/// What was seen before a request is answered.
pub(crate) struct BeforeRequest {
    who: Who,
    logged: Option<Logged>,
    access: Option<Before>,
    notice: Option<Request>,
    output: Option<Sees>,
    order: Option<Event>,
}

impl Recorders {
    fn notes_requests(&self) -> bool {
        self.accesses.is_some()
            || self.stale.is_some()
            || self.files.is_some()
            || self.unsynced.is_some()
            || self.notices.is_some()
            || self.order.is_some()
    }
}

impl World {
    pub(crate) fn before_step(&mut self, s: Step) -> BeforeStep {
        let notes = &self.runtime.notes;
        let seen = if notes.ledgers.is_some() { self.sees(s) } else { None };
        let looks = if notes.races.is_some() { self.looks(s) } else { None };
        let who = match s {
            Step::Thread(m, p, t) | Step::Older(m, p, t, _) | Step::Later(m, p, t) if self.counts_calls() => {
                Some((m, p, t))
            }
            _ => None,
        };
        let collections = self.collections();
        self.runtime.notes.carried = Carried::Nothing;
        BeforeStep { seen, looks, who, collections }
    }

    /// `is_done`: something has changed by it, and it was no error.
    pub(crate) fn after_step(&mut self, before: BeforeStep, is_done: bool) {
        if is_done {
            let carried = self.runtime.notes.carried;
            if let Some(seen) = before.seen {
                self.notes(seen, carried);
            }
            if let Some(looks) = before.looks {
                self.notes_race(looks, carried);
            }
            if let Some(who) = before.who {
                self.notes_calls(who);
            }
        }
        let now = self.collections();
        if now != before.collections {
            self.forgets_what_went(now.used_again != before.collections.used_again);
        }
    }

    pub(crate) fn before_request(&mut self, who: Who, r: &Request) -> Option<BeforeRequest> {
        if !self.runtime.notes.notes_requests() && !self.may_notify(r) {
            return None;
        }
        if self.runtime.notes.files.is_some() {
            self.before_an_end(who, r);
        }
        Some(BeforeRequest {
            who,
            logged: self.logs(who, r),
            access: self.before_an_access(who, r),
            notice: self.may_notify(r).then(|| r.clone()),
            output: if self.runtime.notes.unsynced.is_some() { self.sees_output(who, r) } else { None },
            order: self.sees_order(who, r),
        })
    }

    /// The thread hasn't gone on yet.
    pub(crate) fn after_request(&mut self, before: Option<BeforeRequest>, answer: &Answer) {
        self.runtime.notes.carried = match answer {
            Answer::Asleep => Carried::Nothing,
            Answer::Swapped(s) if !s.stored => Carried::NoStore,
            _ => Carried::Out,
        };
        if let Some(ledgers) = &mut self.runtime.notes.ledgers {
            ledgers.answered = match answer {
                Answer::Word(n) => Some(Ok(*n)),
                Answer::Error(e) => Some(Err(e.clone())),
                _ => None,
            };
        }
        let Some(before) = before else { return };
        if let Some(sees) = before.output {
            self.notes_output(before.who, sees, answer);
        }
        if let Some(r) = before.notice {
            self.notes_notice(before.who, &r, answer);
        }
        if self.runtime.notes.files.is_some() {
            self.notes_open_files(before.who);
        }
        if let Some(l) = before.logged {
            self.notes_access(l, Some(answer));
        }
        if let Some(b) = before.access {
            self.after_an_access(b, Some(answer));
        }
        if let Some(sees) = before.order {
            self.notes_order(sees, answer);
        }
    }

    /// The thread goes on, and its access is done later.
    pub(crate) fn after_it_was_put_off(&mut self, before: Option<BeforeRequest>) {
        self.runtime.notes.carried = Carried::PutOff;
        let Some(before) = before else { return };
        if let Some(l) = before.logged {
            self.notes_access(l, None);
        }
        if let Some(b) = before.access {
            self.after_an_access(b, None);
        }
    }

    /// What was noted beside another world goes on beside this one, which was made from it by something that no step did.
    pub(crate) fn takes_notes_of(&mut self, other: &mut World) {
        self.runtime.notes = std::mem::take(&mut other.runtime.notes);
        let known = other.runtime.changed.len().min(self.runtime.changed.len());
        let changed = self.runtime.changed.clone();
        changed[known..].iter().for_each(|c| self.notes_change(c));
    }

    pub(super) fn notes_change(&mut self, c: &ByHand) {
        if let Some(ledgers) = &mut self.runtime.notes.ledgers {
            ledgers.notes_change(c);
        }
        self.notes_change_in_order(c);
    }

    /// Of all JVMs. Nobody asks if nothing is noted by addresses.
    fn collections(&self) -> Collections {
        let n = &self.runtime.notes;
        if n.ledgers.is_none() && n.races.is_none() && n.accesses.is_none() && n.stale.is_none() {
            return Collections::default();
        }
        let all = self.machines.iter().flat_map(|m| &m.processes).filter_map(|p| p.jvm());
        all.fold(Collections::default(), |sum, j| Collections {
            all: sum.all + j.collections(),
            used_again: sum.used_again + j.addresses.times,
        })
    }

    /// Drops what is noted of the objects that have gone: what others that get their addresses would be taken for, and before that
    /// only where it would become ever more.
    fn forgets_what_went(&mut self, is_used_again: bool) {
        let machines = &self.machines;
        let went = |(of, at): &Place| {
            let process = machines.get(of.0 as usize).and_then(|m| m.processes.get(of.1 as usize));
            process.and_then(|p| p.jvm()).is_some_and(|j| j.was_collected(*at as i64))
        };
        let notes = &mut self.runtime.notes;
        if !is_used_again {
            notes.ledgers.iter_mut().for_each(|l| l.sweeps(went));
            return;
        }
        if let Some(l) = &mut notes.ledgers {
            l.forgets(went);
        }
        if let Some(r) = &mut notes.races {
            Arc::make_mut(r).forgets(went);
        }
        if let Some(l) = &mut notes.accesses {
            l.forgets(went);
        }
        if let Some(l) = &mut notes.stale {
            l.forgets(went);
        }
    }

    /// Drops what is noted of a machine's processes: others are going to have their numbers, and their threads and addresses.
    pub(crate) fn forgets_threads_of(&mut self, m: u32) {
        let went = |(of, _): &Place| of.0 == m;
        let notes = &mut self.runtime.notes;
        if let Some(l) = &mut notes.ledgers {
            l.forgets(went);
        }
        if let Some(r) = &mut notes.races {
            Arc::make_mut(r).forgets_machine(m);
        }
        if let Some(l) = &mut notes.accesses {
            l.forgets(went);
        }
        if let Some(l) = &mut notes.stale {
            l.forgets(went);
        }
    }
}
