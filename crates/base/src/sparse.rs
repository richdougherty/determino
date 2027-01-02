//! A list of what is numbered as it comes, such as the threads of a process, of which what is over can be taken out.

use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::collections::BTreeMap;

/// Entries numbered from 0 as they come. One that was taken out leaves nothing, and its number isn't used again.
#[derive(Clone, PartialEq, Eq, Hash, Debug)]
pub struct Sparse<T> {
    /// How many there have been.
    ever: u32,
    /// Those that are there, in order.
    all: Vec<T>,
    /// Their numbers. Empty while none has been taken out: then each is at its own.
    numbers: Vec<u32>,
}

impl<T> Default for Sparse<T> {
    fn default() -> Sparse<T> {
        Sparse { ever: 0, all: vec![], numbers: vec![] }
    }
}

impl<T> Sparse<T> {
    /// How many there have been: the number of the next.
    #[inline]
    pub fn ever(&self) -> u32 {
        self.ever
    }

    /// How many are there.
    pub fn count(&self) -> usize {
        self.all.len()
    }

    #[inline]
    fn place(&self, n: u32) -> Option<usize> {
        if self.numbers.is_empty() {
            return Some(n as usize).filter(|n| *n < self.all.len());
        }
        // The first ones mostly stay, such as a program's main thread.
        if self.numbers.get(n as usize) == Some(&n) {
            return Some(n as usize);
        }
        self.numbers.binary_search(&n).ok()
    }

    /// Its number.
    pub fn push(&mut self, t: T) -> u32 {
        let n = self.ever;
        if self.ever as usize != self.all.len() {
            self.numbers.push(n);
        }
        self.all.push(t);
        self.ever = n.checked_add(1).expect("more than 4 billion of them in one run");
        n
    }

    /// None: there was none yet, or it has been taken out.
    #[inline]
    pub fn get(&self, n: u32) -> Option<&T> {
        Some(&self.all[self.place(n)?])
    }

    /// One that is known to be there still, such as the thread that acts: it panics for one that was taken out.
    #[inline]
    #[track_caller]
    pub fn living(&self, n: u32) -> &T {
        self.get(n).expect("it was taken out")
    }

    /// The same, to change it.
    #[inline]
    #[track_caller]
    pub fn living_mut(&mut self, n: u32) -> &mut T {
        self.get_mut(n).expect("it was taken out")
    }

    #[inline]
    pub fn get_mut(&mut self, n: u32) -> Option<&mut T> {
        let n = self.place(n)?;
        Some(&mut self.all[n])
    }

    pub fn iter(&self) -> impl DoubleEndedIterator<Item = &T> {
        self.all.iter()
    }

    pub fn iter_mut(&mut self) -> impl DoubleEndedIterator<Item = &mut T> {
        self.all.iter_mut()
    }

    fn number(&self, i: usize) -> u32 {
        self.numbers.get(i).copied().unwrap_or(i as u32)
    }

    /// The numbers of those that are there, in order.
    pub fn numbers(&self) -> impl DoubleEndedIterator<Item = u32> + '_ {
        (0..self.all.len()).map(|i| self.number(i))
    }

    /// Those that are there, each with its number.
    pub fn numbered(&self) -> impl DoubleEndedIterator<Item = (u32, &T)> {
        self.all.iter().enumerate().map(|(i, t)| (self.number(i), t))
    }

    /// Takes out those that this isn't true of.
    pub fn retain(&mut self, mut stays: impl FnMut(u32, &T) -> bool) {
        let stay: Vec<bool> = self.numbered().map(|(n, t)| stays(n, t)).collect();
        if stay.iter().all(|s| *s) {
            return;
        }
        self.numbers = self.numbers().zip(&stay).filter(|(_, s)| **s).map(|(n, _)| n).collect();
        let mut stay = stay.into_iter();
        self.all.retain(|_| stay.next() == Some(true));
    }
}

impl<T: Default> Sparse<T> {
    /// The one with this number, and a new one if it isn't there.
    pub fn or_default(&mut self, n: u32) -> &mut T {
        while self.ever <= n {
            self.push(T::default());
        }
        let n = self.place(n).unwrap_or_else(|| {
            let i = self.numbers.partition_point(|m| *m < n);
            self.numbers.insert(i, n);
            self.all.insert(i, T::default());
            if self.all.len() == self.ever as usize {
                self.numbers.clear();
            }
            i
        });
        &mut self.all[n]
    }
}

/// Each under its number. The last one is there though it was taken out: it says how many there were.
impl<T: Serialize> Serialize for Sparse<T> {
    fn serialize<S: Serializer>(&self, to: S) -> Result<S::Ok, S::Error> {
        let last = self.ever.checked_sub(1).filter(|n| self.get(*n).is_none()).map(|n| (n, None));
        to.collect_map(self.numbered().map(|(n, t)| (n, Some(t))).chain(last))
    }
}

impl<'d, T: Deserialize<'d>> Deserialize<'d> for Sparse<T> {
    fn deserialize<D: Deserializer<'d>>(from: D) -> Result<Sparse<T>, D::Error> {
        let all = BTreeMap::<u32, Option<T>>::deserialize(from)?;
        let ever = all.keys().next_back().map_or(0, |n| n + 1);
        let (numbers, all): (Vec<u32>, Vec<T>) = all.into_iter().filter_map(|(n, t)| Some((n, t?))).unzip();
        let numbers = if all.len() == ever as usize { vec![] } else { numbers };
        Ok(Sparse { ever, all, numbers })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_taken_out_leaves_its_number_and_nothing_else() {
        let (mut all, mut plain) = (Sparse::default(), BTreeMap::new());
        for round in 0..40u32 {
            for _ in 0..round % 7 {
                let n = all.ever();
                assert_eq!(all.push(n * 3), n);
                plain.insert(n, n * 3);
            }
            let text = serde_json::to_string(&all).unwrap();
            assert_eq!(serde_json::from_str::<Sparse<u32>>(&text).unwrap(), all);
            if round % 3 == 2 {
                let stays = |n: u32| n == 0 || n % (round % 5 + 2) != 1 && n + 12 > all.ever();
                plain.retain(|n, _| stays(*n));
                let mut left = all.clone();
                left.retain(|n, _| stays(n));
                all = left;
            }
            assert!(all.numbered().map(|(n, t)| (n, *t)).eq(plain.iter().map(|(n, t)| (*n, *t))));
            assert!((0..all.ever() + 3).all(|n| all.get(n) == plain.get(&n)));
            assert!(all.count() == plain.len() && all.numbers().eq(plain.keys().copied()));
        }
        assert!(all.ever() > 100 && all.count() < 20);
        // One comes back in its place.
        *all.or_default(50) = 7;
        assert_eq!((*all.get(50).unwrap(), *all.get(0).unwrap(), all.numbers().nth(1)), (7, 0, Some(50)));
        *all.or_default(200) = 8;
        assert_eq!((all.ever(), *all.get(200).unwrap(), *all.get(199).unwrap()), (201, 8, 0));
        all.retain(|_, _| false);
        assert_eq!((all.count(), all.push(9), all.get(0)), (0, 201, None));
    }
}
