//! The JDK's library in runs that change threads all the time, on each model of memory.

use crate::support::*;
use determino::memory::Memory;
use determino::world::World;

/// Mixed orders, each from its seed: what the JDK's collections, locks, pools and atomics give is the same in all.
fn mixed(main: &str, expected: &str, memory: &str, seeds: std::ops::Range<u64>) {
    let mut start = java(main, Memory::named(memory).unwrap());
    until(&mut start, MAIN, "spawn");
    // Else what each thread could still see grows to gigabytes.
    let settles = (memory == "views").then_some(100_000);
    mixed_on(start, expected, memory, seeds, settles);
}

const LIBRARY: &str = include_str!("../guests/Library.expected");

const WIDER: &str = include_str!("../guests/Wider.expected");

const TIMED: &str = include_str!("../guests/Timed.expected");

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_plain_memory() {
    mixed("Library", LIBRARY, "plain", 1..4);
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed("Library", LIBRARY, "x86", 1..4);
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_with_older_values() {
    mixed("Library", LIBRARY, "views", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_plain_memory() {
    mixed("Wider", WIDER, "plain", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed("Wider", WIDER, "x86", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_with_older_values() {
    mixed("Wider", WIDER, "views", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_plain() {
    mixed("Timed", TIMED, "plain", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_x86() {
    mixed("Timed", TIMED, "x86", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_views() {
    mixed("Timed", TIMED, "views", 1..4);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed("Carried", CARRIED, "x86", 1..3);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_with_older_values() {
    let mut start = java("Carried", Memory::views());
    until(&mut start, MAIN, "spawn");
    // Without this, what each place has held grows with every look at a state in a loop: a minute and a half.
    mixed_on(start, CARRIED, "views", 1..3, Some(1000));
}

fn mixed_monitors_on_25(memory: &str) {
    let Some(m) = machine_25_on(Memory::named(memory).unwrap(), "Owned") else { return };
    let mut w = World::default();
    w.add(m);
    until(&mut w, MAIN, "spawn");
    // The JDK's start stores much that every thread would keep an old view of.
    let settles = (memory == "views").then_some(10_000);
    mixed_on(w, include_str!("../guests/on25/Owned.expected"), memory, 1..3, settles);
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_plain_memory() {
    mixed_monitors_on_25("plain");
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_x86() {
    mixed_monitors_on_25("x86");
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_with_older_values() {
    mixed_monitors_on_25("views");
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_power() {
    mixed("Library", LIBRARY, "power", 1..3);
    mixed("Library", LIBRARY, "power-interpreted", 3..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_power() {
    mixed("Wider", WIDER, "power", 1..3);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_power() {
    mixed("Timed", TIMED, "power", 1..3);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_on_power() {
    mixed("Carried", CARRIED, "power", 1..2);
}

#[test]
fn a_jdk_25s_monitors_work_in_mixed_orders_on_power() {
    mixed_monitors_on_25("power");
}

// Each load and store at random: done now, in one of the ways there are, or put off.

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed("Library", LIBRARY, "arm", 1..4);
}

#[test]
fn pools_queues_and_futures_give_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed("Wider", WIDER, "arm", 1..4);
}

#[test]
fn timed_waits_answer_as_a_real_jvms_do_on_arm() {
    mixed("Timed", TIMED, "arm", 1..4);
}

#[test]
fn virtual_threads_give_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed("Carried", CARRIED, "arm", 1..3);
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_arm() {
    mixed_monitors_on_25("arm");
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_an_interpreters_arm() {
    mixed("Library", LIBRARY, "arm-interpreted", 1..3);
}

#[test]
fn the_library_gives_a_real_jvms_output_in_mixed_orders_on_an_arm_without_atomics() {
    mixed("Library", LIBRARY, "arm-8.0", 1..3);
    mixed("Timed", TIMED, "arm-8.0-interpreted", 1..2);
}

#[test]
fn a_jdk_25s_monitors_give_a_real_jvms_output_in_mixed_orders_on_an_arm_without_atomics() {
    mixed_monitors_on_25("arm-8.0");
    mixed_monitors_on_25("arm-neoverse");
}

#[test]
fn who_watches_a_directory_is_told_the_same_in_mixed_orders() {
    mixed("Watches", include_str!("../guests/Watches.expected"), "plain", 1..3);
}

/// Monitors that OpenJ9 keeps for a thread and takes away again: what the programs give is the same as with no orders.
#[test]
fn openj9s_monitors_change_nothing_that_the_library_gives_in_mixed_orders_on_x86() {
    let on = |main: &str, memory: &str| {
        let mut w = from_the_start(CLASSES, main, Memory::named(memory).unwrap());
        w.machines[0].set_jvm("openj9").unwrap();
        start(w)
    };
    for main in ["Library", "Wider", "Timed", "Carried"] {
        let mut plain = on(main, "plain");
        plain.run_cooperative(u64::MAX).unwrap();
        let mut w = on(main, "x86");
        until(&mut w, MAIN, "spawn");
        mixed_on(w, &plain.console(0), "x86", 1..3, None);
    }
}
