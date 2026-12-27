//! The operating system: processes with threads, mutexes and descriptors, and what a request does to them.
//! Simple: each request is one step.

pub(crate) mod calls;
pub mod clock;
pub mod halves;
pub mod inotify;
pub mod kqueue;
pub mod locks;
pub mod mapped;
pub mod ports;
pub mod reports;
pub mod start;
pub(crate) mod sys;
pub mod system;
pub mod threads;
pub mod windows;

use crate::disk::{Device, Disk, Error, Place};
use crate::guest::{stop, Answer, AttributeCall, By, Bytes, Of, PathCall, Request, Stop};
use crate::jvm::collect::{Collection, Collects, Goes, Idle, Wishes, LIST};
use crate::jvm::intrinsics::{Intrinsic, Way};
use crate::jvm::limits::Fails;
use crate::jvm::version::FIRST;
use crate::jvm::{self, Jvm};
use crate::memory::{Fences, Key, Memory, Swap};
use crate::net::sockets::Sockets;
use crate::os::clock::{Clock, Clocks, Counter, Deadline};
use crate::os::halves::Half;
use crate::os::inotify::{happens, Name};
use crate::os::locks::{FileLocks, Holder};
use crate::os::mapped::PAGE;
use crate::os::system::{System, MAC_TEMPORARY};
use crate::played::{self, Played};
use crate::quirks::{Quirk, QUIRKS};
use crate::toy::{self, Toy};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Machine {
    pub name: String,
    /// Set by [`Machine::runs`], here and in the parts that go by it.
    pub system: System,
    pub counter: Counter,
    pub clocks: Clocks,
    pub disk: Disk,
    /// The open files, by a number of the kernel's own: a process has numbers that lead to these.
    pub open: BTreeMap<u32, Open>,
    /// What is open and isn't a file.
    pub sockets: Sockets,
    pub file_locks: FileLocks,
    /// Where the kernel's random bytes come from: the same in each run, and another where a test sets another.
    pub random: u64,
    #[serde(skip)]
    pub served: Served,
    /// What was written to the console.
    pub console: Vec<u8>,
    /// What was typed there and nobody has read yet.
    pub typed: VecDeque<u8>,
    /// Datagrams that arrived and nobody has taken yet, by port.
    pub inbox: BTreeMap<u32, VecDeque<Vec<u8>>>,
    pub processes: Vec<Process>,
    /// What starts when the machine is switched on: each process's memory and program.
    pub starts: Vec<(Memory, Program)>,
    /// The programs on its disk that whoever drives plays, by their real names.
    pub programs: BTreeSet<String>,
    /// The faults of its system. Those of a JVM are in the JVM.
    pub quirks: BTreeSet<Quirk>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Open {
    pub thing: Thing,
    pub at: u64,
    pub flags: u32,
    /// How many numbers lead here.
    pub users: u32,
    /// How often it has been told that the drive refused a page of its file.
    pub told: u32,
    /// The directory and the name there that a file was opened by. Linux tells whoever watches of what is written by it.
    pub by: Option<Name>,
    /// On Windows: it has written since it last told of that, which it does when it is flushed or closed.
    pub wrote: bool,
}

/// What can be open: a file, or one of [`Sockets`] by its number there.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Thing {
    Console,
    File(Place),
    Socket(u32),
    Pipe { of: u32, writes: bool },
    Watch(u32),
    Queue(u32),
    Counter(u32),
    Port(u32),
    Changes(u32),
}

impl Open {
    pub fn place(&self) -> Option<&Place> {
        match &self.thing {
            Thing::File(place) => Some(place),
            _ => None,
        }
    }
}

/// A call of the kernel's that a thread sleeps in. It uses the open file itself: closing the number beside it doesn't end
/// it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Call {
    pub open: u32,
    /// How many bytes it has taken so far.
    pub done: u32,
    /// A signal has come for the thread.
    pub signalled: bool,
}

/// Linux's, on x86.
pub mod flags {
    pub const WRITE: u32 = 0o1;
    pub const READ_AND_WRITE: u32 = 0o2;
    pub const MAKE: u32 = 0o100;
    pub const NEW: u32 = 0o200;
    pub const CUT: u32 = 0o1000;
    pub const APPEND: u32 = 0o2000;
    pub const NO_WAIT: u32 = 0o4000;
    pub const CONTENTS_SAFE: u32 = 0o10000;
    pub const ALL_SAFE: u32 = 0o4010000;
    pub const DIRECTORY: u32 = 0o200000;
    pub const NO_LINK: u32 = 0o400000;
    // Windows's, which others haven't: what nobody else may while it is open; it is only asked about; it isn't to be a
    // directory; and its name goes with the last who has it open.
    pub const NO_READING: u32 = 1 << 24;
    pub const NO_WRITING: u32 = 1 << 25;
    pub const NO_DELETING: u32 = 1 << 26;
    pub const ASKS: u32 = 1 << 27;
    pub const NO_DIRECTORY: u32 = 1 << 28;
    pub const GOES: u32 = 1 << 29;
}

/// A JVM has the file with all of the JDK's classes open from its start: one that has no number left can load them still.
fn is_of_the_jvm(p: &Place) -> bool {
    matches!(p, Place::Jdk(name) if name.ends_with(".class"))
}

/// How many numbers a process may have open.
pub(crate) const MOST_OPEN: usize = 1024;

/// How many calls the kernel has done, for who wants to know whether anything of its could have changed. It is no part of
/// what the machine is: two machines that differ in nothing else are the same.
#[derive(Clone, Copy, Debug, Default)]
pub struct Served(pub u64);

impl PartialEq for Served {
    fn eq(&self, _: &Served) -> bool {
        true
    }
}
impl Eq for Served {}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Process {
    pub memory: Memory,
    /// Mutexes that are held, by address: by whom, and how many times.
    pub locks: BTreeMap<u64, (Owner, u32)>,
    /// Who waits to be notified on each mutex, the first the longest.
    pub waiting: BTreeMap<u64, Vec<Waiter>>,
    /// No longer among those, and without the mutex yet: how often each held it.
    pub woken: BTreeMap<Owner, u32>,
    /// Who waits for each mutex, where the JVM is one that keeps account of that.
    pub queues: BTreeMap<u64, Queue>,
    /// By thread: who waited for the mutex that it has just let go, one of whom it is still to wake.
    pub wakes: BTreeMap<u32, Vec<u32>>,
    /// Threads that wait to be notified, and were woken though they weren't.
    pub roused: BTreeSet<u32>,
    /// Threads that were notified and don't know: see [`Machine::may_be_overlooked`].
    pub unaware: BTreeSet<u32>,
    /// The threads that have a permit to park.
    pub permits: BTreeSet<u32>,
    /// Threads that were interrupted and haven't taken note of it.
    pub interrupted: BTreeSet<u32>,
    /// By number: which of the machine's open files.
    pub numbers: Vec<Option<u32>>,
    /// By thread: the call that it sleeps in.
    pub calls: BTreeMap<u32, Call>,
    /// By thread: the read or write of a file that it is in the middle of.
    pub halves: BTreeMap<u32, Half>,
    /// How it ended.
    pub ended: Option<i32>,
    /// Which process started it. None if none did, or if that has ended or has waited for this one's end.
    pub parent: Option<u32>,
    /// From where paths are meant that don't begin at the root.
    pub directory: String,
    /// What it said of signals. Of the others the kernel's own way holds.
    pub heeds: BTreeMap<i32, start::Heeds>,
    /// What it wrote to the console.
    pub output: Vec<u8>,
    /// What the wall clock said when it began.
    pub since: i64,
    pub program: Program,
    pub threads: Vec<Thread>,
}

/// Who has a mutex: a thread by its number; or a virtual thread, by the place of its object as a negative number, where
/// the JVM lets one keep its monitors when it leaves its carrier.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub struct Owner(pub i64);

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Waiter {
    pub who: Owner,
    /// How often it held the mutex.
    pub times: u32,
    /// The thread that stands still for it. None: a virtual thread that has left its carrier, or is about to.
    pub thread: Option<u32>,
    /// It looks from time to time whether the mutex is free. HotSpot 25 does so with a virtual thread that can't leave its
    /// carrier, where it enters a monitor; not after a notice.
    pub looks: bool,
}

/// Those who wait for a mutex, in HotSpot 25's way: who lets it go names the one who has waited longest, and until that
/// one has tried nobody else is woken. Anybody who comes by may still be quicker.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Queue {
    pub all: Vec<Waiter>,
    pub next: Option<Owner>,
}

/// What runs in a process: the part of its state that its threads share and that isn't in its memory.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Program {
    Jvm(Box<Jvm>),
    Toy(Toy),
    /// None: see [`crate::played`].
    Played(Played),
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
    Played(played::Thread),
}

impl Machine {
    /// The process of this number, if it hasn't ended.
    fn running(&self, n: i64) -> Option<&Process> {
        usize::try_from(n - 1).ok().and_then(|n| self.processes.get(n)).filter(|p| p.ended.is_none())
    }

    /// The same, or if it has ended and the one that started it hasn't waited for that yet. Windows
    /// keeps none so.
    fn known(&self, n: i64) -> Option<&Process> {
        let process = usize::try_from(n - 1).ok().and_then(|n| self.processes.get(n));
        process.filter(|p| p.ended.is_none() || p.parent.is_some() && !self.system.is_windows())
    }

    /// The time of one step, which this thread took.
    pub(crate) fn goes_by(&mut self, p: u32, t: u32) {
        let pace = self.counter.pace;
        self.counter.cycles = self.counter.cycles.saturating_add(pace);
        let thread = &mut self.processes[p as usize].threads[t as usize];
        thread.cycles = thread.cycles.saturating_add(pace);
    }

    pub fn new(name: &str) -> Machine {
        Machine {
            name: name.into(),
            system: System::Linux,
            counter: Counter::default(),
            clocks: Clocks::default(),
            disk: Disk::default(),
            open: BTreeMap::new(),
            sockets: Sockets::default(),
            file_locks: FileLocks::default(),
            random: 1,
            served: Served(0),
            console: Vec::new(),
            typed: VecDeque::new(),
            inbox: BTreeMap::new(),
            processes: Vec::new(),
            starts: Vec::new(),
            programs: BTreeSet::new(),
            quirks: [Quirk::LinuxListenerEnd].into(),
        }
    }

    /// Before it has a process: which system it has. What there is on its disk stays.
    pub fn runs(&mut self, system: System) {
        (self.system, self.sockets.system, self.disk.system) = (system, system, system);
        if !Quirk::LinuxListenerEnd.is_in(&[], system) {
            self.quirks.remove(&Quirk::LinuxListenerEnd);
        }
        self.sockets.next_port = system.ports().0;
        if system.is_windows() {
            // The counter that programs are given goes at 10 million a second there, whatever the processor's does.
            self.counter = Counter { cycles: 10_000_000, hertz: 10_000_000, ..self.counter };
            self.clocks.real_grain = 100;
            self.disk.folder(crate::os::windows::TEMPORARY).expect("nothing is there yet");
            self.disk.settle();
        }
        if system.is_mac() {
            // Apple's processors count 24 million a second, and the wall clock is told in whole microseconds.
            self.counter = Counter { cycles: 24_000_000, hertz: 24_000_000, ..self.counter };
            self.clocks.real_grain = 1_000;
            self.disk.links_to_private();
            self.disk.folder(MAC_TEMPORARY).expect("nothing is there yet");
            self.disk.settle();
        }
    }

    /// The faults that its system and this release of the JDK have, as [25, 0, 5, 1].
    pub fn has_quirks_of(&mut self, release: &[u16]) {
        for q in &QUIRKS {
            let has = q.quirk.is_in(release, self.system);
            // One that the release has and that can't be done here is among the limits.
            _ = self.quirk(q.name, has);
        }
    }

    /// Before the first step: whether it has this fault, whatever its JDK and system have.
    pub fn quirk(&mut self, name: &str, on: bool) -> Result<(), String> {
        let q = Quirk::named(name)?;
        let system = self.system;
        let set = |all: &mut BTreeSet<Quirk>| _ = if on { all.insert(q) } else { all.remove(&q) };
        let is_there = |v: u16| {
            let no = || format!("there is no {name} with JDK {v} on this system here");
            (!on || q.can_be_had(v, system)).then_some(()).ok_or_else(no)
        };
        if q.is_the_systems() {
            is_there(FIRST.0)?;
            set(&mut self.quirks);
            return Ok(());
        }
        let programs = self.processes.iter_mut().map(|p| (&mut p.memory, &mut p.program));
        for (memory, program) in programs.chain(self.starts.iter_mut().map(|s| (&mut s.0, &mut s.1))) {
            if let Program::Jvm(j) = program {
                is_there(j.version.0)?;
                set(&mut j.quirks);
                if q == Quirk::Arm32FinalFields {
                    memory.has_bare_final_fields(on);
                }
            }
        }
        Ok(())
    }

    /// Each that can be had with its system and its JVMs, by its name, and whether the machine has it.
    pub fn all_quirks(&self) -> Vec<(&'static str, bool)> {
        let programs = self.processes.iter().map(|p| &p.program).chain(self.starts.iter().map(|s| &s.1));
        let jvms = programs.filter_map(|p| match p {
            Program::Jvm(j) => Some((j.version.0, &j.quirks)),
            _ => None,
        });
        // The system's need no JVM.
        let all: Vec<_> = jvms.chain([(FIRST.0, &self.quirks)]).collect();
        let is_last = |i: usize| i + 1 == all.len();
        let can = |q: Quirk| {
            let mut those = all.iter().enumerate().filter(|(i, _)| q.is_the_systems() == is_last(*i));
            those.any(|(_, (v, _))| q.can_be_had(*v, self.system))
        };
        let has = |q: Quirk| all.iter().any(|(_, those)| those.contains(&q));
        QUIRKS.iter().filter(|q| can(q.quirk)).map(|q| (q.name, has(q.quirk))).collect()
    }

    /// Before the first step: another choice of all that the programs' world leaves open, and the same for the same
    /// number: the kernel's random bytes, the order of names in a directory, and see [`crate::jvm::Jvm::salt`]. 0 is how a
    /// machine begins.
    pub fn seed(&mut self, n: u64) {
        self.random = if n == 0 { 1 } else { jvm::mixed(n, 0) };
        self.disk.salt = n;
        self.jvms().for_each(|j| j.salt = n);
    }

    /// The machine has IPv6 too. Before the first step.
    pub fn has_ipv6(&mut self) {
        self.sockets.ipv6 = true;
        self.jvms().for_each(|j| j.ipv6 = true);
    }

    /// When the machine's JVMs collect. Before the first step, too.
    pub fn collects(&mut self, when: Collects) {
        self.jvms().for_each(|j| j.collects = when);
    }

    /// An option of `java`: a system property, `-Dname=value`, or one for modules, such as
    /// `--add-opens=java.base/java.lang=ALL-UNNAMED`. For all JVMs that haven't started, as the next two.
    pub fn option(&mut self, text: &str) -> Result<(), String> {
        self.jvms().try_for_each(|j| j.option(text))
    }

    /// What `main` is given.
    pub fn arguments(&mut self, all: &[String]) {
        self.jvms().for_each(|j| j.arguments = all.to_vec());
    }

    /// The environment variables of its programs, `NAME=value` each. Not told: none.
    pub fn environment(&mut self, all: &[String]) {
        self.jvms().for_each(|j| j.environment = all.to_vec());
    }

    /// The words that a process was started with, the program first.
    pub fn command(&self, p: u32) -> Vec<String> {
        match self.processes.get(p as usize).map(|p| &p.program) {
            Some(Program::Jvm(j)) => j.command_line(),
            Some(Program::Played(p)) => [&p.name].into_iter().chain(&p.arguments).cloned().collect(),
            _ => vec![],
        }
    }

    /// How many processors they tell their programs of. Not told: 4.
    pub fn processors(&mut self, n: u32) {
        self.jvms().for_each(|j| j.processors = n);
    }

    /// Its JVMs are those of a processor of 32 bits, whatever the JDK. Of one for 64 bits the classes are the same, but
    /// for few that say what it was built for. Before the first step.
    pub fn has_32_bits(&mut self) -> Result<(), String> {
        if self.system != System::Linux {
            return Err("a machine of 32 bits needs a JDK for Linux; any computer can read one".into());
        }
        let programs = self.processes.iter_mut().map(|p| (&mut p.memory, &mut p.program));
        for (memory, program) in programs.chain(self.starts.iter_mut().map(|s| (&mut s.0, &mut s.1))) {
            if !memory.runs_32_bits() {
                return Err("there is no HotSpot for POWER processors of 32 bits".into());
            }
            if let Program::Jvm(j) = program {
                j.has_32_bits();
                j.architecture = memory.architecture(j.width).into();
                j.full_barriers = memory.full_barriers();
            }
        }
        Ok(())
    }

    fn jvms(&mut self) -> impl Iterator<Item = &mut crate::jvm::Jvm> {
        let programs = self.processes.iter_mut().map(|p| &mut p.program);
        programs.chain(self.starts.iter_mut().map(|s| &mut s.1)).filter_map(|p| match p {
            Program::Jvm(j) => Some(&mut **j),
            _ => None,
        })
    }

    /// How deep each thread of the machine's JVMs can call, and how many bytes their heaps have: see
    /// [`crate::jvm::Jvm::stack`] and [`crate::jvm::Jvm::heap`]. Before the first step, too.
    pub fn limits(&mut self, stack: u32, heap: u64) {
        for j in self.jvms() {
            j.has_limits(stack, heap);
        }
    }

    /// A process and its first thread, now and whenever the machine is switched on. Simple: made from outside, not by
    /// another process.
    pub fn start(&mut self, memory: Memory, program: Program) -> usize {
        self.starts.push((memory.clone(), program.clone()));
        self.with_process(memory, program)
    }

    /// The same once, not when the machine is switched on again.
    pub(crate) fn with_process(&mut self, memory: Memory, program: Program) -> usize {
        let console = self.opened(Open {
            thing: Thing::Console,
            at: 0,
            flags: flags::READ_AND_WRITE,
            users: 3,
            told: 0,
            wrote: false,
            by: None,
        });
        let mut p = Process {
            memory,
            locks: BTreeMap::new(),
            waiting: BTreeMap::new(),
            queues: BTreeMap::new(),
            woken: BTreeMap::new(),
            wakes: BTreeMap::new(),
            roused: BTreeSet::new(),
            unaware: BTreeSet::new(),
            permits: BTreeSet::new(),
            interrupted: BTreeSet::new(),
            numbers: vec![Some(console); 3],
            calls: BTreeMap::new(),
            halves: BTreeMap::new(),
            ended: None,
            parent: None,
            directory: "/".into(),
            heeds: BTreeMap::new(),
            output: Vec::new(),
            since: self.clocks.read(&self.counter, Clock::Real),
            program,
            threads: Vec::new(),
        };
        p.spawn(None);
        self.processes.push(p);
        self.processes.len() - 1
    }

    /// The fewest cycles until the time that a thread waits for, if it does and that isn't over.
    pub fn timer(&self, r: &Request) -> Option<u64> {
        self.clocks.left(&self.counter, r.deadline()?).filter(|n| *n > 0)
    }

    /// The power fails and comes back. Of the machine nothing is left but what was safe on its disk, the wall clock,
    /// which has a battery, and what stands on the console; and it starts its programs again. Simple: no time goes by.
    pub fn power(&mut self) {
        let wall = self.clocks.read(&self.counter, Clock::Real);
        self.counter = Counter { cycles: self.counter.hertz, ..self.counter };
        self.clocks.restart(&self.counter, wall);
        self.disk.power();
        self.processes.clear();
        self.open.clear();
        self.file_locks = Default::default();
        self.sockets = self.sockets.restarted();
        self.typed.clear();
        self.inbox.clear();
        for (memory, program) in self.starts.clone() {
            self.with_process(memory, program);
        }
    }

    /// By Marsaglia's xorshift, which never leaves a state but nought. Nothing here is secret.
    fn random_byte(&mut self) -> u8 {
        let mut n = self.random.max(1);
        n ^= n << 13;
        n ^= n >> 7;
        n ^= n << 17;
        self.random = n;
        (n >> 56) as u8
    }

    pub(crate) fn opened(&mut self, o: Open) -> u32 {
        let n = (0..).find(|n| !self.open.contains_key(n)).expect("there are not so many");
        self.open.insert(n, o);
        n
    }

    /// A new number of the process's, to this.
    pub(crate) fn leads_to(&mut self, p: u32, thing: Thing, flags: u32) -> Result<u32, Error> {
        let process = &self.processes[p as usize];
        let is_free = matches!(&thing, Thing::File(place) if is_of_the_jvm(place));
        let fd = if is_free { process.lowest_number() } else { process.free_number()? };
        let told = if let Thing::File(place) = &thing { self.disk.told(place) } else { 0 };
        let n = self.opened(Open { thing, at: 0, flags, users: 1, told, by: None, wrote: false });
        self.processes[p as usize].put_number(fd, n);
        Ok(fd as u32)
    }

    fn is_console(&self, p: u32, fd: u32) -> bool {
        self.processes[p as usize].number(fd).is_some_and(|n| self.open[&n].thing == Thing::Console)
    }

    /// One number less leads to the open file; it ends with the last.
    pub(crate) fn closed(&mut self, n: u32) {
        let Some(o) = self.open.get_mut(&n) else { return };
        o.users -= 1;
        if o.users > 0 {
            return;
        }
        let o = self.open.remove(&n).expect("the same");
        self.ends_what_was_begun(n);
        self.sockets.forgets(n);
        let now = self.clocks.read(&self.counter, Clock::Monotonic);
        match o.thing {
            Thing::Socket(s) => self.sockets.close(s, now, false),
            Thing::Pipe { of, writes } => self.sockets.pipe_closes(of, writes),
            Thing::Watch(w) => _ = self.sockets.watches.remove(&w),
            Thing::Queue(q) => _ = self.sockets.queues.remove(&q),
            Thing::Counter(c) => _ = self.sockets.counters.remove(&c),
            Thing::Port(p) => _ = self.sockets.ports.remove(&p),
            Thing::Changes(c) => _ = self.sockets.changes.remove(&c),
            Thing::Console => {}
            Thing::File(ref place) => self.loses_locks(Holder::Open(n), place),
        }
        if let (Some(Place::Node(f)), true) = (o.place().cloned(), o.flags & flags::GOES != 0) {
            // Its name goes too, if it has one.
            if let Some(path) = self.disk.named(f) {
                let name = self.disk.name(&path).expect("it is there");
                let _ = self.disk.unlink(name, false, self.clocks.read(&self.counter, Clock::Real));
            }
        }
        if let Some(Place::Node(f)) = o.place().cloned() {
            if o.wrote {
                self.tells_change(f, o.by.clone(), happens::WRITTEN);
            }
            let others: Vec<_> = self.open.values().filter(|o| o.place() == Some(&Place::Node(f))).collect();
            let last_writer = others.iter().all(|o| o.flags & 3 == 0);
            if o.flags & 3 != 0 && last_writer {
                self.disk.closed(f);
            }
            self.unless_used(f);
        }
    }

    /// The process closes a number for it.
    pub(crate) fn has_closed(&mut self, p: u32, n: u32) {
        if let Some(place) = self.open[&n].place().cloned() {
            self.loses_locks(Holder::Process(p), &place);
        }
    }

    /// The listener that a thread stands before closing, if nobody else has it open and Linux does that in two steps.
    pub(crate) fn closes_in_two(&self, p: u32, r: &Request) -> Option<u32> {
        let (Request::Close { fd } | Request::Same { to: fd, .. }) = r else { return None };
        let o = &self.open[&self.processes[p as usize].number(*fd)?];
        match o.thing {
            Thing::Socket(s) if o.users == 1 && self.sockets.can_close_in_two(s) => {
                self.quirks.contains(&Quirk::LinuxListenerEnd).then_some(s)
            }
            _ => None,
        }
    }

    /// On Windows a socket that is closed is so for the threads that sleep in a call about it, too: they are told, and
    /// what they hold on to is a dead one.
    fn closes_at_once(&mut self, p: u32, n: u32) {
        let Thing::Socket(s) = self.open[&n].thing else { return };
        let mut writes = false;
        for (_, c) in self.processes[p as usize].calls.iter_mut().filter(|c| c.1.open == n) {
            c.signalled = true;
            writes |= c.done > 0;
        }
        if self.open[&n].users > 1 {
            let now = self.clocks.read(&self.counter, Clock::Monotonic);
            self.sockets.close(s, now, writes);
            self.open.get_mut(&n).expect("the same").thing = Thing::Socket(self.sockets.dead());
        }
    }

    /// A process that whoever drives the world plays: its number.
    pub fn plays(&mut self, name: &str, arguments: Vec<String>) -> u32 {
        self.with_process(Memory::plain(), Program::Played(Played { name: name.into(), arguments })) as u32
    }

    /// The thread of a process that is played.
    pub fn played(&self, p: u32) -> Option<&played::Thread> {
        match &self.processes.get(p as usize)?.threads.first()?.body {
            Body::Played(t) => Some(t),
            _ => None,
        }
    }

    /// It stands before this call now, and what came of the last is forgotten.
    pub fn tells_it(&mut self, p: u32, call: played::Call) -> Result<(), String> {
        let call = match call {
            played::Call::Rename { path, to } if self.system.is_windows() => played::Call::Move { path, to },
            call => call,
        };
        let process =
            self.processes.get_mut(p as usize).filter(|p| p.ended.is_none()).ok_or("the process has ended")?;
        match &mut process.threads[0].body {
            Body::Played(t) if t.next().is_some() => Err(format!("it is still in the last call:\n{}", t.shown())),
            Body::Played(t) => {
                *t = played::Thread { call: Some(call), answer: None };
                Ok(())
            }
            _ => Err("it has a program of its own".into()),
        }
    }

    /// The memory and the program of the first JVM that it is switched on with.
    pub(crate) fn first_jvm(&self) -> Option<(&Memory, &Jvm)> {
        self.starts.iter().find_map(|s| match &s.1 {
            Program::Jvm(j) => Some((&s.0, &**j)),
            _ => None,
        })
    }

    /// It is made to end, without a word to its program: `SIGKILL`, or Windows's `TerminateProcess`. False: it has ended.
    pub(crate) fn kill(&mut self, p: u32) -> bool {
        let runs = self.processes.get(p as usize).is_some_and(|p| p.ended.is_none());
        if runs {
            self.end(p, if self.system.is_windows() { 1 } else { 128 + 9 });
        }
        runs
    }

    /// The process's threads are gone, and what it had open is closed. Stores that its threads had done reach memory yet,
    /// where a file can be that others have mapped too.
    fn end(&mut self, p: u32, status: i32) {
        self.processes[p as usize].settle();
        self.carries_over();
        // Its children have nobody who could wait for them.
        self.processes.iter_mut().filter(|c| c.parent == Some(p)).for_each(|c| c.parent = None);
        let process = &mut self.processes[p as usize];
        process.ended = Some(status);
        process.threads.iter_mut().for_each(|t| t.gone = true);
        let calls = std::mem::take(&mut process.calls).into_values().map(|c| c.open);
        // What was written of a write stays.
        let halves = std::mem::take(&mut process.halves).into_values().map(|h| h.open);
        let numbers = std::mem::take(&mut process.numbers).into_iter().flatten();
        let nodes = process.memory.space.files().filter_map(|f| f.1.of.clone()).collect::<Vec<_>>();
        process.memory.space.unmap_all();
        self.file_locks.wanted.retain(|by, _| by.0 != p);
        for n in calls.chain(halves).chain(numbers).collect::<Vec<_>>() {
            self.has_closed(p, n);
            self.closed(n);
        }
        for of in nodes {
            if let Place::Node(n) = of {
                self.unless_used(n);
            }
        }
    }

    /// What the thread stands before; none if it is gone or isn't there.
    pub fn stands(&self, p: u32, t: u32) -> Result<Option<Request>, Stop> {
        let Some(process) = self.processes.get(p as usize) else {
            return Ok(None);
        };
        if process.wakes.contains_key(&t) {
            return Ok(Some(Request::Wakes));
        }
        process.threads.get(t as usize).map_or(Ok(None), |thread| process.next(thread))
    }

    /// Whether what a thread stands before is surely [`Request::Own`], and nothing holds it up.
    #[inline]
    pub(crate) fn is_at_a_plain_one(&self, p: u32, t: u32) -> bool {
        let Some(process) = self.processes.get(p as usize) else { return false };
        let Some(Thread { gone: false, body: Body::Jvm(thread), .. }) = process.threads.get(t as usize) else {
            return false;
        };
        let Program::Jvm(jvm) = &process.program else { return false };
        thread.is_at_a_plain_one(jvm) && !process.wakes.contains_key(&t) && !self.is_held_up(p, t, &Request::Own)
    }

    /// HotSpot 21 notifies in two steps: it takes the thread out of the wait set, and then writes down that it was
    /// notified. A thread that wakes by itself, by an interrupt or as its time is over, looks at both without the monitor.
    /// In between it finds itself neither waiting nor notified: it can throw, and nobody else gets the notice. Gives the
    /// thread that can overlook it like that, if this one stands before such a notice.
    pub fn may_be_overlooked(&self, p: u32, r: &Request) -> Result<Option<u32>, Stop> {
        let Request::Notify { at, all: false } = r else { return Ok(None) };
        let process = &self.processes[p as usize];
        if !process.has(Quirk::InterruptTakesNotify) {
            return Ok(None);
        }
        let Some(t) = process.waiting.get(at).and_then(|w| w.first()).and_then(|w| w.thread) else { return Ok(None) };
        let wakes = self.stands(p, t)?.is_some_and(|r| matches!(r, Request::Woken { .. }) && self.ready(p, t, &r));
        Ok(wakes.then_some(t))
    }

    /// Can the request be done now, or does the thread wait?
    pub fn ready(&self, p: u32, t: u32, r: &Request) -> bool {
        let p_number = p;
        let p = &self.processes[p as usize];
        let over = |d: &Option<Deadline>| d.is_some_and(|d| self.clocks.reached(&self.counter, d));
        if self.is_held_up(p_number, t, r) {
            return false;
        }
        match r {
            Request::Own
            | Request::Fill { .. }
            | Request::ClearInterrupt
            | Request::Clock(_)
            | Request::Length(_)
            | Request::Remember => true,
            Request::StoreFence(_)
            | Request::LoadFence
            | Request::Load { .. }
            | Request::Swap(_)
            | Request::Store { .. } => self.ways(p_number, t, r) > 0,
            Request::Wakes => true,
            Request::Loaded(_) => false,
            Request::Fence | Request::AfterVolatile if !p.memory.fences_wait() => true,
            // Who left it has gone on, and its mark in the object still says that it is taken.
            Request::Lock(a) | Request::TryLock(a, _) if p.memory.is_left_late(*a) => false,
            // On POWER it may not have heard yet that it is free.
            Request::Lock(a) | Request::Again(a) | Request::TryLock(a, _) | Request::TryAgain { at: a, .. }
                if !p.locks.contains_key(a) && !p.memory.has_heard(t, *a) =>
            {
                false
            }
            Request::TryLock(a, By::Code) => match p.locks.get(a) {
                Some(l) if l.0 != p.owner(t) => true,
                l => p.memory.can_enter(t, *a, l.is_some()),
            },
            Request::Unlock(_, By::Code) if p.memory.ways_to_leave(t).is_some() => self.ways(p_number, t, r) > 0,
            // It lets it go once more, and still has it.
            Request::Unlock(a, By::Code) if p.memory.lets_go_unseen() && p.locks.get(a).is_some_and(|l| l.1 > 1) => {
                true
            }
            // The rest waits until the thread's stores are in memory. For a fence and a locked instruction that is
            // the manual's rule; for a system call it is stricter than the manual, and simple.
            _ if !p.memory.at_rest(t) => false,
            // The kernel tells every processor that runs the process, which interrupts it: nothing is on its way then.
            Request::Unmap { .. } => (0..p.threads.len() as u32).all(|t| p.memory.at_rest(t)),
            Request::Resize { fd, .. } if self.is_mapped_by(p, *fd) => {
                (0..p.threads.len() as u32).all(|t| p.memory.at_rest(t))
            }
            // The same where all threads stand still.
            Request::Report(r) if r.stops_all() => p.all_stop(),
            Request::Lock(a) => p.locks.get(a).map_or_else(|| p.turn(*a, t), |l| l.0 == p.owner(t)),
            // It has to come to where it can stand still, and what it stored before is in memory then.
            Request::LookInside { thread, session, .. } => match (&p.program, p.threads.get(*thread as usize)) {
                (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(o), .. })) => {
                    p.memory.at_rest(*thread) && (o.can_be_thrown_out() || !o.is_inside(j, *session))
                }
                _ => true,
            },
            Request::Collect | Request::Room(_) => p.stands_still(),
            Request::Woken { until, heeds, .. } => {
                let roused = p.roused.contains(&t);
                roused || p.woken.contains_key(&p.owner(t)) || (*heeds && p.interrupted.contains(&t)) || over(until)
            }
            Request::Again(a) => !p.locks.contains_key(a) && p.turn(*a, t),
            Request::TakeList(at) => p.memory.at(*at, 4) != 0,
            Request::Park(until) => p.permits.contains(&t) || p.roused.contains(&t) || over(until),
            Request::Sleep(until) => p.interrupted.contains(&t) || over(&Some(*until)),
            Request::Lingers { socket, until } => {
                let has_arrived =
                    !self.sockets.sockets.get(&(*socket as u32).wrapping_sub(1)).is_some_and(|s| s.orphan);
                has_arrived || over(&Some(*until))
            }
            Request::Join(o) => p.threads.get(*o as usize).is_none_or(|o| o.gone),
            Request::Last => {
                let mut others = p.threads.iter().enumerate().filter(|(n, _)| *n != t as usize);
                others.all(|(n, o)| o.gone || p.daemon(n))
            }
            Request::Receive { port } => self.inbox.contains_key(port),
            Request::WaitFor { process, .. } => self.has_waited(p_number, *process),
            Request::Awaits { process, until } => {
                p.interrupted.contains(&t) || self.has_waited(p_number, *process) || over(until)
            }
            Request::Read { fd, .. } if !p.calls.contains_key(&t) && self.is_console(p_number, *fd) => {
                !self.typed.is_empty()
            }
            // Who sleeps in a call is woken; who comes to one falls asleep there, if there is nothing for it.
            Request::LockPart { .. } if p.calls.contains_key(&t) => {
                p.calls[&t].signalled || self.file_locks.can_have((p_number, t))
            }
            r => p.calls.get(&t).is_none_or(|c| c.signalled || self.goes(c.open, r) || over(&r.deadline())),
        }
    }

    /// How many ways there are to do the request now, the plainest first.
    pub fn ways(&self, p: u32, t: u32, r: &Request) -> usize {
        let memory = &self.processes[p as usize].memory;
        match r {
            Request::Load { at, size, order, base, address, .. } => {
                memory.ways_to_load(t, *at, *size, *order, *base, *address)
            }
            Request::Swap(s) => memory.ways_to_swap(t, s),
            Request::Store { at, size, order, address, known, .. } => {
                memory.ways_to_store(t, *at, *size, *order, *address, *known)
            }
            Request::Fence if !memory.fences_wait() => memory.ways_to_fence(t, Fences::Full),
            Request::LoadFence => memory.ways_to_fence(t, Fences::Loads),
            Request::StoreFence(stays) => memory.ways_to_fence(t, Fences::Stores(*stays)),
            Request::Unlock(a, By::Code) if memory.ways_to_leave(t).is_some() => {
                let held_once = self.processes[p as usize].locks.get(a).is_none_or(|l| l.1 == 1);
                if held_once {
                    memory.ways_to_leave(t).unwrap_or(1)
                } else {
                    1
                }
            }
            Request::Wakes => self.processes[p as usize].can_wake(t).len(),
            r => self.ready(p, t, r) as usize,
        }
    }

    /// Whether the thread can go on without this and do it later.
    pub fn can_put_off(&self, p: u32, t: u32, r: &Request) -> bool {
        let process = &self.processes[p as usize];
        let memory = &process.memory;
        if !self.reaches(p, r) {
            return false;
        }
        match r {
            Request::Swap(s) => memory.can_put_off_swap(t, s),
            Request::Unlock(a, By::Code) => {
                process.locks.get(a).is_some_and(|l| *l == (process.owner(t), 1))
                    && memory.can_put_off_leaving(t, process.waiting.contains_key(a))
                    && !memory.is_left_late(*a)
                    && !process.queues.contains_key(a)
                    && process.wait_for(*a).is_empty()
            }
            Request::Load { order, .. } => memory.can_put_off(*order, t, true),
            Request::Store { order, .. } => memory.can_put_off(*order, t, false),
            _ => false,
        }
    }

    /// Puts it off, and gives what the thread goes on with.
    pub fn puts_off(&mut self, p: u32, t: u32, r: Request) -> Answer {
        let memory = &mut self.processes[p as usize].memory;
        match r {
            Request::Swap(s) => {
                let (result, known) = memory.put_off_swap(t, &s);
                Answer::Read(result, known)
            }
            // Nobody waits for it.
            Request::Unlock(a, _) => {
                memory.put_off_leaving(t, a);
                Answer::Word(0)
            }
            Request::Load { at, size, address, .. } => Answer::Read(0, memory.leave_open(t, at, size, address)),
            Request::Store { at, size, value, order, address, known } => {
                memory.put_off_store(t, at, size, value, order, address, known);
                Answer::Done
            }
            _ => unreachable!("it can be put off"),
        }
    }

    /// Does what the thread asked, and gives it the answer. `way`: which of [`Machine::ways`]. A send is the world's, not the machine's.
    pub fn serve(&mut self, p: u32, t: u32, r: Request, way: usize) -> Result<Answer, Stop> {
        if !self.reaches(p, &r) {
            let at = match &r {
                Request::Load { at, .. } | Request::Store { at, .. } => Some(*at),
                Request::Swap(s) => Some(s.at),
                _ => None,
            };
            if at.is_some_and(|at| self.processes[p as usize].memory.space.is_past_end(at)) {
                return Ok(Answer::Error("EFAULT".into()));
            }
            return Err(Stop(format!("memory that is no longer mapped, or is past the end of its file: {r:?}")));
        }
        let process = &mut self.processes[p as usize];
        let who = process.owner(t);
        // The thread stays where it is.
        if process.memory.is_only_a_barrier(t, &r, way) {
            process.memory.sends_barrier(t, &r, way);
            return Ok(Answer::Asleep);
        }
        match r {
            Request::Own => Ok(Answer::Own),
            Request::Load { at, size, order, base, leads, address } => {
                let (value, known) = process.memory.read(t, at, size, order, base, leads, address, way);
                Ok(Answer::Read(value, known))
            }
            Request::Loaded(_) => unreachable!("it isn't ready"),
            Request::Store { at, size, value, order, address, known } => {
                process.memory.write(t, at, size, value, order, address, known, way);
                Ok(Answer::Done)
            }
            Request::Swap(s) => {
                let (value, known) = process.memory.swap_so(t, &s, way);
                Ok(Answer::Read(value, known))
            }
            Request::Fence => {
                process.memory.fences(t, Fences::Full, way);
                Ok(Answer::Done)
            }
            // The rule for being ready did it: the thread's stores are in memory. The views order volatile accesses.
            Request::AfterVolatile => Ok(Answer::Done),
            Request::Remember => {
                process.memory.remember(t);
                Ok(Answer::Done)
            }
            Request::Publish => {
                process.memory.publish(t, process.threads.len() as u32);
                Ok(Answer::Done)
            }
            Request::StoreFence(stays) => {
                process.memory.fences(t, Fences::Stores(stays), way);
                Ok(Answer::Done)
            }
            Request::Fill { at, bytes } => {
                process.memory.fill(at, &bytes);
                Ok(Answer::Done)
            }
            Request::Room(size) => Ok(Answer::Word(process.looks_for(size) as i64)),
            Request::Collect => {
                process.collect_as_wished(false);
                Ok(Answer::Done)
            }
            Request::Lock(a) => {
                process.takes(t, a, 1);
                Ok(Answer::Done)
            }
            Request::TryLock(a, _) if process.locks.get(&a).is_some_and(|l| l.0 != who) => Ok(Answer::Word(0)),
            Request::TryLock(a, _) => {
                process.takes(t, a, 1);
                Ok(Answer::Word(1))
            }
            Request::Unlock(a, by) => {
                // The JVM's own are of another kind, whose waiting threads nothing else wakes.
                let wait = if by == By::Code { process.wait_for(a) } else { vec![] };
                match process.locks.get_mut(&a) {
                    Some((o, 1)) if *o == who => {
                        process.is_to_wake(t, wait);
                        return Ok(Answer::Word(process.lets_go(t, a, way)));
                    }
                    Some((o, n)) if *o == who => *n -= 1,
                    _ => return stop("unlocking what the thread doesn't hold"),
                }
                Ok(Answer::Word(0))
            }
            Request::Wakes => {
                let wakes = process.can_wake(t)[way];
                process.wakes.remove(&t);
                process.roused.extend(wakes);
                Ok(Answer::Done)
            }
            Request::Wait { at: a, leaves } => {
                let Some((_, times)) = process.locks.get(&a).copied().filter(|l| l.0 == who) else {
                    return stop("waiting on what the thread doesn't hold");
                };
                process.is_to_wake(t, process.wait_for(a));
                let thread = (!leaves).then_some(t);
                process.waiting.entry(a).or_default().push(Waiter { who, times, thread, looks: false });
                Ok(Answer::Word(process.lets_go(t, a, 0)))
            }
            Request::Woken { at: a, heeds, .. } => {
                process.roused.remove(&t);
                if process.unaware.remove(&t) {
                    process.hear(t);
                    return Ok(Answer::Word(0));
                }
                let notified = process.woken.contains_key(&who);
                if heeds {
                    process.hear(t);
                }
                if !notified {
                    let w = process.waiting.get_mut(&a).expect("a thread waits until it is notified");
                    let w1 = w.remove(w.iter().position(|w| w.who == who).expect("the same"));
                    process.woken.insert(who, w1.times);
                    if w.is_empty() {
                        process.waiting.remove(&a);
                    }
                }
                Ok(Answer::Word(notified as i64))
            }
            Request::Again(a) => {
                let times = process.woken.remove(&who).expect("it has been woken");
                process.takes(t, a, times);
                Ok(Answer::Done)
            }
            Request::TryAgain { at: a, leaves } if process.locks.contains_key(&a) => {
                let looks = who.0 < 0 && !leaves;
                process.lines_up(a, Waiter { who, times: 1, thread: (!leaves).then_some(t), looks });
                Ok(Answer::Word(0))
            }
            Request::TryAgain { at: a, .. } => {
                let times = process.woken.remove(&who).unwrap_or(1);
                process.takes(t, a, times);
                Ok(Answer::Word(1))
            }
            Request::TakeList(at) => {
                let first = process.memory.at(at, 4);
                Ok(Answer::Word(process.memory.swap_so(t, &Swap::whole(at, 4, first, 0), 0).0))
            }
            Request::Notify { at, all } => {
                if process.locks.get(&at).is_none_or(|l| l.0 != who) {
                    return stop("notifying on what the thread doesn't hold");
                }
                let mut told = Vec::new();
                if let Some(w) = process.waiting.get_mut(&at) {
                    // Simple: HotSpot's order, and nobody wakes for no reason.
                    let woken: Vec<_> = w.drain(..if all { w.len() } else { 1 }).collect();
                    if w.is_empty() {
                        process.waiting.remove(&at);
                    }
                    for w in woken {
                        told.push(w.thread.map_or(w.who.0, |t| t as i64));
                        process.woken.insert(w.who, w.times);
                        process.lines_up(at, w);
                    }
                }
                Ok(Answer::Words(told))
            }
            Request::Clock(c) => Ok(Answer::Word(self.clocks.read(&self.counter, c))),
            Request::Length(at) => {
                let more = at.saturating_sub(self.clocks.read(&self.counter, Clock::Real));
                Ok(Answer::Word(self.clocks.read(&self.counter, Clock::Monotonic).saturating_add(more)))
            }
            Request::Sleep(_) => {
                process.hear(t);
                Ok(Answer::Done)
            }
            Request::Park(until) => {
                process.roused.remove(&t);
                // On Windows HotSpot looks at an absolute time before it looks for the permit, and leaves that if the time is
                // over. A thread that was there before it was over could as well have come late.
                let late = until.is_some_and(|u| u.clock == Clock::Real && self.clocks.reached(&self.counter, u));
                if late && process.has(Quirk::WindowsParkUntil) {
                    return Ok(Answer::Done);
                }
                if process.permits.remove(&t) {
                    process.memory.take(t, Key::Permit(t));
                }
                Ok(Answer::Done)
            }
            Request::Unpark(o) => {
                process.permits.insert(o);
                process.memory.hand(t, Key::Permit(o));
                Ok(Answer::Done)
            }
            Request::Interrupt(o) => {
                process.interrupted.insert(o);
                process.permits.insert(o);
                process.memory.hand(t, Key::Interrupt(o));
                process.memory.hand(t, Key::Permit(o));
                Ok(Answer::Done)
            }
            Request::LookInside { thread, session, error } => {
                let found = match (&process.program, process.threads.get_mut(thread as usize)) {
                    (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(o), .. })) => {
                        let is_inside = o.is_inside(j, session);
                        if is_inside && error != 0 {
                            o.is_thrown_out(error);
                        }
                        is_inside
                    }
                    _ => false,
                };
                process.memory.meet(t, thread);
                Ok(Answer::Word(found as i64))
            }
            Request::Look { thread, about } => Ok(Answer::Words(match process.threads.get(thread as usize) {
                Some(Thread { gone: false, body: Body::Jvm(o), .. }) => o.looked_at(about),
                _ => vec![],
            })),
            Request::Report(about) => {
                let told = process.reports(self.clocks.read(&self.counter, Clock::Monotonic), about);
                for o in (0..process.threads.len() as u32).filter(|o| *o != t && about.stops_all()) {
                    process.memory.meet(t, o);
                }
                Ok(Answer::Words(told))
            }
            Request::Spent { of, bytes } => {
                let n = process.spent(t, of, bytes);
                // Cycles make nanoseconds by the counter's own rate: nobody corrects that.
                let per = if bytes { 1 } else { self.counter.hertz };
                let count = |n: u64| (n as u128 * if bytes { 1 } else { 1_000_000_000 } / per as u128) as i64;
                Ok(Answer::Word(n.map_or(-1, count)))
            }
            Request::OpenNumbers => Ok(Answer::Word(process.numbers.iter().flatten().count() as i64)),
            Request::Holds(a) => Ok(Answer::Word(process.locks.get(&a).is_some_and(|l| l.0 == who) as i64)),
            Request::ClearInterrupt => {
                process.interrupted.remove(&t);
                Ok(Answer::Done)
            }
            Request::Peek(b) => Ok(Answer::Bytes(process.bytes(t, &b))),
            Request::LoadFence => {
                process.memory.fences(t, Fences::Loads, way);
                Ok(Answer::Done)
            }
            Request::Join(o) => {
                process.memory.take(t, Key::End(o));
                Ok(Answer::Done)
            }
            Request::Last => {
                for o in (0..process.threads.len()).filter(|o| process.threads[*o].gone) {
                    process.memory.take(t, Key::End(o as u32));
                }
                Ok(Answer::Done)
            }
            Request::Spawn(argument) => {
                let new = process.spawn(Some(argument));
                process.memory.begin(t, new);
                let live = process.threads.iter().filter(|t| !t.gone).count() as u32;
                if let Program::Jvm(j) = &mut process.program {
                    j.peak = j.peak.max(live);
                }
                Ok(Answer::Word(new as i64))
            }
            Request::Exit => {
                process.threads[t as usize].gone = true;
                process.memory.hand(t, Key::End(t));
                if process.threads.iter().all(|t| t.gone) {
                    self.served.0 += 1;
                    self.end(p, 0);
                }
                Ok(Answer::Done)
            }
            // Simple: the first is 1, as in a container, and nothing else runs on the machine.
            Request::Me => Ok(Answer::Word(p as i64 + 1)),
            Request::Since(n) => Ok(Answer::Word(self.known(n).map_or(-1, |p| p.since.div_euclid(1_000_000)))),
            Request::Ran(n) => {
                // Linux tells it in hundredths of a second.
                let grain = if self.system == System::Linux { 10_000_000 } else { 1 };
                let cycles = |p: &Process| p.threads.iter().map(|t| t.cycles).sum::<u64>();
                let time = |p| (cycles(p) as u128 * 1_000_000_000 / self.counter.hertz as u128) as i64;
                Ok(Answer::Word(self.known(n).map_or(-1, |p| time(p) / grain * grain)))
            }
            Request::CommandLine(n) => {
                let line = self.running(n).map_or(vec![], |_| self.command(n as u32 - 1));
                Ok(Answer::Bytes(line.iter().flat_map(|w| w.bytes().chain([0])).collect()))
            }
            Request::Launch(l) => {
                self.served.0 += 1;
                self.launches(p, t, &l)
            }
            Request::WaitFor { process, reaps } => {
                Ok(self.waited(p, process, reaps).unwrap_or_else(|e| Answer::Error(e.into())))
            }
            Request::Awaits { .. } => {
                process.hear(t);
                Ok(Answer::Done)
            }
            Request::Signals { process, signal } => {
                self.served.0 += 1;
                let there = u32::try_from(process - 1).is_ok_and(|n| self.signals(n, signal));
                Ok(if there { Answer::Word(0) } else { Answer::Error("ESRCH".into()) })
            }
            Request::Heeds { signal, how } => {
                let was = match how {
                    None => process.heeds.remove(&signal),
                    Some(how) => process.heeds.insert(signal, how),
                };
                Ok(Answer::Word(was.map_or(0, |h| 1 + (h == start::Heeds::Tells) as i64)))
            }
            // Nobody, if it is one that no process started.
            Request::Parent(n) => Ok(Answer::Word(self.known(n).map_or(-1, |c| c.parent.map_or(0, |p| p as i64 + 1)))),
            Request::Processes => Ok(Answer::Word(self.processes.len() as i64)),
            Request::Host => Ok(Answer::Bytes(self.name.clone().into_bytes())),
            Request::Random(count) => Ok(Answer::Bytes((0..count).map(|_| self.random_byte()).collect())),
            Request::End(status) => {
                self.served.0 += 1;
                self.end(p, status);
                Ok(Answer::Done)
            }
            Request::Receive { port } => {
                let waiting = self.inbox.get_mut(&port).expect("ready");
                let bytes = waiting.pop_front().expect("no empty ones are kept");
                if waiting.is_empty() {
                    self.inbox.remove(&port);
                }
                Ok(Answer::Bytes(bytes))
            }
            Request::Send { .. } | Request::LookUp(_) | Request::NameOf(_) => unreachable!("the world's"),
            r => {
                self.served.0 += 1;
                let known = match self.processes[p as usize].halves.remove(&t) {
                    Some(half) => {
                        let open = half.open;
                        let known = self.file(p, t, r, Some(half));
                        self.closed(open);
                        known
                    }
                    None => self.kernel(p, t, &r).unwrap_or_else(|| self.file(p, t, r, None)),
                };
                match known {
                    Err(crate::disk::TOO_LONG) => stop(crate::disk::TOO_LONG),
                    known => Ok(known.unwrap_or_else(|e| Answer::Error(e.into()))),
                }
            }
        }
    }

    /// The calls about files. Each is one step, but for what a thread has done already of a read or a write: `half`.
    fn file(&mut self, p: u32, t: u32, r: Request, half: Option<Half>) -> Result<Answer, Error> {
        let now = self.clocks.read(&self.counter, Clock::Real);
        let process = &self.processes[p as usize];
        let raw = |b: &Bytes| String::from_utf8_lossy(&process.bytes(t, b)).into_owned();
        let (system, disk) = (self.system, &self.disk);
        let always_full = system.is_mac() && !process.has(Quirk::MacosSync);
        let text = |b: &Bytes| disk.here(&process.whole(raw(b)));
        let number = |fd: u32| process.number(fd).ok_or("EBADF");
        let its_own = |fd: u32| half.as_ref().map_or_else(|| number(fd), |h| Ok(h.open));
        match r {
            Request::Open { path, flags, mode } => {
                let path = text(&path)?;
                if !matches!(self.disk.find(&path), Ok(place) if is_of_the_jvm(&place)) {
                    process.free_number()?;
                }
                if system.is_windows() {
                    if let Ok(place) = self.disk.find(&path) {
                        if flags & flags::NO_DIRECTORY != 0 && self.disk.bytes(&place).is_err() {
                            return Err("EACCES");
                        }
                        self.shares(&place, flags)?;
                    }
                }
                let was_there = self.disk.find(&path).is_ok();
                if flags & 3 != 0 || !was_there {
                    self.tells_directory(&path);
                }
                let place = self.place(&path, flags, mode, now)?;
                let by = self.name_in(&path);
                // It has been written now also if it was empty.
                if let (Place::Node(n), true) = (&place, was_there && flags & flags::CUT > 0) {
                    self.resizes(*n, 0, now);
                    self.tells_change(*n, by.clone(), happens::WRITTEN);
                }
                let fd = self.leads_to(p, Thing::File(place), flags)?;
                let n = self.processes[p as usize].number(fd).expect("it was given");
                self.open.get_mut(&n).expect("the same").by = by;
                Ok(Answer::Word(fd as i64))
            }
            Request::Read { fd, max, at } => {
                let n = its_own(fd)?;
                let o = &self.open[&n];
                if o.flags & 3 == flags::WRITE {
                    return Err("EBADF");
                }
                let Some(place) = o.place() else {
                    // A line at the most, as a terminal gives it.
                    let line = self.typed.iter().position(|b| *b == b'\n').map_or(self.typed.len(), |n| n + 1);
                    return Ok(Answer::Bytes(self.typed.drain(..line.min(max as usize)).collect()));
                };
                if let Place::Device(d) = *place {
                    let mut bytes = vec![0; if d == Device::Null { 0 } else { max as usize }];
                    if matches!(d, Device::Random | Device::Urandom) {
                        bytes.iter_mut().for_each(|b| *b = self.random_byte());
                    }
                    return Ok(Answer::Bytes(bytes));
                }
                if at.is_some_and(|at| at + max as u64 > i64::MAX as u64) && !system.is_windows() {
                    return Err("EINVAL");
                }
                self.may_use(n, at.unwrap_or(o.at), max as u64, false)?;
                // Simple: all that there is and was asked for, never fewer; and a write writes all.
                let all = self.disk.bytes(place)?;
                let mut bytes = half.map_or(vec![], |h| h.read);
                let from = (at.unwrap_or(o.at) as usize + bytes.len()).min(all.len());
                bytes.extend_from_slice(&all[from..(from + max as usize - bytes.len()).min(all.len())]);
                if at.is_none() {
                    self.open.get_mut(&n).expect("the same").at += bytes.len() as u64;
                }
                Ok(Answer::Bytes(bytes))
            }
            Request::Scatter { fd, from, count } => {
                let places = process.parts(t, from, count);
                let max = places.iter().map(|l| l.1).sum::<u64>().min(i32::MAX as u64) as u32;
                let Answer::Bytes(bytes) = self.file(p, t, Request::Read { fd, max, at: None }, half)? else {
                    unreachable!("it read")
                };
                Ok(calls::in_parts(places, bytes))
            }
            Request::Write { fd, bytes, at } => {
                let mut bytes = process.bytes(t, &bytes);
                let n = its_own(fd)?;
                let done = half.as_ref().map_or(0, |h| h.done as usize);
                let o = &self.open[&n];
                // On Windows the last place of all stands for the end, and the file's own place goes along with it.
                let is_end = at == Some(u64::MAX) && self.disk.system.is_windows();
                let (ends, at) = (is_end || o.flags & flags::APPEND > 0, at.filter(|_| !is_end));
                if let (Some(place), true) = (o.place(), o.flags & 3 != 0) {
                    let end = || self.disk.bytes(place).map_or(0, |b| b.len() as u64);
                    let from = if ends { end() } else { at.unwrap_or(o.at) };
                    self.may_use(n, from, bytes.len() as u64, true)?;
                }
                let o = self.open.get_mut(&n).expect("a number leads somewhere");
                match &o.thing {
                    Thing::File(Place::Device(Device::Full)) if o.flags & 3 != 0 => return Err("ENOSPC"),
                    // Simple: what is written to the random ones changes nothing.
                    Thing::File(Place::Device(_)) if o.flags & 3 != 0 => {}
                    Thing::Console => {
                        self.console.extend_from_slice(&bytes);
                        self.processes[p as usize].output.extend_from_slice(&bytes);
                    }
                    Thing::File(Place::Node(f)) if o.flags & 3 != 0 => {
                        // To the end also with a place given: that is Linux's way and not POSIX's.
                        let end = self.disk.bytes(&Place::Node(*f))?.len() as u64;
                        let from = if ends { end } else { at.unwrap_or(o.at) };
                        let from = half.as_ref().map_or(from, |h| h.from);
                        let (f, was) = (*f, o.at);
                        let rest = match self.disk.fits(f, from as usize + done, bytes.len() - done) {
                            Err(_) if done > 0 => 0,
                            fits => fits?,
                        };
                        bytes.truncate(done + rest);
                        let now = half.as_ref().map_or(now, |h| h.since);
                        self.puts(f, from + done as u64, &bytes[done..], now, (p, t));
                        let o = self.open.get_mut(&n).expect("the same");
                        if at.is_none() && !bytes.is_empty() {
                            o.at = from + bytes.len() as u64;
                        }
                        if o.flags & flags::CONTENTS_SAFE > 0 {
                            self.disk.sync(f, o.flags & flags::ALL_SAFE != flags::ALL_SAFE);
                            if always_full {
                                self.disk.full_sync(f);
                            }
                        }
                        // Who is told of it doesn't go on in the file, but the bytes are there.
                        let safe = match o.flags & flags::CONTENTS_SAFE > 0 {
                            true => self.disk.tells(f, Some(&mut o.told)),
                            false => Ok(()),
                        };
                        if safe.is_err() {
                            o.at = was;
                        }
                        let by = o.by.clone();
                        safe?;
                        if !bytes.is_empty() {
                            match system.is_windows() {
                                true => self.open.get_mut(&n).expect("the same").wrote = true,
                                false => self.tells_change(f, by, happens::WRITTEN),
                            }
                        }
                    }
                    _ => return Err("EBADF"),
                }
                Ok(Answer::Word(bytes.len() as i64))
            }
            Request::Seek { fd, to, from } => {
                let o = self.open.get_mut(&number(fd)?).expect("the same");
                let place = o.place().ok_or("ESPIPE")?;
                if let Place::Device(_) = place {
                    return Ok(Answer::Word(0));
                }
                let base = match from {
                    0 => 0,
                    1 => o.at as i64,
                    _ => self.disk.bytes(place)?.len() as i64,
                };
                let to = base.checked_add(to).and_then(|n| u64::try_from(n).ok());
                o.at = to.filter(|n| *n <= self.disk.longest()).ok_or("EINVAL")?;
                Ok(Answer::Word(o.at as i64))
            }
            Request::Left { fd } => {
                let o = &self.open[&number(fd)?];
                let Some(place) = o.place() else { return Ok(Answer::Word(self.typed.len() as i64)) };
                Ok(Answer::Word((self.disk.bytes(place)?.len() as i64 - o.at as i64).max(0)))
            }
            Request::Resize { fd, size } => {
                let n = number(fd)?;
                let o = &self.open[&n];
                match o.place().cloned() {
                    Some(Place::Node(f)) if o.flags & 3 != 0 && self.disk.directory(f).is_none() => {
                        self.disk.allows(size)?;
                        let shorter = self.disk.bytes(&Place::Node(f))?.len() > size as usize;
                        self.may_cut(&Place::Node(f), system.is_windows() && shorter)?;
                        let by = self.open[&n].by.clone();
                        self.resizes(f, size as usize, now);
                        self.open.get_mut(&n).expect("the same").wrote = system.is_windows();
                        self.tells_change(f, by, happens::WRITTEN);
                        Ok(Answer::Done)
                    }
                    _ => Err("EINVAL"),
                }
            }
            Request::Mode { fd, mode } => match self.open[&number(fd)?].place().cloned() {
                Some(Place::Node(f)) => {
                    let by = self.open[&number(fd)?].by.clone();
                    self.disk.set_mode(f, mode);
                    self.tells_change(f, by, happens::ABOUT);
                    Ok(Answer::Done)
                }
                Some(Place::Device(_)) => Err("EPERM"),
                None => Err("EINVAL"),
                _ => Err("EROFS"),
            },
            Request::Changed { fd, at } => match self.open[&number(fd)?].place().cloned() {
                Some(Place::Node(f)) => {
                    let by = self.open[&number(fd)?].by.clone();
                    self.disk.nodes.get_mut(&f).expect("open").changed = at;
                    self.tells_change(f, by, happens::ABOUT);
                    Ok(Answer::Done)
                }
                Some(Place::Device(_)) => Err("EPERM"),
                _ => Err("EROFS"),
            },
            Request::Attribute { fd, call } => {
                let n = number(fd)?;
                let place = self.open[&n].place().cloned().ok_or("EPERM")?;
                let file = if let Place::Node(f) = place { Some(f) } else { None };
                let all = file.map_or(&[][..], |f| &self.disk.nodes[&f].attributes);
                let given = |bytes: Vec<u8>, most: u32| match most {
                    0 => Ok(Answer::Word(bytes.len() as i64)),
                    _ if bytes.len() > most as usize => Err("ERANGE"),
                    _ => Ok(Answer::Bytes(bytes)),
                };
                let (name, value) = match call {
                    AttributeCall::Names { most } => {
                        let names = all.iter().flat_map(|a| a.0.bytes().chain([0])).collect();
                        return given(names, most);
                    }
                    AttributeCall::Get { name, most } => {
                        self.may(&place, 4)?;
                        let none = if system.is_mac() { "ENOATTR" } else { "ENODATA" };
                        let found = file.and_then(|f| self.disk.nodes[&f].attribute(&raw(&name)));
                        return given(found.ok_or(none)?.clone(), most);
                    }
                    AttributeCall::Set { name, value } => (raw(&name), Some(process.bytes(t, &value))),
                    AttributeCall::Remove { name } => (raw(&name), None),
                };
                let f = file.ok_or("EROFS")?;
                self.may(&place, 2)?;
                self.disk.set_attribute(f, &name, value)?;
                let by = self.open[&n].by.clone();
                self.tells_change(f, by, happens::ABOUT);
                Ok(Answer::Done)
            }
            Request::Sync { fd, contents_only, full } => match self.open.get_mut(&number(fd)?) {
                Some(Open { thing: Thing::File(Place::Node(f)), told, by, wrote, .. }) => {
                    let (f, wrote) = (*f, std::mem::take(wrote).then(|| by.clone()).flatten());
                    if full || always_full {
                        self.disk.full_sync(f);
                    } else {
                        self.disk.sync(f, contents_only);
                    }
                    self.disk.tells(f, Some(told))?;
                    self.tells_change(f, wrote, happens::WRITTEN);
                    Ok(Answer::Done)
                }
                Some(Open { thing: Thing::File(Place::Jdk(_)), .. }) => Ok(Answer::Done),
                _ => Err("EINVAL"),
            },
            Request::Map { of, from, count, writes, private } => {
                let place = match of {
                    Of::Path(path) | Of::Itself(path) => self.disk.find(&text(&path)?)?,
                    Of::Number(fd) => {
                        let o = &self.open[&number(fd)?];
                        let mode = o.flags & 3;
                        if mode == flags::WRITE || writes && !private && mode == 0 {
                            return Err("EACCES");
                        }
                        o.place().cloned().ok_or("ENODEV")?
                    }
                };
                // Simple: Linux can map the one that gives noughts.
                if let Place::Device(_) = place {
                    return Err("ENODEV");
                }
                let bytes = self.disk.bytes(&place).map_err(|_| "ENODEV")?;
                let count = if count == u64::MAX { bytes.len() as u64 } else { count };
                if count == 0 || !from.is_multiple_of(PAGE) {
                    return Err("EINVAL");
                }
                let space = &mut self.processes[p as usize].memory.space;
                let at = space.map(place, bytes, self.disk.jdk.as_ref(), private, (from, count)).ok_or("ENOMEM")?;
                Ok(Answer::Words(vec![at as i64, count as i64]))
            }
            Request::Unmap { at, count } => {
                let space = &mut self.processes[p as usize].memory.space;
                let of = space.files().find(|f| f.0 <= at && f.1.parts.contains(&(at - f.0, count)));
                let of = of.and_then(|f| f.1.of.clone());
                if !space.unmap(at, count) {
                    return Err("EINVAL");
                }
                if let Some(Place::Node(n)) = of {
                    self.unless_used(n);
                }
                Ok(Answer::Done)
            }
            Request::SyncMapped { at, count } => {
                let space = &self.processes[p as usize].memory.space;
                let of = space.files().find(|f| f.1.parts.iter().any(|p| f.0 + p.0 <= at && at < f.0 + p.0 + p.1));
                let (start, file) = of.ok_or("ENOMEM")?;
                if let Some(Place::Node(n)) = file.of {
                    let from = at - start;
                    // The JDK for Windows writes the part out, and then has all of the file flushed.
                    if self.disk.system.is_windows() {
                        self.disk.sync(n, false);
                        return Ok(Answer::Done);
                    }
                    self.disk.sync_part(n, (from / PAGE * PAGE, (from + count).next_multiple_of(PAGE)));
                    if always_full {
                        self.disk.full_sync(n);
                    }
                    // Simple: the first who has it open here knows what the mapping was told.
                    let numbers = &self.processes[p as usize].numbers;
                    let is_mine = |i: &u32, o: &Open| numbers.contains(&Some(*i)) && o.place() == Some(&Place::Node(n));
                    let mine = self.open.iter_mut().find(|(i, o)| is_mine(i, o));
                    self.disk.tells(n, mine.map(|(_, o)| &mut o.told))?;
                }
                Ok(Answer::Done)
            }
            Request::Close { fd } => {
                let n = number(fd)?;
                let was = &self.open[&n];
                if let (Thing::Socket(s), true) = (&was.thing, was.flags & flags::NO_WAIT != 0) {
                    if self.sockets.refuses_to_close(*s) {
                        // The JDK has forgotten the number by then, so it stays open.
                        return Err("EAGAIN");
                    }
                }
                self.processes[p as usize].numbers[fd as usize] = None;
                self.has_closed(p, n);
                if system.is_windows() {
                    self.closes_at_once(p, n);
                }
                let was = &self.open[&n];
                let (socket, waits) = (was.thing.clone(), was.flags & flags::NO_WAIT == 0);
                self.closed(n);
                let now = self.now();
                Ok(match socket {
                    Thing::Socket(s) if self.sockets.lingers(s, waits, now) => Answer::Word(s as i64 + 1),
                    _ => Answer::Done,
                })
            }
            Request::LingersUntil(n) => {
                let socket = self.sockets.sockets.get(&(n as u32).wrapping_sub(1));
                Ok(Answer::Word(socket.and_then(|s| s.lingers).unwrap_or(0)))
            }
            Request::Lingers { socket, .. } => {
                self.sockets.has_lingered((socket as u32).wrapping_sub(1));
                Ok(Answer::Done)
            }
            Request::PathOf { fd } => match self.open[&number(fd)?].place() {
                Some(Place::Node(n)) => {
                    let path = self.disk.named(*n).ok_or("ENOENT")?;
                    Ok(Answer::Bytes(self.disk.there(&path).into_bytes()))
                }
                Some(Place::Jdk(path)) => Ok(Answer::Bytes(self.disk.there(&format!("/jdk/{path}")).into_bytes())),
                _ => Err("EINVAL"),
            },
            Request::Stat(of) => Ok(match of {
                Of::Path(path) => self.disk.asked(&process.whole(raw(&path)), None)?,
                Of::Itself(path) => self.disk.stat(&self.disk.itself(&text(&path)?)?),
                Of::Number(fd) => match self.open[&number(fd)?].place() {
                    None => Answer::Words(vec![0o020620, 0, 1, 0, 0]),
                    Some(place) => self.disk.stat(place),
                },
            }),
            Request::List(path) => {
                let folder = text(&path)?;
                let place = self.disk.find(&folder)?;
                let names = self.disk.listed(&place).ok_or("ENOTDIR")?;
                self.may(&place, 4)?;
                Ok(Answer::Names(names, Vec::new()))
            }
            Request::Streams(path) => {
                let place = self.disk.find(&text(&path)?)?;
                let names = match place {
                    Place::Node(n) => self.disk.stream_names(n),
                    _ => Vec::new(),
                };
                Ok(Answer::Names(names, Vec::new()))
            }
            Request::CopyStreams { fd, to } => {
                let node = |fd| match self.open[&number(fd)?].place() {
                    Some(Place::Node(n)) => Ok(Some(*n)),
                    _ => Ok::<_, Error>(None),
                };
                if let (Some(from), Some(to)) = (node(fd)?, node(to)?) {
                    self.disk.copy_streams(from, to, now);
                }
                Ok(Answer::Done)
            }
            Request::Find(path) => {
                let path = process.whole(raw(&path));
                let what = |place: &Place| match self.disk.stat(place) {
                    Answer::Words(w) => w,
                    _ => unreachable!("so it says what it is"),
                };
                let Some(folder) = path.strip_suffix('*') else {
                    let real = self.disk.real(&self.disk.here(&path)?)?;
                    let name = real.rsplit('/').next().unwrap_or_default().to_string();
                    let what = what(&self.disk.find(&real)?);
                    return Ok(Answer::Names(vec![name], vec![what]));
                };
                let folder = self.disk.here(folder)?;
                // It says that the path is wrong if the directory isn't there, too.
                let place = self.disk.find(&folder).map_err(|e| if e == "ENOENT" { "ENOTDIR" } else { e })?;
                let mut names = self.disk.listed(&place).ok_or("ENODIRECTORY")?;
                if place != Place::Node(crate::disk::ROOT) {
                    names.splice(0..0, [".".to_string(), "..".to_string()]);
                }
                let all = names.iter().map(|n| Ok(what(&self.disk.find(&format!("{folder}/{n}"))?)));
                let all = all.collect::<Result<_, Error>>()?;
                if names.is_empty() {
                    return Err("ENOENT");
                }
                Ok(Answer::Names(names, all))
            }
            Request::Twin { fd } => {
                let n = number(fd)?;
                let twin = process.free_number()?;
                self.open.get_mut(&n).expect("it is open").users += 1;
                self.processes[p as usize].put_number(twin, n);
                Ok(Answer::Word(twin as i64))
            }
            Request::Path { path, call } => {
                let path = process.whole(raw(&path));
                if let PathCall::Real { must } = call {
                    return self.disk.asked(&path, Some(must));
                }
                let path = self.disk.here(&path)?;
                match call {
                    PathCall::May(what) => {
                        let place = self.disk.find(&path)?;
                        self.may(&place, what)?;
                    }
                    PathCall::Space => {
                        self.disk.find(&path)?;
                        let (free, all) = self.disk.space();
                        return Ok(Answer::Words(vec![free as i64, all as i64]));
                    }
                    PathCall::MakeDirectory(mode) => {
                        let (d, name) = self.new_name(&path)?;
                        self.disk.fits_directory()?;
                        self.tells_directory(&path);
                        self.disk.make((d, name), true, mode & !0o022, now);
                        self.tells((d, name), happens::MADE, true);
                    }
                    PathCall::Remove { directory } => {
                        let name = self.old_name(&path)?;
                        if let (true, Ok(Place::Node(n))) = (system.is_windows(), self.disk.find(&path)) {
                            self.may_go(n)?;
                            if self.disk.nodes[&n].mode & 0o200 == 0 {
                                return Err("EACCES");
                            }
                        }
                        let n = self.disk.unlink(name, directory, now)?;
                        self.reports_end(name, n);
                        self.unless_used(n);
                        self.tells(name, happens::REMOVED, directory);
                    }
                    PathCall::Rename(to) => {
                        let to_path = text(&to)?;
                        self.disk.name(&path).and(self.disk.name(&to_path))?;
                        let (from, to) = (self.old_name(&path)?, self.in_directory(&to_path)?);
                        let n = self.disk.itself(&path)?;
                        let is_same = self.disk.itself(&path).ok() == self.disk.itself(&to_path).ok();
                        let old = self.disk.rename(from, to, now)?;
                        if let (Place::Node(n), false) = (n, is_same) {
                            self.tells_rename(n, from, to);
                        }
                        if let Some(old) = old {
                            self.tells_change(old, None, happens::ABOUT);
                            self.unless_used(old);
                        }
                    }
                    PathCall::Link(to) => {
                        let to = text(&to)?;
                        // Linux gives a link itself another name, macOS what it leads to.
                        let place = if system.is_mac() { self.disk.find(&path) } else { self.disk.itself(&path) };
                        let Place::Node(n) = place? else { return Err("EXDEV") };
                        let to = self.new_name(&to)?;
                        self.disk.link(n, to, now)?;
                        self.tells(to, happens::MADE, false);
                    }
                    PathCall::MakeLink(to) => {
                        let to = raw(&to);
                        if to.is_empty() {
                            return Err("ENOENT");
                        }
                        let (d, name) = self.new_name(&path)?;
                        self.disk.make_link((d, name), &to, now);
                        self.tells((d, name), happens::MADE, false);
                    }
                    PathCall::LinkTo => {
                        let place = self.disk.itself(&path)?;
                        return match place {
                            Place::Node(n) if self.disk.is_link(n) => {
                                Ok(Answer::Bytes(self.disk.bytes(&place)?.into()))
                            }
                            _ => Err("EINVAL"),
                        };
                    }
                    PathCall::Clone(to) => {
                        let place = self.disk.find(&path)?;
                        self.may(&place, 4)?;
                        let Place::Node(n) = place else { return Err("EXDEV") };
                        self.disk.bytes(&place)?;
                        let to = text(&to)?;
                        let to = self.in_directory(&to)?;
                        if self.disk.has(to.0, to.1) {
                            return Err("EEXIST");
                        }
                        self.disk.copy(n, to, now);
                    }
                    // Windows's, which says what may be.
                    PathCall::Move { to, replaces } => {
                        let whole = text(&to)?;
                        let (from, to) = (self.in_directory(&path)?, self.in_directory(&whole)?);
                        let node = |name: &str| match self.disk.find(name) {
                            Ok(Place::Node(n)) => Some(n),
                            _ => None,
                        };
                        let (n, old) = (node(&path).ok_or("ENOENT")?, node(&whole));
                        self.may_go(n)?;
                        self.holds_nothing_open(n)?;
                        match old.filter(|o| *o != n) {
                            Some(_) if !replaces => return Err("EEXIST"),
                            Some(old) => self.may_be_replaced(old)?,
                            None => {}
                        }
                        let gone = self.disk.rename(from, to, now)?;
                        if let Some(old) = gone {
                            self.tells(to, happens::REMOVED, false);
                            self.unless_used(old);
                        }
                        // Another case of the same name isn't told.
                        if old != Some(n) {
                            self.tells_rename(n, from, to);
                        }
                    }
                    PathCall::Real { .. } => unreachable!("answered already"),
                    PathCall::Time { at, itself: true } => {
                        let Place::Node(n) = self.disk.itself(&path)? else { return Err("EROFS") };
                        let by = self.disk.name(&path).ok().map(|(d, name)| (d, name.to_string()));
                        self.disk.nodes.get_mut(&n).expect("found").changed = at;
                        self.tells_change(n, by, happens::ABOUT);
                    }
                    PathCall::Mode(_) | PathCall::Attributes(_) | PathCall::Time { .. } => {
                        let Place::Node(n) = self.disk.find(&path)? else { return Err("EROFS") };
                        let was = self.disk.nodes[&n].mode;
                        match call {
                            PathCall::Mode(mode) => self.disk.set_mode(n, mode),
                            PathCall::Attributes(a) => {
                                let is_directory = self.disk.directory(n).is_some();
                                let mode = self.disk.nodes[&n].mode;
                                self.disk.set_mode(n, crate::os::windows::with_attributes(mode, is_directory, a));
                            }
                            PathCall::Time { at, .. } => self.disk.nodes.get_mut(&n).expect("found").changed = at,
                            _ => unreachable!("one of the three"),
                        }
                        // Windows doesn't tell of attributes that it has already.
                        if !matches!(call, PathCall::Attributes(_)) || self.disk.nodes[&n].mode != was {
                            self.tells_change(n, self.name_in(&path), happens::ABOUT);
                        }
                    }
                }
                Ok(Answer::Done)
            }
            r => unreachable!("not about files: {r:?}"),
        }
    }

    /// What `open` opens: finds it, or makes it.
    pub(crate) fn place(&mut self, path: &str, flags: u32, mode: u32, now: i64) -> Result<Place, Error> {
        let writes = flags & 3 != 0 || flags & flags::CUT > 0;
        // A new file isn't made where a link leads, but one that may be there already is.
        let is_new = flags & flags::MAKE > 0 && flags & flags::NEW > 0;
        let path = &self.disk.without_links(path, !is_new && flags & flags::NO_LINK == 0)?;
        let place = match self.disk.itself(path) {
            Ok(_) if is_new => return Err("EEXIST"),
            Ok(Place::Node(n)) if self.disk.is_link(n) => return Err("ELOOP"),
            Err("ENOENT") if flags & flags::MAKE > 0 => {
                let name = self.in_directory(path)?;
                let new = self.disk.make(name, false, mode & !0o022, now);
                self.tells(name, happens::MADE, false);
                return Ok(Place::Node(new));
            }
            found => found?,
        };
        let is_directory = self.disk.bytes(&place).is_err();
        // Windows makes no file anew in place of one that is hidden.
        let anew = self.disk.system.is_windows() && flags & flags::MAKE > 0 && flags & flags::CUT > 0;
        if anew && matches!(place, Place::Node(n) if crate::os::windows::is_hidden(self.disk.nodes[&n].mode)) {
            return Err("EACCES");
        }
        if is_directory && writes {
            return Err("EISDIR");
        }
        if !is_directory && flags & flags::DIRECTORY > 0 {
            return Err("ENOTDIR");
        }
        self.may(&place, if flags & 3 != flags::WRITE { 4 } else { 0 } | if writes { 2 } else { 0 })?;
        match place {
            Place::Node(n) if self.disk.nodes[&n].mode & 0o170000 == 0o140000 => match self.system {
                System::Linux => Err("ENXIO"),
                System::Mac => Err("EOPNOTSUPP"),
                System::Windows => Ok(place),
            },
            _ => Ok(place),
        }
    }

    /// A name to be made. That it is taken comes before that the directory may not be written to.
    pub(crate) fn new_name<'a>(&self, path: &'a str) -> Result<(crate::disk::Node, &'a str), Error> {
        match self.disk.itself(path) {
            Ok(Place::Node(crate::disk::ROOT)) if self.system.is_mac() => return Err("EISDIR"),
            Ok(_) if !self.system.is_windows() => return Err("EEXIST"),
            _ => {}
        }
        let (d, name) = self.in_directory(path)?;
        if self.disk.has(d, name) {
            return Err("EEXIST");
        }
        Ok((d, name))
    }

    /// A name to be taken away. That there is none comes before that the directory may not be written to.
    fn old_name<'a>(&self, path: &'a str) -> Result<(crate::disk::Node, &'a str), Error> {
        self.disk.name(path)?;
        if !self.system.is_windows() {
            self.disk.itself(path)?;
        }
        self.in_directory(path)
    }

    /// A name to be made or taken away, in a directory that may be written to.
    pub(crate) fn in_directory<'a>(&self, path: &'a str) -> Result<(crate::disk::Node, &'a str), Error> {
        let (d, name) = self.disk.name(path)?;
        if self.disk.directory(d).is_none() {
            return Err("ENOTDIR");
        }
        self.may(&Place::Node(d), 2)?;
        Ok((d, name))
    }

    /// Simple: every process is of the user who owns all files, and whom modes bind.
    pub(crate) fn may(&self, p: &Place, what: u32) -> Result<(), Error> {
        let mode = match p {
            Place::Node(n) => self.disk.nodes[n].mode >> 6,
            Place::Jdk(_) | Place::Device(Device::Folder) => 5,
            Place::Device(_) => 6,
        };
        if mode & what == what {
            Ok(())
        } else {
            Err("EACCES")
        }
    }

    /// A file that has lost a name goes, if that was the last and nobody has it open.
    fn unless_used(&mut self, n: crate::disk::Node) {
        let mapped = self.processes.iter().any(|p| p.memory.space.file(n).is_some());
        if !mapped && !self.open.values().any(|o| o.place() == Some(&Place::Node(n))) {
            self.disk.let_go(n);
            if !self.sockets.changes.is_empty() && !self.disk.nodes.contains_key(&n) {
                self.tells_end(n);
            }
        }
    }

    // Files that processes have mapped into memory.

    /// Whether all is there that the thread would use of its memory.
    fn reaches(&self, p: u32, r: &Request) -> bool {
        let space = &self.processes[p as usize].memory.space;
        let bytes = |b: &Bytes| match b {
            Bytes::At { from, count } => space.is_there(*from, *count as u64),
            _ => true,
        };
        match r {
            Request::Load { at, size, .. } | Request::Store { at, size, .. } => space.is_there(*at, *size as u64),
            Request::Swap(s) => space.is_there(s.at, s.size as u64),
            Request::Fill { at, bytes } => space.is_there(*at, bytes.len() as u64),
            Request::Write { bytes: b, .. } => bytes(b),
            _ => true,
        }
    }

    fn is_mapped_by(&self, p: &Process, fd: u32) -> bool {
        let place = p.number(fd).and_then(|n| self.open[&n].place());
        matches!(place, Some(Place::Node(n)) if p.memory.space.file(*n).is_some())
    }

    /// What a step's stores changed of mapped files is in the files, and in the memory of who else has mapped them.
    #[inline]
    pub(crate) fn carries_over(&mut self) {
        for p in 0..self.processes.len() {
            if self.processes[p].memory.space.is_touched() {
                self.carries_over_from(p);
            }
        }
    }

    #[cold]
    fn carries_over_from(&mut self, p: usize) {
        let now = self.clocks.read(&self.counter, Clock::Real);
        for (n, from, mut bytes) in self.processes[p].memory.space.take_touched() {
            let end = self.disk.bytes(&Place::Node(n)).map_or(0, |b| b.len() as u64);
            // After the end of the file its last page is memory, and nothing of the file's.
            bytes.truncate(end.saturating_sub(from) as usize);
            self.disk.write(n, from as usize, &bytes, now);
            self.shows(n, from, &bytes, (p as u32, None));
        }
    }

    /// These bytes of the file have changed: all who mapped it have them. By a call of this thread, or, without one, by
    /// a store in this process, which has them already.
    fn shows(&mut self, n: crate::disk::Node, from: u64, bytes: &[u8], by: (u32, Option<u32>)) {
        for (p, process) in (0..).zip(&mut self.processes) {
            let thread = if p == by.0 { by.1 } else { None };
            if let (Some(at), false) = (process.memory.space.file(n), p == by.0 && by.1.is_none()) {
                process.memory.kernel_stores(thread, at + from, bytes);
            }
        }
    }

    fn resizes(&mut self, n: crate::disk::Node, size: usize, now: i64) {
        let was = self.disk.bytes(&Place::Node(n)).map_or(0, |b| b.len());
        self.disk.resize(n, size, now);
        self.grows(n, was);
    }

    /// The file had this size, and may have another now.
    fn grows(&mut self, n: crate::disk::Node, was: usize) {
        let size = self.disk.bytes(&Place::Node(n)).map_or(0, |b| b.len());
        if size == was {
            return;
        }
        for process in &mut self.processes {
            if let Some((from, to)) = process.memory.space.resize(n, was as u64, size as u64) {
                process.memory.kernel_stores(None, from, &vec![0; (to - from) as usize]);
            }
        }
    }
}

impl Process {
    /// POSIX: the lowest number that isn't open.
    pub(crate) fn free_number(&self) -> Result<usize, Error> {
        let fd = self.lowest_number();
        if fd < MOST_OPEN {
            Ok(fd)
        } else {
            Err("EMFILE")
        }
    }

    fn lowest_number(&self) -> usize {
        self.numbers.iter().position(Option::is_none).unwrap_or(self.numbers.len())
    }

    /// Whether so many more can be had.
    pub(crate) fn has_numbers(&self, count: usize) -> Result<(), Error> {
        let taken = self.numbers.iter().flatten().count();
        if taken + count <= MOST_OPEN {
            Ok(())
        } else {
            Err("EMFILE")
        }
    }

    pub(crate) fn put_number(&mut self, fd: usize, open: u32) {
        self.numbers.resize(self.numbers.len().max(fd + 1), None);
        self.numbers[fd] = Some(open);
    }

    /// As whom the thread takes mutexes.
    fn owner(&self, t: u32) -> Owner {
        let as_virtual = |t: &Thread| if let Body::Jvm(t) = &t.body { t.owns_as() } else { None };
        Owner(self.threads.get(t as usize).and_then(as_virtual).map_or(t as i64, |v| -v))
    }

    fn takes(&mut self, t: u32, a: u64, times: u32) {
        let who = self.owner(t);
        let l = self.locks.entry(a).or_insert((who, 0));
        l.1 += times;
        if l.1 == times {
            self.memory.enter(t, a);
        } else {
            self.memory.enters_again(t);
        }
        if let Some(q) = self.queues.get_mut(&a) {
            q.all.retain(|w| w.who != who);
            q.next = q.next.filter(|n| *n != who);
            if q.all.is_empty() {
                self.queues.remove(&a);
            }
        }
    }

    /// The mutex is free. Answers the virtual thread that is to be told so, or 0.
    fn lets_go(&mut self, t: u32, a: u64, way: usize) -> i64 {
        self.memory.leave(t, a, way);
        self.is_free(a)
    }

    fn is_free(&mut self, a: u64) -> i64 {
        self.locks.remove(&a);
        let Some(q) = self.queues.get_mut(&a).filter(|q| q.next.is_none()) else { return 0 };
        let first = &q.all[0];
        q.next = Some(first.who);
        if first.thread.is_none() {
            -first.who.0
        } else {
            0
        }
    }

    /// The threads that stand still until this mutex is free. Where the JVM keeps account of who is next, that one alone.
    fn wait_for(&self, a: u64) -> Vec<u32> {
        if let Some(q) = self.queues.get(&a) {
            let next = q.all.iter().find(|w| q.next.is_none_or(|n| n == w.who));
            return next.and_then(|w| w.thread).into_iter().collect();
        }
        let waits = |t: &Thread| matches!(self.next(t), Ok(Some(Request::Lock(b) | Request::Again(b))) if a == b);
        (0..).zip(&self.threads).filter(|(_, t)| waits(t)).map(|(n, _)| n).collect()
    }

    fn is_to_wake(&mut self, t: u32, all: Vec<u32>) {
        if !all.is_empty() {
            self.wakes.insert(t, all);
        }
    }

    /// Whom the thread can wake now, that has let a mutex go: HotSpot chooses one before it does, and wakes it after. By
    /// then that one may have had the mutex by itself, and wait to be notified on this or another: it wakes from that. Or
    /// nothing comes of it.
    fn can_wake(&self, t: u32) -> Vec<Option<u32>> {
        let all = self.wakes.get(&t).map_or(&[][..], |w| w);
        let waits = |t: &&u32| {
            let r = self.threads.get(**t as usize).map(|t| self.next(t));
            let told = self.woken.contains_key(&self.owner(**t));
            !told && matches!(r, Some(Ok(Some(Request::Woken { heeds: true, .. }))))
        };
        let wait: Vec<_> = all.iter().filter(waits).map(|t| Some(*t)).collect();
        let else_ = (wait.len() < all.len()).then_some(None);
        else_.into_iter().chain(wait).collect()
    }

    /// It has tried, and waits: at the end of the queue, or where it is already. If it was the next, it no longer is.
    fn lines_up(&mut self, a: u64, w: Waiter) {
        if !matches!(&self.program, Program::Jvm(j) if j.version.queues_for_monitors()) {
            return;
        }
        let q = self.queues.entry(a).or_default();
        q.next = q.next.filter(|n| *n != w.who);
        if !q.all.iter().any(|o| o.who == w.who) {
            q.all.push(w);
        }
    }

    /// Whether a thread that stands still for this mutex, now that it is free, is awake: if it was named, or looks by
    /// itself (simple: at any time). Where there is no account of who waits, anyone may be.
    fn turn(&self, a: u64, t: u32) -> bool {
        let who = self.owner(t);
        let is_stranded = self.has(Quirk::PlatformThreadStranded);
        // Without that fault a platform thread looks, too, if a virtual one waits.
        let some_virtual = |q: &Queue| q.all.iter().any(|w| w.who.0 < 0);
        let looks = |q: &Queue| {
            let waits = |w: &Waiter| w.who == who && (w.looks || (!is_stranded && who.0 >= 0 && some_virtual(q)));
            q.all.iter().any(waits)
        };
        self.queues.get(&a).is_none_or(|q| q.next.is_none_or(|n| n == who) || looks(q))
    }

    fn has(&self, q: Quirk) -> bool {
        matches!(&self.program, Program::Jvm(j) if j.quirks.contains(&q))
    }

    /// One that Java's process doesn't wait for.
    fn daemon(&self, t: usize) -> bool {
        matches!(&self.program, Program::Jvm(j) if j.is_daemon(t as u32))
    }

    /// Whether there can be a collection now. Each thread's stores are in memory before it stands still; and nobody is at
    /// the list of what was cleared.
    fn stands_still(&self) -> bool {
        self.all_stop() && !self.locks.contains_key(&LIST)
    }

    /// Whether each of a JVM's threads is where HotSpot can stop it, and its stores are in memory.
    fn all_stop(&self) -> bool {
        let stops = |t: &Thread| match (&self.program, &t.body) {
            (Program::Jvm(j), Body::Jvm(o)) if !t.gone => !o.frames.last().is_some_and(|f| j.is_in_own_code(f.method)),
            _ => true,
        };
        self.threads.iter().all(stops) && (0..self.threads.len() as u32).all(|t| self.memory.at_rest(t))
    }

    /// Of a JVM: how one of its intrinsics is done from the next call on; none: all of them.
    pub fn intrinsic(&mut self, which: Option<Intrinsic>, way: Way) -> bool {
        let Program::Jvm(j) = &mut self.program else { return false };
        let can = which.is_none_or(|i| i.has(way));
        if can {
            j.has_intrinsic(which, way);
        }
        can
    }

    /// A collection that whoever drives asks for, if the JVM is set to have such ones and there can be one now.
    pub fn collects(&mut self, soft: bool) -> bool {
        let may = matches!(&self.program, Program::Jvm(j) if j.collects == Collects::Always) && self.stands_still();
        if may {
            self.collect_as_wished(soft);
        }
        may
    }

    /// What the next collection would clear, in the order of its list.
    pub fn would_go(&self, soft: bool) -> Vec<Goes> {
        let mut p = self.clone();
        p.settle();
        match &p.program {
            Program::Jvm(j) => p.collection(j, soft, &j.wishes).goes,
            _ => vec![],
        }
    }

    /// The next collection leaves this object, and all that it leads to.
    pub fn keep(&mut self, object: u32) -> bool {
        match &mut self.program {
            Program::Jvm(j) => j.class_of_object(object).is_some() && j.wishes.kept.insert(object),
            _ => false,
        }
    }

    /// This reference is the next on the list that the next collection makes, after those that were named before.
    pub fn first(&mut self, reference: u32) -> bool {
        match &mut self.program {
            Program::Jvm(j) if j.class_of_object(reference).is_some() && !j.wishes.first.contains(&reference) => {
                j.wishes.first.push(reference);
                true
            }
            _ => false,
        }
    }

    /// The locals of a thread that hold an object and that nothing reads any more.
    pub fn idle(&self, t: u32) -> Vec<Idle> {
        match (&self.program, self.threads.get(t as usize)) {
            (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => t.idle(j),
            _ => vec![],
        }
    }

    /// The thread lets go of what such a local holds.
    pub fn forgets(&mut self, t: u32, frame: u32, local: u32) -> bool {
        match (&self.program, self.threads.get_mut(t as usize)) {
            (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => t.forgets(j, frame, local),
            _ => false,
        }
    }

    /// A method of the JVM's is compiled: see [`Jvm::compile`].
    pub fn compile(&mut self, method: u32, entry: u32, number: u64) -> Result<u32, Stop> {
        match &mut self.program {
            Program::Jvm(j) => j.compile(method, entry, number),
            _ => stop("a compile, and no JVM"),
        }
    }

    /// The same by C1.
    pub fn compile_quickly(&mut self, method: u32, entry: u32) -> Result<u32, Stop> {
        match &mut self.program {
            Program::Jvm(j) => j.compile_quickly(method, entry),
            _ => stop("a compile, and no JVM"),
        }
    }

    /// Its compiled code is thrown away: who is in it goes on in the interpreter when it comes to a poll.
    pub fn discard(&mut self, method: u32) -> bool {
        if let Program::Jvm(j) = &mut self.program {
            j.discard(method)
        } else {
            false
        }
    }

    /// Whether the thread stands at a loop that was compiled, and is in the interpreter.
    pub fn can_go_over(&self, t: u32) -> bool {
        match (&self.program, self.threads.get(t as usize)) {
            (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => t.can_go_over(j).is_some(),
            _ => false,
        }
    }

    pub fn goes_over(&mut self, t: u32) -> bool {
        let does = match (&self.program, self.threads.get_mut(t as usize)) {
            (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => t.goes_over(j),
            _ => false,
        };
        if does && self.memory.is_mixed() {
            self.memory.runs(t, crate::memory::hotspot::Runs::Compiled);
        }
        does
    }

    /// Looks for room for so many bytes in the heap, as HotSpot does: what nobody can reach goes first, and if that isn't
    /// enough, what only soft references lead to. With `gc:off` nothing is cleared, but what can't be reached is room too.
    fn looks_for(&mut self, size: u64) -> bool {
        [false, true].into_iter().any(|soft| {
            self.collect(soft, &Wishes::default());
            matches!(&self.program, Program::Jvm(j) if j.fits(size))
        })
    }

    /// What the thread stands before that can fail for want of something.
    pub fn fails(&self, t: u32) -> Option<Fails> {
        match (&self.program, self.threads.get(t as usize)) {
            (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => t.can_fail(j),
            _ => None,
        }
    }

    /// Lets that fail. False: there is nothing.
    pub fn fail(&mut self, t: u32) -> Result<bool, Stop> {
        if self.fails(t).is_none() {
            return Ok(false);
        }
        let (Program::Jvm(j), Body::Jvm(thread)) = (&mut self.program, &mut self.threads[t as usize].body) else {
            return Ok(false);
        };
        thread.fail(j, t)
    }

    fn collect_as_wished(&mut self, soft: bool) {
        let Program::Jvm(j) = &mut self.program else { return };
        let wishes = std::mem::take(&mut j.wishes);
        self.collect(soft, &wishes);
    }

    fn collection(&self, j: &Jvm, soft: bool, wishes: &Wishes) -> Collection {
        let there = self.threads.iter().filter(|t| !t.gone);
        let threads: Vec<_> = there.filter_map(|t| if let Body::Jvm(t) = &t.body { Some(t) } else { None }).collect();
        // Virtual threads that wait for a monitor or on one: the JVM holds them.
        let away = self.waiting.values().flatten().chain(self.queues.values().flat_map(|q| &q.all));
        let away: Vec<_> = away.map(|w| -w.who.0).collect();
        j.determine(&threads, &away, &self.memory, soft, wishes)
    }

    fn collect(&mut self, soft: bool, wishes: &Wishes) {
        // What was stored before the threads stood still, all of them see after it.
        self.settle();
        let Program::Jvm(j) = &self.program else { return };
        let Collection { stores, used, .. } = self.collection(j, soft, wishes);
        if let Program::Jvm(j) = &mut self.program {
            j.used = used;
        }
        for (at, value) in stores {
            self.memory.fill(at, &(value as u32).to_le_bytes());
        }
        if self.memory.at(LIST, 4) != 0 {
            self.woken.extend(self.waiting.remove(&LIST).into_iter().flatten().map(|w| (w.who, w.times)));
        }
    }

    /// See [`Memory::settle`].
    pub fn settle(&mut self) {
        // The first of each thread is before its others, and waits for none but maybe another thread's atomic instruction.
        let put_off = |p: &Process, t: u32| !p.memory.put_off(t).is_empty();
        while (0..self.threads.len() as u32).any(|t| put_off(self, t)) {
            let mut stands = true;
            self.memory.brings_all();
            for t in 0..self.threads.len() as u32 {
                while self.memory.late(t, 0) > 0 {
                    self.does_late(t, 0, 0);
                    stands = false;
                }
            }
            assert!(!stands, "what threads put off waits for each other");
        }
        self.memory.settle();
    }

    /// Does what the thread put off as number `n`, in one of the ways there are.
    pub fn does_late(&mut self, t: u32, n: usize, way: usize) {
        let done = self.memory.do_late(t, n, way);
        if let Some((number, value, known)) = done.loaded {
            let known = match &mut self.threads[t as usize].body {
                Body::Jvm(t) => t.comes(number, value, known),
                Body::Played(_) => unreachable!("it loads nothing"),
                Body::Toy(t) => {
                    t.loaded(number, value, known);
                    vec![(number, value, known)]
                }
            };
            known.into_iter().for_each(|(number, value, k)| self.memory.comes(t, number, value, k));
        }
        if let Some(lock) = done.lets_go {
            // Nobody waited when it was put off, and nobody could come to since.
            let told = self.is_free(lock);
            debug_assert!(told == 0);
        }
    }

    /// Who is woken by an interrupt has seen what the interrupting thread had: a mutex goes from one to the other.
    fn hear(&mut self, t: u32) {
        if self.interrupted.contains(&t) {
            self.memory.take(t, Key::Interrupt(t));
        }
    }

    /// What the thread gives to the kernel.
    pub fn bytes(&self, t: u32, b: &Bytes) -> Vec<u8> {
        match b {
            Bytes::At { from, count } => {
                (*from..from + *count as u64).map(|a| self.memory.seen(t, a, 1) as u8).collect()
            }
            Bytes::Text { from } => {
                (*from..).map(|a| self.memory.seen(t, a, 1) as u8).take_while(|b| *b != 0).collect()
            }
            Bytes::Wide { from } => {
                let units = (*from..).step_by(2).map(|a| self.memory.seen(t, a, 2) as u16).take_while(|u| *u != 0);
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
        let word = |n: u64| cut(self.memory.seen(t, from + long * n, long as u8));
        (0..count as u64).map(|n| (word(2 * n), word(2 * n + 1))).collect()
    }

    /// The same from a list as Windows has it, with the length first.
    pub(crate) fn buffers(&self, t: u32, from: u64, count: u32) -> Vec<(u64, u64)> {
        let each = (0..count as u64).map(|n| from + 16 * n);
        each.map(|at| (self.memory.seen(t, at + 8, 8) as u64, self.memory.seen(t, at, 4) as u32 as u64)).collect()
    }

    /// Which open file the number leads to.
    pub(crate) fn number(&self, fd: u32) -> Option<u32> {
        self.numbers.get(fd as usize).copied().flatten()
    }

    fn spawn(&mut self, argument: Option<i64>) -> u32 {
        let body = match &self.program {
            Program::Jvm(_) => Body::Jvm(jvm::Thread::new(argument)),
            Program::Toy(_) => Body::Toy(toy::Thread::new(argument)),
            Program::Played(_) => Body::Played(played::Thread::default()),
        };
        self.threads.push(Thread { gone: false, cycles: 0, made: 0, body });
        self.threads.len() as u32 - 1
    }

    fn next(&self, thread: &Thread) -> Result<Option<Request>, Stop> {
        if thread.gone {
            return Ok(None);
        }
        match (&self.program, &thread.body) {
            (Program::Jvm(j), Body::Jvm(t)) => t.next(j),
            (Program::Toy(y), Body::Toy(t)) => t.next(y),
            (Program::Played(_), Body::Played(t)) => return Ok(t.next()),
            _ => unreachable!("a thread is of its process's program"),
        }
        .map(Some)
    }

    /// The guest takes the answer, and stands before its next request.
    pub fn answered(&mut self, t: u32, answer: Answer) -> Result<(), Stop> {
        let thread_number = t;
        let thread = &mut self.threads[t as usize];
        if thread.gone {
            return Ok(());
        }
        match (&mut self.program, &mut thread.body) {
            (Program::Jvm(j), Body::Jvm(t)) => {
                let used = j.used;
                let done = t.done(j, thread_number, answer);
                thread.made += j.used.saturating_sub(used);
                if self.memory.is_mixed() {
                    self.memory.runs(thread_number, t.runs(j));
                }
                done
            }
            (Program::Toy(y), Body::Toy(t)) => t.done(y, answer),
            (Program::Played(_), Body::Played(t)) => {
                t.answer = Some(answer);
                Ok(())
            }
            _ => unreachable!("a thread is of its process's program"),
        }
    }

    /// Whether the thread stands before two halves of a long, and either may be the first.
    pub fn may_begin_high(&self, t: u32) -> bool {
        matches!(self.threads.get(t as usize), Some(Thread { body: Body::Jvm(t), .. }) if t.may_begin_high())
    }

    pub fn begins_high(&mut self, t: u32) -> bool {
        let may = self.may_begin_high(t);
        if let Some(Thread { body: Body::Jvm(t), .. }) = self.threads.get_mut(t as usize).filter(|_| may) {
            t.begins_high();
        }
        may
    }

    /// An address, by the name the program has for it.
    pub fn place(&self, a: u64) -> String {
        match &self.program {
            Program::Jvm(j) => j.place(a),
            Program::Toy(t) => t.place(a),
            Program::Played(_) => None,
        }
        .unwrap_or_else(|| format!("[{a}]"))
    }

    /// The value that this byte is in: its name, where it begins, how long it is, and itself.
    pub fn value(&self, a: u64) -> (String, u64, u8, i64) {
        let found = match &self.program {
            Program::Jvm(j) => j.value(a, &self.memory),
            Program::Toy(t) => t.place(a).map(|name| (name, a / 8 * 8, 8, self.memory.at(a / 8 * 8, 8))),
            Program::Played(_) => None,
        };
        found.unwrap_or_else(|| (format!("[{a}]"), a, 1, self.memory.at(a, 1)))
    }

    /// Where the thread is, in the program's own words.
    pub fn whereabouts(&self, t: u32) -> String {
        match (&self.program, &self.threads[t as usize].body) {
            (Program::Jvm(j), Body::Jvm(t)) => t.shown(j),
            (Program::Toy(y), Body::Toy(t)) => t.shown(y),
            (Program::Played(_), Body::Played(t)) => t.shown(),
            _ => unreachable!("a thread is of its process's program"),
        }
    }
}
