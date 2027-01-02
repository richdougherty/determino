//! Continuations, which virtual threads are made of: what HotSpot has beneath `jdk.internal.vm.Continuation`.
//!
//! All else about virtual threads is the JDK's own Java code: their states, the pool that runs them, the timers. Here
//! are only: run this, put its frames away, bring them back (perhaps on another thread), and when that is refused.
//! After a yield the frames are in `Jvm::frozen`, by the `StackChunk` object that the continuation refers to.

use crate::guest::Stop;
use crate::jvm::collect::TOLD;
use crate::jvm::compiled::{From, Ready, ReadyFrame};
use crate::jvm::instructions::Check;
use crate::jvm::layout::Width;
use crate::jvm::link::{call, INITIALIZATION, SPECIAL, STATICALLY};
use crate::jvm::loaders::is_lambda;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::invoke::{CALL_VIRTUAL, MIRROR, RESOLVED};
use crate::jvm::resolve::OVERPASS;
use crate::jvm::Ins::{self, *};
use crate::jvm::{
    frames_shown, ClassLibrary, Element, First, Frame, If as Is, Init, Jvm, Kind, Method, Ref, Swapping, Thread,
    Trouble, Ty,
};
use crate::memory::Order;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

const CONTINUATION: &str = "jdk/internal/vm/Continuation";
const CHUNK: &str = "jdk/internal/vm/StackChunk";
const ELEMENT: &str = "java/lang/StackTraceElement";
const FRAME: &str = "java/lang/StackFrameInfo";
const THREAD: &str = "java/lang/Thread";
const VIRTUAL_THREAD: &str = "java/lang/VirtualThread";
const REFLECTS: &str = "java/lang/reflect/Method.invoke(";
const WALKER: &str = "java/lang/StackStreamFactory$AbstractStackWalker";

// The states of a VirtualThread that the JVM itself reads or writes. These are 25's; 21's JVM leaves them alone.
const RUNNING: i64 = 2;
const BLOCKING: i64 = 12;
const BLOCKED: i64 = 13;
const WAITING: i64 = 15;
const WAIT: i64 = 16;
const TIMED_WAITING: i64 = 17;
const TIMED_WAIT: i64 = 18;

/// One that a thread runs.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Entry {
    /// The number of the frame of the method that runs it: its own frames are above that.
    pub(crate) frame: u32,
    pub(crate) continuation: i64,
    pub(crate) scope: i64,
    pub(crate) is_virtual: bool,
    /// How often it has asked not to be put away.
    pub(crate) pins: u32,
    /// How many times the thread had a monitor when it began.
    pub(crate) held: u32,
}

/// Frames that were put away. Their slots begin at 0.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Frozen {
    frames: Vec<Frame>,
    slots: Vec<i64>,
    /// How many times it has a monitor.
    held: u32,
    /// `Thread::locked`, with the frames counted from here.
    locked: Vec<(u32, i64)>,
}

impl Frozen {
    /// See `Thread::stands_in`.
    pub(crate) fn stands_in(&mut self, old: &BTreeMap<u32, u32>) {
        for f in &mut self.frames {
            f.method = old.get(&f.method).copied().unwrap_or(f.method);
        }
    }

    /// Whose frames they are.
    pub(crate) fn methods(&self) -> impl Iterator<Item = u32> + '_ {
        self.frames.iter().map(|f| f.method)
    }

    /// Their locals and operands, and the monitors they have.
    pub(crate) fn values(&self) -> impl Iterator<Item = i64> + '_ {
        let monitors = self.frames.iter().map(|f| f.monitor).chain(self.locked.iter().map(|l| l.1));
        self.slots.iter().copied().chain(monitors)
    }
}

fn is_in_wait(jvm: &Jvm, method: u32) -> bool {
    let names = ["java/lang/Object.wait0(J)V", "java/lang/Object.wait0(J)V, for OpenJ9's library"];
    names.iter().any(|n| jvm.method_names.get(*n) == Some(&method))
}

/// See `Thread::monitor_ahead`.
fn ahead(jvm: &Jvm, frames: &[Frame], slots: &[i64]) -> i64 {
    let Some(f) = frames.last() else { return 0 };
    if f.method != jvm.blocked && !is_in_wait(jvm, f.method) {
        return 0;
    }
    let what = slots[f.base as usize];
    // What a class's initialization has is no object.
    match jvm.object(what) {
        Ok(o) if !matches!(o.kind, Kind::Statics) => what,
        _ => 0,
    }
}

/// Where a frame that isn't the innermost stands: at its call. HotSpot's interpreter has gone past the `monitorenter` of a
/// monitor that it waits for, and neither its compilers' code nor OpenJ9 has.
fn stands(jvm: &Jvm, frames: &[Frame], i: usize) -> u32 {
    let (f, at) = (&frames[i], frames[i].at.saturating_sub(1));
    let is_past = jvm.flavour == crate::jvm::Flavour::HotSpot
        && frames.get(i + 1).is_some_and(|f| f.method == jvm.blocked)
        && jvm.methods[f.method as usize].code.get(at as usize) == Some(&Ins::Enter)
        && !jvm.compiled.contains_key(&f.method);
    at + is_past as u32
}

/// See `Thread::told`. Whether the innermost frame stands before what it does.
fn told<'a>(
    jvm: &'a Jvm,
    frames: &'a [Frame],
    is_before: bool,
    from: usize,
    to: usize,
) -> impl DoubleEndedIterator<Item = (Option<u32>, (u32, u32))> + 'a {
    // A frame's next instruction comes after its call; but the innermost stands before what it does.
    let before = if is_before { frames.len() } else { 0 };
    let at = move |(i, f): (usize, &Frame)| match i + 1 == before {
        true => vec![(Some(i as u32), (f.method, f.at))],
        false => {
            let all = jvm.frames_in(f.method, stands(jvm, frames, i)).enumerate();
            all.map(|(n, of)| ((n == 0).then_some(i as u32), of)).collect()
        }
    };
    frames[from..to].iter().enumerate().flat_map(move |(i, f)| at((i + from, f)))
}

/// Each continuation that has yielded, and where it goes on.
pub fn shown(jvm: &Jvm) -> String {
    let each = |(chunk, f): (&i64, &Frozen)| {
        let name = jvm.place(*chunk as u64).unwrap_or_default();
        format!("put away under {name}\n{}", frames_shown(jvm, &f.frames, &f.slots, false, None))
    };
    jvm.frozen.iter().map(each).collect()
}

/// What a `StackWalker` has still to tell: methods and where in them, the innermost last.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Walk {
    left: Vec<(u32, u32)>,
    /// With the frames that are hidden.
    pub(crate) all: bool,
}

impl Walk {
    /// Methods and where in them, the innermost first.
    pub(crate) fn frames(&self) -> impl Iterator<Item = (u32, u32)> + '_ {
        self.left.iter().rev().copied()
    }
}

/// The JVM runs it in C++, or calls Java from there: such a frame can't be put away.
fn is_native(m: &Method) -> bool {
    // OpenJ9's interpreter does this one itself, as an instruction. Here it calls `wait0`.
    if m.name.starts_with("java/lang/Object.waitImpl(") {
        return false;
    }
    const OWN: [&str; 4] = [INITIALIZATION, "the loading of ", "the linking of ", "the constant "];
    // Those of method handles are no calls: the JVM goes on in what they stand for.
    let native = m.flags & 0x100 != 0 && !m.name.starts_with("java/lang/invoke/MethodHandle.");
    native || OWN.iter().any(|n| m.name.starts_with(n))
}

impl Thread {
    /// In HotSpot's order.
    pub(crate) fn refusal(&self, jvm: &Jvm) -> i64 {
        let Some(e) = self.entries.last() else { return 0 };
        // The innermost frame is that of the native method that asks.
        let own = &self.frames[e.frame as usize + 1..self.frames.len() - 1];
        if e.pins > 0 {
            2
        } else if self.held > e.held && !jvm.version.threads_own_monitors {
            4
        } else if own.iter().any(|f| is_native(&jvm.methods[f.method as usize])) {
            3
        } else {
            0
        }
    }

    /// The virtual thread that it carries can leave it, for a monitor's sake.
    pub(crate) fn may_leave(&self, jvm: &Jvm) -> bool {
        let is_virtual = self.entries.last().is_some_and(|e| e.is_virtual);
        is_virtual && jvm.version.threads_own_monitors && self.refusal(jvm) == 0
    }

    pub(crate) fn pin(&mut self, more: bool) -> Result<(), Trouble> {
        let Some(e) = self.entries.last_mut() else { return Ok(()) };
        let (pins, what) =
            if more { (e.pins.checked_add(1), "overflow") } else { (e.pins.checked_sub(1), "underflow") };
        e.pins = pins.ok_or_else(|| Trouble::Throw("java/lang/IllegalStateException", Some(format!("pin {what}"))))?;
        Ok(())
    }

    pub(crate) fn freeze(&mut self, jvm: &mut Jvm, chunk: i64) -> Result<(), Trouble> {
        let Some(e) = self.entries.last() else { return Err(Stop("a yield without a continuation".into()).into()) };
        let first = e.frame + 1;
        let mut frames = self.frames.split_off(first as usize);
        let Frame { base, below, .. } = frames[0];
        let slots = self.slots.split_off(base as usize);
        frames.iter_mut().for_each(|f| (f.base, f.below) = (f.base - base, f.below - below));
        let held = self.held - e.held;
        self.held = e.held;
        let (own, rest): (Vec<_>, Vec<_>) = self.locked.iter().partition(|l| l.0 >= first);
        self.locked = rest;
        let locked = own.into_iter().map(|(f, a)| (f - first, a)).collect();
        jvm.frozen.insert(chunk, Frozen { frames, slots, held, locked });
        Ok(())
    }

    pub(crate) fn thaw(&mut self, jvm: &mut Jvm, chunk: i64) -> Result<(), Trouble> {
        let mut of = jvm.frozen.remove(&chunk).ok_or_else(|| Stop("a continuation without its frames".into()))?;
        let base = self.slots.len() as u32;
        let below = self.below(jvm, base as usize);
        self.slots.extend(of.slots);
        of.frames.iter_mut().for_each(|f| (f.base, f.below) = (f.base + base, f.below + below));
        let first = self.frames.len() as u32;
        self.locked.extend(of.locked.into_iter().map(|(f, a)| (f + first, a)));
        self.frames.extend(of.frames);
        self.held += of.held;
        Ok(())
    }

    /// Its frames from there to there, the innermost last: the method, and which instruction it is in; and before that which frame.
    /// Those that compiled code stands for have one. Simple: what monitors it has are the outermost's.
    pub(crate) fn told<'a>(
        &'a self,
        jvm: &'a Jvm,
        from: usize,
        to: usize,
    ) -> impl DoubleEndedIterator<Item = (Option<u32>, (u32, u32))> + 'a {
        told(jvm, &self.frames, self.first.is_none(), from, to)
    }

    /// For another thread that asks: what it is in, from the inside out, without the virtual thread that it carries;
    /// or that one's part, if this is its continuation and it still carries it.
    pub fn looked_at(&self, jvm: &Jvm, about: i64) -> Vec<i64> {
        // Android doesn't stop the heap's own thread for a trace: it might be what makes the room for that.
        let is_heaps = |f: &Frame| &*jvm.methods[f.method as usize].name == "dalvik/system/VMRuntime.runHeapTasks()V";
        if jvm.flavour == crate::jvm::Flavour::Art && self.frames.iter().any(is_heaps) {
            return vec![];
        }
        let (from, to) = match about {
            0 => (0, self.entries.iter().find(|e| e.is_virtual).map_or(self.frames.len(), |e| e.frame as usize + 1)),
            _ => match self.entries.iter().find(|e| e.continuation == about) {
                Some(e) => (e.frame as usize + 1, self.frames.len()),
                None => return vec![],
            },
        };
        self.told(jvm, from, to).rev().flat_map(|(_, (m, at))| [m as i64, at as i64]).collect()
    }

    /// How many of its frames, from the outermost in, aren't those of a virtual thread that it carries.
    pub fn own_frames(&self) -> usize {
        self.entries.iter().find(|e| e.is_virtual).map_or(self.frames.len(), |e| e.frame as usize + 1)
    }

    /// Those of its own that a dump has, the innermost first: which it is, its method and the instruction. What a virtual
    /// thread does that it carries isn't its own.
    pub fn frames_told(&self, jvm: &Jvm) -> Vec<(u32, u32, u32)> {
        let to = self.own_frames();
        let hidden = jvm.flavour.counts_hidden_frames;
        let is_told = |m: u32| jvm.is_told(m, hidden) || hidden && jvm.is_lambdas(m);
        let all = self.told(jvm, 0, to).filter(|(_, (m, _))| is_told(*m));
        let mut all: Vec<_> = all.map(|(n, (m, at))| (n.unwrap_or(u32::MAX), m, at)).collect();
        all.reverse();
        all
    }

    /// The object whose monitor it enters or waits on: it is in one of the JVM's methods for that. Null if there is none.
    pub fn monitor_ahead(&self, jvm: &Jvm) -> i64 {
        ahead(jvm, &self.frames, &self.slots)
    }

    /// Where this frame stands for who looks at the thread. The innermost stands before what it does, unless that has begun.
    pub fn stands(&self, jvm: &Jvm, frame: usize) -> u32 {
        match frame + 1 == self.frames.len() && self.first.is_none() {
            true => self.frames[frame].at,
            false => stands(jvm, &self.frames, frame),
        }
    }

    /// The frame of the synchronized method that it waits to enter, and the object with the monitor.
    pub fn method_ahead(&self, jvm: &Jvm) -> Option<(u32, i64)> {
        let [.., f, blocked] = &self.frames[..] else { return None };
        let waits = blocked.method == jvm.blocked && f.at == 0 && f.monitor != 0;
        waits.then_some((self.frames.len() as u32 - 2, f.monitor))
    }

    /// How many of its frames, from the innermost out, are those of a virtual thread with this continuation. None: it doesn't
    /// run that.
    pub fn carries(&self, continuation: i64) -> Option<usize> {
        let e = self.entries.iter().find(|e| e.is_virtual && e.continuation == continuation)?;
        Some(self.frames.len() - 1 - e.frame as usize)
    }

    /// The class that it needs and another thread is initializing, and that thread's number: it is in the JVM's method for
    /// that and goes on only when the other is through. `t` is its own number.
    pub fn class_ahead(&self, jvm: &Jvm, t: u32) -> Option<(u32, u32)> {
        let f = self.frames.last()?;
        let name = jvm.methods[f.method as usize].name.strip_prefix(INITIALIZATION)?;
        let c = *jvm.class_names.get(name)?;
        match jvm.classes[c as usize].init {
            Init::By(other) if other != t => Some((c, other)),
            _ => None,
        }
    }

    /// It has waited, and was told that this is over.
    pub fn was_notified(&self, jvm: &Jvm) -> bool {
        self.frames.last().is_some_and(|f| is_in_wait(jvm, f.method) && self.slots[f.base as usize + 3] != 0)
    }

    /// Whether it is in a method that touches memory of this session. HotSpot looks at so many frames.
    pub fn is_inside(&self, jvm: &Jvm, session: i64) -> bool {
        const FRAMES: usize = 10;
        let ends = self.frames.iter().skip(1).map(|f| f.base as usize).chain([self.slots.len()]);
        let frames: Vec<_> = self.frames.iter().zip(ends).collect();
        let has = |method: u32, slots: Vec<i64>| {
            let m = jvm.member_of(&jvm.methods[method as usize])?;
            Some((m.scoped, slots.contains(&session)))
        };
        let mut real = frames.iter().rev().flat_map(|(f, end)| match jvm.taken_in_at(f.method, f.at) {
            // Of compiled code also those that were taken in.
            Some(ready) => ready.0.iter().rev().filter_map(|r| has(r.method, self.values_in(f, r))).collect(),
            None => Vec::from_iter(has(f.method, (f.base as usize..*end).map(|s| self.slots[s]).collect())),
        });
        real.by_ref().take(FRAMES).find(|(is_scoped, _)| *is_scoped).is_some_and(|(_, has)| has)
    }

    fn values_in(&self, f: &Frame, ready: &ReadyFrame) -> Vec<i64> {
        let value = |v: &From| match *v {
            From::Const(v) => v,
            From::Local(i) => self.slots[(f.base + i) as usize],
        };
        ready.values.iter().map(value).collect()
    }

    /// Whether another thread that closes a session can look at it now. In compiled code that touches such memory it comes
    /// to a call or a poll first: between the check of the session and the access that follows it can't be stopped.
    /// So does a thread in code that was thrown away as a call site's target was set: then it goes on in the interpreter.
    pub fn can_be_looked_at(&self, jvm: &Jvm) -> bool {
        // A call of a method that has to do with no memory is followed by no such place.
        let is_followed = |f: &Frame| {
            let code = &jvm.methods[f.method as usize].code;
            code[f.at as usize..].iter().take(5).any(|i| matches!(i, Ins::Unless(Check::Kept, _)))
        };
        let below = self.frames.len().saturating_sub(1);
        if self.frames[..below].iter().any(|f| jvm.is_outdated(f.method) && !is_followed(f)) {
            return false;
        }
        let is_one = |f: &&Frame| self.first.is_none() && (jvm.is_scoped_code(f.method) || jvm.is_outdated(f.method));
        let Some(f) = self.frames.last().filter(is_one) else {
            return true;
        };
        let code = &jvm.methods[f.method as usize].code;
        match code[f.at as usize] {
            Ins::Unless(Check::Kept, _) => {
                let is_scoped = |ready: &Ready| ready.0.iter().any(|r| jvm.is_scoped(r.method));
                !jvm.way_out(f.method, f.at + 1).is_none_or(is_scoped)
            }
            Ins::Return | Ins::ReturnValue | Ins::ReturnWide | Ins::Enter => true,
            // It was just called, or what it called has just returned.
            _ if jvm.is_outdated(f.method) => jvm.taken_in_at(f.method, f.at).is_some() && is_followed(f),
            _ => f.at == 0 || jvm.taken_in_at(f.method, f.at).is_some(),
        }
    }

    /// At a poll of such code it goes on in the interpreter, so what the code found out about the session ahead of its
    /// loop is asked again.
    pub fn is_looked_at(&mut self, jvm: &Jvm) {
        let is_there = self.first.is_none();
        if let Some(f) = self.frames.last_mut().filter(|f| is_there && jvm.is_scoped_code(f.method)) {
            if let Ins::Unless(Check::Kept, _) = jvm.methods[f.method as usize].code[f.at as usize] {
                f.at += 1;
            }
        }
    }

    /// Whether it stands before an instruction, or something is thrown already.
    pub fn can_be_thrown_out(&self) -> bool {
        matches!(self.first, None | Some(First::Unwind(_)))
    }

    /// The instruction that it stands before isn't done: this is thrown there.
    pub fn is_thrown_out(&mut self, error: i64) {
        if self.first.is_none() {
            self.first = Some(First::Unwind(error));
            if let Some(f) = self.frames.last_mut() {
                f.at += 1;
            }
        }
    }

    /// The frames that a walker of this thread's own sees: not those of the walk itself, nor what is outside the
    /// scope; and a virtual thread's walk always ends with it.
    pub(crate) fn walk(&self, jvm: &Jvm, scope: i64, skip: i64, all: bool) -> Walk {
        const WALKERS: [&str; 2] = ["java/lang/StackWalker", "java/lang/StackStreamFactory$AbstractStackWalker"];
        let ends = |e: &&Entry| e.is_virtual || scope != 0 && e.scope == scope;
        let from = self.entries.iter().rev().find(ends).map_or(0, |e| e.frame as usize + 1);
        let left = self.told(jvm, from, self.frames.len()).map(|f| f.1);
        let is_told = |f: &(u32, u32)| jvm.is_told(f.0, all) || all && jvm.is_lambdas(f.0);
        let mut left: Vec<_> = left.filter(is_told).collect();
        let walks = |f: &(u32, u32)| {
            let c = &jvm.classes[jvm.methods[f.0 as usize].class as usize];
            let above = c.above.map_or("", |a| &jvm.classes[a as usize].name);
            WALKERS.contains(&&*c.name) || above == WALKERS[1]
        };
        while left.last().is_some_and(walks) {
            left.pop();
        }
        left.truncate(left.len().saturating_sub(skip as usize));
        Walk { left, all }
    }

    /// A method that makes the array of the classes on the stack, as a SecurityManager sees them: without native methods and
    /// those by which reflection and method handles call, but with the hidden class of a lambda.
    pub(crate) fn class_context(&self, jvm: &mut Jvm) -> u32 {
        let accessor = jvm.class_names.get("jdk/internal/reflect/MethodAccessor").copied();
        let counts = |f: &(u32, u32)| {
            let m = &jvm.methods[f.0 as usize];
            let reflects = m.name.starts_with(REFLECTS)
                || accessor.is_some_and(|a| jvm.classes[m.class as usize].all.contains(&a));
            let is_told = jvm.is_told(f.0, true) || jvm.classes[m.class as usize].is_hidden();
            is_told && m.flags & 0x100 == 0 && !reflects && !jvm.member_of(m).is_some_and(|m| m.of_form)
        };
        let from = self.entries.iter().rev().find(|e| e.is_virtual).map_or(0, |e| e.frame as usize + 1);
        let frames: Vec<_> = self.told(jvm, from, self.frames.len()).map(|f| f.1).collect();
        let classes: Vec<u32> =
            frames.iter().rev().filter(|f| counts(f)).map(|f| jvm.methods[f.0 as usize].class).collect();
        let name = format!("the array of the classes {classes:?}");
        if let Some(m) = jvm.method_names.get(name.as_str()) {
            return *m;
        }
        let mut code = vec![Const(classes.len() as i64), jvm.refer(Ref::NewArray("[Ljava/lang/Class;".into()))];
        for (i, c) in (0..).zip(&classes) {
            code.extend([Dup(1, 0), Const(i), Const(jvm.mirror(*c)), PutElement(Element::Reference)]);
        }
        code.push(ReturnValue);
        jvm.made(&name, 0, 0, code)
    }

    /// What the nearest method on the stack that binds scoped values has bound: they pass it to `runWith`.
    pub(crate) fn bindings(&self, jvm: &Jvm) -> i64 {
        const THESE: [&str; 3] = ["java/lang/Thread", "java/lang/VirtualThread", "java/lang/ScopedValue$Carrier"];
        let binds = |f: &&Frame| {
            let m = jvm.methods[f.method as usize].name.split_once(".runWith(");
            m.is_some_and(|m| THESE.contains(&m.0))
        };
        let found = self.frames.iter().rev().filter(binds).map(|f| self.slots[f.base as usize + 1]);
        found.into_iter().find(|b| *b != 0).unwrap_or(0)
    }
}

impl Jvm {
    /// Java code can see such a frame: it isn't the JVM's own, nor, unless all are asked for, one that is hidden.
    pub fn is_told(&self, method: u32, all: bool) -> bool {
        let m = &self.methods[method as usize];
        // HotSpot jumps to these: they have no frames that it would show.
        let jumps = ["jdk/internal/vm/Continuation.enterSpecial(", "jdk/internal/vm/Continuation.doYield("];
        let real = || self.member_of(m).is_some_and(|m| all || !m.veiled);
        !jumps.iter().any(|j| m.name.starts_with(j)) && (m.flags & OVERPASS != 0 || real())
    }

    /// The method of a lambda's own object, which calls the lambda. The JDK would have made a hidden class for it.
    pub(crate) fn is_lambdas(&self, method: u32) -> bool {
        let m = &self.methods[method as usize];
        m.member.is_none() && is_lambda(&m.name)
    }

    /// Keeps the trace that another thread has told, by this object. Answers its length.
    pub(crate) fn keep_trace(&mut self, key: i64, told: &[i64], all: bool) -> i64 {
        let trace = told.chunks(2).map(|f| (f[0] as u32, f[1] as u32));
        let trace = trace.filter(|f| self.is_told(f.0, all) || all && self.is_lambdas(f.0));
        // A thread that asks for its own on OpenJ9 17 does that in a native method, which isn't among them.
        let asks = |f: &(u32, u32)| self.methods[f.0 as usize].name.starts_with("java/lang/Thread.getStackTraceImpl(");
        let trace = trace.skip_while(asks);
        let trace: Vec<_> = trace.take(self.flavour.frames_of_a_trace()).collect();
        let count = trace.len();
        self.traces.insert(key, trace);
        count as i64
    }

    /// The frames and slots of a continuation that has yielded, and the object whose monitor it enters or waits on, or null.
    pub fn put_away(&self, chunk: i64) -> Option<(&[Frame], &[i64], i64)> {
        let f = self.frozen.get(&chunk)?;
        // 25 leaves the carrier in a method of its own, called from the wait.
        let n = f.frames.iter().rposition(|f| f.method == self.blocked || is_in_wait(self, f.method));
        Some((&f.frames, &f.slots, n.map_or(0, |n| ahead(self, &f.frames[..=n], &f.slots))))
    }

    /// The monitors that it has, by the frames.
    pub fn locked_away(&self, chunk: i64) -> &[(u32, i64)] {
        self.frozen.get(&chunk).map_or(&[], |f| &f.locked)
    }

    /// Of some of these frames, without the hidden ones and the innermost first: each one's number, its method and the
    /// instruction. One that is in a frame of compiled code has none. `is_before`: see `told`.
    pub fn frames_seen(
        &self,
        frames: &[Frame],
        is_before: bool,
        (from, to): (usize, usize),
    ) -> Vec<(Option<u32>, (u32, u32))> {
        told(self, frames, is_before, from, to).rev().filter(|(_, (m, _))| self.is_told(*m, false)).collect()
    }

    /// A continuation's that has yielded. None are left of one that hasn't begun or is done.
    pub(crate) fn walk_of(&self, chunk: i64, all: bool) -> Walk {
        let frames = self.frozen.get(&chunk).map_or(&[][..], |f| &f.frames);
        let told = (0..frames.len()).flat_map(|i| self.frames_in(frames[i].method, stands(self, frames, i)));
        Walk { left: told.filter(|f| self.is_told(f.0, all) || all && self.is_lambdas(f.0)).collect(), all }
    }

    pub(crate) fn walk_next(&mut self, walker: i64, key: i64) -> Vec<i64> {
        let Some((m, at)) = self.walks.get_mut(&walker).and_then(|w| w.left.pop()) else { return vec![0] };
        let class = self.methods[m as usize].class;
        if key == 0 {
            return vec![self.mirror(class), 1];
        }
        self.traces.insert(key, vec![(m, at)]);
        let bytecode = self.methods[m as usize].bytecode.get(at as usize).map_or(0, |b| *b as i64);
        let mut told = self.member_of_method(class, m, CALL_VIRTUAL).to_vec();
        told.extend([bytecode, 1]);
        told
    }

    /// A method of a walker, an array and a place in it, how many, and whether only classes are wanted: tells it so
    /// many frames, and answers the place after the last.
    fn tells_frames(&mut self) -> u32 {
        let name = "the JVM's frames for a walk";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        if self.version.frames_are_objects {
            let code = self.tells_objects();
            return self.made(name, 5, 12, code);
        }
        // A MemberName, and what it is told.
        let mut code = Code::new(&[Local(1), Local(2), Local(3), Local(4)]);
        self.tell(&mut code);
        let code = code.add(&[Return]).end();
        let tell = self.made("the JVM's frame for a walk", 5, 9, code);
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(3), If(Is::Le, label(2)), Inc(3, -1), Const(0), SetLocal(5)]);
        code.add(&[Local(4), If(Is::Ne, label(1)), Local(1), Local(2), GetElement(Element::Reference), SetLocal(5)]);
        code.mark(1).add(&[Local(0), Local(5), WalkNext, If(Is::Eq, label(2)), Local(4), If(Is::Ne, label(3))]);
        code.add(&[SetLocal(10), SetLocal(9), SetLocal(8), SetLocal(7), SetLocal(6)]);
        code.add(&[Local(5), Local(10), self.put(FRAME, "bci", "I")]);
        code.add(&[Local(5), self.get(FRAME, "memberName", "Ljava/lang/Object;")]);
        code.add(&[Local(6), Local(7), Local(8), Local(9), Call(tell), Goto(label(4))]).mark(3);
        code.add(&[SetLocal(6), Local(1), Local(2), Local(6), PutElement(Element::Reference)]).mark(4);
        let code = code.add(&[Inc(2, 1), Goto(label(0))]).mark(2).add(&[Local(2), ReturnValue]).end();
        self.made(name, 5, 11, code)
    }

    /// The same where every frame is an object. A flag's upper eight bits are Java's.
    fn tells_objects(&mut self) -> Vec<Ins> {
        const OBJECT: &str = "Ljava/lang/Object;";
        const CLASS_FRAME: &str = "java/lang/ClassFrameInfo";
        let int = |d| Do(Ty::Int, d);
        let (flags, set_flags) = (self.get(CLASS_FRAME, "flags", "I"), self.put(CLASS_FRAME, "flags", "I"));
        let what = self.put(CLASS_FRAME, "classOrMemberName", OBJECT);
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(3), If(Is::Le, label(2)), Inc(3, -1)]);
        code.add(&[Local(1), Local(2), GetElement(Element::Reference), SetLocal(5)]);
        code.add(&[Local(0), Local(5), WalkNext, If(Is::Eq, label(2))]);
        code.add(&[SetLocal(10), SetLocal(9), SetLocal(8), SetLocal(7), SetLocal(6)]);
        code.add(&[Local(5), Local(5), flags, Local(7), Const(0xff_ffff), int(crate::jvm::Do::And)]);
        code.add(&[int(crate::jvm::Do::Or), set_flags, Local(4), If(Is::Eq, label(3))]);
        code.add(&[Local(5), Local(6), what, Goto(label(4))]).mark(3);
        code.add(&[self.refer(Ref::New(RESOLVED.into())), SetLocal(11)]);
        code.add(&[Local(11), Local(6), self.put(RESOLVED, "vmholder", MIRROR)]);
        code.add(&[Local(11)]).add(&self.put_word(RESOLVED, "vmtarget", 8));
        code.add(&[Local(5), Local(11), what, Local(5), Local(10), self.put(FRAME, "bci", "I")]).mark(4);
        code.add(&[Inc(2, 1), Goto(label(0))]).mark(2).add(&[Local(2), ReturnValue]).end()
    }

    /// A method of a Thread, the continuation that it carries if that is meant, and whether it is for a dump: then the
    /// hidden frames are in it. The elements are bare: for a dump they stay so, and show the loader and the module of
    /// each, as in HotSpot; for others the JDK's code goes on to compute what isn't worth showing. Null if there is
    /// nothing. If the last is below zero, the first is an object that keeps such a trace, and the second how long it is.
    pub(crate) fn trace_of_thread(&mut self) -> u32 {
        let name = "the JVM's trace of a thread";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let told =
            if self.version.fills_traces_from_the_exception { "Ljava/lang/Throwable;" } else { "Ljava/lang/Object;I" };
        let fill = format!("initStackTraceElements([L{ELEMENT};{told})V");
        let by_jvm = match self.class_library {
            ClassLibrary::Semeru | ClassLibrary::Android => true,
            ClassLibrary::OpenJdk => false,
        };
        let fill = match by_jvm {
            true => vec![TraceElements],
            false => vec![self.refer(call(STATICALLY, ELEMENT, &fill))],
        };
        let (new, init) = (self.refer(Ref::New(ELEMENT.into())), self.refer(call(SPECIAL, ELEMENT, "<init>()V")));
        let begun = [Dup(1, 0), init];
        let mut code = Code::new(&[self.refer(Ref::New("java/lang/Object".into())), SetLocal(3)]);
        // Its trace is what is told of a thread, or it is kept by the first already, and so long.
        code.add(&[Local(2), If(Is::Ge, label(3)), Local(0), SetLocal(3), Local(1), Goto(label(4))]).mark(3);
        code.add(&[Local(3), Local(0), Local(1), Local(2), Look]).mark(4);
        code.add(&[SetLocal(4), Local(4), If(Is::Eq, label(2))]);
        code.add(&[Local(4), self.refer(Ref::NewArray(format!("[L{ELEMENT};"))), SetLocal(5), Local(4), SetLocal(6)]);
        code.mark(0).add(&[Local(6), If(Is::Le, label(1)), Inc(6, -1), Local(5), Local(6), new]);
        // Android's has no such constructor.
        code.add(if self.flavour == crate::jvm::Flavour::Art { &[] } else { &begun });
        code.add(&[PutElement(Element::Reference), Goto(label(0))]).mark(1);
        code.add(&[Local(5), Local(3)]).add(if self.version.fills_traces_from_the_exception || by_jvm {
            &[]
        } else {
            &[Local(4)]
        });
        code.add(&fill).add(&[Local(5), ReturnValue]);
        let code = code.mark(2).add(&[Const(0), ReturnValue]).end();
        self.made(name, 3, 7, code)
    }

    /// `StackWalker` and traces of other threads.
    fn trace_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        const ONLY_CLASSES: i64 = 2;
        const WITH_HIDDEN: i64 = 32;
        let has = |mode: u16, flag: i64| [Local(mode), Const(flag), Do(Ty::Int, crate::jvm::Do::And)];
        let of_continuation = |j: &mut Jvm, local: u16, code: &mut Code| {
            // Its frames' object, or null for none.
            let tail = j.get(CONTINUATION, "tail", &format!("L{CHUNK};"));
            code.add(&[Local(local), If(Is::Ne, label(7)), Const(0), Goto(label(8))]);
            code.mark(7).add(&[Local(local), tail]).mark(8);
        };
        Some(match (class, method.split('(').next()?) {
            ("java/lang/StackStreamFactory", "checkStackWalkModes") => vec![Const(1), ReturnValue],
            // Of 25: the room's end instead of how many.
            (WALKER, "callStackWalk") if method.contains("(II") => {
                let mut code = Code::new(&[Local(0), Local(4)]);
                of_continuation(self, 4, &mut code);
                code.add(&[Local(3), Local(2)]).add(&has(1, WITH_HIDDEN)).add(&[WalkBegins]);
                let many = [Local(5), Local(6), Do(Ty::Int, crate::jvm::Do::Sub)];
                code.add(&[Local(0), Local(7), Local(6)]).add(&many).add(&has(1, ONLY_CLASSES));
                code.add(&[Call(self.tells_frames()), SetLocal(8)]);
                code.add(&[Local(0), ConstWide(1), Local(2), Local(8), Local(6), Do(Ty::Int, crate::jvm::Do::Sub)]);
                code.add(&[Local(6), Local(8)]);
                code.add(&[self.refer(call(SPECIAL, WALKER, "doStackWalk(JIIII)Ljava/lang/Object;")), ReturnValue]);
                code.end()
            }
            ("java/lang/StackFrameInfo", "expandStackFrameInfo") => {
                let mut code = Code::new(&[]);
                let [target, cut] = self.word(RESOLVED, "vmtarget");
                for (i, (field, d)) in
                    [("name", "Ljava/lang/String;"), ("type", "Ljava/lang/Object;")].into_iter().enumerate()
                {
                    code.add(&[Local(0), self.get(FRAME, field, d), If(Is::Ne, label(i as u32)), Local(0), Local(0)]);
                    code.add(&[
                        self.get("java/lang/ClassFrameInfo", "classOrMemberName", "Ljava/lang/Object;"),
                        target,
                    ]);
                    code.add(&[cut, MethodText(i == 1), self.put(FRAME, field, d)]).mark(i as u32);
                }
                code.add(&[Return]).end()
            }
            // Of 17, which knows no continuations.
            (WALKER, "callStackWalk") if method.contains("(JIII") => {
                let mut code = Code::new(&[Local(0), Const(0), Const(0), Const(0), Local(3)]);
                code.add(&has(1, WITH_HIDDEN)).add(&[WalkBegins, Local(0), Local(6), Local(5), Local(4)]);
                code.add(&has(1, ONLY_CLASSES)).add(&[Call(self.tells_frames()), SetLocal(7)]);
                code.add(&[Local(0), ConstWide(1), Local(3), Local(4), Local(5), Local(7)]);
                code.add(&[self.refer(call(SPECIAL, WALKER, "doStackWalk(JIIII)Ljava/lang/Object;")), ReturnValue]);
                code.end()
            }
            (WALKER, "callStackWalk") => {
                // The mode (a long), how many to leave out, the scope, the continuation, how many, and from which place
                // of which array. Simple: HotSpot refuses `getCallerClass` to a method that is @CallerSensitive itself.
                let mut code = Code::new(&[Local(0), Local(5)]);
                of_continuation(self, 5, &mut code);
                code.add(&[Local(4), Local(3)]).add(&has(1, WITH_HIDDEN)).add(&[WalkBegins]);
                code.add(&[Local(0), Local(8), Local(7), Local(6)]).add(&has(1, ONLY_CLASSES));
                code.add(&[Call(self.tells_frames()), SetLocal(9)]);
                code.add(&[Local(0), ConstWide(1), Local(3), Local(6), Local(7), Local(9)]);
                code.add(&[self.refer(call(SPECIAL, WALKER, "doStackWalk(JIIII)Ljava/lang/Object;")), ReturnValue]);
                code.end()
            }
            (WALKER, "fetchStackFrames") if method.contains("(JJ") => {
                // The mode and the walk (longs), how many, and from which place of which array.
                let mut code = vec![Local(0), Local(7), Local(6), Local(5)];
                code.extend(has(1, ONLY_CLASSES));
                code.extend([Call(self.tells_frames()), ReturnValue]);
                code
            }
            // Of 25: the room ends at the fourth number.
            (WALKER, "fetchStackFrames") if method.contains("(IJ") => {
                // The mode, the walk (a long), how many it has seen, the room's end and beginning, the array. Ours stands
                // on the next frame already.
                let mut code = vec![Local(0), Local(7), Local(6), Local(5), Local(6), Do(Ty::Int, crate::jvm::Do::Sub)];
                code.extend(has(1, ONLY_CLASSES));
                code.extend([Call(self.tells_frames()), Local(6), Do(Ty::Int, crate::jvm::Do::Sub), ReturnValue]);
                code
            }
            (WALKER, "setContinuation") if method.contains("(J") => {
                let mut code = Code::new(&[Local(0)]);
                of_continuation(self, 4, &mut code);
                code.add(&[WalkGoesOn, Return]).end()
            }
            (ELEMENT, "initStackTraceElement") => {
                let array = self.refer(Ref::NewArray(format!("[L{ELEMENT};")));
                let mut code = vec![Const(1), array, SetLocal(2), Local(2), Const(0), Local(0)];
                code.extend([PutElement(Element::Reference), Local(2), Local(1), TraceElements, Return]);
                code
            }
            // From 26 on the JVM answers for a virtual thread too, whatever it does, of one moment.
            (THREAD, "getStackTrace0") if method.ends_with(")[Ljava/lang/StackTraceElement;") => {
                let key = self.refer(Ref::New("java/lang/Object".into()));
                let trace = Call(self.trace_of_thread());
                let mut code = Code::new(&[key, SetLocal(1), Local(1), Local(0), Snapshot]);
                code.add(&[Local(1), NextTold, If(Is::Ne, label(0)), Const(0), ReturnValue]).mark(0);
                // Its status and three objects come first.
                for _ in 0..4 {
                    code.add(&[Local(1), NextTold, Pop(1)]);
                }
                code.add(&[key, SetLocal(2), Local(2), Local(1), Local(2), TraceTold, Const(-1), trace]);
                code.add(&[ReturnValue]).end()
            }
            (THREAD, "getStackTrace0") => {
                // Of a virtual thread: what its carrier is in for it. Null if it has none; then the JDK asks again.
                let mut code = Code::new(&[Local(0), SetLocal(1), Const(0), SetLocal(2)]);
                let trace = self.trace_of_thread();
                code.add(&[Local(0), self.refer(Ref::InstanceOf(VIRTUAL_THREAD.into())), If(Is::Eq, label(0))]);
                let carrier = self.get(VIRTUAL_THREAD, "carrierThread", "Ljava/lang/Thread;");
                code.add(&[Local(0), carrier, SetLocal(1), Local(1), If(Is::Eq, label(1))]);
                code.add(&[Local(0), self.get(VIRTUAL_THREAD, "cont", &format!("L{CONTINUATION};")), SetLocal(2)]);
                code.mark(0).add(&[Local(1), Local(2), Const(0), Call(trace), ReturnValue]);
                code.mark(1).add(&[Const(0), ReturnValue]).end()
            }
            (THREAD, "dumpThreads") => {
                // Of each thread, one after the other: HotSpot stops them all at once. Simple. A virtual one has none.
                let trace = self.trace_of_thread();
                let mut code = Code::new(&[Local(0), Length, self.refer(Ref::NewArray(format!("[[L{ELEMENT};")))]);
                code.add(&[SetLocal(1), Const(0), SetLocal(2)]).mark(0);
                code.add(&[Local(2), Local(0), Length, IfTwo(Is::Ge, label(1)), Local(1), Local(2)]);
                code.add(&[Local(0), Local(2), GetElement(Element::Reference)]);
                code.add(&[Const(0), Const(1), Call(trace), PutElement(Element::Reference), Inc(2, 1), Goto(label(0))]);
                code.mark(1).add(&[Local(1), ReturnValue]).end()
            }
            (THREAD, "getThreads") => {
                // Those that have begun and aren't through: room for all that began, and then as many as there are.
                let mut code = Code::new(&[Const(0), SetLocal(0), Const(0), SetLocal(1)]);
                code.mark(0);
                code.add(&[Local(0), ThreadAfter, SetLocal(0), Local(0), If(Is::Eq, label(1)), Inc(1, 1)]);
                code.add(&[Goto(label(0))]).mark(1);
                code.add(&[Local(1), self.refer(Ref::NewArray(format!("[L{THREAD};"))), SetLocal(2)]);
                code.add(&[Const(0), SetLocal(3)]).mark(2);
                code.add(&[Local(3), Local(1), IfTwo(Is::Ge, label(3))]);
                code.add(&[Local(0), ThreadAfter, SetLocal(0), Local(0), If(Is::Eq, label(3)), Local(0)]);
                code.add(&[
                    self.get(THREAD, self.handle(), "J"),
                    ConstWide(0),
                    Compare(Ty::Long, 0),
                    If(Is::Eq, label(2)),
                ]);
                code.add(&[Local(2), Local(3), Local(0), PutElement(Element::Reference), Inc(3, 1), Goto(label(2))]);
                let fewer = "copyOf([Ljava/lang/Object;I)[Ljava/lang/Object;";
                code.mark(3).add(&[Local(2), Local(3), self.refer(call(STATICALLY, "java/util/Arrays", fewer))]);
                code.add(&[ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// Adds: the frames of the innermost continuation are put away, and the next instruction is done when it goes on. Uses
    /// the first local and label 1.
    fn puts_away(&mut self, code: &mut Code) {
        match self.class_library {
            ClassLibrary::Semeru => {
                // OpenJ9 keeps them by the continuation itself.
                code.add(&[Continuation, Freeze]);
                return;
            }
            ClassLibrary::OpenJdk | ClassLibrary::Android => {}
        }
        let tail = self.get(CONTINUATION, "tail", &format!("L{CHUNK};"));
        code.add(&[Continuation, tail, SetLocal(0), Local(0), If(Is::Ne, label(1))]);
        code.add(&[self.refer(Ref::New(CHUNK.into())), Dup(1, 0), SetLocal(0)]);
        code.add(&[self.refer(call(SPECIAL, CHUNK, "<init>()V"))]);
        let set_tail = self.put(CONTINUATION, "tail", &format!("L{CHUNK};"));
        code.add(&[Continuation, Local(0), set_tail]).mark(1);
        for (field, v) in [("size", 1), ("bottom", 1), ("sp", 0)] {
            code.add(&[Local(0), Const(v), self.put(CHUNK, field, "I")]);
        }
        code.add(&[Local(0), Freeze]);
    }

    /// The current thread, a virtual one, leaves its carrier in this state, and comes back from here when it is run again.
    pub(crate) fn leaves(&mut self) -> u32 {
        let name = "the JVM's leave of a carrier";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let mut code = Code::new(&[CurrentThread, Local(0), self.put(VIRTUAL_THREAD, "state", "I")]);
        self.puts_away(&mut code);
        let code = code.add(&[Return]).end();
        self.made(name, 1, 1, code)
    }

    /// Adds: goes to this label unless the current thread is a virtual one that can leave its carrier now. While it comes
    /// or goes it can't.
    pub(crate) fn unless_it_leaves(&mut self, code: &mut Code, to: u32) {
        let state = self.get(VIRTUAL_THREAD, "state", "I");
        code.add(&[MayLeave, If(Is::Eq, to), CurrentThread, state, Const(RUNNING), IfTwo(Is::Ne, to)]);
    }

    /// Adds: a virtual thread tries until it has the monitor whose place is in this local, and leaves its carrier each time
    /// it hasn't. Uses this label and the next.
    pub(crate) fn tries_and_leaves(&mut self, code: &mut Code, monitor: u16, n: u32) {
        let leaves = Call(self.leaves());
        code.mark(n).add(&[Local(monitor), TryAgain(true), If(Is::Ne, label(n + 1))]);
        code.add(&[Const(BLOCKING), leaves, Goto(label(n))]).mark(n + 1);
    }

    /// Whoever lets a monitor go puts the virtual thread that is next on a list for the JDK's thread that has it run
    /// again. If it is on it already, it is told all the same.
    pub(crate) fn tells_virtual(&mut self) -> u32 {
        let name = "the JVM's word that a monitor is free";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let class = &self.classes[self.class_names[VIRTUAL_THREAD] as usize];
        let on_list = class.fields.iter().find(|f| f.name == "onWaitingList").map_or(0, |f| f.at as i64);
        let is_on_list = self.get(VIRTUAL_THREAD, "onWaitingList", "Z");
        let mut code = Code::new(&[Local(0), is_on_list, If(Is::Ne, label(1))]);
        code.add(&[
            Local(0),
            Const(on_list),
            Const(0),
            Const(1),
            SwapAt(Element::Truth, Swapping::DID),
            If(Is::Eq, label(1)),
        ]);
        code.mark(0).add(&[GetStatic(TOLD, Order::Plain, Element::Reference), SetLocal(1)]);
        code.add(&[Local(0), Local(1), self.put(VIRTUAL_THREAD, "next", &format!("L{VIRTUAL_THREAD};"))]);
        code.add(&[Local(1), Local(0), SwapTold, If(Is::Eq, label(0))]);
        let code = code.mark(1).add(&[Return]).end();
        self.made(name, 1, 2, code)
    }

    /// The same where an exception is on its way: it goes on from the caller.
    pub(crate) fn tells_and_throws(&mut self) -> u32 {
        let tells = Call(self.tells_virtual());
        self.made(
            "the JVM's word that a monitor is free, with an exception",
            2,
            2,
            vec![Local(1), tells, Local(0), Throw],
        )
    }

    /// What the JVM does with a virtual thread that waits in this monitor's wait set, where the second local has the time
    /// in ms, and the monitor is held. Uses local 4. It returns, or goes on at label 20 if the thread
    /// can't leave its carrier.
    pub(crate) fn waits_and_leaves(&mut self, code: &mut Code, interrupted: Ins) {
        self.unless_it_leaves(code, label(20));
        let leaves = Call(self.leaves());
        let mut set = |name: &str, d: &str| self.put(VIRTUAL_THREAD, name, d);
        let (notified, timeout) = (set("notified", "Z"), set("timeout", "J"));
        code.add(&[CurrentThread, Const(0), notified, Local(0), Wait(true)]);
        code.add(&[CurrentThread, LocalWide(1), timeout]);
        code.add(&[Local(1), If(Is::Eq, label(21)), Const(TIMED_WAITING), Goto(label(22))]);
        code.mark(21).add(&[Const(WAITING)]).mark(22).add(&[leaves]);
        // Again on a carrier. If nobody has notified it, it was interrupted or its time is over.
        code.add(&[Const(0), SetLocal(4), Local(0), Const(1), Const(0), Woken(false), If(Is::Ne, label(23))]);
        code.add(&[CurrentCarrier, interrupted, SetLocal(4)]).mark(23);
        self.tries_and_leaves(code, 0, 24);
        code.add(&[Local(4), If(Is::Eq, label(26))]);
        code.add(&[Call(self.thrower("java/lang/InterruptedException", None))]).mark(26).add(&[Return]).mark(20);
    }

    /// Whoever notifies a virtual thread without a carrier says so of it: that it waits for the monitor now, if it has got
    /// as far as waiting. If not, it will see. Gives 1.
    pub(crate) fn tells_notified(&mut self) -> u32 {
        let name = "the JVM's notice to a virtual thread";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let class = &self.classes[self.class_names[VIRTUAL_THREAD] as usize];
        let at = class.fields.iter().find(|f| f.name == "state").map_or(0, |f| f.at as i64);
        let mut code = Code::new(&[Local(0), Const(1), self.put(VIRTUAL_THREAD, "notified", "Z")]);
        code.add(&[Local(0), self.get(VIRTUAL_THREAD, "state", "I"), SetLocal(1)]);
        code.add(&[Local(1), Const(WAIT), IfTwo(Is::Eq, label(0))]);
        code.add(&[Local(1), Const(TIMED_WAIT), IfTwo(Is::Ne, label(1))]).mark(0);
        code.add(&[Local(0), Const(at), Local(1), Const(BLOCKED), SwapAt(Element::Int, Swapping::DID), Pop(1)]);
        let code = code.mark(1).add(&[Const(1), ReturnValue]).end();
        self.made(name, 1, 2, code)
    }

    pub(crate) fn continuation_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        if let Some(code) = self.trace_native(class, method) {
            return Some(code);
        }
        let tail = |j: &mut Jvm| j.get(CONTINUATION, "tail", &format!("L{CHUNK};"));
        Some(match (class, method.split('(').next()?) {
            // HotSpot asks each thread in turn, by a handshake. 21 answers whether none is inside.
            ("jdk/internal/misc/ScopedMemoryAccess", "closeScope0") => {
                let throws = method.ends_with(")V");
                let mut code = Code::new(&[Fence, Const(0), SetLocal(3), Const(0), SetLocal(4)]);
                code.mark(0).add(&[Local(3), ThreadAfter, SetLocal(3), Local(3), If(Is::Eq, label(1))]);
                code.add(&[CurrentCarrier, Local(3), IfTwo(Is::Eq, label(0))]);
                code.add(&[Local(3), Local(1), if throws { Local(2) } else { Const(0) }, LookInside]);
                code.add(&[If(Is::Eq, label(0)), Const(1), SetLocal(4), Goto(label(0))]).mark(1);
                if throws {
                    code.add(&[Return]).end()
                } else {
                    code.add(&[Const(1), Local(4), Do(Ty::Int, crate::jvm::Do::Sub), ReturnValue]).end()
                }
            }
            ("jdk/internal/vm/ContinuationSupport", "isSupported0") => {
                // Without them each virtual thread has a platform thread of its own.
                vec![Const((self.width == Width::Bits64) as i64), ReturnValue]
            }
            // For debuggers: there are none.
            ("java/lang/VirtualThread", m) if m.starts_with("notifyJvmti") || m == "postPinnedEvent" => vec![Return],
            // A thread of the JDK's waits here for virtual threads that are to try for a monitor.
            (VIRTUAL_THREAD, "takeVirtualThreadListToUnblock") => vec![TakeTold, ReturnValue],
            (CONTINUATION, "pin") => vec![Pin(true), Return],
            (CONTINUATION, "unpin") => vec![Pin(false), Return],
            // HotSpot 21 says 3 of a continuation that can yield, too; nothing in the JDK asks.
            (CONTINUATION, "isPinned0") => {
                let mut code = Code::new(&[Refusal, SetLocal(1), Local(1), If(Is::Ne, label(0))]);
                code.add(&[Continuation, If(Is::Eq, label(0)), Const(3), SetLocal(1)]);
                code.mark(0).add(&[Local(1), ReturnValue]).end()
            }
            (CONTINUATION, "enterSpecial") => {
                // The continuation; whether it goes on; whether it is a virtual thread's.
                let enter = self.refer(call(STATICALLY, CONTINUATION, &format!("enter(L{CONTINUATION};Z)V")));
                let scope = self.get(CONTINUATION, "scope", "Ljdk/internal/vm/ContinuationScope;");
                let mut code = Code::new(&[
                    Local(0),
                    Local(0),
                    scope,
                    Local(2),
                    EnterContinuation,
                    Local(1),
                    If(Is::Ne, label(0)),
                ]);
                code.add(&[Local(0), Const(0), enter, LeaveContinuation, Return]).mark(0);
                // Its object says that it is empty now.
                code.add(&[Local(0), tail(self), SetLocal(1), Local(1), Const(1), self.put(CHUNK, "sp", "I")]);
                code.add(&[Local(1), Thaw, LeaveContinuation, Return]).end()
            }
            (CONTINUATION, "doYield") => {
                let mut code =
                    Code::new(&[Refusal, SetLocal(0), Local(0), If(Is::Eq, label(0)), Local(0), ReturnValue]);
                code.mark(0);
                self.puts_away(&mut code);
                code.add(&[Const(0), ReturnValue]).end()
            }
            _ => return None,
        })
    }
}
