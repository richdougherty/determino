//! Data races where the step that loads or stores isn't the whole story: it fails, or the processor puts it off.

use crate::support::*;
use determino::drive::{By, Run};
use determino::guest::Request;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::BTreeSet;

/// Both threads have started and done nothing yet, and races are looked for.
fn outcomes(how: &str, memory: &str, packages: &[&str]) -> World {
    let mut w = from_the_start(CLASSES, "Outcomes", Memory::named(memory).unwrap());
    w.machines[0].set_arguments(&[how.to_string()]);
    let mut w = start(w);
    for _ in 0..2 {
        assert!(w.run_until(MAIN, "spawn").unwrap());
        w.must_step(step(MAIN)).unwrap();
    }
    match packages {
        [] => w.detect_races(true),
        _ => w.detect_races_in(&packages.iter().map(|p| p.to_string()).collect::<Vec<_>>()),
    }
    w
}

/// The names of what raced, without the addresses.
fn raced(w: &World) -> BTreeSet<String> {
    let name = |name: &str| match name.split_once('@') {
        Some((class, rest)) => format!("{class}{}", rest.trim_start_matches(|c: char| c.is_ascii_digit())),
        None => name.to_string(),
    };
    w.races().iter().map(|r| name(&r.name)).collect()
}

/// The first thread to its end, then the second.
fn in_turn(mut w: World) -> World {
    w.run_thread(A).unwrap();
    w.run_thread(B).unwrap();
    w.run_cooperative(1_000_000).unwrap();
    w
}

fn names(all: &[&str]) -> BTreeSet<String> {
    all.iter().map(|s| s.to_string()).collect()
}

/// It has stored nothing that the other thread could load, so it puts nothing before what that thread does.
#[test]
fn a_compare_and_set_orders_what_was_before_it_only_if_it_stores() {
    let stored = in_turn(outcomes("stores", "plain", &[]));
    assert_eq!((stored.console(0).trim(), raced(&stored)), ("true 13 1", names(&["Outcomes.after"])));
    let failed = in_turn(outcomes("fails", "plain", &[]));
    let all = ["Outcomes.after", "Outcomes.before", "Ledger.count", "Ledger[][0]", "Outcomes.loaded"];
    assert_eq!((failed.console(0).trim(), raced(&failed)), ("false 4 1", names(&all)));
}

/// What a processor puts off counts where it stands in the program, and once. So it is the same races.
#[test]
fn what_a_processor_puts_off_races_as_if_it_had_not() {
    for (memory, how) in ["arm", "power"].iter().flat_map(|m| ["stores", "fails", "locks"].map(|how| (*m, how))) {
        let expected = raced(&in_turn(outcomes(how, memory, &["Outcomes"])));
        let mut w = outcomes(how, memory, &["Outcomes"]);
        let mut put_off = 0;
        for who in [A, B] {
            let (m, p, t) = who;
            while !w.machines[m as usize].processes[p as usize].threads[t as usize].gone {
                if w.step(Step::Later(m, p, t)).unwrap() {
                    put_off += 1;
                } else if !w.step(step(who)).unwrap() {
                    break;
                }
                // Done at once, so that nothing else is different.
                while let Some(s) = w.can().unwrap().into_iter().find(|s| matches!(s, Step::Late(..) | Step::Reach(..)))
                {
                    w.must_step(s).unwrap();
                }
            }
        }
        w.run_cooperative(1_000_000).unwrap();
        assert!(put_off > 4, "{memory}, {how}: {put_off}");
        assert_eq!(raced(&w), expected, "{memory}, {how}");
    }
}

#[test]
fn races_are_found_by_the_class_of_the_object_too() {
    for (class, expected) in [("Ledger", &["Ledger.count", "Ledger[][0]"][..]), ("AtomicInteger", &[])] {
        assert_eq!(raced(&in_turn(outcomes("fails", "plain", &[class]))), names(expected), "{class}");
    }
}

/// Though the value is what it would have stored.
#[test]
fn a_compare_and_set_that_failed_is_not_who_stored_the_value() {
    let mut w = outcomes("stores", "plain", &[]);
    w.observe(true);
    let at = loop {
        match w.next_request(A).unwrap() {
            Some(Request::Swap(s)) if w.describe(step(A)).contains("AtomicInteger") => break s.at,
            _ => w.must_step(step(A)).unwrap(),
        }
    };
    w.machines[0].processes[0].memory.fill(at, &9i32.to_le_bytes());
    w.must_step(step(A)).unwrap();
    assert!(!matches!(w.origin((0, 0), at), Some(By::Step(o)) if o.who == A));
}

fn ordered_outside(how: &str) -> World {
    let mut w = from_the_start(CLASSES, "OrderedOutside", Memory::plain());
    w.machines[0].set_arguments(&[how.to_string()]);
    w = start(w);
    w.detect_races_in(&["OrderedOutside".to_string()]);
    w
}

/// A flag that isn't in the heap orders as a volatile field does, and a plain one there races itself.
#[test]
fn a_flag_outside_the_heap_orders_what_is_before_it() {
    for (how, races) in [("native", &[][..]), ("mapped", &[]), ("plain", &["OrderedOutside.before", "memory[0]"])] {
        let mut w = ordered_outside(how);
        // What is outside the heap is no class's.
        w.detect_races(true);
        w.run_cooperative(5_000_000).unwrap();
        assert_eq!(w.console(0).trim(), "2", "{how}");
        assert_eq!(raced(&w), names(races), "{how}");
    }
}

/// Whoever uses a class waits for the end of its initialization. A thread that the initializer starts doesn't.
#[test]
fn an_initializer_races_with_who_does_not_wait_for_it() {
    for (how, printed, races) in
        [("initializer", "2", &["OrderedOutside.before"][..]), ("initialized", "4", &["OrderedOutside.seen"][..0])]
    {
        let mut w = ordered_outside(how);
        if how == "initializer" {
            // The thread that the initializer starts has read before that stores. Its end waits for `start`.
            assert!(w.run_until(MAIN, "spawn").unwrap());
            w.must_step(step(MAIN)).unwrap();
            w.run_thread(A).unwrap();
        }
        w.run_cooperative(5_000_000).unwrap();
        assert_eq!(w.console(0).trim(), printed, "{how}");
        assert_eq!(raced(&w), names(races), "{how}");
    }
}

/// After a power failure other threads have the numbers of those before it, and other values their addresses.
#[test]
fn threads_from_before_a_power_failure_race_with_none_after_it() {
    let mut w = ordered_outside("plain");
    w.run_cooperative(5_000_000).unwrap();
    let times = |w: &World| w.races().iter().map(|r| r.times).sum::<u64>();
    let found = times(&w);
    assert!(found > 0);
    w.must_step(Step::Power(0)).unwrap();
    for _ in 0..2 {
        assert!(w.run_until(MAIN, "spawn").unwrap());
        w.must_step(step(MAIN)).unwrap();
    }
    // One thread alone, which stores where the others did.
    w.run_thread(A).unwrap();
    assert!(w.is_gone(A));
    assert_eq!(times(&w), found);
}

/// A value that a thread leaves for another by any of the ways in which the language orders them, in several orders of the threads:
/// no race, with either JVM. Without one of those it is one.
#[test]
fn what_the_language_orders_is_no_race() {
    let ways = ["join", "alive", "sleep", "wait", "park", "asks", "joins", "finalizer", "cleaner", "queue"];
    for (jvm, how) in ["hotspot", "openj9"].iter().flat_map(|jvm| ways.iter().chain(&["none"]).map(move |h| (jvm, *h)))
    {
        let mut begun = from_the_start(CLASSES, "HandsOver", Memory::x86());
        begun.machines[0].set_jvm(jvm).unwrap();
        begun.machines[0].set_arguments(&[how.to_string()]);
        let mut begun = start(begun);
        begun.detect_races(true);
        for order in ["threads=round-robin", "threads=random seed=1", "threads=random seed=2"] {
            let mut w = begun.clone();
            w.run(&Run { policy: order.parse().unwrap(), most: 30_000_000, ..Run::default() }).unwrap();
            assert!(w.console(0).starts_with(how), "{jvm}, {how}, {order}: {}", w.console(0));
            let expected = names(if how == "none" { &["HandsOver.value"] } else { &[] });
            assert_eq!(raced(&w), expected, "{jvm}, {how}, {order}");
        }
    }
}

/// Who loads an older value of a volatile variable comes after the store that made it, and not after the later ones.
/// A value from before the flag was stored tells nothing: a race then, and none with either value that was stored.
#[test]
fn a_load_of_an_older_value_learns_only_what_was_told_by_then() {
    let at_flag = |w: &World, who: (u32, u32, u32)| {
        let does = w.describe(step(who));
        does.contains("flag") && !does.contains("links")
    };
    for (memory, values) in [
        ("plain", "12"),
        ("x86", "012"),
        ("views", "012"),
        ("jam", "012"),
        ("arm", "012"),
        ("riscv", "012"),
        ("power", "012"),
    ] {
        let mut w = start(from_the_start(CLASSES, "ToldTwice", Memory::named(memory).unwrap()));
        for _ in 0..2 {
            while !w.run_until(MAIN, "spawn").unwrap() {
                w.must_step(Step::Drain(0, 0, 0)).unwrap();
            }
            w.must_step(step(MAIN)).unwrap();
        }
        w.detect_races(true);
        // It stands there before the other begins: what it did until then shows it nothing.
        while !at_flag(&w, B) {
            w.must_step(step(B)).unwrap();
        }
        let mut seen = BTreeSet::new();
        let mut looks = |w: &World| {
            let all = w.can().unwrap().into_iter();
            for s in all.filter(|s| matches!(s, Step::Thread(0, 0, 2) | Step::Older(0, 0, 2, _))) {
                let mut w = w.clone();
                w.must_step(s).unwrap();
                w.run_cooperative(1_000_000).unwrap();
                let value = w.console(0).trim().to_string();
                let races = if value == "0" { names(&["ToldTwice.data"]) } else { names(&[]) };
                assert_eq!(raced(&w), races, "{memory}, {s}, {value}");
                seen.insert(value);
            }
        };
        // What a store of the other's waits for: to leave its buffer, to be done, or to reach all.
        let on_its_way = |w: &World| {
            let is = |s: &Step| matches!(s, Step::Drain(0, 0, 1) | Step::Late(0, 0, 1, ..) | Step::Reach(..));
            w.can().unwrap().into_iter().find(is)
        };
        for _ in 0..2 {
            while !at_flag(&w, A) {
                if !w.step(step(A)).unwrap() {
                    let s = on_its_way(&w).unwrap();
                    w.must_step(s).unwrap();
                }
            }
            // On ARM and POWER it is put off, if it can be.
            if !w.step(Step::Later(0, 0, 1)).unwrap() {
                w.must_step(step(A)).unwrap();
            }
            looks(&w);
            while let Some(s) = on_its_way(&w) {
                w.must_step(s).unwrap();
                looks(&w);
            }
        }
        assert_eq!(seen.into_iter().collect::<String>(), values, "{memory}");
    }
}
