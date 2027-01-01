//! The world for Java. There is one native method, `Native.ask`: a world's number, a question and its words, and the answer
//! as words. What is pleasant to use is in `../src/main/java`.

use determino::compiler::graph::{About, Choice};
use determino::drive::change::Given;
use determino::drive::history::History;
use determino::drive::profile::Profile;
use determino::drive::world_file::WorldFile;
use determino::drive::{
    empty_machine, java_machine_on, started, toy_machine, Instruction, Java, Settings, Who, COMPONENTS,
};
use determino::drive::{
    Analysis, Argument, Asked, Back, Due, Ended, FileSyscall, HeapObject, Pending, Point, Run, Told, Value, Wanted,
};
use determino::guest::scripted::{Call, CallResult};
use determino::guest::Stop;
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::net::ip::Ip;
use determino::net::sockets::Address;
use determino::os::clock::parse_time;
use determino::world::{Step, World};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::jlong;
use jni::EnvUnowned;
use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};

/// The worlds by their numbers: a number that Java kept too long finds none, and nothing else goes wrong.
/// Each by its number. A number is never given twice: whoever still has a closed world's is told so.
static WORLDS: Mutex<BTreeMap<i64, Arc<Mutex<History>>>> = Mutex::new(BTreeMap::new());

/// Histories that are done again in parts. Their numbers are none of a world's.
static ANALYSES: Mutex<BTreeMap<i64, Arc<Mutex<Analysis>>>> = Mutex::new(BTreeMap::new());

fn profile_words(profile: &Profile) -> Vec<String> {
    let words = |s: determino::drive::profile::Steps| {
        [s.thread, s.kind.into(), s.steps.to_string(), s.calls.len().to_string()].into_iter().chain(s.calls)
    };
    profile.steps().into_iter().flat_map(words).collect()
}

/// Those of the worlds whose runs are profiled.
static PROFILES: Mutex<BTreeMap<i64, Profile>> = Mutex::new(BTreeMap::new());
static MADE: AtomicI64 = AtomicI64::new(0);
/// Reading a JDK takes a moment, so each is read once.
static JDKS: Mutex<Option<HashMap<String, Image>>> = Mutex::new(None);

/// Why there is no answer: not modelled, or asked wrongly.
enum Failure {
    NotModelled(String),
    /// The program used memory outside the heap wrongly.
    NativeMemory(String),
    Wrong(String),
}

impl From<Stop> for Failure {
    fn from(s: Stop) -> Failure {
        if s.is_an_error_of_the_program() {
            return Failure::NativeMemory(s.0);
        }
        Failure::NotModelled(s.0)
    }
}

impl From<String> for Failure {
    fn from(s: String) -> Failure {
        Failure::Wrong(s)
    }
}

impl From<&str> for Failure {
    fn from(s: &str) -> Failure {
        Failure::Wrong(s.into())
    }
}

/// What a panic left is as it was before the step that it came of, or is asked again and says so again.
fn locked<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn keep(w: History) -> Vec<String> {
    let number = MADE.fetch_add(1, Ordering::Relaxed);
    locked(&WORLDS).insert(number, Arc::new(Mutex::new(w)));
    vec![number.to_string()]
}

fn jdk(home: &str) -> Result<Image, String> {
    let mut all = locked(&JDKS);
    let all = all.get_or_insert_with(HashMap::new);
    if let Some(i) = all.get(home) {
        return Ok(i.clone());
    }
    let image = if home.is_empty() { Image::of_this_computer()? } else { Image::of(Path::new(home))? };
    all.insert(home.into(), image.clone());
    Ok(image)
}

fn number<T: std::str::FromStr>(s: &str) -> Result<T, Failure> {
    s.parse().map_err(|_| Failure::Wrong(format!("not a number that fits here: {s:?}")))
}

fn who(s: &str) -> Result<Who, Failure> {
    match s.split('/').collect::<Vec<_>>()[..] {
        [m, p, t] => Ok((number(m)?, number(p)?, number(t)?)),
        _ => Err(Failure::Wrong(format!("not a thread: {s:?}"))),
    }
}

fn threads(s: &str) -> Result<Vec<Who>, Failure> {
    s.split(' ').filter(|t| !t.is_empty()).map(who).collect()
}

fn thread_id(who: Who) -> String {
    format!("{}/{}/{}", who.0, who.1, who.2)
}

fn value_words(v: Value) -> [String; 2] {
    let (kind, v) = match v {
        Value::Truth(b) => ("truth", b.to_string()),
        Value::Char(c) => ("char", c.to_string()),
        Value::Whole(n) => ("whole", n.to_string()),
        Value::Float(f) if f.is_infinite() => ("float", if f > 0.0 { "Infinity" } else { "-Infinity" }.into()),
        Value::Float(f) => ("float", f.to_string()),
        Value::Reference(r) => ("reference", r.to_string()),
    };
    [kind.into(), v]
}

/// Its name, address, whether it is volatile, and what is in memory; then of each thread how many values it may load and how many
/// stores it has on their way, and these: without a kind if it isn't known.
fn views_words(v: determino::drive::views::Views) -> Vec<String> {
    let mut words = vec![v.name, v.address.to_string(), v.is_volatile.to_string()];
    words.extend(value_words(v.in_memory));
    for t in v.threads {
        words.extend([thread_id(t.who), t.may_load.len().to_string(), t.on_its_way.len().to_string()]);
        let all = t.may_load.into_iter().map(Some).chain(t.on_its_way);
        words.extend(all.flat_map(|v| v.map_or(Default::default(), value_words)));
    }
    words
}

/// As text whose characters are the bytes.
fn as_text(bytes: &[u8]) -> String {
    bytes.iter().map(|b| *b as char).collect()
}

fn as_bytes(text: &str) -> Vec<u8> {
    text.chars().map(|c| c as u8).collect()
}

/// A value that a script gives: its kind and itself.
fn given(words: &[&str]) -> Result<Given, Failure> {
    let [kind, v] = words else { return Err("a kind and a value".into()) };
    Ok(Given::Value(match *kind {
        "truth" => Value::Truth(*v == "true"),
        "whole" => Value::Whole(number(v)?),
        "float" => Value::Float(number(v)?),
        "reference" => Value::Reference(number(v)?),
        "bytes" => return Ok(Given::Bytes(as_bytes(v))),
        _ => return Ok(Given::Text(v.to_string())),
    }))
}

fn argument_words(a: Argument) -> [String; 2] {
    match a {
        Argument::Value(v) => value_words(v),
        Argument::Struct(b) => ["bytes".into(), as_text(&b)],
    }
}

/// What a thread asks of a script that has the code of a native library, and what the script does in its place.
fn native(w: &mut World, who: Who, what: &str, words: &[&str]) -> Result<Vec<String>, Failure> {
    let done = |()| vec![];
    Ok(match (what, words) {
        // First what is asked, then how a call of Java's ended, then the object and the arguments.
        ("call", _) => {
            let Some(c) = w.native_call(who) else { return Ok(vec![]) };
            let (kind, library) = match c.asked {
                Asked::Method => ("method", String::new()),
                Asked::Function { library } => ("function", library),
                Asked::Symbol { library } => ("symbol", library),
            };
            let (ended, back) = match c.back {
                None => ("", [String::new(), String::new()]),
                Some(Back::Returned(a)) => ("returned", argument_words(a)),
                Some(Back::Threw(e)) => ("threw", value_words(Value::Reference(e))),
            };
            [kind.into(), library, c.class, c.method, c.descriptor, ended.into()]
                .into_iter()
                .chain(back)
                .chain([c.on.to_string()])
                .chain(c.arguments.into_iter().flat_map(argument_words))
                .collect()
        }
        ("invoke", [method, stub, arguments @ ..]) => {
            let arguments = arguments.chunks(2).map(given).collect::<Result<Vec<_>, _>>()?;
            match *method {
                "" => w.native_calls_stub(who, number(stub)?, arguments)?,
                m => w.native_calls_method(who, m, arguments)?,
            }
            done(())
        }
        ("has", [has]) => done(w.native_has(who, has.parse().ok())?),
        ("errno", [n]) => vec![w.native_sets_errno(who, number(n)?)?.to_string()],
        ("returns", value) => done(w.native_returns(who, given(value)?)?),
        ("throws", [class, message @ ..]) => {
            done(w.native_throws(who, class, message.first().map(|m| m.to_string()))?)
        }
        ("rethrows", [exception]) => done(w.native_rethrows(who, number(exception)?)?),
        ("loads", [at, count]) => vec![as_text(&w.native_loads(who, number(at)?, number(count)?)?)],
        ("stores", [at, bytes]) => done(w.native_stores(who, number(at)?, as_bytes(bytes))?),
        ("allocates", [size]) => vec![w.native_allocates(who, number(size)?)?.to_string()],
        ("frees", [at]) => done(w.native_frees(who, number(at)?)?),
        _ => return Err(Failure::Wrong(format!("nobody knows what {what:?} of native code is"))),
    })
}

/// C2 compiles a method from this instruction on; how is said in words of the form `about=way`, or `about:text=way` for the
/// choices with this text. The last that fits counts. Gives the number, and all choices as text.
fn compile(w: &mut World, of: (u32, u32), method: u32, at: u32, ways: &[&str]) -> Result<Vec<String>, Failure> {
    let mut wanted = vec![];
    for way in ways {
        let (what, n) = way.rsplit_once('=').ok_or(format!("not about=way: {way:?}"))?;
        let (about, text) = what.split_once(':').unwrap_or((what, ""));
        if About::named(about).is_none() {
            return Err(Failure::Wrong(format!("nothing is chosen about {about:?}")));
        }
        wanted.push((About::named(about), text, number::<u32>(n)?));
    }
    let way = |c: &Choice| {
        let fits = wanted.iter().rev().find(|w| w.0 == Some(c.about) && c.what.contains(w.1));
        fits.map_or(0, |w| w.2)
    };
    let number = w.number_for(of, method, at, way)?;
    w.must_step(Step::Compile(of.0, of.1, method, at, number))?;
    let made = w.jvm(of.0, of.1).into_iter().flat_map(|j| j.compiled_of(method)).filter(|c| c.1.entry == at);
    let made = made.map(|c| c.1).filter(|c| c.number == number).last();
    let choices = made.into_iter().flat_map(|c| &c.choices);
    let choices = choices.map(|c| format!("{} {} of {}: {}", c.about, c.taken, c.of, c.what));
    Ok([number.to_string()].into_iter().chain(choices).collect())
}

fn method(w: &World, of: (u32, u32), name: &str) -> Result<u32, Failure> {
    match &w.methods_named(of, name)[..] {
        [one] => Ok(one.0),
        all => Err(Failure::Wrong(format!("there are {} methods {name}", all.len()))),
    }
}

/// Its settings are words of the form `name=value`.
fn java(w: &mut World, words: &[&str]) -> Result<Vec<String>, Failure> {
    let [files, main, settings @ ..] = words else { return Err("files and a main class".into()) };
    let pairs: Vec<_> = settings.iter().filter_map(|s| s.split_once('=')).collect();
    let of = |name: &str| pairs.iter().find(|p| p.0 == name).map(|p| p.1);
    let all = |name: &str| pairs.iter().filter(|p| p.0 == name).map(|p| p.1.to_string()).collect::<Vec<_>>();
    let memory = of("memory").unwrap_or("plain");
    let memory = Memory::named(memory).ok_or(format!("there is no memory {memory}"))?;
    let name = of("name").map_or(format!("m{}", w.machines.len()), String::from);
    let jdk = jdk(of("jdk").unwrap_or(""))?;
    let mut m = java_machine_on(jdk, &name, memory, &PathBuf::from(files), of("class_path"), main)?;
    let quirk = |q: String| {
        let (name, on) = q.split_once(':').ok_or("a quirk, and whether it is on")?;
        Ok::<_, Failure>((name.to_string(), on == "true"))
    };
    let settings = Settings {
        jvm: of("jvm").map(String::from),
        pace: of("pace").map(number).transpose()?,
        start_time: of("start_time").map(parse_time).transpose()?,
        // No two machines draw the same random numbers.
        seed: of("seed").map(number).transpose()?.or(Some(w.machines.len() as u64).filter(|n| *n > 0)),
        stack: number(of("stack").unwrap_or("0"))?,
        heap: number(of("heap").unwrap_or("0"))?,
        collects: of("gc").map(|on| on == "true"),
        disk: of("disk").map(String::from),
        bits: of("bits").map(number).transpose()?,
        ipv6: of("ipv6") == Some("true"),
        processors: of("processors").map(number).transpose()?,
        user: of("user").map(number).transpose()?,
        working_directory: of("working_directory").map(Into::into),
        options: all("option"),
        arguments: all("argument"),
        environment: all("environment"),
        quirks: all("quirk").into_iter().map(quirk).collect::<Result<_, _>>()?,
    };
    settings.apply(&mut m)?;
    let m = if of("start") == Some("false") { m } else { started(m)? };
    Ok(vec![w.add(m).to_string()])
}

/// What came of a call: what it is, and itself. Nothing: it is still to come.
fn result_words(result: Option<CallResult>) -> Vec<String> {
    let Some((kind, words)) = result.map(CallResult::words) else { return vec![] };
    [kind.to_string()].into_iter().chain(words).collect()
}

/// Another JVM on a machine, the same way. Gives machine and process.
fn java_on(w: &mut World, m: u32, words: &[&str]) -> Result<Vec<String>, Failure> {
    let [main, settings @ ..] = words else { return Err("a main class".into()) };
    let pairs: Vec<_> = settings.iter().filter_map(|s| s.split_once('=')).collect();
    let of = |name: &str| pairs.iter().find(|p| p.0 == name).map(|p| p.1);
    let all = |name: &str| pairs.iter().filter(|p| p.0 == name).map(|p| p.1.to_string()).collect::<Vec<_>>();
    let java = Java {
        main,
        class_path: of("class_path"),
        files: of("files").map(Path::new),
        arguments: all("argument"),
        options: all("option"),
        environment: Some(all("environment")).filter(|e| !e.is_empty()),
        seed: of("seed").map(number).transpose()?,
        stack: number(of("stack").unwrap_or("0"))?,
        heap: number(of("heap").unwrap_or("0"))?,
    };
    let p = w.add_jvm(m, &java, of("start") != Some("false"))?;
    Ok(vec![format!("{m}/{p}")])
}

/// Whether somebody has interrupted the Java thread that is here. It stays interrupted.
fn is_interrupted() -> jni::errors::Result<bool> {
    jni::JavaVM::singleton()?.attach_current_thread(|env| {
        let (name, signature) = (jni::jni_str!("currentThread"), jni::jni_sig!("()Ljava/lang/Thread;"));
        let thread = env.call_static_method(jni::jni_str!("java/lang/Thread"), name, signature, &[])?.l()?;
        env.call_method(&thread, jni::jni_str!("isInterrupted"), jni::jni_sig!("()Z"), &[])?.z()
    })
}

fn run(w: &mut History, words: &[&str], profile: Option<&mut Profile>) -> Result<Vec<String>, Failure> {
    let [hold, hold_named, only, policy, most, time, since, drift, uses_up_time, arrives, disk, past, fails, fault, points @ ..] =
        words
    else {
        return Err("how to run".into());
    };
    let all = points_of(points)?;
    let (hold, only) = (threads(hold)?, threads(only)?);
    let (time, arrives, disk) = (number(time)?, *arrives == "true", *disk == "true");
    let run = Run {
        hold,
        // A line for each: no pattern has an end of line in it.
        hold_named: hold_named.lines().map(String::from).collect(),
        only,
        points: all,
        // `-`: the world's own.
        policy: w.chosen_policy(Some(*policy).filter(|p| *p != "-"))?,
        most: number(most)?,
        time,
        since: since.split_whitespace().map(number).collect::<Result<_, _>>()?,
        drift: drift.split_whitespace().map(number).collect::<Result<_, _>>()?,
        uses_up_time: *uses_up_time == "true",
        arrives,
        disk,
        past: threads(past)?,
        ends_blocked: true,
        // Which call has this fault, from 1; 0: none, and the calls are only told of. Empty: they aren't.
        calls: !fails.is_empty(),
        fails: if fails.is_empty() { None } else { Some((number(fails)?, fault.parse()?)) },
        asked: vec![],
    };
    let mut told = Told::default();
    w.set_stop_check(Some(Box::new(|| is_interrupted().unwrap_or(false))));
    let did = w.run_told(&run, profile, &mut told);
    w.set_stop_check(None);
    let (ended, n) = did?;
    let (reason, who, point) = match ended {
        Ended::At(who, i) => ("reached", thread_id(who), i.to_string()),
        Ended::Rests => ("idle", String::new(), String::new()),
        Ended::Blocked => ("blocked", String::new(), String::new()),
        Ended::Native(who) => ("native_call", thread_id(who), String::new()),
        Ended::Scripted(who) => ("scripted", thread_id(who), String::new()),
        Ended::Long => ("limit", String::new(), String::new()),
        Ended::Interrupted => ("interrupted", String::new(), String::new()),
        Ended::Time => ("time", String::new(), String::new()),
    };
    let spinning = if ended == Ended::Long { w.spinning(&run, &told) } else { vec![] };
    let calls: Vec<String> = std::mem::take(&mut told.calls).into_iter().flat_map(call_words).collect();
    // The time is that of the machine whose clock went furthest; then how many words the calls have,
    // they, and each thread that had steps, and how many.
    let nanoseconds = told.nanoseconds.iter().max().copied().unwrap_or(0);
    let by_thread = told.threads.into_iter().flat_map(|(who, n)| [thread_id(who), n.to_string()]);
    // A line for each, of a run that came to no point.
    let diagnostics =
        if reason == "reached" { String::new() } else { [w.diagnostics(&run), spinning].concat().join("\n") };
    Ok([reason.into(), n.to_string(), nanoseconds.to_string(), who, point, diagnostics, calls.len().to_string()]
        .into_iter()
        .chain(calls)
        .chain(by_thread)
        .collect())
}

/// A system call: the thread, what it does, to which file, the other path, the size, where, and the errors it can have.
fn call_words(call: FileSyscall) -> [String; 7] {
    let FileSyscall { who, change, place, errors } = call;
    let full = (change.pages > 0).then_some("disk_full");
    let errors = errors.into_iter().chain(full).collect::<Vec<_>>().join(" ");
    let (to, place) = (change.to.unwrap_or_default(), place.unwrap_or_default());
    [thread_id(who), change.does.into(), change.path, to, change.size.to_string(), place, errors]
}

/// Of each point: its threads, how many words it has, and these.
fn points_of(words: &[&str]) -> Result<Vec<(Vec<Who>, Point)>, Failure> {
    let (mut all, mut rest) = (Vec::new(), words);
    while let [of, n, more @ ..] = rest {
        let n = number::<usize>(n)?.min(more.len());
        all.push((threads(of)?, Point::parse(&more[..n])?));
        rest = &more[n..];
    }
    Ok(all)
}

/// What the thread would touch if it went on alone from here to one of the points, in a copy of the world: which point
/// it reached, the steps, and of each value or monitor the address, the name, how often it was loaded, stored and used
/// as a monitor, and where first.
fn touches(w: &World, who: Who, most: u64, points: &[&str]) -> Result<Vec<String>, Failure> {
    let points: Vec<Point> = points_of(points)?.into_iter().map(|p| p.1).collect();
    let mut world = w.clone();
    let (reached, n, all) = world.run_touching(who, &points, most)?;
    let shown = |t: determino::drive::Touch| {
        let first = world.touch_shown((who.0, who.1), &t).unwrap_or_default();
        [t.at.to_string(), t.name, t.loads.to_string(), t.stores.to_string(), t.monitor.to_string(), first]
    };
    let reached = reached.map_or(String::new(), |i| i.to_string());
    Ok([reached, n.to_string()].into_iter().chain(all.into_iter().flat_map(shown)).collect())
}

fn thing(t: HeapObject) -> Vec<String> {
    match t {
        HeapObject::Text(t) => vec!["text".into(), "java.lang.String".into(), t],
        HeapObject::Class(name) => vec!["class".into(), "java.lang.Class".into(), name],
        HeapObject::Array(class, length, all) => ["array".into(), class, length.to_string()]
            .into_iter()
            .chain(all.into_iter().flat_map(value_words))
            .collect(),
        HeapObject::Object(class, all) => {
            let one = |(name, v)| {
                let [kind, v] = value_words(v);
                [name, kind, v]
            };
            ["object".into(), class].into_iter().chain(all.into_iter().flat_map(one)).collect()
        }
    }
}

fn call(c: determino::drive::Call) -> Vec<String> {
    let some = |n: Option<u16>| n.map_or(String::new(), |n| n.to_string());
    let loader = c.loader.map_or(String::new(), |n| n.to_string());
    let numbers = |all: Vec<i64>| all.iter().map(i64::to_string).collect::<Vec<_>>().join(" ");
    let names = c.names.iter().map(|(name, slot)| format!("{slot} {name}")).collect::<Vec<_>>().join("\n");
    let (locals, operands) = (numbers(c.locals), numbers(c.operands));
    vec![
        c.class,
        c.method,
        c.descriptor,
        some(c.line),
        some(c.bytecode),
        c.instruction,
        locals,
        operands,
        names,
        loader,
    ]
}

const NO_TERMINAL: &str = "the console is not a terminal: call setTerminal first";

fn answer(world: i64, what: &str, words: &[&str]) -> Result<Vec<String>, Failure> {
    match (what, words) {
        ("new", _) => return Ok(keep(World::default().into())),
        ("use expression compiler", [jar]) => {
            let jar = std::fs::read(jar).map_err(|e| Failure::Wrong(format!("{jar}: {e}")))?;
            determino::drive::expressions::use_expression_compiler(jar);
            return Ok(vec![]);
        }
        ("fromFile", [path, over]) => {
            let mut file = WorldFile::read(path.as_ref(), over)?;
            let policy = std::mem::take(&mut file.policy);
            let home = |home: Option<&Path>| jdk(&home.map(|h| h.to_string_lossy()).unwrap_or_default());
            let mut h: History = World::default().into();
            for m in file.build(home).map_err(|e| format!("{path}: {e}"))? {
                h.add(m);
            }
            h.set_policy(policy);
            return Ok(keep(h));
        }
        ("load", [path]) => return Ok(keep(History::load(path.as_ref())?)),
        ("components", _) => return Ok(COMPONENTS.iter().map(|c| c.to_string()).collect()),
        _ => (),
    }
    let found = |n: i64| locked(&WORLDS).get(&n).cloned().ok_or(Failure::Wrong("this world is closed".into()));
    let analysis = locked(&ANALYSES).get(&world).cloned();
    if let Some(a) = analysis {
        let a = &mut *locked(&a);
        return Ok(match (what, words) {
            ("close", _) => {
                locked(&ANALYSES).remove(&world);
                vec![]
            }
            ("advance", [steps]) => vec![a.advance(number(steps)?)?.to_string()],
            ("progress", _) => vec![a.steps().to_string(), a.total_steps().to_string()],
            ("result", _) => keep(a.result()),
            _ => return Err(Failure::Wrong(format!("an analysis has no {what}"))),
        });
    }
    let mine = found(world)?;
    match (what, words) {
        ("close", _) => {
            locked(&WORLDS).remove(&world);
            locked(&PROFILES).remove(&world);
            return Ok(vec![]);
        }
        // Not both locked at once: two threads could each hold one.
        ("same", [other]) => {
            let other = locked(&*found(number(other)?)?).clone();
            return Ok(vec![(*locked(&mine).world() == *other.world()).to_string()]);
        }
        ("copy", _) => {
            let copy = locked(&mine).clone();
            return Ok(keep(copy));
        }
        // What differs from an earlier copy: as JSON, and in lines.
        ("changes", [before]) => {
            let before = locked(&*found(number(before)?)?).clone();
            let changes = locked(&mine).changes_since(&before);
            return Ok(vec![changes.json(), changes.shown()]);
        }
        _ => (),
    }
    let w = &mut *locked(&mine);
    // Whoever asks about a machine names it first.
    let of_machine = |w: &World, m: &str| {
        let m: u32 = number(m)?;
        if (m as usize) < w.machines.len() {
            Ok(m)
        } else {
            Err(Failure::Wrong(format!("there is no machine {m}")))
        }
    };
    let of_process = |w: &World, of: &str| {
        let (m, p) = of.split_once('/').ok_or("machine/process")?;
        let (m, p) = (of_machine(w, m)?, number::<u32>(p)?);
        let none = || Failure::Wrong(format!("there is no process {p} on machine {m} since it was switched on"));
        ((p as usize) < w.machines[m as usize].processes.len()).then_some((m, p)).ok_or_else(none)
    };
    let truth = |b: bool| vec![b.to_string()];
    let step = |s: &str| s.parse::<Step>().map_err(Failure::Wrong);
    Ok(match (what, words) {
        ("java", _) => java(w, words)?,
        ("toy", [name, memory, program]) => {
            let memory = Memory::named(memory).ok_or(format!("there is no memory {memory}"))?;
            vec![w.add(toy_machine(name, memory, program)).to_string()]
        }
        ("machines", _) => vec![w.machines.len().to_string()],
        ("lossy", [lossy]) => {
            w.network.lossy = *lossy == "true";
            vec![]
        }
        ("addresses", [name, all @ ..]) => {
            let all: Vec<_> = all.iter().map(|a| a.to_string()).collect();
            w.set_addresses(name, &all).map_err(Failure::Wrong)?;
            vec![]
        }
        ("save", [path]) => {
            w.save(path.as_ref())?;
            vec![]
        }
        ("can", _) => w.can()?.iter().map(Step::to_string).collect(),
        ("step", [s]) => truth(w.step(step(s)?)?),
        ("tick", [m, nanoseconds]) => {
            let m: u32 = number(m)?;
            let counter = &w.machines.get(m as usize).ok_or("no such machine")?.counter;
            let cycles = counter.cycles_of(number(nanoseconds)?);
            truth(w.step(Step::Tick(m, cycles))?)
        }
        // From now on the wall clock says this.
        ("set wall clock", [m, time]) => {
            let m: u32 = number(m)?;
            w.machines.get(m as usize).ok_or("no such machine")?;
            let by = parse_time(time)? - w.clock(m).wall_clock;
            truth(w.step(Step::Set(m, by))?)
        }
        // Machine, nanoseconds, kind, thread, words: of each that waits for a clock.
        ("pending", _) => {
            let words = |p: Pending| {
                let thread = if let Due::Thread(who) = p.due { thread_id(who) } else { String::new() };
                let nanoseconds = w.nanoseconds(p.machine, p.cycles).to_string();
                [p.machine.to_string(), nanoseconds, p.due.name().into(), thread, w.describe_pending(&p)]
            };
            w.pending()?.into_iter().flat_map(words).collect()
        }
        ("ticks to next", _) => w.ticks_to_next()?.iter().map(Step::to_string).collect(),
        ("describe", [s]) => vec![w.describe(step(s)?)],
        ("state", [path, depth]) => {
            vec![w.state(path, number(depth)?).map_err(Failure::Wrong)?.to_string()]
        }
        ("rest", _) => {
            let rest = w.rest()?;
            let kind = rest.kind().to_string();
            let (threads, steps) = rest.parts();
            let threads = threads.into_iter().map(thread_id).collect::<Vec<_>>().join(" ");
            [kind, threads].into_iter().chain(steps.iter().map(Step::to_string)).collect()
        }
        ("rest shown", _) => vec![w.rest_shown()?],
        ("record history", [on]) => {
            let on = *on == "true";
            if w.is_kept() != on {
                w.set_recording(on);
            }
            vec![]
        }
        ("records history", _) => truth(w.is_kept()),
        ("steps done", _) => vec![w.steps_done().to_string()],
        ("undo", _) => truth(w.undo()?),
        // The thread is three numbers, or empty.
        ("bookmark", [name, note, thread]) => {
            let thread = if thread.is_empty() { None } else { Some(who(thread)?) };
            w.bookmark(name, note, thread)?;
            vec![]
        }
        ("bookmarks", _) => {
            let words = |b: &determino::drive::history::Bookmark| {
                [b.name.clone(), b.step.to_string(), b.note.clone(), b.thread.map(thread_id).unwrap_or_default()]
            };
            w.bookmarks().iter().flat_map(words).collect()
        }
        ("go to bookmark", [name]) => truth(w.go_to_bookmark(name)?),
        ("delete bookmark", [name]) => truth(w.delete_bookmark(name)),
        ("redo", _) => truth(w.redo()?),
        ("reverse steps", [n]) => {
            w.back_by(number(n)?)?;
            vec![]
        }
        ("replay steps", [n]) => {
            w.on_by(number(n)?)?;
            vec![]
        }
        // To a point, back or on: the thread that stands there, if any does.
        ("reverse continue", points) => {
            w.back_to(&points_of(points)?)?.map(|(t, _)| thread_id(t)).into_iter().collect()
        }
        ("replay continue", points) => w.on_to(&points_of(points)?)?.map(|(t, _)| thread_id(t)).into_iter().collect(),
        ("reverse line", [t]) => truth(w.line_back(who(t)?)?),
        ("reverse line into", [t]) => truth(w.line_back_into(who(t)?, vec![])?),
        ("reverse step", [t]) => truth(w.step_back(who(t)?)?),
        ("reverse out", [t]) => truth(w.call_back(who(t)?)?),
        ("replay line", [t, goes]) => truth(w.line_on(who(t)?, goes.parse()?, vec![])?),
        ("replay step", [t]) => truth(w.step_on(who(t)?)?),
        // This thread alone, to where the source goes on.
        // With how deep it was and at which line, if it goes on after a native method that the script did.
        ("next line", [t, goes, from @ ..]) => {
            let t = who(t)?;
            let mut next = w.next_line(t, goes.parse()?, vec![]).ok_or("the thread is in no method")?;
            if let (Point::Next { deep, line, .. }, [was_deep, at]) = (&mut next, from) {
                (*deep, *line) = (number(was_deep)?, at.parse().ok());
            }
            let Point::Next { deep, line, .. } = next.clone() else { unreachable!("it is that point") };
            let run =
                Run { points: vec![(vec![t], next)], only: vec![t], time: 0, most: 1_000_000_000, ..Run::default() };
            match w.run(&run)?.0 {
                Ended::Native(_) => {
                    vec!["native".into(), deep.to_string(), line.map_or(String::new(), |l| l.to_string())]
                }
                ended => truth(matches!(ended, Ended::At(..))),
            }
        }
        ("plays library", [p, name]) => {
            let of = of_process(w, p)?;
            w.plays_library(of, name)?;
            vec![]
        }
        ("native", [t, what, words @ ..]) => native(w, who(t)?, what, words)?,
        ("waiting", [t]) => vec![w.pending_store_count(who(t)?).to_string()],
        // Where the first element of an array is, how many bytes each has, and how many there are.
        ("array", [p, at]) => {
            let (m, p) = of_process(w, p)?;
            let found = w.jvm(m, p).and_then(|j| j.array_at(number(at).ok()?));
            found.map_or(vec![], |(first, each, n)| vec![first.to_string(), each.to_string(), n.to_string()])
        }
        ("policy", []) => vec![w.policy().to_string()],
        ("set policy", [words]) => {
            w.set_policy(words.parse()?);
            vec![]
        }
        ("observe", [on]) => {
            w.observe(*on == "true");
            vec![]
        }
        ("detect races", [on]) => {
            w.detect_races(*on == "true");
            vec![]
        }
        ("detect races in", packages) => {
            w.detect_races_in(&packages.iter().map(|p| p.to_string()).collect::<Vec<_>>());
            vec![]
        }
        // Before each `exclusive` are the names of a group.
        ("detect races with", words) => {
            let (mut packages, mut groups, mut names) = (vec![], vec![], vec![]);
            for word in words {
                match word.split_once(' ') {
                    Some(("package", p)) => packages.push(p.to_string()),
                    Some(("call", c)) => names.push(c.to_string()),
                    _ if *word == "exclusive" => groups.push(std::mem::take(&mut names)),
                    _ => (),
                }
            }
            w.detect_races_in(&packages);
            if words.contains(&"through locks") {
                w.detect_races_through_locks();
            }
            if !groups.is_empty() {
                w.detect_races_of_calls(groups);
            }
            vec![]
        }
        // Of each race: the value, how often, and twice the thread, its name, what it did, where, and the step.
        ("races" | "races through locks", _) => {
            let again = if w.is_kept() { Some(w.with_races(what != "races")?) } else { None };
            let w = again.as_ref().unwrap_or(w.world());
            let access = |of: (u32, u32), a: &determino::drive::Access| {
                let name = w.name_then(a.origin).unwrap_or_default();
                let step = a.origin.step.to_string();
                [thread_id(a.origin.who), name, a.op().into(), w.access_shown(of, a), step]
            };
            let words = |r: &determino::drive::Race| {
                let accesses = [access(r.of, &r.first), access(r.of, &r.second)];
                [r.name.clone(), r.times.to_string()].into_iter().chain(accesses.into_iter().flatten())
            };
            match what {
                "races" => w.races().iter().flat_map(words).collect(),
                _ => w.races_through_locks().into_iter().flat_map(words).collect(),
            }
        }
        // Of each access: the value, the thread, its name, what it did, where, the step's number, what it loaded and what it
        // stored, each after a `=` or empty for nothing, and whether the load was stale.
        ("access log", places) => {
            let places = places.iter().map(|p| Point::of_place(p)).collect::<Result<Vec<_>, _>>().map_err(Stop)?;
            let text = |t: Option<String>| t.map_or(String::new(), |t| format!("={t}"));
            let words = |a: determino::drive::LoggedAccess| {
                let (who, step) = (thread_id(a.origin.who), a.origin.step.to_string());
                [
                    a.place,
                    who,
                    a.name,
                    a.kind.into(),
                    a.location,
                    step,
                    text(a.loaded),
                    text(a.stored),
                    a.is_stale.to_string(),
                ]
            };
            w.access_log(&places)?.into_iter().flat_map(words).collect()
        }
        ("analyze", what) => {
            let (places, names): (Vec<&str>, Vec<&str>) = what.iter().partition(|w| w.starts_with("at "));
            let places = places.iter().map(|w| Point::of_place(&w[3..])).collect::<Result<_, _>>().map_err(Stop)?;
            let wanted = Wanted::of(&names, places).map_err(Stop)?;
            let analysis = w.analyze(&wanted)?;
            let number = MADE.fetch_add(1, Ordering::Relaxed);
            locked(&ANALYSES).insert(number, Arc::new(Mutex::new(analysis)));
            vec![number.to_string()]
        }
        // Of each: the object, whether it is a release, the call as in "races", and the earlier one or empty words.
        ("unpaired calls", [acquire, release]) => {
            let access = |c: Option<determino::drive::PairedCall>| match c {
                Some(c) => [thread_id(c.origin.who), c.thread, "call".into(), c.location, c.origin.step.to_string()],
                None => Default::default(),
            };
            let words = |c: determino::drive::UnpairedCall| {
                let mut all = vec![c.object, c.is_release.to_string()];
                all.extend(access(Some(c.call)));
                all.extend(access(c.earlier));
                all
            };
            w.unpaired_calls(acquire, release)?.into_iter().flat_map(words).collect()
        }
        // Of each: the file, the change to it as in "races", where the output went, that one in the same way, and how often.
        ("unsynced outputs", _) => {
            let words = |o: determino::drive::UnsyncedOutput| {
                let access = |origin: determino::drive::Origin, does: &str, at: String| {
                    [thread_id(origin.who), o.thread.clone(), does.to_string(), at, origin.step.to_string()]
                };
                let (wrote, sent) = (access(o.written, "write", o.written_at), access(o.sent, "write", o.sent_at));
                let mut all = vec![o.path, o.does.to_string()];
                all.extend(wrote);
                all.push(o.to);
                all.extend(sent);
                all.push(o.times.to_string());
                all
            };
            w.unsynced_outputs()?.into_iter().flat_map(words).collect()
        }
        // Of each: the thread that waits, on what, where; and who notified, as in "races".
        ("missed notifications", [all]) => {
            let words = |n: determino::drive::MissedNotification| {
                let by = [thread_id(n.origin.who), n.notified_by, n.does.into(), n.location, n.origin.step.to_string()];
                [thread_id(n.who), n.on, n.waits_at].into_iter().chain(by).collect::<Vec<_>>()
            };
            w.missed_notifications(*all == "true")?.into_iter().flat_map(words).collect()
        }
        // Of each inversion: how many threads, the common lock or nothing, how often; and of each thread two locks, each with where
        // it was taken as in "races", and the calls on a line each.
        ("lock order inversions", _) => {
            let mut words = vec![];
            for i in w.lock_inversions(true)? {
                words.extend([i.acquisitions.len().to_string(), i.guard.unwrap_or_default(), i.times.to_string()]);
                for n in i.acquisitions {
                    for t in [n.held, n.acquired] {
                        let step = t.origin.step.to_string();
                        words.extend([
                            t.lock,
                            thread_id(t.origin.who),
                            n.thread.clone(),
                            "acquire".into(),
                            t.location,
                            step,
                        ]);
                        words.push(t.stack.join("\n"));
                    }
                }
            }
            words
        }
        // Of all that is open: its process and number, what it is, who opened it as in "races", three flags, and the calls on a line each.
        ("leaked files", _) => {
            let words = |f: determino::drive::LeakedFile| {
                let is = [f.has_ended, f.is_reachable, f.is_jdks].map(|is| is.to_string());
                let step = f.opened.step.to_string();
                let stack = f.stack().join("\n");
                let of = format!("{}/{}", f.of.0, f.of.1);
                let opened = [thread_id(f.opened.who), f.thread, "open".into(), f.location, step];
                [of, f.descriptor.to_string(), f.kind.into(), f.name].into_iter().chain(opened).chain(is).chain([stack])
            };
            w.leaked_files(true)?.into_iter().flat_map(words).collect()
        }
        // Of each load that missed a store: the value, the load as in "races" and what it gave, the store and what it stored, and how often.
        ("stale loads", _) => {
            let access = |a: &determino::drive::LoggedAccess| {
                [thread_id(a.origin.who), a.name.clone(), a.kind.into(), a.location.clone(), a.origin.step.to_string()]
            };
            let words = |s: determino::drive::StaleLoad| {
                let (loaded, stored) = (s.load.loaded.clone(), s.store.stored.clone());
                [s.name]
                    .into_iter()
                    .chain(access(&s.load))
                    .chain(loaded)
                    .chain(access(&s.store))
                    .chain(stored)
                    .chain([s.times.to_string()])
            };
            w.stale_loads()?.into_iter().flat_map(words).collect()
        }
        ("report", [name, options]) => vec![w.report(name, options)?],
        // As text of this width, and then of each span the thread and its name, the steps, and the state.
        ("timeline", [width]) => {
            let lanes = w.timeline()?;
            let mut words = vec![determino::drive::timeline::chart(&lanes, number(width)?)];
            for l in lanes {
                let of = |s: &determino::drive::timeline::Span| {
                    let name = l.name.clone().unwrap_or_default();
                    [thread_id(l.who), name, s.from.to_string(), s.to.to_string(), s.did.name().into()]
                };
                words.extend(l.spans.iter().flat_map(of));
            }
            words
        }
        // Of each update that can be lost: the value, and the load, the store and the other's store as in "races".
        ("lost updates", _) => {
            let again = if w.is_kept() { Some(w.with_races(false)?) } else { None };
            let w = again.as_ref().unwrap_or(w.world());
            let access = |of: (u32, u32), a: &determino::drive::Access| {
                let name = w.name_then(a.origin).unwrap_or_default();
                let step = a.origin.step.to_string();
                [thread_id(a.origin.who), name, a.op().into(), w.access_shown(of, a), step]
            };
            let words = |u: determino::drive::LostUpdate| {
                let accesses = [&u.load, &u.store, &u.other].map(|a| access(u.of, a));
                [u.name].into_iter().chain(accesses.into_iter().flatten())
            };
            w.lost_updates().into_iter().flat_map(words).collect()
        }
        ("observed", _) => truth(w.is_observed()),
        // Who stored last to an address, or made the object there: the thread, the step, and both in words.
        ("origin" | "birth", [p, at]) => {
            let again = if w.is_kept() { Some(w.observed()?) } else { None };
            let w = again.as_ref().unwrap_or(w.world());
            let (p, at) = (of_process(w, p)?, number(at)?);
            let found = if what == "birth" { w.birth(p, at) } else { w.origin(p, at) };
            let thread = |by: determino::drive::By| by.origin().map_or(String::new(), |o| thread_id(o.who));
            found.map(|by| vec![thread(by), by.step().to_string(), w.by_shown(by)]).unwrap_or_default()
        }
        ("tag", [p, at, name]) => {
            w.tag(of_process(w, p)?, number(at)?, name);
            vec![]
        }
        ("tags", _) => {
            let words =
                |(of, at, name): ((u32, u32), u64, String)| [format!("{}/{}", of.0, of.1), at.to_string(), name];
            w.tags().into_iter().flat_map(words).collect()
        }
        ("ends jvm", [t]) => truth(w.ends_jvm(who(t)?)),
        // Where a static field is, or a field or an element of an object.
        // Nothing at all: nothing orders the two. Else a word, and five of each step.
        ("happens before", [a, at, b, then]) => {
            let links = w.happens_before((who(a)?, number(at)?), (who(b)?, number(then)?))?.map_err(Failure::Wrong)?;
            let words = |l: determino::drive::Link| [thread_id(l.who), l.name, l.what, l.location, l.step.to_string()];
            links.map_or(vec![], |all| ["ordered".into()].into_iter().chain(all.into_iter().flat_map(words)).collect())
        }
        ("force return", [t, value @ ..]) => {
            let value = if value.is_empty() { None } else { Some(given(value)?) };
            w.force_return(who(t)?, value).map_err(Failure::Wrong)?;
            vec![]
        }
        ("repeat call", [t]) => {
            w.repeat_call(who(t)?).map_err(Failure::Wrong)?;
            vec![]
        }
        ("evaluate", [t, call, text]) => {
            let found = w.evaluate(who(t)?, number(call)?, text, &[]).map_err(Failure::Wrong)?;
            let [kind, value] = value_words(found.value);
            vec![kind, value, if found.is_new { "new" } else { "" }.into()]
        }
        ("detach call", [t, value @ ..]) => {
            let value = if value.is_empty() { None } else { Some(given(value)?) };
            vec![thread_id(w.detach_call(who(t)?, value).map_err(Failure::Wrong)?)]
        }
        // Five words of each: address, size, whether it is of a file, who allocated it and in which calls.
        ("native blocks", [p]) => {
            let words = |b: determino::os::native_memory::BlockShown| {
                let numbers = [b.at.to_string(), b.size.to_string(), b.mapped.to_string()];
                numbers.into_iter().chain([b.allocated.thread, b.allocated.calls.join("\n")])
            };
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].processes[p as usize].native_blocks().into_iter().flat_map(words).collect()
        }
        ("native errors", [p]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].processes[p as usize].native_errors().iter().map(|e| e.to_string()).collect()
        }
        ("references", [p, object, most]) => w.named_references_to(of_process(w, p)?, number(object)?, number(most)?),
        ("address", [p, name]) => {
            w.address_of_static(of_process(w, p)?, name).map(|a| a.to_string()).into_iter().collect()
        }
        ("address", [p, name, object]) => {
            let found = w.address_in(of_process(w, p)?, number(object)?, name);
            found.map(|a| a.to_string()).into_iter().collect()
        }
        // Of each: the thread, its state, what it waits for, and who has that.
        ("waits", _) => {
            let words = |x: determino::drive::Waits| {
                let owner = x.owner.map_or(String::new(), thread_id);
                [thread_id(x.who), x.state.name().into(), x.on.unwrap_or_default(), owner]
            };
            w.waits().into_iter().flat_map(words).collect()
        }
        ("leaked", _) => w.leaked_threads().into_iter().map(|t| thread_id(t.0)).collect(),
        ("threads", _) => w.threads().into_iter().filter(|t| !w.is_gone(*t)).map(thread_id).collect(),
        ("gone", [t]) => truth(w.is_gone(who(t)?)),
        ("can go", [t]) => truth(w.can_go(who(t)?)?),
        ("name", [t]) => w.thread_name(who(t)?).into_iter().collect(),
        ("calls", [t]) => w.calls(who(t)?).into_iter().flat_map(call).collect(),
        // Of each virtual thread: its object, name, state, what it waits for, and its carrier.
        ("virtual threads", [p]) => {
            let words = |t: determino::drive::VirtualThread| {
                let carrier = t.carrier.map_or(String::new(), thread_id);
                [t.object.to_string(), t.name, t.state.name().into(), t.on.unwrap_or_default(), carrier]
            };
            w.virtual_threads(of_process(w, p)?).into_iter().flat_map(words).collect()
        }
        ("virtual thread calls", [p, at]) => {
            w.virtual_thread_calls(of_process(w, p)?, number(at)?).into_iter().flat_map(call).collect()
        }
        ("thing", [p, at, start, end]) => {
            let elements = number::<usize>(start)?..number(end)?;
            w.heap_object(of_process(w, p)?, number(at)?, elements).map(thing).unwrap_or_default()
        }
        ("static", [p, name]) => {
            w.static_field(of_process(w, p)?, name).map(|v| value_words(v).to_vec()).unwrap_or_default()
        }
        ("clock", [m]) => {
            let m: u32 = number(m)?;
            w.machines.get(m as usize).ok_or("no such machine")?;
            let c = w.clock(m);
            [
                c.cycles.into(),
                c.hertz.into(),
                c.cycles_per_step.into(),
                i128::from(c.monotonic),
                i128::from(c.wall_clock),
            ]
            .map(|n: i128| n.to_string())
            .into()
        }
        ("disk latency", [m]) => {
            let machine = w.machines.get(number::<usize>(m)?).ok_or("no such machine")?;
            vec![machine.disk_latency.to_string(), machine.disk_bandwidth.to_string()]
        }
        ("pending stores", [t]) => vec![w.pending_store_count(who(t)?).to_string()],
        ("views", [p, name, object]) => {
            let (of, object) = (of_process(w, p)?, number(object)?);
            let at = if object == 0 { w.address_of_static(of, name) } else { w.address_in(of, object, name) };
            at.and_then(|at| w.views(of, at)).map_or(vec![], views_words)
        }
        // Of each its number of words first.
        ("pending views", [p, limit, jdk]) => {
            let all = w.pending_views(of_process(w, p)?, number(limit)?, *jdk == "true").into_iter().map(views_words);
            all.flat_map(|v| std::iter::once(v.len().to_string()).chain(v)).collect()
        }
        ("in", [t, method]) => truth(w.is_in(who(t)?, method)),
        ("at", [t, words @ ..]) => truth(w.is_at(who(t)?, &[Point::parse(words)?])?.is_some()),
        ("run", _) => {
            let mut profile = locked(&PROFILES).remove(&world);
            let ended = run(w, words, profile.as_mut());
            profile.into_iter().for_each(|p| drop(locked(&PROFILES).insert(world, p)));
            ended?
        }
        // From now on, one of so many steps is taken for all.
        ("profile", [every]) => {
            locked(&PROFILES).insert(world, Profile::new(number(every)?));
            vec![]
        }
        // It ends. Of the same steps in the same calls: the thread, the kind, how many, and how many calls, and these.
        ("profiled", _) => locked(&PROFILES).remove(&world).map_or(vec![], |p| profile_words(&p)),
        ("history profile", [every]) => profile_words(&w.profile(number(every)?)?),
        ("touches", [t, most, points @ ..]) => touches(w, who(t)?, number(most)?, points)?,
        // Of each read or write of a connection: the thread, the step, both in words, whether it wrote, the socket's
        // own address and the other end's, and the bytes.
        ("traffic", _) => {
            let again = if w.is_kept() { Some(w.observed()?) } else { None };
            let w = again.as_ref().unwrap_or(w.world());
            let words = |t: &determino::drive::Traffic| {
                let remote = t.remote.map(|r| r.to_string()).unwrap_or_default();
                let sent = t.sent.to_string();
                let shown = w.origin_shown(t.origin);
                let (who, step) = (thread_id(t.origin.who), t.origin.step.to_string());
                [who, step, shown, sent, t.local.to_string(), remote, as_text(&t.bytes)]
            };
            w.traffic().into_iter().flat_map(words).collect()
        }
        // In words, how many flows, and each; then each datagram.
        ("network summary", _) => {
            let all = w.network_summary()?;
            let mut words = vec![all.to_string(), all.flows.len().to_string()];
            for f in &all.flows {
                words.extend([f.sender.to_string(), f.receiver.to_string()]);
                words.extend([f.written, f.read, f.unread, f.in_flight, f.dropped].map(|n| n.to_string()));
            }
            for d in &all.datagrams {
                words.extend([d.sender.to_string(), d.receiver.to_string(), as_text(&d.data)]);
                words.extend([d.sent, d.failed, d.received, d.pending].map(|n| n.to_string()));
                words.push(d.is_undelivered().to_string());
            }
            words
        }
        ("file syscall", [t]) => w.file_syscall(who(t)?)?.map_or(vec![], |c| call_words(c).into()),
        ("can fail", [t, what]) => truth(w.run_until_failable(who(t)?, what.parse()?)?.0),
        ("possible errors", [t]) => w.possible_errors(who(t)?)?.into_iter().map(String::from).collect(),
        ("compile", [p, name, ways @ ..]) => {
            let p = of_process(w, p)?;
            let method = method(w, p, name)?;
            compile(w, p, method, 0, ways)?
        }
        ("compile loop", [t, ways @ ..]) => {
            let t = who(t)?;
            let Some((method, at)) = w.run_until_loop(t)? else { return Ok(vec![]) };
            let made = compile(w, (t.0, t.1), method, at, ways)?;
            w.must_step(Step::Over(t.0, t.1, t.2))?;
            made
        }
        ("compile quickly", [p, name]) => {
            let p = of_process(w, p)?;
            let step = Step::Quick(p.0, p.1, method(w, p, name)?, 0);
            w.must_step(step)?;
            vec![]
        }
        ("uncompiled", [p, name]) => {
            let p = of_process(w, p)?;
            let method = method(w, p, name)?;
            let last = w.jvm(p.0, p.1).and_then(|j| j.compiled_of(method).last().map(|c| c.1.entry));
            let all = last.map(|entry| w.uncompiled(p, method, entry)).unwrap_or_default();
            let place = |i: &Instruction| i.line.unwrap_or(i.bytecode_index);
            all.iter()
                .map(|u| format!("{}: {}:{} {}", u.reason, u.method, place(&u.instruction), u.instruction.text))
                .collect()
        }
        ("discard", [p, name]) => {
            let p = of_process(w, p)?;
            truth(w.step(Step::Discard(p.0, p.1, method(w, p, name)?))?)
        }
        ("intrinsics", [p]) => {
            let p = of_process(w, p)?;
            let all = w.jvm(p.0, p.1).map(|j| j.intrinsics()).unwrap_or_default();
            all.iter().map(|(name, way)| format!("{name}:{way}")).collect()
        }
        ("in-order", [p]) => {
            let p = of_process(w, p)?;
            truth(w.is_in_order(p.0, p.1))
        }
        ("code", [p, name]) => {
            let p = of_process(w, p)?;
            let method = method(w, p, name)?;
            let name = w.jvm(p.0, p.1).and_then(|j| j.name_of(method)).ok_or("no such method")?;
            vec![w.code(p.0, p.1, &name)?]
        }
        ("disassemble", [p, name]) => {
            let p = of_process(w, p)?;
            let method = method(w, p, name)?;
            let name = w.jvm(p.0, p.1).and_then(|j| j.name_of(method)).ok_or("no such method")?;
            let words = |i: determino::drive::Instruction| {
                let line = i.line.map_or(String::new(), |l| l.to_string());
                [i.bytecode_index.to_string(), i.code_index.to_string(), line, i.text]
            };
            w.disassemble(p.0, p.1, &name)?.into_iter().flat_map(words).collect()
        }
        ("look", [m, component]) => {
            let m = of_machine(w, m)?;
            vec![w.look(component, m).ok_or(format!("there is no component {component}"))?]
        }
        ("quirks", [m]) => {
            let all = w.machines[of_machine(w, m)? as usize].all_quirks();
            all.iter().map(|(name, on)| format!("{name}:{on}")).collect()
        }
        ("console", [m]) => vec![w.console(of_machine(w, m)?)],
        ("terminal", [m, columns, rows]) => {
            let m = of_machine(w, m)?;
            let size = |n: &str| n.parse().map_err(|_| format!("{n} columns or rows are too many"));
            w.machines[m as usize].set_terminal(size(columns)?, size(rows)?)?;
            vec![]
        }
        ("screen", [m]) => {
            let screen = w.machines[of_machine(w, m)? as usize].screen();
            screen.ok_or(NO_TERMINAL)?.lines()
        }
        ("cursor", [m]) => {
            let screen = w.machines[of_machine(w, m)? as usize].screen();
            let (row, column) = screen.ok_or(NO_TERMINAL)?.cursor();
            vec![row.to_string(), column.to_string()]
        }
        ("type", [m, text]) => {
            let m = of_machine(w, m)?;
            w.type_text(m, text);
            vec![]
        }
        ("status", [p]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].processes[p as usize].ended.iter().map(i32::to_string).collect()
        }
        ("gc root path", [p, object]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].processes[p as usize].gc_root_path(number(object)?)
        }
        ("output", [p]) => {
            let (m, p) = of_process(w, p)?;
            vec![String::from_utf8_lossy(&w.machines[m as usize].processes[p as usize].output).into_owned()]
        }
        ("machine", [name]) => vec![w.add(empty_machine(name)).to_string()],
        ("address", [m]) => {
            let ip = w.machines[of_machine(w, m)? as usize].sockets.ip;
            vec![std::net::Ipv4Addr::from(ip).to_string()]
        }
        ("ipv6 address", [m]) => {
            let six = w.machines[of_machine(w, m)? as usize].sockets.six();
            six.map(|ip| ip.short()).into_iter().collect()
        }
        ("add scripted", [m, name, arguments @ ..]) => {
            let m = of_machine(w, m)?;
            let p = w.machines[m as usize].add_scripted(name, arguments.iter().map(|a| a.to_string()).collect());
            vec![format!("{m}/{p}")]
        }
        ("program", [m, path]) => {
            let m = of_machine(w, m)?;
            w.machines[m as usize].register_scripted_program(path)?;
            vec![]
        }
        ("command", [p]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].command(p)
        }
        ("environment", [p]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].environment(p)
        }
        ("directory", [p]) => {
            let (m, p) = of_process(w, p)?;
            vec![w.machines[m as usize].processes[p as usize].directory.clone()]
        }
        ("is scripted", [p]) => {
            let (m, p) = of_process(w, p)?;
            truth(w.machines[m as usize].scripted(p).is_some())
        }
        ("act", [p, name, words @ ..]) => {
            let (m, p) = of_process(w, p)?;
            result_words(w.scripted_call(m, p, Call::parse(name, words)?)?)
        }
        ("leave", [p, name, words @ ..]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].set_scripted_call(p, Call::parse(name, words)?)?;
            vec![]
        }
        ("answer", [p]) => {
            let (m, p) = of_process(w, p)?;
            result_words(w.machines[m as usize].scripted(p).and_then(|t| t.result()))
        }
        // Between its calls it waits for what this watcher has to tell.
        ("waits on", [p, watcher]) => {
            let (m, p) = of_process(w, p)?;
            w.scripted_waits(m, p, Some(number(watcher)?), None)?;
            vec![]
        }
        ("waits on", [p, watcher, nanoseconds]) => {
            let (m, p) = of_process(w, p)?;
            w.scripted_waits(m, p, Some(number(watcher)?), Some(number(nanoseconds)?))?;
            vec![]
        }
        ("waits on", [p]) => {
            let (m, p) = of_process(w, p)?;
            w.scripted_waits(m, p, None, None)?;
            vec![]
        }
        // What woke it is taken, and it waits again. The answer begins with a word, since there can be no files.
        ("woken", [p]) => {
            let (m, p) = of_process(w, p)?;
            match w.scripted_woken(m, p) {
                Some(files) => std::iter::once("woken".into()).chain(files.iter().map(|f| f.0.to_string())).collect(),
                None => vec![],
            }
        }
        ("processes", [m]) => vec![w.machines[of_machine(w, m)? as usize].processes.len().to_string()],
        ("java on", [m, words @ ..]) => {
            let m = of_machine(w, m)?;
            java_on(w, m, words)?
        }
        ("list files", [m, under]) => {
            let words = |f: determino::drive::FileState| {
                let shown = f.to_string();
                let owner = [f.owner.user.to_string(), f.owner.group.to_string()];
                let numbers = [f.inode.to_string(), f.kind.into(), f.mode.to_string(), f.links.to_string()];
                let kept = f.durable_size.map_or(String::new(), |n| n.to_string());
                let rest =
                    [f.dirty_pages.len().to_string(), f.is_durable.to_string(), kept, f.is_unlinked.to_string(), shown];
                [f.path].into_iter().chain(numbers).chain(owner).chain([f.size.to_string()]).chain(rest)
            };
            w.list_files(of_machine(w, m)?, under).unwrap_or_default().into_iter().flat_map(words).collect()
        }
        ("in flight", _) => {
            let words = |i: determino::drive::InFlight| {
                let (protocol, flags) = (i.protocol.to_string(), i.flags.join(","));
                [protocol, i.from.to_string(), i.to.to_string(), flags, as_text(&i.bytes), i.to_string()]
            };
            w.in_flight().into_iter().flat_map(words).collect()
        }
        ("sockets", _) => {
            let words = |s: determino::drive::SocketState| {
                let threads = |all: Vec<Who>| all.into_iter().map(thread_id).collect::<Vec<_>>().join(",");
                [
                    s.machine.to_string(),
                    s.number.to_string(),
                    format!("{:?}", s.state).to_lowercase(),
                    s.datagram.to_string(),
                    s.local.to_string(),
                    s.remote.map_or(String::new(), |r| r.to_string()),
                    s.unread.to_string(),
                    s.unsent.to_string(),
                    s.accept_queue.to_string(),
                    s.backlog.to_string(),
                    threads(s.readers),
                    threads(s.writers),
                ]
            };
            w.socket_states().into_iter().flat_map(words).collect()
        }
        ("monitors", _) => {
            let words = |l: determino::drive::MonitorState| {
                let threads = |all: Vec<Who>| all.into_iter().map(thread_id).collect::<Vec<_>>().join(",");
                [
                    format!("{}/{}", l.machine, l.process),
                    l.object,
                    l.owner.map_or(String::new(), thread_id),
                    l.virtual_owner.unwrap_or_default(),
                    l.entry_count.to_string(),
                    threads(l.blocked),
                    threads(l.waiting),
                ]
            };
            w.monitors().into_iter().flat_map(words).collect()
        }
        // The addresses as `10.0.0.1:5000`.
        ("datagram", [sender, receiver, data]) => {
            let address = |a: &str| match a.parse::<std::net::SocketAddrV4>() {
                Ok(a) => Ok(Address { ip: Ip::Four((*a.ip()).into()), port: a.port() }),
                Err(_) => Err(Failure::Wrong(format!("{a:?} is not an IPv4 address and a port"))),
            };
            w.inject_datagram(address(sender)?, address(receiver)?, &as_bytes(data)).map_err(Failure::Wrong)?;
            vec![]
        }
        ("read memory", [p, address, count]) => {
            let (m, p) = of_process(w, p)?;
            let memory = &w.machines[m as usize].processes[p as usize].memory;
            vec![as_text(&memory.some_bytes(number(address)?, number(count)?)?)]
        }
        ("architecture", [p]) => {
            let (m, p) = of_process(w, p)?;
            let process = &w.machines[m as usize].processes[p as usize];
            vec![process.architecture(), process.memory.model().into()]
        }
        ("files", [m]) => w.machines[of_machine(w, m)? as usize].disk.all().into_iter().map(|f| f.0).collect(),
        ("file", [m, path]) => {
            let disk = &w.machines[of_machine(w, m)? as usize].disk;
            disk.find(path).ok().and_then(|p| disk.bytes(&p).ok().map(as_text)).into_iter().collect()
        }
        ("after power cuts", [m, under, most]) => {
            let disk = &w.machines[of_machine(w, m)? as usize].disk;
            let all = if *most == "representative" {
                disk.after_representative_power_cuts(under)
            } else {
                let most = most.parse().map_err(|_| "most is no number".to_string())?;
                let all = disk.after_power_cuts(under, most);
                all.ok_or(format!("the disk has more than {most} states that it can come to from here"))?
            };
            // Of each: how many files, and each one's path and contents.
            all.into_iter()
                .flat_map(|c| {
                    let files: Vec<_> = c.into_iter().filter_map(|(path, b)| Some([path, as_text(&b?)])).collect();
                    std::iter::once(files.len().to_string()).chain(files.into_iter().flatten())
                })
                .collect()
        }
        ("faults", _) => {
            let all = w.faults()?;
            let words = |(part, s): &(_, Step)| [format!("{part:?}").to_lowercase(), s.to_string(), w.describe(*s)];
            all.iter().flat_map(words).collect()
        }
        ("partition", groups) => {
            let group =
                |g: &&str| g.split(',').filter(|m| !m.is_empty()).map(number::<u32>).collect::<Result<Vec<_>, _>>();
            let groups = groups.iter().map(group).collect::<Result<Vec<_>, _>>()?;
            w.partition(&groups).iter().map(Step::to_string).collect()
        }
        ("heal", _) => w.heal().iter().map(Step::to_string).collect(),
        ("file-number", [m, path]) => {
            let m = of_machine(w, m)?;
            w.file_number(m, path).map(|n| n.to_string()).into_iter().collect()
        }
        ("put", [m, path, text]) => {
            let m = of_machine(w, m)?;
            let bytes = text.chars().map(|c| c as u8).collect();
            w.machines[m as usize].put_file(path, Some(bytes)).map_err(|e| format!("{path}: {e:?}"))?;
            vec![]
        }
        ("replace", [m, directory, files @ ..]) => {
            let m = of_machine(w, m)?;
            let files = files.chunks_exact(2).map(|f| (f[0].to_string(), Some(as_bytes(f[1])))).collect();
            w.machines[m as usize].replace_files(directory, files).map_err(|e| format!("{directory}: {e:?}"))?;
            vec![]
        }
        _ => return Err(Failure::Wrong(format!("nobody knows what {what:?} is with {} words", words.len()))),
    })
}

/// The first word says how it went: `yes`, and the answer follows; `not modelled` or `wrong`, and why.
#[no_mangle]
pub extern "system" fn Java_nz_rd_determino_world_Native_ask<'l>(
    mut env: EnvUnowned<'l>,
    _class: JClass<'l>,
    world: jlong,
    what: JString<'l>,
    words: JObjectArray<'l, JString<'l>>,
) -> JObjectArray<'l, JString<'l>> {
    env.with_env(|env| -> jni::errors::Result<_> {
        let what = what.try_to_string(env)?;
        let words: Vec<String> =
            (0..words.len(env)?).map(|i| words.get_element(env, i)?.try_to_string(env)).collect::<Result<_, _>>()?;
        let words: Vec<&str> = words.iter().map(String::as_str).collect();
        let all = match answer(world, &what, &words) {
            Ok(all) => std::iter::once("yes".to_string()).chain(all).collect(),
            Err(Failure::NotModelled(why)) => vec!["not modelled".into(), why],
            Err(Failure::NativeMemory(why)) => vec!["native memory".into(), why],
            Err(Failure::Wrong(why)) => vec!["wrong".into(), why],
        };
        let answer = JObjectArray::<JString>::new(env, all.len(), JString::null())?;
        for (i, text) in all.iter().enumerate() {
            let text = JString::from_str(env, text)?;
            answer.set_element(env, i, &text)?;
            // A thread has only so many of these at once.
            env.delete_local_ref(text);
        }
        Ok(answer)
    })
    .resolve::<ThrowRuntimeExAndDefault>()
}
