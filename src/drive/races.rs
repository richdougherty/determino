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
//! What the JVM and the JDK lock and share to load a class or to link a lambda orders nothing: which thread comes to it first is
//! chance, and no program relies on it. Nor does one reader of a `ReadWriteLock` or a `StampedLock` come after another: the lock promises only
//! that readers come after writers, and writers after readers.

use super::ledgers::Origin;
use super::lock_order::{Does as Lock, LockOrder, Stands};
use super::notes::{Few, Note, Shared};
use super::quick_map::QuickMap;
use super::shards::Shards;
use super::Who;
use crate::guest::Request;
use crate::jvm::heap::Serial;
use crate::jvm::loaders::of_what;
use crate::memory::{Order, Swaps};
use crate::os::{Body, Process};
use crate::step::Carried;
use crate::world::{Step, World};
use std::collections::{BTreeMap, VecDeque};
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
    /// No access, but a call of a method that only one thread at a time may be in: [`World::detect_races_of_calls`].
    pub calls: bool,
    /// Where the thread stands in the innermost method that isn't the JDK's own.
    pub own: Option<(u32, u32)>,
    pub(super) is_plain: bool,
    /// While it initialized a class.
    pub(super) initializes: Option<u32>,
    /// The place of its thread in [`Races::threads`]. A later thread can have the same: who it was is in `origin`.
    pub(super) thread: usize,
    pub(super) clock: u32,
    /// What it had locked.
    pub(super) held: Arc<Vec<Held>>,
    /// What is before it whatever the schedule, by who started or joined whom.
    pub(super) family: Arc<Clock>,
    /// What was before it without the locks, if that is asked for: see [`World::detect_races_through_locks`].
    pub(super) without_locks: Arc<Clock>,
}

/// A lock that a thread has: a monitor by its object's address, or a lock of `java.util.concurrent` by that of its owner.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) struct Held {
    pub at: u64,
    /// Another one each time that a thread gets a lock.
    pub time: u64,
}

impl Access {
    /// `load`, `store`, `swap` for a compare-and-swap, or `call`.
    pub fn op(&self) -> &'static str {
        match (self.loads, self.stores) {
            _ if self.calls => "call",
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
    /// The initializations that it is in, the innermost last, by a number that each gets, or [`LINKS`].
    initializes: Vec<u32>,
    held: Arc<Vec<Held>>,
    /// As `clock`, of nothing but threads that started or joined others.
    family: Arc<Clock>,
    /// As `clock`, but for what only a lock let it know.
    without_locks: Arc<Clock>,
    /// The `clock` of its last access.
    last: u32,
}

/// What is known by a thread that has ended, for those that wait for its end.
#[derive(Clone, Debug)]
struct Ended {
    family: Arc<Clock>,
    without_locks: Arc<Clock>,
}

/// What is known of the values in eight bytes.
#[derive(Clone, Debug, Default)]
struct Word {
    /// The number of the object that they are in: another one can come to be at its address.
    object: Option<Serial>,
    cells: Few<Cell>,
}

/// What is known of one value. Two of different sizes can overlap.
#[derive(Clone, Debug)]
struct Cell {
    /// Its place in the eight bytes.
    offset: u8,
    size: u8,
    store: Option<Note>,
    /// The last of each thread since then.
    loads: Few<Note>,
}

impl Cell {
    fn overlaps(&self, offset: u8, size: u8) -> bool {
        self.offset < offset + size && offset < self.offset + self.size
    }
}

/// So many are kept before any is thrown away: some 200 MB.
const CELLS: usize = 1 << 20;

/// Two places in the code, and whether each stores.
type Places = [(Option<(u32, u32)>, bool); 2];

#[derive(Clone, Debug, Default)]
pub struct Races {
    numbers: BTreeMap<Who, usize>,
    /// A new thread gets the place of one that has ended if who starts it knows of all that one did: see [`Races::begins`].
    threads: Vec<Thread>,
    /// Those whose places others got, as long as somebody can wait for their end.
    ended: BTreeMap<Who, Ended>,
    /// With so many, those that nobody can wait for any more go.
    ended_at: usize,
    /// How many classes' initializations have begun.
    initializations: u32,
    /// What whoever takes the monitor, or loads the value, knows from then on.
    told: QuickMap<At, Clock>,
    /// Of a value that threads tell one another something by, on a memory where a load can see an older one.
    lately: QuickMap<At, Lately>,
    /// The same of a lock's state, by those that let go what they had to read: only one that takes it to write knows that.
    read: QuickMap<At, Clock>,
    /// By the address at which the eight bytes that a value is in begin.
    words: Shards<At, Word>,
    /// How many cells they have.
    cells: usize,
    shared: Shared,
    /// Where nobody asks what is known without the locks.
    nothing: Arc<Clock>,
    found: Vec<Race>,
    /// Which of them it is. None: one that nobody is told of.
    known: QuickMap<((u32, u32), Places), Option<usize>>,
    /// Those that only locks put in order, if that is asked for.
    through_locks: Option<ThroughLocks>,
    /// How often a lock was taken.
    taken: u64,
    /// By where its object is, each thread that was started while somebody looked: it can be joined long after it has ended.
    started: QuickMap<At, u32>,
    /// With so many cells, those of objects that no thread can come to any more go. 0: [`CELLS`].
    sweeps_at: usize,
    /// If it isn't empty, only these count: accesses to objects of these packages or classes, and accesses by their methods.
    packages: Vec<String>,
    /// For each class and method that was asked for, by its process and number.
    counts: QuickMap<((u32, u32), Named), bool>,
    pub(super) updates: super::lost_updates::Updates,
    /// The calls that count too, if somebody asked.
    pub(super) exclusive: Option<super::exclusive::Exclusive>,
    /// Whom an access is before, if somebody asked.
    pub(super) follows: Option<super::order::Follows>,
    /// Which locks are taken while others are held, if somebody asked.
    pub(super) locks: Option<LockOrder>,
    /// Nobody asked for anything else: accesses aren't noted.
    is_of_locks: bool,
}

/// The accesses that only the order in which a lock was taken put in order, though it guards at most one of them. Nothing but
/// chance decides who takes a lock first, so the next run can do them the other way round, or at once.
///
/// It is a second set of clocks that a monitor and a `ReentrantLock` don't change, nor the loading of classes. But where one
/// thread leaves something for another within a lock, as `synchronized (lock) { ready = true; }` does, the lock does order
/// them: two sections of one lock that touch the same value, one of them with a store. (The idea is in Y. Smaragdakis and
/// others, "Sound Predictive Race Detection in Polynomial Time", 2012.) Simple: what the first thread did within its section after
/// a volatile store there isn't taken for ordered; the locks that readers share order as before.
#[derive(Clone, Debug, Default)]
struct ThroughLocks {
    told: QuickMap<At, Clock>,
    found: Vec<Race>,
    known: QuickMap<((u32, u32), Places), Option<usize>>,
}

/// So many stores are kept of each.
const LATELY: usize = 16;

/// What its last stores told, the oldest first: who loads the value of one comes after that one and those before, and not
/// after the later ones. Simple: where a store was put off and another thread stores there too, its place among those isn't
/// known, and each load comes after all.
#[derive(Clone, Debug, Default)]
struct Lately {
    /// And the same without the locks.
    told: VecDeque<(Clock, Clock)>,
    /// By which thread of the process each was.
    by: VecDeque<u32>,
    /// Some have gone.
    had_more: bool,
    had_put_off: bool,
    /// So the order isn't known.
    was_put_off: bool,
}

/// What a step is about to do, as far as races go.
pub(crate) struct Looks {
    who: Who,
    does: Does,
    place: Option<(u32, u32)>,
    own: Option<(u32, u32)>,
    /// The number of the object that it uses, which isn't its address. 0: none.
    object: Option<Serial>,
    /// Of a load that learns something: how many stores came after the one that it sees.
    newer: Option<usize>,
    /// Whether the JVM loads or links for the thread.
    links: bool,
    /// Whether it is in the code of a lock that readers share: to read, or to write.
    locks: Option<Locks>,
    /// Whether it is the order of a lock or of a class loader, which is chance.
    is_chance: bool,
    /// What it does and where, if it is followed who comes after whom.
    shown: Option<Shown>,
    /// Who takes a lock and where, if that is noted.
    stands: Option<Stands>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Locks {
    ToRead,
    ToWrite,
}

struct Shown {
    name: String,
    what: String,
    location: String,
}

enum Does {
    Access { at: u64, size: u8, loads: bool, stores: bool, takes: bool, tells: bool, is_plain: bool, value: i64 },
    Takes(u64),
    Tells(u64),
    Starts,
    Initializes(Begins),
}

/// What a thread begins; or it ends the last that it began.
enum Begins {
    Class,
    /// It links a lambda, say.
    Linking,
    Nothing,
}

/// Instead of the number of a class's initialization. What linking stores counts for nobody.
const LINKS: u32 = u32::MAX;

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
enum Named {
    Class(u32),
    Method(u32),
}

/// Whether a class, or a method with its class, is in one of the packages or is one of the classes. All have `/` in them.
fn is_in(name: &str, packages: &[String]) -> bool {
    let rest = |p: &String| name.strip_prefix(p.as_str());
    packages.iter().filter_map(rest).any(|rest| rest.is_empty() || rest.starts_with(['/', '.', '$', '[']))
}

/// The address at which the eight bytes around this one begin.
fn word_at(at: u64) -> u64 {
    at / 8 * 8
}

fn joins(clock: &mut Clock, other: &Clock) {
    if clock.len() < other.len() {
        clock.resize(other.len(), 0);
    }
    clock.iter_mut().zip(other).for_each(|(mine, theirs)| *mine = (*mine).max(*theirs));
}

impl Races {
    /// One that notes the locks alone.
    pub(super) fn only_of_locks() -> Races {
        Races { is_of_locks: true, ..Races::default() }
    }

    pub(super) fn looks_for_races(&self) -> bool {
        !self.is_of_locks
    }

    pub(super) fn looks_through_locks(&self) -> bool {
        self.through_locks.is_some()
    }

    pub(super) fn number_of(&self, who: Who) -> Option<usize> {
        self.numbers.get(&who).copied()
    }

    pub(super) fn family(&self, thread: usize) -> Arc<Clock> {
        self.threads[thread].family.clone()
    }

    pub(super) fn number(&mut self, who: Who) -> usize {
        let threads = &mut self.threads;
        *self.numbers.entry(who).or_insert_with(|| {
            let n = threads.len();
            let mut clock = vec![0; n + 1];
            clock[n] = 1;
            threads.push(Thread { family: Arc::new(clock.clone()), clock, ..Default::default() });
            n
        })
    }

    /// A thread that this one starts. Otherwise each clock would have a number for every thread that there ever was.
    ///
    /// If the one that starts it knows of all that an ended thread did, so does the new one, and whoever comes to know of something
    /// that the new one does. So the two are in order like one thread's own accesses, and one place in the clocks is enough for
    /// both, if the new one goes on with higher numbers.
    fn begins(&mut self, new: Who, by: usize, is_gone: impl Fn(u32) -> bool) -> usize {
        if self.numbers.contains_key(&new) {
            return self.number(new);
        }
        let of_process = self.numbers.range((new.0, new.1, 0)..=(new.0, new.1, u32::MAX));
        let found = of_process.map(|(who, n)| (*who, *n)).find(|(who, n)| is_gone(who.2) && self.knows_all_of(by, *n));
        let Some((old, n)) = found else { return self.number(new) };
        let without_locks = if self.through_locks.is_some() { self.knows_without_locks(n) } else { Arc::default() };
        let was = std::mem::take(&mut self.threads[n]);
        let next = |clock: &Clock| {
            let mut next = vec![0; n + 1];
            next[n] = clock[n] + 1;
            next
        };
        let (clock, family) = (next(&was.clock), Arc::new(next(&was.family)));
        self.threads[n] = Thread { clock, family, ..Thread::default() };
        self.ended.insert(old, Ended { family: was.family, without_locks });
        self.numbers.remove(&old);
        self.numbers.insert(new, n);
        if let Some(e) = &mut self.exclusive {
            e.ends(n);
        }
        n
    }

    fn knows_all_of(&self, thread: usize, ended: usize) -> bool {
        let (mine, its) = (&self.threads[thread], &self.threads[ended]);
        let knows = |clock: &Clock, n: u32| clock.get(ended).is_some_and(|known| *known >= n);
        thread != ended
            && its.initializes.is_empty()
            && its.held.is_empty()
            && knows(&mine.clock, its.last)
            && knows(&mine.family, its.family[ended])
            && (self.through_locks.is_none() || knows(&mine.without_locks, its.last))
    }

    /// For an access that the thread does now.
    pub(super) fn clock_of(&mut self, thread: usize) -> u32 {
        let of = &mut self.threads[thread];
        of.last = of.clock[thread];
        of.last
    }

    /// Whether a thread knows of what another one did.
    pub(super) fn is_before(&self, a: &Access, thread: usize) -> bool {
        self.threads[thread].clock.get(a.thread).is_some_and(|n| a.clock <= *n)
    }

    /// A call that a thread begins, as an access.
    pub(super) fn call(&mut self, origin: Origin, thread: usize, own: Option<(u32, u32)>) -> Access {
        let without_locks =
            if self.through_locks.is_some() { self.knows_without_locks(thread) } else { Arc::default() };
        let clock = self.clock_of(thread);
        let known = &self.threads[thread];
        Access {
            origin,
            stores: true,
            loads: false,
            calls: true,
            own,
            is_plain: true,
            initializes: known.initializes.last().copied(),
            thread,
            clock,
            held: known.held.clone(),
            family: known.family.clone(),
            without_locks,
        }
    }

    /// Two calls that nothing orders.
    pub(super) fn finds_calls(&mut self, of: (u32, u32), name: &str, first: Access, second: Access) {
        let places = [(first.origin.place, first.stores), (second.origin.place, second.stores)];
        match self.known.get(&(of, places)) {
            Some(Some(n)) => self.found[*n].times += 1,
            Some(None) => {}
            None => {
                self.known.insert((of, places), Some(self.found.len()));
                self.found.push(Race { of, name: name.into(), first, second, times: 1 });
            }
        }
    }

    fn known_at_its_end(&mut self, who: Who) -> Ended {
        if let Some(ended) = self.ended.get(&who) {
            return ended.clone();
        }
        let n = self.number(who);
        let without_locks = if self.through_locks.is_some() { self.knows_without_locks(n) } else { Arc::default() };
        Ended { family: self.threads[n].family.clone(), without_locks }
    }

    /// Who waits for a thread's end has its object.
    fn forgets_ended<'a>(&mut self, process: impl Fn(&Who) -> Option<&'a Process>) {
        if self.ended.len() < self.ended_at.max(64) {
            return;
        }
        // One that has left the state is found by where its object is.
        let found: std::collections::BTreeSet<Who> = self.started.iter().map(|((of, _), n)| (of.0, of.1, *n)).collect();
        self.ended.retain(|who, _| {
            let thread = process(who).and_then(|p| Some((p.jvm()?, p.threads.get(who.2)?)));
            let is_there = thread.is_some_and(|(j, t)| matches!(&t.body, Body::Jvm(b) if !j.was_collected(b.object)));
            is_there || found.contains(who)
        });
        self.ended_at = 2 * self.ended.len();
    }

    /// What a load knows that doesn't see the newest store: with the locks and without. None: as if it did.
    fn told_by_older(&self, at: At, newer: Option<usize>) -> Option<(Clock, Clock)> {
        let newer = newer.filter(|n| *n > 0)?;
        let of = self.lately.get(&at).filter(|l| !l.was_put_off)?;
        Some(match of.told.len().checked_sub(newer + 1) {
            Some(n) => of.told[n].clone(),
            None if of.had_more => of.told.front()?.clone(),
            None => Default::default(),
        })
    }

    /// How many of the last stores are still in other threads' buffers. None: a later one isn't.
    fn still_waits(&self, at: At, mut waits: Vec<u32>) -> Option<usize> {
        let all = waits.len();
        for by in self.lately.get(&at).iter().flat_map(|l| l.by.iter().rev()) {
            if waits.is_empty() {
                break;
            }
            waits.swap_remove(waits.iter().position(|w| w == by)?);
        }
        // Those that are left came before all that are known here.
        Some(all)
    }

    /// A store by this thread of the process, whether it tells something or not.
    fn notes_store(&mut self, at: At, by: u32, is_put_off: bool) {
        let told = self.told.get(&at).cloned();
        if told.is_none() && !is_put_off {
            return;
        }
        let without = self.through_locks.as_ref().and_then(|l| l.told.get(&at)).cloned();
        let of = self.lately.entry(at).or_default();
        of.had_put_off |= is_put_off;
        // One thread's stores to a place keep their order.
        of.was_put_off |= of.had_put_off && of.by.iter().any(|o| *o != by);
        if of.was_put_off {
            of.told.clear();
            of.by.clear();
            return;
        }
        of.by.push_back(by);
        of.told.push_back((told.unwrap_or_default(), without.unwrap_or_default()));
        if of.told.len() > LATELY {
            of.told.pop_front();
            of.by.pop_front();
            of.had_more = true;
        }
    }

    fn takes(&mut self, thread: usize, at: At) {
        if let Some(told) = self.told.get(&at) {
            joins(&mut self.threads[thread].clock, told);
        }
    }

    /// The same without the locks.
    fn takes_without_locks(&mut self, thread: usize, at: At) {
        if let Some(told) = self.through_locks.as_ref().and_then(|l| l.told.get(&at)) {
            joins(Arc::make_mut(&mut self.threads[thread].without_locks), told);
        }
    }

    /// What the thread knows without the locks, itself included. Before [`Races::tells`], as that begins a new time.
    fn knows_without_locks(&mut self, thread: usize) -> Arc<Clock> {
        let of = &mut self.threads[thread];
        let now = of.clock[thread];
        if of.without_locks.get(thread) != Some(&now) {
            let clock = Arc::make_mut(&mut of.without_locks);
            clock.resize(clock.len().max(thread + 1), 0);
            clock[thread] = now;
        }
        of.without_locks.clone()
    }

    fn tells_without_locks(&mut self, thread: usize, at: At) {
        if self.through_locks.is_some() {
            let knows = self.knows_without_locks(thread);
            joins(self.through_locks.as_mut().unwrap().told.entry(at).or_default(), &knows);
        }
    }

    fn tells(&mut self, thread: usize, at: At) {
        self.tells_of(thread, at, false);
    }

    fn tells_of(&mut self, thread: usize, at: At, as_a_reader: bool) {
        let clock = &mut self.threads[thread].clock;
        let told = if as_a_reader { &mut self.read } else { &mut self.told };
        joins(told.entry(at).or_default(), clock);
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

    /// Whether an access to this object, by this step, is one to note.
    fn counts(&mut self, process: &Process, of: (u32, u32), l: &Looks) -> bool {
        if self.is_of_locks {
            return false;
        }
        if self.packages.is_empty() {
            return true;
        }
        let Some(jvm) = process.jvm() else { return false };
        let class = match l.does {
            Does::Access { at, .. } => jvm.object(at as i64).ok().map(|o| Named::Class(o.class)),
            Does::Takes(_) | Does::Tells(_) | Does::Starts | Does::Initializes(_) => None,
        };
        let method = |at: Option<(u32, u32)>| at.map(|at| Named::Method(at.0));
        [class, method(l.place), method(l.own)].into_iter().flatten().any(|named| {
            *self.counts.entry((of, named)).or_insert_with(|| match named {
                Named::Class(c) => is_in(of_what(&jvm.classes[c as usize].name), &self.packages),
                Named::Method(m) => is_in(process.method_name(m), &self.packages),
            })
        })
    }

    /// What two sections of one lock do to the same value orders them without the clock of the lock.
    fn is_left_something(&mut self, of: (u32, u32), object: Option<Serial>, at: u64, size: u8, a: &mut Access) {
        let word = self.words.get(&(of, word_at(at))).filter(|w| w.object == object && !a.held.is_empty());
        let Some(word) = word else { return };
        let mine = &mut self.threads[a.thread].without_locks;
        let shares = |e: &&Note| e.thread != a.thread && e.held.iter().any(|h| a.held.iter().any(|o| o.at == h.at));
        for c in word.cells.iter().filter(|c| c.overlaps((at % 8) as u8, size)) {
            let loads = if a.stores { &c.loads[..] } else { &[] };
            for e in c.store.iter().chain(loads).filter(shares) {
                joins(Arc::make_mut(mine), &e.without_locks);
            }
        }
        a.without_locks = mine.clone();
    }

    /// The earlier accesses that this one races with, and those that only a lock put before it; and it is kept.
    fn access(
        &mut self,
        of: (u32, u32),
        object: Option<Serial>,
        at: u64,
        size: u8,
        a: &Note,
    ) -> (Vec<Access>, Vec<Access>) {
        let clock = &self.threads[a.thread].clock;
        // Whoever uses a class after its initialization knows of it, and who can't wait for that doesn't.
        let threads = &self.threads;
        let initialized =
            |e: &Note| e.initializes.is_some_and(|n| n == LINKS || !threads[e.thread].initializes.contains(&n));
        let races = |e: &&Note| {
            let is_before = clock.get(e.thread).is_some_and(|n| e.clock <= *n);
            !is_before && !initialized(e) && (e.is_plain || a.is_plain)
        };
        let word = self.words.or_default((of, word_at(at)));
        if word.object != object {
            self.cells -= word.cells.len();
            *word = Word { object, cells: Few::None };
        }
        let (cells, offset) = (&mut word.cells, (at % 8) as u8);
        let through_locks = self.through_locks.is_some();
        let by_chance = |e: &&Note| {
            let is_before = a.without_locks.get(e.thread).is_some_and(|n| e.clock <= *n);
            let guards = |h: &Held| a.held.iter().any(|o| o.at == h.at);
            through_locks
                && e.thread != a.thread
                && !is_before
                && !races(e)
                && !initialized(e)
                && (e.is_plain || a.is_plain)
                && !e.held.iter().any(guards)
        };
        let (mut found, mut chance) = (vec![], vec![]);
        for c in cells.iter().filter(|c| c.overlaps(offset, size)) {
            let loads = if a.stores { &c.loads[..] } else { &[] };
            found.extend(c.store.iter().chain(loads).filter(races).map(Note::access));
            chance.extend(c.store.iter().chain(loads).filter(by_chance).map(Note::access));
        }
        let n = cells.iter().position(|c| (c.offset, c.size) == (offset, size)).unwrap_or_else(|| {
            self.cells += 1;
            cells.push(Cell { offset, size, store: None, loads: Few::None });
            cells.len() - 1
        });
        let cell = &mut cells.as_mut_slice()[n];
        if a.stores {
            cell.loads = Few::None;
            cell.store = Some(a.clone());
        } else {
            // The last one comes last, as it was found so.
            while cell.loads.take(|l| l.is_covered_by(a)).is_some() {}
            cell.loads.push(a.clone());
        }
        (found, chance)
    }
}

impl Races {
    /// One that looks for the same, and hasn't seen anything yet.
    pub(super) fn afresh(&self) -> Races {
        let mut races = Races { packages: self.packages.clone(), ..Races::default() };
        races.through_locks = self.through_locks.as_ref().map(|_| ThroughLocks::default());
        races.exclusive = self.exclusive.as_ref().map(|e| e.afresh());
        races
    }
}

impl World {
    /// From now on the races of each run are looked for, or no longer, and what was found is dropped. A watched world takes the
    /// same steps as another, more slowly: its threads go one step at a time.
    pub fn detect_races(&mut self, on: bool) {
        match on {
            true if self.runtime.notes.races.is_none() => self.runtime.notes.races = Some(Arc::default()),
            true => {}
            false => self.runtime.notes.races = None,
        }
    }

    /// The same, but only accesses to objects of these packages or classes are noted, and those by their methods. All locks and
    /// volatile accesses still order the threads. It takes much less memory: a note stays of each value that was ever touched.
    pub fn detect_races_in(&mut self, packages: &[String]) {
        let packages = packages.iter().map(|p| p.replace('.', "/")).collect();
        self.runtime.notes.races = Some(Arc::new(Races { packages, ..Races::default() }));
    }

    /// From now on also those pairs that only a lock put in order, though it guards at most one of them: [`World::races_through_locks`].
    /// After [`World::detect_races`]. It takes more memory, and with packages also a note of each value that is used under a lock.
    pub fn detect_races_through_locks(&mut self) {
        if let Some(races) = self.runtime.notes.races.as_mut().map(Arc::make_mut) {
            races.through_locks.get_or_insert_default();
        }
    }

    /// Pairs of accesses that are no race in this run, as a thread took a lock after the other had let it go, but that no lock
    /// guards. In another order of the threads they can race. None that [`World::races`] has.
    pub fn races_through_locks(&self) -> Vec<&Race> {
        let Some(races) = self.runtime.notes.races.as_ref() else { return vec![] };
        let places = |r: &Race| {
            let mut places = [(r.first.origin.place, r.first.stores), (r.second.origin.place, r.second.stores)];
            places.sort();
            (r.of, places)
        };
        let raced: std::collections::HashSet<_> = races.found.iter().map(places).collect();
        races.through_locks.iter().flat_map(|l| &l.found).filter(|r| !raced.contains(&places(r))).collect()
    }

    /// The races found since then, the first first; of the same two places in the code one. Those within the parts of the JDK that
    /// race on purpose, as `String.hashCode` does, aren't among them.
    pub fn races(&self) -> &[Race] {
        self.runtime.notes.races.as_ref().map_or(&[], |r| &r.found)
    }

    /// How many steps this world and those that it was copied from have done: the number of the last one, as an [`Origin`] has it.
    pub fn steps_done(&self) -> u64 {
        self.runtime.steps
    }

    /// Before a step, if races are looked for.
    pub(crate) fn looks(&self, s: Step) -> Option<Looks> {
        let (Step::Thread(m, p, t) | Step::Older(m, p, t, _) | Step::Later(m, p, t)) = s else {
            return None;
        };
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
            Request::Remember => Does::Initializes(match process.initializes_a_class(t) {
                true => Begins::Class,
                false => Begins::Linking,
            }),
            Request::Publish => Does::Initializes(Begins::Nothing),
            _ => return None,
        };
        let object = match does {
            Does::Access { at, .. } => process.jvm()?.serial(at as i64),
            Does::Takes(_) | Does::Tells(_) | Does::Starts | Does::Initializes(_) => None,
        };
        // Only what could order something is asked.
        let links = match does {
            Does::Access { is_plain, .. } => !is_plain,
            Does::Takes(_) | Does::Tells(_) => true,
            Does::Starts | Does::Initializes(_) => false,
        } && process.loads_or_links(t);
        let asks = self.runtime.notes.races.as_ref().is_some_and(|r| r.through_locks.is_some());
        let is_chance = asks
            && match does {
                Does::Access { is_plain, .. } => process.is_order_by_chance(t, !is_plain),
                Does::Takes(_) | Does::Tells(_) | Does::Starts | Does::Initializes(_) => {
                    process.is_order_by_chance(t, false)
                }
            };
        let locks = match does {
            Does::Access { is_plain: false, .. } => process.shared_lock(t),
            Does::Access { .. } | Does::Takes(_) | Does::Tells(_) | Does::Starts | Does::Initializes(_) => None,
        };
        let (place, own) = (process.accesses_in(t), process.stands_in_own(t));
        let orders = match does {
            Does::Access { is_plain, .. } => !is_plain,
            Does::Takes(_) | Does::Tells(_) | Does::Starts => true,
            Does::Initializes(_) => false,
        };
        let is_followed = self.runtime.notes.races.as_ref().is_some_and(|r| r.follows.is_some());
        let shown = (is_followed && orders && !links).then(|| Shown {
            name: self.own_name((m, p, t)).or_else(|| self.thread_name((m, p, t))).unwrap_or_default(),
            what: match machine.next_request(p, t) {
                Ok(Some(Request::Spawn(o))) => {
                    format!("start thread {}", process.thread_object_name(o).unwrap_or_default()).trim_end().into()
                }
                Ok(Some(r)) => self.request((m, p, t), &r),
                _ => String::new(),
            },
            location: self.location_shown((m, p), place, own),
        });
        let notes_locks = self.runtime.notes.races.as_ref().is_some_and(|r| r.locks.is_some());
        let owns = || place.is_some_and(|at| process.method_name(at.0).starts_with(OWNS));
        let is_a_lock = match does {
            Does::Access { stores, .. } => stores && owns(),
            Does::Takes(_) | Does::Tells(_) => !links,
            Does::Starts | Does::Initializes(_) => false,
        };
        let stands = if notes_locks && is_a_lock { process.stands_for_locks(t) } else { None };
        let newer = match machine.next_request(p, t).ok()?? {
            Request::Load { at, size, order, base, address, .. }
                if order != Order::Plain && process.memory.can_see_older() =>
            {
                let way = if let Step::Older(.., n) = s { Some(n) } else { matches!(s, Step::Thread(..)).then_some(0) };
                let newer = way.and_then(|way| process.memory.newer(t, at, size, order, base, address, way as usize));
                let waits = process.memory.waits_elsewhere(t, at, size);
                let races = self.runtime.notes.races.as_ref();
                waits.and_then(|w| Some(newer? + races?.still_waits(((m, p), at), w)?))
            }
            _ => None,
        };
        Some(Looks { who: (m, p, t), does, place, own, object, newer, links, locks, is_chance, shown, stands })
    }

    /// After the step was done. What a thread puts off counts where it stands in the program.
    pub(crate) fn notes_race(&mut self, mut l: Looks, done: Carried) {
        if let Does::Access { loads, stores, tells, .. } = &mut l.does {
            match done {
                Carried::Nothing => return,
                // A compare-and-swap that failed is a load: whoever finds the value that was there learns nothing from it.
                Carried::NoStore => {
                    (*stores, *tells) = (false, false);
                    debug_assert!(*loads);
                }
                Carried::Out | Carried::PutOff => {}
            }
        }
        let lets_go = done == Carried::PutOff;
        let (m, p, t) = l.who;
        let Some(process) = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize)) else { return };
        let Some(races) = self.runtime.notes.races.as_mut().map(Arc::make_mut) else { return };
        let (of, thread) = ((m, p), races.number(l.who));
        let step = self.runtime.steps;
        if races.follows.as_mut().is_some_and(|f| f.counts(l.who, step)) {
            races.passes_on(process, of, &l, step);
        }
        if let Some(stands) = &l.stands {
            let lock = match l.does {
                Does::Takes(at) => Some((at, if process.has_mutex(t, at) { Lock::Has } else { Lock::Waits })),
                Does::Tells(at) if lets_go || !process.has_mutex(t, at) => Some((at, Lock::LetsGo)),
                Does::Access { at, value, .. } => Some((at, if value != 0 { Lock::Has } else { Lock::LetsGo })),
                Does::Tells(_) | Does::Starts | Does::Initializes(_) => None,
            };
            let number = |at: u64| process.jvm().map(|j| j.serial(at as i64));
            if let Some((lock, does)) = lock.and_then(|(at, does)| Some((number(at)?, does))) {
                let origin = Origin { who: l.who, step, place: l.own.or(l.place), thread: process.thread_object(t) };
                let by = (origin, stands, races.family(thread));
                races.locks.as_mut().expect("it was looked for").notes(process, of, thread, by, lock, does);
            }
        }
        match l.does {
            Does::Takes(at) => {
                if !l.links {
                    races.takes(thread, (of, at));
                }
                races.holds(thread, at, process.has_mutex(t, at));
                // `Thread.join` takes the monitor of the thread's object, and finds that it has ended.
                let is_at = |o: i64| process.jvm().is_some_and(|j| j.object(o).is_ok_and(|o| o.at == at));
                let ended = |e: &crate::os::Thread| e.gone && matches!(&e.body, Body::Jvm(b) if is_at(b.object));
                let has_ended = |n: &u32| process.threads.get(*n).is_none_or(|t| t.gone);
                let found = || process.threads.numbered().find(|(_, e)| ended(e)).map(|e| e.0);
                if let Some(n) = races.started.get(&(of, at)).copied().filter(has_ended).or_else(found) {
                    let Ended { family, without_locks } = races.known_at_its_end((m, p, n));
                    joins(Arc::make_mut(&mut races.threads[thread].family), &family);
                    if races.through_locks.is_some() {
                        joins(Arc::make_mut(&mut races.threads[thread].without_locks), &without_locks);
                    }
                }
            }
            Does::Tells(at) => {
                if !l.links {
                    races.tells(thread, (of, at));
                }
                races.holds(thread, at, !lets_go && process.has_mutex(t, at));
            }
            Does::Starts => {
                let new = process.threads.ever() - 1;
                let object = process.jvm().and_then(|j| j.object(process.thread_object(new)).ok());
                if let Some(object) = object {
                    races.started.insert((of, object.at), new);
                }
                let is_gone = |t: u32| process.threads.get(t).is_none_or(|t| t.gone);
                let new = races.begins((m, p, new), thread, is_gone);
                races.forgets_ended(|who| {
                    self.machines.get(who.0 as usize).and_then(|m| m.processes.get(who.1 as usize))
                });
                let clock = races.threads[thread].clock.clone();
                joins(&mut races.threads[new].clock, &clock);
                if races.through_locks.is_some() {
                    let knows = races.knows_without_locks(thread);
                    joins(Arc::make_mut(&mut races.threads[new].without_locks), &knows);
                }
                races.threads[thread].clock[thread] += 1;
                let family = races.threads[thread].family.clone();
                joins(Arc::make_mut(&mut races.threads[new].family), &family);
                Arc::make_mut(&mut races.threads[thread].family)[thread] += 1;
            }
            Does::Initializes(begins) => {
                let number = match begins {
                    Begins::Class => {
                        races.initializations += 1;
                        races.initializations
                    }
                    Begins::Linking => LINKS,
                    Begins::Nothing => 0,
                };
                match number {
                    0 => drop(races.threads[thread].initializes.pop()),
                    n => races.threads[thread].initializes.push(n),
                }
            }
            // Outside all objects are the JVM's own words, and mapped files: only what those order is counted.
            Does::Access { at, takes, tells, .. } if l.object.is_none() => {
                if process.jvm().is_some_and(|j| j.is_mapped(at)) {
                    if takes {
                        races.takes(thread, (of, at));
                        races.takes_without_locks(thread, (of, at));
                    }
                    if tells {
                        races.tells_without_locks(thread, (of, at));
                        races.tells(thread, (of, at));
                    }
                }
            }
            Does::Access { at, size, loads, stores, takes, tells, is_plain, value } => {
                if takes && !l.links {
                    if let Some((told, without)) = races.told_by_older((of, at), l.newer) {
                        joins(&mut races.threads[thread].clock, &told);
                        if !l.is_chance && races.through_locks.is_some() {
                            joins(Arc::make_mut(&mut races.threads[thread].without_locks), &without);
                        }
                    } else {
                        races.takes(thread, (of, at));
                        if !l.is_chance {
                            races.takes_without_locks(thread, (of, at));
                        }
                    }
                    if let Some(read) = races.read.get(&(of, at)).filter(|_| l.locks == Some(Locks::ToWrite)) {
                        joins(&mut races.threads[thread].clock, read);
                    }
                }
                let counts = races.counts(process, of, &l);
                let through_locks = races.through_locks.is_some();
                if counts || through_locks {
                    let object = process.thread_object(t);
                    let without_locks =
                        if through_locks { races.knows_without_locks(thread) } else { races.nothing.clone() };
                    let origin = Origin { who: l.who, step: self.runtime.steps, place: l.place, thread: object };
                    let clock = races.clock_of(thread);
                    let known = &races.threads[thread];
                    let initializes = known.initializes.last().copied();
                    let (held, family) = (known.held.clone(), known.family.clone());
                    let own = l.own;
                    let is_guarded = !held.is_empty();
                    let mut a = Access {
                        origin,
                        stores,
                        loads,
                        calls: false,
                        own,
                        is_plain,
                        initializes,
                        thread,
                        clock,
                        held,
                        family,
                        without_locks,
                    };
                    if through_locks && !l.is_chance {
                        races.is_left_something(of, l.object, at, size, &mut a);
                    }
                    let note = races.shared.note(&a);
                    if through_locks && !counts && is_guarded && !l.is_chance {
                        // A queue of the JDK's within a lock hands things over, too.
                        races.access(of, l.object, at, size, &note);
                    }
                    if counts {
                        let (found, chance) = races.access(of, l.object, at, size, &note);
                        for first in found {
                            races.finds(process, of, at, first, a.clone(), false);
                        }
                        for first in chance.into_iter().filter(|_| !l.is_chance) {
                            races.finds(process, of, at, first, a.clone(), true);
                        }
                        races.updates.note((of, at), size, l.object, note, || process.constructs(t, at));
                    }
                }
                if tells && !l.links {
                    if !l.is_chance {
                        races.tells_without_locks(thread, (of, at));
                    }
                    races.tells_of(thread, (of, at), l.locks == Some(Locks::ToRead));
                }
                if stores && process.memory.can_see_older() {
                    races.notes_store((of, at), t, lets_go);
                }
                // How a `ReentrantLock` says who has it.
                if stores && l.place.is_some_and(|p| process.method_name(p.0).starts_with(OWNS)) {
                    races.holds(thread, at, value != 0);
                }
            }
        }
        if races.cells >= races.sweeps_at.max(CELLS) {
            self.sweep_races();
        }
    }
}

impl Races {
    /// Its threads have gone, and others will have their numbers. What was found stays.
    pub(super) fn forgets_machine(&mut self, m: u32) {
        self.forgets(|(of, _)| of.0 == m);
        self.numbers.retain(|who, _| who.0 != m);
        self.ended.retain(|who, _| who.0 != m);
    }

    /// What was at these addresses has gone, and something else will be there.
    pub(super) fn forgets(&mut self, went: impl Fn(&At) -> bool) {
        self.words.retain(|at, _| !went(at));
        self.cells = self.words.values().map(|w| w.cells.len()).sum();
        self.told.retain(|at, _| !went(at));
        self.started.retain(|at, _| !went(at));
        self.read.retain(|at, _| !went(at));
        self.lately.retain(|at, _| !went(at));
        if let Some(l) = &mut self.through_locks {
            l.told.retain(|at, _| !went(at));
        }
    }
}

impl World {
    /// Drops what is kept of objects that no thread can come to any more: there is no later access that races with theirs. Otherwise a
    /// run would keep something of each value that it ever had. Says how many values there were and are. Simple: a load that
    /// gives an older reference than memory has can still lead to such an object; its race is not found then.
    pub fn sweep_races(&mut self) -> (usize, usize) {
        let Some(races) = self.runtime.notes.races.as_mut().map(Arc::make_mut) else { return (0, 0) };
        let mut live: BTreeMap<(u32, u32), Vec<bool>> = BTreeMap::new();
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                live.extend(process.reachable_objects().map(|all| ((m, p), all)));
            }
        }
        let machines = &self.machines;
        let jvm = |of: &(u32, u32)| machines.get(of.0 as usize)?.processes.get(of.1 as usize)?.jvm();
        // What is in no object stays.
        let is_live = |of: &(u32, u32), object: Option<Serial>| {
            let number = |o| jvm(of)?.number_by_serial(o);
            object.is_none_or(|o| live.get(of).zip(number(o)).is_some_and(|(all, n)| all.get(n.index()) == Some(&true)))
        };
        let before = races.cells;
        races.words.retain(|(of, _), w| is_live(of, w.object));
        races.cells = races.words.values().map(|w| w.cells.len()).sum();
        let is_there = |(of, at): &At| jvm(of).is_some_and(|j| is_live(of, j.serial(*at as i64)));
        races.told.retain(|at, _| is_there(at));
        races.started.retain(|at, _| is_there(at));
        races.read.retain(|at, _| is_there(at));
        races.lately.retain(|at, _| is_there(at));
        if let Some(l) = &mut races.through_locks {
            l.told.retain(|at, _| is_there(at));
        }
        if let Some(e) = &mut races.exclusive {
            e.retain(is_live);
        }
        races.updates.forgets(|of, object| !is_live(of, object));
        races.sweeps_at = CELLS.max(2 * races.cells);
        (before, races.cells)
    }
}

/// The method that stores to a lock who has it.
const OWNS: &str = "java/util/concurrent/locks/AbstractOwnableSynchronizer.setExclusiveOwnerThread";

impl Races {
    /// Notes who comes after the access that is followed, by the same rules as the clocks.
    fn passes_on(&mut self, process: &Process, of: (u32, u32), l: &Looks, step: u64) {
        let (Some(f), Some(Shown { name, what, location })) = (self.follows.as_mut(), &l.shown) else { return };
        let link =
            || super::Link { who: l.who, name: name.clone(), step, what: what.clone(), location: location.clone() };
        match l.does {
            Does::Takes(at) => f.takes((of, at), false, link, l.who),
            Does::Tells(at) => f.tells((of, at), false, link, l.who),
            Does::Starts => f.starts((of.0, of.1, process.threads.ever() - 1), link, l.who),
            Does::Access { at, takes, tells, .. } if l.object.is_some() => {
                if takes {
                    f.takes((of, at), false, link, l.who);
                    if l.locks == Some(Locks::ToWrite) {
                        f.takes((of, at), true, link, l.who);
                    }
                }
                if tells {
                    f.tells((of, at), l.locks == Some(Locks::ToRead), link, l.who);
                }
            }
            Does::Access { .. } | Does::Initializes(_) => {}
        }
    }

    /// through_locks: only a lock put them in order.
    fn finds(
        &mut self,
        process: &Process,
        of: (u32, u32),
        at: u64,
        first: Access,
        second: Access,
        through_locks: bool,
    ) {
        let (all, known) = match &mut self.through_locks {
            Some(l) if through_locks => (&mut l.found, &mut l.known),
            _ => (&mut self.found, &mut self.known),
        };
        let places = [(first.origin.place, first.stores), (second.origin.place, second.stores)];
        if let Some(known) = known.get(&(of, places)) {
            if let Some(n) = known {
                all[*n].times += 1;
            }
            return;
        }
        // Memory outside the heap is the program's own, and only the JDK's methods come to it.
        let is_native = process.jvm().is_some_and(|j| j.is_native(at));
        let quiet = |a: &Access| !is_native && a.origin.place.is_none_or(|p| process.races_on_purpose(p.0));
        if quiet(&first) && quiet(&second) || first.own.is_none() && second.own.is_none() {
            known.insert((of, places), None);
            return;
        }
        // Whoever reads a volatile field as a plain one knows that. A final one is seen as its constructor left it, unless the
        // object was out before that was over. The same place can use other fields, so nothing is kept of it.
        let is_out_early = || !first.stores || process.constructs(first.origin.who.2, at);
        let Some(jvm) = process.jvm() else { return };
        if jvm.typed(at).map_or(!is_native, |t| t.is_volatile || t.is_final && !is_out_early()) {
            return;
        }
        known.insert((of, places), Some(all.len()));
        all.push(Race { of, name: process.place(at), first, second, times: 1 });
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

    /// Whether the thread is in a constructor of the object at this address.
    fn constructs(&self, t: u32, at: u64) -> bool {
        let Some(Body::Jvm(b)) = self.threads.get(t).map(|t| &t.body) else { return false };
        let Some(jvm) = self.jvm() else { return false };
        let object = jvm.serial(at as i64);
        b.frames.iter().any(|f| {
            self.method_name(f.method).contains(".<init>(")
                && b.slots.get(f.base as usize).is_some_and(|this| jvm.serial(*this) == object)
        })
    }

    pub(super) fn method_name(&self, method: u32) -> &str {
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

    /// Whether a class, named with dots, is no part of the JDK.
    pub(super) fn is_programs(&self, class: &str) -> bool {
        !OF_THE_JDK.iter().any(|of| class.replace('.', "/").starts_with(of))
    }

    /// Where a thread stands in the innermost method that isn't the JDK's own.
    pub(super) fn stands_in_own(&self, t: u32) -> Option<(u32, u32)> {
        self.own_below(t, 0)
    }

    /// The same without so many of the innermost.
    pub(super) fn own_below(&self, t: u32, but: usize) -> Option<(u32, u32)> {
        let Some(Body::Jvm(b)) = self.threads.get(t).map(|t| &t.body) else { return None };
        let own = |method: u32| {
            let name = self.method_name(method);
            name != WAITS_FOR_A_MONITOR && !OF_THE_JDK.iter().any(|of| name.starts_with(of))
        };
        // A method that has called another stands after its call.
        let last = b.frames.len().saturating_sub(1);
        let all = b.frames.iter().enumerate().rev().skip(but);
        all.map(|(n, f)| (f.method, if n == last { f.at } else { f.at.saturating_sub(1) })).find(|f| own(f.0))
    }

    /// Whether the thread stands in the JVM's code that initializes a class.
    fn initializes_a_class(&self, t: u32) -> bool {
        let Some(Body::Jvm(b)) = self.threads.get(t).map(|t| &t.body) else { return false };
        b.frames.last().is_some_and(|f| self.method_name(f.method).starts_with(INITIALIZES))
    }

    /// Whether the JVM is loading a class or linking a lambda, a string concatenation or a constant for the thread. A program
    /// that calls a class loader itself doesn't count, nor does the initialization of a class, which others wait for.
    fn loads_or_links(&self, t: u32) -> bool {
        let first = self.first_own(t);
        first.is_some_and(|name| JVM_LOADS_OR_LINKS.iter().any(|does| name.starts_with(does)))
    }

    /// Whether it does that, or initializes a class of the JDK: work that the program doesn't know of.
    pub(super) fn prepares_classes(&self, t: u32) -> bool {
        let of_the_jdk = |class: &str| OF_THE_JDK.iter().any(|of| class.starts_with(of));
        self.loads_or_links(t)
            || self.first_own(t).and_then(|name| name.strip_prefix(INITIALIZES)).is_some_and(of_the_jdk)
    }

    /// The innermost that isn't the JDK's: a method of the program, or what stands for the JVM's own work.
    fn first_own(&self, t: u32) -> Option<&str> {
        let Some(Body::Jvm(b)) = self.threads.get(t).map(|t| &t.body) else { return None };
        let mut names = b.frames.iter().rev().map(|f| self.method_name(f.method));
        names.find(|name| !OF_THE_JDK.iter().any(|of| name.starts_with(of)))
    }

    /// Whether the thread is within a class loader, whoever called it; or, if it `orders` others by a value, within a
    /// `ReentrantLock`.
    fn is_order_by_chance(&self, t: u32, orders: bool) -> bool {
        let Some(Body::Jvm(b)) = self.threads.get(t).map(|t| &t.body) else { return false };
        let loads = |name: &str| LOADS_A_CLASS.iter().any(|does| name.starts_with(does));
        orders
            && b.frames
                .iter()
                .rev()
                .take(5)
                .any(|f| self.method_name(f.method).starts_with("java/util/concurrent/locks/ReentrantLock"))
            || b.frames.iter().any(|f| loads(self.method_name(f.method)))
    }

    /// Whether the thread is changing the state of a lock that readers share.
    fn shared_lock(&self, t: u32) -> Option<Locks> {
        let Some(Body::Jvm(b)) = self.threads.get(t).map(|t| &t.body) else { return None };
        // The compare-and-swap is in a method or two of its own.
        b.frames.iter().rev().take(4).find_map(|f| {
            let name = self.method_name(f.method);
            let method = SHARED_LOCKS.iter().find_map(|class| name.strip_prefix(class))?;
            let is =
                |all: &[&str]| all.iter().any(|m| method.strip_prefix(m).is_some_and(|rest| rest.starts_with('(')));
            match () {
                _ if is(&TO_READ) => Some(Locks::ToRead),
                _ if is(&TO_WRITE) => Some(Locks::ToWrite),
                _ => None,
            }
        })
    }
}

/// The JVM's own code, which a thread that waits runs on top of the method that it is in.
const WAITS_FOR_A_MONITOR: &str = "the JVM's wait for a monitor";

/// How the methods are called that initialize a class.
const INITIALIZES: &str = "initialization of ";

/// The packages of the JDK that a program's classes call. Not all of `javax` and `com/sun`: libraries have classes there, too.
const OF_THE_JDK: [&str; 10] = [
    "java/",
    "jdk/",
    "sun/",
    "javax/crypto/",
    "javax/net/",
    "javax/xml/",
    "com/sun/crypto/",
    "com/sun/jndi/",
    "com/sun/net/",
    "com/sun/org/apache/",
];

const SHARED_LOCKS: [&str; 2] =
    ["java/util/concurrent/locks/ReentrantReadWriteLock$Sync.", "java/util/concurrent/locks/StampedLock."];
/// Their methods that change the state for a reader.
const TO_READ: [&str; 10] = [
    "tryAcquireShared",
    "fullTryAcquireShared",
    "tryReadLock",
    "tryReleaseShared",
    "readLock",
    "readLockInterruptibly",
    "acquireRead",
    "unlockRead",
    "tryUnlockRead",
    "tryDecReaderOverflow",
];
const TO_WRITE: [&str; 6] =
    ["tryAcquire", "tryWriteLock", "writeLock", "writeLockInterruptibly", "acquireWrite", "tryConvertToWriteLock"];

const LOADS_A_CLASS: [&str; 3] = ["java/lang/ClassLoader.loadClass", "java/lang/Class.forName", "the loading of "];

/// How the frames are called that stand for it.
const JVM_LOADS_OR_LINKS: [&str; 4] =
    ["the loading of ", "the linking of ", "the constant ", "the JVM's call of a class loader"];

#[cfg(test)]
mod tests {
    use super::*;

    /// There is one for each value that a program ever touched. They were 450 bytes with two pieces of memory of their own, and 2 KB
    /// for the lost updates.
    #[test]
    fn a_value_takes_little_memory_and_a_loop_s_accesses_share_what_is_the_same() {
        let mut races = Races::default();
        let thread = races.number((0, 0, 0));
        let origin = Origin { who: (0, 0, 0), step: 1, place: None, thread: 0 };
        let (held, family, without_locks) = (Arc::default(), Arc::default(), Arc::default());
        let load = Access {
            origin,
            stores: false,
            loads: true,
            own: None,
            calls: false,
            is_plain: true,
            initializes: None,
            thread,
            clock: 1,
            held,
            family,
            without_locks,
        };
        let (first, mut later) = (races.shared.note(&load), load.clone());
        later.origin.step = 9;
        let later = races.shared.note(&later);
        assert!(std::ptr::eq(&*first, &*later));
        assert_eq!((first.access().origin.step, later.access().origin.step), (1, 9));
        races.access((0, 0), Some(Serial(7)), 64, 4, &first);
        let word = races.words.get(&((0, 0), 64)).unwrap();
        assert!(matches!(&word.cells, Few::One(Cell { loads: Few::One(_), .. })));
        assert!(size_of::<Word>() <= 72 && super::super::lost_updates::VALUE <= 88);
    }

    /// So the clocks don't grow with the number of threads that there ever were. What they find is the same.
    #[test]
    fn a_thread_gets_the_place_of_one_that_was_waited_for_and_no_other() {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        for (memory, through_locks) in [("x86", false), ("arm", true)] {
            let memory = crate::memory::Memory::named(memory).unwrap();
            let mut world = World::default();
            let machine = crate::drive::java_machine("m0", memory, &classes, "Successors").unwrap();
            world.add(crate::drive::started(machine).unwrap());
            world.detect_races_in(&["Successors".to_string()]);
            if through_locks {
                world.detect_races_through_locks();
            }
            world.run(&crate::drive::Run::default()).unwrap();
            assert_eq!(world.console(0), "100\n");
            let raced: std::collections::BTreeSet<_> = world.races().iter().map(|r| r.name.as_str()).collect();
            assert_eq!(raced.into_iter().collect::<Vec<_>>(), ["Successors.apart", "Successors.shared"]);
            let races = world.runtime.notes.races.as_ref().unwrap();
            assert!(races.threads.len() < 12, "{}", races.threads.len());
            assert!(races.threads.iter().all(|t| t.clock.len() < 12 && t.family.len() < 12));
        }
    }

    /// It can be joined long after it has left the state, and its place in the clocks is then another's.
    #[test]
    fn what_an_ended_thread_knew_stays_as_long_as_its_object_does() {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let memory = crate::memory::Memory::named("x86").unwrap();
        let mut world = World::default();
        let mut machine = crate::drive::java_machine("m0", memory, &classes, "StartsMany").unwrap();
        machine.set_arguments(&["3000".into()]);
        world.add(crate::drive::started(machine).unwrap());
        world.detect_races_in(&["StartsMany".to_string()]);
        world.run(&crate::drive::Run::default()).unwrap();
        assert_eq!(world.console(0), "3000 TERMINATED true\n");
        let races = world.runtime.notes.races.as_ref().unwrap();
        let threads = &world.machines[0].processes[0].threads;
        assert!(threads.get(1).is_none() && races.ended.contains_key(&(0, 0, 1)));
        assert!(races.threads.len() < 5, "{}", races.threads.len());
    }

    /// A store in an object's constructor comes before all that others do with it, unless one of them had it by then. Who used an
    /// earlier object at the same address doesn't count.
    #[test]
    fn a_store_of_a_constructor_isn_t_one_that_comes_between() {
        let mut races = Races::default();
        let access = |races: &mut Races, by: u32, place: u32, stores: bool| {
            let who = (0, 0, by);
            let thread = races.number(who);
            let origin = Origin { who, step: u64::from(place), place: Some((1, place)), thread: 0 };
            let a = Access { stores, loads: !stores, is_plain: false, ..races.call(origin, thread, None) };
            races.shared.note(&a)
        };
        let stores = |races: &Races| races.updates.stores_of((0, 0), 800, 4);
        let (made, read, set) =
            (access(&mut races, 0, 1, true), access(&mut races, 1, 2, false), access(&mut races, 1, 3, true));
        let at = ((0, 0), 800);
        races.updates.note(at, 4, Some(Serial(1)), made.clone(), || true);
        races.updates.note(at, 4, Some(Serial(1)), read.clone(), || false);
        races.updates.note(at, 4, Some(Serial(1)), set.clone(), || false);
        assert_eq!(stores(&races), 1);
        races.updates.note(at, 4, Some(Serial(2)), made.clone(), || true);
        assert_eq!(stores(&races), 0, "another object at the same address");
        races.updates.note(at, 4, Some(Serial(2)), read, || false);
        races.updates.note(at, 4, Some(Serial(2)), made, || true);
        assert_eq!(stores(&races), 1, "another thread had it by then");
    }

    /// What is kept of a value goes with its object, and not with what was at another address.
    #[test]
    fn what_is_known_of_a_value_goes_when_its_own_address_is_used_again() {
        let mut races = Races::default();
        let thread = races.number((0, 0, 0));
        let origin = Origin { who: (0, 0, 0), step: 1, place: None, thread: 0 };
        let call = races.call(origin, thread, None);
        let note = races.shared.note(&call);
        races.access((0, 0), Some(Serial(0)), 804, 4, &note);
        races.forgets(|at| at.1 < 800);
        assert_eq!(races.cells, 1);
        races.forgets(|at| (800..808).contains(&at.1));
        assert_eq!(races.cells, 0);
    }

    #[test]
    fn a_package_has_its_classes_and_those_below_it() {
        let packages = ["org/example/cache".to_string(), "org/example/Till".to_string()];
        for name in [
            "org/example/cache/Map.get",
            "org/example/cache/deep/Map",
            "org/example/Till$Drawer",
            "org/example/Till.pay",
        ] {
            assert!(is_in(name, &packages), "{name}");
        }
        for name in ["org/example/cached/Map", "org/example/Tills", "java/util/Map"] {
            assert!(!is_in(name, &packages), "{name}");
        }
    }
}
