//! Locks that threads take in opposite orders: one takes B while it has A, another A while it has B. If each gets its first
//! before the other's second, both wait for ever. The run at hand needn't have come to that.
//!
//! Each lock that is taken while others are held is an edge from each of those to it, and a circle of edges by different threads
//! is what is looked for. (The method is that of K. Havelund, "Using Runtime Analysis to Guide Model Checking of Java Programs",
//! 2000, who calls it GoodLock.) A circle can't close if all its threads have a further lock at the time, or if one of them began
//! after another had ended.
//!
//! Counted are monitors, and the locks of `java.util.concurrent` that have an owner: `ReentrantLock`, and what a
//! `ReentrantReadWriteLock` is written under. Simple: a lock that is only tried (`tryLock`) can be the first of two but
//! never the second, as nobody waits for it, with a time limit neither; what readers share isn't seen.

use super::races::{Clock, Races};
use super::{Origin, Who};
use crate::jvm::heap::Serial;
use crate::os::{Body, Process};
use crate::world::World;
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::sync::Arc;

/// A lock that a thread took, or wanted to.
#[derive(Clone, PartialEq, Debug)]
pub struct Taken {
    /// As `shop.Account@4711`.
    pub lock: String,
    pub origin: Origin,
    /// Where the program's own code was, as `shop.Till.pay:15`.
    pub location: String,
    /// The calls, the innermost first.
    pub stack: Vec<String>,
}

/// A thread took a lock while it had another.
#[derive(Clone, PartialEq, Debug)]
pub struct Nested {
    /// The thread's name.
    pub thread: String,
    pub held: Taken,
    pub acquired: Taken,
}

/// Threads that take the same locks in different orders: each takes the lock that the next one has.
#[derive(Clone, PartialEq, Debug)]
pub struct LockInversion {
    pub of: (u32, u32),
    pub acquisitions: Vec<Nested>,
    /// A further lock that two of them had at the time, so that they can't wait for one another here.
    pub guard: Option<String>,
    /// How many circles there are at the same places in the code, of other locks or threads.
    pub times: u64,
}

/// A process, and a number that an object keeps.
type Lock = ((u32, u32), Option<Serial>);
/// A process, and the Thread object.
type Holder = ((u32, u32), i64);
/// What a thread was in: methods and instructions, the innermost first.
type Frames = Arc<Vec<(u32, u32)>>;

/// Before a step that can take a lock: who, and where.
#[derive(Clone, Debug)]
pub(super) struct Stands {
    holder: i64,
    /// A virtual thread: who carries it says nothing of what is before what.
    is_virtual: bool,
    /// Within a `tryLock`.
    tries: bool,
    frames: Frames,
}

#[derive(Clone, Debug)]
struct Held {
    lock: Option<Serial>,
    origin: Origin,
    frames: Frames,
    /// Who had started or ended by then, for this thread.
    family: Arc<Clock>,
}

/// One thread's order of two locks.
#[derive(Clone, Debug)]
struct Edge {
    thread: usize,
    is_virtual: bool,
    first: Held,
    second: Held,
    /// All that it had, the first among them.
    guards: Vec<Option<Serial>>,
}

#[derive(Clone, Debug, Default)]
pub(super) struct LockOrder {
    held: HashMap<Holder, Vec<Held>>,
    edges: BTreeMap<(Lock, Lock), Vec<Edge>>,
    names: HashMap<Lock, String>,
}

/// So many edges between the same two locks are kept. Each is by another thread, or at another place, or the last of its kind.
const SAME: usize = 16;
/// And so many of them by one thread at the same places: the first and the last ones.
const LIKE: usize = 4;
/// Circles of more threads aren't looked for.
const THREADS: usize = 5;
/// Nor are more steps of the search done.
const SEARCHES: u32 = 1_000_000;

impl LockOrder {
    /// A thread has a lock, or has it no longer, or waits for it.
    pub(super) fn notes(
        &mut self,
        process: &Process,
        of: (u32, u32),
        thread: usize,
        by: (Origin, &Stands, Arc<Clock>),
        lock: Option<Serial>,
        does: Does,
    ) {
        let (origin, stands, family) = by;
        let held = self.held.entry((of, stands.holder)).or_default();
        if does == Does::LetsGo {
            return held.retain(|h| h.lock != lock);
        }
        if held.iter().any(|h| h.lock == lock) {
            return;
        }
        let second = Held { lock, origin, frames: stands.frames.clone(), family };
        if !stands.tries && !held.is_empty() {
            let guards: Vec<_> = held.iter().map(|h| h.lock).collect();
            for lock in guards.iter().copied().chain([second.lock]) {
                self.names.entry((of, lock)).or_insert_with(|| process.lock_shown(lock));
            }
            for first in held.iter() {
                let all = self.edges.entry(((of, first.lock), (of, lock))).or_default();
                let place = |e: &Edge| (e.first.origin.thread, e.first.origin.place, e.second.origin.place);
                let edge = Edge {
                    thread,
                    is_virtual: stands.is_virtual,
                    first: first.clone(),
                    second: second.clone(),
                    guards: guards.clone(),
                };
                let like_it: Vec<usize> = (0..all.len()).filter(|n| place(&all[*n]) == place(&edge)).collect();
                if like_it.iter().any(|n| all[*n].covers(&edge)) {
                    continue;
                }
                match (like_it.iter().find(|n| edge.covers(&all[**n])), &like_it[..]) {
                    (Some(n), _) => all[*n] = edge,
                    (None, [_, second, .., last]) if like_it.len() == LIKE => {
                        // Of the others, those that began long ago have most likely ended.
                        all.remove(*second);
                        all.insert(*last, edge);
                    }
                    (None, _) if all.len() < SAME => all.push(edge),
                    (None, [_, .., last]) => all[*last] = edge,
                    _ => {}
                }
            }
        }
        if does == Does::Has {
            held.push(second);
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) enum Does {
    Has,
    LetsGo,
    /// It doesn't get it yet.
    Waits,
}

impl Edge {
    /// Of two by the same thread at the same places, whether each circle with the other is one with this as well. A thread that it
    /// starts has all that came before it: so the later one is beside more threads. Of one that it waits for to end it has
    /// all: so the earlier one is. With another lock held it may be beside fewer.
    fn covers(&self, other: &Edge) -> bool {
        let count = |c: &Clock, n: usize| c.get(n).copied().unwrap_or(0);
        let (of, mine, others) = (self.thread, &self.first.family, &other.first.family);
        count(&self.second.family, of) >= count(&other.second.family, of)
            && (0..mine.len()).all(|n| n == of || count(mine, n) <= count(others, n))
            && self.guards.iter().all(|lock| other.guards.contains(lock))
    }

    /// Whether this thread can be between its two locks while the other is between its own.
    fn is_beside(&self, other: &Edge) -> bool {
        let is_before = |a: &Edge, b: &Edge| {
            let now = a.second.family.get(a.thread);
            now.is_some_and(|now| b.first.family.get(a.thread).is_some_and(|known| known >= now))
        };
        self.first.origin.thread != other.first.origin.thread
            && (self.is_virtual || other.is_virtual || !is_before(self, other) && !is_before(other, self))
    }
}

impl World {
    /// From now on it is noted which locks each thread takes while it has others. The world takes the same steps, more slowly.
    pub fn log_lock_order(&mut self) {
        let races = self.runtime.notes.races.get_or_insert_with(|| Arc::new(Races::only_of_locks()));
        Arc::make_mut(races).locks = Some(LockOrder::default());
    }

    /// Since [`World::log_lock_order`]: locks that threads take in opposite orders; of the same places in the code one circle, and first
    /// those that nothing rules out.
    pub fn lock_inversions(&self) -> Vec<LockInversion> {
        let Some(order) = self.runtime.notes.races.as_ref().and_then(|r| r.locks.as_ref()) else { return vec![] };
        let mut order = order.clone();
        self.adds_who_waits(&mut order);
        let mut search =
            Search { order: &order, found: vec![], known: HashMap::new(), counted: BTreeSet::new(), left: SEARCHES };
        let next = search.on_circles();
        for start in next.keys() {
            search.goes_on(&next, *start, &mut vec![(*start, None)]);
        }
        let shown = |(circle, guard, times): (Vec<&Edge>, Option<Lock>, u64)| {
            let of = circle.first().map_or((0, 0), |e| (e.first.origin.who.0, e.first.origin.who.1));
            LockInversion {
                of,
                acquisitions: circle.iter().map(|e| self.nested(&order, of, e)).collect(),
                guard: guard.map(|l| order.names.get(&l).cloned().unwrap_or_default()),
                times,
            }
        };
        let mut all: Vec<_> = search.found.into_iter().map(shown).collect();
        all.sort_by_key(|i| (i.guard.is_some(), i.acquisitions.iter().map(|a| a.acquired.origin.step).max()));
        all
    }

    /// Who waits for a lock of `java.util.concurrent` hasn't stored anything that says so. For a monitor it was noted.
    fn adds_who_waits(&self, order: &mut LockOrder) {
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                for (t, status, what, owner) in process.threads_waits() {
                    let who = (m, p, t);
                    let Some(stands) = process.stands_for_locks(t) else { continue };
                    let Some(thread) = self.runtime.notes.races.as_ref().and_then(|r| r.number_of(who)) else {
                        continue;
                    };
                    if what == 0 || owner.is_none() || status & super::rests::BLOCKED != 0 {
                        continue;
                    }
                    let family = self.runtime.notes.races.as_ref().map(|r| r.family(thread)).unwrap_or_default();
                    let origin = self.origin_now(process, who);
                    let Some(lock) = process.jvm().map(|j| j.serial(what)) else { continue };
                    order.notes(process, (m, p), thread, (origin, &stands, family), lock, Does::Waits);
                }
            }
        }
    }

    fn origin_now(&self, process: &Process, who: Who) -> Origin {
        let place = process.stands_in_own(who.2);
        Origin { who, step: self.runtime.steps, place, thread: process.thread_object(who.2) }
    }

    fn nested(&self, order: &LockOrder, of: (u32, u32), e: &Edge) -> Nested {
        let process = self.process_of(of);
        let taken = |h: &Held| {
            let shown = |at: &(u32, u32)| process.and_then(|p| p.place_shown(*at));
            let stack: Vec<String> =
                h.frames.iter().filter_map(shown).filter(|s| !s.starts_with('.') && !is_the_jvms(s)).collect();
            let own = h.origin.place.as_ref().and_then(shown).filter(|s| !is_the_jvms(s));
            let location = own.or(stack.first().cloned()).unwrap_or_default();
            let lock = order.names.get(&(of, h.lock)).cloned().unwrap_or_default();
            Taken { lock, origin: h.origin, location, stack }
        };
        let thread = self.name_then(e.second.origin).unwrap_or_default();
        Nested { thread, held: taken(&e.first), acquired: taken(&e.second) }
    }
}

/// Of what stands on a stack: no method, but what the JVM does itself, such as `the JVM's call of a class loader`.
fn is_the_jvms(shown: &str) -> bool {
    shown.starts_with("the JVM's ")
}

/// Where a circle's threads take their locks.
type Places = Vec<Both>;
/// The first lock's place and the second's.
type Both = [Option<(u32, u32)>; 2];

struct Search<'a> {
    order: &'a LockOrder,
    found: Vec<(Vec<&'a Edge>, Option<Lock>, u64)>,
    known: HashMap<(Places, bool), usize>,
    /// The threads, locks and places of each circle: the first and the last time that a thread was there are one.
    counted: BTreeSet<Vec<(Who, Option<Serial>, Both)>>,
    left: u32,
}

impl<'a> Search<'a> {
    /// After each lock those that are taken while it is held, without the locks that are on no circle.
    fn on_circles(&self) -> BTreeMap<Lock, BTreeSet<Lock>> {
        let mut next: BTreeMap<Lock, BTreeSet<Lock>> = BTreeMap::new();
        for (a, b) in self.order.edges.keys() {
            next.entry(*a).or_default().insert(*b);
        }
        // What has nothing after it goes, and then what has only had that; and the same from the other end.
        loop {
            let before = next.values().map(BTreeSet::len).sum::<usize>();
            let has_next: BTreeSet<Lock> = next.keys().copied().collect();
            next.values_mut().for_each(|all| all.retain(|l| has_next.contains(l)));
            let is_next: BTreeSet<Lock> = next.values().flatten().copied().collect();
            next.retain(|l, all| !all.is_empty() && is_next.contains(l));
            if next.values().map(BTreeSet::len).sum::<usize>() == before {
                return next;
            }
        }
    }

    /// Every circle is found from its least lock.
    fn goes_on(
        &mut self,
        next: &BTreeMap<Lock, BTreeSet<Lock>>,
        start: Lock,
        path: &mut Vec<(Lock, Option<&'a Edge>)>,
    ) {
        let at = path.last().expect("it begins with one").0;
        let order = self.order;
        for to in next.get(&at).into_iter().flatten() {
            if *to < start || *to != start && path.iter().any(|(l, _)| l == to) || *to != start && path.len() == THREADS
            {
                continue;
            }
            for edge in &order.edges[&(at, *to)] {
                if self.left == 0 {
                    return;
                }
                self.left -= 1;
                if !path.iter().filter_map(|p| p.1).all(|e| e.is_beside(edge)) {
                    continue;
                }
                path.push((*to, Some(edge)));
                match *to == start {
                    true => self.closes(start.0, path.iter().filter_map(|p| p.1).collect()),
                    false => self.goes_on(next, start, path),
                }
                path.pop();
            }
        }
    }

    fn closes(&mut self, of: (u32, u32), circle: Vec<&'a Edge>) {
        let pairs = || circle.iter().enumerate().flat_map(|(i, a)| circle[..i].iter().map(move |b| (a, b)));
        let shared = pairs().find_map(|(a, b)| a.guards.iter().find(|g| b.guards.contains(g)));
        let place = |e: &&Edge| [e.first.origin.place, e.second.origin.place];
        let is_new = self.counted.insert(circle.iter().map(|e| (e.first.origin.who, e.first.lock, place(e))).collect());
        let mut places: Places = circle.iter().map(place).collect();
        places.sort();
        match self.known.get(&(places.clone(), shared.is_some())) {
            Some(n) => self.found[*n].2 += is_new as u64,
            None => {
                self.known.insert((places, shared.is_some()), self.found.len());
                self.found.push((circle, shared.map(|g| (of, *g)), 1));
            }
        }
    }
}

impl Process {
    /// As a lock is called where threads wait for it.
    fn lock_shown(&self, lock: Option<Serial>) -> String {
        self.jvm().and_then(|j| j.by_serial(lock?)).map_or(String::new(), |at| self.place(at))
    }

    pub(super) fn stands_for_locks(&self, t: u32) -> Option<Stands> {
        let Some(Body::Jvm(b)) = self.threads.get(t).map(|t| &t.body) else { return None };
        let last = b.frames.len().saturating_sub(1);
        let frames = b.frames.iter().enumerate().rev();
        let frames: Vec<_> =
            frames.map(|(n, f)| (f.method, if n == last { f.at } else { f.at.saturating_sub(1) })).collect();
        let tries = frames.iter().take(8).any(|f| TRIES.iter().any(|does| self.method_name(f.0).starts_with(does)));
        let holder = self.thread_object(t);
        Some(Stands { holder, is_virtual: holder != b.object, tries, frames: Arc::new(frames) })
    }
}

/// With a time limit, too.
const TRIES: [&str; 3] = [
    "java/util/concurrent/locks/ReentrantLock.tryLock(",
    "java/util/concurrent/locks/ReentrantReadWriteLock$WriteLock.tryLock(",
    "java/util/concurrent/locks/ReentrantReadWriteLock$ReadLock.tryLock(",
];

#[cfg(test)]
mod tests {
    use crate::drive::history::History;
    use crate::drive::{java_machine, started, Ended, LockInversion, Point, Run, Wanted};
    use crate::memory::Memory;
    use crate::world::World;

    fn begun(program: &str, how: &[&str]) -> History {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut machine = java_machine("m0", Memory::named("plain").unwrap(), &classes, program).unwrap();
        machine.set_arguments(&how.iter().map(|s| s.to_string()).collect::<Vec<_>>());
        let mut world = World::default();
        world.add(started(machine).unwrap());
        History::new(world)
    }

    fn ran(program: &str, how: &[&str]) -> History {
        let mut h = begun(program, how);
        h.run(&Run::default()).unwrap();
        h
    }

    fn shown(i: &LockInversion) -> Vec<[String; 5]> {
        let class = |lock: &str| lock.split('@').next().unwrap().to_string();
        let one = |n: &super::Nested| {
            let (a, b) = (&n.held, &n.acquired);
            [n.thread.clone(), class(&a.lock), a.location.clone(), class(&b.lock), b.location.clone()]
        };
        i.acquisitions.iter().map(one).collect()
    }

    #[test]
    fn two_threads_that_take_two_locks_in_opposite_orders_are_found_though_the_run_ends() {
        let mut h = ran("LockOrder", &["monitors"]);
        assert_eq!(h.world().machines[0].console, b"closed\n");
        let found = h.lock_inversions(true).unwrap();
        assert_eq!(found.len(), 1);
        let object = "java.lang.Object";
        let both = shown(&found[0]);
        assert_eq!(
            both,
            [
                ["one", object, "LockOrder.ledgerFirst:64", object, "LockOrder.ledgerFirst:65"],
                ["two", object, "LockOrder.journalFirst:72", object, "LockOrder.journalFirst:73"],
            ]
        );
        let [a, b] = &found[0].acquisitions[..] else { panic!() };
        assert!(a.held.lock == b.acquired.lock && a.acquired.lock == b.held.lock && a.held.lock != b.held.lock);
        assert_eq!(a.held.stack[..2], ["LockOrder.ledgerFirst:64", "LockOrder.first:41"]);
        assert_eq!((found[0].guard.as_ref(), found[0].times), (None, 1));
        // In parts, the same.
        let mut analysis = h.analyze(&Wanted { lock_order_inversions: true, ..Wanted::default() }).unwrap();
        while !analysis.advance(10_000).unwrap() {}
        assert!(*analysis.world() == *h.world());
        assert_eq!(analysis.result().lock_inversions(true).unwrap(), found);
    }

    #[test]
    fn locks_of_java_util_concurrent_count_too() {
        let found = ran("LockOrder", &["locks"]).lock_inversions(false).unwrap();
        assert_eq!(found.len(), 1);
        let lock = "java.util.concurrent.locks.ReentrantLock$NonfairSync";
        assert_eq!(shown(&found[0])[1], ["two", lock, "LockOrder.second:48", lock, "LockOrder.second:49"]);
    }

    #[test]
    fn what_cannot_close_the_circle_is_left_out() {
        for way in ["tried", "joined", "same"] {
            assert_eq!(ran("LockOrder", &[way]).lock_inversions(true).unwrap(), [], "{way}");
        }
        let mut h = ran("LockOrder", &["guarded"]);
        assert_eq!(h.lock_inversions(false).unwrap(), []);
        let all = h.lock_inversions(true).unwrap();
        assert!(all.len() == 1 && all[0].guard.as_ref().is_some_and(|g| g.starts_with("java.lang.Object@")), "{all:?}");
    }

    /// What a thread did before it started another counts for nothing beside that one, and what it does there again afterwards does.
    #[test]
    fn locks_taken_again_after_a_thread_was_started_count() {
        for (way, times) in
            [("before", None), ("again", Some(1)), ("after", None), ("between", Some(1)), ("guarded", Some(1))]
        {
            let found = ran("LocksAgain", &[way]).lock_inversions(true).unwrap();
            assert_eq!(found.iter().map(|i| i.times).next(), times, "{way}: {found:?}");
        }
    }

    /// Of a run that did come to the deadlock.
    #[test]
    fn who_waits_for_the_second_lock_counts() {
        let found = ran("Embrace", &[]).lock_inversions(false).unwrap();
        assert_eq!(found.len(), 1);
        let mut threads: Vec<_> = found[0].acquisitions.iter().map(|a| a.thread.as_str()).collect();
        threads.sort();
        assert_eq!(threads, ["left-first", "right-first"]);
        // Not the JVM's own code for it.
        for n in &found[0].acquisitions {
            for taken in [&n.held, &n.acquired] {
                assert!(taken.location.starts_with("Embrace.lambda$main$"), "{}", taken.location);
                assert_eq!(taken.stack.first(), Some(&taken.location));
            }
        }
    }

    /// Each has its first lock before either asks for its second.
    #[test]
    fn who_is_parked_for_the_second_lock_counts_too() {
        let mut h = begun("LockOrder", &["locks"]);
        let mut hold = vec![];
        for (method, line) in [("first", 25), ("second", 49)] {
            let points = vec![(vec![], Point::Line(format!("LockOrder.{method}"), line))];
            let (ended, _) = h.run(&Run { points, hold: hold.clone(), ..Run::default() }).unwrap();
            let Ended::At(who, _) = ended else { panic!("{ended:?}") };
            hold.push(who);
        }
        h.run(&Run::default()).unwrap();
        assert_eq!(h.world().machines[0].console, b"");
        let found = h.lock_inversions(false).unwrap();
        assert_eq!(found.len(), 1);
        assert_eq!(shown(&found[0])[0][4], "LockOrder.first:25");
    }
}
