//! A machine with a JDK 17: where JDK17 says, or where Debian puts it. Its guests are compiled for it, and what they are to
//! print is what a real one, 17.0.21, printed.

use crate::support::*;
use determino::drive::{java_machine_on, started};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::path::Path;

fn on_17(folder: &str, main: &str, options: &[&str], expected: &str) {
    on_17_within(None, folder, main, options, expected)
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
        for t in 0..w.machines[0].processes[0].threads.len() as u32 {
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
    var_handles_on_17: "Vars",
    reflection_on_17_also_by_the_classes_that_it_makes: "Reflects",
    class_loaders_on_17: "Loaders",
    locks_on_17: "Locks",
    who_owns_a_monitor_on_17: "Owners",
    the_states_of_threads_on_17: "States",
    numbers_as_text_on_17: "Formats",
    files_on_17: "Paths",
    streams_of_bytes_on_17: "Streams",
    zip_files_on_17: "Zips",
    digests_and_ciphers_on_17: "Digests",
    references_are_cleared_when_a_program_on_17_asks_for_a_collection: "Cleared",
    the_frames_of_a_full_stack_on_17: "Framed",
    lambdas_have_a_number_in_their_name_on_17: "Numbered",
}
