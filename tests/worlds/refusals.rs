//! What the JVM lets a program do and what it refuses: access control by the stack, assertions, names, hidden classes, and
//! options that turn a part of the JVM off. On each JDK that is there, against what a real one printed.

use determino::drive::{java_machine_on, started};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::world::World;
use std::path::{Path, PathBuf};

struct Jdk {
    image: Image,
    version: u32,
    is_semeru: bool,
}

fn jdks() -> Vec<Jdk> {
    let mut all = vec![Jdk { image: Image::of_this_computer().unwrap(), version: 21, is_semeru: false }];
    for (name, usual, version) in [
        ("JDK25", "/usr/lib/jvm/java-25-openjdk-amd64", 25),
        ("JDK28", "", 28),
        ("SEMERU21", "", 21),
        ("SEMERU25", "", 25),
    ] {
        let home = std::env::var(name).unwrap_or(usual.into());
        match Image::of(Path::new(&home)) {
            Ok(image) => all.push(Jdk { image, version, is_semeru: name.starts_with('S') }),
            Err(_) => eprintln!("left out: {name} names no JDK"),
        }
    }
    all
}

fn guests(file: &str) -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests").join(file)
}

/// Without the warnings that a JVM from 24 on gives of old methods.
fn printed(jdk: &Jdk, main: &str, options: &[&str]) -> String {
    let mut m = java_machine_on(jdk.image.clone(), "m0", Memory::plain(), &guests("classes"), None, main).unwrap();
    options.iter().for_each(|o| m.add_option(o).unwrap());
    let mut w = World::default();
    w.add(started(m).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).lines().filter(|l| !l.starts_with("WARNING")).map(|l| format!("{l}\n")).collect()
}

/// The file for this JVM, or for all of its version, or for its kind, or for all.
fn expected(jdk: &Jdk, main: &str) -> String {
    let late = jdk.version >= 25;
    [
        ("openj9/semeru/25", late && jdk.is_semeru),
        ("openj9/semeru", jdk.is_semeru),
        ("on28", jdk.version == 28),
        ("on25", late),
        ("", true),
    ]
    .into_iter()
    .filter(|(_, fits)| *fits)
    .find_map(|(folder, _)| std::fs::read_to_string(guests(folder).join(format!("{main}.expected"))).ok())
    .unwrap()
}

fn prints_what_a_real_one_does(main: &str, options: &[&str]) {
    for jdk in jdks() {
        let of = if jdk.is_semeru { "Semeru" } else { "HotSpot" };
        assert_eq!(printed(&jdk, main, options), expected(&jdk, main), "{main} on {of} {}", jdk.version);
    }
}

#[test]
fn a_permission_hangs_on_the_domains_of_all_that_are_on_the_stack() {
    prints_what_a_real_one_does("Privileges", &[]);
}

#[test]
fn assertions_are_on_where_the_program_says_and_a_class_has_a_name_that_it_can_have() {
    prints_what_a_real_one_does("Assertions", &[]);
}

#[test]
fn a_method_that_takes_whatever_it_is_given_is_not_for_reflection() {
    prints_what_a_real_one_does("TakesAny", &[]);
}

#[test]
fn a_hidden_class_is_verified_when_it_is_defined_and_constants_are_there_before_a_class_is_ready() {
    prints_what_a_real_one_does("Hides", &[]);
}

/// Not on OpenJ9, whose thread for finalizers hands over the references that the program waits for.
#[test]
fn texts_of_two_bytes_a_letter_and_no_finalizers_if_the_options_say_so() {
    let options = ["--add-opens=java.base/java.lang=ALL-UNNAMED", "-XX:-CompactStrings", "--finalization=disabled"];
    for jdk in jdks().iter().filter(|j| !j.is_semeru) {
        assert_eq!(printed(jdk, "Uncompact", &options), expected(jdk, "Uncompact"), "{}", jdk.version);
    }
}

#[test]
fn references_are_handed_over_by_the_thread_that_each_jvm_has_for_it() {
    prints_what_a_real_one_does("Queued", &["--finalization=disabled"]);
}

#[test]
fn names_and_descriptors_in_a_class_file_are_ones_that_can_be() {
    prints_what_a_real_one_does("ClassNames", &[]);
}

#[test]
fn a_module_tells_its_files() {
    prints_what_a_real_one_does("Listed", &[]);
}

/// The machine has them beside `java`: each is a JVM with the module's main class.
#[test]
fn a_program_starts_the_jdks_tools() {
    prints_what_a_real_one_does("Toolbox", &[]);
}
