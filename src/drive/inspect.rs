//! What a program has at a moment, as data: threads, their calls and locals, objects and static fields.

use super::*;
use crate::drive::Who;
use crate::guest::Stop;
use crate::jvm::link::{descriptor_of, types};
use crate::jvm::loaders::{shown, told};
use crate::jvm::thread::Frame;
use crate::jvm::{Element, Field, Jvm, Kind};
use crate::memory::Memory;
use crate::os::{Body, Machine, Process};
use crate::world::World;
use std::ops::Range;

/// An instruction of a method.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Instruction {
    /// Where it stands in the engine's own code.
    pub code_index: u32,
    /// The instruction of the class file that it comes of, as `javap -c` numbers them and [`Point::Instruction`] takes it.
    /// Several can come of one.
    pub bytecode_index: u16,
    pub line: Option<u16>,
    pub text: String,
}

/// An instruction that a method's compiled code leaves out: a thread that comes to it goes on in the interpreter, or with C1
/// looks up first what it names.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct UncompiledPlace {
    /// As `shop.Till.pay`: the method itself, or one that was inlined.
    pub method: String,
    pub instruction: Instruction,
    /// `unresolved`: the class, field or method that it names isn't known: to C2 if nobody has done it yet, to C1 if the class
    /// isn't loaded. `branch never taken`: the compiler was told so.
    pub reason: String,
}

/// One call that a thread is in.
#[derive(Clone, PartialEq, Debug)]
pub struct Call {
    /// With dots.
    pub class: String,
    /// The number of the class's loader, if it is one of the program's own; [`World::look`] at `jvm` tells them apart too.
    pub loader: Option<u32>,
    pub method: String,
    pub descriptor: String,
    pub line: Option<u16>,
    /// Where in the class file's bytes; none if the JVM made the method.
    pub bytecode: Option<u16>,
    /// The next instruction; of a frame that called, the call.
    pub instruction: String,
    pub locals: Vec<i64>,
    pub operands: Vec<i64>,
    /// The names that the class file has for locals here, and which local each is. Without any: `this`, `arg0` and so on.
    pub names: Vec<(String, u16)>,
    /// These locals' types, as descriptors, and their values by them.
    pub descriptors: Vec<String>,
    pub values: Vec<Value>,
    /// The source file with the directories of its package, `com/acme/Till.java`, if the class file says it.
    pub source: Option<String>,
}

/// A thing in a JVM's heap.
#[derive(Clone, PartialEq, Debug)]
pub enum HeapObject {
    Text(String),
    /// Its class, its length, and the values of the elements that were asked for.
    Array(String, usize, Vec<Value>),
    /// Its class and its fields, those of the classes above it first.
    Object(String, Vec<(String, Value)>),
    /// A Class object, of the class of this name.
    Class(String),
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Value {
    Truth(bool),
    Char(u16),
    Whole(i64),
    Float(f64),
    /// Where the object is; 0 is null.
    Reference(i64),
}

impl World {
    pub(super) fn process_of(&self, (m, p): (u32, u32)) -> Option<&Process> {
        self.machines.get(m as usize)?.processes.get(p as usize)
    }

    /// All threads that there are, those that are gone too.
    pub fn threads(&self) -> Vec<Who> {
        let mut all = Vec::new();
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                all.extend(process.threads.numbers().map(|t| (m, p, t)));
            }
        }
        all
    }

    /// Those of them that aren't gone.
    pub fn living_threads(&self) -> Vec<Who> {
        let of = |(m, machine): (u32, &Machine)| {
            let all = (0..).zip(&machine.processes);
            all.flat_map(move |(p, process)| process.living.iter().map(move |t| (m, p, *t))).collect::<Vec<_>>()
        };
        (0..).zip(&self.machines).flat_map(of).collect()
    }

    pub fn is_gone(&self, (m, p, t): Who) -> bool {
        self.process_of((m, p)).and_then(|p| p.threads.get(t)).is_none_or(|t| t.gone)
    }

    /// How many of the thread's stores aren't in memory yet.
    pub fn pending_store_count(&self, (m, p, t): Who) -> usize {
        self.process_of((m, p)).map_or(0, |p| p.memory.waiting(t).len())
    }

    /// The thread could do its next step now.
    pub fn can_go(&self, (m, p, t): Who) -> Result<bool, Stop> {
        let Some(machine) = self.machines.get(m as usize) else { return Ok(false) };
        Ok(machine.next_request(p, t)?.is_some_and(|r| machine.ways(p, t, &r) > 0))
    }

    /// The name of its Thread object: of the virtual thread, if it carries one.
    pub fn thread_name(&self, (m, p, t): Who) -> Option<String> {
        let process = self.process_of((m, p))?;
        let Body::Jvm(thread) = &process.threads.get(t)?.body else { return None };
        process.thread_object_name(if thread.current != 0 { thread.current } else { thread.object })
    }

    /// The name of its own Thread object, whatever virtual thread it carries.
    pub(super) fn own_name(&self, (m, p, t): Who) -> Option<String> {
        let process = self.process_of((m, p))?;
        let Body::Jvm(thread) = &process.threads.get(t)?.body else { return None };
        process.thread_object_name(thread.object)
    }

    /// If a thread is about to throw an exception: which, and whether its program catches it.
    pub fn pending_exception(&self, (m, p, t): Who) -> Option<(i64, bool)> {
        let process = self.process_of((m, p))?;
        let Body::Jvm(thread) = &process.threads.get(t)?.body else { return None };
        thread.throws(process.jvm()?).map(|(e, caught)| (e, caught.is_some()))
    }

    /// The calls that a thread of a JVM is in, the innermost first.
    /// Where the source goes on for a thread: over what its line calls, into that, or out of its call. In classes of these names, with
    /// a `*` at an end, it goes on too. None: the thread is in no method.
    pub fn next_line(&self, who: Who, goes: StepScope, without: Vec<String>) -> Option<Point> {
        let calls = self.calls(who);
        Some(Point::Next { deep: calls.len(), line: calls.first()?.line, goes, without })
    }

    pub fn calls(&self, (m, p, t): Who) -> Vec<Call> {
        let process = self.process_of((m, p));
        let thread = process.and_then(|p| p.threads.get(t)).map(|t| &t.body);
        let (Some(jvm), Some(Body::Jvm(thread))) = (process.and_then(Process::jvm), thread) else { return vec![] };
        calls_in(jvm, &thread.frames, &thread.slots)
    }

    /// Whether a thread of a JVM is within a call of this method, of whatever loader's class, named as for
    /// [`Point::Method`].
    pub fn is_in(&self, (m, p, t): Who, method: &str) -> bool {
        let process = self.process_of((m, p));
        let thread = process.and_then(|p| p.threads.get(t)).map(|t| &t.body);
        let (Some(jvm), Some(Body::Jvm(thread))) = (process.and_then(Process::jvm), thread) else { return false };
        thread.frames.iter().any(|f| is_method(&jvm.methods[f.method as usize].name, method))
    }

    /// What is at a reference, as memory has it: a store that waits in a thread isn't in it yet. Of an array, these elements, as
    /// far as it has them: there can be more than memory has room for, since pages that nobody stored to take none.
    pub fn heap_object(&self, of: (u32, u32), reference: i64, elements: Range<usize>) -> Option<HeapObject> {
        let process = self.process_of(of)?;
        process.jvm()?.thing(reference, elements, &process.memory)
    }

    /// A static field, `Class.field`, as memory has it. None: there is no such class yet, or no such field.
    pub fn static_field(&self, of: (u32, u32), name: &str) -> Option<Value> {
        let (f, at) = self.static_at(of, name)?;
        Some(value(f, at - f.at as u64, &self.process_of(of)?.memory))
    }

    /// The static fields that a class declares itself, as memory has them; none if it isn't there yet.
    pub fn statics(&self, of: (u32, u32), class: &str) -> Vec<(String, Value)> {
        let Some((process, jvm)) = self.process_of(of).and_then(|p| Some((p, p.jvm()?))) else { return vec![] };
        let Some(c) = jvm.classes.iter().find(|c| c.statics_at != 0 && shown(&c.name) == class) else { return vec![] };
        c.statics.iter().map(|f| (f.name.clone(), value(f, c.statics_at, &process.memory))).collect()
    }

    /// The names of the classes that a JVM has loaded, without those of arrays.
    pub fn class_names(&self, of: (u32, u32)) -> Vec<String> {
        let Some(jvm) = self.process_of(of).and_then(|p| p.jvm()) else { return vec![] };
        jvm.classes.iter().filter(|c| c.element.is_none()).map(|c| shown(&c.name)).collect()
    }

    /// Where the objects of a class are, the oldest first and at the most so many: of this class itself, by its name
    /// as the heap's list of classes has it (`shop.Till`, `int[]`), and not of the classes below it.
    pub fn objects_of(&self, of: (u32, u32), class: &str, most: usize) -> Vec<u64> {
        let Some(jvm) = self.process_of(of).and_then(|p| p.jvm()) else { return vec![] };
        let is =
            |o: &&crate::jvm::Object| o.kind != Kind::Statics && told(&jvm.classes[o.class as usize].name) == class;
        jvm.objects.iter().filter(is).take(most).map(|o| o.at).collect()
    }

    /// Where a JVM has a reference to an object: the static fields, the fields and the elements, by their addresses, the oldest
    /// object's first and at the most so many. Stores that wait and what threads have in their locals aren't among them.
    pub fn references_to(&self, of: (u32, u32), object: i64, most: usize) -> Vec<u64> {
        let Some((process, jvm)) = self.process_of(of).and_then(|p| Some((p, p.jvm()?))) else { return vec![] };
        let size = Element::Reference.size() as u64;
        let has = |at: &u64| Element::Reference.loaded(process.memory.at(*at, Element::Reference.size())) == object;
        let mut found = vec![];
        for o in jvm.objects.iter() {
            if found.len() >= most {
                break;
            }
            let c = &jvm.classes[o.class as usize];
            let left = most - found.len();
            let fields = match o.kind {
                Kind::Array(n) if c.each == Element::Reference => {
                    let first = o.at + jvm.first(c.each);
                    // What nobody stored to has nulls, and a long array can be nearly all of that.
                    let from = |at: u64| {
                        let at = if object == 0 { at } else { process.memory.written(at)? / size * size };
                        (at < first + n as u64 * size).then_some(at)
                    };
                    let slots = std::iter::successors(from(first), |at| from(at + size));
                    found.extend(slots.filter(has).take(left));
                    continue;
                }
                Kind::Array(_) | Kind::Bytes(_) | Kind::Raw => continue,
                Kind::Statics => &c.statics,
                Kind::Instance | Kind::Lambda(_) | Kind::Mirror(_) => &c.fields,
            };
            let references = fields.iter().filter(|f| Element::of(&f.descriptor) == Element::Reference);
            found.extend(references.map(|f| o.at + f.at as u64).filter(has).take(left));
        }
        found
    }

    /// The same places by their names: `Till.first`, `Box@4096.value`, `Object[3]@4096[1]`.
    pub fn named_references_to(&self, of: (u32, u32), object: i64, most: usize) -> Vec<String> {
        let Some(jvm) = self.process_of(of).and_then(|p| p.jvm()) else { return vec![] };
        let places = self.references_to(of, object, most);
        places.into_iter().filter_map(|at| Some(jvm.typed(at)?.name)).collect()
    }

    /// Of each loaded class of this name, with its package or without: its whole name, its fields (those of the classes
    /// above too, and its static ones), and its methods.
    pub fn members_named(&self, of: (u32, u32), class: &str) -> Vec<(String, Vec<String>, Vec<String>)> {
        let Some(jvm) = self.process_of(of).and_then(|p| p.jvm()) else { return vec![] };
        let class = class.replace('/', ".");
        let is = |c: &crate::jvm::Class| c.element.is_none() && is_class(&shown(&c.name), &class);
        let members = |(n, c): (u32, &crate::jvm::Class)| {
            let fields = c.fields.iter().chain(c.statics.iter()).map(|f| f.name.clone()).collect();
            let own = jvm.methods.iter().filter(|m| m.class == n && m.member.is_some());
            (shown(&c.name), fields, own.map(|m| super::point::parted(&m.name).1.to_string()).collect())
        };
        (0..).zip(&jvm.classes).filter(|(_, c)| is(c)).map(members).collect()
    }

    /// The classes of this name in the JDK of a machine, loaded or not.
    pub fn jdk_classes_named(&self, m: u32, name: &str) -> Vec<String> {
        let jdk = self.machines.get(m as usize).and_then(|m| m.disk.jdk.as_ref());
        jdk.map_or(vec![], |jdk| jdk.classes_named(name))
    }

    /// The field, and where it is.
    pub(crate) fn static_at(&self, of: (u32, u32), name: &str) -> Option<(&Field, u64)> {
        let jvm = self.process_of(of)?.jvm()?;
        let name = name.replace('/', ".");
        let (class, field) = name.rsplit_once('.')?;
        // Which loader's it is only if that is said.
        let is_said = class.contains(" of loader ");
        let found = |c: &&crate::jvm::Class| is_class(&if is_said { told(&c.name) } else { shown(&c.name) }, class);
        jvm.classes.iter().filter(found).find_map(|c| {
            let f = c.statics.iter().find(|f| f.name == field)?;
            (c.statics_at != 0).then(|| (f, c.statics_at + f.at as u64))
        })
    }
}

impl Process {
    /// The name that a Thread object has.
    pub(crate) fn thread_object_name(&self, object: i64) -> Option<String> {
        let jvm = self.jvm()?;
        match jvm.thing(object, 0..0, &self.memory)? {
            HeapObject::Object(_, fields) => match fields.iter().find(|f| f.0 == "name")?.1 {
                Value::Reference(name) => jvm.java_text(name, &self.memory),
                Value::Truth(_) | Value::Char(_) | Value::Whole(_) | Value::Float(_) => None,
            },
            HeapObject::Text(_) | HeapObject::Array(..) | HeapObject::Class(_) => None,
        }
    }
}

/// The calls of these frames, whose slots these are: the innermost frame is the last, and the first call.
pub(super) fn calls_in(jvm: &Jvm, frames: &[Frame], slots: &[i64]) -> Vec<Call> {
    let (mut all, mut end) = (Vec::new(), slots.len());
    for (i, f) in frames.iter().rev().enumerate() {
        let method = &jvm.methods[f.method as usize];
        let at = f.at as usize - (i > 0 && f.at > 0) as usize;
        let base = f.base as usize;
        let operands = (base + method.locals as usize).min(end);
        let (class, name, descriptor) = parted(&method.name);
        let bytecode = method.bytecode.get(at).copied();
        let file = jvm.classes[method.class as usize].file.as_ref();
        let code = method.member.and_then(|n| file?.methods[n as usize].code.as_ref());
        let here = |from: u16, n: u16| bytecode.is_some_and(|b| b >= from && b as u32 <= from as u32 + n as u32);
        let named: Vec<_> = code.into_iter().flat_map(|c| &c.names).filter(|n| here(n[0], n[1])).collect();
        let text = |i: u16| file.and_then(|f| f.text(i).ok()).unwrap_or_default().to_string();
        let mut names: Vec<_> = named.iter().map(|n| (text(n[2]), n[4])).collect();
        let mut descriptors: Vec<_> = named.iter().map(|n| text(n[3])).collect();
        if method.member.is_some() && code.is_none_or(|c| c.names.is_empty()) {
            (names, descriptors) = parameters(jvm, method, class, descriptor, &slots[base..operands]);
        }
        let values = names.iter().zip(&descriptors).map(|(n, d)| typed(d, slots[base + n.1 as usize])).collect();
        all.push(Call {
            class: shown(class),
            loader: class.rsplit_once("//").and_then(|c| c.1.parse().ok()),
            method: name.into(),
            descriptor: descriptor.into(),
            line: jvm.line(method, at),
            bytecode,
            instruction: method.code.get(at).map_or(String::new(), |i| jvm.named(*i)),
            locals: slots[base..operands].to_vec(),
            operands: slots[operands..end].to_vec(),
            names,
            descriptors,
            values,
            source: jvm.source(method.class),
        });
        end = base;
    }
    all
}

/// `this`, `arg0`, `arg1` and so on, with their locals and types. As for variables with names, what the method stored there since
/// counts. One that has no object any more is left out: a collection can take what the method no longer uses.
fn parameters(
    jvm: &Jvm,
    method: &crate::jvm::Method,
    class: &str,
    descriptor: &str,
    locals: &[i64],
) -> (Vec<(String, u16)>, Vec<String>) {
    let this = (method.flags & 0x8 == 0).then(|| ("this".to_string(), descriptor_of(class)));
    let given = types(descriptor).0.into_iter().enumerate().map(|(i, t)| (format!("arg{i}"), t.to_string()));
    let mut slot = 0;
    let mut all = (vec![], vec![]);
    for (name, t) in this.into_iter().chain(given) {
        let (e, at) = (Element::of(&t), slot);
        slot += 1 + matches!(&*t, "J" | "D") as u16;
        let Some(v) = locals.get(at as usize) else { break };
        if e != Element::Reference || *v == 0 || jvm.object(*v).is_ok() {
            all.0.push((name, at));
            all.1.push(t);
        }
    }
    all
}

pub(super) fn value(f: &Field, object: u64, memory: &Memory) -> Value {
    let e = Element::of(&f.descriptor);
    read(e, &f.descriptor, e.loaded(memory.at(object + f.at as u64, e.size())))
}

/// What a slot of a thread has, by the descriptor of its type.
pub(super) fn typed(descriptor: &str, v: i64) -> Value {
    read(Element::of(descriptor), descriptor, v)
}

pub(crate) fn read(e: Element, descriptor: &str, v: i64) -> Value {
    match (e, descriptor) {
        (Element::Truth, _) => Value::Truth(v != 0),
        (Element::Char, _) => Value::Char(v as u16),
        (Element::Reference, _) => Value::Reference(v),
        (_, "F") => Value::Float(f32::from_bits(v as u32) as f64),
        (_, "D") => Value::Float(f64::from_bits(v as u64)),
        _ => Value::Whole(v),
    }
}

/// A class as a program is shown it, an array as `int[]`: whatever its loader is.
pub(super) fn named(class: &str) -> String {
    let name = told(class);
    name.split(" of loader ").next().unwrap_or(&name).into()
}

/// What is read of a JVM's objects and classes for whoever looks at them.
pub(crate) trait Inspects {
    /// A class's source file, with the directories of its package.
    fn source(&self, class: u32) -> Option<String>;
    fn java_text(&self, reference: i64, memory: &Memory) -> Option<String>;
    fn thing(&self, reference: i64, elements: Range<usize>, memory: &Memory) -> Option<HeapObject>;
    /// A String's, by its bytes and how they are coded.
    fn characters(&self, fields: &[(String, Value)], memory: &Memory) -> Option<String>;
}

impl Inspects for Jvm {
    fn source(&self, class: u32) -> Option<String> {
        let class = &self.classes[class as usize];
        let file = class.file.as_ref()?.source.as_ref()?;
        let package = class.name.rsplit_once("//").map_or(&*class.name, |n| n.0).rsplit_once('/');
        Some(package.map_or(file.clone(), |p| format!("{}/{file}", p.0)))
    }

    fn java_text(&self, reference: i64, memory: &Memory) -> Option<String> {
        match self.thing(reference, 0..0, memory)? {
            HeapObject::Text(t) => Some(t),
            HeapObject::Array(..) | HeapObject::Object(..) | HeapObject::Class(_) => None,
        }
    }

    fn thing(&self, reference: i64, elements: Range<usize>, memory: &Memory) -> Option<HeapObject> {
        let o = self.object(reference).ok().filter(|o| o.at == reference as u64)?;
        let class = &self.classes[o.class as usize];
        let element = |i: u32| {
            let at = o.at + self.first(class.each) + i as u64 * class.each.size() as u64;
            class.each.loaded(memory.at(at, class.each.size()))
        };
        Some(match &o.kind {
            Kind::Array(n) => {
                let of = class.name.trim_start_matches('[');
                let of = if class.name.starts_with("[[") { "" } else { of };
                let (length, to) = (*n as usize, elements.end.min(*n as usize));
                let values = (elements.start..to).map(|i| read(class.each, of, element(i as u32))).collect();
                HeapObject::Array(named(&class.name), length, values)
            }
            Kind::Mirror(c) => HeapObject::Class(named(&self.classes[*c as usize].name)),
            Kind::Instance | Kind::Lambda(_) => {
                let fields: Vec<_> = class.fields.iter().map(|f| (f.name.clone(), value(f, o.at, memory))).collect();
                if *class.name == *"java/lang/String" {
                    if let Some(text) = self.characters(&fields, memory) {
                        return Some(HeapObject::Text(text));
                    }
                }
                HeapObject::Object(named(&class.name), fields)
            }
            Kind::Statics | Kind::Raw | Kind::Bytes(_) => return None,
        })
    }

    fn characters(&self, fields: &[(String, Value)], memory: &Memory) -> Option<String> {
        let of = |name: &str| fields.iter().find(|f| f.0 == name).map(|f| f.1);
        let (Value::Reference(bytes), Value::Whole(coder)) = (of("value")?, of("coder")?) else { return None };
        let array = self.object(bytes).ok().filter(|o| o.at == bytes as u64)?;
        let Kind::Array(length) = array.kind else { return None };
        let bytes = memory.bytes(array.at + self.first(Element::Byte), length as usize);
        Some(match coder {
            0 => bytes.iter().map(|b| *b as char).collect(),
            _ => {
                let pairs: Vec<u16> = bytes.chunks_exact(2).map(|b| memory.byte_order().number(b) as u16).collect();
                String::from_utf16_lossy(&pairs)
            }
        })
    }
}
