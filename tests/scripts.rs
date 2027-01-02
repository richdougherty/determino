//! What whoever drives a world by a program needs: `drive/run.rs`, and what a JVM can be given before it starts.

use determino::compiler::graph::About;
use determino::drive::{java_machine, java_machine_with, started, toy_machine, Who};
use determino::drive::{Ended, HeapObject, Point, Policy, Run, Value};
use determino::guest::Request;
use determino::memory::Memory;
use determino::os::clock::{Clock, Counter};
use determino::os::Machine;
use determino::world::{Step, World};
use std::path::Path;

const MAIN: Who = (0, 0, 0);
const A: Who = (0, 0, 1);
const B: Who = (0, 0, 2);

fn java(main: &str, memory: Memory, with: impl Fn(&mut Machine)) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", memory, &classes, main).unwrap();
    with(&mut m);
    let mut w = World::default();
    w.add(started(m).unwrap());
    w
}

/// As `java -XX:ActiveProcessorCount=2 -Dstdout.encoding=UTF-8 -Da.b=1 ... Given one "two words" "" ö` prints it on real JDKs 21 and 25, but for
/// those two options.
#[test]
fn a_program_is_given_arguments_properties_options_and_processors() {
    let options = ["-Da.b=1", "-Da.b=x=y", "-Dempty=", "-Dbare", "--add-opens=java.base/java.lang=ALL-UNNAMED"];
    let mut w = java("Given", Memory::plain(), |m| {
        options.iter().for_each(|o| m.add_option(o).unwrap());
        m.set_arguments(&["one", "two words", "", "ö"].map(String::from));
        m.set_processors(2);
    });
    w.run_cooperative(u64::MAX).unwrap();
    let expected =
        format!("[one, two words, , ö] String[]\na.b=x=y\nempty=\nbare=\nnone=null\n2\n[{}]\n", options.join(", "));
    assert_eq!(w.console(0), expected);
}

/// As HotSpot 21 and 25 and Semeru 21 and 25 do. The last one given counts.
#[test]
fn an_option_leaves_out_what_was_null() {
    let [off, on] = ["-XX:-ShowCodeDetailsInExceptionMessages", "-XX:+ShowCodeDetailsInExceptionMessages"];
    let says = "Cannot read the array length because \"numbers\" is null\n";
    for jvm in ["hotspot", "openj9"] {
        for (options, expected) in [(&[][..], says), (&[off], "null\n"), (&[on], says), (&[off, on], says)] {
            let mut w = java("Unsaid", Memory::plain(), |m| {
                m.set_jvm(jvm).unwrap();
                options.iter().for_each(|o| m.add_option(o).unwrap());
            });
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), expected, "{jvm} {options:?}");
        }
    }
    let mut w = java("Settings", Memory::plain(), |m| {
        [off, "-XX:+HeapDumpOnOutOfMemoryError"].iter().for_each(|o| m.add_option(o).unwrap());
    });
    w.run_cooperative(u64::MAX).unwrap();
    let console = w.console(0);
    assert!(console.starts_with("HeapDumpOnOutOfMemoryError=true VM_CREATION true\n"), "{console}");
    assert!(console.contains("does not exist\nnull\nHeapDumpOnOutOfMemoryError=true MANAGEMENT true\n"), "{console}");
}

#[test]
fn a_property_that_a_real_jvm_ignores_is_refused() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::plain(), &classes, "Given").unwrap();
    assert!(m.add_option("-Djdk.module.addopens.0=x").is_err() && m.add_option("-verbose").is_err());
}

#[test]
fn a_run_stops_when_a_thread_ends_and_at_once_if_it_has() {
    let of_a = || vec![(vec![A], Point::Ends)];
    // Turns of all lengths: the last step can be the last of a turn.
    for turn in [1, 2, 3, 10_000] {
        let mut w = java("Buffers", Memory::plain(), |_| ());
        let begins = Point::Begins(String::new());
        assert!(matches!(w.run(&Run { points: vec![(vec![A], begins)], ..Run::default() }), Ok((Ended::At(A, 0), _))));
        let (ended, n) = w
            .run(&Run { points: of_a(), policy: Policy::with_quantum(turn), hold: vec![B], ..Run::default() })
            .unwrap();
        assert_eq!((ended, w.is_gone(A), n > 0), (Ended::At(A, 0), true, true));
        assert_eq!(w.run(&Run { points: of_a(), ..Run::default() }).unwrap(), (Ended::At(A, 0), 0));
        // Of any thread: not of one that was gone before.
        let (ended, _) = w
            .run(&Run { points: vec![(vec![], Point::Ends)], policy: Policy::with_quantum(turn), ..Run::default() })
            .unwrap();
        assert_eq!(ended, Ended::At(B, 0));
    }
}

/// A volatile store isn't the end of a thread's turn. If it were, the others would look at a lock always before it is seen to be let go.
#[test]
fn a_lock_that_is_let_go_again_and_again_can_be_taken_by_another() {
    let mut w = java("Starves", Memory::x86(), |_| ());
    let (ended, _) = w.run(&Run { most: 20_000_000, ..Run::default() }).unwrap();
    assert_eq!((ended, w.is_gone(MAIN)), (Ended::Rests, true));
}

/// One thread's store waits while that thread stands still, though all others go on for as long as they can.
#[test]
fn a_thread_that_is_held_keeps_its_stores_to_itself() {
    let mut w = java("Buffers", Memory::x86(), |_| ());
    let point = vec![(vec![A], Point::Place("Buffers.y".into(), "load".into()))];
    let (ended, _) = w.run(&Run { points: point, ..Run::default() }).unwrap();
    assert_eq!(ended, Ended::At(A, 0));
    assert_eq!(w.static_field((0, 0), "Buffers.x"), Some(Value::Whole(0)));
    let held = w.clone();
    let (ended, _) = w.run(&Run { hold: vec![A], ..Run::default() }).unwrap();
    assert_eq!((ended, w.is_gone(B), w.is_gone(MAIN)), (Ended::Rests, true, false));
    assert_eq!(w.static_field((0, 0), "Buffers.y"), Some(Value::Whole(1)));
    assert_eq!(w.static_field((0, 0), "Buffers.x"), Some(Value::Whole(0)));
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), "1,0\n");
    // And if it loads before the other has stored, both read 0.
    let mut w = held;
    w.step(Step::Thread(0, 0, 1)).unwrap();
    let ends = vec![(vec![B], Point::Method("Object.notifyAll".into())), (vec![], Point::Begins("nobody".into()))];
    w.run(&Run { only: vec![MAIN, B], points: ends, ..Run::default() }).unwrap();
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), "0,0\n");
}

/// Its lines and calls, and what they lead to.
#[test]
fn a_run_stops_at_a_line_and_shows_the_calls_there() {
    let mut w = java("Buffers", Memory::plain(), |_| ());
    let (ended, _) =
        w.run(&Run { points: vec![(vec![], Point::Line("Buffers".into(), 16))], ..Run::default() }).unwrap();
    assert_eq!(ended, Ended::At(MAIN, 0));
    let calls = w.calls(MAIN);
    assert_eq!((&*calls[0].class, &*calls[0].method, calls[0].line), ("Buffers", "main", Some(16)));
    let Some(HeapObject::Array(class, _, given)) = w.heap_object((0, 0), calls[0].locals[0], 0..usize::MAX) else {
        panic!("{calls:?}")
    };
    assert_eq!((&*class, given.len()), ("java.lang.String[]", 0));
    assert_eq!(w.thread_name(MAIN).as_deref(), Some("main"));
    // The first thread that begins after that stands at its very beginning.
    let (ended, _) = w.run(&Run { points: vec![(vec![], Point::Begins(String::new()))], ..Run::default() }).unwrap();
    assert_eq!((ended, w.thread_name(A).as_deref()), (Ended::At(A, 0), Some("Thread-0")));
}

/// The first time, a string constant finds its object: that takes steps, and then the instruction begins anew.
#[test]
fn a_run_that_goes_on_from_a_line_does_not_stop_there_again_once_its_first_instruction_is_resolved() {
    let line = Run { points: vec![(vec![], Point::Line("Attributes.tell".into(), 12))], ..Run::default() };
    let mut w = java("Attributes", Memory::plain(), |_| ());
    let mut told = w.clone();
    let mut stops = 0;
    let mut next = line.clone();
    while w.run(&next).unwrap().0 == Ended::At(MAIN, 0) {
        stops += 1;
        next.past = w.told_at(&[MAIN]);
    }
    // Each call writes one line.
    let calls = w.console(0).lines().count();
    assert!(calls > 1, "{}", w.console(0));
    let mut times = 0;
    told.run_past(&line, &mut |_, _, _, _| times += 1).unwrap();
    assert_eq!((stops, times), (calls, calls));
}

/// A lock's state is a field of `AbstractQueuedSynchronizer`, and the object is of a class two below that. The instruction
/// is the call in `compareAndSetState`, after the five that push what it needs, of which a long takes two places.
#[test]
fn a_run_stops_at_a_field_by_the_class_that_declares_it_and_at_an_instruction_by_its_number() {
    let stops_at = |point: Point| {
        let mut w = java("Locks", Memory::plain(), |_| ());
        let (ended, _) = w.run(&Run { points: vec![(vec![MAIN], point)], ..Run::default() }).unwrap();
        assert_eq!(ended, Ended::At(MAIN, 0));
        w
    };
    let swap = |class: &str| Point::Place(format!("{class}.state"), "swap".into());
    let w = stops_at(swap("AbstractQueuedSynchronizer"));
    assert!(w.describe(Step::Thread(0, 0, 0)).contains("$NonfairSync@"), "{}", w.describe(Step::Thread(0, 0, 0)));
    assert!(w == stops_at(swap("ReentrantLock$NonfairSync")) && w == stops_at(swap("ReentrantLock$Sync")));
    let name = "AbstractQueuedSynchronizer.compareAndSetState";
    let first = stops_at(Point::Method(name.into()));
    assert_eq!(first.calls(MAIN)[0].bytecode, Some(0));
    let at = stops_at(Point::Instruction(name.into(), 9));
    assert_eq!((at.calls(MAIN)[0].bytecode, at.calls(MAIN)[0].operands.len()), (Some(9), 6));
}

/// On x86 and ARM a store can wait while its thread goes on. If both only spin, nothing else would ever let it reach memory.
#[test]
fn threads_that_spin_see_a_store_that_waits_in_the_end() {
    for memory in ["x86", "arm", "arm-8.0"].map(|name| Memory::named(name).unwrap()) {
        let mut w = java("Meets", memory, |_| ());
        let ended = w.run(&Run { most: 1_000_000, ..Run::default() }).unwrap();
        assert_eq!(ended.0, Ended::Rests);
    }
}

/// On x86 the stores of a thread that goes on alone wait. Each load looks through them, so they mustn't become more and more:
/// this program copies 200,000 bytes one by one, and took minutes.
#[test]
fn a_thread_that_goes_on_alone_keeps_no_more_stores_waiting_than_a_processor_has_room_for() {
    let mut w = java("Copies", Memory::x86(), |_| ());
    let (ended, n) = w.run(&Run { only: vec![MAIN], most: 10_000_000, ..Run::default() }).unwrap();
    assert!(ended == Ended::Rests && n > 1_000_000, "{ended:?} after {n}");
    assert_eq!(w.console(0), "200000\n");
    assert!(w.machines[0].processes[0].memory.waiting(0).len() <= 64);
}

/// A loop is compiled where its thread stands, with ways that are chosen by what each choice is about, and the thread goes
/// over to that code.
#[test]
fn a_loop_that_a_thread_is_in_is_compiled_in_the_ways_that_were_asked_for() {
    let mut w = java("Moves$Waits", Memory::plain(), |_| ());
    let named = w.methods_named((0, 0), "Moves$Waits.a");
    assert!(named.is_empty(), "its class isn't there yet");
    let point = vec![(vec![A], Point::Method("Moves$Waits.a".into()))];
    let (ended, _) = w.run(&Run { points: point, ..Run::default() }).unwrap();
    assert_eq!(ended, Ended::At(A, 0));
    let (method, at) = w.run_until_loop(A).unwrap().expect("it waits in a loop");
    assert_eq!(w.methods_named((0, 0), "Moves$Waits.a"), [(method, "Moves$Waits.a()I".to_string())]);
    assert!(w.methods_named((0, 0), "Moves.a").is_empty() && w.methods_named((0, 0), "Moves$Waits.a(I)I").is_empty());
    assert_eq!(w.number_for((0, 0), method, at, |_| 0).unwrap(), 0);
    let mut asked = vec![];
    let number = w.number_for((0, 0), method, at, |c| {
        asked.push((c.about, c.of));
        (c.about == About::Loop) as u32
    });
    let number = number.unwrap();
    assert_eq!(asked[0].0, About::Loop);
    w.must_step(Step::Compile(0, 0, method, at, number)).unwrap();
    let choices = |w: &World| w.jvm(0, 0).unwrap().compiled_of(method).next().unwrap().1.choices.clone();
    let taken = choices(&w).iter().map(|c| (c.about, c.of)).collect::<Vec<_>>();
    assert_eq!(asked, taken, "each choice is asked about once");
    assert!(choices(&w).iter().all(|c| c.taken == (c.about == About::Loop) as u32));
    w.must_step(Step::Over(0, 0, 1)).unwrap();
    assert!(w.run_until_loop(MAIN).unwrap().is_none(), "main waits, or leaves its method");
}

/// Two machines that wait again and again: neither's time stands still while the other's goes on.
#[test]
fn time_goes_by_on_all_machines_alike() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    for name in ["m0", "m1"] {
        w.add(started(java_machine(name, Memory::plain(), &classes, "Timed").unwrap()).unwrap());
    }
    // The second's processor counts three times as fast.
    w.machines[1].counter = Counter { cycles: 3_000_000_000, hertz: 3_000_000_000, pace: 0, is_set: false };
    let now = |w: &World, m: usize| w.machines[m].clocks.read(&w.machines[m].counter, Clock::Monotonic);
    let mut apart = 0;
    while w.run(&Run { most: 20_000, ..Run::default() }).unwrap().0 == Ended::Long {
        apart = apart.max((now(&w, 0) - now(&w, 1)).abs());
    }
    assert!(now(&w, 0) > 1_030_000_000 && apart < 1_000, "{} {apart}", now(&w, 0));
    assert_eq!(w.console(0), w.console(1));
}

/// A copy is a load and a store for each element, one after the other, and to count takes no step: the start of a big library
/// copies millions. Another thread can come at any of these.
#[test]
fn a_copy_of_an_array_takes_two_steps_for_each_element_and_can_be_seen_half_done() {
    let mut w = java("HalfCopied", Memory::plain(), |_| ());
    let to_the_copy =
        Run { points: vec![(vec![MAIN], Point::Line("HalfCopied.main".into(), 14))], hold: vec![A], ..Run::default() };
    assert!(matches!(w.run(&to_the_copy), Ok((Ended::At(MAIN, 0), _))));
    w.run(&Run { only: vec![MAIN], most: 1_000, ..Run::default() }).unwrap();
    w.run(&Run { hold: vec![MAIN], time: 0, ..Run::default() }).unwrap();
    let seen: u32 = w.console(0).trim().parse().unwrap();
    assert!((400..=500).contains(&seen), "{seen}");
    let copied = Run { points: vec![(vec![MAIN], Point::Line("HalfCopied.main".into(), 15))], ..Run::default() };
    let (ended, n) = w.run(&copied).unwrap();
    assert!(ended == Ended::At(MAIN, 0) && n < 1_200, "{ended:?} after {n}");
}

/// One thread links a lambda expression and stands still at once. What the JDK made for that is known to a thread that
/// comes later, though other stores of the first may not be: HotSpot tells of a link by a store that releases.
#[test]
fn a_call_that_another_thread_has_just_linked_is_whole() {
    let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests");
    for name in ["x86", "views", "jam", "arm", "arm-interpreted", "riscv", "power", "power-interpreted"] {
        // With a class path of its own the JDK's code links it.
        let memory = Memory::named(name).unwrap();
        let mut w = World::default();
        w.add(started(java_machine_with("m0", memory, &guests, "classes", "LinkedByAnother").unwrap()).unwrap());
        let to = |t: Who, method: &str| vec![(vec![t], Point::Method(method.into()))];
        for (t, hold) in [(A, vec![]), (B, vec![A])] {
            let ended = w.run(&Run { points: to(t, "LinkedByAnother.go"), hold, ..Run::default() }).unwrap();
            assert_eq!(ended.0, Ended::At(t, 0));
            let call = &w.calls(t)[0];
            assert!(call.class == "LinkedByAnother" && call.loader.is_some() && w.is_in(t, "LinkedByAnother.go"));
        }
        let points = to(A, "java/lang/invoke/Invokers$Holder.linkToTargetMethod");
        assert_eq!(w.run(&Run { points, hold: vec![B], ..Run::default() }).unwrap().0, Ended::At(A, 0));
        w.run(&Run { hold: vec![A], time: 0, ..Run::default() }).unwrap();
        assert_eq!(w.console(0), "b has it\n", "{name}");
    }
}

/// While it is in order there is nothing but the threads' own steps. Afterwards the processor does again all that it can: here
/// it puts off a store. A step of a mixed memory asks what runs, and that is told again too.
#[test]
fn a_memory_in_order_has_one_way_and_is_the_processors_again_afterwards() {
    for name in [
        "plain",
        "x86",
        "views",
        "jam",
        "arm",
        "arm-8.0",
        "arm-8.0-mixed",
        "armv7",
        "power",
        "power-interpreted",
        "riscv",
    ] {
        let mut w = java("PutOff", Memory::named(name).unwrap(), |_| ());
        let was = w.can().unwrap();
        w.must_step("order 0/0/plain".parse().unwrap()).unwrap();
        let at =
            |place: &str| Run { points: vec![(vec![A], Point::Place(place.into(), "store".into()))], ..Run::default() };
        let method = Run { points: vec![(vec![A], Point::Method("PutOff.goes".into()))], ..Run::default() };
        // As it goes, others have what it stored: no step but a thread's own is left to do.
        for _ in 0..300 {
            let can = w.can().unwrap();
            let own = can.iter().all(|s| {
                !matches!(s, Step::Drain(..) | Step::Older(..) | Step::Later(..) | Step::Late(..) | Step::Reach(..))
            });
            assert!(own, "{name}: {can:?}");
            w.run(&Run { most: 101, ..method.clone() }).unwrap();
        }
        assert_eq!(w.run(&method).unwrap().0, Ended::At(A, 0));
        w.must_step("order 0/0/own".parse().unwrap()).unwrap();
        assert_eq!(w.run(&at("PutOff.plain")).unwrap().0, Ended::At(A, 0));
        let puts_off = w.can().unwrap().contains(&Step::Later(0, 0, 1));
        let moves_stores = ["arm", "power", "riscv"].iter().any(|p| name.starts_with(p));
        assert_eq!(puts_off, moves_stores, "{name}: {was:?}");
        w.run(&Run::default()).unwrap();
        assert_eq!(w.console(0), "4\n", "{name}");
    }
}

/// As the compare-and-set releases, the store can't be put off beyond it. The loop could only fail, for ever.
#[test]
fn a_store_that_was_put_off_is_done_when_a_compare_and_set_waits_for_it() {
    let mut w = java("PutOff", Memory::named("arm-8.0").unwrap(), |_| ());
    let to = |name: &str| vec![(vec![A], Point::Place(name.into(), "store".into()))];
    let before = w.run(&Run { points: to("PutOff.plain"), ..Run::default() }).unwrap();
    assert_eq!(before.0, Ended::At(A, 0));
    w.must_step(Step::Later(0, 0, 1)).unwrap();
    let after = w.run(&Run { points: to("PutOff.after"), only: vec![A], ..Run::default() }).unwrap();
    assert_eq!(after.0, Ended::At(A, 0));
    assert!(after.1 < 10_000, "{after:?}");
    assert_eq!(w.static_field((0, 0), "PutOff.plain"), Some(Value::Whole(1)));
}

/// The pair of exclusives says that it succeeded before its store is out: what comes after can be seen before all that
/// comes before. The interpreter has barriers round its pair, and compiled code of a processor with atomics one after it.
#[test]
fn a_store_behind_a_compare_and_set_is_seen_before_what_was_put_off_only_in_compiled_code_without_atomics() {
    let runs = |name: &str| {
        let mut w = java("PutOff", Memory::named(name).unwrap(), |_| ());
        let to = |place: &str, how: &str| Run {
            points: vec![(vec![A], Point::Place(place.into(), how.into()))],
            only: vec![A],
            ..Run::default()
        };
        assert_eq!(w.run(&Run { only: vec![], ..to("PutOff.plain", "store") }).unwrap().0, Ended::At(A, 0));
        w.must_step(Step::Later(0, 0, 1)).unwrap();
        while !matches!(w.next_request(A).unwrap(), Some(Request::Swap(_))) {
            // The interpreter's volatile load before it waits for the store.
            if !w.step(Step::Thread(0, 0, 1)).unwrap() {
                w.must_step(Step::Late(0, 0, 1, 0, 0)).unwrap();
            }
        }
        let put_off = w.step(Step::Later(0, 0, 1)).unwrap();
        assert_eq!(w.run(&to("PutOff.after", "store")).unwrap().0, Ended::At(A, 0));
        w.must_step(Step::Thread(0, 0, 1)).unwrap();
        let sees = |field| match w.static_field((0, 0), field) {
            Some(Value::Whole(n)) => n,
            other => panic!("{other:?}"),
        };
        (put_off, sees("PutOff.plain"), sees("PutOff.after"))
    };
    assert_eq!(runs("arm-8.0"), (true, 0, 1));
    assert_eq!(runs("arm-8.0-interpreted"), (false, 1, 1));
    assert_eq!(runs("arm"), (false, 1, 1));
}

/// Wherever one is held between the name and the class, the other's gets another name.
#[test]
fn a_lambda_made_while_another_of_its_class_is_defined_has_a_class_of_its_own() {
    const C: Who = (0, 0, 3);
    let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests");
    for path in ["classes", "absent.jar,classes"] {
        let mut at = World::default();
        at.add(started(java_machine_with("m0", Memory::plain(), &guests, path, "Lambdas").unwrap()).unwrap());
        for (who, place) in [
            (C, Point::Begins("Thread-2".into())),
            (B, Point::Method("InnerClassLambdaMetafactory.generateInnerClass".into())),
            (B, Point::Method("ClassLoader.defineClass0".into())),
            (A, Point::Method("InnerClassLambdaMetafactory.generateInnerClass".into())),
            (A, Point::Method("ClassLoader.defineClass0".into())),
        ] {
            let hold: Vec<Who> = [A, B, C].into_iter().filter(|w| *w != who).collect();
            let to = Run { points: vec![(vec![who], place)], hold, ..Run::default() };
            assert_eq!(at.run(&to).unwrap().0, Ended::At(who, 0));
        }
        for n in 0..30 {
            for other in [B, C] {
                let mut w = at.clone();
                w.run(&Run { points: vec![(vec![other], Point::Ends)], only: vec![other], ..Run::default() }).unwrap();
                w.run(&Run::default()).unwrap();
                assert_eq!(w.console(0), "1 2 3\n", "{path}, {n} steps, {other:?}");
            }
            at.run(&Run { only: vec![A], most: 1, ..Run::default() }).unwrap();
        }
    }
}

#[test]
fn a_static_field_is_found_whether_or_not_the_program_has_a_class_path() {
    let guests = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests");
    for path in ["classes", "absent.jar,classes"] {
        let mut w = World::default();
        let m = java_machine_with("m0", Memory::plain(), &guests, path, "OneName").unwrap();
        w.add(started(m).unwrap());
        w.run(&Run::default()).unwrap();
        assert_eq!(w.static_field((0, 0), "OneName.started"), Some(Value::Whole(1)), "{path}");
        assert!(w.static_field((0, 0), "OneName of loader 7.started").is_none());
        assert!(w.is_in(A, "Thread.run") && !w.is_in(A, "OneName.main"), "{path}");
    }
}

/// The script had the store go to its own thread alone, and one that spins for it moves in each round.
#[test]
fn a_run_brings_a_store_to_one_that_spins_for_it() {
    let program = "spawn r7 spins\nstore 0 1\nexit\nspins:\nload r0 0\njnz r0 seen\njmp spins\nseen:\nprint seen";
    for memory in ["power", "armv7"] {
        let mut w = World::default();
        w.add(toy_machine("m", Memory::named(memory).unwrap(), program));
        assert!(w.run_until(MAIN, "store").unwrap());
        w.must_step(Step::Older(0, 0, 0, 1)).unwrap();
        assert!(w.can().unwrap().iter().any(|s| matches!(s, Step::Reach(..))));
        let (ended, _) = w.run(&Run { policy: Policy::with_quantum(100), most: 10_000, ..Run::default() }).unwrap();
        assert_eq!((ended, w.console(0).as_str()), (Ended::Rests, "seen\n"), "{memory}");
    }
}

/// Without that it would go round for ever, as far as anybody can tell from outside.
#[test]
fn a_run_rests_where_threads_only_wait_for_later_than_it_may_last() {
    let mut w = java("Idles", Memory::plain(), |_| ());
    let second = 1_000_000_000;
    let mut rounds = |time: u64| {
        let (ended, _) = w.run(&Run { time, most: 20_000_000, ..Run::default() }).unwrap();
        assert_eq!(ended, Ended::Rests);
        w.static_field((0, 0), "Idles.rounds")
    };
    assert_eq!(rounds(0), Some(Value::Whole(0)));
    assert_eq!(rounds(second), Some(Value::Whole(0)));
    // The time of one run isn't that of the next.
    assert_eq!(rounds(59 * second), Some(Value::Whole(0)));
    assert_eq!(rounds(61 * second), Some(Value::Whole(1)));
    assert_eq!(rounds(180 * second), Some(Value::Whole(4)));
}

#[test]
fn a_run_stops_at_a_method_of_an_interface_in_what_implements_it() {
    for wanted in ["Idles$Work.does", "Idles$Doubles.does", "Work.does(I)I"] {
        let mut w = java("Idles", Memory::plain(), |_| ());
        let points = vec![(vec![], Point::Method(wanted.into()))];
        let (ended, _) = w.run(&Run { points, time: 0, ..Run::default() }).unwrap();
        assert_eq!(ended, Ended::At(MAIN, 0), "{wanted}");
        assert_eq!((&*w.calls(MAIN)[0].class, &*w.calls(MAIN)[0].method), ("Idles$Doubles", "does"));
    }
}

/// For what isn't under test, as the start of a big library: other threads see nothing of the copy or all of it.
#[test]
fn a_copy_that_is_done_whole_takes_a_few_steps_and_gives_the_same() {
    for memory in ["plain", "x86", "views", "jam", "arm", "riscv", "power"] {
        let mut w = java("HalfCopied", Memory::named(memory).unwrap(), |_| ());
        assert!(w.step("intrinsic 0/0/java.lang.System.arraycopy/whole".parse().unwrap()).unwrap());
        let to_the_copy = Run {
            points: vec![(vec![MAIN], Point::Line("HalfCopied.main".into(), 14))],
            hold: vec![A],
            ..Run::default()
        };
        assert!(matches!(w.run(&to_the_copy), Ok((Ended::At(MAIN, 0), _))));
        let copied = Run { points: vec![(vec![MAIN], Point::Line("HalfCopied.main".into(), 15))], ..to_the_copy };
        let (ended, n) = w.run(&copied).unwrap();
        assert!(ended == Ended::At(MAIN, 0) && n < 100, "{memory}: {ended:?} after {n}");
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "1000\n", "{memory}");
    }
}

/// The expected lines are a real JVM's.
#[test]
fn copies_of_all_kinds_and_zlib_give_the_same_whole() {
    let steps = |main: &str, expected: &str, whole: bool| {
        let mut w = java(main, Memory::x86(), |_| ());
        if whole {
            assert!(w.step("intrinsic 0/0/all/whole".parse().unwrap()).unwrap());
        }
        let (ended, n) = w.run(&Run::default()).unwrap();
        assert_eq!((ended, &*w.console(0)), (Ended::Rests, expected), "{main} {whole}");
        n
    };
    let copies = include_str!("guests/CopiedWhole.expected");
    assert!(steps("CopiedWhole", copies, true) < steps("CopiedWhole", copies, false));
    let zips = include_str!("guests/Zips.expected");
    assert!(steps("Zips", zips, true) < steps("Zips", zips, false));
}

/// The same for a thread that is let go alone, and for a whole program that goes to its end.
#[test]
fn a_thread_that_goes_alone_does_the_same_steps_as_one_by_one() {
    for memory in ["plain", "x86", "arm-8.0", "power"] {
        let mut at_once = java("PutOff", Memory::named(memory).unwrap(), |_| ());
        let mut each = at_once.clone();
        let mut n = 0;
        while each.step(Step::Thread(0, 0, 0)).unwrap() {
            n += 1;
        }
        assert_eq!(at_once.run_thread(MAIN).unwrap(), n, "{memory}");
        assert!(at_once == each, "{memory}");
        // The first thread that can go, for as long as it can.
        let whole = at_once.run_cooperative(20_000).unwrap();
        let mut n = 0;
        while let Some(s) = each.can().unwrap().first().copied().filter(|_| n < 20_000) {
            n += each.step_everywhere(s, u64::MAX).unwrap();
            while matches!(s, Step::Thread(..)) && n < 20_000 && each.step(s).unwrap() {
                n += 1;
            }
        }
        assert_eq!((n, at_once == each), (whole, true), "{memory}");
    }
}

/// Many steps of a thread in one go, and each by itself: the same world after as many steps, and it stops at the same places.
/// A run of one step goes the plain way: it can't know yet that nothing is on its way to the thread.
#[test]
fn a_run_that_does_many_steps_at_once_is_the_same_run() {
    for memory in ["plain", "x86", "views", "jam", "arm", "arm-8.0", "riscv", "power"] {
        for (guest, point) in [
            ("Hello", None),
            ("PutOff", Some(Point::Method("PutOff.goes".into()))),
            ("Shapes$StoreAfterSwap", Some(Point::Place("Shapes$Shape.y".into(), "store".into()))),
            ("Digests", Some(Point::Line("Digests".into(), 20))),
        ] {
            let mut at_once = java(guest, Memory::named(memory).unwrap(), |_| ());
            let mut each = at_once.clone();
            let points: Vec<_> = point.into_iter().map(|p| (vec![], p)).collect();
            // One turn of so many steps for the first, and as many turns of one for the second.
            for most in [1, 10_007, 50_021, 100_003] {
                let run = Run {
                    points: points.clone(),
                    most,
                    policy: Policy::with_quantum(u64::MAX),
                    only: vec![MAIN],
                    ..Run::default()
                };
                let one = at_once.run(&run).unwrap();
                let mut n = 0;
                let other = loop {
                    let (ended, k) = each.run(&Run { most: 1, ..run.clone() }).unwrap();
                    n += k;
                    if ended != Ended::Long || n == most {
                        break ended;
                    }
                };
                assert_eq!(one, (other, n), "{guest} on {memory}");
                assert!(at_once == each, "{guest} on {memory}: {n} steps");
            }
        }
    }
}
