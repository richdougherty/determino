//! An access of the program's as HotSpot makes it for POWER, and the ways in which it can go there.

use super::*;
use crate::arm::{Barrier, Known, Part as Bytes};
use crate::hotspot::Code;
use crate::power::Power;
use std::collections::BTreeMap;

/// An access as HotSpot makes it for POWER.
pub(super) struct OnPower {
    pub(super) at: u64,
    pub(super) part: Bytes,
    pub(super) address: Known,
    pub(super) made: hotspot::OnPower,
    pub(super) what: Access,
    /// A compare-and-swap that stores nothing has left before the `sync` behind it.
    pub(super) bare: bool,
}

pub(super) enum Access {
    Load,
    Store { value: i64, known: Known },
    Swap(Swap),
}

impl OnPower {
    fn did(&self, loaded: i64, stored: bool, known: Known) -> Swapped {
        match &self.what {
            Access::Swap(s) => s.did(loaded, stored, known),
            Access::Load | Access::Store { .. } => Swapped { result: loaded, known, loaded, stored },
        }
    }
}

/// A way in which it can go.
#[derive(Clone, Copy)]
pub(super) enum Goes {
    /// Only the barrier before it goes out, and the thread stays where it is.
    Barrier,
    Load(power::Read),
    /// All have it at once, or the others hear of it later.
    Store {
        all: bool,
    },
    Swap {
        way: power::Way,
        all: bool,
    },
}

impl OnPower {
    pub(super) fn load(at: u64, size: u8, made: hotspot::OnPower) -> OnPower {
        OnPower { at, part: Bytes::of(at, size), address: Known::default(), made, what: Access::Load, bare: false }
    }

    pub(super) fn store(
        at: u64,
        size: u8,
        value: i64,
        made: hotspot::OnPower,
        address: Known,
        known: Known,
    ) -> OnPower {
        OnPower { at, part: Bytes::of(at, size), address, made, what: Access::Store { value, known }, bare: false }
    }

    pub(super) fn swap(s: &Swap, code: Code) -> OnPower {
        let weak = s.weak && code.has_weak_swaps_on_power();
        let (part, what) = (Bytes::of(s.at, s.size), Access::Swap(Swap { weak, ..*s }));
        let bare = code.leaves_a_failed_swap_bare();
        OnPower { at: s.at, part, address: s.address, made: code.swap_on_power(s.order), what, bare }
    }

    pub(super) fn of(i: &Instruction, code: Code) -> OnPower {
        match *i {
            Instruction::Load { at, size, order, address } => {
                OnPower { address, ..OnPower::load(at, size, code.load_on_power(order)) }
            }
            Instruction::Store { at, size, value, order, address, known } => {
                OnPower::store(at, size, value, code.store_on_power(order), address, known)
            }
            Instruction::Swap(ref s) => OnPower::swap(s, code),
        }
    }

    /// The ways to do it, if the barrier before it has gone out or comes with it.
    pub(super) fn ways(&self, power: &Power, thread: u32, behind: bool, last: u64) -> Vec<Goes> {
        // Whoever goes alone makes a difference only where there are others.
        let has_others = power.is_seen_by_others();
        match &self.what {
            Access::Load => {
                let reads = power.reads(thread, self.part, self.address, behind, last);
                reads.into_iter().map(Goes::Load).collect()
            }
            Access::Store { known, .. } if !power.can_store(thread, self.part, *known, behind) => vec![],
            Access::Store { .. } if has_others => vec![Goes::Store { all: true }, Goes::Store { all: false }],
            Access::Store { .. } => vec![Goes::Store { all: true }],
            Access::Swap(s) => {
                let old = self.part.cut(self.part.put(0, s.old));
                let ways =
                    power.ways_to_swap(thread, self.part, self.address, s.known, behind, |v| v == old, s.weak, last);
                let stores = |w: &power::Way| has_others && matches!(w, power::Way::Stores(_));
                let late: Vec<_> = ways.iter().copied().filter(stores).collect();
                let at_once = ways.into_iter().map(|way| Goes::Swap { way, all: true });
                at_once.chain(late.into_iter().map(|way| Goes::Swap { way, all: false })).collect()
            }
        }
    }
}

impl Memory {
    /// The ways to do an access on POWER now.
    pub(super) fn on_power(&self, power: &Power, thread: u32, on: &OnPower) -> Vec<Goes> {
        let last = self.cell(on.part.cell);
        let Some(kind) = on.made.before.filter(|_| power.several() && !power.is_ahead(thread, on.at)) else {
            return on.ways(power, thread, false, last);
        };
        if !power.can_go_on(thread) {
            return vec![];
        }
        if power.is_calm() {
            return on.ways(power, thread, true, last);
        }
        // What the barrier brings to others may decide the order of stores.
        let mut then = power.clone();
        let mut space = BTreeMap::new();
        self.barrier_comes(&mut then, thread, kind, &mut space);
        let mut ways = on.ways(&then, thread, true, space.get(&on.part.cell).copied().unwrap_or(last));
        ways.push(Goes::Barrier);
        ways
    }

    /// The barrier before an access goes out; a `sync` reaches everyone. What is in memory by that goes to `space`.
    pub(super) fn barrier_comes(&self, power: &mut Power, thread: u32, kind: Barrier, space: &mut BTreeMap<u64, u64>) {
        let n = power.barrier(thread, kind, &|cell| self.cell(cell));
        if let (Some(n), Barrier::Full) = (n, kind) {
            power.brings_to_all(n, &|cell| self.cell(cell));
        }
        for (part, value) in power.settled() {
            let cell = space.entry(part.cell).or_insert_with(|| self.cell(part.cell));
            *cell = part.put(*cell, value);
        }
    }

    /// It does an access in one of the ways.
    pub(super) fn goes_on_power(&mut self, thread: u32, on: &OnPower, way: usize) -> Swapped {
        let Backend::Power { power, .. } = &self.backend else { unreachable!("asked before") };
        let goes = self.on_power(power, thread, on)[way];
        let Backend::Power { power, .. } = &mut self.backend else { unreachable!("asked before") };
        if !power.several() {
            // Nothing is ever on its way.
            let was = on.part.cut(number(&self.space, 8 * on.part.cell, 8) as u64);
            let new = match (&on.what, goes) {
                (Access::Store { value, .. }, _) => Some(*value),
                (Access::Swap(s), Goes::Swap { way: power::Way::Stores(_), .. }) => Some(s.new),
                _ => None,
            };
            if let Some(new) = new {
                self.put(on.part.at(), on.part.size(), new);
            }
            return on.did(was, new.is_some(), Known::default());
        }
        let last = |cell| number(&self.space, 8 * cell, 8) as u64;
        if let Goes::Barrier = goes {
            power.issue_leading_barrier(thread, on.at, on.made.before.expect("it has one"), &last);
            self.settles();
            return on.did(0, false, Known::default());
        }
        if let Some(kind) = on.made.before.filter(|_| !power.is_ahead(thread, on.at)) {
            let n = power.barrier(thread, kind, &last);
            if let (Some(n), Barrier::Full) = (n, kind) {
                power.brings_to_all(n, &last);
            }
            self.settles();
        }
        let Backend::Power { power, .. } = &mut self.backend else { unreachable!("asked before") };
        let last = |cell| number(&self.space, 8 * cell, 8) as u64;
        power.clear_leading_barrier(thread);
        let at_once = !matches!(goes, Goes::Swap { all: false, .. });
        let mut out = on.did(0, true, Known::default());
        let mut sent = None;
        match (&on.what, goes) {
            (_, Goes::Load(r)) => {
                power.load(thread, on.part, on.address, r);
                out = on.did(r.value, false, Known::at(r.moment));
                if on.made.stands {
                    power.stands(thread, r.moment);
                }
            }
            (Access::Store { value, known }, Goes::Store { all }) => {
                let n = power.store(thread, on.part, *value, *known, on.address, &last);
                sent = all.then_some(n);
            }
            (Access::Swap(s), Goes::Swap { way, all }) => {
                let n = power.swap(thread, on.part, on.address, s.new, way, &last);
                sent = n.filter(|_| all);
                let (power::Way::Stores(r) | power::Way::Fails(r)) = way;
                out = on.did(r.value, n.is_some(), Known::at(r.moment));
                if on.made.stands && n.is_some() {
                    // The branch behind the stwcx. waits for that.
                    power.stands(thread, power.now(thread));
                } else if on.made.stands && !s.weak {
                    power.stands(thread, r.moment);
                }
            }
            _ => unreachable!("a way of that access"),
        }
        if let Some(n) = sent {
            power.brings_to_all(n, &last);
        }
        let fails = matches!(goes, Goes::Swap { way: power::Way::Fails(_), .. });
        if let Some(kind) = on.made.after.filter(|_| !(on.bare && fails)) {
            let n = power.barrier(thread, kind, &last).filter(|_| at_once && kind == Barrier::Full);
            if let Some(n) = n {
                power.brings_to_all(n, &last);
            }
        }
        self.settles();
        out
    }
}
