//! A map from addresses, in parts that the copies of a world share until one of them changes the part. What races keep of a run is
//! gigabytes for a large one, and a copy that goes on for a few thousand steps comes to few of the addresses.

use super::quick_map::QuickMap;
use super::races::At;
use std::hash::Hash;
use std::sync::Arc;

/// So many parts. A copy of the map copies so many pointers.
const PARTS: u64 = 1024;

/// Addresses that differ in no more than these bits are in one part, as a thread's next access is often nearby.
const NEAR: u32 = 9;

pub(super) trait Key: Copy + Ord + Hash {
    fn address(&self) -> u64;
}

impl Key for At {
    fn address(&self) -> u64 {
        self.1
    }
}

/// With the size of what is there.
impl Key for (At, u8) {
    fn address(&self) -> u64 {
        self.0 .1
    }
}

#[derive(Clone, Debug)]
pub(super) struct Shards<K, V>(Vec<Arc<QuickMap<K, V>>>);

impl<K, V> Default for Shards<K, V> {
    fn default() -> Self {
        Self(vec![])
    }
}

fn part(at: &impl Key) -> usize {
    ((at.address() >> NEAR) % PARTS) as usize
}

impl<K: Key, V: Clone> Shards<K, V> {
    pub fn get(&self, at: &K) -> Option<&V> {
        self.0.get(part(at))?.get(at)
    }

    pub fn or_default(&mut self, at: K) -> &mut V
    where
        V: Default,
    {
        if self.0.is_empty() {
            self.0.resize_with(PARTS as usize, Arc::default);
        }
        Arc::make_mut(&mut self.0[part(&at)]).entry(at).or_default()
    }

    pub fn retain(&mut self, mut keeps: impl FnMut(&K, &mut V) -> bool) {
        for part in &mut self.0 {
            let part = Arc::make_mut(part);
            part.retain(&mut keeps);
            part.shrink_to_fit();
        }
    }

    pub fn values(&self) -> impl Iterator<Item = &V> {
        self.0.iter().flat_map(|p| p.values())
    }

    pub fn in_order(&self) -> Vec<(&K, &V)> {
        let mut all: Vec<_> = self.0.iter().flat_map(|p| p.iter()).collect();
        all.sort_unstable_by_key(|(at, _)| **at);
        all
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const OF: (u32, u32) = (0, 0);

    #[test]
    fn a_copy_shares_the_parts_that_it_does_not_change() {
        let mut all = Shards::<At, u32>::default();
        (0..PARTS).for_each(|n| *all.or_default((OF, n << NEAR)) = 1);
        let mut copy = all.clone();
        *copy.or_default((OF, 8)) = 2;
        let shared = all.0.iter().zip(&copy.0).filter(|(a, b)| Arc::ptr_eq(a, b)).count();
        assert_eq!(
            (shared, all.values().count(), copy.values().count()),
            (PARTS as usize - 1, PARTS as usize, PARTS as usize + 1)
        );
        assert_eq!((all.get(&(OF, 8)), copy.get(&(OF, 8))), (None, Some(&2)));
    }

    #[test]
    fn what_goes_no_longer_counts_and_the_rest_is_in_order() {
        let mut all = Shards::<At, u32>::default();
        [70_000, 8, 512].into_iter().for_each(|at| _ = all.or_default((OF, at)));
        all.retain(|at, _| at.1 != 512);
        assert_eq!(all.in_order().iter().map(|(at, _)| at.1).collect::<Vec<_>>(), [8, 70_000]);
    }
}
