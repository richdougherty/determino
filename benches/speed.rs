//! How fast one path goes, and what a copy costs. `cargo bench --bench speed`
//! With the name of a part it does that alone, so many times, and says no times: for `cost.sh`, which counts.

use determino::drive::java_machine;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::hint::black_box;
use std::path::Path;
use std::time::Instant;

/// The first thread stands before this. On x86 it can't go on by itself while its stores wait: they are let through.
fn reach(w: &mut World, text: &str) {
    while !w.run_until((0, 0, 0), text).unwrap() {
        assert!(w.next_request((0, 0, 0)).unwrap().is_some(), "gone before {text}");
        assert!(w.step(Step::Settle(0)).unwrap());
    }
}

fn main() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let world = |main: &str, memory| {
        let mut w = World::default();
        w.add(java_machine("m0", memory, &classes, main).unwrap());
        w
    };
    // Cargo adds `--bench` to the arguments.
    let args: Vec<String> = std::env::args().skip(1).filter(|a| a != "--bench").collect();
    if let [part, n] = &args[..] {
        let n: u64 = n.parse().expect("how many times");
        let mut w = world("Loop", Memory::plain());
        let steps = |w: &mut World, n| (0..n).for_each(|_| assert!(w.step(Step::Thread(0, 0, 0)).unwrap()));
        // The JDK's start is behind it, and the loop has begun.
        reach(&mut w, "/app/Loop.class");
        steps(&mut w, 10_000);
        match part.as_str() {
            "steps" => steps(&mut w, n),
            "copies" => (0..n).for_each(|_| drop(black_box(w.clone()))),
            "compares" => (0..n).for_each(|_| assert!(black_box(&w) == black_box(&w))),
            _ => panic!("steps, copies or compares"),
        }
        let status = std::fs::read_to_string("/proc/self/status").unwrap_or_default();
        println!("{}", status.lines().find(|l| l.starts_with("VmHWM")).unwrap_or("no peak known"));
        return;
    }
    let mut w = world("Hello", Memory::plain());
    let t = Instant::now();
    let n = w.run_cooperative(u64::MAX).unwrap();
    println!("Hello, the JDK's start included: {n} steps in {:.1} ms", t.elapsed().as_secs_f64() * 1e3);
    for round in 1..=3 {
        let mut w = world("Loop", Memory::plain());
        let t = Instant::now();
        let n = w.run_cooperative(u64::MAX).unwrap();
        let s = t.elapsed().as_secs_f64();
        println!(
            "Loop, round {round}: {n} steps in {s:.2} s: {:.1} million a second; said {}",
            n as f64 / s / 1e6,
            w.console(0).trim()
        );
    }
    for (what, files) in [("small", 0), ("with 1,000 files of 4 KB", 1000)] {
        let mut w = world("Buffers", Memory::x86());
        for i in 0..files {
            w.machines[0].disk.put(&format!("/data/{i}"), vec![i as u8; 4096]).expect("a new name");
        }
        reach(&mut w, "spawn");
        let time = |n: u32, f: &dyn Fn()| {
            let t = Instant::now();
            (0..n).for_each(|_| f());
            t.elapsed().as_secs_f64() / n as f64 * 1e6
        };
        let n = if files == 0 { 1000 } else { 200 };
        let text = w.written();
        println!(
            "a world, {what}: copy {:.1} us, compare {:.1} us, write {:.1} us, read {:.1} us, {} bytes written",
            time(n, &|| drop(black_box(w.clone()))),
            time(n, &|| assert!(black_box(&w) == black_box(&w))),
            time(n / 20, &|| drop(black_box(w.written()))),
            time(n / 20, &|| drop(black_box(World::read(&text).unwrap()))),
            text.len()
        );
    }
}
