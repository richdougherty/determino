//! Where the stack, the heap or the system's threads end.

use crate::support::*;
use determino::drive::{java_machine_on, started, Point, Run};
use determino::guest::{CreateKind, Request};
use determino::jvm::image::Image;
use determino::jvm::limits::Fails;
use determino::memory::Memory;
use determino::os::Body;
use determino::world::{Step, World};
use std::collections::BTreeSet;
use std::path::Path;

/// What `Deep` says of an act of this name if one thing in it fails: each that can in turn, and at last none.
fn with_each_failing(w: &World, name: &str, what: Fails) -> BTreeSet<String> {
    let mut w = w.clone();
    let mut all = BTreeSet::new();
    // To the look at the clock behind the act.
    w.must_step(step(MAIN)).unwrap();
    while !w.describe(step(MAIN)).contains("clock(") {
        if w.can_fail_now(MAIN) == Some(what) {
            let mut other = w.clone();
            if other.step(Step::Fail(0, 0, 0)).unwrap() {
                all.extend(told(other, name));
            }
        }
        w.must_step(step(MAIN)).unwrap();
    }
    all.insert(told(w, name).unwrap());
    all
}

fn acts(m: World, mut look: impl FnMut(&str, &World)) {
    let mut w = m;
    until(&mut w, MAIN, "write fd 1 \"begins");
    for name in ACTS {
        until(&mut w, MAIN, "clock(");
        look(name, &w);
        until(&mut w, MAIN, &format!("write fd 1 \"{name}"));
        w.must_step(step(MAIN)).unwrap();
    }
}

const ACTS: [&str; 11] = [
    "synchronized",
    "lock",
    "read lock",
    "semaphore",
    "deque",
    "hash map",
    "concurrent map",
    "skip list",
    "task",
    "future",
    "initializer",
];

/// Held against a real JVM on Linux 6.18 whose process could have 64.
#[test]
fn a_process_with_as_much_open_as_it_may_is_told_so_by_each_call_and_goes_on_after_a_close() {
    let mut w = java("OpenLimit", Memory::plain());
    w.must_step("open-files 0/64".parse().unwrap()).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/OpenLimit.expected"));
}

/// What is open above a new limit stays open and works, and nothing is added until the process is below the limit. The limit
/// is the machine's: it is there after the power failed, until it is taken away.
#[test]
fn a_limit_on_open_files_below_what_is_open_closes_nothing() {
    let mut w = java("OpenLimit", Memory::plain());
    w.run(&Run {
        points: vec![(vec![MAIN], Point::parse(&["text", "write fd 1 \"Selector"]).unwrap())],
        ..Run::default()
    })
    .unwrap();
    w.must_step("open-files 0/2".parse().unwrap()).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    let said = w.console(0);
    assert!(said.contains("Selector: opened\n"), "{said}");
    assert!(said.contains("room for 0\n  FileInputStream: java.io.FileNotFound"), "{said}");
    assert!(w.look("os", 0).unwrap().contains("at most 2 file descriptors per process"));
    w.must_step(Step::Power(0)).unwrap();
    assert_eq!(w.machines[0].most_open, 2);
    w.must_step("open-files 0/-1".parse().unwrap()).unwrap();
    assert_eq!(w.machines[0].most_open, 1024);
    assert!(!w.step("open-files 1/9".parse().unwrap()).unwrap(), "there is no such machine");
}

/// Three pipes are made for a process that is started. If there is none left, those made before are closed.
#[test]
fn a_start_that_finds_no_pipe_leaves_none_open() {
    for which in 0..3 {
        let mut w = java("Launches", Memory::plain());
        let open = |w: &World| w.machines[0].processes[0].numbers.iter().flatten().count();
        let (mut made, mut before) = (0, 0);
        while made <= which {
            if !matches!(w.next_request(MAIN).unwrap(), Some(Request::Make(CreateKind::Pipe { .. }))) {
                w.must_step(step(MAIN)).unwrap();
                continue;
            }
            if made == 0 {
                before = open(&w);
            }
            let fails = if made == which { "fail 0/0/0/EMFILE".parse().unwrap() } else { step(MAIN) };
            w.must_step(fails).unwrap();
            made += 1;
        }
        assert_eq!(open(&w), before + 2 * which);
        while !matches!(w.next_request(MAIN).unwrap(), Some(Request::Write { .. })) {
            w.must_step(step(MAIN)).unwrap();
        }
        assert_eq!(open(&w), before, "after {which} pipes");
    }
}

#[test]
fn a_thread_that_the_system_refuses_is_new_and_can_be_started_again() {
    let told = with_starts_failing(java("Starts", Memory::plain()), &[0]);
    let first =
        format!("platform {REFUSED}, is NEW, alive false\nagain start returned\nit runs\nvirtual 1 start returned\n");
    assert!(told.starts_with(&first), "{told}");
    assert!(told.ends_with("5 ran\n"), "{told}");
}

/// What `Deep` says if one thing fails in each of its acts, at every place in turn.
fn failures(m: World) -> [String; 3] {
    let mut out = [const { String::new() }; 3];
    acts(m, |name, w| {
        let Body::Jvm(t) = &w.machines[0].processes[0].threads.living(0).body else { unreachable!("a JVM's") };
        // All frames but the one of the JVM's own. With so many calls the look at the clock is the last that fits.
        let deep = t.depth() as u32 - 1;
        let mut ends = BTreeSet::new();
        for d in deep..deep + 25 {
            let mut w = w.clone();
            jvm(&mut w).stack = d;
            w.must_step(step(MAIN)).unwrap();
            until(&mut w, MAIN, "clock(");
            jvm(&mut w).stack = 0;
            ends.insert(told(w, name).unwrap());
        }
        let all = [ends, with_each_failing(w, name, Fails::Stack), with_each_failing(w, name, Fails::Heap)];
        for (out, all) in out.iter_mut().zip(all) {
            *out += &all.into_iter().map(|s| format!("{name}: {s}\n")).collect::<String>();
        }
    });
    out
}

fn assert_failures(m: World, no_room_for_the_cause: &str) {
    let expected = [
        include_str!("../guests/failing/stack-ends.txt").replace("cause null", no_room_for_the_cause),
        include_str!("../guests/failing/each-call.txt").into(),
        include_str!("../guests/failing/each-object.txt").into(),
    ];
    for (now, expected) in failures(m).iter().zip(expected) {
        assert_eq!(now.replace("\\\"", "\""), expected);
    }
}

#[test]
fn an_act_of_the_jdk_leaves_these_states_when_a_call_or_an_object_of_it_fails() {
    assert_failures(java("Deep", Memory::plain()), "cause null");
}

#[test]
fn an_act_of_jdk_25_leaves_the_same_states_when_a_call_or_an_object_of_it_fails() {
    let Some(m) = machine_25("Deep") else { return };
    let mut w = World::default();
    w.add(m);
    assert_failures(w, "cause java.lang.StackOverflowError");
}

#[test]
fn the_ends_of_the_stack_and_of_the_heap_give_a_real_jvms_output() {
    let mut w = from_the_start(CLASSES, "Limits", Memory::plain());
    w.machines[0].set_limits(1500, 8 << 20);
    w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Limits.expected"));
}

#[test]
fn the_ends_of_a_jdk_25s_stack_and_heap_give_a_real_jvms_output() {
    let Some(m) = new_25(Memory::plain(), "Limits") else { return };
    let mut w = World::default();
    w.add(m);
    w.machines[0].set_limits(1500, 8 << 20);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Limits.expected"));
}

/// Both options, against a real JVM that has them.
#[test]
fn how_much_memory_there_is_comes_by_the_options_of_java() {
    let mut worlds = vec![from_the_start(CLASSES, "Heaps", Memory::plain())];
    if let Some(m) = new_25(Memory::plain(), "Heaps") {
        let mut w = World::default();
        w.add(m);
        worlds.push(w);
    }
    for mut w in worlds {
        for o in ["-Xmx64m", "-XX:MaxDirectMemorySize=2m", "-Xms64m", "-XX:+UseG1GC"] {
            w.machines[0].add_option(o).unwrap();
        }
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Heaps.expected"));
    }
}

/// Real JVMs collect whenever the space for new objects is full, long before the heap is.
#[test]
fn with_a_size_for_new_objects_the_heap_is_collected_again_and_again() {
    for (option, expected) in [(None, "renewed 0 times\n"), (Some("-Xmn256k"), "renewed 3 times\n")] {
        let mut w = java("Renews", Memory::plain());
        if let Some(o) = option {
            w.machines[0].add_option(o).unwrap();
        }
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected, "{option:?}");
    }
}

/// OpenJ9's space for new objects: half of it is for those that survive. Which options count depends on the policy.
#[test]
fn openj9_collects_after_half_of_its_nursery() {
    let machine = |jvm: &str| {
        let jdk = Image::of_this_computer().unwrap();
        let mut m = java_machine_on(jdk, "m0", Memory::plain(), Path::new(CLASSES), None, "Renews").unwrap();
        m.set_jvm(jvm).unwrap();
        m
    };
    let renewed = |options: &[&str]| {
        let mut m = machine("openj9");
        for o in options {
            m.add_option(o).unwrap();
        }
        let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
        w.run_cooperative(u64::MAX).unwrap();
        w.console(0).to_string()
    };
    for options in [&["-Xmn512k"][..], &["-Xmns512k", "-Xmnx1m"], &["-Xmns256k", "-Xgcpolicy:balanced"]] {
        assert_eq!(renewed(options), "renewed 4 times\n", "{options:?}");
    }
    let without = [
        &["-Xmnx256k"][..],
        &["-XX:NewSize=256k"],
        &["-Xmn256k", "-Xgcpolicy:optthruput"],
        &["-Xgcpolicy:balanced", "-Xmn256k"],
    ];
    for options in without {
        assert_eq!(renewed(options), "renewed 0 times\n", "{options:?}");
    }
    let mut openj9 = machine("openj9");
    openj9.add_option("-Xmn1m").unwrap();
    assert!(openj9.add_option("-Xmnx2m").unwrap_err().contains("-Xmn and -Xmnx cannot both be specified"));
    assert!(machine("hotspot").add_option("-Xmns1m").is_err());
}

/// Its arrays are laid out by then.
#[test]
fn a_started_openj9_keeps_its_policy() {
    let jdk = Image::of_this_computer().unwrap();
    let mut m = java_machine_on(jdk, "m0", Memory::plain(), Path::new(CLASSES), None, "Hello").unwrap();
    m.set_jvm("openj9").unwrap();
    m.add_option("-Xgcpolicy:optthruput").unwrap();
    let mut m = started(m).unwrap();
    let refused = m.add_option("-Xgcpolicy:balanced").unwrap_err();
    assert!(refused.contains("has started"), "{refused}");
}

/// Without a word about it a JVM takes a quarter of the machine's memory, which has 8 GB.
#[test]
fn a_heap_has_the_limit_that_a_real_jvm_would_take() {
    let mut w = java("Heaps", Memory::plain());
    until(&mut w, MAIN, "write fd 1 \"2147483648");
}

/// A look for room is a collection: it can come only when nobody's stores wait any more.
#[test]
fn on_x86_a_look_for_room_waits_for_all_stores() {
    let mut w = java("Deep", Memory::x86());
    until(&mut w, MAIN, "write fd 1 \"begins");
    let drain = Step::Drain(0, 0, 0);
    while w.can_fail_now(MAIN) != Some(Fails::Heap) || !w.can().unwrap().contains(&drain) {
        if !w.step(step(MAIN)).unwrap() {
            w.must_step(drain).unwrap();
        }
    }
    w.must_step(Step::Fail(0, 0, 0)).unwrap();
    assert_eq!(w.describe(step(MAIN)), "0/0/0 allocation that must fail");
    while w.can().unwrap().contains(&drain) {
        assert!(!w.step(step(MAIN)).unwrap());
        w.must_step(drain).unwrap();
    }
    w.must_step(step(MAIN)).unwrap();
    assert!(
        w.look("threads", 0).unwrap().contains("throw java/lang/OutOfMemoryError"),
        "{}",
        w.look("threads", 0).unwrap()
    );
}

#[test]
fn what_cant_fail_isnt_let_fail_and_nothing_changes() {
    let mut w = java("Hello", Memory::plain());
    until(&mut w, MAIN, "write fd 1");
    let before = w.clone();
    assert_eq!("fail 0/0/0".parse(), Ok(Step::Fail(0, 0, 0)));
    assert_eq!(w.describe(Step::Fail(0, 0, 0)), "fail 0/0/0 requires an error name, e.g. fail 0/0/1/EIO");
    assert!(!w.step(Step::Fail(0, 0, 0)).unwrap());
    assert!(!w.step(Step::Fail(0, 0, 9)).unwrap());
    assert!(w == before);
}

#[test]
fn a_program_is_told_how_much_memory_it_uses_with_a_limit_and_without() {
    for heap in [0, 64 << 20] {
        let mut w = from_the_start(CLASSES, "Beans", Memory::plain());
        w.machines[0].set_limits(0, heap);
        let mut w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "true\n".repeat(15), "{heap}");
    }
}

/// What `Pools` prints on a machine with this option for its collector.
fn pools(jdk: Image, options: &[&str], processors: u32) -> String {
    printed_with("Pools", jdk, options, processors, 0)
}

fn printed_with(main: &str, jdk: Image, options: &[&str], processors: u32, heap: u64) -> String {
    let mut m = java_machine_on(jdk, "a", Memory::plain(), Path::new(CLASSES), None, main).unwrap();
    m.set_processors(processors);
    m.set_limits(0, heap);
    options.iter().for_each(|o| m.add_option(o).unwrap());
    let mut w = World::default();
    w.add(m);
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0)
}

fn real_pools(name: &str) -> String {
    std::fs::read_to_string(format!("tests/guests/pools/{name}.expected")).unwrap()
}

#[test]
fn the_beans_tell_of_the_pools_and_collections_of_the_chosen_collector() {
    let mut jdks = vec![(21, Image::of_this_computer().unwrap())];
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    jdks.extend(Image::of(Path::new(&home)).ok().map(|i| (25, i)));
    for (version, jdk) in jdks {
        for collector in ["Serial", "Parallel", "G1", "Shenandoah", "Z", "Epsilon"] {
            let option = format!("-XX:+Use{collector}GC");
            let name = format!("{version}-{collector}");
            assert_eq!(pools(jdk.clone(), &[&option], 4), real_pools(&name), "{name}");
        }
    }
}

/// The thread that tells is in these lines too, with its name and its group.
#[test]
fn a_program_is_told_of_collections_and_passed_limits_as_on_a_real_jvm() {
    let mut jdks = vec![(21, Image::of_this_computer().unwrap(), &["Serial", "Parallel", "G1", "Z"][..])];
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    jdks.extend(Image::of(Path::new(&home)).ok().map(|i| (25, i, &["Serial", "Parallel", "G1"][..])));
    for (version, jdk, collectors) in jdks {
        for collector in collectors {
            let said = printed_with("CollectionNotices", jdk.clone(), &[&format!("-XX:+Use{collector}GC")], 4, 0);
            let real = format!("tests/guests/notices/{version}-{collector}.expected");
            assert_eq!(said, std::fs::read_to_string(real).unwrap(), "{version}, {collector}");
        }
    }
}

#[test]
fn a_program_is_told_that_there_was_no_room() {
    let jdk = Image::of_this_computer().unwrap();
    let said = |o| printed_with("CollectionCause", jdk.clone(), &[o], 4, 64 << 20);
    assert_eq!(said("-XX:+UseSerialGC"), "Allocation Failure\n");
    assert_eq!(said("-XX:+UseZGC"), "Allocation Stall\n");
}

#[test]
fn without_an_option_the_collector_hangs_on_how_many_processors_there_are() {
    let jdk = Image::of_this_computer().unwrap();
    assert_eq!(pools(jdk.clone(), &[], 4), real_pools("21-G1"));
    assert_eq!(pools(jdk.clone(), &[], 1), real_pools("21-Serial"));
    assert_eq!(pools(jdk, &["-XX:+UseZGC", "-XX:+ZGenerational"], 1), real_pools("21-ZGenerational"));
}

/// What a program sees of the options in its start script, held against real JDKs' 21 of both kinds (a machine of 8 GB aside).
#[test]
fn options_of_a_start_script() {
    let says = |jvm: &str, options: &[&str], how: &str| {
        let mut w = from_the_start(CLASSES, "Tunes", Memory::plain());
        let m = &mut w.machines[0];
        m.set_jvm(jvm).unwrap();
        options.iter().for_each(|o| m.add_option(o).unwrap());
        m.set_arguments(&[how.into()]);
        w.run(&Run::default()).unwrap();
        (w.console(0).to_string(), w.machines[0].processes[0].ended)
    };
    let usual = |gcs: u32| {
        format!(
            "4 processors, 3 in the common pool\n2048 MB at most\ncollections: {gcs}\nthe program's own\n\
             caught: Java heap space\nhook\n"
        )
    };
    let small = "1 processors, 1 in the common pool\n64 MB at most\ncollections: 0\nthe program's own\n";
    let exits = ["-XX:ActiveProcessorCount=1", "-XX:+DisableExplicitGC", "-Xmx64m", "-XX:+ExitOnOutOfMemoryError"];
    let shares = ["-XX:MaxRAM=1g", "-XX:MaxRAMPercentage=10", "-XX:ActiveProcessorCount=7", "-XX:MaxGCPauseMillis=5"];
    let hotspots = format!("{small}Terminating due to java.lang.OutOfMemoryError: Java heap space\n");
    for (jvm, gcs, exited, share) in [("hotspot", 1, &*hotspots, 102), ("openj9", 2, small, 819)] {
        assert_eq!(says(jvm, &[], "full"), (usual(gcs), Some(0)));
        assert_eq!(says(jvm, &exits, "full"), (exited.into(), Some(3)));
        let shared = format!("7 processors, 6 in the common pool\n{share} MB at most\n");
        assert!(says(jvm, &shares, "").0.starts_with(&shared), "{jvm}");
    }
    let refused = |jvm: &str, option: &str| {
        let mut w = from_the_start(CLASSES, "Tunes", Memory::plain());
        w.machines[0].set_jvm(jvm).unwrap();
        w.machines[0].add_option(option).unwrap_err()
    };
    let wrong = "Improperly specified VM option 'MaxRAMPercentage=150'";
    assert_eq!(refused("hotspot", "-XX:MaxRAMPercentage=150"), wrong);
    assert_eq!(refused("hotspot", "-Xquickstart"), "not an option that this JVM has: -Xquickstart");
    assert_eq!(refused("openj9", "-Xlog:gc"), "not modelled, or not an option of this JVM: -Xlog:gc");
}

/// Another JVM that a program starts tells its version, or compiles a source file and runs it.
#[test]
fn a_started_jvm_tells_its_version_and_runs_a_source_file() {
    let mut w = from_the_start(CLASSES, "Tunes", Memory::plain());
    w.machines[0].set_arguments(&["starts".into()]);
    w.run(&Run::default()).unwrap();
    let from = "Hello.java: 0 hello from source\n";
    let absent = "Absent.java: 1 Error: Could not find or load main class Absent.java\n";
    let first = "-version: 0 openjdk version \"V\" D\n--version: 0 openjdk V D\n";
    assert_eq!(w.console(0), format!("{first}{from}{from}{absent}"));
}
