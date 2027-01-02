//! What threads see of each other's stores, on each model of memory.

use crate::support::*;
use determino::compiler::graph::About;
use determino::drive::{toy_machine, Point, Policy, Run, Who};
use determino::memory::hotspot::Runs;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::{BTreeMap, BTreeSet, HashSet};

/// The first thread has stored to its half, and stands before the load of the other half.
fn halves(memory: Memory) -> World {
    let mut w = two_threads("Halves", memory);
    until(&mut w, A, "load byte[]");
    w
}

#[test]
fn a_load_of_eight_bytes_waits_until_the_store_to_four_of_them_has_left_the_buffer() {
    let mut w = halves(Memory::x86());
    until(&mut w, B, "store byte[]");
    w.must_step(step(B)).unwrap();
    // It reads the other half around its own store, which waits, and before the other's arrives.
    w.must_step(step(A)).unwrap();
    while !w.describe(step(A)).contains("load byte[]") {
        w.must_step(step(A)).unwrap();
    }
    assert!(w.can().unwrap().contains(&Step::Drain(0, 0, 1)) && !w.can().unwrap().contains(&step(A)));
    assert!(!w.step(step(A)).unwrap());
    w.must_step(Step::Drain(0, 0, 1)).unwrap();
    w.must_step(step(A)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "0,1\n");
}

/// What the first thread prints that loads the other half and then all eight bytes, with stores so much older.
fn halves_seen(half: u32, all: u32) -> Option<String> {
    let mut w = halves(Memory::views());
    until(&mut w, B, "store byte[]");
    w.must_step(step(B)).unwrap();
    for older in [half, all] {
        until(&mut w, A, "load byte[]");
        if !w.step(if older > 0 { Step::Older(0, 0, 1, older) } else { step(A) }).unwrap() {
            return None;
        }
    }
    w.run_cooperative(u64::MAX).unwrap();
    Some(w.console(0).trim().into())
}

#[test]
fn a_load_of_eight_bytes_sees_an_older_half_unless_that_half_was_seen() {
    assert_eq!(halves_seen(0, 0).as_deref(), Some("2,200000001"));
    assert_eq!(halves_seen(1, 0).as_deref(), Some("0,200000001"));
    assert_eq!(halves_seen(1, 1).as_deref(), Some("0,1"));
    // Who has seen the other's store can't see the bytes without it.
    assert_eq!(halves_seen(0, 1), None);
}

#[test]
fn both_stores_wait_in_their_buffers_and_both_threads_read_zero() {
    let mut w = two_threads("Buffers", Memory::x86());
    for t in [A, B] {
        until(&mut w, t, "load Buffers");
    }
    let memory = w.look("memory", 0).unwrap();
    assert!(
        memory.contains("thread 1's store buffer: Buffers.x = 1")
            && memory.contains("thread 2's store buffer: Buffers.y = 1"),
        "{memory}"
    );
    for t in [A, B] {
        w.must_step(step(t)).unwrap();
    }
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "0,0\n");
}

/// On ARM and POWER the store is put off or on its way; who asks waits until it isn't.
#[test]
fn who_asks_for_another_threads_stack_sees_what_that_one_stored() {
    for memory in ["x86", "arm", "power"] {
        for jvm in ["hotspot", "openj9"] {
            let mut w = from_the_start(CLASSES, "LookedAt", Memory::named(memory).unwrap());
            w.machines[0].set_jvm(jvm).unwrap();
            let mut w = start(w);
            until(&mut w, MAIN, "spawn");
            w.must_step(step(MAIN)).unwrap();
            until(&mut w, A, "store LookedAt.x");
            w.must_step(if memory != "x86" { Step::Later(0, 0, 1) } else { step(A) }).unwrap();
            until(&mut w, A, "load LookedAt.goesOn");
            let others = |w: &World| {
                let all = w.can().unwrap().into_iter();
                all.filter(|s| matches!(s, Step::Late(..) | Step::Reach(..) | Step::Drain(..))).collect::<Vec<_>>()
            };
            assert!(!others(&w).is_empty(), "{memory}: nothing is on its way");
            while w.console(0).is_empty() {
                if !w.step(step(MAIN)).unwrap() {
                    w.must_step(others(&w)[0]).unwrap();
                }
            }
            assert_eq!(w.console(0), "1\n", "{memory}, {jvm}");
        }
    }
}

/// Each store that goes out has a number, and so has each load that is put off. A run, with much put off, is the same when
/// those numbers go past 32 bits on the way, as they do after hours.
#[test]
fn a_run_goes_on_after_four_billion_stores() {
    for memory in ["arm", "armv7", "riscv", "power"] {
        for seed in 1..=3 {
            let ends = |more: u64| {
                let mut w = two_threads("Buffers", Memory::named(memory).unwrap());
                until(&mut w, A, "store Buffers.x");
                let mut all = serde_json::to_value(&w).unwrap();
                let backend = &mut all["machines"][0]["processes"][0]["memory"]["backend"];
                let (_, model) = backend.as_object_mut().unwrap().iter_mut().next().unwrap();
                let model = model.as_object_mut().unwrap().values_mut().find(|v| v.get("cores").is_some()).unwrap();
                let raise = |v: &mut serde_json::Value, name: &str| {
                    if let Some((v, n)) = v.get_mut(name).and_then(|v| v.as_u64().map(|n| (v, n))) {
                        *v = (n + more).into();
                    }
                };
                // And when it last settled, or it would do that at once. A zero isn't written down.
                for name in ["now", "next", "settled", "last_settled"] {
                    if name.ends_with("settled") && model.get(name).is_none() {
                        model[name] = 0.into();
                    }
                    raise(model, name);
                }
                // By number; one that was taken out is written as null.
                for core in model["cores"].as_object_mut().unwrap().values_mut().filter(|c| !c.is_null()) {
                    for name in ["now", "next"] {
                        raise(core, name);
                    }
                }
                let mut w: World = serde_json::from_value(all).unwrap();
                let run = Run { policy: Policy::chaos(seed), most: 10_000_000, ..Run::default() };
                let end = w.run(&run).unwrap();
                (w.console(0).to_string(), format!("{end:?}"))
            };
            let first = ends(0);
            assert!(!first.0.is_empty(), "{memory}, {seed}: {}", first.1);
            for more in [(1 << 31) - 5, (1 << 32) - 5] {
                assert_eq!(ends(more), first, "{memory}, {seed}, from {more}");
            }
        }
    }
}

/// Where a thread may be far behind, each store is kept for it. A run has all threads see them now and then, or a loop that goes on
/// for hours takes all of the host's memory. Not while it holds a thread, which is to be left behind.
#[test]
fn a_run_doesnt_keep_every_store_of_a_long_loop() {
    for memory in ["views", "jam", "arm", "riscv", "power"] {
        let mut w = java("StoresOn", Memory::named(memory).unwrap());
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
        let kept = |w: &World| w.machines[0].processes[0].memory.kept_stores();
        let first = w.run(&Run { most: 2_000_000, ..Run::default() }).unwrap();
        let mut held = w.clone();
        assert!((1..300_000).contains(&kept(&w)), "{memory}: {} after {first:?}", kept(&w));
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), "600000\n", "{memory}");
        assert!(kept(&w) < 300_000, "{memory}: {}", kept(&w));
        if memory == "arm" {
            held.run(&Run { hold: vec![MAIN], ..Run::default() }).unwrap();
            assert!(kept(&held) > 300_000, "{memory}: {} with a thread held", kept(&held));
        }
    }
}

#[test]
fn the_same_steps_on_plain_memory_read_one() {
    let mut w = two_threads("Buffers", Memory::plain());
    for t in [A, B] {
        until(&mut w, t, "load Buffers");
    }
    for t in [A, B] {
        w.must_step(step(t)).unwrap();
    }
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "1,1\n");
}

#[test]
fn an_update_is_lost_without_the_monitor_and_a_thread_waits_with_it() {
    let mut w = two_threads("Counter", Memory::plain());
    // A holds the monitor; B comes to it and can't go on.
    until(&mut w, A, "store Counter@");
    assert!(!w.run_until(B, "with").unwrap());
    assert!(w.look("threads", 0).unwrap().contains("(waits)"));
    assert!(!w.step(step(B)).unwrap());
    // A has read the other counter and not yet written it when B does both.
    until(&mut w, A, ".without = 1");
    w.run_thread(B).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "with 2, without 1\n");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_plain() {
    copied_and_read_back("plain");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_arm() {
    copied_and_read_back("arm");
    // Not in compiled code: the last way of a weak compare-and-swap there is that it fails, and its loop would never end.
    copied_and_read_back("power-interpreted");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_x86() {
    copied_and_read_back("x86");
}

#[test]
fn a_copy_and_what_is_read_back_go_on_as_the_world_does_on_views() {
    copied_and_read_back("views");
}

fn copied_and_read_back(memory: &str) {
    let mut w = two_threads("Buffers", Memory::named(memory).unwrap());
    let start = w.clone();
    let mut taken = Vec::new();
    let mut there = World::default();
    // The last that can happen each time: another order than finish()'s.
    while let Some(s) = w.can().unwrap().last().copied() {
        if taken.len() % 50 == 0 {
            there = World::read(&w.written()).unwrap();
            assert_eq!(there, w);
        }
        // A state kept outside the world would show here: the one read back had none.
        there.must_step(s).unwrap();
        w.must_step(s).unwrap();
        // What went apart stays so: it is enough to look at some of the steps, the first and the last of each round.
        if matches!(taken.len() % 50, 0..5 | 49) {
            assert_eq!(there, w);
        }
        taken.push(s);
    }
    assert!(taken.len() > 30);
    // At the end too, when the threads have left one another all there is to leave.
    assert_eq!(World::read(&w.written()).unwrap(), w);
    let mut again = start.clone();
    for s in &taken {
        again.must_step(s.to_string().parse().unwrap()).unwrap();
    }
    assert_eq!(again, w);
    // And the first copy is as it was: it can go another way.
    let mut other = start;
    other.run_cooperative(u64::MAX).unwrap();
    assert_ne!(other.console(0), "");
    assert_ne!(other, w);
}

/// The reader comes to a load of this field: how many older values may it see?
fn older(w: &World, t: Who) -> usize {
    w.can().unwrap().iter().filter(|s| matches!(s, Step::Older(m, p, n, _) if (*m, *p, *n) == t)).count()
}

#[test]
fn a_plain_flag_leaves_old_data_to_be_seen_and_a_volatile_flag_or_a_final_field_doesnt() {
    let mut w = two_threads("Flags", Memory::views());
    w.run_thread(A).unwrap();
    let mut to = |text: &str| {
        assert!(w.run_until(B, text).unwrap(), "{text}");
        older(&w, B)
    };
    assert_eq!(to("load Flags.flag"), 1);
    // `until` goes on from here with the newest: the flag is seen, and the data may still be the old.
    assert_eq!(to("load Flags.data"), 1);
    // Nothing that the reader has seen says that the volatile flag is up. Once it sees that, only the new data.
    assert_eq!(to("load Flags.volatileFlag"), 1);
    assert_eq!(to("load Flags.data2"), 0);
    to("load Flags.box");
    assert_eq!(to(".plain"), 1);
    to("load Flags.fin");
    assert_eq!(to(".kept"), 0);
}

#[test]
fn old_data_after_a_new_flag_reaches_the_console() {
    let mut w = two_threads("Flags", Memory::views());
    w.run_thread(A).unwrap();
    for field in ["load Flags.data", ".plain"] {
        assert!(w.run_until(B, field).unwrap());
        w.must_step(Step::Older(0, 0, 2, 1)).unwrap();
    }
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "10 11 0 1\n");
}

#[test]
fn the_call_of_a_native_method_is_a_fence_unless_it_is_compiled_in_place() {
    // A calls Thread.yield() between its store and its load, B only Thread.currentThread().
    let mut w = two_threads("Yields", Memory::x86());
    until(&mut w, B, "load Yields.x");
    until(&mut w, A, "load Yields.y");
    let memory = w.look("memory", 0).unwrap();
    assert!(memory.contains("thread 2's store buffer: Yields.y = 1"), "{memory}");
    assert!(!memory.contains("thread 1's store buffer: Yields"), "{memory}");
}

/// All that this program of `Shapes` can print, in every order that its two threads' accesses can act in, from where
/// they begin with what is theirs to where they are through with it. What a thread does by itself is one step with what
/// comes after. It ends early once it has all of these.
fn shape(mut w: World, name: &str, enough: &[&str]) -> BTreeSet<String> {
    // The program's two are the last: on 17 two of the JDK's are there before them.
    let first = w.machines[0].processes[0].threads.ever() - 2;
    let [a, b] = [(0, 0, first), (0, 0, first + 1)];
    // The first of its own objects that each comes to.
    until(&mut w, a, " Shapes$");
    until(&mut w, b, " Shapes$");
    let (mut to_do, mut seen, mut out) = (vec![w], HashSet::new(), BTreeMap::new());
    while let Some(mut w) = to_do.pop() {
        // Its own steps are nobody else's concern, nor what the JDK's code looks up in objects that nobody stores to.
        let alone = |s: &str| {
            s.contains(" own ")
                || s.contains(" load ")
                    && !s.contains(" Shapes$")
                    && s.ends_with(char::is_alphanumeric)
                    && !s.ends_with(" Volatile")
                    && !s.ends_with(" AcquireRelease")
        };
        for t in [a, b] {
            while alone(&w.describe(step(t))) && w.step(step(t)).unwrap() {}
        }
        let p = &w.machines[0].processes[0];
        let mut power = p.memory.power().cloned();
        power.iter_mut().for_each(|p| p.renumber());
        if !seen.insert(
            serde_json::to_string(&(
                p.threads.iter().skip(first as usize).collect::<Vec<_>>(),
                p.memory.processor(),
                power,
                &p.monitors.permits,
            ))
            .unwrap(),
        ) {
            continue;
        }
        assert!(seen.len() < 20_000, "{name} has too many states");
        // Each is a whole world: a program gone wrong would fill the computer's memory before it has that many states.
        assert!(to_do.len() < 150, "{name} has too many states to go on from");
        let stands = [a, b].map(|t| w.describe(step(t)));
        let ends = [0, 1].map(|t| [".r = ", ".s = "].iter().any(|r| stands[t].contains(r)));
        if ends == [true; 2] && [a, b].iter().all(|t| p.memory.at_rest(t.2)) {
            // What there is to print: the object's fields and what each is about to store.
            let object: u64 = stands[0].split(['@', '.']).nth(1).unwrap().parse().unwrap();
            let fields: Vec<_> = (0..12).map(|i| p.memory.at(object + 4 * i, 4)).collect();
            out.entry((stands, fields)).or_insert_with(|| {
                w.run_cooperative(u64::MAX).unwrap();
                w.console(0).trim().to_string()
            });
            if !enough.is_empty() && enough.iter().all(|e| out.values().any(|o: &String| o == e)) {
                break;
            }
            continue;
        }
        // What the JDK's own code loads and stores acts in the program's order here, but for the swap that it is asked for.
        // An element of an array is the program's too: the JDK's own code comes to none between a shape's accesses.
        let its = [0, 1].map(|t| [" Shapes$", " swap ", " unlock ", "[]@"].iter().any(|s| stands[t].contains(s)));
        // What comes to a thread that reads no more makes a difference only once somebody waits until all have it.
        let of = |t: u32| (t - first) as usize;
        let reads = |t: u32| t >= first && (!ends[of(t)] || !p.memory.put_off(t).is_empty());
        let every = w.can().unwrap();
        let waits = ends == [true; 2] || [a, b].iter().any(|t| !ends[of(t.2)] && !every.contains(&step(*t)));
        let theirs = |s: &Step| match *s {
            Step::Thread(_, _, t) => t >= first && !ends[of(t)],
            Step::Older(_, _, t, _) | Step::Later(_, _, t) => t >= first && !ends[of(t)] && its[of(t)],
            Step::Late(..) => true,
            Step::Reach(.., t) => waits || reads(t),
            _ => false,
        };
        let mut can: Vec<_> = every.iter().copied().filter(theirs).collect();
        // On POWER a store that goes to its own thread alone, and from there to the others, can do all that one can which
        // all have at once, or which is put off.
        let alone = |t: u32| {
            let stores = [" store ", " unlock "].iter().any(|s| stands[of(t)].contains(s));
            stores && p.memory.power().is_some() && every.contains(&Step::Older(0, 0, t, 1))
        };
        let alone = [alone(first), alone(first + 1)];
        can.retain(
            |s| !matches!(*s, Step::Thread(_, _, t) | Step::Later(_, _, t) if t >= first && alone[of(t)] && its[of(t)]),
        );
        let last = can.pop().unwrap_or_else(|| panic!("{name} doesn't go on: {stands:?}"));
        for s in can {
            let mut next = w.clone();
            next.must_step(s).unwrap();
            to_do.push(next);
        }
        w.must_step(last).unwrap();
        to_do.push(w);
    }
    let out = out.into_values().collect();
    let bytes: usize = seen.iter().map(|s: &String| s.len()).sum();
    println!("{name}: {} states of {} bytes, {out:?}", seen.len(), bytes / seen.len());
    out
}

fn shape_gives(name: &str, runs: Runs, expected: &[&str]) {
    let w = two_threads(&format!("Shapes${name}"), Memory::arm(runs));
    let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
    assert_eq!(shape(w, name, &[]), expected, "{name} {runs:?}");
}

/// Compiled code stores a volatile field by an instruction that holds no later load but one of its own kind. The
/// interpreter's load isn't, so it has a barrier before it.
#[test]
fn on_arm_a_compiled_volatile_store_comes_before_an_interpreted_volatile_load() {
    let name = "StoreBufferingMixed";
    let expected: BTreeSet<_> = ["0,1", "1,0", "1,1"].map(String::from).into();
    for which in [&["sets()V"][..], &["a()I"], &["sets()V", "a()I"], &[]] {
        let mut w = two_threads(&format!("Shapes${name}"), Memory::named("arm-mixed").unwrap());
        for m in which {
            let m = w.jvm(0, 0).unwrap().method_named(&format!("Shapes${name}.{m}")).unwrap();
            // The call is left a call.
            let all = w.compile_variants((0, 0), m, 0, |c| c.about == About::Call, 9).unwrap();
            w.must_step(Step::Compile(0, 0, m, 0, *all.last().unwrap())).unwrap();
        }
        assert_eq!(shape(w, name, &[]), expected, "{which:?}");
    }
}

/// By the memory's name; on a JDK 25 if there is one.
fn shape_gives_on(memory: &str, version: u32, name: &str, expected: &[&str]) {
    let (memory_, main) = (Memory::named(memory).unwrap(), format!("Shapes${name}"));
    let w = match version {
        21 => two_threads(&main, memory_),
        17 => match machine_17_on(memory_, &main) {
            Some(m) => {
                let mut w = two_threads_on_17(m);
                // Else the memory keeps all that the three stored at the start.
                w.must_step(Step::Settle(0)).unwrap();
                w
            }
            None => return,
        },
        _ => match machine_25_on(memory_, &main) {
            Some(m) => two_threads_of(World { machines: vec![m], ..World::default() }),
            None => return,
        },
    };
    let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
    assert_eq!(shape(w, name, &[]), expected, "{name} on {memory}, {version}");
}

const ALL_FOUR: [&str; 4] = ["0,0", "0,1", "1,0", "1,1"];

/// A second thread that loads twice says both.
const ALL_BY_ONE: [&str; 4] = ["0,0", "0,1", "0,10", "0,11"];

#[test]
fn on_arm_a_store_can_pass_and_be_passed_unless_a_volatile_access_keeps_it() {
    use Runs::*;
    for runs in [Compiled, Interpreter] {
        shape_gives("StoreBuffering", runs, &ALL_FOUR);
        shape_gives("StoreBufferingVolatile", runs, &["0,1", "1,0", "1,1"]);
        shape_gives("TwoStoresEach", runs, &["1,1", "2,1", "2,2", "1,2"]);
    }
    // C2's volatile store lets a later plain load pass, the interpreter's doesn't.
    shape_gives("StoreBufferingPlainLoads", Compiled, &ALL_FOUR);
    shape_gives("StoreBufferingPlainLoads", Interpreter, &["0,1", "1,0", "1,1"]);
}

#[test]
fn on_arm_a_flag_brings_what_was_stored_before_it_only_with_an_order_on_both_sides() {
    use Runs::*;
    for runs in [Compiled, Interpreter] {
        shape_gives("MessagePassing", runs, &ALL_BY_ONE);
        shape_gives("MessagePassingVolatile", runs, &["0,0", "0,1", "0,11"]);
        shape_gives("TwoLoadsOfOne", runs, &["0,0", "0,1", "0,11"]);
    }
}

/// A load comes after the one that its address is made from, an array's index too; not after one that a branch before it
/// looks at.
#[test]
fn on_arm_a_load_stays_behind_the_one_that_gave_its_address_and_not_behind_a_branch() {
    use Runs::*;
    shape_gives("MessagePassingIndex", Compiled, &["0,0", "0,11"]);
    shape_gives("MessagePassingBranch", Compiled, &["0,0", "0,1", "0,2"]);
    shape_gives("Publishes", Compiled, &["0,0", "0,1", "0,2"]);
    shape_gives("CallsLoaded", Compiled, &["0,0", "0,1", "0,2"]);
    for runs in [Compiled, Interpreter] {
        shape_gives("PublishesFinal", runs, &["0,1", "0,2"]);
    }
}

#[test]
fn on_arm_a_store_can_be_seen_before_an_earlier_load_is_done_unless_it_is_made_from_that() {
    use Runs::*;
    for runs in [Compiled, Interpreter] {
        shape_gives("LoadBuffering", runs, &ALL_FOUR);
        shape_gives("LoadBufferingData", runs, &["0,0", "1,0", "1,1"]);
        shape_gives("LoadBufferingVolatile", runs, &["0,0", "0,1", "1,0"]);
    }
}

/// HotSpot's interpreter for AArch64 has a barrier of stores at every `return` of a method that gives nothing back,
/// so a store behind the call isn't seen before one in the method. Compiled code has none there.
#[test]
fn on_arm_the_interpreter_keeps_a_store_in_a_void_method_before_the_stores_behind_its_return() {
    shape_gives("StoreAfterReturn", Runs::Compiled, &ALL_BY_ONE);
    shape_gives("StoreAfterReturn", Runs::Interpreter, &["0,0", "0,1", "0,11"]);
}

/// HotSpot's interpreter calls a native method of the JDK's through its wrapper, which has a full barrier on the way
/// back, where C2 has the method's work in place with none.
#[test]
fn the_interpreter_has_a_full_barrier_behind_a_native_method_that_c2_has_in_place() {
    let name = "StoreBufferingOverNative";
    for compiled in [false, true] {
        let mut w = two_threads(&format!("Shapes${name}"), Memory::x86());
        if compiled {
            let m = w.jvm(0, 0).unwrap().method_named(&format!("Shapes${name}.a()I")).unwrap();
            let all = w.compile_variants((0, 0), m, 0, |_| false, 9).unwrap();
            w.must_step(Step::Compile(0, 0, m, 0, all[0])).unwrap();
        }
        // A has stored and has called `getClass()`: at its load the store is still its own only if it was compiled.
        until(&mut w, A, " load Shapes$StoreBufferingOverNative");
        let memory = w.look("memory", 0).unwrap();
        assert_eq!(memory.contains("thread 1's store buffer: Shapes"), compiled, "compiled: {compiled}\n{memory}");
    }
}

/// HotSpot's interpreters for AArch64, POWER and ARM of 32 bits have a barrier of stores behind every object or array
/// that they make; those for AArch64 and POWER at every `return` of a method that gives nothing back, too.
#[test]
fn the_interpreters_barriers_of_stores_are_each_ports_own() {
    let kept = ["0,0", "0,1", "0,11"];
    for (memory, made, returns) in [
        ("arm", &ALL_BY_ONE[..], &ALL_BY_ONE[..]),
        ("arm-interpreted", &kept, &kept),
        ("armv7-interpreted", &kept, &ALL_BY_ONE),
        ("power", &ALL_BY_ONE, &ALL_BY_ONE),
        ("power-interpreted", &kept, &kept),
    ] {
        shape_gives_on(memory, 21, "StoreAfterNew", made);
        shape_gives_on(memory, 21, "StoreAfterReturn", returns);
    }
}

/// OpenJ9's for ARM has one behind what it makes and at the end of every constructor, and none at any other `return`. Its
/// compiled code has none of these. (It is so on POWER too, where the other thread's loads come in any order all the same.)
#[test]
fn on_arm_openj9s_interpreter_has_a_barrier_of_stores_behind_an_object_and_a_constructor() {
    for (memory, kept) in [("arm", &ALL_BY_ONE[..]), ("arm-interpreted", &["0,0", "0,1", "0,11"])] {
        for (name, expected) in
            [("StoreAfterNew", kept), ("StoreAfterConstructor", kept), ("StoreAfterReturn", &ALL_BY_ONE[..])]
        {
            let w = openj9_on(memory, &format!("Shapes${name}"));
            let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
            assert_eq!(shape(w, name, &[]), expected, "{name} on {memory}");
        }
    }
}

/// The JDK's Java code for an opaque access calls the volatile one, and an interpreter runs that code.
#[test]
fn the_interpreters_have_an_opaque_access_as_a_volatile_one() {
    let (name, in_turn) = ("StoreBufferingOpaque", &["0,1", "1,0", "1,1"][..]);
    let main = format!("Shapes${name}");
    for (memory, expected) in
        [("arm", &ALL_FOUR[..]), ("arm-interpreted", in_turn), ("power", &ALL_FOUR), ("power-interpreted", in_turn)]
    {
        let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
        assert_eq!(shape(openj9_on(memory, &main), name, &[]), expected, "OpenJ9, {memory}");
        // Simple: HotSpot's interpreter on POWER has more orders than are gone through here.
        if memory == "power-interpreted" {
            continue;
        }
        let on_hotspot = two_threads(&main, Memory::named(memory).unwrap());
        assert_eq!(shape(on_hotspot, name, &[]), expected, "HotSpot, {memory}");
    }
}

/// A division of whole numbers throws if it is by 0, so it has to know its divisor. What is divided can still be on its
/// way, as with any other calculation: the store behind it goes first.
#[test]
fn on_arm_a_store_can_be_seen_before_an_earlier_load_that_is_only_divided() {
    for runs in [Runs::Compiled, Runs::Interpreter] {
        shape_gives("LoadBufferingDivided", runs, &["2,2", "2,3", "3,2", "3,3"]);
        // Nor does a store of it into an array: the search has every order of the elements' accesses too.
        shape_gives("LoadBufferingIntoArray", runs, &ALL_FOUR);
        // And into an array of bytes, step by step: both are put off, and the store
        // behind them goes out.
        let mut w = two_threads("Shapes$LoadBufferingIntoBytes", Memory::arm(runs));
        let later = Step::Later(A.0, A.1, A.2);
        until(&mut w, A, ".x");
        w.must_step(later).unwrap();
        for text in ["byte[]", ".y = 1"] {
            while !w.describe(step(A)).contains(text) {
                w.must_step(step(A)).unwrap();
            }
            w.must_step(if text == ".y = 1" { step(A) } else { later }).unwrap();
        }
        assert_eq!(w.can().unwrap().iter().filter(|s| matches!(s, Step::Late(..))).count(), 1);
        w.run_cooperative(u64::MAX).unwrap();
        // By 0 it throws while the load is still on its way.
        let mut w = two_threads("Shapes$LoadBufferingDividedByNothing", Memory::arm(runs));
        until(&mut w, A, ".x");
        w.must_step(Step::Later(A.0, A.1, A.2)).unwrap();
        while !w.describe(step(A)).contains("throw java/lang/ArithmeticException") {
            w.must_step(step(A)).unwrap();
        }
        assert!(w.can().unwrap().iter().any(|s| matches!(s, Step::Late(..))), "the load is done already");
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).trim(), "7,7");
    }
}

/// On 21 C2 puts a full barrier at the end of such a constructor, on 25 one for stores, as the interpreter has it.
#[test]
fn on_arm_what_comes_after_a_final_fields_constructor_stays_behind_it_only_in_a_jdk_21s_compiled_code() {
    shape_gives("FinalThenLoads", Runs::Compiled, &["0,1", "1,0", "1,1"]);
    let w = two_threads("Shapes$FinalThenLoads", Memory::arm(Runs::Interpreter));
    assert!(shape(w, "FinalThenLoads", &["0,0"]).contains("0,0"));
    if let Some(m) = machine_25_on(Memory::arm(Runs::Compiled), "Shapes$FinalThenLoads") {
        let w = two_threads_of(World { machines: vec![m], ..World::default() });
        assert!(shape(w, "FinalThenLoads", &["0,0"]).contains("0,0"));
    }
}

#[test]
fn on_arm_monitors_keep_what_is_in_them_in_order_and_a_jdk_25s_lets_earlier_stores_in() {
    shape_gives("StoreBufferingLocked", Runs::Compiled, &["0,1", "1,0"]);
    shape_gives("StoresIntoMonitor", Runs::Compiled, &["0,0", "0,1", "0,11"]);
    if let Some(m) = machine_25_on(Memory::arm(Runs::Compiled), "Shapes$StoresIntoMonitor") {
        let w = two_threads_of(World { machines: vec![m], ..World::default() });
        assert!(shape(w, "StoresIntoMonitor", &["0,10"]).contains("0,10"));
    }
}

/// The code that leaves a monitor by an atomic instruction which also acquires is a barrier: that of JDK 21's
/// interpreter.
#[test]
fn on_arm_a_store_can_be_seen_before_the_unlock_that_it_comes_after_unless_that_is_a_barrier() {
    shape_gives_on("arm", 21, "StoreAfterMonitor", &ALL_BY_ONE);
    shape_gives_on("arm-interpreted", 21, "StoreAfterMonitor", &["0,0", "0,1", "0,11"]);
    shape_gives_on("arm", 25, "StoreAfterMonitor", &ALL_BY_ONE);
    shape_gives_on("arm-interpreted", 25, "StoreAfterMonitor", &ALL_BY_ONE);
}

#[test]
fn on_arm_a_compare_and_swap_is_a_barrier_only_if_it_is_volatile_and_one_instruction() {
    const KEPT: [&str; 3] = ["0,0", "0,1", "0,11"];
    for runs in ["", "-interpreted"] {
        shape_gives_on(&format!("arm{runs}"), 21, "StoreAfterSwap", &KEPT);
        shape_gives_on(&format!("arm{runs}"), 21, "SwapThenLoad", &["0,1", "1,0", "1,1"]);
        shape_gives_on(&format!("arm-8.0{runs}"), 21, "StoreBeforeSwapPlain", &KEPT);
    }
    // The pair of exclusives that HotSpot makes for a volatile one lets later accesses go between them.
    shape_gives_on("arm-8.0", 21, "StoreAfterSwap", &ALL_BY_ONE);
    shape_gives_on("arm-8.0", 21, "SwapThenLoad", &ALL_FOUR);
    // The interpreter has a barrier after it.
    shape_gives_on("arm-8.0-interpreted", 21, "StoreAfterSwap", &KEPT);
    // There it has one before it as well, which counts when it fails and so stores nothing.
    shape_gives_on("arm-8.0-interpreted", 21, "StoreThenSwapFails", &["0,1", "1,0", "1,1"]);
    shape_gives_on("arm-8.0", 21, "StoreThenSwapFails", &ALL_FOUR);
    shape_gives_on("arm-8.0-interpreted", 21, "SwapThenLoad", &["0,1", "1,0", "1,1"]);
    shape_gives_on("arm", 21, "StoreAfterSwapAcquire", &ALL_BY_ONE);
    shape_gives_on("arm-interpreted", 21, "StoreAfterSwapAcquire", &KEPT);
    shape_gives_on("arm", 21, "SwapThenLoadRelease", &ALL_FOUR);
}

#[test]
fn a_weak_compare_and_swap_fails_for_no_reason_only_in_compiled_code_for_a_processor_without_atomics() {
    shape_gives_on("arm-8.0", 21, "SwapFails", &["0,0", "1,0"]);
    for memory in ["arm", "arm-interpreted", "arm-8.0-interpreted"] {
        shape_gives_on(memory, 21, "SwapFails", &["1,0"]);
    }
    shape_gives_on("arm-8.0", 21, "SwapFailsStrong", &["1,0"]);
    for memory in ["arm", "arm-8.0"] {
        shape_gives_on(memory, 21, "SwapBoth", &["0,1", "2,0"]);
    }
}

#[test]
fn on_arm_a_store_passes_a_load_that_only_other_numbers_are_made_from() {
    shape_gives_on("arm", 21, "LoadBufferingBeside", &["2,0", "2,1", "6,0", "6,1"]);
    shape_gives_on("arm", 21, "LoadBufferingMade", &["0,0", "0,1", "1,0", "1,2"]);
}

/// Upstream's JDK-8262877: the sync is before a volatile load, and nothing but an lwsync before the volatile stores. An
/// lwsync doesn't put those of two threads in one order.
#[test]
fn on_power_volatile_accesses_of_two_threads_can_have_no_common_order_and_on_arm_they_have_one() {
    shape_gives_on("power", 21, "StoresBesideLoad", &["0,1", "0,2", "1,1", "1,2"]);
    shape_gives_on("arm", 21, "StoresBesideLoad", &["0,1", "1,1", "1,2"]);
}

/// The expectations are from the instructions that HotSpot makes, worked out before the runs.
fn on_power_all(half: usize) {
    const KEPT: [&str; 3] = ["0,0", "0,1", "0,11"];
    const NOT_BOTH_0: [&str; 3] = ["0,1", "1,0", "1,1"];
    // In compiled code, and in the interpreter.
    let all: [(&str, &[&str], &[&str]); 29] = [
        ("StoreBuffering", &ALL_FOUR, &ALL_FOUR),
        ("StoreBufferingVolatile", &NOT_BOTH_0, &NOT_BOTH_0),
        // The barrier is before a volatile load: nothing keeps a plain one behind a volatile store.
        ("StoreBufferingPlainLoads", &ALL_FOUR, &ALL_FOUR),
        ("StoreBufferingLocked", &["0,1", "1,0"], &["0,1", "1,0"]),
        ("TwoStoresEach", &["1,1", "2,1", "2,2", "1,2"], &["1,1", "2,1", "2,2", "1,2"]),
        ("MessagePassing", &ALL_BY_ONE, &ALL_BY_ONE),
        ("MessagePassingVolatile", &KEPT, &KEPT),
        ("MessagePassingIndex", &["0,0", "0,11"], &["0,0", "0,11"]),
        ("MessagePassingBranch", &["0,0", "0,1", "0,2"], &["0,0", "0,1", "0,2"]),
        ("TwoLoadsOfOne", &KEPT, &KEPT),
        ("Publishes", &["0,0", "0,1", "0,2"], &["0,0", "0,1", "0,2"]),
        ("PublishesFinal", &["0,1", "0,2"], &["0,1", "0,2"]),
        // An lwsync at its end, whatever the version.
        ("FinalThenLoads", &ALL_FOUR, &ALL_FOUR),
        ("CallsLoaded", &["0,0", "0,1", "0,2"], &["0,0", "0,1", "0,2"]),
        ("LoadBuffering", &ALL_FOUR, &ALL_FOUR),
        ("LoadBufferingData", &["0,0", "1,0", "1,1"], &["0,0", "1,0", "1,1"]),
        ("LoadBufferingVolatile", &["0,0", "0,1", "1,0"], &["0,0", "0,1", "1,0"]),
        ("LoadBufferingBeside", &["2,0", "2,1", "6,0", "6,1"], &["2,0", "2,1", "6,0", "6,1"]),
        ("LoadBufferingMade", &["0,0", "0,1", "1,0", "1,2"], &["0,0", "0,1", "1,0", "1,2"]),
        ("StoresIntoMonitor", &KEPT, &KEPT),
        // Leaving a monitor begins with an lwsync.
        ("StoreAfterMonitor", &KEPT, &KEPT),
        // Behind a compiled one is only an isync, which doesn't order what reaches the others.
        ("StoreAfterSwap", &ALL_BY_ONE, &KEPT),
        ("StoreAfterSwapAcquire", &ALL_BY_ONE, &KEPT),
        ("StoreBeforeSwapPlain", &ALL_BY_ONE, &KEPT),
        ("SwapThenLoad", &ALL_FOUR, &NOT_BOTH_0),
        ("SwapThenLoadRelease", &ALL_FOUR, &NOT_BOTH_0),
        ("SwapFails", &["0,0", "1,0"], &["1,0"]),
        ("SwapFailsStrong", &["1,0"], &["1,0"]),
        ("SwapBoth", &["0,1", "2,0"], &["0,1", "2,0"]),
    ];
    for (name, compiled, interpreted) in all.into_iter().skip(half).step_by(2) {
        shape_gives_on("power", 21, name, compiled);
        if interpreted != compiled {
            shape_gives_on("power-interpreted", 21, name, interpreted);
        }
    }
}

#[test]
fn on_power_each_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_power_all(0);
}

#[test]
fn on_power_each_other_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_power_all(1);
}

/// RISC-V keeps in order what 64-bit ARM does, but HotSpot has fences there where it has loads that acquire and stores
/// that release on ARM. The expectations are from the port's instructions and from RVWMO, worked out by hand.
fn on_riscv_all(half: usize) {
    const KEPT: [&str; 3] = ["0,0", "0,1", "0,11"];
    const NOT_BOTH_0: [&str; 3] = ["0,1", "1,0", "1,1"];
    // In compiled code, and in the interpreter.
    let all: [(&str, &[&str], &[&str]); 25] = [
        ("StoreBuffering", &ALL_FOUR, &ALL_FOUR),
        ("StoreBufferingVolatile", &NOT_BOTH_0, &NOT_BOTH_0),
        // A fence is behind the volatile store: on ARM a plain load passes that.
        ("StoreBufferingPlainLoads", &NOT_BOTH_0, &NOT_BOTH_0),
        ("StoreBufferingLocked", &["0,1", "1,0"], &["0,1", "1,0"]),
        ("TwoStoresEach", &["1,1", "2,1", "2,2", "1,2"], &["1,1", "2,1", "2,2", "1,2"]),
        ("StoresBesideLoad", &["0,1", "1,1", "1,2"], &["0,1", "1,1", "1,2"]),
        ("MessagePassing", &ALL_BY_ONE, &ALL_BY_ONE),
        ("MessagePassingVolatile", &KEPT, &KEPT),
        ("MessagePassingIndex", &["0,0", "0,11"], &["0,0", "0,11"]),
        ("TwoLoadsOfOne", &KEPT, &KEPT),
        ("PublishesFinal", &["0,1", "0,2"], &["0,1", "0,2"]),
        // C2's fence at its end is one before stores only: on ARM it is a full one.
        ("FinalThenLoads", &ALL_FOUR, &ALL_FOUR),
        ("LoadBuffering", &ALL_FOUR, &ALL_FOUR),
        ("LoadBufferingData", &["0,0", "1,0", "1,1"], &["0,0", "1,0", "1,1"]),
        ("LoadBufferingVolatile", &["0,0", "0,1", "1,0"], &["0,0", "0,1", "1,0"]),
        ("StoreAfterReturn", &ALL_BY_ONE, &KEPT),
        ("StoresIntoMonitor", &KEPT, &KEPT),
        // A store-conditional lets the monitor go, and later stores wait to know what came of it: on ARM they pass it.
        ("StoreAfterMonitor", &KEPT, &KEPT),
        // A weak one that fails stores nothing, and then the store behind it is all there is to see.
        ("StoreAfterSwapAcquire", &ALL_BY_ONE, &KEPT),
        ("StoreBeforeSwapPlain", &KEPT, &KEPT),
        ("StoreAfterSwap", &KEPT, &KEPT),
        ("SwapThenLoadRelease", &ALL_FOUR, &NOT_BOTH_0),
        ("SwapFails", &["0,0", "1,0"], &["1,0"]),
        ("SwapFailsStrong", &["1,0"], &["1,0"]),
        ("SwapBoth", &["0,1", "2,0"], &["0,1", "2,0"]),
    ];
    for (name, compiled, interpreted) in all.into_iter().skip(half).step_by(2) {
        shape_gives_on("riscv", 21, name, compiled);
        shape_gives_on("riscv-interpreted", 21, name, interpreted);
    }
}

#[test]
fn on_riscv_each_pair_of_threads_gives_what_hotspots_fences_leave_open() {
    on_riscv_all(0);
}

#[test]
fn on_riscv_each_other_pair_of_threads_gives_what_hotspots_fences_leave_open() {
    on_riscv_all(1);
}

/// HotSpot 17 has the instructions of 21: those of OpenJDK's port of 17 on RISC-V.
#[test]
fn on_a_jdk_17_two_threads_give_what_they_give_on_21() {
    const KEPT: &[&str] = &["0,0", "0,1", "0,11"];
    const NOT_BOTH_0: &[&str] = &["0,1", "1,0", "1,1"];
    let on_riscv: [(&str, &[&str], &[&str]); 7] = [
        ("StoreBufferingVolatile", NOT_BOTH_0, NOT_BOTH_0),
        ("StoreBufferingPlainLoads", NOT_BOTH_0, NOT_BOTH_0),
        ("MessagePassingVolatile", KEPT, KEPT),
        ("FinalThenLoads", &ALL_FOUR, &ALL_FOUR),
        ("StoreAfterMonitor", KEPT, KEPT),
        ("StoreAfterSwap", KEPT, KEPT),
        ("SwapFails", &["0,0", "1,0"], &["1,0"]),
    ];
    for (name, compiled, interpreted) in on_riscv {
        shape_gives_on("riscv", 17, name, compiled);
        shape_gives_on("riscv-interpreted", 17, name, interpreted);
    }
    // There a plain load passes a volatile store, and a constructor of 17 ends with a full barrier.
    shape_gives_on("arm", 17, "StoreBufferingPlainLoads", &ALL_FOUR);
    shape_gives_on("arm", 17, "FinalThenLoads", NOT_BOTH_0);
}

/// JDK-8379260: C2's full fence there orders stores before loads, and nothing else. Only if asked for.
#[test]
fn on_riscv_a_full_fence_keeps_two_stores_and_two_loads_in_order_unless_the_quirk_is_on() {
    let name = "MessagePassingFences";
    let on = |memory| two_threads(&format!("Shapes${name}"), Memory::named(memory).unwrap());
    let kept: BTreeSet<_> = ["0,0", "0,1", "0,11"].map(String::from).into();
    assert_eq!(shape(on("riscv"), name, &[]), kept);
    for (memory, expected) in [("riscv", ALL_BY_ONE.map(String::from).into()), ("riscv-interpreted", kept)] {
        let mut w = on(memory);
        w.machines[0].set_quirk("riscv-full-fence", true).unwrap();
        assert_eq!(shape(w, name, &[]), expected, "{memory}");
    }
    let said = on("arm").machines[0].set_quirk("riscv-full-fence", true).unwrap_err();
    assert_eq!(said, "riscv-full-fence needs riscv memory");
}

/// JDK 25 enters a monitor without releasing: a store before it can be seen after one in it.
#[test]
fn on_riscv_a_jdk_25s_monitor_lets_an_earlier_store_in_and_no_later_one_out() {
    shape_gives_on("riscv", 25, "StoresIntoMonitor", &ALL_BY_ONE);
    shape_gives_on("riscv", 25, "StoreAfterMonitor", &["0,0", "0,1", "0,11"]);
}

/// HotSpot's port for 32 bits has a full barrier behind each volatile load and both before and behind each volatile store:
/// two threads can do the same on either processor.
fn on_32_bit_arm(memory: &str, half: usize) {
    const KEPT: [&str; 3] = ["0,0", "0,1", "0,11"];
    const NOT_BOTH_0: [&str; 3] = ["0,1", "1,0", "1,1"];
    // In compiled code, and in the interpreter.
    let all: [(&str, &[&str], &[&str]); 20] = [
        ("StoreBuffering", &ALL_FOUR, &ALL_FOUR),
        ("StoreBufferingVolatile", &NOT_BOTH_0, &NOT_BOTH_0),
        ("StoreBufferingPlainLoads", &NOT_BOTH_0, &NOT_BOTH_0),
        ("StoreBufferingLocked", &["0,1", "1,0"], &["0,1", "1,0"]),
        ("MessagePassing", &ALL_BY_ONE, &ALL_BY_ONE),
        ("MessagePassingVolatile", &KEPT, &KEPT),
        ("MessagePassingIndex", &["0,0", "0,11"], &["0,0", "0,11"]),
        ("PublishesFinal", &["0,1", "0,2"], &["0,1", "0,2"]),
        // Of a constructor's end only C2's, before 25, holds loads.
        ("FinalThenLoads", &NOT_BOTH_0, &ALL_FOUR),
        ("LoadBufferingVolatile", &["0,0", "0,1", "1,0"], &["0,0", "0,1", "1,0"]),
        ("StoresBesideLoad", &["0,1", "1,1", "1,2"], &["0,1", "1,1", "1,2"]),
        ("StoresIntoMonitor", &KEPT, &KEPT),
        ("StoreAfterMonitor", &KEPT, &KEPT),
        ("StoreAfterSwap", &KEPT, &KEPT),
        // Weak ones are strong there, and of any mode as volatile.
        ("StoreAfterSwapAcquire", &KEPT, &KEPT),
        ("StoreBeforeSwapPlain", &KEPT, &KEPT),
        ("SwapThenLoad", &NOT_BOTH_0, &NOT_BOTH_0),
        ("SwapThenLoadRelease", &NOT_BOTH_0, &NOT_BOTH_0),
        ("SwapFails", &["1,0"], &["1,0"]),
        ("SwapFailsStrong", &["1,0"], &["1,0"]),
    ];
    for (name, compiled, interpreted) in all.into_iter().skip(half).step_by(2) {
        for (how, expected) in [("", compiled), ("-interpreted", interpreted)] {
            let memory = Memory::named(&format!("{memory}{how}")).unwrap();
            let mut w = from_the_start(CLASSES, &format!("Shapes${name}"), memory);
            w.machines[0].set_32_bits().unwrap();
            let expected: BTreeSet<_> = expected.iter().map(|s| s.to_string()).collect();
            assert_eq!(shape(two_threads_of(start(w)), name, &[]), expected, "{name}{how}");
        }
    }
}

#[test]
fn on_an_armv7_each_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_32_bit_arm("armv7", 0);
}

#[test]
fn on_an_armv7_each_other_pair_of_threads_gives_what_hotspots_barriers_leave_open() {
    on_32_bit_arm("armv7", 1);
}

#[test]
fn on_an_armv8_that_runs_code_of_32_bits_each_pair_of_threads_gives_the_same() {
    on_32_bit_arm("arm", 0);
    on_32_bit_arm("arm", 1);
}

/// JDK-8333957: at the end of a constructor the interpreter of 25 has no barrier in the port for 32-bit ARM. C2 has one of
/// stores.
#[test]
fn on_an_armv7_a_final_field_can_be_seen_without_its_value_in_the_interpreter_of_a_jdk_25() {
    shape_gives_on("armv7-interpreted", 25, "PublishesFinal", &["0,0", "0,1", "0,2"]);
    shape_gives_on("armv7", 25, "PublishesFinal", &["0,1", "0,2"]);
}

/// On 25 nothing is before the taking of a monitor.
#[test]
fn on_power_a_jdk_25s_monitors_let_earlier_stores_in() {
    shape_gives_on("power", 25, "StoresIntoMonitor", &ALL_BY_ONE);
}

/// The toy's registers are known when their loads are done too: both threads store what they load, or something else.
#[test]
fn on_arm_the_toys_threads_see_each_others_stores_early_only_if_those_need_no_load() {
    for (stores, seen) in [("1", true), ("r1", false)] {
        let program = format!("spawn r0 other\nload r1 x1\nstore x2 {stores}\nexit\nother:\nload r1 x2\nstore x1 1\n");
        let mut w = World::default();
        w.add(toy_machine("t", Memory::named("arm").unwrap(), &program));
        assert!(w.run_until(MAIN, "load x1").unwrap());
        assert!(w.run_until(A, "load x2").unwrap());
        w.must_step(Step::Later(0, 0, 0)).unwrap();
        let goes_on = w.step(step(MAIN)).unwrap();
        assert_eq!(goes_on, seen);
        if goes_on {
            w.must_step(step(A)).unwrap();
            w.must_step(step(A)).unwrap();
            w.must_step(Step::Late(0, 0, 0, 0, 0)).unwrap();
            let all = w.look("threads", 0).unwrap();
            assert_eq!(all.matches(", 1, 0, 0, 0, 0, 0, 0]").count(), 2, "{all}");
        }
    }
}

/// From which second on the wall clock is read is a number that `Instant.now()` loads: the clock waits for it.
#[test]
fn on_arm_the_wall_clock_is_read_from_a_second_that_was_loaded_late() {
    let mut w = java("Instants", Memory::named("arm").unwrap());
    until(&mut w, MAIN, "spawn");
    w.must_step(step(MAIN)).unwrap();
    // The first time everything is set up.
    until(&mut w, MAIN, "Clock.offset");
    until(&mut w, MAIN, "clock(");
    until(&mut w, MAIN, "Clock.offset");
    w.must_step(Step::Later(0, 0, 0)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "0\n");
}

/// Whether both threads of this program of `Shapes` can load before the store of either has left its buffer, and it then
/// prints 0,0. `later`: they go on from leaving a monitor where that can be done later.
fn both_load_before_their_stores(mut w: World, later: bool) -> bool {
    for (t, field) in [(A, ".y"), (B, ".x")] {
        until(&mut w, t, " Shapes$");
        loop {
            let stands = w.describe(step(t));
            if stands.contains(" load ") && stands.ends_with(field) {
                break;
            }
            let put_off = Step::Later(t.0, t.1, t.2);
            let leaves_later = later && stands.contains(" unlock ") && w.can().unwrap().contains(&put_off);
            if !w.step(if leaves_later { put_off } else { step(t) }).unwrap() {
                return false;
            }
        }
        assert!(!w.machines[0].processes[0].memory.at_rest(t.2), "its store has left the buffer");
        w.must_step(step(t)).unwrap();
    }
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).trim() == "0,0"
}

fn on_openj9(main: &str) -> World {
    openj9_on("x86", main)
}

/// Two threads of a machine whose JVM is OpenJ9, on the memory of this name.
fn openj9_on(memory: &str, main: &str) -> World {
    two_threads_of(started_on_openj9(memory, main))
}

fn started_on_openj9(memory: &str, main: &str) -> World {
    let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join(CLASSES);
    let jdk = determino::jvm::image::Image::of_this_computer().unwrap();
    let mut m =
        determino::drive::java_machine_on(jdk, "m0", Memory::named(memory).unwrap(), &classes, None, main).unwrap();
    m.set_jvm("openj9").unwrap();
    World { machines: vec![determino::drive::started(m).unwrap()], ..World::default() }
}

/// OpenJ9 has a full barrier behind each volatile store, in compiled code as in the interpreter: no later load passes
/// it, a plain one neither. HotSpot's compiled store is one that releases, and a plain load passes that.
#[test]
fn on_arm_openj9s_volatile_store_keeps_every_later_load_behind_it() {
    let expected: BTreeSet<_> = ["0,1", "1,0", "1,1"].map(String::from).into();
    for memory in ["arm", "arm-interpreted"] {
        for name in ["StoreBufferingVolatile", "StoreBufferingPlainLoads"] {
            let w = openj9_on(memory, &format!("Shapes${name}"));
            assert_eq!(shape(w, name, &[]), expected, "{name} on {memory}");
        }
    }
    shape_gives("StoreBufferingPlainLoads", Runs::Compiled, &ALL_FOUR);
}

/// `LoadBufferingVolatile`, where the second thread goes on without its load of the plain field and stores to the
/// volatile one; then the first loads that and stores to the plain field, and the load that was left open takes it.
/// What that prints, if the volatile store can go out before the load is done.
fn volatile_store_goes_out_before_an_earlier_plain_load(mut w: World) -> Option<String> {
    until(&mut w, B, " Shapes$");
    assert!(w.describe(step(B)).ends_with(".y"), "{}", w.describe(step(B)));
    w.must_step(Step::Later(B.0, B.1, B.2)).unwrap();
    assert!(w.run_until(B, ".v = 1 Volatile").unwrap());
    if !w.step(step(B)).unwrap() {
        return None;
    }
    for field in [".v Volatile", ".y = 1"] {
        until(&mut w, A, " Shapes$");
        assert!(w.describe(step(A)).ends_with(field), "{}", w.describe(step(A)));
        w.must_step(step(A)).unwrap();
    }
    // The newest that is there.
    w.must_step(Step::Late(B.0, B.1, B.2, 0, 0)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    Some(w.console(0).trim().into())
}

/// OpenJ9's volatile store is a plain one between barriers, and the one before it is of stores alone: nothing keeps an
/// earlier plain load before the store. So each thread can see the store that the other made after its load. Java's
/// rules don't allow that, and HotSpot's store that releases doesn't either.
#[test]
fn on_arm_openj9s_volatile_store_can_be_seen_before_an_earlier_plain_load_is_done() {
    let name = "Shapes$LoadBufferingVolatile";
    for memory in ["arm", "arm-interpreted"] {
        let printed = volatile_store_goes_out_before_an_earlier_plain_load(openj9_on(memory, name));
        assert_eq!(printed.as_deref(), Some("1,1"), "{memory}");
        let hotspots = two_threads(name, Memory::named(memory).unwrap());
        assert_eq!(volatile_store_goes_out_before_an_earlier_plain_load(hotspots), None, "{memory}");
    }
}

/// No JVM has a locked instruction on x86 where a thread lets go of a monitor that it still holds after: its stores can
/// wait on. Where it lets go for good, HotSpot's code has one.
#[test]
fn on_x86_a_store_still_waits_after_its_thread_let_go_of_a_monitor_that_it_holds_again() {
    let x86 = || Memory::named("x86").unwrap();
    assert!(both_load_before_their_stores(two_threads("Shapes$StoreBufferingHeldAgain", x86()), false));
    assert!(!both_load_before_their_stores(two_threads("Shapes$StoreBufferingAfterMonitors", x86()), true));
}

/// HotSpot of JDK 21 enters a monitor that the thread has already by a locked instruction that fails, so its stores have
/// reached memory then; JDK 25 looks at the thread's own list of what it holds, and they can still wait.
#[test]
fn on_x86_only_a_jdk_25_enters_a_monitor_again_with_its_stores_still_waiting() {
    let (x86, main) = (|| Memory::named("x86").unwrap(), "Shapes$StoreBufferingEntersAgain");
    assert!(!both_load_before_their_stores(two_threads(main, x86()), false));
    if let Some(m) = machine_25_on(x86(), main) {
        let w = two_threads_of(World { machines: vec![m], ..World::default() });
        assert!(both_load_before_their_stores(w, false));
    }
}

/// `a` and `b` of this class are compiled, from the second time that they run.
fn with_both_compiled(mut w: World, name: &str) -> World {
    for method in ["a", "b"] {
        let m = w.jvm(0, 0).unwrap().method_named(&format!("{name}.{method}()I")).unwrap();
        let all = w.compile_variants((0, 0), m, 0, |_| false, 9).unwrap();
        w.must_step(Step::Compile(0, 0, m, 0, all[0])).unwrap();
    }
    w
}

/// OpenJ9's compiled code for x86 enters a monitor that the thread has already, and leaves it, by plain loads and stores.
/// Its interpreter tries a compare-and-swap first. Seen with Semeru 21 and 25: both loads give 0.
#[test]
fn on_x86_openj9s_compiled_code_enters_a_monitor_again_with_its_stores_still_waiting() {
    let name = "Shapes$StoreBufferingEntersAgain";
    assert!(!both_load_before_their_stores(on_openj9(name), false));
    assert!(both_load_before_their_stores(with_both_compiled(on_openj9(name), name), false));
}

/// The compare-and-swap that OpenJ9's interpreter tries first is a full barrier on POWER too, though it fails.
#[test]
fn on_power_openj9s_interpreter_has_a_barrier_where_a_thread_enters_a_monitor_again() {
    let name = "StoreBufferingEntersAgain";
    for (memory, is_barrier) in [("power-interpreted", true), ("power", false)] {
        let mut w = openj9_on(memory, &format!("Shapes${name}"));
        until(&mut w, A, ".x = 1");
        w.must_step(Step::Older(A.0, A.1, A.2, 1)).unwrap();
        until(&mut w, A, ".y");
        assert_eq!(w.machines[0].processes[0].memory.at_rest(A.2), is_barrier, "{memory}: all have its store");
    }
}

/// OpenJ9's compiler makes one region of two if the monitor is that of synchronized methods which it takes in. The second
/// has no locked instruction then, and the store from the first can still wait when the thread loads. Seen with Semeru 21 on
/// x86-64, methods held at hot: 0,0 for each that is joined here, and for none of the others.
#[test]
fn openj9_joins_the_regions_of_synchronized_methods_on_x86() {
    let joined = ["Methods", "OverBranch", "InAnArm", "FromAnArm", "OverFence", "Known"];
    let apart = ["OverVolatile", "Blocks", "MethodAndBlock", "KnownOverBranch", "Classes"];
    for (class, is_joined) in joined.map(|c| (c, true)).into_iter().chain(apart.map(|c| (c, false))) {
        let name = format!("Shapes$Joined{class}");
        let mut w = on_openj9(&name);
        for method in ["a", "b"] {
            let m = w.jvm(0, 0).unwrap().method_named(&format!("{name}.{method}(LShapes$Joined$Guard;)I")).unwrap();
            // The first way of each choice: all is taken in, and joined where it can be.
            w.must_step(Step::Compile(0, 0, m, 0, 0)).unwrap();
        }
        assert_eq!(both_load_before_their_stores(w, false), is_joined, "{class}");
    }
}

/// OpenJ9 on x86 keeps the monitor of a `StringBuffer` and of a `Random` for the first thread that takes it. Compiled
/// code then enters and leaves it with no locked instruction. Seen with Semeru 21 and 25, and with no other class.
#[test]
fn on_x86_openj9_keeps_the_monitor_of_a_buffer_or_a_random_for_its_thread_with_no_barrier() {
    for (class, is_kept) in [("BesideBuffer", true), ("BesideRandom", true), ("BesideObject", false)] {
        let name = format!("Shapes${class}");
        let compiled = with_both_compiled(on_openj9(&name), "Shapes$BesideMonitor");
        assert_eq!(both_load_before_their_stores(compiled, false), is_kept, "{class}");
        assert!(!both_load_before_their_stores(on_openj9(&name), false), "{class}, interpreted");
        let x86 = Memory::named("x86").unwrap();
        let hotspots = with_both_compiled(two_threads(&name, x86), "Shapes$BesideMonitor");
        assert!(!both_load_before_their_stores(hotspots, false), "{class}, HotSpot");
    }
}

/// On POWER OpenJ9 keeps any object's monitor for a thread that comes back to it twice. Leaving it then has no barrier, and
/// a store behind it can be seen before one that was made in it. An array's is never kept.
#[test]
fn on_power_openj9_keeps_a_monitor_for_a_thread_that_comes_back_to_it() {
    let (object, array) = ("StoreAfterObjectsMonitor", "StoreAfterArraysMonitor");
    let on = |name: &str, memory: &str| openj9_on(memory, &format!("Shapes${name}"));
    assert_eq!(shape(on(object, "power"), object, &[]), ALL_BY_ONE.map(String::from).into());
    assert!(shape(on(object, "power-interpreted"), object, &["0,10"]).contains("0,10"));
    for memory in ["power", "power-interpreted"] {
        let results = shape(on(array, memory), array, &[]);
        assert_eq!(results, ["0,0", "0,1", "0,11"].map(String::from).into(), "{memory}");
    }
}

/// Another thread that wants it has the first one halted: whichever comes first, the second sees all that it did.
#[test]
fn openj9_takes_a_monitor_that_is_kept_for_a_thread_away_with_all_that_it_did() {
    let results = shape(openj9_on("power", "Shapes$OwnBufferShared"), "OwnBufferShared", &[]);
    assert_eq!(results, ["0,1", "1,0"].map(String::from).into());
    let kept = |w: &World| w.look("locks", 0).unwrap().contains("reserved for thread 1");
    let stands = |w: &World| w.describe(step(B));
    for (memory, name) in
        [("power", "OwnMonitorShared"), ("power-interpreted", "OwnMonitorShared"), ("x86", "OwnBufferShared")]
    {
        for held in [false, true] {
            let mut w = openj9_on(memory, &format!("Shapes${name}"));
            // The first thread's store is still on its way to the second. `held`: the first still has the monitor.
            until(&mut w, A, ".x = 1");
            let to_itself = Step::Older(A.0, A.1, A.2, 1);
            w.must_step(if memory == "x86" { step(A) } else { to_itself }).unwrap();
            until(&mut w, A, if held { ".y" } else { ".r = " });
            assert!(kept(&w), "{memory}: {}", w.look("locks", 0).unwrap());
            until(&mut w, B, " try lock ");
            assert!(!w.can().unwrap().contains(&step(B)), "{memory}: the first isn't halted yet");
            while !w.can().unwrap().contains(&step(B)) {
                let next = w.can().unwrap().into_iter().find(|s| *s != step(A)).unwrap();
                w.must_step(next).unwrap();
            }
            w.must_step(step(B)).unwrap();
            assert!(!kept(&w), "{memory}");
            assert_eq!(!w.run_until(B, ".y = 1").unwrap(), held, "{memory}: {}", stands(&w));
            if held {
                until(&mut w, A, ".r = ");
                until(&mut w, B, ".y = 1");
            }
            until(&mut w, B, " load ");
            assert!(stands(&w).ends_with(".x"), "{}", stands(&w));
            assert_eq!(older(&w, B), 0, "{memory}: it sees nothing older than the first's store");
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0).trim(), "0,1", "{memory}");
        }
    }
}

/// When ten objects of a class are kept for a thread and none was taken away, its next ones begin so.
#[test]
fn on_power_openj9_keeps_later_objects_of_a_class_from_the_first_time_on() {
    for (memory, kept) in [("power", 11), ("x86", 0)] {
        let mut w = started_on_openj9(memory, "Shapes$ManyOwnMonitors");
        let points = vec![(vec![], Point::Method("java.io.PrintStream.println".into()))];
        w.run(&Run { points, ..Run::default() }).unwrap();
        let locks = w.look("locks", 0).unwrap();
        let own = locks.lines().filter(|l| l.contains("ManyOwnMonitors") && l.contains("reserved for thread 0"));
        assert_eq!(own.count(), kept, "{memory}: {locks}");
    }
}

/// C2's code of JDK 21 leaves a monitor that a thread waits on, and that nobody stands in line for, by a store with
/// nothing behind it: the thread goes on with its stores still waiting. The interpreter leaves it in the JVM.
#[test]
fn on_x86_c2_of_jdk_21_leaves_a_monitor_that_a_thread_waits_on_by_a_store() {
    let name = "Shapes$StoreBufferingAfterWaitedOn";
    for compiled in [false, true] {
        let mut w = two_threads(name, Memory::named("x86").unwrap());
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
        // The third thread comes to wait, and what it stored on the way reaches memory.
        let (third, drains) = ((0, 0, 3), Step::Drain(0, 0, 3));
        loop {
            let can = w.can().unwrap();
            let next = if can.contains(&drains) { drains } else { step(third) };
            if !can.contains(&next) {
                break;
            }
            w.must_step(next).unwrap();
        }
        if compiled {
            let m = w.jvm(0, 0).unwrap().method_named(&format!("{name}.a()I")).unwrap();
            let all = w.compile_variants((0, 0), m, 0, |_| false, 9).unwrap();
            w.must_step(Step::Compile(0, 0, m, 0, all[0])).unwrap();
        }
        assert_eq!(both_load_before_their_stores(w, true), compiled, "compiled: {compiled}");
    }
}

/// The same for a monitor that two threads met at before: HotSpot may still have it inflated when one of them takes it
/// again with nobody near.
#[test]
fn on_x86_c2_of_jdk_21_may_leave_a_monitor_by_a_store_once_threads_have_met_at_it() {
    let name = "Shapes$StoreBufferingAfterContended";
    // The thread goes on to where its next step has this text, by `later` where it can leave a monitor so.
    fn goes_to(w: &mut World, t: Who, text: &str) -> bool {
        loop {
            let (stands, can) = (w.describe(step(t)), w.can().unwrap());
            if stands.contains(text) {
                return true;
            }
            let next = [Step::Later(t.0, t.1, t.2), step(t), Step::Drain(t.0, t.1, t.2)];
            let Some(next) = next.into_iter().find(|s| can.contains(s)) else { return false };
            w.must_step(next).unwrap();
        }
    }
    for compiled in [false, true] {
        let mut w = two_threads(name, Memory::named("x86").unwrap());
        if compiled {
            let m = w.jvm(0, 0).unwrap().method_named(&format!("{name}.a()I")).unwrap();
            let all = w.compile_variants((0, 0), m, 0, |_| false, 9).unwrap();
            w.must_step(Step::Compile(0, 0, m, 0, all[0])).unwrap();
        }
        // The first is in the monitor, the second comes to stand before it, and gets it when the first has left.
        assert!(goes_to(&mut w, A, ".x = 2"));
        assert!(!goes_to(&mut w, B, ".y = 1"));
        assert!(goes_to(&mut w, A, " try lock "));
        assert!(goes_to(&mut w, B, ".y = 1"));
        // The first again, with nobody near: its store still waits at its load only if it left by a store.
        assert!(goes_to(&mut w, A, " load Shapes$StoreBufferingAfterContended"));
        assert_eq!(!w.machines[0].processes[0].memory.at_rest(A.2), compiled, "compiled: {compiled}");
    }
}

/// With AVX-512 HotSpot of JDK 25 copies 2.5 MB and more by stores that don't wait in the thread's buffer. Another thread
/// can see such an element and after it not yet what the copying thread stored before the copy. The processor here has
/// no AVX-512 to choose, so the machine does that only if the quirk is asked for.
#[test]
fn on_x86_a_large_copys_stores_pass_the_threads_earlier_ones_if_asked() {
    let (x86, main) = (|| Memory::named("x86").unwrap(), "Shapes$StoreBeforeLargeCopy");
    let mut old = java(main, x86());
    assert!(old.machines[0].set_quirk("large-copy-streams", true).is_err());
    for asked in [false, true] {
        let Some(mut m) = machine_25_on(x86(), main) else { return };
        if asked {
            m.set_quirk("large-copy-streams", true).unwrap();
        }
        let mut w = World { machines: vec![m], ..World::default() };
        // Such a copy is one by vector instructions.
        w.must_step("intrinsic 0/0/java.lang.System.arraycopy/vector".parse().unwrap()).unwrap();
        let mut w = two_threads_of(w);
        until(&mut w, A, "[16] = 7");
        let past = Step::Older(A.0, A.1, A.2, 1);
        assert_eq!(w.can().unwrap().contains(&past), asked, "asked: {asked}");
        if asked {
            w.must_step(past).unwrap();
            until(&mut w, B, ".s = 70");
        }
    }
}

/// stores still waiting, and nobody else has the monitor before they have all reached memory.
#[test]
fn on_x86_openj9_leaves_a_monitor_by_a_store_that_waits_behind_the_threads_others() {
    assert!(both_load_before_their_stores(on_openj9("Shapes$StoreBufferingAfterMonitors"), true));
    assert!(!both_load_before_their_stores(on_openj9("Shapes$StoreBufferingAfterMonitors"), false));
    // The monitor is the other thread's only when the store before it has reached memory.
    let mut w = on_openj9("Shapes$StoreBufferingLocked");
    until(&mut w, A, " unlock ");
    w.must_step(Step::Later(0, 0, A.2)).unwrap();
    until(&mut w, B, " Shapes$");
    let memory = w.look("memory", 0).unwrap();
    assert!(memory.contains("release"), "{memory}");
    assert!(!w.run_until(B, " load ").unwrap(), "{}", w.describe(step(B)));
    assert!(w.describe(step(B)).contains("lock"), "{}", w.describe(step(B)));
    w.must_step(Step::Drain(0, 0, A.2)).unwrap();
    assert!(w.describe(Step::Drain(0, 0, A.2)).contains("release"), "{}", w.describe(Step::Drain(0, 0, A.2)));
    w.must_step(Step::Drain(0, 0, A.2)).unwrap();
    assert!(w.run_until(B, " load ").unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0).trim(), "0,1");
}

/// `SwapFailsThenLoad`, where the first thread has stored to both fields and the second's compare-and-swap finds the
/// 1, so that it stores nothing: what the program prints if the load after that takes what was there before the first
/// thread's stores. None if it can't.
fn load_after_a_swap_that_fails_takes_what_was_there_before(mut w: World) -> Option<String> {
    w.run_thread(A).unwrap();
    until(&mut w, B, " swap ");
    w.must_step(step(B)).unwrap();
    until(&mut w, B, " Shapes$");
    assert!(w.describe(step(B)).ends_with(".y"), "{}", w.describe(step(B)));
    if older(&w, B) == 0 {
        return None;
    }
    w.must_step(Step::Older(B.0, B.1, B.2, 1)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    Some(w.console(0).trim().into())
}

/// For a processor without atomic instructions OpenJ9's compiled code has a pair of exclusives whose load is a plain
/// one, and it leaves the loop before the store and the barrier behind it when it finds another value than it wants.
/// So a compare-and-swap that fails orders nothing: it sees the first thread's second store, and the load after it
/// doesn't see the first. Java's rules have a failed one as a volatile load, and so have `casal`, the interpreter's
/// barriers around the pair, and HotSpot's pair, whose load acquires.
#[test]
fn on_arm_without_atomics_openj9s_compare_and_swap_that_fails_keeps_no_later_load_behind_it() {
    let name = "Shapes$SwapFailsThenLoad";
    let printed = load_after_a_swap_that_fails_takes_what_was_there_before(openj9_on("arm-8.0", name));
    assert_eq!(printed.as_deref(), Some("0,0"));
    for memory in ["arm", "arm-interpreted", "arm-8.0-interpreted"] {
        let printed = load_after_a_swap_that_fails_takes_what_was_there_before(openj9_on(memory, name));
        assert_eq!(printed, None, "{memory}");
    }
    let hotspots = two_threads(name, Memory::named("arm-8.0").unwrap());
    assert_eq!(load_after_a_swap_that_fails_takes_what_was_there_before(hotspots), None);
}

/// OpenJ9's interpreter leaves a monitor by a plain store behind a barrier of stores. Put off, that lets the thread's
/// next load go first; and the thread's earlier stores are out before the monitor is another's.
#[test]
fn on_arm_openj9s_interpreter_leaves_a_monitor_by_a_store_that_waits_for_the_threads_earlier_stores() {
    let mut w = openj9_on("arm-interpreted", "Shapes$StoreBufferingBesideMonitor");
    let later = Step::Later(A.0, A.1, A.2);
    until(&mut w, A, ".x = 1");
    w.must_step(later).unwrap();
    until(&mut w, A, " unlock ");
    w.must_step(later).unwrap();
    let memory = w.look("memory", 0).unwrap();
    let put_off: Vec<_> = memory.lines().filter_map(|l| l.strip_prefix("thread 1 deferred: ")).collect();
    assert!(
        matches!(put_off[..], [store, "stores before stores", unlock]
            if store.ends_with(".x = 1") && unlock.starts_with("unlock ") && unlock.ends_with(" with plain store")),
        "{put_off:?}"
    );
    // Its load doesn't wait for the monitor to be let go.
    assert!(w.run_until(A, ".y").unwrap());
    w.must_step(step(A)).unwrap();
    until(&mut w, B, ".y = 1");
    w.must_step(step(B)).unwrap();
    // The other can't have the monitor, and letting it go waits behind the barrier, which waits for the store.
    assert!(!w.run_until(B, ".x").unwrap());
    assert!(w.describe(step(B)).contains("lock"), "{}", w.describe(step(B)));
    let late: Vec<_> = w.can().unwrap().into_iter().filter(|s| matches!(s, Step::Late(..))).collect();
    assert_eq!(late, [Step::Late(A.0, A.1, A.2, 0, 0)]);
    w.must_step(late[0]).unwrap();
    assert!(!w.can().unwrap().contains(&step(B)));
    w.must_step(late[0]).unwrap();
    assert!(w.run_until(B, ".x").unwrap());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0).trim(), "0,1");
}

/// `MessagePassingVolatile`, where the first thread has stored to the plain field and then to the volatile one, and
/// the second has loaded the volatile one: what the program prints if its load of the plain field then takes what was
/// there before. None if it can't.
fn load_after_a_volatile_load_takes_what_was_there_before(mut w: World) -> Option<String> {
    w.run_thread(A).unwrap();
    for field in [".v Volatile", ".x"] {
        until(&mut w, B, " Shapes$");
        assert!(w.describe(step(B)).ends_with(field), "{}", w.describe(step(B)));
        if field == ".x" {
            if older(&w, B) == 0 {
                return None;
            }
            w.must_step(Step::Older(B.0, B.1, B.2, 1)).unwrap();
        } else {
            w.must_step(step(B)).unwrap();
        }
    }
    w.run_cooperative(u64::MAX).unwrap();
    Some(w.console(0).trim().into())
}

/// On POWER OpenJ9 has an `isync` behind a volatile load with no branch between, and by the processor's model that
/// orders nothing: a thread sees the volatile store and then not the plain one before it. Java's rules don't allow
/// that, and HotSpot's load doesn't either, which has a branch before its `isync`. Whether a real POWER processor can
/// do it isn't known: its manual reads as if not.
#[test]
fn on_power_openj9s_volatile_load_keeps_no_later_load_behind_it() {
    let name = "Shapes$MessagePassingVolatile";
    for memory in ["power", "power-interpreted"] {
        let printed = load_after_a_volatile_load_takes_what_was_there_before(openj9_on(memory, name));
        assert_eq!(printed.as_deref(), Some("0,10"), "{memory}");
        let hotspots = two_threads(name, Memory::named(memory).unwrap());
        assert_eq!(load_after_a_volatile_load_takes_what_was_there_before(hotspots), None, "{memory}");
    }
}

/// OpenJ9 has a `sync` behind each volatile store on POWER, where HotSpot has it before each volatile load: no later
/// load passes the store, a plain one neither.
#[test]
fn on_power_openj9s_volatile_store_keeps_every_later_load_behind_it() {
    let expected: BTreeSet<_> = ["0,1", "1,0", "1,1"].map(String::from).into();
    for memory in ["power", "power-interpreted"] {
        for name in ["StoreBufferingVolatile", "StoreBufferingPlainLoads"] {
            let w = openj9_on(memory, &format!("Shapes${name}"));
            assert_eq!(shape(w, name, &[]), expected, "{name} on {memory}");
        }
    }
    shape_gives_on("power", 21, "StoreBufferingPlainLoads", &ALL_FOUR);
}

/// `SwapFailsThenLoad` on POWER. The second thread's `lwsync` before its compare-and-swap goes out when the first
/// thread's store to the plain field is still with that thread alone. Then the first stores to both, and the
/// compare-and-swap finds the 1. What the program prints if the load after it takes what was there before the first
/// thread's stores; None if it can't.
fn on_power_load_after_a_swap_that_fails_takes_what_was_there_before(mut w: World) -> Option<String> {
    until(&mut w, B, " swap ");
    until(&mut w, A, ".y = 1");
    // To its own thread alone.
    w.must_step(Step::Older(A.0, A.1, A.2, 1)).unwrap();
    // The last way is that only the barrier goes out.
    let mut ways = w.can().unwrap().into_iter().filter(|s| matches!(*s, Step::Older(_, _, t, _) if t == B.2));
    w.must_step(ways.next_back().expect("a barrier is before it")).unwrap();
    assert!(w.describe(step(B)).contains(" swap "), "{}", w.describe(step(B)));
    w.run_thread(A).unwrap();
    w.must_step(step(B)).unwrap();
    until(&mut w, B, " Shapes$");
    assert!(w.describe(step(B)).ends_with(".y"), "{}", w.describe(step(B)));
    if older(&w, B) == 0 {
        return None;
    }
    w.must_step(Step::Older(B.0, B.1, B.2, 1)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    Some(w.console(0).trim().into())
}

/// OpenJ9's compiled code for POWER leaves the loop of a compare-and-swap on a mismatch, before the store and the
/// `sync` behind it; the `lwsync` before it keeps no later load behind what the compare-and-swap saw. The interpreter
/// has the `sync` always, and HotSpot a `sync` before it and an `isync` behind a branch after it.
#[test]
fn on_power_openj9s_compiled_compare_and_swap_that_fails_keeps_no_later_load_behind_it() {
    let name = "Shapes$SwapFailsThenLoad";
    let printed = on_power_load_after_a_swap_that_fails_takes_what_was_there_before(openj9_on("power", name));
    assert_eq!(printed.as_deref(), Some("0,0"));
    let interpreters = openj9_on("power-interpreted", name);
    assert_eq!(on_power_load_after_a_swap_that_fails_takes_what_was_there_before(interpreters), None);
    let hotspots = two_threads(name, Memory::named("power").unwrap());
    assert_eq!(on_power_load_after_a_swap_that_fails_takes_what_was_there_before(hotspots), None);
}

/// On a mixed memory a thread has the instructions of what runs its method. With OpenJ9 a method that was compiled
/// has the compiler's: its compare-and-swap that fails orders nothing on a processor without atomic instructions,
/// where the interpreter's has barriers around it.
#[test]
fn on_a_mixed_memory_a_method_that_openj9_compiled_has_its_compilers_instructions() {
    let name = "Shapes$SwapFailsThenLoad";
    let interpreted = openj9_on("arm-8.0-mixed", name);
    assert_eq!(load_after_a_swap_that_fails_takes_what_was_there_before(interpreted.clone()), None);
    let mut compiled = interpreted;
    let b = compiled.jvm(0, 0).unwrap().method_named("Shapes$SwapFailsThenLoad.b()I").unwrap();
    // It has one compiler, and no C1.
    assert!(compiled.step(Step::Quick(0, 0, b, 0)).is_err());
    compiled.must_step(Step::Compile(0, 0, b, 0, 0)).unwrap();
    assert_eq!(load_after_a_swap_that_fails_takes_what_was_there_before(compiled).as_deref(), Some("0,0"));
}

/// HotSpot's compilers look at what the constructor stores to, and OpenJ9 at what fields its class has. On POWER a volatile
/// field is one of those for HotSpot.
#[test]
fn a_constructor_ends_with_a_fence_if_it_stores_to_a_final_field() {
    for (jvm, memory, expected) in [
        ("hotspot", "arm", [true, false, false, false]),
        ("hotspot", "power", [true, false, false, true]),
        ("openj9", "arm", [true, true, false, false]),
    ] {
        let mut w = from_the_start(CLASSES, "SetsFinals", Memory::named(memory).unwrap());
        w.machines[0].set_jvm(jvm).unwrap();
        let mut w = start(w);
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), "10 true\n");
        let all = [
            "SetsFinals.<init>(IZ)V",
            "SetsFinals.<init>()V",
            "SetsFinals$Task.<init>(I)V",
            "SetsFinals$Task.<init>(Z)V",
        ];
        let has = all.map(|m| w.code(0, 0, m).unwrap().contains("StoreFence"));
        assert_eq!(has, expected, "{jvm}, {memory}");
    }
}

/// So what it stores behind a call of the other constructor can be seen late, if it is compiled.
#[test]
fn a_store_after_the_constructor_of_the_final_field_can_be_seen_late() {
    shape_gives_on("arm", 21, "StoreAfterOtherConstructor", &["0,0", "0,10", "0,11"]);
    shape_gives_on("arm", 25, "StoreAfterOtherConstructor", &["0,0", "0,10", "0,11"]);
    shape_gives_on("arm-interpreted", 21, "StoreAfterOtherConstructor", &["0,0", "0,11"]);
}

/// Java's rules promise the final fields of an object that is left for another thread by a plain store, and nothing for its other
/// field: neither by the end of its own constructor nor by that of a String made since. Processors keep the order for both.
#[test]
fn by_javas_rules_only_final_fields_are_seen_through_a_reference() {
    for (memory, others, printed) in [("views", 0, "7,7"), ("jam", 1, "7,0")] {
        let mut w = two_threads("FreezesFields", Memory::named(memory).unwrap());
        w.run_thread(A).unwrap();
        for (field, olders) in [("load FreezesFields.pair", 1), (".one", 0), (".two", others)] {
            assert!(w.run_until(B, field).unwrap());
            assert_eq!(older(&w, B), olders, "{field} on {memory}");
        }
        w.must_step(if others > 0 { Step::Older(0, 0, 2, 1) } else { step(B) }).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).trim(), printed, "{memory}");
    }
}

/// Each thread has put off a plain store and, behind it, a swap of the field that the other stores to. Once the
/// first thread's swap has loaded and keeps its field, the second's can't do the same: each thread's store would wait
/// for the other's swap, and a processor would have the second store-exclusive fail. So the first of what each
/// thread put off always has a way, which is what settling the memory relies on.
#[test]
fn of_two_swaps_put_off_crosswise_only_one_loads_ahead_of_its_store() {
    let mut w = two_threads("Crossed", Memory::named("arm").unwrap());
    let loads_ahead = |w: &World, t: Who| {
        let mut all = w.can().unwrap().into_iter();
        all.find(|s| matches!(*s, Step::Late(_, _, o, 1, _) if o == t.2 && w.describe(*s).contains(" swap ")))
    };
    for (t, store) in [(A, "Crossed.b = 1"), (B, "Crossed.a = 1")] {
        until(&mut w, t, store);
        w.must_step(Step::Later(t.0, t.1, t.2)).unwrap();
        until(&mut w, t, " swap ");
        w.must_step(Step::Later(t.0, t.1, t.2)).unwrap();
        if t == A {
            w.must_step(loads_ahead(&w, A).expect("nothing is in its way")).unwrap();
        }
    }
    let memory = w.look("memory", 0).unwrap();
    let put_off: Vec<_> = memory.lines().filter(|l| l.contains(" deferred: ")).collect();
    assert!(
        matches!(put_off[..], [_, kept, _, swap] if kept.contains("of a CAS that already loaded") && swap.contains(" swap ")),
        "{put_off:?}"
    );
    assert_eq!(loads_ahead(&w, B), None);
    w.must_step(Step::Settle(0)).unwrap();
    assert!([A, B].iter().all(|t| w.machines[0].processes[0].memory.put_off(t.2).is_empty()));
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), "true\n");
}
