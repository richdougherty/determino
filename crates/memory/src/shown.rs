//! What a thread has of an address, to be shown: nothing changes by it.

use std::collections::BTreeSet;

use crate::arm::{Deferred, Known, Part};
use crate::{Backend, Memory, Order};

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

    /// What the next load of a thread gives in its first way. One that can't go yet, as a store of the thread's own to a part of
    /// the place is waiting, gives what it does once that has reached memory.
    pub fn next_load(&self, thread: u32, at: u64, size: u8, order: Order, base: i64) -> Option<i64> {
        let mut then = self.clone();
        loop {
            if let Some(v) = then.may_load(thread, at, size, order, base).first() {
                return Some(*v);
            }
            if then.waiting(thread).is_empty() {
                return None;
            }
            then.drain(thread);
        }
    }

    /// The addresses of the stores that are waiting or put off, or that some thread may still load an older value than.
    pub fn pending_places(&self) -> BTreeSet<u64> {
        // The first byte that a store of a cell was to.
        let of = |cell: u64, mask: u8| cell * 8 + u64::from(mask.trailing_zeros());
        let put_off = |all: &[Deferred]| -> Vec<u64> {
            let at = |d: &Deferred| match d {
                Deferred::Store { part, .. } => Some(part.at()),
                Deferred::Swap { load, .. } => Some(load.part.at()),
                Deferred::Barrier(_) | Deferred::Load(_) | Deferred::LetsGo(_) | Deferred::Frees(_) => None,
            };
            all.iter().filter_map(at).collect()
        };
        match &self.backend {
            Backend::Plain => BTreeSet::new(),
            Backend::StoreBuffers(all) => all.iter().flatten().filter(|w| w.leaves().is_none()).map(|w| w.at).collect(),
            Backend::Views(v) => v.stores().map(|(cell, mask)| of(cell, mask)).collect(),
            Backend::Arm { arm, .. } => {
                let later = arm.threads().flat_map(|t| put_off(self.put_off(t)));
                arm.stores().map(|(cell, mask)| of(cell, mask)).chain(later).collect()
            }
            Backend::Power { power, .. } => {
                let later = power.threads().flat_map(|t| put_off(self.put_off(t)));
                power.stores().map(|(cell, mask)| of(cell, mask)).chain(later).collect()
            }
        }
    }

    /// [`Memory::bytes`] for a count that nobody has looked at: no more than a host has room for.
    pub fn some_bytes(&self, from: u64, count: u64) -> Result<Vec<u8>, String> {
        const MOST: u64 = 1 << 30;
        match count {
            0..=MOST => Ok(self.bytes(from, count as usize)),
            _ => Err(format!("{count} bytes are too many at once: {MOST} at most")),
        }
    }

    /// The bytes from an address on, as they are in memory. Those that nobody has stored to are zero.
    pub fn bytes(&self, from: u64, count: usize) -> Vec<u8> {
        let mut all = vec![0; count];
        let mut at = 0;
        while at < count {
            let Some(a) = from.checked_add(at as u64) else { break };
            let there = self.space.from(a);
            let n = there.len().min(count - at);
            all[at..at + n].copy_from_slice(&there[..n]);
            at += n.max(1);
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
            Deferred::Barrier(_)
            | Deferred::Load(_)
            | Deferred::Store { .. }
            | Deferred::Swap { .. }
            | Deferred::LetsGo(_)
            | Deferred::Frees(_) => None,
        });
        buffered.chain(later).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A wide load can't go while a store of the same thread to one of its bytes is waiting: it is shown as it will go.
    #[test]
    fn a_load_that_has_to_wait_is_shown_as_it_will_go() {
        let mut m = Memory::x86();
        m.store(0, 64, 4, 7, Order::Plain);
        m.drain(0);
        m.store(0, 65, 1, 1, Order::Plain);
        m.store(0, 128, 4, 3, Order::Plain);
        assert!(m.may_load(0, 64, 4, Order::Plain, 64).is_empty());
        assert_eq!(m.next_load(0, 64, 4, Order::Plain, 64), Some(263));
        assert_eq!(m.next_load(0, 128, 4, Order::Plain, 128), Some(3));
        assert_eq!(m.next_load(1, 64, 4, Order::Plain, 64), Some(7));
        assert_eq!(m.waiting(0).len(), 2);
    }
}
