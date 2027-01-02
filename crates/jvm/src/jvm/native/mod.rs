//! What the JDK's native methods do, each a list of the interpreter's own instructions, and how a JVM starts. They go by
//! class, name and signature, for all JDKs together (see `jvm/version.rs`); one that isn't here stops the run by its name. A
//! few of the JDK's methods with a body are here too, and say why.

pub(crate) mod art;
pub(crate) mod beans;
pub(crate) mod charsets;
mod classes;
pub mod files;
pub mod foreign;
pub(crate) mod invoke;
mod management;
pub(crate) mod net;
pub(crate) mod newer;
mod notices;
pub(crate) mod objects;
pub(crate) mod older;
mod openj9;
pub(crate) mod processes;
pub(crate) mod reflect;
pub(crate) mod semeru;
mod semeru_beans;
pub mod sys;
mod system;
mod threads;
pub(crate) mod values;
pub(crate) mod windows;
pub(crate) mod zip;
pub(crate) mod zip_files;

use crate::jvm::flavour::Flavour;
use crate::jvm::layout::Width;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::{About, ClassLibrary, Do, Element, Handler, If, Ins, Jvm, Ref, Ty, Until};
use Ins::*;

const THREAD: &str = "java/lang/Thread";
const HOLDER: &str = "java/lang/Thread$FieldHolder";
const GROUP: &str = "java/lang/ThreadGroup";
const STRING: &str = "Ljava/lang/String;";

/// What the JVM says of itself and of the machine it is on: the emulated one, never the one this runs on.
const JVM_PROPERTIES: [(&str, &str); 8] = [
    ("java.home", "/jdk"),
    ("java.vm.specification.name", "Java Virtual Machine Specification"),
    ("java.vm.specification.vendor", "Oracle Corporation"),
    ("java.vm.info", "mixed mode, sharing"),
    ("java.vm.compressedOopsMode", "Zero based"),
    ("sun.boot.library.path", "/jdk/lib"),
    ("sun.nio.MaxDirectMemorySize", "-1"),
    ("jdk.debug", "release"),
];

/// By the names that `SystemProps.Raw` has for their numbers. Those differ between versions and vendors, who add some.
/// A name that a JDK doesn't have is left out.
const PLATFORM_PROPERTIES: [(&str, &str); 9] = [
    ("display_language", "en"),
    ("file_separator", "/"),
    ("line_separator", "\n"),
    ("path_separator", ":"),
    ("stderr_encoding", "UTF-8"),
    ("stdout_encoding", "UTF-8"),
    ("sun_jnu_encoding", "UTF-8"),
    ("file_encoding", "UTF-8"),
    ("native_encoding", "UTF-8"),
];

const OF_LINUX: [(&str, &str); 3] = [("java_io_tmpdir", "/tmp"), ("os_name", "Linux"), ("os_version", "6.18.44")];
const OF_MAC: [(&str, &str); 3] =
    [("java_io_tmpdir", crate::disk::system::MAC_TEMPORARY), ("os_name", "Mac OS X"), ("os_version", "26.0")];

/// Its users' folders are where the disk here has them, too. Its own letters are those of western Europe in a byte each,
/// but the console has UTF-8, as code page 65001: letters that Cp1252 hasn't are seen, too.
const OF_WINDOWS: [(&str, &str); 12] = [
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
];

/// What is said to be free of a heap without a limit.
pub(crate) const SPARE: i64 = 128 << 20;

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
        "getClassFileVersion0()I" => About::Version,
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
        // Android's has another name.
        let renamed = self.flavour == Flavour::Art && class == files::DESCRIPTOR && name == "fd";
        let name = if renamed { "descriptor" } else { name };
        let (class, name, descriptor) = (class.into(), name.into(), descriptor.into());
        self.refer(Ref::Field { op, class, name, descriptor })
    }

    /// From a Thread to who has its status, and the group and whether it is a daemon. In 17 it is the Thread itself.
    pub(crate) fn holder(&mut self) -> Ins {
        if self.version.threads_hold_their_state {
            return Pop(0);
        }
        self.get(THREAD, "holder", "Ljava/lang/Thread$FieldHolder;")
    }

    /// The class of that one.
    pub fn holder_class(&self) -> &'static str {
        if self.version.threads_hold_their_state {
            THREAD
        } else {
            HOLDER
        }
    }

    /// Its field that says whether it is a daemon.
    pub(crate) fn daemon(&self) -> &'static str {
        if self.has_openj9s_thread() {
            "isDaemon"
        } else {
            "daemon"
        }
    }

    /// The field of a Thread that isn't 0 while it lives.
    pub fn handle(&self) -> &'static str {
        if self.has_openj9s_thread() {
            "threadRef"
        } else {
            "eetop"
        }
    }

    /// In OpenJ9's library for 17 the whole class `Thread` is its own.
    pub(crate) fn has_openj9s_thread(&self) -> bool {
        self.has_semerus_library() && self.version.threads_hold_their_state
    }

    /// The constructor of 17 takes the priority of the current thread, and of these there is none before.
    pub(super) fn takes_priority(&mut self, thread: u16) -> Vec<Ins> {
        if self.version.threads_hold_their_state {
            vec![Local(thread), Const(5), self.put(THREAD, "priority", "I")]
        } else {
            vec![]
        }
    }

    pub(crate) fn put_status(&mut self) -> Ins {
        self.put(self.holder_class(), "threadStatus", "I")
    }

    /// The methods that threads begin in. The first thread does what HotSpot does before `main`: the two thread
    /// groups, its own Thread object, and the three phases of the JDK's start.
    pub(crate) fn begin(&mut self) {
        if self.flavour == Flavour::Art {
            return self.begin_art();
        }
        // Another has the monitor: it says so of itself while it waits.
        let mut code = Code::new(&[]);
        if self.version.threads_own_monitors {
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
        end.extend([self.holder(), Const(2)]);
        end.extend([self.put_status(), Local(0), ConstWide(0), self.put(THREAD, self.handle(), "J")]);
        let notify = Call(self.notify(true));
        end.extend([Local(0), notify, Local(0), Leave, Return]);
        match self.class_library {
            ClassLibrary::Semeru => {
                end = self.ends_semeru();
            }
            ClassLibrary::OpenJdk | ClassLibrary::Android => {}
        }
        let end = self.made("the JVM's end of a thread", 1, 1, end);
        // What is thrown meanwhile goes no further than to a line of the JVM's own.
        let takes = if self.has_semerus_library() { "uncaughtException" } else { "dispatchUncaughtException" };
        let uncaught = self.refer(call(VIRTUAL, THREAD, &format!("{takes}(Ljava/lang/Throwable;)V")));
        let string = "java/lang/String";
        let (value, coder) = (self.get(string, "value", "[B"), self.get(string, "coder", "B"));
        let mut code = vec![Local(0), Local(1), uncaught, Return, SetLocal(1), Local(0)];
        code.extend([self.get(THREAD, "name", "Ljava/lang/String;"), SetLocal(2), Local(2), Local(2), value]);
        code.extend([Local(2), coder, Intern, Local(1), Uncaught, Return]);
        let uncaught = self.made("the JVM's call of a handler for what nothing took", 2, 3, code);
        self.methods[uncaught as usize].handlers.push(Handler { from: 0, to: 3, at: 4, class: None });
        let uncaught_method = uncaught;
        let uncaught = Call(uncaught);

        let run = match self.class_library {
            ClassLibrary::Semeru => self.runs_semeru(),
            ClassLibrary::OpenJdk | ClassLibrary::Android => self.runs_if_it_may("stillborn"),
        };
        let code = vec![Local(0), run, Goto(7), SetLocal(1), Local(0), Local(1), uncaught, Local(0), Call(end), Return];
        let m = self.made("the JVM's call of a thread", 1, 2, code);
        self.methods[m as usize].handlers.push(Handler { from: 0, to: 2, at: 3, class: None });

        // When `main` is through, its thread waits for the others, then under a new Thread object runs the hooks, and ends
        // the process. Local 0 is the group, 1 the status: 1 if `main` threw.
        let named = "<init>(Ljava/lang/ThreadGroup;Ljava/lang/String;)V";
        let mut code = vec![Last, self.refer(Ref::New(THREAD.into())), Dup(1, 0), SetLocal(2), SetCurrentThread];
        code.extend(self.takes_priority(2));
        code.extend([Local(2), ConstWide(1), self.put(THREAD, self.handle(), "J"), Local(2), Local(0)]);
        code.extend([self.refer(Ref::Text("DestroyJavaVM".into())), self.refer(call(SPECIAL, THREAD, named))]);
        code.extend(self.status(RUNNABLE));
        code.push(self.refer(call(STATICALLY, "java/lang/Shutdown", "shutdown()V")));
        code.extend([Local(1), Sys(crate::jvm::native::sys::Sys::End), Return]);
        let last = self.made("the JVM's end", 2, 3, code);

        let mut code = if self.has_semerus_library() { self.starts_semeru() } else { self.starts_the_jdk() };
        if !self.java_loads {
            // Before any class of the program's is there. Otherwise Java's code does it.
            code.extend([Call(self.makes_class_paths_domain()), Pop(1)]);
        }
        // Not with the others: what comes before is the same for all main classes, and is done only once for them.
        let set = "setProperty(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;";
        code.extend([self.refer(Ref::Text("sun.java.command".into())), self.refer(Ref::Command)]);
        code.extend([self.refer(call(STATICALLY, "java/lang/System", set)), Pop(1)]);
        let from = code.len() as u32;
        if !self.agents.is_empty() {
            code.extend([Call(self.premains()), Pop(1)]);
        }
        // The first thread's end: it waits for the others, and so on.
        let ends = [Local(0), Call(end), Local(2), Local(3), Call(last), Return];
        let (tells, is_all) = self.tells_first();
        code.extend(tells);
        if is_all {
            // No program runs.
        } else if self.java_loads {
            // As the launcher does it, which for a jar looks into its manifest.
            let check = "checkAndLoadMain(ZILjava/lang/String;)Ljava/lang/Class;";
            let check = self.refer(call(STATICALLY, "sun/launcher/LauncherHelper", check));
            let what = self.refer(Ref::Main);
            let mode = match self.has_main_module() {
                true => 3,
                false if self.main.ends_with(".jar") => 2,
                false => 1,
            };
            code.extend([Const(1), Const(mode), what, check, SetLocal(1)]);
            if self.only_tries() {
                code.extend(ends);
            }
            code.extend([Local(1), InitClass]);
            code.extend([Const(0), self.refer(Ref::Arguments), Local(1), CallMain]);
        } else {
            code.extend([Const(0), self.refer(Ref::Arguments), self.refer(Ref::MainMethod)]);
        }
        let to = code.len() as u32;
        let uncaught = self.refer(Ref::UncaughtOfMain { usual: uncaught_method });
        code.extend([Goto(to + 7), SetLocal(1), Const(1), SetLocal(3), Local(0), Local(1), uncaught]);
        code.extend(ends);
        let m = self.made(crate::jvm::STARTS, 0, 4, code);
        self.dispatches();
        self.methods[m as usize].handlers.push(Handler { from, to, at: to + 1, class: None });
    }

    /// What the first thread does before `main`, as HotSpot has it. Then its Thread object is in local 0, its group in 1 and
    /// 2, and 0 in 3.
    fn starts_the_jdk(&mut self) -> Vec<Ins> {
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
            self.put(THREAD, self.handle(), "J"),
        ]);
        code.extend(self.takes_priority(0));
        code.extend([Local(0), Local(1), self.refer(Ref::Text("main".into()))]);
        code.push(self.refer(call(SPECIAL, THREAD, "<init>(Ljava/lang/ThreadGroup;Ljava/lang/String;)V")));
        if let Some((first, _)) = self.flavour.thread_ids() {
            code.extend([Local(0), ConstWide(first), self.put(THREAD, "tid", "J")]);
        }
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
        // The modules, then the loader of the program's classes. If a module isn't there, it says so itself.
        code.extend([Const(0), Const(0), self.refer(call(STATICALLY, "java/lang/System", "initPhase2(ZZ)I"))]);
        code.extend([self::If(self::If::Eq, code.len() as u32 + 3), Const(1), Sys(crate::jvm::native::sys::Sys::End)]);
        code.push(self.refer(call(STATICALLY, "java/lang/System", "initPhase3()V")));
        if self.version.starts_continuations {
            code.extend([self.refer(Ref::Mirror("jdk/internal/vm/Continuation".into())), InitClass]);
        }
        code
    }

    /// Its processor has 32 bits. There the JVM has no continuations, and doesn't begin with their class.
    pub fn has_32_bits(&mut self) {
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

    pub(crate) fn native(&mut self, name: &str) -> Option<Vec<Ins>> {
        let (class, method) = name.split_once('.')?;
        if matches!(method, "registerNatives()V" | "initIDs()V") {
            return Some(vec![Return]);
        }
        if self.has_semerus_library() && semeru::is_java_there(class, method) {
            return None;
        }
        if self.flavour == Flavour::Art {
            if let Some(code) = self.art_native(class, method).or_else(|| self.art_rest(class, method)) {
                return Some(self.with_arguments(class, method, code));
            }
            if (class, method) == ("java/lang/Class", "getEnumConstantsShared()[Ljava/lang/Object;") {
                // Java code there, and about other fields than OpenJDK's.
                return None;
            }
        }
        if let Some((class, method)) = (self.version.names)(class, method) {
            return self.native_of(&class, &method);
        }
        self.native_of(class, method)
    }

    fn native_of(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        if self.flavour == Flavour::Art {
            if let Some(code) = self.art_native(class, method).or_else(|| self.art_rest(class, method)) {
                return Some(self.with_arguments(class, method, code));
            }
        }
        // The first ones have some methods of classes that belong to the last.
        self.semeru_native(class, method)
            .or_else(|| self.openj9_native(class, method))
            .or_else(|| self.file_native(class, method))
            .or_else(|| self.net_native(class, method))
            .or_else(|| self.zip_native(class, method))
            .or_else(|| self.invoke_native(class, method))
            .or_else(|| self.collector_native(class, method))
            .or_else(|| self.modules_native(class, method))
            .or_else(|| self.continuation_native(class, method))
            .or_else(|| self.threads_native(class, method))
            .or_else(|| self.objects_native(class, method))
            .or_else(|| self.classes_native(class, method))
            .or_else(|| self.system_native(class, method))
            .or_else(|| self.management_native(class, method))
            .or_else(|| self.agents_native(class, method))
            .or_else(|| self.foreign_native(class, method))
    }
}
