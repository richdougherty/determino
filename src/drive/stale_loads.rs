//! The loads of a run that gave an older value than the last store's: of which field, where, and which store they didn't see yet.
//! [`super::access_log`] says it of a field that one knows; this finds the fields.
//!
//! As with that log, nothing has to be noted in advance: the history is done again ([`crate::drive::History::stale_loads`]).

use super::differs::shown;
use super::{LoggedAccess, Origin, Who};
use crate::guest::{Answer, Request};
use crate::jvm::heap::Serial;
use crate::world::World;
use std::collections::HashMap;

/// A load that gave an older value than another thread had stored by then.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct StaleLoad {
    /// As `shop.Till@179784.balance`.
    pub name: String,
    pub load: LoggedAccess,
    /// The last store before it.
    pub store: LoggedAccess,
    /// How often a load there missed a store there.
    pub times: u64,
}

/// A method and an instruction: of the access itself, and of the program's own call.
type Places = [Option<(u32, u32)>; 2];

#[derive(Clone, Copy, Debug)]
struct Stored {
    value: i64,
    origin: Origin,
    own: Option<(u32, u32)>,
    is_swap: bool,
    /// The number of the object: another one can come to be at its address.
    object: Option<Serial>,
}

#[derive(Clone, Debug, Default)]
pub struct StaleLoads {
    all: Vec<StaleLoad>,
    /// Which of them it is, by the two places in the code.
    known: HashMap<((u32, u32), Places, Places), usize>,
    /// The last store to an address of a process.
    last: HashMap<((u32, u32), u64), Stored>,
}

impl StaleLoads {
    pub(super) fn forgets(&mut self, went: impl Fn(&((u32, u32), u64)) -> bool) {
        self.last.retain(|at, _| !went(at));
    }
}

/// So many addresses are kept. With more, those that were stored to longest ago go. Simple: a load that misses such an old store isn't found.
const MOST: usize = 1 << 21;

/// A load or a store that a step is about to do.
pub(crate) struct Before {
    origin: Origin,
    own: Option<(u32, u32)>,
    at: u64,
    size: u8,
    request: Request,
}

impl World {
    /// From now on each load that gives an older value is noted. The world takes the same steps, more slowly.
    pub fn log_stale_loads(&mut self) {
        self.runtime.notes.stale = Some(Box::default());
    }

    /// Those that were noted, the first first; of the same two places in the code one. Those that the JDK's parts for many threads do for
    /// themselves aren't among them, but those of `AtomicInteger` and its like are.
    pub fn noted_stale_loads(&self) -> &[StaleLoad] {
        self.runtime.notes.stale.as_ref().map_or(&[], |s| &s.all)
    }

    /// Before a thread's request is answered, if stale loads are noted.
    pub(crate) fn before_an_access(&self, who: Who, r: &Request) -> Option<Before> {
        self.runtime.notes.stale.as_ref()?;
        let (at, size) = match r {
            Request::Load { at, size, .. } | Request::Store { at, size, .. } => (*at, *size),
            Request::Swap(s) => (s.at, s.size),
            _ => return None,
        };
        let process = self.process_of((who.0, who.1))?;
        let origin = Origin {
            who,
            step: self.runtime.steps + 1,
            place: process.accesses_in(who.2),
            thread: process.thread_object(who.2),
        };
        Some(Before { origin, own: process.stands_in_own(who.2), at, size, request: r.clone() })
    }

    /// After it was. None: the thread put its load off.
    pub(crate) fn after_an_access(&mut self, b: Before, answer: Option<&Answer>) {
        let of = (b.origin.who.0, b.origin.who.1);
        let Some(process) = self.process_of(of) else { return };
        let Some(jvm) = process.jvm() else { return };
        let low = if b.size >= 8 { -1 } else { (1i64 << (8 * b.size)) - 1 };
        let is_same = |a: i64, b: i64| (a ^ b) & low == 0;
        let (loaded, stored) = match (&b.request, answer) {
            (Request::Load { .. }, Some(Answer::Read(v, _) | Answer::Word(v))) => (Some(*v), None),
            (Request::Store { .. }, Some(Answer::Asleep)) => (None, None),
            (Request::Store { value, .. }, _) => (None, Some(*value)),
            (Request::Swap(s), Some(Answer::Swapped(did))) => {
                ((!did.stored).then_some(did.loaded), did.stored.then_some(s.new))
            }
            _ => (None, None),
        };
        if let Some(value) = stored {
            let is_swap = matches!(b.request, Request::Swap(_));
            let s = Stored { value, origin: b.origin, own: b.own, is_swap, object: jvm.serial(b.at as i64) };
            let Some(stale) = &mut self.runtime.notes.stale else { return };
            stale.last.insert((of, b.at), s);
            if stale.last.len() > MOST {
                let mut steps: Vec<_> = stale.last.values().map(|s| s.origin.step).collect();
                let middle = *steps.select_nth_unstable(MOST / 2).1;
                stale.last.retain(|_, s| s.origin.step > middle);
            }
            return;
        }
        let Some((is, last)) = loaded.zip(self.runtime.notes.stale.as_ref().and_then(|s| s.last.get(&(of, b.at))))
        else {
            return;
        };
        if is_same(is, last.value)
            || last.origin.who == b.origin.who
            || last.object != jvm.serial(b.at as i64)
            || !process.is_stored(last.origin.who.2, b.at, b.size, last.value)
        {
            return;
        }
        let on_purpose = |p: (u32, u32)| process.races_on_purpose(p.0) && !process.is_atomic(p.0);
        if b.own.is_none() || b.origin.place.is_none_or(on_purpose) {
            return;
        }
        let key = (of, [b.origin.place, b.own], [last.origin.place, last.own]);
        let new = || {
            let name = process.place(b.at);
            let text = |v: i64| shown(process, b.at, jvm.typed(b.at).map_or(v & low, |place| place.each.loaded(v)));
            let access = |origin: Origin, own, kind, loaded, stored| LoggedAccess {
                origin,
                kind,
                place: name.clone(),
                loaded,
                stored,
                is_stale: kind == "load",
                name: self.name_then(origin).unwrap_or_default(),
                location: self.location_shown(of, origin.place, own),
            };
            let kind = if last.is_swap { "swap" } else { "store" };
            StaleLoad {
                load: access(b.origin, b.own, "load", Some(text(is)), None),
                store: access(last.origin, last.own, kind, None, Some(text(last.value))),
                name: name.clone(),
                times: 1,
            }
        };
        match self.runtime.notes.stale.as_ref().and_then(|s| s.known.get(&key)).copied() {
            Some(n) => self.runtime.notes.stale.as_mut().expect("it is there").all[n].times += 1,
            None => {
                let new = new();
                let stale = self.runtime.notes.stale.as_mut().expect("it is there");
                stale.known.insert(key, stale.all.len());
                stale.all.push(new);
            }
        }
    }
}
