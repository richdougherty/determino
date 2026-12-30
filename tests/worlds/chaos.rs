//! Runs that are legal but odd: [`Run::chaos`].

use crate::support::*;
use determino::drive::{Ended, Point, Run};
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
use determino::world::World;
use std::collections::BTreeSet;

fn by_chance(seed: u64) -> Run {
    Run { chaos: Some(seed), most: 100_000_000, ..Run::default() }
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
