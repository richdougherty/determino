//! What the JDK asks of the system to start a process and to look after it, and the signals.

use super::*;
use crate::guest::calls::flags;
use crate::jvm::flavour::OF_OPENJ9;
use crate::jvm::native::sys::{Sys, What};

/// Signals by name on Linux, macOS and Windows; 0: there is none.
const SIGNALS: [(&str, [i64; 3]); 31] = [
    ("HUP", [1, 1, 0]),
    ("INT", [2, 2, 2]),
    ("QUIT", [3, 3, 0]),
    ("ILL", [4, 4, 4]),
    ("TRAP", [5, 5, 0]),
    ("ABRT", [6, 6, 22]),
    ("BUS", [7, 10, 0]),
    ("FPE", [8, 8, 8]),
    ("KILL", [9, 9, 0]),
    ("USR1", [10, 30, 0]),
    ("SEGV", [11, 11, 11]),
    ("USR2", [12, 31, 0]),
    ("PIPE", [13, 13, 0]),
    ("ALRM", [14, 14, 0]),
    ("TERM", [15, 15, 15]),
    ("BREAK", [0, 0, 21]),
    ("CHLD", [17, 20, 0]),
    ("CONT", [18, 19, 0]),
    ("STOP", [19, 17, 0]),
    ("TSTP", [20, 18, 0]),
    ("TTIN", [21, 21, 0]),
    ("TTOU", [22, 22, 0]),
    ("URG", [23, 16, 0]),
    ("XCPU", [24, 24, 0]),
    ("XFSZ", [25, 25, 0]),
    ("VTALRM", [26, 26, 0]),
    ("PROF", [27, 27, 0]),
    ("WINCH", [28, 28, 0]),
    ("IO", [29, 23, 0]),
    ("POLL", [29, 0, 0]),
    ("SYS", [31, 12, 0]),
];

/// Those that only HotSpot knows by name, and only OpenJ9.
const HOTSPOTS: [(&str, [i64; 3]); 5] =
    [("CLD", [17, 0, 0]), ("STKFLT", [16, 0, 0]), ("PWR", [30, 0, 0]), ("EMT", [0, 7, 0]), ("INFO", [0, 29, 0])];
const OPENJ9S: [(&str, [i64; 3]); 1] = [("IOT", [6, 6, 0])];

/// The method in which the thread begins that tells of a signal.
pub(crate) const DISPATCHES: &str = "the JVM's word of a signal";

/// If there is no more pipe, the ends of those made before, in these locals, are closed, and this throws. Of one that wasn't made the
/// second is -1.
fn or_closes(code: &mut Code, throws: u32, made: impl ExactSizeIterator<Item = (u16, u16)>) {
    // Nine instructions for each.
    let on = code.len() + 3 + 9 * made.len() as u32;
    code.add(&[Dup(1, 0), If(self::If::Ge, on)]);
    for (theirs, ours) in made {
        let next = code.len() + 9;
        code.add(&[Local(ours), Const(-1), IfTwo(self::If::Eq, next)]);
        code.add(&[Local(ours), Sys(Sys::Close), Pop(1), Local(theirs), Sys(Sys::Close), Pop(1)]);
    }
    code.add(&[Call(throws)]);
}

impl Jvm {
    /// A child's ends of the pipes are in 11 to 13, one's own in 14 to 16.
    pub(super) fn forks(&mut self) -> Vec<Ins> {
        let (pipe, exec) = (self.throw_start("Bad file descriptor"), self.throw_start("Exec failed"));
        let mut code = Code::new(&[]);
        for i in 0..3 {
            let (theirs, ours, on) = (11 + i, 14 + i, label(i as u32));
            code.add(&[Const(-1), SetLocal(ours), Local(9), Const(i as i64), GetElement(Element::Int)]);
            code.add(&[SetLocal(theirs), Local(theirs), Const(-1), IfTwo(self::If::Ne, on)]);
            code.add(&[Sys(Sys::Make(What::Pipe))]);
            or_closes(&mut code, pipe, (0..i).map(|i| (11 + i, 14 + i)));
            // The one to read is above.
            let (first, then) = if i == 0 { (theirs, ours) } else { (ours, theirs) };
            code.add(&[SetLocal(first), SetLocal(then)]).mark(i as u32);
        }
        // Its errors go where its output does.
        code.add(&[Local(3), Local(4), Local(6), Local(8), Local(11), Local(12)]);
        code.add(&[Local(10), If(self::If::Eq, label(3)), Local(12), Goto(label(4))]).mark(3);
        code.add(&[Local(13)]).mark(4).add(&[Sys(Sys::Launch), SetLocal(17)]);
        for i in 0..3 {
            let (theirs, ours, on, next) = (11 + i, 14 + i, label(10 + i as u32), label(20 + i as u32));
            code.add(&[Local(ours), Const(-1), IfTwo(self::If::Eq, on), Local(theirs), Sys(Sys::Close), Pop(1)]);
            code.add(&[Local(17), If(self::If::Ge, on), Local(ours), Sys(Sys::Close), Pop(1), Goto(next)]);
            code.mark(10 + i as u32);
            code.add(&[Local(17), If(self::If::Lt, next), Local(9), Const(i as i64), Local(ours)]);
            code.add(&[PutElement(Element::Int)]).mark(20 + i as u32);
        }
        code.add(&[Local(17)]).or(exec, &[]).add(&[ReturnValue]).end()
    }

    /// Throws an IOException with these words, the error's number and what it is called.
    fn throw_start(&mut self, words: &str) -> u32 {
        if self.version.tells_a_failed_start_in_short {
            return self.throw_told("error=", ", ", "");
        }
        self.throw_told(&format!("{words}, error: "), " (", ") ")
    }

    /// The same with these words before, between and after.
    fn throw_told(&mut self, before: &str, between: &str, after: &str) -> u32 {
        let name = format!("throw IOException for a start: {before}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        const CLASS: &str = "java/io/IOException";
        let concat = "concat(Ljava/lang/String;)Ljava/lang/String;";
        let concat = self.refer(call(VIRTUAL, "java/lang/String", concat));
        let number = self.refer(call(STATICALLY, "java/lang/String", "valueOf(I)Ljava/lang/String;"));
        let mut code = vec![self.refer(Ref::New(CLASS.into())), Dup(1, 0)];
        code.push(self.refer(Ref::Text(before.into())));
        code.extend(self.number_for_java(0));
        code.extend([
            number,
            concat,
            self.refer(Ref::Text(between.into())),
            concat,
            Local(0),
            Call(self.error_text(false)),
        ]);
        code.extend([concat, self.refer(Ref::Text(after.into())), concat]);
        code.extend([self.refer(call(SPECIAL, CLASS, "<init>(Ljava/lang/String;)V")), Throw]);
        self.made(&name, 1, 1, code)
    }

    /// Windows's. The handle of a process is its number, far above those of open files; so there is nothing to close.
    pub(super) fn windows_process(&mut self, method: &str) -> Option<Vec<Ins>> {
        const HANDLES: i64 = 1 << 20;
        let sub = Do(Ty::Int, self::Do::Sub);
        let number = [Local(0), Const(HANDLES), sub];
        let begun = |code: &mut Code, on: u32| {
            code.add(&number).add(&[Sys(Sys::Since), If(self::If::Ge, on)]);
        };
        // The JDK takes 259, which is what Windows says of one that runs, for running up to 21.
        const RUNS: i64 = 259;
        let status = [Const(1), Sys(Sys::WaitFor)];
        let mut code = Code::new(&[]);
        Some(match method {
            "getStillActive()I" => vec![Const(RUNS), ReturnValue],
            "getExitCodeProcess(J)I" => {
                begun(&mut code, label(0));
                code.add(&number).add(&status).add(&[ReturnValue]).mark(0).add(&[Const(RUNS), ReturnValue]).end()
            }
            "isProcessAlive(J)Z" => {
                begun(&mut code, label(0));
                if self.version.asks_whether_a_process_runs {
                    code.add(&number).add(&status).add(&[Const(RUNS), IfTwo(self::If::Eq, label(0))]);
                }
                code.add(&[Const(0), ReturnValue]).mark(0).add(&[Const(1), ReturnValue]).end()
            }
            "waitForInterruptibly(J)V" => {
                code.add(&number).add(&[Const(0), Const(0), Sys(Sys::Awaits), Pop(1), Return]).end()
            }
            "waitForTimeoutInterruptibly(JJ)V" => {
                code.add(&number).add(&[Local(2), Until(self::Until::Poll), Sys(Sys::Awaits), Pop(1), Return]).end()
            }
            "terminateProcess(J)V" => {
                let kill = Const(crate::guest::calls::KILL as i64);
                code.add(&number).add(&[kill, Sys(Sys::Signals), Pop(1), Return]).end()
            }
            "getProcessId0(J)I" => code.add(&number).add(&[ReturnValue]).end(),
            "closeHandle(J)Z" => vec![Const(1), ReturnValue],
            "openForAtomicAppend(Ljava/lang/String;)J" => {
                let io = self.throw_io("java/io/IOException");
                let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
                let how = (flags::WRITE | flags::MAKE | flags::APPEND) as i64;
                code.add(&[Local(0), bytes, Const(how), Const(0o666), Sys(Sys::Open)]).or(io, &[]);
                code.add(&[Const(0), ReturnWide]).end()
            }
            "create(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[JZ)J" => self.creates(HANDLES),
            _ => return None,
        })
    }

    /// The child's ends are in 5 to 7, one's own in 8 to 10.
    fn creates(&mut self, handles: i64) -> Vec<Ins> {
        let pipe = self.throw_told("CreatePipe error=", ", ", "");
        let wrong = self.throw_told("CreateProcess error=", ", ", "");
        let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
        let mut code = Code::new(&[]);
        for i in 0..3 {
            let (theirs, ours, on) = (5 + i, 8 + i, label(i as u32));
            code.add(&[Const(-1), SetLocal(ours)]);
            if i == 2 {
                // Its errors go where its output does.
                code.add(&[Local(6), SetLocal(theirs), Local(4), If(self::If::Ne, on)]);
            }
            code.add(&[Local(3), Const(i as i64), GetElement(Element::Wide), Pop(1), SetLocal(theirs)]);
            code.add(&[Local(theirs), Const(-1), IfTwo(self::If::Ne, on)]);
            code.add(&[Sys(Sys::Make(What::Pipe))]);
            or_closes(&mut code, pipe, (0..i).map(|i| (5 + i, 8 + i)));
            let (first, then) = if i == 0 { (theirs, ours) } else { (ours, theirs) };
            code.add(&[SetLocal(first), SetLocal(then)]).mark(i as u32);
        }
        code.add(&[Local(0), bytes, SetLocal(0)]);
        for (i, text) in [1, 2].into_iter().enumerate() {
            let on = label(3 + i as u32);
            code.add(&[Local(text), If(self::If::Eq, on), Local(text), bytes, SetLocal(text)]).mark(3 + i as u32);
        }
        code.add(&[Local(0), Local(0), Local(1), Local(2), Local(5), Local(6), Local(7)]);
        code.add(&[Sys(Sys::Launch), SetLocal(11)]);
        for i in 0..3 {
            let (theirs, ours, on, next) = (5 + i, 8 + i, label(10 + i as u32), label(20 + i as u32));
            code.add(&[Local(ours), Const(-1), IfTwo(self::If::Eq, on), Local(theirs), Sys(Sys::Close), Pop(1)]);
            code.add(&[Local(11), If(self::If::Ge, on), Local(ours), Sys(Sys::Close), Pop(1), Goto(next)]);
            code.mark(10 + i as u32).add(&[Local(3), Const(i as i64), Local(ours)]);
            code.add(&[Const(0), PutElement(Element::Wide)]).mark(20 + i as u32);
        }
        code.add(&[Local(11)])
            .or(wrong, &[])
            .add(&[Const(handles), Do(Ty::Int, self::Do::Add), Const(0), ReturnWide])
            .end()
    }

    /// Waits for a child: how it ended, or -2 for one that isn't the process's.
    pub(super) fn waits_for_child(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Local(0), Local(2), Sys(Sys::WaitFor), SetLocal(3), Local(3)]);
        code.add(&[If(self::If::Ge, label(0)), Const(-2), ReturnValue]).mark(0).add(&[Local(3), ReturnValue]).end()
    }

    /// `NAME`, `value` and so on, as bytes.
    pub(super) fn environment_words(&mut self) -> Vec<Ins> {
        let all = self.environment.clone();
        let pairs = all.iter().filter_map(|e| e.split_once('='));
        let all: Vec<_> = pairs.flat_map(|(name, value)| [name.to_string(), value.to_string()]).collect();
        self.texts_in_bytes(all)
    }

    /// Where the JVM looks for the libraries of native methods, as `java.library.path` has it unless an option says so.
    /// As OpenJDK's own builds have it: a Linux distribution may have folders of its own there.
    pub(super) fn library_path(&self) -> String {
        let set = |name: &str| {
            let is = |n: &str| if self.system.is_windows() { n.eq_ignore_ascii_case(name) } else { n == name };
            self.environment.iter().find_map(|e| e.split_once('=').filter(|e| is(e.0)).map(|e| e.1.to_string()))
        };
        if self.system.is_windows() {
            // Beside the program, in its own folders, and where one is.
            let first =
                [r"C:\jdk\bin", r"C:\Windows\Sun\Java\bin", r"C:\Windows\system32", r"C:\Windows"].map(String::from);
            return first.into_iter().chain(set("PATH")).chain([".".into()]).collect::<Vec<_>>().join(";");
        }
        let mut all = vec![];
        if self.system.is_mac() {
            let home = self.here.get("user_home").unwrap_or(&self.home);
            all.extend(set("DYLD_LIBRARY_PATH").into_iter().chain(set("JAVA_LIBRARY_PATH")));
            all.push(format!("{home}/Library/Java/Extensions"));
            all.extend(["", "/Network", "/System"].map(|of| format!("{of}/Library/Java/Extensions")));
            all.extend(["/usr/lib/java".into(), ".".into()]);
        } else if self.flavour.compiles_statements {
            all.push(OF_OPENJ9.into());
            all.extend(set("LD_LIBRARY_PATH"));
            all.push("/usr/lib64:/usr/lib".into());
        } else {
            all.extend(set("LD_LIBRARY_PATH"));
            all.push("/usr/java/packages/lib".into());
            all.push(
                if self.width == Width::Bits64 { "/usr/lib64:/lib64:/lib:/usr/lib" } else { "/lib:/usr/lib" }.into(),
            );
        }
        all.join(":")
    }

    /// Of an OpenJ9 with its own library: what it was started with, and what it added. Simple: without the options that
    /// its file of default options holds.
    pub(super) fn arguments_of_semeru(&mut self) -> Vec<Ins> {
        let libraries = OF_OPENJ9;
        let mut all: Vec<_> = vec![
            "-Xoptionsfile=/jdk/lib/options.default".into(),
            format!("-Dcom.ibm.oti.vm.bootstrap.library.path={libraries}"),
            format!("-Dsun.boot.library.path={libraries}"),
            format!("-Djava.library.path={}", self.library_path()),
            "-Djava.home=/jdk".into(),
            format!("-Duser.dir={}", self.directory),
        ];
        all.extend(self.given.iter().cloned());
        let command = self.program_line();
        all.push(format!("-Djava.class.path={}", self.class_path));
        all.extend([format!("-Dsun.java.command={command}"), "-Dsun.java.launcher=SUN_STANDARD".into()]);
        self.texts_in_bytes(all)
    }

    fn texts_in_bytes(&mut self, all: Vec<String>) -> Vec<Ins> {
        let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
        let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray("[[B".into()))];
        for (i, text) in (0..).zip(all) {
            code.extend([Dup(1, 0), Const(i), self.refer(Ref::Text(text)), bytes, PutElement(Element::Reference)]);
        }
        code.push(ReturnValue);
        code
    }

    /// The number of the signal with this name, or -1.
    pub(super) fn finds_signal(&mut self) -> Vec<Ins> {
        let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
        let which = if self.system.is_windows() { 2 } else { self.system.is_mac() as usize };
        let own = if self.flavour == crate::jvm::Flavour::OpenJ9 { &OPENJ9S[..] } else { &HOTSPOTS };
        let mut code = Code::new(&[]);
        for (i, (name, numbers)) in (0..).zip(SIGNALS.iter().chain(own).filter(|s| s.1[which] != 0)) {
            let name = self.refer(Ref::Text(name.to_string()));
            code.add(&[Local(0), name, equals, If(self::If::Eq, label(i)), Const(numbers[which]), ReturnValue]).mark(i);
        }
        code.add(&[Const(-1), ReturnValue]).end()
    }

    /// The beginning of a thread that the JVM itself starts: a daemon of this name, in local 3. Local 1 is the Thread object of any
    /// other thread.
    pub(crate) fn own_thread(&mut self, name: &str) -> Code {
        let holder = self.holder();
        let group = self.get(self.holder_class(), "group", "Ljava/lang/ThreadGroup;");
        let parent = self.get(GROUP, "parent", "Ljava/lang/ThreadGroup;");
        let mut code = Code::new(&[Local(1), holder, group, SetLocal(2)]);
        code.mark(0).add(&[
            Local(2),
            parent,
            If(self::If::Eq, label(1)),
            Local(2),
            parent,
            SetLocal(2),
            Goto(label(0)),
        ]);
        code.mark(1).add(&[self.refer(Ref::New(THREAD.into())), Dup(1, 0), SetLocal(3), SetCurrentThread]);
        code.add(&self.takes_priority(3));
        code.add(&[Local(3), ConstWide(1), self.put(THREAD, self.handle(), "J"), Local(3), Local(2)]);
        let named = "<init>(Ljava/lang/ThreadGroup;Ljava/lang/String;)V";
        code.add(&[self.refer(Ref::Text(name.into())), self.refer(call(SPECIAL, THREAD, named))]);
        code.add(&[Local(3), holder, Const(1), self.put(self.holder_class(), self.daemon(), "Z")]);
        let priority = if self.flavour == crate::jvm::Flavour::OpenJ9 { 10 } else { 9 };
        code.add(&[Local(3), holder, Const(priority), self.put(self.holder_class(), "priority", "I")]);
        code.add(&self.status(RUNNABLE));
        code
    }

    /// Where the thread begins that tells Java's code of a signal: its number, and the Thread object of any other thread.
    pub(super) fn dispatches(&mut self) {
        let mut code = self.own_thread("Signal Dispatcher");
        code.add(&[Local(0), self.refer(call(STATICALLY, "jdk/internal/misc/Signal", "dispatch(I)V"))]);
        let end = Call(self.method_names["the JVM's end of a thread"]);
        code.add(&[Local(3), end, Return]);
        self.made(DISPATCHES, 2, 4, code.end());
    }
}
