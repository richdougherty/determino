//! A thread's steps in one go are the same steps one by one: [`World::run_thread`] from any place along a run comes to
//! the world that single steps come to, after as many steps.

use crate::support::*;
use determino::drive::Who;
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
use determino::world::{Step, World};

/// Numbers that look random, the same each time.
struct Chance(u64);

impl Chance {
    fn below(&mut self, n: u64) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0 % n.max(1)
    }
}

/// A thread that waits for another by going round and round never ends alone. After so many steps it gives way.
const ROUND_AND_ROUND: u64 = 2_000_000;

/// The thread one step at a time until it can't go on. From some places on the way a copy goes on in one go: it has to end
/// where this does. How many steps, and from how many places; none, if it gave way before it came to an end.
fn alone(w: &mut World, who: Who, most: usize, chance: &mut Chance, name: &str) -> (u64, usize, bool) {
    let mut copies: Vec<(u64, World)> = vec![];
    let (mut n, mut next) = (0, 0);
    loop {
        if n == next && copies.len() < most {
            copies.push((n, w.clone()));
            // Close together at first, where a stretch has just ended, and then further and further apart.
            next = n + 1 + chance.below(2 + n / 2);
        }
        if !w.step(step(who)).unwrap_or_else(|e| panic!("{name}: step {n} of {who:?}: {e}")) {
            break;
        }
        n += 1;
        if n == ROUND_AND_ROUND {
            // A copy in one go would have no end either.
            return (n, 0, false);
        }
    }
    for (from, copy) in &mut copies {
        let went =
            copy.run_thread(who).unwrap_or_else(|e| panic!("{name}: in one go after {from} steps of {who:?}: {e}"));
        assert_eq!(*from + went, n, "{name}: {who:?} in one go from its step {from}: another number of steps");
        assert!(copy == w, "{name}: {who:?} in one go from its step {from} of {n}: another world");
    }
    (n, copies.len(), true)
}

/// The whole run, each thread for as long as it can go, and what the machine does between. After a thread that gave
/// way, those that haven't have their turn first.
fn both_ways(name: &str, mut w: World, seed: u64) -> (u64, usize) {
    let mut chance = Chance(seed | 1);
    let (mut steps, mut places, mut stretches, mut gave_way) = (0, 0, 0, 0);
    let mut round: Vec<Step> = vec![];
    for _ in 0..1_000_000 {
        let can = w.can().unwrap_or_else(|e| panic!("{name}: {e}"));
        let usual = |s: &&Step| !matches!(s, Step::Lose(_) | Step::Early(..) | Step::Shut(..));
        let usual: Vec<Step> = can.iter().filter(usual).copied().collect();
        // One that hasn't given way since a thread last came to an end, if there is one.
        let other = usual.iter().find(|s| !round.contains(s)).or(usual.first());
        let Some(s) = other.copied() else {
            if gave_way > 0 {
                eprintln!("{name}: a thread gave way {gave_way} times");
            }
            return (steps, places);
        };
        match s {
            Step::Thread(m, p, t) => {
                // Every stretch at first, and then fewer and fewer of them, so that a long run with many short
                // stretches still ends: a copy costs as much as the whole world.
                stretches += 1;
                let most = if chance.below(1 + stretches / 100) == 0 { 24 } else { 0 };
                let (n, from, ended) = alone(&mut w, (m, p, t), most, &mut chance, name);
                assert!(n > 0, "{name}: {s} can be done and isn't");
                steps += n;
                places += from;
                if ended {
                    round.clear();
                } else {
                    eprintln!("{name}: {:?} goes round and round before: {}", (m, p, t), w.describe(s));
                    gave_way += 1;
                    round.push(s);
                    assert!(gave_way < 1000, "{name}: no thread comes to an end");
                }
            }
            s => {
                assert!(w.step(s).unwrap_or_else(|e| panic!("{name}: {s}: {e}")), "{name}: {s} can be done and isn't");
                steps += 1;
            }
        }
    }
    panic!("{name}: no end after {steps} steps");
}

fn memories() -> Vec<(&'static str, Memory)> {
    vec![
        ("plain", Memory::plain()),
        ("x86", Memory::x86()),
        ("arm", Memory::arm(Runs::Interpreter)),
        ("arm, compiled", Memory::arm(Runs::Compiled)),
    ]
}

fn checked(mains: &[&str]) {
    for main in mains {
        for (of, memory) in memories() {
            let name = format!("{main} on {of}");
            let (steps, places) = both_ways(&name, java(main, memory), main.len() as u64 * 0x9e37_79b9);
            assert!(places > 0, "{name}: nothing was compared in {steps} steps");
            eprintln!("{name}: {steps} steps, compared from {places} places");
        }
    }
}

/// One thread: arithmetic, arrays, calls, exceptions, strings, classes that are initialized on the way.
#[test]
fn steps_in_one_go_are_the_steps_one_by_one() {
    checked(&["Arithmetic", "Appends", "Assertions", "AbstractSpecial"]);
}

/// Several threads, with monitors and volatile fields between them.
#[test]
fn steps_in_one_go_are_the_steps_one_by_one_with_threads() {
    checked(&["Sound"]);
}
