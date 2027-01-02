//! What Android's runtime makes of Java's accesses for a 64-bit ARM processor: which load or store, and which barriers next to
//! it. What those do is the processor's: `memory/arm.rs`. There is nothing here for other processors but x86, whose memory
//! asks no table.
//!
//! The facts are from the runtime's sources of Android 17: its interpreter's code for the processor, its compiler, and the C++
//! that both call. They weren't seen in code for ARM. Methods of Android's own library were compiled ahead.
//!
//! Simple: `Unsafe.putOrderedInt` and the like of `sun.misc`, where the interpreter calls them, have a full barrier before a
//! plain store; here each store that releases is one by itself.

use crate::arm::{Atomic, Barrier, Loads};
use crate::hotspot::{Made, Runs, Stays};
use crate::{Order, Swaps};

/// Android's runtime, for what runs a method.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Art {
    pub runs: Runs,
    /// The processor has no atomic instructions, only pairs of a load-exclusive and a store-exclusive.
    pub pairs: bool,
}

impl Art {
    fn is_compiled(self) -> bool {
        self.runs == Runs::Compiled
    }

    fn atomic(self, acquires: bool, releases: bool) -> Atomic {
        Atomic { acquires, releases, single: !self.pairs, weak: false }
    }

    /// One that isn't plain is `ldar`, in the interpreter too.
    pub fn load(self, order: Order) -> Made<Loads> {
        let how = if order == Order::Plain { Loads::Plain } else { Loads::Acquires };
        Made { before: &[], how, after: None }
    }

    /// And `stlr`, with nothing behind a volatile one.
    pub fn store(self, order: Order) -> Made<bool> {
        Made { before: &[], how: order != Order::Plain, after: None }
    }

    /// `dmb ishst` is behind each object and array that is made, before every `return` of the interpreter that gives nothing
    /// back, and in compiled code at the end of a constructor with a final field. `storeStoreFence` is that in compiled code;
    /// the library's own Java code for it, which the interpreter runs, is `releaseFence`, a `dmb ish`.
    pub fn store_fence(self, stays: Stays) -> &'static [Barrier] {
        match stays {
            Stays::Return if self.is_compiled() => &[],
            Stays::All => &[Barrier::Full],
            Stays::Stores if !self.is_compiled() => &[Barrier::Full],
            Stays::Stores | Stays::Final | Stays::Return | Stays::Made => &[Barrier::Stores],
        }
    }

    /// `casal`, or `ldaxr` and `stlxr`, and no barrier next to it. The interpreter has that for every mode; compiled code only
    /// acquires or releases where nothing more was asked, and tries a weak one only once.
    pub fn swap(self, order: Swaps, weak: bool) -> Made<Atomic> {
        let how = match order {
            Swaps::Acquire if self.is_compiled() => self.atomic(true, false),
            Swaps::Release if self.is_compiled() => self.atomic(false, true),
            Swaps::Plain if self.is_compiled() => self.atomic(false, false),
            Swaps::Volatile | Swaps::Acquire | Swaps::Release | Swaps::Plain | Swaps::Unused => self.atomic(true, true),
        };
        Made { before: &[], how: Atomic { weak: weak && self.pairs && self.is_compiled(), ..how }, after: None }
    }

    /// A monitor that nobody has is taken by one that acquires, whether it is a mark in the object or inflated, and let go by
    /// one that releases. To take it again or to let it go once of several times orders nothing.
    pub fn enter(self) -> Atomic {
        self.atomic(true, false)
    }

    pub fn leave(self) -> Atomic {
        self.atomic(false, true)
    }
}
