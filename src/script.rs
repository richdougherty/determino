//! For whoever drives a world by a program of their own, in another language too: what a debugger would answer, as data and
//! not as text, and a run that stops at places. Like `drive.rs`, nothing here is part of a world, and nothing is chosen
//! in secret: [`Run`] says in which order it goes.

use crate::drive::Who;
use crate::guest::{Request, Stop};
use crate::jvm::link::ABSTRACT;
use crate::jvm::loaders::{shown, told};
use crate::jvm::{Element, Field, Ins, Jvm, Kind, Method};
use crate::memory::{Memory, Swap};
use crate::os::stretch::Stretch;
use crate::os::{Body, Process, Program};
use crate::outside::Waited;
use crate::profile::Profile;
use crate::world::{Step, World};
use std::collections::HashMap;

/// Whoever is told where a run comes past: the world as it is there, which thread, which point, and after how many steps.
pub type Tells<'t> = &'t mut dyn FnMut(&World, Who, usize, u64);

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
    /// The names that the class file has for locals here, if it has any, and which local each is.
    pub names: Vec<(String, u16)>,
    /// These locals' types, as descriptors, and their values by them.
    pub descriptors: Vec<String>,
    pub values: Vec<Value>,
    /// The source file with the directories of its package, `com/acme/Till.java`, if the class file says it.
    pub source: Option<String>,
}

/// A thing in a JVM's heap.
#[derive(Clone, PartialEq, Debug)]
pub enum Thing {
    Text(String),
    /// Its class and the values of its elements.
    Array(String, Vec<Value>),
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

/// A place in a program where a thread is to stop. A class is named with its package or without, with dots or slashes.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Point {
    /// Before the first instruction of a method: `Class.method`, or with a descriptor for one of several. Of a method without
    /// code, an interface's for example, it is each that implements it.
    Method(String),
    /// Before the first instruction of a line, in a method or anywhere in a class.
    Line(String, u16),
    /// Before the first instruction of a line of a source file, `com/acme/Till.java`, in whatever class it is.
    Source(String, u16),
    /// Before the instruction that is so far into a method's bytes, as `javap -c` numbers them.
    Instruction(String, u16),
    /// Before a step that has to do with this place: `Class.field`, of whatever object, by the name of its own class or
    /// of one above that; or `Class[]`, an element of such an array. And only if the step is one of
    /// that kind, if that isn't empty: load, store, swap, lock, try lock, unlock, wait, notify and so on.
    Place(String, String),
    /// Before a step whose description has this text.
    Text(String),
    /// Before an object of this class is made, or an array of it with `[]`: there `Step::Fail` lets it fail.
    New(String),
    /// Before the very first step of a thread with this name; or of any thread, if it is empty.
    Begins(String),
    /// The thread is gone, on this run if the point isn't for certain threads.
    Ends,
    /// A thread has just written to its machine's console, and in what that says since the run began is this text. Of the machine
    /// with this number, or any.
    Says(Option<u32>, String),
    /// Where the source goes on for a thread that was so many calls deep at this line: another line of the same call or of
    /// one that called it; or of one that it calls, too. Where there is no line, it goes on. With no line given it is
    /// wherever the next instruction is. In classes of these names, with a `*` at an end, it goes on too.
    Next { deep: usize, line: Option<u16>, goes: Goes, without: Vec<String> },
    /// Before this instruction, by its place in the class file's bytes, of a method of this process by its number.
    Code((u32, u32), u32, u16),
    /// A class of one of these names has just been defined, by this thread: nothing of it has run. With a `*` at an end.
    Defines(Vec<String>),
    /// Before an exception is thrown, by an instruction or by the JVM.
    Throws,
    /// Wherever it stands.
    Any,
}

/// How far a [`Point::Next`] goes.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Goes {
    Into,
    Over,
    /// To the caller, in the middle of its line.
    Out,
}

/// `java.*`, `*.Main` or `a.Main`; and `*`.
pub(crate) fn is_like(name: &str, pattern: &str) -> bool {
    match (pattern.strip_prefix('*'), pattern.strip_suffix('*')) {
        (Some(end), _) => name.ends_with(end),
        (_, Some(start)) => name.starts_with(start),
        _ => name == pattern,
    }
}

/// How a run ended.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Ended {
    /// This thread stands at the point of this number.
    At(Who, usize),
    /// Nothing can happen, but perhaps what is held.
    Rests,
    /// So many steps were done as were allowed.
    Long,
    /// Whoever drives was asked and wanted the end ([`World::asks_to_end`]).
    Interrupted,
}

/// How many stores of a thread wait at most in a [`Run`]: with one more the first goes to memory. x86 processors have room
/// for some 50 to 110. A world itself allows any number; but each load looks through them all, so that a thread that
/// stores a hundred thousand and goes on alone would take minutes.
const ROOM: usize = 64;

/// A run in a plain order. The first thread that can go does so for `turn` steps at most, then the next that can, and round
/// again. Where there are several, the stores and loads that wait are done after each round, so that a thread that spins sees in
/// the end what it waits for. If no thread can go, the machines' own steps come: stores that wait, the disk, packets. If there is none of these
/// either, time goes by, on all machines alike, as much as the first wait that ends needs. A packet is never lost.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Run {
    /// These threads stand still, and so does what they stored or put off and isn't in memory yet.
    pub hold: Vec<Who>,
    /// If it isn't empty, all but these stand still.
    pub only: Vec<Who>,
    /// Each with the threads that it is for: none are all.
    pub points: Vec<(Vec<Who>, Point)>,
    pub turn: u64,
    pub most: u64,
    /// So many nanoseconds may go by when nothing else can happen. A wait that is over later isn't begun: the run rests.
    pub time: u64,
    /// What one socket sends to another arrives at once. If not, only the steps that whoever drives does himself let it.
    pub arrives: bool,
    /// The disks do what waits once nothing else can happen. If not, what programs don't sync stays unsafe.
    pub disk: bool,
    /// These have been told of already, where they stand now: they count again once they have gone on.
    pub past: Vec<Who>,
}

impl Default for Run {
    fn default() -> Run {
        Run {
            hold: vec![],
            only: vec![],
            points: vec![],
            turn: 10_000,
            most: u64::MAX,
            time: u64::MAX,
            arrives: true,
            disk: true,
            past: vec![],
        }
    }
}

/// A process's methods that a point is about, each looked at once: none, or at which instructions.
type Known = HashMap<(u32, u32, u32), Option<Vec<bool>>>;

/// Which of a process's methods no point is in: each looked at once.
#[derive(Default)]
struct Free(HashMap<(u32, u32), Vec<Option<bool>>>);

impl Free {
    fn is_in_none(&mut self, points: &[(Vec<Who>, Point)], jvm: &Jvm, (m, p, method): (u32, u32, u32)) -> bool {
        let all = self.0.entry((m, p)).or_default();
        if all.len() <= method as usize {
            all.resize(jvm.methods.len().max(method as usize + 1), None);
        }
        *all[method as usize].get_or_insert_with(|| points.iter().all(|(_, point)| point.within(jvm, method).is_none()))
    }
}

/// `java.util.Map` for `java.util.Map` and for `Map`; `Map$Entry` for `Map$Entry`, and `Entry` too.
fn is_class(name: &str, wanted: &str) -> bool {
    let ends = name.len().checked_sub(wanted.len()).filter(|_| name.ends_with(wanted));
    ends.is_some_and(|n| n == 0 || matches!(name.as_bytes()[n - 1], b'.' | b'$'))
}

/// A class as a program is shown it, an array as `int[]`: whatever its loader is.
fn named(class: &str) -> String {
    let name = told(class);
    name.split(" of loader ").next().unwrap_or(&name).into()
}

/// `Class.name(descriptor)`, as the JVM has it, in three parts.
fn parted(name: &str) -> (&str, &str, &str) {
    let (before, descriptor) = name.split_at(name.find('(').unwrap_or(name.len()));
    let (class, method) = before.rsplit_once('.').unwrap_or(("", before));
    (class, method, descriptor)
}

/// Where in a method the line begins, each time that it does: a jump back within it isn't another beginning.
fn begins(jvm: &Jvm, m: &Method, line: u16) -> Option<Vec<bool>> {
    let on: Vec<bool> = (0..m.code.len()).map(|at| jvm.line(m, at) == Some(line)).collect();
    let begins = |at: usize| on[at] && (at == 0 || !on[at - 1]);
    Some((0..on.len()).map(begins).collect()).filter(|b: &Vec<bool>| b.contains(&true))
}

impl Point {
    /// What it is, then its words: `["line", "Main.run", "12"]`, `["place", "Main.x", "store"]`.
    pub fn of(words: &[&str]) -> Result<Point, String> {
        let number = |n: &str| n.parse::<u16>().map_err(|_| format!("not a number that a point can have: {n}"));
        Ok(match *words {
            ["method", m] => Point::Method(m.into()),
            ["line", m, n] => Point::Line(m.into(), number(n)?),
            ["source", file, n] => Point::Source(file.into(), number(n)?),
            ["throws"] => Point::Throws,
            ["instruction", m, at] => Point::Instruction(m.into(), number(at)?),
            ["place", p, kind] => Point::Place(p.into(), kind.into()),
            ["new", class] => Point::New(class.into()),
            ["text", t] => Point::Text(t.into()),
            ["begins", name] => Point::Begins(name.into()),
            ["ends"] => Point::Ends,
            ["says", "", t] => Point::Says(None, t.into()),
            ["says", m, t] => Point::Says(Some(number(m)? as u32), t.into()),
            ["next" | "into", deep, line] => {
                let goes = if words[0] == "into" { Goes::Into } else { Goes::Over };
                Point::Next { deep: number(deep)? as usize, line: Some(number(line)?), goes, without: vec![] }
            }
            _ => return Err(format!("no point is written {words:?}")),
        })
    }

    /// The numbers of the instructions of this method at which it is.
    fn within(&self, jvm: &Jvm, method: u32) -> Option<Vec<bool>> {
        let m = &jvm.methods[method as usize];
        let class = told(parted(&m.name).0);
        let class = class.split(" of loader ").next().unwrap_or(&class);
        let is = |wanted: &str| is_method(&m.name, wanted);
        match self {
            Point::Method(wanted) if is(wanted) || jvm.implements(m, wanted) => {
                Some((0..m.code.len()).map(|at| at == 0).collect())
            }
            Point::Instruction(wanted, at) if is(wanted) => {
                // Several of ours can come of one: the first.
                let first = m.bytecode.iter().position(|b| b == at)?;
                Some((0..m.code.len()).map(|n| n == first).collect())
            }
            Point::Throws => {
                Some(m.code.iter().map(|i| *i == Ins::Throw).collect()).filter(|b: &Vec<bool>| b.contains(&true))
            }
            Point::Line(wanted, line) if is(wanted) || is_class(class, &wanted.replace('/', ".")) => {
                begins(jvm, m, *line)
            }
            Point::Source(file, line) if jvm.source(m.class).is_some_and(|s| s == *file) => begins(jvm, m, *line),
            Point::Code(_, of, at) if *of == method => {
                let first = m.bytecode.iter().position(|b| b >= at)?;
                Some((0..m.code.len()).map(|n| n == first).collect())
            }
            _ => None,
        }
    }

    /// Whether a thread's own steps, and then its loads and stores, can come to it only at an instruction that
    /// [`Point::within`] marks, or not at all.
    fn is_at_marks(&self) -> (bool, bool) {
        match self {
            Point::Next { .. } | Point::New(_) | Point::Any => (false, false),
            Point::Place(..) | Point::Text(_) => (true, false),
            _ => (true, true),
        }
    }

    /// Whether the thread stands there now.
    fn is_at(&self, world: &World, who: Who, known: &mut Known) -> Result<bool, Stop> {
        let Some(process) = world.machines.get(who.0 as usize).and_then(|m| m.processes.get(who.1 as usize)) else {
            return Ok(false);
        };
        let gone = world.is_gone(who);
        if gone || *self == Point::Ends {
            return Ok(gone && *self == Point::Ends);
        }
        if *self == Point::Any {
            return Ok(true);
        }
        if matches!(self, Point::Code(of, ..) if *of != (who.0, who.1)) {
            return Ok(false);
        }
        if let Point::Method(_)
        | Point::Line(..)
        | Point::Source(..)
        | Point::Instruction(..)
        | Point::Code(..)
        | Point::Throws = self
        {
            let Some((method, at)) = process.stands_in(who.2) else { return Ok(false) };
            let Program::Jvm(jvm) = &process.program else { return Ok(false) };
            if jvm.methods[method as usize].code.is_empty() {
                return Ok(false);
            }
            let places = known.entry((who.0, who.1, method)).or_insert_with(|| self.within(jvm, method));
            return Ok(places.as_ref().is_some_and(|p| p.get(at as usize) == Some(&true)));
        }
        if let Point::Begins(name) = self {
            let new = matches!(&process.threads[who.2 as usize].body, Body::Jvm(t) if !t.has_begun());
            return Ok(new && (name.is_empty() || world.thread_name(who).as_ref() == Some(name)));
        }
        if let Point::New(wanted) = self {
            let (Some((method, at)), Some(jvm)) = (process.stands_in(who.2), process.jvm()) else { return Ok(false) };
            let Some(Ins::New(c) | Ins::NewArray(c)) = jvm.methods[method as usize].code.get(at as usize) else {
                return Ok(false);
            };
            let made = told(&jvm.classes[*c as usize].name);
            return Ok(is_class(made.split(" of loader ").next().unwrap_or(&made), &wanted.replace('/', ".")));
        }
        if let Point::Next { deep, line, goes, without } = self {
            let calls = process.threads.get(who.2 as usize).map(|t| &t.body);
            let (Some(Body::Jvm(thread)), Some(jvm)) = (calls, process.jvm()) else { return Ok(false) };
            let n = thread.frames.len();
            if n > *deep && *goes != Goes::Into || n >= *deep && *goes == Goes::Out {
                return Ok(false);
            }
            let Some((method, at)) = process.stands_in(who.2) else { return Ok(false) };
            let method = &jvm.methods[method as usize];
            let now = jvm.line(method, at as usize);
            if !now.is_some_and(|now| *line != Some(now) || n != *deep) {
                return Ok(false);
            }
            let class = shown(parted(&method.name).0);
            return Ok(!without.iter().any(|w| is_like(&class, w)));
        }
        let Some(r) = world.stands(who)?.filter(|r| *r != Request::Own) else { return Ok(false) };
        Ok(match self {
            Point::Place(wanted, kind) => match touched(&r) {
                Some((word, at)) if kind.is_empty() || word == kind => {
                    let name = process.place(at);
                    // A field is that of the class that declares it, too, or of any between.
                    let field = name.split_once('@').filter(|f| {
                        f.1.split_once('.').is_some_and(|f| wanted.rsplit_once('.').is_some_and(|w| f.1 == w.1))
                    });
                    is_place(&name, wanted)
                        || field.zip(process.jvm()).is_some_and(|(f, jvm)| {
                            jvm.above(at).any(|class| is_place(&format!("{class}@{}", f.1), wanted))
                        })
                }
                _ => false,
            },
            Point::Text(text) => world.describe(Step::Thread(who.0, who.1, who.2)).contains(text),
            _ => false,
        })
    }
}

/// `Class.field` or `Class@16.field`, or `Class@16` itself: whether it is this one of whatever object. An address that is
/// asked for has to be the same.
fn is_place(name: &str, wanted: &str) -> bool {
    let wanted = wanted.replace('/', ".");
    // Which loader's it is is asked for only if it's said: `Class of loader 1.field`.
    if let (Some((class, rest)), false) = (name.split_once(" of loader "), wanted.contains(" of loader ")) {
        let from = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
        return is_place(&format!("{class}{}", &rest[from..]), &wanted);
    }
    let cut = |name: &str| match name.split_once('@') {
        Some((class, rest)) => {
            let from = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
            format!("{class}{}", &rest[from..])
        }
        None => name.into(),
    };
    // An element of an array is asked for by the array's class.
    if wanted.ends_with("[]") {
        return is_class(name.split('@').next().unwrap_or(name), &wanted);
    }
    is_class(name, &wanted) || !wanted.contains('@') && is_class(&cut(name), &wanted)
}

/// What a step does to which address, in the words of [`World::describe`].
fn touched(r: &Request) -> Option<(&'static str, u64)> {
    Some(match r {
        Request::Load { at, .. } => ("load", *at),
        Request::Store { at, .. } => ("store", *at),
        Request::Swap(Swap { at, .. }) => ("swap", *at),
        Request::Lock(at) => ("lock", *at),
        Request::TryLock(at, _) => ("try lock", *at),
        Request::Unlock(at, _) => ("unlock", *at),
        Request::Wait { at, .. } => ("wait", *at),
        Request::Woken { at, .. } => ("woken", *at),
        Request::Again(at) => ("again", *at),
        Request::TryAgain { at, .. } => ("try again", *at),
        Request::Notify { at, .. } => ("notify", *at),
        _ => return None,
    })
}

/// Whether a method is one of this name, as in `Main.run` or `Main.run(I)V`, whichever loader its class has.
fn is_method(method: &str, wanted: &str) -> bool {
    let (class, name, descriptor) = parted(method);
    let class = told(class);
    let (c, n, d) = parted(wanted);
    let class = class.split(" of loader ").next().unwrap_or(&class);
    is_class(class, &c.replace('/', ".")) && n == name && (d.is_empty() || d == descriptor)
}

impl Process {
    /// The method and instruction that a thread of a JVM is about to do; none if it is between two.
    fn stands_in(&self, t: u32) -> Option<(u32, u32)> {
        match self.threads.get(t as usize).filter(|t| !t.gone).map(|t| &t.body) {
            Some(Body::Jvm(b)) if b.has_begun() && b.first.is_none() => b.frames.last().map(|f| (f.method, f.at)),
            _ => None,
        }
    }

    pub(crate) fn jvm(&self) -> Option<&Jvm> {
        match &self.program {
            Program::Jvm(j) => Some(j),
            _ => None,
        }
    }
}

impl World {
    fn process_of(&self, (m, p): (u32, u32)) -> Option<&Process> {
        self.machines.get(m as usize)?.processes.get(p as usize)
    }

    /// All threads that there are, those that are gone too.
    pub fn threads(&self) -> Vec<Who> {
        let mut all = Vec::new();
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                all.extend((0..process.threads.len() as u32).map(|t| (m, p, t)));
            }
        }
        all
    }

    pub fn is_gone(&self, (m, p, t): Who) -> bool {
        self.process_of((m, p)).and_then(|p| p.threads.get(t as usize)).is_none_or(|t| t.gone)
    }

    /// How many of the thread's stores aren't in memory yet.
    pub fn waiting(&self, (m, p, t): Who) -> usize {
        self.process_of((m, p)).map_or(0, |p| p.memory.waiting(t).len())
    }

    /// The thread could do its next step now.
    pub fn can_go(&self, (m, p, t): Who) -> Result<bool, Stop> {
        let Some(machine) = self.machines.get(m as usize) else { return Ok(false) };
        Ok(machine.stands(p, t)?.is_some_and(|r| machine.ways(p, t, &r) > 0))
    }

    /// The name of its Thread object: of the virtual thread, if it carries one.
    pub fn thread_name(&self, (m, p, t): Who) -> Option<String> {
        let process = self.process_of((m, p))?;
        let Body::Jvm(thread) = &process.threads.get(t as usize)?.body else { return None };
        let of = if thread.current != 0 { thread.current } else { thread.object };
        let jvm = process.jvm()?;
        match jvm.thing(of, &process.memory)? {
            Thing::Object(_, fields) => match fields.iter().find(|f| f.0 == "name")?.1 {
                Value::Reference(name) => jvm.java_text(name, &process.memory),
                _ => None,
            },
            _ => None,
        }
    }

    /// If a thread is about to throw an exception: which, and whether its program catches it.
    pub fn throws(&self, (m, p, t): Who) -> Option<(i64, bool)> {
        let process = self.process_of((m, p))?;
        let Body::Jvm(thread) = &process.threads.get(t as usize)?.body else { return None };
        thread.throws(process.jvm()?).map(|(e, caught)| (e, caught.is_some()))
    }

    /// The calls that a thread of a JVM is in, the innermost first.
    pub fn calls(&self, (m, p, t): Who) -> Vec<Call> {
        let process = self.process_of((m, p));
        let thread = process.and_then(|p| p.threads.get(t as usize)).map(|t| &t.body);
        let (Some(jvm), Some(Body::Jvm(thread))) = (process.and_then(Process::jvm), thread) else { return vec![] };
        let (mut all, mut end) = (Vec::new(), thread.slots.len());
        for (i, f) in thread.frames.iter().rev().enumerate() {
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
            all.push(Call {
                class: shown(class),
                loader: class.rsplit_once("//").and_then(|c| c.1.parse().ok()),
                method: name.into(),
                descriptor: descriptor.into(),
                line: jvm.line(method, at),
                bytecode,
                instruction: method.code.get(at).map_or(String::new(), |i| jvm.named(*i)),
                locals: thread.slots[base..operands].to_vec(),
                operands: thread.slots[operands..end].to_vec(),
                names: named.iter().map(|n| (text(n[2]), n[4])).collect(),
                descriptors: named.iter().map(|n| text(n[3])).collect(),
                values: named.iter().map(|n| typed(&text(n[3]), thread.slots[base + n[4] as usize])).collect(),
                source: jvm.source(method.class),
            });
            end = base;
        }
        all
    }

    /// Whether a thread of a JVM is within a call of this method, of whatever loader's class, named as for
    /// [`Point::Method`].
    pub fn is_in(&self, (m, p, t): Who, method: &str) -> bool {
        let process = self.process_of((m, p));
        let thread = process.and_then(|p| p.threads.get(t as usize)).map(|t| &t.body);
        let (Some(jvm), Some(Body::Jvm(thread))) = (process.and_then(Process::jvm), thread) else { return false };
        thread.frames.iter().any(|f| is_method(&jvm.methods[f.method as usize].name, method))
    }

    /// What is at a reference, as memory has it: a store that waits in a thread isn't in it yet.
    pub fn thing(&self, of: (u32, u32), reference: i64) -> Option<Thing> {
        let process = self.process_of(of)?;
        process.jvm()?.thing(reference, &process.memory)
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

    /// The methods of this name, as in `Main.run` or `Main.run(I)V`: their numbers and whole names. Of one whose class isn't
    /// there yet, nothing.
    pub fn methods_named(&self, (m, p): (u32, u32), name: &str) -> Vec<(u32, String)> {
        let Some(jvm) = self.jvm(m, p) else { return vec![] };
        let is = |id: &u32| !jvm.compiled.contains_key(id) && is_method(&jvm.methods[*id as usize].name, name);
        let ids = (0..jvm.methods.len() as u32).filter(|id| jvm.methods[*id as usize].member.is_some());
        ids.filter(is).map(|id| (id, jvm.methods[id as usize].name.to_string())).collect()
    }

    /// The thread alone until it has jumped back in the method that it is in, to where a loop begins: that method's number
    /// and the instruction's, for a compile. None: it can't go on, or left the method.
    pub fn until_a_loop(&mut self, who: Who) -> Result<Option<(u32, u32)>, Stop> {
        let at = |w: &World| match &w.process(who).threads.get(who.2 as usize)?.body {
            Body::Jvm(t) => t.frames.last().map(|f| (t.frames.len(), f.method, f.at)),
            _ => None,
        };
        let Some((deep, method, mut last)) = at(self) else { return Ok(None) };
        while self.step(Step::Thread(who.0, who.1, who.2))? {
            match at(self) {
                Some((d, m, now)) if (d, m) == (deep, method) => {
                    if now < last {
                        return Ok(Some((method, now)));
                    }
                    last = now;
                }
                Some((d, ..)) if d > deep => {}
                _ => break,
            }
        }
        Ok(None)
    }

    /// The first of the points that the thread stands at now.
    pub fn is_at(&self, who: Who, points: &[Point]) -> Result<Option<usize>, Stop> {
        for (i, p) in points.iter().enumerate() {
            if p.is_at(self, who, &mut Known::new())? {
                return Ok(Some(i));
            }
        }
        Ok(None)
    }

    /// How many calls deep a thread is, and in the innermost its method and instruction; that is none between two.
    fn position(&self, who: Who) -> (usize, Option<(u32, u32)>) {
        let Some(process) = self.process_of((who.0, who.1)) else { return (0, None) };
        let deep = match process.threads.get(who.2 as usize).map(|t| &t.body) {
            Some(Body::Jvm(t)) => t.frames.len(),
            _ => 0,
        };
        (deep, process.stands_in(who.2))
    }

    /// What was put off and has to be done before the compare-and-set that the thread stands at can do anything but fail.
    /// Without it a loop round that would go on for ever.
    fn keeps_it_back(&self, who: Who) -> Result<Option<Step>, Stop> {
        let memory = &self.process(who).memory;
        if !memory.has_put_off(who.2) {
            return Ok(None);
        }
        let Some(Request::Swap(s)) = self.stands(who)? else { return Ok(None) };
        if !memory.is_held_by_its_own(who.2, &s) {
            return Ok(None);
        }
        let is_its_own = |s: &Step| matches!(*s, Step::Late(m, p, t, ..) if (m, p, t) == who);
        Ok(self.can()?.into_iter().find(is_its_own))
    }

    /// A run, and how many steps it was. A thread that stands at one of its points when it begins stops it at once.
    pub fn run(&mut self, run: &Run) -> Result<(Ended, u64), Stop> {
        self.run_with(run, None)
    }

    /// The same run, and where its steps went. Only the threads' are counted.
    pub fn run_with(&mut self, run: &Run, profile: Option<&mut Profile>) -> Result<(Ended, u64), Stop> {
        self.runs(run, profile, None)
    }

    /// The same run, but its points stop nothing: each time a thread comes to one, it is told of, with the number of steps until
    /// then. A run with that number as its `most`, and else the same, ends there.
    pub fn run_past(&mut self, run: &Run, tells: Tells) -> Result<(Ended, u64), Stop> {
        self.runs(run, None, Some(tells))
    }

    fn runs(
        &mut self,
        run: &Run,
        mut profile: Option<&mut Profile>,
        mut tells: Option<Tells>,
    ) -> Result<(Ended, u64), Stop> {
        let mut known: Vec<Known> = vec![Known::new(); run.points.len()];
        // Where those stand that have been told of.
        let mut past: HashMap<Who, _> = run.past.iter().map(|who| (*who, self.position(*who))).collect();
        let is_told_on = tells.is_some();
        let mut tell = |world: &World, who: Who, i: usize, n: u64| match &mut tells {
            Some(f) => {
                f(world, who, i, n);
                true
            }
            None => false,
        };
        let mut at = |world: &World, who: Who| -> Result<Option<usize>, Stop> {
            if past.get(&who).is_some_and(|was| !world.is_gone(who) && world.position(who) == *was) {
                return Ok(None);
            }
            past.remove(&who);
            for (i, (threads, point)) in run.points.iter().enumerate() {
                if (threads.is_empty() || threads.contains(&who)) && point.is_at(world, who, &mut known[i])? {
                    if is_told_on {
                        past.insert(who, world.position(who));
                    }
                    return Ok(Some(i));
                }
            }
            Ok(None)
        };
        // One that is gone already has no turn below.
        for (i, (threads, _)) in run.points.iter().enumerate().filter(|p| p.1 .1 == Point::Ends) {
            if let Some(who) = threads.iter().find(|t| !is_told_on && self.is_gone(**t)) {
                return Ok((Ended::At(*who, i), 0));
            }
        }
        let mut told: Vec<_> = self.machines.iter().map(|m| (m.console.len(), m.console.len())).collect();
        let mut says = |world: &World, who: Who| -> Option<usize> {
            let (from, seen) = &mut told[who.0 as usize];
            let console = &world.machines[who.0 as usize].console;
            if console.len() == *seen {
                return None;
            }
            *seen = console.len();
            run.points.iter().position(|(threads, point)| match point {
                Point::Says(m, text)
                    if m.is_none_or(|m| m == who.0) && (threads.is_empty() || threads.contains(&who)) =>
                {
                    String::from_utf8_lossy(&console[(*from).min(console.len())..]).contains(text.as_str())
                }
                _ => false,
            })
        };
        let defines = run.points.iter().any(|p| matches!(p.1, Point::Defines(_)));
        let mut there: HashMap<(u32, u32), usize> = HashMap::new();
        if defines {
            let all = self.threads().into_iter().map(|w| (w.0, w.1));
            there.extend(all.filter_map(|of| Some((of, self.process_of(of)?.jvm()?.classes.len()))));
        }
        let mut defined = |world: &World, who: Who| -> Option<usize> {
            let jvm = world.process_of((who.0, who.1))?.jvm().filter(|_| defines)?;
            let was = there.insert((who.0, who.1), jvm.classes.len()).unwrap_or(0);
            let new = &jvm.classes[was.min(jvm.classes.len())..];
            run.points.iter().position(|(threads, point)| match point {
                Point::Defines(names) if threads.is_empty() || threads.contains(&who) => {
                    new.iter().any(|c| names.iter().any(|n| is_like(&shown(&c.name), n)))
                }
                _ => false,
            })
        };
        // On its machine's counter.
        let last: Vec<u64> = self.machines.iter().map(|m| m.counter.after(run.time)).collect();
        let (own, memory) =
            run.points.iter().map(|p| p.1.is_at_marks()).fold((true, true), |a, b| (a.0 && b.0, a.1 && b.1));
        let mut is_in_none = Free::default();
        let goes = |who: &Who| !run.hold.contains(who) && (run.only.is_empty() || run.only.contains(who));
        let mut n = 0;
        loop {
            if self.hears(run.arrives)? {
                return Ok((Ended::Interrupted, n));
            }
            let (before, mut threads, mut served) = (n, 0, None);
            // Those that begin on the way have their turn in the next round.
            for who in self.threads().into_iter().filter(goes) {
                if self.is_gone(who) {
                    continue;
                }
                threads += 1;
                let mut done = 0;
                while done < run.turn {
                    if let Some(i) = at(self, who)? {
                        if !tell(self, who, i, n) {
                            return Ok((Ended::At(who, i), n));
                        }
                    }
                    if n >= run.most && !self.is_before_that() {
                        return Ok((Ended::Long, n));
                    }
                    let mut seen = match &mut profile {
                        Some(p) if p.is_due() => p.looks(self, who),
                        _ => None,
                    };
                    // Before the kernel was last asked for something nothing new can arrive.
                    let is_quiet = !run.arrives || served == Some((who.0, self.machines[who.0 as usize].served.0));
                    if is_quiet && own {
                        let mut through = |jvm: &Jvm, method: u32| {
                            let m = &jvm.methods[method as usize];
                            run.points.is_empty()
                                || !m.code.is_empty() && is_in_none.is_in_none(&run.points, jvm, (who.0, who.1, method))
                        };
                        let looks = profile.as_ref().map_or(u64::MAX, |p| p.most());
                        let most = (run.turn - done).min(run.most - n).min(looks);
                        let of = Stretch { most, memory, room: ROOM, defines, through: &mut through };
                        let went = self.machines[who.0 as usize].stretch(who.1, who.2, of)?;
                        if went > 0 {
                            (n, done) = (n + went, done + went);
                            self.outside.steps += went;
                            if let Some(p) = &mut profile {
                                p.passes(went, seen);
                            }
                            if let Some(i) = defined(self, who).filter(|i| !tell(self, who, *i, n)) {
                                return Ok((Ended::At(who, i), n));
                            }
                            continue;
                        }
                    }
                    done += 1;
                    if let Some(s) = self.keeps_it_back(who)? {
                        n += self.step(s)? as u64;
                        continue;
                    }
                    if !self.step(Step::Thread(who.0, who.1, who.2))? {
                        // One that waits for its own stores has them go to memory and goes on. If its turn ended here, the others
                        // would always look between a volatile store and its arrival, and a lock that is let go would seem held.
                        let mut drained = 0;
                        while !self.process(who).memory.waiting(who.2).is_empty()
                            && self.step(Step::Drain(who.0, who.1, who.2))?
                        {
                            drained += 1;
                        }
                        n += drained;
                        if drained == 0 {
                            break;
                        }
                        continue;
                    }
                    n += 1;
                    if let Some(p) = &mut profile {
                        p.passes(1, seen.take());
                    }
                    let is_past = says(self, who).or_else(|| defined(self, who));
                    if let Some(i) = is_past.filter(|i| !tell(self, who, *i, n)) {
                        return Ok((Ended::At(who, i), n));
                    }
                    if run.arrives {
                        n += self.carry_after(Step::Thread(who.0, who.1, who.2), &mut served)?;
                    }
                    if self.process(who).memory.waiting(who.2).len() > ROOM {
                        n += self.step(Step::Drain(who.0, who.1, who.2))? as u64;
                    }
                }
                let ends = if self.is_gone(who) { at(self, who)? } else { None };
                if let Some(i) = ends.filter(|i| !tell(self, who, *i, n)) {
                    return Ok((Ended::At(who, i), n));
                }
            }
            let waits = |s: &Step| match *s {
                Step::Drain(m, p, t) | Step::Late(m, p, t, ..) | Step::Reach(m, p, _, t) => goes(&(m, p, t)),
                _ => false,
            };
            if n > before {
                // One that has ended may have left a store that hasn't come to the only one there is.
                let is_awaited = threads > 1
                    || self
                        .machines
                        .iter()
                        .flat_map(|m| &m.processes)
                        .any(|p| p.memory.power().is_some_and(|p| !p.can_reach().is_empty()));
                while is_awaited && n < run.most {
                    let Some(s) = self.can()?.into_iter().find(waits) else { break };
                    n += self.step(s)? as u64;
                }
                continue;
            }
            let own = |s: &Step| match *s {
                Step::Drain(..) | Step::Late(..) | Step::Reach(..) => waits(s),
                Step::Deliver(_) => true,
                Step::Disk(..) => run.disk,
                Step::Arrive(..) | Step::Reset(..) => run.arrives,
                Step::Tick(m, n) => {
                    let end = self.machines[m as usize].counter.cycles.saturating_add(n);
                    run.time > 0 && last.get(m as usize).is_none_or(|last| end <= *last)
                }
                Step::GiveUp(..) => run.time > 0,
                _ => false,
            };
            match self.can()?.into_iter().find(own) {
                Some(s) => n += self.takes(s)?,
                None => match self.waits_outside(&last, run.arrives)? {
                    Waited::Goes => {}
                    Waited::Rests => return Ok((Ended::Rests, n)),
                    Waited::Interrupted => return Ok((Ended::Interrupted, n)),
                },
            }
        }
    }
}

fn value(f: &Field, object: u64, memory: &Memory) -> Value {
    let e = Element::of(&f.descriptor);
    read(e, &f.descriptor, e.cut(memory.at(object + f.at as u64, e.size())))
}

/// What a slot of a thread has, by the descriptor of its type.
fn typed(descriptor: &str, v: i64) -> Value {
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

impl Jvm {
    /// A class's source file, with the directories of its package.
    fn source(&self, class: u32) -> Option<String> {
        let class = &self.classes[class as usize];
        let file = class.file.as_ref()?.source.as_ref()?;
        let package = class.name.rsplit_once("//").map_or(&*class.name, |n| n.0).rsplit_once('/');
        Some(package.map_or(file.clone(), |p| format!("{}/{file}", p.0)))
    }

    /// Whether a method is what comes of a call of the wanted one, which has no code itself.
    fn implements(&self, m: &Method, wanted: &str) -> bool {
        let (_, name, descriptor) = parted(&m.name);
        name == parted(wanted).1
            && self.methods.iter().any(|w| {
                let (_, n, d) = parted(&w.name);
                let is_it = w.flags & ABSTRACT != 0 && n == name && d == descriptor && is_method(&w.name, wanted);
                is_it && self.is_a(m.class, w.class)
            })
    }

    pub(crate) fn java_text(&self, reference: i64, memory: &Memory) -> Option<String> {
        match self.thing(reference, memory)? {
            Thing::Text(t) => Some(t),
            _ => None,
        }
    }

    fn thing(&self, reference: i64, memory: &Memory) -> Option<Thing> {
        let o = self.object(reference).ok().filter(|o| o.at == reference as u64)?;
        let class = &self.classes[o.class as usize];
        let element = |i: u32| {
            let at = o.at + self.first(class.each) + i as u64 * class.each.size() as u64;
            class.each.cut(memory.at(at, class.each.size()))
        };
        Some(match &o.kind {
            Kind::Array(n) => {
                let of = class.name.trim_start_matches('[');
                let of = if class.name.starts_with("[[") { "" } else { of };
                Thing::Array(named(&class.name), (0..*n).map(|i| read(class.each, of, element(i))).collect())
            }
            Kind::Mirror(c) => Thing::Class(named(&self.classes[*c as usize].name)),
            Kind::Instance | Kind::Lambda(_) => {
                let fields: Vec<_> = class.fields.iter().map(|f| (f.name.clone(), value(f, o.at, memory))).collect();
                if *class.name == *"java/lang/String" {
                    if let Some(text) = self.characters(&fields, memory) {
                        return Some(Thing::Text(text));
                    }
                }
                Thing::Object(named(&class.name), fields)
            }
            _ => return None,
        })
    }

    /// A String's, by its bytes and how they are coded.
    fn characters(&self, fields: &[(String, Value)], memory: &Memory) -> Option<String> {
        let of = |name: &str| fields.iter().find(|f| f.0 == name).map(|f| f.1);
        let (Value::Reference(bytes), Value::Whole(coder)) = (of("value")?, of("coder")?) else { return None };
        let Thing::Array(_, bytes) = self.thing(bytes, memory)? else { return None };
        let bytes: Vec<u8> = bytes.iter().map(|b| if let Value::Whole(b) = b { *b as u8 } else { 0 }).collect();
        Some(match coder {
            0 => bytes.iter().map(|b| *b as char).collect(),
            _ => {
                let pairs: Vec<u16> = bytes.chunks_exact(2).map(|b| u16::from_le_bytes([b[0], b[1]])).collect();
                String::from_utf16_lossy(&pairs)
            }
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_class_is_known_with_its_package_or_without() {
        for wanted in ["java.util.Map$Entry", "Map$Entry", "Entry"] {
            assert!(is_class("java.util.Map$Entry", wanted), "{wanted}");
        }
        assert!(!is_class("java.util.HashMap", "Map"));
        assert!(is_place("a.Node@24.next", "Node.next") && is_place("a.Node@24.next", "Node@24.next"));
        for name in ["a.Node of loader 1.next", "a.Node of loader 1@24.next"] {
            assert!(is_place(name, "Node.next") && !is_place(name, "Node of loader 2.next"));
        }
        assert!(is_place("a.Node of loader 1.next", "Node of loader 1.next"));
        assert!(is_place("a.Node[]@24[3]", "Node[]") && !is_place("a.Node[]@24[3]", "Node"));
        assert!(!is_place("a.Node@24.next", "Node@32.next") && !is_place("a.Node@24.next", "next.next"));
    }
}
