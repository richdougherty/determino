//! What a thread has of an address, to be shown: nothing changes by it.

use crate::arm::{Deferred, Known, Part};
use crate::{Memory, Order};

impl Memory {
    /// Each value that the next load of a thread may give now, that of its first way first.
    pub fn may_load(&self, thread: u32, at: u64, size: u8, order: Order, base: i64) -> Vec<i64> {
        let mut all = vec![];
        for way in 0..self.ways_to_load(thread, at, size, order, base, Known::default()) {
            let (v, _) = self.clone().read(thread, at, size, order, base, false, Known::default(), way);
            if !all.contains(&v) {
                all.push(v);
            }
        }
        all
    }

    /// What a thread has stored there, or will, and nobody else sees yet.
    pub fn on_its_way(&self, thread: u32, at: u64, size: u8) -> Vec<Option<i64>> {
        let buffered = self.waiting(thread).iter().filter(|w| (w.at, w.size) == (at, size)).map(|w| Some(w.value));
        let part = Part::of(at, size);
        let later = self.put_off(thread).iter().filter_map(|l| match l {
            Deferred::Store { part: p, value, known, .. } if *p == part => {
                Some(known.open().is_none().then_some(*value))
            }
            _ => None,
        });
        buffered.chain(later).collect()
    }
}
