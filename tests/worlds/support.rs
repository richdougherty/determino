//! What the tests share: programs to start, and ways to the place that is asked for.

use determino::drive::{java_machine, java_machine_on, started, Who};
use determino::jvm::image::Image;
use determino::jvm::limits::Fails;
use determino::memory::Memory;
use determino::os::Program;
use determino::world::{Step, World};
use std::path::Path;

pub const MAIN: Who = (0, 0, 0);

pub const A: Who = (0, 0, 1);

pub const B: Who = (0, 0, 2);

pub fn step((m, p, t): Who) -> Step {
    Step::Thread(m, p, t)
}

pub const CLASSES: &str = "tests/guests/classes";

/// Its JVM has started: the next is the main class's.
pub fn java(main: &str, memory: Memory) -> World {
    java_from(CLASSES, main, memory)
}

pub fn java_from(classes: &str, main: &str, memory: Memory) -> World {
    start(from_the_start(classes, main, memory))
}

/// With `--enable-preview`.
pub fn with_previews(main: &str) -> World {
    let mut w = from_the_start(CLASSES, main, Memory::plain());
    w.machines[0].add_option("--enable-preview").unwrap();
    start(w)
}

pub fn start(w: World) -> World {
    World { machines: w.machines.into_iter().map(|m| started(m).unwrap()).collect(), ..w }
}

pub fn from_the_start(classes: &str, main: &str, memory: Memory) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join(classes);
    let mut w = World::default();
    let mut m = java_machine("m0", memory, &classes, main).unwrap();
    adds_internal_exports(&mut m, main);
    w.add(m);
    w
}

/// Two guests use classes that `java.base` keeps to itself.
pub fn adds_internal_exports(m: &mut determino::os::Machine, main: &str) {
    if matches!(main, "Layout" | "Resumes") {
        for package in ["misc", "vm"] {
            m.add_option(&format!("--add-exports=java.base/jdk.internal.{package}=ALL-UNNAMED")).unwrap();
        }
    }
}

/// The thread alone until it stands before this, its stores reaching memory only when it can't go on without.
pub fn until(w: &mut World, t: Who, text: &str) {
    while !w.run_until(t, text).unwrap() {
        // Its buffer is full of something it waits for, or it waits for a time.
        let tick = w.can().unwrap().into_iter().find(|s| matches!(s, Step::Tick(..)));
        let s = tick.unwrap_or(Step::Drain(t.0, t.1, t.2));
        w.must_step(s).unwrap_or_else(|e| panic!("before \"{text}\": {e}"));
    }
}

/// Main has started both threads and does nothing more; neither has begun.
pub fn two_threads(main: &str, memory: Memory) -> World {
    two_threads_of(java(main, memory))
}

pub fn two_threads_of(mut w: World) -> World {
    for _ in 0..2 {
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
    }
    w
}

/// The same on 17, where they are the last of five: two of the JDK's are first, and the main thread waits for one of them.
pub fn two_threads_on_17(m: determino::os::Machine) -> World {
    let mut w = World { machines: vec![m], ..World::default() };
    while w.machines[0].processes[0].threads.ever() < 5 {
        if !w.run_until(MAIN, "spawn").unwrap() {
            w.step(Step::Settle(0)).unwrap();
            w.run_thread(A).unwrap();
            w.run_thread(B).unwrap();
        } else {
            w.must_step(step(MAIN)).unwrap();
        }
    }
    w
}

/// `SEEDS=N` in the environment: N seeds more, for a longer run, from `FIRST` on if that is there. `settles`: every so many steps all stores are seen by all, and what was there before them no more.
pub fn mixed_on(start: World, expected: &str, memory: &str, seeds: std::ops::Range<u64>, settles: Option<u64>) {
    let number = |name: &str| std::env::var(name).ok().map(|n| n.parse::<u64>().unwrap());
    let first = number("FIRST").unwrap_or(seeds.end);
    for seed in seeds.chain(first..first + number("SEEDS").unwrap_or(0)) {
        let mut w = start.clone();
        let mut n = seed;
        for steps in 1u64.. {
            if settles.is_some_and(|every| steps.is_multiple_of(every)) {
                w.must_step(Step::Settle(0)).unwrap();
            }
            let mut can = w.can().unwrap_or_else(|e| panic!("{memory}, seed {seed}: {e}"));
            // Time goes by only when nothing else can happen: a wait of minutes ends early otherwise, and rightly.
            if can.iter().any(|s| !matches!(s, Step::Tick(..))) {
                can.retain(|s| !matches!(s, Step::Tick(..)));
            }
            if can.is_empty() {
                break;
            }
            n = n.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            w.must_step(can[(n >> 33) as usize % can.len()]).unwrap_or_else(|e| panic!("{memory}, seed {seed}: {e}"));
        }
        assert_eq!(w.console(0), expected, "{memory}, seed {seed}");
    }
}

pub const CARRIED: &str = include_str!("../guests/Carried.expected");

/// A machine with a JDK 25, if this computer has one: where JDK25 says, or where Debian puts it.
pub fn machine_25(main: &str) -> Option<determino::os::Machine> {
    machine_25_on(Memory::plain(), main)
}

pub fn machine_25_on(memory: Memory, main: &str) -> Option<determino::os::Machine> {
    Some(started(new_25(memory, main)?).unwrap())
}

pub fn new_25(memory: Memory, main: &str) -> Option<determino::os::Machine> {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    new_with(&home, memory, main)
}

/// With the programs of `Shapes` that are compiled for it.
pub fn machine_17_on(memory: Memory, main: &str) -> Option<determino::os::Machine> {
    let home = std::env::var("JDK17").unwrap_or("/usr/lib/jvm/java-17-openjdk-amd64".into());
    let Ok(jdk) = Image::of(Path::new(&home)) else {
        eprintln!("not run: no JDK 17 at {home}");
        return None;
    };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/earlier/shapes");
    Some(started(java_machine_on(jdk, "m17", memory, &classes, None, main).unwrap()).unwrap())
}

/// On a machine with the JDK at that place, if there is one.
pub fn new_with(home: &str, memory: Memory, main: &str) -> Option<determino::os::Machine> {
    let Ok(jdk) = Image::of(Path::new(home)) else {
        eprintln!("not run: no JDK at {home}");
        return None;
    };
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine_on(jdk, "m25", memory, &classes, None, main).unwrap();
    adds_internal_exports(&mut m, main);
    Some(m)
}

pub fn on_25(main: &str, expected: &str) {
    let Some(m) = machine_25(main) else { return };
    let mut w = World::default();
    w.add(m);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), expected, "{main}");
}

pub fn jvm(w: &mut World) -> &mut determino::jvm::Jvm {
    match &mut w.machines[0].processes[0].program {
        Program::Jvm(j) => j,
        _ => unreachable!("a JVM"),
    }
}

/// How the guest `Deep`, about to do the act of this name, goes on to say what came of it. None: `main` ended.
pub fn told(mut w: World, name: &str) -> Option<String> {
    let says = format!("write fd 1 \"{name}: ");
    let there = w.run_until(MAIN, &says).unwrap();
    there.then(|| w.describe(step(MAIN)).split_once(&says).unwrap().1.trim_end_matches("\\n\"").into())
}

/// Main alone as far as it goes, then the others, and the time when nobody can go on. These of main's starts of a thread
/// fail, counted from 0.
pub fn with_starts_failing(mut w: World, which: &[usize]) -> String {
    let mut n = 0;
    loop {
        if w.can_fail_now(MAIN) == Some(Fails::Start) {
            n += 1;
            if which.contains(&(n - 1)) {
                w.must_step(Step::Fail(0, 0, 0)).unwrap();
                continue;
            }
        }
        if w.step(step(MAIN)).unwrap() {
            continue;
        }
        let Some(s) = w.can().unwrap().into_iter().next() else { return w.console(0) };
        w.must_step(s).unwrap();
    }
}

pub const REFUSED: &str = "java.lang.OutOfMemoryError: unable to create native thread: possibly out of memory or \
                       process/resource limits reached";

/// Main has made the connections of this part of `Connections` and started both threads, which haven't begun. Nothing
/// that it sent has arrived, but for the connections themselves. And the sockets: of each connection the caller's, and
/// then the other's.
pub fn connections(part: &str) -> (World, Vec<u32>) {
    let mut w = from_the_start(CLASSES, "Connections", Memory::plain());
    w.machines[0].set_arguments(&[part.into()]);
    let mut w = start(w);
    for _ in 0..2 {
        while !w.run_until(MAIN, "spawn").unwrap() {
            let s = w.can().unwrap()[0];
            assert!(matches!(s, Step::Arrive(..)), "{s}");
            w.must_step(s).unwrap();
        }
        w.must_step(step(MAIN)).unwrap();
    }
    let ends = w.machines[0].sockets.sockets.iter().filter(|s| s.1.peer.is_some()).map(|s| *s.0).collect();
    (w, ends)
}

/// What the two threads find if these go in this order, and then all that is left: a thread alone, or until it stands
/// before something; what this socket has sent arrives; a reset comes to it.
pub fn found(part: &str, order: &str) -> String {
    let (mut w, ends) = connections(part);
    for what in order.split_whitespace() {
        let thread = |n| if n == "one" { A } else { B };
        match what.split_once(':') {
            None => _ = w.run_thread(thread(what)).unwrap(),
            Some(("arrive", n)) => w.must_step(Step::Arrive(0, ends[n.parse::<usize>().unwrap()], 0)).unwrap(),
            Some(("reset", n)) => w.must_step(Step::Reset(0, ends[n.parse::<usize>().unwrap()])).unwrap(),
            Some(("half", t)) => {
                let Step::Thread(m, p, t) = step(thread(t)) else { unreachable!("it is a thread's") };
                w.must_step(Step::Shut(m, p, t)).unwrap();
            }
            Some((t, call)) => assert!(w.run_until(thread(t), &call.replace('_', " ")).unwrap(), "{what}"),
        }
    }
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).trim_end().to_string()
}

/// So many bytes of the read or write that it stands before.
pub fn half(who: Who, n: u32) -> Step {
    Step::Partly(who.0, who.1, who.2, n)
}
