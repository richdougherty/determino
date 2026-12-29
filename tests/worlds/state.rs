//! A world that describes itself: its state as a tree, and each component of a machine as text.

use crate::support::*;
use determino::drive::COMPONENTS;
use determino::memory::Memory;
use determino::world::Step;
use serde_json::json;
use std::time::Instant;

const JVM: &str = "machines/0/processes/0/program/Jvm";

#[test]
fn the_state_of_a_started_jvm_is_read_without_writing_all_of_it() {
    let w = java("Compiles", Memory::x86());
    let began = Instant::now();
    let top = w.state("", 3).unwrap();
    assert_eq!(top["machines"][0]["name"], json!("m0"));
    let jvm = w.state(JVM, 1).unwrap();
    assert_eq!(jvm["main"], json!("Compiles"));
    // Thousands of classes and objects are counted, and the first of them given where they are asked for.
    let classes = jvm["classes"]["..."].as_str().unwrap();
    assert!(classes.ends_with(" entries") && classes.len() > "99 entries".len(), "{classes}");
    let objects = w.state(&format!("{JVM}/objects"), 1).unwrap();
    assert_eq!(objects["first"].as_array().map(Vec::len), Some(100));
    assert_eq!(w.state(&format!("{JVM}/objects/3/kind"), 1).map(|k| k.is_null()), Ok(false));
    let memory = w.state("machines/0/processes/0/memory/space", 1).unwrap();
    assert!(memory["own"]["..."].as_str().unwrap().ends_with(" bytes"), "{memory}");
    let name = w.state(&format!("{JVM}/class_names/java/lang/Object"), 1).unwrap();
    assert!(name.is_u64(), "{name}");
    // All of these together take a few milliseconds; written whole, the world is megabytes.
    assert!(began.elapsed().as_millis() < 500, "{:?}", began.elapsed());
    assert!(top.to_string().len() < 200_000, "{} letters", top.to_string().len());
}

#[test]
fn each_component_of_a_machine_can_be_looked_at() {
    let w = java("Compiles", Memory::x86());
    for component in COMPONENTS {
        assert!(w.look(component, 0).is_some(), "{component}");
    }
    assert_eq!(w.look("nothing", 0), None);
    let machines = w.look("machines", 0).unwrap();
    assert!(machines.starts_with("machine 0 m0: Linux, "), "{machines}");
    assert!(machines.contains("1 of 1 processes running, 1 threads"), "{machines}");
    let os = w.look("os", 0).unwrap();
    assert!(os.contains("process 0/0: pid 1, java Compiles (HotSpot, JDK 21), running"), "{os}");
    assert!(os.contains("  fd 1: open file "), "{os}");
    let processors = w.look("processors", 0).unwrap();
    assert!(processors.contains("process 0/0: amd64, memory model x86"), "{processors}");
    assert!(processors.contains("  thread 0: "), "{processors}");
    let heap = w.look("heap", 0).unwrap();
    assert!(heap.contains("bytes used") && heap.contains("  java.lang.String\n"), "{heap}");
    assert!(heap.lines().last().unwrap().ends_with("  total"), "{heap}");
    let compiler = w.look("compiler", 0).unwrap();
    assert!(compiler.starts_with("process 0/0: 0 methods compiled, "), "{compiler}");
}

#[test]
fn the_compiler_component_says_which_compiler_made_what() {
    let mut w = java("Compiles", Memory::plain());
    while w.console(0).lines().count() < 2 {
        w.must_step(step(MAIN)).unwrap();
    }
    let method = |w: &determino::world::World, name: &str| {
        w.jvm(0, 0).unwrap().method_named(&format!("Compiles.{name}(LCompiles$Box;I)I")).unwrap()
    };
    let (loads, again) = (method(&w, "loads"), method(&w, "again"));
    w.must_step(Step::Compile(0, 0, loads, 0, 0)).unwrap();
    w.must_step(Step::Quick(0, 0, again, 0)).unwrap();
    let compiler = w.look("compiler", 0).unwrap();
    assert!(compiler.starts_with("process 0/0: 2 methods compiled, "), "{compiler}");
    assert!(compiler.contains("Compiles.loads(LCompiles$Box;I)I: compiled by C2 with 0, as method "), "{compiler}");
    assert!(compiler.contains("Compiles.again(LCompiles$Box;I)I: compiled by C1 with 0, as method "), "{compiler}");
    // The code itself, an instruction in a line.
    assert!(compiler.lines().any(|l| l.starts_with("      0 ")), "{compiler}");
    w.must_step(Step::Discard(0, 0, loads)).unwrap();
    assert!(
        w.look("compiler", 0).unwrap().contains("as method ") && w.look("compiler", 0).unwrap().contains(", discarded")
    );
}

#[test]
fn stores_that_wait_are_a_component_of_their_own() {
    let mut w = two_threads("Buffers", Memory::x86());
    for t in [A, B] {
        until(&mut w, t, "load Buffers");
    }
    let stores = w.look("stores", 0).unwrap();
    let expected =
        "process 0/0\nwaits in thread 1's buffer: Buffers.x = 1\nwaits in thread 2's buffer: Buffers.y = 1\n";
    assert_eq!(stores, expected);
    assert!(w.look("memory", 0).unwrap().ends_with(expected.strip_prefix("process 0/0\n").unwrap()));
    let processors = w.look("processors", 0).unwrap();
    assert!(
        processors.contains("  thread 1: ") && processors.contains(", 1 stores in its buffer, 0 put off"),
        "{processors}"
    );
}
