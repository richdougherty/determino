//! Expressions of Java's, evaluated on a thread that stands still.

use determino::drive::change::Given;
use determino::drive::expressions::{Evaluated, Named};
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
        Ok(Evaluated { type_name, value, .. }) => match value {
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
    let wrong = mismatches(w, call, cases);
    assert!(wrong.is_empty(), "{wrong:#?}");
}

/// Each expression whose result isn't the one given, with what was found.
fn mismatches(w: &World, call: usize, cases: &[(&str, &str)]) -> Vec<String> {
    let found = cases.iter().map(|(text, wanted)| (text, told(&mut w.clone(), MAIN, call, text), wanted));
    found.filter(|(_, f, wanted)| f != *wanted).map(|(text, f, wanted)| format!("{text}: {f}, not {wanted}")).collect()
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
            ("!1", "The operator ! is undefined for the argument type(s) int"),
            ("1 + true", "The operator + is undefined for the argument type(s) int, boolean"),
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
            ("next.own", "own cannot be resolved or is not a field"),
            ("((Special) next.next).own", "java.lang.NullPointerException: Cannot read field \"own\" because \"this.next.next\" is null"),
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
            ("(Special) this", "java.lang.ClassCastException: class Evaluates cannot be cast to class Evaluates$Special (Evaluates and Evaluates$Special are in unnamed module of loader 'app')"),
            ("missing", "missing cannot be resolved to a variable"),
            ("no.such.Thing", "no cannot be resolved to a variable"),
            ("n.x", "The primitive type int of n does not have a field x"),
            ("next.missing", "missing cannot be resolved or is not a field"),
            ("Evaluates.count", "Cannot make a static reference to the non-static field Evaluates.count"),
            ("n = 3", "int 3"),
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
            ("adds()", "The method adds(int) in the type Evaluates is not applicable for the arguments ()"),
            ("adds(1L)", "The method adds(int) in the type Evaluates is not applicable for the arguments (long)"),
            ("missing(1)", "The method missing(int) is undefined for the type Evaluates"),
            (
                "Evaluates.who()",
                "Cannot make a static reference to the non-static method who() from the type Evaluates",
            ),
            ("n.who()", "Cannot invoke who() on the primitive type int"),
            (
                "none.length()",
                "java.lang.NullPointerException: Cannot invoke \"String.length()\" because \"this.none\" is null",
            ),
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
    assert!(found.starts_with("the expression did not end while other threads were suspended: BLOCKED"), "{found}");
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
    assert_eq!(told(&mut w.clone(), a, 0, "x + 0"), "int 1");
    assert_eq!(told(&mut w.clone(), b, 0, "x + 0"), "int 0");
}

#[test]
fn names_can_be_given() {
    let mut w = stands();
    let names =
        [("hits".to_string(), Given::Value(Value::Whole(3))), ("thread".to_string(), Given::Text("main".into()))]
            .map(|(name, v)| (name, Named::Value(v)));
    let found = w.evaluate(MAIN, 1, "hits > 2 && thread.equals(\"main\") && n == 5", &names).unwrap();
    assert_eq!(found.value, Value::Truth(true));
}

/// For a method whose class file names no variables.
#[test]
fn a_name_can_stand_for_a_slot() {
    let with = |w: &World, call: usize, slot: u16, descriptor: &str, text: &str| {
        let names = [("x".to_string(), Named::Slot(slot, descriptor.into()))];
        w.clone().evaluate(MAIN, call, text, &names).map(|e| (e.type_name, e.value))
    };
    // this, n, list, map
    let w = stands();
    let whole = |of: &str, n| Ok((of.to_string(), Value::Whole(n)));
    assert_eq!(with(&w, 1, 1, "I", "x"), whole("int", 5));
    assert_eq!(with(&w, 1, 1, "B", "x"), whole("byte", 5));
    assert_eq!(with(&w, 1, 1, "I", "x / 2 + n"), whole("int", 7));
    assert_eq!(
        with(&w, 1, 1, "S", "((Object) x).getClass() == Short.class"),
        Ok(("boolean".into(), Value::Truth(true)))
    );
    // The object itself, and no copy.
    assert_eq!(with(&w, 1, 2, "Ljava/util/List;", "x.size()"), whole("int", 2));
    assert_eq!(with(&w, 1, 2, "Ljava/util/List;", "x == list"), Ok(("boolean".into(), Value::Truth(true))));
    for object in ["Ljava/util/ArrayList;", "Ljava/lang/Object;", "Ljava/lang/Iterable;"] {
        assert!(with(&w, 1, 2, object, "x").is_ok(), "{object}");
    }
    for (slot, descriptor, wrong) in [
        (4, "I", "x: the call has 4 slots, and no I in slot 4"),
        (3, "J", "x: the call has 4 slots, and no J in slot 3"),
        (1, "Ljava/util/List;", "x: slot 1 holds no Ljava/util/List;"),
        (1, "Z", "x: slot 1 holds no Z"),
        (2, "Ljava/util/Map;", "x: slot 2 holds no Ljava/util/Map;"),
        (2, "[I", "x: slot 2 holds no [I"),
        (1, "int", "x: \"int\" is not the descriptor of a type, such as I or Ljava/lang/String;"),
        (1, "", "x: \"\" is not the descriptor of a type, such as I or Ljava/lang/String;"),
    ] {
        assert_eq!(with(&w, 1, slot, descriptor, "x"), Err(wrong.to_string()));
        assert_eq!(with(&w, 1, slot, descriptor, "1 + 1"), Err(wrong.to_string()));
    }
    // A method of the JDK's. A double and a long take two slots.
    let mut w = guest("Evaluates", "plain");
    runs_to(&mut w, MAIN, Point::Method("java.lang.Double.toString(D)Ljava/lang/String;".into()));
    let float = |v| Ok(("double".to_string(), Value::Float(v)));
    assert_eq!(with(&w, 0, 0, "D", "x"), float(1.0 / 3.0));
    assert_eq!(with(&w, 0, 0, "D", "x * 3 / 2"), float(0.5));
    assert_eq!(with(&w, 0, 0, "J", "x"), whole("long", (1.0f64 / 3.0).to_bits() as i64));
    assert!(with(&w, 0, 1, "D", "x").is_err());
}

/// A real JVM printed what each of these is, compiled where the thread stands.
#[test]
fn an_expression_is_what_it_is_in_the_program() {
    let mut w = guest("watched.Meanings", "plain");
    runs_to(&mut w, MAIN, Point::Method("watched.Meanings.here".into()));
    let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/watched/Meanings.expected");
    let all = std::fs::read_to_string(path).unwrap();
    let wrong = all.lines().filter_map(|line| {
        let (text, wanted) = line.split_once(" -> ").unwrap();
        // `n = 9` and a lambda have an arrow of their own.
        let (text, wanted) = match wanted.rsplit_once(" -> ") {
            Some((more, wanted)) => (format!("{text} -> {more}"), wanted),
            None => (text.to_string(), wanted),
        };
        let found = told(&mut w.clone(), MAIN, 1, &format!("java.util.Objects.toString({text})"));
        (found != format!("java.lang.String {wanted:?}")).then(|| format!("{text}: {found}, not {wanted}"))
    });
    let wrong = wrong.collect::<Vec<_>>();
    assert!(wrong.is_empty(), "{wrong:#?}");
}

#[test]
fn what_java_refuses_is_refused() {
    let mut w = guest("watched.Meanings", "plain");
    runs_to(&mut w, MAIN, Point::Method("watched.Meanings.here".into()));
    all(
        &w,
        1,
        &[
            ("2147483648", "The literal 2147483648 of type int is out of range"),
            ("1_", "Underscores have to be located within digits"),
            ("1ff", "Syntax error on token \"f\", delete this token"),
            ("1e9999", "The literal 1e9999 of type double is out of range"),
            ("n +", "Syntax error on token \"+\", ++ expected"),
            ("this", "Cannot use this in a static context"),
            ("n; n", "Syntax error, insert \"VariableDeclarators\" to complete LocalVariableDeclaration"),
            ("n); takes(n", "Syntax error on token \")\", delete this token"),
            ("name.", "Syntax error on token \".\", class expected after this token"),
            ("nobody", "nobody cannot be resolved to a variable"),
            ("", "expected an expression"),
        ],
    );
}

/// At each place of `watched.Shop`: its names mean what they mean there.
#[test]
fn names_are_those_of_the_place() {
    type Cases = [(&'static str, &'static str)];
    let places: [&Cases; 15] = [
        // The constructor.
        &[
            ("name + goods.size()", "java.lang.String \"corner0\""),
            ("first.compareTo(\"b\") < 0", "boolean true"),
            ("first.length()", "int 5"),
            ("new Shop<String>(\"z\").goods.get(0)", "java.lang.String \"z\""),
        ],
        // An inner class of an inner one.
        &[
            ("coins + by", "int 9"),
            ("this.coins", "byte 7"),
            ("money", "long 1099511627776"),
            ("Till.this.money - 1", "long 1099511627775"),
            ("name + Shop.this.name", "java.lang.String \"tillcorner\""),
            ("label", "java.lang.String \"of the shop\""),
            ("secret + doubled(by) + count", "int 82"),
            ("kind()", "java.lang.String \"till of counted\""),
            ("tills.get(\"a\").money", "long 1099511627776"),
            (
                "goods.stream().map(g -> \"\" + g + coins + rate + c).toList().toString()",
                "java.lang.String \"[apple70.5x, pear70.5x]\"",
            ),
            ("new Price(1, 2).cents() + Offer.SIZE + Kind.ODD.ordinal()", "int 12"),
            ("opened++ + opened", "int 7"),
        ],
        // A lambda in a generic method.
        &[
            ("text + k.intValue()", "java.lang.String \"12!12\""),
            ("name", "java.lang.String \"till\""),
            ("goods.size()", "int 2"),
        ],
        &[
            ("this instanceof Counted", "boolean true"),
            ("getClass() == Till.class", "boolean true"),
            ("super.kind()", "java.lang.String \"counted\""),
            ("kind() + super.kind() + this.kind()", "java.lang.String \"till of countedcountedtill of counted\""),
            ("((java.util.function.Supplier<String>) super::kind).get()", "java.lang.String \"counted\""),
            ("super.toString().startsWith(\"watched.Shop$Till@\")", "boolean true"),
            ("super.marks + 10 * marks + 100 * this.marks + super.secret", "int 298"),
            ("super.takes(1, null)", "super.takes(): the class above has no such method"),
        ],
        // A class with no name, with a captured variable.
        &[
            ("mine + local + inside + name", "java.lang.String \"mine96corner\""),
            ("this.inside + goods.size()", "int 8"),
            ("get()", "java.lang.String \"mine96corner\""),
        ],
        // One within a method.
        &[("times * by + this.times", "int 16"), ("go()", "int 14")],
        &[
            ("best.compareTo(one)", "int 0"),
            ("all.size()", "int 2"),
            ("(Integer) best + 1", "int 5"),
            ("best + 1", "int 5"),
        ],
        &[("best.compareTo(one)", "int -1")],
        // Enum constants, and one with a body.
        &[
            ("base + ordinal()", "int 2"),
            ("this == PLAIN", "boolean true"),
            ("values().length", "int 2"),
            ("this.name()", "java.lang.String \"PLAIN\""),
        ],
        &[("own + base", "int 7"), ("this == ODD", "boolean true")],
        // A record.
        &[("cents + euros()", "int 53"), ("this.toString()", "java.lang.String \"Price[euros=3, cents=50]\"")],
        // An interface's own method.
        &[("n + percent() + SIZE", "int 29"), ("((Cheap) this).off", "int 10")],
        &[
            ("shop.goods.get(0)", "java.lang.String \"apple\""),
            ("till.money + till.secret", "long 1099511627853"),
            ("hidden.size()", "int 3"),
            ("((List<Integer>) hidden).get(2) + 1", "int 4"),
            ("Optional.of(3).get() + 1", "int 4"),
            ("new Cheap() instanceof Offer o && o.percent() == 10", "boolean true"),
            ("shop.tills.values().iterator().next().new Drawer().coins", "byte 7"),
            ("watched.Shop.opened", "int 3"),
            ("here()", "void"),
        ],
        &[],
        &[],
    ];
    let mut w = guest("watched.Shop", "x86");
    let mut wrong = vec![];
    for (n, cases) in places.iter().enumerate().filter(|p| !p.1.is_empty()) {
        if n > 0 {
            w.must_step(determino::world::Step::Thread(0, 0, 0)).unwrap();
        }
        runs_to(&mut w, MAIN, Point::Method("watched.Shop.here".into()));
        wrong.extend(mismatches(&w, 1, cases).into_iter().map(|m| format!("place {n}: {m}")));
    }
    assert!(wrong.is_empty(), "{wrong:#?}");
}

/// What the compiler keeps of a class for one place isn't used at another.
#[test]
fn a_name_is_that_of_the_class_further_out_where_the_one_further_up_hides_its_own() {
    let mut w = guest("watched.Room", "plain");
    let cases: [(&str, &str, &str); 3] = [
        ("any.label + any.age", "java.lang.String \"of the furniture7\"", "outside"),
        ("label + ((Furniture) this).age", "java.lang.String \"of the room7\"", "in the chair"),
        ("any.label + any.age + 1", "java.lang.String \"of the furniture71\"", "outside again"),
    ];
    for (text, wanted, place) in cases {
        runs_to(&mut w, MAIN, Point::Method("watched.Room.here".into()));
        assert_eq!(told(&mut w.clone(), MAIN, 1, text), wanted, "{place}");
        w.must_step(determino::world::Step::Thread(0, 0, 0)).unwrap();
    }
}
