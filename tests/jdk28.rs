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
fn vectors_are_calculated_with_on_28() {
    let Some(jdk) = jdk_28() else { return };
    let with = printed(&jdk, "Vectors", &["--add-modules=jdk.incubator.vector"]);
    let results: String = with.lines().filter(|l| !l.starts_with("WARNING")).map(|l| format!("{l}\n")).collect();
    assert_eq!(results, include_str!("guests/on28/Vectors.expected"));
}

#[test]
fn c_functions_are_called_on_28() {
    let Some(jdk) = jdk_28() else { return };
    let lets = ["--enable-native-access=ALL-UNNAMED"];
    let printed = |main| printed_from("tests/guests/on25/classes", &jdk, main, &lets);
    assert_eq!(printed("LinksC"), include_str!("guests/on25/LinksC.expected"));
    assert_eq!(printed("BlocksOfAnySize"), include_str!("guests/on25/BlocksOfAnySize.expected"));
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
    let soft = printed(&jdk, "SoftLimit", &["-Xmx4g", "-XX:+UseG1GC"]);
    assert_eq!(soft, include_str!("guests/on28/SoftLimit.expected"));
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

/// The JDK's own annotation for a field that can't hold null: a real JDK 28 throws where null is stored there. Nothing
/// of the JDK's has such a field, and a program needs the JDK's inner packages opened for it. It isn't modelled, and the
/// run says so when the class is loaded, before a null could be stored without an error.
#[test]
fn a_field_that_cannot_hold_null_is_refused_by_name_on_28() {
    let Some(jdk) = jdk_28() else { return };
    let folder = Path::new("tests/guests/on28/classes");
    let mut m = java_machine_on(jdk, "next", Memory::plain(), folder, None, "NoNulls").unwrap();
    for option in ["--enable-preview", "--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED"] {
        m.add_option(option).unwrap();
    }
    let mut w = World::default();
    w.add(started(m).unwrap());
    let stop = w.run_cooperative(u64::MAX).unwrap_err();
    let says = "the field point of NoNulls$Holder can't hold null (@NullRestricted), and that isn't modelled";
    assert!(stop.0.contains(says), "{}", stop.0);
    assert_eq!(w.console(0), "before\n");
}

/// Before the thread that runs `main` has printed this line, with previews.
fn until_line(jdk: &Image, main: &str, memory: Memory, lines: usize) -> World {
    let folder = Path::new("tests/guests/on28/classes");
    let mut m = java_machine_on(jdk.clone(), "next", memory, folder, None, main).unwrap();
    m.add_option("--enable-preview").unwrap();
    let mut w = World::default();
    w.add(started(m).unwrap());
    while w.console(0).lines().count() < lines {
        w.must_step(Step::Thread(0, 0, 0)).unwrap();
    }
    w
}

/// Its methods are compiled by one compiler and by the other, each in several ways, after the interpreter's round.
#[test]
fn compiled_code_compares_locks_and_makes_values_as_the_interpreter_does() {
    let Some(jdk) = jdk_28() else { return };
    let expected = include_str!("guests/on28/ValuesCompiled.expected");
    let w = until_line(&jdk, "ValuesCompiled", Memory::plain(), 11);
    let names = {
        let of = |m: &str| m.starts_with("ValuesCompiled.") && !m.contains(".main(") && !m.contains("init>");
        let jvm = w.jvm(0, 0).unwrap();
        let all = (0..jvm.methods.len() as u32).filter(|m| of(&jvm.methods[*m as usize].name));
        all.collect::<Vec<_>>()
    };
    assert_eq!(names.len(), 12);
    let mut seed = 1u64;
    for round in 0..40 {
        let mut w = w.clone();
        for m in &names {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            let step = if round < 2 { Step::Quick(0, 0, *m, 0) } else { Step::Compile(0, 0, *m, 0, seed >> 40) };
            w.must_step(step).unwrap();
        }
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected, "round {round}");
    }
}

/// The fields of a value are stored before anybody else can come to it.
#[test]
fn another_thread_sees_all_of_a_value_that_compiled_code_made() {
    let Some(jdk) = jdk_28() else { return };
    let start = until_line(&jdk, "ValueForOthers", Memory::named("arm").unwrap(), 0);
    for quick in [true, false] {
        let mut w = start.clone();
        for _ in 0..2 {
            while !w.run_until((0, 0, 0), "spawn").unwrap() {}
            w.must_step(Step::Thread(0, 0, 0)).unwrap();
        }
        let makes = w.jvm(0, 0).unwrap().method_named("ValueForOthers.makes()V").unwrap();
        let step = if quick { Step::Quick(0, 0, makes, 0) } else { Step::Compile(0, 0, makes, 0, 0) };
        w.must_step(step).unwrap();
        let maker = w.machines[0].processes[0].threads.ever() - 2;
        // As late as it goes.
        assert!(w.run_until((0, 0, maker), ".a = 1").unwrap());
        assert!(w.step(Step::Later(0, 0, maker)).unwrap());
        while w.step(Step::Thread(0, 0, maker)).unwrap() {}
        while w.step(Step::Thread(0, 0, maker + 1)).unwrap() {}
        w.run_cooperative(u64::MAX).unwrap();
        // It isn't there yet as long as one of its fields isn't.
        assert_eq!(w.console(0), "0\n", "{}", w.code(0, 0, "ValueForOthers.makes()V").unwrap());
    }
}
