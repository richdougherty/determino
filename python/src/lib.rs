//! The world for Python, as thin as can be: numbers, texts and tuples. What is pleasant to use is in `determino/`.

use std::borrow::Cow;

use determino::compiler::graph::{About, Choice};
use determino::compiler::Compiled;
use determino::disk::Contents;
use determino::drive::change::Given;
use determino::drive::expressions::Named;
use determino::drive::history::file::Line;
use determino::drive::history::History;
use determino::drive::profile::Profile;
use determino::drive::world_file::WorldFile;
use determino::drive::Asks;
use determino::drive::{
    empty_machine, java_machine_on, java_machine_on_host, started, toy_machine, Java, Settings, Who,
};
use determino::drive::{
    Analysis, Argument, Asked, Back, Due, Ended, FileSyscall, HeapObject, Pending, Point, Policy, Run, Told, Value,
    Wanted,
};
use determino::guest::scripted;
use determino::guest::Stop;
use determino::jdwp::connection::{Open, TransportConfig};
use determino::jvm::classfile::ClassFile;
use determino::jvm::image::Image;
use determino::jvm::limits::Fails;
use determino::memory::Memory;
use determino::net::ip::Ip;
use determino::net::sockets::Address;
use determino::os::clock::parse_time;
use determino::os::native_memory::{BlockShown, ErrorShown};
use determino::os::Process;
use determino::world::{Step, World};
use pyo3::exceptions::PyValueError;
use pyo3::prelude::*;
use pyo3::types::PyBytes;
use pyo3::IntoPyObjectExt;
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

// It has two base classes, which only one written in Python can have.
pyo3::import_exception!(determino._errors, NotModelled);
pyo3::import_exception!(determino._errors, NativeMemoryError);

fn stopped(s: Stop) -> PyErr {
    if s.is_an_error_of_the_program() {
        return NativeMemoryError::new_err(s.0);
    }
    NotModelled::new_err(s.0)
}

/// A call that changes files: the thread, what it does, the path and the other path, how many bytes, where the thread
/// stood in the program, and how it can fail.
type ToldCall = (Who, &'static str, String, Option<String>, u64, Option<String>, Vec<&'static str>);

fn told_call(call: FileSyscall) -> ToldCall {
    let FileSyscall { who, change, place, mut errors } = call;
    if change.pages > 0 {
        errors.push("disk_full");
    }
    (who, change.does, change.path, change.to, change.size, place, errors)
}

/// A thread's name and its calls.
type LeakedWords =
    ((u32, u32), u32, &'static str, String, (Who, String, &'static str, String, u64), Vec<String>, (bool, bool, bool));
type AccessWords = (Who, String, &'static str, String, u64);
type TakenWords = (String, (Who, String, &'static str, String, u64), Vec<String>);
type ToldSite = (String, Vec<String>);
/// Address, size, whether it is of a file, who allocated it and who freed it.
type ToldBlock = (u64, u64, bool, ToldSite, Option<ToldSite>);
/// What is wrong, what the thread did, address and size, the thread, and the block.
type ToldError = (&'static str, String, u64, u64, ToldSite, Option<ToldBlock>, u64, String);

/// The views of a place: its name, where it is, whether it is volatile, what is in memory, and each thread's.
type ToldViews = (String, u64, bool, PyValue, Vec<(Who, Vec<PyValue>, Vec<Option<PyValue>>)>);

fn told_views(py: Python, v: determino::drive::views::Views) -> PyResult<ToldViews> {
    let mut threads = vec![];
    for t in v.threads {
        let may = t.may_load.into_iter().map(|v| to_python(py, v)).collect::<PyResult<_>>()?;
        let own = t.on_its_way.into_iter().map(|v| v.map(|v| to_python(py, v)).transpose()).collect::<PyResult<_>>()?;
        threads.push((t.who, may, own));
    }
    Ok((v.name, v.address, v.is_volatile, to_python(py, v.in_memory)?, threads))
}

fn told_block(b: BlockShown) -> ToldBlock {
    (b.at, b.size, b.mapped, (b.allocated.thread, b.allocated.calls), b.freed.map(|f| (f.thread, f.calls)))
}

fn wrong(s: impl Into<String>) -> PyErr {
    PyValueError::new_err(s.into())
}

/// Reading a JDK takes a moment, so each is read once.
static JDKS: Mutex<Option<HashMap<Option<PathBuf>, Image>>> = Mutex::new(None);

fn jdk(home: Option<PathBuf>) -> PyResult<Image> {
    let mut all = JDKS.lock().map_err(|e| wrong(e.to_string()))?;
    let all = all.get_or_insert_with(HashMap::new);
    if let Some(i) = all.get(&home) {
        return Ok(i.clone());
    }
    let image = home.as_deref().map_or_else(Image::of_this_computer, Image::of).map_err(wrong)?;
    all.insert(home, image.clone());
    Ok(image)
}

fn step(s: &str) -> PyResult<Step> {
    s.parse().map_err(wrong)
}

fn point(words: Vec<String>) -> PyResult<Point> {
    Point::parse(&words.iter().map(String::as_str).collect::<Vec<_>>()).map_err(wrong)
}

/// (what, value): a reference is told from a number.
type PyValue = (&'static str, Py<PyAny>);

/// Calls as Python has them, the innermost first.
fn calls(py: Python, all: Vec<determino::drive::Call>) -> PyResult<Vec<Call>> {
    let call = |c: determino::drive::Call| {
        let names = (c.class, c.method, c.descriptor, c.line, c.bytecode, c.instruction, c.locals, c.operands);
        let values = c.values.into_iter().map(|v| to_python(py, v)).collect::<PyResult<_>>()?;
        Ok((names, c.names, values, c.loader, c.source))
    };
    all.into_iter().map(call).collect()
}

fn to_python(py: Python, v: Value) -> PyResult<PyValue> {
    Ok(match v {
        Value::Truth(b) => ("truth", b.into_py_any(py)?),
        Value::Char(c) => ("char", char::from_u32(c as u32).unwrap_or('\u{fffd}').into_py_any(py)?),
        Value::Whole(n) => ("whole", n.into_py_any(py)?),
        Value::Float(f) => ("float", f.into_py_any(py)?),
        Value::Reference(r) => ("reference", r.into_py_any(py)?),
    })
}

/// The other way round.
fn from_python(kind: &str, v: Bound<PyAny>) -> PyResult<Given> {
    Ok(Given::Value(match kind {
        "truth" => Value::Truth(v.extract()?),
        "whole" => Value::Whole(v.extract()?),
        "float" => Value::Float(v.extract()?),
        "reference" => Value::Reference(v.extract()?),
        "bytes" => return Ok(Given::Bytes(v.extract()?)),
        _ => return Ok(Given::Text(v.extract()?)),
    }))
}

/// What waits for a clock: the machine, nanoseconds, the kind, the thread, and the same in words.
type ToldPending = (u32, u64, &'static str, Option<Who>, String);

/// What there is of one, the names of its locals and their values, its class's loader, and the source file.
type Call = (Frame, Vec<(String, u16)>, Vec<PyValue>, Option<u32>, Option<String>);
/// Class, method, descriptor, line, place in the bytecode, next instruction, locals, operands.
type Frame = (String, String, String, Option<u16>, Option<u16>, String, Vec<i64>, Vec<i64>);

/// Paths and what is in each file; a directory has nothing.
type Files<'p> = BTreeMap<String, Option<Bound<'p, PyBytes>>>;

#[pyclass(name = "World", module = "_determino")]
struct PyWorld(History, Raised);

impl PyWorld {
    fn has(&self, m: u32) -> PyResult<()> {
        ((m as usize) < self.0.machines.len()).then_some(()).ok_or_else(|| wrong(format!("there is no machine {m}")))
    }

    /// Python's own handlers of signals are what can end a run early, by an exception.
    fn asks_python(&self) -> Asks {
        let raised = self.1.clone();
        Box::new(move || match Python::attach(|py| py.check_signals()) {
            Ok(()) => false,
            Err(e) => {
                *raised.lock().expect("nobody panics with it") = Some(e);
                true
            }
        })
    }

    fn has_a_copy(&self) -> PyResult<()> {
        if self.0.is_live() && !self.0.is_kept() {
            return Err(wrong(NOT_RECORDED));
        }
        Ok(())
    }

    fn of(&self, (m, p): (u32, u32)) -> PyResult<&Process> {
        self.has(m)?;
        let found = self.0.machines[m as usize].processes.get(p as usize);
        found.ok_or_else(|| wrong(format!("there is no process {p} on machine {m} since it was switched on")))
    }
}

const NOT_RECORDED: &str =
    "a world with host passthrough can be copied and saved only if it records its input from the host: \
                    world.history = True before it runs";
/// What a handler of a signal raised while something ran.
type Raised = Arc<Mutex<Option<PyErr>>>;

/// What came of a call: what it is, and itself in words.
type CallResult = (&'static str, Vec<String>);

#[pymethods]
impl PyWorld {
    #[new]
    fn new() -> PyWorld {
        PyWorld(World::default().into(), Raised::default())
    }

    /// A machine with a JVM. Answers its number.
    #[pyo3(signature = (files, main, class_path, memory, jdk_home, name, seed, stack, heap, gc, disk, pace, start_time, options, arguments, environment, processors, user, working_directory, bits, ipv6, quirks, start, jvm))]
    #[allow(clippy::too_many_arguments)]
    fn java(
        &mut self,
        py: Python,
        files: PathBuf,
        main: &str,
        class_path: Option<&str>,
        memory: &str,
        jdk_home: Option<PathBuf>,
        name: &str,
        seed: Option<u64>,
        stack: u32,
        heap: u64,
        gc: Option<bool>,
        disk: Option<String>,
        pace: Option<u64>,
        start_time: Option<String>,
        options: Vec<String>,
        arguments: Vec<String>,
        environment: Vec<String>,
        processors: Option<u32>,
        user: Option<u32>,
        working_directory: Option<String>,
        bits: Option<u32>,
        ipv6: bool,
        quirks: Vec<(String, bool)>,
        start: bool,
        jvm: &str,
    ) -> PyResult<u32> {
        let memory = Memory::named(memory).ok_or_else(|| wrong(format!("there is no memory {memory}")))?;
        let settings = Settings {
            jvm: Some(jvm.into()),
            pace,
            start_time: start_time.map(|t| parse_time(&t)).transpose().map_err(wrong)?,
            seed,
            stack,
            heap,
            collects: gc,
            disk,
            bits,
            ipv6,
            processors,
            user,
            working_directory,
            options,
            arguments,
            environment,
            quirks,
        };
        let made = py.detach(|| -> PyResult<_> {
            let mut m = java_machine_on(jdk(jdk_home)?, name, memory, &files, class_path, main).map_err(wrong)?;
            settings.apply(&mut m).map_err(wrong)?;
            if start {
                started(m).map_err(wrong)
            } else {
                Ok(m)
            }
        })?;
        Ok(self.0.add(made))
    }

    /// Adds the machines of a file, and takes its policy. `over` is JSON, an object: settings that go before the file's. Answers the names
    /// of those that did, the files that it read, and of the first machine the main class and the class path.
    #[allow(clippy::type_complexity)]
    fn add_from_file(
        &mut self,
        py: Python,
        path: PathBuf,
        over: &str,
    ) -> PyResult<(Vec<String>, Vec<PathBuf>, String, Vec<PathBuf>)> {
        let mut file = py.detach(|| WorldFile::read(&path, over)).map_err(wrong)?;
        let (policy, overridden) = (std::mem::take(&mut file.policy), std::mem::take(&mut file.overridden));
        let (inputs, main) = (std::mem::take(&mut file.inputs), std::mem::take(&mut file.main));
        let class_path = std::mem::take(&mut file.class_path);
        let jdks = |home: Option<&Path>| jdk(home.map(Path::to_path_buf)).map_err(|e| e.to_string());
        let machines = py.detach(|| file.build(jdks)).map_err(|e| wrong(format!("{}: {e}", path.display())))?;
        for m in machines {
            self.0.add(m);
        }
        self.0.set_policy(policy);
        Ok((overridden, inputs, main, class_path))
    }

    /// A machine with a JVM that has this computer's files, network, clock and terminal. Answers its number.
    #[allow(clippy::too_many_arguments)]
    fn java_on_host(
        &mut self,
        py: Python,
        class_path: &str,
        main: &str,
        memory: &str,
        jdk_home: Option<PathBuf>,
        jvm: &str,
        seed: Option<u64>,
        gc: Option<bool>,
        pace: u64,
        options: Vec<String>,
        arguments: Vec<String>,
        processors: u32,
    ) -> PyResult<u32> {
        let memory = Memory::named(memory).ok_or_else(|| wrong(format!("there is no memory {memory}")))?;
        let mut m = java_machine_on_host(jdk(jdk_home)?, "here", memory, class_path, main).map_err(wrong)?;
        let settings = Settings {
            jvm: Some(jvm.into()),
            pace: Some(pace),
            seed,
            collects: gc,
            options,
            arguments,
            processors: Some(processors),
            ..Settings::default()
        };
        settings.apply(&mut m).map_err(wrong)?;
        let n = self.0.add(m);
        py.detach(|| self.0.connect_to_host(n)).map_err(wrong)?;
        let asks = self.asks_python();
        self.0.set_stop_check(Some(asks));
        // It begins with what comes from the host.
        if self.0.is_kept() {
            self.0.set_recording(true);
        }
        Ok(n)
    }

    /// Another JVM on a machine: its number there.
    #[allow(clippy::too_many_arguments)]
    fn java_on(
        &mut self,
        py: Python,
        m: u32,
        main: &str,
        files: Option<PathBuf>,
        class_path: Option<&str>,
        arguments: Vec<String>,
        options: Vec<String>,
        environment: Option<Vec<String>>,
        seed: Option<u64>,
        stack: u32,
        heap: u64,
        start: bool,
    ) -> PyResult<u32> {
        self.has(m)?;
        let files = files.as_deref();
        let java = Java { main, class_path, files, arguments, options, environment, seed, stack, heap };
        let world = &mut self.0;
        py.detach(|| world.add_jvm(m, &java, start)).map_err(wrong)
    }

    /// A machine on which nothing runs yet.
    fn machine(&mut self, name: &str) -> u32 {
        self.0.add(empty_machine(name))
    }

    /// The address of a machine.
    fn address(&self, m: u32) -> PyResult<u32> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].sockets.ip)
    }

    /// Its address of IPv6, if it has IPv6.
    fn ipv6_address(&self, m: u32) -> PyResult<Option<String>> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].sockets.six().map(|ip| ip.short()))
    }

    /// Another process on a machine, that the script controls.
    fn add_scripted(&mut self, m: u32, name: &str, arguments: Vec<String>) -> PyResult<u32> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].add_scripted(name, arguments))
    }

    /// Whoever writes the script controls each process that this program is started as.
    fn program(&mut self, m: u32, path: &str) -> PyResult<()> {
        self.has(m)?;
        self.0.machines[m as usize].register_scripted_program(path).map_err(wrong)
    }

    fn command(&self, of: (u32, u32)) -> PyResult<Vec<String>> {
        self.of(of)?;
        Ok(self.0.machines[of.0 as usize].command(of.1))
    }

    /// The directory that it is in, and its environment variables, `NAME=value` each.
    fn directory(&self, of: (u32, u32)) -> PyResult<String> {
        Ok(self.of(of)?.directory.clone())
    }

    fn environment(&self, of: (u32, u32)) -> PyResult<Vec<String>> {
        self.of(of)?;
        Ok(self.0.machines[of.0 as usize].environment(of.1))
    }

    fn is_scripted(&self, of: (u32, u32)) -> bool {
        self.0.machines.get(of.0 as usize).is_some_and(|m| m.scripted(of.1).is_some())
    }

    /// It does this now, and that comes of it. None: it would have to wait, and nothing has happened.
    fn act(&mut self, of: (u32, u32), call: &str, words: Vec<String>) -> PyResult<Option<CallResult>> {
        self.of(of)?;
        let words: Vec<_> = words.iter().map(String::as_str).collect();
        let call = scripted::Call::parse(call, &words).map_err(wrong)?;
        Ok(self.0.scripted_call(of.0, of.1, call).map_err(wrong)?.map(|t| t.words()))
    }

    /// It stands before this from now on.
    fn leave(&mut self, of: (u32, u32), call: &str, words: Vec<String>) -> PyResult<()> {
        self.of(of)?;
        let words: Vec<_> = words.iter().map(String::as_str).collect();
        let call = scripted::Call::parse(call, &words).map_err(wrong)?;
        self.0.machines[of.0 as usize].set_scripted_call(of.1, call).map_err(wrong)
    }

    /// Between its calls it waits for what this watch of its has to tell, for so many nanoseconds at most, or no more.
    fn waits_on(&mut self, of: (u32, u32), watch: Option<u32>, time: Option<u64>) -> PyResult<()> {
        self.of(of)?;
        self.0.scripted_waits(of.0, of.1, watch, time).map_err(wrong)
    }

    /// What woke it from its wait, number and events of each, taken. None: nothing has.
    fn woken(&mut self, of: (u32, u32)) -> PyResult<Option<Vec<(u32, u32)>>> {
        self.of(of)?;
        Ok(self.0.scripted_woken(of.0, of.1))
    }

    /// What came of its last call. None: it is still in it, or has done none.
    fn answer(&self, of: (u32, u32)) -> PyResult<Option<CallResult>> {
        self.of(of)?;
        Ok(self.0.machines[of.0 as usize].scripted(of.1).and_then(|t| t.result()).map(|t| t.words()))
    }

    /// A machine that runs a program of the small assembler's.
    fn toy(&mut self, name: &str, memory: &str, program: &str) -> PyResult<u32> {
        let memory = Memory::named(memory).ok_or_else(|| wrong(format!("there is no memory {memory}")))?;
        Ok(self.0.add(toy_machine(name, memory, program)))
    }

    fn quirks(&self, m: usize) -> PyResult<Vec<(&str, bool)>> {
        Ok(self.0.machines.get(m).ok_or_else(|| wrong(format!("no machine {m}")))?.all_quirks())
    }

    #[getter]
    fn machines(&self) -> usize {
        self.0.machines.len()
    }

    /// Injects a datagram with a spoofed sender address. Each address is an IPv4 address and a port.
    fn inject_datagram(&mut self, sender: (String, u16), receiver: (String, u16), data: &[u8]) -> PyResult<()> {
        let address = |(ip, port): (String, u16)| match ip.parse::<std::net::Ipv4Addr>() {
            Ok(ip) => Ok(Address { ip: Ip::Four(ip.into()), port }),
            Err(_) => Err(wrong(format!("{ip:?} is not an IPv4 address"))),
        };
        self.0.inject_datagram(address(sender)?, address(receiver)?, data).map_err(wrong)
    }

    fn set_addresses(&mut self, name: &str, addresses: Vec<String>) -> PyResult<()> {
        self.0.set_addresses(name, &addresses).map_err(wrong)
    }

    #[getter]
    fn get_lossy(&self) -> bool {
        self.0.network.lossy
    }

    #[setter]
    fn set_lossy(&mut self, lossy: bool) {
        self.0.network.lossy = lossy;
    }

    #[getter]
    fn get_history(&self) -> bool {
        self.0.is_kept()
    }

    #[setter]
    fn set_history(&mut self, on: bool) {
        if self.0.is_kept() != on {
            self.0.set_recording(on);
        }
    }

    /// Back to the last time that a thread stood at one of the points, or on to the next: whose and which.
    fn goes_to(
        &mut self,
        py: Python,
        points: Vec<(Vec<Who>, Vec<String>)>,
        on: bool,
    ) -> PyResult<Option<(Who, usize)>> {
        let points = points.into_iter().map(|(who, p)| Ok((who, point(p)?))).collect::<PyResult<Vec<_>>>()?;
        let h = &mut self.0;
        py.detach(|| if on { h.on_to(&points) } else { h.back_to(&points) }).map_err(stopped)
    }

    /// Back by so many steps, or on through what was gone back over.
    fn goes_by(&mut self, py: Python, steps: u64, on: bool) -> PyResult<()> {
        let h = &mut self.0;
        py.detach(|| if on { h.on_by(steps) } else { h.back_by(steps) }).map_err(stopped)
    }

    /// Back by one: "line" or "step" of a thread.
    fn goes_back(&mut self, py: Python, who: Who, by: &str) -> PyResult<bool> {
        let h = &mut self.0;
        py.detach(|| match by {
            "line" => h.line_back(who),
            "line into" => h.line_back_into(who, vec![]),
            "call" => h.call_back(who),
            _ => h.step_back(who),
        })
        .map_err(stopped)
    }

    /// What a debugger shows of the whole history, as JSON: [`determino::drive::reports`].
    fn report(&mut self, py: Python<'_>, name: &str, options: &str) -> PyResult<String> {
        let h = &mut self.0;
        py.detach(|| h.report(name, options)).map_err(stopped)
    }

    /// What was done since the history began, a line for each.
    fn script(&self) -> Vec<String> {
        self.0.script().iter().map(|l| l.to_string()).collect()
    }

    fn follow(&mut self, py: Python, lines: Vec<String>) -> PyResult<()> {
        let lines: Vec<Line> =
            lines.iter().map(|l| l.parse()).collect::<Result<_, String>>().map_err(PyValueError::new_err)?;
        let h = &mut self.0;
        py.detach(|| h.run_script(&lines)).map_err(|s| PyValueError::new_err(s.0))
    }

    fn bookmark(&mut self, name: &str, note: &str, thread: Option<Who>) -> PyResult<()> {
        self.0.bookmark(name, note, thread).map_err(stopped)
    }

    /// Of each: its name, step, note and thread.
    fn bookmarks(&self) -> Vec<(String, u64, String, Option<Who>)> {
        self.0.bookmarks().iter().map(|b| (b.name.clone(), b.step, b.note.clone(), b.thread)).collect()
    }

    fn go_to_bookmark(&mut self, py: Python, name: &str) -> PyResult<bool> {
        let h = &mut self.0;
        py.detach(|| h.go_to_bookmark(name)).map_err(stopped)
    }

    fn delete_bookmark(&mut self, name: &str) -> bool {
        self.0.delete_bookmark(name)
    }

    fn undo(&mut self, py: Python) -> PyResult<bool> {
        let h = &mut self.0;
        py.detach(|| h.undo()).map_err(stopped)
    }

    fn redo(&mut self, py: Python) -> PyResult<bool> {
        let h = &mut self.0;
        py.detach(|| h.redo()).map_err(stopped)
    }

    fn copy(&self) -> PyResult<PyWorld> {
        self.has_a_copy()?;
        Ok(PyWorld(self.0.clone(), Raised::default()))
    }

    /// What differs from an earlier copy of this world, as JSON, and the same in lines.
    fn changes_since(&self, before: &PyWorld) -> (String, String) {
        let changes = self.0.changes_since(&before.0);
        (changes.json(), changes.shown())
    }

    fn observe(&mut self, on: bool) {
        self.0.observe(on);
    }

    fn is_observed(&self) -> bool {
        self.0.is_observed()
    }

    /// Whether it uses the host, where nothing can be undone.
    fn is_live(&self) -> bool {
        self.0.is_live()
    }

    /// The world as it is now, observed since its history began, and without that history.
    fn replay_observed(&mut self, py: Python) -> PyResult<PyWorld> {
        let h = &mut self.0;
        let world = py.detach(|| h.observed()).map_err(stopped)?;
        Ok(PyWorld(world.into(), Raised::default()))
    }

    /// The number of the last step, as `races` has it.
    fn steps_done(&self) -> u64 {
        self.0.steps_done()
    }

    /// What orders two accesses, each given by its thread and the number of its step: who, its name, what it did and where, and
    /// the step's number. None: nothing does.
    #[allow(clippy::type_complexity)]
    fn happens_before(
        &mut self,
        py: Python<'_>,
        first: (Who, u64),
        second: (Who, u64),
    ) -> PyResult<Option<Vec<(Who, String, String, String, u64)>>> {
        let h = &mut self.0;
        let links = py.detach(|| h.happens_before(first, second)).map_err(stopped)?.map_err(PyValueError::new_err)?;
        Ok(links.map(|all| all.into_iter().map(|l| (l.who, l.name, l.what, l.location, l.step)).collect()))
    }

    /// Who stored last to the value at an address of a process, or who made the object there: the thread, or None for the debugger or a
    /// script, the step's number, and all of it in words.
    fn origin(&self, m: u32, p: u32, address: u64, made: bool) -> Option<(Option<Who>, u64, String)> {
        let by = if made { self.0.birth((m, p), address) } else { self.0.origin((m, p), address) }?;
        Some((by.origin().map(|o| o.who), by.step(), self.0.by_shown(by)))
    }

    /// What threads read from connections and wrote to them while the world was observed, the oldest first: the
    /// thread, the step's number, where the thread stood in words, whether it wrote, the socket's own address and the
    /// other end's, and the bytes.
    #[allow(clippy::type_complexity)]
    fn traffic(&self, py: Python<'_>) -> Vec<(Who, u64, String, bool, String, String, Py<PyBytes>)> {
        let shown = |t: &determino::drive::Traffic| {
            let remote = t.remote.map(|r| r.to_string()).unwrap_or_default();
            let bytes = PyBytes::new(py, &t.bytes).unbind();
            (t.origin.who, t.origin.step, self.0.origin_shown(t.origin), t.sent, t.local.to_string(), remote, bytes)
        };
        self.0.traffic().into_iter().map(shown).collect()
    }

    /// What became of all data that was sent while the world was observed: for each direction of a connection both addresses, and
    /// the bytes written, read, unread, in flight and dropped; for each datagram both ports, the data, how often it was sent, failed
    /// to send, received and is pending, and whether it is among the undelivered; then all of it in words.
    #[allow(clippy::type_complexity)]
    fn network_summary(
        &mut self,
        py: Python<'_>,
    ) -> PyResult<(
        Vec<(String, String, usize, usize, usize, usize, usize)>,
        Vec<((String, String, Py<PyBytes>, usize, usize, usize, usize), bool)>,
        String,
    )> {
        let all = self.0.network_summary().map_err(stopped)?;
        let flow = |f: &determino::drive::Flow| {
            (f.sender.to_string(), f.receiver.to_string(), f.written, f.read, f.unread, f.in_flight, f.dropped)
        };
        let datagram = |d: &determino::drive::Datagram| {
            let data = PyBytes::new(py, &d.data).unbind();
            let ports = (d.sender.to_string(), d.receiver.to_string());
            ((ports.0, ports.1, data, d.sent, d.failed, d.received, d.pending), d.is_undelivered())
        };
        Ok((all.flows.iter().map(flow).collect(), all.datagrams.iter().map(datagram).collect(), all.to_string()))
    }

    /// Each socket: machine, number, process, `tcp` or `udp`, its state, both addresses, then in one tuple the unread bytes
    /// and datagrams, the bytes that haven't arrived at the other end and the room, in the next whether the end has come and
    /// whether it was shut, who sleeps until it can read or write, and whether a selector watches for either.
    #[allow(clippy::type_complexity)]
    fn sockets(
        &self,
    ) -> Vec<(
        (u32, u32, Option<u32>),
        &'static str,
        String,
        String,
        Option<String>,
        (usize, usize, usize, usize),
        (bool, bool),
        (Vec<Who>, Vec<Who>),
        (bool, bool),
        (Option<(u32, u32)>, usize, u32),
    )> {
        let shown = |s: determino::drive::SocketState| {
            let kind = if s.datagram { "udp" } else { "tcp" };
            (
                (s.machine, s.number, s.process),
                kind,
                format!("{:?}", s.state).to_lowercase(),
                s.local.to_string(),
                s.remote.map(|r| r.to_string()),
                (s.unread, s.unread_datagrams, s.unsent, s.room),
                (s.ended, s.shut),
                (s.readers, s.writers),
                s.watched,
                (s.peer, s.accept_queue, s.backlog),
            )
        };
        self.0.socket_states().into_iter().map(shown).collect()
    }

    /// What was sent and hasn't arrived: both addresses, the protocol, flags, the bytes, when it can arrive, and the machine and
    /// the number of the socket that it is from.
    #[allow(clippy::type_complexity)]
    fn in_flight(
        &self,
        py: Python<'_>,
    ) -> Vec<(String, String, &'static str, Vec<&'static str>, Py<PyBytes>, Option<i64>, u32, Option<u32>)> {
        let shown = |i: determino::drive::InFlight| {
            let bytes = PyBytes::new(py, &i.bytes).unbind();
            (i.from.to_string(), i.to.to_string(), i.protocol, i.flags, bytes, i.due, i.machine, i.socket)
        };
        self.0.in_flight().into_iter().map(shown).collect()
    }

    /// The files of a machine at and under a path: its path, inode, kind, mode, links, owner, size and time; the pages that aren't on
    /// the disk, with whether each is on its way; whether it is durable, its durable size, and whether it was removed.
    #[allow(clippy::type_complexity)]
    fn list_files(
        &self,
        m: u32,
        under: &str,
    ) -> PyResult<
        Vec<(
            (String, u32, &'static str, u32, u32, (u32, u32), usize, i64),
            Vec<(u32, bool)>,
            (bool, Option<usize>, bool),
        )>,
    > {
        let files = self.0.list_files(m, under).ok_or_else(|| wrong(format!("no machine {m}")))?;
        let shown = |f: determino::drive::FileState| {
            let pages =
                f.dirty_pages.iter().map(|(p, is)| (*p, *is == determino::disk::PageState::Writeback)).collect();
            let of = (f.path, f.inode, f.kind, f.mode, f.links, (f.owner.user, f.owner.group), f.size, f.modified);
            (of, pages, (f.is_durable, f.durable_size, f.is_unlinked))
        };
        Ok(files.into_iter().map(shown).collect())
    }

    /// From now on the data races of each run are noted, or no longer.
    fn detect_races(&mut self, on: bool, packages: Vec<String>, through_locks: bool, exclusive: Vec<Vec<String>>) {
        match on && !packages.is_empty() {
            true => self.0.detect_races_in(&packages),
            false => self.0.detect_races(on),
        }
        if through_locks {
            self.0.detect_races_through_locks();
        }
        if !exclusive.is_empty() {
            self.0.detect_races_of_calls(exclusive);
        }
    }

    /// Those found: the value, twice who did what where, and how often. Who is the thread, its name, `load`, `store` or
    /// `swap`, where it stood, and the step's number.
    #[allow(clippy::type_complexity)]
    fn races(&self, through_locks: bool) -> Vec<(String, [(Who, String, &'static str, String, u64); 2], u64)> {
        let shown = |r: &determino::drive::Race| {
            let access = |a: &determino::drive::Access| {
                let name = self.0.name_then(a.origin).unwrap_or_default();
                (a.origin.who, name, a.op(), self.0.access_shown(r.of, a), a.origin.step)
            };
            (r.name.clone(), [access(&r.first), access(&r.second)], r.times)
        };
        match through_locks {
            true => self.0.races_through_locks().into_iter().map(shown).collect(),
            false => self.0.races().iter().map(shown).collect(),
        }
    }

    /// Each access to these places since the history began: the value, who did what where as in `races`, what it loaded and what
    /// it stored in words, and whether it loaded something older than the last store's.
    #[allow(clippy::type_complexity)]
    fn access_log(
        &mut self,
        py: Python<'_>,
        places: Vec<Vec<String>>,
    ) -> PyResult<Vec<(String, (Who, String, &'static str, String, u64), Option<String>, Option<String>, bool)>> {
        let places = places.into_iter().map(point).collect::<PyResult<Vec<_>>>()?;
        let h = &mut self.0;
        let all = py.detach(|| h.access_log(&places)).map_err(stopped)?;
        let words = |a: determino::drive::LoggedAccess| {
            (a.place, (a.origin.who, a.name, a.kind, a.location, a.origin.step), a.loaded, a.stored, a.is_stale)
        };
        Ok(all.into_iter().map(words).collect())
    }

    /// Calls of the one method without the other: the object, the call as an access, whether it is one of the second method, and the
    /// earlier one that had undone it already, if any.
    #[allow(clippy::type_complexity)]
    fn unpaired_calls(
        &self,
        py: Python<'_>,
        acquire: &str,
        release: &str,
    ) -> PyResult<Vec<(String, AccessWords, bool, Option<AccessWords>)>> {
        let h = &self.0;
        let found = py.detach(|| h.unpaired_calls(acquire, release)).map_err(stopped)?;
        let access = |c: determino::drive::PairedCall| (c.origin.who, c.thread, "call", c.location, c.origin.step);
        Ok(found.into_iter().map(|c| (c.object, access(c.call), c.is_release, c.earlier.map(access))).collect())
    }

    /// Output after a write that wasn't durable: the file, the change to it, as an access, where the output went, that one as an access,
    /// and how often.
    #[allow(clippy::type_complexity)]
    fn unsynced_outputs(&mut self, py: Python<'_>) -> PyResult<Vec<(String, AccessWords, String, AccessWords, u64)>> {
        let h = &mut self.0;
        let found = py.detach(|| h.unsynced_outputs()).map_err(stopped)?;
        let words = |o: determino::drive::UnsyncedOutput| {
            let wrote = (o.written.who, o.thread.clone(), o.does, o.written_at, o.written.step);
            let sent = (o.sent.who, o.thread, "write", o.sent_at, o.sent.step);
            (o.path, wrote, o.to, sent, o.times)
        };
        Ok(found.into_iter().map(words).collect())
    }

    /// The threads that wait for a notification that came before: each with its name, what it waits on, where, and whether its own code
    /// called `wait`; and who notified, as an access.
    #[allow(clippy::type_complexity)]
    fn missed_notifications(
        &mut self,
        py: Python<'_>,
        all: bool,
    ) -> PyResult<Vec<(Who, String, String, String, bool, (Who, String, &'static str, String, u64))>> {
        let h = &mut self.0;
        let found = py.detach(|| h.missed_notifications(all)).map_err(stopped)?;
        let words = |n: determino::drive::MissedNotification| {
            let by = (n.origin.who, n.notified_by, n.does, n.location, n.origin.step);
            (n.who, n.thread, n.on, n.waits_at, n.is_direct, by)
        };
        Ok(found.into_iter().map(words).collect())
    }

    /// Locks that threads take in opposite orders: of each thread the lock that it had and the one that it took, with where; the lock that
    /// all this is within, and how often.
    #[allow(clippy::type_complexity)]
    fn lock_order_inversions(
        &mut self,
        py: Python<'_>,
    ) -> PyResult<Vec<(Vec<(TakenWords, TakenWords)>, Option<String>, u64)>> {
        let h = &mut self.0;
        let all = py.detach(|| h.lock_inversions(true)).map_err(stopped)?;
        let taken = |name: &str, t: determino::drive::Taken| {
            (t.lock, (t.origin.who, name.to_string(), "acquire", t.location, t.origin.step), t.stack)
        };
        let nested = |n: determino::drive::Nested| (taken(&n.thread, n.held), taken(&n.thread, n.acquired));
        Ok(all.into_iter().map(|i| (i.acquisitions.into_iter().map(nested).collect(), i.guard, i.times)).collect())
    }

    /// All that programs have open, or had when they ended, with who opened it where, and whether each has ended, can come to it, and is
    /// the JDK.
    fn leaked_files(&mut self, py: Python<'_>) -> PyResult<Vec<LeakedWords>> {
        let h = &mut self.0;
        let all = py.detach(|| h.leaked_files(true)).map_err(stopped)?;
        let words = |f: determino::drive::LeakedFile| {
            let (stack, is) = (f.stack(), (f.has_ended, f.is_reachable, f.is_jdks));
            (f.of, f.descriptor, f.kind, f.name, (f.opened.who, f.thread, "open", f.location, f.opened.step), stack, is)
        };
        Ok(all.into_iter().map(words).collect())
    }

    /// The loads that gave an older value than another thread's last store, of the same places in the code one: the value, who loaded
    /// where and what, who had stored where and what, and how often.
    #[allow(clippy::type_complexity)]
    fn stale_loads(
        &mut self,
        py: Python<'_>,
    ) -> PyResult<
        Vec<(
            String,
            (Who, String, &'static str, String, u64),
            Option<String>,
            (Who, String, &'static str, String, u64),
            Option<String>,
            u64,
        )>,
    > {
        let h = &mut self.0;
        let all = py.detach(|| h.stale_loads()).map_err(stopped)?;
        let access = |a: determino::drive::LoggedAccess| (a.origin.who, a.name, a.kind, a.location, a.origin.step);
        let words = |s: determino::drive::StaleLoad| {
            let (loaded, stored) = (s.load.loaded.clone(), s.store.stored.clone());
            (s.name, access(s.load), loaded, access(s.store), stored, s.times)
        };
        Ok(all.into_iter().map(words).collect())
    }

    /// The history up to now, to be done again in parts with these things noted.
    fn analyze(&mut self, names: Vec<String>, places: Vec<Vec<String>>) -> PyResult<PyAnalysis> {
        let accesses = places.into_iter().map(point).collect::<PyResult<Vec<_>>>()?;
        let wanted = Wanted::of(&names, accesses).map_err(PyValueError::new_err)?;
        self.0.analyze(&wanted).map(|a| PyAnalysis(Mutex::new(a))).map_err(stopped)
    }

    /// Where the steps of the whole history went.
    fn history_profile(&mut self, py: Python<'_>, every: u64) -> PyResult<PyProfile> {
        let h = &mut self.0;
        Ok(PyProfile(py.detach(|| h.profile(every)).map_err(stopped)?))
    }

    /// Of each thread the spans of steps in which it ran or had another state, and all of it as text of this width.
    #[allow(clippy::type_complexity)]
    fn timeline(
        &mut self,
        py: Python<'_>,
        width: usize,
    ) -> PyResult<(Vec<(Who, Option<String>, Vec<(u64, u64, &'static str)>)>, String)> {
        let h = &mut self.0;
        let lanes = py.detach(|| h.timeline()).map_err(stopped)?;
        let text = determino::drive::timeline::chart(&lanes, width);
        let spans =
            |l: &determino::drive::timeline::Lane| l.spans.iter().map(|s| (s.from, s.to, s.did.name())).collect();
        Ok((lanes.iter().map(|l| (l.who, l.name.clone(), spans(l))).collect(), text))
    }

    /// The updates that can be lost: the value, and three accesses as in `races`: a thread's load, its store, and the store of
    /// another that can come between.
    #[allow(clippy::type_complexity)]
    fn lost_updates(&self) -> Vec<(String, [(Who, String, &'static str, String, u64); 3])> {
        let shown = |u: &determino::drive::LostUpdate| {
            let access = |a: &determino::drive::Access| {
                let name = self.0.name_then(a.origin).unwrap_or_default();
                (a.origin.who, name, a.op(), self.0.access_shown(u.of, a), a.origin.step)
            };
            (u.name.clone(), [access(&u.load), access(&u.store), access(&u.other)])
        };
        self.0.lost_updates().iter().map(shown).collect()
    }

    /// Where a static field is, or with an object its field or element. None: there is none of this name.
    #[pyo3(signature = (of, name, object=0))]
    fn address_of(&self, of: (u32, u32), name: &str, object: i64) -> Option<u64> {
        if object == 0 {
            self.0.address_of_static(of, name)
        } else {
            self.0.address_in(of, object, name)
        }
    }

    /// Whether the thread has returned from `main` and waits for the other threads to end.
    fn ends_jvm(&self, who: Who) -> bool {
        self.0.ends_jvm(who)
    }

    fn tag(&mut self, m: u32, p: u32, object: u64, name: &str) {
        self.0.tag((m, p), object, name);
    }

    fn tags(&self) -> Vec<(u32, u32, u64, String)> {
        self.0.tags().into_iter().map(|(of, at, name)| (of.0, of.1, at, name)).collect()
    }

    /// The faults that can be brought about now: the part of the world, the step, and what it does.
    fn faults(&self) -> PyResult<Vec<(String, String, String)>> {
        let all = self.0.faults().map_err(stopped)?;
        Ok(all
            .into_iter()
            .map(|(part, s)| (format!("{part:?}").to_lowercase(), s.to_string(), self.0.describe(s)))
            .collect())
    }

    /// The steps that cut the links between these groups of machines, and those that mend all that are cut.
    fn partition(&self, groups: Vec<Vec<u32>>) -> Vec<String> {
        self.0.partition(&groups).iter().map(|s| s.to_string()).collect()
    }

    fn heal(&self) -> Vec<String> {
        self.0.heal().iter().map(|s| s.to_string()).collect()
    }

    /// The number of the file at a path of a machine's disk, which steps of the disk take.
    fn file_number(&self, m: u32, path: &str) -> Option<u32> {
        self.0.file_number(m, path)
    }

    fn __eq__(&self, other: &PyWorld) -> bool {
        *self.0 == *other.0
    }

    fn save(&self, py: Python<'_>, path: PathBuf) -> PyResult<()> {
        self.has_a_copy()?;
        py.detach(|| self.0.save(&path)).map_err(wrong)
    }

    #[staticmethod]
    fn load(py: Python<'_>, path: PathBuf) -> PyResult<PyWorld> {
        py.detach(|| History::load(&path)).map(|h| PyWorld(h, Raised::default())).map_err(wrong)
    }

    fn can(&self) -> PyResult<Vec<String>> {
        Ok(self.0.can().map_err(stopped)?.iter().map(Step::to_string).collect())
    }

    fn step(&mut self, s: &str) -> PyResult<bool> {
        self.0.step(step(s)?).map_err(stopped)
    }

    /// What waits for a clock, the next first: the machine, in how many nanoseconds, what kind it is, the thread, and the same in words.
    fn pending(&self) -> PyResult<Vec<ToldPending>> {
        let shown = |p: Pending| {
            let who = if let Due::Thread(who) = p.due { Some(who) } else { None };
            (p.machine, self.0.nanoseconds(p.machine, p.cycles), p.due.name(), who, self.0.describe_pending(&p))
        };
        Ok(self.0.pending().map_err(stopped)?.into_iter().map(shown).collect())
    }

    /// The steps that take all clocks to the first of these.
    fn ticks_to_next(&self) -> PyResult<Vec<String>> {
        Ok(self.0.ticks_to_next().map_err(stopped)?.iter().map(Step::to_string).collect())
    }

    /// So much time goes by on one machine: its counter's cycles, of which each system has another number a second.
    fn tick(&mut self, m: u32, nanoseconds: u64) -> PyResult<bool> {
        self.has(m)?;
        let cycles = self.0.machines[m as usize].counter.cycles_of(nanoseconds);
        self.0.step(Step::Tick(m, cycles)).map_err(stopped)
    }

    fn describe(&self, s: &str) -> PyResult<String> {
        Ok(self.0.describe(step(s)?))
    }

    /// Why nothing goes on: one word for it, the threads of a deadlock, and the steps that are left.
    fn rest(&self) -> PyResult<(&'static str, Vec<Who>, Vec<String>)> {
        let rest = self.0.rest().map_err(stopped)?;
        let kind = rest.kind();
        let (threads, steps) = rest.parts();
        Ok((kind, threads, steps.iter().map(Step::to_string).collect()))
    }

    fn rest_shown(&self) -> PyResult<String> {
        self.0.rest_shown().map_err(stopped)
    }

    /// Of each thread of a JVM: its state as `Thread.State` names it, what it waits for, and the thread that has that.
    #[allow(clippy::type_complexity)]
    fn waits(&self) -> Vec<(Who, &'static str, Option<String>, Option<Who>)> {
        self.0.waits().into_iter().map(|w| (w.who, w.state.name(), w.on, w.owner)).collect()
    }

    /// The threads that nothing can wake, and what each waits for.
    fn leaked_threads(&self) -> Vec<(Who, String)> {
        self.0.leaked_threads()
    }

    /// Each monitor that is owned, contended or waited on: its process, the object, its owner, or the virtual thread that owns
    /// it, how often it was entered, who is blocked and who waits.
    #[allow(clippy::type_complexity)]
    fn monitors(&self) -> Vec<((u32, u32), String, Option<Who>, Option<String>, u32, Vec<Who>, Vec<Who>)> {
        let all = self.0.monitors().into_iter();
        all.map(|l| ((l.machine, l.process), l.object, l.owner, l.virtual_owner, l.entry_count, l.blocked, l.waiting))
            .collect()
    }

    /// Bytes used, the most that it was, the limit, and of each class the objects and bytes that were allocated.
    #[allow(clippy::type_complexity)]
    fn heap_usage(&self, of: (u32, u32)) -> PyResult<(u64, u64, Option<u64>, BTreeMap<String, (u64, u64)>)> {
        self.of(of)?;
        let h = self.0.heap_usage(of.0, of.1).ok_or_else(|| wrong(format!("process {}/{} has no JVM", of.0, of.1)))?;
        Ok((h.used, h.peak, h.limit, h.allocation_stats))
    }

    /// The wall clock says this time from now on, as RFC 3339 writes it.
    fn set_wall_clock(&mut self, m: u32, time: &str) -> PyResult<()> {
        self.has(m)?;
        let by = parse_time(time).map_err(wrong)? - self.0.clock(m).wall_clock;
        self.0.step(Step::Set(m, by)).map_err(stopped).map(|_| ())
    }

    /// Cycles, their frequency, cycles for a step, and both clocks in nanoseconds.
    fn clock(&self, m: u32) -> PyResult<(u64, u64, u64, i64, i64)> {
        self.has(m)?;
        let c = self.0.clock(m);
        Ok((c.cycles, c.hertz, c.cycles_per_step, c.monotonic, c.wall_clock))
    }

    fn disk_latency(&self, m: u32) -> PyResult<u64> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].disk_latency)
    }

    fn disk_bandwidth(&self, m: u32) -> PyResult<u64> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].disk_bandwidth)
    }

    fn threads(&self) -> Vec<Who> {
        self.0.threads()
    }

    fn is_gone(&self, who: Who) -> bool {
        self.0.is_gone(who)
    }

    fn can_go(&self, who: Who) -> PyResult<bool> {
        self.0.can_go(who).map_err(stopped)
    }

    fn thread_name(&self, who: Who) -> Option<String> {
        self.0.thread_name(who)
    }

    fn calls(&self, py: Python, who: Who) -> PyResult<Vec<Call>> {
        calls(py, self.0.calls(who))
    }

    /// The virtual threads that were started and haven't ended: the object, the name, the state, what it waits for, and its carrier.
    #[allow(clippy::type_complexity)]
    fn virtual_threads(&self, of: (u32, u32)) -> Vec<(i64, String, &'static str, Option<String>, Option<Who>)> {
        let all = self.0.virtual_threads(of).into_iter();
        all.map(|t| (t.object, t.name, t.state.name(), t.on, t.carrier)).collect()
    }

    fn virtual_thread_calls(&self, py: Python, of: (u32, u32), object: i64) -> PyResult<Vec<Call>> {
        calls(py, self.0.virtual_thread_calls(of, object))
    }

    fn statics(&self, py: Python, of: (u32, u32), class_name: &str) -> PyResult<Vec<(String, PyValue)>> {
        self.0.statics(of, class_name).into_iter().map(|(name, v)| Ok((name, to_python(py, v)?))).collect()
    }

    /// If a thread is about to throw: which exception, and whether its program catches it.
    fn throws(&self, who: Who) -> Option<(i64, bool)> {
        self.0.pending_exception(who)
    }

    /// The names of the classes that a JVM has loaded.
    fn class_names(&self, of: (u32, u32)) -> Vec<String> {
        self.0.class_names(of)
    }

    /// Where the objects of a class are, the oldest first and at the most so many.
    fn objects(&self, of: (u32, u32), class_name: &str, most: usize) -> Vec<u64> {
        self.0.objects_of(of, class_name, most)
    }

    /// The classes of this name in a machine's JDK, loaded or not.
    fn jdk_classes(&self, m: u32, name: &str) -> Vec<String> {
        self.0.jdk_classes_named(m, name)
    }

    /// Of each loaded class of this name: its whole name, its fields and its methods.
    fn members(&self, of: (u32, u32), name: &str) -> Vec<(String, Vec<String>, Vec<String>)> {
        self.0.members_named(of, name)
    }

    fn is_in(&self, who: Who, method: &str) -> bool {
        self.0.is_in(who, method)
    }

    /// Text, array, object or class, its class, and what is in it: of an array, the elements from one up to another. Then an
    /// array's length. None: there is nothing at this reference.
    #[pyo3(signature = (of, reference, start=0, end=0))]
    #[allow(clippy::type_complexity)]
    fn thing(
        &self,
        py: Python,
        of: (u32, u32),
        reference: i64,
        start: usize,
        end: usize,
    ) -> PyResult<Option<(&'static str, String, Py<PyAny>, usize)>> {
        Ok(match self.0.heap_object(of, reference, start..end) {
            None => None,
            Some(HeapObject::Text(t)) => Some(("text", "java.lang.String".into(), t.into_py_any(py)?, 0)),
            Some(HeapObject::Class(name)) => Some(("class", "java.lang.Class".into(), name.into_py_any(py)?, 0)),
            Some(HeapObject::Array(class, length, all)) => {
                let all: Vec<PyValue> = all.into_iter().map(|v| to_python(py, v)).collect::<PyResult<_>>()?;
                Some(("array", class, all.into_py_any(py)?, length))
            }
            Some(HeapObject::Object(class, all)) => {
                let one = |(name, v)| to_python(py, v).map(|v| (name, v));
                let all: Vec<(String, PyValue)> = all.into_iter().map(one).collect::<PyResult<_>>()?;
                Some(("object", class, all.into_py_any(py)?, 0))
            }
        })
    }

    /// What keeps the object at this address from being collected.
    fn gc_root_path(&self, of: (u32, u32), object: i64) -> Vec<String> {
        let process = self.0.machines.get(of.0 as usize).and_then(|m| m.processes.get(of.1 as usize));
        process.map_or(vec![], |p| p.gc_root_path(object))
    }

    /// What the next collection of a process clears: object and reference, each its number and where it is.
    fn would_go(&self, of: (u32, u32), soft: bool) -> Vec<((u32, i64), (u32, i64))> {
        let process = self.0.machines.get(of.0 as usize).and_then(|m| m.processes.get(of.1 as usize));
        let (Some(p), Some(j)) = (process, self.0.jvm(of.0, of.1)) else { return vec![] };
        let one = |n: u32| (n, j.place_of_object(n).unwrap_or(0));
        p.gc_candidates(soft).into_iter().map(|g| (one(g.object), one(g.reference))).collect()
    }

    /// The locals that hold what nothing reads any more: frame, local, the method, and where the object is.
    fn idle(&self, who: Who) -> Vec<(u32, u32, String, i64, Option<&'static str>)> {
        let process = self.0.machines.get(who.0 as usize).and_then(|m| m.processes.get(who.1 as usize));
        let (Some(p), Some(j)) = (process, self.0.jvm(who.0, who.1)) else { return vec![] };
        let clearable = |i: determino::jvm::collect::DeadLocal| {
            let at = j.place_of_object(i.object).unwrap_or(0);
            (i.frame, i.local, j.name_of(i.method).unwrap_or_default(), at, i.safepoint.map(|s| s.name()))
        };
        p.idle(who.2).into_iter().map(clearable).collect()
    }

    fn static_field(&self, py: Python, of: (u32, u32), name: &str) -> PyResult<Option<PyValue>> {
        self.0.static_field(of, name).map(|v| to_python(py, v)).transpose()
    }

    /// Of a static field, or of an object's field or element: its name, whether it is volatile, what is in memory, and of each
    /// thread what it may load and what is on its way.
    #[pyo3(signature = (of, name, object=0))]
    fn views(&self, py: Python, of: (u32, u32), name: &str, object: i64) -> PyResult<Option<ToldViews>> {
        let at = if object == 0 { self.0.address_of_static(of, name) } else { self.0.address_in(of, object, name) };
        at.and_then(|at| self.0.views(of, at)).map(|v| told_views(py, v)).transpose()
    }

    /// The same of all that the threads of a process may see differently now.
    #[pyo3(signature = (of, limit, include_jdk))]
    fn pending_views(
        &self,
        py: Python,
        of: (u32, u32),
        limit: Option<usize>,
        include_jdk: bool,
    ) -> PyResult<Vec<ToldViews>> {
        self.0
            .pending_views(of, limit.unwrap_or(usize::MAX), include_jdk)
            .into_iter()
            .map(|v| told_views(py, v))
            .collect()
    }

    /// The bytes from an address of a process on, and its architecture and memory model.
    fn read_memory(&self, of: (u32, u32), address: u64, count: u64) -> PyResult<Cow<'_, [u8]>> {
        Ok(Cow::Owned(self.of(of)?.memory.some_bytes(address, count).map_err(wrong)?))
    }

    fn architecture(&self, of: (u32, u32)) -> PyResult<(String, &'static str)> {
        let process = self.of(of)?;
        Ok((process.architecture(), process.memory.model()))
    }

    /// The fields and elements that refer to an object, by their names.
    fn references_to(&self, of: (u32, u32), object: i64, most: usize) -> Vec<String> {
        self.0.named_references_to(of, object, most)
    }

    /// Puts a value into a static field, or into a part of an object: its kind, and itself.
    fn change(&mut self, of: (u32, u32), name: &str, object: i64, kind: &str, v: Bound<PyAny>) -> PyResult<()> {
        let at = if object == 0 { self.0.address_of_static(of, name) } else { self.0.address_in(of, object, name) };
        let at = at.ok_or_else(|| PyValueError::new_err(format!("nothing is there: {name}")))?;
        let v = from_python(kind, v)?;
        self.0.change(of, at, v).map_err(PyValueError::new_err)
    }

    /// The same with a local.
    fn change_local(&mut self, who: Who, call: usize, name: &str, kind: &str, v: Bound<PyAny>) -> PyResult<()> {
        let v = from_python(kind, v)?;
        self.0.change_local(who, call, name, v).map_err(PyValueError::new_err)
    }

    /// The thread returns from its method now, with this value if there is a kind.
    fn force_return(&mut self, who: Who, kind: Option<&str>, v: Bound<PyAny>) -> PyResult<()> {
        let v = kind.map(|kind| from_python(kind, v)).transpose()?;
        self.0.force_return(who, v).map_err(PyValueError::new_err)
    }

    /// The thread makes the call that it is at the beginning of twice.
    fn repeat_call(&mut self, who: Who) -> PyResult<()> {
        self.0.repeat_call(who).map_err(PyValueError::new_err)
    }

    /// A new thread, which this returns, makes the call that this one is at the beginning of.
    fn detach_call(&mut self, who: Who, kind: Option<&str>, v: Bound<PyAny>) -> PyResult<Who> {
        let v = kind.map(|kind| from_python(kind, v)).transpose()?;
        self.0.detach_call(who, v).map_err(PyValueError::new_err)
    }

    /// From now on the script plays the native methods of a library of this name.
    fn plays_library(&mut self, of: (u32, u32), name: &str) -> PyResult<()> {
        self.0.plays_library(of, name).map_err(PyValueError::new_err)
    }

    /// What a thread asks the script for: to do a `method` or a `function`, or whether there is a `symbol`; the library of the
    /// last two; the class, name and descriptor, the object or 0, and the arguments. Last, if it has called Java and that is
    /// over: whether that threw, and what it returned or threw.
    #[allow(clippy::type_complexity)]
    fn native_call(
        &self,
        py: Python,
        who: Who,
    ) -> PyResult<Option<((&'static str, String, String, String, String, i64, Vec<PyValue>), Option<(bool, PyValue)>)>>
    {
        let Some(c) = self.0.native_call(who) else { return Ok(None) };
        let of = |a: Argument| match a {
            Argument::Value(v) => to_python(py, v),
            Argument::Struct(b) => Ok(("bytes", PyBytes::new(py, &b).into_any().unbind())),
        };
        let arguments = c.arguments.into_iter().map(of).collect::<PyResult<_>>()?;
        let (kind, library) = match c.asked {
            Asked::Method => ("method", String::new()),
            Asked::Function { library } => ("function", library),
            Asked::Symbol { library } => ("symbol", library),
        };
        let back = match c.back {
            None => None,
            Some(Back::Returned(a)) => Some((false, of(a)?)),
            Some(Back::Threw(e)) => Some((true, to_python(py, Value::Reference(e))?)),
        };
        Ok(Some(((kind, library, c.class, c.method, c.descriptor, c.on, arguments), back)))
    }

    /// The native code calls Java: a method by its name, or an upcall stub by its address.
    fn native_calls_java(
        &mut self,
        who: Who,
        method: Option<&str>,
        stub: u64,
        arguments: Vec<(String, Bound<PyAny>)>,
    ) -> PyResult<()> {
        let arguments = arguments.into_iter().map(|(kind, v)| from_python(&kind, v)).collect::<PyResult<_>>()?;
        match method {
            Some(m) => self.0.native_calls_method(who, m, arguments),
            None => self.0.native_calls_stub(who, stub, arguments),
        }
        .map_err(PyValueError::new_err)
    }

    fn native_rethrows(&mut self, who: Who, exception: i64) -> PyResult<()> {
        self.0.native_rethrows(who, exception).map_err(stopped)
    }

    /// Whether a library has the function that a thread looks for; None: the C library's own.
    fn native_has(&mut self, who: Who, has: Option<bool>) -> PyResult<()> {
        self.0.native_has(who, has).map_err(stopped)
    }

    fn native_sets_errno(&mut self, who: Who, errno: i32) -> PyResult<bool> {
        self.0.native_sets_errno(who, errno).map_err(stopped)
    }

    fn native_returns(&mut self, who: Who, kind: &str, v: Bound<PyAny>) -> PyResult<()> {
        self.0.native_returns(who, from_python(kind, v)?).map_err(PyValueError::new_err)
    }

    fn native_throws(&mut self, who: Who, class_name: &str, message: Option<String>) -> PyResult<()> {
        self.0.native_throws(who, class_name, message).map_err(stopped)
    }

    fn native_loads<'p>(&mut self, py: Python<'p>, who: Who, at: u64, count: u32) -> PyResult<Bound<'p, PyBytes>> {
        Ok(PyBytes::new(py, &self.0.native_loads(who, at, count).map_err(stopped)?))
    }

    fn native_stores(&mut self, who: Who, at: u64, bytes: Vec<u8>) -> PyResult<()> {
        self.0.native_stores(who, at, bytes).map_err(stopped)
    }

    fn native_allocates(&mut self, who: Who, size: u64) -> PyResult<i64> {
        self.0.native_allocates(who, size).map_err(stopped)
    }

    fn native_frees(&mut self, who: Who, at: u64) -> PyResult<()> {
        self.0.native_frees(who, at).map_err(stopped)
    }

    /// Where the first element of an array is, how many bytes each has, and how many there are.
    fn array(&self, of: (u32, u32), reference: i64) -> Option<(u64, u8, u32)> {
        self.0.jvm(of.0, of.1)?.array_at(reference)
    }

    /// Evaluates an expression of Java's in a thread's call; `names` has more that it can use. What methods did for it stays. Also
    /// whether the value is an object that is new or that they changed.
    fn evaluate(
        &mut self,
        py: Python,
        who: Who,
        call: usize,
        text: &str,
        names: Vec<(String, String, Bound<PyAny>)>,
    ) -> PyResult<(PyValue, bool)> {
        let names = names.into_iter().map(|(name, kind, v)| {
            let named = match &*kind {
                "slot" => v.extract().map(|(n, descriptor)| Named::Slot(n, descriptor))?,
                _ => Named::Value(from_python(&kind, v)?),
            };
            Ok((name, named))
        });
        let names = names.collect::<PyResult<Vec<_>>>()?;
        let found = py.detach(|| self.0.evaluate(who, call, text, &names)).map_err(PyValueError::new_err)?;
        Ok((to_python(py, found.value)?, found.is_new))
    }

    /// How many stores of the thread aren't in memory yet.
    fn waiting(&self, who: Who) -> usize {
        self.0.pending_store_count(who)
    }

    fn is_at(&self, who: Who, points: Vec<Vec<String>>) -> PyResult<Option<usize>> {
        let points = points.into_iter().map(point).collect::<PyResult<Vec<_>>>()?;
        self.0.is_at(who, &points).map_err(stopped)
    }

    fn policy(&self) -> String {
        self.0.policy().to_string()
    }

    fn set_policy(&mut self, words: &str) -> PyResult<()> {
        self.0.set_policy(words.parse().map_err(PyValueError::new_err)?);
        Ok(())
    }

    /// Why it ended ("reached", "idle", "blocked" or "limit"), which thread and which point, and how many steps it was; then the steps
    /// by the thread in whose turn they were done, and the seconds that the clock of the machine went on that went furthest;
    /// and of a run that came to no point why, as far as it shows ([`World::diagnostics`]). `fails`: the calls that change
    /// files are told of too, and the one of this number fails so; none has the number 0.
    #[allow(clippy::too_many_arguments, clippy::type_complexity)]
    fn run(
        &mut self,
        py: Python,
        hold: Vec<Who>,
        hold_named: Vec<String>,
        only: Vec<Who>,
        points: Vec<(Vec<Who>, Vec<String>)>,
        policy: Option<String>,
        most: Option<u64>,
        time: Option<f64>,
        since: Vec<u64>,
        drift: Vec<i64>,
        uses_up_time: bool,
        arrives: bool,
        disk: bool,
        past: Vec<Who>,
        profile: Option<Bound<PyProfile>>,
        fails: Option<(u64, String)>,
    ) -> PyResult<(&'static str, Option<Who>, Option<usize>, u64, Vec<(Who, u64)>, f64, Vec<String>, Vec<ToldCall>)>
    {
        let points = points.into_iter().map(|(who, p)| Ok((who, point(p)?))).collect::<PyResult<_>>()?;
        let time = time.map_or(u64::MAX, |seconds| (seconds * 1e9) as u64);
        let run = Run {
            hold,
            hold_named,
            only,
            points,
            policy: self.0.chosen_policy(policy.as_deref()).map_err(PyValueError::new_err)?,
            most: most.unwrap_or(u64::MAX),
            time,
            since,
            drift,
            uses_up_time,
            arrives,
            disk,
            past,
            ends_blocked: true,
            calls: fails.is_some(),
            fails: fails.map(|(n, how)| how.parse().map(|how| (n, how)).map_err(|e: String| wrong(e))).transpose()?,
            asked: vec![],
        };
        let asks = Some(self.asks_python());
        let world = &mut self.0;
        let mut profile = profile.as_ref().map(|p| p.borrow_mut());
        let profile = profile.as_mut().map(|p| &mut p.0);
        let mut told = Told::default();
        if !world.is_live() {
            world.set_stop_check(asks);
        }
        let did = py.detach(|| world.run_told(&run, profile, &mut told));
        if !world.is_live() {
            world.set_stop_check(None);
        }
        let (ended, n) = did.map_err(stopped)?;
        let seconds = told.nanoseconds.iter().max().map_or(0.0, |n| *n as f64 / 1e9);
        let (reason, who, point) = match ended {
            Ended::At(who, i) => ("reached", Some(who), Some(i)),
            Ended::Rests => ("idle", None, None),
            Ended::Blocked => ("blocked", None, None),
            Ended::Long => ("limit", None, None),
            Ended::Time => ("time", None, None),
            Ended::Scripted(who) => ("scripted", Some(who), None),
            Ended::Native(who) => ("native call", Some(who), None),
            Ended::Interrupted => match self.1.lock().expect("nobody panics with it").take() {
                Some(e) => return Err(e),
                None => ("limit", None, None),
            },
        };
        let mut diagnostics =
            if matches!(reason, "idle" | "blocked" | "limit") { self.0.diagnostics(&run) } else { vec![] };
        if ended == Ended::Long {
            diagnostics.extend(self.0.spinning(&run, &told));
        }
        let calls = told.calls.into_iter().map(told_call).collect();
        Ok((reason, who, point, n, told.threads, seconds, diagnostics, calls))
    }

    /// The call that a thread stands before, if it changes files.
    fn file_syscall(&self, who: Who) -> PyResult<Option<ToldCall>> {
        Ok(self.0.file_syscall(who).map_err(stopped)?.map(told_call))
    }

    /// The thread alone until it stands before a call ("stack"), a new object ("heap"), a thread's start ("start") or
    /// a "system call" that the step `fail` can let fail.
    fn until_it_can_fail(&mut self, who: Who, what: &str) -> PyResult<bool> {
        let what: Fails = what.parse().map_err(|e: String| wrong(&e))?;
        Ok(self.0.run_until_failable(who, what).map_err(stopped)?.0)
    }

    /// The errors that the system call a thread stands before can well have, the likeliest first.
    fn possible_errors(&self, who: Who) -> PyResult<Vec<&'static str>> {
        self.0.possible_errors(who).map_err(stopped)
    }

    /// The methods of this name: their numbers and whole names.
    fn methods(&self, of: (u32, u32), name: &str) -> Vec<(u32, String)> {
        self.0.methods_named(of, name)
    }

    /// What the thread would touch if it went on alone from here to one of the points, in a copy of the world: which
    /// point it reached, the steps, and of each value or monitor the address, the name, how often it was loaded,
    /// stored and used as a monitor, and where first.
    #[allow(clippy::type_complexity)]
    fn touches(
        &self,
        py: Python,
        who: Who,
        points: Vec<Vec<String>>,
        most: u64,
    ) -> PyResult<(Option<usize>, u64, Vec<(u64, String, u64, u64, u64, String)>)> {
        let points = points.into_iter().map(point).collect::<PyResult<Vec<_>>>()?;
        let mut world = self.0.clone();
        let (reached, n, all) = py.detach(|| world.run_touching(who, &points, most)).map_err(stopped)?;
        let shown = |t: determino::drive::Touch| {
            let first = world.touch_shown((who.0, who.1), &t).unwrap_or_default();
            (t.at, t.name, t.loads, t.stores, t.monitor, first)
        };
        Ok((reached, n, all.into_iter().map(shown).collect()))
    }

    /// The thread alone until it stands where a loop of its method begins again: the method and the place.
    fn until_a_loop(&mut self, who: Who) -> PyResult<Option<(u32, u32)>> {
        self.0.run_until_loop(who).map_err(stopped)
    }

    /// The numbers of all code that this method becomes with these choices free, the others as usual.
    fn compiles(
        &self,
        py: Python,
        of: (u32, u32),
        method: u32,
        at: u32,
        free: Vec<String>,
        most: usize,
    ) -> PyResult<Vec<u64>> {
        let free = |c: &Choice| free.iter().any(|f| c.about.to_string() == *f);
        py.detach(|| self.0.compile_variants(of, method, at, free, most)).map_err(stopped)
    }

    /// The number that takes these ways: `way` is asked at each choice with what it is about, of how many, and at what.
    fn number_for(&self, of: (u32, u32), method: u32, at: u32, way: Bound<PyAny>) -> PyResult<u64> {
        let mut failed = None;
        let ask = |c: &Choice| {
            let way = way.call1((c.about.to_string(), c.of, &c.what)).and_then(|w| w.extract());
            way.unwrap_or_else(|e| {
                failed.get_or_insert(e);
                0
            })
        };
        let number = self.0.number_for(of, method, at, ask).map_err(stopped);
        failed.map_or(number, Err)
    }

    fn intrinsics(&self, of: (u32, u32)) -> Vec<(&str, &str)> {
        self.0.jvm(of.0, of.1).map(|j| j.intrinsics()).unwrap_or_default()
    }

    fn in_order(&self, of: (u32, u32)) -> bool {
        self.0.is_in_order(of.0, of.1)
    }

    /// A method's instructions, and those of all that was compiled of it.
    /// Each instruction: its number in the class file, in the engine's own code, its line, and its text.
    #[allow(clippy::type_complexity)]
    fn disassemble(&self, of: (u32, u32), method: u32) -> PyResult<Vec<(u16, u32, Option<u16>, String)>> {
        let name = self.0.jvm(of.0, of.1).and_then(|j| j.name_of(method)).ok_or_else(|| wrong("no such method"))?;
        let all = self.0.disassemble(of.0, of.1, &name).map_err(stopped)?;
        Ok(all.into_iter().map(|i| (i.bytecode_index, i.code_index, i.line, i.text)).collect())
    }

    fn code(&self, of: (u32, u32), method: u32) -> PyResult<String> {
        let name = self.0.jvm(of.0, of.1).and_then(|j| j.name_of(method)).ok_or_else(|| wrong("no such method"))?;
        self.0.code(of.0, of.1, &name).map_err(stopped)
    }

    /// What is compiled of a method now: from which instruction, with which number, whether it was thrown away, and each choice:
    /// what it is about, which was taken, of how many, and at what.
    #[allow(clippy::type_complexity)]
    fn compiled(&self, of: (u32, u32), method: u32) -> Vec<(u32, u64, bool, Vec<(String, u32, u32, String)>)> {
        let choice = |c: &Choice| (c.about.to_string(), c.taken, c.of, c.what.clone());
        let compiled = |c: &Compiled| (c.entry, c.number, c.gone, c.choices.iter().map(choice).collect());
        self.0.jvm(of.0, of.1).map(|j| j.compiled_of(method).map(|c| compiled(c.1)).collect()).unwrap_or_default()
    }

    /// What the last of them has no code for: the method, the instruction as [`World::disassemble`] gives it, and why.
    #[allow(clippy::type_complexity)]
    fn uncompiled(
        &self,
        of: (u32, u32),
        method: u32,
        entry: u32,
    ) -> Vec<(String, (u16, u32, Option<u16>, String), String)> {
        let all = self.0.uncompiled(of, method, entry).into_iter();
        all.map(|u| {
            let i = u.instruction;
            (u.method, (i.bytecode_index, i.code_index, i.line, i.text), u.reason)
        })
        .collect()
    }

    fn look(&self, component: &str, m: u32) -> PyResult<String> {
        self.has(m)?;
        self.0.look(component, m).ok_or_else(|| wrong(format!("no {component} on machine {m}")))
    }

    /// What is at a path of the world's own state, so many levels deep, as JSON.
    fn state(&self, path: &str, depth: usize, most: usize) -> PyResult<String> {
        self.0.state_with(path, depth, most).map(|v| v.to_string()).map_err(wrong)
    }

    fn console(&self, m: u32) -> PyResult<String> {
        self.has(m)?;
        Ok(self.0.console(m))
    }

    fn screen(&self, m: u32) -> PyResult<Option<Vec<String>>> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].screen().map(|s| s.lines()))
    }

    fn cursor(&self, m: u32) -> PyResult<Option<(usize, usize)>> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].screen().map(|s| s.cursor()))
    }

    fn set_terminal(&mut self, m: u32, columns: u16, rows: u16) -> PyResult<()> {
        self.has(m)?;
        self.0.machines[m as usize].set_terminal(columns, rows).map_err(wrong)
    }

    fn types(&mut self, m: u32, text: &str) -> PyResult<()> {
        self.has(m)?;
        self.0.type_text(m, text);
        Ok(())
    }

    /// How a process ended; None: it runs.
    fn status(&self, of: (u32, u32)) -> PyResult<Option<i32>> {
        Ok(self.of(of)?.ended)
    }

    /// The blocks outside the heap that aren't freed.
    fn native_blocks(&self, of: (u32, u32)) -> PyResult<Vec<ToldBlock>> {
        Ok(self.of(of)?.native_blocks().into_iter().map(told_block).collect())
    }

    /// What was wrong of what was done with such memory.
    fn native_errors(&self, of: (u32, u32)) -> PyResult<Vec<ToldError>> {
        let told = |e: ErrorShown| {
            let text = e.to_string();
            let by = (e.by.thread, e.by.calls);
            (e.fault, e.does, e.at, e.size, by, e.block.map(told_block), e.count, text)
        };
        Ok(self.of(of)?.native_errors().into_iter().map(told).collect())
    }

    fn output(&self, of: (u32, u32)) -> PyResult<String> {
        Ok(String::from_utf8_lossy(&self.of(of)?.output).into_owned())
    }

    fn processes(&self, m: u32) -> PyResult<usize> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].processes.len())
    }

    /// The names of the files that aren't the JDK's.
    fn files(&self, m: u32) -> PyResult<Vec<String>> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].disk.all().into_iter().map(|f| f.0).collect())
    }

    fn after_power_cuts<'p>(
        &self,
        py: Python<'p>,
        m: u32,
        under: &str,
        most: Option<usize>,
    ) -> PyResult<Option<Vec<Files<'p>>>> {
        self.has(m)?;
        let disk = &self.0.machines[m as usize].disk;
        let all = most.map_or_else(
            || Some(disk.after_representative_power_cuts(under)),
            |most| disk.after_power_cuts(under, most),
        );
        let known = |c: Contents| c.into_iter().map(|(path, b)| (path, b.map(|b| PyBytes::new(py, &b)))).collect();
        Ok(all.map(|all| all.into_iter().map(known).collect()))
    }

    fn file<'p>(&self, py: Python<'p>, m: u32, path: &str) -> PyResult<Option<Bound<'p, PyBytes>>> {
        self.has(m)?;
        let disk = &self.0.machines[m as usize].disk;
        let bytes = disk.find(path).ok().and_then(|p| disk.bytes(&p).ok().map(|b| PyBytes::new(py, b)));
        Ok(bytes)
    }

    fn put(&mut self, m: u32, path: &str, bytes: Option<Vec<u8>>) -> PyResult<()> {
        self.has(m)?;
        self.0.machines[m as usize].put_file(path, bytes).map_err(|e| wrong(format!("{path}: {e:?}")))
    }

    fn replace(&mut self, m: u32, directory: &str, files: BTreeMap<String, Option<Vec<u8>>>) -> PyResult<()> {
        self.has(m)?;
        self.0.machines[m as usize].replace_files(directory, files).map_err(|e| wrong(format!("{directory}: {e:?}")))
    }
}

#[pyclass(name = "Profile", module = "determino._determino")]
struct PyProfile(Profile);

#[pymethods]
impl PyProfile {
    #[new]
    fn new(every: u64) -> PyProfile {
        PyProfile(Profile::new(every))
    }

    /// The thread, the kind, the calls, outermost first, and how many steps.
    fn steps(&self) -> Vec<(String, &'static str, Vec<String>, u64)> {
        self.0.steps().into_iter().map(|s| (s.thread, s.kind, s.calls, s.steps)).collect()
    }
}

/// Where a debugger is waited for that speaks Java's own protocol.
#[pyclass(name = "Listener")]
struct PyListener {
    open: Mutex<Option<Open>>,
    #[pyo3(get)]
    port: u16,
}

#[pymethods]
impl PyListener {
    #[new]
    fn new(port: u16) -> PyResult<PyListener> {
        let listener = TransportConfig::of(&format!("transport=dt_socket,server=y,address={port}"))
            .map_err(PyValueError::new_err)?;
        let open = listener.open().map_err(PyValueError::new_err)?;
        let port = open.port;
        Ok(PyListener { open: Mutex::new(Some(open)), port })
    }

    /// The program goes on under the debugger to its end: its exit status. The world itself stays as it is.
    fn runs(&self, py: Python, world: &PyWorld, typed: bool) -> PyResult<i32> {
        let open = self.open.lock().expect("nobody panics with it").take();
        let open = open.ok_or(PyValueError::new_err("a debugger was here already"))?;
        let world = world.0.world().clone();
        py.detach(|| open.serve(world, typed)).map_err(PyValueError::new_err)
    }
}

/// A point as a person writes it, in the words that points have here.
#[pyfunction]
fn point_words(text: &str) -> PyResult<Vec<String>> {
    Point::words_of(text).map_err(wrong)
}

/// The other way round: what `point_words` reads as these words.
#[pyfunction]
fn point_text(words: Vec<String>) -> PyResult<String> {
    point(words).map(|p| p.to_string())
}

/// A run's policy from its words, `(name, value)`, and its priorities, as text.
#[pyfunction]
fn policy(words: Vec<(String, String)>, priorities: Vec<(String, i32)>) -> PyResult<String> {
    let mut policy = Policy::default();
    words.iter().try_for_each(|(name, value)| policy.set(name, value)).map_err(PyValueError::new_err)?;
    policy.priorities.extend(priorities);
    Ok(policy.to_string())
}

/// Of a class file: its name, the source file's, and the source's lines that have code.
#[pyfunction]
fn lines_of(bytes: &[u8]) -> PyResult<(String, Option<String>, BTreeSet<u16>)> {
    let file = ClassFile::read(bytes).map_err(stopped)?;
    let lines = file.methods.iter().flat_map(|m| &m.code).flat_map(|c| &c.lines).map(|l| l.1).collect();
    Ok((file.name.to_string(), file.source, lines))
}

/// Of a class file: each method that has code and lines, by its name, with the line of its first instruction.
#[pyfunction]
fn first_lines_of(bytes: &[u8]) -> PyResult<Vec<(String, u16)>> {
    let file = ClassFile::read(bytes).map_err(stopped)?;
    let first = |m: &determino::jvm::classfile::Member| {
        let line = m.code.as_ref()?.lines.iter().min_by_key(|l| l.0)?.1;
        Some((m.name.clone(), line))
    };
    Ok(file.methods.iter().filter_map(first).collect())
}

/// Of a class file: its name, the name of the class above it, its fields and its methods.
#[pyfunction]
fn members_of(bytes: &[u8]) -> PyResult<(String, String, Vec<String>, Vec<String>)> {
    let file = ClassFile::read(bytes).map_err(stopped)?;
    let names = |all: &[determino::jvm::classfile::Member]| all.iter().map(|m| m.name.clone()).collect();
    Ok((file.name.to_string(), file.super_name.to_string(), names(&file.fields), names(&file.methods)))
}

/// The Eclipse compiler for Java, as its jar: expressions are compiled with it from now on.
#[pyfunction]
fn use_expression_compiler(jar: Vec<u8>) {
    determino::drive::expressions::use_expression_compiler(jar);
}

/// A history that is done again in parts.
#[pyclass(name = "Analysis", module = "determino")]
struct PyAnalysis(Mutex<Analysis>);

#[pymethods]
impl PyAnalysis {
    /// About so many more steps: true, once all are done.
    fn advance(&self, py: Python<'_>, steps: u64) -> PyResult<bool> {
        py.detach(|| self.lock().advance(steps)).map_err(stopped)
    }

    /// How many are done, and how many there are.
    fn progress(&self) -> (u64, u64) {
        let a = self.lock();
        (a.steps(), a.total_steps())
    }

    /// The world as far as it is, without a history: it has what was noted.
    fn world(&self) -> PyWorld {
        PyWorld(self.lock().result(), Raised::default())
    }
}

impl PyAnalysis {
    fn lock(&self) -> std::sync::MutexGuard<'_, Analysis> {
        self.0.lock().unwrap_or_else(|e| e.into_inner())
    }
}

#[pymodule]
fn _determino(m: &Bound<PyModule>) -> PyResult<()> {
    m.add_class::<PyWorld>()?;
    m.add_class::<PyAnalysis>()?;
    m.add_class::<PyProfile>()?;
    m.add_class::<PyListener>()?;
    m.add_function(wrap_pyfunction!(policy, m)?)?;
    m.add_function(wrap_pyfunction!(lines_of, m)?)?;
    m.add_function(wrap_pyfunction!(point_words, m)?)?;
    m.add_function(wrap_pyfunction!(point_text, m)?)?;
    m.add_function(wrap_pyfunction!(members_of, m)?)?;
    m.add_function(wrap_pyfunction!(first_lines_of, m)?)?;
    m.add_function(wrap_pyfunction!(use_expression_compiler, m)?)?;
    m.add("COMPILE_CHOICES", About::NAMED.map(|a| a.0))?;
    m.add("COMPONENTS", determino::drive::COMPONENTS.to_vec())?;
    Ok(())
}
