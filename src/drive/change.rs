//! What whoever looks at a world may change in it by hand: a field, an element, or a local. No step of the program does it, so a
//! run that goes on from there is no longer one that the program alone could have had.

use crate::drive::point::parted;
use crate::drive::{Invocation, Invoked, On, Point, Policy, Run, Value, Who};
use crate::guest::Stop;
use crate::jvm::{Element, Jvm, Method, Thread};
use crate::os::{Body, Program};
use crate::world::World;

/// A new value.
#[derive(Clone, PartialEq, Debug)]
pub enum Given {
    Value(Value),
    /// A new String, which no thread has made.
    Text(String),
    /// A new array of bytes.
    Bytes(Vec<u8>),
}

impl World {
    /// Puts a value into a field or an element at once, where all threads see it. Its address is by [`World::address_of_static`] or
    /// [`World::address_in`]. If it doesn't fit: why, and nothing has changed.
    pub fn change(&mut self, of: (u32, u32), at: u64, value: Given) -> Result<(), String> {
        let place = self.jvm(of.0, of.1).and_then(|j| j.typed(at)).ok_or("no such field or element")?;
        let v = self.fits(of, &place.name, place.each, &place.descriptor, value)?;
        let process = &mut self.machines[of.0 as usize].processes[of.1 as usize];
        process.memory.debugger_stores(
            place.at,
            &process.memory.byte_order().bytes(place.each.stored(v), place.each.size() as usize),
        );
        self.is_changed(of, place.at, false);
        Ok(())
    }

    /// The same of a local of a thread's call, by its name in the class file. The innermost call is 0.
    pub fn change_local(&mut self, (m, p, t): Who, call: usize, name: &str, value: Given) -> Result<(), String> {
        let absent = || format!("no local variable {name} in scope");
        let calls = self.calls((m, p, t));
        let here = calls.get(call).ok_or_else(absent)?;
        let which = here.names.iter().position(|n| n.0 == name).ok_or_else(absent)?;
        let (slot, descriptor) = (here.names[which].1 as usize, here.descriptors[which].clone());
        let v = self.fits((m, p), name, Element::of(&descriptor), &descriptor, value)?;
        let process = &mut self.machines[m as usize].processes[p as usize];
        let Some(Body::Jvm(thread)) = process.threads.get_mut(t as usize).map(|t| &mut t.body) else {
            return Err(absent());
        };
        let base = thread.frames[thread.frames.len() - 1 - call].base as usize;
        thread.slots.set(base + slot, v);
        Ok(())
    }

    /// The thread returns from the method that it is in, without the rest of it, as "Force Return" in a debugger does. Without a
    /// value: null, 0 or false, or nothing. An error says why it can't, and nothing has changed.
    pub fn force_return(&mut self, (m, p, t): Who, value: Option<Given>) -> Result<(), String> {
        let calls = self.calls((m, p, t));
        let name =
            calls.first().map_or("the thread has no call".into(), |c| format!("what {}.{} returns", c.class, c.method));
        let returns = self.with_thread((m, p, t), |jvm, thread| thread.could_return(jvm))?;
        let returns = returns.ok_or("the thread is mid-step, waiting, or holding the lock of a synchronized block")?;
        let value = match value {
            None => 0,
            Some(_) if returns == "V" => {
                return Err(format!(
                    "{} returns nothing",
                    name.trim_start_matches("what ").trim_end_matches(" returns")
                ))
            }
            Some(v) => self.fits((m, p), &name, Element::of(&returns), &returns, v)?,
        };
        self.with_thread((m, p, t), |jvm, thread| thread.returns_instead(jvm, value)).map(|_| ())
    }

    /// At the beginning of a method: the thread makes this call twice, one after the other, with the same arguments, and goes on with
    /// what the second returns.
    pub fn repeat_call(&mut self, who: Who) -> Result<(), String> {
        match self.with_thread(who, |jvm, thread| thread.calls_twice(jvm))? {
            true => Ok(()),
            false => Err("the thread is not at the beginning of a method other than a constructor".into()),
        }
    }

    /// At the beginning of a method: another thread of the process, which is at the beginning of `Thread.run`, makes this call in
    /// place of that. The first one stays where it is.
    fn give_call(&mut self, from: Who, to: Who) -> Result<(), String> {
        let call = self.with_thread(from, |jvm, thread| thread.whole_call(jvm))?;
        let (method, arguments) =
            call.ok_or("the thread is not at the beginning of a method other than a constructor")?;
        if (from.0, from.1) != (to.0, to.1) {
            return Err("the two threads are not of one process".into());
        }
        match self.with_thread(to, |jvm, thread| thread.takes_call(jvm, method, &arguments))? {
            true => Ok(()),
            false => Err("the other thread is not at the beginning of Thread.run".into()),
        }
    }

    /// At the beginning of a method: a new thread makes this call, and this one returns from it at once, with this value as in
    /// [`World::force_return`]. The new one is a daemon thread of the JVM's, and stands before the call. An error says why it can't
    /// be, and nothing has changed.
    pub fn detach_call(&mut self, who: Who, value: Option<Given>) -> Result<Who, String> {
        let before = self.clone();
        let done = self.detached(who, value);
        if done.is_err() {
            *self = before;
        }
        done
    }

    fn detached(&mut self, who: Who, value: Option<Given>) -> Result<Who, String> {
        // Whether it can be given away, before a thread is made for it.
        self.clone().repeat_call(who)?;
        self.clone().force_return(who, value.clone())?;
        let text = self.makes_text((who.0, who.1), "detached call")?;
        let class = self.jvm(who.0, who.1).and_then(|j| j.class_names.get("java/lang/Thread")).copied();
        let class = class.ok_or("the program's JVM has no threads yet")?;
        let thread = self.calls_java(who, class, "<init>(Ljava/lang/String;)V", On::New(class), vec![text])?;
        self.calls_java(who, class, "setDaemon(Z)V", On::Object(thread), vec![1])?;
        let count = |w: &World| w.process_of((who.0, who.1)).map_or(0, |p| p.threads.len());
        let other = (who.0, who.1, count(self) as u32);
        self.calls_java(who, class, "start()V", On::Object(thread), vec![])?;
        if count(self) <= other.2 as usize {
            return Err("the new thread did not start".into());
        }
        let points = vec![(vec![other], Point::Method("Thread.run".into()))];
        self.run(&Run { points, only: vec![other], ..Run::default() }).map_err(|s| s.0)?;
        self.give_call(who, other)?;
        self.force_return(who, value)?;
        Ok(other)
    }

    /// Calls a method of a class of the JDK's on this thread, which goes on alone until it is done.
    fn calls_java(&mut self, who: Who, class: u32, name: &str, on: On, arguments: Vec<i64>) -> Result<i64, String> {
        let jvm = self.jvm(who.0, who.1).ok_or("no JVM")?;
        let (_, called, descriptor) = parted(name);
        let is = |m: &Method| m.class == class && parted(&m.name).1 == called && parted(&m.name).2 == descriptor;
        let method = jvm.methods.iter().position(is).ok_or_else(|| format!("Thread has no {name}"))? as u32;
        let call = Invocation { method, on, arguments, is_virtual: false, alone: true, policy: Policy::default() };
        match self.invoke(who, &call) {
            Ok((Invoked::Returned(v), _)) => Ok(v),
            Ok((Invoked::Threw(_), _)) => Err(format!("Thread.{name} threw an exception")),
            Err(_) => Err("no thread can be made while this one is waiting or within an operation".into()),
        }
    }

    fn with_thread<T>(
        &mut self,
        (m, p, t): Who,
        does: impl FnOnce(&mut Jvm, &mut Thread) -> Result<T, Stop>,
    ) -> Result<T, String> {
        let process = self.machines.get_mut(m as usize).and_then(|m| m.processes.get_mut(p as usize));
        let process = process.ok_or("there is no such process")?;
        let body = process.threads.get_mut(t as usize).filter(|t| !t.gone).map(|t| &mut t.body);
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) = (&mut process.program, body) else {
            return Err("the thread is gone".into());
        };
        does(jvm, thread).map_err(|s| s.0)
    }

    /// The bits of a value as one of this type has them.
    pub(super) fn fits(
        &mut self,
        of: (u32, u32),
        name: &str,
        e: Element,
        descriptor: &str,
        v: Given,
    ) -> Result<i64, String> {
        let wrong = |what: &str| Err(format!("{name} is {}, cannot be {what}", word(descriptor)));
        let is_reference = matches!(descriptor.as_bytes().first(), Some(b'L' | b'['));
        let v = match v {
            Given::Text(t) => {
                let is_wide_enough = ["java/lang/String", "java/lang/Object", "java/lang/CharSequence"];
                let named = descriptor.strip_prefix('L').and_then(|d| d.strip_suffix(';'));
                let mut one = t.encode_utf16();
                if let ("C", Some(c), None) = (descriptor, one.next(), one.next()) {
                    return Ok(c as i64);
                }
                if !named.is_some_and(|n| is_wide_enough.contains(&n)) {
                    return wrong("a text");
                }
                return self.makes_text(of, &t);
            }
            Given::Bytes(b) if matches!(descriptor, "[B" | "Ljava/lang/Object;") => return self.makes_bytes(of, &b),
            Given::Bytes(_) => return wrong("an array of bytes"),
            Given::Value(v) => v,
        };
        match v {
            Value::Truth(b) if descriptor == "Z" => Ok(b as i64),
            Value::Char(c) if descriptor == "C" => Ok(c as i64),
            Value::Float(f) if descriptor == "D" => Ok(f.to_bits() as i64),
            Value::Float(f) if descriptor == "F" => Ok((f as f32).to_bits() as i64),
            Value::Whole(n) if descriptor == "D" => Ok((n as f64).to_bits() as i64),
            Value::Whole(n) if descriptor == "F" => Ok((n as f32).to_bits() as i64),
            Value::Whole(n) if matches!(descriptor, "B" | "C" | "S" | "I" | "J") => {
                let cut = match descriptor {
                    "I" => n as i32 as i64,
                    "J" => n,
                    _ => e.cut(n),
                };
                if cut == n {
                    Ok(n)
                } else {
                    wrong(&n.to_string())
                }
            }
            Value::Reference(0) if is_reference => Ok(0),
            Value::Reference(r) if is_reference => {
                let jvm = self.jvm(of.0, of.1).ok_or("there is no JVM")?;
                let found = jvm.object(r).ok().filter(|o| o.at == r as u64);
                let class = found.ok_or_else(|| format!("no object at {r}"))?.class;
                let wanted = descriptor.strip_prefix('L').map_or(descriptor, |d| &d[..d.len() - 1]);
                // Simple: by the class's name alone, whichever loader's it is.
                let mut all = (0..jvm.classes.len() as u32).filter(|c| {
                    let name = &*jvm.classes[*c as usize].name;
                    name.rsplit_once("//").map_or(name, |n| n.0) == wanted
                });
                if all.any(|above| jvm.is_a(class, above)) {
                    return Ok(r);
                }
                wrong(&format!("one of {}", jvm.classes[class as usize].name.replace('/', ".")))
            }
            Value::Truth(b) => wrong(&b.to_string()),
            Value::Char(_) => wrong("a char"),
            Value::Whole(n) => wrong(&n.to_string()),
            Value::Float(f) => wrong(&f.to_string()),
            Value::Reference(_) => wrong("an object"),
        }
    }

    /// A new String in a process's heap.
    pub(crate) fn makes_text(&mut self, (m, p): (u32, u32), text: &str) -> Result<i64, String> {
        let process = &mut self.machines[m as usize].processes[p as usize];
        let Program::Jvm(jvm) = &mut process.program else { return Err("there is no JVM".into()) };
        let missing = |c| format!("{c} does not exist yet");
        if let Some((at, flag)) = jvm.tells_of_wide_texts(text).map_err(missing)? {
            jvm.knows_of_wide_texts = true;
            process.memory.debugger_stores(at, &jvm.byte_order().bytes(Element::Reference.stored(flag), 4));
        }
        let (at, bytes) = jvm.new_text(text).map_err(|s| s.0)?.map_err(missing)?;
        process.memory.fill(at as u64, &bytes);
        self.is_changed((m, p), at as u64, true);
        Ok(at)
    }

    /// A new array of this class, with zeros in it.
    pub(crate) fn makes_array(&mut self, (m, p): (u32, u32), class: u32, length: u32) -> Result<i64, String> {
        let process = &mut self.machines[m as usize].processes[p as usize];
        let Program::Jvm(jvm) = &mut process.program else { return Err("there is no JVM".into()) };
        let array = jvm.new_array(class, length).ok_or("not the class of an array, or no memory for one")?;
        self.is_changed((m, p), array as u64, true);
        Ok(array)
    }

    /// A new array of bytes in a process's heap.
    pub(super) fn makes_bytes(&mut self, (m, p): (u32, u32), bytes: &[u8]) -> Result<i64, String> {
        let process = &mut self.machines[m as usize].processes[p as usize];
        let Program::Jvm(jvm) = &mut process.program else { return Err("there is no JVM".into()) };
        let (array, first) = jvm.new_bytes(bytes.len() as u32).ok_or("byte[] does not exist yet")?;
        process.memory.fill(first, bytes);
        self.is_changed((m, p), array as u64, true);
        Ok(array)
    }
}

/// A type as Java writes it.
fn word(descriptor: &str) -> String {
    let (inner, arrays) = (descriptor.trim_start_matches('['), descriptor.matches('[').count());
    let name = match inner {
        "Z" => "boolean",
        "B" => "byte",
        "C" => "char",
        "S" => "short",
        "I" => "int",
        "J" => "long",
        "F" => "float",
        "D" => "double",
        _ => inner.strip_prefix('L').unwrap_or(inner).trim_end_matches(';'),
    };
    name.replace('/', ".") + &"[]".repeat(arrays)
}
