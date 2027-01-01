//! Everything there is, as plain data: machines on a network. Copy it to keep it (`clone`), compare two (`==`),
//! write one down and read it back.
//!
//! The world says what can happen next ([`World::can`]) and does the step it is given ([`World::step`]). It never
//! chooses: whoever drives it does.

mod network;

pub use crate::step::Step;

use crate::disk::BackgroundOp;
use crate::guest::{stop, Answer, Request, Stop};
use crate::net::Network;
use crate::os::clock::Clock;
use crate::os::Machine;
use crate::outside::Outside;
use crate::step::Carried;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::fs::File;
use std::io::{BufReader, BufWriter, Write};
use std::path::Path;

/// A thread: machine, process, thread.
pub type Who = (u32, u32, u32);

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct World {
    pub machines: Vec<Machine>,
    pub network: Network,
    /// The machine that has this computer's files, network, clock and terminal, if one has. See [`crate::outside`].
    pub real: Option<u32>,
    #[serde(default)]
    pub outside: Outside,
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
    /// any time, and isn't here: a clock that is set, a power failure, a
    /// limit that is met, a read or write that is done in several goes. Nor is a collection, a compile, or
    /// `settle`, by which a driver gives up older values.
    pub fn can(&self) -> Result<Vec<Step>, Stop> {
        let (mut out, mut ticks) = (Vec::new(), Vec::new());
        for (m, machine) in (0..).zip(&self.machines) {
            let mut timer = None;
            let mut nearly = vec![];
            for (p, process) in (0..).zip(&machine.processes) {
                for t in 0..process.threads.len() as u32 {
                    let r = machine.next_request(p, t)?;
                    timer = timer.into_iter().chain(r.as_ref().and_then(|r| machine.timer(p, t, r))).min();
                    nearly.extend(r.as_ref().and_then(|r| machine.nearly(r)));
                    if let Some(r) = r {
                        let ways = machine.ways(p, t, &r) as u32;
                        out.extend((ways > 0).then_some(Step::Thread(m, p, t)));
                        out.extend((1..ways).map(|n| Step::Older(m, p, t, n)));
                        let can_put_off = machine.can_put_off(p, t, &r);
                        out.extend(can_put_off.then_some(Step::Later(m, p, t)));
                        out.extend(machine.is_nearly_over(p, t, &r).then_some(Step::Early(m, p, t)));
                        out.extend(machine.closes_in_two(p, &r).map(|_| Step::Shut(m, p, t)));
                        // One that can be put off can be the second anyway.
                        if !can_put_off {
                            out.extend(process.may_begin_high(t).then_some(Step::High(m, p, t)));
                            out.extend(process.others_of_vector(t).into_iter().map(|n| Step::Element(m, p, t, n)));
                        }
                    }
                    out.extend(process.can_osr(t).then_some(Step::Over(m, p, t)));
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
            out.extend(
                machine.disk.pending_actions().into_iter().filter(|o| machine.disk_may(o)).map(|o| Step::Disk(m, o)),
            );
            if machine.counter.is_set {
                continue;
            }
            ticks.extend(timer.map(|n| Step::Tick(m, n)));
            ticks.extend(nearly.into_iter().filter(|n| Some(*n) != timer).map(|n| Step::Tick(m, n)));
        }
        for p in &self.network.travelling {
            match self.left(p.from, p.due) {
                _ if self.network.is_cut(p.from, p.to) => {}
                Some(0) => out.push(Step::Deliver(p.number)),
                _ if self.machines[p.from as usize].counter.is_set => {}
                n => ticks.extend(n.map(|n| Step::Tick(p.from, n))),
            }
            if self.network.lossy {
                out.push(Step::Lose(p.number));
            }
        }
        self.sockets_can(&mut out, &mut ticks);
        // Several may wait for the same moment, and that is one step.
        let mut seen = HashSet::new();
        out.extend(ticks.into_iter().filter(|s| seen.insert(*s)));
        Ok(out)
    }

    /// Does the step: true. Or nothing at all, if it can't happen now: false.
    /// After a [`Stop`] the thread still stands before what isn't modelled.
    pub fn step(&mut self, s: Step) -> Result<bool, Stop> {
        self.begins_to_change()?;
        let done = match s {
            Step::Overlook(m, p, t) => self.steps_overlooked((m, p, t)),
            s => self.does(s),
        };
        self.outside.is_midway = false;
        done
    }

    /// A panic within a step can leave half of it done. Whoever caught that gets no further steps of this world.
    pub(crate) fn begins_to_change(&mut self) -> Result<(), Stop> {
        if std::mem::replace(&mut self.outside.is_midway, true) {
            return stop("an internal error ended an earlier step of this world, so its state is incomplete");
        }
        Ok(())
    }

    fn does(&mut self, s: Step) -> Result<bool, Stop> {
        let seen = if self.outside.ledgers.is_some() { self.sees(s) } else { None };
        let looks = if self.outside.races.is_some() { self.looks(s) } else { None };
        let who = match s {
            Step::Thread(m, p, t) | Step::Older(m, p, t, _) | Step::Later(m, p, t) if self.counts_calls() => {
                Some((m, p, t))
            }
            _ => None,
        };
        let used_again = self.addresses_used_again();
        self.outside.carried = Carried::Nothing;
        let done = self.try_step(s);
        if let Ok(false) = done {
            return done;
        }
        self.stamps_what_was_sent();
        self.outside.steps += matches!(done, Ok(true)) as u64;
        // Whatever of a mapped file it stored is in the file with the same step.
        self.machines.iter_mut().for_each(|m| m.write_mapped_stores());
        if let (Some(seen), Ok(true)) = (seen, &done) {
            self.notes(seen, self.outside.carried);
        }
        if let (Some(looks), Ok(true)) = (looks, &done) {
            self.notes_race(looks, self.outside.carried);
        }
        if let (Some(who), Ok(true)) = (who, &done) {
            self.notes_calls(who);
        }
        if self.addresses_used_again() != used_again {
            self.forgets_what_went();
        }
        done
    }

    /// The thread notifies, and the one that it notifies won't know of it. False: there is none that may not.
    fn steps_overlooked(&mut self, (m, p, t): Who) -> Result<bool, Stop> {
        let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
        let Some(r) = machine.next_request(p, t)? else { return Ok(false) };
        let Some(who) = machine.may_be_overlooked(p, &r)? else { return Ok(false) };
        let is_new = machine.processes[p as usize].monitors.unaware.insert(who);
        let done = self.does(Step::Thread(m, p, t));
        if is_new && !matches!(done, Ok(true)) {
            self.machines[m as usize].processes[p as usize].monitors.unaware.remove(&who);
        }
        done
    }

    /// The machine starts again, and its monotonic clock does. What it had sent is on its way as before.
    fn power_fails(&mut self, m: u32) -> bool {
        let Some(machine) = self.machines.get_mut(m as usize) else { return false };
        let before = machine.clocks.read(&machine.counter, Clock::Monotonic);
        machine.power_fail();
        let after = machine.clocks.read(&machine.counter, Clock::Monotonic);
        for p in self.network.travelling.iter_mut().filter(|p| p.from == m) {
            p.due = p.due.map(|at| if at == i64::MIN { at } else { at.saturating_sub(before).saturating_add(after) });
        }
        self.forgets_threads_of(m);
        true
    }

    /// Whoever can answers the request. `way`: which of [`Machine::ways`].
    fn answer_to(&mut self, (m, p, t): Who, r: Request, way: usize) -> Result<Answer, Stop> {
        let outside = if self.real == Some(m) { self.asks_outside((m, p, t), &r)? } else { None };
        match outside.map_or_else(|| self.asks((m, p, t), &r), |a| Ok(Some(a)))? {
            Some(a) => Ok(a),
            None => self.machines[m as usize].serve(p, t, r, way),
        }
    }

    /// The same, and the thread goes on with that unless it falls asleep.
    fn answers(&mut self, (m, p, t): Who, r: Request, way: usize) -> Result<(), Stop> {
        // The guest knows nothing of this one.
        let wakes = r == Request::Wakes;
        let logged = self.logs((m, p, t), &r);
        let before = self.before_an_access((m, p, t), &r);
        if self.outside.files.is_some() {
            self.before_an_end((m, p, t), &r);
        }
        let notice = self.may_notify(&r).then(|| r.clone());
        let sees = if self.outside.unsynced.is_some() { self.sees_output((m, p, t), &r) } else { None };
        let answer = self.answer_to((m, p, t), r, way)?;
        self.outside.carried = match &answer {
            Answer::Asleep => Carried::Nothing,
            Answer::Swapped(s) if !s.stored => Carried::NoStore,
            _ => Carried::Out,
        };
        if let Some(sees) = sees {
            self.notes_output((m, p, t), sees, &answer);
        }
        if let Some(r) = notice {
            self.notes_notice((m, p, t), &r, &answer);
        }
        if self.outside.files.is_some() {
            self.notes_open_files((m, p, t));
        }
        if let Some(l) = logged {
            self.notes_access(l, Some(&answer));
        }
        if let Some(b) = before {
            self.after_an_access(b, Some(&answer));
        }
        if let Some(ledgers) = &mut self.outside.ledgers {
            ledgers.answered = match &answer {
                Answer::Word(n) => Some(Ok(*n)),
                Answer::Error(e) => Some(Err(e.clone())),
                _ => None,
            };
        }
        let machine = &mut self.machines[m as usize];
        if !wakes && !matches!(answer, Answer::Asleep) {
            machine.processes[p as usize].complete_request(t, answer)?;
        }
        machine.count_step(p, t);
        Ok(())
    }

    fn try_step(&mut self, s: Step) -> Result<bool, Stop> {
        match s {
            Step::Thread(m, p, t) | Step::Older(m, p, t, _) => {
                let way = if let Step::Older(.., n) = s { n as usize } else { 0 };
                let Some(machine) = self.machines.get_mut(m as usize) else {
                    return Ok(false);
                };
                // More than half of all steps: what is below, without what has nothing to say to them.
                if way == 0 && machine.is_at_a_plain_one(p, t) {
                    machine.processes[p as usize].complete_request(t, Answer::Own)?;
                    machine.count_step(p, t);
                    return Ok(true);
                }
                let Some(r) = machine.next_request(p, t)? else {
                    return Ok(false);
                };
                if way >= machine.ways(p, t, &r) {
                    return Ok(false);
                }
                if machine.begins_to_wait_for_the_drive(p, t, &r) || machine.begins_to_wait_for_a_key(p, t, &r) {
                    machine.count_step(p, t);
                    return Ok(true);
                }
                self.answers((m, p, t), r, way)?;
            }
            Step::Drain(m, p, t) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                match process {
                    Some(p) if !p.memory.waiting(t).is_empty() => p.drains(t),
                    _ => return Ok(false),
                }
            }
            Step::Later(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                let r = machine.next_request(p, t)?.filter(|r| machine.can_put_off(p, t, r));
                let Some(r) = r else { return Ok(false) };
                let logged = self.logs((m, p, t), &r);
                let before = self.before_an_access((m, p, t), &r);
                let machine = &mut self.machines[m as usize];
                let answer = machine.defer(p, t, r);
                self.outside.carried = Carried::PutOff;
                if let Some(l) = logged {
                    self.notes_access(l, None);
                }
                if let Some(b) = before {
                    self.after_an_access(b, None);
                }
                let machine = &mut self.machines[m as usize];
                machine.processes[p as usize].complete_request(t, answer)?;
                machine.count_step(p, t);
            }
            Step::Late(m, p, t, n, way) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                match process {
                    Some(p) if way < p.memory.late(t, n as usize) as u32 => p.do_late(t, n as usize, way as usize),
                    _ => return Ok(false),
                }
            }
            Step::Reach(m, p, n, t) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.memory.reach(n, t)));
            }
            Step::Deliver(n) => return Ok(self.delivers(n, false)),
            Step::Twice(n) => return Ok(self.delivers(n, true)),
            Step::Damage(n) => return Ok(self.damages(n)),
            Step::Arrive(m, s, n) => return Ok(self.arrives(m, s, n)),
            Step::Reset(m, s) => return Ok(self.is_reset(m, s)),
            Step::GiveUp(m, s) => return Ok(self.gives_up(m, s)),
            Step::Cut(from, to) => {
                let there = (from.max(to) as usize) < self.machines.len() && from != to;
                return Ok(there && self.network.cut.insert((from, to)));
            }
            Step::Mend(from, to) => return Ok(self.network.cut.remove(&(from, to))),
            Step::Latency(from, to, n) => return Ok(self.sets_latency(from, to, n)),
            Step::Bandwidth(from, to, n) => return Ok(self.sets_bandwidth(from, to, n)),
            Step::Lose(n) => {
                if !self.network.lossy || self.network.take(n).is_none() {
                    return Ok(false);
                }
            }
            Step::Disk(m, o) => {
                return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.disk_may(&o) && m.disk.step_action(o)))
            }
            Step::Settle(m) => match self.machines.get_mut(m as usize) {
                Some(m) => m.processes.iter_mut().for_each(|p| p.settle()),
                None => return Ok(false),
            },
            Step::Collect(m, p, soft) => {
                return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.collect_garbage(p, soft)));
            }
            Step::Keep(m, p, n) | Step::First(m, p, n) | Step::Forget(m, p, n, ..) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| match s {
                    Step::Keep(..) => p.keep(n),
                    Step::First(..) => p.prioritize_reference(n),
                    Step::Forget(.., frame, local) => p.forget_local(n, frame, local),
                    _ => false,
                }));
            }
            Step::Fail(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                if !machine.processes.get_mut(p as usize).map_or(Ok(false), |p| p.fail(t))? {
                    return Ok(false);
                }
                machine.count_step(p, t);
            }
            Step::Throw(m, p, t, thrown) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                let (class, message) = thrown.parts();
                if !machine.processes.get_mut(p as usize).map_or(Ok(false), |p| p.throw(t, &class, message))? {
                    return Ok(false);
                }
                machine.count_step(p, t);
            }
            Step::Refused(m, p, t, error) => {
                let Some(machine) = self.machines.get(m as usize) else { return Ok(false) };
                let Some(r) = machine.system_call(p, t)? else { return Ok(false) };
                if self.has_answer_from_outside((m, p, t)) {
                    return Ok(false);
                }
                // One that waits is never told to come back.
                if error == "EAGAIN" && machine.waits_at_socket(p, &r) {
                    return Ok(false);
                }
                // Its number is free, whatever the kernel says of it.
                if let Request::Close { .. } = r {
                    self.answer_to((m, p, t), r.clone(), 0)?;
                }
                if let Some(ledgers) = &mut self.outside.ledgers {
                    ledgers.answered = Some(Err(error.into()));
                }
                let machine = &mut self.machines[m as usize];
                let answer = machine.refuses(p, t, &r, error);
                machine.processes[p as usize].complete_request(t, answer)?;
                machine.count_step(p, t);
            }
            Step::Short(m, p, t, n) => {
                let Some(machine) = self.machines.get(m as usize) else { return Ok(false) };
                let Some(r) = machine.cut_short(p, t, n)?.filter(|r| machine.ready(p, t, r)) else { return Ok(false) };
                if self.has_answer_from_outside((m, p, t)) {
                    return Ok(false);
                }
                self.answers((m, p, t), r, 0)?;
            }
            Step::Delay(m, p, t, n) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                if machine.system_call(p, t)?.is_none() {
                    return Ok(false);
                }
                machine.delays(p, t, n);
            }
            Step::DiskLatency(m, n) => match self.machines.get_mut(m as usize) {
                Some(m) => m.disk_latency = n,
                None => return Ok(false),
            },
            Step::DiskBandwidth(m, n) => match self.machines.get_mut(m as usize) {
                // What is under way takes as long as it would have.
                Some(m) => m.disk_bandwidth = n,
                None => return Ok(false),
            },
            Step::Early(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                if !machine.next_request(p, t)?.is_some_and(|r| machine.is_nearly_over(p, t, &r)) {
                    return Ok(false);
                }
                machine.processes[p as usize].monitors.roused.insert(t);
            }
            Step::Wake(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                match machine.next_request(p, t)? {
                    Some(r @ (Request::Park(_) | Request::Woken { .. })) if machine.ways(p, t, &r) == 0 => {
                        machine.processes[p as usize].monitors.roused.insert(t);
                    }
                    _ => return Ok(false),
                }
            }
            Step::Shut(m, p, t) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                let listener = machine.next_request(p, t)?.and_then(|r| machine.closes_in_two(p, &r));
                let Some(listener) = listener else { return Ok(false) };
                machine.sockets.begins_to_close(listener);
            }
            Step::Partly(m, p, t, n) => {
                let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(false) };
                if !machine.does_half(p, t, n)? {
                    return Ok(false);
                }
                machine.count_step(p, t);
            }
            Step::Overlook(..) => return Ok(false), // [`World::step`] does it.
            Step::High(m, p, t) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.begins_high(t)));
            }
            Step::Element(m, p, t, n) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.takes_of_vector(t, n)));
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
                return Ok(process.is_some_and(|p| p.osr_enter(t)));
            }
            Step::InOrder(m, p, on) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.map(|p| p.in_order(on)).is_some());
            }
            Step::Intrinsic(m, p, which, way) => {
                let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
                return Ok(process.is_some_and(|p| p.intrinsic(which, way)));
            }
            Step::Power(m) => return Ok(self.power_fails(m)),
            Step::Signal(m, p, n) => {
                let m =
                    self.machines.get_mut(m as usize).filter(|m| m.rules().signals_can_be_sent && (1..32).contains(&n));
                return Ok(m.is_some_and(|m| m.send_signal(p, n as i32)));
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
            Step::Processors(m, n) => match self.machines.get_mut(m as usize).filter(|_| n > 0) {
                Some(m) => m.set_processors(n),
                None => return Ok(false),
            },
            Step::Refuse(m, n, p) => {
                return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.disk.fail_next_write(n, p)))
            }
            Step::Tear(m, n, p, from, to) => {
                let machine = self.machines.get_mut(m as usize).filter(|m| m.disk_may(&BackgroundOp::Page(n, p)));
                return Ok(machine.is_some_and(|m| m.disk.tear(n, p, from, to)));
            }
            Step::Rot(m, n, at, bit) => {
                return Ok(self.machines.get_mut(m as usize).is_some_and(|m| m.disk.rot(n, at as usize, bit)))
            }
            Step::NativeMemory(m, n) => match self.machines.get_mut(m as usize) {
                Some(m) => m.set_native_checks(crate::jvm::native_memory::NativeChecks::of_bits(n)),
                None => return Ok(false),
            },
            Step::OpenFiles(m, n) => match self.machines.get_mut(m as usize) {
                Some(m) => m.most_open = usize::try_from(n).unwrap_or(crate::os::MOST_OPEN),
                None => return Ok(false),
            },
            Step::DiskSpace(m, pages) => match self.machines.get_mut(m as usize) {
                Some(m) => m.disk.has_room(u64::try_from(pages).ok()),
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
        self.may_be_written()?;
        let mut file = BufWriter::new(File::create(path).map_err(|e| e.to_string())?);
        self.write(&mut file)?;
        file.flush().map_err(|e| e.to_string())
    }

    /// The same into whatever takes bytes.
    pub fn write(&self, to: impl Write) -> Result<(), String> {
        self.may_be_written()?;
        serde_json::to_writer(to, self).map_err(|e| e.to_string())
    }

    fn may_be_written(&self) -> Result<(), String> {
        if self.real.is_some() {
            return Err("a world that uses the real network, files, or clock can only be saved with its history".into());
        }
        Ok(())
    }

    pub fn load(path: &Path) -> Result<World, String> {
        let file = File::open(path).map_err(|e| e.to_string())?;
        serde_json::from_reader(BufReader::with_capacity(1 << 20, file))
            .map_err(|e| format!("this version cannot read world in {}: {e}", path.display()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// What a panic left half done isn't gone on with, though whoever drives the world caught it.
    #[test]
    fn a_world_whose_step_did_not_end_takes_no_other() {
        let mut w = World::default();
        assert!(!w.step(Step::Drain(0, 0, 0)).unwrap());
        assert!(!w.step(Step::Drain(0, 0, 0)).unwrap());
        w.begins_to_change().unwrap();
        assert!(w.step(Step::Drain(0, 0, 0)).unwrap_err().0.contains("internal error"));
    }
}
