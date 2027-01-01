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
    assert_eq!(objects["first"].as_object().map(|o| o.len()), Some(100));
    assert_eq!(w.state(&format!("{JVM}/objects/3/kind"), 1).map(|k| k.is_null()), Ok(false));
    let memory = w.state("machines/0/processes/0/memory/space", 1).unwrap();
    assert_eq!(memory["own"]["..."], json!("2 entries"), "{memory}");
    let own = w.state("machines/0/processes/0/memory/space/own", 1).unwrap();
    assert!(own["bytes"].as_u64() > Some(100_000) && own["pages"]["..."].is_string(), "{own}");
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
        "process 0/0\nqueued in thread 1's store buffer: Buffers.x = 1\nqueued in thread 2's store buffer: Buffers.y = 1\n";
    assert_eq!(stores, expected);
    assert!(w.look("memory", 0).unwrap().ends_with(expected.strip_prefix("process 0/0\n").unwrap()));
    let processors = w.look("processors", 0).unwrap();
    assert!(
        processors.contains("  thread 1: ") && processors.contains(", 1 stores in store buffer, 0 deferred"),
        "{processors}"
    );
}

/// What a run changed is asked for afterwards, of the world before it: nothing is noted on the way.
#[test]
fn what_a_run_changed_is_told_by_comparing_with_the_world_before() {
    use determino::drive::{Moved, Point, Run};
    let mut w = java_from("tests/guests/debugged/files", "shop.Till", Memory::plain());
    let at = |line| Run { points: vec![(vec![], Point::Line("shop.Till".into(), line))], ..Run::default() };
    w.run(&at(31)).unwrap();
    let before = w.clone();
    assert_eq!(w.changes_since(&before), Default::default());
    // To the second payment: the first has added 0 to the balance, and a name to the list.
    w.run(&at(36)).unwrap();
    let changes = w.changes_since(&before);
    let shown = changes.shown();
    let balance = changes.cells.iter().find(|c| c.name.ends_with(".balance")).unwrap_or_else(|| panic!("{shown}"));
    assert_eq!((balance.before, balance.after, balance.size), (0, 3, 8), "{shown}");
    assert!(changes.created.iter().any(|m| m.name.starts_with("java.lang.Thread@")), "{shown}");
    assert!(changes.created_in_all >= changes.created.len());
    // No value of an object that is new is among the cells.
    let new: Vec<_> = changes.created.iter().map(|m| m.name.as_str()).collect();
    assert!(changes.cells.iter().all(|c| !new.iter().any(|n| c.name.starts_with(n))), "{shown}");
    let main = changes.threads.iter().find(|t| t.0 == (0, 0, 0)).unwrap();
    assert!(
        matches!(&main.1, Moved::Went(from, to) if from == "shop.Till.main:31" && to == "shop.Till.main:36"),
        "{shown}"
    );
    assert!(changes.threads.iter().any(|t| t.1 == Moved::Began), "{shown}");
    assert!(shown.contains(".balance = 3 (was 0)\n"), "{shown}");
    // A value is written by its kind: the next payment puts a name into the list's array, where null was.
    let before = w.clone();
    w.run(&at(37)).unwrap();
    let changes = w.changes_since(&before);
    let name = changes.cells.iter().find(|c| c.before_shown == "null").unwrap_or_else(|| panic!("{}", changes.shown()));
    assert_eq!((name.before, name.after_shown.as_str()), (0, "\"main\""));
    assert!(changes.shown().contains("[3] = \"main\" (was null)\n"), "{}", changes.shown());
}

/// The ledgers are beside the world: with them a run takes the same steps to the same world.
#[test]
fn an_observed_run_is_the_same_run() {
    for (main, memory) in [
        ("Buffers", Memory::x86()),
        ("Embrace", Memory::plain()),
        ("Compiles", Memory::arm(determino::memory::hotspot::Runs::Compiled)),
    ] {
        let mut plain = java(main, memory);
        let mut observed = plain.clone();
        observed.observe(true);
        let run = determino::drive::Run { most: 300_000, ..Default::default() };
        let (ended, steps) = plain.run(&run).unwrap();
        assert_eq!(observed.run(&run).unwrap(), (ended, steps), "{main}");
        assert!(plain == observed, "{main}");
        assert!(observed.is_observed() && !plain.is_observed());
    }
}

/// An observed world says who stored a value last and where an object was made; a copy of it goes on from the same
/// ledgers, and a world that isn't observed says nothing.
#[test]
fn an_observed_world_knows_who_stored_a_value_and_where_an_object_was_made() {
    use determino::drive::{Point, Run};
    let mut w = java_from("tests/guests/debugged/files", "shop.Till", Memory::plain());
    let at = |line| Run { points: vec![(vec![], Point::Line("shop.Till".into(), line))], ..Run::default() };
    w.run(&at(31)).unwrap();
    let before = w.clone();
    w.observe(true);
    w.run(&at(36)).unwrap();
    let changes = w.changes_since(&before);
    let balance = changes.cells.iter().find(|c| c.name.ends_with(".balance")).unwrap();
    let origin = w.origin((0, 0), balance.at).unwrap();
    let shown = w.origin_shown(origin);
    assert!(shown.starts_with("0/0/0 \"main\" at shop.Till.pay:15, step "), "{shown}");
    let thread = changes.created.iter().find(|m| m.name.starts_with("java.lang.Thread@")).unwrap();
    let born = w.origin_shown(w.birth((0, 0), thread.at).unwrap());
    assert!(born.contains(" at shop.Till.main:34, step "), "{born}");
    assert_eq!(before.origin((0, 0), balance.at), None);
    // A copy has the ledgers as they are, and its own from then on.
    let mut on = w.clone();
    on.tag((0, 0), thread.at, "other");
    on.run_cooperative(u64::MAX).unwrap();
    assert!(on.origin((0, 0), balance.at).unwrap().step > origin.step);
    assert_eq!(w.origin((0, 0), balance.at), Some(origin));
    assert_eq!((on.tags().len(), w.tags().len()), (1, 0));
    on.observe(false);
    assert_eq!(on.origin((0, 0), balance.at), None);
}

/// Many steps in one go are noted as the same steps one by one are: who stored a value last, where and at which step, and
/// where each object was made.
#[test]
fn a_run_of_many_steps_at_once_notes_what_the_steps_one_by_one_note() {
    use determino::drive::{Point, Run};
    let mut one = java_from("tests/guests/debugged/files", "shop.Till", Memory::plain());
    one.run(&Run { points: vec![(vec![], Point::Line("shop.Till".into(), 31))], ..Run::default() }).unwrap();
    let before = one.clone();
    one.observe(true);
    let mut many = one.clone();
    let mut steps = 0;
    while steps < 200 && one.step(Step::Thread(0, 0, 0)).unwrap() {
        steps += 1;
    }
    many.run(&Run { most: steps, ..Run::default() }).unwrap();
    assert_eq!(one, many);
    let changes = one.changes_since(&before);
    let stored = changes.cells.iter().filter(|c| one.origin((0, 0), c.at).is_some()).count();
    assert!(stored >= 3 && !changes.created.is_empty(), "{stored} {}", changes.created.len());
    for c in &changes.cells {
        assert_eq!(one.origin((0, 0), c.at), many.origin((0, 0), c.at), "{}", c.name);
    }
    for m in &changes.created {
        assert_eq!(one.birth((0, 0), m.at), many.birth((0, 0), m.at), "{}", m.name);
        assert!(one.birth((0, 0), m.at).is_some(), "{}", m.name);
    }
}
