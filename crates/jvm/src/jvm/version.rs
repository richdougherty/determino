//! Which JDK runs, and what differs between them beneath the Java code. Which one it is follows from the JDK that is read
//! ([`crate::jvm::image::Jdk::version`]). What a native method does goes by its class, name and signature: one that only
//! one version has is simply there and never asked for by the other. Only where the same name means another thing does the
//! code ask for the version, and always here.
//!
//! [`EARLIER`], [`DIFFERENCES`] and [`NEXT`] list what is known to differ, with what is done about it.

use crate::guest::MonitorRules;
use crate::jvm::arithmetic::Nans;
use crate::jvm::flavour::Flavour;
use crate::jvm::native::{newer, older};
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

/// What a version does in a way of its own. Each of `RELEASES` is written as the one before it with its changes, so
/// that a new version is one more of these, and no other code asks for a number.
pub struct Release {
    from: u16,
    /// A `Thread` holds itself what later versions have in its `FieldHolder`, and takes its priority from its maker.
    pub(crate) threads_hold_their_state: bool,
    /// The remainder of floating numbers is the C library's.
    pub(crate) asks_the_library_for_remainders: bool,
    /// `UseBiasedLocking` and `UseHeavyMonitors` are options.
    pub(crate) can_bias_monitors: bool,
    /// `Thread.stop`, `suspend` and `resume` do what they say. One that is stopped before it starts never runs.
    pub(crate) can_stop_threads: bool,
    /// `Thread.sleep` is native itself, and takes milliseconds.
    pub(crate) sleeps_in_milliseconds: bool,
    /// The mathematics of `StrictMath` are native.
    pub(crate) computes_strictly_outside_java: bool,
    /// What a native method, by its class and its name with its types, is called in the version that `native/` is written
    /// for, if it is another name.
    pub(crate) names: fn(&str, &str) -> Option<(String, String)>,
    /// The same for a method that the JVM may have code of its own for: the class and the name in one.
    pub(crate) intrinsics: fn(&str) -> Option<String>,
    /// The JDK's code that links a call site or a constant is told its number too.
    pub(crate) numbers_what_it_links: bool,
    /// `StackTraceElement.initStackTraceElements` takes the exception, and not its trace with the length of that.
    pub(crate) fills_traces_from_the_exception: bool,
    /// A `DirectByteBuffer` that native code makes has an `int` for its length.
    pub(crate) has_short_buffers: bool,
    /// The words on what was null are in the older of OpenJ9's two forms.
    pub(crate) tells_nulls_as_before: bool,
    /// Of a field that isn't there the message has its name and no more.
    pub(crate) names_only_the_field: bool,
    /// An error of a connection has no more words than the system's.
    pub(crate) tells_only_the_systems_error: bool,
    /// Of a program that can't start: `error=2, No such file or directory`.
    pub(crate) tells_a_failed_start_in_short: bool,
    /// `Math.abs` of a `double` or a `float` compares with zero, so that a NaN keeps its sign; else it clears the bit.
    pub(crate) compares_for_abs: bool,
    /// Reflection says how many arguments there were, and how many there should be.
    pub(crate) counts_wrong_arguments: bool,
    /// An agent's `Instrumentation` is told whether the agent came late, and the JVM warns of one that does.
    pub(crate) tells_of_late_agents: bool,
    /// `java -showversion` leaves a line empty after it.
    pub(crate) has_println_of_version: bool,
    pub(crate) no_ipv6: &'static str,
    /// Of an access behind the end of a mapped file.
    pub(crate) fault: &'static str,
    /// G1 has a manager of its own for its concurrent work.
    pub(crate) has_a_concurrent_manager: bool,
    /// `main` may have other forms if previews are enabled.
    pub(crate) previews_other_mains: bool,

    /// `main` may have other forms.
    pub(crate) has_other_mains: bool,
    /// `Class` holds its modifiers and its protection domain in fields. Here its methods still ask the JVM.
    pub(crate) fills_classes: bool,
    /// Before `main`, if no thread has done it.
    pub(crate) starts_continuations: bool,
    /// The class of the compiler's that runs a source file.
    pub(crate) source_launcher: &'static str,
    /// The frames of a walk are objects also where only their classes are asked for.
    pub(crate) frames_are_objects: bool,
    /// A virtual thread is the owner of its monitors, whatever carries it. It keeps them when it yields, and leaves its
    /// carrier when it waits for one or on one.
    pub(crate) threads_own_monitors: bool,
    /// Who lets a monitor go wakes one who waits for it. In 21 all that wait are threads of the machine: it makes no
    /// difference there which is woken, and any may be quicker, so there is no account of them.
    queues_for_monitors: bool,
    /// The version of its management interface, as `RuntimeMXBean` tells it.
    pub(crate) management: &'static str,
    /// `ReferenceQueue` has a subclass that is locked in another way than by a monitor, and so waits by a method of its own.
    pub(crate) may_lock_queues_by_conditions: bool,
    /// Where the class above ends with a reference, its own begin with those.
    pub(crate) joins_references: bool,
    /// A call by an interface comes to the method that HotSpot makes for a class that its interfaces leave without one.
    /// 21 leaves that out of the class's table, and says itself that there is none.
    pub(crate) calls_what_stands_for_no_default: bool,
    /// Of a class that isn't on the list of the sealed one above it.
    pub(crate) says_why_a_class_is_not_permitted: bool,
    /// Where a class's initializer ran out of stack or memory, and what is to be kept of that can't be made for the same
    /// reason: 25 has an error ready to be the cause, 21 gives none.
    pub(crate) keeps_what_there_was_no_room_to_tell: bool,
    /// There is a security manager: the JDK's own finding of files on a class path has an argument for it, and it asks the
    /// JVM for the classes that call.
    pub(crate) has_a_security_manager: bool,
    /// A process that has ended is asked for its status before it is said to be alive.
    pub(crate) asks_whether_a_process_runs: bool,
    /// The number of the first thread after `main`. That one has 1 in 21, outside the count; in 25 it has 3, and the count
    /// goes on after it.
    pub(crate) next_thread_id: i64,
    /// ZGC has generations without being asked for them.
    pub(crate) zgc_always_has_generations: bool,
    /// The memory pools and managers are in the order of 25, and its young collector has a count from the start.
    pub(crate) lists_pools_anew: bool,
    /// OpenJ9 adds a field to the JDK's sessions of memory.
    pub(crate) links_memory_sessions: bool,

    /// `--illegal-native-access` is an option.
    pub(crate) has_illegal_native_access: bool,
    /// HotSpot writes about its cache of loaded and linked classes under the tag `aot`.
    pub(crate) logs_aot: bool,
    /// The command `java` takes `--finalization VALUE` in two words as well.
    pub(crate) takes_finalization_in_two_words: bool,
    /// `--illegal-final-field-mutation` and `--enable-final-field-mutation` are options.
    pub(crate) has_final_mutation_options: bool,
    /// OpenJ9's interpreter leaves a monitor that is kept for the thread by a compare-and-swap.
    pub leaves_kept_monitors_by_a_swap: bool,

    /// HotSpot looks at a thread's own list of what it holds before it touches a monitor's word.
    pub lists_held_monitors: bool,
    /// HotSpot copies large arrays with AVX-512 past the caches.
    pub(crate) streams_large_copies: bool,
    /// `FullGCHeapDumpLimit` is an option.
    pub(crate) limits_heap_dumps: bool,
    /// Whether a field can never be set is one of the flags that a `Field` is made with.
    pub(crate) fields_have_flags: bool,
    /// A `ConstantPool` has the class that it is of in a field that Java doesn't see.
    pub(crate) hides_a_pools_class: bool,
    /// The methods for a string's bytes that the JVM may have code of its own for are called with what was checked.
    pub(crate) checks_texts_first: bool,
    /// The JVM's search for a string in another is asked for one that is empty, or longer than what it is looked for in.
    pub(crate) searches_for_empty_texts: bool,
    /// A field can go into the gap between the padding before `@Contended` fields and the first of them.
    pub(crate) fills_behind_padding: bool,
    /// Unsafe tells of no first element and no scale for an array of arrays.
    pub(crate) refuses_arrays_of_arrays: bool,
    /// `UseCompactObjectHeaders` is an option, and then whether it is on.
    pub(crate) compact_headers: Option<bool>,
    /// G1 has no usual share of the heap that it keeps free, as the parallel collector has none.
    pub(crate) g1_sizes_its_heap_by_time: bool,
    /// `SoftMaxHeapSize` is as much as the heap can have, unless somebody says another. Else it is 0.
    pub(crate) soft_limit_is_the_heaps: bool,
    /// Of a reference stored into an array that is null the message says too that it may be one that holds no null.
    pub(crate) speaks_of_null_free_arrays: bool,
    /// `ZGCIntensity` is an option.
    pub(crate) has_an_intensity_of_zgc: bool,
    /// `UseCompressedClassPointers` is an option. Without it such pointers are always short.
    pub(crate) may_have_long_class_pointers: bool,
    /// `--enable-preview` gives value classes, those of the JDK too: `==` compares what they hold.
    pub(crate) has_value_classes: bool,
    /// The class of a lambda has a number of its own in its name: `Main$$Lambda$3/0x...`.
    pub(crate) numbers_lambdas: bool,
    /// The JVM starts the threads for references and finalizers by a method; before, their classes do when they are made ready.
    pub(crate) starts_reference_threads: bool,
    /// Where the value of UseCompressedClassPointers is said to come from.
    pub(crate) class_pointers_from: &'static str,
    /// How many of the OutOfMemoryErrors that are kept ready go for each that is thrown.
    pub(crate) errors_for_one: u8,
    /// A thread has bindings of scoped values.
    pub(crate) has_scoped_values: bool,
    /// HotSpot has words for a call of a VarHandle's methods by reflection.
    pub(crate) refuses_var_handles_by_reflection: bool,
    /// HotSpot says of a wrong name of a class in a field's descriptor that it is that.
    pub(crate) tells_of_class_in_descriptor: bool,
    /// In a class file, a descriptor beside `<init>` or `<clinit>` has to return nothing, wherever that is.
    pub(crate) initializers_return_nothing: bool,
    /// OpenJ9 looks at a name with a type that no other constant has, too.
    pub(crate) looks_at_all_names: bool,
    /// A snapshot of a thread leaves out the monitor that it has let go of to wait.
    pub snapshots_leave_out_released: bool,
    /// A snapshot of a thread has its time on the processors, and its trace is as the JVM made it.
    pub(crate) snapshots_have_times: bool,
    /// `--finalization` is an option.
    pub(crate) has_finalization_option: bool,
    /// A class file that is too new for HotSpot is refused with the version of Java that runs.
    pub(crate) says_which_java_is_too_old: bool,
    /// Which of the calls about files that not all of the POSIX systems have the JDK's native code finds on Linux, by its bits.
    pub(crate) file_calls: i64,
    /// Semeru's class library of this version is known here.
    pub knows_semerus: bool,
}

const JDK_17: Release = Release {
    from: 17,
    threads_hold_their_state: true,
    asks_the_library_for_remainders: true,
    can_bias_monitors: true,
    can_stop_threads: true,
    sleeps_in_milliseconds: true,
    computes_strictly_outside_java: true,
    names: older::name_in_21,
    intrinsics: |_| None,
    numbers_what_it_links: true,
    fills_traces_from_the_exception: true,
    has_short_buffers: true,
    tells_nulls_as_before: true,
    names_only_the_field: true,
    tells_only_the_systems_error: true,
    tells_a_failed_start_in_short: true,
    compares_for_abs: true,
    counts_wrong_arguments: false,
    tells_of_late_agents: false,
    has_println_of_version: true,
    no_ipv6: "Protocol family unavailable",
    fault: "a fault occurred in a recent unsafe memory access operation in compiled Java code",
    has_a_concurrent_manager: false,
    previews_other_mains: false,
    has_other_mains: false,
    fills_classes: false,
    starts_continuations: false,
    source_launcher: "Main",
    frames_are_objects: false,
    threads_own_monitors: false,
    queues_for_monitors: false,
    management: "3.0",
    may_lock_queues_by_conditions: true,
    joins_references: false,
    calls_what_stands_for_no_default: false,
    says_why_a_class_is_not_permitted: false,
    keeps_what_there_was_no_room_to_tell: false,
    has_a_security_manager: true,
    asks_whether_a_process_runs: true,
    next_thread_id: 3,
    zgc_always_has_generations: false,
    lists_pools_anew: false,
    links_memory_sessions: false,
    has_illegal_native_access: false,
    logs_aot: false,
    takes_finalization_in_two_words: false,
    has_final_mutation_options: false,
    leaves_kept_monitors_by_a_swap: false,
    lists_held_monitors: false,
    streams_large_copies: false,
    limits_heap_dumps: false,
    fields_have_flags: false,
    hides_a_pools_class: false,
    checks_texts_first: false,
    searches_for_empty_texts: false,
    fills_behind_padding: false,
    refuses_arrays_of_arrays: false,
    compact_headers: None,
    g1_sizes_its_heap_by_time: false,
    soft_limit_is_the_heaps: true,
    speaks_of_null_free_arrays: false,
    has_an_intensity_of_zgc: false,
    may_have_long_class_pointers: true,
    has_value_classes: false,
    numbers_lambdas: true,
    starts_reference_threads: false,
    class_pointers_from: "ERGONOMIC",
    // It compares what is thrown with two others, each taken from those.
    errors_for_one: 3,
    has_scoped_values: false,
    refuses_var_handles_by_reflection: false,
    tells_of_class_in_descriptor: true,
    initializers_return_nothing: true,
    looks_at_all_names: false,
    has_finalization_option: false,
    says_which_java_is_too_old: false,
    snapshots_have_times: false,
    snapshots_leave_out_released: false,
    file_calls: 62,
    knows_semerus: true,
};

const JDK_21: Release = Release {
    from: 21,
    numbers_lambdas: false,
    starts_reference_threads: true,
    class_pointers_from: "DEFAULT",
    errors_for_one: 1,
    has_scoped_values: true,
    has_finalization_option: true,
    initializers_return_nothing: false,
    threads_hold_their_state: false,
    asks_the_library_for_remainders: false,
    can_bias_monitors: false,
    can_stop_threads: false,
    sleeps_in_milliseconds: false,
    computes_strictly_outside_java: false,
    names: |_, _| None,
    numbers_what_it_links: false,
    fills_traces_from_the_exception: false,
    has_short_buffers: false,
    tells_nulls_as_before: false,
    names_only_the_field: false,
    tells_only_the_systems_error: false,
    tells_a_failed_start_in_short: false,
    compares_for_abs: false,
    counts_wrong_arguments: true,
    tells_of_late_agents: true,
    has_println_of_version: false,
    no_ipv6: "IPv6 protocol family unavailable",
    fault: "a fault occurred in an unsafe memory access operation",
    has_a_concurrent_manager: true,
    previews_other_mains: true,
    management: "4.0",
    ..JDK_17
};

/// From 22 to 25 most changes haven't been told apart: all of these count as 25's.
const JDK_22: Release = Release {
    from: 22,
    refuses_var_handles_by_reflection: true,
    has_other_mains: true,
    fills_classes: true,
    starts_continuations: true,
    source_launcher: "SourceLauncher",
    frames_are_objects: true,
    threads_own_monitors: true,
    queues_for_monitors: true,
    may_lock_queues_by_conditions: false,
    joins_references: true,
    calls_what_stands_for_no_default: true,
    says_why_a_class_is_not_permitted: true,
    keeps_what_there_was_no_room_to_tell: true,
    has_a_security_manager: false,
    asks_whether_a_process_runs: false,
    next_thread_id: 4,
    zgc_always_has_generations: true,
    lists_pools_anew: true,
    links_memory_sessions: true,
    knows_semerus: false,
    ..JDK_21
};

const JDK_24: Release = Release {
    from: 24,
    has_illegal_native_access: true,
    logs_aot: true,
    leaves_kept_monitors_by_a_swap: true,
    ..JDK_22
};

const JDK_25: Release = Release {
    from: 25,
    looks_at_all_names: true,
    file_calls: 10,
    lists_held_monitors: true,
    streams_large_copies: true,
    limits_heap_dumps: true,
    compact_headers: Some(false),
    knows_semerus: true,
    ..JDK_24
};

/// Held against a build of 28, and for that one. What changed on the way isn't told apart.
const JDK_26: Release = Release {
    from: 26,
    management: "5.0",
    says_which_java_is_too_old: true,
    tells_of_class_in_descriptor: false,
    names: newer::name_in_25,
    intrinsics: newer::intrinsic_in_25,
    has_value_classes: true,
    takes_finalization_in_two_words: true,
    has_final_mutation_options: true,
    has_an_intensity_of_zgc: true,
    may_have_long_class_pointers: false,
    speaks_of_null_free_arrays: true,
    fills_behind_padding: true,
    refuses_arrays_of_arrays: true,
    compact_headers: Some(true),
    g1_sizes_its_heap_by_time: true,
    soft_limit_is_the_heaps: false,
    searches_for_empty_texts: true,
    checks_texts_first: true,
    hides_a_pools_class: true,
    fields_have_flags: true,
    snapshots_have_times: true,
    snapshots_leave_out_released: true,
    knows_semerus: false,
    ..JDK_25
};

/// Each holds until the next.
static RELEASES: [Release; 6] = [JDK_17, JDK_21, JDK_22, JDK_24, JDK_25, JDK_26];

impl Version {
    /// What Android's class library is taken for, which isn't of any one version: see `Flavour::Art`.
    pub(crate) const ANDROIDS: Version = Version(17);

    /// The version of the class files that its javac makes, and the newest that it reads.
    pub(crate) fn class_files(self) -> u16 {
        self.0 + 44
    }

    /// Of 18 to 20, and of what came before 17, nothing is known here.
    pub fn can_run(self) -> bool {
        self == Version(17) || self >= FIRST
    }
}

/// A version answers as its release.
impl std::ops::Deref for Version {
    type Target = Release;

    fn deref(&self) -> &Release {
        RELEASES.iter().rev().find(|r| r.from <= self.0).unwrap_or(&RELEASES[0])
    }
}

impl crate::jvm::Jvm {
    /// Where a Thread object says that it is interrupted, from its beginning.
    pub fn interrupted_at(&self) -> u64 {
        let class = &self.classes[self.class_names["java/lang/Thread"] as usize];
        class.fields.iter().find(|f| f.name == "interrupted").map_or(0, |f| f.at as u64)
    }

    pub fn nans(&self) -> Nans {
        match self.flavour {
            Flavour::OpenJ9 => Nans::OpenJ9,
            Flavour::Art => Nans::Art,
            Flavour::HotSpot if self.version.asks_the_library_for_remainders => Nans::LibrarysRemainder,
            Flavour::HotSpot => Nans::Remainder,
        }
    }

    /// What its monitors do of their own.
    pub fn rules(&self) -> MonitorRules {
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let is_hotspot = match self.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        MonitorRules {
            wakes_too_late: self.flavour.can_wake_too_late,
            queues: self.version.queues_for_monitors && is_hotspot,
            virtual_apart: self.version.threads_own_monitors && is_openj9,
            strands: self.quirks.contains(&Quirk::PlatformThreadStranded),
            notifies_in_two_steps: self.quirks.contains(&Quirk::InterruptTakesNotify),
            looks_at_the_time_first: is_openj9 || self.quirks.contains(&Quirk::WindowsParkUntil),
            interrupts_leave_no_permit: is_openj9,
            wakes_when_let_go: self.flavour == Flavour::Art,
            stops_interrupt: is_hotspot,
        }
    }
}

/// How far a difference has been dealt with.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Done {
    /// Each version has its own.
    Yes,
    /// The later version runs with what the earlier has, and a program may see that.
    AsBefore,
    /// The later version stops there by name, or goes wrong.
    No,
}

pub struct Difference {
    pub what: &'static str,
    /// What the earlier version does, and the later.
    pub before: &'static str,
    pub after: &'static str,
    pub done: Done,
}

const fn row(done: Done, what: &'static str, before: &'static str, after: &'static str) -> Difference {
    Difference { what, before, after, done }
}

use Done::*;

/// From 17.0.21 to 21.0.13. What orders loads and stores is the same in both for the interpreter, C1 and C2 on x86-64,
/// AArch64, 32-bit ARM, POWER and s390x, and so are monitors, the headers of objects and the barriers of the collectors.
pub const EARLIER: &[Difference] = &[
    row(Yes, "a Thread's group, priority and status", "fields of its own", "in its FieldHolder"),
    row(Yes, "Thread.sleep", "native, in milliseconds", "in Java, in nanoseconds"),
    row(Yes, "virtual threads", "not there", "new"),
    row(Yes, "StrictMath", "native code", "Java code"),
    row(Yes, "reflection after 15 calls", "a class made for the method", "method handles from the first call"),
    row(Yes, "the class of a lambda", "Main$$Lambda$1/0x...", "Main$$Lambda/0x..."),
    row(Yes, "a process that can't be started", "error=2, No such file or directory", "a longer message"),
    row(Yes, "an agent attached later", "no warning", "a warning"),
    row(Yes, "ZGC", "one generation", "one, or two with -XX:+ZGenerational"),
    row(Yes, "whether bytes are ASCII", "the intrinsic hasNegatives", "the intrinsic countPositives"),
    row(
        Yes,
        "bits reversed, compressed and expanded, unsigned division, 16-bit floats, ChaCha20, Poly1305, Math.round, \
         isFinite and hash codes of arrays",
        "Java code, or not there",
        "intrinsics",
    ),
    row(Yes, "Thread.suspend, resume and stop", "native methods", "UnsupportedOperationException"),
    row(
        Yes,
        "the bits of % with what isn't a number",
        "the first such operand's",
        "the second's, often without the sign",
    ),
    row(Yes, "-XX:+UseBiasedLocking and -XX:+UseHeavyMonitors", "off, and can be switched on", "not there"),
];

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

/// From 25.0.5 to the early-access build 28-ea+29.
pub const NEXT: &[Difference] = &[
    row(
        Yes,
        "the header of an object",
        "12 bytes, or 8 with -XX:+UseCompactObjectHeaders",
        "8, or 12 with -XX:-UseCompactObjectHeaders",
    ),
    row(
        Yes,
        "ThreadSnapshot.create",
        "has the JDK go over the trace",
        "leaves that to its caller, adds the thread's time, and leaves out the monitor of a wait",
    ),
    row(Yes, "the gap before the first @Contended field", "stays empty", "takes a field that fits"),
    row(
        Yes,
        "Unsafe.arrayBaseOffset and arrayIndexScale of an array of arrays",
        "16 and 4",
        "IllegalArgumentException",
    ),
    row(
        Yes,
        "a NullPointerException for a store into an array of references",
        "names what is null",
        "speaks of null-free arrays too",
    ),
    row(Yes, "MinHeapFreeRatio and MaxHeapFreeRatio with G1", "40 and 70", "0 and 100"),
    row(Yes, "options", "UseCompressedClassPointers", "ZGCIntensity"),
    row(Yes, "SoftMaxHeapSize without a value given", "as large as the heap can get", "0"),
    row(Yes, "Math.sinh", "Java code", "an intrinsic"),
    row(Yes, "a String's indexOf for an empty text", "is answered in Java", "asks the intrinsic"),
    row(Yes, "a volatile access in C1's code on 64-bit ARM", "a plain one with dmb around it", "ldar and stlr"),
    row(Yes, "a compare-and-swap on RISC-V that stores nothing", "has a fence behind it", "is a load that acquires"),
    row(Yes, "value classes (--enable-preview)", "not there", "new"),
    row(
        AsBefore,
        "Int128Math, SHA3Parallel.quadKeccak, polynomials of 25519 and P-384",
        "not there",
        "intrinsics; here they run as Java",
    ),
];

/// The lists as a table.
pub fn shown() -> String {
    let mut out = String::new();
    for ((earlier, later), list) in [((17, 21), EARLIER), ((21, 25), DIFFERENCES), ((25, 28), NEXT)] {
        for d in list {
            let done = match d.done {
                Yes => "each has its own",
                AsBefore => "the later runs as the earlier",
                No if earlier == 17 => "not there for the earlier",
                No => "not there for the later",
            };
            let (what, before, after) = (d.what, d.before, d.after);
            out += &format!("{what}\n  {earlier}: {before}\n  {later}: {after}\n  here: {done}\n");
        }
    }
    out
}
