//! A step that isn't done changes nothing: after `Ok(false)` and after an error the world is the one before. Tried with
//! steps that can't be done as well as with those that can, at places along whole runs.

use crate::support::*;
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::BTreeMap;
use std::panic::{catch_unwind, AssertUnwindSafe};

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

/// Steps to try here: those that can be done, and for each thread among them the other steps of a thread, its process
/// and its machine, most of which can't be done now.
fn to_try(can: &[Step]) -> Vec<Step> {
    let mut all = can.to_vec();
    for s in can {
        let Step::Thread(m, p, t) = *s else { continue };
        for t in 0..=t {
            all.extend([
                Step::Thread(m, p, t),
                Step::Older(m, p, t, 0),
                Step::Older(m, p, t, 1),
                Step::Drain(m, p, t),
                Step::Later(m, p, t),
                Step::Late(m, p, t, 0, 0),
                Step::Reach(m, p, t as u64, 0),
                Step::Keep(m, p, determino::jvm::Serial(t as u64)),
                Step::First(m, p, determino::jvm::Serial(t as u64)),
                Step::Fail(m, p, t),
                Step::Short(m, p, t, 1),
                Step::Delay(m, p, t, 1000),
                Step::Early(m, p, t),
                Step::Wake(m, p, t),
                Step::Shut(m, p, t),
            ]);
        }
        all.extend([Step::Collect(m, p, false), Step::Collect(m, p, true), Step::Settle(m)]);
        all.extend([Step::Arrive(m, 0, 0), Step::Reset(m, 0), Step::GiveUp(m, 0), Step::Cut(m, m), Step::Mend(m, m)]);
        all.extend((0..2).flat_map(|n| [Step::Deliver(n), Step::Lose(n), Step::Twice(n), Step::Damage(n)]));
    }
    all.sort_by_key(|s| format!("{s:?}"));
    all.dedup();
    all
}

fn kind(s: &Step) -> String {
    let text = format!("{s:?}");
    text.split('(').next().unwrap_or(&text).to_string()
}

/// The whole run. At places along it each step is tried on a copy. What went wrong, with the first place of each kind.
fn tried(name: &str, mut w: World, seed: u64, wrong: &mut BTreeMap<String, String>) -> (u64, u64) {
    let mut chance = Chance(seed | 1);
    let (mut n, mut next, mut not_done) = (0u64, 0u64, 0u64);
    for _ in 0..100_000_000u64 {
        let can = w.can().unwrap_or_else(|e| panic!("{name}: {e}"));
        if n == next {
            for s in to_try(&can) {
                let mut copy = w.clone();
                let how = match catch_unwind(AssertUnwindSafe(|| copy.step(s))) {
                    Ok(Ok(true)) => continue,
                    Ok(Ok(false)) => "false",
                    Ok(Err(_)) => "an error",
                    Err(_) => {
                        wrong.entry(format!("{} panics", kind(&s))).or_insert(format!("{name}, after {n} steps: {s}"));
                        continue;
                    }
                };
                not_done += 1;
                if copy != w {
                    let key = format!("{} gives {how} and has changed the world", kind(&s));
                    wrong.entry(key).or_insert(format!("{name}, after {n} steps: {s}"));
                }
            }
            next = n + 1 + chance.below(2 + n / 20);
        }
        let usual = |s: &&Step| !matches!(s, Step::Lose(_) | Step::Early(..) | Step::Shut(..));
        let Some(s) = can.iter().find(usual).copied() else { return (n, not_done) };
        match w.step(s) {
            Ok(true) => n += 1,
            Ok(false) => panic!("{name}: {s} can be done and isn't"),
            // A run that stops here has been tried as far as it goes.
            Err(_) => return (n, not_done),
        }
    }
    panic!("{name}: no end after {n} steps");
}

fn checked(mains: &[&str], memories: Vec<(&str, Memory)>) {
    let mut wrong = BTreeMap::new();
    for main in mains {
        for (of, memory) in &memories {
            let name = format!("{main} on {of}");
            let (steps, not_done) =
                tried(&name, java(main, memory.clone()), main.len() as u64 * 0x9e37_79b9, &mut wrong);
            assert!(not_done > 0, "{name}: no step was refused in {steps} steps");
            eprintln!("{name}: {steps} steps, {not_done} steps tried that weren't done");
        }
    }
    let all: Vec<String> = wrong.iter().map(|(what, first)| format!("{what} (first: {first})")).collect();
    assert!(all.is_empty(), "{}", all.join("\n"));
}

/// One thread.
#[test]
fn a_step_that_is_not_done_changes_nothing() {
    checked(&["Arithmetic", "Appends", "Assertions"], vec![("plain", Memory::plain()), ("x86", Memory::x86())]);
}

/// Several threads, with monitors and volatile fields between them, and stores that are put off.
#[test]
fn a_step_that_is_not_done_changes_nothing_with_threads() {
    checked(&["Sound"], vec![("x86", Memory::x86()), ("arm", Memory::arm(Runs::Interpreter))]);
}

/// The call of `Math.round` links it, and then needs no stack: what the JVM does in its place is done.
#[test]
fn a_call_that_cannot_overflow_the_stack_is_not_linked_by_trying() {
    let mut w = java("Arithmetic", Memory::x86());
    // Which of its overloads is called, and by whom, differs between the updates of JDK 21.
    let main = Step::Thread(0, 0, 0);
    while !w.describe(main).contains("links call java/lang/Math.round") {
        if !w.step(main).unwrap() {
            w.must_step(Step::Drain(0, 0, 0)).unwrap();
        }
    }
    let mut not_done = 0;
    for _ in 0..10 {
        let mut copy = w.clone();
        if !copy.step(Step::Fail(0, 0, 0)).unwrap() {
            assert!(copy == w, "{:?}", w.can());
            not_done += 1;
        }
        w.step(Step::Thread(0, 0, 0)).unwrap();
    }
    assert!(not_done > 0);
}
