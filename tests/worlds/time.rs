//! Clocks, and waits that end by time.

use crate::support::*;
use determino::drive::toy_machine;
use determino::memory::Memory;
use determino::os::clock::{Clock, Clocks};
use determino::world::{Step, World};

#[test]
fn a_wait_for_the_wall_clock_is_longer_if_that_is_set_back_and_a_sleep_isnt() {
    let mut w = java("Clocks", Memory::plain());
    w.run_thread(MAIN).unwrap();
    let start = w.machines[0].clocks.read(&w.machines[0].counter, Clock::Monotonic);
    // Parked until 10 ms of the wall clock from now, which goes an hour back: only the hour and 10 ms end that.
    const HOUR: i64 = 3_600_000_000_000;
    w.must_step(Step::Set(0, -HOUR)).unwrap();
    assert_eq!(w.can().unwrap(), [Step::Tick(0, HOUR as u64 + 10_000_000)]);
    w.must_step(Step::Tick(0, 10_000_000)).unwrap();
    assert!(!w.step(step(MAIN)).unwrap());
    // Set forward again: over at once, and to the program no time has gone by on the wall but those 10 ms.
    w.must_step(Step::Set(0, HOUR)).unwrap();
    w.run_thread(MAIN).unwrap();
    assert_eq!(w.console(0), "parked 10000000 10\n");
    // It sleeps now.
    w.must_step(Step::Set(0, -HOUR)).unwrap();
    assert_eq!(w.can().unwrap(), [Step::Tick(0, 10_000_000)]);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "parked 10000000 10\nslept 10000000 -3599990\n");
    assert_eq!(w.machines[0].clocks.read(&w.machines[0].counter, Clock::Monotonic), start + 20_000_000);
}

#[test]
fn a_coarse_clock_and_a_coarse_timer_are_what_java_sees() {
    let mut w = java("Clocks", Memory::plain());
    // As on Windows: the wall clock and the waits go by 15.625 ms, nanoTime is finer.
    const GRAIN: i64 = 15_625_000;
    w.machines[0].clocks = Clocks { real_grain: GRAIN, timer_grain: GRAIN, monotonic_grain: 100, ..Clocks::default() };
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "parked 15625000 15\nslept 15625000 16\n");
}

#[test]
fn a_clock_that_goes_slower_than_the_counter_makes_a_sleep_longer() {
    let mut w = java("Clocks", Memory::plain());
    w.must_step(Step::Slew(0, -100_000_000)).unwrap();
    let before = w.machines[0].counter.cycles;
    w.run_cooperative(u64::MAX).unwrap();
    assert!(w.console(0).contains("slept 10000000 10\n"), "{}", w.console(0));
    // Two waits of 10 ms by a clock that is a tenth slow.
    assert_eq!(w.machines[0].counter.cycles - before, 22_222_223);
}

#[test]
fn a_thread_that_spins_until_a_time_ends_only_if_time_goes_by() {
    let mut w = java("Spins", Memory::plain());
    until(&mut w, MAIN, "clock(");
    let mut still = w.clone();
    for _ in 0..10_000 {
        still.must_step(step(MAIN)).unwrap();
    }
    w.machines[0].counter.pace = 1_000;
    w.run_cooperative(u64::MAX).unwrap();
    assert!(w.console(0).trim().parse::<u32>().unwrap() < 1_000);
    // Or by a tick from outside.
    assert_eq!(still.console(0), "");
    still.must_step(Step::Tick(0, 1_000_000)).unwrap();
    still.run_cooperative(u64::MAX).unwrap();
    assert!(!still.console(0).is_empty());
}

#[test]
fn a_guest_that_isnt_a_jvm_has_the_same_clocks() {
    let mut w = World::default();
    w.add(toy_machine("m", Memory::plain(), "now r0\nadd r0 500\nuntil r0\nwall r1\nnow r2\nprint {r1} {r2}"));
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "1767225600000000500 1000000500\n");
}

#[test]
fn after_a_power_failure_the_wall_clock_goes_on_and_the_other_starts_again() {
    let mut w = World::default();
    w.add(toy_machine("m", Memory::plain(), "now r0\nwall r1\nprint {r0} {r1}"));
    w.must_step(Step::Tick(0, 1000)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    w.must_step(Step::Power(0)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    let console = w.console(0);
    let read: Vec<Vec<i64>> = console.lines().map(|l| l.split(' ').map(|n| n.parse().unwrap()).collect()).collect();
    assert!(read[1][0] < read[0][0], "{console}");
    assert_eq!(read[1][1], read[0][1], "{console}");
}

#[test]
fn time_goes_by_on_every_machine_though_one_never_rests() {
    let mut w = from_the_start(CLASSES, "Naps", Memory::plain());
    let mut other = w.machines[0].clone();
    other.name = "m1".into();
    w.add(other);
    w.machines[0].set_arguments(&["-1".into()]);
    w.machines[1].set_arguments(&["5".into()]);
    let mut w = start(w);
    w.run_cooperative(300_000).unwrap();
    assert_eq!((w.console(0).as_str(), w.console(1).as_str()), ("", "awake\n"));
}
