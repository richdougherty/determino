//! The accesses to a value, or to a field of every object, one after the other: which thread loaded or stored it, where, and
//! which value it was. A load can give an older value than the last store's; the log says which did.
//!
//! As with the [`super::Ledgers`], none of it is a part of what a world is. Nothing has to be noted in advance: whoever asks
//! has the history done again with the log on ([`crate::drive::History::access_log`]).

use super::differs::shown;
use super::point::{NearBy, Places, Touch};
use super::{Origin, Point, Who};
use crate::guest::{Answer, Request};
use crate::memory::arm::{Deferred, Part};
use crate::os::Process;
use crate::world::World;
use std::collections::HashMap;

/// One access of a thread to a value.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct LoggedAccess {
    pub origin: Origin,
    /// `load`, `store` or `swap`: a compare-and-set or another atomic update.
    pub kind: &'static str,
    /// As `shop.Till@179784.balance`.
    pub place: String,
    /// What it loaded, as a debugger writes it. None: it was a store, or a load that a processor put off, whose value comes
    /// later.
    pub loaded: Option<String>,
    /// What it stored. None: it was a load, or a compare-and-set that found another value.
    pub stored: Option<String>,
    /// It loaded something else than the last store before it has stored.
    pub is_stale: bool,
    /// The thread's name, and where it stood, as [`World::access_shown`] has it.
    pub name: String,
    pub location: String,
}

#[derive(Clone, Debug, Default)]
pub struct AccessLog {
    points: Vec<Point>,
    all: Vec<LoggedAccess>,
    /// The last value that was stored to an address of a process, and the thread that did.
    last: HashMap<((u32, u32), u64), (i64, u32)>,
    /// Where many steps in one go have to end. None: before each access.
    pub(super) places: Option<(Vec<Point>, NearBy)>,
}

impl AccessLog {
    pub(super) fn forgets(&mut self, went: impl Fn(&((u32, u32), u64)) -> bool) {
        self.last.retain(|at, _| !went(at));
    }
}

/// An access that a step is about to do.
pub(crate) struct Logged {
    origin: Origin,
    at: u64,
    size: u8,
    kind: &'static str,
    place: String,
    request: Request,
    name: String,
    location: String,
}

impl World {
    /// From now on each access to one of these places is noted. The world takes the same steps, more slowly.
    pub fn log_accesses(&mut self, points: Vec<Point>) {
        let places = Places::of(points.iter()).map(Places::kept);
        self.runtime.notes.accesses = Some(Box::new(AccessLog { points, places, ..Default::default() }));
    }

    /// Whether just the accesses to these places are noted.
    pub(crate) fn is_logging(&self, points: &[Point]) -> bool {
        self.runtime.notes.accesses.as_ref().is_some_and(|l| l.points == points)
    }

    /// The accesses that were noted, the first first.
    pub fn logged_accesses(&self) -> &[LoggedAccess] {
        self.runtime.notes.accesses.as_ref().map_or(&[], |l| &l.all)
    }

    /// Before a thread's request is answered, if accesses are noted.
    pub(crate) fn logs(&self, who: Who, r: &Request) -> Option<Logged> {
        let log = self.runtime.notes.accesses.as_ref()?;
        let (at, size) = match r {
            Request::Load { at, size, .. } | Request::Store { at, size, .. } => (*at, *size),
            Request::Swap(s) => (s.at, s.size),
            _ => return None,
        };
        let process = self.process_of((who.0, who.1))?;
        let touch = Touch::of(process, who.2, r)?;
        if !log.points.iter().any(|p| p.is_touched(process, &touch)) {
            return None;
        }
        let origin = Origin {
            who,
            step: self.runtime.steps + 1,
            place: process.accesses_in(who.2),
            thread: process.thread_object(who.2),
        };
        Some(Logged {
            origin,
            at,
            size,
            kind: touch.word,
            place: touch.name,
            request: r.clone(),
            name: self.name_then(origin).unwrap_or_default(),
            location: self.location_shown((who.0, who.1), origin.place, process.stands_in_own(who.2)),
        })
    }

    /// After it was. None: the thread put its load off.
    pub(crate) fn notes_access(&mut self, l: Logged, answer: Option<&Answer>) {
        let of = (l.origin.who.0, l.origin.who.1);
        let Some(process) = self.machines.get(of.0 as usize).and_then(|m| m.processes.get(of.1 as usize)) else {
            return;
        };
        let Some(log) = &mut self.runtime.notes.accesses else { return };
        // On POWER only the barrier before it went out, and the access is still to come.
        if matches!(
            (&l.request, answer),
            (Request::Load { .. } | Request::Store { .. } | Request::Swap(_), Some(Answer::Asleep))
        ) {
            return;
        }
        let low = if l.size >= 8 { -1 } else { (1i64 << (8 * l.size)) - 1 };
        let is_same = |a: i64, b: i64| (a ^ b) & low == 0;
        let (loaded, stored) = match (&l.request, answer) {
            (Request::Load { .. }, Some(Answer::Read(v, _) | Answer::Word(v))) => (Some(*v), None),
            (Request::Store { value, .. }, _) => (None, Some(*value)),
            (Request::Swap(s), Some(Answer::Swapped(did))) => (Some(did.loaded), did.stored.then_some(s.new)),
            _ => (None, None),
        };
        // Something that isn't logged, a copy of an array say, may have stored since: then the last value is nowhere.
        let is_there = |v: i64, t: u32| process.is_stored(t, l.at, l.size, v);
        let last = log.last.get(&(of, l.at));
        let is_stale = loaded.zip(last).is_some_and(|(is, &(last, t))| !is_same(is, last) && is_there(last, t));
        if let Some(new) = stored {
            log.last.insert((of, l.at), (new, l.origin.who.2));
        }
        let cut = |v: i64| process.jvm().and_then(|j| j.typed(l.at)).map_or(v & low, |place| place.each.loaded(v));
        let shown = |v: i64| shown(process, l.at, cut(v));
        log.all.push(LoggedAccess {
            origin: l.origin,
            kind: l.kind,
            place: l.place,
            loaded: loaded.map(shown),
            stored: stored.map(shown),
            is_stale,
            name: l.name,
            location: l.location,
        });
    }
}

impl Process {
    /// Whether this value, which the thread stored there, is in memory, or on its way there.
    pub(super) fn is_stored(&self, t: u32, at: u64, size: u8, value: i64) -> bool {
        let low = if size >= 8 { -1 } else { (1i64 << (8 * size)) - 1 };
        let is_it = |v: i64| (v ^ value) & low == 0;
        let part = Part::of(at / size as u64 * size as u64, size);
        let is_deferred = |d: &Deferred| matches!(d, Deferred::Store { part: p, .. } if p.cell == part.cell && p.mask & part.mask != 0);
        is_it(self.memory.at(at, size))
            || is_it(self.memory.latest_value(t, at, size))
            || self.memory.put_off(t).iter().any(is_deferred)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::{java_machine, started, Run};
    use crate::memory::Memory;
    use crate::world::Step;

    /// The other accesses go in long stretches, and none that is asked for may be missed.
    #[test]
    fn the_accesses_to_a_place_are_the_same_in_long_stretches_as_one_by_one() {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        for memory in ["plain", "x86", "views", "arm", "armv7", "power"] {
            let mut world = World::default();
            world.add(
                started(java_machine("m0", Memory::named(memory).unwrap(), &classes, "Formats").unwrap()).unwrap(),
            );
            let logged = |one_by_one: bool| {
                let mut world = world.clone();
                let place = |name: &str, kind: &str| Point::Place(name.into(), kind.into());
                let all =
                    [("HashMap.table", ""), ("Map.Node.next", "store"), ("String.hash", ""), ("HashMap$Node[]", "")];
                world.log_accesses(all.iter().map(|(name, kind)| place(name, kind)).collect());
                if one_by_one {
                    world.runtime.notes.accesses.as_mut().unwrap().places = None;
                }
                world.run(&Run { most: 100_000, ..Run::default() }).unwrap();
                (world.logged_accesses().to_vec(), world)
            };
            let (quick, slow) = (logged(false), logged(true));
            assert!(
                quick.0.len() > 400 && quick.0 == slow.0 && quick.1 == slow.1,
                "{memory}: {} {}",
                quick.0.len(),
                slow.0.len()
            );
        }
    }

    /// Of a weak one that fails for no reason the numbers before and after say nothing.
    #[test]
    fn a_compare_and_set_is_shown_with_a_store_only_if_it_stored() {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut world = World::default();
        world.add(started(java_machine("m0", Memory::named("jam").unwrap(), &classes, "SameAgain").unwrap()).unwrap());
        let place = || Point::Place("SameAgain.x".into(), "swap".into());
        world.run(&Run { points: vec![(vec![], place())], ..Run::default() }).unwrap();
        world.log_accesses(vec![place()]);
        for (step, says, stored) in
            [(Step::Thread(0, 0, 0), "true\n", Some("7")), (Step::Older(0, 0, 0, 1), "false\n", None)]
        {
            let mut world = world.clone();
            assert!(world.step(step).unwrap());
            let all: Vec<_> =
                world.logged_accesses().iter().map(|l| (l.loaded.as_deref(), l.stored.as_deref())).collect();
            assert_eq!(all, [(Some("7"), stored)]);
            world.run(&Run::default()).unwrap();
            assert_eq!(world.console(0), says);
        }
    }
}
