//! What is known of the memory outside the heap: each block that `Unsafe.allocateMemory` gave out, who allocated and freed
//! it, and the same of mapped files. Direct buffers and arenas have theirs from there too.
//!
//! An access that is wrong, or that may be, gets an address with [`SUSPECT`] in it. So whoever does many steps in one go
//! leaves it to the machine, which looks at it: it knows the thread. See `os::native_memory`.

use crate::jvm::heap::{word_of, Kind};
use crate::jvm::layout::OUTSIDE;
use crate::jvm::native::foreign::C_FUNCTION;
use crate::jvm::{Jvm, Thread};
use determino_base::shared::Shared;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

/// In an address: that access has to be looked at. No process has an address as high.
pub const SUSPECT: u64 = determino_base::places::SUSPECT;

/// So many calls of a stack are kept, the innermost.
const CALLS: usize = 16;

/// What a script asked for, for the processes of a machine.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct NativeChecks {
    /// After a wrong access or a wrong free the run goes on where it can, and the error is kept.
    pub goes_on: bool,
    /// What was freed is given out again.
    pub reuses: bool,
    /// Reading a byte that was never written is an error.
    pub unwritten: bool,
}

impl NativeChecks {
    pub fn of_bits(bits: u32) -> NativeChecks {
        NativeChecks { goes_on: bits & 1 != 0, reuses: bits & 2 != 0, unwritten: bits & 4 != 0 }
    }

    pub fn bits(self) -> u32 {
        self.goes_on as u32 | (self.reuses as u32) << 1 | (self.unwritten as u32) << 2
    }
}

/// A thread, and the calls it was in, the innermost first: method and instruction.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Site {
    pub thread: u32,
    /// Its `Thread`.
    pub object: i64,
    pub calls: Shared<Vec<(u32, u32)>>,
}

impl Site {
    /// `after`: the innermost call has already gone on to its next instruction, as those that called have.
    pub fn of(thread: &Thread, t: u32, after: bool) -> Site {
        let at = |(i, at): (usize, u32)| if i > 0 || after { at.saturating_sub(1) } else { at };
        let calls = thread.frames.iter().rev().take(CALLS).enumerate();
        // A virtual thread, if it runs one.
        let object = if thread.current != 0 { thread.current } else { thread.object };
        Site { thread: t, object, calls: calls.map(|(i, f)| (f.method, at((i, f.at)))).collect::<Vec<_>>().into() }
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Block {
    pub size: u64,
    pub allocated: Site,
    pub freed: Option<Site>,
    /// Of a mapped file: how many mappings begin there.
    pub times: u32,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Fault {
    UseAfterFree,
    OutOfBounds,
    DoubleFree,
    InvalidFree,
    UseAfterUnmap,
    Unwritten,
}

impl Fault {
    pub fn name(self) -> &'static str {
        match self {
            Fault::UseAfterFree => "use after free",
            Fault::OutOfBounds => "out of bounds",
            Fault::DoubleFree => "double free",
            Fault::InvalidFree => "invalid free",
            Fault::UseAfterUnmap => "use after unmap",
            Fault::Unwritten => "uninitialized read",
        }
    }
}

/// An error as it was when it happened: the block can have another owner by now.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct NativeError {
    pub fault: Fault,
    /// `load`, `store`, `swap`, `free`, `system call`.
    pub does: String,
    pub at: u64,
    pub size: u64,
    pub by: Site,
    /// The block it is about, and its address: the nearest, if the access is in none.
    pub block: Option<(u64, Block)>,
    /// How many steps did the same at the same place: the others may have been at other addresses of the block.
    #[serde(default = "once")]
    pub count: u64,
}

fn once() -> u64 {
    1
}

impl NativeError {
    /// By the same thread in the same calls, to the same block.
    pub fn is_like(&self, other: &NativeError) -> bool {
        let block = |e: &NativeError| e.block.as_ref().map(|b| b.0);
        let of = |e: &NativeError| (e.fault, e.size, block(e));
        of(self) == of(other) && self.does == other.does && self.by == other.by
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct NativeMemory {
    pub checks: NativeChecks,
    /// By address, with those that are freed.
    pub blocks: Shared<BTreeMap<u64, Block>>,
    /// The same of mapped files.
    pub maps: Shared<BTreeMap<u64, Block>>,
    /// Freed and to be given out again, the last freed at the end.
    free: Vec<u64>,
    /// Where none is given out again: those that were freed and are still known, the oldest first.
    #[serde(default, skip_serializing_if = "VecDeque::is_empty")]
    resting: VecDeque<u64>,
    /// Of blocks that were allocated while it is asked for: a bit for each byte that nobody has written yet.
    unwritten: BTreeMap<u64, Shared<Vec<u64>>>,
    /// What a thread that copies from one block to another has just loaded: which of the bytes were never written.
    copied: BTreeMap<u32, u8>,
    pub errors: Vec<NativeError>,
}

/// So many freed blocks stay known where none is given out again, so that a use of one says who freed it. An older
/// one is forgotten at the next collection, and its memory with it: a program that frees as much as it allocates
/// keeps no more of them, however long it runs. Its address still isn't given to another block.
pub const RESTING: usize = 4096;

/// Each block is as large as a multiple of this, where it can be given out again.
const ROOM: u64 = 16;

/// A block's size as its object has it, where 0 is a freed one's. One of no bytes has 1 there, and one of 4 GiB or more the most;
/// the table of blocks has the size of both.
fn kept(size: u64) -> u32 {
    size.clamp(1, u32::MAX as u64) as u32
}

impl Jvm {
    /// The block that an address outside the heap is in, or in whose header: its address, and how many bytes it has.
    fn block_at(&self, at: u64) -> Option<(u64, u64)> {
        let o = self.object(at as i64).ok()?;
        match o.kind {
            Kind::Bytes(n) => {
                let from = o.at + OUTSIDE as u64;
                // See `kept`.
                let size = || self.native.blocks.get(&from).map_or(n as u64, |b| b.size);
                Some((from, if matches!(n, 1 | u32::MAX) { size() } else { n as u64 }))
            }
            _ => None,
        }
    }

    /// Whether the block that an address is in, or in whose header, was freed.
    fn is_freed(&self, at: u64) -> bool {
        self.object(at as i64).is_ok_and(|o| matches!(o.kind, Kind::Bytes(0)))
    }

    /// Whether the address isn't in the heap but in what `Unsafe.allocateMemory` gave out.
    pub fn is_native(&self, at: u64) -> bool {
        self.block_at(at & !SUSPECT).is_some()
    }

    /// Whether it is where mapped files are.
    pub fn is_mapped(&self, at: u64) -> bool {
        at & !SUSPECT >= self.width.files()
    }

    /// An address outside the heap, marked if the machine has to look at the access.
    pub(super) fn marked(&self, at: u64, count: u64) -> u64 {
        if at >= self.width.files() {
            return at;
        }
        match (self.block_at(at), self.object(at as i64).map(|o| (&o.kind, o.at))) {
            (Some((from, n)), _)
                if at >= from
                    && at <= from + n
                    && count <= from + n - at
                    && !self.native.unwritten.contains_key(&from) =>
            {
                at
            }
            // Android's buffers have theirs in an array that stays where it is.
            (None, Ok((Kind::Array(n), from)))
                if self.flavour == crate::jvm::Flavour::Art && {
                    let first = self.bytes_of(from as i64);
                    at >= first && at + count <= first + *n as u64
                } =>
            {
                at
            }
            (None, Ok((Kind::Raw, from))) if at == from + OUTSIDE as u64 && count <= 8 => at,
            _ => at | SUSPECT,
        }
    }

    /// The same, but nothing is done to an address in the heap.
    pub(super) fn marked_if_native(&self, at: u64, count: u64) -> u64 {
        if self.is_native(at) {
            self.marked(at, count)
        } else {
            at
        }
    }

    /// How many of so many bytes a thread stores from here on: those behind the block's end are never there, as the first of them is a
    /// fault.
    pub(super) fn fills(&self, at: u64, count: u64) -> u64 {
        const MORE: u64 = 16;
        if self.is_mapped(at) {
            return count;
        }
        let room = self.block_at(at & !SUSPECT).map_or(0, |(from, n)| (from + n).saturating_sub(at & !SUSPECT));
        count.min(room + MORE)
    }

    /// The address without its mark, unless it is in no block at all.
    pub fn unmarked(&self, at: u64) -> u64 {
        if at & SUSPECT != 0 && self.is_native(at) {
            at & !SUSPECT
        } else {
            at
        }
    }

    /// What is wrong with an access to the memory outside the heap. Nothing, if the address is in the heap.
    pub fn native_fault(&self, at: u64, count: u64) -> Option<Fault> {
        let Some((from, n)) = self.block_at(at & !SUSPECT) else {
            return (at & SUSPECT != 0).then_some(Fault::OutOfBounds);
        };
        let at = at & !SUSPECT;
        let is_freed = self.is_freed(at);
        if !is_freed && at >= from && at <= from + n && count <= from + n - at {
            return None;
        }
        // Behind the end of a freed one is freed too: its header can be another's.
        let is_freed = is_freed && at >= from;
        Some(if is_freed { Fault::UseAfterFree } else { Fault::OutOfBounds })
    }

    /// The block that an address is in, or that it is close to.
    pub fn block_near(&self, at: u64) -> Option<(u64, Block)> {
        const CLOSE: u64 = 4096;
        let at = at & !SUSPECT;
        let all = if at >= self.width.files() { &self.native.maps } else { &self.native.blocks };
        let before = all.range(..=at).next_back().map(|(from, b)| ((at - from).saturating_sub(b.size), *from, b));
        let after = all.range(at + 1..).next().map(|(from, b)| (from - at, *from, b));
        let near = before.into_iter().chain(after).min_by_key(|n| n.0).filter(|n| n.0 < CLOSE)?;
        Some((near.1, near.2.clone()))
    }

    /// So many bytes outside the heap, for a thread that stands there.
    pub(super) fn allocates_native(&mut self, n: u64, by: Site) -> i64 {
        let reuses = self.native.checks.reuses;
        let fits = |a: &u64| self.native.blocks.get(a).is_some_and(|b| b.size.div_ceil(ROOM) == n.div_ceil(ROOM));
        // As the usual ones do: what was freed last, of the same size.
        let again = if reuses { self.native.free.iter().rposition(fits) } else { None };
        let at = match again.map(|i| self.native.free.remove(i)) {
            Some(at) => {
                let object = self.number(at as i64) as usize - 1;
                self.block_has(object, kept(n));
                at
            }
            None => {
                let c = self.class_names["java/lang/Object"];
                // One of no bytes has an address of its own too.
                let room = if reuses { n.max(1).next_multiple_of(ROOM) } else { n.max(1) };
                self.make(c, OUTSIDE as u64 + room, Kind::Bytes(kept(n))) as u64 + OUTSIDE as u64
            }
        };
        self.native.blocks.insert(at, Block { size: n, allocated: by, freed: None, times: 1 });
        if self.native.checks.unwritten {
            self.native.unwritten.insert(at, vec![u64::MAX; n.div_ceil(64) as usize].into());
        }
        at as i64
    }

    /// What is wrong with freeing this.
    pub fn fault_of_free(&self, at: u64) -> Option<Fault> {
        match self.block_at(at) {
            Some((from, _)) if from == at => self.is_freed(at).then_some(Fault::DoubleFree),
            _ => Some(Fault::InvalidFree),
        }
    }

    /// How many bytes a program has of a block now.
    fn block_has(&mut self, object: usize, bytes: u32) {
        self.objects.get_mut(object).expect("a block stays known").kind = Kind::Bytes(bytes);
    }

    pub(super) fn frees_native(&mut self, at: u64, by: Site) {
        let object = self.number(at as i64) as usize - 1;
        self.block_has(object, 0);
        if let Some(b) = self.native.blocks.get_mut(&at) {
            b.freed = Some(by);
        }
        self.native.unwritten.remove(&at);
        if self.native.checks.reuses {
            self.native.free.push(at);
        } else {
            self.native.resting.push_back(at);
        }
    }

    /// The freed blocks that are too old to stay known: nothing is kept of them from now on.
    pub(super) fn old_freed_blocks(&mut self) -> BTreeSet<u64> {
        let resting = &mut self.native.resting;
        let old: BTreeSet<u64> = resting.drain(..resting.len().saturating_sub(RESTING)).collect();
        old.iter().for_each(|at| drop(self.native.blocks.remove(at)));
        old
    }

    /// Those whose addresses can be used again.
    pub(super) fn forgets_freed_blocks(&mut self) {
        let (blocks, owners) = (&self.native.blocks, &self.owners);
        let gone: Vec<u64> = blocks.keys().copied().filter(|at| owners.get(word_of(*at as i64)) == 0).collect();
        if !gone.is_empty() {
            gone.iter().for_each(|at| drop(self.native.blocks.remove(at)));
            // Another block can have such an address from now on.
            let blocks = &self.native.blocks;
            self.native.resting.retain(|at| blocks.contains_key(at));
        }
    }

    /// The block has another size from now on, and stays where it is. Its old size, and whether it could.
    pub(super) fn resizes_native(&mut self, at: u64, n: u64, by: Site) -> (u64, bool) {
        let Some(size) = self.native.blocks.get(&at).map(|b| b.size) else { return (0, false) };
        if n > size.next_multiple_of(8) {
            return (size, false);
        }
        let object = self.number(at as i64) as usize - 1;
        self.block_has(object, kept(n));
        if let Some(b) = self.native.blocks.get_mut(&at) {
            (b.size, b.allocated) = (n, by);
        }
        (size, true)
    }

    /// Whether a freed block can come back: then a free and an allocation go by the allocator's lock.
    pub(super) fn reuses_native(&self) -> bool {
        self.native.checks.reuses
    }

    pub fn mapped(&mut self, at: u64, size: u64, by: Site) {
        let times = self.native.maps.get(&at).filter(|b| b.freed.is_none()).map_or(0, |b| b.times);
        self.native.maps.insert(at, Block { size, allocated: by, freed: None, times: times + 1 });
    }

    pub fn unmapped(&mut self, at: u64, by: Site) {
        if let Some(b) = self.native.maps.get_mut(&at) {
            b.times = b.times.saturating_sub(1);
            b.freed = (b.times == 0).then_some(by);
        }
    }

    /// Whether one of these bytes was never written, as far as that is known.
    pub fn is_unwritten(&self, at: u64, count: u64) -> bool {
        let bits = self.block_at(at).and_then(|(from, _)| Some((from, self.native.unwritten.get(&from)?)));
        bits.is_some_and(|(from, bits)| {
            (at - from..at - from + count).any(|i| bits[i as usize / 64] >> (i % 64) & 1 != 0)
        })
    }

    /// They are written now, but for those of `not`: the first is its lowest bit.
    pub fn is_written(&mut self, at: u64, count: u64, not: u8) {
        let Some((from, n)) = self.block_at(at) else { return };
        let Some(bits) = self.native.unwritten.get_mut(&from) else { return };
        for i in at - from..(at - from + count).min(n) {
            let (word, bit) = (&mut bits[i as usize / 64], 1 << (i % 64));
            let stays = i - (at - from) < 8 && not >> (i - (at - from)) & 1 != 0;
            *word = if stays { *word | bit } else { *word & !bit };
        }
    }

    /// Whether the thread is in `Unsafe.copyMemory`, and what it copies to is outside the heap too: then what was never
    /// written is so there as well, and nobody has looked at it.
    fn copies_out(&self, thread: &Thread) -> bool {
        let Some(f) = thread.frames.last() else { return false };
        self.methods[f.method as usize].name.starts_with("jdk/internal/misc/Unsafe.copyMemory0(")
            && thread.slots[f.base as usize + 4] == 0
    }

    /// A thread's load of what may never have been written: whether that is an error.
    pub fn loads_unwritten(&mut self, thread: &Thread, t: u32, at: u64, size: u64) -> bool {
        if self.native.unwritten.is_empty() {
            return false;
        }
        let is = |jvm: &Jvm, i: u64| jvm.is_unwritten(at + i, 1);
        if !self.copies_out(thread) {
            return (0..size).any(|i| is(self, i));
        }
        let bits = (0..size.min(8)).fold(0, |all, i| all | (is(self, i) as u8) << i);
        self.native.copied.insert(t, bits);
        false
    }

    pub fn stores_native(&mut self, thread: &Thread, t: u32, at: u64, size: u64) {
        if self.native.unwritten.is_empty() {
            return;
        }
        let copied = self.native.copied.remove(&t).filter(|_| self.copies_out(thread));
        self.is_written(at, size, copied.unwrap_or(0));
    }

    /// `Main.run(Main.java:12)`, as a stack trace has it. None: of one that a trace leaves out.
    pub fn call_shown(&self, (method, at): (u32, u32)) -> Option<String> {
        if let Some(function) = self.methods[method as usize].name.strip_prefix(C_FUNCTION) {
            return Some(format!("{function} (C library)"));
        }
        if !self.is_told(method, false) {
            return None;
        }
        let m = &self.methods[method as usize];
        let (before, _) = m.name.split_at(m.name.find('(').unwrap_or(m.name.len()));
        let (class, name) = before.rsplit_once('.').filter(|c| !c.0.is_empty())?;
        let file = self.classes[m.class as usize].file.as_ref().and_then(|f| f.source.as_deref());
        let place = match (file, self.line(m, at as usize)) {
            (Some(file), Some(line)) => format!("{file}:{line}"),
            // The class doesn't say which file it is of.
            (None, Some(line)) => format!("line {line}"),
            _ => "Native Method".into(),
        };
        Some(format!("{}.{name}({place})", crate::jvm::loaders::shown(class)))
    }
}
