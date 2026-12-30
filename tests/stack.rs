//! Where a stack ends by itself. The depths are those of real JVMs that only interpret (`-Xint`), JDK 21 on Linux: a new
//! thread, and the calls that were entered. OpenJ9's are of Semeru. The guest is the program that they were measured with.

use determino::drive::{java_machine, started};
use determino::memory::Memory;
use determino::os::Machine;
use determino::world::{Step, World};
use std::path::Path;

fn depth_with(memory: &str, shape: &str, on: &str, with: impl Fn(&mut Machine)) -> i64 {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::named(memory).unwrap(), &classes, "Depth").unwrap();
    with(&mut m);
    m.set_arguments(&[shape, on].map(String::from));
    let mut w = World::default();
    w.add(started(m).unwrap());
    // Which processor it is matters here, and not what its memory does.
    w.must_step(Step::InOrder(0, 0, true)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    let said = w.console(0);
    said.trim().rsplit(' ').next().and_then(|n| n.parse().ok()).unwrap_or_else(|| panic!("{shape} {on}: {said}"))
}

fn depth(memory: &str, shape: &str, on: &str) -> i64 {
    depth_with(memory, shape, on, |_| ())
}

fn is_near(what: &str, is: i64, real: i64) {
    assert!((is - real).abs() <= 2, "{what}: {is} calls, and {real} on a real one");
}

#[test]
fn a_recursion_ends_where_that_of_a_real_interpreter_does() {
    let shapes = ["none", "one", "ten", "wide", "sync", "block", "operands", "unused", "lambda"];
    let intel = [10_728, 9_078, 5_619, 7_867, 9_078, 7_868, 6_942, 9_834, 5_131];
    let arm = [20_654, 17_703, 11_266, 15_490, 17_704, 15_491, 13_769, 17_703, 9_532];
    // Of 32-bit ARM only the first two were measured.
    for (memory, real) in [("plain", &intel[..]), ("arm", &arm[..]), ("armv7", &[6_573, 5_562])] {
        for (shape, real) in shapes.iter().zip(real) {
            is_near(&format!("{shape} on {memory}"), depth(memory, shape, "thread"), *real);
        }
    }
}

/// The least size is taken for a smaller one, and it is rounded up to a page. The main thread has what `-Xss` says, too.
#[test]
fn a_thread_can_ask_for_its_stack_and_an_option_sets_the_usual_one() {
    for (on, real) in [("size=1", 395), ("size=139264", 395), ("size=200000", 1_094)] {
        is_near(on, depth("plain", "none", on), real);
    }
    let with = |option: &str, on| depth_with("plain", "none", on, |m| m.add_option(option).unwrap());
    is_near("the least -Xss", with("-Xss136k", "thread"), 395);
    is_near("the same for main", with("-XX:ThreadStackSize=136", "main"), 394);
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
    let mut m = java_machine("m0", Memory::plain(), &classes, "Depth").unwrap();
    assert!(m.add_option("-Xss100k").unwrap_err().ends_with("Specify at least 136k"));
}

/// A limit in calls goes before the bytes.
#[test]
fn a_limit_in_calls_is_the_same_for_every_shape() {
    let with = |shape| depth_with("plain", shape, "main", |m| m.set_limits(500, 0));
    assert_eq!(with("none"), with("ten"));
}

/// Each JVM has its own bytes for a call: OpenJ9 fewer than HotSpot, and none for a synchronized block.
#[test]
fn openj9_has_its_own_depths() {
    let shapes = ["none", "one", "ten", "sync", "block", "operands", "lambda"];
    let real = [43_676, 26_206, 10_079, 32_757, 26_206, 14_559, 18_718];
    for (shape, real) in shapes.iter().zip(real) {
        let is = depth_with("plain", shape, "thread", |m| m.set_jvm("openj9").unwrap());
        is_near(&format!("{shape} on OpenJ9"), is, real);
    }
}
