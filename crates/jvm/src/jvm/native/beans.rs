//! What the management beans ask of the JVM: its memory and its options.

use crate::disk::system::System;
use crate::jvm::collectors::{Holds, Manager, Pool};
use crate::jvm::launcher::bytes;
use crate::jvm::layout::Width;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Kernel;
use crate::jvm::native::SPARE;
use crate::jvm::{ClassLibrary, Do, Element, If, Ins, Jvm, Ref, Ty};
use std::borrow::Cow;
use Ins::*;

const THREAD: &str = "java/lang/Thread";

/// An option's value.
#[derive(Clone)]
pub(crate) enum Value {
    Yes(bool),
    Long(i64),
    Double(f64),
    Text(Cow<'static, str>),
}

use Value::{Double, Long, Text, Yes};

/// HotSpot's options that a program can change, with what they are at first. `FullGCHeapDumpLimit` and `ZGCIntensity` came later than 21. Simple: but for the
/// words of a `NullPointerException` they change nothing here.
pub(crate) const SETTABLE: [(&str, Value); 15] = [
    ("G1PeriodicGCInterval", Long(0)),
    ("G1PeriodicGCSystemLoadThreshold", Double(0.0)),
    ("HeapDumpAfterFullGC", Yes(false)),
    ("HeapDumpBeforeFullGC", Yes(false)),
    ("HeapDumpGzipLevel", Long(0)),
    ("HeapDumpOnOutOfMemoryError", Yes(false)),
    ("HeapDumpPath", Text(Cow::Borrowed(""))),
    ("MaxHeapFreeRatio", Long(70)),
    ("MinHeapFreeRatio", Long(40)),
    ("PrintClassHistogram", Yes(false)),
    ("PrintConcurrentLocks", Yes(false)),
    ("ShowCodeDetailsInExceptionMessages", Yes(true)),
    ("FullGCHeapDumpLimit", Long(0)),
    ("ZGCIntensity", Double(0.0)),
    ("SoftMaxHeapSize", Long(0)),
];

/// Whether a `NullPointerException` says what was null, by its place there.
pub(crate) const SAYS_WHAT_WAS_NULL: u32 = 11;

/// Others that programs ask for, as they are unless the `java` command says otherwise.
const USUAL: [(&str, Value); 25] = [
    ("AllowRedefinitionToAddDeleteMethods", Yes(false)),
    ("AlwaysPreTouch", Yes(false)),
    ("CrashOnOutOfMemoryError", Yes(false)),
    ("DisableAttachMechanism", Yes(false)),
    ("DisableExplicitGC", Yes(false)),
    ("ErrorFile", Text(Cow::Borrowed(""))),
    ("ExitOnOutOfMemoryError", Yes(false)),
    ("FlightRecorder", Yes(false)),
    ("MaxGCPauseMillis", Long(200)),
    ("MaxJavaStackTraceDepth", Long(1024)),
    ("MaxMetaspaceSize", Long(-1)),
    ("NativeMemoryTracking", Text(Cow::Borrowed("off"))),
    ("OmitStackTraceInFastThrow", Yes(true)),
    ("OnError", Text(Cow::Borrowed(""))),
    ("OnOutOfMemoryError", Text(Cow::Borrowed(""))),
    ("PerfDisableSharedMem", Yes(false)),
    ("PreserveFramePointer", Yes(false)),
    ("StackTraceInThrowable", Yes(true)),
    ("StartFlightRecording", Text(Cow::Borrowed(""))),
    ("TieredCompilation", Yes(true)),
    ("UseContainerSupport", Yes(true)),
    ("UseLargePages", Yes(false)),
    ("UseNUMA", Yes(false)),
    ("UsePerfData", Yes(true)),
    ("UseStringDeduplication", Yes(false)),
];

impl Jvm {
    /// Returns what the memory's usage is, of the heap if the first local is 1: what it began with, what is used, what
    /// there is, and no maximum if nobody set one. Simple: of what isn't the heap, nothing is counted.
    pub(crate) fn memory_usage(&mut self, first: &[Ins], used: Ins) -> Vec<Ins> {
        const USAGE: &str = "java/lang/management/MemoryUsage";
        let new = self.refer(Ref::New(USAGE.into()));
        let init = self.refer(call(SPECIAL, USAGE, "<init>(JJJJ)V"));
        // Locals 2: used; 4: what there is.
        let mut code = Code::new(first);
        code.add(&[ConstWide(0), SetLocal(3), SetLocal(2)]);
        code.add(&[Local(1), If(self::If::Eq, label(0)), used, SetLocal(3), SetLocal(2)]).mark(0);
        match self.heap {
            0 => code.add(&[LocalWide(2), ConstWide(SPARE), Do(Ty::Long, self::Do::Add)]),
            all => code.add(&[ConstWide(all as i64)]),
        };
        let most = self.heap_limit() as i64;
        code.add(&[SetLocal(5), SetLocal(4), new, Dup(1, 0), ConstWide(0), LocalWide(2), LocalWide(4)]);
        // There is no limit to what is beside the heap.
        code.add(&[Local(1), If(self::If::Eq, label(1)), ConstWide(most), Goto(label(2))]);
        code.mark(1).add(&[ConstWide(-1)]).mark(2).add(&[init, ReturnValue]).end()
    }

    /// The same of one pool. Simple: a part that isn't the whole heap or what is old in it has no most, though some
    /// collectors tell one of the others too.
    pub(crate) fn pool_usage(&mut self, pool: &Pool, used: fn(Holds) -> Ins) -> Vec<Ins> {
        const USAGE: &str = "java/lang/management/MemoryUsage";
        let new = self.refer(Ref::New(USAGE.into()));
        let init = self.refer(call(SPECIAL, USAGE, "<init>(JJJJ)V"));
        let is_main = matches!(pool.holds, Some(Holds::All | Holds::Old));
        // Locals 2: used; 4: what there is.
        let mut code = vec![pool.holds.map_or(ConstWide(0), used), SetLocal(3), SetLocal(2)];
        match (pool.holds, self.heap) {
            (Some(_), all) if is_main && all > 0 => code.push(ConstWide(all as i64)),
            (Some(Holds::Nothing) | None, _) => code.push(LocalWide(2)),
            _ => code.extend([LocalWide(2), ConstWide(SPARE), Do(Ty::Long, self::Do::Add)]),
        }
        let most = if is_main { self.heap_limit() as i64 } else { pool.most };
        code.extend([SetLocal(5), SetLocal(4), new, Dup(1, 0), ConstWide(0), LocalWide(2), LocalWide(4)]);
        code.extend([ConstWide(most), init, ReturnValue]);
        code
    }

    /// What `of` makes for each of these, whichever it is that the bean in local 0 has the name of.
    fn by_name<T>(&mut self, all: &[(&str, T)], mut of: impl FnMut(&mut Jvm, &T) -> Vec<Ins>, class: &str) -> Vec<Ins> {
        let name = self.get(class, "name", "Ljava/lang/String;");
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        let mut code = Code::new(&[]);
        for (n, (text, one)) in (0..).zip(all) {
            code.add(&[Local(0), name, self.refer(Ref::Text((*text).into())), equals, If(self::If::Eq, label(n))]);
            code.add(&of(self, one)).mark(n);
        }
        // There is no other.
        code.add(&[Const(0), ReturnValue]).end()
    }

    pub(crate) fn of_pool(&mut self, of: impl FnMut(&mut Jvm, &Pool) -> Vec<Ins>) -> Vec<Ins> {
        let pools = self.pools();
        let all: Vec<_> = pools.iter().map(|p| (p.name, *p)).collect();
        self.by_name(&all, of, "sun/management/MemoryPoolImpl")
    }

    pub(crate) fn of_manager(&mut self, of: impl FnMut(&mut Jvm, &Manager) -> Vec<Ins>) -> Vec<Ins> {
        let managers = self.managers();
        let all: Vec<_> = managers.iter().map(|m| (m.name, *m)).collect();
        self.by_name(&all, of, "sun/management/MemoryManagerImpl")
    }

    /// An array of those beans among all that `getter` of `MemoryImpl` has, by their places there.
    pub(crate) fn picks_beans(&mut self, getter: &str, bean: &str, places: &[usize]) -> Vec<Ins> {
        let all = self.refer(call(STATICALLY, "sun/management/MemoryImpl", &format!("{getter}()[L{bean};")));
        let mut code = vec![Const(places.len() as i64), self.refer(Ref::NewArray(format!("[L{bean};")))];
        for (n, place) in (0..).zip(places) {
            code.extend([Dup(1, 0), Const(n), all, Const(*place as i64), GetElement(Element::Reference)]);
            code.push(PutElement(Element::Reference));
        }
        code.push(ReturnValue);
        code
    }

    pub(crate) fn memory_pools(&mut self) -> Vec<Ins> {
        let make = "createMemoryPool(Ljava/lang/String;ZJJ)Ljava/lang/management/MemoryPoolMXBean;";
        let make = self.refer(call(STATICALLY, "sun/management/ManagementFactoryHelper", make));
        let pools = self.pools();
        let array = self.refer(Ref::NewArray("[Ljava/lang/management/MemoryPoolMXBean;".into()));
        let mut code = vec![Const(pools.len() as i64), array];
        for (n, pool) in (0..).zip(&pools) {
            // Below zero: nobody can watch it.
            let watched = |is: bool| ConstWide(if is { 0 } else { -1 });
            code.extend([Dup(1, 0), Const(n), self.refer(Ref::Text(pool.name.into()))]);
            code.extend([Const(pool.holds.is_some() as i64), watched(pool.watched.0), watched(pool.watched.1), make]);
            code.push(PutElement(Element::Reference));
        }
        code.push(ReturnValue);
        code
    }

    pub(crate) fn memory_managers(&mut self) -> Vec<Ins> {
        const HELPER: &str = "sun/management/ManagementFactoryHelper";
        const MANAGER: &str = "java/lang/management/MemoryManagerMXBean";
        const COLLECTOR: &str = "java/lang/management/GarbageCollectorMXBean";
        const TEXT: &str = "Ljava/lang/String;";
        let make = self.refer(call(STATICALLY, HELPER, &format!("createMemoryManager({TEXT})L{MANAGER};")));
        // The module `jdk.management` has one that tells more. Not each JDK has that module.
        let mut collector = |class| {
            let method = format!("createGarbageCollector({TEXT}{TEXT})L{COLLECTOR};");
            self.refer(call(STATICALLY, class, &method))
        };
        let (more, plain) = (collector("com/sun/management/internal/GarbageCollectorExtImpl"), collector(HELPER));
        let boot = self.refer(call(STATICALLY, "java/lang/ModuleLayer", "boot()Ljava/lang/ModuleLayer;"));
        let find = format!("findModule({TEXT})Ljava/util/Optional;");
        let find = self.refer(call(VIRTUAL, "java/lang/ModuleLayer", &find));
        let is_there = self.refer(call(VIRTUAL, "java/util/Optional", "isPresent()Z"));
        let managers = self.managers();
        let array = self.refer(Ref::NewArray(format!("[L{MANAGER};")));
        // Locals 0: whether it is there; 1: the array.
        let mut code = Code::new(&[boot, self.refer(Ref::Text("jdk.management".into())), find, is_there, SetLocal(0)]);
        code.add(&[Const(managers.len() as i64), array, SetLocal(1)]);
        for (n, manager) in (0..).zip(&managers) {
            let (other, on) = (label(2 * n), label(2 * n + 1));
            code.add(&[Local(1), Const(n as i64), self.refer(Ref::Text(manager.name.into()))]);
            match manager.counts {
                // Its second name isn't used.
                Some(_) => {
                    code.add(&[Const(0), Local(0), If(self::If::Eq, other), more, Goto(on)]).mark(2 * n);
                    code.add(&[plain]).mark(2 * n + 1)
                }
                None => code.add(&[make]),
            };
            code.add(&[PutElement(Element::Reference)]);
        }
        code.add(&[Local(1), ReturnValue]).end()
    }

    /// What was said last of an option when the JVM was started: `-XX:+NAME` or `-XX:-NAME`.
    pub(crate) fn is_given(&self, name: &str) -> Option<bool> {
        let is_on = |text: &String| {
            let text = text.strip_prefix("-XX:")?;
            ["+", "-"].iter().find(|s| text.strip_prefix(**s) == Some(name)).map(|s| *s == "+")
        };
        self.given.iter().rev().find_map(is_on)
    }

    /// What was said last of an option with a value, `-XX:NAME=VALUE`.
    pub(crate) fn value_given(&self, name: &str) -> Option<&str> {
        self.given.iter().rev().find_map(|text| text.strip_prefix("-XX:")?.strip_prefix(name)?.strip_prefix('='))
    }

    /// The options that this JVM says something of, with where the value is from, or else the place among those that can
    /// be changed. Simple: any other of HotSpot's is as one that no JVM has.
    fn vm_options(&self) -> Vec<(&'static str, Value, Result<&'static str, u32>)> {
        // An OpenJ9's options have no such values.
        if self.flavour.compiles_statements {
            return vec![];
        }
        let is_there = |name: &str| match name {
            "FullGCHeapDumpLimit" => self.version.limits_heap_dumps,
            "ZGCIntensity" => self.version.has_an_intensity_of_zgc,
            _ => true,
        };
        // Whoever sizes the heap by the time that its collections take frees what it likes.
        let by_time = match self.collector().option {
            "UseParallelGC" => true,
            "UseG1GC" => self.version.g1_sizes_its_heap_by_time,
            _ => false,
        };
        let settable = (0..).zip(SETTABLE).filter(|(_, o)| is_there(o.0)).map(|(n, (name, usual))| {
            let usual = match name {
                "MinHeapFreeRatio" if by_time => Long(0),
                "MaxHeapFreeRatio" if by_time => Long(100),
                "SoftMaxHeapSize" if self.version.soft_limit_is_the_heaps => Long(self.heap_limit() as i64),
                _ => usual,
            };
            (name, self.said_of(name, &usual).unwrap_or(usual), Err(n))
        });
        let given = |is_usual: bool| Ok(if is_usual { "DEFAULT" } else { "VM_CREATION" });
        let most = self.heap_limit() as i64;
        let mut options: Vec<_> = settable.collect();
        options.extend(USUAL.into_iter().map(|(name, usual)| match self.said_of(name, &usual) {
            Some(value) => (name, value, given(false)),
            None => (name, usual, given(true)),
        }));
        options.extend([
            ("CompactStrings", Yes(self.strings_are_compact()), given(true)),
            ("MaxDirectMemorySize", Long(self.direct as i64), given(self.direct == 0)),
            ("ThreadStackSize", Long(self.usual_stack() as i64 / 1024), given(self.stack_size == 0)),
            self.region_size(),
            ("MaxHeapSize", Long(most), Ok(if self.heap == 0 { "ERGONOMIC" } else { "VM_CREATION" })),
        ]);
        options.extend(self.collector_options().into_iter().map(|(name, is, origin)| (name, Yes(is), Ok(origin))));
        if self.width == Width::Bits64 {
            options.extend([
                ("ObjectAlignmentInBytes", Long(8), given(true)),
                ("UseCompressedOops", Yes(true), Ok("ERGONOMIC")),
            ]);
            if self.version.may_have_long_class_pointers {
                options.push(("UseCompressedClassPointers", Yes(true), Ok(self.version.class_pointers_from)));
            }
            if let Some(usual) = self.version.compact_headers {
                options.push((
                    "UseCompactObjectHeaders",
                    Yes(self.choices.compact_headers),
                    given(self.choices.compact_headers == usual),
                ));
            }
        }
        options
    }

    /// How large the regions are that G1 divides the heap into: a power of two, and a half of a thousandth of the heap or somewhat more.
    fn region_size(&self) -> (&'static str, Value, Result<&'static str, u32>) {
        const NAME: &str = "G1HeapRegionSize";
        const MB: u64 = 1 << 20;
        let given = self.value_given(NAME).and_then(bytes).filter(|n| *n != 0);
        if self.collector().option != "UseG1GC" {
            return (
                NAME,
                Long(given.unwrap_or(0) as i64),
                Ok(if given.is_some() { "VM_CREATION" } else { "DEFAULT" }),
            );
        }
        let wanted = given.unwrap_or((self.heap_limit() / 2048).min(32 * MB));
        let size = wanted.next_power_of_two().max(MB);
        (NAME, Long(size as i64), Ok(if given == Some(size) { "VM_CREATION" } else { "ERGONOMIC" }))
    }

    /// What was said of an option when the JVM was started, if its value is of this kind.
    fn said_of(&self, name: &str, like: &Value) -> Option<Value> {
        match like {
            Yes(_) => self.is_given(name).map(Yes),
            Long(_) => self.value_given(name).and_then(bytes).map(|n| Long(n as i64)),
            Double(_) => self.value_given(name)?.parse().ok().map(Double),
            Text(_) => self.value_given(name).map(|text| Text(text.to_string().into())),
        }
    }

    pub(crate) fn how_many_options(&self) -> i64 {
        self.vm_options().len() as i64
    }

    /// Puts into the array in local 1 a new Flag for each name in local 0 that is an option's, or for all if that is null.
    /// Returns how many.
    pub(crate) fn finds_options(&mut self) -> Vec<Ins> {
        const FLAG: &str = "com/sun/management/internal/Flag";
        const ORIGIN: &str = "com/sun/management/VMOption$Origin";
        let made = format!("<init>(Ljava/lang/String;Ljava/lang/Object;ZZL{ORIGIN};)V");
        let new = [self.refer(Ref::New(FLAG.into())), Dup(1, 0)];
        let init = self.refer(call(SPECIAL, FLAG, &made));
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        let origin = |jvm: &mut Jvm, name: &str| jvm.field_of(0xb2, ORIGIN, name, &format!("L{ORIGIN};"));
        // Locals 3: at which it is; 4: how many were found.
        let mut code = Code::new(&[Const(0), SetLocal(3), Const(0), SetLocal(4)]);
        code.mark(0).add(&[Local(3), Local(2), IfTwo(self::If::Ge, label(1))]);
        for (n, (option, value, from)) in (0..).zip(self.vm_options()) {
            let [all, found, next, usual, on] = [2, 3, 4, 5, 6].map(|i| label(5 * n + i));
            let name = self.refer(Ref::Text(option.into()));
            code.add(&[Local(0), If(self::If::Eq, all), name, Local(0), Local(3), GetElement(Element::Reference)]);
            code.add(&[equals, If(self::If::Eq, next), Goto(found)]);
            code.mark(5 * n + 2).add(&[Local(3), Const(n as i64), IfTwo(self::If::Ne, next)]);
            code.mark(5 * n + 3).add(&[Local(1), Local(3)]).add(&new).add(&[name]);
            // What it is set to, or else what it was at first.
            let is_one_slot = matches!(value, Yes(_) | Text(_));
            let (first, boxes) = match value {
                Yes(yes) => (vec![Const(yes as i64)], Some(("java/lang/Boolean", "valueOf(Z)Ljava/lang/Boolean;"))),
                Long(long) => (vec![ConstWide(long)], Some(("java/lang/Long", "valueOf(J)Ljava/lang/Long;"))),
                Double(d) => {
                    (vec![ConstWide(d.to_bits() as i64)], Some(("java/lang/Double", "valueOf(D)Ljava/lang/Double;")))
                }
                Text(text) => (vec![self.refer(Ref::Text((&*text).into()))], None),
            };
            let boxes = boxes.map(|(class, method)| self.refer(call(STATICALLY, class, method)));
            if let Err(place) = from {
                let set = origin(self, "MANAGEMENT");
                code.add(&[IsSet(place), If(self::If::Eq, usual), Setting(place)]);
                if is_one_slot {
                    code.add(&[Pop(1)]);
                }
                code.add(boxes.as_slice()).add(&[Const(1), Const(1), set, Goto(on)]).mark(5 * n + 5);
            }
            let is_given = self.is_given(option).is_some() || self.value_given(option).is_some();
            let usual_from = match option {
                "SoftMaxHeapSize" if self.version.soft_limit_is_the_heaps => "ERGONOMIC",
                "SoftMaxHeapSize" if self.collector().option.starts_with('Z') => "ERGONOMIC",
                _ => "DEFAULT",
            };
            let first_from = origin(self, from.unwrap_or(if is_given { "VM_CREATION" } else { usual_from }));
            // Whether it can be changed; and it is there for everyone.
            code.add(&first).add(boxes.as_slice()).add(&[Const(from.is_err() as i64), Const(1), first_from]);
            if from.is_err() {
                code.mark(5 * n + 6);
            }
            code.add(&[init, PutElement(Element::Reference), Inc(4, 1)]).mark(5 * n + 4);
        }
        code.add(&[Inc(3, 1), Goto(label(0))]).mark(1).add(&[Local(4), ReturnValue]).end()
    }

    /// Sets the option that local 0 names to what stands from local 1 on. The library has asked before whether there is one
    /// of this kind that can be changed.
    pub(crate) fn sets_option(&mut self, kind: &str) -> Vec<Ins> {
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
        let mut code = Code::new(&[]);
        for (n, (name, value)) in (0..).zip(SETTABLE) {
            let to: &[Ins] = match (kind, value) {
                ("Boolean", Yes(_)) => &[Local(1), Const(0)],
                ("Long", Long(_)) | ("Double", Double(_)) => &[LocalWide(1)],
                ("String", Text(_)) => &[Local(1), intern, Const(0)],
                _ => continue,
            };
            let option = self.refer(Ref::Text(name.into()));
            code.add(&[option, Local(0), equals, If(self::If::Eq, label(n))]);
            if name == "SoftMaxHeapSize" {
                // Its number has no sign, so one below nothing is too much as well.
                let text = format!("{name} error: value violates its flag's constraint.");
                let too_much = Call(self.thrower("java/lang/IllegalArgumentException", Some(text)));
                let [no, yes] = [100, 101].map(label);
                let most = self.heap_limit() as i64;
                code.add(&[LocalWide(1), ConstWide(0), Compare(Ty::Long, 0), If(self::If::Lt, no)]);
                code.add(&[LocalWide(1), ConstWide(most), Compare(Ty::Long, 0), If(self::If::Le, yes)]);
                code.mark(100).add(&[too_much]).mark(101);
            }
            code.add(to).add(&[Sets(n), Return]).mark(n);
        }
        code.add(&[Return]).end()
    }

    /// Calls what returns the platform threads that live. OpenJ9's library has no method for it.
    pub(super) fn all_threads(&mut self) -> Ins {
        let get = "getThreads()[Ljava/lang/Thread;";
        match self.class_library {
            ClassLibrary::Semeru => self.as_elsewhere(THREAD, get, 0),
            ClassLibrary::OpenJdk | ClassLibrary::Android => self.refer(call(STATICALLY, THREAD, get)),
        }
    }

    /// What a thread is told of. The JVM gathers all of it at one time, and this takes it word by word.
    pub(crate) fn thread_native(&mut self, method: &str) -> Option<Vec<Ins>> {
        const INFO: &str = "java/lang/management/ThreadInfo";
        let key = [self.refer(Ref::New("java/lang/Object".into())), SetLocal(4)];
        let (threads, infos) = (format!("[L{THREAD};"), format!("[L{INFO};"));
        let mut code = Code::new(&key);
        Some(match method.split('(').next()? {
            "getThreadInfo1" => {
                let info = Call(self.thread_info());
                code.add(&[Local(4), Local(0), Local(1), Const(0), Const(0), Report, Local(4), NextTold, SetLocal(5)]);
                code.add(&[Const(0), SetLocal(6)]).mark(0);
                code.add(&[Local(6), Local(5), IfTwo(self::If::Ge, label(1)), Local(2), Local(6), Local(4), info]);
                code.add(&[PutElement(Element::Reference), Inc(6, 1), Goto(label(0))]).mark(1).add(&[Return]).end()
            }
            "dumpThreads0" => {
                let info = Call(self.thread_info());
                code.add(&[Local(4), Local(0), Local(3), Local(1), Local(2), Report, Local(4), NextTold, SetLocal(5)]);
                code.add(&[Local(5), self.refer(Ref::NewArray(infos)), SetLocal(7)]);
                code.add(&[Const(0), SetLocal(6)]).mark(0);
                code.add(&[Local(6), Local(5), IfTwo(self::If::Ge, label(1)), Local(7), Local(6), Local(4), info]);
                code.add(&[PutElement(Element::Reference), Inc(6, 1), Goto(label(0))]);
                code.mark(1).add(&[Local(7), ReturnValue]).end()
            }
            m @ ("findDeadlockedThreads0" | "findMonitorDeadlockedThreads0") => {
                let locks = (m == "findDeadlockedThreads0") as i64;
                code.add(&[Local(4), Const(locks), Circles, Local(4), NextTold, SetLocal(5), Local(5)]);
                code.add(&[If(self::If::Ne, label(0)), Const(0), ReturnValue]).mark(0);
                code.add(&[Local(5), self.refer(Ref::NewArray(threads)), SetLocal(6)]).mark(1);
                code.add(&[Local(5), If(self::If::Le, label(2)), Inc(5, -1), Local(6), Local(6), Length, Local(5)]);
                code.add(&[Do(Ty::Int, self::Do::Sub), Const(1), Do(Ty::Int, self::Do::Sub), Local(4), NextTold]);
                code.add(&[PutElement(Element::Reference), Goto(label(1))]).mark(2).add(&[Local(6), ReturnValue]).end()
            }
            "resetPeakThreadCount0" => {
                vec![self.all_threads(), Length, SetPeak, Return]
            }
            // No number of a thread is below 1; -1 is for all together.
            "getThreadTotalCpuTime0" | "getThreadUserCpuTime0" => {
                vec![LocalWide(0), Spent { bytes: false }, ReturnWide]
            }
            "getThreadAllocatedMemory0" => vec![LocalWide(0), Spent { bytes: true }, ReturnWide],
            "getTotalThreadAllocatedMemory" => vec![ConstWide(-1), Spent { bytes: true }, ReturnWide],
            m @ ("getThreadTotalCpuTime1" | "getThreadUserCpuTime1" | "getThreadAllocatedMemory1") => {
                let spent = Spent { bytes: m == "getThreadAllocatedMemory1" };
                let mut code = Code::new(&[Const(0), SetLocal(2)]);
                code.mark(0).add(&[Local(2), Local(0), Length, IfTwo(self::If::Ge, label(1)), Local(1), Local(2)]);
                code.add(&[Local(0), Local(2), GetElement(Element::Wide), spent, PutElement(Element::Wide)]);
                code.add(&[Inc(2, 1), Goto(label(0))]).mark(1).add(&[Return]).end()
            }
            // The bean itself remembers it, and answers -1 when it is off.
            // The bean does it for all threads, whenever it switches the measuring on.
            "resetContentionTimes0" => vec![ForgetsTimes, Return],
            "setThreadContentionMonitoringEnabled0" => vec![Local(0), TimesWaits, Return],
            "setThreadCpuTimeEnabled0" | "setThreadAllocatedMemoryEnabled0" => vec![Return],
            _ => return None,
        })
    }

    /// Whether the JVM prints what it loads or collects, by the argument in this local. It never does, so only no can be said.
    pub(super) fn sets_verbose(&mut self, at: u16) -> Vec<Ins> {
        let stop = self.refuse("a management bean's setVerbose(true)".into());
        Code::new(&[Local(at), If(self::If::Eq, label(0)), stop]).mark(0).add(&[Return]).end()
    }

    /// What `ThreadSnapshot` has of the thread in local 0, all at one time, or null if it isn't there.
    pub(crate) fn thread_snapshot(&mut self) -> Vec<Ins> {
        const SNAPSHOT: &str = "jdk/internal/vm/ThreadSnapshot";
        const LOCK: &str = "jdk/internal/vm/ThreadSnapshot$ThreadLock";
        let object = "Ljava/lang/Object;";
        let thread = format!("L{THREAD};");
        let name = self.refer(call(VIRTUAL, THREAD, "getName()Ljava/lang/String;"));
        let made = self.refer(call(SPECIAL, SNAPSHOT, "<init>()V"));
        let mut code = Code::new(&[]);
        let new = [self.refer(Ref::New(SNAPSHOT.into())), Dup(1, 0), made, SetLocal(1)];
        match self.class_library {
            ClassLibrary::Semeru => {
                // Its JVM leaves out the thread that asks, and has only the name of the others.
                code.add(&[Local(0), CurrentThread, IfTwo(self::If::Ne, label(0)), Const(0), ReturnValue]).mark(0);
                code.add(&new).add(&[Local(1), Local(0), name, self.put(SNAPSHOT, "name", "Ljava/lang/String;")]);
                return code.add(&[Local(1), ReturnValue]).end();
            }
            ClassLibrary::OpenJdk | ClassLibrary::Android => {}
        }
        let key = self.refer(Ref::New(object[1..object.len() - 1].into()));
        code.add(&[key, SetLocal(2), Local(2), Local(0), Snapshot, Local(2), NextTold, If(self::If::Ne, label(0))]);
        code.add(&[Const(0), ReturnValue]).mark(0).add(&new);
        code.add(&[Local(1), Local(0), name, self.put(SNAPSHOT, "name", "Ljava/lang/String;")]);
        code.add(&[Local(2), NextTold, SetLocal(3), Local(1), Local(3), self.put(SNAPSHOT, "threadStatus", "I")]);
        code.add(&[Local(1), Local(2), NextTold, self.put(SNAPSHOT, "blockerObject", object)]);
        code.add(&[Local(1), Local(2), NextTold, self.put(SNAPSHOT, "parkBlockerOwner", &thread)]);
        code.add(&[Local(1), Local(2), NextTold, self.put(SNAPSHOT, "carrierThread", &thread)]);
        // How it waits: 0 is parked, 1 enters a monitor, 2 waits for a word.
        for (bit, how) in [(0x400, 1), (0x100, 2)] {
            let next = label(how + 4);
            code.add(&[Local(3), Const(bit), Do(Ty::Int, self::Do::And), If(self::If::Eq, next)]);
            code.add(&[Local(1), Const(how as i64), self.put(SNAPSHOT, "blockerTypeOrdinal", "I")]).mark(how + 4);
        }
        let trace = Call(self.trace_of_thread());
        code.add(&[key, SetLocal(4), Local(1), Local(4), Local(2), Local(4), TraceTold, Const(-1), trace]);
        let elements = "[Ljava/lang/StackTraceElement;";
        code.add(&[SetLocal(5)]);
        if self.version.snapshots_have_times {
            let is_virtual = self.refer(call(VIRTUAL, THREAD, "isVirtual()Z"));
            let id = self.refer(call(VIRTUAL, THREAD, "threadId()J"));
            code.add(&[Local(1), Local(0), is_virtual, If(self::If::Eq, label(7)), ConstWide(-1), Goto(label(8))]);
            code.mark(7).add(&[Local(0), id, Spent { bytes: false }]).mark(8);
            code.add(&[self.put(SNAPSHOT, "cpuTime", "J")]);
        } else {
            // It has the JDK go over them, for what isn't worth showing.
            let of = call(STATICALLY, "java/lang/StackTraceElement", &format!("of({elements}){elements}"));
            code.add(&[Local(5), If(self::If::Eq, label(7)), Local(5), self.refer(of), Pop(1)]).mark(7);
        }
        code.add(&[Local(5), self.put(SNAPSHOT, "stackTrace", elements)]);
        let locks = format!("[L{LOCK};");
        code.add(&[Local(2), NextTold, SetLocal(5), Local(5), self.refer(Ref::NewArray(locks.clone())), SetLocal(6)]);
        code.add(&[Const(0), SetLocal(7)]).mark(1).add(&[Local(7), Local(5), IfTwo(self::If::Ge, label(2))]);
        code.add(&[self.refer(Ref::New(LOCK.into())), Dup(1, 0), self.refer(call(SPECIAL, LOCK, "<init>()V"))]);
        code.add(&[SetLocal(8), Local(8), Local(2), NextTold, self.put(LOCK, "obj", object)]);
        code.add(&[Local(8), Local(2), NextTold, self.put(LOCK, "depth", "I")]);
        code.add(&[Local(6), Local(7), Local(8), PutElement(Element::Reference), Inc(7, 1), Goto(label(1))]).mark(2);
        code.add(&[Local(5), If(self::If::Eq, label(3)), Local(1), Local(6), self.put(SNAPSHOT, "locks", &locks)]);
        code.mark(3).add(&[Local(1), ReturnValue]).end()
    }

    /// Fills the arrays with the numbers of all processes, whose they are (nobody's) and when each began, as far as they
    /// go, and returns how many there are. Asked for one's children: none.
    pub(crate) fn processes(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Const(1), SetLocal(5), Const(0), SetLocal(6)]);
        code.mark(0);
        code.add(&[Local(5), Sys(Kernel::Processes), IfTwo(self::If::Gt, label(1)), Local(5), Sys(Kernel::Since)]);
        code.add(&[SetLocal(7), Local(7), If(self::If::Lt, label(2)), Local(5), Sys(Kernel::Parent), SetLocal(8)]);
        // Of all, or of this one's children.
        code.add(&[Local(0), If(self::If::Eq, label(5)), Local(0), Local(8), IfTwo(self::If::Ne, label(2))]).mark(5);
        code.add(&[Local(6), Local(2), Length]);
        code.add(&[IfTwo(self::If::Ge, label(3)), Local(2), Local(6), Local(5), Const(0), PutElement(Element::Wide)]);
        code.add(&[Local(3), If(self::If::Eq, label(4)), Local(3), Local(6), Local(8), Const(0)]);
        code.add(&[PutElement(Element::Wide)]).mark(4).add(&[Local(4), If(self::If::Eq, label(3)), Local(4)]);
        code.add(&[Local(6), Local(7), Const(0), PutElement(Element::Wide)]).mark(3).add(&[Inc(6, 1)]).mark(2);
        code.add(&[Inc(5, 1), Goto(label(0))]).mark(1).add(&[Local(6), ReturnValue]).end()
    }

    /// Fills the object with what the system tells of a process. Windows tells nothing of the arguments.
    pub(crate) fn process_info(&mut self, class: &str) -> Vec<Ins> {
        const TEXT: &str = "java/lang/String";
        let texts = "[Ljava/lang/String;";
        let init = self.refer(call(SPECIAL, TEXT, "<init>([B)V"));
        let mut code = Code::new(&[Local(1), Sys(Kernel::Since), If(self::If::Lt, label(0))]);
        code.add(&[Local(0), Local(1), Sys(Kernel::Since), Const(0), self.put(class, "startTime", "J")]);
        code.add(&[Local(0), Local(1), Sys(Kernel::Ran), Const(0), self.put(class, "totalTime", "J"), Local(0)]);
        if self.system.is_windows() {
            // Of this computer.
            code.add(&[Sys(Kernel::Host), SetLocal(3), self.refer(Ref::New(TEXT.into())), Dup(1, 0), Local(3), init]);
            code.add(&[self.refer(call(VIRTUAL, TEXT, "toUpperCase()Ljava/lang/String;"))]);
            code.add(&[self.refer(Ref::Text("\\user".into()))]);
            code.add(&[self.refer(call(VIRTUAL, TEXT, "concat(Ljava/lang/String;)Ljava/lang/String;"))]);
        } else {
            let name = self.name_of_user(false);
            code.add(&[self.refer(Ref::Text(name))]);
        }
        code.add(&[self.put(class, "user", "Ljava/lang/String;"), Local(1), Sys(Kernel::CommandLine), SetLocal(3)]);
        code.add(&[self.refer(Ref::New(TEXT.into())), Dup(1, 0), Local(3), init]);
        let split = self.refer(call(VIRTUAL, TEXT, "split(Ljava/lang/String;I)[Ljava/lang/String;"));
        let nought = self.refer(Ref::Text("\0".into()));
        // On Linux the JDK reads no further than to the first empty word.
        let is_linux = self.system == System::Linux;
        if is_linux {
            let two = self.refer(Ref::Text("\0\0".into()));
            code.add(&[two, Const(-1), split, Const(0), GetElement(Element::Reference), nought, Const(0)]);
        } else {
            code.add(&[nought, Const(-1)]);
        }
        code.add(&[split, SetLocal(4), Local(0), Local(4), Const(0), GetElement(Element::Reference)]);
        code.add(&[self.put(class, "command", "Ljava/lang/String;")]);
        if !self.system.is_windows() {
            let rest = "copyOfRange([Ljava/lang/Object;II)[Ljava/lang/Object;";
            code.add(&[Local(0), Local(4), Const(1), Local(4), Length, Const(!is_linux as i64)]);
            code.add(&[Do(Ty::Int, self::Do::Sub), self.refer(call(STATICALLY, "java/util/Arrays", rest))]);
            code.add(&[self.put(class, "arguments", texts)]);
        }
        code.mark(0).add(&[Return]).end()
    }

    /// The method that makes a ThreadInfo of what this object keeps, or null if there is no such thread.
    fn thread_info(&mut self) -> u32 {
        const NAME: &str = "the JVM's word of a thread";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let mut code = Code::new(&[]);
        self.reads_thread_info(&mut code);
        let objects = "[Ljava/lang/Object;";
        const INFO: &str = "java/lang/management/ThreadInfo";
        let init = format!(
            "<init>(L{THREAD};ILjava/lang/Object;L{THREAD};JJJJ[Ljava/lang/StackTraceElement;{objects}[I{objects})V"
        );
        code.add(&[self.refer(Ref::New(INFO.into())), Dup(1, 0), Local(1), Local(2), Local(3), Local(4)]);
        code.add(&[
            Local(5),
            Const(0),
            Local(14),
            Const(0),
            Local(6),
            Const(0),
            Local(15),
            Const(0),
            Local(8),
            Local(10),
        ]);
        code.add(&[Local(11), Local(13), self.refer(call(SPECIAL, INFO, &init)), ReturnValue]);
        self.made(NAME, 1, 16, code.end())
    }

    /// Puts into locals 1 to 15 what the object in local 0 keeps of the next thread, or returns null if there is none.
    pub(super) fn reads_thread_info(&mut self, code: &mut Code) {
        let objects = "[Ljava/lang/Object;";
        code.add(&[Local(0), NextTold, SetLocal(1), Local(1), If(self::If::Ne, label(0))]);
        code.add(&[Const(0), ReturnValue]).mark(0);
        // Status, what it waits for, whose that is, and how many times it was blocked and waited, and how
        // many milliseconds.
        for l in [2, 3, 4, 5, 14, 6, 15] {
            code.add(&[Local(0), NextTold, SetLocal(l)]);
        }
        let trace = Call(self.trace_of_thread());
        code.add(&[self.refer(Ref::New("java/lang/Object".into())), SetLocal(7), Local(7), Local(0), Local(7)]);
        code.add(&[TraceTold, Const(-1), trace, SetLocal(8)]);
        // Its monitors, and the frames that have them.
        code.add(&[Local(0), NextTold, SetLocal(9), Local(9), self.refer(Ref::NewArray(objects.into())), SetLocal(10)]);
        code.add(&[Local(9), self.refer(Ref::NewArray("[I".into())), SetLocal(11), Const(0), SetLocal(12)]).mark(1);
        code.add(&[Local(12), Local(9), IfTwo(self::If::Ge, label(2))]);
        code.add(&[Local(10), Local(12), Local(0), NextTold, PutElement(Element::Reference)]);
        code.add(&[Local(11), Local(12), Local(0), NextTold, PutElement(Element::Int), Inc(12, 1), Goto(label(1))]);
        code.mark(2).add(&[Local(0), NextTold, SetLocal(9), Local(9), self.refer(Ref::NewArray(objects.into()))]);
        code.add(&[SetLocal(13), Const(0), SetLocal(12)]).mark(3);
        code.add(&[Local(12), Local(9), IfTwo(self::If::Ge, label(4)), Local(13), Local(12), Local(0), NextTold]);
        code.add(&[PutElement(Element::Reference), Inc(12, 1), Goto(label(3))]).mark(4);
    }
}
