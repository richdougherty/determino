//! The data races of a run, as Java's memory model has them: two accesses to one value from two threads, at least one of
//! them a store and at least one of them plain, that nothing orders. What orders them is seen in the steps themselves: a
//! monitor that is let go and taken, a store and a load that are volatile or release and acquire, a compare-and-swap, a
//! thread that starts another.
//!
//! Each thread has a vector clock, and so has each monitor and each value that threads tell one another something by; each
//! other value has its last store and the loads since then. (The method is that of C. Flanagan and S. N. Freund, "FastTrack:
//! Efficient and Precise Dynamic Race Detection", 2009.) So one run shows a race whichever of the two came first in it, but
//! only between accesses that it made.
//!
//! None of it is a part of what a world is, as with the [`super::Ledgers`]. A world that isn't watched pays one test for each step.
//! Simple: virtual threads count as the thread that carries them; a fence orders nothing, so a read that is checked
//! afterwards, as with a `StampedLock`, is a race; and whoever uses an initialized class comes after its initialization.

use super::ledgers::Origin;
use super::Who;
use crate::guest::Request;
use crate::memory::{Order, Swaps};
use crate::os::{Body, Process};
use crate::world::{Step, World};
use std::collections::{BTreeMap, HashMap};
use std::sync::Arc;

/// How often each thread, by its place in [`Races::threads`], had let others know something.
pub(super) type Clock = Vec<u32>;

/// A process and an address in it.
pub(super) type At = ((u32, u32), u64);

/// A load, a store or a compare-and-swap that a thread did.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Access {
    pub origin: Origin,
    pub stores: bool,
    pub loads: bool,
    /// Where the thread stands in the innermost method that isn't the JDK's own.
    pub own: Option<(u32, u32)>,
    pub(super) is_plain: bool,
    /// While it initialized a class.
    pub(super) initializes: bool,
    pub(super) thread: usize,
    clock: u32,
    /// What it had locked.
    pub(super) held: Arc<Vec<Held>>,
    /// What is before it whatever the schedule, by who started or joined whom.
    pub(super) family: Arc<Clock>,
}

/// A lock that a thread has: a monitor by its object's address, or a lock of `java.util.concurrent` by that of its owner.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) struct Held {
    pub at: u64,
    /// Another one each time that a thread gets a lock.
    pub time: u64,
}

impl Access {
    /// `load`, `store`, or `swap` for a compare-and-swap.
    pub fn op(&self) -> &'static str {
        match (self.loads, self.stores) {
            (true, true) => "swap",
            (_, true) => "store",
            _ => "load",
        }
    }
}

/// Two accesses that nothing orders.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Race {
    pub of: (u32, u32),
    /// `Till@4096.balance`, as [`Process::place`] names it.
    pub name: String,
    /// As they came in this run.
    pub first: Access,
    pub second: Access,
    /// How often two accesses at these places raced.
    pub times: u64,
}

#[derive(Clone, Debug, Default)]
struct Thread {
    clock: Clock,
    /// So many classes it is initializing.
    initializes: u32,
    held: Arc<Vec<Held>>,
    /// As `clock`, of nothing but threads that started or joined others.
    family: Arc<Clock>,
}

/// What is known of one value. Two of different sizes can overlap.
#[derive(Clone, Debug)]
struct Cell {
    /// The number of the object that it is in: another one can come to be at its address.
    object: i64,
    at: u64,
    size: u8,
    store: Option<Access>,
    /// The last of each thread since then.
    loads: Vec<Access>,
}

/// Two places in the code, and whether each stores.
type Places = [(Option<(u32, u32)>, bool); 2];

#[derive(Clone, Debug, Default)]
pub struct Races {
    numbers: BTreeMap<Who, usize>,
    threads: Vec<Thread>,
    /// What whoever takes the monitor, or loads the value, knows from then on.
    told: HashMap<At, Clock>,
    /// By the eight bytes that a value is in.
    cells: HashMap<At, Vec<Cell>>,
    found: Vec<Race>,
    /// Which of them it is. None: one that nobody is told of.
    known: HashMap<((u32, u32), Places), Option<usize>>,
    /// How often a lock was taken.
    taken: u64,
    pub(super) updates: super::lost_updates::Updates,
}

/// What a step is about to do, as far as races go.
pub(crate) struct Looks {
    who: Who,
    does: Does,
    place: Option<(u32, u32)>,
    own: Option<(u32, u32)>,
    object: i64,
}

enum Does {
    Access { at: u64, size: u8, loads: bool, stores: bool, takes: bool, tells: bool, is_plain: bool, value: i64 },
    Takes(u64),
    Tells(u64),
    Starts,
    Initializes(bool),
}

fn joins(clock: &mut Clock, other: &Clock) {
    if clock.len() < other.len() {
        clock.resize(other.len(), 0);
    }
    clock.iter_mut().zip(other).for_each(|(mine, theirs)| *mine = (*mine).max(*theirs));
}

impl Races {
    fn number(&mut self, who: Who) -> usize {
        let threads = &mut self.threads;
        *self.numbers.entry(who).or_insert_with(|| {
            let n = threads.len();
            let mut clock = vec![0; n + 1];
            clock[n] = 1;
            threads.push(Thread { family: Arc::new(clock.clone()), clock, ..Default::default() });
            n
        })
    }

    fn takes(&mut self, thread: usize, at: At) {
        if let Some(told) = self.told.get(&at) {
            joins(&mut self.threads[thread].clock, told);
        }
    }

    fn tells(&mut self, thread: usize, at: At) {
        let clock = &mut self.threads[thread].clock;
        joins(self.told.entry(at).or_default(), clock);
        clock[thread] += 1;
    }

    fn holds(&mut self, thread: usize, at: u64, holds: bool) {
        let had = self.threads[thread].held.iter().any(|h| h.at == at);
        if holds && !had {
            self.taken += 1;
            Arc::make_mut(&mut self.threads[thread].held).push(Held { at, time: self.taken });
        } else if had && !holds {
            Arc::make_mut(&mut self.threads[thread].held).retain(|h| h.at != at);
        }
    }

    /// The earlier accesses that this one races with; and it is kept.
    fn access(&mut self, of: (u32, u32), object: i64, at: u64, size: u8, a: &Access) -> Vec<Access> {
        let clock = &self.threads[a.thread].clock;
        let races = |e: &&Access| {
            let is_before = clock.get(e.thread).is_some_and(|n| e.clock <= *n);
            !is_before && !e.initializes && (e.is_plain || a.is_plain)
        };
        let cells = self.cells.entry((of, at / 8)).or_default();
        cells.retain(|c| c.object == object);
        let mut found = vec![];
        for c in cells.iter().filter(|c| c.at < at + size as u64 && at < c.at + c.size as u64) {
            let loads = if a.stores { &c.loads[..] } else { &[] };
            found.extend(c.store.iter().chain(loads).filter(races).cloned());
        }
        let n = cells.iter().position(|c| (c.at, c.size) == (at, size)).unwrap_or_else(|| {
            cells.push(Cell { object, at, size, store: None, loads: vec![] });
            cells.len() - 1
        });
        let cell = &mut cells[n];
        if a.stores {
            cell.loads.clear();
            cell.store = Some(a.clone());
        } else {
            cell.loads.retain(|l| l.thread != a.thread);
            cell.loads.push(a.clone());
        }
        found
    }
}

impl World {
    /// From now on the races of each run are looked for, or no longer, and what was found is dropped. A watched world takes the
    /// same steps as another, more slowly: its threads go one step at a time.
    pub fn detect_races(&mut self, on: bool) {
        match on {
            true if self.outside.races.is_none() => self.outside.races = Some(Arc::default()),
            true => {}
            false => self.outside.races = None,
        }
    }

    /// The races found since then, the first first; of the same two places in the code one. Those within the parts of the JDK that
    /// race on purpose, as `String.hashCode` does, aren't among them.
    pub fn races(&self) -> &[Race] {
        self.outside.races.as_ref().map_or(&[], |r| &r.found)
    }

    /// Before a step, if races are looked for.
    pub(crate) fn looks(&self, s: Step) -> Option<Looks> {
        let (Step::Thread(m, p, t) | Step::Older(m, p, t, _)) = s else { return None };
        let machine = self.machines.get(m as usize)?;
        let process = machine.processes.get(p as usize)?;
        let does = match machine.next_request(p, t).ok()?? {
            Request::Load { at, size, order, .. } => {
                let is_plain = order == Order::Plain;
                Does::Access {
                    at,
                    size,
                    loads: true,
                    stores: false,
                    takes: !is_plain,
                    tells: false,
                    is_plain,
                    value: 0,
                }
            }
            Request::Store { at, size, order, value, .. } => {
                let is_plain = order == Order::Plain;
                Does::Access { at, size, loads: false, stores: true, takes: false, tells: !is_plain, is_plain, value }
            }
            Request::Swap(s) => {
                let takes = matches!(s.order, Swaps::Volatile | Swaps::Unused | Swaps::Acquire);
                let tells = matches!(s.order, Swaps::Volatile | Swaps::Unused | Swaps::Release);
                Does::Access {
                    at: s.at,
                    size: s.size,
                    loads: true,
                    stores: true,
                    takes,
                    tells,
                    is_plain: false,
                    value: 0,
                }
            }
            // One that didn't get it asks again.
            Request::Lock(at) | Request::TryLock(at, _) | Request::Again(at) | Request::TryAgain { at, .. } => {
                Does::Takes(at)
            }
            Request::Unlock(at, _) | Request::Wait { at, .. } => Does::Tells(at),
            Request::Spawn(_) => Does::Starts,
            Request::Remember => Does::Initializes(true),
            Request::Publish => Does::Initializes(false),
            _ => return None,
        };
        let object = match does {
            Does::Access { at, .. } => process.jvm()?.number(at as i64),
            _ => 0,
        };
        Some(Looks { who: (m, p, t), does, place: process.stands_in(t), own: process.stands_in_own(t), object })
    }

    /// After the step was done.
    pub(crate) fn notes_race(&mut self, l: Looks) {
        let (m, p, t) = l.who;
        let Some(process) = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize)) else { return };
        let Some(races) = self.outside.races.as_mut().map(Arc::make_mut) else { return };
        let (of, thread) = ((m, p), races.number(l.who));
        match l.does {
            Does::Takes(at) => {
                races.takes(thread, (of, at));
                races.holds(thread, at, process.has_mutex(t, at));
                // `Thread.join` takes the monitor of the thread's object, and finds that it has ended.
                let is_at = |o: i64| process.jvm().is_some_and(|j| j.object(o).is_ok_and(|o| o.at == at));
                let ended = |e: &&crate::os::Thread| e.gone && matches!(&e.body, Body::Jvm(b) if is_at(b.object));
                if let Some(n) = process.threads.iter().position(|e| ended(&e)) {
                    let n = races.number((m, p, n as u32));
                    let family = races.threads[n].family.clone();
                    joins(Arc::make_mut(&mut races.threads[thread].family), &family);
                }
            }
            Does::Tells(at) => {
                races.tells(thread, (of, at));
                races.holds(thread, at, process.has_mutex(t, at));
            }
            Does::Starts => {
                let new = races.number((m, p, process.threads.len() as u32 - 1));
                let clock = races.threads[thread].clock.clone();
                joins(&mut races.threads[new].clock, &clock);
                races.threads[thread].clock[thread] += 1;
                let family = races.threads[thread].family.clone();
                joins(Arc::make_mut(&mut races.threads[new].family), &family);
                Arc::make_mut(&mut races.threads[thread].family)[thread] += 1;
            }
            Does::Initializes(begins) => {
                let n = &mut races.threads[thread].initializes;
                *n = if begins { *n + 1 } else { n.saturating_sub(1) };
            }
            // Outside all objects are the JVM's own words.
            Does::Access { .. } if l.object == 0 => {}
            Does::Access { at, size, loads, stores, takes, tells, is_plain, value } => {
                if takes {
                    races.takes(thread, (of, at));
                }
                let object = process.thread_object(t);
                let origin = Origin { who: l.who, step: self.outside.steps, place: l.place, thread: object };
                let known = &races.threads[thread];
                let (clock, initializes) = (known.clock[thread], known.initializes > 0);
                let (held, family) = (known.held.clone(), known.family.clone());
                let a =
                    Access { origin, stores, loads, own: l.own, is_plain, initializes, thread, clock, held, family };
                for first in races.access(of, l.object, at, size, &a) {
                    races.finds(process, of, at, first, a.clone());
                }
                races.updates.note((of, at), size, l.object, &a);
                if tells {
                    races.tells(thread, (of, at));
                }
                // How a `ReentrantLock` says who has it.
                if stores && l.place.is_some_and(|p| process.method_name(p.0).starts_with(OWNS)) {
                    races.holds(thread, at, value != 0);
                }
            }
        }
    }
}

/// The method that stores to a lock who has it.
const OWNS: &str = "java/util/concurrent/locks/AbstractOwnableSynchronizer.setExclusiveOwnerThread";

impl Races {
    fn finds(&mut self, process: &Process, of: (u32, u32), at: u64, first: Access, second: Access) {
        let places = [(first.origin.place, first.stores), (second.origin.place, second.stores)];
        if let Some(known) = self.known.get(&(of, places)) {
            if let Some(n) = known {
                self.found[*n].times += 1;
            }
            return;
        }
        let quiet = |a: &Access| a.origin.place.is_none_or(|p| process.races_on_purpose(p.0));
        if quiet(&first) && quiet(&second) || first.own.is_none() && second.own.is_none() {
            self.known.insert((of, places), None);
            return;
        }
        // Whoever reads a volatile field as a plain one knows that; and a final one is seen as its constructor left it.
        // The same place can use other fields, so nothing is kept of it.
        if process.jvm().and_then(|j| j.typed(at)).is_none_or(|t| t.is_volatile || t.is_final) {
            return;
        }
        self.known.insert((of, places), Some(self.found.len()));
        self.found.push(Race { of, name: process.place(at), first, second, times: 1 });
    }
}

impl World {
    /// Where an access was, in words: `java.util.ArrayList.add:483 from shop.Till.pay:15`.
    pub fn access_shown(&self, of: (u32, u32), a: &Access) -> String {
        self.location_shown(of, a.origin.place, a.own)
    }

    /// The same, from the method and instruction, and those of the program's own call.
    pub(super) fn location_shown(&self, of: (u32, u32), at: Option<(u32, u32)>, own: Option<(u32, u32)>) -> String {
        let Some(process) = self.process_of(of) else { return String::new() };
        let shown = |at: Option<(u32, u32)>| at.and_then(|at| process.place_shown(at));
        match (shown(at), shown(own)) {
            (Some(at), Some(own)) if at != own => format!("{at} from {own}"),
            (at, own) => at.or(own).unwrap_or_default(),
        }
    }
}

impl Process {
    /// Whether the thread has the monitor of the object at this address.
    fn has_mutex(&self, t: u32, at: u64) -> bool {
        let owner = self.monitors.locks.get(&at).map(|l| l.0);
        owner.is_some_and(|o| o == self.owner(t))
    }

    fn method_name(&self, method: u32) -> &str {
        self.jvm().and_then(|j| j.methods.get(method as usize)).map_or("", |m| &m.name)
    }

    /// The JDK's parts for many threads, and those that keep what they computed without a lock.
    pub(super) fn races_on_purpose(&self, method: u32) -> bool {
        let name = self.method_name(method);
        let builds = ["java/lang/AbstractStringBuilder.", "java/lang/StringBuilder."];
        ["java/lang/", "java/util/concurrent/", "jdk/", "sun/"].iter().any(|of| name.starts_with(of))
            && !builds.iter().any(|of| name.starts_with(of))
    }

    /// Of `AtomicInteger` and its like.
    pub(super) fn is_atomic(&self, method: u32) -> bool {
        self.method_name(method).starts_with("java/util/concurrent/atomic/")
    }

    /// Where a thread stands in the innermost method that isn't the JDK's own.
    pub(super) fn stands_in_own(&self, t: u32) -> Option<(u32, u32)> {
        let Some(Body::Jvm(b)) = self.threads.get(t as usize).map(|t| &t.body) else { return None };
        let own = |method: u32| {
            let name = self.method_name(method);
            !["java/", "jdk/", "sun/"].iter().any(|of| name.starts_with(of))
        };
        // A method that has called another stands after its call.
        let last = b.frames.len().saturating_sub(1);
        let all = b.frames.iter().enumerate().rev();
        all.map(|(n, f)| (f.method, if n == last { f.at } else { f.at.saturating_sub(1) })).find(|f| own(f.0))
    }
}
