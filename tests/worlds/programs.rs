//! Programs of all kinds, against what a real JVM printed.

use crate::support::*;
use determino::drive::{started, Run};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::world::{Step, World};

/// A start that is handed out is the start itself, whatever the program, its memory and the disk; but for what came by
/// the steps between.
#[test]
fn a_jvm_started_once_for_all_programs_is_what_each_would_have_started() {
    let mut seen = 0;
    for memory in ["plain", "x86", "arm", "arm-interpreted", "riscv", "power", "power-interpreted", "views", "jam"] {
        for (classes, main) in [
            ("tests/guests/classes", "Hello"),
            ("tests/guests/bytecodes/classes", "Each"),
            ("tests/guests/classes", "Paths"),
        ] {
            let mut own = from_the_start(classes, main, Memory::named(memory).unwrap());
            own.machines[0].disk.with_ext4(8);
            own.machines[0].console = b"before\n".to_vec();
            let given = start(own.clone());
            let (there, steps) = own.run_until_main(MAIN, |_, _| {}).unwrap();
            assert!(there && steps > 1_000_000, "{steps}");
            assert!(given == own, "{memory} {main}");
            seen += 1;
        }
    }
    assert_eq!(seen, 3 * 9);
    // It goes on as one that never stopped there, and what is another machine isn't given that start.
    let mut w = from_the_start("tests/guests/classes", "Orders", Memory::plain());
    let mut same = start(w.clone());
    w.run_cooperative(u64::MAX).unwrap();
    same.run_cooperative(u64::MAX).unwrap();
    assert!(w == same);
    let mut other = from_the_start("tests/guests/classes", "Orders", Memory::plain());
    other.machines[0].set_seed(7);
    let mut own = other.clone();
    own.run_until_main(MAIN, |_, _| {}).unwrap();
    assert!(start(other) == own);
    assert!(started(own.machines.remove(0)).is_err());
}

#[test]
fn hello_world_goes_through_descriptor_one_to_the_worlds_console() {
    let mut w = java("Hello", Memory::plain());
    assert!(w.run_until(MAIN, "write fd 1 \"Hello, world\\n\"").unwrap());
    assert_eq!(w.console(0), "");
    w.must_step(step(MAIN)).unwrap();
    assert_eq!(w.console(0), "Hello, world\n");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.can().unwrap(), []);
}

/// The JDK compares arrays by eight bytes at a time. Its callers for longs and doubles don't look at what that leaves.
#[test]
fn arrays_that_differ_and_powers_of_large_numbers_are_a_real_jvms() {
    let mut w = java("Compared", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Compared.expected"));
}

#[test]
fn numbers_across_others_in_arrays_and_buffers_give_a_real_jvms_output() {
    let mut w = java("Bytes", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Bytes.expected"));
}

#[test]
fn fields_and_elements_are_where_hotspot_has_them() {
    let mut w = java("Layout", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Layout.expected"));
}

/// A record's field that reflection doesn't set, programs that aren't there, what a JVM says of its threads and its time,
/// a write of several buffers, a copy with all that a file has, and addresses of IPv6 on a machine without it.
#[test]
fn small_things_that_libraries_ask_for_give_a_real_jvms_output() {
    let mut w = java("Wants", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Wants.expected"));
    on_25("Wants", include_str!("../guests/Wants.expected"));
}

#[test]
fn formats_locales_time_zones_and_digests_give_a_real_jvms_output() {
    let mut w = java("Formats", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Formats.expected"));
}

#[test]
fn objects_kept_in_a_stream_give_a_real_jvms_output() {
    let mut w = java("Kept", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Kept.expected"));
}

/// Of classes, fields and methods, in class files of several versions.
#[test]
fn a_class_file_whose_flags_contradict_each_other_is_refused_as_by_hotspot() {
    let mut w = java("ClassFlags", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/ClassFlags.expected"));
    on_25("ClassFlags", include_str!("../guests/ClassFlags.expected"));
}

/// Objects made in a loop are evenly apart, their hashes are not.
#[test]
fn a_program_soon_has_an_object_whose_hash_ends_as_it_needs() {
    for seed in [0, 7] {
        let mut w = from_the_start(CLASSES, "Slots", Memory::plain());
        w.machines[0].set_seed(seed);
        w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "always soon\n");
    }
}

#[test]
fn hashes_orders_and_random_bytes_are_the_same_for_a_seed_and_others_for_another() {
    let run = |seed| {
        let mut w = from_the_start(CLASSES, "Orders", Memory::plain());
        w.machines[0].set_seed(seed);
        w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        w.console(0)
    };
    assert_eq!(from_the_start(CLASSES, "Orders", Memory::plain()), {
        let mut w = from_the_start(CLASSES, "Orders", Memory::plain());
        w.machines[0].set_seed(0);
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
fn what_isnt_modelled_stops_by_its_name_when_a_run_comes_to_it() {
    let mut w = java("Launches", Memory::plain());
    // Of a machine without that program Java says so.
    w.machines[0].disk.put("/usr/bin/true", vec![0]).unwrap();
    let there = w.machines[0].disk.find("/usr/bin/true").unwrap();
    let determino::disk::Place::Node(n) = there else { panic!("a file") };
    w.machines[0].disk.set_mode(n, 0o755);
    let e = w.run_cooperative(u64::MAX).unwrap_err();
    assert_eq!(e.0, "not emulated: the program /usr/bin/true, which a process starts");
    assert_eq!(w.console(0), "before\n");
    // The thread still stands there, and the world can be looked at.
    assert!(w.look("threads", 0).unwrap().contains("forkAndExec"));
}

#[test]
fn arithmetic_is_a_real_jvms() {
    let mut w = java("Arithmetic", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    // What OpenJDK 21 printed.
    assert_eq!(w.console(0), include_str!("../guests/Arithmetic.expected"));
}

/// The same on whatever computer this runs: an x86 processor and an ARM one give other bits for 0 / 0.
#[test]
fn a_result_that_isnt_a_number_has_the_bits_that_a_real_jvm_gives_it_on_x86() {
    let mut w = java("Nans", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Nans.expected"));
}

/// As a library built with `-ffast-math` leaves the thread that loads it: numbers next to zero are zero, and a run would differ.
#[cfg(target_arch = "x86_64")]
#[test]
#[allow(deprecated)]
fn a_run_says_so_if_the_processors_floating_point_settings_were_changed() {
    use std::arch::x86_64::{_mm_getcsr, _mm_setcsr};
    let plain = unsafe { _mm_getcsr() };
    // Flush to zero; denormals are zero; round upwards, and downwards.
    for changed in [1 << 15, 1 << 6, 2 << 13, 1 << 13] {
        let mut w = java("Arithmetic", Memory::plain());
        unsafe { _mm_setcsr(plain | changed) };
        let ended = w.run(&Run::default());
        unsafe { _mm_setcsr(plain) };
        assert!(ended.unwrap_err().0.contains("floating-point environment"), "{changed:#x}");
        w.run(&Run { most: 100, ..Run::default() }).unwrap();
    }
}

#[test]
fn the_remainder_by_what_isnt_a_number_has_the_bits_of_a_real_jvm() {
    let mut w = java("Remainders", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Remainders.expected"));
}

#[test]
fn each_bytecode_does_what_a_real_jvm_does_with_it() {
    let mut w = java_from("tests/guests/bytecodes/classes", "Each", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    for (ours, theirs) in w.console(0).lines().zip(include_str!("../guests/bytecodes/Each.expected").lines()) {
        assert_eq!(ours, theirs);
    }
    assert_eq!(w.console(0), include_str!("../guests/bytecodes/Each.expected"));
}

#[test]
fn a_stack_trace_reads_as_a_real_jvms_does() {
    let mut w = java("Traces", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Traces.expected"));
}

#[test]
fn a_step_of_what_isnt_there_is_refused_and_described() {
    let mut w = from_the_start(CLASSES, "Hello", Memory::x86());
    w.must_step(step(MAIN)).unwrap();
    w.must_step(step(MAIN)).unwrap();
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
        w.must_step(step(MAIN)).unwrap();
    }
    let call = "call java/io/PrintStream.println(Ljava/lang/String;)V";
    assert_eq!(linked, ["get java/lang/System.out", "\"Hello, world\"", call]);
}

#[test]
fn walks_of_the_stack_and_traces_of_other_threads_are_a_real_jvms() {
    let mut w = java("Walks", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Walks.expected"));
}

/// Logging libraries ask for it at their start.
#[test]
fn the_classes_that_a_security_manager_sees_on_the_stack_are_a_real_jvms() {
    let mut w = java("Context", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Context.expected"));
    on_25("Context", include_str!("../guests/on25/Context.expected"));
}

#[test]
fn sums_and_compressed_bytes_are_a_real_jvms_also_from_a_world_kept_between_two_calls() {
    let mut w = java("Zips", Memory::plain());
    // Half of the lines: there are streams that have begun.
    while w.console(0).lines().count() < 34 {
        w.must_step(step(MAIN)).unwrap();
    }
    let mut read = World::read(&w.written()).unwrap();
    assert!(read == w);
    // Through a file it is the same.
    let file = std::env::temp_dir().join(format!("half-a-zip-{}.world", std::process::id()));
    w.save(&file).unwrap();
    assert!(World::load(&file).unwrap() == w);
    std::fs::write(&file, "{}").unwrap();
    assert!(World::load(&file).unwrap_err().contains("this version cannot read world in"));
    std::fs::remove_file(&file).unwrap();
    for w in [&mut w, &mut read] {
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Zips.expected"));
    }
}

#[test]
fn the_jdks_logging_gives_a_real_jvms_output() {
    let mut w = java("Logs", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Logs.expected"));
}

/// The frames of the class loader in an error of a class that isn't there, that of a lambda in a dump of all threads and in
/// a walk with hidden frames, and the 32 that there is room for in HotSpot's error of no memory. On a Semeru, whose are
/// different, they are compared with the other programs in `openj9.rs`.
#[test]
fn a_trace_has_the_frames_that_a_real_jvm_shows() {
    let mut w = java("Framed", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Framed.expected"));
    on_25("Framed", include_str!("../guests/Framed.expected"));
}

/// Threads that wait in each way, platform and virtual ones, with the monitors that they have, as text and as JSON.
#[test]
fn a_dump_of_threads_into_a_file_on_25_is_that_of_a_real_jvm() {
    on_25("ThreadDumps", include_str!("../guests/on25/ThreadDumps.expected"));
}

/// Nothing that a management bean has stops the run, and what gives an error is as with a real JVM.
#[test]
fn a_program_reads_all_that_the_management_beans_have() {
    let mut w = java("EachBean", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/EachBean.expected"));
    on_25("EachBean", include_str!("../guests/EachBean.expected"));
}

#[test]
fn a_jdk_25_beside_a_21_each_lays_out_objects_as_its_own_jvm_does() {
    let mut w = java("Layout", Memory::plain());
    let Some(m) = machine_25("Layout") else { return };
    w.add(m);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Layout.expected"));
    assert_eq!(w.console(1), include_str!("../guests/on25/Layout.expected"));
}

#[test]
fn an_object_has_a_header_of_8_bytes_on_a_jdk_25_that_is_asked_for_compact_ones() {
    const OPTION: &str = "-XX:+UseCompactObjectHeaders";
    let Some(mut m) = new_25(Memory::plain(), "Layout") else { return };
    m.add_option(OPTION).unwrap();
    let mut w = World::default();
    w.add(started(m).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/on25/Layout.compact.expected"));
    // A JDK 21 has no such option.
    let home = std::env::var("JAVA_HOME").unwrap();
    let Some(mut m) = new_with(&home, Memory::plain(), "Layout") else { return };
    assert!(m.add_option(OPTION).is_err());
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

/// Arrays by reflection, texts that aren't whole, and casts.
#[test]
fn odd_arrays_names_and_numbers_give_a_real_jvms_output() {
    let mut w = java("Odd", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Odd.expected"));
}

#[test]
fn a_program_is_told_which_processor_its_machine_has() {
    for (memory, name) in
        [("plain", "amd64"), ("x86", "amd64"), ("arm", "aarch64"), ("power", "ppc64le"), ("riscv", "riscv64")]
    {
        let mut w = java("Processor", Memory::named(memory).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), format!("{name}\n"));
    }
}

/// Programs choose by them what they do.
#[test]
fn a_jvm_calls_itself_what_its_jdks_hotspot_does() {
    let mut w = from_the_start(CLASSES, "Whose", Memory::plain());
    w.machines[0].add_option("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED").unwrap();
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    let said = w.console(0);
    let lines: Vec<_> = said.lines().collect();
    let last: Vec<_> = lines[6].splitn(3, ' ').collect();
    assert_eq!(lines[0], "name: OpenJDK 64-Bit Server VM");
    assert_eq!((lines[1], lines[2]), (&*format!("vendor: {}", last[2]), &*format!("version: {}", last[1])));
    assert_eq!(last[0], last[1]);
    assert_eq!(lines[3], "info: mixed mode, sharing");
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

#[test]
fn what_libraries_ask_of_class_files_and_of_the_process_is_answered_as_a_real_jvm_does() {
    const EXPECTED: &str = include_str!("../guests/Told.expected");
    let mut w = java("Told", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), EXPECTED);
    let Some(m) = machine_25("Told") else { return };
    let mut w = World { machines: vec![m], ..World::default() };
    w.run_cooperative(u64::MAX).unwrap();
    // JDK 25 warns of what it will take away, with the place of the class, which is another here.
    let all = w.console(0);
    let without: Vec<_> = all.lines().filter(|l| !l.is_empty() && !l.starts_with("WARNING: ")).collect();
    assert_eq!(without.join("\n") + "\n", EXPECTED);
}

/// The parallel collector sizes the heap by the time that it takes, and has no usual share to keep free.
#[test]
fn options_are_told_by_version_and_collector() {
    let mut w = java("Ratios", Memory::plain());
    w.machines[0].add_option("-XX:+UseParallelGC").unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Ratios.expected"));
    on_25("Ratios", include_str!("../guests/on25/Ratios.expected"));
}

#[test]
fn the_soft_limit_of_the_heap_can_be_set_up_to_the_hard_one() {
    let mut w = java("SoftLimit", Memory::plain());
    ["-Xmx4g", "-XX:+UseG1GC"].iter().for_each(|o| w.machines[0].add_option(o).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/SoftLimit.expected"));
    // How large a region is depends on what was asked for, or on the heap.
    for (options, size) in [
        (&["-Xmx9g"][..], "8388608, ERGONOMIC"),
        (&["-Xmx80g"], "33554432, ERGONOMIC"),
        (&["-XX:G1HeapRegionSize=3m"], "4194304, ERGONOMIC"),
        (&["-XX:G1HeapRegionSize=4m"], "4194304, VM_CREATION"),
        (&["-XX:+UseSerialGC"], "0, DEFAULT"),
    ] {
        let mut w = java("SoftLimit", Memory::plain());
        options.iter().for_each(|o| w.machines[0].add_option(o).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).lines().nth(1), Some(&*format!("G1HeapRegionSize={size}")), "{options:?}");
    }
}

/// The expected lines are a real JVM's, of 21 and of 25, started with `-Djfr.unsupported.vm=true`: what the JDK does itself
/// on a JVM that was built without the recorder.
#[test]
fn who_uses_the_flight_recorder_is_told_that_there_is_none() {
    let mut w = java("Recorder", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Recorder.expected"));
    on_25("Recorder", include_str!("../guests/Recorder.expected"));
}

/// As by a real JVM. By default there is a linker.
#[test]
fn native_code_by_java_lang_foreign_is_refused_where_the_jvm_is_told_to_have_no_linker() {
    let refused = "java.lang.UnsupportedOperationException: Platform does not support native linker\n";
    for (option, said) in [(None, "it has one\n"), (Some("-Djdk.internal.foreign.CABI=UNSUPPORTED"), refused)] {
        let w = from_the_start(CLASSES, "Linkless", Memory::plain());
        for mut m in w.machines.into_iter().chain(new_25(Memory::plain(), "Linkless")) {
            if let Some(o) = option {
                m.add_option(o).unwrap();
            }
            let mut w = World::default();
            w.add(m);
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), said);
        }
    }
}

/// Time goes by for the thread that takes a step, and what is allocated is the maker's.
#[test]
fn how_long_threads_ran_and_what_they_made_is_told_as_by_a_real_jvm() {
    let run = |mut w: World| {
        w.machines[0].counter.pace = 2;
        w.run_cooperative(u64::MAX).unwrap();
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
    w.machines[0].set_arguments(&arguments);
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), expected);
    if let Some(mut m) = new_25(Memory::plain(), "Itself") {
        m.set_arguments(&arguments);
        let mut w = World::default();
        w.add(m);
        let mut w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected);
    }
}

/// `javac --release` reads one, whoever trusts a certificate another, and Eclipse's compiler the third.
#[test]
fn the_jdks_other_files_are_there_as_well() {
    let names = ["release", "lib/ct.sym", "lib/security/cacerts", "lib/jrt-fs.jar"];
    let mut w = from_the_start(CLASSES, "OwnFiles", Memory::plain());
    w.machines[0].set_arguments(&names.map(String::from));
    let jdk = Image::of_this_computer().unwrap();
    let size = |n: &str| std::fs::metadata(jdk.home().join(n)).map_or(-1, |m| m.len() as i64);
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    let expected: String = names.iter().map(|n| format!("{n}: {}\n", size(n))).collect();
    assert_eq!(w.console(0), expected);
}

/// Written and read again; the JDK does that in Java.
#[test]
fn an_image_that_nothing_is_drawn_on_is_as_on_a_real_jvm() {
    let mut w = java("Images", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Images.expected"));
}
