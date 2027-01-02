//! Files, the console, and the disk with what a power cut leaves of it.

use crate::support::*;
use determino::disk::Disk;
use determino::drive::{empty_machine, java_machine_on, Point, Run, Who};
use determino::guest::scripted::{Call, CallResult};
use determino::guest::Request;
use determino::jvm::image::Image;
use determino::memory::mapped::FILES;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

#[test]
fn two_who_append_to_one_file_go_on_behind_each_other() {
    let mut w = java("Appends", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Appends.expected"));
}

/// The JDK's own classes for files, on a disk that does its own things in between; programs see nothing of that.
fn files(main: &str, expected: &str, memory: &str) {
    let mut w = java(main, Memory::named(memory).unwrap());
    w.machines[0].disk.with_ext4(8);
    until(&mut w, MAIN, "makedirectory");
    // `views` keeps what was there before each store, and with each what its thread had seen: for a buffer of 16 KB
    // that is cleared byte by byte it is too much. So these runs give older values up now and then.
    mixed_on(w, expected, memory, 1..3, (memory == "views").then_some(1000));
}

const STREAMS: &str = include_str!("../guests/Streams.expected");

const PATHS: &str = include_str!("../guests/Paths.expected");

#[test]
fn java_io_gives_a_real_jvms_output_on_plain_memory_and_with_older_values() {
    files("Streams", STREAMS, "plain");
    files("Streams", STREAMS, "views");
}

#[test]
fn java_io_gives_a_real_jvms_output_on_x86() {
    files("Streams", STREAMS, "x86");
}

#[test]
fn java_nio_file_gives_a_real_jvms_output_on_plain_memory_and_with_older_values() {
    files("Paths", PATHS, "plain");
    files("Paths", PATHS, "views");
}

#[test]
fn java_nio_file_gives_a_real_jvms_output_on_x86() {
    files("Paths", PATHS, "x86");
}

fn file(w: &World, path: &str) -> String {
    let disk = &w.machines[0].disk;
    String::from_utf8(disk.bytes(&disk.find(path).unwrap()).unwrap().to_vec()).unwrap()
}

/// A file has one position for all who use it: another's `seek` between a thread's own and its write takes the write there.
#[test]
fn a_seek_between_anothers_seek_and_write_takes_that_write_to_its_place() {
    let mut w = two_threads("Seeks", Memory::plain());
    until(&mut w, A, "write fd 3");
    until(&mut w, B, "write fd 3");
    w.run_thread(A).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    // A's word went to 5, and B's behind it.
    assert_eq!(w.console(0), "-----leftright\n");
    // One after the other each has its place.
    let mut w = two_threads("Seeks", Memory::plain());
    w.run_thread(A).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "left-right\n");
}

#[test]
fn a_read_between_the_calls_of_set_length_is_undone_and_the_byte_read_twice() {
    let mut w = two_threads("Lengths", Memory::plain());
    until(&mut w, A, "seek");
    w.must_step(step(A)).unwrap();
    until(&mut w, B, "write fd 1");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!((w.console(0), file(&w, "/tmp/file")), ("a\na\n".into(), "abcd".into()));
}

#[test]
fn a_read_of_the_console_waits_until_something_is_typed_and_exit_ends_all_threads() {
    let mut w = java("Echo", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!((w.console(0), w.can().unwrap()), ("".into(), vec![]));
    w.type_text(0, "one\n");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "you said one\n");
    w.type_text(0, "two\nbye\n");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "you said one\nyou said two\n");
    assert!(w.look("threads", 0).unwrap().contains("exited with 3"), "{}", w.look("threads", 0).unwrap());
}

/// The program's screen is that of a pseudoterminal on a real machine, on which `tests/guests/terminals.py` typed the same.
#[test]
fn a_terminal_has_the_modes_and_the_screen_of_a_real_one() {
    has_a_terminal(java("Terminals", Memory::plain()));
    if let Some(m) = machine_25("Terminals") {
        let mut w = World::default();
        w.add(m);
        has_a_terminal(w);
    }
    // A real Semeru prints the same.
    for semeru in ["SEMERU21", "SEMERU25"].iter().filter_map(|s| std::env::var(s).ok()) {
        let mut w = World::default();
        let mut m = new_with(&semeru, Memory::plain(), "Terminals").unwrap();
        m.set_jvm("openj9").unwrap();
        w.add(determino::drive::started(m).unwrap());
        has_a_terminal(w);
    }
}

/// By [`World::run`], which ends when all that is left are the JDK's own threads that wake now and then.
fn has_a_terminal(mut w: World) {
    w.machines[0].set_terminal(80, 24).unwrap();
    let asks = |w: &mut World, words: &str| {
        w.run(&Run::default()).unwrap();
        assert!(w.console(0).ends_with(words), "{words}: {}", w.console(0));
    };
    asks(&mut w, "name? ");
    w.type_text(0, "Adb\x7fa Lovel\x17Byron\r");
    asks(&mut w, "password? ");
    w.type_text(0, "se\x15cret\r");
    asks(&mut w, "keys? ");
    for key in ["a", "\x1b[A", "\r", "\x7f", "q"] {
        w.type_text(0, key);
        w.run(&Run::default()).unwrap();
    }
    // Two tenths of a second went by.
    asks(&mut w, "nothing: -1 1\ninterrupt? ");
    w.type_text(0, "\x03");
    asks(&mut w, "resize? ");
    w.machines[0].set_terminal(100, 30).unwrap();
    asks(&mut w, "end? ");
    w.type_text(0, "one\x08\x08\x08tw\x04o\x04\x04");
    w.run(&Run::default()).unwrap();
    let real = std::fs::read_to_string("tests/guests/Terminals.expected").unwrap();
    for (n, (ours, real)) in w.console(0).lines().zip(real.lines()).enumerate() {
        assert_eq!(ours, real, "line {n}");
    }
    assert_eq!(w.console(0), real);
    assert!(w.look("threads", 0).unwrap().contains("exited with 0"), "{}", w.look("threads", 0).unwrap());
}

/// So a world that was saved before there were terminals can be loaded.
#[test]
fn a_terminal_is_written_down_only_where_there_is_one() {
    let mut w = java("Echo", Memory::plain());
    assert!(!w.written().contains("\"terminal\""));
    w.machines[0].set_terminal(80, 24).unwrap();
    assert!(w.written().contains("\"terminal\""));
}

/// JLine asks the C library on JDK 22 and later, where it doesn't run `stty`.
#[test]
fn the_c_library_reads_and_sets_the_modes_of_a_terminal_as_a_real_one() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/on25/classes");
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return };
    let mut w = World::default();
    let mut m = java_machine_on(jdk, "m25", Memory::plain(), &classes, None, "TerminalCalls").unwrap();
    m.set_terminal(80, 24).unwrap();
    w.add(m);
    let mut w = start(w);
    w.run_cooperative(300_000_000).unwrap();
    assert!(w.console(0).ends_with("keys? "), "{} {}", w.console(0), w.look("threads", 0).unwrap());
    w.type_text(0, "abc");
    w.run_cooperative(u64::MAX).unwrap();
    // Behind the warning about native access.
    let console = w.console(0);
    assert_eq!(console.split_once("\n\n").unwrap().1, include_str!("../guests/on25/TerminalCalls.expected"));
}

/// What xterm answers.
#[test]
fn a_terminal_answers_where_its_cursor_is_and_shows_a_screen() {
    let mut w = java("CursorAsks", Memory::plain());
    assert!(w.machines[0].screen().is_none());
    w.machines[0].set_terminal(20, 6).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    let console = w.console(0);
    for answer in ["[2;4R", "[6;20R", "[?1;2c [8;6;20t [0n", "[2;3R"] {
        assert!(console.contains(answer), "{answer}: {console:?}");
    }
    let screen = w.machines[0].screen().unwrap();
    assert_eq!(screen.lines(), ["", "  [2;3R", "", "", "", ""]);
    assert_eq!(screen.cursor(), (2, 0));
}

/// What the program reads when it starts again after a power failure, with how the console stood when it failed. The
/// power fails at every point of its first run at which the disk can be different, with all that the disk may have
/// done by itself until then.
fn after_power(main: &str) -> BTreeSet<(bool, String)> {
    let key = |d: &Disk| serde_json::to_string(d).unwrap();
    let mut w = java(main, Memory::plain());
    w.machines[0].disk.put("/data/state", b"old".to_vec()).unwrap();
    w.machines[0].disk.with_ext4(4096);
    until(&mut w, MAIN, "\"/data/beside\"");
    // All disks that there can be, by what they are.
    let mut disks = BTreeMap::from([(key(&w.machines[0].disk), w.machines[0].disk.clone())]);
    let (mut out, mut tried) = (BTreeSet::new(), BTreeSet::new());
    loop {
        let mut to_do: Vec<Disk> = disks.values().cloned().collect();
        while let Some(d) = to_do.pop() {
            for own in d.pending_actions() {
                let mut next = d.clone();
                assert!(next.step_action(own));
                if disks.insert(key(&next), next.clone()).is_none() {
                    to_do.push(next);
                }
            }
        }
        let console = w.console(0);
        for d in disks.values() {
            let mut dark = d.clone();
            dark.power_fail();
            if !tried.insert((key(&dark), console.clone())) {
                continue;
            }
            let mut w = w.clone();
            w.machines[0].disk = d.clone();
            w.must_step(Step::Power(0)).unwrap();
            w = start(w);
            until(&mut w, MAIN, "write fd 1");
            w.must_step(step(MAIN)).unwrap();
            let read = w.console(0)[console.len()..].trim().to_string();
            out.insert((console.contains("saved"), read));
        }
        // To the program's next step that changes the disk or the console.
        let next = loop {
            let calls = |r: &Request| {
                matches!(r, Request::Open { .. } | Request::Write { .. } | Request::Sync { .. } | Request::Path { .. })
            };
            while w.next_request(MAIN).unwrap().is_some_and(|r| !calls(&r)) {
                w.must_step(step(MAIN)).unwrap();
            }
            if w.next_request(MAIN).unwrap().is_none() {
                return out;
            }
            let mut next = w.clone();
            next.must_step(step(MAIN)).unwrap();
            if next.machines[0].disk != w.machines[0].disk || next.console(0) != console {
                break next;
            }
            w = next;
        };
        // On each of the disks.
        disks = disks
            .into_values()
            .map(|d| {
                let mut w = w.clone();
                w.machines[0].disk = d;
                w.must_step(step(MAIN)).unwrap();
                let d = w.machines[0].disk.clone();
                (key(&d), d)
            })
            .collect();
        w = next;
    }
}

#[test]
fn a_program_that_syncs_before_it_renames_reads_its_old_or_new_state_after_a_power_failure() {
    let read: Vec<(bool, String)> = after_power("Careful").into_iter().collect();
    let expected = [(false, "read new"), (false, "read old"), (true, "read new"), (true, "read old")];
    assert_eq!(read, expected.map(|(saved, r)| (saved, r.to_string())));
}

#[test]
fn a_program_that_doesnt_sync_can_read_noughts_for_its_state_after_a_power_failure() {
    let read = after_power("Careless");
    let all: BTreeSet<&str> = read.iter().map(|r| r.1.as_str()).collect();
    assert_eq!(all, BTreeSet::from(["read 000", "read new", "read old"]));
}

#[test]
fn a_world_with_open_files_and_a_busy_disk_reads_back_and_goes_on_the_same() {
    let mut w = java("Paths", Memory::x86());
    w.machines[0].disk.with_ext4(8);
    until(&mut w, MAIN, "resize");
    let mut there = World::read(&w.written()).unwrap();
    assert_eq!(there, w);
    assert!(w.look("disk", 0).unwrap().contains("open file"), "{}", w.look("disk", 0).unwrap());
    for w in [&mut w, &mut there] {
        w.run_cooperative(u64::MAX).unwrap();
    }
    assert_eq!(there, w);
    assert_eq!(w.console(0), PATHS);
}

#[test]
fn the_files_under_dev_are_those_of_a_real_linux() {
    let mut w = java("Devices", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Devices.expected"));
}

/// Sizes and places that no file has, names that are taken or not there, rights, a pipe with one number left.
#[test]
fn what_a_kernel_refuses_and_in_which_order_is_as_an_ordinary_user_meets_it() {
    let mut w = java("Edges", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Edges.expected"));
}

/// What Linux's inotify tells, through a `WatchService`.
#[test]
fn who_watches_a_directory_is_told_as_by_a_real_jvm() {
    let expected = include_str!("../guests/Watches.expected");
    let mut w = java("Watches", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), expected);
    let mut w = java("WatchedSteps", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/WatchedSteps.expected"));
    let Some(m) = machine_25("Watches") else { return };
    let mut w = World { machines: vec![m], ..World::default() };
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), expected);
}

#[test]
fn names_that_differ_in_case_or_accents_are_two_files_and_a_copy_takes_its_attributes_along() {
    let mut w = java("Names", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Names.expected"));
}

/// Of `Arenas`: the first thread alone until it comes to this method, then the second for as long as it can, and then
/// all that is left. Before the first the two threads are started; the names of the methods are those of both JDKs.
fn arenas(mut w: World, method: &str) -> String {
    use determino::drive::{Ended, Point, Run};
    for _ in 0..2 {
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
    }
    if !method.is_empty() {
        let points = vec![(vec![A], Point::Method(method.into()))];
        let (ended, _) = w.run(&Run { only: vec![A], points, ..Run::default() }).unwrap();
        assert!(matches!(ended, Ended::At(..)), "{ended:?}");
    }
    w.run_thread(B).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).trim_end().to_string()
}

#[test]
fn who_closes_an_arena_meets_a_thread_that_reads_its_memory() {
    // It has seen that the arena is open, and hasn't read yet.
    let inside = "Unsafe.getIntUnaligned";
    let w = with_previews("Arenas");
    // 21 refuses to close it, and the reader may go on.
    assert_eq!(arenas(w.clone(), inside), "read 1 | Session is acquired by 1 clients");
    assert_eq!(arenas(w, ""), "Already closed | closed");
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/on25/classes");
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else { return };
    let mut w = World::default();
    w.add(java_machine_on(jdk, "m25", Memory::plain(), &classes, None, "Arenas").unwrap());
    let w = start(w);
    // 25 closes it, and throws in the reader, which doesn't read any more.
    assert_eq!(arenas(w.clone(), inside), "Already closed | closed");
    assert_eq!(arenas(w, ""), "Already closed | closed");
}

#[test]
fn a_mapped_file_gives_a_real_jvms_output() {
    let mut w = java("Mapped", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Mapped.expected"));
}

/// What a real JVM printed on an ext4 with four free pages, mounted with `data=journal`: see `disk/room.rs`.
#[test]
fn a_disk_with_room_for_four_pages_gives_a_real_jvms_output() {
    let mut w = from_the_start(CLASSES, "Full", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].set_arguments(&["/tmp".into()]);
    let mut w = start(w);
    w.must_step(Step::DiskSpace(0, 4)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Full.expected"));
}

/// What a real JVM printed, and what was left, on an ext4 whose drive refused each page that begins with "BAD!".
#[test]
fn a_drive_that_refuses_a_page_is_told_of_once_and_a_new_page_stays_lost_though_written_again() {
    let mut w = from_the_start(CLASSES, "Drives", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].set_arguments(&["/tmp".into()]);
    let mut w = start(w);
    use determino::disk::Place;
    let file = |w: &World, name: &str| w.machines[0].disk.find(&format!("/tmp/{name}"));
    let page = |w: &mut World, name: &str, p: u32| {
        let Ok(Place::Node(n)) = file(w, name) else { panic!("{name}") };
        w.must_step(Step::Refuse(0, n, p)).unwrap();
    };
    until(&mut w, MAIN, "\"BAD!");
    page(&mut w, "a", 0);
    until(&mut w, MAIN, "c, opened later: forced");
    page(&mut w, "a", 1);
    until(&mut w, MAIN, "the same page");
    until(&mut w, MAIN, "\"BAD!");
    page(&mut w, "d", 0);
    until(&mut w, MAIN, "and one more");
    until(&mut w, MAIN, "\"BAD!");
    page(&mut w, "f", 0);
    until(&mut w, MAIN, "syncmapped");
    page(&mut w, "m", 0);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Drives.expected"));
    w.must_step(Step::Power(0)).unwrap();
    let left = |name: &str| {
        let place = file(&w, name).unwrap();
        let all = w.machines[0].disk.bytes(&place).unwrap();
        (all.len(), all.chunks(4096).map(|p| String::from_utf8_lossy(&p[..4]).into_owned()).collect::<Vec<_>>())
    };
    assert_eq!(left("a"), (4100, vec!["good".to_string(), "\0\0\0\0".to_string()]));
    assert_eq!(left("d"), (8192, vec!["good".to_string(), "fine".to_string()]));
    assert_eq!(left("f"), (4, vec!["\0\0\0\0".to_string()]));
    assert_eq!(left("m"), (4096, vec!["good".to_string()]));
}

#[test]
fn several_buffers_in_one_call_give_a_real_jvms_output() {
    let mut w = java("Several", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Several.expected"));
    on_25("Several", include_str!("../guests/Several.expected"));
}

/// Each line is one that real JVMs, 21 and 25, printed on Ubuntu 24.04.
#[test]
fn what_is_done_to_links_and_what_to_where_they_lead_is_as_on_a_real_linux() {
    let mut w = java("LinkFacts", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/LinkFacts.expected"));
    on_25("LinkFacts", include_str!("../guests/LinkFacts.expected"));
}

#[test]
fn symbolic_links_are_followed_or_not_as_on_a_real_machine() {
    let mut w = from_the_start(CLASSES, "Links", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].set_arguments(&["/tmp".into()]);
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Links.expected"));
}

/// As when another program deletes them.
#[test]
fn files_that_are_replaced_stay_for_who_has_them_open() {
    let mut w = World::default();
    let mut m = empty_machine("m");
    m.add_scripted("p", vec![]);
    m.disk.put("/data/log", b"old".to_vec()).unwrap();
    w.add(m);
    let does = |w: &mut World, name: &str, words: &[&str]| {
        w.scripted_call(0, 0, Call::parse(name, words).unwrap()).unwrap().unwrap()
    };
    assert_eq!(does(&mut w, "open", &["/data/log", "r+"]), CallResult::Open(3));
    let files = w.machines[0].disk.nodes.len();
    w.machines[0].replace_files("/data", [("/data/log".to_string(), Some(b"new".to_vec()))].into()).unwrap();
    assert_eq!(does(&mut w, "write", &["3", "O", "0"]), CallResult::Number(1));
    assert_eq!(does(&mut w, "read", &["3", "9", "0"]), CallResult::Bytes(b"Old".into()));
    assert_eq!(w.machines[0].disk.bytes(&w.machines[0].disk.find("/data/log").unwrap()).unwrap(), b"new");
    assert_eq!(w.machines[0].disk.nodes.len(), files + 1);
    does(&mut w, "close", &["3"]);
    assert_eq!(w.machines[0].disk.nodes.len(), files, "the last who had it has closed it");
}

#[test]
fn a_file_that_is_put_there_is_seen_by_who_has_it_mapped() {
    let mut w = pages(Memory::plain(), "meet");
    while byte(&w, 0) == 0 {
        w.run(&Run { most: 10_000, time: 0, ..Run::default() }).unwrap();
    }
    assert_eq!((w.console(0).as_str(), byte(&w, 0)), ("", 1));
    let mut two = vec![0; 8192];
    two[0] = 2;
    w.machines[0].put_file("/data/pages", Some(two)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "both are here\n");
}

fn pages(memory: Memory, what: &str) -> World {
    let mut w = from_the_start(CLASSES, "Pages", memory);
    w.machines[0].set_arguments(&[what.into()]);
    let mut w = start(w);
    w.machines[0].disk.put("/data/pages", vec![0; 8192]).unwrap();
    w
}

fn byte(w: &World, at: usize) -> u8 {
    let d = &w.machines[0].disk;
    d.bytes(&d.find("/data/pages").unwrap()).unwrap()[at]
}

#[test]
fn a_store_to_a_mapped_file_is_in_the_file_once_it_has_left_the_buffer_and_safe_once_it_is_forced() {
    let goes = |w: &mut World| _ = w.step(step(MAIN)).unwrap() || w.step(Step::Drain(0, 0, 0)).unwrap();
    let mut w = pages(Memory::x86(), "force");
    w.machines[0].disk.with_ext4(4096);
    while w.machines[0].processes[0].memory.waiting(0).iter().all(|s| s.at < determino::memory::mapped::FILES) {
        goes(&mut w);
    }
    assert_eq!(byte(&w, 0), 0);
    while !w.machines[0].processes[0].memory.waiting(0).is_empty() {
        w.must_step(Step::Drain(0, 0, 0)).unwrap();
    }
    assert_eq!(byte(&w, 0), 1);
    while w.console(0).is_empty() {
        goes(&mut w);
    }
    assert_eq!((w.console(0).as_str(), byte(&w, 4096)), ("forced\n", 1));
    // The kernel would have written the other page some day, too.
    w.machines[0].disk.power_fail();
    assert_eq!((byte(&w, 0), byte(&w, 4096)), (1, 0));
}

#[test]
fn two_processes_meet_in_a_file_that_both_have_mapped() {
    let mut w = pages(Memory::plain(), "meet");
    let (memory, program) = w.machines[0].starts[0].clone();
    w.machines[0].start(memory, program);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "both are here\n".repeat(2));
}

/// What the reader of a mailbox makes of the flag and the data, the writer being done: all it can be if one of its loads,
/// or none, takes a value from before that.
fn mail(memory: &str, how: &'static str) -> BTreeSet<String> {
    let mut w = from_the_start(CLASSES, "Mailbox", Memory::named(memory).unwrap());
    w.machines[0].disk.put("/data/mail", vec![0; 4096]).unwrap();
    let mut w = twice(w, [&[how], &["write"]]);
    let mut run = |point: &str, who: Who, past: Vec<Who>| {
        let points = vec![(vec![who], Point::read(point).unwrap())];
        let past = w.told_at(&past);
        w.run(&Run { points, past, only: vec![who], ..Run::default() }).unwrap();
    };
    let reader = (0, 0, 0);
    run("Mailbox.read", reader, vec![]);
    run("Mailbox.read", reader, vec![reader]);
    run("Mailbox.write", (0, 1, 0), vec![]);
    run("Mailbox.read", reader, vec![reader]);
    run("ends", (0, 1, 0), vec![]);
    let mut out = BTreeSet::new();
    for pick in 0.. {
        let (mut w, mut could) = (w.clone(), 0);
        // What it prints reads the file no more.
        while !w.calls((0, 0, 0)).iter().any(|c| c.method == "println") {
            let next = w.machines[0].next_request(0, 0).unwrap();
            if next.is_some_and(|r| w.machines[0].ways(0, 0, &r) > 1) {
                could += 1;
                if could == pick {
                    assert!(w.step(Step::Older(0, 0, 0, 1)).unwrap());
                    continue;
                }
            }
            assert!(w.step(Step::Thread(0, 0, 0)).unwrap() || w.step(Step::Drain(0, 0, 0)).unwrap());
        }
        w.run(&Run::default()).unwrap();
        out.insert(w.console(0).trim().to_string());
        if pick > could {
            return out;
        }
    }
    unreachable!()
}

#[test]
fn a_file_that_one_process_has_mapped_gives_no_choice_of_what_a_load_sees() {
    for memory in ["arm", "power"] {
        let mut w = from_the_start(CLASSES, "Mailbox", Memory::named(memory).unwrap());
        w.machines[0].disk.put("/data/mail", vec![0; 4096]).unwrap();
        let determino::os::Program::Jvm(j) = &mut w.machines[0].processes[0].program else { unreachable!("Java's") };
        j.arguments = vec!["write".into()];
        let points = vec![(vec![(0, 0, 0)], Point::read("Mailbox.read").unwrap())];
        w.run(&Run { points, ..Run::default() }).unwrap();
        let (mut writes, mut accesses) = (false, 0);
        while let Some(r) = w.machines[0].next_request(0, 0).unwrap() {
            if let Request::Load { at, .. } | Request::Store { at, .. } = r {
                // A store has a choice on `power` whatever it stores to, if a barrier is on its way.
                let is_store = matches!(r, Request::Store { .. });
                assert!(at < FILES || is_store || w.machines[0].ways(0, 0, &r) < 2, "{memory}: {r:?}");
                accesses += (at >= FILES) as u32;
            }
            let is_writing = w.calls((0, 0, 0)).iter().any(|c| c.method == "write");
            if writes && !is_writing {
                break;
            }
            writes |= is_writing;
            assert!(w.step(Step::Thread(0, 0, 0)).unwrap() || w.step(Step::Drain(0, 0, 0)).unwrap());
        }
        assert!(writes && accesses > 1, "{memory}: {accesses}");
    }
}

#[test]
fn another_processs_stores_to_a_mapped_file_can_come_out_of_order_where_the_processor_allows_it() {
    let has = |all: &[&str]| all.iter().map(|s| s.to_string()).collect::<BTreeSet<_>>();
    for memory in ["arm", "power"] {
        assert_eq!(mail(memory, "read"), has(&["1", "10", "11"]), "{memory}");
        assert_eq!(mail(memory, "acquire"), has(&["1", "11"]), "{memory}");
    }
    assert_eq!(mail("x86", "read"), has(&["11"]));
}

/// The same program twice on a machine, with these arguments.
fn twice(mut w: World, arguments: [&[&str]; 2]) -> World {
    let (memory, program) = w.machines[0].starts[0].clone();
    w.machines[0].start(memory, program);
    for (p, a) in w.machines[0].processes.iter_mut().zip(arguments) {
        let determino::os::Program::Jvm(j) = &mut p.program else { unreachable!("Java's") };
        j.arguments = a.iter().map(|a| a.to_string()).collect();
    }
    w
}

#[test]
fn one_process_locks_a_part_of_a_file_and_another_asks_and_waits_for_it() {
    let mut w = twice(from_the_start(CLASSES, "Ranges", Memory::plain()), [&["holds"], &["asks"]]);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Ranges.expected"));
    assert!(w.machines[0].file_locks.held.is_empty());
}

#[test]
fn of_two_processes_that_would_wait_for_each_others_locks_the_second_is_told() {
    let mut w = twice(from_the_start(CLASSES, "Ranges", Memory::plain()), [&["circle", "0"], &["circle", "1"]]);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "java.io.IOException: Resource deadlock avoided\nhas both\n");
}

#[test]
fn who_reads_past_the_end_of_a_mapped_file_that_was_cut_gets_an_internal_error() {
    let mut w = pages(Memory::plain(), "cut");
    w.run_cooperative(u64::MAX).unwrap();
    let all = w.console(0);
    let said =
        "in its last page 0\nException in thread \"main\" java.lang.InternalError: a fault occurred in an unsafe \
                memory access operation\n";
    assert!(all.starts_with(said), "{all}");
}

/// The program Midway up to where its two threads stand before what they do with the file, on pages of eight bytes.
fn midway(part: &str) -> World {
    let mut w = from_the_start(CLASSES, "Midway", Memory::plain());
    w.machines[0].disk.with_ext4(8);
    w.machines[0].set_arguments(&[part.into()]);
    let mut w = start(w);
    // The first is a cleaner of the JDK's.
    for _ in 0..3 {
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
    }
    w
}

const ONE: Who = (0, 0, 2);

const TWO: Who = (0, 0, 3);

fn to_the_end(mut w: World) -> String {
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).trim_end().to_string()
}

/// Seen on a real Linux 6.18 with files on ext4 and in memory: one read in three or so beside a thread that writes the
/// same 4096 bytes again and again.
#[test]
fn a_read_beside_a_write_can_have_some_of_it() {
    let mut w = midway("over");
    until(&mut w, ONE, "write fd");
    until(&mut w, TWO, "read {");
    let mut new_first = w.clone();
    new_first.must_step(half(ONE, 5)).unwrap();
    new_first.run_thread(TWO).unwrap();
    assert_eq!(to_the_end(new_first), "wrote 12 | bbbbbaaaaaaa | bbbbbbbbbbbb");
    let mut old_first = w.clone();
    old_first.must_step(half(TWO, 5)).unwrap();
    old_first.run_thread(ONE).unwrap();
    assert_eq!(to_the_end(old_first), "wrote 12 | aaaaabbbbbbb | bbbbbbbbbbbb");
    // The one overtakes the other and is overtaken.
    for (who, n) in [(TWO, 2), (ONE, 4), (TWO, 4), (ONE, 4), (TWO, 1), (ONE, 1)] {
        w.must_step(half(who, n)).unwrap();
    }
    let look = w.look("disk", 0).unwrap();
    assert!(look.contains("has written 9 of 12 bytes") && look.contains("has read 7 of 12 bytes"), "{look}");
    // Neither can be all of it, or nothing.
    assert!(!w.step(half(ONE, 3)).unwrap() && !w.step(half(ONE, 0)).unwrap());
    w.run_thread(TWO).unwrap();
    assert_eq!(to_the_end(w), "wrote 12 | aabbaabbbaaa | bbbbbbbbbbbb");
}

/// As measured there: beside a thread that appends 100 or 10,000 bytes at a time, a third of all sizes that weren't a
/// whole number of these were at the end of a page, and none was elsewhere.
#[test]
fn a_file_that_a_write_makes_longer_ends_with_a_page_meanwhile() {
    let mut w = midway("grows");
    until(&mut w, ONE, "write fd");
    assert!(!w.step(half(ONE, 5)).unwrap());
    w.must_step(half(ONE, 8)).unwrap();
    until(&mut w, TWO, "read {");
    w.must_step(half(ONE, 8)).unwrap();
    w.run_thread(TWO).unwrap();
    assert_eq!(to_the_end(w), "wrote 20 | 8 bbbbbbbbbbbbbbbb | bbbbbbbbbbbbbbbbbbbb");
}

#[test]
fn two_writes_are_never_mixed_and_nobody_changes_the_file_meanwhile() {
    for (part, second, end) in [
        ("both", "write fd", "wrote 12 | wrote 12 | cccccccccccc"),
        ("deleted", "remove {", "wrote 12 | deleted | bbbbbbbbbbbb"),
    ] {
        let mut w = midway(part);
        until(&mut w, ONE, "write fd");
        until(&mut w, TWO, second);
        w.must_step(half(ONE, 8)).unwrap();
        assert!(!w.can().unwrap().contains(&step(TWO)) && !w.step(half(TWO, 1)).unwrap(), "{part}");
        w.run_thread(ONE).unwrap();
        assert_eq!(to_the_end(w), end);
    }
}

#[test]
fn who_reads_on_in_an_open_file_waits_for_another_that_does() {
    let mut w = midway("shared");
    until(&mut w, ONE, "read {");
    until(&mut w, TWO, "read {");
    w.must_step(half(ONE, 2)).unwrap();
    assert!(!w.can().unwrap().contains(&step(TWO)));
    assert_eq!(to_the_end(w), "aaaa | aaaa | aaaaaaaaaaaa");
}

#[test]
fn a_page_that_is_half_written_doesnt_go_to_the_drive() {
    let mut w = midway("safe");
    until(&mut w, ONE, "write fd");
    until(&mut w, TWO, "sync fd");
    let sends = |w: &World| w.can().unwrap().into_iter().any(|s| matches!(s, Step::Disk(..)));
    let mut all = w.clone();
    all.must_step(half(ONE, 8)).unwrap();
    assert!(all.can().unwrap().contains(&step(TWO)));
    while let Some(s) = w.can().unwrap().into_iter().find(|s| matches!(s, Step::Disk(..))) {
        w.must_step(s).unwrap();
    }
    w.must_step(half(ONE, 5)).unwrap();
    assert!(!w.can().unwrap().contains(&step(TWO)) && !sends(&w));
    w.must_step(half(ONE, 3)).unwrap();
    assert!(w.can().unwrap().contains(&step(TWO)) && sends(&w));
    assert_eq!(to_the_end(w), "wrote 12 | safe | bbbbbbbbbbbb");
}

#[test]
fn a_program_that_ends_leaves_a_write_half_done() {
    let mut w = midway("exits");
    until(&mut w, ONE, "write fd");
    w.must_step(half(ONE, 5)).unwrap();
    w.run_thread(TWO).unwrap();
    let file = w.machines[0].disk.find("/app/shared.txt").unwrap();
    assert_eq!(w.machines[0].disk.bytes(&file).unwrap(), b"bbbbbaaaaaaa");
    assert_eq!(w.machines[0].processes[0].ended, Some(3));
    assert!(w.machines[0].open.is_empty());
}

/// `LeftOpen` makes its files by relative names.
#[test]
fn relative_paths_are_meant_from_the_programs_own_directory_or_the_one_that_is_set() {
    for (set, file) in [(None, "/app/full"), (Some("/var/lib/shop"), "/var/lib/shop/full")] {
        let mut w = from_the_start(CLASSES, "LeftOpen", Memory::plain());
        set.into_iter().for_each(|d| w.machines[0].set_working_directory(d).unwrap());
        w.machines[0].set_arguments(&["closes".into()]);
        let mut w = start(w);
        w.run_until(MAIN, "close fd").unwrap();
        let d = &w.machines[0].disk;
        assert_eq!(d.bytes(&d.find(file).unwrap()).unwrap(), b"first\nsecond\n");
    }
    let m = &mut from_the_start(CLASSES, "LeftOpen", Memory::plain()).machines[0];
    assert!(m.set_working_directory("shop").unwrap_err().contains("absolute"));
    assert!(m.set_working_directory("/app/LeftOpen.class").unwrap_err().contains("ENOTDIR"));
}

/// What a real JVM on Linux prints that root and user 1000 run.
fn for_root_and_a_plain_user(main: &str) {
    for (folder, user) in [("root/", Some(0)), ("", None)] {
        let mut w = from_the_start(CLASSES, main, Memory::plain());
        user.into_iter().for_each(|u| w.machines[0].set_user(u));
        let mut w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        let expected = std::fs::read_to_string(format!("tests/guests/{folder}{main}.expected")).unwrap();
        assert_eq!(w.console(0), expected, "{main}, user {user:?}");
    }
}

#[test]
fn root_gives_files_away_and_a_plain_user_only_keeps_them() {
    for_root_and_a_plain_user("WhoseFiles");
}

/// Files of root's, `/`, and permission bits that the user took from their own files.
#[test]
fn a_plain_user_may_do_what_the_bits_say_and_root_everything() {
    for_root_and_a_plain_user("Permitted");
}

/// What a real JVM printed on ext4, for a user who isn't root.
#[test]
fn what_is_kept_beside_a_file_gives_a_real_jvms_output() {
    let mut w = from_the_start(CLASSES, "UserAttributes", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    w.machines[0].set_arguments(&["/tmp".into()]);
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/UserAttributes.expected"));
}

/// The power fails while the drive writes the second page over the first.
#[test]
fn a_page_that_is_written_in_place_can_be_half_old_and_half_new_after_a_power_cut() {
    let mut w = from_the_start(CLASSES, "Header", Memory::plain());
    w.machines[0].disk.with_ext4(4096);
    let mut w = start(w);
    assert!(w.run_until(MAIN, "sync fd").unwrap());
    w.must_step(step(MAIN)).unwrap();
    assert!(w.run_until(MAIN, "sync fd").unwrap());
    let Ok(determino::disk::Place::Node(file)) = w.machines[0].disk.find("/app/header") else { panic!() };
    let tears = |from, to| format!("tear 0/{file}/0/{from}/{to}").parse::<Step>().unwrap();
    assert!(w.describe(tears(0, 512)).ends_with("the drive has written part of the page of /app/header"));
    assert!(!w.step(tears(0, 100)).unwrap(), "no whole sector");
    for (from, to, found) in [(0, 512, "found 2 and 1"), (512, 4096, "found 1 and 2")] {
        let mut w = w.clone();
        w.must_step(tears(from, to)).unwrap();
        w.must_step(Step::Power(0)).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).lines().last(), Some(found));
    }
}

/// The JDK's own cleaner closes them, after a collection that the program asks for.
#[test]
fn files_that_a_program_drops_are_closed_after_a_collection() {
    let run_to = |w: &mut World, text: &str| {
        while !w.console(0).contains(text) {
            assert!(w.run_cooperative(1000).unwrap() > 0, "{}", w.console(0));
        }
        w.look("disk", 0).unwrap().lines().filter(|l| l.starts_with("open file")).count() - 1
    };
    let mut all = vec![java("Dropped", Memory::plain())];
    if let Ok(semeru) = std::env::var("SEMERU21") {
        let mut m = new_with(&semeru, Memory::plain(), "Dropped").unwrap();
        m.set_jvm("openj9").unwrap();
        all.push(World { machines: vec![determino::drive::started(m).unwrap()], ..World::default() });
    }
    for mut w in all {
        assert_eq!(run_to(&mut w, "dropped"), 4);
        assert_eq!(run_to(&mut w, "collected"), 1);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "dropped\ncollected\nabcde\n");
    }
}
