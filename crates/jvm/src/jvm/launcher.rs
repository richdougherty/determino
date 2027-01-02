//! The command `java`, when a program on the machine starts it.

use crate::disk::{letters, Disk, Place};
use crate::jvm::asks::ends;
use crate::jvm::Jvm;

/// Of the options that say how a JVM does its work: these change nothing here.
const NOTHING: [&str; 9] = [
    "-server",
    "-Xint",
    "-Xmixed",
    "-Xcomp",
    "-Xbatch",
    "-Xnoclassgc",
    "-Xdebug",
    "-XX:+UnlockExperimentalVMOptions",
    "-XX:+UseCompressedOops",
];

/// The same, and only OpenJ9 has them.
const NOTHING_TO_OPENJ9: [&str; 8] = [
    "-Xaggressive",
    "-Xcompressedrefs",
    "-Xdump:",
    "-Xgcthreads",
    "-Xquickstart",
    "-Xscmx",
    "-Xshareclasses",
    "-Xtune:",
];

/// The same, switched on by `-XX:+` or off by `-XX:-`.
const IDLE_SWITCHES: [&str; 20] = [
    "AlwaysPreTouch",
    "BackgroundCompilation",
    "CreateCoredumpOnCrash",
    "G1UseAdaptiveIHOP",
    "HeapDumpOnOutOfMemoryError",
    "OmitStackTraceInFastThrow",
    "ParallelRefProcEnabled",
    "PerfDisableSharedMem",
    "PreserveFramePointer",
    "ScavengeBeforeFullGC",
    "SegmentedCodeCache",
    "TieredCompilation",
    "UseAdaptiveSizePolicy",
    "UseCodeCacheFlushing",
    "UseContainerSupport",
    "UseDynamicNumberOfGCThreads",
    "UseNUMA",
    "UsePerfData",
    "UseStringDeduplication",
    "UseTransparentHugePages",
];

/// The same with a value, `-XX:NAME=VALUE`.
const IDLE_VALUES: [&str; 33] = [
    "CICompilerCount",
    "CompileThreshold",
    "CompressedClassSpaceSize",
    "ConcGCThreads",
    "ErrorFile",
    "G1HeapRegionSize",
    "G1HeapWastePercent",
    "G1MaxNewSizePercent",
    "G1MixedGCCountTarget",
    "G1NewSizePercent",
    "G1ReservePercent",
    "GCPauseIntervalMillis",
    "GCTimeRatio",
    "HeapDumpPath",
    "InitialCodeCacheSize",
    "InitialHeapSize",
    "InitialRAMPercentage",
    "InitiatingHeapOccupancyPercent",
    "MaxGCPauseMillis",
    "MaxHeapFreeRatio",
    "MaxMetaspaceSize",
    "MaxTenuringThreshold",
    "MetaspaceSize",
    "MinHeapFreeRatio",
    "MinRAMPercentage",
    "NewRatio",
    "ParallelGCThreads",
    "ReservedCodeCacheSize",
    "SoftMaxHeapSize",
    "SoftRefLRUPolicyMSPerMB",
    "StringTableSize",
    "SurvivorRatio",
    "TieredStopAtLevel",
];

/// These are read where they matter: see [`Jvm::is_given`].
const SWITCHES: [&str; 3] = ["CrashOnOutOfMemoryError", "DisableExplicitGC", "ExitOnOutOfMemoryError"];

pub(crate) fn does_nothing(option: &str) -> bool {
    let is_one_of = |names: &[&str], name: &str| names.contains(&name);
    match option.strip_prefix("-XX:") {
        Some(o)
            if o.starts_with(['+', '-']) && (is_one_of(&IDLE_SWITCHES, &o[1..]) || is_one_of(&SWITCHES, &o[1..])) =>
        {
            true
        }
        Some(o) if o.split_once('=').is_some_and(|(name, _)| is_one_of(&IDLE_VALUES, name)) => true,
        _ => NOTHING.contains(&option) || ["-Xms", "-Xshare:"].iter().any(|n| option.starts_with(n)),
    }
}

pub(crate) fn does_nothing_to_openj9(option: &str) -> bool {
    NOTHING_TO_OPENJ9.iter().any(|n| option.starts_with(n))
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
    let whole =
        crate::disk::windows::to_disk_path(&format!("{}\\{above}", crate::disk::windows::to_windows_path(directory)));
    let whole = if above.contains(':') || above.starts_with(['\\', '/']) {
        crate::disk::windows::to_disk_path(above)
    } else {
        whole
    };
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

/// The JDK's other programs: each starts a JVM with these words before its own. Those that look into another JVM aren't here.
const TOOLS: [(&str, &str, &[&str]); 12] = [
    ("jar", "jdk.jartool/sun.tools.jar.Main", &[]),
    ("jarsigner", "jdk.jartool/sun.security.tools.jarsigner.Main", &[]),
    ("javac", "jdk.compiler/com.sun.tools.javac.Main", &["--add-modules=ALL-DEFAULT"]),
    ("javadoc", "jdk.javadoc/jdk.javadoc.internal.tool.Main", &["--add-modules=ALL-DEFAULT"]),
    ("javap", "jdk.jdeps/com.sun.tools.javap.Main", &[]),
    ("jdeprscan", "jdk.jdeps/com.sun.tools.jdeprscan.Main", &[]),
    ("jdeps", "jdk.jdeps/com.sun.tools.jdeps.Main", &[]),
    ("jimage", "jdk.jlink/jdk.tools.jimage.Main", &[]),
    ("jlink", "jdk.jlink/jdk.tools.jlink.internal.Main", &["--add-modules=ALL-DEFAULT"]),
    ("jmod", "jdk.jlink/jdk.tools.jmod.Main", &[]),
    ("keytool", "java.base/sun.security.tools.keytool.Main", &[]),
    ("serialver", "jdk.compiler/sun.tools.serialver.SerialVer", &[]),
];

/// The words for `java` that the tool of this name begins with; a word of its own that begins with `-J` is for that too.
pub fn tool(name: &str, words: Vec<(String, bool)>) -> Option<Vec<(String, bool)>> {
    let (_, main, first) = TOOLS.iter().find(|t| t.0 == name)?;
    let (of_java, own): (Vec<_>, Vec<_>) = words.into_iter().partition(|w| w.0.starts_with("-J"));
    let of_java = of_java.into_iter().map(|(w, is)| (w[2..].to_string(), is));
    let plain = |w: &str| (w.to_string(), false);
    let first = first.iter().copied().map(plain);
    Some(first.chain(of_java).chain([plain("-m"), plain(main)]).chain(own).collect())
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
            crate::disk::windows::to_disk_path(path)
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
        let (mut is_jar, mut modules, mut is_module, mut tells) = (false, None, false, false);
        let main = loop {
            let Some(word) = words.next() else {
                if tells {
                    break "";
                }
                return Err("not emulated: java without a main class".into());
            };
            tells |= ends(word);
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
                "--add-exports"
                | "--add-opens"
                | "--add-reads"
                | "--add-modules"
                | "--enable-native-access"
                | "--limit-modules"
                | "--upgrade-module-path"
                | "--patch-module" => {
                    options.push(format!("{word}={}", value()?));
                }
                "--finalization" if like.version.takes_finalization_in_two_words => {
                    options.push(format!("{word}={}", value()?));
                }
                "--illegal-final-field-mutation" | "--enable-final-field-mutation"
                    if like.version.has_final_mutation_options =>
                {
                    options.push(format!("{word}={}", value()?));
                }
                "--source" => options.push(format!("-Djdk.internal.javac.source={}", value()?)),
                "-d" | "--describe-module" => options.push(format!("--describe-module={}", value()?)),
                "-version" => {
                    options.push(word.into());
                    break "";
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
        let is_there = |name: &str| {
            let name = here(name).unwrap_or_default();
            let at = if is_windows { crate::disk::windows::to_disk_path(directory) } else { Ok(directory.into()) };
            let whole = if name.starts_with('/') { name } else { format!("{}/{name}", at.unwrap_or_default()) };
            matches!(disk.find(&whole), Ok(Place::Node(_)))
        };
        let is_source = !is_jar
            && !is_module
            && ((main.ends_with(".java") && is_there(&main))
                || options.iter().any(|o| o.starts_with("-Djdk.internal.javac.source=")));
        if is_source {
            options.push("--source-launcher".into());
        }
        if is_windows {
            path = path.split(';').map(here).collect::<Result<Vec<_>, _>>()?.join(":");
        }
        if let Some(p) = modules.or(is_module.then(String::new)) {
            options.insert(0, format!("--module-path={p}"));
        }
        // Where the disk has it.
        let at = if is_windows {
            crate::disk::windows::to_disk_path(directory).map_err(String::from)?
        } else {
            directory.into()
        };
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
        if is_source {
            new.arguments.push(main);
        }
        let arguments = left.flat_map(|(word, is_wild)| match is_wild {
            true => matching(word, &at, disk).unwrap_or(vec![word.clone()]),
            false => vec![word.clone()],
        });
        new.arguments.extend(arguments);
        new.environment = environment.to_vec();
        new.directory = directory.into();
        Ok(new)
    }
}
