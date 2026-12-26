//! What HotSpot makes of Java's accesses for a 64-bit ARM processor: which load or store, and which barriers next to it.
//! What those do is the processor's: `memory/arm.rs`, and for POWER, at the end, `memory/power.rs`. The facts are from HotSpot's sources
//! and from code that JDK 21 and 25 made.

use crate::memory::arm::{Atomic, Barrier, Loads};
use crate::memory::{Order, Swaps};
use serde::{Deserialize, Serialize};

/// What runs a method.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Runs {
    /// The interpreter, or what the quick compiler C1 made: they keep volatile accesses in order by barriers.
    Interpreter,
    /// What C2 made: it does that by the loads and stores themselves.
    #[default]
    Compiled,
}

/// What HotSpot asks of the processor before it chooses.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Cpu {
    /// It has atomic instructions (LSE), as nearly all since ARMv8.1.
    #[default]
    Atomics,
    /// Only pairs of a load-exclusive and a store-exclusive, as ARMv8.0: a Raspberry Pi 4, the first Graviton.
    Pairs,
    /// Atomics, and one of those on which JDK 25 makes a release barrier of two weaker ones: Neoverse N1 to N3 and V1 to
    /// V3, Ampere-1.
    Neoverse,
}

/// Which JVM makes the code, for what.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Code {
    pub runs: Runs,
    /// The JDK's feature version.
    pub jdk: u32,
    pub cpu: Cpu,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Made<H> {
    pub before: &'static [Barrier],
    pub how: H,
    pub after: Option<Barrier>,
}

/// What a fence keeps before the stores that come after it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Stays {
    /// Loads and stores: `releaseFence`.
    All,
    /// Stores: `storeStoreFence`.
    Stores,
    /// At the end of a constructor with a final field.
    Final,
}

const FULL: &[Barrier] = &[Barrier::Full];

impl Code {
    pub fn load(self, order: Order) -> Made<Loads> {
        match (self.runs, order) {
            (_, Order::Plain) => Made { before: &[], how: Loads::Plain, after: None },
            // LDAR.
            (Runs::Compiled, _) => Made { before: &[], how: Loads::Acquires, after: None },
            // With a barrier before it, which a JVM that has C2 needs: C2's volatile store before it is a mere STLR.
            (_, Order::Volatile) => Made { before: FULL, how: Loads::Plain, after: Some(Barrier::Loads) },
            (_, Order::AcquireRelease) => Made { before: &[], how: Loads::Plain, after: Some(Barrier::Loads) },
        }
    }

    /// `how`: whether the store itself releases.
    pub fn store(self, order: Order) -> Made<bool> {
        match (self.runs, order) {
            (_, Order::Plain) => Made { before: &[], how: false, after: None },
            // STLR.
            (Runs::Compiled, Order::Volatile) => Made { before: &[], how: true, after: None },
            (Runs::Compiled, Order::AcquireRelease) => Made { before: self.release_barrier(), how: false, after: None },
            _ => Made { before: FULL, how: false, after: Some(Barrier::Full) },
        }
    }

    /// What stands before a store that releases.
    fn release_barrier(self) -> &'static [Barrier] {
        if self.runs == Runs::Compiled && self.jdk >= 25 && self.cpu == Cpu::Neoverse {
            &[Barrier::Stores, Barrier::Loads]
        } else {
            FULL
        }
    }

    pub fn store_fence(self, stays: Stays) -> &'static [Barrier] {
        match stays {
            Stays::All => self.release_barrier(),
            Stays::Stores => &[Barrier::Stores],
            Stays::Final if self.runs == Runs::Compiled && self.jdk < 25 => FULL,
            Stays::Final => &[Barrier::Stores],
        }
    }

    fn atomic(self, acquires: bool, releases: bool) -> Atomic {
        Atomic { acquires, releases, single: self.cpu != Cpu::Pairs, weak: false }
    }

    /// `weak`: Java lets it fail for no reason. Only a pair of exclusives does, which isn't tried again then.
    pub fn swap(self, order: Swaps, weak: bool) -> Made<Atomic> {
        if self.runs == Runs::Interpreter {
            // All are the strong volatile one.
            return Made { before: &[], how: self.atomic(true, true), after: Some(Barrier::Full) };
        }
        let releases = Atomic { weak: weak && self.cpu == Cpu::Pairs, ..self.atomic(false, true) };
        match order {
            Swaps::Volatile => Made { before: &[], how: Atomic { acquires: true, ..releases }, after: None },
            Swaps::Acquire => Made { before: &[], how: releases, after: Some(Barrier::Loads) },
            Swaps::Release => Made { before: self.release_barrier(), how: releases, after: None },
            Swaps::Plain => Made { before: &[], how: releases, after: None },
        }
    }

    /// Entering a monitor that nobody has. JDK 21 has one that acquires and releases, JDK 25 one that acquires: read
    /// in the sources, not seen in code.
    pub fn enter(self) -> Atomic {
        self.atomic(true, self.jdk < 25)
    }

    /// Leaving one for good, where it isn't inflated: a compare-and-swap that finds what it expects.
    pub fn leave(self) -> Atomic {
        self.atomic(self.jdk < 25 && self.runs == Runs::Interpreter, true)
    }

    /// The same for one that is inflated, as when a thread waits on it: only C2's code of JDK 21 leaves it by a mere store
    /// that releases. All others go into the JVM or have a full barrier behind it.
    pub fn leaves_inflated_by_a_store(self) -> bool {
        self.jdk < 25 && self.runs == Runs::Compiled
    }

    /// Entering one that the thread has already: JDK 21's code finds that out by a compare-and-swap that fails, and
    /// acquires. Otherwise nothing is ordered, nor on leaving it but for the last time.
    pub fn entering_again_acquires(self) -> bool {
        self.jdk < 25
    }
}

/// What HotSpot makes of an access for POWER.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub struct OnPower {
    /// The barrier right before it: whether that is a `sync`, or else an `lwsync`.
    pub before: Option<bool>,
    /// Behind it a branch on what it read, and an `isync`.
    pub stands: bool,
    /// And a `sync`.
    pub after: bool,
}

impl Code {
    pub fn load_on_power(self, order: Order) -> OnPower {
        match (self.runs, order) {
            (_, Order::Plain) => OnPower::default(),
            // Below C2 one that acquires is a volatile one.
            (Runs::Interpreter, _) | (_, Order::Volatile) => OnPower { before: Some(true), stands: true, after: false },
            (_, Order::AcquireRelease) => OnPower { stands: true, ..OnPower::default() },
        }
    }

    /// Nothing comes after a volatile one: the `sync` is before the load.
    pub fn store_on_power(self, order: Order) -> OnPower {
        OnPower { before: (order != Order::Plain).then_some(false), ..OnPower::default() }
    }

    pub fn swap_on_power(self, order: Swaps) -> OnPower {
        match (self.runs, order) {
            (Runs::Interpreter, _) => OnPower { before: Some(true), stands: false, after: true },
            (_, Swaps::Volatile) => OnPower { before: Some(true), stands: true, after: false },
            (_, Swaps::Acquire) => OnPower { stands: true, ..OnPower::default() },
            (_, Swaps::Release) => OnPower { before: Some(false), ..OnPower::default() },
            (_, Swaps::Plain) => OnPower::default(),
        }
    }

    /// Whether a fence that isn't the full one is a `sync` all the same; if not, it is an `lwsync`.
    pub fn fence_on_power_is_full(self, stays: Option<Stays>) -> bool {
        self.runs == Runs::Interpreter && stays != Some(Stays::Final)
    }

    /// Whether there is an `lwsync` before a monitor is taken.
    pub fn enters_behind_a_barrier_on_power(self) -> bool {
        self.jdk < 25
    }
}
