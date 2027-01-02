//! Back in time: what is before is found by doing it again, and is the same.

use determino::drive::change::Given;
use determino::drive::history::file::Line;
use determino::drive::history::History;
use determino::drive::profile::Profile;
use determino::drive::timeline::Did;
use determino::drive::{java_machine, started, toy_machine, By, Who};
use determino::drive::{Ended, Point, Policy, Run, StepScope, Stood, Value};
use determino::memory::Memory;
use determino::os::Machine;
use determino::world::{Step, World};
use std::path::Path;

const MAIN: Who = (0, 0, 0);
const A: Who = (0, 0, 1);

fn buffers(memory: &str) -> History {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    w.add(started(java_machine("m0", Memory::named(memory).unwrap(), &classes, "Buffers").unwrap()).unwrap());
    History::new(w)
}

fn stores(field: &str) -> Vec<(Vec<Who>, Point)> {
    vec![(vec![], Point::Place(format!("Buffers.{field}"), "store".into()))]
}

fn field(h: &History, name: &str) -> Option<Value> {
    h.world().static_field((0, 0), &format!("Buffers.{name}"))
}

#[test]
fn who_wrote_a_field_is_found_by_going_back() {
    let mut h = buffers("x86");
    let begin = h.world().clone();
    // In several runs, with turns of all lengths.
    for (most, turn) in [(100, 7), (1000, 3), (u64::MAX, 50)] {
        h.run(&Run { most, policy: Policy::with_quantum(turn), ..Run::default() }).unwrap();
    }
    let end = h.world().clone();
    let steps = h.steps();

    assert_eq!(h.back_to(&stores("x")).unwrap(), Some((A, 0)));
    assert_eq!(field(&h, "x"), Some(Value::Whole(0)));
    // It stands before its store: that is what comes next.
    let there = h.world().clone();
    let mut on = there.clone();
    assert!(on.step(Step::Thread(0, 0, 1)).unwrap() && on.pending_store_count(A) == 1);
    // There was only one.
    assert_eq!(h.back_to(&stores("x")).unwrap(), None);
    assert!(*h.world() == there);

    // On again to what came next, and to the end, which is the same one.
    assert!(h.on_to(&stores("ra")).unwrap().is_some_and(|f| f.0 == A));
    assert_eq!(h.on_to(&stores("nothing")).unwrap(), None);
    assert!(*h.world() == end && h.steps() == steps);

    h.back_by(u64::MAX).unwrap();
    assert!(*h.world() == begin && h.steps() == 0);
}

#[test]
fn a_step_that_is_done_again_keeps_what_comes_after_it() {
    let mut h = buffers("x86");
    h.run(&Run { most: 1000, ..Run::default() }).unwrap();
    let main = Step::Thread(0, 0, 0);
    for _ in 0..3 {
        assert!(h.step(main).unwrap());
    }
    let (end, steps) = (h.world().clone(), h.steps());
    h.back_by(3).unwrap();
    for _ in 0..2 {
        assert!(h.step(main).unwrap());
    }
    assert!(h.redo().unwrap() && *h.world() == end && h.steps() == steps);
    // The last one, too: then nothing is ahead, and going on from there is recorded as always.
    h.back_by(1).unwrap();
    assert!(h.step(main).unwrap() && *h.world() == end && !h.redo().unwrap());
    assert!(h.step(main).unwrap() && h.steps() == steps + 1);
    // Another step begins another run.
    h.back_by(2).unwrap();
    h.step(Step::Tick(0, 1)).unwrap();
    assert!(!h.redo().unwrap() && h.steps() == steps);
}

/// Others go on while a thread stands at a point, and it goes on much later: it came there once, and that is where going back leads.
#[test]
fn a_thread_that_stands_at_a_point_is_not_there_anew_when_it_goes_on() {
    let mut h = buffers("x86");
    let x = stores("x");
    assert!(matches!(h.run(&Run { points: x.clone(), ..Run::default() }).unwrap().0, Ended::At(A, 0)));
    let came = h.steps();
    h.run(&Run { only: vec![MAIN], time: 0, ..Run::default() }).unwrap();
    h.run(&Run::default()).unwrap();
    assert_eq!(h.back_to(&x).unwrap(), Some((A, 0)));
    assert_eq!(h.steps(), came);
    assert_eq!(h.back_to(&x).unwrap(), None);
    assert_eq!(h.steps(), came);
    assert_eq!(h.on_to(&x).unwrap(), None);
}

/// Where a run stopped is come back to like any other place, however many runs there were.
#[test]
fn going_back_finds_where_runs_stopped() {
    let mut h = buffers("x86");
    let points: Vec<_> = ["x", "ra"].iter().flat_map(|f| stores(f)).collect();
    let (mut stops, mut past) = (vec![], Stood::new());
    while let (Ended::At(who, _), _) = h.run(&Run { points: points.clone(), past, ..Run::default() }).unwrap() {
        stops.push((h.steps(), who));
        past = h.told_at(&[who]);
    }
    assert_eq!(stops.len(), 2);
    let mut back = vec![];
    while let Some((who, _)) = h.back_to(&points).unwrap() {
        back.push((h.steps(), who));
    }
    back.reverse();
    assert_eq!(back, stops);
}

#[test]
fn one_pass_finds_what_going_on_from_each_to_the_next_finds() {
    let mut h = buffers("x86");
    for (most, turn) in [(100, 7), (1000, 3), (u64::MAX, 50)] {
        h.run(&Run { most, policy: Policy::with_quantum(turn), ..Run::default() }).unwrap();
    }
    h.back_by(u64::MAX).unwrap();
    let points: Vec<_> = ["x", "y", "ra", "rb"].iter().flat_map(|f| stores(f)).collect();
    let mut passed = vec![];
    let mut tells = |world: &World, who: Who, point, steps| passed.push((steps, who, point, world.calls(who)[0].line));
    h.for_each_hit(&points, &mut tells).unwrap();
    assert_eq!(h.steps(), 0);

    let mut found = vec![];
    while let Some((who, point)) = h.on_to(&points).unwrap() {
        found.push((h.steps(), who, point, h.world().calls(who)[0].line));
    }
    assert!(found.len() >= 4);
    assert_eq!(passed, found);
}

#[test]
fn who_still_stands_at_a_point_when_the_next_run_begins_is_told_of_once() {
    let mut h = buffers("x86");
    // A run ends as its thread comes to the store; the next is another one's, and then it goes on.
    assert!(matches!(h.run(&Run { points: stores("x"), ..Run::default() }).unwrap().0, Ended::At(A, 0)));
    h.run(&Run { only: vec![MAIN], time: 0, ..Run::default() }).unwrap();
    assert!(h.step(Step::Thread(0, 0, 1)).unwrap());
    h.run(&Run::default()).unwrap();
    h.back_by(u64::MAX).unwrap();
    let mut n = 0;
    h.for_each_hit(&stores("x"), &mut |_, _, _, _| n += 1).unwrap();
    assert_eq!(n, 1);
}

#[test]
fn what_was_not_noted_is_noted_by_doing_it_again() {
    let mut h = buffers("x86");
    let mut watched = h.world().clone();
    let notes = |w: &mut World| {
        w.detect_races(true);
        w.observe(true);
    };
    notes(&mut watched);
    for (most, turn) in [(1000, 3), (u64::MAX, 50)] {
        let run = Run { most, policy: Policy::with_quantum(turn), ..Run::default() };
        h.run(&run).unwrap();
        watched.run(&run).unwrap();
    }
    assert!(h.races().is_empty() && !watched.races().is_empty());
    let mut again = h.replay_with(notes).unwrap();
    assert!(again == *h.world());
    assert_eq!(again.races(), watched.races());
    let x = h.address_of_static((0, 0), "Buffers.x").unwrap();
    assert!(again.origin((0, 0), x).is_some() && again.origin((0, 0), x) == watched.origin((0, 0), x));

    // A change by hand can't be done again: what was noted before it stays, and nobody else has stored the value.
    h.change((0, 0), x, Given::Value(Value::Whole(5))).unwrap();
    again = h.replay_with(notes).unwrap();
    assert!(again == *h.world());
    assert_eq!(again.races(), watched.races());
    watched.change((0, 0), x, Given::Value(Value::Whole(5))).unwrap();
    let steps = h.steps_done();
    for w in [&again, &watched] {
        let by = w.origin((0, 0), x).unwrap();
        assert_eq!((by, by.origin(), by.step()), (By::Hand(steps), None, steps));
        assert_eq!(w.by_shown(by), format!("the debugger or a script, after step {steps}"));
    }
    let y = h.address_of_static((0, 0), "Buffers.y").unwrap();
    assert!(again.origin((0, 0), y).is_some_and(|by| by.origin().is_some()));
}

#[test]
fn observed_afterwards_from_one_place_to_the_next_is_as_observed_all_along() {
    let mut late = buffers("x86");
    let mut early = late.clone();
    early.observe(true);
    // The class is there when a thread stands before its store.
    for h in [&mut late, &mut early] {
        assert!(matches!(h.run(&Run { points: stores("x"), ..Run::default() }).unwrap().0, Ended::At(A, _)));
    }
    let x = late.address_of_static((0, 0), "Buffers.x").unwrap();
    let mut known = 0;
    // On by runs and by steps, back into the middle of them, on from there another way, and a change by hand.
    for (n, (steps, back)) in [(0u64, 0u64), (0, 300), (7, 0), (3, 2), (0, 5), (9, 0), (0, 1), (0, 500), (4, 0), (0, 0)]
        .into_iter()
        .enumerate()
    {
        for h in [&mut late, &mut early] {
            h.back_by(back).unwrap();
            for _ in 0..steps {
                assert!(h.step(Step::Thread(0, 0, 1)).unwrap() || h.step(Step::Thread(0, 0, 0)).unwrap());
            }
            if n % 3 == 0 {
                h.run(&Run { most: 400, policy: Policy::with_quantum(3 + n as u64), ..Run::default() }).unwrap();
            }
            if n == 6 {
                h.change((0, 0), x, Given::Value(Value::Whole(5))).unwrap();
            }
        }
        // Not asked each time.
        if n % 4 == 3 {
            continue;
        }
        let found = late.observed().unwrap();
        assert!(!late.is_observed() && found == *late.world() && found == *early.world());
        for p in ["x", "y", "ra", "rb"] {
            let at = late.address_of_static((0, 0), &format!("Buffers.{p}")).unwrap();
            assert_eq!(found.origin((0, 0), at), early.origin((0, 0), at), "{p} after {n}");
            known += found.origin((0, 0), at).is_some() as u32;
        }
    }
    assert!(known > 0);
}

#[test]
fn a_thread_goes_back_by_lines_and_by_steps() {
    let mut h = buffers("plain");
    let line = |h: &History| h.world().calls(MAIN).first().map(|c| (c.method.clone(), c.line.unwrap_or(0)));
    let at = |n| vec![(vec![MAIN], Point::Line("Buffers.main".into(), n))];
    h.run(&Run { points: at(18), ..Run::default() }).unwrap();
    assert_eq!(line(&h), Some(("main".into(), 18)));
    for n in [17, 16, 15, 11, 7] {
        assert!(h.line_back(MAIN).unwrap());
        assert_eq!(line(&h), Some(("main".into(), n)), "over the calls in between");
    }
    let there = h.world().clone();
    assert!(!h.line_back(MAIN).unwrap() && *h.world() == there);

    // Into them: from the line after a call to the last line that began in it, or not in classes that are left out.
    assert!(h.on_to(&at(16)).unwrap().is_some());
    let here = h.world().clone();
    assert!(h.line_back_into(MAIN, vec![]).unwrap());
    assert_eq!(h.world().calls(MAIN)[0].method, "start");
    assert!(h.line_on(MAIN, StepScope::Into, vec![]).unwrap() && *h.world() == here);
    assert!(h.line_back_into(MAIN, vec!["java.*".into()]).unwrap());
    assert_eq!(line(&h), Some(("main".into(), 15)));

    assert!(h.on_to(&at(16)).unwrap().is_some());
    assert!(h.step_back(MAIN).unwrap());
    let (_, before) = line(&h).unwrap();
    assert_ne!(line(&h), Some(("main".into(), 16)), "within the call of line 15, {before}");

    // Out of the calls, to where each was made. The JVM's own call of main is left.
    let calls = |h: &History| h.world().calls(MAIN).iter().map(|c| (c.method.clone(), c.bytecode)).collect::<Vec<_>>();
    assert!(calls(&h).len() > 2);
    while calls(&h).len() > 2 {
        let before = calls(&h);
        assert!(h.call_back(MAIN).unwrap());
        assert_eq!(calls(&h), before[1..]);
    }
    assert_eq!(line(&h), Some(("main".into(), 15)));
    let there = h.world().clone();
    assert!(!h.call_back(MAIN).unwrap() && *h.world() == there, "no method called main");
}

#[test]
fn what_was_done_by_hand_is_undone_and_done_again() {
    let mut h = buffers("x86");
    let begins = vec![(vec![], Point::Begins(String::new()))];
    let to =
        |h: &mut History| matches!(h.run(&Run { points: begins.clone(), ..Run::default() }), Ok((Ended::At(..), _)));
    assert!(to(&mut h));
    let was = h.world().clone();
    // The main thread waits for these two.
    let begun: Vec<_> = h.threads().into_iter().filter(|t| h.can_go(*t).unwrap()).collect();
    let [a, b] = begun[..] else { panic!("{begun:?}") };
    assert!(h.step(Step::Thread(a.0, a.1, a.2)).unwrap());
    let one = h.world().clone();
    assert!(h.step(Step::Thread(b.0, b.1, b.2)).unwrap() && !h.step(Step::Drain(b.0, b.1, b.2)).unwrap());
    h.type_text(0, "a line\n");
    let after = h.world().clone();
    h.back_by(2).unwrap();
    assert!(*h.world() == one);
    // The rest of the steps, then what was typed.
    assert!(h.redo().unwrap() && *h.world() != after);
    assert!(h.redo().unwrap() && *h.world() == after && !h.redo().unwrap());
    assert!(h.undo().unwrap() && h.undo().unwrap() && *h.world() == was);
    // Something else than before: what was ahead is gone.
    h.run(&Run { hold: vec![MAIN], most: 10, ..Run::default() }).unwrap();
    assert!(!h.redo().unwrap());
}

/// Runs, steps, a change by hand, and a place in the middle of a run that was gone back to.
#[test]
fn a_history_is_the_same_after_a_file() {
    let mut h = buffers("x86");
    h.run(&Run { most: 20_000, policy: Policy::with_quantum(7), ..Run::default() }).unwrap();
    let at = h.address_of_static((0, 0), "Buffers.ra").unwrap();
    h.back_to(&stores("x")).unwrap();
    assert!(h.step(Step::Thread(0, 0, 1)).unwrap() && h.step(Step::Drain(0, 0, 1)).unwrap());
    h.change((0, 0), at, Given::Value(Value::Whole(9))).unwrap();
    h.run(&Run { hold: vec![A], ..Run::default() }).unwrap();
    let end = h.world().clone();
    h.back_by(3).unwrap();

    let file = std::env::temp_dir().join(format!("determino-session-{}", std::process::id()));
    h.save(&file).unwrap();
    let mut again = History::load(&file).unwrap();
    std::fs::remove_file(&file).unwrap();
    assert!(*again.world() == *h.world() && again.steps() == h.steps());
    let by = again.observed().unwrap().origin((0, 0), at).unwrap();
    assert!(matches!(by, By::Hand(_)) && h.observed().unwrap().origin((0, 0), at) == Some(by));
    assert!(again.redo().unwrap() && *again.world() == end);
    let lines: Vec<String> = again.script().iter().map(Line::to_string).collect();
    assert!(lines[0].starts_with("run ") && lines[0].ends_with(" quantum=7"), "{lines:?}");
    assert_eq!(&lines[1..4], ["0/0/1", "drain 0/0/1", "changed"]);
    assert!(lines[4].ends_with(" hold 0/0/1"), "{lines:?}");
    // As far as the change it can be done without the file, too.
    let script: Vec<Line> = lines[..3].iter().map(|l| l.parse().unwrap()).collect();
    let mut other = buffers("x86");
    other.run_script(&script).unwrap();
    assert!(again.undo().unwrap() && again.undo().unwrap() && *again.world() == *other.world());
    let why = other.run_script(&["drain 0/0/1".parse().unwrap()]).unwrap_err().0;
    assert_eq!(why, "line 1, drain 0/0/1: this can't happen now");
}

/// It waits by the clock again and again, and a run goes on with that only if it was asked to look for something there.
#[test]
fn a_run_for_an_idle_cleaner_can_be_done_again() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::plain(), &classes, "Midway").unwrap();
    m.set_arguments(&["over".into()]);
    let mut w = World::default();
    w.add(started(m).unwrap());
    let mut h = History::new(w);
    while h.world().machines[0].processes[0].threads.ever() == 1 {
        h.run(&Run { most: 1_000, ..Run::default() }).unwrap();
    }
    let most = 50_000;
    let alone = Run { hold: vec![MAIN], most, ..Run::default() };
    let never = (vec![A], Point::Place("Midway.nothing".into(), "store".into()));
    let (ended, steps) = h.run(&Run { points: vec![never], ..alone.clone() }).unwrap();
    assert!(ended == Ended::Long && steps == most, "{ended:?} {steps}");
    let end = h.world().clone();
    assert!(h.undo().unwrap() && h.redo().unwrap() && *h.world() == end);
    let line = h.script().last().unwrap().to_string();
    assert!(line.ends_with(" for 0/0/1"), "{line}");
    assert!(h.undo().unwrap());
    h.run_script(&[line.parse().unwrap()]).unwrap();
    assert!(*h.world() == end);
    assert_eq!(h.run(&alone).unwrap().0, Ended::Rests);
}

#[test]
fn a_run_as_a_line_is_the_same_run() {
    for line in [
        "run 12",
        "run 12 quantum=3 time 0 hold 0/0/1 0/1/2 only 1/0/0 no-arrivals no-disk",
        "run 12 for 0/0/3 0/0/7",
        "run 12 only 1/0/0 hold-named pool-* hold-named 100%25;%20;sure",
        "drain 0/0/1",
        "changed",
    ] {
        assert_eq!(line.parse::<Line>().unwrap().to_string(), line);
    }
    for wrong in [
        "run",
        "run x",
        "run 3 hold",
        "run 3 quantum=0",
        "run 3 hold 0/0",
        "run 3 hold-named",
        "run 3 hold-named %4",
        "run 3 faster",
    ] {
        assert!(wrong.parse::<Line>().is_err(), "{wrong}");
    }
}

/// What a run keeps to find races follows the objects that are still there, and not all that it ever made.
#[test]
fn the_accesses_to_objects_that_nobody_can_reach_are_dropped_and_the_races_stay() {
    let mut whole = buffers("x86").world().clone();
    whole.detect_races(true);
    let mut swept = whole.clone();
    let part = Run { most: 500, ..Run::default() };
    let mut dropped = 0;
    while whole.run(&part).unwrap().0 == Ended::Long {
        swept.run(&part).unwrap();
        let (before, after) = swept.sweep_races();
        dropped += before - after;
    }
    swept.run(&part).unwrap();
    assert!(!whole.races().is_empty());
    assert_eq!(whole.races(), swept.races());
    assert!(dropped > 100, "{dropped}");
}

#[test]
fn a_timeline_has_each_threads_turns_and_what_it_waited_for() {
    let mut h = buffers("x86");
    h.run(&Run { most: 100, policy: Policy::with_quantum(7), ..Run::default() }).unwrap();
    h.step(Step::Thread(0, 0, 0)).unwrap();
    h.run(&Run::default()).unwrap();
    let end = h.steps();
    h.back_by(5).unwrap();
    let here = h.world().clone();
    let lanes = h.timeline().unwrap();
    let report: serde_json::Value = serde_json::from_str(&h.report("timeline", "{}").unwrap()).unwrap();
    assert_eq!(report["threads"].as_array().unwrap().len(), lanes.len());
    assert!(*h.world() == here && h.steps() == end - 5);
    assert_eq!((lanes[0].who, lanes[0].name.as_deref()), (MAIN, Some("main")));
    let main: Vec<_> = lanes[0].spans.iter().map(|s| s.did.name()).collect();
    assert!(main.contains(&"RUNNING") && main.contains(&"WAITING"), "it joins the others: {main:?}");
    let mut ran = 0;
    for lane in &lanes {
        assert!(lane.spans.windows(2).all(|s| s[0].to == s[1].from && s[0].did != s[1].did), "{lane:?}");
        assert!(lane.spans.iter().all(|s| s.from < s.to && s.to <= end));
        ran += lane.spans.iter().filter(|s| s.did == Did::Ran).map(|s| s.to - s.from).sum::<u64>();
    }
    // One thread at a time, and little else than their steps.
    assert!(ran <= end && ran > end * 9 / 10, "{ran} of {end}");
}

/// The history takes in a change at its next step, or when it is asked for something.
#[test]
fn what_is_asked_right_after_a_change_by_hand_knows_of_it() {
    let mut h = buffers("x86");
    h.run(&Run { most: 100, ..Run::default() }).unwrap();
    let changed = |h: &mut History, pace| h.machines[0].counter.pace = pace;
    changed(&mut h, 10);
    assert!(!h.timeline().unwrap().is_empty());
    changed(&mut h, 20);
    assert!(!h.profile(1).unwrap().steps().is_empty());
    changed(&mut h, 30);
    let mut paces = vec![];
    h.for_each_hit(&[(vec![MAIN], Point::Any)], &mut |w, _, _, _| paces.push(w.machines[0].counter.pace)).unwrap();
    assert!(paces.iter().all(|p| *p == 30), "{paces:?}");
}

#[test]
fn a_profile_of_a_history_is_that_of_its_run() {
    let run = Run { policy: Policy::with_quantum(7), ..Run::default() };
    let (mut h, mut same) = (buffers("x86"), Profile::new(3));
    let mut world = h.world().clone();
    world.run_with(&run, Some(&mut same)).unwrap();
    h.run(&run).unwrap();
    assert_eq!(h.profile(3).unwrap().steps(), same.steps());

    // Steps on their own count as well, and with each looked at none is left out but those of no thread.
    let mut h = buffers("x86");
    for _ in 0..50 {
        h.step(Step::Thread(0, 0, 0)).unwrap();
    }
    h.run(&run).unwrap();
    let end = h.steps();
    h.back_by(5).unwrap();
    let here = h.world().clone();
    let all: u64 = h.profile(1).unwrap().steps().iter().map(|s| s.steps).sum();
    assert!(*h.world() == here && h.steps() == end - 5);
    assert!(all <= end && all > end * 9 / 10, "{all} of {end}");
}

#[test]
fn a_run_with_datagrams_that_were_polled_for_is_the_same_done_again() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let world = |does: &[&str]| {
        let mut w = World::default();
        for (i, what) in does.iter().enumerate() {
            let mut m = java_machine(&format!("m{i}"), Memory::plain(), &classes, "AsksInVain").unwrap();
            m.set_arguments(&[what.to_string()]);
            w.add(m);
        }
        w
    };
    // How many steps the program takes depends on the JDK, so that these runs may end anywhere in it.
    for first in [1, 200, 400] {
        // To the machine itself: each has come right behind its send, before the program asks.
        polled_for_done_again(world(&["receive"]), first, (0, "1 2 3\n"), 0);
        // From another machine: the answer comes to one that asks again and again and never waits.
        polled_for_done_again(world(&["answers", "far-asks"]), first, (1, "5\n"), 1);
    }
}

/// `says`: a machine, and what its console has at the end. `on_the_way`: how many datagrams travel when the program
/// begins to ask for one.
fn polled_for_done_again(w: World, first: u64, says: (u32, &str), on_the_way: usize) {
    let mut h = History::new(w);
    h.run(&Run { most: first, ..Run::default() }).unwrap();
    let asks = vec![(vec![], Point::Method("AsksInVain.next".into()))];
    assert!(matches!(h.run(&Run { points: asks, ..Run::default() }).unwrap().0, Ended::At(..)));
    assert_eq!(h.world().network.travelling.len(), on_the_way);
    // A run longer than a turn, and too short for the program to end.
    let run = Run { most: 600, policy: Policy::with_quantum(500), ..Run::default() };
    assert_eq!(h.run(&run).unwrap().0, Ended::Long);
    let there = h.world().clone();
    h.run(&Run::default()).unwrap();
    let end = h.world().clone();
    assert_eq!((end.console(says.0).as_str(), end.network.travelling.len()), (says.1, 0));
    assert!(h.undo().unwrap() && *h.world() == there);
    assert!(h.redo().unwrap() && *h.world() == end);

    let file = std::env::temp_dir().join(format!("determino-polls-{first}-{}-{}", says.0, std::process::id()));
    h.save(&file).unwrap();
    let mut again = History::load(&file).unwrap();
    std::fs::remove_file(&file).unwrap();
    assert!(*again.world() == end && again.undo().unwrap() && *again.world() == there);
}

/// A value that is changed by hand is no thread's access: no race is with it, and a load of it isn't stale.
#[test]
fn a_change_by_hand_is_no_access() {
    let mut h = buffers("plain");
    assert!(matches!(h.run(&Run { points: stores("x"), ..Run::default() }).unwrap().0, Ended::At(A, _)));
    assert!(h.step(Step::Thread(A.0, A.1, A.2)).unwrap());
    let x = h.address_of_static((0, 0), "Buffers.x").unwrap();
    h.change((0, 0), x, Given::Value(Value::Whole(5))).unwrap();
    h.run(&Run::default()).unwrap();
    let log = h.access_log(&[Point::Place("Buffers.x".into(), String::new())]).unwrap();
    let shown: Vec<_> = log.iter().map(|a| (a.kind, a.loaded.as_deref(), a.stored.as_deref(), a.is_stale)).collect();
    assert_eq!(shown, [("store", None, Some("1"), false), ("load", Some("5"), None, false)]);
    assert!(h.stale_loads().unwrap().iter().all(|l| l.name != "Buffers.x"));
    // The two threads race as they do without the change.
    let world = h.with_races(false).unwrap();
    let races: Vec<_> = world.races().iter().filter(|r| r.name == "Buffers.x").collect();
    assert_eq!(
        races.iter().map(|r| (r.first.op(), r.second.op(), r.times)).collect::<Vec<_>>(),
        [("store", "load", 1)]
    );
}

fn toy(memory: Memory, program: &str) -> World {
    let mut w = World::default();
    w.add(toy_machine("m", memory, program));
    w
}

/// At the fence, with three stores on their way.
fn three_stores() -> World {
    let mut w = toy(Memory::x86(), "store x1 1\nstore x2 2\nstore x3 3\nfence\nexit");
    assert!(w.run_until(MAIN, "fence").unwrap());
    w
}

/// So many steps of a run are its first ones, also where it does several for one reason.
#[test]
fn a_run_stops_after_each_number_of_steps() {
    let mut two = toy(Memory::plain(), "until 1000001000\nexit");
    two.add(Machine::new("other"));
    assert!(two.run_until(MAIN, "until").unwrap());
    for from in [three_stores(), two] {
        let mut whole = History::new(from.clone());
        let all = whole.run(&Run::default()).unwrap().1;
        assert!(all > 3);
        for n in 0..=all {
            let mut some = from.clone();
            assert_eq!(some.run(&Run { most: n, ..Run::default() }).unwrap().1, n);
            assert_eq!(some.steps_done() - from.steps_done(), n);
            whole.back_by(u64::MAX).unwrap();
            whole.on_by(n).unwrap();
            assert_eq!(whole.steps(), n);
            assert!(*whole.world() == some, "after {n} of {all}");
        }
    }
    let mut steps = three_stores();
    for left in [2, 1, 0] {
        steps.must_step(Step::Drain(0, 0, 0)).unwrap();
        let mut run = three_stores();
        run.run(&Run { most: 3 - left, ..Run::default() }).unwrap();
        assert_eq!(run.machines[0].processes[0].memory.waiting(0).len() as u64, left);
        assert!(run == steps);
    }
}

#[test]
fn a_change_that_fails_leaves_the_history_as_it_is() {
    let mut h = History::new(three_stores());
    h.step(Step::Drain(0, 0, 0)).unwrap();
    h.bookmark("later", "", None).unwrap();
    h.back_by(1).unwrap();
    assert!(h.force_return(MAIN, None).is_err());
    assert!(h.evaluate(MAIN, 0, "1 + 1", &[]).is_err());
    assert_eq!((h.steps(), h.bookmarks().len()), (0, 1));
    assert!(h.redo().unwrap());
}

#[test]
fn a_bookmark_is_between_two_changes_by_hand() {
    let mut h = History::new(three_stores());
    h.machines[0].counter.pace = 10;
    h.bookmark("first", "", None).unwrap();
    h.machines[0].counter.pace = 20;
    h.step(Step::Drain(0, 0, 0)).unwrap();
    assert!(h.go_to_bookmark("first").unwrap());
    assert_eq!(h.machines[0].counter.pace, 10);
}

/// Done step by step or by a run, each time that the text is printed is found, and nothing else that is printed.
#[test]
fn what_is_printed_is_found_however_the_steps_were_done() {
    for by_steps in [true, false] {
        let mut h = History::new(toy(Memory::plain(), "print ready\nprint done\nprint ready\nexit"));
        if by_steps {
            while h.step(Step::Thread(0, 0, 0)).unwrap() {}
        } else {
            h.run(&Run::default()).unwrap();
        }
        h.back_by(u64::MAX).unwrap();
        let points = vec![(vec![], Point::Says(None, "ready".into()))];
        let mut hits = vec![];
        h.for_each_hit(&points, &mut |w, _, _, _| hits.push(w.console(0).lines().count())).unwrap();
        assert_eq!(hits, [1, 3], "{by_steps}");
        for lines in [1, 3] {
            assert!(h.on_to(&points).unwrap().is_some());
            assert_eq!(h.console(0).lines().count(), lines);
        }
        assert!(h.on_to(&points).unwrap().is_none());
    }
}

#[test]
fn the_policy_stays_wherever_the_history_goes() {
    let mut h = History::new(three_stores());
    h.step(Step::Drain(0, 0, 0)).unwrap();
    h.set_policy(Policy::with_quantum(37));
    h.back_by(1).unwrap();
    assert_eq!(h.policy().quantum, 37);
    assert!(h.on_to(&[]).unwrap().is_none());
    assert_eq!((h.steps(), h.policy().quantum), (1, 37));
}

#[test]
fn a_session_is_read_in_pieces_of_any_size() {
    let mut h = History::new(three_stores());
    h.run(&Run { hold_named: vec![String::new()], ..Run::default() }).unwrap();
    let mut bytes = vec![];
    h.write(&mut bytes).unwrap();
    for size in [1, 8, 16, 4096] {
        let again = History::read(std::io::BufReader::with_capacity(size, &bytes[..]), "a file").unwrap();
        assert!(again.world() == h.world() && again.steps() == h.steps());
    }
    let error = History::read(&b"{\"determino\":\"0.1.0\",".to_vec()[..], "a file").map(|_| ()).unwrap_err();
    assert!(error.contains("written by determino 0.1.0,"), "{error}");
}
