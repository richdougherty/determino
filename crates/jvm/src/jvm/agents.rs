//! Java agents: `-javaagent`, and classes that change as they load or later.
//!
//! An agent's jar is on the end of the program's class path. When the JVM is up, the first thread calls the agent's `premain`, before it
//! loads the main class. From then on the agent's transformers are called by the thread that defines a class, with its bytes,
//! before they are read: first those that can't be asked again, then those that can. They aren't told of hidden classes. Of a
//! class of the JDK's the thread that loads it asks once its file is read. It keeps the answer, and begins to load again. What
//! an agent changes later is parsed by its thread, and then all classes of that call change in one step, for which all threads stand still.
//!
//! A JVM attaches an agent to another of its machine, or to itself, by `sun.tools.attach`. A thread of that one then does what the
//! first thread does at the start, and calls `agentmain`. OpenJ9's library does it in Java: who attaches waits at a socket, the other
//! JVM calls back from a thread, and that thread starts the agent. Only the files and the semaphore by which they find each other are
//! the machine's.
//!
//! A method that is under way goes on in its old version, which gets a number of its own as a method, and a class of its own to
//! say which class file it is of. The new version has the old numbers: so whatever calls it, or holds it, leads there.
//!
//! Simple: two threads that load the same class of the JDK's at once may both ask, they are given no protection domain,
//! and a new version isn't verified.

use crate::guest::Stop;
use crate::jvm::classfile::{ClassFile, Member};
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::{loader_in, plain};
use crate::jvm::native::files::{label, Code};
use crate::jvm::Ins::{self, *};
use crate::jvm::{Asked, Element, Handler, If, Jvm, Kind, Method, Ref, Thread, Trouble};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;

const TEXT: &str = "Ljava/lang/String;";
const HANDLER: &str = "openj9/internal/tools/attach/target/AttachHandler";
const IMPLEMENTATION: &str = "sun/instrument/InstrumentationImpl";
const UNSUPPORTED: &str = "java/lang/UnsupportedOperationException";
const TRANSFORM: &str = "transform(Ljava/lang/Module;Ljava/lang/ClassLoader;Ljava/lang/String;Ljava/lang/Class;\
                         Ljava/security/ProtectionDomain;[BZ)[B";

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Agent {
    jar: String,
    options: Option<String>,
    /// Its `Instrumentation`, once there is one.
    pub(crate) object: i64,
    /// It has transformers; and some that can be asked again.
    tells: [bool; 2],
    can_retransform: bool,
    /// What its transformers put before the names of native methods, by the same two kinds.
    #[serde(default)]
    prefixes: [Vec<String>; 2],
    /// It was attached, and this came of its start: 0 if all was well.
    pub started: Option<i64>,
    /// Threads that are in one of its transformers: what they load meanwhile it isn't told of.
    busy: BTreeSet<u32>,
}

/// What agents made of a class file.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Changed {
    /// Before those that can be asked again.
    from: Arc<Vec<u8>>,
    bytes: Arc<Vec<u8>>,
}

/// A class's new version.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Change {
    class: u32,
    file: Arc<ClassFile>,
    /// What transformers are given if they are asked again.
    from: Arc<Vec<u8>>,
}

/// What the JVM's own code does about them.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum About {
    /// This agent's `Instrumentation` is on top.
    IsThere(u32),
    /// How many agents there are; of one's number, its `Instrumentation`.
    HowMany,
    Object,
    /// Whether any agent has transformers.
    Any,
    /// Whether to call this one's now, those that can be asked again or the others. If so the thread is in them.
    Enters(bool),
    Leaves,
    /// Of an `Instrumentation`, the number and a truth: it has transformers.
    Tells(bool),
    /// Its manifest lets it change classes again: the number and a truth.
    MayAgain,
    MayAgainAsked,
    /// Two arrays of bytes: what a class was before those that can be asked again, and after them.
    Keeps,
    /// The name of a class as a text's number: as a String.
    Name,
    /// The same number: the bytes of its file, as a new array.
    File,
    /// The same number: the loader that Java's code says it has, the platform's or none.
    Loader,
    /// A class's name and its loader: the module that its package is in, or null.
    Module,
    /// That number, and the array that the agents gave back, or null if they changed nothing.
    Answered,
    /// The bytes of the class of a Class object, as a new array; null if nobody kept them.
    Original,
    /// A Class object and the array of its new bytes. Whether only those were asked that can be asked again.
    Reads(bool),
    /// None of what this thread has read is to be.
    Forgets,
    /// All that this thread has read is the case.
    Changes,
    /// Whether an agent may change the class of this Class object.
    CanChange,
    /// A process's number and the text of a jar and options: the agent's number there, or -1.
    Attach,
    /// Those two numbers: once it has started, how.
    Attached,
    /// The text of a jar and options: the number of the agent that this JVM has from now on.
    Adds,
    /// That number: this thread starts it, and then has 0 or what went wrong.
    Starts,
    /// The number of a process, as a text: whether it is a JVM.
    IsJvm,
    /// The text of a process, a port and a key: whether that JVM has a thread now that calls back.
    CallsBack,
    /// An array of bytes: two lines for each JVM.
    Jvms,
    /// How this one has started.
    Answers(u32),
    /// The JVM itself says this on stderr.
    Says(u32),
    /// The same on the standard output.
    Prints(u32),
    /// The name of a class file in a jar and an array with its bytes: from now on the boot loader has it.
    ForBoot,
    /// So many classes; and of a number, its Class object, or null.
    Count,
    Nth,
    /// The same of those that a loader was asked for and found, or found through another.
    CountOf,
    NthOf,
    /// Of an `Instrumentation`, the number, the truth whether it is of those that can be asked again, and a prefix. Null: it
    /// has none from now on.
    Prefix,
    Size,
}

impl Agent {
    fn asks(&self, t: u32, again: bool) -> bool {
        self.object != 0 && self.tells[again as usize] && !self.busy.contains(&t)
    }
}

impl Jvm {
    /// `-javaagent:JAR=OPTIONS`.
    pub(crate) fn has_agent(&mut self, text: &str) {
        let (jar, options) = text.split_once('=').map_or((text, None), |(j, o)| (j, Some(o.to_string())));
        let jar = if jar.starts_with('/') { jar.to_string() } else { format!("/app/{jar}") };
        self.class_path += &format!(":{jar}");
        self.agents.push(Agent { jar, options, ..Agent::default() });
        self.starts_otherwise();
    }

    /// The JDK's loader finds the program's classes, as with any class path, and calls the JVM to define them. What it begins with is
    /// made anew.
    pub(crate) fn starts_otherwise(&mut self) {
        self.java_loads = true;
        self.begin();
        if self.width == crate::jvm::Width::Bits32 {
            self.has_32_bits();
        }
    }

    /// The method that starts them all, before the main class is loaded. It leaves a 1.
    pub(crate) fn premains(&mut self) -> u32 {
        let end = "Error occurred during initialization of VM\nagent library failed Agent_OnLoad: instrument\n";
        let (mut code, mut threw) = (Code::new(&[]), vec![]);
        for (i, a) in self.agents.clone().iter().enumerate() {
            let absent = self.dies(&format!("Error opening zip file or JAR manifest missing : {}\n{end}", a.jar), 1);
            let none = format!("Failed to find Premain-Class manifest attribute in {}\n{end}", a.jar);
            let none = self.dies(&none, 1);
            threw.push(self.starts_agent(&mut code, i as u32, ["Premain-Class", "Premain"], [&absent, &none]));
        }
        code.add(&[Const(1), ReturnValue]);
        let at = code.len();
        // Simple: HotSpot says more, of its own code, and aborts, which is the same status for a shell.
        let uncaught = Call(self.method_names["the JVM's call of a handler for what nothing took"]);
        code.add(&[SetLocal(1), CurrentThread, Local(1), uncaught]);
        let fatal = "FATAL ERROR in native method: processing of -javaagent failed, processJavaStart failed\n";
        let code = code.add(&self.dies(fatal, 134)).end();
        let m = self.made("the JVM's start of its agents", 0, 4, code);
        let handlers = threw.into_iter().map(|from| Handler { from, to: from + 1, at, class: None });
        self.methods[m as usize].handlers.extend(handlers);
        m
    }

    /// Reads an agent's manifest, makes its `Instrumentation` and calls it: `how` has the attribute and the method's name. What to do
    /// without the jar and without the attribute. Where the call is, which alone may throw something of the agent's. It uses the first four locals.
    fn starts_agent(&mut self, code: &mut Code, i: u32, how: [&str; 2], without: [&[Ins]; 2]) -> u32 {
        const JAR: &str = "java/util/jar/JarFile";
        const NAMES: &str = "java/util/jar/Attributes";
        let a = self.agents[i as usize].clone();
        let there = self.text_local(&a.jar);
        code.add(&[there, SetLocal(0)]).add(&self.file_at(0, "exists()Z"));
        code.add(&[If(self::If::Ne, label(4 * i))]).add(without[0]).mark(4 * i);
        code.add(&[self.refer(Ref::New(JAR.into())), Dup(1, 0), Local(0)]);
        code.add(&[self.refer(call(SPECIAL, JAR, &format!("<init>({TEXT})V")))]);
        code.add(&[self.refer(call(VIRTUAL, JAR, "getManifest()Ljava/util/jar/Manifest;"))]);
        code.add(&[Dup(1, 0), SetLocal(1), If(self::If::Eq, label(4 * i + 1)), Local(1)]);
        let main = "getMainAttributes()Ljava/util/jar/Attributes;";
        code.add(&[self.refer(call(VIRTUAL, "java/util/jar/Manifest", main)), SetLocal(1)]);
        let value = |j: &mut Jvm, name: &str| {
            [Local(1), j.text_local(name), j.refer(call(VIRTUAL, NAMES, &format!("getValue({TEXT}){TEXT}")))]
        };
        let truth = self.refer(call(STATICALLY, "java/lang/Boolean", &format!("parseBoolean({TEXT})Z")));
        code.add(&value(self, "Boot-Class-Path")).add(&[Dup(1, 0), SetLocal(2), If(self::If::Eq, label(4 * i + 2))]);
        let is_up = how[1] != "Premain";
        code.add(&[there, Local(2), Const(is_up as i64), Call(self.boot_class_path())]).mark(4 * i + 2);
        code.add(&value(self, how[0])).add(&[Dup(1, 0), SetLocal(2), If(self::If::Ne, label(4 * i + 3))]);
        code.mark(4 * i + 1).add(without[1]).mark(4 * i + 3);
        if how[0] == "Agent-Class" {
            let whole = match a.jar.starts_with('/') || self.system.is_windows() {
                true => self.absolute(&a.jar),
                false => format!("{}/{}", self.directory.trim_end_matches('/'), a.jar),
            };
            code.add(&self.warns(&format!("Java agent has been loaded dynamically ({whole})")));
        }
        code.add(&[Const(i as i64)]).add(&value(self, "Can-Retransform-Classes"));
        code.add(&[truth, Agents(About::MayAgain)]);
        code.add(&[self.refer(Ref::New(IMPLEMENTATION.into())), Dup(1, 0), SetLocal(3), Local(3)]);
        code.add(&[ConstWide(i as i64 + 1)]).add(&value(self, "Can-Redefine-Classes")).add(&[truth]);
        code.add(&value(self, "Can-Set-Native-Method-Prefix")).add(&[truth]);
        // From 21 on: whether it says that it was attached.
        let init = match self.version.tells_of_late_agents {
            false => "<init>(JZZ)V",
            true => {
                code.add(&[Const(0)]);
                "<init>(JZZZ)V"
            }
        };
        code.add(&[self.refer(call(SPECIAL, IMPLEMENTATION, init)), Pop(1)]);
        code.add(&[Local(3), Agents(About::IsThere(i)), Local(3), Local(2)]);
        let options = a.options.as_ref().map_or(Const(0), |o| self.text_local(o));
        let starts = self.refer(call(SPECIAL, IMPLEMENTATION, &format!("loadClassAndCall{}({TEXT}{TEXT})V", how[1])));
        code.add(&[options, starts]);
        code.len() - 1
    }

    /// The method that gives the boot loader the jars of a manifest's `Boot-Class-Path`, from the agent's jar and the
    /// attribute's value: paths with a space between, as in a URL. One that isn't absolute is beside the agent's jar. A
    /// third argument says whether the JVM is up: then HotSpot says of a jar that isn't there that it isn't.
    fn boot_class_path(&mut self) -> u32 {
        const NAME: &str = "the JVM's Boot-Class-Path of an agent";
        const FILE: &str = "java/io/File";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let text = |j: &mut Jvm, m: &str| j.refer(call(VIRTUAL, "java/lang/String", m));
        let split = text(self, &format!("split({TEXT})[{TEXT}"));
        let (length, find, part) =
            (text(self, "length()I"), text(self, "indexOf(I)I"), text(self, &format!("substring(II){TEXT}")));
        let decode = self.refer(call(STATICALLY, "sun/net/www/ParseUtil", &format!("decode({TEXT}){TEXT}")));
        let file = |j: &mut Jvm, m: &str| j.refer(call(VIRTUAL, FILE, m));
        let (absolute, path) = (file(self, "isAbsolute()Z"), file(self, &format!("getPath(){TEXT}")));
        let whole = file(self, "getCanonicalFile()Ljava/io/File;");
        let (beside, is_file) = (file(self, "getParentFile()Ljava/io/File;"), file(self, "isFile()Z"));
        let is_directory = file(self, "isDirectory()Z");
        let new = self.refer(Ref::New(FILE.into()));
        let of_text = self.refer(call(SPECIAL, FILE, &format!("<init>({TEXT})V")));
        let of_both = self.refer(call(SPECIAL, FILE, &format!("<init>(Ljava/io/File;{TEXT})V")));
        let reads = Call(self.reads_for_boot());
        // 0 the jar, 1 the value and then its parts, 2 whether it is up, 3 the part, 4 its file, 5 which.
        let print = "java/io/PrintStream";
        let errors = self.field_of(0xb2, "java/lang/System", "err", "Ljava/io/PrintStream;");
        let println = self.refer(call(VIRTUAL, print, &format!("println({TEXT})V")));
        let concat = text(self, &format!("concat({TEXT}){TEXT}"));
        let mut code = Code::new(&[Local(1), self.text_local(" "), split, SetLocal(1), Const(0), SetLocal(5)]);
        code.mark(0).add(&[Local(5), Local(1), Length, IfTwo(self::If::Ge, label(9))]);
        code.add(&[Local(1), Local(5), GetElement(Element::Reference), SetLocal(3)]);
        code.add(&[Local(5), Const(1), Do(crate::jvm::Ty::Int, crate::jvm::Do::Add), SetLocal(5)]);
        code.add(&[Local(3), length, If(self::If::Eq, label(0))]);
        code.add(&[Local(3), Const('?' as i64), find, SetLocal(4), Local(4), If(self::If::Lt, label(1))]);
        code.add(&[Local(3), Const(0), Local(4), part, SetLocal(3)]).mark(1);
        code.add(&[Local(3), decode, SetLocal(3), new, Dup(1, 0), Local(3), of_text, SetLocal(4)]);
        code.add(&[Local(4), absolute, If(self::If::Ne, label(2))]);
        code.add(&[new, Dup(1, 0), new, Dup(1, 0), Local(0), of_text, whole, beside, Local(3), of_both, SetLocal(4)]);
        code.mark(2).add(&[Local(4), is_directory, If(self::If::Eq, label(3))]);
        code.add(&[self.refuse("a directory in the Boot-Class-Path of a Java agent".into())]).mark(3);
        code.add(&[Local(4), is_file, If(self::If::Eq, label(4)), Local(4), path, reads, Goto(label(0))]);
        code.mark(4).add(&[
            Local(2),
            If(self::If::Eq, label(0)),
            errors,
            self.text_local("WARNING: "),
            Local(3),
            concat,
        ]);
        let absent = " not added to bootstrap class loader search: Illegal argument or not JAR file";
        code.add(&[self.text_local(absent), concat, println, Goto(label(0))]);
        let code = code.mark(9).add(&[Return]).end();
        self.made(NAME, 3, 6, code)
    }

    /// The method that gives the boot loader the classes of a jar, whose path it is given.
    /// Simple: all its classes are read now, and not each when it is first needed.
    fn reads_for_boot(&mut self) -> u32 {
        const NAME: &str = "the JVM's addition of a jar to the boot loader's";
        const ZIP: &str = "java/util/zip/ZipInputStream";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let entry = self.refer(call(VIRTUAL, ZIP, "getNextEntry()Ljava/util/zip/ZipEntry;"));
        let name = self.refer(call(VIRTUAL, "java/util/zip/ZipEntry", &format!("getName(){TEXT}")));
        let intern = self.refer(call(VIRTUAL, "java/lang/String", &format!("intern(){TEXT}")));
        let bytes = self.refer(call(VIRTUAL, "java/io/InputStream", "readAllBytes()[B"));
        let mut code = Code::new(&[self.refer(Ref::New(ZIP.into())), Dup(1, 0)]);
        code.add(&self.stream_of(0));
        code.add(&[self.refer(call(SPECIAL, ZIP, "<init>(Ljava/io/InputStream;)V")), SetLocal(1)]);
        code.mark(1).add(&[Local(1), entry, Dup(1, 0), SetLocal(2), If(self::If::Eq, label(2))]);
        code.add(&[Local(2), name, intern, Local(1), bytes, Agents(About::ForBoot), Goto(label(1))]);
        let code = code.mark(2).add(&[Return]).end();
        self.made(NAME, 1, 3, code)
    }

    /// Another JVM, or this one, attaches an agent: its number, and the method in which the thread begins that starts it. Which
    /// methods were made anew, and what has their old code: threads may be in them.
    pub fn attaches(&mut self, text: &str) -> (u32, u32, BTreeMap<u32, u32>) {
        let (jar, options) = text.split_once('=').map_or((text, None), |(j, o)| (j, Some(o.to_string())));
        let (i, old) = self.is_attached(jar.into(), options);
        (i, self.attached(i, jar), old)
    }

    /// One more agent, of a JVM that is up.
    fn is_attached(&mut self, jar: String, options: Option<String>) -> (u32, BTreeMap<u32, u32>) {
        let i = self.agents.len() as u32;
        self.agents.push(Agent { jar, options, ..Agent::default() });
        // They ask agents from now on.
        let mut old = BTreeMap::new();
        for id in 0..self.methods.len() {
            let m = &self.methods[id];
            let defines = ["defineClass1(", "defineClassImpl("].iter();
            let is_one = m
                .name
                .strip_prefix("java/lang/ClassLoader.")
                .is_some_and(|n| defines.clone().any(|d| n.starts_with(d)));
            if is_one && !m.code.is_empty() {
                old.insert(id as u32, self.methods.len() as u32);
                let was = m.clone();
                (self.methods[id].code, self.methods[id].locals) = (vec![], was.arguments);
                self.methods.push(was);
            }
        }
        (i, old)
    }

    /// The method that starts an agent of a JVM that is up: it leaves 0, or a number for what went wrong.
    fn start_of_late(&mut self, i: u32, jar: &str) -> u32 {
        const LOADER: &str = "jdk/internal/loader/ClassLoaders$AppClassLoader";
        let mut code = Code::new(&[]);
        if !self.java_loads {
            // The JVM itself loads its classes, and an agent couldn't be among them.
            code.add(
                &[self.refuse("an agent attached to a JVM whose class path is no more than one directory".into())],
            );
        }
        let app =
            self.refer(call(STATICALLY, "java/lang/ClassLoader", "getSystemClassLoader()Ljava/lang/ClassLoader;"));
        let append = self.refer(call(VIRTUAL, LOADER, &format!("appendToClassPathForInstrumentation({TEXT})V")));
        code.add(&[app, self.text_local(jar), append]);
        let bad = |j: &mut Jvm, text: String| {
            j.texts.push(text);
            [Agents(About::Says(j.texts.len() as u32 - 1)), Const(100), ReturnValue]
        };
        let no_jar = bad(self, format!("Error opening zip file or JAR manifest missing: {jar}\n"));
        let no_class = bad(self, format!("Failed to find Agent-Class manifest attribute from {jar}\n"));
        let at = self.starts_agent(&mut code, i, ["Agent-Class", "Agentmain"], [&no_jar, &no_class]);
        code.add(&[Const(0), ReturnValue]);
        let uncaught = Call(self.method_names["the JVM's call of a handler for what nothing took"]);
        self.texts.push("Agent failed to start!\n".into());
        let says = Agents(About::Says(self.texts.len() as u32 - 1));
        let to = code.len();
        code.add(&[SetLocal(1), CurrentThread, Local(1), uncaught, says, Const(102), ReturnValue]);
        let code = code.end();
        let starts = self.made("the JVM's start of an agent that was attached", 0, 4, code);
        self.methods[starts as usize].handlers.push(Handler { from: at, to: at + 1, at: to, class: None });
        starts
    }

    /// From 21 on a JVM says this of an agent that comes late, unless it was told that one may.
    fn warns(&mut self, what: &str) -> Vec<Ins> {
        const MAY: &str = "-XX:+EnableDynamicAgentLoading";
        if !self.version.tells_of_late_agents || self.given.iter().any(|o| o == MAY) {
            return vec![];
        }
        self.texts.push(format!(
            "WARNING: A {what}\n\
             WARNING: If a serviceability tool is in use, please run with {MAY} to hide this warning\n\
             WARNING: If a serviceability tool is not in use, please run with -Djdk.instrument.traceUsage for more information\n\
             WARNING: Dynamic loading of agents will be disallowed by default in a future release\n"
        ));
        vec![Agents(About::Says(self.texts.len() as u32 - 1))]
    }

    fn attached(&mut self, i: u32, jar: &str) -> u32 {
        let starts = self.start_of_late(i, jar);
        let end = Call(self.method_names["the JVM's end of a thread"]);
        let mut code = self.own_thread("Attach Listener");
        code.add(&[Call(starts), Agents(About::Answers(i)), Local(3), end, Return]);
        self.made("the JVM's thread for who attaches", 2, 4, code.end())
    }

    /// This JVM gets an agent, which a thread of its own is about to start: its number, and the methods made anew.
    pub fn gets_agent(&mut self, text: &str) -> (u32, BTreeMap<u32, u32>) {
        let (jar, options) = text.split_once('=').unwrap_or((text, ""));
        self.is_attached(jar.into(), Some(options.into()))
    }

    /// As `start_of_late`, with what OpenJ9 says of the agent library that starts the agents in Java. It is loaded with the first.
    fn start_on_openj9(&mut self, i: u32) -> u32 {
        let (jar, options) = (self.agents[i as usize].jar.clone(), self.agents[i as usize].options.clone());
        let starts = self.start_of_late(i, &jar);
        let mut code = Code::new(&[Call(starts), SetLocal(0), Local(0), If(self::If::Ne, label(0))]);
        if i == 0 {
            let of = format!("JVM TI agent has been loaded dynamically ({jar}={})", options.unwrap_or_default());
            code.add(&self.warns(&of));
        }
        code.add(&[Const(0), ReturnValue]).mark(0);
        for (n, status) in [100, 102].into_iter().enumerate() {
            self.texts.push(format!(
                "JVMJ9TI064E Agent initialization function Agent_OnAttach failed for library instrument, return code {status}\n"
            ));
            let next = 1 + n as u32;
            code.add(&[Local(0), Const(status), IfTwo(self::If::Ne, label(next))]);
            code.add(&[Agents(About::Says(self.texts.len() as u32 - 1))]).mark(next);
        }
        code.add(&[Local(0), ReturnValue]);
        self.made("the JVM's start of an agent for OpenJ9's library", 0, 1, code.end())
    }

    /// The method in which a thread begins that has OpenJ9's library call back who attaches.
    pub fn calls_back(&mut self, port: u16, key: &str) -> u32 {
        let handler = self.refer(call(STATICALLY, HANDLER, &format!("getMainHandler()L{HANDLER};")));
        let attach = self.refer(call(VIRTUAL, HANDLER, &format!("attachSelf(I{TEXT})V")));
        let key = self.text_local(key);
        let end = Call(self.method_names["the JVM's end of a thread"]);
        let mut code = self.own_thread("Attach API wait loop");
        code.add(&[handler, Const(port as i64), key, attach, Local(3), end, Return]);
        self.made("the JVM's thread for who attaches", 2, 4, code.end())
    }

    /// Where OpenJ9's library meets the machine. Simple: without the files and the semaphore by which JVMs find each other.
    fn openj9s_attach(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (package, class) = class.rsplit_once('/')?;
        if !["openj9/internal/tools/attach/target", "com/ibm/tools/attach/attacher"].contains(&package) {
            return None;
        }
        let intern = self.refer(call(VIRTUAL, "java/lang/String", &format!("intern(){TEXT}")));
        let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
        let of = |name: &str| format!("com/ibm/tools/attach/attacher/{name}");
        let descriptor = self.refer(Ref::New(of("OpenJ9VirtualMachineDescriptor")));
        const PROVIDER: &str = "Lcom/sun/tools/attach/spi/AttachProvider;";
        let begin =
            |rest: &str| call(SPECIAL, &of("OpenJ9VirtualMachineDescriptor"), &format!("<init>({PROVIDER}{rest})V"));
        Some(match (class, method.split('(').next()?) {
            ("AttachHandler", "waitForAttachApiInitialization" | "isAttachApiInitialized") => {
                vec![Const(1), ReturnValue]
            }
            ("AttachHandler", "getVmId") => {
                let text = self.refer(call(STATICALLY, "java/lang/Integer", &format!("toString(I){TEXT}")));
                vec![Sys(crate::jvm::native::sys::Sys::Me), text, ReturnValue]
            }
            ("CommonDirectory", "obtainAttachLock" | "releaseAttachLock")
            | ("OpenJ9VirtualMachine", "lockAllAttachNotificationSyncFiles" | "unlockAllAttachNotificationSyncFiles")
            | ("Reply", "deleteReply") => vec![Return],
            ("CommonDirectory", "countTargetDirectories") => vec![Const(1), ReturnValue],
            ("CommonDirectory", "notifyVm" | "cancelNotify") => vec![Const(0), ReturnValue],
            ("TargetDirectory", "getTargetDirectoryPath") => vec![Local(0), ReturnValue],
            // The name of its folder is the process here.
            ("Reply", "writeReply") => {
                const REPLY: &str = "openj9/internal/tools/attach/target/Reply";
                let me = self.refer(call(STATICALLY, HANDLER, &format!("getVmId(){TEXT}")));
                let file = self.get(REPLY, "replyFile", "Ljava/io/File;");
                let parent = self.refer(call(VIRTUAL, "java/io/File", &format!("getParent(){TEXT}")));
                let is = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
                let port = self.get(REPLY, "portNumber", "Ljava/lang/Integer;");
                let shown = self.refer(call(VIRTUAL, "java/lang/Integer", &format!("toString(){TEXT}")));
                let key = self.get(REPLY, "key", TEXT);
                let gone = Call(self.throws_for("java/io/IOException", "throw that there is no such JVM"));
                let space = self.text_local(" ");
                let mut code = Code::new(&[Local(0), file, parent, SetLocal(1), Local(1), me, is]);
                code.add(&[If(self::If::Ne, label(0)), Local(1), space, concat, Local(0), port, shown, concat]);
                code.add(&[space, concat, Local(0), key, concat, intern, Agents(About::CallsBack)]);
                code.add(&[If(self::If::Ne, label(0)), gone]).mark(0).add(&[Return]).end()
            }
            ("OpenJ9AttachProvider", "getDescriptor") => {
                let init = self.refer(begin(TEXT));
                let mut code = Code::new(&[Local(1), If(self::If::Eq, label(0)), Local(1), intern]);
                code.add(&[Agents(About::IsJvm), If(self::If::Eq, label(0)), descriptor, Dup(1, 0), Local(0)]);
                code.add(&[Local(1), init, ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            ("OpenJ9AttachProvider", "listVirtualMachines") => self.lists_jvms(&of("OpenJ9VirtualMachineDescriptor")),
            ("IPC", "getTempDirImpl") => vec![self.text_local("/tmp"), ReturnValue],
            ("Attachment", "loadAgentLibraryImpl") => {
                let mut code = Code::new(&[Local(2), intern, self.text_local("instrument")]);
                code.add(&[IfTwo(self::If::Eq, label(0)), self.refuse("an agent in native code".into())]).mark(0);
                code.add(&[Local(3), intern, Agents(About::Adds), Agents(About::Starts), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// Of a provider: the JVMs of the machine, each as an object of this class.
    fn lists_jvms(&mut self, descriptor: &str) -> Vec<Ins> {
        const LIST: &str = "java/util/ArrayList";
        let init = format!("<init>(Lcom/sun/tools/attach/spi/AttachProvider;{TEXT}{TEXT})V");
        let (init, descriptor) =
            (self.refer(call(SPECIAL, descriptor, &init)), self.refer(Ref::New(descriptor.into())));
        let list = self.refer(Ref::New(LIST.into()));
        let empty = self.refer(call(SPECIAL, LIST, "<init>()V"));
        let add = self.refer(call(VIRTUAL, LIST, "add(Ljava/lang/Object;)Z"));
        let string = self.refer(Ref::New("java/lang/String".into()));
        let read = self.refer(call(SPECIAL, "java/lang/String", "<init>([B)V"));
        let split = self.refer(call(VIRTUAL, "java/lang/String", &format!("split({TEXT})[{TEXT}")));
        let one = GetElement(Element::Reference);
        let next = [Const(1), Do(crate::jvm::Ty::Int, crate::jvm::Do::Add)];
        let mut code = Code::new(&[list, Dup(1, 0), empty, SetLocal(1), string, Dup(1, 0)]);
        code.add(&[Agents(About::Jvms), read, self.text_local("\n"), split, SetLocal(2), Const(0), SetLocal(3)]);
        code.mark(0).add(&[Local(3), Local(2), Length, IfTwo(self::If::Ge, label(1)), Local(1)]);
        code.add(&[descriptor, Dup(1, 0), Local(0), Local(2), Local(3), one, Local(2), Local(3)]);
        code.add(&next).add(&[one, init, add, Pop(1), Local(3)]).add(&next).add(&next);
        code.add(&[SetLocal(3), Goto(label(0))]).mark(1).add(&[Local(1), ReturnValue]).end()
    }

    /// `sun.tools.attach`: Simple: without the files, the signal and the socket by which a real JVM comes to another.
    fn attach_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        const ABOVE: &str = "sun/tools/attach/HotSpotVirtualMachine";
        const BYTES: &str = "java/io/ByteArrayInputStream";
        let absent = |j: &mut Jvm| Call(j.throws_for("java/io/IOException", "throw that there is no such JVM"));
        Some(match (class, method.split('(').next()?) {
            ("sun/tools/attach/HotSpotAttachProvider", "listVirtualMachines") => {
                self.lists_jvms("sun/tools/attach/HotSpotAttachProvider$HotSpotVirtualMachineDescriptor")
            }
            ("jdk/internal/perf/Perf", "attach0") => vec![absent(self)],
            ("sun/tools/attach/VirtualMachineImpl", "<init>") => {
                let init = format!("<init>(Lcom/sun/tools/attach/spi/AttachProvider;{TEXT})V");
                const FAILS: &str = "java/io/IOException";
                let above = self.refer(call(SPECIAL, ABOVE, &init));
                let intern = self.refer(call(VIRTUAL, "java/lang/String", &format!("intern(){TEXT}")));
                let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
                let mut code = Code::new(&[Local(0), Local(1), Local(2), above, Local(2), intern]);
                code.add(&[Agents(About::IsJvm), If(self::If::Ne, label(0)), self.refer(Ref::New(FAILS.into()))]);
                code.add(&[Dup(1, 0), self.text_local("non existent JVM pid: "), Local(2), concat]);
                code.add(&[self.refer(call(SPECIAL, FAILS, &format!("<init>({TEXT})V"))), Throw]);
                code.mark(0).add(&[Return]).end()
            }
            ("sun/tools/attach/VirtualMachineImpl", "detach") => vec![Return],
            ("sun/tools/attach/VirtualMachineImpl", "execute") => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", &format!("intern(){TEXT}")));
                let id = self.refer(call(VIRTUAL, "com/sun/tools/attach/VirtualMachine", &format!("id(){TEXT}")));
                let number = self.refer(call(STATICALLY, "java/lang/Integer", &format!("parseInt({TEXT})I")));
                let text = self.refer(call(STATICALLY, "java/lang/Integer", &format!("toString(I){TEXT}")));
                let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
                let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
                let mut code = Code::new(&[Local(1), intern, self.text_local("load")]);
                code.add(&[IfTwo(self::If::Eq, label(0)), self.refuse("a word to another JVM but `load`".into())]);
                code.mark(0).add(&[Local(0), id, number, SetLocal(3), Local(3), Local(2), Const(2)]);
                code.add(&[GetElement(Element::Reference), intern, Agents(About::Attach), SetLocal(4), Local(4)]);
                code.add(&[If(self::If::Ge, label(1)), absent(self)]).mark(1);
                code.add(&[Local(3), Local(4), Agents(About::Attached), SetLocal(4)]);
                code.add(&[self.refer(Ref::New(BYTES.into())), Dup(1, 0), self.text_local("return code: ")]);
                code.add(&[
                    Local(4),
                    text,
                    concat,
                    bytes,
                    self.refer(call(SPECIAL, BYTES, "<init>([B)V")),
                    ReturnValue,
                ]);
                code.end()
            }
            _ => return None,
        })
    }

    /// The JVM says this, and the process ends with that status.
    fn dies(&mut self, text: &str, status: i64) -> [Ins; 4] {
        self.texts.push(text.into());
        let says = Agents(About::Says(self.texts.len() as u32 - 1));
        [says, Const(status), Sys(crate::jvm::native::sys::Sys::End), Return]
    }

    /// Of `appendToClassLoaderSearch0`: local 3 is the jar and 4 whether it is for the boot loader.
    fn appends(&mut self) -> Vec<Ins> {
        let app =
            self.refer(call(STATICALLY, "java/lang/ClassLoader", "getSystemClassLoader()Ljava/lang/ClassLoader;"));
        const LOADER: &str = "jdk/internal/loader/ClassLoaders$AppClassLoader";
        let append = self.refer(call(VIRTUAL, LOADER, &format!("appendToClassPathForInstrumentation({TEXT})V")));
        let mut code = Code::new(&[Local(4), If(self::If::Ne, label(0)), app, Local(3), append, Return]);
        code.mark(0).add(&[Local(3), Call(self.reads_for_boot()), Return]).end()
    }

    /// Of `setNativeMethodPrefixes`: local 3 are the prefixes, and 4 whether their transformers can be asked again.
    fn sets_prefixes(&mut self) -> Vec<Ins> {
        let intern = self.refer(call(VIRTUAL, "java/lang/String", &format!("intern(){TEXT}")));
        let mut code = Code::new(&[LocalWide(1), Local(4), Const(0), Agents(About::Prefix), Const(0), SetLocal(5)]);
        code.mark(0).add(&[Local(5), Local(3), Length, IfTwo(self::If::Ge, label(2))]);
        code.add(&[Local(3), Local(5), GetElement(Element::Reference), SetLocal(6)]);
        code.add(&[Local(5), Const(1), Do(crate::jvm::Ty::Int, crate::jvm::Do::Add), SetLocal(5)]);
        code.add(&[Local(6), If(self::If::Eq, label(0)), LocalWide(1), Local(4), Local(6), intern]);
        code.add(&[Agents(About::Prefix), Goto(label(0))]).mark(2).add(&[Return]).end()
    }

    /// The name that a native method would have without its agents' prefixes, if the class has a method of that name that
    /// isn't native: the one that calls it. The machine code is then looked for by that name.
    pub fn without_prefix(&self, method: u32) -> Option<String> {
        let m = &self.methods[method as usize];
        if m.flags & crate::jvm::link::NATIVE == 0 || self.agents.iter().all(|a| a.prefixes.iter().all(Vec::is_empty)) {
            return None;
        }
        let (class, own) = m.name.split_once('.')?;
        let all: Vec<&String> = [0, 1].iter().flat_map(|k| self.agents.iter().flat_map(|a| &a.prefixes[*k])).collect();
        let name = all.iter().rev().fold(own, |name, p| name.strip_prefix(p.as_str()).unwrap_or(name));
        let mut at = (name != own).then_some(m.class);
        while let Some(c) = at {
            let k = &self.classes[c as usize];
            if let Some(there) = self.method_names.get(format!("{}.{name}", k.name).as_str()) {
                let calls_it = self.methods[*there as usize].flags & crate::jvm::link::NATIVE == 0;
                return calls_it.then(|| format!("{class}.{name}"));
            }
            at = k.above;
        }
        None
    }

    /// Of `loadAgent0`: the agent of a program's own jar (`Launcher-Agent-Class`), which local 0 names.
    fn starts_the_launchers(&mut self) -> Vec<Ins> {
        if !self.main.ends_with(".jar") {
            return vec![self.refuse("loadAgent0 of a Java agent without a jar that is the program".into())];
        }
        let failed = Call(self.throws_for("java/lang/InternalError", "throw that an agent of the launcher failed"));
        let jar = self.absolute(&self.main);
        let (i, _) = self.is_attached(jar, Some(String::new()));
        let mut code = Code::new(&[]);
        let none = [failed];
        let at = self.starts_agent(&mut code, i, ["Launcher-Agent-Class", "Agentmain"], [&none, &none]);
        code.add(&[Return]);
        let uncaught = Call(self.method_names["the JVM's call of a handler for what nothing took"]);
        let to = code.len();
        let code = code.add(&[SetLocal(1), CurrentThread, Local(1), uncaught, failed]).end();
        let starts = self.made("the JVM's start of the launcher's agent", 0, 4, code);
        self.methods[starts as usize].handlers.push(Handler { from: at, to: at + 1, at: to, class: None });
        vec![Call(starts), Return]
    }

    /// The classes for which this loader was asked, whoever defined them: its own, and what it found through others.
    /// Simple: of the platform's loader and the boot loader those that they define.
    fn initiated(&mut self, loader: i64) -> Result<Vec<u32>, Stop> {
        let n = self.number_of_loader(loader)?;
        let names: Vec<(Arc<str>, u32)> = self.class_names.iter().map(|(k, c)| (k.clone(), *c)).collect();
        let (arrays, names): (Vec<_>, Vec<_>) = names.into_iter().partition(|(name, _)| name.starts_with('['));
        let mut all = BTreeSet::new();
        for (name, c) in names {
            let k = &self.classes[c as usize];
            let is_there = !k.is_hidden() && k.now.is_none() && !self.unloaded.contains(&c);
            if is_there && loader_in(&name) == n && (n > 0 || self.module_with(&name, 0).1 == loader) {
                all.insert(c);
            }
        }
        // With them their arrays, as far as there are any. OpenJ9 names those of numbers for every loader, HotSpot for none.
        let own: BTreeSet<Arc<str>> = all.iter().map(|c| self.classes[*c as usize].name.clone()).collect();
        let of_numbers = self.flavour.knows_arrays_of_numbers_by_loader;
        for (name, c) in arrays {
            let is = match name.trim_start_matches('[').strip_prefix('L') {
                Some(of) => own.contains(of.trim_end_matches(';')),
                None => of_numbers && name.len() == 2,
            };
            if is {
                all.insert(c);
            }
        }
        Ok(all.into_iter().collect())
    }

    /// The array that `count` and `nth` make, which ask for a class by a number that is on top. It uses the first two of
    /// the locals after the arguments, and one more. Twice as in HotSpot, which counts them first.
    fn class_array(&mut self, first: &[Ins], count: About, nth: About, at: u16) -> Vec<Ins> {
        let [n, array, i] = [at, at + 1, at + 2];
        let mut code = Code::new(first);
        code.add(&[Agents(count), SetLocal(n), Local(n)]);
        code.add(&[self.refer(Ref::NewArray("[Ljava/lang/Class;".into())), SetLocal(array), Const(0), SetLocal(i)]);
        code.mark(0).add(&[Local(i), Local(n), IfTwo(self::If::Ge, label(1)), Local(array), Local(i)]);
        code.add(first).add(&[Local(i), Agents(nth), PutElement(Element::Reference), Local(i), Const(1)]);
        code.add(&[Do(crate::jvm::Ty::Int, crate::jvm::Do::Add), SetLocal(i), Goto(label(0))]);
        code.mark(1).add(&[Local(array), ReturnValue]).end()
    }

    fn text_local(&mut self, text: &str) -> Ins {
        self.refer(Ref::Text(text.into()))
    }

    /// The method that asks transformers: it is given the loader, the class's name with `/`, the Class object if there is one,
    /// the domain, an array with the class's bytes, and whether only those are asked that can be asked again. It leaves such an array.
    fn transformers(&mut self) -> u32 {
        const NAME: &str = "the JVM's call of its agents' transformers";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let module = self.refer(call(VIRTUAL, "java/lang/Class", "getModule()Ljava/lang/Module;"));
        let transform = self.refer(call(SPECIAL, IMPLEMENTATION, TRANSFORM));
        // Without one the JDK takes the loader's unnamed module.
        let mut code = Code::new(&[Local(2), If(self::If::Eq, label(20))]);
        code.add(&[Local(2), module, SetLocal(6), Goto(label(0))]).mark(20);
        // The name can be a text that some loader has just put together.
        let intern = self.refer(call(VIRTUAL, "java/lang/String", &format!("intern(){TEXT}")));
        code.add(&[Local(1), If(self::If::Eq, label(21)), Local(1), intern, SetLocal(1)]).mark(21);
        code.add(&[Local(1), Local(0), Agents(About::Module), SetLocal(6)]).mark(0);
        code.add(&[Local(4), SetLocal(7), Local(5), If(self::If::Ne, label(1))]);
        let mut handlers = vec![];
        let mut next = 2;
        for again in [false, true] {
            if again {
                code.add(&[Local(4), SetLocal(7)]).mark(1);
            }
            let (all, none, on) = (label(next), label(next + 1), label(next + 2));
            code.add(&[Const(0), SetLocal(9)]).mark(next).add(&[
                Local(9),
                Agents(About::HowMany),
                IfTwo(self::If::Ge, none),
            ]);
            code.add(&[Local(9), Agents(About::Enters(again)), If(self::If::Eq, on)]);
            let from = code.len();
            code.add(&[Local(9), Agents(About::Object), Local(6), Local(0), Local(1), Local(2), Local(3), Local(4)]);
            code.add(&[Const(again as i64), transform, SetLocal(8)]);
            let to = code.len();
            code.add(&[
                Local(9),
                Agents(About::Leaves),
                Local(8),
                If(self::If::Eq, on),
                Local(8),
                SetLocal(4),
                Goto(on),
            ]);
            handlers.push(Handler { from, to, at: code.len(), class: None });
            code.add(&[Pop(1), Local(9), Agents(About::Leaves)]).mark(next + 2).add(&[Local(9), Const(1)]);
            code.add(&[Do(crate::jvm::Ty::Int, crate::jvm::Do::Add), SetLocal(9), Goto(all)]).mark(next + 1);
            next += 3;
        }
        code.add(&[Local(5), If(self::If::Ne, label(next)), Local(7), Local(4), Agents(About::Keeps)]).mark(next);
        let code = code.add(&[Local(4), ReturnValue]).end();
        let m = self.made(NAME, 6, 10, code);
        self.methods[m as usize].handlers = handlers;
        m
    }

    /// What asks the agents about a class of the JDK's that is being loaded: it is given the name as a text's number.
    fn asks_of_the_jdks(&mut self) -> u32 {
        const NAME: &str = "the JVM's question to its agents about a class of the JDK's";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let mut code =
            Code::new(&[Local(0), Agents(About::File), SetLocal(1), Local(0), Agents(About::Loader), Local(0)]);
        code.add(&[
            Agents(About::Name),
            Const(0),
            Const(0),
            Local(1),
            Const(0),
            Call(self.transformers()),
            SetLocal(2),
        ]);
        code.add(&[Local(2), Local(1), IfTwo(self::If::Ne, label(0)), Const(0), SetLocal(2)]).mark(0);
        let code = code.add(&[Local(0), Local(2), Agents(About::Answered), Return]).end();
        self.made(NAME, 1, 3, code)
    }

    /// The class file of a class of the JDK's that this thread has just read, or what agents have made of it.
    pub(crate) fn answered_for(&mut self, t: u32, name: &str, file: Arc<ClassFile>) -> Result<Arc<ClassFile>, Trouble> {
        match self.answered.get(name).cloned() {
            Some(None) => Ok(file),
            Some(Some(Changed { from, bytes })) => {
                self.unread.insert(name.into(), from);
                let new = self.read_class(&bytes, Some(name), 0, 0, 0)?;
                let is_native = |m: &&Member| m.flags & crate::jvm::link::NATIVE != 0;
                for m in file.methods.iter().filter(is_native) {
                    let own = new.methods.iter().find(|n| (&n.name, &n.descriptor) == (&m.name, &m.descriptor));
                    if own.is_some_and(|n| !is_native(&n)) {
                        self.not_native.insert(format!("{name}.{}{}", m.name, m.descriptor));
                    }
                }
                Ok(Arc::new(new))
            }
            None if self.agents.iter().any(|a| a.asks(t, false) || a.asks(t, true)) => {
                Err(Trouble::First(self.asks_of_the_jdks()))
            }
            None => Ok(file),
        }
    }

    /// What `defineClass1` does first if there are agents: which locals have the loader, the name with dots, the bytes, from
    /// where, how many, and the domain. The bytes are others afterwards.
    pub(crate) fn asks_agents(&mut self, out: &mut Code, [loader, name, bytes, from, count, domain]: [u16; 6]) {
        if self.agents.is_empty() {
            return;
        }
        const NAME: &str = "the JVM's question to its agents";
        let m = match self.method_names.get(NAME) {
            Some(m) => *m,
            None => {
                let copy = self.refer(call(STATICALLY, "java/util/Arrays", "copyOfRange([BII)[B"));
                let slashes = self.refer(call(VIRTUAL, "java/lang/String", &format!("replace(CC){TEXT}")));
                let mut code = Code::new(&[Agents(About::Any), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
                code.mark(0).add(&[
                    Local(1),
                    If(self::If::Eq, label(1)),
                    Local(1),
                    Const('.' as i64),
                    Const('/' as i64),
                ]);
                code.add(&[slashes, SetLocal(1)]).mark(1).add(&[Local(0), Local(1), Const(0), Local(5)]);
                code.add(&[Local(2), Local(3), Local(3), Local(4), Do(crate::jvm::Ty::Int, crate::jvm::Do::Add), copy]);
                let ask = Call(self.transformers());
                let code = code.add(&[Const(0), ask, ReturnValue]).end();
                self.made(NAME, 6, 6, code)
            }
        };
        out.add(&[loader, name, bytes, from, count, domain].map(Local));
        // Null: there is none to ask.
        out.add(&[Call(m), SetLocal(domain + 1), Local(domain + 1), If(self::If::Eq, label(1)), Local(domain + 1)]);
        out.add(&[Dup(1, 0), SetLocal(bytes), Length, SetLocal(count), Const(0), SetLocal(from)]).mark(1);
    }

    /// The bytes of an array.
    pub(crate) fn whole(&self, array: i64) -> Result<crate::guest::Bytes, Trouble> {
        let Kind::Array(count) = self.object(array)?.kind else {
            return Err(Stop("a class of no array".into()).into());
        };
        Ok(crate::guest::Bytes::At { from: self.bytes_of(array), count })
    }

    /// Of `redefineClasses0` and `retransformClasses0`: the array is local 3.
    fn changes(&mut self, again: bool) -> Vec<Ins> {
        const DEFINITION: &str = "java/lang/instrument/ClassDefinition";
        let class = self.refer(call(VIRTUAL, DEFINITION, "getDefinitionClass()Ljava/lang/Class;"));
        let bytes = self.refer(call(VIRTUAL, DEFINITION, "getDefinitionClassFile()[B"));
        let loader = self.refer(call(VIRTUAL, "java/lang/Class", "getClassLoader0()Ljava/lang/ClassLoader;"));
        let name = self.refer(call(VIRTUAL, "java/lang/Class", &format!("getName(){TEXT}")));
        let slashes = self.refer(call(VIRTUAL, "java/lang/String", &format!("replace(CC){TEXT}")));
        let domain = self.domain_asked();
        let refused = self
            .throws_for("java/lang/instrument/UnmodifiableClassException", "throw that no agent may change a class");
        let mut code = Code::new(&[Agents(About::Forgets), Const(0), SetLocal(4)]);
        code.mark(0).add(&[Local(4), Local(3), Length, IfTwo(self::If::Ge, label(1))]);
        code.add(&[Local(3), Local(4), GetElement(Element::Reference), SetLocal(5)]);
        if again {
            code.add(&[Local(5), SetLocal(6), Local(6), Agents(About::CanChange), If(self::If::Ne, label(2))]);
            code.add(&[Call(refused)]).mark(2).add(&[Local(6), Agents(About::Original), SetLocal(7), Local(7)]);
            // Simple: what was there before the agents is read anew where it came from.
            let same = "getName()Ljava/lang/String;";
            let of = self.refer(call(VIRTUAL, "java/lang/Class", same));
            let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
            let find = "getSystemResourceAsStream(Ljava/lang/String;)Ljava/io/InputStream;";
            let find = self.refer(call(STATICALLY, "java/lang/ClassLoader", find));
            code.add(&[If(self::If::Ne, label(3)), Local(6), of, Const('.' as i64), Const('/' as i64), slashes]);
            code.add(&[self.text_local(".class"), concat, find, SetLocal(8), Local(8), If(self::If::Ne, label(4))]);
            code.add(&[self.refuse("a change of a class that was there before the agents, and has no file".into())]);
            let bytes = self.refer(call(VIRTUAL, "java/io/InputStream", "readAllBytes()[B"));
            code.mark(4).add(&[Local(8), bytes, SetLocal(7)]).mark(3);
        } else {
            code.add(&[Local(5), class, SetLocal(6), Local(6), Agents(About::CanChange), If(self::If::Ne, label(2))]);
            code.add(&[Call(refused)]).mark(2).add(&[Local(5), bytes, SetLocal(7)]);
        }
        let ask = Call(self.transformers());
        code.add(&[Local(6), Local(6), loader, Local(6), name, Const('.' as i64), Const('/' as i64), slashes]);
        code.add(&[Local(6), Local(6), Call(domain), Local(7), Const(again as i64), ask]);
        code.add(&[Agents(About::Reads(again))]);
        code.add(&[Local(4), Const(1), Do(crate::jvm::Ty::Int, crate::jvm::Do::Add), SetLocal(4), Goto(label(0))]);
        code.mark(1).add(&[Agents(About::Changes), Return]).end()
    }

    fn throws_for(&mut self, class: &str, name: &str) -> u32 {
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let init = self.refer(call(SPECIAL, class, "<init>()V"));
        let code = vec![self.refer(Ref::New(class.into())), Dup(1, 0), init, Throw];
        self.made(name, 0, 0, code)
    }

    pub(crate) fn agents_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        if class != IMPLEMENTATION {
            return match self.is_semeru {
                true => self.openj9s_attach(class, method),
                false => self.attach_native(class, method),
            };
        }
        // The first two locals after the object are the agent's number.
        Some(match method.split('(').next()? {
            "setHasTransformers" => vec![LocalWide(1), Local(3), Agents(About::Tells(false)), Return],
            "setHasRetransformableTransformers" => vec![LocalWide(1), Local(3), Agents(About::Tells(true)), Return],
            "isRetransformClassesSupported0" => vec![LocalWide(1), Agents(About::MayAgainAsked), ReturnValue],
            "isModifiableClass0" => vec![Local(3), Agents(About::CanChange), ReturnValue],
            "redefineClasses0" => self.changes(false),
            "retransformClasses0" => self.changes(true),
            "getObjectSize0" => vec![Local(3), Agents(About::Size), ReturnWide],
            "appendToClassLoaderSearch0" => self.appends(),
            "getAllLoadedClasses0" => self.class_array(&[], About::Count, About::Nth, 3),
            "getInitiatedClasses0" => self.class_array(&[Local(3)], About::CountOf, About::NthOf, 4),
            "setNativeMethodPrefixes" => self.sets_prefixes(),
            "loadAgent0" => self.starts_the_launchers(),
            _ => return None,
        })
    }

    /// Whether an agent may change it.
    fn can_change(&self, class: u32) -> bool {
        let k = &self.classes[class as usize];
        k.file.as_ref().is_some_and(|f| !f.hidden) && k.element.is_none()
    }

    /// Which of the classes a program can be told of: those with a file, and neither what is kept of an old version nor
    /// what a collection has let go of.
    fn told_of(&self) -> Vec<u32> {
        let all = (0..).zip(self.classes.iter()).filter(|(_, k)| k.file.is_some() && k.now.is_none());
        all.map(|(c, _)| c).filter(|c| !self.unloaded.contains(c)).collect()
    }

    /// A debugger has other code for a class: it is the case once this thread says so. None: such a class never changes. Or why
    /// not, if something else than code is another; or the class of what a JVM throws for such bytes.
    pub fn takes_new_code(
        &mut self,
        t: u32,
        class: u32,
        bytes: Vec<u8>,
    ) -> Option<Result<Option<&'static str>, &'static str>> {
        self.can_change(class).then(|| match self.reads(t, class, 0, bytes, false) {
            Ok(why) => Ok(why.map(|why| why.0)),
            Err(Trouble::Throw(what, _)) => Err(what),
            Err(_) => Err("java/lang/ClassFormatError"),
        })
    }

    /// The method by which a thread says so. It stays at its second instruction.
    pub fn begins_new_code(&mut self) -> u32 {
        self.made_unnamed(crate::jvm::turned::DEBUGGERS_RETURN, 0, 0, vec![Agents(About::Changes), Goto(1)])
    }

    /// Parses a class's new version, and looks whether it can take the old one's place. If not, it says why, and how
    /// often OpenJ9 writes its warning.
    fn reads(
        &mut self,
        t: u32,
        class: u32,
        array: i64,
        bytes: Vec<u8>,
        again: bool,
    ) -> Result<Option<(&'static str, usize)>, Trouble> {
        let old =
            self.classes[class as usize].file.clone().ok_or(Stop("a new version of a class without a file".into()))?;
        let format = |what: Option<&str>| Trouble::Throw("java/lang/ClassFormatError", what.map(String::from));
        if bytes.first_chunk().is_none_or(|b| u32::from_be_bytes(*b) != 0xcafe_babe) {
            return Err(format(None));
        }
        let mut file = ClassFile::read(&bytes)?;
        if plain(&old.name) != file.name {
            let what = "class names don't match".to_string();
            return Err(Trouble::Throw("java/lang/NoClassDefFoundError", Some(what)));
        }
        if old.program {
            file.not_the_jdks(self.choices.contended_in_programs);
        }
        file.program = old.program;
        if old.loader > 0 {
            file.defined_by(old.loader);
        }
        if let Some(why) = refused(&old, &file) {
            return Ok(Some((why, warnings(&old, &file, why))));
        }
        let from = match self.originals.get(&class) {
            Some(b) if again => b.clone(),
            _ => self.kept_bytes.remove(&array).unwrap_or(bytes).into(),
        };
        self.changes.entry(t).or_default().push(Change { class, file: Arc::new(file), from });
        Ok(None)
    }

    /// All that this thread has read is the case from now on. Which methods a frame that is under way stands in: their
    /// numbers till now, and those that the old versions have.
    pub fn has_changed(&mut self, t: u32) -> BTreeMap<u32, u32> {
        let mut old_ones = BTreeMap::new();
        for Change { class, file, from } in self.changes.remove(&t).unwrap_or_default() {
            let was = self.classes[class as usize].clone();
            let kept = self.classes.len() as u32;
            self.classes.push(crate::jvm::Class { now: Some(class), ..was });
            let old = self.classes[class as usize].file.replace(file.clone()).expect("it has one");
            self.classes[class as usize].flags = file.flags;
            // What instructions of the old version name by a constant is one of the old file's.
            for r in self.refs.iter_mut() {
                match r {
                    Ref::Constant { class: c, .. } | Ref::Site { class: c, .. } if *c == class => *c = kept,
                    Ref::Lambda { site, .. } if site.0 == class => site.0 = kept,
                    _ => {}
                }
            }
            for (asked, _) in self.unlinked.iter_mut() {
                if let Asked::Constant(c, _) = asked {
                    *c = if *c == class { kept } else { *c };
                }
            }
            let key = |c: u32| (c as u64) << 16;
            let mine: Vec<_> = self.resolved.range(key(class)..key(class + 1)).map(|(k, v)| (*k, *v)).collect();
            for (k, v) in mine {
                self.resolved.remove(&k);
                self.resolved.insert(key(kept) | (k & 0xffff), v);
            }
            for (i, m) in file.methods.iter().enumerate() {
                let name = format!("{}.{}{}", file.name, m.name, m.descriptor);
                let id = self.method_names[&*name];
                let is_same = |o: &Member| (&o.name, &o.descriptor) == (&m.name, &m.descriptor);
                debug_assert!(old.methods.iter().any(is_same));
                old_ones.insert(id, self.methods.len() as u32);
                let was = self.methods[id as usize].clone();
                let new = Method {
                    flags: m.flags,
                    member: Some(i as u32),
                    locals: m.code.as_ref().map_or(was.arguments, |c| c.locals as u32),
                    code: vec![],
                    bytecode: vec![],
                    handlers: vec![],
                    instead: None,
                    own: None,
                    ..was.clone()
                };
                self.methods[id as usize] = new;
                self.methods.push(Method { class: kept, ..was });
            }
            self.originals.insert(class, from);
        }
        let now = |m: &mut u32| *m = old_ones.get(m).copied().unwrap_or(*m);
        self.traces.values_mut().flatten().for_each(|(m, _)| now(m));
        self.frozen.values_mut().for_each(|f| f.stands_in(&old_ones));
        old_ones
    }

    /// The class that this one is a version of.
    pub(crate) fn now(&self, class: u32) -> u32 {
        self.classes.get(class as usize).and_then(|k| k.now).unwrap_or(class)
    }

    /// The bytes that a class is about to be defined of, by the text of its name: they are kept if there are agents, who
    /// may ask for them.
    pub(crate) fn keeps_original(&mut self, class: &str, array: i64, bytes: Vec<u8>) {
        if !self.agents.is_empty() {
            let bytes = self.kept_bytes.remove(&array).unwrap_or(bytes);
            self.unread.insert(class.into(), bytes.into());
        }
    }

    pub(crate) fn was_defined(&mut self, class: u32) {
        self.answered.remove(&*self.classes[class as usize].name);
        if let Some(bytes) = self.unread.remove(&*self.classes[class as usize].name) {
            self.originals.insert(class, bytes);
        }
    }
}

/// Ways in which a new version may not differ, in HotSpot's words.
const FIELDS: &str = "change the schema (add/remove fields)";
const ADDED: &str = "add a method";
const DELETED: &str = "delete a method";
const MODIFIERS: &str = "change method modifiers";
/// What OpenJ9 writes then.
const EXTENDED: &str = "JVMVMUT015W Warning: Extended HCR is disabled, enable with -XX:+EnableExtendedHCR. This feature is \
     deprecated. In the future, the extended HCR capability, and the option to enable it, will be completely removed from all \
     versions.\n";

/// How often OpenJ9 says that its extension would allow a change that is refused: twice where a method is gone or has other
/// modifiers and there are as many as before.
fn warnings(old: &ClassFile, new: &ClassFile, why: &str) -> usize {
    let fields = |f: &ClassFile| -> Vec<_> {
        let of_objects = f.fields.iter().filter(|m| m.flags & 8 == 0);
        of_objects.map(|m| (m.name.to_string(), m.descriptor.to_string(), m.flags)).collect()
    };
    match why {
        FIELDS => (fields(old) == fields(new)) as usize,
        ADDED | DELETED | MODIFIERS => 1 + (old.methods.len() == new.methods.len()) as usize,
        _ => 0,
    }
}

/// In which of the ways that HotSpot names a new version differs as it may not.
fn refused(old: &ClassFile, new: &ClassFile) -> Option<&'static str> {
    let bare = |f: &ClassFile| f.interfaces.iter().cloned().collect::<BTreeSet<_>>();
    if old.super_name != new.super_name || bare(old) != bare(new) {
        return Some("change superclass or interfaces");
    }
    if old.flags != new.flags {
        return Some("change the class modifiers");
    }
    let sorted = |names: &[String]| names.iter().cloned().collect::<BTreeSet<_>>();
    let about = |f: &ClassFile| {
        (f.nest_host.clone(), sorted(&f.nest_members), f.record, f.permitted.as_ref().map(|p| sorted(p)))
    };
    if about(old) != about(new) {
        return Some("change the class NestHost, NestMembers, Record, or PermittedSubclasses attribute");
    }
    let fields = |f: &ClassFile| {
        f.fields.iter().map(|m| (m.name.to_string(), m.descriptor.to_string(), m.flags)).collect::<Vec<_>>()
    };
    if fields(old) != fields(new) {
        return Some(FIELDS);
    }
    let find = |f: &ClassFile, m: &Member| {
        f.methods.iter().find(|o| (&o.name, &o.descriptor) == (&m.name, &m.descriptor)).map(|o| o.flags)
    };
    if new.methods.iter().any(|m| find(old, m).is_none()) {
        return Some(ADDED);
    }
    if old.methods.iter().any(|m| find(new, m).is_none()) {
        return Some(DELETED);
    }
    new.methods.iter().any(|m| find(old, m) != Some(m.flags)).then_some(MODIFIERS)
}

impl Thread {
    /// Its frames in these methods go on in their old versions.
    pub fn stands_in(&mut self, old: &BTreeMap<u32, u32>) {
        for f in &mut self.frames {
            f.method = old.get(&f.method).copied().unwrap_or(f.method);
        }
    }

    /// Makes an array with these bytes, on top.
    fn has_array(&mut self, jvm: &mut Jvm, bytes: &[u8]) {
        let at = jvm.make_array(jvm.array_of_bytes(), bytes.len() as u32);
        self.slots.push(at);
        self.first = Some(crate::jvm::First::Fill { at: jvm.bytes_of(at) as i64, bytes: bytes.to_vec(), text: None });
    }

    pub(crate) fn about_agents(
        &mut self,
        jvm: &mut Jvm,
        t: u32,
        about: About,
        answer: crate::guest::Answer,
    ) -> Result<(), Trouble> {
        let number = |n: i64| n as usize - 1;
        match about {
            About::IsThere(i) => jvm.agents[i as usize].object = self.pop(),
            About::HowMany => self.slots.push(jvm.agents.len() as i64),
            About::Object => {
                let i = self.pop();
                self.slots.push(jvm.agents[i as usize].object);
            }
            About::Attach => {
                self.drop(2);
                self.slots.push(answer.word().unwrap_or(-1));
            }
            About::Attached => {
                self.drop(2);
                self.slots.push(answer.word()?);
            }
            About::Adds | About::IsJvm | About::CallsBack => {
                self.drop(1);
                self.slots.push(answer.word()?);
            }
            About::Starts => {
                let i = self.pop() as u32;
                let m = jvm.start_on_openj9(i);
                self.call(jvm, m)?;
            }
            About::Jvms => self.has_array(jvm, &answer.bytes()?),
            About::Answers(i) => jvm.agents[i as usize].started = Some(self.pop()),
            About::Any => {
                let any = jvm.agents.iter().any(|a| a.asks(t, false) || a.asks(t, true));
                self.slots.push(any as i64);
            }
            About::Enters(again) => {
                let i = self.pop();
                let asks = jvm.agents[i as usize].asks(t, again);
                if asks {
                    jvm.agents[i as usize].busy.insert(t);
                }
                self.slots.push(asks as i64);
            }
            About::Leaves => {
                let i = self.pop();
                jvm.agents[i as usize].busy.remove(&t);
            }
            About::Tells(again) => {
                let (tells, _, n) = (self.pop(), self.pop(), self.pop());
                jvm.agents[number(n)].tells[again as usize] = tells != 0;
            }
            About::MayAgain => {
                let (may, n) = (self.pop(), self.pop());
                jvm.agents[n as usize].can_retransform = may != 0;
            }
            About::MayAgainAsked => {
                let (_, n) = (self.pop(), self.pop());
                self.slots.push(jvm.agents[number(n)].can_retransform as i64);
            }
            About::Keeps => {
                let (after, before) = (self.pop(), self.pop());
                if after != before {
                    jvm.kept_bytes.insert(after, answer.bytes()?);
                }
            }
            About::Name => {
                let name = jvm.texts[self.top(0) as usize].clone();
                if let Some(s) = self.text(jvm, &name)? {
                    self.pop();
                    self.slots.push(s);
                }
            }
            About::File => {
                let name = self.pop() as usize;
                let Some(bytes) = jvm.unread.get(&jvm.texts[name]).cloned() else {
                    return crate::guest::stop("a class for the agents whose file nobody kept")?;
                };
                self.has_array(jvm, &bytes);
            }
            About::Loader => {
                let name = self.pop() as usize;
                self.slots.push(jvm.module_with(&jvm.texts[name], 0).1);
            }
            About::Module => {
                let (loader, name) = (self.pop(), self.pop());
                let name = if name == 0 { None } else { Some(jvm.literal(name)?.to_string()) };
                let loader = jvm.number_of_loader(loader)?;
                self.slots.push(name.map_or(0, |n| jvm.module_with(&n, loader).0));
            }
            About::Answered => {
                let (after, name) = (self.pop(), self.pop() as usize);
                let answer = match after {
                    0 => None,
                    _ => {
                        let bytes = answer.bytes()?;
                        let from = jvm.kept_bytes.remove(&after).unwrap_or_else(|| bytes.clone());
                        Some(Changed { from: from.into(), bytes: bytes.into() })
                    }
                };
                jvm.answered.insert(jvm.texts[name].clone(), answer);
            }
            About::Original => {
                let c = jvm.mirrored(self.top(0))?;
                let Some(bytes) = jvm.originals.get(&c).cloned() else {
                    // By its name another may be found: only its own loader knows where it came from.
                    let loader = jvm.loader_of(c);
                    if loader != 0 && !jvm.is_app(jvm.loaders[loader as usize - 1]) {
                        return crate::guest::stop(
                            "a change of a class of the program's own loader that was there before the agents",
                        )?;
                    }
                    self.pop();
                    self.slots.push(0);
                    return Ok(());
                };
                self.pop();
                self.has_array(jvm, &bytes);
            }
            About::Reads(again) => {
                let (array, class) = (self.pop(), self.pop());
                let (class, bytes) = (jvm.mirrored(class)?, answer.bytes()?);
                if let Some((why, warnings)) = jvm.reads(t, class, array, bytes, again)? {
                    if warnings > 0 && jvm.flavour == crate::jvm::flavour::Flavour::OpenJ9 {
                        self.first = Some(crate::jvm::First::Say(2, EXTENDED.repeat(warnings)));
                    }
                    let says = format!("class redefinition failed: attempted to {why}");
                    return Err(Trouble::Throw(UNSUPPORTED, Some(says)));
                }
            }
            About::Forgets => {
                jvm.changes.remove(&t);
            }
            // All threads were told.
            About::Changes => {}
            About::CanChange => {
                let c = jvm.mirrored(self.pop())?;
                self.slots.push(jvm.can_change(c) as i64);
            }
            About::Prints(text) => self.first = Some(crate::jvm::First::Say(1, jvm.texts[text as usize].clone())),
            About::Says(text) => self.first = Some(crate::jvm::First::Say(2, jvm.texts[text as usize].clone())),
            About::ForBoot => {
                let (_, name) = (self.pop(), self.pop());
                if let Some(name) = jvm.literal(name)?.strip_suffix(".class").map(String::from) {
                    jvm.for_boot.entry(name).or_insert(answer.bytes()?.into());
                }
            }
            About::Count => self.slots.push(jvm.told_of().len() as i64),
            About::Nth => {
                let n = self.pop();
                // One may have come since they were counted, but none has gone.
                let c = jvm.told_of()[n as usize];
                self.slots.push(jvm.mirror(c));
            }
            About::CountOf => {
                let loader = self.pop();
                self.slots.push(jvm.initiated(loader)?.len() as i64);
            }
            About::NthOf => {
                let (n, loader) = (self.pop(), self.pop());
                let c = jvm.initiated(loader)?[n as usize];
                self.slots.push(jvm.mirror(c));
            }
            About::Prefix => {
                let (prefix, again) = (self.pop(), self.pop() != 0);
                let (_, n) = (self.pop(), self.pop());
                let prefix = if prefix == 0 { None } else { Some(jvm.literal(prefix)?.to_string()) };
                let all = &mut jvm.agents[number(n)].prefixes[again as usize];
                match prefix {
                    None => all.clear(),
                    Some(p) if p.is_empty() => {}
                    Some(p) => all.push(p),
                }
            }
            About::Size => {
                let o = self.pop();
                let size = jvm.size_of(o)?;
                self.slots.extend([size as i64, 0]);
            }
        }
        Ok(())
    }
}
