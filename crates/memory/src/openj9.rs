//! What OpenJ9 makes of Java's accesses for a 64-bit ARM processor and, at the end, for POWER (POWER8 and later):
//! which load or store, and which barriers next to it. What those do is the processor's: `memory/arm.rs` and
//! `memory/power.rs`.
//!
//! The facts are from OpenJ9's and OMR's sources at 0.63.1, and for compiled code also from what its compiler made
//! under JDK 21. The interpreter's rows are from the sources alone. The JDK's version makes no difference here.
//!
//! Not here: the barrier behind an object that compiled code makes.

use crate::arm::{Atomic, Barrier, Loads};
use crate::hotspot::{Made, OnPower, Runs, Stays};
use crate::Order;

/// OpenJ9, for what runs a method.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct OpenJ9 {
    pub runs: Runs,
    /// The processor has no atomic instructions, only pairs of a load-exclusive and a store-exclusive.
    pub pairs: bool,
}

const STORES: &[Barrier] = &[Barrier::Stores];

impl OpenJ9 {
    fn is_compiled(self) -> bool {
        self.runs == Runs::Compiled
    }

    /// One that isn't plain is `ldr`, `dmb ishld`: never a load that acquires.
    pub fn load(self, order: Order) -> Made<Loads> {
        let after = (order != Order::Plain).then_some(Barrier::Loads);
        Made { before: &[], how: Loads::Plain, after }
    }

    /// A volatile one is `dmb ishst`, `str`, `dmb ish`; one that releases is without the last in compiled code. Never
    /// a store that releases: nothing keeps an earlier load before it.
    pub fn store(self, order: Order) -> Made<bool> {
        match order {
            Order::Plain => Made { before: &[], how: false, after: None },
            Order::AcquireRelease if self.is_compiled() => Made { before: STORES, how: false, after: None },
            Order::AcquireRelease | Order::Volatile => Made { before: STORES, how: false, after: Some(Barrier::Full) },
        }
    }

    /// `releaseFence` and `storeStoreFence` are `dmb ish` in compiled code and `dmb ishst` in the interpreter. At the
    /// end of a constructor with a final field `dmb ishst`: seen in compiled code. The interpreter has that at the end of
    /// every constructor, and behind each object and array that it makes.
    pub fn store_fence(self, stays: Stays) -> &'static [Barrier] {
        match stays {
            Stays::Return | Stays::Made if self.is_compiled() => &[],
            Stays::All | Stays::Stores if self.is_compiled() => &[Barrier::Full],
            Stays::All | Stays::Stores | Stays::Final | Stays::Return | Stays::Made => STORES,
        }
    }

    /// The same for every mode, weak or not, and whether or not its result is used.
    ///
    /// With atomic instructions `casal`, which is a barrier by itself. Without them `ldxr`, a compare that leaves on a
    /// mismatch, `stlxr`, and `dmb ish` behind the loop: see [`OpenJ9::leaves_a_failed_swap_bare`]. The interpreter
    /// has `dmb ishst` before either and `dmb ish` after it, always.
    pub fn swap(self) -> Made<Atomic> {
        let how = Atomic { acquires: !self.pairs, releases: true, single: !self.pairs, weak: false };
        match (self.runs, self.pairs) {
            (Runs::Compiled, false) => Made { before: &[], how, after: None },
            (Runs::Compiled, true) => Made { before: &[], how, after: Some(Barrier::Full) },
            (Runs::Interpreter | Runs::Quick, _) => Made { before: STORES, how, after: Some(Barrier::Full) },
        }
    }

    /// Compiled code branches past the store and the barrier behind it when it finds another value than it wants. So
    /// one that fails has only loaded: on ARM without atomic instructions by a plain `ldxr`, on POWER behind an
    /// `lwsync`.
    pub fn leaves_a_failed_swap_bare(self) -> bool {
        self.is_compiled()
    }

    /// Entering a monitor that nobody has is a barrier: `casal`, or a loop of a pair with `dmb ish` behind it, in
    /// compiled code and in the C compiler's for the interpreter.
    pub fn enter(self) -> Atomic {
        Atomic { acquires: true, releases: true, single: true, weak: false }
    }

    /// Entering one that the thread has already: compiled code finds that out by a `casal` that fails, and acquires.
    /// Without atomic instructions, and in the interpreter, nothing is ordered.
    pub fn entering_again_acquires(self) -> bool {
        self.is_compiled() && !self.pairs
    }

    /// Leaving one for good: compiled code by `stlr`, a store that releases. The interpreter by a plain store, see
    /// [`OpenJ9::leaves_by_a_plain_store`].
    pub fn leave(self) -> Atomic {
        Atomic { acquires: false, releases: self.is_compiled(), single: true, weak: false }
    }

    /// The interpreter loads the monitor's word, compares, and then has `dmb ishst`, `str`: nothing keeps an earlier
    /// load before that store.
    pub fn leaves_by_a_plain_store(self) -> bool {
        !self.is_compiled()
    }

    /// A load that isn't plain has an `isync` behind it with no branch between: that orders nothing.
    pub fn load_on_power(self) -> OnPower {
        OnPower::default()
    }

    /// A volatile one is `lwsync`, the store, `sync`; one that releases is without the `sync` in compiled code.
    pub fn store_on_power(self, order: Order) -> OnPower {
        match order {
            Order::Plain => OnPower::default(),
            Order::AcquireRelease if self.is_compiled() => {
                OnPower { before: Some(Barrier::Light), ..OnPower::default() }
            }
            Order::AcquireRelease | Order::Volatile => {
                OnPower { before: Some(Barrier::Light), stands: false, after: Some(Barrier::Full) }
            }
        }
    }

    /// `lwsync`, a pair in a loop, `sync`: see [`OpenJ9::leaves_a_failed_swap_bare`].
    pub fn swap_on_power(self) -> OnPower {
        OnPower { before: Some(Barrier::Light), stands: false, after: Some(Barrier::Full) }
    }

    /// The fence of loads is an `isync` alone, which is nothing; each of stores is an `lwsync`, and so is the end of a
    /// constructor with a final field. The interpreter has one at the end of every constructor and behind what it makes.
    pub fn fence_on_power(self, stays: Option<Stays>) -> Option<Barrier> {
        let own = matches!(stays, Some(Stays::Return | Stays::Made));
        stays.filter(|_| !own || !self.is_compiled()).map(|_| Barrier::Light)
    }

    /// The interpreter first tries a compare-and-swap as if nobody had it, which has a full barrier though it fails.
    pub fn entering_again_has_a_barrier_on_power(self) -> bool {
        !self.is_compiled()
    }

    /// Compiled code takes a monitor by a pair with a branch and an `isync` behind it, and nothing before it. The
    /// interpreter's compare-and-swap is GCC's `__sync_val_compare_and_swap`, a full barrier: a `sync` before the pair and
    /// the `isync` behind it. That is GCC's rule, and wasn't seen in OpenJ9's code.
    pub fn enters_behind_a_sync_on_power(self) -> bool {
        !self.is_compiled()
    }
}
