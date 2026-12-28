//! Helpers for whoever drives a world by hand, a step at a time: a test, or a person at the command line. Nothing
//! here is part of a world. What proves useful in tests is what a debugger's commands could be.

use crate::disk::{Disk, Error, Own, Place, What};
use crate::guest::{stop, Answer, Bytes, Of, PathCall, Request, Stop};
use crate::jvm::collect::Idle;
use crate::jvm::image::Image;
use crate::jvm::intrinsics::Way;
use crate::jvm::layout::Width;
use crate::jvm::limits::Fails;
use crate::jvm::version;
use crate::jvm::Jvm;
use crate::memory::arm::{Barrier, Later};
use crate::memory::power;
use crate::memory::{Memory, Order, Swap};
use crate::net::sockets::{Socket, State};
use crate::os::clock::{Clock, Deadline};
use crate::os::ports::Act;
use crate::os::stretch::Stretch;
use crate::os::{Body, Machine, Process, Program, Thing};
use crate::scripted::{Call, Told};
use crate::world::{Step, World};
use std::collections::BTreeMap;
use std::path::Path;
use std::sync::{Arc, Mutex};

/// What another JVM on a machine is told; the rest is as for the machine's first.
#[derive(Clone, Debug, Default)]
pub struct Java<'a> {
    pub main: &'a str,
    /// As in [`java_machine_with`]. None: that of the machine's first JVM, or the jar.
    pub class_path: Option<&'a str>,
    /// A directory of more class files, or a jar, for the machine's disk.
    pub files: Option<&'a Path>,
    pub arguments: Vec<String>,
    pub options: Vec<String>,
    /// `NAME=value` each. None: that of the machine's first JVM.
    pub environment: Option<Vec<String>>,
    /// None: another than the first's.
    pub seed: Option<u64>,
    /// 0: as usual.
    pub stack: u32,
    pub heap: u64,
}

/// A thread: machine, process, thread.
pub type Who = (u32, u32, u32);

/// The parts of a machine that [`World::look`] shows, and the network.
pub const COMPONENTS: [&str; 9] = ["clock", "threads", "memory", "locks", "jvm", "gone", "disk", "console", "net"];

/// A machine with one JVM process, for a main class. On its disk: the files of a directory outside, and the JDK of this
/// computer. Or a jar file with its own main class; or a jar and one of its classes.
pub fn java_machine(name: &str, memory: Memory, classes: &Path, main: &str) -> Result<Machine, String> {
    java_machine_on(Image::of_this_computer()?, name, memory, classes, None, main)
}

/// The same with a class path: names of jars and directories within that directory, with commas between them. The main
/// class can be a jar, that is then all of the path.
pub fn java_machine_with(
    name: &str,
    memory: Memory,
    files: &Path,
    class_path: &str,
    main: &str,
) -> Result<Machine, String> {
    java_machine_on(Image::of_this_computer()?, name, memory, files, Some(class_path), main)
}

/// Either of them, with this JDK. The files can also be a class path as the `java` command has it on this computer, of
/// directories and jars from anywhere: those that aren't there are left out, as it does.
pub fn java_machine_on(
    jdk: Image,
    name: &str,
    memory: Memory,
    files: &Path,
    class_path: Option<&str>,
    main: &str,
) -> Result<Machine, String> {
    let jar = jar_of(files);
    let is_jar = class_path.is_none() && files.extension().is_some_and(|e| e == "jar");
    let main = if is_jar && main.is_empty() { &jar } else { main };
    let mut m = Machine::new(name);
    let parts = if class_path.is_none() && !files.exists() { put_path(&mut m.disk, files)? } else { None };
    if parts.is_none() {
        put_files(&mut m.disk, files)?;
    }
    let class_path = class_path.or(parts.as_deref()).unwrap_or(if is_jar { &jar } else { "." });
    // Libraries read who is to be asked for names. Simple: nobody is there, and the JDK asks the kernel instead.
    m.disk.put("/etc/resolv.conf", b"nameserver 127.0.0.53\n".to_vec())?;
    let class_path = &wildcards(&m.disk, class_path);
    let version = jdk.version().ok_or("a JDK without java.lang.Object")?;
    machine_for(jdk, memory, jvm_for(main, class_path, version), m)
}

/// The machine with this JVM, whose version is the JDK's.
fn machine_for(jdk: Image, mut memory: Memory, mut jvm: Jvm, mut m: Machine) -> Result<Machine, String> {
    let version = jvm.version;
    if version < version::FIRST {
        return Err(format!("JDK {version} is too old: 21 is the first that this can run"));
    }
    let (system, release) = (jdk.system(), jdk.release());
    let says = |name| jdk.says(name).unwrap_or_default();
    let build = [says("java_runtime_version"), says("VENDOR")];
    let width = if memory.is_of_32_bits() { Width::Bits32 } else { jdk.width() };
    m.runs(system);
    m.disk.jdk = Some(jdk);
    jvm.architecture = memory.architecture(Width::Bits64).into();
    jvm.system = system;
    jvm.build = build;
    jvm.full_barriers = memory.full_barriers();
    memory.for_jdk(version.0 as u32);
    m.start(memory, Program::Jvm(Box::new(jvm)));
    if width == Width::Bits32 {
        m.has_32_bits()?;
    }
    m.has_quirks_of(&release);
    Ok(m)
}

/// One for the real world, before [`World::goes_outside`]: nothing is on its disk but the JDK. The class path is as the `java`
/// command has it on this computer; the main class is one of it, or nothing, and then it is a jar with its own.
pub fn java_machine_outside(
    jdk: Image,
    name: &str,
    memory: Memory,
    class_path: &str,
    main: &str,
) -> Result<Machine, String> {
    let (class_path, main) = match main {
        "" if class_path.ends_with(".jar") => (class_path.to_string(), class_path),
        // Without one it is a module's, which an option names.
        main => (real_wildcards(class_path), main),
    };
    let mut jvm = Jvm::with_path(main, &class_path, jdk.version().ok_or("a JDK without java.lang.Object")?);
    // Whatever the path is called.
    jvm.java_loads = true;
    // Only a memory that is some processor's says which one that is.
    let is_plain = memory == Memory::plain();
    let mut m = machine_for(jdk, memory, jvm, Machine::new(name))?;
    if let (true, "aarch64", Program::Jvm(jvm)) = (is_plain, std::env::consts::ARCH, &mut m.processes[0].program) {
        jvm.architecture = "aarch64".into();
    }
    Ok(m)
}

fn real_wildcards(class_path: &str) -> String {
    let jars = |part: &str| {
        let below = part.strip_suffix('*').filter(|b| b.is_empty() || b.ends_with('/'))?;
        let all = std::fs::read_dir(if below.is_empty() { "." } else { below }).ok()?.flatten();
        let names = all.map(|e| e.file_name().to_string_lossy().into_owned());
        let mut jars: Vec<_> = names.filter(|n| n.ends_with(".jar") || n.ends_with(".JAR")).collect();
        jars.sort();
        Some(jars.iter().map(|n| format!("{below}{n}")).collect::<Vec<_>>().join(":")).filter(|all| !all.is_empty())
    };
    class_path.split(':').map(|part| jars(part).unwrap_or(part.into())).collect::<Vec<_>>().join(":")
}

fn jar_of(files: &Path) -> String {
    files.file_name().unwrap_or_default().to_string_lossy().into_owned()
}

fn put_files(disk: &mut Disk, files: &Path) -> Result<(), String> {
    if files.is_dir() {
        return put_classes(disk, "/app", files, "");
    }
    let bytes = contents(files)?;
    Ok(disk.put(&format!("/app/{}", jar_of(files)), bytes)?)
}

/// The disk is in this computer's memory, and a file that isn't the program's would only fill it.
const MOST_OF_A_FILE: u64 = 1 << 30;

fn contents(file: &Path) -> Result<Vec<u8>, String> {
    let wrong = |e: std::io::Error| format!("{}: {e}", file.display());
    let size = std::fs::metadata(file).map_err(wrong)?.len();
    if size > MOST_OF_A_FILE {
        let (name, most) = (file.display(), MOST_OF_A_FILE);
        return Err(format!("{name}: {size} bytes are too many for the machine's disk, whose files have {most} at most; move it off the class path"));
    }
    std::fs::read(file).map_err(wrong)
}

/// The parts of a class path, each in a directory of its own, as two can have the same name. What the machine's class path
/// is then; nothing if this isn't one.
fn put_path(disk: &mut Disk, path: &Path) -> Result<Option<String>, String> {
    let parts: Vec<_> = std::env::split_paths(path).filter(|p| !p.as_os_str().is_empty()).collect();
    if parts.len() < 2 {
        return Ok(None);
    }
    let mut names = vec![];
    for (n, part) in parts.iter().enumerate().filter(|(_, p)| p.exists()) {
        if part.is_dir() {
            put_classes(disk, &format!("/app/{n}"), part, "")?;
            names.push(n.to_string());
        } else {
            let bytes = contents(part)?;
            names.push(format!("{n}/{}", jar_of(part)));
            disk.put(&format!("/app/{n}/{}", jar_of(part)), bytes)?;
        }
    }
    if names.is_empty() {
        return Err(format!("nothing of this class path is there: {}", path.display()));
    }
    Ok(Some(names.join(",")))
}

fn jvm_for(main: &str, class_path: &str, version: version::Version) -> Jvm {
    let inside = |p: &str| if p == "." { "/app".to_string() } else { format!("/app/{p}") };
    if main.ends_with(".jar") {
        Jvm::with_path(&inside(main), &inside(main), version)
    } else {
        Jvm::with_path(main, &class_path.split(',').map(inside).collect::<Vec<_>>().join(":"), version)
    }
}

impl Machine {
    /// Another process with a JVM, which hasn't begun: its number. After a power failure only what the machine began with
    /// starts again.
    pub fn java(&mut self, java: &Java) -> Result<u32, String> {
        let first = self.starts.iter().find_map(|s| match &s.1 {
            Program::Jvm(j) => Some((s.0.clone(), j)),
            _ => None,
        });
        let (memory, first) = first.ok_or("a machine without a JVM has no JDK for another")?;
        let jar = java.files.filter(|f| f.extension().is_some_and(|e| e == "jar")).map(jar_of);
        let jar = jar.filter(|_| java.class_path.is_none());
        let main = if java.main.is_empty() { jar.as_deref().ok_or("no main class")? } else { java.main };
        let mut disk = self.disk.clone();
        if let Some(files) = java.files {
            put_files(&mut disk, files)?;
        }
        let mut jvm = match java.class_path.or(jar.as_deref()) {
            Some(path) => jvm_for(main, &wildcards(&disk, path), first.version),
            None if main.ends_with(".jar") => jvm_for(main, ".", first.version),
            None => Jvm::with_path(main, &first.class_path, first.version),
        };
        jvm.on_the_machine_of(first);
        jvm.salt = java.seed.unwrap_or(first.salt + self.processes.len() as u64);
        jvm.has_limits(java.stack, java.heap);
        jvm.arguments = java.arguments.clone();
        jvm.environment = java.environment.clone().unwrap_or(first.environment.clone());
        java.options.iter().try_for_each(|o| jvm.option(o))?;
        self.disk = disk;
        Ok(self.with_process(memory, Program::Jvm(Box::new(jvm))) as u32)
    }
}

/// The machine with its JVM started: its first thread went alone until the next would be the main class's. It is what
/// it would be if whoever drives did these steps, so only what happens before `main` in another order can't be seen
/// from there.
///
/// This program does each start once and hands out copies. A start doesn't depend on the main class; nor on the disk,
/// but for what it asked of it beside the JDK's files. So it is also the start of a machine whose disk answers the same,
/// and that is the same in all else.
pub fn started(m: Machine) -> Result<Machine, String> {
    let is_new = |p: &Process| matches!(&p.threads[..], [t] if matches!(&t.body, Body::Jvm(t) if !t.has_begun()));
    if !matches!(&m.processes[..], [p] if is_new(p)) {
        return Err("not a machine with one JVM that hasn't begun".into());
    }
    let another = |m: &mut Machine, main: &str| match &mut m.processes[0].program {
        Program::Jvm(j) => j.runs(main),
        _ => None,
    };
    let mut key = m.clone();
    let Some(main) = another(&mut key, "") else { return Ok(start_of(m)?.machine) };
    key.disk = Disk::default();
    key.disk.jdk = m.disk.jdk.clone();
    key.console.clear();
    key.starts.clear();
    let known = {
        let mut all = STARTS.lock().map_err(|e| e.to_string())?;
        let known = all.iter().find(|s| s.0 == key).map(|s| s.1.clone());
        known.unwrap_or_else(|| {
            all.push((key, Starts::default()));
            all[all.len() - 1].1.clone()
        })
    };
    // Whoever wants the same meanwhile waits here, and others don't.
    let mut known = known.lock().map_err(|e| e.to_string())?;
    let same = |s: &&Start| s.asked.iter().all(|(path, real, answer)| m.disk.asked(path, *real) == *answer);
    if let Some(s) = known.iter().find(same) {
        let mut given = Machine { disk: m.disk, console: m.console, starts: m.starts, ..s.machine.clone() };
        another(&mut given, &main);
        return Ok(given);
    }
    let (disk, console) = (m.disk.clone(), m.console.clone());
    let s = start_of(m)?;
    let machine = s.machine.clone();
    if s.only_asked && machine.disk == disk && machine.console == console {
        known.push(s);
    }
    Ok(machine)
}

/// What was started, by what it was before without what doesn't matter.
static STARTS: Mutex<Vec<(Machine, Starts)>> = Mutex::new(Vec::new());

type Starts = Arc<Mutex<Vec<Start>>>;

struct Start {
    machine: Machine,
    /// Of the disk beside the JDK's files: the path, whether its name without links was asked for, and the answer.
    asked: Vec<(String, Option<bool>, Result<Answer, Error>)>,
    /// It did nothing else with the disk.
    only_asked: bool,
}

fn start_of(m: Machine) -> Result<Start, String> {
    let mut w = World { machines: vec![m], ..World::default() };
    let (mut asked, mut only_asked) = (Vec::new(), true);
    let (there, _) = w
        .until_main((0, 0, 0), |w, r| {
            let (path, real) = match r {
                Request::Stat(Of::Path(path)) => (path, Some(None)),
                Request::Path { path, call: PathCall::Real { must } } => (path, Some(Some(*must))),
                Request::Open { path, .. }
                | Request::List(path)
                | Request::Find(path)
                | Request::Streams(path)
                | Request::Path { path, .. } => (path, None),
                _ => return,
            };
            let path = String::from_utf8_lossy(&w.machines[0].processes[0].bytes(0, path)).into_owned();
            if path.starts_with("/jdk/") && !path.contains("..") {
                return;
            }
            match real {
                Some(real) => {
                    let answer = w.machines[0].disk.asked(&path, real);
                    asked.push((path, real, answer));
                }
                None => only_asked = false,
            }
        })
        .map_err(|e| e.to_string())?;
    if !there {
        return Err(format!("its JVM doesn't come to its main class: {}", w.console(0)));
    }
    Ok(Start { machine: w.machines.remove(0), asked, only_asked })
}

/// `lib/*` stands for the directory's jars, as the `java` command has it. That takes them in the order that the file system
/// gives; here it is the order of their names.
fn wildcards(disk: &Disk, class_path: &str) -> String {
    let jars = |part: &str| {
        let below = part.strip_suffix('*').filter(|b| b.is_empty() || b.ends_with('/'))?;
        let Ok(Place::Node(at)) = disk.find(&format!("/app/{below}")) else { return None };
        let names = disk.directory(at)?.keys();
        let jars = names.filter(|n| n.ends_with(".jar") || n.ends_with(".JAR"));
        Some(jars.map(|n| format!("{below}{n}")).collect::<Vec<_>>().join(",")).filter(|all| !all.is_empty())
    };
    class_path.split(',').map(|part| jars(part).unwrap_or(part.into())).collect::<Vec<_>>().join(",")
}

fn put_classes(disk: &mut Disk, root: &str, directory: &Path, below: &str) -> Result<(), String> {
    let wrong = |e: std::io::Error| format!("{}: {e}", directory.display());
    let all = std::fs::read_dir(directory).map_err(wrong)?;
    let mut paths = all.map(|e| e.map(|e| e.path())).collect::<Result<Vec<_>, _>>().map_err(wrong)?;
    // This computer lists them in an order of its own, and the disk numbers files as they come.
    paths.sort();
    for path in paths {
        let name = format!("{below}/{}", path.file_name().unwrap_or_default().to_string_lossy());
        if path.is_dir() {
            put_classes(disk, root, &path, &name)?;
        } else if path.exists() {
            // Not a link to nothing, which no program would find either.
            disk.put(&format!("{root}{name}"), contents(&path)?)?;
        }
    }
    Ok(())
}

/// A machine with one process of the toy's.
pub fn toy_machine(name: &str, memory: Memory, program: &str) -> Machine {
    let mut m = empty_machine(name);
    m.disk.put("/app/program", program.as_bytes().to_vec()).expect("a new disk has room for it");
    m.start(memory, Program::Toy(crate::toy::Toy::new("/app/program")));
    m
}

/// A machine on which nothing runs yet. Simple: it has Linux.
pub fn empty_machine(name: &str) -> Machine {
    Machine { disk: Disk::default(), ..Machine::new(name) }
}

impl World {
    pub fn console(&self, machine: u32) -> String {
        String::from_utf8_lossy(&self.machines[machine as usize].console).into_owned()
    }

    /// Somebody types this at the machine's console.
    pub fn types(&mut self, machine: u32, text: &str) {
        self.machines[machine as usize].typed.extend(text.bytes());
    }

    /// A local that a thread can let go of, by the method's name and what it holds.
    fn idle_shown(&self, m: u32, p: u32, i: &Idle) -> String {
        let Some(j) = self.jvm(m, p) else { return String::new() };
        let class = j.class_of_object(i.object).unwrap_or("");
        format!("local {} of {} holds {class} {}", i.local, j.name_of(i.method).unwrap_or_default(), i.object)
    }

    fn there(&self, (m, p, t): Who) -> bool {
        let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
        process.is_some_and(|p| (t as usize) < p.threads.len())
    }

    pub(crate) fn process(&self, (m, p, _): Who) -> &Process {
        &self.machines[m as usize].processes[p as usize]
    }

    /// What a thread stands before; none if it is gone or not there.
    pub fn stands(&self, (m, p, t): Who) -> Result<Option<Request>, Stop> {
        self.machines.get(m as usize).map_or(Ok(None), |m| m.stands(p, t))
    }

    /// What the thread stands before that [`Step::Fail`] can let fail.
    pub fn fails(&self, (m, p, t): Who) -> Option<Fails> {
        self.machines.get(m as usize)?.processes.get(p as usize)?.fails(t)
    }

    /// Lets one thread go on alone until it stands before the first thing that can fail so. False: it waits, or it is
    /// gone, before that. And how many steps it was.
    pub fn until_it_can_fail(&mut self, who: Who, what: Fails) -> Result<(bool, u64), Stop> {
        let mut n = 0;
        while self.fails(who) != Some(what) {
            if !self.step(Step::Thread(who.0, who.1, who.2))? {
                return Ok((false, n));
            }
            n += 1;
        }
        Ok((true, n))
    }

    /// The step, which has to be possible.
    pub fn must(&mut self, s: Step) -> Result<(), Stop> {
        if self.step(s)? {
            return Ok(());
        }
        // It changed nothing, so this is what it was.
        stop(format!("a step that can't happen here: {}", self.describe(s)))
    }

    /// Lets one thread go on alone until it stands before a step whose description has this text. False: it waits, or
    /// it is gone, before that.
    pub fn until(&mut self, who: Who, text: &str) -> Result<bool, Stop> {
        Ok(self.until_counted(who, text)?.0)
    }

    /// The same, and how many steps it was.
    pub fn until_counted(&mut self, who: Who, text: &str) -> Result<(bool, u64), Stop> {
        let s = Step::Thread(who.0, who.1, who.2);
        for n in 0.. {
            match self.stands(who)? {
                None => return Ok((false, n)),
                Some(Request::Own) => {}
                Some(_) if self.describe(s).contains(text) => return Ok((true, n)),
                Some(_) => {}
            }
            if !self.step(s)? {
                return Ok((false, n));
            }
        }
        unreachable!("without end")
    }

    /// Another JVM on a machine, for a main class. If it is to be started already, its first thread has gone alone until the
    /// next step is the main class's, while the machine's other threads stood still.
    pub fn java(&mut self, m: u32, java: &Java, starts: bool) -> Result<u32, String> {
        let machine = self.machines.get_mut(m as usize).ok_or("no such machine")?;
        let p = machine.java(java)?;
        if starts && !self.until_main((m, p, 0), |_, _| {}).map_err(|e| e.to_string())?.0 {
            return Err(format!("its JVM doesn't come to its main class: {}", self.console(m)));
        }
        Ok(p)
    }

    /// A scripted process does this now. None: it would have to wait for that, and nothing has happened.
    pub fn scripted_call(&mut self, m: u32, p: u32, call: Call) -> Result<Option<Told>, String> {
        let waits = |w: &World, call: &Call| match call {
            Call::Lock { waits, .. } => *waits,
            Call::Connect { .. } | Call::Accept { .. } => true,
            Call::Read { fd, .. } | Call::Write { fd, .. } => {
                let of = &w.machines[m as usize];
                let open = of.processes[p as usize].number(*fd).and_then(|n| of.open.get(&n));
                open.is_some_and(|o| !matches!(o.thing, Thing::File(_) | Thing::Console))
            }
            _ => false,
        };
        self.machines.get_mut(m as usize).ok_or("no such machine")?;
        let before = waits(self, &call).then(|| self.clone());
        self.machines[m as usize].tells_it(p, call)?;
        let wrong = |e: Stop| e.to_string();
        while self.step(Step::Thread(m, p, 0)).map_err(wrong)? {}
        let machine = &mut self.machines[m as usize];
        let ended = machine.processes[p as usize].ended.is_some();
        let told = machine.scripted(p).and_then(|t| t.told()).or(ended.then_some(Told::Nothing));
        if told.is_none() {
            if let Some(before) = before {
                *self = before;
            } else if let Body::Scripted(t) = &mut machine.processes[p as usize].threads[0].body {
                // It hasn't begun.
                t.call = None;
            }
        }
        Ok(told)
    }

    /// Lets a JVM's first thread go on alone until its next step is the main class's, telling of each request before it is
    /// done, but for loads, stores and what the thread does by itself. Its stores reach memory only when it can't go on
    /// without. False: it waits, or it is gone, before that. And how many steps.
    pub fn until_main(&mut self, who: Who, mut before: impl FnMut(&World, &Request)) -> Result<(bool, u64), Stop> {
        let (m, p, t) = who;
        let mut n = 0;
        loop {
            let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
            let there = process.and_then(|p| Some((&p.program, &p.threads.get(t as usize)?.body)));
            let Some((Program::Jvm(j), Body::Jvm(thread))) = there else { return Ok((false, n)) };
            if thread.before_main(j) {
                return Ok((true, n));
            }
            // What starts it is looked at after each step: from there it goes on to the main class.
            let through = &mut |j: &Jvm, method: u32| !j.is_what_starts(method);
            let of = Stretch { most: u64::MAX, memory: true, room: usize::MAX, defines: false, through };
            let went = self.machines[m as usize].stretch(p, t, of)?;
            if went > 0 {
                n += went;
                continue;
            }
            let Some(r) = self.stands(who)? else { return Ok((false, n)) };
            before(self, &r);
            if !self.step(Step::Thread(m, p, t))? && !self.step(Step::Drain(m, p, t))? {
                return Ok((false, n));
            }
            n += 1;
        }
    }

    pub fn jvm(&self, m: u32, p: u32) -> Option<&Jvm> {
        match &self.machines.get(m as usize)?.processes.get(p as usize)?.program {
            Program::Jvm(j) => Some(j),
            _ => None,
        }
    }

    /// Whether a process's loads and stores happen at once ([`Step::InOrder`]).
    pub fn is_in_order(&self, m: u32, p: u32) -> bool {
        self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize)).is_some_and(|p| p.memory.is_in_order())
    }

    /// A method as it is now, by its name as in `Main.run(I)V`: its number, its instructions, and what was compiled of it.
    pub fn code(&self, m: u32, p: u32, name: &str) -> Result<String, Stop> {
        let Some(j) = self.jvm(m, p) else { return stop("no JVM") };
        let Some(method) = j.method_named(name) else { return stop(format!("no method {name}")) };
        let lines =
            |of: u32| j.code_shown(of).iter().enumerate().map(|(i, l)| format!("{i:5} {l}\n")).collect::<String>();
        let mut out = format!("method {method}\n{}", lines(method));
        for (id, c) in j.compiled_of(method) {
            let (gone, at) = (if c.gone { ", thrown away" } else { "" }, c.entry);
            let how = if c.is_quick { "quickly".into() } else { format!("with {}", c.number) };
            out += &format!("compiled from {at} {how}{gone}\n{}", lines(id));
            for c in &c.choices {
                out += &format!("      {:?} {} of {}: {}\n", c.about, c.taken, c.of, c.what);
            }
        }
        Ok(out)
    }

    /// What the JVMs of a machine have made so far: of each class so many objects, and their bytes.
    pub fn allocated(&self, m: u32) -> BTreeMap<String, (u64, u64)> {
        let mut all = BTreeMap::new();
        for p in self.machines.get(m as usize).into_iter().flat_map(|m| &m.processes) {
            if let Program::Jvm(j) = &p.program {
                for (class, n) in j.allocated() {
                    let of: &mut (u64, u64) = all.entry(class).or_default();
                    *of = (of.0 + n.0, of.1 + n.1);
                }
            }
        }
        all
    }

    /// One thread alone until it waits or is gone. How many steps.
    pub fn alone(&mut self, who: Who) -> Result<u64, Stop> {
        let (m, p, t) = who;
        let mut n = self.steps_at_once(who, u64::MAX)?;
        while self.step(Step::Thread(m, p, t))? {
            n += 1 + self.steps_at_once(who, u64::MAX)?;
        }
        Ok(n)
    }

    /// What a thread does now that needs nothing but itself and memory. How many steps: none, if it is about to do something
    /// else, which is a step like any other.
    fn steps_at_once(&mut self, (m, p, t): Who, most: u64) -> Result<u64, Stop> {
        let Some(machine) = self.machines.get_mut(m as usize) else { return Ok(0) };
        machine.stretch(
            p,
            t,
            Stretch { most, memory: true, room: usize::MAX, defines: false, through: &mut |_, _| true },
        )
    }

    /// To the end in a plain order: the first thread that can go, for as long as it can; then what the machine does
    /// by itself; and time goes by, everywhere, only when there is nothing else. Nothing is lost on the way. How many steps.
    pub fn finish(&mut self) -> Result<u64, Stop> {
        self.goes_on(u64::MAX)
    }

    /// The same for about so many steps.
    pub fn goes_on(&mut self, most: u64) -> Result<u64, Stop> {
        let mut n = 0;
        while let Some(s) =
            self.can()?.into_iter().find(|s| !matches!(s, Step::Lose(_) | Step::Early(..) | Step::Shut(..)))
        {
            n += self.takes(s)?;
            let mut served = None;
            // What goes to a socket is there at once: a thread may ask for it again and again without waiting.
            while let Step::Thread(m, p, t) = s {
                n += self.carry_after(s, &mut served)?;
                n += self.steps_at_once((m, p, t), most.saturating_sub(n))?;
                if n >= most || !self.step(s)? {
                    break;
                }
                n += 1;
            }
            if n >= most {
                break;
            }
        }
        Ok(n)
    }

    /// The step; but if it is time that goes by, then on every machine, and only as much as the first of them waits for:
    /// with a clock to itself, one that never rests would have all the time there is. How many steps.
    pub fn takes(&mut self, s: Step) -> Result<u64, Stop> {
        let Step::Tick(..) = s else { return Ok(self.step(s)? as u64) };
        let hertz = |m: u32| self.machines[m as usize].counter.hertz.max(1) as u128;
        let ticks = self.can()?.into_iter().filter_map(|s| match s {
            Step::Tick(m, n) => Some((n as u128, hertz(m))),
            _ => None,
        });
        // A fraction of a second each: one processor's counter may be faster than another's.
        let Some((cycles, of)) = ticks.min_by_key(|(n, hertz)| n * 1_000_000_000_000 / hertz) else { return Ok(0) };
        let each: Vec<u128> = (0..self.machines.len() as u32).map(|m| (cycles * hertz(m)).div_ceil(of)).collect();
        for (m, cycles) in (0..).zip(&each) {
            self.must(Step::Tick(m, u64::try_from(*cycles).unwrap_or(u64::MAX)))?;
        }
        Ok(each.len() as u64)
    }

    /// The same after a step of a thread. Only a call of the kernel's can make something new arrive: it looks only if
    /// there was one since the last time.
    pub(crate) fn carry_after(&mut self, s: Step, served: &mut Option<(u32, u64)>) -> Result<u64, Stop> {
        let Step::Thread(m, ..) = s else { return self.carry() };
        let now = Some((m, self.machines[m as usize].served.0));
        if *served == now {
            return Ok(0);
        }
        *served = now;
        self.carry()
    }

    /// Whatever sockets have sent arrives, as far as there is room for it. How many steps.
    pub fn carry(&mut self) -> Result<u64, Stop> {
        let mut n = 0;
        while let Some(s) = self.arriving() {
            self.must(s)?;
            n += 1;
        }
        Ok(n)
    }

    /// What a step is, in the program's words.
    pub fn describe(&self, step: Step) -> String {
        let shown = match step {
            Step::Thread(m, p, t) | Step::Older(m, p, t, _) => match self.stands((m, p, t)) {
                Err(e) => e.to_string(),
                Ok(None) if self.there((m, p, t)) => {
                    let gone = self.process((m, p, t)).threads[t as usize].gone;
                    if gone { "gone" } else { "nothing until it is told what to do" }.into()
                }
                Ok(None) => "not there".into(),
                Ok(Some(r)) => self.request((m, p, t), &r),
            },
            Step::Drain(m, p, t) if !self.there((m, p, t)) => "not there".into(),
            Step::Drain(m, p, t) => match self.process((m, p, t)).memory.waiting(t).first() {
                Some(w) => format!("{} = {}", self.process((m, p, t)).place(w.at), w.value),
                None => "nothing".into(),
            },
            Step::Later(m, p, t) => match self.stands((m, p, t)) {
                Ok(Some(r)) => self.request((m, p, t), &r),
                _ => "nothing".into(),
            },
            Step::Late(m, p, t, n, _) if self.there((m, p, t)) => {
                let process = self.process((m, p, t));
                process.memory.put_off(t).get(n as usize).map_or("nothing".into(), |l| process.later(l))
            }
            Step::Late(..) => "not there".into(),
            Step::Reach(m, p, n, t) => {
                let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
                let sent = process.and_then(|p| Some((p, p.memory.power()?.sent().find(|s| s.0 == n)?.1)));
                sent.map_or("nothing".into(), |(p, s)| format!("{} of thread {} to {t}", p.sent(&s.what), s.by))
            }
            Step::Deliver(n) | Step::Lose(n) | Step::Twice(n) => {
                self.network.find(n).map_or("nothing".into(), |p| p.to_string())
            }
            Step::Arrive(m, s, n) => match self.socket(m, s) {
                Some(s) if s.state == State::Connecting => format!("{} asks {} for a connection", s.local, s.other()),
                Some(s) => {
                    let bytes: Vec<u8> =
                        s.way.bytes.iter().copied().take(if n == 0 { 40 } else { n as usize }).collect();
                    let more = if s.way.bytes.len() > bytes.len() && n == 0 { "..." } else { "" };
                    let text = match (s.way.greeting, bytes.is_empty()) {
                        (true, _) => "the connection is made".into(),
                        (_, true) => String::new(),
                        _ => format!("{:?}{more}", String::from_utf8_lossy(&bytes)),
                    };
                    let end = if s.way.end && n == 0 && !s.way.greeting { " the end" } else { "" };
                    format!("from {} to {} {}", s.local, s.other(), format!("{text}{end}").trim())
                }
                None => "no such socket".into(),
            },
            Step::Reset(m, s) | Step::GiveUp(m, s) => match self.socket(m, s) {
                Some(o) if matches!(step, Step::Reset(..)) => format!("from {} to {}", o.other(), o.local),
                Some(o) => format!("{} hears nothing from {}", o.local, o.other()),
                None => "no such socket".into(),
            },
            Step::Cut(..) => "nothing gets through that way".into(),
            Step::Mend(..) => "it does again".into(),
            Step::Disk(m, Own::Send(n) | Own::Page(n, _)) => {
                let all = self.machines.get(m as usize).map(|m| m.disk.named(n)).unwrap_or_default();
                all.unwrap_or("a file without a name".into())
            }
            Step::Disk(_, Own::Written(_)) => "the drive writes something that only its memory had".into(),
            Step::Disk(..) => "the journal's oldest change is safe".into(),
            Step::Settle(_) => "all stores are in memory, and seen".into(),
            Step::Collect(..) => "what nobody can reach is let go".into(),
            Step::Keep(m, p, n) | Step::First(m, p, n) => {
                let class = self.jvm(m, p).and_then(|j| j.class_of_object(n)).unwrap_or("nothing");
                let what =
                    if let Step::Keep(..) = step { "stays in the next collection" } else { "is first of its list" };
                format!("{class} {what}")
            }
            Step::Forget(m, p, t, frame, local) => {
                let process = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize));
                let idle = process.map(|p| p.idle(t)).unwrap_or_default();
                match idle.iter().find(|i| (i.frame, i.local) == (frame, local)) {
                    Some(i) => self.idle_shown(m, p, i),
                    None => "nothing to forget".into(),
                }
            }
            Step::Fail(m, p, t) => match self.fails((m, p, t)) {
                Some(Fails::Stack) => "the stack ends at this call",
                Some(Fails::Heap) => "there is no room for this object",
                Some(Fails::Start) => "the system has no more threads",
                None => "nothing that can fail",
            }
            .into(),
            Step::Compile(m, p, method, ..) | Step::Quick(m, p, method, _) | Step::Discard(m, p, method) => {
                self.jvm(m, p).and_then(|j| j.name_of(method)).unwrap_or("no method".into())
            }
            Step::Over(..) => "goes over to the loop's compiled code".into(),
            Step::Shut(..) => "its close of the listener is half done".into(),
            Step::Partly(m, p, t, _) => match self.stands((m, p, t)) {
                Ok(Some(r)) => format!("so many bytes and no more yet of {}", self.request((m, p, t), &r)),
                _ => "nothing".into(),
            },
            Step::Overlook(..) => "it notifies one that wakes at that moment and overlooks it".into(),
            Step::High(..) => "the high half goes first".into(),
            Step::Early(..) => "its wait is over a little early".into(),
            Step::Kill(..) => "somebody kills it".into(),
            Step::Signal(..) => "it gets a signal".into(),
            Step::InOrder(.., true) => "each load and store happens at once from now on".into(),
            Step::InOrder(.., false) => "loads and stores are the processor's from now on".into(),
            Step::Intrinsic(.., Way::Java) => "the JDK's Java code runs from its next call on".into(),
            Step::Intrinsic(.., way) => format!("HotSpot's own code runs from its next call on, by {}", way.name()),
            Step::Power(_) => "the power fails".into(),
            Step::Tick(..) => "cycles go by".into(),
            Step::Set(..) => "nanoseconds onto the wall clock".into(),
            Step::Slew(..) => "billionths faster than the counter".into(),
            Step::Room(_, n) if n < 0 => "its disk always has room".into(),
            Step::Refuse(m, n, _) | Step::Tear(m, n, ..) => {
                let named = self.machines.get(m as usize).and_then(|m| m.disk.named(n));
                let does = if let Step::Tear(..) = step { "has written a part" } else { "will not write that page" };
                format!("the drive {does} of {}", named.unwrap_or("a file without a name".into()))
            }
            Step::Room(..) => "pages are free on its disk".into(),
        };
        format!("{step} {shown}")
    }

    fn socket(&self, m: u32, s: u32) -> Option<&Socket> {
        self.machines.get(m as usize)?.sockets.sockets.get(&s)
    }

    fn request(&self, who: Who, r: &Request) -> String {
        let at = |a: &u64| self.process(who).place(*a);
        let bytes = |b: &Bytes| format!("{:?}", String::from_utf8_lossy(&self.process(who).bytes(who.2, b)));
        let ends = |d: &Option<Deadline>| match d {
            Some(d) => format!(" until {} on the {:?} clock", d.at, d.clock).to_lowercase(),
            None => String::new(),
        };
        match r {
            Request::Own => {
                let shown = self.process(who).whereabouts(who.2);
                format!("own {}", shown.lines().next().unwrap_or("").trim())
            }
            Request::Loaded(_) => "a value that isn't loaded yet".into(),
            Request::Load { at: a, order: Order::Plain, .. } => format!("load {}", at(a)),
            Request::Load { at: a, order, .. } => format!("load {} {order:?}", at(a)),
            Request::Store { at: a, value, order: Order::Plain, .. } => format!("store {} = {value}", at(a)),
            Request::Store { at: a, value, order, .. } => format!("store {} = {value} {order:?}", at(a)),
            Request::Swap(Swap { at: a, old, new, .. }) => format!("swap {} {old} for {new}", at(a)),
            Request::Fill { at: a, bytes } => format!("fill {} bytes at {a}", bytes.len()),
            Request::Put { at: a, bytes } => format!("store {} bytes at {}", bytes.len(), at(a)),
            Request::Wait { at: a, .. } => format!("wait {}", at(a)),
            Request::Woken { at: a, until, .. } => format!("woken {}{}", at(a), ends(until)),
            Request::Park(until) => format!("park{}", ends(until)),
            Request::Sleep(until) => format!("sleep{}", ends(&Some(*until))),
            Request::TryAgain { at: a, .. } => format!("try again {}", at(a)),
            Request::Room(u64::MAX) => "room, in vain".into(),
            Request::Room(n) => format!("room for {n} bytes"),
            Request::TakeList(a) => format!("take {}", at(a)),
            Request::TakeFreed => "take those who wait for what is free".into(),
            Request::Again(a) => format!("again {}", at(a)),
            Request::Notify { at: a, all } => format!("notify{} {}", if *all { " all" } else { "" }, at(a)),
            Request::TryLock(a, _) => format!("try lock {}", at(a)),
            Request::Lock(a) => format!("lock {}", at(a)),
            Request::Wakes => "wake who waited".into(),
            Request::Unlock(a, _) => format!("unlock {}", at(a)),
            Request::Open { path, flags: 0, .. } => format!("open {}", bytes(path)),
            Request::Open { path, flags, .. } => format!("open {} flags {flags:#o}", bytes(path)),
            Request::Stat(Of::Path(path)) => format!("stat {}", bytes(path)),
            Request::Stat(Of::Itself(path)) => format!("stat {} itself", bytes(path)),
            Request::List(path) | Request::Find(path) => format!("list {}", bytes(path)),
            Request::Streams(path) => format!("list the streams of {}", bytes(path)),
            Request::CopyStreams { fd, to } => format!("copy the streams of {fd} to {to}"),
            Request::PathOf { fd } => format!("path of {fd}"),
            Request::Twin { fd } => format!("another number for {fd}"),
            Request::Path { path, call } => match call {
                PathCall::Rename(to) => format!("rename {} to {}", bytes(path), bytes(to)),
                PathCall::Link(to) => format!("link {} as {}", bytes(path), bytes(to)),
                PathCall::MakeLink(to) => format!("make link {} to {}", bytes(path), bytes(to)),
                PathCall::LinkTo => format!("where link {} leads", bytes(path)),
                call => format!("{call:?} {}", bytes(path)).to_lowercase(),
            },
            Request::Write { fd, bytes: b, .. } => format!("write fd {fd} {}", bytes(b)),
            Request::Send { machine, port, bytes: b } => format!("send to {machine}:{port} {}", bytes(b)),
            r => format!("{r:?}").to_lowercase(),
        }
    }

    /// One component of a machine, as text. None: there is none of that name.
    pub fn look(&self, component: &str, m: u32) -> Option<String> {
        let machine = self.machines.get(m as usize)?;
        let mut out = String::new();
        match component {
            "disk" => {
                for (path, n, f) in machine.disk.all() {
                    let what = match &f.what {
                        What::File(b) if f.is_link() => format!("a link to {}", String::from_utf8_lossy(b)),
                        What::File(b) => format!("{} bytes, file {n}", b.len()),
                        What::Directory(_) => "a directory".into(),
                    };
                    out += &format!("{path}: {what}\n");
                }
                if let Some(e) = &machine.disk.ext4 {
                    let (changes, pages) = e.waiting();
                    out += &format!("not safe yet: {changes} changes in the journal, {pages} pages\n");
                }
                if let Some(b) = &machine.disk.btrfs {
                    let (changed, pages) = b.waiting();
                    out += &format!("not safe yet: {changed} files and folders, {pages} pages\n");
                }
                if let Some(a) = &machine.disk.apfs {
                    let (pages, given) = a.waiting();
                    out += &format!("not safe yet: {pages} pages; {given} things that only the drive's memory has\n");
                }
                for (n, o) in &machine.open {
                    out += &format!("open file {n}: {:?} at {}, {} numbers\n", o.thing, o.at, o.users);
                }
                for (p, process) in (0..).zip(&machine.processes) {
                    for (t, h) in &process.halves {
                        let (what, of) = (if h.writes { "written" } else { "read" }, h.open);
                        out += &format!(
                            "thread {t} of process {p} has {what} {} of {} bytes: open file {of}\n",
                            h.done, h.count
                        );
                    }
                }
                let lock = |l: &crate::os::locks::FileLock| {
                    let how = if l.shared { ", shared" } else { "" };
                    format!("{:?} has locked {:?} from {} to {}{how}\n", l.holder, l.place, l.from, l.to)
                };
                machine.file_locks.held.iter().for_each(|l| out += &lock(l));
                for ((p, t), l) in &machine.file_locks.wanted {
                    out += &format!("thread {t} of process {p} waits until {}", lock(l));
                }
            }
            "gone" => {
                for (p, process) in (0..).zip(&machine.processes) {
                    let class = |n| self.jvm(m, p).and_then(|j| j.class_of_object(n)).unwrap_or("");
                    for g in process.would_go(false) {
                        let (o, r) = (g.object, g.reference);
                        out += &format!("{} {o} of {} {r}\n", class(o), class(r));
                    }
                    for t in 0..process.threads.len() as u32 {
                        for i in process.idle(t) {
                            let step = Step::Forget(m, p, t, i.frame, i.local);
                            out += &format!("{step}: {}\n", self.idle_shown(m, p, &i));
                        }
                    }
                }
            }
            "console" => out = self.console(m),
            "clock" => {
                let (c, k) = (&machine.counter, &machine.clocks);
                out = format!(
                    "{} cycles at {} hertz, {} a step\nmonotonic {}\nreal {}\n",
                    c.cycles,
                    c.hertz,
                    c.pace,
                    k.read(c, Clock::Monotonic),
                    k.read(c, Clock::Real)
                );
                for (p, process) in (0..).zip(&machine.processes) {
                    for t in 0..process.threads.len() as u32 {
                        if let Some(n) = machine.stands(p, t).ok().flatten().and_then(|r| machine.timer(&r)) {
                            out += &format!(
                                "{m}/{p}/{t} has {n} cycles left
"
                            );
                        }
                    }
                }
            }
            "net" => {
                for (n, s) in &machine.sockets.sockets {
                    out += &format!("socket {n}: {s}\n");
                }
                for (n, p) in &machine.sockets.pipes {
                    let bytes: usize = p.pages.iter().map(|p| p.1.len()).sum();
                    out += &format!("pipe {n}: {bytes} bytes, {} to read, {} to write\n", p.readers, p.writers);
                }
                for (n, w) in &machine.sockets.watches {
                    let of: Vec<_> = w.interests.iter().map(|i| format!("{} for {:#x}", i.number, i.events)).collect();
                    out += &format!("watch {n}: {}\n", of.join(", "));
                }
                for (n, c) in &machine.sockets.changes {
                    let of: Vec<_> =
                        c.watches.iter().map(|(w, of)| format!("{w} of {:?} for {:#x}", of.0, of.1)).collect();
                    out += &format!("inotify {n}: {}; {} events\n", of.join(", "), c.events.len());
                }
                for (n, q) in &machine.sockets.queues {
                    let what = |writes| if writes { "write" } else { "read" };
                    let of: Vec<_> = q.entries.iter().map(|e| format!("{} to {}", e.number, what(e.writes))).collect();
                    out += &format!("kqueue {n}: {}\n", of.join(", "));
                }
                for (n, told) in &machine.sockets.ports {
                    let joined = machine.sockets.joined.iter().filter(|j| j.1 .0 == *n);
                    let keys: Vec<_> = joined.map(|(open, (_, key))| format!("open file {open} as {key}")).collect();
                    out += &format!("completion port {n}: {}\n", keys.join(", "));
                    for c in told {
                        out += &format!(
                            "  to tell: {:#x} of {}, {} bytes, error {}\n",
                            c.overlapped, c.key, c.bytes, c.error
                        );
                    }
                }
                for b in &machine.sockets.begun {
                    let what = match &b.act {
                        Act::Receive(_) => "to read".into(),
                        Act::Send(all, done) => format!("to write, {done} of {} bytes went", all.len()),
                        Act::Accept(_) => "to accept".into(),
                        act => format!("{act:?}").to_lowercase(),
                    };
                    out += &format!("begun {:#x} with open file {}: {what}\n", b.overlapped, b.open);
                }
                for (from, to) in &self.network.cut {
                    out += &format!("cut from {from} to {to}\n");
                }
                for p in &self.network.travelling {
                    out += &format!("travelling: {}\n", self.describe(Step::Deliver(p.number)));
                }
                for (port, all) in &machine.inbox {
                    for b in all {
                        out += &format!("arrived on {port}: {:?}\n", String::from_utf8_lossy(b));
                    }
                }
            }
            _ => {
                for (p, process) in (0..).zip(&machine.processes) {
                    out += &format!("process {m}/{p}\n");
                    process.look(component, &mut out, &|t| self.describe(Step::Thread(m, p, t)), &|t, r| {
                        machine.ready(p, t, r)
                    })?;
                }
            }
        }
        Some(out)
    }
}

impl Process {
    fn later(&self, l: &Later) -> String {
        match l {
            Later::Barrier(Barrier::Full) => "all before all".into(),
            Later::Barrier(Barrier::Light) => "all before all (lwsync)".into(),
            Later::Barrier(Barrier::Loads) => "loads before all".into(),
            Later::Barrier(Barrier::Stores) => "stores before stores".into(),
            Later::Load(o) => format!("load {}", self.place(o.part.at())),
            Later::Swap { load, swap, .. } => {
                let new =
                    if swap.known.open().is_some() { "what isn't there yet".into() } else { swap.new.to_string() };
                format!("swap {} {} for {new}", self.place(load.part.at()), swap.old)
            }
            Later::LetsGo(lock) => format!("unlock {}", self.place(*lock)),
            Later::Store { part, value, known, releases, loaded, .. } => {
                let value = if known.open().is_some() { "what isn't loaded yet".into() } else { value.to_string() };
                let releases = if *releases { " Releases" } else { "" };
                let releases =
                    format!("{releases}{}", if loaded.is_some() { ", of a swap that has loaded" } else { "" });
                format!("store {} = {value}{releases}", self.place(part.at()))
            }
        }
    }

    fn sent(&self, what: &power::What) -> String {
        match what {
            power::What::Store { part, value } => format!("store {} = {value}", self.place(part.at())),
            power::What::LetsGo(lock) => format!("unlock {}", self.place(*lock)),
            power::What::Barrier(Barrier::Full) if self.memory.is_of_32_bits() => "dmb".into(),
            power::What::Barrier(Barrier::Full) => "sync".into(),
            power::What::Barrier(Barrier::Stores) => "dmb st".into(),
            power::What::Barrier(_) => "lwsync".into(),
        }
    }

    fn look(
        &self,
        component: &str,
        out: &mut String,
        describe: &dyn Fn(u32) -> String,
        ready: &dyn Fn(u32, &Request) -> bool,
    ) -> Option<()> {
        match component {
            "threads" => {
                for (t, thread) in (0..).zip(&self.threads) {
                    let waits = match (&self.program, &thread.body) {
                        (Program::Jvm(j), Body::Jvm(b)) if !thread.gone => b.next(j).is_ok_and(|r| !ready(t, &r)),
                        (Program::Toy(y), Body::Toy(b)) if !thread.gone => b.next(y).is_ok_and(|r| !ready(t, &r)),
                        _ => false,
                    };
                    *out += &format!("{}{}\n", describe(t), if waits { " (waits)" } else { "" });
                    if !thread.gone {
                        *out += &self.whereabouts(t);
                    }
                }
                if let Program::Jvm(j) = &self.program {
                    *out += &crate::jvm::continuations::shown(j);
                }
                for (fd, n) in self.numbers.iter().enumerate() {
                    if let Some(n) = n {
                        *out += &format!("number {fd}: open file {n}\n");
                    }
                }
                if let Some(status) = self.ended {
                    *out += &format!("ended with {status}\n");
                }
            }
            "memory" => {
                let mut from = 0;
                while let Some(a) = self.memory.written(from) {
                    let (name, at, size, value) = self.value(a);
                    *out += &format!("{name} = {value}\n");
                    from = at + size as u64;
                }
                for (n, s) in self.memory.power().into_iter().flat_map(|p| p.sent()) {
                    let missing: Vec<_> = s.missing.iter().map(|t| t.to_string()).collect();
                    let missing = if missing.is_empty() { "nobody".into() } else { missing.join(", ") };
                    *out +=
                        &format!("{n} is on its way: {} of thread {}; missing: {missing}\n", self.sent(&s.what), s.by);
                }
                for t in 0..self.threads.len() as u32 {
                    for l in self.memory.put_off(t) {
                        *out += &format!("thread {t} put off: {}\n", self.later(l));
                    }
                    for w in self.memory.waiting(t) {
                        *out += &format!("waits in thread {t}'s buffer: {} = {}\n", self.place(w.at), w.value);
                    }
                }
            }
            "locks" => {
                let name = |who: &crate::os::monitors::Owner| match who.0 {
                    t if t < 0 => self.place(-t as u64),
                    t => format!("thread {t}"),
                };
                for (a, (who, n)) in &self.monitors.locks {
                    *out += &format!("{}: {}, {n} times\n", self.place(*a), name(who));
                }
                for (a, q) in &self.monitors.queues {
                    let all: Vec<_> = q.all.iter().map(|w| name(&w.who)).collect();
                    let next = q.next.iter().map(|n| format!("; {} is told", name(n))).collect::<String>();
                    *out += &format!("{}: wanted by {}{next}\n", self.place(*a), all.join(", "));
                }
                for (a, w) in &self.monitors.waiting {
                    let all: Vec<_> = w.iter().map(|w| name(&w.who)).collect();
                    *out += &format!("{}: to be notified: {}\n", self.place(*a), all.join(", "));
                }
                if !self.monitors.permits.is_empty() {
                    *out += &format!("permits to park: threads {:?}\n", self.monitors.permits);
                }
            }
            "jvm" => {
                if let Program::Jvm(j) = &self.program {
                    *out += &j.shown();
                }
            }
            _ => return None,
        }
        Some(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_star_on_the_class_path_stands_for_the_jars_of_a_directory_in_the_order_of_their_names() {
        let mut d = Machine::new("a").disk;
        for name in ["lib/z.jar", "lib/B.JAR", "lib/a.jar", "lib/c.Jar", "lib/below/d.jar", "top.jar"] {
            d.put(&format!("/app/{name}"), vec![]).unwrap();
        }
        assert_eq!(wildcards(&d, "lib/*,x,none/*,*"), "lib/B.JAR,lib/a.jar,lib/z.jar,x,none/*,top.jar");
        assert_eq!(wildcards(&d, "lib/*.jar"), "lib/*.jar");
    }

    #[test]
    fn a_class_path_of_this_computer_is_put_on_the_disk_part_by_part_without_what_isnt_there() {
        let directory = std::env::temp_dir().join(format!("determino-path-{}", std::process::id()));
        for (name, text) in [("a/X.class", "ax"), ("b/X.class", "bx"), ("c/some.jar", "jar")] {
            let file = directory.join(name);
            std::fs::create_dir_all(file.parent().unwrap()).unwrap();
            std::fs::write(file, text).unwrap();
        }
        let path = std::env::join_paths(["b", "none", "c/some.jar", "a"].map(|p| directory.join(p))).unwrap();
        let mut disk = Disk::default();
        let found = put_path(&mut disk, Path::new(&path));
        let single = put_path(&mut disk, &directory);
        let none = put_path(&mut disk, Path::new(&std::env::join_paths(["none/a", "none/b"]).unwrap()));
        std::fs::remove_dir_all(&directory).unwrap();
        assert_eq!(found.unwrap().unwrap(), "0,2/some.jar,3");
        for name in ["0/X.class", "2/some.jar", "3/X.class"] {
            assert!(matches!(disk.find(&format!("/app/{name}")), Ok(Place::Node(_))), "{name}");
        }
        assert_eq!(single.unwrap(), None);
        assert!(none.unwrap_err().starts_with("nothing of this class path is there"));
    }

    #[test]
    fn a_huge_file_beside_the_classes_is_refused_and_not_read() {
        let directory = std::env::temp_dir().join(format!("determino-huge-{}", std::process::id()));
        std::fs::create_dir_all(&directory).unwrap();
        std::fs::File::create(directory.join("huge")).unwrap().set_len(MOST_OF_A_FILE + 1).unwrap();
        let done = put_files(&mut Disk::default(), &directory);
        std::fs::remove_dir_all(&directory).unwrap();
        assert!(done.unwrap_err().contains("too many for the machine's disk"));
    }

    #[test]
    #[cfg(unix)]
    fn a_link_to_nothing_among_a_programs_files_is_left_out() {
        let directory = std::env::temp_dir().join(format!("determino-link-{}", std::process::id()));
        std::fs::create_dir_all(&directory).unwrap();
        std::fs::write(directory.join("there"), "x").unwrap();
        std::os::unix::fs::symlink("nothing", directory.join("link")).unwrap();
        let mut disk = Disk::default();
        let done = put_files(&mut disk, &directory);
        std::fs::remove_dir_all(&directory).unwrap();
        done.unwrap();
        assert!(matches!(disk.find("/app/there"), Ok(Place::Node(_))));
        assert!(!matches!(disk.find("/app/link"), Ok(Place::Node(_))));
    }

    #[test]
    fn a_programs_files_have_the_same_numbers_on_every_computer() {
        let directory = std::env::temp_dir().join(format!("determino-files-{}", std::process::id()));
        std::fs::create_dir_all(&directory).unwrap();
        // Not by name, as some systems list files as they were made and others by a hash of the name.
        let mut names: Vec<String> = (0..40).map(|i| format!("{:02}", i * 17 % 40)).collect();
        for name in &names {
            std::fs::write(directory.join(name), name).unwrap();
        }
        let mut disk = Disk::default();
        put_classes(&mut disk, "/app", &directory, "").unwrap();
        std::fs::remove_dir_all(&directory).unwrap();
        names.sort();
        let mut numbered: Vec<_> = names
            .iter()
            .map(|name| match disk.find(&format!("/app/{name}")) {
                Ok(Place::Node(at)) => (at, name),
                _ => panic!("{name} isn't there"),
            })
            .collect();
        numbered.sort();
        assert!(numbered.iter().map(|(_, name)| *name).eq(&names), "{numbered:?}");
    }

    #[test]
    fn programs_in_different_directories_share_one_start_and_another_jvm_or_disk_has_its_own() {
        let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests");
        let new = |classes: &str, path, main: &str| {
            let jdk = Image::of_this_computer().unwrap();
            java_machine_on(jdk, "shares", Memory::plain(), &guests.join(classes), path, main).unwrap()
        };
        // Of each JVM that differs, how many starts it has.
        let starts = || -> Vec<usize> {
            let all = STARTS.lock().unwrap();
            all.iter().filter(|s| s.0.name == "shares").map(|s| s.1.lock().unwrap().len()).collect()
        };
        started(new("classes", None, "Hello")).unwrap();
        started(new("bytecodes/classes", None, "Each")).unwrap();
        started(new("classes", None, "Buffers")).unwrap();
        assert_eq!(starts(), [1]);
        let mut seeded = new("classes", None, "Hello");
        seeded.seed(3);
        started(seeded).unwrap();
        assert_eq!(starts(), [1, 1]);
        // A start asks whether what is on the class path is there.
        started(new("classes", Some(".,main.jar"), "Hello")).unwrap();
        started(new("classes", Some(".,main.jar"), "Buffers")).unwrap();
        assert_eq!(starts(), [1, 1, 1]);
        let mut there = new("classes", Some(".,main.jar"), "Hello");
        there.disk.put("/app/main.jar", vec![1]).unwrap();
        started(there).unwrap();
        assert_eq!(starts(), [1, 1, 2]);
    }

    /// A copy of a world is made at each place where a driver tries more than one way. What a JVM has read, its names and the
    /// disk are most of a world, and copying them took as long as 40,000 steps.
    #[test]
    fn a_copy_that_goes_on_has_what_it_doesnt_change_in_common_with_the_first() {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
        let mut w = World::default();
        w.add(started(java_machine("m0", Memory::plain(), &classes, "Loop").unwrap()).unwrap());
        // The loop goes round, and what its instructions name has been found.
        w.goes_on(200_000).unwrap();
        let first = w.clone();
        let steps = w.goes_on(10_000).unwrap();
        assert!(steps >= 10_000 && w != first);
        let (a, b) = (first.jvm(0, 0).unwrap(), w.jvm(0, 0).unwrap());
        assert!(a.classes.is_same(&b.classes) && a.methods.is_same(&b.methods) && a.refs.is_same(&b.refs));
        assert!(a.class_names.is_same(&b.class_names) && a.method_names.is_same(&b.method_names));
        assert!(a.selectors.is_same(&b.selectors) && a.interned.is_same(&b.interned) && a.modules.is_same(&b.modules));
        assert!(first.machines[0].disk.nodes.is_same(&w.machines[0].disk.nodes));
    }

    /// The short way through a step is taken only where the long one does the same: at each of these steps the thread stands
    /// before nothing but its own.
    #[test]
    fn a_plain_instruction_asks_nothing_of_the_machine() {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
        let mut w = World::default();
        w.add(java_machine("m0", Memory::x86(), &classes, "Hello").unwrap());
        let (mut plain, mut all) = (0u64, 0u64);
        loop {
            let m = &w.machines[0];
            if m.is_at_a_plain_one(0, 0) {
                assert_eq!(m.stands(0, 0).unwrap(), Some(Request::Own));
                assert!(m.ready(0, 0, &Request::Own));
                plain += 1;
            }
            if !w.step(Step::Thread(0, 0, 0)).unwrap() && !w.step(Step::Drain(0, 0, 0)).unwrap() {
                break;
            }
            all += 1;
        }
        assert!(w.console(0).contains("Hello, world") && 2 * plain > all, "{plain} of {all}");
    }
}
