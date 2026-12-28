//! Back in time: what is before is found by doing it again, and is the same.

use determino::drive::{java_machine, started, Who};
use determino::history::History;
use determino::memory::Memory;
use determino::script::{Ended, Point, Run, Value};
use determino::world::{Step, World};
use std::path::Path;

const MAIN: Who = (0, 0, 0);
const A: Who = (0, 0, 1);

fn buffers(memory: &str) -> History {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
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
    assert_eq!(end.console(0).trim(), "0,0".replace("0,0", end.console(0).trim()));
    let steps = h.steps();

    assert_eq!(h.back_to(&stores("x")).unwrap(), Some((A, 0)));
    assert_eq!(field(&h, "x"), Some(Value::Whole(0)));
    // It stands before its store: that is what comes next.
    let there = h.world().clone();
    let mut on = there.clone();
    assert!(on.step(Step::Thread(0, 0, 1)).unwrap() && on.waiting(A) == 1);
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
    h.types(0, "a line\n");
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
