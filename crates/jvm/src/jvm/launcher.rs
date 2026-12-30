//! The command `java`, when a program on the machine starts it.

use crate::disk::{letters, Disk, Place};
use crate::jvm::Jvm;

/// Of the options that say how a JVM does its work: these change nothing here.
const NOTHING: [&str; 12] = [
    "-server",
    "-Xms",
    "-Xmn",
    "-Xshare:",
    "-Xint",
    "-Xbatch",
    "-XX:TieredStopAtLevel=",
    "-XX:+TieredCompilation",
    "-XX:-TieredCompilation",
    "-XX:MaxMetaspaceSize=",
    "-XX:+HeapDumpOnOutOfMemoryError",
    "-XX:-HeapDumpOnOutOfMemoryError",
];

pub(crate) fn does_nothing(option: &str) -> bool {
    NOTHING.iter().any(|n| option.starts_with(n)) || is_collector(option)
}

/// A number of bytes as `-Xmx` has it: `64m`.
pub(crate) fn bytes(text: &str) -> Option<u64> {
    let (number, times) = match text.char_indices().last()? {
        (at, 'k' | 'K') => (&text[..at], 1 << 10),
        (at, 'm' | 'M') => (&text[..at], 1 << 20),
        (at, 'g' | 'G') => (&text[..at], 1 << 30),
        _ => (text, 1),
    };
    number.parse::<u64>().ok()?.checked_mul(times)
}

/// `lib/*` in a class path is each jar there.
fn wildcards(path: &str, directory: &str, disk: &Disk) -> String {
    let jars = |part: &str| {
        let below = part.strip_suffix('*').filter(|b| b.is_empty() || b.ends_with('/'))?;
        let whole = if below.starts_with('/') { below.to_string() } else { format!("{directory}/{below}") };
        let Ok(Place::Node(at)) = disk.find(&whole) else { return None };
        let names = disk.directory(at)?.keys().filter(|n| n.ends_with(".jar") || n.ends_with(".JAR"));
        Some(names.map(|n| format!("{below}{n}")).collect::<Vec<_>>().join(":")).filter(|all| !all.is_empty())
    };
    path.split(':').map(|part| jars(part).unwrap_or(part.into())).collect::<Vec<_>>().join(":")
}

/// The names that a word with `*` or `?` stands for, in the order in which Windows lists them; none if there are none.
fn matching(word: &str, directory: &str, disk: &Disk) -> Option<Vec<String>> {
    let (above, pattern) = word.rfind(['\\', '/']).map_or(("", word), |at| word.split_at(at + 1));
    let whole = crate::disk::windows::inside(&format!("{}\\{above}", crate::disk::windows::outside(directory)));
    let whole =
        if above.contains(':') || above.starts_with(['\\', '/']) { crate::disk::windows::inside(above) } else { whole };
    let mut names = disk.listed(&disk.find(&whole.ok()?).ok()?)?;
    let pattern: Vec<char> = letters::large(pattern).chars().collect();
    names.retain(|n| fits(&letters::large(n).chars().collect::<Vec<_>>(), &pattern));
    let above = above.replace('/', "\\");
    let above = above.strip_prefix(r".\").unwrap_or(&above);
    Some(names.iter().map(|n| format!("{above}{n}")).collect()).filter(|all: &Vec<_>| !all.is_empty())
}

fn fits(name: &[char], pattern: &[char]) -> bool {
    match pattern {
        [] => name.is_empty(),
        ['*', rest @ ..] => (0..=name.len()).any(|n| fits(&name[n..], rest)),
        [first, rest @ ..] => name.first().is_some_and(|c| *first == '?' || c == first) && fits(&name[1..], rest),
    }
}

impl Jvm {
    /// The JVM that these words after `java` start, of the same JDK as this one. With each word, whether it stands for names
    /// on the disk: on Windows `java.exe` looks for those itself.
    pub fn launched(
        like: &Jvm,
        words: &[(String, bool)],
        environment: &[String],
        directory: &str,
        disk: &Disk,
    ) -> Result<Jvm, String> {
        let is_windows = like.system.is_windows();
        let of = |name: &str| {
            let is = |n: &str| if is_windows { n.eq_ignore_ascii_case(name) } else { n == name };
            environment.iter().find_map(|e| e.split_once('=').filter(|e| is(e.0)).map(|e| e.1))
        };
        // On Windows a path as the disk has it, or from the process's directory.
        let here = |path: &str| -> Result<String, String> {
            let is_whole = path.starts_with(['\\', '/']) || path.as_bytes().get(1) == Some(&b':');
            if !is_windows || !is_whole {
                return Ok(if is_windows { path.replace('\\', "/") } else { path.into() });
            }
            let (path, star) = path.strip_suffix('*').map_or((path, ""), |p| (p, "*"));
            crate::disk::windows::inside(path)
                .map(|p| p + star)
                .map_err(|e| format!("not emulated: the class path {path}: {e}"))
        };
        for name in ["JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS"] {
            if of(name).is_some() {
                return Err(format!("not emulated: the environment variable {name} of a JVM that a process starts"));
            }
        }
        let mut path = of("CLASSPATH").unwrap_or("").to_string();
        let mut options = Vec::new();
        let mut left = words.iter();
        let mut words = left.by_ref().map(|w| &*w.0);
        let (mut is_jar, mut modules, mut is_module) = (false, None, false);
        let main = loop {
            let Some(word) = words.next() else { return Err("not emulated: java without a main class".into()) };
            let mut value = || words.next().ok_or(format!("not emulated: java {word} without what it is about"));
            match word {
                "-jar" => {
                    is_jar = true;
                    break value()?;
                }
                "-m" | "--module" => {
                    is_module = true;
                    break value()?;
                }
                "-cp" | "-classpath" | "--class-path" => path = value()?.into(),
                "-p" | "--module-path" => modules = Some(value()?.to_string()),
                "--add-exports" | "--add-opens" | "--add-reads" | "--add-modules" => {
                    options.push(format!("{word}={}", value()?));
                }
                _ if !word.starts_with('-') => break word,
                _ => match (
                    word.strip_prefix("--class-path="),
                    word.strip_prefix("--module-path="),
                    word.strip_prefix("--module="),
                ) {
                    (Some(p), ..) => path = p.into(),
                    (_, Some(p), _) => modules = Some(p.to_string()),
                    (.., Some(m)) => {
                        is_module = true;
                        break m;
                    }
                    _ => options.push(word.into()),
                },
            }
        };
        let main = if is_jar { here(main)? } else { main.to_string() };
        if is_windows {
            path = path.split(';').map(here).collect::<Result<Vec<_>, _>>()?.join(":");
        }
        if let Some(p) = modules.or(is_module.then(String::new)) {
            options.insert(0, format!("--module-path={p}"));
        }
        // Where the disk has it.
        let at =
            if is_windows { crate::disk::windows::inside(directory).map_err(String::from)? } else { directory.into() };
        if is_jar && !main.ends_with(".jar") {
            return Err(format!("not emulated: java -jar {main}, whose name doesn't end in .jar"));
        }
        let path = if path.is_empty() && is_module {
            path
        } else if path.is_empty() {
            ".".into()
        } else {
            wildcards(&path, &at, disk)
        };
        let mut new = Jvm::with_path(&main, if is_jar { &main } else { &path }, like.version);
        new.on_the_machine_of(like);
        for o in options {
            new.option(&o).map_err(|e| format!("not emulated, of a JVM that a process starts: {e}"))?;
        }
        if is_module {
            new.is_module(&main);
        }
        new.arguments = left
            .flat_map(|(word, is_wild)| match is_wild {
                true => matching(word, &at, disk).unwrap_or(vec![word.clone()]),
                false => vec![word.clone()],
            })
            .collect();
        new.environment = environment.to_vec();
        new.directory = directory.into();
        Ok(new)
    }
}

/// Which collector there is makes no difference here.
fn is_collector(option: &str) -> bool {
    option.starts_with("-XX:+Use") && option.ends_with("GC")
}
