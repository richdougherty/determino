//! Looks at what threads do with memory outside the heap before it is done: accesses to a block that was freed, or beside
//! one, wrong frees, and reads of what nobody wrote. What is known of the blocks is in [`crate::jvm::native_memory`].

use super::*;
use crate::guest::{Bytes, NetCall};
use crate::jvm::native_memory::{Block, Fault, NativeChecks, NativeError, Site, SUSPECT};

use crate::guest::NATIVE_MEMORY_ERROR as ERROR;

/// A thread and its calls in words, the innermost first.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct SiteShown {
    pub thread: String,
    pub calls: Vec<String>,
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct BlockShown {
    pub at: u64,
    pub size: u64,
    /// Of a file, and not of `Unsafe.allocateMemory`.
    pub mapped: bool,
    pub allocated: SiteShown,
    pub freed: Option<SiteShown>,
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct ErrorShown {
    pub fault: &'static str,
    pub does: String,
    pub at: u64,
    pub size: u64,
    pub by: SiteShown,
    pub block: Option<BlockShown>,
    pub count: u64,
}

impl SiteShown {
    /// A few of them.
    fn lines(&self) -> String {
        self.calls.iter().take(8).map(|c| format!("\n    at {c}")).collect()
    }
}

impl std::fmt::Display for ErrorShown {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        let bytes = |n: u64| if n == 1 { "1 byte".into() } else { format!("{n} bytes") };
        write!(f, "{ERROR}{}: {}", self.fault, self.does)?;
        if self.size > 0 {
            write!(f, " of {}", bytes(self.size))?;
        }
        write!(f, " at {}", self.at)?;
        match &self.block {
            None => write!(f, ", in no block")?,
            Some(b) => {
                let end = b.at + b.size;
                let what = if b.mapped { "mapping" } else { "block" };
                match self.at {
                    at if at < b.at => write!(f, ", {} before the", bytes(b.at - at))?,
                    at if at >= end => write!(f, ", {} after the end of the", bytes(at - end))?,
                    at => write!(f, ", offset {} in the", at - b.at)?,
                }
                write!(f, " {what} of {} at {}", bytes(b.size), b.at)?;
            }
        }
        write!(f, "\n  by thread {}{}", self.by.thread, self.by.lines())?;
        if let Some(b) = &self.block {
            let (begins, ends) = if b.mapped { ("mapped", "unmapped") } else { ("allocated", "freed") };
            write!(f, "\n  {begins} by thread {}{}", b.allocated.thread, b.allocated.lines())?;
            if let Some(by) = &b.freed {
                write!(f, "\n  {ends} by thread {}{}", by.thread, by.lines())?;
            }
        }
        Ok(())
    }
}

/// What a request does with memory outside the heap: from where, how many bytes, whether it reads and writes them, and
/// the word for it.
type Use = (u64, u64, bool, bool, &'static str);

impl Process {
    fn uses(&self, t: u32, r: &Request) -> Vec<Use> {
        let read = |b: &Bytes| match b {
            Bytes::At { from, count } => vec![(*from, *count as u64, true, false, "system call")],
            Bytes::Parts { from, count } => {
                let parts = self.parts(t, *from, *count).into_iter().filter(|p| p.1 > 0);
                parts.map(|(at, n)| (at, n, true, false, "system call")).collect()
            }
            Bytes::Text { .. } | Bytes::Wide { .. } | Bytes::Own(_) | Bytes::Urgent(_) => vec![],
        };
        match r {
            Request::Load { at, size, .. } => vec![(*at, *size as u64, true, false, "load")],
            Request::Store { at, size, .. } => vec![(*at, *size as u64, false, true, "store")],
            Request::Swap(s) => vec![(s.at, s.size as u64, true, true, "swap")],
            Request::Fill { at, bytes } | Request::Put { at, bytes } => {
                vec![(*at, bytes.len() as u64, false, true, "store")]
            }
            Request::Peek(b) => read(b).into_iter().map(|u| (u.0, u.1, true, false, "load")).collect(),
            Request::Write { bytes, .. } | Request::Net { call: NetCall::Send { bytes, .. }, .. } => read(bytes),
            _ => vec![],
        }
    }

    /// Whether the request has to do with the block at this address, freed or not, or with any.
    pub(crate) fn uses_native(&self, t: u32, r: &Request, at: Option<u64>) -> bool {
        let Some(jvm) = self.jvm() else { return false };
        let native = &jvm.native;
        let block = at.map(|at| (at, native.blocks.get(&at).or(native.maps.get(&at)).map_or(1, |b| b.size)));
        self.uses(t, r).iter().any(|u| {
            let from = u.0 & !SUSPECT;
            match block {
                Some((at, size)) => from < at + size && at < from + u.1,
                None => u.0 & SUSPECT != 0 || jvm.is_native(from) || from >= jvm.width.files(),
            }
        })
    }

    /// As [`crate::world::World::look`] has it.
    pub(crate) fn native_shown(&self) -> String {
        let place = |s: &SiteShown| {
            let at = s.calls.first().map_or("", String::as_str);
            format!("{} by thread {}", at, s.thread)
        };
        let blocks = self.native_blocks();
        let (n, bytes) = (blocks.len(), blocks.iter().map(|b| b.size).sum::<u64>());
        let mut out = format!("{n} blocks, {bytes} bytes\n");
        out += &format!("{:>14} {:>11}  allocated\n", "address", "bytes");
        for b in &blocks {
            let what = if b.mapped { "mapped " } else { "" };
            out += &format!("{:>14} {:>11}  {what}{}\n", b.at, b.size, place(&b.allocated));
        }
        for e in self.native_errors() {
            out += &format!("{e}\n");
        }
        out
    }

    fn site_shown(&self, s: &Site) -> SiteShown {
        let name = self.thread_object_name(s.object);
        let mut calls: Vec<_> =
            self.jvm().map_or(vec![], |j| s.calls.iter().filter_map(|c| j.call_shown(*c)).collect());
        // Who called Unsafe is what matters.
        let is_unsafe = |c: &String| c.starts_with("jdk.internal.misc.Unsafe.") || c.starts_with("sun.misc.Unsafe.");
        calls.drain(..calls.iter().take_while(|c| is_unsafe(c)).count());
        SiteShown { thread: name.unwrap_or_else(|| format!("number {}", s.thread)), calls }
    }

    fn block_shown(&self, at: u64, b: &Block) -> BlockShown {
        let mapped = self.jvm().is_some_and(|j| at >= j.width.files());
        let freed = b.freed.as_ref().map(|s| self.site_shown(s));
        BlockShown { at, size: b.size, mapped, allocated: self.site_shown(&b.allocated), freed }
    }

    fn error_shown(&self, e: &NativeError) -> ErrorShown {
        let block = e.block.as_ref().map(|(at, b)| self.block_shown(*at, b));
        let by = self.site_shown(&e.by);
        ErrorShown { fault: e.fault.name(), does: e.does.clone(), at: e.at, size: e.size, by, block, count: e.count }
    }

    /// The blocks outside the heap that aren't freed, by address, and what is mapped of files.
    pub fn native_blocks(&self) -> Vec<BlockShown> {
        let Some(jvm) = self.jvm() else { return vec![] };
        let all = jvm.native.blocks.iter().chain(jvm.native.maps.iter());
        all.filter(|b| b.1.freed.is_none()).map(|(at, b)| self.block_shown(*at, b)).collect()
    }

    /// The errors of its threads with memory outside the heap so far, the oldest first.
    pub fn native_errors(&self) -> Vec<ErrorShown> {
        self.jvm().map_or(vec![], |j| j.native.errors.iter().map(|e| self.error_shown(e)).collect())
    }

    /// Keeps the error, or counts it if one like it is there. The run stops there if it is to, or if it has to: then the thread
    /// stands before it still, and whoever tries again comes to no other error.
    fn has_native_error(&mut self, t: u32, fault: Fault, of: Use, must_stop: bool) -> Result<(), Stop> {
        let Some((jvm, thread)) = self.jvm_thread(t) else { return Ok(()) };
        let (at, by) = (of.0 & !SUSPECT, Site::of(thread, t, false));
        let block = jvm.block_near(at);
        let error = NativeError { fault, does: of.4.into(), at, size: of.1, by, block, count: 1 };
        let goes_on = jvm.native.checks.goes_on && !must_stop;
        let shown = self.error_shown(&error).to_string();
        let Some((jvm, _)) = self.runs_mut(t) else { return Ok(()) };
        match jvm.native.errors.iter_mut().find(|e| e.is_like(&error)) {
            Some(e) => e.count += goes_on as u64,
            None => jvm.native.errors.push(error),
        }
        if goes_on {
            Ok(())
        } else {
            Err(Stop(shown))
        }
    }

    /// Before the request is done: whether what it does outside the heap is right.
    #[inline]
    pub(super) fn looks_at_native(&mut self, t: u32, r: &Request) -> Result<(), Stop> {
        let Program::Jvm(jvm) = &self.program else { return Ok(()) };
        let may_be = match r {
            Request::Load { at, .. } | Request::Store { at, .. } => *at & SUSPECT != 0 || jvm.is_native(*at),
            Request::Swap(s) => s.at & SUSPECT != 0 || jvm.is_native(s.at),
            Request::Fill { at, .. } | Request::Put { at, .. } => jvm.is_native(*at),
            Request::Peek(_) | Request::Write { .. } | Request::Net { .. } | Request::BadFree(_) => true,
            _ => false,
        };
        if may_be {
            self.checks_native(t, r)?;
        }
        Ok(())
    }

    fn checks_native(&mut self, t: u32, r: &Request) -> Result<(), Stop> {
        if let Request::BadFree(at) = r {
            let fault = match self.jvm().and_then(|j| j.native.blocks.get(at)) {
                Some(b) if b.freed.is_some() => Fault::DoubleFree,
                _ => Fault::InvalidFree,
            };
            return self.has_native_error(t, fault, (*at, 0, false, false, "free"), false);
        }
        for of in self.uses(t, r) {
            let (at, count, reads, writes, _) = of;
            let Some(jvm) = self.jvm() else { return Ok(()) };
            if let Some(fault) = jvm.native_fault(at, count) {
                // Of what is beside a block nothing can be told: it may be an object's.
                self.has_native_error(t, fault, of, fault == Fault::OutOfBounds)?;
                continue;
            }
            let Some((jvm, thread)) = self.runs_mut(t) else { return Ok(()) };
            if reads && jvm.loads_unwritten(thread, t, at, count) {
                self.has_native_error(t, Fault::Unwritten, of, false)?;
            }
            let Some((jvm, thread)) = self.runs_mut(t) else { return Ok(()) };
            if writes {
                jvm.stores_native(thread, t, at, count);
            }
        }
        Ok(())
    }

    /// A thread that used memory that no file is mapped at any more, or never was.
    pub(super) fn uses_no_mapping(&mut self, t: u32, r: &Request) -> Stop {
        let of = self.uses(t, r).first().copied().unwrap_or((0, 0, true, false, "system call"));
        let was = self.jvm().and_then(|j| j.block_near(of.0));
        let is_in = was.is_some_and(|(at, b)| (at..at + b.size).contains(&of.0) && b.freed.is_some());
        let fault = if is_in { Fault::UseAfterUnmap } else { Fault::OutOfBounds };
        let done = self.has_native_error(t, fault, of, true);
        done.err().unwrap_or_else(|| Stop(format!("memory that isn't mapped: {r:?}")))
    }

    /// The thread mapped a part of a file, or takes it away.
    pub(super) fn maps(&mut self, t: u32, at: u64, size: Option<u64>) {
        let Some((jvm, thread)) = self.runs_mut(t) else { return };
        let by = Site::of(thread, t, false);
        match size {
            Some(size) => jvm.mapped(at, size, by),
            None => jvm.unmapped(at, by),
        }
    }
}

impl Machine {
    /// What is looked at from now on in the memory of its programs outside the heap, and in that of those that they start.
    pub fn set_native_checks(&mut self, checks: NativeChecks) {
        self.jvms().for_each(|j| j.native.checks = checks);
    }
}
