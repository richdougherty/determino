//! What the JDK's native methods do, each a list of the interpreter's own instructions, and how a JVM starts. They go by
//! class, name and signature, for all JDKs together (see `jvm/version.rs`); one that isn't here stops the run by its name. A
//! few of the JDK's methods with a body are here too, and say why.

mod beans;
pub(crate) mod files;
pub(crate) mod invoke;
pub(crate) mod net;
pub(crate) mod processes;
pub(crate) mod reflect;
pub(crate) mod windows;

use crate::jvm::classfile::Const as Constant;
use crate::jvm::layout::Width;
use crate::jvm::link::{call, types, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::plain;
use crate::jvm::modules::Told;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::reflect::Told as OfMember;
use crate::jvm::{About, Do, Element, Handler, If, Ins, Jvm, Now, Ref, Swapping, Ty, Until};
use crate::memory::hotspot::Stays;
use crate::memory::{Order, Swaps};
use crate::os::start;
use crate::os::sys::Sys as Kernel;
use crate::os::system::System;
use std::collections::BTreeMap;
use Ins::*;

const THREAD: &str = "java/lang/Thread";
const HOLDER: &str = "java/lang/Thread$FieldHolder";
const GROUP: &str = "java/lang/ThreadGroup";
const STRING: &str = "Ljava/lang/String;";

/// What the JVM says of itself and of the machine it is on: the emulated one, never the one this runs on.
const JVM_PROPERTIES: [(&str, &str); 9] = [
    ("java.home", "/jdk"),
    ("java.vm.specification.name", "Java Virtual Machine Specification"),
    ("java.vm.specification.vendor", "Oracle Corporation"),
    ("java.vm.info", "mixed mode, sharing"),
    ("java.vm.compressedOopsMode", "Zero based"),
    ("java.library.path", ""),
    ("sun.boot.library.path", "/jdk/lib"),
    ("sun.nio.MaxDirectMemorySize", "-1"),
    ("jdk.debug", "release"),
];

/// Where Windows looks for libraries: beside the program, in its own folders, and where one is.
const LIBRARIES: &str = r"C:\jdk\bin;C:\Windows\Sun\Java\bin;C:\Windows\system32;C:\Windows;.";

/// By the names that `SystemProps.Raw` has for their numbers. Those differ between versions and vendors, who add some.
/// A name that a JDK doesn't have is left out.
const PLATFORM_PROPERTIES: [(&str, &str); 14] = [
    ("display_language", "en"),
    ("file_separator", "/"),
    ("line_separator", "\n"),
    ("path_separator", ":"),
    ("stderr_encoding", "UTF-8"),
    ("stdout_encoding", "UTF-8"),
    ("sun_cpu_endian", "little"),
    ("sun_io_unicode_encoding", "UnicodeLittle"),
    ("sun_jnu_encoding", "UTF-8"),
    ("file_encoding", "UTF-8"),
    ("native_encoding", "UTF-8"),
    ("user_dir", "/"),
    ("user_home", "/"),
    ("user_name", "user"),
];

const OF_LINUX: [(&str, &str); 3] = [("java_io_tmpdir", "/tmp"), ("os_name", "Linux"), ("os_version", "6.18.44")];
const OF_MAC: [(&str, &str); 3] =
    [("java_io_tmpdir", crate::os::system::MAC_TEMPORARY), ("os_name", "Mac OS X"), ("os_version", "26.0")];

/// Its users' folders are where the disk here has them, too. Its own letters are those of western Europe in a byte each,
/// but the console has UTF-8, as code page 65001: letters that Cp1252 hasn't are seen, too.
const OF_WINDOWS: [(&str, &str); 13] = [
    ("file_encoding", "Cp1252"),
    ("native_encoding", "Cp1252"),
    ("stdin_encoding", "UTF-8"),
    ("file_separator", "\\"),
    ("java_io_tmpdir", "C:\\Users\\user\\AppData\\Local\\Temp\\"),
    ("line_separator", "\r\n"),
    ("os_name", "Windows 11"),
    ("os_version", "10.0"),
    ("path_separator", ";"),
    ("sun_jnu_encoding", "Cp1252"),
    ("sun_os_patch_level", ""),
    ("user_dir", "C:\\"),
    ("user_home", "C:\\Users\\user"),
];

/// What is said to be free of a heap without a limit.
const SPARE: i64 = 128 << 20;

// What `threadStatus` holds, in the bits of JVMTI's thread states: alive is 1, terminated 2.
const RUNNABLE: i64 = 0x1 | 0x4;
const BLOCKED: i64 = 0x1 | 0x400;
/// Alive, and waits; then without or with an end to it.
const WAITS: i64 = 0x1 | 0x80;
const IN_WAIT: i64 = WAITS | 0x10 | 0x100;
const IN_TIMED_WAIT: i64 = WAITS | 0x20 | 0x100;
const PARKED: i64 = WAITS | 0x10 | 0x200;
const PARKED_TIMED: i64 = WAITS | 0x20 | 0x200;
const SLEEPING: i64 = WAITS | 0x20 | 0x40;

fn about(method: &str) -> Option<About> {
    Some(match method {
        "getInterfaces0()[Ljava/lang/Class;" => About::Interfaces,
        "getDeclaredClasses0()[Ljava/lang/Class;" => About::Declared,
        "getDeclaringClass0()Ljava/lang/Class;" => About::Declaring,
        "getEnclosingMethod0()[Ljava/lang/Object;" => About::Enclosing,
        "getSimpleBinaryName0()Ljava/lang/String;" => About::SimpleName,
        "getGenericSignature0()Ljava/lang/String;" => About::Signature,
        "getPermittedSubclasses0()[Ljava/lang/Class;" => About::Permitted,
        "getRecordComponents0()[Ljava/lang/reflect/RecordComponent;" => About::Parts,
        "getRawAnnotations()[B" => About::Annotated,
        "getRawTypeAnnotations()[B" => About::Typed,
        "isRecord0()Z" => About::IsRecord,
        "getClassAccessFlagsRaw0()I" => About::Flags,
        _ => return None,
    })
}

impl Jvm {
    pub(crate) fn get(&mut self, class: &str, name: &str, descriptor: &str) -> Ins {
        self.field_of(0xb4, class, name, descriptor)
    }

    pub(crate) fn put(&mut self, class: &str, name: &str, descriptor: &str) -> Ins {
        self.field_of(0xb5, class, name, descriptor)
    }

    pub(crate) fn field_of(&mut self, op: u8, class: &str, name: &str, descriptor: &str) -> Ins {
        let (class, name, descriptor) = (class.into(), name.into(), descriptor.into());
        self.refer(Ref::Field { op, class, name, descriptor })
    }

    /// Between a deadline and the wait for it.
    fn waits_by_length(&self) -> &'static [Ins] {
        match self.system {
            System::Linux => &[],
            System::Mac => &[AsLength],
            System::Windows => &[],
        }
    }

    /// `System.nanoTime` as HotSpot has it on macOS: it never says less than it has said, to any thread. So whenever time
    /// has gone on it swaps in the new one, and that is a barrier.
    fn nanos_on_mac(&mut self) -> u32 {
        let name = "the JVM's nanoTime";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let mut code = Code::new(&[Now(self::Now::Nanos), SetLocal(0)]);
        code.add(&[GetStatic(crate::jvm::collect::TIME, Order::Plain, Element::Wide), Pop(1), SetLocal(1)]);
        code.add(&[Local(0), Local(1), IfTwo(self::If::Gt, label(0)), Local(1), Const(0), ReturnWide]).mark(0);
        code.add(&[Local(1), Local(0), SwapTime, SetLocal(2), Local(2), Local(1), IfTwo(self::If::Eq, label(1))]);
        code.add(&[Local(2), Const(0), ReturnWide]).mark(1).add(&[Local(0), Const(0), ReturnWide]);
        self.made(name, 0, 3, code.end())
    }

    /// Sleeps so many nanoseconds, a long, by the wall clock, and looks afterwards whether it was long enough.
    fn sleeps_on_mac(&mut self) -> u32 {
        let name = "the JVM's sleep";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let (nanos, less) = (Call(self.nanos_on_mac()), Do(Ty::Long, self::Do::Sub));
        let interrupted = self.get(THREAD, "interrupted", "Z");
        let mut code = Code::new(&[nanos, SetLocalWide(2)]);
        code.mark(0).add(&[Local(0), If(self::If::Le, label(1)), CurrentCarrier, interrupted]);
        code.add(&[If(self::If::Ne, label(1)), Local(0), Until(self::Until::Sleep), AsLength, Sleep]);
        code.add(&[nanos, SetLocalWide(4), LocalWide(0), LocalWide(4), LocalWide(2), less, less, SetLocalWide(0)]);
        code.add(&[LocalWide(4), SetLocalWide(2), Goto(label(0))]).mark(1).add(&[Return]);
        self.made(name, 2, 6, code.end())
    }

    /// The methods that threads begin in. The first thread does what HotSpot does before `main`: the two thread
    /// groups, its own Thread object, and the three phases of the JDK's start.
    pub(crate) fn begin(&mut self) {
        // Another has the monitor: it says so of itself while it waits.
        let mut code = Code::new(&[]);
        if self.version.queues_for_monitors() {
            self.unless_it_leaves(&mut code, label(0));
            self.tries_and_leaves(&mut code, 0, 1);
            code.add(&[Entered, Return]).mark(0).add(&self.status(BLOCKED)).add(&Self::counts(false));
            code.add(&[Local(0), TryAgain(false), If(self::If::Eq, label(3)), Entered, Goto(label(4))]).mark(3);
        } else {
            code.add(&self.status(BLOCKED)).add(&Self::counts(false));
        }
        code.add(&[Local(0), EnterBlocked]).mark(4).add(&self.over()).add(&[Return]);
        self.blocked = self.made("the JVM's wait for a monitor", 1, 1, code.end());

        // Where a thread ends, as HotSpot has it: whoever joins it waits on its monitor.
        let mut end = vec![Local(0), self.refer(call(SPECIAL, THREAD, "exit()V")), Local(0), Enter, Local(0)];
        end.extend([self.get(THREAD, "holder", "Ljava/lang/Thread$FieldHolder;"), Const(2)]);
        end.extend([self.put(HOLDER, "threadStatus", "I"), Local(0), ConstWide(0), self.put(THREAD, "eetop", "J")]);
        let notify = Call(self.notify(true));
        end.extend([Local(0), notify, Local(0), Leave, Return]);
        let end = self.made("the JVM's end of a thread", 1, 1, end);
        // What is thrown meanwhile goes no further than to a line of the JVM's own.
        let uncaught = self.refer(call(VIRTUAL, THREAD, "dispatchUncaughtException(Ljava/lang/Throwable;)V"));
        let string = "java/lang/String";
        let (value, coder) = (self.get(string, "value", "[B"), self.get(string, "coder", "B"));
        let mut code = vec![Local(0), Local(1), uncaught, Return, SetLocal(1), Local(0)];
        code.extend([self.get(THREAD, "name", "Ljava/lang/String;"), SetLocal(2), Local(2), Local(2), value]);
        code.extend([Local(2), coder, Intern, Local(1), Uncaught, Return]);
        let uncaught = self.made("the JVM's call of a handler for what nothing took", 2, 3, code);
        self.methods[uncaught as usize].handlers.push(Handler { from: 0, to: 3, at: 4, class: None });
        let uncaught = Call(uncaught);

        let run = self.refer(call(VIRTUAL, THREAD, "run()V"));
        let code = vec![Local(0), run, Goto(7), SetLocal(1), Local(0), Local(1), uncaught, Local(0), Call(end), Return];
        let m = self.made("the JVM's call of a thread", 1, 2, code);
        self.methods[m as usize].handlers.push(Handler { from: 0, to: 2, at: 3, class: None });

        // When `main` is through, its thread waits for the others, then under a new Thread object runs the hooks, and ends
        // the process. Local 0 is the group, 1 the status: 1 if `main` threw.
        let named = "<init>(Ljava/lang/ThreadGroup;Ljava/lang/String;)V";
        let mut code = vec![Last, self.refer(Ref::New(THREAD.into())), Dup(1, 0), SetLocal(2), SetCurrentThread];
        code.extend([Local(2), ConstWide(1), self.put(THREAD, "eetop", "J"), Local(2), Local(0)]);
        code.extend([self.refer(Ref::Text("DestroyJavaVM".into())), self.refer(call(SPECIAL, THREAD, named))]);
        code.extend(self.status(RUNNABLE));
        code.push(self.refer(call(STATICALLY, "java/lang/Shutdown", "shutdown()V")));
        code.extend([Local(1), Sys(crate::os::sys::Sys::End), Return]);
        let last = self.made("the JVM's end", 2, 3, code);

        let mut code = vec![self.refer(Ref::Mirror("java/lang/Class".into())), Pop(1)];
        code.extend([self.refer(Ref::New(THREAD.into())), Dup(1, 0), SetLocal(0), SetCurrentThread]);
        code.extend([self.refer(Ref::New(GROUP.into())), Dup(1, 0), SetLocal(1)]);
        code.push(self.refer(call(SPECIAL, GROUP, "<init>()V")));
        code.extend([self.refer(Ref::New(GROUP.into())), Dup(1, 0), Local(1), self.refer(Ref::Text("main".into()))]);
        code.push(self.refer(call(SPECIAL, GROUP, "<init>(Ljava/lang/ThreadGroup;Ljava/lang/String;)V")));
        code.extend([
            Dup(1, 0),
            SetLocal(1),
            SetLocal(2),
            Const(0),
            SetLocal(3),
            Local(0),
            ConstWide(1),
            self.put(THREAD, "eetop", "J"),
        ]);
        code.extend([Local(0), Local(1), self.refer(Ref::Text("main".into()))]);
        code.push(self.refer(call(SPECIAL, THREAD, "<init>(Ljava/lang/ThreadGroup;Ljava/lang/String;)V")));
        code.extend(self.runnable());
        // The shared secrets of reflection are told here.
        code.extend([self.refer(Ref::Mirror("java/lang/reflect/Method".into())), InitClass]);
        // Its class above, Reference, has to be there before the first phase asks for it.
        code.extend([self.refer(Ref::Mirror("java/lang/ref/Finalizer".into())), InitClass]);
        code.push(self.refer(call(STATICALLY, "java/lang/System", "initPhase1()V")));
        code.extend(self.prepares_errors());
        for c in ["MethodHandle", "MemberName", "MethodHandleNatives"] {
            code.extend([self.refer(Ref::Mirror(format!("java/lang/invoke/{c}"))), InitClass]);
        }
        // The modules, then the loader of the program's classes.
        code.extend([Const(1), Const(1), self.refer(call(STATICALLY, "java/lang/System", "initPhase2(ZZ)I")), Pop(1)]);
        code.push(self.refer(call(STATICALLY, "java/lang/System", "initPhase3()V")));
        if self.version.starts_continuations() {
            code.extend([self.refer(Ref::Mirror("jdk/internal/vm/Continuation".into())), InitClass]);
        }
        let from = code.len() as u32;
        if self.java_loads {
            // As the launcher does it, which for a jar looks into its manifest.
            let check = "checkAndLoadMain(ZILjava/lang/String;)Ljava/lang/Class;";
            let check = self.refer(call(STATICALLY, "sun/launcher/LauncherHelper", check));
            let what = self.refer(Ref::Main);
            let mode = if self.main.ends_with(".jar") { 2 } else { 1 };
            code.extend([Const(1), Const(mode), what, check, SetLocal(1), Local(1), InitClass]);
            code.extend([Const(0), self.refer(Ref::Arguments), Local(1), CallMain]);
        } else {
            code.extend([Const(0), self.refer(Ref::Arguments), self.refer(Ref::MainMethod)]);
        }
        let to = code.len() as u32;
        code.extend([Goto(to + 7), SetLocal(1), Const(1), SetLocal(3), Local(0), Local(1), uncaught]);
        code.extend([Local(0), Call(end), Local(2), Local(3), Call(last), Return]);
        let m = self.made(crate::jvm::STARTS, 0, 4, code);
        self.dispatches();
        self.methods[m as usize].handlers.push(Handler { from, to, at: to + 1, class: None });
    }

    /// Its processor has 32 bits. There the JVM has no continuations, and doesn't begin with their class.
    pub(crate) fn has_32_bits(&mut self) {
        self.width = Width::Bits32;
        let starts = self.method_names[crate::jvm::STARTS] as usize;
        let is_theirs = |i: &Ins| match i {
            Find(n) => matches!(&self.refs[*n as usize], Ref::Mirror(c) if *c == *"jdk/internal/vm/Continuation"),
            _ => false,
        };
        if let Some(i) = self.methods[starts].code.iter().position(is_theirs) {
            self.methods[starts].code[i..i + 2].copy_from_slice(&[Const(0), Pop(1)]);
        }
    }

    /// The thread in the first local is alive and runs, as its status says it.
    fn runnable(&mut self) -> Vec<Ins> {
        let holder = self.get(THREAD, "holder", "Ljava/lang/Thread$FieldHolder;");
        vec![Local(0), holder, Const(RUNNABLE), self.put(HOLDER, "threadStatus", "I")]
    }

    /// The current thread says of itself what it does, for `Thread.getState()`. It is a store like any other.
    fn status(&mut self, status: i64) -> Vec<Ins> {
        let holder = self.get(THREAD, "holder", "Ljava/lang/Thread$FieldHolder;");
        vec![CurrentCarrier, holder, Const(status), self.put(HOLDER, "threadStatus", "I")]
    }

    /// Counts that the current thread waits, or is blocked, for `ThreadInfo`.
    fn counts(waits: bool) -> [Ins; 2] {
        [CurrentCarrier, Counts { waits }]
    }

    /// The current thread neither waits nor is blocked any more, and runs.
    fn over(&mut self) -> Vec<Ins> {
        [vec![CurrentCarrier, Waited], self.status(RUNNABLE)].concat()
    }

    /// Adds: the one status if the long in this local is 0, the other if it isn't. Uses this label and the next.
    fn status_by(&mut self, code: &mut Code, local: u16, none: i64, some: i64, n: u32) {
        code.add(&[Local(local), If(self::If::Ne, label(n))]).add(&self.status(none)).add(&[Goto(label(n + 1))]);
        code.mark(n).add(&self.status(some)).mark(n + 1);
    }

    /// Throws unless the current thread has the monitor of the first local; if it has, goes on there.
    fn owner(&mut self, on: u32) -> Vec<Ins> {
        let message = Some("current thread is not owner".into());
        let throw = Call(self.thrower("java/lang/IllegalMonitorStateException", message));
        vec![Local(0), Holds, If(self::If::Ne, on), throw]
    }

    /// Who is notified still needs the monitor. The notifying thread says that of it, as HotSpot has it.
    fn notify(&mut self, all: bool) -> u32 {
        let name = if all { "the JVM's notice to all" } else { "the JVM's notice" };
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let holder = self.get(THREAD, "holder", "Ljava/lang/Thread$FieldHolder;");
        let mut code = Code::new(&self.owner(label(0)));
        // One after the other: until its turn comes, a thread can still be interrupted or be out of time.
        code.mark(0).add(&[Local(0), Notify(false), If(self::If::Eq, label(1))]);
        if self.version.threads_own_monitors() {
            code.add(&[NotifiedVirtual, If(self::If::Ne, label(2))]);
        }
        code.add(&[Dup(1, 0), Counts { waits: false }]);
        code.add(&[holder, Const(BLOCKED), self.put(HOLDER, "threadStatus", "I")]).mark(2);
        if all {
            code.add(&[Goto(label(0))]);
        }
        let code = code.mark(1).add(&[Return]).end();
        self.made(name, 1, 1, code)
    }

    /// The same to all who wait for a class, by the place of its lock. What they wait for is over: each says BLOCKED until
    /// it has had the lock.
    pub(crate) fn tells_the_initialized(&mut self) -> u32 {
        let name = "the JVM's notice that an initialization is over";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let holder = self.get(THREAD, "holder", "Ljava/lang/Thread$FieldHolder;");
        let mut code = Code::new(&[Local(0), Notify(true), SetLocal(1)]);
        code.mark(0).add(&[Local(1), If(self::If::Eq, label(1)), holder, Const(BLOCKED)]);
        code.add(&[self.put(HOLDER, "threadStatus", "I"), Inc(1, -1), Goto(label(0))]);
        let code = code.mark(1).add(&[Return]).end();
        self.made(name, 1, 2, code)
    }

    pub(crate) fn says_runnable(&mut self) -> Vec<Ins> {
        self.status(RUNNABLE)
    }

    /// Whether there is such a file, by a method of File; its path is in this local.
    pub(crate) fn file_at(&mut self, path: u16, asked: &str) -> [Ins; 5] {
        let file = "java/io/File";
        let (new, init) =
            (self.refer(Ref::New(file.into())), self.refer(call(SPECIAL, file, "<init>(Ljava/lang/String;)V")));
        [new, Dup(1, 0), Local(path), init, self.refer(call(VIRTUAL, file, asked))]
    }

    pub(crate) fn stream_of(&mut self, path: u16) -> [Ins; 4] {
        let stream = "java/io/FileInputStream";
        let init = self.refer(call(SPECIAL, stream, "<init>(Ljava/lang/String;)V"));
        [self.refer(Ref::New(stream.into())), Dup(1, 0), Local(path), init]
    }

    /// An array of texts, null where there is none.
    pub(crate) fn texts(&mut self, n: i64, texts: &[(i64, &str)]) -> Vec<Ins> {
        let mut code = vec![Const(n), self.refer(Ref::NewArray("[Ljava/lang/String;".into()))];
        for (i, t) in texts {
            code.extend([Dup(1, 0), Const(*i), self.refer(Ref::Text(t.to_string())), PutElement(Element::Reference)]);
        }
        code.push(ReturnValue);
        code
    }

    pub(crate) fn enum_constants(&mut self, c: u32) -> u32 {
        let class = self.classes[c as usize].name.to_string();
        let name = format!("the constants of {class}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let values = self.refer(call(STATICALLY, &class, &format!("values()[L{};", plain(&class))));
        self.made(&name, 0, 0, vec![values, ReturnValue])
    }

    /// The method that makes the Field objects of a class. A field's slot is its offset.
    pub(crate) fn fields_of(&mut self, c: u32, public: bool) -> u32 {
        const FIELD: &str = "java/lang/reflect/Field";
        let name = format!("the {}fields of {}", if public { "public " } else { "" }, self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let k = &self.classes[c as usize];
        let above = k.above.map_or(0, |a| self.classes[a as usize].fields.len());
        let mut all: Vec<_> = k.fields[above..].to_vec();
        all.extend(k.statics.iter().cloned());
        all.retain(|f| !public || f.flags & 1 != 0);
        // As they stand in the class file: nothing promises it, but it is what HotSpot does.
        let file = self.classes[c as usize].file.clone();
        let of_file = |f: &crate::jvm::Field| {
            let same = |m: &crate::jvm::classfile::Member| m.name == f.name && m.descriptor == f.descriptor;
            file.as_ref().and_then(|file| file.fields.iter().position(same))
        };
        all.sort_by_key(of_file);
        let mirror = Const(self.mirror(c));
        let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray(format!("[L{FIELD};")))];
        for (at, f) in all.into_iter().enumerate() {
            let of = match f.descriptor.len() {
                1 => {
                    let p = self.class_by_descriptor(&f.descriptor).expect("a primitive one is always there");
                    Const(self.mirror(p))
                }
                _ => self.mirror_of(&self.types_seen(c, &f.descriptor)),
            };
            let (real, descriptor) = (f.name.clone(), f.descriptor.clone());
            let name = self.refer(Ref::Text(f.name));
            code.extend([Dup(1, 0), Const(at as i64), self.refer(Ref::New(FIELD.into())), Dup(1, 0), mirror, name, of]);
            let file = self.classes[c as usize].file.clone().expect("it has fields");
            // Those can't be set by reflection.
            let trusted = f.flags & 0x10 != 0 && (f.flags & 8 != 0 || file.record || file.hidden);
            code.extend([Const(f.flags as i64), Const(trusted as i64), Const(f.at as i64)]);
            let of_file = file.fields.iter().find(|m| m.name == real && m.descriptor == descriptor);
            let of_file = of_file.expect("from there");
            code.push(self.signature(&file, of_file.signature));
            code.extend(self.annotated(&of_file.annotations[0]));
            let init = "<init>(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;IZILjava/lang/String;[B)V";
            code.extend([self.refer(call(SPECIAL, FIELD, init)), PutElement(Element::Reference)]);
        }
        code.push(ReturnValue);
        self.made(&name, 0, 0, code)
    }

    /// If the current thread is interrupted: takes that back and throws, from this place in a list.
    fn throw_if_interrupted(&mut self, at: u32, message: Option<&str>) -> Vec<Ins> {
        let flag = self.get(THREAD, "interrupted", "Z");
        let clear = self.put(THREAD, "interrupted", "Z");
        let throw = Call(self.thrower("java/lang/InterruptedException", message.map(String::from)));
        vec![CurrentCarrier, flag, If(self::If::Eq, at + 8), CurrentCarrier, Const(0), clear, ClearInterrupt, throw]
    }

    fn array_copy(&mut self) -> Vec<Ins> {
        // From the end if the array is moved up within itself: the checks say so.
        let mut code = vec![Local(0), Local(1), Local(2), Local(3), Local(4), CopyChecks, If(self::If::Ne, 14)];
        code.extend([Const(-1), SetLocal(5), Goto(12)]);
        code.extend([GetElement(Element::Any), PutElement(Element::Any), CopyNext(1, 10), Return]);
        code.extend([Local(4), SetLocal(5), Goto(19)]);
        code.extend([GetElement(Element::Any), PutElement(Element::Any), CopyNext(-1, 17), Return]);
        code
    }

    pub(crate) fn native(&mut self, name: &str) -> Option<Vec<Ins>> {
        let (class, method) = name.split_once('.')?;
        if matches!(method, "registerNatives()V" | "initIDs()V") {
            return Some(vec![Return]);
        }
        if let Some(code) = self.file_native(class, method) {
            return Some(code);
        }
        if let Some(code) = self.net_native(class, method) {
            return Some(code);
        }
        if let Some(code) = self.zip_native(class, method) {
            return Some(code);
        }
        if let Some(code) = self.invoke_native(class, method) {
            return Some(code);
        }
        if let Some(code) = self.collector_native(class, method) {
            return Some(code);
        }
        if let Some(code) = self.modules_native(class, method) {
            return Some(code);
        }
        if let Some(code) = self.continuation_native(class, method) {
            return Some(code);
        }
        Some(match (class, method) {
            ("java/lang/Object", "getClass()Ljava/lang/Class;") => vec![Local(0), ClassOf, ReturnValue],
            ("java/lang/Object", "hashCode()I") => vec![Local(0), IdentityHash, ReturnValue],
            ("java/lang/Object", "clone()Ljava/lang/Object;") => {
                let copy = "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V";
                let copy = self.refer(call(STATICALLY, "java/lang/System", copy));
                let mut code = Code::new(&[Local(0), NewLike, SetLocal(1), Local(0), ClassOf, IsArray]);
                code.add(&[If(self::If::Eq, label(0)), Local(0), Const(0), Local(1), Const(0), Local(0), Length, copy]);
                // Field by field, as C2 does it for a small object.
                code.add(&[Goto(label(2))]).mark(0).add(&[Local(0), FieldCount, SetLocal(2)]).mark(1);
                code.add(&[Local(2), If(self::If::Eq, label(2)), Local(1), Local(1), Local(2), FieldAt]);
                code.add(&[Local(0), Local(0), Local(2), FieldAt, GetAt(Element::Any, Order::Plain)]);
                code.add(&[PutAt(Element::Any, Order::Plain), Inc(2, -1), Goto(label(1))]);
                code.mark(2);
                if self.collects != crate::jvm::collect::Collects::Never {
                    // A copy has its own finalizer: it is written down where that of any new object is.
                    code.add(&[Local(1), self.refer(call(SPECIAL, "java/lang/Object", "<init>()V"))]);
                }
                code.add(&[Local(1), ReturnValue]).end()
            }
            ("java/lang/Object", "wait0(J)V") => {
                // Local 3: it was notified.
                // In 25 the Java code before it has looked at the time.
                let negative = Some("timeout value is negative".into());
                let negative = Call(self.thrower("java/lang/IllegalArgumentException", negative));
                let mut code = Code::new(&[Local(1), If(self::If::Ge, label(10)), negative]);
                code.mark(10).add(&self.owner(label(11))).mark(11);
                let interrupted = self.get(THREAD, "interrupted", "Z");
                if self.version.threads_own_monitors() {
                    code.add(&[CurrentCarrier, interrupted, If(self::If::Ne, label(1))]);
                    self.waits_and_leaves(&mut code, interrupted);
                }
                self.status_by(&mut code, 1, IN_WAIT, IN_TIMED_WAIT, 8);
                code.add(&Self::counts(true));
                code.add(&[CurrentCarrier, interrupted, If(self::If::Ne, label(1))]);
                code.add(&[Local(0), Wait(false), Local(0), Local(1), Until(self::Until::Wait)]);
                code.add(self.waits_by_length()).add(&[Woken(true), SetLocal(3)]);
                code.add(&[
                    Local(3),
                    If(self::If::Ne, label(0)),
                    Local(0),
                    TryAgain(false),
                    If(self::If::Ne, label(3)),
                ]);
                code.add(&self.status(BLOCKED)).add(&Self::counts(false)).add(&[Local(0), Again]).mark(3);
                // Nobody notified it. Once it has the monitor it is called waiting again, until its interrupt is cleared.
                self.status_by(&mut code, 1, IN_WAIT, IN_TIMED_WAIT, 6);
                code.mark(1).add(&[CurrentCarrier, interrupted, If(self::If::Eq, label(2))]);
                let clear = self.put(THREAD, "interrupted", "Z");
                code.add(&[CurrentCarrier, Const(0), clear, ClearInterrupt]).add(&self.over());
                code.add(&[Call(self.thrower("java/lang/InterruptedException", None))]);
                // Who was notified hasn't been interrupted: or the notice would be lost.
                code.mark(0).add(&[Local(0), Again]).mark(2).add(&self.over()).add(&[Return]).end()
            }
            (THREAD, "sleep0(J)V" | "sleepNanos0(J)V") => {
                let mut code = self.throw_if_interrupted(0, Some("sleep interrupted"));
                code.extend(self.status(SLEEPING));
                code.extend(Self::counts(true));
                code.extend(match self.system {
                    System::Linux => [Local(0), Until(self::Until::Sleep), Sleep],
                    System::Windows => [Local(0), Until(self::Until::Sleep), Sleep],
                    System::Mac => [Local(0), Const(0), Call(self.sleeps_on_mac())],
                });
                code.extend(self.over());
                code.extend(self.throw_if_interrupted(code.len() as u32, Some("sleep interrupted")));
                code.push(Return);
                code
            }
            ("java/lang/System", "nanoTime()J") if self.system.is_mac() => vec![Call(self.nanos_on_mac()), ReturnWide],
            ("java/lang/System", "nanoTime()J") => vec![Now(self::Now::Nanos), Const(0), ReturnWide],
            ("java/lang/System", "currentTimeMillis()J") => vec![Now(self::Now::Millis), Const(0), ReturnWide],
            ("jdk/internal/misc/VM", "getNanoTimeAdjustment(J)J") => {
                vec![Local(0), Now(self::Now::Since), Const(0), ReturnWide]
            }
            ("java/lang/Object", "notify()V") => vec![Local(0), Call(self.notify(false)), Return],
            ("java/lang/Object", "notifyAll()V") => vec![Local(0), Call(self.notify(true)), Return],

            ("java/lang/System", "identityHashCode(Ljava/lang/Object;)I") => vec![Local(0), IdentityHash, ReturnValue],
            // The machine has neither a TZ nor an /etc/localtime.
            ("java/util/TimeZone", "getSystemTimeZoneID(Ljava/lang/String;)Ljava/lang/String;") => {
                vec![Const(0), ReturnValue]
            }
            ("java/util/TimeZone", "getSystemGMTOffsetID()Ljava/lang/String;") => {
                vec![self.refer(Ref::Text("GMT".into())), ReturnValue]
            }
            ("java/lang/System", "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V") => self.array_copy(),
            ("java/lang/System", "setIn0(Ljava/io/InputStream;)V") => {
                vec![Local(0), self.field_of(0xb3, class, "in", "Ljava/io/InputStream;"), Return]
            }
            ("java/lang/System", "setOut0(Ljava/io/PrintStream;)V") => {
                vec![Local(0), self.field_of(0xb3, class, "out", "Ljava/io/PrintStream;"), Return]
            }
            ("java/lang/System", "setErr0(Ljava/io/PrintStream;)V") => {
                vec![Local(0), self.field_of(0xb3, class, "err", "Ljava/io/PrintStream;"), Return]
            }
            ("jdk/internal/util/SystemProps$Raw", "vmProperties()[Ljava/lang/String;") => {
                let (path, version) = (self.class_path.clone(), self.version.to_string());
                let there = |path: &str| path.split(':').map(|p| self.there(p)).collect::<Vec<_>>().join(";");
                let windows = [
                    ("java.home", there("/jdk")),
                    ("sun.boot.library.path", there("/jdk/bin")),
                    ("java.library.path", LIBRARIES.into()),
                ];
                let is_windows = self.system.is_windows();
                let path = if is_windows { there(&path) } else { path };
                let only_64 = |p: &&(&str, &str)| self.width == Width::Bits64 || p.0 != "java.vm.compressedOopsMode";
                let all = JVM_PROPERTIES.iter().filter(only_64).map(|p| {
                    match windows.iter().find(|w| is_windows && w.0 == p.0) {
                        Some(w) => (w.0, &*w.1),
                        None => *p,
                    }
                });
                let all = all.chain([("java.class.path", &*path)]);
                let all = all.chain([("java.vm.specification.version", &*version)]);
                // As HotSpot calls itself: programs look which JVM they are on.
                let bits = if self.width == Width::Bits64 { "64-Bit " } else { "" };
                let [whole_version, vendor] = self.build.clone();
                let own = [
                    ("java.vm.name", format!("OpenJDK {bits}Server VM")),
                    ("java.vm.version", whole_version),
                    ("java.vm.vendor", vendor),
                ];
                let all = all.chain(own.iter().map(|o| (o.0, &*o.1)));
                let options = self.options.clone();
                let all = all.chain(options.iter().map(|o| (&*o.0, &*o.1)));
                let all = all.flat_map(|p| [p.0, p.1]).enumerate();
                let all: Vec<_> = all.map(|(i, t)| (i as i64, t)).collect();
                // A null after the last.
                self.texts(all.len() as i64 + 2, &all)
            }
            ("jdk/internal/util/SystemProps$Raw", "platformProperties()[Ljava/lang/String;") => {
                let architecture = self.architecture.clone();
                let bits = if self.width == Width::Bits32 { "32" } else { "64" };
                let own = match self.system {
                    System::Linux => &OF_LINUX[..],
                    System::Mac => &OF_MAC,
                    System::Windows => &OF_WINDOWS,
                };
                let all = PLATFORM_PROPERTIES.iter().copied().chain(own.iter().copied());
                let directory = self.directory.clone();
                let mut all: BTreeMap<_, _> =
                    all.chain([("os_arch", &*architecture), ("sun_arch_data_model", bits)]).collect();
                if !(self.system.is_windows() && directory == "/") {
                    all.insert("user_dir", &directory);
                }
                let raw = self.class_names.get(class).and_then(|c| self.classes[*c as usize].file.clone());
                let (mut texts, mut n) = (vec![], 0);
                for f in raw.iter().flat_map(|r| &r.fields) {
                    let Some(Ok(Constant::Int(at))) = f.constant.map(|k| raw.as_ref().expect("it has fields").get(k))
                    else {
                        continue;
                    };
                    if f.name == "FIXED_LENGTH" {
                        n = *at as i64;
                    }
                    let name = f.name.strip_prefix('_').and_then(|n| n.strip_suffix("_NDX"));
                    texts.extend(name.and_then(|n| all.get(n)).map(|t| (*at as i64, *t)));
                }
                self.texts(n, &texts)
            }

            (THREAD, "currentThread()Ljava/lang/Thread;") => vec![CurrentThread, ReturnValue],
            (THREAD, "currentCarrierThread()Ljava/lang/Thread;") => vec![CurrentCarrier, ReturnValue],
            (THREAD, "setCurrentThread(Ljava/lang/Thread;)V") => vec![Local(1), CarriesThread, Return],
            (THREAD, "start0()V") => {
                let mut code = vec![Fails, Local(0), ConstWide(1), self.put(THREAD, "eetop", "J")];
                code.extend(self.runnable());
                let holder = self.get(THREAD, "holder", "Ljava/lang/Thread$FieldHolder;");
                code.extend([Local(0), holder, self.get(HOLDER, "daemon", "Z"), Local(0), Spawn, Return]);
                code
            }
            (THREAD, "interrupt0()V") => vec![Local(0), Interrupt, Return],
            (THREAD, "clearInterruptEvent()V") => vec![ClearInterrupt, Return],
            // Whoever drives decides who goes on.
            (THREAD, "yield0()V" | "setPriority0(I)V" | "setNativeName(Ljava/lang/String;)V") => vec![Return],
            (THREAD, "ensureMaterializedForStackWalk(Ljava/lang/Object;)V") => vec![Return],
            (THREAD, "scopedValueCache()[Ljava/lang/Object;") => vec![ScopedCache, ReturnValue],
            (THREAD, "setScopedValueCache([Ljava/lang/Object;)V") => vec![Local(0), SetScopedCache, Return],
            (THREAD, "findScopedValueBindings()Ljava/lang/Object;") => vec![Bindings, ReturnValue],
            (THREAD, "getNextThreadIdOffset()J") => {
                // A word outside every object. The first three numbers are the JVM's own.
                let set = [
                    RawWord,
                    SetLocal(0),
                    Const(0),
                    Local(0),
                    Const(self.version.next_thread_id()),
                    PutAt(Element::Wide, Order::Plain),
                ];
                [&set[..], &[Local(0), Const(0), ReturnWide]].concat()
            }

            ("java/lang/Throwable", "fillInStackTrace(I)Ljava/lang/Throwable;") => {
                // What HotSpot keeps its trace in only has to be something; the JVM finds it by the exception.
                let backtrace = self.put(class, "backtrace", "Ljava/lang/Object;");
                let depth = self.put(class, "depth", "I");
                vec![Local(0), Local(0), backtrace, Local(0), Local(0), Trace, depth, Local(0), ReturnValue]
            }
            (
                "java/lang/StackTraceElement",
                "initStackTraceElements([Ljava/lang/StackTraceElement;Ljava/lang/Object;I)V",
            ) => {
                vec![Local(0), Local(1), TraceElements, Return]
            }
            // It asks for the class's module and loader, which aren't there; the format is written with the rest.
            (THREAD, "holdsLock(Ljava/lang/Object;)Z") => vec![Local(0), Holds, ReturnValue],
            ("java/lang/NullPointerException", "getExtendedNPEMessage()Ljava/lang/String;") => {
                vec![Local(0), WhatWasNull, ReturnValue]
            }

            // The JVM keeps in fields of the Class what this one knows by itself; so these have a body.
            ("java/lang/Class", "descriptorString()Ljava/lang/String;") => vec![Local(0), Descriptor, ReturnValue],
            ("java/lang/Class", "getComponentType()Ljava/lang/Class;" | "componentType()Ljava/lang/Class;") => {
                vec![Local(0), ComponentType, ReturnValue]
            }
            ("java/lang/Class", "desiredAssertionStatus()Z") if self.asserts => {
                // Not those of the JDK's core.
                let loader = self.refer(call(VIRTUAL, class, "getClassLoader0()Ljava/lang/ClassLoader;"));
                let mut code = Code::new(&[Local(0), loader, If(self::If::Eq, label(0)), Const(1), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            ("java/lang/Class", "desiredAssertionStatus()Z") => vec![Const(0), ReturnValue],
            ("java/lang/Class", "initClassName()Ljava/lang/String;") => {
                let name = self.put(class, "name", STRING);
                vec![Local(0), Local(0), ClassName, Dup(1, 0), SetLocal(1), name, Local(1), ReturnValue]
            }
            ("java/lang/Class", "isInstance(Ljava/lang/Object;)Z") => vec![Local(0), Local(1), IsInstance, ReturnValue],
            ("java/lang/Class", "isAssignableFrom(Ljava/lang/Class;)Z") => {
                vec![Local(0), Local(1), IsAssignable, ReturnValue]
            }
            ("jdk/internal/misc/Unsafe", "throwException(Ljava/lang/Throwable;)V") => vec![Local(1), Throw],
            // Counters that a tool outside the JVM could read: none does.
            ("jdk/internal/perf/Perf", "createLong(Ljava/lang/String;IIJ)Ljava/nio/ByteBuffer;") => {
                let make = "allocateDirect(I)Ljava/nio/ByteBuffer;";
                vec![Const(8), self.refer(call(STATICALLY, "java/nio/ByteBuffer", make)), ReturnValue]
            }
            ("java/lang/Class", "isArray()Z") => vec![Local(0), IsArray, ReturnValue],
            ("java/lang/Class", "isInterface()Z") => vec![Local(0), IsInterface, ReturnValue],
            ("java/lang/Class", "isPrimitive()Z") => vec![Local(0), IsPrimitive, ReturnValue],
            ("java/lang/Class", "getNestHost0()Ljava/lang/Class;") => vec![Local(0), HostOf, ReturnValue],
            ("java/lang/Class", "getNestMembers0()[Ljava/lang/Class;") => {
                vec![Local(0), HostOf, AboutClass(About::Nest), ReturnValue]
            }
            ("java/lang/Class", "getSigners()[Ljava/lang/Object;") => {
                let copy = self.refer(call(VIRTUAL, "java/lang/Object", "clone()Ljava/lang/Object;"));
                let mut code = Code::new(&[Local(0), Signers, SetLocal(0), Local(0), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), copy, ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            ("java/lang/Class", "setSigners([Ljava/lang/Object;)V") => vec![Local(0), Local(1), SetSigners, Return],
            ("java/lang/Class", "isHidden()Z") => vec![Local(0), AboutClass(About::Hidden), ReturnValue],
            ("java/lang/Class", "getSuperclass()Ljava/lang/Class;") => vec![Local(0), Superclass, ReturnValue],
            ("java/lang/Class", "getPrimitiveClass(Ljava/lang/String;)Ljava/lang/Class;") => {
                vec![Local(0), PrimitiveClass, ReturnValue]
            }
            (
                "java/lang/Class",
                "forName0(Ljava/lang/String;ZLjava/lang/ClassLoader;Ljava/lang/Class;)Ljava/lang/Class;",
            ) => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                let missing = "java/lang/ClassNotFoundException";
                let (new, init) = (
                    self.refer(Ref::New(missing.into())),
                    self.refer(call(SPECIAL, missing, "<init>(Ljava/lang/String;)V")),
                );
                let mut code = Code::new(&[Local(2), LoaderNumber, If(self::If::Eq, label(2))]);
                code.add(&[Local(0), intern, Local(2), LoadedBy(true), SetLocal(4), Goto(label(3))]).mark(2);
                code.add(&[Local(0), intern, ClassForName, SetLocal(4), Local(4), If(self::If::Eq, label(3))]);
                code.add(&[Local(2), Local(4), Modules(Told::Finds), If(self::If::Ne, label(3))]);
                code.add(&[Const(0), SetLocal(4)]).mark(3).add(&[Local(4)]);
                code.add(&[If(self::If::Ne, label(0)), Local(2), If(self::If::Ne, label(4))]);
                // Then it is the JVM that says so, in its own way.
                let replace = self.refer(call(VIRTUAL, "java/lang/String", "replace(CC)Ljava/lang/String;"));
                code.add(&[Local(0), Const('.' as i64), Const('/' as i64), replace, SetLocal(0), Goto(label(5))]);
                // A loader was asked for the class of what the array holds.
                let part = self.refer(call(VIRTUAL, "java/lang/String", "substring(II)Ljava/lang/String;"));
                let length = self.refer(call(VIRTUAL, "java/lang/String", "length()I"));
                code.mark(4).add(&[Local(0), intern, ElementFrom, SetLocal(5), Local(5), If(self::If::Eq, label(5))]);
                code.add(&[Local(0), Local(5), Local(0), length, Const(-1), Ins::Do(Ty::Int, Do::Add), part]);
                code.add(&[SetLocal(0)]).mark(5);
                code.add(&[new, Dup(1, 0), Local(0), init, Throw]).mark(0);
                code.add(&[Local(1), If(self::If::Eq, label(1)), Local(4), InitClass]).mark(1);
                code.add(&[Local(4), ReturnValue]).end()
            }
            // The program's classes are all from its one directory.
            ("java/lang/Class", "getProtectionDomain0()Ljava/security/ProtectionDomain;") => {
                let (url, source) = ("java/net/URL", "java/security/CodeSource");
                let app = "appClassLoader()Ljava/lang/ClassLoader;";
                let app = self.refer(call(STATICALLY, "jdk/internal/loader/ClassLoaders", app));
                let mut code = Code::new(&[Local(0), AboutClass(About::Domain), Dup(1, 0), SetLocal(1)]);
                code.add(&[If(self::If::Eq, label(1)), Local(1), ReturnValue]).mark(1);
                // What was made of bytes has only what it was given then.
                code.add(&[Local(0), AboutClass(About::Hidden), If(self::If::Ne, label(2))]);
                code.add(&[Local(0), AboutClass(About::Loader), If(self::If::Ne, label(2))]);
                code.add(&[Local(0), AboutClass(About::Program), If(self::If::Ne, label(0))]).mark(2);
                code.add(&[Const(0), ReturnValue]).mark(0);
                code.add(&[app, self.refer(Ref::New(source.into())), Dup(1, 0), self.refer(Ref::New(url.into()))]);
                code.add(&[Dup(1, 0), self.refer(Ref::Text("file:/app/".into()))]);
                code.add(&[self.refer(call(SPECIAL, url, "<init>(Ljava/lang/String;)V")), Const(0)]);
                let init = "<init>(Ljava/net/URL;[Ljava/security/CodeSigner;)V";
                let domain = "getProtectionDomain(Ljava/security/CodeSource;)Ljava/security/ProtectionDomain;";
                code.add(&[self.refer(call(SPECIAL, source, init))]);
                code.add(&[self.refer(call(SPECIAL, "java/security/SecureClassLoader", domain)), ReturnValue]).end()
            }
            // It reads a field that the JVM would have filled.
            ("java/lang/Class", "getProtectionDomain()Ljava/security/ProtectionDomain;")
                if self.version.fills_classes() =>
            {
                const DOMAIN: &str = "Ljava/security/ProtectionDomain;";
                let mut code = self.native(&format!("java/lang/Class.getProtectionDomain0(){DOMAIN}"))?;
                let all = self.field_of(0xb2, "java/lang/Class$Holder", "allPermDomain", DOMAIN);
                let to = code.len() as u32;
                code.iter_mut().filter(|i| **i == ReturnValue).for_each(|i| *i = Goto(to));
                code.extend([Dup(1, 0), If(self::If::Ne, to + 4), Pop(1), all, ReturnValue]);
                code
            }
            ("java/lang/ClassLoader", "findBootstrapClass(Ljava/lang/String;)Ljava/lang/Class;") => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                let mut code = Code::new(&[Local(0), intern, ClassForName, SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Eq, label(0)), Const(0), Local(1), Modules(Told::Finds)]);
                code.add(&[If(self::If::Ne, label(0)), Const(0), SetLocal(1)]);
                code.mark(0).add(&[Local(1), ReturnValue]).end()
            }
            // The JVM finds the classes for the JDK's own loaders. Those that a program makes define theirs, which stops.
            // The JVM has the JDK's classes from the start: none is defined by a loader.
            ("jdk/internal/loader/BuiltinClassLoader", m) if m.starts_with("findClassInModuleOrNull(") => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                vec![Local(2), intern, ClassForName, ReturnValue]
            }
            ("jdk/internal/loader/BuiltinClassLoader", "loadClassOrNull(Ljava/lang/String;Z)Ljava/lang/Class;")
                if !self.java_loads =>
            {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                let mut code = Code::new(&[Local(1), intern, ClassForName, SetLocal(3), Local(3)]);
                // An array's class isn't found so.
                code.add(&[If(self::If::Eq, label(0)), Local(3), IsArray, If(self::If::Ne, label(1))]);
                code.add(&[Local(0), Local(3), Modules(Told::Finds), If(self::If::Ne, label(0))]).mark(1);
                code.add(&[Const(0), SetLocal(3)]).mark(0).add(&[Local(3), ReturnValue]).end()
            }
            (
                "java/lang/Class",
                "getClassLoader0()Ljava/lang/ClassLoader;" | "getClassLoader()Ljava/lang/ClassLoader;",
            ) => {
                let app = "appClassLoader()Ljava/lang/ClassLoader;";
                let app = self.refer(call(STATICALLY, "jdk/internal/loader/ClassLoaders", app));
                let mut code = Code::new(&[Local(0), AboutClass(About::Loader), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), AboutClass(About::Loader), ReturnValue]).mark(0);
                code.add(&[Local(0), AboutClass(About::Program), If(self::If::Ne, label(1))]);
                code.add(&[Local(0), Modules(Told::LoaderOf), ReturnValue]);
                code.mark(1).add(&[app, ReturnValue]).end()
            }
            ("java/lang/reflect/Array", "multiNewArray(Ljava/lang/Class;[I)Ljava/lang/Object;") => self.nested_arrays(),
            ("java/lang/reflect/Array", "getLength(Ljava/lang/Object;)I") => {
                let null = Call(self.thrower("java/lang/NullPointerException", None));
                let text = "Argument is not an array".to_string();
                let not_one = Call(self.thrower("java/lang/IllegalArgumentException", Some(text)));
                let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), null]);
                code.mark(0).add(&[Local(0), ClassOf, IsArray, If(self::If::Ne, label(1)), not_one]);
                code.mark(1).add(&[Local(0), Length, ReturnValue]).end()
            }
            ("java/lang/reflect/Array", m) if m.starts_with("get") && m.contains(";I)") || m.starts_with("set") => {
                self.of_arrays(m)
            }
            ("java/lang/Class", "getModifiers()I") => vec![Local(0), Modifiers, ReturnValue],
            // In the JDK it calls values() by reflection.
            ("java/lang/Class", "getEnumConstantsShared()[Ljava/lang/Object;") => {
                vec![Local(0), EnumConstants, ReturnValue]
            }
            ("java/lang/Class", "getDeclaredFields0(Z)[Ljava/lang/reflect/Field;") => {
                vec![Local(0), CheckClass, Local(1), FieldsOf, ReturnValue]
            }
            ("java/lang/Class", "getDeclaredMethods0(Z)[Ljava/lang/reflect/Method;") => {
                vec![Local(0), CheckClass, Local(1), MethodsOf(false), ReturnValue]
            }
            ("java/lang/Class", "getDeclaredConstructors0(Z)[Ljava/lang/reflect/Constructor;") => {
                vec![Local(0), CheckClass, Local(1), MethodsOf(true), ReturnValue]
            }
            ("java/lang/Class", m) if about(m).is_some() => vec![Local(0), AboutClass(about(m)?), ReturnValue],
            ("jdk/internal/reflect/Reflection", "getClassAccessFlags(Ljava/lang/Class;)I") => {
                vec![Local(0), AboutClass(About::Flags), ReturnValue]
            }
            ("jdk/internal/reflect/Reflection", "areNestMates(Ljava/lang/Class;Ljava/lang/Class;)Z") => {
                vec![Local(0), Local(1), NestMates, ReturnValue]
            }
            // It has a body, that asks for an annotation.
            ("jdk/internal/reflect/Reflection", "isCallerSensitive(Ljava/lang/reflect/Method;)Z") => {
                let of = "java/lang/reflect/Method";
                let (c, slot) = (self.get(of, "clazz", "Ljava/lang/Class;"), self.get(of, "slot", "I"));
                vec![Local(0), c, Local(0), slot, IsSensitive, ReturnValue]
            }
            ("jdk/internal/reflect/ReflectionFactory", "useFieldHandleAccessor()Z") => vec![Const(0), ReturnValue],
            (
                "jdk/internal/reflect/DirectMethodHandleAccessor$NativeAccessor",
                "invoke0(Ljava/lang/reflect/Method;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;",
            ) => {
                let of = "java/lang/reflect/Method";
                let (c, slot) = (self.get(of, "clazz", "Ljava/lang/Class;"), self.get(of, "slot", "I"));
                vec![Local(1), Local(2), Local(0), c, Local(0), slot, Invoker, ReturnValue]
            }
            (
                "jdk/internal/reflect/DirectConstructorHandleAccessor$NativeAccessor",
                "newInstance0(Ljava/lang/reflect/Constructor;[Ljava/lang/Object;)Ljava/lang/Object;",
            ) => {
                let of = "java/lang/reflect/Constructor";
                let (c, slot) = (self.get(of, "clazz", "Ljava/lang/Class;"), self.get(of, "slot", "I"));
                vec![Const(0), Local(1), Local(0), c, Local(0), slot, Invoker, ReturnValue]
            }
            ("java/lang/reflect/Executable", "getParameters0()[Ljava/lang/reflect/Parameter;") => {
                self.of_executable(OfMember::Parameters)
            }
            ("java/lang/reflect/Executable", "getTypeAnnotationBytes0()[B") => {
                self.of_executable(OfMember::TypedMethod)
            }
            ("java/lang/reflect/Field", "getTypeAnnotationBytes0()[B") => {
                let mut code = vec![];
                for (name, d) in [("clazz", "Ljava/lang/Class;"), ("slot", "I"), ("modifiers", "I")] {
                    code.extend([Local(0), self.get(class, name, d)]);
                }
                code.extend([AboutMember(OfMember::TypedField), ReturnValue]);
                code
            }
            // What the bytes of annotations name, by its number in the class file.
            ("java/lang/Class", "getConstantPool()Ljdk/internal/reflect/ConstantPool;") => {
                let pool = "jdk/internal/reflect/ConstantPool";
                let of = self.put(pool, "constantPoolOop", "Ljava/lang/Object;");
                let init = self.refer(call(SPECIAL, pool, "<init>()V"));
                vec![self.refer(Ref::New(pool.into())), Dup(1, 0), init, Dup(1, 0), Local(0), of, ReturnValue]
            }
            ("jdk/internal/reflect/ConstantPool", m) => {
                let back = match m.split_once('(')?.0 {
                    "getUTF8At0" | "getIntAt0" | "getFloatAt0" => vec![ReturnValue],
                    "getLongAt0" | "getDoubleAt0" => vec![Const(0), ReturnWide],
                    _ => return None,
                };
                [&[Local(1), Local(2), ConstantAt][..], &back].concat()
            }
            ("java/lang/reflect/Array", "newArray(Ljava/lang/Class;I)Ljava/lang/Object;") => {
                let void = self.mirror_of("V");
                let not_one = Call(self.thrower("java/lang/IllegalArgumentException", None));
                let mut code = Code::new(&[Local(0), void, IfTwo(self::If::Ne, label(0)), not_one]);
                code.mark(0).add(&[Local(0), Local(1), ArrayOfClass, ReturnValue]).end()
            }
            ("jdk/internal/reflect/Reflection", "getCallerClass()Ljava/lang/Class;") => vec![CallerClass, ReturnValue],
            (
                "java/security/AccessController",
                "getStackAccessControlContext()Ljava/security/AccessControlContext;"
                | "getInheritedAccessControlContext()Ljava/security/AccessControlContext;",
            ) => vec![Const(0), ReturnValue],
            (
                "java/security/AccessController",
                "getProtectionDomain(Ljava/lang/Class;)Ljava/security/ProtectionDomain;",
            ) => {
                let of = call(SPECIAL, "java/lang/Class", "getProtectionDomain0()Ljava/security/ProtectionDomain;");
                vec![Local(0), self.refer(of), ReturnValue]
            }
            ("java/security/AccessController", "ensureMaterializedForStackWalk(Ljava/lang/Object;)V") => vec![Return],

            // Bits: no archive of classes is in use or being made.
            ("jdk/internal/misc/CDS", "getCDSConfigStatus()I") => vec![Const(0), ReturnValue],
            // There are no hooks at the end but the JDK's own, and no logger to tell of it.
            ("java/lang/Shutdown", "beforeHalt()V" | "logRuntimeExit(I)V") => vec![Return],
            ("java/lang/Shutdown", "halt0(I)V") => vec![Local(0), Sys(crate::os::sys::Sys::End), Return],
            // HotSpot puts these there itself. The size of a page, and that numbers may lie across the ends of words.
            ("jdk/internal/misc/UnsafeConstants", "<clinit>()V") => {
                let (page, address) = (self.system.page(&self.architecture), self.width.address());
                let mut put = |name: &str, d: &str| self.field_of(0xb3, class, name, d);
                let sizes = [Const(address), put("ADDRESS_SIZE0", "I"), Const(page), put("PAGE_SIZE", "I")];
                let (across, end) = (put("UNALIGNED_ACCESS", "Z"), [Const(0), put("BIG_ENDIAN", "Z"), Return]);
                [&sizes[..], &[Const(1), across], &end].concat()
            }
            ("jdk/internal/misc/PreviewFeatures", "isPreviewEnabled()Z") => vec![Const(0), ReturnValue],
            ("java/io/ObjectStreamClass", "hasStaticInitializer(Ljava/lang/Class;)Z") => {
                vec![Local(0), AboutClass(About::HasInitializer), ReturnValue]
            }
            ("java/io/ObjectStreamClass", "initNative()V") => vec![Return],
            ("java/lang/ProcessImpl", "init()V") => vec![Return],
            ("java/lang/ProcessImpl", "forkAndExec(I[B[B[BI[BI[B[IZ)I") => self.forks(),
            ("java/lang/ProcessImpl", _) if self.system.is_windows() => return self.windows_process(method),
            ("java/lang/ProcessHandleImpl", "waitForProcessExit0(JZ)I") => self.waits_for_child(),
            ("java/lang/ProcessHandleImpl", "destroy0(JJZ)Z") => {
                // Windows has only the one that asks nobody.
                let ask = if self.system.is_windows() { start::KILL } else { start::TERMINATE };
                let (kill, terminate) = (Const(start::KILL as i64), Const(ask as i64));
                let mut code = Code::new(&[Local(0), Local(4), If(self::If::Ne, label(0)), terminate, Goto(label(1))]);
                code.mark(0).add(&[kill]).mark(1).add(&[Sys(Kernel::Signals), If(self::If::Lt, label(2))]);
                code.add(&[Const(1), ReturnValue]).mark(2).add(&[Const(0), ReturnValue]).end()
            }
            ("java/lang/ProcessHandleImpl", "initNative()V") => vec![Return],
            ("java/lang/ProcessHandleImpl", "getCurrentPid0()J") => vec![Sys(Kernel::Me), Const(0), ReturnWide],
            ("java/lang/ProcessHandleImpl", "isAlive0(J)J") => {
                vec![Local(0), Sys(Kernel::Since), Const(0), ReturnWide]
            }
            // Who was started by none has a parent of number 0, as in a container.
            ("java/lang/ProcessHandleImpl", "parent0(JJ)J") => {
                vec![Local(0), Sys(Kernel::Parent), Const(0), ReturnWide]
            }
            ("java/lang/ProcessHandleImpl", "getProcessPids0(J[J[J[J)I") => self.processes(),
            ("java/lang/ProcessHandleImpl$Info", "initIDs()V") => vec![Return],
            // There is no screen.
            ("sun/awt/PlatformGraphicsInfo", "isInAquaSession()Z") => vec![Const(0), ReturnValue],
            ("java/lang/ProcessHandleImpl$Info", "info0(J)V") => self.process_info(class),
            // Nobody sits before it.
            ("java/io/Console", "ttyStatus()I") => vec![Const(0), ReturnValue],
            // The machine has this much; nothing here fills it.
            ("com/sun/management/internal/OperatingSystemImpl", "initialize0()V") => vec![Return],
            ("com/sun/management/internal/OperatingSystemImpl", "getTotalMemorySize0()J") => {
                vec![ConstWide(8 << 30), ReturnWide]
            }
            ("com/sun/management/internal/OperatingSystemImpl", "getFreeMemorySize0()J") => {
                vec![ConstWide(8 << 30), Used, Do(Ty::Long, self::Do::Sub), ReturnWide]
            }
            // It has none.
            (
                "com/sun/management/internal/OperatingSystemImpl",
                "getTotalSwapSpaceSize0()J" | "getFreeSwapSpaceSize0()J",
            ) => vec![ConstWide(0), ReturnWide],
            // No limits but the machine's own.
            ("jdk/internal/platform/CgroupMetrics", "isUseContainerSupport()Z") => vec![Const(0), ReturnValue],
            ("java/net/InetAddress" | "java/net/Inet4Address" | "java/net/Inet6Address", "init()V") => vec![Return],
            ("java/net/InetAddress", "isIPv4Available()Z") => vec![Const(1), ReturnValue],
            // Most kernels have IPv6 too, and this one may.
            ("java/net/InetAddress", "isIPv6Supported()Z") if self.ipv6 => {
                let property = self.refer(Ref::Text("java.net.preferIPv4Stack".into()));
                let is_set = self.refer(call(STATICALLY, "java/lang/Boolean", "getBoolean(Ljava/lang/String;)Z"));
                vec![property, is_set, Const(1), Do(Ty::Int, self::Do::Xor), ReturnValue]
            }
            ("java/net/InetAddress", "isIPv6Supported()Z") => vec![Const(0), ReturnValue],
            ("java/net/Inet4AddressImpl" | "java/net/Inet6AddressImpl", "getLocalHostName()Ljava/lang/String;") => {
                let init = self.refer(call(SPECIAL, "java/lang/String", "<init>([B)V"));
                let made = [self.refer(Ref::New("java/lang/String".into())), Dup(1, 0), Local(1), init, ReturnValue];
                [&[Sys(Kernel::Host), SetLocal(1)][..], &made].concat()
            }
            // Nobody can ask it anything by `jcmd`.
            ("com/sun/management/internal/DiagnosticCommandImpl", "setNotificationEnabled(Z)V") => vec![Return],
            ("com/sun/management/internal/DiagnosticCommandImpl", "getDiagnosticCommands()[Ljava/lang/String;") => {
                vec![Const(0), self.refer(Ref::NewArray("[Ljava/lang/String;".into())), ReturnValue]
            }
            ("com/sun/management/internal/DiagnosticCommandImpl", m) if m.starts_with("getDiagnosticCommandInfo(") => {
                let infos = "[Lcom/sun/management/internal/DiagnosticCommandInfo;";
                vec![Const(0), self.refer(Ref::NewArray(infos.into())), ReturnValue]
            }
            ("sun/management/MemoryImpl", m) if m.starts_with("getMemoryPools0()") => self.memory_pools(),
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getUsage0()") => {
                let is_heap = self.get(class, "isHeap", "Z");
                self.memory_usage(&[Local(0), is_heap, SetLocal(1)], Used)
            }
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getPeakUsage0()") => {
                let is_heap = self.get(class, "isHeap", "Z");
                self.memory_usage(&[Local(0), is_heap, SetLocal(1)], MostUsed)
            }
            // The other pool has always had nothing.
            ("sun/management/MemoryPoolImpl", "resetPeakUsage0()V") => {
                let is_heap = self.get(class, "isHeap", "Z");
                let mut code = Code::new(&[Local(0), is_heap, If(self::If::Eq, label(0)), MostUsedAnew]);
                code.mark(0).add(&[Return]).end()
            }
            // Null: it isn't told for this pool.
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getCollectionUsage0()") => {
                vec![Const(0), ReturnValue]
            }
            // The JVM has none of HotSpot's collectors.
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getMemoryManagers0()") => {
                let managers = "[Ljava/lang/management/MemoryManagerMXBean;";
                vec![Const(0), self.refer(Ref::NewArray(managers.into())), ReturnValue]
            }
            // As a JVM for a processor that the JDK has no linker for: `Linker.nativeLinker()` throws.
            ("jdk/internal/vm/ForeignLinkerSupport", "isSupported0()Z") => vec![Const(0), ReturnValue],
            ("com/sun/management/internal/Flag", "initialize()V") => vec![Return],
            ("com/sun/management/internal/Flag", "getInternalFlagCount()I") => {
                vec![Const(self.how_many_options()), ReturnValue]
            }
            ("com/sun/management/internal/Flag", m) if m.starts_with("getFlags([Ljava/lang/String;[L") => {
                self.finds_options()
            }
            ("sun/management/MemoryImpl", m) if m.starts_with("getMemoryManagers0()") => {
                let managers = "[Ljava/lang/management/MemoryManagerMXBean;";
                vec![Const(0), self.refer(Ref::NewArray(managers.into())), ReturnValue]
            }
            ("sun/management/MemoryImpl", "getMemoryUsage0(Z)Ljava/lang/management/MemoryUsage;") => {
                self.memory_usage(&[], Used)
            }
            ("sun/management/ThreadImpl", "getThreads()[Ljava/lang/Thread;") => {
                self.native("java/lang/Thread.getThreads()[Ljava/lang/Thread;")?
            }
            ("sun/management/ThreadImpl", m) => return self.thread_native(m),
            // Those that the kernel lets a process have, and what it has.
            ("com/sun/management/internal/OperatingSystemImpl", "getMaxFileDescriptorCount0()J") => {
                vec![ConstWide(crate::os::MOST_OPEN as i64), ReturnWide]
            }
            ("com/sun/management/internal/OperatingSystemImpl", "getProcessCpuTime0()J") => {
                vec![ConstWide(-1), Spent { bytes: false }, ReturnWide]
            }
            // How busy it is isn't measured. The beans may say so by a number below zero.
            (
                "com/sun/management/internal/OperatingSystemImpl",
                "getProcessCpuLoad0()D" | "getCpuLoad0()D" | "getSingleCpuLoad0(I)D",
            ) => vec![ConstWide((-1f64).to_bits() as i64), ReturnWide],
            ("jdk/internal/misc/Unsafe", "getLoadAverage0([DI)I") => vec![Const(-1), ReturnValue],
            ("com/sun/management/internal/OperatingSystemImpl", "getOpenFileDescriptorCount0()J") => {
                vec![OpenNumbers, Const(0), ReturnWide]
            }
            ("sun/management/VMManagementImpl", m) => {
                let threads = "getThreads()[Ljava/lang/Thread;";
                let yes = |yes: bool| vec![Const(yes as i64), ReturnValue];
                match m {
                    "getVersion0()Ljava/lang/String;" => vec![self.refer(Ref::Text("4.0".into())), ReturnValue],
                    // HotSpot has all of them. What isn't here stops when it is asked for.
                    "initOptionalSupportFields()V" => {
                        let mut code = vec![];
                        for name in [
                            "compTimeMonitoringSupport",
                            "threadContentionMonitoringSupport",
                            "currentThreadCpuTimeSupport",
                            "otherThreadCpuTimeSupport",
                            "objectMonitorUsageSupport",
                            "synchronizerUsageSupport",
                            "threadAllocatedMemorySupport",
                            "remoteDiagnosticCommandsSupport",
                        ] {
                            code.extend([Const(1), self.field_of(0xb3, class, name, "Z")]);
                        }
                        code.push(Return);
                        code
                    }
                    "isThreadCpuTimeEnabled()Z" | "isThreadAllocatedMemoryEnabled()Z" => yes(true),
                    "isThreadContentionMonitoringEnabled()Z" | "getVerboseClass()Z" | "getVerboseGC()Z" => yes(false),
                    "getProcessId()I" => vec![Sys(Kernel::Me), ReturnValue],
                    "getStartupTime()J" => vec![Sys(Kernel::Me), Sys(Kernel::Since), Const(0), ReturnWide],
                    "getUptime0()J" => {
                        let since = [Sys(Kernel::Me), Sys(Kernel::Since), Const(0), Do(Ty::Long, self::Do::Sub)];
                        [&[Now(self::Now::Millis), Const(0)][..], &since, &[ReturnWide]].concat()
                    }
                    "getTotalClassCount()J" => vec![ClassesLoaded, ReturnWide],
                    // None ever goes.
                    "getUnloadedClassCount()J" => vec![ConstWide(0), ReturnWide],
                    // Those of the program and of the JDK's; HotSpot has some more of its own.
                    "getTotalThreadCount()J" => vec![ThreadsBegun, ReturnWide],
                    "getLiveThreadCount()I" => {
                        vec![self.refer(call(STATICALLY, "java/lang/Thread", threads)), Length, ReturnValue]
                    }
                    "getPeakThreadCount()I" => {
                        let live = [self.refer(call(STATICALLY, "java/lang/Thread", threads)), Length];
                        let mut code = Code::new(&live);
                        code.add(&[SetLocal(1), Peak, Local(1), IfTwo(self::If::Gt, label(0)), Local(1), ReturnValue]);
                        code.mark(0).add(&[Peak, ReturnValue]).end()
                    }
                    "getDaemonThreadCount()I" => {
                        let is = self.refer(call(VIRTUAL, "java/lang/Thread", "isDaemon()Z"));
                        let all = self.refer(call(STATICALLY, "java/lang/Thread", threads));
                        let mut code = Code::new(&[all, SetLocal(1), Const(0), SetLocal(2), Const(0), SetLocal(3)]);
                        code.mark(0).add(&[Local(2), Local(1), Length, IfTwo(self::If::Ge, label(1)), Local(3)]);
                        code.add(&[Local(1), Local(2), GetElement(Element::Reference), is]);
                        code.add(&[Do(Ty::Int, self::Do::Add), SetLocal(3), Inc(2, 1), Goto(label(0))]);
                        code.mark(1).add(&[Local(3), ReturnValue]).end()
                    }
                    "getAvailableProcessors()I" => self.native("java/lang/Runtime.availableProcessors()I")?,
                    // Null if there are none.
                    "getVmArguments0()[Ljava/lang/String;" if self.given.is_empty() => vec![Const(0), ReturnValue],
                    "getVmArguments0()[Ljava/lang/String;" => {
                        let all = self.given.clone();
                        let all: Vec<_> = (0..).zip(all.iter().map(String::as_str)).collect();
                        self.texts(all.len() as i64, &all)
                    }
                    _ => return None,
                }
            }
            ("java/lang/ProcessEnvironment", "environ()[[B") => self.environment_words(),
            // Random bytes are the kernel's: no provider of the JDK's comes in between. It keeps no algorithm's name.
            ("java/security/SecureRandom", "getDefaultPRNG(Z[B)V" | "setSeed([B)V") => vec![Return],
            ("java/security/SecureRandom", "nextBytes([B)V") => {
                vec![Local(1), Const(0), Local(1), Length, Sys(crate::os::sys::Sys::Random), Return]
            }
            ("jdk/internal/misc/Signal", "findSignal0(Ljava/lang/String;)I") => self.finds_signal(),
            ("jdk/internal/misc/Signal", "handle0(IJ)J") => {
                let mut code = Code::new(&[]);
                // The JVM's own, and one that nobody can say anything of. On macOS also a wrong address.
                let its_own: &[i64] =
                    if self.system.is_mac() { &[3, 4, 8, 9, 10, 11, 17] } else { &[3, 4, 8, 9, 11, 19] };
                for n in its_own {
                    code.add(&[Local(0), Const(*n), IfTwo(self::If::Eq, label(0))]);
                }
                code.add(&[Local(0), Local(1), Sys(Kernel::Heeds), Const(0), ReturnWide]).mark(0);
                code.add(&[ConstWide(-1), ReturnWide]).end()
            }
            ("jdk/internal/misc/Signal", "raise0(I)V") => {
                vec![Sys(Kernel::Me), Local(0), Sys(Kernel::Signals), Pop(1), Return]
            }

            // The bits are what is there.
            ("java/lang/Float", "floatToRawIntBits(F)I" | "intBitsToFloat(I)F") => vec![Local(0), ReturnValue],
            ("java/lang/Double", "doubleToRawLongBits(D)J" | "longBitsToDouble(J)D") => vec![LocalWide(0), ReturnWide],
            ("java/lang/StringUTF16", "isBigEndian()Z") => vec![Const(0), ReturnValue],
            ("java/lang/String", "intern()Ljava/lang/String;") => {
                let (value, coder) = (self.get(class, "value", "[B"), self.get(class, "coder", "B"));
                vec![Local(0), Local(0), value, Local(0), coder, Intern, ReturnValue]
            }
            ("java/lang/Runtime", "availableProcessors()I") => vec![Const(self.processors as i64), ReturnValue],
            ("java/lang/Runtime", "maxMemory()J") if self.heap == 0 => vec![ConstWide(i64::MAX), ReturnWide],
            // Without a limit there is always as much more.
            ("java/lang/Runtime", "totalMemory()J") if self.heap == 0 => {
                vec![Used, ConstWide(SPARE), Do(Ty::Long, self::Do::Add), ReturnWide]
            }
            ("java/lang/Runtime", "freeMemory()J") if self.heap == 0 => vec![ConstWide(SPARE), ReturnWide],
            // Simple: the heap has its full size from the beginning.
            ("java/lang/Runtime", "maxMemory()J" | "totalMemory()J") if self.heap > 0 => {
                vec![ConstWide(self.heap as i64), ReturnWide]
            }
            ("java/lang/Runtime", "freeMemory()J") if self.heap > 0 => {
                vec![ConstWide(self.heap as i64), Used, Do(Ty::Long, self::Do::Sub), ReturnWide]
            }
            ("jdk/internal/misc/VM", "latestUserDefinedLoader0()Ljava/lang/ClassLoader;") => {
                let loader = "getClassLoader0()Ljava/lang/ClassLoader;";
                let loader = self.refer(call(VIRTUAL, "java/lang/Class", loader));
                vec![ProgramCalls, If(self::If::Ne, 4), Const(0), ReturnValue, ProgramCalls, loader, ReturnValue]
            }
            ("jdk/internal/misc/VM", "initialize()V") => vec![Return],
            ("java/util/concurrent/atomic/AtomicLong", "VMSupportsCS8()Z") => vec![Const(1), ReturnValue],
            // It has a body, that reads eight bytes at once where here each has a word. This says that it compared
            // nothing and all is left: its callers then compare one by one.
            ("jdk/internal/util/ArraysSupport", "vectorizedMismatch(Ljava/lang/Object;JLjava/lang/Object;JII)I") => {
                vec![Local(6), Const(-1), Do(Ty::Int, self::Do::Xor), ReturnValue]
            }
            // The archive of classes that HotSpot starts from isn't there.
            ("jdk/internal/misc/CDS", "isDumpingClassList0()Z" | "isDumpingArchive0()Z" | "isSharingEnabled0()Z") => {
                vec![Const(0), ReturnValue]
            }
            // The order of Set.of's and Map.of's elements comes from this. For 0 the JDK would take the time.
            ("jdk/internal/misc/CDS", "getRandomSeedForDumping()J") => {
                vec![ConstWide(self.salt.checked_add(1).unwrap_or(1) as i64), ReturnWide]
            }
            ("jdk/internal/misc/CDS", "initializeFromArchive(Ljava/lang/Class;)V") => vec![Return],
            ("jdk/internal/misc/Unsafe", m) => return self.unsafe_method(m),

            // Ours: no JDK has it.
            ("Net", "send0(II[B)V") => vec![Local(0), Local(1), Local(2), Send, Return],
            ("Net", "receive0(I)[B") => vec![Local(0), Receive, ReturnValue],
            _ => return None,
        })
    }

    /// What the class file says of the method or constructor in local 0.
    fn of_executable(&mut self, what: OfMember) -> Vec<Ins> {
        const METHOD: &str = "java/lang/reflect/Method";
        let is_method = self.refer(Ref::InstanceOf(METHOD.into()));
        let mut code = Code::new(&[]);
        if what == OfMember::Parameters {
            code.add(&[Local(0)]);
        }
        code.add(&[Local(0), is_method, If(self::If::Eq, label(0))]);
        for (i, of) in [(0, METHOD), (1, "java/lang/reflect/Constructor")] {
            for (name, d) in [("clazz", "Ljava/lang/Class;"), ("slot", "I"), ("modifiers", "I")] {
                code.add(&[Local(0), self.get(of, name, d)]);
            }
            code.add(&[AboutMember(what), ReturnValue]);
            if i == 0 {
                code.mark(0);
            }
        }
        code.end()
    }

    /// Many of these have a
    /// body in the JDK, in terms of a stronger one or of bytes in a word; HotSpot has its own code for them, as here.
    fn unsafe_method(&mut self, m: &str) -> Option<Vec<Ins>> {
        const FIELD: &str = "java/lang/reflect/Field";
        let (name, descriptor) = m.split_once('(')?;
        if let Some(code) = self.memory_method(m) {
            return Some(code);
        }
        match name {
            "objectFieldOffset1" => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                return Some(vec![Local(1), Local(2), intern, FieldOffset, ReturnWide]);
            }
            "objectFieldOffset0" | "staticFieldOffset0" => {
                return Some(vec![Local(1), self.get(FIELD, "slot", "I"), Const(0), ReturnWide]);
            }
            "staticFieldBase0" => {
                return Some(vec![Local(1), self.get(FIELD, "clazz", "Ljava/lang/Class;"), StaticBase, ReturnValue]);
            }
            "arrayBaseOffset0" => return Some(vec![Local(1), Scale { first: true }, ReturnValue]),
            "arrayIndexScale0" => return Some(vec![Local(1), Scale { first: false }, ReturnValue]),
            "shouldBeInitialized0" => return Some(vec![Local(1), NeedsInit, ReturnValue]),
            "allocateInstance" => return Some(vec![Local(1), InitClass, Local(1), NewOfClass, ReturnValue]),
            // This, and then as a loader's own.
            "defineClass0" => return Some(self.defines([5, 1, 2, 3, 4, 6])),
            "ensureClassInitialized0" => return Some(vec![Local(1), InitClass, Return]),
            "fullFence" => return Some(vec![Fence, Return]),
            "storeFence" => return Some(vec![StoreFence(Stays::All), Return]),
            "storeStoreFence" => return Some(vec![StoreFence(Stays::Stores), Return]),
            "loadFence" | "loadLoadFence" => return Some(vec![LoadFence, Return]),
            "unpark" => return Some(vec![Local(1), Unpark, Return]),
            "park" => {
                let flag = self.get(THREAD, "interrupted", "Z");
                let mut code = Code::new(&[]);
                self.status_by(&mut code, 2, PARKED, PARKED_TIMED, 8);
                code.add(&Self::counts(true));
                code.add(&[CurrentCarrier, flag, Local(1), Local(2), Until(self::Until::Park)]);
                code.add(self.waits_by_length()).add(&[Park]);
                return Some(code.add(&self.over()).add(&[Return]).end());
            }
            _ => {}
        }
        let (arguments, back) = types(&m[name.len()..]);
        if !descriptor.starts_with("Ljava/lang/Object;J") {
            return None;
        }
        let of_mode = |rest: &str| {
            let kinds = ["Int", "Long", "Reference", "Byte", "Short", "Char", "Boolean", "Float", "Double"];
            let mode = kinds.iter().find_map(|k| rest.strip_prefix(k))?;
            Some(match mode {
                "Volatile" => Order::Volatile,
                "Acquire" | "Release" => Order::AcquireRelease,
                "" | "Opaque" => Order::Plain,
                _ => return None,
            })
        };
        let last = arguments.last()?;
        let wide = |t: &str| matches!(t, "J" | "D");
        let element = |t: &str| if wide(t) && name.ends_with("Opaque") { Element::Whole } else { Element::of(t) };
        // One that isn't at a multiple of its size, which the processors do in parts if they have to: the JDK has code
        // that goes by the parts that are. Not for those with an order, which no processor promises to do so.
        let parts = |d: &str| match d {
            "S" => Some(("Short", "S", 1)),
            "C" => Some(("Char", "C", 1)),
            "I" | "F" => Some(("Int", "I", 3)),
            "J" | "D" => Some(("Long", "J", 7)),
            _ => None,
        };
        let unless_across = |j: &mut Jvm, code: &mut Code, d: &str, at_once: Vec<Ins>, put: bool, order: Order| {
            if let Some((kind, d, over)) = parts(d).filter(|_| order == Order::Plain) {
                code.add(&[Local(2), Const(over), Do(Ty::Int, self::Do::And)]);
                code.add(&[If(self::If::Ne, label(0))]).add(&at_once).mark(0).add(&[Local(0), Local(1)]);
                code.add(&[Local(2), Local(3)]);
                if put {
                    code.add(&[Local(4)]).add(if d == "J" { &[Local(5)] } else { &[] });
                    let of = format!("put{kind}Unaligned(Ljava/lang/Object;J{d})V");
                    code.add(&[j.refer(call(VIRTUAL, "jdk/internal/misc/Unsafe", &of)), Return]);
                } else {
                    let of = format!("get{kind}Unaligned(Ljava/lang/Object;J){d}");
                    let back = if d == "J" { ReturnWide } else { ReturnValue };
                    code.add(&[j.refer(call(VIRTUAL, "jdk/internal/misc/Unsafe", &of)), back]);
                }
            } else {
                code.add(&at_once);
            }
        };
        if let Some(order) = name.strip_prefix("get").and_then(of_mode).filter(|_| arguments.len() == 2) {
            let mut at_once = vec![Local(1), Local(2), GetAt(element(back), order)];
            at_once.extend(if wide(back) { vec![Const(0), ReturnWide] } else { vec![ReturnValue] });
            let mut code = Code::new(&[]);
            unless_across(self, &mut code, back, at_once, false, order);
            return Some(code.end());
        }
        if let Some(order) = name.strip_prefix("put").and_then(of_mode).filter(|_| arguments.len() == 3) {
            let at_once = vec![Local(1), Local(2), Local(4), PutAt(element(last), order), Return];
            let mut code = Code::new(&[]);
            unless_across(self, &mut code, last, at_once, true, order);
            return Some(code.end());
        }
        let swaps = ["compareAndSet", "compareAndExchange", "weakCompareAndSet"].iter().any(|p| name.starts_with(p));
        if swaps && arguments.len() == 4 {
            let new = if wide(last) { 6 } else { 5 };
            let order = match () {
                () if name.ends_with("Acquire") => Swaps::Acquire,
                () if name.ends_with("Release") => Swaps::Release,
                () if name.ends_with("Plain") => Swaps::Plain,
                () => Swaps::Volatile,
            };
            let tells = back != "Z" || name.contains("Exchange");
            let swap = SwapAt(Element::of(last), Swapping { tells, order, weak: name.starts_with("weak") });
            let mut code = vec![Local(1), Local(2), Local(4), Local(new), swap];
            code.extend(if wide(back) { vec![Const(0), ReturnWide] } else { vec![ReturnValue] });
            return Some(code);
        }
        None
    }
}
