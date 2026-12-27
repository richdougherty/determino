//! A JVM as a guest: a straight interpreter of instructions made from class files. The bytes of objects, arrays and
//! static fields are in the process's memory and are read and written by request; what an object is of and how long
//! an array is never changes once it is made, and is the JVM's own.
//!
//! The JDK's classes are its real class files; its native methods are short lists of the same instructions
//! (`jvm/native/mod.rs`). The garbage collector is `jvm/collect.rs`; the heap only grows.

pub(crate) mod ciphers;
pub mod classfile;
pub mod collect;
pub(crate) mod continuations;
pub(crate) mod digests;
pub mod image;
pub mod intrinsics;
mod launcher;
pub(crate) mod layout;
pub mod limits;
pub mod link;
pub(crate) mod loaders;
pub mod modules;
pub(crate) mod native;
pub(crate) mod nulls;
pub(crate) mod numbers;
pub(crate) mod resolve;
pub(crate) mod rows;
pub(crate) mod scans;
pub(crate) mod slots;
pub(crate) mod sums;
pub(crate) mod texts;
pub(crate) mod verify;
pub mod version;

use crate::compiler::Compiled;
use crate::guest::{stop, Answer, By, Bytes, Request, Stop};
use crate::jvm::ciphers::Cipher;
use crate::jvm::classfile::{text_of, ClassFile, Const};
use crate::jvm::collect::{Collects, Wishes};
use crate::jvm::continuations::{Entry, Frozen, Walk};
use crate::jvm::digests::Digest;
use crate::jvm::intrinsics::{Intrinsic, Way};
use crate::jvm::layout::{Width, OUTSIDE};
use crate::jvm::link::{class_in, descriptor_of, primitive_letter, Found};
use crate::jvm::loaders::{is_lambda, is_name, plain, seen_by, shown, told, For, MOST_DIMENSIONS};
use crate::jvm::modules::Told;
use crate::jvm::numbers::Number;
use crate::jvm::rows::Row;
use crate::jvm::scans::Scan;
use crate::jvm::slots::Slots;
use crate::jvm::sums::Sum;
use crate::jvm::texts::Text;
use crate::jvm::version::Version;
use crate::memory::arm::Known;
use crate::memory::hotspot::{FullBarriers, Stays};
use crate::memory::{Memory, Order, Swap, Swaps};
use crate::os::clock::{Clock, Deadline};
use crate::os::sys::{Left, Sys};
use crate::os::system::System;
use crate::os::threads::Report;
use crate::quirks::Quirk;
use crate::shared::Shared;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::sync::Arc;

/// How often a thread waited, and for how long while that was measured.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(crate) struct Waited {
    pub times: u32,
    pub nanos: i64,
    /// It waits now, and began when this was the time.
    pub since: Option<i64>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Jvm {
    pub main: String,
    /// Of the JDK whose classes it runs.
    pub version: Version,
    /// The faults that it has.
    pub quirks: BTreeSet<Quirk>,
    /// How HotSpot's intrinsics are done, where somebody has said so. See `jvm/intrinsics.rs`.
    pub(crate) ways: BTreeMap<Intrinsic, Way>,
    pub(crate) class_path: String,
    /// The processor's, by the name that Java has for it: `os.arch`.
    pub architecture: String,
    /// Its machine has IPv6.
    pub ipv6: bool,
    /// Its JDK's whole version, and who made that.
    pub(crate) build: [String; 2],
    /// What C2 makes of full barriers for it.
    pub(crate) full_barriers: FullBarriers,
    pub width: Width,
    /// Whose class files it runs.
    pub system: System,
    pub(crate) java_loads: bool,
    /// What Java leaves open, and a real JVM answers in its own way or in another in each run, follows from this: the
    /// hashes of objects without one of their own, the order of Set.of's and Map.of's elements, and that of the methods
    /// of a class by reflection. The same salt gives the same answers. 0: hashes count up, methods are as in the file.
    /// To be set before the first step.
    pub salt: u64,
    /// To be set before the first step, too.
    pub collects: Collects,
    /// Of whoever drives, for the next collection.
    pub wishes: Wishes,
    /// Of each thread: so many calls of Java methods deep, and no deeper. 0: no limit. Before the first step, as the next.
    pub stack: u32,
    /// So many bytes of objects, and no more. 0: no limit. See `jvm/limits.rs`.
    pub heap: u64,
    /// What `main` is given. Before the first step.
    pub arguments: Vec<String>,
    /// `NAME=value` each. Before the first step, too.
    pub environment: Vec<String>,
    /// Where it was started.
    pub(crate) directory: String,
    /// Are the assertions of the program's classes on?
    pub(crate) asserts: bool,
    /// How many processors `Runtime` tells of. It is only what it says: whoever drives decides how many threads go on.
    pub processors: u32,
    /// The bytes of all objects but those that the last look for room found nobody can reach.
    pub(crate) used: u64,
    /// The most that it was, since the program last asked to begin anew.
    pub(crate) most_used: u64,
    /// How many OutOfMemoryErrors with a trace of their own are left; and after those the one for each message.
    pub(crate) errors: u8,
    pub(crate) last_errors: BTreeMap<String, i64>,
    /// The JDK's threads that look after cleared references have begun, or are about to.
    pub(crate) collector_begun: bool,
    /// The number of the socket that `sun.nio.ch` puts in the place of one that is being closed.
    pub(crate) dead: u32,
    pub(crate) classes: Shared<Vec<Class>>,
    pub(crate) class_names: Shared<BTreeMap<Arc<str>, u32>>,
    pub(crate) methods: Shared<Vec<Method>>,
    /// By `Class.name(descriptor)`.
    pub(crate) method_names: Shared<BTreeMap<Arc<str>, u32>>,
    pub(crate) selectors: Shared<BTreeMap<Arc<str>, u32>>,
    /// By the selector of a name and descriptor: those of the packages that have a package-private method of it.
    pub(crate) within: Shared<BTreeMap<u32, Vec<u32>>>,
    /// What instructions name that hasn't been found yet.
    pub(crate) refs: Shared<Vec<Ref>>,
    pub(crate) switches: Shared<Vec<Switch>>,
    pub(crate) texts: Shared<Vec<String>>,
    pub(crate) bytes: Shared<Vec<Vec<u8>>>,
    pub(crate) interned: Shared<BTreeMap<String, i64>>,
    /// By what names it: the method that a call through a method handle or an invokedynamic goes to, and an object that
    /// it is given last (0: none).
    /// The program's own class loaders, in the order in which they first had to do with a class. See `jvm/loaders.rs`.
    pub(crate) loaders: Vec<i64>,
    pub(crate) modules: Shared<crate::jvm::modules::Table>,
    /// Properties that the JVM has from its options.
    pub(crate) options: Vec<(String, String)>,
    /// Its options as they were given.
    pub(crate) given: Vec<String>,
    /// Classes that these are given to define, before those above them are there, by the text of their name.
    pub(crate) read: BTreeMap<u32, Arc<ClassFile>>,
    /// Which class asked for which, by the text of its name, in vain, and why: it isn't looked for again.
    #[serde(with = "crate::memory::pairs")]
    pub(crate) unresolved: BTreeMap<(u32, Arc<str>), i64>,
    /// The frames of continuations that have yielded, by the object that stands for them.
    pub(crate) frozen: BTreeMap<i64, Frozen>,
    /// What StackWalkers have still to tell, by the walker.
    pub(crate) walks: BTreeMap<i64, Walk>,
    /// Classes whose host wasn't there, and the class of the error by which that is known.
    pub(crate) hostless: BTreeMap<u32, String>,
    /// The protection domains that classes were defined with.
    pub(crate) domains: BTreeMap<u32, i64>,
    /// Who signed a class: an array.
    pub(crate) signers: BTreeMap<u32, i64>,
    pub(crate) linked: BTreeMap<u32, (u32, u32)>,
    /// What is kept of an initialization that failed: an exception to be the cause of others, or null.
    pub(crate) failures: BTreeMap<u32, i64>,
    /// Which of the program's classes have been looked at, and for those where that goes on, how far it is.
    pub(crate) checked: BTreeSet<u32>,
    /// `-XX:-BytecodeVerificationRemote`: they aren't.
    pub(crate) verifies: bool,
    pub(crate) checks: BTreeMap<u32, (crate::jvm::verify::Checked, usize)>,
    /// By class and constant: those that the JDK's code made.
    pub(crate) resolved: BTreeMap<u64, i64>,
    /// The code that was compiled, by its number as a method. See `compiler/mod.rs`.
    pub(crate) compiled: BTreeMap<u32, Compiled>,
    /// Of those, which one is run: by the method and where it begins, 0 or a loop's first instruction.
    pub(crate) versions: BTreeMap<(u32, u32), u32>,
    /// The threads by their Thread objects, once they were started.
    pub(crate) threads: BTreeMap<i64, u32>,
    /// The method for a monitor that another thread has.
    pub(crate) blocked: u32,
    /// Those whom the JVM doesn't wait for at its end.
    pub(crate) daemons: BTreeSet<u32>,
    /// Directories that are being read: the names that are left, the next one last.
    pub(crate) listings: BTreeMap<i64, Vec<Listed>>,
    /// What zlib keeps, by the number that a Deflater or Inflater has for it.
    pub(crate) streams: BTreeMap<i64, crate::zip::Stream>,
    /// Where an exception was made: methods and places in them, the innermost first.
    pub(crate) traces: BTreeMap<i64, Vec<(u32, u32)>>,
    /// What is told of threads and hasn't been read yet, by the object that it is asked with: see `os/threads.rs`.
    pub(crate) reports: BTreeMap<i64, VecDeque<i64>>,
    /// By Thread object: how it was blocked at a monitor, and how it waited, parked or slept.
    pub(crate) waits: BTreeMap<i64, [Waited; 2]>,
    /// The program wants to know how long, too.
    pub(crate) times_waits: bool,
    /// The most threads that there were at one time, since that was last forgotten.
    pub(crate) peak: u32,
    /// The exceptions that were made in a method that their traces leave out.
    pub(crate) hidden_tops: BTreeSet<i64>,
    pub(crate) objects: Shared<Vec<Object>>,
    /// For each eight bytes of memory, the object they are in, and one more than its number: 0 is none.
    pub(crate) owners: Shared<Vec<u32>>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Class {
    pub name: Arc<str>,
    pub flags: u16,
    pub above: Option<u32>,
    pub interfaces: Vec<u32>,
    /// Itself and all above it, interfaces too, in order.
    pub all: Vec<u32>,
    /// The fields of an object, those of the classes above first.
    pub fields: Arc<Vec<Field>>,
    /// Its objects have a `finalize` that does something.
    pub finalizes: bool,
    pub statics: Arc<Vec<Field>>,
    /// Of an object, with its header.
    pub size: u32,
    /// Fields of it or of a class above are kept off the cache lines of others.
    pub apart: bool,
    /// Where HotSpot's own fields are, of it and of those above, and how long each is.
    pub hidden: Vec<(u32, u32)>,
    /// The object that holds the statics. Its address is what a thread locks to initialize the class.
    pub statics_at: u64,
    /// By selector, in order: its own and those above.
    pub virtuals: Vec<(u32, u32)>,
    pub file: Option<Arc<ClassFile>>,
    pub init: Init,
    /// Its Class object, once somebody asked for it.
    pub mirror: i64,
    /// Of an array's class: its elements' descriptor.
    pub element: Option<Arc<str>>,
    /// What each of them is.
    pub each: Element,
}

impl Class {
    /// Its name is found by nobody, and has a `/` where it is shown.
    pub(crate) fn is_hidden(&self) -> bool {
        self.file.as_ref().map_or(is_lambda(&self.name) && !self.name.starts_with('['), |f| f.hidden)
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Init {
    No,
    By(u32),
    Done,
    /// Its initializer threw something.
    Failed,
}

/// What a thread that needs a class initialized does next, having the class's lock.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(crate) enum Must {
    /// It is initialized, or this thread is at it further out.
    Nothing,
    Initialize,
    Wait,
    Fail,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Field {
    pub name: String,
    pub descriptor: String,
    pub flags: u16,
    /// How far from where its object begins, or the object with the statics.
    pub at: u32,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Method {
    /// `Class.name(descriptor)`.
    pub name: Arc<str>,
    pub class: u32,
    pub flags: u16,
    /// Which of its class file's methods it is; none: made by the JVM.
    pub member: Option<u32>,
    /// In slots.
    pub arguments: u32,
    pub locals: u32,
    /// A native method that HotSpot calls through a wrapper: on the way back that has a full fence.
    pub fences: bool,
    /// Empty until it is first called.
    pub code: Vec<Ins>,
    /// Where each instruction is in the class file's bytes.
    pub bytecode: Vec<u16>,
    pub handlers: Vec<Handler>,
    /// What HotSpot has in its place, and that code's number as a method: it runs, unless whoever drives wants the Java code.
    pub instead: Option<(Intrinsic, u32)>,
    /// It is such code.
    pub is_own: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Handler {
    pub from: u32,
    pub to: u32,
    pub at: u32,
    /// None: whatever is thrown.
    pub class: Option<Arc<str>>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Switch {
    pub other: u32,
    /// In the order of the keys.
    pub cases: Vec<(i32, u32)>,
}

/// The first thread's first method.
pub(crate) const STARTS: &str = "the JVM's call of main";

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Ref {
    /// The name of the main class as a String, and its main method: looked up when a thread comes there, so a JVM can
    /// be given its main class until then.
    Main,
    MainMethod,
    /// The array of its arguments, over a 0.
    Arguments,
    /// By the bytecode that names it: getstatic, putstatic, getfield, putfield.
    Field {
        op: u8,
        class: String,
        name: String,
        descriptor: String,
    },
    /// invokevirtual, invokespecial, invokestatic, invokeinterface.
    Method {
        op: u8,
        class: String,
        name: String,
        /// Whether the class file names it as an interface's; none if the JVM itself calls.
        as_interfaces: Option<bool>,
    },
    New(String),
    NewArray(String),
    Cast(String),
    InstanceOf(String),
    Text(String),
    Mirror(String),
    /// A lambda or a method reference: the method made for it calls `call`.
    Lambda {
        interface: String,
        method: String,
        checked: String,
        captured: Vec<String>,
        kind: u8,
        /// Whether the class file names the method as an interface's.
        as_interfaces: bool,
        class: String,
        target: String,
        /// Its class and constant.
        site: (u32, u16),
    },
    /// A constant of a class that the JDK's code has to make: a method handle, a method's type, or a dynamic one.
    Constant {
        class: u32,
        index: u16,
    },
    /// An invokedynamic, by its class and constant.
    Site {
        class: u32,
        index: u16,
    },
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Object {
    pub at: u64,
    pub class: u32,
    pub kind: Kind,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Kind {
    Instance,
    Array(u32),
    /// What a lambda captured, in slots. Simple: never changes, and seen by all at once.
    Lambda(Vec<i64>),
    /// The Class object of this class.
    Mirror(u32),
    Statics,
    /// Eight bytes outside every object.
    Raw,
    /// Memory outside the heap, so many bytes.
    Bytes(u32),
}

/// Which method a jump of `java.lang.invoke` goes to: the one it is given, or that of the object's class.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Tail {
    Static,
    Special,
    Virtual,
    Interface,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum If {
    Eq,
    Ne,
    Lt,
    Ge,
    Gt,
    Le,
}

impl If {
    pub fn opposite(self) -> If {
        match self {
            If::Eq => If::Ne,
            If::Ne => If::Eq,
            If::Lt => If::Ge,
            If::Ge => If::Lt,
            If::Gt => If::Le,
            If::Le => If::Gt,
        }
    }
}

/// What a Class object is asked for that its class file says.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum About {
    Interfaces,
    Declared,
    Declaring,
    Permitted,
    Enclosing,
    SimpleName,
    Signature,
    Annotated,
    /// The annotations of the types that it is made of.
    Typed,
    IsRecord,
    Flags,
    /// Whether it is the program's, not the JDK's.
    Program,
    /// The object of its loader, if that is the program's own.
    Loader,
    /// What it was defined with.
    Domain,
    Hidden,
    /// Those of a record.
    Parts,
    /// The host of a nest and its members.
    Nest,
    HasInitializer,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Do {
    Add,
    Sub,
    Mul,
    Div,
    Rem,
    Shl,
    Shr,
    Ushr,
    And,
    Or,
    Xor,
}

/// What an operand is. A long or a double takes two slots, the second of them 0; a float and a double are their bits.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Ty {
    Int,
    Long,
    Float,
    Double,
}

impl Ty {
    pub(crate) fn wide(self) -> bool {
        matches!(self, Ty::Long | Ty::Double)
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Narrow {
    Byte,
    Char,
    Short,
}

/// What a field or an element is: how long, and what a store does to the value.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Element {
    /// An int, or a float's bits.
    Int,
    /// A long, or a double's bits.
    Wide,
    /// The same at an address of its own, in one piece whatever the processor's width: as Java's opaque mode has it.
    Whole,
    /// Into a byte or a boolean array; into a byte field.
    Byte,
    /// Into a boolean field.
    Truth,
    Char,
    Short,
    Reference,
    /// Whatever is there: in one slot, a long too.
    Any,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Now {
    Nanos,
    Millis,
    /// Nanoseconds since so many seconds after 1970.
    Since,
}

/// How a method of Java's says how long to wait.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Until {
    /// Milliseconds; 0 is forever.
    Wait,
    /// Is the thread interrupted, is the time absolute, and the time: milliseconds since 1970, or nanoseconds from now
    /// and 0 is forever.
    Park,
    /// Nanoseconds.
    Sleep,
    /// Milliseconds, and below 0 is forever.
    Poll,
}

impl Until {
    fn operands(self) -> usize {
        if self == Until::Park {
            3
        } else {
            1
        }
    }

    /// The deadline, and whether it still has to be put onto the present; none is forever.
    fn from(self, slots: &[i64], jvm: &Jvm) -> (Option<Deadline>, bool) {
        // On macOS a thread waits by the wall clock, but where it waits for the kernel's things.
        let clock = if jvm.system.is_mac() { Clock::Real } else { Clock::Monotonic };
        // HotSpot waits this long at the most.
        const MOST: i64 = 100_000_000 * 1_000_000_000;
        let top = |n: usize| slots[slots.len() - 1 - n];
        let on = |clock, at| Some(Deadline { clock, at });
        let time = top(0);
        match self {
            Until::Wait if time == 0 => (None, false),
            Until::Wait => (on(clock, time.saturating_mul(1_000_000).min(MOST)), true),
            Until::Sleep => (on(clock, time), true),
            Until::Poll if time < 0 => (None, false),
            Until::Poll => (on(Clock::Monotonic, time.saturating_mul(1_000_000).min(MOST)), true),
            // It takes the permit if there is one, and goes on in any case.
            Until::Park if jvm.quirks.contains(&Quirk::WindowsParkUntil) && top(2) == 0 && top(1) != 0 && time <= 0 => {
                (on(Clock::Real, i64::MIN), false)
            }
            Until::Park if top(2) != 0 || time < 0 || (top(1) != 0 && time == 0) => {
                (on(Clock::Monotonic, i64::MIN), false)
            }
            Until::Park if top(1) != 0 => (on(Clock::Real, time.saturating_mul(1_000_000)), false),
            Until::Park if time == 0 => (None, false),
            Until::Park => (on(clock, time.min(MOST)), true),
        }
    }
}

impl Element {
    /// What a field of this descriptor does.
    pub(crate) fn of(descriptor: &str) -> Element {
        match descriptor {
            "Z" => Element::Truth,
            "B" => Element::Byte,
            "C" => Element::Char,
            "S" => Element::Short,
            "J" | "D" => Element::Wide,
            "I" | "F" => Element::Int,
            _ => Element::Reference,
        }
    }

    pub(crate) fn wide(self) -> usize {
        (self == Element::Wide) as usize
    }

    pub(crate) fn size(self) -> u8 {
        match self {
            Element::Truth | Element::Byte => 1,
            Element::Char | Element::Short => 2,
            Element::Int | Element::Reference => 4,
            Element::Wide | Element::Whole => 8,
            Element::Any => unreachable!("looked up before"),
        }
    }

    /// The number that these low bits are.
    pub(crate) fn cut(self, v: i64) -> i64 {
        match self {
            Element::Int => v as i32 as i64,
            Element::Reference => v as u32 as i64,
            Element::Truth => v & 1,
            Element::Byte => v as i8 as i64,
            Element::Char => v as u16 as i64,
            Element::Short => v as i16 as i64,
            _ => v,
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Ins {
    // The thread's own.
    Const(i64),
    ConstWide(i64),
    Local(u16),
    LocalWide(u16),
    SetLocal(u16),
    SetLocalWide(u16),
    Inc(u16, i16),
    Do(Ty, Do),
    Neg(Ty),
    Convert(Ty, Ty),
    Narrow(Narrow),
    /// The high half of a long as an int, and a long made of two halves. No code has them: see [`Halves`].
    High,
    Join,
    /// With what the answer is if one isn't a number.
    Compare(Ty, i8),
    /// Against zero.
    If(If, u32),
    IfTwo(If, u32),
    Goto(u32),
    /// Leaves where to come back to, for a Ret of the local that it is put in.
    Jsr(u32),
    Ret(u16),
    Switch(u32),
    Pop(u8),
    /// So many slots, put under so many more.
    Dup(u8, u8),
    Swap,
    New(u32),
    /// One that never leaves its method, in compiled code: HotSpot has it in registers, so it never lacks room.
    Own(u32),
    /// Of this array class.
    NewArray(u32),
    NewLike,
    Length,
    Cast(u32),
    InstanceOf(u32),
    Call(u32),
    /// The selector, and the slots of the arguments with the object.
    CallVirtual(u32, u32),
    /// The same by an interface, the last of these.
    CallInterface(u32, u32, u32),
    /// The object isn't null, and the method is known.
    CallDirect(u32),
    Return,
    ReturnValue,
    /// Of a method that gives back less than an int.
    ReturnCut(Element),
    ReturnWide,
    Throw,
    /// What it names isn't found yet: that is done first, step by step, and then this becomes another instruction.
    Find(u32),
    /// Calls the method, with this object after the arguments if it isn't 0.
    Linked(u32, u32),
    /// The same, on a handle that mustn't be null.
    LinkedOn(u32, u32),
    /// The method on top, or a selector: it takes the place of the method that jumps, with its first arguments.
    Jump(Tail),
    /// From a MemberName's method and an array with one object: what the call of this number stands for.
    Links(u32),
    /// The value of a class's constant.
    Keeps(u32, u16),
    /// Class, name, descriptor, flags, who asks (or null), and whether it is only a question: see jvm/native/invoke.rs for what it leaves.
    FindMember,
    /// Of a method, as a MemberName holds it: its name, or its descriptor.
    MethodText(bool),
    /// Of a Class object: the array or null; or keeps that.
    Signers,
    SetSigners,
    Zip(crate::zip::Zip),
    Digest(Digest),
    Cipher(Cipher),
    Number(Number),
    Row(Row),
    Sum(Sum),
    Scan(Scan),
    Text(Text),
    /// Of a stream of zlib's: what is wrong with its data.
    ZipMessage,
    /// The same for a Field (true), Method or Constructor object's class, slot and modifiers.
    MemberOfSlot(bool),
    /// The class's name or null, loader, class of the nest, an array of bytes, from where and how many, flags: loads a class of them.
    Define,
    /// Leaves the Class object of what was defined.
    Defined,
    /// A new array of these bytes.
    NewBytes(u32),
    /// Of a Class object and a number: the constant of its class file.
    ConstantAt,
    /// An object of this class with so many captured slots.
    Lambda(u32, u32),
    Captured,
    /// 1: this thread is to initialize the class; 0: somebody has.
    InitBegins(u32),
    /// Initializes that class if it needs it.
    InitThat(u32),
    /// A class of a program is looked at before it is used: see [`verify`].
    Check(u32),
    /// The same if that has still to be done.
    CheckThat(u32),
    /// Of the class whose object this is, which stays.
    CheckClass,
    CurrentThread,
    CurrentCarrier,
    /// From now on this is the current thread.
    CarriesThread,
    /// Why the innermost continuation can't yield, as HotSpot numbers it: 0 if it can.
    Refusal,
    /// The innermost continuation, or null.
    Continuation,
    /// Of a continuation, its scope, and whether it is a virtual thread's: this method runs it.
    EnterContinuation,
    LeaveContinuation,
    /// Puts the innermost continuation's frames away under this object, and goes on in the method that runs it.
    Freeze,
    /// Brings them back.
    Thaw,
    /// One more reason not to yield, or one less.
    Pin(bool),
    /// The scoped values that are bound here.
    Bindings,
    /// This thread's cache for them.
    ScopedCache,
    SetScopedCache,
    /// Of a Thread, the continuation that it carries if that is meant, and whether with hidden frames: its trace is
    /// kept by the object below them. Answers how long it is.
    Look,
    /// Of an object that what is told is kept by, an array of threads' numbers or null, how many frames, and whether with
    /// their monitors and with their locks: see [`Report::Some`]. Then [`Ins::NextTold`] has the words.
    Report,
    /// Of such an object, and whether locks count as well: see [`Report::Circles`].
    Circles,
    /// The next word that is kept by this object.
    NextTold,
    /// Of such an object: the next words are a trace, which another object keeps from here on. Answers its length.
    TraceTold,
    /// This Thread waits, or if not is blocked, once more.
    Counts {
        waits: bool,
    },
    /// It isn't blocked any more, and doesn't wait.
    Waited,
    /// From now on it is measured how long threads wait, or it isn't.
    TimesWaits,
    /// Each time so far is forgotten, also of who waits now.
    ForgetsTimes,
    /// The most threads at one time.
    Peak,
    /// From now on it is this.
    SetPeak,
    /// How many files and sockets are open.
    OpenNumbers,
    /// A thread's number: how long it has run, or how many bytes it has made.
    Spent {
        bytes: bool,
    },
    /// The same, of a Thread, a session that is being closed, and an error or null: see [`Request::LookInside`].
    LookInside,
    /// The Thread that began after this one, or the first after null. Null after the last.
    ThreadAfter,
    /// Of a walker: null, or a continuation and its frames' object; a scope; how many frames to leave out; and whether
    /// with those that are hidden.
    WalkBegins,
    /// The same walker goes on in this continuation.
    WalkGoesOn,
    /// Of a walker, and an object that the frame is kept by, or null: a 0 if there are no more. Else, with an object the
    /// frame's method, as a MemberName is told of it, its bytecode and a 1; without one its class and a 1.
    WalkNext,
    /// Of the method that called the one that asks.
    CallerClass,
    /// The class of the innermost method of the program's on the stack: null if there is none.
    ProgramCalls,
    /// Of a mirror: a loader has given it for the name that is this text. Leaves whether it is of that name.
    Initiated(u32),
    /// Of an exception: this class asked in vain for the one that has this text as its name.
    Unresolved(u32, u32),
    /// Of a name and a loader, one of the program's or not: its class of that name. If the JVM doesn't know of one, the
    /// loader is asked, or not, and then it leaves null.
    LoadedBy(bool),
    /// The host of a class's nest.
    HostOf,
    /// Of an exception: that is why this class has no host.
    Hostless(u32),
    /// Leaves the class that it finds: throws if this class may not name it.
    Sees(u32),
    LoaderNumber,
    /// Writes down where the exception is made, and says how many calls deep.
    Trace,
    /// Eight bytes outside every object: their address.
    RawWord,
    /// How many bytes: an address outside the heap.
    Allocate,
    Free,
    /// Object and offset, how many, a byte: stores it in all of them.
    StoreBytes,
    Sys(Sys),
    Superclass,
    StaticBase,
    /// The Field objects of a class, or of its public ones alone.
    FieldsOf,
    /// The Method objects of a class, or its Constructor objects.
    MethodsOf(bool),
    /// An object, an array of arguments, a class and the number of one of its methods: calls it as reflection does.
    Invoker,
    /// From the last two: does it ask who calls it?
    IsSensitive,
    /// A class, and the slot and the modifiers of one of its members: what the class file says of that.
    AboutMember(crate::jvm::native::reflect::Told),
    /// The name of a library's file: the same if it is one of the JDK's, which are built in here, or else null.
    BuiltIn,
    AboutClass(About),
    /// What the JVM is told of modules, or asked.
    Modules(crate::jvm::modules::Told),
    NestMates,
    FieldCount,
    /// An object, and 1 for its first field: that field's offset.
    FieldAt,
    /// Of an array's class: how long each element is, or if it is so, how far into an array the first is.
    Scale {
        first: bool,
    },
    /// A size of an array of arrays, none of which is made if one is below zero.
    CheckSize,
    Holds,
    /// A collection. See `jvm/collect.rs`.
    Collect,
    /// Whether this is the first.
    CollectorBegins,
    /// Goes back, unless the object in the first local has a finalizer.
    UnlessFinalized,
    /// The lock of the list of cleared references: takes it, or lets it go.
    ListLock(bool),
    /// Waits for the other threads that aren't daemons to be gone.
    Last,
    /// The method that fills in the elements of this exception's trace.
    TraceElements,
    /// A String, its bytes and its coder: leaves the one String of that text.
    Intern,
    /// Of a name: null if there is none.
    ClassForName,
    /// Of an array's name: where the class of what it holds in the end begins in it; 0 if that isn't one of objects.
    ElementFrom,
    Modifiers,
    /// All of an enum's constants; null of another class.
    EnumConstants,
    InitClass,
    /// Its arguments, and a Class object: its main method.
    CallMain,
    /// Whether nobody is through with initializing this class yet.
    NeedsInit,
    /// Three arguments of a copy from one array to another. 1: it has to begin at the end.
    CopyChecks,
    /// The next element that `arraycopy` goes to: 1 up or 1 down from where local 5 says, for a load and a store at this place.
    /// Past the last nothing is left to do.
    CopyNext(i16, u32),
    SetCurrentThread,
    // About Class objects, for native methods.
    ClassOf,
    IdentityHash,
    ClassName,
    /// For a `NullPointerException`: the text of what the JVM says was null, or null.
    WhatWasNull,
    IsInstance,
    IsAssignable,
    IsArray,
    IsInterface,
    IsPrimitive,
    ComponentType,
    PrimitiveClass,
    ArrayOfClass,
    /// An object of a Class object's class, without a constructor.
    NewOfClass,
    Descriptor,
    FieldOffset,
    // The machine's.
    GetStatic(u64, Order, Element),
    PutStatic(u64, Order, Element),
    /// By offset.
    GetField(u32, Order, Element),
    PutField(u32, Order, Element),
    GetElement(Element),
    PutElement(Element),
    /// An object and an offset, or 0 and an address, as Unsafe has it: one slot of value. A field or an element may be
    /// taken in parts, or several at once.
    GetAt(Element, Order),
    PutAt(Element, Order),
    SwapAt(Element, Swapping),
    Fence,
    LoadFence,
    StoreFence(Stays),
    /// If another has it, by the JVM's method for that.
    Enter,
    /// Waits for it.
    EnterBlocked,
    Leave,
    InitEnter(u32),
    InitEnds(u32),
    /// Before the JDK's code links a call or makes a constant. What it read and stored for that, all threads know once
    /// `Links`, `Keeps` or `LinkFails` ends it: HotSpot tells of a link by a store that releases.
    LinkBegins,
    LinkFails,
    /// Of what is kept of the failure.
    InitFails(u32),
    /// Leaves that.
    InitFailure(u32),
    InitLeave(u32),
    /// True: a virtual thread, that leaves its carrier for it.
    Wait(bool),
    /// From an object and a deadline: was it notified?
    /// Whether an interrupt ends the wait too.
    Woken(bool),
    Again,
    /// The same if it is free. Gives 1 if so. True: a virtual thread, which leaves its carrier if not.
    TryAgain(bool),
    /// By that it has entered a monitor.
    Entered,
    /// Gives 1 if the thread carries a virtual one that can leave it now.
    MayLeave,
    /// Waits for virtual threads that are to be told of a free monitor. Gives the first of them; the others hang on it.
    TakeTold,
    /// Puts another in the first's place. Gives 1 if the first is still the one expected.
    SwapTold,
    /// The same of the JVM's last time, a long, with what is expected and what is new as longs.
    SwapTime,
    /// Gives the Thread objects of those it woke, and how many.
    Notify(bool),
    /// If that one is a virtual thread, deals with it and gives 1; if not, leaves it and gives 0.
    NotifiedVirtual,
    /// Until a deadline.
    Park,
    Sleep,
    /// Reads a clock.
    Now(Now),
    /// What was asked for becomes a deadline.
    Until(Until),
    /// The deadline on the stack is one of the wall clock's: it is made a length at once, and counted from now on the other
    /// clock. That is how macOS waits.
    AsLength,
    /// Of the Thread object. Nothing, if that hasn't been started.
    Unpark,
    Interrupt,
    /// Of a Thread object that has been started: one more than its number in the process.
    ThreadNumber,
    ClearInterrupt,
    /// Is it a daemon? And its Thread object.
    Spawn,
    /// The thread's name and what was thrown while it dealt with an exception that nothing took: it says so.
    Uncaught,
    /// Before a thread is started: whoever drives can let it fail here.
    Fails,
    /// The message: an OutOfMemoryError, and the length of its trace; 0 if it is one that all share.
    Exhausted,
    /// The StackOverflowError that is kept ready as a cause, or the OutOfMemoryError.
    Shared(bool),
    /// A StackOverflowError, and the method that there was no room for, or 0: the length of its trace.
    Overflowed,
    /// The bytes of the heap that are used.
    Used,
    /// The most that were.
    MostUsed,
    /// From now on.
    MostUsedAnew,
    /// How many classes were loaded, and how many threads began.
    ClassesLoaded,
    ThreadsBegun,
    Send,
    Receive,
    // Of compiled code alone.
    /// Goes there unless this holds.
    Unless(Check, u32),
    /// The interpreter goes on, with what this way out has for it.
    Trap(u32),
    /// What isn't modelled, by its name.
    Stop(u32),
}

impl Ins {
    /// One of those that never ask anything of the machine, whatever their operands are: for them [`Thread::machine`] gives
    /// [`Request::Own`]. Not all of them, but the most frequent.
    #[inline]
    pub(crate) fn is_plain(self) -> bool {
        matches!(
            self,
            Ins::Const(_)
                | Ins::ConstWide(_)
                | Ins::Local(_)
                | Ins::LocalWide(_)
                | Ins::SetLocal(_)
                | Ins::SetLocalWide(_)
                | Ins::Inc(..)
                | Ins::Do(..)
                | Ins::Neg(_)
                | Ins::Convert(..)
                | Ins::Narrow(_)
                | Ins::Compare(..)
                | Ins::If(..)
                | Ins::IfTwo(..)
                | Ins::Goto(_)
                | Ins::Switch(_)
                | Ins::Pop(_)
                | Ins::Dup(..)
                | Ins::Swap
                | Ins::Length
                | Ins::Cast(_)
                | Ins::InstanceOf(_)
                | Ins::Call(_)
                | Ins::CallVirtual(..)
                | Ins::CallInterface(..)
                | Ins::CallDirect(_)
                | Ins::Digest(_)
                | Ins::Cipher(_)
                | Ins::Number(_)
        )
    }
}

/// What compiled code looks at before it goes on, of the operands on top.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub(crate) enum Check {
    NotNull,
    /// Of a new array's length.
    NotNegative,
    /// Of an int, or of a long: true.
    NotZero(bool),
    /// An array and an index in it.
    Index,
    /// Null, or of this class.
    Is(u32),
    /// An array and what it can have as an element.
    Takes,
    /// An object for which this selector is this method.
    Has(u32, u32),
    /// An object without a finalizer.
    NotFinalized,
    /// This code wasn't thrown away.
    Kept,
}

impl Check {
    /// How many operands.
    pub(crate) fn takes(self) -> usize {
        match self {
            Check::Kept => 0,
            Check::Index | Check::Takes | Check::NotZero(true) => 2,
            _ => 1,
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Swapping {
    /// It leaves what was there; if not, whether it did it.
    pub tells: bool,
    pub order: Swaps,
    pub weak: bool,
}

impl Swapping {
    /// `compareAndSet`.
    pub const DID: Swapping = Swapping { tells: false, order: Swaps::Volatile, weak: false };
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Thread {
    pub(crate) frames: Vec<Frame>,
    /// Every frame's locals and operands, the innermost last.
    pub(crate) slots: Slots,
    /// Its Thread object, 0 until it has one.
    pub(crate) object: i64,
    /// The one that the program is told: another if this thread carries a virtual one.
    pub(crate) current: i64,
    /// Whether that one, and not this thread, is the owner of the monitors that it enters.
    pub(crate) lends: bool,
    /// Its cache for scoped values, or null. The JDK's code empties it when a virtual thread comes or goes.
    pub(crate) scoped: i64,
    /// The continuations that it runs, the innermost last. See `jvm/continuations.rs`.
    pub(crate) entries: Vec<Entry>,
    /// How many times it has a monitor, counting one as often as it was entered.
    pub(crate) held: u32,
    /// Which those are, and in which frame it entered them. Not where virtual threads have monitors of their own.
    pub(crate) locked: Vec<(u32, i64)>,
    /// What it is about to run, not begun yet.
    begins: bool,
    /// Something to do before the next instruction.
    pub(crate) first: Option<First>,
    /// What a [`Ins::Find`] became for this thread, once.
    found: Option<Ins>,
    /// Its stack is at its end, but this frame may finish: then the error comes.
    pub(crate) reserved: Option<u32>,
    /// What it does now fails: whoever drives wants it so.
    pub(crate) fails: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum First {
    /// It looks for room for so many bytes.
    Room(u64),
    /// The JVM itself says this, on that descriptor.
    Say(u32, String),
    /// A volatile store was done, and what the processor needs after it is not.
    Volatile,
    /// Bytes of a new array, or of a new String (from where it begins) with its text.
    Fill { at: i64, bytes: Vec<u8>, text: Option<String> },
    /// Bytes to be stored, so many at once, one after the other: the last comes first here.
    /// Then those at other places, the last place first.
    Stores { at: u64, bytes: Vec<u8>, size: u8, then: Vec<(u64, Vec<u8>)> },
    /// Classes to be read from the disk, the last first: those before it wait for it.
    Load { classes: Vec<Loading>, stage: Stage },
    /// Something was thrown, and looks for its handler.
    Unwind(i64),
    /// A long or a double goes in two halves, on a machine of 32 bits.
    Halves(Halves),
}

/// An access of 8 bytes that is two of 4, at the address and 4 further on: two places like any others for the memory's
/// rules. The operands are the halves, the low one first: of a load those that have come, of a store both.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Halves {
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
pub(crate) struct Loading {
    name: String,
    /// Which of the places it is looked for in is next.
    place: usize,
    file: Option<Arc<ClassFile>>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Stage {
    Open,
    Read(u32),
    Close(u32),
    Define,
}

/// A name that is still to be told, and on Windows what `Stat` would say of it.
pub(crate) type Listed = (String, Vec<i64>);

/// The JDK's before the program's.
const PLACES: [&str; 2] = ["/jdk/", "/app/"];

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Frame {
    pub(crate) method: u32,
    /// The next instruction: in every frame but the innermost, the one after the call.
    pub(crate) at: u32,
    pub(crate) base: u32,
    /// Of a synchronized method: what it holds. 0: nothing, or no more.
    pub(crate) monitor: i64,
    /// It hasn't got the monitor yet.
    pub(crate) enters: bool,
    /// It waits for a class to be initialized: then its last instruction comes again.
    pub(crate) again: bool,
    /// A full fence comes before it returns.
    pub(crate) fences: bool,
}

/// Why an instruction can't be done.
#[derive(Debug)]
pub(crate) enum Trouble {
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

fn null<T>() -> Result<T, Trouble> {
    Err(Trouble::Throw("java/lang/NullPointerException", None))
}

/// Another number for each, by the salt (the end of SplitMix64).
pub(crate) fn mixed(salt: u64, n: u64) -> u64 {
    let mut n = n.wrapping_add(salt.wrapping_mul(0x9e37_79b9_7f4a_7c15));
    n = (n ^ n >> 30).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    n = (n ^ n >> 27).wrapping_mul(0x94d0_49bb_1331_11eb);
    n ^ n >> 31
}

impl Jvm {
    /// Will run the main class.
    pub fn new(main: &str, version: Version) -> Jvm {
        Jvm::with_path(main, "/app", version)
    }

    /// The main class, or a jar whose manifest names it. The JVM itself finds the classes of a program that is all in
    /// `/app`, in one step for each file. Any other path is for the JDK's own loader, as in a real JVM.
    pub fn with_path(main: &str, class_path: &str, version: Version) -> Jvm {
        let mut j = Jvm {
            main: main.into(),
            version,
            quirks: BTreeSet::new(),
            ways: BTreeMap::new(),
            java_loads: class_path != "/app",
            class_path: class_path.into(),
            architecture: "amd64".into(),
            ipv6: false,
            build: Default::default(),
            full_barriers: FullBarriers::default(),
            width: Width::default(),
            system: System::Linux,
            salt: 0,
            collects: Collects::Asked,
            wishes: Wishes::default(),
            stack: 0,
            heap: 0,
            arguments: Vec::new(),
            environment: Vec::new(),
            directory: "/".into(),
            asserts: false,
            processors: 4,
            used: 0,
            most_used: 0,
            errors: crate::jvm::limits::ERRORS,
            last_errors: BTreeMap::new(),
            collector_begun: false,
            dead: u32::MAX,
            classes: Shared::default(),
            class_names: Shared::default(),
            methods: Shared::default(),
            method_names: Shared::default(),
            selectors: Shared::default(),
            within: Shared::default(),
            refs: Shared::default(),
            switches: Shared::default(),
            texts: Shared::default(),
            bytes: Shared::default(),
            interned: Shared::default(),
            loaders: Vec::new(),
            modules: Default::default(),
            options: Vec::new(),
            given: Vec::new(),
            read: BTreeMap::new(),
            unresolved: BTreeMap::new(),
            frozen: BTreeMap::new(),
            walks: BTreeMap::new(),
            hostless: BTreeMap::new(),
            domains: BTreeMap::new(),
            signers: BTreeMap::new(),
            linked: BTreeMap::new(),
            compiled: BTreeMap::new(),
            versions: BTreeMap::new(),
            failures: BTreeMap::new(),
            checked: BTreeSet::new(),
            verifies: true,
            checks: BTreeMap::new(),
            resolved: BTreeMap::new(),
            threads: BTreeMap::new(),
            blocked: 0,
            daemons: BTreeSet::new(),
            listings: BTreeMap::new(),
            streams: BTreeMap::new(),
            traces: BTreeMap::new(),
            reports: BTreeMap::new(),
            waits: BTreeMap::new(),
            times_waits: false,
            peak: 0,
            hidden_tops: BTreeSet::new(),
            objects: Shared::default(),
            // Address 0 is null.
            owners: vec![0; 2].into(),
        };
        j.begin();
        j
    }

    /// Before it begins: it runs on the same processor and system as another, with the same faults, and nothing else is
    /// the same.
    pub(crate) fn on_the_machine_of(&mut self, other: &Jvm) {
        self.quirks = other.quirks.clone();
        self.ways = other.ways.clone();
        self.system = other.system;
        (self.collects, self.processors) = (other.collects, other.processors);
        if other.width == Width::Bits32 {
            self.has_32_bits();
        }
        self.width = other.width;
        self.architecture = other.architecture.clone();
        self.ipv6 = other.ipv6;
        self.build = other.build.clone();
        self.full_barriers = other.full_barriers;
    }

    /// See the fields `stack` and `heap`.
    pub(crate) fn has_limits(&mut self, stack: u32, heap: u64) {
        (self.stack, self.heap) = (stack, heap);
        // A full heap has it collected, and what comes of that needs the JDK's threads for it.
        if heap > 0 && self.collects == Collects::Asked {
            self.collects = Collects::Always;
        }
    }

    /// A path of the disk's as the program is told of it. One that begins nowhere stays so.
    pub(crate) fn there(&self, path: &str) -> String {
        match self.system.is_windows() {
            true if path.starts_with('/') => crate::os::windows::outside(path),
            true => path.replace('/', "\\"),
            false => path.into(),
        }
    }

    /// On Windows: a path of the program's, from the directory in which it runs.
    pub(crate) fn whole_path(&self, path: &str) -> String {
        if self.directory == "/" {
            path.into()
        } else {
            crate::os::windows::from(&self.directory, path)
        }
    }

    /// The words of the command that would start it.
    pub(crate) fn command_line(&self) -> Vec<String> {
        let is_windows = self.system.is_windows();
        let there = |p: &str| self.there(p);
        let mut all = vec![there(if is_windows { "/jdk/bin/java.exe" } else { "/jdk/bin/java" })];
        all.extend(self.given.iter().cloned());
        if self.main.ends_with(".jar") {
            all.extend(["-jar".into(), there(&self.main)]);
        } else {
            let separator = if is_windows { ";" } else { ":" };
            let path: Vec<_> = self.class_path.split(':').map(there).collect();
            all.extend(["-cp".into(), path.join(separator), self.main.replace('/', ".")]);
        }
        all.extend(self.arguments.iter().cloned());
        all
    }

    /// Another main class, while the thread that runs it hasn't come to it. Gives the one it had. None if either is a jar:
    /// that is the class path, too, so it can't be another for the same start.
    pub(crate) fn runs(&mut self, main: &str) -> Option<String> {
        let jar = |m: &str| m.ends_with(".jar");
        (!jar(main) && !jar(&self.main)).then(|| std::mem::replace(&mut self.main, main.into()))
    }

    /// So many bytes with its header, rounded up to a multiple of eight.
    pub(crate) fn make(&mut self, class: u32, size: u64, kind: Kind) -> i64 {
        self.used += if kind.is_in_heap() { 8 * size.div_ceil(8) } else { 0 };
        self.most_used = self.most_used.max(self.used);
        let at = 8 * self.owners.len() as u64;
        self.objects.push(Object { at, class, kind });
        let end = self.owners.len() + size.div_ceil(8) as usize;
        self.owners.resize(end, self.objects.len() as u32);
        at as i64
    }

    pub(crate) fn make_array(&mut self, class: u32, count: u32) -> i64 {
        let size = self.size_of_array(class, count);
        self.make(class, size, Kind::Array(count))
    }

    fn size_of_array(&self, class: u32, count: u32) -> u64 {
        let each = self.classes[class as usize].each;
        self.first(each) + count as u64 * each.size() as u64
    }

    /// How far into an array its elements begin.
    pub(crate) fn first(&self, each: Element) -> u64 {
        self.width.before(each.size()) as u64
    }

    /// Where the elements of an array of bytes begin.
    pub(crate) fn bytes_of(&self, array: i64) -> u64 {
        array as u64 + self.first(Element::Byte)
    }

    /// Whether there is room for so many bytes in the heap. References have 4 bytes, and no address is used again.
    pub(crate) fn room(&self, size: u64) -> Result<(), Trouble> {
        if !self.fits(size) {
            return Err(Trouble::Room(size));
        }
        self.addresses(size)
    }

    fn addresses(&self, size: u64) -> Result<(), Trouble> {
        if 8 * self.owners.len() as u64 + size + 64 > u32::MAX as u64 {
            return stop("more than 4 GB of objects made in one run")?;
        }
        Ok(())
    }

    fn room_for_array(&self, class: u32, count: i64) -> Result<(), Trouble> {
        // The most that HotSpot's sizes allow; it doesn't look for room then.
        if count > i32::MAX as i64 - 2 {
            return Err(Trouble::Exhausted(crate::jvm::limits::ARRAY));
        }
        self.room(self.size_of_array(class, count as u32))
    }

    pub fn is_daemon(&self, t: u32) -> bool {
        self.daemons.contains(&t)
    }

    pub(crate) fn object(&self, reference: i64) -> Result<&Object, Trouble> {
        match self.owners.get(reference as usize / 8) {
            Some(n) if *n > 0 => Ok(&self.objects[*n as usize - 1]),
            _ => null(),
        }
    }

    /// The object's number: they count up as objects are made.
    fn number(&self, reference: i64) -> i64 {
        self.owners.get(reference as usize / 8).copied().unwrap_or(0) as i64
    }

    pub(crate) fn mixed(&self, n: u64) -> u64 {
        mixed(self.salt, n)
    }

    /// Whether this access that the instruction asks for is two: a plain one of 8 bytes on a machine of 32 bits. Simple:
    /// also where HotSpot has one instruction for it, as for a double and in the x86 interpreter for a field. All that
    /// one can give two give too, when nobody comes between them.
    fn halves(&self, ins: Ins, r: &Request) -> bool {
        let whole = matches!(ins, Ins::GetAt(Element::Whole, _) | Ins::PutAt(Element::Whole, _));
        let plain = matches!(
            r,
            Request::Load { size: 8, order: Order::Plain, .. } | Request::Store { size: 8, order: Order::Plain, .. }
        );
        self.width == Width::Bits32 && plain && !whole
    }

    /// An object's hash if its class has none of its own: 31 bits, or 25 in the shorter mark of a JVM with 32, and never
    /// 0 but for null, as HotSpot's.
    fn identity(&self, reference: i64) -> i64 {
        match self.number(reference) {
            0 => 0,
            n if self.salt == 0 => n,
            n if self.width == Width::Bits32 => (self.mixed(n as u64) as i64 & 0x1ff_ffff).max(1),
            n => (self.mixed(n as u64) as i64 & 0x7fff_ffff).max(1),
        }
    }

    pub(crate) fn class_of(&self, reference: i64) -> Result<&Class, Trouble> {
        Ok(&self.classes[self.object(reference)?.class as usize])
    }

    /// The next word of what this object keeps. After the last it keeps nothing.
    fn next_told(&mut self, key: i64) -> i64 {
        let Some(words) = self.reports.get_mut(&key) else { return 0 };
        let v = words.pop_front().unwrap_or(0);
        if words.is_empty() {
            self.reports.remove(&key);
        }
        v
    }

    pub(crate) fn mirrored(&self, reference: i64) -> Result<u32, Trouble> {
        match self.object(reference)?.kind {
            Kind::Mirror(c) => Ok(c),
            _ => Err(Stop("something else as a Class".into()).into()),
        }
    }

    /// The value that an address is in: its name, where it begins, and what it is; nothing for the object itself.
    fn part(&self, a: u64) -> Option<(String, u64, Option<Element>)> {
        let o = self.object(a as i64).ok()?;
        let (c, from) = (&self.classes[o.class as usize], (a - o.at) as u32);
        let name = told(&c.name);
        let own = match &o.kind {
            Kind::Statics => format!("{name}'s initialization"),
            Kind::Mirror(k) => format!("{}.class", told(&self.classes[*k as usize].name)),
            Kind::Bytes(_) => format!("memory@{}", o.at + OUTSIDE as u64),
            // Whoever asks for a name at each step asks for few objects themselves: only they are looked for.
            _ => {
                match (from < self.width.header()).then(|| self.interned.iter().find(|t| *t.1 == o.at as i64)).flatten()
                {
                    Some((text, _)) => format!("{text:?}"),
                    None => format!("{name}@{}", o.at),
                }
            }
        };
        let element = |e: Element, first: u32| {
            let i = from.checked_sub(first)? / e.size() as u32;
            Some((format!("{own}[{i}]"), o.at + (first + i * e.size() as u32) as u64, Some(e)))
        };
        let field = |all: &[Field], on: &str| {
            let of = |f: &&Field| (f.at..f.at + Element::of(&f.descriptor).size() as u32).contains(&from);
            let f = all.iter().find(of)?;
            Some((format!("{on}.{}", f.name), o.at + f.at as u64, Some(Element::of(&f.descriptor))))
        };
        let found = match &o.kind {
            Kind::Statics => field(&c.statics, &name),
            Kind::Raw => Some(("the next thread's id".into(), o.at + OUTSIDE as u64, Some(Element::Wide))),
            Kind::Bytes(_) => element(Element::Byte, OUTSIDE),
            Kind::Array(_) => element(c.each, self.first(c.each) as u32),
            _ => field(&c.fields, &format!("{name}@{}", o.at)),
        };
        found.or(Some((own, o.at, None)))
    }

    /// A name for an address: a static field, a field, an element, or the object itself.
    pub fn place(&self, a: u64) -> Option<String> {
        if a == crate::jvm::collect::LIST {
            return Some("the JVM's list of cleared references".into());
        }
        if self.system.is_mac() && a == crate::jvm::collect::TIME {
            return Some("the JVM's last time".into());
        }
        if a == crate::jvm::collect::TOLD {
            return Some("the JVM's list of virtual threads to tell".into());
        }
        let (name, at, _) = self.part(a)?;
        Some(if a == at { name } else { format!("{name}+{}", a - at) })
    }

    /// The classes above that of the object that an address is in, the nearest first.
    pub(crate) fn above(&self, a: u64) -> impl Iterator<Item = String> + '_ {
        let of = |c: u32| self.classes[c as usize].above;
        let first = self.object(a as i64).ok().and_then(|o| of(o.class));
        std::iter::successors(first, move |c| of(*c)).map(|c| told(&self.classes[c as usize].name))
    }

    /// The value that a byte is in: its name, where it begins, how long it is, and itself.
    pub fn value(&self, a: u64, memory: &Memory) -> Option<(String, u64, u8, i64)> {
        let (name, at, e) = self.part(a)?;
        let Some(e) = e else { return Some((self.place(a)?, a, 1, memory.at(a, 1))) };
        Some((name, at, e.size(), e.cut(memory.at(at, e.size()))))
    }

    /// Where an exception was made, a line a frame.
    pub fn trace(&self, exception: i64) -> String {
        let mut out = String::new();
        for (m, at) in self.traces.get(&exception).into_iter().flatten() {
            let m = &self.methods[*m as usize];
            let line = self.line(m, *at as usize).map_or(String::new(), |l| format!(" line {l}"));
            out += &format!("    at {}{line}\n", m.name);
        }
        out
    }

    /// Of each class: how many objects were made, and their bytes in the heap. What was collected counts too.
    pub fn allocated(&self) -> BTreeMap<String, (u64, u64)> {
        let mut all = vec![(0, 0); self.classes.len()];
        let is = |o: &&Object| o.kind != Kind::Statics;
        self.objects.iter().filter(is).for_each(|o| all[o.class as usize].0 += 1);
        for o in self.owners.iter().filter_map(|o| self.objects.get(o.checked_sub(1)? as usize)).filter(is) {
            all[o.class as usize].1 += 8;
        }
        let named = self.classes.iter().zip(all).filter(|(_, n)| n.0 > 0);
        named.map(|(c, n)| (told(&c.name), n)).collect()
    }

    /// Each class that was loaded, and how many objects there are of each.
    pub fn shown(&self) -> String {
        let mut counts = vec![0u32; self.classes.len()];
        self.objects.iter().filter(|o| o.kind != Kind::Statics).for_each(|o| counts[o.class as usize] += 1);
        let mut out = String::new();
        for (c, n) in self.classes.iter().zip(counts) {
            let init = match c.init {
                Init::No => "not initialized",
                Init::By(t) => &format!("being initialized by thread {t}"),
                Init::Done => "initialized",
                Init::Failed => "failed to be initialized",
            };
            out += &format!("{}: {init}, {n} objects\n", told(&c.name));
        }
        out + &self.modules.shown()
    }

    /// What the class file says of a method: none if the JVM made it.
    pub(crate) fn member_of(&self, m: &Method) -> Option<&crate::jvm::classfile::Member> {
        self.classes[m.class as usize].file.as_ref()?.methods.get(m.member? as usize)
    }

    pub(crate) fn is_a(&self, class: u32, above: u32) -> bool {
        let (c, a) = (&self.classes[class as usize], &self.classes[above as usize]);
        if c.all.binary_search(&above).is_ok() {
            return true;
        }
        // An array of a class is one of the classes above it, too.
        match (&c.element, &a.element) {
            (Some(x), Some(y)) if x.len() > 1 && y.len() > 1 => {
                let find =
                    |d: &str| self.class_names.get(d.strip_prefix('L').map_or(d, |d| &d[..d.len() - 1])).copied();
                find(x).zip(find(y)).is_some_and(|(x, y)| self.is_a(x, y))
            }
            _ => false,
        }
    }

    pub(crate) fn virtual_method(&self, reference: i64, selector: u32) -> Result<u32, Trouble> {
        let c = self.class_of(reference)?;
        match c.virtuals.binary_search_by_key(&selector, |v| v.0) {
            Ok(i) => Ok(c.virtuals[i].1),
            Err(_) => {
                let name = self.selectors.iter().find(|s| *s.1 == selector).map_or("?", |s| s.0);
                Err(Stop(format!("{}.{name}, which no class has", c.name)).into())
            }
        }
    }

    pub(crate) fn length(&self, array: i64) -> Result<i64, Trouble> {
        match self.object(array)?.kind {
            Kind::Array(n) => Ok(n as i64),
            _ => Err(Stop("something else as an array".into()).into()),
        }
    }

    /// Whether this can be an element of the array.
    pub(crate) fn takes(&self, array: i64, v: i64) -> Result<bool, Trouble> {
        let of = self.class_of(array)?.element.as_deref().filter(|e| v != 0 && e.len() > 1);
        let of = of.and_then(|of| self.class_names.get(class_in(of)));
        Ok(of.is_none_or(|of| self.is_a(self.object(v).map_or(*of, |o| o.class), *of)))
    }

    /// HotSpot's words when an array takes one element of another, and not the next.
    fn no_copy(&self, from: i64, to: i64) -> Result<String, Trouble> {
        let of = |a| self.class_of(a).map(|c| class_in(c.element.as_deref().unwrap_or("")));
        let (from, to) = (of(from)?, of(to)?);
        let (a, b) = (shown(from), shown(to));
        let is_above = |(a, b): (&u32, &u32)| self.is_a(*b, *a);
        Ok(match self.class_names.get(from).zip(self.class_names.get(to)).is_some_and(is_above) {
            true => format!(
                "arraycopy: element type mismatch: can not cast one of the elements of {a}[] to the type of the \
                 destination array, {b}"
            ),
            false => format!("arraycopy: type mismatch: can not copy {a}[] into {b}[]"),
        })
    }

    fn element(&self, array: i64, i: i64, e: Element) -> Result<u64, Trouble> {
        match self.object(array)?.kind {
            Kind::Array(n) if i >= 0 && i < n as i64 => Ok(array as u64 + self.first(e) + i as u64 * e.size() as u64),
            Kind::Array(n) => Err(Trouble::Throw(
                "java/lang/ArrayIndexOutOfBoundsException",
                Some(format!("Index {i} out of bounds for length {n}")),
            )),
            _ => Err(Stop("something else as an array".into()).into()),
        }
    }

    /// What an array's elements are, if the instruction doesn't say.
    fn each(&self, array: i64, e: Element) -> Result<Element, Trouble> {
        Ok(if e == Element::Any { self.class_of(array)?.each } else { e })
    }

    /// The same for the field at an offset.
    fn field_at(&self, object: i64, offset: i64, e: Element) -> Result<Element, Trouble> {
        if e != Element::Any {
            return Ok(e);
        }
        let found = self.class_of(object)?.fields.iter().find(|f| f.at as i64 == offset);
        Ok(found.map(|f| Element::of(&f.descriptor)).ok_or_else(|| Stop(format!("no field at {offset}")))?)
    }

    /// HotSpot's checks before a copy, with its words.
    fn copy_checks(&self, from: i64, at: i64, to: i64, to_at: i64, n: i64) -> Result<(), Trouble> {
        let (a, b) = (self.class_of(from)?, self.class_of(to)?);
        let fail = |class, what: String| Err(Trouble::Throw(class, Some(format!("arraycopy: {what}"))));
        const STORE: &str = "java/lang/ArrayStoreException";
        const INDEX: &str = "java/lang/ArrayIndexOutOfBoundsException";
        // Objects of any class are "object array" to it.
        let kind = |c: &Class| {
            let one = c.element.as_ref().filter(|e| e.len() == 1);
            one.map(|e| Jvm::primitive_name(e).to_string())
        };
        for (c, what) in [(a, "source"), (b, "destination")] {
            if c.element.is_none() {
                return fail(STORE, format!("{what} type {} is not an array", shown(&c.name)));
            }
        }
        let name = |c: &Class| kind(c).unwrap_or("object array".into());
        if kind(a) != kind(b) {
            return fail(STORE, format!("type mismatch: can not copy {}[] into {}[]", name(a), name(b)));
        }
        let size = |r: i64| match self.object(r).map(|o| &o.kind) {
            Ok(Kind::Array(n)) => *n as i64,
            _ => 0,
        };
        for (at, c, size, what) in [(at, a, size(from), "source"), (to_at, b, size(to), "destination")] {
            if at < 0 {
                return fail(INDEX, format!("{what} index {at} out of bounds for {}[{size}]", name(c)));
            }
        }
        if n < 0 {
            return fail(INDEX, format!("length {n} is negative"));
        }
        for (at, c, size, what) in [(at, a, size(from), "source"), (to_at, b, size(to), "destination")] {
            if at + n > size {
                return fail(INDEX, format!("last {what} index {} out of bounds for {}[{size}]", at + n, name(c)));
            }
        }
        Ok(())
    }

    /// Where these bytes begin: all of them in one array, from its element of that number, or with null at an address
    /// outside the heap.
    pub(crate) fn bytes_at(&self, array: i64, at: i64, count: i64) -> Result<u64, Trouble> {
        if array != 0 {
            return match self.object(array)?.kind {
                Kind::Array(n) if at >= 0 && count >= 0 && at + count <= n as i64 => {
                    Ok(self.bytes_of(array) + at as u64)
                }
                _ => Err(Trouble::Throw("java/lang/IndexOutOfBoundsException", None)),
            };
        }
        self.at_offset(0, at, count)
    }

    /// Where these bytes are that Unsafe names: in one object behind its header, or outside the heap.
    fn at_offset(&self, object: i64, offset: i64, count: i64) -> Result<u64, Trouble> {
        let at = object.wrapping_add(offset);
        if object == 0 && at as u64 >= self.width.files() && at > 0 {
            // A mapped file: whether that is there is asked when the thread does it.
            return Ok(at as u64);
        }
        let no = || Err(Stop(format!("Unsafe with {count} bytes at {offset} of {object}")).into());
        let Ok(o) = self.object(if object == 0 { at } else { object }) else { return no() };
        let header = self.width.header();
        let (from, size) = match (&o.kind, object) {
            (Kind::Raw, 0) => (OUTSIDE as u64, 8),
            (Kind::Bytes(n), 0) => (OUTSIDE as u64, *n as u64),
            (_, 0) => return no(),
            (Kind::Array(n), _) => {
                let each = self.classes[o.class as usize].each;
                (self.first(each), *n as u64 * each.size() as u64)
            }
            (Kind::Statics, _) => (header as u64, u64::MAX / 2),
            _ => (header as u64, (self.classes[o.class as usize].size.max(header) - header) as u64),
        };
        if at < 0 || (at as u64) < o.at + from || at as u64 + count as u64 > o.at + from + size {
            return no();
        }
        Ok(at as u64)
    }

    /// The same for one access, which has to be at a multiple of its size.
    fn one_at(&self, object: i64, offset: i64, e: Element) -> Result<u64, Trouble> {
        let at = self.at_offset(object, offset, e.size() as i64)?;
        match at.is_multiple_of(e.size() as u64) {
            true => Ok(at),
            false => stop(format!("one access of {} bytes at {offset}, which isn't a multiple of that", e.size()))?,
        }
    }
}

pub(crate) fn holds(c: If, a: i64, b: i64) -> bool {
    match c {
        If::Eq => a == b,
        If::Ne => a != b,
        If::Lt => a < b,
        If::Ge => a >= b,
        If::Gt => a > b,
        If::Le => a <= b,
    }
}

fn fl(v: i64) -> f32 {
    f32::from_bits(v as u32)
}
fn db(v: i64) -> f64 {
    f64::from_bits(v as u64)
}
fn of_f(v: f32) -> i64 {
    v.to_bits() as i32 as i64
}
fn of_d(v: f64) -> i64 {
    v.to_bits() as i64
}

fn negated(ty: Ty, v: i64) -> i64 {
    match ty {
        Ty::Int => (v as i32).wrapping_neg() as i64,
        Ty::Long => v.wrapping_neg(),
        Ty::Float => of_f(-fl(v)),
        Ty::Double => of_d(-db(v)),
    }
}

fn narrowed(n: Narrow, v: i64) -> i64 {
    match n {
        Narrow::Byte => v as i8 as i64,
        Narrow::Char => v as u16 as i64,
        Narrow::Short => v as i16 as i64,
    }
}

fn compared(ty: Ty, otherwise: i8, a: i64, b: i64) -> i64 {
    let order = match ty {
        Ty::Float => fl(a).partial_cmp(&fl(b)),
        Ty::Double => db(a).partial_cmp(&db(b)),
        _ => Some(a.cmp(&b)),
    };
    order.map_or(otherwise as i64, |o| o as i64)
}

/// An access past the end of a mapped file.
fn fault() -> Trouble {
    let what = "a fault occurred in an unsafe memory access operation";
    Trouble::Throw("java/lang/InternalError", Some(what.into()))
}

/// What such an instruction makes of these slots.
pub(crate) fn calculate(ins: Ins, of: &[i64]) -> i64 {
    match ins {
        Ins::Do(ty, what) => match calculated(ty, what, of[0], of[1 + ty.wide() as usize]) {
            Ok(v) => v,
            Err(_) => unreachable!("a division waits for its numbers"),
        },
        Ins::Neg(ty) => negated(ty, of[0]),
        Ins::Convert(from, to) => converted(from, to, of[0]),
        Ins::Narrow(n) => narrowed(n, of[0]),
        Ins::High => of[0] >> 32,
        Ins::Join => of[1] << 32 | of[0] as u32 as i64,
        Ins::Compare(ty, otherwise) => compared(ty, otherwise, of[0], of[1 + ty.wide() as usize]),
        Ins::Sum(s) => s.calculated(of),
        Ins::Scan(s) => s.calculated(of),
        _ => unreachable!("it only calculates"),
    }
}

/// Which bits a result has that isn't a number. Java leaves that open, and processors differ, so it isn't left to the one
/// that this runs on: they are those of HotSpot's interpreter on x86-64, as a real one printed them (guest `Nans`).
enum Nan {
    First,
    Second,
    FirstWithoutSign,
    SecondWithoutSign,
    /// Of two numbers, such as 0 / 0.
    Made,
}

fn not_a_number(what: Do, first: bool, second: bool) -> Nan {
    match (what, first, second) {
        (_, false, false) => Nan::Made,
        (Do::Rem, true, false) => Nan::FirstWithoutSign,
        (Do::Rem, true, true) => Nan::SecondWithoutSign,
        (Do::Sub | Do::Div, true, _) => Nan::First,
        (_, _, true) => Nan::Second,
        _ => Nan::First,
    }
}

fn calculated(ty: Ty, what: Do, a: i64, b: i64) -> Result<i64, Trouble> {
    let whole = matches!(ty, Ty::Int | Ty::Long);
    if whole && matches!(what, Do::Div | Do::Rem) && b == 0 {
        return Err(Trouble::Throw("java/lang/ArithmeticException", Some("/ by zero".into())));
    }
    macro_rules! whole {
        ($t:ty, $u:ty) => {{
            let (a, s, b) = (a as $t, b as u32, b as $t);
            (match what {
                Do::Add => a.wrapping_add(b),
                Do::Sub => a.wrapping_sub(b),
                Do::Mul => a.wrapping_mul(b),
                Do::Div => a.wrapping_div(b),
                Do::Rem => a.wrapping_rem(b),
                // A shift takes the low five or six bits of how far.
                Do::Shl => a.wrapping_shl(s),
                Do::Shr => a.wrapping_shr(s),
                Do::Ushr => (a as $u).wrapping_shr(s) as $t,
                Do::And => a & b,
                Do::Or => a | b,
                Do::Xor => a ^ b,
            }) as i64
        }};
    }
    macro_rules! floating {
        ($from:ident, $to:ident, $sign:expr, $quiet:expr, $made:expr) => {{
            let (x, y) = ($from(a), $from(b));
            let v = match what {
                Do::Add => x + y,
                Do::Sub => x - y,
                Do::Mul => x * y,
                Do::Div => x / y,
                Do::Rem => x % y,
                _ => unreachable!("no such bytecode"),
            };
            if !v.is_nan() {
                $to(v)
            } else {
                $to($from(match not_a_number(what, x.is_nan(), y.is_nan()) {
                    Nan::First => a | $quiet,
                    Nan::Second => b | $quiet,
                    Nan::FirstWithoutSign => (a | $quiet) & !$sign,
                    Nan::SecondWithoutSign => (b | $quiet) & !$sign,
                    Nan::Made => $sign | $made,
                }))
            }
        }};
    }
    Ok(match ty {
        Ty::Int => whole!(i32, u32),
        Ty::Long => whole!(i64, u64),
        Ty::Float => floating!(fl, of_f, 1 << 31, 1 << 22, 0x7fc0_0000),
        Ty::Double => floating!(db, of_d, i64::MIN, 1 << 51, 0x7ff8 << 48),
    })
}

fn converted(from: Ty, to: Ty, v: i64) -> i64 {
    // Rust's `as` from a floating number is Java's: towards zero, to the nearest end, and 0 for what isn't a number.
    match (from, to) {
        (Ty::Long, Ty::Int) => v as i32 as i64,
        (Ty::Int | Ty::Long, Ty::Float) => of_f(v as f32),
        (Ty::Int | Ty::Long, Ty::Double) => of_d(v as f64),
        (Ty::Float, Ty::Int) => fl(v) as i32 as i64,
        (Ty::Float, Ty::Long) => fl(v) as i64,
        // Of what isn't a number the sign stays and as many of its bits as fit, and it is a quiet one, as processors do it.
        // Rust leaves that open.
        (Ty::Float, Ty::Double) if fl(v).is_nan() => {
            let bits = v as u32 as u64;
            ((bits >> 31) << 63 | 0xfff << 51 | (bits & 0x7f_ffff) << 29) as i64
        }
        (Ty::Double, Ty::Float) if db(v).is_nan() => {
            let bits = v as u64;
            ((bits >> 63) << 31 | 0x1ff << 22 | (bits >> 29) & 0x7f_ffff) as i32 as i64
        }
        (Ty::Float, Ty::Double) => of_d(fl(v) as f64),
        (Ty::Double, Ty::Int) => db(v) as i32 as i64,
        (Ty::Double, Ty::Long) => db(v) as i64,
        (Ty::Double, Ty::Float) => of_f(db(v) as f32),
        _ => v,
    }
}

impl Thread {
    /// The first one runs main; another runs the Thread object that it is given.
    pub fn new(argument: Option<i64>) -> Thread {
        let object = argument.unwrap_or(0);
        Thread {
            frames: Vec::new(),
            slots: Slots::default(),
            object,
            current: object,
            lends: false,
            scoped: 0,
            entries: Vec::new(),
            held: 0,
            locked: Vec::new(),
            begins: true,
            first: None,
            found: None,
            reserved: None,
            fails: false,
        }
    }

    /// It tells Java's code of this signal. Another thread's object says which thread groups there are.
    pub(crate) fn dispatches(&mut self, signal: i32, other: i64) {
        self.slots.push(signal as i64);
        self.slots.push(other);
    }

    pub(crate) fn has_begun(&self) -> bool {
        !self.begins
    }

    /// The JVM has started, and what comes next is of the main class: its loading, or its call.
    pub(crate) fn before_main(&self, jvm: &Jvm) -> bool {
        let [f] = &self.frames[..] else { return false };
        let m = &jvm.methods[f.method as usize];
        // From there on what is thrown is `main`'s, and that is where its handler begins.
        *m.name == *STARTS && m.handlers[0].from == f.at
    }

    fn has_entered(&mut self, frame: usize, monitor: i64) {
        self.held += 1;
        if !self.lends {
            self.locked.push((frame as u32, monitor));
        }
    }

    fn has_left(&mut self, monitor: i64) {
        self.held -= 1;
        if let Some(n) = self.locked.iter().rposition(|l| l.1 == monitor) {
            self.locked.remove(n);
        }
    }

    /// The virtual thread as which it takes monitors.
    pub(crate) fn owns_as(&self) -> Option<i64> {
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
    fn top(&self, n: usize) -> i64 {
        self.slots[self.slots.len() - 1 - n]
    }

    fn drop(&mut self, n: usize) {
        self.slots.drop(n);
    }

    fn pop(&mut self) -> i64 {
        self.slots.pop().expect("an operand")
    }

    fn pop_of(&mut self, ty: Ty) -> i64 {
        if ty.wide() {
            self.pop();
        }
        self.pop()
    }

    fn push_of(&mut self, wide: bool, v: i64) {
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

    fn frame(&mut self) -> &mut Frame {
        self.frames.last_mut().expect("a frame")
    }

    /// Whether it is about to do an instruction that asks nothing of the machine.
    pub(crate) fn is_at_its_own(&self, jvm: &Jvm) -> bool {
        let at_one = !self.begins && self.first.is_none() && self.frames.last().is_some_and(|f| !f.enters);
        at_one && matches!(self.next(jvm), Ok(Request::Own))
    }

    /// Whether it is about to do one of those instructions that never ask anything of the machine, and has all that it needs:
    /// [`Thread::next`] is [`Request::Own`] then. Quicker than to ask that; false can also mean that it wasn't looked at.
    #[inline]
    pub(crate) fn is_at_a_plain_one(&self, jvm: &Jvm) -> bool {
        !self.begins
            && self.first.is_none()
            && self.slots.all_there()
            && self.frames.last().is_some_and(|f| !f.enters)
            && self.instruction(jvm).is_plain()
    }

    #[inline]
    pub(crate) fn instruction(&self, jvm: &Jvm) -> Ins {
        let f = self.frames.last().expect("a frame");
        self.found.unwrap_or_else(|| jvm.methods[f.method as usize].code[f.at as usize])
    }

    pub fn next(&self, jvm: &Jvm) -> Result<Request, Stop> {
        if self.begins {
            return Ok(Request::Own);
        }
        let Some(f) = self.frames.last() else { return Ok(Request::Exit) };
        match &self.first {
            None => {}
            Some(First::Volatile) => return Ok(Request::AfterVolatile),
            Some(First::Room(size)) => return Ok(Request::Room(*size)),
            Some(First::Say(fd, text)) => {
                return Ok(Request::Write { fd: *fd, bytes: Bytes::Own(text.clone().into_bytes()), at: None })
            }
            Some(First::Fill { at, bytes, .. }) => return Ok(Request::Fill { at: *at as u64, bytes: bytes.clone() }),
            Some(First::Stores { at, bytes, size, .. }) => {
                let these = &bytes[bytes.len() - *size as usize..];
                let value = these.iter().fold(0i64, |v, b| v << 8 | *b as i64);
                let (address, known) = Default::default();
                let value = if *size == 1 { value as i8 as i64 } else { value };
                return Ok(Request::Store { at: *at, size: *size, value, order: Order::Plain, address, known });
            }
            Some(First::Load { classes, stage }) => {
                return Ok(match stage {
                    Stage::Open => {
                        let l = classes.last().expect("one to load");
                        let path = format!("{}{}.class", PLACES[l.place], l.name);
                        Request::Open { path: Bytes::Own(path.into_bytes()), flags: 0, mode: 0 }
                    }
                    Stage::Read(fd) => Request::Read { fd: *fd, max: 1 << 24, at: None },
                    Stage::Close(fd) => Request::Close { fd: *fd },
                    Stage::Define => Request::Own,
                })
            }
            Some(First::Halves(h)) => {
                let (at, size, order, address) = (h.at + 4 * h.high as u64, 4, Order::Plain, h.address);
                if h.loads {
                    return Ok(Request::Load { at, size, order, base: h.base, leads: false, address });
                }
                let n = !h.high as usize;
                return Ok(Request::Store { at, size, value: self.top(n), order, address, known: self.slots.known(n) });
            }
            Some(First::Unwind(_)) if self.throws_in_compiled(jvm).is_some() => return Ok(Request::Own),
            Some(First::Unwind(e)) => {
                return Ok(match self.handler(jvm, *e) {
                    Ok(None) if f.fences => Request::Fence,
                    Ok(None) if f.monitor != 0 => Request::Unlock(f.monitor as u64, By::Code),
                    _ => Request::Own,
                })
            }
        }
        if f.enters {
            return Ok(Request::TryLock(f.monitor as u64, By::Code));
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
            Ok(Request::Store { at, size: e.size(), value: e.cut(value), order, address, known })
        };
        let deadline = || match top(1) {
            0 => None,
            1 => Some(Deadline { clock: Clock::Monotonic, at: top(0) }),
            _ => Some(Deadline { clock: Clock::Real, at: top(0) }),
        };
        let class = |c: u32| jvm.classes[c as usize].statics_at;
        let field = |o: i64, i: u32| jvm.object(o).map(|o| o.at + i as u64);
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
                            Element::Any => {
                                let base = self.frames.last().map_or(0, |f| f.base as usize);
                                jvm.no_copy(self.slots[base], top(2))?
                            }
                            _ => shown(&jvm.class_of(v)?.name),
                        };
                        return Err(Trouble::Throw("java/lang/ArrayStoreException", Some(what)));
                    }
                    _ => v,
                };
                return store(at, each, v, Order::Plain, known(&[1 + w, 2 + w]), known(&[w]));
            }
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
                let (old, new) = (e.cut(top(1)), e.cut(top(0)));
                // Simple: what it expects counts as a part of its address.
                let (address, known) = (known(&[1, 2, 3]), known(&[0]));
                Request::Swap(Swap { at, size, old, new, order, weak, tells, address, known })
            }
            Ins::Intern => {
                let Kind::Array(count) = jvm.object(top(1))?.kind else { return stop("a String without its bytes")? };
                Request::Peek(Bytes::At { from: jvm.bytes_of(top(1)), count })
            }
            Ins::Define => {
                if top(3) == 0 {
                    return null();
                }
                let from = jvm.bytes_at(top(3), top(2), top(1))?;
                Request::Peek(Bytes::At { from, count: top(1) as u32 })
            }
            Ins::Last => Request::Last,
            Ins::Collect => Request::Collect,
            Ins::ListLock(true) => Request::Lock(crate::jvm::collect::LIST),
            Ins::ListLock(false) => Request::Unlock(crate::jvm::collect::LIST, By::Call),
            Ins::Holds => Request::Holds(jvm.object(top(0))?.at),
            Ins::Fence => Request::Fence,
            Ins::LoadFence => Request::LoadFence,
            Ins::StoreFence(stays) => Request::StoreFence(stays),
            Ins::Enter => Request::TryLock(jvm.object(top(0))?.at, By::Code),
            Ins::EnterBlocked => Request::Lock(top(0) as u64),
            Ins::Leave => Request::Unlock(jvm.object(top(0))?.at, By::Code),
            Ins::InitEnter(c) => Request::TryLock(class(c), By::Call),
            Ins::InitBegins(c) if jvm.classes[c as usize].init == Init::No => Request::Remember,
            Ins::LinkBegins => Request::Remember,
            Ins::InitEnds(_) | Ins::InitFails(_) | Ins::Links(_) | Ins::Keeps(..) | Ins::LinkFails => Request::Publish,
            Ins::InitLeave(c) => Request::Unlock(class(c), By::Call),
            Ins::Return | Ins::ReturnValue | Ins::ReturnCut(_) | Ins::ReturnWide => match self.frames.last() {
                Some(f) if f.fences => Request::Fence,
                Some(f) if f.monitor != 0 => Request::Unlock(f.monitor as u64, By::Code),
                _ => Request::Own,
            },
            Ins::Wait(leaves) => Request::Wait { at: top(0) as u64, leaves },
            Ins::Again => Request::Again(top(0) as u64),
            Ins::TryAgain(leaves) => Request::TryAgain { at: top(0) as u64, leaves },
            Ins::TakeTold => Request::TakeList(crate::jvm::collect::TOLD),
            Ins::SwapTold => {
                let (at, old, new, known) = (crate::jvm::collect::TOLD, top(1), top(0), Known::default());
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
            Ins::Unpark | Ins::Interrupt => match jvm.threads.get(&top(0)) {
                None => Request::Own,
                Some(t) if ins == Ins::Unpark => Request::Unpark(*t),
                Some(t) => Request::Interrupt(*t),
            },
            Ins::ClearInterrupt => Request::ClearInterrupt,
            Ins::Look => match jvm.threads.get(&top(2)) {
                None => Request::Own,
                Some(t) => Request::Look { thread: *t, about: top(1) },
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
            Ins::OpenNumbers => Request::OpenNumbers,
            Ins::Spent { bytes } => Request::Spent { of: top(1), bytes },
            Ins::LookInside => match jvm.threads.get(&top(2)) {
                None => Request::Own,
                Some(t) => Request::LookInside { thread: *t, session: top(1), error: top(0) },
            },
            Ins::Spawn => Request::Spawn(top(0)),
            Ins::Sys(s) => return s.request(jvm, &self.slots),
            Ins::Zip(z) => return z.request(jvm, &self.slots),
            Ins::Sum(s) => return s.request(jvm, &self.slots),
            Ins::Row(r) => return r.request(jvm, &self.slots),
            Ins::Scan(s) => return s.request(jvm, &self.slots),
            Ins::Text(t) => return t.request(jvm, &self.slots),
            Ins::StoreBytes => Request::Own,
            Ins::Send => {
                let Kind::Array(count) = jvm.object(top(0))?.kind else { return stop("a send of no array")? };
                let bytes = Bytes::At { from: jvm.bytes_of(top(0)), count };
                Request::Send { machine: top(2) as u32, port: top(1) as u32, bytes }
            }
            Ins::Receive => Request::Receive { port: top(0) as u32 },
            Ins::Stop(i) => return stop(jvm.texts[i as usize].clone())?,
            _ => Request::Own,
        })
    }

    /// Where the innermost frame handles the exception, if it does. Or the class whose loader has to be asked first,
    /// and where the handler for it is.
    fn handler(&self, jvm: &Jvm, exception: i64) -> Result<Option<u32>, (String, u32)> {
        let Some(f) = self.frames.last() else { return Ok(None) };
        let at = f.at - 1;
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

    /// The names of the classes that the thread is defining, all but the innermost.
    fn defines(&self, jvm: &Jvm) -> Vec<String> {
        let calls = self.frames.windows(2).filter(|f| {
            let at = (f[0].at as usize).checked_sub(1);
            at.and_then(|at| jvm.methods[f[0].method as usize].code.get(at)) == Some(&Ins::Defined)
        });
        let texts = calls.map(|f| self.slots[f[1].base as usize - 2] as usize);
        texts.map(|t| jvm.texts[t].clone()).collect()
    }

    fn call(&mut self, jvm: &mut Jvm, method: u32) -> Result<(), Trouble> {
        if jvm.methods[method as usize].code.is_empty() {
            jvm.translate(method)?;
        }
        let method = match jvm.methods[method as usize].instead {
            Some((i, own)) if jvm.way_of(i) != Way::Java => own,
            _ => jvm.versions.get(&(method, 0)).copied().unwrap_or(method),
        };
        self.enough_stack(jvm, method)?;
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
        let fences = m.fences;
        self.slots.fill_up(base + m.locals as usize);
        self.frames.push(Frame {
            method,
            at: 0,
            base: base as u32,
            monitor,
            enters: synchronized,
            again: false,
            fences,
        });
        Ok(())
    }

    /// The load that has to be done before the instruction can: it needs the value, and that was left open. What moves a
    /// value, or stores it, doesn't need it.
    fn waits_for(&self, jvm: &Jvm, ins: Ins) -> Option<u32> {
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
            // A division by 0 throws: that is a branch.
            Ins::Do(t @ (Ty::Int | Ty::Long), Do::Div | Do::Rem) => last(2 * slot(t)),
            Ins::Do(..) | Ins::Compare(..) | Ins::Neg(_) | Ins::Convert(..) | Ins::Narrow(_) | Ins::Inc(..) => last(0),
            Ins::If(..) | Ins::Switch(_) | Ins::ReturnCut(_) => last(1),
            Ins::Unless(check, _) => last(check.takes()),
            Ins::Trap(_) => last(0),
            Ins::NewArray(_) | Ins::Length | Ins::Cast(_) | Ins::InstanceOf(_) | Ins::Throw => last(1),
            Ins::GetField(..) => last(1),
            Ins::IfTwo(..) | Ins::GetElement(_) | Ins::GetAt(..) => last(2),
            // The object, and not the value.
            Ins::PutField(_, _, e) => 1 + e.wide()..2 + e.wide(),
            // The type of a reference is looked at, and a boolean is cut.
            Ins::PutElement(e @ (Element::Reference | Element::Any | Element::Byte)) => last(3 + e.wide()),
            Ins::PutElement(e) => 1 + e.wide()..3 + e.wide(),
            Ins::PutAt(..) => 1..3,
            Ins::SwapAt(..) => 1..4,
            Ins::Enter | Ins::Leave => last(1),
            Ins::Sum(s) => last(s.needs()),
            Ins::Row(r) => r.needs(&self.slots),
            Ins::Scan(s) => last(s.needs(&self.slots)),
            Ins::Text(t) => t.needs(),
            Ins::Now(Now::Since) => last(1),
            Ins::Now(_) => last(0),
            // Its object: for its class, its monitor, or as it mustn't be null.
            Ins::Call(m) | Ins::CallDirect(m) | Ins::CallVirtual(_, m) | Ins::CallInterface(_, m, _) => {
                let m = &jvm.methods[m as usize];
                let n = m.arguments as usize;
                let looks = m.flags & 0x8 == 0 && n > 0;
                n - looks as usize..n
            }
            _ => return self.slots.first_open(),
        };
        needs.into_iter().find_map(|n| self.slots.known(n).open())
    }

    fn load(&mut self, name: String) {
        let l = Loading { name, place: 0, file: None };
        self.first = Some(First::Load { classes: vec![l], stage: Stage::Open });
    }

    /// The String of this text if there is one; if not, makes it, and the instruction comes again.
    fn text(&mut self, jvm: &mut Jvm, text: &str) -> Result<Option<i64>, Trouble> {
        if let Some(s) = jvm.interned.get(text) {
            return Ok(Some(*s));
        }
        // The JVM's own texts always have room: what it says when there is none is one of them.
        if jvm.methods[self.frame().method as usize].member.is_some() {
            jvm.room(64 + 2 * text.len() as u64)?;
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
        let done = self.does(jvm, t, answer);
        self.slots.end();
        done
    }

    fn does(&mut self, jvm: &mut Jvm, t: u32, answer: Answer) -> Result<(), Stop> {
        let stood = self.frames.last().map(|f| (self.frames.len(), f.at));
        let found = self.found;
        let mut done = self.act(jvm, t, answer);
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
                Trouble::Throw(class, message) => jvm.thrower(class, message),
                Trouble::Exhausted(message) => jvm.exhausted(message),
                Trouble::Overflow(m) => {
                    self.slots.push(m as i64);
                    jvm.overflowed(false)
                }
                Trouble::Delayed => {
                    self.slots.push(0);
                    jvm.overflowed(true)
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
            Ins::High => (2, false),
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

    /// `arraycopy` goes on by one element, up or down, if there is one more: its array and index twice, for a load and a store at `body`.
    fn copies_on(&mut self, by: i16, body: u32) {
        let base = self.frame().base as usize;
        let [from, at, to, to_at, n, i] = [0, 1, 2, 3, 4, 5].map(|l| base + l);
        let next = self.slots[i] + by as i64;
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
                        self.slots.push(calculate(half, &[value]));
                    }
                }
                begins(at, 0, address, false)
            }
            _ => unreachable!("it asks for none"),
        }));
    }

    /// Whether it may choose the high half of two to be the first.
    pub(crate) fn may_begin_high(&self) -> bool {
        matches!(&self.first, Some(First::Halves(h)) if !h.high && !h.last)
    }

    pub(crate) fn begins_high(&mut self) {
        if let Some(First::Halves(h)) = &mut self.first {
            h.high = true;
        }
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
                self.push_of(true, calculate(Ins::Join, &[low, high]));
            }
            self.slots.leave(!h.wide as usize);
        }
        Ok(())
    }

    /// A load that was left open is done, or an atomic instruction. Gives all numbers that are known by that, this one too.
    pub fn comes(&mut self, number: u32, value: i64, known: Known) -> Vec<(u32, i64, Known)> {
        let mut out = vec![];
        let mut now = self.slots.loaded(number, value).map(|v| (number, v, known));
        while let Some((n, v, k)) = now {
            out.push((n, v, k));
            self.slots.is(n, v, k);
            now = self.slots.next_made(calculate);
        }
        out
    }

    fn act(&mut self, jvm: &mut Jvm, t: u32, answer: Answer) -> Result<(), Trouble> {
        if self.begins {
            self.begins = false;
            if self.object != 0 {
                self.slots.push(self.object);
            }
            let m = match self.object {
                0 if !self.slots.is_empty() => native::processes::DISPATCHES,
                0 => STARTS,
                _ => "the JVM's call of a thread",
            };
            return self.call(jvm, jvm.method_names[m]);
        }
        match self.first.take() {
            None => {}
            Some(First::Volatile | First::Say(..)) => return Ok(()),
            Some(First::Room(_)) => {
                if answer.word()? != 0 {
                    return Ok(());
                }
                self.frame().at += 1;
                return Err(Trouble::Exhausted(crate::jvm::limits::HEAP));
            }
            Some(First::Fill { at, text, .. }) => {
                // Another thread may have been quicker: then its String is the one.
                if let Some(text) = text {
                    jvm.interned.entry(text).or_insert(at);
                }
                return Ok(());
            }
            Some(First::Stores { at, mut bytes, size, mut then }) => {
                bytes.truncate(bytes.len() - size as usize);
                if !bytes.is_empty() {
                    self.first = Some(First::Stores { at: at + size as u64, bytes, size, then });
                } else if let Some((at, bytes)) = then.pop() {
                    self.stores(at, bytes, size);
                    if let Some(First::Stores { then: t, .. }) = &mut self.first {
                        *t = then;
                    }
                }
                return Ok(());
            }
            Some(First::Load { classes, stage }) => return self.loaded(jvm, classes, stage, answer),
            Some(First::Unwind(e)) => return self.unwind(jvm, e, &answer),
            Some(First::Halves(_)) if answer == Answer::Error("EFAULT".into()) => return Err(fault()),
            Some(First::Halves(h)) => return self.half_done(h, answer),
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
            return Err(fault());
        }
        // An instruction of the machine's that asked for nothing: its trouble is what has to be thrown.
        if matches!(answer, Answer::Own) && !ins.is_plain() {
            match self.machine(jvm, ins) {
                Err(e) => {
                    self.frame().at += 1;
                    return Err(e);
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
        if matches!(ins, Ins::Return | Ins::ReturnValue | Ins::ReturnCut(_) | Ins::ReturnWide) {
            // One thing at a time, and then it comes here again.
            if std::mem::take(&mut f.fences) {
                return Ok(());
            }
            let monitor = std::mem::take(&mut f.monitor);
            if monitor != 0 {
                self.has_left(monitor);
                return self.tells(jvm, &answer);
            }
            if self.was_reserved() {
                self.frame().at += 1;
                return Err(Trouble::Delayed);
            }
        }
        let f = self.frame();
        let base = f.base as usize;
        f.at += 1;
        if self.calculates_later(ins) {
            return Ok(());
        }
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
            }
            Ins::Inc(i, by) => {
                let v = self.slots.take(base + i as usize);
                self.slots.set(base + i as usize, (v as i32).wrapping_add(by as i32) as i64);
            }
            Ins::Do(ty, what) => {
                let shift = matches!(what, Do::Shl | Do::Shr | Do::Ushr);
                let b = self.pop_of(if shift { Ty::Int } else { ty });
                let a = self.pop_of(ty);
                self.push_of(ty.wide(), calculated(ty, what, a, b)?);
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
            Ins::Compare(ty, otherwise) => {
                let (b, a) = (self.pop_of(ty), self.pop_of(ty));
                self.slots.push(compared(ty, otherwise, a, b));
            }
            Ins::If(c, to) => {
                if holds(c, self.pop(), 0) {
                    self.frame().at = to;
                }
            }
            Ins::IfTwo(c, to) => {
                let (b, a) = (self.pop(), self.pop());
                if holds(c, a, b) {
                    self.frame().at = to;
                }
            }
            Ins::Goto(to) => self.frame().at = to,
            Ins::Unless(check, to) => {
                let holds = self.checks(jvm, check)?;
                self.slots.drop(check.takes());
                if !holds {
                    self.frame().at = to;
                }
            }
            Ins::Trap(exit) => self.leaves(jvm, exit)?,
            Ins::Jsr(to) => {
                let back = self.frame().at;
                self.slots.push(back as i64);
                self.frame().at = to;
            }
            Ins::Ret(i) => self.frame().at = self.slots[base + i as usize] as u32,
            Ins::Switch(i) => {
                let v = self.pop() as i32;
                let s = &jvm.switches[i as usize];
                let to = s.cases.binary_search_by_key(&v, |c| c.0).map_or(s.other, |i| s.cases[i].1);
                self.frame().at = to;
            }
            Ins::Pop(n) => self.drop(n as usize),
            Ins::Dup(n, under) => self.slots.duplicate(n as usize, under as usize),
            Ins::Swap => self.slots.swap(),
            Ins::New(c) => {
                let size = jvm.classes[c as usize].size as u64;
                jvm.room(size)?;
                let o = jvm.make(c, size, Kind::Instance);
                self.slots.push(o);
            }
            Ins::Own(c) => {
                let size = jvm.classes[c as usize].size as u64;
                jvm.addresses(size)?;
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
                    return Err(Trouble::Throw("java/lang/CloneNotSupportedException", Some(name)));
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
            Ins::Call(m) => self.call(jvm, m)?,
            Ins::CallDirect(m) => {
                jvm.object(self.top(jvm.methods[m as usize].arguments as usize - 1))?;
                self.call(jvm, m)?;
            }
            Ins::CallVirtual(..) | Ins::CallInterface(..) => {
                let m = self.selected(jvm, ins, false)?;
                self.call(jvm, m)?;
            }
            Ins::UnlessFinalized if jvm.class_of(self.slots[base])?.finalizes => {}
            Ins::Return | Ins::UnlessFinalized => {
                self.slots.truncate(base);
                self.frames.pop();
                if let Some(f) = self.frames.last_mut() {
                    f.at -= std::mem::take(&mut f.again) as u32;
                }
            }
            Ins::ReturnCut(e) => {
                let v = e.cut(self.pop());
                self.slots.truncate(base);
                self.slots.push(v);
                self.frames.pop();
            }
            Ins::ReturnValue | Ins::ReturnWide => {
                let wide = ins == Ins::ReturnWide;
                let v = self.pop_of(if wide { Ty::Long } else { Ty::Int });
                self.slots.truncate(base);
                self.push_of(wide, v);
                self.frames.pop();
            }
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
                if matches!(ins, Ins::LinkedOn(..)) {
                    // The handle is below what it is given.
                    let given = jvm.methods[m as usize].arguments as usize - 1 - (with != 0) as usize;
                    jvm.object(self.top(given))?;
                }
                self.slots.extend((with != 0).then_some(with as i64));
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
                jvm.linked.entry(site).or_insert((m as u32, with as u32));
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
                let file = jvm.read_class(&answer.bytes()?, name.as_deref(), loader, nest, flags)?;
                self.drop(7);
                jvm.texts.push(file.name.clone());
                self.slots.push(jvm.texts.len() as i64 - 1);
                if file.loader > 0 {
                    jvm.read.insert(jvm.texts.len() as u32 - 1, Arc::new(file));
                    return Ok(());
                }
                // Those above it are read first.
                let l = Loading { name: file.name.clone(), place: 0, file: Some(Arc::new(file)) };
                self.first = Some(First::Load { classes: vec![l], stage: Stage::Define });
            }
            Ins::NewBytes(i) => {
                let bytes = jvm.bytes[i as usize].clone();
                let at = jvm.make_array(jvm.array_of_bytes(), bytes.len() as u32);
                self.slots.push(at);
                self.first = Some(First::Fill { at: jvm.bytes_of(at) as i64, bytes, text: None });
            }
            Ins::ConstantAt => {
                let file = jvm.classes[jvm.mirrored(self.top(1))? as usize].file.clone();
                let Some(file) = file else { return stop("a constant of a class without a file")? };
                let v = match file.get(self.top(0) as u16)? {
                    Const::Int(v) => *v as i64,
                    Const::Float(v) => *v as i32 as i64,
                    Const::Long(v) => *v,
                    Const::Double(v) => *v as i64,
                    Const::Utf8(t) => match self.text(jvm, t)? {
                        Some(s) => s,
                        None => return Ok(()),
                    },
                    _ => return Err(Trouble::Throw("java/lang/IllegalArgumentException", None)),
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
                            return Err(Trouble::Throw("java/lang/ClassCircularityError", Some(plain(n))));
                        }
                        self.frame().again = true;
                        let m = jvm.loading(n, For::Definition);
                        return self.call(jvm, m);
                    }
                    jvm.read.remove(&text);
                    // Another thread may have been quicker, or its own loader while it looked for those above.
                    if jvm.class_names.contains_key(file.name.as_str()) {
                        let m = jvm.duplicate(&file.name);
                        return self.call(jvm, m);
                    }
                    jvm.may_be_defined(&file)?;
                    jvm.define(file)?;
                }
                let domain = self.pop();
                let c = jvm.class_names[jvm.texts[self.pop() as usize].as_str()];
                let loader = jvm.loader_object(&jvm.classes[c as usize].name);
                if loader != 0 {
                    // In the Class object from the beginning: nobody can see it without.
                    let of = jvm.class_names["java/lang/Class"];
                    let all = jvm.classes[of as usize].fields.clone();
                    let field = all.iter().find(|f| &*f.name == "classLoader").ok_or(Stop("Class's fields".into()))?;
                    let (at, bytes) = (jvm.mirror(c) + field.at as i64, (loader as u32).to_le_bytes().to_vec());
                    self.first = Some(First::Fill { at, bytes, text: None });
                }
                jvm.domains.insert(c, domain);
                self.slots.push(jvm.mirror(c));
            }
            Ins::Lambda(c, n) => {
                jvm.room(jvm.width.header() as u64)?;
                let captured = self.slots.split_off(self.slots.len() - n as usize);
                let o = jvm.make(c, jvm.width.header() as u64, Kind::Lambda(captured));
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
            Ins::LinkBegins | Ins::LinkFails => {}
            Ins::InitFails(c) => {
                jvm.classes[c as usize].init = Init::Failed;
                jvm.failures.insert(c, self.pop());
            }
            Ins::InitFailure(c) => self.slots.push(jvm.failures[&c]),
            Ins::CurrentThread => self.slots.push(self.current),
            Ins::CurrentCarrier => self.slots.push(self.object),
            Ins::ThreadNumber => {
                let thread = self.pop();
                self.slots.push(jvm.threads.get(&thread).map_or(0, |t| *t as i64 + 1));
            }
            Ins::CarriesThread => {
                self.current = self.pop();
                self.lends = jvm.version.threads_own_monitors() && self.current != self.object;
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
            Ins::Report | Ins::Circles => {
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
            Ins::Peak => self.slots.push(jvm.peak as i64),
            Ins::SetPeak => jvm.peak = self.pop() as u32,
            Ins::OpenNumbers => self.slots.push(answer.word()?),
            Ins::Spent { .. } => {
                self.drop(2);
                self.push_of(true, answer.word()?);
            }
            Ins::LookInside => {
                self.drop(3);
                self.slots.push(if let Answer::Word(found) = answer { found } else { 0 });
            }
            Ins::ThreadAfter => {
                let last = self.pop();
                let last = jvm.threads.get(&last).map(|t| (*t, last));
                let next = jvm.threads.iter().map(|t| (*t.1, *t.0)).filter(|t| Some(*t) > last).min();
                self.slots.push(next.map_or(0, |t| t.1));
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
                // Under this method's frame, the one that asks.
                let all = self.frames.iter().rev().map(|f| &jvm.methods[f.method as usize]);
                // Not the JVM's own frames, nor those by which reflection calls.
                let mut all = all.filter(|m| m.member.is_some()).skip(2).filter(|m| {
                    let of = &jvm.classes[m.class as usize].name;
                    let form = jvm.member_of(m).is_some_and(|m| m.of_form);
                    !of.starts_with("jdk/internal/reflect/Direct") && !m.name.starts_with(INVOKE) && !form
                });
                let c = all.next().map(|m| m.class);
                self.slots.push(c.map_or(0, |c| jvm.mirror(c)));
            }
            Ins::ProgramCalls => {
                let of = |f: &Frame| jvm.methods[f.method as usize].class;
                let programs = |c: &u32| jvm.classes[*c as usize].file.as_ref().is_some_and(|f| f.program);
                let found = self.frames.iter().rev().map(of).find(programs);
                self.slots.push(found.map_or(0, |c| jvm.mirror(c)));
            }
            Ins::Initiated(text) => {
                let (m, name) = (self.pop(), jvm.texts[text as usize].clone());
                let c = if m == 0 { None } else { Some(jvm.mirrored(m)?) };
                let c = c.filter(|c| plain(&jvm.classes[*c as usize].name) == plain(&name));
                if let Some(c) = c {
                    jvm.class_names.entry(name.into()).or_insert(c);
                }
                self.slots.push(c.is_some() as i64);
            }
            Ins::Unresolved(asks, text) => {
                let name = jvm.texts[text as usize].as_str().into();
                let cause = self.pop();
                jvm.unresolved.entry((asks, name)).or_insert(cause);
            }
            Ins::LoaderNumber => {
                let n = jvm.number_of_loader(self.pop())?;
                self.slots.push(n as i64);
            }
            Ins::LoadedBy(asks) => {
                let n = jvm.number_of_loader(self.top(0))?;
                let asked = jvm.literal(self.top(1))?.to_string();
                let name = asked.replace('.', "/");
                let found = match asked.contains('/') || !is_name(&name) {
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
                let c = &jvm.classes[jvm.mirrored(self.pop())? as usize];
                let of = c.file.as_ref().map(|f| f.inner_flags.unwrap_or(f.flags));
                let is_hidden = c.is_hidden();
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
                self.slots.push((of.unwrap_or(none) & !0x20) as i64);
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
                let is_one = name.starts_with('[') && name.ends_with(';') && is_name(name) && !name.contains('/');
                self.slots.push(if is_one { (name.len() - from + 1) as i64 } else { 0 });
            }
            Ins::ClassForName => {
                let asked = jvm.literal(self.top(0))?.to_string();
                let name = asked.replace('.', "/");
                if !is_name(&name) {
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
            Ins::Intern => {
                let (coder, _, s) = (self.pop(), self.pop(), self.pop());
                let bytes = answer.bytes()?;
                let text = match coder {
                    0 => bytes.iter().map(|b| *b as char).collect(),
                    _ => {
                        let units: Vec<u16> = bytes.chunks(2).map(|b| u16::from_le_bytes([b[0], b[1]])).collect();
                        text_of(&units)
                    }
                };
                self.slots.push(*jvm.interned.entry(text).or_insert(s));
            }
            Ins::CheckSize => {
                let n = self.pop();
                if n < 0 {
                    return Err(Trouble::Throw("java/lang/NegativeArraySizeException", Some(n.to_string())));
                }
            }
            Ins::Last => drop(answer),
            Ins::Holds => {
                self.drop(1);
                self.slots.push(answer.word()?);
            }
            Ins::TraceElements => {
                let e = self.pop();
                let m = jvm.trace_elements(e);
                self.call(jvm, m)?;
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
                self.slots.push(if first { jvm.first(c.each) } else { c.each.size() as u64 } as i64);
            }
            Ins::FieldCount => {
                let c = jvm.class_of(self.pop())?;
                self.slots.push(c.fields.len() as i64);
            }
            Ins::CollectorBegins => self.slots.push(!std::mem::replace(&mut jvm.collector_begun, true) as i64),
            Ins::RawWord => {
                let c = jvm.class_names["java/lang/Object"];
                let at = jvm.make(c, OUTSIDE as u64 + 8, Kind::Raw) + OUTSIDE as i64;
                self.slots.push(at);
            }
            Ins::Allocate => {
                let c = jvm.class_names["java/lang/Object"];
                let n = self.pop();
                jvm.addresses(n as u64)?;
                let at = jvm.make(c, OUTSIDE as u64 + n as u64, Kind::Bytes(n as u32)) + OUTSIDE as i64;
                self.slots.push(at);
            }
            // Whoever uses it from here on is stopped.
            Ins::Free => {
                let at = self.pop();
                if at != 0 {
                    jvm.bytes_at(0, at, 0)?;
                    let n = jvm.owners[at as usize / 8] as usize - 1;
                    let o = &mut jvm.objects[n];
                    if o.kind == Kind::Bytes(0) || at != o.at as i64 + OUTSIDE as i64 {
                        return stop("freeing memory twice, or from its middle")?;
                    }
                    o.kind = Kind::Bytes(0);
                }
            }
            Ins::StoreBytes => {
                let (v, n) = (self.pop(), self.pop());
                let (offset, object) = (self.pop(), self.pop());
                let at = jvm.at_offset(object, offset, n)?;
                // HotSpot stores as many at once as the address and the number of them are multiples of.
                let size = 1 << (at | n as u64 | 8).trailing_zeros();
                self.stores(at, vec![v as u8; n as usize], size);
            }
            Ins::Sys(s) => match s.done(jvm, &mut self.slots, answer)? {
                Left::Nothing => {}
                Left::Store(at, bytes) => self.stores(at, bytes, 1),
                Left::Scatter(mut all) => {
                    all.reverse();
                    if let Some((at, bytes)) = all.pop() {
                        self.stores(at, bytes, 1);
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
            Ins::Zip(z) => {
                let input = if let Answer::Bytes(b) = answer { b } else { vec![] };
                if let Left::Store(at, bytes) = z.done(jvm, &mut self.slots, input)? {
                    self.stores(at, bytes, 1);
                }
            }
            Ins::Digest(kind) => kind.done(jvm, &mut self.slots),
            Ins::Cipher(kind) => kind.done(jvm, &mut self.slots),
            Ins::Number(kind) => kind.done(jvm, &mut self.slots),
            Ins::Row(r) => {
                if !r.done(jvm, &mut self.slots, answer)? {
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
            Ins::ZipMessage => {
                let text = jvm.zip_message(self.top(0));
                if let Some(s) = self.text(jvm, &text)? {
                    self.drop(1);
                    self.slots.push(s);
                }
            }
            Ins::StaticBase => {
                let c = jvm.mirrored(self.pop())?;
                self.slots.push(jvm.classes[c as usize].statics_at as i64);
            }
            Ins::FieldsOf => {
                let public = self.pop() != 0;
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.fields_of(c, public);
                self.call(jvm, m)?;
            }
            Ins::MethodsOf(constructors) => {
                let public = self.pop() != 0;
                let c = jvm.mirrored(self.pop())?;
                let m = jvm.methods_of(c, constructors, public);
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
                if !crate::jvm::native::files::built_in(&name, jvm.system) {
                    self.drop(1);
                    self.slots.push(0);
                }
            }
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
            Ins::Sees(by) => {
                let c = jvm.mirrored(self.top(0))?;
                jvm.may_name(by, c)?;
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
                let of = Some(jvm.mirrored(self.pop())?);
                let mut all = std::iter::successors(of, |c| jvm.classes[*c as usize].above);
                let main = |c: u32| format!("{}.main([Ljava/lang/String;)V", jvm.classes[c as usize].name);
                let m = all.find_map(|c| jvm.method_names.get(main(c).as_str()).copied());
                self.call(jvm, m.ok_or(Stop("a program without a main method".into()))?)?;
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
                let says = match jvm.what_was_null(self.top(0)) {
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
                if k.is_hidden() {
                    name = name.replace('+', "/");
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
            Ins::IsArray | Ins::IsInterface | Ins::IsPrimitive => {
                let c = &jvm.classes[jvm.mirrored(self.pop())? as usize];
                self.slots.push(match ins {
                    Ins::IsArray => c.element.is_some(),
                    Ins::IsInterface => c.flags & 0x200 != 0,
                    _ => c.above.is_none() && c.file.is_none(),
                } as i64);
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
                if k.is_hidden() {
                    text = text.replace('+', ".");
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
                if &**name == "void" || name.bytes().take_while(|b| *b == b'[').count() == MOST_DIMENSIONS {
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
                jvm.copy_checks(from, at, to, to_at, n)?;
                self.drop(5);
                self.slots.push((from == to && at < to_at) as i64);
            }
            Ins::CopyNext(by, body) => self.copies_on(by, body),
            Ins::GetStatic(_, _, e) => {
                self.slots.promised(e);
                self.push_of(e == Element::Wide, e.cut(answer.word()?));
            }
            Ins::GetField(_, _, e) => {
                self.drop(1);
                self.slots.promised(e);
                self.push_of(e == Element::Wide, e.cut(answer.word()?));
            }
            Ins::GetElement(e) => {
                let each = jvm.each(self.top(1), e)?;
                self.drop(2);
                self.slots.promised(each);
                self.push_of(e == Element::Wide, each.cut(answer.word()?));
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
                // No other thread can see that `arraycopy` counts, so it takes no step.
                if let (Element::Any, Ins::CopyNext(by, body)) = (e, self.instruction(jvm)) {
                    self.frame().at += 1;
                    // Nor does the next load wait for the value just copied.
                    self.slots.end();
                    self.copies_on(by, body);
                }
            }
            Ins::GetAt(e, _) => {
                let e = jvm.field_at(self.top(1), self.top(0), e)?;
                self.drop(2);
                self.slots.promised(e);
                self.slots.push(e.cut(answer.word()?));
            }
            Ins::PutAt(_, order) => {
                self.drop(3);
                self.after_store(order);
            }
            Ins::SwapAt(e, Swapping { tells, .. }) => {
                self.slots.leave(4);
                let e = if tells { e } else { Element::Int };
                self.slots.promised(e);
                self.slots.push(e.cut(answer.word()?));
            }
            Ins::Enter if answer == Answer::Word(0) => self.call(jvm, jvm.blocked)?,
            Ins::Enter | Ins::EnterBlocked => {
                let monitor = self.pop();
                // The frame that waits for it isn't the one that enters.
                self.has_entered(self.frames.len() - if ins == Ins::Enter { 1 } else { 2 }, monitor);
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
                self.has_entered(self.frames.len() - 2, monitor);
            }
            Ins::MayLeave => self.slots.push(self.may_leave(jvm) as i64),
            Ins::TakeTold => self.slots.push(answer.word()?),
            Ins::SwapTold | Ins::SwapTime => {
                self.drop(2);
                self.slots.push(answer.word()?);
            }
            Ins::TryAgain(_) => {
                self.drop(1);
                self.slots.push(answer.word()?);
            }
            Ins::Notify(_) => {
                self.drop(1);
                let Answer::Words(who) = answer else { return stop("a notice without an answer")? };
                let threads = jvm.threads.iter().filter(|t| who.contains(&(*t.1 as i64))).map(|t| *t.0);
                let before = self.slots.len();
                self.slots.extend(threads.chain(who.iter().filter(|w| **w < 0).map(|w| -w)));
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
                let depth = if is_new { self.keep_trace(jvm, e, None)? } else { 0 };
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
            Ins::MostUsedAnew => jvm.most_used = jvm.used,
            Ins::ClassesLoaded => self.push_of(true, jvm.classes.iter().filter(|c| c.file.is_some()).count() as i64),
            Ins::ThreadsBegun => self.push_of(true, jvm.threads.len() as i64),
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
            Ins::High | Ins::Join => unreachable!("no code has it"),
            Ins::Stop(_) => unreachable!("stopped before it"),
        }
        Ok(())
    }

    /// Next it stores these, from there on, so many at once.
    fn stores(&mut self, at: u64, mut bytes: Vec<u8>, size: u8) {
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

    /// One frame further on the way to the handler.
    fn unwind(&mut self, jvm: &mut Jvm, e: i64, answer: &Answer) -> Result<(), Trouble> {
        // Simple: the interpreter looks for a handler, not the compiled code.
        if let Some(exit) = self.throws_in_compiled(jvm) {
            self.first = Some(First::Unwind(e));
            return self.leaves(jvm, exit);
        }
        let handler = match self.handler(jvm, e) {
            Ok(h) => h,
            Err((name, at)) => {
                let asks = jvm.methods[self.frame().method as usize].class;
                let m = match jvm.unresolved.get(&(asks, name.as_str().into())) {
                    // That is thrown instead, and as HotSpot has it: from where the handler is.
                    Some(why) => {
                        let why = *why;
                        self.slots.push(why);
                        self.frame().at = at + 1;
                        jvm.absent_again(&name, why)?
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
            Found::Load(name) if name.contains("//") => {
                self.frame().at += 1;
                if let Some(cause) = jvm.unresolved.get(&(caller, name.as_str().into())) {
                    let why = *cause;
                    self.slots.push(why);
                    let m = jvm.absent_again(&name, why)?;
                    return self.call(jvm, m);
                }
                self.frame().again = true;
                let m = jvm.loading(&name, For::Class(caller));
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
        mut classes: Vec<Loading>,
        stage: Stage,
        answer: Answer,
    ) -> Result<(), Trouble> {
        let alone = classes.len() == 1;
        let l = classes.last_mut().expect("one to load");
        let stage = match stage {
            Stage::Open => match answer {
                Answer::Error(_) if l.place + 1 < PLACES.len() && !jvm.java_loads => {
                    l.place += 1;
                    Stage::Open
                }
                // Who asks for it by name is told so.
                Answer::Error(_) if alone && self.instruction(jvm) == Ins::ClassForName => {
                    self.pop();
                    self.slots.push(0);
                    self.frame().at += 1;
                    return Ok(());
                }
                Answer::Error(_) => {
                    self.frame().at += 1;
                    let m = jvm.not_there(&l.name);
                    return self.call(jvm, m);
                }
                a => Stage::Read(a.word()? as u32),
            },
            Stage::Read(fd) => {
                let mut file = ClassFile::read(&answer.bytes()?)?;
                if l.place > 0 {
                    file.not_the_jdks();
                }
                l.file = Some(Arc::new(file));
                Stage::Close(fd)
            }
            Stage::Close(_) => Stage::Define,
            Stage::Define => {
                let file = l.file.clone().expect("read");
                // A class comes after those above it. Another thread may have been quicker.
                let mut above = file.interfaces.iter().chain((!file.super_name.is_empty()).then_some(&file.super_name));
                match above.find(|n| !jvm.class_names.contains_key(n.as_str())) {
                    Some(n) => {
                        classes.push(Loading { name: n.clone(), place: 0, file: None });
                        Stage::Open
                    }
                    None => {
                        if let Err(e) = jvm.may_be_defined(&file) {
                            self.frame().at += 1;
                            return Err(e);
                        }
                        jvm.define(file)?;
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
        let how = match m.is_own {
            true => " intrinsic",
            false if jvm.compiled.contains_key(&f.method) => " compiled",
            false => "",
        };
        out += &format!("  {}{how}{line}: {ins}; locals {l:?}, operands {o:?}\n", m.name);
        end = base;
    }
    out
}
