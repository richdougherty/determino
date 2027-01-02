//! A machine with a JDK 17: where JDK17 says, or where Debian puts it. Its guests are compiled for it, and what they are to
//! print is what a real one, 17.0.21, printed.

use crate::support::*;
use determino::drive::{java_machine_on, started, Run};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::path::Path;

fn on_17(folder: &str, main: &str, options: &[&str], expected: &str) {
    on_17_within(None, folder, main, options, expected)
}

/// A thread that goes round waits for what comes with time: here time goes by then too.
fn with_time(main: &str, expected: &str) {
    let Some(m) = machine_of_17(main, Memory::plain(), None) else { return };
    let mut w = World { machines: vec![m], ..World::default() };
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), expected, "{main}");
}

#[test]
fn a_thread_on_17_can_be_stopped_and_suspended_wherever_it_stands() {
    with_time("Stops", include_str!("../guests/earlier/Stops.expected"));
}

#[test]
fn a_suspended_thread_on_17_whose_wait_is_over_doesnt_take_the_monitor() {
    with_time("Suspended", include_str!("../guests/earlier/Suspended.expected"));
}

fn machine_of_17(main: &str, memory: Memory, option: Option<&str>) -> Option<determino::os::Machine> {
    let home = std::env::var("JDK17").unwrap_or("/usr/lib/jvm/java-17-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else {
        eprintln!("not run: no JDK 17 at {home}");
        return None;
    };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/earlier/classes");
    let mut m = java_machine_on(jdk, "m17", memory, &classes, None, main).unwrap();
    option.iter().for_each(|o| m.add_option(o).unwrap());
    Some(started(m).unwrap())
}

/// A thread enters a monitor that is kept for it with no barrier: its store ahead of that can come after its load behind it.
/// Not without the option, and not if an identity hash has the place in the object.
#[test]
fn on_17_a_monitor_can_be_kept_for_a_thread() {
    let on = Some("-XX:+UseBiasedLocking");
    for (main, option, is_kept) in [("Biased", on, true), ("Biased", None, false), ("Biased$Hashed", on, false)] {
        let Some(m) = machine_of_17(main, Memory::x86(), option) else { return };
        let mut w = two_threads_on_17(m);
        let (a, b) = ((0, 0, 3), (0, 0, 4));
        until(&mut w, a, ".y");
        until(&mut w, b, ".x");
        w.must_step(step(a)).unwrap();
        w.must_step(step(b)).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).trim() == "0,0", is_kept, "{main} {option:?}: {}", w.console(0));
    }
}

/// As `-Xlog:biasedlocking` of a real one says: each of the first 20 is taken from the thread by itself, and then all others of
/// the class are free for the first that comes. That is no taking away, so later objects of the class are still kept.
#[test]
fn on_17_twenty_monitors_taken_from_a_thread_free_all_of_their_class() {
    let Some(m) = machine_of_17("Biased$Many", Memory::x86(), Some("-XX:+UseBiasedLocking")) else { return };
    let mut w = World { machines: vec![m], ..World::default() };
    w.run_cooperative(u64::MAX).unwrap();
    let locks = w.look("locks", 0).unwrap();
    let kept = |t: u32| locks.lines().filter(|l| l.contains("Many@") && l.ends_with(&format!("thread {t}"))).count();
    assert_eq!((kept(0), kept(3)), (1, 30), "{locks}");
}

/// With so many frames at most on a stack and so many bytes in the heap.
fn on_17_within(limits: Option<(u32, u64)>, folder: &str, main: &str, options: &[&str], expected: &str) {
    let home = std::env::var("JDK17").unwrap_or("/usr/lib/jvm/java-17-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return eprintln!("not run: no JDK 17 at {home}") };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/earlier").join(folder);
    let mut w = World::default();
    let mut m = java_machine_on(jdk, "m17", Memory::plain(), &classes, None, main).unwrap();
    options.iter().for_each(|o| m.add_option(o).unwrap());
    if let Some((frames, bytes)) = limits {
        m.set_limits(frames, bytes);
    }
    w.add(started(m).unwrap());
    // Each thread has its turn: some ask again and again until another has gone on.
    while w.can().unwrap().iter().any(|s| !matches!(s, Step::Tick(..))) {
        for t in w.machines[0].processes[0].threads.numbers().collect::<Vec<_>>() {
            for _ in 0..100 {
                if !w.step(step((0, 0, t))).unwrap() {
                    break;
                }
            }
        }
    }
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), expected, "{main}");
}

#[test]
fn the_ends_of_the_stack_and_of_the_heap_on_17() {
    let expected = include_str!("../guests/earlier/Limits.expected");
    on_17_within(Some((1500, 8 << 20)), "classes", "Limits", &[], expected);
}

macro_rules! same {
    ($($name:ident: $main:literal),* $(,)?) => {$(
        #[test]
        fn $name() {
            on_17("classes", $main, &[], include_str!(concat!("../guests/earlier/", $main, ".expected")));
        }
    )*};
}

#[test]
fn an_agent_on_17_is_told_of_the_jdks_classes() {
    let expected = include_str!("../guests/earlier/OfTheJdks.expected");
    on_17("told", "OfTheJdks", &["-javaagent:agent.jar=opts=1"], expected);
}

same! {
    a_sleep_on_17_takes_milliseconds_and_the_jdks_image_is_a_file_system: "Naps",
    a_program_begins_on_17: "Hello",
    strict_math_of_17_is_the_same_to_the_last_bit: "StrictSums",
    lambdas_and_strings_joined_on_17: "Lambdas",
    call_sites_and_constants_made_when_needed_on_17: "Kept",
    method_handles_on_17: "Handles",
    who_calls_by_reflection_on_17_is_seen_as_the_caller: "CalledByReflection",
    var_handles_on_17: "Vars",
    reflection_on_17_also_by_the_classes_that_it_makes: "Reflects",
    class_loaders_on_17: "Loaders",
    locks_on_17: "Locks",
    who_owns_a_monitor_on_17: "Owners",
    the_states_of_threads_on_17: "States",
    a_pipe_that_has_nothing_now_on_17: "PipeTries",
    numbers_as_text_on_17: "Formats",
    files_on_17: "Paths",
    streams_of_bytes_on_17: "Streams",
    zip_files_on_17: "Zips",
    digests_and_ciphers_on_17: "Digests",
    references_are_cleared_when_a_program_on_17_asks_for_a_collection: "Cleared",
    the_frames_of_a_full_stack_on_17: "Framed",
    lambdas_have_a_number_in_their_name_on_17: "Numbered",
    the_remainder_by_what_isnt_a_number_on_17: "Remainders",
    what_is_no_number_goes_through_a_fused_sum_on_17: "FusedNans",
    boxes_from_reflection_and_arguments_that_dont_fit_on_17: "InvokedBoxes",
    the_version_of_the_management_interface_of_17: "JvmVersions",
}
