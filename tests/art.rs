//! What Android's runtime does, with an Android system's own files: `ART_HOME` is its root. Without it nothing runs here.

use determino::drive::{java_machine_on, started, Run};
use determino::jvm::collect::Collects;
use determino::jvm::image::Image;
use determino::jvm::Ins;
use determino::memory::Memory;
use determino::os::{Machine, Program};
use determino::step::Step;
use determino::world::World;
use std::collections::BTreeSet;
use std::path::Path;

fn guests() -> std::path::PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/android")
}

/// Android's own machine with one of the guests, or None without its files.
fn machine(guest: &str) -> Option<Machine> {
    machine_on("plain", guest)
}

fn machine_on(memory: &str, guest: &str) -> Option<Machine> {
    let Ok(home) = std::env::var("ART_HOME") else {
        eprintln!("left out: no ART_HOME");
        return None;
    };
    let image = Image::of(Path::new(&home)).unwrap();
    let jar = guests().join(format!("{guest}.jar"));
    Some(java_machine_on(image, "art", Memory::named(memory).unwrap(), &jar, None, guest).unwrap())
}

/// The library's own threads are there from the start then, and the one for the heap hands on what was cleared.
#[test]
fn a_collection_from_outside_tells_the_program() {
    let Some(mut machine) = machine("Forgotten") else { return };
    machine.set_collects(Collects::Always);
    let mut w = World { machines: vec![started(machine).unwrap()], ..World::default() };
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), "");
    assert!(w.step(Step::Collect(0, 0, false)).unwrap());
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), "ends\ntrue\n");
}

/// Each change of a mark in an object is a compare-and-swap, also where the thread has the monitor already, and on x86 that is a
/// full barrier. An inflated monitor only counts there. One is inflated that somebody waited on, or whose object has a hash.
#[test]
fn on_x86_a_store_waits_on_where_an_inflated_monitor_is_entered_or_left_again() {
    let Some(machine) = machine_on("x86", "Orders") else { return };
    let mut w = World { machines: vec![started(machine).unwrap()], ..World::default() };
    for (monitor, is_inflated) in [("thin", false), ("hashed", true), ("waited", true)] {
        for what in ["Entered", "Left"] {
            let field = format!("{monitor}{what}");
            until(&mut w, &field);
            let has_come = w.machines[0].processes[0].memory.at_rest(0);
            assert_eq!(has_come, !is_inflated, "{field}");
        }
    }
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), "0 6\n");
}

/// Android's compiler has a quick mode of its own: another JVM's quick compiler doesn't take its place. Nor do another's
/// instructions.
#[test]
fn what_isnt_modelled_of_android_stops_by_name() {
    let Some(mut m) = machine("Orders") else { return };
    let e = m.processes[0].compile_quickly(0, 0).unwrap_err();
    assert!(format!("{e:?}").contains("baseline compile isn't modelled"), "{e:?}");
    let home = std::env::var("ART_HOME").unwrap();
    for memory in ["power", "s390x", "riscv", "armv7"] {
        let image = Image::of(Path::new(&home)).unwrap();
        let jar = guests().join("Orders.jar");
        let made = java_machine_on(image, "art", Memory::named(memory).unwrap(), &jar, None, "Orders");
        assert!(made.is_err_and(|e| e.contains("not for this processor")), "{memory}");
    }
}

/// `dalvikvm` knows none of HotSpot's options, and takes `-ea` without turning anything on.
#[test]
fn android_takes_its_own_options_and_no_jvms() {
    let Some(mut m) = machine("Asserts") else { return };
    for no in
        ["-XX:+UseSerialGC", "-XX:ActiveProcessorCount=2", "--enable-preview", "-Xshare:off", "-ea:Asserts", "-Xmn8m"]
    {
        let e = m.add_option(no).unwrap_err();
        assert!(e.contains("not an option that is modelled for Android's runtime"), "{no}: {e}");
    }
    for yes in ["-ea", "-esa", "-Xmx64m", "-Xms8m", "-Xss256k", "-Xint", "-Dgiven=yes"] {
        m.add_option(yes).unwrap_or_else(|e| panic!("{yes}: {e}"));
    }
    let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
    w.run(&Run::default()).unwrap();
    // A real one prints this with these options.
    assert_eq!(w.console(0), "false false false\n64\nyes\n");
}

/// What stands in the place of a method's code is done as the runtime itself does it, and never in a way that only OpenJ9 has.
#[test]
fn android_has_none_of_openj9s_ways_for_intrinsics() {
    let Some(m) = machine("Orders") else { return };
    let w = World { machines: vec![started(m).unwrap()], ..World::default() };
    let ways: BTreeSet<_> = w.jvm(0, 0).unwrap().intrinsics().into_iter().map(|i| i.1).collect();
    assert!(!ways.contains("compiled"), "{ways:?}");
}

/// Whoever says nothing gets Android's runtime, and nobody another JVM's rules under its library.
#[test]
fn only_androids_runtime_runs_its_library() {
    let Some(mut m) = machine("Orders") else { return };
    for name in ["hotspot", "openj9"] {
        assert!(m.set_jvm(name).is_err_and(|e| e.contains("can't run Android's class library")), "{name}");
    }
    m.set_jvm("art").unwrap();
    let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
    w.run(&Run::default()).unwrap();
    assert_eq!(w.console(0), "0 6\n");
}

/// The first thread alone until it stands before this. Where it waits for another thread or for a time, what can be done is.
fn until(w: &mut World, text: &str) {
    while !w.run_until((0, 0, 0), text).unwrap() {
        let next = w.can().unwrap().into_iter().next().unwrap_or_else(|| panic!("it never comes to {text}"));
        w.must_step(next).unwrap();
    }
}

/// The frames of a walk and the elements of a trace are made by code for each place a frame can be at: a walk made a
/// method for itself each time, and a trace one for each whole stack.
#[test]
fn walks_and_traces_of_ever_new_stacks_make_no_new_code_on_android() {
    let Some(m) = machine("Deeper") else { return };
    let mut w = World { machines: vec![started(m).unwrap()], ..World::default() };
    let mut after = |lines: usize| {
        while w.console(0).lines().count() < lines {
            assert!(w.run_cooperative(100_000).unwrap() > 0);
        }
        let j = w.jvm(0, 0).unwrap();
        (j.methods.len(), j.refs.len())
    };
    // Not to the end, where the classes for that are loaded.
    let (first, later) = (after(1), after(2));
    assert_eq!(first, later);
}

/// Until the program is past its first round: the methods are linked then.
fn compiles(memory: &str) -> Option<World> {
    let mut w = World { machines: vec![started(machine_on(memory, "Compiles")?).unwrap()], ..World::default() };
    until(&mut w, "ready");
    Some(w)
}

/// The methods of a class, but its first and the one that calls them.
fn methods(w: &World, class: &str) -> Vec<(u32, String)> {
    let j = w.jvm(0, 0).unwrap();
    let all =
        j.methods.iter().enumerate().filter(|(i, m)| j.compiled_of(*i as u32).next().is_none() && !m.code.is_empty());
    let its = all.filter(|(_, m)| m.name.starts_with(&format!("{class}.")));
    let its = its.filter(|(_, m)| !["main(", "all("].iter().any(|n| m.name.contains(&format!(".{n}"))));
    its.map(|(i, m)| (i as u32, m.name.to_string())).collect()
}

/// With the first choice everywhere, and with the last.
#[test]
fn compiled_methods_do_what_they_do_in_the_interpreter() {
    for (memory, last) in [("arm", false), ("arm", true), ("x86", false)] {
        let Some(mut w) = compiles(memory) else { return };
        for (m, name) in methods(&w, "Compiles") {
            let p = &mut w.machines[0].processes[0];
            let number = p.number_for(m, 0, |c| if last { c.of - 1 } else { 0 });
            let id = number.and_then(|n| p.compile(m, 0, n)).unwrap_or_else(|e| panic!("{name}: {e:?}"));
            println!("{memory} {last} {name}\n  {}", w.jvm(0, 0).unwrap().disassemble(id).join("\n  "));
        }
        w.run(&Run::default()).unwrap();
        let all = w.console(0);
        let (first, second) = all.trim_end().split_once('\n').unwrap_or_else(|| panic!("{all}"));
        assert_eq!(first, second, "{memory} {last}");
    }
}

/// The JIT compiles a loop that goes round for long, and its thread goes over to that code there.
#[test]
fn a_thread_goes_over_to_compiled_loops_and_ends_the_same() {
    for memory in ["arm", "x86"] {
        let Some(mut w) = compiles(memory) else { return };
        let mut loops = 0;
        for (m, name) in methods(&w, "Compiles") {
            let code = w.jvm(0, 0).unwrap().methods[m as usize].code.clone();
            let back = |(at, i): (usize, &Ins)| match *i {
                Ins::Goto(to) | Ins::If(_, to) | Ins::IfTwo(_, to) => (to as usize <= at).then_some(to),
                _ => None,
            };
            for first in code.iter().enumerate().filter_map(back).collect::<BTreeSet<_>>() {
                let p = &mut w.machines[0].processes[0];
                let number = p.number_for(m, first, |_| 0);
                number.and_then(|n| p.compile(m, first, n)).unwrap_or_else(|e| panic!("{name} from {first}: {e:?}"));
                loops += 1;
            }
        }
        let mut went_over = 0;
        let main = Step::Thread(0, 0, 0);
        // Its buffer can be full.
        while w.step(main).unwrap() || matches!(w.step(Step::Drain(0, 0, 0)), Ok(true)) {
            if w.machines[0].processes[0].can_osr(0) {
                w.must_step(Step::Over(0, 0, 0)).unwrap();
                went_over += 1;
            }
        }
        w.run(&Run::default()).unwrap();
        let all = w.console(0);
        let (first, second) = all.trim_end().split_once('\n').unwrap();
        assert_eq!(first, second, "{memory}");
        assert!(loops == 12 && went_over >= loops, "{loops} loops, {went_over} times");
    }
}

/// What a method's compiled code does to memory, in its order: loads and stores with the field's place, `v` if volatile, `s` for
/// a static one, `F` for a barrier, also the one behind a new object.
fn acts(w: &World, id: u32) -> String {
    let code = w.jvm(0, 0).unwrap().disassemble(id);
    let act = |l: &String| {
        let field = |rest: &str, what: &str| {
            let all: Vec<_> = rest.trim_end_matches(')').split(", ").collect();
            format!("{what}{}{}", if all[1] == "Volatile" { "v" } else { "" }, all[0])
        };
        let (is_get, is_put) = (l.strip_prefix("GetField("), l.strip_prefix("PutField("));
        match (is_get, is_put) {
            (Some(f), _) => Some(field(f, "L")),
            (_, Some(f)) => Some(field(f, "S")),
            _ if l.starts_with("GetElement") => Some("L[]".into()),
            _ if l.starts_with("PutElement") => Some("S[]".into()),
            _ if l.starts_with("get ") => Some("Ls".into()),
            _ if l.starts_with("put ") => Some("Ss".into()),
            _ if l.starts_with("new ") => Some(if l.ends_with("without a barrier") { "new" } else { "new F" }.into()),
            _ if l.contains("Fence") => Some("F".into()),
            _ if l == "Enter" || l == "Leave" => Some(l.to_string()),
            _ => None,
        }
    };
    code.iter().filter_map(act).collect::<Vec<_>>().join(" ")
}

/// As the listings have it that a real Android 17's `dex2oat64` and `oatdump` gave for the same file, for 64-bit ARM.
#[test]
fn compiled_methods_load_and_store_what_a_real_androids_do() {
    const ALL: [(&str, &str); 43] = [
        ("twice()", "L20"),
        ("overStore()", "L20 S24"),
        ("overOther(", "L20 S20 L20"),
        ("overVolatileLoad()", "L20 Lv16 L20"),
        ("overVolatileStore()", "L20 Sv16"),
        ("stored()", "S20"),
        ("overwritten()", "S20"),
        ("overwrittenOver()", "S24 S20"),
        ("overwrittenVolatile()", "S20 Sv16 S20"),
        ("sameStored()", "L20 S24"),
        ("spin()", "L20"),
        ("spinVolatile()", "Lv16"),
        ("sum(", "L20 S20"),
        ("sumArray(", "L20 L[] S20"),
        ("countStore(", "S24"),
        ("dead()", ""),
        ("deadVolatile()", ""),
        ("volTwice()", "Sv16 Sv16"),
        ("volLoads()", "Lv16 Lv16"),
        ("loadsOrder(", "L20 L24"),
        ("storesOrder(", "S20 S24 S28"),
        ("sink(", "L20 S24"),
        ("lock(", "Enter Ss Leave Enter Ls Leave"),
        ("nested(", "Enter Ss Enter Ls Leave Leave"),
        ("local()", "Ss Ls"),
        ("make()", "new S12 F"),
        ("makeSet()", "new S12 F S20"),
        ("pair(", "new F S[]"),
        ("publish()", "new F S8 Ss"),
        ("publishFinal()", "new S8 F Ss"),
        ("gone()", "Ls"),
        ("sunk(", "new F S8 Ss Ls"),
        ("wide(", "L[]"),
        ("ifElse(", "L20 S24 L20"),
        ("twoNew()", "new S8 new F S8 Ss"),
        ("given(", "L24"),
        ("meets(", "S20"),
        // The code for what comes behind the loop stands ahead of it.
        ("counts(", "L20 L20 S20"),
        ("moves(", "L[] S[] S[]"),
        ("narrow(", "S10 S8"),
        ("chain(", "L8 L20 S20"),
        ("mixes(", "L24 L28 S20"),
        ("copy(", "L[] S[]"),
    ];
    let Some(mut w) = compiles("arm") else { return };
    for (name, wanted) in ALL {
        let all = methods(&w, "Compiles");
        let start = format!("Compiles.{name}");
        let (m, name) = all.iter().find(|m| m.1.starts_with(&start)).unwrap_or_else(|| panic!("no {name}"));
        let number = w.machines[0].processes[0].number_for(*m, 0, |_| 0).unwrap();
        let id = w.machines[0].processes[0].compile(*m, 0, number).unwrap();
        assert_eq!(acts(&w, id), wanted, "{name}");
    }
}

/// On ARM an object's reference can be found in memory before what was stored in its ordinary field: compiled code has the
/// barrier between the allocation and that store. The interpreter has one at the constructor's end, and both have it there for a
/// final field.
#[test]
fn compiled_code_can_publish_an_object_before_its_ordinary_field() {
    for (method, class, is_compiled, can) in
        [("publish", "P", true, true), ("publish", "P", false, false), ("publishFinal", "Q", true, false)]
    {
        let Some(mut w) = compiles("arm-mixed") else { return };
        let field = class.to_lowercase();
        if is_compiled {
            let m = w.jvm(0, 0).unwrap().method_named(&format!("Compiles.{method}()V")).unwrap();
            let p = &mut w.machines[0].processes[0];
            let number = p.number_for(m, 0, |_| 0).unwrap();
            p.compile(m, 0, number).unwrap();
        }
        until(&mut w, ".a = 3");
        if class == "Q" {
            // The first was the other's.
            until(&mut w, "Compiles.p");
            until(&mut w, ".a = 3");
        }
        w.must_step(Step::Later(0, 0, 0)).unwrap();
        // The thread alone, until it stands before the store of the reference.
        until(&mut w, &format!("store Compiles.{field}"));
        // It can't go out before what waits ahead of a barrier.
        assert_eq!(w.step(Step::Thread(0, 0, 0)).unwrap(), can, "{method} {is_compiled}");
        assert!(w.can().unwrap().contains(&Step::Late(0, 0, 0, 0, 0)), "the field's store still waits");
    }
}

/// In a loop on ARM the compiler may swap loads, and a load and a store of different places. Nowhere else, and not on x86.
#[test]
fn only_in_loops_on_arm_the_compiler_swaps_loads() {
    for (memory, name, count) in
        [("arm", "copy(", 1), ("arm", "mixes(", 2), ("x86", "mixes(", 1), ("arm", "loadsOrder(", 1)]
    {
        let Some(w) = compiles(memory) else { return };
        let (m, _) = *methods(&w, "Compiles").iter().find(|m| m.1.contains(&format!(".{name}"))).unwrap();
        let all = w.compile_variants((0, 0), m, 0, |_| true, 99).unwrap();
        assert_eq!(all.len(), count, "{memory} {name}");
    }
}

/// Each guest, when it has done half of its steps, goes on with all methods compiled that were linked by then, the library's too.
/// It takes long. `GUESTS` names some, `LAST` takes the last choices.
#[test]
#[ignore]
fn guests_print_the_same_with_compiled_methods() {
    let some = std::env::var("GUESTS").unwrap_or_default();
    let mut all: Vec<_> = std::fs::read_dir(guests()).unwrap().map(|f| f.unwrap().path()).collect();
    all.retain(|f| f.extension().is_some_and(|e| e == "expected"));
    all.retain(|f| some.is_empty() || some.split(',').any(|s| f.file_stem().unwrap() == s));
    all.sort();
    let last = std::env::var("LAST").is_ok();
    let mut why: std::collections::BTreeMap<String, u32> = Default::default();
    let mut differ = vec![];
    for file in &all {
        let name = file.file_stem().unwrap().to_str().unwrap();
        let begin = || World { machines: vec![started(machine_on("arm", name).unwrap()).unwrap()], ..World::default() };
        let mut w = begin();
        let most = Run { most: 3_000_000_000, ..Run::default() };
        let Ok((_, steps)) = w.run(&most) else {
            println!("{name}: not in the interpreter");
            continue;
        };
        let (half, wanted) = (steps / 2, w.console(0).to_string());
        let mut w = begin();
        let _ = w.run(&Run { most: half, ..Run::default() });
        let p = &mut w.machines[0].processes[0];
        let Program::Jvm(j) = &p.program else { panic!("no JVM") };
        let count = j.methods.len() as u32;
        let (mut done, mut not) = (0, 0);
        for m in 0..count {
            let Program::Jvm(j) = &p.program else { unreachable!() };
            if j.methods[m as usize].code.is_empty() || j.compiled_of(m).next().is_some() {
                continue;
            }
            if std::env::var("SAY").is_ok() {
                eprintln!("{m} {}\n  {}", j.methods[m as usize].name, j.disassemble(m).join("\n  "));
            }
            let number = p.number_for(m, 0, |c| if last { c.of - 1 } else { 0 });
            match number.and_then(|n| p.compile(m, 0, n)) {
                Ok(_) => done += 1,
                Err(e) => {
                    not += 1;
                    if format!("{e:?}").contains("no bytecode") {
                        continue;
                    }
                    *why.entry(format!("{e:?}").split_whitespace().rev().take(6).collect::<Vec<_>>().join(" "))
                        .or_default() += 1;
                }
            }
        }
        let ended = w.run(&most);
        let same = w.console(0) == wanted;
        println!("{name}: {done} compiled, {not} not, {}", if same { "the same" } else { "DIFFERS" });
        // Compiled methods take other room on the stack, which this one fills.
        if !same && name != "EndsOfRoom" {
            let first = w
                .console(0)
                .lines()
                .zip(wanted.lines())
                .find(|(a, b)| a != b)
                .map(|(a, b)| (a.to_string(), b.to_string()));
            let lines = (w.console(0).lines().count(), wanted.lines().count());
            println!("  {first:?}, {lines:?} lines, last {:?}, ended {ended:?}", w.console(0).lines().last());
            differ.push(name.to_string());
        }
    }
    println!("{why:#?}");
    assert!(differ.is_empty(), "{differ:?}");
}

/// Each prints what it does on a real Android 17: see `tests/guests/android`.
#[test]
fn guests_print_what_they_do_on_android() {
    let mut all: Vec<_> = std::fs::read_dir(guests()).unwrap().map(|f| f.unwrap().path()).collect();
    all.retain(|f| f.extension().is_some_and(|e| e == "expected"));
    all.sort();
    let differs = |file: &std::path::PathBuf| {
        let name = file.file_stem().unwrap().to_str().unwrap();
        let mut w = World { machines: vec![started(machine(name)?).unwrap()], ..World::default() };
        let ended = w.run(&Run { most: 2_000_000_000, ..Run::default() });
        let (is, wanted) = (w.console(0), std::fs::read_to_string(file).unwrap());
        let first = is.lines().zip(wanted.lines()).find(|(a, b)| a != b);
        (is != wanted).then(|| format!("{name}: {first:?}, and it ended with {ended:?}"))
    };
    const AT_ONCE: usize = 4;
    let next = std::sync::atomic::AtomicUsize::new(0);
    let some = || {
        let more = || all.get(next.fetch_add(1, std::sync::atomic::Ordering::Relaxed));
        std::iter::from_fn(more).filter_map(differs).collect::<Vec<_>>()
    };
    let differ = std::thread::scope(|s| {
        let all: Vec<_> = (0..AT_ONCE).map(|_| s.spawn(some)).collect();
        all.into_iter().flat_map(|t| t.join().unwrap()).collect::<Vec<_>>()
    });
    assert!(differ.is_empty(), "{}", differ.join("\n"));
}

/// Prints the native methods that aren't there, and the others that are in the place of Java's.
#[test]
fn which_native_methods_are_missing() {
    let Some(mut m) = machine("Annotated") else { return };
    let Some(Program::Jvm(j)) = m.processes.first_mut().map(|p| &mut p.program) else { panic!("no JVM") };
    let [lacks, replaces] = j.natives();
    println!("lacks {}", lacks.join("\nlacks "));
    println!("replaces {}", replaces.join("\nreplaces "));
}

#[test]
#[ignore]
fn shows_methods() {
    let mut w = World { machines: vec![started(machine("Annotated").unwrap()).unwrap()], ..World::default() };
    w.run(&Run::default()).unwrap();
    let j = w.jvm(0, 0).unwrap();
    for (i, m) in j.methods.iter().enumerate() {
        if std::env::var("SHOW").unwrap().split(',').any(|s| m.name.contains(s)) {
            println!("{i} {} flags {:x}\n  {}", m.name, m.flags, j.disassemble(i as u32).join("\n  "));
        }
    }
}
