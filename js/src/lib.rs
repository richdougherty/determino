//! The world for JavaScript, as thin as can be: plain objects in and out. What is pleasant to use is in `determino.js`.

mod values;

use determino::compiler::graph::{About, Choice};
use determino::disk::PageState;
use determino::drive::history::file::Line;
use determino::drive::history::History;
use determino::drive::world_file::WorldFile;
use determino::drive::{
    empty_machine, java_machine_of, started, Access, Due, Ended, HeapObject, Java, Pending, Point, Race, Run, Settings,
    StepScope, Told, Value, Wanted, Who,
};
use determino::guest::scripted;
use determino::jvm::classfile::ClassFile;
use determino::jvm::image::{Image, Jdk as _};
use determino::memory::Memory;
use determino::net::sockets::State;
use determino::os::clock::parse_time;
use determino::os::native_memory::{BlockShown, SiteShown};
use determino::os::Process;
use determino::world::{Step, World as Machines};
use js_sys::{Array, Uint8Array};
use values::*;
use wasm_bindgen::prelude::*;

#[wasm_bindgen]
extern "C" {
    #[wasm_bindgen(js_namespace = console, js_name = error)]
    fn console_error(s: &str);
}

/// A fault of determino's own ends the module; this says which it was.
#[wasm_bindgen(start)]
fn begins() {
    std::panic::set_hook(Box::new(|p| console_error(&format!("determino: {p}"))));
}

/// The version of determino.
/// The Eclipse compiler for Java, as its jar: expressions are compiled with it from now on.
#[wasm_bindgen(js_name = useExpressionCompiler)]
pub fn use_expression_compiler(jar: Vec<u8>) {
    determino::drive::expressions::use_expression_compiler(jar);
}

#[wasm_bindgen]
pub fn version() -> String {
    env!("CARGO_PKG_VERSION").into()
}

/// Of a class file: its name, its source file's name, the lines that have code, its own fields, and whether it has a `main`.
#[wasm_bindgen(js_name = classFile)]
pub fn class_file(bytes: &[u8]) -> Result<JsValue> {
    let file = ClassFile::read(bytes).map_err(stopped)?;
    let mut lines: Vec<u16> = file.methods.iter().flat_map(|m| &m.code).flat_map(|c| &c.lines).map(|l| l.1).collect();
    lines.sort_unstable();
    lines.dedup();
    let has_main = file.methods.iter().any(|m| m.name == "main" && m.code.is_some());
    Ok(object([
        ("name", file.name.to_string().replace('/', ".").into()),
        ("source", file.source.clone().into()),
        ("lines", list(lines)),
        ("fields", list(file.fields.iter().map(|f| f.name.to_string()))),
        ("hasMain", has_main.into()),
    ]))
}

/// The class files of a JDK, which all worlds share.
#[wasm_bindgen]
pub struct Jdk(Image);

/// Calls as plain objects, the innermost first.
fn site(s: &SiteShown) -> JsValue {
    object([("thread", (&s.thread).into()), ("calls", list(&s.calls))])
}

fn block(b: &BlockShown) -> JsValue {
    object([
        ("address", whole(b.at as i64)),
        ("size", whole(b.size as i64)),
        ("isMapped", b.mapped.into()),
        ("allocated", site(&b.allocated)),
        ("freed", b.freed.as_ref().map_or(JsValue::NULL, site)),
    ])
}

fn calls(all: Vec<determino::drive::Call>) -> JsValue {
    list(all.into_iter().map(|c| {
        let locals = c.names.iter().zip(c.values).map(|((name, _), v)| {
            let v = value(v);
            js_sys::Reflect::set(&v, &"name".into(), &name.into()).expect("a plain object");
            v
        });
        object([
            ("class", c.class.into()),
            ("method", c.method.into()),
            ("descriptor", c.descriptor.into()),
            ("line", c.line.into()),
            ("bytecode", c.bytecode.into()),
            ("source", c.source.into()),
            ("instruction", c.instruction.into()),
            ("locals", list(locals)),
            ("operands", list(c.operands.into_iter().map(whole))),
        ])
    }))
}

#[wasm_bindgen]
impl Jdk {
    /// `home` names it, as a path would. `files` are those of the JDK's directory by their paths: `lib/modules`, and as many
    /// of `release`, `conf/` and `lib/` as programs are to find.
    #[wasm_bindgen(constructor)]
    pub fn new(home: &str, files: JsValue) -> Result<Jdk> {
        let mut all = values::files(&object([("files", files)]), "files")?;
        let modules = all.remove("lib/modules").ok_or_else(|| wrong("a JDK's files include lib/modules"))?;
        Image::of_files(home, modules, &all).map(Jdk).map_err(wrong)
    }

    /// Its whole version, as [21, 0, 13, 1].
    #[wasm_bindgen(getter)]
    pub fn version(&self) -> JsValue {
        list(self.0.release())
    }

    /// One of its files, by its path: a class by its own, `java/lang/String.class`.
    pub fn file(&self, path: &str) -> Option<Uint8Array> {
        self.0.file(path).map(Uint8Array::from)
    }
}

#[wasm_bindgen]
pub struct World(History);

impl World {
    fn has(&self, m: u32) -> Result<()> {
        ((m as usize) < self.0.machines.len()).then_some(()).ok_or_else(|| wrong(format!("there is no machine {m}")))
    }

    fn of(&self, m: u32, p: u32) -> Result<&Process> {
        self.has(m)?;
        let found = self.0.machines[m as usize].processes.get(p as usize);
        found.ok_or_else(|| wrong(format!("there is no process {p} on machine {m}")))
    }

    fn origin_of(&mut self, asks: impl Fn(&Machines) -> Option<determino::drive::By>) -> Result<JsValue> {
        let again = if self.0.is_kept() { Some(self.0.observed().map_err(stopped)?) } else { None };
        let w = again.as_ref().unwrap_or(self.0.world());
        Ok(asks(w).map_or(JsValue::NULL, |by| {
            let thread = by.origin().map_or(JsValue::NULL, |o| id(o.who));
            object([("thread", thread), ("step", whole(by.step() as i64)), ("shown", w.by_shown(by).into())])
        }))
    }

    fn place(&self, of: (u32, u32), name: &str, object: Option<f64>) -> Option<u64> {
        match object {
            Some(at) if at != 0.0 => self.0.address_in(of, at as i64, name),
            _ => self.0.address_of_static(of, name),
        }
    }
}

fn step(s: &str) -> Result<Step> {
    s.parse().map_err(|e: String| wrong(e))
}

fn point(s: &str) -> Result<Point> {
    Point::read(s).map_err(wrong)
}

fn settings(of: &JsValue) -> Result<Settings> {
    let whole = |name| number(of, name).map(|n| n.map(|n| n as u64));
    let quirks = fields(of, "quirks").into_iter().map(|(name, on)| (name, on.is_truthy())).collect();
    Ok(Settings {
        jvm: text(of, "jvm")?,
        pace: whole("pace")?,
        start_time: text(of, "startTime")?.map(|t| parse_time(&t)).transpose().map_err(wrong)?,
        seed: whole("seed")?,
        stack: whole("stack")?.unwrap_or(0) as u32,
        heap: whole("heap")?.unwrap_or(0),
        collects: truth(of, "gc")?,
        disk: text(of, "disk")?,
        bits: whole("bits")?.map(|n| n as u32),
        ipv6: truth(of, "ipv6")?.unwrap_or(false),
        processors: whole("processors")?.map(|n| n as u32),
        user: whole("user")?.map(|n| n as u32),
        working_directory: text(of, "workingDirectory")?,
        options: texts(of, "options")?,
        arguments: texts(of, "arguments")?,
        environment: environment(of).unwrap_or_default(),
        quirks,
    })
}

/// `NAME=value` each.
fn environment(of: &JsValue) -> Option<Vec<String>> {
    option(of, "environment")?;
    let one = |(name, v): (String, JsValue)| format!("{name}={}", v.as_string().unwrap_or_default());
    Some(fields(of, "environment").into_iter().map(one).collect())
}

#[wasm_bindgen]
impl World {
    #[wasm_bindgen(constructor)]
    #[allow(clippy::new_without_default)]
    pub fn new() -> World {
        World(Machines::default().into())
    }

    /// Adds a machine with a JVM, started up to its main class: its number.
    pub fn java(&mut self, jdk: &Jdk, options: JsValue) -> Result<u32> {
        let of = &options;
        let memory = text(of, "memory")?.unwrap_or("plain".into());
        let memory = Memory::named(&memory).ok_or_else(|| wrong(format!("there is no memory {memory}")))?;
        let main = text(of, "main")?.ok_or_else(|| wrong("no main class: say main"))?;
        let class_path = texts(of, "classPath")?.join(",");
        let class_path = if class_path.is_empty() { "." } else { &class_path };
        let name = text(of, "name")?.unwrap_or_else(|| format!("machine{}", self.0.machines.len()));
        let files = files(of, "files")?;
        let mut m = java_machine_of(jdk.0.clone(), &name, memory, &files, class_path, &main).map_err(wrong)?;
        settings(of)?.apply(&mut m).map_err(wrong)?;
        let m = if truth(of, "start")?.unwrap_or(true) { started(m).map_err(wrong)? } else { m };
        Ok(self.0.add(m))
    }

    /// Another JVM on a machine: the number of its process.
    #[wasm_bindgen(js_name = javaOn)]
    pub fn java_on(&mut self, m: u32, options: JsValue) -> Result<u32> {
        self.has(m)?;
        let of = &options;
        for (path, bytes) in files(of, "files")? {
            self.put(m, &format!("/app/{path}"), &bytes)?;
        }
        let (main, class_path) = (text(of, "main")?.unwrap_or_default(), texts(of, "classPath")?.join(","));
        let java = Java {
            main: &main,
            class_path: Some(&*class_path).filter(|c| !c.is_empty()),
            files: None,
            arguments: texts(of, "arguments")?,
            options: texts(of, "options")?,
            environment: environment(of),
            seed: number(of, "seed")?.map(|n| n as u64),
            stack: number(of, "stack")?.unwrap_or(0.0) as u32,
            heap: number(of, "heap")?.unwrap_or(0.0) as u64,
        };
        self.0.add_jvm(m, &java, truth(of, "start")?.unwrap_or(true)).map_err(wrong)
    }

    /// Adds a machine on which nothing runs yet.
    pub fn machine(&mut self, name: &str) -> u32 {
        self.0.add(empty_machine(name))
    }

    pub fn copy(&self) -> World {
        World(self.0.clone())
    }

    #[wasm_bindgen(js_name = sameAs)]
    pub fn same_as(&self, other: &World) -> bool {
        *self.0 == *other.0
    }

    /// Everything of it, and with a history all of that. Only the same version of determino reads it, with the same JDK there.
    pub fn save(&self) -> Result<Vec<u8>> {
        let mut bytes = vec![];
        self.0.write(&mut bytes).map_err(wrong)?;
        Ok(bytes)
    }

    #[wasm_bindgen(js_name = fromFile)]
    pub fn from_file(text: &str, jdk: &Jdk, options: JsValue, over: &str) -> Result<World> {
        let mut file = WorldFile::of_text(text, &files(&options, "files")?, over).map_err(wrong)?;
        let policy = std::mem::take(&mut file.policy);
        let given = |home: Option<&std::path::Path>| match home {
            Some(_) => Err("a path of a JDK has no meaning here: say its version".into()),
            None => Ok(jdk.0.clone()),
        };
        let mut h: History = Machines::default().into();
        for m in file.build(given).map_err(wrong)? {
            h.add(m);
        }
        h.set_policy(policy);
        Ok(World(h))
    }

    pub fn load(bytes: &[u8]) -> Result<World> {
        History::read(bytes, "these bytes").map(World).map_err(wrong)
    }

    /// `[{name, processes: [{status}]}]`; the status is null while a process runs.
    pub fn machines(&self) -> JsValue {
        list(self.0.machines.iter().map(|m| {
            let process = |p: &Process| object([("status", p.ended.map_or(JsValue::NULL, |n| n.into()))]);
            object([("name", (&m.name).into()), ("processes", list(m.processes.iter().map(process)))])
        }))
    }

    /// What a run does that is given no policy, as text.
    pub fn policy(&self) -> String {
        self.0.policy().to_string()
    }

    #[wasm_bindgen(js_name = setPolicy)]
    pub fn set_policy(&mut self, words: &str) -> Result<()> {
        self.0.set_policy(words.parse().map_err(|e: String| JsError::new(&e))?);
        Ok(())
    }

    /// Goes on by a policy. Points are `[{at, threads}]`, the threads that each is for: none are all.
    pub fn run(&mut self, options: JsValue) -> Result<JsValue> {
        let of = &options;
        let threads = |of: &JsValue, name| texts(of, name)?.iter().map(|w| who(w)).collect::<Result<Vec<Who>>>();
        let mut points = vec![];
        for p in option(of, "points").map(|all| js_sys::Array::from(&all)).unwrap_or_default().iter() {
            let at = text(&p, "at")?.ok_or_else(|| wrong("a point has an at"))?;
            points.push((threads(&p, "threads")?, point(&at)?));
        }
        let plain = Run::default();
        let run = Run {
            hold: threads(of, "hold")?,
            hold_named: texts(of, "holdNamed")?,
            only: threads(of, "only")?,
            points,
            policy: self.0.chosen_policy(text(of, "policy")?.as_deref()).map_err(|e| JsError::new(&e))?,
            most: number(of, "maxSteps")?.map_or(1_000_000_000, |n| (n as u64).min(i64::MAX as u64)),
            time: number(of, "seconds")?.map_or(u64::MAX, |s| (s * 1e9) as u64),
            since: numbers(of, "since")?.into_iter().map(|n| n as u64).collect(),
            drift: numbers(of, "drift")?.into_iter().map(|n| n as i64).collect(),
            uses_up_time: truth(of, "usesUpTime")?.unwrap_or(false),
            arrives: !truth(of, "holdNetwork")?.unwrap_or(false),
            disk: !truth(of, "holdDisk")?.unwrap_or(false),
            past: threads(of, "past")?,
            ends_blocked: true,
            ..plain
        };
        let mut told = Told::default();
        let (ended, steps) = self.0.run_told(&run, None, &mut told).map_err(stopped)?;
        let (reason, thread, at) = match ended {
            Ended::At(who, i) => ("reached", Some(who), Some(i)),
            Ended::Rests => ("idle", None, None),
            Ended::Blocked => ("blocked", None, None),
            Ended::Long | Ended::Interrupted => ("limit", None, None),
            Ended::Time => ("time", None, None),
            Ended::Scripted(who) => ("scripted", Some(who), None),
            Ended::Native(who) => ("native call", Some(who), None),
        };
        let mut diagnostics =
            if reason == "reached" || reason == "scripted" { vec![] } else { self.0.diagnostics(&run) };
        if ended == Ended::Long {
            diagnostics.extend(self.0.spinning(&run, &told));
        }
        let by_thread = |(t, n): (Who, u64)| object([("thread", id(t)), ("steps", (n as f64).into())]);
        Ok(object([
            ("reason", reason.into()),
            ("thread", thread.map_or(JsValue::NULL, id)),
            ("point", at.map_or(JsValue::NULL, |i| (i as u32).into())),
            ("steps", (steps as f64).into()),
            ("stepsByThread", list(told.threads.into_iter().map(by_thread))),
            ("seconds", (told.nanoseconds.iter().max().map_or(0.0, |n| *n as f64 / 1e9)).into()),
            ("diagnostics", list(diagnostics)),
        ]))
    }

    /// Everything that can happen next: `[{step, about}]`.
    #[wasm_bindgen(js_name = possibleSteps)]
    pub fn possible_steps(&self) -> Result<JsValue> {
        let one = |s: Step| object([("step", s.to_string().into()), ("about", self.0.describe(s).into())]);
        Ok(list(self.0.can().map_err(stopped)?.into_iter().map(one)))
    }

    /// What waits for a clock, the next first: `[{machine, nanoseconds, kind, thread, about}]`.
    pub fn pending(&self) -> Result<JsValue> {
        let one = |p: Pending| {
            object([
                ("machine", p.machine.into()),
                ("nanoseconds", (self.0.nanoseconds(p.machine, p.cycles) as f64).into()),
                ("kind", p.due.name().into()),
                ("thread", if let Due::Thread(who) = p.due { id(who) } else { JsValue::NULL }),
                ("about", self.0.describe_pending(&p).into()),
            ])
        };
        Ok(list(self.0.pending().map_err(stopped)?.into_iter().map(one)))
    }

    /// The steps that take all clocks to the first of these.
    #[wasm_bindgen(js_name = ticksToNext)]
    pub fn ticks_to_next(&self) -> Result<JsValue> {
        Ok(list(self.0.ticks_to_next().map_err(stopped)?.into_iter().map(|s| JsValue::from(s.to_string()))))
    }

    /// So many nanoseconds go by on one machine.
    pub fn tick(&mut self, m: u32, nanoseconds: f64) -> Result<bool> {
        self.has(m)?;
        let cycles = self.0.machines[m as usize].counter.cycles_of(nanoseconds as u64);
        self.0.step(Step::Tick(m, cycles)).map_err(stopped)
    }

    /// The wall clock says this time from now on, as RFC 3339 writes it.
    #[wasm_bindgen(js_name = setWallClock)]
    pub fn set_wall_clock(&mut self, m: u32, time: &str) -> Result<()> {
        self.has(m)?;
        let by = parse_time(time).map_err(wrong)? - self.0.clock(m).wall_clock;
        self.0.step(Step::Set(m, by)).map_err(stopped).map(|_| ())
    }

    /// One step, by its written form. False: it can't happen now.
    pub fn step(&mut self, s: &str) -> Result<bool> {
        self.0.step(step(s)?).map_err(stopped)
    }

    pub fn describe(&self, s: &str) -> Result<String> {
        Ok(self.0.describe(step(s)?))
    }

    /// Every fault that can be brought about now: `[{part, step, about}]`.
    pub fn faults(&self) -> Result<JsValue> {
        let all = self.0.faults().map_err(stopped)?.into_iter().map(|(part, s)| {
            let part = format!("{part:?}").to_lowercase();
            object([("part", part.into()), ("step", s.to_string().into()), ("about", self.0.describe(s).into())])
        });
        Ok(list(all))
    }

    /// The threads that live: `[{id, name, state, on, owner, canGo, stores}]`.
    pub fn threads(&self) -> Result<JsValue> {
        let waits = self.0.waits();
        let one = |t: Who| {
            let w = waits.iter().find(|w| w.who == t);
            Ok(object([
                ("id", id(t)),
                ("name", self.0.thread_name(t).into()),
                ("state", w.map(|w| w.state.name()).into()),
                ("on", w.and_then(|w| w.on.clone()).into()),
                ("owner", w.and_then(|w| w.owner).map_or(JsValue::UNDEFINED, id)),
                ("canGo", self.0.can_go(t).map_err(stopped)?.into()),
                ("stores", (self.0.pending_store_count(t) as u32).into()),
            ]))
        };
        Ok(list(self.0.threads().into_iter().map(one).collect::<Result<Vec<_>>>()?))
    }

    /// The threads that nothing can wake: `[{thread, on}]`.
    #[wasm_bindgen(js_name = leakedThreads)]
    pub fn leaked_threads(&self) -> JsValue {
        list(self.0.leaked_threads().into_iter().map(|(t, on)| object([("thread", id(t)), ("on", on.into())])))
    }

    /// Why nothing goes on, or that something does: `{kind, threads, steps, shown}`.
    pub fn rest(&self) -> Result<JsValue> {
        let rest = self.0.rest().map_err(stopped)?;
        let kind = rest.kind();
        let (threads, steps) = rest.parts();
        Ok(object([
            ("kind", kind.into()),
            ("threads", list(threads.into_iter().map(id))),
            ("steps", list(steps.iter().map(Step::to_string))),
            ("shown", self.0.rest_shown().map_err(stopped)?.into()),
        ]))
    }

    #[wasm_bindgen(js_name = isGone)]
    pub fn is_gone(&self, thread: &str) -> Result<bool> {
        Ok(self.0.is_gone(who(thread)?))
    }

    /// What a thread is in, the innermost first: `[{class, method, descriptor, line, source, instruction, locals, operands}]`.
    pub fn calls(&self, thread: &str) -> Result<JsValue> {
        Ok(calls(self.0.calls(who(thread)?)))
    }

    /// The virtual threads that were started and haven't ended: `[{address, name, state, on, carrier}]`.
    #[wasm_bindgen(js_name = virtualThreads)]
    pub fn virtual_threads(&self, m: u32, p: u32) -> JsValue {
        list(self.0.virtual_threads((m, p)).into_iter().map(|t| {
            object([
                ("address", whole(t.object)),
                ("name", t.name.into()),
                ("state", t.state.name().into()),
                ("on", t.on.into()),
                ("carrier", t.carrier.map_or(JsValue::NULL, id)),
            ])
        }))
    }

    /// What a virtual thread is in, by its address, as `calls` has it.
    #[wasm_bindgen(js_name = virtualThreadCalls)]
    pub fn virtual_thread_calls(&self, m: u32, p: u32, address: f64) -> JsValue {
        calls(self.0.virtual_thread_calls((m, p), address as i64))
    }

    /// The static fields that a class declares: `[{name, kind, value}]`.
    pub fn statics(&self, m: u32, p: u32, class: &str) -> JsValue {
        named(self.0.statics((m, p), class))
    }

    #[wasm_bindgen(js_name = staticField)]
    pub fn static_field(&self, m: u32, p: u32, name: &str) -> JsValue {
        self.0.static_field((m, p), name).map_or(JsValue::UNDEFINED, value)
    }

    /// The names of the loaded classes.
    #[wasm_bindgen(js_name = classNames)]
    pub fn class_names(&self, m: u32, p: u32) -> JsValue {
        list(self.0.class_names((m, p)))
    }

    /// Where the objects of a class are, the oldest first and at the most so many.
    pub fn objects(&self, m: u32, p: u32, class: &str, most: u32) -> JsValue {
        list(self.0.objects_of((m, p), class, most as usize).into_iter().map(|at| whole(at as i64)))
    }

    /// What a reference leads to: `{kind, class, value, length}`, where the value is a text for a String or a Class, and a list of an
    /// object's fields or of an array's elements from `start` up to `end`.
    #[wasm_bindgen(js_name = objectAt)]
    pub fn object_at(&self, m: u32, p: u32, reference: f64, start: u32, end: u32) -> JsValue {
        let mut length = 0;
        let (kind, class, v) = match self.0.heap_object((m, p), reference as i64, start as usize..end as usize) {
            None => return JsValue::NULL,
            Some(HeapObject::Text(t)) => ("string", "java.lang.String".to_string(), t.into()),
            Some(HeapObject::Class(name)) => ("class", "java.lang.Class".to_string(), name.into()),
            Some(HeapObject::Array(class, of, all)) => {
                length = of;
                ("array", class, list(all.into_iter().map(value)))
            }
            Some(HeapObject::Object(class, all)) => ("object", class, named(all)),
        };
        object([("kind", kind.into()), ("class", class.into()), ("value", v), ("length", (length as u32).into())])
    }

    /// The addresses of the fields and elements that have a reference to an object, at the most so many.
    #[wasm_bindgen(js_name = referencesTo)]
    pub fn references_to(&self, m: u32, p: u32, object: f64, most: u32) -> JsValue {
        list(self.0.references_to((m, p), object as i64, most as usize).into_iter().map(|at| whole(at as i64)))
    }

    /// What keeps an object from being collected, from a root to the object.
    #[wasm_bindgen(js_name = gcRootPath)]
    pub fn gc_root_path(&self, m: u32, p: u32, object: f64) -> Result<Vec<String>> {
        Ok(self.of(m, p)?.gc_root_path(object as i64))
    }

    /// The blocks of memory outside the heap that are not freed: `[{address, size, isMapped, allocated, freed}]`.
    #[wasm_bindgen(js_name = nativeBlocks)]
    pub fn native_blocks(&self, m: u32, p: u32) -> Result<JsValue> {
        Ok(list(self.of(m, p)?.native_blocks().iter().map(block)))
    }

    /// The wrong uses of such memory so far: `[{error, access, address, size, site, block, count, text}]`.
    #[wasm_bindgen(js_name = nativeErrors)]
    pub fn native_errors(&self, m: u32, p: u32) -> Result<JsValue> {
        Ok(list(self.of(m, p)?.native_errors().iter().map(|e| {
            object([
                ("error", e.fault.into()),
                ("access", (&e.does).into()),
                ("address", whole(e.at as i64)),
                ("size", whole(e.size as i64)),
                ("site", site(&e.by)),
                ("block", e.block.as_ref().map_or(JsValue::NULL, block)),
                ("count", whole(e.count as i64)),
                ("text", e.to_string().into()),
            ])
        })))
    }

    /// Of a static field, or of an object's field or element: `{name, isVolatile, inMemory, threads}`, where each thread has
    /// what it may load and its stores that are on their way.
    pub fn views(&self, m: u32, p: u32, name: &str, object: Option<f64>) -> JsValue {
        self.place((m, p), name, object).map_or(JsValue::NULL, |at| self.views_at(m, p, at as f64))
    }

    /// The same of the field or the element that is at an address.
    #[wasm_bindgen(js_name = viewsAt)]
    pub fn views_at(&self, m: u32, p: u32, at: f64) -> JsValue {
        self.0.views((m, p), at as u64).map_or(JsValue::NULL, views)
    }

    /// The same of all that the threads of a process may see differently now.
    #[wasm_bindgen(js_name = pendingViews)]
    pub fn pending_views(&self, m: u32, p: u32, limit: Option<u32>, include_jdk: bool) -> JsValue {
        list(self.0.pending_views((m, p), limit.map_or(usize::MAX, |n| n as usize), include_jdk).into_iter().map(views))
    }

    /// The bytes from an address of a process on.
    #[wasm_bindgen(js_name = readMemory)]
    pub fn read_memory(&self, m: u32, p: u32, address: f64, count: u32) -> Result<Vec<u8>> {
        self.of(m, p)?.memory.some_bytes(address as u64, count.into()).map_err(wrong)
    }

    /// The architecture and the memory model of a process.
    pub fn architecture(&self, m: u32, p: u32) -> Result<Vec<String>> {
        let process = self.of(m, p)?;
        Ok(vec![process.architecture(), process.memory.model().into()])
    }

    /// Puts a value into a static field, or into an object's field or element.
    pub fn change(&mut self, m: u32, p: u32, name: &str, object: Option<f64>, v: JsValue) -> Result<()> {
        let at = self.place((m, p), name, object).ok_or_else(|| wrong(format!("nothing is there: {name}")))?;
        self.0.change((m, p), at, given(&v)?).map_err(wrong)
    }

    /// The thread returns from its method now: with this value, or if it is undefined with null, 0, false or nothing.
    #[wasm_bindgen(js_name = forceReturn)]
    pub fn force_return(&mut self, thread: &str, v: JsValue) -> Result<()> {
        let v = if v.is_undefined() { None } else { Some(given(&v)?) };
        self.0.force_return(who(thread)?, v).map_err(wrong)
    }

    /// The thread makes the call that it is at the beginning of twice.
    #[wasm_bindgen(js_name = repeatCall)]
    pub fn repeat_call(&mut self, thread: &str) -> Result<()> {
        self.0.repeat_call(who(thread)?).map_err(wrong)
    }

    /// A new thread makes the call that this one is at the beginning of: which.
    #[wasm_bindgen(js_name = detachCall)]
    pub fn detach_call(&mut self, thread: &str, v: JsValue) -> Result<String> {
        let v = if v.is_undefined() { None } else { Some(given(&v)?) };
        self.0.detach_call(who(thread)?, v).map(|(m, p, t)| format!("{m}/{p}/{t}")).map_err(wrong)
    }

    /// Evaluates an expression of Java's in a thread's call; the innermost is 0. `names` has more that it can use. `{type, kind,
    /// value}`; what methods did for it stays.
    pub fn evaluate(&mut self, thread: &str, call: u32, text: &str, names: &JsValue) -> Result<JsValue> {
        let names = values::fields(&object([("names", names.clone())]), "names").into_iter();
        let names = names.map(|(name, v)| Ok((name, values::named(&v)?))).collect::<Result<Vec<_>>>()?;
        let found = self.0.evaluate(who(thread)?, call as usize, text, &names).map_err(wrong)?;
        let v = value(found.value);
        js_sys::Reflect::set(&v, &"type".into(), &found.type_name.into()).expect("a plain object");
        Ok(v)
    }

    /// Whether a thread stands at a point.
    #[wasm_bindgen(js_name = isAt)]
    pub fn is_at(&self, thread: &str, at: &str) -> Result<bool> {
        Ok(self.0.is_at(who(thread)?, &[point(at)?]).map_err(stopped)?.is_some())
    }

    /// Runs a thread alone up to its next line: "over" what it calls, "into" that, or "out" to its caller. Classes that
    /// `without` has, `java.*` for example, are gone through. False: it waits or is gone first.
    #[wasm_bindgen(js_name = nextLine)]
    pub fn next_line(&mut self, thread: &str, how: &str, without: Vec<String>) -> Result<bool> {
        let t = who(thread)?;
        let Some(next) = self.0.next_line(t, how.parse().map_err(|e: String| wrong(e))?, without) else {
            return Ok(false);
        };
        let run = Run { points: vec![(vec![t], next)], only: vec![t], time: 0, most: 1_000_000_000, ..Run::default() };
        Ok(matches!(self.0.run(&run).map_err(stopped)?.0, Ended::At(..)))
    }

    /// A component of a machine as text: threads, memory, locks, jvm, disk, net, clock, console, gone.
    pub fn look(&self, component: &str, m: u32) -> Result<String> {
        self.has(m)?;
        self.0.look(component, m).ok_or_else(|| wrong(format!("no {component} on machine {m}")))
    }

    /// Each monitor that is owned, contended or waited on.
    pub fn monitors(&self) -> JsValue {
        json(&serde_json::to_value(self.0.monitors()).expect("plain data"))
    }

    /// The heap of a process's JVM: used, peak, limit, and what was allocated of each class.
    #[wasm_bindgen(js_name = heapUsage)]
    pub fn heap_usage(&self, m: u32, p: u32) -> Result<JsValue> {
        self.of(m, p)?;
        let usage = self.0.heap_usage(m, p).ok_or_else(|| wrong(format!("process {m}/{p} has no JVM")))?;
        Ok(json(&serde_json::to_value(usage).expect("plain data")))
    }

    /// A machine's cycles and clocks.
    pub fn clock(&self, m: u32) -> Result<JsValue> {
        self.has(m)?;
        Ok(json(&serde_json::to_value(self.0.clock(m)).expect("plain data")))
    }

    /// How long a call that waits for the drive takes, in nanoseconds.
    #[wasm_bindgen(js_name = diskLatency)]
    pub fn disk_latency(&self, m: u32) -> Result<f64> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].disk_latency as f64)
    }

    /// What is at a path of the world's own state, so many levels deep, and the first `most` elements of each list.
    pub fn state(&self, path: &str, depth: u32, most: f64) -> Result<JsValue> {
        // Infinity is all of them.
        self.0.state_with(path, depth as usize, most as usize).map(|v| json(&v)).map_err(wrong)
    }

    /// What differs from an earlier copy, and the same in lines as `shown`.
    #[wasm_bindgen(js_name = changesSince)]
    pub fn changes_since(&self, before: &World) -> JsValue {
        let changes = self.0.changes_since(&before.0);
        let all = json(&serde_json::from_str(&changes.json()).expect("it was just written"));
        js_sys::Reflect::set(&all, &"shown".into(), &changes.shown().into()).expect("a plain object");
        all
    }

    /// Everything the machine's processes have printed.
    pub fn console(&self, m: u32) -> Result<String> {
        self.has(m)?;
        Ok(self.0.console(m))
    }

    /// A machine's console is a terminal of this size from now on.
    #[wasm_bindgen(js_name = setTerminal)]
    pub fn set_terminal(&mut self, m: u32, columns: u16, rows: u16) -> Result<()> {
        self.has(m)?;
        self.0.machines[m as usize].set_terminal(columns, rows).map_err(wrong)
    }

    /// The size of a machine's terminal and the modes that are on; null if its console is none.
    pub fn terminal(&self, m: u32) -> Result<JsValue> {
        self.has(m)?;
        let terminal = self.0.machines[m as usize].terminal.as_ref();
        Ok(terminal.map_or(JsValue::NULL, |t| {
            json(&serde_json::json!({ "columns": t.columns, "rows": t.rows, "modes": t.modes() }))
        }))
    }

    /// The lines on the screen of its terminal, and the cursor's row and column; null if its console is none.
    pub fn screen(&self, m: u32) -> Result<JsValue> {
        self.has(m)?;
        let screen = self.0.machines[m as usize].screen();
        Ok(screen.map_or(JsValue::NULL, |s| json(&serde_json::json!({ "lines": s.lines(), "cursor": s.cursor() }))))
    }

    /// Types a text at a machine's console.
    #[wasm_bindgen(js_name = typeText)]
    pub fn type_text(&mut self, m: u32, text: &str) -> Result<()> {
        self.has(m)?;
        self.0.type_text(m, text);
        Ok(())
    }

    /// The exit status of a process; undefined while it runs.
    pub fn status(&self, m: u32, p: u32) -> Result<Option<i32>> {
        Ok(self.of(m, p)?.ended)
    }

    /// The machine's address, as 10.0.0.1.
    pub fn address(&self, m: u32) -> Result<String> {
        self.has(m)?;
        Ok(std::net::Ipv4Addr::from(self.0.machines[m as usize].sockets.ip).to_string())
    }

    /// Another process on a machine, which the script plays: its number.
    #[wasm_bindgen(js_name = addScripted)]
    pub fn add_scripted(&mut self, m: u32, name: &str) -> Result<u32> {
        self.has(m)?;
        Ok(self.0.machines[m as usize].add_scripted(name, vec![]))
    }

    /// A scripted process does this now: `{kind, words}` comes of it, or null when it would have to wait and nothing has happened.
    pub fn act(&mut self, m: u32, p: u32, call: &str, words: Vec<String>) -> Result<JsValue> {
        self.of(m, p)?;
        let words: Vec<_> = words.iter().map(String::as_str).collect();
        let call = scripted::Call::parse(call, &words).map_err(wrong)?;
        Ok(self.0.scripted_call(m, p, call).map_err(wrong)?.map_or(JsValue::NULL, |t| worded(t.words())))
    }

    /// A scripted process stands before this call from now on: a run does it.
    pub fn leave(&mut self, m: u32, p: u32, call: &str, words: Vec<String>) -> Result<()> {
        self.of(m, p)?;
        let words: Vec<_> = words.iter().map(String::as_str).collect();
        let call = scripted::Call::parse(call, &words).map_err(wrong)?;
        self.0.machines[m as usize].set_scripted_call(p, call).map_err(wrong)
    }

    /// What came of a scripted process's last call, as `act` has it. Null: it is still in it, or has done none.
    pub fn answer(&self, m: u32, p: u32) -> Result<JsValue> {
        self.of(m, p)?;
        let result = self.0.machines[m as usize].scripted(p).and_then(|t| t.result());
        Ok(result.map_or(JsValue::NULL, |t| worded(t.words())))
    }

    /// Between its calls a scripted process waits for what this watch of its has to tell, for so many nanoseconds at most. A
    /// run ends as "scripted" then.
    #[wasm_bindgen(js_name = waitsOn)]
    pub fn waits_on(&mut self, m: u32, p: u32, watch: Option<u32>, nanoseconds: Option<f64>) -> Result<()> {
        self.of(m, p)?;
        self.0.scripted_waits(m, p, watch, nanoseconds.map(|n| n as u64)).map_err(wrong)
    }

    /// Takes what woke a scripted process from its wait, so that it waits again. False: nothing has.
    pub fn woken(&mut self, m: u32, p: u32) -> Result<bool> {
        self.of(m, p)?;
        Ok(self.0.scripted_woken(m, p).is_some())
    }

    /// The errors that the system call which a thread stands before gives now and then, the likeliest first.
    #[wasm_bindgen(js_name = possibleErrors)]
    pub fn possible_errors(&self, thread: &str) -> Result<JsValue> {
        Ok(list(self.0.possible_errors(who(thread)?).map_err(stopped)?))
    }

    /// The names of the files that aren't the JDK's.
    pub fn files(&self, m: u32) -> Result<JsValue> {
        self.has(m)?;
        Ok(list(self.0.machines[m as usize].disk.all().into_iter().map(|f| f.0)))
    }

    pub fn file(&self, m: u32, path: &str) -> Result<Option<Uint8Array>> {
        self.has(m)?;
        let disk = &self.0.machines[m as usize].disk;
        Ok(disk.find(path).ok().and_then(|p| disk.bytes(&p).ok().map(Uint8Array::from)))
    }

    pub fn put(&mut self, m: u32, path: &str, bytes: &[u8]) -> Result<()> {
        self.has(m)?;
        self.0.machines[m as usize].put_file(path, Some(bytes.to_vec())).map_err(|e| wrong(format!("{path}: {e:?}")))
    }

    /// The methods of this name, or of this name and descriptor: the number and the whole name of each.
    pub fn methods(&self, m: u32, p: u32, name: &str) -> Result<Array> {
        self.of(m, p)?;
        Ok(self
            .0
            .methods_named((m, p), name)
            .into_iter()
            .map(|(n, name)| list([JsValue::from(n), name.into()]))
            .collect())
    }

    /// The names of what a compile can choose.
    pub fn choices() -> Vec<String> {
        About::NAMED.iter().map(|a| a.0.to_string()).collect()
    }

    /// The number that takes these ways: `way` is asked at each choice with what it is about and at what.
    #[wasm_bindgen(js_name = numberFor)]
    pub fn number_for(&self, m: u32, p: u32, method: u32, at: u32, way: &js_sys::Function) -> Result<JsValue> {
        let mut failed = None;
        let ask = |c: &Choice| match way.call2(&JsValue::NULL, &c.about.to_string().into(), &(&c.what).into()) {
            Ok(way) => way.as_f64().unwrap_or(0.0) as u32,
            Err(e) => {
                failed.get_or_insert(e);
                0
            }
        };
        let number = self.0.number_for((m, p), method, at, ask).map_err(stopped);
        failed.map_or(number.map(|n| whole(n as i64)), Err)
    }

    /// The numbers of all code that this method becomes with these choices free, the others as usual.
    #[wasm_bindgen(js_name = compileVariants)]
    pub fn compile_variants(&self, m: u32, p: u32, method: u32, free: Vec<String>, most: f64) -> Result<Array> {
        let free = |c: &Choice| free.iter().any(|f| c.about.to_string() == *f);
        let all = self.0.compile_variants((m, p), method, 0, free, most as usize).map_err(stopped)?;
        Ok(all.into_iter().map(|n| whole(n as i64)).collect())
    }

    /// What was compiled last of a method: its number, each choice, and what it has no code for.
    pub fn compiled(&self, m: u32, p: u32, method: u32) -> Result<JsValue> {
        self.of(m, p)?;
        let choice = |c: &Choice| {
            object([
                ("about", c.about.to_string().into()),
                ("taken", c.taken.into()),
                ("of", c.of.into()),
                ("what", (&c.what).into()),
            ])
        };
        let last = self.0.jvm(m, p).and_then(|j| j.compiled_of(method).last().map(|c| c.1));
        Ok(last.map_or(JsValue::NULL, |c| {
            let left = self.0.uncompiled((m, p), method, c.entry).into_iter().map(|u| {
                object([
                    ("method", u.method.into()),
                    ("bytecodeIndex", u.instruction.bytecode_index.into()),
                    ("line", u.instruction.line.map_or(JsValue::NULL, JsValue::from)),
                    ("text", u.instruction.text.into()),
                    ("reason", u.reason.into()),
                ])
            });
            object([
                ("number", whole(c.number as i64)),
                ("choices", list(c.choices.iter().map(choice))),
                ("uncompiled", list(left)),
            ])
        }))
    }

    /// The thread alone until it stands where a loop of its method begins again: the method and the place, or null.
    #[wasm_bindgen(js_name = untilALoop)]
    pub fn until_a_loop(&mut self, thread: &str) -> Result<JsValue> {
        let at = self.0.run_until_loop(who(thread)?).map_err(stopped)?;
        Ok(at.map_or(JsValue::NULL, |(method, at)| list([JsValue::from(method), at.into()])))
    }

    /// A method's instructions, and those of all that was compiled of it.
    pub fn code(&self, m: u32, p: u32, method: &str) -> Result<String> {
        self.of(m, p)?;
        self.0.code(m, p, method).map_err(stopped)
    }

    /// A method's instructions, each with its number in the class file.
    pub fn disassemble(&self, m: u32, p: u32, method: &str) -> Result<Array> {
        self.of(m, p)?;
        let one = |i: determino::drive::Instruction| {
            object([
                ("bytecodeIndex", i.bytecode_index.into()),
                ("codeIndex", i.code_index.into()),
                ("line", i.line.into()),
                ("text", i.text.into()),
            ])
        };
        Ok(self.0.disassemble(m, p, method).map_err(stopped)?.into_iter().map(one).collect())
    }

    /// Notes from now on who stores where and who makes which object, for `origin`.
    pub fn observe(&mut self, on: bool) {
        self.0.observe(on);
    }

    /// Who stored last to a static field, or to an object's field or element: `{thread, step, shown}`, where the thread is null for a
    /// change by hand. With a history, that is done again for it. Null if it isn't known.
    #[wasm_bindgen(js_name = lastWriter)]
    pub fn last_writer(&mut self, m: u32, p: u32, name: &str, object: Option<f64>) -> Result<JsValue> {
        match self.place((m, p), name, object) {
            Some(at) => self.origin_of(|w| w.origin((m, p), at)),
            None => Ok(JsValue::NULL),
        }
    }

    /// The same of who made an object.
    #[wasm_bindgen(js_name = allocationSite)]
    pub fn allocation_site(&mut self, m: u32, p: u32, object: f64) -> Result<JsValue> {
        self.origin_of(|w| w.birth((m, p), object as u64))
    }

    /// The data races and the updates that can be lost: `{races, potentialRaces, lostUpdates}`. With a history they are those of all of it up to
    /// now, for which it is done again; else those since `detectRaces`.
    pub fn conflicts(&mut self, through_locks: bool) -> Result<JsValue> {
        let again = match self.0.is_kept() {
            true => Some(self.0.with_races(through_locks).map_err(stopped)?),
            false => None,
        };
        let world: &Machines = again.as_ref().unwrap_or(&self.0);
        let access = |of, a: &Access| {
            let name = world.name_then(a.origin).unwrap_or_default();
            object([
                ("thread", id(a.origin.who)),
                ("name", name.into()),
                ("op", a.op().into()),
                ("location", world.access_shown(of, a).into()),
                ("step", (a.origin.step as f64).into()),
            ])
        };
        let race = |r: &Race| {
            object([
                ("name", r.name.as_str().into()),
                ("times", (r.times as f64).into()),
                ("first", access(r.of, &r.first)),
                ("second", access(r.of, &r.second)),
            ])
        };
        let races = list(world.races().iter().map(race));
        let through_locks = list(world.races_through_locks().into_iter().map(race));
        let lost = world.lost_updates();
        let lost = lost.iter().map(|u| {
            object([
                ("name", u.name.as_str().into()),
                ("load", access(u.of, &u.load)),
                ("store", access(u.of, &u.store)),
                ("other", access(u.of, &u.other)),
            ])
        });
        Ok(object([("races", races), ("potentialRaces", through_locks), ("lostUpdates", list(lost))]))
    }

    /// The history up to now, to be done again in parts, with the races, the stale loads, or the accesses to these places noted.
    pub fn analyze(&mut self, names: Vec<String>, places: Vec<String>) -> Result<Analysis> {
        let places = places.iter().map(|p| Point::of_place(p)).collect::<std::result::Result<_, String>>();
        let wanted = places.and_then(|p| Wanted::of(&names, p)).map_err(|e| JsError::new(&e))?;
        self.0.analyze(&wanted).map(Analysis).map_err(stopped)
    }

    /// What orders two accesses of the history, each by its thread and the number of its step: `[{thread, name, event, location,
    /// step}]`, or null if nothing does.
    #[wasm_bindgen(js_name = happensBefore)]
    pub fn happens_before(&mut self, first: &str, first_step: f64, second: &str, second_step: f64) -> Result<JsValue> {
        let (first, second) = ((who(first)?, first_step as u64), (who(second)?, second_step as u64));
        let links = self.0.happens_before(first, second).map_err(stopped)?.map_err(|e| JsError::new(&e))?;
        let link = |l: determino::drive::Link| {
            object([
                ("thread", id(l.who)),
                ("name", l.name.into()),
                ("event", l.what.into()),
                ("location", l.location.into()),
                ("step", (l.step as f64).into()),
            ])
        };
        Ok(links.map_or(JsValue::NULL, |all| list(all.into_iter().map(link))))
    }

    /// What threads read from connections and wrote to them, the oldest first: `[{thread, name, location, step, local, remote, sent,
    /// data}]`. Of the whole history, or since `observe`, as with `conflicts`.
    pub fn traffic(&mut self) -> Result<JsValue> {
        let again = match self.0.is_kept() {
            true => Some(self.0.observed().map_err(stopped)?),
            false => None,
        };
        let world: &Machines = again.as_ref().unwrap_or(&self.0);
        Ok(list(world.traffic().into_iter().map(|t| {
            object([
                ("thread", id(t.origin.who)),
                ("name", world.name_then(t.origin).unwrap_or_default().into()),
                ("location", world.place_then(t.origin).unwrap_or_default().into()),
                ("step", (t.origin.step as f64).into()),
                ("local", t.local.to_string().into()),
                ("remote", t.remote.map_or(JsValue::NULL, |r| r.to_string().into())),
                ("sent", t.sent.into()),
                ("data", Uint8Array::from(&t.bytes[..]).into()),
            ])
        })))
    }

    /// What became of all data that was sent: `{flows, datagrams, text}`. Of the whole history, or since `observe`.
    #[wasm_bindgen(js_name = networkSummary)]
    pub fn network_summary(&mut self) -> Result<JsValue> {
        let all = self.0.network_summary().map_err(stopped)?;
        let count = |n: usize| JsValue::from(n as f64);
        let flows = all.flows.iter().map(|f| {
            object([
                ("sender", f.sender.to_string().into()),
                ("receiver", f.receiver.to_string().into()),
                ("written", count(f.written)),
                ("read", count(f.read)),
                ("unread", count(f.unread)),
                ("inFlight", count(f.in_flight)),
                ("dropped", count(f.dropped)),
            ])
        });
        let datagrams = all.datagrams.iter().map(|d| {
            object([
                ("sender", count(d.sender.into())),
                ("receiver", count(d.receiver.into())),
                ("data", Uint8Array::from(&d.data[..]).into()),
                ("sent", count(d.sent)),
                ("failed", count(d.failed)),
                ("received", count(d.received)),
                ("pending", count(d.pending)),
                ("isUndelivered", d.is_undelivered().into()),
            ])
        });
        Ok(object([("flows", list(flows)), ("datagrams", list(datagrams)), ("text", all.to_string().into())]))
    }

    /// Each load and store of these fields since the history began, the first first: `[{place, thread, name, kind, location, step,
    /// loaded, stored, isStale}]`. `loaded` and `stored` are text, or null; a stale load gave another value than the last store's.
    #[wasm_bindgen(js_name = accessLog)]
    pub fn access_log(&mut self, places: Vec<String>) -> Result<JsValue> {
        let places = places.iter().map(|p| Point::of_place(p)).collect::<std::result::Result<Vec<_>, String>>();
        let places = places.map_err(|e| JsError::new(&e))?;
        let text = |t: Option<String>| t.map_or(JsValue::NULL, |t| t.into());
        Ok(list(self.0.access_log(&places).map_err(stopped)?.into_iter().map(|a| {
            object([
                ("place", a.place.into()),
                ("thread", id(a.origin.who)),
                ("name", a.name.into()),
                ("kind", a.kind.into()),
                ("location", a.location.into()),
                ("step", (a.origin.step as f64).into()),
                ("loaded", text(a.loaded)),
                ("stored", text(a.stored)),
                ("isStale", a.is_stale.into()),
            ])
        })))
    }

    /// The loads since the history began that gave an older value than another thread's last store: `[{place, load, store, times}]`.
    /// `load` and `store` are `{thread, name, kind, location, step, value}`.
    #[wasm_bindgen(js_name = staleLoads)]
    pub fn stale_loads(&mut self) -> Result<JsValue> {
        let access = |a: determino::drive::LoggedAccess| {
            object([
                ("thread", id(a.origin.who)),
                ("name", a.name.into()),
                ("kind", a.kind.into()),
                ("location", a.location.into()),
                ("step", (a.origin.step as f64).into()),
                ("value", a.loaded.or(a.stored).map_or(JsValue::NULL, |v| v.into())),
            ])
        };
        Ok(list(self.0.stale_loads().map_err(stopped)?.into_iter().map(|s| {
            object([
                ("place", s.name.into()),
                ("load", access(s.load)),
                ("store", access(s.store)),
                ("times", (s.times as f64).into()),
            ])
        })))
    }

    /// Calls of the one method without the other: `[{object, call, isRelease, earlier}]`.
    #[wasm_bindgen(js_name = unpairedCalls)]
    pub fn unpaired_calls(&self, acquire: &str, release: &str) -> Result<JsValue> {
        let access = |c: determino::drive::PairedCall| {
            object([
                ("thread", id(c.origin.who)),
                ("threadName", c.thread.into()),
                ("op", "call".into()),
                ("location", c.location.into()),
                ("step", (c.origin.step as f64).into()),
            ])
        };
        Ok(list(self.0.unpaired_calls(acquire, release).map_err(stopped)?.into_iter().map(|c| {
            object([
                ("object", c.object.into()),
                ("call", access(c.call)),
                ("isRelease", c.is_release.into()),
                ("earlier", c.earlier.map_or(JsValue::NULL, access)),
            ])
        })))
    }

    /// Output after a write that wasn't durable: `[{path, write, destination, output, times}]`.
    #[wasm_bindgen(js_name = unsyncedOutputs)]
    pub fn unsynced_outputs(&mut self) -> Result<JsValue> {
        let access = |origin: determino::drive::Origin, name: &str, does: &str, at: String| {
            object([
                ("thread", id(origin.who)),
                ("threadName", name.into()),
                ("op", does.into()),
                ("location", at.into()),
                ("step", (origin.step as f64).into()),
            ])
        };
        Ok(list(self.0.unsynced_outputs().map_err(stopped)?.into_iter().map(|o| {
            object([
                ("path", o.path.into()),
                ("write", access(o.written, &o.thread, o.does, o.written_at)),
                ("destination", o.to.into()),
                ("output", access(o.sent, &o.thread, "write", o.sent_at)),
                ("times", (o.times as f64).into()),
            ])
        })))
    }

    /// Threads that wait for a notification that came before: `[{thread, threadName, monitor, location, notification}]`.
    #[wasm_bindgen(js_name = missedNotifications)]
    pub fn missed_notifications(&mut self, all: bool) -> Result<JsValue> {
        Ok(list(self.0.missed_notifications(all).map_err(stopped)?.into_iter().map(|n| {
            let by = object([
                ("thread", id(n.origin.who)),
                ("threadName", n.notified_by.into()),
                ("op", n.does.into()),
                ("location", n.location.into()),
                ("step", (n.origin.step as f64).into()),
            ]);
            object([
                ("thread", id(n.who)),
                ("threadName", n.thread.into()),
                ("monitor", n.on.into()),
                ("location", n.waits_at.into()),
                ("notification", by),
            ])
        })))
    }

    /// Locks that threads take in opposite orders: `[{acquisitions: [{held, acquired}], guard, times}]`, each lock as `{lock, thread,
    /// threadName, location, step, stack}`. With `all` also those under a common lock, `guard`.
    #[wasm_bindgen(js_name = lockOrderInversions)]
    pub fn lock_order_inversions(&mut self, all: bool) -> Result<JsValue> {
        let taken = |name: &str, t: determino::drive::Taken| {
            object([
                ("stack", list(t.stack.into_iter().map(JsValue::from))),
                ("lock", t.lock.into()),
                ("thread", id(t.origin.who)),
                ("threadName", name.into()),
                ("location", t.location.into()),
                ("step", (t.origin.step as f64).into()),
            ])
        };
        let nested = |n: determino::drive::Nested| {
            object([("held", taken(&n.thread, n.held)), ("acquired", taken(&n.thread, n.acquired))])
        };
        Ok(list(self.0.lock_inversions(all).map_err(stopped)?.into_iter().map(|i| {
            object([
                ("acquisitions", list(i.acquisitions.into_iter().map(nested))),
                ("guard", i.guard.map_or(JsValue::NULL, |g| g.into())),
                ("times", (i.times as f64).into()),
            ])
        })))
    }

    /// What programs left open and can't close any more, or with `all` everything that they have open: `[{kind, name, thread, threadName,
    /// location, step, stack, machine, process, descriptor, hasEnded, isReachable, isJdk}]`.
    #[wasm_bindgen(js_name = leakedFiles)]
    pub fn leaked_files(&mut self, all: bool) -> Result<JsValue> {
        Ok(list(self.0.leaked_files(all).map_err(stopped)?.into_iter().map(|f| {
            object([
                ("stack", list(f.stack().into_iter().map(JsValue::from))),
                ("kind", f.kind.into()),
                ("name", f.name.into()),
                ("thread", id(f.opened.who)),
                ("threadName", f.thread.into()),
                ("location", f.location.into()),
                ("step", (f.opened.step as f64).into()),
                ("machine", f.of.0.into()),
                ("process", f.of.1.into()),
                ("descriptor", f.descriptor.into()),
                ("hasEnded", f.has_ended.into()),
                ("isReachable", f.is_reachable.into()),
                ("isJdk", f.is_jdks.into()),
            ])
        })))
    }

    /// The sockets of all machines, with what is in their buffers and who uses them.
    pub fn sockets(&self) -> JsValue {
        list(self.0.socket_states().into_iter().map(|s| {
            object([
                ("machine", s.machine.into()),
                ("number", s.number.into()),
                ("process", s.process.into()),
                ("kind", if s.datagram { "udp" } else { "tcp" }.into()),
                (
                    "state",
                    if s.state == State::Over { "reset".into() } else { format!("{:?}", s.state).to_lowercase() }
                        .into(),
                ),
                ("local", s.local.to_string().into()),
                ("remote", s.remote.map_or(JsValue::NULL, |r| r.to_string().into())),
                ("peer", s.peer.map_or(JsValue::NULL, |(m, n)| list([JsValue::from(m), n.into()]))),
                ("acceptQueue", (s.accept_queue as f64).into()),
                ("backlog", s.backlog.into()),
                ("recvBuffered", (s.unread as f64).into()),
                ("recvDatagrams", (s.unread_datagrams as f64).into()),
                ("recvBufferFree", (s.room as f64).into()),
                ("sendPending", (s.unsent as f64).into()),
                ("finReceived", s.ended.into()),
                ("outputShutDown", s.shut.into()),
                ("blockedReaders", list(s.readers.into_iter().map(id))),
                ("blockedWriters", list(s.writers.into_iter().map(id))),
                ("selectedForRead", s.watched.0.into()),
                ("selectedForWrite", s.watched.1.into()),
            ])
        }))
    }

    /// What was sent and hasn't arrived. `arrives`: in nanoseconds of the sender's monotonic clock.
    #[wasm_bindgen(js_name = inFlight)]
    pub fn in_flight(&self) -> JsValue {
        list(self.0.in_flight().into_iter().map(|i| {
            object([
                ("sender", i.from.to_string().into()),
                ("receiver", i.to.to_string().into()),
                ("protocol", i.protocol.into()),
                ("flags", list(i.flags.into_iter().map(JsValue::from))),
                ("data", Uint8Array::from(&i.bytes[..]).into()),
                ("arrives", i.due.map_or(JsValue::NULL, |d| (d as f64).into())),
                ("machine", i.machine.into()),
                ("socket", i.socket.map_or(JsValue::NULL, JsValue::from)),
            ])
        }))
    }

    /// The files of a machine at and under a directory. `modified`: in milliseconds since 1970.
    #[wasm_bindgen(js_name = listFiles)]
    pub fn list_files(&self, m: u32, directory: &str) -> Result<JsValue> {
        self.has(m)?;
        let files = self.0.list_files(m, directory).unwrap_or_default();
        Ok(list(files.into_iter().map(|f| {
            let pages = f.dirty_pages.into_iter().map(|(page, is)| {
                let state = if is == PageState::Writeback { "writeback" } else { "dirty" };
                object([("page", page.into()), ("state", state.into())])
            });
            object([
                ("path", f.path.into()),
                ("inode", f.inode.into()),
                ("type", f.kind.into()),
                ("mode", f.mode.into()),
                ("links", f.links.into()),
                ("user", f.owner.user.into()),
                ("group", f.owner.group.into()),
                ("size", (f.size as f64).into()),
                ("modified", (f.modified as f64 / 1e6).into()),
                ("dirtyPages", list(pages)),
                ("isDurable", f.is_durable.into()),
                ("durableSize", f.durable_size.map_or(JsValue::NULL, |n| (n as f64).into())),
                ("isUnlinked", f.is_unlinked.into()),
            ])
        })))
    }

    /// Notes from now on what `conflicts` tells, for a world without a history.
    #[wasm_bindgen(js_name = detectRaces)]
    pub fn detect_races(&mut self, on: bool, packages: Vec<String>, through_locks: bool) {
        match on && !packages.is_empty() {
            true => self.0.detect_races_in(&packages),
            false => self.0.detect_races(on),
        }
        if through_locks {
            self.0.detect_races_through_locks();
        }
    }

    /// Calls count as well that only one thread at a time may make on an object: those of one group.
    #[wasm_bindgen(js_name = addExclusiveCalls)]
    pub fn add_exclusive_calls(&mut self, methods: Vec<String>) {
        let groups = [self.0.exclusive_groups(), vec![methods]].concat();
        self.0.detect_races_of_calls(groups);
    }

    /// Whether what is done from now on can be gone back over.
    #[wasm_bindgen(getter)]
    pub fn history(&self) -> bool {
        self.0.is_kept()
    }

    #[wasm_bindgen(setter)]
    pub fn set_history(&mut self, on: bool) {
        if self.0.is_kept() != on {
            self.0.set_recording(on);
        }
    }

    /// How many steps there are to go back over.
    #[wasm_bindgen(getter)]
    pub fn steps(&self) -> f64 {
        self.0.steps() as f64
    }

    /// How many steps threads have done since the world began, as `step` of an access counts them.
    #[wasm_bindgen(getter, js_name = stepsDone)]
    pub fn steps_done(&self) -> f64 {
        self.0.steps_done() as f64
    }

    /// Goes back over the last run, change or row of steps. False: there is nothing.
    pub fn undo(&mut self) -> Result<bool> {
        self.0.undo().map_err(stopped)
    }

    /// `thread` as three numbers, or none.
    pub fn bookmark(&mut self, name: &str, note: &str, thread: Option<Vec<u32>>) -> Result<()> {
        let thread = thread.and_then(|t| <[u32; 3]>::try_from(t).ok()).map(<(u32, u32, u32)>::from);
        self.0.bookmark(name, note, thread).map_err(stopped)
    }

    #[wasm_bindgen(getter)]
    pub fn bookmarks(&self) -> JsValue {
        list(self.0.bookmarks().iter().map(|b| {
            object([
                ("name", b.name.clone().into()),
                ("step", (b.step as f64).into()),
                ("note", b.note.clone().into()),
                ("thread", b.thread.map_or(JsValue::NULL, id)),
            ])
        }))
    }

    #[wasm_bindgen(js_name = goToBookmark)]
    pub fn go_to_bookmark(&mut self, name: &str) -> Result<bool> {
        self.0.go_to_bookmark(name).map_err(stopped)
    }

    #[wasm_bindgen(js_name = deleteBookmark)]
    pub fn delete_bookmark(&mut self, name: &str) -> bool {
        self.0.delete_bookmark(name)
    }

    /// Back by so many steps, or to where the history began.
    #[wasm_bindgen(js_name = reverseSteps)]
    pub fn reverse_steps(&mut self, steps: f64) -> Result<()> {
        self.0.back_by(steps as u64).map_err(stopped)
    }

    pub fn redo(&mut self) -> Result<bool> {
        self.0.redo().map_err(stopped)
    }

    /// Back by one step of a thread.
    #[wasm_bindgen(js_name = stepBack)]
    pub fn step_back(&mut self, thread: &str) -> Result<bool> {
        self.0.step_back(who(thread)?).map_err(stopped)
    }

    #[wasm_bindgen(js_name = lineBack)]
    pub fn line_back(&mut self, thread: &str, how: &str, without: Vec<String>) -> Result<bool> {
        let t = who(thread)?;
        match how.parse().map_err(|e: String| wrong(e))? {
            StepScope::Over => self.0.line_back(t),
            StepScope::Into => self.0.line_back_into(t, without),
            StepScope::Out => self.0.call_back(t),
        }
        .map_err(stopped)
    }

    /// Back to where the call that a thread is in was made.
    #[wasm_bindgen(js_name = callBack)]
    pub fn call_back(&mut self, thread: &str) -> Result<bool> {
        self.0.call_back(who(thread)?).map_err(stopped)
    }

    /// Back to the last time that a thread stood at one of the points: which thread, or null and nothing has changed.
    #[wasm_bindgen(js_name = reverseContinue)]
    pub fn back_to(&mut self, points: Vec<String>) -> Result<JsValue> {
        let points = points.iter().map(|p| Ok((vec![], point(p)?))).collect::<Result<Vec<_>>>()?;
        Ok(self.0.back_to(&points).map_err(stopped)?.map_or(JsValue::NULL, |(who, _)| id(who)))
    }

    /// On through what was gone back over, with all that other threads did there, to this thread's next line, as `nextLine`. False:
    /// it doesn't come to one, and the world is at the end of its history.
    #[wasm_bindgen(js_name = replayNextLine)]
    pub fn replay_next_line(&mut self, thread: &str, how: &str, without: Vec<String>) -> Result<bool> {
        self.0.line_on(who(thread)?, how.parse().map_err(|e: String| wrong(e))?, without).map_err(stopped)
    }

    /// The same, to where this thread stands before its next step.
    #[wasm_bindgen(js_name = replayStep)]
    pub fn replay_step(&mut self, thread: &str) -> Result<bool> {
        self.0.step_on(who(thread)?).map_err(stopped)
    }

    #[wasm_bindgen(js_name = replaySteps)]
    pub fn replay_steps(&mut self, steps: f64) -> Result<()> {
        self.0.on_by(steps as u64).map_err(stopped)
    }

    /// On through what was gone back over, to the next time or to its end.
    #[wasm_bindgen(js_name = replayContinue)]
    pub fn replay_continue(&mut self, points: Vec<String>) -> Result<JsValue> {
        let points = points.iter().map(|p| Ok((vec![], point(p)?))).collect::<Result<Vec<_>>>()?;
        Ok(self.0.on_to(&points).map_err(stopped)?.map_or(JsValue::NULL, |(who, _)| id(who)))
    }

    /// Each time from now to the end of the history that a thread stands at one of the points, up to `most`:
    /// `[{steps, thread, name, point, about, calls}]`, where `point` counts from 0. The world stays where it is.
    pub fn hits(&mut self, points: Vec<String>, most: u32) -> Result<JsValue> {
        let points = points.iter().map(|p| Ok((vec![], point(p)?))).collect::<Result<Vec<_>>>()?;
        let mut all = vec![];
        let mut tells = |world: &determino::world::World, t: Who, point: usize, steps: u64| {
            if all.len() >= most as usize {
                return;
            }
            let calls = world.calls(t).into_iter().map(|c| {
                object([
                    ("class", c.class.into()),
                    ("method", c.method.into()),
                    ("line", c.line.into()),
                    ("source", c.source.into()),
                    ("instruction", c.instruction.into()),
                ])
            });
            all.push(object([
                ("steps", (steps as f64).into()),
                ("thread", id(t)),
                ("name", world.thread_name(t).into()),
                ("point", (point as u32).into()),
                ("isGone", world.is_gone(t).into()),
                ("about", world.describe(Step::Thread(t.0, t.1, t.2)).into()),
                ("calls", list(calls)),
            ]));
        };
        self.0.for_each_hit(&points, &mut tells).map_err(stopped)?;
        Ok(list(all))
    }

    /// When each thread ran and what it waited for, over the whole history: `[{thread, name, spans: [{start, end, state}]}]`.
    pub fn timeline(&mut self) -> Result<JsValue> {
        let span = |s: &determino::drive::timeline::Span| {
            object([("start", (s.from as f64).into()), ("end", (s.to as f64).into()), ("state", s.did.name().into())])
        };
        let lanes = self.0.timeline().map_err(stopped)?;
        Ok(list(lanes.into_iter().map(|l| {
            object([("thread", id(l.who)), ("name", l.name.into()), ("spans", list(l.spans.iter().map(span)))])
        })))
    }

    /// The same as text, so many characters wide.
    #[wasm_bindgen(js_name = timelineText)]
    pub fn timeline_text(&mut self, width: usize) -> Result<String> {
        Ok(determino::drive::timeline::chart(&self.0.timeline().map_err(stopped)?, width))
    }

    /// Where the steps of the whole history went, one of every `every` looked at: `[{thread, kind, calls, steps}]`.
    pub fn profile(&mut self, every: f64) -> Result<JsValue> {
        let every = if every >= 1.0 { every as u64 } else { determino::drive::profile::EVERY };
        Ok(list(self.0.profile(every).map_err(stopped)?.steps().into_iter().map(|s| {
            object([
                ("thread", s.thread.into()),
                ("kind", s.kind.into()),
                ("calls", list(s.calls)),
                ("steps", (s.steps as f64).into()),
            ])
        })))
    }

    /// What a debugger shows of the whole history. The options and the answer are JSON.
    pub fn report(&mut self, name: &str, options: &str) -> Result<String> {
        self.0.report(name, options).map_err(stopped)
    }

    /// What was done since the history began, a line for each.
    pub fn script(&self) -> JsValue {
        list(self.0.script().iter().map(Line::to_string))
    }

    /// Does what the lines of a script say.
    pub fn follow(&mut self, lines: Vec<String>) -> Result<()> {
        let lines: Vec<Line> =
            lines.iter().map(|l| l.parse()).collect::<std::result::Result<_, String>>().map_err(wrong)?;
        self.0.run_script(&lines).map_err(stopped)
    }
}

fn named(all: Vec<(String, Value)>) -> JsValue {
    list(all.into_iter().map(|(name, v)| {
        let v = value(v);
        js_sys::Reflect::set(&v, &"name".into(), &name.into()).expect("a plain object");
        v
    }))
}

/// How the threads see a place: `{name, address, isVolatile, inMemory, threads}`.
fn views(v: determino::drive::views::Views) -> JsValue {
    let threads = v.threads.into_iter().map(|t| {
        values::object([
            ("id", id(t.who)),
            ("mayLoad", list(t.may_load.into_iter().map(value))),
            ("stores", list(t.on_its_way.into_iter().map(|v| v.map_or(JsValue::NULL, value)))),
        ])
    });
    values::object([
        ("name", v.name.into()),
        ("address", whole(v.address as i64)),
        ("isVolatile", v.is_volatile.into()),
        ("inMemory", value(v.in_memory)),
        ("threads", list(threads)),
    ])
}

/// What came of a scripted process's call, as `{kind, words}`.
fn worded<W: Into<JsValue>>((kind, words): (&str, Vec<W>)) -> JsValue {
    object([("kind", kind.into()), ("words", list(words))])
}

/// A history that is done again in parts.
#[wasm_bindgen]
pub struct Analysis(determino::drive::Analysis);

#[wasm_bindgen]
impl Analysis {
    /// About so many more steps: true, once all are done.
    pub fn advance(&mut self, steps: f64) -> Result<bool> {
        self.0.advance(steps as u64).map_err(stopped)
    }

    #[wasm_bindgen(getter)]
    pub fn steps(&self) -> f64 {
        self.0.steps() as f64
    }

    #[wasm_bindgen(getter, js_name = totalSteps)]
    pub fn total_steps(&self) -> f64 {
        self.0.total_steps() as f64
    }

    #[wasm_bindgen(getter, js_name = isDone)]
    pub fn is_done(&self) -> bool {
        self.0.is_done()
    }

    /// The world as far as it is, without a history: it has what was noted.
    pub fn world(&self) -> World {
        World(self.0.result())
    }
}
