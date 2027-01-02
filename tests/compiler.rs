//! What the compiler makes of a method, and what other threads can see of that. Each test says which methods are compiled
//! and with which choices; nothing here waits for a method to get hot.

use determino::compiler::graph::{About, Choice};
use determino::drive::{java_machine, started, Run, Who};
use determino::memory::Memory;
use determino::os::Program;
use determino::world::{Step, World};
use std::collections::{BTreeMap, BTreeSet};
use std::path::Path;

const MAIN: Who = (0, 0, 0);

fn step((m, p, t): Who) -> Step {
    Step::Thread(m, p, t)
}

fn java(main: &str, memory: &str) -> World {
    java_by("hotspot", main, memory)
}

fn java_by(jvm: &str, main: &str, memory: &str) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::named(memory).unwrap(), &classes, main).unwrap();
    m.set_jvm(jvm).unwrap();
    World { machines: vec![started(m).unwrap()], ..World::default() }
}

/// Its number.
fn method(w: &World, name: &str) -> u32 {
    w.jvm(0, 0).unwrap().method_named(name).unwrap_or_else(|| panic!("no method {name}"))
}

fn compile(w: &mut World, name: &str, entry: u32, number: u64) {
    let m = method(w, name);
    w.must_step(Step::Compile(0, 0, m, entry, number)).unwrap_or_else(|e| panic!("{name} with {number}: {e}"));
}

/// The numbers for all code that it can become, if only these choices are free.
fn all(w: &World, name: &str, entry: u32, free: &[About]) -> Vec<u64> {
    let free = |c: &Choice| free.contains(&c.about);
    w.compile_variants((0, 0), method(w, name), entry, free, 5000).unwrap()
}

/// The first thread alone until all is over, which it is after so many steps.
fn ends(w: &mut World) {
    for _ in 0..3_000_000 {
        match w.step(step(MAIN)) {
            Ok(true) => {}
            Ok(false) => return,
            Err(e) => panic!("{e}\n{}", w.look("threads", 0).unwrap()),
        }
    }
    panic!("it goes on\n{}", w.look("threads", 0).unwrap());
}

const METHODS: [&str; 31] = [
    "loads", "again", "stores", "kinds", "branches", "orders", "locks", "loop", "behind", "nested", "elements",
    "fails", "calls", "follows", "chooses", "sums", "owns", "kept", "before", "within", "ends", "shifts", "adds",
    "skips", "over", "arrays", "bigger", "onwards", "captures", "joins", "directly",
];

fn full(name: &str) -> String {
    format!("Compiles.{name}(LCompiles$Box;I)I")
}

/// Before the second round, with the output that the interpreter gives of it.
fn second_round(memory: &str) -> (World, Vec<String>) {
    second_round_by("hotspot", memory)
}

fn second_round_by(jvm: &str, memory: &str) -> (World, Vec<String>) {
    let mut w = java_by(jvm, "Compiles", memory);
    while w.console(0).lines().count() < 4 * METHODS.len() + 1 {
        w.must_step(step(MAIN)).unwrap();
    }
    let mut ended = w.clone();
    ends(&mut ended);
    let lines = lines(&ended);
    assert_eq!(lines.len(), 4 * METHODS.len() + 1);
    (w, lines)
}

fn lines(w: &World) -> Vec<String> {
    w.console(0).lines().skip(4 * METHODS.len() + 1).map(Into::into).collect()
}

/// Any number for the choices: another each time, below 2 to that power.
fn any(last: &mut u64, bits: u32) -> u64 {
    *last = last.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
    last.checked_shr(64 - bits).unwrap_or(0)
}

fn compile_all(w: &mut World, last: &mut u64, bits: u32) {
    for name in METHODS {
        compile(w, &full(name), 0, any(last, bits));
    }
}

fn same(w: &World, expected: &[String]) {
    for (own, other) in lines(w).iter().zip(expected) {
        let which = own.split('(').next().unwrap().parse().unwrap_or(1);
        assert_eq!(own, other, "{}", w.code(0, 0, &full(METHODS[which])).unwrap());
    }
    assert_eq!(lines(w).len(), expected.len());
}

/// A thread alone sees nothing of what the compiler does, whatever it chooses. The first round is the interpreter's, so
/// that all names are found.
#[test]
fn compiled_code_gives_one_thread_what_the_interpreter_does() {
    compiled_code_gives_one_thread_the_same("hotspot");
}

#[test]
fn code_that_openj9_compiles_gives_one_thread_what_the_interpreter_does() {
    compiled_code_gives_one_thread_the_same("openj9");
}

fn compiled_code_gives_one_thread_the_same(jvm: &str) {
    let (w, expected) = second_round_by(jvm, "plain");
    let mut last = std::env::var("FIRST").map_or(1, |t| t.parse().unwrap());
    let times = std::env::var("TIMES").map_or(60, |t| t.parse().unwrap());
    for n in 0..times {
        let mut w = w.clone();
        compile_all(&mut w, &mut last, n % 64);
        ends(&mut w);
        same(&w, &expected);
    }
}

/// Compiled in every way that the choices give.
fn in_all_ways(name: &str) {
    let (w, expected) = second_round("plain");
    let numbers = all(&w, &full(name), 0, &EVERY);
    assert!(numbers.len() > 1);
    for n in numbers {
        let mut w = w.clone();
        compile(&mut w, &full(name), 0, n);
        ends(&mut w);
        same(&w, &expected);
    }
}

/// Regions of one monitor are joined over ways out: by an arm, a return and an exception. The thread doesn't hold it behind
/// any of them, and `Compiles` prints that too.
#[test]
fn openj9_lets_go_of_a_monitor_on_each_way_out_of_joined_regions() {
    let (w, expected) = second_round_by("openj9", "plain");
    let numbers = all(&w, &full("joins"), 0, &[About::Lock]);
    assert!(numbers.len() > 8, "{}", numbers.len());
    for n in numbers {
        let mut w = w.clone();
        compile(&mut w, &full("joins"), 0, n);
        ends(&mut w);
        same(&w, &expected);
    }
}

/// Nothing another thread does changes a final field, but the constructor that this one calls does.
#[test]
fn a_final_field_is_loaded_after_the_call_of_its_constructor() {
    in_all_ways("kept");
}

/// Its value is needed only behind the branch, but one of the arms writes over it.
#[test]
fn a_load_stays_ahead_of_a_store_in_one_arm_of_a_branch() {
    in_all_ways("before");
}

/// javac ends a loop with a jump to the next instruction, if the way out stands last in it.
#[test]
fn a_jump_to_the_next_instruction_is_compiled() {
    in_all_ways("onwards");
}

/// The interpreter lets go of both, so it has to be given both.
#[test]
fn a_lock_that_was_left_out_is_taken_on_the_way_out() {
    in_all_ways("within");
}

/// Loops with a limit that is calculated anew for each turn, but always the same, are counted ones: they can be without a
/// poll.
#[test]
fn a_loop_to_an_arrays_end_is_a_counted_one() {
    let (w, _) = second_round("plain");
    for (name, count) in [("sums", 2), ("ends", 1), ("behind", 0), ("follows", 0), ("sometimes", 0)] {
        let mut w = w.clone();
        compile(&mut w, &full(name), 0, 0);
        let (_, c) = w.jvm(0, 0).unwrap().compiled_of(method(&w, &full(name))).next().unwrap();
        assert_eq!(c.choices.iter().filter(|c| c.about == About::Poll).count(), count, "{name}");
    }
}

/// Also with a limit in a field that nothing in the loop changes, with `!=`, and with the step in the test.
#[test]
fn a_loop_to_a_limit_in_a_field_is_a_counted_one() {
    let methods = [
        ("field", 1),
        ("array", 1),
        ("statics", 1),
        ("unequal", 2),
        ("before", 2),
        ("stores", 0),
        ("looks", 0),
        ("far", 0),
    ];
    let full = |name: &str| format!("CountedLoops.{name}(LCountedLoops;)I");
    let mut w = java("CountedLoops", "plain");
    while w.console(0).lines().count() < 1 {
        w.must_step(step(MAIN)).unwrap();
    }
    let polls = |w: &World, name: &str| {
        let (_, c) = w.jvm(0, 0).unwrap().compiled_of(method(w, &full(name))).next().unwrap();
        c.choices.iter().filter(|c| c.about == About::Poll).count()
    };
    let mut last = 3;
    for bits in [0, 10, 20, 30, 40, 50, 60, 60, 60] {
        let mut w = w.clone();
        for (name, count) in methods {
            compile(&mut w, &full(name), 0, any(&mut last, bits));
            if bits == 0 {
                assert_eq!(polls(&w, name), count, "{name}");
            }
        }
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("guests/CountedLoops.expected"));
    }
}

/// So too where the memory lets a thread do things late, and does so by what runs each method.
#[test]
fn compiled_code_gives_one_thread_the_same_on_arm() {
    let mut last = 1;
    for memory in ["arm", "arm-mixed", "views"] {
        let (w, expected) = second_round(memory);
        for n in [0, 30, 60] {
            let mut w = w.clone();
            compile_all(&mut w, &mut last, n);
            w.run_cooperative(u64::MAX).unwrap();
            same(&w, &expected);
        }
    }
}

/// Thrown away at any time, the code gives the interpreter all that it needs to go on.
#[test]
fn a_thread_leaves_compiled_code_with_all_that_the_interpreter_needs() {
    let (mut w, expected) = second_round("plain");
    let mut last = 1;
    compile_all(&mut w, &mut last, 20);
    let every = std::env::var("EVERY").map_or(5, |t| t.parse().unwrap());
    let (mut steps, mut inside, mut times) = (0, 0, 0);
    while w.step(step(MAIN)).unwrap() {
        steps += 1;
        // To look is slow.
        if steps % 13 != 0 || !w.look("threads", 0).unwrap().contains(" compiled") {
            continue;
        }
        inside += 1;
        if inside % every == 0 {
            let mut one = w.clone();
            for name in METHODS {
                let m = method(&one, &full(name));
                assert!(one.step(Step::Discard(0, 0, m)).unwrap());
            }
            ends(&mut one);
            same(&one, &expected);
            times += 1;
        }
    }
    assert!(times > 20, "{times}");
}

/// Into a loop's code from any turn of it.
#[test]
fn a_thread_goes_over_to_compiled_code_with_all_that_it_has() {
    let (mut w, expected) = second_round("plain");
    let mut last = 1;
    for (name, loops) in
        [("loop", 1), ("behind", 1), ("nested", 2), ("follows", 1), ("sums", 2), ("owns", 1), ("ends", 1)]
    {
        let code = w.code(0, 0, &full(name)).unwrap();
        let mut heads = BTreeSet::new();
        for (i, l) in code.lines().skip(1).enumerate() {
            let to = l.trim_end_matches(')').rsplit([' ', '(']).next().unwrap().parse::<usize>();
            if let (true, Ok(to)) = (l.contains("Goto(") || l.contains(" If"), to) {
                if to <= i {
                    heads.insert(to as u32);
                }
            }
        }
        assert_eq!(heads.len(), loops, "{name}\n{code}");
        for h in heads {
            compile(&mut w, &full(name), h, any(&mut last, 20));
        }
    }
    let over = Step::Over(0, 0, 0);
    for nth in 0..6 {
        let (mut w, mut could, mut went) = (w.clone(), 0, 0);
        loop {
            if w.can().unwrap().contains(&over) {
                could += 1;
                if could % 6 >= nth {
                    w.must_step(over).unwrap();
                    went += 1;
                    continue;
                }
            }
            if !w.step(step(MAIN)).unwrap() {
                break;
            }
        }
        assert!(went > 3, "{went}");
        same(&w, &expected);
    }
}

const A: Who = (0, 0, 1);
const B: Who = (0, 0, 2);

/// What it stored reaches memory only when it can't go on without.
fn until(w: &mut World, t: Who, text: &str) {
    while !w.run_until(t, text).unwrap() {
        w.must_step(Step::Drain(t.0, t.1, t.2)).unwrap();
    }
}

/// One of `Moves`, or a class by its whole name.
fn guest(name: &str) -> String {
    if name.contains('$') {
        name.to_string()
    } else {
        format!("Moves${name}")
    }
}

/// Main has started both threads and does nothing more; neither has begun.
fn two_threads(name: &str, memory: &str) -> World {
    two_threads_of("hotspot", name, memory)
}

fn two_threads_of(jvm: &str, name: &str, memory: &str) -> World {
    let mut w = java_by(jvm, &guest(name), memory);
    for _ in 0..2 {
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
    }
    w
}

/// What the program prints at the end, in all orders of what the two threads do in their methods. On the plain memory, so
/// that nothing but the compiler moves anything.
fn outcomes(mut w: World) -> BTreeSet<String> {
    for t in [A, B] {
        assert!(w.run_until(t, "$").unwrap());
        // Its lambda's own calls name the class as well.
        while ![" Moves$", " Handled$", " Directly$", " BufferAccess$", " Calling$", " Joined$", " Passes$"]
            .iter()
            .any(|c| w.describe(step(t)).contains(c))
        {
            w.must_step(step(t)).unwrap();
        }
    }
    // Whose fields the two share: the call's one argument. What else is stored is known by the steps that did it.
    let a = serde_json::to_value(w.machines[0].processes[0].threads.living(1)).unwrap();
    let object = a.pointer("/body/Jvm/slots/values").unwrap().as_array().unwrap().last().unwrap().as_u64().unwrap();
    let (mut to_do, mut seen, mut out) = (vec![(w, BTreeMap::new())], BTreeSet::new(), BTreeSet::new());
    while let Some((mut w, stored)) = to_do.pop() {
        for t in [A, B] {
            while w.describe(step(t)).contains(" own ") {
                w.must_step(step(t)).unwrap();
            }
        }
        let stands = [A, B].map(|t| w.describe(step(t)));
        let fields: Vec<_> = (0..12).map(|i| w.machines[0].processes[0].memory.at(object + 4 * i, 4)).collect();
        let threads =
            serde_json::to_string(&w.machines[0].processes[0].threads.iter().skip(1).collect::<Vec<_>>()).unwrap();
        if !seen.insert((threads, w.look("locks", 0), fields, stored.clone())) {
            continue;
        }
        assert!(seen.len() < 5000, "too many states");
        let ends = [stands[0].contains(".r = "), stands[1].contains(".s = ")];
        if ends == [true; 2] {
            w.run_cooperative(u64::MAX).unwrap();
            out.insert(w.console(0).trim().to_string());
            continue;
        }
        for (t, _) in [A, B].into_iter().zip(ends).filter(|e| !e.1) {
            // Of a vector any element that is left can be the next.
            let others = w.can().unwrap().into_iter().filter(|s| matches!(s, Step::Element(_, _, of, _) if *of == t.2));
            for first in std::iter::once(None).chain(others.map(Some)) {
                let (mut next, mut stored) = (w.clone(), stored.clone());
                if let Some(s) = first {
                    next.must_step(s).unwrap();
                }
                if let Some((place, value)) = next.describe(step(t)).split_once(" = ") {
                    stored.insert(place.split(' ').next_back().unwrap().to_string(), value.to_string());
                }
                if next.step(step(t)).unwrap() {
                    to_do.push((next, stored));
                }
            }
        }
    }
    out
}

/// The outcomes with these methods compiled, in all the ways that the free choices give.
fn compiled(name: &str, which: &str, free: &[About]) -> BTreeSet<String> {
    compiled_in(two_threads(name, "plain"), name, which, free)
}

fn compiled_in(w: World, name: &str, which: &str, free: &[About]) -> BTreeSet<String> {
    let mut worlds = vec![w];
    for m in which.chars() {
        let m = format!("{}.{m}()I", guest(name));
        let numbers = all(&worlds[0], &m, 0, free);
        let with = |w: &World, n: &u64| {
            let mut w = w.clone();
            compile(&mut w, &m, 0, *n);
            w
        };
        worlds = worlds.iter().flat_map(|w| numbers.iter().map(|n| with(w, n)).collect::<Vec<_>>()).collect();
    }
    println!("{name} {which}: {} ways", worlds.len());
    worlds.into_iter().flat_map(outcomes).collect()
}

fn gives(name: &str, which: &str, free: &[About], expected: &[&str]) {
    let found = compiled(name, which, free);
    let found: Vec<&str> = found.iter().map(|s| s.as_str()).collect();
    assert_eq!(found, expected, "{name}, {which} compiled");
}

/// The same on a machine whose JVM is OpenJ9, with all its choices free.
fn openj9_gives(name: &str, which: &str, expected: &[&str]) {
    openj9_gives_with(name, which, &[], expected);
}

fn openj9_gives_with(name: &str, which: &str, quirks: &[(&str, bool)], expected: &[&str]) {
    let mut w = two_threads_of("openj9", name, "plain");
    for (quirk, on) in quirks {
        w.machines[0].set_quirk(quirk, *on).unwrap();
    }
    let found = compiled_in(w, name, which, &EVERY);
    let found: Vec<&str> = found.iter().map(|s| s.as_str()).collect();
    assert_eq!(found, expected, "{name}, {which} compiled by OpenJ9");
}

/// It has no graph whose loads and stores float: a load goes down to where its value is first used, and nothing else moves.
#[test]
fn openj9_moves_only_loads_and_only_down() {
    openj9_gives("LoadPassesStore", "ab", &["0,1 11", "1,0 11", "1,1 11"]);
    openj9_gives("TwoAndTwo", "a", &["0,0 11", "0,1 11", "0,11 11"]);
    openj9_gives("TwoAndTwo", "b", &["0,0 11", "0,1 11", "0,10 11", "0,11 11"]);
    openj9_gives("StorePassesLoad", "ab", &["0,0 11", "0,1 11", "1,0 11", "1,1 11"]);
}

/// With both fences in their places one of the two threads has to see what the other stored. OpenJ9's hot level leaves the
/// first store out all the same; the machine does so only if the quirk is asked for.
#[test]
fn openj9_leaves_out_a_store_that_is_written_over_behind_a_fence() {
    let right = ["0,1 21", "0,2 21", "1,0 21", "1,1 21", "1,2 21"];
    openj9_gives("WritesOverBehindFence", "a", &right);
    let with = [("openj9-store-over-fence", true)];
    openj9_gives_with(
        "WritesOverBehindFence",
        "a",
        &with,
        &["0,0 21", "0,1 21", "0,2 21", "1,0 21", "1,1 21", "1,2 21"],
    );
    gives("WritesOverBehindFence", "a", &EVERY, &right);
    // HotSpot's hasn't it, and a machine on OpenJ9 hasn't it from the start.
    let w = two_threads_of("openj9", "WritesOverBehindFence", "plain");
    assert!(w.machines[0].all_quirks().contains(&("openj9-store-over-fence", false)));
    let mut w = java(&guest("WritesOverBehindFence"), "plain");
    assert!(w.machines[0].set_quirk("openj9-store-over-fence", true).is_err());
}

/// C2 lets a plain load go behind a volatile one that comes after it.
#[test]
fn openj9_holds_a_plain_load_before_a_volatile_one() {
    let in_order = ["0,0 10", "0,1 10", "0,11 10"];
    openj9_gives("Volatile", "ab", &in_order);
    openj9_gives("LoadThenVolatile", "b", &in_order);
}

/// `0,10`: the third load is the first one, and misses what came in between. Java allows it, and C2 doesn't do it.
#[test]
fn openj9_makes_one_of_two_loads_of_a_volatile_if_nothing_but_plain_ones_is_between() {
    let in_order = ["0,0 10", "0,1 10", "0,101 10", "0,11 10", "0,111 10"];
    openj9_gives("LoadsVolatileAgain", "", &in_order);
    openj9_gives("LoadsVolatileAgain", "b", &["0,0 10", "0,1 10", "0,10 10", "0,101 10", "0,11 10", "0,111 10"]);
    let behind = ["0,0 00", "0,1 00", "0,101 00", "0,11 00", "0,111 00"];
    openj9_gives("LoadsVolatileBehindAnother", "b", &behind);
}

/// A store goes if the next store to its field follows with no branch between them. The store of a new object's
/// constructor is no other than the rest here: `0,0` is the field as it was before the constructor. C2 keeps that one.
#[test]
fn openj9_leaves_out_a_store_that_is_written_over_with_no_branch_between() {
    openj9_gives("WritesOver", "a", &["0,0 21", "0,1 21", "0,10 21", "0,11 21", "0,12 21", "0,2 21"]);
    let zero = |name: &str| {
        let found = compiled_in(two_threads_of("openj9", name, "plain"), name, "a", &EVERY);
        assert!(
            found.iter().any(|o| o.starts_with("0,1 ")) && found.iter().any(|o| o.starts_with("0,2 ")),
            "{found:?}"
        );
        found.iter().any(|o| o.starts_with("0,0 "))
    };
    assert!(zero("NewThenWrittenOver"));
    assert!(!zero("NewThenHandedOver"));
}

/// `0,10` and `0,20`: the loop's stores to `x` are one, behind the loop, while those to `y` are made in their turns.
#[test]
fn openj9_makes_a_loops_stores_to_a_field_behind_the_loop() {
    let free = [About::Loop, About::Poll, About::Leaves];
    let found = compiled_in(two_threads_of("openj9", "StoreBehindLoop", "plain"), "StoreBehindLoop", "a", &free);
    let expected = ["0,0 22", "0,1 22", "0,10 22", "0,11 22", "0,12 22", "0,2 22", "0,20 22", "0,22 22"];
    assert_eq!(found.iter().map(|s| s.as_str()).collect::<Vec<_>>(), expected);
}

/// A plain access by a `VarHandle` is the field's own, whose load goes down; one with an order, or an opaque one, stays.
#[test]
fn openj9_makes_a_fields_own_access_of_a_plain_one_by_a_var_handle() {
    let in_order = ["0,0 11", "0,1 11", "0,11 11"];
    openj9_gives("Handled$Plain", "a", &in_order);
    openj9_gives("Handled$Plain", "b", &["0,0 11", "0,1 11", "0,10 11", "0,11 11"]);
    for name in ["Opaque", "Releases", "Swaps"] {
        openj9_gives(&format!("Handled${name}"), "ab", &in_order);
    }
    openj9_gives("Handled$ByBoth", "b", &["0,0 11", "0,1 11", "0,10 11", "0,101 11", "0,11 11", "0,111 11"]);
}

/// A static or a volatile field that is loaded plainly by a `VarHandle` may be any place to OpenJ9's compiler, so its load
/// stays before every later store. `1,1` is a load behind the store after it: C2 gives that.
#[test]
fn openj9_holds_a_plain_load_by_a_var_handle_before_a_store_if_the_field_is_static_or_volatile() {
    for (name, end) in [("LoadsStatic", "10"), ("LoadsVolatilePlainly", "10")] {
        let name = format!("Handled${name}");
        let in_order: Vec<_> = ["0,0", "0,1", "1,0"].iter().map(|o| format!("{o} {end}")).collect();
        openj9_gives(&name, "a", &in_order.iter().map(|s| s.as_str()).collect::<Vec<_>>());
        assert!(compiled(&name, "a", &EVERY).contains(&format!("1,1 {end}")), "{name}");
    }
}

/// The field's own access, the array's, and one outside the heap.
#[test]
fn openj9_moves_a_plain_load_past_a_store_by_unsafe_to_a_known_place() {
    for (name, end) in [("Fields", "11"), ("Bytes", "10"), ("Outside", "10")] {
        let name = format!("Directly${name}");
        let any: Vec<_> = ["0,0", "0,1", "1,0", "1,1"].iter().map(|o| format!("{o} {end}")).collect();
        let any: Vec<_> = any.iter().map(|s| s.as_str()).collect();
        openj9_gives(&name, "", &any[..3]);
        openj9_gives(&name, "a", &any);
        openj9_gives(&name, "b", &any);
        gives(&name, "a", &EVERY, &any);
        gives(&name, "b", &EVERY, &any);
        // Without a choice there is no call left either.
        let mut w = two_threads_of("openj9", &name, "plain");
        for m in ["a", "b"].map(|m| format!("{name}.{m}()I")) {
            compile(&mut w, &m, 0, 0);
            let code = w.code(0, 0, &m).unwrap();
            let own = code.split("compiled from").nth(1).unwrap().split("\n      ").next().unwrap();
            assert!(!own.contains("call "), "{code}");
        }
    }
}

/// An element of the same array, one byte, a volatile field, and an object that nothing is known of.
#[test]
fn openj9_holds_a_plain_load_before_a_store_if_either_by_unsafe_may_be_of_the_same_place() {
    for (name, end) in
        [("BytesThenElement", "00"), ("Byte", "10"), ("Volatile", "10"), ("LoadsAny", "11"), ("StoresAny", "11")]
    {
        let in_order: Vec<_> = ["0,0", "0,1", "1,0"].iter().map(|o| format!("{o} {end}")).collect();
        let in_order: Vec<_> = in_order.iter().map(|s| s.as_str()).collect();
        openj9_gives(&format!("Directly${name}"), "a", &in_order);
    }
}

/// C2 knows the element, one byte too, and has a volatile field's own access for a plain one of it. What it doesn't know
/// it holds: another part of the array may be the same, and so may an object that nothing is known of.
#[test]
fn a_plain_load_passes_an_access_by_unsafe_only_where_c2_knows_the_place() {
    let any = ["0,0", "0,1", "1,0", "1,1"];
    for (name, end, holds) in [
        ("Byte", "10", false),
        ("Volatile", "10", false),
        ("BytesThenElement", "00", true),
        ("LoadsAny", "11", true),
        ("StoresAny", "11", true),
    ] {
        let expected: Vec<_> = any[..4 - holds as usize].iter().map(|o| format!("{o} {end}")).collect();
        let expected: Vec<_> = expected.iter().map(|s| s.as_str()).collect();
        gives(&format!("Directly${name}"), "a", &EVERY, &expected);
    }
}

/// An array that may be null, with an offset that may be an address: only what C2 has seen says which it is. The code is
/// left where it comes otherwise, with the same results.
#[test]
fn an_access_by_unsafe_to_an_object_or_none_goes_by_what_was_seen() {
    let any = ["0,0 10", "0,1 10", "1,0 10", "1,1 10"];
    for (name, place) in [("MaybeNone", 1), ("IsNone", 2)] {
        let name = format!("Directly${name}");
        let w = two_threads(&name, "plain");
        let m = format!("{name}.a()I");
        let mut found = vec![BTreeSet::new(); 3];
        for n in all(&w, &m, 0, &EVERY) {
            let mut w = w.clone();
            compile(&mut w, &m, 0, n);
            let compiled = w.jvm(0, 0).unwrap().compiled_of(method(&w, &m)).next().unwrap().1;
            // None if the wrapper's call is left a call.
            let Some(seen) = compiled.choices.iter().find(|c| c.about == About::Branch) else { continue };
            assert_eq!(seen.of, 3);
            let taken = seen.taken as usize;
            found[taken].extend(outcomes(w));
        }
        for (taken, found) in found.iter().enumerate() {
            let expected = if taken == place { &any[..] } else { &any[..3] };
            assert_eq!(found.iter().map(|s| s.as_str()).collect::<Vec<_>>(), expected, "{name}, {taken}");
        }
    }
}

/// `0,10`: what the branch asks for was loaded before it. C2 does that with a field, not with a place outside the heap.
#[test]
fn a_load_from_outside_the_heap_isnt_made_ahead_of_its_branch() {
    gives("Directly$FieldIf", "b", &EVERY, &["0,0 11", "0,10 11", "0,11 11"]);
    gives("Directly$OutsideIf", "b", &EVERY, &["0,0 01", "0,11 01"]);
}

/// `11,1`: the other had seen the element, stored to it, and said so before the region ended. C2 gives the thread its own
/// store past a lock's exit for a field, not for an element.
#[test]
fn an_element_behind_a_region_isnt_taken_from_the_store_in_it() {
    let found = compiled("Directly$ElementBehindRegion", "a", &EVERY);
    assert!(found.contains("12,1 00") && !found.contains("11,1 00"), "{found:?}");
}

/// A lock's exit works on memory outside the heap, for C2, so this load isn't made before it, as a field's is.
#[test]
fn a_load_from_outside_the_heap_stays_behind_a_locks_exit() {
    let name = "Directly$OutsideBehindRegion";
    let mut w = two_threads(name, "plain");
    let m = format!("{name}.a()I");
    for n in all(&w, &m, 0, &EVERY) {
        compile(&mut w, &m, 0, n);
        let code = w.code(0, 0, &m).unwrap();
        let own = code.split_once("compiled from").unwrap().1;
        let (load, exit) = (own.find("GetAt").expect("a load"), own.find("Leave").expect("an exit"));
        assert!(exit < load, "{code}");
    }
}

/// Behind another store that has no byte in common with it.
#[test]
fn a_load_from_outside_the_heap_has_what_the_thread_stored_there() {
    let mut w = two_threads("Directly$Behind", "plain");
    compile(&mut w, "Directly$Behind.a()I", 0, 0);
    let code = w.code(0, 0, "Directly$Behind.a()I").unwrap();
    let own = code.split_once("compiled from").unwrap().1;
    assert!(own.contains("PutAt") && !own.contains("GetAt"), "{code}");
}

/// `0,1` and `0,1`: the one that comes first in the program is made last.
#[test]
fn openj9_moves_a_plain_load_past_one_by_unsafe_of_any_place() {
    for name in ["LoadThenAny", "AnyThenLoad"] {
        let name = format!("Directly${name}");
        openj9_gives(&name, "", &["0,0 11", "0,10 11", "0,11 11"]);
        openj9_gives(&name, "b", &["0,0 11", "0,1 11", "0,10 11", "0,11 11"]);
    }
}

/// A plain load at the head of a loop may be made once, ahead of it.
#[test]
fn openj9_makes_a_load_by_unsafe_ahead_of_its_loop() {
    let (name, m) = ("Directly$Waits", "Directly$Waits.a()I");
    let w = two_threads_of("openj9", name, "plain");
    let ends = |mut w: World| {
        while !w.describe(step(A)).contains(name) {
            w.must_step(step(A)).unwrap();
        }
        (0..100).for_each(|_| w.must_step(step(A)).unwrap());
        while w.step(step(B)).unwrap() {}
        w.run_cooperative(u64::MAX).unwrap();
        w.console(0).trim().to_string()
    };
    assert_eq!(ends(w.clone()), "1,1 00");
    let found: BTreeSet<_> = all(&w, m, 0, &[About::Load, About::Place, About::Next])
        .into_iter()
        .map(|n| {
            let mut w = w.clone();
            compile(&mut w, m, 0, n);
            ends(w)
        })
        .collect();
    assert_eq!(found.iter().map(|s| s.as_str()).collect::<Vec<_>>(), ["0,1 00", "1,1 00"]);
}

/// Each byte is one access, and any of them can be the first. In the interpreter the JDK's code stores the lower one first.
#[test]
fn openj9_makes_an_access_across_a_multiple_of_its_size_in_parts() {
    openj9_gives("Directly$InParts", "", &["0,0 00", "0,1 00", "0,11 00"]);
    openj9_gives("Directly$InParts", "a", &["0,0 00", "0,1 00", "0,10 00", "0,11 00"]);
}

/// `0,10`: the third load is the first one, though a field was loaded between. And a field's store that is written over
/// goes, though one outside the heap is between.
#[test]
fn openj9_joins_and_leaves_out_accesses_with_one_outside_the_heap_between() {
    let in_order = ["0,0 10", "0,1 10", "0,101 10", "0,11 10", "0,111 10"];
    openj9_gives("Directly$OutsideAgain", "", &in_order);
    let found =
        compiled_in(two_threads_of("openj9", "Directly$OutsideAgain", "plain"), "Directly$OutsideAgain", "b", &EVERY);
    assert!(found.contains("0,10 10"), "{found:?}");
    openj9_gives("Directly$WritesOver", "", &["0,0 20", "0,1 20", "0,11 20", "0,12 20", "0,2 20"]);
    openj9_gives("Directly$WritesOver", "a", &["0,0 20", "0,1 20", "0,10 20", "0,11 20", "0,12 20", "0,2 20"]);
}

/// `0,10`: the third load is the first one, as for a volatile field by its name.
#[test]
fn openj9_makes_one_of_two_loads_by_a_var_handle_that_are_opaque_or_volatile() {
    for (name, end) in [("LoadsOpaqueAgain", "11"), ("LoadsVolatileByBoth", "10")] {
        let name = format!("Handled${name}");
        let found = compiled_in(two_threads_of("openj9", &name, "plain"), &name, "b", &EVERY);
        assert!(found.contains(&format!("0,10 {end}")), "{name}: {found:?}");
        assert!(!compiled(&name, "b", &EVERY).contains(&format!("0,10 {end}")), "{name}");
    }
}

/// An add and an exchange of an `int` are instructions of the compiled code; an add of bits is a loop of the JDK's.
/// What they give is what a real JVM prints.
#[test]
fn openj9_has_instructions_for_an_add_and_an_exchange() {
    let name = "Handled$Atomics";
    let mut w = two_threads_of("openj9", name, "plain");
    compile(&mut w, "Handled$Atomics.a()I", 0, 0);
    let code = w.code(0, 0, "Handled$Atomics.a()I").unwrap();
    let code = code.split_once("compiled from").unwrap().1;
    let count = |what: &str| code.matches(what).count();
    assert_eq!((count("OpenJ9's getAndAddInt"), count("OpenJ9's getAndSetInt")), (2, 1), "{code}");
    assert_eq!(count("LinkedOn"), 1, "{code}");
    let in_order = outcomes(w);
    assert_eq!(in_order, compiled(name, "", &[]));
}

/// Loads and stores of two fields without anything wide between them come in any order; and nothing else moves.
#[test]
fn two_plain_accesses_of_different_fields_come_in_either_order() {
    use About::*;
    gives("LoadPassesStore", "", &[], &["0,1 11", "1,0 11", "1,1 11"]);
    gives("LoadPassesStore", "ab", &[Next], &["0,0 11", "0,1 11", "1,0 11", "1,1 11"]);
    gives("TwoAndTwo", "", &[], &["0,0 11", "0,1 11", "0,11 11"]);
    gives("TwoAndTwo", "a", &[Next], &["0,0 11", "0,1 11", "0,10 11", "0,11 11"]);
    gives("TwoAndTwo", "b", &[Next], &["0,0 11", "0,1 11", "0,10 11", "0,11 11"]);
    gives("StorePassesLoad", "", &[], &["0,0 11", "0,1 11", "1,0 11"]);
    gives("StorePassesLoad", "ab", &[Next], &["0,0 11", "0,1 11", "1,0 11", "1,1 11"]);
}

/// Whether both threads can read 0, the first with its stores put off.
fn both_read_nothing(name: &str, memory: &str, quirks: &[(&str, bool)]) -> bool {
    let mut w = java(&format!("Moves${name}"), memory);
    for (quirk, on) in quirks {
        w.machines[0].set_quirk(quirk, *on).unwrap();
    }
    for _ in 0..2 {
        until(&mut w, MAIN, "spawn");
        w.must_step(step(MAIN)).unwrap();
    }
    for m in ["a", "b"] {
        compile(&mut w, &format!("Moves${name}.{m}()I"), 0, 0);
    }
    // One puts its stores off for as long as it can go on so, and the other makes its own at once.
    while !w.describe(step(A)).contains(".r = ") {
        let is_store = w.describe(step(A)).contains(" store ");
        if !(is_store && w.step(Step::Later(0, 0, A.2)).unwrap() || w.step(step(A)).unwrap()) {
            break;
        }
    }
    while !w.run_until(B, ".s = ").unwrap() && w.step(Step::Drain(0, 0, B.2)).unwrap() {}
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).starts_with("0,0")
}

/// JDK-8379260: real JVMs of 21 and 25 gave it in a quarter of all rounds.
#[test]
fn c2_leaves_out_a_full_fence_before_another_and_the_load_between_can_be_too_early() {
    for name in ["TwoFences", "FenceThenVolatile"] {
        assert!(both_read_nothing(name, "x86", &[]), "{name}");
        assert!(!both_read_nothing(name, "x86", &[("c2-first-fence", false)]), "{name}");
        // Of 64-bit ARM both are there.
        assert!(!both_read_nothing(name, "arm", &[]), "{name}");
    }
    assert!(!both_read_nothing("FenceThenBranch", "x86", &[]));
}

/// The stores of a constructor are part of the allocation, and C2 has a barrier of stores behind that.
#[test]
fn c2_has_a_barrier_between_the_stores_of_a_constructor_and_the_publication_of_the_object_on_arm() {
    for memory in ["arm", "arm-8.0"] {
        let mut w = java("Moves$Publishes", memory);
        for _ in 0..2 {
            until(&mut w, MAIN, "spawn");
            w.must_step(step(MAIN)).unwrap();
        }
        compile(&mut w, "Moves$Publishes.a()I", 0, 0);
        until(&mut w, A, ".in = ");
        assert!(w.step(Step::Later(0, 0, A.2)).unwrap(), "{memory}");
        while !w.describe(step(A)).contains(".r = ") && w.step(step(A)).unwrap() {}
        until(&mut w, B, ".s = ");
        w.run_cooperative(u64::MAX).unwrap();
        assert!(!w.console(0).starts_with("0,0"), "{memory}: {}", w.console(0));
    }
}

/// That is no fault: Java allows it.
#[test]
fn c2_has_one_barrier_for_two_volatile_stores_and_a_load_between_can_come_before_the_first() {
    assert!(both_read_nothing("LoadBetweenVolatiles", "x86", &[("c2-first-fence", false)]));
}

/// Entering a monitor has a locked instruction too, but the compiled code of HotSpot 21 and 25 keeps the barrier ahead.
#[test]
fn c2_keeps_the_barrier_of_a_volatile_store_ahead_of_a_monitor() {
    assert!(!both_read_nothing("LoadBeforeMonitor", "x86", &[("c2-first-fence", false)]));
}

/// JDK-8394913. On x86 the store before has a barrier of its own.
#[test]
fn c2_leaves_out_a_volatile_load_that_nobody_uses_and_what_comes_after_it_can_be_too_early_on_arm() {
    for memory in ["arm", "arm-8.0"] {
        assert!(both_read_nothing("Unused", memory, &[]), "{memory}");
        assert!(!both_read_nothing("Unused", memory, &[("c2-unused-volatile-load", false)]), "{memory}");
    }
    assert!(!both_read_nothing("Unused", "x86", &[]));
    assert!(!both_read_nothing("Unused", "power", &[]));
}

/// JDK-8398834: whoever finds by the counter that the other was there before may still not see what that stored.
#[test]
fn c2s_atomic_add_doesnt_acquire_on_arm_if_nobody_takes_what_it_gives() {
    let is_too_early = |name: &str, memory: &str, has_quirk: bool| {
        let mut w = java(&format!("Moves${name}"), memory);
        w.machines[0].set_quirk("c2-unused-add", has_quirk).unwrap();
        for _ in 0..2 {
            until(&mut w, MAIN, "spawn");
            w.must_step(step(MAIN)).unwrap();
        }
        compile(&mut w, &format!("Moves${name}.a()I"), 0, 0);
        until(&mut w, B, ".s = ");
        while !w.describe(step(A)).contains(".y") {
            w.must_step(step(A)).unwrap();
        }
        let is = w.step(Step::Older(0, 0, A.2, 1)).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).trim(), if is { "0 6" } else { "1 6" }, "{name}, {memory}");
        is
    };
    assert!(is_too_early("Adds", "arm", true));
    assert!(!is_too_early("Adds", "arm", false));
    assert!(!is_too_early("AddsAndTakes", "arm", true));
    // Without atomic instructions it is a loop that acquires.
    assert!(!is_too_early("Adds", "arm-8.0", true));
}

#[test]
fn c2s_atomic_adds_give_what_javas_loops_do() {
    let mut w = two_threads("AddsLongs", "plain");
    compile(&mut w, "Moves$AddsLongs.a()I", 0, 0);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0).trim(), format!("4 {}", (1i64 << 40) + 4));
}

const EVERY: [About; 16] = [
    About::Loop,
    About::Poll,
    About::Branch,
    About::Call,
    About::Nested,
    About::Receiver,
    About::Load,
    About::Store,
    About::Leaves,
    About::Lock,
    About::Object,
    About::Index,
    About::Place,
    About::Next,
    About::Vector,
    About::Recursion,
];

/// A volatile store holds what comes before it and after it, a volatile load what comes after it. By bytecode it holds
/// nothing that comes before it; by a VarHandle it does.
#[test]
fn a_volatile_load_lets_an_earlier_plain_load_go_behind_it_unless_it_is_by_a_var_handle() {
    let in_order = ["0,0 10", "0,1 10", "0,11 10"];
    gives("Volatile", "", &[], &in_order);
    gives("Volatile", "ab", &EVERY, &in_order);
    gives("LoadThenVolatile", "", &[], &in_order);
    gives("LoadThenVolatile", "b", &EVERY, &["0,0 10", "0,1 10", "0,10 10", "0,11 10"]);
    gives("LoadThenGetVolatile", "", &[], &["0,0 11", "0,1 11", "0,11 11"]);
    gives("LoadThenGetVolatile", "b", &EVERY, &["0,0 11", "0,1 11", "0,11 11"]);
}

/// The third load is of the first's place. Joined with it, it misses what came in between (`0,10`); if not, it still
/// doesn't give an older value than the first (`0,100`).
#[test]
fn two_loads_of_one_place_become_one_or_stay_in_order() {
    gives("LoadsAgain", "", &[], &["0,0 11", "0,1 11", "0,101 11", "0,11 11", "0,111 11"]);
    gives("LoadsAgain", "b", &[About::Load], &["0,0 11", "0,1 11", "0,10 11", "0,101 11", "0,11 11", "0,111 11"]);
    let all = ["0,0 11", "0,1 11", "0,10 11", "0,101 11", "0,11 11", "0,111 11"];
    gives("LoadsAgain", "b", &EVERY, &all);
}

/// `11,0 21`: the other has stored 2 to that field before it stored to the one that this thread loaded, and this thread
/// still has its own 1.
#[test]
fn a_thread_goes_by_its_own_store_though_another_has_written_over_it() {
    gives("LoadsItsOwn", "", &[], &["1,0 11", "1,0 21", "11,0 11", "12,0 21", "2,0 21"]);
    gives("LoadsItsOwn", "a", &EVERY, &["1,0 11", "1,0 21", "11,0 11", "11,0 21", "12,0 21", "2,0 21"]);
}

/// The first of two stores to a field is never made, so another thread sees what comes between them without it.
#[test]
fn a_store_that_is_written_over_is_left_out() {
    gives("WritesOver", "", &[], &["0,0 21", "0,1 21", "0,11 21", "0,12 21", "0,2 21"]);
    gives("WritesOver", "a", &[About::Store], &["0,0 21", "0,1 21", "0,10 21", "0,11 21", "0,12 21", "0,2 21"]);
}

/// `0,20`: all of the loop's stores to one field are made, and none to the other.
#[test]
fn a_store_goes_behind_its_loop() {
    gives("StoreBehindLoop", "", &[], &["0,0 22", "0,1 22", "0,11 22", "0,12 22", "0,2 22", "0,22 22"]);
    let found = compiled("StoreBehindLoop", "a", &[About::Loop, About::Poll, About::Leaves]);
    assert!(found.contains("0,20 22"), "{found:?}");
}

/// The loop's store goes behind the loop only where the thread has been in it.
#[test]
fn a_store_behind_its_loop_isnt_made_if_the_loop_wasnt_gone_into() {
    gives("LoopNotTaken", "", &[], &["0,0 00"]);
    gives("LoopNotTaken", "a", &[About::Loop, About::Poll, About::Leaves, About::Branch], &["0,0 00"]);
}

/// Neither lets the load go behind the store: they are of one field, and C2 doesn't look whose.
#[test]
fn accesses_to_one_field_of_two_objects_stay_in_order() {
    gives("TwoObjects", "", &[], &["0,0 10", "0,1 10", "1,0 10"]);
    gives("TwoObjects", "a", &EVERY, &["0,0 10", "0,1 10", "1,0 10"]);
}

/// Of turns in groups of four only what the last stores is ever seen; of two, that of every second.
#[test]
fn a_group_of_a_loops_turns_stores_once() {
    gives("Sums", "", &[], &["0,0 40", "0,1 40", "0,2 40", "0,3 40", "0,4 40"]);
    let w = two_threads("Sums", "plain");
    let numbers = all(&w, "Moves$Sums.a()I", 0, &[About::Loop, About::Poll]);
    let seen: BTreeSet<_> = numbers
        .into_iter()
        .map(|n| {
            let mut w = w.clone();
            compile(&mut w, "Moves$Sums.a()I", 0, n);
            outcomes(w).iter().map(|o| o[2..3].to_string()).collect::<String>()
        })
        .collect();
    println!("{seen:?}");
    assert!(seen.contains("024") && seen.contains("04"), "{seen:?}");
}

/// The lock of an object that never leaves the method isn't taken, and its volatile field is like any other: neither
/// holds what is before it.
#[test]
fn what_nobody_else_can_come_by_orders_nothing() {
    gives("OwnLock", "", &[], &["0,1 11", "1,0 11", "1,1 11"]);
    gives("OwnLock", "a", &[About::Next, About::Place], &["0,0 11", "0,1 11", "1,0 11", "1,1 11"]);
    gives("OwnVolatile", "", &[], &["2,1 11", "3,0 11", "3,1 11"]);
    gives("OwnVolatile", "a", &[About::Next, About::Place], &["2,0 11", "2,1 11", "3,0 11", "3,1 11"]);
    // One that only another such object has.
    gives("OwnNested", "", &[], &["2,1 11", "3,0 11", "3,1 11"]);
    gives("OwnNested", "a", &[About::Next, About::Place], &["2,0 11", "2,1 11", "3,0 11", "3,1 11"]);
}

/// Two regions become one, and then what is in them can swap.
#[test]
fn two_regions_of_one_lock_become_one() {
    gives("Regions", "", &[], &["0,0 11", "0,1 11", "0,11 11"]);
    gives("Regions", "a", &[About::Next, About::Place], &["0,0 11", "0,1 11", "0,10 11", "0,11 11"]);
}

/// C2 has a load that follows a region find the fields as they are before the unlock, so it may be made ahead of that. On
/// x86 the region's store can still be on its way then: neither thread sees the other's (`0,0`).
#[test]
fn a_load_behind_a_region_can_be_made_before_the_unlock() {
    let of = |m: char| format!("Moves$LoadBehindRegion.{m}()I");
    let w = two_threads("LoadBehindRegion", "x86");
    let numbers = all(&w, &of('a'), 0, &[About::Next, About::Place]);
    let mut found = BTreeSet::new();
    for n in [None].into_iter().chain(numbers.into_iter().map(Some)) {
        let mut w = w.clone();
        if let Some(n) = n {
            ['a', 'b'].iter().for_each(|m| compile(&mut w, &of(*m), 0, n));
        }
        // Each as far as it comes with its store still to go out: up to its unlock.
        for t in [A, B] {
            until(&mut w, t, " Moves$");
            until(&mut w, t, " unlock");
        }
        w.run_cooperative(u64::MAX).unwrap();
        found.insert((n.is_some(), w.console(0).trim().to_string()));
    }
    let neither = |compiled| found.contains(&(compiled, "0,0 11".to_string()));
    assert!(neither(true) && !neither(false), "{found:?}");
}

/// Stores to that field of other objects may stand between the two.
#[test]
fn a_store_that_is_written_over_behind_another_objects_is_left_out() {
    gives("WritesOverBehind", "", &[], &["0,0 20", "0,1 20", "0,11 20", "0,12 20", "0,2 20"]);
    gives("WritesOverBehind", "a", &[About::Store], &["0,0 20", "0,1 20", "0,10 20", "0,11 20", "0,12 20", "0,2 20"]);
}

/// `11,0`: the other has written over it since, but this thread has its own 1.
#[test]
fn a_thread_has_its_own_element_past_a_store_to_another_number() {
    gives("OtherElement", "", &[], &["1,0 00", "1,0 01", "12,0 01", "2,0 01"]);
    gives("OtherElement", "a", &[About::Load], &["1,0 00", "1,0 01", "11,0 01", "12,0 01", "2,0 01"]);
}

/// The first load's value is only for the interpreter, so it is made on the way out, after the second (`11,0`).
#[test]
fn a_load_that_only_a_way_out_needs_is_made_there() {
    gives("NeededLate", "", &[], &["10,0 11", "5,0 11"]);
    gives("NeededLate", "a", &[About::Branch], &["10,0 11", "11,0 11", "5,0 11"]);
}

/// A test for null whose failure is sure to throw, with nothing that catches, needs no locals: the load ahead of it can go
/// behind the store after it (`1,1`).
#[test]
fn a_null_check_that_nothing_catches_holds_no_load() {
    let in_order = ["0,0 11", "0,1 11", "1,0 11"];
    gives("SureToThrow", "", &[], &in_order);
    gives("SureToThrow", "a", &EVERY, &["0,0 11", "0,1 11", "1,0 11", "1,1 11"]);
}

/// So too where it is caught, once the program itself has asked whether it is null.
#[test]
fn a_null_check_goes_once_the_program_has_asked_itself() {
    gives("AskedBefore", "", &[], &["0,0 11", "0,1 11", "1,0 11"]);
    gives("AskedBefore", "a", &EVERY, &["0,0 11", "0,1 11", "1,0 11", "1,1 11"]);
}

/// `11,0 21`: the other has written over it, but on that way it has its own 1 without a load.
#[test]
fn a_load_where_ways_meet_is_made_on_each_of_them() {
    gives("StoresOnOneWay", "", &[], &["1,0 11", "1,0 21", "11,0 11", "12,0 21", "2,0 21"]);
    gives("StoresOnOneWay", "a", &[About::Load], &["1,0 11", "1,0 21", "11,0 11", "11,0 21", "12,0 21", "2,0 21"]);
}

/// `10,0 11`: the load that is the same on both ways is made once, ahead of the branch, and so perhaps ahead of the load
/// that the branch asks.
#[test]
fn equal_loads_on_two_ways_are_one_ahead_of_both() {
    let in_order = ["11,0 11", "20,0 11", "21,0 11"];
    gives("OnBothWays", "", &[], &in_order);
    gives("OnBothWays", "a", &[About::Next], &["10,0 11", "11,0 11", "20,0 11", "21,0 11"]);
}

/// Another thread can have the object before its field is stored, but for a final one's.
#[test]
fn a_new_object_can_be_seen_before_what_its_constructor_stored() {
    gives("Publishes", "", &[], &["0,1 00", "0,2 00"]);
    gives("Publishes", "a", &EVERY, &["0,0 00", "0,1 00", "0,2 00"]);
    gives("PublishesFinal", "ab", &EVERY, &["0,1 00", "0,2 00"]);
}

/// Both threads are in their methods. Then the first of them alone for a while, then the other to its end.
fn waits(mut w: World) -> World {
    for t in [A, B] {
        assert!(w.run_until(t, " Moves$").unwrap());
    }
    for _ in 0..200 {
        w.must_step(step(A)).unwrap();
    }
    w.run_thread(B).unwrap();
    w
}

/// Whether the first thread comes to its method's end.
fn comes_out(w: &mut World) -> bool {
    for _ in 0..2000 {
        if w.describe(step(A)).contains(".r = ") {
            return true;
        }
        w.must_step(step(A)).unwrap();
    }
    false
}

/// The load is made once, ahead of the loop. When the code is thrown away, the thread leaves at its next poll, and the
/// interpreter loads anew.
#[test]
fn a_loop_that_waits_for_a_plain_field_goes_on_for_ever_until_its_code_is_thrown_away() {
    let name = "Moves$Waits.a()I";
    assert!(comes_out(&mut waits(two_threads("Waits", "plain"))));
    let mut w = two_threads("Waits", "plain");
    compile(&mut w, name, 0, 0);
    let mut w = waits(w);
    assert!(!comes_out(&mut w));
    let m = method(&w, name);
    w.must_step(Step::Discard(0, 0, m)).unwrap();
    assert!(comes_out(&mut w));
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "1,1 10\n");
}

/// The thread is in the interpreter's loop when the code is made, and goes over to it.
#[test]
fn a_thread_goes_over_to_the_compiled_code_of_the_loop_that_it_is_in() {
    let name = "Moves$Waits.a()I";
    let mut w = two_threads("Waits", "plain");
    assert!(w.run_until(A, " Moves$").unwrap());
    for _ in 0..50 {
        w.must_step(step(A)).unwrap();
    }
    assert!(!w.step(Step::Over(0, 0, 1)).unwrap());
    compile(&mut w, name, 0, 0);
    while !w.can().unwrap().contains(&Step::Over(0, 0, 1)) {
        w.must_step(step(A)).unwrap();
    }
    let mut stays = w.clone();
    w.must_step(Step::Over(0, 0, 1)).unwrap();
    for w in [&mut w, &mut stays] {
        for _ in 0..50 {
            w.must_step(step(A)).unwrap();
        }
        w.run_thread(B).unwrap();
    }
    assert!(comes_out(&mut stays));
    assert!(!comes_out(&mut w));
}

fn compile_quickly(w: &mut World, name: &str, entry: u32) {
    let m = method(w, name);
    w.must_step(Step::Quick(0, 0, m, entry)).unwrap_or_else(|e| panic!("{name}: {e}"));
}

const QUICK: [&str; 10] = [
    "one(LQuick;)I",
    "aliased(LQuick;LQuick;)I",
    "called(LQuick;)I",
    "locked(LQuick;)I",
    "joined(LQuick;Z)I",
    "changed(LQuick;LQuick;)I",
    "kinds(LQuick;I)Ljava/lang/String;",
    "taken(LQuick;)J",
    "made()I",
    "held(LQuick;)I",
];

#[test]
fn what_c1_makes_gives_one_thread_what_the_interpreter_does() {
    for memory in ["plain", "arm", "views"] {
        let mut w = java("Quick", memory);
        while w.console(0).is_empty() {
            w.must_step(step(MAIN)).unwrap();
        }
        let mut usual = w.clone();
        for name in QUICK {
            compile_quickly(&mut w, &format!("Quick.{name}"), 0);
        }
        w.run_cooperative(u64::MAX).unwrap();
        usual.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), usual.console(0));
        let (mut w, expected) = second_round(memory);
        for name in METHODS {
            compile_quickly(&mut w, &full(name), 0);
        }
        w.run_cooperative(u64::MAX).unwrap();
        same(&w, &expected);
    }
}

/// Two loads of one place are one in C1's code, whatever other loads, branches, new objects and casts are between them, or
/// methods with a `try`. A handler, and what comes after one that goes on, takes only what was loaded in a block ahead of the
/// one that throws; a `try` begins no block. HotSpot 21 and 25 were seen to do all of this. A volatile load, a store of the same field, a monitor or a call
/// keeps them two, and a lambda that has something of the method's, which a native method makes.
#[test]
fn c1_makes_one_of_two_loads_unless_something_stands_between() {
    let given = |name: &str| {
        let name = format!("Joined${name}");
        let mut w = two_threads(&name, "plain");
        let by_interpreter = outcomes(w.clone());
        assert!(!by_interpreter.contains("0,10"), "{name}: {by_interpreter:?}");
        compile_quickly(&mut w, &format!("{name}.b()I"), 0);
        (by_interpreter, outcomes(w))
    };
    for name in [
        "Plain",
        "Between",
        "Statics",
        "Elements",
        "HandlerLater",
        "ByMethods",
        "ByTry",
        "AfterTryLater",
        "CapturesNothing",
        "ByOnly",
    ] {
        let (by_interpreter, by_c1) = given(name);
        assert!(by_interpreter.contains("0,1") && by_interpreter.contains("0,11"), "{name}: {by_interpreter:?}");
        assert_eq!(by_c1.iter().collect::<Vec<_>>(), ["0,0", "0,10", "0,101", "0,111"], "{name}");
    }
    for name in ["Volatile", "Same", "Locks", "Calls", "Handler", "AfterTry", "Captures", "ByOneOfTwo"] {
        let (by_interpreter, by_c1) = given(name);
        assert_eq!(by_c1, by_interpreter, "{name}");
    }
}

/// A loop of up to 8 blocks keeps what was loaded ahead of it, but C1 beside C2 moves no load out of a loop. HotSpot 21 and 25
/// were seen to do so.
#[test]
fn a_loop_in_c1s_code_never_sees_another_value_than_the_one_loaded_ahead_of_it() {
    for (name, is_stuck) in [("Waits", true), ("WaitsAlone", false), ("WaitsIn8", true), ("WaitsIn9", false)] {
        let name = format!("Joined${name}");
        let mut w = two_threads(&name, "plain");
        compile_quickly(&mut w, &format!("{name}.b()I"), 0);
        while !w.describe(step(B)).contains(&format!("{name}.b")) {
            w.must_step(step(B)).unwrap();
        }
        for _ in 0..100 {
            w.must_step(step(B)).unwrap();
        }
        while w.step(step(A)).unwrap() {}
        let ends = (0..3000).any(|_| !w.step(step(B)).unwrap());
        assert_eq!(ends, !is_stuck, "{name}");
    }
}

/// What a small method throws in C1's code has the frames and the words that it has in the interpreter, wherever the call is.
#[test]
fn a_method_that_c1_took_in_throws_as_if_it_was_called() {
    let name = "Joined$Throws";
    let mut w = java(name, "plain");
    while w.console(0).lines().count() < 15 {
        w.must_step(step(MAIN)).unwrap();
    }
    let of = format!("{name}.does(I[ILShapes$Shape;)Ljava/lang/String;");
    compile_quickly(&mut w, &of, 0);
    let id = w.jvm(0, 0).unwrap().compiled_of(method(&w, &of)).next().unwrap().0;
    // They are left only where all goes on in the method as it was.
    let calls = |id: u32| {
        w.jvm(0, 0).unwrap().disassemble(id).iter().filter(|i| i.contains("call") && i.contains(name)).count()
    };
    // And where a method calls itself for the second time.
    assert_eq!(calls(id), calls(method(&w, &of)) + 2);
    w.run_cooperative(u64::MAX).unwrap();
    let said = w.console(0);
    let lines: Vec<_> = said.lines().collect();
    assert_eq!(lines[..15], lines[15..]);
    assert!(lines[10].contains("element:") && lines[10].contains("twice:") && lines[10].contains("nested:"), "{said}");
}

/// The interpreter goes on where something is thrown in a method that C1 took in with its handler.
#[test]
fn a_handler_in_a_method_that_c1_took_in_catches_what_is_thrown_there() {
    let name = "Joined$Catches";
    let mut w = java(name, "plain");
    while w.console(0).lines().count() < 4 {
        w.must_step(step(MAIN)).unwrap();
    }
    let of = format!("{name}.all(I)Ljava/lang/String;");
    compile_quickly(&mut w, &of, 0);
    let id = w.jvm(0, 0).unwrap().compiled_of(method(&w, &of)).next().unwrap().0;
    // They are left only where all goes on in the method as it was.
    let calls = |id: u32| {
        w.jvm(0, 0).unwrap().disassemble(id).iter().filter(|i| i.contains("call") && i.contains("Joined")).count()
    };
    assert_eq!(calls(id), calls(method(&w, &of)));
    w.run_cooperative(u64::MAX).unwrap();
    let said = w.console(0);
    let lines: Vec<_> = said.lines().collect();
    assert_eq!(lines[..4], lines[4..]);
    assert!(lines[2].contains("Index 2 out of bounds") && lines[2].contains("Joined$Catches.all"), "{said}");
}

/// The loads that are left are those that another object, a call, a monitor or a way round the store can stand behind.
#[test]
fn c1_forgets_what_was_stored_at_calls_monitors_and_other_ways() {
    let mut w = java("Quick", "plain");
    while w.console(0).is_empty() {
        w.must_step(step(MAIN)).unwrap();
    }
    let count = |w: &World, id: u32, what: &str| {
        let code = w.jvm(0, 0).unwrap().disassemble(id);
        code.iter().filter(|i| i.contains(what) && i.contains("Plain")).count()
    };
    // Those of `kinds` are there twice, and those of `taken` only in the method as it was, for an object whose methods are others.
    // The third of `taken` is of a method of the JDK's, in its handler.
    let left = [(0, 1), (1, 2), (1, 1), (1, 1), (1, 1), (1, 1), (6, 10), (3, 2), (0, 0), (0, 2)];
    for (name, (loads, stores)) in QUICK.iter().zip(left) {
        let name = format!("Quick.{name}");
        compile_quickly(&mut w, &name, 0);
        let of = method(&w, &name);
        let id = w.jvm(0, 0).unwrap().compiled_of(of).next().unwrap().0;
        assert_eq!((count(&w, id, "GetField"), count(&w, id, "PutField")), (loads, stores), "{name}");
    }
}

/// HotSpot's interpreter has gone on to the next instruction, and its compilers' code has not. The lines are a real one's, with
/// `-Xint` and with `-Xcomp`.
#[test]
fn a_thread_that_waits_for_a_monitor_stands_after_the_instruction_unless_it_is_compiled() {
    let mut w = java("BlockedAt", "plain");
    while w.console(0).lines().count() < 2 {
        w.run(&Run { most: 1000, ..Run::default() }).unwrap();
    }
    let mut compiled = w.clone();
    w.run(&Run::default()).unwrap();
    assert_eq!(
        w.console(0),
        "BlockedAt.takes(BlockedAt.java:8)\nBlockedAt.whole(BlockedAt.java:12)\nBlockedAt.takes(BlockedAt.java:8)\n"
    );
    compile_quickly(&mut compiled, "BlockedAt.takes()V", 0);
    compiled.run(&Run::default()).unwrap();
    assert!(compiled.console(0).ends_with("BlockedAt.takes(BlockedAt.java:7)\n"), "{}", compiled.console(0));
    let mut w = java_by("openj9", "BlockedAt", "plain");
    w.run(&Run::default()).unwrap();
    assert!(w.console(0).starts_with("BlockedAt.takes(BlockedAt.java:7)\n"), "{}", w.console(0));
}

/// All that has code by then, the JDK's too, and what they call is taken in where C1 does that.
#[test]
fn whole_programs_print_the_same_with_every_method_compiled_by_c1() {
    for main in std::env::var("GUESTS")
        .as_deref()
        .unwrap_or("Quick Given Library Elements Handles Reflects Walks LoaderLeaks")
        .split(' ')
    {
        let mut w = java(main, "plain");
        let mut usual = w.clone();
        usual.run_cooperative(u64::MAX).unwrap();
        // Once at the beginning, and again when more has been called for the first time.
        for lines in [0, 3] {
            while w.console(0).lines().count() < lines && w.can().unwrap().contains(&step(MAIN)) {
                w.must_step(step(MAIN)).unwrap();
            }
            let mut made = 0;
            for m in 0..w.jvm(0, 0).unwrap().count_of_methods() {
                let jvm = w.jvm(0, 0).unwrap();
                if jvm.has_run(m) && jvm.compiled_of(m).next().is_none() {
                    made += w.step(Step::Quick(0, 0, m, 0)).is_ok() as u32;
                }
            }
            assert!(made > 100, "{main}: {made}");
        }
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), usual.console(0), "{main}");
    }
}

/// The same by C2, with any choices, so that what is called is often taken in with its own calls. `SEEDS=N` in the environment: N
/// runs of each.
#[test]
fn whole_programs_print_the_same_with_every_method_compiled_by_c2() {
    let mut last = std::env::var("FIRST").map_or(11, |t| t.parse().unwrap());
    for main in std::env::var("GUESTS").as_deref().unwrap_or("Library Elements Handles Reflects Walks Vars").split(' ')
    {
        let start = java(main, "plain");
        let mut usual = start.clone();
        usual.run_cooperative(u64::MAX).unwrap();
        for n in 0..std::env::var("SEEDS").map_or(1, |t| t.parse().unwrap()) {
            let mut w = start.clone();
            for lines in [0, 3] {
                while w.console(0).lines().count() < lines && w.can().unwrap().contains(&step(MAIN)) {
                    w.must_step(step(MAIN)).unwrap();
                }
                let mut made = 0;
                for m in 0..w.jvm(0, 0).unwrap().count_of_methods() {
                    let jvm = w.jvm(0, 0).unwrap();
                    if jvm.has_run(m) && jvm.compiled_of(m).next().is_none() {
                        let number = any(&mut last, [16, 0, 40][n % 3]);
                        match w.step(Step::Compile(0, 0, m, 0, number)) {
                            Ok(_) => made += 1,
                            Err(e) => println!("{main}: {}: {e}", w.jvm(0, 0).unwrap().disassemble(m).len()),
                        }
                    }
                }
                println!("{main}: {made} compiled");
                assert!(made > 100, "{main}: {made}");
            }
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), usual.console(0), "{main}, {n}, {last}");
        }
    }
}

/// In the middle of a method: the thread takes its locals with it.
#[test]
fn a_thread_goes_over_to_what_c1_made_of_a_loop() {
    let mut w = java("Quick", "plain");
    let mut usual = w.clone();
    usual.run_cooperative(u64::MAX).unwrap();
    while !w.machines[0].processes[0].whereabouts(0).contains("Quick.kinds") {
        w.must_step(step(MAIN)).unwrap();
    }
    let (method, at) = w.run_until_loop(MAIN).unwrap().unwrap();
    assert!(at > 0);
    w.must_step(Step::Quick(0, 0, method, at)).unwrap();
    w.must_step(Step::Over(0, 0, 0)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), usual.console(0));
}

/// JDK-8391181. Java doesn't allow it: the other thread's store came before the volatile one that this thread has seen.
/// Real JVMs, 21 and 25, were seen to do it on x86 and ARM.
#[test]
fn c1_gives_a_thread_its_own_old_value_over_a_volatile_load_that_shows_a_newer_one() {
    const OTHER: Who = (0, 0, 1);
    for (is_quick, has_quirk, seen) in [(false, true, "12"), (true, true, "11"), (true, false, "12")] {
        let mut w = java("Quick", "plain");
        w.machines[0].set_quirk("c1-keeps-own-stores", has_quirk).unwrap();
        while w.console(0).lines().count() < 4 {
            w.must_step(step(MAIN)).unwrap();
        }
        if is_quick {
            compile_quickly(&mut w, "Quick.one(LQuick;)I", 0);
        }
        assert!(w.run_until(MAIN, ".w = 1").unwrap());
        w.run_thread(OTHER).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).lines().nth(4), Some(seen));
    }
}

/// The same fault again: C1 thinks that nobody else has the object whose field it leaves a zero in, though it is in a static
/// field and a volatile load has shown another thread's store. Seen on real JVMs, 21 and 25. Without the quirk
/// a volatile load makes it forget.
#[test]
fn c1_leaves_out_a_zero_that_should_write_over_another_threads_value() {
    const OTHER: Who = (0, 0, 1);
    const WRITER: Who = (0, 0, 2);
    for (is_quick, has_quirk, last) in [(false, true, "1 0"), (true, true, "1 2"), (true, false, "1 0")] {
        let mut w = java("Quick", "plain");
        w.machines[0].set_quirk("c1-keeps-own-stores", has_quirk).unwrap();
        // It gets as far as where it waits for the first of the two threads.
        w.run_thread(MAIN).unwrap();
        w.run_thread(OTHER).unwrap();
        if is_quick {
            compile_quickly(&mut w, "Quick.made()I", 0);
        }
        while !w.machines[0].processes[0].whereabouts(0).contains("Quick.made") {
            w.must_step(step(MAIN)).unwrap();
        }
        until(&mut w, MAIN, ".v ");
        w.run_thread(WRITER).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).lines().last(), Some(last));
    }
}

const MODES: [&str; 13] = [
    "ints(LModes;I)J",
    "rarer(LModes;I)J",
    "longs(LModes;I)J",
    "small(LModes;I)J",
    "floats(LModes;I)J",
    "texts(LModes;I)Ljava/lang/String;",
    "statics(LModes;I)Ljava/lang/String;",
    "arrays(LModes;I)J",
    "atomics(LModes;I)J",
    "exact(LModes;I)I",
    "nothing(LModes;I)Ljava/lang/String;",
    "outside(LModes;I)Ljava/lang/String;",
    "wrong(LModes;I)Ljava/lang/String;",
];

/// Every access mode of a VarHandle for every kind of variable, also with what throws; and the atomic classes.
#[test]
fn accesses_by_a_var_handle_give_in_compiled_code_what_a_real_jvm_prints() {
    let expected = include_str!("guests/Modes.expected");
    let mut last = 7;
    for memory in ["plain", "arm", "arm-8.0", "power"] {
        let mut w = java("Modes", memory);
        while w.console(0).lines().count() < MODES.len() {
            if !w.step(step(MAIN)).unwrap() {
                w.must_step(Step::Drain(0, 0, 0)).unwrap();
            }
        }
        for bits in [0, 20, 40] {
            let mut w = w.clone();
            for m in MODES {
                compile(&mut w, &format!("Modes.{m}"), 0, any(&mut last, bits));
            }
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), expected, "{memory}");
        }
    }
}

/// It asks of which kind the array is, as the JDK's own code does by a cast. Without that it read and stored four bytes in an
/// array of bytes.
#[test]
fn a_var_handle_for_an_array_throws_in_compiled_code_for_one_of_another_kind() {
    let expected = include_str!("guests/WrongArrays.expected");
    for memory in ["plain", "arm", "power"] {
        let mut w = java("WrongArrays", memory);
        while !w.console(0).contains("now others") {
            if !w.step(step(MAIN)).unwrap() {
                w.must_step(Step::Drain(0, 0, 0)).unwrap();
            }
        }
        for (m, gives) in
            [("plain", "I"), ("ordered", "I"), ("store", "V"), ("swap", "Z"), ("ofBytes", "B"), ("ofBooleans", "Z")]
        {
            compile(&mut w, &format!("WrongArrays.{m}(Ljava/lang/Object;I){gives}"), 0, 0);
        }
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), expected, "{memory}");
    }
}

/// So they are no calls: of the JDK's methods for them none is left in the code.
#[test]
fn an_access_by_a_constant_var_handle_is_no_call() {
    let mut w = java("Modes", "plain");
    while w.console(0).lines().count() < MODES.len() {
        w.must_step(step(MAIN)).unwrap();
    }
    for m in ["ints(LModes;I)J", "longs(LModes;I)J", "small(LModes;I)J", "floats(LModes;I)J", "arrays(LModes;I)J"] {
        let m = format!("Modes.{m}");
        compile(&mut w, &m, 0, 0);
        let code = w.code(0, 0, &m).unwrap();
        let code = code.split_once("compiled from").unwrap().1;
        assert!(!code.contains("VarHandle"), "{code}");
    }
}

/// Plain ones move as the field's own do; and nothing passes one with an order, or an opaque one, in the compiler.
#[test]
fn only_plain_accesses_by_a_var_handle_come_in_either_order() {
    let in_order = ["0,0 11", "0,1 11", "0,11 11"];
    let any_order = ["0,0 11", "0,1 11", "0,10 11", "0,11 11"];
    for (name, which, expected) in [
        ("Plain", "", &in_order[..]),
        ("Plain", "a", &any_order),
        ("Plain", "b", &any_order),
        ("Opaque", "ab", &in_order),
        ("Releases", "ab", &in_order),
        ("ReleasesForNobody", "a", &in_order),
        ("ReleasesForNobody", "b", &any_order),
        ("Swaps", "ab", &in_order),
    ] {
        gives(&format!("Handled${name}"), which, &EVERY, expected);
    }
}

/// One by a handle and one by the field's name are the same to it.
#[test]
fn a_load_by_a_var_handle_becomes_one_with_the_fields_own() {
    let all = ["0,0 11", "0,1 11", "0,10 11", "0,101 11", "0,11 11", "0,111 11"];
    gives("Handled$ByBoth", "b", &EVERY, &all);
}

/// A plain load in a loop is made once, an opaque one each time.
#[test]
fn a_loop_that_waits_by_a_plain_get_never_ends_and_by_an_opaque_one_does() {
    for (name, is_stuck) in [("Waits", true), ("WaitsOpaquely", false)] {
        let name = format!("Handled${name}");
        let mut w = two_threads(&name, "plain");
        compile(&mut w, &format!("{name}.a()I"), 0, 0);
        // The first is in its loop before the other stores.
        while !w.describe(step(A)).contains(&format!("{name}.a")) {
            w.must_step(step(A)).unwrap();
        }
        for _ in 0..300 {
            w.must_step(step(A)).unwrap();
        }
        while w.step(step(B)).unwrap() {}
        let ends = (0..3000).any(|_| !w.step(step(A)).unwrap());
        assert_eq!(ends, !is_stuck, "{name}");
    }
}

/// The method that is called still makes an object, so C2 may take it in or not; if it does, what the constructor stores can reach
/// another thread behind the object.
#[test]
fn an_object_is_given_out_before_it_is_filled_if_the_method_that_makes_it_is_taken_in() {
    let name = "Handled$MakesAndGives";
    gives(name, "a", &[About::Next], &["0,1 00", "0,2 00"]);
    gives(name, "a", &[About::Nested, About::Next], &["0,0 00", "0,1 00", "0,2 00"]);
}

/// Behind a `MethodHandle` in a `static final` field the compiler finds the field's own load, or the method. In any other
/// field nobody knows which handle there is, so its call stays, which no load passes; nor does one pass a volatile load.
#[test]
fn what_is_behind_a_constant_method_handle_is_compiled_where_it_is_called() {
    let in_order = ["0,0 11", "0,1 11", "0,11 11"];
    for jvm in ["hotspot", "openj9"] {
        let given = |name: &str| {
            let name = format!("Calling${name}");
            compiled_in(two_threads_of(jvm, &name, "plain"), &name, "b", &[About::Next, About::Call])
        };
        for name in ["ByGetter", "ByMethod", "ByBoundHandle", "ByTest"] {
            assert!(given(name).contains("0,10 11"), "{name} on {jvm}");
        }
        assert_eq!(given("ByAnyHandle").iter().collect::<Vec<_>>(), in_order, "{jvm}");
        assert!(!given("ByVolatileGetter").contains("0,10 10"), "{jvm}");
        // C2 trusts the final fields of a record.
        assert!(given("ByRecord").contains("0,10 11") || jvm == "openj9");
    }
}

/// A loop that asks for a plain field by a constant handle asks once. HotSpot 21 and 25 and Semeru 21 and 25 were seen to
/// do so.
#[test]
fn a_loop_that_waits_by_a_constant_method_handle_never_ends() {
    for jvm in ["hotspot", "openj9"] {
        let name = "Calling$Waits";
        let mut w = two_threads_of(jvm, name, "plain");
        compile(&mut w, &format!("{name}.b()I"), 0, 0);
        while !w.describe(step(B)).contains(&format!("{name}.b")) {
            w.must_step(step(B)).unwrap();
        }
        for _ in 0..300 {
            w.must_step(step(B)).unwrap();
        }
        while w.step(step(A)).unwrap() {}
        for _ in 0..300 {
            w.must_step(step(B)).unwrap();
        }
        assert!(w.describe(step(B)).contains(&format!("{name}.b")), "{jvm}: {}", w.describe(step(B)));
    }
}

/// Loads pass a call that has to do with no memory: a clock, the class of an object, a sine. HotSpot 21 and 25 and Semeru 21
/// and 25 were seen to load once ahead of a loop with one of these; on a Semeru a loop that reads the clock ended.
#[test]
fn loads_pass_calls_that_have_to_do_with_no_memory() {
    let given = |jvm: &str, name: &str| {
        let name = format!("Passes${name}");
        compiled_in(two_threads_of(jvm, &name, "plain"), &name, "b", &[About::Next, About::Call])
    };
    for (name, on_openj9) in [("Clock", false), ("Above", false), ("Asks", true), ("Sine", true), ("Hash", false)] {
        assert_eq!(given("hotspot", name).contains("0,10 11"), name != "Hash", "{name}");
        assert_eq!(given("openj9", name).contains("0,10 11"), on_openj9, "{name}");
    }
}

/// `while (!done && System.nanoTime() < end)` loads `done` once in C2's code. Seen on HotSpot 21 and 25.
#[test]
fn a_loop_that_looks_at_the_clock_never_sees_a_plain_field_change() {
    // The second asks in a method of its own, which is taken in.
    let both = ["Passes$Until", "Passes$Helped"];
    for (jvm, name) in both.iter().flat_map(|n| [("hotspot", *n), ("openj9", *n)]) {
        let mut w = two_threads_of(jvm, name, "plain");
        compile(&mut w, &format!("{name}.b()I"), 0, 0);
        while !w.describe(step(B)).contains(&format!("{name}.b")) {
            w.must_step(step(B)).unwrap();
        }
        for _ in 0..300 {
            w.must_step(step(B)).unwrap();
        }
        while w.step(step(A)).unwrap() {}
        for _ in 0..600 {
            w.step(step(B)).unwrap();
        }
        let is_in = (0..100).any(|_| w.step(step(B)).unwrap() && w.describe(step(B)).contains(&format!("{name}.b")));
        assert_eq!(is_in, jvm == "hotspot", "{}", w.describe(step(B)));
    }
}

/// By a `Field` or a `Method` in a `static final` field that was made accessible, C2 finds the load. HotSpot 21 and 25 were
/// seen to load once ahead of a loop that waits by one. If it wasn't made accessible, the call looks at who calls and at a
/// volatile field. OpenJ9 calls it: loops there were seen to end.
#[test]
fn a_loop_that_waits_by_constant_reflection_never_ends_in_c2s_code() {
    loops_that_wait(&["WaitsByField", "WaitsByReflectedMethod"], &["WaitsByClosedField"]);
    loops_that_wait(&["WaitsByConstructor"], &["WaitsByClosedConstructor"]);
}

/// The target of a site in a `static final` field is a constant for C2, a volatile site's as well, until it is set: then
/// the code is thrown away. HotSpot 21 and 25 were seen to do both. OpenJ9 loads the target: all these loops were seen to
/// end on Semeru 21 and 25.
#[test]
fn a_loop_that_calls_by_a_site_sees_a_new_target_but_c2_loads_what_the_target_loads_once() {
    loops_that_wait(&["WaitsBySite", "WaitsByVolatileSite"], &["WaitsForTarget", "WaitsForVolatileTarget"]);
    // The site of an `invokedynamic`.
    loops_that_wait(&["WaitsByDynamicSite"], &["WaitsForDynamicTarget"]);
}

/// Of the classes in `Calling` whose `b` waits for what `a` does: whether the loop ends if `a` runs when it has begun. The
/// first ones never on HotSpot; all others do.
fn loops_that_wait(never_in_c2: &[&str], ends: &[&str]) {
    for (jvm, name) in never_in_c2.iter().chain(ends).flat_map(|n| [("hotspot", n), ("openj9", n)]) {
        let never = jvm == "hotspot" && never_in_c2.contains(name);
        let name = format!("Calling${name}");
        let mut w = two_threads_of(jvm, &name, "plain");
        compile(&mut w, &format!("{name}.b()I"), 0, 0);
        while !w.describe(step(B)).contains(&format!("{name}.b")) {
            w.must_step(step(B)).unwrap();
        }
        for _ in 0..300 {
            w.must_step(step(B)).unwrap();
        }
        while w.step(step(A)).unwrap() {}
        for _ in 0..30_000 {
            w.step(step(B)).unwrap();
        }
        let is_in = (0..300).any(|_| w.step(step(B)).unwrap() && w.describe(step(B)).contains(&format!("{name}.b")));
        assert_eq!(is_in, never, "{name} on {jvm}: {}", w.describe(step(B)));
        // Who sets a target waits for a thread in code that goes by the old one, and for no longer.
        while w.step(step(A)).unwrap() {}
        assert!(w.is_gone(A), "{name} on {jvm}: {}", w.describe(step(A)));
    }
}

/// Code behind a handle throws, and asks for the stack, as if it had been called.
#[test]
fn a_trace_from_behind_a_method_handle_is_the_same_in_compiled_code() {
    for jvm in ["hotspot", "openj9"] {
        let name = "Calling$Throws";
        let w = two_threads_of(jvm, name, "plain");
        let said = |mut w: World| {
            w.run_cooperative(u64::MAX).unwrap();
            w.console(0)
        };
        let expected = said(w.clone());
        assert!(expected.starts_with("4 asks:"), "{expected}");
        let b = format!("{name}.b()I");
        for takes in [false, true] {
            let way = |c: &Choice| (takes && c.about == About::Nested && c.what.contains("linkToStatic(")) as u32;
            let number = w.number_for((0, 0), method(&w, &b), 0, way).unwrap();
            assert_eq!(number > 0, takes, "{jvm}");
            let mut w = w.clone();
            compile(&mut w, &b, 0, number);
            assert_eq!(said(w), expected, "{jvm}, {takes}");
        }
    }
}

/// Of the methods taken in, a trace and a walk of the stack still tell.
#[test]
fn a_trace_tells_of_the_methods_that_were_taken_in() {
    let name = "Handled$Asks";
    let mut w = two_threads(name, "plain");
    let a = format!("{name}.a()I");
    for takes in [false, true] {
        let way = |c: &Choice| (takes && c.about == About::Nested && c.what.contains("Handled$")) as u32;
        let number = w.number_for((0, 0), method(&w, &a), 0, way).unwrap();
        assert_eq!(number > 0, takes);
        let mut w = w.clone();
        compile(&mut w, &a, 0, number);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0).trim(), "aa 1");
    }
    w.run_cooperative(u64::MAX).unwrap();
}

/// Two elements that a loop stores one after the other reach another thread in either order, if C2 stores several at once.
#[test]
fn a_vector_loops_stores_can_be_seen_in_either_order() {
    gives("Fills", "a", &[About::Loop, About::Next], &["0,0 00", "0,1 00", "0,11 00"]);
    gives("Fills", "a", &[About::Loop, About::Next, About::Vector], &["0,0 00", "0,1 00", "0,10 00", "0,11 00"]);
}

/// What a turn needs of the one before it is held, and an index past the end throws where it did.
#[test]
fn a_vector_loop_gives_one_thread_what_the_interpreter_does() {
    let (w, expected) = second_round("plain");
    let mut last = 3;
    let mut chose = BTreeMap::new();
    for name in ["shifts", "adds", "over", "arrays", "bigger"] {
        for n in 0..24 {
            // There is room for so many in a number, whatever is taken of them.
            let mut room = u64::MAX;
            let ways = |c: &Choice| {
                room /= c.of as u64;
                match c.about {
                    About::Loop => c.of - 1 - n % 3,
                    About::Next if room > 0 => any(&mut last, 8) as u32 % c.of,
                    About::Vector => 1,
                    _ => 0,
                }
            };
            let number = w.number_for((0, 0), method(&w, &full(name)), 0, ways).unwrap();
            let mut w = w.clone();
            compile(&mut w, &full(name), 0, number);
            let compiled = w.jvm(0, 0).unwrap().compiled_of(method(&w, &full(name))).next().unwrap().1;
            assert!(
                compiled.choices.iter().any(|c| c.about == About::Vector && c.taken == 1),
                "{:?}",
                compiled.choices
            );
            // With a vector's elements in any order.
            let mut chosen = 0u32;
            loop {
                chosen += w.step(Step::Element(0, 0, 0, any(&mut last, 5) as u32)).unwrap() as u32;
                if !w.step(step(MAIN)).unwrap() {
                    break;
                }
            }
            *chose.entry(name).or_insert(0) += chosen;
            same(&w, &expected);
        }
    }
    println!("{chose:?}");
    assert!(["shifts", "over", "arrays", "bigger"].iter().all(|n| chose[n] > 0), "{chose:?}");
}

/// OpenJ9's vectors take four turns at once, one statement after the other. So another thread can see the first store of a
/// later turn before the second of an earlier one, but none of the next four turns before these are done.
#[test]
fn openj9_stores_one_statement_of_four_turns_before_the_next() {
    let gives = |name: &str, free: &[About], expected: &[&str]| {
        let found = compiled_in(two_threads_of("openj9", name, "plain"), name, "a", free);
        assert_eq!(found.iter().map(|s| s.as_str()).collect::<Vec<_>>(), expected, "{name}");
    };
    let in_order = ["0,0 00", "0,1 00", "0,11 00"];
    gives("FillsTwo", &[About::Loop, About::Poll], &in_order);
    gives("FillsTwo", &[About::Loop, About::Poll, About::Vector], &["0,0 00", "0,1 00", "0,10 00", "0,11 00"]);
    gives("FillsTwoLater", &[About::Loop, About::Poll, About::Vector], &in_order);
}

/// The loops that real Semerus 21 and 25 make vectors of, and those that they don't. What one thread gets is the same,
/// also if two arrays are one or one of them is too short.
#[test]
fn openj9_makes_vectors_of_whole_loops_over_arrays_in_locals() {
    let made =
        "addInt addLong timesLong addFloat addDouble copyInt copyShort copyLong three same ahead shifted two chain local bits";
    let not = "addByte sums back down step when objects divide index fields mixed";
    let mut w = java_by("openj9", "Packs", "plain");
    let count = made.split(' ').chain(not.split(' ')).count();
    while w.console(0).lines().count() < count {
        w.must_step(step(MAIN)).unwrap();
    }
    let mut last = 5;
    for turns in [0, 1] {
        let mut w = w.clone();
        for name in made.split(' ').chain(not.split(' ')) {
            let full = format!("Packs.{name}()V");
            let ways = |c: &Choice| match c.about {
                About::Loop => c.of - 1 - turns,
                About::Poll | About::Vector => 1,
                _ => 0,
            };
            // Four turns of a short aren't enough for a vector.
            if (name, turns) == ("copyShort", 1) {
                continue;
            }
            let number = w.number_for((0, 0), method(&w, &full), 0, ways).unwrap();
            compile(&mut w, &full, 0, number);
            let code = w.code(0, 0, &full).unwrap();
            assert_eq!(code.contains("PutVector("), made.split(' ').any(|n| n == name), "{name}: {code}");
        }
        while w.step(Step::Element(0, 0, 0, any(&mut last, 5) as u32)).is_ok() && w.step(step(MAIN)).unwrap() {}
        let text = w.console(0);
        let lines: Vec<&str> = text.lines().collect();
        assert_eq!(lines[..count], lines[count..]);
    }
}

/// The vectors that these methods store when all loops become as wide as they can. What they print stays the same.
fn vectors_stored(jvm: &str, memory: &str, main: &str, names: &str, lines: usize) -> String {
    let mut w = java_by(jvm, main, memory);
    while w.console(0).lines().count() < lines {
        // It may have to wait for a store of its own.
        if !w.step(step(MAIN)).is_ok_and(|did| did) {
            w.must_step(Step::Drain(0, 0, 0)).unwrap();
        }
    }
    let mut usual = w.clone();
    usual.run_cooperative(u64::MAX).unwrap();
    let mut made = vec![];
    for name in names.split(' ') {
        let full = format!("{main}.{name}");
        let ways = |c: &Choice| match c.about {
            About::Loop => c.of - 1,
            About::Poll | About::Vector => 1,
            _ => 0,
        };
        let number = w.number_for((0, 0), method(&w, &full), 0, ways).unwrap();
        compile(&mut w, &full, 0, number);
        let code = w.code(0, 0, &full).unwrap();
        if let Some(at) = code.find("PutVector(") {
            let what: String = code[at + 10..].chars().take_while(|c| *c != ')').collect();
            made.push(format!("{}: {what}", name.split('(').next().unwrap()));
        }
    }
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), usual.console(0));
    made.join("; ")
}

/// There OpenJ9 has no vectors of products of longs, and C2 has 8 bytes at a time, of copies and of one value only.
#[test]
fn on_s390x_there_are_vectors_of_fewer_loops() {
    let names = "addInt()V addLong()V timesLong()V copyShort()V addByte()V";
    let made = |memory| vectors_stored("openj9", memory, "Packs", names, 27);
    assert_eq!(made("x86"), "addInt: Int, 4; addLong: Wide, 2; timesLong: Wide, 2; copyShort: Short, 8");
    assert_eq!(made("s390x"), "addInt: Int, 4; addLong: Wide, 2; copyShort: Short, 8");
    let filled =
        |memory| vectors_stored("hotspot", memory, "Compiles", "over(LCompiles$Box;I)I", 4 * METHODS.len() + 1);
    let calculated = |memory| vectors_stored("hotspot", memory, "Packs", "same()V", 27);
    assert_eq!((filled("x86").as_str(), calculated("x86").as_str()), ("over: Int, 8", "same: Int, 8"));
    assert_eq!((filled("s390x").as_str(), calculated("s390x").as_str()), ("over: Int, 2", ""));
}

/// As HotSpot has it for a RISC-V processor without the extension V.
#[test]
fn on_riscv_there_are_no_vectors() {
    let names = "over(LCompiles$Box;I)I";
    assert_eq!(vectors_stored("hotspot", "riscv", "Compiles", names, 4 * METHODS.len() + 1), "");
    let mut w = java("Compiles", "riscv");
    let said = w.machines[0].add_option("-XX:MaxVectorSize=16").unwrap_err();
    assert!(said.contains("this processor has no vectors"), "{said}");
}

/// C2 packs loads and stores of numbers only, so an array of references is filled one element after the other.
#[test]
fn a_vector_loop_stores_references_one_by_one() {
    let (w, _) = second_round("plain");
    let ways = |c: &Choice| match c.about {
        About::Loop => c.of - 1,
        About::Vector => 1,
        _ => 0,
    };
    let number = w.number_for((0, 0), method(&w, &full("bigger")), 0, ways).unwrap();
    let mut w = w.clone();
    compile(&mut w, &full("bigger"), 0, number);
    let jvm = w.jvm(0, 0).unwrap();
    let code = jvm.disassemble(jvm.compiled_of(method(&w, &full("bigger"))).next().unwrap().0).join("\n");
    assert!(code.contains("PutVector(Wide"), "{code}");
    assert!(!code.contains("Vector(Reference") && !code.contains("Vector(Any"), "{code}");
}

/// C2 takes the store of a new object's constructor into the object's initialization, so it is done before the object
/// is handed over, whatever is stored to the field later: nobody finds the field as it was before the constructor.
#[test]
fn the_store_of_a_new_objects_constructor_stays_though_a_later_one_writes_over_it() {
    let found = compiled("NewThenHandedOver", "a", &EVERY);
    assert!(found.iter().all(|o| !o.starts_with("0,0 ")), "{found:?}");
    assert!(found.iter().any(|o| o.starts_with("0,1 ")) && found.iter().any(|o| o.starts_with("0,2 ")), "{found:?}");
    // With no branch between, the hand-over is in the constructor's block, and there the two stores have no order: as
    // C2 has it where the constructor stores what it loaded. For a constant, as here, the model gives more than C2.
    let found = compiled("NewThenWrittenOver", "a", &EVERY);
    assert!(found.iter().any(|o| o.starts_with("0,0 ")), "{found:?}");
}

/// Every method of these packages of the JDK, with all that it refers to resolved. The compiler stops at some with a reason,
/// as at an abstract one, but it doesn't panic, and finds a place for each node. In a second or two each: it took minutes
/// for a large one when each value that joins only one was taken out by a pass over the whole graph. `PACKAGE`
/// says another package, `TIMES` how many choices each method gets.
fn each_method_is_compiled(package: &str, jvm: &str, memory: &str) -> usize {
    let times = std::env::var("TIMES").map_or(1, |t| t.parse().unwrap());
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::named(memory).unwrap(), &classes, "LoadsNamed").unwrap();
    m.set_jvm(jvm).unwrap();
    let names: Vec<String> =
        m.disk.jdk.as_ref().unwrap().below(package).filter_map(|f| f.strip_suffix(".class")).map(Into::into).collect();
    let lines: Vec<String> = names.iter().map(|n| n.replace('/', ".")).collect();
    m.disk.put("/names", lines.join("\n").into_bytes()).unwrap();
    let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
    w.run_cooperative(100_000_000).unwrap();
    let said = w.console(0);
    let missing = said.strip_suffix("done\n").unwrap_or_else(|| panic!("{said}\n{}", w.look("threads", 0).unwrap()));
    print!("{missing}");

    let Program::Jvm(jvm) = &mut w.machines[0].processes[0].program else { panic!("it has a JVM") };
    let is = |name: &str| names.iter().any(|n| name.strip_prefix(n.as_str()).is_some_and(|rest| rest.starts_with('.')));
    let all: Vec<u32> = (0..jvm.methods.len() as u32).filter(|m| is(&jvm.methods[*m as usize].name)).collect();
    let all: Vec<u32> = all.into_iter().filter(|m| jvm.resolve_ahead(*m).is_ok()).collect();
    let (mut last, mut compiled, mut stopped) = (1, 0, BTreeMap::new());
    let mut slowest = (std::time::Duration::ZERO, String::new());
    for m in all {
        let name = w.jvm(0, 0).unwrap().methods[m as usize].name.to_string();
        let begin = std::time::Instant::now();
        for n in 0..times {
            let number = if n == 0 { 0 } else { any(&mut last, 8 * n) };
            let one = std::panic::AssertUnwindSafe(|| w.step(Step::Compile(0, 0, m, 0, number)));
            match std::panic::catch_unwind(one).unwrap_or_else(|_| panic!("{name} with {number}")) {
                Ok(_) => compiled += 1,
                Err(why) => *stopped.entry(why.to_string()).or_insert(0) += 1,
            }
        }
        if begin.elapsed().as_secs() >= 2 * u64::from(times) {
            println!("slow: {name} {:?}", begin.elapsed());
        }
        slowest = slowest.max((begin.elapsed(), name));
    }
    println!("{compiled} times compiled; the slowest: {slowest:?}; {stopped:#?}");
    assert!(stopped.keys().all(|why| !why.contains("the compiler found no")), "{stopped:#?}");
    compiled
}

#[test]
fn each_method_of_a_package_of_the_jdk_is_compiled_or_refused() {
    let (package, least) = match std::env::var("PACKAGE") {
        Ok(package) => (package, 1),
        Err(_) => ("java/util/concurrent/".into(), 1000),
    };
    assert!(each_method_is_compiled(&package, "hotspot", "x86") >= least);
    assert!(each_method_is_compiled(&package, "openj9", "arm") >= least);
}

/// `Scanner$PatternLRUCache.forName` has a loop within a loop, and a load that each can make on its ways in instead. A load
/// that went from the one to the other was one that could go again, without an end.
#[test]
fn a_load_goes_round_two_loops_no_more_than_once() {
    assert!(each_method_is_compiled("java/util/Scanner$PatternLRUCache", "hotspot", "x86") > 0);
    assert!(each_method_is_compiled("java/util/Scanner$PatternLRUCache", "openj9", "arm") > 0);
}

/// The way that takes in the method of this class, if there is one; `others`: with a call for objects of other classes.
fn receiver(what: &str, class: &str, others: bool) -> u32 {
    let class = if others { format!("{class} or a call") } else { class.into() };
    let all = &what[what.rfind(": 1 ").unwrap() + 2..];
    let way = all.split(", ").find_map(|way| way.split_once(' ').filter(|(_, of)| *of == class));
    way.map_or(0, |(n, _)| n.parse().unwrap())
}

/// The ways of a method that takes in all that it calls, for objects of this class.
fn all_of(class: &'static str, others: bool, next: u32, place: u32) -> impl Fn(&Choice) -> u32 {
    move |c| match c.about {
        About::Receiver => receiver(&c.what, class, others),
        About::Nested => 1,
        About::Next => next,
        About::Place => place,
        _ => 0,
    }
}

/// With C2 or OpenJ9's compiler, and what it calls taken in.
fn with_buffers(jvm: &str, name: &str, class: &'static str, others: bool) -> BTreeSet<String> {
    let mut found = BTreeSet::new();
    for (next, place) in [(0, 0), (1, 0), (0, 1), (1, 1), (0, 2)] {
        let mut w = two_threads_of(jvm, name, "plain");
        for which in ["a", "b"] {
            let m = format!("{name}.{which}()I");
            let n = w.number_for((0, 0), method(&w, &m), 0, all_of(class, others, next, place)).unwrap();
            compile(&mut w, &m, 0, n);
            let code = w.code(0, 0, &m).unwrap();
            let code = code.split_once("compiled from").unwrap().1.split_once(" Receiver ").unwrap().0;
            let access = if which == "a" { "PutAt(Int, Plain)" } else { "GetAt(Int, Plain)" };
            assert!(code.contains(access), "{jvm}\n{code}");
            assert_eq!(code.contains("call virtual"), others, "{jvm}\n{code}");
        }
        found.extend(outcomes(w));
    }
    found
}

#[test]
fn compiled_code_accesses_the_memory_of_a_buffer_itself() {
    let (direct, in_heap) = ("java.nio.DirectByteBuffer", "java.nio.HeapByteBuffer");
    let one = ["0,0 10", "0,1 10", "1,0 10"];
    // The bytes are in the order that the buffer has, or the other way about: a check behind each load, which holds it.
    let filled = ["0,0 00", "0,1 00", "0,11 00"];
    for jvm in ["hotspot", "openj9"] {
        for (name, class, expected) in [
            ("BufferAccess$Direct", direct, one),
            ("BufferAccess$InHeap", in_heap, one),
            ("BufferAccess$Filled", direct, filled),
        ] {
            let found = with_buffers(jvm, name, class, jvm == "openj9");
            assert_eq!(Vec::from_iter(&found), expected, "{jvm}, {name}");
        }
    }
    // C2 has a call for other classes too, if it saw more than two.
    assert_eq!(Vec::from_iter(&with_buffers("hotspot", "BufferAccess$Direct", direct, true)), one);
}

/// A buffer of an arena that another thread closes: compiled code can't be stopped between its look at the arena and the
/// load, so who closes waits until it comes to its poll. From there it goes on in the interpreter, and looks again.
#[test]
fn who_closes_an_arena_waits_for_compiled_code_to_come_to_a_poll() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    for jvm in ["hotspot", "openj9"] {
        let mut m = java_machine("m0", Memory::plain(), &classes, "ClosesBuffer").unwrap();
        m.set_jvm(jvm).unwrap();
        m.add_option("--enable-preview").unwrap();
        let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
        for _ in 0..2 {
            until(&mut w, MAIN, "spawn");
            w.must_step(step(MAIN)).unwrap();
        }
        let m = "ClosesBuffer.read(Ljava/nio/ByteBuffer;I)I";
        let ways = all_of("java.nio.DirectByteBuffer", jvm == "openj9", 0, 0);
        let n = w.number_for((0, 0), method(&w, m), 0, ways).unwrap();
        compile(&mut w, m, 0, n);
        for turn in 0..2 {
            let mut w = w.clone();
            // It has seen that the arena is open, and hasn't read yet.
            assert!(w.run_until(A, "load memory@").unwrap());
            for _ in 0..turn {
                w.must_step(step(A)).unwrap();
                assert!(w.run_until(A, "load memory@").unwrap());
            }
            w.run_thread(B).unwrap();
            assert!(!w.step(step(B)).unwrap(), "{jvm}: it doesn't wait");
            let before = w.describe(step(A));
            let mut reads = 0;
            while !w.step(step(B)).unwrap() {
                reads += w.describe(step(A)).contains("load memory@") as u32;
                w.must_step(step(A)).unwrap();
            }
            assert_eq!(reads, 1, "{jvm}: from {before} to its poll");
            w.run_thread(B).unwrap();
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0).trim_end(), "Already closed | closed", "{jvm}");
        }
    }
}

/// Which method a call can come to alone, each JVM's compiler says by its own table of classes. For OpenJ9's a class that
/// was only loaded isn't there yet; one of which there is an array is, and so is an abstract one that overrides.
/// HotSpot's compilers count what was linked and can have objects.
#[test]
fn each_jvm_counts_the_classes_whose_method_a_call_can_come_to() {
    let asks = |w: &World, name: &str| {
        let seen = std::cell::RefCell::new(BTreeSet::new());
        let note = |c: &Choice| {
            seen.borrow_mut().insert(c.about == About::Receiver);
            false
        };
        w.compile_variants((0, 0), method(w, &format!("OneMethod.{name}")), 0, note, 10).unwrap();
        seen.into_inner().contains(&true)
    };
    let all = |jvm| {
        let mut w = java_by(jvm, "OneMethod", "plain");
        ["alone", "loaded", "array", "begun"].map(|stage| {
            while !w.console(0).contains(stage) {
                w.must_step(step(MAIN)).unwrap();
            }
            ["corners(LOneMethod$Shape;)I", "kind(LOneMethod$Plain;)I", "name(LOneMethod$Named;)I"].map(|m| asks(&w, m))
        })
    };
    assert_eq!(all("openj9"), [[false, false, true], [false, false, true], [true, false, true], [true, true, true]]);
    assert_eq!(all("hotspot"), [[false; 3], [false; 3], [false; 3], [true, false, false]]);
}

/// C2 takes a method in once within itself, and then what it loads there can come before what it loads outside. A call that
/// stays a call keeps them apart.
#[test]
fn c2_takes_a_method_in_once_within_itself() {
    let nested = |c: &Choice| [About::Nested, About::Recursion].contains(&c.about);
    let w = two_threads("LoadsInItself", "plain");
    let m = "Moves$LoadsInItself.b()I";
    let deepest = |w: &World, m: &str| {
        let numbers = w.compile_variants((0, 0), method(w, m), 0, nested, 100).unwrap();
        let taken = |n: &u64| {
            let mut w = w.clone();
            compile(&mut w, m, 0, *n);
            let of = w.jvm(0, 0).unwrap().compiled_of(method(&w, m)).next().unwrap().1;
            of.choices.iter().filter(|c| nested(c) && c.taken > 0).count()
        };
        numbers.iter().map(taken).max().unwrap()
    };
    // The method, and that in it.
    assert_eq!(deepest(&w, m), 2);
    let in_order = ["0,0 11", "0,1 11", "0,11 11"];
    // Also if it is taken in, but not in itself.
    gives("LoadsInItself", "b", &[About::Nested, About::Place, About::Next, About::Load], &in_order);
    let free = [About::Nested, About::Recursion, About::Place, About::Next, About::Load];
    gives("LoadsInItself", "b", &free, &["0,0 11", "0,1 11", "0,10 11", "0,11 11"]);
}

/// However often it is called: `FreqInlineSize`, which is another number on POWER. OpenJ9 weighs what the code does.
#[test]
fn c2_takes_no_method_in_that_is_too_large() {
    let stays = |jvm: &str, memory: &str| {
        let mut w = java_by(jvm, "TakesIn", memory);
        // Until all are linked.
        while w.console(0).is_empty() {
            if !w.step(step(MAIN)).unwrap() {
                w.must_step(Step::Drain(0, 0, 0)).unwrap();
            }
        }
        [173, 176, 323, 326].map(|bytes| {
            let m = format!("TakesIn.calls{bytes}(I)I");
            compile(&mut w, &m, 0, 0);
            let id = w.jvm(0, 0).unwrap().compiled_of(method(&w, &m)).next().unwrap().0;
            w.jvm(0, 0).unwrap().disassemble(id).iter().any(|i| i.contains("call"))
        })
    };
    assert_eq!(stays("hotspot", "x86"), [false, false, false, true]);
    assert_eq!(stays("hotspot", "power"), [false, true, true, true]);
    assert_eq!(stays("openj9", "x86"), [false; 4]);
}

#[test]
fn an_abstract_method_is_not_compiled() {
    for jvm in ["hotspot", "openj9"] {
        let mut w = java_by(jvm, "Loads", "plain");
        let m = method(&w, "java/lang/Runnable.run()V");
        let e = w.must_step(Step::Compile(0, 0, m, 0, 0)).unwrap_err();
        assert!(e.to_string().contains("has no bytecode to compile"), "{e}");
    }
}

/// Nor does it have bytecode once it was called and threw.
#[test]
fn a_native_method_that_no_library_has_is_not_compiled() {
    let mut w = java("Natives", "plain");
    w.run_cooperative(u64::MAX).unwrap();
    assert!(w.console(0).contains("UnsatisfiedLinkError"));
    for name in ["Natives.other()J", "Natives.of(Ljava/lang/String;[I)I"] {
        let m = method(&w, name);
        for step in [Step::Compile(0, 0, m, 0, 0), Step::Quick(0, 0, m, 0)] {
            let e = w.clone().must_step(step).unwrap_err();
            assert!(e.to_string().contains("has no bytecode to compile"), "{e}");
        }
    }
}
