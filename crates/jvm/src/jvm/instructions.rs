//! What methods are made of here: a class file's bytecodes, linked, and what native methods and compiled code have beside them.

use crate::jvm::classfile::Const;
use crate::jvm::collectors::Holds;
use crate::jvm::intrinsics::array_loops::Scan;
use crate::jvm::intrinsics::big_numbers::Number;
use crate::jvm::intrinsics::checksums::Sum;
use crate::jvm::intrinsics::ciphers::Cipher;
use crate::jvm::intrinsics::digests::Digest;
use crate::jvm::intrinsics::numbers::Calculation;
use crate::jvm::intrinsics::rows::Row;
use crate::jvm::intrinsics::string_parts::StringPart;
use crate::jvm::intrinsics::strings::SameText;
use crate::jvm::intrinsics::text_copies::Text;
use crate::jvm::native::sys::Sys;
use crate::jvm::*;
use crate::memory::hotspot::Stays;
use crate::memory::{reference_of, Order, Swaps, REFERENCE_SHIFT};
use determino_base::clock::{Clock, Deadline};
use determino_base::strict_math::Function;
use serde::{Deserialize, Serialize};

/// Which method a jump of `java.lang.invoke` goes to: the one it is given, or that of the object's class.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Tail {
    Static,
    Special,
    Virtual,
    Interface,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum If {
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

/// What the JDK's code was asked to link, for a class that then has it for good, or the error.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub enum Asked {
    /// The call by an `invokedynamic`, by the number of what names it.
    Site(u32),
    /// A class's constant.
    Constant(u32, u16),
}

/// What a Class object is asked for that its class file says.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum About {
    Interfaces,
    /// All that it has, as Android's runtime keeps them: each after those above it, and in the place behind it null, where
    /// the runtime has the methods.
    InterfaceTable,
    Declared,
    /// Their names alone.
    DeclaredNames,
    /// The names of all classes within a class that its file tells of, but its own.
    InnerNames,
    Declaring,
    /// It names this one as its member, and its loader has the same class by that name. Otherwise it throws.
    Holds(u32),
    Permitted,
    IsSealed,
    /// Their names alone.
    PermittedNames,
    Enclosing,
    SimpleName,
    Signature,
    Annotated,
    /// The annotations of the types that it is made of.
    Typed,
    IsRecord,
    /// The flag SUPER of a class that is in no other.
    Super,
    /// Where the fields of a class of values are.
    FieldMap,
    /// Its class file's version. Simple: without the minor one.
    Version,
    Flags,
    /// Whether it is the program's, not the JDK's.
    Program,
    /// The object of its loader, if that is the program's own.
    Loader,
    /// What it was defined with.
    Domain,
    /// Whether the options of the JVM switch its assertions on.
    Asserts,
    Hidden,
    /// Those of a record.
    Parts,
    /// The host of a nest and its members.
    Nest,
    HasInitializer,
    /// The Method or the Constructor whose code has the class in it, or null.
    EnclosingMember {
        constructor: bool,
    },
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Do {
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
pub enum Ty {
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
pub enum Narrow {
    Byte,
    Char,
    Short,
}

/// What a field or an element is: how long, and what a store does to the value.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Element {
    /// An int, or a float's bits.
    Int,
    /// A long, or a double's bits.
    Wide,
    /// The same at an address of its own, in one piece whatever the processor's width: as Java's opaque mode has it.
    Whole,
    /// Into a byte or a boolean array; into a byte field.
    Byte,
    /// A byte that has no sign: only where an intrinsic loads one.
    Unsigned,
    /// Into a boolean field.
    Truth,
    Char,
    Short,
    Reference,
    /// Whatever is there: in one slot, a long too.
    Any,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Now {
    Nanos,
    Millis,
    /// Nanoseconds since so many seconds after 1970.
    Since,
    /// Whether it is summer time, by the zone that the variable `TZ` spells out.
    Summer,
}

/// How a method of Java's says how long to wait.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Until {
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
    pub(super) fn operands(self) -> usize {
        if self == Until::Park {
            3
        } else {
            1
        }
    }

    /// The deadline, and whether it still has to be put onto the present; none is forever.
    pub(super) fn from(self, slots: &[i64], jvm: &Jvm) -> (Option<Deadline>, bool) {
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
            Until::Park if jvm.rules().looks_at_the_time_first && top(2) == 0 && top(1) != 0 && time <= 0 => {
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
    pub fn of(descriptor: &str) -> Element {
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

    pub fn size(self) -> u8 {
        match self {
            Element::Truth | Element::Byte | Element::Unsigned => 1,
            Element::Char | Element::Short => 2,
            Element::Int | Element::Reference => 4,
            Element::Wide | Element::Whole => 8,
            Element::Any => unreachable!("looked up before"),
        }
    }

    /// The number that these low bits are.
    #[inline]
    pub fn cut(self, v: i64) -> i64 {
        match self {
            Element::Int => v as i32 as i64,
            Element::Reference => v as u32 as i64,
            Element::Truth => v & 1,
            Element::Byte => v as i8 as i64,
            Element::Unsigned => v as u8 as i64,
            Element::Char => v as u16 as i64,
            Element::Short => v as i16 as i64,
            _ => v,
        }
    }

    /// The value that memory has as these bits: of a reference the address, which is kept shifted ([`REFERENCE_SHIFT`]).
    #[inline]
    pub fn loaded(self, bits: i64) -> i64 {
        match self {
            Element::Reference => reference_of(bits),
            _ => self.cut(bits),
        }
    }

    /// What memory has for this value.
    #[inline]
    pub fn stored(self, v: i64) -> i64 {
        match self {
            Element::Reference => ((v as u64) >> REFERENCE_SHIFT) as i64,
            _ => self.cut(v),
        }
    }
}

/// What a library asks a class file for by a constant's number.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum PoolKind {
    Text,
    Int,
    Float,
    Long,
    Double,
}

impl PoolKind {
    pub(crate) fn is(self, constant: &Const) -> bool {
        match constant {
            Const::Utf8(_) => self == Self::Text,
            Const::Int(_) => self == Self::Int,
            Const::Float(_) => self == Self::Float,
            Const::Long(_) => self == Self::Long,
            Const::Double(_) => self == Self::Double,
            _ => false,
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Ins {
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
    /// A function of `StrictMath`, of one double or two.
    Exact(Function),
    /// What one of HotSpot's intrinsics calculates; or if asked, whether the JDK's Java code throws for these.
    Calculate(Calculation, bool),
    /// The high half of a long as an int, and a long made of two halves. No code has them: see [`Halves`].
    High,
    Join,
    /// Of a value that is stored in parts of this kind, the one with this number, the lowest first; and a value of the first kind
    /// made of all its parts. No code has them either.
    Split(Element, u8),
    Together(Element, Element),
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
    /// Of two references, whether both are the same.
    IsSame,
    /// Of two references, whether there are objects of one value class at both: then what they hold says if they are the same.
    AreOfValues,
    Call(u32),
    /// The selector, and the slots of the arguments with the object.
    CallVirtual(u32, u32),
    /// The same by an interface, the last of these.
    CallInterface(u32, u32, u32),
    /// The object isn't null, and the method is known.
    CallDirect(u32),
    /// The same from an interface's own code, which is the last of these: the object must be of that interface too.
    CallDirectIn(u32, u32),
    Return,
    ReturnValue,
    /// Of a method that gives back less than an int.
    ReturnCut(Element),
    ReturnWide,
    Throw,
    /// What it names isn't found yet: that is done first, step by step, and then this becomes another instruction.
    Find(u32),
    /// Calls the method, with this object after the arguments if it isn't 0.
    Linked(u32, i64),
    /// The same, on a handle that mustn't be null.
    LinkedOn(u32, i64),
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
    Zip(crate::jvm::native::zip::Zip),
    /// Of Android's Strings.
    Letters(crate::jvm::android::Letters),
    Charsets(crate::jvm::native::charsets::Charsets),
    /// The DEX files that a program's loaders have open.
    Dexes(crate::jvm::android::dex_files::DexFiles),
    /// What Android's library has for debuggers.
    Debugs(crate::jvm::native::art::debug::Debugs),
    /// The zip files that its `ZipFile` has open.
    ZipFiles(crate::jvm::native::zip_files::Files),
    /// What Android's C library answers without the kernel.
    Bionic(crate::jvm::native::art::bionic::Bionic),
    /// Stops with this text.
    Unmodelled(u32),
    /// A class and a member's place in it: what Android's reflection asks of it.
    AndroidTells(crate::jvm::native::art::Tell),
    /// A step with a regular expression on Android.
    Regex(crate::jvm::native::art::regex::Regex),
    /// One with a parser of XML on Android.
    Expat(crate::jvm::native::art::expat::Expat),
    /// Of a VarHandle on Android what it is: the method for this call of it, whose name is a text.
    ByHandle(u32),
    /// Of a MethodHandle on Android what it is: the method for a call of it.
    ByMethodHandle(crate::jvm::native::art::method_handles::Calls),
    /// Of a MethodType's two fields: the number of these classes.
    ShapeOf,
    /// Of a handle's kind and target: the objects that reflection has for all of that class's, and which one it is.
    MemberOfHandle,
    /// What BoringSSL does with digests and large numbers, on Android.
    Crypto(crate::jvm::native::art::crypto::Crypto),
    /// What ICU says of the character there, on Android.
    Letter(crate::jvm::native::art::letters::Letter),
    /// A step in the making of a proxy's class on Android.
    Proxies(crate::jvm::native::art::proxies::Proxies),
    /// The same: what is wanted of it is done, with what lies under these two.
    Wanted(crate::jvm::native::art::members::Wants),
    Objects(crate::jvm::native::art::members::Refuses),
    Digest(Digest),
    Cipher(Cipher),
    Number(Number),
    Row(Row),
    /// The method, on its arguments and with these arrays as rows: see `intrinsics::arithmetic`.
    RunsAlone(u32),
    Sum(Sum),
    Scan(Scan),
    SameText(SameText),
    /// With the method in whose place it is.
    StringPart(StringPart, u32),
    /// The method whose place this code has takes over from its beginning, by the JDK's Java code.
    InJava(u32),
    Text(Text),
    /// Of a stream of zlib's: what is wrong with its data.
    ZipMessage,
    /// The same for a Field (true), Method or Constructor object's class, slot and modifiers.
    MemberOfSlot(bool),
    /// The class's name or null, loader, class of the nest, an array of bytes, from where and how many, flags: loads a class of them.
    Define,
    /// About Java agents.
    Agents(crate::jvm::agents::About),
    /// Leaves the Class object of what was defined.
    Defined,
    /// A new array of these bytes.
    NewBytes(u32),
    /// Of a Class object and a number: the constant of its class file, which has to be of this kind.
    ConstantAt(PoolKind),
    /// An object of this class with so many captured slots.
    Lambda(u32, u32),
    Captured,
    /// 1: this thread is to initialize the class; 0: somebody has.
    InitBegins(u32),
    /// Initializes that class if it needs it.
    InitThat(u32),
    /// A class of a program is looked at before it is used: see `verify`.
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
    /// their monitors and with their locks: see [`Report::Some`](crate::guest::calls::Report::Some). Then [`Ins::NextTold`] has the words.
    Report,
    /// Of such an object, and the object of a thread: see [`Report::Snapshot`](crate::guest::calls::Report::Snapshot).
    Snapshot,
    /// Of such an object, and whether locks count as well: see [`Report::Circles`](crate::guest::calls::Report::Circles).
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
    /// What the program has set one of its options to, by the option's place among `native::beans::SETTABLE`, or 0. As
    /// long as a long, whatever it is.
    Setting(u32),
    IsSet(u32),
    /// From now on it is this.
    Sets(u32),
    /// Each time so far is forgotten, also of who waits now.
    ForgetsTimes,
    /// The most threads at one time.
    Peak,
    /// From now on it is this.
    SetPeak,
    /// How many files and sockets are open.
    OpenNumbers,
    /// How many may be.
    MostOpen,
    /// A thread's number: how long it has run, or how many bytes it has made.
    Spent {
        bytes: bool,
    },
    /// The same, of a Thread, a session that is being closed, and an error or null: see [`Request::LookInside`](crate::guest::Request::LookInside).
    LookInside,
    /// Of a Thread and an error: the thread is to throw that. Whether it lives. See `jvm/stops.rs`.
    ThrowInto,
    /// A Thread stands still from now on, or may go on.
    Suspend(bool),
    /// Of a call site whose target was set: compiled code that took the old one for a constant is thrown away. Whether
    /// there was any.
    Outdates,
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
    /// The class of the method that called the one that asks, for 0; of who called that one, for 1; and so on.
    CallerAt,
    /// The classes of the methods on the stack, the innermost first, as an array: what a SecurityManager asks.
    ClassContext,
    /// Whose code is on the stack, as an AccessControlContext or null: what HotSpot's `AccessController` asks.
    AccessContext,
    /// The same for OpenJ9's: of the context that the thread was given; how many frames are left out, and whether a
    /// combiner asks.
    AccessSnapshot(u32, bool),
    /// The domain of the method that called, so many frames further out.
    CallersDomain(u32),
    /// Leaves the domain that all classes of the class path have: null if nobody asked yet.
    ClassPathsDomain,
    SetClassPathsDomain,
    /// How many frames an exception's trace has.
    TraceLength,
    /// What only OpenJ9's class library asks. See `jvm/native/semeru.rs`.
    Semeru(crate::jvm::native::semeru::Asks),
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
    Sees(u32, bool),
    LoaderNumber,
    /// Writes down where the exception is made, and says how many calls deep.
    Trace,
    /// Eight bytes outside every object: their address.
    RawWord,
    /// How many bytes: an address outside the heap.
    Allocate,
    Free,
    /// An address outside the heap and how many bytes that block is to have: how many it had, and whether it has them now
    /// where it is.
    Resize,
    /// Object and offset, how many, a byte: stores it in all of them.
    StoreBytes,
    Sys(Sys),
    Superclass,
    StaticBase,
    /// The Field objects of a class, or of its public ones alone.
    FieldsOf,
    /// OpenJ9's: those of the public fields that a class has or inherits. Or, for a class and a name, the first of that
    /// name, or null.
    InheritedFields {
        named: bool,
    },
    /// The Method objects of a class, or its Constructor objects.
    MethodsOf(bool),
    /// OpenJ9's: those of the public methods that a class has by its interfaces alone, each once.
    MethodsOfInterfaces,
    /// A class, a name, and the types of parameters, both Strings that are interned: the Method objects of that class with them.
    MethodsNamed,
    /// An object, an array of arguments, a class and the number of one of its methods: calls it as reflection does.
    Invoker,
    /// From the last two: does it ask who calls it?
    IsSensitive,
    /// A class, and the slot and the modifiers of one of its members: what the class file says of that.
    AboutMember(crate::jvm::native::reflect::Told),
    /// The name of a library's file: the same if it is one of the JDK's, which are built in here, or else null.
    BuiltIn,
    /// A native method of the program's: a script does it, if the program has loaded a library that the script plays. If
    /// not, no library has it.
    Native,
    /// Of `java.lang.foreign`.
    Foreign(crate::jvm::native::foreign::Foreign),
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
    /// Which of the sizes of an array of arrays it is.
    CheckSize(u16),
    Holds,
    /// A collection. See `jvm/collect.rs`.
    Collect,
    /// Whether this is the first.
    CollectorBegins,
    /// Takes a FileDescriptor down that is open.
    NoteFile,
    /// The next of those, which goes from the list, or null.
    NotedFile,
    /// Goes back, unless the object in the first local has a finalizer.
    UnlessFinalized,
    /// The lock of the list of cleared references: takes it, or lets it go.
    ListLock(bool),
    /// Waits for the other threads that aren't daemons to be gone.
    Last,
    /// An array and this exception: the method that fills in the elements of its trace.
    TraceElements,
    /// An array, a place in it and an exception: the method that fills in the element of the frame at that place, and
    /// leaves 1; or 0 and nothing else, if the trace has no such frame.
    TraceElement,
    /// A place in an array, how many are wanted, whether only classes are, the array, a kept trace and a place in it,
    /// Android's: the method that tells `StackWalker` the trace's frames from there on, and answers the place in the
    /// array after the last.
    WalkedFrames,
    /// An array, a place in it, whether only classes are wanted, a kept trace and a place in it: the method that puts
    /// that frame there, and leaves 1; or 0 and nothing else, if the trace has no such frame.
    WalkedFrame,
    /// A String, its bytes and its coder: leaves the one String of that text.
    Intern,
    /// The same, for a native method that only reads the text: leaves a number for it, below zero, and the program's String
    /// doesn't become the one of its text. See `Jvm::literal`.
    Heard,
    /// Of a name: null if there is none.
    ClassForName,
    /// Of an array's name: where the class of what it holds in the end begins in it; 0 if that isn't one of objects.
    /// On a Semeru library: -1 of what can't be a class's name.
    ElementFrom,
    Modifiers,
    /// All of an enum's constants; null of another class.
    EnumConstants,
    InitClass,
    /// Its arguments, and a Class object: its main method.
    CallMain,
    Main(crate::jvm::mains::MainOf),
    /// Whether nobody is through with initializing this class yet.
    NeedsInit,
    /// Three arguments of a copy from one array to another. 1: it has to begin at the end.
    CopyChecks,
    /// The next element that `arraycopy` goes to: 1 up or 1 down from where local 5 says, for a load and a store at this place.
    /// Past the last nothing is left to do.
    CopyNext(i16, u32),
    /// `arraycopy` as the processors' vector instructions do it, as long as they fit, 1 up or 1 down: see [`Vector`]. Then it
    /// goes on behind, with [`Ins::CopyNext`] for the rest.
    CopyVector(i16),
    /// Whether that is how it is done.
    CopiesByVector,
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
    /// Of a class: how many of it a vector has.
    Lanes,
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
    /// Loads so many elements of an array, from this one on, in no fixed order, or stores them. Only compiled code has them:
    /// see [`Vector`].
    GetVector(Element, u8),
    PutVector(Element, u8),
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
    LinkFails(Option<Asked>),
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
    /// The same where the JVM itself has the list: gives them all, and how many.
    TakeFreed,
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
    /// The bytes that a part of the heap has, the most that it had, and those that a collection left; and the most is
    /// from now on what there is.
    Part(Holds),
    MostOfPart(Holds),
    Left(Holds),
    MostAnew(Holds),
    /// About what the JVM tells the program of its collections.
    Notice(crate::jvm::collectors::Told),
    /// How many collections there were.
    Collections,
    /// How many classes were loaded, or, if so, of those how many a collection has let go of; and how many threads began.
    ClassesLoaded(bool),
    ThreadsBegun,
    /// How many processors the machine has now.
    Processors,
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
    /// The end of a method.
    #[inline]
    pub(crate) fn returns(self) -> bool {
        matches!(self, Ins::Return | Ins::ReturnValue | Ins::ReturnCut(_) | Ins::ReturnWide)
    }

    /// One of those that never ask anything of the machine, whatever their operands are: for them [`Thread::machine`] gives
    /// [`Request::Own`]. Not all of them, but the most frequent.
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
                | Ins::IsSame
                | Ins::AreOfValues
                | Ins::Call(_)
                | Ins::CallVirtual(..)
                | Ins::CallInterface(..)
                | Ins::CallDirect(_)
                | Ins::CallDirectIn(..)
                | Ins::Digest(_)
                | Ins::Cipher(_)
                | Ins::Number(_)
        )
    }
}

/// What compiled code looks at before it goes on, of the operands on top.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub enum Check {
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
    /// Null, or an object that can have a monitor: none of a value class.
    HasIdentity,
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
pub struct Swapping {
    /// It leaves what was there; if not, whether it did it.
    pub tells: bool,
    pub order: Swaps,
    pub weak: bool,
}

impl Swapping {
    /// `compareAndSet`.
    pub const DID: Swapping = Swapping { tells: false, order: Swaps::Volatile, weak: false };
}
