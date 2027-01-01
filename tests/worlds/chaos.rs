//! Runs by another policy than the usual one, and those that are legal but odd: [`Policy::chaos`].

use crate::support::*;
use determino::drive::history::History;
use determino::drive::{Ended, Point, Policy, Run};
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
use determino::world::World;
use std::collections::BTreeSet;

fn by_chance(seed: u64) -> Run {
    Run { policy: Policy::chaos(seed), most: 100_000_000, ..Run::default() }
}

fn said(main: &str, memory: Memory, seed: u64) -> (String, u64) {
    let mut w = start(from_the_start(CLASSES, main, memory));
    let (ended, n) = w.run(&by_chance(seed)).unwrap();
    assert_eq!(ended, Ended::Rests, "{main} with seed {seed} after {n} steps: {}", w.console(0));
    (w.console(0), n)
}

/// Every wait of it looks again, each read goes on until it has all, and what threads share is locked or volatile.
#[test]
fn a_sound_program_ends_as_ever_in_an_odd_run() {
    let mut w = start(from_the_start(CLASSES, "Sound", Memory::plain()));
    w.run_cooperative(u64::MAX).unwrap();
    let usual = w.console(0);
    assert!(usual.ends_with(" 90 true\n"), "{usual}");
    for seed in 0..4 {
        for memory in [Memory::x86(), Memory::arm(Runs::Compiled)] {
            assert_eq!(said("Sound", memory, seed).0, usual, "seed {seed}");
        }
    }
}

/// What one thread prints doesn't depend on when its own loads and stores are done, whatever the JVM's intrinsics load. A second
/// thread, which does nothing, is there because loads are only put off where another thread could tell.
#[test]
fn a_program_of_one_thread_prints_the_same_in_an_odd_run() {
    for (main, expected) in [
        ("Compared", include_str!("../guests/Compared.expected")),
        ("Scans", include_str!("../guests/Scans.expected")),
        ("Coders", include_str!("../guests/Coders.expected")),
    ] {
        for memory in [Memory::arm(Runs::Compiled), Memory::named("power").unwrap()] {
            let mut w = from_the_start(CLASSES, "WithIdleThread", memory);
            w.machines[0].set_arguments(&[main.into()]);
            let mut w = start(w);
            let begin = Point::Method("WithIdleThread.begin".into());
            w.run(&Run { points: vec![(vec![], begin)], ..Run::default() }).unwrap();
            for seed in 0..3 {
                let mut w = w.clone();
                w.run(&by_chance(seed)).unwrap();
                assert_eq!(w.console(0), expected, "{main} with seed {seed}");
            }
        }
    }
}

/// A read that brings only a part, a park that ends for no reason, and two threads that count without a lock.
#[test]
fn a_hasty_program_ends_otherwise_in_some_odd_runs() {
    let mut lines = BTreeSet::new();
    // Which seeds show which depends on the JDK's own code, so there are enough of them for any.
    for seed in 0..40 {
        lines.extend(said("Hasty", Memory::x86(), seed).0.lines().map(String::from));
    }
    let others = |start: &str, usual: &str| lines.iter().any(|l| l.starts_with(start) && !l.ends_with(usual));
    assert!(others("one read: ", ": all of it"), "{lines:?}");
    assert!(others("one park: ", "true"), "{lines:?}");
    assert!(others("two threads: ", " 100"), "{lines:?}");
}

/// The seed says all: also with a point that nobody comes to, for which each step is looked at by itself.
#[test]
fn an_odd_run_goes_the_same_way_with_the_same_seed_and_with_points() {
    let run = |points: Vec<Point>| {
        let mut w = start(from_the_start(CLASSES, "Hasty", Memory::arm(Runs::Compiled)));
        let run = Run { points: points.into_iter().map(|p| (vec![], p)).collect(), ..by_chance(7) };
        (w.run(&run).unwrap(), w)
    };
    let (once, world) = run(vec![]);
    for points in [vec![], vec![Point::parse(&["text", "nobody says this"]).unwrap()]] {
        let (again, w) = run(points);
        assert_eq!(again, once);
        assert!(w == world);
    }
}

#[test]
fn a_park_ends_for_no_reason_only_while_a_thread_is_in_it() {
    let mut w = start(from_the_start(CLASSES, "Hasty", Memory::plain()));
    assert_eq!(w.step("wake 0/0/0".parse().unwrap()), Ok(false));
}

/// The first of so many steps are the same as those of the whole run, which a history counts on.
#[test]
fn an_odd_run_that_is_cut_short_is_the_beginning_of_the_whole() {
    let world = || start(from_the_start(CLASSES, "Hasty", Memory::x86()));
    let (mut told, mut w) = (vec![], world());
    let points = vec![(vec![], Point::parse(&["says", "", "one park"]).unwrap())];
    let whole = Run { points, ..by_chance(3) };
    w.run_past(&whole, &mut |w: &World, _, _, n| told.push((n, w.console(0)))).unwrap();
    let (n, said) = told.first().expect("it says so").clone();
    let mut w = world();
    assert_eq!(w.run(&Run { most: n, ..by_chance(3) }).unwrap(), (Ended::Long, n));
    assert_eq!(w.console(0), said);
}

fn policy(words: &str) -> Run {
    Run { policy: words.parse().unwrap(), most: 100_000_000, ..Run::default() }
}

/// Each part by itself, and what the usual ways of one part do beside the odd ones of others.
#[test]
fn a_sound_program_ends_as_ever_with_any_policy() {
    let world = start(from_the_start(CLASSES, "Sound", Memory::arm(Runs::Compiled)));
    let mut usual = world.clone();
    usual.run(&policy("")).unwrap();
    let mut steps = BTreeSet::new();
    for words in [
        "quantum=none",
        "quantum=50 network=delayed",
        "threads=random seed=1",
        "threads=random quantum=100 network=delayed priority=main:-1 seed=2",
        "threads=random-quantum seed=3",
        "threads=random-priority seed=13",
        "threads=random-priority quantum=300 memory=random priority=pool-*:1 seed=14",
        "memory=random seed=4",
        "network=random seed=5",
        "disk=random seed=6",
        "transfers=partial seed=7",
        "wakeups=spurious seed=8",
        "time=random seed=9",
        "chaos=10 threads=round-robin quantum=200",
        "chaos=11 memory=default network=default",
        "chaos=12 priority=pool-*:1",
    ] {
        let mut w = world.clone();
        let (ended, n) = w.run(&policy(words)).unwrap();
        assert_eq!((ended, w.console(0)), (Ended::Rests, usual.console(0)), "{words}");
        // The same again, cut short: what a history goes back over.
        let (mut whole, mut parts) = (world.clone(), world.clone());
        whole.run_past(&Run { most: n / 2, ..policy(words) }, &mut |_, _, _, _| ()).unwrap();
        let nobody = vec![(vec![], Point::parse(&["text", "nobody says this"]).unwrap())];
        parts.run(&Run { most: n / 2, points: nobody, ..policy(words) }).unwrap();
        assert!(whole == parts, "{words}");
        steps.insert(n);
    }
    assert!(steps.len() > 10, "{steps:?}");
}

#[test]
fn a_policy_says_which_thread_goes_and_for_how_long() {
    let world = start(from_the_start(CLASSES, "Turns", Memory::plain()));
    let says = |words: &str| {
        let mut w = world.clone();
        assert_eq!(w.run(&policy(words)).unwrap().0, Ended::Rests);
        w.console(0)
    };
    assert_eq!(says("quantum=none"), "aaabbbccc");
    assert_eq!(says("priority=main:9 priority=c:2 priority=b:1 quantum=50"), "cccbbbaaa");
    // Of equals each has its turn.
    let two = says("priority=main:9 priority=a:-1 quantum=50");
    assert!(two.ends_with("aaa") && two[..6].contains("bc") && two[..6].contains("cb"), "{two}");
    let some: BTreeSet<String> = (0..5).map(|seed| says(&format!("threads=random quantum=50 seed={seed}"))).collect();
    assert!(some.len() > 1, "{some:?}");
}

/// Each thread keeps its place in the order: the first goes whenever it can, also as soon as another wakes it.
#[test]
fn with_random_priorities_the_first_thread_goes_until_it_waits_or_becomes_the_last() {
    let world = start(from_the_start(CLASSES, "Turns", Memory::plain()));
    let says = |words: &str| {
        let mut w = world.clone();
        assert_eq!(w.run(&policy(words)).unwrap().0, Ended::Rests);
        w.console(0)
    };
    // Without a change each says all it has to say at once, in every order.
    let whole: BTreeSet<String> =
        (0..40).map(|seed| says(&format!("threads=random-priority quantum=none seed={seed}"))).collect();
    let orders = ["aaabbbccc", "aaacccbbb", "bbbaaaccc", "bbbcccaaa", "cccaaabbb", "cccbbbaaa"];
    assert_eq!(whole.iter().map(String::as_str).collect::<Vec<_>>(), orders);
    // One that becomes the last on the way is cut short.
    assert!((0..10).any(|seed| !whole.contains(&says(&format!("threads=random-priority quantum=3000 seed={seed}")))));
}

/// Who asks for it again and again without waiting gets it in the end.
#[test]
fn what_was_sent_arrives_at_once_or_late() {
    for (words, said) in [("", "7 at once\n"), ("network=delayed", "7 later\n")] {
        let mut w = from_the_start(CLASSES, "Turns", Memory::plain());
        w.machines[0].set_arguments(&["asks".into()]);
        let mut w = start(w);
        w.run(&Run { most: 5_000_000, ..policy(words) }).unwrap();
        assert_eq!(w.console(0), said);
    }
}

/// A world keeps its policy in a copy, in a file, and when a history goes back to before it was set.
#[test]
fn the_policy_of_a_world_goes_with_it() {
    let mut h = History::new(start(from_the_start(CLASSES, "Turns", Memory::plain())));
    h.set_policy("chaos=3 threads=round-robin".parse().unwrap());
    let run = Run { most: 5_000, policy: h.policy().clone(), ..Run::default() };
    h.run(&run).unwrap();
    h.set_policy("quantum=7".parse().unwrap());
    assert!(h.undo().unwrap() && h.steps() == 0);
    assert_eq!(h.policy().to_string(), "quantum=7");
    let mut file = vec![];
    h.clone().write(&mut file).unwrap();
    assert_eq!(History::read(&file[..], "a file").unwrap().policy().to_string(), "quantum=7");
}
