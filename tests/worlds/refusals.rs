//! What the JVM lets a program do and what it refuses: access control by the stack, assertions, names, hidden classes, and
//! options that turn a part of the JVM off. On each JDK that is there, against what a real one printed.

use crate::support::{from_the_start, start, CLASSES};
use determino::drive::profile::Profile;
use determino::drive::{java_machine_on, started, Run};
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
        ("openj9/others", jdk.is_semeru),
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

/// What `sin(Infinity)`, `pow(NaN, NaN)` and the like give has the bits of a real JVM on x86-64, whatever computer this runs on.
#[test]
fn a_functions_result_that_isnt_a_number_has_the_bits_of_a_real_one() {
    prints_what_a_real_one_does("NansOfFunctions", &[]);
    prints_what_a_real_one_does("FusedNans", &[]);
}

/// A constructor's handle is found for an abstract class, and the accessor of a record's part isn't the bridge method beside it,
/// in whatever order the class's methods are given.
#[test]
fn handles_of_constructors_and_accessors_of_records_are_found_as_by_a_real_one() {
    prints_what_a_real_one_does("LooksAhead", &[]);
    for seed in 1..6 {
        let mut w = from_the_start(CLASSES, "LooksAhead", Memory::plain());
        w.machines[0].set_seed(seed);
        let mut w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/LooksAhead.expected"), "{seed}");
    }
}

/// The class that made the lambda is asked for each class of the call site's type.
#[test]
fn a_lambda_cant_capture_a_variable_of_a_class_that_its_maker_may_not_name() {
    prints_what_a_real_one_does("CapturesHidden", &[]);
}

/// Each class that the site of a lambda or of a `switch` over types names is loaded when the site is linked, used or not.
#[test]
fn a_lambda_or_a_switch_that_names_a_missing_class_fails_where_it_is_linked() {
    prints_what_a_real_one_does("MissingTypes", &[]);
}

/// A call of `super.m()` begins with the class above the caller, and comes to what that one has by its interfaces, too.
#[test]
fn a_super_call_that_names_a_class_further_up_finds_the_default_method_of_the_one_above() {
    prints_what_a_real_one_does("SuperCalls", &[]);
}

/// A direct call in an interface's code asks whether the object is of that interface, whatever it calls; a call through the
/// interface of a private method asks the same in other words.
#[test]
fn a_direct_call_in_an_interfaces_code_wants_an_object_of_that_interface() {
    prints_what_a_real_one_does("InterfaceCalls", &[]);
}

/// Nor does a wait for the finalizer, which Semeru's `System.gc()` is, take away an interrupt.
#[test]
fn who_calls_by_reflection_is_seen_as_the_caller() {
    prints_what_a_real_one_does("CalledByReflection", &[]);
}

/// Linux keeps TCP's own two bits of the kind of service.
#[test]
fn a_socket_keeps_as_much_of_a_kind_of_service_as_a_real_one() {
    prints_what_a_real_one_does("KindOfService", &[]);
    prints_what_a_real_one_does("Uncut", &[]);
}

/// A seed gives the numbers of the JDK's own generator, each provider is the JDK's, and a primitive that reflection gives is in a
/// new box or a cached one as with a real one.
#[test]
fn the_jdks_sources_of_random_numbers_and_the_boxes_of_reflection_are_a_real_ones() {
    prints_what_a_real_one_does("SeededRandom", &[]);
    prints_what_a_real_one_does("InvokedBoxes", &[]);
}

/// Every operation on floats and doubles gives a real JVM's result to the last bit, on each computer that runs this test. Only `fma` and
/// the remainder are the host's functions, and both are exact; the others that processors or C libraries differ in are our own.
#[test]
fn floating_point_is_the_same_to_the_last_bit_on_every_host() {
    prints_what_a_real_one_does("FloatingPoint", &[]);
}

/// A real JVM's loader makes it before it defines the program's first class. Made at the first `new Thread`, it was thousands
/// of steps of the program's own.
#[test]
fn the_class_paths_domain_is_there_before_main() {
    for jdk in jdks() {
        let m =
            java_machine_on(jdk.image.clone(), "m0", Memory::plain(), &guests("classes"), None, "Announces").unwrap();
        let (mut w, mut all) = (World::default(), Profile::new(1));
        w.add(started(m).unwrap());
        w.run_with(&Run::default(), Some(&mut all)).unwrap();
        let steps = all.steps();
        assert!(steps.iter().any(|s| s.calls.iter().any(|c| c.starts_with("java.lang.Thread.<init>"))));
        let is_of = |c: &String| ["java.security.CodeSource.", "java.net.URL."].iter().any(|of| c.starts_with(of));
        let of: Vec<_> = steps.iter().filter(|s| s.calls.iter().any(is_of)).collect();
        assert!(of.is_empty(), "on {}: {of:?}", jdk.version);
    }
}

/// Of a generic method, whose own type says less than what is asked of it; and those that the JDK's own code makes for a class of any
/// of its loaders belong to that one.
#[test]
fn a_method_reference_gives_what_is_asked_and_is_of_the_loader_of_its_class() {
    prints_what_a_real_one_does("Generic", &["--add-opens=java.base/java.lang.invoke=ALL-UNNAMED"]);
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

/// Not on OpenJ9, which has none of these options.
#[test]
fn a_jvm_that_a_process_starts_takes_logs_that_are_off_and_on_28_finalization_in_two_words() {
    for jdk in jdks().iter().filter(|j| !j.is_semeru) {
        assert_eq!(printed(jdk, "InTwoWords", &[]), expected(jdk, "InTwoWords"), "{}", jdk.version);
    }
}

/// What a real HotSpot of each version says to them is an error with other words, or nothing.
#[test]
fn logs_that_are_off_and_no_flattening_are_taken_where_hotspot_has_the_option() {
    let diagnostic = "-XX:+UnlockDiagnosticVMOptions";
    let experimental = "-XX:+UnlockExperimentalVMOptions";
    // The last of them, and what is said to it.
    let said = |jdk: &Jdk, options: &[&str]| {
        let mut m =
            java_machine_on(jdk.image.clone(), "m0", Memory::plain(), &guests("classes"), None, "Hello").unwrap();
        let (last, first) = options.split_last().unwrap();
        first.iter().for_each(|o| m.add_option(o).unwrap());
        m.add_option(last).err().unwrap_or_default()
    };
    for jdk in jdks().iter().filter(|j| !j.is_semeru) {
        let v = jdk.version;
        for taken in ["-Xlog:disable", "-Xlog:cds=off", "-Xlog:gc*=off,class=off,all=off", "-Xlog:safepoint=off"] {
            assert_eq!(said(jdk, &[taken]), "", "{taken} on {v}");
        }
        // One that switches something on, and tags that HotSpot has nothing of by themselves.
        for refused in ["-Xlog:gc", "-Xlog:jit=off", "-Xlog:gc+class=off", "-Xlog:cds=off,gc=info"] {
            assert!(
                said(jdk, &[refused]).starts_with("not modelled, or not what this JVM can write about"),
                "{refused} on {v}"
            );
        }
        assert_eq!(said(jdk, &["-Xlog:aot=off"]).is_empty(), v >= 25, "{v}");
        let field = "-XX:-UseFieldFlattening";
        let free = "-XX:-UseNullFreeAtomicValueFlattening";
        if v < 28 {
            assert_eq!(said(jdk, &[diagnostic, field]), format!("not an option that this JVM has: {field}"), "{v}");
            continue;
        }
        assert!(said(jdk, &[field]).contains(&format!("only after {diagnostic}")));
        assert!(said(jdk, &[diagnostic, free]).contains(&format!("only after {experimental}")));
        assert_eq!(said(jdk, &[diagnostic, field, "-XX:-UseArrayFlattening", experimental, free]), "");
        // What says yes is taken where a program can't tell, and not for values that a racing read can see in parts.
        let on = ["-XX:+UseArrayFlattening", "-XX:+UseFieldFlattening", "-XX:+UseNullableAtomicValueFlattening"];
        assert_eq!(said(jdk, &[&[diagnostic], &on[..]].concat()), "");
        assert_eq!(said(jdk, &[experimental, "-XX:+UseNullFreeAtomicValueFlattening"]), "");
        assert_eq!(said(jdk, &[diagnostic, experimental, "-XX:-UseNullableNonAtomicValueFlattening"]), "");
        assert_eq!(said(jdk, &[experimental, "-XX:-UseNullFreeNonAtomicValueFlattening"]), "");
        for (unlock, on) in [
            (diagnostic, "-XX:+UseNullableNonAtomicValueFlattening"),
            (experimental, "-XX:+UseNullFreeNonAtomicValueFlattening"),
        ] {
            let stops = format!("not modelled: values that aren't atomic laid out inside what holds them: {on}");
            assert_eq!(said(jdk, &[unlock, on]), stops);
        }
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

/// HotSpot gives the error a new cause each time, and OpenJ9 none after the first.
#[test]
fn a_class_that_is_not_there_is_asked_for_once_by_each_that_names_it() {
    prints_what_a_real_one_does("AskedOnce", &[]);
}

#[test]
fn a_module_tells_its_files() {
    prints_what_a_real_one_does("Listed", &[]);
}

#[test]
fn a_file_takes_and_fills_only_parts_of_an_array_that_are_there() {
    prints_what_a_real_one_does("PartsOfArrays", &[]);
}

#[test]
fn what_is_missing_or_hidden_is_described_as_each_jvm_does() {
    prints_what_a_real_one_does("Described", &[]);
}

#[test]
fn a_call_for_the_class_above_finds_no_code_in_an_abstract_method() {
    prints_what_a_real_one_does("AbstractSpecial", &[]);
}

#[test]
fn a_constant_of_a_module_elsewhere_and_impossible_code_of_java_6_are_refused() {
    prints_what_a_real_one_does("WrongFiles", &[]);
}

#[test]
fn a_machine_has_no_printers_and_no_sound() {
    prints_what_a_real_one_does("NoDevices", &[]);
}

#[test]
fn the_variable_tz_names_a_zone_or_spells_one_out() {
    // Windows has zones of its own.
    if !cfg!(windows) {
        prints_what_a_real_one_does("Zones", &[]);
    }
}

/// macOS and Windows have the user's settings instead.
#[test]
fn the_variables_of_the_locale_choose_the_language_and_the_letters() {
    if cfg!(target_os = "linux") {
        prints_what_a_real_one_does("OfTheLocale", &[]);
    }
}

/// `java.io` and `java.nio` name the same file.
#[test]
fn a_files_name_is_not_in_the_encoding_of_its_contents() {
    if cfg!(target_os = "linux") {
        for jdk in jdks().iter() {
            let image = jdk.image.clone();
            let mut m = java_machine_on(image, "m0", Memory::plain(), &guests("classes"), None, "OfTheLocale").unwrap();
            m.add_option("-Dfile.encoding=ISO-8859-1").unwrap();
            m.set_arguments(&["word".into()]);
            let mut w = World::default();
            w.add(started(m).unwrap());
            w.run_cooperative(u64::MAX).unwrap();
            let names = "true [a\\u00e4\\u20ac]\na path\ntrue true\n";
            assert!(w.console(0).ends_with(names), "{}: {}", jdk.version, w.console(0));
        }
    }
}

#[test]
fn a_programs_fields_are_kept_apart_if_an_option_lets_it_and_all_share_an_enums_constants() {
    let options = [
        "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
        "--add-exports=java.base/jdk.internal.vm.annotation=ALL-UNNAMED",
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "-XX:-RestrictContended",
    ];
    prints_what_a_real_one_does("KeptApart", &options);
}

/// Its version, properties of its own that no option changes, and a heap that ends it when it is full.
#[test]
fn the_command_java_heeds_options_about_itself() {
    prints_what_a_real_one_does("JavaCommand", &[]);
}

/// There is no security manager from 24 on.
#[test]
fn the_threads_of_the_jvm_itself_need_no_permission_of_the_programs() {
    for jdk in jdks().iter().filter(|j| j.version < 24) {
        let printed = printed(jdk, "Unprivileged", &["-Djava.security.manager=allow"]);
        assert_eq!(printed, expected(jdk, "Unprivileged"), "{}", jdk.version);
    }
}

/// The machine has them beside `java`: each is a JVM with the module's main class.
#[test]
fn a_program_starts_the_jdks_tools() {
    prints_what_a_real_one_does("Toolbox", &[]);
}

#[test]
fn the_class_around_a_method_must_list_the_classes_within_it() {
    prints_what_a_real_one_does("Enclosed", &[]);
}

#[test]
fn reflection_finds_the_methods_that_a_class_has_by_its_interfaces_alone() {
    prints_what_a_real_one_does("ByInterfaces", &[]);
}

#[test]
fn class_files_that_no_compiler_makes_are_refused_as_by_each_jvm() {
    prints_what_a_real_one_does("MadeFiles", &[]);
}

#[test]
fn a_class_file_of_a_later_java_is_refused_as_by_each_jvm() {
    prints_what_a_real_one_does("TooNew", &[]);
}

#[test]
fn a_var_handle_for_an_array_refuses_one_of_another_kind_as_each_jvm_does() {
    prints_what_a_real_one_does("WrongArrays", &[]);
}

/// On 17 it is in `earlier.rs`.
#[test]
fn a_jvm_tells_the_version_of_its_management_and_its_own_as_the_real_one() {
    prints_what_a_real_one_does("JvmVersions", &[]);
}

#[test]
fn a_port_that_rests_is_for_who_asks_if_the_one_before_did_too() {
    prints_what_a_real_one_does("RestingPort", &[]);
}
