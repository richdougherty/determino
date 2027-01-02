//! Machines of 32 bits. Most run this computer's JDK, one for 64 bits, told that its processor has 32: its classes are
//! the same but for a few. Those that need a real JDK for 32-bit x86 look for it where `JDK21_32` says.

use determino::drive::{java_machine, java_machine_on, started};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::BTreeSet;
use std::path::Path;

const BOTH: [&str; 4] = ["0", "ffffffff", "ffffffff00000000", "ffffffffffffffff"];
const ONE: [&str; 2] = ["0", "ffffffffffffffff"];

fn world(memory: &str, main: &str, give: &[&str]) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::named(memory).unwrap(), &classes, main).unwrap();
    m.set_32_bits().unwrap();
    m.set_arguments(&give.iter().map(|g| g.to_string()).collect::<Vec<_>>());
    World { machines: vec![started(m).unwrap()], ..World::default() }
}

/// Whether it stands before an access of what the two threads share.
fn at_shared(w: &World, t: u32) -> bool {
    let shown = w.describe(Step::Thread(0, 0, t));
    let at = shown.split(" load ").nth(1).or(shown.split(" store ").nth(1)).unwrap_or("");
    let shared = ["TwoWords.all", "TwoWords.whole", "TwoWords.low", "TwoWords.high", "TwoWords.number", "long[]"];
    shared.iter().any(|s| at.starts_with(s)) || at.starts_with("TwoWords") && at.contains("field")
}

/// The thread alone until it stands before such a one, or is past the last, or can't go on.
fn to_shared(w: &mut World, t: u32) {
    let is_past = |w: &World| w.describe(Step::Thread(0, 0, t)).contains("store TwoWords.past");
    while !at_shared(w, t) && !is_past(w) && w.step(Step::Thread(0, 0, t)).unwrap() {}
}

/// Both threads are there, and what the first itself stores and loads is long done.
fn two_words(memory: &str, how: &str) -> World {
    let mut w = world(memory, "TwoWords", &[how]);
    while w.machines[0].processes[0].threads.ever() < 3 {
        if !w.step(Step::Thread(0, 0, 0)).unwrap() {
            w.must_step(Step::Drain(0, 0, 0)).unwrap();
        }
    }
    w.must_step(Step::Settle(0)).unwrap();
    [1, 2].into_iter().for_each(|t| to_shared(&mut w, t));
    w
}

/// All that the program can print, whatever the two threads do between their first and last access, and the processor
/// with their stores. But no load is put off (the first thread only stores): that is for the tests below, as it makes for very many ways.
fn prints(memory: &str, how: &str) -> BTreeSet<String> {
    let (mut left, mut out, mut seen) = (vec![two_words(memory, how)], BTreeSet::new(), 0);
    while let Some(mut w) = left.pop() {
        seen += 1;
        assert!(seen < 20_000, "{memory} {how} goes on");
        [1, 2].into_iter().for_each(|t| to_shared(&mut w, t));
        let next = w.can().unwrap().into_iter().filter(|s| match *s {
            Step::Thread(.., t) | Step::Older(.., t, _) | Step::High(.., t) => t > 0 && at_shared(&w, t),
            Step::Later(.., t) => t == 1 && at_shared(&w, t),
            Step::Drain(..) | Step::Late(..) | Step::Reach(..) => true,
            _ => false,
        });
        let next: Vec<Step> = next.collect();
        if next.is_empty() {
            w.run_cooperative(u64::MAX).unwrap();
            out.insert(w.console(0).trim().to_string());
        }
        for s in next {
            let mut w = w.clone();
            w.must_step(s).unwrap();
            left.push(w);
        }
    }
    out
}

fn all(these: &[&str]) -> BTreeSet<String> {
    these.iter().map(|s| s.to_string()).collect()
}

#[test]
fn a_plain_long_is_seen_as_two_ints_are() {
    for memory in ["plain", "x86", "views", "arm"] {
        assert_eq!(prints(memory, "ints"), all(&BOTH), "{memory}");
        for how in ["static", "field", "element", "double"] {
            assert_eq!(prints(memory, how), all(&BOTH), "{memory} {how}");
        }
    }
}

/// The step, which must be able to come; then the thread goes on to its next access.
fn does(w: &mut World, s: Step, t: u32) {
    w.must_step(s).unwrap();
    to_shared(w, t);
}

#[test]
fn on_x86_either_half_can_reach_memory_first() {
    for high in [false, true] {
        let mut w = two_words("x86", "static");
        if high {
            w.must_step(Step::High(0, 0, 1)).unwrap();
        }
        does(&mut w, Step::Thread(0, 0, 1), 1);
        w.must_step(Step::Drain(0, 0, 1)).unwrap();
        // Once it has begun with the one, it is too late to choose the other.
        assert!(!w.step(Step::High(0, 0, 1)).unwrap());
        does(&mut w, Step::Thread(0, 0, 2), 2);
        does(&mut w, Step::Thread(0, 0, 2), 2);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).trim(), if high { BOTH[2] } else { BOTH[1] });
    }
}

#[test]
fn on_arm_a_long_is_put_together_when_its_halves_have_come() {
    let mut w = two_words("arm", "static");
    // The low half is put off, and the high one read; then comes the store.
    does(&mut w, Step::Later(0, 0, 2), 2);
    does(&mut w, Step::Thread(0, 0, 2), 2);
    does(&mut w, Step::Thread(0, 0, 1), 1);
    does(&mut w, Step::Thread(0, 0, 1), 1);
    w.must_step(Step::Late(0, 0, 2, 0, 0)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0).trim(), BOTH[1]);
}

#[test]
fn on_arm_a_long_that_is_still_to_come_is_stored_in_halves() {
    let mut w = two_words("arm", "copied");
    does(&mut w, Step::Thread(0, 0, 1), 1);
    does(&mut w, Step::Thread(0, 0, 1), 1);
    // It loads what it stored, both halves later, and goes on to store them elsewhere, which is put off as well.
    for _ in 0..4 {
        does(&mut w, Step::Later(0, 0, 1), 1);
    }
    assert_eq!(w.machines[0].processes[0].memory.put_off(1).len(), 4);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0).trim(), BOTH[3]);
}

#[test]
fn a_volatile_or_an_opaque_long_is_one_piece() {
    for memory in ["plain", "x86", "arm"] {
        for how in ["volatile", "opaque"] {
            assert_eq!(prints(memory, how), all(&ONE), "{memory} {how}");
        }
        // The store is plain, and only the load isn't.
        assert_eq!(prints(memory, "half volatile"), all(&BOTH), "{memory}");
    }
}

/// The same is printed on this computer's JDK and on a real one for 32-bit x86, if there is one: what a real JVM said.
fn gives(main: &str, expected: &str) {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut machines = vec![java_machine("m0", Memory::plain(), &classes, main).unwrap()];
    match std::env::var("JDK21_32") {
        Ok(home) => {
            let jdk = Image::of(Path::new(&home)).unwrap();
            machines.push(java_machine_on(jdk, "m1", Memory::plain(), &classes, None, main).unwrap());
        }
        Err(_) => eprintln!("not run: JDK21_32 doesn't say where a JDK for 32-bit x86 is"),
    }
    machines[0].set_32_bits().unwrap();
    for mut m in machines {
        for package in ["misc", "vm"] {
            m.add_option(&format!("--add-exports=java.base/jdk.internal.{package}=ALL-UNNAMED")).unwrap();
        }
        // Then hashes have all the bits that they can have.
        m.set_seed(1);
        let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected, "{main}");
    }
}

#[test]
fn fields_elements_hashes_and_addresses_are_a_32_bit_jvms() {
    gives("Layout", include_str!("guests/on32/Layout.expected"));
    gives("Bits", include_str!("guests/on32/Bits.expected"));
}

#[test]
fn each_virtual_thread_has_a_thread_of_its_own() {
    gives("Carried", include_str!("guests/on32/Carried.expected"));
}

/// Longs, class files' numbers, method handles and copies: all as it is with 64 bits.
#[test]
fn programs_that_see_no_width_print_the_same_as_ever() {
    gives("Library", include_str!("guests/Library.expected"));
    gives("Wider", include_str!("guests/Wider.expected"));
    gives("Vars", include_str!("guests/Vars.expected"));
    gives("Bytes", include_str!("guests/Bytes.expected"));
    gives("Elements", include_str!("guests/Elements.expected"));
    gives("Walks", include_str!("guests/Walks.expected"));
}

#[test]
fn files_and_sockets_give_what_they_do_with_64_bits_mapped_ones_too() {
    gives("Mapped", include_str!("guests/Mapped.expected"));
    gives("Paths", include_str!("guests/Paths.expected"));
    gives("Sockets", include_str!("guests/Sockets.expected"));
}

#[test]
fn on_arm_strings_have_two_bytes_for_each_character_whatever_is_in_them() {
    let bytes = |memory| {
        let mut w = world(memory, "Hello", &[]);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "Hello, world\n");
        w.allocated(0)["byte[]"].1
    };
    let (x86, arm) = (bytes("x86"), bytes("arm"));
    assert!(arm > x86 * 3 / 2, "{x86} {arm}");
    assert_eq!(bytes("armv7"), arm);
}

#[test]
fn programs_print_the_same_on_arm_of_32_bits() {
    let programs = [
        ("Library", include_str!("guests/Library.expected")),
        ("Wider", include_str!("guests/Wider.expected")),
        ("Bytes", include_str!("guests/Bytes.expected")),
        ("Dyn", include_str!("guests/Dyn.expected")),
        ("Formats", include_str!("guests/Formats.expected")),
    ];
    for memory in ["arm", "armv7"] {
        for (main, expected) in programs {
            let mut w = world(memory, main, &[]);
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), expected, "{main} on {memory}");
        }
    }
}

#[test]
fn a_jdk_25_runs_on_arm_of_32_bits() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else {
        eprintln!("not run: no JDK 25 at {home}");
        return;
    };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let programs =
        [("Library", include_str!("guests/Library.expected")), ("Wider", include_str!("guests/Wider.expected"))];
    for (main, expected) in programs {
        let m = java_machine_on(jdk.clone(), "m0", Memory::named("armv7").unwrap(), &classes, None, main).unwrap();
        let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected, "{main}");
    }
}
