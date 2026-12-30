//! Memory outside the heap that a program uses as it shouldn't (guest `OffHeap`): what is found, what is said of it, and
//! what comes of it when the run goes on.

use determino::drive::{java_machine, started, Point, Run, Who};
use determino::memory::Memory;
use determino::os::native_memory::ErrorShown;
use determino::world::{Step, World};
use std::path::Path;

const MAIN: Who = (0, 0, 0);
/// The settings of [`Step::NativeMemory`].
const GOES_ON: u32 = 1;
const REUSES: u32 = 2;
const UNWRITTEN: u32 = 4;

fn world(memory: &str, jvm: &str, way: &str, checks: u32) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::named(memory).unwrap(), &classes, "OffHeap").unwrap();
    m.set_jvm(jvm).unwrap();
    m.set_arguments(&[way.into()]);
    let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
    w.must_step(Step::NativeMemory(0, checks)).unwrap();
    w
}

/// The error it stops with, if it does, what it printed, and the errors that were kept.
fn runs(memory: &str, jvm: &str, way: &str, checks: u32) -> (String, String, Vec<ErrorShown>) {
    let mut w = world(memory, jvm, way, checks);
    let said = w.run(&Run::default()).err().map_or(String::new(), |e| e.to_string());
    (said, w.console(0).trim().to_string(), w.machines[0].processes[0].native_errors())
}

fn on_x86(way: &str, checks: u32) -> (String, String, Vec<ErrorShown>) {
    runs("x86", "hotspot", way, checks)
}

/// The way, the error with what the thread did, what the run prints that goes on: none if it can't.
const WRONG: [(&str, &str, Option<&str>); 19] = [
    ("load after free", "use after free: load of 4 bytes", Some("117901063")),
    ("store after free", "use after free: store of 4 bytes", Some("1")),
    ("swap after free", "use after free: swap of 4 bytes", Some("true")),
    ("copy after free", "use after free: load of 8 bytes", Some("7")),
    ("double free", "double free: free", Some("freed")),
    ("free inside", "invalid free: free", Some("freed")),
    ("free of nothing", "invalid free: free", Some("freed")),
    ("past the end", "out of bounds: load of 1 byte", None),
    ("partly past the end", "out of bounds: load of 4 bytes", None),
    ("before the beginning", "out of bounds: load of 1 byte", None),
    ("set past the end", "out of bounds: store of 1 byte", None),
    ("null", "out of bounds: load of 4 bytes", None),
    ("buffer", "use after free: load of 1 byte", Some("0")),
    ("checksum", "use after free: load of 1 byte", Some("1696784233")),
    ("write", "use after free: system call of 8 bytes", Some("8")),
    ("read", "use after free: store of 1 byte", Some("8")),
    ("unmapped", "use after unmap: load of 1 byte", None),
    ("stale", "use after free: load of 4 bytes", Some("false 117901063")),
    ("right", "", Some("true")),
];

#[test]
fn a_wrong_use_of_native_memory_stops_the_run_or_is_kept() {
    for (way, wrong, _) in WRONG {
        let (said, console, errors) = on_x86(way, 0);
        if wrong.is_empty() {
            assert_eq!((&*said, &*console, errors.len()), ("", "true", 0), "{way}");
            continue;
        }
        assert!(said.starts_with(&format!("native memory error: {wrong} at ")), "{way}: {said}");
        assert!(said.contains("\n  by thread main\n"), "{way}: {said}");
        assert_eq!((&*console, errors.len()), ("", 1), "{way}");
        assert_eq!(errors[0].to_string(), said);
    }
}

#[test]
fn a_run_that_goes_on_has_the_old_bytes_and_frees_nothing_wrongly() {
    for (way, wrong, prints) in WRONG {
        let (said, console, errors) = on_x86(way, GOES_ON);
        match prints {
            Some(prints) => assert_eq!((&*said, &*console), ("", prints), "{way}"),
            None => assert!(said.starts_with(&format!("native memory error: {wrong}")), "{way}: {said}"),
        }
        assert_eq!(errors.is_empty(), wrong.is_empty(), "{way}: {errors:?}");
    }
}

#[test]
fn an_error_says_who_allocated_the_block_and_who_freed_it() {
    let (said, _, errors) = on_x86("load after free", 0);
    let block = errors[0].block.clone().unwrap();
    assert_eq!((errors[0].at - block.at, errors[0].size, block.size), (4, 4, 24));
    let in_main = |calls: &[String]| calls.iter().any(|c| c.starts_with("OffHeap.main(line "));
    assert!(in_main(&errors[0].by.calls) && in_main(&block.allocated.calls), "{said}");
    // The free is a method of its own, and the calls of Unsafe aren't among the lines.
    let freed = said.split("freed by thread main").nth(1).unwrap();
    assert!(freed.trim_start().starts_with("at OffHeap.free(line "), "{said}");
    // What is mapped has its place too.
    let (said, _, errors) = on_x86("unmapped", 0);
    assert!(errors[0].block.as_ref().unwrap().mapped && said.contains("\n  unmapped by thread main\n"), "{said}");
}

/// The two views are one address here, so that an access by the one after the other was taken away isn't found: a limit
/// (docs/reference/limits.md).
#[test]
fn a_file_mapped_twice_at_one_place_is_there_until_both_are_taken_away() {
    let (said, console, errors) = on_x86("mapped twice", 0);
    assert_eq!((&*said, &*console, errors.len()), ("", "6", 0));
}

/// Who kept the address reads what its new owner wrote, on every memory: the allocator's lock is between the two.
#[test]
fn a_freed_address_that_is_given_out_again_shows_its_new_owners_bytes() {
    for (memory, jvm) in [("x86", "hotspot"), ("arm", "hotspot"), ("power", "openj9"), ("views", "hotspot")] {
        let (said, console, errors) = runs(memory, jvm, "stale", REUSES);
        assert_eq!((&*said, &*console, errors.len()), ("", "true 42", 0), "{memory} {jvm}");
    }
}

#[test]
fn a_byte_that_nobody_wrote_is_found_when_it_is_read_and_not_when_it_is_copied() {
    for (way, wrong) in [
        ("unwritten", "uninitialized read: load of 4 bytes"),
        ("unwritten, partly", "uninitialized read: load of 4 bytes"),
        ("unwritten, taken", "uninitialized read: load of"),
    ] {
        let (said, console, _) = on_x86(way, UNWRITTEN);
        assert!(said.starts_with(&format!("native memory error: {wrong}")) && console.is_empty(), "{way}: {said}");
        assert_eq!(on_x86(way, 0).0, "", "{way}");
    }
    let (said, console, errors) = on_x86("unwritten, copied", UNWRITTEN);
    assert_eq!(console, "last 9");
    let error = errors.last().unwrap();
    assert_eq!((said.contains("uninitialized read"), error.at - error.block.as_ref().unwrap().at), (true, 12));
    for way in ["right", "written by the JDK"] {
        let (said, _, errors) = on_x86(way, UNWRITTEN | REUSES);
        assert!(errors.is_empty(), "{way}: {said}");
    }
}

/// The thread alone, until it stands there. By a run, which goes many steps at once, and a step at a time.
fn stops_at(w: &mut World, point: &str) -> bool {
    let point = Point::read(point).unwrap();
    let mut slow = w.clone();
    while slow.is_at(MAIN, std::slice::from_ref(&point)).unwrap().is_none() {
        // It may have to wait for its own stores.
        if !slow.step(Step::Thread(0, 0, 0)).unwrap() && !slow.step(Step::Drain(0, 0, 0)).unwrap() {
            return false;
        }
    }
    w.run(&Run { points: vec![(vec![], point)], only: vec![MAIN], ..Run::default() }).unwrap();
    assert_eq!(w.calls(MAIN), slow.calls(MAIN));
    true
}

#[test]
fn a_run_can_stop_where_a_block_is_allocated_used_or_freed() {
    let mut w = world("x86", "hotspot", "store after free", GOES_ON);
    // The JVM starts with the help of other threads.
    w.run(&Run { points: vec![(vec![], Point::read("OffHeap.main").unwrap())], ..Run::default() }).unwrap();
    assert!(stops_at(&mut w, "allocates memory 24"));
    let before = w.machines[0].processes[0].native_blocks().len();
    assert!(stops_at(&mut w, "OffHeap.free"));
    let blocks = w.machines[0].processes[0].native_blocks();
    let block = blocks.iter().find(|b| b.size == 24).unwrap();
    assert_eq!(blocks.len(), before + 1);
    assert!(w.look("native", 0).unwrap().contains(&format!("{:>14} {:>11}  OffHeap.main(line ", block.at, 24)));
    assert!(stops_at(&mut w, &format!("frees memory {}", block.at)));
    assert_eq!(w.calls(MAIN)[0].method, "freeMemory0");
    w.must_step(Step::Thread(0, 0, 0)).unwrap();
    assert!(stops_at(&mut w, &format!("uses memory {}", block.at)));
    assert!(w.describe(Step::Thread(0, 0, 0)).contains("store memory@"), "{}", w.describe(Step::Thread(0, 0, 0)));
    assert!(Point::read("frees memory x").is_err());
}
