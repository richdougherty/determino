//! What a JVM tells of its threads while they all stand still: for `ThreadMXBean`.

use super::{Body, Process, Program, Thread};
use crate::guest::calls::Report;
use crate::jvm::loaders::told;
use crate::jvm::thread::Frame;
use crate::jvm::{self, Element, Init, Jvm, Kind};
use std::collections::BTreeSet;

const THREAD: &str = "java/lang/Thread";
const VIRTUAL: &str = "java/lang/VirtualThread";
const OWNABLE: &str = "java/util/concurrent/locks/AbstractOwnableSynchronizer";
/// What `threadStatus` says of who enters a monitor, and of who waits in `Object.wait`.
const ENTERS: i64 = 0x400;
const IN_WAIT: i64 = 0x100;
const PARKED: i64 = 0x200;
/// And of who waits no longer than for some time.
const TIMED: i64 = 0x20;
/// Of who runs.
const RUNS: i64 = 0x5;
/// Added to it for `ThreadInfo`.
const IN_NATIVE: i64 = 0x40_0000;

/// Where a virtual thread's frames are.
pub(crate) struct Stands<'a> {
    pub(crate) frames: &'a [Frame],
    pub(crate) slots: &'a [i64],
    /// So many of the frames, from the innermost out, are its own.
    pub(crate) own: usize,
    /// What it enters or waits on, or null.
    pub(crate) monitor: i64,
    /// The monitors that it has, by the frames.
    locked: &'a [(u32, i64)],
    /// Whether the innermost frame stands before what it does.
    is_before: bool,
}

/// What a thread waits for, and whose it is.
#[derive(Default)]
struct Waits {
    status: i64,
    what: i64,
    whose: i64,
}

impl Process {
    /// The words that the JVM reads one after the other.
    pub(crate) fn reports(&self, now: i64, about: Report) -> Vec<i64> {
        let Program::Jvm(j) = &self.program else { return vec![0] };
        match about {
            Report::Some { ids, depth, monitors, locks } => {
                let all = self.platform_threads(j);
                let asked: Vec<_> = match ids {
                    None => all.into_iter().map(Some).collect(),
                    Some((from, count)) => {
                        let ids = (0..count as u64).map(|i| self.memory.at(from + 8 * i, 8));
                        let of = |t: &&(u32, &jvm::Thread), id| self.word(j, t.1.object, THREAD, "tid") == id;
                        ids.map(|id| all.iter().find(|t| of(t, id)).copied()).collect()
                    }
                };
                let one = |t: Option<(u32, &jvm::Thread)>| match t {
                    None => vec![0],
                    Some(t) => self.tells_of(j, now, t, depth, monitors, locks),
                };
                [asked.len() as i64].into_iter().chain(asked.into_iter().flat_map(one)).collect()
            }
            Report::Circles { locks } => {
                let found = self.circles(j, locks);
                [found.len() as i64].into_iter().chain(found).collect()
            }
            Report::Snapshot { thread } => self.snapshot(j, thread),
        }
    }

    /// What a thread, or all together, have made in the heap, or run for: see [`Request::Spent`](crate::guest::Request).
    pub(crate) fn spent(&self, t: u32, of: i64, bytes: bool) -> Option<u64> {
        let Program::Jvm(j) = &self.program else { return None };
        let count = |n: u32| {
            let o = &self.threads[n as usize];
            if bytes {
                o.made
            } else {
                o.cycles
            }
        };
        match of {
            0 => Some(count(t)),
            -1 => Some((0..self.threads.len() as u32).map(count).sum()),
            id => {
                let all = self.platform_threads(j);
                all.into_iter().find(|o| self.word(j, o.1.object, THREAD, "tid") == id).map(|o| count(o.0))
            }
        }
    }

    pub(crate) fn platform_threads<'a>(&'a self, j: &'a Jvm) -> Vec<(u32, &'a jvm::Thread)> {
        let of = |(n, t): (u32, &'a Thread)| match t {
            Thread { gone: false, body: Body::Jvm(o), .. } => Some((n, o)),
            _ => None,
        };
        let lives = |t: &(u32, &jvm::Thread)| t.1.object != 0 && self.word(j, t.1.object, THREAD, j.handle()) != 0;
        (0..).zip(&self.threads).filter_map(of).filter(lives).collect()
    }

    /// A field of an object, as it is in memory.
    fn word_at(&self, j: &Jvm, object: i64, class: &str, name: &str) -> Option<u64> {
        let class = j.class_names.get(class).map(|c| &j.classes[*c as usize])?;
        class.fields.iter().find(|f| f.name == name).map(|f| object as u64 + f.at as u64)
    }

    pub(crate) fn word(&self, j: &Jvm, object: i64, class: &str, name: &str) -> i64 {
        let class = j.class_names.get(class).map(|c| &j.classes[*c as usize]);
        // Its own come after those of the classes above it, which may have the same names: Thread and VirtualThread have a `cont`.
        let Some(f) = class.and_then(|c| c.fields.iter().rfind(|f| f.name == name)) else { return 0 };
        let e = Element::of(&f.descriptor);
        let v = self.memory.at(object as u64 + f.at as u64, e.size());
        // A number stays without its sign.
        if e == Element::Reference {
            e.loaded(v)
        } else {
            v
        }
    }

    /// So many bytes of stack the maker of this Thread object asked for. 0: nothing.
    pub(super) fn stack_asked(&self, j: &Jvm, object: i64) -> u64 {
        self.held(j, object, "stackSize").max(0) as u64
    }

    /// What a Thread's `FieldHolder` has, which in 17 it has itself. 0 of one that isn't made yet.
    pub(crate) fn held(&self, j: &Jvm, object: i64, name: &str) -> i64 {
        let class = j.holder_class();
        let holder = if class == THREAD { object } else { self.word(j, object, THREAD, "holder") };
        if holder == 0 {
            0
        } else {
            self.word(j, holder, class, name)
        }
    }

    /// What a Thread object says of itself, in JVMTI's bits.
    pub(crate) fn status(&self, j: &Jvm, object: i64) -> i64 {
        j.state_of_status(self.held(j, object, "threadStatus"))
    }

    /// The Thread object of the platform thread that has a monitor.
    fn has_monitor(&self, monitor: i64) -> i64 {
        let who = self.monitors.locks.get(&(monitor as u64)).map_or(-1, |l| l.0 .0);
        match self.threads.get(usize::try_from(who).unwrap_or(usize::MAX)) {
            Some(Thread { body: Body::Jvm(o), .. }) => o.object,
            _ => 0,
        }
    }

    /// Of a lock that says whose it is.
    fn has_lock(&self, j: &Jvm, lock: i64) -> i64 {
        let ownable = j.class_names.get(OWNABLE).copied();
        let class = j.object(lock).ok().map(|o| o.class);
        let is = ownable.zip(class).is_some_and(|(above, class)| j.is_a(class, above));
        if is {
            self.word(j, lock, OWNABLE, "exclusiveOwnerThread")
        } else {
            0
        }
    }

    /// What `Thread.getState` goes by, in JVMTI's bits.
    pub(crate) fn status_of(&self, j: &Jvm, o: &jvm::Thread) -> i64 {
        self.waits_for(j, o).status
    }

    /// As HotSpot has it: who enters a monitor that is nobody's by now is called running.
    fn waits_for(&self, j: &Jvm, o: &jvm::Thread) -> Waits {
        const NOTHING: Waits = Waits { status: RUNS, what: 0, whose: 0 };
        let status = self.status(j, o.object);
        if o.current != o.object {
            // It carries a virtual thread, and is said to wait for that.
            return Waits { status: 0x191, what: o.current, whose: o.current };
        }
        if status & (ENTERS | IN_WAIT) != 0 {
            let what = o.monitor_ahead(j);
            let whose = self.has_monitor(what);
            return match what == 0 || (whose == 0 && status & ENTERS != 0) {
                true => NOTHING,
                false => Waits { status, what, whose },
            };
        }
        let what = if status & PARKED != 0 { self.word(j, o.object, THREAD, "parkBlocker") } else { 0 };
        Waits { status, what, whose: self.has_lock(j, what) }
    }

    fn tells_of(
        &self,
        j: &Jvm,
        now: i64,
        (n, o): (u32, &jvm::Thread),
        depth: i64,
        monitors: bool,
        locks: bool,
    ) -> Vec<i64> {
        let w = self.waits_for(j, o);
        let native = if self.calls.contains_key(&n) { IN_NATIVE } else { 0 };
        let mut told = vec![o.object, w.status | native, w.what, w.whose];
        for w in j.waits.get(&o.object).copied().unwrap_or_default() {
            // Who waits now has waited until now.
            let nanos = w.nanos + w.since.map_or(0, |since| now - since);
            told.extend([w.times as i64, if j.times_waits { nanos / 1_000_000 } else { -1 }]);
        }
        let most = if depth < 0 { usize::MAX } else { depth as usize };
        let frames: Vec<_> = o.frames_told(j).into_iter().take(most).collect();
        told.push(frames.len() as i64);
        told.extend(frames.iter().flat_map(|f| [f.1 as i64, f.2 as i64]));
        let mut has = vec![];
        let ahead = o.monitor_ahead(j);
        for (at, f) in frames.iter().enumerate().filter(|_| monitors) {
            // The innermost first. What the thread waits for isn't told where it is the first.
            let of = o.locked.iter().rev().filter(|l| l.0 == f.0).map(|l| l.1);
            let mut is_first = true;
            let of = of.filter(|m| {
                is_first &= *m == ahead;
                *m != ahead || (!is_first && j.flavour.tells_what_it_waits_for_again)
            });
            has.extend(of.flat_map(|m| [m, at as i64]));
            // OpenJ9 counts the monitor of a synchronized method that is still being entered.
            if let Some((_, m)) = o.method_ahead(j).filter(|m| m.0 == f.0 && j.flavour.tells_what_it_enters) {
                has.extend([m, at as i64]);
            }
        }
        told.push(has.len() as i64 / 2);
        told.extend(has);
        let mut has = vec![];
        if locks {
            let ownable = j.class_names.get(OWNABLE).copied();
            let is = |c: u32| ownable.is_some_and(|above| j.is_a(c, above));
            let all = j.objects.iter().filter(|l| is(l.class)).map(|l| l.at as i64);
            has.extend(all.filter(|l| self.word(j, *l, OWNABLE, "exclusiveOwnerThread") == o.object));
        }
        told.push(has.len() as i64);
        told.extend(has);
        told
    }

    /// Who carries it now, and its frames: the carrier's innermost, or those that were put away.
    pub(crate) fn stands<'a>(&'a self, jvm: &'a Jvm, at: i64) -> (Option<(u32, &'a jvm::Thread)>, Option<Stands<'a>>) {
        let continuation = self.word(jvm, at, VIRTUAL, "cont");
        let mut bodies = (0..).zip(&self.threads).filter_map(|(n, t)| match t {
            Thread { gone: false, body: Body::Jvm(o), .. } => Some((n, o)),
            _ => None,
        });
        let own = |o: &jvm::Thread| o.carries(continuation).filter(|n| *n > 0);
        let carrier = bodies.find(|(_, o)| o.current == at || own(o).is_some());
        if let Some((o, own)) = carrier.and_then(|(_, o)| Some((o, own(o)?))) {
            let monitor = o.monitor_ahead(jvm);
            return (
                carrier,
                Some(Stands {
                    frames: &o.frames,
                    slots: &o.slots,
                    own,
                    monitor,
                    locked: &o.locked,
                    is_before: o.first.is_none(),
                }),
            );
        }
        // HotSpot keeps the frames of one that waits by a chunk of its stack, and OpenJ9 by the continuation itself.
        let chunk = self.word(jvm, continuation, "jdk/internal/vm/Continuation", "tail");
        let away = [chunk, continuation].into_iter().find_map(|c| Some((c, jvm.put_away(c)?)));
        let away = away.map(|(c, (frames, slots, monitor))| Stands {
            frames,
            slots,
            own: frames.len(),
            monitor,
            locked: jvm.locked_away(c),
            is_before: false,
        });
        (carrier, away)
    }

    /// Of a thread that lives, and else nothing but 0: 1, its status, what it waits for and whose that is, and the thread
    /// that carries it; how many frames it has and each, and how many monitors and each with the number of its frame.
    fn snapshot(&self, j: &Jvm, thread: i64) -> Vec<i64> {
        let platform = self.platform_threads(j).into_iter().find(|t| t.1.object == thread);
        let (w, carrier, stands) = match platform {
            Some((_, o)) => {
                // Who carries a virtual thread runs, and hasn't that one's frames.
                let is_own = o.current == o.object;
                let own = o.own_frames();
                let is_before = own == o.frames.len() && o.first.is_none();
                let w = if is_own { self.waits_for(j, o) } else { Waits { status: RUNS, ..Waits::default() } };
                (w, 0, Some((&o.frames[..own], &o.locked[..], is_before, 0)))
            }
            None => {
                let Some(status) = self.virtual_status(j, thread) else { return vec![0] };
                let (carrier, stands) = self.stands(j, thread);
                // While it is on a carrier and runs, it does what that does.
                let status = match carrier {
                    Some((_, o)) if status == RUNS => self.status(j, o.object),
                    _ => status,
                };
                let monitor = stands.as_ref().map_or(0, |s| s.monitor);
                let w = match status & (ENTERS | IN_WAIT) != 0 {
                    true => Waits { status, what: monitor, whose: 0 },
                    false => {
                        let what = self.word(j, thread, THREAD, "parkBlocker");
                        Waits { status, what, whose: self.has_lock(j, what) }
                    }
                };
                (
                    w,
                    carrier.map_or(0, |c| c.1.object),
                    stands.map(|s| (s.frames, s.locked, s.is_before, s.frames.len() - s.own)),
                )
            }
        };
        let mut told = vec![1, w.status, w.what, w.whose, carrier];
        let Some((frames, locked, is_before, from)) = stands else { return [&told[..], &[0, 0]].concat() };
        let seen = j.frames_seen(frames, is_before, (from, frames.len()));
        told.push(seen.len() as i64);
        told.extend(seen.iter().flat_map(|(_, (m, at))| [*m as i64, *at as i64]));
        let released = j.version.snapshots_leave_out_released && w.status & IN_WAIT != 0;
        let holds = move |m: i64| !released || m != w.what;
        let of = |f: Option<u32>| locked.iter().rev().filter(move |l| Some(l.0) == f && holds(l.1)).map(|l| l.1);
        let has: Vec<_> = (0..).zip(&seen).flat_map(|(at, (f, _))| of(*f).flat_map(move |m| [m, at])).collect();
        told.push(has.len() as i64 / 2);
        told.extend(has);
        told
    }

    /// What a virtual thread's state is in the bits of a platform thread's status, or nothing of one that isn't started or
    /// has ended. The JDK numbers the states; they are those of 25, which is the first to ask.
    fn virtual_status(&self, j: &Jvm, thread: i64) -> Option<i64> {
        const SUSPENDED: i64 = 1 << 8;
        Some(match self.word(j, thread, VIRTUAL, "state") & !SUSPENDED {
            0 | 99 => return None,
            // PARKED and PINNED, and the same for a limited time.
            4 | 5 => 0x91 | PARKED,
            7 | 8 => 0x81 | TIMED | PARKED,
            // BLOCKED.
            13 => 0x1 | ENTERS,
            // WAIT, and that for a limited time.
            16 => 0x91 | IN_WAIT,
            18 => 0x81 | TIMED | IN_WAIT,
            _ => RUNS,
        })
    }

    /// The threads that wait, for no limited time, for an object that no thread can come to but those of them: nobody is left to wake
    /// them. Each with that object. A thread that `goes` counts as one that can still wake others.
    pub(crate) fn leaked(&self, goes: impl Fn(u32) -> bool) -> Vec<(u32, i64)> {
        let Some(j) = self.jvm() else { return vec![] };
        let waits = |(n, status, what, _): (u32, i64, i64, _)| {
            (status & 0x10 != 0 && status & TIMED == 0 && what != 0 && !goes(n)).then_some((n, what))
        };
        let mut leaked: Vec<(u32, i64)> = self.threads_waits().into_iter().filter_map(waits).collect();
        if leaked.is_empty() {
            return leaked;
        }
        let mut p = self.clone();
        p.settle();
        // What only the thread itself reads of its Thread object: whoever has that object doesn't come to the rest by it.
        let mut own: Vec<(u32, i64)> = vec![];
        for (n, _) in &leaked {
            let Some(Body::Jvm(t)) = self.threads.get(*n as usize).map(|t| &t.body) else { continue };
            for name in ["parkBlocker", "holder", "target", "threadLocals", "inheritableThreadLocals"] {
                if let Some(at) = self.word_at(j, t.object, THREAD, name) {
                    own.push((*n, Element::Reference.loaded(p.memory.at(at, 4))));
                    p.memory.fill(at, &[0; 4]);
                }
            }
        }
        loop {
            let is_leaked = |n: u32| leaked.iter().any(|l| l.0 == n);
            let live: Vec<_> = p.held_by_threads().into_iter().filter(|t| !is_leaked(t.0)).collect();
            let mut held = p.away();
            held.extend(own.iter().filter(|o| !is_leaked(o.0)).map(|o| o.1));
            let seen = j.reachable(&live, &held, &p.memory);
            let is_seen = |o: i64| j.object_number(o).is_none_or(|n| seen.get(n as usize) != Some(&false));
            let before = leaked.len();
            leaked.retain(|l| !is_seen(l.1));
            if leaked.len() == before {
                return leaked;
            }
        }
    }

    /// The numbers of what is open whose `FileDescriptor` the program can still come to, so that it can close it. What a `Cleaner` would
    /// do once a collection finds the object lost doesn't count.
    pub(crate) fn descriptors_held(&self) -> BTreeSet<u32> {
        const DESCRIPTOR: &str = "java/io/FileDescriptor";
        const CLEANABLE: &str = "jdk/internal/ref/CleanerImpl$PhantomCleanableRef";
        let mut p = self.clone();
        p.settle();
        let Program::Jvm(j) = &p.program else { return BTreeSet::new() };
        let of = |name: &str| j.class_names.get(name).copied();
        let (Some(descriptor), cleanable) = (of(DESCRIPTOR), of(CLEANABLE)) else { return BTreeSet::new() };
        let all =
            |class: Option<u32>| j.objects.iter().filter(move |o| Some(o.class) == class && o.kind == Kind::Instance);
        let action = cleanable.and_then(|c| j.classes[c as usize].fields.iter().find(|f| f.name == "action"));
        for (o, f) in all(cleanable).filter_map(|o| Some((o, action?))) {
            p.memory.fill(o.at + f.at as u64, &vec![0; Element::of(&f.descriptor).size() as usize]);
        }
        let seen = j.strongly_reachable(&p.held_by_threads(), &p.away(), &p.memory);
        let is_held = |at: u64| j.object_number(at as i64).is_some_and(|n| seen[n as usize]);
        // On Windows a file has a handle, and a socket still a number.
        let numbers = |at: u64| {
            let fields = j.classes[descriptor as usize].fields.iter().filter(|f| ["fd", "handle"].contains(&&*f.name));
            fields.map(move |f| (at + f.at as u64, Element::of(&f.descriptor).size()))
        };
        let held = all(Some(descriptor)).filter(|o| is_held(o.at)).flat_map(|o| numbers(o.at));
        held.filter_map(|(at, size)| u32::try_from(p.memory.at(at, size)).ok()).collect()
    }

    /// For whoever looks at a world: of each platform thread its number, JVMTI's bits of what it does, the object that
    /// it waits for or 0, and the number of the thread that has that object, if one has.
    pub(crate) fn threads_waits(&self) -> Vec<(u32, i64, i64, Option<u32>)> {
        let Program::Jvm(j) = &self.program else { return vec![] };
        let all = self.platform_threads(j);
        let number = |object: i64| all.iter().find(|t| object != 0 && t.1.object == object).map(|t| t.0);
        let waits = |(n, o): &(u32, &jvm::Thread)| {
            let w = self.waits_for(j, o);
            (*n, w.status, w.what, number(w.whose))
        };
        all.iter().map(waits).collect()
    }

    /// The platform threads that need a class which another is initializing: the thread, the class and the other. A JVM's
    /// own means say nothing of it: `Thread.getState` has them as RUNNABLE.
    pub(crate) fn classes_ahead(&self) -> Vec<(u32, String, u32)> {
        let Program::Jvm(j) = &self.program else { return vec![] };
        let ahead = |(n, o): (u32, &jvm::Thread)| {
            let (class, other) = o.class_ahead(j, n)?;
            Some((n, told(&j.classes[class as usize].name), other))
        };
        self.platform_threads(j).into_iter().filter_map(ahead).collect()
    }

    /// The classes that a thread is initializing, in the order in which they were loaded.
    pub(crate) fn initializes(&self, thread: u32) -> Vec<String> {
        let Program::Jvm(j) = &self.program else { return vec![] };
        let of = j.classes.iter().filter(|c| c.init == Init::By(thread));
        of.map(|c| told(&c.name)).collect()
    }

    /// The numbers of the threads that wait for one another in a circle, for monitors, for locks or for classes to be
    /// initialized. The last a JVM doesn't look for, so what `ThreadMXBean` finds is [`Process::circles`] alone.
    pub(crate) fn circle(&self) -> Vec<u32> {
        let Program::Jvm(j) = &self.program else { return vec![] };
        let threads = self.platform_threads(j);
        let found = self.circles(j, true);
        let mut all: Vec<u32> = threads.iter().filter(|t| found.contains(&t.1.object)).map(|t| t.0).collect();
        let classes = self.classes_ahead();
        if !classes.is_empty() {
            let next = |t: u32| {
                let class = classes.iter().find(|c| c.0 == t).map(|c| c.2);
                class.or_else(|| {
                    let w = self.waits_for(j, threads.iter().find(|x| x.0 == t)?.1);
                    // Who parks or waits for a limited time goes on by itself.
                    let has_end = w.status & TIMED != 0;
                    threads.iter().find(|x| !has_end && w.whose != 0 && x.1.object == w.whose).map(|x| x.0)
                })
            };
            for (first, ..) in &classes {
                let round: Vec<u32> = std::iter::successors(next(*first), |t| next(*t).filter(|_| t != first))
                    .take(threads.len())
                    .collect();
                if round.last() == Some(first) {
                    all.extend(round);
                }
            }
            all.sort_unstable();
            all.dedup();
        }
        all
    }

    /// The Thread objects of those who wait in a circle, and as HotSpot has it also of who waits for one of them and was
    /// looked at first; but nobody who was notified and still wants the monitor back.
    fn circles(&self, j: &Jvm, locks: bool) -> Vec<i64> {
        if j.flavour.tells_who_waits_for_a_circle {
            return self.leads_to_circles(j, locks);
        }
        let all: Vec<_> = self.platform_threads(j).into_iter().map(|t| t.1).filter(|o| o.current == o.object).collect();
        let next = |o: &jvm::Thread| {
            let enters = self.status(j, o.object) & ENTERS != 0 && !o.was_notified(j);
            let monitor = if enters { o.monitor_ahead(j) } else { 0 };
            let owner = match monitor {
                0 if locks => self.has_lock(j, self.word(j, o.object, THREAD, "parkBlocker")),
                0 => 0,
                m => self.has_monitor(m),
            };
            all.iter().position(|o| o.object == owner && owner != 0)
        };
        // In which round each was looked at.
        let mut seen = vec![None; all.len()];
        let mut found = vec![];
        for first in 0..all.len() {
            let mut path = vec![];
            let mut at = Some(first);
            while let Some(n) = at.filter(|n| seen[*n].is_none()) {
                seen[n] = Some(first);
                path.push(n);
                at = next(all[n]);
            }
            // Whoever waits for itself is no circle.
            if at.is_some_and(|n| seen[n] == Some(first) && path.len() > 1 && path.last() != Some(&n)) {
                found.extend(path.into_iter().map(|n| all[n].object));
            }
        }
        found
    }

    /// OpenJ9 tells of all that wait in a circle, or for one that does. It doesn't count who parks for a limited time.
    fn leads_to_circles(&self, j: &Jvm, locks: bool) -> Vec<i64> {
        let all: Vec<_> = self.platform_threads(j).into_iter().map(|t| t.1).filter(|o| o.current == o.object).collect();
        let next = |o: &jvm::Thread| {
            let status = self.status(j, o.object);
            let owner = match () {
                _ if status & ENTERS != 0 => self.has_monitor(o.monitor_ahead(j)),
                _ if locks && status & (PARKED | TIMED) == PARKED => {
                    self.has_lock(j, self.word(j, o.object, THREAD, "parkBlocker"))
                }
                _ => 0,
            };
            all.iter().position(|o| o.object == owner && owner != 0)
        };
        // Whose way hasn't ended after as many as there are goes round for ever.
        let has_no_end = |o: &&jvm::Thread| (0..all.len()).try_fold(*o, |o, _| next(o).map(|n| all[n])).is_some();
        all.iter().copied().filter(has_no_end).map(|o| o.object).collect()
    }
}
