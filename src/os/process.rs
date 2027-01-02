//! A process: its memory, its numbers for open files, and its threads.

use super::*;
use crate::guest::scripted::{self, Scripted};
use crate::guest::toy::{self, Toy};
use crate::guest::{Answer, Bytes, Request, Stop};
use crate::jvm::native_memory::SUSPECT;
use crate::jvm::{self, Jvm};
use crate::memory::{Key, Memory};
use crate::os::monitors::Monitors;
use crate::os::partial_io::Half;
use determino_base::sparse::Sparse;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Process {
    pub memory: Memory,
    pub monitors: Monitors,
    /// By number: which of the machine's open files.
    pub numbers: Vec<Option<u32>>,
    /// By thread: the call that it sleeps in.
    pub calls: BTreeMap<u32, Call>,
    /// By thread: the read or write of a file that it is in the middle of.
    pub halves: BTreeMap<u32, Half>,
    /// By thread: until when its system call takes, by a script or by the disk's own latency. It does its work then.
    pub delays: BTreeMap<u32, Deadline>,
    /// How it ended.
    pub ended: Option<i32>,
    /// Which process started it. None if none did, or if that has ended or has waited for this one's end.
    pub parent: Option<u32>,
    /// From where paths are meant that don't begin at the root.
    pub directory: String,
    /// What the mode of a file that it makes may not have.
    pub umask: u32,
    /// What it said of signals. Of the others the kernel's own way holds.
    pub heeds: BTreeMap<i32, SignalAction>,
    /// What it wrote to the console.
    pub output: Vec<u8>,
    /// What the wall clock said when it began.
    pub since: i64,
    pub program: Program,
    pub threads: Sparse<Thread>,
    /// The numbers of those that aren't gone, in order. A server starts a thread for each request, and nothing that is done at each
    /// step may look at all that there ever were.
    pub living: Vec<u32>,
    /// Of the threads that aren't in `threads` any more: their cycles, and the bytes that they have made in the heap.
    #[serde(default, skip_serializing_if = "is_nothing")]
    pub(super) spent: (u64, u64),
}

/// So many threads that have ended are known at least, and fewer than twice as many at most.
const ENDED: usize = 256;

fn is_nothing(spent: &(u64, u64)) -> bool {
    *spent == (0, 0)
}

/// What runs in a process: the part of its state that its threads share and that isn't in its memory.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Program {
    Jvm(Box<Jvm>),
    Toy(Toy),
    /// None: see [`crate::guest::scripted`].
    Scripted(Scripted),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Thread {
    pub gone: bool,
    /// Cycles that went by in its own steps.
    pub cycles: u64,
    /// Bytes of all that it has made in the heap.
    pub made: u64,
    pub body: Body,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Body {
    Jvm(jvm::Thread),
    Toy(toy::Thread),
    Scripted(scripted::Thread),
}

/// The request with its address as it is, for whoever shows or does it: [`Process::looks_at_native`] knows by itself what
/// is outside the heap. One that is in no block stays marked.
#[inline]
fn untagged(jvm: &Jvm, mut r: Request) -> Request {
    match &mut r {
        Request::Load { at, .. } | Request::Store { at, .. } => *at = jvm.unmarked(*at),
        Request::Swap(s) => s.at = jvm.unmarked(s.at),
        _ => {}
    }
    r
}

impl Process {
    /// POSIX: the lowest number that isn't open.
    pub(super) fn lowest_number(&self) -> usize {
        self.numbers.iter().position(Option::is_none).unwrap_or(self.numbers.len())
    }

    /// How many of its first so many numbers aren't open.
    pub(super) fn free_below(&self, most: usize) -> usize {
        most - self.numbers.iter().take(most).flatten().count()
    }

    pub(crate) fn put_number(&mut self, fd: usize, open: u32) {
        self.numbers.resize(self.numbers.len().max(fd + 1), None);
        self.numbers[fd] = Some(open);
    }

    /// See [`Memory::settle`].
    pub fn settle(&mut self) {
        // The first of each thread is before its others, and waits for none but maybe another thread's atomic instruction.
        let put_off = |p: &Process, t: u32| !p.memory.put_off(t).is_empty();
        while self.living.iter().any(|t| put_off(self, *t)) {
            let mut stands = true;
            self.memory.propagate_all();
            for t in self.living.clone() {
                while self.memory.late(t, 0) > 0 {
                    self.do_late(t, 0, 0);
                    stands = false;
                }
            }
            assert!(!stands, "what threads put off waits for each other");
        }
        for t in self.living.clone() {
            while !self.memory.waiting(t).is_empty() {
                self.drains(t);
            }
        }
        self.memory.settle();
    }

    /// The thread has all others stand still for a moment: each has seen what the other had, and it what those had that
    /// have ended.
    pub(super) fn stops_all(&mut self, t: u32) {
        for o in self.living.iter().filter(|o| **o != t) {
            self.memory.synchronize_threads(*o, t);
        }
        self.comes_after_the_ended(t);
    }

    pub(super) fn comes_after_the_ended(&mut self, t: u32) {
        if self.threads.ever() as usize > self.living.len() {
            self.memory.take_all_ends(t);
        }
    }

    /// The one has the other stand still for a moment, which does that by an atomic instruction.
    pub fn halts(&mut self, one: u32, other: u32) {
        if !self.is_living(other) {
            return self.memory.take(one, Key::End(other));
        }
        while self.memory.has_store_buffers() && !self.memory.waiting(other).is_empty() {
            self.drains(other);
        }
        self.memory.synchronize_threads(one, other);
    }

    /// The oldest of what waits in the thread's buffer reaches memory: a store, or that it has left a monitor.
    pub fn drains(&mut self, t: u32) {
        if let Some(lock) = self.memory.drain(t) {
            // Nobody waited when it went on, and nobody could come to since.
            let told = self.monitors.is_free(lock, self.rules());
            debug_assert!(told == 0);
        }
    }

    /// Its memory from now on does each load and store at once, for all threads; or as the processor does.
    pub fn in_order(&mut self, on: bool) {
        self.settle();
        self.memory.in_order(on);
        if self.memory.is_mixed() {
            for t in self.threads.numbers() {
                if let Some(runs) = self.jvm_thread(t).map(|(j, t)| t.runs(j)) {
                    self.memory.set_code(t, runs);
                }
            }
        }
    }

    /// Does what the thread put off as number `n`, in one of the ways there are.
    pub fn do_late(&mut self, t: u32, n: usize, way: usize) {
        let done = self.memory.execute_deferred(t, n, way);
        if let Some((number, value, known)) = done.loaded {
            let known = match &mut self.threads.living_mut(t).body {
                Body::Jvm(t) => t.comes(number, value, known),
                Body::Scripted(_) => unreachable!("it loads nothing"),
                Body::Toy(t) => {
                    t.loaded(number, value, known);
                    vec![(number, value, known)]
                }
            };
            known.into_iter().for_each(|(number, value, k)| self.memory.set_register(t, number, value, k));
        }
        if let Some(lock) = done.lets_go {
            // Nobody waited when it was put off, and nobody could come to since.
            let told = self.monitors.is_free(lock, self.rules());
            debug_assert!(told == 0);
        }
    }

    /// What the thread gives to the kernel.
    pub fn bytes(&self, t: u32, b: &Bytes) -> Vec<u8> {
        match b {
            Bytes::At { from, count } => self.memory.latest_bytes(t, *from, *count as usize),
            Bytes::Text { from } => {
                (*from..).map(|a| self.memory.latest_value(t, a, 1) as u8).take_while(|b| *b != 0).collect()
            }
            Bytes::Wide { from } => {
                let units =
                    (*from..).step_by(2).map(|a| self.memory.latest_value(t, a, 2) as u16).take_while(|u| *u != 0);
                String::from_utf16_lossy(&units.collect::<Vec<_>>()).into_bytes()
            }
            Bytes::Parts { from, count } => {
                let part = |(from, n): (u64, u64)| self.bytes(t, &Bytes::At { from, count: n as u32 });
                self.parts(t, *from, *count).into_iter().flat_map(part).collect()
            }
            Bytes::Own(b) => b.clone(),
            Bytes::Urgent(b) => vec![*b],
        }
    }

    /// Address and length of each, from a list in memory.
    pub(crate) fn parts(&self, t: u32, from: u64, count: u32) -> Vec<(u64, u64)> {
        let long = self.jvm().map_or(8, |j| j.width.address()) as u64;
        let cut = |v: i64| if long == 4 { v as u32 as u64 } else { v as u64 };
        let word = |n: u64| cut(self.memory.latest_value(t, from + long * n, long as u8));
        (0..count as u64).map(|n| (word(2 * n), word(2 * n + 1))).collect()
    }

    /// The same from a list as Windows has it, with the length first.
    pub(crate) fn buffers(&self, t: u32, from: u64, count: u32) -> Vec<(u64, u64)> {
        let each = (0..count as u64).map(|n| from + 16 * n);
        each.map(|at| (self.memory.latest_value(t, at + 8, 8) as u64, self.memory.latest_value(t, at, 4) as u32 as u64))
            .collect()
    }

    /// Which open file the number leads to.
    pub(crate) fn number(&self, fd: u32) -> Option<u32> {
        self.numbers.get(fd as usize).copied().flatten()
    }

    pub(super) fn spawn(&mut self, argument: Option<i64>) -> u32 {
        let body = match &self.program {
            Program::Jvm(j) => {
                let asks = argument.map_or(0, |a| self.stack_asked(j, a));
                Body::Jvm(jvm::Thread::new(argument, asks, j.nans()))
            }
            Program::Toy(_) => Body::Toy(toy::Thread::new(argument)),
            Program::Scripted(_) => Body::Scripted(scripted::Thread::default()),
        };
        let new = self.threads.push(Thread { gone: false, cycles: 0, made: 0, body });
        self.living.push(new);
        new
    }

    pub(super) fn is_living(&self, t: u32) -> bool {
        self.living.binary_search(&t).is_ok()
    }

    pub(super) fn leaves(&mut self, t: u32) {
        self.monitors.forgets_thread(t);
        if let Program::Jvm(j) = &mut self.program {
            j.daemons.remove(&t);
        }
        let thread = self.threads.living_mut(t);
        thread.gone = true;
        // A copy has no more room than it needs, where the thread's own stack has kept all that it ever had.
        thread.body = thread.body.clone();
        self.living.retain(|o| *o != t);
        if self.threads.count() - self.living.len() >= 2 * ENDED {
            self.forgets_ended();
        }
    }

    /// Of the threads that have ended, the last ones stay, for whoever asks who it was. The others leave only what Java asks
    /// of all together.
    #[cold]
    fn forgets_ended(&mut self) {
        let mut goes = self.threads.count() - self.living.len() - ENDED;
        let spent = &mut self.spent;
        self.threads.retain(|_, t| {
            if !t.gone || goes == 0 {
                return true;
            }
            goes -= 1;
            *spent = (spent.0 + t.cycles, spent.1 + t.made);
            false
        });
    }

    /// Cycles that went by in the steps of all its threads, and bytes of all that they have made in the heap.
    pub(crate) fn spent_by_all(&self) -> (u64, u64) {
        self.threads.iter().fold(self.spent, |all, t| (all.0 + t.cycles, all.1 + t.made))
    }

    pub(super) fn next(&self, thread: &Thread) -> Result<Option<Request>, Stop> {
        if thread.gone {
            return Ok(None);
        }
        match (&self.program, &thread.body) {
            (Program::Jvm(j), Body::Jvm(t)) => t.next(j).map(|r| untagged(j, r)),
            (Program::Toy(y), Body::Toy(t)) => t.next(y),
            (Program::Scripted(_), Body::Scripted(t)) => return Ok(t.next()),
            _ => unreachable!("a thread is of its process's program"),
        }
        .map(Some)
    }

    /// The guest takes the answer, and stands before its next request.
    pub fn complete_request(&mut self, t: u32, answer: Answer) -> Result<(), Stop> {
        let thread_number = t;
        if !self.delays.is_empty() {
            self.delays.remove(&t);
        }
        let thread = self.threads.living_mut(t);
        if thread.gone {
            return Ok(());
        }
        match (&mut self.program, &mut thread.body) {
            (Program::Jvm(j), Body::Jvm(t)) => {
                let used = j.used;
                let done = t.done(j, thread_number, answer);
                thread.made += j.used.saturating_sub(used);
                if self.memory.is_mixed() {
                    self.memory.set_code(thread_number, t.runs(j));
                }
                self.memory.set_streams(thread_number, t.streams());
                done
            }
            (Program::Toy(y), Body::Toy(t)) => t.done(y, answer),
            (Program::Scripted(_), Body::Scripted(t)) => {
                t.done(answer);
                Ok(())
            }
            _ => unreachable!("a thread is of its process's program"),
        }
    }

    /// As `os.arch` names it.
    pub fn architecture(&self) -> String {
        match &self.program {
            Program::Jvm(j) => j.architecture.clone(),
            Program::Toy(_) | Program::Scripted(_) => {
                self.memory.architecture(crate::jvm::layout::Width::Bits64).into()
            }
        }
    }

    /// An address, by the name the program has for it.
    pub fn place(&self, a: u64) -> String {
        match &self.program {
            Program::Jvm(j) => j.place(a & !SUSPECT),
            Program::Toy(t) => t.place(a),
            Program::Scripted(_) => None,
        }
        .unwrap_or_else(|| format!("[{a}]"))
    }

    /// The value that this byte is in: its name, where it begins, how long it is, and itself.
    pub fn value(&self, a: u64) -> (String, u64, u8, i64) {
        let found = match &self.program {
            Program::Jvm(j) => j.value(a, &self.memory),
            Program::Toy(t) => t.place(a).map(|name| (name, a / 8 * 8, 8, self.memory.at(a / 8 * 8, 8))),
            Program::Scripted(_) => None,
        };
        found.unwrap_or_else(|| (format!("[{a}]"), a, 1, self.memory.at(a, 1)))
    }

    /// Where the thread is, in the program's own words; nothing for one that has gone from the state.
    pub fn whereabouts(&self, t: u32) -> String {
        let Some(thread) = self.threads.get(t) else { return String::new() };
        match (&self.program, &thread.body) {
            (Program::Jvm(j), Body::Jvm(t)) => t.shown(j),
            (Program::Toy(y), Body::Toy(t)) => t.shown(y),
            (Program::Scripted(_), Body::Scripted(t)) => t.format_state(),
            _ => unreachable!("a thread is of its process's program"),
        }
    }
}
