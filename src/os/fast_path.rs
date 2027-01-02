//! Many steps of one thread done in one go.
//!
//! Nearly all steps of a program are a thread's own work, loads and stores. Each by itself goes from the world through the machine
//! and its process to the thread, and its answer comes back the same way. Whoever gives a thread a turn of many steps
//! can have it do those in one loop.
//!
//! It is the same run, step for step, as only this thread acts in the loop, and it does what [`World::step`] does with
//! [`Step::Thread`]. It ends before whatever is something else: a lock, a fence, the kernel, a load that has to wait. So it is
//! for a driver that would do no other step in between, and never for one that asks what can happen.
//!
//! [`World::step`]: crate::world::World::step
//! [`Step::Thread`]: crate::world::Step::Thread

use crate::guest::{Answer, Request, Stop};
use crate::jvm::thread::AtOnce;
use crate::jvm::Jvm;
use crate::memory::{Memory, Order};
use crate::os::{Body, Machine, Program};

/// Says so of some addresses.
pub(crate) type IsOne<'a> = dyn Fn(&Jvm, u64) -> bool + 'a;

/// What a stretch may do, and where.
pub(crate) struct Stretch<'a> {
    pub(crate) most: u64,
    /// Loads and stores too, and not only the thread's own work.
    pub(crate) memory: bool,
    /// So many stores of the thread may wait at most.
    pub(crate) room: usize,
    /// It ends when a class was defined.
    pub(crate) defines: bool,
    /// Asked of each method that the thread comes to: a false one ends it there.
    pub(crate) through: &'a mut dyn FnMut(&Jvm, u32) -> bool,
    /// It ends before a load or a store of an address of which this says so.
    pub(crate) before: Option<&'a IsOne<'a>>,
    /// Where its stores and the objects it makes are written down, for whoever observes.
    pub(crate) notes: Option<&'a mut Vec<Noted>>,
}

/// A step of a stretch that stored a value or made objects.
pub(crate) struct Noted {
    /// The how manieth step of the stretch it was, from 1.
    pub(crate) step: u64,
    /// Method and place in it before the step, as far as the thread stood in one.
    pub(crate) place: Option<(u32, u32)>,
    /// The thread's Thread object then.
    pub(crate) thread: i64,
    pub(crate) stored: Option<u64>,
    /// The objects it made: from which one on in the JVM's list, and up to which.
    pub(crate) made: (crate::jvm::Serial, crate::jvm::Serial),
}

/// The memory of a stretch's thread. What has to be noted is done as a step by itself.
struct Own<'a> {
    memory: &'a mut Memory,
    thread: u32,
    loads: bool,
    stores: bool,
    room: usize,
    through: &'a mut dyn FnMut(&Jvm, u32) -> bool,
}

impl AtOnce for Own<'_> {
    #[inline]
    fn loads(&self, _jvm: &Jvm, at: u64, size: u8) -> Option<i64> {
        if self.loads {
            self.memory.loaded_at_once(self.thread, at, size)
        } else {
            None
        }
    }

    #[inline]
    fn stores(&mut self, _jvm: &Jvm, at: u64, size: u8, value: i64) -> bool {
        self.stores && self.memory.stored_at_once(self.thread, at, size, value, self.room)
    }

    fn has_ordered_stores(&self) -> bool {
        self.stores && self.memory.keeps_stores_in_order()
    }

    fn has_nothing_to_fence(&self) -> bool {
        self.stores && self.memory.has_nothing_to_fence(self.thread)
    }

    // Who notes stores notes new objects.
    fn makes_objects(&self) -> bool {
        self.stores
    }

    #[inline]
    fn enters(&mut self, jvm: &Jvm, method: u32) -> bool {
        (self.through)(jvm, method)
    }

    fn copies(&mut self, from: u64, to: u64, bytes: u64) -> bool {
        self.loads && self.stores && self.memory.copied_at_once(from, to, bytes)
    }
}

/// The same, where each address is asked about first. A type of its own, as a question at each access, even whether there is one to
/// ask, made every run a tenth slower.
struct Asking<'a> {
    own: Own<'a>,
    before: &'a IsOne<'a>,
}

impl AtOnce for Asking<'_> {
    fn loads(&self, jvm: &Jvm, at: u64, size: u8) -> Option<i64> {
        if (self.before)(jvm, at) {
            None
        } else {
            self.own.loads(jvm, at, size)
        }
    }

    fn stores(&mut self, jvm: &Jvm, at: u64, size: u8, value: i64) -> bool {
        !(self.before)(jvm, at) && self.own.stores(jvm, at, size, value)
    }

    fn has_ordered_stores(&self) -> bool {
        self.own.has_ordered_stores()
    }

    fn has_nothing_to_fence(&self) -> bool {
        self.own.has_nothing_to_fence()
    }

    fn makes_objects(&self) -> bool {
        self.own.makes_objects()
    }

    fn enters(&mut self, jvm: &Jvm, method: u32) -> bool {
        self.own.enters(jvm, method)
    }
}

impl Machine {
    /// How many steps it was: none, where the thread stands before something else.
    pub(crate) fn stretch(&mut self, p: u32, t: u32, mut of: Stretch) -> Result<u64, Stop> {
        // Another thread's call of the kernel that is half done can hold this one up.
        if self.halves().next().is_some() {
            return Ok(0);
        }
        let Some(process) = self.processes.get_mut(p as usize) else { return Ok(0) };
        let memory = &mut process.memory;
        // A mixed memory is told after each step what the thread runs, but not while it doesn't matter.
        let is_told = memory.is_mixed() && !memory.is_in_order();
        if process.monitors.wakes.contains_key(&t) || process.monitors.suspended.contains(&t) || is_told {
            return Ok(0);
        }
        let Some(thread) = process.threads.get_mut(t).filter(|t| !t.gone) else { return Ok(0) };
        let (Program::Jvm(jvm), Body::Jvm(body)) = (&mut process.program, &mut thread.body) else { return Ok(0) };
        // On POWER a barrier before a load or a store is a step of its own. Plain ones have none.
        let is_power = memory.power().is_some();
        let in_one = |order| of.memory && (!is_power || order == Order::Plain);
        let passes = |jvm: &Jvm, at| of.before.is_none_or(|is_one| !is_one(jvm, at));
        let classes = jvm.classes.len();
        let (used, mut n, mut last, mut done) = (jvm.used, 0, None, Ok(()));
        while n < of.most && body.has_begun() && !(of.defines && jvm.classes.len() > classes) {
            let method = body.frames.last().map(|f| f.method);
            if method != last {
                if !method.is_some_and(|m| (of.through)(jvm, m)) {
                    break;
                }
                last = method;
            }
            let objects = jvm.next_serial();
            let (loads, stores) = (of.memory, of.memory && of.notes.is_none());
            let own = Own { memory: &mut *memory, thread: t, loads, stores, room: of.room, through: &mut *of.through };
            n += match of.before {
                Some(before) => body.moves(jvm, of.most - n, Asking { own, before }),
                None => body.moves(jvm, of.most - n, own),
            };
            let place = match body.frames.last() {
                Some(f) if body.first.is_none() => Some((f.method, f.at)),
                _ => None,
            };
            let mut noted = Noted { step: n, place, thread: 0, stored: None, made: (objects, jvm.next_serial()) };
            noted.thread = if body.current != 0 { body.current } else { body.object };
            if n == of.most {
                if let Some(all) = of.notes.as_mut().filter(|_| noted.made.0 < noted.made.1) {
                    all.push(noted);
                }
                break;
            }
            let answer = if body.is_at_a_plain_one(jvm) {
                Answer::Own
            } else {
                match body.next(jvm) {
                    Ok(Request::Own) => Answer::Own,
                    Ok(Request::Load { at, size, order, base, leads, address })
                        if in_one(order)
                            && passes(jvm, at)
                            && memory.space.is_there(at, size as u64)
                            && memory.ways_to_load(t, at, size, order, base, address) > 0 =>
                    {
                        let (value, known) = memory.read(t, at, size, order, base, leads, address, 0);
                        Answer::Read(value, known)
                    }
                    Ok(Request::Store { at, size, value, order, address, known })
                        if in_one(order)
                            && passes(jvm, at)
                            && memory.space.is_there(at, size as u64)
                            && memory.waiting(t).len() < of.room
                            && memory.ways_to_store(t, at, size, order, address, known) > 0 =>
                    {
                        memory.write(t, at, size, value, order, address, known, 0);
                        noted.stored = Some(at);
                        Answer::Done
                    }
                    _ => break,
                }
            };
            done = body.done(jvm, t, answer);
            memory.set_streams(t, body.streams());
            if done.is_err() {
                break;
            }
            n += 1;
            (noted.step, noted.made.1) = (n, jvm.next_serial());
            if let Some(all) = of.notes.as_mut().filter(|_| noted.stored.is_some() || noted.made.0 < noted.made.1) {
                all.push(noted);
            }
            // What it stored into a mapped file is in the file with the same step.
            if memory.space.is_touched() {
                break;
            }
        }
        thread.made += jvm.used.saturating_sub(used);
        let cycles = self.counter.pace.saturating_mul(n);
        thread.cycles = thread.cycles.saturating_add(cycles);
        self.counter.goes_by(cycles);
        self.write_mapped_stores();
        done.map(|_| n)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::{java_machine, started, Point, Run};
    use crate::world::{Step, World};

    /// A loop, in the thread's inner loop: a load, a store, a call or a return that ends it costs several times as much as one that
    /// doesn't. Memory with more than one way for a load has each asked for.
    #[test]
    fn a_threads_inner_loop_goes_on_past_plain_loads_and_stores() {
        for (memory, goes_on) in [("plain", true), ("x86", true), ("views", false), ("arm", false)] {
            let steps = inner_steps(memory, "Loop", &LOOP, &mut |_, _| true);
            assert_eq!(steps == 5000, goes_on, "{memory}: {steps}");
        }
    }

    #[test]
    fn a_threads_inner_loop_goes_on_past_calls_and_returns() {
        // The first time, each call is still to be resolved.
        assert_eq!(inner_steps("x86", "CallingLoop", &CALLING, &mut |_, _| true), 5000);
        // It ends before a method that whoever drives doesn't let it through.
        let mut through = |jvm: &Jvm, m: u32| !jvm.methods[m as usize].name.starts_with("CallingLoop.twice");
        assert!((1..100).contains(&inner_steps("x86", "CallingLoop", &CALLING, &mut through)));
    }

    #[test]
    fn a_threads_inner_loop_goes_on_past_the_elements_of_an_arraycopy() {
        // Some steps after the call it has checked what it copies.
        assert_eq!(most_inner_steps("CopyingLoop", 6), 5000);
    }

    #[test]
    fn a_threads_inner_loop_goes_on_past_a_checksum_a_hash_code_and_what_is_inflated() {
        for line in [16, 17, 18] {
            assert_eq!(most_inner_steps("ScanningLoop", line), 5000, "{line}");
        }
    }

    /// A call of a method with code in its place, native or not, doesn't end it, nor does the beginning of a copy.
    #[test]
    fn a_threads_inner_loop_goes_on_past_calls_of_methods_with_intrinsics() {
        // From the third time on: before, classes are loaded and calls resolved.
        let steps = inner_steps("plain", "BriefCalls", &[7, 8, 7, 8, 7], &mut |_, _| true);
        assert_eq!(steps, 5000);
    }

    /// The elements of a copy are moved all at once in the inner loop: it is the same run as one that does each step by itself.
    #[test]
    fn a_copy_of_many_elements_at_once_is_the_same_as_step_by_step() {
        let m = is_the_same_step_by_step("MovesWithin", Point::Method("java.lang.System.arraycopy".into()), 60);
        assert_eq!(m, include_str!("../../tests/guests/MovesWithin.expected"));
    }

    /// A volatile load, Unsafe's loads and stores, and the steps of intrinsics that load or store one element after the other.
    #[test]
    fn a_threads_inner_loop_goes_on_past_ordered_loads_and_the_rows_of_intrinsics() {
        for line in [15, 16, 17, 18] {
            // In the third round, all is loaded and resolved.
            let steps = inner_steps("plain", "OrderedLoop", &[line, 19, line, 19, line], &mut |_, _| true);
            println!("{line}: {steps}");
            assert_eq!(steps, 5000, "{line}");
        }
        let said = is_the_same_step_by_step("OrderedLoop", Point::Line("OrderedLoop".into(), 19), 300);
        assert_eq!(said, include_str!("../../tests/guests/OrderedLoop.expected"));
    }

    /// From this point on, so many stretches of an odd number of steps give the same world as their steps by themselves, and what the program prints in
    /// the end.
    fn is_the_same_step_by_step(program: &str, from: Point, stretches: usize) -> String {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let begun = || {
            let mut w = World::default();
            w.add(started(java_machine("m0", Memory::plain(), &classes, program).unwrap()).unwrap());
            w.run(&Run { points: vec![(vec![], from.clone())], ..Run::default() }).unwrap();
            w
        };
        let (mut one, mut many) = (begun(), begun());
        // An odd number, so that a stretch ends between a load and its store too.
        for _ in 0..stretches {
            let (_, steps) = many.run(&Run { most: 53, ..Run::default() }).unwrap();
            for _ in 0..steps {
                one.step(Step::Thread(0, 0, 0)).unwrap();
            }
            assert!(one == many);
        }
        many.run(&Run::default()).unwrap();
        many.console(0)
    }

    /// So many bytes take twice as many steps, and would take half a minute one by one.
    #[test]
    fn the_steps_of_a_long_copy_are_done_at_once() {
        struct Counts<'a>(Own<'a>, &'a mut u64);
        impl AtOnce for Counts<'_> {
            fn loads(&self, jvm: &Jvm, at: u64, size: u8) -> Option<i64> {
                self.0.loads(jvm, at, size)
            }
            fn stores(&mut self, jvm: &Jvm, at: u64, size: u8, value: i64) -> bool {
                *self.1 += 1;
                self.0.stores(jvm, at, size, value)
            }
            fn has_ordered_stores(&self) -> bool {
                self.0.has_ordered_stores()
            }
            fn has_nothing_to_fence(&self) -> bool {
                self.0.has_nothing_to_fence()
            }
            fn makes_objects(&self) -> bool {
                self.0.makes_objects()
            }
            fn enters(&mut self, jvm: &Jvm, method: u32) -> bool {
                self.0.enters(jvm, method)
            }
            fn copies(&mut self, from: u64, to: u64, bytes: u64) -> bool {
                self.0.copies(from, to, bytes)
            }
        }
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut w = World::default();
        w.add(started(java_machine("m0", Memory::plain(), &classes, "CopyingLoop").unwrap()).unwrap());
        w.run(&Run { points: vec![(vec![], Point::Line("CopyingLoop".into(), 6))], ..Run::default() }).unwrap();
        for _ in 0..100 {
            w.step(Step::Thread(0, 0, 0)).unwrap();
        }
        let process = &mut w.machines[0].processes[0];
        let (Program::Jvm(jvm), Body::Jvm(body)) = (&mut process.program, &mut process.threads.living_mut(0).body)
        else {
            panic!()
        };
        let own = Own {
            memory: &mut process.memory,
            thread: 0,
            loads: true,
            stores: true,
            room: usize::MAX,
            through: &mut |_, _| true,
        };
        let mut stores = 0;
        assert_eq!(body.moves(jvm, 5000, Counts(own, &mut stores)), 5000);
        assert!(stores < 5, "{stores} stores one by one");
    }

    /// The most that go in one, from some steps after this line on.
    fn most_inner_steps(class: &str, line: u16) -> u64 {
        let from = |steps| inner_steps_after(steps, "x86", class, &[line], &mut |_, _| true);
        [100, 450, 800].into_iter().map(from).max().unwrap()
    }

    // The second time that a thread comes to a line.
    const LOOP: [u16; 3] = [13, 12, 13];
    const CALLING: [u16; 3] = [23, 22, 23];

    /// How many of 5000 steps go in one, from where a thread stands once it has come to one of these lines after the other.
    fn inner_steps(memory: &str, class: &str, lines: &[u16], through: &mut dyn FnMut(&Jvm, u32) -> bool) -> u64 {
        inner_steps_after(0, memory, class, lines, through)
    }

    fn inner_steps_after(
        steps: usize,
        memory: &str,
        class: &str,
        lines: &[u16],
        through: &mut dyn FnMut(&Jvm, u32) -> bool,
    ) -> u64 {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut w = World::default();
        let m = java_machine("m0", Memory::named(memory).unwrap(), &classes, class).unwrap();
        w.add(started(m).unwrap());
        for line in lines {
            w.run(&Run { points: vec![(vec![], Point::Line(class.into(), *line))], ..Run::default() }).unwrap();
        }
        for _ in 0..steps {
            w.step(Step::Thread(0, 0, 0)).unwrap();
        }
        let process = &mut w.machines[0].processes[0];
        let (Program::Jvm(jvm), Body::Jvm(body)) = (&mut process.program, &mut process.threads.living_mut(0).body)
        else {
            panic!()
        };
        let own = Own { memory: &mut process.memory, thread: 0, loads: true, stores: true, room: usize::MAX, through };
        body.moves(jvm, 5000, own)
    }
}
