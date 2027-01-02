//! The operating system: processes with threads, mutexes and descriptors, and what a request does to them.
//! Simple: each request is one step.

pub use determino_base::clock;
pub mod completion_ports;
pub mod directory_changes;
pub(crate) mod fast_path;
pub mod faults;
mod files;
pub mod inotify;
pub(crate) mod jvm_process;
pub mod locks;
pub mod monitors;
pub mod native_memory;
pub(crate) mod net_calls;
mod open;
pub mod partial_io;
mod process;
pub mod reservations;
pub(crate) mod rules;
pub mod spawn;
pub use determino_disk::system;
mod screen;
pub mod terminal;
pub mod thread_info;
pub mod windows;

pub use crate::guest::calls::flags;
pub(crate) use crate::guest::calls::MOST_OPEN;

pub use open::{Call, Open, Thing};
pub use process::{Body, Process, Program, Thread};

use crate::disk::system::System;
use crate::disk::{Disk, Error, Owner, Place};
use crate::guest::calls::SignalAction;
use crate::guest::scripted::{self, Scripted};
use crate::guest::{stop, Answer, MonitorActor, Request, Stop};
use crate::jvm::collect::Collects;
use crate::jvm::flavour::Flavour;
use crate::jvm::layout::Width;
use crate::jvm::version::FIRST;
use crate::jvm::Jvm;
use crate::memory::hotspot::Stays;
use crate::memory::{Fences, Key, Memory, Swap};
use crate::net::sockets::happens;
use crate::net::sockets::Sockets;
use crate::os::locks::{FileLocks, Holder};
use crate::os::monitors::Monitors;
use crate::quirks::{Quirk, QUIRKS};
use determino_base::clock::{Clock, Clocks, Counter, Deadline};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Machine {
    pub name: String,
    /// Set by [`Machine::set_system`], here and in the parts that go by it.
    pub system: System,
    pub counter: Counter,
    pub clocks: Clocks,
    pub disk: Disk,
    /// The open files, by a number of the kernel's own: a process has numbers that lead to these.
    pub open: BTreeMap<u32, Open>,
    /// How many numbers each process may have open: POSIX's `RLIMIT_NOFILE`.
    pub most_open: usize,
    /// How long a call takes that waits for the drive, in nanoseconds of the monotonic clock.
    pub disk_latency: u64,
    /// How many bytes the drive writes in a second for those calls, one call after another. 0: it has no limit.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub disk_bandwidth: u64,
    /// By the monotonic clock, when it will have written all that it was given with such a limit.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub disk_busy_until: u64,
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
    /// The programs on its disk that whoever drives scripts, by their real names.
    pub programs: BTreeSet<String>,
    /// The faults of its system. Those of a JVM are in the JVM.
    pub quirks: BTreeSet<Quirk>,
    /// Nothing more will be typed.
    pub typed_ends: bool,
    /// If the console is a terminal: that.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub terminal: Option<Box<terminal::Terminal>>,
    /// Processes that the host knows, by the numbers that it has for them.
    pub pids: BTreeMap<u32, i64>,
    /// Threads, by process and number, that wait for an answer from there.
    pub awaits: BTreeSet<(u32, u32)>,
    /// Files on its disk that stand for real ones, and what was stored into them by way of memory: from where on, and what.
    pub goes_through: BTreeSet<crate::disk::Node>,
    pub stored: Vec<(crate::disk::Node, u64, Vec<u8>)>,
    /// Real files that nobody has open any more, by their numbers in [`crate::host`].
    pub let_go: Vec<u32>,
}

/// A JVM has the file with all of the JDK's classes open from its start: one that has no number left can load them still.
fn is_of_the_jvm(p: &Place) -> bool {
    matches!(p, Place::Jdk(name) if name.ends_with(".class"))
}

/// How many calls the kernel has done, for who wants to know whether anything of its could have changed. It is no part of
/// what the machine is: two machines that differ in nothing else are the same. And of which open thing the last one asked
/// that found nothing and didn't wait: [`crate::drive::Run`] takes that away.
#[derive(Clone, Copy, Debug, Default)]
pub struct Served(pub u64, pub Option<u32>);

impl PartialEq for Served {
    fn eq(&self, _: &Served) -> bool {
        true
    }
}
impl Eq for Served {}

fn is_zero(n: &u64) -> bool {
    *n == 0
}

impl Machine {
    /// The process of this number, if it hasn't ended.
    fn running(&self, n: i64) -> Option<&Process> {
        self.process_of(n).map(|n| &self.processes[n]).filter(|p| p.ended.is_none())
    }

    /// By the number that programs know it by.
    pub(crate) fn process_of(&self, n: i64) -> Option<usize> {
        match self.pids.is_empty() {
            true => usize::try_from(n - 1).ok().filter(|n| *n < self.processes.len()),
            false => self.pids.iter().find(|p| *p.1 == n).map(|p| *p.0 as usize),
        }
    }

    pub(crate) fn number_of(&self, p: u32) -> i64 {
        self.pids.get(&p).copied().unwrap_or(p as i64 + 1)
    }

    /// The same, or if it has ended and the one that started it hasn't waited for that yet.
    fn known(&self, n: i64) -> Option<&Process> {
        let process = self.process_of(n).map(|n| &self.processes[n]);
        process.filter(|p| p.ended.is_none() || p.parent.is_some() && self.rules().children_are_reaped)
    }

    /// The time of one step, which this thread took.
    pub(crate) fn count_step(&mut self, p: u32, t: u32) {
        let pace = self.counter.pace;
        self.counter.goes_by(pace);
        let thread = self.processes[p as usize].threads.living_mut(t);
        thread.cycles = thread.cycles.saturating_add(pace);
    }

    pub fn new(name: &str) -> Machine {
        let mut m = Machine {
            name: name.into(),
            system: System::Linux,
            counter: Counter::default(),
            clocks: Clocks::default(),
            disk: Disk::default(),
            open: BTreeMap::new(),
            most_open: MOST_OPEN,
            disk_latency: 0,
            disk_bandwidth: 0,
            disk_busy_until: 0,
            sockets: Sockets::default(),
            file_locks: FileLocks::default(),
            random: 1,
            served: Served::default(),
            console: Vec::new(),
            typed: VecDeque::new(),
            inbox: BTreeMap::new(),
            processes: Vec::new(),
            starts: Vec::new(),
            programs: BTreeSet::new(),
            quirks: [Quirk::LinuxListenerEnd].into(),
            typed_ends: false,
            terminal: None,
            pids: BTreeMap::new(),
            awaits: BTreeSet::new(),
            goes_through: BTreeSet::new(),
            stored: Vec::new(),
            let_go: Vec::new(),
        };
        m.is_for(Owner::first(m.system));
        m
    }

    /// Before it has a process: which system it has. What there is on its disk stays.
    pub fn set_system(&mut self, system: System) {
        (self.system, self.sockets.system, self.disk.system) = (system, system, system);
        if !Quirk::LinuxListenerEnd.is_in(&[], system) {
            self.quirks.remove(&Quirk::LinuxListenerEnd);
        }
        self.sockets.next_port = system.ports().0;
        (self.rules().begins)(self);
        self.is_for(Owner::first(system));
    }

    /// The faults that its system and this release of the JDK have, as [25, 0, 5, 1].
    pub fn set_quirks_of(&mut self, release: &[u16]) {
        for q in &QUIRKS {
            let has = q.quirk.is_in(release, self.system);
            // One that the release has and that can't be done here is among the limits.
            _ = self.set_quirk(q.name, has);
        }
    }

    /// Before the first step: whether it has this fault, whatever its JDK and system have.
    pub fn set_quirk(&mut self, name: &str, on: bool) -> Result<(), String> {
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
        // All of them can have it, or none gets it.
        let programs = self.processes.iter().map(|p| (&p.memory, &p.program));
        for (memory, program) in programs.chain(self.starts.iter().map(|s| (&s.0, &s.1))) {
            let Program::Jvm(j) = program else { continue };
            is_there(j.version.0)?;
            if on && !j.flavour.can_have(q) {
                return Err(format!("{} hasn't {name}", j.flavour.name()));
            }
            if on && q == Quirk::RiscvFullFence && !memory.is_riscv() {
                return Err(format!("{name} needs riscv memory"));
            }
        }
        let programs = self.processes.iter_mut().map(|p| (&mut p.memory, &mut p.program));
        for (memory, program) in programs.chain(self.starts.iter_mut().map(|s| (&mut s.0, &mut s.1))) {
            if let Program::Jvm(j) = program {
                set(&mut j.quirks);
                if q == Quirk::Arm32FinalFields {
                    memory.set_bare_final_fields(on);
                }
                if q == Quirk::RiscvFullFence {
                    memory.set_weak_fence(on);
                }
            }
        }
        Ok(())
    }

    /// Each that can be had with its system and its JVMs, by its name, and whether the machine has it.
    pub fn all_quirks(&self) -> Vec<(&'static str, bool)> {
        let programs = self.processes.iter().map(|p| &p.program).chain(self.starts.iter().map(|s| &s.1));
        let jvms = programs.filter_map(|p| match p {
            Program::Jvm(j) => Some((j.version.0, j.flavour, &j.quirks)),
            Program::Toy(_) | Program::Scripted(_) => None,
        });
        // The system's need no JVM.
        let all: Vec<_> = jvms.chain([(FIRST.0, Flavour::default(), &self.quirks)]).collect();
        let is_last = |i: usize| i + 1 == all.len();
        let can = |q: Quirk| {
            let mut those = all.iter().enumerate().filter(|(i, _)| q.is_the_systems() == is_last(*i));
            those.any(|(_, (v, flavour, _))| flavour.can_have(q) && q.can_be_had(*v, self.system))
        };
        let has = |q: Quirk| all.iter().any(|(.., those)| those.contains(&q));
        QUIRKS.iter().filter(|q| can(q.quirk)).map(|q| (q.name, has(q.quirk))).collect()
    }

    /// Before the first step: another choice of all that the programs' world leaves open, and the same for the same
    /// number: the kernel's random bytes, the order of names in a directory, and see [`crate::jvm::Jvm::salt`]. 0 is how a
    /// machine begins.
    pub fn set_seed(&mut self, n: u64) {
        self.random = if n == 0 { 1 } else { crate::random::mixed(n, 0) };
        self.disk.salt = n;
        self.jvms().for_each(|j| j.salt = n);
    }

    /// The machine has IPv6 too. Before the first step.
    pub fn set_ipv6(&mut self) {
        self.sockets.ipv6 = true;
        self.jvms().for_each(|j| j.ipv6 = true);
    }

    /// Its processes are of the user with this number. Before the first step.
    pub fn set_user(&mut self, number: u32) {
        self.is_for(Owner::numbered(self.system, number));
    }

    /// From where its programs mean relative paths: an absolute one, whose directory is made for their user if it isn't there.
    /// Before the first step.
    pub fn set_working_directory(&mut self, path: &str) -> Result<(), String> {
        let is_absolute = if self.system.is_windows() { path.get(1..3) == Some(":\\") } else { path.starts_with('/') };
        if !is_absolute {
            return Err(format!("the working directory {path} isn't an absolute path"));
        }
        let wrong = |e: &str| format!("the working directory {path}: {e}");
        let here = self.disk.here(path).map_err(wrong)?;
        if self.disk.find(&here).is_err() {
            let n = self.disk.folder(&here).map_err(wrong)?;
            self.disk.set_owner(n, self.disk.user);
            self.disk.settle();
        }
        if matches!(self.disk.find(&here), Ok(crate::disk::Place::Node(n)) if self.disk.directory(n).is_none()) {
            return Err(wrong("ENOTDIR"));
        }
        let told = self.disk.absolute(&here);
        self.jvms().for_each(|j| j.directory = told.clone());
        self.processes.iter_mut().for_each(|p| p.directory = told.clone());
        Ok(())
    }

    fn is_for(&mut self, user: Owner) {
        self.disk.is_for(user);
        let home = self.disk.home();
        self.jvms().for_each(|j| (j.user, j.home) = (user, home.into()));
    }

    /// When the machine's JVMs collect. Before the first step, too.
    pub fn set_collects(&mut self, when: Collects) {
        self.jvms().for_each(|j| j.collects = when);
    }

    /// An option of `java`: a system property, `-Dname=value`, or one for modules, such as
    /// `--add-opens=java.base/java.lang=ALL-UNNAMED`. For all JVMs that haven't started, as the next two.
    pub fn add_option(&mut self, text: &str) -> Result<(), String> {
        // Where an array of OpenJ9's has its elements hangs on the policy.
        let has_begun = |t: &Thread| matches!(&t.body, Body::Jvm(t) if t.has_begun());
        if text.starts_with("-Xgcpolicy:") && self.processes.iter().any(|p| p.threads.iter().any(has_begun)) {
            return Err(format!("the JVM has started, and its garbage collection policy can't change: {text}"));
        }
        self.jvms().try_for_each(|j| j.option(text))
    }

    /// What `main` is given.
    pub fn set_arguments(&mut self, all: &[String]) {
        self.jvms().for_each(|j| j.arguments = all.to_vec());
    }

    /// The environment variables of its programs, `NAME=value` each. Not told: none.
    pub fn set_environment(&mut self, all: &[String]) {
        self.jvms().for_each(|j| j.has_environment(all));
    }

    /// The words that a process was started with, the program first.
    pub fn command(&self, p: u32) -> Vec<String> {
        match self.processes.get(p as usize).map(|p| &p.program) {
            Some(Program::Jvm(j)) => j.command_line(),
            Some(Program::Scripted(p)) => [&p.name].into_iter().chain(&p.arguments).cloned().collect(),
            _ => vec![],
        }
    }

    /// The environment variables that a process was started with, `NAME=value` each.
    pub fn environment(&self, p: u32) -> Vec<String> {
        match self.processes.get(p as usize).map(|p| &p.program) {
            Some(Program::Jvm(j)) => j.environment.clone(),
            Some(Program::Scripted(p)) => p.environment.clone(),
            _ => vec![],
        }
    }

    /// Its JVMs are this one, `hotspot`, `openj9` or `art`, with the classes of the machine's JDK. First of all that is said of them.
    pub fn set_jvm(&mut self, name: &str) -> Result<(), String> {
        let flavour = Flavour::named(name)?;
        let system = self.system;
        let has_begun = |t: &Thread| matches!(&t.body, Body::Jvm(t) if t.has_begun());
        if self.processes.iter().any(|p| p.threads.iter().any(has_begun)) {
            return Err("a JVM that has begun stays what it is".into());
        }
        let is_not_openj9 = match flavour {
            Flavour::HotSpot | Flavour::Art => true,
            Flavour::OpenJ9 => false,
        };
        if is_not_openj9 && self.jvms().any(|j| j.has_semerus_library()) {
            return Err(format!("{name} can't run this JDK: its class library is OpenJ9's own"));
        }
        if flavour != Flavour::Art && self.jvms().any(|j| j.has_androids_library()) {
            return Err(format!("{name} can't run Android's class library: art does"));
        }
        if flavour == Flavour::Art && !self.jvms().all(|j| j.has_androids_library()) {
            return Err(format!("{name} can't run a JDK: it is for Android's own class library"));
        }
        // Whoever chooses a JVM gets that JVM's code for the processor, and never another's under its name.
        let memories = || self.processes.iter().map(|p| &p.memory).chain(self.starts.iter().map(|s| &s.0));
        let is_openj9 = match flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        if is_openj9 && memories().any(Memory::is_riscv) {
            return Err(format!(
                "{name} isn't modelled for RISC-V: its instructions there aren't here. riscv memory is for HotSpot"
            ));
        }
        let is_openj9 = match flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        if is_openj9 && !memories().all(|m| m.has_instructions_of(crate::memory::hotspot::Maker::OpenJ9)) {
            return Err(format!("{name} isn't modelled for a processor of 32 bits, as armv7 memory is: its instructions there aren't here"));
        }
        for j in self.jvms().filter(|j| j.flavour != flavour) {
            if system != System::Linux || j.width != Width::Bits64 {
                return Err(format!("{name} is here only for Linux on 64 bits"));
            }
            j.becomes(flavour);
            let has = |q: &Quirk| !q.is_the_systems() && flavour.can_have(*q) && q.is_from_the_start();
            j.quirks = QUIRKS.iter().map(|q| q.quirk).filter(has).collect();
        }
        // The first thread of each is there already.
        for p in &mut self.processes {
            let Program::Jvm(j) = &p.program else { continue };
            p.threads.iter_mut().for_each(|t| {
                if let Body::Jvm(t) = &mut t.body {
                    t.calculates_as(j);
                }
            });
        }
        let memories = self.processes.iter_mut().map(|p| &mut p.memory).chain(self.starts.iter_mut().map(|s| &mut s.0));
        memories.for_each(|m| m.set_maker(flavour.maker()));
        Ok(())
    }

    /// How many processors they tell their programs of. Not told: 4.
    pub fn set_processors(&mut self, n: u32) {
        self.jvms().for_each(|j| j.processors = n);
    }

    /// Its JVMs are those of a processor of 32 bits, whatever the JDK. Of one for 64 bits the classes are the same, but
    /// for few that say what it was built for. Before the first step.
    pub fn set_32_bits(&mut self) -> Result<(), String> {
        if self.jvms().any(|j| j.flavour != Flavour::default()) {
            return Err("only HotSpot is here for 32 bits".into());
        }
        if self.system != System::Linux {
            return Err("a machine of 32 bits needs a JDK for Linux; any computer can read one".into());
        }
        let programs = self.processes.iter_mut().map(|p| (&mut p.memory, &mut p.program));
        for (memory, program) in programs.chain(self.starts.iter_mut().map(|s| (&mut s.0, &mut s.1))) {
            if !memory.enable_32_bits() {
                return Err("there is no HotSpot for POWER processors of 32 bits".into());
            }
            if let Program::Jvm(j) = program {
                j.has_32_bits();
                j.architecture = memory.architecture(j.width).into();
                j.full_barriers = memory.full_barriers();
                j.returns_behind_stores = memory.interpreter_fences_returns();
                j.is_all_interpreted = memory.is_all_interpreted();
            }
        }
        Ok(())
    }

    fn jvms(&mut self) -> impl Iterator<Item = &mut crate::jvm::Jvm> {
        let programs = self.processes.iter_mut().map(|p| &mut p.program);
        programs.chain(self.starts.iter_mut().map(|s| &mut s.1)).filter_map(|p| match p {
            Program::Jvm(j) => Some(&mut **j),
            Program::Toy(_) | Program::Scripted(_) => None,
        })
    }

    /// How deep each thread of the machine's JVMs can call, and how many bytes their heaps have: see
    /// [`crate::jvm::Jvm::stack`] and [`crate::jvm::Jvm::heap`]. Before the first step, too.
    pub fn set_limits(&mut self, stack: u32, heap: u64) {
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
    pub(crate) fn with_process(&mut self, memory: Memory, mut program: Program) -> usize {
        if let Program::Jvm(j) = &mut program {
            j.user = self.disk.user;
            j.home = self.disk.home().into();
        }
        let directory = match &program {
            Program::Jvm(j) => j.directory.clone(),
            Program::Toy(_) | Program::Scripted(_) => "/".into(),
        };
        let console = self.opened(Machine::console_opened());
        let mut p = Process {
            memory,
            monitors: Monitors::default(),
            numbers: vec![Some(console); 3],
            calls: BTreeMap::new(),
            halves: BTreeMap::new(),
            delays: BTreeMap::new(),
            ended: None,
            parent: None,
            directory,
            umask: 0o022,
            heeds: BTreeMap::new(),
            output: Vec::new(),
            since: self.clocks.read(&self.counter, Clock::Real),
            program,
            threads: Default::default(),
            living: Vec::new(),
            spent: (0, 0),
        };
        p.spawn(None);
        self.processes.push(p);
        self.processes.len() - 1
    }

    pub(crate) fn console_opened() -> Open {
        let (thing, flags) = (Thing::Console, flags::READ_AND_WRITE);
        Open { thing, at: 0, flags, users: 3, told: 0, wrote: false, by: None }
    }

    /// The first time that one of its threads waits for: in how many cycles.
    pub(crate) fn next_timer(&self) -> Result<Option<u64>, Stop> {
        let mut first = None;
        for (p, process) in (0..).zip(&self.processes) {
            for &t in &process.living {
                let left = self.next_request(p, t)?.and_then(|r| self.timer(p, t, &r));
                first = first.into_iter().chain(left).min();
            }
        }
        Ok(first)
    }

    /// Whether a thread waits for what is typed.
    pub(crate) fn reads_console(&self) -> Result<bool, Stop> {
        for (p, process) in (0..).zip(&self.processes) {
            for &t in &process.living {
                match self.next_request(p, t)? {
                    Some(Request::Read { fd, .. }) if self.is_console(p, fd) => return Ok(true),
                    _ => {}
                }
            }
        }
        Ok(false)
    }

    /// The fewest cycles until the time that a thread waits for, if it does and that isn't over.
    pub fn timer(&self, p: u32, t: u32, r: &Request) -> Option<u64> {
        let left = |d| self.clocks.left(&self.counter, d).filter(|n| *n > 0);
        self.processes[p as usize].delays.get(&t).and_then(|d| left(*d)).or_else(|| {
            let until = self.processes[p as usize].calls.get(&t).and_then(|c| c.until);
            left(r.deadline().or(until)?)
        })
    }

    /// The power fails and comes back. Of the machine nothing is left but what was safe on its disk, the wall clock,
    /// which has a battery, and what stands on the console; and it starts its programs again. Simple: no time goes by.
    pub fn power_fail(&mut self) {
        let wall = self.clocks.read(&self.counter, Clock::Real);
        self.counter = Counter { cycles: self.counter.hertz, ..self.counter };
        self.clocks.restart(&self.counter, wall);
        self.disk_busy_until = 0;
        self.disk.power_fail();
        self.processes.clear();
        self.pids.clear();
        self.awaits.clear();
        self.stored.clear();
        self.open.clear();
        self.file_locks = Default::default();
        self.sockets = self.sockets.restart();
        self.typed.clear();
        // It is another machine's, and keeps its size; its modes are the first ones.
        if let Some(t) = &self.terminal {
            self.terminal = Some(Box::new(terminal::Terminal::new(t.columns, t.rows)));
        }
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

    /// Whether the process may have so many more open, and the lowest number that is free. As on Linux, one with a number
    /// at the limit or above it, from before the limit was lowered, keeps that and gets no other there.
    pub(crate) fn may_open(&self, p: u32, count: usize) -> Result<usize, Error> {
        let process = &self.processes[p as usize];
        if process.free_below(self.most_open) >= count {
            Ok(process.lowest_number())
        } else {
            Err("EMFILE")
        }
    }

    /// A new number of the process's, to this.
    pub(crate) fn leads_to(&mut self, p: u32, thing: Thing, flags: u32) -> Result<u32, Error> {
        let is_free = matches!(&thing, Thing::File(place) if is_of_the_jvm(place));
        let fd = if is_free { self.processes[p as usize].lowest_number() } else { self.may_open(p, 1)? };
        let told = if let Thing::File(place) = &thing { self.disk.reported_error_epoch(place) } else { 0 };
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
            Thing::Socket(s) => self.sends_by(s, |sockets| sockets.close(s, now, false)),
            Thing::Pipe { of, writes } => self.sockets.pipe_closes(of, writes),
            Thing::Watch(w) => _ = self.sockets.watches.remove(&w),
            Thing::Queue(q) => _ = self.sockets.queues.remove(&q),
            Thing::Counter(c) => _ = self.sockets.counters.remove(&c),
            Thing::Port(p) => _ = self.sockets.ports.remove(&p),
            Thing::Changes(c) => _ = self.sockets.changes.remove(&c),
            Thing::Console => {}
            Thing::HostFile(n) => self.let_go.push(n),
            Thing::File(ref place) => self.loses_locks(Holder::Open(n), place),
        }
        if let (Some(Place::Node(f)), true) = (o.place().cloned(), o.flags & flags::GOES != 0) {
            // The name that it was opened by goes too; if it has been renamed since, one that it has.
            let is_still = |(d, name): &(_, String)| self.disk.directory(*d).and_then(|all| all.get(name)) == Some(&f);
            let now_named = || {
                let path = self.disk.path_of(f)?;
                self.disk.name(&path).ok().map(|(d, name)| (d, name.to_string()))
            };
            if let Some((d, name)) = o.by.clone().filter(is_still).or_else(now_named) {
                if self.disk.unlink((d, &name), false, self.clocks.read(&self.counter, Clock::Real)).is_ok() {
                    self.reports_end((d, &name), f);
                    self.tells((d, &name), happens::REMOVED, false);
                }
            }
        }
        if let Some(Place::Node(f)) = o.place().cloned() {
            if o.wrote {
                self.tells_change(f, o.by.clone(), happens::WRITTEN);
            }
            self.disk.sends_if_cut(f);
            self.unless_used(f);
        }
    }

    /// The process closes this number, or has it lead to something else. What its kqueues had for the number is gone.
    pub(crate) fn gives_up(&mut self, p: u32, number: u32, n: u32) {
        for of in self.processes[p as usize].numbers.iter().flatten() {
            if let Some(Thing::Queue(q)) = self.open.get(of).map(|o| &o.thing) {
                self.sockets.queues.get_mut(q).expect("open").closes(number);
            }
        }
        self.has_closed(p, n);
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

    /// The threads that sleep in a call about the closed socket are told, and what they hold on to is a dead one.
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

    /// A process that whoever drives the world scripts: its number.
    pub fn add_scripted(&mut self, name: &str, arguments: Vec<String>) -> u32 {
        self.with_process(
            Memory::plain(),
            Program::Scripted(Scripted { name: name.into(), arguments, environment: vec![] }),
        ) as u32
    }

    /// The thread of a scripted process.
    pub fn scripted(&self, p: u32) -> Option<&scripted::Thread> {
        match &self.processes.get(p as usize)?.threads.get(0)?.body {
            Body::Scripted(t) => Some(t),
            Body::Jvm(_) | Body::Toy(_) => None,
        }
    }

    pub fn scripted_mut(&mut self, p: u32) -> Option<&mut scripted::Thread> {
        match &mut self.processes.get_mut(p as usize)?.threads.get_mut(0)?.body {
            Body::Scripted(t) => Some(t),
            Body::Jvm(_) | Body::Toy(_) => None,
        }
    }

    /// A scripted process that sleeps in its wait between two calls sleeps there no more, as if it had not come to it
    /// yet: it is told to do something else first, or to wait for another.
    pub fn leaves_wait(&mut self, p: u32) {
        if self.scripted(p).is_none_or(|t| t.is_in_call()) {
            return;
        }
        if let Some(c) = self.processes[p as usize].calls.remove(&0) {
            self.closed(c.open);
            self.notice();
        }
    }

    /// It stands before this call now, and what came of the last is forgotten.
    pub fn set_scripted_call(&mut self, p: u32, call: scripted::Call) -> Result<(), String> {
        let call = match call {
            scripted::Call::Rename { path, to } if self.rules().renames_by_moving => scripted::Call::Move { path, to },
            call => call,
        };
        self.leaves_wait(p);
        let process =
            self.processes.get_mut(p as usize).filter(|p| p.ended.is_none()).ok_or("the process has ended")?;
        match &mut process.threads.living_mut(0).body {
            Body::Scripted(t) if t.is_in_call() => Err(format!("it is still in the last call:\n{}", t.format_state())),
            Body::Scripted(t) => {
                (t.call, t.answer) = (Some(call), None);
                Ok(())
            }
            Body::Jvm(_) | Body::Toy(_) => Err("it has a program of its own".into()),
        }
    }

    /// The memory and the program of the first JVM that it is switched on with.
    pub(crate) fn first_jvm(&self) -> Option<(&Memory, &Jvm)> {
        self.starts.iter().find_map(|s| match &s.1 {
            Program::Jvm(j) => Some((&s.0, &**j)),
            Program::Toy(_) | Program::Scripted(_) => None,
        })
    }

    /// It is made to end, without a word to its program: `SIGKILL`, or Windows's `TerminateProcess`. False: it has ended.
    pub(crate) fn kill(&mut self, p: u32) -> bool {
        let runs = self.processes.get(p as usize).is_some_and(|p| p.ended.is_none());
        if runs {
            self.ends(p, self.rules().killed);
        }
        runs
    }

    /// The process's threads are gone, and what it had open is closed. Stores that its threads had done reach memory yet,
    /// where a file can be that others have mapped too.
    pub(crate) fn ends(&mut self, p: u32, status: i32) {
        self.processes[p as usize].settle();
        self.write_mapped_stores();
        // Its children have nobody who could wait for them.
        self.processes.iter_mut().filter(|c| c.parent == Some(p)).for_each(|c| c.parent = None);
        let process = &mut self.processes[p as usize];
        process.ended = Some(status);
        process.threads.iter_mut().for_each(|t| t.gone = true);
        process.living.clear();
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
    pub fn next_request(&self, p: u32, t: u32) -> Result<Option<Request>, Stop> {
        let Some(process) = self.processes.get(p as usize) else {
            return Ok(None);
        };
        if process.monitors.wakes.contains_key(&t) {
            return Ok(Some(Request::Wakes));
        }
        process.threads.get(t).map_or(Ok(None), |thread| process.next(thread))
    }

    /// Whether what a thread stands before is surely [`Request::Own`], and nothing holds it up.
    #[inline]
    pub(crate) fn is_at_a_plain_one(&self, p: u32, t: u32) -> bool {
        let Some(process) = self.processes.get(p as usize) else { return false };
        let Some((jvm, thread)) = process.jvm_thread(t) else { return false };
        thread.is_at_a_plain_one(jvm)
            && !process.monitors.wakes.contains_key(&t)
            && !self.is_held_up(p, t, &Request::Own)
    }

    /// Can the request be done now, or does the thread wait?
    pub fn ready(&self, p: u32, t: u32, r: &Request) -> bool {
        let p_number = p;
        let p = &self.processes[p as usize];
        let over = |d: &Option<Deadline>| d.is_some_and(|d| self.clocks.reached(&self.counter, d));
        if p.keeps_still(t, r) || self.is_held_up(p_number, t, r) || self.awaits.contains(&(p_number, t)) {
            return false;
        }
        if p.delays.get(&t).is_some_and(|d| !over(&Some(*d))) && !self.is_typed_for(p_number, r) {
            return false;
        }
        match r {
            Request::Own
            | Request::BadFree(_)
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
            Request::Loaded(_) | Request::Native => false,
            Request::Fence | Request::AfterVolatile if !p.memory.fences_wait() => true,
            r if r.is_of_a_monitor() => p.monitor_is_ready(t, r, over),
            // The rest waits until the thread's stores are in memory. For a fence and a locked instruction that is
            // the manual's rule; for a system call it is stricter than the manual, and simple.
            _ if !p.memory.at_rest(t) => false,
            // The kernel tells every processor that runs the process, which interrupts it: nothing is on its way then.
            Request::Unmap { .. } => p.threads.numbers().all(|t| p.memory.at_rest(t)),
            // Another process's store can't come between the two halves of an atomic instruction.
            Request::Map { private: false, .. } => {
                !self.processes.iter().any(|p| p.memory.is_within_a_swap_of_a_file())
            }
            Request::Resize { fd, .. } if self.is_mapped_by(p, *fd) => p.threads.numbers().all(|t| p.memory.at_rest(t)),
            // The same where all threads stand still.
            Request::Report(r) if r.stops_all() => p.all_stop(),
            // It has to come to where it can stand still, and what it stored before is in memory then.
            Request::LookInside { thread, session, .. } => match p.jvm_thread(*thread) {
                Some((j, o)) => {
                    let stands = p.memory.at_rest(*thread) && o.can_be_looked_at(j);
                    stands && (o.can_be_thrown_out() || !o.is_inside(j, *session))
                }
                _ => true,
            },
            // These too; but what waits in a store buffer goes to memory as the other is halted.
            Request::Look { thread, .. }
            | Request::ThrowInto { thread, .. }
            | Request::Suspend { thread, on: true }
                if *thread != t && !p.memory.has_store_buffers() =>
            {
                p.jvm_thread(*thread).is_none() || p.memory.at_rest(*thread)
            }
            Request::Collect | Request::Room(_) => p.stands_still(),
            Request::NewVersions => p.all_stop(),
            Request::TakeList(at) => p.memory.at(*at, 4) != 0,
            Request::Sleep(until) => p.hears(t) || over(&Some(*until)),
            Request::Lingers { socket, until } => {
                let has_arrived =
                    !self.sockets.sockets.get(&(*socket as u32).wrapping_sub(1)).is_some_and(|s| s.orphan);
                has_arrived || over(&Some(*until))
            }
            Request::Join(o) => p.threads.get(*o).is_none_or(|o| o.gone),
            Request::Last => {
                let mut others = p.living.iter().filter(|o| **o != t);
                others.all(|o| p.daemon(*o as usize))
            }
            Request::Receive { port } => self.inbox.contains_key(port),
            Request::Attached { process, agent } => self.has_started(*process, *agent).is_some(),
            Request::WaitFor { process, .. } => self.has_waited(p_number, *process),
            Request::Awaits { process, until } => p.hears(t) || self.has_waited(p_number, *process) || over(until),
            Request::Read { fd, max, .. } if !p.calls.contains_key(&t) && self.is_console(p_number, *fd) => {
                let is_there = match &self.terminal {
                    Some(t) => t.is_readable(self.typed.len(), *max as usize) || t.patience().is_some(),
                    None => !self.typed.is_empty(),
                };
                is_there || self.typed_ends
            }
            // Who sleeps in a call is woken; who comes to one falls asleep there, if there is nothing for it.
            Request::LockPart { .. } if p.calls.contains_key(&t) => {
                p.calls[&t].signalled || self.file_locks.can_have((p_number, t))
            }
            r => p.calls.get(&t).is_none_or(|c| c.signalled || self.goes(c.open, r) || over(&r.deadline().or(c.until))),
        }
    }

    /// How many ways there are to do the request now, the plainest first.
    pub fn ways(&self, p: u32, t: u32, r: &Request) -> usize {
        let memory = &self.processes[p as usize].memory;
        if self.processes[p as usize].keeps_still(t, r) {
            return 0;
        }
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
            Request::Unlock(a, MonitorActor::Code) if memory.ways_to_leave(t).is_some() => {
                self.processes[p as usize].ways_to_let_go(t, *a)
            }
            Request::Wakes => self.processes[p as usize].can_wake(t).len(),
            r => self.ready(p, t, r) as usize,
        }
    }

    /// Whether the thread can go on without this and do it later.
    pub fn can_put_off(&self, p: u32, t: u32, r: &Request) -> bool {
        let process = &self.processes[p as usize];
        let memory = &process.memory;
        if !self.reaches(p, r) || process.keeps_still(t, r) {
            return false;
        }
        match r {
            Request::Swap(s) => memory.can_put_off_swap(t, s),
            Request::Unlock(a, MonitorActor::Code) => process.can_let_go_later(t, *a),
            Request::Load { order, .. } => memory.can_put_off(*order, t, true),
            Request::Store { order, .. } => memory.can_put_off(*order, t, false),
            _ => false,
        }
    }

    /// Puts it off, and gives what the thread goes on with.
    pub fn defer(&mut self, p: u32, t: u32, r: Request) -> Answer {
        let process = &mut self.processes[p as usize];
        let by_store = matches!(r, Request::Unlock(a, _) if process.may_leave_by_a_store(t, a));
        let memory = &mut process.memory;
        match r {
            Request::Swap(s) => {
                let (result, known) = memory.put_off_swap(t, &s);
                Answer::Read(result, known)
            }
            // Nobody waits for it.
            Request::Unlock(a, _) => {
                memory.put_off_leaving(t, a, by_store);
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

    /// [`Process::collect_garbage`], now.
    pub(crate) fn collect_garbage(&mut self, p: u32, soft: bool) -> bool {
        let now = self.clocks.read(&self.counter, Clock::Real);
        self.processes.get_mut(p as usize).is_some_and(|p| p.collect_garbage(soft, now))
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
            return Err(self.processes[p as usize].uses_no_mapping(t, &r));
        }
        self.processes[p as usize].looks_at_native(t, &r)?;
        let process = &mut self.processes[p as usize];
        // The thread stays where it is.
        let instruction = if process.memory.sends_barriers() { r.instruction() } else { None };
        if let Some(i) = instruction.filter(|i| process.memory.is_only_a_barrier(t, i, way)) {
            process.memory.sends_barrier(t, &i, way);
            return Ok(Answer::Asleep);
        }
        if r.is_of_the_system() && !matches!(r, Request::Clock(_)) {
            process.memory.calls_kernel(t);
        }
        match r {
            Request::Own => Ok(Answer::Own),
            Request::BadFree(_) => Ok(Answer::Done),
            Request::Native => Err(Stop("a native method that the script plays".into())),
            r if r.is_of_a_monitor() => process.asks_a_monitor(t, r, way, |d| self.clocks.reached(&self.counter, d)),
            Request::Load { at, size, order, base, leads, address } => {
                let (value, known) = process.memory.read(t, at, size, order, base, leads, address, way);
                Ok(Answer::Read(value, known))
            }
            Request::Loaded(_) => unreachable!("it isn't ready"),
            Request::Store { at, size, value, order, address, known } => {
                process.memory.write(t, at, size, value, order, address, known, way);
                Ok(Answer::Done)
            }
            Request::Swap(s) => Ok(Answer::Swapped(process.memory.swap_so(t, &s, way))),
            Request::Fence => {
                process.memory.fence_of(t, Fences::Full, way);
                Ok(Answer::Done)
            }
            // The rule for being ready did it: the thread's stores are in memory. The views order volatile accesses.
            Request::AfterVolatile => Ok(Answer::Done),
            Request::Remember => {
                process.memory.remember(t);
                Ok(Answer::Done)
            }
            Request::Publish => {
                process.memory.publish(t);
                Ok(Answer::Done)
            }
            Request::StoreFence(Stays::Final) if process.memory.freezes_fields() && process.freezes(t).is_some() => {
                let (object, fields) = process.freezes(t).expect("just seen");
                process.memory.freeze(t, object, fields);
                Ok(Answer::Done)
            }
            Request::StoreFence(stays) => {
                process.memory.fence_of(t, Fences::Stores(stays), way);
                Ok(Answer::Done)
            }
            Request::Fill { at, bytes } => {
                process.memory.fill(at, &bytes);
                Ok(Answer::Done)
            }
            Request::Put { at, bytes } => {
                process.memory.thread_stores(t, at, &bytes);
                Ok(Answer::Done)
            }
            Request::Room(size) => {
                let (room, ring) = process.looks_for(size, self.clocks.read(&self.counter, Clock::Real))?;
                Ok(Answer::Word(if process.is_android() { ring << 1 | room as i64 } else { room as i64 }))
            }
            Request::NewVersions => {
                process.changes(t);
                Ok(Answer::Done)
            }
            Request::Collect => {
                let ring = process.collect_as_wished(false, self.clocks.read(&self.counter, Clock::Real));
                Ok(if process.is_android() { Answer::Word(ring) } else { Answer::Done })
            }
            Request::TakeList(at) => {
                let first = process.memory.at(at, 4);
                Ok(Answer::Word(process.memory.swap_so(t, &Swap::whole(at, 4, first, 0), 0).result))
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
            Request::LookInside { thread, session, error } => {
                let found = match process.runs_mut(thread) {
                    Some((j, o)) => {
                        let is_inside = o.is_inside(j, session);
                        if is_inside && error != 0 {
                            o.is_thrown_out(error);
                        }
                        o.is_looked_at(j);
                        is_inside
                    }
                    _ => false,
                };
                process.halts(t, thread);
                Ok(Answer::Word(found as i64))
            }
            Request::ThrowInto { thread, error } => {
                let Some((_, o)) = process.runs_mut(thread) else { return Ok(Answer::Word(0)) };
                o.throws_soon(error);
                if process.rules().stops_interrupt {
                    process.is_interrupted_by(t, thread);
                }
                process.halts(t, thread);
                Ok(Answer::Word(1))
            }
            Request::Suspend { thread, on } => {
                let changes = process.runs_mut(thread).is_some();
                if changes && on {
                    process.monitors.suspended.insert(thread);
                } else {
                    process.monitors.suspended.remove(&thread);
                }
                if changes && thread != t {
                    process.halts(t, thread);
                }
                Ok(Answer::Done)
            }
            Request::Look { thread, about } => {
                let Some((j, o)) = process.jvm_thread(thread) else { return Ok(Answer::Words(vec![])) };
                let told = o.looked_at(j, about);
                process.halts(t, thread);
                Ok(Answer::Words(told))
            }
            Request::Report(about) => {
                let told = process.reports(self.clocks.read(&self.counter, Clock::Monotonic), about);
                if about.stops_all() {
                    process.stops_all(t);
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
            Request::Umask(to) => {
                let was = std::mem::replace(&mut self.processes[p as usize].umask, to & 0o777);
                Ok(Answer::Word(was as i64))
            }
            Request::MostOpen => Ok(Answer::Word(self.most_open as i64)),
            Request::OpenNumbers => Ok(Answer::Word(process.numbers.iter().flatten().count() as i64)),
            Request::Peek(b) => Ok(Answer::Bytes(process.bytes(t, &b))),
            Request::LoadFence => {
                process.memory.fence_of(t, Fences::Loads, way);
                Ok(Answer::Done)
            }
            Request::Join(o) => {
                process.memory.take(t, Key::End(o));
                Ok(Answer::Done)
            }
            Request::Last => {
                process.comes_after_the_ended(t);
                Ok(Answer::Done)
            }
            Request::Spawn(argument) => {
                let new = process.spawn(Some(argument));
                process.memory.begin(t, new);
                let live = process.living.len() as u32;
                if let Program::Jvm(j) = &mut process.program {
                    j.peak = j.peak.max(live);
                }
                Ok(Answer::Word(new as i64))
            }
            Request::Exit => {
                process.leaves(t);
                process.memory.release_key(t, Key::End(t));
                process.memory.forget_thread(t);
                if process.living.is_empty() {
                    self.served.0 += 1;
                    self.ends(p, 0);
                }
                Ok(Answer::Done)
            }
            // Simple: the first is 1, as in a container, and nothing else runs on the machine.
            Request::Me => Ok(Answer::Word(self.number_of(p))),
            Request::Since(n) => Ok(Answer::Word(self.known(n).map_or(-1, |p| p.since.div_euclid(1_000_000)))),
            Request::Ran(n) => {
                let grain = self.rules().grain_of_processor_time;
                let time =
                    |p: &Process| (p.spent_by_all().0 as u128 * 1_000_000_000 / self.counter.hertz as u128) as i64;
                Ok(Answer::Word(self.known(n).map_or(-1, |p| time(p) / grain * grain)))
            }
            Request::CommandLine(n) => {
                let line =
                    self.running(n).map_or(vec![], |_| self.command(self.process_of(n).expect("it runs") as u32));
                Ok(Answer::Bytes(line.iter().flat_map(|w| w.bytes().chain([0])).collect()))
            }
            Request::Launch(l) => {
                self.served.0 += 1;
                self.launches(p, t, &l)
            }
            Request::Attach { process, agent } => {
                self.served.0 += 1;
                Ok(self.attach(process, &agent).map_or(Answer::Error("ESRCH".into()), |n| Answer::Word(n as i64)))
            }
            Request::HasAgent(agent) => Ok(Answer::Word(self.has_agent(p, &agent) as i64)),
            Request::IsJvm(n) => Ok(Answer::Word(self.is_jvm(&n) as i64)),
            Request::CallsBack(whom) => {
                self.served.0 += 1;
                Ok(Answer::Word(self.calls_back(&whom).is_some() as i64))
            }
            Request::Jvms => Ok(Answer::Bytes(self.jvms_told().into_bytes())),
            Request::Attached { process, agent } => {
                Ok(Answer::Word(self.has_started(process, agent).expect("it is ready")))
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
                // Linux has 64 of them, macOS 31.
                if !(0..=if self.system == System::Mac { 31 } else { 64 }).contains(&signal) {
                    return Ok(Answer::Error("EINVAL".into()));
                }
                let there = match self.process_of(process) {
                    Some(n) => self.send_signal(n as u32, signal)?,
                    None => false,
                };
                Ok(if there { Answer::Word(0) } else { Answer::Error("ESRCH".into()) })
            }
            Request::Heeds { signal, how } => {
                let was = match how {
                    None => process.heeds.remove(&signal),
                    Some(how) => process.heeds.insert(signal, how),
                };
                Ok(Answer::Word(was.map_or(0, |h| 1 + (h == SignalAction::Tells) as i64)))
            }
            // Nobody, if it is one that no process started.
            Request::Parent(n) => {
                Ok(Answer::Word(self.known(n).map_or(-1, |c| c.parent.map_or(0, |p| self.number_of(p)))))
            }
            // Simple: none, where the host has them.
            Request::Processes => Ok(Answer::Word(if self.pids.is_empty() { self.processes.len() as i64 } else { 0 })),
            Request::Appends(fd) => Ok(match self.appends(p, fd) {
                Ok(is) => Answer::Word(is as i64),
                Err(e) => Answer::Error(e.into()),
            }),
            Request::IsTerminal(fd) => Ok(Answer::Word(self.leads_to_terminal(p, fd) as i64)),
            Request::TerminalMode { fd, at, to } => Ok(Answer::Word(if !self.leads_to_terminal(p, fd) {
                -1
            } else if let Some(to) = to {
                self.sets_terminal_mode(at, to);
                0
            } else {
                self.terminal_mode(at) as i64
            })),
            Request::Echo(on) => {
                Ok(self.echoes(on).map_or_else(|e| Answer::Error(e.into()), |was| Answer::Word(was as i64)))
            }
            Request::Host => Ok(Answer::Bytes(self.name.clone().into_bytes())),
            Request::Random(count) => Ok(Answer::Bytes((0..count).map(|_| self.random_byte()).collect())),
            Request::End(status) => {
                self.served.0 += 1;
                self.ends(p, status);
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
}
