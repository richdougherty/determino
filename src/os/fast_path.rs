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
use crate::jvm::Jvm;
use crate::memory::Order;
use crate::os::{Body, Machine, Program};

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
    pub(crate) made: (usize, usize),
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
        if process.monitors.wakes.contains_key(&t) || is_told {
            return Ok(0);
        }
        let Some(thread) = process.threads.get_mut(t as usize).filter(|t| !t.gone) else { return Ok(0) };
        let (Program::Jvm(jvm), Body::Jvm(body)) = (&mut process.program, &mut thread.body) else { return Ok(0) };
        // On POWER a barrier before a load or a store is a step of its own. Plain ones have none.
        let is_power = memory.power().is_some();
        let in_one = |order| of.memory && (!is_power || order == Order::Plain);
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
            let objects = jvm.objects.len();
            n += body.moves(jvm, of.most - n);
            let place = match body.frames.last() {
                Some(f) if body.first.is_none() => Some((f.method, f.at)),
                _ => None,
            };
            let mut noted = Noted { step: n, place, thread: 0, stored: None, made: (objects, jvm.objects.len()) };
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
                            && memory.space.is_there(at, size as u64)
                            && memory.ways_to_load(t, at, size, order, base, address) > 0 =>
                    {
                        let (value, known) = memory.read(t, at, size, order, base, leads, address, 0);
                        Answer::Read(value, known)
                    }
                    Ok(Request::Store { at, size, value, order, address, known })
                        if in_one(order)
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
            (noted.step, noted.made.1) = (n, jvm.objects.len());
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
