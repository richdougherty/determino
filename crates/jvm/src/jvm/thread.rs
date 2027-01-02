//! A thread of a JVM: its frames, what it asks of the machine next, and what the answer does.

use crate::guest::calls::Report;
use crate::guest::{stop, Answer, Bytes, MonitorActor, Request, Stop};
use crate::jvm::agents::About as AgentAbout;
use crate::jvm::android::Next;
use crate::jvm::classfile::{text_of, ClassFile, Const};
use crate::jvm::continuations::Entry;
use crate::jvm::flavour::{Flavour, INDEX};
use crate::jvm::intrinsics::checksums::Sum;
use crate::jvm::intrinsics::string_parts::Then;
use crate::jvm::intrinsics::{Intrinsic, Way};
use crate::jvm::layout::{Width, OUTSIDE};
use crate::jvm::limits::Stack;
use crate::jvm::link::{class_in, descriptor_of, primitive_letter, Found};
use crate::jvm::loaders::{
    hidden_told, is_name, kind_of, loader_in, plain, seen_by, shown, told, For, MOST_DIMENSIONS,
};
use crate::jvm::mains::MainOf;
use crate::jvm::modules::Told;
use crate::jvm::native::beans::SAYS_WHAT_WAS_NULL;
use crate::jvm::native::sys::Left;
use crate::jvm::native::values::IDENTITY;
use crate::jvm::native_memory::Site;
use crate::jvm::slots::Slots;
use crate::jvm::*;
use crate::memory::arm::Known;
use crate::memory::{Order, Swap, Swaps};
use determino_base::clock::{Clock, Deadline};
use serde::{Deserialize, Serialize};
use std::sync::Arc;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Thread {
    pub frames: Vec<Frame>,
    /// Every frame's locals and operands, the innermost last.
    pub slots: Slots,
    /// Its Thread object, 0 until it has one.
    pub object: i64,
    /// The one that the program is told: another if this thread carries a virtual one.
    pub current: i64,
    /// Whether that one, and not this thread, is the owner of the monitors that it enters.
    pub(crate) lends: bool,
    /// Its cache for scoped values, or null. The JDK's code empties it when a virtual thread comes or goes.
    pub(crate) scoped: i64,
    /// The continuations that it runs, the innermost last. See `jvm/continuations.rs`.
    pub(crate) entries: Vec<Entry>,
    /// How many times it has a monitor, counting one as often as it was entered.
    pub(crate) held: u32,
    /// Which those are, and in which frame it entered them, those of a virtual thread that it carries too.
    pub locked: Vec<(u32, i64)>,
    /// What it is about to run, not begun yet.
    pub(crate) begins: bool,
    /// In a method of the JVM's own.
    begins_in: Option<u32>,
    /// Something to do before the next instruction.
    pub first: Option<First>,
    /// What a [`Ins::Find`] became for this thread, once.
    pub(crate) found: Option<Ins>,
    /// Its stack is at its end, but this frame may finish: then the error comes.
    pub(crate) reserved: Option<u32>,
    /// What it is telling the program.
    pub(crate) notice: Option<Box<crate::jvm::collectors::Notice>>,
    /// What it does now fails: whoever drives wants it so.
    pub(crate) fails: bool,
    /// How much stack it has. See `jvm/limits.rs`.
    pub(crate) stack: Stack,
    /// What another thread has it throw, or 0. See `jvm/stops.rs`.
    #[serde(default, skip_serializing_if = "is_0")]
    pub(crate) stops: i64,
    /// It goes on from a place where it has looked for that already.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub(crate) has_looked: bool,
}

fn is_0(n: &i64) -> bool {
    *n == 0
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum First {
    /// It looks for room for so many bytes.
    Room(u64),
    /// The JVM itself says this, on that descriptor.
    Say(u32, String),
    /// A volatile store was done, and what the processor needs after it is not.
    Volatile,
    /// Bytes of a new array, or of a new String (from where it begins) with its text.
    Fill { at: i64, bytes: Vec<u8>, text: Option<String> },
    /// This object goes into a static of `String`: see [`Jvm::tells_of_wide_texts`].
    TellOfWide { at: u64, flag: i64 },
    /// Stores all of these at once.
    Put { at: u64, bytes: Vec<u8> },
    /// Bytes to be stored, so many at once, one after the other: the last comes first here.
    /// Then those at other places, the last place first.
    Stores { at: u64, bytes: Vec<u8>, size: u8, then: Vec<(u64, Vec<u8>)> },
    /// Classes to be read from the disk, the last first: those before it wait for it.
    Load { classes: Vec<Loading>, stage: Stage },
    /// Something was thrown, and looks for its handler.
    Unwind(i64),
    /// A long or a double goes in two halves, on a machine of 32 bits.
    Halves(Halves),
    /// A vector instruction is under way.
    Vector(Vector),
}

impl First {
    /// What is stored next of [`First::Stores`]: the last of these bytes, as they are turned around.
    fn value_of(bytes: &[u8], size: u8) -> i64 {
        let value = bytes[bytes.len() - size as usize..].iter().fold(0i64, |v, b| v << 8 | *b as i64);
        if size == 1 {
            value as i8 as i64
        } else {
            value
        }
    }
}

/// One instruction that loads or stores several neighbours of an array. No processor's manual promises that others see that
/// happen at once, nor in which order, only that each element is whole: Intel's has it for some of 16 bytes at a multiple of
/// that, and not for those that HotSpot takes, which go to any address. So each is an access of its own, and any that is left
/// can be the next (`Step::Element`). The operands on top are its elements, the first one lowest: of a load
/// those that have come.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Vector {
    pub(crate) array: i64,
    at: u64,
    address: Known,
    each: Element,
    /// The slots of each: a long has two, but for a copy, which doesn't look.
    slots: u8,
    count: u8,
    loads: bool,
    /// A bit for each that is still to come.
    left: u32,
    next: u8,
    /// Of a copy: where the elements are stored then.
    pub(crate) then: Option<(i64, u64, Known)>,
    /// Of a large copy on x86: its stores are ones that don't wait behind the thread's earlier stores (non-temporal).
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    streams: bool,
    /// Of one access that isn't at a multiple of its size: what its parts are together.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    parts_of: Option<Element>,
}

impl Vector {
    fn new(array: i64, at: u64, address: Known, each: Element, count: u8, loads: bool) -> Vector {
        let slots = 1 + each.wide() as u8;
        Vector {
            array,
            at,
            address,
            each,
            slots,
            count,
            loads,
            left: ((1u64 << count) - 1) as u32,
            next: 0,
            then: None,
            streams: false,
            parts_of: None,
        }
    }

    /// How many slots there are above this one's.
    fn slots_above(&self, n: u8) -> usize {
        (self.count - n) as usize * self.slots as usize - 1
    }
}

/// An access of 8 bytes that is two of 4, at the address and 4 further on: two places like any others for the memory's
/// rules. The operands are the halves, the low one first: of a load those that have come, of a store both.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Halves {
    at: u64,
    pub(crate) base: i64,
    address: Known,
    loads: bool,
    /// Which is next, and is it the second of them?
    high: bool,
    last: bool,
    /// What is loaded gets two slots.
    wide: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Loading {
    name: String,
    /// Which of the places it is looked for in is next.
    place: usize,
    file: Option<Arc<ClassFile>>,
    /// Nobody asked for it yet: a class with a field of it is loaded. Simple: only if it isn't found is that no error.
    #[serde(default)]
    ahead: bool,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Stage {
    Open,
    Read(u32),
    Close(u32),
    Define,
}

/// A name that is still to be told, and on Windows what `Stat` would say of it.
pub(crate) type Listed = (String, Vec<i64>);

/// The JDK's before the program's, and before all, where there are value classes, the JDK's that are such.
const PLACES: [&str; 3] = ["/jdk/META-INF/preview/", "/jdk/", "/app/"];
const THE_PROGRAMS: usize = 2;

impl Loading {
    fn place(&self, jvm: &Jvm) -> usize {
        self.place.max(!jvm.has_values() as usize)
    }
}

/// Plain loads and stores that a thread does between its own instructions, where there is but one way to do them.
pub trait AtOnce {
    /// The bytes as a number without a sign, for a load of any order. None: it has to be asked for as a [`Request`].
    fn loads(&self, jvm: &Jvm, at: u64, size: u8) -> Option<i64>;
    /// Whether it is done. If not, it has to be asked for.
    fn stores(&mut self, jvm: &Jvm, at: u64, size: u8, value: i64) -> bool;
    /// Whether a fence of stores has nothing to do, and may be passed.
    fn has_ordered_stores(&self) -> bool;
    /// The same of a full fence.
    fn has_nothing_to_fence(&self) -> bool;
    /// Whether new objects can be made without telling anybody in which step.
    fn makes_objects(&self) -> bool;
    /// Whether it may go on in this method, which it calls or returns to.
    fn enters(&mut self, jvm: &Jvm, method: u32) -> bool;
    /// Does the loads and stores that move so many bytes from one address to another, each store after its load, if nobody could tell
    /// them from one move of them all. False: nothing has happened.
    fn copies(&mut self, _from: u64, _to: u64, _bytes: u64) -> bool {
        false
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Frame {
    pub method: u32,
    /// The next instruction: in every frame but the innermost, the one after the call.
    pub at: u32,
    pub base: u32,
    /// What the frames below it take on a real JVM's stack, in bytes.
    pub(crate) below: u32,
    /// Of a synchronized method: what it holds. 0: nothing, or no more.
    pub(crate) monitor: i64,
    /// It hasn't got the monitor yet.
    pub(crate) enters: bool,
    /// It waits for a class to be initialized: then its last instruction comes again.
    pub(crate) again: bool,
    /// A full fence comes before it returns.
    pub(crate) fences: bool,
}

impl Frame {
    /// Whether it stands before the first instruction of its method, with the lock of a synchronized one.
    pub fn is_at_its_beginning(&self) -> bool {
        self.at == 0 && !self.enters
    }

    /// Whether it has the lock of a synchronized method. No more once it is about to let it go.
    pub fn has_its_monitor(&self) -> bool {
        self.monitor != 0 && !self.enters
    }
}

/// Why an instruction can't be done.
#[derive(Debug)]
pub enum Trouble {
    Stop(Stop),
    /// The class of an exception, and its message.
    Throw(&'static str, Option<String>),
    /// This method throws it.
    Do(u32),
    /// First this method has to run, and then the instruction comes again.
    First(u32),
    /// First there has to be room for so many bytes. Nothing has been done yet, and the instruction comes again.
    Room(u64),
    /// An OutOfMemoryError with this message.
    Exhausted(&'static str),
    /// A StackOverflowError on entry to this method.
    Overflow(u32),
    /// The one that waited until a method with `@ReservedStackAccess` was through.
    Delayed,
}

impl From<Stop> for Trouble {
    fn from(s: Stop) -> Trouble {
        Trouble::Stop(s)
    }
}

const INVOKE: &str = "java/lang/reflect/Method.invoke(";

pub(super) fn null<T>() -> Result<T, Trouble> {
    Err(Trouble::Throw("java/lang/NullPointerException", None))
}

/// An access past the end of a mapped file.
fn fault(jvm: &Jvm, stores: bool) -> Trouble {
    let text = match jvm.flavour {
        // The signal ends the process there, with no exception.
        Flavour::Art => {
            return Stop("the end of Android's process by SIGBUS, past the end of a mapped file".into()).into()
        }
        Flavour::HotSpot => Some(jvm.version.fault),
        Flavour::OpenJ9 => (!stores).then_some("SIGBUS"),
    };
    Trouble::Throw("java/lang/InternalError", text.map(Into::into))
}

/// The native methods that HotSpot's interpreter has code of its own for, with no wrapper and so no barrier.
const INTERPRETERS_OWN: [&str; 7] = [
    "java/lang/Thread.currentThread(",
    "java/lang/ref/Reference.get0(",
    "java/util/zip/CRC32.update",
    "java/util/zip/CRC32C.update",
    "java/lang/Float.",
    "java/lang/Double.",
    "java/lang/Thread.onSpinWait(",
];

impl Thread {
    /// The first one runs main; another runs the Thread object that it is given.
    pub fn new(argument: Option<i64>, stack: u64, nans: Nans) -> Thread {
        let object = argument.unwrap_or(0);
        Thread {
            frames: Vec::new(),
            slots: Slots::new(nans),
            object,
            current: object,
            lends: false,
            scoped: 0,
            entries: Vec::new(),
            held: 0,
            locked: Vec::new(),
            begins: true,
            begins_in: None,
            first: None,
            found: None,
            reserved: None,
            notice: None,
            fails: false,
            stack: Stack::asked(stack),
            stops: 0,
            has_looked: false,
        }
    }

    /// It begins in this method of the JVM's own, which is given a number and another thread's object.
    pub fn begins_in(&mut self, method: u32, other: i64) {
        self.begins_in = Some(method);
        self.dispatches(0, other);
    }

    /// It tells Java's code of this signal. Another thread's object says which thread groups there are.
    pub fn dispatches(&mut self, signal: i32, other: i64) {
        self.slots.push(signal as i64);
        self.slots.push(other);
    }

    pub fn has_begun(&self) -> bool {
        !self.begins
    }

    /// Its arithmetic is this JVM's.
    pub fn calculates_as(&mut self, jvm: &Jvm) {
        self.slots.nans = jvm.nans();
    }

    /// The JVM has started, and what comes next is of the main class: its loading, or its call.
    pub fn before_main(&self, jvm: &Jvm) -> bool {
        self.is_before_main(jvm, 0)
    }

    /// The JVM has done all that is the same whatever its main class. Next it is told how it was started: the property
    /// `sun.java.command`, in this many instructions.
    pub fn before_its_command(&self, jvm: &Jvm) -> bool {
        self.is_before_main(jvm, 4)
    }

    fn is_before_main(&self, jvm: &Jvm, by: u32) -> bool {
        let [f] = &self.frames[..] else { return false };
        // From there on what is thrown is `main`'s, and that is where its handler begins.
        jvm.is_what_starts(f.method) && jvm.methods[f.method as usize].handlers[0].from == f.at + by
    }

    /// The lock of a class's initialization isn't one that the program holds: nobody counts it when it is let go.
    fn has_waited_for(&mut self, jvm: &Jvm, monitor: i64) {
        if jvm.object(monitor).is_ok_and(|o| o.kind != Kind::Statics) {
            self.has_entered(self.frames.len() - 2, monitor);
        }
    }

    fn has_entered(&mut self, frame: usize, monitor: i64) {
        self.held += 1;
        self.locked.push((frame as u32, monitor));
    }

    fn has_left(&mut self, monitor: i64) {
        self.held -= 1;
        if let Some(n) = self.locked.iter().rposition(|l| l.1 == monitor) {
            self.locked.remove(n);
        }
    }

    /// A monitor that a block of the innermost method has entered and not left. HotSpot looks for one before the method returns
    /// or an exception leaves it. No compiler of Java makes such code: it has a handler for each block.
    fn left_locked(&self, jvm: &Jvm) -> Option<i64> {
        let innermost = self.frames.len() as u32 - 1;
        let last = self.locked.last().filter(|l| l.0 >= innermost && jvm.flavour.lets_go_of_what_a_call_left_locked)?;
        Some(last.1)
    }

    /// The same whatever the JVM.
    pub(crate) fn has_locked_in_a_block(&self) -> bool {
        let n = self.frames.len();
        let own = self.frames.last().map_or(0, |f| (f.monitor != 0 && !f.enters) as usize);
        self.locked.iter().filter(|l| l.0 as usize + 1 >= n).count() > own
    }

    /// The virtual thread as which it takes monitors.
    pub fn owns_as(&self) -> Option<i64> {
        self.lends.then_some(self.current)
    }

    /// Where a monitor was let go: if a virtual thread is to be told, that is next.
    fn tells(&mut self, jvm: &mut Jvm, answer: &Answer) -> Result<(), Trouble> {
        if let Answer::Word(v @ 1..) = answer {
            self.slots.push(*v);
            let m = jvm.tells_virtual();
            self.call(jvm, m)?;
        }
        Ok(())
    }

    /// The n-th from the top of the operands: 0 is the top.
    pub(crate) fn top(&self, n: usize) -> i64 {
        self.slots[self.slots.len() - 1 - n]
    }

    pub(crate) fn drop(&mut self, n: usize) {
        self.slots.drop(n);
    }

    pub(crate) fn pop(&mut self) -> i64 {
        self.slots.pop().expect("an operand")
    }

    fn pop_of(&mut self, ty: Ty) -> i64 {
        if ty.wide() {
            self.pop();
        }
        self.pop()
    }

    pub(crate) fn push_of(&mut self, wide: bool, v: i64) {
        self.slots.push(v);
        if wide {
            self.slots.push_second();
        }
    }

    /// Whether nothing stands before its next instruction.
    pub(crate) fn is_between(&self) -> bool {
        !self.begins
            && self.first.is_none()
            && self.found.is_none()
            && self.frames.last().is_some_and(|f| !f.enters && !f.again)
    }

    /// Whether one of its instructions waits for what it needs first, such as the initialization of a class, and then begins again.
    pub fn comes_again(&self) -> bool {
        self.frames.iter().any(|f| f.again)
    }

    pub(crate) fn frame(&mut self) -> &mut Frame {
        self.frames.last_mut().expect("a frame")
    }

    /// Whether it is about to do an instruction that asks nothing of the machine.
    pub(crate) fn is_at_its_own(&self, jvm: &Jvm) -> bool {
        let at_one = !self.begins && self.first.is_none() && self.frames.last().is_some_and(|f| !f.enters);
        at_one && matches!(self.next(jvm), Ok(Request::Own))
    }

    /// Whether the program's own code asks something of the system.
    pub fn is_at_a_system_call(&self, jvm: &Jvm) -> bool {
        let at_one = !self.begins && self.first.is_none() && self.frames.last().is_some_and(|f| !f.enters);
        at_one && matches!(self.instruction(jvm), Ins::Sys(_))
    }

    /// Whether it is about to do one of those instructions that never ask anything of the machine, and has all that it needs:
    /// [`Thread::next`] is [`Request::Own`] then. Quicker than to ask that; false can also mean that it wasn't looked at.
    #[inline]
    pub fn is_at_a_plain_one(&self, jvm: &Jvm) -> bool {
        !self.begins
            && self.first.is_none()
            && self.slots.all_there()
            && self.frames.last().is_some_and(|f| {
                let ins = self.instruction(jvm);
                !f.enters
                    && (ins.is_plain() || ins.returns() && !f.fences && f.monitor == 0 && !jvm.returns_behind_stores)
            })
    }

    #[inline]
    /// The class of the method that runs, and what its instruction looks for.
    fn asks(&self, jvm: &Jvm) -> (u32, Option<u32>) {
        let caller = jvm.methods[self.frames.last().expect("a frame").method as usize].class;
        (caller, if let Ins::Find(r) = self.instruction(jvm) { Some(r) } else { None })
    }

    pub(crate) fn instruction(&self, jvm: &Jvm) -> Ins {
        let f = self.frames.last().expect("a frame");
        self.found.unwrap_or_else(|| jvm.methods[f.method as usize].code[f.at as usize])
    }

    pub fn next(&self, jvm: &Jvm) -> Result<Request, Stop> {
        if self.begins {
            return Ok(Request::Own);
        }
        let Some(f) = self.frames.last() else { return Ok(Request::Exit) };
        if self.takes_a_stop(jvm) {
            return Ok(Request::Own);
        }
        match &self.first {
            None => {}
            Some(First::Volatile) => return Ok(Request::AfterVolatile),
            Some(First::Room(size)) => return Ok(Request::Room(*size)),
            Some(First::Say(fd, text)) => {
                return Ok(Request::Write { fd: *fd, bytes: Bytes::Own(text.clone().into_bytes()), at: None })
            }
            Some(First::Fill { at, bytes, .. }) => return Ok(Request::Fill { at: *at as u64, bytes: bytes.clone() }),
            Some(First::TellOfWide { at, flag }) => {
                return Ok(Request::Fill {
                    at: *at,
                    bytes: jvm.byte_order().bytes(Element::Reference.stored(*flag), 4),
                })
            }
            Some(First::Put { at, bytes }) => return Ok(Request::Put { at: *at, bytes: bytes.clone() }),
            Some(First::Stores { at, bytes, size, .. }) => {
                let (address, known) = Default::default();
                let value = First::value_of(bytes, *size);
                return Ok(Request::Store { at: *at, size: *size, value, order: Order::Plain, address, known });
            }
            Some(First::Load { classes, stage }) => {
                return Ok(match stage {
                    // Android's runtime has mapped all DEX files that it looks into.
                    Stage::Open if jvm.flavour == Flavour::Art => Request::Own,
                    Stage::Open => {
                        let l = classes.last().expect("one to load");
                        let path = format!("{}{}.class", PLACES[l.place(jvm)], l.name);
                        Request::Open { path: Bytes::Own(path.into_bytes()), flags: 0, mode: 0 }
                    }
                    Stage::Read(fd) => Request::Read { fd: *fd, max: 1 << 24, at: None },
                    Stage::Close(fd) => Request::Close { fd: *fd },
                    Stage::Define => Request::Own,
                });
            }
            Some(First::Halves(h)) => {
                let (at, size, order, address) = (h.at + 4 * h.high as u64, 4, Order::Plain, h.address);
                if h.loads {
                    return Ok(Request::Load { at, size, order, base: h.base, leads: false, address });
                }
                let n = !h.high as usize;
                return Ok(Request::Store { at, size, value: self.top(n), order, address, known: self.slots.known(n) });
            }
            Some(First::Vector(v)) => {
                let (at, size, order, address) =
                    (v.at + v.next as u64 * v.each.size() as u64, v.each.size(), Order::Plain, v.address);
                if v.loads {
                    let leads = v.each == Element::Reference;
                    return Ok(Request::Load { at, size, order, base: v.array, leads, address });
                }
                let n = v.slots_above(v.next);
                let value = v.each.stored(self.top(n));
                return Ok(Request::Store { at, size, value, order, address, known: self.slots.known(n) });
            }
            Some(First::Unwind(_)) if self.throws_in_compiled(jvm).is_some() => return Ok(Request::Own),
            Some(First::Unwind(e)) => {
                return Ok(match self.handler(jvm, *e) {
                    Ok(None) if f.fences => Request::Fence,
                    Ok(None) if f.monitor != 0 => Request::Unlock(f.monitor as u64, MonitorActor::Code),
                    _ => Request::Own,
                })
            }
        }
        if f.enters {
            return Ok(Request::TryLock(f.monitor as u64, MonitorActor::Code));
        }
        let ins = self.instruction(jvm);
        if !self.slots.all_there() {
            if let Some(n) = self.waits_for(jvm, ins) {
                return Ok(Request::Loaded(n));
            }
        }
        match self.machine(jvm, ins) {
            Ok(r) if jvm.halves(ins, &r) => Ok(Request::Own),
            Ok(r) => Ok(r),
            // The step is to throw it.
            Err(Trouble::Stop(s)) => Err(s),
            Err(_) => Ok(Request::Own),
        }
    }

    /// What an instruction asks of the machine; [`Request::Own`] if nothing.
    fn machine(&self, jvm: &Jvm, ins: Ins) -> Result<Request, Trouble> {
        let top = |n| self.top(n);
        // Of an address, by which operands it is made from.
        let known = |of: &[usize]| of.iter().fold(Known::default(), |k, n| k.and(self.slots.known(*n)));
        let load = |at, e: Element, order, base, address| {
            Ok(Request::Load { at, size: e.size(), order, base, leads: e == Element::Reference, address })
        };
        let store = |at, e: Element, value, order, address, known| {
            Ok(Request::Store { at, size: e.size(), value: e.stored(value), order, address, known })
        };
        let deadline = || match top(1) {
            0 => None,
            1 => Some(Deadline { clock: Clock::Monotonic, at: top(0) }),
            _ => Some(Deadline { clock: Clock::Real, at: top(0) }),
        };
        let class = |c: u32| jvm.classes[c as usize].statics_at;
        let field = |o: i64, i: u32| jvm.within(o, i);
        Ok(match ins {
            Ins::GetStatic(a, order, e) => return load(a, e, order, 0, Known::default()),
            Ins::PutStatic(a, order, e) => {
                return store(a, e, top(e.wide()), order, Known::default(), known(&[e.wide()]))
            }
            Ins::GetField(i, order, e) => return load(field(top(0), i)?, e, order, top(0), known(&[0])),
            Ins::PutField(i, order, e) => {
                let w = e.wide();
                return store(field(top(1 + w), i)?, e, top(w), order, known(&[1 + w]), known(&[w]));
            }
            Ins::GetElement(e) => {
                let e = jvm.each(top(1), e)?;
                return load(jvm.element(top(1), top(0), e)?, e, Order::Plain, top(1), known(&[0, 1]));
            }
            Ins::PutElement(e) => {
                let w = e.wide();
                let each = jvm.each(top(2 + w), e)?;
                let (at, v) = (jvm.element(top(2 + w), top(1 + w), each)?, top(w));
                let v = match e {
                    // A boolean array takes the lowest bit.
                    Element::Byte if &*jvm.class_of(top(2))?.name == "[Z" => v & 1,
                    Element::Reference | Element::Any if !jvm.takes(top(2), v)? => {
                        let what = match e {
                            // Only `arraycopy` has it so. Its first local is where it copies from.
                            Element::Any if jvm.flavour == Flavour::Art => {
                                let base = self.frames.last().map_or(0, |f| f.base as usize);
                                let at = self.slots[base + 1] + top(1) - self.slots[base + 3];
                                jvm.not_copied(at, v, top(2))?
                            }
                            _ if jvm.flavour == Flavour::Art => jvm.not_stored(v, top(2))?,
                            Element::Any => {
                                let base = self.frames.last().map_or(0, |f| f.base as usize);
                                jvm.no_copy(self.slots[base], top(2))?
                            }
                            _ => shown(&jvm.class_of(v)?.name),
                        };
                        return Err(jvm.flavour.no_store(what));
                    }
                    _ => v,
                };
                return store(at, each, v, Order::Plain, known(&[1 + w, 2 + w]), known(&[w]));
            }
            Ins::GetAt(..) | Ins::PutAt(..) if self.in_parts(jvm, ins)?.is_some() => Request::Own,
            Ins::GetAt(e, order) => {
                let e = jvm.field_at(top(1), top(0), e)?;
                return load(jvm.one_at(top(1), top(0), e)?, e, order, top(1), known(&[0, 1]));
            }
            Ins::PutAt(e, order) => {
                let e = jvm.field_at(top(2), top(1), e)?;
                return store(jvm.one_at(top(2), top(1), e)?, e, top(0), order, known(&[1, 2]), known(&[0]));
            }
            Ins::SwapAt(e, Swapping { tells, order, weak }) => {
                let (at, size) = (jvm.one_at(top(3), top(2), e)?, e.size());
                let (old, new) = (e.stored(top(1)), e.stored(top(0)));
                // Simple: what it expects counts as a part of its address.
                let (address, known) = (known(&[1, 2, 3]), known(&[0]));
                Request::Swap(Swap { at, size, old, new, order, weak, tells, address, known })
            }
            Ins::CopyChecks => match jvm.copies_at_once([4, 3, 2, 1, 0].map(top))? {
                Some(bytes) => Request::Peek(bytes),
                None => Request::Own,
            },
            Ins::Intern | Ins::Heard => {
                let Kind::Array(count) = jvm.object(top(1))?.kind else { return stop("a String without its bytes")? };
                Request::Peek(Bytes::At { from: jvm.bytes_of(top(1)), count })
            }
            // A class of a DEX file that is open.
            Ins::Define if top(3) == 0 && jvm.flavour == Flavour::Art => Request::Own,
            Ins::Define => {
                if top(3) == 0 {
                    return null();
                }
                let from = jvm.bytes_at(top(3), top(2), top(1))?;
                Request::Peek(Bytes::At { from, count: top(1) as u32 })
            }
            Ins::Agents(AgentAbout::Keeps) => Request::Peek(jvm.whole(top(1))?),
            Ins::Agents(AgentAbout::Reads(_) | AgentAbout::ForBoot) => Request::Peek(jvm.whole(top(0))?),
            Ins::Agents(AgentAbout::Answered) if top(0) != 0 => Request::Peek(jvm.whole(top(0))?),
            Ins::Agents(AgentAbout::Attach) => {
                Request::Attach { process: top(1), agent: jvm.literal(top(0))?.to_string() }
            }
            Ins::Agents(AgentAbout::Adds) => Request::HasAgent(jvm.literal(top(0))?.to_string()),
            Ins::Agents(AgentAbout::IsJvm) => Request::IsJvm(jvm.literal(top(0))?.to_string()),
            Ins::Agents(AgentAbout::CallsBack) => Request::CallsBack(jvm.literal(top(0))?.to_string()),
            Ins::Agents(AgentAbout::Jvms) => Request::Jvms,
            Ins::Agents(AgentAbout::Attached) => Request::Attached { process: top(1), agent: top(0) as u32 },
            Ins::Agents(AgentAbout::Changes) => Request::NewVersions,
            Ins::Last => Request::Last,
            Ins::Collect => Request::Collect,
            Ins::ListLock(true) => Request::Lock(crate::jvm::collect::LIST),
            Ins::ListLock(false) => Request::Unlock(crate::jvm::collect::LIST, MonitorActor::Call),
            Ins::Holds => Request::Holds(jvm.object(top(0))?.at),
            Ins::Fence => Request::Fence,
            Ins::LoadFence => Request::LoadFence,
            Ins::StoreFence(stays) => Request::StoreFence(stays),
            Ins::Enter => Request::TryLock(jvm.object(top(0))?.at, MonitorActor::Code),
            Ins::EnterBlocked => Request::Lock(top(0) as u64),
            Ins::Leave => Request::Unlock(jvm.object(top(0))?.at, MonitorActor::Code),
            Ins::InitEnter(c) => Request::TryLock(class(c), MonitorActor::Call),
            Ins::InitBegins(c) if jvm.classes[c as usize].init == Init::No => Request::Remember,
            Ins::LinkBegins => Request::Remember,
            Ins::InitEnds(_) | Ins::InitFails(_) | Ins::Links(_) | Ins::Keeps(..) | Ins::LinkFails(_) => {
                Request::Publish
            }
            Ins::InitLeave(c) => Request::Unlock(class(c), MonitorActor::Call),
            Ins::Return | Ins::ReturnValue | Ins::ReturnCut(_) | Ins::ReturnWide => match self.frames.last() {
                Some(f) if f.fences => Request::Fence,
                Some(f) if f.monitor != 0 => Request::Unlock(f.monitor as u64, MonitorActor::Code),
                // The interpreter for ARM or POWER: a barrier of stores, and then it leaves.
                Some(f) if ins == Ins::Return && self.fences_returns(jvm) && jvm.ends_behind_stores(f.method, f.at) => {
                    Request::StoreFence(crate::memory::hotspot::Stays::Return)
                }
                _ => Request::Own,
            },
            // Android's compiled code has one there as well.
            Ins::New(_) | Ins::NewArray(_)
                if self.fences_returns(jvm)
                    || jvm.returns_behind_stores && jvm.flavour == Flavour::Art && !self.makes_bare(jvm) =>
            {
                Request::StoreFence(crate::memory::hotspot::Stays::Made)
            }
            Ins::Wait(leaves) => Request::Wait { at: top(0) as u64, leaves },
            Ins::Again => Request::Again(top(0) as u64),
            Ins::TryAgain(leaves) => Request::TryAgain { at: top(0) as u64, leaves },
            Ins::TakeTold => Request::TakeList(crate::jvm::collect::TOLD),
            Ins::TakeFreed => Request::TakeFreed,
            Ins::SwapTold => {
                let [old, new] = [top(1), top(0)].map(|v| Element::Reference.stored(v));
                let (at, known) = (crate::jvm::collect::TOLD, Known::default());
                let (order, weak, tells, address) = (Swaps::Volatile, false, false, known);
                Request::Swap(Swap { at, size: 4, old, new, order, weak, tells, address, known })
            }
            Ins::SwapTime => {
                let (at, old, new, known) = (crate::jvm::collect::TIME, top(1), top(0), Known::default());
                let (order, weak, tells, address) = (Swaps::Volatile, false, true, known);
                Request::Swap(Swap { at, size: 8, old, new, order, weak, tells, address, known })
            }
            Ins::Notify(all) => Request::Notify { at: top(0) as u64, all },
            Ins::Woken(heeds) => Request::Woken { at: top(2) as u64, heeds, until: deadline() },
            Ins::Park => Request::Park(deadline()),
            Ins::Sleep => match deadline() {
                Some(d) => Request::Sleep(d),
                None => return stop("a sleep without an end")?,
            },
            Ins::Now(Now::Nanos) => Request::Clock(Clock::Monotonic),
            Ins::Now(_) => Request::Clock(Clock::Real),
            Ins::Counts { .. } if jvm.times_waits => Request::Clock(Clock::Monotonic),
            Ins::Waited if jvm.waits.get(&top(0)).is_some_and(|w| w.iter().any(|w| w.since.is_some())) => {
                Request::Clock(Clock::Monotonic)
            }
            Ins::Until(u) => match u.from(&self.slots, jvm) {
                (Some(d), true) => Request::Clock(d.clock),
                _ => Request::Own,
            },
            Ins::AsLength => match deadline() {
                Some(d) if d.clock == Clock::Real => Request::Length(d.at),
                _ => Request::Own,
            },
            Ins::Unpark | Ins::Interrupt => match jvm.threads.get(top(0)) {
                None => Request::Own,
                Some(t) if ins == Ins::Unpark => Request::Unpark(t),
                Some(t) => Request::Interrupt(t),
            },
            Ins::ClearInterrupt => Request::ClearInterrupt,
            Ins::IdentityHash if (jvm.biases_monitors() || jvm.flavour == Flavour::Art) && top(0) != 0 => {
                Request::Unbias(jvm.object(top(0))?.at)
            }
            Ins::ThrowInto | Ins::Suspend(_) => match (jvm.threads.get(top((ins == Ins::ThrowInto) as usize)), ins) {
                (None, _) => Request::Own,
                (Some(t), Ins::Suspend(on)) => Request::Suspend { thread: t, on },
                (Some(t), _) => Request::ThrowInto { thread: t, error: top(0) },
            },
            Ins::Look => match jvm.threads.get(top(2)) {
                None => Request::Own,
                Some(t) => Request::Look { thread: t, about: top(1) },
            },
            Ins::Report => {
                let ids = match top(3) {
                    0 => None,
                    ids => {
                        let Kind::Array(count) = jvm.object(ids)?.kind else { return stop("numbers in no array")? };
                        Some((ids as u64 + jvm.first(Element::Wide), count))
                    }
                };
                Request::Report(Report::Some { ids, depth: top(2), monitors: top(1) != 0, locks: top(0) != 0 })
            }
            Ins::Circles => Request::Report(Report::Circles { locks: top(0) != 0 }),
            Ins::Snapshot => Request::Report(Report::Snapshot { thread: top(0) }),
            Ins::OpenNumbers => Request::OpenNumbers,
            Ins::MostOpen => Request::MostOpen,
            Ins::Spent { bytes } => Request::Spent { of: top(1), bytes },
            Ins::LookInside => match jvm.threads.get(top(2)) {
                None => Request::Own,
                Some(t) => Request::LookInside { thread: t, session: top(1), error: top(0) },
            },
            Ins::Spawn => Request::Spawn(top(0)),
            Ins::Sys(s) => return s.request(jvm, &self.slots),
            Ins::Zip(z) => return z.request(jvm, &self.slots),
            Ins::Letters(l) => return l.request(jvm, &self.slots),
            Ins::Charsets(c) => return c.request(jvm, &self.slots),
            Ins::Bionic(b) => return b.request(jvm, &self.slots),
            Ins::Expat(e) => return e.request(jvm, &self.slots),
            Ins::ShapeOf => return jvm.asks_shape(&self.slots),
            Ins::Regex(r) => return r.request(jvm, &self.slots),
            Ins::Crypto(c) => return c.request(jvm, &self.slots),
            Ins::Dexes(d) => return d.request(jvm, &self.slots),
            Ins::Debugs(d) => return Ok(d.request()),
            Ins::ZipFiles(z) => return z.request(jvm, &self.slots),
            Ins::Sum(s) => return s.request(jvm, &self.slots),
            Ins::Row(r) => {
                return r.request(jvm, &self.slots, self.frames.last().is_some_and(|f| jvm.takes_whole(f.method)))
            }
            Ins::Scan(s) => return s.request(jvm, &self.slots),
            Ins::SameText(s) => return s.request(jvm, &self.slots),
            Ins::StringPart(s, _) => return s.request(jvm, &self.slots),
            Ins::Text(t) => return t.request(jvm, &self.slots),
            Ins::StoreBytes => Request::Own,
            Ins::Free | Ins::Resize => {
                let at = top((self.instruction(jvm) == Ins::Resize) as usize) as u64;
                match jvm.fault_of_free(at) {
                    Some(_) if at != 0 => Request::BadFree(at),
                    _ if jvm.reuses_native() => Request::Fence,
                    _ => Request::Own,
                }
            }
            Ins::Allocate if jvm.reuses_native() => Request::Fence,
            Ins::Send => {
                let Kind::Array(count) = jvm.object(top(0))?.kind else { return stop("a send of no array")? };
                let bytes = Bytes::At { from: jvm.bytes_of(top(0)), count };
                Request::Send { machine: top(2) as u32, port: top(1) as u32, bytes }
            }
            Ins::Receive => Request::Receive { port: top(0) as u32 },
            Ins::Native | Ins::Foreign(_) if jvm.is_played(ins, self) => Request::Native,
            Ins::Stop(i) => return stop(jvm.texts[i as usize].clone())?,
            _ => Request::Own,
        })
    }

    /// Where the innermost frame handles the exception, if it does. Or the class whose loader has to be asked first,
    /// and where the handler for it is.
    fn handler(&self, jvm: &Jvm, exception: i64) -> Result<Option<u32>, (String, u32)> {
        // A frame that stands before its first instruction, as a native method's, has no handler: none reaches so far.
        self.frames.last().map_or(Ok(None), |f| self.handler_in(jvm, f, f.at.wrapping_sub(1), exception))
    }

    /// The same for a frame that stands there.
    fn handler_in(&self, jvm: &Jvm, f: &Frame, at: u32, exception: i64) -> Result<Option<u32>, (String, u32)> {
        let Ok(class) = jvm.class_of(exception) else { return Ok(None) };
        let m = &jvm.methods[f.method as usize];
        let loader = jvm.loader_of(m.class);
        for h in m.handlers.iter().filter(|h| h.from <= at && at < h.to) {
            let is = match &h.class {
                None => true,
                // By name: whatever the exception is of has been loaded, so no class needs to be looked for.
                Some(n) if loader == 0 => class.all.iter().any(|c| jvm.classes[*c as usize].name == *n),
                Some(n) => {
                    let n = seen_by(loader, n);
                    match jvm.class_names.get(n.as_str()) {
                        Some(c) => class.all.contains(c),
                        None => return Err((n, h.at)),
                    }
                }
            };
            if is {
                return Ok(Some(h.at));
            }
        }
        Ok(None)
    }

    /// If the thread's next step is to throw something: that, and which frame of a program's or the JDK's has a handler for it,
    /// and where that is.
    pub fn throws(&self, jvm: &Jvm) -> Option<(i64, Option<(usize, u32)>)> {
        let last = self.frames.last()?;
        let stands = self.first.is_none() && self.slots.known(0).open().is_none();
        let is_throw = jvm.methods[last.method as usize].code.get(last.at as usize) == Some(&Ins::Throw);
        let e = (stands && is_throw).then(|| self.top(0))?;
        let all = self.frames.iter().enumerate().rev().filter(|f| jvm.is_told(f.1.method, true));
        let mut all = all.map(|(n, f)| (n, f, if n + 1 == self.frames.len() { f.at } else { f.at.saturating_sub(1) }));
        Some((e, all.find_map(|(n, f, at)| Some((n, self.handler_in(jvm, f, at, e).ok()??)))))
    }

    /// The names of the classes that the thread is defining, all but the innermost.
    fn defines(&self, jvm: &Jvm) -> Vec<String> {
        let calls = self.frames.windows(2).filter(|f| {
            let at = (f[0].at as usize).checked_sub(1);
            at.and_then(|at| jvm.methods[f[0].method as usize].code.get(at)) == Some(&Ins::Defined)
        });
        let texts = calls.map(|f| self.slots[f[1].base as usize - 2] as usize);
        texts.map(|t| jvm.texts[t].clone()).collect()
    }

    /// Calls a method where it stands, between two instructions, for a debugger. None: it is within one. What it gives has
    /// to be given back.
    pub fn asked(&mut self, jvm: &mut Jvm, method: u32, arguments: &[i64]) -> Option<Option<Ins>> {
        if self.first.is_some() || self.frames.is_empty() {
            return None;
        }
        self.slots.extend(arguments.iter().copied());
        self.call(jvm, method).ok()?;
        Some(self.found.take())
    }

    /// That one is done with, and all is as it was before.
    pub fn answered(&mut self, found: Option<Ins>) {
        let f = self.frames.pop().expect("it was called");
        self.slots.truncate(f.base as usize);
        self.found = found;
    }

    pub(crate) fn call(&mut self, jvm: &mut Jvm, method: u32) -> Result<(), Trouble> {
        if jvm.methods[method as usize].code.is_empty() {
            jvm.translate(method)?;
        }
        let own = jvm.instead_of(method, || self.runs(jvm) == crate::memory::hotspot::Runs::Compiled);
        self.enter(jvm, own.unwrap_or(method))
    }

    /// The same by the method's own code, whatever may be in its place.
    fn enter(&mut self, jvm: &mut Jvm, method: u32) -> Result<(), Trouble> {
        let method = jvm.versions.get(&(method, 0)).copied().unwrap_or(method);
        let below = self.enough_stack(jvm, method)?;
        self.enter_above(jvm, method, below)
    }

    fn enter_above(&mut self, jvm: &Jvm, method: u32, below: u32) -> Result<(), Trouble> {
        let m = &jvm.methods[method as usize];
        let base = self.slots.len() - m.arguments as usize;
        let synchronized = m.flags & 0x20 != 0 && m.member.is_some();
        let monitor = match (synchronized, m.flags & 0x8 != 0) {
            (false, _) => 0,
            (true, false) => self.slots[base],
            (true, true) => jvm.classes[m.class as usize].mirror,
        };
        if synchronized && monitor == 0 {
            return Err(
                Stop(format!("the static synchronized method {}: its class has no Class object", m.name)).into()
            );
        }
        // HotSpot's interpreter calls a native method through the wrapper though a compiler would have it in place, but
        // for the few that it has code of its own for. Only where the program's own method calls it: the JDK's code
        // between may be compiled when the program's isn't yet, so there both can be, and the one with no barrier stays.
        let is_called_by_the_program = || {
            self.frames.last().is_some_and(|f| {
                let by = &jvm.methods[f.method as usize];
                by.member.is_some() && !jvm.is_jdks(by.class) && !jvm.compiled.contains_key(&f.method)
            })
        };
        let fences = m.fences
            || m.flags & crate::jvm::link::NATIVE != 0
                && jvm.flavour.fences_calls_of_native_methods
                && !INTERPRETERS_OWN.iter().any(|own| m.name.starts_with(own))
                && is_called_by_the_program();
        self.slots.fill_up(base + m.locals as usize);
        self.frames.push(Frame {
            method,
            at: 0,
            base: base as u32,
            below,
            monitor,
            enters: synchronized,
            again: false,
            fences,
        });
        Ok(())
    }

    /// The load that has to be done before the instruction can: it needs the value, and that was left open. What moves a
    /// value, or stores it, doesn't need it.
    fn waits_for(&self, jvm: &Jvm, ins: Ins) -> Option<u64> {
        let slot = |t: Ty| 1 + t.wide() as usize;
        let last = |n: usize| 0..n;
        // Where it has to be known, counted from the top.
        let needs = match ins {
            Ins::Const(_) | Ins::ConstWide(_) | Ins::Local(_) | Ins::LocalWide(_) => last(0),
            Ins::SetLocal(_) | Ins::SetLocalWide(_) | Ins::Pop(_) | Ins::Dup(..) | Ins::Swap => last(0),
            Ins::Goto(_) | Ins::Jsr(_) | Ins::New(_) | Ins::Own(_) | Ins::GetStatic(..) | Ins::PutStatic(..) => last(0),
            // What it finds goes by names. But null is of every type, whatever that is, so there it finds nothing.
            Ins::Find(r) if matches!(jvm.refs[r as usize], Ref::Cast(_) | Ref::InstanceOf(_)) => last(1),
            Ins::Find(_) | Ins::Fence | Ins::LoadFence | Ins::StoreFence(_) | Ins::CurrentThread => last(0),
            Ins::Return | Ins::ReturnValue | Ins::ReturnWide => last(0),
            // A division by 0 throws: that is a branch, on what it is divided by. What is divided can come later.
            Ins::Do(t @ (Ty::Int | Ty::Long), Do::Div | Do::Rem) => last(slot(t)),
            Ins::Do(..) | Ins::Compare(..) | Ins::Neg(_) | Ins::Convert(..) | Ins::Narrow(_) | Ins::Inc(..) => last(0),
            Ins::IsSame => last(0),
            Ins::If(..) | Ins::Switch(_) | Ins::ReturnCut(_) => last(1),
            Ins::Unless(check, _) => last(check.takes()),
            Ins::Trap(_) => last(0),
            Ins::NewArray(_) | Ins::Length | Ins::Cast(_) | Ins::InstanceOf(_) | Ins::Throw => last(1),
            Ins::GetField(..) => last(1),
            Ins::IfTwo(..) | Ins::AreOfValues | Ins::GetElement(_) | Ins::GetAt(..) => last(2),
            // The object, and not the value.
            Ins::PutField(_, _, e) => 1 + e.wide()..2 + e.wide(),
            // The type of a reference is looked at, and a boolean is cut: a byte isn't, once its array is seen to be of bytes.
            Ins::PutElement(Element::Byte) if self.slots.known(2).open().is_none() && !self.is_of_booleans(jvm, 2) => {
                1..3
            }
            Ins::PutElement(e @ (Element::Reference | Element::Any | Element::Byte)) => last(3 + e.wide()),
            Ins::PutElement(e) => 1 + e.wide()..3 + e.wide(),
            Ins::PutAt(..) => 1..3,
            Ins::GetVector(..) => last(2),
            // The values can come later but for these, which are looked at.
            Ins::PutVector(e @ (Element::Reference | Element::Byte), n) => last(n as usize * (1 + e.wide()) + 2),
            Ins::PutVector(e, n) => n as usize * (1 + e.wide())..n as usize * (1 + e.wide()) + 2,
            Ins::SwapAt(..) => 1..4,
            Ins::Enter | Ins::Leave => last(1),
            Ins::Sum(s) => last(s.needs()),
            Ins::Row(r) => r.needs(&self.slots),
            Ins::Scan(s) => last(s.needs(&self.slots)),
            Ins::SameText(s) => last(s.needs()),
            Ins::StringPart(s, _) => last(s.needs()),
            Ins::Calculate(..) => last(0),
            Ins::Text(t) => t.needs(),
            Ins::Now(Now::Since) => last(1),
            Ins::Now(_) => last(0),
            // Its object: for its class, its monitor, or as it mustn't be null.
            Ins::Call(m)
            | Ins::CallDirect(m)
            | Ins::CallDirectIn(m, _)
            | Ins::CallVirtual(_, m)
            | Ins::CallInterface(_, m, _) => {
                let m = &jvm.methods[m as usize];
                let n = m.arguments as usize;
                let looks = m.flags & 0x8 == 0 && n > 0;
                n - looks as usize..n
            }
            _ => return self.slots.first_open(),
        };
        needs.into_iter().find_map(|n| self.slots.known(n).open())
    }

    /// Whether the operand is an array of booleans. Of null it says so: nothing is stored then.
    fn is_of_booleans(&self, jvm: &Jvm, operand: usize) -> bool {
        jvm.class_of(self.top(operand)).map_or(true, |c| &*c.name == "[Z")
    }

    /// Whether the thread is in compiled code that makes an object here without a barrier of its own.
    fn makes_bare(&self, jvm: &Jvm) -> bool {
        let here = self.frames.last().and_then(|f| Some((jvm.compiled.get(&f.method)?, f.at)));
        here.is_some_and(|(c, at)| c.bare.contains(&at))
    }

    fn fences_returns(&self, jvm: &Jvm) -> bool {
        jvm.returns_behind_stores && self.runs(jvm) != crate::memory::hotspot::Runs::Compiled
    }

    fn load(&mut self, name: String) {
        let l = Loading { name, place: 0, file: None, ahead: false };
        self.first = Some(First::Load { classes: vec![l], stage: Stage::Open });
    }

    /// The String of this text if there is one; if not, makes it, and the instruction comes again.
    pub(crate) fn text(&mut self, jvm: &mut Jvm, text: &str) -> Result<Option<i64>, Trouble> {
        if let Some(s) = jvm.interned.get(text).copied() {
            jvm.interned_by_call.remove(&s);
            return Ok(Some(s));
        }
        // The JVM's own texts always have room: what it says when there is none is one of them.
        if jvm.methods[self.frame().method as usize].member.is_some() {
            jvm.room(64 + 2 * text.len() as u64)?;
        }
        match jvm.tells_of_wide_texts(text) {
            Ok(None) => {}
            Ok(Some((at, flag))) => {
                self.first = Some(First::TellOfWide { at, flag });
                self.frame().at -= 1;
                return Ok(None);
            }
            Err(class) => {
                self.load(class);
                self.frame().at -= 1;
                return Ok(None);
            }
        }
        match jvm.new_text(text)? {
            Ok((at, bytes)) => self.first = Some(First::Fill { at, bytes, text: Some(text.into()) }),
            Err(class) => self.load(class),
        }
        self.frame().at -= 1;
        Ok(None)
    }

    pub fn done(&mut self, jvm: &mut Jvm, t: u32, answer: Answer) -> Result<(), Stop> {
        self.slots.begin(answer.known());
        let done = self.step(jvm, t, answer);
        self.slots.end();
        done
    }

    fn step(&mut self, jvm: &mut Jvm, t: u32, answer: Answer) -> Result<(), Stop> {
        let stood = self.frames.last().map(|f| (self.frames.len(), f.at));
        let found = self.found;
        let mut done = self.execute(jvm, t, answer);
        // The JVM's own methods can always be called, and what it calls them for may itself be at the end of the stack.
        while let Err(trouble) = done {
            let m = match trouble {
                Trouble::Stop(s) => {
                    // It still stands before what isn't modelled.
                    if let Some((n, at)) = stood.filter(|s| s.0 == self.frames.len()) {
                        self.frames[n - 1].at = at;
                    }
                    return Err(s);
                }
                Trouble::Room(size) => {
                    let (n, at) = stood.expect("a frame that makes something");
                    self.frames[n - 1].at = at;
                    self.found = found;
                    self.first = Some(First::Room(size));
                    return Ok(());
                }
                Trouble::Throw(class, None) if class == "java/lang/NullPointerException" => {
                    let at = stood.filter(|s| s.0 == self.frames.len()).map(|s| s.1);
                    let says = self.frames.last().and_then(|f| jvm.null_on_android(f.method, at.unwrap_or(f.at)));
                    jvm.thrower(class, says)
                }
                Trouble::Throw(class, message) => jvm.thrower(class, message),
                Trouble::Exhausted(message) => jvm.exhausted(message),
                Trouble::Overflow(m) => {
                    self.slots.push(m as i64);
                    jvm.overflowed(false, &self.overflow_says())
                }
                Trouble::Delayed => {
                    self.slots.push(0);
                    jvm.overflowed(true, &self.overflow_says())
                }
                Trouble::First(m) => {
                    self.frame().again = true;
                    m
                }
                Trouble::Do(m) => m,
            };
            done = self.call(jvm, m);
        }
        Ok(())
    }

    fn of_two(&mut self, ty: Ty, what: Do) -> Result<i64, ByZero> {
        let shift = matches!(what, Do::Shl | Do::Shr | Do::Ushr);
        let b = self.pop_of(if shift { Ty::Int } else { ty });
        let a = self.pop_of(ty);
        calculated(self.slots.nans, ty, what, a, b)
    }

    /// The instructions that need nothing but the thread's slots and always go well. False: it is another one, and nothing has
    /// happened. `at` is the next one already.
    // Else it isn't, as `moves` is there twice: with a memory that asks, and without.
    #[inline(always)]
    fn only_moves(&mut self, jvm: &Jvm, ins: Ins, base: usize, at: &mut u32) -> bool {
        match ins {
            Ins::Const(v) => self.slots.push(v),
            Ins::ConstWide(v) => self.push_of(true, v),
            Ins::Local(i) => {
                let v = self.slots.take(base + i as usize);
                self.slots.push(v);
            }
            Ins::LocalWide(i) => {
                let v = self.slots.take(base + i as usize);
                self.push_of(true, v);
            }
            Ins::SetLocal(i) => {
                let v = self.pop();
                self.slots.set(base + i as usize, v);
            }
            Ins::SetLocalWide(i) => {
                let v = self.pop_of(Ty::Long);
                self.slots.set(base + i as usize, v);
                // The other half: what was there is no local any more.
                self.slots.set(base + i as usize + 1, 0);
            }
            Ins::Inc(i, by) => {
                let v = self.slots.take(base + i as usize);
                self.slots.set(base + i as usize, (v as i32).wrapping_add(by as i32) as i64);
            }
            Ins::Do(ty, what) if !matches!(what, Do::Div | Do::Rem) || self.top(ty.wide() as usize) != 0 => {
                let v = self.of_two(ty, what).expect("only a division by 0 can fail");
                self.push_of(ty.wide(), v);
            }
            Ins::Neg(ty) => {
                let v = self.pop_of(ty);
                self.push_of(ty.wide(), negated(ty, v));
            }
            Ins::Convert(from, to) => {
                let v = self.pop_of(from);
                self.push_of(to.wide(), converted(from, to, v));
            }
            Ins::Narrow(n) => {
                let v = self.pop();
                self.slots.push(narrowed(n, v));
            }
            Ins::IsSame => {
                let (b, a) = (self.pop(), self.pop());
                self.slots.push((a == b) as i64);
            }
            Ins::Compare(ty, otherwise) => {
                let (b, a) = (self.pop_of(ty), self.pop_of(ty));
                self.slots.push(compared(ty, otherwise, a, b));
            }
            Ins::If(c, to) => {
                if holds(c, self.pop(), 0) {
                    *at = to;
                }
            }
            Ins::IfTwo(c, to) => {
                let (b, a) = (self.pop(), self.pop());
                if holds(c, a, b) {
                    *at = to;
                }
            }
            Ins::Goto(to) => *at = to,
            Ins::Switch(i) => {
                let v = self.pop() as i32;
                let s = &jvm.switches[i as usize];
                let to = s.cases.binary_search_by_key(&v, |c| c.0).map_or(s.other, |i| s.cases[i].1);
                *at = to;
            }
            Ins::Pop(n) => self.drop(n as usize),
            Ins::Dup(n, under) => self.slots.duplicate(n as usize, under as usize),
            Ins::Swap => self.slots.swap(),
            Ins::CurrentThread => self.slots.push(self.current),
            Ins::CurrentCarrier => self.slots.push(self.object),
            Ins::Calculate(c, asks) => {
                let (n, wide) = c.shape();
                let from = self.slots.len() - n;
                (from..from + n).for_each(|i| {
                    self.slots.take(i);
                });
                let v = c.of(asks, &self.slots[from..]);
                self.slots.truncate(from);
                self.push_of(wide && !asks, v);
            }
            _ => return false,
        }
        true
    }

    /// A load, a plain store, or one that only looks at an object or its class. False: it is another instruction, or it throws,
    /// or memory has more than one way to do it; and nothing has happened.
    #[inline]
    fn only_loads_or_stores(&mut self, jvm: &Jvm, ins: Ins, memory: &mut impl AtOnce) -> bool {
        let (takes, at, e) = match ins {
            Ins::GetStatic(a, _, e) => (0, a, e),
            Ins::GetField(i, _, e) => match jvm.within(self.top(0), i) {
                Ok(at) => (1, at, e),
                Err(_) => return false,
            },
            Ins::GetElement(e) => {
                let array = self.top(1);
                let Ok((at, each)) = jvm.each(array, e).and_then(|e| Ok((jvm.element(array, self.top(0), e)?, e)))
                else {
                    return false;
                };
                if e == Element::Any {
                    let Some(v) =
                        memory.loads(jvm, at, each.size()).filter(|_| each.size() < 8 || jvm.width != Width::Bits32)
                    else {
                        return false;
                    };
                    self.drop(2);
                    self.slots.push(each.loaded(v));
                    return true;
                }
                (2, at, e)
            }
            Ins::Length => {
                let Ok(n) = jvm.length(self.top(0)) else { return false };
                self.drop(1);
                self.slots.push(n);
                return true;
            }
            Ins::Cast(k) => {
                let o = self.top(0);
                return o == 0 || jvm.object(o).is_ok_and(|o| jvm.is_a(o.class, k));
            }
            Ins::PutStatic(_, Order::Plain, e) => return self.only_stores(jvm, ins, 1 + e.wide(), memory),
            Ins::PutField(_, Order::Plain, e) => return self.only_stores(jvm, ins, 2 + e.wide(), memory),
            Ins::PutElement(e) if e != Element::Any => return self.only_stores(jvm, ins, 3 + e.wide(), memory),
            Ins::GetAt(e, _) => {
                // In parts it asks for nothing yet.
                let Ok(Request::Load { at, size, .. }) = self.machine(jvm, ins) else { return false };
                let Ok(e) = jvm.field_at(self.top(1), self.top(0), e) else { return false };
                if size == 8 && jvm.width == Width::Bits32 {
                    return false;
                }
                let Some(v) = memory.loads(jvm, at, size) else { return false };
                self.drop(2);
                self.slots.push(e.loaded(v));
                return true;
            }
            Ins::PutAt(_, order) if order != Order::Volatile => return self.only_stores(jvm, ins, 3, memory),
            _ => return false,
        };
        if e.size() == 8 && jvm.width == Width::Bits32 {
            return false;
        }
        let Some(v) = memory.loads(jvm, at, e.size()) else { return false };
        self.drop(takes);
        self.push_of(e == Element::Wide, e.loaded(v));
        true
    }

    /// A step of an instruction that loads or stores one after the other, and whether it is through. None: nothing has happened.
    fn only_scans(&mut self, jvm: &Jvm, ins: Ins, memory: &mut impl AtOnce) -> Option<bool> {
        let asked = match ins {
            Ins::Scan(s) => s.request(jvm, &self.slots),
            Ins::Sum(s @ Sum::Take(_)) => s.request(jvm, &self.slots),
            Ins::SameText(s) => s.request(jvm, &self.slots),
            Ins::StringPart(s, _) => s.request(jvm, &self.slots),
            Ins::Text(t) => t.request(jvm, &self.slots),
            // All of it at once is one access of its own.
            Ins::Row(r) if !jvm.takes_whole(self.frame().method) => r.request(jvm, &self.slots, false),
            _ => return None,
        };
        let answer = match asked.as_ref().ok()? {
            r if jvm.halves(ins, r) => return None,
            Request::Load { at, size, .. } => Answer::Read(memory.loads(jvm, *at, *size)?, Known::default()),
            // Where there is no such character it goes on elsewhere.
            Request::Own if matches!(ins, Ins::StringPart(..)) => return None,
            Request::Own => Answer::Own,
            Request::Store { at, size, value, .. } if memory.stores(jvm, *at, *size, *value) => Answer::Done,
            _ => return None,
        };
        let done = match ins {
            Ins::Scan(s) => s.done(jvm, &mut self.slots, answer),
            Ins::Sum(s) => s.done(jvm, &mut self.slots, asked.ok()?, answer),
            Ins::SameText(s) => s.done(jvm, &mut self.slots, answer),
            Ins::StringPart(s, _) => s.done(jvm, &mut self.slots, answer).map(|t| t == Then::Through),
            Ins::Text(t) => t.done(jvm, &mut self.slots, answer),
            Ins::Row(r) => r.done(jvm, &mut self.slots, answer, false),
            _ => return None,
        };
        Some(done.unwrap_or_else(|_| unreachable!("it knew what to load or store")))
    }

    /// The next of some stores that an instruction left to do.
    fn only_stores_the_next(&mut self, jvm: &Jvm, memory: &mut impl AtOnce) -> bool {
        let Some(First::Stores { at, bytes, size, .. }) = &self.first else { return false };
        let is_done = memory.stores(jvm, *at, *size, First::value_of(bytes, *size));
        if is_done {
            self.stored_the_next(jvm);
        }
        is_done
    }

    /// Those that are left come next.
    fn stored_the_next(&mut self, jvm: &Jvm) {
        let Some(First::Stores { at, bytes, size, then }) = &mut self.first else { return };
        *at += *size as u64;
        bytes.truncate(bytes.len() - *size as usize);
        if bytes.is_empty() {
            let (next, size, then) = (then.pop(), *size, std::mem::take(then));
            self.first = None;
            if let Some((at, bytes)) = next {
                self.stores(jvm, at, bytes, size);
                if let Some(First::Stores { then: t, .. }) = &mut self.first {
                    *t = then;
                }
            }
        }
    }

    fn only_stores(&mut self, jvm: &Jvm, ins: Ins, takes: usize, memory: &mut impl AtOnce) -> bool {
        let done = match self.machine(jvm, ins) {
            Ok(r) if jvm.halves(ins, &r) => false,
            Ok(Request::Store { at, size, value, .. }) => memory.stores(jvm, at, size, value),
            _ => false,
        };
        if done {
            self.drop(takes);
        }
        done
    }

    /// The method whose place this code has takes over from its beginning.
    fn goes_to_java(&mut self, jvm: &mut Jvm, method: u32) -> Result<(), Trouble> {
        let base = self.frame().base as usize;
        self.frames.pop();
        self.slots.truncate(base + jvm.methods[method as usize].arguments as usize);
        self.enter(jvm, method)
    }

    /// Leaves the method, with what the instruction returns.
    fn returns(&mut self, ins: Ins, base: usize) {
        let given = match ins {
            Ins::ReturnCut(e) => Some((false, e.cut(self.pop()))),
            Ins::ReturnValue => Some((false, self.pop())),
            Ins::ReturnWide => Some((true, self.pop_of(Ty::Long))),
            _ => None,
        };
        self.slots.truncate(base);
        self.frames.pop();
        match given {
            Some((wide, v)) => self.push_of(wide, v),
            None => {
                if let Some(f) = self.frames.last_mut() {
                    f.at -= std::mem::take(&mut f.again) as u32;
                }
            }
        }
    }

    /// Some more that ask nothing of the machine, and may leave the method: a call of one that is ready to run, or a return, where
    /// nothing else comes with it: no lock, no fence, and enough of the stack. `at` is the next
    /// instruction. It gives how many steps it did, up to so many: 0 if nothing has happened.
    fn goes_on(&mut self, jvm: &mut Jvm, ins: Ins, at: u32, most: u64, memory: &mut impl AtOnce) -> u64 {
        if let Ins::New(_) | Ins::NewArray(_) = ins {
            return (memory.makes_objects() && self.makes_one(jvm, ins, at)) as u64;
        }
        if ins == Ins::PutElement(Element::Any) && !self.fails && self.reserved.is_none() {
            if !self.only_stores(jvm, ins, 3, memory) {
                return 0;
            }
            self.frame().at = at;
            self.counts_on(jvm);
            return 1 + self.copies_many(jvm, at, most - 1, memory);
        }
        // A volatile store, and the step behind it.
        let takes = match ins {
            Ins::PutStatic(_, Order::Volatile, e) => 1 + e.wide(),
            Ins::PutField(_, Order::Volatile, e) => 2 + e.wide(),
            Ins::PutAt(_, Order::Volatile) => 3,
            _ => 0,
        };
        if takes > 0 {
            if self.fails || self.reserved.is_some() || !self.only_stores(jvm, ins, takes, memory) {
                return 0;
            }
            self.frame().at = at;
            let is_through = most > 1 && memory.has_nothing_to_fence();
            self.first = (!is_through).then_some(First::Volatile);
            return 1 + is_through as u64;
        }
        if let Ins::CopyNext(by, body) = ins {
            self.frame().at = at;
            self.copies_on(by as i64, body);
            return 1 + self.copies_many(jvm, at - 1, most - 1, memory);
        }
        self.goes_on_by_one(jvm, ins, at, memory) as u64
    }

    /// A new object or array, if there is room for it and nothing comes with it.
    fn makes_one(&mut self, jvm: &mut Jvm, ins: Ins, at: u32) -> bool {
        if self.fails || self.reserved.is_some() || self.fences_returns(jvm) {
            return false;
        }
        let o = match ins {
            Ins::New(c) => {
                let size = jvm.classes[c as usize].size as u64;
                if jvm.room(size).is_err() {
                    return false;
                }
                jvm.make(c, size, Kind::Instance)
            }
            Ins::NewArray(c) => {
                let n = self.top(0);
                if n < 0 || jvm.room_for_array(c, n).is_err() {
                    return false;
                }
                self.drop(1);
                jvm.make_array(c, n as u32)
            }
            _ => return false,
        };
        self.slots.push(o);
        self.frame().at = at;
        true
    }

    /// Behind [`Ins::CopyNext`], which is at this place, or a store that did the same: the elements that come next but for the last, as far
    /// as so many steps do them, all at once. It gives how many steps that is, two for each.
    fn copies_many(&mut self, jvm: &Jvm, at: u32, most: u64, memory: &mut impl AtOnce) -> u64 {
        let f = self.frame();
        let (base, now) = (f.base as usize, f.at);
        let Ins::CopyNext(by, body) = jvm.methods[f.method as usize].code[at as usize] else { return 0 };
        if now != body {
            return 0;
        }
        let [from, from_at, to, to_at, n, i] = [0, 1, 2, 3, 4, 5].map(|l| self.slots[base + l]);
        let left = if by > 0 { n - 1 - i } else { i };
        let count = left.min((most / 2) as i64);
        let (Ok(a), Ok(b)) = (jvm.class_of(from), jvm.class_of(to)) else { return 0 };
        let size = a.each.size();
        // Another array of references may not take each of them.
        let is_same = a.each == b.each && (a.each != Element::Reference || a.name == b.name);
        if count < 2 || !is_same || size == 8 && jvm.width == Width::Bits32 {
            return 0;
        }
        let first = if by > 0 { i } else { i + 1 - count };
        let place = |array, begins| jvm.element(array, begins + first, a.each);
        let (Ok(from), Ok(to)) = (place(from, from_at), place(to, to_at)) else { return 0 };
        if !memory.copies(from, to, count as u64 * size as u64) {
            return 0;
        }
        self.drop(4);
        self.slots.end();
        self.copies_on(by as i64 * count, body);
        2 * count as u64
    }

    fn goes_on_by_one(&mut self, jvm: &Jvm, ins: Ins, at: u32, memory: &mut impl AtOnce) -> bool {
        if self.reserved.is_some() || self.fails {
            return false;
        }
        let base = self.frame().base as usize;
        match ins {
            Ins::StoreFence(_) if memory.has_ordered_stores() => {
                self.frame().at = at;
                return true;
            }
            Ins::Fence if memory.has_nothing_to_fence() => {
                self.frame().at = at;
                return true;
            }
            _ if ins.returns() && self.frame().fences => {
                // Then it comes to the return again.
                let f = self.frame();
                (f.fences, f.at) = (!memory.has_nothing_to_fence(), at - 1);
                return !f.fences;
            }
            Ins::InstanceOf(k) => {
                let o = self.top(0);
                let is = match jvm.object(o) {
                    _ if o == 0 => false,
                    Ok(o) => jvm.is_a(o.class, k),
                    Err(_) => return false,
                };
                self.drop(1);
                self.slots.push(is as i64);
                self.frame().at = at;
                return true;
            }
            Ins::FieldAt => {
                let Ok(c) = jvm.class_of(self.top(1)) else { return false };
                let of = c.fields[self.top(0) as usize - 1].at as i64;
                self.drop(2);
                self.slots.push(of);
                self.frame().at = at;
                return true;
            }
            Ins::IsArray | Ins::IsInterface | Ins::IsPrimitive => {
                let Ok(c) = jvm.mirrored(self.top(0)) else { return false };
                self.drop(1);
                self.slots.push(jvm.classes[c as usize].is(ins) as i64);
                self.frame().at = at;
                return true;
            }
            Ins::Captured => {
                let Ok(Kind::Lambda(v)) = jvm.object(self.slots[base]).map(|o| &o.kind) else { return false };
                self.slots.extend(v.iter().copied());
                self.frame().at = at;
                return true;
            }
            Ins::CopyChecks => {
                let of = [4, 3, 2, 1, 0].map(|i| self.top(i));
                let [from, from_at, to, to_at, n] = of;
                let is_by_element = matches!(jvm.copies_at_once(of), Ok(None));
                if !is_by_element || jvm.copy_checks(from, from_at, to, to_at, n).is_err() {
                    return false;
                }
                self.drop(5);
                self.slots.push((from == to && from_at < to_at) as i64);
                self.frame().at = at;
                return true;
            }
            Ins::CopiesByVector if jvm.way_of(Intrinsic::ArrayCopy) != Way::Vector => {
                self.slots.push(0);
                self.frame().at = at;
                return true;
            }
            Ins::UnlessFinalized => {
                let Ok(c) = jvm.class_of(self.slots[base]) else { return false };
                if jvm.choices.finalization && c.finalizes {
                    self.frame().at = at;
                    return true;
                }
                let [.., to, _] = &self.frames[..] else { return false };
                let is_let = memory.enters(jvm, to.method);
                if is_let {
                    self.returns(Ins::Return, base);
                }
                return is_let;
            }
            _ => {}
        }
        let receiver = |m: u32| self.top(jvm.methods[m as usize].arguments as usize - 1);
        let method = match ins {
            Ins::Call(m) => m,
            Ins::CallDirect(m) if jvm.is_there(receiver(m)) && jvm.has_private(receiver(m), m).is_ok() => m,
            Ins::CallDirectIn(m, k) if jvm.is_there(receiver(m)) && jvm.is_of_callers(receiver(m), k).is_ok() => m,
            Ins::CallVirtual(selector, m) => match jvm.simply_selected(receiver(m), selector, None) {
                Some(m) => m,
                None => return false,
            },
            Ins::CallInterface(selector, m, i) => match jvm.simply_selected(receiver(m), selector, Some((m, i))) {
                Some(m) => m,
                None => return false,
            },
            _ if ins.returns() && !jvm.returns_behind_stores => {
                let [.., to, f] = &self.frames[..] else { return false };
                if f.fences || f.monitor != 0 || self.left_locked(jvm).is_some() || !memory.enters(jvm, to.method) {
                    return false;
                }
                self.returns(ins, base);
                return true;
            }
            _ => return false,
        };
        // As `call` and `enter` have it: a native method's code may end with a fence, which its return sees to.
        let is_translated = !jvm.methods[method as usize].code.is_empty();
        let own = || jvm.instead_of(method, || self.runs(jvm) == crate::memory::hotspot::Runs::Compiled);
        let method = own().unwrap_or(method);
        let m = &jvm.methods[method as usize];
        let is_ready = is_translated && !m.code.is_empty() && !m.fences && m.flags & 0x20 == 0;
        if !is_ready || !jvm.versions.is_empty() || !memory.enters(jvm, method) {
            return false;
        }
        let Some(below) = self.has_room(jvm, method) else { return false };
        self.frame().at = at;
        self.enter_above(jvm, method, below).is_ok()
    }

    /// Does so many of those one after the other, and what else [`AtOnce`] lets it do, each as [`Thread::done`] does it by itself.
    /// How many it was: they end before any other instruction.
    pub fn moves(&mut self, jvm: &mut Jvm, most: u64, mut memory: impl AtOnce) -> u64 {
        // Each step may be the one where it comes.
        if self.is_stopped() {
            return 0;
        }
        let mut n = 0;
        while !self.begins && n < most && self.only_stores_the_next(jvm, &mut memory) {
            n += 1;
        }
        // Behind a volatile store.
        if !self.begins && n < most && self.first == Some(First::Volatile) && memory.has_nothing_to_fence() {
            self.first = None;
            n += 1;
        }
        if self.begins || self.first.is_some() || self.found.is_some() || !self.slots.all_there() {
            return n;
        }
        let Some(f) = self.frames.last().filter(|f| !f.enters) else { return n };
        let (mut code, mut base) = (&jvm.methods[f.method as usize].code, f.base as usize);
        let mut at = f.at;
        while n < most {
            let mut next = at + 1;
            self.slots.begin(Known::default());
            let ins = code[at as usize];
            if self.only_moves(jvm, ins, base, &mut next) || self.only_loads_or_stores(jvm, ins, &mut memory) {
                at = next;
            } else if let Some(is_through) = self.only_scans(jvm, ins, &mut memory) {
                at += is_through as u32;
            } else {
                let did = self.goes_on(jvm, ins, next, most - n, &mut memory);
                if did == 0 {
                    break;
                }
                let f = self.frame();
                (code, base, at) = (&jvm.methods[f.method as usize].code, f.base as usize, f.at);
                n += did;
                if self.first.is_some() {
                    break;
                }
                continue;
            }
            n += 1;
        }
        self.frame().at = at;
        self.slots.end();
        n
    }

    /// How many slots an instruction takes that only calculates, and whether what it gives is a long or a double.
    pub(crate) fn calculates(ins: Ins) -> Option<(usize, bool)> {
        let slots = |t: Ty| 1 + t.wide() as usize;
        Some(match ins {
            Ins::Do(t, Do::Shl | Do::Shr | Do::Ushr) => (slots(t) + 1, t.wide()),
            Ins::Do(t, _) => (2 * slots(t), t.wide()),
            Ins::Compare(t, _) => (2 * slots(t), false),
            Ins::Neg(t) => (slots(t), t.wide()),
            Ins::Convert(from, to) => (slots(from), to.wide()),
            Ins::Narrow(_) => (1, false),
            Ins::Exact(f) => (2 * f.takes(), true),
            Ins::Calculate(c, asks) => (c.shape().0, c.shape().1 && !asks),
            Ins::High | Ins::IsSame => (2, false),
            Ins::Join => (2, true),
            _ => return None,
        })
    }

    /// The result of such an instruction, some of whose numbers are still to come, is still to come too.
    fn calculates_later(&mut self, ins: Ins) -> bool {
        if self.slots.all_there() {
            return false;
        }
        if let Ins::Inc(i, by) = ins {
            let i = self.frame().base as usize + i as usize;
            if self.slots.known_at(i).open().is_none() {
                return false;
            }
            let number = (self.slots[i], self.slots.known_at(i));
            self.slots.make(Ins::Do(Ty::Int, Do::Add), vec![number, (by as i64, Known::default())]);
            self.slots.set(i, 0);
            return true;
        }
        let Some((n, wide)) = Thread::calculates(ins) else { return false };
        // By 0 it throws now, whatever is divided.
        if let Ins::Do(t @ (Ty::Int | Ty::Long), Do::Div | Do::Rem) = ins {
            if self.top(t.wide() as usize) == 0 {
                return false;
            }
        }
        let from = self.slots.len() - n;
        let of: Vec<_> = (from..from + n).map(|i| (self.slots[i], self.slots.known_at(i))).collect();
        if of.iter().all(|o| o.1.open().is_none()) {
            return false;
        }
        self.slots.leave(n);
        self.slots.make(ins, of);
        self.push_of(wide, 0);
        true
    }

    /// Behind a store of `arraycopy`: no other thread can see that it counts, so that takes no step.
    fn counts_on(&mut self, jvm: &Jvm) {
        if let Ins::CopyNext(by, body) = self.instruction(jvm) {
            self.frame().at += 1;
            // Nor does the next load wait for the value just copied.
            self.slots.end();
            self.copies_on(by as i64, body);
        }
    }

    /// `arraycopy` goes on by one element, up or down, if there is one more: its array and index twice, for a load and a store at `body`.
    fn copies_on(&mut self, by: i64, body: u32) {
        let base = self.frame().base as usize;
        let [from, at, to, to_at, n, i] = [0, 1, 2, 3, 4, 5].map(|l| base + l);
        let next = self.slots[i] + by;
        if 0 <= next && next < self.slots[n] {
            // Each is made only from what it is counted from: the load doesn't wait for where the store goes.
            let known = |l: usize| self.slots.known_at(l).and(self.slots.known_at(i));
            let (load, store) = ((self.slots[at] + next, known(at)), (self.slots[to_at] + next, known(to_at)));
            for (v, k) in
                [(self.slots[to], self.slots.known_at(to)), store, (self.slots[from], self.slots.known_at(from)), load]
            {
                self.slots.put(v, k);
            }
            self.slots.take(i);
            self.slots.set(i, next);
            self.frame().at = body;
        }
    }

    /// It stands before this access of 8 bytes, which is two of 4.
    fn goes_in_halves(&mut self, ins: Ins, r: Request) {
        // One of whatever is there has one slot, a long too.
        let (operands, wide) = match ins {
            Ins::GetStatic(_, _, e) => (0, e),
            Ins::GetField(_, _, e) => (1, e),
            Ins::GetElement(e) => (2, e),
            Ins::GetAt(..) => (2, Element::Any),
            Ins::PutStatic(_, _, e) => (1 + e.wide(), e),
            Ins::PutField(_, _, e) => (2 + e.wide(), e),
            Ins::PutElement(e) => (3 + e.wide(), e),
            Ins::PutAt(..) => (3, Element::Any),
            _ => unreachable!("it asks for none"),
        };
        let wide = wide == Element::Wide;
        self.slots.leave(operands);
        let begins = |at, base, address, loads| Halves { at, base, address, loads, high: false, last: false, wide };
        self.first = Some(First::Halves(match r {
            Request::Load { at, base, address, .. } => begins(at, base, address, true),
            Request::Store { at, value, address, known, .. } => {
                for half in [Ins::Convert(Ty::Long, Ty::Int), Ins::High] {
                    // The value may be still to come.
                    if known.open().is_some() {
                        self.slots.make(half, vec![(value, known), Default::default()]);
                        self.slots.push(0);
                    } else {
                        self.slots.begin(known);
                        self.slots.push(calculate(self.slots.nans, half, &[value]));
                    }
                }
                begins(at, 0, address, false)
            }
            _ => unreachable!("it asks for none"),
        }));
    }

    /// Whether it may choose the high half of two to be the first.
    pub fn may_begin_high(&self) -> bool {
        matches!(&self.first, Some(First::Halves(h)) if !h.high && !h.last)
    }

    pub fn begins_high(&mut self) {
        if let Some(First::Halves(h)) = &mut self.first {
            h.high = true;
        }
    }

    /// Which others than the next element of its vector instruction could be next. Once one is chosen, none is: it is done first.
    pub fn others_of_vector(&self) -> Vec<u32> {
        match &self.first {
            Some(First::Vector(v)) if v.next as u32 == v.left.trailing_zeros() => {
                (v.next as u32 + 1..v.count as u32).filter(|n| v.left >> n & 1 == 1).collect()
            }
            _ => vec![],
        }
    }

    /// False if this one can't be next.
    pub fn takes_of_vector(&mut self, n: u32) -> bool {
        let may = match &self.first {
            Some(First::Vector(v)) => v.next as u32 == n || self.others_of_vector().contains(&n),
            _ => false,
        };
        if let Some(First::Vector(v)) = self.first.as_mut().filter(|_| may) {
            v.next = n as u8;
        }
        may
    }

    /// Whether the store that it stands before is one that doesn't wait behind its earlier stores.
    pub fn streams(&self) -> bool {
        matches!(&self.first, Some(First::Vector(v)) if v.streams && !v.loads)
    }

    fn vector_goes_on(&mut self, jvm: &Jvm, mut v: Vector, answer: Answer) -> Result<(), Trouble> {
        if v.loads {
            self.slots.begin(answer.known().and(v.address));
            self.slots.promised(v.each);
            let to = self.slots.len() - 1 - v.slots_above(v.next);
            self.slots.set(to, v.each.loaded(answer.word()?));
            self.slots.end();
        }
        v.left &= !(1 << v.next);
        v.next = v.left.trailing_zeros() as u8;
        if v.left != 0 {
            self.first = Some(First::Vector(v));
        } else if let Some((array, at, address)) = v.then {
            let (slots, streams) = (v.slots, v.streams);
            let stores = Vector { slots, streams, ..Vector::new(array, at, address, v.each, v.count, false) };
            self.first = Some(First::Vector(stores));
        } else if !v.loads {
            self.slots.leave(v.count as usize * v.slots as usize);
        } else if let Some(e) = v.parts_of {
            let from = self.slots.len() - v.count as usize;
            let mut of: Vec<_> = (from..self.slots.len()).map(|i| (self.slots[i], self.slots.known_at(i))).collect();
            self.slots.leave(of.len());
            // It takes the lowest first.
            if jvm.byte_order().is_big() {
                of.reverse();
            }
            self.slots.makes_of(Ins::Together(e, v.each), of);
        }
        Ok(())
    }

    /// It stands before a plain access of `Unsafe`'s that isn't at a multiple of its size. The processors do such a one in
    /// parts if they have to, so each part that is at a multiple of its own size is an access. Any can be the first.
    fn goes_in_parts(&mut self, jvm: &Jvm, ins: Ins, (at, e, each): (u64, Element, Element)) {
        let n = matches!(ins, Ins::PutAt(..)) as usize;
        let (base, address) = (self.top(1 + n), self.slots.known(n).and(self.slots.known(1 + n)));
        let (count, order) = (e.size() / each.size(), jvm.byte_order());
        let value = (self.top(0), self.slots.known(0));
        self.slots.leave(2 + n);
        match n {
            0 => self.slots.fill_up(self.slots.len() + count as usize),
            _ => (0..count).for_each(|i| {
                // Which one counted from the lowest.
                let i = if order.is_big() { count - 1 - i } else { i };
                self.slots.makes_of(Ins::Split(each, i), vec![value])
            }),
        }
        let v = Vector { parts_of: Some(e), ..Vector::new(base, at, address, each, count, n == 0) };
        self.first = Some(First::Vector(v));
    }

    /// Where such an access is, what it is of, and of what its parts are.
    fn in_parts(&self, jvm: &Jvm, ins: Ins) -> Result<Option<(u64, Element, Element)>, Trouble> {
        let (e, n) = match ins {
            Ins::GetAt(e, Order::Plain) => (e, 0),
            Ins::PutAt(e, Order::Plain) => (e, 1),
            _ => return Ok(None),
        };
        jvm.parts_at(self.top(1 + n), self.top(n), e)
    }

    /// `arraycopy` has so many elements left that one vector instruction takes: all of them are loaded, and then stored. The
    /// local 5 says which element was the last, or for the first time where to begin.
    fn copies_by_vector(&mut self, jvm: &Jvm, by: i16) -> Result<(), Trouble> {
        /// What HotSpot takes at once on most processors, also in a loop of 64 bytes.
        const BYTES: u32 = 32;
        let base = self.frame().base as usize;
        let [from, at, to, to_at, n, i] = [0, 1, 2, 3, 4, 5].map(|l| self.slots[base + l]);
        let each = jvm.each(from, Element::Any)?;
        let count = (BYTES / each.size() as u32) as i64;
        let left = if by > 0 { n - i - 1 } else { i };
        if left < count {
            return Ok(());
        }
        let (first, last) = if by > 0 { (i + 1, i + count) } else { (i - count, i - count) };
        let known = |s: &Slots, l: &[usize]| l.iter().fold(Known::default(), |k, l| k.and(s.known_at(base + l)));
        let (loads, stores) = (known(&self.slots, &[0, 1]), known(&self.slots, &[2, 3]));
        let then = Some((to, jvm.element(to, to_at + first, each)?, stores));
        let v = Vector::new(from, jvm.element(from, at + first, each)?, loads, each, count as u8, true);
        // HotSpot of JDK 25 copies upwards so, with AVX-512, from 2.5 MB on: all but the first bytes, until the store's
        // address is a multiple of 64, and the last 256 or fewer, which come behind a fence of stores.
        const LARGE: i64 = 2_621_440;
        let size = each.size() as i64;
        let streams = by > 0
            && jvm.version.streams_large_copies
            && n * size >= LARGE
            && first * size >= 64
            && (n - last - 1) * size >= 320
            && jvm.quirks.contains(&crate::quirks::Quirk::LargeCopyStreams);
        self.first = Some(First::Vector(Vector { slots: 1, then, streams, ..v }));
        self.slots.set(base + 5, last);
        self.slots.fill_up(self.slots.len() + count as usize);
        // Then it comes here again.
        self.frame().at -= 1;
        Ok(())
    }

    fn half_done(&mut self, h: Halves, answer: Answer) -> Result<(), Trouble> {
        if h.loads {
            self.slots.begin(answer.known().and(h.address));
            self.slots.promised(Element::Int);
            self.slots.push(Element::Int.cut(answer.word()?));
        }
        if !h.last {
            self.first = Some(First::Halves(Halves { high: !h.high, last: true, ..h }));
        } else if !h.loads {
            self.slots.leave(2);
        } else {
            if !h.high {
                self.slots.swap();
            }
            self.slots.end();
            if !self.calculates_later(Ins::Join) {
                let (high, low) = (self.pop(), self.pop());
                self.push_of(true, calculate(self.slots.nans, Ins::Join, &[low, high]));
            }
            self.slots.leave(!h.wide as usize);
        }
        Ok(())
    }

    /// A load that was left open is done, or an atomic instruction. Gives all numbers that are known by that, this one too, as
    /// memory has them: a store of one can wait there.
    pub fn comes(&mut self, number: u64, value: i64, known: Known) -> Vec<(u64, i64, Known)> {
        let mut out = vec![];
        let mut now = self.slots.loaded(number, value).map(|(e, v)| (number, v, known, e));
        while let Some((n, v, k, e)) = now {
            out.push((n, e.stored(v), k));
            self.slots.is(n, v, k);
            now = self.slots.next_made().map(|(n, v, k)| (n, v, k, Element::Wide));
        }
        out
    }

    fn execute(&mut self, jvm: &mut Jvm, t: u32, answer: Answer) -> Result<(), Trouble> {
        if self.begins {
            self.begins = false;
            self.stack = jvm.stack_of(self.stack, self.object == 0 && t == 0);
            if self.object != 0 {
                self.slots.push(self.object);
            }
            let m = match self.object {
                0 if self.begins_in.is_some() => return self.call(jvm, self.begins_in.expect("it is there")),
                0 if !self.slots.is_empty() => native::processes::DISPATCHES,
                0 => STARTS,
                _ => "the JVM's call of a thread",
            };
            return self.call(jvm, jvm.method_names[m]);
        }
        if self.takes_a_stop(jvm) {
            let error = std::mem::take(&mut self.stops);
            self.found = None;
            self.is_thrown_out(error);
            return Ok(());
        }
        if self.stops != 0 {
            self.has_looked = false;
        }
        match self.first.take() {
            None => {}
            Some(First::Volatile | First::Say(..)) => return Ok(()),
            Some(First::Room(size)) => {
                // On Android the references that were cleared for it come with the answer. They are handed on first, and if there
                // is no room even so, it looks once more.
                let (room, ring) = match (answer.word()?, jvm.flavour) {
                    (word, Flavour::Art) => (word & 1, word >> 1),
                    (word, _) => (word, 0),
                };
                if ring != 0 {
                    self.slots.push(ring);
                    return Err(Trouble::First(jvm.hands_over()));
                }
                if room != 0 {
                    return Ok(());
                }
                // What the instruction was found to be is no longer asked for: the next is another's.
                self.found = None;
                self.frame().at += 1;
                return Err(match jvm.flavour {
                    Flavour::Art => self.no_room_on_android(jvm, size),
                    Flavour::HotSpot | Flavour::OpenJ9 => Trouble::Exhausted(crate::jvm::limits::HEAP),
                });
            }
            Some(First::Fill { at, text, .. }) => {
                // Another thread may have been quicker: then its String is the one.
                if let Some(text) = text {
                    jvm.interned.entry(text).or_insert(at);
                }
                return Ok(());
            }
            Some(First::TellOfWide { .. }) => {
                jvm.knows_of_wide_texts = true;
                return Ok(());
            }
            Some(First::Put { .. }) => return Ok(()),
            Some(first @ First::Stores { .. }) => {
                self.first = Some(first);
                self.stored_the_next(jvm);
                return Ok(());
            }
            Some(First::Load { classes, stage }) => return self.loaded(jvm, t, classes, stage, answer),
            Some(First::Unwind(e)) => {
                let e = self.throws_instead_of(jvm, e);
                return self.unwind(jvm, e, &answer);
            }
            Some(First::Halves(_)) if answer == Answer::Error("EFAULT".into()) => {
                let stores = matches!(self.instruction(jvm), Ins::PutAt(..));
                return Err(fault(jvm, stores));
            }
            Some(First::Vector(v)) if v.parts_of.is_some() && answer == Answer::Error("EFAULT".into()) => {
                return Err(fault(jvm, !v.loads));
            }
            Some(First::Halves(h)) => return self.half_done(h, answer),
            Some(First::Vector(v)) => return self.vector_goes_on(jvm, v, answer),
        }
        if self.frame().enters {
            self.frame().enters = false;
            if answer.word()? == 0 {
                self.slots.push(self.frames.last().expect("a frame").monitor);
                self.call(jvm, jvm.blocked)?;
            } else {
                let f = self.frames.last().expect("a frame");
                self.has_entered(self.frames.len() - 1, f.monitor);
            }
            return Ok(());
        }
        let ins = self.instruction(jvm);
        self.found = None;
        // Past the end of a mapped file. Simple: at once, and not at the next place where HotSpot looks for it.
        if matches!((ins, &answer), (Ins::GetAt(..) | Ins::PutAt(..) | Ins::SwapAt(..), Answer::Error(e)) if e == "EFAULT")
        {
            self.frame().at += 1;
            return Err(fault(jvm, !matches!(ins, Ins::GetAt(..))));
        }
        // An instruction of the machine's that asked for nothing: its trouble is what has to be thrown.
        if matches!(answer, Answer::Own) && !ins.is_plain() && !ins.returns() {
            match self.machine(jvm, ins) {
                Err(e) => {
                    self.frame().at += 1;
                    return Err(e);
                }
                Ok(Request::Own) if matches!(ins, Ins::GetAt(..) | Ins::PutAt(..)) => {
                    let parts = self.in_parts(jvm, ins)?.expect("else it asks for something");
                    self.frame().at += 1;
                    self.goes_in_parts(jvm, ins, parts);
                    return Ok(());
                }
                Ok(r) if jvm.halves(ins, &r) => {
                    self.frame().at += 1;
                    self.goes_in_halves(ins, r);
                    return Ok(());
                }
                Ok(_) => {}
            }
        }
        let f = self.frame();
        if ins.returns() {
            // One thing at a time, and then it comes here again.
            if std::mem::take(&mut f.fences) {
                return Ok(());
            }
            let monitor = std::mem::take(&mut f.monitor);
            if monitor != 0 {
                self.has_left(monitor);
                return self.tells(jvm, &answer);
            }
            if self.left_locked(jvm).is_some() {
                self.frame().at += 1;
                return Err(Trouble::Throw("java/lang/IllegalMonitorStateException", None));
            }
            if self.was_reserved() {
                self.frame().at += 1;
                return Err(Trouble::Delayed);
            }
        }
        let f = self.frame();
        let base = f.base as usize;
        f.at += 1;
        let mut next = f.at;
        if self.calculates_later(ins) {
            return Ok(());
        }
        if self.only_moves(jvm, ins, base, &mut next) {
            self.frame().at = next;
            return Ok(());
        }
        match ins {
            Ins::Const(_)
            | Ins::ConstWide(_)
            | Ins::Local(_)
            | Ins::LocalWide(_)
            | Ins::SetLocal(_)
            | Ins::SetLocalWide(_)
            | Ins::Inc(..)
            | Ins::Neg(_)
            | Ins::Convert(..)
            | Ins::Narrow(_)
            | Ins::IsSame
            | Ins::Compare(..)
            | Ins::If(..)
            | Ins::IfTwo(..)
            | Ins::Calculate(..)
            | Ins::CurrentThread
            | Ins::CurrentCarrier
            | Ins::Goto(_)
            | Ins::Switch(_)
            | Ins::Pop(_)
            | Ins::Dup(..)
            | Ins::Swap => {
                unreachable!("only_moves did it")
            }
            Ins::Do(ty, what) => {
                let v = self.of_two(ty, what).map_err(|_| jvm.flavour.by_zero())?;
                self.push_of(ty.wide(), v);
            }
            Ins::Unless(check, to) => {
                let holds = self.checks(jvm, check)?;
                self.slots.drop(check.takes());
                if !holds {
                    self.frame().at = to;
                }
            }
            Ins::Trap(exit) => {
                let method = self.frame().method;
                let thrown = jvm.compiled.get(&method).is_some_and(|c| c.rethrows.contains(&exit)).then(|| self.top(0));
                self.leaves(jvm, exit)?;
                if let Some(e) = thrown {
                    self.first = Some(First::Unwind(e));
                    return Ok(());
                }
                match jvm.flavour {
                    Flavour::OpenJ9 => {
                        self.finds_no_element(jvm)?;
                    }
                    Flavour::HotSpot | Flavour::Art => {}
                }
            }
            Ins::Jsr(to) => {
                let back = self.frame().at;
                self.slots.push(back as i64);
                self.frame().at = to;
            }
            Ins::Ret(i) => self.frame().at = self.slots[base + i as usize] as u32,
            Ins::New(c) => {
                let size = jvm.classes[c as usize].size as u64;
                jvm.room(size)?;
                let o = jvm.make(c, size, Kind::Instance);
                self.slots.push(o);
            }
            Ins::Own(c) => {
                let size = jvm.classes[c as usize].size as u64;
                jvm.addresses_outside(size)?;
                let o = jvm.make(c, size, Kind::Instance);
                self.slots.push(o);
            }
            Ins::NewArray(c) => {
                let n = self.top(0);
                if n < 0 {
                    return Err(Trouble::Throw("java/lang/NegativeArraySizeException", Some(n.to_string())));
                }
                jvm.room_for_array(c, n)?;
                self.drop(1);
                let o = jvm.make_array(c, n as u32);
                self.slots.push(o);
            }
            Ins::NewLike => {
                let o = jvm.object(self.top(0))?;
                let (c, kind) = (o.class, o.kind.clone());
                let k = &jvm.classes[c as usize];
                if !matches!(kind, Kind::Array(_) | Kind::Instance) {
                    return stop(format!("clone of {}", k.name))?;
                }
                if !jvm.is_a(c, jvm.class_names["java/lang/Cloneable"]) {
                    let name = shown(&k.name);
                    return Err(Trouble::Throw(
                        "java/lang/CloneNotSupportedException",
                        jvm.flavour.not_cloneable(name),
                    ));
                }
                let size = k.size as u64;
                let o = match kind {
                    Kind::Array(n) => {
                        jvm.room_for_array(c, n as i64)?;
                        jvm.make_array(c, n)
                    }
                    kind => {
                        jvm.room(size)?;
                        jvm.make(c, size, kind)
                    }
                };
                self.drop(1);
                self.slots.push(o);
            }
            Ins::Length => {
                let n = jvm.length(self.pop())?;
                self.slots.push(n);
            }
            Ins::Cast(k) => {
                let o = self.top(0);
                if o != 0 && !jvm.is_a(jvm.object(o)?.class, k) {
                    let from = jvm.object(o)?.class;
                    let m = jvm.no_cast(from, k);
                    self.call(jvm, m)?;
                }
            }
            Ins::InstanceOf(k) => {
                let o = self.pop();
                self.slots.push((o != 0 && jvm.is_a(jvm.object(o)?.class, k)) as i64);
            }
            Ins::AreOfValues => {
                let (b, a) = (self.pop(), self.pop());
                self.slots.push(jvm.are_of_values(a, b)? as i64);
            }
            Ins::Call(m) => self.call(jvm, m)?,
            Ins::CallDirect(m) => {
                let on = self.top(jvm.methods[m as usize].arguments as usize - 1);
                jvm.object(on)?;
                jvm.has_private(on, m)?;
                self.call(jvm, m)?;
            }
            Ins::CallDirectIn(m, k) => {
                let on = self.top(jvm.methods[m as usize].arguments as usize - 1);
                jvm.object(on)?;
                jvm.is_of_callers(on, k)?;
                self.call(jvm, m)?;
            }
            Ins::CallVirtual(..) | Ins::CallInterface(..) => {
                let m = self.selected(jvm, ins, false)?;
                self.call(jvm, m)?;
            }
            Ins::UnlessFinalized if jvm.choices.finalization && jvm.class_of(self.slots[base])?.finalizes => {}
            Ins::UnlessFinalized => self.returns(Ins::Return, base),
            Ins::Return | Ins::ReturnCut(_) | Ins::ReturnValue | Ins::ReturnWide => self.returns(ins, base),
            Ins::Throw => {
                let e = self.pop();
                jvm.object(e)?;
                self.first = Some(First::Unwind(e));
                // What the JVM itself throws comes from the instruction that had the trouble.
                let m = &jvm.methods[self.frame().method as usize];
                if m.name.starts_with("throw ") {
                    self.slots.truncate(base);
                    self.frames.pop();
                }
            }
            Ins::Find(r) => self.find(jvm, t, r)?,
            Ins::Linked(m, with) | Ins::LinkedOn(m, with) => {
                if matches!(ins, Ins::LinkedOn(..)) && jvm.flavour.looks_at_a_handle_first {
                    // The handle is below what it is given. OpenJ9 leaves it to the JDK's code to find that it is null.
                    let given = jvm.methods[m as usize].arguments as usize - 1 - (with != 0) as usize;
                    jvm.object(self.top(given))?;
                }
                self.slots.extend((with != 0).then_some(with));
                self.call(jvm, m)?;
            }
            Ins::Jump(how) => {
                let to = self.pop();
                let on = self.slots[base];
                let m = match how {
                    Tail::Static => to as u32,
                    Tail::Special => {
                        jvm.object(on)?;
                        to as u32
                    }
                    Tail::Virtual | Tail::Interface => {
                        jvm.selected_by_handle(on, to as u32, matches!(how, Tail::Interface))?
                    }
                };
                self.frames.pop();
                self.slots.truncate(base + jvm.methods[m as usize].arguments as usize);
                self.call(jvm, m)?;
            }
            Ins::Links(site) => {
                let (with, m) = (self.pop(), self.pop());
                // Another thread may have been quicker: then it is as that one found.
                jvm.linked.entry(site).or_insert((m as u32, with));
            }
            Ins::Keeps(class, index) => {
                let v = self.pop();
                jvm.resolved.entry(((class as u64) << 16) | index as u64).or_insert(v);
            }
            Ins::FindMember => {
                let [c, name, of, flags, caller, asks] = [5, 4, 3, 2, 1, 0].map(|i| self.top(i));
                let (name, of) = (jvm.literal(name)?.to_string(), jvm.literal(of)?.to_string());
                let caller = if caller == 0 { None } else { Some(jvm.mirrored(caller)?) };
                let found = match jvm.member(jvm.mirrored(c)?, &name, &of, flags, caller) {
                    Err(Trouble::Throw(..) | Trouble::Do(_)) if asks != 0 => [0, 0, -1, 0],
                    found => found?,
                };
                self.drop(6);
                self.slots.extend(found);
            }
            Ins::MethodText(descriptor) => {
                let m = jvm.member_of(&jvm.methods[self.top(0) as usize]);
                let Some(m) = m else { return stop("the name of a method that is the JVM's own")? };
                let text = if descriptor { plain(&m.descriptor) } else { m.name.to_string() };
                if let Some(s) = self.text(jvm, &text)? {
                    self.drop(1);
                    self.slots.push(s);
                }
            }
            Ins::MemberOfSlot(field) => {
                let (modifiers, slot, c) = (self.pop(), self.pop(), self.pop());
                let found = jvm.member_of_slot(jvm.mirrored(c)?, slot, modifiers, field)?;
                self.slots.extend(found);
            }
            Ins::Define => {
                let (flags, nest, loader, name) = (self.top(0), self.top(4), self.top(5), self.top(6));
                let nest = if nest == 0 { 0 } else { jvm.mirrored(nest)? };
                let name = if name == 0 { None } else { Some(jvm.literal(name)?.replace('.', "/")) };
                let bytes = match self.top(3) {
                    0 if jvm.flavour == Flavour::Art && self.top(2) < 0 => Jvm::place_of_proxy(self.top(1)),
                    0 if jvm.flavour == Flavour::Art => Jvm::place_in_dex(self.top(2), self.top(1)),
                    _ => answer.bytes()?,
                };
                let file = jvm.read_class(&bytes, name.as_deref(), loader, nest, flags)?;
                jvm.keeps_original(&file.name, self.top(3), bytes);
                self.drop(7);
                jvm.texts.push(file.name.clone());
                self.slots.push(jvm.texts.len() as i64 - 1);
                // An agent may be asked about a class above it, and its answer comes to an instruction that can begin again.
                if file.loader > 0 || !jvm.agents.is_empty() {
                    jvm.read.insert(jvm.texts.len() as u32 - 1, Arc::new(file));
                    return Ok(());
                }
                // Those above it are read first.
                let l = Loading { name: file.name.clone(), place: 0, file: Some(Arc::new(file)), ahead: false };
                self.first = Some(First::Load { classes: vec![l], stage: Stage::Define });
            }
            Ins::Agents(about) => self.about_agents(jvm, t, about, answer)?,
            Ins::NewBytes(i) => {
                let bytes = jvm.bytes[i as usize].clone();
                let at = jvm.make_array(jvm.array_of_bytes(), bytes.len() as u32);
                self.slots.push(at);
                self.first = Some(First::Fill { at: jvm.bytes_of(at) as i64, bytes, text: None });
            }
            Ins::ConstantAt(kind) => {
                let file = jvm.classes[jvm.mirrored(self.top(1))? as usize].file.clone();
                let Some(file) = file else { return stop("a constant of a class without a file")? };
                const WRONG: &str = "java/lang/IllegalArgumentException";
                if !u16::try_from(self.top(0)).is_ok_and(|i| file.has(i)) {
                    return Err(Trouble::Throw(WRONG, Some("Constant pool index out of bounds".into())));
                }
                let v = match file.get(self.top(0) as u16)? {
                    c if !kind.is(c) => {
                        return Err(Trouble::Throw(WRONG, Some("Wrong type at constant pool index".into())))
                    }
                    Const::Int(v) => *v as i64,
                    Const::Float(v) => *v as i32 as i64,
                    Const::Long(v) => *v,
                    Const::Double(v) => *v as i64,
                    Const::Utf8(t) => match self.text(jvm, t)? {
                        Some(s) => s,
                        None => return Ok(()),
                    },
                    _ => unreachable!("there is no other kind"),
                };
                self.drop(2);
                self.slots.push(v);
            }
            Ins::Defined => {
                let text = self.top(1) as u32;
                if let Some(file) = jvm.read.get(&text).cloned() {
                    // Those above it come first, the interfaces before the class, and its loader is asked for each.
                    let above = file.interfaces.iter().chain(Some(&file.super_name).filter(|n| !n.is_empty()));
                    if let Some(n) = above.into_iter().find(|n| !jvm.class_names.contains_key(n.as_str())) {
                        if *n == file.name || self.defines(jvm).contains(n) {
                            return Err(Trouble::Throw("java/lang/ClassCircularityError", jvm.flavour.circular(n)));
                        }
                        self.frame().again = true;
                        let m = jvm.loading(n, For::Definition);
                        return self.call(jvm, m);
                    }
                    // Then, once, the classes of its fields that can't hold null. That one isn't there is no error.
                    let is_new = |n: &&String| !jvm.class_names.contains_key(n.as_str());
                    if let Some(n) = file.ahead.iter().find(is_new).filter(|_| jvm.has_values()).cloned() {
                        let mut rest = (*file).clone();
                        rest.ahead.retain(|a| *a != n);
                        jvm.read.insert(text, Arc::new(rest));
                        self.frame().again = true;
                        let m = jvm.loading_ahead(&n);
                        return self.call(jvm, m);
                    }
                    jvm.read.remove(&text);
                    // Another thread may have been quicker, or its own loader while it looked for those above.
                    if jvm.class_names.contains_key(file.name.as_str()) {
                        let m = jvm.duplicate(&file.name, kind_of(file.flags));
                        return self.call(jvm, m);
                    }
                    jvm.may_be_defined(&file)?;
                    // A hidden class isn't what its loader has under any name.
                    if !file.hidden {
                        if let Err(m) = jvm.may_have(file.loader, &file.name, None, kind_of(file.flags)) {
                            return self.call(jvm, m);
                        }
                    }
                    let (name, loader) = (file.name.clone(), file.loader);
                    jvm.define(file)?;
                    let c = jvm.class_names[name.as_str()];
                    let _ = jvm.may_have(loader, &name, Some(c), "");
                }
                let domain = self.pop();
                let c = jvm.class_names[jvm.texts[self.pop() as usize].as_str()];
                jvm.was_defined(c);
                let loader = jvm.loader_object(&jvm.classes[c as usize].name);
                if loader != 0 {
                    // In the Class object from the beginning: nobody can see it without.
                    let of = jvm.class_names["java/lang/Class"];
                    let all = jvm.classes[of as usize].fields.clone();
                    let field = all.iter().find(|f| &*f.name == "classLoader").ok_or(Stop("Class's fields".into()))?;
                    let bytes = jvm.byte_order().bytes(Element::Reference.stored(loader), 4);
                    let at = jvm.mirror(c) + field.at as i64;
                    self.first = Some(First::Fill { at, bytes, text: None });
                }
                jvm.domains.insert(c, domain);
                self.slots.push(jvm.mirror(c));
            }
            Ins::Lambda(c, n) => {
                jvm.room(jvm.header() as u64)?;
                let captured = self.slots.split_off(self.slots.len() - n as usize);
                let o = jvm.make(c, jvm.header() as u64, Kind::Lambda(captured));
                self.slots.push(o);
            }
            Ins::Captured => match &jvm.object(self.slots[base])?.kind {
                Kind::Lambda(v) => self.slots.extend(v.iter().copied()),
                _ => unreachable!("a lambda's own method"),
            },
            Ins::InitBegins(c) => {
                let init = &mut jvm.classes[c as usize].init;
                let must = match *init {
                    Init::No => Must::Initialize,
                    Init::By(other) if other != t => Must::Wait,
                    Init::Failed => Must::Fail,
                    Init::By(_) | Init::Done => Must::Nothing,
                };
                if must == Must::Initialize {
                    *init = Init::By(t);
                }
                self.slots.push(must as i64);
            }
            Ins::InitThat(c) => {
                if jvm.needs_init(c, t) {
                    let m = jvm.initializer(c);
                    self.call(jvm, m)?;
                }
            }
            Ins::Check(c) => match jvm.verifies(c)? {
                None => {}
                Some(name) if name.contains("//") => {
                    self.frame().again = true;
                    let m = jvm.loading(&name, For::Definition);
                    self.call(jvm, m)?;
                }
                Some(name) => {
                    self.frame().at -= 1;
                    self.load(name);
                }
            },
            Ins::CheckThat(_) | Ins::CheckClass => {
                let c = match ins {
                    Ins::CheckThat(c) => c,
                    _ => jvm.mirrored(self.top(0))?,
                };
                if jvm.needs_check(c) {
                    let m = jvm.checker(c);
                    self.call(jvm, m)?;
                }
            }
            Ins::InitEnds(c) => jvm.classes[c as usize].init = Init::Done,
            Ins::LinkBegins | Ins::LinkFails(None) => {}
            Ins::LinkFails(Some(asked)) => {
                let [message_below, below, message, error] = std::array::from_fn(|_| self.pop());
                let goes_on = jvm.could_not_link(asked, [(error, message), (below, message_below)])?;
                self.slots.push(goes_on as i64);
            }
            Ins::InitFails(c) => {
                jvm.classes[c as usize].init = Init::Failed;
                jvm.failures.insert(c, self.pop());
            }
            Ins::InitFailure(c) => self.slots.push(jvm.failures[&c]),
            Ins::ThreadNumber => {
                let thread = self.pop();
                self.slots.push(jvm.threads.get(thread).map_or(0, |t| t as i64 + 1));
            }
            Ins::CarriesThread => {
                self.current = self.pop();
                self.lends = jvm.version.threads_own_monitors && self.current != self.object;
            }
            Ins::Refusal => {
                let why = self.refusal(jvm);
                self.slots.push(why);
            }
            Ins::Continuation => self.slots.push(self.entries.last().map_or(0, |e| e.continuation)),
            Ins::EnterContinuation => {
                let (is_virtual, scope, continuation) = (self.pop() != 0, self.pop(), self.pop());
                let frame = self.frames.len() as u32 - 1;
                self.entries.push(Entry { frame, continuation, scope, is_virtual, pins: 0, held: self.held });
            }
            Ins::LeaveContinuation => drop(self.entries.pop()),
            Ins::Freeze => {
                let chunk = self.pop();
                self.freeze(jvm, chunk)?;
            }
            Ins::Thaw => {
                let chunk = self.pop();
                self.thaw(jvm, chunk)?;
            }
            Ins::Pin(more) => self.pin(more)?,
            Ins::Look => {
                let (key, all) = (self.top(3), self.top(0) != 0);
                self.drop(4);
                let found = if let Answer::Words(w) = answer { w } else { vec![] };
                let count = jvm.keep_trace(key, &found, all);
                self.slots.push(count);
            }
            Ins::Report | Ins::Circles | Ins::Snapshot => {
                self.drop(if ins == Ins::Report { 4 } else { 1 });
                let key = self.pop();
                let Answer::Words(told) = answer else { return stop("a report without an answer")? };
                jvm.reports.insert(key, told.into());
            }
            Ins::NextTold => {
                let key = self.pop();
                let v = jvm.next_told(key);
                self.slots.push(v);
            }
            Ins::TraceTold => {
                let (by, key) = (self.pop(), self.pop());
                let count = jvm.next_told(key);
                let words: Vec<_> = (0..2 * count).map(|_| jvm.next_told(key)).collect();
                jvm.traces.insert(by, words.chunks(2).map(|f| (f[0] as u32, f[1] as u32)).collect());
                self.slots.push(count);
            }
            Ins::Counts { waits } => {
                let of = &mut jvm.waits.entry(self.pop()).or_default()[waits as usize];
                of.times += 1;
                if jvm.times_waits {
                    of.since = Some(answer.word()?);
                }
            }
            Ins::Waited => {
                let now = if let Answer::Word(now) = answer { now } else { 0 };
                for w in jvm.waits.get_mut(&self.pop()).into_iter().flatten() {
                    if let Some(since) = w.since.take() {
                        w.nanos += now - since;
                    }
                }
            }
            Ins::ForgetsTimes => {
                jvm.waits.values_mut().flatten().for_each(|w| (w.nanos, w.since) = (0, None));
            }
            Ins::TimesWaits => jvm.times_waits = self.pop() != 0,
            Ins::Setting(n) => self.push_of(true, jvm.settings.get(&n).copied().unwrap_or(0)),
            Ins::IsSet(n) => self.slots.push(jvm.settings.contains_key(&n) as i64),
            Ins::Sets(n) => {
                let to = self.top(1);
                self.drop(2);
                jvm.settings.insert(n, to);
            }
            Ins::Peak => self.slots.push(jvm.peak as i64),
            Ins::SetPeak => jvm.peak = self.pop() as u32,
            Ins::OpenNumbers | Ins::MostOpen => self.slots.push(answer.word()?),
            Ins::Spent { .. } => {
                self.drop(2);
                self.push_of(true, answer.word()?);
            }
            Ins::ThrowInto => {
                self.drop(2);
                self.slots.push(if let Answer::Word(alive) = answer { alive } else { 0 });
            }
            Ins::Suspend(_) => self.drop(1),
            Ins::LookInside => {
                self.drop(3);
                self.slots.push(if let Answer::Word(found) = answer { found } else { 0 });
            }
            Ins::Outdates => {
                let site = self.pop();
                self.slots.push(jvm.discard_for(site) as i64);
            }
            Ins::ThreadAfter => {
                let last = self.pop();
                self.slots.push(jvm.threads.after(last).unwrap_or(0));
            }
            Ins::WalkBegins => {
                let [walker, of, chunk, scope, skip, all] = [5, 4, 3, 2, 1, 0].map(|i| self.top(i));
                self.drop(6);
                let walk = if of == 0 { self.walk(jvm, scope, skip, all != 0) } else { jvm.walk_of(chunk, all != 0) };
                jvm.walks.insert(walker, walk);
            }
            Ins::WalkGoesOn => {
                let (chunk, walker) = (self.pop(), self.pop());
                let all = jvm.walks.get(&walker).is_some_and(|w| w.all);
                let walk = jvm.walk_of(chunk, all);
                jvm.walks.insert(walker, walk);
            }
            Ins::WalkNext => {
                let (key, walker) = (self.pop(), self.pop());
                let found = jvm.walk_next(walker, key);
                self.slots.extend(found);
            }
            Ins::ScopedCache => self.slots.push(self.scoped),
            Ins::SetScopedCache => self.scoped = self.pop(),
            Ins::Bindings => {
                let bindings = self.bindings(jvm);
                self.slots.push(bindings);
            }
            Ins::SetCurrentThread => {
                self.object = self.pop();
                self.current = self.object;
                jvm.threads.insert(self.object, t);
            }
            Ins::CallerClass => {
                let c = self.caller(jvm, 1);
                self.slots.push(c);
            }
            Ins::CallerAt => {
                let n = self.pop();
                let c = self.caller(jvm, n as usize);
                self.slots.push(c);
            }
            Ins::ClassContext => {
                let m = self.class_context(jvm);
                self.call(jvm, m)?;
            }
            Ins::AccessContext => {
                let m = self.access_context(jvm);
                self.call(jvm, m)?;
            }
            Ins::AccessSnapshot(skip, combines) => {
                let inherited = self.pop();
                let m = self.access_snapshot(jvm, skip as usize, combines, inherited);
                self.call(jvm, m)?;
            }
            Ins::CallersDomain(skip) => {
                let m = self.callers_domain(jvm, skip as usize);
                self.call(jvm, m)?;
            }
            Ins::ClassPathsDomain => self.slots.push(jvm.class_paths_domain),
            Ins::SetClassPathsDomain => jvm.class_paths_domain = self.pop(),
            Ins::Semeru(asks) => self.semeru(jvm, asks)?,
            Ins::TraceLength => {
                let e = self.pop();
                self.slots.push(jvm.traces.get(&e).map_or(0, |t| t.len()) as i64);
            }
            Ins::ProgramCalls => {
                let of = |f: (u32, u32)| jvm.methods[f.0 as usize].class;
                let programs = |c: &u32| jvm.classes[*c as usize].file.as_ref().is_some_and(|f| f.program);
                let all = self.frames.iter().rev().flat_map(|f| jvm.frames_in(f.method, f.at.saturating_sub(1)).rev());
                let found = all.map(of).find(programs);
                self.slots.push(found.map_or(0, |c| jvm.mirror(c)));
            }
            Ins::Initiated(text) => {
                let (m, name) = (self.pop(), jvm.texts[text as usize].clone());
                let c = if m == 0 { None } else { Some(jvm.mirrored(m)?) };
                let c = c.filter(|c| plain(&jvm.classes[*c as usize].name) == plain(&name));
                if let Some(c) = c.filter(|_| !jvm.class_names.contains_key(name.as_str())) {
                    let kind = jvm.kind_shown(c);
                    if let Err(m) = jvm.may_have(loader_in(&name), &name, Some(c), kind) {
                        return self.call(jvm, m);
                    }
                    jvm.class_names.insert(name.into(), c);
                }
                self.slots.push(c.is_some() as i64);
            }
            Ins::Unresolved(asks, text) => {
                let name = jvm.texts[text as usize].as_str().into();
                let (cause, why) = (self.pop(), self.pop());
                jvm.unresolved.entry((asks, name)).or_insert((why, cause));
            }
            Ins::LoaderNumber => {
                let n = jvm.number_of_loader(self.pop())?;
                self.slots.push(n as i64);
            }
            Ins::LoadedBy(asks) => {
                let n = jvm.number_of_loader(self.top(0))?;
                let asked = jvm.literal(self.top(1))?.to_string();
                let name = asked.replace('.', "/");
                let found = match asked.contains('/') || !jvm.flavour.is_name(&name) {
                    true => Ok(0),
                    false => match jvm.known(&seen_by(n, &name)) {
                        // Of the JDK's own loaders only the program's one is ever asked.
                        Ok(c) if n > 0 || jvm.is_programs(&name) => Ok(jvm.mirror(c)),
                        Ok(_) => Ok(0),
                        Err(missing) => Err(missing),
                    },
                };
                match found {
                    Err(missing) if asks => {
                        self.frame().again = true;
                        let m = jvm.loading(&missing, For::Reflection);
                        self.call(jvm, m)?;
                    }
                    found => {
                        self.drop(2);
                        self.slots.push(found.unwrap_or(0));
                    }
                }
            }
            Ins::Trace => {
                let e = self.pop();
                let depth = self.keep_trace(jvm, e, None)?;
                self.slots.push(depth);
            }
            Ins::Modifiers => {
                let c = jvm.mirrored(self.pop())?;
                if let Some(flags) = jvm.modifiers_of_arts_array(c) {
                    self.slots.push(flags);
                    return Ok(());
                }
                let c = &jvm.classes[c as usize];
                // With values among the classes this flag says that the objects have identity.
                let identity = if jvm.has_values() { IDENTITY } else { 0 };
                let of = c.file.as_ref().map(|f| {
                    let flags = f.inner_flags.unwrap_or(f.flags) & !IDENTITY;
                    if f.is_of_values() || f.flags & 0x200 != 0 {
                        flags
                    } else {
                        flags | identity
                    }
                });
                let (is_hidden, is_array) = (c.is_hidden(), c.name.starts_with('['));
                // An array's is as open as the class of what it holds in the end.
                let holds = match c.name.trim_start_matches('[') {
                    of if of.len() > 1 && of.len() < c.name.len() => Some(class_in(of).to_string()),
                    _ => None,
                };
                let open = match holds.map(|of| jvm.known(&of)) {
                    Some(Ok(of)) => {
                        jvm.classes[of as usize].file.as_ref().map(|f| f.inner_flags.unwrap_or(f.flags) & 7)
                    }
                    _ => None,
                };
                // A lambda's is final and synthetic. Final and abstract, for arrays and primitives.
                let none = if is_hidden { 0x1010 } else { 0x410 | open.unwrap_or(1) };
                let none = if is_array || is_hidden { none | identity } else { none };
                self.slots.push(of.unwrap_or(none) as i64);
            }
            Ins::EnumConstants => {
                let c = jvm.mirrored(self.pop())?;
                let of = |c: Option<u32>| c.map(|c| &*jvm.classes[c as usize].name);
                if of(jvm.classes[c as usize].above) == Some("java/lang/Enum") {
                    let m = jvm.enum_constants(c);
                    self.call(jvm, m)?;
                } else {
                    self.slots.push(0);
                }
            }
            Ins::ElementFrom => {
                let name = jvm.literal(self.pop())?;
                let from = name.trim_start_matches('[').len();
                let is_one =
                    name.starts_with('[') && name.ends_with(';') && jvm.flavour.is_name(name) && !name.contains('/');
                // OpenJ9 asks no loader for these.
                let is_odd = from == 0 || name.contains(['/', ';', '[']) || name.contains("..") || name.ends_with('.');
                let is_none = jvm.has_semerus_library() && !is_one && (is_odd || from < name.len());
                // HotSpot itself says so of a name that no class can have.
                let is_refused =
                    !jvm.has_semerus_library() && (name.contains('/') || !is_name(&name.replace('.', "/")));
                self.slots.push(match (is_none, is_one) {
                    _ if is_refused => -2,
                    (true, _) => -1,
                    (_, true) => (name.len() - from + 1) as i64,
                    _ => 0,
                });
            }
            Ins::ClassForName => {
                let asked = jvm.literal(self.top(0))?.to_string();
                let name = asked.replace('.', "/");
                if !jvm.flavour.is_name(&name) {
                    self.drop(1);
                    self.slots.push(0);
                    return Ok(());
                }
                match jvm.known(&name) {
                    Ok(c) => {
                        // The primitives' aren't found so, nor any by its name with slashes.
                        let k = &jvm.classes[c as usize];
                        let primitive = k.above.is_none() && k.file.is_none();
                        self.drop(1);
                        self.slots.push(if primitive || asked.contains('/') { 0 } else { jvm.mirror(c) });
                    }
                    Err(n) => {
                        self.load(n);
                        self.frame().at -= 1;
                    }
                }
            }
            Ins::Intern | Ins::Heard => {
                let (coder, _, s) = (self.pop(), self.pop(), self.pop());
                let bytes = answer.bytes()?;
                let text = match coder {
                    0 => bytes.iter().map(|b| *b as char).collect(),
                    _ => {
                        let units: Vec<u16> = bytes.chunks(2).map(|b| jvm.byte_order().number(b) as u16).collect();
                        text_of(&units)
                    }
                };
                self.slots.push(match ins {
                    Ins::Intern => jvm.interns(text, s),
                    _ => jvm.hears(text),
                });
            }
            Ins::CheckSize(dimension) => {
                let n = self.pop();
                if n < 0 {
                    let says = match jvm.flavour {
                        Flavour::Art => format!("Dimension {dimension}: {n}"),
                        Flavour::HotSpot | Flavour::OpenJ9 => n.to_string(),
                    };
                    return Err(Trouble::Throw("java/lang/NegativeArraySizeException", Some(says)));
                }
            }
            Ins::Last => drop(answer),
            Ins::Holds => {
                self.drop(1);
                self.slots.push(answer.word()?);
            }
            Ins::TraceElements => {
                let m = jvm.trace_elements();
                self.call(jvm, m)?;
            }
            Ins::TraceElement => {
                let e = self.pop();
                let place = self.slots.last().and_then(|i| usize::try_from(*i).ok());
                match place.and_then(|i| jvm.traces.get(&e)?.get(i).copied()) {
                    Some((m, at)) => {
                        let m = jvm.trace_element(m, at);
                        self.call(jvm, m)?;
                    }
                    None => {
                        self.drop(2);
                        self.slots.push(0);
                    }
                }
            }
            Ins::WalkedFrames => {
                let m = jvm.walked_on_art();
                self.call(jvm, m)?;
            }
            Ins::WalkedFrame => {
                let (i, e) = (self.pop(), self.pop());
                match usize::try_from(i).ok().and_then(|i| jvm.traces.get(&e)?.get(i).copied()) {
                    Some((m, at)) => {
                        let m = jvm.walked_frame_on_art(m, at);
                        self.call(jvm, m)?;
                    }
                    None => {
                        self.drop(3);
                        self.slots.push(0);
                    }
                }
            }
            Ins::FieldAt => {
                let i = self.pop() as usize;
                let c = jvm.class_of(self.pop())?;
                self.slots.push(c.fields[i - 1].at as i64);
            }
            Ins::Scale { first } => {
                let c = &jvm.classes[jvm.mirrored(self.pop())? as usize];
                if c.element.is_none() {
                    return stop("the scale of no array")?;
                }
                self.slots.push(if first { jvm.offset_of_first(c.each) } else { c.each.size() as u64 } as i64);
            }
            Ins::FieldCount => {
                let c = jvm.class_of(self.pop())?;
                self.slots.push(c.fields.len() as i64);
            }
            Ins::NoteFile => jvm.unregistered_files.push_back(self.pop()),
            Ins::NotedFile => self.slots.push(jvm.unregistered_files.pop_front().unwrap_or(0)),
            Ins::CollectorBegins => self.slots.push(!std::mem::replace(&mut jvm.collector_begun, true) as i64),
            Ins::RawWord => {
                let c = jvm.class_names["java/lang/Object"];
                let at = jvm.make(c, OUTSIDE as u64 + 8, Kind::Raw) + OUTSIDE as i64;
                self.slots.push(at);
            }
            Ins::Allocate => {
                let n = self.pop();
                jvm.addresses_outside(n as u64)?;
                let at = jvm.allocates_native(n as u64, Site::of(self, t, true));
                self.slots.push(at);
            }
            // Whoever uses it from here on is told so.
            Ins::Free => {
                let at = self.pop() as u64;
                // After an error that the run was to go on from, nothing is freed.
                if at != 0 && jvm.fault_of_free(at).is_none() {
                    jvm.frees_native(at, Site::of(self, t, true));
                }
            }
            Ins::Resize => {
                let (n, at) = (self.pop() as u64, self.pop() as u64);
                jvm.addresses_outside(n)?;
                let (size, stays) = jvm.resizes_native(at, n, Site::of(self, t, true));
                self.slots.extend([size as i64, stays as i64]);
            }
            Ins::StoreBytes => {
                let (v, n) = (self.pop(), self.pop());
                let (offset, object) = (self.pop(), self.pop());
                let at = jvm.at_offset(object, offset, n)?;
                // HotSpot stores as many at once as the address and the number of them are multiples of.
                let size = 1 << (at | n as u64 | 8).trailing_zeros();
                let n = if object == 0 { jvm.fills(at, n as u64) } else { n as u64 };
                self.stores(jvm, at, vec![v as u8; n as usize], size);
            }
            Ins::Sys(s) => match s.done(jvm, &mut self.slots, answer)? {
                Left::Nothing => {}
                Left::Store(at, bytes) => self.stores(jvm, at, bytes, 1),
                Left::Scatter(mut all) => {
                    all.reverse();
                    if let Some((at, bytes)) = all.pop() {
                        self.stores(jvm, at, bytes, 1);
                        if let Some(First::Stores { then, .. }) = &mut self.first {
                            *then = all;
                        }
                    }
                }
                Left::Fill(at, bytes) => self.first = Some(First::Fill { at, bytes, text: None }),
            },
            Ins::Signers => {
                let c = jvm.mirrored(self.pop())?;
                self.slots.push(jvm.signers.get(&c).copied().unwrap_or(0));
            }
            Ins::SetSigners => {
                let (all, c) = (self.pop(), self.pop());
                jvm.signers.insert(jvm.mirrored(c)?, all);
            }
            Ins::Letters(l) => {
                let next = l.done(jvm, &mut self.slots, answer.bytes()?)?;
                self.stores_next(next);
            }
            Ins::Unmodelled(text) => return stop(jvm.texts[text as usize].to_string())?,
            Ins::Charsets(c) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                let next = c.done(jvm, &mut self.slots, input)?;
                self.stores_next(next);
            }
            Ins::ZipFiles(z) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                let next = z.done(jvm, &mut self.slots, input)?;
                self.stores_next(next);
            }
            Ins::Debugs(d) => {
                let next = d.done(jvm, &mut self.slots)?;
                self.stores_next(next);
            }
            Ins::Dexes(d) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                let next = d.done(jvm, &mut self.slots, input)?;
                self.stores_next(next);
            }
            Ins::ByMethodHandle(exact) => jvm.by_method_handle(exact, &mut self.slots)?,
            Ins::ShapeOf => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                jvm.has_shape(&mut self.slots, input)?;
            }
            Ins::MemberOfHandle => {
                let (target, kind) = (self.pop(), self.pop());
                let (m, at) = jvm.member_of_handle(kind, target)?;
                self.slots.push(at);
                self.call(jvm, m)?;
            }
            Ins::ByHandle(call) => jvm.by_handle(call, &mut self.slots)?,
            Ins::Crypto(c) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                let next = c.done(jvm, &mut self.slots, input)?;
                self.stores_next(next);
            }
            Ins::Regex(r) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                r.done(jvm, &mut self.slots, input)?;
            }
            Ins::Expat(e) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                let next = e.done(jvm, &mut self.slots, input)?;
                self.stores_next(next);
            }
            Ins::Bionic(b) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                let next = b.done(jvm, &mut self.slots, input)?;
                self.stores_next(next);
            }
            Ins::Zip(z) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                if let Left::Store(at, bytes) = z.done(jvm, &mut self.slots, input)? {
                    match jvm.way_of(Intrinsic::Zlib) {
                        Way::Whole if !bytes.is_empty() => self.first = Some(First::Put { at, bytes }),
                        _ => self.stores(jvm, at, bytes, 1),
                    }
                }
            }
            Ins::Digest(kind) => kind.done(jvm, &mut self.slots),
            Ins::RunsAlone(m) => {
                let base = self.frame().base as usize;
                jvm.runs_alone(m, base, &mut self.slots);
            }
            Ins::Cipher(kind) => kind.done(jvm, &mut self.slots),
            Ins::Number(kind) => kind.done(jvm, &mut self.slots),
            Ins::Row(r) => {
                let whole = jvm.takes_whole(self.frame().method);
                if !r.done(jvm, &mut self.slots, answer, whole)? {
                    self.frame().at -= 1;
                }
            }
            Ins::Sum(s) => {
                let asked = s.request(jvm, &self.slots)?;
                if !s.done(jvm, &mut self.slots, asked, answer)? {
                    self.frame().at -= 1;
                }
            }
            Ins::Text(t) => {
                if !t.done(jvm, &mut self.slots, answer)? {
                    self.frame().at -= 1;
                }
            }
            Ins::Scan(s) => {
                if !s.done(jvm, &mut self.slots, answer)? {
                    self.frame().at -= 1;
                }
            }
            Ins::SameText(s) => {
                if !s.done(jvm, &mut self.slots, answer)? {
                    self.frame().at -= 1;
                }
            }
            Ins::StringPart(s, m) => match s.done(jvm, &mut self.slots, answer)? {
                Then::Through => {}
                Then::Again => self.frame().at -= 1,
                Then::InJava => self.goes_to_java(jvm, m)?,
            },
            Ins::InJava(m) => self.goes_to_java(jvm, m)?,
            Ins::ZipMessage => {
                let s = match jvm.zip_message(self.top(0)) {
                    Some(text) => self.text(jvm, &text)?,
                    None => Some(0),
                };
                if let Some(s) = s {
                    self.drop(1);
                    self.slots.push(s);
                }
            }
            Ins::StaticBase => {
                let c = jvm.mirrored(self.pop())?;
                self.slots.push(jvm.classes[c as usize].statics_at as i64);
                if let Some(m) = jvm.sets_constants(c) {
                    self.call(jvm, m)?;
                }
            }
            Ins::FieldsOf => {
                let public = self.pop() != 0;
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.fields_of(c, public);
                self.call(jvm, m)?;
            }
            Ins::InheritedFields { named } => {
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.inherited_fields(c, named);
                self.call(jvm, m)?;
            }
            Ins::AndroidTells(tell) => {
                let slot = self.pop();
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.art_tells(c, slot as u32, tell)?;
                self.call(jvm, m)?;
            }
            Ins::Wanted(wants) => {
                let slot = self.pop();
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.wanted(c, slot as u32, wants)?;
                self.call(jvm, m)?;
            }
            Ins::Letter(l) => l.done(jvm, &mut self.slots)?,
            Ins::Proxies(p) => p.done(jvm, &mut self.slots)?,
            Ins::Objects(r) => r.done(jvm, &mut self.slots)?,
            Ins::MethodsOf(constructors) => {
                let public = self.pop() != 0;
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.methods_of(c, constructors, public);
                self.call(jvm, m)?;
            }
            Ins::MethodsOfInterfaces => {
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.methods_of_interfaces(c);
                self.call(jvm, m)?;
            }
            Ins::MethodsNamed => {
                let (takes, name) = (self.pop(), self.pop());
                let which = (jvm.literal(name)?.to_string(), jvm.literal(takes)?.replace('.', "/"));
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.methods_named(c, &which);
                self.call(jvm, m)?;
            }
            Ins::Invoker => {
                let slot = self.pop();
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.invoker(c, slot as u32)?;
                self.call(jvm, m)?;
            }
            Ins::IsSensitive => {
                let slot = self.pop() as usize;
                let file = &jvm.classes[jvm.mirrored(self.pop())? as usize].file;
                let m = file.as_ref().and_then(|f| f.methods.get(slot));
                self.slots.push(m.is_some_and(|m| m.sensitive) as i64);
            }
            Ins::AboutMember(what) => {
                let (flags, slot) = (self.pop(), self.pop());
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.about_member(c, slot as u32, flags as u16, what)?;
                self.call(jvm, m)?;
            }
            Ins::BuiltIn => {
                let name = match self.top(0) {
                    0 => String::new(),
                    name => jvm.literal(name)?.to_string(),
                };
                if !crate::jvm::native::files::built_in(&name, jvm.system) && !jvm.loads_library(&name) {
                    self.drop(1);
                    self.slots.push(0);
                }
            }
            // Only without a library: see `Jvm::is_played`.
            Ins::Native => {
                let m = self.frame().method;
                let (class, name) = (jvm.methods[m as usize].class, jvm.methods[m as usize].name.clone());
                let throw = jvm.native_missing(class, &name);
                self.call(jvm, throw)?;
            }
            Ins::Foreign(f) => f.done(jvm, self)?,
            Ins::AboutClass(what) => {
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.about_class(c, what)?;
                self.call(jvm, m)?;
            }
            Ins::Modules(Told::Location) => {
                let place = match self.top(0) {
                    0 => None,
                    name => jvm.package_location(jvm.literal(name)?),
                };
                let place = match place {
                    Some(place) => self.text(jvm, &place)?,
                    None => Some(0),
                };
                if let Some(p) = place {
                    self.drop(1);
                    self.slots.push(p);
                }
            }
            Ins::Modules(Told::Packages) => {
                if let Some(all) = self.text(jvm, &jvm.located_packages())? {
                    self.slots.push(all);
                }
            }
            Ins::Modules(what) => {
                let on = self.slots.split_off(self.slots.len() - what.takes());
                self.slots.extend(jvm.told_of_modules(what, &on)?);
            }
            Ins::HostOf => {
                let c = jvm.mirrored(self.top(0))?;
                if let Some(m) = jvm.host_first(c) {
                    return Err(Trouble::First(m));
                }
                self.drop(1);
                self.slots.push(jvm.mirror(jvm.host(c)));
            }
            Ins::Hostless(c) => {
                let why = jvm.object(self.pop())?.class;
                jvm.hostless.insert(c, jvm.classes[why as usize].name.to_string());
            }
            Ins::Sees(by, in_type) => {
                let c = jvm.mirrored(self.top(0))?;
                jvm.may_name(by, c).map_err(|why| if in_type { jvm.type_refused(by, c, why) } else { why })?;
            }
            Ins::NestMates => {
                let (a, b) = (jvm.mirrored(self.top(0))?, jvm.mirrored(self.top(1))?);
                for c in [b, a] {
                    if let Some(m) = jvm.host_first(c).filter(|_| a != b) {
                        return Err(Trouble::First(m));
                    }
                }
                self.drop(2);
                self.slots.push((jvm.host(a) == jvm.host(b)) as i64);
            }
            Ins::NeedsInit => {
                let c = jvm.mirrored(self.pop())?;
                self.slots.push((jvm.classes[c as usize].init != Init::Done) as i64);
            }
            Ins::CallMain => {
                let c = jvm.mirrored(self.top(0))?;
                let m = match jvm.usual_main(c) {
                    Some(m) => {
                        self.drop(1);
                        m
                    }
                    None => jvm.runs_other_main(),
                };
                self.call(jvm, m)?;
            }
            Ins::Main(of) => {
                let c = jvm.mirrored(self.pop())?;
                let none = || Stop("a program without a main method".into());
                let main = jvm.main_of(c).ok_or_else(none)?;
                let is_static = jvm.methods[main as usize].flags & 8 != 0;
                match of {
                    MainOf::IsStatic => self.slots.push(is_static as i64),
                    MainOf::Constructor => {
                        let m = jvm.resolve_method(c, "<init>()V").ok_or_else(none)?;
                        self.call(jvm, m)?;
                    }
                    MainOf::Call => {
                        if jvm.methods[main as usize].arguments == !is_static as u32 {
                            self.drop(1);
                        }
                        self.call(jvm, main)?;
                    }
                }
            }
            Ins::InitClass => {
                let c = jvm.mirrored(self.pop())?;
                if jvm.needs_init(c, t) {
                    let m = jvm.initializer(c);
                    self.call(jvm, m)?;
                }
            }
            Ins::ClassOf | Ins::ComponentType | Ins::PrimitiveClass | Ins::Superclass => {
                let v = self.top(0);
                let c = match ins {
                    Ins::ClassOf => Some(jvm.object(v)?.class),
                    Ins::Superclass => {
                        let c = &jvm.classes[jvm.mirrored(v)? as usize];
                        // An interface has none, though its class file names Object.
                        c.above.filter(|_| c.flags & 0x200 == 0)
                    }
                    Ins::ComponentType => {
                        let e = jvm.classes[jvm.mirrored(v)? as usize].element.clone();
                        e.map(|e| jvm.class_by_descriptor(&e)).transpose()?
                    }
                    _ => {
                        let name = jvm.literal(v)?.to_string();
                        Some(jvm.primitive(&name))
                    }
                };
                let m = c.map_or(0, |c| jvm.mirror(c));
                self.drop(1);
                self.slots.push(m);
            }
            Ins::IdentityHash => {
                let o = self.pop();
                self.slots.push(jvm.identity(o));
            }
            Ins::WhatWasNull => {
                let is_silent = match jvm.settings.get(&SAYS_WHAT_WAS_NULL) {
                    Some(says) => *says == 0,
                    None => jvm.is_given("ShowCodeDetailsInExceptionMessages") == Some(false),
                };
                let says = match if is_silent { None } else { jvm.what_was_null(self.top(0)) } {
                    Some(says) => self.text(jvm, &says)?,
                    None => Some(0),
                };
                if let Some(s) = says {
                    self.drop(1);
                    self.slots.push(s);
                }
            }
            Ins::ClassName => {
                let c = jvm.mirrored(self.top(0))?;
                let k = &jvm.classes[c as usize];
                let mut name = shown(&k.name);
                if jvm.is_of_hidden(k) {
                    name = hidden_told(&name);
                }
                if let Some(s) = self.text(jvm, &name)? {
                    self.drop(1);
                    self.slots.push(s);
                }
            }
            Ins::IsInstance => {
                let o = self.pop();
                let c = jvm.mirrored(self.pop())?;
                self.slots.push((o != 0 && jvm.is_a(jvm.object(o)?.class, c)) as i64);
            }
            Ins::IsAssignable => {
                let from = jvm.mirrored(self.pop())?;
                let to = jvm.mirrored(self.pop())?;
                self.slots.push(jvm.is_a(from, to) as i64);
            }
            Ins::Lanes => {
                let c = jvm.mirrored(self.top(0))?;
                let n = jvm.lanes(c)?;
                self.drop(1);
                self.slots.push(n);
            }
            Ins::IsArray | Ins::IsInterface | Ins::IsPrimitive => {
                let c = jvm.mirrored(self.pop())?;
                self.slots.push(jvm.classes[c as usize].is(ins) as i64);
            }
            Ins::NewOfClass => {
                let c = jvm.mirrored(self.pop())?;
                let k = &jvm.classes[c as usize];
                if k.element.is_some() || k.file.is_none() || k.flags & 0x600 != 0 {
                    let name = shown(&k.name);
                    return Err(Trouble::Throw("java/lang/InstantiationException", Some(name)));
                }
                self.frame().at -= 1;
                self.found = Some(Ins::New(c));
            }
            Ins::Descriptor => {
                let k = &jvm.classes[jvm.mirrored(self.top(0))? as usize];
                let mut text = match k.above.is_none() && k.file.is_none() {
                    true => primitive_letter(&k.name).to_string(),
                    false => descriptor_of(&plain(&k.name)),
                };
                // The JDK's way to show that no descriptor names it.
                if jvm.is_of_hidden(k) {
                    let number = text.rfind('+').expect("before its number");
                    text.replace_range(number..=number, ".");
                }
                if let Some(s) = self.text(jvm, &text)? {
                    self.drop(1);
                    self.slots.push(s);
                }
            }
            Ins::ArrayOfClass => {
                let n = self.top(0);
                let c = jvm.mirrored(self.top(1))?;
                let name = &jvm.classes[c as usize].name;
                // ART makes one of any depth this way, though no name has more.
                let most = jvm.flavour != Flavour::Art;
                if &**name == "void" || most && name.bytes().take_while(|b| *b == b'[').count() == MOST_DIMENSIONS {
                    return Err(Trouble::Throw("java/lang/IllegalArgumentException", None));
                }
                let array = jvm.array_of(c)?;
                self.drop(2);
                self.slots.push(n);
                self.frame().at -= 1;
                self.found = Some(Ins::NewArray(array));
            }
            Ins::FieldOffset => {
                let name = jvm.literal(self.pop())?.to_string();
                let c = &jvm.classes[jvm.mirrored(self.pop())? as usize];
                let Some(i) = c.fields.iter().rposition(|f| f.name == name) else {
                    return stop(format!("Unsafe's offset of {}.{name}", c.name))?;
                };
                self.push_of(true, c.fields[i].at as i64);
            }
            Ins::CopyChecks => {
                let [from, at, to, to_at, n] = [4, 3, 2, 1, 0].map(|i| self.top(i));
                let checked = jvm.copy_checks(from, at, to, to_at, n);
                let by = self.frames.len().checked_sub(2).map(|f| self.frames[f].method);
                let is_openj9 = match jvm.flavour {
                    Flavour::OpenJ9 => true,
                    Flavour::HotSpot | Flavour::Art => false,
                };
                checked.map_err(|e| match e {
                    // As in `finds_no_element`.
                    Trouble::Throw(INDEX, _) if is_openj9 && by.is_some_and(|m| jvm.compiled.contains_key(&m)) => {
                        Trouble::Throw(INDEX, None)
                    }
                    e => e,
                })?;
                self.drop(5);
                self.slots.push((from == to && at < to_at) as i64);
                if let Answer::Bytes(bytes) = answer {
                    self.first = Some(First::Put { at: jvm.element(to, to_at, jvm.each(to, Element::Any)?)?, bytes });
                    // Nothing is left for the loop.
                    let n = self.frame().base as usize + 4;
                    self.slots.take(n);
                    self.slots.set(n, 0);
                }
            }
            Ins::CopyNext(by, body) => self.copies_on(by as i64, body),
            Ins::CopyVector(by) => self.copies_by_vector(jvm, by)?,
            Ins::CopiesByVector => {
                let from = self.slots[base];
                let is = jvm.way_of(Intrinsic::ArrayCopy) == Way::Vector
                    && jvm.each(from, Element::Any)? != Element::Reference;
                // There a long goes in halves.
                let is = is && jvm.width != Width::Bits32;
                self.slots.push(is as i64);
            }
            Ins::GetVector(e, count) => {
                let (array, address) = (self.top(1), self.slots.known(0).and(self.slots.known(1)));
                let v = Vector::new(array, jvm.element(array, self.top(0), e)?, address, e, count, true);
                self.slots.leave(2);
                self.slots.fill_up(self.slots.len() + v.count as usize * v.slots as usize);
                self.first = Some(First::Vector(v));
            }
            Ins::PutVector(e, count) => {
                let n = count as usize * (1 + e.wide());
                let (array, address) = (self.top(n + 1), self.slots.known(n).and(self.slots.known(n + 1)));
                let at = jvm.element(array, self.top(n), e)?;
                if e == Element::Byte && &*jvm.class_of(array)?.name == "[Z" {
                    // As of one alone.
                    let to = self.slots.len();
                    for i in to - n..to {
                        let known = self.slots.known_at(i);
                        self.slots.begin(known);
                        self.slots.set(i, self.slots[i] & 1);
                    }
                    self.slots.end();
                }
                self.first = Some(First::Vector(Vector::new(array, at, address, e, count, false)));
            }
            Ins::GetStatic(_, _, e) => {
                self.slots.promised(e);
                self.push_of(e == Element::Wide, e.loaded(answer.word()?));
            }
            Ins::GetField(_, _, e) => {
                self.drop(1);
                self.slots.promised(e);
                self.push_of(e == Element::Wide, e.loaded(answer.word()?));
            }
            Ins::GetElement(e) => {
                let each = jvm.each(self.top(1), e)?;
                self.drop(2);
                self.slots.promised(each);
                self.push_of(e == Element::Wide, each.loaded(answer.word()?));
            }
            Ins::PutStatic(_, order, e) => {
                self.drop(1 + e.wide());
                self.after_store(order);
            }
            Ins::PutField(_, order, e) => {
                self.drop(2 + e.wide());
                self.after_store(order);
            }
            Ins::PutElement(e) => {
                self.drop(3 + e.wide());
                if e == Element::Any {
                    self.counts_on(jvm);
                }
            }
            Ins::GetAt(e, _) => {
                let e = jvm.field_at(self.top(1), self.top(0), e)?;
                self.drop(2);
                self.slots.promised(e);
                self.slots.push(e.loaded(answer.word()?));
            }
            Ins::PutAt(_, order) => {
                self.drop(3);
                self.after_store(order);
            }
            Ins::SwapAt(e, Swapping { tells, .. }) => {
                self.slots.leave(4);
                let e = if tells { e } else { Element::Int };
                self.slots.promised(e);
                self.slots.push(e.loaded(answer.word()?));
            }
            Ins::Enter if answer == Answer::Word(0) => self.call(jvm, jvm.blocked)?,
            Ins::Enter => {
                let monitor = self.pop();
                self.has_entered(self.frames.len() - 1, monitor);
            }
            // The frame that waits for it isn't the one that enters.
            Ins::EnterBlocked => {
                let monitor = self.pop();
                self.has_waited_for(jvm, monitor);
            }
            Ins::Leave => {
                let monitor = self.pop();
                self.has_left(monitor);
                self.tells(jvm, &answer)?;
            }
            Ins::Wait(_) => {
                self.drop(1);
                self.tells(jvm, &answer)?;
            }
            Ins::Again => self.drop(1),
            Ins::Entered => {
                let monitor = self.slots[self.frames.last().expect("a frame").base as usize];
                self.has_waited_for(jvm, monitor);
            }
            Ins::MayLeave => self.slots.push(self.may_leave(jvm) as i64),
            Ins::TakeTold => self.slots.push(Element::Reference.loaded(answer.word()?)),
            Ins::SwapTold | Ins::SwapTime => {
                self.drop(2);
                self.slots.push(answer.word()?);
            }
            Ins::TryAgain(_) => {
                self.drop(1);
                self.slots.push(answer.word()?);
            }
            Ins::Notify(_) | Ins::TakeFreed => {
                if let Ins::Notify(_) = ins {
                    self.drop(1);
                }
                let Answer::Words(who) = answer else { return stop("a notice without an answer")? };
                // In the order of the objects' addresses, as the collector's other lists are.
                let of = |w: &i64| u32::try_from(*w).ok().map(|t| jvm.threads.objects_of(t));
                let mut threads: Vec<i64> = who.iter().filter_map(of).flatten().collect();
                threads.sort_unstable();
                threads.dedup();
                let before = self.slots.len();
                self.slots.extend(threads.into_iter().chain(who.iter().filter(|w| **w < 0).map(|w| -w)));
                self.slots.push((self.slots.len() - before) as i64);
            }
            Ins::NotifiedVirtual if &*jvm.class_of(self.top(0))?.name == "java/lang/VirtualThread" => {
                let m = jvm.tells_notified();
                self.call(jvm, m)?;
            }
            Ins::NotifiedVirtual => self.slots.push(0),
            Ins::Unpark | Ins::Interrupt => self.drop(1),
            Ins::Park | Ins::Sleep => self.drop(2),
            Ins::Woken(_) => {
                self.drop(3);
                self.slots.push(answer.word()?);
            }
            Ins::Now(what) => {
                let now = answer.word()?;
                let value = match what {
                    Now::Nanos => now,
                    Now::Millis => now.div_euclid(1_000_000),
                    Now::Summer => jvm.zone().is_some_and(|z| z.is_summer(now.div_euclid(1_000_000_000))) as i64,
                    // HotSpot: -1 if the offset is 2^32 seconds away or more.
                    Now::Since => {
                        let from = self.pop();
                        let seconds = now.div_euclid(1_000_000_000).saturating_sub(from);
                        let far = seconds.unsigned_abs() >= 1 << 32;
                        if far {
                            -1
                        } else {
                            seconds * 1_000_000_000 + now.rem_euclid(1_000_000_000)
                        }
                    }
                };
                self.slots.push(value);
            }
            Ins::Until(u) => {
                let (deadline, from_now) = u.from(&self.slots, jvm);
                self.drop(u.operands());
                let deadline = match deadline {
                    None => [0, 0],
                    Some(d) if from_now => [1 + (d.clock == Clock::Real) as i64, answer.word()?.saturating_add(d.at)],
                    Some(d) => [1 + (d.clock == Clock::Real) as i64, d.at],
                };
                self.slots.extend(deadline);
            }
            Ins::AsLength if answer == Answer::Own => {}
            Ins::AsLength => {
                self.drop(2);
                self.slots.extend([1, answer.word()?]);
            }
            Ins::Collect if jvm.flavour == Flavour::Art => self.slots.push(answer.word()?),
            Ins::Collect | Ins::ListLock(_) => {}
            Ins::ClearInterrupt | Ins::LoadFence | Ins::Fence | Ins::StoreFence(_) => {}
            Ins::InitLeave(_) => self.tells(jvm, &answer)?,
            Ins::InitEnter(c) => {
                if answer == Answer::Word(0) {
                    self.slots.push(jvm.classes[c as usize].statics_at as i64);
                    self.call(jvm, jvm.blocked)?;
                }
            }
            Ins::Fails => {
                if std::mem::take(&mut self.fails) {
                    return Err(Trouble::Throw("java/lang/OutOfMemoryError", Some(crate::jvm::limits::THREADS.into())));
                }
            }
            Ins::Uncaught => {
                let (e, name) = (self.pop(), self.pop());
                let (class, name) = (told(&jvm.class_of(e)?.name), jvm.literal(name)?);
                let text =
                    format!("\nException: {class} thrown from the UncaughtExceptionHandler in thread \"{name}\"\n");
                self.first = Some(First::Say(2, text));
            }
            Ins::Shared(of_stack) => self.slots.push(jvm.shared_error(of_stack)),
            Ins::Exhausted => {
                let message = self.top(0);
                let (e, is_new) = jvm.error(message)?;
                let depth = match (is_new, jvm.flavour) {
                    (false, _) => 0,
                    (true, Flavour::HotSpot | Flavour::Art) => self.keep_prepared_trace(jvm, e),
                    (true, Flavour::OpenJ9) => self.keep_trace(jvm, e, None)?,
                };
                self.drop(1);
                self.slots.extend([e, depth]);
            }
            Ins::Overflowed => {
                let (m, e) = (self.pop(), self.pop());
                let depth = self.keep_trace(jvm, e, (m != 0).then_some(m as u32))?;
                self.slots.push(depth);
                self.scoped = 0;
            }
            Ins::Used => self.push_of(true, jvm.used as i64),
            Ins::MostUsed => self.push_of(true, jvm.most_used as i64),
            Ins::Part(holds) => self.push_of(true, jvm.held(holds).0 as i64),
            Ins::MostOfPart(holds) => self.push_of(true, jvm.held(holds).1 as i64),
            Ins::Left(holds) => self.push_of(true, jvm.left(holds) as i64),
            Ins::MostAnew(holds) => jvm.most_anew(holds),
            Ins::Notice(told) => self.notices(jvm, told)?,
            Ins::Collections => self.push_of(true, jvm.collected.times as i64),
            Ins::ClassesLoaded(gone) => {
                let all = (0..).zip(jvm.classes.iter()).filter(|(_, c)| c.file.is_some());
                self.push_of(true, all.filter(|(c, _)| !gone || jvm.unloaded.contains(c)).count() as i64)
            }
            Ins::ThreadsBegun => self.push_of(true, jvm.threads.len() as i64),
            Ins::Processors => self.push_of(false, jvm.counted_processors() as i64),
            Ins::Spawn => {
                let (object, daemon) = (self.pop(), self.pop());
                let new = answer.word()? as u32;
                jvm.threads.insert(object, new);
                if daemon != 0 {
                    jvm.daemons.insert(new);
                }
            }
            Ins::Send => self.drop(3),
            Ins::Receive => {
                self.drop(1);
                let bytes = answer.bytes()?;
                let at = jvm.make_array(jvm.array_of_bytes(), bytes.len() as u32);
                self.slots.push(at);
                self.first = Some(First::Fill { at: jvm.bytes_of(at) as i64, bytes, text: None });
            }
            Ins::Exact(f) => {
                // The second half of each is 0.
                let mut next = || {
                    self.drop(1);
                    self.pop()
                };
                let y = if f.takes() == 2 { next() } else { 0 };
                let x = next();
                self.push_of(true, calculate(self.slots.nans, ins, &[x, 0, y]));
            }
            Ins::High | Ins::Join | Ins::Split(..) | Ins::Together(..) => unreachable!("no code has it"),
            Ins::Stop(_) => unreachable!("stopped before it"),
        }
        Ok(())
    }

    /// Next it stores these, from there on, so many at once.
    fn stores(&mut self, jvm: &Jvm, at: u64, mut bytes: Vec<u8>, size: u8) {
        let at = jvm.marked_if_native(at, bytes.len() as u64);
        bytes.reverse();
        if !bytes.is_empty() {
            self.first = Some(First::Stores { at, bytes, size, then: vec![] });
        }
    }

    fn after_store(&mut self, order: Order) {
        if order == Order::Volatile {
            self.first = Some(First::Volatile);
        }
    }

    /// OpenJ9's compiled code throws of an index itself, and says no more. The interpreter's frames are already there.
    fn finds_no_element(&mut self, jvm: &Jvm) -> Result<(), Trouble> {
        let i = match self.instruction(jvm) {
            Ins::GetElement(_) => 0,
            Ins::PutElement(e) => 1 + e.wide(),
            _ => return Ok(()),
        };
        let (array, i) = (self.top(i + 1), self.top(i));
        if array == 0 || (0..jvm.length(array)?).contains(&i) {
            return Ok(());
        }
        self.frame().at += 1;
        Err(Trouble::Throw(INDEX, None))
    }

    /// One frame further on the way to the handler.
    fn unwind(&mut self, jvm: &mut Jvm, e: i64, answer: &Answer) -> Result<(), Trouble> {
        // Simple: the interpreter looks for a handler, not the compiled code.
        if let Some(exit) = self.throws_in_compiled(jvm) {
            let f = self.frames.last_mut().expect("it threw in one");
            if let Some(takes) = jvm.compiled.get(&f.method).and_then(|c| c.takes.get(&f.at)) {
                f.at = *takes;
                self.slots.truncate(f.base as usize + jvm.methods[f.method as usize].locals as usize);
                self.slots.push(e);
                return Ok(());
            }
            self.first = Some(First::Unwind(e));
            return self.leaves(jvm, exit);
        }
        let handler = match self.handler(jvm, e) {
            Ok(h) => h,
            Err((name, at)) => {
                let asks = jvm.methods[self.frame().method as usize].class;
                let kept = jvm.kept_plainly(&name);
                let m = match jvm.unresolved.get(&(asks, kept.as_str().into())) {
                    // That is thrown instead, and as HotSpot has it: from where the handler is.
                    Some(why) => {
                        let why = *why;
                        self.slots.push(why.0);
                        self.frame().at = at + 1;
                        jvm.absent_again(&kept, why)?
                    }
                    None => {
                        self.slots.push(e);
                        jvm.after_loading(&name, asks)
                    }
                };
                return self.call(jvm, m);
            }
        };
        let Some(f) = self.frames.last_mut() else { return stop("an exception with no frame left")? };
        let base = f.base as usize;
        if let Some(at) = handler {
            (f.at, f.again) = (at, false);
            self.slots.truncate(base + jvm.methods[f.method as usize].locals as usize);
            self.slots.push(e);
            return Ok(());
        }
        self.first = Some(First::Unwind(e));
        if std::mem::take(&mut f.fences) {
            return Ok(());
        }
        let monitor = std::mem::take(&mut f.monitor);
        if monitor != 0 {
            self.has_left(monitor);
            if let Answer::Word(v @ 1..) = answer {
                // That first, and from there it goes on unwinding.
                self.first = None;
                self.slots.extend([e, *v]);
                let m = jvm.tells_and_throws();
                return self.call(jvm, m);
            }
            return Ok(());
        }
        // A block's monitor that it still holds: HotSpot lets it go and throws another exception instead.
        if let Some(monitor) = self.left_locked(jvm) {
            // Simple: this method's handlers are asked for the other one as well.
            self.first = None;
            self.slots.push(monitor);
            let m = jvm.leaves_and_throws();
            return self.call(jvm, m);
        }
        // The delayed one takes the place of what was thrown.
        if self.was_reserved() {
            self.first = None;
            return Err(Trouble::Delayed);
        }
        self.slots.truncate(base);
        self.frames.pop();
        self.entries.retain(|e| (e.frame as usize) < self.frames.len());
        if self.frames.is_empty() {
            let name = &jvm.class_of(e)?.name;
            return stop(format!("an exception that nothing takes, {name}, from\n{}", jvm.trace(e)))?;
        }
        Ok(())
    }

    fn stores_next(&mut self, next: Next) {
        match next {
            Next::Nothing => {}
            Next::Fill(at, bytes) => self.first = Some(First::Fill { at, bytes, text: None }),
            Next::Store(at, bytes) => self.first = Some(First::Put { at, bytes }),
        }
    }

    /// The method that this call comes to, by its object. `first`: it hasn't worked yet.
    fn selected(&mut self, jvm: &mut Jvm, call: Ins, first: bool) -> Result<u32, Trouble> {
        let (selector, m, interface) = match call {
            Ins::CallInterface(s, m, i) => (s, m, Some(i)),
            Ins::CallVirtual(s, m) => (s, m, None),
            _ => unreachable!("only those two ask the object"),
        };
        let on = self.top(jvm.methods[m as usize].arguments as usize - 1);
        jvm.selected(on, selector, m, interface, first)
    }

    fn find(&mut self, jvm: &mut Jvm, t: u32, r: u32) -> Result<(), Trouble> {
        // The class isn't even looked for (JVMS 6.5), and may be one that isn't there.
        match jvm.refs[r as usize] {
            // What comes of it is that null, or false: 0 either way.
            Ref::Cast(_) | Ref::InstanceOf(_) if self.top(0) == 0 => return Ok(()),
            _ => (),
        }
        let by = self.frame().method;
        let (caller, mut found) = (jvm.methods[by as usize].class, jvm.find(r, t, by)?);
        // What makes a constant for a class asks as that class does.
        let caller = match jvm.refs[r as usize] {
            Ref::Constant { class, .. } | Ref::Named { by: class, .. } => class,
            _ => caller,
        };
        // A call that throws for the class of its object is looked for anew the next time.
        if let Found::Keep(ins @ (Ins::CallVirtual(..) | Ins::CallInterface(..))) = found {
            if self.slots.all_there() || self.waits_for(jvm, ins).is_none() {
                self.selected(jvm, ins, true)?;
            } else {
                // The object isn't loaded yet: the next time then shows whether that can stay.
                found = Found::Once(ins);
            }
        }
        // Whatever it is, this instruction comes again; or what it became does.
        self.frame().at -= 1;
        let f = *self.frame();
        match found {
            Found::Keep(ins) => jvm.methods[f.method as usize].code[f.at as usize] = ins,
            Found::Once(ins) => self.found = Some(ins),
            Found::Load(name)
                if name.contains("//")
                    || jvm.unresolved.contains_key(&(caller, jvm.kept_as(r, &name).as_str().into())) =>
            {
                self.frame().at += 1;
                let kept = jvm.kept_as(r, &name);
                if let Some(why) = jvm.unresolved.get(&(caller, kept.as_str().into())) {
                    let why = *why;
                    self.slots.push(why.0);
                    let m = jvm.absent_again(&kept, why)?;
                    return self.call(jvm, m);
                }
                self.frame().again = true;
                let m = jvm.loading_as(&name, For::Class(caller), &kept);
                self.call(jvm, m)?;
            }
            Found::Load(name) => self.load(name),
            // Until that is done the frame stands behind this instruction, as in any call: what is thrown comes from it.
            Found::Init(c) => {
                self.frame().at += 1;
                self.frame().again = true;
                let m = jvm.initializer(c);
                self.call(jvm, m)?;
            }
            Found::Ask(m) => {
                self.frame().at += 1;
                self.frame().again = true;
                self.call(jvm, m)?;
            }
            Found::Text(s) => {
                self.frame().at += 1;
                self.text(jvm, &s)?;
            }
        }
        Ok(())
    }

    fn loaded(
        &mut self,
        jvm: &mut Jvm,
        t: u32,
        mut classes: Vec<Loading>,
        stage: Stage,
        answer: Answer,
    ) -> Result<(), Trouble> {
        let alone = classes.len() == 1;
        let l = classes.last_mut().expect("one to load");
        let stage = match stage {
            Stage::Open if jvm.flavour == Flavour::Art => match jvm.in_mapped_dex(&l.name) {
                Some(file) => {
                    l.file = Some(Arc::new(file?));
                    Stage::Define
                }
                None if alone && self.instruction(jvm) == Ins::ClassForName => {
                    self.pop();
                    self.slots.push(0);
                    self.frame().at += 1;
                    return Ok(());
                }
                None => {
                    let asks = self.asks(jvm);
                    self.frame().at += 1;
                    let m = jvm.not_there(&l.name, &l.name, asks);
                    return self.call(jvm, m);
                }
            },
            Stage::Open => match answer {
                Answer::Error(_) if l.place(jvm) + 1 < if jvm.java_loads { THE_PROGRAMS } else { PLACES.len() } => {
                    l.place = l.place(jvm) + 1;
                    Stage::Open
                }
                Answer::Error(_) if jvm.for_boot.contains_key(&l.name) => {
                    l.file = Some(Arc::new(ClassFile::read(&jvm.for_boot[&l.name])?));
                    jvm.keeps_original(&l.name, 0, jvm.for_boot[&l.name].to_vec());
                    self.asks_about(jvm, t, l)?;
                    Stage::Define
                }
                Answer::Error(_) if l.ahead => {
                    classes.pop();
                    self.first = Some(First::Load { classes, stage: Stage::Define });
                    return Ok(());
                }
                // Who asks for it by name is told so.
                Answer::Error(_) if alone && self.instruction(jvm) == Ins::ClassForName => {
                    self.pop();
                    self.slots.push(0);
                    self.frame().at += 1;
                    return Ok(());
                }
                Answer::Error(_) => {
                    let asks @ (caller, asked) = self.asks(jvm);
                    let mut told = l.name.to_string();
                    if let Some(r) = asked {
                        let kept = jvm.kept_as(r, &l.name);
                        let is_openj9 = match jvm.flavour {
                            Flavour::OpenJ9 => true,
                            Flavour::HotSpot | Flavour::Art => false,
                        };
                        if caller > 0 && is_openj9 {
                            jvm.unresolved.insert((caller, kept.as_str().into()), (0, 0));
                        }
                        told = jvm.told_as(&l.name, &kept).into();
                    }
                    self.frame().at += 1;
                    let m = jvm.not_there(&l.name, &told, asks);
                    return self.call(jvm, m);
                }
                a => Stage::Read(a.word()? as u32),
            },
            Stage::Read(fd) => {
                let bytes = answer.bytes()?;
                let read = jvm.parsed(&bytes, Some(&l.name), l.place == THE_PROGRAMS);
                let mut file = match read.and_then(|f| jvm.is_as_asked_for(&f, Some(&l.name)).map(|()| f)) {
                    Ok(file) => file,
                    Err(e) => {
                        self.frame().at += 1;
                        return Err(e);
                    }
                };
                jvm.keeps_original(&file.name, 0, bytes);
                if l.place == THE_PROGRAMS {
                    file.not_the_jdks(jvm.choices.contended_in_programs);
                }
                l.file = Some(Arc::new(file));
                Stage::Close(fd)
            }
            Stage::Close(_) => {
                self.asks_about(jvm, t, l)?;
                Stage::Define
            }
            Stage::Define => {
                let file = l.file.clone().expect("read");
                // A class comes after those above it. Another thread may have been quicker.
                let mut above = file.interfaces.iter().chain((!file.super_name.is_empty()).then_some(&file.super_name));
                match above.find(|n| !jvm.class_names.contains_key(n.as_str())) {
                    Some(n) if classes.iter().any(|c| c.name == *n) => {
                        self.frame().at += 1;
                        return Err(Trouble::Throw("java/lang/ClassCircularityError", jvm.flavour.circular(n)));
                    }
                    Some(n) => {
                        classes.push(Loading { name: n.clone(), place: 0, file: None, ahead: false });
                        Stage::Open
                    }
                    None => {
                        // Then, once, the classes of its fields that can't hold null. That one isn't there is no error.
                        let is_new = |n: &&String| {
                            !jvm.class_names.contains_key(n.as_str()) && classes.iter().all(|c| c.name != **n)
                        };
                        if let Some(n) = file.ahead.iter().find(is_new).filter(|_| jvm.has_values()).cloned() {
                            let mut rest = (*file).clone();
                            rest.ahead.retain(|a| *a != n);
                            classes.last_mut().expect("one to load").file = Some(Arc::new(rest));
                            classes.push(Loading { name: n, place: 0, file: None, ahead: true });
                            self.first = Some(First::Load { classes, stage: Stage::Open });
                            return Ok(());
                        }
                        if let Err(e) = jvm.may_be_defined(&file) {
                            self.frame().at += 1;
                            return Err(e);
                        }
                        jvm.define(file.clone())?;
                        jvm.was_defined(jvm.class_names[file.name.as_str()]);
                        classes.pop();
                        if classes.is_empty() {
                            return Ok(());
                        }
                        Stage::Define
                    }
                }
            }
        };
        self.first = Some(First::Load { classes, stage });
        Ok(())
    }

    /// Agents may change a class before it is defined. If they are to be asked first, all comes again after that.
    fn asks_about(&mut self, jvm: &mut Jvm, t: u32, l: &mut Loading) -> Result<(), Trouble> {
        let file = l.file.clone().expect("read");
        if l.place == THE_PROGRAMS || jvm.agents.is_empty() {
            return Ok(());
        }
        match jvm.answered_for(t, &l.name, file) {
            Ok(file) => l.file = Some(file),
            Err(e) => {
                self.frame().at += 1;
                if matches!(e, Trouble::First(_)) {
                    jvm.texts.push(l.name.clone());
                    self.slots.push(jvm.texts.len() as i64 - 1);
                }
                return Err(e);
            }
        }
        Ok(())
    }

    /// How many calls deep it is.
    pub fn depth(&self) -> usize {
        self.frames.len()
    }

    /// Its frames, the innermost first, each with its line, its next instruction, its locals and its operands.
    pub fn shown(&self, jvm: &Jvm) -> String {
        let mut out = String::new();
        match &self.first {
            Some(First::Load { classes, .. }) => {
                let names: Vec<_> = classes.iter().map(|c| c.name.as_str()).collect();
                out += &format!("  loading {}\n", names.join(", for it "));
            }
            Some(First::Unwind(e)) => {
                out += &format!("  thrown: {}\n{}", jvm.place(*e as u64).unwrap_or_default(), jvm.trace(*e));
            }
            _ => {}
        }
        out + &frames_shown(jvm, &self.frames, &self.slots, true, self.found)
    }
}

/// Lines of these frames, from the inside out. `stands`: the innermost isn't in a call, but before an instruction: this
/// one, if it was found for it once.
pub(crate) fn frames_shown(jvm: &Jvm, frames: &[Frame], slots: &[i64], stands: bool, found: Option<Ins>) -> String {
    let mut out = String::new();
    let mut end = slots.len();
    for (i, f) in frames.iter().rev().enumerate() {
        let innermost = stands && i == 0;
        let m = &jvm.methods[f.method as usize];
        let base = f.base as usize;
        let operands = (base + m.locals as usize).min(end);
        // In a frame that called, the call.
        let at = f.at as usize - (!innermost && f.at > 0) as usize;
        let line = jvm.line(m, at).map_or(String::new(), |l| format!(" line {l}"));
        let ins = match found.filter(|_| innermost).or(m.code.get(at).copied()) {
            Some(ins) => jvm.named(ins),
            None => "the end".into(),
        };
        let (l, o) = (&slots[base..operands], &slots[operands..end]);
        let how = match m.own {
            Some(_) => " intrinsic",
            None if jvm.compiled.contains_key(&f.method) => " compiled",
            None => "",
        };
        out += &format!("  {}{how}{line}: {ins}; locals {l:?}, operands {o:?}\n", m.name);
        end = base;
    }
    out
}

impl Thread {
    /// The class of a method on the stack, as a native method sees it that asks for its caller's, or its caller's caller's.
    fn caller(&self, jvm: &mut Jvm, n: usize) -> i64 {
        // Under this method's frame, the one that asks.
        let all = self.frames.iter().rev().flat_map(|f| jvm.frames_in(f.method, f.at.saturating_sub(1)).rev());
        let all = all.map(|f| &jvm.methods[f.0 as usize]);
        // Not the JVM's own frames, nor those by which reflection calls: on 17 they are of other classes than later.
        let accessors = ["MethodAccessorImpl", "ConstructorAccessorImpl"];
        let accessors = accessors.map(|n| jvm.class_names.get(&*format!("jdk/internal/reflect/{n}")).copied());
        let mut all = all.filter(|m| m.member.is_some()).skip(n + 1).filter(|m| {
            let of = &jvm.classes[m.class as usize];
            let form = jvm.member_of(m).is_some_and(|m| m.of_form);
            let calls = accessors.iter().flatten().any(|a| of.all.contains(a));
            !calls && !m.name.starts_with(INVOKE) && !form
        });
        let c = all.next().map(|m| m.class);
        drop(all);
        c.map_or(0, |c| jvm.mirror(c))
    }
}
