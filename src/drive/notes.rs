//! How the race detector keeps an access: there is something for each value that a program ever touched, so each byte counts. All but the
//! step is the same for many accesses, as for a loop over an array, and is kept once; and a list that nearly always has one entry
//! has room for one, without memory of its own.

use super::quick_map::QuickMap;
use super::races::Access;
use std::ops::Deref;
use std::sync::Arc;

/// An access as it is kept. What it derefs to has all of it but the step: that is `step`.
#[derive(Clone, Debug)]
pub(super) struct Note {
    pub step: u64,
    of: Arc<Access>,
}

impl Deref for Note {
    type Target = Access;

    fn deref(&self) -> &Access {
        &self.of
    }
}

impl Note {
    /// Of two loads, whether a store that races with this one races in the same way with the later one. A thread's own next load
    /// stands for its last, wherever it is; that of one that has its place in the clocks, only if all else is the same.
    pub fn is_covered_by(&self, later: &Note) -> bool {
        let places = |a: &Access| (a.origin.place, a.own, a.stores, a.is_plain, a.initializes);
        let locks = |a: &Access| a.held.iter().map(|h| h.at).collect::<Vec<_>>();
        self.thread == later.thread
            && (self.origin.who == later.origin.who
                || self.initializes.is_none() && places(self) == places(later) && locks(self) == locks(later))
    }

    pub fn access(&self) -> Access {
        let mut a = (*self.of).clone();
        a.origin.step = self.step;
        a
    }
}

/// Where a thread stood, and whether it stored and loaded.
type Doing = (usize, Option<(u32, u32)>, bool, bool);

/// The last access of each thread at each place, for the next one there.
#[derive(Clone, Debug, Default)]
pub(super) struct Shared(QuickMap<Doing, Arc<Access>>);

impl Shared {
    pub fn note(&mut self, a: &Access) -> Note {
        let step = a.origin.step;
        let last = self.0.entry((a.thread, a.origin.place, a.stores, a.loads)).or_insert_with(|| Arc::new(a.clone()));
        if !is_same_but_for_the_step(last, a) {
            *last = Arc::new(a.clone());
        }
        Note { step, of: last.clone() }
    }
}

fn is_same_but_for_the_step(a: &Access, b: &Access) -> bool {
    let Access { origin, stores, loads, calls, own, is_plain, initializes, thread, clock, held, family, without_locks } =
        a;
    (origin.who, origin.place, origin.thread) == (b.origin.who, b.origin.place, b.origin.thread)
        && (stores, loads, calls, own, is_plain) == (&b.stores, &b.loads, &b.calls, &b.own, &b.is_plain)
        && (initializes, thread, clock) == (&b.initializes, &b.thread, &b.clock)
        && (held, family, without_locks) == (&b.held, &b.family, &b.without_locks)
}

/// A list that nearly always has one entry or none.
#[derive(Clone, Debug, Default)]
pub(super) enum Few<T> {
    #[default]
    None,
    One(T),
    More(Vec<T>),
}

impl<T> Deref for Few<T> {
    type Target = [T];

    fn deref(&self) -> &[T] {
        match self {
            Few::None => &[],
            Few::One(one) => std::slice::from_ref(one),
            Few::More(all) => all,
        }
    }
}

impl<T> Few<T> {
    pub fn push(&mut self, new: T) {
        *self = match std::mem::take(self) {
            Few::None => Few::One(new),
            Few::One(one) => Few::More(vec![one, new]),
            Few::More(mut all) => {
                all.reserve_exact(1);
                all.push(new);
                Few::More(all)
            }
        }
    }

    /// Puts it in place of the first that is alike, or at the end.
    pub fn replace(&mut self, new: T, is_alike: impl Fn(&T) -> bool) {
        match self.as_mut_slice().iter_mut().find(|t| is_alike(t)) {
            Some(old) => *old = new,
            None => self.push(new),
        }
    }

    /// Takes out the first that is such.
    pub fn take(&mut self, is_it: impl Fn(&T) -> bool) -> Option<T> {
        let n = self.iter().position(is_it)?;
        match std::mem::take(self) {
            Few::None => None,
            Few::One(one) => Some(one),
            Few::More(mut all) => {
                let found = all.remove(n);
                *self = Few::More(all);
                Some(found)
            }
        }
    }

    pub fn as_mut_slice(&mut self) -> &mut [T] {
        match self {
            Few::None => &mut [],
            Few::One(one) => std::slice::from_mut(one),
            Few::More(all) => all,
        }
    }
}
