//! What a process is asked only if it is a JVM.

use crate::compiler::graph::Choice;
use crate::guest::{stop, Stop};
use crate::jvm::collect::{Collection, Collects, DeadLocal, GcAction, GcPlan, LIST};
use crate::jvm::collectors::Cause;
use crate::jvm::intrinsics::{Intrinsic, Way};
use crate::jvm::limits::Fails;
use crate::jvm::{self, Element, Jvm, Serial};
use crate::os::{Body, Process, Program, Thread};
use crate::quirks::Quirk;

impl Process {
    /// The JVM, and this thread of it if it hasn't ended.
    pub(super) fn jvm_thread(&self, t: u32) -> Option<(&Jvm, &jvm::Thread)> {
        match (&self.program, self.threads.get(t)) {
            (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => Some((j, t)),
            _ => None,
        }
    }

    pub(super) fn runs_mut(&mut self, t: u32) -> Option<(&mut Jvm, &mut jvm::Thread)> {
        match (&mut self.program, self.threads.get_mut(t)) {
            (Program::Jvm(j), Some(Thread { gone: false, body: Body::Jvm(t), .. })) => Some((j, t)),
            _ => None,
        }
    }

    /// See [`Jvm::freezes`].
    pub(super) fn freezes(&self, t: u32) -> Option<(i64, Vec<(u64, u8)>)> {
        self.jvm_thread(t).and_then(|(jvm, t)| jvm.freezes(t))
    }

    pub(super) fn has(&self, q: Quirk) -> bool {
        matches!(&self.program, Program::Jvm(j) if j.quirks.contains(&q))
    }

    /// One that Java's process doesn't wait for.
    pub(super) fn daemon(&self, t: usize) -> bool {
        matches!(&self.program, Program::Jvm(j) if j.is_daemon(t as u32))
    }

    /// Whether there can be a collection now. Each thread's stores are in memory before it stands still; and nobody is at
    /// the list of what was cleared.
    pub(super) fn stands_still(&self) -> bool {
        self.all_stop() && !self.monitors.locks.contains_key(&LIST)
    }

    /// Whether each of a JVM's threads is where HotSpot can stop it, and its stores are in memory.
    pub(super) fn all_stop(&self) -> bool {
        let stops = |t: &Thread| match (&self.program, &t.body) {
            (Program::Jvm(j), Body::Jvm(o)) if !t.gone => !o.frames.last().is_some_and(|f| j.is_in_own_code(f.method)),
            _ => true,
        };
        self.threads.iter().all(stops) && self.threads.numbers().all(|t| self.memory.at_rest(t))
    }

    /// Its classes get the new versions that this thread has read, and all see what it did until then.
    pub(super) fn changes(&mut self, t: u32) {
        let Program::Jvm(j) = &mut self.program else { return };
        let old = j.has_changed(t);
        for o in self.threads.iter_mut() {
            if let Body::Jvm(o) = &mut o.body {
                o.stands_in(&old);
            }
        }
        self.stops_all(t);
    }

    /// A debugger has it throw this as soon as it can.
    pub(crate) fn is_stopped_with(&mut self, t: u32, error: i64) {
        let Some((_, thread)) = self.runs_mut(t) else { return };
        thread.throws_after_this(error);
        if self.rules().stops_interrupt {
            self.is_interrupted_by(t, t);
        }
    }

    /// A debugger interrupts it.
    pub(crate) fn is_interrupted(&mut self, t: u32) {
        self.is_interrupted_by(t, t);
    }

    /// Of a JVM: how one of its intrinsics is done from the next call on; none: all of them.
    pub fn intrinsic(&mut self, which: Option<Intrinsic>, way: Way) -> bool {
        let Program::Jvm(j) = &mut self.program else { return false };
        let can = match which {
            Some(i) => j.can_have(i, way),
            None => way != Way::Compiled || j.flavour == super::Flavour::OpenJ9,
        };
        if can {
            j.has_intrinsic(which, way);
        }
        can
    }

    /// A collection that whoever drives asks for, if the JVM is set to have such ones and there can be one now.
    pub(super) fn collect_garbage(&mut self, soft: bool, now: i64) -> bool {
        let may = matches!(&self.program, Program::Jvm(j) if j.collects == Collects::Always) && self.stands_still();
        if may {
            let ring = self.collect_as_wished(soft, now);
            // On Android the thread for the heap's own work hands it on.
            if ring != 0 {
                let ring = self.joins_rings(self.reference_at(LIST), ring);
                self.stores_reference(LIST, ring);
                self.monitors.all_go_on(LIST);
            }
        }
        may
    }

    /// What the next collection would clear, in the order of its list.
    pub fn gc_candidates(&self, soft: bool) -> Vec<GcAction> {
        let mut p = self.clone();
        p.settle();
        match &p.program {
            Program::Jvm(j) => p.collection(j, soft, &j.wishes).goes,
            Program::Toy(_) | Program::Scripted(_) => vec![],
        }
    }

    /// The next collection leaves this object, and all that it leads to.
    pub fn keep(&mut self, object: Serial) -> bool {
        match &mut self.program {
            Program::Jvm(j) => j.class_of_object(object).is_some() && j.wishes.kept.insert(object),
            Program::Toy(_) | Program::Scripted(_) => false,
        }
    }

    /// This reference is the next on the list that the next collection makes, after those that were named before.
    pub fn prioritize_reference(&mut self, reference: Serial) -> bool {
        match &mut self.program {
            Program::Jvm(j) if j.class_of_object(reference).is_some() && !j.wishes.first.contains(&reference) => {
                j.wishes.first.push(reference);
                true
            }
            Program::Jvm(_) | Program::Toy(_) | Program::Scripted(_) => false,
        }
    }

    /// The locals of a thread that hold an object and that nothing reads any more.
    pub fn idle(&self, t: u32) -> Vec<DeadLocal> {
        match self.jvm_thread(t) {
            Some((j, t)) => t.idle(j),
            _ => vec![],
        }
    }

    /// Those of them whose objects a real JVM could collect at this step, if nothing but this thread has them.
    pub fn collectible_locals(&self, t: u32) -> Vec<DeadLocal> {
        match self.jvm_thread(t) {
            Some((j, t)) => t.collectible_locals(j),
            _ => vec![],
        }
    }

    /// The thread lets go of what such a local holds.
    pub fn forget_local(&mut self, t: u32, frame: u32, local: u32) -> bool {
        match self.runs_mut(t) {
            Some((j, t)) => t.forgets(j, frame, local),
            _ => false,
        }
    }

    /// A method of the JVM's is compiled: see [`Jvm::compile`].
    pub fn compile(&mut self, method: u32, entry: u32, number: u64) -> Result<u32, Stop> {
        match &mut self.program {
            Program::Jvm(j) => j.compile(&self.memory, method, entry, number),
            Program::Toy(_) | Program::Scripted(_) => stop("a compile, and no JVM"),
        }
    }

    /// See [`Jvm::compile_variants`].
    pub fn compile_variants(
        &self,
        method: u32,
        entry: u32,
        free: impl Fn(&Choice) -> bool,
        most: usize,
    ) -> Result<Vec<u64>, Stop> {
        match &self.program {
            Program::Jvm(j) => j.compile_variants(&self.memory, method, entry, free, most),
            Program::Toy(_) | Program::Scripted(_) => stop("a compile, and no JVM"),
        }
    }

    /// See [`Jvm::number_for`].
    pub fn number_for(&self, method: u32, entry: u32, way: impl FnMut(&Choice) -> u32) -> Result<u64, Stop> {
        match &self.program {
            Program::Jvm(j) => j.number_for(&self.memory, method, entry, way),
            Program::Toy(_) | Program::Scripted(_) => stop("a compile, and no JVM"),
        }
    }

    /// The same by C1.
    pub fn compile_quickly(&mut self, method: u32, entry: u32) -> Result<u32, Stop> {
        match &mut self.program {
            Program::Jvm(j) if j.flavour == crate::jvm::flavour::Flavour::Art => {
                stop("Android's baseline compile isn't modelled")
            }
            Program::Jvm(j) if !j.flavour.has_a_quick_compiler => stop("C1 is HotSpot's: OpenJ9 has one compiler"),
            Program::Jvm(j) => j.compile_quickly(method, entry),
            Program::Toy(_) | Program::Scripted(_) => stop("a compile, and no JVM"),
        }
    }

    /// Its compiled code is thrown away: who is in it goes on in the interpreter when it comes to a poll.
    pub fn discard(&mut self, method: u32) -> bool {
        if let Program::Jvm(j) = &mut self.program {
            j.discard(method)
        } else {
            false
        }
    }

    /// Whether the thread stands at a loop that was compiled, and is in the interpreter.
    pub fn can_osr(&self, t: u32) -> bool {
        match self.jvm_thread(t) {
            Some((j, t)) => t.can_go_over(j).is_some(),
            _ => false,
        }
    }

    pub fn osr_enter(&mut self, t: u32) -> bool {
        let does = match self.runs_mut(t) {
            Some((j, t)) => t.goes_over(j),
            _ => false,
        };
        if does && self.memory.is_mixed() {
            self.memory.set_code(t, crate::memory::hotspot::Runs::Compiled);
        }
        does
    }

    /// Looks for room for so many bytes in the heap, as HotSpot does: what nobody can reach goes first, and if that isn't
    /// enough, what only soft references lead to. With `gc:off` nothing is cleared, but what can't be reached is room too.
    /// Beside whether there is room: as `collect` gives it.
    pub(super) fn looks_for(&mut self, size: u64, now: i64) -> Result<(bool, i64), Stop> {
        let mut ring = 0;
        for soft in [false, true] {
            if let Program::Jvm(j) = &mut self.program {
                j.addresses.are_used_again |= !j.has_addresses(size);
            }
            let freed = |p: &Process| if let Program::Jvm(j) = &p.program { j.freed() } else { 0 };
            let before = freed(self);
            let more = self.collect(soft, &GcPlan::default(), Cause::NoRoom, now);
            ring = self.joins_rings(ring, more);
            let freed = freed(self) - before;
            let has_room = |j: &Jvm| j.fits(size) && j.has_addresses(size) && j.is_worth_it(freed);
            if matches!(&self.program, Program::Jvm(j) if has_room(j)) {
                return Ok((true, ring));
            }
        }
        match &self.program {
            // The heap would have the room.
            Program::Jvm(j) if j.fits(size) && !j.has_addresses(size) => Err(Stop(j.no_addresses(size))),
            Program::Jvm(_) | Program::Toy(_) | Program::Scripted(_) => Ok((false, ring)),
        }
    }

    fn reference_at(&self, at: u64) -> i64 {
        Element::Reference.loaded(self.memory.at(at, 4))
    }

    fn stores_reference(&mut self, at: u64, value: i64) {
        self.memory.fill(at, &self.memory.byte_order().bytes(Element::Reference.stored(value), 4));
    }

    /// See [`Jvm::joins_rings`].
    fn joins_rings(&mut self, one: i64, other: i64) -> i64 {
        let Program::Jvm(j) = &self.program else { return 0 };
        let (ring, stores) = j.joins_rings(one, other, |at| self.reference_at(at));
        stores.into_iter().for_each(|(at, value)| self.stores_reference(at, value));
        ring
    }

    /// What the thread stands before that can fail for want of something.
    pub fn can_fail_now(&self, t: u32) -> Option<Fails> {
        match self.jvm_thread(t) {
            Some((j, t)) => t.can_fail(j),
            _ => None,
        }
    }

    /// Lets that fail. False: there is nothing.
    pub fn fail(&mut self, t: u32) -> Result<bool, Stop> {
        if self.can_fail_now(t).is_none() {
            return Ok(false);
        }
        let (Program::Jvm(j), Body::Jvm(thread)) = (&mut self.program, &mut self.threads.living_mut(t).body) else {
            return Ok(false);
        };
        thread.fail(j, t)
    }

    /// Lets a thread throw an exception where it stands. False: it isn't at an instruction, but waits or enters a method.
    pub fn throw(&mut self, t: u32, class: &str, message: Option<String>) -> Result<bool, Stop> {
        let Some(Body::Jvm(thread)) = self.threads.get_mut(t).map(|t| &mut t.body) else { return Ok(false) };
        let Program::Jvm(j) = &mut self.program else { return Ok(false) };
        thread.throw(j, class, message)
    }

    pub(super) fn is_android(&self) -> bool {
        matches!(&self.program, Program::Jvm(j) if j.flavour == crate::jvm::flavour::Flavour::Art)
    }

    pub(super) fn collect_as_wished(&mut self, soft: bool, now: i64) -> i64 {
        let Program::Jvm(j) = &mut self.program else { return 0 };
        let wishes = std::mem::take(&mut j.wishes);
        self.collect(soft, &wishes, Cause::Asked, now)
    }

    fn collection(&self, j: &Jvm, soft: bool, wishes: &GcPlan) -> Collection {
        j.determine(&self.held_by_threads(), &self.away(), &self.memory, soft, wishes)
    }

    pub(super) fn held_by_threads(&self) -> Vec<(u32, &crate::jvm::Thread)> {
        let there = self.threads.numbered().filter(|(_, t)| !t.gone);
        there.filter_map(|(n, t)| if let Body::Jvm(t) = &t.body { Some((n, t)) } else { None }).collect()
    }

    /// Virtual threads that wait for a monitor or on one: the JVM holds them.
    pub(super) fn away(&self) -> Vec<i64> {
        self.monitors.all_waiters().map(|w| -w.who.0).collect()
    }

    /// What keeps the object at this address from being collected: the shortest way to it from outside the heap, a line
    /// for each holder, and the object last. Empty: nothing does. Soft references hold their objects.
    pub fn gc_root_path(&self, object: i64) -> Vec<String> {
        let mut p = self.clone();
        p.settle();
        let Program::Jvm(j) = &p.program else { return vec![] };
        let Some(n) = j.object_number(object) else { return vec![] };
        j.root_path(n, &p.held_by_threads(), &p.away(), &p.memory)
    }

    /// For each object of the JVM, whether a thread can still come to it, once all that was stored is in memory.
    pub(crate) fn reachable_objects(&self) -> Option<Vec<bool>> {
        self.jvm()?;
        let mut p = self.clone();
        p.settle();
        Some(p.jvm()?.reachable(&p.held_by_threads(), &p.away(), &p.memory))
    }

    /// `now`: by the clock on the wall, in nanoseconds. Gives the ring of cleared references on Android, and else null.
    fn collect(&mut self, soft: bool, wishes: &GcPlan, cause: Cause, now: i64) -> i64 {
        // What was stored before the threads stood still, all of them see after it.
        self.settle();
        let Program::Jvm(j) = &self.program else { return 0 };
        let Collection { stores, ring, used, unloaded, stays, .. } = self.collection(j, soft, wishes);
        // Whoever has a debugger call something may have objects that the program hasn't.
        let is_a_debuggers = |t: &Thread| matches!(&t.body, Body::Jvm(t) if t.is_in_a_debuggers_call(j));
        let gives_back = !self.threads.iter().any(|t| !t.gone && is_a_debuggers(t));
        let [began, now] = [self.since, now].map(|at| at.div_euclid(1_000_000));
        let when = (now - began, now);
        let mut has_notices = false;
        if let Program::Jvm(j) = &mut self.program {
            j.unloaded = unloaded;
            j.has_collected(used, cause, when);
            j.let_go_of_agreed();
            has_notices = j.has_notices();
        }
        for (at, value) in stores {
            self.stores_reference(at, value);
        }
        if gives_back {
            self.gives_back(&stays);
        }
        // Who tells the program of collections waits there too.
        if has_notices || self.memory.at(LIST, 4) != 0 {
            self.monitors.all_go_on(LIST);
        }
        ring
    }

    /// Forgets the objects that don't stay, with their memory, and what was kept by their addresses.
    fn gives_back(&mut self, stays: &[bool]) {
        let Program::Jvm(j) = &mut self.program else { return };
        for (from, to) in j.gives_back(stays) {
            self.memory.gives_back(from, to);
        }
        self.monitors.forgets(|at| j.was_collected(at as i64));
    }

    /// Whether the thread stands before two halves of a long, and either may be the first.
    pub fn may_begin_high(&self, t: u32) -> bool {
        matches!(self.threads.get(t), Some(Thread { body: Body::Jvm(t), .. }) if t.may_begin_high())
    }

    /// The elements of the thread's vector instruction that could go before the next one.
    pub fn others_of_vector(&self, t: u32) -> Vec<u32> {
        match self.threads.get(t) {
            Some(Thread { body: Body::Jvm(t), .. }) => t.others_of_vector(),
            _ => vec![],
        }
    }

    pub fn takes_of_vector(&mut self, t: u32, n: u32) -> bool {
        match self.threads.get_mut(t) {
            Some(Thread { body: Body::Jvm(t), .. }) => t.takes_of_vector(n),
            _ => false,
        }
    }

    pub fn begins_high(&mut self, t: u32) -> bool {
        let may = self.may_begin_high(t);
        if let Some(Thread { body: Body::Jvm(t), .. }) = self.threads.get_mut(t).filter(|_| may) {
            t.begins_high();
        }
        may
    }
}
