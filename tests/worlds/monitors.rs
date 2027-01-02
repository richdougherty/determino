//! Monitors, waits, interrupts, and the states of threads.

use crate::support::*;
use determino::drive::{Rest, ThreadState, Who};
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::BTreeSet;

#[test]
fn the_hooks_run_after_the_last_thread_that_is_no_daemon_and_the_status_says_that_main_threw() {
    let mut w = java("Ends", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Ends.expected"));
    assert_eq!(w.machines[0].processes[0].ended, Some(1));
    let mut w = java("Hello", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.machines[0].processes[0].ended, Some(0));
}

#[test]
fn the_jdks_lock_parks_the_second_thread_until_the_first_unlocks() {
    for memory in [
        "plain",
        "x86",
        "arm",
        "arm-interpreted",
        "riscv",
        "riscv-interpreted",
        "power",
        "power-interpreted",
        "views",
        "jam",
    ] {
        let mut w = two_threads("Locks", Memory::named(memory).unwrap());
        until(&mut w, A, "store Locks.count");
        w.run_thread(B).unwrap();
        while w.step(Step::Drain(0, 0, 2)).unwrap() {
            w.run_thread(B).unwrap();
        }
        let threads = w.look("threads", 0).unwrap();
        assert!(threads.contains("0/0/2 park (waits)"), "{threads}");
        assert!(threads.contains("AbstractQueuedSynchronizer.acquire"), "{threads}");
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "count 2\n");
    }
}

#[test]
fn the_second_thread_waits_while_the_first_initializes_a_class() {
    let mut w = two_threads("Late", Memory::plain());
    until(&mut w, A, "store Late$Slow.value");
    w.run_thread(B).unwrap();
    let all = w.look("threads", 0).unwrap();
    assert!(all.contains("0/0/2 woken") && all.contains("(waits)"), "{all}");
    assert!(w.look("jvm", 0).unwrap().contains("Late$Slow: being initialized by thread 1"));
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "5 5\n");
}

/// As a real JVM: RUNNABLE, also after an interrupt, whose status stays.
#[test]
fn two_threads_whose_classes_need_each_other_wait_for_ever_and_say_they_run() {
    let mut w = two_threads("Needs", Memory::plain());
    until(&mut w, A, "Needs$Right");
    until(&mut w, B, "Needs$Left");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "RUNNABLE RUNNABLE\nRUNNABLE true\n");
    // One after the other there is no trouble.
    let mut w = two_threads("Needs", Memory::plain());
    w.run_thread(A).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "2 1\n");
}

/// Who was told says BLOCKED until it has had the lock, as seen on a real JVM.
#[test]
fn a_thread_told_that_a_class_is_done_is_blocked_until_it_goes_on() {
    let mut w = two_threads("Late", Memory::plain());
    until(&mut w, A, "store Late$Slow.value");
    w.run_thread(B).unwrap();
    until(&mut w, A, "threadStatus = 1025");
    w.must_step(step(A)).unwrap();
    until(&mut w, A, "unlock");
    // It has been told, and the lock is still the other's.
    until(&mut w, B, "again");
    assert!(!w.step(step(B)).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "5 5\n");
}

#[test]
fn a_waiting_thread_goes_on_only_after_the_notice_and_with_the_monitor() {
    let mut w = two_threads("Notices", Memory::plain());
    w.run_thread(A).unwrap();
    // In the wait set, without the monitor: the other can have it.
    until(&mut w, B, "notify");
    assert!(!w.step(step(A)).unwrap());
    w.must_step(step(B)).unwrap();
    // It has the notice, and the monitor is still the other's.
    until(&mut w, A, "again");
    assert!(!w.step(step(A)).unwrap());
    until(&mut w, B, "unlock");
    w.must_step(step(B)).unwrap();
    w.must_step(step(A)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "there\n");
}

#[test]
fn an_interrupt_ends_a_wait_and_one_that_comes_before_the_wait_isnt_lost() {
    let mut w = two_threads("Interrupted", Memory::plain());
    // Into the wait set first, then the interrupt.
    let mut before = w.clone();
    w.run_thread(A).unwrap();
    assert!(w.look("threads", 0).unwrap().contains("(waits)"));
    w.run_thread(B).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "interrupted\n");
    // The interrupt comes when the waiter has asked whether there is one, and doesn't yet wait.
    until(&mut before, A, "wait ");
    before.run_thread(B).unwrap();
    before.run_cooperative(u64::MAX).unwrap();
    assert_eq!(before.console(0), "interrupted\n");
}

/// It has the monitor again and is called waiting still. When it is called running, the interrupt has been taken back.
#[test]
fn who_an_interrupt_wakes_is_waiting_until_it_has_cleared_that() {
    let mut w = two_threads("GivesUp", Memory::plain());
    w.run_thread(B).unwrap();
    until(&mut w, A, "unlock");
    w.must_step(step(A)).unwrap();
    until(&mut w, B, "again");
    let mut seen = BTreeSet::new();
    while !seen.contains("RUNNABLE false\n") {
        let mut now = w.clone();
        until(&mut now, A, "write fd 1");
        now.must_step(step(A)).unwrap();
        seen.insert(now.console(0));
        w.must_step(step(B)).unwrap();
    }
    let seen: Vec<_> = seen.iter().map(|s| s.trim()).collect();
    assert_eq!(seen, ["RUNNABLE false", "WAITING false", "WAITING true"]);
}

#[test]
fn of_two_that_are_notified_at_once_the_second_can_be_interrupted_after_the_first_is_blocked() {
    const C: Who = (0, 0, 3);
    let mut w = java("OneByOne", Memory::plain());
    for t in [A, B] {
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
        w.run_thread(t).unwrap();
    }
    until(&mut w, MAIN, "notify");
    w.must_step(step(MAIN)).unwrap();
    until(&mut w, MAIN, "notify");
    w.run_thread(C).unwrap();
    // It leaves the wait set.
    w.must_step(step(B)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert!(w.console(0).starts_with("first is BLOCKED\n"), "{}", w.console(0));
    assert!(w.console(0).contains("second threw"), "{}", w.console(0));
}

#[test]
fn who_an_interrupt_wakes_sees_that_it_is_interrupted() {
    let mut w = two_threads("Interrupted", Memory::named("views").unwrap());
    w.run_thread(A).unwrap();
    w.run_thread(B).unwrap();
    until(&mut w, A, "again");
    until(&mut w, A, "load java.lang.Thread");
    // It can't see the flag as it was before.
    assert!(!w.step(Step::Older(0, 0, 1, 1)).unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "interrupted\n");
}

#[test]
fn a_threads_state_is_what_a_real_jvm_says_it_is() {
    for memory in [
        "plain",
        "x86",
        "arm",
        "arm-interpreted",
        "riscv",
        "riscv-interpreted",
        "power",
        "power-interpreted",
        "views",
        "jam",
    ] {
        let mut w = java("States", Memory::named(memory).unwrap());
        // Main asks again and again, so each thread has its turn: the other goes as far as it can after each step.
        while w.can().unwrap().iter().any(|s| !matches!(s, Step::Tick(..))) {
            for t in w.machines[0].processes[0].threads.numbers().collect::<Vec<_>>() {
                let who = (0, 0, t);
                let _ = w.step(step(who)).unwrap() || w.step(Step::Drain(0, 0, t)).unwrap();
            }
        }
        assert_eq!(w.console(0), include_str!("../guests/States.expected"), "{memory}");
    }
}

#[test]
fn a_wait_or_a_notice_without_the_monitor_throws_as_in_a_real_jvm() {
    let mut w = java("Owners", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Owners.expected"));
}

/// Notified's two waiters are in the wait set, the one with a time limit first; and its other thread has begun.
fn two_wait_and_one_notifies() -> World {
    let mut w = java("Notified", Memory::plain());
    for t in [A, B] {
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
        w.run_thread(t).unwrap();
    }
    until(&mut w, MAIN, "spawn");
    w.must_step(step(MAIN)).unwrap();
    w
}

#[test]
fn a_waiter_whose_time_is_over_leaves_the_notice_to_the_next() {
    const C: Who = (0, 0, 3);
    let mut w = two_wait_and_one_notifies();
    // The time is over and the waiter gone from the wait set, when the notifying thread has the monitor already.
    until(&mut w, C, "notify");
    w.must_step(Step::Tick(0, 5_000_000)).unwrap();
    let mut late = w.clone();
    w.must_step(step(A)).unwrap();
    w.run_thread(C).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    // Interrupted besides, before it had the monitor again.
    assert_eq!(w.console(0), "threw; went on\n");
    // It is over, and the waiter hasn't done anything about it: the notice goes to it, and is all there is.
    late.run_thread(C).unwrap();
    late.run_cooperative(u64::MAX).unwrap();
    assert!(late.next_request(B).unwrap().is_some(), "{}", late.console(0));
}

#[test]
fn who_was_notified_and_then_interrupted_goes_on_and_the_notice_isnt_lost() {
    const C: Who = (0, 0, 3);
    let mut w = two_wait_and_one_notifies();
    w.run_thread(C).unwrap();
    // B waits on; another notice, given by hand, lets the program end.
    w.run_thread(A).unwrap();
    assert!(w.next_request(A).unwrap().is_none());
    let process = &mut w.machines[0].processes[0];
    let (_, waiting) =
        process.monitors.waiting.iter_mut().find(|(_, w)| w.iter().any(|w| w.thread == Some(2))).unwrap();
    let b = waiting.pop().unwrap();
    process.monitors.woken.insert(b.who, b.times);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "went on, interrupted; went on\n");
}

/// Seen on a real JDK 21, twice in some millions of rounds. Java doesn't allow it.
#[test]
fn on_21_a_notice_can_be_lost_to_an_interrupt_of_the_same_moment_and_only_if_asked_for() {
    const C: Who = (0, 0, 3);
    let lose = Step::Overlook(0, 0, 3);
    let begun = |arguments: &[String]| {
        let mut w = from_the_start(CLASSES, "Notified", Memory::plain());
        w.machines[0].set_arguments(arguments);
        let mut w = start(w);
        for t in [Some(A), Some(B), None] {
            until(&mut w, MAIN, "spawn");
            w.must_step(step(MAIN)).unwrap();
            t.iter().for_each(|t| _ = w.run_thread(*t).unwrap());
        }
        until(&mut w, C, "notify");
        w
    };
    let mut mended = begun(&["interrupt".into()]);
    mended.machines[0].set_quirk("interrupt-takes-notify", false).unwrap();
    assert!(!mended.step(lose).unwrap());
    // The first waiter sleeps: it can't overlook anything.
    assert!(!begun(&[]).step(lose).unwrap());
    let mut w = begun(&["before".into()]);
    assert!(!w.can().unwrap().contains(&lose));
    let mut usual = w.clone();
    usual.run_thread(C).unwrap();
    usual.run_thread(A).unwrap();
    let before = w.steps_done();
    w.must_step(lose).unwrap();
    assert_eq!(w.steps_done(), before + 1);
    w.run_thread(C).unwrap();
    w.run_thread(A).unwrap();
    // Either way the second waits on. But the first has the notice in the one, and in the other nobody has.
    let first = |w: &mut World| {
        let process = &mut w.machines[0].processes[0];
        let (_, waiting) =
            process.monitors.waiting.iter_mut().find(|(_, w)| w.iter().any(|w| w.thread == Some(2))).unwrap();
        let b = waiting.pop().unwrap();
        process.monitors.woken.insert(b.who, b.times);
        w.run_cooperative(u64::MAX).unwrap();
        w.console(0)
    };
    assert_eq!(first(&mut usual), "went on, interrupted; went on\n");
    assert_eq!(first(&mut w), "threw; went on\n");
}

/// The first is within the loader's code; the second can't come there, though the loader itself locks nothing.
#[test]
fn a_loader_that_is_not_parallel_capable_has_its_monitor_held_by_whoever_asks_it() {
    let mut w = two_threads("Rivals$Held", Memory::plain());
    until(&mut w, A, "Rivals$Kid.class");
    w.run_thread(B).unwrap();
    // It has said that it is BLOCKED, which is 1025, and can't go on.
    assert!(!w.step(step(B)).unwrap());
    assert!(w.look("threads", 0).unwrap().contains("the JVM's call of a class loader"));
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "class Rivals$Kid class Rivals$Kid true true\n");
}

#[test]
fn a_jdk_25s_threads_say_what_state_they_are_in() {
    let Some(m) = machine_25("States") else { return };
    let mut w = World::default();
    w.add(m);
    while w.can().unwrap().iter().any(|s| !matches!(s, Step::Tick(..))) {
        for t in w.machines[0].processes[0].threads.numbers().collect::<Vec<_>>() {
            w.step(step((0, 0, t))).unwrap();
        }
    }
    assert_eq!(w.console(0), include_str!("../guests/States.expected"));
}

#[test]
fn a_wait_with_a_time_below_zero_throws_and_from_where_each_jdk_does() {
    let mut w = java("Negative", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "timeout value is negative, from wait0\n".repeat(2));
    on_25("Negative", &"timeout value is negative, from wait\n".repeat(2));
}

/// HotSpot's exit chooses whom it wakes, lets the monitor go, and wakes that one by the event that a wait uses too. By
/// then it may have had the monitor and wait: it wakes, notified by nobody.
#[test]
fn a_thread_wakes_from_its_wait_by_the_exit_that_let_it_into_the_monitor() {
    let on_25 = machine_25("Exits").map(|m| World { machines: vec![m], ..World::default() });
    for w in [Some(java("Exits", Memory::plain())), on_25].into_iter().flatten() {
        let mut w = w;
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
        // It stands still before the monitor that main has.
        w.run_thread(A).unwrap();
        until(&mut w, MAIN, "wake waiting thread");
        // Woken before it has it: nothing more comes of that, and it waits for ever.
        let mut stuck = w.clone();
        stuck.must_step(step(MAIN)).unwrap();
        stuck.run_cooperative(u64::MAX).unwrap();
        assert_eq!(stuck.console(0), "");
        // It has it, waits, and only then is woken.
        w.run_thread(A).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "woke\n");
    }
}

/// The expected lines are a real JVM's, of 21 and of 25, in tenths of a second.
#[test]
fn a_bean_tells_how_long_threads_were_blocked_and_waited_since_that_was_switched_on() {
    let mut w = java("Contended", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Contended.expected"));
    on_25("Contended", include_str!("../guests/Contended.expected"));
}

/// What each thread waits for and has, and those who wait in a circle, with those of the real JVM's oddities that show.
#[test]
fn what_threads_wait_for_and_hold_is_told_as_by_a_real_jvm() {
    let mut w = java("Dumps", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Dumps.expected"));
    on_25("Dumps", include_str!("../guests/Dumps.expected"));
}

/// A run that rests says why: here two threads that each wait for the monitor that the other has.
#[test]
fn a_world_at_rest_says_that_it_is_a_deadlock_and_who_waits_for_whom() {
    let mut w = java("Embrace", Memory::plain());
    assert_eq!(w.rest().unwrap(), Rest::Goes);
    w.run_cooperative(u64::MAX).unwrap();
    let Rest::Deadlock(circle) = w.rest().unwrap() else { panic!("{:?}", w.rest()) };
    assert_eq!(circle.len(), 2);
    let waits: Vec<_> = w.waits().into_iter().filter(|x| x.state == ThreadState::Blocked).collect();
    assert_eq!(waits.len(), 2);
    assert_eq!(waits[0].owner, Some(waits[1].who));
    assert_eq!(waits[1].owner, Some(waits[0].who));
    // The thread that returned from `main` waits for the two to end. A thread dump of a JVM calls it DestroyJavaVM, and
    // runnable; before that it was a thread like the others.
    let main = w.waits().into_iter().find(|x| x.who == (0, 0, 0)).unwrap();
    assert!(w.ends_jvm(main.who) && !w.ends_jvm(waits[0].who));
    assert_eq!((main.state, main.on, main.owner), (ThreadState::Runnable, None, None));
    assert!(!java("Embrace", Memory::plain()).ends_jvm((0, 0, 0)));
    let shown = w.rest_shown().unwrap();
    assert!(shown.starts_with("deadlock: "), "{shown}");
    assert!(shown.contains("\"left-first\" BLOCKED on java.lang.Object@"), "{shown}");
    assert!(shown.contains("held by") && shown.contains("\"right-first\""), "{shown}");
    // For whoever takes it as words: which it is, its threads, and each thread's state as Java names it.
    let rest = w.rest().unwrap();
    assert_eq!((rest.kind(), rest.parts()), ("deadlock", (circle, vec![])));
    assert_eq!(waits[0].state.name(), "BLOCKED");
    // One that has ended says so.
    let mut w = java("Hello", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.rest().unwrap(), Rest::Over);
    assert_eq!((Rest::Over.kind(), Rest::Over.parts()), ("over", (vec![], vec![])));
}

/// Two threads that each initialize a class which the other needs wait for ever. A JVM calls both runnable, and finds no
/// deadlock; a run that rests there says what it is, also where one of the two waits for a monitor.
#[test]
fn a_deadlock_between_two_static_initializers_is_found_and_names_the_classes() {
    let mut w = java("Initializers", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.rest().unwrap(), Rest::Deadlock(vec![(0, 0, 1), (0, 0, 2)]));
    let waits: Vec<_> = w.waits().into_iter().filter(|x| x.owner.is_some()).collect();
    assert_eq!(waits.len(), 2);
    assert_eq!((waits[0].state, waits[0].owner), (ThreadState::Runnable, Some((0, 0, 2))));
    assert_eq!(waits[0].on.as_deref(), Some("initialization of Initializers$Right"));
    let shown = w.rest_shown().unwrap();
    assert_eq!(
        shown,
        "deadlock: 0/0/1 \"left\", 0/0/2 \"right\" are waiting for each other\n  \
         0/0/1 \"left\" initializing Initializers$Left, waiting for initialization of Initializers$Right by 0/0/2 \"right\"\n  \
         0/0/2 \"right\" initializing Initializers$Right, waiting for initialization of Initializers$Left by 0/0/1 \"left\"\n"
    );
    let mut w = from_the_start(CLASSES, "Initializers", Memory::plain());
    w.machines[0].set_arguments(&["monitor".into()]);
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.rest().unwrap(), Rest::Deadlock(vec![(0, 0, 1), (0, 0, 2)]));
    let shown = w.rest_shown().unwrap();
    assert!(shown.contains("\"left\" BLOCKED on java.lang.Object@") && shown.contains("held by 0/0/2"), "{shown}");
    assert!(shown.contains("\"right\" waiting for initialization of Initializers$Wants by 0/0/1"), "{shown}");
}

/// The threads of a process are shown without its file descriptors, which the system's part has.
#[test]
fn the_threads_are_shown_without_the_file_descriptors() {
    let w = java("Hello", Memory::plain());
    let threads = w.look("threads", 0).unwrap();
    assert!(threads.contains("0/0/0") && !threads.contains("open file"), "{threads}");
    assert!(w.look("os", 0).unwrap().contains("fd 1: open file"));
}

/// The names that a debugger checks a point against: the loaded classes with their fields and methods, and the JDK's
/// classes, loaded or not.
#[test]
fn the_classes_and_their_members_are_known_by_name() {
    let w = java("Embrace", Memory::plain());
    assert!(w.class_names((0, 0)).contains(&"java.lang.Thread".to_string()));
    let [(name, fields, methods)] = &w.members_named((0, 0), "Thread")[..] else { panic!("one class Thread") };
    assert_eq!(name, "java.lang.Thread");
    // An instance's field, a static one, and a method.
    assert!(fields.contains(&"name".to_string()) && fields.contains(&"MAX_PRIORITY".to_string()), "{fields:?}");
    assert!(methods.contains(&"start".to_string()), "{methods:?}");
    assert!(w.members_named((0, 0), "Thred").is_empty());
    assert_eq!(w.jdk_classes_named(0, "Phaser"), ["java.util.concurrent.Phaser"]);
    assert_eq!(w.jdk_classes_named(0, "java.util.concurrent.Phaser"), ["java.util.concurrent.Phaser"]);
    assert!(w.jdk_classes_named(0, "haser").is_empty() && w.jdk_classes_named(9, "Phaser").is_empty());
}
