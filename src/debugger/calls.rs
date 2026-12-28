//! A method that the debugger has a thread call where it stands.

use super::wire::{In, Out, Refused, NOT_STOPPED, STUCK, WRONG};
use super::Debugger;
use crate::jvm::native::files::{label, Code};
use crate::jvm::Handler;
use crate::jvm::If;
use crate::jvm::Ins::{self, *};
use crate::os::{Body, Program};
use crate::script::{Ended, Point, Run};

/// What it is called on.
pub(super) enum On {
    Nothing,
    Object(i64),
    /// As it is made.
    New(u32),
}

/// Where the call has come to its end, by numbers that no class file's code has.
const RETURNED: u16 = u16::MAX - 1;
const THREW: u16 = u16::MAX;

/// So many steps a call goes on by itself. It may spin for another thread.
const ALONE: u64 = 2_000_000;
/// And with the others. They may never rest, though the call waits for ever.
const WITH_ALL: u64 = 100_000_000;

impl Debugger {
    /// The thread, the method, its arguments and the options, as they stand in each of the commands that call one. `class`
    /// is there if the method's class is said before it.
    pub(super) fn calls(&mut self, mut on: On, says_class: bool, data: &mut In) -> Result<Out, Refused> {
        let t = self.thread_of(data.long()?)?;
        if says_class {
            self.class_of(data.long()?)?;
        }
        let method = self.method_of(data.long()?)?;
        let m = &self.jvm().methods[method as usize];
        let (class, descriptor) = (m.class, m.name[m.name.find('(').ok_or(WRONG)?..].to_string());
        let (is_static, returns) = (m.flags & 8 != 0, descriptor[descriptor.find(')').ok_or(WRONG)? + 1..].to_string());
        if is_static != matches!(on, On::Nothing) {
            return Err(WRONG);
        }
        let mut arguments = vec![];
        for _ in 0..data.count()? {
            let letter = data.byte()?;
            arguments.push(self.given(letter, data)?);
            if matches!(letter, b'J' | b'D') {
                arguments.push(0);
            }
        }
        let options = data.int()?;
        let before = self.world.clone();
        let (p, jvm_thread) = ((self.of.0 as usize, self.of.1 as usize), t as usize);
        let process = &mut self.world.machines[p.0].processes[p.1];
        let (Program::Jvm(jvm), Body::Jvm(thread)) = (&mut process.program, &mut process.threads[jvm_thread].body)
        else {
            return Err(NOT_STOPPED);
        };
        // Which one it comes to, for this object.
        let mut called = method;
        if let (On::Object(o), true) = (&on, options & 2 == 0 && jvm.methods[method as usize].flags & 2 == 0) {
            let selector = jvm.selector_of(method);
            called = jvm.selected(*o, selector, method, None, false).map_err(|_| WRONG)?;
        }
        let mut code = Code::new(&[Const(jvm.mirror(class)), InitClass]);
        if let On::New(c) = on {
            code.add(&[Ins::New(c), Dup(1, 0)]);
        }
        if let On::Object(o) = &mut on {
            arguments.insert(0, std::mem::take(o));
        }
        let n = arguments.len() as u32;
        if n + matches!(on, On::New(_)) as u32 != jvm.methods[method as usize].arguments {
            return Err(WRONG);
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
        let made = jvm.made("the debugger's call", n, n, code);
        jvm.methods[made as usize].bytecode = bytecode;
        jvm.methods[made as usize].handlers.push(Handler { from: 0, to, at: to + 1, class: None });
        let Some(found) = thread.asked(jvm, made, &arguments) else {
            self.world = before;
            return Err(NOT_STOPPED);
        };
        let Some(threw) = self.waits_for(t, made, options & 1 != 0) else {
            self.world = before;
            return Err(STUCK);
        };
        let process = &mut self.world.machines[p.0].processes[p.1];
        let Body::Jvm(thread) = &mut process.threads[jvm_thread].body else { return Err(NOT_STOPPED) };
        let last = thread.slots.len() - 1;
        let value = thread.slots[last - (wide && !threw) as usize];
        thread.answered(found);
        let mut out = Out::default();
        match (threw, on) {
            (true, On::New(_)) => self.object_told(0, &mut out),
            (true, _) => self.value_told(&returns, 0, &mut out),
            (false, On::New(_)) => self.object_told(value, &mut out),
            (false, _) => self.value_told(&returns, value, &mut out),
        }
        self.object_told(if threw { value } else { 0 }, &mut out);
        Ok(out)
    }

    /// Lets the thread go on until its call is over: by itself first, and with all others if it can't without them, unless it
    /// is to be `alone`. Whether it threw something. None: it never comes to an end. What other threads come to meanwhile
    /// isn't told.
    fn waits_for(&mut self, t: u32, made: u32, alone: bool) -> Option<bool> {
        let who = |t: u32| (self.of.0, self.of.1, t);
        let point = |at| (vec![who(t)], Point::Code(self.of, made, at));
        let points = vec![point(RETURNED), point(THREW)];
        let by_itself = Run { points, only: vec![who(t)], most: ALONE, turn: self.turn, ..Run::default() };
        let all = Run { only: vec![], most: WITH_ALL, ..by_itself.clone() };
        if let Ok((Ended::At(_, point), _)) = self.world.run(&by_itself) {
            return Some(point == 1);
        }
        if alone {
            return None;
        }
        // Whoever goes on is told of again.
        self.past.retain(|p| *p == t);
        match self.world.run(&all) {
            Ok((Ended::At(_, point), _)) => Some(point == 1),
            _ => None,
        }
    }
}
