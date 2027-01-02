//! The JDK's own `jdb`, in one world, debugs a program in another. Its socket is scripted: what comes over it goes to our
//! debugger, which looks at the other world. No real socket, no real time, and the same session each time.
//! What it says is held against what it said of a real JVM (`tests/guests/debugged`).

use determino::drive::Run;
use determino::drive::{java_machine_on, java_machine_with};
use determino::guest::scripted::{Call, CallResult};
use determino::jdwp::wire::{packet, GREETING};
use determino::jdwp::Debugger;
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::net::ip::Ip;
use determino::net::sockets::Address;
use determino::world::World;
use std::path::Path;

const PORT: u16 = 5005;

struct Session {
    jdb: World,
    /// The process that has the socket, and the socket.
    at: (u32, u32),
    debugger: Debugger,
    greeted: bool,
    closed: bool,
    come: Vec<u8>,
}

fn of(main: &str, memory: Memory) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/debugged/files");
    let mut w = World::default();
    w.add(java_machine_with("m0", memory, &classes, ".", main).unwrap());
    w
}

impl Session {
    fn begins(main: &str, memory: Memory) -> Session {
        Session::with(of(main, memory), "com.sun.tools.example.debug.tty.TTY", &["-attach".into(), PORT.to_string()])
    }

    /// The other world has this debugger of the program's first class.
    fn with(mut program: World, debugger: &str, arguments: &[String]) -> Session {
        assert!(program.run_until_main((0, 0, 0), |_, _| {}).unwrap().0);
        let mut jdb = of(debugger, Memory::plain());
        jdb.machines[0].set_arguments(arguments);
        // Where `Turn` has a class's other versions.
        jdb.machines[0].add_option("-Dnew=/app/new").unwrap();
        let p = jdb.machines[0].add_scripted("debugged", vec![]);
        let mut call = |call| jdb.scripted_call(0, p, call).unwrap();
        let Some(CallResult::Open(fd)) = call(Call::Socket) else { panic!("no socket") };
        call(Call::Bind { fd, to: Address { ip: Ip::Four(0), port: PORT } });
        call(Call::Listen { fd, backlog: 1 });
        let mut s = Session {
            jdb,
            at: (p, fd),
            debugger: Debugger::new(program, (0, 0)),
            greeted: false,
            closed: false,
            come: vec![],
        };
        s.goes_on();
        let Some(CallResult::Open(fd)) = s.jdb.scripted_call(0, p, Call::Accept { fd }).unwrap() else {
            panic!("{}", s.said())
        };
        s.at.1 = fd;
        s.goes_on();
        s
    }

    fn said(&self) -> String {
        self.jdb.console(0)
    }

    fn writes(&mut self, bytes: Vec<u8>) {
        let (p, fd) = self.at;
        if !bytes.is_empty() {
            self.jdb.scripted_call(0, p, Call::Write { fd, bytes, at: None }).unwrap();
        }
    }

    /// Until both wait for somebody to type something.
    fn goes_on(&mut self) {
        loop {
            // Its JVM has a thread that looks round every minute.
            self.jdb.run(&Run { time: 1_000_000_000, ..Run::default() }).unwrap();
            let (p, fd) = self.at;
            if self.closed {
                return;
            }
            let mut moved = false;
            while let Some(CallResult::Bytes(b)) =
                self.jdb.scripted_call(0, p, Call::Read { fd, count: 65536, at: None }).unwrap()
            {
                if b.is_empty() {
                    return;
                }
                self.come.extend(b);
                moved = true;
            }
            if !self.greeted && self.come.len() >= GREETING.len() {
                assert_eq!(self.come.drain(..GREETING.len()).collect::<Vec<_>>(), GREETING);
                self.greeted = true;
                self.writes(GREETING.to_vec());
                let begun = self.debugger.begin(true);
                self.writes(begun);
            }
            while let Some(asked) = packet(&mut self.come).unwrap() {
                let answer = self.debugger.handle_packet(&asked);
                self.writes(answer);
            }
            if self.debugger.has_ended() && !self.closed {
                self.jdb.scripted_call(0, p, Call::Close { fd }).unwrap();
                self.closed = true;
                continue;
            }
            if !moved && self.debugger.is_running() {
                let (events, went) = self.debugger.run_for(u64::MAX).unwrap();
                moved = went;
                self.writes(events);
            }
            if !moved {
                return;
            }
        }
    }

    /// What it answers to a command.
    fn types(&mut self, command: &str) -> String {
        let before = self.said().len();
        self.jdb.type_text(0, &format!("{command}\n"));
        self.goes_on();
        self.said()[before..].into()
    }
}

/// Without prompts, which come at any time, and the numbers of objects.
fn plain(said: &str) -> Vec<String> {
    let each = |line: &str| {
        let mut line = line.trim();
        while let Some(rest) = ["> ", "main[1] ", "other[1] "].iter().find_map(|p| line.strip_prefix(p)) {
            line = rest.trim_start();
        }
        let line = if [">", "main[1]", "other[1]"].contains(&line) { "" } else { line };
        let cut = |line: &str, from: &str, to: char| match line.split_once(from) {
            Some((a, b)) => format!("{a}{from}{}", b.find(to).map_or("", |i| &b[i..])),
            None => line.into(),
        };
        cut(&cut(line, "(id=", ')'), "$$Lambda", '.')
    };
    said.lines().map(each).filter(|l| !l.is_empty()).collect()
}

#[test]
fn jdb_in_a_world_debugs_a_program_as_on_a_real_jvm() {
    let mut s = Session::begins("Debugged", Memory::plain());
    let commands = include_str!("guests/debugged/commands.txt");
    for c in commands.lines() {
        s.types(c);
    }
    let from = |all: &str| {
        let all = plain(all);
        let first = all.iter().position(|l| l.starts_with("Deferring")).unwrap_or_else(|| panic!("{all:#?}"));
        all[first..].join("\n")
    };
    assert_eq!(from(&s.said()), from(include_str!("guests/debugged/real.txt")), "{}", s.said());
}

/// The call waits for a lock. The thread that has it stands still as all do, but goes on for the call; and if it keeps the lock,
/// all is as before.
#[test]
fn a_call_has_the_other_threads_go_on_if_it_needs_them() {
    let mut s = Session::begins("Stuck", Memory::plain());
    s.types("stop in Stuck.rests");
    s.types("run");
    s.types("set Stuck.never = true");
    let said = s.types("print Stuck.locked()");
    assert!(said.contains("Unexpected JDWP Error: 113"), "{said}");
    s.types("set Stuck.never = false");
    s.types("set Stuck.goes = true");
    let said = s.types("print Stuck.locked()");
    assert!(said.contains("Stuck.locked() = \"locked\""), "{said}");
    let said = s.types("cont");
    assert!(said.contains("The application exited"), "{said}");
}

/// `jdb` asks for those that nobody catches by itself, and it was told of the other.
#[test]
fn an_exception_stops_its_thread_where_it_is_thrown() {
    let mut s = Session::begins("Throws", Memory::plain());
    s.types("catch java.lang.IllegalStateException");
    let said = s.types("run");
    let wanted =
        "Exception occurred: java.lang.IllegalStateException (to be caught at: Throws.caught(), line=10 bci=10)";
    assert!(said.contains(wanted), "{said}");
    assert!(said.contains("\"thread=main\", Throws.caught(), line=9 bci=9"), "{said}");
    let said = s.types("cont");
    let wanted =
        "Exception occurred: java.lang.NullPointerException (uncaught)\"thread=main\", Throws.length(), line=4 bci=1";
    assert!(said.contains(wanted), "{said}");
    let said = s.types("cont");
    assert!(said.contains("The application exited"), "{said}");
}

#[test]
fn an_object_that_a_debugger_keeps_is_not_collected() {
    let mut s = Session::begins("Dropped", Memory::plain());
    s.types("stop in Dropped.rests");
    s.types("run");
    s.types("disablegc Dropped.now");
    s.types("cont");
    s.types("cont");
    assert_eq!(s.debugger.world.console(0), "there\ngone\n", "{}", s.said());
}

/// It enters and leaves methods, pops frames, returns early, throws into a thread, interrupts it, sees who waits for a monitor,
/// and gives a class other code.
#[test]
fn a_debugger_turns_a_program_another_way_as_on_a_real_jvm() {
    let s = Session::with(of("Turned", Memory::plain()), "Turn", &[PORT.to_string()]);
    is_the_same(&s.said(), include_str!("guests/debugged/turns.txt"));
    is_the_same(&s.debugger.world.console(0), include_str!("guests/debugged/turned.txt"));
}

/// Where OpenJ9 throws what a thread is stopped with, and the methods it waits in, are others. Not run without a Semeru 21.
#[test]
fn a_debugger_turns_a_program_another_way_as_on_a_real_semeru() {
    let Ok(home) = std::env::var("SEMERU21") else { return eprintln!("not run: no SEMERU21") };
    let jdk = Image::of(Path::new(&home)).unwrap();
    let mut program = World::default();
    let files = Path::new("tests/guests/debugged/files");
    program.add(java_machine_on(jdk, "m0", Memory::plain(), files, Some("."), "Turned").unwrap());
    program.machines[0].set_jvm("openj9").unwrap();
    let s = Session::with(program, "Turn", &[PORT.to_string(), "some".into()]);
    is_the_same(&s.said(), include_str!("guests/debugged/turns-openj9.txt"));
    is_the_same(&s.debugger.world.console(0), include_str!("guests/debugged/turned-openj9.txt"));
}

fn is_the_same(said: &str, real: &str) {
    for (said, real) in said.lines().zip(real.lines()) {
        assert_eq!(said, real);
    }
    assert_eq!(said.lines().count(), real.lines().count(), "{said}");
}

/// A debugger that sends just what a test says.
struct Peer(Debugger);

/// What a request has: numbers of eight and of four bytes, single bytes, and texts.
#[derive(Clone, Copy)]
enum Part<'a> {
    L(i64),
    I(i32),
    B(u8),
    T(&'a str),
}
use Part::*;

impl Peer {
    /// What is answered, or the number of the error.
    fn asks(&mut self, what: (u8, u8), parts: &[Part]) -> Result<Vec<u8>, u16> {
        let bytes = |p: &Part| match p {
            L(n) => n.to_be_bytes().to_vec(),
            I(n) => n.to_be_bytes().to_vec(),
            B(n) => vec![*n],
            T(t) => [&(t.len() as u32).to_be_bytes(), t.as_bytes()].concat(),
        };
        let data: Vec<u8> = parts.iter().flat_map(bytes).collect();
        let mut sent = (11 + data.len() as u32).to_be_bytes().to_vec();
        sent.extend([0, 0, 0, 5, 0, what.0, what.1]);
        sent.extend(data);
        let answer = self.0.handle_packet(&packet(&mut sent).unwrap().unwrap());
        match u16::from_be_bytes([answer[9], answer[10]]) {
            0 => Ok(answer[11..].to_vec()),
            error => Err(error),
        }
    }

    fn class(&mut self, signature: &str) -> i64 {
        long(&self.asks((1, 2), &[T(signature)]).unwrap(), 5)
    }

    /// The number of a field or a method: it is before the name in the list of them.
    fn member(&mut self, command: u8, class: i64, name: &str) -> i64 {
        let all = self.asks((2, command), &[L(class)]).unwrap();
        let wanted = [&(name.len() as u32).to_be_bytes(), name.as_bytes()].concat();
        long(&all, all.windows(wanted.len()).position(|w| w == wanted).unwrap() - 8)
    }
}

fn long(of: &[u8], at: usize) -> i64 {
    i64::from_be_bytes(of[at..at + 8].try_into().unwrap())
}

/// The numbers of the errors are the protocol's.
#[test]
fn what_does_not_fit_is_refused_and_changes_nothing() {
    let mut program = of("Debugged", Memory::plain());
    assert!(program.run_until_main((0, 0, 0), |_, _| {}).unwrap().0);
    let mut p = Peer(Debugger::new(program, (0, 0)));
    p.0.begin(true);
    // Until its class is there.
    p.asks((15, 1), &[B(8), B(2), I(2), B(1), I(1), B(5), T("Debugged")]).unwrap();
    p.asks((1, 9), &[]).unwrap();
    p.0.run_for(u64::MAX).unwrap();
    let (debugged, text) = (p.class("LDebugged;"), p.class("Ljava/lang/String;"));
    let sum = p.member(5, debugged, "sum");
    let breakpoint = |class, at, count| [B(2), B(2), I(2), B(7), B(1), L(class), L(sum), L(at), B(1), I(count)];
    assert_eq!(p.asks((15, 1), &breakpoint(text, 0, 1)), Err(23), "a method of another class");
    assert_eq!(p.asks((15, 1), &breakpoint(debugged, 60_000, 1)), Err(24), "a place behind its end");
    assert_eq!(p.asks((15, 1), &breakpoint(debugged, 0, 0)), Err(512), "a count of none");
    assert_eq!(p.asks((2, 1), &[L(i64::MIN)]), Err(21));
    p.asks((15, 1), &breakpoint(debugged, 0, 1)).unwrap();
    p.asks((1, 9), &[]).unwrap();
    let (event, _) = p.0.run_for(u64::MAX).unwrap();
    // After the packet's head: what stands still, how many events, its kind and its request.
    let thread = long(&event, 11 + 1 + 4 + 1 + 4);
    let frame = long(&p.asks((11, 6), &[L(thread), I(0), I(-1)]).unwrap(), 4);
    let one = long(&p.asks((16, 3), &[L(thread), L(frame)]).unwrap(), 1);

    let [name, numbers, total] = ["name", "numbers", "total"].map(|n| p.member(4, debugged, n));
    let of_text = p.member(4, text, "hash");
    let before = p.0.world.clone();
    let wrong = [(name, 12345, 20), (name, one, 34), (numbers, one, 34), (total, 0, 25), (of_text, 0, 25)];
    for (field, value, error) in wrong {
        assert_eq!(p.asks((9, 3), &[L(one), I(1), L(field), L(value)]), Err(error), "{field:x}");
    }
    assert_eq!(p.asks((9, 2), &[L(one), I(1), L(of_text)]), Err(25));
    assert_eq!(p.asks((3, 2), &[L(debugged), I(1), L(name), L(0)]), Err(25), "it isn't static");
    let on_frame = |slot, letter, value| [L(thread), L(frame), I(1), I(slot), B(letter), value];
    let wrong =
        [(0, b'L', L(thread), 34), (1, b'L', L(0), 34), (0, b'I', I(1), 34), (2, b'I', I(1), 35), (99, b'I', I(1), 35)];
    for (slot, letter, value, error) in wrong {
        assert_eq!(p.asks((16, 2), &on_frame(slot, letter, value)), Err(error), "{slot}");
    }
    assert_eq!(p.asks((10, 1), &[L(one)]), Err(506), "no text");
    assert_eq!(p.asks((9, 6), &[L(one), L(thread), L(debugged), L(sum), I(0), I(1)]), Err(103), "no argument");
    // Who asks for a class's Class object has none made.
    let class_object = long(&p.asks((2, 11), &[L(debugged)]).unwrap(), 0);
    let class_class = p.class("Ljava/lang/Class;");
    let class_loader = p.member(4, class_class, "classLoader");
    assert_eq!(long(&p.asks((9, 1), &[L(class_object)]).unwrap(), 1), class_class);
    assert_eq!(long(&p.asks((17, 1), &[L(class_object)]).unwrap(), 1), debugged);
    assert_eq!(p.asks((9, 9), &[L(class_object)]), Ok(vec![0]), "it isn't collected");
    p.asks((9, 2), &[L(class_object), I(1), L(class_loader)]).unwrap();
    p.asks((9, 10), &[L(class_object), I(0)]).unwrap();
    assert!(p.0.world == before, "nothing has changed");
    let get_name = p.member(5, class_class, "getName");
    let called = [L(class_object), L(thread), L(class_class), L(get_name), I(0), I(1)];
    let text = long(&p.asks((9, 6), &called).unwrap(), 1);
    assert_eq!(p.asks((10, 1), &[L(text)]).unwrap()[4..], *b"Debugged");
    assert_eq!(long(&p.asks((2, 11), &[L(debugged)]).unwrap(), 0), class_object, "the same once it is there");

    // What fits is done.
    let made = long(&p.asks((1, 11), &[T("two")]).unwrap(), 0);
    p.asks((9, 3), &[L(one), I(1), L(name), L(made)]).unwrap();
    p.asks((16, 2), &on_frame(1, b'I', I(100))).unwrap();
    assert!(p.asks((1, 22), &[]).unwrap().len() > 4 + 8, "its modules");
    let step = [B(1), B(2), I(1), B(10), L(thread), I(1), I(1)];
    p.asks((15, 1), &step).unwrap();
    assert_eq!(p.asks((15, 1), &step), Err(40), "a thread has one step at a time");

    // Events that are held come after the answer to the command that releases them.
    p.asks((1, 15), &[]).unwrap();
    p.asks((1, 9), &[]).unwrap();
    assert_eq!(p.asks((16, 3), &[L(thread), L(frame)]), Err(13), "it goes on");
    assert!(p.0.run_for(u64::MAX).unwrap().0.is_empty());
    let released = p.0.handle_packet(&[0, 0, 0, 11, 0, 0, 0, 6, 0, 1, 16]);
    assert_eq!((&released[9..11], &released[11 + 9..11 + 11]), (&[0, 0][..], &[64, 100][..]));
    assert_eq!(long(&released, 11 + 11 + 1 + 4 + 1 + 4), thread);
}

/// Main comes past a breakpoint that stops nothing again and again, until the worker has gone on. That one is told of once where it
/// stood still meanwhile, and so is a call that needs its class initialized first, which comes to another breakpoint.
#[test]
fn a_breakpoint_keeps_no_other_thread_away_and_is_told_of_once_for_each_time() {
    let mut program = of("ToldOnce", Memory::x86());
    assert!(program.run_until_main((0, 0, 0), |_, _| {}).unwrap().0);
    let mut p = Peer(Debugger::new(program, (0, 0)));
    p.0.begin(true);
    p.asks((15, 1), &[B(8), B(2), I(2), B(1), I(1), B(5), T("ToldOnce")]).unwrap();
    p.asks((1, 9), &[]).unwrap();
    p.0.run_for(u64::MAX).unwrap();
    let class = p.class("LToldOnce;");
    let mut names = vec![];
    for (name, stops) in [("main", 2), ("setsUp", 2), ("works", 2), ("spins", 0)] {
        let method = p.member(5, class, name);
        let said = p.asks((15, 1), &[B(2), B(stops), I(1), B(7), B(1), L(class), L(method), L(0)]).unwrap();
        names.push((i32::from_be_bytes(said[..4].try_into().unwrap()), name));
    }
    let (mut told, mut main) = (vec![], 0);
    p.asks((1, 9), &[]).unwrap();
    while !p.0.has_ended() && told.len() < 50_000 {
        let (event, _) = p.0.run_for(u64::MAX).unwrap();
        let request = i32::from_be_bytes(event[17..21].try_into().unwrap());
        let Some((_, name)) = names.iter().find(|n| n.0 == request) else { continue };
        told.push(*name);
        match *name {
            "main" => main = long(&event, 21),
            "works" => {
                // Only main goes on, for a while.
                p.asks((11, 3), &[L(main)]).unwrap();
                for _ in 0..5 {
                    p.0.run_for(u64::MAX).unwrap();
                }
            }
            _ => {}
        }
        if *name != "spins" {
            p.asks((1, 9), &[]).unwrap();
        }
    }
    assert!(p.0.has_ended() && told.contains(&"spins"), "{}", told.len());
    told.retain(|name| *name != "spins");
    assert_eq!(told, ["main", "setsUp", "works"]);
}
