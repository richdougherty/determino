//! Expressions of Java's, evaluated on a thread that stands still.

use determino::drive::change::Given;
use determino::drive::evaluate::Evaluated;
use determino::drive::{java_machine, started, Ended, HeapObject, Point, Run, Value, Who};
use determino::memory::Memory;
use determino::world::World;
use std::path::Path;

const MAIN: Who = (0, 0, 0);

fn guest(main: &str, memory: &str) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    w.add(started(java_machine("m0", Memory::named(memory).unwrap(), &classes, main).unwrap()).unwrap());
    w
}

fn runs_to(w: &mut World, who: Who, point: Point) {
    let ended = w.run(&Run { points: vec![(vec![who], point)], ..Run::default() }).unwrap().0;
    assert_eq!(ended, Ended::At(who, 0));
}

/// In `here`, that `stands` called: the call 1 has the locals.
fn stands() -> World {
    let mut w = guest("Evaluates", "plain");
    runs_to(&mut w, MAIN, Point::Method("Evaluates.here".into()));
    w
}

/// `type value`, a String's in quotes, and an object without its address; or why not.
fn told(w: &mut World, who: Who, call: usize, text: &str) -> String {
    match w.evaluate(who, call, text, &[]) {
        Err(e) => e,
        Ok(Evaluated { type_name, value }) => match value {
            Value::Truth(b) => format!("{type_name} {b}"),
            Value::Char(c) => format!("{type_name} {}", String::from_utf16_lossy(&[c])),
            Value::Whole(n) => format!("{type_name} {n}"),
            Value::Float(f) => format!("{type_name} {f}"),
            Value::Reference(0) => type_name,
            Value::Reference(r) => match w.heap_object((who.0, who.1), r, 0..usize::MAX) {
                Some(HeapObject::Text(t)) => format!("{type_name} {t:?}"),
                _ => type_name,
            },
        },
    }
}

fn all(w: &World, call: usize, cases: &[(&str, &str)]) {
    for (text, wanted) in cases {
        assert_eq!(told(&mut w.clone(), MAIN, call, text), *wanted, "{text}");
    }
}

#[test]
fn numbers_are_as_in_java() {
    all(
        &stands(),
        1,
        &[
            ("7 / 2", "int 3"),
            ("-7 % 3", "int -1"),
            ("7 / 2.0", "double 3.5"),
            ("2147483647 + 1", "int -2147483648"),
            ("2147483647 + 1L", "long 2147483648"),
            ("-2147483648", "int -2147483648"),
            ("-1 >>> 28", "int 15"),
            ("-1L >>> 60", "long 15"),
            ("1 << 33", "int 2"),
            ("(byte) 200", "byte -56"),
            ("(int) 1e20", "int 2147483647"),
            ("(char) ('a' + 1)", "char b"),
            ("'a' + 1", "int 98"),
            ("1.5f + 1", "float 2.5"),
            ("0.1 + 0.2 == 0.3", "boolean false"),
            ("~5 & 0xff ^ 3", "int 249"),
            ("1 / 0", "java.lang.ArithmeticException: / by zero"),
            ("1 / 0.0", "double inf"),
            ("true ^ false", "boolean true"),
            ("1 < 2 ? 'y' : 'n'", "char y"),
            ("!1", "! cannot be applied to int"),
            ("1 + true", "+ cannot be applied to int and boolean"),
        ],
    );
}

#[test]
fn names_are_locals_and_fields() {
    all(
        &stands(),
        1,
        &[
            ("n", "int 5"),
            ("n * 2 + count", "int 17"),
            ("this.count", "int 7"),
            ("wide", "long 1099511627776"),
            ("small", "byte -3"),
            ("letter", "char q"),
            ("half", "float 0.5"),
            ("name", "java.lang.String \"till\""),
            ("none", "null"),
            ("none == null && next != null", "boolean true"),
            ("next.own", "int 11"),
            ("next.next.own", "java.lang.NullPointerException: own of null"),
            ("numbers.length", "int 3"),
            ("numbers[1] + numbers[n - 3]", "int 5"),
            ("numbers[3]", "java.lang.ArrayIndexOutOfBoundsException: Index 3 out of bounds for length 3"),
            ("calls", "int 1"),
            ("Evaluates.calls", "int 1"),
            ("Integer.MAX_VALUE", "int 2147483647"),
            ("java.lang.Integer.MAX_VALUE", "int 2147483647"),
            ("next instanceof Special", "boolean true"),
            ("this instanceof Evaluates.Special", "boolean false"),
            ("(Object) numbers instanceof int[]", "boolean true"),
            ("((Special) next).own", "int 11"),
            ("(Special) this", "java.lang.ClassCastException: class Evaluates cannot be cast to class Special"),
            ("missing", "cannot find symbol: missing"),
            ("no.such.Thing", "cannot find symbol: no.such.Thing"),
            ("n.x", "int is not an object"),
            ("next.missing", "Evaluates$Special has no field missing"),
            ("Evaluates.count", "Evaluates has no static field count"),
            ("n = 3", "=: assignments aren't supported"),
        ],
    );
}

#[test]
fn methods_are_chosen_as_java_does() {
    all(
        &stands(),
        1,
        &[
            ("who()", "java.lang.String \"plain\""),
            ("next.who()", "java.lang.String \"special\""),
            ("adds(3) + count", "int 20"),
            ("which(\"a\")", "java.lang.String \"String\""),
            ("which(this)", "java.lang.String \"Object\""),
            ("which(1)", "java.lang.String \"long\""),
            ("Evaluates.which(Integer.valueOf(1))", "java.lang.String \"Integer\""),
            ("which(1.5)", "java.lang.String \"Object\""),
            ("list.size()", "int 2"),
            ("list.get(1).length()", "int 2"),
            ("list.contains(\"b\" + \"c\")", "boolean true"),
            ("map.get(\"one\") + 1", "int 2"),
            ("map.get(\"two\") == null", "boolean true"),
            ("name.equals(\"till\")", "boolean true"),
            ("name == \"till\"", "boolean true"),
            ("\"n=\" + n + ' ' + third + none + list", "java.lang.String \"n=5 0.3333333333333333null[a, bc]\""),
            ("String.format(\"%s-%s\", n, name)", "java.lang.String \"5-till\""),
            ("new Evaluates().adds(1)", "int 8"),
            ("new StringBuilder(name).reverse().toString()", "java.lang.String \"llit\""),
            ("Arrays.toString(numbers)", "java.lang.String \"[3, 1, 4]\""),
            ("java.util.Objects.hash(1, 2)", "int 994"),
            ("Math.max(n, 9L)", "long 9"),
            ("nothing()", "void"),
            ("fails(n)", "java.lang.IllegalStateException: no 5"),
            ("adds()", "no overload of Evaluates.adds takes ()"),
            ("adds(1L)", "no overload of Evaluates.adds takes (long)"),
            ("missing(1)", "cannot find method missing"),
            ("Evaluates.who()", "Evaluates.who isn't static"),
            ("n.who()", "int has no methods"),
            ("none.length()", "java.lang.NullPointerException: length() of null"),
        ],
    );
}

#[test]
fn an_inner_class_sees_what_is_around_it() {
    let mut w = stands();
    w.step(determino::world::Step::Thread(0, 0, 0)).unwrap();
    runs_to(&mut w, MAIN, Point::Method("Evaluates.here".into()));
    all(
        &w,
        1,
        &[
            ("depth", "int 2"),
            ("count + depth", "int 9"),
            ("who()", "java.lang.String \"plain\""),
            ("Evaluates.this.count", "int 7"),
        ],
    );
}

/// What was done to find a value stays, and what couldn't be found has done nothing.
#[test]
fn the_world_is_as_the_methods_left_it_or_as_before() {
    let mut w = stands();
    let before = w.clone();
    assert_eq!(told(&mut w, MAIN, 1, "count + n"), "int 12");
    assert_eq!(told(&mut w, MAIN, 1, "adds(1) + fails(2)"), "java.lang.IllegalStateException: no 2");
    assert!(w == before);
    assert_eq!(told(&mut w, MAIN, 1, "adds(1)"), "int 8");
    assert_eq!(told(&mut w, MAIN, 1, "count"), "int 8");
    // And the thread goes on from where it stood.
    let ended = w.run(&Run::default()).unwrap().0;
    assert_eq!((ended, &*w.console(0)), (Ended::Rests, "8 2\n"));
}

/// Only the thread itself goes on: for a lock that another has, the call has no end.
#[test]
fn a_call_that_needs_another_thread_is_told_of() {
    let mut w = guest("Evaluates", "plain");
    let holds = (0, 0, 1);
    runs_to(&mut w, holds, Point::Place("Evaluates.held".into(), "store".into()));
    let before = w.clone();
    let found = told(&mut w, holds, 0, "locks()");
    assert_eq!(found, "int 1");
    w = before.clone();
    let found = told(&mut w, MAIN, 0, "Evaluates.locks()");
    assert!(found.starts_with("Evaluates.locks did not return while other threads were suspended: BLOCKED"), "{found}");
    assert!(found.ends_with(", owner holds"), "{found}");
    assert!(w == before, "{found}");
}

#[test]
fn a_thread_reads_its_own_store_that_waits() {
    let mut w = guest("Buffers", "x86");
    let (a, b) = ((0, 0, 1), (0, 0, 2));
    let at = |f: &str, how: &str| Point::Place(format!("Buffers.{f}"), how.into());
    let points = vec![(vec![a], at("x", "store"))];
    w.run(&Run { points, ..Run::default() }).unwrap();
    w.run(&Run { points: vec![(vec![b], at("y", "store"))], hold: vec![a], ..Run::default() }).unwrap();
    w.must_step(determino::world::Step::Thread(0, 0, 1)).unwrap();
    assert_eq!(told(&mut w, a, 0, "x"), "int 1");
    assert_eq!(told(&mut w, b, 0, "x"), "int 0");
}

#[test]
fn names_can_be_given() {
    let mut w = stands();
    let names =
        [("hits".to_string(), Given::Value(Value::Whole(3))), ("thread".to_string(), Given::Text("main".into()))];
    let found = w.evaluate(MAIN, 1, "hits > 2 && thread == \"main\" && n == 5", &names).unwrap();
    assert_eq!(found.value, Value::Truth(true));
}
