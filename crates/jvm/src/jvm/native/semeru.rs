//! What only the class library of a JDK with OpenJ9 asks of its JVM, as IBM's Semeru has it: some of its `Thread`, `Class`,
//! `ClassLoader`, `Throwable` and `Reference` is OpenJ9's own, and the JDK starts in another way. What it shares with
//! HotSpot's library is in the other files.

use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::plain;
use crate::jvm::modules::Told;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::*;
use crate::jvm::resolve::{ABSTRACT, STATIC};
use crate::jvm::{About, ClassLibrary, Collects, Do, Element, If, Ins, Jvm, Ref, Thread, Trouble, Ty};
use determino_base::strict_math::Function;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashSet};
use Ins::*;

const CLASS: &str = "java/lang/Class";
const LOADER: &str = "java/lang/ClassLoader";
const INTERNALS: &str = "java/lang/J9VMInternals";
const HELPERS: &str = "com/ibm/jit/JITHelpers";
const VM: &str = "com/ibm/oti/vm/VM";
const METHOD: &str = "java/lang/reflect/Method";
const CONSTRUCTOR: &str = "java/lang/reflect/Constructor";
const FIELD: &str = "java/lang/reflect/Field";
const REFERENCE: &str = "java/lang/ref/Reference";
const FINAL: &str = "java/lang/ref/FinalReference";
const VIRTUAL_THREAD: &str = "java/lang/VirtualThread";
const CONTINUATION: &str = "jdk/internal/vm/Continuation";
const ELEMENT: &str = "java/lang/StackTraceElement";
const OBJECT: &str = "Ljava/lang/Object;";
const OF_CLASS: &str = "Ljava/lang/Class;";
const OF_LOADER: &str = "Ljava/lang/ClassLoader;";

/// The words that its library knows for what a thread does, beside those of this machine, which are HotSpot's.
const STATES: [(i64, i64); 8] = [
    (RUNNABLE, 1),
    (BLOCKED, 2),
    (IN_WAIT, 4),
    (SLEEPING, 8),
    (ENDED, 0x20),
    (IN_TIMED_WAIT, 0x40),
    (PARKED, 0x80),
    (PARKED_TIMED, 0x100),
];
const ENDED: i64 = 2;

/// Methods that are native in HotSpot's library, and Java code in OpenJ9's, which runs then. Not `Class.getPrimitiveClass`:
/// it gives the same, but its code asks for the hash of a text, and the first call comes while `String` is initialized.
pub(super) fn is_java_there(class: &str, method: &str) -> bool {
    let name = method.split('(').next().unwrap_or(method);
    match class {
        "java/lang/reflect/Array" => name.starts_with("get") || name.starts_with("set"),
        "java/lang/Object" => matches!(name, "clone" | "hashCode" | "wait"),
        "java/lang/System" => name == "identityHashCode",
        CLASS => matches!(
            name,
            "getConstantPool"
                | "getModifiers"
                | "getRawAnnotations"
                | "getRawTypeAnnotations"
                | "getSigners"
                | "getSuperclass"
                | "isHidden"
                | "isInterface"
        ),
        THREAD => matches!(
            name,
            "start0"
                | "interrupt0"
                | "clearInterruptEvent"
                | "setPriority0"
                | "setNativeName"
                | "getStackTrace0"
                | "sleep"
        ),
        _ => false,
    }
}

/// Beside the objects of a program: those with a finalizer that still has to run, each by a FinalReference to it, and the
/// one thread that runs it.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Finalizing {
    unfinalized: BTreeSet<i64>,
    thread: i64,
    /// It has taken something that it isn't through with.
    is_busy: bool,
}

impl Finalizing {
    pub(crate) fn objects(&self) -> impl Iterator<Item = i64> + '_ {
        self.unfinalized.iter().copied()
    }
}

/// The library's number for a program's own threads, of which it can have five kinds with the numbers after this one.
pub(super) const APPLICATION: i64 = 100;

/// What the code here asks of the JVM, with its operands on the stack.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Asks {
    /// A FinalReference stays until its object is found by nothing else.
    Keeps,
    /// And no longer.
    Drops,
    /// This Thread object is the one that runs finalizers.
    Finalizes,
    /// Whether it is that.
    IsFinalizer,
    Busy(bool),
    IsBusy,
    /// Whether finalizers run: `--finalization`.
    Finalization,
    /// Whether the JVM collects when its heap is full, and not only when it is asked to.
    Collects,
    /// Whether the JVM measures how long its threads wait.
    TimesWaits,
    /// A thread's number: which kind of thread it counts as for its processor time. And with a kind, to say so.
    Category,
    Categorize,
    /// A pool's number, and here whether it is after a collection: its limit, whether that is passed, how many times it was,
    /// and, with the bytes behind the number, to set it.
    Limit(bool),
    IsPassed(bool),
    TimesPassed(bool),
    Limits(bool),
    /// An object and a walker's flags: the frames of this thread, or of the continuation in the first operand if that isn't
    /// null, as an array of `StackWalker$StackFrameImpl`. The object keeps them until then.
    Frames,
    /// A place in a walk, whether classes are kept, and the object that keeps the walk: the frame there, made.
    Frame,
}

impl Thread {
    pub(crate) fn semeru(&mut self, jvm: &mut Jvm, asks: Asks) -> Result<(), Trouble> {
        match asks {
            Asks::Keeps => {
                let r = self.pop();
                jvm.finalizing.unfinalized.insert(r);
            }
            Asks::Drops => {
                let r = self.pop();
                jvm.finalizing.unfinalized.remove(&r);
            }
            Asks::Finalizes => jvm.finalizing.thread = self.pop(),
            Asks::IsFinalizer => {
                let t = self.pop();
                self.slots.push((t == jvm.finalizing.thread) as i64);
            }
            Asks::Busy(is) => jvm.finalizing.is_busy = is,
            Asks::Collects => self.slots.push((jvm.collects == Collects::Always) as i64),
            Asks::IsBusy => self.slots.push(jvm.finalizing.is_busy as i64),
            Asks::Finalization => self.slots.push(jvm.choices.finalization as i64),
            Asks::TimesWaits => self.slots.push(jvm.times_waits as i64),
            Asks::Category => {
                self.pop();
                let id = self.pop();
                self.slots.push(jvm.categories.get(&id).copied().unwrap_or(APPLICATION));
            }
            Asks::Categorize => {
                let kind = self.pop();
                self.pop();
                let id = self.pop();
                jvm.categories.insert(id, kind);
            }
            Asks::Limit(after) => {
                let pool = self.pop() as u32;
                self.push_of(true, jvm.limit(pool, after).bytes as i64);
            }
            Asks::IsPassed(after) => {
                let pool = self.pop() as u32;
                self.slots.push(jvm.passes(pool, after) as i64);
            }
            Asks::TimesPassed(after) => {
                let pool = self.pop() as u32;
                self.push_of(true, jvm.limit(pool, after).times as i64);
            }
            Asks::Limits(after) => {
                self.pop();
                let bytes = self.pop() as u64;
                let pool = self.pop() as u32;
                jvm.has_limit(pool, after, bytes);
            }
            Asks::Frames => {
                let (flags, key, continuation) = (self.pop(), self.pop(), self.pop());
                let all = flags & HIDDEN_FRAMES != 0 && flags & CALLERS_CLASS == 0;
                let walk = match continuation {
                    0 => self.walk(jvm, 0, 0, all),
                    c => jvm.walk_of(c, all),
                };
                let is_reflection = |m: &u32| {
                    let name = &jvm.methods[*m as usize].name;
                    let of = &jvm.classes[jvm.methods[*m as usize].class as usize];
                    let calls = jvm.class_names.get("jdk/internal/reflect/MethodAccessor");
                    let arguments = "java/lang/invoke/MethodHandle.invokeWithArguments(";
                    ["java/lang/reflect/Method.invoke(", arguments].iter().any(|n| name.starts_with(n))
                        || calls.is_some_and(|c| of.all.contains(c))
                };
                let shows = flags & (REFLECTIONS_FRAMES | HIDDEN_FRAMES) != 0;
                let frames: Vec<_> = walk.frames().filter(|f| shows || !is_reflection(&f.0)).collect();
                // Kept by the object, as a trace is by its exception, and gone with it.
                self.slots.push(frames.len() as i64);
                self.slots.push(flags & KEEPS_CLASSES);
                self.slots.push(key);
                jvm.traces.insert(key, frames);
                let m = jvm.walked_frames();
                self.call(jvm, m)?;
            }
            Asks::Frame => {
                let (key, keeps_classes, i) = (self.pop(), self.pop() != 0, self.pop() as usize);
                let Some((m, at)) = jvm.traces.get(&key).and_then(|frames| frames.get(i).copied()) else {
                    return Ok(crate::guest::stop("a frame of a walk that nothing keeps")?);
                };
                let m = jvm.walked_frame(m, at, keeps_classes);
                self.call(jvm, m)?;
            }
        }
        Ok(())
    }
}

const WALKED: &str = "java/lang/StackWalker$StackFrameImpl";

/// What a `StackWalker` is asked for.
const KEEPS_CLASSES: i64 = 1;
const REFLECTIONS_FRAMES: i64 = 2;
const HIDDEN_FRAMES: i64 = 4;
const CALLERS_CLASS: i64 = 32;

impl Jvm {
    /// The method that makes the array of the frames of a walk: how many there are, whether classes are kept, and the
    /// object that keeps the walk. One for all walks, which asks for each frame's own.
    fn walked_frames(&mut self) -> u32 {
        const NAME: &str = "the frames of a walk";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let array = self.refer(Ref::NewArray(format!("[L{WALKED};")));
        // Locals 3: the array; 4: the place.
        let mut code = Code::new(&[Local(0), array, SetLocal(3), Const(0), SetLocal(4)]);
        code.mark(0).add(&[Local(4), Local(0), IfTwo(self::If::Ge, label(1))]);
        code.add(&[Local(3), Local(4), Local(4), Local(1), Local(2), Semeru(Asks::Frame)]);
        code.add(&[PutElement(Element::Reference), Inc(4, 1), Goto(label(0))]);
        let code = code.mark(1).add(&[Local(3), ReturnValue]).end();
        self.made(NAME, 3, 5, code)
    }

    /// The method that makes the frame of a walk for this method at this instruction. A program that walks its stack
    /// again and again does so from the same places.
    fn walked_frame(&mut self, m: u32, at: u32, keeps_classes: bool) -> u32 {
        const FRAME: &str = WALKED;
        let key = format!("the frame of {m} at {at} of a walk, with classes: {keeps_classes}");
        if let Some(m) = self.method_names.get(key.as_str()) {
            return *m;
        }
        let new = self.refer(Ref::New(FRAME.into()));
        let told = self.frame_told(m, at);
        let of = self.methods[m as usize].clone();
        let member = self.member_of(&of).map(|m| (plain(&m.descriptor), m.sensitive));
        let (descriptor, asks_caller) = member.unwrap_or_default();
        let mut code = vec![new, SetLocal(0)];
        let texts = [
            ("className", Some(told.class)),
            ("methodName", Some(told.method)),
            ("methodSignature", Some(descriptor)),
            ("fileName", told.source),
            ("classLoaderName", told.app.then(|| "app".to_string())),
        ];
        for (field, text) in texts {
            let Some(text) = text else { continue };
            code.extend([Local(0), self.refer(Ref::Text(text)), self.put(FRAME, field, STRING)]);
        }
        if told.loader != 0 {
            let name = self.get(LOADER, "classLoaderName", STRING);
            code.extend([Local(0), Const(told.loader), name, self.put(FRAME, "classLoaderName", STRING)]);
        }
        let bytecode = of.bytecode.get(at as usize).map_or(0, |b| *b as i64);
        for (field, d, v) in [
            ("bytecodeIndex", "I", bytecode),
            ("lineNumber", "I", told.line),
            ("callerSensitive", "Z", asks_caller as i64),
        ] {
            code.extend([Local(0), Const(v), self.put(FRAME, field, d)]);
        }
        let class = Const(self.mirror(of.class));
        if keeps_classes {
            code.extend([Local(0), class, self.put(FRAME, "declaringClass", OF_CLASS)]);
        }
        if told.module.is_some() {
            let module = self.put(FRAME, "frameModule", "Ljava/lang/Module;");
            code.extend([Local(0), class, Modules(Told::Of), module]);
        }
        code.extend([Local(0), ReturnValue]);
        self.made_for(key, "a frame of a walk", 0, 1, code)
    }

    /// The JVM's call of `Thread.run`, or for its own thread what that does.
    pub(super) fn runs_semeru(&mut self) -> Ins {
        let run = self.runs_if_it_may("stopCalled");
        let finalizes = self.finalizes_semeru();
        let mut code = Code::new(&[Local(0), Semeru(Asks::IsFinalizer), If(self::If::Eq, label(0)), finalizes, Return]);
        let code = code.mark(0).add(&[Local(0), run, Return]).end();
        Call(self.made("the JVM's run of a thread", 1, 1, code))
    }

    /// All references that the collector has handed over, then one finalizer, and again: as OpenJ9's thread for that does
    /// it. A reference finds its queue by itself.
    fn finalizes_semeru(&mut self) -> Ins {
        const TO: &str = "Ljava/lang/ref/Reference;";
        let is_any = self.as_elsewhere(REFERENCE, "hasReferencePendingList()Z", 0);
        let take = self.as_elsewhere(REFERENCE, "getAndClearReferencePendingList()Ljava/lang/ref/Reference;", 0);
        let wait = self.as_elsewhere(REFERENCE, "waitForReferencePendingList()V", 0);
        let (follows, unlink) = (self.get(REFERENCE, "discovered", TO), self.put(REFERENCE, "discovered", TO));
        let (next, set_next) = (self.get(REFERENCE, "next", TO), self.put(REFERENCE, "next", TO));
        let (object, forget) = (self.get(REFERENCE, "referent", OBJECT), self.put(REFERENCE, "referent", OBJECT));
        let is_final = self.refer(Ref::InstanceOf(FINAL.into()));
        let enqueue = self.refer(call(SPECIAL, REFERENCE, "enqueueImpl()Z"));
        let run = self.refer(call(STATICALLY, INTERNALS, "runFinalize(Ljava/lang/Object;)V"));
        // Local 0: a reference. 1: the next. 2 and 3: the first and the last of those for finalizers. 4: an object.
        let mut code = Code::new(&[Const(0), SetLocal(2), Const(0), SetLocal(3)]);
        code.mark(0).add(&[is_any, If(self::If::Eq, label(5)), Semeru(Asks::Busy(true)), take, SetLocal(0)]).mark(1);
        code.add(&[Local(0), If(self::If::Eq, label(0)), Local(0), follows, SetLocal(1), Local(0), Const(0), unlink]);
        code.add(&[Local(0), is_final, If(self::If::Ne, label(2)), Local(0), enqueue, Pop(1), Goto(label(4))]).mark(2);
        // The last leads to itself.
        code.add(&[Local(0), Local(0), set_next, Local(2), If(self::If::Ne, label(3)), Local(0), SetLocal(2)]);
        code.add(&[Local(0), SetLocal(3), Goto(label(4))]).mark(3).add(&[Local(3), Local(0), set_next]);
        code.add(&[Local(0), SetLocal(3)]).mark(4).add(&[Local(1), SetLocal(0), Goto(label(1))]).mark(5);
        code.add(&[Local(2), If(self::If::Eq, label(8)), Local(2), SetLocal(0), Local(0), next, SetLocal(2)]);
        code.add(&[Local(2), Local(0), IfTwo(self::If::Ne, label(6)), Const(0), SetLocal(2)]).mark(6);
        code.add(&[Local(0), object, SetLocal(4), Local(0), Const(0), forget, Local(0), Semeru(Asks::Drops)]);
        code.add(&[Local(4), run, Const(0), SetLocal(4), Goto(label(0))]).mark(8);
        code.add(&[Semeru(Asks::Busy(false)), Const(0), SetLocal(0), wait, Goto(label(0))]);
        let code = code.end();
        Call(self.made("the JVM's thread for finalizers", 0, 5, code))
    }

    /// Starts that thread. It hands over references too, so without finalization none reaches its queue.
    pub(crate) fn starts_finalizer(&mut self) -> Ins {
        let name = "the JVM's start of its thread for finalizers";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let group = self.field_of(0xb2, THREAD, "systemThreadGroup", "Ljava/lang/ThreadGroup;");
        let init = "<init>(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;Ljava/lang/String;JZ)V";
        let init = self.refer(call(SPECIAL, THREAD, init));
        let called = self.refer(Ref::Text("Finalizer thread".into()));
        // The options may not have been given yet when this is made.
        let mut code = vec![Semeru(Asks::Finalization), If(self::If::Ne, 3), Return];
        code.extend([self.refer(Ref::New(THREAD.into())), SetLocal(0), Local(0), group, Const(0), called]);
        code.extend([ConstWide(0), Const(0), init, Local(0), Semeru(Asks::Finalizes), Local(0), Const(1)]);
        code.push(self.refer(call(VIRTUAL, THREAD, "setDaemon(Z)V")));
        code.extend([Local(0), self.refer(call(VIRTUAL, THREAD, "start()V")), Return]);
        Call(self.made(name, 0, 1, code))
    }

    /// Of the object in local 0, which has a finalizer. Simple: the collector's FinalReference to it, which HotSpot's library
    /// has too, takes room on the heap; OpenJ9 has a link in the object itself.
    pub(crate) fn keeps_finalizer(&mut self) -> Vec<Ins> {
        let new = self.refer(Ref::New(FINAL.into()));
        let init = "<init>(Ljava/lang/Object;Ljava/lang/ref/ReferenceQueue;)V";
        vec![new, Dup(1, 0), Dup(1, 0), Semeru(Asks::Keeps), Local(0), Const(0), self.refer(call(SPECIAL, FINAL, init))]
    }

    /// Waits until what the collector has found so far has been finalized, a second at most: the whole second if there is no
    /// thread for that. Simple: it looks each millisecond, and while it waits, an interrupt that came before is put aside.
    pub(crate) fn runs_finalizers(&mut self) -> Ins {
        let name = "the JVM's wait for finalizers";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let is_any = self.as_elsewhere(REFERENCE, "hasReferencePendingList()Z", 0);
        let sleep = self.as_elsewhere(THREAD, "sleepNanos0(J)V", 2);
        let interrupts = self.refer(call(VIRTUAL, THREAD, "interrupt()V"));
        let mut code = Code::new(&[Const(0), SetLocal(0), Const(0), SetLocal(1)]);
        code.mark(0);
        if self.choices.finalization {
            code.add(&[is_any, If(self::If::Ne, label(1)), Semeru(Asks::IsBusy), If(self::If::Eq, label(2))]);
        }
        code.mark(1).add(&[Local(0), Const(1000), IfTwo(self::If::Ge, label(2)), Inc(0, 1), ConstWide(1_000_000)]);
        code.add(&[sleep, Goto(label(0))]);
        let to = code.len();
        code.add(&[Pop(1), Const(1), SetLocal(1), Goto(label(0))]);
        code.mark(2).add(&[Local(1), If(self::If::Eq, label(3)), CurrentThread, interrupts]).mark(3).add(&[Return]);
        let m = self.made(name, 0, 2, code.end());
        self.methods[m as usize].handlers.push(Handler { from: 0, to, at: to, class: None });
        Call(m)
    }

    /// The Method or Constructor that the class in local 0 is in, or null. Simple: of two methods with the same name and
    /// parameters it is the first.
    fn enclosing_object(&mut self) -> Vec<Ins> {
        const TYPE: &str = "java/lang/invoke/MethodType";
        let begins = self.refer(call(VIRTUAL, "java/lang/String", "substring(II)Ljava/lang/String;"));
        let until = self.refer(call(VIRTUAL, "java/lang/String", "indexOf(I)I"));
        let from = "fromMethodDescriptorString(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;";
        let from = self.refer(call(STATICALLY, TYPE, from));
        let takes = self.refer(call(VIRTUAL, TYPE, "parameterArray()[Ljava/lang/Class;"));
        let (class, text) = (self.refer(Ref::Cast(CLASS.into())), self.refer(Ref::Cast("java/lang/String".into())));
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        let (next, find) = (self.next_method(), self.finds_member(CONSTRUCTOR));
        let loader = self.refer(call(SPECIAL, CLASS, "getClassLoader0()Ljava/lang/ClassLoader;"));
        let init = self.refer(Ref::Text("<init>".into()));
        let at = |i| [Local(1), Const(i), GetElement(Element::Reference)];
        let mut code = Code::new(&[Local(0), AboutClass(About::Enclosing), SetLocal(1), Local(1)]);
        code.add(&[If(self::If::Eq, label(0))]).add(&at(1)).add(&[If(self::If::Eq, label(0))]);
        code.add(&at(0)).add(&[class, SetLocal(2)]).add(&at(1)).add(&[text, SetLocal(3)]).add(&at(2));
        code.add(&[text, Local(0), loader, from, takes, SetLocal(4), init, Local(3), equals]);
        code.add(&[If(self::If::Ne, label(1)), Local(2), Local(3), Local(4), Const(0)]);
        code.add(&at(2)).add(&[text, Const(0)]).add(&at(2)).add(&[text, Const(b')' as i64), until, Const(1)]);
        code.add(&[Do(Ty::Int, self::Do::Add), begins, next, ReturnValue]).mark(1);
        code.add(&[Local(2), CheckClass, Const(0), MethodsOf(true), Const(0), Local(4), Const(0), find, ReturnValue]);
        code.mark(0).add(&[Const(0), ReturnValue]).end()
    }

    /// What stands in `threadStatus` for one of the states here.
    pub(super) fn as_status(&self, state: i64) -> i64 {
        let own = STATES.iter().find(|s| s.0 == state).filter(|_| self.has_semerus_library());
        own.map_or(state, |s| s.1)
    }

    /// The state here for what stands there.
    pub fn state_of_status(&self, status: i64) -> i64 {
        let own = STATES.iter().find(|s| s.1 == status).filter(|_| self.has_semerus_library());
        own.map_or(status, |s| s.0)
    }

    /// The first thread before `main`: the group "system", its own Thread, in whose constructor the JDK starts, and the end
    /// of that start. Its locals are those of `starts_the_jdk`.
    pub(super) fn starts_semeru(&mut self) -> Vec<Ins> {
        const OF_GROUP: &str = "Ljava/lang/ThreadGroup;";
        let main = self.refer(Ref::Text("main".into()));
        let mut code = vec![self.refer(Ref::Mirror(CLASS.into())), Pop(1)];
        // String's initializer asks it who calls, and it hashes texts in its own: so it has to begin first.
        code.extend([self.refer(Ref::Mirror(THREAD.into())), Pop(1)]);
        code.extend([self.refer(Ref::Mirror("jdk/internal/reflect/Reflection".into())), InitClass]);
        code.extend([self.refer(Ref::New(THREAD.into())), Dup(1, 0), SetLocal(0), SetCurrentThread]);
        code.extend([Local(0), ConstWide(1), self.put(THREAD, self.handle(), "J")]);
        code.extend([self.refer(Ref::New(GROUP.into())), Dup(1, 0), SetLocal(1)]);
        code.extend([self.refer(call(SPECIAL, GROUP, "<init>()V")), Local(1)]);
        code.push(self.field_of(0xb3, THREAD, "systemThreadGroup", OF_GROUP));
        code.extend([Local(0), main, Const(0), Const(5), Const(0)]);
        code.push(self.refer(call(SPECIAL, THREAD, "<init>(Ljava/lang/String;Ljava/lang/Object;IZ)V")));
        if let Some((first, next)) = self.flavour.thread_ids() {
            // 17's library counts itself, from 1.
            let is_17 = self.has_openj9s_thread();
            code.extend([Local(0), ConstWide(first - is_17 as i64), self.put(THREAD, "tid", "J")]);
            if is_17 {
                code.extend([ConstWide(next - 1), self.field_of(0xb3, THREAD, "tidCount", "J")]);
            }
        }
        code.extend(self.runnable());
        code.extend([Local(0), Const(1), self.put(THREAD, "started", "Z")]);
        code.extend(self.prepares_errors());
        code.push(self.refer(call(STATICALLY, INTERNALS, "completeInitialization()V")));
        // Its library doesn't start that thread. With collections only when they are asked for, the first does.
        code.extend([Semeru(Asks::Collects), If(self::If::Eq, code.len() as u32 + 3), self.starts_finalizer()]);
        code.extend([self.refer(Ref::Mirror("java/lang/invoke/MethodHandleNatives".into())), InitClass]);
        code.extend([self.field_of(0xb2, THREAD, "mainGroup", OF_GROUP), Dup(1, 0), SetLocal(1), SetLocal(2)]);
        code.extend([Const(0), SetLocal(3)]);
        code
    }

    /// Where a thread ends, which is in local 0: the library's code forgets its `eetop` and tells whoever joins it.
    pub(super) fn ends_semeru(&mut self) -> Vec<Ins> {
        let holder = self.holder();
        let clean = self.refer(call(STATICALLY, INTERNALS, "threadCleanup(Ljava/lang/Thread;)V"));
        vec![Local(0), holder, Const(self.as_status(ENDED)), self.put_status(), Local(0), clean, Return]
    }

    /// The code that another JDK's method of this name has, in a method of its own.
    pub(super) fn as_elsewhere(&mut self, class: &str, method: &str, arguments: u32) -> Ins {
        let name = format!("{class}.{method}, for OpenJ9's library");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let code = self.native_of(class, method).expect("it is here");
        Call(self.made(&name, arguments, arguments + 8, code))
    }

    /// Adds nothing: the loader on the stack, null for the one that OpenJ9's library has an object for and HotSpot's hasn't.
    fn real_loader(&mut self) -> Ins {
        let name = "the JVM's loader, null for its own";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let boot = self.field_of(0xb2, LOADER, "bootstrapClassLoader", OF_LOADER);
        let mut code = Code::new(&[Local(0), boot, IfTwo(self::If::Eq, label(0)), Local(0), ReturnValue]);
        let code = code.mark(0).add(&[Const(0), ReturnValue]).end();
        Call(self.made(name, 1, 1, code))
    }

    /// What OpenJ9's library calls the loader of a class: an object also for the JVM's own.
    fn loader_or_boot(&mut self) -> Ins {
        let name = "the JVM's loader of a class";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let boot = self.field_of(0xb2, LOADER, "bootstrapClassLoader", OF_LOADER);
        let of = self.refer(call(SPECIAL, CLASS, "getClassLoader0()Ljava/lang/ClassLoader;"));
        let mut code = Code::new(&[Local(0), If(self::If::Eq, label(1)), Local(0), of]);
        code.add(&[Dup(1, 0), If(self::If::Eq, label(0)), ReturnValue]).mark(0);
        let code = code.add(&[Pop(1), boot, ReturnValue]).mark(1).add(&[Const(0), ReturnValue]).end();
        Call(self.made(name, 1, 1, code))
    }

    /// The class in local 0 lies in an array that is on the stack.
    fn is_among(&self, code: &mut Code) -> Vec<Ins> {
        code.add(&[SetLocal(2), Local(2), If(self::If::Eq, label(2)), Const(0), SetLocal(3)]).mark(0);
        code.add(&[Local(3), Local(2), Length, IfTwo(self::If::Ge, label(2))]);
        code.add(&[Local(2), Local(3), GetElement(Element::Reference), Local(1), IfTwo(self::If::Eq, label(1))]);
        code.add(&[Inc(3, 1), Goto(label(0))]).mark(1).add(&[Const(1), ReturnValue]);
        std::mem::replace(code.mark(2).add(&[Const(0), ReturnValue]), Code::new(&[])).end()
    }

    /// Of an array of members in local 0: the first from the place in local 3 on with the name in local 1, if that isn't null,
    /// and the parameters in local 2, if they aren't. Or null.
    fn finds_member(&mut self, class: &str) -> Ins {
        let name = format!("the JVM's search for a {class}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        let next = [Inc(3, 1), Goto(label(0))];
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(3), Local(0), Length, IfTwo(self::If::Ge, label(9))]);
        code.add(&[Local(0), Local(3), GetElement(Element::Reference), SetLocal(4)]);
        if class != CONSTRUCTOR {
            code.add(&[Local(1), Local(4), self.get(class, "name", STRING), equals, If(self::If::Ne, label(1))]);
            code.add(&next).mark(1);
        }
        if class != FIELD {
            code.add(&[Local(4), self.get(class, "parameterTypes", "[Ljava/lang/Class;"), SetLocal(5)]);
            code.add(&[Local(5), Length, Local(2), Length, IfTwo(self::If::Eq, label(2))]).add(&next).mark(2);
            code.add(&[Const(0), SetLocal(6)]).mark(3);
            code.add(&[Local(6), Local(2), Length, IfTwo(self::If::Ge, label(5))]);
            code.add(&[Local(5), Local(6), GetElement(Element::Reference)]);
            code.add(&[Local(2), Local(6), GetElement(Element::Reference), IfTwo(self::If::Eq, label(4))]);
            code.add(&next).mark(4).add(&[Inc(6, 1), Goto(label(3))]).mark(5);
        }
        code.add(&[Local(4), ReturnValue]).mark(9).add(&[Const(0), ReturnValue]);
        let code = code.end();
        Call(self.made(&name, 4, 7, code))
    }

    /// The next method of the class in local 0 with the name in 1 and the parameters in 2, after the Method in 3 if there is
    /// one, or null. In 4 the parameters are as in a descriptor.
    fn next_method(&mut self) -> Ins {
        let name = "the JVM's search for the next method";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let (slot, find) = (self.get(METHOD, "slot", "I"), self.finds_member(METHOD));
        let hears = self.hearing();
        let mut code = Code::new(&[Local(0), CheckClass, Local(1), hears, Local(4), hears, MethodsNamed]);
        code.add(&[SetLocal(5), Const(0), SetLocal(6)]);
        code.add(&[Local(3), If(self::If::Eq, label(1))]).mark(0);
        code.add(&[Local(6), Local(5), Length, IfTwo(self::If::Ge, label(1))]);
        code.add(&[Local(5), Local(6), GetElement(Element::Reference), slot, Local(3), slot, Inc(6, 1)]);
        code.add(&[IfTwo(self::If::Ne, label(0))]).mark(1);
        let code = code.add(&[Local(5), Local(1), Local(2), Local(6), find, ReturnValue]).end();
        Call(self.made(name, 5, 7, code))
    }

    /// The method that the class in local 0 has or inherits with the name in 1 and the parameters in 2 and 3: from the classes
    /// above it first, then from any interface.
    fn inherited_method(&mut self) -> Ins {
        let name = "the JVM's search for a method, inherited ones too";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let m = self.made(name, 4, 8, vec![]);
        let next = self.next_method();
        let mut code = Code::new(&[Local(0), SetLocal(4)]);
        code.mark(0).add(&[Local(4), If(self::If::Eq, label(1))]);
        code.add(&[Local(4), Local(1), Local(2), Const(0), Local(3), next, SetLocal(5)]);
        code.add(&[Local(5), If(self::If::Ne, label(5))]);
        code.add(&[Local(4), Superclass, SetLocal(4), Goto(label(0))]).mark(1);
        code.add(&[Local(0), SetLocal(4)]).mark(2).add(&[Local(4), If(self::If::Eq, label(6))]);
        code.add(&[Local(4), AboutClass(About::Interfaces), SetLocal(6), Const(0), SetLocal(7)]).mark(3);
        code.add(&[Local(7), Local(6), Length, IfTwo(self::If::Ge, label(4))]);
        code.add(&[Local(6), Local(7), GetElement(Element::Reference), Local(1), Local(2), Local(3)]);
        code.add(&[Call(m), SetLocal(5)]);
        code.add(&[Inc(7, 1), Local(5), If(self::If::Eq, label(3)), Goto(label(5))]).mark(4);
        code.add(&[Local(4), Superclass, SetLocal(4), Goto(label(2))]).mark(5).add(&[Local(5), ReturnValue]);
        self.methods[m as usize].code = code.mark(6).add(&[Const(0), ReturnValue]).end();
        Call(m)
    }

    /// A class, those above it, and then the interfaces of all of them: its own as it names them, each before those that it
    /// extends, and then those that the class above has.
    fn walk_of_fields(&self, c: u32) -> Vec<u32> {
        let mut above = vec![];
        let mut next = Some(c);
        while let Some(k) = next {
            above.push(k);
            next = self.classes[k as usize].above;
        }
        let mut interfaces = vec![];
        for k in above.iter().rev() {
            let mut own = vec![];
            for i in self.classes[*k as usize].interfaces.iter() {
                self.adds_interfaces(*i, &interfaces, &mut own);
            }
            own.append(&mut interfaces);
            interfaces = own;
        }
        above.extend(interfaces);
        above
    }

    fn adds_interfaces(&self, i: u32, there: &[u32], to: &mut Vec<u32>) {
        if !there.contains(&i) && !to.contains(&i) {
            to.push(i);
            for above in self.classes[i as usize].interfaces.iter() {
                self.adds_interfaces(*above, there, to);
            }
        }
    }

    /// The method for [`Ins::InheritedFields`]: it gives an array of them all, or, with the name in local 0, the first.
    pub(crate) fn inherited_fields(&mut self, c: u32, named: bool) -> u32 {
        let what = if named { "search of an inherited field" } else { "inherited fields" };
        let name = format!("the JVM's {what} of {} ({c})", self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let is_public = |j: &Jvm, k: u32| {
            j.classes[k as usize].file.as_ref().map_or(0, |f| f.fields.iter().filter(|f| f.flags & 1 != 0).count())
        };
        let walk: Vec<_> =
            self.walk_of_fields(c).into_iter().map(|k| (k, is_public(self, k))).filter(|w| w.1 > 0).collect();
        let mut code = Code::new(&[]);
        if named {
            let find = self.finds_member(FIELD);
            for (k, _) in walk {
                let own = self.fields_of(k, true);
                code.add(&[
                    Call(own),
                    Local(0),
                    Const(0),
                    Const(0),
                    find,
                    Dup(1, 0),
                    If(self::If::Ne, label(0)),
                    Pop(1),
                ]);
            }
            code.add(&[Const(0)]).mark(0);
        } else {
            let all = walk.iter().map(|w| w.1 as i64).sum();
            code.add(&[Const(all), self.refer(Ref::NewArray(format!("[L{FIELD};")))]);
            let mut at = 0;
            for (k, n) in walk {
                let own = self.fields_of(k, true);
                code.add(&[Call(own), SetLocal(0)]);
                for i in 0..n as i64 {
                    let one = [Local(0), Const(i), GetElement(Element::Reference), PutElement(Element::Reference)];
                    code.add(&[Dup(1, 0), Const(at)]).add(&one);
                    at += 1;
                }
            }
        }
        let code = code.add(&[ReturnValue]).end();
        self.made(&name, named as u32, 1, code)
    }

    /// Puts the public methods that the class in local 0 has or inherits, the static ones or the others, into the array in
    /// local 1 from the place in local 2 on, or only counts them if that is null. Gives how many there are. One that a class
    /// below has as well is among them still: the library's code sorts those out. Those that it has by its interfaces alone
    /// come last. Without them the library passes over these interfaces.
    fn public_methods(&mut self, are_static: bool) -> Ins {
        let which = if are_static { "static" } else { "virtual" };
        let name = format!("the JVM's {which} methods of a class and those above it");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let flags = self.get(METHOD, "modifiers", "I");
        // Local 3: the class. 4: its methods. 5: which of them. 6: how many there were.
        let mut code = Code::new(&[Const(0), SetLocal(6), Local(0), SetLocal(3)]);
        code.mark(0).add(&[Local(3), If(self::If::Eq, label(6)), Local(3), CheckClass, Const(1), MethodsOf(false)]);
        code.add(&[SetLocal(4), Const(0), SetLocal(5)]).mark(1);
        code.add(&[Local(5), Local(4), Length, IfTwo(self::If::Ge, label(3))]);
        code.add(&[Local(4), Local(5), GetElement(Element::Reference), flags, Const(8), Do(Ty::Int, self::Do::And)]);
        let other = if are_static { self::If::Eq } else { self::If::Ne };
        code.add(&[If(other, label(2)), Local(1), If(self::If::Eq, label(5)), Local(1), Local(2), Local(6)]);
        code.add(&[Do(Ty::Int, self::Do::Add), Local(4), Local(5), GetElement(Element::Reference)]);
        code.add(&[PutElement(Element::Reference)]).mark(5).add(&[Inc(6, 1)]).mark(2);
        code.add(&[Inc(5, 1), Goto(label(1))]).mark(3).add(&[Local(3), If(self::If::Eq, label(4))]);
        code.add(&[Local(3), Superclass, SetLocal(3), Goto(label(0))]).mark(6);
        if !are_static {
            code.add(&[Local(0), MethodsOfInterfaces, SetLocal(4), Const(0), SetLocal(5), Goto(label(1))]);
        }
        let code = code.mark(4).add(&[Local(6), ReturnValue]).end();
        Call(self.made(&name, 3, 7, code))
    }

    /// The method for [`Ins::MethodsOfInterfaces`]: it gives an array of them. Where several interfaces have one that no other
    /// has again, it is the only default method, or else the first.
    pub(crate) fn methods_of_interfaces(&mut self, c: u32) -> u32 {
        let name = format!("the methods of {} ({c}) by its interfaces", self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        // Each public method of a class that isn't static, with its place among the public ones.
        let public = |k: u32| {
            let all = self.classes[k as usize].file.iter().flat_map(|f| &f.methods);
            let all = all.filter(|m| m.flags & 1 != 0 && !m.name.starts_with('<')).enumerate();
            let all = all.filter(|(_, m)| m.flags & STATIC == 0);
            all.map(|(i, m)| (i as i64, m.flags & ABSTRACT == 0, (m.name.clone(), m.descriptor.clone())))
                .collect::<Vec<_>>()
        };
        let mut had = HashSet::new();
        let mut next = Some(c);
        while let Some(k) = next {
            had.extend(public(k).into_iter().map(|m| m.2));
            next = self.classes[k as usize].above;
        }
        let mut interfaces = vec![];
        self.interfaces_of(c, &mut interfaces);
        let all: Vec<_> = interfaces.iter().flat_map(|k| public(*k).into_iter().map(|m| (*k, m))).collect();
        let is_last =
            |(k, m): &&(u32, (i64, bool, _))| !all.iter().any(|(o, n)| o != k && n.2 == m.2 && self.is_a(*o, *k));
        let mut found: Vec<(u32, i64)> = vec![];
        for (_, (.., which)) in &all {
            if had.insert(which.clone()) {
                let these: Vec<_> = all.iter().filter(|(_, m)| m.2 == *which).filter(is_last).collect();
                let mut defaults = these.iter().filter(|(_, m)| m.1);
                let one = defaults.next().filter(|_| defaults.next().is_none()).unwrap_or(&these[0]);
                found.push((one.0, one.1 .0));
            }
        }
        let mut code = Code::new(&[Const(found.len() as i64), self.refer(Ref::NewArray(format!("[L{METHOD};")))]);
        for k in interfaces {
            if found.iter().any(|f| f.0 == k) {
                code.add(&[Call(self.methods_of(k, false, true)), SetLocal(0)]);
            }
            for (at, (_, i)) in found.iter().enumerate().filter(|(_, f)| f.0 == k) {
                code.add(&[Dup(1, 0), Const(at as i64), Local(0), Const(*i), GetElement(Element::Reference)]);
                code.add(&[PutElement(Element::Reference)]);
            }
        }
        let code = code.add(&[ReturnValue]).end();
        self.made(&name, 0, 1, code)
    }

    fn or_no_such_field(&mut self, find: &[Ins]) -> Vec<Ins> {
        const MISSING: &str = "java/lang/NoSuchFieldException";
        let init = self.refer(call(SPECIAL, MISSING, "<init>(Ljava/lang/String;)V"));
        let mut code = Code::new(find);
        code.add(&[Dup(1, 0), If(self::If::Eq, label(0)), ReturnValue]).mark(0);
        code.add(&[Pop(1), self.refer(Ref::New(MISSING.into())), Dup(1, 0), Local(1), init, Throw]).end()
    }

    pub(super) fn semeru_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        match self.class_library {
            ClassLibrary::OpenJdk | ClassLibrary::Android => {
                return None;
            }
            ClassLibrary::Semeru => {}
        }
        match class {
            CLASS => self.semeru_class(method),
            THREAD => self.semeru_thread(method),
            HELPERS => self.jit_helpers(method),
            LOADER | "java/lang/VMAccess" => self.semeru_loader(method),
            INTERNALS | VM => self.semeru_internals(class, method),
            "jdk/internal/misc/Unsafe" => self.semeru_unsafe(class, method),
            // Of 17. Its compiler is asked, and nothing that a program sees says what it made of that.
            "java/lang/Compiler" => Some(match method.split_once('(')?.0 {
                "compileClassImpl" | "compileClassesImpl" => vec![Const(1), ReturnValue],
                "commandImpl" => {
                    vec![
                        Const(0),
                        self.refer(call(STATICALLY, "java/lang/Integer", "valueOf(I)Ljava/lang/Integer;")),
                        ReturnValue,
                    ]
                }
                "enable" | "disable" => vec![Return],
                _ => return None,
            }),
            _ => self.semeru_bean(class, method).or_else(|| self.semeru_other(class, method)),
        }
    }

    fn semeru_class(&mut self, method: &str) -> Option<Vec<Ins>> {
        let tell = |what| Some(vec![Local(0), AboutClass(what), ReturnValue]);
        let what = match method.split_once('(')?.0 {
            "getDeclaredClassesImpl" => About::Declared,
            "getDeclaringClassImpl" => About::Declaring,
            "getSimpleNameImpl" => About::SimpleName,
            "getGenericSignature" => About::Signature,
            "getRecordComponentsImpl" => About::Parts,
            "getDeclaredAnnotationsData" => About::Annotated,
            "isRecordImpl" => About::IsRecord,
            "isHiddenImpl" => About::Hidden,
            _ => return self.semeru_class_else(method),
        };
        tell(what)
    }

    fn semeru_class_else(&mut self, method: &str) -> Option<Vec<Ins>> {
        Some(match method.split_once('(')?.0 {
            "forNameImpl" => {
                let old = "forName0(Ljava/lang/String;ZLjava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Class;";
                let old = self.as_elsewhere(CLASS, old, 4);
                vec![Local(0), Local(1), Local(2), self.real_loader(), Const(0), old, ReturnValue]
            }
            // The JVM's own way to a class tells no loader of its package.
            "getPackage" => {
                let name = self.refer(call(VIRTUAL, CLASS, "getPackageName()Ljava/lang/String;"));
                let module = self.refer(call(VIRTUAL, CLASS, "getModule()Ljava/lang/Module;"));
                let boot = "getDefinedPackage(Ljava/lang/String;)Ljava/lang/Package;";
                let boot = self.refer(call(STATICALLY, "jdk/internal/loader/BootLoader", boot));
                let define = "definePackage(Ljava/lang/String;Ljava/lang/Module;)Ljava/lang/Package;";
                let define = self.refer(call(SPECIAL, LOADER, define));
                let real = self.real_loader();
                let mut code = Code::new(&[Local(0), IsArray, If(self::If::Ne, label(0))]);
                code.add(&[Local(0), IsPrimitive, If(self::If::Ne, label(0))]);
                code.add(&[Local(0), self.loader_or_boot(), real, SetLocal(1)]);
                code.add(&[Local(1), If(self::If::Eq, label(1)), Local(1), Local(0), name, Local(0), module]);
                code.add(&[define, ReturnValue]).mark(1).add(&[Local(0), name, boot, ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "getClassLoaderImpl" | "internalGetClassLoader" => vec![Local(0), self.loader_or_boot(), ReturnValue],
            "getPDImpl" => {
                let old = self.as_elsewhere(CLASS, "getProtectionDomain0()Ljava/security/ProtectionDomain;", 1);
                vec![Local(0), old, ReturnValue]
            }
            "getStackClass" => vec![Local(0), CallerAt, ReturnValue],
            // With the flag SUPER, which only `accessFlags` tells.
            "getModifiersImpl" => {
                vec![Local(0), Modifiers, Local(0), AboutClass(About::Super), Do(Ty::Int, self::Do::Or), ReturnValue]
            }
            "getNestHostImpl" => vec![Local(0), HostOf, ReturnValue],
            "getNestMembersImpl" => vec![Local(0), HostOf, AboutClass(About::Nest), ReturnValue],
            "arrayTypeImpl" => vec![Local(0), Const(0), ArrayOfClass, ClassOf, ReturnValue],
            "getDeclaredFieldsImpl" => vec![Local(0), CheckClass, Const(0), FieldsOf, ReturnValue],
            "getDeclaredMethodsImpl" => vec![Local(0), CheckClass, Const(0), MethodsOf(false), ReturnValue],
            "getDeclaredConstructorsImpl" => vec![Local(0), CheckClass, Const(0), MethodsOf(true), ReturnValue],
            "getConstructorsImpl" => vec![Local(0), CheckClass, Const(1), MethodsOf(true), ReturnValue],
            m @ ("getDeclaredConstructorImpl" | "getConstructorImpl") => {
                let public = Const((m == "getConstructorImpl") as i64);
                let find = self.finds_member(CONSTRUCTOR);
                let all = [Local(0), CheckClass, public, MethodsOf(true), Const(0), Local(1), Const(0)];
                [&all[..], &[find, ReturnValue]].concat()
            }
            "getDeclaredFieldImpl" => {
                let find = self.finds_member(FIELD);
                let all = [Local(0), CheckClass, Const(0), FieldsOf, Local(1), Const(0), Const(0), find];
                self.or_no_such_field(&all)
            }
            "getFieldsImpl" => vec![Local(0), CheckClass, InheritedFields { named: false }, ReturnValue],
            "getFieldImpl" => self.or_no_such_field(&[Local(1), Local(0), CheckClass, InheritedFields { named: true }]),
            "getDeclaredMethodImpl" => {
                vec![Local(0), Local(1), Local(2), Local(4), Local(3), self.next_method(), ReturnValue]
            }
            "getMethodImpl" => vec![Local(0), Local(1), Local(2), Local(3), self.inherited_method(), ReturnValue],
            "isClassADeclaredClass" | "isClassAnEnclosedClass" => {
                // By name: whether the others that it names are there isn't looked at. All texts here are interned.
                let intern = "intern()Ljava/lang/String;";
                let intern = self.refer(call(VIRTUAL, "java/lang/String", intern));
                let name = self.refer(call(VIRTUAL, CLASS, "getName()Ljava/lang/String;"));
                let mut code = Code::new(&[Local(0), Local(1), name, intern, SetLocal(1)]);
                let names = if method == "isClassADeclaredClass" { About::DeclaredNames } else { About::InnerNames };
                code.add(&[AboutClass(names)]);
                self.is_among(&mut code)
            }
            "getEnclosingObject" => self.enclosing_object(),
            "permittedSubclassesImpl" => {
                vec![Local(0), AboutClass(About::PermittedNames), ReturnValue]
            }
            "isCircularDeclaringClass" => vec![Const(0), ReturnValue],
            "isSealed" => vec![Local(0), AboutClass(About::IsSealed), ReturnValue],
            "getEnclosingObjectClass" => {
                let mut code = Code::new(&[Local(0), AboutClass(About::Enclosing), SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Eq, label(0)), Local(1), Const(0), GetElement(Element::Reference)]);
                code.add(&[self.refer(Ref::Cast(CLASS.into())), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "allocateAndFillArray" => vec![Local(0), Local(1), ArrayOfClass, ReturnValue],
            m @ ("getVirtualMethodCountImpl" | "getStaticMethodCountImpl") => {
                let all = self.public_methods(m.contains("Static"));
                vec![Local(0), Const(0), Const(0), all, ReturnValue]
            }
            m @ ("getVirtualMethodsImpl" | "getStaticMethodsImpl") => {
                let all = self.public_methods(m.contains("Static"));
                vec![Local(0), Local(1), Local(2), all, Pop(1), Const(1), ReturnValue]
            }
            _ => return None,
        })
    }

    fn semeru_thread(&mut self, method: &str) -> Option<Vec<Ins>> {
        Some(match method {
            "startImpl()V" => {
                let mut code = self.threads_native(THREAD, "start0()V")?;
                let at = code.iter().position(|i| *i == Spawn).expect("it starts one") - 1;
                code.splice(at..at, [Local(0), Const(1), self.put(THREAD, "started", "Z")]);
                // The Java code before it lets one pass that has ended.
                let again = Some("Thread already started".into());
                let again = Call(self.thrower("java/lang/IllegalThreadStateException", again));
                let mut all = Code::new(&[Local(0), self.get(THREAD, "started", "Z")]);
                all.add(&[If(self::If::Eq, label(0)), again]).mark(0).add(&code).end()
            }
            "start0()V" | "interrupt0()V" => return None,
            "sleepImpl(JI)V" => {
                let nanos = self.as_elsewhere(THREAD, "sleepNanos0(J)V", 2);
                let mut code = Code::new(&[LocalWide(0), ConstWide(MOST_MILLIS), Compare(Ty::Long, 0)]);
                code.add(&[If(self::If::Le, label(0)), ConstWide(MOST_MILLIS), SetLocalWide(0)]).mark(0);
                // From 21 on the Java code before it looks at them.
                if self.has_openj9s_thread() {
                    let [negative, odd] = ["timeout value is negative", "nanosecond timeout value out of range"]
                        .map(|t| Call(self.thrower("java/lang/IllegalArgumentException", Some(t.into()))));
                    code.add(&[LocalWide(0), ConstWide(0), Compare(Ty::Long, 0), If(self::If::Ge, label(1)), negative]);
                    code.mark(1).add(&[Local(2), If(self::If::Lt, label(2)), Local(2), Const(1_000_000)]);
                    code.add(&[IfTwo(self::If::Lt, label(3))]).mark(2).add(&[odd]).mark(3);
                }
                code.add(&[LocalWide(0), ConstWide(1_000_000), Do(Ty::Long, self::Do::Mul)]);
                code.add(&[Local(2), Convert(Ty::Int, Ty::Long), Do(Ty::Long, self::Do::Add), nanos, Return]).end()
            }
            "interruptImpl()V" if self.has_openj9s_thread() => {
                vec![Local(0), Const(1), self.put(THREAD, "interrupted", "Z"), Local(0), Interrupt, Return]
            }
            "interruptImpl()V" => vec![Local(0), Interrupt, Return],
            "interruptedImpl()Z" if self.has_openj9s_thread() => {
                let clear = self.put(THREAD, "interrupted", "Z");
                let mut code = Code::new(&[CurrentThread, self.get(THREAD, "interrupted", "Z"), Dup(1, 0)]);
                code.add(&[If(self::If::Eq, label(0)), CurrentThread, Const(0), clear, ClearInterrupt]);
                code.mark(0).add(&[ReturnValue]).end()
            }
            "interruptedImpl()Z" => {
                let mut code = Code::new(&[CurrentCarrier, self.get(THREAD, "interrupted", "Z")]);
                code.add(&[ClearInterrupt, ReturnValue]).end()
            }
            "stopImpl(Ljava/lang/Throwable;)V" => {
                let mut code = Code::new(&[Local(0), CurrentCarrier, IfTwo(self::If::Ne, label(0)), Local(1), Throw]);
                // It may stand still.
                let wakes = [Local(0), Local(1), ThrowInto, Pop(1), Local(0), Suspend(false), Return];
                code.mark(0).add(&wakes).end()
            }
            "suspendImpl()V" => vec![Local(0), Suspend(true), Return],
            "resumeImpl()V" => vec![Local(0), Suspend(false), Return],
            "isInterruptedImpl()Z" => vec![Local(0), self.get(THREAD, "interrupted", "Z"), ReturnValue],
            // Whoever drives decides who goes on.
            "onSpinWait()V" => vec![Return],
            "setNameImpl(JLjava/lang/String;)V" | "setPriorityNoVMAccessImpl(JI)V" => vec![Return],
            "getStackTraceImpl()Ljava/lang/Throwable;" if self.has_openj9s_thread() => {
                let new = self.refer(Ref::New("java/lang/Throwable".into()));
                vec![new, SetLocal(1), Local(1), Local(0), Const(0), Const(0), Look, Pop(1), Local(1), ReturnValue]
            }
            "getStackTraceImpl()Ljava/lang/Throwable;" => {
                let new = self.refer(Ref::New("java/lang/Throwable".into()));
                // Of a virtual one: what its carrier is in for it.
                let is_virtual = self.refer(Ref::InstanceOf(VIRTUAL_THREAD.into()));
                let carrier = self.get(VIRTUAL_THREAD, "carrierThread", "Ljava/lang/Thread;");
                let cont = self.get(VIRTUAL_THREAD, "cont", &format!("L{CONTINUATION};"));
                let mut code = Code::new(&[new, SetLocal(1), Const(0), SetLocal(2), Local(0), is_virtual]);
                code.add(&[If(self::If::Eq, label(0)), Local(0), cont, SetLocal(2), Local(0), carrier, SetLocal(0)]);
                code.add(&[Local(0), If(self::If::Eq, label(1))]).mark(0);
                code.add(&[Local(1), Local(0), Local(2), Const(0), Look, Pop(1)]).mark(1);
                code.add(&[Local(1), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// Its library looks into the JVM's own memory with these. Here each is asked for what it is after.
    fn jit_helpers(&mut self, method: &str) -> Option<Vec<Ins>> {
        Some(match method.split_once('(')?.0 {
            "getSuperclass" => vec![Local(1), Superclass, ReturnValue],
            "isArray" => vec![Local(1), ClassOf, IsArray, ReturnValue],
            "is32Bit" => vec![Const(0), ReturnValue],
            "isBigEndian" => vec![Const(self.byte_order().is_big() as i64), ReturnValue],
            "javaLangClassJ9ClassOffset" => vec![Const(0), ReturnValue],
            "getNumBitsInReferenceField" | "getNumBitsInDescriptionWord" => vec![Const(32), ReturnValue],
            "getNumBytesInReferenceField" | "getNumBytesInDescriptionWord" => vec![Const(4), ReturnValue],
            "getNumBytesInJ9ObjectHeader" => vec![Const(4), ReturnValue],
            "getJ9ClassFromClass64" => vec![Local(1), Const(0), ReturnWide],
            "getClassFromJ9Class64" => vec![Local(1), ReturnValue],
            // Then the Java code goes on by itself.
            "transformedEncodeUTF16Big" | "transformedEncodeUTF16Little" => vec![Const(0), ReturnValue],
            _ => return None,
        })
    }

    fn semeru_loader(&mut self, method: &str) -> Option<Vec<Ins>> {
        let hears = self.hearing();
        let boot = "findBootstrapClass(Ljava/lang/String;)Ljava/lang/Class;";
        Some(match method.split_once('(')?.0 {
            "initAnonClassLoader" => vec![Return],
            "isVerboseImpl" => vec![Const(0), ReturnValue],
            "foundJavaAssertOption" => vec![Const(self.choices.asserts.said as i64), ReturnValue],
            "getStackClassLoader" => vec![Local(0), CallerAt, self.loader_or_boot(), ReturnValue],
            "defineClassImpl" => {
                let real = self.real_loader();
                let old = self.defines([0, 1, 2, 3, 4, 5]);
                let old = Call(self.made("the JVM's definition of a class, for OpenJ9's library", 6, 7, old));
                [&[Local(0), real][..], &[1, 2, 3, 4, 5].map(Local), &[old, ReturnValue]].concat()
            }
            "defineClassImpl1" => {
                let old = self.loader_native("defineClass0")?;
                let old = self.made("the JVM's definition of a hidden class, for OpenJ9's library", 10, 11, old);
                let mut code =
                    vec![Local(0), self.real_loader(), Local(1), Local(2), Local(3), Const(0), Local(3), Length];
                code.extend([Local(4), Local(5), Local(6), Local(7), Call(old), ReturnValue]);
                code
            }
            "findLoadedClassImpl" => {
                let (real, boot) = (self.real_loader(), self.as_elsewhere(LOADER, boot, 1));
                let mut code = Code::new(&[Local(1), If(self::If::Eq, label(1))]);
                code.add(&[Local(0), real, If(self::If::Eq, label(0))]);
                code.add(&[Local(1), hears, Local(0), LoadedBy(false), ReturnValue]).mark(0);
                code.add(&[Local(1), boot, ReturnValue]).mark(1).add(&[Const(0), ReturnValue]).end()
            }
            // No library is looked for: what is native in the JDK is here.
            "loadLibraryWithPath" if method.ends_with(")[B") => vec![Const(0), ReturnValue],
            "getInternalConstantPoolFromClass" => vec![Local(1), ReturnValue],
            "findClassOrNull" => {
                let (real, boot) = (self.real_loader(), self.as_elsewhere(LOADER, boot, 1));
                let load = self.refer(call(VIRTUAL, LOADER, "loadClass(Ljava/lang/String;)Ljava/lang/Class;"));
                let mut code = Code::new(&[Local(1), real, If(self::If::Eq, label(0))]);
                code.add(&[Local(1), Local(0), load, ReturnValue]);
                code.mark(0).add(&[Local(0), boot, ReturnValue]).end()
            }
            _ => return None,
        })
    }

    fn semeru_internals(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        Some(match method.split_once('(')?.0 {
            // The JVM puts these there itself. Nobody looks at the places in its memory.
            "<clinit>" if class == VM => {
                let compact = Const(self.strings_are_compact() as i64);
                let mut code = vec![compact, self.field_of(0xb3, class, "J9_STRING_COMPRESSION_ENABLED", "Z")];
                let sizes = [("ADDRESS_SIZE", self.width.address()), ("FJ9OBJECT_SIZE", 4)];
                for (name, n) in sizes {
                    code.extend([Const(n), self.field_of(0xb3, class, name, "I")]);
                }
                let numbers = ["BOOT", "PLATFORM", "APP"];
                for (n, name) in (1..).zip(numbers) {
                    let name = format!("J9_CLASSLOADER_TYPE_{name}");
                    code.extend([Const(n), self.field_of(0xb3, class, &name, "I")]);
                }
                if self.byte_order().is_big() {
                    code.extend([Const(1), self.field_of(0xb3, class, "IS_BIG_ENDIAN", "Z")]);
                }
                code.push(Return);
                code
            }
            // A class stands for its constants here, so nothing has to say where they are.
            "getConstantPoolFromAnnotationBytes" => {
                let of = self.as_elsewhere(CLASS, "getConstantPool()Ljdk/internal/reflect/ConstantPool;", 1);
                vec![Local(0), of, ReturnValue]
            }
            "getVMArgsImpl" => self.arguments_of_semeru(),
            "initializeClassLoader" | "dumpString" | "prepareClassImpl" => vec![Return],
            "initialize" if class == INTERNALS => vec![Local(0), InitClass, Return],
            "identityHashCode" | "fastIdentityHashCode" => vec![Local(0), IdentityHash, ReturnValue],
            "getSuperclass" => vec![Local(0), Superclass, ReturnValue],
            "globalGC" | "localGC" => return self.collector_native("java/lang/Runtime", "gc()V"),
            "getInterfaces" => vec![Local(0), AboutClass(About::Interfaces), ReturnValue],
            "primitiveClone" => self.objects_native("java/lang/Object", "clone()Ljava/lang/Object;")?,
            "getStackTrace" => {
                let init = self.refer(call(SPECIAL, ELEMENT, "<init>()V"));
                let mut code = Code::new(&[Local(0), TraceLength, SetLocal(2)]);
                code.add(&[Local(2), self.refer(Ref::NewArray(format!("[L{ELEMENT};"))), SetLocal(3)]).mark(0);
                code.add(&[Local(2), If(self::If::Le, label(1)), Inc(2, -1), Local(3), Local(2)]);
                code.add(&[self.refer(Ref::New(ELEMENT.into())), Dup(1, 0), init]);
                code.add(&[PutElement(Element::Reference), Goto(label(0))]).mark(1);
                code.add(&[Local(3), Local(0), TraceElements, Local(3), ReturnValue]).end()
            }
            "newInstance" => vec![Local(0), InitClass, Local(0), NewOfClass, ReturnValue],
            "newInstanceImpl" => {
                // What the constructor throws isn't wrapped.
                let of = "getDeclaredConstructor([Ljava/lang/Class;)Ljava/lang/reflect/Constructor;";
                let of = self.refer(call(VIRTUAL, CLASS, of));
                let (c, slot) = (self.get(CONSTRUCTOR, "clazz", OF_CLASS), self.get(CONSTRUCTOR, "slot", "I"));
                let mut code = vec![Local(0), Const(0), of, SetLocal(1), Const(0), Const(0)];
                code.extend([Local(1), c, Local(1), slot, Invoker, ReturnValue]);
                code
            }
            "getClassNameImpl" => {
                let name = self.put(CLASS, "classNameString", STRING);
                vec![Local(0), Local(0), ClassName, Dup(1, 0), SetLocal(2), name, Local(2), ReturnValue]
            }
            "getStackClass" => vec![Local(0), CallerAt, ReturnValue],
            "getStackClassLoader" => vec![Local(0), CallerAt, self.loader_or_boot(), ReturnValue],
            "isBootstrapClassLoader" => {
                let mut code = Code::new(&[Local(0), self.real_loader(), If(self::If::Eq, label(0))]);
                code.add(&[Const(0), ReturnValue]).mark(0).add(&[Const(1), ReturnValue]).end()
            }
            m if m.starts_with("isJ") || m == "isStartFlightRecordingSpecified" => vec![Const(0), ReturnValue],
            _ => return None,
        })
    }

    /// Some names of `Unsafe`'s that HotSpot's hasn't: of an object where that says a reference, and what it knows as constants.
    fn semeru_unsafe(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, takes) = method.split_once('(')?;
        let value = match name {
            "addressSize0" => self.width.address(),
            "pageSize" => self.system.page(&self.architecture),
            "unalignedAccess0" => 1,
            "isBigEndian0" => self.byte_order().is_big() as i64,
            "isWritebackEnabled" => 0,
            "allocateDBBMemory" => {
                let old = self.refer(call(VIRTUAL, class, "allocateMemory(J)J"));
                return Some(vec![Local(0), LocalWide(1), old, ReturnWide]);
            }
            "freeDBBMemory" => {
                let old = self.refer(call(VIRTUAL, class, "freeMemory(J)V"));
                return Some(vec![Local(0), LocalWide(1), old, Return]);
            }
            _ if name.contains("Object") && takes.starts_with("Ljava/lang/Object;J") => {
                return self.native_of(class, &format!("{}({takes}", name.replace("Object", "Reference")));
            }
            _ => return None,
        };
        Some(vec![Const(value), ReturnValue])
    }

    fn semeru_other(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let short = method.split_once('(')?.0;
        Some(match (class, short) {
            // It writes no dumps, as with `-Xdump:none`.
            ("com/ibm/jvm/Dump", "queryDumpOptionsImpl") => vec![self.refer(Ref::Text(String::new())), ReturnValue],
            ("java/lang/Object", "waitImpl") => {
                // Simple: what is less than a millisecond counts as one.
                let wait = self.as_elsewhere(class, "wait0(J)V", 3);
                let nanos = Some("nanosecond timeout value out of range".into());
                let nanos = Call(self.thrower("java/lang/IllegalArgumentException", nanos));
                let mut code = Code::new(&[Local(3), If(self::If::Eq, label(0))]);
                code.add(&[LocalWide(1), ConstWide(0), Compare(Ty::Long, 0), If(self::If::Lt, label(0))]);
                code.add(&[Local(3), If(self::If::Lt, label(1)), Local(3), Const(1_000_000)]);
                code.add(&[IfTwo(self::If::Lt, label(2))]).mark(1).add(&[nanos]).mark(2);
                code.add(&[LocalWide(1), ConstWide(1), Do(Ty::Long, self::Do::Add), SetLocalWide(1)]).mark(0);
                code.add(&[Local(0), LocalWide(1), wait, Return]).end()
            }
            ("java/lang/Object", "hashCode") => vec![Local(0), IdentityHash, ReturnValue],
            ("java/lang/Throwable", "fillInStackTrace") => {
                let mut code = Code::new(&[Local(0), self.get(class, "disableWritableStackTrace", "Z")]);
                code.add(&[If(self::If::Ne, label(0)), Local(0), Local(0), self.put(class, "walkback", OBJECT)]);
                code.add(&[Local(0), Const(0), self.put(class, "stackTrace", &format!("[L{ELEMENT};"))]);
                code.add(&[Local(0), Trace, Pop(1)]).mark(0).add(&[Local(0), ReturnValue]).end()
            }
            ("java/lang/System", "getSysPropBeforePropertiesInitialized") => {
                let version = match self.here.get("os_version") {
                    Some(v) => v.clone(),
                    None => OF_LINUX[2].1.into(),
                };
                let encoding = self.letters();
                let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), self.refer(Ref::Text(version))]);
                code.add(&[ReturnValue]).mark(0).add(&[Local(0), Const(2), IfTwo(self::If::Gt, label(1))]);
                code.add(&[self.refer(Ref::Text(encoding)), ReturnValue]).mark(1);
                code.add(&[Const(0), ReturnValue]).end()
            }
            ("java/lang/System", "setFieldImpl") => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                let mut code = Code::new(&[Local(0), intern, SetLocal(0)]);
                let all =
                    [("in", "java/io/InputStream"), ("out", "java/io/PrintStream"), ("err", "java/io/PrintStream")];
                for (i, (name, d)) in (0..).zip(all) {
                    let put = self.field_of(0xb3, class, name, &format!("L{d};"));
                    code.add(&[Local(0), self.refer(Ref::Text(name.into())), IfTwo(self::If::Ne, label(i))]);
                    code.add(&[Local(1), self.refer(Ref::Cast(d.into())), put, Return]).mark(i);
                }
                code.add(&[Return]).end()
            }
            ("java/lang/System", "rasInitializeVersion" | "startSNMPAgent") => vec![Return],
            (REFERENCE, "getImpl") => vec![Local(0), self.get(class, "referent", OBJECT), ReturnValue],
            (REFERENCE, "refersTo") => self.collector_native(class, "refersTo0(Ljava/lang/Object;)Z")?,
            (REFERENCE, "reprocess") => vec![Return],
            ("java/lang/reflect/Array", "newArrayImpl") => {
                self.classes_native(class, "newArray(Ljava/lang/Class;I)Ljava/lang/Object;")?
            }
            // The class, how many lengths there are, and those with the last one first.
            ("java/lang/reflect/Array", "multiNewArrayImpl") => {
                let nested = self.nested_arrays();
                let nested = Call(self.made("the JVM's array of arrays, for OpenJ9's library", 2, 3, nested));
                let lengths = self.refer(Ref::NewArray("[I".into()));
                let mut code = Code::new(&[Local(1), lengths, SetLocal(3), Const(0), SetLocal(4)]);
                code.mark(0).add(&[Local(4), Local(1), IfTwo(self::If::Ge, label(1)), Local(3), Local(4), Local(2)]);
                code.add(&[Local(1), Local(4), Do(Ty::Int, self::Do::Sub), Const(-1), Do(Ty::Int, self::Do::Add)]);
                code.add(&[GetElement(Element::Int), PutElement(Element::Int), Inc(4, 1), Goto(label(0))]).mark(1);
                code.add(&[Local(0), Local(3), nested, ReturnValue]).end()
            }
            ("java/security/AccessController", "initializeInternal") => vec![Return],
            // That is AIX's.
            ("sun/nio/ch/PollsetSelectorFeature", "isNativePollsetAvailable") => vec![Const(0), ReturnValue],
            // Its class library asks with 1 or 2 frames of its own to leave out.
            ("java/security/AccessController", "getAccSnapshot") => {
                let of = ("inheritedAccessControlContext", "Ljava/security/AccessControlContext;");
                let context = self.get(THREAD, of.0, of.1);
                let mut code = Code::new(&[Local(1), If(self::If::Ne, label(0)), Local(0), Const(2)]);
                code.add(&[
                    IfTwo(self::If::Eq, label(1)),
                    CurrentThread,
                    context,
                    AccessSnapshot(1, false),
                    ReturnValue,
                ]);
                code.mark(1).add(&[CurrentThread, context, AccessSnapshot(2, false), ReturnValue]);
                code.mark(0).add(&[CurrentThread, context, AccessSnapshot(2, true), ReturnValue]).end()
            }
            ("java/security/AccessController", "getCallerPD") => vec![CallersDomain(2), ReturnValue],
            ("java/lang/StrictMath", _) => {
                let f = Function::named(method)?;
                let first: &[Ins] = &[LocalWide(0), LocalWide(2)];
                [&first[..f.takes()], &[Exact(f), ReturnWide]].concat()
            }
            ("java/lang/invoke/MethodHandleNatives", "markClassForMemberNamePruning") => vec![Return],
            ("com/ibm/oti/reflect/AnnotationParser", name) => {
                let of = match method.split_once('(')?.1.split_once(')')?.0 {
                    "Ljava/lang/reflect/Field;" => FIELD,
                    "Ljava/lang/reflect/Method;" => METHOD,
                    "Ljava/lang/reflect/Constructor;" => CONSTRUCTOR,
                    OF_CLASS if name == "getAnnotationsDataImpl" => {
                        return Some(vec![Local(0), AboutClass(About::Annotated), ReturnValue])
                    }
                    OBJECT if name == "getConstantPool" => return self.constant_pool(),
                    _ => return None,
                };
                let field = match name {
                    "getAnnotationsData" => "annotations",
                    "getParameterAnnotationsData" => "parameterAnnotations",
                    "getDefaultValueData" => "annotationDefault",
                    _ => return None,
                };
                vec![Local(0), self.get(of, field, "[B"), ReturnValue]
            }
            ("java/lang/Access", "getConstantPool") if method.contains("Class;)") => {
                let of = self.as_elsewhere(CLASS, "getConstantPool()Ljdk/internal/reflect/ConstantPool;", 1);
                vec![Local(1), of, ReturnValue]
            }
            ("java/lang/Access", "getConstantPool") => return self.constant_pool(),
            ("com/ibm/oti/shared/Shared", name) if name.starts_with("is") => vec![Const(0), ReturnValue],
            ("java/lang/ref/Finalizer", "runFinalizationImpl") => vec![self.runs_finalizers(), Return],
            // Simple: whoever asks doesn't wait for the thread that puts references into their queues.
            (REFERENCE, "waitForReferenceProcessingImpl") => vec![Const(0), ReturnValue],
            ("java/lang/StackWalker", name @ ("walkWrapperImpl" | "walkContinuationImpl")) => {
                let walk = "walkImpl(Ljava/util/function/Function;J)Ljava/lang/Object;";
                let walk = self.refer(call(STATICALLY, class, walk));
                let holder = self.refer(Ref::NewArray("[Ljava/lang/Object;".into()));
                let of = if name == "walkWrapperImpl" { Const(0) } else { Local(2) };
                let function = if name == "walkWrapperImpl" { Local(2) } else { Local(1) };
                // An array with that of the frames, and one with the number of the next one.
                let mut code = vec![Const(2), holder, SetLocal(3), Local(3), Const(0), of, Local(3), Local(0)];
                code.extend([Semeru(Asks::Frames), PutElement(Element::Reference), Local(3), Const(1), Const(1)]);
                code.extend([self.refer(Ref::NewArray("[I".into())), PutElement(Element::Reference), function]);
                code.extend([Local(3), Const(0), walk, ReturnValue]);
                code
            }
            ("java/lang/StackWalker", "getImpl") => {
                let frame = self.refer(Ref::Cast("java/lang/StackWalker$StackFrameImpl".into()));
                let part = |i| [Local(0), Const(i), GetElement(Element::Reference)];
                let mut code = Code::new(&part(0));
                code.add(&[SetLocal(2)]).add(&part(1)).add(&[SetLocal(3), Local(3), Const(0)]);
                code.add(&[GetElement(Element::Int), SetLocal(4), Local(4), Local(2), Length]);
                code.add(&[IfTwo(self::If::Ge, label(0)), Local(3), Const(0), Local(4), Const(1)]);
                code.add(&[Do(Ty::Int, self::Do::Add), PutElement(Element::Int)]);
                code.add(&[Local(2), Local(4), GetElement(Element::Reference), frame, ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            ("com/ibm/oti/reflect/TypeAnnotationParser", "getTypeAnnotationsDataImpl") => {
                let (of, bytes) = match method.contains("Class;)") {
                    true => (CLASS, "getRawTypeAnnotations()[B"),
                    false if method.contains("Field;)") => (FIELD, "getTypeAnnotationBytes0()[B"),
                    false => ("java/lang/reflect/Executable", "getTypeAnnotationBytes0()[B"),
                };
                self.native_of(of, bytes)?
            }
            // No checkpoint is made here of a process, and none restored: as without the options for it.
            ("openj9/internal/criu/InternalCRIUSupport", name) if name.starts_with("is") && name.ends_with("Impl") => {
                vec![Const(0), ReturnValue]
            }
            (
                "openj9/internal/criu/InternalCRIUSupport",
                "getProcessRestoreStartTimeImpl" | "getLastRestoreTimeImpl",
            ) => {
                // It was never kept in a file, to go on from there.
                vec![ConstWide(-1), ReturnWide]
            }
            ("openj9/internal/criu/InternalCRIUSupport", "getCheckpointRestoreNanoTimeDeltaImpl") => {
                vec![Const(0), ReturnWide]
            }
            // The object of a continuation stands for its frames as well. 1 in its state: it has begun. 2: it is through.
            (CONTINUATION, "enterImpl") => {
                let scope = self.get(CONTINUATION, "scope", "Ljdk/internal/vm/ContinuationScope;");
                let (state, begins) = (self.get(CONTINUATION, "state", "J"), self.put(CONTINUATION, "state", "J"));
                let enter = self.refer(call(STATICALLY, CONTINUATION, &format!("enter(L{CONTINUATION};)V")));
                let is_virtual = self.refer(Ref::InstanceOf("java/lang/VirtualThread$VThreadContinuation".into()));
                // The thread's cache of scoped values and the one kept here change places at both ends.
                let cache = |f: fn(&mut Self, &str, &str, &str) -> Ins, on: &mut Self| {
                    f(on, CONTINUATION, "scopedValueCache", "[Ljava/lang/Object;")
                };
                let (kept, keeps) = (cache(Self::get, self), cache(Self::put, self));
                let swap = [Local(0), ScopedCache, Local(0), kept, SetScopedCache, keeps];
                let mut code = Code::new(&swap);
                code.add(&[Local(0), Local(0), scope, Local(0), is_virtual, EnterContinuation]);
                code.add(&[Local(0), state, ConstWide(0), Compare(Ty::Long, 0), If(self::If::Ne, label(0))]);
                code.add(&[Local(0), ConstWide(1), begins, Local(0), enter, Goto(label(1))]).mark(0);
                code.add(&[Local(0), Thaw]).mark(1);
                let ended = [Local(0), state, ConstWide(1), Compare(Ty::Long, 0), If(self::If::Eq, label(2))];
                code.add(&[LeaveContinuation]).add(&swap).add(&ended).add(&[Const(1), ReturnValue]);
                code.mark(2).add(&[Const(0), ReturnValue]).end()
            }
            (CONTINUATION, "yieldImpl") => {
                let ends = self.put(CONTINUATION, "state", "J");
                let mut code = Code::new(&[Local(0), If(self::If::Eq, label(0)), Continuation, ConstWide(3), ends]);
                code.add(&[Const(1), ReturnValue]).mark(0).add(&[Continuation, Freeze, Const(1), ReturnValue]).end()
            }
            (CONTINUATION, "isPinnedImpl") => {
                // By HotSpot's numbers: 2 it asked not to be put away, 3 a native method is among its frames, 4 a monitor.
                let mut code = Code::new(&[Refusal, SetLocal(0)]);
                for (n, (theirs, own)) in (0..).zip([(2, 3), (3, 1), (4, 2)]) {
                    code.add(&[Local(0), Const(theirs), IfTwo(self::If::Ne, label(n)), Const(own), ReturnValue])
                        .mark(n);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            ("openj9/internal/criu/InternalCRIUSupport", "getCRaCCheckpointToDirImpl") => vec![Const(0), ReturnValue],
            // There is no OpenSSL on this machine. Then the JDK's Java code does the work.
            ("jdk/crypto/jniprovider/NativeCrypto", "loadCrypto") => vec![ConstWide(-1), Const(0), ReturnWide],
            ("jdk/crypto/jniprovider/NativeCrypto", name) if name.starts_with("is") => vec![Const(0), ReturnValue],
            _ => return None,
        })
    }

    /// Of a class in local 0, or of the pool that is one here.
    fn constant_pool(&mut self) -> Option<Vec<Ins>> {
        self.classes_native(CLASS, "getConstantPool()Ljdk/internal/reflect/ConstantPool;")
    }
}

const MOST_MILLIS: i64 = i64::MAX / 1_000_000 - 1;
