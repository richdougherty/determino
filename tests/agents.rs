//! Java agents: what they see and change, against what a real JVM printed (`tests/guests/agents`).

use determino::drive::Run;
use determino::drive::{java_machine_on, java_machine_with};
use determino::jvm::image::Image;
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
use determino::os::Program;
use determino::world::World;
use std::path::Path;

fn java(main: &str, class_path: &str, memory: Memory) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/agents/files");
    let mut w = World::default();
    w.add(java_machine_with("m0", memory, &classes, class_path, main).unwrap());
    w
}

fn with_an_agent(memory: Memory, agent: &str) -> World {
    let mut w = java("Changing", ".", memory);
    for o in [agent, "-Dversions=/app/versions"] {
        w.machines[0].add_option(o).unwrap();
    }
    w
}

/// It is told of the program's classes and changes one as it loads, then others while calls of them are under way.
#[test]
fn a_java_agent_changes_classes_as_on_a_real_jvm() {
    for memory in [Memory::plain(), Memory::arm(Runs::Interpreter)] {
        let mut w = with_an_agent(memory, "-javaagent:agent.jar=opts=1");
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), include_str!("guests/agents/Changing.expected"));
    }
}

/// Also of a class that another needs, and of those of the platform's loader; and not of what it loads itself as it is asked.
#[test]
fn a_java_agent_is_told_of_the_jdks_classes() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let mut all = vec![(None, Memory::plain()), (None, Memory::arm(Runs::Interpreter))];
    all.extend(Image::of(Path::new(&home)).ok().map(|jdk| (Some(jdk), Memory::plain())));
    for (jdk, memory) in all {
        let mut w = java("OfTheJdks", ".", memory.clone());
        if let Some(jdk) = jdk {
            let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/agents/files");
            w = World::default();
            w.add(java_machine_on(jdk, "m0", memory, &classes, None, "OfTheJdks").unwrap());
        }
        w.machines[0].add_option("-javaagent:agent.jar=opts=1").unwrap();
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), include_str!("guests/agents/OfTheJdks.expected"));
    }
}

/// By `sun.tools.attach`, from itself and from another JVM of the machine. The class was there before the agent.
#[test]
fn an_agent_is_attached_to_a_jvm_that_runs() {
    let mut w = java("Attaching", ".,versions/boot.jar", Memory::plain());
    w.machines[0].add_option("-Djdk.attach.allowAttachSelf=true").unwrap();
    w.machines[0].set_arguments(&["/app/agent.jar".to_string()]);
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), include_str!("guests/agents/Attaching.expected"));
}

/// Where a real JVM ran for what is expected: its files are named from there.
fn in_the_programs_folder(w: &mut World) {
    let process = &mut w.machines[0].processes[0];
    process.directory = "/app".into();
    let Program::Jvm(j) = &mut process.program else { panic!("a JVM") };
    j.directory = "/app".into();
}

/// The list of JVMs, processes that aren't there, and jars that are no agents. Then the same agent twice.
#[test]
fn who_attaches_is_told_of_what_isnt_there() {
    let mut w = java("Attaches", ".,versions/boot.jar", Memory::plain());
    w.machines[0].add_option("-Djdk.attach.allowAttachSelf=true").unwrap();
    w.machines[0].set_arguments(&["agent.jar", "versions/boot.jar"].map(String::from));
    in_the_programs_folder(&mut w);
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), include_str!("guests/agents/Attaches.expected"));
}

/// Its library does it in Java, by a socket. What is expected has no numbers of ports. Not run without a Semeru.
#[test]
fn an_agent_is_attached_on_a_semeru_as_on_a_real_one() {
    let files = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/agents");
    for version in ["17", "21", "25"] {
        let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
            println!("not run: no SEMERU{version}");
            continue;
        };
        for (main, arguments) in [("Attaching", &["agent.jar"][..]), ("Attaches", &["agent.jar", "versions/boot.jar"])]
        {
            let mut w = World::default();
            let jdk = Image::of(Path::new(&home)).unwrap();
            let path = Some(".,versions/boot.jar");
            w.add(java_machine_on(jdk, "m0", Memory::plain(), &files.join("files"), path, main).unwrap());
            w.machines[0].set_jvm("openj9").unwrap();
            w.machines[0].add_option("-Djdk.attach.allowAttachSelf=true").unwrap();
            w.machines[0].set_arguments(&arguments.iter().map(|a| a.to_string()).collect::<Vec<_>>());
            in_the_programs_folder(&mut w);
            w.run(&Run::default()).unwrap();
            let console = w.console(0).to_string();
            let mut parts = console.split("portNumber: ");
            let first = parts.next().unwrap().to_string();
            let said =
                parts.fold(first, |all, p| all + "portNumber: N" + p.trim_start_matches(|c: char| c.is_ascii_digit()));
            let expected = std::fs::read_to_string(files.join(format!("on-openj9/{main}-{version}.expected"))).unwrap();
            assert_eq!(said, expected, "{main} on {version}");
        }
    }
}

#[test]
fn a_java_agent_that_cant_begin_ends_the_jvm() {
    for (agent, says) in [
        ("-javaagent:agent.jar=throw", "Caused by: java.lang.IllegalStateException: from premain\n"),
        ("-javaagent:versions/boot.jar", "Failed to find Premain-Class manifest attribute in "),
        ("-javaagent:absent.jar", "Error opening zip file or JAR manifest missing : "),
    ] {
        let mut w = with_an_agent(Memory::plain(), agent);
        w.run(&Run::default()).unwrap();
        assert!(w.console(0).contains(says) && !w.console(0).contains("Plain"), "{agent}: {}", w.console(0));
    }
}

/// There a class has its protection domain in a field. What the program prints is the same.
#[test]
fn a_java_agent_changes_classes_of_jdk_25() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return println!("no JDK 25 at {home}") };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/agents/files");
    let mut w = World::default();
    w.add(java_machine_on(jdk, "m0", Memory::plain(), &classes, None, "Changing").unwrap());
    for o in ["-javaagent:agent.jar=opts=1", "-Dversions=/app/versions"] {
        w.machines[0].add_option(o).unwrap();
    }
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), include_str!("guests/agents/Changing.expected"));
}

/// OpenJ9 with its own class library says how it refuses some changes, and loads the types in `main`'s class later. Not run
/// without a Semeru, whose folder the environment tells.
#[test]
fn a_java_agent_changes_classes_on_a_semeru_as_on_a_real_one() {
    for version in ["SEMERU17", "SEMERU21", "SEMERU25"] {
        let Ok(home) = std::env::var(version) else {
            println!("not run: no {version}");
            continue;
        };
        let mut w = World::default();
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/agents/files");
        let jdk = Image::of(Path::new(&home)).unwrap();
        w.add(java_machine_on(jdk, "m0", Memory::plain(), &classes, None, "Changing").unwrap());
        w.machines[0].set_jvm("openj9").unwrap();
        for o in ["-javaagent:agent.jar=opts=1", "-Dversions=/app/versions"] {
            w.machines[0].add_option(o).unwrap();
        }
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), include_str!("guests/agents/Changing.openj9.expected"), "{version}");
    }
}

/// A prefix for native methods, whose machine code is then found by the old name: one of the JDK's, and one that no
/// library has. A Boot-Class-Path, with a jar that isn't there. Which classes a loader was asked for.
#[test]
fn a_java_agent_wraps_native_methods() {
    let asm = "--add-exports=java.base/jdk.internal.org.objectweb.asm=ALL-UNNAMED";
    let mut w = java("Wrapped", "wraps.jar", Memory::plain());
    for o in [asm, "-javaagent:wraps.jar=opts"] {
        w.machines[0].add_option(o).unwrap();
    }
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), include_str!("guests/agents/Wrapped.expected"));
    // The same agent, that the program's own jar starts.
    let mut w = java("wraps.jar", ".", Memory::plain());
    w.machines[0].add_option(asm).unwrap();
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), include_str!("guests/agents/WrappedByJar.expected"));
}

/// The class above a hidden one of the JDK's loads while that one is defined, and an agent is told of it first.
#[test]
fn an_agent_is_told_of_the_class_above_a_hidden_one() {
    let files = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/agents/files");
    let jdk_25 = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let semeru = std::env::var("SEMERU25").ok();
    for (home, jvm) in [(Some(jdk_25), "hotspot"), (semeru, "openj9")] {
        let Some(jdk) = home.and_then(|h| Image::of(Path::new(&h)).ok()) else {
            println!("not run: no JDK 25 with {jvm}");
            continue;
        };
        let mut w = World::default();
        w.add(java_machine_on(jdk, "m0", Memory::plain(), &files, None, "Hidden").unwrap());
        w.machines[0].set_jvm(jvm).unwrap();
        w.machines[0].add_option("-javaagent:hidden.jar").unwrap();
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), include_str!("guests/agents/Hidden.expected"), "{jvm}");
    }
}

/// Simple: without the options that a Semeru's file of default options holds.
#[test]
fn a_semeru_says_what_it_was_started_with() {
    let Ok(home) = std::env::var("SEMERU21") else { return println!("not run: no SEMERU21") };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    let jdk = Image::of(Path::new(&home)).unwrap();
    w.add(java_machine_on(jdk, "m0", Memory::plain(), &classes, None, "Given").unwrap());
    w.machines[0].set_jvm("openj9").unwrap();
    w.machines[0].add_option("-Dx=y").unwrap();
    w.machines[0].set_arguments(&["one".to_string()]);
    w.run(&Run::default()).unwrap();
    let said = w.console(0);
    assert!(said.contains("[-Xoptionsfile=/jdk/lib/options.default, "), "{said}");
    let last = "-Dx=y, -Djava.class.path=/app, -Dsun.java.command=Given one, -Dsun.java.launcher=SUN_STANDARD]";
    assert!(said.contains(last), "{said}");
}
