//! The world for Java. There is one native method, `Native.ask`: a world's number, a question and its words, and the answer
//! as words. What is pleasant to use is in `java/nz/rd/determino/world`.

use determino::compiler::graph::{About, Choice};
use determino::drive::{empty_machine, java_machine_on, started, toy_machine, Java, Who, COMPONENTS};
use determino::guest::Stop;
use determino::jvm::collect::Collects;
use determino::jvm::image::Image;
use determino::jvm::limits::Fails;
use determino::memory::Memory;
use determino::script::{Ended, Point, Run, Thing, Value};
use determino::scripted::{Call, Told};
use determino::world::{Step, World};
use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::jlong;
use jni::EnvUnowned;
use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, MutexGuard};

/// The worlds by their numbers: a number that Java kept too long finds none, and nothing else goes wrong.
static WORLDS: Mutex<Vec<Option<Arc<Mutex<World>>>>> = Mutex::new(Vec::new());
/// Reading a JDK takes a moment, so each is read once.
static JDKS: Mutex<Option<HashMap<String, Image>>> = Mutex::new(None);

/// Why there is no answer: not modelled, or asked wrongly.
enum No {
    NotModelled(String),
    Wrong(String),
}

impl From<Stop> for No {
    fn from(s: Stop) -> No {
        No::NotModelled(s.0)
    }
}

impl From<String> for No {
    fn from(s: String) -> No {
        No::Wrong(s)
    }
}

impl From<&str> for No {
    fn from(s: &str) -> No {
        No::Wrong(s.into())
    }
}

/// What a panic left is as it was before the step that it came of, or is asked again and says so again.
fn locked<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

fn keeps(w: World) -> Vec<String> {
    let mut all = locked(&WORLDS);
    let free = all.iter().position(Option::is_none).unwrap_or(all.len());
    if free == all.len() {
        all.push(None);
    }
    all[free] = Some(Arc::new(Mutex::new(w)));
    vec![free.to_string()]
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

fn number<T: std::str::FromStr>(s: &str) -> Result<T, No> {
    s.parse().map_err(|_| No::Wrong(format!("not a number that fits here: {s:?}")))
}

fn who(s: &str) -> Result<Who, No> {
    match s.split('/').collect::<Vec<_>>()[..] {
        [m, p, t] => Ok((number(m)?, number(p)?, number(t)?)),
        _ => Err(No::Wrong(format!("not a thread: {s:?}"))),
    }
}

fn threads(s: &str) -> Result<Vec<Who>, No> {
    s.split(' ').filter(|t| !t.is_empty()).map(who).collect()
}

fn written(who: Who) -> String {
    format!("{}/{}/{}", who.0, who.1, who.2)
}

fn told(v: Value) -> [String; 2] {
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

/// As text whose characters are the bytes.
fn as_text(bytes: &[u8]) -> String {
    bytes.iter().map(|b| *b as char).collect()
}

/// C2 compiles a method from this instruction on; how is said in words of the form `about=way`, or `about:text=way` for the
/// choices with this text. The last that fits counts. Gives the number, and all choices as text.
fn compile(w: &mut World, of: (u32, u32), method: u32, at: u32, ways: &[&str]) -> Result<Vec<String>, No> {
    let mut wanted = vec![];
    for way in ways {
        let (what, n) = way.rsplit_once('=').ok_or(format!("not about=way: {way:?}"))?;
        let (about, text) = what.split_once(':').unwrap_or((what, ""));
        if About::named(about).is_none() {
            return Err(No::Wrong(format!("nothing is chosen about {about:?}")));
        }
        wanted.push((About::named(about), text, number::<u32>(n)?));
    }
    let way = |c: &Choice| {
        let fits = wanted.iter().rev().find(|w| w.0 == Some(c.about) && c.what.contains(w.1));
        fits.map_or(0, |w| w.2)
    };
    let jvm = w.jvm(of.0, of.1).ok_or("no JVM")?;
    let number = jvm.number_for(method, at, way)?;
    w.must(Step::Compile(of.0, of.1, method, at, number))?;
    let made = w.jvm(of.0, of.1).into_iter().flat_map(|j| j.compiled_of(method)).filter(|c| c.1.entry == at);
    let made = made.map(|c| c.1).filter(|c| c.number == number).last();
    let choices = made.into_iter().flat_map(|c| &c.choices);
    let choices = choices.map(|c| format!("{} {} of {}: {}", c.about, c.taken, c.of, c.what));
    Ok([number.to_string()].into_iter().chain(choices).collect())
}

fn method(w: &World, of: (u32, u32), name: &str) -> Result<u32, No> {
    match &w.methods_named(of, name)[..] {
        [one] => Ok(one.0),
        all => Err(No::Wrong(format!("there are {} methods {name}", all.len()))),
    }
}

/// Its settings are words of the form `name=value`.
fn java(w: &mut World, words: &[&str]) -> Result<Vec<String>, No> {
    let [files, main, settings @ ..] = words else { return Err("files and a main class".into()) };
    let pairs: Vec<_> = settings.iter().filter_map(|s| s.split_once('=')).collect();
    let of = |name: &str| pairs.iter().find(|p| p.0 == name).map(|p| p.1);
    let all = |name: &str| pairs.iter().filter(|p| p.0 == name).map(|p| p.1.to_string()).collect::<Vec<_>>();
    let memory = of("memory").unwrap_or("plain");
    let memory = Memory::named(memory).ok_or(format!("there is no memory {memory}"))?;
    let name = of("name").map_or(format!("m{}", w.machines.len()), String::from);
    let jdk = jdk(of("jdk").unwrap_or(""))?;
    let mut m = java_machine_on(jdk, &name, memory, &PathBuf::from(files), of("class_path"), main)?;
    if let Some(name) = of("jvm") {
        m.has_jvm(name)?;
    }
    if let Some(n) = of("pace") {
        m.counter.pace = number(n)?;
    }
    match of("seed") {
        Some(n) => m.seed(number(n)?),
        // No two machines draw the same random numbers.
        None if !w.machines.is_empty() => m.seed(w.machines.len() as u64),
        None => (),
    }
    if let Some(on) = of("gc") {
        m.collects(if on == "true" { Collects::Always } else { Collects::Never });
    }
    if let Some(n) = of("processors") {
        m.processors(number(n)?);
    }
    match of("bits") {
        None | Some("64") => (),
        Some("32") => m.has_32_bits()?,
        Some(n) => return Err(format!("there is no processor of {n} bits: 32 or 64").into()),
    }
    if of("ipv6") == Some("true") {
        m.has_ipv6();
    }
    m.limits(number(of("stack").unwrap_or("0"))?, number(of("heap").unwrap_or("0"))?);
    match of("disk") {
        None => (),
        Some("ext4") => m.disk.with_ext4(4096),
        Some("btrfs") => m.disk.with_btrfs(4096),
        Some("apfs") => m.disk.with_apfs(4096),
        Some(other) => return Err(format!("there is no disk {other}: ext4, btrfs or apfs").into()),
    }
    m.arguments(&all("argument"));
    m.environment(&all("environment"));
    for q in all("quirk") {
        let (name, on) = q.split_once(':').ok_or("a quirk, and whether it is on")?;
        m.quirk(name, on == "true")?;
    }
    all("option").iter().try_for_each(|o| m.option(o))?;
    let m = if of("start") == Some("false") { m } else { started(m)? };
    Ok(vec![w.add(m).to_string()])
}

/// What came of a call: what it is, and itself. Nothing: it is still to come.
fn came(told: Option<Told>) -> Vec<String> {
    let Some((kind, words)) = told.map(Told::words) else { return vec![] };
    [kind.to_string()].into_iter().chain(words).collect()
}

/// Another JVM on a machine, the same way. Gives machine and process.
fn java_on(w: &mut World, m: u32, words: &[&str]) -> Result<Vec<String>, No> {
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
    let p = w.java(m, &java, of("start") != Some("false"))?;
    Ok(vec![format!("{m}/{p}")])
}

fn run(w: &mut World, words: &[&str]) -> Result<Vec<String>, No> {
    let [hold, only, turn, most, time, arrives, disk, points @ ..] = words else { return Err("how to run".into()) };
    // Of each point: its threads, how many words it has, and these.
    let (mut all, mut rest) = (Vec::new(), points);
    while let [of, n, more @ ..] = rest {
        let n = number::<usize>(n)?.min(more.len());
        all.push((threads(of)?, Point::of(&more[..n])?));
        rest = &more[n..];
    }
    let (hold, only) = (threads(hold)?, threads(only)?);
    let (time, arrives, disk) = (number(time)?, *arrives == "true", *disk == "true");
    let run = Run {
        hold,
        only,
        points: all,
        turn: number(turn)?,
        most: number(most)?,
        time,
        arrives,
        disk,
        ..Run::default()
    };
    let (ended, n) = w.run(&run)?;
    let n = n.to_string();
    Ok(match ended {
        Ended::At(who, i) => vec!["at".into(), n, written(who), i.to_string()],
        Ended::Rests => vec!["rests".into(), n],
        // Nothing interrupts one from Java.
        Ended::Long | Ended::Interrupted => vec!["limit".into(), n],
    })
}

fn thing(t: Thing) -> Vec<String> {
    match t {
        Thing::Text(t) => vec!["text".into(), "java.lang.String".into(), t],
        Thing::Class(name) => vec!["class".into(), "java.lang.Class".into(), name],
        Thing::Array(class, all) => ["array".into(), class].into_iter().chain(all.into_iter().flat_map(told)).collect(),
        Thing::Object(class, all) => {
            let one = |(name, v)| {
                let [kind, v] = told(v);
                [name, kind, v]
            };
            ["object".into(), class].into_iter().chain(all.into_iter().flat_map(one)).collect()
        }
    }
}

fn call(c: determino::script::Call) -> Vec<String> {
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

fn answer(world: i64, what: &str, words: &[&str]) -> Result<Vec<String>, No> {
    match (what, words) {
        ("new", _) => return Ok(keeps(World::default())),
        ("load", [path]) => return Ok(keeps(World::load(path.as_ref())?)),
        ("components", _) => return Ok(COMPONENTS.iter().map(|c| c.to_string()).collect()),
        _ => (),
    }
    let found = |n: i64| {
        let all = locked(&WORLDS);
        usize::try_from(n).ok().and_then(|n| all.get(n)?.clone()).ok_or(No::Wrong("this world is closed".into()))
    };
    let mine = found(world)?;
    match (what, words) {
        ("close", _) => {
            locked(&WORLDS)[world as usize] = None;
            return Ok(vec![]);
        }
        // Not both locked at once: two threads could each hold one.
        ("same", [other]) => {
            let other = locked(&*found(number(other)?)?).clone();
            return Ok(vec![(*locked(&mine) == other).to_string()]);
        }
        ("copy", _) => {
            let copy = locked(&mine).clone();
            return Ok(keeps(copy));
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
            Err(No::Wrong(format!("there is no machine {m}")))
        }
    };
    let of_process = |w: &World, of: &str| {
        let (m, p) = of.split_once('/').ok_or("machine/process")?;
        let (m, p) = (of_machine(w, m)?, number::<u32>(p)?);
        let none = || No::Wrong(format!("there is no process {p} on machine {m} since it was switched on"));
        ((p as usize) < w.machines[m as usize].processes.len()).then_some((m, p)).ok_or_else(none)
    };
    let truth = |b: bool| vec![b.to_string()];
    let step = |s: &str| s.parse::<Step>().map_err(No::Wrong);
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
        ("save", [path]) => {
            w.save(path.as_ref())?;
            vec![]
        }
        ("can", _) => w.can()?.iter().map(Step::to_string).collect(),
        ("step", [s]) => truth(w.step(step(s)?)?),
        ("describe", [s]) => vec![w.describe(step(s)?)],
        ("threads", _) => w.threads().into_iter().filter(|t| !w.is_gone(*t)).map(written).collect(),
        ("gone", [t]) => truth(w.is_gone(who(t)?)),
        ("can go", [t]) => truth(w.can_go(who(t)?)?),
        ("name", [t]) => w.thread_name(who(t)?).into_iter().collect(),
        ("calls", [t]) => w.calls(who(t)?).into_iter().flat_map(call).collect(),
        ("thing", [p, at]) => w.thing(of_process(w, p)?, number(at)?).map(thing).unwrap_or_default(),
        ("static", [p, name]) => w.static_field(of_process(w, p)?, name).map(|v| told(v).to_vec()).unwrap_or_default(),
        ("in", [t, method]) => truth(w.is_in(who(t)?, method)),
        ("at", [t, words @ ..]) => truth(w.is_at(who(t)?, &[Point::of(words)?])?.is_some()),
        ("run", _) => run(w, words)?,
        ("can fail", [t, what]) => {
            let what = match *what {
                "stack" => Fails::Stack,
                "heap" => Fails::Heap,
                "start" => Fails::Start,
                _ => return Err("stack, heap or start".into()),
            };
            truth(w.until_it_can_fail(who(t)?, what)?.0)
        }
        ("compile", [p, name, ways @ ..]) => {
            let p = of_process(w, p)?;
            let method = method(w, p, name)?;
            compile(w, p, method, 0, ways)?
        }
        ("compile loop", [t, ways @ ..]) => {
            let t = who(t)?;
            let Some((method, at)) = w.until_a_loop(t)? else { return Ok(vec![]) };
            let made = compile(w, (t.0, t.1), method, at, ways)?;
            w.must(Step::Over(t.0, t.1, t.2))?;
            made
        }
        ("compile quickly", [p, name]) => {
            let p = of_process(w, p)?;
            let step = Step::Quick(p.0, p.1, method(w, p, name)?, 0);
            w.must(step)?;
            vec![]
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
        ("look", [m, component]) => {
            let m = of_machine(w, m)?;
            vec![w.look(component, m).ok_or(format!("there is no component {component}"))?]
        }
        ("quirks", [m]) => {
            let all = w.machines[of_machine(w, m)? as usize].all_quirks();
            all.iter().map(|(name, on)| format!("{name}:{on}")).collect()
        }
        ("console", [m]) => vec![w.console(of_machine(w, m)?)],
        ("type", [m, text]) => {
            let m = of_machine(w, m)?;
            w.types(m, text);
            vec![]
        }
        ("status", [p]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].processes[p as usize].ended.iter().map(i32::to_string).collect()
        }
        ("output", [p]) => {
            let (m, p) = of_process(w, p)?;
            vec![String::from_utf8_lossy(&w.machines[m as usize].processes[p as usize].output).into_owned()]
        }
        ("machine", [name]) => vec![w.add(empty_machine(name)).to_string()],
        ("address", [m]) => vec![w.machines[of_machine(w, m)? as usize].sockets.ip.to_string()],
        ("add scripted", [m, name, arguments @ ..]) => {
            let m = of_machine(w, m)?;
            let p = w.machines[m as usize].add_scripted(name, arguments.iter().map(|a| a.to_string()).collect());
            vec![format!("{m}/{p}")]
        }
        ("program", [m, path]) => {
            let m = of_machine(w, m)?;
            w.machines[m as usize].has_program(path)?;
            vec![]
        }
        ("command", [p]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].command(p)
        }
        ("is scripted", [p]) => {
            let (m, p) = of_process(w, p)?;
            truth(w.machines[m as usize].scripted(p).is_some())
        }
        ("act", [p, name, words @ ..]) => {
            let (m, p) = of_process(w, p)?;
            came(w.scripted_call(m, p, Call::of(name, words)?)?)
        }
        ("leave", [p, name, words @ ..]) => {
            let (m, p) = of_process(w, p)?;
            w.machines[m as usize].tells_it(p, Call::of(name, words)?)?;
            vec![]
        }
        ("answer", [p]) => {
            let (m, p) = of_process(w, p)?;
            came(w.machines[m as usize].scripted(p).and_then(|t| t.told()))
        }
        ("processes", [m]) => vec![w.machines[of_machine(w, m)? as usize].processes.len().to_string()],
        ("java on", [m, words @ ..]) => {
            let m = of_machine(w, m)?;
            java_on(w, m, words)?
        }
        ("files", [m]) => w.machines[of_machine(w, m)? as usize].disk.all().into_iter().map(|f| f.0).collect(),
        ("file", [m, path]) => {
            let disk = &w.machines[of_machine(w, m)? as usize].disk;
            disk.find(path).ok().and_then(|p| disk.bytes(&p).ok().map(as_text)).into_iter().collect()
        }
        ("after power cuts", [m, under, most]) => {
            let most = most.parse().map_err(|_| "most is no number".to_string())?;
            let disk = &w.machines[of_machine(w, m)? as usize].disk;
            let all = disk.after_power_cuts(under, most);
            let all = all.ok_or(format!("the disk has more than {most} states that it can come to from here"))?;
            // Of each: how many files, and each one's path and contents.
            all.into_iter()
                .flat_map(|c| {
                    let files: Vec<_> = c.into_iter().filter_map(|(path, b)| Some([path, as_text(&b?)])).collect();
                    std::iter::once(files.len().to_string()).chain(files.into_iter().flatten())
                })
                .collect()
        }
        ("put", [m, path, text]) => {
            let m = of_machine(w, m)?;
            let bytes = text.chars().map(|c| c as u8).collect();
            w.machines[m as usize].disk.put(path, bytes).map_err(|e| format!("{path}: {e:?}"))?;
            vec![]
        }
        ("replace", [m, directory, files @ ..]) => {
            let m = of_machine(w, m)?;
            let bytes = |text: &str| text.chars().map(|c| c as u8).collect();
            let files = files.chunks_exact(2).map(|f| (f[0].to_string(), Some(bytes(f[1])))).collect();
            w.machines[m as usize].disk.replace(directory, files).map_err(|e| format!("{directory}: {e:?}"))?;
            vec![]
        }
        _ => return Err(No::Wrong(format!("nobody knows what {what:?} is with {} words", words.len()))),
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
            Err(No::NotModelled(why)) => vec!["not modelled".into(), why],
            Err(No::Wrong(why)) => vec!["wrong".into(), why],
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
