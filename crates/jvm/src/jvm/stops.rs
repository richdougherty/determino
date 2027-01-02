//! What another thread does to this one: `Thread.stop`, `suspend` and `resume`. HotSpot and OpenJ9 have them up to 17; from 20 on
//! the JDK's Java code refuses them.
//!
//! Both are for Java code. A thread in a native method goes on in that first: a wait or a sleep ends, and what was thrown into the
//! thread comes when it is back, in the place of an `InterruptedException`.

use crate::jvm::instructions::Ins;
use crate::jvm::link::NATIVE;
use crate::jvm::thread::Thread;
use crate::jvm::{Flavour, Jvm};

impl Jvm {
    /// Whether it is a method of a class with bytecode, and not native or the JVM's own. Compiled code of one is as well.
    fn is_java(&self, method: u32) -> bool {
        let method = self.compiled.get(&method).map_or(method, |c| c.of);
        let m = &self.methods[method as usize];
        m.member.is_some() && m.flags & NATIVE == 0 && !self.is_in_own_code(method)
    }
}

impl Thread {
    pub fn stands_in_java(&self, jvm: &Jvm) -> bool {
        self.frames.last().is_some_and(|f| jvm.is_java(f.method))
    }

    /// It is to throw this as soon as it can. What it was given before stays.
    pub fn throws_soon(&mut self, error: i64) {
        if self.stops == 0 {
            self.stops = error;
        }
    }

    /// The same where a debugger holds it at a breakpoint: OpenJ9's interpreter has looked round before it came to that.
    pub fn throws_after_this(&mut self, error: i64) {
        self.throws_soon(error);
        self.has_looked = true;
    }

    /// Whether another thread has stopped it, and that hasn't come to it yet.
    pub fn is_stopped(&self) -> bool {
        self.stops != 0
    }

    /// Whether it throws that now. Simple: compiled code does so at its calls alone, and real code at any poll. Who waits for a
    /// monitor gets it first.
    #[inline]
    pub(crate) fn takes_a_stop(&self, jvm: &Jvm) -> bool {
        self.stops != 0 && self.can_take_a_stop(jvm)
    }

    fn can_take_a_stop(&self, jvm: &Jvm) -> bool {
        let Some(f) = self.frames.last().filter(|f| !f.enters && !self.begins && self.first.is_none()) else {
            return false;
        };
        let is_compiled = jvm.compiled.contains_key(&f.method);
        let is_hotspot = match jvm.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        self.slots.all_there()
            && self.stands_in_java(jvm)
            && (!is_compiled || jvm.taken_in_at(f.method, f.at).is_some())
            && !matches!(self.instruction(jvm), Ins::Enter)
            && (is_compiled || is_hotspot || !self.has_looked && looks_round(jvm, f.method, f.at))
    }

    /// What it throws in the place of this exception, which leaves a native method or the JVM's own code.
    pub(crate) fn throws_instead_of(&mut self, jvm: &Jvm, error: i64) -> i64 {
        if self.stops == 0 || self.stands_in_java(jvm) {
            return error;
        }
        std::mem::take(&mut self.stops)
    }
}

/// Whether OpenJ9's interpreter looks here whether something is to be done: where a method begins, after a jump, and after a
/// native method. Simple: where a jump goes to counts also when a thread gets there from above.
fn looks_round(jvm: &Jvm, method: u32, at: u32) -> bool {
    let code = &jvm.methods[method as usize].code;
    let goes_here = |ins: &Ins| matches!(ins, Ins::Goto(to) | Ins::If(_, to) | Ins::IfTwo(_, to) if *to == at);
    let is_native = |ins: &Ins| match ins {
        Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) | Ins::CallVirtual(_, m) => {
            jvm.methods[*m as usize].flags & NATIVE != 0
        }
        _ => false,
    };
    at == 0 || code.get(at as usize - 1).is_some_and(is_native) || code.iter().any(goes_here)
}
