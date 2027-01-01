//! Several processes on one machine.

use determino::drive::Run;
use determino::drive::{java_machine_on, started, Java};
use determino::guest::scripted::{Call, CallResult};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::os::flags;
use determino::world::{Step, World};
use std::path::Path;

fn takes(jdk: Image, memory: Memory, disk: &str) -> World {
    let mut m = java_machine_on(jdk, "m0", memory, Path::new("tests/guests/classes"), None, "Takes").unwrap();
    m.set_arguments(&[disk.into(), "one".into(), "waits".into()]);
    let mut w = World::default();
    w.add(started(m).unwrap());
    w
}

fn another(w: &mut World, disk: &str, name: &str) -> u32 {
    let arguments = vec![disk.into(), name.into()];
    w.add_jvm(0, &Java { main: "Takes", arguments, ..Java::default() }, true).unwrap()
}

/// Everybody goes on until nobody can but by time, which stands still.
fn rests(w: &mut World) {
    w.run(&Run { time: 0, ..Run::default() }).unwrap();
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
                w.must_step(Step::Kill(0, 0)).unwrap();
                assert!(!w.step(Step::Kill(0, 0)).unwrap(), "it has ended");
                w.run_cooperative(u64::MAX).unwrap();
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
    w.must_step(Step::Power(0)).unwrap();
    assert_eq!(w.machines[0].processes.len(), 1);
    assert_eq!(another(&mut w, "/tmp", "three"), 1);
}

fn number(told: Option<CallResult>) -> u32 {
    match told {
        Some(CallResult::Open(fd)) => fd,
        other => panic!("nothing was opened: {other:?}"),
    }
}

/// The JVM waits for a lock that a scripted process has.
#[test]
fn a_process_that_is_played_holds_a_lock_until_it_is_killed() {
    for (jdk, disk, _) in on_each_system() {
        let mut m =
            java_machine_on(jdk, "m0", Memory::plain(), Path::new("tests/guests/classes"), None, "Takes").unwrap();
        m.set_arguments(&[disk.into(), "one".into()]);
        let mut w = World::default();
        w.add(started(m).unwrap());
        let p = w.machines[0].add_scripted("backup", vec!["--all".into()]);
        assert!(!w.step(Step::Thread(0, p, 0)).unwrap(), "it was told nothing yet");
        let path = format!("{disk}/turns");
        let none =
            w.scripted_call(0, p, Call::Open { path: path.clone(), flags: flags::READ_AND_WRITE, mode: 0 }).unwrap();
        assert_eq!(none, Some(CallResult::Error("ENOENT".into())));
        let flags = flags::READ_AND_WRITE | flags::MAKE;
        let fd = number(w.scripted_call(0, p, Call::Open { path, flags, mode: 0o644 }).unwrap());
        let write = Call::Write { fd, bytes: vec![0, 0, 0, 41], at: None };
        assert_eq!(w.scripted_call(0, p, write).unwrap(), Some(CallResult::Number(4)));
        let lock = |waits| Call::Lock { fd, from: 100, count: 1, shared: false, waits };
        assert_eq!(w.scripted_call(0, p, lock(true)).unwrap(), Some(CallResult::Truth(true)));
        rests(&mut w);
        assert_eq!(w.console(0), "");
        let (mut lets_go, mut dark) = (w.clone(), w.clone());
        // Nor does a lock outlast the machine.
        dark.must_step(Step::Power(0)).unwrap();
        dark.run_cooperative(u64::MAX).unwrap();
        assert!(said(&dark.machines[0].console).ends_with("one is done\n"));
        w.must_step(Step::Kill(0, p)).unwrap();
        assert!(w.scripted_call(0, p, lock(true)).is_err(), "it has ended");
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(said(&w.machines[0].console), "one has turn 42\none is done\n");

        let w = &mut lets_go;
        assert_eq!(w.scripted_call(0, p, Call::Unlock { fd, from: 100, count: 1 }).unwrap(), Some(CallResult::Nothing));
        w.run_until((0, 0, 0), "write").unwrap();
        // Now the JVM has it. Whoever would wait has done nothing.
        let as_it_was = w.clone();
        assert_eq!(w.scripted_call(0, p, lock(true)).unwrap(), None);
        assert!(*w == as_it_was);
        assert_eq!(w.scripted_call(0, p, lock(false)).unwrap(), Some(CallResult::Truth(false)));
        // Unless it is to wait: then it has the lock once the JVM lets it go.
        w.machines[0].set_scripted_call(p, lock(true)).unwrap();
        assert!(w.can().unwrap().contains(&Step::Thread(0, p, 0)));
        w.must_step(Step::Thread(0, p, 0)).unwrap();
        assert_eq!(w.machines[0].scripted(p).unwrap().result(), None);
        let copy: World = serde_json::from_str(&serde_json::to_string(&w).unwrap()).unwrap();
        for mut w in [w.clone(), copy] {
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.machines[0].scripted(p).unwrap().result(), Some(CallResult::Truth(true)));
            assert_eq!(w.scripted_call(0, p, Call::Exit { status: 3 }).unwrap(), Some(CallResult::Nothing));
            assert_eq!(w.machines[0].processes[p as usize].ended, Some(3));
        }
    }
}

fn runs(jdk: Image, main: &str, options: &[&str]) -> World {
    let mut m = java_machine_on(jdk, "m0", Memory::plain(), Path::new("tests/guests/classes"), None, main).unwrap();
    options.iter().for_each(|o| m.add_option(o).unwrap());
    let mut w = World::default();
    w.add(started(m).unwrap());
    w
}

const SPAWNS: &str = "[echo, two words, ] in DIR DIR/x
hello
by the child
read a line
read another
errors: a word of error
253 false 253
out
err / 7
from the child
inherited: 0
file: [from the child, from the child]
ready
process hasn't exited
children: 1 alive: true parent: true
ends in 10 ms: false
hook 143
ready
process hasn't exited
children: 1 alive: true parent: true
ends in 10 ms: false
null 137
";

/// As on a real JVM: what a child gets and gives, where its output goes, how it ends, and what can't be started. For Windows
/// that is from the JDK's sources and Microsoft's pages, and wasn't held against a real one.
#[test]
fn a_program_starts_other_jvms() {
    for (jdk, _, status) in on_each_system() {
        let is_windows = status == 1;
        let mut w = runs(jdk, "Spawns", &[]);
        w.run_cooperative(u64::MAX).unwrap();
        let all = said(&w.machines[0].console);
        let mut expected = SPAWNS.to_string();
        let mut why = ["error: 2 (No such file or directory) ", "error: 13 (Permission denied) "]
            .map(|e| format!("Exec failed, {e}"));
        let mut whys = [0, 0, 1, 1].map(|n: usize| why[n].clone());
        if is_windows {
            // The whole number, and nobody is asked.
            for (a, b) in [
                ("DIR/x", r"DIR\x"),
                ("253", "-3"),
                ("hasn't", "has not"),
                ("hook 143", "null 1"),
                ("null 137", "null 1"),
            ] {
                expected = expected.replace(a, b);
            }
            why = ["2, The system cannot find the file specified", "5, Access is denied"].map(String::from);
            // The last but one is a file of text.
            let text = "193, %1 is not a valid Win32 application";
            whys = [&why[0], "267, The directory name is invalid", text, &why[1]]
                .map(|e| format!("CreateProcess error={e}"));
        }
        assert!(all.starts_with(&expected), "{all}");
        let (_, rest) = all.split_at(expected.len());
        // Each comes twice: with the program's name before it, and as its cause.
        let causes: Vec<_> = rest.lines().filter_map(|l| l.strip_prefix("java.io.IOException: ")).collect();
        let causes: Vec<_> = causes.into_iter().filter(|l| !l.starts_with("Cannot run")).collect();
        assert_eq!(causes, whys);
        // Nothing is left open, and nobody is left.
        assert!(w.machines[0].open.is_empty());
        assert!(w.machines[0].processes.iter().all(|p| p.ended.is_some()));
    }
}

/// As on a real JVM. The kernel is given these names as they are, and knows the process's directory.
#[test]
fn a_process_watches_and_binds_from_its_own_directory() {
    let mut w = runs(Image::of_this_computer().unwrap(), "Relative", &[]);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(said(&w.machines[0].console), "ENTRY_CREATE socket\ntrue true\n0 [socket]\n");
}

/// On a real JVM on Linux it is the same.
#[test]
fn who_waits_for_a_process_can_be_interrupted() {
    for (jdk, disk, status) in on_each_system() {
        let is_windows = status == 1;
        let mut m =
            java_machine_on(jdk, "m0", Memory::plain(), Path::new("tests/guests/classes"), None, "Awaited").unwrap();
        m.set_arguments(&["sleeper".into(), "100".into()]);
        let program = if is_windows { r"C:\Windows\sleeper.exe" } else { "/usr/bin/sleeper" };
        m.register_scripted_program(program).unwrap();
        let mut w = World::default();
        w.add(started(m).unwrap());
        w.run_cooperative(u64::MAX).unwrap();
        let end = if is_windows { 1 } else { 143 };
        let expected = format!("interrupted false true\ninterrupted false true\n{end} true false\n");
        assert_eq!(said(&w.machines[0].console), expected, "{disk}");
        assert_eq!(w.machines[0].command(1), ["sleeper", "100"]);
    }
}

/// Java puts quotes around a word with a blank, but does nothing about those within; and `java.exe` looks for the names that
/// a star stands for. The words without a star were seen on a real Windows, and a star alone.
#[test]
fn a_program_is_told_of_the_words_that_its_system_makes_of_a_line() {
    for (jdk, _, status) in on_each_system() {
        let file = if status == 1 { "tests/guests/onwindows/Words.expected" } else { "tests/guests/Words.expected" };
        let mut w = runs(jdk, "Words", &[]);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(said(&w.machines[0].console), std::fs::read_to_string(file).unwrap());
    }
}

/// All as on a real Windows Server 2025, and that a name without quotes goes on to the next blank.
#[test]
fn windows_finds_a_program_by_the_line_it_is_given() {
    let Some((jdk, ..)) = on_each_system().into_iter().find(|s| s.2 == 1) else { return };
    let mut m = java_machine_on(jdk, "m0", Memory::plain(), Path::new("tests/guests/classes"), None, "Finds").unwrap();
    for program in ["only.exe", "both.exe", "my tool.exe", "other.txt", "bare", "two.parts.exe", "sub.exe"] {
        m.register_scripted_program(&format!("C:\\t\\{program}")).unwrap();
    }
    m.register_scripted_program(r"C:\Windows\System32\hostname.exe").unwrap();
    for text in ["both", "text", "empty.exe"] {
        m.disk.put(&format!("/t/{text}"), if text == "empty.exe" { vec![] } else { b"text".to_vec() }).unwrap();
    }
    m.disk.put("/t/sub/in", vec![]).unwrap();
    let cases = [
        (r"C:\t\only.exe", "starts"),
        (r"C:\t\only", "starts"),
        (r"C:\t\ONLY", "starts"),
        (r"C:\t\only.", "2"),
        (r"C:\t\both", "193"),
        (r"C:\t\my tool", "starts"),
        (r"C:\t\other.txt", "starts"),
        (r"C:\t\other", "2"),
        (r"C:\t\bare", "starts"),
        (r"C:\t\bare.", "starts"),
        (r"C:\t\two.parts", "starts"),
        (r"C:\t\sub", "5"),
        (r"C:\t\text", "193"),
        (r"C:\t\empty.exe", "193"),
        (r"C:\t\none\none", "2"),
        (r"C:\t\sub\..\only", "starts"),
        ("C:/t/only.exe", "starts"),
        ("hostname", "starts"),
        (r"C:\t;HostName.exe", "starts"),
        (r"C:\t;only", "2"),
        (r"C:\t;.\only", "2"),
        ("", "87"),
        (" ", "87"),
        (r"C:\t\text;hostname", "267"),
        (";hostname", "123"),
        (r"C:\t\none;no-such-program", "2"),
    ];
    m.set_arguments(&cases.map(|c| c.0.to_string()));
    let mut w = World::default();
    w.add(started(m).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    let expected: String = cases.iter().map(|(name, how)| format!("<{name}>: {how}\n")).collect();
    assert_eq!(said(&w.machines[0].console), expected);
    assert_eq!(w.machines[0].command(3)[0], r"C:\t\ONLY");
}

#[test]
fn a_programs_code_is_told_of_signals_and_one_ends_it_by_its_hooks() {
    let of_linux = "PWR 30\nSTKFLT 16\nUnknown signal: INFO\nUnknown signal: EMT\nUnknown signal: IOT\nCLD 17\n";
    let of_a_mac =
        "Unknown signal: PWR\nUnknown signal: STKFLT\nINFO 29\nEMT 7\nUnknown signal: IOT\nUnknown signal: CLD\n";
    for ((jdk, _, _), own) in on_each_system().into_iter().filter(|s| s.2 != 1).zip([of_linux, of_a_mac]) {
        let mut w = runs(jdk, "Signals", &["-ea"]);
        w.run_cooperative(u64::MAX).unwrap();
        let all = format!(
            "SIGALRM 14 in SIGALRM handler true system 9
Signal already used by VM or OS: SIGKILL
Signal already used by VM or OS: SIGSEGV
Unknown signal: NONE
{own}assertions: true
hook
"
        );
        assert_eq!(said(&w.machines[0].console), all);
        assert_eq!(w.machines[0].processes[0].ended, Some(143));
    }
}

/// Before the JVM has said what it does with it, the signal ends it like any program; and none is left to get another.
#[test]
fn a_signal_ends_a_jvm_that_has_just_begun() {
    let jdk = Image::of_this_computer().unwrap();
    let m = java_machine_on(jdk, "m0", Memory::plain(), Path::new("tests/guests/classes"), None, "Takes").unwrap();
    let mut w = World::default();
    w.add(m);
    w.must_step(Step::Signal(0, 0, 15)).unwrap();
    assert_eq!(w.machines[0].processes[0].ended, Some(143));
    assert!(!w.step(Step::Signal(0, 0, 15)).unwrap());
}

/// A server as a script plays it: between its calls it waits for what its watch has to tell, is woken by a step of
/// its own, and the run ends there, before any time goes by.
#[test]
fn a_scripted_process_that_waits_is_woken_by_its_own_step_and_the_run_ends_there() {
    use determino::drive::{empty_machine, Ended};
    use determino::net::ip::Ip;
    use determino::net::sockets::Address;
    let mut w = World::default();
    let (server, client) = (w.add(empty_machine("server")), w.add(empty_machine("client")));
    let s = w.machines[server as usize].add_scripted("server", vec![]);
    let c = w.machines[client as usize].add_scripted("client", vec![]);
    let does = |w: &mut World, m: u32, p: u32, call: Call| w.scripted_call(m, p, call).unwrap();
    let listener = number(does(&mut w, server, s, Call::Socket));
    let to = Address { ip: Ip::Four(0), port: 7000 };
    does(&mut w, server, s, Call::Bind { fd: listener, to });
    does(&mut w, server, s, Call::Listen { fd: listener, backlog: 50 });
    let watcher = number(does(&mut w, server, s, Call::Watcher));
    does(&mut w, server, s, Call::Watch { watcher, fd: listener, on: true });
    w.scripted_waits(server, s, Some(watcher), None).unwrap();
    // With nothing to hear of, it falls asleep in its wait, and the world rests.
    assert_eq!(w.run(&Run::default()).unwrap().0, Ended::Rests);
    assert_eq!(w.scripted_woken(server, s), None);
    // Asked to accept when nobody has come, it does nothing, and the world is as it was: it sleeps on.
    let asleep = w.clone();
    assert_eq!(does(&mut w, server, s, Call::Accept { fd: listener }), None);
    assert!(w == asleep);
    // A client connects, by a call that it is left standing in.
    let socket = number(does(&mut w, client, c, Call::Socket));
    let to = Address { ip: Ip::Four(w.machines[server as usize].sockets.ip), port: 7000 };
    w.machines[client as usize].set_scripted_call(c, Call::Connect { fd: socket, to }).unwrap();
    let before = w.machines[server as usize].counter.cycles;
    assert_eq!(w.run(&Run::default()).unwrap().0, Ended::Scripted((server, s, 0)));
    assert_eq!(w.machines[server as usize].counter.cycles, before, "no time has gone by");
    // What woke it is told once, and then it waits again: for the same, which nobody has accepted.
    assert_eq!(w.scripted_woken(server, s).map(|all| all.iter().map(|(fd, _)| *fd).collect()), Some(vec![listener]));
    assert_eq!(w.scripted_woken(server, s), None);
    assert_eq!(w.run(&Run::default()).unwrap().0, Ended::Scripted((server, s, 0)));
    w.scripted_woken(server, s);
    // A call that it is told to do while it sleeps in its wait takes it out of the wait.
    assert!(matches!(does(&mut w, server, s, Call::Accept { fd: listener }), Some(CallResult::Open(_))));
    assert_eq!(w.run(&Run::default()).unwrap().0, Ended::Rests);
    // Told to wait no more, it stands before nothing.
    w.scripted_waits(server, s, None, None).unwrap();
    assert!(w.machines[server as usize].scripted(s).unwrap().next().is_none());
}
