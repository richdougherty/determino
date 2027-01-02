//! A world as a file says it: its machines and what each of them starts with, as JSON. The keys of a machine are the parameters that
//! the libraries take for one, by the same names. See `docs/reference/world-file.md`.
//!
//! No key is left out of account: a run that ignores a setting looks right and isn't. And nothing is fetched from anywhere.

use crate::drive::diagnostics::nearest;
use crate::drive::{java_machine_of, java_machine_on, started, Policy, Settings};
use crate::jvm::image::{Image, Jdk as _};
use crate::memory::Memory;
use crate::os::Machine;
use determino_base::clock::parse_time;
use serde::de::{Deserialize, Deserializer, Error, MapAccess, SeqAccess, Visitor};
use serde_json::{Map, Value};
use std::collections::BTreeMap;
use std::path::{Component, Path, PathBuf};

/// What a file asks for, with all that it names read or found.
#[derive(Debug)]
pub struct WorldFile {
    pub machines: Vec<MachineSetup>,
    pub policy: Policy,
    /// Of the file's own settings, those that the caller's took the place of.
    pub overridden: Vec<String>,
    /// The files outside that it is of.
    pub inputs: Vec<PathBuf>,
    /// The first machine's.
    pub main: String,
    pub class_path: Vec<PathBuf>,
}

#[derive(Debug)]
pub struct MachineSetup {
    name: String,
    main: String,
    program: Program,
    memory: Memory,
    jdk: Option<Jdk>,
    settings: Settings,
    files: Vec<(String, Vec<u8>)>,
}

/// What is on the class path: files of this computer's, or those that were given with their bytes, and which of them.
#[derive(Debug)]
enum Program {
    Here(PathBuf),
    Given(BTreeMap<String, Vec<u8>>, String),
}

/// Where the paths in a file lead to.
enum Files<'a> {
    Below(&'a Path),
    /// Each by its path. There is no disk in a browser.
    Given(&'a BTreeMap<String, Vec<u8>>),
}

impl Files<'_> {
    fn path(&self, path: &str) -> PathBuf {
        match self {
            Files::Below(directory) => directory.join(path),
            Files::Given(_) => plain(path),
        }
    }

    fn is_file(&self, path: &Path) -> bool {
        match self {
            Files::Below(_) => path.is_file(),
            Files::Given(all) => all.contains_key(path.to_str().unwrap_or_default()),
        }
    }

    fn exists(&self, path: &Path) -> bool {
        match self {
            Files::Below(_) => path.exists(),
            Files::Given(all) => all.keys().any(|p| is_below(p, path)),
        }
    }

    fn read(&self, path: &Path) -> Result<Vec<u8>, String> {
        match self {
            Files::Below(_) => std::fs::read(path).map_err(|e| e.to_string()),
            Files::Given(all) => {
                all.get(path.to_str().unwrap_or_default()).cloned().ok_or("not among the files given".into())
            }
        }
    }

    fn program(&self, class_path: &[PathBuf]) -> Result<Program, String> {
        match self {
            Files::Below(_) => Ok(Program::Here(std::env::join_paths(class_path).map_err(|e| e.to_string())?.into())),
            Files::Given(all) => {
                // All of it goes below one directory of the machine, also what is above the file's here.
                let there = |p: &str| p.replace("../", "parent/");
                let on_it = |p: &str| class_path.iter().any(|c| is_below(p, c));
                let files = all.iter().filter(|(p, _)| on_it(p)).map(|(p, b)| (there(p), b.clone())).collect();
                let names: Vec<_> = class_path.iter().map(|c| there(&c.to_string_lossy())).collect();
                Ok(Program::Given(files, names.join(",")))
            }
        }
    }
}

/// The same path without `.` and `a/..`: `.` itself for the directory of the file.
fn plain(path: &str) -> PathBuf {
    let mut to = PathBuf::new();
    for part in Path::new(path).components() {
        match part {
            Component::CurDir => (),
            Component::ParentDir if matches!(to.components().next_back(), Some(Component::Normal(_))) => {
                to.pop();
            }
            part @ Component::Prefix(_)
            | part @ Component::RootDir
            | part @ Component::ParentDir
            | part @ Component::Normal(_) => to.push(part),
        }
    }
    if to.as_os_str().is_empty() {
        to.push(".");
    }
    // With the same separator on each system, as the files' names have.
    to.to_string_lossy().replace('\\', "/").into()
}

fn is_below(file: &str, directory: &Path) -> bool {
    Path::new(file).starts_with(directory) || directory == Path::new(".") && !file.starts_with("../")
}

/// Which JDK a machine has; without a word the one of this computer.
#[derive(Debug)]
enum Jdk {
    /// That of this computer, which has to be of this version.
    Version(String),
    At(PathBuf),
}

const FORMAT: u64 = 1;

/// An object of the file, and where it is. Each key is asked for once; what is left at the end is unknown.
struct Fields<'a> {
    at: String,
    of: &'a Map<String, Value>,
    known: Vec<&'static str>,
}

impl<'a> Fields<'a> {
    fn new(at: &str, value: &'a Value) -> Result<Fields<'a>, String> {
        let of = value.as_object().ok_or_else(|| format!("{at} must be an object, not {}", kind(value)))?;
        Ok(Fields { at: at.into(), of, known: vec![] })
    }

    fn get(&mut self, key: &'static str) -> Option<&'a Value> {
        self.known.push(key);
        self.of.get(key).filter(|v| !v.is_null())
    }

    fn read<T>(
        &mut self,
        key: &'static str,
        what: &str,
        as_it: impl Fn(&'a Value) -> Option<T>,
    ) -> Result<Option<T>, String> {
        let Some(value) = self.get(key) else { return Ok(None) };
        let wrong = || format!("{} must be {what}, not {}", self.path(key), kind(value));
        as_it(value).map(Some).ok_or_else(wrong)
    }

    fn path(&self, key: &str) -> String {
        if self.at == TOP {
            key.into()
        } else {
            format!("{}.{key}", self.at)
        }
    }

    fn text(&mut self, key: &'static str) -> Result<Option<String>, String> {
        self.read(key, "a string", |v| Some(v.as_str()?.into()))
    }

    fn number(&mut self, key: &'static str) -> Result<Option<u64>, String> {
        self.read(key, "an integer from 0", Value::as_u64)
    }

    fn small(&mut self, key: &'static str) -> Result<Option<u32>, String> {
        self.read(key, "an integer from 0 to 4294967295", |v| v.as_u64()?.try_into().ok())
    }

    fn truth(&mut self, key: &'static str) -> Result<Option<bool>, String> {
        self.read(key, "true or false", Value::as_bool)
    }

    fn texts(&mut self, key: &'static str) -> Result<Vec<String>, String> {
        let all = |v: &Value| v.as_array()?.iter().map(|w| Some(w.as_str()?.into())).collect();
        Ok(self.read(key, "a list of strings", all)?.unwrap_or_default())
    }

    /// Of an object, its names and values.
    fn pairs<T>(
        &mut self,
        key: &'static str,
        what: &str,
        as_it: fn(&Value) -> Option<T>,
    ) -> Result<Vec<(String, T)>, String> {
        let all = |v: &Value| v.as_object()?.iter().map(|(k, v)| Some((k.clone(), as_it(v)?))).collect();
        Ok(self.read(key, what, all)?.unwrap_or_default())
    }

    fn end(self) -> Result<(), String> {
        let Some(key) = self.of.keys().find(|k| !self.known.contains(&k.as_str())) else { return Ok(()) };
        let near = nearest(key, self.known.iter().map(|k| k.to_string()));
        Err(format!("unknown key {}{near}", self.path(key)))
    }
}

/// Reads JSON in which no object has a key twice: the library would keep the last, and say nothing of the other.
fn json(text: &str) -> Result<Value, String> {
    struct Once(Value);

    impl<'de> Deserialize<'de> for Once {
        fn deserialize<D: Deserializer<'de>>(from: D) -> Result<Once, D::Error> {
            from.deserialize_any(Reads).map(Once)
        }
    }

    struct Reads;

    impl<'de> Visitor<'de> for Reads {
        type Value = Value;

        fn expecting(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
            f.write_str("JSON")
        }

        fn visit_bool<E>(self, v: bool) -> Result<Value, E> {
            Ok(v.into())
        }

        fn visit_i64<E>(self, v: i64) -> Result<Value, E> {
            Ok(v.into())
        }

        fn visit_u64<E>(self, v: u64) -> Result<Value, E> {
            Ok(v.into())
        }

        fn visit_f64<E>(self, v: f64) -> Result<Value, E> {
            Ok(v.into())
        }

        fn visit_str<E>(self, v: &str) -> Result<Value, E> {
            Ok(v.into())
        }

        fn visit_unit<E>(self) -> Result<Value, E> {
            Ok(Value::Null)
        }

        fn visit_seq<A: SeqAccess<'de>>(self, mut of: A) -> Result<Value, A::Error> {
            let mut all = vec![];
            while let Some(Once(v)) = of.next_element()? {
                all.push(v);
            }
            Ok(all.into())
        }

        fn visit_map<A: MapAccess<'de>>(self, mut of: A) -> Result<Value, A::Error> {
            let mut all = Map::new();
            while let Some(key) = of.next_key::<String>()? {
                if all.contains_key(&key) {
                    return Err(Error::custom(format!("the key {key:?} is there twice")));
                }
                let Once(v) = of.next_value()?;
                all.insert(key, v);
            }
            Ok(all.into())
        }
    }

    serde_json::from_str::<Once>(text).map(|o| o.0).map_err(|e| e.to_string())
}

/// What the whole file is called.
const TOP: &str = "the file";

fn kind(value: &Value) -> String {
    match value {
        Value::Array(_) => "a list".into(),
        Value::Object(_) => "an object".into(),
        other @ Value::Null | other @ Value::Bool(_) | other @ Value::Number(_) | other @ Value::String(_) => {
            other.to_string()
        }
    }
}

impl WorldFile {
    /// `over`, an object in JSON, has settings of the file's only machine that go before its own, by the same names. Paths in the file
    /// begin at its directory.
    pub fn read(path: &Path, over: &str) -> Result<WorldFile, String> {
        let said = |why: String| format!("{}: {why}", path.display());
        let text = std::fs::read_to_string(path).map_err(|e| said(e.to_string()))?;
        let json = json(&text).map_err(said)?;
        let over = serde_json::from_str(over).map_err(|e| e.to_string())?;
        let mut file =
            WorldFile::of(&json, &Files::Below(path.parent().unwrap_or(Path::new(""))), &over).map_err(said)?;
        file.inputs.push(path.into());
        Ok(file)
    }

    /// The same of a file's text, with what its paths lead to, each by its path from there.
    pub fn of_text(text: &str, files: &BTreeMap<String, Vec<u8>>, over: &str) -> Result<WorldFile, String> {
        let over = json(over)?.as_object().cloned().unwrap_or_default();
        let files = files.iter().map(|(p, b)| (plain(p).to_string_lossy().into(), b.clone())).collect();
        WorldFile::of(&json(text)?, &Files::Given(&files), &over)
    }

    fn of(json: &Value, files: &Files, over: &Map<String, Value>) -> Result<WorldFile, String> {
        let mut top = Fields::new(TOP, json)?;
        let format = top.number("format")?;
        match format {
            Some(FORMAT) => (),
            Some(n) => {
                return Err(format!(
                    "format {n} is not known to this version of determino, which reads format {FORMAT}"
                ))
            }
            None => return Err(format!("no \"format\": it is {FORMAT} for this version of determino")),
        }
        // Only for whoever reads the file.
        top.text("note")?;
        let policy = top.text("policy")?.unwrap_or_default().parse()?;
        let machines = top.read("machines", "a list", Value::as_array)?.filter(|all| !all.is_empty());
        let machines = machines.ok_or("machines is missing: a list of at least one machine")?;
        top.end()?;
        if !over.is_empty() && machines.len() > 1 {
            return Err(format!("{} are for a world of one machine: the file has {}", names(over), machines.len()));
        }
        let mut file = WorldFile {
            machines: vec![],
            policy,
            overridden: vec![],
            inputs: vec![],
            main: String::new(),
            class_path: vec![],
        };
        let given: Vec<u64> = machines.iter().filter_map(|m| m.get("seed")?.as_u64()).collect();
        for (n, machine) in machines.iter().enumerate() {
            let at = format!("machines[{n}]");
            let mut all = Fields::new(&at, machine)?.of.clone();
            for (key, value) in over {
                if all.insert(key.clone(), value.clone()).is_some_and(|own| own != *value) {
                    file.overridden.push(key.clone());
                }
            }
            let machine = file.machine(n, Fields::new(&at, &Value::Object(all))?, files)?;
            if file.machines.iter().any(|m| m.name == machine.name) {
                return Err(format!("{at}.name: another machine is called {}", machine.name));
            }
            file.machines.push(machine);
        }
        // So that no two machines have the same. The first has that of a machine made by hand, which is none.
        for (n, machine) in file.machines.iter_mut().enumerate().skip(1) {
            let free = || (n as u64..).step_by(machines.len()).find(|seed| !given.contains(seed));
            machine.settings.seed = machine.settings.seed.or_else(free);
        }
        Ok(file)
    }

    fn machine(&mut self, number: usize, mut m: Fields, all: &Files) -> Result<MachineSetup, String> {
        m.text("note")?;
        let name = m.text("name")?.unwrap_or_else(|| format!("m{number}"));
        let memory = m.text("memory")?.unwrap_or("plain".into());
        let memory =
            Memory::named(&memory).ok_or_else(|| format!("{}: there is no memory {memory}", m.path("memory")))?;
        let jdk = m.get("jdk").map(|v| jdk(v, &m.path("jdk"), all)).transpose()?;
        let class_path = m.read("class_path", "a list", Value::as_array)?.filter(|all| !all.is_empty());
        let at = m.path("class_path");
        let class_path = class_path.ok_or_else(|| format!("{at} is missing: a list of directories and JAR files"))?;
        let class_path = class_path.iter().map(|e| entry(e, &at, all)).collect::<Result<Vec<_>, _>>()?;
        self.inputs.extend(class_path.iter().cloned());
        let program = all.program(&class_path).map_err(|e| format!("{at}: {e}"))?;
        let main = m.text("main")?.unwrap_or_default();
        if main.is_empty() && !(class_path.len() == 1 && all.is_file(&class_path[0])) {
            return Err(format!("{} is missing: the main class", m.path("main")));
        }
        if number == 0 {
            (self.main, self.class_path) = (main.clone(), class_path.clone());
        }
        let mut files = vec![];
        let at = m.path("files");
        for (to, from) in m.read("files", "an object", Value::as_object)?.into_iter().flatten() {
            files.push((to.clone(), self.content(from, &format!("{at}[{to:?}]"), all)?));
            if !to.starts_with('/') {
                return Err(format!("{at}[{to:?}]: the path on the machine must begin with /"));
            }
        }
        let text = |v: &Value| Some(v.as_str()?.to_string());
        let environment = m.pairs("environment", "an object with strings", text)?;
        let settings = Settings {
            jvm: m.text("jvm")?,
            pace: m.number("pace")?,
            start_time: m
                .text("start_time")?
                .map(|t| parse_time(&t))
                .transpose()
                .map_err(|e| format!("{}: {e}", m.path("start_time")))?,
            seed: m.number("seed")?,
            stack: m.small("stack")?.unwrap_or(0),
            heap: m.number("heap")?.unwrap_or(0),
            collects: m.truth("gc")?,
            disk: m.text("disk")?,
            bits: m.small("bits")?,
            ipv6: m.truth("ipv6")?.unwrap_or(false),
            processors: m.small("processors")?,
            user: m.small("user")?,
            working_directory: m.text("working_directory")?,
            options: m.texts("options")?,
            arguments: m.texts("arguments")?,
            environment: environment.into_iter().map(|(name, value)| format!("{name}={value}")).collect(),
            quirks: m.pairs("quirks", "an object with true or false", Value::as_bool)?,
        };
        m.end()?;
        Ok(MachineSetup { name, main, program, memory, jdk, settings, files })
    }

    /// Of a file on the machine's disk: `{"text": ...}`, or `{"path": ...}` of one on this computer.
    fn content(&mut self, value: &Value, at: &str, files: &Files) -> Result<Vec<u8>, String> {
        let mut f = Fields::new(at, value)?;
        let (text, path) = (f.text("text")?, f.text("path")?);
        f.end()?;
        match (text, path) {
            (Some(text), None) => Ok(text.into_bytes()),
            (None, Some(path)) => {
                let path = files.path(&path);
                let bytes = files.read(&path).map_err(|e| format!("{at}: {}: {e}", path.display()))?;
                self.inputs.push(path);
                Ok(bytes)
            }
            _ => Err(format!("{at} must have either \"text\" or \"path\"")),
        }
    }

    /// The machines, each with its JVM begun. `jdks` opens the JDK in a directory, or without one this computer's.
    pub fn build(self, jdks: impl Fn(Option<&Path>) -> Result<Image, String>) -> Result<Vec<Machine>, String> {
        self.machines.into_iter().map(|m| m.build(&jdks)).collect()
    }
}

impl MachineSetup {
    fn build(self, jdks: impl Fn(Option<&Path>) -> Result<Image, String>) -> Result<Machine, String> {
        let said = |why: String| format!("machine {}: {why}", self.name);
        let jdk = match &self.jdk {
            Some(Jdk::At(path)) => jdks(Some(path)).map_err(said)?,
            _ => jdks(None).map_err(said)?,
        };
        if let Some(Jdk::Version(wanted)) = &self.jdk {
            let has = jdk.version().map(|v| v.to_string()).unwrap_or_default();
            if has != *wanted {
                let home = jdk.home().display();
                return Err(said(format!(
                    "the file asks for JDK {wanted}, and the one in {home} is {has}: set JAVA_HOME to a JDK {wanted}, or give a directory"
                )));
            }
        }
        let mut m = match &self.program {
            Program::Here(path) => java_machine_on(jdk, &self.name, self.memory, path, None, &self.main),
            Program::Given(files, names) => {
                let main = if self.main.is_empty() { names } else { &self.main };
                java_machine_of(jdk, &self.name, self.memory, files, names, main)
            }
        }
        .map_err(said)?;
        self.settings.apply(&mut m).map_err(said)?;
        for (path, bytes) in self.files {
            m.disk.put(&path, bytes).map_err(|e| format!("machine {}: {path}: {e:?}", self.name))?;
        }
        started(m).map_err(|why| format!("machine {}: {why}", self.name))
    }
}

fn names(all: &Map<String, Value>) -> String {
    all.keys().map(String::as_str).collect::<Vec<_>>().join(", ")
}

/// `"21"`, or `{"path": "/opt/jdk-21"}`.
fn jdk(value: &Value, at: &str, files: &Files) -> Result<Jdk, String> {
    if let Some(version) = value.as_str() {
        return Ok(Jdk::Version(version.into()));
    }
    if !value.is_object() {
        return Err(format!("{at} must be a version such as \"21\" or {{\"path\": DIRECTORY}}, not {}", kind(value)));
    }
    let mut f = Fields::new(at, value)?;
    let path = f.text("path")?.ok_or_else(|| format!("{at}.path is missing"))?;
    f.end()?;
    Ok(Jdk::At(files.path(&path)))
}

/// A directory or a JAR that is there. What is to be fetched first is refused by its name.
fn entry(value: &Value, at: &str, files: &Files) -> Result<PathBuf, String> {
    let fetched =
        |what: &str| format!("{at}: {what} is not downloaded here: put the JAR beside the file and name that");
    let Some(path) = value.as_str() else {
        let url = value.get("url").and_then(Value::as_str);
        return Err(url.map_or_else(|| format!("{at} must be a list of strings, and has {}", kind(value)), fetched));
    };
    if path.starts_with("maven:") || path.starts_with("https:") {
        return Err(fetched(path));
    }
    let path = files.path(path);
    match files.exists(&path) {
        true => Ok(path),
        false => Err(format!("{at}: {} does not exist", path.display())),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn refused(file: Value) -> String {
        WorldFile::of(&file, &Files::Below(Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/tests"))), &Map::new())
            .unwrap_err()
    }

    fn machine(of: Value) -> Value {
        let mut all = json!({"main": "Main", "class_path": ["guests/classes"]});
        all.as_object_mut().unwrap().extend(of.as_object().unwrap().clone());
        json!({"format": 1, "machines": [all]})
    }

    #[test]
    fn what_is_wrong_in_a_file_is_said_with_its_place() {
        for (file, said) in [
            (json!([]), "the file must be an object, not a list"),
            (json!({"machines": []}), "no \"format\": it is 1 for this version of determino"),
            (json!({"format": 2}), "format 2 is not known to this version of determino, which reads format 1"),
            (json!({"format": 1, "machines": []}), "machines is missing: a list of at least one machine"),
            (json!({"format": 1, "machine": [1]}), "machines is missing: a list of at least one machine"),
            (machine(json!({"enviroment": {}})), "unknown key machines[0].enviroment: did you mean environment?"),
            (machine(json!({"heap": "1g"})), "machines[0].heap must be an integer from 0, not \"1g\""),
            (machine(json!({"options": "-ea"})), "machines[0].options must be a list of strings, not \"-ea\""),
            (machine(json!({"memory": "arn"})), "machines[0].memory: there is no memory arn"),
            (
                machine(json!({"class_path": ["maven:a:b:1"]})),
                "machines[0].class_path: maven:a:b:1 is not downloaded here: put the JAR beside the file and name that",
            ),
            (
                machine(json!({"class_path": null})),
                "machines[0].class_path is missing: a list of directories and JAR files",
            ),
            (machine(json!({"main": null})), "machines[0].main is missing: the main class"),
            (machine(json!({"files": {"/a": {}}})), "machines[0].files[\"/a\"] must have either \"text\" or \"path\""),
            (
                machine(json!({"files": {"a": {"text": ""}}})),
                "machines[0].files[\"a\"]: the path on the machine must begin with /",
            ),
            (
                machine(json!({"jdk": 21})),
                "machines[0].jdk must be a version such as \"21\" or {\"path\": DIRECTORY}, not 21",
            ),
        ] {
            assert_eq!(refused(file), said);
        }
    }

    #[test]
    fn a_key_that_is_there_twice_is_refused() {
        let said =
            WorldFile::of_text("{\"format\": 1, \"machines\": [{\"heap\": 1, \"heap\": 2}]}", &BTreeMap::new(), "{}");
        assert_eq!(said.unwrap_err(), "the key \"heap\" is there twice at line 1 column 45");
    }

    #[test]
    fn no_two_machines_have_the_same_seed_unless_the_file_says_so() {
        let one = |seed: Value| json!({"main": "Main", "class_path": ["guests/classes"], "seed": seed});
        let here = &Files::Below(Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/tests")));
        let seeds = |all: [Value; 3]| {
            let file = json!({"format": 1, "machines": all.map(one)});
            let file = WorldFile::of(&file, here, &Map::new()).unwrap();
            file.machines.iter().map(|m| m.settings.seed).collect::<Vec<_>>()
        };
        assert_eq!(seeds([json!(null), json!(null), json!(null)]), [None, Some(1), Some(2)]);
        assert_eq!(seeds([json!(1), json!(null), json!(null)]), [Some(1), Some(4), Some(2)]);
        assert_eq!(seeds([json!(7), json!(7), json!(null)]), [Some(7), Some(7), Some(2)]);
    }

    #[test]
    fn a_path_among_given_files_is_found_however_it_is_written() {
        let files = ["Main.class", "./a/b/Other.class", "../lib/x.jar", "in.txt"].map(|p| (p.to_string(), vec![1]));
        for (class_path, on_it) in [
            (json!(["."]), &["Main.class", "a/b/Other.class", "in.txt"][..]),
            (json!(["./"]), &["Main.class", "a/b/Other.class", "in.txt"]),
            (json!(["a/./b"]), &["a/b/Other.class"]),
            (json!(["a/c/../b/"]), &["a/b/Other.class"]),
            (json!(["a", "../lib/x.jar"]), &["a/b/Other.class", "parent/lib/x.jar"]),
        ] {
            let file =
                machine(json!({"class_path": class_path, "files": {"/in": {"path": "a/../in.txt"}}})).to_string();
            let file =
                WorldFile::of_text(&file, &files.clone().into(), "{}").unwrap_or_else(|e| panic!("{class_path}: {e}"));
            let Program::Given(all, names) = &file.machines[0].program else { panic!("not given") };
            assert_eq!(all.keys().collect::<Vec<_>>(), on_it, "{names}");
        }
        let missing = WorldFile::of_text(&machine(json!({"class_path": ["../a"]})).to_string(), &files.into(), "{}");
        assert!(missing.unwrap_err().contains("../a does not exist"));
    }

    #[test]
    fn the_callers_settings_go_before_the_files() {
        let over = json!({"memory": "arm", "main": "Main", "seed": 3}).as_object().unwrap().clone();
        let here = &Files::Below(Path::new(concat!(env!("CARGO_MANIFEST_DIR"), "/tests")));
        let file = WorldFile::of(&machine(json!({"memory": "x86"})), here, &over).unwrap();
        assert_eq!(file.overridden, ["memory"]);
        assert_eq!(file.machines[0].settings.seed, Some(3));
        let mut two = machine(json!({}));
        let one = two["machines"][0].clone();
        two["machines"].as_array_mut().unwrap().push(one);
        let said = WorldFile::of(&two, here, &over).unwrap_err();
        assert_eq!(said, "main, memory, seed are for a world of one machine: the file has 2");
    }
}
