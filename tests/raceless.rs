//! Programs for two threads without a data race, written by `scripts/raceless_programs.py`: Java promises that each prints
//! what some order of the two threads' statements prints. So whatever the compiler makes of their methods, and on
//! whatever memory, nothing is to come out that the interpreter on the plain memory can't give.
//!
//! As a rule the first six programs on `plain` memory, each compiled in two ways, and those of more than 3,000 states
//! left out. `RACELESS=first..last` takes those programs, `RACELESS_WAYS=n` so many numbers for each compile,
//! `RACELESS_MEMORY=plain,x86` those memories, `RACELESS_MOST=n` so many states. Both JVMs' compilers are asked, each by a
//! test of its own.
//!
//! The other way round, for programs with races: `RACELESS_SEEN=file` has lines `P3 outcome count` of what a real JVM
//! printed, for the programs of the class `RACELESS_NAME` in the folder `RACELESS_CLASSES`. Each is to be among what the
//! model gives on the memory `RACELESS_MEMORY` with the JVM `RACELESS_JVM`, interpreted or compiled in one of
//! `RACELESS_WAYS` ways.

use determino::drive::{java_machine, started, Who};
use determino::memory::Memory;
use determino::world::{Step, World};
use std::collections::BTreeSet;
use std::path::Path;

const MAIN: Who = (0, 0, 0);
const A: Who = (0, 0, 1);
const B: Who = (0, 0, 2);
/// More states than this, and a program is left out. `RACELESS_MOST=n` for another number.
const MOST: usize = 3_000;
const CLASS: &str = "Raceless$";

fn step((m, p, t): Who) -> Step {
    Step::Thread(m, p, t)
}

/// Main has started both threads and does nothing more; each stands at the call of its method.
fn two_threads(jvm: &str, name: &str, memory: &str) -> World {
    let classes = match std::env::var("RACELESS_CLASSES") {
        Ok(classes) => classes.into(),
        Err(_) => Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes"),
    };
    let mut m = java_machine("m0", Memory::named(memory).unwrap(), &classes, name).unwrap();
    m.set_jvm(jvm).unwrap();
    let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
    for _ in 0..2 {
        while !w.run_until(MAIN, "spawn").unwrap() {
            w.must_step(Step::Drain(0, 0, 0)).unwrap();
        }
        w.must_step(step(MAIN)).unwrap();
    }
    // Before the call, not in the method: what is compiled later is run from the next call on.
    for (t, call) in [(A, "call virtual a()I"), (B, "call virtual b()I")] {
        assert!(w.run_until(t, "$").unwrap());
        while !w.describe(step(t)).contains(call) {
            w.must_step(step(t)).unwrap();
        }
    }
    w
}

/// Which thread a step is one of: its text ends with machine/process/thread, and then more for some.
fn thread_of(s: &Step) -> Option<u32> {
    s.to_string().split(' ').next_back()?.split('/').nth(2)?.parse().ok()
}

/// What the program prints at the end, in all orders of what the two threads can do in their methods. None: too many.
fn outcomes(w: World, own: &str) -> Option<BTreeSet<String>> {
    let a = serde_json::to_value(w.machines[0].processes[0].threads.living(1)).unwrap();
    // The method's own locals are behind its object, and still 0.
    let slots = a.pointer("/body/Jvm/slots/values").unwrap().as_array().unwrap();
    let object = slots.iter().rev().filter_map(|v| v.as_u64()).find(|v| *v != 0).unwrap();
    // What the two share: the object, its arrays, which were made right after it, and what its fields lead to.
    let shared = |w: &World| -> Vec<i64> {
        let at = |from: u64| w.machines[0].processes[0].memory.at(from, 4);
        let mut all: Vec<i64> = (0..64).map(|i| at(object + 4 * i)).collect();
        // A reference is an eighth of its address.
        let far = all.clone().into_iter().map(|v| 8 * v as u64).filter(|a| (object + 256..1 << 32).contains(a));
        for other in far {
            all.extend((0..6).map(|i| at(other + 4 * i)));
        }
        all
    };
    let ours = ["Shapes$", "int[]@", own];
    let (mut to_do, mut seen, mut out) = (vec![w], BTreeSet::new(), BTreeSet::new());
    while let Some(mut w) = to_do.pop() {
        // What a thread does with its own locals and operands no other sees, nor what it loads or stores in the JDK's
        // own objects: those are no steps to choose. Its program's objects and arrays of numbers are.
        for t in [A, B] {
            loop {
                let text = w.describe(step(t));
                let is_access = text.contains(" load ") || text.contains(" store ");
                if !text.contains(" own ") && !(is_access && !ours.iter().any(|s| text.contains(s))) {
                    break;
                }
                // It may have to wait: for the lock, or for its own stores to be written.
                if !matches!(w.step(step(t)), Ok(true)) {
                    break;
                }
            }
        }
        let ends = [(A, ".r = "), (B, ".s = ")].map(|(t, text)| w.describe(step(t)).contains(text));
        let process = &w.machines[0].processes[0];
        let waits: Vec<String> = [1, 2]
            .iter()
            .map(|t| format!("{:?}{:?}", process.memory.waiting(*t), process.memory.put_off(*t)))
            .collect();
        let fields = shared(&w);
        let threads = serde_json::to_string(&process.threads.iter().skip(1).collect::<Vec<_>>()).unwrap();
        if !seen.insert((threads, w.look("locks", 0), fields, waits, ends)) {
            continue;
        }
        if seen.len() > std::env::var("RACELESS_MOST").map_or(MOST, |n| n.parse().unwrap()) {
            return None;
        }
        if ends == [true; 2] {
            w.run_cooperative(u64::MAX).unwrap();
            out.insert(w.console(0).trim().to_string());
            continue;
        }
        for s in w.can().unwrap() {
            let Some(t) = thread_of(&s) else { continue };
            let is_own = matches!(s, Step::Thread(..) | Step::Older(..) | Step::Later(..) | Step::Element(..));
            if !(1..=2).contains(&t) || matches!(s, Step::Over(..)) || is_own && ends[t as usize - 1] {
                continue;
            }
            let mut next = w.clone();
            if next.step(s).unwrap() {
                to_do.push(next);
            }
        }
    }
    Some(out)
}

fn compile(w: &mut World, name: &str, number: u64) -> Result<(), String> {
    let m = w.jvm(0, 0).unwrap().method_named(name).unwrap_or_else(|| panic!("no method {name}"));
    w.must_step(Step::Compile(0, 0, m, 0, number)).map(|_| ()).map_err(|e| e.to_string())
}

/// Both threads are in compiled code after their next step: or else nothing is asked of the compiler.
fn runs_compiled(w: &World) {
    for t in [A, B] {
        let mut w = w.clone();
        // Its first step can be one that says nothing of its code: a barrier, a lock.
        let mut texts = vec![];
        for _ in 0..12 {
            if !matches!(w.step(step(t)), Ok(true)) {
                break;
            }
            texts.push(w.describe(step(t)));
        }
        assert!(texts.iter().any(|t| t.contains(" compiled ")), "{texts:?}");
    }
}

fn next(last: &mut u64) -> u64 {
    *last = last.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
    *last >> 11
}

#[test]
fn ends_that_differ_only_in_an_object_that_a_thread_made_are_all_found() {
    let found = outcomes(two_threads("hotspot", "BoxedBetween", "plain"), "BoxedBetween").unwrap();
    assert_eq!(found, ["0 0", "1 0", "1 1"].map(String::from).into());
}

#[test]
fn compiled_code_shows_nothing_of_a_program_without_races_that_no_order_of_its_statements_gives() {
    compiled_code_shows_nothing_new("hotspot");
}

#[test]
fn code_that_openj9_compiles_shows_nothing_of_such_a_program_that_no_order_gives() {
    compiled_code_shows_nothing_new("openj9");
}

fn compiled_code_shows_nothing_new(jvm: &str) {
    let var = |name: &str| std::env::var(name).ok();
    let range = var("RACELESS").unwrap_or("0..6".into());
    let (first, last) = range.split_once("..").unwrap();
    let ways: u32 = var("RACELESS_WAYS").map_or(2, |n| n.parse().unwrap());
    let memories = var("RACELESS_MEMORY").unwrap_or("plain".into());
    let (mut wrong, mut left_out, mut seed) = (vec![], 0, 7);
    for i in first.parse::<u32>().unwrap()..last.parse().unwrap() {
        let name = format!("Raceless$P{i}");
        let began = std::time::Instant::now();
        let Some(allowed) = outcomes(two_threads(jvm, &name, "plain"), CLASS) else {
            left_out += 1;
            continue;
        };
        assert!(!allowed.is_empty(), "{name} ends in no way");
        println!("{name}: {} outcomes, {:?}", allowed.len(), began.elapsed());
        for memory in memories.split(',') {
            let began = two_threads(jvm, &name, memory);
            // The first: nothing compiled, so only the memory is asked.
            for way in 0..=ways {
                let mut w = began.clone();
                let numbers = [next(&mut seed), next(&mut seed)].map(|n| if way == 1 { 0 } else { n });
                if way > 0 {
                    let all =
                        ["a", "b"].iter().zip(numbers).map(|(m, n)| compile(&mut w, &format!("{name}.{m}()I"), n));
                    if let Some(e) = all.filter_map(Result::err).next() {
                        println!("{name}: {e}");
                        continue;
                    }
                    runs_compiled(&w);
                }
                let began = std::time::Instant::now();
                let Some(found) = outcomes(w, CLASS) else {
                    println!("{name} on {memory}, way {way}: left out, {:?}", began.elapsed());
                    left_out += 1;
                    continue;
                };
                if began.elapsed().as_secs() > 4 {
                    println!("{name} on {memory}, way {way}: {:?}", began.elapsed());
                }
                let more: Vec<&String> = found.difference(&allowed).collect();
                if !more.is_empty() {
                    let how = if way == 0 { "interpreted".to_string() } else { format!("compiled with {numbers:?}") };
                    wrong.push(format!("{name} on {memory}, {how}: {more:?} of {found:?}, allowed {allowed:?}"));
                    println!("{}", wrong.last().unwrap());
                }
            }
        }
    }
    println!("{left_out} left out for their size");
    assert!(wrong.is_empty(), "{}", wrong.join("\n"));
}

/// What a real JVM was seen to print is among what the model gives. Without a file of that there is nothing to do.
#[test]
fn what_a_real_jvm_printed_of_a_program_with_races_the_model_gives_too() {
    let var = |name: &str| std::env::var(name).ok();
    let Some(file) = var("RACELESS_SEEN") else { return };
    let class = var("RACELESS_NAME").unwrap_or("Raceless".into());
    let ways: u32 = var("RACELESS_WAYS").map_or(12, |n| n.parse().unwrap());
    let memory = var("RACELESS_MEMORY").unwrap_or("x86".into());
    let jvm = var("RACELESS_JVM").unwrap_or("hotspot".into());
    let mut seen: std::collections::BTreeMap<u32, BTreeSet<String>> = Default::default();
    for line in std::fs::read_to_string(file).unwrap().lines().filter(|l| l.starts_with('P')) {
        let (program, rest) = line[1..].split_once(' ').unwrap();
        let outcome = rest.rsplit_once(' ').unwrap().0;
        seen.entry(program.parse().unwrap()).or_default().insert(outcome.to_string());
    }
    let (mut missing, mut seed) = (vec![], 7);
    for (i, seen) in seen {
        let name = format!("{class}$P{i}");
        let began = two_threads(&jvm, &name, &memory);
        let (mut found, mut left_out) = (BTreeSet::new(), 0);
        for way in 0..=ways {
            // One of its size is too large in every way.
            if seen.is_subset(&found) || left_out > 1 {
                break;
            }
            let mut w = began.clone();
            let numbers = [next(&mut seed), next(&mut seed)].map(|n| if way == 1 { 0 } else { n });
            if way > 0 {
                let all = ["a", "b"].iter().zip(numbers).map(|(m, n)| compile(&mut w, &format!("{name}.{m}()I"), n));
                if let Some(e) = all.filter_map(Result::err).next() {
                    println!("{name}: {e}");
                    continue;
                }
                runs_compiled(&w);
            }
            if std::env::var("RACELESS_SHOW").is_ok() {
                let mut w = w.clone();
                println!("way {way}:");
                for _ in 0..30 {
                    println!("  {}", w.describe(step(A)));
                    if !matches!(w.step(step(A)), Ok(true)) {
                        break;
                    }
                }
            }
            match outcomes(w, &format!("{class}$")) {
                Some(more) => found.extend(more),
                None => left_out += 1,
            }
        }
        let more: Vec<&String> = seen.difference(&found).collect();
        if more.is_empty() {
            println!("{name}: all {} seen are among {}", seen.len(), found.len());
        } else if left_out > 0 {
            println!("{name}: undecided, it has too many states; {} of {} seen not found", more.len(), seen.len());
        } else {
            missing.push(format!("{name} on {memory}: seen {more:?}, and the model gives only {found:?}"));
            println!("{}", missing.last().unwrap());
        }
    }
    assert!(missing.is_empty(), "{}", missing.join("\n"));
}
