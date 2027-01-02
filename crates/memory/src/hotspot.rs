//! What HotSpot makes of Java's accesses for a 64-bit ARM processor: which load or store, and which barriers next to it.
//! What those do is the processor's: `memory/arm.rs`, and for POWER, at the end, `memory/power.rs`. The facts are from HotSpot's sources
//! and from code that JDK 21 and 25 made.
//!
//! Where the JVM is OpenJ9, each question here is answered by `memory/openj9.rs` instead, and where it is Android's by
//! `memory/art.rs`.

use crate::arm::{Atomic, Barrier, Loads};
use crate::art::Art;
use crate::openj9::OpenJ9;
use crate::{Order, Swaps};
use serde::{Deserialize, Serialize};

/// What runs a method.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Runs {
    /// The interpreter: it keeps volatile accesses in order by barriers.
    Interpreter,
    /// What the quick compiler C1 made. It has the interpreter's barriers, but in JDK 28 on ARM and RISC-V.
    Quick,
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
    /// Any that runs code of 32 bits: HotSpot's port for that has pairs, and a full barrier for whatever isn't plain, on
    /// ARMv7 as on ARMv8. It never uses one of loads alone.
    Narrow,
    /// Atomics, and one of those on which JDK 25 makes a release barrier of two weaker ones: Neoverse N1 to N3 and V1 to
    /// V3, Ampere-1.
    Neoverse,
    /// RISC-V. HotSpot's port for it has a fence before and behind whatever isn't plain, and pairs of a load-reserved and
    /// a store-conditional.
    RiscV,
}

/// What C2 does for the processor about the full barriers in its code.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum FullBarriers {
    /// Each is there.
    #[default]
    All,
    /// One isn't there if another comes after it, or a store that has one, or a monitor is entered, with only plain
    /// accesses between.
    Last,
    /// Each is there, and one before each volatile load.
    BeforeLoads,
}

/// The JVM whose instructions they are.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Maker {
    #[default]
    HotSpot,
    /// Its are in `memory/openj9.rs`.
    OpenJ9,
    /// Android's runtime, whose are in `memory/art.rs`.
    Art,
}

impl Maker {
    fn is_hotspot(&self) -> bool {
        *self == Maker::HotSpot
    }
}

/// Which JVM makes the code, for what.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Code {
    pub runs: Runs,
    /// The JDK's feature version.
    pub jdk: u32,
    pub cpu: Cpu,
    /// The machine has it as a quirk.
    pub bare: bool,
    /// The thread is in C1's code, and this JDK's C1 has instructions of its own here. `runs` is the interpreter then,
    /// for all that isn't said otherwise.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub quick: bool,
    /// The thread is in C1's code, in whatever JDK.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub c1: bool,
    #[serde(default, skip_serializing_if = "Maker::is_hotspot")]
    pub maker: Maker,
    /// On RISC-V, C2's full fence is one of stores before loads: a quirk.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub weak_fence: bool,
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
    /// Where the interpreter leaves a method that gives nothing back. HotSpot's for AArch64 and for POWER have a barrier of
    /// stores at every such `return`, as they don't look whether the method is such a constructor. The one for ARM of 32
    /// bits has none there. OpenJ9's has it at every constructor's, whatever its fields are.
    Return,
    /// Where the interpreter has made an object or an array: there is a barrier of stores behind it, HotSpot's on all three and OpenJ9's.
    Made,
}

const FULL: &[Barrier] = &[Barrier::Full];

impl Code {
    /// That of a thread that runs this.
    pub(crate) fn when(self, runs: Runs) -> Code {
        let quick = runs == Runs::Quick;
        let has_its_own = self.jdk >= 28 && !self.is_narrow() && self.maker.is_hotspot();
        Code { runs: if quick { Runs::Interpreter } else { runs }, quick: quick && has_its_own, c1: quick, ..self }
    }

    fn is_narrow(self) -> bool {
        self.cpu == Cpu::Narrow
    }

    pub fn is_riscv(self) -> bool {
        self.cpu == Cpu::RiscV
    }

    /// Of C2, the one that Java's `fullFence` is.
    pub fn full_fence(self) -> Barrier {
        match self.weak_fence && self.runs == Runs::Compiled {
            true => Barrier::StoresToLoads,
            false => Barrier::Full,
        }
    }

    /// OpenJ9's table, if that is the JVM.
    fn openj9(self) -> Option<OpenJ9> {
        (self.maker == Maker::OpenJ9).then_some(OpenJ9 { runs: self.runs, pairs: self.has_pairs() })
    }

    /// Android's table, if that is the JVM.
    fn art(self) -> Option<Art> {
        (self.maker == Maker::Art).then_some(Art { runs: self.runs, pairs: self.has_pairs() })
    }

    pub fn load(self, order: Order) -> Made<Loads> {
        if let Some(openj9) = self.openj9() {
            return openj9.load(order);
        }
        if let Some(art) = self.art() {
            return art.load(order);
        }
        match (self.runs, order) {
            (_, Order::Plain) => Made { before: &[], how: Loads::Plain, after: None },
            _ if self.is_narrow() => Made { before: &[], how: Loads::Plain, after: Some(Barrier::Full) },
            // `fence r,rw` behind it, from C2 as from the others.
            _ if self.is_riscv() => Made { before: &[], how: Loads::Plain, after: Some(Barrier::Loads) },
            // LDAR.
            _ if self.quick => Made { before: &[], how: Loads::Acquires, after: None },
            (Runs::Compiled, _) => Made { before: &[], how: Loads::Acquires, after: None },
            // With a barrier before it, which a JVM that has C2 needs: C2's volatile store before it is a mere STLR.
            (_, Order::Volatile) => Made { before: FULL, how: Loads::Plain, after: Some(Barrier::Loads) },
            (_, Order::AcquireRelease) => Made { before: &[], how: Loads::Plain, after: Some(Barrier::Loads) },
        }
    }

    /// `how`: whether the store itself releases.
    pub fn store(self, order: Order) -> Made<bool> {
        if let Some(openj9) = self.openj9() {
            return openj9.store(order);
        }
        if let Some(art) = self.art() {
            return art.store(order);
        }
        match (self.runs, order) {
            (_, Order::Plain) => Made { before: &[], how: false, after: None },
            (Runs::Compiled, Order::AcquireRelease) if self.is_narrow() => {
                Made { before: FULL, how: false, after: None }
            }
            _ if self.is_narrow() => Made { before: FULL, how: false, after: Some(Barrier::Full) },
            // `fence rw,w`; and behind a volatile one C2 has `fence w,r`, the interpreter `fence w,rw`.
            _ if self.is_riscv() => {
                let after = match (self.runs, order) {
                    (Runs::Compiled, Order::AcquireRelease) => None,
                    (Runs::Compiled, _) => Some(Barrier::StoresToLoads),
                    _ => Some(Barrier::FromStores),
                };
                Made { before: self.release_barrier(), how: false, after }
            }
            // STLR. C1 has the volatile one for each that isn't plain.
            _ if self.quick => Made { before: &[], how: true, after: None },
            (Runs::Compiled, Order::Volatile) => Made { before: &[], how: true, after: None },
            (Runs::Compiled, Order::AcquireRelease) => Made { before: self.release_barrier(), how: false, after: None },
            _ => Made { before: FULL, how: false, after: Some(Barrier::Full) },
        }
    }

    /// What stands before a store that releases.
    fn release_barrier(self) -> &'static [Barrier] {
        if self.is_riscv() {
            &[Barrier::ToStores]
        } else if self.runs == Runs::Compiled && self.jdk >= 25 && self.cpu == Cpu::Neoverse {
            &[Barrier::Stores, Barrier::Loads]
        } else {
            FULL
        }
    }

    pub fn store_fence(self, stays: Stays) -> &'static [Barrier] {
        if let Some(openj9) = self.openj9() {
            return openj9.store_fence(stays);
        }
        if let Some(art) = self.art() {
            return art.store_fence(stays);
        }
        match stays {
            Stays::Return if self.runs == Runs::Interpreter && !self.is_narrow() => &[Barrier::Stores],
            Stays::Made if self.runs == Runs::Interpreter => &[Barrier::Stores],
            Stays::Return | Stays::Made => &[],
            Stays::All => self.release_barrier(),
            Stays::Stores => &[Barrier::Stores],
            Stays::Final if self.is_narrow() && self.runs == Runs::Interpreter && self.bare => &[],
            Stays::Final if self.runs == Runs::Compiled && self.jdk < 25 => match self.is_riscv() {
                true => self.release_barrier(),
                false => FULL,
            },
            Stays::Final => &[Barrier::Stores],
        }
    }

    fn has_pairs(self) -> bool {
        matches!(self.cpu, Cpu::Pairs | Cpu::Narrow | Cpu::RiscV)
    }

    fn atomic(self, acquires: bool, releases: bool) -> Atomic {
        Atomic { acquires, releases, single: !self.has_pairs(), weak: false }
    }

    /// `weak`: Java lets it fail for no reason. Only a pair of exclusives does, which isn't tried again then.
    pub fn swap(self, order: Swaps, weak: bool) -> Made<Atomic> {
        if let Some(openj9) = self.openj9() {
            return openj9.swap();
        }
        if let Some(art) = self.art() {
            return art.swap(order, weak);
        }
        if self.is_narrow() {
            // All are the strong volatile one, in compiled code too: C2 has no instruction for others there.
            return Made { before: FULL, how: self.atomic(false, false), after: Some(Barrier::Full) };
        }
        if self.is_riscv() {
            return self.swap_on_riscv(order, weak);
        }
        if self.quick {
            // CASAL, or a pair of LDAXR and STLXR, and nothing behind it.
            return Made { before: &[], how: self.atomic(true, true), after: None };
        }
        if self.c1 && self.has_pairs() {
            // LDAXR and STLXR: unlike the JVM's own, with no barrier before. One that fails may so be ahead of an earlier store.
            return Made { before: &[], how: self.atomic(true, true), after: Some(Barrier::Full) };
        }
        if self.runs == Runs::Interpreter {
            // All are the strong volatile one. Without atomics it is a pair that neither acquires nor releases, between barriers.
            let (before, whole) = if self.has_pairs() { (FULL, false) } else { (&[][..], true) };
            return Made { before, how: self.atomic(whole, whole), after: Some(Barrier::Full) };
        }
        let releases = Atomic { weak: weak && self.cpu == Cpu::Pairs, ..self.atomic(false, true) };
        match order {
            Swaps::Volatile => Made { before: &[], how: Atomic { acquires: true, ..releases }, after: None },
            // LDADDAL into the register of nought, and that doesn't acquire.
            Swaps::Unused => Made { before: &[], how: Atomic { acquires: self.has_pairs(), ..releases }, after: None },
            Swaps::Acquire => Made { before: &[], how: releases, after: Some(Barrier::Loads) },
            Swaps::Release => Made { before: self.release_barrier(), how: releases, after: None },
            Swaps::Plain => Made { before: &[], how: releases, after: None },
        }
    }

    /// Always `sc.rl`, and `lr.aq` where it acquires. Simple: an atomic addition or exchange is such a pair too, not one
    /// instruction. With the barriers next to it that is the same.
    fn swap_on_riscv(self, order: Swaps, weak: bool) -> Made<Atomic> {
        let is_c2s = self.runs == Runs::Compiled;
        let how = Atomic { weak: weak && is_c2s, ..self.atomic(true, true) };
        let relaxed = Atomic { acquires: false, ..how };
        // Since JDK 28 one that stores nothing is a load that acquires: see `leaves_a_failed_swap_bare`.
        let whole = Made { before: &[], how, after: Some(Barrier::Full) };
        match order {
            _ if self.quick => whole,
            Swaps::Volatile | Swaps::Unused | Swaps::Acquire if is_c2s && self.jdk >= 28 => whole,
            _ if !is_c2s => Made { before: &[], how, after: Some(Barrier::Full) },
            Swaps::Volatile | Swaps::Unused => Made { before: self.release_barrier(), how, after: Some(Barrier::Full) },
            Swaps::Acquire => Made { before: &[], how, after: Some(Barrier::Loads) },
            Swaps::Release => Made { before: self.release_barrier(), how: relaxed, after: None },
            Swaps::Plain => Made { before: &[], how: relaxed, after: None },
        }
    }

    /// Whether full barriers do all of the ordering at monitors: behind entering one, and on both sides of leaving it for
    /// the last time, inflated or not. The one of stores before entering makes no difference beside that behind it, as
    /// nobody sees that a monitor is taken but who then waits for it.
    pub fn has_barriers_at_monitors(self) -> bool {
        self.maker.is_hotspot() && self.is_narrow()
    }

    /// Entering one that the thread has already is such a barrier too: JDK 25 has no quick way for that on 32-bit ARM, and
    /// goes into the JVM after a compare-and-swap that failed.
    pub fn entering_again_has_a_barrier(self) -> bool {
        self.maker.is_hotspot() && self.is_narrow() && self.jdk >= 25
    }

    pub fn entering_again_has_a_barrier_on_power(self) -> bool {
        self.openj9().is_some_and(OpenJ9::entering_again_has_a_barrier_on_power)
    }

    /// Entering a monitor that nobody has. JDK 21 has one that acquires and releases, JDK 25 one that acquires: read
    /// in the sources, not seen in code.
    pub fn enter(self) -> Atomic {
        if let Some(openj9) = self.openj9() {
            return openj9.enter();
        }
        if let Some(art) = self.art() {
            return art.enter();
        }
        self.atomic(true, self.jdk < 25 && !self.is_narrow())
    }

    /// Leaving one for good, where it isn't inflated: a compare-and-swap that finds what it expects.
    pub fn leave(self) -> Atomic {
        if let Some(openj9) = self.openj9() {
            return openj9.leave();
        }
        if let Some(art) = self.art() {
            return art.leave();
        }
        self.atomic(self.jdk < 25 && self.runs == Runs::Interpreter && !self.is_narrow(), true)
    }

    /// The same for one that is inflated, as when a thread waits on it: only C2's code of JDK 21 leaves it by a mere store
    /// that releases, and Android's runtime any. All others go into the JVM or have a full barrier behind it.
    pub fn leaves_inflated_by_a_store(self) -> bool {
        self.maker == Maker::Art
            || self.maker.is_hotspot() && self.jdk < 25 && self.runs == Runs::Compiled && !self.is_narrow()
    }

    /// What stands behind the store that lets an inflated one go, if anything does: on RISC-V one of stores before loads.
    pub fn behind_an_inflated_exit(self) -> Option<Barrier> {
        let kind = if self.is_riscv() { Barrier::StoresToLoads } else { Barrier::Full };
        self.fences_an_inflated_exit().then_some(kind)
    }

    /// Whether a full barrier stands behind the store that lets an inflated one go: in the JVM's own code for it, which
    /// all come to but C2's code of JDK 21, and in C2's of JDK 25. OpenJ9's compare-and-swap orders as much on ARM. On
    /// POWER it has its barrier before the store.
    pub fn fences_an_inflated_exit(self) -> bool {
        self.maker.is_hotspot() && !self.leaves_inflated_by_a_store()
    }

    /// Leaving one that is inflated: OpenJ9's compiled code and its interpreter both do it in the JVM's own code, by a
    /// compare-and-swap that orders all on both sides.
    pub fn leave_inflated(self) -> Atomic {
        if self.maker == Maker::OpenJ9 {
            Atomic { acquires: true, releases: true, single: true, weak: false }
        } else {
            self.leave()
        }
    }

    /// Entering one that the thread has already: JDK 21's code finds that out by a compare-and-swap that fails, and
    /// acquires. Otherwise nothing is ordered, nor on leaving it but for the last time.
    pub fn entering_again_acquires(self) -> bool {
        match self.openj9() {
            Some(openj9) => openj9.entering_again_acquires(),
            None => self.maker != Maker::Art && self.jdk < 25 && !self.is_narrow(),
        }
    }

    /// Whether a compare-and-swap that stored nothing has left before the barrier behind it: OpenJ9's compiled code
    /// does, and HotSpot's of JDK 28 on RISC-V has none.
    pub fn leaves_a_failed_swap_bare(self) -> bool {
        if self.is_riscv() && self.jdk >= 28 {
            return self.quick || self.runs == Runs::Compiled;
        }
        self.openj9().is_some_and(OpenJ9::leaves_a_failed_swap_bare)
    }

    /// Whether a monitor is left for good by a plain store behind a barrier of stores, which releases nothing: only by
    /// OpenJ9's interpreter, and it matters on ARM alone.
    pub fn leaves_by_a_plain_store(self) -> bool {
        self.openj9().is_some_and(OpenJ9::leaves_by_a_plain_store)
    }
}

/// What HotSpot makes of an access for POWER, or for ARMv7, which is such a processor too.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub struct OnPower {
    /// The barrier right before it.
    pub before: Option<Barrier>,
    /// Behind it a branch on what it read, and an `isync`.
    pub stands: bool,
    /// Or a barrier.
    pub after: Option<Barrier>,
}

impl Code {
    pub fn load_on_power(self, order: Order) -> OnPower {
        if let Some(openj9) = self.openj9() {
            return openj9.load_on_power();
        }
        match (self.runs, order) {
            (_, Order::Plain) => OnPower::default(),
            _ if self.is_narrow() => OnPower { after: Some(Barrier::Full), ..OnPower::default() },
            // Below C2 one that acquires is a volatile one. C1 has an `lwsync` behind it.
            (Runs::Quick, _) => OnPower { before: Some(Barrier::Full), stands: false, after: Some(Barrier::Light) },
            (Runs::Interpreter, _) | (_, Order::Volatile) => {
                OnPower { before: Some(Barrier::Full), stands: true, after: None }
            }
            (_, Order::AcquireRelease) => OnPower { stands: true, ..OnPower::default() },
        }
    }

    /// Nothing comes after a volatile one: the `sync` is before the load.
    pub fn store_on_power(self, order: Order) -> OnPower {
        if let Some(openj9) = self.openj9() {
            return openj9.store_on_power(order);
        }
        if self.is_narrow() {
            let made = self.store(order);
            return OnPower { before: made.before.first().copied(), stands: false, after: made.after };
        }
        OnPower { before: (order != Order::Plain).then_some(Barrier::Light), ..OnPower::default() }
    }

    /// Whether a weak compare-and-swap isn't tried again when its store fails for no reason.
    pub fn has_weak_swaps_on_power(self) -> bool {
        // OpenJ9's code tries each again.
        self.maker.is_hotspot() && self.runs == Runs::Compiled && !self.is_narrow()
    }

    pub fn swap_on_power(self, order: Swaps) -> OnPower {
        if let Some(openj9) = self.openj9() {
            return openj9.swap_on_power();
        }
        if self.is_narrow() {
            return OnPower { before: Some(Barrier::Full), stands: false, after: Some(Barrier::Full) };
        }
        match (self.runs, order) {
            (Runs::Interpreter, _) => {
                OnPower { before: Some(Barrier::Full), stands: false, after: Some(Barrier::Full) }
            }
            (_, Swaps::Volatile | Swaps::Unused) => OnPower { before: Some(Barrier::Full), stands: true, after: None },
            (_, Swaps::Acquire) => OnPower { stands: true, ..OnPower::default() },
            (_, Swaps::Release) => OnPower { before: Some(Barrier::Light), ..OnPower::default() },
            (_, Swaps::Plain) => OnPower::default(),
        }
    }

    /// What a fence is that isn't the full one: of loads, or of stores.
    pub fn fence_on_power(self, stays: Option<Stays>) -> Option<Barrier> {
        if let Some(openj9) = self.openj9() {
            return openj9.fence_on_power(stays);
        }
        match stays {
            Some(Stays::Return) if self.is_narrow() => None,
            Some(Stays::Return | Stays::Made) if self.runs == Runs::Interpreter => Some(Barrier::Light),
            Some(Stays::Return | Stays::Made) => None,
            None if self.is_narrow() => Some(Barrier::Full),
            Some(stays) if self.is_narrow() => self.store_fence(stays).first().copied(),
            _ if self.runs == Runs::Interpreter && stays != Some(Stays::Final) => Some(Barrier::Full),
            _ => Some(Barrier::Light),
        }
    }

    /// The one of loads on ARM.
    pub fn load_fence(self) -> Barrier {
        if self.maker.is_hotspot() && self.is_narrow() {
            Barrier::Full
        } else {
            Barrier::Loads
        }
    }

    /// Whether there is an `lwsync` before a monitor is taken.
    pub fn enters_behind_a_barrier_on_power(self) -> bool {
        self.maker.is_hotspot() && self.jdk < 25 && !self.is_narrow()
    }

    /// Whether there is a `sync` before one: see [`OpenJ9::enters_behind_a_sync_on_power`].
    pub fn enters_behind_a_sync_on_power(self) -> bool {
        self.openj9().is_some_and(OpenJ9::enters_behind_a_sync_on_power)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Without atomics C1's pair has no barrier before it, and the JVM's own, which the interpreter calls, has one.
    #[test]
    fn a_compare_and_swap_of_c1s_begins_with_no_barrier() {
        let made = |cpu, runs| Code { jdk: 21, cpu, ..Code::default() }.when(runs).swap(Swaps::Volatile, false);
        let (pair, own) = (made(Cpu::Pairs, Runs::Quick), made(Cpu::Pairs, Runs::Interpreter));
        assert_eq!((pair.before, pair.how.acquires, pair.how.releases), (&[][..], true, true));
        assert_eq!((own.before, own.how.acquires, own.how.releases), (FULL, false, false));
        assert_eq!((pair.after, own.after), (Some(Barrier::Full), Some(Barrier::Full)));
    }
}
