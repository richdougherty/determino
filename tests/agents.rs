//! Java agents: what they see and change, against what a real JVM printed (`tests/guests/agents`).

use determino::drive::Run;
use determino::drive::{java_machine_on, java_machine_with};
use determino::jvm::image::Image;
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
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
