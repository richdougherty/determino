//! The mutexes of a process's threads, and what a JVM's monitors are made of them: who has one, who waits to be notified on it,
//! who is woken when it is free; and what else a thread stands still for until another tells it: a permit to park, an
//! interrupt.
//!
//! What JVMs do differently there is in [`MonitorRules`].

use crate::guest::{Answer, MonitorActor, MonitorRules, Request, Stop};
use crate::memory::hotspot::Runs;
use crate::memory::{Fences, Key};
use crate::os::reservations::{self, Reservations, Word};
use crate::os::{stop, Body, Machine, Process, Program, Thread};
use determino_base::clock::{Clock, Deadline};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// Who has a mutex: a thread by its number; or a virtual thread, by the place of its object as a negative number, where
/// the JVM lets one keep its monitors when it leaves its carrier.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub struct Owner(pub i64);

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Waiter {
    pub who: Owner,
    /// How often it held the mutex.
    pub times: u32,
    /// The thread that stands still for it. None: a virtual thread that has left its carrier, or is about to.
    pub thread: Option<u32>,
    /// It looks from time to time whether the mutex is free. HotSpot 25 does so with a virtual thread that can't leave its
    /// carrier, where it enters a monitor; not after a notice.
    pub looks: bool,
}

/// Those who wait for a mutex, in HotSpot 25's way: who lets it go names the one who has waited longest, and until that
/// one has tried nobody else is woken. Anybody who comes by may still be quicker.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Queue {
    pub all: Vec<Waiter>,
    pub next: Option<Owner>,
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Monitors {
    /// Mutexes that are held, by address: by whom, and how many times.
    pub locks: BTreeMap<u64, (Owner, u32)>,
    /// Who waits to be notified on each mutex, the first the longest.
    pub waiting: BTreeMap<u64, Vec<Waiter>>,
    /// Who was notified and still waits, until the mutex is let go, where the JVM has that: in the order in which they wake.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub to_wake: BTreeMap<u64, Vec<Waiter>>,
    /// No longer among those, and without the mutex yet: how often each held it.
    pub woken: BTreeMap<Owner, u32>,
    /// Who waits for each mutex, where the JVM is one that keeps account of that.
    pub queues: BTreeMap<u64, Queue>,
    /// Mutexes that were let go while another thread stood before them. That thread may have tried by then, and HotSpot
    /// then keeps the monitor as more than a mark in its object for a while (inflated), or it may not. On Android also those
    /// that somebody waited on, and on x86 those of objects whose hash was asked for: they stay so until a collection.
    #[serde(default)]
    pub contended: BTreeSet<u64>,
    /// Which are kept for one thread, where the JVM does that.
    #[serde(default)]
    pub reservations: Reservations,
    /// By thread: who waited for the mutex that it has just let go, one of whom it is still to wake.
    pub wakes: BTreeMap<u32, Vec<u32>>,
    /// Threads that wait to be notified, and were woken though they weren't.
    pub roused: BTreeSet<u32>,
    /// Threads that were notified and don't know: see [`Machine::may_be_overlooked`].
    pub unaware: BTreeSet<u32>,
    /// The threads that have a permit to park.
    pub permits: BTreeSet<u32>,
    /// Threads that were interrupted and haven't taken note of it.
    pub interrupted: BTreeSet<u32>,
    /// Threads that another has suspended.
    #[serde(default, skip_serializing_if = "BTreeSet::is_empty")]
    pub suspended: BTreeSet<u32>,
}

impl Monitors {
    /// Those of objects that were collected: nobody can have them.
    pub(super) fn forgets(&mut self, was_collected: impl Fn(u64) -> bool) {
        self.locks.retain(|at, _| !was_collected(*at));
        self.waiting.retain(|at, _| !was_collected(*at));
        self.to_wake.retain(|at, _| !was_collected(*at));
        self.queues.retain(|at, _| !was_collected(*at));
        self.contended.retain(|at| !was_collected(*at));
        self.reservations.forgets(was_collected);
    }

    /// The thread has ended.
    pub(super) fn forgets_thread(&mut self, t: u32) {
        self.wakes.remove(&t);
        for of in [&mut self.roused, &mut self.unaware, &mut self.permits, &mut self.interrupted, &mut self.suspended] {
            of.remove(&t);
        }
    }

    pub fn is_held_by(&self, a: u64, who: Owner) -> bool {
        self.locks.get(&a).is_some_and(|l| l.0 == who)
    }

    /// Another's, that is.
    fn is_kept_from(&self, a: u64, who: Owner) -> bool {
        self.locks.get(&a).is_some_and(|l| l.0 != who)
    }

    /// All that wait for a mutex or on one, as far as there is an account of them.
    pub fn all_waiters(&self) -> impl Iterator<Item = &Waiter> {
        self.waiting.values().chain(self.to_wake.values()).flatten().chain(self.queues.values().flat_map(|q| &q.all))
    }

    /// Nobody is told, and all go on: who waits on what the JVM has for itself.
    pub fn all_go_on(&mut self, a: u64) {
        self.woken.extend(self.waiting.remove(&a).into_iter().flatten().map(|w| (w.who, w.times)));
    }

    /// Takes it from those that wait to be notified.
    fn no_longer_waits(&mut self, a: u64, who: Owner) {
        let all = self.waiting.get_mut(&a).expect("a thread waits until it is notified");
        let w = all.remove(all.iter().position(|w| w.who == who).expect("the same"));
        self.woken.insert(who, w.times);
        if all.is_empty() {
            self.waiting.remove(&a);
        }
    }

    /// Whom a notice on it is for, in their order. `which`: if not for all, for this one of those who wait.
    fn notified(&mut self, a: u64, all: bool, which: impl Fn(&[Waiter]) -> Option<usize>) -> Vec<Waiter> {
        let Some(w) = self.waiting.get_mut(&a) else { return vec![] };
        // Simple: nobody wakes for no reason.
        let told: Vec<_> = if all { std::mem::take(w) } else { which(w).map(|n| w.remove(n)).into_iter().collect() };
        if w.is_empty() {
            self.waiting.remove(&a);
        }
        self.woken.extend(told.iter().map(|w| (w.who, w.times)));
        told
    }

    /// The same where who is notified waits on: one goes before all who were told earlier, and all of them go behind those.
    fn is_to_wake_once_free(&mut self, a: u64, all: bool) {
        let Some(mut w) = self.waiting.remove(&a) else { return };
        let told = self.to_wake.entry(a).or_default();
        if all {
            return told.append(&mut w);
        }
        told.insert(0, w.remove(0));
        if !w.is_empty() {
            self.waiting.insert(a, w);
        }
    }

    /// The mutex was let go for good: the first who was notified and still waits wakes. Who wakes by itself meanwhile, and so
    /// looks no more whether it was notified, is passed over.
    fn wakes_one(&mut self, a: u64) {
        let Some(told) = self.to_wake.get_mut(&a) else { return };
        let still = told.iter().position(|w| !self.woken.contains_key(&w.who));
        let first = told.drain(..still.map_or(told.len(), |n| n + 1)).next_back().filter(|_| still.is_some());
        self.woken.extend(first.map(|w| (w.who, w.times)));
        if told.is_empty() {
            self.to_wake.remove(&a);
        }
    }

    /// It has woken by itself, and stands among those that wait until it has the mutex again.
    fn wakes_by_itself(&mut self, a: u64, who: Owner) {
        let all = [&self.waiting, &self.to_wake].into_iter().filter_map(|all| all.get(&a)).flatten();
        let times = all.into_iter().find(|w| w.who == who).expect("a thread waits until it wakes").times;
        self.woken.insert(who, times);
    }

    /// It has waited, and has the mutex again.
    fn has_waited(&mut self, a: u64, who: Owner) {
        for all in [&mut self.waiting, &mut self.to_wake] {
            let Some(w) = all.get_mut(&a) else { continue };
            w.retain(|w| w.who != who);
            if w.is_empty() {
                all.remove(&a);
            }
        }
    }

    /// It has the mutex now, and waits for it no more.
    fn has_come(&mut self, a: u64, who: Owner) {
        let Some(q) = self.queues.get_mut(&a) else { return };
        q.all.retain(|w| w.who != who);
        q.next = q.next.filter(|n| *n != who);
        if q.all.is_empty() {
            self.queues.remove(&a);
        }
    }

    /// It has tried, and waits: at the end of the queue, or where it is already. If it was the next, it no longer is.
    fn lines_up(&mut self, a: u64, w: Waiter) {
        let q = self.queues.entry(a).or_default();
        q.next = q.next.filter(|n| *n != w.who);
        if !q.all.iter().any(|o| o.who == w.who) {
            q.all.push(w);
        }
    }

    /// The mutex is free. Answers the virtual thread that is to be told so, or 0.
    pub(super) fn is_free(&mut self, a: u64, rules: MonitorRules) -> i64 {
        self.locks.remove(&a);
        let Some(q) = self.queues.get_mut(&a).filter(|q| rules.queues && q.next.is_none()) else { return 0 };
        let first = &q.all[0];
        q.next = Some(first.who);
        if first.thread.is_none() {
            -first.who.0
        } else {
            0
        }
    }

    /// The mutexes that are free, though virtual threads wait for them that nobody has told.
    fn freed(&self) -> impl Iterator<Item = u64> + '_ {
        self.queues.keys().copied().filter(|a| !self.locks.contains_key(a))
    }

    /// Whether who stands still for this mutex, now that it is free, is awake: if it was named, or looks by itself
    /// (simple: at any time). Where there is no account of who waits, anyone may be.
    fn is_turn_of(&self, a: u64, who: Owner, rules: MonitorRules) -> bool {
        // Without that fault a platform thread looks, too, if a virtual one waits.
        let some_virtual = |q: &Queue| q.all.iter().any(|w| w.who.0 < 0);
        let looks = |q: &Queue| {
            let waits = |w: &Waiter| w.who == who && (w.looks || (!rules.strands && who.0 >= 0 && some_virtual(q)));
            q.all.iter().any(waits)
        };
        self.queues.get(&a).is_none_or(|q| q.next.is_none_or(|n| n == who) || looks(q))
    }
}

/// By what a thread enters a monitor.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Enters {
    /// Nobody has it: by the few instructions that the interpreter or the compiler has for that.
    Free,
    /// By a compare-and-swap in the JVM, as its lock word isn't that of an ordinary one.
    InTheJvm,
    /// It is the thread's already, or kept for it.
    Again,
    /// The same with no locked instruction where others would have one: see [`Process::enters_again_without_a_lock`].
    AgainWithoutALock,
}

impl Machine {
    /// HotSpot 21 notifies in two steps: it takes the thread out of the wait set, and then writes down that it was
    /// notified. A thread that wakes by itself, by an interrupt or as its time is over, looks at both without the monitor.
    /// In between it finds itself neither waiting nor notified: it can throw, and nobody else gets the notice. Gives the
    /// thread that can overlook it like that, if this one stands before such a notice.
    pub fn may_be_overlooked(&self, p: u32, r: &Request) -> Result<Option<u32>, Stop> {
        let Request::Notify { at, all: false } = r else { return Ok(None) };
        let process = &self.processes[p as usize];
        if !process.rules().notifies_in_two_steps {
            return Ok(None);
        }
        let Some(t) = process.monitors.waiting.get(at).and_then(|w| w.first()).and_then(|w| w.thread) else {
            return Ok(None);
        };
        let wakes =
            self.next_request(p, t)?.is_some_and(|r| matches!(r, Request::Woken { .. }) && self.ready(p, t, &r));
        Ok(wakes.then_some(t))
    }
}

impl Process {
    pub(super) fn rules(&self) -> MonitorRules {
        match &self.program {
            Program::Jvm(j) => j.rules(),
            Program::Toy(_) | Program::Scripted(_) => MonitorRules::default(),
        }
    }

    /// As whom the thread takes mutexes.
    pub(crate) fn owner(&self, t: u32) -> Owner {
        let as_virtual = |t: &Thread| if let Body::Jvm(t) = &t.body { t.owns_as() } else { None };
        Owner(self.threads.get(t).and_then(as_virtual).map_or(t as i64, |v| -v))
    }

    /// Whether what it asks of a mutex, a permit or an interrupt can be done now. `over`: whether a time is there.
    pub(super) fn monitor_is_ready(&self, t: u32, r: &Request, over: impl Fn(&Option<Deadline>) -> bool) -> bool {
        let (m, memory) = (&self.monitors, &self.memory);
        let is_free = |a| !m.locks.contains_key(a);
        match r {
            // Who left it has gone on, and its mark in the object still says that it is taken.
            Request::Lock(a) | Request::TryLock(a, _) if memory.has_deferred_unlock(*a) => false,
            // On POWER it may not have heard yet that it is free.
            Request::Lock(a) | Request::Again(a) | Request::TryLock(a, _) | Request::TryAgain { at: a, .. }
                if is_free(a) && !memory.has_heard(t, *a) =>
            {
                false
            }
            // Who has it reserved is halted first, and all that it did is done then.
            Request::Lock(a) | Request::TryLock(a, MonitorActor::Code) if self.has_to_halt_another(t, *a) => false,
            Request::Lock(a) | Request::TryLock(a, MonitorActor::Code)
                if self.enters_by(t, *a) == Enters::AgainWithoutALock =>
            {
                true
            }
            Request::TryLock(a, MonitorActor::Code) => {
                m.is_kept_from(*a, self.owner(t))
                    || match self.enters_by(t, *a) {
                        Enters::Free => memory.can_enter(t, *a, false),
                        Enters::InTheJvm => memory.can_enter_in_the_jvm(t, *a),
                        Enters::Again | Enters::AgainWithoutALock => memory.can_enter(t, *a, true),
                    }
            }
            // It is still kept for the thread, and no other has to hear of it.
            Request::Unlock(a, MonitorActor::Code)
                if self.lock_word(*a) == (Word::Reserved { by: Some(t) })
                    && !self.leaves_a_kept_one_by_a_swap(t, *a) =>
            {
                true
            }
            Request::Unlock(a, MonitorActor::Code) if memory.ways_to_leave(t).is_some() => {
                self.ways_to_let_go(t, *a) > 0
            }
            // It lets it go once more, and still has it.
            Request::Unlock(a, MonitorActor::Code)
                if memory.reentrant_unlock_unordered()
                    && !(memory.has_store_buffers() && self.leaves_a_kept_one_by_a_swap(t, *a))
                    && m.locks.get(a).is_some_and(|l| l.1 > 1) =>
            {
                true
            }

            // The hash is in the object already.
            Request::Unbias(at) if self.is_android() && m.contended.contains(at) => true,

            // The rest are calls of the system: see [`Machine::ready`].
            _ if !memory.at_rest(t) => false,
            Request::Wait { at, .. } | Request::Unbias(at) => !self.has_to_halt_another(t, *at),
            Request::Lock(a) => {
                let who = self.owner(t);
                m.is_held_by(*a, who) || is_free(a) && m.is_turn_of(*a, who, self.rules())
            }
            Request::Woken { until, heeds, .. } => {
                let told = m.roused.contains(&t) || m.woken.contains_key(&self.owner(t));
                told || (*heeds && self.hears(t)) || over(until)
            }
            Request::Again(a) => is_free(a) && m.is_turn_of(*a, self.owner(t), self.rules()),
            Request::TakeFreed => m.freed().next().is_some(),
            Request::Park(until) => {
                let is_told = self.rules().interrupts_leave_no_permit && self.hears(t);
                is_told || m.permits.contains(&t) || m.roused.contains(&t) || over(until)
            }
            _ => true,
        }
    }

    /// OpenJ9 on x86 leaves a monitor that nobody has asked for by a plain store, in the interpreter and in compiled
    /// code: the stores before it can still wait when the thread goes on. HotSpot leaves one by a locked instruction,
    /// but for C2's code of JDK 21 where the monitor is `inflated` (a thread waits on it) and nobody stands in line for
    /// it: a store, and nothing behind it.
    /// `maybe`: it may be inflated since threads met at it before; then this is one of the two ways that it can go.
    fn leaves_by_a_store(&self, t: u32, inflated: bool, maybe: bool) -> bool {
        use crate::jvm::flavour::Flavour;
        let Program::Jvm(j) = &self.program else { return false };
        match j.flavour {
            Flavour::OpenJ9 => !inflated,
            Flavour::Art => false,
            Flavour::HotSpot => {
                let compiled =
                    self.jvm_thread(t).is_some_and(|(j, t)| t.runs(j) == crate::memory::hotspot::Runs::Compiled);
                (inflated || maybe) && !j.version.lists_held_monitors && compiled
            }
        }
    }

    /// Whether the thread enters a monitor that it has already with no locked instruction: HotSpot from JDK 25 looks
    /// at its own list of what it holds, where JDK 21 tries the object's mark first and fails. Not one that a thread
    /// waits on: there the try is made in both. OpenJ9's compiled code for x86 looks at the lock word, and its interpreter
    /// tries first.
    fn enters_again_without_a_lock(&self, t: u32, a: u64) -> bool {
        use crate::jvm::flavour::Flavour;
        let Program::Jvm(j) = &self.program else { return false };
        if self.is_biased() && self.lock_word(a) == (Word::Reserved { by: Some(t) }) {
            return true;
        }
        let is_marked = !self.monitors.waiting.contains_key(&a);
        match j.flavour {
            // On Android only an inflated one: there it is a count, and of a mark in the object each change is a
            // compare-and-swap. One that may be inflated counts as such: with no barrier a run can do all that it can with one.
            Flavour::Art => !self.memory.has_store_buffers() || self.monitors.contended.contains(&a),
            Flavour::HotSpot => is_marked && j.version.lists_held_monitors,
            Flavour::OpenJ9 => is_marked && self.memory.has_store_buffers() && self.runs(t) == Runs::Compiled,
        }
    }

    /// What runs the thread's method, as far as the memory's instructions hang on it.
    fn runs(&self, t: u32) -> Runs {
        let own = || self.jvm_thread(t).map_or(Runs::Interpreter, |(j, t)| t.runs(j));
        self.memory.runs(t).unwrap_or_else(own)
    }

    /// Whether the thread lets a monitor go that stays its own, or is kept for it, by a compare-and-swap: OpenJ9's
    /// interpreter from JDK 24 on, on x86 and POWER, and Android's runtime on x86 unless it is inflated. Otherwise a plain
    /// store does it, with no barrier.
    fn leaves_a_kept_one_by_a_swap(&self, t: u32, a: u64) -> bool {
        if self.is_android() {
            return !self.enters_again_without_a_lock(t, a);
        }
        let is_openj9_24 = matches!(&self.program, Program::Jvm(j)
            if j.version.leaves_kept_monitors_by_a_swap && reservations::has(j, &self.memory).is_some());
        is_openj9_24 && self.runs(t) == Runs::Interpreter
    }

    fn enters_by(&self, t: u32, a: u64) -> Enters {
        let is_its_own = self.monitors.is_held_by(a, self.owner(t));
        match self.lock_word(a) {
            Word::Flat if !is_its_own => Enters::Free,
            Word::Flat => self.enters_again(t, a),
            Word::Reserved { by: Some(by) } if by == t => self.enters_again(t, a),
            // A virtual thread took it on another carrier: see [`Process::is_moved`].
            Word::Reserved { by: Some(_) } if is_its_own => self.enters_again(t, a),
            Word::Learning { .. } | Word::Reserved { .. } => Enters::InTheJvm,
        }
    }

    fn enters_again(&self, t: u32, a: u64) -> Enters {
        if self.enters_again_without_a_lock(t, a) {
            Enters::AgainWithoutALock
        } else {
            Enters::Again
        }
    }

    pub(super) fn ways_to_let_go(&self, t: u32, a: u64) -> usize {
        let is_held_once = self.monitors.locks.get(&a).is_none_or(|l| l.1 == 1);
        let stays_its_own = !is_held_once || self.lock_word(a) == Word::Reserved { by: Some(t) };
        self.memory.ways_to_leave(t).filter(|_| !stays_its_own).unwrap_or(1)
    }

    /// Whether compiled code can go on and leave the monitor later: nobody waits for that.
    pub(super) fn can_let_go_later(&self, t: u32, a: u64) -> bool {
        let m = &self.monitors;
        m.locks.get(&a).is_some_and(|l| *l == (self.owner(t), 1))
            && self.lock_word(a) == Word::Flat
            && self.memory.can_put_off_leaving(t, m.waiting.contains_key(&a), self.may_leave_by_a_store(t, a))
            && !self.memory.has_deferred_unlock(a)
            && !m.queues.contains_key(&a)
            && self.wait_for(a).is_empty()
    }

    pub(super) fn may_leave_by_a_store(&self, t: u32, a: u64) -> bool {
        let m = &self.monitors;
        self.leaves_by_a_store(t, m.waiting.contains_key(&a), m.contended.contains(&a))
    }

    /// Does what the thread asked of a mutex, a permit or an interrupt. `way`: which of [`Machine::ways`].
    pub(super) fn asks_a_monitor(
        &mut self,
        t: u32,
        r: Request,
        way: usize,
        over: impl Fn(Deadline) -> bool,
    ) -> Result<Answer, Stop> {
        let who = self.owner(t);
        let answer = match r {
            Request::Lock(a) => {
                self.takes(t, a, 1);
                return Ok(Answer::Done);
            }
            Request::TryLock(a, by) => {
                let is_there = !self.monitors.is_kept_from(a, who);
                if is_there {
                    self.takes(t, a, 1);
                } else if by == MonitorActor::Code {
                    self.is_cancelled(a);
                }
                is_there as i64
            }
            Request::Unlock(a, by) => {
                // The JVM's own are of another kind, whose waiting threads nothing else wakes.
                let wait = if by == MonitorActor::Code { self.wait_for(a) } else { vec![] };
                match self.monitors.locks.get_mut(&a) {
                    Some((o, 1)) if *o == who => {
                        self.is_to_wake(t, wait);
                        self.lets_go(t, a, way)
                    }
                    Some((o, n)) if *o == who => {
                        *n -= 1;
                        if by == MonitorActor::Code && self.leaves_a_kept_one_by_a_swap(t, a) {
                            self.memory.fence_of(t, Fences::Full, 0);
                        }
                        0
                    }
                    _ => return stop("unlocking what the thread doesn't hold"),
                }
            }
            Request::Wakes => {
                let wakes = self.can_wake(t)[way];
                self.monitors.wakes.remove(&t);
                self.monitors.roused.extend(wakes);
                return Ok(Answer::Done);
            }
            Request::Wait { at: a, leaves } => {
                let Some((_, times)) = self.monitors.locks.get(&a).copied().filter(|l| l.0 == who) else {
                    return stop("waiting on what the thread doesn't hold");
                };
                self.is_inflated(a);
                if self.rules().wakes_when_let_go {
                    self.monitors.contended.insert(a);
                }
                self.is_to_wake(t, self.wait_for(a));
                let thread = (!leaves).then_some(t);
                self.monitors.waiting.entry(a).or_default().push(Waiter { who, times, thread, looks: false });
                self.lets_go(t, a, 0)
            }
            Request::Woken { at: a, heeds, .. } => {
                self.monitors.roused.remove(&t);
                let is_unaware = self.monitors.unaware.remove(&t);
                if heeds || is_unaware {
                    self.hear(t);
                }
                let was_notified = self.monitors.woken.contains_key(&who);
                match was_notified {
                    true => {}
                    false if self.rules().wakes_when_let_go => self.monitors.wakes_by_itself(a, who),
                    false => self.monitors.no_longer_waits(a, who),
                }
                (was_notified && !is_unaware) as i64
            }
            Request::Again(a) => {
                let times = self.monitors.woken.remove(&who).expect("it has been woken");
                self.monitors.has_waited(a, who);
                self.takes(t, a, times);
                return Ok(Answer::Done);
            }
            Request::TryAgain { at: a, leaves } if self.monitors.locks.contains_key(&a) => {
                if self.lines_up(leaves) {
                    let (thread, looks) = ((!leaves).then_some(t), who.0 < 0 && !leaves);
                    self.monitors.lines_up(a, Waiter { who, times: 1, thread, looks });
                }
                0
            }
            Request::TryAgain { at: a, .. } => {
                let times = self.monitors.woken.remove(&who).unwrap_or(1);
                self.monitors.has_waited(a, who);
                self.takes(t, a, times);
                1
            }
            Request::Notify { at, all } => {
                if !self.monitors.is_held_by(at, who) {
                    return stop("notifying on what the thread doesn't hold");
                }
                if self.rules().wakes_when_let_go {
                    self.monitors.is_to_wake_once_free(at, all);
                    return Ok(Answer::Words(vec![]));
                }
                let is_apart = self.rules().virtual_apart;
                let (at_all, memory) = (self.interrupted_at(), &self.memory);
                let is_interrupted = |w: &Waiter| memory.latest_value(t, -w.who.0 as u64 + at_all, 1) != 0;
                let which = |w: &[Waiter]| {
                    if !is_apart {
                        return Some(0);
                    }
                    let newest = w.iter().rposition(|w| w.thread.is_none() && !is_interrupted(w));
                    newest.or_else(|| w.iter().position(|w| w.thread.is_some()))
                };
                let told = self.monitors.notified(at, all, which);
                let numbers = told.iter().map(|w| w.thread.map_or(w.who.0, |t| t as i64)).collect();
                for w in told {
                    if self.lines_up(w.thread.is_none()) {
                        self.monitors.lines_up(at, w);
                    }
                }
                return Ok(Answer::Words(numbers));
            }
            Request::TakeFreed => {
                let free: Vec<_> = self.monitors.freed().collect();
                let told = free.into_iter().flat_map(|a| self.monitors.queues.remove(&a).expect("one of them").all);
                return Ok(Answer::Words(told.map(|w| w.who.0).collect()));
            }
            Request::Holds(a) => self.monitors.is_held_by(a, who) as i64,
            Request::Park(until) => {
                self.monitors.roused.remove(&t);
                // OpenJ9, and HotSpot on Windows, look at an absolute time before they look for the permit, and leave that
                // if the time is over. A thread that was there before it was over could as well have come late.
                let is_late = until.is_some_and(|u| u.clock == Clock::Real && over(u));
                let leaves_it = is_late && self.rules().looks_at_the_time_first;
                if !leaves_it && self.monitors.permits.remove(&t) {
                    self.memory.take(t, Key::Permit(t));
                } else if self.rules().interrupts_leave_no_permit {
                    self.hear(t);
                }
                return Ok(Answer::Done);
            }
            Request::Unpark(o) => {
                if self.is_living(o) {
                    self.monitors.permits.insert(o);
                }
                self.memory.release_key(t, Key::Permit(o));
                return Ok(Answer::Done);
            }
            Request::Unbias(a) => {
                self.is_cancelled(a);
                if self.is_android() && self.memory.has_store_buffers() {
                    self.monitors.contended.insert(a);
                }
                return Ok(Answer::Done);
            }
            Request::Interrupt(o) => {
                self.interrupts(t, o);
                return Ok(Answer::Done);
            }
            Request::ClearInterrupt => {
                self.monitors.interrupted.remove(&t);
                return Ok(Answer::Done);
            }
            _ => unreachable!("it is of a monitor"),
        };
        Ok(Answer::Word(answer))
    }

    fn takes(&mut self, t: u32, a: u64, times: u32) {
        self.is_moved(t, a);
        let (who, by) = (self.owner(t), self.enters_by(t, a));
        self.notes_an_enter(t, a);
        self.monitors.locks.entry(a).or_insert((who, 0)).1 += times;
        match by {
            Enters::Free => self.memory.enter(t, a),
            Enters::InTheJvm => self.memory.enter_in_the_jvm(t, a),
            Enters::Again | Enters::AgainWithoutALock => self.memory.enters_again(t),
        }
        self.monitors.has_come(a, who);
    }

    /// The mutex is free. Answers the virtual thread that is to be told so, or 0.
    pub(super) fn lets_go(&mut self, t: u32, a: u64, way: usize) -> i64 {
        // Who waits on it has made it more than a mark in its object.
        let inflated = self.monitors.waiting.contains_key(&a);
        if !self.wait_for(a).is_empty() {
            self.monitors.contended.insert(a);
        }
        self.is_moved(t, a);
        match self.lock_word(a) {
            Word::Reserved { .. } if self.leaves_a_kept_one_by_a_swap(t, a) => self.memory.fence_of(t, Fences::Full, 0),
            // Nobody else hears of it: see [`crate::memory::Memory::hands_over`].
            Word::Reserved { .. } => {}
            // By a compare-and-swap in the JVM, as one that is inflated.
            word @ Word::Flat | word @ Word::Learning { .. } => {
                self.memory.leave(t, a, way, inflated || word != Word::Flat)
            }
        }
        let told = self.monitors.is_free(a, self.rules());
        self.monitors.wakes_one(a);
        told
    }

    /// Whether there is an account of a thread that waits for a mutex. `leaves`: a virtual one that leaves its carrier.
    fn lines_up(&self, leaves: bool) -> bool {
        self.rules().queues || self.rules().virtual_apart && leaves
    }

    /// Where a thread's object says that it is interrupted, from its beginning.
    fn interrupted_at(&self) -> u64 {
        match &self.program {
            Program::Jvm(j) => j.interrupted_at(),
            Program::Toy(_) | Program::Scripted(_) => 0,
        }
    }

    /// The threads that stand still until this mutex is free. Where the JVM keeps account of who is next, that one alone.
    fn wait_for(&self, a: u64) -> Vec<u32> {
        if let Some(q) = self.monitors.queues.get(&a).filter(|_| self.rules().queues) {
            let next = q.all.iter().find(|w| q.next.is_none_or(|n| n == w.who));
            return next.and_then(|w| w.thread).into_iter().collect();
        }
        let waits = |t: &u32| matches!(self.next(self.threads.living(*t)), Ok(Some(Request::Lock(b) | Request::Again(b))) if a == b);
        self.living.iter().copied().filter(waits).collect()
    }

    fn is_to_wake(&mut self, t: u32, all: Vec<u32>) {
        if !all.is_empty() && self.rules().wakes_too_late {
            self.monitors.wakes.insert(t, all);
        }
    }

    /// Whom the thread can wake now, that has let a mutex go: HotSpot chooses one before it does, and wakes it after. By
    /// then that one may have had the mutex by itself, and wait to be notified on this or another: it wakes from that. Or
    /// nothing comes of it.
    pub(super) fn can_wake(&self, t: u32) -> Vec<Option<u32>> {
        let all = self.monitors.wakes.get(&t).map_or(&[][..], |w| w);
        let waits = |t: &&u32| {
            let r = self.threads.get(**t).map(|t| self.next(t));
            let told = self.monitors.woken.contains_key(&self.owner(**t));
            !told && matches!(r, Some(Ok(Some(Request::Woken { heeds: true, .. }))))
        };
        let wait: Vec<_> = all.iter().filter(waits).map(|t| Some(*t)).collect();
        let else_ = (wait.len() < all.len()).then_some(None);
        else_.into_iter().chain(wait).collect()
    }

    fn interrupts(&mut self, t: u32, o: u32) {
        self.memory.release_key(t, Key::Interrupt(o));
        if !self.is_living(o) {
            return;
        }
        self.monitors.interrupted.insert(o);
        if !self.rules().interrupts_leave_no_permit {
            self.monitors.permits.insert(o);
            self.memory.release_key(t, Key::Permit(o));
        }
    }

    /// The same as the JVM does it, with what the thread's object says of it.
    pub(super) fn is_interrupted_by(&mut self, t: u32, o: u32) {
        if let Some((_, thread)) = self.jvm_thread(o) {
            let at = thread.object as u64 + self.interrupted_at();
            let old = self.memory.latest_value(t, at, 1);
            self.memory.swap(t, at, 1, old, 1);
        }
        self.interrupts(t, o);
    }

    /// Whether a wait, a park or a sleep of it ends: it was interrupted, or stopped.
    pub(super) fn hears(&self, t: u32) -> bool {
        self.monitors.interrupted.contains(&t) || self.jvm_thread(t).is_some_and(|(_, t)| t.is_stopped())
    }

    /// It was suspended, and doesn't go on from here. HotSpot's thread goes on in a native method, but enters no monitor.
    pub(super) fn keeps_still(&self, t: u32, r: &Request) -> bool {
        if !self.monitors.suspended.contains(&t) {
            return false;
        }
        let Some((j, o)) = self.jvm_thread(t) else { return false };
        use Request::{Again, Lock, TryAgain, TryLock};
        let enters = matches!(r, Lock(_) | Again(_) | TryLock(..) | TryAgain { .. });
        // The JVM stops no thread in code that it has in the place of a method.
        let can = !o.frames.last().is_some_and(|f| j.is_in_own_code(f.method));
        enters || can && (!self.rules().stops_interrupt || o.stands_in_java(j))
    }

    /// Who is woken by an interrupt has seen what the interrupting thread had: a mutex goes from one to the other.
    pub(super) fn hear(&mut self, t: u32) {
        if self.monitors.interrupted.contains(&t) {
            self.memory.take(t, Key::Interrupt(t));
        }
    }
}
