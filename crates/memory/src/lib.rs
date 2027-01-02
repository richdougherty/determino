//! A process's memory: bytes by address, zero until written. Five backends behind one interface. A load or a store is
//! of 1, 2, 4 or 8 bytes at an address that is a multiple of that, and is never seen in part.
//!
//! It knows nothing of who loads and stores. An inner part of [determino](https://github.com/richdougherty/determino),
//! without promises about its interface.
#![forbid(unsafe_code)]

pub mod arm;
pub mod art;
pub mod hotspot;
pub mod mapped;
mod on_power;
pub mod openj9;
pub mod pages;
pub mod power;
mod shown;
#[cfg(test)]
mod tests;
mod views;
pub mod width;

use crate::arm::{Arm, Atomic, Barrier, Deferred, Done, Known, Loads, Part as Bytes, Way};
use crate::hotspot::{Code, Cpu, FullBarriers, Maker, Runs, Stays};
use crate::mapped::Space;
use crate::on_power::*;
use crate::power::Power;
use crate::views::*;
pub use crate::width::ByteOrder;
use crate::width::Width;
use determino_base::sparse::Sparse;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Memory {
    /// What each byte holds: with the last backend, what was stored last.
    pub space: Space,
    backend: Backend,
    /// The processor's, while whoever drives has each load and store happen at once ([`Memory::in_order`]). It has seen all
    /// that was stored before, and is told of nothing but the threads that begin and end.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    aside: Option<Box<Backend>>,
    /// Threads whose next store is one of x86's that doesn't go by the thread's buffer (non-temporal).
    #[serde(default, skip_serializing_if = "BTreeSet::is_empty")]
    streams: BTreeSet<u32>,
}

/// A reference takes 4 bytes in memory, and has the address of its object without the lowest bits, which are always 0: so 4 bytes
/// are enough for 32 GB. That is how HotSpot and OpenJ9 keep them in a large heap.
pub const REFERENCE_SHIFT: u32 = 3;

/// The address that these bits in memory refer to.
#[inline]
pub fn reference_of(bits: i64) -> i64 {
    (bits as u32 as i64) << REFERENCE_SHIFT
}

/// How a load or a store is ordered with the thread's others.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Order {
    Plain,
    /// A load that later ones stay after, a store that earlier ones stay before.
    AcquireRelease,
    /// Java's volatile: that, and one order of all of them that everyone agrees on.
    Volatile,
}

/// How a compare-and-swap is ordered with the thread's others: Java's names for it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Swaps {
    Volatile,
    Acquire,
    Release,
    Plain,
    /// A volatile one in C2's code of which nobody takes what was there.
    Unused,
}

/// A load, a store or a compare-and-swap that a thread stands before.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Instruction {
    Load { at: u64, size: u8, order: Order, address: Known },
    Store { at: u64, size: u8, value: i64, order: Order, address: Known, known: Known },
    Swap(Swap),
}

/// If the old number is there, puts the new.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Swap {
    pub at: u64,
    pub size: u8,
    pub old: i64,
    pub new: i64,
    pub order: Swaps,
    /// It may fail for no reason.
    pub weak: bool,
    /// Its result is what was there, without a sign; if not, 1 if it stored and 0 if it didn't.
    pub tells: bool,
    /// Of its address.
    pub address: Known,
    /// Of the new number.
    pub known: Known,
}

impl Swap {
    /// As a volatile one, of an address and a number that are known. Tells what was there.
    pub fn whole(at: u64, size: u8, old: i64, new: i64) -> Swap {
        let known = Known::default();
        Swap { at, size, old, new, order: Swaps::Volatile, weak: false, tells: true, address: known, known }
    }

    fn did(&self, loaded: i64, stored: bool, known: Known) -> Swapped {
        Swapped { result: if self.tells { loaded } else { stored as i64 }, known, loaded, stored }
    }

    fn with(self, how: Atomic) -> arm::Swap {
        arm::Swap { old: self.old, new: self.new, known: self.known, how, tells: self.tells }
    }
}

/// What a compare-and-swap did.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Swapped {
    /// What the thread gets: see [`Swap::tells`].
    pub result: i64,
    /// When that was known.
    pub known: Known,
    /// What it found there, without a sign. That may be older than the last, and a weak one may find the old number and
    /// store nothing.
    pub loaded: i64,
    pub stored: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Backend {
    /// Each load and store happens at once, for everyone.
    Plain,
    /// x86's: a store waits in its thread's buffer, first in first out, and reaches memory later (Intel SDM 3A 8.2.2).
    StoreBuffers(Sparse<Vec<Waiting>>),
    /// A load may still see an older value than the last, unless something orders it after a newer one.
    Views(Views),
    /// A 64-bit ARM processor, with what HotSpot makes of Java's accesses for it: see `memory/arm.rs` and `memory/hotspot.rs`.
    Arm { arm: Arm, code: Codes },
    /// A POWER processor, with what HotSpot makes of Java's accesses for it: see `memory/power.rs` and `memory/hotspot.rs`.
    Power { power: Power, code: Codes },
}

/// A store in a store buffer.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Waiting {
    pub at: u64,
    pub size: u8,
    pub value: i64,
}

impl Waiting {
    /// Not a store: the thread has left this monitor by a plain store and gone on. Nobody else has that until all
    /// that the thread stored before has left its buffer.
    pub fn lets_go(lock: u64) -> Waiting {
        Waiting { at: lock, size: 0, value: 0 }
    }

    /// The monitor that it lets go, if it is that.
    pub fn leaves(&self) -> Option<u64> {
        (self.size == 0).then_some(self.at)
    }

    fn overlaps(&self, at: u64, size: u8) -> bool {
        self.at < at + size as u64 && at < self.at + self.size as u64
    }

    fn has_all_of(&self, at: u64, size: u8) -> bool {
        self.at <= at && at + size as u64 <= self.at + self.size as u64
    }
}

/// What one thread leaves for another that comes after it.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub enum Key {
    Lock(u64),
    End(u32),
    Permit(u32),
    Interrupt(u32),
    Meeting(u32),
    /// What a completion port tells of what was begun with this address.
    Told(u64),
}

/// A map as a list of pairs: JSON has only texts for keys.
pub mod pairs {
    use super::{BTreeMap, Deserialize, Serialize};
    use serde::{Deserializer, Serializer};

    pub fn serialize<K: Serialize, V: Serialize, S: Serializer>(m: &BTreeMap<K, V>, s: S) -> Result<S::Ok, S::Error> {
        m.iter().collect::<Vec<_>>().serialize(s)
    }

    pub fn deserialize<'d, K, V, D>(d: D) -> Result<BTreeMap<K, V>, D::Error>
    where
        K: Deserialize<'d> + Ord,
        V: Deserialize<'d>,
        D: Deserializer<'d>,
    {
        Ok(Vec::deserialize(d)?.into_iter().collect())
    }
}

fn number(space: &Space, a: u64, size: u8) -> i64 {
    if space.byte_order.is_big() {
        return number_of_big(space, a, size);
    }
    // Each length by itself: to gather the bytes one by one would make the processor wait for its own stores.
    let there = space.from(a);
    match size {
        1 => there.first_chunk().map(|b| u8::from_le_bytes(*b) as i64),
        2 => there.first_chunk().map(|b| u16::from_le_bytes(*b) as i64),
        4 => there.first_chunk().map(|b| u32::from_le_bytes(*b) as i64),
        _ => there.first_chunk().map(|b| i64::from_le_bytes(*b)),
    }
    .unwrap_or_else(|| (0..size as u64).filter_map(|i| Some((*space.from(a + i).first()? as i64) << (8 * i))).sum())
}

/// By itself, so that the loads of all other processors stay as fast as they are.
#[cold]
fn number_of_big(space: &Space, a: u64, size: u8) -> i64 {
    (a..a + size as u64).fold(0, |v, a| v << 8 | space.from(a).first().copied().unwrap_or(0) as i64)
}

/// What a waiting store has for a part of it, where the highest byte is first. By itself, as x86 has its own in a loop that
/// has to be fast.
#[cold]
fn part_of_big(w: &Waiting, a: u64, size: u8) -> i64 {
    let after = (w.at + w.size as u64).saturating_sub(a + size as u64);
    ((w.value as u64) >> (8 * after) & low(size)) as i64
}

/// A barrier that Java's code asks for by itself.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Fences {
    Full,
    Loads,
    Stores(Stays),
}

impl Fences {
    fn on_power(self, code: Code) -> Option<Barrier> {
        match self {
            Fences::Full => Some(Barrier::Full),
            Fences::Loads => code.fence_on_power(None),
            Fences::Stores(stays) => code.fence_on_power(Some(stays)),
        }
    }
}

/// What makes the code: one for all threads, or what each has.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Codes {
    all: Code,
    /// Of each thread, what runs the method that it is in. None: the same for all.
    by_thread: Option<Sparse<Runs>>,
}

impl Codes {
    fn of(&self, thread: u32) -> Code {
        let own = self.by_thread.as_ref().and_then(|b| b.get(thread));
        self.all.when(own.copied().unwrap_or(self.all.runs))
    }
}

/// Bytes from this place on, in pieces that no load finds half: as many at once as the place is a multiple of, up to 8.
fn pieces(at: u64, bytes: &[u8]) -> impl Iterator<Item = (u64, &[u8])> {
    let (mut at, mut left) = (at, bytes);
    std::iter::from_fn(move || {
        let size = [8, 4, 2, 1].into_iter().find(|n| at.is_multiple_of(*n as u64) && left.len() >= *n)?;
        let (piece, rest) = left.split_at(size);
        (at, left) = (at + size as u64, rest);
        Some((at - size as u64, piece))
    })
}

fn number_of(bytes: &[u8]) -> i64 {
    let mut all = [0; 8];
    all[..bytes.len()].copy_from_slice(bytes);
    i64::from_le_bytes(all)
}

impl Memory {
    pub fn plain() -> Memory {
        Memory { space: Space::default(), backend: Backend::Plain, aside: None, streams: BTreeSet::new() }
    }

    /// Whether each store is seen by all at once, as on no real processor.
    pub fn is_plain(&self) -> bool {
        matches!(self.backend, Backend::Plain)
    }

    pub fn x86() -> Memory {
        Memory {
            space: Space::default(),
            backend: Backend::StoreBuffers(Sparse::default()),
            aside: None,
            streams: BTreeSet::new(),
        }
    }

    /// IBM's z/Architecture. As on x86 only a load can come before an earlier store. But a processor loads nothing from a
    /// place until all its own stores to that place are in storage (Principles of Operation, "Storage-Operand Store
    /// References"), where x86's takes it out of the buffer.
    pub fn s390x() -> Memory {
        let mut memory = Memory::x86();
        memory.space.byte_order = ByteOrder::Big;
        memory
    }

    /// Which byte of a number is first.
    pub fn byte_order(&self) -> ByteOrder {
        self.space.byte_order
    }

    /// The only one that has the highest byte first.
    fn is_s390x(&self) -> bool {
        self.space.byte_order.is_big()
    }

    pub fn views() -> Memory {
        Memory {
            space: Space::default(),
            backend: Backend::Views(Views::default()),
            aside: None,
            streams: BTreeSet::new(),
        }
    }

    pub fn arm(runs: Runs) -> Memory {
        Memory::arm_with(runs, Cpu::default())
    }

    pub fn arm_with(runs: Runs, cpu: Cpu) -> Memory {
        let arm = if cpu == Cpu::RiscV { Arm::riscv() } else { Arm::default() };
        Memory {
            space: Space::default(),
            backend: Backend::Arm {
                arm,
                code: Codes { all: Code { runs, jdk: 21, cpu, ..Code::default() }, by_thread: None },
            },
            aside: None,
            streams: BTreeSet::new(),
        }
    }

    /// The processor's, also while it is set aside.
    fn own(&self) -> &Backend {
        self.aside.as_deref().unwrap_or(&self.backend)
    }

    fn own_mut(&mut self) -> &mut Backend {
        self.aside.as_deref_mut().unwrap_or(&mut self.backend)
    }

    /// From now on each load and store happens at once, for everyone, as if there were one processor; or again as the
    /// processor does it. Each of them allows the one order that there is then, and leaves out all others.
    ///
    /// It takes a memory that was settled, and gives one. So neither side knows anything of the other's time.
    pub fn in_order(&mut self, on: bool) {
        debug_assert!(self.put_off(0).is_empty(), "it wasn't settled");
        match (on, self.aside.take()) {
            (true, None) => self.aside = Some(Box::new(std::mem::replace(&mut self.backend, Backend::Plain))),
            (true, aside) => self.aside = aside,
            (false, None) => {}
            (false, Some(own)) => {
                self.backend = *own;
                self.settle();
                if let Backend::Power { power, .. } = &mut self.backend {
                    power.begins_anew();
                }
            }
        }
    }

    /// Whether each thread has a view of its own of what was stored, also while that is set aside.
    pub fn has_views(&self) -> bool {
        matches!(self.own(), Backend::Views(_))
    }

    pub fn is_in_order(&self) -> bool {
        self.aside.is_some()
    }

    pub fn is_riscv(&self) -> bool {
        matches!(self.own(), Backend::Arm { arm, .. } if arm.is_riscv())
    }

    /// Whether C2's full fence on RISC-V orders stores before loads and nothing else.
    pub fn set_weak_fence(&mut self, weak: bool) {
        if let (true, Backend::Arm { code, .. }) = (self.is_riscv(), self.own_mut()) {
            code.all.weak_fence = weak;
        }
    }

    /// What a JVM of this version makes for the processor.
    pub fn for_jdk(&mut self, version: u32) {
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            code.all.jdk = version;
            code.all.bare = version >= 25;
        }
    }

    /// Whether the interpreter of 32-bit ARM leaves out the barrier for final fields.
    pub fn set_bare_final_fields(&mut self, bare: bool) {
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            code.all.bare = bare;
        }
    }

    /// The JVM is one for 32 bits: on ARM that is another port of HotSpot, with other barriers. No for a processor that
    /// has none.
    pub fn enable_32_bits(&mut self) -> bool {
        if self.is_s390x() || self.is_riscv() {
            return false;
        }
        self.space.has_32_bits();
        match self.own_mut() {
            Backend::Arm { code, .. } => code.all.cpu = Cpu::Narrow,
            Backend::Power { code, .. } => return code.all.cpu == Cpu::Narrow,
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => {}
        }
        true
    }

    /// Whether the processor has 32 bits and no more.
    pub fn is_of_32_bits(&self) -> bool {
        matches!(self.own(), Backend::Power { code, .. } if code.all.cpu == Cpu::Narrow)
    }

    /// What C2 does about full barriers.
    pub fn full_barriers(&self) -> FullBarriers {
        match self.own() {
            Backend::StoreBuffers(_) => FullBarriers::Last,
            Backend::Arm { code, .. } | Backend::Power { code, .. } if code.all.cpu == Cpu::Narrow => {
                FullBarriers::Last
            }
            Backend::Power { .. } => FullBarriers::BeforeLoads,
            Backend::Plain | Backend::Views(_) | Backend::Arm { .. } => FullBarriers::All,
        }
    }

    /// Whether an interpreter may run here that has a barrier of stores where it leaves a method or has made an object:
    /// HotSpot's and OpenJ9's for ARM and POWER do. The thread asks for it only then, so that elsewhere these stay steps of
    /// their own.
    pub fn interpreter_fences_returns(&self) -> bool {
        match self.own() {
            Backend::Arm { code, .. } | Backend::Power { code, .. } => {
                code.by_thread.is_some() || code.all.runs == Runs::Interpreter || code.all.maker == Maker::Art
            }
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => false,
        }
    }

    /// Whether all code here is the interpreter's, the JDK's too.
    pub fn is_all_interpreted(&self) -> bool {
        match self.own() {
            Backend::Arm { code, .. } | Backend::Power { code, .. } => {
                code.by_thread.is_none() && code.all.runs == Runs::Interpreter
            }
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => false,
        }
    }

    /// Whether this JVM's instructions for the processor are here. OpenJ9's are where they differ from JVM to JVM: not for
    /// one of 32 bits, nor for RISC-V. Android's are for x86 and ARM of 64 bits.
    pub fn has_instructions_of(&self, maker: Maker) -> bool {
        match maker {
            Maker::HotSpot => true,
            Maker::OpenJ9 => !self.is_riscv() && !self.is_of_narrow_code(),
            Maker::Art => self.power().is_none() && !self.is_riscv() && !self.is_s390x() && !self.is_of_narrow_code(),
        }
    }

    fn is_of_narrow_code(&self) -> bool {
        matches!(self.own(), Backend::Arm { code, .. } | Backend::Power { code, .. } if code.all.cpu == Cpu::Narrow)
    }

    /// The JVM that makes the code for the processor.
    pub fn set_maker(&mut self, maker: Maker) {
        debug_assert!(self.has_instructions_of(maker));
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            code.all.maker = maker;
        }
    }

    /// Whether it asks what each thread runs.
    pub fn is_mixed(&self) -> bool {
        matches!(self.own(), Backend::Arm { code, .. } | Backend::Power { code, .. } if code.by_thread.is_some())
    }

    /// Whether this thread's next store is one that doesn't wait behind its earlier stores.
    pub fn set_streams(&mut self, thread: u32, on: bool) {
        if on {
            self.streams.insert(thread);
        } else if !self.streams.is_empty() {
            self.streams.remove(&thread);
        }
    }

    /// Whether a store of the thread's to this place can reach memory now, before those that wait: it is such a store,
    /// and none of those is to the same 8 bytes. Without one that waits it makes no difference.
    fn can_stream(&self, thread: u32, a: u64) -> bool {
        let waiting = self.waiting(thread);
        self.streams.contains(&thread)
            && waiting.iter().any(|w| w.leaves().is_none())
            && waiting.iter().all(|w| w.leaves().is_some() || w.at / 8 != a / 8)
    }

    /// What this thread runs from now on.
    pub fn set_code(&mut self, thread: u32, runs: Runs) {
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            let Codes { all, by_thread: Some(by) } = code else { return };
            while by.ever() <= thread {
                by.push(all.runs);
            }
            *by.living_mut(thread) = runs;
        }
    }

    /// Of the machine that it is in, by the name that Java has for it.
    pub fn architecture(&self, width: Width) -> &'static str {
        match (self.own(), width) {
            (Backend::Arm { arm, .. }, _) if arm.is_riscv() => "riscv64",
            (Backend::Arm { .. }, Width::Bits64) => "aarch64",
            (Backend::Arm { .. }, Width::Bits32) => "arm",
            _ if self.is_of_32_bits() => "arm",
            (Backend::Power { .. }, _) => "ppc64le",
            _ if self.is_s390x() => "s390x",
            (_, Width::Bits64) => "amd64",
            (_, Width::Bits32) => "i386",
        }
    }

    /// Which model it is, by the name that [`Memory::named`] has for it, without what follows a hyphen there.
    pub fn model(&self) -> &'static str {
        match self.own() {
            Backend::Plain => "plain",
            Backend::StoreBuffers(_) if self.is_s390x() => "s390x",
            Backend::StoreBuffers(_) => "x86",
            Backend::Views(v) if v.jam => "jam",
            Backend::Views(_) => "views",
            Backend::Arm { arm, .. } if arm.is_riscv() => "riscv",
            Backend::Arm { .. } => "arm",
            Backend::Power { .. } if self.is_of_32_bits() => "armv7",
            Backend::Power { .. } => "power",
        }
    }

    /// What Java's access modes allow, whatever the processor.
    pub fn jam() -> Memory {
        let views = Views { jam: true, ..Views::default() };
        Memory { space: Space::default(), backend: Backend::Views(views), aside: None, streams: BTreeSet::new() }
    }

    pub fn named(name: &str) -> Option<Memory> {
        match name {
            "plain" => Some(Memory::plain()),
            "x86" => Some(Memory::x86()),
            "s390x" => Some(Memory::s390x()),
            "views" => Some(Memory::views()),
            "jam" => Some(Memory::jam()),
            _ => {
                let mixed = name.strip_suffix("-mixed");
                let (cpu, runs) = match mixed.or(name.strip_suffix("-interpreted")) {
                    Some(cpu) => (cpu, Runs::Interpreter),
                    None => (name, Runs::Compiled),
                };
                let cpu = match cpu {
                    "power" | "armv7" => {
                        let cpu = if cpu == "armv7" { Cpu::Narrow } else { Cpu::default() };
                        let all = Code { runs, jdk: 21, cpu, ..Code::default() };
                        let code = Codes { all, by_thread: mixed.map(|_| Sparse::default()) };
                        let power = if cpu == Cpu::Narrow { Power::of_armv7() } else { Power::default() };
                        let backend = Backend::Power { power, code };
                        return Some(Memory {
                            space: Space::default(),
                            backend,
                            aside: None,
                            streams: BTreeSet::new(),
                        });
                    }
                    "arm" => Cpu::Atomics,
                    "arm-8.0" => Cpu::Pairs,
                    "arm-neoverse" => Cpu::Neoverse,
                    "riscv" => Cpu::RiscV,
                    _ => return None,
                };
                let mut memory = Memory::arm_with(runs, cpu);
                if let (Backend::Arm { code, .. }, Some(_)) = (&mut memory.backend, mixed) {
                    code.by_thread = Some(Sparse::default());
                }
                Some(memory)
            }
        }
    }

    /// What is in memory itself, whatever waits in a buffer; a number without a sign.
    pub fn at(&self, a: u64, size: u8) -> i64 {
        number(&self.space, a, size)
    }

    fn put(&mut self, a: u64, size: u8, v: i64) {
        let v = self.space.byte_order.as_little(v, size);
        match size {
            1 => self.space.put(a, &(v as u8).to_le_bytes()),
            2 => self.space.put(a, &(v as u16).to_le_bytes()),
            4 => self.space.put(a, &(v as u32).to_le_bytes()),
            _ => self.space.put(a, &v.to_le_bytes()),
        }
    }

    /// The kernel stores by itself what a thread began to read. Who takes the key has seen it, and whoever hears of it from
    /// that one.
    pub fn store_by_kernel(&mut self, at: u64, bytes: &[u8], key: Key) {
        if let Backend::Views(v) = &mut self.backend {
            for (a, b) in (at..).zip(bytes) {
                let (part, was) = (Part::of(a, 1), number(&self.space, a / 8 * 8, 8) as u64);
                v.stored_elsewhere(part, was, *b as i64);
                self.space.put(a, &[*b]);
                if let Some(h) = v.history.get(&part.cell) {
                    let seen = v.handed.entry(key).or_default().0.get_or_default(part.cell);
                    part.bytes().for_each(|b| seen[b] = h.len() as u32 - 1);
                }
            }
        }
        self.all_have(None, at, bytes);
        self.space.put(at, bytes);
    }

    /// The kernel changes a file that is mapped here, for a thread of this process or for another process.
    pub fn kernel_stores(&mut self, thread: Option<u32>, at: u64, bytes: &[u8]) {
        self.stores_at_once(thread, at, bytes, Space::put_by_kernel);
    }

    /// Another process changed a file that is mapped here: a load may still see what was there before.
    pub fn other_process_stores(&mut self, at: u64, bytes: &[u8]) {
        if matches!(self.backend, Backend::Views(_)) {
            return self.kernel_stores(None, at, bytes);
        }
        for (a, b) in pieces(at, bytes) {
            let (part, value) = (Bytes::of(a, b.len() as u8), number_of(b));
            let last = |cell| number(&self.space, 8 * cell, 8) as u64;
            match &mut self.backend {
                Backend::Arm { arm, .. } => arm.stored_elsewhere(part, value, last(part.cell)),
                Backend::Power { power, .. } => power.stored_elsewhere(part, value, &last),
                Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => break,
            }
            self.space.put_by_kernel(a, b);
        }
        self.space.put_by_kernel(at, bytes);
    }

    /// Another process has mapped a file that this one has, so that one more thread or more stores there.
    pub fn shares_files(&mut self) {
        let from = self.space.first_of_files() / 8;
        let space = &self.space;
        match self.aside.as_deref_mut().unwrap_or(&mut self.backend) {
            Backend::Arm { arm, .. } => arm.shares_from(from),
            Backend::Power { power, .. } => power.shares_from(from, &|cell| number(space, 8 * cell, 8) as u64),
            Backend::Views(v) => v.several = true,
            Backend::Plain | Backend::StoreBuffers(_) => {}
        }
        self.settles();
    }

    /// Whether an atomic instruction is between its load and its store in a mapped file.
    pub fn is_within_a_swap_of_a_file(&self) -> bool {
        matches!(&self.backend, Backend::Arm { arm, .. } if arm.keeps_any(self.space.first_of_files() / 8))
    }

    /// The thread called the kernel, which waits for other processes, or has a lock with them: it sees what they had
    /// stored to mapped files by then.
    pub fn calls_kernel(&mut self, thread: u32) {
        match &mut self.backend {
            Backend::Arm { arm, .. } => arm.sees_elsewhere(thread),
            Backend::Power { power, .. } => power.sees_elsewhere(thread),
            Backend::Views(v) => v.sees_elsewhere(thread),
            Backend::Plain | Backend::StoreBuffers(_) => {}
        }
    }

    /// Whoever looks at the world from outside puts these there, for all threads at once: no load gives what was there before.
    pub fn debugger_stores(&mut self, at: u64, bytes: &[u8]) {
        for (a, b) in (at..).zip(bytes) {
            let (part, value) = (Bytes::of(a, 1), *b as i64);
            match &mut self.backend {
                Backend::Views(v) => v.had_always(Part::of(a, 1), value),
                Backend::Arm { arm, .. } => arm.init_bytes(part, value),
                Backend::Power { power, .. } => {
                    power.init_bytes(part, value, &|cell| number(&self.space, 8 * cell, 8) as u64)
                }
                Backend::Plain | Backend::StoreBuffers(_) => {}
            }
            self.space.put(a, &[*b]);
        }
    }

    /// The thread stores all of these in one step, and in memory at once: whoever loads them later sees all.
    pub fn thread_stores(&mut self, thread: u32, at: u64, bytes: &[u8]) {
        self.stores_at_once(Some(thread), at, bytes, Space::put);
    }

    fn stores_at_once(&mut self, thread: Option<u32>, at: u64, bytes: &[u8], put: fn(&mut Space, u64, &[u8])) {
        if let Backend::Views(v) = &mut self.backend {
            for (a, b) in pieces(at, bytes) {
                let was = number(&self.space, a / 8 * 8, 8) as u64;
                let part = Part::of(a, b.len() as u8);
                match thread {
                    Some(t) => v.store(t, part, was, number_of(b), Order::Plain),
                    None => v.stored_elsewhere(part, was, number_of(b)),
                }
                put(&mut self.space, a, b);
            }
        }
        self.all_have(thread, at, bytes);
        put(&mut self.space, at, bytes);
    }

    /// The kernel puts these there, by a call of this thread. Simple: on ARM and POWER every thread has them then.
    fn all_have(&mut self, by: Option<u32>, at: u64, bytes: &[u8]) {
        for (a, b) in pieces(at, bytes) {
            let part = Bytes::of(a, b.len() as u8);
            match &mut self.backend {
                Backend::Arm { arm, .. } => arm.kernel_write(part, number_of(b), by),
                Backend::Power { power, .. } => {
                    power.is_put(part, number_of(b), by, &|cell| number(&self.space, 8 * cell, 8) as u64)
                }
                Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => return,
            }
        }
        // What was on its way comes before what is put there now.
        self.settles();
    }

    /// The thread's stores that haven't reached memory, oldest first.
    pub fn waiting(&self, thread: u32) -> &[Waiting] {
        match &self.backend {
            Backend::StoreBuffers(b) => b.get(thread).map_or(&[], |b| b),
            Backend::Plain | Backend::Views(_) | Backend::Arm { .. } | Backend::Power { .. } => &[],
        }
    }

    /// The newest of the thread's waiting stores to any of these bytes.
    /// Not a part of its callers: with their own code around it the search takes a tenth longer.
    #[inline(never)]
    fn newest(&self, thread: u32, a: u64, size: u8) -> Option<&Waiting> {
        self.waiting(thread).iter().rev().find(|w| w.overlaps(a, size))
    }

    /// Can the thread load this now? Not if a waiting store has only a part of it: the processor then waits until that
    /// has reached memory (Intel's optimization manual on store forwarding). On s390x it waits for any: see [`Memory::s390x`].
    pub fn can_load_unsplit(&self, thread: u32, a: u64, size: u8) -> bool {
        self.newest(thread, a, size).is_none_or(|w| w.has_all_of(a, size) && !self.is_s390x())
    }

    /// How many older values than the last a load may see.
    pub fn older(&self, thread: u32, a: u64, size: u8, order: Order, base: i64) -> usize {
        match &self.backend {
            Backend::Views(v) => v.choices(thread, Part::of(a, size), order, base).len() - 1,
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Arm { .. } | Backend::Power { .. } => 0,
        }
    }

    /// Whether a load can see another value than the last that a thread has stored.
    pub fn can_see_older(&self) -> bool {
        !matches!(self.backend, Backend::Plain)
    }

    /// The other threads with stores to just these bytes in their buffers, or put off, each as often as it has one. None:
    /// another store there has only some of the bytes or more, or it is an atomic instruction.
    pub fn waits_elsewhere(&self, t: u32, a: u64, size: u8) -> Option<Vec<u32>> {
        let threads: Vec<u32> = match &self.backend {
            Backend::StoreBuffers(b) => b.numbers().collect(),
            Backend::Arm { arm, .. } => arm.threads().collect(),
            Backend::Power { power, .. } => power.threads().collect(),
            Backend::Plain | Backend::Views(_) => vec![],
        };
        let mut all = vec![];
        for o in threads.into_iter().filter(|o| *o != t) {
            let buffered = self.waiting(o).iter().filter(|w| w.overlaps(a, size)).map(|w| w.at == a && w.size == size);
            let put_off = self.put_off(o).iter().filter_map(|d| match d {
                Deferred::Store { part, .. } => part.over(Bytes::of(a, size)).then_some(*part == Bytes::of(a, size)),
                Deferred::Swap { load, .. } => load.part.over(Bytes::of(a, size)).then_some(false),
                Deferred::Barrier(_) | Deferred::Load(_) | Deferred::LetsGo(_) | Deferred::Frees(_) => None,
            });
            for is_whole in buffered.chain(put_off) {
                all.push(is_whole.then_some(o)?);
            }
        }
        Some(all)
    }

    /// How many of the stores to these bytes came after the one that a load sees if it is done in this way. None: that isn't known.
    #[allow(clippy::too_many_arguments)]
    pub fn newer(
        &self,
        t: u32,
        a: u64,
        size: u8,
        order: Order,
        base: i64,
        address: Known,
        way: usize,
    ) -> Option<usize> {
        match &self.backend {
            Backend::Views(v) => v.newer(t, Part::of(a, size), order, base, way),
            Backend::Arm { arm, code } => {
                let (part, made) = (Bytes::of(a, size), code.of(t).load(order));
                let ways = arm.reads(t, part, address, made.before, made.how, self.cell(part.cell));
                ways.get(way).map(|r| arm.skips(part, r))
            }
            // Simple: what came to the thread and what it takes of that isn't told apart.
            Backend::Power { power, .. } if way == 0 => power.newer(t, Bytes::of(a, size)),
            Backend::Power { .. } => None,
            Backend::Plain | Backend::StoreBuffers(_) => Some(0),
        }
    }

    /// A number without a sign, as the thread sees it: its own waiting stores first; and so many stores older than the
    /// last. The base is the reference that the address was made from, or 0; `leads`: what it loads is one.
    #[allow(clippy::too_many_arguments)]
    pub fn load(&mut self, thread: u32, a: u64, size: u8, order: Order, base: i64, leads: bool, older: usize) -> i64 {
        let last = self.latest_value(thread, a, size);
        match &mut self.backend {
            Backend::Views(v) => v.load(thread, Part::of(a, size), order, base, older, leads, last),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Arm { .. } | Backend::Power { .. } => last,
        }
    }

    /// What a plain load gives if there is one way to do it now, and doing it leaves nothing behind: so it is where a load can't
    /// see an older value.
    #[inline]
    pub fn loaded_at_once(&self, thread: u32, a: u64, size: u8) -> Option<i64> {
        let is_newest = matches!(self.backend, Backend::Plain | Backend::StoreBuffers(_));
        let can = is_newest && self.space.is_there(a, size as u64);
        can.then(|| match self.newest(thread, a, size) {
            None => Some(self.at(a, size)),
            Some(_) => self.can_load_unsplit(thread, a, size).then(|| self.latest_value(thread, a, size)),
        })?
    }

    /// The newest that the thread can see, changing nothing: what the kernel reads for it, and what a point or a report
    /// looks at. It says nothing of whether the thread could load it now: [`Memory::can_load_unsplit`] does.
    pub fn latest_value(&self, thread: u32, a: u64, size: u8) -> i64 {
        if let Backend::Power { power, .. } = &self.backend {
            if let Some(cell) = power.seen(thread, a / 8) {
                return Bytes::of(a, size).cut(cell);
            }
        }
        match self.newest(thread, a, size) {
            None => self.at(a, size),
            Some(w) if !w.has_all_of(a, size) => self.put_together(thread, a, size),
            Some(w) if self.is_s390x() => part_of_big(w, a, size),
            Some(w) => ((w.value as u64) >> (8 * (a - w.at)) & low(size)) as i64,
        }
    }

    /// The same where the newest waiting store has only a part of it: the rest comes from older ones and from memory. No
    /// load of the thread's does this, see [`Memory::can_load_unsplit`]; but who looks on may ask before the store is done.
    #[cold]
    fn put_together(&self, thread: u32, a: u64, size: u8) -> i64 {
        let mut all = [0; 8];
        all[..size as usize].copy_from_slice(&self.latest_bytes(thread, a, size as usize));
        self.space.byte_order.as_little(i64::from_le_bytes(all), size)
    }

    /// That of many bytes from an address on.
    pub fn latest_bytes(&self, thread: u32, from: u64, count: usize) -> Vec<u8> {
        if let Backend::Power { .. } = &self.backend {
            return (from..from + count as u64).map(|a| self.latest_value(thread, a, 1) as u8).collect();
        }
        let mut all = self.bytes(from, count);
        for w in self.waiting(thread).iter().filter(|w| w.at < from + count as u64 && w.at + w.size as u64 > from) {
            for (a, b) in
                (w.at..w.at + w.size as u64).zip(self.space.byte_order.as_little(w.value, w.size).to_le_bytes())
            {
                if let Some(to) = a.checked_sub(from).and_then(|i| all.get_mut(i as usize)) {
                    *to = b;
                }
            }
        }
        all
    }

    /// Does a plain store if there is one way to do it now, and it is into the process's own memory: what goes into a mapped file
    /// has to go to the file too. `room`: so many stores of the thread may wait at most.
    #[inline]
    pub fn stored_at_once(&mut self, thread: u32, a: u64, size: u8, value: i64, room: usize) -> bool {
        let has_one = match &self.backend {
            Backend::Plain => true,
            Backend::StoreBuffers(_) => self.waiting(thread).len() < room && !self.can_stream(thread, a),
            Backend::Views(_) | Backend::Arm { .. } | Backend::Power { .. } => false,
        };
        let can = has_one && self.space.is_own(a) && self.space.is_there(a, size as u64);
        if can {
            self.store(thread, a, size, value, Order::Plain);
        }
        can
    }

    /// Moves so many bytes, if memory has one value for each and a store is there for all at once, and both places are in the
    /// process's own memory.
    pub fn copied_at_once(&mut self, from: u64, to: u64, bytes: u64) -> bool {
        let is_own = |a: u64| self.space.is_own(a) && self.space.is_own(a + bytes) && self.space.is_there(a, bytes);
        let can = matches!(self.backend, Backend::Plain) && is_own(from) && is_own(to);
        if can {
            let moved = self.bytes(from, bytes as usize);
            self.space.put(to, &moved);
        }
        can
    }

    pub fn store(&mut self, thread: u32, a: u64, size: u8, value: i64, order: Order) {
        match &mut self.backend {
            Backend::Plain => {}
            Backend::Arm { .. } | Backend::Power { .. } => unreachable!("they have `write`"),
            Backend::StoreBuffers(b) => {
                b.or_default(thread).push(Waiting { at: a, size, value });
                return;
            }
            Backend::Views(views) => {
                let was = number(&self.space, a / 8 * 8, 8) as u64;
                views.store(thread, Part::of(a, size), was, value, order)
            }
        }
        self.put(a, size, value);
    }

    /// Compare and swap, in one step, on the last value, and as volatile. Gives what was there.
    pub fn swap(&mut self, thread: u32, a: u64, size: u8, old: i64, new: i64) -> i64 {
        self.swap_as(thread, (a, size), old, new, (Order::Volatile, Order::Volatile))
    }

    /// Its load and its store are ordered so.
    fn swap_as(&mut self, thread: u32, (a, size): (u64, u8), old: i64, new: i64, order: (Order, Order)) -> i64 {
        // The thread's buffer is empty: it waited for that.
        let was = self.load(thread, a, size, order.0, 0, false, 0);
        if was as u64 != old as u64 & low(size) {
            return was;
        }
        let p = Part::of(a, size);
        let cell = self.at(8 * p.cell, 8) as u64;
        if let Backend::Views(v) = &mut self.backend {
            v.store(thread, p, cell, new, order.1);
            v.thread(thread);
            if order.1 == Order::Volatile {
                v.agree(thread);
            }
        }
        self.put(a, size, new);
        was
    }

    /// Bytes that no other thread has the address of yet.
    pub fn fill(&mut self, at: u64, bytes: &[u8]) {
        self.space.put(at, bytes);
    }

    /// Whole pages in which nothing is any more, right after memory has settled: noughts, and nobody has seen anything there.
    pub fn gives_back(&mut self, from: u64, to: u64) {
        self.space.own.clear(from, to);
    }

    /// How many ways there are for a barrier, this one or the full one: on POWER a `sync` may take its time.
    pub fn ways_to_fence(&self, thread: u32, kind: Fences) -> usize {
        match &self.backend {
            Backend::Power { power, code }
                if matches!(kind.on_power(code.of(thread)), Some(Barrier::Full | Barrier::Stores)) =>
            {
                let splits = power.can_go_on(thread) && !power.is_calm();
                1 + splits as usize
            }
            Backend::Plain
            | Backend::StoreBuffers(_)
            | Backend::Views(_)
            | Backend::Arm { .. }
            | Backend::Power { .. } => 1,
        }
    }

    pub fn fence_of(&mut self, thread: u32, kind: Fences, way: usize) {
        if let Backend::Power { power, code } = &mut self.backend {
            let last = |cell| number(&self.space, 8 * cell, 8) as u64;
            if let Some(kind) = kind.on_power(code.of(thread)) {
                // Nobody waits for a light one: it goes on its way like a store.
                let n = power.barrier(thread, kind, &last);
                if let (Some(n), true) = (n, kind != Barrier::Light && way == 0) {
                    power.brings_to_all(n, &last);
                }
            }
            return self.settles();
        }
        match kind {
            Fences::Full => match &mut self.backend {
                Backend::Arm { arm, code } => arm.barrier(thread, code.of(thread).full_fence()),
                Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) | Backend::Power { .. } => {
                    self.fence(thread)
                }
            },
            Fences::Loads => self.load_fence(thread),
            Fences::Stores(stays) => self.store_fence(thread, stays),
        }
    }

    /// Stores that all threads have on POWER are in memory.
    fn settles(&mut self) {
        let Backend::Power { power, .. } = &mut self.backend else { return };
        for (part, value) in power.settled() {
            self.put(part.at(), part.size(), value);
        }
    }

    pub fn fence(&mut self, thread: u32) {
        match &mut self.backend {
            Backend::Views(v) => v.fence(thread),
            Backend::Arm { arm, .. } => arm.barrier(thread, Barrier::Full),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Power { .. } => {}
        }
    }

    /// Earlier loads stay before whatever comes later.
    pub fn load_fence(&mut self, thread: u32) {
        match &mut self.backend {
            Backend::Views(v) => v.load_fence(thread),
            Backend::Arm { arm, code } => arm.barrier(thread, code.of(thread).load_fence()),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Power { .. } => {}
        }
    }

    /// Whether stores never overtake each other, so that a fence of stores does nothing.
    pub fn keeps_stores_in_order(&self) -> bool {
        matches!(self.backend, Backend::Plain | Backend::StoreBuffers(_))
    }

    /// Whether a full fence of this thread does nothing now: no store of it waits, and no load can be early or late.
    pub fn has_nothing_to_fence(&self, thread: u32) -> bool {
        match self.backend {
            Backend::Plain => true,
            Backend::StoreBuffers(_) => self.waiting(thread).is_empty(),
            Backend::Views(_) | Backend::Arm { .. } | Backend::Power { .. } => false,
        }
    }

    /// Earlier stores stay before later ones, and maybe loads. Simple: with views they always do.
    pub fn store_fence(&mut self, thread: u32, stays: Stays) {
        match &mut self.backend {
            Backend::Views(v) => v.store_fence(thread, stays),
            Backend::Arm { arm, code } => {
                code.of(thread).store_fence(stays).iter().for_each(|b| arm.barrier(thread, *b));
            }
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Power { .. } => {}
        }
    }

    /// Whether the end of a constructor is for the object's final fields, as in Java's rules: then it is told by `freeze`.
    pub fn freezes_fields(&self) -> bool {
        matches!(&self.backend, Backend::Views(v) if v.jam)
    }

    /// The end of a constructor: where the object is, and of each of its final fields where it begins and how long it is.
    pub fn freeze(&mut self, thread: u32, object: i64, fields: Vec<(u64, u8)>) {
        if let Backend::Views(v) = self.own_mut() {
            v.freeze(thread, object, fields);
        }
    }

    /// What the thread has seen is seen by whoever takes this key later.
    pub fn release_key(&mut self, thread: u32, key: Key) {
        if let Backend::Arm { arm, .. } = &mut self.backend {
            arm.has_let_go(thread);
        }
        match (self.own_mut(), key) {
            (Backend::Power { power, .. }, Key::End(_)) => {
                power.ends(thread);
                self.settles();
            }
            (Backend::Arm { arm, .. }, Key::End(_)) => arm.ends(thread),
            _ => {}
        }
        if let Backend::Views(v) = &mut self.backend {
            let (seen, before) = (v.thread(thread).view.clone(), v.thread(thread).before.clone());
            if matches!(key, Key::End(_)) {
                v.threads.retain(|t, _| t != thread);
            }
            let handed = v.handed.entry(key).or_default();
            join(&mut handed.0, &seen);
            join(&mut handed.1, &before);
        }
    }

    /// The thread has ended: `release_key` said what it leaves, and nothing else is kept of it.
    pub fn forget_thread(&mut self, thread: u32) {
        debug_assert!(self.at_rest(thread));
        self.streams.remove(&thread);
        if let Backend::StoreBuffers(b) = &mut self.backend {
            b.retain(|t, _| t != thread);
        }
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            code.by_thread.iter_mut().for_each(|by| by.retain(|t, _| t != thread));
        }
    }

    /// The thread comes after the ends of all that have ended.
    pub fn take_all_ends(&mut self, thread: u32) {
        // For all but the views one is as good as all.
        self.take(thread, Key::End(u32::MAX));
        if let Backend::Views(v) = &mut self.backend {
            let (mut seen, mut before) = (View::new(), View::new());
            for (_, handed) in v.handed.range(Key::End(0)..=Key::End(u32::MAX)) {
                join(&mut seen, &handed.0);
                join(&mut before, &handed.1);
            }
            join(&mut v.thread(thread).view, &seen);
            join(&mut v.thread(thread).before, &before);
        }
    }

    /// The one makes the other stand still for a moment: each has seen from here on what the other had.
    pub fn synchronize_threads(&mut self, one: u32, other: u32) {
        for (from, to) in [(one, other), (other, one)] {
            self.release_key(from, Key::Meeting(from));
            self.take(to, Key::Meeting(from));
        }
    }

    pub fn take(&mut self, thread: u32, key: Key) {
        // Whoever takes something does it by an atomic instruction.
        if let Backend::Arm { arm, .. } = &mut self.backend {
            arm.sees_all(thread);
        }
        // All that is told so had reached everyone before.
        if let Backend::Power { power, .. } = &mut self.backend {
            power.sees_all(thread);
        }
        if let Backend::Views(v) = &mut self.backend {
            let handed = v.handed.get(&key).cloned().unwrap_or_default();
            join(&mut v.thread(thread).view, &handed.0);
            join(&mut v.thread(thread).before, &handed.1);
        }
    }

    /// It takes that, and nobody else will.
    pub fn take_last(&mut self, thread: u32, key: Key) {
        self.take(thread, key);
        if let Backend::Views(v) = &mut self.backend {
            v.handed.remove(&key);
        }
    }

    pub fn remember(&mut self, thread: u32) {
        if let Backend::Arm { arm, .. } = self.own_mut() {
            arm.start_tracking(thread);
        }
        if let Backend::Power { power, .. } = self.own_mut() {
            power.notes(thread);
        }
        if let Backend::Views(v) = self.own_mut() {
            let s = v.thread(thread);
            s.remembered.push(s.view.clone());
        }
    }

    /// What the thread has seen since it last remembered, all have.
    pub fn publish(&mut self, thread: u32) {
        if let Backend::Arm { arm, .. } = self.own_mut() {
            arm.publish_tracked(thread);
        }
        if let Backend::Power { power, .. } = self.own_mut() {
            power.tells_all(thread);
        }
        if let Backend::Views(v) = self.own_mut() {
            let s = v.thread(thread);
            let before = s.remembered.pop().unwrap_or_default();
            let since = s.view.iter().filter_map(|(cell, seen)| {
                let (mut seen, then) = (*seen, before.get(cell).copied().unwrap_or_default());
                seen.iter_mut().zip(then).filter(|(s, t)| **s == *t).for_each(|(s, _)| *s = 0);
                (seen != [0; 8]).then_some((*cell, seen))
            });
            let view = since.collect();
            v.threads.iter_mut().for_each(|s| join(&mut s.view, &view));
        }
    }

    /// A thread begins knowing what the one that started it does.
    pub fn begin(&mut self, by: u32, thread: u32) {
        if let Backend::Arm { arm, .. } = self.own_mut() {
            arm.begin(by, thread);
        }
        if let Backend::Power { power, .. } = self.own_mut() {
            power.begin(by, thread);
        }
        if let Backend::Views(v) = self.own_mut() {
            let (view, before) = (v.thread(by).view.clone(), v.thread(by).before.clone());
            v.thread(thread).view = view;
            v.thread(thread).before = before;
            v.several = true;
        }
    }

    /// The ARM processor, if it has one.
    pub fn processor(&self) -> Option<&Arm> {
        if let Backend::Arm { arm, .. } = &self.backend {
            Some(arm)
        } else {
            None
        }
    }

    pub fn power(&self) -> Option<&Power> {
        if let Backend::Power { power, .. } = &self.backend {
            Some(power)
        } else {
            None
        }
    }

    /// On POWER: something that has gone out reaches a thread, if it can.
    pub fn reach(&mut self, n: power::Number, thread: u32) -> bool {
        let Backend::Power { power, .. } = &mut self.backend else { return false };
        let can = power.can_reach_one(n, thread);
        if can {
            power.propagate(n, thread, &|cell| number(&self.space, 8 * cell, 8) as u64);
            self.settles();
        }
        can
    }

    /// How many ways there are to do this load now, the last value's first: 0 if it has to wait.
    pub fn ways_to_load(&self, thread: u32, a: u64, size: u8, order: Order, base: i64, address: Known) -> usize {
        match &self.backend {
            Backend::Arm { arm, code } => {
                let (part, made) = (Bytes::of(a, size), code.of(thread).load(order));
                arm.reads(thread, part, address, made.before, made.how, self.cell(part.cell)).len()
            }
            Backend::Power { power, code } => {
                let on = OnPower { address, ..OnPower::load(a, size, code.of(thread).load_on_power(order)) };
                self.on_power(power, thread, &on).len()
            }
            _ if !self.can_load_unsplit(thread, a, size) => 0,
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => {
                1 + self.older(thread, a, size, order, base)
            }
        }
    }

    /// One of them: a number without a sign, and when it was known.
    #[allow(clippy::too_many_arguments)]
    pub fn read(
        &mut self,
        thread: u32,
        a: u64,
        size: u8,
        order: Order,
        base: i64,
        leads: bool,
        address: Known,
        way: usize,
    ) -> (i64, Known) {
        if let Backend::Power { code, .. } = &self.backend {
            let on = OnPower { address, ..OnPower::load(a, size, code.of(thread).load_on_power(order)) };
            let did = self.goes_on_power(thread, &on, way);
            return (did.result, did.known);
        }
        if !matches!(self.backend, Backend::Arm { .. }) {
            return (self.load(thread, a, size, order, base, leads, way), Known::default());
        }
        let last = self.cell(a / 8);
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("it was looked at") };
        let (part, made) = (Bytes::of(a, size), code.of(thread).load(order));
        let r = arm.reads(thread, part, address, made.before, made.how, last)[way];
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        arm.load(thread, part, made.how, r);
        made.after.into_iter().for_each(|b| arm.barrier(thread, b));
        (r.value, Known::at(r.moment))
    }

    /// In how many ways the store can be done now.
    pub fn ways_to_store(&self, thread: u32, a: u64, size: u8, order: Order, address: Known, known: Known) -> usize {
        match &self.backend {
            Backend::Power { power, code } => {
                let made = code.of(thread).store_on_power(order);
                self.on_power(power, thread, &OnPower::store(a, size, 0, made, address, known)).len()
            }
            Backend::Arm { arm, code } => {
                let made = code.of(thread).store(order);
                arm.can_store(thread, Bytes::of(a, size), known.and(address), made.before, made.how) as usize
            }
            // By its buffer, or past it.
            Backend::StoreBuffers(_) if self.can_stream(thread, a) => 2,
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => 1,
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn write(
        &mut self,
        thread: u32,
        a: u64,
        size: u8,
        value: i64,
        order: Order,
        address: Known,
        known: Known,
        way: usize,
    ) {
        if let Backend::Power { code, .. } = &self.backend {
            let made = code.of(thread).store_on_power(order);
            self.goes_on_power(thread, &OnPower::store(a, size, value, made, address, known), way);
            return;
        }
        if way == 1 && self.can_stream(thread, a) {
            return self.put(a, size, value);
        }
        if !matches!(self.backend, Backend::Arm { .. }) {
            return self.store(thread, a, size, value, order);
        }
        let last = self.cell(a / 8);
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("it was looked at") };
        let (part, made) = (Bytes::of(a, size), code.of(thread).store(order));
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        let after = arm.store(thread, part, value, known.and(address), made.how, None, last);
        made.after.into_iter().for_each(|b| arm.barrier(thread, b));
        self.put(8 * part.cell, 8, after as i64);
    }

    /// Whether the thread can go on and leave this for later: no, where all that comes after would wait for it.
    pub fn can_put_off(&self, order: Order, thread: u32, loads: bool) -> bool {
        if let Backend::Power { power, code } = &self.backend {
            let code = code.of(thread);
            return if loads {
                code.load_on_power(order) == Default::default() && power.can_leave_open(thread)
            } else {
                code.store_on_power(order).after.is_none() && power.several()
            };
        }
        let Backend::Arm { arm, code } = &self.backend else { return false };
        let all_waits = |b: Option<Barrier>| b.is_some_and(Barrier::holds_all);
        if loads {
            let made = code.of(thread).load(order);
            made.how == Loads::Plain && !all_waits(made.after) && arm.can_leave_open(thread)
        } else {
            arm.several() && !all_waits(code.of(thread).store(order).after)
        }
    }

    /// A load that the thread goes on without: what stands for its value.
    pub fn leave_open(&mut self, thread: u32, a: u64, size: u8, address: Known) -> Known {
        if let Backend::Power { power, .. } = &mut self.backend {
            return power.leave_open(thread, Bytes::of(a, size), address);
        }
        let Backend::Arm { arm, .. } = &mut self.backend else { unreachable!("it can be put off") };
        arm.leave_open(thread, Bytes::of(a, size), address)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn put_off_store(
        &mut self,
        thread: u32,
        a: u64,
        size: u8,
        value: i64,
        order: Order,
        address: Known,
        known: Known,
    ) {
        if let Backend::Power { power, code } = &mut self.backend {
            let last = |cell| number(&self.space, 8 * cell, 8) as u64;
            if let Some(kind) = code.of(thread).store_on_power(order).before.filter(|_| !power.is_ahead(thread, a)) {
                power.barrier(thread, kind, &last);
            }
            power.clear_leading_barrier(thread);
            power.put_off_store(thread, Bytes::of(a, size), address, value, known);
            return self.settles();
        }
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("it can be put off") };
        let made = code.of(thread).store(order);
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        arm.put_off_store(thread, Bytes::of(a, size), address, value, known, made.how, None);
        made.after.iter().for_each(|b| arm.barrier(thread, *b));
    }

    /// What a compare-and-swap can do; on ARM only.
    fn swaps(&self, thread: u32, s: &Swap) -> Vec<Way> {
        let Backend::Arm { arm, code } = &self.backend else { return vec![] };
        let (part, made) = (Bytes::of(s.at, s.size), code.of(thread).swap(s.order, s.weak));
        arm.ways_to_swap(thread, part, s.address, made.before, s.with(made.how), self.cell(part.cell))
    }

    /// Whether it can only fail, though it would find the old value: a store of its own that was put off has to go before.
    pub fn is_blocked_by_deferred(&self, thread: u32, s: &Swap) -> bool {
        let part = Bytes::of(s.at, s.size);
        let old = part.cut(part.put(0, s.old));
        let ways = if self.has_put_off(thread) { self.swaps(thread, s) } else { vec![] };
        let is_whole = |w: &Way| matches!(w, Way::Whole(_));
        ways.iter().any(|w| matches!(w, Way::Fails(r) if r.value == old)) && !ways.iter().any(is_whole)
    }

    /// On ARM: whether something of the thread's is still to be done that it has gone past.
    pub fn has_put_off(&self, thread: u32) -> bool {
        matches!(&self.backend, Backend::Arm { arm, .. } if !arm.put_off(thread).is_empty())
    }

    /// How many ways there are to do all of it now: where the old value is there and nothing has to go before it, that is
    /// the first; in the others it stores nothing.
    pub fn ways_to_swap(&self, thread: u32, s: &Swap) -> usize {
        if let Backend::Power { power, code } = &self.backend {
            self.on_power(power, thread, &OnPower::swap(s, code.of(thread))).len()
        } else if let Backend::Arm { .. } = self.backend {
            self.swaps(thread, s).iter().filter(|w| !matches!(w, Way::Loads(_))).count()
        } else {
            let is_weak = s.weak && matches!(&self.backend, Backend::Views(v) if v.jam);
            self.waiting(thread).is_empty() as usize * (1 + is_weak as usize)
        }
    }

    /// One of them.
    pub fn swap_so(&mut self, thread: u32, s: &Swap, way: usize) -> Swapped {
        if let Backend::Arm { .. } = self.backend {
            let way = self.swaps(thread, s).into_iter().filter(|w| !matches!(w, Way::Loads(_))).nth(way);
            return self.swaps_in_this(thread, s, way.expect("it can be done so"));
        }
        if let Backend::Power { code, .. } = &self.backend {
            let on = OnPower::swap(s, code.of(thread));
            return self.goes_on_power(thread, &on, way);
        }
        let order = match (&self.backend, s.order) {
            (Backend::Views(v), Swaps::Acquire) if v.jam => (Order::AcquireRelease, Order::Plain),
            (Backend::Views(v), Swaps::Release) if v.jam => (Order::Plain, Order::AcquireRelease),
            (Backend::Views(v), Swaps::Plain) if v.jam => (Order::Plain, Order::Plain),
            _ => (Order::Volatile, Order::Volatile),
        };
        if way == 1 {
            // A weak one that fails for no reason.
            let loaded = self.load(thread, s.at, s.size, order.0, 0, false, 0);
            return s.did(loaded, false, Known::default());
        }
        let was = self.swap_as(thread, (s.at, s.size), s.old, s.new, order);
        s.did(was, was == (s.old as u64 & low(s.size)) as i64, Known::default())
    }

    fn swaps_in_this(&mut self, thread: u32, s: &Swap, way: Way) -> Swapped {
        let last = self.cell(s.at / 8);
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("asked before") };
        let (part, made) = (Bytes::of(s.at, s.size), code.of(thread).swap(s.order, s.weak));
        // One that stores nothing may have left before the barrier behind it.
        let bare = matches!(way, Way::Fails(_)) && code.of(thread).leaves_a_failed_swap_bare();
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        let (loaded, known, after) = arm.swap(thread, part, s.address, s.with(made.how), way, last);
        made.after.into_iter().filter(|_| !bare).for_each(|b| arm.barrier(thread, b));
        if let Some(after) = after {
            self.put(8 * part.cell, 8, after as i64);
        }
        s.did(loaded, !matches!(way, Way::Fails(_)), known)
    }

    /// Whether the thread can go on before all of it is done.
    pub fn can_put_off_swap(&self, thread: u32, s: &Swap) -> bool {
        let Backend::Arm { arm, code } = &self.backend else { return false };
        let made = code.of(thread).swap(s.order, s.weak);
        let whole = made.after.is_none() && arm.can_leave_swap(thread, made.how);
        made.after != Some(Barrier::Full) && (whole || self.swaps(thread, s).iter().any(|w| matches!(w, Way::Loads(_))))
    }

    /// It puts off as much as can be: its store, or its load too. Then what comes back stands for the result.
    pub fn put_off_swap(&mut self, thread: u32, s: &Swap) -> (i64, Known) {
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("it can be put off") };
        let made = code.of(thread).swap(s.order, s.weak);
        if made.after.is_none() && arm.can_leave_swap(thread, made.how) {
            made.before.iter().for_each(|b| arm.barrier(thread, *b));
            return (0, arm.leave_swap(thread, Bytes::of(s.at, s.size), s.address, s.with(made.how)));
        }
        let way = self.swaps(thread, s).into_iter().find(|w| matches!(w, Way::Loads(_)));
        let did = self.swaps_in_this(thread, s, way.expect("it can be put off"));
        (did.result, did.known)
    }

    fn cell(&self, cell: u64) -> u64 {
        self.at(8 * cell, 8) as u64
    }

    /// Whether all that the thread stored is in memory, and all that it loaded is there.
    pub fn at_rest(&self, thread: u32) -> bool {
        match &self.backend {
            Backend::Power { power, .. } => power.at_rest(thread),
            Backend::Arm { arm, .. } => arm.put_off(thread).is_empty(),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => self.waiting(thread).is_empty(),
        }
    }

    /// Whether the thread can enter a monitor now that nobody has, or that it has itself already.
    pub fn can_enter(&self, thread: u32, lock: u64, again: bool) -> bool {
        match &self.backend {
            // Nothing is ordered by that.
            Backend::Power { .. } if again => true,
            Backend::Power { power, code } => {
                let code = code.of(thread);
                let behind = code.enters_behind_a_barrier_on_power() || code.enters_behind_a_sync_on_power();
                power.can_take(thread, lock, behind)
            }
            Backend::Arm { arm, code } if again => {
                !code.of(thread).entering_again_acquires() || arm.can_acquire(thread)
            }
            Backend::Arm { arm, code } => arm.can_take(thread, code.of(thread).enter()),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => self.at_rest(thread),
        }
    }

    /// Whether letting a monitor go that the thread has more than once orders nothing: on x86 no JVM has a locked
    /// instruction for it. Simple: elsewhere it waits.
    pub fn reentrant_unlock_unordered(&self) -> bool {
        matches!(self.backend, Backend::Arm { .. } | Backend::Power { .. } | Backend::StoreBuffers(_))
    }

    /// Whether the thread has heard that a lock was let go, if it was: on POWER that may still be on its way.
    pub fn has_heard(&self, thread: u32, lock: u64) -> bool {
        self.power().is_none_or(|p| p.has_heard(thread, lock))
    }

    pub fn enter(&mut self, thread: u32, lock: u64) {
        self.enters(thread, lock, false);
    }

    /// By the JVM's own compare-and-swap, whatever runs the method: so OpenJ9 does where a monitor isn't an ordinary one.
    pub fn enter_in_the_jvm(&mut self, thread: u32, lock: u64) {
        self.enters(thread, lock, true);
    }

    /// Whether the thread can: see [`Memory::enter_in_the_jvm`].
    pub fn can_enter_in_the_jvm(&self, thread: u32, lock: u64) -> bool {
        match &self.backend {
            Backend::Power { power, .. } => power.can_take(thread, lock, true),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) | Backend::Arm { .. } => {
                self.can_enter(thread, lock, false)
            }
        }
    }

    fn enters(&mut self, thread: u32, lock: u64, in_the_jvm: bool) {
        match &mut self.backend {
            Backend::Power { power, code } => {
                let last = |cell| number(&self.space, 8 * cell, 8) as u64;
                if in_the_jvm || code.of(thread).enters_behind_a_sync_on_power() {
                    if let Some(n) = power.barrier(thread, Barrier::Full, &last) {
                        power.brings_to_all(n, &last);
                    }
                }
                power.takes(thread, lock, code.of(thread).enters_behind_a_barrier_on_power(), &last);
                if code.of(thread).has_barriers_at_monitors() {
                    // To all at once: that it is taken already can be seen only by who then waits for it.
                    if let Some(n) = power.barrier(thread, Barrier::Full, &last) {
                        power.brings_to_all(n, &last);
                    }
                }
                self.settles();
            }
            Backend::Arm { arm, code } => {
                if arm.is_riscv() && code.of(thread).enter().releases {
                    // Its `sc.rl` is behind all before it, and later stores behind the branch on what came of that.
                    arm.barrier(thread, Barrier::ToStores);
                }
                arm.acquire_lock(thread, lock, code.of(thread).enter());
                if code.of(thread).has_barriers_at_monitors() {
                    arm.barrier(thread, Barrier::Full);
                }
            }
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => self.take(thread, Key::Lock(lock)),
        }
    }

    /// A thread that entered and left a monitor with no barrier is halted, so that another can have it: a full barrier, and
    /// all it did is before whatever the other does next. `is_free`: it doesn't hold it now.
    pub fn hands_over(&mut self, thread: u32, lock: u64, is_free: bool) {
        let Backend::Power { power, .. } = &mut self.backend else { return };
        let last = |cell| number(&self.space, 8 * cell, 8) as u64;
        // One that has ended had all of its own everywhere before that.
        if !power.has_ended(thread) {
            if let Some(n) = power.barrier(thread, Barrier::Full, &last) {
                power.brings_to_all(n, &last);
            }
            if is_free {
                if let Some(n) = power.lets_go(thread, lock, &last) {
                    power.brings_to_all(n, &last);
                }
            }
        }
        self.settles();
    }

    /// Whether stores wait in buffers, as on x86.
    pub fn has_store_buffers(&self) -> bool {
        matches!(self.own(), Backend::StoreBuffers(_))
    }

    /// What this thread runs, where the memory has a say in it.
    pub fn runs(&self, thread: u32) -> Option<Runs> {
        match self.own() {
            Backend::Arm { code, .. } | Backend::Power { code, .. } => Some(code.of(thread).runs),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => None,
        }
    }

    /// In how many ways it can leave one now that it has once: on POWER the others may hear of it later.
    pub fn ways_to_leave(&self, thread: u32) -> Option<usize> {
        self.power().map(|p| if p.can_go_on(thread) { 1 + p.is_seen_by_others() as usize } else { 0 })
    }

    /// The thread enters one that it has already.
    pub fn enters_again(&mut self, thread: u32) {
        let has_a_barrier = match &self.backend {
            Backend::Arm { code, .. } => code.of(thread).entering_again_has_a_barrier(),
            // `armv7` is a memory of this kind as well.
            Backend::Power { code, .. } => {
                let code = code.of(thread);
                code.entering_again_has_a_barrier() || code.entering_again_has_a_barrier_on_power()
            }
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => return,
        };
        if has_a_barrier {
            self.fence_of(thread, Fences::Full, 0);
        }
    }

    /// `inflated`: a thread waits on it, so it is more than a mark in its object. HotSpot leaves it in the JVM, or by C2's
    /// code of JDK 25, with a full barrier behind the store that lets it go. OpenJ9 leaves it in the JVM, by a
    /// compare-and-swap that is a full barrier: on POWER the `sync` stands before it.
    pub fn leave(&mut self, thread: u32, lock: u64, way: usize, inflated: bool) {
        match &mut self.backend {
            Backend::Power { power, code } => {
                let last = |cell| number(&self.space, 8 * cell, 8) as u64;
                if code.of(thread).has_barriers_at_monitors() || inflated && code.of(thread).maker == Maker::OpenJ9 {
                    if let Some(n) = power.barrier(thread, Barrier::Full, &last) {
                        power.brings_to_all(n, &last);
                    }
                }
                let mut n = power.lets_go(thread, lock, &last);
                if code.of(thread).has_barriers_at_monitors() || inflated && code.of(thread).fences_an_inflated_exit() {
                    n = power.barrier(thread, Barrier::Full, &last);
                }
                if let (Some(n), 0) = (n, way) {
                    power.brings_to_all(n, &last);
                }
                self.settles();
            }
            Backend::Arm { arm, code } => {
                if code.of(thread).has_barriers_at_monitors() {
                    arm.barrier(thread, Barrier::Full);
                }
                if code.of(thread).leaves_by_a_plain_store() && !inflated {
                    arm.barrier(thread, Barrier::Stores);
                    return arm.free_lock(thread, lock);
                }
                let how = if inflated { code.of(thread).leave_inflated() } else { code.of(thread).leave() };
                arm.release_lock(thread, lock, how);
                let code = code.of(thread);
                if code.has_barriers_at_monitors() {
                    arm.barrier(thread, Barrier::Full);
                } else if let (true, Some(kind)) = (inflated, code.behind_an_inflated_exit()) {
                    arm.barrier(thread, kind);
                }
            }
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => self.release_key(thread, Key::Lock(lock)),
        }
    }

    /// Whether leaving a monitor for the last time can be put off, so that later stores are seen before it. `inflated`: it
    /// may be more than a mark in its object.
    pub fn can_put_off_leaving(&self, thread: u32, inflated: bool, by_store: bool) -> bool {
        // On x86 it matters only if stores of its own still wait: the monitor is let go behind them.
        if let Backend::StoreBuffers(_) = &self.backend {
            return by_store && !self.waiting(thread).is_empty();
        }
        let Backend::Arm { arm, code } = &self.backend else { return false };
        arm.several()
            && !code.of(thread).leave().is_barrier()
            && !code.of(thread).has_barriers_at_monitors()
            && (!inflated || code.of(thread).leaves_inflated_by_a_store())
    }

    /// `by_store`: it may leave it by a mere store.
    pub fn put_off_leaving(&mut self, thread: u32, lock: u64, by_store: bool) {
        if let Backend::StoreBuffers(b) = &mut self.backend {
            return b.living_mut(thread).push(Waiting::lets_go(lock));
        }
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("it can be put off") };
        if code.of(thread).leaves_by_a_plain_store() {
            arm.barrier(thread, Barrier::Stores);
            return arm.defer_freeing(thread, lock);
        }
        arm.defer_unlock(thread, lock);
        if arm.is_riscv() && !by_store {
            // A branch hangs on whether the store-conditional stored, and later stores hang on that.
            arm.barrier(thread, Barrier::Stores);
        }
    }

    /// Whether some thread has gone on and is still to leave it.
    pub fn has_deferred_unlock(&self, lock: u64) -> bool {
        match &self.backend {
            Backend::Arm { arm, .. } => arm.has_deferred_unlock(lock),
            Backend::StoreBuffers(b) => b.iter().flatten().any(|w| w.leaves() == Some(lock)),
            Backend::Plain | Backend::Views(_) | Backend::Power { .. } => false,
        }
    }

    /// Whether a barrier can go out before its access.
    #[inline]
    pub fn sends_barriers(&self) -> bool {
        matches!(self.backend, Backend::Power { .. })
    }

    /// Whether this way of an access sends out only the barrier before it.
    pub fn is_only_a_barrier(&self, thread: u32, i: &Instruction, way: usize) -> bool {
        let Backend::Power { power, code } = &self.backend else { return false };
        let on = OnPower::of(i, code.of(thread));
        // The last way, if it is one: and the only one where a compare-and-swap can't store now.
        let splits = on.made.before.is_some() && !power.is_calm() && !power.is_ahead(thread, on.at);
        splits && matches!(self.on_power(power, thread, &on).get(way), Some(Goes::Barrier))
    }

    pub fn sends_barrier(&mut self, thread: u32, i: &Instruction, way: usize) {
        let Backend::Power { code, .. } = &self.backend else { return };
        let on = OnPower::of(i, code.of(thread));
        self.goes_on_power(thread, &on, way);
    }

    /// Whether a fence can be passed though not all before it is done yet: what comes after it waits by itself.
    pub fn fences_wait(&self) -> bool {
        !matches!(self.backend, Backend::Arm { .. } | Backend::Power { .. })
    }

    /// What the thread put off, and barriers that it is before, in the program's order.
    pub fn put_off(&self, thread: u32) -> &[Deferred] {
        match &self.backend {
            Backend::Arm { arm, .. } => arm.put_off(thread),
            Backend::Power { power, .. } => power.put_off(thread),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => &[],
        }
    }

    /// How many ways there are now to do what the thread put off as number `n`.
    pub fn late(&self, thread: u32, n: usize) -> usize {
        match &self.backend {
            Backend::Arm { arm, .. } => arm.late(thread, n, |cell| self.cell(cell)),
            Backend::Power { power, .. } => power.late(thread, n, |cell| self.cell(cell)),
            Backend::Plain | Backend::StoreBuffers(_) | Backend::Views(_) => 0,
        }
    }

    /// Does it, and tells what came of it.
    pub fn execute_deferred(&mut self, thread: u32, n: usize, way: usize) -> Done {
        if let Backend::Power { power, .. } = &mut self.backend {
            let loaded = power.done(thread, n, way, &|cell| number(&self.space, 8 * cell, 8) as u64);
            self.settles();
            return Done { loaded, ..Done::default() };
        }
        let Backend::Arm { arm, .. } = &mut self.backend else { return Done::default() };
        let space = &self.space;
        let done = arm.done(thread, n, way, |cell| number(space, 8 * cell, 8) as u64);
        if let Some((cell, after)) = done.stored {
            self.put(8 * cell, 8, after as i64);
        }
        done
    }

    /// A number that was made of loads left open is there: what was put off with it can go on.
    pub fn set_register(&mut self, thread: u32, number: u64, value: i64, known: Known) {
        if let Backend::Arm { arm, .. } = &mut self.backend {
            arm.resolve_register(thread, number, value, known);
        }
        if let Backend::Power { power, .. } = &mut self.backend {
            power.number_comes(thread, number, value, known);
        }
    }

    /// The machine by itself: the thread's oldest waiting store reaches memory.
    pub fn drain(&mut self, thread: u32) -> Option<u64> {
        let Backend::StoreBuffers(b) = &mut self.backend else { return None };
        let w = b.living_mut(thread).remove(0);
        if w.leaves().is_none() {
            self.put(w.at, w.size, w.value);
        }
        w.leaves()
    }

    /// On POWER everything that has gone out reaches everyone.
    pub fn propagate_all(&mut self) {
        if let Backend::Power { power, .. } = &mut self.backend {
            power.propagate_all(&|cell| number(&self.space, 8 * cell, 8) as u64);
            self.settles();
        }
    }

    /// How many stores went out since [`settle`](Memory::settle), which this memory keeps, as a thread may still read what was there
    /// before. 0 where it keeps none.
    pub fn kept_stores(&self) -> u64 {
        match &self.backend {
            Backend::Plain | Backend::StoreBuffers(_) => 0,
            Backend::Views(v) => v.kept,
            Backend::Arm { arm, .. } => arm.kept(),
            Backend::Power { power, .. } => power.kept(),
        }
    }

    /// All stores reach memory, and all threads have seen them. Any thread may see the last value at any time, so this
    /// takes one of the ways a run can go, and from then on there is less to go back to. It is for whoever drives to
    /// say, where a run would otherwise keep more than it can afford: the memory doesn't leave anything out by itself.
    ///
    /// On ARM all that was put off has to be done before: `Process::settle` does.
    pub fn settle(&mut self) {
        match &mut self.backend {
            Backend::Plain => {}
            Backend::Arm { arm, .. } => arm.settle(),
            Backend::Power { power, .. } => {
                power.settle(&|cell| number(&self.space, 8 * cell, 8) as u64);
                self.settles();
            }
            Backend::StoreBuffers(b) => {
                let all: Vec<_> = b.iter_mut().flat_map(std::mem::take).collect();
                for w in all.into_iter().filter(|w| w.leaves().is_none()) {
                    self.put(w.at, w.size, w.value);
                }
            }
            Backend::Views(v) => {
                // A cell without a history has one value, and a view says nothing of it: that is the last value, seen.
                (v.kept, _) = (0, v.history.clear());
                v.before.clear();
                v.before_fences.clear();
                v.agreed.clear();
                v.fenced.clear();
                v.handed.clear();
                v.freezes.clear();
                // Only what a view says of a cell is asked of it, and they say nothing now.
                v.volatile.clear();
                for s in v.threads.iter_mut() {
                    let going_on = s.remembered.len();
                    *s = Seen { remembered: vec![View::new(); going_on], ..Seen::default() };
                }
            }
        }
    }

    /// The first byte from there on that isn't zero.
    pub fn written(&self, from: u64) -> Option<u64> {
        self.space.own.written(from)
    }
}
