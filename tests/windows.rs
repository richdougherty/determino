//! A machine with Windows 11: the class files of a JDK for it, and its kernel's own ways. JDK21_WINDOWS and JDK25_WINDOWS
//! say where such JDKs are (the directory with `lib/modules`); without them these tests do nothing but say so.

use determino::drive::{java_machine, java_machine_on, started, Run};
use determino::guest::Request;
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::os::system::System;
use determino::world::{Step, World};
use std::path::Path;

const MAIN: Step = Step::Thread(0, 0, 0);

fn image(variable: &str) -> Option<Image> {
    match std::env::var(variable) {
        Ok(home) => Some(Image::of(Path::new(&home)).unwrap()),
        Err(_) => {
            eprintln!("not run: {variable} doesn't say where a JDK for Windows is");
            None
        }
    }
}

/// Worlds of one machine for each of the JDKs that are here. The JVM has started.
fn windows(main: &str, arguments: &[&str]) -> Vec<World> {
    let jdks = ["JDK21_WINDOWS", "JDK25_WINDOWS"].into_iter().filter_map(image);
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let world = |jdk| {
        let mut m = java_machine_on(jdk, "win", Memory::plain(), &classes, None, main).unwrap();
        m.set_arguments(&arguments.iter().map(|a| a.to_string()).collect::<Vec<_>>());
        let mut w = World::default();
        w.add(started(m).unwrap());
        assert_eq!(w.machines[0].system, System::Windows);
        w
    };
    jdks.map(world).collect()
}

/// What stands in `onwindows` if there is something, or as Linux's JDK prints it; with these words in place of those.
fn gives(main: &str, arguments: &[&str], changes: &[(&str, &str)]) {
    for mut w in windows(main, arguments) {
        let is_25 = w.jvm(0, 0).unwrap().version.0 == 25;
        let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests");
        let of_25 = ["onwindows/on25", "onwindows", "on25", ""];
        let files = if is_25 { &of_25[..] } else { &["onwindows", ""] };
        let mut files = files.iter().map(|d| guests.join(d).join(format!("{main}.expected")));
        let mut expected = std::fs::read_to_string(files.find(|f| f.exists()).unwrap()).unwrap();
        for (theirs, ours) in changes {
            assert!(expected.contains(theirs), "{theirs}");
            expected = expected.replace(theirs, ours);
        }
        w.run_cooperative(u64::MAX).unwrap();
        let got = w.console(0);
        let (got, expected): (Vec<_>, Vec<_>) = (got.lines().collect(), expected.lines().collect());
        for (g, e) in got.iter().zip(&expected) {
            assert_eq!(g, e, "{main}");
        }
        assert_eq!(got.len(), expected.len(), "{main}");
    }
}

#[test]
fn files_of_the_jdk_have_real_paths() {
    gives("JdkPaths", &[], &[]);
}

/// Not held against a real Windows, whose limit is far off: the words are those of Windows for files (4) and of the JDK for
/// sockets (WSAEMFILE).
#[test]
fn on_windows_a_process_with_as_much_open_as_it_may_is_told_so_in_other_words_for_sockets() {
    for mut w in windows("OpenLimit", &["full"]) {
        w.must_step("open-files 0/64".parse().unwrap()).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        let said = w.console(0).replace("\r\n", "\n");
        println!("{said}");
        assert!(
            said.contains("  FileInputStream: java.io.FileNotFoundException: FILE (The system cannot open the file)")
        );
        assert!(said.contains("  SocketChannel: java.net.SocketException: Too many open files"));
        assert!(said.contains("  made a file: false\nclosed\n  FileInputStream: opened"));
    }
}

/// By Microsoft's pages, that a close which waited in vain resets the connection. Seen on a Windows 11: a channel that never
/// waits can't be closed so, and the other end never hears of it.
#[test]
fn on_windows_a_close_with_a_linger_time_ends_in_a_reset_or_is_refused() {
    gives("Lingers", &[], &[]);
}

/// Its listeners have a backlog of one, which its one connection fills and still gets through.
#[test]
fn on_windows_nothing_shows_where_an_urgent_byte_was() {
    gives("Urgent", &[], &[]);
}

/// Each line is one that a real JVM printed on Windows 11.
#[test]
fn with_ipv6_who_hears_whom_and_what_is_said_if_not_is_as_on_windows() {
    for jdk in ["JDK21_WINDOWS", "JDK25_WINDOWS"].into_iter().filter_map(image) {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut m = java_machine_on(jdk, "win", Memory::plain(), &classes, None, "BothKinds").unwrap();
        m.set_ipv6();
        let mut w = World::default();
        w.add(started(m).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).replace("\r\n", "\n"), include_str!("guests/onwindows/BothKinds.expected"));
    }
}

/// Each line is one that a real JVM printed on a Windows Server 2025, as an administrator.
#[test]
fn what_is_done_to_links_and_what_to_where_they_lead_is_as_on_windows() {
    gives("LinkFacts", &[], &[("Windows Server 2025", "Windows 11")]);
}

/// Each line is one that a real JVM, a JDK 21 as well as a 25, printed on a Windows Server 2025.
#[test]
fn files_are_found_by_the_names_by_which_windows_finds_them() {
    gives("FileNames", &[], &[]);
}

/// Libraries with a resolver of their own ask the JDK that when they start.
#[test]
fn a_program_can_ask_who_is_to_be_asked_for_names() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    for jdk in ["JDK21_WINDOWS", "JDK25_WINDOWS"].into_iter().filter_map(image) {
        let mut m = java_machine_on(jdk, "win", Memory::plain(), &classes, None, "Domain").unwrap();
        m.set_arguments(&["servers".to_string()]);
        m.add_option("--add-exports=java.base/sun.net.dns=ALL-UNNAMED").unwrap();
        let mut w = World::default();
        w.add(started(m).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).lines().collect::<Vec<_>>(), ["[]", "[127.0.0.53]"]);
    }
}

#[test]
fn what_doesnt_depend_on_the_system_is_the_same_on_windows() {
    gives("Library", &[], &[]);
    gives("Zips", &[], &[]);
    gives("Web", &[], &[]);
}

/// Each write says that it is for the end: the file wasn't opened so.
#[test]
fn two_who_append_to_one_file_on_windows_go_on_behind_each_other() {
    gives("Appends", &[], &[]);
}

/// Real ones say that a hidden file can be written and that `FileOutputStream`, which makes files anew, is refused it;
/// that the mark of a directory hinders nothing in it is Microsoft's word.
#[test]
fn a_hidden_file_isnt_made_anew_and_a_directorys_marks_hinder_nothing() {
    let expected = "\
new: done, 32
hidden: done, 34 hidden
archive: done, 2 hidden
new: done, 16
hidden: done, 18 hidden
archive: done, 50 hidden
written: done, 2 hidden
made anew: FileNotFoundException, 2 hidden
in it: done, 50 hidden
readonly: done, 51 hidden
in it: done, 51 hidden
no more: done, 128
readonly: done, 1 only to read
written: AccessDeniedException, 1 only to read
made anew: FileNotFoundException, 1 only to read
writable: done, 128
made anew: done, 128
";
    for mut w in windows("Attributes", &[]) {
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).replace("\r\n", "\n"), expected);
    }
}

/// A listing on Windows begins with the directory itself and the one above. That of the JDK's own failed at them, and with
/// it whatever asked for ciphers.
#[test]
fn a_directory_of_the_jdks_has_itself_and_the_one_above() {
    for w in windows("Hello", &[]) {
        let find = |path| w.machines[0].disk.find(path);
        assert_eq!(find("/jdk/conf/."), find("/jdk/conf"));
        assert_eq!(find("/jdk/conf/.."), find("/jdk"));
        assert_eq!(find("/jdk/.."), find("/"));
        assert!(find("/jdk/conf/security/policy").is_ok());
    }
}

/// The names, the refusals and what deleting, moving and cutting an open file does are those that a real Windows 11 gave.
#[test]
fn open_files_and_odd_names_do_what_a_real_windows_said() {
    let long = "m".repeat(256);
    gives("OpenFiles", &["/tmp"], &[("<256 m>", &long)]);
}

/// The numbers and the words are those that a real Windows 11 gave.
#[test]
fn closing_resetting_and_filling_sockets_does_what_a_real_windows_said() {
    gives("Winsock", &[], &[]);
}

/// Completion ports tell what came of it. A write is done when all of it is taken, and the JDK's class doesn't ask for its
/// own address again once it is connected. Simple: the words of what is refused come from Windows's list.
#[test]
fn windows_channels_begin_and_are_told() {
    let changes = [
        ("each other's true", "each other's false"),
        ("yet true, all of it false", "yet false, all of it true"),
        (
            "java.net.ConnectException: Connection refused",
            "java.io.IOException: The remote computer refused the network connection",
        ),
    ];
    gives("Begun", &[], &changes);
}

/// The kernel stores what was read by itself; who is told of it sees it in a memory that shows older values, too.
#[test]
fn who_hears_from_a_completion_port_has_seen_what_was_read() {
    use determino::memory::{Key, Order};
    let mut m = Memory::views();
    (0..3).for_each(|t| m.begin(0, t));
    m.store_by_kernel(64, &[7], Key::Told(8));
    assert_eq!(m.older(2, 64, 1, Order::Plain, 64), 1);
    m.take_last(1, Key::Told(8));
    assert_eq!((m.older(1, 64, 1, Order::Plain, 64), m.latest_value(1, 64, 1)), (0, 7));
}

/// What it says here is what the model gave: only parts of it were seen on a real one.
#[test]
fn windows_sockets_say_the_same_in_its_own_words() {
    gives("Sockets", &[], &[]);
}

/// The power fails when the program has said that its byte is safe. All of the JDK's ways flush the drive there.
#[test]
fn on_windows_whatever_java_forces_is_safe() {
    for how in ["sync", "rwd", "mapped", "force"] {
        for mut w in windows("Syncs", &[how]) {
            while w.console(0).is_empty() {
                w.must_step(MAIN).unwrap();
            }
            w.machines[0].disk.power_fail();
            assert!(w.machines[0].disk.find("/tmp/safe").is_ok(), "{how}");
        }
    }
}

/// Real ones ended by up to 0.92 ms early at a wait of 1 ms, and by 50 ms at a park of a second.
#[test]
fn on_windows_a_timed_park_or_wait_can_end_before_its_time_and_a_sleep_cant() {
    for (how, is_early) in [("park", true), ("wait", true), ("sleep", false)] {
        for mut w in windows("Parks", &[how]) {
            let waits = |r: &Request| {
                matches!(r, Request::Park(Some(_)) | Request::Woken { until: Some(_), .. } | Request::Sleep(_))
            };
            while !(w.next_request((0, 0, 0)).unwrap().is_some_and(|r| waits(&r)) && !w.can().unwrap().contains(&MAIN))
            {
                w.must_step(MAIN).unwrap();
            }
            let early = Step::Early(0, 0, 0);
            assert!(!w.step(early).unwrap(), "{how}: too early");
            let mut usual = w.clone();
            usual.run_cooperative(u64::MAX).unwrap();
            assert_eq!(usual.console(0).trim(), "1000", "{how}");
            let ticks =
                |w: &World| w.can().unwrap().into_iter().filter(|s| matches!(s, Step::Tick(..))).collect::<Vec<_>>();
            assert_eq!(ticks(&w).len(), 1 + is_early as usize, "{how}");
            let soon = *ticks(&w).last().unwrap();
            w.must_step(soon).unwrap();
            assert_eq!(w.step(early).unwrap(), is_early, "{how}");
            assert!(!w.step(early).unwrap(), "{how}: it wakes already");
            w.run_cooperative(u64::MAX).unwrap();
            let took: u32 = w.console(0).trim().parse().unwrap();
            assert_eq!(took, if is_early { 984 } else { 1000 }, "{how}");
        }
    }
}

/// The same program twice on a machine, with these arguments.
fn twice(main: &str, arguments: [&str; 2]) -> Vec<World> {
    let mut all = windows(main, &[]);
    for w in &mut all {
        let (memory, program) = w.machines[0].starts[0].clone();
        w.machines[0].start(memory, program);
        for (p, a) in w.machines[0].processes.iter_mut().zip(arguments) {
            let determino::os::Program::Jvm(j) = &mut p.program else { unreachable!("Java's") };
            j.arguments = vec![a.to_string()];
        }
    }
    all
}

/// Microsoft's documentation, and the JDK's words for the error; no real one was asked. Closing another stream for the
/// file takes nothing away, and who has no lock can't use what is locked.
#[test]
fn on_windows_a_locked_part_of_a_file_cant_be_read_or_written_by_others() {
    let no = "The process cannot access the file because another process has locked a portion of the file";
    let expected = format!(
        "no no yes yes no yes\nread {no}, 1\nwrite {no}, {no}, 1\nclosed another: no\nwaited: released true\n\
         begun: false, then true\n"
    );
    for mut w in twice("Ranges", ["holds", "asks"]) {
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).replace("\r\n", "\n"), expected);
        assert!(w.machines[0].file_locks.held.is_empty());
    }
}

/// By the JDK's source and Microsoft's documentation: 21's `File.delete` takes a file that is only to be read, 25's
/// doesn't. That a file is hidden isn't kept here, but doesn't make it one that can't be written to.
#[test]
fn on_windows_a_file_only_to_be_read_isnt_written_and_goes_by_the_jdks_version() {
    gives("Marks", &[], &[]);
}

/// Seen on a Windows 11 with JDK 21 and 25, five times of five; the documentation says that the permit is taken.
#[test]
fn on_windows_park_until_a_time_that_is_over_leaves_the_permit() {
    for mut w in windows("Permits", &[]) {
        let mut other = w.clone();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "left\r\n".repeat(3));
        other.machines[0].set_quirk("windows-park-until", false).unwrap();
        other.run_cooperative(u64::MAX).unwrap();
        assert_eq!(other.console(0), "taken\r\n".repeat(3));
    }
    let mut w = World::default();
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    w.add(started(java_machine("linux", Memory::plain(), &classes, "Permits").unwrap()).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "taken\n".repeat(3));
}

/// It isn't told of its arguments there, and nobody can ask a process to end.
#[test]
fn on_windows_a_process_is_told_of_its_program_and_no_arguments() {
    let changes = [
        ("program: java", "program: java.exe"),
        ("[Itself, one, two 2]", "none"),
        ("line: Optional[false]", "line: Optional.empty"),
        ("user: true", "user: false"),
        ("alive: true true", "alive: true false"),
    ];
    gives("Itself", &["one", "two 2"], &changes);
}

#[test]
fn on_windows_groups_are_as_on_linux_but_no_socket_is_at_a_groups_address() {
    let refused = "address: java.net.BindException: Cannot assign requested address: bind";
    gives("Rally", &[], &[("address: nothing nothing n", refused)]);
}

#[test]
fn on_windows_datagrams_that_mustnt_be_cut_go_as_far_as_others() {
    gives("Uncut", &[], &[]);
}

/// Each is a file of its own that goes along with the other. `a:b` was seen on a real one; the rest is as Microsoft's pages say.
#[test]
fn what_is_kept_beside_a_file_is_a_stream_of_it() {
    gives("Beside", &["/tmp"], &[]);
}

/// Each step waits for the events before the next. A real Windows Server 2025 gave the same, on both JDKs.
#[test]
fn on_windows_who_watches_a_directory_is_told_after_the_steps_after_which_a_real_one_tells() {
    gives("WatchedSteps", &[], &[]);
}

/// Not the first of the names that it has; and who watches the directory hears of it.
#[test]
fn a_file_that_goes_when_it_is_closed_loses_the_name_that_it_was_opened_by() {
    gives("GoesOnClose", &[], &[]);
}

/// Who reads too late what happened is told that there was too much; and `close` ends the wait for more.
#[test]
fn on_windows_what_happens_in_a_directory_can_be_too_much_to_keep() {
    for mut w in windows("Overflows", &["C:\\many"]) {
        w.run_cooperative(u64::MAX).unwrap();
        let told =
            "OVERFLOW null 1\r\nand then ENTRY_CREATE last 1\r\nwho waits is told: ClosedWatchServiceException\r\n";
        assert_eq!(w.console(0), told);
    }
}

#[test]
fn a_jvm_looks_for_libraries_where_one_on_windows_does() {
    for mut w in windows("Launched", &["a", "b c"]) {
        w.run_cooperative(u64::MAX).unwrap();
        let path = r"C:\jdk\bin;C:\Windows\Sun\Java\bin;C:\Windows\system32;C:\Windows;.";
        let expected = [
            "sun.java.command=Launched a b c".into(),
            "sun.java.launcher=SUN_STANDARD".into(),
            r"sun.boot.library.path=C:\jdk\bin".into(),
            format!("java.library.path={path}"),
            format!("no missing in java.library.path: {path}"),
        ];
        // JDK 25 also warns of a restricted method.
        let console = w.console(0);
        let said = console.lines().filter(|l| !l.is_empty() && !l.starts_with("WARNING: "));
        assert_eq!(said.collect::<Vec<_>>(), expected);
    }
}

/// By the selector of this system, too.
#[test]
fn a_datagram_comes_to_who_asks_for_it_without_ever_waiting() {
    for (what, says) in [("receive", "1 2 3"), ("select", "{5000=2, 5001=1}")] {
        for mut w in windows("AsksInVain", &[what]) {
            w.run(&Run { most: 30_000_000, ..Run::default() }).unwrap();
            assert_eq!(w.console(0).split_whitespace().collect::<Vec<_>>().join(" "), says);
        }
    }
}

#[test]
fn a_port_that_rests_can_be_had_at_once_but_doesnt_connect_to_the_same_place_for_two_minutes() {
    gives("RestingPort", &[], &[]);
}
