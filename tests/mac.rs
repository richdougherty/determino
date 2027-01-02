//! A machine with macOS: the class files of a JDK for it, and its kernel's own ways. JDK21_MAC and JDK25_MAC say where such
//! JDKs are (the directory with `lib/modules`); without them these tests do nothing but say so.

use determino::drive::{java_machine_on, started, Run};
use determino::guest::Request;
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::os::system::System;
use determino::world::{Step, World};
use std::path::Path;

type Who = (u32, u32, u32);
const MAIN: Who = (0, 0, 0);

fn step((m, p, t): Who) -> Step {
    Step::Thread(m, p, t)
}

fn image(variable: &str) -> Option<Image> {
    match std::env::var(variable) {
        Ok(home) => Some(Image::of(Path::new(&home)).unwrap()),
        Err(_) => {
            eprintln!("not run: {variable} doesn't say where a JDK for macOS is");
            None
        }
    }
}

/// Worlds of one machine for each of the JDKs that are here. The JVM has started.
fn macs(main: &str, memory: Memory, arguments: &[&str]) -> Vec<World> {
    let jdks = ["JDK21_MAC", "JDK25_MAC"].into_iter().filter_map(image);
    jdks.map(|jdk| world_on(jdk, main, memory.clone(), arguments)).collect()
}

fn world_on(jdk: Image, main: &str, memory: Memory, arguments: &[&str]) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine_on(jdk, "mac", memory, &classes, None, main).unwrap();
    m.set_arguments(&arguments.iter().map(|a| a.to_string()).collect::<Vec<_>>());
    let mut w = World::default();
    w.add(started(m).unwrap());
    w
}

/// JDK 21 and 25 are there for none.
#[test]
fn a_mac_of_32_bits_is_refused() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    for jdk in ["JDK21_MAC", "JDK25_MAC"].into_iter().filter_map(image) {
        let on =
            |memory| java_machine_on(jdk.clone(), "mac", Memory::named(memory).unwrap(), &classes, None, "Buffers");
        for refused in [on("x86").unwrap().set_32_bits().err(), on("armv7").err()] {
            assert!(refused.unwrap().contains("needs a JDK for Linux"));
        }
    }
}

/// As Linux's JDK prints it, with these words in place of those. What JDK 25 prints otherwise is in `on25`.
fn gives(main: &str, changes: &[(&str, &str)]) {
    for mut w in macs(main, Memory::plain(), &[]) {
        assert_eq!(w.machines[0].system, System::Mac);
        let version = if w.jvm(0, 0).unwrap().version.0 == 25 { "on25" } else { "" };
        let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests");
        let files = [&format!("onmac/{version}")[..], "onmac", version, ""]
            .map(|d| guests.join(d).join(format!("{main}.expected")));
        let mut expected = std::fs::read_to_string(files.iter().find(|f| f.exists()).unwrap()).unwrap();
        for (linux, mac) in changes {
            assert!(expected.contains(linux), "{linux}");
            expected = expected.replace(linux, mac);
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

/// Each line is one that a real JVM, a JDK 21 as well as a 25, printed on a macOS 15.
#[test]
fn files_are_found_by_the_names_by_which_a_mac_finds_them() {
    gives("FileNames", &[]);
}

#[test]
fn what_doesnt_depend_on_the_system_is_the_same_on_a_mac() {
    gives("Library", &[]);
    // The one that the kernel gave back without links.
    gives("Paths", &[("86400123\n/tmp", "86400123\n/private/tmp")]);
    gives("Mapped", &[]);
    gives("Zips", &[]);
    gives("Web", &[]);
}

#[test]
fn a_macs_sockets_say_the_same_in_its_own_words() {
    gives(
        "Sockets",
        &[
            ("SO_INCOMING_NAPI_ID, ", ""),
            (", TCP_QUICKACK", ""),
            ("Cannot assign", "Can't assign"),
            ("Name or service not known", "nodename nor servname provided, or not known"),
            // By bytes there, by pages on Linux.
            ("a pipe holds 54096", "a pipe holds 65536"),
            ("name:lo (lo) true true 65536 lo\nlo null", "name:lo0 (lo0) true true 16384 lo0\nlo0 null"),
        ],
    );
}

/// That the second write fails so was seen on macOS 26.6. The rest is from the kernel's source.
#[test]
fn on_a_mac_bytes_after_shutdown_input_end_the_connection_and_a_write_after_a_reset_is_a_broken_pipe() {
    gives(
        "ShutInput",
        &[
            ("write 2: ok", "write 2: java.net.SocketException: Broken pipe"),
            ("SocketTimeoutException: Read timed out", "SocketException: Connection reset"),
            ("the other's write: ok", "the other's write: java.net.SocketException: Broken pipe"),
        ],
    );
}

/// As on macOS 15: 2 seconds were 0.02 there, and who doesn't block doesn't wait.
#[test]
fn on_a_mac_a_linger_time_is_in_hundredths_of_a_second() {
    gives(
        "Lingers",
        &[
            ("in time: closed after 5,", "in time: closed after 0,"),
            ("too late: closed after 10,", "too late: closed after 0,"),
            ("block: closed after 5,", "block: closed after 0,"),
        ],
    );
}

#[test]
fn on_a_mac_an_urgent_byte_is_taken_out_and_its_place_still_ends_a_read() {
    gives("Urgent", &[]);
}

/// Each line is one that a real JVM printed on macOS 15.
#[test]
fn what_is_done_to_links_and_what_to_where_they_lead_is_as_on_a_mac() {
    gives("LinkFacts", &[]);
}

/// Each line is one that a real JVM printed on macOS 15.
#[test]
fn with_ipv6_who_hears_whom_and_what_is_said_if_not_is_as_on_a_mac() {
    for jdk in ["JDK21_MAC", "JDK25_MAC"].into_iter().filter_map(image) {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut m = java_machine_on(jdk, "mac", Memory::plain(), &classes, None, "BothKinds").unwrap();
        m.set_ipv6();
        let mut w = World::default();
        w.add(started(m).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("guests/onmac/BothKinds.expected"));
    }
}

#[test]
fn a_mac_without_a_screen_makes_images_as_linux_does() {
    gives("Images", &[]);
}

/// The numbers are those that Macs gave.
#[test]
fn a_macs_sockets_have_the_room_and_the_queues_that_it_has() {
    gives("Rooms", &[]);
}

/// What it says of `/tmp`, ports and limits was seen on macOS 26.6.
#[test]
fn a_mac_leads_into_private_and_has_other_limits_for_room_and_paths() {
    gives("Limited", &[]);
}

/// By its kernel's two ways to count: the bytes, and 48 beside each datagram; and the memory that they are in. On macOS
/// 26.6 a thousand of a thousand bytes were kept in a megabyte.
#[test]
fn on_a_mac_how_much_is_kept_follows_the_room_that_was_asked_for() {
    gives("Smaller", &[]);
}

#[test]
fn a_macs_files_have_one_name_in_large_letters_and_small_and_with_accents_together_or_apart() {
    gives("Names", &[]);
}

/// The power fails when the program has said that its byte is safe.
#[test]
fn on_a_mac_only_force_outlasts_the_drives_own_memory() {
    for how in ["sync", "rwd", "mapped", "force"] {
        for mut w in macs("Syncs", Memory::plain(), &[how]) {
            w.machines[0].disk.with_apfs(4096);
            for has_quirk in [true, false] {
                let mut w = w.clone();
                w.machines[0].set_quirk("macos-sync", has_quirk).unwrap();
                while w.console(0).is_empty() {
                    w.must_step(step(MAIN)).unwrap();
                }
                w.machines[0].disk.power_fail();
                let is_safe = w.machines[0].disk.find("/tmp/safe").is_ok();
                assert_eq!(is_safe, how == "force" || !has_quirk, "{how}");
            }
        }
    }
}

/// Its nanoTime swaps in the new time for all threads, and no store waits longer than that.
#[test]
fn a_store_before_nano_time_is_seen_before_a_load_after_it_on_a_mac_and_not_on_linux() {
    let linux = Image::of_this_computer().unwrap();
    let mut all = macs("Between", Memory::named("arm").unwrap(), &[]);
    if all.is_empty() {
        return;
    }
    all.push(world_on(linux, "Between", Memory::named("arm").unwrap(), &[]));
    for mut w in all {
        let is_mac = w.machines[0].system == System::Mac;
        let (a, b) = ((0, 0, 1), (0, 0, 2));
        while w.step(step(MAIN)).unwrap() {}
        assert!(w.run_until(b, "Between.y").unwrap(), "{}", w.describe(step(b)));
        assert!(w.run_until(a, "Between.x").unwrap(), "{}", w.describe(step(a)));
        w.must_step(Step::Later(0, 0, a.2)).unwrap();
        // Some time goes by, or there is nothing new to be swapped in.
        w.must_step(Step::Tick(0, 100)).unwrap();
        assert_eq!(w.run_until(a, "Between.y").unwrap(), !is_mac, "{}", w.describe(step(a)));
    }
}

/// How many milliseconds a wait of a second takes in Parks if the wall clock is set forward by half a second when the
/// thread stands before the first request that is so.
fn waited(mut w: World, so: fn(&Request) -> bool) -> String {
    while !w.next_request(MAIN).unwrap().is_some_and(|r| so(&r)) {
        w.must_step(step(MAIN)).unwrap();
    }
    w.must_step(Step::Set(0, 500_000_000)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).trim().to_string()
}

/// A Mac's JVM makes a time of the wall clock's out of the length, and its system a length out of that.
#[test]
fn a_macs_wait_is_shorter_if_the_clock_is_set_between_its_two_readings_and_a_sleep_goes_on() {
    for (how, takes) in [("park", "500"), ("wait", "500"), ("sleep", "1000")] {
        for w in macs("Parks", Memory::plain(), &[how]) {
            assert_eq!(waited(w, |r| matches!(r, Request::Length(_))), takes, "{how}");
        }
    }
}

#[test]
fn a_thread_that_is_parked_until_a_time_doesnt_heed_a_new_time_on_a_mac_and_does_on_linux() {
    let is_parked = |r: &Request| matches!(r, Request::Park(_));
    let all = macs("Parks", Memory::plain(), &["until"]);
    if all.is_empty() {
        return;
    }
    for w in all {
        assert_eq!(waited(w, is_parked), "1000");
    }
    let linux = world_on(Image::of_this_computer().unwrap(), "Parks", Memory::plain(), &["until"]);
    assert_eq!(waited(linux, is_parked), "500");
}

#[test]
fn a_mac_has_the_same_locks_on_parts_of_files() {
    let expected = [
        ("holds", "asks", include_str!("guests/Ranges.expected")),
        ("circle 0", "circle 1", "java.io.IOException: Resource deadlock avoided\nhas both\n"),
    ];
    for (one, other, expected) in expected {
        for mut w in macs("Ranges", Memory::plain(), &[]) {
            let (memory, program) = w.machines[0].starts[0].clone();
            w.machines[0].start(memory, program);
            for (p, a) in w.machines[0].processes.iter_mut().zip([one, other]) {
                let determino::os::Program::Jvm(j) = &mut p.program else { unreachable!("Java's") };
                j.arguments = a.split(' ').map(String::from).collect();
            }
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), expected);
        }
    }
}

/// There Java itself looks at the directory every two seconds.
#[test]
fn who_watches_a_directory_is_told_when_java_looks_again() {
    for mut w in macs("Polls", Memory::plain(), &[]) {
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "ENTRY_CREATE a\nseconds: 2\nENTRY_DELETE a\nseconds: 2\n");
    }
}

/// The words and the longest name were seen on macOS 26.6.
#[test]
fn on_a_mac_an_attribute_that_isnt_there_has_other_words_and_names_are_shorter() {
    for mut w in macs("UserAttributes", Memory::plain(), &["/tmp"]) {
        w.run_cooperative(u64::MAX).unwrap();
        let said = w.console(0);
        let line = |what: &str| said.lines().find_map(|l| l.strip_prefix(what)).unwrap_or_default().to_string();
        assert!(line("size of none: ").ends_with("attribute 'none': Attribute not found"), "{said}");
        assert!(line("a long name: ").ends_with("n' is too big"), "{said}");
        assert_eq!((&line("65536 bytes: ")[..], &line("copy with them: ")[..]), ("65536", "[empty, four, one, three]"));
    }
}

#[test]
fn on_a_mac_a_process_is_told_of_its_arguments() {
    for mut w in macs("Itself", Memory::plain(), &["one", "two 2"]) {
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("guests/Itself.expected"));
    }
}

/// Two datagram sockets can have one port there, as the JDK asks for more than on Linux.
#[test]
fn on_a_mac_groups_are_as_on_linux() {
    gives("Rally", &[]);
}

#[test]
fn on_a_mac_datagrams_that_mustnt_be_cut_go_as_far_as_others() {
    gives("Uncut", &[]);
}

#[test]
fn a_jvm_looks_for_libraries_where_one_on_a_mac_does() {
    for mut w in macs("Launched", Memory::plain(), &[]) {
        w.run_cooperative(u64::MAX).unwrap();
        let all =
            ["/Users/user", "", "/Network", "/System"].map(|of| format!("{of}/Library/Java/Extensions")).join(":");
        let said = w.console(0);
        assert!(said.contains(&format!("java.library.path={all}:/usr/lib/java:.\n")), "{said}");
    }
}

/// By the selector of this system, too.
#[test]
fn a_datagram_comes_to_who_asks_for_it_without_ever_waiting() {
    for (what, says) in [("receive", "1 2 3"), ("select", "{5000=2, 5001=1}")] {
        for mut w in macs("AsksInVain", Memory::plain(), &[what]) {
            w.run(&Run { most: 30_000_000, ..Run::default() }).unwrap();
            assert_eq!(w.console(0).split_whitespace().collect::<Vec<_>>().join(" "), says);
        }
    }
}

#[test]
fn a_port_that_rests_is_for_who_asks_and_doesnt_connect_to_the_same_place_for_half_a_minute() {
    gives("RestingPort", &[]);
}
