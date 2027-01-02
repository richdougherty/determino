//! System calls that a script lets fail, or do only a part.

use crate::support::*;
use determino::drive::Who;
use determino::guest::Request;
use determino::memory::Memory;
use determino::os::Program;
use determino::world::{Step, World};

/// After `main` and the JDK's cleaner.
const CLIENT: Who = (0, 0, 2);

/// The JDK keeps for ten seconds that there is no such name.
const CACHED: &str = "java.net.UnknownHostException: m0";

fn refused(what: &str) -> World {
    let mut w = from_the_start(CLASSES, "Refused", Memory::plain());
    let Program::Jvm(j) = &mut w.machines[0].processes[0].program else { panic!("a JVM") };
    j.arguments = vec![what.into()];
    start(w)
}

/// Until the thread stands before such a call, of the program's own. The others go on only when it can't.
fn until_call(w: &mut World, who: Who, is: impl Fn(&Request) -> bool) {
    while !w.machines[0].system_call(who.1, who.2).unwrap().is_some_and(|r| is(&r)) {
        if !w.step(step(who)).unwrap() {
            let s = w.can().unwrap().into_iter().next().expect("it never came to it");
            w.must_step(s).unwrap();
        }
    }
}

fn told_after(what: &str, is: impl Fn(&Request) -> bool, says: &str) -> String {
    let mut w = refused(what);
    until_call(&mut w, MAIN, is);
    w.must_step(says.parse().unwrap()).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0)
}

#[test]
fn a_call_that_fails_is_told_in_javas_words_and_the_next_goes_well() {
    let io = |what| format!("java.io.IOException: {what}");
    let full = io("No space left on device");
    type Is = fn(&Request) -> bool;
    let cases: &[(&str, Is, &str, String, &str)] = &[
        ("stream", |r| matches!(r, Request::Write { .. }), "ENOSPC", full.clone(), "10"),
        ("channel", |r| matches!(r, Request::Write { .. }), "EIO", io("Input/output error"), "10 of 10"),
        ("force", |r| matches!(r, Request::Sync { .. }), "EIO", io("Input/output error"), "safe"),
        ("read", |r| matches!(r, Request::Read { .. }), "EIO", io("Input/output error"), "10 bytes"),
        ("size", |r| matches!(r, Request::Resize { .. }), "ENOSPC", full, "5"),
        (
            "stream",
            |r| matches!(r, Request::Open { .. }),
            "EMFILE",
            "java.io.FileNotFoundException: /tmp/refused (Too many open files)".into(),
            "10",
        ),
        ("stream", |r| matches!(r, Request::Close { .. }), "EIO", io("Input/output error"), "10"),
        (
            "move",
            |r| matches!(r, Request::Path { .. }),
            "EXDEV",
            "java.nio.file.AtomicMoveNotSupportedException: /tmp/refused -> /tmp/moved: Invalid cross-device link"
                .into(),
            "false true",
        ),
        ("rename", |r| matches!(r, Request::Path { .. }), "EACCES", "false".into(), "true"),
        ("name", |r| matches!(r, Request::LookUp(_)), "ENOENT", "java.net.UnknownHostException: m0".into(), CACHED),
        (
            "listen",
            |r| matches!(r, Request::Net { call: determino::guest::NetCall::Bind(_), .. }),
            "EACCES",
            "java.net.BindException: Permission denied".into(),
            "80",
        ),
    ];
    for (what, is, error, first, again) in cases {
        let said = told_after(what, is, &format!("fail 0/0/0/{error}"));
        assert!(said.starts_with(&format!("{what}: {first}")), "{what} {error}: {said}");
        assert!(said.ends_with(&format!("again: {again}\n")), "{what} {error}: {said}");
    }
}

/// A channel says how much it has written; a stream goes on until all is written.
#[test]
fn a_short_write_is_seen_through_a_channel_and_made_good_by_a_stream() {
    let writes = |r: &Request| matches!(r, Request::Write { .. });
    assert_eq!(told_after("channel", writes, "short 0/0/0/3"), "channel: 3 of 10\nagain: 10 of 10\n");
    assert_eq!(told_after("stream", writes, "short 0/0/0/3"), "stream: 10\nagain: 10\n");
}

#[test]
fn a_short_read_is_seen_through_a_stream_and_made_good_by_whoever_wants_all() {
    let reads = |r: &Request| matches!(r, Request::Read { .. });
    assert_eq!(told_after("read", reads, "short 0/0/0/3"), "read: 3 bytes\nagain: 10 bytes\n");
    assert_eq!(told_after("string", reads, "short 0/0/0/3"), "string: 0123456789\nagain: 0123456789\n");
}

/// Who sleeps in a call no longer does, and the socket can still be used.
#[test]
fn a_call_that_a_thread_sleeps_in_can_fail() {
    let mut w = refused("socket");
    until_call(&mut w, MAIN, |r| matches!(r, Request::Net { call: determino::guest::NetCall::Accept, .. }));
    let sleeps = |w: &World| !w.machines[0].processes[0].calls.is_empty();
    while !sleeps(&w) {
        w.must_step(step(MAIN)).unwrap();
    }
    w.must_step("fail 0/0/0/EMFILE".parse().unwrap()).unwrap();
    assert!(!sleeps(&w));
    w.run_cooperative(u64::MAX).unwrap();
    assert!(w.console(0).contains("socket: java.io.IOException: Too many open files"), "{}", w.console(0));
}

#[test]
fn a_connection_can_be_refused_though_somebody_listens() {
    let mut w = refused("connect");
    while w.machines[0].processes[0].threads.ever() < 3 {
        w.must_step(step(MAIN)).unwrap();
    }
    until_call(&mut w, CLIENT, |r| matches!(r, Request::Net { call: determino::guest::NetCall::Connect(_), .. }));
    assert_eq!(w.possible_errors(CLIENT).unwrap()[0], "ECONNREFUSED");
    w.must_step("fail 0/0/2/ECONNREFUSED".parse().unwrap()).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    let said = w.console(0);
    assert!(said.starts_with("client: java.net.ConnectException: Connection refused\nconnect: waited\n"), "{said}");
}

/// Not where the JVM reads for itself, nor where nothing is asked of the system, nor by more than there is.
#[test]
fn what_is_no_system_call_of_the_programs_cannot_fail_so() {
    let mut w = refused("channel");
    assert_eq!(w.step("fail 0/0/0/EIO".parse().unwrap()), Ok(false));
    until_call(&mut w, MAIN, |r| matches!(r, Request::Write { .. }));
    // Those of a socket aren't among them.
    assert_eq!(w.possible_errors(MAIN).unwrap(), ["ENOSPC", "EIO", "EFBIG"]);
    assert_eq!(w.step("short 0/0/0/10".parse().unwrap()), Ok(false));
    assert_eq!(w.step("short 0/0/0/0".parse().unwrap()), Ok(false));
}

/// Its interfaces have the addresses that are known without the name.
#[test]
fn a_machine_whose_own_name_has_no_address_lists_its_interfaces() {
    let mut w = from_the_start(CLASSES, "OwnAddresses", Memory::plain());
    w.machines[0].set_ipv6();
    let mut w = start(w);
    let mut refused = 0;
    loop {
        let looks_up = matches!(w.machines[0].system_call(MAIN.1, MAIN.2).unwrap(), Some(Request::LookUp(_)));
        if looks_up {
            w.must_step("fail 0/0/0/ENOENT".parse().unwrap()).unwrap();
            refused += 1;
        } else if !w.step(step(MAIN)).unwrap() {
            let Some(s) = w.can().unwrap().into_iter().next() else { break };
            w.must_step(s).unwrap();
        }
    }
    assert_ne!(refused, 0);
    assert_eq!(w.console(0), "eth0 [127.0.0.1]\nlo [0:0:0:0:0:0:0:1%lo, 127.0.0.1]\nnull\n");
}

/// A signal that nobody has asked for: a JVM prints its threads at the one, and goes on at others.
#[test]
fn a_signal_does_what_it_does_by_itself() {
    let mut w = refused("write");
    for signal in [3, 13, 17, 18, 25, 28] {
        assert!(w.step(Step::Signal(0, 0, signal)).unwrap());
        assert_eq!(w.machines[0].processes[0].ended, None, "{signal}");
    }
    let before = w.clone();
    for signal in [19, 20, 21, 22] {
        let stop = w.step(Step::Signal(0, 0, signal)).unwrap_err().to_string();
        assert_eq!(stop, format!("not modelled: a process stopped by signal {signal} isn't modelled"));
    }
    assert!(w == before);
    assert!(w.step(Step::Signal(0, 0, 15)).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert!(w.machines[0].processes[0].ended.is_some());
}

/// What can go wrong now is a list of steps, each of which can be done.
#[test]
fn the_faults_that_can_be_brought_about_now_are_listed_as_steps() {
    use determino::drive::Part;
    let mut w = refused("write");
    until_call(&mut w, MAIN, |r| matches!(r, Request::Write { .. }));
    let faults = w.faults().unwrap();
    let of = |part: Part| faults.iter().filter(|f| f.0 == part).map(|f| f.1.to_string()).collect::<Vec<_>>();
    let calls = of(Part::Call);
    assert!(calls.contains(&"fail 0/0/0/EPIPE".to_string()), "{calls:?}");
    assert!(calls.contains(&"short 0/0/0/1".to_string()), "{calls:?}");
    assert_eq!(of(Part::Process), ["signal 0/0/15", "kill 0/0"]);
    assert_eq!(of(Part::Machine), ["power 0"]);
    assert_eq!(of(Part::Network), [] as [&str; 0]);
    for (_, s) in faults {
        assert_eq!(w.clone().step(s), Ok(true), "{s}");
    }
}

/// A partition is the cuts between the groups, and healing mends them all.
#[test]
fn a_partition_cuts_every_link_between_its_groups_and_healing_mends_them() {
    let mut w = World::default();
    for name in ["m0", "m1", "m2"] {
        w.add(determino::drive::empty_machine(name));
    }
    let cuts = w.partition(&[vec![0, 1]]);
    let told: Vec<_> = cuts.iter().map(|s| s.to_string()).collect();
    assert_eq!(told, ["cut 0/2", "cut 1/2", "cut 2/0", "cut 2/1"]);
    cuts.into_iter().for_each(|s| w.must_step(s).unwrap());
    assert_eq!(w.partition(&[vec![0, 1], vec![2]]), []);
    assert!(w.faults().unwrap().iter().any(|f| f.1.to_string() == "mend 0/2"));
    let mends = w.heal();
    assert_eq!(mends.len(), 4);
    mends.into_iter().for_each(|s| w.must_step(s).unwrap());
    assert_eq!(w.heal(), []);
}
