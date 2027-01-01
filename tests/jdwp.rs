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
            while let Some(asked) = packet(&mut self.come) {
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
