//! Native methods that a script plays: it has the call and its arguments, uses memory outside the heap as the library's code
//! would, and says what the method returns or throws. The thread stands in the call meanwhile ([`Request::Native`]), for as
//! long as the script likes, and others can go on.
//!
//! What the script loads and stores is the thread's, and is looked at like Java's own (`os/native_memory.rs`). Each load and store
//! of a script's is one, however long, and seen by all at once.

use crate::drive::change::Given;
use crate::drive::inspect::{typed, Value};
use crate::drive::Who;
use crate::guest::{Answer, Bytes, Request, Stop};
use crate::jvm::link::types;
use crate::jvm::native_memory::Site;
use crate::jvm::Element;
use crate::os::{Body, Program};
use crate::world::World;

/// A native method that a thread is in.
#[derive(Clone, PartialEq, Debug)]
pub struct NativeCall {
    pub class: String,
    pub method: String,
    pub descriptor: String,
    /// The object, or 0: the method is static.
    pub on: i64,
    pub arguments: Vec<Value>,
}

impl World {
    /// The program finds a library of this name from now on, and the script has the native methods of its classes.
    pub fn plays_library(&mut self, (m, p): (u32, u32), name: &str) -> Result<(), String> {
        let machine = self.machines.get_mut(m as usize).ok_or("there is no such machine")?;
        let Some(Program::Jvm(jvm)) = machine.processes.get_mut(p as usize).map(|p| &mut p.program) else {
            return Err("there is no JVM".into());
        };
        jvm.plays_library(name);
        // Also once the machine is switched on again.
        if let Some((_, Program::Jvm(jvm))) = machine.starts.get_mut(p as usize) {
            jvm.plays_library(name);
        }
        Ok(())
    }

    /// The native method that the thread is in and that waits for the script.
    pub fn native_call(&self, who: Who) -> Option<NativeCall> {
        let process = self.process_of((who.0, who.1))?;
        let (Program::Jvm(jvm), Body::Jvm(thread)) = (&process.program, &process.threads.get(who.2 as usize)?.body)
        else {
            return None;
        };
        let f = thread.frames.last()?;
        let m = &jvm.methods[f.method as usize];
        if !jvm.is_played(*m.code.get(f.at as usize)?) || process.ended.is_some() {
            return None;
        }
        let short = m.name.split_once('.').map_or(&*m.name, |n| n.1);
        let (method, descriptor) = short.split_at(short.find('(')?);
        let mut at = f.base as usize;
        let mut next = |wide: bool| {
            let v = thread.slots[at];
            at += 1 + wide as usize;
            v
        };
        let on = if m.flags & 0x8 == 0 { next(false) } else { 0 };
        let of = |d: &&str| typed(d, next(matches!(*d, "J" | "D")));
        Some(NativeCall {
            class: crate::drive::inspect::named(&jvm.classes[m.class as usize].name),
            method: method.into(),
            descriptor: descriptor.into(),
            on,
            arguments: types(descriptor).0.iter().map(of).collect(),
        })
    }

    fn in_native_call(&self, who: Who) -> Result<NativeCall, String> {
        let call = self.native_call(who).ok_or("the thread is in no native method that a script plays")?;
        if !self.process(who).memory.at_rest(who.2) {
            return Err("the thread's own stores are not in memory yet".into());
        }
        Ok(call)
    }

    /// The method returns this: null of one that returns nothing.
    pub fn native_returns(&mut self, who: Who, value: Given) -> Result<(), String> {
        let call = self.in_native_call(who)?;
        let gives = types(&call.descriptor).1;
        let v = match (gives, &value) {
            ("V", Given::Value(Value::Reference(0))) => None,
            ("V", _) => return Err(format!("{}.{} returns nothing", call.class, call.method)),
            _ => {
                let name = format!("the result of {}.{}", call.class, call.method);
                Some(self.fits((who.0, who.1), &name, Element::of(gives), gives, value)?)
            }
        };
        let thread = self.native_thread(who);
        if let Some(v) = v {
            thread.slots.push(v);
            if matches!(gives, "J" | "D") {
                thread.slots.push_second();
            }
        }
        thread.frames.last_mut().expect("it is in one").at += 1;
        Ok(())
    }

    /// The method throws a new exception of this class, as the class of the method knows it. Without a message it is made
    /// without arguments.
    pub fn native_throws(&mut self, who: Who, class: &str, message: Option<String>) -> Result<(), Stop> {
        self.in_native_call(who).map_err(Stop)?;
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let (Program::Jvm(jvm), Body::Jvm(thread)) = (&mut process.program, &mut process.threads[who.2 as usize].body)
        else {
            unreachable!("it is in a call")
        };
        jvm.throws_from_native(thread, &class.replace('.', "/"), message)
    }

    fn native_thread(&mut self, who: Who) -> &mut crate::jvm::Thread {
        match &mut self.machines[who.0 as usize].processes[who.1 as usize].threads[who.2 as usize].body {
            Body::Jvm(thread) => thread,
            _ => unreachable!("it is in a call"),
        }
    }

    fn native_asks(&mut self, who: Who, r: Request) -> Result<Answer, Stop> {
        self.in_native_call(who).map_err(Stop)?;
        let machine = &mut self.machines[who.0 as usize];
        let answer = machine.serve(who.1, who.2, r, 0);
        machine.write_mapped_stores();
        answer
    }

    /// The library's code loads these bytes.
    pub fn native_loads(&mut self, who: Who, at: u64, count: u32) -> Result<Vec<u8>, Stop> {
        self.native_asks(who, Request::Peek(Bytes::At { from: at, count }))?.bytes()
    }

    /// The library's code stores these bytes, here or in an array.
    pub fn native_stores(&mut self, who: Who, at: u64, bytes: Vec<u8>) -> Result<(), Stop> {
        self.native_asks(who, Request::Put { at, bytes }).map(|_| ())
    }

    /// The library's code allocates a block: `malloc`.
    pub fn native_allocates(&mut self, who: Who, size: u64) -> Result<i64, Stop> {
        self.in_native_call(who).map_err(Stop)?;
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        let (Program::Jvm(jvm), Body::Jvm(thread)) = (&mut process.program, &process.threads[who.2 as usize].body)
        else {
            unreachable!("it is in a call")
        };
        jvm.allocates_in_native(size, Site::of(thread, who.2, false))
    }

    /// The library's code frees a block.
    pub fn native_frees(&mut self, who: Who, at: u64) -> Result<(), Stop> {
        self.in_native_call(who).map_err(Stop)?;
        let process = &self.machines[who.0 as usize].processes[who.1 as usize];
        if at != 0 && process.jvm().is_some_and(|j| j.fault_of_free(at).is_some()) {
            return self.native_asks(who, Request::BadFree(at)).map(|_| ());
        }
        let process = &mut self.machines[who.0 as usize].processes[who.1 as usize];
        if let (Program::Jvm(jvm), Body::Jvm(thread)) = (&mut process.program, &process.threads[who.2 as usize].body) {
            if at != 0 {
                jvm.frees_in_native(at, Site::of(thread, who.2, false));
            }
        }
        Ok(())
    }
}
