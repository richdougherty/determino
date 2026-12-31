//! Which JDK runs, and what differs between them beneath the Java code. Which one it is follows from the JDK that is read
//! ([`crate::jvm::image::Jdk::version`]). What a native method does goes by its class, name and signature: one that only
//! one version has is simply there and never asked for by the other. Only where the same name means another thing does the
//! code ask for the version, and always here.
//!
//! [`DIFFERENCES`] is the list of what is known to differ, with what is done about it.

use crate::guest::MonitorRules;
use crate::jvm::flavour::Flavour;
use crate::quirks::Quirk;
use serde::{Deserialize, Serialize};

/// The first number of a JDK's version: 17, 21, 25.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub struct Version(pub u16);

/// The one that this was written for, and held against.
pub const FIRST: Version = Version(21);

impl std::fmt::Display for Version {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        self.0.fmt(f)
    }
}

impl Version {
    /// Of 18 to 20, and of what came before 17, nothing is known here.
    pub fn can_run(self) -> bool {
        self.is_earlier() || self >= FIRST
    }

    /// A `Thread` holds itself what 21's `FieldHolder` has, there are no virtual threads, and many native methods have
    /// other names.
    pub(crate) fn is_earlier(self) -> bool {
        self == Version(17)
    }

    /// From 22 to 25 the changes haven't been told apart: all count as 25's.
    pub(crate) fn is_later(self) -> bool {
        self > FIRST
    }

    pub(crate) fn no_ipv6(self) -> &'static str {
        if self.is_earlier() {
            "Protocol family unavailable"
        } else {
            "IPv6 protocol family unavailable"
        }
    }

    /// Of an access behind the end of a mapped file.
    pub(crate) fn fault(self) -> &'static str {
        if self.is_earlier() {
            "a fault occurred in a recent unsafe memory access operation in compiled Java code"
        } else {
            "a fault occurred in an unsafe memory access operation"
        }
    }

    /// `Class` holds its modifiers and its protection domain in fields. Here its methods still ask the JVM.
    pub(crate) fn fills_classes(self) -> bool {
        self.is_later()
    }

    /// Before `main`, if no thread has done it.
    pub(crate) fn starts_continuations(self) -> bool {
        self.is_later()
    }

    /// The frames of a walk are objects also where only their classes are asked for.
    pub(crate) fn frames_are_objects(self) -> bool {
        self.is_later()
    }

    /// A virtual thread is the owner of its monitors, whatever carries it. It keeps them when it yields, and leaves its
    /// carrier when it waits for one or on one.
    pub(crate) fn threads_own_monitors(self) -> bool {
        self.is_later()
    }

    /// Who lets a monitor go wakes one who waits for it. In 21 all that wait are threads of the machine: it makes no
    /// difference there which is woken, and any may be quicker, so there is no account of them.
    fn queues_for_monitors(self) -> bool {
        self.is_later()
    }

    /// `ReferenceQueue` has a subclass that is locked in another way than by a monitor, and so waits by a method of its own.
    pub(crate) fn may_lock_queues_by_conditions(self) -> bool {
        !self.is_later()
    }

    /// Where the class above ends with a reference, its own begin with those.
    pub(crate) fn joins_references(self) -> bool {
        self.is_later()
    }

    /// A call by an interface comes to the method that HotSpot makes for a class that its interfaces leave without one.
    /// 21 leaves that out of the class's table, and says itself that there is none.
    pub(crate) fn calls_what_stands_for_no_default(self) -> bool {
        self.is_later()
    }

    /// Of a class that isn't on the list of the sealed one above it.
    pub(crate) fn says_why_a_class_is_not_permitted(self) -> bool {
        self.is_later()
    }

    /// Where a class's initializer ran out of stack or memory, and what is to be kept of that can't be made for the same
    /// reason: 25 has an error ready to be the cause, 21 gives none.
    pub(crate) fn keeps_what_there_was_no_room_to_tell(self) -> bool {
        self.is_later()
    }

    /// The JDK's own finding of files on a class path has a second argument for the security manager, that 25 has no more.
    pub(crate) fn may_check_resources(self) -> bool {
        !self.is_later()
    }

    /// The first thread's is 1 in 21, and outside the count. In 25 it is 3, and the count goes on after it.
    pub(crate) fn next_thread_id(self) -> i64 {
        if self.is_later() {
            4
        } else {
            3
        }
    }
}

impl crate::jvm::Jvm {
    /// Where a Thread object says that it is interrupted, from its beginning.
    pub fn interrupted_at(&self) -> u64 {
        let class = &self.classes[self.class_names["java/lang/Thread"] as usize];
        class.fields.iter().find(|f| f.name == "interrupted").map_or(0, |f| f.at as u64)
    }

    /// What its monitors do of their own.
    pub fn rules(&self) -> MonitorRules {
        MonitorRules {
            wakes_too_late: self.flavour.can_wake_too_late(),
            queues: self.version.queues_for_monitors() && self.flavour == Flavour::HotSpot,
            virtual_apart: self.version.threads_own_monitors() && self.flavour == Flavour::OpenJ9,
            strands: self.quirks.contains(&Quirk::PlatformThreadStranded),
            notifies_in_two_steps: self.quirks.contains(&Quirk::InterruptTakesNotify),
            looks_at_the_time_first: self.flavour == Flavour::OpenJ9 || self.quirks.contains(&Quirk::WindowsParkUntil),
            interrupts_leave_no_permit: self.flavour == Flavour::OpenJ9,
        }
    }
}

/// How far a difference has been dealt with.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Done {
    /// Each version has its own.
    Yes,
    /// The later version runs with what 21 has, and a program may see that.
    As21,
    /// The later version stops there by name, or goes wrong.
    No,
}

pub struct Difference {
    pub what: &'static str,
    pub on_21: &'static str,
    pub on_25: &'static str,
    pub done: Done,
}

const fn row(done: Done, what: &'static str, on_21: &'static str, on_25: &'static str) -> Difference {
    Difference { what, on_21, on_25, done }
}

use Done::*;

/// From 21.0.13 to 25.0.5, in the order in which a program meets them.
pub const DIFFERENCES: &[Difference] = &[
    row(Yes, "SystemProps.Raw", "39 properties", "40: native.encoding and stdin.encoding are new. Here the numbers come from the class itself: vendors add some"),
    row(Yes, "java.vm.specification.version", "21", "25"),
    row(Yes, "thread ids", "main has 1", "main has 3"),
    row(Yes, "jdk.internal.vm.Continuation", "initialized when needed", "initialized before main"),
    row(
        Yes,
        "Class.isArray, isInterface, isPrimitive, getModifiers, getProtectionDomain",
        "native",
        "read fields that the JVM fills. Here the methods ask the JVM on both; the fields stay empty, which Unsafe would show",
    ),
    row(
        Yes,
        "order of fields in an object",
        "numbers, then references",
        "references first if the class above ends with one",
    ),
    row(Yes, "FileInputStream.isRegularFile0, UnixFileDispatcherImpl.available0, isOther0", "not there", "new"),
    row(Yes, "FileKey.init", "writes two fields", "writes an array"),
    row(Yes, "times and modes of files", "utimes0", "utimensat0, fchmodat0; nanoseconds"),
    row(Yes, "StackWalker's frames", "classes, or StackFrameInfo with a MemberName", "always objects; other flags, counts"),
    row(
        Yes,
        "a virtual thread that waits for a monitor, or in Object.wait",
        "keeps its carrier",
        "leaves it, unless it has a native frame or is pinned",
    ),
    row(Yes, "the owner of a monitor", "the thread that runs", "the virtual thread, if there is one"),
    row(Yes, "a continuation that yields with a monitor held", "is refused", "yields"),
    row(
        Yes,
        "who gets a monitor next, and whom notifyAll lets in first",
        "newcomers first, mostly. Here anyone may, in any order",
        "the first that came is woken, and nobody else until it has tried. Any that comes by may be quicker",
    ),
    row(
        Yes,
        "the cause that is given when an initializer met the end of the stack or of the heap",
        "none, if there was no room to make it",
        "then the error itself, without a trace",
    ),
    row(
        Yes,
        "a call by an interface, one of whose methods isn't abstract, if the class has no such method or two defaults",
        "AbstractMethodError from the call",
        "from a method of the class that HotSpot makes; for two defaults an IncompatibleClassChangeError",
    ),
    row(Yes, "a class that a sealed one doesn't permit: the message", "cannot inherit from sealed class", "says why"),
    row(Yes, "Object.wait(-1): the trace's first line", "Object.wait0", "Object.wait"),
    row(Yes, "ScopedMemoryAccess.closeScope0", "says whether no thread was inside", "throws in the thread that is inside"),
    row(Yes, "ThreadSnapshot.create", "not there", "new"),
    row(Yes, "VectorSupport.getCPUFeatures", "not there", "new"),
    row(Yes, "PhantomReference.clear0", "Reference's", "one of its own, that does the same"),
];

/// The list as a table.
pub fn shown() -> String {
    let mut out = String::new();
    for d in DIFFERENCES {
        let done = match d.done {
            Yes => "each has its own",
            As21 => "25 runs as 21",
            No => "not there for 25",
        };
        out += &format!("{}\n  21: {}\n  25: {}\n  here: {done}\n", d.what, d.on_21, d.on_25);
    }
    out
}
