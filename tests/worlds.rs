//! Worlds driven a step at a time, each to a place that is asked for. The class files in `guests/classes` are made
//! from the Java beside them (`guests/build.sh`). The JDK's come from the JDK 21 on this computer, which is only read.

use determino::compiler::graph::About;
use determino::disk::Disk;
use determino::drive::{java_machine, java_machine_on, java_machine_with, started, toy_machine, Who};
use determino::guest::{NetCall, Request};
use determino::jvm::collect::Collects;
use determino::jvm::image::Image;
use determino::jvm::limits::Fails;
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
use determino::os::clock::{Clock, Clocks};
use determino::os::{Body, Program};
use determino::script::{Point, Run};
use determino::world::{Step, World};
use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::path::Path;

const MAIN: Who = (0, 0, 0);
const A: Who = (0, 0, 1);
const B: Who = (0, 0, 2);

fn step((m, p, t): Who) -> Step {
    Step::Thread(m, p, t)
}

const CLASSES: &str = "guests/classes";

/// Its JVM has started: the next is the main class's.
fn java(main: &str, memory: Memory) -> World {
    java_from(CLASSES, main, memory)
}

fn java_from(classes: &str, main: &str, memory: Memory) -> World {
    start(from_the_start(classes, main, memory))
}

fn start(w: World) -> World {
    World { machines: w.machines.into_iter().map(|m| started(m).unwrap()).collect(), ..w }
}

fn from_the_start(classes: &str, main: &str, memory: Memory) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join(classes);
    let mut w = World::default();
    let mut m = java_machine("m0", memory, &classes, main).unwrap();
    uses_the_inside(&mut m, main);
    w.add(m);
    w
}

/// Two guests use classes that `java.base` keeps to itself.
fn uses_the_inside(m: &mut determino::os::Machine, main: &str) {
    if matches!(main, "Layout" | "Resumes") {
        for package in ["misc", "vm"] {
            m.option(&format!("--add-exports=java.base/jdk.internal.{package}=ALL-UNNAMED")).unwrap();
        }
    }
}

/// The thread alone until it stands before this, its stores reaching memory only when it can't go on without.
fn until(w: &mut World, t: Who, text: &str) {
    while !w.until(t, text).unwrap() {
        // Its buffer is full of something it waits for, or it waits for a time.
        let tick = w.can().unwrap().into_iter().find(|s| matches!(s, Step::Tick(..)));
        let s = tick.unwrap_or(Step::Drain(t.0, t.1, t.2));
        w.must(s).unwrap_or_else(|e| panic!("before \"{text}\": {e}"));
    }
}

/// Main has started both threads and does nothing more; neither has begun.
fn two_threads(main: &str, memory: Memory) -> World {
    two_threads_of(java(main, memory))
}

fn two_threads_of(mut w: World) -> World {
    for _ in 0..2 {
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
    }
    w
}

/// A start that is handed out is the start itself, whatever the program, its memory and the disk; but for what came by
/// the steps between.
#[test]
fn a_jvm_started_once_for_all_programs_is_what_each_would_have_started() {
    let mut seen = 0;
    for memory in ["plain", "x86", "arm", "arm-interpreted", "power", "power-interpreted", "views", "jam"] {
        for (classes, main) in
            [("guests/classes", "Hello"), ("guests/bytecodes/classes", "Each"), ("guests/classes", "Paths")]
        {
            let mut own = from_the_start(classes, main, Memory::named(memory).unwrap());
            own.machines[0].disk.with_ext4(8);
            own.machines[0].console = b"before\n".to_vec();
            let given = start(own.clone());
            let (there, steps) = own.until_main(MAIN, |_, _| {}).unwrap();
            assert!(there && steps > 1_000_000, "{steps}");
            assert!(given == own, "{memory} {main}");
            seen += 1;
        }
    }
    assert_eq!(seen, 3 * 8);
    // It goes on as one that never stopped there, and what is another machine isn't given that start.
    let mut w = from_the_start("guests/classes", "Orders", Memory::plain());
    let mut same = start(w.clone());
    w.finish().unwrap();
    same.finish().unwrap();
    assert!(w == same);
    let mut other = from_the_start("guests/classes", "Orders", Memory::plain());
    other.machines[0].seed(7);
    let mut own = other.clone();
    own.until_main(MAIN, |_, _| {}).unwrap();
    assert!(start(other) == own);
    assert!(started(own.machines.remove(0)).is_err());
}

#[test]
fn hello_world_goes_through_descriptor_one_to_the_worlds_console() {
    let mut w = java("Hello", Memory::plain());
    assert!(w.until(MAIN, "write fd 1 \"Hello, world\\n\"").unwrap());
    assert_eq!(w.console(0), "");
    w.must(step(MAIN)).unwrap();
    assert_eq!(w.console(0), "Hello, world\n");
    w.finish().unwrap();
    assert_eq!(w.can().unwrap(), []);
}

#[test]
fn numbers_across_others_in_arrays_and_buffers_give_a_real_jvms_output() {
    let mut w = java("Bytes", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Bytes.expected"));
}

#[test]
fn fields_and_elements_are_where_hotspot_has_them() {
    let mut w = java("Layout", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Layout.expected"));
}

#[test]
fn reflection_and_a_failed_initializer_give_a_real_jvms_output() {
    let mut w = java("Reflects", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Reflects.expected"));
}

/// A record's field that reflection doesn't set, programs that aren't there, what a JVM says of its threads and its time,
/// a write of several buffers, a copy with all that a file has, and addresses of IPv6 on a machine without it.
#[test]
fn small_things_that_libraries_ask_for_give_a_real_jvms_output() {
    let mut w = java("Wants", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Wants.expected"));
    on_25("Wants", include_str!("../guests/Wants.expected"));
}

#[test]
fn two_who_append_to_one_file_go_on_behind_each_other() {
    let mut w = java("Appends", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Appends.expected"));
}

#[test]
fn arrays_by_reflection_give_a_real_jvms_output() {
    let mut w = java("Elements", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Elements.expected"));
}

#[test]
fn formats_locales_time_zones_and_digests_give_a_real_jvms_output() {
    let mut w = java("Formats", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Formats.expected"));
}

/// With `-XX:-` HotSpot leaves its own code for them out as well.
/// Those of `Digests` and `Hashed`.
const DIGESTS_IN_JAVA: [&str; 5] = [
    "-XX:-UseMD5Intrinsics",
    "-XX:-UseSHA1Intrinsics",
    "-XX:-UseSHA256Intrinsics",
    "-XX:-UseSHA512Intrinsics",
    "-XX:-UseSHA3Intrinsics",
];

#[test]
fn digests_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    let run = |m: Option<determino::os::Machine>, options: &[&str]| {
        let mut m = m?;
        options.iter().for_each(|o| m.option(o).unwrap());
        let mut w = World::default();
        w.add(m);
        let steps = w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Digests.expected"), "{options:?}");
        Some(steps)
    };
    let on_21 = || Some(from_the_start(CLASSES, "Digests", Memory::plain()).machines.remove(0));
    let (own, java) = (run(on_21(), &[]).unwrap(), run(on_21(), &DIGESTS_IN_JAVA).unwrap());
    // It is why there are intrinsics here.
    assert!(own * 3 < java, "{own} and {java} steps");
    run(machine_25("Digests"), &[]);
    run(machine_25("Digests"), &DIGESTS_IN_JAVA);
}

/// Before the first load from the block that `Hashed` hashes, by HotSpot's code or by Java's.
fn until_it_hashes(w: &mut World) {
    let point = Point::Method("sun.security.provider.SHA2.implCompress0".into());
    w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
    until(w, MAIN, "load byte[]");
}

/// Each byte is a load of its own, so whoever hashes what another thread writes can see any part of it.
#[test]
fn a_digest_can_have_some_of_what_another_thread_stores_meanwhile() {
    for (before, between, seen) in
        [(0, 0, "saw 0 and 0\n"), (0, 2, "saw 0 and 2\n"), (1, 0, "saw 1 and 0\n"), (1, 1, "saw 1 and 2\n")]
    {
        let mut w = java("Hashed", Memory::plain());
        until_it_hashes(&mut w);
        until(&mut w, A, "store byte[]");
        let stores = |w: &mut World, n: usize| {
            for _ in 0..n {
                until(w, A, "store byte[]");
                w.must(step(A)).unwrap();
            }
        };
        stores(&mut w, before);
        w.must(step(MAIN)).unwrap();
        stores(&mut w, between);
        w.finish().unwrap();
        assert_eq!(w.console(0), seen);
    }
}

#[test]
fn sums_are_a_real_jvms_in_each_way() {
    let run = |m: Option<determino::os::Machine>, way: &str| {
        let mut w = World::default();
        w.add(m?);
        w.must(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
        let steps = w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Sums.expected"), "{way}");
        Some(steps)
    };
    let steps = ["element", "word", "whole", "off"].map(|way| {
        let m = from_the_start(CLASSES, "Sums", Memory::plain()).machines.remove(0);
        run(Some(m), way).unwrap()
    });
    assert!(steps[2] < steps[1] && steps[1] < steps[0] && steps[0] < steps[3], "{steps:?}");
    run(machine_25("Sums"), "element");
}

/// One that sums `Sums.SHARED`, before its first load of it. The other thread has nothing stored yet.
fn before_the_sum(kind: &str, places: [u32; 2], way: &str, memory: Memory) -> World {
    let mut w = from_the_start(CLASSES, "Sums", memory);
    w.machines[0].arguments(&[kind.into(), places[0].to_string(), places[1].to_string()]);
    w = start(w);
    w.must(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
    let method = match kind {
        "CRC32" => "java.util.zip.CRC32.updateBytes0",
        _ => "java.util.zip.CRC32C.updateBytes",
    };
    let run = Run { only: vec![MAIN], points: vec![(vec![], Point::Method(method.into()))], ..Run::default() };
    w.run(&run).unwrap();
    until(&mut w, A, "store byte[]");
    w
}

/// So many loads of the sum.
fn loads(w: &mut World, n: usize) {
    for _ in 0..n {
        until(w, MAIN, "load byte[]");
        w.must(step(MAIN)).unwrap();
    }
}

/// Another thread stores the first and then the last of the bytes. In one step the sum could have only neither or both.
#[test]
fn a_sum_can_have_some_of_what_another_thread_stores_meanwhile() {
    for (way, first) in [("element", 9), ("word", 2)] {
        let mut w = before_the_sum("CRC32", [8, 600], way, Memory::plain());
        loads(&mut w, first);
        w.run(&Run { only: vec![A], ..Run::default() }).unwrap();
        w.finish().unwrap();
        assert_eq!(w.console(0), "saw 0 and 2\n", "{way}");
    }
}

/// HotSpot's code on x86 takes three pieces of 72 bytes at once. So it can miss the first store, though it sees the second one
/// at an earlier place. The JDK's Java code goes from front to back and can't.
#[test]
fn a_crc32c_is_loaded_in_the_order_of_hotspots_code() {
    let mut w = before_the_sum("CRC32C", [144, 60], "element", Memory::plain());
    // Four bytes of each piece: the third begins at 144.
    loads(&mut w, 12);
    w.run(&Run { only: vec![A], ..Run::default() }).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "saw 0 and 2\n");
}

/// A load that was put off is done at last after all others, and after the sum is through: nothing needed it until then.
#[test]
fn on_arm_a_sum_goes_on_without_a_load() {
    for kind in ["CRC32", "CRC32C"] {
        let mut w = before_the_sum(kind, [0, 600], "element", Memory::named("arm").unwrap());
        until(&mut w, MAIN, "load byte[]");
        w.must(Step::Later(0, 0, 0)).unwrap();
        loads(&mut w, 699);
        w.run(&Run { only: vec![A], ..Run::default() }).unwrap();
        w.must(Step::Settle(0)).unwrap();
        w.finish().unwrap();
        assert_eq!(w.console(0), "saw 1 and 0\n", "{kind}");
    }
}

/// Hash codes, equal strings and what is where in them: HotSpot's code takes a step for each load, and the JDK's many more.
#[test]
fn scans_of_arrays_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    let run = |m: Option<determino::os::Machine>, way: &str| {
        let mut w = World::default();
        w.add(m?);
        w.must(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
        let steps = w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Scans.expected"), "{way}");
        Some(steps)
    };
    let on = |memory| Some(from_the_start(CLASSES, "Scans", memory).machines.remove(0));
    let (own, java) = (run(on(Memory::plain()), "element").unwrap(), run(on(Memory::plain()), "off").unwrap());
    assert!(own * 5 < java * 4, "{own} and {java} steps");
    run(on(Memory::named("arm").unwrap()), "element");
    for way in ["element", "off"] {
        run(machine_25("Scans"), way);
    }
}

/// Texts, Base64, large numbers, ciphers or a curve.
fn coders(argument: &str, expected: &str, jdks: &[u16], ways: &[&str]) {
    for way in ways {
        for jdk in jdks {
            let machine = match jdk {
                21 => Some(from_the_start(CLASSES, "Coders", Memory::plain()).machines.remove(0)),
                _ => machine_25("Coders"),
            };
            let Some(mut m) = machine else { continue };
            if !argument.is_empty() {
                m.arguments(&[argument.into()]);
            }
            let mut w = World::default();
            w.add(m);
            w.must(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
            w.finish().unwrap();
            assert_eq!(w.console(0), expected, "{way} on {jdk}");
        }
    }
}

#[test]
fn texts_and_large_numbers_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    coders("", include_str!("../guests/Coders.expected"), &[21, 25], &["element", "off"]);
}

#[test]
fn ciphers_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    coders("ciphers", include_str!("../guests/Coders-ciphers.expected"), &[21, 25], &["element", "off"]);
}

/// In Java it takes minutes. JDK 21 has no intrinsic for it.
#[test]
fn a_key_agreement_on_p256_is_a_real_jvms_by_hotspots_code() {
    coders("curve", include_str!("../guests/Coders-curve.expected"), &[25], &["element"]);
}

/// Before the first load of the hash code that `Scans` makes of `SHARED`, and before the first store of the other thread.
fn before_the_hash_code(memory: Memory) -> World {
    let mut w = from_the_start(CLASSES, "Scans", memory);
    w.machines[0].arguments(&["meanwhile".into()]);
    w = start(w);
    let point = Point::Method("java.util.Arrays.hashCode".into());
    w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
    until(&mut w, MAIN, "load int[]");
    until(&mut w, A, "store int[]");
    w
}

#[test]
fn a_hash_code_can_have_some_of_what_another_thread_stores_meanwhile() {
    let all = Run { only: vec![A], ..Run::default() };
    let mut w = before_the_hash_code(Memory::plain());
    w.must(step(MAIN)).unwrap();
    w.run(&all).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "saw 0 and 2\n");
    // ARM can put the first load off, and does the others meanwhile.
    let mut w = before_the_hash_code(Memory::named("arm").unwrap());
    w.must(Step::Later(0, 0, 0)).unwrap();
    for _ in 1..8 {
        until(&mut w, MAIN, "load int[]");
        w.must(step(MAIN)).unwrap();
    }
    w.run(&all).unwrap();
    w.must(Step::Settle(0)).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "saw 1 and 0\n");
}

/// Whether two bytes are equal is a branch: that waits for a load that was put off, and then goes the right way.
#[test]
fn on_arm_a_search_waits_for_the_byte_it_looks_at() {
    let mut w = from_the_start(CLASSES, "Scans", Memory::named("arm").unwrap());
    w.machines[0].arguments(&["beside".into()]);
    w = start(w);
    let started = Run {
        only: vec![MAIN],
        points: vec![(vec![], Point::Method("java.util.Arrays.hashCode".into()))],
        ..Run::default()
    };
    w.run(&started).unwrap();
    let mut later = 0;
    for method in
        ["java.lang.StringLatin1.indexOf", "java.lang.StringLatin1.equals", "java.lang.StringCoding.countPositives"]
    {
        for _ in 0..3 {
            let point = Point::Method(method.into());
            w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
            for _ in 0..5 {
                while !w.until(MAIN, "load byte[]").unwrap() {
                    w.must(Step::Settle(0)).unwrap();
                }
                later += w.step(Step::Later(0, 0, 0)).unwrap() as u32;
            }
        }
    }
    assert_eq!(later, 45);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Scans.expected"));
}

/// The next element's load is made from where the copy began, and not from the element before it.
#[test]
fn on_arm_a_copys_next_load_is_not_made_from_the_one_before() {
    let mut w = java("HalfCopied", Memory::named("arm").unwrap());
    let point = Point::Line("HalfCopied.main".into(), 14);
    w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
    let mut made_from = Vec::new();
    for _ in 0..2 {
        until(&mut w, MAIN, "load int[]");
        let Ok(Some(Request::Load { address, .. })) = w.stands(MAIN) else { panic!("it stands before a load") };
        made_from.push(address);
        w.must(step(MAIN)).unwrap();
    }
    assert_eq!(made_from[0], made_from[1]);
}

/// HotSpot stops no thread in code of its own for an intrinsic, and a collection needs all to be stopped.
#[test]
fn no_collection_comes_in_the_middle_of_an_intrinsic() {
    let collect = Step::Collect(0, 0, false);
    let can = |w: &World| w.clone().step(collect).unwrap();
    for way in ["element", "off"] {
        let mut w = from_the_start(CLASSES, "Hashed", Memory::plain());
        w.machines[0].collects(Collects::Always);
        w.must(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
        w = start(w);
        until_it_hashes(&mut w);
        assert_eq!(can(&w), way == "off");
        until(&mut w, MAIN, "store int[]");
        assert_eq!(can(&w), way == "off");
        let rest = (0..100).position(|_| can(&w) || !w.step(step(MAIN)).unwrap());
        assert!(rest.is_some() && can(&w));
        w.must(collect).unwrap();
        w.finish().unwrap();
        assert!(w.console(0).starts_with("saw "));
    }
}

/// Processors that put loads off do so here too. The digest waits for all of them.
#[test]
fn on_arm_the_loads_of_an_intrinsic_come_in_any_order() {
    let mut w = java("Hashed", Memory::named("arm").unwrap());
    until_it_hashes(&mut w);
    until(&mut w, A, "store byte[]");
    w.must(Step::Later(0, 0, 0)).unwrap();
    // It has read the other 63 bytes, and can't calculate yet.
    let mut loads = 0;
    loop {
        let is_load = w.describe(step(MAIN)).starts_with("0/0/0 load byte[]");
        if !w.step(step(MAIN)).unwrap() {
            break;
        }
        loads += is_load as u32;
    }
    assert_eq!((loads, &*w.describe(step(MAIN))), (63, "0/0/0 a value that isn't loaded yet"));
    w.must(step(A)).unwrap();
    w.must(Step::Settle(0)).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "saw 1 and 0\n");
}

#[test]
fn an_intrinsic_is_off_from_the_start_by_hotspots_options() {
    let mut w = from_the_start(CLASSES, "Hello", Memory::plain());
    for option in ["-XX:DisableIntrinsic=_countPositives", "-XX:-SpecialStringEquals"] {
        w.machines[0].option(option).unwrap();
    }
    for none in ["-XX:-_countPositives", "-XX:DisableIntrinsic=SpecialStringEquals"] {
        assert!(w.machines[0].option(none).is_err(), "{none}");
    }
    let off = w.jvm(0, 0).unwrap().intrinsics().into_iter().filter(|i| i.1 == "off").map(|i| i.0);
    assert_eq!(off.collect::<Vec<_>>(), ["_countPositives", "SpecialStringEquals"]);
}

#[test]
fn an_intrinsic_is_switched_from_its_next_call_on() {
    let off: Step = "intrinsic 0/0/UseSHA256Intrinsics/off".parse().unwrap();
    let all: Step = "intrinsic 0/0/all/element".parse().unwrap();
    assert_eq!(
        [off, all].map(|s| s.to_string()),
        ["intrinsic 0/0/UseSHA256Intrinsics/off", "intrinsic 0/0/all/element"]
    );
    assert_eq!("intrinsic 0/0/sun.security.provider.SHA2.implCompress0/off".parse(), Ok(off));
    assert!("intrinsic 0/0/all/on".parse::<Step>().unwrap_err().contains("element, word, whole, off"));
    assert!("intrinsic 0/0/UseSHA/off".parse::<Step>().unwrap_err().contains("UseSHA512Intrinsics"));
    let mut w = java("Hashed", Memory::plain());
    until_it_hashes(&mut w);
    let mut java = w.clone();
    java.must(off).unwrap();
    assert!(java != w);
    java = World::read(&java.written()).unwrap();
    let (in_java, own) = (java.finish().unwrap(), w.finish().unwrap());
    assert_eq!(java.console(0), w.console(0));
    // What is hashed after the first block takes the Java code.
    assert!(in_java > own + 10_000, "{in_java} and {own}");
}

#[test]
fn method_handles_and_their_errors_give_a_real_jvms_output() {
    let mut w = java("Handles", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Handles.expected"));
}

#[test]
fn annotations_at_run_time_give_a_real_jvms_output() {
    let mut w = java("Notes", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Notes.expected"));
}

/// Of two modules one is a directory and the other a jar. The second time it starts another JVM as itself.
#[test]
fn a_program_that_is_a_module_gives_a_real_jvms_output() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/modular/files");
    let new = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let jdks = [Image::of_this_computer().ok(), Image::of(Path::new(&new)).ok()];
    for jdk in jdks.into_iter().flatten() {
        let mut said = String::new();
        for words in [&["a", "b"][..], &["again"]] {
            let mut m = java_machine_on(jdk.clone(), "m0", Memory::plain(), &at, None, "").unwrap();
            m.option("--module=app/app.Main").unwrap();
            m.arguments(&words.iter().map(|w| w.to_string()).collect::<Vec<_>>());
            let mut w = World::default();
            w.add(m);
            w.finish().unwrap();
            said += &w.console(0);
        }
        assert_eq!(said.replace("\r\n", "\n"), include_str!("../guests/modular/real.txt"));
    }
}

/// The JDK's own code says so, and the JVM ends.
#[test]
fn a_module_that_isnt_there_ends_the_jvm_at_its_start() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/modular/files");
    let mut m = java_machine_on(Image::of_this_computer().unwrap(), "m0", Memory::plain(), &at, None, "").unwrap();
    m.option("--module=nope/app.Main").unwrap();
    let mut w = World::default();
    w.add(m);
    w.finish().unwrap();
    let says =
        "Error occurred during initialization of boot layer\njava.lang.module.FindException: Module nope not found\n";
    assert_eq!(w.console(0).replace("\r\n", "\n"), says);
    assert_eq!(w.machines[0].processes[0].ended, Some(1));
}

#[test]
fn objects_kept_in_a_stream_give_a_real_jvms_output() {
    let mut w = java("Kept", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Kept.expected"));
}

#[test]
fn hashes_orders_and_random_bytes_are_the_same_for_a_seed_and_others_for_another() {
    let run = |seed| {
        let mut w = from_the_start(CLASSES, "Orders", Memory::plain());
        w.machines[0].seed(seed);
        w = start(w);
        w.finish().unwrap();
        w.console(0)
    };
    assert_eq!(from_the_start(CLASSES, "Orders", Memory::plain()), {
        let mut w = from_the_start(CLASSES, "Orders", Memory::plain());
        w.machines[0].seed(0);
        w
    });
    let (first, second) = (run(0), run(7));
    assert_eq!(first, run(0));
    assert_eq!(second, run(7));
    for (what, (a, b)) in first.lines().zip(second.lines()).enumerate() {
        assert_ne!(a, b, "line {what}");
    }
    assert_eq!(first.lines().nth(2), Some("abcdef"));
}

#[test]
fn proxies_give_a_real_jvms_output() {
    let mut w = java("Proxies", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Proxies.expected"));
}

#[test]
fn var_handles_with_every_access_and_conversion_give_a_real_jvms_output() {
    let mut w = java("Vars", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Vars.expected"));
}

#[test]
fn lambdas_switches_and_hidden_classes_that_the_jdk_makes_give_a_real_jvms_output() {
    let mut w = java("Dyn", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Dyn.expected"));
}

/// A dynamic constant has one value for all places that load it. The first thread has made one and stands before it
/// writes that down; the second makes another, loads it once, and stands between its two loads when the first goes on.
#[test]
fn two_threads_that_make_one_constant_at_once_load_the_same_from_every_place() {
    let mut w = two_threads_of(java_from("guests/bytecodes/classes", "Twice", Memory::plain()));
    // The thread's part of what is shown; the instruction it stands before is in the second line.
    let stands = |w: &World, t: Who, text: &str| {
        let all = w.look("threads", 0).unwrap();
        let own = all.split(&format!("\n0/0/{} ", t.2)).nth(1).unwrap().lines().nth(1);
        own.is_some_and(|l| l.contains(text))
    };
    let go = |w: &mut World, t: Who, text: &str| {
        // The bootstrap counts what it makes. From there it isn't far.
        until(w, t, "constantsMade");
        while !stands(w, t, text) {
            w.must(step(t)).unwrap();
        }
    };
    go(&mut w, A, ": Keeps(");
    // 32 is the constant between the two loads of the one, which is 29.
    go(&mut w, B, "index: 32 }");
    assert!(stands(&w, A, ": Keeps("));
    w.finish().unwrap();
    assert_eq!(w.console(0), "true true true\n");
}

/// The first thread has made its answer and stands before it writes it down; the second goes through it all.
#[test]
fn two_threads_that_link_one_call_at_once_are_given_the_same_object() {
    let mut w = two_threads("Once", Memory::plain());
    let linking = |w: &World| w.look("threads", 0).unwrap().contains(": Links(");
    // Two loads come before it: of the method, and of the object that goes with it.
    loop {
        until(&mut w, A, "vmtarget");
        // The method that links is innermost, and not waiting for a call.
        let all = w.look("threads", 0).unwrap();
        if all.lines().any(|l| l.contains("the linking of the call") && l.contains(": GetField(")) {
            break;
        }
        w.must(step(A)).unwrap();
    }
    while !linking(&w) {
        w.must(step(A)).unwrap();
    }
    w.alone(B).unwrap();
    assert!(linking(&w));
    w.finish().unwrap();
    assert_eq!(w.console(0), "true\n");
}

#[test]
fn the_class_loader_files_beside_classes_and_services_give_a_real_jvms_output() {
    let mut w = java("Loads", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Loads.expected"));
}

#[test]
fn the_hooks_run_after_the_last_thread_that_is_no_daemon_and_the_status_says_that_main_threw() {
    let mut w = java("Ends", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Ends.expected"));
    assert_eq!(w.machines[0].processes[0].ended, Some(1));
    let mut w = java("Hello", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.machines[0].processes[0].ended, Some(0));
}

#[test]
fn what_a_program_allocates_is_counted_exactly() {
    let mut w = java("Allocates", Memory::plain());
    assert!(w.until(MAIN, "/app/Allocates.class").unwrap());
    let before = w.allocated(0);
    w.finish().unwrap();
    let after = w.allocated(0);
    let new = |class: &str| {
        let old = before.get(class).copied().unwrap_or_default();
        (after[class].0 - old.0, after[class].1 - old.1)
    };
    // Sizes as HotSpot's: a header of 12 bytes and 9 of fields, a header of 16 and ten longs.
    assert_eq!(new("Allocates$Node"), (800, 800 * 24));
    assert_eq!(new("long[]"), (500, 500 * 96));
}

/// The first thread has stored to its half, and stands before the load of the other half.
fn halves(memory: Memory) -> World {
    let mut w = two_threads("Halves", memory);
    until(&mut w, A, "load byte[]");
    w
}

#[test]
fn a_load_of_eight_bytes_waits_until_the_store_to_four_of_them_has_left_the_buffer() {
    let mut w = halves(Memory::x86());
    until(&mut w, B, "store byte[]");
    w.must(step(B)).unwrap();
    // It reads the other half around its own store, which waits, and before the other's arrives.
    w.must(step(A)).unwrap();
    while !w.describe(step(A)).contains("load byte[]") {
        w.must(step(A)).unwrap();
    }
    assert!(w.can().unwrap().contains(&Step::Drain(0, 0, 1)) && !w.can().unwrap().contains(&step(A)));
    assert!(!w.step(step(A)).unwrap());
    w.must(Step::Drain(0, 0, 1)).unwrap();
    w.must(step(A)).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "0,1\n");
}

/// What the first thread prints that loads the other half and then all eight bytes, with stores so much older.
fn halves_seen(half: u32, all: u32) -> Option<String> {
    let mut w = halves(Memory::views());
    until(&mut w, B, "store byte[]");
    w.must(step(B)).unwrap();
    for older in [half, all] {
        until(&mut w, A, "load byte[]");
        if !w.step(if older > 0 { Step::Older(0, 0, 1, older) } else { step(A) }).unwrap() {
            return None;
        }
    }
    w.finish().unwrap();
    Some(w.console(0).trim().into())
}

#[test]
fn a_load_of_eight_bytes_sees_an_older_half_unless_that_half_was_seen() {
    assert_eq!(halves_seen(0, 0).as_deref(), Some("2,200000001"));
    assert_eq!(halves_seen(1, 0).as_deref(), Some("0,200000001"));
    assert_eq!(halves_seen(1, 1).as_deref(), Some("0,1"));
    // Who has seen the other's store can't see the bytes without it.
    assert_eq!(halves_seen(0, 1), None);
}

#[test]
fn both_stores_wait_in_their_buffers_and_both_threads_read_zero() {
    let mut w = two_threads("Buffers", Memory::x86());
    for t in [A, B] {
        until(&mut w, t, "load Buffers");
    }
    let memory = w.look("memory", 0).unwrap();
    assert!(
        memory.contains("thread 1's buffer: Buffers.x = 1") && memory.contains("thread 2's buffer: Buffers.y = 1"),
        "{memory}"
    );
    for t in [A, B] {
        w.must(step(t)).unwrap();
    }
    w.finish().unwrap();
    assert_eq!(w.console(0), "0,0\n");
}

#[test]
fn the_same_steps_on_plain_memory_read_one() {
    let mut w = two_threads("Buffers", Memory::plain());
    for t in [A, B] {
        until(&mut w, t, "load Buffers");
    }
    for t in [A, B] {
        w.must(step(t)).unwrap();
    }
    w.finish().unwrap();
    assert_eq!(w.console(0), "1,1\n");
}

#[test]
fn an_update_is_lost_without_the_monitor_and_a_thread_waits_with_it() {
    let mut w = two_threads("Counter", Memory::plain());
    // A holds the monitor; B comes to it and can't go on.
    until(&mut w, A, "store Counter@");
    assert!(!w.until(B, "with").unwrap());
    assert!(w.look("threads", 0).unwrap().contains("(waits)"));
    assert!(!w.step(step(B)).unwrap());
    // A has read the other counter and not yet written it when B does both.
    until(&mut w, A, ".without = 1");
    w.alone(B).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "with 2, without 1\n");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_plain() {
    copied_and_read_back("plain");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_arm() {
    copied_and_read_back("arm");
    // Not in compiled code: the last way of a weak compare-and-swap there is that it fails, and its loop would never end.
    copied_and_read_back("power-interpreted");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_x86() {
    copied_and_read_back("x86");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_views() {
    copied_and_read_back("views");
}

fn copied_and_read_back(memory: &str) {
    let mut w = two_threads("Buffers", Memory::named(memory).unwrap());
    let start = w.clone();
    let mut taken = Vec::new();
    let mut there = World::default();
    // The last that can happen each time: another order than finish()'s.
    while let Some(s) = w.can().unwrap().last().copied() {
        if taken.len() % 50 == 0 {
            there = World::read(&w.written()).unwrap();
            assert_eq!(there, w);
        }
        // A state kept outside the world would show here: the one read back had none.
        there.must(s).unwrap();
        w.must(s).unwrap();
        // What went apart stays so: it is enough to look at some of the steps, the first and the last of each round.
        if matches!(taken.len() % 50, 0..5 | 49) {
            assert_eq!(there, w);
        }
        taken.push(s);
    }
    assert!(taken.len() > 30);
    // At the end too, when the threads have left one another all there is to leave.
    assert_eq!(World::read(&w.written()).unwrap(), w);
    let mut again = start.clone();
    for s in &taken {
        again.must(s.to_string().parse().unwrap()).unwrap();
    }
    assert_eq!(again, w);
    // And the first copy is as it was: it can go another way.
    let mut other = start;
    other.finish().unwrap();
    assert_ne!(other.console(0), "");
    assert_ne!(other, w);
}

fn asks_and_answers(lossy: bool) -> World {
    let mut w = java("Asks", Memory::plain());
    w.add(toy_machine("m1", Memory::plain(), include_str!("../guests/answers.toy")));
    w.network.lossy = lossy;
    w
}

#[test]
fn a_jvm_asks_and_another_kind_of_guest_answers_over_the_network() {
    let mut w = asks_and_answers(false);
    w.alone(MAIN).unwrap();
    w.alone((1, 0, 0)).unwrap();
    // Both wait, with the question on its way.
    assert_eq!(w.can().unwrap(), [Step::Deliver(1)]);
    assert!(w.look("net", 0).unwrap().contains("are you there?"));
    w.finish().unwrap();
    assert_eq!((w.console(0).as_str(), w.console(1).as_str()), ("answer: yes\n", "asked: are you there?\n"));
}

#[test]
fn a_lost_packet_leaves_both_waiting() {
    let mut w = asks_and_answers(true);
    w.alone(MAIN).unwrap();
    w.alone((1, 0, 0)).unwrap();
    assert_eq!(w.can().unwrap(), [Step::Deliver(1), Step::Lose(1)]);
    w.must(Step::Lose(1)).unwrap();
    assert_eq!(w.can().unwrap(), []);
    assert_eq!(w.console(0), "");
    assert!(!asks_and_answers(false).step(Step::Lose(1)).unwrap());
}

#[test]
fn what_isnt_modelled_stops_by_its_name_when_a_run_comes_to_it() {
    let mut w = java("Refused", Memory::plain());
    // Of a machine without that program Java says so.
    w.machines[0].disk.put("/usr/bin/true", vec![0]).unwrap();
    let there = w.machines[0].disk.find("/usr/bin/true").unwrap();
    let determino::disk::Place::Node(n) = there else { panic!("a file") };
    w.machines[0].disk.set_mode(n, 0o755);
    let e = w.finish().unwrap_err();
    assert_eq!(e.0, "not emulated: the program /usr/bin/true, which a process starts");
    assert_eq!(w.console(0), "before\n");
    // The thread still stands there, and the world can be looked at.
    assert!(w.look("threads", 0).unwrap().contains("forkAndExec"));
}

#[test]
fn arithmetic_is_a_real_jvms() {
    let mut w = java("Arithmetic", Memory::plain());
    w.finish().unwrap();
    // What OpenJDK 21 printed.
    assert_eq!(w.console(0), include_str!("../guests/Arithmetic.expected"));
}

/// The same on whatever computer this runs: an x86 processor and an ARM one give other bits for 0 / 0.
#[test]
fn a_result_that_isnt_a_number_has_the_bits_that_a_real_jvm_gives_it_on_x86() {
    let mut w = java("Nans", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Nans.expected"));
}

#[test]
fn each_bytecode_does_what_a_real_jvm_does_with_it() {
    let mut w = java_from("guests/bytecodes/classes", "Each", Memory::plain());
    w.finish().unwrap();
    for (ours, theirs) in w.console(0).lines().zip(include_str!("../guests/bytecodes/Each.expected").lines()) {
        assert_eq!(ours, theirs);
    }
    assert_eq!(w.console(0), include_str!("../guests/bytecodes/Each.expected"));
}

#[test]
fn a_stack_trace_reads_as_a_real_jvms_does() {
    let mut w = java("Traces", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Traces.expected"));
}

#[test]
fn a_step_of_what_isnt_there_is_refused_and_described() {
    let mut w = from_the_start(CLASSES, "Hello", Memory::x86());
    w.must(step(MAIN)).unwrap();
    w.must(step(MAIN)).unwrap();
    assert_eq!(w.describe(step(MAIN)), "0/0/0 open \"/jdk/java/lang/Class.class\"");
    for s in [step(A), step((9, 9, 9)), Step::Drain(0, 0, 1), Step::Drain(9, 9, 9)] {
        assert_eq!(w.describe(s), format!("{s} not there"));
        assert!(!w.step(s).unwrap());
    }
    assert!(!w.step(Step::Deliver(1)).unwrap());
}

/// The first time an instruction is come to its class file's names are looked up. What it will be is shown already.
#[test]
fn an_instruction_that_isnt_linked_yet_is_shown_as_what_it_will_be() {
    let mut w = java("Hello", Memory::plain());
    let mut linked = vec![];
    while linked.len() < 3 {
        let shown = w.describe(step(MAIN));
        if let Some((_, links)) = shown.split_once(": links ").filter(|s| s.0.contains("own Hello.main")) {
            linked.push(links.split("; locals").next().unwrap().to_string());
            // It stands before a constant twice: at first to have it made.
            linked.dedup();
        }
        w.must(step(MAIN)).unwrap();
    }
    let call = "call java/io/PrintStream.println(Ljava/lang/String;)V";
    assert_eq!(linked, ["get java/lang/System.out", "\"Hello, world\"", call]);
}

/// The reader comes to a load of this field: how many older values may it see?
fn older(w: &World, t: Who) -> usize {
    w.can().unwrap().iter().filter(|s| matches!(s, Step::Older(m, p, n, _) if (*m, *p, *n) == t)).count()
}

#[test]
fn a_plain_flag_leaves_old_data_to_be_seen_and_a_volatile_flag_or_a_final_field_doesnt() {
    let mut w = two_threads("Flags", Memory::views());
    w.alone(A).unwrap();
    let mut to = |text: &str| {
        assert!(w.until(B, text).unwrap(), "{text}");
        older(&w, B)
    };
    assert_eq!(to("load Flags.flag"), 1);
    // `until` goes on from here with the newest: the flag is seen, and the data may still be the old.
    assert_eq!(to("load Flags.data"), 1);
    // Nothing that the reader has seen says that the volatile flag is up. Once it sees that, only the new data.
    assert_eq!(to("load Flags.volatileFlag"), 1);
    assert_eq!(to("load Flags.data2"), 0);
    to("load Flags.box");
    assert_eq!(to(".plain"), 1);
    to("load Flags.fin");
    assert_eq!(to(".kept"), 0);
}

#[test]
fn old_data_after_a_new_flag_reaches_the_console() {
    let mut w = two_threads("Flags", Memory::views());
    w.alone(A).unwrap();
    for field in ["load Flags.data", ".plain"] {
        assert!(w.until(B, field).unwrap());
        w.must(Step::Older(0, 0, 2, 1)).unwrap();
    }
    w.finish().unwrap();
    assert_eq!(w.console(0), "10 11 0 1\n");
}

#[test]
fn the_jdks_lock_parks_the_second_thread_until_the_first_unlocks() {
    for memory in ["plain", "x86", "arm", "arm-interpreted", "power", "power-interpreted", "views", "jam"] {
        let mut w = two_threads("Locks", Memory::named(memory).unwrap());
        until(&mut w, A, "store Locks.count");
        w.alone(B).unwrap();
        while w.step(Step::Drain(0, 0, 2)).unwrap() {
            w.alone(B).unwrap();
        }
        let threads = w.look("threads", 0).unwrap();
        assert!(threads.contains("0/0/2 park (waits)"), "{threads}");
        assert!(threads.contains("AbstractQueuedSynchronizer.acquire"), "{threads}");
        w.finish().unwrap();
        assert_eq!(w.console(0), "count 2\n");
    }
}

#[test]
fn the_second_thread_waits_while_the_first_initializes_a_class() {
    let mut w = two_threads("Late", Memory::plain());
    until(&mut w, A, "store Late$Slow.value");
    w.alone(B).unwrap();
    let all = w.look("threads", 0).unwrap();
    assert!(all.contains("0/0/2 woken") && all.contains("(waits)"), "{all}");
    assert!(w.look("jvm", 0).unwrap().contains("Late$Slow: being initialized by thread 1"));
    w.finish().unwrap();
    assert_eq!(w.console(0), "5 5\n");
}

/// As a real JVM: RUNNABLE, also after an interrupt, whose status stays.
#[test]
fn two_threads_whose_classes_need_each_other_wait_for_ever_and_say_they_run() {
    let mut w = two_threads("Needs", Memory::plain());
    until(&mut w, A, "Needs$Right");
    until(&mut w, B, "Needs$Left");
    w.finish().unwrap();
    assert_eq!(w.console(0), "RUNNABLE RUNNABLE\nRUNNABLE true\n");
    // One after the other there is no trouble.
    let mut w = two_threads("Needs", Memory::plain());
    w.alone(A).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "2 1\n");
}

/// Who was told says BLOCKED until it has had the lock, as seen on a real JVM.
#[test]
fn a_thread_told_that_a_class_is_done_is_blocked_until_it_goes_on() {
    let mut w = two_threads("Late", Memory::plain());
    until(&mut w, A, "store Late$Slow.value");
    w.alone(B).unwrap();
    until(&mut w, A, "threadStatus = 1025");
    w.must(step(A)).unwrap();
    until(&mut w, A, "unlock");
    // It has been told, and the lock is still the other's.
    until(&mut w, B, "again");
    assert!(!w.step(step(B)).unwrap());
    w.finish().unwrap();
    assert_eq!(w.console(0), "5 5\n");
}

#[test]
fn failed_initializers_and_the_interfaces_above_a_class_give_a_real_jvms_output() {
    let mut w = java("Fails", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Fails.expected"));
}

#[test]
fn a_waiting_thread_goes_on_only_after_the_notice_and_with_the_monitor() {
    let mut w = two_threads("Notices", Memory::plain());
    w.alone(A).unwrap();
    // In the wait set, without the monitor: the other can have it.
    until(&mut w, B, "notify");
    assert!(!w.step(step(A)).unwrap());
    w.must(step(B)).unwrap();
    // It has the notice, and the monitor is still the other's.
    until(&mut w, A, "again");
    assert!(!w.step(step(A)).unwrap());
    until(&mut w, B, "unlock");
    w.must(step(B)).unwrap();
    w.must(step(A)).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "there\n");
}

#[test]
fn an_interrupt_ends_a_wait_and_one_that_comes_before_the_wait_isnt_lost() {
    let mut w = two_threads("Interrupted", Memory::plain());
    // Into the wait set first, then the interrupt.
    let mut before = w.clone();
    w.alone(A).unwrap();
    assert!(w.look("threads", 0).unwrap().contains("(waits)"));
    w.alone(B).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "interrupted\n");
    // The interrupt comes when the waiter has asked whether there is one, and doesn't yet wait.
    until(&mut before, A, "wait ");
    before.alone(B).unwrap();
    before.finish().unwrap();
    assert_eq!(before.console(0), "interrupted\n");
}

/// It has the monitor again and is called waiting still. When it is called running, the interrupt has been taken back.
#[test]
fn who_an_interrupt_wakes_is_waiting_until_it_has_cleared_that() {
    let mut w = two_threads("GivesUp", Memory::plain());
    w.alone(B).unwrap();
    until(&mut w, A, "unlock");
    w.must(step(A)).unwrap();
    until(&mut w, B, "again");
    let mut seen = BTreeSet::new();
    while !seen.contains("RUNNABLE false\n") {
        let mut now = w.clone();
        until(&mut now, A, "write fd 1");
        now.must(step(A)).unwrap();
        seen.insert(now.console(0));
        w.must(step(B)).unwrap();
    }
    let seen: Vec<_> = seen.iter().map(|s| s.trim()).collect();
    assert_eq!(seen, ["RUNNABLE false", "WAITING false", "WAITING true"]);
}

#[test]
fn of_two_that_are_notified_at_once_the_second_can_be_interrupted_after_the_first_is_blocked() {
    const C: Who = (0, 0, 3);
    let mut w = java("OneByOne", Memory::plain());
    for t in [A, B] {
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
        w.alone(t).unwrap();
    }
    until(&mut w, MAIN, "notify");
    w.must(step(MAIN)).unwrap();
    until(&mut w, MAIN, "notify");
    w.alone(C).unwrap();
    // It leaves the wait set.
    w.must(step(B)).unwrap();
    w.finish().unwrap();
    assert!(w.console(0).starts_with("first is BLOCKED\n"), "{}", w.console(0));
    assert!(w.console(0).contains("second threw"), "{}", w.console(0));
}

#[test]
fn who_an_interrupt_wakes_sees_that_it_is_interrupted() {
    let mut w = two_threads("Interrupted", Memory::named("views").unwrap());
    w.alone(A).unwrap();
    w.alone(B).unwrap();
    until(&mut w, A, "again");
    until(&mut w, A, "load java.lang.Thread");
    // It can't see the flag as it was before.
    assert!(!w.step(Step::Older(0, 0, 1, 1)).unwrap());
    w.finish().unwrap();
    assert_eq!(w.console(0), "interrupted\n");
}

#[test]
fn a_threads_state_is_what_a_real_jvm_says_it_is() {
    for memory in ["plain", "x86", "arm", "arm-interpreted", "power", "power-interpreted", "views", "jam"] {
        let mut w = java("States", Memory::named(memory).unwrap());
        // Main asks again and again, so each thread has its turn: the other goes as far as it can after each step.
        while w.can().unwrap().iter().any(|s| !matches!(s, Step::Tick(..))) {
            for t in 0..w.machines[0].processes[0].threads.len() as u32 {
                let who = (0, 0, t);
                let _ = w.step(step(who)).unwrap() || w.step(Step::Drain(0, 0, t)).unwrap();
            }
        }
        assert_eq!(w.console(0), include_str!("../guests/States.expected"), "{memory}");
    }
}

#[test]
fn a_package_private_method_is_overridden_only_in_its_package_and_a_lambda_without_captures_is_one_object() {
    let mut w = java("Places", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Places.expected"));
}

#[test]
fn a_wait_or_a_notice_without_the_monitor_throws_as_in_a_real_jvm() {
    let mut w = java("Owners", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Owners.expected"));
}

#[test]
fn the_call_of_a_native_method_is_a_fence_unless_it_is_compiled_in_place() {
    // A calls Thread.yield() between its store and its load, B only Thread.currentThread().
    let mut w = two_threads("Yields", Memory::x86());
    until(&mut w, B, "load Yields.x");
    until(&mut w, A, "load Yields.y");
    let memory = w.look("memory", 0).unwrap();
    assert!(memory.contains("thread 2's buffer: Yields.y = 1"), "{memory}");
    assert!(!memory.contains("thread 1's buffer: Yields"), "{memory}");
}

/// Mixed orders, each from its seed: what the JDK's collections, locks, pools and atomics give is the same in all.
fn mixed(main: &str, expected: &str, memory: &str, seeds: std::ops::Range<u64>) {
    let mut start = java(main, Memory::named(memory).unwrap());
    until(&mut start, MAIN, "spawn");
    mixed_on(start, expected, memory, seeds, None);
}

/// `SEEDS=N` in the environment: N seeds more, for a longer run. `settles`: every so many steps all stores are seen by all, and what was there before them no more.
fn mixed_on(start: World, expected: &str, memory: &str, seeds: std::ops::Range<u64>, settles: Option<u64>) {
    let more: u64 = std::env::var("SEEDS").ok().and_then(|n| n.parse().ok()).unwrap_or(0);
    for seed in seeds.start..seeds.end + more {
        let mut w = start.clone();
        let mut n = seed;
        for steps in 1u64.. {
            if settles.is_some_and(|every| steps.is_multiple_of(every)) {
                w.must(Step::Settle(0)).unwrap();
            }
            let mut can = w.can().unwrap_or_else(|e| panic!("{memory}, seed {seed}: {e}"));
            // Time goes by only when nothing else can happen: a wait of minutes ends early otherwise, and rightly.
            if can.iter().any(|s| !matches!(s, Step::Tick(..))) {
                can.retain(|s| !matches!(s, Step::Tick(..)));
            }
            if can.is_empty() {
                break;
            }
            n = n.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            w.must(can[(n >> 33) as usize % can.len()]).unwrap_or_else(|e| panic!("{memory}, seed {seed}: {e}"));
        }
        assert_eq!(w.console(0), expected, "{memory}, seed {seed}");
    }
}

const LIBRARY: &str = include_str!("../guests/Library.expected");
const WIDER: &str = include_str!("../guests/Wider.expected");
const TIMED: &str = include_str!("../guests/Timed.expected");

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_plain_memory() {
    mixed("Library", LIBRARY, "plain", 1..4);
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed("Library", LIBRARY, "x86", 1..4);
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_with_older_values() {
    mixed("Library", LIBRARY, "views", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_plain_memory() {
    mixed("Wider", WIDER, "plain", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed("Wider", WIDER, "x86", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_with_older_values() {
    mixed("Wider", WIDER, "views", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_plain() {
    mixed("Timed", TIMED, "plain", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_x86() {
    mixed("Timed", TIMED, "x86", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_views() {
    mixed("Timed", TIMED, "views", 1..4);
}

#[test]
fn a_wait_for_the_wall_clock_is_longer_if_that_is_set_back_and_a_sleep_isnt() {
    let mut w = java("Clocks", Memory::plain());
    w.alone(MAIN).unwrap();
    let start = w.machines[0].clocks.read(&w.machines[0].counter, Clock::Monotonic);
    // Parked until 10 ms of the wall clock from now, which goes an hour back: only the hour and 10 ms end that.
    const HOUR: i64 = 3_600_000_000_000;
    w.must(Step::Set(0, -HOUR)).unwrap();
    assert_eq!(w.can().unwrap(), [Step::Tick(0, HOUR as u64 + 10_000_000)]);
    w.must(Step::Tick(0, 10_000_000)).unwrap();
    assert!(!w.step(step(MAIN)).unwrap());
    // Set forward again: over at once, and to the program no time has gone by on the wall but those 10 ms.
    w.must(Step::Set(0, HOUR)).unwrap();
    w.alone(MAIN).unwrap();
    assert_eq!(w.console(0), "parked 10000000 10\n");
    // It sleeps now.
    w.must(Step::Set(0, -HOUR)).unwrap();
    assert_eq!(w.can().unwrap(), [Step::Tick(0, 10_000_000)]);
    w.finish().unwrap();
    assert_eq!(w.console(0), "parked 10000000 10\nslept 10000000 -3599990\n");
    assert_eq!(w.machines[0].clocks.read(&w.machines[0].counter, Clock::Monotonic), start + 20_000_000);
}

#[test]
fn a_coarse_clock_and_a_coarse_timer_are_what_java_sees() {
    let mut w = java("Clocks", Memory::plain());
    // As on Windows: the wall clock and the waits go by 15.625 ms, nanoTime is finer.
    const GRAIN: i64 = 15_625_000;
    w.machines[0].clocks = Clocks { real_grain: GRAIN, timer_grain: GRAIN, monotonic_grain: 100, ..Clocks::default() };
    w.finish().unwrap();
    assert_eq!(w.console(0), "parked 15625000 15\nslept 15625000 16\n");
}

#[test]
fn a_clock_that_goes_slower_than_the_counter_makes_a_sleep_longer() {
    let mut w = java("Clocks", Memory::plain());
    w.must(Step::Slew(0, -100_000_000)).unwrap();
    let before = w.machines[0].counter.cycles;
    w.finish().unwrap();
    assert!(w.console(0).contains("slept 10000000 10\n"), "{}", w.console(0));
    // Two waits of 10 ms by a clock that is a tenth slow.
    assert_eq!(w.machines[0].counter.cycles - before, 22_222_223);
}

#[test]
fn a_thread_that_spins_until_a_time_ends_only_if_time_goes_by() {
    let mut w = java("Spins", Memory::plain());
    until(&mut w, MAIN, "clock(");
    let mut still = w.clone();
    for _ in 0..10_000 {
        still.must(step(MAIN)).unwrap();
    }
    w.machines[0].counter.pace = 1_000;
    w.finish().unwrap();
    assert!(w.console(0).trim().parse::<u32>().unwrap() < 1_000);
    // Or by a tick from outside.
    assert_eq!(still.console(0), "");
    still.must(Step::Tick(0, 1_000_000)).unwrap();
    still.finish().unwrap();
    assert!(!still.console(0).is_empty());
}

/// Notified's two waiters are in the wait set, the one with a time limit first; and its other thread has begun.
fn two_wait_and_one_notifies() -> World {
    let mut w = java("Notified", Memory::plain());
    for t in [A, B] {
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
        w.alone(t).unwrap();
    }
    until(&mut w, MAIN, "spawn");
    w.must(step(MAIN)).unwrap();
    w
}

#[test]
fn a_waiter_whose_time_is_over_leaves_the_notice_to_the_next() {
    const C: Who = (0, 0, 3);
    let mut w = two_wait_and_one_notifies();
    // The time is over and the waiter gone from the wait set, when the notifying thread has the monitor already.
    until(&mut w, C, "notify");
    w.must(Step::Tick(0, 5_000_000)).unwrap();
    let mut late = w.clone();
    w.must(step(A)).unwrap();
    w.alone(C).unwrap();
    w.finish().unwrap();
    // Interrupted besides, before it had the monitor again.
    assert_eq!(w.console(0), "threw; went on\n");
    // It is over, and the waiter hasn't done anything about it: the notice goes to it, and is all there is.
    late.alone(C).unwrap();
    late.finish().unwrap();
    assert!(late.stands(B).unwrap().is_some(), "{}", late.console(0));
}

#[test]
fn who_was_notified_and_then_interrupted_goes_on_and_the_notice_isnt_lost() {
    const C: Who = (0, 0, 3);
    let mut w = two_wait_and_one_notifies();
    w.alone(C).unwrap();
    // B waits on; another notice, given by hand, lets the program end.
    w.alone(A).unwrap();
    assert!(w.stands(A).unwrap().is_none());
    let process = &mut w.machines[0].processes[0];
    let (_, waiting) =
        process.monitors.waiting.iter_mut().find(|(_, w)| w.iter().any(|w| w.thread == Some(2))).unwrap();
    let b = waiting.pop().unwrap();
    process.monitors.woken.insert(b.who, b.times);
    w.finish().unwrap();
    assert_eq!(w.console(0), "went on, interrupted; went on\n");
}

/// Seen on a real JDK 21, twice in some millions of rounds. Java doesn't allow it.
#[test]
fn on_21_a_notice_can_be_lost_to_an_interrupt_of_the_same_moment_and_only_if_asked_for() {
    const C: Who = (0, 0, 3);
    let lose = Step::Overlook(0, 0, 3);
    let begun = |arguments: &[String]| {
        let mut w = from_the_start(CLASSES, "Notified", Memory::plain());
        w.machines[0].arguments(arguments);
        let mut w = start(w);
        for t in [Some(A), Some(B), None] {
            until(&mut w, MAIN, "spawn");
            w.must(step(MAIN)).unwrap();
            t.iter().for_each(|t| _ = w.alone(*t).unwrap());
        }
        until(&mut w, C, "notify");
        w
    };
    let mut mended = begun(&["interrupt".into()]);
    mended.machines[0].quirk("interrupt-takes-notify", false).unwrap();
    assert!(!mended.step(lose).unwrap());
    // The first waiter sleeps: it can't overlook anything.
    assert!(!begun(&[]).step(lose).unwrap());
    let mut w = begun(&["before".into()]);
    assert!(!w.can().unwrap().contains(&lose));
    let mut usual = w.clone();
    usual.alone(C).unwrap();
    usual.alone(A).unwrap();
    w.must(lose).unwrap();
    w.alone(C).unwrap();
    w.alone(A).unwrap();
    // Either way the second waits on. But the first has the notice in the one, and in the other nobody has.
    let first = |w: &mut World| {
        let process = &mut w.machines[0].processes[0];
        let (_, waiting) =
            process.monitors.waiting.iter_mut().find(|(_, w)| w.iter().any(|w| w.thread == Some(2))).unwrap();
        let b = waiting.pop().unwrap();
        process.monitors.woken.insert(b.who, b.times);
        w.finish().unwrap();
        w.console(0)
    };
    assert_eq!(first(&mut usual), "went on, interrupted; went on\n");
    assert_eq!(first(&mut w), "threw; went on\n");
}

#[test]
fn a_guest_that_isnt_a_jvm_has_the_same_clocks() {
    let mut w = World::default();
    w.add(toy_machine("m", Memory::plain(), "now r0\nadd r0 500\nuntil r0\nwall r1\nnow r2\nprint {r1} {r2}"));
    w.finish().unwrap();
    assert_eq!(w.console(0), "1767225600000000500 1000000500\n");
}

/// The JDK's own classes for files, on a disk that does its own things in between; programs see nothing of that.
fn files(main: &str, expected: &str, memory: &str) {
    let mut w = java(main, Memory::named(memory).unwrap());
    w.machines[0].disk.with_ext4(8);
    until(&mut w, MAIN, "makedirectory");
    // `views` keeps what was there before each store, and with each what its thread had seen: for a buffer of 16 KB
    // that is cleared byte by byte it is too much. So these runs give older values up now and then.
    mixed_on(w, expected, memory, 1..3, (memory == "views").then_some(1000));
}

const STREAMS: &str = include_str!("../guests/Streams.expected");
const PATHS: &str = include_str!("../guests/Paths.expected");

#[test]
fn java_io_gives_a_real_jvms_output_on_plain_memory_and_with_older_values() {
    files("Streams", STREAMS, "plain");
    files("Streams", STREAMS, "views");
}

#[test]
fn java_io_gives_a_real_jvms_output_on_x86() {
    files("Streams", STREAMS, "x86");
}

#[test]
fn java_nio_file_gives_a_real_jvms_output_on_plain_memory_and_with_older_values() {
    files("Paths", PATHS, "plain");
    files("Paths", PATHS, "views");
}

#[test]
fn java_nio_file_gives_a_real_jvms_output_on_x86() {
    files("Paths", PATHS, "x86");
}

fn file(w: &World, path: &str) -> String {
    let disk = &w.machines[0].disk;
    String::from_utf8(disk.bytes(&disk.find(path).unwrap()).unwrap().to_vec()).unwrap()
}

/// A file has one position for all who use it: another's `seek` between a thread's own and its write takes the write there.
#[test]
fn a_seek_between_anothers_seek_and_write_takes_that_write_to_its_place() {
    let mut w = two_threads("Seeks", Memory::plain());
    until(&mut w, A, "write fd 3");
    until(&mut w, B, "write fd 3");
    w.alone(A).unwrap();
    w.finish().unwrap();
    // A's word went to 5, and B's behind it.
    assert_eq!(w.console(0), "-----leftright\n");
    // One after the other each has its place.
    let mut w = two_threads("Seeks", Memory::plain());
    w.alone(A).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "left-right\n");
}

#[test]
fn a_read_between_the_calls_of_set_length_is_undone_and_the_byte_read_twice() {
    let mut w = two_threads("Lengths", Memory::plain());
    until(&mut w, A, "seek");
    w.must(step(A)).unwrap();
    until(&mut w, B, "write fd 1");
    w.finish().unwrap();
    assert_eq!((w.console(0), file(&w, "/tmp/file")), ("a\na\n".into(), "abcd".into()));
}

#[test]
fn a_read_of_the_console_waits_until_something_is_typed_and_exit_ends_all_threads() {
    let mut w = java("Echo", Memory::plain());
    w.finish().unwrap();
    assert_eq!((w.console(0), w.can().unwrap()), ("".into(), vec![]));
    w.types(0, "one\n");
    w.finish().unwrap();
    assert_eq!(w.console(0), "you said one\n");
    w.types(0, "two\nbye\n");
    w.finish().unwrap();
    assert_eq!(w.console(0), "you said one\nyou said two\n");
    assert!(w.look("threads", 0).unwrap().contains("ended with 3"), "{}", w.look("threads", 0).unwrap());
}

/// What the program reads when it starts again after a power failure, with how the console stood when it failed. The
/// power fails at every point of its first run at which the disk can be different, with all that the disk may have
/// done by itself until then.
fn after_power(main: &str) -> BTreeSet<(bool, String)> {
    let key = |d: &Disk| serde_json::to_string(d).unwrap();
    let mut w = java(main, Memory::plain());
    w.machines[0].disk.put("/data/state", b"old".to_vec()).unwrap();
    w.machines[0].disk.with_ext4(4096);
    until(&mut w, MAIN, "\"/data/beside\"");
    // All disks that there can be, by what they are.
    let mut disks = BTreeMap::from([(key(&w.machines[0].disk), w.machines[0].disk.clone())]);
    let (mut out, mut tried) = (BTreeSet::new(), BTreeSet::new());
    loop {
        let mut to_do: Vec<Disk> = disks.values().cloned().collect();
        while let Some(d) = to_do.pop() {
            for own in d.can() {
                let mut next = d.clone();
                assert!(next.own(own));
                if disks.insert(key(&next), next.clone()).is_none() {
                    to_do.push(next);
                }
            }
        }
        let console = w.console(0);
        for d in disks.values() {
            let mut dark = d.clone();
            dark.power();
            if !tried.insert((key(&dark), console.clone())) {
                continue;
            }
            let mut w = w.clone();
            w.machines[0].disk = d.clone();
            w.must(Step::Power(0)).unwrap();
            w = start(w);
            until(&mut w, MAIN, "write fd 1");
            w.must(step(MAIN)).unwrap();
            let read = w.console(0)[console.len()..].trim().to_string();
            out.insert((console.contains("saved"), read));
        }
        // To the program's next step that changes the disk or the console.
        let next = loop {
            let calls = |r: &Request| {
                matches!(r, Request::Open { .. } | Request::Write { .. } | Request::Sync { .. } | Request::Path { .. })
            };
            while w.stands(MAIN).unwrap().is_some_and(|r| !calls(&r)) {
                w.must(step(MAIN)).unwrap();
            }
            if w.stands(MAIN).unwrap().is_none() {
                return out;
            }
            let mut next = w.clone();
            next.must(step(MAIN)).unwrap();
            if next.machines[0].disk != w.machines[0].disk || next.console(0) != console {
                break next;
            }
            w = next;
        };
        // On each of the disks.
        disks = disks
            .into_values()
            .map(|d| {
                let mut w = w.clone();
                w.machines[0].disk = d;
                w.must(step(MAIN)).unwrap();
                let d = w.machines[0].disk.clone();
                (key(&d), d)
            })
            .collect();
        w = next;
    }
}

#[test]
fn a_program_that_syncs_before_it_renames_reads_its_old_or_new_state_after_a_power_failure() {
    let read: Vec<(bool, String)> = after_power("Careful").into_iter().collect();
    let expected = [(false, "read new"), (false, "read old"), (true, "read new"), (true, "read old")];
    assert_eq!(read, expected.map(|(saved, r)| (saved, r.to_string())));
}

#[test]
fn a_program_that_doesnt_sync_can_read_noughts_for_its_state_after_a_power_failure() {
    let read = after_power("Careless");
    let all: BTreeSet<&str> = read.iter().map(|r| r.1.as_str()).collect();
    assert_eq!(all, BTreeSet::from(["read 000", "read new", "read old"]));
}

#[test]
fn after_a_power_failure_the_wall_clock_goes_on_and_the_other_starts_again() {
    let mut w = World::default();
    w.add(toy_machine("m", Memory::plain(), "now r0\nwall r1\nprint {r0} {r1}"));
    w.must(Step::Tick(0, 1000)).unwrap();
    w.finish().unwrap();
    w.must(Step::Power(0)).unwrap();
    w.finish().unwrap();
    let console = w.console(0);
    let read: Vec<Vec<i64>> = console.lines().map(|l| l.split(' ').map(|n| n.parse().unwrap()).collect()).collect();
    assert!(read[1][0] < read[0][0], "{console}");
    assert_eq!(read[1][1], read[0][1], "{console}");
}

#[test]
fn a_world_with_open_files_and_a_busy_disk_reads_back_and_goes_on_the_same() {
    let mut w = java("Paths", Memory::x86());
    w.machines[0].disk.with_ext4(8);
    until(&mut w, MAIN, "resize");
    let mut there = World::read(&w.written()).unwrap();
    assert_eq!(there, w);
    assert!(w.look("disk", 0).unwrap().contains("open file"), "{}", w.look("disk", 0).unwrap());
    for w in [&mut w, &mut there] {
        w.finish().unwrap();
    }
    assert_eq!(there, w);
    assert_eq!(w.console(0), PATHS);
}

#[test]
fn a_programs_own_loader_gives_a_real_jvms_output() {
    let mut w = java("Loaders", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Loaders.expected"));
}

#[test]
fn classes_of_different_loaders_keep_apart_as_in_a_real_jvm() {
    let mut w = java("Apart", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Apart.expected"));
}

/// The first stands before it reads the class's file; the second goes through it all.
#[test]
fn of_two_threads_that_define_one_class_at_once_the_later_is_told_that_it_is_there() {
    let mut w = two_threads("Rivals", Memory::plain());
    until(&mut w, A, "Rivals$Kid.class");
    w.alone(B).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "class java.lang.LinkageError class Rivals$Kid false false\n");
}

/// The first is within the loader's code; the second can't come there, though the loader itself locks nothing.
#[test]
fn a_loader_that_is_not_parallel_capable_has_its_monitor_held_by_whoever_asks_it() {
    let mut w = two_threads("Rivals$Held", Memory::plain());
    until(&mut w, A, "Rivals$Kid.class");
    w.alone(B).unwrap();
    // It has said that it is BLOCKED, which is 1025, and can't go on.
    assert!(!w.step(step(B)).unwrap());
    assert!(w.look("threads", 0).unwrap().contains("the JVM's call of a class loader"));
    w.finish().unwrap();
    assert_eq!(w.console(0), "class Rivals$Kid class Rivals$Kid true true\n");
}

/// Its frames go on on whichever carrier is next, in any order of the threads.
#[test]
fn virtual_threads_give_a_real_jvms_output() {
    let mut w = java("Carried", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), CARRIED);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed("Carried", CARRIED, "x86", 1..3);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_with_older_values() {
    let mut start = java("Carried", Memory::views());
    until(&mut start, MAIN, "spawn");
    // Without this, what each place has held grows with every look at a state in a loop: a minute and a half.
    mixed_on(start, CARRIED, "views", 1..3, Some(1000));
}

const CARRIED: &str = include_str!("../guests/Carried.expected");

#[test]
fn continuations_yield_and_refuse_as_a_real_jvms_do() {
    let mut w = java("Resumes", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Resumes.expected"));
}

#[test]
fn walks_of_the_stack_and_traces_of_other_threads_are_a_real_jvms() {
    let mut w = java("Walks", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Walks.expected"));
}

#[test]
fn scoped_values_are_found_on_the_stack_and_in_each_threads_own_cache() {
    let mut w = java("Scoped", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Scoped.expected"));
}

/// As in OpenJDK 21, and not in 25: the program hangs, though nothing holds the second up but the first's carrier.
#[test]
fn a_virtual_thread_that_parks_with_a_monitor_keeps_its_carrier() {
    let mut w = java("Pinned", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), "");
    let threads = w.look("threads", 0).unwrap();
    assert!(threads.contains("java/lang/VirtualThread.parkOnCarrierThread"), "{threads}");
}

#[test]
fn one_that_waits_is_given_another_carrier_and_one_without_a_monitor_leaves_its_own() {
    for main in ["Pinned$Waits", "Pinned$Free"] {
        let mut w = java(main, Memory::plain());
        w.finish().unwrap();
        assert_eq!(w.console(0), "the second ran\n", "{main}");
    }
}

/// The carrier is about to say PARKED (4). The unpark sees PARKING, so it only leaves its permit; and the carrier has to
/// look at that once more. Or the unpark comes just after, and has to have the frames run again itself.
#[test]
fn an_unpark_just_before_or_after_a_virtual_thread_is_parked_isnt_lost() {
    for after in [false, true] {
        let mut w = java("Unparked", Memory::plain());
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
        until(&mut w, A, ".state = 4 Volatile");
        assert!(w.look("threads", 0).unwrap().contains("put away under"));
        if after {
            w.alone(A).unwrap();
        }
        // The frames that were put away are part of what is written down.
        assert!(World::read(&w.written()).unwrap() == w);
        w.alone(MAIN).unwrap();
        assert_eq!(w.console(0), "");
        w.finish().unwrap();
        assert_eq!(w.console(0), "goes on\n", "{after}");
        assert!(!w.look("threads", 0).unwrap().contains("put away under"));
    }
}

#[test]
fn sums_and_compressed_bytes_are_a_real_jvms_also_from_a_world_kept_between_two_calls() {
    let mut w = java("Zips", Memory::plain());
    // Half of the lines: there are streams that have begun.
    while w.console(0).lines().count() < 34 {
        w.must(step(MAIN)).unwrap();
    }
    let mut read = World::read(&w.written()).unwrap();
    assert!(read == w);
    // Through a file it is the same.
    let file = std::env::temp_dir().join(format!("half-a-zip-{}.world", std::process::id()));
    w.save(&file).unwrap();
    assert!(World::load(&file).unwrap() == w);
    std::fs::write(&file, "{}").unwrap();
    assert!(World::load(&file).unwrap_err().contains("this version can't read the world in"));
    std::fs::remove_file(&file).unwrap();
    for w in [&mut w, &mut read] {
        w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Zips.expected"));
    }
}

#[test]
fn a_program_in_a_jar_with_another_beside_it_gives_a_real_jvms_output() {
    let mut w = java_from("guests/jars/files", "main.jar", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/jars/Main.expected"));
}

/// A path of more than one place is for the JDK's class loader: what a program sees stays as it was. Among it: no frame
/// of a hidden class in a trace, and an array's name that can't be one.
#[test]
fn classes_that_the_jdks_own_loader_finds_give_a_real_jvms_output() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
    for (main, expected) in [
        ("Fails", include_str!("../guests/Fails.expected")),
        ("Loads", include_str!("../guests/Loads.expected")),
        ("Walks", include_str!("../guests/Walks.expected")),
    ] {
        let mut w = World::default();
        w.add(java_machine_with("m0", Memory::plain(), &classes, ".,absent.jar", main).unwrap());
        w.finish().unwrap();
        assert_eq!(w.console(0), expected);
    }
}

#[test]
fn the_jdks_logging_gives_a_real_jvms_output() {
    let mut w = java("Logs", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Logs.expected"));
}

#[test]
fn class_files_that_end_too_early_give_a_real_jvms_errors() {
    let mut w = java("Cut", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Cut.expected"));
}

#[test]
fn references_queues_cleaners_and_finalizers_give_a_real_jvms_output() {
    for (memory, when) in [("plain", Collects::Asked), ("x86", Collects::Always), ("views", Collects::Asked)] {
        let mut w = from_the_start(CLASSES, "Cleared", Memory::named(memory).unwrap());
        w.machines[0].collects(when);
        w = start(w);
        w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Cleared.expected"));
    }
}

#[test]
fn an_object_can_go_between_two_questions_after_it_and_not_while_a_frame_holds_it() {
    let mut w = java("Twice", Memory::plain());
    let collect = Step::Collect(0, 0, false);
    assert!(!w.step(collect).unwrap(), "only a JVM that is set to have such ones");
    w = java("Twice", Memory::plain());
    w.machines[0].collects(Collects::Always);
    until(&mut w, MAIN, "Twice.asked = 0");
    let mut before = w.clone();
    until(&mut w, MAIN, "Twice.asked = 1");
    let mut without = w.clone();
    without.finish().unwrap();
    assert_eq!(without.console(0), "there\n");
    let mut held = w.clone();
    w.must(collect).unwrap();
    w = World::read(&w.written()).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "gone\n");
    // Before the first question nothing is printed at all.
    before.must(collect).unwrap();
    before.finish().unwrap();
    assert_eq!(before.console(0), "");
    // The second has its answer on the stack.
    until(&mut held, MAIN, ".referent");
    held.must(step(MAIN)).unwrap();
    held.must(collect).unwrap();
    held.finish().unwrap();
    assert_eq!(held.console(0), "there\n");
}

#[test]
fn a_machines_domain_is_what_stands_behind_the_first_dot_of_its_name() {
    for (name, domain) in [("m0", "[]"), ("m0.example.org", "[example.org]")] {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join(CLASSES);
        let mut m = java_machine(name, Memory::plain(), &classes, "Domain").unwrap();
        m.option("--add-exports=java.base/sun.net.dns=ALL-UNNAMED").unwrap();
        let mut w = World::default();
        w.add(m);
        w.finish().unwrap();
        assert_eq!(w.console(0).trim(), domain);
    }
}

#[test]
fn the_files_under_dev_are_those_of_a_real_linux() {
    let mut w = java("Devices", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Devices.expected"));
}

/// Whoever drives chooses what a collection takes of what nobody can reach, in what order it says so, and whether a local
/// that is read no more still holds its object.
#[test]
fn a_collection_can_leave_what_nobody_reaches_and_go_in_any_order() {
    let mut w = from_the_start(CLASSES, "Goes", Memory::plain());
    w.machines[0].collects(Collects::Always);
    w = start(w);
    let mut early = w.clone();
    until(&mut w, MAIN, "Goes.asked = 1");
    let own = |w: &World| -> Vec<_> {
        let p = &w.machines[0].processes[0];
        let j = w.jvm(0, 0).unwrap();
        p.would_go(false).into_iter().filter(|g| j.class_of_object(g.object) == Some("Goes$Node")).collect()
    };
    let gives = |steps: &[Step]| {
        let mut w = w.clone();
        steps.iter().for_each(|s| w.must(s.to_string().parse().unwrap()).unwrap());
        w.must(Step::Collect(0, 0, false)).unwrap();
        w.finish().unwrap();
        w.console(0).trim().to_string()
    };
    let [above, below, other] = *own(&w) else { panic!("three can go") };
    // The last that came to the queue is the first out of it.
    assert_eq!(gives(&[]), "above gone; below gone; other gone; mine there;  other below above");
    let keep = |n| Step::Keep(0, 0, n);
    // Who is left can still lead to it, so it is left too; not the other way round.
    assert_eq!(gives(&[keep(above.object)]), "above there; below there; other gone; mine there;  other");
    assert_eq!(gives(&[keep(below.object)]), "above gone; below there; other gone; mine there;  other above");
    let first = |n| Step::First(0, 0, n);
    let order = [first(other.reference), first(below.reference)];
    assert_eq!(gives(&order), "above gone; below gone; other gone; mine there;  above below other");
    let idle = w.machines[0].processes[0].idle(0);
    let is_mine =
        |i: &&determino::jvm::collect::Idle| w.jvm(0, 0).unwrap().class_of_object(i.object) == Some("Goes$Node");
    let mine: Vec<_> = idle.iter().filter(is_mine).collect();
    let [mine] = *mine else { panic!("main holds one: {idle:?}") };
    let forget = Step::Forget(0, 0, 0, mine.frame, mine.local);
    assert_eq!(gives(&[forget]), "above gone; below gone; other gone; mine gone;  mine other below above");
    // It is for one collection.
    let mut w = w.clone();
    w.must(keep(above.object)).unwrap();
    w.must(Step::Collect(0, 0, false)).unwrap();
    assert_eq!(own(&w).len(), 2);
    w.must(forget).unwrap();
    assert!(!w.step(forget).unwrap(), "it holds nothing now");
    // While `Named` calls the constructor above, it will still read its `this` and its node, but not its queue.
    until(&mut early, MAIN, ".referent");
    let idle = early.machines[0].processes[0].idle(0);
    let innermost =
        early.jvm(0, 0).unwrap().method_named("Goes$Named.<init>(LGoes$Node;Ljava/lang/ref/ReferenceQueue;)V");
    let locals: Vec<_> = idle.iter().filter(|i| Some(i.method) == innermost).map(|i| i.local).collect();
    assert_eq!(locals, [2]);
}

/// The JDK keeps much by weak references: what it still needs has to stay.
#[test]
fn collections_at_any_moment_change_nothing_that_a_program_prints() {
    for (main, expected) in [
        ("Dyn", include_str!("../guests/Dyn.expected")),
        ("Proxies", include_str!("../guests/Proxies.expected")),
        ("Carried", include_str!("../guests/Carried.expected")),
    ] {
        // From the start: it leaves the JDK much of what it keeps so.
        let mut w = from_the_start(CLASSES, main, Memory::plain());
        w.machines[0].collects(Collects::Always);
        let (mut done, mut collections) = (0u32, 0);
        loop {
            let threads = w.machines[0].processes.first().map_or(0, |p| p.threads.len() as u32);
            let mut went = false;
            for t in 0..threads {
                while w.step(Step::Thread(0, 0, t)).unwrap() {
                    (went, done) = (true, done + 1);
                    if done.is_multiple_of(4_999) {
                        collections += w.step(Step::Collect(0, 0, true)).unwrap() as u32;
                    }
                }
            }
            if !went {
                let Some(s) = w.can().unwrap().first().copied() else { break };
                w.must(s).unwrap();
            }
        }
        assert!(collections > 20, "{collections}");
        assert_eq!(w.console(0), expected, "{main}");
    }
}

/// A machine with a JDK 25, if this computer has one: where JDK25 says, or where Debian puts it.
fn machine_25(main: &str) -> Option<determino::os::Machine> {
    machine_25_on(Memory::plain(), main)
}

fn machine_25_on(memory: Memory, main: &str) -> Option<determino::os::Machine> {
    Some(started(new_25(memory, main)?).unwrap())
}

fn new_25(memory: Memory, main: &str) -> Option<determino::os::Machine> {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else {
        eprintln!("not run: no JDK 25 at {home}");
        return None;
    };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
    let mut m = java_machine_on(jdk, "m25", memory, &classes, None, main).unwrap();
    uses_the_inside(&mut m, main);
    Some(m)
}

fn on_25(main: &str, expected: &str) {
    let Some(m) = machine_25(main) else { return };
    let mut w = World::default();
    w.add(m);
    w.finish().unwrap();
    assert_eq!(w.console(0), expected, "{main}");
}

#[test]
fn a_jdk_25_beside_a_21_each_lays_out_objects_as_its_own_jvm_does() {
    let mut w = java("Layout", Memory::plain());
    let Some(m) = machine_25("Layout") else { return };
    w.add(m);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Layout.expected"));
    assert_eq!(w.console(1), include_str!("../guests/on25/Layout.expected"));
}

#[test]
fn a_jdk_25s_files_stack_walks_and_references_give_a_real_jvms_output() {
    on_25("Odd", include_str!("../guests/Odd.expected"));
    on_25("Edges", include_str!("../guests/on25/Edges.expected"));
    on_25("Paths", include_str!("../guests/on25/Paths.expected"));
    on_25("Walks", include_str!("../guests/on25/Walks.expected"));
    on_25("Loads", include_str!("../guests/on25/Loads.expected"));
    on_25("Zips", include_str!("../guests/on25/Zips.expected"));
    on_25("Cleared", include_str!("../guests/Cleared.expected"));
}

#[test]
fn a_jdk_25s_reflection_and_logging_give_a_real_jvms_output() {
    on_25("Reflects", include_str!("../guests/on25/Reflects.expected"));
    on_25("Logs", include_str!("../guests/Logs.expected"));
}

/// `Some.java:123` as `Some.java`.
fn without_lines(told: &str) -> String {
    let mut parts = told.split(".java:");
    let first = parts.next().unwrap_or_default().to_string();
    parts.fold(first, |all, part| all + ".java" + part.trim_start_matches(|c: char| c.is_ascii_digit()))
}

#[test]
fn a_jdk_25s_virtual_threads_keep_their_monitors_and_leave_their_carrier_for_one() {
    on_25("Owned", include_str!("../guests/on25/Owned.expected"));
    on_25("Resumes", include_str!("../guests/on25/Resumes.expected"));
    // Its trace has a line of the JDK's own source, which isn't the same in each update of 25.
    let Some(m) = machine_25("Carried") else { return };
    let mut w = World::default();
    w.add(m);
    w.finish().unwrap();
    assert_eq!(without_lines(&w.console(0)), without_lines(include_str!("../guests/on25/Carried.expected")));
    // With 21 this one stands still.
    on_25("Pinned", "the second ran\n");
}

fn mixed_monitors_on_25(memory: &str) {
    let Some(m) = machine_25_on(Memory::named(memory).unwrap(), "Owned") else { return };
    let mut w = World::default();
    w.add(m);
    until(&mut w, MAIN, "spawn");
    // The JDK's start stores much that every thread would keep an old view of.
    let settles = (memory == "views").then_some(10_000);
    mixed_on(w, include_str!("../guests/on25/Owned.expected"), memory, 1..3, settles);
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_plain_memory() {
    mixed_monitors_on_25("plain");
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed_monitors_on_25("x86");
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_with_older_values() {
    mixed_monitors_on_25("views");
}

/// Each of the others for as long as it can. Time doesn't go by.
fn all_but(w: &mut World, who: Who) {
    let next = |w: &World| {
        let of = |s: &Step| matches!(s, Step::Thread(m, p, t) if (*m, *p, *t) != who);
        w.can().unwrap().into_iter().find(of)
    };
    while let Some(Step::Thread(m, p, t)) = next(w) {
        w.alone((m, p, t)).unwrap();
    }
}

/// A virtual thread on its way out of its carrier or back, and main, which lets it go on. Before each step of the one that
/// has to do with the virtual thread or a monitor, the other goes as far as it can.
fn interrupted_everywhere(main: &str, main_is_interrupted: bool) {
    ["hotspot", "openj9"].into_iter().for_each(|jvm| interrupted_everywhere_on(jvm, main, main_is_interrupted));
}

fn interrupted_everywhere_on(jvm: &str, main: &str, main_is_interrupted: bool) {
    let Some(mut m) = new_25(Memory::plain(), main) else { return };
    m.has_jvm(jvm).unwrap();
    let mut w = World::default();
    w.add(started(m).unwrap());
    until(&mut w, MAIN, "store Leaves.goes");
    if main_is_interrupted {
        all_but(&mut w, MAIN);
    } else {
        while w.console(0).is_empty() {
            let Some(s) = w.can().unwrap().into_iter().find(|s| *s != step(MAIN)) else { panic!("it never was in") };
            if w.describe(s).contains("store Leaves.in") {
                break;
            }
            w.must(s).unwrap();
        }
    }
    let mut points = 0;
    while points < 200 {
        let may = |s: &Step| if main_is_interrupted { *s == step(MAIN) } else { *s != step(MAIN) };
        let Some(s) = w.can().unwrap().into_iter().find(may) else { break };
        let what = w.describe(s);
        let words = ["VirtualThread@", "lock ", "wait ", "woken ", "again ", "notify", "take ", "list of virtual"];
        if words.iter().any(|t| what.contains(t)) && !what.starts_with("own") {
            points += 1;
            let mut other = if points % 25 == 0 { World::read(&w.written()).unwrap() } else { w.clone() };
            assert!(other == w);
            if main_is_interrupted {
                all_but(&mut other, MAIN);
            } else {
                other.alone(MAIN).unwrap();
            }
            other.finish().unwrap();
            assert_eq!(other.console(0), "went on\n", "{jvm} interrupted before {what}");
        }
        w.must(s).unwrap();
    }
    assert!(points > 10, "{points}");
}

#[test]
fn a_virtual_thread_that_leaves_for_a_monitor_misses_no_release_whenever_it_comes() {
    interrupted_everywhere("Leaves$Enters", false);
    interrupted_everywhere("Leaves$Enters", true);
}

#[test]
fn a_virtual_thread_that_leaves_in_a_wait_misses_no_notice_whenever_it_comes() {
    interrupted_everywhere("Leaves$Waits", false);
    interrupted_everywhere("Leaves$Waits", true);
}

#[test]
fn a_virtual_thread_whose_wait_ends_by_itself_misses_no_notice_whenever_it_comes() {
    interrupted_everywhere("Leaves$WaitsAWhile", false);
    interrupted_everywhere("Leaves$WaitsAWhile", true);
}

/// A real JDK 25 does the same, four times of four each: with the virtual thread first it stood still, with the platform
/// thread first it ended. Since 25.0.6 such a thread looks from time to time.
#[test]
fn a_platform_thread_is_stranded_behind_a_virtual_one_that_was_told_and_has_no_carrier() {
    let ways = [("Stranded", true, false), ("Stranded", false, true), ("Stranded$PlatformFirst", true, true)];
    for (main, has_quirk, ends) in ways {
        let Some(mut m) = machine_25(main) else { return };
        m.quirk("platform-thread-stranded", has_quirk).unwrap();
        let mut w = World::default();
        w.add(m);
        // Main and another ask again and again, so all take turns, and time goes by.
        for n in 0..2_400_000 {
            if n % 1_000 == 0 {
                w.step(Step::Tick(0, 10_000_000)).unwrap();
            }
            for t in 0..w.machines[0].processes.first().map_or(0, |p| p.threads.len() as u32) {
                w.step(step((0, 0, t))).unwrap();
            }
            if !w.can().unwrap().iter().any(|s| matches!(s, Step::Thread(..))) {
                let Some(s) = w.can().unwrap().first().copied() else { break };
                w.must(s).unwrap();
            }
        }
        assert_eq!(w.console(0), if ends { "had it\n" } else { "" }, "{main}");
        if !ends {
            let locks = w.look("locks", 0).unwrap();
            assert!(locks.contains("is told"), "{locks}");
        }
    }
}

#[test]
fn a_jdk_25s_threads_say_what_state_they_are_in() {
    let Some(m) = machine_25("States") else { return };
    let mut w = World::default();
    w.add(m);
    while w.can().unwrap().iter().any(|s| !matches!(s, Step::Tick(..))) {
        for t in 0..w.machines[0].processes[0].threads.len() as u32 {
            w.step(step((0, 0, t))).unwrap();
        }
    }
    assert_eq!(w.console(0), include_str!("../guests/States.expected"));
}

#[test]
fn a_wait_with_a_time_below_zero_throws_and_from_where_each_jdk_does() {
    let mut w = java("Negative", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), "timeout value is negative, from wait0\n".repeat(2));
    on_25("Negative", &"timeout value is negative, from wait\n".repeat(2));
}

fn jvm(w: &mut World) -> &mut determino::jvm::Jvm {
    match &mut w.machines[0].processes[0].program {
        Program::Jvm(j) => j,
        _ => unreachable!("a JVM"),
    }
}

/// How the guest `Deep`, about to do the act of this name, goes on to say what came of it. None: `main` ended.
fn told(mut w: World, name: &str) -> Option<String> {
    let says = format!("write fd 1 \"{name}: ");
    let there = w.until(MAIN, &says).unwrap();
    there.then(|| w.describe(step(MAIN)).split_once(&says).unwrap().1.trim_end_matches("\\n\"").into())
}

/// What `Deep` says of an act of this name if one thing in it fails: each that can in turn, and at last none.
fn with_each_failing(w: &World, name: &str, what: Fails) -> BTreeSet<String> {
    let mut w = w.clone();
    let mut all = BTreeSet::new();
    // To the look at the clock behind the act.
    w.must(step(MAIN)).unwrap();
    while !w.describe(step(MAIN)).contains("clock(") {
        if w.fails(MAIN) == Some(what) {
            let mut other = w.clone();
            if other.step(Step::Fail(0, 0, 0)).unwrap() {
                all.extend(told(other, name));
            }
        }
        w.must(step(MAIN)).unwrap();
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
        w.must(step(MAIN)).unwrap();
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

/// Main alone as far as it goes, then the others, and the time when nobody can go on. These of main's starts of a thread
/// fail, counted from 0.
fn with_starts_failing(mut w: World, which: &[usize]) -> String {
    let mut n = 0;
    loop {
        if w.fails(MAIN) == Some(Fails::Start) {
            n += 1;
            if which.contains(&(n - 1)) {
                w.must(Step::Fail(0, 0, 0)).unwrap();
                continue;
            }
        }
        if w.step(step(MAIN)).unwrap() {
            continue;
        }
        let Some(s) = w.can().unwrap().into_iter().next() else { return w.console(0) };
        w.must(s).unwrap();
    }
}

const REFUSED: &str = "java.lang.OutOfMemoryError: unable to create native thread: possibly out of memory or \
                       process/resource limits reached";

#[test]
fn a_thread_that_the_system_refuses_is_new_and_can_be_started_again() {
    let told = with_starts_failing(java("Starts", Memory::plain()), &[0]);
    let first =
        format!("platform {REFUSED}, is NEW, alive false\nagain start returned\nit runs\nvirtual 1 start returned\n");
    assert!(told.starts_with(&first), "{told}");
    assert!(told.ends_with("5 ran\n"), "{told}");
}

/// Real JVMs do the same.
#[test]
fn after_a_refused_carrier_the_virtual_threads_of_that_thread_never_run_until_another_starts_one() {
    let begins = "platform start returned\nit runs\n";
    let ends = "virtual 3 start returned\nvirtual 4 start returned\n0 ran\nfrom another start returned\n";
    let refused = |n| format!("virtual {n} {REFUSED}, is TERMINATED, alive false\n");
    let told = with_starts_failing(java("Starts", Memory::plain()), &[1]);
    assert_eq!(told, format!("{begins}{}virtual 2 start returned\n{ends}4 ran\n", refused(1)));
    let Some(m) = machine_25("Starts") else { return };
    let mut w = World::default();
    w.add(m);
    // One start of the JDK's own thread for virtual threads comes before. Here the pool looks two places back.
    let told = with_starts_failing(w, &[2, 3]);
    assert_eq!(told, format!("{begins}{}{}{ends}3 ran\n", refused(1), refused(2)));
}

/// What `Deep` says if one thing fails in each of its acts, at every place in turn.
fn failures(m: World) -> [String; 3] {
    let mut out = [const { String::new() }; 3];
    acts(m, |name, w| {
        let Body::Jvm(t) = &w.machines[0].processes[0].threads[0].body else { unreachable!("a JVM's") };
        // All frames but the one of the JVM's own. With so many calls the look at the clock is the last that fits.
        let deep = t.depth() as u32 - 1;
        let mut ends = BTreeSet::new();
        for d in deep..deep + 25 {
            let mut w = w.clone();
            jvm(&mut w).stack = d;
            w.must(step(MAIN)).unwrap();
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
    w.machines[0].limits(1500, 8 << 20);
    w = start(w);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Limits.expected"));
}

#[test]
fn the_ends_of_a_jdk_25s_stack_and_heap_give_a_real_jvms_output() {
    let Some(m) = new_25(Memory::plain(), "Limits") else { return };
    let mut w = World::default();
    w.add(m);
    w.machines[0].limits(1500, 8 << 20);
    w.finish().unwrap();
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
            w.machines[0].option(o).unwrap();
        }
        w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Heaps.expected"));
    }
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
    while w.fails(MAIN) != Some(Fails::Heap) || !w.can().unwrap().contains(&drain) {
        if !w.step(step(MAIN)).unwrap() {
            w.must(drain).unwrap();
        }
    }
    w.must(Step::Fail(0, 0, 0)).unwrap();
    assert_eq!(w.describe(step(MAIN)), "0/0/0 room, in vain");
    while w.can().unwrap().contains(&drain) {
        assert!(!w.step(step(MAIN)).unwrap());
        w.must(drain).unwrap();
    }
    w.must(step(MAIN)).unwrap();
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
    assert_eq!(w.describe(Step::Fail(0, 0, 0)), "fail 0/0/0 nothing that can fail");
    assert!(!w.step(Step::Fail(0, 0, 0)).unwrap());
    assert!(!w.step(Step::Fail(0, 0, 9)).unwrap());
    assert!(w == before);
}

/// `Changed` was compiled against other versions of some classes than it finds.
fn changed(jdk: Image, path: &str) -> String {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/changed");
    let mut w = World::default();
    let (at, path) = if path.is_empty() { (at.join("classes"), None) } else { (at, Some(path)) };
    w.add(java_machine_on(jdk, "m0", Memory::plain(), &at, path, "Changed").unwrap());
    w.finish().unwrap();
    w.console(0)
}

#[test]
fn what_changed_since_a_program_was_compiled_gives_a_real_jvms_errors() {
    let found = changed(Image::of_this_computer().unwrap(), "classes,absent.jar");
    assert_eq!(found, include_str!("../guests/changed/Changed.expected"));
}

#[test]
fn what_changed_since_a_program_was_compiled_gives_a_jdk_25s_errors() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return eprintln!("not run: no JDK 25 at {home}") };
    assert_eq!(changed(jdk, "classes,absent.jar"), include_str!("../guests/changed/Changed.expected25"));
}

/// What the JVM keeps of classes that it looked for in vain has two parts in its key, which JSON has no keys for.
#[test]
fn a_world_whose_program_found_a_class_missing_can_be_written() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/changed");
    let mut w = World::default();
    w.add(java_machine("m0", Memory::plain(), &at.join("classes"), "Changed").unwrap());
    w.finish().unwrap();
    assert!(World::read(&w.written()).unwrap() == w);
}

/// The JVM loads the program's classes itself: only the frames of the JDK's class loader are missing.
#[test]
fn what_changed_gives_the_same_errors_if_the_jvm_loads_the_program() {
    let errors = |s: &str| s.lines().filter(|l| !l.starts_with("    ")).map(String::from).collect::<Vec<_>>();
    let found = changed(Image::of_this_computer().unwrap(), "");
    assert_eq!(errors(&found), errors(include_str!("../guests/changed/Changed.expected")));
}

/// Guest `Nulls`, compiled with the names of the locals and without.
fn nulls(jdk: Image, with: &str) -> String {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/nulls/classes").join(with);
    let mut w = World::default();
    w.add(java_machine_on(jdk, "m0", Memory::plain(), &at, None, "Nulls").unwrap());
    w.finish().unwrap();
    w.console(0)
}

#[test]
fn what_was_null_is_said_in_a_real_jvms_words() {
    let jdk = || Image::of_this_computer().unwrap();
    assert_eq!(nulls(jdk(), "names"), include_str!("../guests/nulls/names.expected"));
    assert_eq!(nulls(jdk(), "plain"), include_str!("../guests/nulls/plain.expected"));
}

#[test]
fn what_was_null_is_said_in_a_jdk_25s_words() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let jdk = || Image::of(Path::new(&home));
    if jdk().is_err() {
        return eprintln!("not run: no JDK 25 at {home}");
    }
    assert_eq!(nulls(jdk().unwrap(), "names"), include_str!("../guests/nulls/names.expected25"));
    assert_eq!(nulls(jdk().unwrap(), "plain"), include_str!("../guests/nulls/plain.expected25"));
}

/// Guest `Main` in `guests/modules`, with the inside of `java.base` as closed as it is, or with some of it opened.
fn modules(jdk: Image, opened: bool) -> String {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/modules/classes");
    let mut m = java_machine_on(jdk, "m0", Memory::plain(), &at, None, "Main").unwrap();
    if opened {
        m.option("--add-opens=java.base/java.lang=ALL-UNNAMED").unwrap();
        m.option("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED").unwrap();
    }
    let mut w = World::default();
    w.add(m);
    w.finish().unwrap();
    w.console(0)
}

#[test]
fn what_modules_refuse_a_program_is_what_a_real_jvm_refuses_it() {
    let jdk = Image::of_this_computer().unwrap();
    assert_eq!(modules(jdk, false), include_str!("../guests/modules/expected"));
}

#[test]
fn options_open_a_module_as_for_a_real_jvm() {
    let jdk = Image::of_this_computer().unwrap();
    assert_eq!(modules(jdk, true), include_str!("../guests/modules/opened"));
}

#[test]
fn a_jdk_25s_modules_refuse_and_open_the_same() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return eprintln!("not run: no JDK 25 at {home}") };
    assert_eq!(modules(jdk.clone(), false), include_str!("../guests/modules/expected25"));
    assert_eq!(modules(jdk, true), include_str!("../guests/modules/opened25"));
}

/// All that this program of `Shapes` can print, in every order that its two threads' accesses can act in, from where
/// they begin with what is theirs to where they are through with it. What a thread does by itself is one step with what
/// comes after. It ends early once it has all of these.
fn shape(mut w: World, name: &str, enough: &[&str]) -> BTreeSet<String> {
    // The first of its own objects that each comes to.
    until(&mut w, A, " Shapes$");
    until(&mut w, B, " Shapes$");
    let (mut to_do, mut seen, mut out) = (vec![w], HashSet::new(), BTreeMap::new());
    while let Some(mut w) = to_do.pop() {
        // Its own steps are nobody else's concern, nor what the JDK's code looks up in objects that nobody stores to.
        let alone = |s: &str| {
            s.contains(" own ")
                || s.contains(" load ")
                    && !s.contains(" Shapes$")
                    && s.ends_with(char::is_alphanumeric)
                    && !s.ends_with(" Volatile")
                    && !s.ends_with(" AcquireRelease")
        };
        for t in [A, B] {
            while alone(&w.describe(step(t))) && w.step(step(t)).unwrap() {}
        }
        let p = &w.machines[0].processes[0];
        let mut power = p.memory.power().cloned();
        power.iter_mut().for_each(|p| p.numbers_anew());
        if !seen.insert(
            serde_json::to_string(&(&p.threads[1..], p.memory.processor(), power, &p.monitors.permits)).unwrap(),
        ) {
            continue;
        }
        assert!(seen.len() < 20_000, "{name} has too many states");
        // Each is a whole world: a program gone wrong would fill the computer's memory before it has that many states.
        assert!(to_do.len() < 150, "{name} has too many states to go on from");
        let stands = [A, B].map(|t| w.describe(step(t)));
        let ends = [0, 1].map(|t| [".r = ", ".s = "].iter().any(|r| stands[t].contains(r)));
        if ends == [true; 2] && [A, B].iter().all(|t| p.memory.at_rest(t.2)) {
            // What there is to print: the object's fields and what each is about to store.
            let object: u64 = stands[0].split(['@', '.']).nth(1).unwrap().parse().unwrap();
            let fields: Vec<_> = (0..12).map(|i| p.memory.at(object + 4 * i, 4)).collect();
            out.entry((stands, fields)).or_insert_with(|| {
                w.finish().unwrap();
                w.console(0).trim().to_string()
            });
            if !enough.is_empty() && enough.iter().all(|e| out.values().any(|o: &String| o == e)) {
                break;
            }
            continue;
        }
        // What the JDK's own code loads and stores acts in the program's order here, but for the swap that it is asked for.
        let its = [0, 1].map(|t| [" Shapes$", " swap ", " unlock "].iter().any(|s| stands[t].contains(s)));
        // What comes to a thread that reads no more makes a difference only once somebody waits until all have it.
        let reads = |t: u32| t > 0 && (!ends[t as usize - 1] || !p.memory.put_off(t).is_empty());
        let every = w.can().unwrap();
        let waits = ends == [true; 2] || [A, B].iter().any(|t| !ends[t.2 as usize - 1] && !every.contains(&step(*t)));
        let theirs = |s: &Step| match *s {
            Step::Thread(_, _, t) => t > 0 && !ends[t as usize - 1],
            Step::Older(_, _, t, _) | Step::Later(_, _, t) => t > 0 && !ends[t as usize - 1] && its[t as usize - 1],
            Step::Late(..) => true,
            Step::Reach(.., t) => waits || reads(t),
            _ => false,
        };
        let mut can: Vec<_> = every.iter().copied().filter(theirs).collect();
        // On POWER a store that goes to its own thread alone, and from there to the others, can do all that one can which
        // all have at once, or which is put off.
        let alone = |t: u32| {
            let stores = [" store ", " unlock "].iter().any(|s| stands[t as usize - 1].contains(s));
            stores && p.memory.power().is_some() && every.contains(&Step::Older(0, 0, t, 1))
        };
        let alone = [false, alone(1), alone(2)];
        can.retain(
            |s| !matches!(*s, Step::Thread(_, _, t) | Step::Later(_, _, t) if alone[t as usize] && its[t as usize - 1]),
        );
        let last = can.pop().unwrap_or_else(|| panic!("{name} doesn't go on: {stands:?}"));
        for s in can {
            let mut next = w.clone();
            next.must(s).unwrap();
            to_do.push(next);
        }
        w.must(last).unwrap();
        to_do.push(w);
    }
    let out = out.into_values().collect();
    let bytes: usize = seen.iter().map(|s: &String| s.len()).sum();
    println!("{name}: {} states of {} bytes, {out:?}", seen.len(), bytes / seen.len());
    out
}

fn shape_gives(name: &str, runs: Runs, expected: &[&str]) {
    let w = two_threads(&format!("Shapes${name}"), Memory::arm(runs));
    let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
    assert_eq!(shape(w, name, &[]), expected, "{name} {runs:?}");
}

/// Compiled code stores a volatile field by an instruction that holds no later load but one of its own kind. The
/// interpreter's load isn't, so it has a barrier before it.
#[test]
fn on_arm_a_compiled_volatile_store_comes_before_an_interpreted_volatile_load() {
    let name = "StoreBufferingMixed";
    let expected: BTreeSet<_> = ["0,1", "1,0", "1,1"].map(String::from).into();
    for which in [&["sets()V"][..], &["a()I"], &["sets()V", "a()I"], &[]] {
        let mut w = two_threads(&format!("Shapes${name}"), Memory::named("arm-mixed").unwrap());
        for m in which {
            let m = w.jvm(0, 0).unwrap().method_named(&format!("Shapes${name}.{m}")).unwrap();
            // The call is left a call.
            let all = w.jvm(0, 0).unwrap().compiles(m, 0, |c| c.about == About::Call, 9).unwrap();
            w.must(Step::Compile(0, 0, m, 0, *all.last().unwrap())).unwrap();
        }
        assert_eq!(shape(w, name, &[]), expected, "{which:?}");
    }
}

/// By the memory's name; on a JDK 25 if there is one.
fn shape_gives_on(memory: &str, version: u32, name: &str, expected: &[&str]) {
    let (memory_, main) = (Memory::named(memory).unwrap(), format!("Shapes${name}"));
    let w = match version {
        21 => two_threads(&main, memory_),
        _ => match machine_25_on(memory_, &main) {
            Some(m) => two_threads_of(World { machines: vec![m], ..World::default() }),
            None => return,
        },
    };
    let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
    assert_eq!(shape(w, name, &[]), expected, "{name} on {memory}, {version}");
}

const ALL_FOUR: [&str; 4] = ["0,0", "0,1", "1,0", "1,1"];
/// A second thread that loads twice says both.
const ALL_BY_ONE: [&str; 4] = ["0,0", "0,1", "0,10", "0,11"];

#[test]
fn on_arm_a_store_can_pass_and_be_passed_unless_a_volatile_access_keeps_it() {
    use Runs::*;
    for runs in [Compiled, Interpreter] {
        shape_gives("StoreBuffering", runs, &ALL_FOUR);
        shape_gives("StoreBufferingVolatile", runs, &["0,1", "1,0", "1,1"]);
        shape_gives("TwoStoresEach", runs, &["1,1", "2,1", "2,2", "1,2"]);
    }
    // C2's volatile store lets a later plain load pass, the interpreter's doesn't.
    shape_gives("StoreBufferingPlainLoads", Compiled, &ALL_FOUR);
    shape_gives("StoreBufferingPlainLoads", Interpreter, &["0,1", "1,0", "1,1"]);
}

#[test]
fn on_arm_a_flag_brings_what_was_stored_before_it_only_with_an_order_on_both_sides() {
    use Runs::*;
    for runs in [Compiled, Interpreter] {
        shape_gives("MessagePassing", runs, &ALL_BY_ONE);
        shape_gives("MessagePassingVolatile", runs, &["0,0", "0,1", "0,11"]);
        shape_gives("TwoLoadsOfOne", runs, &["0,0", "0,1", "0,11"]);
    }
}

/// A load comes after the one that its address is made from, an array's index too; not after one that a branch before it
/// looks at.
#[test]
fn on_arm_a_load_stays_behind_the_one_that_gave_its_address_and_not_behind_a_branch() {
    use Runs::*;
    shape_gives("MessagePassingIndex", Compiled, &["0,0", "0,11"]);
    shape_gives("MessagePassingBranch", Compiled, &["0,0", "0,1", "0,2"]);
    shape_gives("Publishes", Compiled, &["0,0", "0,1", "0,2"]);
    shape_gives("CallsLoaded", Compiled, &["0,0", "0,1", "0,2"]);
    for runs in [Compiled, Interpreter] {
        shape_gives("PublishesFinal", runs, &["0,1", "0,2"]);
    }
}

#[test]
fn on_arm_a_store_can_be_seen_before_an_earlier_load_is_done_unless_it_is_made_from_that() {
    use Runs::*;
    for runs in [Compiled, Interpreter] {
        shape_gives("LoadBuffering", runs, &ALL_FOUR);
        shape_gives("LoadBufferingData", runs, &["0,0", "1,0", "1,1"]);
        shape_gives("LoadBufferingVolatile", runs, &["0,0", "0,1", "1,0"]);
    }
}

/// On 21 C2 puts a full barrier at the end of such a constructor, on 25 one for stores, as the interpreter has it.
#[test]
fn on_arm_what_comes_after_a_final_fields_constructor_stays_behind_it_only_in_a_jdk_21s_compiled_code() {
    shape_gives("FinalThenLoads", Runs::Compiled, &["0,1", "1,0", "1,1"]);
    let w = two_threads("Shapes$FinalThenLoads", Memory::arm(Runs::Interpreter));
    assert!(shape(w, "FinalThenLoads", &["0,0"]).contains("0,0"));
    if let Some(m) = machine_25_on(Memory::arm(Runs::Compiled), "Shapes$FinalThenLoads") {
        let w = two_threads_of(World { machines: vec![m], ..World::default() });
        assert!(shape(w, "FinalThenLoads", &["0,0"]).contains("0,0"));
    }
}

#[test]
fn on_arm_monitors_keep_what_is_in_them_in_order_and_a_jdk_25s_lets_earlier_stores_in() {
    shape_gives("StoreBufferingLocked", Runs::Compiled, &["0,1", "1,0"]);
    shape_gives("StoresIntoMonitor", Runs::Compiled, &["0,0", "0,1", "0,11"]);
    if let Some(m) = machine_25_on(Memory::arm(Runs::Compiled), "Shapes$StoresIntoMonitor") {
        let w = two_threads_of(World { machines: vec![m], ..World::default() });
        assert!(shape(w, "StoresIntoMonitor", &["0,10"]).contains("0,10"));
    }
}

/// The code that leaves a monitor by an atomic instruction which also acquires is a barrier: that of JDK 21's
/// interpreter.
#[test]
fn on_arm_a_store_can_be_seen_before_the_unlock_that_it_comes_after_unless_that_is_a_barrier() {
    shape_gives_on("arm", 21, "StoreAfterMonitor", &ALL_BY_ONE);
    shape_gives_on("arm-interpreted", 21, "StoreAfterMonitor", &["0,0", "0,1", "0,11"]);
    shape_gives_on("arm", 25, "StoreAfterMonitor", &ALL_BY_ONE);
    shape_gives_on("arm-interpreted", 25, "StoreAfterMonitor", &ALL_BY_ONE);
}

#[test]
fn on_arm_a_compare_and_swap_is_a_barrier_only_if_it_is_volatile_and_one_instruction() {
    const KEPT: [&str; 3] = ["0,0", "0,1", "0,11"];
    for runs in ["", "-interpreted"] {
        shape_gives_on(&format!("arm{runs}"), 21, "StoreAfterSwap", &KEPT);
        shape_gives_on(&format!("arm{runs}"), 21, "SwapThenLoad", &["0,1", "1,0", "1,1"]);
        shape_gives_on(&format!("arm-8.0{runs}"), 21, "StoreBeforeSwapPlain", &KEPT);
    }
    // The pair of exclusives that HotSpot makes for a volatile one lets later accesses go between them.
    shape_gives_on("arm-8.0", 21, "StoreAfterSwap", &ALL_BY_ONE);
    shape_gives_on("arm-8.0", 21, "SwapThenLoad", &ALL_FOUR);
    // The interpreter has a barrier after it.
    shape_gives_on("arm-8.0-interpreted", 21, "StoreAfterSwap", &KEPT);
    // There it has one before it as well, which counts when it fails and so stores nothing.
    shape_gives_on("arm-8.0-interpreted", 21, "StoreThenSwapFails", &["0,1", "1,0", "1,1"]);
    shape_gives_on("arm-8.0", 21, "StoreThenSwapFails", &ALL_FOUR);
    shape_gives_on("arm-8.0-interpreted", 21, "SwapThenLoad", &["0,1", "1,0", "1,1"]);
    shape_gives_on("arm", 21, "StoreAfterSwapAcquire", &ALL_BY_ONE);
    shape_gives_on("arm-interpreted", 21, "StoreAfterSwapAcquire", &KEPT);
    shape_gives_on("arm", 21, "SwapThenLoadRelease", &ALL_FOUR);
}

#[test]
fn a_weak_compare_and_swap_fails_for_no_reason_only_in_compiled_code_for_a_processor_without_atomics() {
    shape_gives_on("arm-8.0", 21, "SwapFails", &["0,0", "1,0"]);
    for memory in ["arm", "arm-interpreted", "arm-8.0-interpreted"] {
        shape_gives_on(memory, 21, "SwapFails", &["1,0"]);
    }
    shape_gives_on("arm-8.0", 21, "SwapFailsStrong", &["1,0"]);
    for memory in ["arm", "arm-8.0"] {
        shape_gives_on(memory, 21, "SwapBoth", &["0,1", "2,0"]);
    }
}

#[test]
fn on_arm_a_store_passes_a_load_that_only_other_numbers_are_made_from() {
    shape_gives_on("arm", 21, "LoadBufferingBeside", &["2,0", "2,1", "6,0", "6,1"]);
    shape_gives_on("arm", 21, "LoadBufferingMade", &["0,0", "0,1", "1,0", "1,2"]);
}

/// Upstream's JDK-8262877: the sync is before a volatile load, and nothing but an lwsync before the volatile stores. An
/// lwsync doesn't put those of two threads in one order.
#[test]
fn on_power_volatile_accesses_of_two_threads_can_have_no_common_order_and_on_arm_they_have_one() {
    shape_gives_on("power", 21, "StoresBesideLoad", &["0,1", "0,2", "1,1", "1,2"]);
    shape_gives_on("arm", 21, "StoresBesideLoad", &["0,1", "1,1", "1,2"]);
}

/// The expectations are from the instructions that HotSpot makes, worked out before the runs.
fn on_power_all(half: usize) {
    const KEPT: [&str; 3] = ["0,0", "0,1", "0,11"];
    const NOT_BOTH_0: [&str; 3] = ["0,1", "1,0", "1,1"];
    // In compiled code, and in the interpreter.
    let all: [(&str, &[&str], &[&str]); 29] = [
        ("StoreBuffering", &ALL_FOUR, &ALL_FOUR),
        ("StoreBufferingVolatile", &NOT_BOTH_0, &NOT_BOTH_0),
        // The barrier is before a volatile load: nothing keeps a plain one behind a volatile store.
        ("StoreBufferingPlainLoads", &ALL_FOUR, &ALL_FOUR),
        ("StoreBufferingLocked", &["0,1", "1,0"], &["0,1", "1,0"]),
        ("TwoStoresEach", &["1,1", "2,1", "2,2", "1,2"], &["1,1", "2,1", "2,2", "1,2"]),
        ("MessagePassing", &ALL_BY_ONE, &ALL_BY_ONE),
        ("MessagePassingVolatile", &KEPT, &KEPT),
        ("MessagePassingIndex", &["0,0", "0,11"], &["0,0", "0,11"]),
        ("MessagePassingBranch", &["0,0", "0,1", "0,2"], &["0,0", "0,1", "0,2"]),
        ("TwoLoadsOfOne", &KEPT, &KEPT),
        ("Publishes", &["0,0", "0,1", "0,2"], &["0,0", "0,1", "0,2"]),
        ("PublishesFinal", &["0,1", "0,2"], &["0,1", "0,2"]),
        // An lwsync at its end, whatever the version.
        ("FinalThenLoads", &ALL_FOUR, &ALL_FOUR),
        ("CallsLoaded", &["0,0", "0,1", "0,2"], &["0,0", "0,1", "0,2"]),
        ("LoadBuffering", &ALL_FOUR, &ALL_FOUR),
        ("LoadBufferingData", &["0,0", "1,0", "1,1"], &["0,0", "1,0", "1,1"]),
        ("LoadBufferingVolatile", &["0,0", "0,1", "1,0"], &["0,0", "0,1", "1,0"]),
        ("LoadBufferingBeside", &["2,0", "2,1", "6,0", "6,1"], &["2,0", "2,1", "6,0", "6,1"]),
        ("LoadBufferingMade", &["0,0", "0,1", "1,0", "1,2"], &["0,0", "0,1", "1,0", "1,2"]),
        ("StoresIntoMonitor", &KEPT, &KEPT),
        // Leaving a monitor begins with an lwsync.
        ("StoreAfterMonitor", &KEPT, &KEPT),
        // Behind a compiled one is only an isync, which doesn't order what reaches the others.
        ("StoreAfterSwap", &ALL_BY_ONE, &KEPT),
        ("StoreAfterSwapAcquire", &ALL_BY_ONE, &KEPT),
        ("StoreBeforeSwapPlain", &ALL_BY_ONE, &KEPT),
        ("SwapThenLoad", &ALL_FOUR, &NOT_BOTH_0),
        ("SwapThenLoadRelease", &ALL_FOUR, &NOT_BOTH_0),
        ("SwapFails", &["0,0", "1,0"], &["1,0"]),
        ("SwapFailsStrong", &["1,0"], &["1,0"]),
        ("SwapBoth", &["0,1", "2,0"], &["0,1", "2,0"]),
    ];
    for (name, compiled, interpreted) in all.into_iter().skip(half).step_by(2) {
        shape_gives_on("power", 21, name, compiled);
        if interpreted != compiled {
            shape_gives_on("power-interpreted", 21, name, interpreted);
        }
    }
}

#[test]
fn on_power_each_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_power_all(0);
}

#[test]
fn on_power_each_other_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_power_all(1);
}

/// HotSpot's port for 32 bits has a full barrier behind each volatile load and both before and behind each volatile store:
/// two threads can do the same on either processor.
fn on_32_bit_arm(memory: &str, half: usize) {
    const KEPT: [&str; 3] = ["0,0", "0,1", "0,11"];
    const NOT_BOTH_0: [&str; 3] = ["0,1", "1,0", "1,1"];
    // In compiled code, and in the interpreter.
    let all: [(&str, &[&str], &[&str]); 20] = [
        ("StoreBuffering", &ALL_FOUR, &ALL_FOUR),
        ("StoreBufferingVolatile", &NOT_BOTH_0, &NOT_BOTH_0),
        ("StoreBufferingPlainLoads", &NOT_BOTH_0, &NOT_BOTH_0),
        ("StoreBufferingLocked", &["0,1", "1,0"], &["0,1", "1,0"]),
        ("MessagePassing", &ALL_BY_ONE, &ALL_BY_ONE),
        ("MessagePassingVolatile", &KEPT, &KEPT),
        ("MessagePassingIndex", &["0,0", "0,11"], &["0,0", "0,11"]),
        ("PublishesFinal", &["0,1", "0,2"], &["0,1", "0,2"]),
        // Of a constructor's end only C2's, before 25, holds loads.
        ("FinalThenLoads", &NOT_BOTH_0, &ALL_FOUR),
        ("LoadBufferingVolatile", &["0,0", "0,1", "1,0"], &["0,0", "0,1", "1,0"]),
        ("StoresBesideLoad", &["0,1", "1,1", "1,2"], &["0,1", "1,1", "1,2"]),
        ("StoresIntoMonitor", &KEPT, &KEPT),
        ("StoreAfterMonitor", &KEPT, &KEPT),
        ("StoreAfterSwap", &KEPT, &KEPT),
        // Weak ones are strong there, and of any mode as volatile.
        ("StoreAfterSwapAcquire", &KEPT, &KEPT),
        ("StoreBeforeSwapPlain", &KEPT, &KEPT),
        ("SwapThenLoad", &NOT_BOTH_0, &NOT_BOTH_0),
        ("SwapThenLoadRelease", &NOT_BOTH_0, &NOT_BOTH_0),
        ("SwapFails", &["1,0"], &["1,0"]),
        ("SwapFailsStrong", &["1,0"], &["1,0"]),
    ];
    for (name, compiled, interpreted) in all.into_iter().skip(half).step_by(2) {
        for (how, expected) in [("", compiled), ("-interpreted", interpreted)] {
            let memory = Memory::named(&format!("{memory}{how}")).unwrap();
            let mut w = from_the_start(CLASSES, &format!("Shapes${name}"), memory);
            w.machines[0].has_32_bits().unwrap();
            let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
            assert_eq!(shape(two_threads_of(start(w)), name, &[]), expected, "{name}{how}");
        }
    }
}

#[test]
fn on_an_armv7_each_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_32_bit_arm("armv7", 0);
}

#[test]
fn on_an_armv7_each_other_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_32_bit_arm("armv7", 1);
}

#[test]
fn on_an_armv8_that_runs_code_of_32_bits_each_pair_of_threads_gives_the_same() {
    on_32_bit_arm("arm", 0);
    on_32_bit_arm("arm", 1);
}

/// JDK-8333957: at the end of a constructor the interpreter of 25 has no barrier in the port for 32-bit ARM. C2 has one of
/// stores.
#[test]
fn on_an_armv7_a_final_field_can_be_seen_without_its_value_in_the_interpreter_of_a_jdk_25() {
    shape_gives_on("armv7-interpreted", 25, "PublishesFinal", &["0,0", "0,1", "0,2"]);
    shape_gives_on("armv7", 25, "PublishesFinal", &["0,1", "0,2"]);
}

/// On 25 nothing is before the taking of a monitor.
#[test]
fn on_power_a_jdk_25s_monitors_let_earlier_stores_in() {
    shape_gives_on("power", 25, "StoresIntoMonitor", &ALL_BY_ONE);
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_power() {
    mixed("Library", LIBRARY, "power", 1..3);
    mixed("Library", LIBRARY, "power-interpreted", 3..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_power() {
    mixed("Wider", WIDER, "power", 1..3);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_power() {
    mixed("Timed", TIMED, "power", 1..3);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_on_power() {
    mixed("Carried", CARRIED, "power", 1..2);
}

#[test]
fn a_jdk_25s_monitors_work_in_mixed_orders_on_power() {
    mixed_monitors_on_25("power");
}

/// HotSpot's exit chooses whom it wakes, lets the monitor go, and wakes that one by the event that a wait uses too. By
/// then it may have had the monitor and wait: it wakes, notified by nobody.
#[test]
fn a_thread_wakes_from_its_wait_by_the_exit_that_let_it_into_the_monitor() {
    let on_25 = machine_25("Exits").map(|m| World { machines: vec![m], ..World::default() });
    for w in [Some(java("Exits", Memory::plain())), on_25].into_iter().flatten() {
        let mut w = w;
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
        // It stands still before the monitor that main has.
        w.alone(A).unwrap();
        until(&mut w, MAIN, "wake who waited");
        // Woken before it has it: nothing more comes of that, and it waits for ever.
        let mut stuck = w.clone();
        stuck.must(step(MAIN)).unwrap();
        stuck.finish().unwrap();
        assert_eq!(stuck.console(0), "");
        // It has it, waits, and only then is woken.
        w.alone(A).unwrap();
        w.finish().unwrap();
        assert_eq!(w.console(0), "woke\n");
    }
}

// Each load and store at random: done now, in one of the ways there are, or put off.

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed("Library", LIBRARY, "arm", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed("Wider", WIDER, "arm", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_arm() {
    mixed("Timed", TIMED, "arm", 1..4);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed("Carried", CARRIED, "arm", 1..3);
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed_monitors_on_25("arm");
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_an_interpreters_arm() {
    mixed("Library", LIBRARY, "arm-interpreted", 1..3);
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_an_arm_without_atomics() {
    mixed("Library", LIBRARY, "arm-8.0", 1..3);
    mixed("Timed", TIMED, "arm-8.0-interpreted", 1..2);
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_an_arm_without_atomics() {
    mixed_monitors_on_25("arm-8.0");
    mixed_monitors_on_25("arm-neoverse");
}

/// Arrays by reflection, texts that aren't whole, and casts.
#[test]
fn odd_arrays_names_and_numbers_give_a_real_jvms_output() {
    let mut w = java("Odd", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Odd.expected"));
}

/// Sizes and places that no file has, names that are taken or not there, rights, a pipe with one number left.
#[test]
fn what_a_kernel_refuses_and_in_which_order_is_as_an_ordinary_user_meets_it() {
    let mut w = java("Edges", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Edges.expected"));
}

#[test]
fn a_program_is_told_which_processor_its_machine_has() {
    for (memory, name) in [("plain", "amd64"), ("x86", "amd64"), ("arm", "aarch64"), ("power", "ppc64le")] {
        let mut w = java("Processor", Memory::named(memory).unwrap());
        w.finish().unwrap();
        assert_eq!(w.console(0), format!("{name}\n"));
    }
}

/// The toy's registers are known when their loads are done too: both threads store what they load, or something else.
#[test]
fn on_arm_the_toys_threads_see_each_others_stores_early_only_if_those_need_no_load() {
    for (stores, seen) in [("1", true), ("r1", false)] {
        let program = format!("spawn r0 other\nload r1 x1\nstore x2 {stores}\nexit\nother:\nload r1 x2\nstore x1 1\n");
        let mut w = World::default();
        w.add(toy_machine("t", Memory::named("arm").unwrap(), &program));
        assert!(w.until(MAIN, "load x1").unwrap());
        assert!(w.until(A, "load x2").unwrap());
        w.must(Step::Later(0, 0, 0)).unwrap();
        let goes_on = w.step(step(MAIN)).unwrap();
        assert_eq!(goes_on, seen);
        if goes_on {
            w.must(step(A)).unwrap();
            w.must(step(A)).unwrap();
            w.must(Step::Late(0, 0, 0, 0, 0)).unwrap();
            let all = w.look("threads", 0).unwrap();
            assert_eq!(all.matches(", 1, 0, 0, 0, 0, 0, 0]").count(), 2, "{all}");
        }
    }
}

/// What Linux's inotify tells, through a `WatchService`.
#[test]
fn who_watches_a_directory_is_told_as_by_a_real_jvm() {
    let expected = include_str!("../guests/Watches.expected");
    let mut w = java("Watches", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), expected);
    let mut w = java("WatchedSteps", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/WatchedSteps.expected"));
    let Some(m) = machine_25("Watches") else { return };
    let mut w = World { machines: vec![m], ..World::default() };
    w.finish().unwrap();
    assert_eq!(w.console(0), expected);
}

/// Programs choose by them what they do.
#[test]
fn a_jvm_calls_itself_what_its_jdks_hotspot_does() {
    let mut w = from_the_start(CLASSES, "Whose", Memory::plain());
    w.machines[0].option("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED").unwrap();
    let mut w = start(w);
    w.finish().unwrap();
    let said = w.console(0);
    let lines: Vec<_> = said.lines().collect();
    let last: Vec<_> = lines[6].splitn(3, ' ').collect();
    assert_eq!(lines[0], "name: OpenJDK 64-Bit Server VM");
    assert_eq!((lines[1], lines[2]), (&*format!("vendor: {}", last[2]), &*format!("version: {}", last[1])));
    assert_eq!(last[0], last[1]);
    assert_eq!(lines[3], "info: mixed mode, sharing");
}

#[test]
fn who_watches_a_directory_is_told_the_same_in_mixed_orders() {
    mixed("Watches", include_str!("../guests/Watches.expected"), "plain", 1..3);
}

/// A machine tells of the faults that it can have: none of another system's, and none that its JDK can't do here.
#[test]
fn a_machine_lists_the_quirks_that_it_can_have() {
    let names = |m: &determino::os::Machine| m.all_quirks().into_iter().map(|q| q.0).collect::<Vec<_>>();
    let on_21 = names(&java("Hello", Memory::plain()).machines[0]);
    assert!(on_21.contains(&"c1-keeps-own-stores") && on_21.contains(&"linux-listener-end"), "{on_21:?}");
    for absent in ["platform-thread-stranded", "windows-park-until", "macos-sync"] {
        assert!(!on_21.contains(&absent), "{on_21:?}");
    }
    if let Some(m) = machine_25("Hello") {
        assert!(names(&m).contains(&"platform-thread-stranded"));
    }
}

/// From which second on the wall clock is read is a number that `Instant.now()` loads: the clock waits for it.
#[test]
fn on_arm_the_wall_clock_is_read_from_a_second_that_was_loaded_late() {
    let mut w = java("Instants", Memory::named("arm").unwrap());
    until(&mut w, MAIN, "spawn");
    w.must(step(MAIN)).unwrap();
    // The first time everything is set up.
    until(&mut w, MAIN, "Clock.offset");
    until(&mut w, MAIN, "clock(");
    until(&mut w, MAIN, "Clock.offset");
    w.must(Step::Later(0, 0, 0)).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "0\n");
}

#[test]
fn what_libraries_ask_of_class_files_and_of_the_process_is_answered_as_a_real_jvm_does() {
    const EXPECTED: &str = include_str!("../guests/Told.expected");
    let mut w = java("Told", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), EXPECTED);
    let Some(m) = machine_25("Told") else { return };
    let mut w = World { machines: vec![m], ..World::default() };
    w.finish().unwrap();
    // JDK 25 warns of what it will take away, with the place of the class, which is another here.
    let all = w.console(0);
    let without: Vec<_> = all.lines().filter(|l| !l.is_empty() && !l.starts_with("WARNING: ")).collect();
    assert_eq!(without.join("\n") + "\n", EXPECTED);
}

/// Main has made the connections of this part of `Connections` and started both threads, which haven't begun. Nothing
/// that it sent has arrived, but for the connections themselves. And the sockets: of each connection the caller's, and
/// then the other's.
fn connections(part: &str) -> (World, Vec<u32>) {
    let mut w = from_the_start(CLASSES, "Connections", Memory::plain());
    w.machines[0].arguments(&[part.into()]);
    let mut w = start(w);
    for _ in 0..2 {
        while !w.until(MAIN, "spawn").unwrap() {
            let s = w.can().unwrap()[0];
            assert!(matches!(s, Step::Arrive(..)), "{s}");
            w.must(s).unwrap();
        }
        w.must(step(MAIN)).unwrap();
    }
    let ends = w.machines[0].sockets.sockets.iter().filter(|s| s.1.peer.is_some()).map(|s| *s.0).collect();
    (w, ends)
}

/// What the two threads find if these go in this order, and then all that is left: a thread alone, or until it stands
/// before something; what this socket has sent arrives; a reset comes to it.
fn found(part: &str, order: &str) -> String {
    let (mut w, ends) = connections(part);
    for what in order.split_whitespace() {
        let thread = |n| if n == "one" { A } else { B };
        match what.split_once(':') {
            None => _ = w.alone(thread(what)).unwrap(),
            Some(("arrive", n)) => w.must(Step::Arrive(0, ends[n.parse::<usize>().unwrap()], 0)).unwrap(),
            Some(("reset", n)) => w.must(Step::Reset(0, ends[n.parse::<usize>().unwrap()])).unwrap(),
            Some(("half", t)) => {
                let Step::Thread(m, p, t) = step(thread(t)) else { unreachable!("it is a thread's") };
                w.must(Step::Shut(m, p, t)).unwrap();
            }
            Some((t, call)) => assert!(w.until(thread(t), &call.replace('_', " ")).unwrap(), "{what}"),
        }
    }
    w.finish().unwrap();
    w.console(0).trim_end().to_string()
}

#[test]
fn a_reset_tells_whoever_asks_first_and_takes_with_it_what_had_not_arrived() {
    assert_eq!(found("cut", "arrive:1 reset:0 one"), "2, Connection reset | Broken pipe");
    // The write is told, and the read finds nothing wrong: only an end.
    assert_eq!(found("cut", "arrive:1 reset:0 two"), "2, the end | Connection reset by peer");
    assert_eq!(found("cut", "two arrive:1 reset:0"), "2, Connection reset | 1");
    // The channel remembers that, and says it again.
    assert_eq!(found("cut", "reset:0 one"), "Connection reset, Connection reset | Broken pipe");
}

#[test]
fn who_closes_with_something_unread_resets_the_connection() {
    // The byte was there before the close; or it came to nobody, and nothing came back yet.
    assert_eq!(found("unread", "one arrive:0 two arrive:1 reset:0 one"), "1, 3, Connection reset | 3");
    assert_eq!(found("unread", "one arrive:0 two reset:0 one"), "1, Connection reset, Connection reset | 3");
    assert_eq!(found("unread", "two arrive:1 one"), "1, 3, the end | 3");
    // It did come back, but the end was there before: whoever reads isn't told.
    assert_eq!(found("unread", "two arrive:1 one:read_{ arrive:0 reset:0 one"), "1, 3, the end | 3");
}

#[test]
fn what_was_sent_later_on_another_connection_can_be_there_first() {
    assert_eq!(found("overtaken", "one arrive:3 two"), "1, 0 | 1, 1");
    assert_eq!(found("overtaken", "one arrive:1 two"), "0, 1 | 1, 1");
}

#[test]
fn a_write_to_a_closed_end_goes_well_until_the_reset_is_back() {
    assert_eq!(found("late", ""), "1 | \nBroken pipe |");
}

#[test]
fn a_connection_that_nobody_accepted_is_reset_with_its_listener() {
    assert_eq!(found("queued", "one arrive:0 two reset:0 one"), "1, Connection reset |");
    assert_eq!(found("queued", "two reset:0 one"), "Connection reset by peer, the end |");
}

/// Seen on a real Linux 6.18: 2 of 200,000 times by a C program, and once in 10,000 with a JDK 25.
#[test]
fn a_connection_made_in_the_middle_of_its_listeners_close_can_end_as_if_it_had_been_served() {
    assert_eq!(found("queued", "two:close_{ half:two arrive:0 arrive:1 one two"), "1, the end |");
    // It was made before the close began.
    let (mut w, ends) = connections("queued");
    w.must(Step::Arrive(0, ends[0], 0)).unwrap();
    assert!(w.until(B, "close {").unwrap());
    let Step::Thread(m, p, t) = step(B) else { unreachable!("it is a thread's") };
    let mut other = w.clone();
    other.machines[0].quirk("linux-listener-end", false).unwrap();
    assert!(!other.step(Step::Shut(m, p, t)).unwrap());
    w.must(Step::Shut(m, p, t)).unwrap();
    assert!(!w.step(Step::Shut(m, p, t)).unwrap());
    assert!(w.machines[0].sockets.sockets[&ends[1]].way.is_empty());
}

#[test]
fn a_read_that_sleeps_keeps_its_socket_open_while_another_thread_closes_it() {
    let (mut w, ends) = connections("asleep");
    w.alone(A).unwrap();
    until(&mut w, B, "signal");
    // The number leads elsewhere already, but the other end hears of no end.
    assert!(w.machines[0].sockets.sockets[&ends[1]].way.is_empty());
    until(&mut w, B, "write fd");
    assert!(w.machines[0].sockets.sockets[&ends[1]].way.is_empty());
    // So a byte that comes now still goes to the reader, though it has been signalled.
    assert_eq!(found("asleep", "one two arrive:0 one"), "1 | 1, the end");
    assert_eq!(found("asleep", "one two:write_fd one"), "AsynchronousCloseException | 1, the end");
}

#[test]
fn a_reset_ends_a_long_write_with_what_it_had_written() {
    // As much as the kernel holds, while nothing arrives.
    assert_eq!(found("long", "one two reset:0 one"), "3781280 |");
    assert_eq!(found("long", "two reset:0 one"), "Connection reset by peer |");
}

#[test]
fn javas_sockets_give_a_real_jvms_output() {
    let mut w = java("Sockets", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Sockets.expected"));
    on_25("Sockets", include_str!("../guests/on25/Sockets.expected"));
}

/// The expected lines are a real JVM's, of 21 and of 25, in tenths of a second.
#[test]
fn a_bean_tells_how_long_threads_were_blocked_and_waited_since_that_was_switched_on() {
    let mut w = java("Contended", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Contended.expected"));
    on_25("Contended", include_str!("../guests/Contended.expected"));
}

/// The expected lines are a real JVM's on Linux 6.18; on macOS and Windows see `mac.rs` and `windows.rs`.
#[test]
fn a_read_ends_before_an_urgent_byte() {
    let mut w = java("Urgent", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Urgent.expected"));
}

/// The expected lines are a real JVM's on Linux 6.18: tenths of a second.
#[test]
fn a_close_with_a_linger_time_waits_until_all_has_arrived_or_the_time_is_over() {
    let mut w = java("Lingers", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Lingers.expected"));
}

/// A machine with IPv6, where [`java`] has none.
fn java_with_ipv6(main: &str) -> World {
    let mut w = from_the_start(CLASSES, main, Memory::plain());
    w.machines[0].has_ipv6();
    start(w)
}

/// Each expected line is one that a real JVM printed on Ubuntu 24.04; on macOS and Windows see `mac.rs` and `windows.rs`.
#[test]
fn with_ipv6_who_hears_whom_and_what_is_said_if_not_is_as_on_a_real_linux() {
    let mut w = java_with_ipv6("BothKinds");
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/BothKinds.expected"));
}

#[test]
fn what_stands_upon_sockets_works_over_ipv6() {
    let mut w = java_with_ipv6("OverSix");
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/OverSix.expected"));
}

/// As on a real JVM: only its own reads end, and the other can go on writing.
#[test]
fn bytes_after_shutdown_input_are_thrown_away() {
    let mut w = java("ShutInput", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/ShutInput.expected"));
}

/// The kernel's own numbers among them are from Linux 6.18; on macOS see `mac.rs`.
#[test]
fn how_much_fits_into_sockets_and_who_may_bind_where_is_as_on_a_real_linux() {
    let mut w = java("Rooms", Memory::plain());
    w.finish().unwrap();
    // A connection's room differs with the length of the writes there, and here it doesn't.
    let expected = include_str!("../guests/Rooms.expected").replace("room: 4242592", "room: 3909280");
    assert_eq!(w.console(0), expected);
}

/// Those of datagrams and of sockets with a path are a real Linux 6.18's to the byte.
#[test]
fn how_much_is_kept_for_a_reader_follows_the_room_that_was_asked_for() {
    let mut w = java("Smaller", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Smaller.expected"));
}

#[test]
fn room_that_is_asked_for_and_paths_of_sockets_have_the_limits_of_a_real_linux() {
    let mut w = java("Limited", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Limited.expected"));
}

#[test]
fn names_that_differ_in_case_or_accents_are_two_files_and_a_copy_takes_its_attributes_along() {
    let mut w = java("Names", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Names.expected"));
}

#[test]
fn the_jdks_http_server_its_clients_and_channels_that_call_back_give_a_real_jvms_output() {
    let mut w = java("Web", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Web.expected"));
    on_25("Web", include_str!("../guests/Web.expected"));
}

#[test]
fn channels_that_begin_and_tell_later_give_a_real_jvms_output() {
    let mut w = java("Begun", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Begun.expected"));
    on_25("Begun", include_str!("../guests/Begun.expected"));
}

/// What two machines print, `m0` that serves and `m1` that asks, if this is done and then what is left. Of each
/// machine `serves` or `asks` goes until it waits.
fn machines(part: &str, order: &str) -> (String, String) {
    let mut w = from_the_start(CLASSES, "Machines", Memory::plain());
    let second = World { machines: w.machines.clone(), ..World::default() }.machines.remove(0);
    w.add(determino::os::Machine { name: "m1".into(), ..second });
    w.machines.iter_mut().for_each(|m| m.arguments(&[part.into()]));
    w.network.lossy = true;
    let mut w = start(w);
    for what in order.split(", ") {
        match what {
            "serves" => _ = w.alone(MAIN).unwrap(),
            "asks" => _ = w.alone((1, 0, 0)).unwrap(),
            step => w.must(step.parse().unwrap()).unwrap_or_else(|e| panic!("{step}: {e}")),
        }
    }
    // Not to the end: a server that nobody reaches waits for ever.
    w.goes_on(1_000_000).unwrap();
    (w.console(0).trim_end().to_string(), w.console(1).trim_end().to_string())
}

#[test]
fn a_machine_finds_another_by_name_and_is_refused_if_nothing_listens() {
    let both = |a: &str, b: &str| (a.to_string(), b.to_string());
    let heard = both("m0/10.0.0.1 heard 1 from m1", "answer 2");
    assert_eq!(machines("stream", "serves, asks"), heard);
    // Its request is there before the other listens. The server that comes after waits for ever.
    assert_eq!(machines("stream", "asks, arrive 1/2/0, asks"), both("", "ConnectException: Connection refused"));
    // Cut off, the kernel asks again until it gives up; a cut that heals before that isn't noticed.
    assert_eq!(machines("stream", "serves, cut 1/0, asks, mend 1/0"), heard);
    let late = both("", "ConnectException: Connection timed out");
    assert_eq!(machines("stream", "serves, cut 1/0, asks, tick 1/131000000000, asks"), late);
}

#[test]
fn datagrams_are_lost_come_twice_and_in_another_order() {
    let served = |order: &str| {
        let (served, asked) = machines("datagram", order);
        assert_eq!(asked, "");
        served
            .replace(" from m1", "")
            .replace("SocketTimeoutException: Receive timed out", "no more")
            .replace('\n', ", ")
    };
    assert_eq!(served("serves, asks, deliver 1, deliver 2"), "got 1, got 2, no more");
    assert_eq!(served("serves, asks, deliver 2, deliver 1"), "got 2, got 1, no more");
    assert_eq!(served("serves, asks, lose 1"), "got 2, no more");
    assert_eq!(served("serves, asks, twice 1, deliver 2, deliver 1"), "got 1, got 2, got 1, no more");
}

#[test]
fn a_machine_that_lost_its_power_answers_an_old_connection_with_a_reset() {
    // The one that asks has its connection, and has sent its byte into the dark.
    let order = "serves, asks, arrive 1/2/0, arrive 1/2/0, power 0, asks, serves, asks";
    assert_eq!(machines("stream", order).1, "SocketException: Connection reset");
}

/// The expected lines are a real JVM's, of 21 and of 25, started with `-Djfr.unsupported.vm=true`: what the JDK does itself
/// on a JVM that was built without the recorder.
#[test]
fn who_uses_the_flight_recorder_is_told_that_there_is_none() {
    let mut w = java("Recorder", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Recorder.expected"));
    on_25("Recorder", include_str!("../guests/Recorder.expected"));
}

/// Of `Arenas`: the first thread alone until it comes to this method, then the second for as long as it can, and then
/// all that is left. Before the first the two threads are started; the names of the methods are those of both JDKs.
fn arenas(mut w: World, method: &str) -> String {
    use determino::script::{Ended, Point, Run};
    for _ in 0..2 {
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
    }
    if !method.is_empty() {
        let points = vec![(vec![A], Point::Method(method.into()))];
        let (ended, _) = w.run(&Run { only: vec![A], points, ..Run::default() }).unwrap();
        assert!(matches!(ended, Ended::At(..)), "{ended:?}");
    }
    w.alone(B).unwrap();
    w.finish().unwrap();
    w.console(0).trim_end().to_string()
}

#[test]
fn who_closes_an_arena_meets_a_thread_that_reads_its_memory() {
    // It has seen that the arena is open, and hasn't read yet.
    let inside = "Unsafe.getIntUnaligned";
    let w = java("Arenas", Memory::plain());
    // 21 refuses to close it, and the reader may go on.
    assert_eq!(arenas(w.clone(), inside), "read 1 | Session is acquired by 1 clients");
    assert_eq!(arenas(w, ""), "Already closed | closed");
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/on25/classes");
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return };
    let mut w = World::default();
    w.add(java_machine_on(jdk, "m25", Memory::plain(), &classes, None, "Arenas").unwrap());
    let w = start(w);
    // 25 closes it, and throws in the reader, which doesn't read any more.
    assert_eq!(arenas(w.clone(), inside), "Already closed | closed");
    assert_eq!(arenas(w, ""), "Already closed | closed");
}

#[test]
fn a_program_is_told_how_much_memory_it_uses_with_a_limit_and_without() {
    for heap in [0, 64 << 20] {
        let mut w = from_the_start(CLASSES, "Beans", Memory::plain());
        w.machines[0].limits(0, heap);
        let mut w = start(w);
        w.finish().unwrap();
        assert_eq!(w.console(0), "true\n".repeat(15), "{heap}");
    }
}

/// What each thread waits for and has, and those who wait in a circle, with those of the real JVM's oddities that show.
#[test]
fn what_threads_wait_for_and_hold_is_told_as_by_a_real_jvm() {
    let mut w = java("Dumps", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Dumps.expected"));
    on_25("Dumps", include_str!("../guests/Dumps.expected"));
}

#[test]
fn a_mapped_file_gives_a_real_jvms_output() {
    let mut w = java("Mapped", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Mapped.expected"));
}

/// What a real JVM printed on an ext4 with four free pages, mounted with `data=journal`: see `disk/room.rs`.
#[test]
fn a_disk_with_room_for_four_pages_gives_a_real_jvms_output() {
    let mut w = from_the_start(CLASSES, "Full", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].arguments(&["/tmp".into()]);
    let mut w = start(w);
    w.must(Step::Room(0, 4)).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Full.expected"));
}

/// What a real JVM printed, and what was left, on an ext4 whose drive refused each page that begins with "BAD!".
#[test]
fn a_drive_that_refuses_a_page_is_told_of_once_and_a_new_page_stays_lost_though_written_again() {
    let mut w = from_the_start(CLASSES, "Drives", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].arguments(&["/tmp".into()]);
    let mut w = start(w);
    use determino::disk::Place;
    let file = |w: &World, name: &str| w.machines[0].disk.find(&format!("/tmp/{name}"));
    let page = |w: &mut World, name: &str, p: u32| {
        let Ok(Place::Node(n)) = file(w, name) else { panic!("{name}") };
        w.must(Step::Refuse(0, n, p)).unwrap();
    };
    until(&mut w, MAIN, "\"BAD!");
    page(&mut w, "a", 0);
    until(&mut w, MAIN, "c, opened later: forced");
    page(&mut w, "a", 1);
    until(&mut w, MAIN, "the same page");
    until(&mut w, MAIN, "\"BAD!");
    page(&mut w, "d", 0);
    until(&mut w, MAIN, "and one more");
    until(&mut w, MAIN, "\"BAD!");
    page(&mut w, "f", 0);
    until(&mut w, MAIN, "syncmapped");
    page(&mut w, "m", 0);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Drives.expected"));
    w.must(Step::Power(0)).unwrap();
    let left = |name: &str| {
        let place = file(&w, name).unwrap();
        let all = w.machines[0].disk.bytes(&place).unwrap();
        (all.len(), all.chunks(4096).map(|p| String::from_utf8_lossy(&p[..4]).into_owned()).collect::<Vec<_>>())
    };
    assert_eq!(left("a"), (4100, vec!["good".to_string(), "\0\0\0\0".to_string()]));
    assert_eq!(left("d"), (8192, vec!["good".to_string(), "fine".to_string()]));
    assert_eq!(left("f"), (4, vec!["\0\0\0\0".to_string()]));
    assert_eq!(left("m"), (4096, vec!["good".to_string()]));
}

#[test]
fn several_buffers_in_one_call_give_a_real_jvms_output() {
    let mut w = java("Several", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Several.expected"));
    on_25("Several", include_str!("../guests/Several.expected"));
}

#[test]
fn symbolic_links_are_followed_or_not_as_on_a_real_machine() {
    let mut w = from_the_start(CLASSES, "Links", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].arguments(&["/tmp".into()]);
    let mut w = start(w);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Links.expected"));
}

/// As a real JVM does that is told so, by `-Djdk.internal.foreign.CABI=UNSUPPORTED`.
#[test]
fn native_code_by_java_lang_foreign_is_refused_as_where_the_jdk_has_no_linker() {
    let said = "java.lang.UnsupportedOperationException: Platform does not support native linker\n";
    let mut w = java("Linkless", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), said);
    on_25("Linkless", said);
}

fn pages(memory: Memory, what: &str) -> World {
    let mut w = from_the_start(CLASSES, "Pages", memory);
    w.machines[0].arguments(&[what.into()]);
    let mut w = start(w);
    w.machines[0].disk.put("/data/pages", vec![0; 8192]).unwrap();
    w
}

fn byte(w: &World, at: usize) -> u8 {
    let d = &w.machines[0].disk;
    d.bytes(&d.find("/data/pages").unwrap()).unwrap()[at]
}

#[test]
fn a_store_to_a_mapped_file_is_in_the_file_once_it_has_left_the_buffer_and_safe_once_it_is_forced() {
    let goes = |w: &mut World| _ = w.step(step(MAIN)).unwrap() || w.step(Step::Drain(0, 0, 0)).unwrap();
    let mut w = pages(Memory::x86(), "force");
    w.machines[0].disk.with_ext4(4096);
    while w.machines[0].processes[0].memory.waiting(0).iter().all(|s| s.at < determino::os::mapped::FILES) {
        goes(&mut w);
    }
    assert_eq!(byte(&w, 0), 0);
    while !w.machines[0].processes[0].memory.waiting(0).is_empty() {
        w.must(Step::Drain(0, 0, 0)).unwrap();
    }
    assert_eq!(byte(&w, 0), 1);
    while w.console(0).is_empty() {
        goes(&mut w);
    }
    assert_eq!((w.console(0).as_str(), byte(&w, 4096)), ("forced\n", 1));
    // The kernel would have written the other page some day, too.
    w.machines[0].disk.power();
    assert_eq!((byte(&w, 0), byte(&w, 4096)), (1, 0));
}

#[test]
fn two_processes_meet_in_a_file_that_both_have_mapped() {
    let mut w = pages(Memory::plain(), "meet");
    let (memory, program) = w.machines[0].starts[0].clone();
    w.machines[0].start(memory, program);
    w.finish().unwrap();
    assert_eq!(w.console(0), "both are here\n".repeat(2));
}

/// The same program twice on a machine, with these arguments.
fn twice(mut w: World, arguments: [&[&str]; 2]) -> World {
    let (memory, program) = w.machines[0].starts[0].clone();
    w.machines[0].start(memory, program);
    for (p, a) in w.machines[0].processes.iter_mut().zip(arguments) {
        let determino::os::Program::Jvm(j) = &mut p.program else { unreachable!("Java's") };
        j.arguments = a.iter().map(|a| a.to_string()).collect();
    }
    w
}

#[test]
fn one_process_locks_a_part_of_a_file_and_another_asks_and_waits_for_it() {
    let mut w = twice(from_the_start(CLASSES, "Ranges", Memory::plain()), [&["holds"], &["asks"]]);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Ranges.expected"));
    assert!(w.machines[0].file_locks.held.is_empty());
}

#[test]
fn of_two_processes_that_would_wait_for_each_others_locks_the_second_is_told() {
    let mut w = twice(from_the_start(CLASSES, "Ranges", Memory::plain()), [&["circle", "0"], &["circle", "1"]]);
    w.finish().unwrap();
    assert_eq!(w.console(0), "java.io.IOException: Resource deadlock avoided\nhas both\n");
}

#[test]
fn who_reads_past_the_end_of_a_mapped_file_that_was_cut_gets_an_internal_error() {
    let mut w = pages(Memory::plain(), "cut");
    w.finish().unwrap();
    let all = w.console(0);
    let said =
        "in its last page 0\nException in thread \"main\" java.lang.InternalError: a fault occurred in an unsafe \
                memory access operation\n";
    assert!(all.starts_with(said), "{all}");
}

#[test]
fn a_constant_with_half_of_a_character_gives_a_real_jvms_output() {
    let mut w = java("Pairs", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Pairs.expected"));
}

#[test]
fn time_goes_by_on_every_machine_though_one_never_rests() {
    let mut w = from_the_start(CLASSES, "Naps", Memory::plain());
    let mut other = w.machines[0].clone();
    other.name = "m1".into();
    w.add(other);
    w.machines[0].arguments(&["-1".into()]);
    w.machines[1].arguments(&["5".into()]);
    let mut w = start(w);
    w.goes_on(300_000).unwrap();
    assert_eq!((w.console(0).as_str(), w.console(1).as_str()), ("", "awake\n"));
}

#[test]
fn sockets_that_nobody_uses_dont_slow_the_steps_down() {
    let works = |sockets: &str| {
        let mut w = from_the_start(CLASSES, "Idle", Memory::plain());
        w.machines[0].arguments(&[sockets.into()]);
        let mut w = start(w);
        while !w.console(0).starts_with("open\n") {
            w.goes_on(1000).unwrap();
        }
        let began = std::time::Instant::now();
        w.goes_on(500_000).unwrap();
        assert_eq!(w.console(0), "open\n");
        began.elapsed()
    };
    // Looked through after every step they made it slower by a hundred times.
    let (few, many) = (works("1"), works("500"));
    assert!(many < few * 10, "{few:?} and {many:?}");
}

/// The program Midway up to where its two threads stand before what they do with the file, on pages of eight bytes.
fn midway(part: &str) -> World {
    let mut w = from_the_start(CLASSES, "Midway", Memory::plain());
    w.machines[0].disk.with_ext4(8);
    w.machines[0].arguments(&[part.into()]);
    let mut w = start(w);
    // The first is a cleaner of the JDK's.
    for _ in 0..3 {
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
    }
    w
}

const ONE: Who = (0, 0, 2);
const TWO: Who = (0, 0, 3);

/// So many bytes of the read or write that it stands before.
fn half(who: Who, n: u32) -> Step {
    Step::Partly(who.0, who.1, who.2, n)
}

fn to_the_end(mut w: World) -> String {
    w.finish().unwrap();
    w.console(0).trim_end().to_string()
}

/// Seen on a real Linux 6.18 with files on ext4 and in memory: one read in three or so beside a thread that writes the
/// same 4096 bytes again and again.
#[test]
fn a_read_beside_a_write_can_have_some_of_it() {
    let mut w = midway("over");
    until(&mut w, ONE, "write fd");
    until(&mut w, TWO, "read {");
    let mut new_first = w.clone();
    new_first.must(half(ONE, 5)).unwrap();
    new_first.alone(TWO).unwrap();
    assert_eq!(to_the_end(new_first), "wrote 12 | bbbbbaaaaaaa | bbbbbbbbbbbb");
    let mut old_first = w.clone();
    old_first.must(half(TWO, 5)).unwrap();
    old_first.alone(ONE).unwrap();
    assert_eq!(to_the_end(old_first), "wrote 12 | aaaaabbbbbbb | bbbbbbbbbbbb");
    // The one overtakes the other and is overtaken.
    for (who, n) in [(TWO, 2), (ONE, 4), (TWO, 4), (ONE, 4), (TWO, 1), (ONE, 1)] {
        w.must(half(who, n)).unwrap();
    }
    let look = w.look("disk", 0).unwrap();
    assert!(look.contains("has written 9 of 12 bytes") && look.contains("has read 7 of 12 bytes"), "{look}");
    // Neither can be all of it, or nothing.
    assert!(!w.step(half(ONE, 3)).unwrap() && !w.step(half(ONE, 0)).unwrap());
    w.alone(TWO).unwrap();
    assert_eq!(to_the_end(w), "wrote 12 | aabbaabbbaaa | bbbbbbbbbbbb");
}

/// As measured there: beside a thread that appends 100 or 10,000 bytes at a time, a third of all sizes that weren't a
/// whole number of these were at the end of a page, and none was elsewhere.
#[test]
fn a_file_that_a_write_makes_longer_ends_with_a_page_meanwhile() {
    let mut w = midway("grows");
    until(&mut w, ONE, "write fd");
    assert!(!w.step(half(ONE, 5)).unwrap());
    w.must(half(ONE, 8)).unwrap();
    until(&mut w, TWO, "read {");
    w.must(half(ONE, 8)).unwrap();
    w.alone(TWO).unwrap();
    assert_eq!(to_the_end(w), "wrote 20 | 8 bbbbbbbbbbbbbbbb | bbbbbbbbbbbbbbbbbbbb");
}

#[test]
fn two_writes_are_never_mixed_and_nobody_changes_the_file_meanwhile() {
    for (part, second, end) in [
        ("both", "write fd", "wrote 12 | wrote 12 | cccccccccccc"),
        ("deleted", "remove {", "wrote 12 | deleted | bbbbbbbbbbbb"),
    ] {
        let mut w = midway(part);
        until(&mut w, ONE, "write fd");
        until(&mut w, TWO, second);
        w.must(half(ONE, 8)).unwrap();
        assert!(!w.can().unwrap().contains(&step(TWO)) && !w.step(half(TWO, 1)).unwrap(), "{part}");
        w.alone(ONE).unwrap();
        assert_eq!(to_the_end(w), end);
    }
}

#[test]
fn who_reads_on_in_an_open_file_waits_for_another_that_does() {
    let mut w = midway("shared");
    until(&mut w, ONE, "read {");
    until(&mut w, TWO, "read {");
    w.must(half(ONE, 2)).unwrap();
    assert!(!w.can().unwrap().contains(&step(TWO)));
    assert_eq!(to_the_end(w), "aaaa | aaaa | aaaaaaaaaaaa");
}

#[test]
fn a_page_that_is_half_written_doesnt_go_to_the_drive() {
    let mut w = midway("safe");
    until(&mut w, ONE, "write fd");
    until(&mut w, TWO, "sync {");
    let sends = |w: &World| w.can().unwrap().into_iter().any(|s| matches!(s, Step::Disk(..)));
    let mut all = w.clone();
    all.must(half(ONE, 8)).unwrap();
    assert!(all.can().unwrap().contains(&step(TWO)));
    while let Some(s) = w.can().unwrap().into_iter().find(|s| matches!(s, Step::Disk(..))) {
        w.must(s).unwrap();
    }
    w.must(half(ONE, 5)).unwrap();
    assert!(!w.can().unwrap().contains(&step(TWO)) && !sends(&w));
    w.must(half(ONE, 3)).unwrap();
    assert!(w.can().unwrap().contains(&step(TWO)) && sends(&w));
    assert_eq!(to_the_end(w), "wrote 12 | safe | bbbbbbbbbbbb");
}

#[test]
fn a_program_that_ends_leaves_a_write_half_done() {
    let mut w = midway("exits");
    until(&mut w, ONE, "write fd");
    w.must(half(ONE, 5)).unwrap();
    w.alone(TWO).unwrap();
    let file = w.machines[0].disk.find("/shared.txt").unwrap();
    assert_eq!(w.machines[0].disk.bytes(&file).unwrap(), b"bbbbbaaaaaaa");
    assert_eq!(w.machines[0].processes[0].ended, Some(3));
    assert!(w.machines[0].open.is_empty());
}

/// What a real JVM printed on ext4, for a user who isn't root.
#[test]
fn what_is_kept_beside_a_file_gives_a_real_jvms_output() {
    let mut w = from_the_start(CLASSES, "UserAttributes", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].arguments(&["/tmp".into()]);
    let mut w = start(w);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/UserAttributes.expected"));
}

/// Time goes by for the thread that takes a step, and what is allocated is the maker's.
#[test]
fn how_long_threads_ran_and_what_they_made_is_told_as_by_a_real_jvm() {
    let run = |mut w: World| {
        w.machines[0].counter.pace = 2;
        w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Spent.expected"));
        w
    };
    let w = run(java("Spent", Memory::plain()));
    let threads = &w.machines[0].processes[0].threads;
    let cycles: u64 = threads.iter().map(|t| t.cycles).sum();
    assert!(cycles <= w.machines[0].counter.cycles - 1_000_000_000, "no more than went by");
    let other = threads.iter().filter(|t| t.made >= 1 << 20).count();
    assert_eq!(other, 1);
    if let Some(m) = machine_25("Spent") {
        let mut w = World::default();
        w.add(m);
        run(w);
    }
}

#[test]
fn what_a_process_is_told_of_itself_is_what_a_real_one_is() {
    let arguments = ["one", "two 2", ""].map(String::from);
    let expected = include_str!("../guests/Itself.expected");
    let mut w = from_the_start(CLASSES, "Itself", Memory::plain());
    w.machines[0].arguments(&arguments);
    let mut w = start(w);
    w.finish().unwrap();
    assert_eq!(w.console(0), expected);
    if let Some(mut m) = new_25(Memory::plain(), "Itself") {
        m.arguments(&arguments);
        let mut w = World::default();
        w.add(m);
        let mut w = start(w);
        w.finish().unwrap();
        assert_eq!(w.console(0), expected);
    }
}

/// The power fails while the drive writes the second page over the first.
#[test]
fn a_page_that_is_written_in_place_can_be_half_old_and_half_new_after_a_power_cut() {
    let mut w = from_the_start(CLASSES, "Header", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    let mut w = start(w);
    assert!(w.until(MAIN, "sync {").unwrap());
    w.must(step(MAIN)).unwrap();
    assert!(w.until(MAIN, "sync {").unwrap());
    let Ok(determino::disk::Place::Node(file)) = w.machines[0].disk.find("/header") else { panic!() };
    let tears = |from, to| format!("tear 0/{file}/0/{from}/{to}").parse::<Step>().unwrap();
    assert!(w.describe(tears(0, 512)).ends_with("the drive has written a part of /header"));
    assert!(!w.step(tears(0, 100)).unwrap(), "no whole sector");
    for (from, to, found) in [(0, 512, "found 2 and 1"), (512, 4096, "found 1 and 2")] {
        let mut w = w.clone();
        w.must(tears(from, to)).unwrap();
        w.must(Step::Power(0)).unwrap();
        w.finish().unwrap();
        assert_eq!(w.console(0).lines().last(), Some(found));
    }
}

/// Memberships, who hears what, and what is refused. Held against JDK 21 and 25 on Linux without IPv6.
#[test]
fn datagrams_to_groups_come_to_who_joined_as_with_a_real_jvm() {
    let mut w = java("Rally", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Rally.expected"));
    on_25("Rally", include_str!("../guests/Rally.expected"));
}

/// Each member's copy travels by itself, and the sender hears its own unless it has turned that off.
#[test]
fn a_datagram_to_a_group_comes_to_each_machine_at_its_own_time_or_never() {
    let mut w = World::default();
    for name in ["ann", "quiet", "cas"] {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
        let mut m = java_machine(name, Memory::plain(), &classes, "Rally").unwrap();
        m.arguments(&[name.to_string()]);
        w.add(m);
    }
    let mut w = start(w);
    let on = |m: u32| (m, 0, 0);
    // All are in the group before anybody speaks.
    for m in 0..3 {
        while !matches!(w.stands(on(m)).unwrap(), Some(Request::Net { call: NetCall::Send { .. }, .. })) {
            w.must(step(on(m))).unwrap();
        }
    }
    w.must(step(on(1))).unwrap();
    w.must(step(on(0))).unwrap();
    let to = |w: &World| w.network.travelling.iter().map(|p| (p.from, p.to)).collect::<Vec<_>>();
    assert_eq!(to(&w), [(1, 0), (1, 2), (0, 0), (0, 1), (0, 2)]);
    w.network.lossy = true;
    let number =
        |w: &World, from, to| w.network.travelling.iter().find(|p| (p.from, p.to) == (from, to)).unwrap().number;
    w.must(Step::Lose(number(&w, 1, 2))).unwrap();
    for (from, to) in [(0, 0), (1, 0), (0, 1), (0, 2)] {
        w.must(Step::Deliver(number(&w, from, to))).unwrap();
    }
    for m in 0..3 {
        w.alone(on(m)).unwrap();
    }
    let address = |m: usize| std::net::Ipv4Addr::from(w.machines[m].sockets.ip).to_string();
    let says =
        |all: &[(&str, usize)]| all.iter().map(|(n, m)| format!("{n} from {}\n", address(*m))).collect::<String>();
    assert_eq!(w.console(0), says(&[("ann", 0), ("quiet", 1)]));
    assert_eq!(w.console(1), says(&[("ann", 0)]));
    assert_eq!(w.console(2), says(&[("ann", 0)]));
}

#[test]
fn a_machine_is_reachable_unless_the_network_to_it_or_from_it_is_cut() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
    let mut w = World::default();
    for name in ["m0", "m1", "m2"] {
        let mut m = java_machine(name, Memory::plain(), &classes, "Reaches").unwrap();
        m.arguments(&["m1", "m2", "10.9.9.9"].map(String::from));
        w.add(m);
    }
    let mut w = start(w);
    w.must("cut 2/0".parse().unwrap()).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "itself: true\nm1: true\nm2: false\n10.9.9.9: false\n");
}

/// A program asks so whether its library is there, as Netty does.
#[test]
fn a_native_method_that_no_library_has_ends_as_in_a_real_jvm() {
    let mut w = java("Natives", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Natives.expected"));
    on_25("Natives", include_str!("../guests/Natives.expected"));
}

/// Which classes are loaded for it, and what a wrong or a missing one leads to.
#[test]
fn a_class_is_verified_before_its_first_use_as_a_real_jvm_does_it() {
    let mut w = java("Verifies", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Verifies.expected"));
    on_25("Verifies", include_str!("../guests/Verifies.expected"));
}

/// `-XX:-BytecodeVerificationRemote`: a class is loaded only when an instruction needs it.
#[test]
fn an_option_switches_verification_off() {
    let mut w = from_the_start(CLASSES, "Verifies", Memory::plain());
    w.machines[0].option("-XX:-BytecodeVerificationRemote").unwrap();
    let mut w = start(w);
    w.finish().unwrap();
    let said = w.console(0);
    assert!(said.starts_with("Shapes is right, asked for [Shapes, -, -, Base, Left, Unused]\n"), "{said}");
}

/// Libraries ask so for classes that needn't be there. The expected lines are a real JVM's.
#[test]
fn null_is_of_every_type_and_no_class_is_looked_for() {
    for memory in ["plain", "arm"] {
        let mut w = java("OfGone", Memory::named(memory).unwrap());
        w.finish().unwrap();
        assert_eq!(w.console(0), include_str!("../guests/OfGone.expected"), "{memory}");
    }
}

/// `javac --release` reads one, whoever trusts a certificate another, and Eclipse's compiler the third.
#[test]
fn the_jdks_other_files_are_there_as_well() {
    let names = ["release", "lib/ct.sym", "lib/security/cacerts", "lib/jrt-fs.jar"];
    let mut w = from_the_start(CLASSES, "OwnFiles", Memory::plain());
    w.machines[0].arguments(&names.map(String::from));
    let jdk = Image::of_this_computer().unwrap();
    let size = |n: &str| std::fs::metadata(jdk.home().join(n)).map_or(-1, |m| m.len() as i64);
    let mut w = start(w);
    w.finish().unwrap();
    let expected: String = names.iter().map(|n| format!("{n}: {}\n", size(n))).collect();
    assert_eq!(w.console(0), expected);
}

/// By the class where it stands, not by the one whose method it calls. Byte Buddy defines classes as the guest does.
#[test]
fn a_lambda_is_of_the_class_that_makes_it() {
    let mut w = from_the_start(CLASSES, "StandsIn", Memory::plain());
    w.machines[0].option("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED").unwrap();
    let mut w = start(w);
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/StandsIn.expected"));
}

/// Written and read again; the JDK does that in Java.
#[test]
fn an_image_that_nothing_is_drawn_on_is_as_on_a_real_jvm() {
    let mut w = java("Images", Memory::plain());
    w.finish().unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Images.expected"));
}
