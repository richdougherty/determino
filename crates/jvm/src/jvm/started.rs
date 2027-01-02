//! The threads that were started, by their Thread objects and by their numbers.
use std::collections::{BTreeMap, BTreeSet};
use std::ops::Bound::{Excluded, Unbounded};

use serde::{Deserialize, Serialize};

/// Which thread each Thread object is, for as long as the object is there. A thread can have more than one object:
/// the first thread gets its own only after it has begun.
///
/// A program may start thousands of threads, so nothing here goes through all of them to find one.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(from = "BTreeMap<i64, u32>", into = "BTreeMap<i64, u32>")]
pub(crate) struct Started {
    numbers: BTreeMap<i64, u32>,
    /// The same pairs the other way round: a thread's number, then its object.
    objects: BTreeSet<(u32, i64)>,
}

impl Started {
    pub(crate) fn insert(&mut self, object: i64, thread: u32) {
        if let Some(was) = self.numbers.insert(object, thread) {
            self.objects.remove(&(was, object));
        }
        self.objects.insert((thread, object));
    }

    /// The thread's number.
    pub(crate) fn get(&self, object: i64) -> Option<u32> {
        self.numbers.get(&object).copied()
    }

    pub(crate) fn len(&self) -> usize {
        self.numbers.len()
    }

    /// The objects of one thread, lowest address first.
    pub(crate) fn objects_of(&self, thread: u32) -> impl Iterator<Item = i64> + '_ {
        self.objects.range((thread, i64::MIN)..=(thread, i64::MAX)).map(|o| o.1)
    }

    /// The object that follows this one when all are put in the order of their threads' numbers, or the first of
    /// them if this is no thread's object.
    pub(crate) fn after(&self, object: i64) -> Option<i64> {
        let from = self.get(object).map_or(Unbounded, |t| Excluded((t, object)));
        self.objects.range((from, Unbounded)).next().map(|o| o.1)
    }

    pub(crate) fn retain(&mut self, mut keeps: impl FnMut(i64) -> bool) {
        let objects = &mut self.objects;
        self.numbers.retain(|object, thread| keeps(*object) || !objects.remove(&(*thread, *object)));
    }
}

impl From<BTreeMap<i64, u32>> for Started {
    fn from(numbers: BTreeMap<i64, u32>) -> Started {
        let objects = numbers.iter().map(|(object, thread)| (*thread, *object)).collect();
        Started { numbers, objects }
    }
}

impl From<Started> for BTreeMap<i64, u32> {
    fn from(started: Started) -> BTreeMap<i64, u32> {
        started.numbers
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_threads_objects_are_found_by_its_number_and_in_the_order_of_the_numbers() {
        let mut s = Started::default();
        for (object, thread) in [(80, 2), (16, 7), (48, 0), (32, 2)] {
            s.insert(object, thread);
        }
        assert_eq!(s.objects_of(2).collect::<Vec<_>>(), [32, 80]);
        assert_eq!(s.objects_of(3).count(), 0);
        let mut order = vec![];
        let mut at = 0;
        while let Some(next) = s.after(at) {
            order.push(next);
            at = next;
        }
        assert_eq!(order, [48, 32, 80, 16]);
        assert_eq!(s.get(16), Some(7));
        assert_eq!(s.get(17), None);
    }

    #[test]
    fn an_object_that_is_given_to_another_thread_or_collected_leaves_the_first() {
        let mut s = Started::default();
        s.insert(16, 1);
        s.insert(16, 4);
        s.insert(32, 1);
        assert_eq!(s.objects_of(1).collect::<Vec<_>>(), [32]);
        s.retain(|object| object != 32);
        assert_eq!((s.len(), s.objects_of(1).count(), s.after(0)), (1, 0, Some(16)));
        let saved: BTreeMap<i64, u32> = s.clone().into();
        assert_eq!(Started::from(saved), s);
    }
}
