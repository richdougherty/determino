//! Virtual threads and continuations.

use crate::support::*;
use determino::drive::{started, Point, Run, ThreadState, Value, Who};
use determino::memory::Memory;
use determino::os::Machine;
use determino::world::{Step, World};

/// Its frames go on on whichever carrier is next, in any order of the threads.
#[test]
fn virtual_threads_give_a_real_jvms_output() {
    let mut w = java("Carried", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), CARRIED);
}

#[test]
fn continuations_yield_and_refuse_as_a_real_jvms_do() {
    let mut w = java("Resumes", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Resumes.expected"));
}

#[test]
fn scoped_values_are_found_on_the_stack_and_in_each_threads_own_cache() {
    let mut w = with_previews("Scoped");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Scoped.expected"));
}

/// `getState` of real JVMs, HotSpot's and OpenJ9's 21 and 25, says the same.
#[test]
fn the_virtual_threads_of_a_process_are_told_with_their_states_and_calls_wherever_their_frames_are() {
    let mut open_j9 = from_the_start(CLASSES, "Virtuals", Memory::plain());
    open_j9.machines[0].set_jvm("openj9").unwrap();
    let mut all = vec![(false, java("Virtuals", Memory::plain())), (false, start(open_j9))];
    for jvm in ["hotspot", "openj9"] {
        let Some(mut m) = new_25(Memory::plain(), "Virtuals") else { continue };
        m.set_jvm(jvm).unwrap();
        all.push((true, start(World { machines: vec![m], ..World::default() })));
    }
    for (is_25, mut w) in all {
        assert_eq!(w.virtual_threads((0, 0)), []);
        let printed = include_str!("../guests/Virtuals.expected");
        w.run(&Run { points: vec![(vec![], Point::read("outputs ends TERMINATED").unwrap())], ..Run::default() })
            .unwrap();
        assert_eq!(w.console(0), printed);
        let all = w.virtual_threads((0, 0));
        let told: String = all.iter().map(|t| format!("{} {}\n", t.name, t.state.name())).collect();
        // Those that haven't begun or have ended aren't there.
        assert_eq!(told, printed.lines().take(4).map(|l| format!("{l}\n")).collect::<String>());
        let called = [("OPENED", "await"), ("", "sleep"), ("MONITOR", "lambda$main$"), ("NOTICE", "wait")];
        for (t, (on, call)) in all.iter().zip(called) {
            let calls = w.virtual_thread_calls((0, 0), t.object);
            assert!(calls.iter().any(|c| c.method.starts_with(call)), "{t:?}");
            assert!(calls.iter().any(|c| c.class == "Virtuals" && c.line.is_some()), "{t:?}");
            assert!(calls.iter().all(|c| c.class != "java.util.concurrent.ForkJoinPool"), "{t:?}");
            let object = match w.static_field((0, 0), &format!("Virtuals.{on}")) {
                Some(Value::Reference(o)) => Some(w.machines[0].processes[0].place(o as u64)),
                _ => None,
            };
            if on != "OPENED" {
                assert_eq!(t.on, object, "{t:?}");
            }
            // With a monitor, 21 keeps the carrier.
            assert_eq!(t.carrier.is_some(), !is_25 && matches!(on, "MONITOR" | "NOTICE"), "{t:?}");
            assert!(t.state != ThreadState::Runnable);
        }
        // What it is parked for: the latch's own synchronizer.
        assert!(all[0].on.as_ref().unwrap().contains("CountDownLatch$Sync"), "{:?}", all[0].on);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.virtual_threads((0, 0)), [], "the JVM has ended");
    }
}

/// Real JVMs, HotSpot 21 and 25 and OpenJ9 21 and 25, do the same.
#[test]
fn a_virtual_thread_stays_with_its_carrier_below_the_same_calls_as_on_a_real_jvm() {
    let mut w = java("Pins", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Pins.expected"));
    on_25("Pins", include_str!("../guests/Pins-25.expected"));
}

/// As in OpenJDK 21, and not in 25: the program hangs, though nothing holds the second up but the first's carrier.
#[test]
fn a_virtual_thread_that_parks_with_a_monitor_keeps_its_carrier() {
    let mut w = java("Pinned", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "");
    let threads = w.look("threads", 0).unwrap();
    assert!(threads.contains("java/lang/VirtualThread.parkOnCarrierThread"), "{threads}");
}

#[test]
fn one_that_waits_is_given_another_carrier_and_one_without_a_monitor_leaves_its_own() {
    for main in ["Pinned$Waits", "Pinned$Free"] {
        let mut w = java(main, Memory::plain());
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "the second ran\n", "{main}");
    }
}

/// The carrier is about to say PARKED (4). The unpark sees PARKING, so it only leaves its permit; and the carrier has to
/// look at that once more. Or the unpark comes just after, and has to have the frames run again itself.
#[test]
fn an_unpark_just_before_or_after_a_virtual_thread_is_parked_isnt_lost() {
    for after in [false, true] {
        let mut w = java("Unparked", Memory::plain());
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
        until(&mut w, A, ".state = 4 Volatile");
        assert!(w.look("threads", 0).unwrap().contains("put away under"));
        if after {
            w.run_thread(A).unwrap();
        }
        // The frames that were put away are part of what is written down.
        assert!(World::read(&w.written()).unwrap() == w);
        w.run_thread(MAIN).unwrap();
        assert_eq!(w.console(0), "");
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "goes on\n", "{after}");
        assert!(!w.look("threads", 0).unwrap().contains("put away under"));
    }
}

/// `Some.java:123` as `Some.java`.
fn without_lines(told: &str) -> String {
    let mut parts = told.split(".java:");
    let first = parts.next().unwrap_or_default().to_string();
    parts.fold(first, |all, part| all + ".java" + part.trim_start_matches(|c: char| c.is_ascii_digit()))
}

#[test]
fn a_jdk_25s_virtual_threads_keep_their_monitors_and_leave_their_carrier_for_one() {
    on_25("Owned", include_str!("../guests/on25/Owned.expected"));
    on_25("Resumes", include_str!("../guests/on25/Resumes.expected"));
    // Its trace has a line of the JDK's own source, which isn't the same in each update of 25.
    let Some(m) = machine_25("Carried") else { return };
    let mut w = World::default();
    w.add(m);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(without_lines(&w.console(0)), without_lines(include_str!("../guests/on25/Carried.expected")));
    // With 21 this one stands still.
    on_25("Pinned", "the second ran\n");
}

/// Each of the others for as long as it can. Time doesn't go by.
fn all_but(w: &mut World, who: Who) {
    let next = |w: &World| {
        let of = |s: &Step| matches!(s, Step::Thread(m, p, t) if (*m, *p, *t) != who);
        w.can().unwrap().into_iter().find(of)
    };
    while let Some(Step::Thread(m, p, t)) = next(w) {
        w.run_thread((m, p, t)).unwrap();
    }
}

/// A virtual thread on its way out of its carrier or back, and main, which lets it go on. Before each step of the one that
/// has to do with the virtual thread or a monitor, the other goes as far as it can.
fn interrupted_everywhere(main: &str, main_is_interrupted: bool) {
    // With OpenJ9 also on a Semeru, whose class library waits by another native method.
    let semeru = std::env::var("SEMERU25").unwrap_or("SEMERU25".into());
    for (jvm, m) in [
        ("hotspot", new_25(Memory::plain(), main)),
        ("openj9", new_25(Memory::plain(), main)),
        ("semeru", new_with(&semeru, Memory::plain(), main)),
    ] {
        let Some(mut m) = m else { continue };
        m.set_jvm(if jvm == "hotspot" { jvm } else { "openj9" }).unwrap();
        interrupted_everywhere_on(jvm, m, main_is_interrupted);
    }
}

fn interrupted_everywhere_on(jvm: &str, m: Machine, main_is_interrupted: bool) {
    let mut w = World::default();
    w.add(started(m).unwrap());
    until(&mut w, MAIN, "store Leaves.goes");
    if main_is_interrupted {
        all_but(&mut w, MAIN);
    } else {
        while w.console(0).is_empty() {
            let Some(s) = w.can().unwrap().into_iter().find(|s| *s != step(MAIN)) else { panic!("it never was in") };
            if w.describe(s).contains("store Leaves.in") {
                break;
            }
            w.must_step(s).unwrap();
        }
    }
    let mut points = 0;
    while points < 200 {
        let may = |s: &Step| if main_is_interrupted { *s == step(MAIN) } else { *s != step(MAIN) };
        let Some(s) = w.can().unwrap().into_iter().find(may) else { break };
        let what = w.describe(s);
        let words = ["VirtualThread@", "lock ", "wait ", "woken ", "again ", "notify", "take ", "list of virtual"];
        if words.iter().any(|t| what.contains(t)) && !what.starts_with("own") {
            points += 1;
            let mut other = if points % 25 == 0 { World::read(&w.written()).unwrap() } else { w.clone() };
            assert!(other == w);
            if main_is_interrupted {
                all_but(&mut other, MAIN);
            } else {
                other.run_thread(MAIN).unwrap();
            }
            other.run_cooperative(u64::MAX).unwrap();
            assert_eq!(other.console(0), "went on\n", "{jvm} interrupted before {what}");
        }
        w.must_step(s).unwrap();
    }
    assert!(points > 10, "{points}");
}

#[test]
fn a_virtual_thread_that_leaves_for_a_monitor_misses_no_release_whenever_it_comes() {
    interrupted_everywhere("Leaves$Enters", false);
    interrupted_everywhere("Leaves$Enters", true);
}

#[test]
fn a_virtual_thread_that_leaves_in_a_wait_misses_no_notice_whenever_it_comes() {
    interrupted_everywhere("Leaves$Waits", false);
    interrupted_everywhere("Leaves$Waits", true);
}

#[test]
fn a_virtual_thread_whose_wait_ends_by_itself_misses_no_notice_whenever_it_comes() {
    interrupted_everywhere("Leaves$WaitsAWhile", false);
    interrupted_everywhere("Leaves$WaitsAWhile", true);
}

/// A real JDK 25 does the same, four times of four each: with the virtual thread first it stood still, with the platform
/// thread first it ended. Since 25.0.6 such a thread looks from time to time.
#[test]
fn a_platform_thread_is_stranded_behind_a_virtual_one_that_was_told_and_has_no_carrier() {
    let ways = [("Stranded", true, false), ("Stranded", false, true), ("Stranded$PlatformFirst", true, true)];
    for (main, has_quirk, ends) in ways {
        let Some(mut m) = machine_25(main) else { return };
        m.set_quirk("platform-thread-stranded", has_quirk).unwrap();
        let mut w = World::default();
        w.add(m);
        // Main and another ask again and again, so all take turns, and time goes by.
        for n in 0..2_400_000 {
            if n % 1_000 == 0 {
                w.step(Step::Tick(0, 10_000_000)).unwrap();
            }
            for t in 0..w.machines[0].processes.first().map_or(0, |p| p.threads.len() as u32) {
                w.step(step((0, 0, t))).unwrap();
            }
            if !w.can().unwrap().iter().any(|s| matches!(s, Step::Thread(..))) {
                let Some(s) = w.can().unwrap().first().copied() else { break };
                w.must_step(s).unwrap();
            }
        }
        assert_eq!(w.console(0), if ends { "had it\n" } else { "" }, "{main}");
        if !ends {
            let locks = w.look("locks", 0).unwrap();
            assert!(locks.contains("next: "), "{locks}");
        }
    }
}

/// Real JVMs do the same.
#[test]
fn after_a_refused_carrier_the_virtual_threads_of_that_thread_never_run_until_another_starts_one() {
    let begins = "platform start returned\nit runs\n";
    let ends = "virtual 3 start returned\nvirtual 4 start returned\n0 ran\nfrom another start returned\n";
    let refused = |n| format!("virtual {n} {REFUSED}, is TERMINATED, alive false\n");
    let told = with_starts_failing(java("Starts", Memory::plain()), &[1]);
    assert_eq!(told, format!("{begins}{}virtual 2 start returned\n{ends}4 ran\n", refused(1)));
    let Some(m) = machine_25("Starts") else { return };
    let mut w = World::default();
    w.add(m);
    // One start of the JDK's own thread for virtual threads comes before. Here the pool looks two places back.
    let told = with_starts_failing(w, &[2, 3]);
    assert_eq!(told, format!("{begins}{}{}{ends}3 ran\n", refused(1), refused(2)));
}
