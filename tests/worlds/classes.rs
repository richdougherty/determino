//! Loading, linking and verifying classes, modules, reflection, and the errors of all that.

use crate::support::*;
use determino::drive::{java_machine, java_machine_on, java_machine_with, started, Run, Who};
use determino::jvm::collect::Collects;
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::path::Path;

#[test]
fn reflection_and_a_failed_initializer_give_a_real_jvms_output() {
    let mut w = java("Reflects", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Reflects.expected"));
}

#[test]
fn inherited_fields_come_in_a_real_jvms_order() {
    let mut w = java("InheritedFields", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/InheritedFields.expected"));
}

#[test]
fn arrays_by_reflection_give_a_real_jvms_output() {
    let mut w = java("Elements", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Elements.expected"));
}

#[test]
fn method_handles_and_their_errors_give_a_real_jvms_output() {
    let mut w = java("Handles", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Handles.expected"));
}

#[test]
fn annotations_at_run_time_give_a_real_jvms_output() {
    let mut w = java("Notes", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Notes.expected"));
}

/// Of two modules one is a directory and the other a jar. The second time it starts another JVM as itself.
#[test]
fn a_program_that_is_a_module_gives_a_real_jvms_output() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/modular/files");
    let new = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let jdks = [Image::of_this_computer().ok(), Image::of(Path::new(&new)).ok()];
    for jdk in jdks.into_iter().flatten() {
        let mut said = String::new();
        for words in [&["a", "b"][..], &["again"]] {
            let mut m = java_machine_on(jdk.clone(), "m0", Memory::plain(), &at, None, "").unwrap();
            m.add_option("--module=app/app.Main").unwrap();
            m.set_arguments(&words.iter().map(|w| w.to_string()).collect::<Vec<_>>());
            let mut w = World::default();
            w.add(m);
            w.run_cooperative(u64::MAX).unwrap();
            said += &w.console(0);
        }
        assert_eq!(said.replace("\r\n", "\n"), include_str!("../guests/modular/real.txt"));
    }
}

/// The modules are on the module path, and a class of another place is put into one of them.
#[test]
fn a_program_on_the_class_path_uses_modules_and_options_limit_and_patch_them() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/modular/files");
    let mut m = java_machine_on(Image::of_this_computer().unwrap(), "m0", Memory::plain(), &at, None, "Uses").unwrap();
    for o in ["--module-path=/app", "--add-modules=lib", "--patch-module=lib=/app/patch"] {
        m.add_option(o).unwrap();
    }
    assert!(m.add_option("--patch-module=java.base=patch").unwrap_err().contains("not modelled"));
    m.set_arguments(&["/app".into()]);
    let mut w = World::default();
    w.add(m);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0).replace("\r\n", "\n"), include_str!("../guests/modular/uses.txt"));
}

/// With one directory on the class path the JVM loads its classes itself, and with two the JDK's loader does.
#[test]
fn a_layer_over_a_package_of_the_class_path_is_refused_however_that_is_loaded() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    for path in [None, Some(".:near")] {
        let jdk = Image::of_this_computer().unwrap();
        let mut m = java_machine_on(jdk, "m0", Memory::plain(), &at, path, "LayerOver").unwrap();
        m.set_arguments(&["far.Far".into()]);
        let mut w = World::default();
        w.add(m);
        w.run_cooperative(u64::MAX).unwrap();
        let says =
            "first\nPackage far for module second is already in the unnamed module defined to the class loader\n";
        assert_eq!(w.console(0), says, "{path:?}");
    }
}

/// The class's file is read by the loader's own right.
#[test]
fn code_without_permissions_uses_a_class_of_a_module() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/modular/files");
    let semeru = std::env::var("SEMERU21").ok().map(|home| Image::of(Path::new(&home)).unwrap());
    for (jvm, jdk) in [("hotspot", Image::of_this_computer().ok()), ("openj9", semeru)] {
        let Some(jdk) = jdk else { continue };
        let mut m = java_machine_on(jdk, "m0", Memory::plain(), &at, None, "Refused").unwrap();
        m.set_jvm(jvm).unwrap();
        for o in ["--module-path=/app", "--add-modules=app", "-Djava.security.manager=allow"] {
            m.add_option(o).unwrap();
        }
        let mut w = World::default();
        w.add(m);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).lines().last(), Some("class app.Main"), "{jvm}: {}", w.console(0));
    }
}

/// The JDK's own code says so, and the JVM ends.
#[test]
fn a_module_that_isnt_there_ends_the_jvm_at_its_start() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/modular/files");
    let mut m = java_machine_on(Image::of_this_computer().unwrap(), "m0", Memory::plain(), &at, None, "").unwrap();
    m.add_option("--module=nope/app.Main").unwrap();
    let mut w = World::default();
    w.add(m);
    w.run_cooperative(u64::MAX).unwrap();
    let says =
        "Error occurred during initialization of boot layer\njava.lang.module.FindException: Module nope not found\n";
    assert_eq!(w.console(0).replace("\r\n", "\n"), says);
    assert_eq!(w.machines[0].processes[0].ended, Some(1));
}

#[test]
fn proxies_give_a_real_jvms_output() {
    let mut w = java("Proxies", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Proxies.expected"));
}

#[test]
fn var_handles_with_every_access_and_conversion_give_a_real_jvms_output() {
    let mut w = java("Vars", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Vars.expected"));
}

#[test]
fn lambdas_switches_and_hidden_classes_that_the_jdk_makes_give_a_real_jvms_output() {
    let mut w = java("Dyn", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Dyn.expected"));
}

/// A dynamic constant has one value for all places that load it. The first thread has made one and stands before it
/// writes that down; the second makes another, loads it once, and stands between its two loads when the first goes on.
#[test]
fn two_threads_that_make_one_constant_at_once_load_the_same_from_every_place() {
    let mut w = two_threads_of(java_from("tests/guests/bytecodes/classes", "Twice", Memory::plain()));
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
            w.must_step(step(t)).unwrap();
        }
    };
    go(&mut w, A, ": Keeps(");
    // 32 is the constant between the two loads of the one, which is 29.
    go(&mut w, B, "index: 32 }");
    assert!(stands(&w, A, ": Keeps("));
    w.run_cooperative(u64::MAX).unwrap();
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
        w.must_step(step(A)).unwrap();
    }
    while !linking(&w) {
        w.must_step(step(A)).unwrap();
    }
    w.run_thread(B).unwrap();
    assert!(linking(&w));
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "true\n");
}

#[test]
fn the_class_loader_files_beside_classes_and_services_give_a_real_jvms_output() {
    let mut w = java("Loads", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Loads.expected"));
}

#[test]
fn failed_initializers_and_the_interfaces_above_a_class_give_a_real_jvms_output() {
    let mut w = java("Fails", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Fails.expected"));
}

#[test]
fn a_package_private_method_is_overridden_only_in_its_package_and_a_lambda_without_captures_is_one_object() {
    let mut w = java("Places", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Places.expected"));
}

#[test]
fn a_programs_own_loader_gives_a_real_jvms_output() {
    let mut w = java("Loaders", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Loaders.expected"));
}

#[test]
fn classes_of_different_loaders_keep_apart_as_in_a_real_jvm() {
    let mut w = java("Apart", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Apart.expected"));
}

/// JVMS 5.3.4: a caller and what it calls, or a method and the one it overrides, mean the same classes by the same names.
#[test]
fn loaders_that_share_a_method_or_a_field_must_agree_on_its_classes() {
    let mut all = vec![java("Agrees", Memory::plain())];
    if let Some(m) = machine_25("Agrees") {
        let mut w = World::default();
        w.add(m);
        all.push(w);
    }
    for mut w in all {
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Agrees.expected"));
    }
}

/// JVMS 5.4.3.6. HotSpot throws the error again without its cause; and asks again if it wasn't one of linking.
#[test]
fn a_call_whose_bootstrap_method_failed_throws_that_error_from_then_on() {
    let mut w = java("Unlinked", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Unlinked.expected"));
}

/// The first stands before it reads the class's file; the second goes through it all.
#[test]
fn of_two_threads_that_define_one_class_at_once_the_later_is_told_that_it_is_there() {
    let mut w = two_threads("Rivals", Memory::plain());
    until(&mut w, A, "Rivals$Kid.class");
    w.run_thread(B).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "class java.lang.LinkageError class Rivals$Kid false false\n");
}

#[test]
fn a_program_in_a_jar_with_another_beside_it_gives_a_real_jvms_output() {
    let mut w = java_from("tests/guests/jars/files", "main.jar", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/jars/Main.expected"));
}

/// A path of more than one place is for the JDK's class loader: what a program sees stays as it was. Among it: no frame
/// of a hidden class in a trace, and an array's name that can't be one.
#[test]
fn classes_that_the_jdks_own_loader_finds_give_a_real_jvms_output() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    for (main, expected) in [
        ("Fails", include_str!("../guests/Fails.expected")),
        ("Loads", include_str!("../guests/Loads.expected")),
        ("Walks", include_str!("../guests/Walks.expected")),
    ] {
        let mut w = World::default();
        w.add(java_machine_with("m0", Memory::plain(), &classes, ".,absent.jar", main).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected);
    }
}

#[test]
fn class_files_that_end_too_early_give_a_real_jvms_errors() {
    let mut w = java("Cut", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Cut.expected"));
}

/// `Changed` was compiled against other versions of some classes than it finds.
fn changed(jdk: Image, path: &str) -> String {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/changed");
    let mut w = World::default();
    let (at, path) = if path.is_empty() { (at.join("classes"), None) } else { (at, Some(path)) };
    w.add(java_machine_on(jdk, "m0", Memory::plain(), &at, path, "Changed").unwrap());
    w.run_cooperative(u64::MAX).unwrap();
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
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/changed");
    let mut w = World::default();
    w.add(java_machine("m0", Memory::plain(), &at.join("classes"), "Changed").unwrap());
    w.run_cooperative(u64::MAX).unwrap();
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
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/nulls/classes").join(with);
    let mut w = World::default();
    w.add(java_machine_on(jdk, "m0", Memory::plain(), &at, None, "Nulls").unwrap());
    w.run_cooperative(u64::MAX).unwrap();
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
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/modules/classes");
    let mut m = java_machine_on(jdk, "m0", Memory::plain(), &at, None, "Main").unwrap();
    if opened {
        m.add_option("--add-opens=java.base/java.lang=ALL-UNNAMED").unwrap();
        m.add_option("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED").unwrap();
    }
    let mut w = World::default();
    w.add(m);
    w.run_cooperative(u64::MAX).unwrap();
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

#[test]
fn a_constant_with_half_of_a_character_gives_a_real_jvms_output() {
    let mut w = java("Pairs", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Pairs.expected"));
}

/// A program asks so whether its library is there, as Netty does.
#[test]
fn a_native_method_that_no_library_has_ends_as_in_a_real_jvm() {
    let mut w = java("Natives", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Natives.expected"));
    on_25("Natives", include_str!("../guests/Natives.expected"));
}

/// Which classes are loaded for it, and what a wrong or a missing one leads to.
#[test]
fn a_class_is_verified_before_its_first_use_as_a_real_jvm_does_it() {
    let mut w = java("Verifies", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Verifies.expected"));
    on_25("Verifies", include_str!("../guests/Verifies.expected"));
}

/// An instruction with too little on the stack, or for a local variable that the method doesn't have.
#[test]
fn the_verifier_names_the_first_thing_that_is_wrong_as_a_real_jvm_does() {
    let mut w = java("TooFew", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/TooFew.expected"));
    on_25("TooFew", include_str!("../guests/TooFew.expected"));
}

#[test]
fn each_kind_of_class_has_a_real_jvms_flags_and_what_cant_be_made_its_words() {
    let mut w = java("Kinds", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Kinds.expected"));
    on_25("Kinds", include_str!("../guests/Kinds.expected"));
}

#[test]
fn a_monitor_that_a_thread_waits_to_enter_isnt_listed_and_the_boot_packages_are_there() {
    let mut w = java("Entering", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Entering.expected"));
    on_25("Entering", include_str!("../guests/Entering.expected"));
}

/// `-XX:-BytecodeVerificationRemote`: a class is loaded only when an instruction needs it.
#[test]
fn an_option_switches_verification_off() {
    let mut w = from_the_start(CLASSES, "Verifies", Memory::plain());
    w.machines[0].add_option("-XX:-BytecodeVerificationRemote").unwrap();
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    let said = w.console(0);
    assert!(said.starts_with("Shapes is right, asked for [Shapes, -, -, Base, Left, Unused]\n"), "{said}");
}

/// Libraries ask so for classes that needn't be there. The expected lines are a real JVM's.
#[test]
fn null_is_of_every_type_and_no_class_is_looked_for() {
    for memory in ["plain", "arm"] {
        let mut w = java("OfGone", Memory::named(memory).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/OfGone.expected"), "{memory}");
    }
}

/// By the class where it stands, not by the one whose method it calls. Byte Buddy defines classes as the guest does.
#[test]
fn a_lambda_is_of_the_class_that_makes_it() {
    let mut w = from_the_start(CLASSES, "StandsIn", Memory::plain());
    w.machines[0].add_option("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED").unwrap();
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/StandsIn.expected"));
}

/// Each class that is named there, a program of its own. With a class path the JDK's launcher loads it, else the JVM does.
fn mains(jdk: &Image, class_path: Option<&str>, expected: &str) -> String {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/mains");
    let says = |main: &str| {
        let folder = if class_path.is_some() { at.clone() } else { at.join("classes") };
        let mut w = World::default();
        w.add(java_machine_on(jdk.clone(), "m0", Memory::plain(), &folder, class_path, main).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        format!("== {main}\n{}", w.console(0))
    };
    expected.lines().filter_map(|l| l.strip_prefix("== ")).map(says).collect()
}

#[test]
fn on_a_jdk_25_main_can_be_an_objects_and_without_arguments() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return eprintln!("not run: no JDK 25 at {home}") };
    let expected = include_str!("../guests/mains/Mains.expected");
    assert_eq!(mains(&jdk, None, expected), expected);
    assert_eq!(mains(&jdk, Some("classes"), expected), expected);
}

#[test]
fn a_main_class_that_cant_be_loaded_gives_the_launchers_words() {
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/mains/unloadable");
    let says = |jvm: &str, main: &str| {
        let mut m =
            java_machine_on(Image::of_this_computer().unwrap(), "m0", Memory::plain(), &at, None, main).unwrap();
        m.set_jvm(jvm).unwrap();
        let mut w = World::default();
        w.add(m);
        w.run_cooperative(u64::MAX).unwrap();
        format!("== {main}\n{}", w.console(0))
    };
    for (jvm, expected) in [
        ("hotspot", include_str!("../guests/mains/Unloadable.expected")),
        ("openj9", include_str!("../guests/mains/Unloadable.openj9.expected")),
    ] {
        let names = expected.lines().filter_map(|l| l.strip_prefix("== "));
        assert_eq!(names.map(|c| says(jvm, c)).collect::<String>(), expected);
    }
}

#[test]
fn preview_features_work_if_they_are_enabled_and_are_refused_otherwise() {
    for (main, expected) in [
        ("Previewed", include_str!("../guests/Previewed.expected")),
        ("Tasks", include_str!("../guests/Tasks.expected")),
        ("PreviewedMain", "an object's main in 21\n"),
    ] {
        let mut w = with_previews(main);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected);
    }
    let mut w = java("Previewed", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    let said =
        "java.lang.UnsupportedClassVersionError: Preview features are not enabled for Previewed (class file version \
                65.65535). Try running with '--enable-preview'";
    assert!(w.console(0).contains(said), "{}", w.console(0));
}

#[test]
fn the_preview_features_of_a_jdk_25_give_a_real_jvms_output() {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return eprintln!("not run: no JDK 25 at {home}") };
    let at = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/on25/classes");
    for (main, expected) in [
        ("Joined", include_str!("../guests/on25/Joined.expected")),
        ("Stable", include_str!("../guests/on25/Stable.expected")),
        ("Primitives", include_str!("../guests/on25/Primitives.expected")),
    ] {
        let mut m = java_machine_on(jdk.clone(), "m0", Memory::plain(), &at, None, main).unwrap();
        m.add_option("--enable-preview").unwrap();
        let mut w = World::default();
        w.add(m);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected);
    }
}

/// As the real ones of 21 and 25 do, HotSpot and OpenJ9.
#[test]
fn hotspot_throws_where_a_method_leaves_a_blocks_monitor_locked_and_openj9_keeps_it() {
    let refused = |name: &str| format!("{name} java.lang.IllegalMonitorStateException in {name}\nfalse false\n");
    let hotspot: String = ["returns", "throwsOut", "two"].map(refused).concat();
    let own = "returns 1\ntrue false\nthrowsOut java.lang.IllegalArgumentException: its own in throwsOut\ntrue false\n";
    for (jvm, wanted) in [("hotspot", hotspot), ("openj9", format!("{own}two 2\ntrue true\n"))] {
        let mut w = from_the_start(CLASSES, "OpenMonitors", Memory::plain());
        w.machines[0].set_jvm(jvm).unwrap();
        let mut w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), wanted, "{jvm}");
    }
}

/// `jlink` packs a JDK's files in one of several ways, `zip` with zlib. Of the others the name is told.
#[test]
fn a_jdk_that_jlink_compressed_runs() {
    let home = std::env::var("JAVA_HOME").unwrap_or("/usr/lib/jvm/java-21-openjdk-amd64".into());
    let jlink = Path::new(&home).join("bin/jlink");
    if !jlink.exists() || !Path::new(&home).join("jmods").exists() {
        return eprintln!("not run: no jlink with its modules at {home}");
    }
    // The JDK can be one for another system or processor than this computer's. A Mac gives such a file to a shell, which fails.
    let version = std::process::Command::new(&jlink).arg("--version").output();
    if !version.is_ok_and(|v| v.status.success()) {
        return println!("this computer can't start {}", jlink.display());
    }
    let made = |way: &str| {
        let out = Path::new(env!("CARGO_TARGET_TMPDIR")).join(format!("jdk-{way}-{}", std::process::id()));
        let way = format!("--compress={way}");
        let done = std::process::Command::new(&jlink)
            .args(["--add-modules", "java.base", &way, "--output"])
            .arg(&out)
            .output();
        let done = done.unwrap();
        assert!(done.status.success(), "{}", String::from_utf8_lossy(&done.stdout));
        out
    };
    let zip = made("zip-6");
    let mut w = World::default();
    w.add(determino::drive::started(new_with(&zip.to_string_lossy(), Memory::plain(), "Appends").unwrap()).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Appends.expected"));
    let other = made("1");
    let error = Image::of(&other).unwrap_err();
    assert!(
        error.ends_with("is compressed with compact-cp; determino reads jlink's --compress=zip-0 to zip-9"),
        "{error}"
    );
    [zip, other].iter().for_each(|d| std::fs::remove_dir_all(d).unwrap());
}

/// HotSpot's barrier at the end of a constructor is for `final` fields, and on POWER for `volatile` ones too: there the one of a
/// volatile store comes before the next volatile load.
#[test]
fn on_power_a_constructor_that_stores_a_volatile_field_ends_with_a_barrier() {
    for (memory, jvm, is_there) in
        [("power", "hotspot", true), ("arm", "hotspot", false), ("x86", "hotspot", false), ("power", "openj9", false)]
    {
        let mut m = java_machine("m0", Memory::named(memory).unwrap(), Path::new(CLASSES), "Sound").unwrap();
        m.set_jvm(jvm).unwrap();
        let mut w = World::default();
        w.add(started(m).unwrap());
        // With turns: on x86, one of its threads spins until another has gone on.
        w.run(&Run::default()).unwrap();
        let code = w.code(0, 0, "java/util/concurrent/atomic/AtomicInteger.<init>(I)V").unwrap();
        assert!(code.contains("PutField"), "{code}");
        assert_eq!(code.contains("StoreFence"), is_there, "{memory}, {jvm}: {code}");
    }
}

/// The JVM makes methods of its own, such as one that fills in the trace of an exception. In a program that runs for months it has to
/// use those again: what happens the same way a second time needs no new one.
#[test]
fn what_happens_again_and_again_makes_no_new_methods() {
    for jvm in ["hotspot", "openj9"] {
        let made = |turns: u32| {
            let mut w = from_the_start(CLASSES, "RepeatsEvents", Memory::plain());
            w.machines[0].set_jvm(jvm).unwrap();
            w.machines[0].set_arguments(&[turns.to_string()]);
            let mut w = start(w);
            w.run(&Run::default()).unwrap();
            assert!(w.console(0).starts_with(&format!("{turns} at RepeatsEvents.main")), "{}", w.console(0));
            // What is done at each step looks only at those threads that haven't ended.
            let p = &w.machines[0].processes[0];
            let living: Vec<_> = p.threads.numbers().filter(|t| !p.threads.living(*t).gone).collect();
            assert_eq!(p.living, living);
            assert!(p.threads.ever() > turns + living.len() as u32, "{}", p.threads.ever());
            let of = w.jvm(0, 0).unwrap();
            (of.methods.len(), of.refs.len())
        };
        assert_eq!(made(20), made(10), "{jvm}");
    }
}

/// A server that starts a thread for each request goes on for months. The last threads that have ended are still known.
#[test]
fn threads_that_have_ended_leave_nothing() {
    for name in ["plain", "x86", "jam", "arm", "power"] {
        let left = |threads: u32| {
            let mut w = from_the_start(CLASSES, "StartsMany", Memory::named(name).unwrap());
            w.machines[0].set_arguments(&[threads.to_string()]);
            let mut w = start(w);
            w.run(&Run::default()).unwrap();
            assert_eq!(w.console(0), format!("{threads} TERMINATED true\n"), "{name}");
            let p = &mut w.machines[0].processes[0];
            assert!(p.threads.ever() > threads && p.threads.get(0).is_some());
            assert!(p.threads.get(p.threads.ever() - 1).is_some_and(|t| t.gone));
            p.settle();
            let mut memory = serde_json::to_value(&p.memory).unwrap();
            memory.as_object_mut().unwrap().remove("space").unwrap();
            (p.threads.count(), [memory.to_string().len(), serde_json::to_string(&p.monitors).unwrap().len()])
        };
        let (few, many) = (left(100), left(900));
        assert!(few.0 > 100 && many.0 < 530, "{name}: {few:?} {many:?}");
        assert!((0..2).all(|i| many.1[i] < few.1[i] + 200), "{name}: {few:?} {many:?}");
    }
}

/// A thread's end, `notifyAll` and a list of all threads find their threads by number: what a program sees of them is
/// the same however many Thread objects of ended threads it keeps.
#[test]
fn waking_and_listing_threads_is_the_same_with_many_ended_threads_kept() {
    let said = |ended: u32| {
        let mut w = from_the_start(CLASSES, "WakesMany", Memory::plain());
        w.machines[0].set_arguments(&[ended.to_string()]);
        let mut w = start(w);
        w.run(&Run::default()).unwrap();
        w.console(0)
    };
    let few = said(3);
    let expected = "main RUNNABLE\nwaiter-0 WAITING\nwaiter-2 WAITING\nwaiter-4 WAITING\n\
        waiter-0 is through as number 0\nwaiter-1 is through as number 1\nwaiter-2 is through as number 2\n\
        waiter-4 is through as number 3\nwaiter-3 is through as number 4\nwaiter-5 is through as number 5\n\
        6 are left, and TERMINATED\n";
    assert_eq!(few, expected);
    assert_eq!(said(700), few);
}

/// What only `String.intern` has made the one String of its text goes when nothing else has it: a program that interns
/// other texts for as long as it runs keeps no list of all of them. One that is kept is the constant of a class that
/// is loaded later, and a constant stays.
#[test]
fn interned_strings_that_nothing_keeps_go_with_a_collection() {
    let run = |arguments: &[&str]| {
        let mut w = from_the_start(CLASSES, "InternsMany", Memory::plain());
        w.machines[0].set_arguments(&arguments.iter().map(|a| a.to_string()).collect::<Vec<_>>());
        let mut w = start(w);
        w.run(&Run::default()).unwrap();
        let determino::os::Program::Jvm(j) = &w.machines[0].processes[0].program else { panic!() };
        (w.console(0), j.interned.len(), j.interned.contains_key("later-7"))
    };
    let (said, many, has) = run(&["50000"]);
    assert_eq!(said, "interned 50000 of 488890\ntrue\ntrue\n");
    assert!(has);
    let (said, as_many, _) = run(&["20", "another"]);
    assert_eq!(said, "interned 20 of 130\nfalse\ntrue\n");
    // The second run has a few more: the text that it kept is no constant of the class.
    assert!(many < as_many && as_many < many + 5, "{many} and {as_many}");
}

/// A method's size counts all bytes of its last instruction too, such as the branch at the end of an endless loop.
#[test]
fn a_method_is_as_large_as_its_code_in_the_class_file() {
    let mut w = java("Arithmetic", Memory::plain());
    w.run(&Run::default()).unwrap();
    let determino::os::Program::Jvm(j) = &w.machines[0].processes[0].program else { panic!() };
    let after = |m: &determino::jvm::Method| Some(j.code_size(m) as u64 - *m.bytecode.last()? as u64);
    let after: Vec<_> = j.methods.iter().filter(|m| m.member.is_some()).filter_map(after).collect();
    assert!(after.iter().all(|n| *n > 0), "{after:?}");
    assert!(after.contains(&1) && after.contains(&3), "{after:?}");
}

pub const DEEPER: &str = "100 rounds, 10500 elements\n200 rounds, 41000 elements\n300 rounds, 91500 elements\n";

/// A trace is filled by code that is made for each place a frame can be at, and not for each whole stack: a program
/// that throws from ever new stacks made a method and a dozen references for every one of them.
#[test]
fn traces_of_ever_new_stacks_make_no_new_code() {
    let mut w = start(from_the_start(CLASSES, "Deeper", Memory::plain()));
    let mut after = |lines: usize| {
        while w.console(0).lines().count() < lines {
            assert!(w.run_cooperative(100_000).unwrap() > 0);
        }
        let j = w.jvm(0, 0).unwrap();
        (j.methods.len(), j.refs.len())
    };
    // Not to the end, where the classes for that are loaded.
    let (first, later) = (after(1), after(2));
    assert_eq!(first, later);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), DEEPER);
}

/// The JVM's list of what is at each place in the heap forgets what was collected: in a long run only what is there now counts.
#[test]
fn a_long_run_keeps_nothing_of_what_was_collected() {
    let mut w = from_the_start(CLASSES, "GoesOn", Memory::plain());
    w.machines[0].set_collects(Collects::Always);
    let mut w = start(w);
    let mut goes_on = |most| {
        w.run(&Run { most, ..Run::default() }).unwrap();
        // Long enough for each thread to have its turn, and so to come out of an instruction that takes several steps.
        let mut stood = (0..100).map(|n| {
            w.run(&Run { most: 20_000 + n, ..Run::default() }).unwrap();
            w.step(Step::Collect(0, 0, false)).unwrap()
        });
        assert!(stood.any(|s| s));
        let of = &w.jvm(0, 0).unwrap().owners;
        (of.len() / 512, of.in_memory())
    };
    let (first, before) = goes_on(4_000_000);
    let (all, after) = goes_on(8_000_000);
    assert!(all > first + 50 && after < before + 10, "{first} {before}, {all} {after}");
}
