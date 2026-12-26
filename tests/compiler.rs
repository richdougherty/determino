//! What the compiler makes of a method, and what other threads can see of that. Each test says which methods are compiled
//! and with which choices; nothing here waits for a method to get hot.

use determino::compiler::graph::{About, Choice};
use determino::drive::{java_machine, started, Who};
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::BTreeSet;
use std::path::Path;

const MAIN: Who = (0, 0, 0);

fn step((m, p, t): Who) -> Step {
    Step::Thread(m, p, t)
}

fn java(main: &str, memory: &str) -> World {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("guests/classes");
    let m = java_machine("m0", Memory::named(memory).unwrap(), &classes, main).unwrap();
    World { machines: vec![started(m).unwrap()], ..World::default() }
}

/// Its number.
fn method(w: &World, name: &str) -> u32 {
    w.jvm(0, 0).unwrap().method_named(name).unwrap_or_else(|| panic!("no method {name}"))
}

fn compile(w: &mut World, name: &str, entry: u32, number: u64) {
    let m = method(w, name);
    w.must(Step::Compile(0, 0, m, entry, number)).unwrap_or_else(|e| panic!("{name} with {number}: {e}"));
}

/// The numbers for all code that it can become, if only these choices are free.
fn all(w: &World, name: &str, entry: u32, free: &[About]) -> Vec<u64> {
    let free = |c: &Choice| free.contains(&c.about);
    w.jvm(0, 0).unwrap().compiles(method(w, name), entry, free, 5000).unwrap()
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

const METHODS: [&str; 21] = [
    "loads", "again", "stores", "kinds", "branches", "orders", "locks", "loop", "behind", "nested", "elements",
    "fails", "calls", "follows", "chooses", "sums", "owns", "kept", "before", "within", "ends",
];

fn full(name: &str) -> String {
    format!("Compiles.{name}(LCompiles$Box;I)I")
}

/// Before the second round, with the output that the interpreter gives of it.
fn second_round(memory: &str) -> (World, Vec<String>) {
    let mut w = java("Compiles", memory);
    while w.console(0).lines().count() < 4 * METHODS.len() + 1 {
        w.must(step(MAIN)).unwrap();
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
    let (w, expected) = second_round("plain");
    let mut last = 1;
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
    for (name, count) in [("sums", 2), ("ends", 1), ("behind", 0), ("follows", 0)] {
        let mut w = w.clone();
        compile(&mut w, &full(name), 0, 0);
        let (_, c) = w.jvm(0, 0).unwrap().compiled_of(method(&w, &full(name))).next().unwrap();
        assert_eq!(c.choices.iter().filter(|c| c.about == About::Poll).count(), count, "{name}");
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
            w.finish().unwrap();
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
                    w.must(over).unwrap();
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
    while !w.until(t, text).unwrap() {
        w.must(Step::Drain(t.0, t.1, t.2)).unwrap();
    }
}

/// Main has started both threads and does nothing more; neither has begun.
fn two_threads(name: &str, memory: &str) -> World {
    let mut w = java(&format!("Moves${name}"), memory);
    for _ in 0..2 {
        until(&mut w, MAIN, "spawn");
        w.must(step(MAIN)).unwrap();
    }
    w
}

/// What the program prints at the end, in all orders of what the two threads do in their methods. On the plain memory, so
/// that nothing but the compiler moves anything.
fn outcomes(mut w: World) -> BTreeSet<String> {
    for t in [A, B] {
        assert!(w.until(t, " Moves$").unwrap());
    }
    let (mut to_do, mut seen, mut out) = (vec![w], BTreeSet::new(), BTreeSet::new());
    while let Some(mut w) = to_do.pop() {
        for t in [A, B] {
            while w.describe(step(t)).contains(" own ") {
                w.must(step(t)).unwrap();
            }
        }
        let stands = [A, B].map(|t| w.describe(step(t)));
        let fields = stands[0].split(['@', '.']).nth(1).and_then(|n| n.parse::<u64>().ok());
        let fields =
            fields.map(|o| (0..12).map(|i| w.machines[0].processes[0].memory.at(o + 4 * i, 4)).collect::<Vec<_>>());
        let threads = serde_json::to_string(&w.machines[0].processes[0].threads[1..]).unwrap();
        if fields.is_some() && !seen.insert((threads, w.look("locks", 0), fields)) {
            continue;
        }
        assert!(seen.len() < 5000, "too many states");
        let ends = [stands[0].contains(".r = "), stands[1].contains(".s = ")];
        if ends == [true; 2] {
            w.finish().unwrap();
            out.insert(w.console(0).trim().to_string());
            continue;
        }
        for (t, _) in [A, B].into_iter().zip(ends).filter(|e| !e.1) {
            let mut next = w.clone();
            if next.step(step(t)).unwrap() {
                to_do.push(next);
            }
        }
    }
    out
}

/// The outcomes with these methods compiled, in all the ways that the free choices give.
fn compiled(name: &str, which: &str, free: &[About]) -> BTreeSet<String> {
    let w = two_threads(name, "plain");
    let mut worlds = vec![w];
    for m in which.chars() {
        let m = format!("Moves${name}.{m}()I");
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

const EVERY: [About; 12] = [
    About::Loop,
    About::Poll,
    About::Branch,
    About::Call,
    About::Load,
    About::Store,
    About::Leaves,
    About::Lock,
    About::Object,
    About::Index,
    About::Place,
    About::Next,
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
        w.finish().unwrap();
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
        assert!(w.until(t, " Moves$").unwrap());
    }
    for _ in 0..200 {
        w.must(step(A)).unwrap();
    }
    w.alone(B).unwrap();
    w
}

/// Whether the first thread comes to its method's end.
fn comes_out(w: &mut World) -> bool {
    for _ in 0..2000 {
        if w.describe(step(A)).contains(".r = ") {
            return true;
        }
        w.must(step(A)).unwrap();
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
    w.must(Step::Discard(0, 0, m)).unwrap();
    assert!(comes_out(&mut w));
    w.finish().unwrap();
    assert_eq!(w.console(0), "1,1 10\n");
}

/// The thread is in the interpreter's loop when the code is made, and goes over to it.
#[test]
fn a_thread_goes_over_to_the_compiled_code_of_the_loop_that_it_is_in() {
    let name = "Moves$Waits.a()I";
    let mut w = two_threads("Waits", "plain");
    assert!(w.until(A, " Moves$").unwrap());
    for _ in 0..50 {
        w.must(step(A)).unwrap();
    }
    assert!(!w.step(Step::Over(0, 0, 1)).unwrap());
    compile(&mut w, name, 0, 0);
    while !w.can().unwrap().contains(&Step::Over(0, 0, 1)) {
        w.must(step(A)).unwrap();
    }
    let mut stays = w.clone();
    w.must(Step::Over(0, 0, 1)).unwrap();
    for w in [&mut w, &mut stays] {
        for _ in 0..50 {
            w.must(step(A)).unwrap();
        }
        w.alone(B).unwrap();
    }
    assert!(comes_out(&mut stays));
    assert!(!comes_out(&mut w));
}
