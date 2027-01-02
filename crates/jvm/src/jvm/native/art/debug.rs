//! What Android's library has for debuggers and profilers, `VMDebug` above all: how many objects and classes there are, what was
//! allocated, the threads and their locks, and the class paths by which a program's loaders find their classes.

use crate::guest::{Request, Stop};
use crate::jvm::android::Next;
use crate::jvm::link::{call, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Call_;
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Trouble, Ty};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use Ins::*;

const TEXT: &str = "Ljava/lang/String;";
const RUNTIME_EXCEPTION: &str = "java/lang/RuntimeException";
const SECURITY: &str = "java/lang/SecurityException";
/// What ART can do for a profiler, as it says itself.
const FEATURES: [&str; 6] = [
    "method-trace-profiling",
    "method-trace-profiling-streaming",
    "method-sample-profiling",
    "hprof-heap-dump",
    "hprof-heap-dump-streaming",
    "app_info",
];
/// More calls than these aren't kept of an allocation.
const MOST_CALLS: i64 = 511;
/// What ART tells of its collections by number, and how many of them it gives if asked for all at once.
const STATISTICS: i64 = 11;
const AT_ONCE: i64 = 8;
/// Kinds of counts: objects and bytes that were freed, collections, and what has been nought for long; then a thread's own.
const NOUGHT: [i64; 10] = [4, 8, 16, 0x1000, 0x2000, 0x4000, 0x8000, 4 << 16, 8 << 16, 16 << 16];
/// What stands for a file of classes that was never one on a disk.
const IN_MEMORY: &str = "<unknown>";

/// What was allocated while somebody had it counted.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(crate) struct Counted {
    /// Objects and bytes of all time when this began. None: it isn't counted now.
    since: Option<[u64; 2]>,
    /// What was counted before that.
    kept: [u64; 2],
}

/// What each needs on the stack, the last on top.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Debugs {
    /// A class or null, and whether those of classes below it count: a long.
    Instances,
    /// Nothing: how many classes are loaded.
    Classes,
    /// Nothing: how many collections there were.
    Collections,
    /// Nothing: how large the heap is now, a long.
    Heap,
    /// A number: the text of that statistic, or null.
    Statistic,
    /// Nothing: counts allocations from here on, or no longer.
    Counts(bool),
    /// Which number: what was counted.
    Count,
    /// Bits of such numbers: they begin at nought again.
    Forgets,
    /// A loader: how many files it has classes from, or -1 if ART doesn't know its way in such a loader.
    Files,
    /// A loader and a number: the path of that file, by their order as texts.
    File,
    /// A loader and such a number: that loader as a text, with the files that come before this one. After the last: with all.
    Before,
}

impl Debugs {
    pub(crate) fn request(self) -> Request {
        Request::Own
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots) -> Result<Next, Trouble> {
        let mut pop = || slots.pop().expect("its operands");
        let text = match self {
            Debugs::Instances => {
                let (below, class) = (pop() != 0, pop());
                let count = if class == 0 { 0 } else { jvm.instances(jvm.mirrored(class)?, below) };
                slots.extend([count as i64, 0]);
                return Ok(Next::Nothing);
            }
            Debugs::Classes => {
                slots.push(jvm.classes.len() as i64);
                return Ok(Next::Nothing);
            }
            Debugs::Heap => {
                slots.extend([jvm.footprint().max(jvm.used) as i64, 0]);
                return Ok(Next::Nothing);
            }
            Debugs::Collections => {
                slots.push(jvm.collected.times as i64);
                return Ok(Next::Nothing);
            }
            Debugs::Counts(on) => {
                let all = jvm.made_in_all();
                // Each start forgets what was before it.
                match on {
                    true => jvm.counted = Counted { since: Some(all), kept: [0; 2] },
                    false => jvm.counted = Counted { since: None, kept: jvm.counted.now(all) },
                }
                return Ok(Next::Nothing);
            }
            Debugs::Count => {
                let kind = pop();
                let now = jvm.counted.now(jvm.made_in_all());
                slots.push(match kind {
                    1 => now[0] as i32 as i64,
                    2 => now[1] as i32 as i64,
                    _ if now == [0; 2] || NOUGHT.contains(&kind) => 0,
                    _ => return Err(Stop("not modelled: this count of what was allocated, on Android".into()).into()),
                });
                return Ok(Next::Nothing);
            }
            Debugs::Forgets => {
                let (bits, all) = (pop(), jvm.made_in_all());
                for (i, now) in all.into_iter().enumerate().filter(|(i, _)| bits >> i & 1 != 0) {
                    jvm.counted.kept[i] = 0;
                    if let Some(since) = &mut jvm.counted.since {
                        since[i] = now;
                    }
                }
                return Ok(Next::Nothing);
            }
            Debugs::Statistic => {
                let which = pop();
                let [objects, bytes] = jvm.made_in_all();
                match which {
                    // Simple: a collection takes no time here, and those that hold up the program aren't counted apart.
                    0 | 9 => jvm.collected.times.to_string(),
                    3 => jvm.collected.freed.to_string(),
                    1 | 4 | 5 | 10 => "0".to_string(),
                    6 | 7 => String::new(),
                    2 => bytes.to_string(),
                    8 => objects.to_string(),
                    _ => {
                        slots.push(0);
                        return Ok(Next::Nothing);
                    }
                }
            }
            Debugs::Files => {
                let loader = pop();
                let count = match jvm.kind_of_loader(loader)? {
                    Some(kind) => jvm.files_of(loader, kind).len() as i64,
                    None => -1,
                };
                slots.push(count);
                return Ok(Next::Nothing);
            }
            Debugs::File | Debugs::Before => {
                let (n, loader) = (pop() as usize, pop());
                let kind = jvm.kind_of_loader(loader)?.unwrap_or("PCL");
                let files = jvm.files_of(loader, kind);
                let mut sorted = files.clone();
                sorted.sort();
                match (self, sorted.get(n)) {
                    (Debugs::File, _) => sorted.swap_remove(n),
                    (_, of) => {
                        let before: Vec<_> = files.iter().take_while(|f| Some(*f) != of).cloned().collect();
                        format!("{kind}[{}]", before.join(":"))
                    }
                }
            }
        };
        let (at, bytes) = jvm.android_text_of(&text)?;
        slots.push(at);
        Ok(Next::Fill(at, bytes))
    }
}

impl Counted {
    fn now(&self, all: [u64; 2]) -> [u64; 2] {
        let since = self.since.unwrap_or(all);
        [0, 1].map(|i| self.kept[i] + all[i] - since[i])
    }
}

impl Jvm {
    /// How many objects were ever made, and their bytes.
    fn made_in_all(&self) -> [u64; 2] {
        self.made_of.iter().fold([0, 0], |all, of| [all[0] + of.0, all[1] + of.1])
    }

    /// How many objects of this class there are in the heap, whether anything still leads to them or not.
    fn instances(&self, class: u32, below: bool) -> usize {
        let is_there =
            |(n, o): &(usize, &crate::jvm::heap::Object)| self.number(o.at as i64).is_some_and(|at| at.index() == *n);
        let is = |of: u32| of == class || below && self.is_a(of, class);
        let all = self.objects.iter().enumerate().filter(|(_, o)| o.kind.is_in_heap()).filter(is_there);
        all.filter(|(_, o)| is(o.class)).count()
    }

    /// How ART writes a loader of this kind, if it knows its way in it: only in these four, and in no class below them.
    fn kind_of_loader(&self, loader: i64) -> Result<Option<&'static str>, Trouble> {
        Ok(match &self.class_of(loader)?.name[..] {
            "dalvik/system/PathClassLoader" | "dalvik/system/DexClassLoader" => Some("PCL"),
            "dalvik/system/DelegateLastClassLoader" => Some("DLC"),
            "dalvik/system/InMemoryDexClassLoader" => Some("IMC"),
            _ => None,
        })
    }

    /// The files that a loader has open, each once, however many DEX files are in it.
    fn files_of(&self, loader: i64, kind: &str) -> Vec<String> {
        let of = self.opened.iter().filter(|o| o.loader == loader);
        let names = of.map(|o| if kind == "IMC" { IN_MEMORY } else { o.dex.place.split('!').next().unwrap_or("") });
        let mut seen = BTreeSet::new();
        names.filter(|n| seen.insert(n.to_string())).map(Into::into).collect()
    }

    pub(super) fn art_debug(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, _) = method.split_once('(')?;
        let mut code = Code::new(&[]);
        Some(match (class, name) {
            ("dalvik/system/VMDebug", _) => return self.art_vm_debug(name),
            ("dalvik/system/VMStack", "getAnnotatedThreadStackTrace") => self.trace_with_locks(),
            ("org/apache/harmony/dalvik/ddmc/DdmVmInternal", "getStackTraceById") => {
                let trace = Call(self.trace_of_thread());
                code.add(&[Const(0), SetLocal(1)]).mark(0).add(&[Local(1), ThreadAfter, SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Ne, label(1)), Const(0), ReturnValue]).mark(1);
                code.add(&[Local(1), ThreadNumber, Local(0), IfTwo(self::If::Ne, label(0))]);
                code.add(&[Local(1), Const(0), Const(0), trace, ReturnValue]).end()
            }
            ("org/apache/harmony/dalvik/ddmc/DdmVmInternal", "getThreadStats") => self.threads_for_a_debugger(),
            ("dalvik/system/BaseDexClassLoader", "computeClassLoaderContextsNative") => {
                let parents = Call(self.parents_of_loader());
                let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
                let array = self.refer(Ref::NewArray(format!("[{TEXT}")));
                let unknown = self.refer(Ref::Text("=UnsupportedClassLoaderContext=".into()));
                let own = "the files of a loader that ART doesn't know, on Android";
                let own = self.unmodelled(own);
                let put = PutElement(Element::Reference);
                code.add(&[Local(0), Debugs(self::Debugs::Files), SetLocal(1), Local(1), If(self::If::Ge, label(0))]);
                code.add(&[own]).mark(0);
                code.add(&[Local(0), parents, SetLocal(2), Local(1), Const(2), Do(Ty::Int, self::Do::Mul), array]);
                code.add(&[SetLocal(3), Const(0), SetLocal(4)]).mark(1);
                code.add(&[Local(4), Local(1), IfTwo(self::If::Ge, label(4))]);
                code.add(&[Local(3), Local(4), Const(2), Do(Ty::Int, self::Do::Mul), Local(0), Local(4)]);
                code.add(&[Debugs(self::Debugs::File), put]);
                code.add(&[Local(3), Local(4), Const(2), Do(Ty::Int, self::Do::Mul), Const(1)]);
                code.add(&[Do(Ty::Int, self::Do::Add), Local(2), If(self::If::Eq, label(2)), Local(0), Local(4)]);
                code.add(&[Debugs(self::Debugs::Before), Local(2), concat, Goto(label(3))]).mark(2).add(&[unknown]);
                code.mark(3).add(&[put, Inc(4, 1), Goto(label(1))]).mark(4).add(&[Local(3), ReturnValue]).end()
            }
            ("dalvik/system/ZygoteHooks", "nativePreFork" | "nativePostZygoteFork") => {
                vec![self.unmodelled("a zygote's fork on Android, in a process that isn't one")]
            }
            ("dalvik/system/ZygoteHooks", "nativePostForkChild" | "nativePostForkSystemServer") => {
                vec![self.unmodelled("what a zygote's child does first on Android, in a process that isn't one")]
            }
            _ => return None,
        })
    }

    fn art_vm_debug(&mut self, name: &str) -> Option<Vec<Ins>> {
        let mut code = Code::new(&[]);
        let null = "java/lang/NullPointerException";
        let shown = self.refer(call(STATICALLY, "java/lang/Integer", &format!("toString(I){TEXT}")));
        let trace = "a trace of methods on Android";
        Some(match name {
            "getVmFeatureList" => {
                let all: Vec<_> = (0..).zip(FEATURES).collect();
                self.texts(all.len() as i64, &all)
            }
            // No debugger comes by this way, and the process isn't one that may be debugged.
            "isDebuggerConnected" | "isDebuggingEnabled" | "getMethodTracingMode" => vec![Const(0), ReturnValue],
            "lastDebuggerActivity" => vec![ConstWide(-1), ReturnWide],
            "suspendAllAndSendVmStart" => {
                let says = Some("ART's suspendAllAndSendVmStart is not implemented".into());
                vec![Call(self.thrower(RUNTIME_EXCEPTION, says))]
            }
            // They go to the system's log, or are told to a tool that isn't there. What traces with little overhead is switched
            // off in the system.
            "printLoadedClasses"
            | "dumpReferenceTables"
            | "stopMethodTracing"
            | "startLowOverheadTraceForAllMethodsImpl"
            | "startLowOverheadTraceForLongRunningMethodsImpl"
            | "stopLowOverheadTraceImpl"
            | "dumpLowOverheadTraceFdImpl"
            | "setUserId"
            | "setWaitingForDebugger"
            | "setCurrentProcessName"
            | "addApplication"
            | "removeApplication" => vec![Return],
            "dumpLowOverheadTraceImpl" => {
                let none = Call(self.thrower(null, None));
                code.add(&[Local(0), If(self::If::Ne, label(0)), none]).mark(0).add(&[Return]).end()
            }
            "getLoadedClassCount" => vec![Debugs(self::Debugs::Classes), ReturnValue],
            "countInstancesOfClass" => vec![Local(0), Local(1), Debugs(self::Debugs::Instances), ReturnWide],
            "countInstancesOfClasses" => {
                let longs = self.refer(Ref::NewArray("[J".into()));
                code.add(&[Local(0), If(self::If::Ne, label(0)), Const(0), ReturnValue]).mark(0);
                code.add(&[Local(0), Length, longs, SetLocal(2), Const(0), SetLocal(3)]).mark(1);
                code.add(&[Local(3), Local(0), Length, IfTwo(self::If::Ge, label(2)), Local(2), Local(3)]);
                code.add(&[Local(0), Local(3), GetElement(Element::Reference), Local(1)]);
                code.add(&[Debugs(self::Debugs::Instances), PutElement(Element::Wide), Inc(3, 1), Goto(label(1))]);
                code.mark(2).add(&[Local(2), ReturnValue]).end()
            }
            "startAllocCounting" => vec![Debugs(self::Debugs::Counts(true)), Return],
            "stopAllocCounting" => vec![Debugs(self::Debugs::Counts(false)), Return],
            // Simple: a thread's own numbers stay as they are.
            "resetAllocCount" => vec![Local(0), Debugs(self::Debugs::Forgets), Return],
            "getAllocCount" => {
                let all = NOUGHT.into_iter().chain([1, 2, 32, 64]).chain([1, 2, 32, 64].map(|kind| kind << 16));
                for kind in all {
                    code.add(&[Local(0), Const(kind), IfTwo(self::If::Eq, label(0))]);
                }
                // The process ends with that.
                code.add(&[self.unmodelled("a count of what was allocated on Android, by a number that there isn't")]);
                code.mark(0).add(&[Local(0), Debugs(self::Debugs::Count), ReturnValue]).end()
            }
            "getRuntimeStatInternal" => vec![Local(0), Debugs(self::Debugs::Statistic), ReturnValue],
            "getRuntimeStatsInternal" => {
                let array = self.refer(Ref::NewArray(format!("[{TEXT}")));
                code.add(&[Const(STATISTICS), array, SetLocal(0), Const(0), SetLocal(1)]).mark(0);
                code.add(&[Local(1), Const(AT_ONCE), IfTwo(self::If::Ge, label(1)), Local(0), Local(1), Local(1)]);
                code.add(&[Debugs(self::Debugs::Statistic), PutElement(Element::Reference), Inc(1, 1)]);
                code.add(&[Goto(label(0))]).mark(1).add(&[Local(0), ReturnValue]).end()
            }
            "threadCpuTimeNanos" => vec![ConstWide(0), Spent { bytes: false }, ReturnWide],
            "dumpHprofData" => {
                let none = Call(self.thrower(null, Some("fileName == null && fd == null".into())));
                let dump = self.unmodelled("a dump of the heap on Android");
                code.add(&[Local(0), If(self::If::Ne, label(0)), Local(1), If(self::If::Ge, label(0)), none]);
                code.mark(0).add(&[dump]).end()
            }
            "dumpHprofDataDdms" => vec![self.unmodelled("a dump of the heap on Android")],
            // Simple: a trace itself isn't made, only what is wrong with the file for it is told.
            "startMethodTracingDdmsImpl" => vec![self.unmodelled(trace)],
            "startMethodTracingFd" => {
                let wrong = self.throws_around(RUNTIME_EXCEPTION, "Trace fd is invalid: ", "");
                let no_twin = self.throws_around(RUNTIME_EXCEPTION, "dup(", ") failed: Bad file descriptor");
                code.add(&[Local(1), If(self::If::Ge, label(0)), Local(1), shown, wrong]).mark(0);
                code.add(&[Local(1), Sys(Call_::Twin), If(self::If::Ge, label(1)), Local(1), shown, no_twin]).mark(1);
                code.add(&[self.unmodelled(trace)]).end()
            }
            "startMethodTracingFilename" => {
                const WRITES_ANEW: i64 = 0o1101;
                let none = Call(self.thrower(null, None));
                let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
                let wrong = self.throws_around(RUNTIME_EXCEPTION, "Unable to open trace file '", "'");
                code.add(&[Local(0), If(self::If::Ne, label(0)), none]).mark(0);
                code.add(&[Local(0), bytes, Const(WRITES_ANEW), Const(0o666), Sys(Call_::Open)]);
                code.add(&[If(self::If::Ge, label(1)), Local(0), wrong]).mark(1).add(&[self.unmodelled(trace)]).end()
            }
            // The machine has no native libraries beside the system's. What follows a `=` is for the agent.
            "nativeAttachAgent" => {
                let none = Call(self.thrower(null, Some("agent is null".into())));
                let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
                let split = self.refer(call(VIRTUAL, "java/lang/String", "indexOf(I)I"));
                let part = self.refer(call(VIRTUAL, "java/lang/String", &format!("substring(II){TEXT}")));
                let there = self.there(0);
                let exists = self.unmodelled("an agent in a file that is there, on Android");
                let length = self.refer(call(VIRTUAL, "java/lang/String", "length()I"));
                let nobody = Some("Unable to start agent attach: No  callback found".into());
                let nobody = Call(self.thrower("java/io/IOException", nobody));
                let between = self.refer(Ref::Text(": dlopen failed: library \"".into()));
                let wrong = self.throws_around("java/io/IOException", "Unable to dlopen ", "\" not found");
                code.add(&[Local(0), If(self::If::Ne, label(0)), none]).mark(0);
                code.add(&[Local(0), Const('=' as i64), split, SetLocal(2), Local(2), If(self::If::Lt, label(1))]);
                code.add(&[Local(0), Const(0), Local(2), part, SetLocal(0)]).mark(1);
                code.add(&[Local(0), length, If(self::If::Ne, label(2)), nobody]).mark(2);
                code.add(&there).add(&[If(self::If::Eq, label(3)), exists]).mark(3);
                code.add(&[Local(0), between, concat, Local(0), concat, wrong]).end()
            }
            "allowHiddenApiReflectionFrom" => {
                let says = "Can't exempt class, process is not debuggable.";
                vec![Call(self.thrower(SECURITY, Some(says.into())))]
            }
            "setAllocTrackerStackDepth" => {
                let wrong = self.throws_around(RUNTIME_EXCEPTION, "Stack depth is invalid: ", "");
                code.add(&[Local(0), If(self::If::Lt, label(0)), Local(0), Const(MOST_CALLS)]);
                code.add(&[IfTwo(self::If::Gt, label(0)), Return]).mark(0).add(&[Local(0), shown, wrong]).end()
            }
            // Nothing is compiled here as far as Java can see, so no method has a place in a file.
            "getExecutableMethodFileOffsetsNative" => {
                let says = Some("Could not find mirror::Executable for supplied jobject".into());
                let none = Call(self.thrower(RUNTIME_EXCEPTION, says));
                code.add(&[Local(0), If(self::If::Ne, label(0)), none]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// The loaders above one, each after a `;`, or null if one of them is of a kind that ART doesn't know.
    fn parents_of_loader(&mut self) -> u32 {
        let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
        let parent = self.get("java/lang/ClassLoader", "parent", "Ljava/lang/ClassLoader;");
        let boot = self.refer(Ref::InstanceOf("java/lang/BootClassLoader".into()));
        let [none, next] = ["", ";"].map(|t| self.refer(Ref::Text(t.into())));
        let mut code = Code::new(&[none, SetLocal(1)]);
        for field in ["sharedLibraryLoaders", "sharedLibraryLoadersAfter"] {
            let of = self.get("dalvik/system/BaseDexClassLoader", field, "[Ljava/lang/ClassLoader;");
            let after = if field.ends_with("After") { 1 } else { 0 };
            let stop = self.unmodelled("the context of a loader with shared libraries, on Android");
            code.add(&[Local(0), of, If(self::If::Eq, label(after)), stop]).mark(after);
        }
        code.mark(2).add(&[Local(0), parent, SetLocal(0), Local(0), If(self::If::Eq, label(4))]);
        code.add(&[Local(0), boot, If(self::If::Ne, label(4))]);
        code.add(&[Local(0), Debugs(self::Debugs::Files), SetLocal(2), Local(2), If(self::If::Ge, label(3))]);
        code.add(&[Const(0), ReturnValue]).mark(3);
        code.add(&[Local(1), next, concat, Local(0), Local(2), Debugs(self::Debugs::Before), concat, SetLocal(1)]);
        let code = code.add(&[Goto(label(2))]).mark(4).add(&[Local(1), ReturnValue]).end();
        self.made("the parents of a loader, as ART writes them", 1, 3, code)
    }

    /// A thread's calls, each with the monitors that it holds, and the first with the one that the thread can't enter.
    fn trace_with_locks(&mut self) -> Vec<Ins> {
        const ELEMENT: &str = "dalvik/system/AnnotatedStackTraceElement";
        const OBJECT: &str = "Ljava/lang/Object;";
        const BLOCKED: i64 = 0x400;
        let object = self.refer(Ref::New("java/lang/Object".into()));
        let objects = self.refer(Ref::NewArray(format!("[{OBJECT}")));
        let ints = self.refer(Ref::NewArray("[I".into()));
        let trace = Call(self.trace_of_thread());
        // 1: what is told, 2: how the thread is, 3: what it is blocked by, 4: its trace, 5 and 6: its monitors and in which
        // call each is, 7: what this gives.
        let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
        code.mark(0).add(&[object, SetLocal(1), Local(1), Local(0), Snapshot, Local(1), NextTold]);
        code.add(&[If(self::If::Ne, label(1)), Const(0), ReturnValue]).mark(1);
        code.add(&[Local(1), NextTold, SetLocal(2), Local(1), NextTold, SetLocal(3)]);
        code.add(&[Local(1), NextTold, Pop(1), Local(1), NextTold, Pop(1)]);
        code.add(&[object, SetLocal(4), Local(0), Local(4), Local(1), Local(4), TraceTold, Const(-1), trace]);
        code.add(&[SetLocal(4), Local(1), NextTold, SetLocal(8), Local(8), objects, SetLocal(5), Local(8), ints]);
        code.add(&[SetLocal(6), Const(0), SetLocal(8)]).mark(2);
        code.add(&[Local(8), Local(5), Length, IfTwo(self::If::Ge, label(3)), Local(5), Local(8)]);
        code.add(&[Local(1), NextTold, PutElement(Element::Reference), Local(6), Local(8), Local(1), NextTold]);
        code.add(&[PutElement(Element::Int), Inc(8, 1), Goto(label(2))]).mark(3);
        code.add(&[Local(4), If(self::If::Ne, label(4)), Const(0), ReturnValue]).mark(4);
        let elements = self.refer(Ref::NewArray(format!("[L{ELEMENT};")));
        code.add(&[Local(4), Length, elements, SetLocal(7), Const(0), SetLocal(8)]).mark(5);
        code.add(&[Local(8), Local(4), Length, IfTwo(self::If::Ge, label(12))]);
        code.add(&[self.refer(Ref::New(ELEMENT.into())), SetLocal(9)]);
        code.add(&[Local(9), Local(4), Local(8), GetElement(Element::Reference)]);
        code.add(&[self.put(ELEMENT, "stackTraceElement", "Ljava/lang/StackTraceElement;")]);
        // How many are in this call, and then those.
        code.add(&[Const(0), SetLocal(10), Const(0), SetLocal(11)]).mark(6);
        let is_here = [Local(6), Local(11), GetElement(Element::Int), Local(8)];
        code.add(&[Local(11), Local(6), Length, IfTwo(self::If::Ge, label(8))]).add(&is_here);
        code.add(&[IfTwo(self::If::Ne, label(7)), Inc(10, 1)]).mark(7).add(&[Inc(11, 1), Goto(label(6))]).mark(8);
        code.add(&[Local(10), If(self::If::Eq, label(11)), Local(10), objects, SetLocal(12)]);
        code.add(&[Local(9), Local(12), self.put(ELEMENT, "heldLocks", &format!("[{OBJECT}"))]);
        // The one that it has had for longest is the first.
        code.add(&[Const(0), SetLocal(11)]).mark(9);
        code.add(&[Local(11), Local(6), Length, IfTwo(self::If::Ge, label(11))]).add(&is_here);
        code.add(&[IfTwo(self::If::Ne, label(10)), Inc(10, -1), Local(12), Local(10), Local(5), Local(11)]);
        code.add(&[GetElement(Element::Reference), PutElement(Element::Reference)]).mark(10);
        code.add(&[Inc(11, 1), Goto(label(9))]).mark(11);
        code.add(&[Local(8), If(self::If::Ne, label(13)), Local(2), Const(BLOCKED), Do(Ty::Int, self::Do::And)]);
        code.add(&[If(self::If::Eq, label(13)), Local(9), Local(3), self.put(ELEMENT, "blockedOn", OBJECT)]);
        code.mark(13).add(&[Local(7), Local(8), Local(9), PutElement(Element::Reference), Inc(8, 1)]);
        code.add(&[Goto(label(5))]).mark(12).add(&[Local(7), ReturnValue]).end()
    }

    /// All threads, as the debugger's tools read them: four numbers, and of each thread 18 bytes, the largest byte of a number
    /// first. Simple: one thread after the other, not all at one time.
    fn threads_for_a_debugger(&mut self) -> Vec<Ins> {
        const THREAD: &str = "java/lang/Thread";
        /// A tick of the system's clock for the time that threads ran, in nanoseconds.
        const TICK: i64 = 10_000_000;
        let byte = PutElement(Element::Byte);
        let put = {
            // An array, where in it, a number: gives the place after it.
            let mut code = Code::new(&[]);
            for shift in [24, 16, 8, 0] {
                code.add(&[Local(0), Local(1), Local(2), Const(shift), Do(Ty::Int, self::Do::Shr)]);
                code.add(&[byte, Inc(1, 1)]);
            }
            let code = code.add(&[Local(1), ReturnValue]).end();
            Call(self.made("the bytes of a number for Android's debugger", 3, 3, code))
        };
        let bytes = self.refer(Ref::NewArray("[B".into()));
        let object = self.refer(Ref::New("java/lang/Object".into()));
        let id = self.refer(call(VIRTUAL, THREAD, "threadId()J"));
        let is_daemon = self.refer(call(VIRTUAL, THREAD, "isDaemon()Z"));
        // 0: how many there are and then where in the array, 1: a thread, 2: the array, 3: the end, 4: how the thread is.
        let mut code = Code::new(&[Const(0), SetLocal(0), Const(0), SetLocal(1)]);
        code.mark(0).add(&[Local(1), ThreadAfter, SetLocal(1), Local(1), If(self::If::Eq, label(1)), Inc(0, 1)]);
        code.add(&[Goto(label(0))]).mark(1);
        code.add(&[Local(0), Const(18), Do(Ty::Int, self::Do::Mul), Const(4), Do(Ty::Int, self::Do::Add), bytes]);
        code.add(&[SetLocal(2), Local(2), Const(0), Const(4), byte, Local(2), Const(1), Const(18), byte]);
        code.add(&[Local(2), Const(2), Local(0), Const(8), Do(Ty::Int, self::Do::Shr), byte]);
        code.add(&[Local(2), Const(3), Local(0), byte, Const(4), SetLocal(0), Const(0), SetLocal(1)]).mark(2);
        code.add(&[Local(0), Local(2), Length, IfTwo(self::If::Ge, label(9))]);
        code.add(&[Local(1), ThreadAfter, SetLocal(1), Local(1), If(self::If::Eq, label(9))]);
        code.add(&[Local(2), Local(0), Local(1), ThreadNumber, put, SetLocal(0)]);
        code.add(&[object, SetLocal(4), Local(4), Local(1), Snapshot, Local(4), NextTold, SetLocal(5)]);
        code.add(&[Local(5), If(self::If::Eq, label(3)), Local(4), NextTold, SetLocal(5)]);
        // Blocked by a monitor, asleep, running; or it waits.
        for (next, (bit, says)) in (4..).zip([(0x400, 3), (0x40, 2), (0x4, 1)]) {
            code.add(&[Local(5), Const(bit), Do(Ty::Int, self::Do::And), If(self::If::Eq, label(next))]);
            code.add(&[Const(says), SetLocal(5), Goto(label(3))]).mark(next);
        }
        code.add(&[Const(4), SetLocal(5)]).mark(3).add(&[Local(2), Local(0), Local(5), byte, Inc(0, 1)]);
        code.add(&[Local(2), Local(0), Sys(Call_::Me), Local(1), ThreadNumber, Do(Ty::Int, self::Do::Add), Const(1)]);
        code.add(&[Do(Ty::Int, self::Do::Sub), put, SetLocal(0), Local(2), Local(0), Local(1), id]);
        code.add(&[Spent { bytes: false }, ConstWide(TICK), Do(Ty::Long, self::Do::Div), Convert(Ty::Long, Ty::Int)]);
        // Simple: none of it was the kernel's time.
        code.add(&[put, SetLocal(0), Local(2), Local(0), Const(0), put, SetLocal(0)]);
        code.add(&[Local(2), Local(0), Local(1), is_daemon, byte, Inc(0, 1), Goto(label(2))]);
        code.mark(9).add(&[Local(2), ReturnValue]).end()
    }
}
