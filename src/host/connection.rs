//! A machine's connection to the host, and how the host is waited for.

use super::children::Children;
use super::files::Files;
use super::network::Network;
use super::posix::{Event, Failed, Number, Posix};
use super::recording::{Log, Tape};
use super::Waited;
use crate::disk::system::System;
use crate::disk::Error;
use crate::drive::Asks;
use crate::drive::Who;
use crate::guest::{stop, Answer, Bytes, Request, Stop};
use crate::os::{flags, Machine, Open, Program, Thing};
use crate::world::World;
use determino_base::clock::Clock;
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, VecDeque};
use std::time::Duration;

/// How much may wait to be written.
pub(super) const WAITS: usize = 1 << 18;
/// How long the longest wait is before it is asked whether to go on.
const SLICE: Duration = Duration::from_millis(100);

/// Bytes on their way in from one place.
#[derive(Clone, Default, Serialize, Deserialize)]
pub(super) struct Reader {
    owes: bool,
    pub(super) left: VecDeque<u8>,
    pub(super) end: Option<Option<Failed>>,
}

impl Reader {
    /// Once all that came is taken, the next is read.
    pub(super) fn goes_on(&mut self, n: Number, os: &mut dyn Posix) {
        if self.left.is_empty() && std::mem::take(&mut self.owes) {
            os.goes_on(n);
        }
    }
}

/// What is on this side is plain data. So a world whose host is only told again can be copied and written down.
#[derive(Serialize, Deserialize)]
pub(crate) struct Host {
    #[serde(skip)]
    pub(super) asks: Option<Asks>,
    asked: u64,
    /// Something has come since a wait began.
    came: bool,
    machine: u32,
    /// The system's clock when the machine's counter stood at the second.
    began: (u64, u64),
    #[serde(with = "place")]
    os: Tape,
    files: Files,
    network: Network,
    children: Children,
    typed: Option<(Number, Reader)>,
    /// Who waits for the answer with that number, and answers that wait for who asked.
    awaits: BTreeMap<Number, Who>,
    #[serde(with = "crate::memory::pairs")]
    known: BTreeMap<Who, Answer>,
    /// The number of the question for this computer's own name, and the answer. It is asked once: a list of the interfaces needs
    /// it for each, and a Mac can take half a minute for a name that no server has.
    own_name: (Option<Number>, Option<Answer>),
}

/// Of the system only the place in its log is written down.
mod place {
    use super::Tape;
    use serde::{Deserialize, Deserializer, Serializer};

    pub fn serialize<S: Serializer>(os: &Tape, s: S) -> Result<S::Ok, S::Error> {
        s.serialize_u64(os.place() as u64)
    }

    pub fn deserialize<'d, D: Deserializer<'d>>(d: D) -> Result<Tape, D::Error> {
        u64::deserialize(d).map(|at| Tape::at(at as usize))
    }
}

impl Host {
    pub(super) fn new(world: &mut World, m: u32, os: Box<dyn Posix>) -> Result<Host, String> {
        let mut os = Tape::of(os);
        let machine = world.machines.get_mut(m as usize).ok_or("there is no such machine")?;
        let about = os.about();
        let here = if about.is_mac { System::Mac } else { System::Linux };
        if machine.system != here {
            return Err(format!(
                "host passthrough needs a JDK for the host's system, {here:?}, not for {:?}",
                machine.system
            ));
        }
        let home = machine.disk.jdk.as_ref().map(|j| j.home().canonicalize().unwrap_or(j.home().into()));
        let home = home.map_or("/jdk".into(), |h| h.to_string_lossy().into_owned());
        machine.name = about.host;
        machine.pids.insert(0, about.process);
        machine.sockets.ip = about.ip.unwrap_or(machine.sockets.ip);
        machine.sockets.uses_host = true;
        if about.ipv6 {
            machine.set_ipv6();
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
        let mut there = Machine::new("external");
        there.sockets.ip = 192 << 24 | 2 << 8 | 1;
        there.sockets.ipv6 = true;
        let there = world.add(there);
        let now = os.clocks().0;
        let mut host = Host {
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
            own_name: (None, None),
        };
        host.looks_at_the_clock(world);
        let machine = &mut world.machines[m as usize];
        machine.processes[0].since = machine.clocks.read(&machine.counter, Clock::Real);
        Ok(host)
    }

    /// The same, where what comes from now on is told again. None: it isn't written down.
    pub(crate) fn again(&self) -> Option<Host> {
        Some(Host {
            asks: None,
            os: self.os.again()?,
            files: self.files.clone(),
            network: self.network.clone(),
            children: self.children.clone(),
            typed: self.typed.clone(),
            awaits: self.awaits.clone(),
            known: self.known.clone(),
            own_name: self.own_name.clone(),
            ..*self
        })
    }

    pub(super) fn is_live(&self) -> bool {
        self.os.is_live()
    }

    pub(super) fn records(&mut self) {
        self.os.records();
    }

    pub(super) fn place(&self) -> usize {
        self.os.place()
    }

    pub(super) fn tells_until(&mut self, place: Option<usize>) {
        self.os.tells_until(place);
    }

    pub(super) fn is_before_that(&self) -> bool {
        self.os.is_before_that()
    }

    pub(super) fn log(&self) -> Option<&Log> {
        self.os.log()
    }

    pub(super) fn has(&mut self, log: &Log) {
        self.os.has(log);
    }

    fn looks_at_the_clock(&mut self, world: &mut World) {
        let clocks = self.os.clocks();
        self.has_the_time(world, clocks);
    }

    fn has_the_time(&mut self, world: &mut World, (now, real): (u64, i64)) {
        let m = &mut world.machines[self.machine as usize];
        let gone = now.saturating_sub(self.began.0) as u128 * m.counter.hertz as u128 / 1_000_000_000;
        m.counter.cycles = m.counter.cycles.max(self.began.1.saturating_add(gone as u64));
        m.clocks.ahead = real - m.clocks.read(&m.counter, Clock::Monotonic);
        let (counter, clocks) = (m.counter.clone(), m.clocks.clone());
        let there = &mut world.machines[self.network.there as usize];
        (there.counter, there.clocks) = (counter, clocks);
    }

    pub(super) fn has_answered(&self, who: Who) -> bool {
        self.known.contains_key(&who)
    }

    /// None: the emulated kernel has the answer.
    pub(super) fn answers(&mut self, world: &mut World, who: Who, r: &Request) -> Result<Option<Answer>, Stop> {
        let answer = self.asks_for(world, who, r)?;
        self.is_as_told().map(|()| answer)
    }

    fn is_as_told(&mut self) -> Result<(), Stop> {
        self.os.wrong().map_or(Ok(()), stop)
    }

    fn asks_for(&mut self, world: &mut World, who: Who, r: &Request) -> Result<Option<Answer>, Stop> {
        let (m, p, t) = who;
        if let Some(a) = self.known.remove(&who) {
            return Ok(Some(a));
        }
        let os = &mut self.os;
        let asked = match r {
            Request::Clock(_) | Request::Length(_) | Request::Sleep(_) | Request::Report(_) => {
                self.looks_at_the_clock(world);
                return Ok(None);
            }
            Request::Random(count) => return Ok(Some(as_answer(os.random(*count as usize).map(Answer::Bytes)))),
            Request::LookUp(name) => {
                let name = bytes_of(&world.machines[m as usize], (p, t), name);
                let is_own = name == world.machines[m as usize].name.as_bytes();
                match self.looks_up(&String::from_utf8_lossy(&name), is_own) {
                    Ok(n) => Some(n),
                    Err(known) => return Ok(Some(known)),
                }
            }
            Request::LockPart { fd, from, count, shared, waits: true } => {
                match self.files.number(&world.machines[m as usize], p, *fd) {
                    Some(n) => match os.locks(n, *from, *count, Some(*shared)) {
                        Ok(false) => Some(os.waits_to_lock(n, *from, *count, *shared)),
                        done => return Ok(Some(as_answer(done.map(|_| Answer::Word(1))))),
                    },
                    None => None,
                }
            }
            Request::NameOf(Ip::Four(ip)) if !Ip::Four(*ip).is_loopback() => Some(os.names(*ip)),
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
        let (os, machine) = (&mut self.os, &mut world.machines[m as usize]);
        if let Some(a) = self.children.answers(machine, &self.files, os, (p, t), r)? {
            return Ok(Some(as_answer(a)));
        }
        if let Some(a) = self.files.answers(machine, os, (p, t), r)? {
            return Ok(Some(as_answer(a)));
        }
        Ok(self.network.answers(machine, os, (p, t), r)?.map(as_answer))
    }

    /// The number of the question. Err: the answer, which was here.
    pub(super) fn looks_up(&mut self, name: &str, is_own: bool) -> Result<Number, Answer> {
        if let Some(a) = self.own_name.1.clone().filter(|_| is_own) {
            return Err(a);
        }
        let n = self.os.looks_up(name);
        if is_own {
            self.own_name.0 = Some(n);
        }
        Ok(n)
    }

    /// What is written to the console goes to where ours goes.
    fn about_console(&mut self, world: &mut World, (p, t): (u32, u32), r: &Request) -> Option<Answer> {
        let machine = &world.machines[self.machine as usize];
        let (Request::Write { fd, .. } | Request::Left { fd, .. }) = r else { return None };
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

    /// Whatever has come by now, after so many steps, has its effect. True: the run is to end.
    pub(super) fn hears(&mut self, world: &mut World, step: u64, arrives: bool) -> Result<bool, Stop> {
        Ok(self.hears_once(world, step, arrives)? == Some(true))
    }

    /// None: there is nothing more in the recording.
    fn hears_once(&mut self, world: &mut World, step: u64, arrives: bool) -> Result<Option<bool>, Stop> {
        let Some(c) = self.os.came(step, arrives) else { return Ok(None) };
        self.came |= !c.events.is_empty();
        c.events.into_iter().for_each(|e| self.takes(world, e));
        self.moves(world, c.arrives)?;
        self.has_the_time(world, c.clocks);
        self.is_as_told()?;
        let now = c.clocks.0;
        if now - self.asked < SLICE.as_nanos() as u64 {
            return Ok(Some(false));
        }
        self.asked = now;
        Ok(Some(self.asks.as_mut().is_some_and(|asks| asks())))
    }

    fn takes(&mut self, world: &mut World, e: Event) {
        let (os, machine) = (&mut self.os, &mut world.machines[self.machine as usize]);
        match e {
            Event::Known(n, all) => {
                self.is_known(world, n, Answer::Addresses(all.into_iter().map(Ip::Four).collect()));
            }
            Event::Named(n, name) => {
                let name = name.map(|n| Answer::Bytes(n.into_bytes()));
                self.is_known(world, n, name.unwrap_or(Answer::Error("ENOENT".into())));
            }
            Event::Locked(n, done) => {
                self.is_known(world, n, as_answer(done.map(|()| Answer::Word(1)).map_err(|e| e.0)));
            }
            Event::Changed(n, all) => self.files.changed(machine, n, all),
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
            Event::Connected(n, at) => self.network.connected(world, self.machine, os, n, at.map_err(|e| e.0)),
            Event::Accepted(by, n, here, there) => self.network.accepted(os, by, n, (here, there)),
            Event::Datagram(n, from, bytes) => self.network.datagram(machine, n, from, bytes),
        }
    }

    fn is_known(&mut self, world: &mut World, n: Number, a: Answer) {
        if self.own_name.0 == Some(n) {
            self.own_name = (None, Some(a.clone()));
        }
        if let Some(who) = self.awaits.remove(&n) {
            self.known.insert(who, a);
            world.machines[who.0 as usize].awaits.remove(&(who.1, who.2));
        }
    }

    fn reader(&mut self, n: Number) -> Option<&mut Reader> {
        let typed = self.typed.as_mut().filter(|t| t.0 == n).map(|t| &mut t.1);
        typed.or_else(|| self.network.reader(n)).or_else(|| self.children.reader(n))
    }

    /// All that can move between the program and the host does.
    fn moves(&mut self, world: &mut World, arrives: bool) -> Result<(), Stop> {
        if self.typed.is_none() && world.machines[self.machine as usize].reads_console()? {
            self.listens_to_the_console();
        }
        let (os, machine) = (&mut self.os, &mut world.machines[self.machine as usize]);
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

    pub(super) fn waits(&mut self, world: &mut World, step: u64, last: u64, arrives: bool) -> Result<Waited, Stop> {
        self.came = false;
        let mut had = false;
        // The first time that a thread waits for. The clock may go past it while it is read, or in a wait that takes longer
        // than it should: the thread goes on then, and `next_timer` doesn't have it any more.
        let machine = &world.machines[self.machine as usize];
        let due = machine.next_timer()?.map(|n| machine.counter.cycles.saturating_add(n));
        loop {
            match self.hears_once(world, step, arrives)? {
                Some(true) => return Ok(Waited::Interrupted),
                Some(false) => {}
                None => return Ok(Waited::Rests),
            }
            // It may have come between two waits, and not in one.
            let machine = &world.machines[self.machine as usize];
            let now = machine.counter.cycles;
            if had || self.came || due.is_some_and(|due| now >= due) {
                return Ok(Waited::Goes);
            }
            let next = machine.next_timer()?;
            let lives = (0..).zip(&machine.processes).any(|(n, p)| p.ended.is_none() && !self.children.has(n));
            let typed = self.typed.as_ref().is_some_and(|t| t.1.end.is_none());
            let can_come = match lives {
                true => {
                    typed
                        || !machine.awaits.is_empty()
                        || self.network.can_come()
                        || self.children.can_come()
                        || self.files.can_come()
                }
                false => self.network.has_unsent(world, self.machine) || self.children.has_unsent(),
            };
            let next = next.filter(|_| lives);
            if !can_come && next.is_none() || now >= last {
                return Ok(Waited::Rests);
            }
            let cycles = next.map_or(last - now, |n| n.min(last - now));
            let time = (cycles as u128 * 1_000_000_000).div_ceil(machine.counter.hertz as u128);
            let time = Duration::from_nanos(u64::try_from(time).unwrap_or(u64::MAX));
            self.os.waits(time.min(SLICE));
            // After a part of a long time it is asked again whether to go on.
            had = time <= SLICE;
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
