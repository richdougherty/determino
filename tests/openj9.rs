//! Machines whose JVM is OpenJ9. What is expected was printed by a real one, Semeru 17.0.21, 21.0.13 and 25.0.5 (`tests/guests/openj9/build.sh`).

use determino::drive::{java_machine_on, started, Java, Point, Run};
use determino::jvm::compiled::{About, Choice};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::os::Machine;
use determino::world::{Step, World};
use std::collections::BTreeSet;
use std::path::{Path, PathBuf};

fn new(folder: &str, main: &str, quirks: &[(&str, bool)]) -> Machine {
    new_on(Image::of_this_computer().unwrap(), folder, main, quirks)
}

fn new_on(jdk: Image, folder: &str, main: &str, quirks: &[(&str, bool)]) -> Machine {
    let mut m = java_machine_on(jdk, "j9", Memory::plain(), Path::new(folder), None, main).unwrap();
    m.set_jvm("openj9").unwrap();
    quirks.iter().for_each(|(name, on)| m.set_quirk(name, *on).unwrap());
    m
}

fn printed(m: Machine) -> String {
    let mut w = World::default();
    w.add(started(m).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0)
}

fn own(main: &str) -> String {
    std::fs::read_to_string(format!("tests/guests/openj9/{main}.expected")).unwrap()
}

#[test]
fn openj9_words_errors_and_names_itself_its_own_way() {
    let mut m = new("tests/guests/openj9/classes", "Tells", &[]);
    // Without a seed objects are numbered from 1 on.
    m.set_seed(1);
    assert_eq!(printed(m), own("Tells"));
}

/// What a real Semeru 17 does with HotSpot's option for intrinsics: nothing, and it says nothing.
#[test]
fn openj9_does_not_look_at_hotspots_option_for_intrinsics() {
    let mut w = World::default();
    w.add(new("tests/guests/classes", "Hello", &[]));
    let ways = |w: &World| w.jvm(0, 0).unwrap().intrinsics();
    let before = ways(&w);
    w.machines[0].add_option("-XX:DisableIntrinsic=_countPositives,_none").unwrap();
    assert_eq!(ways(&w), before);
}

#[test]
fn openj9_has_one_thread_for_references_and_finalizers_and_its_queues_give_the_oldest_first() {
    assert_eq!(printed(new("tests/guests/openj9/classes", "OneThread", &[])), own("OneThread"));
}

#[test]
fn openj9s_remove_gives_nothing_to_who_comes_second_unless_the_quirk_is_off() {
    assert_eq!(printed(new("tests/guests/openj9/classes", "Removes", &[])), own("Removes"));
    let without = new("tests/guests/openj9/classes", "Removes", &[("openj9-remove-null", false)]);
    assert_eq!(printed(without), "a reference: 1, nothing: 0\n");
}

#[test]
fn a_jvm_has_its_own_quirks_only() {
    let mut m = new("tests/guests/openj9/classes", "Tells", &[]);
    let names: Vec<_> = m.all_quirks().into_iter().map(|q| q.0).collect();
    assert!(names.contains(&"openj9-remove-null") && !names.contains(&"c1-keeps-own-stores"), "{names:?}");
    assert!(m.set_quirk("c1-keeps-own-stores", true).is_err());
    m.set_jvm("hotspot").unwrap();
    assert!(m.set_quirk("openj9-remove-null", true).is_err());
    assert!(m.set_jvm("jikes").is_err());
    let mut m = started(m).unwrap();
    assert!(m.set_jvm("openj9").unwrap_err().contains("has begun"));
}

/// A dump into a file has the names of a Semeru 25's threads and no more, without that of the thread that asks.
#[test]
fn a_dump_of_threads_into_a_file_on_a_semeru_25_is_a_real_ones() {
    let Ok(home) = std::env::var("SEMERU25") else { return eprintln!("not run: no SEMERU25") };
    let m = new_on(Image::of(Path::new(&home)).unwrap(), "tests/guests/classes", "ThreadDumps", &[]);
    assert_eq!(printed(m), include_str!("guests/on25/ThreadDumps.semeru.expected"));
}

/// Without the JDK, `None`.
fn on_25(main: &str) -> Option<Machine> {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    match Image::of(Path::new(&home)) {
        Ok(jdk) => Some(new_on(jdk, "tests/guests/openj9/classes", main, &[])),
        Err(_) => {
            eprintln!("not run: no JDK 25 at {home}");
            None
        }
    }
}

/// On 25 virtual threads wait apart: a notice is for the newest of them that isn't interrupted, and only then for others.
#[test]
fn on_25_a_notice_is_for_the_newest_virtual_thread() {
    if let Some(m) = on_25("Newest") {
        assert_eq!(printed(m), own("Newest"));
    }
}

/// With OpenJ9's own library `wait` goes by another native method. Not run without a Semeru.
#[test]
fn a_virtual_thread_leaves_its_carrier_on_a_semeru_25_where_it_does_on_a_real_one() {
    let Ok(home) = std::env::var("SEMERU25") else {
        eprintln!("not run: no SEMERU25");
        return;
    };
    let on = |folder, main| printed(new_on(Image::of(Path::new(&home)).unwrap(), folder, main, &[]));
    assert_eq!(on("tests/guests/classes", "Pins"), include_str!("guests/Pins-25.expected"));
    assert_eq!(on("tests/guests/openj9/classes", "Newest"), own("Newest"));
}

#[test]
fn on_25_openj9_has_the_same_words_and_the_same_way_with_references() {
    for main in ["Tells", "OneThread", "Removes"] {
        let Some(mut m) = on_25(main) else { return };
        m.set_seed(1);
        assert_eq!(printed(m), own(main), "{main}");
    }
}

/// One world can have both, and a second JVM on a machine is what its first is.
#[test]
fn a_machine_with_openj9_stands_beside_one_with_hotspot() {
    let jdk = Image::of_this_computer().unwrap();
    let classes = Path::new("tests/guests/openj9/classes");
    let hotspot = java_machine_on(jdk, "hs", Memory::plain(), classes, None, "Removes").unwrap();
    let mut w = World::default();
    w.add(started(hotspot).unwrap());
    w.add(started(new("tests/guests/openj9/classes", "Removes", &[])).unwrap());
    let second = Java { main: "Removes", ..Java::default() };
    w.add_jvm(1, &second, true).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "a reference: 1, nothing: 0\n");
    assert_eq!(w.console(1), own("Removes").repeat(2));
}

/// Programs that say something else on HotSpot: errors' words, reflection, monitors that aren't held, a wait that is
/// interrupted, handles of arrays.
#[test]
fn programs_print_on_openj9_what_they_print_on_a_real_one() {
    for main in include_str!("guests/openj9/others.txt").lines() {
        let expected = std::fs::read_to_string(format!("tests/guests/openj9/others/{main}.expected")).unwrap();
        assert_ne!(expected, std::fs::read_to_string(format!("tests/guests/{main}.expected")).unwrap());
        assert_eq!(printed(new("tests/guests/classes", main, &[])), expected, "{main}");
    }
}

/// For a 64-bit ARM processor, with atomic instructions and without, and for POWER OpenJ9 has instructions of its own,
/// in compiled code and in the interpreter. For a processor of 32 bits its instructions aren't here, and it is
/// refused: nobody gets HotSpot's under OpenJ9's name.
#[test]
fn openj9_is_taken_on_arm_and_power_memory_and_refused_on_armv7() {
    let on = |memory: &str| {
        let jdk = Image::of_this_computer().unwrap();
        let folder = Path::new("tests/guests/openj9/classes");
        java_machine_on(jdk, "j9", Memory::named(memory).unwrap(), folder, None, "Tells").unwrap()
    };
    for memory in ["arm", "arm-interpreted", "arm-8.0", "power", "power-interpreted", "x86"] {
        on(memory).set_jvm("openj9").unwrap_or_else(|said| panic!("{memory}: {said}"));
    }
    for memory in ["armv7", "armv7-interpreted"] {
        let said = on(memory).set_jvm("openj9").unwrap_err();
        assert!(said.contains("isn't modelled for a processor of 32 bits"), "{memory}: {said}");
    }
    for memory in ["riscv", "riscv-interpreted", "riscv-mixed"] {
        let said = on(memory).set_jvm("openj9").unwrap_err();
        assert!(said.contains("isn't modelled for RISC-V"), "{memory}: {said}");
    }
}

/// The methods whose frames the first thread has while it goes to the end.
fn frames(w: &mut World) -> BTreeSet<String> {
    let mut found = BTreeSet::new();
    while w.step(Step::Thread(0, 0, 0)).unwrap() {
        let threads = w.look("threads", 0).unwrap();
        let all = threads.lines().filter(|l| l.starts_with("  ") && l.contains("; locals "));
        found.extend(all.map(|l| l.split(" line ").next().unwrap().split(": ").next().unwrap().trim().to_string()));
    }
    found
}

/// The methods that the JVM runs code of its own for when `Uses` goes its second round, but for calculations. `compiled`:
/// all that this round calls was compiled before. `said`: what whoever drives says of an intrinsic before.
fn code_of_its_own(jvm: &str, memory: &str, compiled: bool, said: &str) -> BTreeSet<String> {
    let folder = Path::new("tests/guests/openj9/classes");
    let jdk = Image::of_this_computer().unwrap();
    let mut m = java_machine_on(jdk, "j9", Memory::named(memory).unwrap(), folder, None, "Uses").unwrap();
    m.set_jvm(jvm).unwrap();
    let mut w = World::default();
    w.add(started(m).unwrap());
    let points = vec![(vec![], Point::Method("Uses.again".into()))];
    w.run(&Run { points, ..Run::default() }).unwrap();
    if !said.is_empty() {
        w.must_step(said.parse().unwrap()).unwrap();
    }
    if compiled {
        let called = frames(&mut w.clone());
        let j = w.jvm(0, 0).unwrap();
        let all = (0..).map_while(|m| Some((m, j.name_of(m)?))).filter(|m| called.contains(&m.1));
        for (m, name) in all.collect::<Vec<_>>() {
            // The JVM's own have no bytecode.
            if let Err(e) = w.must_step(Step::Compile(0, 0, m, 0, 0)) {
                assert!(e.to_string().contains("has no bytecode"), "{name}: {e}");
            }
        }
    }
    let found = frames(&mut w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), own("Uses"));
    let own = found.iter().filter_map(|f| f.strip_suffix(" intrinsic"));
    let own = own.map(|f| f.split('(').next().unwrap().rsplit('/').next().unwrap().to_string());
    own.filter(|f| !["Math.", "Long.", "Integer."].iter().any(|c| f.starts_with(c))).collect()
}

/// Its interpreter runs the JDK's Java code. Its compiled code has some of its own, not the same on each processor, and for
/// other methods than HotSpot.
#[test]
fn openj9_has_code_of_its_own_in_compiled_code_only_and_by_the_processor() {
    let everywhere = [
        "ArraysSupport.vectorizedMismatch",
        "StringLatin1.compareTo",
        "StringLatin1.indexOf",
        "StringLatin1.indexOfChar",
        "StringLatin1.inflate",
        "StringUTF16.indexOfCharUnsafe",
    ];
    // On x86 the JDK's code of `countPositives` is taken into its caller here.
    let (hash, text) = ("ArraysSupport.vectorizedHashCode", "StringUTF16.indexOfUnsafe");
    let (sum, positives) = ("CRC32C.updateBytes", "StringCoding.countPositives");
    for (memory, more) in
        [("plain", &[hash, text][..]), ("arm", &[text, sum, positives]), ("power", &[hash, sum, positives])]
    {
        let expected: BTreeSet<_> = everywhere.iter().chain(more).map(|m| m.to_string()).collect();
        assert_eq!(code_of_its_own("openj9", memory, true, ""), expected, "{memory}");
        assert_eq!(code_of_its_own("openj9", memory, false, ""), BTreeSet::new(), "{memory}");
    }
}

/// Whoever drives can have fewer steps, or the Java code everywhere.
#[test]
fn what_is_said_of_an_intrinsic_counts_with_openj9_too() {
    let has = |compiled, said: &str| code_of_its_own("openj9", "plain", compiled, said);
    let all = has(false, "intrinsic 0/0/all/element");
    for name in ["Arrays.equals", "ArraysSupport.vectorizedHashCode", "CRC32C.updateBytes", "StringLatin1.indexOf"] {
        assert!(all.contains(name), "{name} of {all:?}");
    }
    assert_eq!(has(true, "intrinsic 0/0/all/off"), BTreeSet::new());
    let but_one = has(true, "intrinsic 0/0/UseVectorizedHashCodeIntrinsic/off");
    assert!(!but_one.contains("ArraysSupport.vectorizedHashCode") && but_one.contains("StringLatin1.indexOf"));
}

#[test]
fn a_machine_tells_how_openj9_does_each_intrinsic_and_takes_that_back() {
    let world = |jvm: &str| {
        let mut m = new("tests/guests/openj9/classes", "Uses", &[]);
        m.set_jvm(jvm).unwrap();
        let mut w = World::default();
        w.add(started(m).unwrap());
        w
    };
    let how = |w: &World, name: &str| w.jvm(0, 0).unwrap().intrinsics().into_iter().find(|i| i.0 == name).unwrap().1;
    let mut w = world("openj9");
    let own = w.jvm(0, 0).unwrap().intrinsics();
    for (name, is) in [
        ("UseVectorizedMismatchIntrinsic", "compiled"),
        ("_countPositives", "compiled"),
        // OpenSSL does the first in an IBM Semeru, and Java the second.
        ("UseSHA256Intrinsics", "element"),
        ("UseSHA3Intrinsics", "off"),
        ("UseCRC32CIntrinsics", "off"),
        ("SpecialStringEquals", "off"),
        ("java.lang.String.equals", "off"),
        ("UseCRC32Intrinsics", "element"),
        ("_arraycopy", "element"),
    ] {
        assert_eq!(how(&w, name), is, "{name}");
    }
    w.must_step("intrinsic 0/0/all/element".parse().unwrap()).unwrap();
    assert_eq!(how(&w, "UseSHA3Intrinsics"), "element");
    // As the Python package puts it back.
    for (name, was) in &own {
        if how(&w, name) != *was {
            w.must_step(format!("intrinsic 0/0/{name}/{was}").parse().unwrap()).unwrap();
        }
    }
    assert_eq!(w.jvm(0, 0).unwrap().intrinsics(), own);
    // Or all at once.
    w.must_step("intrinsic 0/0/all/whole".parse().unwrap()).unwrap();
    w.must_step("intrinsic 0/0/all/off".parse().unwrap()).unwrap();
    w.must_step("intrinsic 0/0/all/compiled".parse().unwrap()).unwrap();
    assert_eq!(w.jvm(0, 0).unwrap().intrinsics(), own);
    // It has none for that, and HotSpot has none that only compiled code has.
    assert!(!w.step("intrinsic 0/0/UseSHA3Intrinsics/compiled".parse().unwrap()).unwrap());
    for name in ["_countPositives", "all"] {
        let step = format!("intrinsic 0/0/{name}/compiled").parse().unwrap();
        assert!(!world("hotspot").step(step).unwrap(), "{name}");
    }
}

/// Texts, arrays and numbers with the JDK's Java code, and with all the code that is here for its methods.
#[test]
fn openj9_gives_a_real_jvms_results_by_java_and_by_code_of_its_own() {
    for main in ["Scans", "Compared", "Coders"] {
        let expected = std::fs::read_to_string(format!("tests/guests/{main}.expected")).unwrap();
        for way in ["", "element"] {
            let mut w = World::default();
            w.add(started(new("tests/guests/classes", main, &[])).unwrap());
            if !way.is_empty() {
                w.must_step(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
            }
            w.run_cooperative(u64::MAX).unwrap();
            let said = w.console(0);
            let differ = said.lines().zip(expected.lines()).find(|(is, should)| is != should);
            assert_eq!((differ, said.lines().count()), (None, expected.lines().count()), "{main}, {way}");
        }
    }
}

/// Programs whose output on a real Semeru hangs on the computer it was made on (its memory, its network buffers, the names of
/// its folders, its disk, who runs it) or that differ in what docs/reference/emulated/openj9.md lists: digests by OpenSSL,
/// constraints of a loader that is gone. And those that need arguments or options, or are about HotSpot's options.
const NOT_COMPARED: [&str; 19] = [
    "Agrees",
    "Curves",
    "Digests",
    "Edges",
    "Generic",
    "Handles",
    "Heaps",
    "InTwoWords",
    "KeptApart",
    "Limits",
    "Loaders",
    "Names",
    "Queued",
    "Rooms",
    "Spent",
    "Terminals",
    "Uncompact",
    "Unprivileged",
    "Watches",
];

/// Compiled with the preview features of 21.
const PREVIEWS: [&str; 3] = ["Previewed", "Scoped", "Tasks"];

/// On 25 these say other line numbers or names.
const ON_21_ONLY: [&str; 18] = [
    "Carried",
    "ClassNames",
    "Context",
    "Described",
    "Fails",
    "Hides",
    "Listed",
    "Loads",
    "OverSix",
    "Pins",
    "Privileges",
    "Reflects",
    "Sockets",
    "Told",
    "Walks",
    "Web",
    "Watches",
    "Zips",
];

/// One part in `parts` of the programs, on a machine whose JDK is a Semeru: OpenJ9 with its own class library. Not run
/// without one, whose folder the environment tells.
fn programs_print_on_a_semeru(version: u32, part: usize, parts: usize) {
    let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
        eprintln!("not run: no SEMERU{version}");
        return;
    };
    let guests = Path::new("tests/guests");
    let mut all: Vec<PathBuf> = guests.read_dir().unwrap().map(|e| e.unwrap().path()).collect();
    all.retain(|p| p.extension().is_some_and(|e| e == "expected"));
    all.sort();
    let mut wrong = vec![];
    for path in all.iter().skip(part).step_by(parts) {
        let main = path.file_stem().unwrap().to_str().unwrap();
        if main.contains('-')
            || NOT_COMPARED.contains(&main)
            || version > 21 && (ON_21_ONLY.contains(&main) || PREVIEWS.contains(&main))
        {
            continue;
        }
        let file = format!("{main}.expected");
        let from = [guests.join("openj9/semeru").join(&file), guests.join("openj9/others").join(&file), path.clone()];
        let expected = std::fs::read_to_string(from.iter().find(|p| p.exists()).unwrap()).unwrap();
        let jdk = Image::of(Path::new(&home)).unwrap();
        let mut w = World::default();
        let mut m = new_on(jdk, "tests/guests/classes", main, &[]);
        if PREVIEWS.contains(&main) {
            m.add_option("--enable-preview").unwrap();
        }
        if main == "GroupsOfSix" {
            m.set_ipv6();
        }
        if main == "Huge" {
            m.add_option("-Xmx31g").unwrap();
        }
        w.add(started(m).unwrap());
        if main == "OpenLimit" {
            w.step(Step::OpenFiles(0, 64)).unwrap();
        }
        let ended = w.run(&Run::default());
        let said = w.console(0);
        if ended.is_err() || said != expected {
            let differ = said.lines().zip(expected.lines()).find(|(is, should)| is != should);
            wrong.push(format!("{main}: {:?}, {differ:?}", ended.err()));
        }
    }
    assert!(wrong.is_empty(), "{}", wrong.join("\n"));
}

/// It takes HotSpot's option for that, and does nothing about it.
#[test]
fn a_semeru_verifies_whatever_hotspots_option_says() {
    for version in [21, 25] {
        let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
            eprintln!("not run: no SEMERU{version}");
            continue;
        };
        let mut m = new_on(Image::of(Path::new(&home)).unwrap(), "tests/guests/classes", "MadeFiles", &[]);
        m.add_option("-XX:-BytecodeVerificationRemote").unwrap();
        assert_eq!(printed(m), include_str!("guests/openj9/semeru/MadeFiles.expected"), "{version}");
    }
}

/// With a heap that can be full, too: then the thread for references and finalizers is there from the start. Not run without
/// a Semeru.
#[test]
fn a_semeru_with_a_heap_limit_hands_over_references_and_finalizes() {
    for version in [21, 25] {
        let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
            eprintln!("not run: no SEMERU{version}");
            continue;
        };
        let mut m = new_on(Image::of(Path::new(&home)).unwrap(), "tests/guests/classes", "Reclaims", &[]);
        m.add_option("-Xmx256m").unwrap();
        assert_eq!(printed(m), include_str!("guests/Reclaims.expected"), "{version}");
    }
}

/// Guests in `each`, compiled for 17 and later: the JVM's own errors with their traces, what was null, odd names of classes,
/// and what is left for a later park. Not run without a Semeru.
#[test]
fn each_version_of_semeru_words_errors_and_parks_as_a_real_one() {
    for version in ["17", "21", "25"] {
        let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
            eprintln!("not run: no SEMERU{version}");
            continue;
        };
        let jdk = Image::of(Path::new(&home)).unwrap();
        for main in ["Lookups", "Permission", "Causes", "Refuses"] {
            let said = printed(new_on(jdk.clone(), "tests/guests/openj9/each/classes", main, &[]));
            let real = std::fs::read_to_string(format!("tests/guests/openj9/each/{main}-{version}.expected")).unwrap();
            assert_eq!(said, real, "{main} on {version}");
        }
    }
}

/// With HotSpot's class library too: an interrupt that was cleared lets a later park of OpenJ9 wait, and one of HotSpot pass.
#[test]
fn an_interrupt_leaves_a_permit_to_park_on_hotspot_only() {
    let folder = "tests/guests/openj9/each/classes";
    let real = std::fs::read_to_string("tests/guests/openj9/each/Permission-21.expected").unwrap();
    assert_eq!(printed(new(folder, "Permission", &[])), real);
    let jdk = Image::of_this_computer().unwrap();
    let said = printed(java_machine_on(jdk, "m0", Memory::plain(), Path::new(folder), None, "Permission").unwrap());
    assert!(said.starts_with("after an interrupt that was cleared: passes\n"), "{said}");
    assert!(said.contains("after a wait that was interrupted: passes\n"), "{said}");
}

#[test]
fn what_was_null_is_said_in_openj9s_words() {
    let Ok(home) = std::env::var("SEMERU21") else { return eprintln!("not run: no SEMERU21") };
    for with in ["names", "plain"] {
        let jdk = Image::of(Path::new(&home)).unwrap();
        let said = printed(new_on(jdk, &format!("tests/guests/nulls/classes/{with}"), "Nulls", &[]));
        assert_eq!(said, std::fs::read_to_string(format!("tests/guests/nulls/{with}.expectedj9")).unwrap());
    }
}

/// The guests of `worlds/earlier.rs`. Some print what HotSpot doesn't. Not run without a Semeru 17.
#[test]
fn programs_print_on_a_semeru_17_what_they_print_on_a_real_one() {
    let Ok(home) = std::env::var("SEMERU17") else { return eprintln!("not run: no SEMERU17") };
    let jdk = Image::of(Path::new(&home)).unwrap();
    let guests = Path::new("tests/guests/earlier");
    let same =
        ["CalledByReflection", "Formats", "Hello", "Kept", "Lambdas", "Locks", "Paths", "States", "StrictSums", "Zips"];
    let own = ["FusedNans", "InvokedBoxes", "Naps", "Owners", "Reflects", "Stops", "Vars"]
        .map(|main| (main, guests.join("on-openj9")));
    for (main, at) in same.map(|main| (main, guests.to_path_buf())).into_iter().chain(own) {
        let mut w = World::default();
        w.add(started(new_on(jdk.clone(), "tests/guests/earlier/classes", main, &[])).unwrap());
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), std::fs::read_to_string(at.join(format!("{main}.expected"))).unwrap(), "{main}");
    }
}

/// Each field and the first element of each kind of array: OpenJ9 has 4 bytes before an object's fields, with the word of its
/// monitor among them, and 8 before an array's elements. Where a class of the library has its fields depends on its version. Not run without a Semeru.
#[test]
fn fields_and_elements_are_where_a_real_semeru_has_them() {
    for version in ["17", "21", "25"] {
        let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
            eprintln!("not run: no SEMERU{version}");
            continue;
        };
        let folder = if version == "17" { "tests/guests/openj9/each/classes" } else { "tests/guests/openj9/classes" };
        let m = new_on(Image::of(Path::new(&home)).unwrap(), folder, "Places", &[]);
        let said = printed(m);
        // 25 warns of the methods that tell it.
        let said: Vec<_> = said.lines().filter(|l| !l.starts_with("WARNING")).collect();
        assert_eq!(said.join("\n") + "\n", own(&format!("Places-{version}")));
    }
    // With this policy an array says where its elements are, and offsets count from there, as printed by a real one.
    let mut m = new("tests/guests/openj9/classes", "Places", &[]);
    m.add_option("-Xgcpolicy:balanced").unwrap();
    let said = printed(m);
    assert_eq!(said.matches(" from 0 by ").count(), 10, "{said}");
}

const POLICIES: [&str; 6] = ["gencon", "optthruput", "optavgpause", "balanced", "metronome", "nogc"];

/// Without a policy it is the first one.
fn pools(jdk: Image, policy: &str, is_told: bool) -> String {
    printed_with("Pools", jdk, policy, is_told)
}

fn printed_with(main: &str, jdk: Image, policy: &str, is_told: bool) -> String {
    let mut m = new_on(jdk, "tests/guests/classes", main, &[]);
    if is_told {
        m.add_option(&format!("-Xgcpolicy:{policy}")).unwrap();
    }
    printed(m)
}

fn real_pools(version: u32, policy: &str) -> String {
    std::fs::read_to_string(format!("tests/guests/pools/semeru-{version}-{policy}.expected")).unwrap()
}

/// Under HotSpot's class library the beans come in another order, and one of its messages is another.
#[test]
fn the_beans_have_openj9s_pools_and_collections_with_hotspots_library_too() {
    let lines = |text: &str| -> BTreeSet<String> {
        text.lines().filter(|l| l.contains(": ") && !l.starts_with("java.lang.")).map(String::from).collect()
    };
    for policy in POLICIES {
        let said = pools(Image::of_this_computer().unwrap(), policy, true);
        assert_eq!(lines(&said), lines(&real_pools(21, policy)), "{policy}");
    }
}

#[test]
fn a_semerus_beans_tell_of_the_pools_and_collections_of_the_chosen_policy() {
    for version in [21, 25] {
        let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
            eprintln!("not run: no SEMERU{version}");
            continue;
        };
        let jdk = Image::of(Path::new(&home)).unwrap();
        for policy in POLICIES {
            assert_eq!(pools(jdk.clone(), policy, true), real_pools(version, policy), "{version}, {policy}");
        }
        assert_eq!(pools(jdk, "gencon", false), real_pools(version, "gencon"), "{version}");
    }
}

#[test]
fn a_semeru_tells_of_collections_and_passed_limits_as_a_real_one() {
    for version in [21, 25] {
        let Ok(home) = std::env::var(format!("SEMERU{version}")) else {
            eprintln!("not run: no SEMERU{version}");
            continue;
        };
        let jdk = Image::of(Path::new(&home)).unwrap();
        for policy in ["optthruput", "optavgpause", "balanced"] {
            let real = std::fs::read_to_string(format!("tests/guests/notices/semeru-{version}-{policy}.expected"));
            let said = printed_with("CollectionNotices", jdk.clone(), policy, true);
            assert_eq!(said, real.unwrap(), "{version}, {policy}");
        }
    }
}

/// HotSpot's class library has its own thread for this, and OpenJ9 its own causes and times to compare.
#[test]
fn openj9_tells_of_collections_with_hotspots_library_too() {
    let said = printed_with("CollectionNotices", Image::of_this_computer().unwrap(), "optthruput", true);
    let count = |what: &str| said.lines().filter(|l| l.contains(what)).count();
    assert_eq!(count("global, end of major GC, Java code has requested a System.gc(), "), 14, "{said}");
    assert_eq!(count("Memory usage exceeds usage threshold, tenured-SOA, "), 2, "{said}");
    assert_eq!(count("Memory usage exceeds collection usage threshold, tenured-SOA, "), 1, "{said}");
    assert_eq!(count(" by Notification Thread true 9 system"), 17, "{said}");
}

#[test]
fn programs_print_on_a_semeru_21_what_they_print_on_a_real_one() {
    programs_print_on_a_semeru(21, 0, 2);
}

#[test]
fn more_programs_print_on_a_semeru_21_what_they_print_on_a_real_one() {
    programs_print_on_a_semeru(21, 1, 2);
}

#[test]
fn programs_print_on_a_semeru_25_what_they_print_on_a_real_one() {
    programs_print_on_a_semeru(25, 0, 2);
}

#[test]
fn more_programs_print_on_a_semeru_25_what_they_print_on_a_real_one() {
    programs_print_on_a_semeru(25, 1, 2);
}

#[test]
fn openj9s_compiled_code_says_nothing_of_an_index_that_isnt_there() {
    let mut w = World::default();
    w.add(started(new("tests/guests/openj9/classes", "Bounds", &[])).unwrap());
    let points = vec![(vec![], Point::Line("Bounds".into(), 37))];
    w.run(&Run { points, ..Run::default() }).unwrap();
    let j = w.jvm(0, 0).unwrap();
    let all = (0..).map_while(|m| Some((m, j.name_of(m)?)));
    let all: Vec<_> = all
        .filter(|m| ["gets", "puts", "copies", "at"].iter().any(|n| m.1.starts_with(&format!("Bounds.{n}("))))
        .collect();
    assert_eq!(all.len(), 4, "{all:?}");
    for (m, _) in all {
        w.must_step(Step::Compile(0, 0, m, 0, 0)).unwrap();
    }
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), own("Bounds"));
}

/// For each method, whether OpenJ9's compiler takes the monitor of its object, from the trees of a real Semeru 21 and 25 at the
/// level hot. See `Stays.java`.
const STAYS: [(&str, bool); 25] = [
    ("plain", false),
    ("call", false),
    ("callWithin", false),
    ("throwsWithin", false),
    ("takenInAfter", true),
    ("takenInAfterCall", true),
    ("takenInBefore", false),
    ("takenInWithin", true),
    ("unusedAfter", true),
    ("another", true),
    ("stored", false),
    ("inEachTurn", true),
    ("beforeLoop", false),
    ("once", false),
    ("twice", true),
    ("notNeeded", false),
    ("nested", false),
    ("gives", true),
    ("array", false),
    ("arrayAt", false),
    ("arrayOfAny", true),
    ("arrayAfter", true),
    ("arrayInTurns", false),
    ("arrayTooLong", true),
    ("leaves", true),
];

/// Compiled in every way that leaves its object where it is or not, the method prints the same: also if a call throws while
/// a monitor that was left out would be held.
#[test]
fn openj9_leaves_out_the_monitor_of_an_object_that_no_guard_needs() {
    let mut w = World::default();
    w.add(started(new("tests/guests/openj9/classes", "Stays", &[])).unwrap());
    while w.console(0).lines().count() < 2 {
        w.run_cooperative(1000).unwrap();
    }
    assert_eq!(w.console(0).lines().count(), 2);
    let mut wrong = vec![];
    for (name, takes) in STAYS {
        let m = w.jvm(0, 0).unwrap().method_named(&format!("Stays.{name}(I)I")).unwrap();
        // Nothing else is taken in that makes an object, as on the real one.
        let free =
            |c: &Choice| c.about == About::Object || c.about == About::Nested && c.what.contains("takenInAfter(");
        let mut least = usize::MAX;
        for n in w.compile_variants((0, 0), m, 0, free, 100).unwrap() {
            let mut w = w.clone();
            w.must_step(Step::Compile(0, 0, m, 0, n)).unwrap();
            let code = w.code(0, 0, &format!("Stays.{name}(I)I")).unwrap();
            let code = &code[code.find("compiled from").unwrap()..];
            if std::env::var("SHOW").is_ok_and(|s| s == name) {
                println!("{code}");
            }
            // Ways out enter it as well, but only what took it leaves it.
            least = least.min(code.matches(" Leave\n").count());
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), own("Stays"), "{name} with {n}:\n{code}");
        }
        if (least > 0) != takes {
            wrong.push((name, least));
        }
    }
    assert!(wrong.is_empty(), "{wrong:?}");
}

/// Which calls of itself OpenJ9's compiler makes a loop of, from the trees of a real Semeru 21 and 25 at the level warm. A
/// real one does it in `sum` too, which adds to what the call gives. See `Again.java`.
const LOOPS: [(&str, usize); 23] = [
    ("fact(I)I", 0),
    ("fib(I)I", 0),
    ("even(I)I", 0),
    ("tail(II)I", 1),
    ("wide(JID)J", 1),
    ("swap(III)V", 1),
    ("arms(I)I", 2),
    ("looped(I)I", 1),
    ("walk()I", 1),
    ("other(LAgain;I)I", 1),
    ("last(I)I", 1),
    ("nothing(I)Ljava/lang/Object;", 1),
    ("depth(I)I", 1),
    ("is(I)Z", 0),
    ("small(I)B", 0),
    ("stored(I)I", 0),
    ("either(I)I", 0),
    ("over(I)I", 0),
    ("right(I)I", 0),
    ("locked(I)I", 0),
    ("handles(I)I", 0),
    ("sum(I)I", 0),
    ("odd(I)I", 0),
];

/// Of a method that calls itself OpenJ9's compiler makes a loop, or takes it in, twice at most, one in the other. However it
/// does that, the program prints the same, but for the length of a trace: a loop has one frame.
#[test]
fn openj9_makes_a_loop_of_a_method_that_calls_itself_last() {
    let mut w = World::default();
    w.add(started(new("tests/guests/openj9/classes", "Again", &[])).unwrap());
    while !w.console(0).contains('\n') {
        w.run_cooperative(1000).unwrap();
    }
    assert_eq!(w.console(0).lines().count(), 1);
    // Its own, not what a trace is made with.
    let nested =
        |c: &Choice| [About::Nested, About::Recursion].contains(&c.about) && !c.what.contains("java/lang/Throwable");
    let taken = |w: &World, m: u32| -> Vec<Choice> {
        let of = w.jvm(0, 0).unwrap().compiled_of(m).next().unwrap().1;
        of.choices.iter().filter(|c| nested(c) && c.taken > 0).cloned().collect()
    };
    let mut wrong = vec![];
    for (name, loops) in LOOPS {
        let name = format!("Again.{name}");
        let m = w.jvm(0, 0).unwrap().method_named(&name).unwrap();
        let (mut most, mut deepest, mut calls) = (0, 0, 0);
        for n in w.compile_variants((0, 0), m, 0, nested, 200).unwrap() {
            let mut w = w.clone();
            w.must_step(Step::Compile(0, 0, m, 0, n)).unwrap();
            let taken = taken(&w, m);
            let back = taken.iter().filter(|c| c.what.ends_with(" by going back")).count();
            (most, deepest) = (most.max(back), deepest.max(taken.len() - back));
            let code = w.code(0, 0, &name).unwrap();
            // Not where it tells of the choices.
            let is_call = |l: &&str| l.contains("call Again.") && !l.contains(" of 2: ");
            calls = calls.max(code[code.find("compiled from").unwrap()..].lines().filter(is_call).count());
            w.run_cooperative(u64::MAX).unwrap();
            let expected = own("Again");
            let expected =
                if name.contains("depth") && back > 0 { expected.replace("\n7\n", "\n2\n") } else { expected };
            assert_eq!(w.console(0), expected, "{name} with {n}:\n{}", w.code(0, 0, &name).unwrap());
        }
        if most != loops {
            wrong.push((name.clone(), most));
        }
        match name.as_str() {
            "Again.fact(I)I" => assert_eq!(deepest, 2),
            // Two calls, two in each of these, and two in each of those, which stay.
            "Again.fib(I)I" => assert_eq!(calls, 8),
            _ => {}
        }
    }
    assert!(wrong.is_empty(), "{wrong:?}");
}

/// It knows `IOT`, and not the other names that only HotSpot has; the output is a real one's.
#[test]
fn openj9_has_names_of_its_own_for_signals() {
    let mut w = World::default();
    w.add(started(new("tests/guests/classes", "Signals", &[])).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    let said = "SIGALRM 14 in SIGALRM handler true system 10
Signal already used by VM or OS: SIGKILL
Signal already used by VM or OS: SIGSEGV
Unknown signal: NONE
Unknown signal: PWR
Unknown signal: STKFLT
Unknown signal: INFO
Unknown signal: EMT
IOT 6
Unknown signal: CLD
assertions: false
hook
";
    assert_eq!(w.console(0), said);
    assert_eq!(w.machines[0].processes[0].ended, Some(143));
}

/// The frames of a walk and the elements of a trace are made by code for each place a frame can be at, and not for
/// each whole stack: walks of ever new stacks made a method for every one of them. With OpenJ9's own library, whose
/// walks the JVM fills in. Not run without a Semeru.
#[test]
fn walks_and_traces_of_ever_new_stacks_make_no_new_code_on_a_semeru() {
    let Ok(home) = std::env::var("SEMERU17") else { return eprintln!("not run: no SEMERU17") };
    let mut w = World::default();
    let jdk = Image::of(Path::new(&home)).unwrap();
    w.add(started(new_on(jdk, "tests/guests/classes", "Deeper", &[])).unwrap());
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
    assert_eq!(w.console(0), "100 rounds, 10500 elements\n200 rounds, 41000 elements\n300 rounds, 91500 elements\n");
}
