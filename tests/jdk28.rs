//! A build of the next JDK, before its release: OpenJDK 28-ea+29, which JDK28 names the home of. What is expected was
//! printed by the real one.

use determino::drive::{java_machine_on, started};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::step::Step;
use determino::world::World;
use std::path::Path;

fn printed(jdk: &Image, main: &str, options: &[&str]) -> String {
    printed_from("tests/guests/classes", jdk, main, options)
}

fn printed_from(folder: &str, jdk: &Image, main: &str, options: &[&str]) -> String {
    let folder = Path::new(folder);
    let mut m = java_machine_on(jdk.clone(), "next", Memory::plain(), folder, None, main).unwrap();
    options.iter().for_each(|o| m.add_option(o).unwrap());
    let mut w = World::default();
    w.add(started(m).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0)
}

fn jdk_28() -> Option<Image> {
    match std::env::var("JDK28") {
        Ok(home) => Some(Image::of(Path::new(&home)).unwrap()),
        Err(_) => {
            // Not in the words that a build of ours looks for: such a JDK can be downloaded for some months only.
            eprintln!("left out: JDK28 names no JDK 28");
            None
        }
    }
}

/// Those whose words changed have their own in `on28`; the others print what one of the earlier JDKs does.
fn print_what_the_real_one_does(programs: &[&str]) {
    let Some(jdk) = jdk_28() else { return };
    for main in programs {
        let of = |folder: &str| std::fs::read_to_string(format!("tests/guests/{folder}{main}.expected"));
        let expected = of("on28/").or_else(|_| of("on25/")).or_else(|_| of("")).unwrap();
        assert_eq!(printed(&jdk, main, &[]), expected, "{main}");
    }
}

#[test]
fn threads_and_their_traces_on_28() {
    print_what_the_real_one_does(&["Carried", "Virtuals", "Walks", "Framed", "Fails"]);
}

#[test]
fn reflection_and_annotations_on_28() {
    print_what_the_real_one_does(&["Apart", "Notes", "Reflects", "Handles", "Kept", "Loads"]);
}

#[test]
fn texts_and_what_a_jvm_has_its_own_code_for_on_28() {
    print_what_the_real_one_does(&["Calculates", "Coders", "Formats", "Zips"]);
}

#[test]
fn c_functions_are_called_on_28() {
    let Some(jdk) = jdk_28() else { return };
    let lets = ["--enable-native-access=ALL-UNNAMED"];
    let printed = printed_from("tests/guests/on25/classes", &jdk, "LinksC", &lets);
    assert_eq!(printed, include_str!("guests/on25/LinksC.expected"));
}

#[test]
fn threads_are_dumped_with_their_times_on_28() {
    print_what_the_real_one_does(&["ThreadDumps"]);
}

#[test]
fn sockets_loaders_and_beans_on_28() {
    print_what_the_real_one_does(&["Sockets", "Loaders", "Settings", "EachBean", "ClassFlags"]);
}

#[test]
fn headers_are_compact_on_28_unless_it_is_told_otherwise() {
    let Some(jdk) = jdk_28() else { return };
    let internal = "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED";
    assert_eq!(printed(&jdk, "Layout", &[internal]), include_str!("guests/on28/Layout.expected"));
    let long = printed(&jdk, "Layout", &[internal, "-XX:-UseCompactObjectHeaders"]);
    assert_eq!(long, include_str!("guests/on28/Layout.long.expected"));
}

#[test]
fn options_are_told_as_on_28_with_each_collector() {
    let Some(jdk) = jdk_28() else { return };
    let with = |gc: &str| format!("{gc}:\n{}", printed(&jdk, "Ratios", &[&format!("-XX:+Use{gc}GC")]));
    assert_eq!(["G1", "Serial", "Parallel"].map(with).concat(), include_str!("guests/on28/Ratios.expected"));
}

#[test]
fn what_was_null_is_said_in_the_words_of_28() {
    let Some(jdk) = jdk_28() else { return };
    let says = |with: &str| printed_from(&format!("tests/guests/nulls/classes/{with}"), &jdk, "Nulls", &[]);
    assert_eq!(says("names"), include_str!("guests/nulls/names.expected28"));
    assert_eq!(says("plain"), include_str!("guests/nulls/plain.expected28"));
}

/// What tells two of their objects apart and what they refuse, atomic updates, and class files that break their rules.
#[test]
fn value_classes_behave_as_on_28_with_previews() {
    let Some(jdk) = jdk_28() else { return };
    for main in ["Values", "ValuesSwapped", "ValueFiles"] {
        let expected = std::fs::read_to_string(format!("tests/guests/on28/{main}.expected")).unwrap();
        assert_eq!(printed_from("tests/guests/on28/classes", &jdk, main, &["--enable-preview"]), expected, "{main}");
    }
}

/// Compiled code would have to be the one that 28 makes with previews.
#[test]
fn nothing_is_compiled_on_28_with_previews() {
    let Some(jdk) = jdk_28() else { return };
    for (option, says) in [("--enable-preview", "isn't modelled"), ("-ea", "")] {
        let folder = Path::new("tests/guests/classes");
        let mut m = java_machine_on(jdk.clone(), "next", Memory::plain(), folder, None, "Counter").unwrap();
        m.add_option(option).unwrap();
        let mut w = World::default();
        w.add(started(m).unwrap());
        let method = w.jvm(0, 0).unwrap().method_named("java/lang/String.hashCode()I").unwrap();
        let said = w.step(Step::Quick(0, 0, method, 0)).err().map_or(String::new(), |e| e.to_string());
        assert!(said.contains(says) && said.is_empty() == says.is_empty(), "{option}: {said}");
    }
}
