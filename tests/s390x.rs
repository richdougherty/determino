//! Machines with IBM's s390x: the byte order, and what of a thread's stores can come late.

use determino::drive::{java_machine_on, started};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::world::{Step, World};
use std::path::Path;

fn new(jvm: &str, memory: &str, main: &str, arguments: &[String]) -> World {
    let home = match (jvm, std::env::var_os("SEMERU21_S390X")) {
        ("openj9", Some(home)) if memory == "s390x" => Image::of(Path::new(&home)),
        _ => Image::of_this_computer(),
    };
    let memory = Memory::named(memory).unwrap();
    let mut m = java_machine_on(home.unwrap(), "z", memory, Path::new("tests/guests/classes"), None, main).unwrap();
    m.set_jvm(jvm).unwrap();
    m.set_arguments(arguments);
    for package in ["jdk.internal.misc", "jdk.internal.vm.annotation"] {
        m.add_option(&format!("--add-exports=java.base/{package}=ALL-UNNAMED")).unwrap();
    }
    let mut w = World::default();
    w.add(started(m).unwrap());
    w
}

/// Numbers are read and written as bytes by the program, by the JDK, by both JVMs' own code, and by Linux for the program:
/// directory events, sockets, `epoll`. `s390x/`: what a real Semeru 21 for s390x printed, where it isn't what x86 prints.
/// With `SEMERU21_S390X`, that JDK's folder, OpenJ9 has its class library.
#[test]
fn programs_print_on_s390x_what_they_print_on_a_real_one() {
    let guests = Path::new("tests/guests");
    let all = "Bytes WatchedSteps Watches Sockets Streams Compared Coders WideTexts";
    let has_semeru = std::env::var_os("SEMERU21_S390X").is_some();
    std::thread::scope(|s| {
        for jvm in ["hotspot", "openj9"] {
            s.spawn(move || {
                let is_semeru = jvm == "openj9" && has_semeru;
                for main in all.split(' ').chain(["Told", "Library", "Vars"].into_iter().filter(|_| is_semeru)) {
                    let mut w = new(jvm, "s390x", main, &[]);
                    w.run_cooperative(u64::MAX).unwrap();
                    let file = format!("{main}.expected");
                    let folders = ["s390x", if is_semeru { "openj9/others" } else { "." }, "."];
                    let from = folders.map(|f| guests.join(f).join(&file));
                    let expected = std::fs::read_to_string(from.iter().find(|p| p.exists()).unwrap()).unwrap();
                    let said = w.console(0);
                    let differ = said.lines().zip(expected.lines()).find(|(is, should)| is != should);
                    assert_eq!(differ, None, "{main} on {jvm}");
                    assert_eq!(said.lines().count(), expected.lines().count(), "{main} on {jvm}");
                }
            });
        }
    });
}

/// The thread goes on alone to this step. A store of its own reaches memory only when it can't go on without that.
fn goes_to(w: &mut World, t: u32, text: &str) {
    while !w.describe(Step::Thread(0, 0, t)).contains(text) {
        if !w.step(Step::Thread(0, 0, t)).is_ok_and(|did| did) {
            w.must_step(Step::Drain(0, 0, t)).unwrap();
        }
    }
}

/// Both threads store before either loads.
fn both_stores_wait(memory: &str, own: bool) -> String {
    let arguments = if own { vec!["own".to_string()] } else { vec![] };
    let mut w = new("hotspot", memory, "OwnFirst", &arguments);
    for (t, step) in [(0, "spawn"), (0, "spawn"), (1, ".x = 1"), (2, ".y = 1")] {
        goes_to(&mut w, t, step);
        w.must_step(Step::Thread(0, 0, t)).unwrap();
    }
    goes_to(&mut w, 1, ".a = ");
    goes_to(&mut w, 2, ".b = ");
    w.run_cooperative(u64::MAX).unwrap();
    w.console(0).trim().to_string()
}

/// Both can miss the other's store. But a processor of s390x loads nothing from a place before its own stores to it are
/// done, so a thread that has looked at its own field has shown it to the other thread by then. x86 takes it from the buffer.
#[test]
fn a_thread_that_loads_its_own_store_has_shown_it_to_all_on_s390x() {
    assert_eq!([both_stores_wait("x86", false), both_stores_wait("s390x", false)], ["0 0", "0 0"]);
    assert_eq!([both_stores_wait("x86", true), both_stores_wait("s390x", true)], ["0 0", "0 1"]);
}
