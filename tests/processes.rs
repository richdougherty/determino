//! Several processes on one machine.

use determino::drive::{java_machine_on, started, Java};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::os::flags;
use determino::played::{Call, Told};
use determino::script::Run;
use determino::world::{Step, World};
use std::path::Path;

fn takes(jdk: Image, memory: Memory, disk: &str) -> World {
    let mut m = java_machine_on(jdk, "m0", memory, Path::new("guests/classes"), None, "Takes").unwrap();
    m.arguments(&[disk.into(), "one".into(), "waits".into()]);
    let mut w = World::default();
    w.add(started(m).unwrap());
    w
}

fn another(w: &mut World, disk: &str, name: &str) -> u32 {
    let arguments = vec![disk.into(), name.into()];
    w.java(0, &Java { main: "Takes", arguments, ..Java::default() }, true).unwrap()
}

/// Everybody goes on until nobody can but by time, which stands still.
fn rests(w: &mut World) {
    w.run(&Run { time: false, ..Run::default() }).unwrap();
}

fn said(bytes: &[u8]) -> String {
    String::from_utf8_lossy(bytes).replace("\r\n", "\n")
}

fn on_each_system() -> Vec<(Image, &'static str, i32)> {
    let mut all = vec![(Image::of_this_computer().unwrap(), "/tmp", 137)];
    for (home, disk, status) in [("JDK21_MAC", "/tmp", 137), ("JDK21_WINDOWS", "C:\\", 1)] {
        if let Some(home) = std::env::var_os(home) {
            all.push((Image::of(Path::new(&home)).unwrap(), disk, status));
        }
    }
    all
}

/// A real JVM's two processes say the same.
#[test]
fn a_file_lock_of_a_process_that_is_killed_goes_to_the_next_which_sees_what_it_stored() {
    for (jdk, disk, status) in on_each_system() {
        for memory in ["plain", "x86", "arm"] {
            let mut w = takes(jdk.clone(), Memory::named(memory).unwrap(), disk);
            // Of two that start together either may be the first at the lock.
            rests(&mut w);
            let two = another(&mut w, disk, "two");
            assert_eq!(two, 1);
            rests(&mut w);
            assert_eq!(said(&w.machines[0].console), "one has turn 1\n");
            // It can be written down in between, and goes on the same.
            let mut again: World = serde_json::from_str(&serde_json::to_string(&w).unwrap()).unwrap();
            for w in [&mut w, &mut again] {
                w.must(Step::Kill(0, 0)).unwrap();
                assert!(!w.step(Step::Kill(0, 0)).unwrap(), "it has ended");
                w.finish().unwrap();
                assert_eq!(said(&w.machines[0].console), "one has turn 1\ntwo has turn 2\ntwo is done\n");
                let ends = w.machines[0].processes.iter().map(|p| p.ended).collect::<Vec<_>>();
                assert_eq!(ends, [Some(status), Some(0)]);
                assert_eq!(said(&w.machines[0].processes[1].output), "two has turn 2\ntwo is done\n");
            }
            assert!(w == again);
        }
    }
}

#[test]
fn a_power_failure_starts_only_the_first_again() {
    let mut w = takes(Image::of_this_computer().unwrap(), Memory::plain(), "/tmp");
    another(&mut w, "/tmp", "two");
    w.must(Step::Power(0)).unwrap();
    assert_eq!(w.machines[0].processes.len(), 1);
    assert_eq!(another(&mut w, "/tmp", "three"), 1);
}

fn number(told: Option<Told>) -> u32 {
    match told {
        Some(Told::Open(fd)) => fd,
        other => panic!("nothing was opened: {other:?}"),
    }
}

/// The JVM waits for a lock that a process has that the test plays.
#[test]
fn a_process_that_is_played_holds_a_lock_until_it_is_killed() {
    for (jdk, disk, _) in on_each_system() {
        let mut m = java_machine_on(jdk, "m0", Memory::plain(), Path::new("guests/classes"), None, "Takes").unwrap();
        m.arguments(&[disk.into(), "one".into()]);
        let mut w = World::default();
        w.add(started(m).unwrap());
        let p = w.machines[0].plays("backup", vec!["--all".into()]);
        assert!(!w.step(Step::Thread(0, p, 0)).unwrap(), "it was told nothing yet");
        let path = format!("{disk}/turns");
        let none = w.plays(0, p, Call::Open { path: path.clone(), flags: flags::READ_AND_WRITE, mode: 0 }).unwrap();
        assert_eq!(none, Some(Told::Error("ENOENT".into())));
        let flags = flags::READ_AND_WRITE | flags::MAKE;
        let fd = number(w.plays(0, p, Call::Open { path, flags, mode: 0o644 }).unwrap());
        let write = Call::Write { fd, bytes: vec![0, 0, 0, 41], at: None };
        assert_eq!(w.plays(0, p, write).unwrap(), Some(Told::Number(4)));
        let lock = |waits| Call::Lock { fd, from: 100, count: 1, shared: false, waits };
        assert_eq!(w.plays(0, p, lock(true)).unwrap(), Some(Told::Truth(true)));
        rests(&mut w);
        assert_eq!(w.console(0), "");
        let mut lets_go = w.clone();
        w.must(Step::Kill(0, p)).unwrap();
        assert!(w.plays(0, p, lock(true)).is_err(), "it has ended");
        w.finish().unwrap();
        assert_eq!(said(&w.machines[0].console), "one has turn 42\none is done\n");

        let w = &mut lets_go;
        assert_eq!(w.plays(0, p, Call::Unlock { fd, from: 100, count: 1 }).unwrap(), Some(Told::Nothing));
        w.until((0, 0, 0), "write").unwrap();
        // Now the JVM has it. Whoever would wait has done nothing.
        let as_it_was = w.clone();
        assert_eq!(w.plays(0, p, lock(true)).unwrap(), None);
        assert!(*w == as_it_was);
        assert_eq!(w.plays(0, p, lock(false)).unwrap(), Some(Told::Truth(false)));
        // Unless it is to wait: then it has the lock once the JVM lets it go.
        w.machines[0].tells_it(p, lock(true)).unwrap();
        assert!(w.can().unwrap().contains(&Step::Thread(0, p, 0)));
        w.must(Step::Thread(0, p, 0)).unwrap();
        assert_eq!(w.machines[0].played(p).unwrap().told(), None);
        let copy: World = serde_json::from_str(&serde_json::to_string(&w).unwrap()).unwrap();
        for mut w in [w.clone(), copy] {
            w.finish().unwrap();
            assert_eq!(w.machines[0].played(p).unwrap().told(), Some(Told::Truth(true)));
            assert_eq!(w.plays(0, p, Call::Exit { status: 3 }).unwrap(), Some(Told::Nothing));
            assert_eq!(w.machines[0].processes[p as usize].ended, Some(3));
        }
    }
}
