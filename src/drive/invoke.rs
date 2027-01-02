//! A call of a method on a thread that stands still, for whoever looks at a world: a debugger's expression, say. The thread does it
//! where it stands, between two of its instructions, and then stands there again. What the method did to the world stays.

use crate::drive::{Ended, Point, Policy, Run, Who};
use crate::jvm::collect::DEBUGGERS_CALL;
use crate::jvm::native::files::{label, Code};
use crate::jvm::Handler;
use crate::jvm::If;
use crate::jvm::Ins::{self, *};
use crate::os::{Body, Program};
use crate::world::World;

/// What a method is called on.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum On {
    Nothing,
    Object(i64),
    /// As it is made, of this class.
    New(u32),
}

#[derive(Clone, Debug)]
pub(crate) struct Invocation {
    pub method: u32,
    pub on: On,
    /// In slots, without the object: a long or a double has two, its value and 0.
    pub arguments: Vec<i64>,
    /// Which method it comes to is by the object's class.
    pub is_virtual: bool,
    /// The thread goes on alone. Otherwise the others do too, if it can't end without them.
    pub alone: bool,
    /// Who goes on meanwhile, and how.
    pub policy: Policy,
}

/// How it ended.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum Invoked {
    Returned(i64),
    /// This exception.
    Threw(i64),
}

/// Why it didn't: the world is as before.
#[derive(Clone, PartialEq, Eq, Debug)]
pub(crate) enum NotInvoked {
    /// The method doesn't go with what it is called on, or with the arguments.
    Wrong,
    /// The thread is within an instruction.
    NotStopped,
    /// It didn't come to an end, and why the thread didn't go on, if it stands.
    Unfinished(Option<String>),
}

/// Where the call has come to its end, by numbers that no class file's code has.
pub(super) const RETURNED: u16 = u16::MAX - 1;
const THREW: u16 = u16::MAX;

/// So many steps a call goes on by itself. It may spin for another thread.
const ALONE: u64 = 2_000_000;
/// And with the others. They may never rest, though the call waits for ever.
const WITH_ALL: u64 = 1_000_000_000;

impl World {
    /// Calls it. The second value: whether other threads went on.
    pub(crate) fn invoke(&mut self, who: Who, call: &Invocation) -> Result<(Invoked, bool), NotInvoked> {
        let before = self.clone();
        let done = self.invoked(who, call);
        if done.is_err() {
            *self = before;
        }
        done
    }

    fn invoked(&mut self, who: Who, call: &Invocation) -> Result<(Invoked, bool), NotInvoked> {
        use NotInvoked::*;
        let (m, p, t) = (who.0 as usize, who.1 as usize, who.2);
        let process = self.machines.get_mut(m).and_then(|m| m.processes.get_mut(p)).ok_or(NotStopped)?;
        let body = process.threads.get_mut(t).map(|t| &mut t.body);
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) = (&mut process.program, body) else { return Err(NotStopped) };
        let (class, flags) = {
            let m = &jvm.methods[call.method as usize];
            (m.class, m.flags)
        };
        let returns = {
            let name = &jvm.methods[call.method as usize].name;
            name[name.find(')').ok_or(Wrong)? + 1..].to_string()
        };
        if (flags & 8 != 0) != matches!(call.on, On::Nothing) {
            return Err(Wrong);
        }
        // Which one it comes to, for this object.
        let mut called = call.method;
        if let (On::Object(o), true) = (call.on, call.is_virtual && flags & 2 == 0) {
            let selector = jvm.selector_of(call.method);
            called = jvm.selected(o, selector, call.method, None, false).map_err(|_| Wrong)?;
        }
        let mut code = Code::new(&[Const(jvm.mirror(class)), InitClass]);
        if let On::New(c) = call.on {
            code.add(&[Ins::New(c), Dup(1, 0)]);
        }
        let mut arguments = call.arguments.clone();
        if let On::Object(o) = call.on {
            arguments.insert(0, o);
        }
        let n = arguments.len() as u32;
        if n + matches!(call.on, On::New(_)) as u32 != jvm.methods[call.method as usize].arguments {
            return Err(Wrong);
        }
        code.add(&(0..n as u16).map(Local).collect::<Vec<_>>()).add(&[Call(called)]);
        // The value has to be there, and not still to come.
        let wide = matches!(&*returns, "J" | "D");
        match wide {
            true => drop(code.add(&[Dup(2, 0), Pop(1), If(If::Eq, label(0))])),
            false if returns != "V" => drop(code.add(&[Dup(1, 0), If(If::Eq, label(0))])),
            false => {}
        }
        let mut code = code.mark(0).end();
        let to = code.len() as u32;
        code.extend([Goto(to), Goto(to + 1)]);
        let mut bytecode = vec![0; to as usize];
        bytecode.extend([RETURNED, THREW]);
        let made = jvm.made_unnamed(DEBUGGERS_CALL, n, n, code);
        jvm.methods[made as usize].bytecode = bytecode;
        jvm.methods[made as usize].handlers.push(Handler { from: 0, to, at: to + 1, class: None });
        let found = thread.asked(jvm, made, &arguments).ok_or(NotStopped)?;
        let (threw, others) = self.waits_for(who, made, call)?;
        let Some(Body::Jvm(thread)) = self.machines[m].processes[p].threads.get_mut(t).map(|t| &mut t.body) else {
            return Err(NotStopped);
        };
        let last = thread.slots.len() - 1;
        let value = match returns == "V" && !threw && !matches!(call.on, On::New(_)) {
            true => 0,
            false => thread.slots[last - (wide && !threw) as usize],
        };
        thread.answered(found);
        Ok((if threw { Invoked::Threw(value) } else { Invoked::Returned(value) }, others))
    }

    /// Lets the thread go on until its call is over: by itself first, and with all others if it can't without them, unless it
    /// is to be alone. Whether it threw something, and whether others went on.
    fn waits_for(&mut self, who: Who, made: u32, call: &Invocation) -> Result<(bool, bool), NotInvoked> {
        let point = |at| (vec![who], Point::Code((who.0, who.1), made, at));
        let points = vec![point(RETURNED), point(THREW)];
        let by_itself = Run { points, only: vec![who], most: ALONE, policy: call.policy.clone(), ..Run::default() };
        let ended = self.run(&by_itself);
        if let Ok((Ended::At(_, point), _)) = ended {
            return Ok((point == 1, false));
        }
        if !call.alone {
            let all = Run { only: vec![], most: WITH_ALL, ..by_itself };
            return match self.run(&all) {
                Ok((Ended::At(_, point), _)) => Ok((point == 1, true)),
                _ => Err(NotInvoked::Unfinished(None)),
            };
        }
        let why = match ended {
            Err(stop) => Some(stop.0),
            Ok((Ended::Long, _)) => Some(format!("exceeded {ALONE} steps")),
            Ok(_) => self.waits().into_iter().find(|w| w.who == who).map(|w| {
                let on = w.on.map_or(String::new(), |on| format!(" on {on}"));
                let owner = w.owner.and_then(|o| self.thread_name(o)).map_or(String::new(), |o| format!(", owner {o}"));
                format!("{}{on}{owner}", w.state.name())
            }),
        };
        Err(NotInvoked::Unfinished(why))
    }
}
