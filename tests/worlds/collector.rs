//! The garbage collector, references, and what is allocated.

use crate::support::*;
use determino::drive::Run;
use determino::jvm::collect::Collects;
use determino::memory::Memory;
use determino::os::Program;
use determino::world::{Step, World};

#[test]
fn what_a_program_allocates_is_counted_exactly() {
    let mut w = java("Allocates", Memory::plain());
    assert!(w.run_until(MAIN, "/app/Allocates.class").unwrap());
    let before = w.allocated(0);
    w.run_cooperative(u64::MAX).unwrap();
    let after = w.allocated(0);
    let new = |class: &str| {
        let old = before.get(class).copied().unwrap_or_default();
        (after[class].0 - old.0, after[class].1 - old.1)
    };
    // Sizes as HotSpot's: a header of 12 bytes and 9 of fields, a header of 16 and ten longs.
    assert_eq!(new("Allocates$Node"), (800, 800 * 24));
    assert_eq!(new("long[]"), (500, 500 * 96));
}

#[test]
fn references_queues_cleaners_and_finalizers_give_a_real_jvms_output() {
    for (memory, when) in [("plain", Collects::Asked), ("x86", Collects::Always), ("views", Collects::Asked)] {
        let mut w = from_the_start(CLASSES, "Cleared", Memory::named(memory).unwrap());
        w.machines[0].set_collects(when);
        w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Cleared.expected"));
    }
}

/// HotSpot's interpreter has every local of a frame hold what it refers to, used again or not.
#[test]
fn the_second_half_of_a_long_holds_nothing() {
    let mut w = java("HalfOfALong", Memory::plain());
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/HalfOfALong.expected"));
}

#[test]
fn an_object_can_go_between_two_questions_after_it_and_not_while_a_frame_holds_it() {
    let mut w = java("Twice", Memory::plain());
    let collect = Step::Collect(0, 0, false);
    assert!(!w.step(collect).unwrap(), "only a JVM that is set to have such ones");
    w = java("Twice", Memory::plain());
    w.machines[0].set_collects(Collects::Always);
    until(&mut w, MAIN, "Twice.asked = 0");
    let mut before = w.clone();
    until(&mut w, MAIN, "Twice.asked = 1");
    let mut without = w.clone();
    without.run_cooperative(u64::MAX).unwrap();
    assert_eq!(without.console(0), "there\n");
    let mut held = w.clone();
    w.must_step(collect).unwrap();
    w = World::read(&w.written()).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "gone\n");
    // Before the first question nothing is printed at all.
    before.must_step(collect).unwrap();
    before.run_cooperative(u64::MAX).unwrap();
    assert_eq!(before.console(0), "");
    // The second has its answer on the stack.
    until(&mut held, MAIN, ".referent");
    held.must_step(step(MAIN)).unwrap();
    held.must_step(collect).unwrap();
    held.run_cooperative(u64::MAX).unwrap();
    assert_eq!(held.console(0), "there\n");
}

/// Whoever drives chooses what a collection takes of what nobody can reach, in what order it says so, and whether a local
/// that is read no more still holds its object.
#[test]
fn a_collection_can_leave_what_nobody_reaches_and_go_in_any_order() {
    let mut w = from_the_start(CLASSES, "Goes", Memory::plain());
    w.machines[0].set_collects(Collects::Always);
    w = start(w);
    let mut early = w.clone();
    until(&mut w, MAIN, "Goes.asked = 1");
    let own = |w: &World| -> Vec<_> {
        let p = &w.machines[0].processes[0];
        let j = w.jvm(0, 0).unwrap();
        p.gc_candidates(false).into_iter().filter(|g| j.class_of_object(g.object) == Some("Goes$Node")).collect()
    };
    let gives = |steps: &[Step]| {
        let mut w = w.clone();
        steps.iter().for_each(|s| w.must_step(s.to_string().parse().unwrap()).unwrap());
        w.must_step(Step::Collect(0, 0, false)).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        w.console(0).trim().to_string()
    };
    let [above, below, other] = *own(&w) else { panic!("three can go") };
    // The last that came to the queue is the first out of it.
    assert_eq!(gives(&[]), "above gone; below gone; other gone; mine there;  other below above");
    let keep = |n| Step::Keep(0, 0, n);
    // Who is left can still lead to it, so it is left too; not the other way round.
    assert_eq!(gives(&[keep(above.object)]), "above there; below there; other gone; mine there;  other");
    assert_eq!(gives(&[keep(below.object)]), "above gone; below there; other gone; mine there;  other above");
    let first = |n| Step::First(0, 0, n);
    let order = [first(other.reference), first(below.reference)];
    assert_eq!(gives(&order), "above gone; below gone; other gone; mine there;  above below other");
    let idle = w.machines[0].processes[0].idle(0);
    let is_mine =
        |i: &&determino::jvm::collect::DeadLocal| w.jvm(0, 0).unwrap().class_of_object(i.object) == Some("Goes$Node");
    let mine: Vec<_> = idle.iter().filter(is_mine).collect();
    let [mine] = *mine else { panic!("main holds one: {idle:?}") };
    let forget = Step::Forget(0, 0, 0, mine.frame, mine.local);
    assert_eq!(gives(&[forget]), "above gone; below gone; other gone; mine gone;  mine other below above");
    // It is for one collection.
    let mut w = w.clone();
    w.must_step(keep(above.object)).unwrap();
    w.must_step(Step::Collect(0, 0, false)).unwrap();
    assert_eq!(own(&w).len(), 2);
    w.must_step(forget).unwrap();
    assert!(!w.step(forget).unwrap(), "it holds nothing now");
    // While `Named` calls the constructor above, it will still read its `this` and its node, but not its queue.
    until(&mut early, MAIN, ".referent");
    let idle = early.machines[0].processes[0].idle(0);
    let innermost =
        early.jvm(0, 0).unwrap().method_named("Goes$Named.<init>(LGoes$Node;Ljava/lang/ref/ReferenceQueue;)V");
    let locals: Vec<_> = idle.iter().filter(|i| Some(i.method) == innermost).map(|i| i.local).collect();
    assert_eq!(locals, [2]);
}

/// The JDK keeps much by weak references: what it still needs has to stay.
#[test]
fn collections_at_any_moment_change_nothing_that_a_program_prints() {
    for (main, expected) in [
        ("Dyn", include_str!("../guests/Dyn.expected")),
        ("Proxies", include_str!("../guests/Proxies.expected")),
        ("Carried", include_str!("../guests/Carried.expected")),
    ] {
        // From the start: it leaves the JDK much of what it keeps so.
        let mut w = from_the_start(CLASSES, main, Memory::plain());
        w.machines[0].set_collects(Collects::Always);
        let (mut done, mut collections) = (0u32, 0);
        loop {
            let threads = w.machines[0].processes.first().map_or(0, |p| p.threads.ever());
            let mut went = false;
            for t in 0..threads {
                while w.step(Step::Thread(0, 0, t)).unwrap() {
                    (went, done) = (true, done + 1);
                    if done.is_multiple_of(4_999) {
                        collections += w.step(Step::Collect(0, 0, true)).unwrap() as u32;
                    }
                }
            }
            if !went {
                let Some(s) = w.can().unwrap().first().copied() else { break };
                w.must_step(s).unwrap();
            }
        }
        assert!(collections > 20, "{collections}");
        assert_eq!(w.console(0), expected, "{main}");
    }
}

/// Whoever drops a loader finds with this what still has it. OpenJ9's exceptions don't hold the classes of their frames.
#[test]
fn a_class_loader_goes_with_its_classes_once_nobody_has_one_of_them() {
    let expected = include_str!("../guests/LoaderLeaks.expected").to_string();
    for openj9 in [false, true] {
        let mut w = from_the_start(CLASSES, "LoaderLeaks", Memory::plain());
        w.machines[0].set_collects(Collects::Always);
        let mut expected = expected.clone();
        if openj9 {
            w.machines[0].set_jvm("openj9").unwrap();
            expected = expected.replace("frames: stays, then gone", "frames: gone, then gone");
        }
        w = start(w);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected);
    }
}

/// JVMS 5.3.4: as long as both are there, the one above can't have another class by that name.
#[test]
fn a_loader_that_was_collected_has_to_agree_with_nobody() {
    let w = from_the_start(CLASSES, "AgreesNoMore", Memory::plain());
    let mut w = start(w);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/AgreesNoMore.expected"));
}

fn jvm(w: &mut World) -> &mut determino::jvm::Jvm {
    match &mut w.machines[0].processes[0].program {
        Program::Jvm(j) => j,
        _ => panic!("the first process is no JVM"),
    }
}

/// A process's own memory, as far as it takes any of this computer's.
fn taken(w: &World) -> u64 {
    w.machines[0].processes[0].memory.space.own.taken()
}

/// Ten times as much as there are addresses for, which are used again then.
#[test]
fn a_run_can_make_more_than_there_are_addresses_for_and_takes_no_more_memory_than_it_keeps() {
    for (jvm_name, memory) in [("hotspot", "plain"), ("openj9", "x86"), ("hotspot", "arm"), ("openj9", "power")] {
        let mut w = from_the_start(CLASSES, "Churns", Memory::named(memory).unwrap());
        w.machines[0].set_jvm(jvm_name).unwrap();
        w = start(w);
        jvm(&mut w).addresses.below = Some(32 << 20);
        w.observe(true);
        let large = |w: &mut World| jvm(w).all_objects().find(|o| o.words > 12_000).map(|o| o.at);
        let tagged = loop {
            w.run_cooperative(1000).unwrap();
            if let Some(at) = large(&mut w) {
                break at;
            }
        };
        w.tag((0, 0), tagged, "the first large one");
        let mut copy = None;
        let mut most = 0;
        while w.run_cooperative(200_000).unwrap() > 0 {
            most = most.max(taken(&w));
            if copy.is_none() && jvm(&mut w).addresses.times == 3 {
                copy = Some(w.clone());
            }
        }
        let expected = include_str!("../guests/Churns.expected");
        assert_eq!(w.console(0), expected, "{jvm_name} on {memory}");
        // Another object is there now.
        assert_eq!(w.tags(), []);
        // Each collection finds most of the room again, so there are only so many of them: that is counted, not timed.
        assert!((9..=20).contains(&jvm(&mut w).addresses.times), "{} times", jvm(&mut w).addresses.times);
        assert!(w.machines[0].processes[0].memory.space.own.len() <= 32 << 20 && most < 32 << 20, "{most} bytes");
        // What was done since then to pages that both had is nothing to the copy, nor to one that was written and read.
        let copy = copy.expect("addresses were used again");
        for mut w in [World::read(&copy.written()).unwrap(), copy] {
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), expected, "a copy of {jvm_name} on {memory}");
        }
    }
}

/// What nobody stored to takes no memory, however much of it there is.
#[test]
fn arrays_of_more_than_two_gigabytes_can_be_made() {
    for jvm_name in ["hotspot", "openj9"] {
        let mut w = from_the_start(CLASSES, "Huge", Memory::plain());
        w.machines[0].set_jvm(jvm_name).unwrap();
        w.machines[0].add_option("-Xmx31g").unwrap();
        w = start(w);
        until(&mut w, MAIN, "[2147483644] = 7");
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Huge.expected"), "{jvm_name}");
        assert!(w.machines[0].processes[0].memory.space.own.len() > 22 << 30 && taken(&w) < 100 << 20);
    }
}

/// A thread's older view of a field can't lead to an object that a collection let go of: all threads stand still for one, and
/// see afterwards what was stored before.
#[test]
fn after_a_collection_no_thread_reads_an_older_reference() {
    for memory in ["x86", "views", "arm", "power"] {
        let mut w = from_the_start(CLASSES, "Replaced", Memory::named(memory).unwrap());
        w.machines[0].set_collects(Collects::Always);
        w = start(w);
        // The class's own store, and then main's.
        until(&mut w, MAIN, "Replaced.first = ");
        w.must_step(step(MAIN)).unwrap();
        until(&mut w, MAIN, "Replaced.first = ");
        // The JVM's own threads came before.
        let reads = (0, 0, w.machines[0].processes[0].threads.ever() - 1);
        until(&mut w, reads, "Replaced.first");
        w.must_step(step(MAIN)).unwrap();
        let ends = |mut w: World, way: Option<Step>| {
            w.must_step(way.unwrap_or(step(reads))).unwrap();
            w.run_cooperative(u64::MAX).unwrap();
            w.console(0)
        };
        let older =
            |w: &World| w.can().unwrap().into_iter().find(|s| matches!(s, Step::Older(0, 0, t, _) if *t == reads.2));
        // Main's is still in its store buffer, or the reader can have the older one.
        assert_eq!(ends(w.clone(), older(&w)), "seen 1, then 2\n", "{memory}");
        // A thread stands still when its stores are in memory.
        while !w.step(Step::Collect(0, 0, false)).unwrap() {
            let goes = w.can().unwrap().into_iter().find(|s| matches!(s, Step::Drain(..) | Step::Late(..)));
            w.must_step(goes.expect("a store of main's")).unwrap();
        }
        assert_eq!((older(&w), ends(w, None)), (None, "seen 3, then 4\n".into()), "{memory}");
    }
}

/// A long run makes more objects than the JVM's list of them may hold at once: a collection moves those that stay to its
/// front. Nothing of the program's tells: its steps, its output and every identity hash are those of a run whose list
/// only grows.
#[test]
fn a_collection_packs_the_list_of_objects_and_no_object_becomes_another() {
    let run = |floor: u32, most: u32| {
        let mut w = from_the_start(CLASSES, "HashesGoOn", Memory::plain());
        w.machines[0].set_arguments(&["40000".to_string()]);
        w.machines[0].set_collects(Collects::Asked);
        let Program::Jvm(j) = &mut w.machines[0].processes[0].program else { panic!() };
        (j.numbering.floor, j.numbering.most) = (floor, most);
        let mut w = start(w);
        let steps = w.run(&Run::default()).map_err(|stop| stop.0)?;
        let j = w.jvm(0, 0).unwrap();
        Ok::<_, String>((w.console(0), steps, j.next_serial().0, j.all_objects().count(), j.numbering.is_packed()))
    };
    let (said, steps, made, left, plain) = run(u32::MAX, u32::MAX).unwrap();
    assert!(said.starts_with("40000 rounds, sum "), "{said}");
    assert!(!plain);
    // No more than a third of what the run makes fits in the list at once.
    let (packed_said, packed_steps, packed_made, packed_left, packed) = run(64, made as u32 / 3).unwrap();
    assert_eq!((packed_said, packed_steps, packed_made, packed_left), (said, steps, made, left));
    assert!(packed);
    // And without the packing it stops there.
    let stopped = run(u32::MAX, made as u32 / 3).unwrap_err();
    assert_eq!(stopped, "more objects at once than their numbers can tell apart");
}

/// What was said of an object before the list was packed is said of the same one after it: the objects that the next
/// collection would clear, which one a script keeps, and where it is.
#[test]
fn an_object_is_named_the_same_after_the_list_is_packed() {
    let run = |floor: u32| {
        let mut w = from_the_start(CLASSES, "HashesGoOn", Memory::plain());
        w.machines[0].set_arguments(&["40000".to_string()]);
        w.machines[0].set_collects(Collects::Always);
        let Program::Jvm(j) = &mut w.machines[0].processes[0].program else { panic!() };
        j.numbering.floor = floor;
        let mut w = start(w);
        // After some of the program's own collections, and before its next.
        w.run(&Run { most: 6_000_000, ..Run::default() }).unwrap();
        let would_go = w.machines[0].processes[0].gc_candidates(false);
        let weak = would_go.iter().find(|g| w.jvm(0, 0).unwrap().class_of_object(g.object) == Some("java/lang/Object"));
        let weak = *weak.expect("the one that only a weak reference has");
        w.must_step(Step::Keep(0, 0, weak.object)).unwrap();
        w.must_step(Step::Collect(0, 0, false)).unwrap();
        let j = w.jvm(0, 0).unwrap();
        let (kept, is_packed) = (j.place_of_object(weak.object), j.numbering.is_packed());
        let (places, there) = (j.places(), j.all_objects().count());
        // Kept for that one collection: the program's next clears it.
        let stopped = w.run(&Run::default()).map(|_| w.console(0)).map_err(|stop| stop.0);
        (would_go, kept, stopped, is_packed, places, there)
    };
    let (would_go, kept, stopped, is_packed, places, there) = run(u32::MAX);
    assert!(kept.is_some() && !is_packed && places > 5 * there, "{kept:?} {places} {there}");
    assert!(stopped.as_ref().is_ok_and(|said| said.starts_with("40000 rounds")), "{stopped:?}");
    let packed = run(64);
    assert!(packed.3 && packed.4 < 2 * there + 64, "{} {there}", packed.4);
    assert_eq!((packed.0, packed.1, packed.2, packed.5), (would_go, kept, stopped, there));
}

/// What a run notes of objects to find races is of the same objects after the list is packed: the races are the same,
/// and so is what is dropped of objects that have gone.
#[test]
fn the_races_of_a_run_are_the_same_when_the_list_is_packed() {
    let run = |floor: u32| {
        let mut w = from_the_start(CLASSES, "HashesGoOn", Memory::named("x86").unwrap());
        w.machines[0].set_arguments(&["11000".to_string()]);
        w.machines[0].set_collects(Collects::Asked);
        let Program::Jvm(j) = &mut w.machines[0].processes[0].program else { panic!() };
        j.numbering.floor = floor;
        let mut w = start(w);
        w.detect_races(true);
        let mut swept = vec![];
        while w.run(&Run { most: 400_000, ..Run::default() }).unwrap().0 == determino::drive::Ended::Long {
            swept.push(w.sweep_races());
        }
        let races: Vec<String> = w.races().iter().map(|r| format!("{r:?}")).collect();
        (w.console(0), races, swept, w.jvm(0, 0).unwrap().numbering.is_packed())
    };
    let (said, races, swept, is_packed) = run(u32::MAX);
    assert!(said.starts_with("11000 rounds") && !races.is_empty() && !is_packed, "{said} {races:?}");
    assert!(swept.iter().any(|(before, after)| after < before), "{swept:?}");
    assert_eq!(run(64), (said, races, swept, true));
}
