//! Machines whose JVM is OpenJ9. What is expected was printed by a real one, Semeru 21.0.13 (`guests/openj9/build.sh`).

use determino::drive::{java_machine_on, started, Java};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::os::Machine;
use determino::world::World;
use std::path::Path;

fn new(folder: &str, main: &str, quirks: &[(&str, bool)]) -> Machine {
    new_on(Image::of_this_computer().unwrap(), folder, main, quirks)
}

fn new_on(jdk: Image, folder: &str, main: &str, quirks: &[(&str, bool)]) -> Machine {
    let mut m = java_machine_on(jdk, "j9", Memory::plain(), Path::new(folder), None, main).unwrap();
    m.has_jvm("openj9").unwrap();
    // How deep it goes, that never comes back.
    m.limits(3000, 0);
    quirks.iter().for_each(|(name, on)| m.quirk(name, *on).unwrap());
    m
}

fn printed(m: Machine) -> String {
    let mut w = World::default();
    w.add(started(m).unwrap());
    w.finish().unwrap();
    w.console(0)
}

fn own(main: &str) -> String {
    std::fs::read_to_string(format!("guests/openj9/{main}.expected")).unwrap()
}

#[test]
fn openj9_words_errors_and_names_itself_its_own_way() {
    let mut m = new("guests/openj9/classes", "Tells", &[]);
    // Without a seed objects are numbered from 1 on.
    m.seed(1);
    assert_eq!(printed(m), own("Tells"));
}

#[test]
fn openj9_has_one_thread_for_references_and_finalizers_and_its_queues_give_the_oldest_first() {
    assert_eq!(printed(new("guests/openj9/classes", "OneThread", &[])), own("OneThread"));
}

#[test]
fn openj9s_remove_gives_nothing_to_who_comes_second_unless_the_quirk_is_off() {
    assert_eq!(printed(new("guests/openj9/classes", "Removes", &[])), own("Removes"));
    let without = new("guests/openj9/classes", "Removes", &[("openj9-remove-null", false)]);
    assert_eq!(printed(without), "a reference: 1, nothing: 0\n");
}

#[test]
fn a_jvm_has_its_own_quirks_only() {
    let mut m = new("guests/openj9/classes", "Tells", &[]);
    let names: Vec<_> = m.all_quirks().into_iter().map(|q| q.0).collect();
    assert!(names.contains(&"openj9-remove-null") && !names.contains(&"c1-keeps-own-stores"), "{names:?}");
    assert!(m.quirk("c1-keeps-own-stores", true).is_err());
    m.has_jvm("hotspot").unwrap();
    assert!(m.quirk("openj9-remove-null", true).is_err());
    assert!(m.has_jvm("jikes").is_err());
    let mut m = started(m).unwrap();
    assert!(m.has_jvm("openj9").unwrap_err().contains("has begun"));
}

/// Without the JDK, `None`.
fn on_25(main: &str) -> Option<Machine> {
    let home = std::env::var("JDK25").unwrap_or("/usr/lib/jvm/java-25-openjdk-amd64".into());
    match Image::of(Path::new(&home)) {
        Ok(jdk) => Some(new_on(jdk, "guests/openj9/classes", main, &[])),
        Err(_) => {
            eprintln!("not run: no JDK 25 at {home}");
            None
        }
    }
}

/// On 25 virtual threads wait apart: a notice is for the newest of them that isn't interrupted, and only then for others.
#[test]
fn on_25_a_notice_is_for_the_newest_virtual_thread() {
    if let Some(m) = on_25("Newest") {
        assert_eq!(printed(m), own("Newest"));
    }
}

#[test]
fn on_25_openj9_has_the_same_words_and_the_same_way_with_references() {
    for main in ["Tells", "OneThread", "Removes"] {
        let Some(mut m) = on_25(main) else { return };
        m.seed(1);
        assert_eq!(printed(m), own(main), "{main}");
    }
}

/// One world can have both, and a second JVM on a machine is what its first is.
#[test]
fn a_machine_with_openj9_stands_beside_one_with_hotspot() {
    let jdk = Image::of_this_computer().unwrap();
    let classes = Path::new("guests/openj9/classes");
    let hotspot = java_machine_on(jdk, "hs", Memory::plain(), classes, None, "Removes").unwrap();
    let mut w = World::default();
    w.add(started(hotspot).unwrap());
    w.add(started(new("guests/openj9/classes", "Removes", &[])).unwrap());
    let second = Java { main: "Removes", ..Java::default() };
    w.java(1, &second, true).unwrap();
    w.finish().unwrap();
    assert_eq!(w.console(0), "a reference: 1, nothing: 0\n");
    assert_eq!(w.console(1), own("Removes").repeat(2));
}

/// Programs that say something else on HotSpot: errors' words, reflection, monitors that aren't held, a wait that is
/// interrupted, handles of arrays.
#[test]
fn programs_print_on_openj9_what_they_print_on_a_real_one() {
    for main in include_str!("../guests/openj9/others.txt").lines() {
        let expected = std::fs::read_to_string(format!("guests/openj9/others/{main}.expected")).unwrap();
        assert_ne!(expected, std::fs::read_to_string(format!("guests/{main}.expected")).unwrap());
        assert_eq!(printed(new("guests/classes", main, &[])), expected, "{main}");
    }
}
