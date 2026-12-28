//! Everything there is, as plain data: machines on a network. Copy it to keep it (`clone`), compare two (`==`),
//! write one down and read it back.
//!
//! The world says what can happen next ([`World::can`]) and does the step it is given ([`World::step`]). It never
//! chooses: whoever drives it does.

use crate::disk::Own;
use crate::guest::{Answer, Request, Stop};
use crate::jvm::intrinsics::{Intrinsic, Way};
use crate::net::Network;
use crate::os::system::System;
use crate::os::Machine;
use crate::outside::Outside;
use serde::{Deserialize, Serialize};
use std::fs::File;
use std::io::{BufReader, BufWriter, Write};
use std::path::Path;

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct World {
    pub machines: Vec<Machine>,
    pub network: Network,
    /// The machine that has this computer's files, network, clock and terminal, if one has. See [`crate::outside`].
    pub real: Option<u32>,
    #[serde(default)]
    pub outside: Outside,
}

/// One thing that can happen.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum Step {
    /// What a thread stands before is done: machine, process, thread.
    Thread(u32, u32, u32),
    /// The load that a thread stands before is done, and sees a value so many stores older than the last; or in another way
    /// that differs in what can come after it. On ARM also a compare and swap: one that finds an older value fails.
    Older(u32, u32, u32, u32),
    /// The thread's oldest waiting store reaches memory.
    Drain(u32, u32, u32),
    /// The thread goes on without the load or the store that it stands before, as ARM's processors do: that is done later.
    Later(u32, u32, u32),
    /// What the thread put off as this number, counted from 0, is done; in this one of the ways that a load has.
    Late(u32, u32, u32, u32, u32),
    /// On POWER: a store or a barrier that has gone out reaches one more thread: machine, process, its number, thread.
    Reach(u32, u32, u32, u32),
    /// The packet of this number arrives.
    Deliver(u32),
    /// The packet is lost.
    Lose(u32),
    /// It arrives, and will once more: machines' networks can do that.
    Twice(u32),
    /// Of what a machine's socket has sent, the next arrives at the other end: so many bytes, or with 0 all that there is
    /// and what stands behind it. Or its request for a connection does, and the answer to that.
    Arrive(u32, u32, u32),
    /// The other end's reset arrives at this machine's socket. What was sent before and hasn't arrived never does.
    Reset(u32, u32),
    /// The machine's kernel has sent the socket's bytes, or its request, for long enough without an answer.
    GiveUp(u32, u32),
    /// Nothing gets from the one machine to the other any more, or it does again.
    Cut(u32, u32),
    Mend(u32, u32),
    /// Something that the machine's disk does by itself.
    Disk(u32, Own),
    /// All stores of the machine's threads are in memory, and all its threads have seen them.
    Settle(u32),
    /// A process's garbage collector: machine, process, and whether it lets go of what only soft references lead to. Only of
    /// a JVM that is set to have such ones ([`crate::jvm::collect::Collects`]).
    Collect(u32, u32, bool),
    /// The next collection leaves this object, and all that it leads to, though nobody may be able to reach it: machine,
    /// process, the object's number. See [`crate::jvm::collect::Wishes`].
    Keep(u32, u32, u32),
    /// This reference comes first on the list of the next collection, after those that were named so before.
    First(u32, u32, u32),
    /// A thread lets go of an object in a local that nothing reads any more: machine, process, thread, frame, local. See
    /// [`crate::jvm::collect::Idle`].
    Forget(u32, u32, u32, u32, u32),
    /// What a thread stands before fails: a call as if the stack ended there, a new object as if the heap were full, the
    /// start of a thread as if the system had no more. Only the first and the last throw at once: for the second the
    /// thread first looks for room.
    Fail(u32, u32, u32),
    /// A thread's timed park or wait is over a little before its time, as on Windows, whose own clock for that goes in
    /// large steps: machine, process, thread. Then the thread's own step can come.
    Early(u32, u32, u32),
    /// On Linux a thread that closes a listener has done half of it: machine, process, thread. A connection that is made from
    /// now on until the thread's own step is ended at once, before it is reset as all are that nobody accepted.
    Shut(u32, u32, u32),
    /// On Linux a thread does the next so many bytes of the read or write of a file that it stands before, and is still in
    /// the middle of it: machine, process, thread, bytes. See [`crate::os::halves`].
    Partly(u32, u32, u32, u32),
    /// A thread notifies one that wakes by itself at the same moment and overlooks that: machine, process, the thread that
    /// notifies. Only of JDK 21, against what Java promises: see [`crate::os::Machine::may_be_overlooked`].
    Overlook(u32, u32, u32),
    /// On a machine of 32 bits: of the two halves of a long that a thread stands before, the high one comes first.
    High(u32, u32, u32),
    /// A JVM's compiler makes code of a method: machine, process, method, the instruction that it begins with (0, or
    /// where a loop begins), and what it chooses. See [`crate::compiler`].
    Compile(u32, u32, u32, u32, u64),
    /// The JVM's quick compiler does, which leaves nothing open: machine, process, method, instruction.
    Quick(u32, u32, u32, u32),
    /// That code is thrown away: machine, process, method.
    Discard(u32, u32, u32),
    /// The thread stands where a loop begins that was compiled, and goes over to that code.
    Over(u32, u32, u32),
    /// From the next call on a JVM does the method of one of HotSpot's intrinsics in this way; none: those of all. Machine,
    /// process, which, way. See [`crate::jvm::intrinsics`].
    Intrinsic(u32, u32, Option<Intrinsic>, Way),
    /// From now on each load and store of a process happens at once and for all its threads, or again as its processor does
    /// them: machine, process. All stores are in memory then, and seen, as after [`Step::Settle`].
    InOrder(u32, u32, bool),
    /// The machine's power fails, and it starts again.
    Power(u32),
    /// A process is made to end at once: machine, process. What it had open is closed, and its locks are let go.
    Kill(u32, u32),
    /// A process gets a signal: machine, process, its number.
    Signal(u32, u32, u32),
    /// So many cycles go by on the machine.
    Tick(u32, u64),
    /// The machine's wall clock is put forward by so many nanoseconds, or back.
    Set(u32, i64),
    /// The machine's clocks go so many billionths faster than its counter from now on, or slower.
    Slew(u32, i64),
    /// The machine's disk is full but for so many pages of 4096 bytes, or, below 0, has room without end again. On Linux.
    Room(u32, i64),
    /// The next time that a page of a file is brought to the machine's drive, it can't write it: machine, file, page. On
    /// ext4. The next who syncs the file is told of it, and the kernel doesn't try again.
    Refuse(u32, u32, u32),
    /// The drive has written a page of a file from one byte to another, and not the rest yet: machine, file, page, from,
    /// to. On ext4, in whole sectors of 512 bytes, of a page that was on the disk before.
    Tear(u32, u32, u32, u32, u32),
}

impl Step {
    /// The thread that does what it stands before, if this is such a step.
    pub fn thread(&self) -> Option<(u32, u32, u32)> {
        match *self {
            Step::Thread(m, p, t)
            | Step::Older(m, p, t, _)
            | Step::Later(m, p, t)
            | Step::Partly(m, p, t, _)
            | Step::High(m, p, t)
            | Step::Overlook(m, p, t)
            | Step::Fail(m, p, t) => Some((m, p, t)),
            _ => None,
        }
    }
}

impl std::fmt::Display for Step {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        match self {
            Step::Thread(m, p, t) => write!(f, "{m}/{p}/{t}"),
            Step::Older(m, p, t, n) => write!(f, "older {m}/{p}/{t}/{n}"),
            Step::Drain(m, p, t) => write!(f, "drain {m}/{p}/{t}"),
            Step::Later(m, p, t) => write!(f, "later {m}/{p}/{t}"),
            Step::Late(m, p, t, n, way) => write!(f, "late {m}/{p}/{t}/{n}/{way}"),
            Step::Reach(m, p, n, t) => write!(f, "reach {m}/{p}/{n}/{t}"),
            Step::Deliver(n) => write!(f, "deliver {n}"),
            Step::Lose(n) => write!(f, "lose {n}"),
            Step::Twice(n) => write!(f, "twice {n}"),
            Step::Arrive(m, s, n) => write!(f, "arrive {m}/{s}/{n}"),
            Step::Reset(m, s) => write!(f, "reset {m}/{s}"),
            Step::GiveUp(m, s) => write!(f, "give-up {m}/{s}"),
            Step::Cut(from, to) => write!(f, "cut {from}/{to}"),
            Step::Mend(from, to) => write!(f, "mend {from}/{to}"),
            Step::Disk(m, Own::Send(n)) => write!(f, "send {m}/{n}"),
            Step::Disk(m, Own::Page(n, p)) => write!(f, "page {m}/{n}/{p}"),
            Step::Disk(m, Own::Commit) => write!(f, "commit {m}"),
            Step::Disk(m, Own::Written(n)) => write!(f, "written {m}/{n}"),
            Step::Settle(m) => write!(f, "settle {m}"),
            Step::Collect(m, p, false) => write!(f, "collect {m}/{p}"),
            Step::Collect(m, p, true) => write!(f, "collect {m}/{p}/soft"),
            Step::Keep(m, p, n) => write!(f, "keep {m}/{p}/{n}"),
            Step::First(m, p, n) => write!(f, "first {m}/{p}/{n}"),
            Step::Forget(m, p, t, frame, local) => write!(f, "forget {m}/{p}/{t}/{frame}/{local}"),
            Step::Fail(m, p, t) => write!(f, "fail {m}/{p}/{t}"),
            Step::Early(m, p, t) => write!(f, "early {m}/{p}/{t}"),
            Step::Shut(m, p, t) => write!(f, "shut {m}/{p}/{t}"),
            Step::Partly(m, p, t, n) => write!(f, "partly {m}/{p}/{t}/{n}"),
            Step::Overlook(m, p, t) => write!(f, "overlook {m}/{p}/{t}"),
            Step::High(m, p, t) => write!(f, "high {m}/{p}/{t}"),
            Step::Compile(m, p, method, at, n) => write!(f, "compile {m}/{p}/{method}/{at}/{n}"),
            Step::Quick(m, p, method, at) => write!(f, "quick {m}/{p}/{method}/{at}"),
            Step::Discard(m, p, method) => write!(f, "discard {m}/{p}/{method}"),
            Step::Over(m, p, t) => write!(f, "over {m}/{p}/{t}"),
            Step::InOrder(m, p, on) => write!(f, "order {m}/{p}/{}", if *on { "plain" } else { "own" }),
            Step::Intrinsic(m, p, which, way) => {
                write!(f, "intrinsic {m}/{p}/{}/{}", which.map_or("all", Intrinsic::name), way.name())
            }
            Step::Power(m) => write!(f, "power {m}"),
            Step::Kill(m, p) => write!(f, "kill {m}/{p}"),
            Step::Signal(m, p, n) => write!(f, "signal {m}/{p}/{n}"),
            Step::Tick(m, n) => write!(f, "tick {m}/{n}"),
            Step::Set(m, n) => write!(f, "set {m}/{n}"),
            Step::Slew(m, n) => write!(f, "slew {m}/{n}"),
            Step::Room(m, n) => write!(f, "room {m}/{n}"),
            Step::Refuse(m, n, p) => write!(f, "refuse {m}/{n}/{p}"),
            Step::Tear(m, n, p, from, to) => write!(f, "tear {m}/{n}/{p}/{from}/{to}"),
        }
    }
}

impl std::str::FromStr for Step {
    type Err = String;
    fn from_str(s: &str) -> Result<Step, String> {
        let (word, rest) = s.trim().split_once(' ').unwrap_or(("", s.trim()));
        let time = || rest.split_once('/').and_then(|(m, n)| Some((m.parse().ok()?, n.parse::<i64>().ok()?)));
        match (word, time()) {
            ("tick", Some((m, n))) if n >= 0 => return Ok(Step::Tick(m, n as u64)),
            ("set", Some((m, n))) => return Ok(Step::Set(m, n)),
            ("slew", Some((m, n))) => return Ok(Step::Slew(m, n)),
            ("room", Some((m, n))) => return Ok(Step::Room(m, n)),
            _ => {}
        }
        if let ("collect", Some(rest)) = (word, rest.strip_suffix("/soft")) {
            if let Some((Ok(m), Ok(p))) = rest.split_once('/').map(|(m, p)| (m.parse(), p.parse())) {
                return Ok(Step::Collect(m, p, true));
            }
        }
        if let ("order", [m, p, which @ ("plain" | "own")]) = (word, &*rest.split('/').collect::<Vec<_>>()) {
            if let (Ok(m), Ok(p)) = (m.parse(), p.parse()) {
                return Ok(Step::InOrder(m, p, *which == "plain"));
            }
        }
        if let ("intrinsic", [m, p, name, way]) = (word, &*rest.split('/').collect::<Vec<_>>()) {
            if let (Ok(m), Ok(p)) = (m.parse(), p.parse()) {
                let which = if *name == "all" { None } else { Some(Intrinsic::named(name)?) };
                let way = Way::named(way)?;
                if let Some(i) = which.filter(|i| !i.has(way)) {
                    return Err(format!("{} can't be {}, but element or off", i.name(), way.name()));
                }
                return Ok(Step::Intrinsic(m, p, which, way));
            }
        }
        if let ("compile", Some((rest, n))) = (word, rest.rsplit_once('/')) {
            let of: Result<Vec<u32>, _> = rest.split('/').map(|n| n.parse()).collect();
            if let (Ok([m, p, method, at]), Ok(n)) = (of.as_deref(), n.parse()) {
                return Ok(Step::Compile(*m, *p, *method, *at, n));
            }
        }
        let n: Option<Vec<u32>> = rest.split('/').map(|n| n.parse().ok()).collect();
        match (word, n.as_deref()) {
            ("", Some(&[m, p, t])) => Ok(Step::Thread(m, p, t)),
            ("older", Some(&[m, p, t, n])) => Ok(Step::Older(m, p, t, n)),
            ("drain", Some(&[m, p, t])) => Ok(Step::Drain(m, p, t)),
            ("later", Some(&[m, p, t])) => Ok(Step::Later(m, p, t)),
            ("late", Some(&[m, p, t, n, way])) => Ok(Step::Late(m, p, t, n, way)),
            ("reach", Some(&[m, p, n, t])) => Ok(Step::Reach(m, p, n, t)),
            ("deliver", Some(&[n])) => Ok(Step::Deliver(n)),
            ("send", Some(&[m, n])) => Ok(Step::Disk(m, Own::Send(n))),
            ("page", Some(&[m, n, p])) => Ok(Step::Disk(m, Own::Page(n, p))),
            ("commit", Some(&[m])) => Ok(Step::Disk(m, Own::Commit)),
            ("written", Some(&[m, n])) => Ok(Step::Disk(m, Own::Written(n))),
            ("refuse", Some(&[m, n, p])) => Ok(Step::Refuse(m, n, p)),
            ("tear", Some(&[m, n, p, from, to])) => Ok(Step::Tear(m, n, p, from, to)),
            ("settle", Some(&[m])) => Ok(Step::Settle(m)),
            ("collect", Some(&[m, p])) => Ok(Step::Collect(m, p, false)),
            ("keep", Some(&[m, p, n])) => Ok(Step::Keep(m, p, n)),
            ("first", Some(&[m, p, n])) => Ok(Step::First(m, p, n)),
            ("forget", Some(&[m, p, t, frame, local])) => Ok(Step::Forget(m, p, t, frame, local)),
            ("fail", Some(&[m, p, t])) => Ok(Step::Fail(m, p, t)),
            ("early", Some(&[m, p, t])) => Ok(Step::Early(m, p, t)),
            ("shut", Some(&[m, p, t])) => Ok(Step::Shut(m, p, t)),
            ("partly", Some(&[m, p, t, n])) => Ok(Step::Partly(m, p, t, n)),
            ("overlook", Some(&[m, p, t])) => Ok(Step::Overlook(m, p, t)),
            ("high", Some(&[m, p, t])) => Ok(Step::High(m, p, t)),
            ("quick", Some(&[m, p, method, at])) => Ok(Step::Quick(m, p, method, at)),
            ("discard", Some(&[m, p, method])) => Ok(Step::Discard(m, p, method)),
            ("over", Some(&[m, p, t])) => Ok(Step::Over(m, p, t)),
            ("kill", Some(&[m, p])) => Ok(Step::Kill(m, p)),
            ("signal", Some(&[m, p, n])) => Ok(Step::Signal(m, p, n)),
            ("power", Some(&[m])) => Ok(Step::Power(m)),
            ("lose", Some(&[n])) => Ok(Step::Lose(n)),
            ("twice", Some(&[n])) => Ok(Step::Twice(n)),
            ("arrive", Some(&[m, s, n])) => Ok(Step::Arrive(m, s, n)),
            ("reset", Some(&[m, s])) => Ok(Step::Reset(m, s)),
            ("give-up", Some(&[m, s])) => Ok(Step::GiveUp(m, s)),
            ("cut", Some(&[from, to])) => Ok(Step::Cut(from, to)),
            ("mend", Some(&[from, to])) => Ok(Step::Mend(from, to)),
            _ => Err(format!("no step is written \"{s}\"")),
        }
    }
}

impl World {
    /// With an address of its own: the first that no other has, unless it brought one.
    pub fn add(&mut self, mut machine: Machine) -> u32 {
        while self.machines.iter().any(|m| m.sockets.ip == machine.sockets.ip) {
            machine.sockets.ip += 1;
        }
        self.machines.push(machine);
        self.machines.len() as u32 - 1
    }

    /// Everything that can happen next, always in the same order. But of the time that can go by only what the next
    /// thread that waits for it needs: [`World::step`] takes any other tick too. And it takes what comes from outside, at
    /// any time, and isn't here: a clock that is set or slewed, a power failure, a
    /// limit that is met, a read or write that is done in several goes. Nor is a collection, a compile, or
    /// `settle`, by which a driver gives up older values.
    pub fn can(&self) -> Result<Vec<Step>, Stop> {
        let (mut out, mut ticks) = (Vec::new(), Vec::new());
        for (m, machine) in (0..).zip(&self.machines) {
            let mut timer = None;
            let mut nearly = vec![];
            for (p, process) in (0..).zip(&machine.processes) {
                for t in 0..process.threads.len() as u32 {
                    let r = machine.stands(p, t)?;
                    timer = timer.into_iter().chain(r.as_ref().and_then(|r| machine.timer(r))).min();
                    nearly.extend(r.as_ref().and_then(|r| machine.nearly(r)));
                    if let Some(r) = r {
                        let ways = machine.ways(p, t, &r) as u32;
                        out.extend((ways > 0).then_some(Step::Thread(m, p, t)));
                        out.extend((1..ways).map(|n| Step::Older(m, p, t, n)));
                        out.extend(machine.can_put_off(p, t, &r).then_some(Step::Later(m, p, t)));
                        out.extend(machine.is_nearly_over(p, t, &r).then_some(Step::Early(m, p, t)));
                        out.extend(machine.closes_in_two(p, &r).map(|_| Step::Shut(m, p, t)));
                        // One that can be put off can be the second anyway.
                        let high = process.may_begin_high(t) && !machine.can_put_off(p, t, &r);
                        out.extend(high.then_some(Step::High(m, p, t)));
                    }
                    out.extend(process.can_go_over(t).then_some(Step::Over(m, p, t)));
                    for n in 0..process.memory.put_off(t).len() {
                        let ways = process.memory.late(t, n) as u32;
                        out.extend((0..ways).map(|way| Step::Late(m, p, t, n as u32, way)));
                    }
                    if !process.memory.waiting(t).is_empty() {
                        out.push(Step::Drain(m, p, t));
                    }
                }
                let reach = process.memory.power().map_or(vec![], |power| power.can_reach());
                out.extend(reach.into_iter().map(|(n, t)| Step::Reach(m, p, n, t)));
            }
            out.extend(machine.disk.can().into_iter().filter(|o| machine.disk_may(o)).map(|o| Step::Disk(m, o)));
            if machine.counter.is_set {
                continue;
            }
            ticks.extend(timer.map(|n| Step::Tick(m, n)));
            ticks.extend(nearly.into_iter().filter(|n| Some(*n) != timer).map(|n| Step::Tick(m, n)));
        }
        for p in &self.network.travelling {
            if !self.network.is_cut(p.from, p.to) {
                out.push(Step::Deliver(p.number));
            }
            if self.network.lossy {
                out.push(Step::Lose(p.number));
            }
        }
        self.sockets_can(&mut out, &mut ticks);
        out.append(&mut ticks);
        Ok(out)
    }

    /// Does the step: true. Or nothing at all, if it can't happen now: false.
    /// After a [`Stop`] the thread still stands before what isn't modelled.
    pub fn step(&mut self, s: Step) -> Result<bool, Stop> {
        let done = self.does(s);
        self.outside.steps += matches!(done, Ok(true)) as u64;
        // Whatever of a mapped file it stored is in the file with the same step.
        self.machines.iter_mut().for_each(|m| m.carries_over());
        done
    }

    fn does(&mut self, s: Step) -> Result<bool, Stop> {
        match s {
            Step::Thread(m, p, t) | Step::Older(m, p, t, _) => {
                let way = if let Step::Older(.., n) = s { n as usize } else { 0 };
                let Some(machine) = self.machines.get_mut(m as usize) else {
                    return Ok(false);
                };
                // More than half of all steps: what is below, without what has nothing to say to them.
                if way == 0 && machine.is_at_a_plain_one(p, t) {
                    machine.processes[p as usize].answered(t, Answer::Own)?;
                    machine.goes_by(p, t);
                    return Ok(true);
                }
                let Some(r) = machine.stands(p, t)? else {
                    return Ok(false);
                };
                if way >= machine.ways(p, t, &r) {
                    return Ok(false);
                }
                // The guest knows nothing of this one.
                let wakes = r == Request::Wakes;
                let outside = if self.real == Some(m) { self.asks_outside((m, p, t), &r)? } else { None };
                let answer = match outside.map_or_else(|| self.asks((m, p, t), &r), |a| Ok(Some(a)))? {
                    Some(a) => a,
                    None => self.machines[m as usize].serve(p, t, r, way)?,
                };
                let machine = &mut self.machines[m as usize];
                if !wakes && !matches!(answer, Answer::Asleep) {
                    machine.processes[p as usize].answered(t, answer)?;
                }
                machine.goes_by(p, t);
            }
            Step::Drain(m, p, t) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                match process {
                    Some(p) if !p.memory.waiting(t).is_empty() => p.memory.drain(t),
                    _ => return Ok(false),
                }
            }
            Step::Later(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                let r = machine.stands(p, t)?.filter(|r| machine.can_put_off(p, t, r));
                let Some(r) = r else { return Ok(false) };
                let answer = machine.puts_off(p, t, r);
                machine.processes[p as usize].answered(t, answer)?;
                machine.goes_by(p, t);
            }
            Step::Late(m, p, t, n, way) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                match process {
                    Some(p) if way < p.memory.late(t, n as usize) as u32 => p.does_late(t, n as usize, way as usize),
                    _ => return Ok(false),
                }
            }
            Step::Reach(m, p, n, t) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.memory.reaches(n, t)));
            }
            Step::Deliver(n) => return Ok(self.delivers(n, false)),
            Step::Twice(n) => return Ok(self.delivers(n, true)),
            Step::Arrive(m, s, n) => return Ok(self.arrives(m, s, n)),
            Step::Reset(m, s) => return Ok(self.is_reset(m, s)),
            Step::GiveUp(m, s) => return Ok(self.gives_up(m, s)),
            Step::Cut(from, to) => {
                let there = (from.max(to) as usize) < self.machines.len() && from != to;
                return Ok(there && self.network.cut.insert((from, to)));
            }
            Step::Mend(from, to) => return Ok(self.network.cut.remove(&(from, to))),
            Step::Lose(n) => {
                if !self.network.lossy || self.network.take(n).is_none() {
                    return Ok(false);
                }
            }
            Step::Disk(m, o) => {
                return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.disk_may(&o) && m.disk.own(o)))
            }
            Step::Settle(m) => match self.machines.get_mut(m as usize) {
                Some(m) => m.processes.iter_mut().for_each(|p| p.settle()),
                None => return Ok(false),
            },
            Step::Collect(m, p, soft) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.collects(soft)));
            }
            Step::Keep(m, p, n) | Step::First(m, p, n) | Step::Forget(m, p, n, ..) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| match s {
                    Step::Keep(..) => p.keep(n),
                    Step::First(..) => p.first(n),
                    Step::Forget(.., frame, local) => p.forgets(n, frame, local),
                    _ => false,
                }));
            }
            Step::Fail(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                if !machine.processes.get_mut(p as usize).map_or(Ok(false), |p| p.fail(t))? {
                    return Ok(false);
                }
                machine.goes_by(p, t);
            }
            Step::Early(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                if !machine.stands(p, t)?.is_some_and(|r| machine.is_nearly_over(p, t, &r)) {
                    return Ok(false);
                }
                machine.processes[p as usize].monitors.roused.insert(t);
            }
            Step::Shut(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                let listener = machine.stands(p, t)?.and_then(|r| machine.closes_in_two(p, &r));
                let Some(listener) = listener else { return Ok(false) };
                machine.sockets.begins_to_close(listener);
            }
            Step::Partly(m, p, t, n) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                if !machine.does_half(p, t, n)? {
                    return Ok(false);
                }
                machine.goes_by(p, t);
            }
            Step::Overlook(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                let Some(r) = machine.stands(p, t)? else { return Ok(false) };
                let Some(who) = machine.may_be_overlooked(p, &r)? else { return Ok(false) };
                machine.processes[p as usize].monitors.unaware.insert(who);
                return self.step(Step::Thread(m, p, t));
            }
            Step::High(m, p, t) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.begins_high(t)));
            }
            Step::Compile(m, p, method, at, n) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                let Some(process) = process else { return Ok(false) };
                process.compile(method, at, n)?;
            }
            Step::Quick(m, p, method, at) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                let Some(process) = process else { return Ok(false) };
                process.compile_quickly(method, at)?;
            }
            Step::Discard(m, p, method) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.discard(method)));
            }
            Step::Over(m, p, t) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.goes_over(t)));
            }
            Step::InOrder(m, p, on) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.map(|p| p.in_order(on)).is_some());
            }
            Step::Intrinsic(m, p, which, way) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.intrinsic(which, way)));
            }
            Step::Power(m) => match self.machines.get_mut(m as usize) {
                Some(m) => m.power(),
                None => return Ok(false),
            },
            Step::Signal(m, p, n) => {
                let m = self.machines.get_mut(m as usize).filter(|m| !m.system.is_windows() && (1..32).contains(&n));
                return Ok(m.is_some_and(|m| m.signals(p, n as i32)));
            }
            Step::Kill(m, p) => return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.kill(p))),
            Step::Tick(m, n) => {
                let c = self.machines.get_mut(m as usize).map(|m| &mut m.counter);
                let Some((c, to)) = c.and_then(|c| c.cycles.checked_add(n).map(|to| (c, to))) else {
                    return Ok(false);
                };
                c.cycles = to;
            }
            Step::Set(m, n) => return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.clocks.set(n))),
            Step::Slew(m, n) => {
                let m = self.machines.get_mut(m as usize);
                return Ok(m.is_some_and(|m| m.clocks.slew(&m.counter, n)));
            }
            Step::Refuse(m, n, p) => {
                return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.disk.refuses(n, p)))
            }
            Step::Tear(m, n, p, from, to) => {
                let machine = self.machines.get_mut(m as usize).filter(|m| m.disk_may(&Own::Page(n, p)));
                return Ok(machine.is_some_and(|m| m.disk.tear(n, p, from, to)));
            }
            Step::Room(m, pages) => match self.machines.get_mut(m as usize) {
                Some(m) if m.system == System::Linux => m.disk.has_room(u64::try_from(pages).ok()),
                _ => return Ok(false),
            },
        }
        Ok(true)
    }

    /// The written form. [`World::read`] gives an equal world back.
    pub fn written(&self) -> String {
        serde_json::to_string(self).expect("a world can always be written")
    }

    pub fn read(text: &str) -> Result<World, String> {
        serde_json::from_str(text).map_err(|e| e.to_string())
    }

    /// The written form into a file, bit by bit: that of a large world takes several times the memory of the world.
    pub fn save(&self, path: &Path) -> Result<(), String> {
        if self.real.is_some() {
            return Err("a world in touch with the real one can be saved with its history only".into());
        }
        let mut file = BufWriter::new(File::create(path).map_err(|e| e.to_string())?);
        serde_json::to_writer(&mut file, self).map_err(|e| e.to_string())?;
        file.flush().map_err(|e| e.to_string())
    }

    pub fn load(path: &Path) -> Result<World, String> {
        let file = File::open(path).map_err(|e| e.to_string())?;
        serde_json::from_reader(BufReader::with_capacity(1 << 20, file))
            .map_err(|e| format!("this version can't read the world in {}: {e}", path.display()))
    }
}
