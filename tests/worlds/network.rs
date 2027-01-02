//! Sockets, datagrams and several machines.

use crate::support::*;
use determino::disk::system::System;
use determino::drive::{empty_machine, java_machine, toy_machine, Ended, Run};
use determino::guest::scripted::{Call, CallResult};
use determino::guest::{NetCall, Request};
use determino::memory::Memory;
use determino::net::ip::Ip;
use determino::net::sockets::{Address, Kind};
use determino::os::clock::Clock;
use determino::os::Machine;
use determino::world::{Step, World};
use std::path::Path;

fn asks_and_answers(lossy: bool) -> World {
    let mut w = java("Asks", Memory::plain());
    w.add(toy_machine("m1", Memory::plain(), include_str!("../guests/answers.toy")));
    w.network.lossy = lossy;
    w
}

#[test]
fn a_jvm_asks_and_another_kind_of_guest_answers_over_the_network() {
    let mut w = asks_and_answers(false);
    w.run_thread(MAIN).unwrap();
    w.run_thread((1, 0, 0)).unwrap();
    // Both wait, with the question on its way.
    assert_eq!(w.can().unwrap(), [Step::Deliver(1)]);
    assert!(w.look("net", 0).unwrap().contains("are you there?"));
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!((w.console(0).as_str(), w.console(1).as_str()), ("answer: yes\n", "asked: are you there?\n"));
}

#[test]
fn a_lost_packet_leaves_both_waiting() {
    let mut w = asks_and_answers(true);
    w.run_thread(MAIN).unwrap();
    w.run_thread((1, 0, 0)).unwrap();
    assert_eq!(w.can().unwrap(), [Step::Deliver(1), Step::Lose(1)]);
    w.must_step(Step::Lose(1)).unwrap();
    assert_eq!(w.can().unwrap(), []);
    assert_eq!(w.console(0), "");
    assert!(!asks_and_answers(false).step(Step::Lose(1)).unwrap());
}

#[test]
fn a_machines_domain_is_what_stands_behind_the_first_dot_of_its_name() {
    for (name, domain) in [("m0", "[]"), ("m0.example.org", "[example.org]")] {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join(CLASSES);
        let mut m = java_machine(name, Memory::plain(), &classes, "Domain").unwrap();
        m.add_option("--add-exports=java.base/sun.net.dns=ALL-UNNAMED").unwrap();
        let mut w = World::default();
        w.add(m);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).trim(), domain);
    }
}

#[test]
fn a_reset_tells_whoever_asks_first_and_takes_with_it_what_had_not_arrived() {
    assert_eq!(found("cut", "arrive:1 reset:0 one"), "2, Connection reset | Broken pipe");
    // The write is told, and the read finds nothing wrong: only an end.
    assert_eq!(found("cut", "arrive:1 reset:0 two"), "2, the end | Connection reset by peer");
    assert_eq!(found("cut", "two arrive:1 reset:0"), "2, Connection reset | 1");
    // The channel remembers that, and says it again.
    assert_eq!(found("cut", "reset:0 one"), "Connection reset, Connection reset | Broken pipe");
}

#[test]
fn who_closes_with_something_unread_resets_the_connection() {
    // The byte was there before the close; or it came to nobody, and nothing came back yet.
    assert_eq!(found("unread", "one arrive:0 two arrive:1 reset:0 one"), "1, 3, Connection reset | 3");
    assert_eq!(found("unread", "one arrive:0 two reset:0 one"), "1, Connection reset, Connection reset | 3");
    assert_eq!(found("unread", "two arrive:1 one"), "1, 3, the end | 3");
    // It did come back, but the end was there before: whoever reads isn't told.
    assert_eq!(found("unread", "two arrive:1 one:read_{ arrive:0 reset:0 one"), "1, 3, the end | 3");
}

#[test]
fn what_was_sent_later_on_another_connection_can_be_there_first() {
    assert_eq!(found("overtaken", "one arrive:3 two"), "1, 0 | 1, 1");
    assert_eq!(found("overtaken", "one arrive:1 two"), "0, 1 | 1, 1");
}

#[test]
fn a_write_to_a_closed_end_goes_well_until_the_reset_is_back() {
    assert_eq!(found("late", ""), "1 | \nBroken pipe |");
}

#[test]
fn a_connection_that_nobody_accepted_is_reset_with_its_listener() {
    assert_eq!(found("queued", "one arrive:0 two reset:0 one"), "1, Connection reset |");
    assert_eq!(found("queued", "two reset:0 one"), "Connection reset by peer, the end |");
}

/// Seen on a real Linux 6.18: 2 of 200,000 times by a C program, and once in 10,000 with a JDK 25.
#[test]
fn a_connection_made_in_the_middle_of_its_listeners_close_can_end_as_if_it_had_been_served() {
    assert_eq!(found("queued", "two:close_{ half:two arrive:0 arrive:1 one two"), "1, the end |");
    // It was made before the close began.
    let (mut w, ends) = connections("queued");
    w.must_step(Step::Arrive(0, ends[0], 0)).unwrap();
    assert!(w.run_until(B, "close {").unwrap());
    let Step::Thread(m, p, t) = step(B) else { unreachable!("it is a thread's") };
    let mut other = w.clone();
    other.machines[0].set_quirk("linux-listener-end", false).unwrap();
    assert!(!other.step(Step::Shut(m, p, t)).unwrap());
    w.must_step(Step::Shut(m, p, t)).unwrap();
    assert!(!w.step(Step::Shut(m, p, t)).unwrap());
    assert!(w.machines[0].sockets.sockets[&ends[1]].way.is_empty());
}

#[test]
fn a_read_that_sleeps_keeps_its_socket_open_while_another_thread_closes_it() {
    let (mut w, ends) = connections("asleep");
    w.run_thread(A).unwrap();
    until(&mut w, B, "signal");
    // The number leads elsewhere already, but the other end hears of no end.
    assert!(w.machines[0].sockets.sockets[&ends[1]].way.is_empty());
    until(&mut w, B, "write fd");
    assert!(w.machines[0].sockets.sockets[&ends[1]].way.is_empty());
    // So a byte that comes now still goes to the reader, though it has been signalled.
    assert_eq!(found("asleep", "one two arrive:0 one"), "1 | 1, the end");
    assert_eq!(found("asleep", "one two:write_fd one"), "AsynchronousCloseException | 1, the end");
}

#[test]
fn a_reset_ends_a_long_write_with_what_it_had_written() {
    // As much as the kernel holds, while nothing arrives.
    assert_eq!(found("long", "one two reset:0 one"), "3781280 |");
    assert_eq!(found("long", "two reset:0 one"), "Connection reset by peer |");
}

#[test]
fn javas_sockets_give_a_real_jvms_output() {
    let mut w = java("Sockets", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Sockets.expected"));
    on_25("Sockets", include_str!("../guests/on25/Sockets.expected"));
}

/// The expected lines are a real JVM's on Linux 6.18; on macOS and Windows see `mac.rs` and `windows.rs`.
#[test]
fn a_read_ends_before_an_urgent_byte() {
    let mut w = java("Urgent", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Urgent.expected"));
}

/// The expected lines are a real JVM's on Linux 6.18: tenths of a second.
#[test]
fn a_close_with_a_linger_time_waits_until_all_has_arrived_or_the_time_is_over() {
    let mut w = java("Lingers", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Lingers.expected"));
}

/// A machine with IPv6, where [`java`] has none.
fn java_with_ipv6(main: &str) -> World {
    let mut w = from_the_start(CLASSES, main, Memory::plain());
    w.machines[0].set_ipv6();
    start(w)
}

/// Each expected line is one that a real JVM printed on Ubuntu 24.04; on macOS and Windows see `mac.rs` and `windows.rs`.
#[test]
fn with_ipv6_who_hears_whom_and_what_is_said_if_not_is_as_on_a_real_linux() {
    let mut w = java_with_ipv6("BothKinds");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/BothKinds.expected"));
}

/// What is expected is what a real JDK 21 printed on a Linux with IPv6 (6.8).
#[test]
fn groups_of_ipv6_are_joined_heard_and_left_as_on_a_real_linux() {
    let mut w = java_with_ipv6("GroupsOfSix");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/GroupsOfSix.expected"));
}

#[test]
fn what_stands_upon_sockets_works_over_ipv6() {
    let mut w = java_with_ipv6("OverSix");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/OverSix.expected"));
}

/// As on a real JVM: only its own reads end, and the other can go on writing.
#[test]
fn bytes_after_shutdown_input_are_thrown_away() {
    let mut w = java("ShutInput", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/ShutInput.expected"));
}

/// The kernel's own numbers among them are from Linux 6.18; on macOS see `mac.rs`.
#[test]
fn how_much_fits_into_sockets_and_who_may_bind_where_is_as_on_a_real_linux() {
    let mut w = java("Rooms", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    // A connection's room differs with the length of the writes there, and here it doesn't.
    let expected = include_str!("../guests/Rooms.expected").replace("room: 4242592", "room: 3909280");
    assert_eq!(w.console(0), expected);
}

/// Those of datagrams and of sockets with a path are a real Linux 6.18's to the byte.
#[test]
fn how_much_is_kept_for_a_reader_follows_the_room_that_was_asked_for() {
    let mut w = java("Smaller", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Smaller.expected"));
}

#[test]
fn room_that_is_asked_for_and_paths_of_sockets_have_the_limits_of_a_real_linux() {
    let mut w = java("Limited", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Limited.expected"));
}

#[test]
fn the_jdks_http_server_its_clients_and_channels_that_call_back_give_a_real_jvms_output() {
    let mut w = java("Web", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Web.expected"));
    on_25("Web", include_str!("../guests/Web.expected"));
}

#[test]
fn channels_that_begin_and_tell_later_give_a_real_jvms_output() {
    let mut w = java("Begun", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Begun.expected"));
    on_25("Begun", include_str!("../guests/Begun.expected"));
}

/// What two machines print, `m0` that serves and `m1` that asks, if this is done and then what is left. Of each
/// machine `serves` or `asks` goes until it waits.
fn machines(part: &str, order: &str) -> (String, String) {
    let mut w = from_the_start(CLASSES, "Machines", Memory::plain());
    let second = World { machines: w.machines.clone(), ..World::default() }.machines.remove(0);
    w.add(determino::os::Machine { name: "m1".into(), ..second });
    w.machines.iter_mut().for_each(|m| m.set_arguments(&[part.into()]));
    w.network.lossy = true;
    let mut w = start(w);
    for what in order.split(", ") {
        match what {
            "serves" => _ = w.run_thread(MAIN).unwrap(),
            "asks" => _ = w.run_thread((1, 0, 0)).unwrap(),
            step => w.must_step(step.parse().unwrap()).unwrap_or_else(|e| panic!("{step}: {e}")),
        }
    }
    // Not to the end: a server that nobody reaches waits for ever.
    w.run_cooperative(1_000_000).unwrap();
    (w.console(0).trim_end().to_string(), w.console(1).trim_end().to_string())
}

#[test]
fn a_machine_finds_another_by_name_and_is_refused_if_nothing_listens() {
    let both = |a: &str, b: &str| (a.to_string(), b.to_string());
    let heard = both("m0/10.0.0.1 heard 1 from m1", "answer 2");
    assert_eq!(machines("stream", "serves, asks"), heard);
    // Its request is there before the other listens. The server that comes after waits for ever.
    assert_eq!(machines("stream", "asks, arrive 1/2/0, asks"), both("", "ConnectException: Connection refused"));
    // Cut off, the kernel asks again until it gives up; a cut that heals before that isn't noticed.
    assert_eq!(machines("stream", "serves, cut 1/0, asks, mend 1/0"), heard);
    let late = both("", "ConnectException: Connection timed out");
    assert_eq!(machines("stream", "serves, cut 1/0, asks, tick 1/131000000000, asks"), late);
}

/// The expected lines are those of real JVMs, 21 and 25, on two network namespaces of Ubuntu 24.04.
#[test]
fn two_machines_with_ipv6_reach_each_other_by_either_kind_of_address_as_on_a_real_linux() {
    let mut w = from_the_start(CLASSES, "NearSix", Memory::plain());
    w.machines[0].set_ipv6();
    let second = World { machines: w.machines.clone(), ..World::default() }.machines.remove(0);
    w.add(determino::os::Machine { name: "m1".into(), ..second });
    for (m, part) in w.machines.iter_mut().zip(["serves", "m0"]) {
        m.set_arguments(&[part.into()]);
    }
    let mut w = start(w);
    w.run_thread(MAIN).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0).to_string() + &w.console(1), include_str!("../guests/NearSix.expected"));
}

#[test]
fn datagrams_are_lost_come_twice_and_in_another_order() {
    let served = |order: &str| {
        let (served, asked) = machines("datagram", order);
        assert_eq!(asked, "");
        served
            .replace(" from m1", "")
            .replace("SocketTimeoutException: Receive timed out", "no more")
            .replace('\n', ", ")
    };
    assert_eq!(served("serves, asks, deliver 1, deliver 2"), "got 1, got 2, no more");
    assert_eq!(served("serves, asks, deliver 2, deliver 1"), "got 2, got 1, no more");
    assert_eq!(served("serves, asks, lose 1"), "got 2, no more");
    assert_eq!(served("serves, asks, twice 1, deliver 2, deliver 1"), "got 1, got 2, got 1, no more");
}

#[test]
fn a_machine_that_lost_its_power_answers_an_old_connection_with_a_reset() {
    // The one that asks has its connection, and has sent its byte into the dark.
    let order = "serves, asks, arrive 1/2/0, arrive 1/2/0, power 0, asks, serves, asks";
    assert_eq!(machines("stream", order).1, "SocketException: Connection reset");
}

/// On Linux the kernel hands a datagram to the machine itself over within the call that sends it: a receive that doesn't
/// wait finds it right after, and a second send to a port that nobody has fails. Each line is what JDK 17 and 21 and a
/// Semeru 17 printed. It was "nothing yet" here, whichever way the run went.
#[test]
fn a_datagram_to_the_machine_itself_is_there_when_the_send_returns() {
    let expected = include_str!("../guests/AtOnce.expected");
    let mut w = start(from_the_start(CLASSES, "AtOnce", Memory::plain()));
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), expected);
    let mut w = start(from_the_start(CLASSES, "AtOnce", Memory::plain()));
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), expected);
}

#[test]
fn sockets_that_nobody_uses_dont_slow_the_steps_down() {
    let works = |sockets: &str| {
        let mut w = from_the_start(CLASSES, "Idle", Memory::plain());
        w.machines[0].set_arguments(&[sockets.into()]);
        let mut w = start(w);
        while !w.console(0).starts_with("open\n") {
            w.run_cooperative(1000).unwrap();
        }
        let began = std::time::Instant::now();
        w.run_cooperative(500_000).unwrap();
        assert_eq!(w.console(0), "open\n");
        began.elapsed()
    };
    // Looked through after every step they made it slower by a hundred times.
    let (few, many) = (works("1"), works("500"));
    assert!(many < few * 10, "{few:?} and {many:?}");
}

/// Memberships, who hears what, and what is refused. Held against JDK 21 and 25 on Linux without IPv6.
#[test]
fn datagrams_to_groups_come_to_who_joined_as_with_a_real_jvm() {
    let mut w = java("Rally", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Rally.expected"));
    on_25("Rally", include_str!("../guests/Rally.expected"));
}

/// Each member's copy travels by itself, and the sender hears its own unless it has turned that off.
#[test]
fn a_datagram_to_a_group_comes_to_each_machine_at_its_own_time_or_never() {
    let mut w = World::default();
    for name in ["ann", "quiet", "cas"] {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut m = java_machine(name, Memory::plain(), &classes, "Rally").unwrap();
        m.set_arguments(&[name.to_string()]);
        w.add(m);
    }
    let mut w = start(w);
    let on = |m: u32| (m, 0, 0);
    // All are in the group before anybody speaks.
    for m in 0..3 {
        while !matches!(w.next_request(on(m)).unwrap(), Some(Request::Net { call: NetCall::Send { .. }, .. })) {
            w.must_step(step(on(m))).unwrap();
        }
    }
    w.must_step(step(on(1))).unwrap();
    w.must_step(step(on(0))).unwrap();
    let to = |w: &World| w.network.travelling.iter().map(|p| (p.from, p.to)).collect::<Vec<_>>();
    assert_eq!(to(&w), [(1, 0), (1, 2), (0, 0), (0, 1), (0, 2)]);
    w.network.lossy = true;
    let number =
        |w: &World, from, to| w.network.travelling.iter().find(|p| (p.from, p.to) == (from, to)).unwrap().number;
    w.must_step(Step::Lose(number(&w, 1, 2))).unwrap();
    for (from, to) in [(0, 0), (1, 0), (0, 1), (0, 2)] {
        w.must_step(Step::Deliver(number(&w, from, to))).unwrap();
    }
    for m in 0..3 {
        w.run_thread(on(m)).unwrap();
    }
    let address = |m: usize| std::net::Ipv4Addr::from(w.machines[m].sockets.ip).to_string();
    let says =
        |all: &[(&str, usize)]| all.iter().map(|(n, m)| format!("{n} from {}\n", address(*m))).collect::<String>();
    assert_eq!(w.console(0), says(&[("ann", 0), ("quiet", 1)]));
    assert_eq!(w.console(1), says(&[("ann", 0)]));
    assert_eq!(w.console(2), says(&[("ann", 0)]));
}

#[test]
fn a_machine_is_reachable_unless_the_network_to_it_or_from_it_is_cut() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    for name in ["m0", "m1", "m2"] {
        let mut m = java_machine(name, Memory::plain(), &classes, "Reaches").unwrap();
        m.set_arguments(&["m1", "m2", "10.9.9.9"].map(String::from));
        w.add(m);
    }
    let mut w = start(w);
    w.must_step("cut 2/0".parse().unwrap()).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "itself: true\nm1: true\nm2: false\n10.9.9.9: false\n");
}

/// The console of a client that waits so many milliseconds for a connection to a server on another machine, with this
/// latency of the link there and of the one back.
fn round_trip(patience: &str, there: u32, back: u32) -> (World, String) {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    for (name, args) in [("server", &["server"][..]), ("client", &["client", patience])] {
        let mut m = java_machine(name, Memory::plain(), &classes, "RoundTrip").unwrap();
        m.set_arguments(&args.iter().map(|a| a.to_string()).collect::<Vec<_>>());
        w.add(m);
    }
    let mut w = start(w);
    w.must_step(format!("latency 1/0/{there}000000").parse().unwrap()).unwrap();
    w.must_step(format!("latency 0/1/{back}000000").parse().unwrap()).unwrap();
    while w.console(0).is_empty() {
        w.run_thread((0, 0, 0)).unwrap();
    }
    w.run_cooperative(u64::MAX).unwrap();
    let console = w.console(1);
    (w, console)
}

#[test]
fn what_is_sent_over_a_link_with_latency_arrives_after_that_time() {
    let (w, client) = round_trip("1000", 50, 50);
    let expected = "a datagram and its answer: 100\nconnected: 100\nno answer yet: 90\nanswered 5: 100\n";
    assert_eq!((client.as_str(), w.console(0).as_str()), (expected, "ready\nthe client's end: -1\n"));
    // Each way has its own.
    let (_, client) = round_trip("1000", 70, 5);
    assert_eq!(client, "a datagram and its answer: 75\nconnected: 75\nanswered 5: 75\n");
}

#[test]
fn a_timeout_shorter_than_a_round_trip_is_over_first() {
    let (w, client) = round_trip("99", 50, 50);
    assert_eq!(client, "a datagram and its answer: 100\nConnect timed out: 99\n");
    assert_eq!(w.console(0), "ready\nnobody came\n");
}

#[test]
fn what_is_on_its_way_keeps_the_latency_that_it_was_sent_with() {
    let mut w = asks_and_answers(false);
    w.must_step("latency 0/1/3000000000".parse().unwrap()).unwrap();
    w.run_thread(MAIN).unwrap();
    w.run_thread((1, 0, 0)).unwrap();
    // More than 32 bits of nanoseconds, too; and it is none that a machine has to itself.
    for (step, can) in [("latency 0/1/9000000000", true), ("latency 0/1/0", true), ("latency 0/0/5", false)] {
        assert_eq!(w.step(step.parse().unwrap()).unwrap(), can, "{step}");
    }
    assert!(!w.step(Step::Deliver(1)).unwrap());
    let [Step::Tick(0, cycles)] = w.can().unwrap()[..] else { panic!("{:?}", w.can()) };
    assert_eq!(cycles, 3 * w.machines[0].counter.hertz);
    w.must_step(Step::Tick(0, cycles)).unwrap();
    assert_eq!(w.can().unwrap(), [Step::Deliver(1)]);
}

/// Its monotonic clock begins again, and the network doesn't go by that.
#[test]
fn what_a_machine_has_sent_arrives_as_soon_though_its_power_fails() {
    let mut w = asks_and_answers(false);
    let hertz = w.machines[0].counter.hertz;
    w.must_step("latency 0/1/3000000000".parse().unwrap()).unwrap();
    w.must_step(Step::Tick(0, 10 * hertz)).unwrap();
    w.run_thread(MAIN).unwrap();
    w.run_thread((1, 0, 0)).unwrap();
    w.must_step(Step::Power(0)).unwrap();
    assert!(!w.step(Step::Deliver(1)).unwrap());
    w.must_step(Step::Tick(0, 3 * hertz)).unwrap();
    w.must_step(Step::Deliver(1)).unwrap();
}

fn asks_in_vain(does: &[&str]) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join(CLASSES);
    let mut w = World::default();
    for (i, what) in does.iter().enumerate() {
        let mut m = java_machine(&format!("m{i}"), Memory::plain(), &classes, "AsksInVain").unwrap();
        m.set_arguments(&[what.to_string()]);
        w.add(m);
    }
    w
}

#[test]
fn a_datagram_comes_to_who_asks_for_it_without_ever_waiting() {
    for (what, says) in [("receive", "1 2 3\n"), ("select", "{5000=2, 5001=1}\n"), ("nobody", "nobody is there\n")] {
        let mut w = asks_in_vain(&[what]);
        let ended = w.run(&Run { most: 30_000_000, ..Run::default() }).unwrap().0;
        assert_eq!((w.console(0).as_str(), ended), (says, Ended::Rests), "{what}");
    }
    // The answer comes from one who waits for the question.
    let mut w = asks_in_vain(&["answers", "far-asks"]);
    let ended = w.run(&Run { most: 30_000_000, ..Run::default() }).unwrap().0;
    assert_eq!((w.console(1).as_str(), ended), ("5\n", Ended::Rests));
    // Unless the network is held.
    let mut w = asks_in_vain(&["receive"]);
    let ended = w.run(&Run { most: 30_000_000, arrives: false, ..Run::default() }).unwrap().0;
    assert_eq!((w.console(0).as_str(), ended), ("", Ended::Long));
    assert_eq!(w.network.travelling.len(), 3);
}

/// To ask again and again lets no time go by.
#[test]
fn a_datagram_that_is_not_due_yet_does_not_come_to_who_asks_without_waiting() {
    let mut w = asks_in_vain(&["far", "sends"]);
    w.must_step("latency 1/0/5000000".parse().unwrap()).unwrap();
    let run = Run { most: 30_000_000, ..Run::default() };
    assert_eq!(w.run(&run).unwrap().0, Ended::Long);
    assert_eq!((w.console(0).as_str(), w.network.travelling.len()), ("", 1));
    let cycles = w.machines[1].counter.hertz / 200;
    w.must_step(Step::Tick(1, cycles)).unwrap();
    assert_eq!(w.run(&run).unwrap().0, Ended::Rests);
    assert_eq!(w.console(0), "7\n");
}

/// One to the machine itself comes right behind the send, and not when nothing else can happen: it was the run's last
/// step before, which is not what a kernel does.
#[test]
fn a_datagram_to_the_machine_itself_comes_to_who_waits_right_behind_the_send() {
    let start = asks_in_vain(&["waits"]);
    let mut w = start.clone();
    let (ended, n) = w.run(&Run { arrives: false, ..Run::default() }).unwrap();
    assert_eq!((ended, w.network.travelling.len()), (Ended::Rests, 1));
    let mut w = start.clone();
    let ended = w.run(&Run::default()).unwrap().0;
    assert_eq!((ended, w.network.travelling.len()), (Ended::Rests, 0));
    // Not as the last step: in as many steps as the held run took, where it was left over, it has arrived.
    let mut w = start.clone();
    w.run(&Run { most: n, ..Run::default() }).unwrap();
    assert_eq!(w.network.travelling.len(), 0);
}

/// Two machines with a link that takes a while, and datagrams that no step has sent.
fn injected(n: usize) -> World {
    let mut w = World::default();
    w.add(Machine::new("a"));
    w.add(Machine::new("b"));
    assert!(w.step(Step::Latency(0, 1, 1000)).unwrap());
    let of = |w: &World, m: usize| Address { ip: w.machines[m].sockets.ip.into(), port: 5000 };
    for _ in 0..n {
        let (from, to) = (of(&w, 0), of(&w, 1));
        w.inject_datagram(from, to, b"x").unwrap();
    }
    w
}

/// One that a script sends in the name of an address that no machine has starts next to its receiver. It is no
/// hand-over within a send of the machine's own: it comes by a step of the network, after those that were there before.
#[test]
fn an_injected_datagram_from_nowhere_comes_by_a_step_of_the_network() {
    let mut w = World::default();
    w.add(Machine::new("a"));
    let to = Address { ip: w.machines[0].sockets.ip.into(), port: 5000 };
    let nowhere = Address { ip: Ip::Four(0xcb00_7109), port: 53 };
    w.inject_datagram(nowhere, to, b"x").unwrap();
    assert_eq!((w.deliver_all(10).unwrap(), w.network.travelling.len()), (0, 1));
    // In the machine's own name it is as if the machine had sent it: there at once, and so is the answer that nobody
    // has the port.
    w.inject_datagram(Address { port: 6000, ..to }, to, b"y").unwrap();
    assert_eq!(w.deliver_all(10).unwrap(), 2);
    assert_eq!(w.network.travelling.iter().map(|p| p.number).collect::<Vec<_>>(), [1]);
}

#[test]
fn an_injected_datagram_takes_as_long_as_its_link_does() {
    let mut w = injected(1);
    assert!(!w.step(Step::Deliver(1)).unwrap());
    let [Step::Tick(0, n)] = w.can().unwrap()[..] else { panic!("{:?}", w.can()) };
    assert!(w.step(Step::Tick(0, n)).unwrap());
    assert_eq!(w.can().unwrap(), [Step::Deliver(1)]);
}

#[test]
fn a_step_that_cant_happen_changes_nothing() {
    let w = injected(1);
    for s in [Step::Deliver(1), Step::Deliver(99), Step::Thread(0, 0, 0), Step::Drain(1, 0, 0), Step::Latency(0, 9, 1)]
    {
        let mut after = w.clone();
        assert!(!after.step(s).unwrap(), "{s}");
        assert!(after == w && after.can().unwrap() == w.can().unwrap(), "{s}");
    }
}

#[test]
fn several_that_wait_for_the_same_moment_are_one_tick() {
    let w = injected(3);
    assert!(matches!(w.can().unwrap()[..], [Step::Tick(0, _)]), "{:?}", w.can());
}

/// Each kind of step, with small numbers for what it is about, along the run of a client and a server.
#[test]
fn a_step_is_done_or_changes_nothing() {
    const KINDS: [(&str, usize); 52] = [
        ("", 3),
        ("older ", 4),
        ("drain ", 3),
        ("later ", 3),
        ("late ", 5),
        ("reach ", 4),
        ("deliver ", 1),
        ("lose ", 1),
        ("twice ", 1),
        ("damage ", 1),
        ("arrive ", 3),
        ("reset ", 2),
        ("give-up ", 2),
        ("cut ", 2),
        ("mend ", 2),
        ("latency ", 3),
        ("bandwidth ", 3),
        ("send ", 2),
        ("page ", 3),
        ("commit ", 1),
        ("written ", 2),
        ("settle ", 1),
        ("collect ", 2),
        ("keep ", 3),
        ("first ", 3),
        ("forget ", 5),
        ("fail ", 3),
        ("short ", 4),
        ("delay ", 4),
        ("early ", 3),
        ("wake ", 3),
        ("shut ", 3),
        ("partly ", 4),
        ("overlook ", 3),
        ("high ", 3),
        ("element ", 4),
        ("compile ", 5),
        ("quick ", 4),
        ("discard ", 3),
        ("over ", 3),
        ("power ", 1),
        ("kill ", 2),
        ("signal ", 3),
        ("tick ", 2),
        ("set ", 2),
        ("disk-space ", 2),
        ("disk-latency ", 2),
        ("processors ", 2),
        ("open-files ", 2),
        ("refuse ", 3),
        ("tear ", 5),
        ("rot ", 4),
    ];
    let mut steps = vec![];
    for (kind, numbers) in KINDS {
        for n in 0..3u32.pow(numbers as u32) {
            let of: Vec<_> = (0..numbers as u32).map(|i| (n / 3u32.pow(i) % 3).to_string()).collect();
            steps.push(format!("{kind}{}", of.join("/")).parse::<Step>().unwrap());
        }
    }
    let mut wrong = std::collections::BTreeMap::new();
    for memory in ["x86", "arm", "power"] {
        let mut w = pair(memory);
        for round in 0..6 {
            let can = w.can().unwrap();
            for s in &can {
                assert_eq!(w.clone().step(*s), Ok(true), "{memory}, {round}: {s} was offered");
            }
            for s in &steps {
                let mut after = w.clone();
                if let Ok(false) = after.step(*s) {
                    if after != w || after.can().unwrap() != can {
                        wrong
                            .entry(s.to_string().split(' ').next().unwrap().to_string())
                            .or_insert((memory, round, *s));
                    }
                }
            }
            let most = 400 + 900 * round;
            w.run(&determino::drive::Run { most, ..Default::default() }).unwrap();
        }
    }
    assert!(wrong.is_empty(), "{wrong:#?}");
}

/// A server and a client that have started, with such memory.
fn pair(memory: &str) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    for (name, args) in [("server", &["server"][..]), ("client", &["client", "100"])] {
        let mut m = java_machine(name, Memory::named(memory).unwrap(), &classes, "RoundTrip").unwrap();
        m.set_arguments(&args.iter().map(|a| a.to_string()).collect::<Vec<_>>());
        w.add(m);
    }
    start(w)
}

/// Two machines with a program each that a test gives its calls, and a connection from the second to the first: what has it there,
/// and here.
fn connected(system: System) -> (World, (u32, u32), (u32, u32)) {
    let mut w = World::default();
    for name in ["server", "client"] {
        let mut m = empty_machine(name);
        m.set_system(system);
        let m = w.add(m);
        w.machines[m as usize].add_scripted(name, vec![]);
    }
    let listener = fd(does(&mut w, 0, "socket", &[]));
    does(&mut w, 0, "bind", &[&listener.to_string(), "7000"]);
    does(&mut w, 0, "listen", &[&listener.to_string()]);
    let here = fd(does(&mut w, 1, "socket", &[]));
    let ip = Ip::Four(w.machines[0].sockets.ip).to_string();
    connects(&mut w, here, &ip, "7000");
    rests(&mut w);
    let there = fd(does(&mut w, 0, "accept", &[&listener.to_string()]));
    let number = |w: &World, m: usize| {
        let all = &w.machines[m].sockets.sockets;
        *all.iter().find(|(_, s)| s.peer.is_some()).unwrap().0
    };
    let (theirs, ours) = (number(&w, 0), number(&w, 1));
    (w, (there, theirs), (here, ours))
}

fn fd(done: Option<CallResult>) -> u32 {
    match done {
        Some(CallResult::Open(fd)) => fd,
        Some(CallResult::Number(fd)) => fd as u32,
        other => panic!("{other:?}"),
    }
}

fn does(w: &mut World, m: u32, name: &str, words: &[&str]) -> Option<CallResult> {
    w.scripted_call(m, 0, Call::parse(name, words).unwrap()).unwrap()
}

/// It asks for the connection, and waits.
fn connects(w: &mut World, fd: u32, ip: &str, port: &str) {
    w.machines[1].set_scripted_call(0, Call::parse("connect", &[&fd.to_string(), ip, port]).unwrap()).unwrap();
    w.must_step(Step::Thread(1, 0, 0)).unwrap();
}

/// All happens that can without time; what is cut stays so.
/// Everything that can happen with no time going by.
fn rests(w: &mut World) {
    while let Some(s) = w.can().unwrap().into_iter().find(|s| !matches!(s, Step::Mend(..) | Step::Tick(..))) {
        w.must_step(s).unwrap();
    }
}

const HOUR: u64 = 3600;

fn goes_by(w: &mut World, m: u32, seconds: u64) {
    let hertz = w.machines[m as usize].counter.hertz;
    w.must_step(Step::Tick(m, seconds * hertz)).unwrap();
}

/// The end of a connection to a machine that began again is answered like anything else. But who has had the other's end, in order,
/// gets no reset for its own.
#[test]
fn an_end_that_finds_nobody_is_answered_with_a_reset() {
    let (mut w, _, (fd, ours)) = connected(System::Linux);
    w.must_step(Step::Power(0)).unwrap();
    let socket = w.machines[1].sockets.sockets.get_mut(&ours).unwrap();
    (socket.way.end, socket.shut_sending) = (true, true);
    rests(&mut w);
    let read = does(&mut w, 1, "read", &[&fd.to_string(), "9", ""]);
    assert_eq!(read, Some(CallResult::Error("ECONNRESET".into())));

    let (mut w, (there, _), (fd, _)) = connected(System::Linux);
    does(&mut w, 0, "close", &[&there.to_string()]);
    rests(&mut w);
    does(&mut w, 1, "says all", &[&fd.to_string()]);
    rests(&mut w);
    assert_eq!(does(&mut w, 1, "read", &[&fd.to_string(), "9", ""]), Some(CallResult::Bytes(vec![])));
}

/// The kernel sends again from when it gets no answer: that somebody didn't read for long is no reason.
#[test]
fn a_connection_outlives_a_short_cut_after_a_long_wait() {
    let (mut w, _, (fd, ours)) = connected(System::Linux);
    assert_eq!(does(&mut w, 1, "write", &[&fd.to_string(), "hello", ""]), Some(CallResult::Number(5)));
    goes_by(&mut w, 1, HOUR);
    w.must_step(Step::Cut(1, 0)).unwrap();
    assert!(!w.step(Step::GiveUp(1, ours)).unwrap());
    goes_by(&mut w, 1, 900);
    assert!(!w.step(Step::GiveUp(1, ours)).unwrap());
    goes_by(&mut w, 1, 30);
    w.must_step(Step::GiveUp(1, ours)).unwrap();
}

/// What arrives is there; but who sent it doesn't know, keeps it, and gives up in the end.
#[test]
fn what_arrives_without_an_answer_still_takes_up_room() {
    let (mut w, (there, _), (fd, ours)) = connected(System::Linux);
    w.must_step(Step::Cut(0, 1)).unwrap();
    assert_eq!(does(&mut w, 1, "write", &[&fd.to_string(), "hello", ""]), Some(CallResult::Number(5)));
    rests(&mut w);
    assert_eq!(does(&mut w, 0, "read", &[&there.to_string(), "9", ""]), Some(CallResult::Bytes(b"hello".into())));
    assert_eq!(w.machines[1].sockets.sockets[&ours].way.unanswered, 5);
    // Whole again: it hears of it, and has nothing to give up.
    let mut whole = w.clone();
    whole.must_step(Step::Mend(0, 1)).unwrap();
    goes_by(&mut whole, 1, HOUR);
    assert_eq!(whole.machines[1].sockets.sockets[&ours].way.unanswered, 0);
    assert!(!whole.step(Step::GiveUp(1, ours)).unwrap());
    goes_by(&mut w, 1, HOUR);
    w.must_step(Step::GiveUp(1, ours)).unwrap();
}

/// Nobody tells an idle end that the other machine has lost its power, or that it can't be reached: it has to ask.
#[test]
fn only_who_keeps_a_connection_alive_learns_that_the_other_end_is_gone() {
    use determino::net::sockets::options::{ASKED, ASKS_AFTER, ASKS_EVERY, KEEPS_ALIVE};
    let idle = |keeps: bool| {
        let (mut w, _, (fd, ours)) = connected(System::Linux);
        if keeps {
            let all = [(KEEPS_ALIVE, 1), (ASKS_AFTER, 60), (ASKS_EVERY, 10), (ASKED, 3)];
            w.machines[1].sockets.sockets.get_mut(&ours).unwrap().options.extend(all);
        }
        goes_by(&mut w, 1, HOUR);
        assert!(!w.step(Step::GiveUp(1, ours)).unwrap());
        (w, fd, ours)
    };
    let reads = |w: &mut World, fd: u32| does(w, 1, "read", &[&fd.to_string(), "9", ""]);

    let (mut w, fd, ours) = idle(true);
    w.must_step(Step::Power(0)).unwrap();
    goes_by(&mut w, 1, 59);
    assert!(!w.step(Step::GiveUp(1, ours)).unwrap());
    goes_by(&mut w, 1, 1);
    w.must_step(Step::GiveUp(1, ours)).unwrap();
    assert!(!w.step(Step::GiveUp(1, ours)).unwrap());
    w.must_step(Step::Reset(1, ours)).unwrap();
    assert_eq!(reads(&mut w, fd), Some(CallResult::Error("ECONNRESET".into())));

    let (mut w, fd, ours) = idle(true);
    w.must_step(Step::Cut(0, 1)).unwrap();
    goes_by(&mut w, 1, 89);
    assert!(!w.step(Step::GiveUp(1, ours)).unwrap());
    let mut whole = w.clone();
    whole.must_step(Step::Mend(0, 1)).unwrap();
    goes_by(&mut whole, 1, HOUR);
    assert!(!whole.step(Step::GiveUp(1, ours)).unwrap());
    goes_by(&mut w, 1, 1);
    w.must_step(Step::GiveUp(1, ours)).unwrap();
    assert_eq!(reads(&mut w, fd), Some(CallResult::Error("ETIMEDOUT".into())));

    for lost in [Step::Power(0), Step::Cut(0, 1)] {
        let (mut w, _, ours) = idle(false);
        w.must_step(lost).unwrap();
        goes_by(&mut w, 1, 24 * HOUR);
        assert!(!w.step(Step::GiveUp(1, ours)).unwrap());
    }
}

/// A listener has room for only so many that are on their way.
#[test]
fn a_connection_whose_other_end_lost_its_power_before_it_was_there_goes() {
    let (mut w, ..) = connected(System::Mac);
    let fd = fd(does(&mut w, 1, "socket", &[]));
    let ip = Ip::Four(w.machines[0].sockets.ip).to_string();
    connects(&mut w, fd, &ip, "7000");
    let asks = *w.machines[1].sockets.sockets.keys().last().unwrap();
    w.must_step(Step::Arrive(1, asks, 0)).unwrap();
    w.must_step(Step::Power(1)).unwrap();
    let count = w.machines[0].sockets.sockets.len();
    let waits = *w.machines[0].sockets.sockets.keys().last().unwrap();
    assert!(!w.step(Step::GiveUp(0, waits)).unwrap());
    goes_by(&mut w, 0, 75);
    w.must_step(Step::GiveUp(0, waits)).unwrap();
    assert_eq!(w.machines[0].sockets.sockets.len(), count - 1);
}

#[test]
fn a_link_is_free_again_after_a_power_failure() {
    let (mut w, ..) = connected(System::Linux);
    goes_by(&mut w, 1, HOUR);
    w.must_step(Step::Bandwidth(1, 0, 1000)).unwrap();
    let fd = fd(does(&mut w, 1, "datagram socket", &[]));
    let ip = Ip::Four(w.machines[0].sockets.ip).to_string();
    does(&mut w, 1, "send to", &[&fd.to_string(), &ip, "5000", &"x".repeat(2000)]);
    w.must_step(Step::Power(1)).unwrap();
    let m = &w.machines[1];
    let busy = w.network.bandwidth[&(1, 0)].busy - m.clocks.read(&m.counter, Clock::Monotonic);
    assert!((1_900_000_000..3_000_000_000).contains(&busy), "{busy}");
}

/// As seen on Linux 6.18.
#[test]
fn a_connection_from_the_loopback_address_doesnt_leave_the_machine() {
    let (mut w, ..) = connected(System::Linux);
    let sockets = &mut w.machines[1].sockets;
    let n = sockets.socket(Kind::Stream);
    sockets.at(n).local = Address { ip: Ip::Four(0x7f00_0001), port: 4000 };
    let to = |ip| Some(Address { ip: Ip::Four(ip), port: 7000 });
    assert!(matches!(sockets.connect(n, to(0x0a00_0001), 0), Err("EINVAL")));
}

/// Linux chooses among those by a number that it makes up, so each can have it.
#[test]
fn a_connection_to_a_port_that_several_share_can_come_to_each_of_them() {
    for (system, count) in [(System::Linux, 2), (System::Mac, 1)] {
        let (mut w, ..) = connected(system);
        let mut fds = vec![];
        for _ in 0..2 {
            let fd = fd(does(&mut w, 0, "socket", &[])).to_string();
            let sockets = &mut w.machines[0].sockets;
            let n = *sockets.sockets.keys().last().unwrap();
            sockets.at(n).options.insert(determino::net::sockets::options::REUSE_PORT, 1);
            does(&mut w, 0, "bind", &[&fd, "7100"]);
            does(&mut w, 0, "listen", &[&fd]);
            fds.push(fd);
        }
        let fd = fd(does(&mut w, 1, "socket", &[]));
        let ip = Ip::Four(w.machines[0].sockets.ip).to_string();
        connects(&mut w, fd, &ip, "7100");
        let ways: Vec<Step> = w.can().unwrap().into_iter().filter(|s| matches!(s, Step::Arrive(1, ..))).collect();
        assert_eq!(ways.len(), count, "{ways:?}");
        for (way, mine) in ways.iter().zip(&fds) {
            let mut w = w.clone();
            w.must_step(*way).unwrap();
            rests(&mut w);
            for fd in &fds {
                assert_eq!(does(&mut w, 0, "accept", &[fd]).is_some(), fd == mine);
            }
        }
    }
}
