//! Updates of a run that can be lost: a thread loads a value, and later stores to it, and between the two it doesn't keep out
//! another thread that stores to the same value. That is `count++` of a volatile field, or a method that reads under a lock, lets
//! it go, and takes it again to write. No two of these accesses race (see [`super::races`]), as each is ordered with the others.
//!
//! It is looked for where a value is meant for several threads: where all its accesses are volatile or under one lock. What the
//! store has to do with the load isn't looked at; a thread that loads again before it stores counts from there.

use super::notes::{Few, Note};
use super::races::{Access, At, Clock};
use super::shards::Shards;
use super::Who;
use crate::jvm::heap::Serial;
use crate::world::World;

/// Two accesses of one thread, and a store of another that can come between them.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct LostUpdate {
    pub of: (u32, u32),
    /// `Till@4096.balance`, as [`crate::os::Process::place`] names it.
    pub name: String,
    pub load: Access,
    pub store: Access,
    /// The store that can come between, wherever it was in this run.
    pub other: Access,
}

/// Where a thread stood: who it is, and the place in the code.
type By = (Who, Option<(u32, u32)>);

#[derive(Clone, Debug, Default)]
struct Value {
    /// The number of the object that it is in: another one can come to be at its address.
    object: Option<Serial>,
    /// The last load of each thread that has not stored since.
    loaded: Few<Note>,
    /// The last of each place in the code: a load, and the store after it. In the order of the places.
    updates: Vec<(Note, Note)>,
    /// The last of each place in the code.
    stores: Few<Note>,
}

/// There is one for each value that was ever under a lock.
#[cfg(test)]
pub(super) const VALUE: usize = size_of::<Value>();

#[derive(Clone, Debug, Default)]
pub struct Updates(Shards<(At, u8), Value>);

fn by(a: &Access) -> By {
    (a.origin.who, a.origin.place)
}

fn is_before(a: &Access, b: &Access) -> bool {
    let of = |clock: &Clock| clock.get(a.thread).copied().unwrap_or(0);
    of(&a.family) <= of(&b.family)
}

impl Updates {
    /// `constructs`: whether the thread is in the constructor of the object that the value is in.
    pub(super) fn note(&mut self, at: At, size: u8, object: Option<Serial>, a: Note, constructs: impl Fn() -> bool) {
        // A value that is neither volatile nor under a lock races, if anything.
        if a.is_plain && a.held.is_empty() || a.initializes.is_some() {
            return;
        }
        let value = self.0.or_default((at, size));
        if value.object != object {
            *value = Value { object, ..Default::default() };
        }
        if !a.stores {
            // One with the same place in the clocks has ended, and never stores.
            let thread = a.thread;
            value.loaded.replace(a, |l| l.thread == thread);
            return;
        }
        // A compare-and-swap looks once more by itself.
        if let Some(load) = value.loaded.take(|l| l.origin.who == a.origin.who).filter(|_| !a.loads) {
            let new = (load, a.clone());
            match value.updates.binary_search_by_key(&(by(&new.0), by(&new.1)), |u| (by(&u.0), by(&u.1))) {
                Ok(n) => value.updates[n] = new,
                Err(n) => {
                    value.updates.reserve_exact(1);
                    value.updates.insert(n, new);
                }
            }
        }
        // Others have the object only after that, unless one of them has been there already.
        let others = value.stores.iter().chain(value.loaded.iter()).any(|o| o.origin.who != a.origin.who);
        if !others && constructs() {
            return;
        }
        let place = by(&a);
        value.stores.replace(a, |s| by(s) == place);
    }

    #[cfg(test)]
    pub(super) fn stores_of(&self, of: (u32, u32), at: u64, size: u8) -> usize {
        self.0.get(&((of, at), size)).map_or(0, |v| v.stores.len())
    }

    /// Drops the values of objects that are gone, but for those that have an update to tell of.
    pub(super) fn forgets(&mut self, is_gone: impl Fn(&(u32, u32), Option<Serial>) -> bool) {
        self.0.retain(|((of, _), _), v| !v.updates.is_empty() || !is_gone(of, v.object));
    }
}

/// Whether the other store can come between the load and the store, though a lock or a volatile field orders the three.
fn can_be_lost(load: &Access, store: &Access, other: &Access) -> bool {
    if load.origin.who == other.origin.who || is_before(other, load) || is_before(store, other) {
        return false;
    }
    let of_all = load.held.iter().filter(|h| other.held.iter().any(|o| o.at == h.at));
    let of_all = of_all.filter_map(|h| store.held.iter().find(|s| s.at == h.at).map(|s| s.time == h.time));
    let kept: Vec<bool> = of_all.collect();
    let is_volatile = [load, store, other].iter().all(|a| !a.is_plain);
    !kept.contains(&true) && (is_volatile || !kept.is_empty())
}

impl World {
    /// Those of the runs since [`World::detect_races`], in the order of their stores; of the same places in the code one.
    pub fn lost_updates(&self) -> Vec<LostUpdate> {
        let Some(races) = &self.runtime.notes.races else { return vec![] };
        let mut found: Vec<LostUpdate> = vec![];
        for ((at, _), value) in races.updates.0.in_order() {
            let Some(process) = self.process_of(at.0) else { continue };
            // The JDK's own classes know what they do; what the program does with an atomic value is its own.
            let quiet = |a: &Access| {
                let place = a.origin.place;
                a.own.is_none() || place.is_none_or(|p| process.races_on_purpose(p.0) && !process.is_atomic(p.0))
            };
            for (load, store) in value.updates.iter().filter(|u| !quiet(&u.0) && !quiet(&u.1)) {
                let others = value.stores.iter().filter(|o| !quiet(o) && can_be_lost(load, store, o));
                let Some(other) = others.min_by_key(|o| o.step) else { continue };
                let places = |u: &LostUpdate| (u.load.own, u.store.own);
                let new = LostUpdate {
                    of: at.0,
                    name: process.place(at.1),
                    load: load.access(),
                    store: store.access(),
                    other: other.access(),
                };
                if !found.iter().any(|u| u.of == new.of && places(u) == places(&new)) {
                    found.push(new);
                }
            }
        }
        found.sort_by_key(|u| u.store.origin.step);
        found
    }
}
