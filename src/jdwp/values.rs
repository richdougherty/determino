//! The numbers that a debugger has for things, and values as it is told them.

use super::wire::{In, Out, Refused};
use super::wire::{MISMATCH, NO_CLASS, NO_FIELD, NO_FRAME, NO_METHOD, NO_OBJECT, NO_PLACE, NO_SLOT, NO_THREAD};
use super::{Debugger, Wish, READS};
use crate::drive::Inspects;
use crate::jvm::heap::Kind;
use crate::jvm::link::descriptor_of;
use crate::jvm::loaders::{is_lambda, plain, shown};
use crate::jvm::{Class, Element, Field, Init, Jvm, Method};
use crate::os::{Body, Program};

const STATIC: u16 = 8;
const INTERFACE: u16 = 0x200;

/// What there is of a frame: its method, the place in the class file's bytes, and which of the thread's frames it is.
#[derive(Clone)]
pub(super) struct Standing {
    pub(super) frame: usize,
    pub(super) method: u32,
    pub(super) at: u16,
}

/// This bit is in the numbers of Class objects, before the class's own number. No address has it.
const CLASS_OBJECT: i64 = 1 << 62;

impl Debugger {
    pub(super) fn class_of(&self, id: i64) -> Result<u32, Refused> {
        let there = |c: &u32| (*c as usize) < self.jvm().classes.len();
        u32::try_from(id.wrapping_sub(1)).ok().filter(there).ok_or(NO_CLASS)
    }

    pub(super) fn class(&self, c: u32) -> &Class {
        &self.jvm().classes[c as usize]
    }

    /// With dots; of an array its descriptor.
    pub(super) fn class_name(&self, c: u32) -> String {
        shown(&self.class(c).name)
    }

    pub(super) fn signature(&self, c: u32) -> String {
        // A hidden class has a dot before its number here.
        let name = descriptor_of(&plain(&self.class(c).name));
        if self.class(c).is_hidden() {
            name.replace('+', ".")
        } else {
            name
        }
    }

    pub(super) fn class_kind(&self, c: u32) -> u8 {
        let k = self.class(c);
        if k.element.is_some() {
            3
        } else {
            1 + (k.flags & INTERFACE != 0) as u8
        }
    }

    pub(super) fn class_status(&self, c: u32) -> i32 {
        const READY: i32 = 1 | 2;
        match self.class(c).init {
            Init::Done => READY | 4,
            Init::Failed => READY | 8,
            _ if self.class(c).element.is_some() => 0,
            Init::No | Init::By(_) => READY,
        }
    }

    /// Those that a debugger is told of: with a file or arrays, and none that is kept of an old version.
    pub(super) fn classes(&self) -> impl Iterator<Item = u32> + '_ {
        let all = (0..).zip(self.jvm().classes.iter()).filter(|(c, _)| !self.jvm().unloaded.contains(c));
        all.filter(|(_, k)| (k.file.is_some() || k.element.is_some()) && k.now.is_none()).map(|c| c.0)
    }

    /// Those of them that are new since it was last told.
    pub(super) fn new_classes(&self, of: &dyn Fn(u32) -> bool) -> Vec<u32> {
        self.classes().filter(|c| *c >= self.known && self.class(*c).file.is_some() && of(*c)).collect()
    }

    pub(super) fn classes_told(&mut self) {
        self.known = self.jvm().classes.len() as u32;
    }

    /// The objects of just this class.
    pub(super) fn instances(&self, c: u32) -> impl Iterator<Item = i64> + '_ {
        let objects = self.jvm().objects.iter();
        objects.filter(move |x| x.class == c && x.at != 0 && x.kind != Kind::Statics).map(|x| x.at as i64)
    }

    pub(super) fn method_of(&self, id: i64) -> Result<u32, Refused> {
        let there = |m: &u32| (*m as usize) < self.jvm().methods.len();
        u32::try_from(id.wrapping_sub(1)).ok().filter(there).ok_or(NO_METHOD)
    }

    /// A method of this class.
    pub(super) fn method_in(&self, class: u32, id: i64) -> Result<u32, Refused> {
        self.method_of(id).ok().filter(|m| self.jvm().methods[*m as usize].class == class).ok_or(NO_METHOD)
    }

    /// A place in a method's bytecode.
    pub(super) fn place_in(&self, method: u32, at: i64) -> Result<u16, Refused> {
        let m = &self.jvm().methods[method as usize];
        let code = self.jvm().member_of(m).and_then(|m| m.code.as_ref()).map_or(0, |c| c.bytes.len());
        u16::try_from(at).ok().filter(|at| (*at as usize) < code || m.bytecode.contains(at)).ok_or(NO_PLACE)
    }

    /// A field that an object has: of its class or of one above it, and not static.
    pub(super) fn field_in(&self, class: u32, id: i64) -> Result<Field, Refused> {
        let (of, f, is_static) = self.field_of(id)?;
        if is_static || !self.jvm().is_a(class, of) {
            return Err(NO_FIELD);
        }
        Ok(f)
    }

    /// A static field of a class or of one above it, and the class that declares it.
    pub(super) fn static_field_in(&self, class: u32, id: i64) -> Result<(u32, Field), Refused> {
        let (of, f, is_static) = self.field_of(id)?;
        if !is_static || !self.jvm().is_a(class, of) {
            return Err(NO_FIELD);
        }
        Ok((of, f))
    }

    /// The class that declares it, it, and whether it is static.
    pub(super) fn field_of(&self, id: i64) -> Result<(u32, Field, bool), Refused> {
        let class = self.class_of(id >> 32).map_err(|_| NO_FIELD)?;
        let k = self.class(class);
        let member = k.file.as_ref().and_then(|f| f.fields.get(id as u32 as usize)).ok_or(NO_FIELD)?;
        let is = |f: &&Field| f.name == member.name && f.descriptor == member.descriptor;
        // An object's own come after those of the classes above.
        let is_static = member.flags & STATIC != 0;
        let found = if is_static { k.statics.iter().rfind(is) } else { k.fields.iter().rfind(is) };
        Ok((class, found.ok_or(NO_FIELD)?.clone(), is_static))
    }

    pub(super) fn field_number(class: u32, i: usize) -> i64 {
        (class as i64 + 1) << 32 | i as i64
    }

    /// The object that a thread is for a debugger: the virtual thread, if it carries one.
    pub(super) fn thread_number(&self, t: u32) -> i64 {
        // One that has ended has its object still.
        match &self.process().threads.get(t).map(|t| &t.body) {
            Some(Body::Jvm(t)) if t.current != 0 => t.current,
            Some(Body::Jvm(t)) => t.object,
            _ => 0,
        }
    }

    pub(super) fn thread_of(&self, id: i64) -> Result<u32, Refused> {
        let is = |t: &u32| self.thread(*t).is_some_and(|t| id != 0 && (t.current == id || t.object == id));
        self.process().threads.numbers().find(is).ok_or(NO_THREAD)
    }

    pub(super) fn object_class(&self, id: i64) -> Result<u32, Refused> {
        if id & CLASS_OBJECT != 0 {
            self.class_of(id & !CLASS_OBJECT).map_err(|_| NO_OBJECT)?;
            return self.jvm().class_names.get("java/lang/Class").copied().ok_or(NO_OBJECT);
        }
        self.jvm().object(id).ok().filter(|o| o.at == id as u64).map(|o| o.class).ok_or(NO_OBJECT)
    }

    /// The number of a class's Class object. The JVM makes that object when somebody first needs it, and a debugger that only asks for
    /// it has none made: else the program would run on with another heap than without a debugger.
    pub(super) fn class_object(class: u32) -> i64 {
        CLASS_OBJECT | (class as i64 + 1)
    }

    /// Of which class this is the Class object.
    pub(super) fn class_of_object(&self, id: i64) -> Result<u32, Refused> {
        if id & CLASS_OBJECT != 0 {
            return self.class_of(id & !CLASS_OBJECT).map_err(|_| NO_OBJECT);
        }
        match self.jvm().object(id).map(|o| &o.kind) {
            Ok(Kind::Mirror(class)) => Ok(*class),
            _ => Err(NO_OBJECT),
        }
    }

    /// Where an object is that the debugger has named. None: it is a Class object that hasn't been made.
    pub(super) fn is_at(&self, id: i64) -> Result<Option<i64>, Refused> {
        self.object_class(id)?;
        if id & CLASS_OBJECT == 0 {
            return Ok(Some(id));
        }
        Ok(Some(self.class(self.class_of(id & !CLASS_OBJECT)?).mirror).filter(|at| *at != 0))
    }

    /// The same, and it is made if it hasn't been.
    pub(super) fn made(&mut self, id: i64) -> Result<i64, Refused> {
        match self.is_at(id)? {
            Some(at) => Ok(at),
            None => {
                let class = self.class_of(id & !CLASS_OBJECT)?;
                Ok(self.jvm_mut().mirror(class))
            }
        }
    }

    /// Its frames that a program has, the innermost first.
    pub(super) fn frames(&self, t: u32) -> Vec<Standing> {
        let (Some(thread), jvm) = (self.thread(t), self.jvm()) else { return vec![] };
        let mut all = vec![];
        let is_told = |m: u32| jvm.is_told(m, true) || is_of_a_lambda(&jvm.methods[m as usize]);
        // Its own way back is none of the program's.
        all.extend(self.returning(t).cloned());
        for (frame, f) in thread.frames.iter().enumerate().rev().filter(|f| is_told(f.1.method)) {
            let at = thread.stands(jvm, frame);
            let at = jvm.methods[f.method as usize].bytecode.get(at as usize).copied().unwrap_or(0);
            all.push(Standing { frame, method: f.method, at });
        }
        all
    }

    pub(super) fn frame(&self, t: u32, id: i64) -> Result<Standing, Refused> {
        self.frames(t).into_iter().find(|f| f.frame as i64 == id).ok_or(NO_FRAME)
    }

    /// The object that a call is of, and 0 of a static one's.
    pub(super) fn this(&self, t: u32, f: &Standing) -> i64 {
        let is_static = self.jvm().methods[f.method as usize].flags & STATIC != 0;
        let thread = self.thread(t).filter(|_| !is_static);
        thread.map_or(0, |t| t.slots[t.frames[f.frame].base as usize])
    }

    pub(super) fn line_of(&self, t: u32) -> Option<u16> {
        let (thread, jvm) = (self.thread(t)?, self.jvm());
        let f = thread.frames.last()?;
        jvm.line(&jvm.methods[f.method as usize], f.at as usize)
    }

    pub(super) fn place_told(&self, f: &Standing, out: &mut Out) {
        const NATIVE: u16 = 0x100;
        let m = &self.jvm().methods[f.method as usize];
        let at = if m.flags & NATIVE != 0 { -1 } else { f.at as i64 };
        // An old version is of the class that it was one of, and has no number.
        let now = self.class(m.class).now;
        let (class, number) = now.map_or((m.class, f.method as i64 + 1), |now| (now, 0));
        out.byte(self.class_kind(class)).long(class as i64 + 1).long(number).long(at);
    }

    pub(super) fn class_told(&self, t: u32, c: u32) -> Out {
        let mut out = Out::default();
        out.long(self.thread_number(t)).byte(self.class_kind(c)).long(c as i64 + 1).text(&self.signature(c));
        out.int(self.class_status(c));
        out
    }

    /// What is said of an event but its kind and which wish it is for.
    pub(super) fn event_told(&self, w: &Wish, t: u32) -> Out {
        let mut out = Out::default();
        out.long(self.thread_number(t));
        if w.kind == super::THREAD_BEGINS || w.kind == super::THREAD_ENDS {
            return out;
        }
        match self.frames(t).first() {
            Some(f) => self.place_told(f, &mut out),
            None => out.byte(1).long(0).long(0).long(0).end(),
        }
        if let Some(id) = w.field {
            let (at, value) = self.touches(t);
            let class = (id >> 32) as u32 - 1;
            out.byte(self.class_kind(class)).long(class as i64 + 1).long(id);
            // Null: it is static.
            let object =
                at.and_then(|at| self.jvm().object(at as i64).ok()).filter(|o| !matches!(o.kind, Kind::Statics));
            self.object_told(object.map_or(0, |o| o.at as i64), &mut out);
            if w.kind != READS {
                let f = self.field_of(id).map(|f| f.1.descriptor).unwrap_or_default();
                self.value_told(&f, value, &mut out);
            }
        }
        out
    }

    /// The same of an exception that is about to be thrown, if the wish is about it.
    pub(super) fn throw_told(&self, w: &Wish, t: u32) -> Option<Out> {
        let jvm = self.jvm();
        let thread = self.thread(t)?;
        let (e, caught) = thread.throws(jvm)?;
        let innermost = thread.frames.last()?;
        // The JVM's own methods catch it and throw it again.
        if !jvm.is_told(innermost.method, true) && self.thrown.get(&t) == Some(&e) {
            return None;
        }
        let (class, of_caught, of_uncaught) = w.thrown.unwrap_or((None, true, true));
        let is = class.is_none_or(|c| self.object_class(e).is_ok_and(|x| jvm.is_a(x, c)));
        if !is || !if caught.is_some() { of_caught } else { of_uncaught } {
            return None;
        }
        let mut out = Out::default();
        out.long(self.thread_number(t));
        self.place_told(self.frames(t).first()?, &mut out);
        self.object_told(e, &mut out);
        match caught {
            Some((frame, at)) => {
                let method = thread.frames[frame].method;
                let at = jvm.methods[method as usize].bytecode.get(at as usize).copied().unwrap_or(0);
                self.place_told(&Standing { frame, method, at }, &mut out);
            }
            None => out.byte(1).long(0).long(0).long(0).end(),
        }
        Some(out)
    }

    /// Which address the thread's next step is about, and what it stores there.
    fn touches(&self, t: u32) -> (Option<u64>, i64) {
        use crate::guest::Request;
        match self.world.next_request((self.of.0, self.of.1, t)) {
            Ok(Some(Request::Load { at, .. })) => (Some(at), 0),
            Ok(Some(Request::Store { at, value, .. })) => (Some(at), self.jvm().value_of(at, value)),
            Ok(Some(Request::Swap(s))) => (Some(s.at), self.jvm().value_of(s.at, s.new)),
            _ => (None, 0),
        }
    }

    /// A reference with the letter for what it is.
    pub(super) fn object_told(&self, id: i64, out: &mut Out) {
        let jvm = self.jvm();
        let letter = match self.object_class(id) {
            Err(_) => return out.byte(b'L').long(0).end(),
            Ok(c) => {
                let is = |name: &str| jvm.class_names.get(name).is_some_and(|above| jvm.is_a(c, *above));
                match () {
                    _ if jvm.classes[c as usize].element.is_some() => b'[',
                    _ if is("java/lang/String") => b's',
                    _ if is("java/lang/Class") => b'c',
                    _ if is("java/lang/Thread") => b't',
                    _ if is("java/lang/ThreadGroup") => b'g',
                    _ if is("java/lang/ClassLoader") => b'l',
                    _ => b'L',
                }
            }
        };
        out.byte(letter).long(match jvm.object(id).map(|o| &o.kind) {
            Ok(Kind::Mirror(class)) => Self::class_object(*class),
            _ => id,
        });
    }

    /// A value of a type, with its letter.
    pub(super) fn value_told(&self, descriptor: &str, v: i64, out: &mut Out) {
        match descriptor.as_bytes().first() {
            Some(b'L' | b'[') => self.object_told(v, out),
            Some(letter) => {
                out.byte(*letter);
                Self::bare(*letter, v, out);
            }
            None => out.byte(b'V').end(),
        }
    }

    /// The same without the letter.
    pub(super) fn bare(letter: u8, v: i64, out: &mut Out) {
        match size(letter) {
            0 => out,
            1 => out.byte(v as u8),
            2 => out.short(v as u16),
            4 => out.int(v as i32),
            _ => out.long(v),
        };
    }

    /// As memory has it: a store that waits in a thread isn't there yet.
    pub(super) fn at(&self, at: u64, descriptor: &str) -> i64 {
        let e = Element::of(descriptor);
        e.loaded(self.process().memory.at(at, e.size()))
    }

    /// Into memory at once, where all threads see it.
    pub(super) fn puts(&mut self, at: u64, descriptor: &str, v: i64) {
        let e = Element::of(descriptor);
        let size = e.size() as usize;
        let (m, p) = self.of;
        let process = &mut self.world.machines[m as usize].processes[p as usize];
        process.memory.debugger_stores(at, &process.memory.byte_order().bytes(e.stored(v), size));
    }

    /// A value for a place of this type, as the debugger gives it: of the type, and if it is an object, one that is there.
    pub(super) fn given_for(&mut self, descriptor: &str, data: &mut In) -> Result<i64, Refused> {
        let v = self.given(descriptor.as_bytes()[0], data)?;
        if matches!(descriptor.as_bytes()[0], b'L' | b'[') && v != 0 && !self.is_of(v, descriptor)? {
            return Err(MISMATCH);
        }
        Ok(v)
    }

    /// The same with a letter before it that says what the debugger takes the place for.
    pub(super) fn said_for(&mut self, descriptor: &str, data: &mut In) -> Result<i64, Refused> {
        let (said, is) = (data.byte()?, descriptor.as_bytes()[0]);
        if said != is && !(is_reference(said) && is_reference(is)) {
            return Err(MISMATCH);
        }
        self.given_for(descriptor, data)
    }

    /// Whether an object can stand where a type is wanted.
    pub(super) fn is_of(&self, object: i64, descriptor: &str) -> Result<bool, Refused> {
        let (jvm, class) = (self.jvm(), self.object_class(object)?);
        if descriptor.starts_with('[') {
            return Ok(jvm.class_names.get(descriptor).is_some_and(|above| jvm.is_a(class, *above)));
        }
        // By its name: a class of another loader has the same one.
        let wanted = plain(descriptor).trim_start_matches('L').trim_end_matches(';').to_string();
        let is = |c: u32| plain(&self.class(c).name) == wanted;
        Ok(is(class) || self.class(class).all.iter().any(|c| is(*c)))
    }

    /// A value of this type that the debugger gives.
    pub(super) fn given(&mut self, letter: u8, data: &mut In) -> Result<i64, Refused> {
        let v = data.number(size(letter))?;
        if is_reference(letter) && v != 0 {
            return self.made(v);
        }
        Ok(match letter {
            b'C' => v as u16 as i64,
            b'Z' => (v != 0) as i64,
            // The bits of a float.
            b'F' => v as u32 as i64,
            _ => v,
        })
    }

    pub(super) fn sets_local(&mut self, t: u32, frame: usize, slot: usize, v: i64) -> Result<(), Refused> {
        let (m, p) = self.of;
        let process = &mut self.world.machines[m as usize].processes[p as usize];
        let (Program::Jvm(jvm), Some(Body::Jvm(thread))) =
            (&process.program, process.threads.get_mut(t).map(|t| &mut t.body))
        else {
            return Err(NO_THREAD);
        };
        let f = thread.frames.get(frame).ok_or(NO_FRAME)?;
        if slot >= jvm.methods[f.method as usize].locals as usize {
            return Err(NO_SLOT);
        }
        thread.slots.set(f.base as usize + slot, v);
        Ok(())
    }

    /// The type of the variable that is in a slot where a call stands, as the class file says it. None if it says nothing of the method's
    /// variables.
    pub(super) fn local_type(&self, f: &Standing, slot: usize) -> Result<Option<String>, Refused> {
        let m = &self.jvm().methods[f.method as usize];
        let (file, member) = (self.class(m.class).file.as_ref(), self.jvm().member_of(m));
        let Some((code, file)) = member.and_then(|m| m.code.as_ref()).filter(|c| !c.names.is_empty()).zip(file) else {
            return Ok(None);
        };
        // One begins after the store that gives it its first value.
        let is =
            |[from, n, _, _, s]: &&[u16; 5]| *s as usize == slot && (*from..=from.saturating_add(*n)).contains(&f.at);
        let found = code.names.iter().find(is).ok_or(NO_SLOT)?;
        Ok(file.text(found[3]).ok().map(String::from))
    }

    /// A field of an object by its name, and 0 if it has none.
    pub(super) fn named(&self, object: i64, name: &str) -> i64 {
        let (Ok(c), Ok(Some(object))) = (self.object_class(object), self.is_at(object)) else { return 0 };
        let f = self.class(c).fields.iter().find(|f| f.name == name);
        f.map_or(0, |f| self.at(object as u64 + f.at as u64, &f.descriptor))
    }

    pub(super) fn text(&self, reference: i64) -> Option<String> {
        self.jvm().java_text(reference, &self.process().memory)
    }
}

/// The types of a method's parameters, out of its name with them: `Till.pay(I[Ljava/lang/String;)V`.
pub(super) fn parameter_types(method: &str) -> Vec<String> {
    let mut rest = method.split_once('(').and_then(|m| m.1.rsplit_once(')')).map_or("", |m| m.0);
    let mut all = vec![];
    while !rest.is_empty() {
        let dimensions = rest.len() - rest.trim_start_matches('[').len();
        let is_class = rest.as_bytes().get(dimensions) == Some(&b'L');
        let end = if is_class { rest.find(';').unwrap_or(rest.len() - 1) + 1 } else { dimensions + 1 };
        let (one, more) = rest.split_at(end);
        all.push(one.to_string());
        rest = more;
    }
    all
}

/// Whether a value with this letter is an object's number, or null.
pub(super) fn is_reference(letter: u8) -> bool {
    size(letter) == 8 && !matches!(letter, b'J' | b'D')
}

/// How many bytes a value has, by the letter of its type.
pub(super) fn size(letter: u8) -> u8 {
    match letter {
        b'Z' | b'B' => 1,
        b'C' | b'S' => 2,
        b'I' | b'F' => 4,
        b'V' => 0,
        _ => 8,
    }
}

/// The JVM makes a lambda's class itself, without a file.
fn is_of_a_lambda(m: &Method) -> bool {
    m.member.is_none() && is_lambda(&m.name)
}

/// The names and descriptors of the methods that a lambda's class has.
pub(super) fn methods_of_lambda(jvm: &Jvm, class: u32) -> Vec<(u32, &str, &str)> {
    let all = (0..).zip(jvm.methods.iter()).filter(|(_, m)| m.class == class && is_of_a_lambda(m));
    all.filter_map(|(n, m)| {
        let (_, short) = m.name.rsplit_once('.').filter(|n| n.1.contains('('))?;
        let at = short.find('(')?;
        Some((n, &short[..at], &short[at..]))
    })
    .collect()
}

/// Of the methods of a class those with a class file's code behind them, in its order: the member and the JVM's number.
pub(super) fn methods_of(jvm: &Jvm, class: u32) -> Vec<(usize, u32)> {
    let all = (0..).zip(jvm.methods.iter()).filter(|(_, m)| m.class == class && m.own.is_none());
    let mut all: Vec<_> = all.filter_map(|(n, m)| Some((m.member? as usize, n))).collect();
    all.sort_unstable();
    all.dedup_by_key(|m| m.0);
    all
}
