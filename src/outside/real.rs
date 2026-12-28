//! What a machine has of the real world, and how it is waited for.

use super::children::Children;
use super::files::Files;
use super::network::Network;
use super::posix::{Event, Number, Posix};
use super::{Asks, Waited};
use crate::disk::Error;
use crate::drive::Who;
use crate::guest::{Answer, Bytes, Request, Stop};
use crate::net::ip::Ip;
use crate::os::clock::Clock;
use crate::os::system::System;
use crate::os::{flags, Machine, Open, Program, Thing};
use crate::world::World;
use std::collections::{BTreeMap, VecDeque};
use std::time::Duration;

/// How much may wait to be written.
pub(super) const WAITS: usize = 1 << 18;
/// How long the longest wait is before it is asked whether to go on.
const SLICE: Duration = Duration::from_millis(100);

/// Bytes on their way in from one place.
#[derive(Default)]
pub(super) struct Reader {
    owes: bool,
    pub(super) left: VecDeque<u8>,
    pub(super) end: Option<Option<Error>>,
}

impl Reader {
    /// Once all that came is taken, the next is read.
    pub(super) fn goes_on(&mut self, n: Number, os: &mut dyn Posix) {
        if self.left.is_empty() && std::mem::take(&mut self.owes) {
            os.goes_on(n);
        }
    }
}

pub(super) struct Real {
    pub(super) asks: Option<Asks>,
    asked: u64,
    /// Something has come since a wait began.
    came: bool,
    machine: u32,
    /// The system's clock when the machine's counter stood at the second.
    began: (u64, u64),
    os: Box<dyn Posix>,
    files: Files,
    network: Network,
    children: Children,
    typed: Option<(Number, Reader)>,
    /// Who waits for the answer with that number, and answers that wait for who asked.
    awaits: BTreeMap<Number, Who>,
    known: BTreeMap<Who, Answer>,
}

impl Real {
    pub(super) fn new(world: &mut World, m: u32, mut os: Box<dyn Posix>) -> Result<Real, String> {
        let machine = world.machines.get_mut(m as usize).ok_or("there is no such machine")?;
        let about = os.about();
        let here = if about.is_mac { System::Mac } else { System::Linux };
        if machine.system != here {
            return Err(format!(
                "the real world is that of this computer, {here:?}, and needs a JDK for it, not for {:?}",
                machine.system
            ));
        }
        let home = machine.disk.jdk.as_ref().map(|j| j.home().canonicalize().unwrap_or(j.home().into()));
        let home = home.map_or("/jdk".into(), |h| h.to_string_lossy().into_owned());
        machine.name = about.host;
        machine.pids.insert(0, about.process);
        machine.sockets.ip = about.ip.unwrap_or(machine.sockets.ip);
        machine.sockets.is_real = true;
        if about.ipv6 {
            machine.has_ipv6();
        }
        let [process] = &mut machine.processes[..] else { return Err("not a machine with one process".into()) };
        process.directory = about.directory.clone();
        if let Program::Jvm(jvm) = &mut process.program {
            (jvm.directory, jvm.environment) = (about.directory, about.environment);
            jvm.here = about.properties.into_iter().collect();
        }
        machine.counter.is_set = true;
        // What is written to the third goes elsewhere than what is written to the second.
        let errors = flags::READ_AND_WRITE | flags::ERRORS;
        let errors = machine.opened(Open { users: 1, flags: errors, ..Machine::console_opened() });
        let old = machine.processes[0].numbers.get_mut(2).and_then(|n| n.replace(errors));
        old.into_iter().for_each(|n| machine.closed(n));
        let from = machine.counter.cycles;
        let mut there = Machine::new("outside");
        there.sockets.ip = 192 << 24 | 2 << 8 | 1;
        there.sockets.ipv6 = true;
        let there = world.add(there);
        let now = os.clocks().0;
        let mut real = Real {
            asks: None,
            asked: now,
            came: false,
            machine: m,
            began: (now, from),
            os,
            files: Files::new(home.into_bytes()),
            network: Network::new(there),
            children: Children::default(),
            typed: None,
            awaits: BTreeMap::new(),
            known: BTreeMap::new(),
        };
        real.looks_at_the_clock(world);
        let machine = &mut world.machines[m as usize];
        machine.processes[0].since = machine.clocks.read(&machine.counter, Clock::Real);
        Ok(real)
    }

    /// Gives the system's.
    fn looks_at_the_clock(&mut self, world: &mut World) -> u64 {
        let (now, real) = self.os.clocks();
        let m = &mut world.machines[self.machine as usize];
        let gone = now.saturating_sub(self.began.0) as u128 * m.counter.hertz as u128 / 1_000_000_000;
        m.counter.cycles = m.counter.cycles.max(self.began.1.saturating_add(gone as u64));
        m.clocks.ahead = real - m.clocks.read(&m.counter, Clock::Monotonic);
        let (counter, clocks) = (m.counter.clone(), m.clocks.clone());
        let there = &mut world.machines[self.network.there as usize];
        (there.counter, there.clocks) = (counter, clocks);
        now
    }

    pub(super) fn answers(&mut self, world: &mut World, who: Who, r: &Request) -> Result<Option<Answer>, Stop> {
        let (m, p, t) = who;
        if let Some(a) = self.known.remove(&who) {
            return Ok(Some(a));
        }
        let os = &mut *self.os;
        let asked = match r {
            Request::Clock(_) | Request::Length(_) | Request::Sleep(_) | Request::Report(_) => {
                self.looks_at_the_clock(world);
                return Ok(None);
            }
            Request::Random(count) => return Ok(Some(as_answer(os.random(*count as usize).map(Answer::Bytes)))),
            Request::LookUp(name) => {
                let name = bytes_of(&world.machines[m as usize], (p, t), name);
                Some(os.looks_up(&String::from_utf8_lossy(&name)))
            }
            Request::NameOf(ip) if !Ip::Four(*ip).is_loopback() => Some(os.names(*ip)),
            _ => None,
        };
        if let Some(n) = asked {
            self.awaits.insert(n, who);
            world.machines[m as usize].awaits.insert((p, t));
            return Ok(Some(Answer::Asleep));
        }
        if let Some(a) = self.about_console(world, (p, t), r) {
            return Ok(Some(a));
        }
        let (os, machine) = (&mut *self.os, &mut world.machines[m as usize]);
        if let Some(a) = self.children.answers(machine, &self.files, os, (p, t), r)? {
            return Ok(Some(as_answer(a)));
        }
        if let Some(a) = self.files.answers(machine, os, (p, t), r)? {
            return Ok(Some(as_answer(a)));
        }
        Ok(self.network.answers(machine, os, (p, t), r)?.map(as_answer))
    }

    /// What is written to the console goes to where ours goes.
    fn about_console(&mut self, world: &mut World, (p, t): (u32, u32), r: &Request) -> Option<Answer> {
        let machine = &world.machines[self.machine as usize];
        let (Request::Write { fd, .. } | Request::Left { fd }) = r else { return None };
        let open = machine.processes[p as usize].number(*fd).map(|n| &machine.open[&n]);
        let open = open.filter(|o| o.thing == Thing::Console)?;
        let Request::Write { bytes, .. } = r else {
            self.listens_to_the_console();
            return None;
        };
        // The emulated console has it, too, for whoever asks.
        let done = self.os.prints(open.flags & flags::ERRORS != 0, &bytes_of(machine, (p, t), bytes));
        done.err().map(|e| Answer::Error(e.into()))
    }

    fn listens_to_the_console(&mut self) {
        if self.typed.is_none() {
            self.typed = Some((self.os.listens_to_input(), Reader::default()));
        }
    }

    pub(super) fn hears(&mut self, world: &mut World, arrives: bool) -> Result<bool, Stop> {
        while let Some(e) = self.os.next(Duration::ZERO) {
            self.takes(world, e);
        }
        self.moves(world, arrives)?;
        let now = self.looks_at_the_clock(world);
        if now - self.asked < SLICE.as_nanos() as u64 {
            return Ok(false);
        }
        self.asked = now;
        Ok(self.asks.as_mut().is_some_and(|asks| asks()))
    }

    fn takes(&mut self, world: &mut World, e: Event) {
        self.came = true;
        let (os, machine) = (&mut *self.os, &mut world.machines[self.machine as usize]);
        match e {
            Event::Known(n, all) => {
                self.is_known(world, n, Answer::Words(all.iter().map(|ip| *ip as i32 as i64).collect()));
            }
            Event::Named(n, name) => {
                let name = name.map(|n| Answer::Bytes(n.into_bytes()));
                self.is_known(world, n, name.unwrap_or(Answer::Error("ENOENT".into())));
            }
            Event::Exited(n, status) => self.children.exited(machine, n, status),
            Event::Bytes(n, bytes) => {
                if let Some(r) = self.reader(n) {
                    r.left.extend(bytes);
                    r.owes = true;
                }
            }
            Event::End(n, error) => {
                if let Some(r) = self.reader(n) {
                    r.end = Some(error);
                }
            }
            Event::Wrote(n, count) => {
                self.network.wrote(n, count);
                self.children.wrote(n, count);
            }
            Event::Broke(n) => {
                self.children.broke(machine, os, n);
                self.network.broke(world, n);
            }
            Event::Connected(n, at) => self.network.connected(world, self.machine, os, n, at),
            Event::Accepted(by, n, here, there) => self.network.accepted(os, by, n, (here, there)),
            Event::Datagram(n, from, bytes) => self.network.datagram(machine, n, from, bytes),
        }
    }

    fn is_known(&mut self, world: &mut World, n: Number, a: Answer) {
        if let Some(who) = self.awaits.remove(&n) {
            self.known.insert(who, a);
            world.machines[who.0 as usize].awaits.remove(&(who.1, who.2));
        }
    }

    fn reader(&mut self, n: Number) -> Option<&mut Reader> {
        let typed = self.typed.as_mut().filter(|t| t.0 == n).map(|t| &mut t.1);
        typed.or_else(|| self.network.reader(n)).or_else(|| self.children.reader(n))
    }

    /// All that can move between inside and outside does.
    fn moves(&mut self, world: &mut World, arrives: bool) -> Result<(), Stop> {
        if self.typed.is_none() && world.machines[self.machine as usize].reads_console()? {
            self.listens_to_the_console();
        }
        let (os, machine) = (&mut *self.os, &mut world.machines[self.machine as usize]);
        if let Some((n, r)) = &mut self.typed {
            machine.typed.extend(r.left.drain(..));
            // The next line is read when this one was.
            if machine.typed.is_empty() {
                r.goes_on(*n, os);
            }
            machine.typed_ends = r.end.is_some();
        }
        self.files.moves(machine, os);
        self.children.moves(machine, os);
        self.network.moves(world, self.machine, os, arrives)
    }

    pub(super) fn waits(&mut self, world: &mut World, last: u64, arrives: bool) -> Result<Waited, Stop> {
        self.came = false;
        let mut had = false;
        loop {
            if self.hears(world, arrives)? {
                return Ok(Waited::Interrupted);
            }
            // It may have come between two waits, and not in one.
            if had || self.came {
                return Ok(Waited::Goes);
            }
            let machine = &world.machines[self.machine as usize];
            let now = machine.counter.cycles;
            let next = machine.next_timer()?;
            let lives = (0..).zip(&machine.processes).any(|(n, p)| p.ended.is_none() && !self.children.has(n));
            let typed = self.typed.as_ref().is_some_and(|t| t.1.end.is_none());
            let can_come = match lives {
                true => typed || !machine.awaits.is_empty() || self.network.can_come() || self.children.can_come(),
                false => self.network.has_unsent(world, self.machine) || self.children.has_unsent(),
            };
            let next = next.filter(|_| lives);
            if !can_come && next.is_none() || now >= last {
                return Ok(Waited::Rests);
            }
            let cycles = next.map_or(last - now, |n| n.min(last - now));
            let time = (cycles as u128 * 1_000_000_000).div_ceil(machine.counter.hertz as u128);
            let time = Duration::from_nanos(u64::try_from(time).unwrap_or(u64::MAX));
            match self.os.next(time.min(SLICE)) {
                Some(e) => self.takes(world, e),
                None if time > SLICE => continue,
                None => {}
            }
            had = true;
        }
    }
}

fn as_answer(done: Result<Answer, Error>) -> Answer {
    done.unwrap_or_else(|e| Answer::Error(e.into()))
}

/// The bytes that a call gives.
pub(super) fn bytes_of(machine: &Machine, (p, t): (u32, u32), b: &Bytes) -> Vec<u8> {
    machine.processes[p as usize].bytes(t, b)
}
