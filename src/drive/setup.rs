//! Machines to drive: one with a JVM and a program's files on its disk, with a toy, or empty.

use crate::disk::Asked;
use crate::disk::{Disk, Error, Place};
use crate::guest::{IoTarget, PathCall, Request};
use crate::jvm::collect::Collects;
use crate::jvm::image::{Image, Jdk};
use crate::jvm::layout::Width;
use crate::jvm::version;
use crate::jvm::Jvm;
use crate::memory::hotspot::Maker;
use crate::memory::Memory;
use crate::os::{Body, Machine, Process, Program};
use crate::world::World;
use determino_base::clock::Clock;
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
    machine_with_files(jdk, memory, class_path, main, m)
}

/// The same with files that are on no disk of this computer's, as in a browser: each by its path below `/app`, and what is
/// in it. The class path is of names among them, with commas between; `.` is all of `/app`. The main class can be a jar.
pub fn java_machine_of(
    jdk: Image,
    name: &str,
    memory: Memory,
    files: &BTreeMap<String, Vec<u8>>,
    class_path: &str,
    main: &str,
) -> Result<Machine, String> {
    let mut m = Machine::new(name);
    for (path, bytes) in files {
        m.disk.put(&format!("/app/{path}"), bytes.clone()).map_err(|e| format!("{path}: {e:?}"))?;
    }
    machine_with_files(jdk, memory, class_path, main, m)
}

/// The machine with a JVM for the files that are on its disk already.
fn machine_with_files(
    jdk: Image,
    memory: Memory,
    class_path: &str,
    main: &str,
    mut m: Machine,
) -> Result<Machine, String> {
    // Libraries read who is to be asked for names. Simple: nobody is there, and the JDK asks the kernel instead.
    m.disk.put("/etc/resolv.conf", b"nameserver 127.0.0.53\n".to_vec())?;
    let class_path = &wildcards(&m.disk, class_path);
    let version = jdk.version().ok_or("JDK is missing java.lang.Object")?;
    let mut jvm = jvm_for(main, class_path, version);
    // Among its own files, where its user may make some.
    m.disk.folder("/app")?;
    jvm.directory = "/app".into();
    machine_for(jdk, memory, jvm, m)
}

/// Of a JDK's file `release`, whose lines are as `JAVA_VERSION="21.0.9"`: without the list of its modules.
fn released(file: &str) -> BTreeMap<String, String> {
    let all = file.lines().filter_map(|l| l.split_once('='));
    let all = all.map(|(name, value)| (name.trim().into(), value.trim().trim_matches('"').into()));
    all.filter(|(name, _): &(String, String)| name != "MODULES").collect()
}

/// The machine with this JVM, whose version is the JDK's.
fn machine_for(jdk: Image, mut memory: Memory, mut jvm: Jvm, mut m: Machine) -> Result<Machine, String> {
    let version = jvm.version;
    if !version.can_run() {
        return Err(format!("unsupported JDK version {version}; supported versions are 17, or 21 and later"));
    }
    let (system, release) = (jdk.system(), jdk.release());
    let says = |name| jdk.says(name).unwrap_or_default();
    let build = [says("java_runtime_version"), says("VENDOR")];
    let released = jdk.file("release").map(|f| released(&String::from_utf8_lossy(f))).unwrap_or_default();
    let is_semeru = jdk.is_semeru();
    if is_semeru && !version.knows_semerus {
        return Err(format!("OpenJ9 class library requires JDK 17, 21 or 25, got {version}"));
    }
    if is_semeru {
        jvm.runs_semerus_library();
    }
    let is_android = jdk.is_androids();
    if is_android {
        if !memory.has_instructions_of(Maker::Art) {
            return Err("art's instructions are modelled for x86 and for arm of 64 bits, not for this processor".into());
        }
        let is_one = |p: &str| [".jar", ".dex", ".apk", ".zip"].iter().any(|e| p.ends_with(e));
        if jvm.main.is_empty() || is_one(&jvm.main) || !jvm.class_path.split(':').all(is_one) {
            let wrong = "Android's class path is of jars with DEX files in them, and its main class has to be named";
            return Err(format!("{wrong}: got {:?} and {:?}", jvm.class_path, jvm.main));
        }
        // A relative one is below `/` to Android's library, wherever the program stands.
        let there = |p: &str| if p.starts_with('/') { p.into() } else { format!("/app/{p}") };
        jvm.class_path = jvm.class_path.split(':').map(there).collect::<Vec<_>>().join(":");
        jvm.runs_android(jdk.clone());
        memory.set_maker(Maker::Art);
    }
    let width = if memory.is_of_32_bits() { Width::Bits32 } else { jdk.width() };
    m.set_system(system);
    jvm.directory = m.disk.absolute(&jvm.directory);
    m.disk.jdk = Some(jdk);
    jvm.architecture = memory.architecture(Width::Bits64).into();
    jvm.system = system;
    jvm.build = build;
    jvm.released = released;
    jvm.full_barriers = memory.full_barriers();
    jvm.returns_behind_stores = memory.interpreter_fences_returns();
    jvm.is_all_interpreted = memory.is_all_interpreted();
    memory.for_jdk(version.0 as u32);
    m.start(memory, Program::Jvm(Box::new(jvm)));
    if is_android {
        // All sockets that its library makes are of IPv6.
        m.set_ipv6();
        // Where Android's programs keep their files: there is no `/tmp`.
        m.disk.put_directory("/data/local/tmp")?;
    }
    if is_semeru {
        m.set_jvm("openj9")?;
    }
    if width == Width::Bits32 {
        m.set_32_bits()?;
    }
    m.set_quirks_of(&release);
    Ok(m)
}

/// What can be said of a machine before its first step, beside its files and its main class. The command and both libraries
/// give it so. Whatever isn't said stays as the machine was made.
#[derive(Debug, Default)]
pub struct Settings {
    /// `hotspot` or `openj9`.
    pub jvm: Option<String>,
    pub pace: Option<u64>,
    /// What its wall clock says at first, in nanoseconds since 1970: see [`parse_time`](determino_base::clock::parse_time).
    pub start_time: Option<i64>,
    pub seed: Option<u64>,
    /// Bytes; 0 is what a real JVM would take.
    pub stack: u32,
    pub heap: u64,
    pub collects: Option<bool>,
    /// `ext4`, `btrfs` or `apfs`.
    pub disk: Option<String>,
    /// 32 or 64.
    pub bits: Option<u32>,
    pub ipv6: bool,
    pub processors: Option<u32>,
    /// The number of the user whose the processes are.
    pub user: Option<u32>,
    /// From where relative paths are meant. It is made if it isn't there.
    pub working_directory: Option<String>,
    /// Those of `java`.
    pub options: Vec<String>,
    pub arguments: Vec<String>,
    pub environment: Vec<String>,
    /// By name, and whether it is on.
    pub quirks: Vec<(String, bool)>,
}

impl Settings {
    /// In an order in which each finds what it needs: which JVM it is comes before what is said of a JVM.
    pub fn apply(&self, m: &mut Machine) -> Result<(), String> {
        const PAGE: usize = 4096;
        if let Some(name) = &self.jvm {
            m.set_jvm(name)?;
        }
        if let Some(n) = self.pace {
            m.counter.pace = n;
        }
        if let Some(at) = self.start_time {
            let now = m.clocks.read(&m.counter, Clock::Real);
            m.clocks.set(at - now);
        }
        if let Some(n) = self.seed {
            m.set_seed(n);
        }
        if let Some(on) = self.collects {
            m.set_collects(if on { Collects::Always } else { Collects::Never });
        }
        m.set_limits(self.stack, self.heap);
        match self.disk.as_deref() {
            None => (),
            Some("ext4") => m.disk.with_ext4(PAGE),
            Some("btrfs") => m.disk.with_btrfs(PAGE),
            Some("apfs") => m.disk.with_apfs(PAGE),
            Some(other) => return Err(format!("unsupported filesystem {other}; expected ext4, btrfs, or apfs")),
        }
        match self.bits {
            None | Some(64) => (),
            Some(32) => m.set_32_bits()?,
            Some(n) => return Err(format!("unsupported architecture width {n} bits; expected 32 or 64")),
        }
        if self.ipv6 {
            m.set_ipv6();
        }
        m.set_arguments(&self.arguments);
        m.set_environment(&self.environment);
        if let Some(n) = self.processors {
            m.set_processors(n);
        }
        if let Some(n) = self.user {
            m.set_user(n);
        }
        if let Some(path) = &self.working_directory {
            m.set_working_directory(path)?;
        }
        self.options.iter().try_for_each(|o| m.add_option(o))?;
        self.quirks.iter().try_for_each(|(name, on)| m.set_quirk(name, *on))
    }
}

/// One for host passthrough, before [`World::connect_to_host`]: nothing is on its disk but the JDK. The class path is as the `java`
/// command has it on this computer; the main class is one of it, or nothing, and then it is a jar with its own.
pub fn java_machine_on_host(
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
    let mut jvm = Jvm::with_path(main, &class_path, jdk.version().ok_or("JDK is missing java.lang.Object")?);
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
        return Err(format!("{name}: {size} bytes exceeds max file size ({most}); remove it from the class path"));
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
        return Err(format!("class path entries not found: {}", path.display()));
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
            Program::Toy(_) | Program::Scripted(_) => None,
        });
        let (memory, first) = first.ok_or("cannot infer JDK from a machine without a JVM")?;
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
        jvm.has_environment(java.environment.as_ref().unwrap_or(&first.environment));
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
    let is_new = |p: &Process| {
        p.threads.ever() == 1 && matches!(p.threads.get(0).map(|t| &t.body), Some(Body::Jvm(t)) if !t.has_begun())
    };
    if !matches!(&m.processes[..], [p] if is_new(p)) {
        return Err("expected a machine with one unstarted JVM".into());
    }
    let another = |m: &mut Machine, main: &str| match &mut m.processes[0].program {
        Program::Jvm(j) => j.replace_main(main),
        Program::Toy(_) | Program::Scripted(_) => None,
    };
    let mut key = m.clone();
    let Some(main) = another(&mut key, "") else { return goes_to_main(start_of(m)?.machine) };
    key.disk = Disk::default();
    key.disk.jdk = m.disk.jdk.clone();
    key.console.clear();
    key.starts.clear();
    let known = {
        // Nobody leaves it half done, so whoever failed meanwhile is no matter.
        let mut all = STARTS.lock().unwrap_or_else(|e| e.into_inner());
        let known = all.iter().find(|s| s.0 == key).map(|s| s.1.clone());
        known.unwrap_or_else(|| {
            // The oldest goes: a program that starts machines with ever other seeds would have each of them for good.
            if all.len() >= MOST_STARTS {
                all.remove(0);
            }
            all.push((key, Starts::default()));
            all[all.len() - 1].1.clone()
        })
    };
    // Whoever wants the same meanwhile waits here, and others don't.
    let mut known = known.lock().unwrap_or_else(|e| e.into_inner());
    let same = |s: &&Start| s.asked.iter().all(|(path, real, answer)| m.disk.asked(path, *real) == *answer);
    if let Some(s) = known.iter().find(same) {
        let mut given = Machine { disk: m.disk, console: m.console, starts: m.starts, ..s.machine.clone() };
        another(&mut given, &main);
        return goes_to_main(given);
    }
    let (disk, console) = (m.disk.clone(), m.console.clone());
    let s = start_of(m)?;
    let machine = s.machine.clone();
    if s.only_asked && machine.disk == disk && machine.console == console {
        known.push(s);
    }
    goes_to_main(machine)
}

/// What was started, by what it was before without what doesn't matter.
/// Of so many different machines.
const MOST_STARTS: usize = 64;

static STARTS: Mutex<Vec<(Machine, Starts)>> = Mutex::new(Vec::new());

type Starts = Arc<Mutex<Vec<Start>>>;

struct Start {
    machine: Machine,
    /// Of the disk beside the JDK's files: the path, whether its name without links was asked for, and the answer.
    asked: Vec<(String, Option<bool>, Result<Asked, Error>)>,
    /// It did nothing else with the disk.
    only_asked: bool,
}

/// With collection other threads are there before the main class, and none of them runs yet: what they could see of the
/// stores till then would fill the computer's memory.
fn in_order(w: &mut World, on: bool) {
    for p in w.machines[0].processes.iter_mut().filter(|p| p.memory.has_views()) {
        if p.jvm().is_some_and(|j| j.collects == Collects::Always) {
            p.in_order(on);
        }
    }
}

/// From where a start is the same for all main classes to where the main class's own part begins.
fn goes_to_main(m: Machine) -> Result<Machine, String> {
    let mut w = World { machines: vec![m], ..World::default() };
    in_order(&mut w, true);
    let (there, _) = w.run_until_main((0, 0, 0), |_, _| {}).map_err(|e| e.to_string())?;
    if !there {
        return Err(format!("JVM did not reach main class: {}", w.console(0)));
    }
    in_order(&mut w, false);
    Ok(w.machines.remove(0))
}

fn start_of(m: Machine) -> Result<Start, String> {
    let mut w = World { machines: vec![m], ..World::default() };
    in_order(&mut w, true);
    let (mut asked, mut only_asked) = (Vec::new(), true);
    let (there, _) = w
        .run_start((0, 0, 0), crate::jvm::Thread::before_its_command, |w, r| {
            let (path, real) = match r {
                Request::Stat(IoTarget::Path(path)) => (path, Some(None)),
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
        return Err(format!("JVM did not reach main class: {}", w.console(0)));
    }
    in_order(&mut w, false);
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
    m.start(memory, Program::Toy(crate::guest::toy::Toy::new("/app/program")));
    m
}

/// A machine on which nothing runs yet. Simple: it has Linux.
pub fn empty_machine(name: &str) -> Machine {
    Machine { disk: Disk::default(), ..Machine::new(name) }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::{Point, Run};
    use crate::guest::Request;
    use crate::world::{Step, World};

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
        assert!(none.unwrap_err().starts_with("class path entries not found"));
    }

    #[test]
    fn a_huge_file_beside_the_classes_is_refused_and_not_read() {
        let directory = std::env::temp_dir().join(format!("determino-huge-{}", std::process::id()));
        std::fs::create_dir_all(&directory).unwrap();
        std::fs::File::create(directory.join("huge")).unwrap().set_len(MOST_OF_A_FILE + 1).unwrap();
        let done = put_files(&mut Disk::default(), &directory);
        std::fs::remove_dir_all(&directory).unwrap();
        assert!(done.unwrap_err().contains("exceeds max file size"));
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
    fn androids_runtime_runs_no_jdk() {
        let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let jdk = Image::of_this_computer().unwrap();
        let mut m = java_machine_on(jdk, "jdks", Memory::plain(), &guests, None, "Hello").unwrap();
        assert!(m.set_jvm("art").is_err_and(|e| e.contains("can't run a JDK")));
    }

    #[test]
    fn programs_in_different_directories_share_one_start_and_another_jvm_or_disk_has_its_own() {
        let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests");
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
        seeded.set_seed(3);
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
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut w = World::default();
        w.add(started(java_machine("m0", Memory::plain(), &classes, "Loop").unwrap()).unwrap());
        // The loop goes round, and what its instructions name has been found.
        w.run_cooperative(200_000).unwrap();
        let first = w.clone();
        let steps = w.run_cooperative(10_000).unwrap();
        assert!(steps >= 10_000 && w != first);
        let (a, b) = (first.jvm(0, 0).unwrap(), w.jvm(0, 0).unwrap());
        assert!(a.classes.is_same(&b.classes) && a.methods.is_same(&b.methods) && a.refs.is_same(&b.refs));
        assert!(a.class_names.is_same(&b.class_names) && a.method_names.is_same(&b.method_names));
        assert!(a.selectors.is_same(&b.selectors) && a.interned.is_same(&b.interned) && a.modules.is_same(&b.modules));
        assert!(first.machines[0].disk.nodes.is_same(&w.machines[0].disk.nodes));
    }

    /// A script asks for a value at each hit of a point, each time in a copy. When a call made all methods anew, one took 40 ms in a
    /// program with a hundred thousand of them.
    #[test]
    fn a_call_in_an_expression_leaves_the_methods_and_names_in_common_with_the_first() {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut first = World::default();
        first.add(started(java_machine("m0", Memory::plain(), &classes, "Evaluates").unwrap()).unwrap());
        let points = vec![(vec![(0, 0, 0)], Point::Method("Evaluates.here".into()))];
        first.run(&Run { points, ..Run::default() }).unwrap();
        let ask = |w: &mut World| w.evaluate((0, 0, 0), 0, "Thread.currentThread().getName().length()", &[]).unwrap();
        // The first time finds what the methods' instructions name, which is a change.
        let four = ask(&mut first);
        let mut w = first.clone();
        assert_eq!(ask(&mut w), four);
        let (a, b) = (first.jvm(0, 0).unwrap(), w.jvm(0, 0).unwrap());
        assert!(b.methods.len() > a.methods.len() && a.methods.is_grown_from_the_same(&b.methods));
        assert!(a.method_names.is_same(&b.method_names) && a.classes.is_same(&b.classes) && a.refs.is_same(&b.refs));
    }

    /// The short way through a step is taken only where the long one does the same: at each of these steps the thread stands
    /// before nothing but its own.
    #[test]
    fn a_plain_instruction_asks_nothing_of_the_machine() {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut w = World::default();
        w.add(java_machine("m0", Memory::x86(), &classes, "Hello").unwrap());
        let (mut plain, mut all) = (0u64, 0u64);
        loop {
            let m = &w.machines[0];
            if m.is_at_a_plain_one(0, 0) {
                assert_eq!(m.next_request(0, 0).unwrap(), Some(Request::Own));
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
