//! Back in time: what is before is found by doing it again, and is the same.

use determino::drive::change::Given;
use determino::drive::history::file::Line;
use determino::drive::history::History;
use determino::drive::{java_machine, started, Who};
use determino::drive::{Ended, Point, Run, Value};
use determino::memory::Memory;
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
        h.run(&Run { most, turn, ..Run::default() }).unwrap();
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

    assert!(h.on_to(&at(16)).unwrap().is_some());
    assert!(h.step_back(MAIN).unwrap());
    let (_, before) = line(&h).unwrap();
    assert_ne!(line(&h), Some(("main".into(), 16)), "within the call of line 15, {before}");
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
    h.run(&Run { most: 5000, turn: 7, ..Run::default() }).unwrap();
    let at = h.address_of_static((0, 0), "Buffers.y").unwrap();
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
    assert!(again.redo().unwrap() && *again.world() == end);
    let lines: Vec<String> = again.script().iter().map(Line::to_string).collect();
    assert!(lines[0].starts_with("run ") && lines[0].ends_with(" turn 7"), "{lines:?}");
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

#[test]
fn a_run_as_a_line_is_the_same_run() {
    for line in [
        "run 12",
        "run 12 turn 3 time 0 hold 0/0/1 0/1/2 only 1/0/0 no-arrivals no-disk",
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
        "run 3 turn 0",
        "run 3 hold 0/0",
        "run 3 hold-named",
        "run 3 hold-named %",
        "run 3 faster",
    ] {
        assert!(wrong.parse::<Line>().is_err(), "{wrong}");
    }
}
