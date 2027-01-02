//! Helpers for whoever drives a world by hand, a step at a time: a test, or a person at the command line. Nothing
//! here is part of a world. What proves useful in tests is what a debugger's commands could be.

mod access_log;
pub mod change;
mod chaos;
mod diagnostics;
mod differs;
mod exclusive;
pub mod expressions;
mod faults;
mod file_calls;
mod files;
pub mod history;
mod inspect;
mod interleaving;
mod invoke;
mod leaked_files;
mod ledgers;
mod lock_order;
mod lost_updates;
mod missed;
mod native_calls;
mod network_summary;
mod notes;
mod order;
mod pending;
mod point;
pub mod policy;
pub mod profile;
mod quick_map;
mod races;
mod recorders;
pub mod reports;
mod rests;
mod run;
mod setup;
mod shards;
mod show;
mod sockets;
mod spins;
mod stale_loads;
pub mod state;
mod system_calls;
pub mod timeline;
mod touches;
mod turns;
mod unpaired;
mod unsynced;
mod usage;
pub mod views;
mod virtual_threads;
pub mod world_file;

pub use access_log::{AccessLog, LoggedAccess};
pub use differs::*;
pub use faults::Part;
pub use file_calls::{FileSyscall, SyscallFault};
pub use files::FileState;
pub use history::{Analysis, Wanted};
pub(crate) use inspect::Inspects;
pub use inspect::*;
pub use interleaving::Interleaving;
pub(crate) use invoke::*;
pub use leaked_files::{LeakedFile, OpenFiles};
pub(crate) use ledgers::ByHand;
pub use ledgers::{By, Ledgers, Origin, Traffic};
pub use lock_order::{LockInversion, Nested, Taken};
pub use lost_updates::LostUpdate;
pub use missed::{MissedNotification, Notices};
pub use native_calls::{Argument, Asked, Back, NativeCall};
pub use network_summary::{Datagram, Flow, NetworkSummary};
pub use order::Link;
pub use pending::{Due, Pending};
pub use point::*;
pub use policy::Policy;
pub use races::{Access, Race, Races};
pub use recorders::Recorders;
pub use rests::*;
pub use run::*;
pub use setup::*;
pub use show::COMPONENTS;
pub use sockets::{InFlight, SocketState, Undelivered};
pub use stale_loads::{StaleLoad, StaleLoads};
pub use system_calls::FileChange;
pub use touches::Touch;
pub(crate) use turns::*;
pub use unpaired::{PairedCall, UnpairedCall};
pub use unsynced::{Unsynced, UnsyncedOutput};
pub use usage::{ClockState, HeapUsage, MonitorState};
pub use virtual_threads::VirtualThread;

use crate::compiler::graph::Choice;
use crate::disk::Error;
use crate::guest::scripted::{self, CallResult};
use crate::guest::{stop, Request, Stop};
use crate::jvm::compiled::Uncompiled;
use crate::jvm::limits::Fails;
use crate::jvm::loaders::shown;
use crate::jvm::Jvm;
use crate::os::fast_path::Stretch;
use crate::os::{self, Body, Process, Program};
use crate::world::{Step, World};
use determino_base::clock::{Clock, Deadline};
use std::collections::BTreeMap;

pub use crate::world::Who;

impl World {
    pub fn console(&self, machine: u32) -> String {
        String::from_utf8_lossy(&self.machines[machine as usize].console).into_owned()
    }

    /// Somebody types this at the machine's console.
    pub fn type_text(&mut self, machine: u32, text: &str) {
        self.machines[machine as usize].types(text.as_bytes());
    }

    fn has_thread(&self, (m, p, t): Who) -> bool {
        let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
        process.is_some_and(|p| p.threads.get(t).is_some())
    }

    pub(crate) fn process(&self, (m, p, _): Who) -> &Process {
        &self.machines[m as usize].processes[p as usize]
    }

    /// What a thread stands before; none if it is gone or not there.
    pub fn next_request(&self, (m, p, t): Who) -> Result<Option<Request>, Stop> {
        self.machines.get(m as usize).map_or(Ok(None), |m| m.next_request(p, t))
    }

    /// What the thread stands before that [`Step::Fail`] can let fail.
    pub fn can_fail_now(&self, (m, p, t): Who) -> Option<Fails> {
        let machine = self.machines.get(m as usize)?;
        let has_errors = || machine.possible_errors(p, t).is_ok_and(|all| !all.is_empty());
        let calls = || has_errors().then_some(Fails::SystemCall);
        machine.processes.get(p as usize)?.can_fail_now(t).or_else(calls)
    }

    /// The errors that the system call a thread stands before can well have, the likeliest first.
    pub fn possible_errors(&self, (m, p, t): Who) -> Result<Vec<Error>, Stop> {
        self.machines.get(m as usize).map_or(Ok(vec![]), |m| m.possible_errors(p, t))
    }

    /// Lets one thread go on alone until it stands before the first thing that can fail so. False: it waits, or it is
    /// gone, before that. And how many steps it was.
    pub fn run_until_failable(&mut self, who: Who, what: Fails) -> Result<(bool, u64), Stop> {
        let mut n = 0;
        while self.can_fail_now(who) != Some(what) {
            if !self.step(Step::Thread(who.0, who.1, who.2))? {
                return Ok((false, n));
            }
            n += 1;
        }
        Ok((true, n))
    }

    /// The step, which has to be possible.
    pub fn must_step(&mut self, s: Step) -> Result<(), Stop> {
        if self.step(s)? {
            return Ok(());
        }
        // It changed nothing, so this is what it was.
        stop(format!("step cannot occur here: {}", self.describe(s)))
    }

    /// Lets one thread go on alone until it stands before a step whose description has this text. False: it waits, or
    /// it is gone, before that.
    pub fn run_until(&mut self, who: Who, text: &str) -> Result<bool, Stop> {
        Ok(self.run_until_counted(who, text)?.0)
    }

    /// The same, and how many steps it was.
    pub fn run_until_counted(&mut self, who: Who, text: &str) -> Result<(bool, u64), Stop> {
        let s = Step::Thread(who.0, who.1, who.2);
        for n in 0.. {
            match self.next_request(who)? {
                None => return Ok((false, n)),
                Some(Request::Own) => {}
                Some(_) if self.describe(s).contains(text) => return Ok((true, n)),
                Some(_) => {}
            }
            if !self.step(s)? {
                return Ok((false, n));
            }
        }
        unreachable!("without end")
    }

    /// Another JVM on a machine, for a main class. If it is to be started already, its first thread has gone alone until the
    /// next step is the main class's, while the machine's other threads stood still.
    pub fn add_jvm(&mut self, m: u32, java: &Java, starts: bool) -> Result<u32, String> {
        let machine = self.machines.get_mut(m as usize).ok_or("no such machine")?;
        let p = machine.java(java)?;
        if starts && !self.run_until_main((m, p, 0), |_, _| {}).map_err(|e| e.to_string())?.0 {
            return Err(format!("JVM did not reach main class: {}", self.console(m)));
        }
        Ok(p)
    }

    /// A scripted process does this now. None: it would have to wait for that, and nothing has happened.
    pub fn scripted_call(&mut self, m: u32, p: u32, call: scripted::Call) -> Result<Option<CallResult>, String> {
        let waits = |w: &World, call: &scripted::Call| match call {
            scripted::Call::Lock { waits, .. } => *waits,
            scripted::Call::ReceiveFrom { at_once, .. } => !at_once,
            scripted::Call::Connect { .. } | scripted::Call::Accept { .. } => true,
            scripted::Call::Read { fd, .. } | scripted::Call::Write { fd, .. } => {
                let of = &w.machines[m as usize];
                let open = of.processes[p as usize].number(*fd).and_then(|n| of.open.get(&n));
                open.is_some_and(|o| !matches!(o.thing, os::Thing::File(_) | os::Thing::Console))
            }
            _ => false,
        };
        let machine = self.machines.get(m as usize).ok_or("no such machine")?;
        // An accept or a read is one request of the kernel, done in one step or not begun, and the kernel says which
        // beforehand, as it does to wake who sleeps in one. So nothing has to be kept to take it back, and the world
        // is untouched if there is nothing for it. A write is not such a call: it waits until all of it is in.
        let one_request = match call {
            scripted::Call::Accept { fd }
            | scripted::Call::Read { fd, .. }
            | scripted::Call::ReceiveFrom { fd, .. } => Some(fd),
            _ => None,
        };
        let might_wait = waits(self, &call);
        // With a number that is no open file of its, the call is done at once, with an error.
        let ready = one_request.is_none_or(|fd| {
            let (open, request) = (machine.processes.get(p as usize).and_then(|p| p.number(fd)), call.request());
            open.is_none_or(|open| !machine.is_held_up(p, 0, &request) && machine.goes(open, &request))
        });
        if might_wait && !ready {
            let process = machine.processes.get(p as usize).filter(|p| p.ended.is_none());
            let thread = machine.scripted(p).filter(|_| process.is_some()).ok_or("process has exited")?;
            if thread.is_in_call() {
                return Err(format!("still in final call:\n{}", thread.format_state()));
            }
            return Ok(None);
        }
        let last = machine.scripted(p).cloned();
        let before = (might_wait && one_request.is_none()).then(|| self.clone());
        self.machines[m as usize].set_scripted_call(p, call)?;
        let back = |w: &mut World| {
            if let (Some(t), Some(last)) = (w.machines[m as usize].scripted_mut(p), last) {
                *t = last;
            }
        };
        let wrong = |e: Stop| e.to_string();
        // Only its call: what it waits for between two calls is for a run to bring.
        let is_in_call = |w: &World| w.machines[m as usize].scripted(p).is_some_and(|t| t.is_in_call());
        while is_in_call(self) && self.step(Step::Thread(m, p, 0)).map_err(wrong)? {}
        let machine = &mut self.machines[m as usize];
        let ended = machine.processes[p as usize].ended.is_some();
        let told = machine.scripted(p).and_then(|t| t.result()).or(ended.then_some(CallResult::Nothing));
        if told.is_none() {
            if might_wait && one_request.is_some() {
                return Err("ready syscall did not complete".into());
            }
            match before {
                Some(before) => *self = before,
                // It hasn't begun.
                None => back(self),
            }
        }
        Ok(told)
    }

    /// Between its calls a scripted process waits from now on for what this watch of its has to tell, or no more. When
    /// the watch has something, the process's step in a run takes it, and the run ends there ([`Ended::Scripted`]): so
    /// whoever plays the process hears of it before anything else happens, and before any time goes by.
    ///
    /// `time`: it wakes at the latest when so many nanoseconds have gone by on its machine's monotonic clock.
    pub fn scripted_waits(&mut self, m: u32, p: u32, watch: Option<u32>, time: Option<u64>) -> Result<(), String> {
        let machine = self.machines.get_mut(m as usize).ok_or("no such machine")?;
        machine.leaves_wait(p);
        let now = machine.clocks.read(&machine.counter, Clock::Monotonic);
        let until = time.map(|n| Deadline { clock: Clock::Monotonic, at: now.saturating_add_unsigned(n) });
        let thread = machine.scripted_mut(p).ok_or("no scripted process")?;
        (thread.waits, thread.until) = (watch, until);
        Ok(())
    }

    /// What woke a scripted process from its wait, number and events of each, and that is taken: it waits again. None:
    /// nothing has.
    pub fn scripted_woken(&mut self, m: u32, p: u32) -> Option<Vec<(u32, u32)>> {
        self.machines.get_mut(m as usize)?.scripted_mut(p)?.woken.take()
    }

    /// Lets a JVM's first thread go on alone until its next step is the main class's, telling of each request before it is
    /// done, but for loads, stores and what the thread does by itself. Its stores reach memory only when it can't go on
    /// without. False: it waits, or it is gone, before that. And how many steps.
    pub fn run_until_main(&mut self, who: Who, before: impl FnMut(&World, &Request)) -> Result<(bool, u64), Stop> {
        self.run_start(who, crate::jvm::Thread::before_main, before)
    }

    /// The same up to where this holds.
    pub(crate) fn run_start(
        &mut self,
        who: Who,
        is_there: fn(&crate::jvm::Thread, &Jvm) -> bool,
        mut before: impl FnMut(&World, &Request),
    ) -> Result<(bool, u64), Stop> {
        let (m, p, t) = who;
        let mut n = 0;
        loop {
            let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
            let there = process.and_then(|p| Some((&p.program, &p.threads.get(t)?.body)));
            let Some((Program::Jvm(j), Body::Jvm(thread))) = there else { return Ok((false, n)) };
            if is_there(thread, j) {
                return Ok((true, n));
            }
            // What starts it is looked at after each step: from there it goes on to the main class.
            let through = &mut |j: &Jvm, method: u32| !j.is_what_starts(method);
            let of = Stretch {
                most: u64::MAX,
                memory: true,
                room: usize::MAX,
                defines: false,
                through,
                before: None,
                notes: None,
            };
            let went = self.stretch(who, of)?;
            if went > 0 {
                n += went;
                continue;
            }
            let Some(r) = self.next_request(who)? else { return Ok((false, n)) };
            before(self, &r);
            if !self.step(Step::Thread(m, p, t))? && !self.step(Step::Drain(m, p, t))? {
                return Ok((false, n));
            }
            n += 1;
        }
    }

    pub fn jvm(&self, m: u32, p: u32) -> Option<&Jvm> {
        match &self.machines.get(m as usize)?.processes.get(p as usize)?.program {
            Program::Jvm(j) => Some(j),
            Program::Toy(_) | Program::Scripted(_) => None,
        }
    }

    /// Whether a process's loads and stores happen at once ([`Step::InOrder`]).
    pub fn is_in_order(&self, m: u32, p: u32) -> bool {
        self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize)).is_some_and(|p| p.memory.is_in_order())
    }

    /// The numbers with which C2 makes different code of a method: see [`Jvm::compile_variants`].
    pub fn compile_variants(
        &self,
        of: (u32, u32),
        method: u32,
        entry: u32,
        free: impl Fn(&Choice) -> bool,
        most: usize,
    ) -> Result<Vec<u64>, Stop> {
        let Some(process) = self.process_of(of) else { return stop("no such process") };
        process.compile_variants(method, entry, free, most)
    }

    /// The number with which C2 takes these ways: see [`Jvm::number_for`].
    pub fn number_for(
        &self,
        of: (u32, u32),
        method: u32,
        entry: u32,
        way: impl FnMut(&Choice) -> u32,
    ) -> Result<u64, Stop> {
        let Some(process) = self.process_of(of) else { return stop("no such process") };
        process.number_for(method, entry, way)
    }

    /// A method as it is now, by its name as in `Main.run(I)V`: its number, its instructions, and what was compiled of it.
    pub fn code(&self, m: u32, p: u32, name: &str) -> Result<String, Stop> {
        let Some(j) = self.jvm(m, p) else { return stop("no JVM") };
        let Some(method) = j.method_named(name) else { return stop(format!("no method {name}")) };
        let lines =
            |of: u32| j.disassemble(of).iter().enumerate().map(|(i, l)| format!("{i:5} {l}\n")).collect::<String>();
        let mut out = format!("method {method}\n{}", lines(method));
        for (id, c) in j.compiled_of(method) {
            let (gone, at) = (if c.gone { ", thrown away" } else { "" }, c.entry);
            let how = if c.is_quick { "quickly".into() } else { format!("with {}", c.number) };
            out += &format!("compiled from {at} {how}{gone}\n{}", lines(id));
            for c in &c.choices {
                out += &format!("      {:?} {} of {}: {}\n", c.about, c.taken, c.of, c.what);
            }
        }
        Ok(out)
    }

    /// The instructions of a method, as in `Main.run(I)V`.
    pub fn disassemble(&self, m: u32, p: u32, name: &str) -> Result<Vec<Instruction>, Stop> {
        let Some(j) = self.jvm(m, p) else { return stop("no JVM") };
        let Some(id) = j.method_named(name) else { return stop(format!("no method {name}")) };
        let method = &j.methods[id as usize];
        let all = j.disassemble(id).into_iter().enumerate();
        let one = |(i, text)| {
            let bytecode_index = *method.bytecode.get(i)?;
            Some(Instruction { code_index: i as u32, bytecode_index, line: j.line(method, i), text })
        };
        Ok(all.filter_map(one).collect())
    }

    /// What the code that a method was last compiled to leaves out, from this instruction on (0: from its beginning).
    pub fn uncompiled(&self, (m, p): (u32, u32), method: u32, entry: u32) -> Vec<UncompiledPlace> {
        let Some(j) = self.jvm(m, p) else { return vec![] };
        let Some((_, c)) = j.compiled_of(method).filter(|c| c.1.entry == entry).last() else { return vec![] };
        let one = |u: &Uncompiled| {
            let of = &j.methods[u.method as usize];
            let text = j.disassemble(u.method).swap_remove(u.at as usize);
            let bytecode_index = *of.bytecode.get(u.at as usize)?;
            let line = j.line(of, u.at as usize);
            let instruction = Instruction { code_index: u.at, bytecode_index, line, text };
            Some(UncompiledPlace {
                method: shown(of.name.split('(').next().unwrap_or_default()),
                instruction,
                reason: u.why.to_string(),
            })
        };
        c.uncompiled.iter().filter_map(one).collect()
    }

    /// What the JVMs of a machine have made so far: of each class so many objects, and their bytes.
    pub fn allocated(&self, m: u32) -> BTreeMap<String, (u64, u64)> {
        let mut all = BTreeMap::new();
        for p in self.machines.get(m as usize).into_iter().flat_map(|m| &m.processes) {
            if let Program::Jvm(j) = &p.program {
                for (class, n) in j.allocated() {
                    let of: &mut (u64, u64) = all.entry(class).or_default();
                    *of = (of.0 + n.0, of.1 + n.1);
                }
            }
        }
        all
    }

    /// One thread alone until it waits or is gone. How many steps. For one that goes round and round until another thread does something there is no end.
    pub fn run_thread(&mut self, who: Who) -> Result<u64, Stop> {
        let (m, p, t) = who;
        let mut n = self.steps_at_once(who, u64::MAX)?;
        while self.step(Step::Thread(m, p, t))? {
            n += 1 + self.steps_at_once(who, u64::MAX)?;
        }
        Ok(n)
    }

    /// What a thread does now that needs nothing but itself and memory. How many steps: none, if it is about to do something
    /// else, which is a step like any other.
    fn steps_at_once(&mut self, (m, p, t): Who, most: u64) -> Result<u64, Stop> {
        let through = &mut |_: &Jvm, _| true;
        self.stretch(
            (m, p, t),
            Stretch { most, memory: true, room: usize::MAX, defines: false, through, before: None, notes: None },
        )
    }

    /// To the end, or for about so many steps, as if threads were scheduled cooperatively: the first thread that can go,
    /// for as long as it can; then what the machine does by itself; and time goes by, everywhere, only when there is
    /// nothing else. Nothing is lost on the way. How many steps. A thread that spins until another does something never
    /// gives way: [`World::run`] has turns.
    pub fn run_cooperative(&mut self, most: u64) -> Result<u64, Stop> {
        let mut n = 0;
        while let Some(s) =
            self.can()?.into_iter().find(|s| !matches!(s, Step::Lose(_) | Step::Early(..) | Step::Shut(..)))
        {
            n += self.step_everywhere(s, u64::MAX)?;
            let mut served = None;
            // What goes to a socket is there at once: a thread may ask for it again and again without waiting.
            while let Step::Thread(m, p, t) = s {
                n += self.deliver_after(s, &mut served, u64::MAX)?;
                n += self.steps_at_once((m, p, t), most.saturating_sub(n))?;
                if n >= most || !self.step(s)? {
                    break;
                }
                n += 1;
            }
            if n >= most {
                break;
            }
        }
        Ok(n)
    }

    /// The step; but if it is time that goes by, then on every machine, and only as much as the first of them waits for:
    /// with a clock to itself, one that never rests would have all the time there is. At most so many steps, if there are more
    /// machines. How many steps.
    pub fn step_everywhere(&mut self, s: Step, most: u64) -> Result<u64, Stop> {
        let Step::Tick(..) = s else { return Ok(self.step(s)? as u64) };
        self.passes_to_next(&[], &[], most)
    }

    /// Time goes by on every machine until the first wait ends. `last`: what each machine's counter goes to at most, and a wait that is
    /// over later doesn't count; where it says nothing there is no end. `drift` is as [`Run::drift`]. At most so
    /// many steps, if there are more machines. How many steps.
    pub(crate) fn passes_to_next(&mut self, last: &[u64], drift: &[i64], most: u64) -> Result<u64, Stop> {
        let room = |w: &World, m: u32| match last.get(m as usize) {
            Some(last) => last.saturating_sub(w.machines[m as usize].counter.cycles),
            None => u64::MAX,
        };
        let ticks = self.can()?.into_iter().filter_map(|s| match s {
            Step::Tick(m, n) if n <= room(self, m) => Some((m, n)),
            _ => None,
        });
        // One processor's counter may be faster than another's.
        let time = |a: (u32, u64), b: (u32, u64)| a.1 as u128 * self.speed(b.0, drift);
        let first = ticks.min_by(|a, b| time(*a, *b).cmp(&time(*b, *a)));
        let Some((m, cycles)) = first else { return Ok(0) };
        let mut n = 0;
        for s in self.ticks_alike(m, cycles, drift) {
            let Step::Tick(m, cycles) = s else { continue };
            if n == most {
                break;
            }
            let cycles = cycles.min(room(self, m));
            if cycles > 0 {
                self.must_step(Step::Tick(m, cycles))?;
                n += 1;
            }
        }
        Ok(n)
    }

    /// The same after a step of a thread. Only a call of the kernel's can make something new arrive: it looks only if
    /// there was one since the last time.
    pub(crate) fn deliver_after(&mut self, s: Step, served: &mut Option<(u32, u64)>, most: u64) -> Result<u64, Stop> {
        let Step::Thread(m, ..) = s else { return self.deliver_all(most) };
        let now = Some((m, self.machines[m as usize].served.0));
        // What is late can arrive after any step, as time goes by.
        if *served == now && !self.network.is_timed() {
            return Ok(0);
        }
        *served = now;
        self.deliver_all(most)
    }

    /// Whatever sockets have sent arrives, as far as there is room for it, in at most so many steps. How many steps.
    pub fn deliver_all(&mut self, most: u64) -> Result<u64, Stop> {
        let mut n = 0;
        while n < most {
            let Some(s) = self.arriving() else { break };
            self.must_step(s)?;
            n += 1;
        }
        Ok(n)
    }
}
