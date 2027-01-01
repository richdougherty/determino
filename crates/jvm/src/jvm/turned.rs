//! What a debugger turns another way in a thread that stands still: its innermost call ends before its time, and returns what the
//! debugger says, or has never been.

use crate::jvm::instructions::Ins;
use crate::jvm::link::NATIVE;
use crate::jvm::native::files::Code;
use crate::jvm::thread::Thread;
use crate::jvm::Jvm;

/// What the rest of a call is that a debugger has ended.
pub const DEBUGGERS_RETURN: &str = "debugger return";

impl Thread {
    /// Whether the innermost call is of a method with bytecode, between two of its instructions, and has its monitor.
    pub fn stands_in_a_call(&self, jvm: &Jvm) -> bool {
        let Some(f) = self.frames.last() else { return false };
        let m = &jvm.methods[f.method as usize];
        let is_java = m.member.is_some() && m.flags & NATIVE == 0;
        is_java && !f.enters && self.first.is_none() && self.slots.all_there()
    }

    /// The innermost call lets go of the monitors that it has, from the last on, and then returns this, in slots. None: then it
    /// stands at the end of the code that does that. The method with that code.
    pub fn ends_early(&mut self, jvm: &mut Jvm, returns: Option<&[i64]>) -> u32 {
        let n = self.frames.len() as u32 - 1;
        let monitors: Vec<i64> = self.locked.iter().filter(|l| l.0 >= n).map(|l| l.1).collect();
        let f = self.frames.last().expect("it stands in a call");
        let (arguments, locals) = {
            let m = &jvm.methods[f.method as usize];
            (m.arguments, m.locals)
        };
        self.slots.truncate(f.base as usize + locals as usize);
        let mut code = Code::new(&vec![Ins::Leave; monitors.len()]);
        code.add(&[match returns {
            None => Ins::Goto(monitors.len() as u32),
            Some([]) => Ins::Return,
            Some([_]) => Ins::ReturnValue,
            Some(_) => Ins::ReturnWide,
        }]);
        self.slots.extend(returns.unwrap_or_default().iter().copied().chain(monitors));
        let made = jvm.made_unnamed(DEBUGGERS_RETURN, arguments, locals, code.end());
        let f = self.frames.last_mut().expect("it stands in a call");
        (f.method, f.at, f.monitor, f.again) = (made, 0, 0, false);
        made
    }

    /// The innermost call has never been: who called stands before that again, with the arguments as the call has left them.
    pub fn takes_back_a_call(&mut self, jvm: &Jvm) {
        let f = self.frames.pop().expect("it stands in a call");
        self.slots.truncate((f.base + jvm.methods[f.method as usize].arguments) as usize);
        let caller = self.frames.last_mut().expect("something called it");
        caller.at -= 1;
    }
}
