//! One field as each thread has it, on each model of memory. The guest: x = 1 by one thread, that another may read.

use determino::drive::change::Given;
use determino::drive::{java_machine, started, Who};
use determino::drive::{HeapObject, Point, Run, Value};
use determino::memory::Memory;
use determino::world::World;
use std::path::Path;

const A: Who = (0, 0, 1);
const B: Who = (0, 0, 2);

/// Both threads have begun, and one stands before its store.
fn before_the_store(memory: &str) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut w = World::default();
    w.add(started(java_machine("m0", Memory::named(memory).unwrap(), &classes, "Buffers").unwrap()).unwrap());
    for (who, field) in [(A, "Buffers.x"), (B, "Buffers.y")] {
        let points = vec![(vec![who], Point::Place(field.into(), "store".into()))];
        w.run(&Run { points, hold: if who == B { vec![A] } else { vec![] }, ..Run::default() }).unwrap();
    }
    w
}

/// `memory; A may load, on its way; B may load, on its way`.
fn views(w: &World) -> String {
    let at = w.address_of_static((0, 0), "Buffers.x").unwrap();
    let v = w.views((0, 0), at).unwrap();
    assert_eq!((&*v.name, v.is_volatile), ("Buffers.x", false));
    let whole = |v: &Value| if let Value::Whole(n) = v { *n } else { panic!("{v:?}") };
    let mut out = whole(&v.in_memory).to_string();
    for t in v.threads.iter().filter(|t| t.who != (0, 0, 0)) {
        let may: Vec<i64> = t.may_load.iter().map(whole).collect();
        let own: Vec<_> = t.on_its_way.iter().map(|v| v.as_ref().map(whole)).collect();
        out += &format!("; {may:?} {own:?}");
    }
    out
}

fn after(memory: &str, steps: &[&str]) -> String {
    let mut w = before_the_store(memory);
    for s in steps {
        assert!(w.step(s.parse().unwrap()).unwrap(), "{s} on {memory}, where these can be: {:?}", w.can());
    }
    views(&w)
}

/// B has seen nothing that would keep it from the old value.
#[test]
fn a_field_is_shown_as_each_thread_has_it() {
    let (stored, first) = ("0/0/1", "0; [0] []; [0] []");
    let models = [
        ("plain", stored, "1; [1] []; [1] []"),
        // In A's buffer, which only A looks into.
        ("x86", stored, "0; [1] [Some(1)]; [0] []"),
        ("views", stored, "1; [1] []; [1, 0] []"),
        ("jam", stored, "1; [1] []; [1, 0] []"),
        ("arm", stored, "1; [1] []; [1, 0] []"),
        ("power", stored, "1; [1] []; [1, 0] []"),
        // Put off.
        ("arm", "later 0/0/1", "0; [1] [Some(1)]; [0] []"),
        ("power", "later 0/0/1", "0; [] [Some(1)]; [0] []"),
    ];
    for (memory, step, then) in models {
        assert_eq!(after(memory, &[]), first, "{memory}");
        assert_eq!(after(memory, &[step]), then, "{step} on {memory}");
    }
    assert_eq!(after("x86", &[stored, "drain 0/0/1"]), "1; [1] []; [1] []");
}

/// Elements and fields of objects are found by the object, and what is no field has no views.
#[test]
fn a_place_is_named_by_its_object_too() {
    let w = before_the_store("plain");
    let of = (0, 0);
    let text = w.jvm(0, 0).unwrap().interned_text("main").expect("it is in the program");
    let at = w.address_in(of, text, "value").unwrap();
    let Some(Value::Reference(letters)) = w.views(of, at).map(|v| v.in_memory) else { panic!("no array") };
    let second = w.views(of, w.address_in(of, letters, "1").unwrap()).unwrap();
    assert_eq!((second.in_memory, second.name.ends_with("[1]")), (Value::Whole('a' as i64), true));
    assert!(w.address_in(of, letters, "4").is_none() && w.address_in(of, text, "no").is_none());
    assert!(w.views(of, 0).is_none() && w.address_of_static(of, "Buffers.no").is_none());
}

/// What is changed by hand is there for all at once, whatever the memory, and what doesn't fit changes nothing.
#[test]
fn a_change_by_hand_is_seen_by_all() {
    for memory in ["plain", "x86", "arm", "power", "views", "jam"] {
        let mut w = before_the_store(memory);
        let at = w.address_of_static((0, 0), "Buffers.x").unwrap();
        w.change((0, 0), at, Given::Value(Value::Whole(5))).unwrap();
        assert_eq!(views(&w), "5; [5] []; [5] []", "{memory}");
        let wrong = w.change((0, 0), at, Given::Value(Value::Whole(1 << 40))).unwrap_err();
        assert_eq!(wrong, "Buffers.x is int, cannot be 1099511627776");
        assert_eq!(views(&w), "5; [5] []; [5] []", "{memory}");
    }
}

/// Each place that refers to an object has it, and a field of another object is among them.
#[test]
fn a_reference_to_an_object_is_found_where_it_is() {
    let w = before_the_store("plain");
    let group = *w.objects_of((0, 0), "java.lang.ThreadGroup", 10).last().unwrap() as i64;
    let places = w.references_to((0, 0), group, 100);
    let named: Vec<_> = places.iter().map(|at| w.views((0, 0), *at).unwrap()).collect();
    assert!(named.iter().all(|v| v.in_memory == Value::Reference(group)), "{named:?}");
    assert!(named.iter().any(|v| v.name.starts_with("java.lang.Thread$FieldHolder@")), "{named:?}");
    assert_eq!(w.references_to((0, 0), group, 1), places[..1]);
    let names: Vec<_> = named.into_iter().map(|v| v.name).collect();
    assert_eq!(w.named_references_to((0, 0), group, 100), names);
}

/// What is between an array's end and the next object has no name.
#[test]
fn only_an_arrays_elements_are_its_parts() {
    let w = before_the_store("plain");
    let (at, n) = w
        .objects_of((0, 0), "byte[]", 1000)
        .into_iter()
        .find_map(|at| match w.heap_object((0, 0), at as i64, 0..usize::MAX) {
            Some(HeapObject::Array(_, _, all)) if all.len() % 8 == 3 => Some((at, all.len() as u64)),
            _ => None,
        })
        .unwrap();
    let name = |at: u64| w.views((0, 0), at).map(|v| v.name);
    assert_eq!(name(at + 16), Some(format!("byte[]@{at}[0]")));
    assert_eq!(name(at + 15 + n), Some(format!("byte[]@{at}[{}]", n - 1)));
    assert_eq!(name(at + 16 + n), None);
}
