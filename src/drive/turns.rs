//! What a debugger turns another way: a call that is taken back or returns early, and classes that get other code.

use super::invoke::RETURNED;
use crate::drive::{Ended, Point, Run, Who};
use crate::jvm::{Ins, Jvm, Thread};
use crate::os::{Body, Process, Program};
use crate::world::World;
use determino_base::sparse::Sparse;

/// So many steps the JVM's own part of it takes at most.
const MOST: u64 = 2_000_000;

/// Why it can't be done. The world is as before.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum NotTurned {
    /// The thread is within an instruction, or in a method without bytecode.
    NotInJava,
    /// Nothing called it.
    NoCaller,
    /// The JVM called it, or a method without bytecode.
    CalledByTheJvm,
    /// Other threads stand in the way, such as one with a lock.
    Stuck,
}

/// Why a class doesn't get other code.
#[derive(Clone, PartialEq, Eq, Debug)]
pub(crate) enum NotChanged {
    /// It is an array or a hidden class.
    Never,
    /// The JVM throws an exception of this class for what it was given.
    Wrong(&'static str),
    /// Only code can change, and this is something else: as the JVM says it.
    Other(&'static str),
    Stuck,
}

impl World {
    fn of_jvm(&mut self, (m, p): (u32, u32)) -> Option<(&mut Jvm, &mut Sparse<crate::os::Thread>)> {
        let Process { program, threads, .. } = self.machines.get_mut(m as usize)?.processes.get_mut(p as usize)?;
        match program {
            Program::Jvm(j) => Some((j, threads)),
            Program::Toy(_) | Program::Scripted(_) => None,
        }
    }

    fn in_a_call(&mut self, who: Who) -> Result<(&mut Jvm, &mut Thread), NotTurned> {
        let (jvm, threads) = self.of_jvm((who.0, who.1)).ok_or(NotTurned::NotInJava)?;
        match threads.get_mut(who.2).map(|t| &mut t.body) {
            Some(Body::Jvm(t)) if t.stands_in_a_call(jvm) => Ok((jvm, t)),
            _ => Err(NotTurned::NotInJava),
        }
    }

    /// The innermost call ends, and lets go of its monitors, once the thread goes on. In slots, what it returns. The number of
    /// the method that the thread is in until then.
    pub(crate) fn returns_early(&mut self, who: Who, value: &[i64]) -> Result<u32, NotTurned> {
        let (jvm, thread) = self.in_a_call(who)?;
        Ok(thread.ends_early(jvm, Some(value)))
    }

    /// The innermost call has never been, but for what it has done to the heap.
    pub(crate) fn takes_back_a_call(&mut self, who: Who) -> Result<(), NotTurned> {
        let (jvm, thread) = self.in_a_call(who)?;
        let [.., caller, _] = &thread.frames[..] else { return Err(NotTurned::NoCaller) };
        let by = &jvm.methods[caller.method as usize];
        if by.member.is_none()
            || !matches!(
                (caller.at as usize).checked_sub(1).and_then(|at| by.code.get(at)),
                Some(Ins::Call(_) | Ins::CallVirtual(..) | Ins::CallInterface(..))
            )
        {
            // Simple: it makes no difference whether the JVM itself or `main` of nobody has called it.
            return Err(
                if thread.frames.iter().rev().skip(1).all(|f| jvm.methods[f.method as usize].member.is_none()) {
                    NotTurned::NoCaller
                } else {
                    NotTurned::CalledByTheJvm
                },
            );
        }
        let before = self.clone();
        let (jvm, thread) = self.in_a_call(who)?;
        let made = thread.ends_early(jvm, None);
        let end = jvm.methods[made as usize].code.len() - 1;
        jvm.methods[made as usize].bytecode = (0..=end).map(|i| if i == end { RETURNED } else { 0 }).collect();
        if !self.comes_to_the_end(who, made) {
            *self = before;
            return Err(NotTurned::Stuck);
        }
        if let Some((jvm, threads)) = self.of_jvm((who.0, who.1)) {
            if let Some(Body::Jvm(t)) = threads.get_mut(who.2).map(|t| &mut t.body) {
                t.takes_back_a_call(jvm);
            }
        }
        Ok(())
    }

    /// The thread alone goes on until there.
    fn comes_to_the_end(&mut self, who: Who, made: u32) -> bool {
        let points = vec![(vec![who], Point::Code((who.0, who.1), made, RETURNED))];
        let run = Run { points, only: vec![who], most: MOST, ..Run::default() };
        matches!(self.run(&run), Ok((Ended::At(..), _)))
    }

    /// Each of these classes gets the code of this class file. Calls that are under way go on in the old code.
    pub(crate) fn changes_classes(&mut self, of: (u32, u32), all: Vec<(u32, Vec<u8>)>) -> Result<(), NotChanged> {
        let before = self.clone();
        let done = self.changed_classes(of, all);
        if done.is_err() {
            *self = before;
        }
        done
    }

    fn changed_classes(&mut self, of: (u32, u32), all: Vec<(u32, Vec<u8>)>) -> Result<(), NotChanged> {
        let (jvm, threads) = self.of_jvm(of).ok_or(NotChanged::Never)?;
        // A thread of the program's does it, between two of its instructions. Simple: no agent is asked.
        let does = threads.numbered().find(|(_, t)| match &t.body {
            Body::Jvm(b) => {
                !t.gone && b.has_begun() && b.first.is_none() && b.slots.all_there() && !b.frames.is_empty()
            }
            Body::Toy(_) | Body::Scripted(_) => false,
        });
        let does = does.ok_or(NotChanged::Stuck)?.0;
        for (class, bytes) in all {
            match jvm.takes_new_code(does, class, bytes) {
                None => return Err(NotChanged::Never),
                Some(Ok(None)) => {}
                Some(Ok(Some(why))) => return Err(NotChanged::Other(why)),
                Some(Err(what)) => return Err(NotChanged::Wrong(what)),
            }
        }
        let made = jvm.begins_new_code();
        jvm.methods[made as usize].bytecode = vec![0, RETURNED];
        let Some(Body::Jvm(thread)) = threads.get_mut(does).map(|t| &mut t.body) else { return Err(NotChanged::Stuck) };
        let found = thread.asked(jvm, made, &[]).ok_or(NotChanged::Stuck)?;
        if !self.comes_to_the_end((of.0, of.1, does), made) {
            return Err(NotChanged::Stuck);
        }
        if let Some((_, threads)) = self.of_jvm(of) {
            if let Some(Body::Jvm(thread)) = threads.get_mut(does).map(|t| &mut t.body) {
                thread.answered(found);
            }
        }
        Ok(())
    }
}
