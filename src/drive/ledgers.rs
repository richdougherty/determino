//! What is noted beside a world while it is observed: who stored each value last, and where each object was made.
//!
//! The ledgers are no part of what a world is: two worlds that differ only in them are equal, and a world that is
//! written down has none. A copy of a world has a copy of them, so going back to an earlier world goes back to its
//! ledgers. A world that isn't observed pays one test for each step, and nothing in a thread's own steps.

use super::point::Places;
use super::Who;
use crate::guest::{NetCall, Request, Stop};
use crate::jvm::Jvm;
use crate::net::sockets::{Address, Kind};
use crate::os::fast_path::{IsOne, Stretch};
use crate::os::{Body, Process, Thing};
use crate::step::Carried;
use crate::world::{Step, World};
use std::collections::BTreeMap;
use std::sync::Arc;

/// A step of a thread: who, the how-manieth step of the world, and the method and instruction it stood at.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Origin {
    pub who: Who,
    pub step: u64,
    pub place: Option<(u32, u32)>,
    /// Its Thread object then, or 0: a thread that ends the JVM or carries virtual threads has others later.
    pub thread: i64,
}

/// Who stored a value or made an object.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum By {
    Step(Origin),
    /// Whoever drives the world, with [`World::change`] or its like, after so many steps of the world.
    Hand(u64),
}

impl By {
    /// The step of a thread that it was.
    pub fn origin(self) -> Option<Origin> {
        match self {
            By::Step(o) => Some(o),
            By::Hand(_) => None,
        }
    }

    /// How many steps the world had done then.
    pub fn step(self) -> u64 {
        match self {
            By::Step(o) => o.step,
            By::Hand(n) => n,
        }
    }
}

/// A value that was put into memory by hand, or an object that was made so.
#[derive(Clone, PartialEq, Eq, Debug, serde::Serialize, serde::Deserialize)]
pub struct ByHand {
    pub(super) of: (u32, u32),
    pub(super) at: u64,
    pub(super) is_object: bool,
    pub(super) steps: u64,
}

/// A place in a process's memory: machine, process, address.
pub(super) type Place = ((u32, u32), u64);

#[derive(Clone, PartialEq, Eq, Debug, Default)]
pub struct Ledgers {
    /// By the address that was stored to.
    origins: Layers,
    /// By the object's address.
    births: Layers,
    /// Names that whoever drives gave to objects.
    tags: BTreeMap<Place, String>,
    /// What threads read from and wrote to connections, in the order of the steps: whole parts that copies share,
    /// and the newest.
    traffic: (Vec<Arc<Vec<Traffic>>>, Vec<Traffic>),
    /// The number that the kernel answered the last request with, if it was one: how many bytes a write took. Or its error.
    pub(crate) answered: Option<Result<i64, String>>,
}

/// Bytes that a thread read from a socket or wrote to it, in one step.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Traffic {
    pub origin: Origin,
    /// The socket's own address, and the other end's.
    pub local: Address,
    pub remote: Option<Address>,
    /// Written, or else read.
    pub sent: bool,
    pub bytes: Vec<u8>,
    /// They were one datagram, and no part of a connection.
    pub datagram: bool,
    /// The system took none of them, and gave this error.
    pub refused: Option<String>,
}

/// A read or a write of a socket that a step is about to do.
struct Io {
    open: u32,
    sent: bool,
    /// What it wants to write, or what has arrived and it may read.
    bytes: Vec<u8>,
    /// How much of the write an earlier step of the same call did.
    done: usize,
    /// Where the thread stands in the innermost method that isn't the JDK's own: the program's read or write.
    place: Option<(u32, u32)>,
    /// Of a datagram: how many waited before it, and the other end.
    datagram: Option<(usize, Option<Address>)>,
}

/// So many entries of traffic become a part that copies share.
const PART: usize = 256;

/// A map that is cheap to copy however much it holds: a world is copied before each move of a debugger. What was noted
/// longer ago lies in layers that copies share; only the newest entries are copied.
#[derive(Clone, PartialEq, Eq, Debug, Default)]
struct Layers {
    /// The oldest first, and each more than twice as large as the next, so that there are few, and that copies made one after
    /// the other share the large ones. A later one's entry stands for an earlier one's of the same place.
    old: Vec<Arc<BTreeMap<Place, By>>>,
    new: BTreeMap<Place, By>,
}

/// So many new entries become a layer.
const LAYER: usize = 4096;
/// With fewer entries nobody looks for those of objects that have gone.
const ENTRIES: usize = 1 << 18;

impl Layers {
    fn note(&mut self, all: impl Iterator<Item = (Place, By)>) {
        self.new.extend(all);
        if self.new.len() < LAYER {
            return;
        }
        let mut layer = Arc::new(std::mem::take(&mut self.new));
        while let Some(older) = self.old.pop_if(|older| older.len() <= 2 * layer.len()) {
            let mut one = Arc::unwrap_or_clone(older);
            one.extend(layer.iter().map(|(k, v)| (*k, *v)));
            layer = Arc::new(one);
        }
        self.old.push(layer);
    }

    fn len(&self) -> usize {
        self.old.iter().map(|l| l.len()).sum::<usize>() + self.new.len()
    }

    /// What is left is one layer, and the newest.
    fn forgets(&mut self, went: impl Fn(&Place) -> bool) {
        if self.old.iter().any(|l| l.keys().any(&went)) {
            let mut left = BTreeMap::new();
            for layer in self.old.drain(..) {
                left.extend(layer.iter().filter(|(at, _)| !went(at)).map(|(k, v)| (*k, *v)));
            }
            self.old.extend((!left.is_empty()).then(|| Arc::new(left)));
        }
        self.new.retain(|at, _| !went(at));
    }

    /// The newest entry from the one place to the other, and of those of one step the last place's.
    fn last_in(&self, from: Place, to: Place) -> Option<By> {
        let layers = self.old.iter().map(|l| &**l).chain([&self.new]);
        // Of the same place the newest layer's counts.
        let found = (0..).zip(layers).flat_map(|(n, l)| l.range(from..=to).map(move |(k, v)| (v.step(), *k, n, *v)));
        found.max_by_key(|(step, k, n, _)| (*step, *k, *n)).map(|f| f.3)
    }
}

impl Ledgers {
    pub(crate) fn notes_change(&mut self, c: &ByHand) {
        let layers = if c.is_object { &mut self.births } else { &mut self.origins };
        layers.note([((c.of, c.at), By::Hand(c.steps))].into_iter());
    }

    /// Of the objects at such addresses, or of all addresses of a process.
    pub(super) fn forgets(&mut self, went: impl Fn(&Place) -> bool + Copy) {
        self.origins.forgets(went);
        self.births.forgets(went);
        self.tags.retain(|at, _| !went(at));
    }

    /// After a collection: what is noted of the objects that it let go of is dropped, as nobody can ask for them any more.
    /// Otherwise a run would keep something of each object that it ever made, until it uses their addresses again.
    pub(super) fn sweeps(&mut self, went: impl Fn(&Place) -> bool + Copy) {
        if self.origins.len() + self.births.len() >= ENTRIES {
            self.forgets(went);
        }
    }
}

/// What a step is about to do, as far as the ledgers want it.
pub(crate) struct Seen {
    who: Who,
    place: Option<(u32, u32)>,
    thread: i64,
    /// Address, size, and whether it is an access of the thread's own code.
    stores: Vec<(u64, u64, bool)>,
    objects: usize,
    io: Option<Io>,
}

/// Of a store of many bytes, so many are noted.
const MOST: u64 = 1 << 16;

impl World {
    /// From now on each step is noted in the ledgers, or none is and they are dropped. An observed world takes the
    /// same steps as one that isn't, more slowly: its threads go one step at a time.
    pub fn observe(&mut self, on: bool) {
        match on {
            true if self.runtime.notes.ledgers.is_none() => self.runtime.notes.ledgers = Some(Box::default()),
            true => {}
            false => self.runtime.notes.ledgers = None,
        }
    }

    pub fn is_observed(&self) -> bool {
        self.runtime.notes.ledgers.is_some()
    }

    /// Notes that no step stored this, or made this object: now, and whenever the history is done again.
    pub(super) fn is_changed(&mut self, of: (u32, u32), at: u64, is_object: bool) {
        let c = ByHand { of, at, is_object, steps: self.runtime.steps };
        self.notes_change(&c);
        Arc::make_mut(&mut self.runtime.changed).push(c);
    }

    /// Who last stored to the value at this address, if it was observed.
    pub fn origin(&self, of: (u32, u32), address: u64) -> Option<By> {
        let from = self.process_of(of).map_or(address, |p| p.value(address).1);
        let ledgers = self.runtime.notes.ledgers.as_ref()?;
        ledgers.origins.last_in((of, from), (of, address.max(from)))
    }

    /// Who made the object at this address, if it was observed.
    pub fn birth(&self, of: (u32, u32), object: u64) -> Option<By> {
        self.runtime.notes.ledgers.as_ref()?.births.last_in((of, object), (of, object))
    }

    /// A name for an object, which [`World::tags`] lists; an empty one takes it away.
    pub fn tag(&mut self, of: (u32, u32), object: u64, name: &str) {
        let ledgers = self.runtime.notes.ledgers.get_or_insert_with(Box::default);
        match name.is_empty() {
            true => ledgers.tags.remove(&(of, object)),
            false => ledgers.tags.insert((of, object), name.into()),
        };
    }

    /// The names given, by machine, process and address.
    pub fn tags(&self) -> Vec<((u32, u32), u64, String)> {
        let tags = self.runtime.notes.ledgers.iter().flat_map(|l| &l.tags);
        tags.map(|((of, at), name)| (*of, *at, name.clone())).collect()
    }

    /// The name of the thread that did the step.
    pub fn name_then(&self, o: Origin) -> Option<String> {
        let process = self.process_of((o.who.0, o.who.1));
        let name = process.and_then(|p| p.thread_object_name(o.thread)).or_else(|| self.thread_name(o.who));
        // A process that a script plays goes by the name that the script gave it.
        let machine = self.machines.get(o.who.0 as usize);
        let played = || machine.filter(|m| m.scripted(o.who.1).is_some())?.command(o.who.1).into_iter().next();
        name.or_else(played)
    }

    /// Where in the code it was, as `shop.Till.pay:15`.
    pub fn place_then(&self, o: Origin) -> Option<String> {
        self.process_of((o.who.0, o.who.1)).zip(o.place).and_then(|(p, at)| p.place_shown(at))
    }

    /// As `0/0/1 "other" at shop.Till.pay:15, step 350102`.
    pub fn origin_shown(&self, o: Origin) -> String {
        let name = self.name_then(o).map_or(String::new(), |n| format!(" \"{n}\""));
        let place = self.place_then(o).map(|p| format!(" at {p}"));
        format!("{}/{}/{}{name}{}, step {}", o.who.0, o.who.1, o.who.2, place.unwrap_or_default(), o.step)
    }

    /// The same, or `the debugger or a script, after step 350102`.
    pub fn by_shown(&self, by: By) -> String {
        match by {
            By::Step(o) => self.origin_shown(o),
            By::Hand(steps) => format!("the debugger or a script, after step {steps}"),
        }
    }

    /// Before a step, if the world is observed: what it will store, and how many objects there are.
    pub(crate) fn sees(&self, s: Step) -> Option<Seen> {
        let (Step::Thread(m, p, t)
        | Step::Older(m, p, t, _)
        | Step::Later(m, p, t)
        | Step::Short(m, p, t, _)
        | Step::Refused(m, p, t, _)) = s
        else {
            return None;
        };
        let machine = self.machines.get(m as usize)?;
        let process = machine.processes.get(p as usize)?;
        let stores = match machine.next_request(p, t).ok()?? {
            Request::Store { at, size, .. } => vec![(at, size as u64, true)],
            Request::Swap(s) => vec![(s.at, s.size as u64, true)],
            Request::Fill { at, bytes } | Request::Put { at, bytes } => vec![(at, bytes.len() as u64, false)],
            _ => vec![],
        };
        let thread = process.thread_object(t);
        let io = self.sees_io((m, p, t));
        Some(Seen { who: (m, p, t), place: process.accesses_in(t), thread, stores, objects: objects(process), io })
    }

    /// The read or write of a socket that the thread's next step is, if it is one.
    fn sees_io(&self, (m, p, t): Who) -> Option<Io> {
        let machine = self.machines.get(m as usize)?;
        let process = machine.processes.get(p as usize)?;
        let (fd, written) = match machine.next_request(p, t).ok()?? {
            Request::Read { fd, .. } | Request::Scatter { fd, .. } => (fd, None),
            Request::Write { fd, bytes, .. } => (fd, Some((None, bytes))),
            Request::Net { fd, call: NetCall::Send { to, bytes, .. } } => (fd, Some((to, bytes))),
            Request::Net { fd, call: NetCall::Receive { peeks: false, .. } } => (fd, None),
            _ => return None,
        };
        let open = process.number(fd)?;
        let Thing::Socket(s) = &machine.open.get(&open)?.thing else { return None };
        let socket = machine.sockets.sockets.get(s).filter(|s| s.kind != Kind::Path)?;
        let done = process.calls.get(&t).map_or(0, |c| c.done as usize);
        let place = process.stands_in_own(t);
        let is_datagram = socket.kind == Kind::Datagram;
        Some(match written {
            Some((to, bytes)) => {
                let to = to.map(|to| process.bytes(t, &to)).and_then(|to| machine.address_in(&to)).or(socket.remote);
                let datagram = is_datagram.then_some((0, to));
                Io { open, sent: true, bytes: process.bytes(t, &bytes), done, place, datagram }
            }
            None if is_datagram => {
                let (from, bytes) = socket.datagrams.front()?.clone();
                let datagram = Some((socket.datagrams.len(), Some(from)));
                Io { open, sent: false, bytes, done: 0, place, datagram }
            }
            None => {
                let bytes = socket.arrived.iter().copied().collect();
                Io { open, sent: false, bytes, done: 0, place, datagram: None }
            }
        })
    }

    /// What a read or a write of a socket did, noted after it.
    fn notes_io(&mut self, io: Io, origin: Origin) {
        let (m, p, t) = origin.who;
        let machine = &self.machines[m as usize];
        let Some(Thing::Socket(s)) = machine.open.get(&io.open).map(|o| &o.thing) else { return };
        let Some(socket) = machine.sockets.sockets.get(s) else { return };
        let answered = self.runtime.notes.ledgers.as_ref().and_then(|l| l.answered.clone());
        let (answered, error) = match answered {
            Some(Ok(n)) => (Some(n), None),
            Some(Err(e)) => (None, Some(e)),
            None => (None, None),
        };
        let refused = error.filter(|_| io.sent);
        let bytes = if refused.is_some() {
            io.bytes.get(io.done..).unwrap_or_default().to_vec()
        } else if let Some((before, _)) = io.datagram {
            // One without a byte is a datagram, too.
            let through = if io.sent { answered.is_some() } else { socket.datagrams.len() < before };
            if !through {
                return;
            }
            io.bytes
        } else if io.sent {
            // A write that sleeps with a part of it in has done that part; one that is through says how much in all.
            let asleep = machine.processes.get(p as usize).and_then(|p| p.calls.get(&t)).map(|c| c.done as usize);
            let through = asleep.or(answered.filter(|n| *n > 0).map(|n| n as usize)).unwrap_or(io.done);
            io.bytes.get(io.done..through.min(io.bytes.len())).unwrap_or_default().to_vec()
        } else {
            io.bytes[..io.bytes.len().saturating_sub(socket.arrived.len())].to_vec()
        };
        if bytes.is_empty() && io.datagram.is_none() {
            return;
        }
        let (local, remote) = (socket.local, io.datagram.map_or(socket.remote, |d| d.1));
        let origin = Origin { place: io.place.or(origin.place), ..origin };
        let Some(ledgers) = &mut self.runtime.notes.ledgers else { return };
        let datagram = io.datagram.is_some();
        ledgers.traffic.1.push(Traffic { origin, local, remote, sent: io.sent, bytes, datagram, refused });
        if ledgers.traffic.1.len() >= PART {
            let part = std::mem::take(&mut ledgers.traffic.1);
            ledgers.traffic.0.push(Arc::new(part));
        }
    }

    /// What threads read from connections and wrote to them while the world was observed, the oldest first.
    pub fn traffic(&self) -> Vec<&Traffic> {
        self.all_traffic().into_iter().filter(|t| !t.datagram && t.refused.is_none()).collect()
    }

    /// The same with datagrams, and with what the system refused to take.
    pub fn all_traffic(&self) -> Vec<&Traffic> {
        let Some(ledgers) = &self.runtime.notes.ledgers else { return vec![] };
        ledgers.traffic.0.iter().flat_map(|part| part.iter()).chain(&ledgers.traffic.1).collect()
    }

    /// Many steps of one thread in one go, as [`Machine::stretch`] does them, counted and, in an observed world, noted
    /// as the same steps one by one are.
    ///
    /// [`Machine::stretch`]: crate::os::Machine::stretch
    pub(crate) fn stretch(&mut self, (m, p, t): Who, of: Stretch) -> Result<u64, Stop> {
        // A call can begin with any step.
        if self.counts_calls() {
            return Ok(0);
        }
        let has_signals = self.logs_signals();
        self.begins_to_change()?;
        let went = self.stretches((m, p, t), of, has_signals);
        self.runtime.is_midway = false;
        went
    }

    fn stretches(&mut self, (m, p, t): Who, of: Stretch, has_signals: bool) -> Result<u64, Stop> {
        let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(0) };
        let mut noted = vec![];
        let Stretch { most, memory, room, defines, through, before, .. } = of;
        // An access that is logged, or that can race, is a step of its own. Between them no step makes a race.
        let log = &mut self.runtime.notes.accesses;
        let logged = log.as_mut().and_then(|l| l.places.take());
        let is_free = log.is_none() || logged.is_some();
        let looks = self.runtime.notes.stale.is_some() || self.runtime.notes.races.is_some() || has_signals;
        let memory = memory && is_free && !looks;
        let notes = self.runtime.notes.ledgers.is_some().then_some(&mut noted);
        let through = &mut |j: &Jvm, method: u32| through(j, method);
        let went = match logged {
            None => machine.stretch(p, t, Stretch { most, memory, room, defines, through, before, notes }),
            Some(logged) => {
                let logged = Places::again(logged);
                let is_one =
                    |j: &Jvm, at: u64| before.is_some_and(|is_one| is_one(j, at)) || logged.may_have(j, (m, p), at);
                let before = Some(&is_one as &IsOne);
                let went = machine.stretch(p, t, Stretch { most, memory, room, defines, through, before, notes });
                self.runtime.notes.accesses.as_mut().expect("a log").places = Some(logged.kept());
                went
            }
        }?;
        let earlier = self.runtime.steps;
        self.runtime.steps += went;
        let objects = self.machines[m as usize].processes.get(p as usize).and_then(|p| p.jvm()).map(|j| &j.objects);
        let Some(ledgers) = &mut self.runtime.notes.ledgers else { return Ok(went) };
        for n in noted {
            let origin = Origin { who: (m, p, t), step: earlier + n.step, place: n.place, thread: n.thread };
            ledgers.origins.note(n.stored.into_iter().map(|at| (((m, p), at), By::Step(origin))));
            let made = objects.into_iter().flat_map(|all| all.range(n.made.0, n.made.1));
            ledgers.births.note(made.map(|(_, o)| (((m, p), o.at), By::Step(origin))));
        }
        Ok(went)
    }

    /// After the step was done.
    pub(crate) fn notes(&mut self, seen: Seen, done: Carried) {
        let of = (seen.who.0, seen.who.1);
        let origin = Origin { who: seen.who, step: self.runtime.steps, place: seen.place, thread: seen.thread };
        if let Some(io) = seen.io {
            self.notes_io(io, origin);
        }
        let Some(process) = self.machines.get(of.0 as usize).and_then(|m| m.processes.get(of.1 as usize)) else {
            return;
        };
        let mut stored = vec![];
        for (at, size, is_access) in seen.stores {
            // A compare-and-swap that failed has stored nothing, and on POWER only a barrier may have gone out.
            if is_access && matches!(done, Carried::Nothing | Carried::NoStore) {
                continue;
            }
            match size {
                0..=8 => stored.push(at),
                _ => stored.extend((at / 8 * 8..(at + size.min(MOST)).next_multiple_of(8)).step_by(8)),
            }
        }
        let made: Vec<u64> = match process.jvm() {
            Some(j) => j.objects.range(seen.objects, usize::MAX).map(|(_, o)| o.at).collect(),
            None => vec![],
        };
        let Some(ledgers) = &mut self.runtime.notes.ledgers else { return };
        ledgers.origins.note(stored.into_iter().map(|at| ((of, at), By::Step(origin))));
        ledgers.births.note(made.into_iter().map(|at| ((of, at), By::Step(origin))));
    }
}

impl Process {
    /// The Thread object that a thread's code runs as now, or 0.
    pub(super) fn thread_object(&self, t: u32) -> i64 {
        match self.threads.get(t).map(|t| &t.body) {
            Some(Body::Jvm(b)) if b.current != 0 => b.current,
            Some(Body::Jvm(b)) => b.object,
            _ => 0,
        }
    }

    /// A method and an instruction of it as a debugger writes them: `shop.Till.pay:15`, or without a line the method.
    pub(super) fn place_shown(&self, (method, at): (u32, u32)) -> Option<String> {
        let jvm = self.jvm()?;
        let m = jvm.methods.get(method as usize)?;
        let name = without_loader(m.name.split('(').next().unwrap_or(&m.name)).replace('/', ".");
        Some(jvm.line(m, at as usize).map_or(name.clone(), |l| format!("{name}:{l}")))
    }

    /// Where a thread stands, in the same words; of one that is in no method of a JVM, what it is about to do.
    pub(super) fn stands_shown(&self, t: u32) -> String {
        let place = self.stands_in(t).and_then(|at| self.place_shown(at));
        place.unwrap_or_else(|| self.whereabouts(t).lines().next().unwrap_or("").trim().to_string())
    }
}

/// `Till.pay` of `Till//1.pay`: a point that names a class means it whatever its loader is, so a place is told in the same way.
fn without_loader(method: &str) -> String {
    let Some((class, rest)) = method.split_once("//") else { return method.into() };
    format!("{class}{}", rest.trim_start_matches(|c: char| c.is_ascii_digit()))
}

fn objects(process: &Process) -> usize {
    process.jvm().map_or(0, |j| j.objects.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_place_is_told_without_its_class_loader() {
        assert_eq!(without_loader("shop/Till//12.pay"), "shop/Till.pay");
        assert_eq!(without_loader("shop/Till.pay"), "shop/Till.pay");
    }

    /// Two of three steps are a thread's own. One by one they made a run that looks for races a fifth slower.
    #[test]
    fn a_threads_own_steps_go_together_while_races_are_looked_for_and_its_accesses_dont() {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let machine = crate::drive::java_machine("m0", crate::memory::Memory::plain(), &classes, "Loop").unwrap();
        let mut w = World::default();
        w.add(crate::drive::started(machine).unwrap());
        w.run_cooperative(20_000).unwrap();
        w.detect_races(true);
        let (mut together, mut alone) = (0, 0);
        while together + alone < 10_000 {
            let of = Stretch {
                most: 1000,
                memory: true,
                room: usize::MAX,
                defines: false,
                through: &mut |_, _| true,
                before: None,
                notes: None,
            };
            let went = w.stretch((0, 0, 0), of).unwrap();
            together += went;
            alone += (went == 0 && w.step(Step::Thread(0, 0, 0)).unwrap()) as u64;
            assert!(went > 0 || alone < 10_000);
        }
        assert!(together > alone, "{together} together, {alone} alone");
        // A call can begin with any of them.
        w.detect_races_of_calls(vec![vec!["Loop".into()]]);
        let of = Stretch {
            most: 1000,
            memory: true,
            room: usize::MAX,
            defines: false,
            through: &mut |_, _| true,
            before: None,
            notes: None,
        };
        assert_eq!(w.stretch((0, 0, 0), of).unwrap(), 0);
    }

    /// A loop that makes objects for as long as it runs: what is noted of them goes with them, and of what is there it stays.
    #[test]
    fn what_is_noted_of_objects_that_have_gone_is_dropped_on_the_way() {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut machine = crate::drive::java_machine("m0", crate::memory::Memory::plain(), &classes, "GoesOn").unwrap();
        machine.add_option("-Xmx8m").unwrap();
        let mut w = World::default();
        w.add(crate::drive::started(machine).unwrap());
        w.observe(true);
        let noted = |w: &World| w.runtime.notes.ledgers.as_ref().map_or((0, 0), |l| (l.origins.len(), l.births.len()));
        let collections = |w: &World| w.machines[0].processes[0].jvm().unwrap().collections();
        while noted(&w).0 < ENTRIES {
            w.run_cooperative(1_000_000).unwrap();
        }
        let (most, times) = (noted(&w), collections(&w));
        while collections(&w) == times {
            w.run_cooperative(1_000_000).unwrap();
        }
        let left = noted(&w);
        assert!(left.0 < most.0 && left.1 < most.1, "{most:?} before, {left:?} after");
        let jvm = w.machines[0].processes[0].jvm().unwrap();
        let (_, last) = jvm.objects.range(0, usize::MAX).last().unwrap();
        assert!(w.birth((0, 0), last.at).is_some());
    }

    /// However many entries there are, a copy shares all but the newest, and the newest entry of a place is found.
    #[test]
    fn a_ledger_of_many_entries_is_copied_by_its_newest_only() {
        let origin = |step| By::Step(Origin { who: (0, 0, 0), step, place: None, thread: 0 });
        let mut all = Layers::default();
        for step in 0..200_000u64 {
            all.note([(((0, 0), 8 * (step % 50_000)), origin(step))].into_iter());
        }
        assert!(all.old.windows(2).all(|w| w[0].len() > 2 * w[1].len()) && all.new.len() < LAYER);
        let copy = all.clone();
        assert!(copy.old.iter().zip(&all.old).all(|(a, b)| Arc::ptr_eq(a, b)));
        assert_eq!(all.last_in(((0, 0), 16), ((0, 0), 16)).map(By::step), Some(150_002));
        assert_eq!(all.last_in(((0, 0), 16), ((0, 0), 23)).map(By::step), Some(150_002));
        assert_eq!(all.last_in(((0, 0), 400_000), ((0, 0), 400_007)), None);
        assert_eq!(all.last_in(((0, 1), 16), ((0, 1), 16)), None);
        // Something was filled word by word, and then its first half was stored to.
        let mut filled = Layers::default();
        filled.note([(((0, 0), 16), origin(1)), (((0, 0), 20), origin(1))].into_iter());
        assert_eq!(filled.last_in(((0, 0), 16), ((0, 0), 23)).map(By::step), Some(1));
        filled.note([(((0, 0), 16), origin(2))].into_iter());
        assert_eq!(filled.last_in(((0, 0), 16), ((0, 0), 23)).map(By::step), Some(2));
        // What comes later leaves the largest as it is.
        (0..LAYER as u64).for_each(|n| all.note([(((0, 0), 8 * n), origin(n))].into_iter()));
        assert!(Arc::ptr_eq(&copy.old[0], &all.old[0]));
    }
}
