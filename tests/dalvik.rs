//! Programs as DEX files, on a HotSpot with its own class library: what `jvm/android/dalvik.rs` makes of their code does what their
//! bytecode does.

use determino::drive::Run;
use determino::drive::{java_machine_on, started};
use determino::jvm::image::Image;
use determino::memory::Memory;
use determino::os::Program;
use determino::world::World;
use std::path::Path;

fn printed(home: &str, classes: &Path, main: &str) -> Result<String, String> {
    let mut m = java_machine_on(Image::of(Path::new(home))?, "dex", Memory::plain(), classes, None, main)?;
    for p in &mut m.processes {
        if let Program::Jvm(j) = &mut p.program {
            j.reads_dex_files();
        }
    }
    let mut w = World { machines: vec![started(m)?], ..World::default() };
    let ended = w.run(&Run { most: 300_000_000, ..Run::default() });
    let out = w.console(0);
    match ended {
        Ok(_) => Ok(out),
        Err(e) => Err(format!("{e:?} after {out}")),
    }
}

#[test]
fn programs_as_dex_files_print_what_they_print_as_class_files() {
    let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/dex");
    let home = std::env::var("JAVA_HOME").unwrap_or("/usr/lib/jvm/java-21-openjdk-amd64".into());
    for main in [
        "AbstractSpecial",
        "Appends",
        "Arithmetic",
        "ByInterfaces",
        "Bytes",
        "Copying",
        "Elements",
        "Entering",
        "Nans",
        "Streams",
        "Tasks",
        "Virtuals",
    ] {
        let expected = std::fs::read_to_string(format!("tests/guests/{main}.expected")).unwrap();
        assert_eq!(printed(&home, &classes, main).unwrap(), expected, "{main}");
    }
}

/// `DEX_GUESTS` is a folder of them, made with `tests/guests/dex/build.sh`. `DEX_ONLY`: of one guest alone.
#[test]
fn all_guests_print_as_dex_files_what_they_print_as_class_files() {
    let Ok(folder) = std::env::var("DEX_GUESTS") else { return eprintln!("left out: no DEX_GUESTS") };
    let only = std::env::var("DEX_ONLY").ok();
    let home = std::env::var("JAVA_HOME").unwrap();
    let mut all: Vec<_> = std::fs::read_dir("tests/guests").unwrap().map(|f| f.unwrap().path()).collect();
    all.retain(|f| f.extension().is_some_and(|e| e == "expected"));
    all.sort();
    let (mut same, mut wrong) = (0, 0);
    for path in all {
        let main = path.file_stem().unwrap().to_str().unwrap().to_string();
        // What two loaders have to agree on is asked of class files' calls alone.
        if main.starts_with("Agrees") {
            continue;
        }
        if only.as_ref().is_some_and(|o| *o != main) || !Path::new(&folder).join(format!("{main}.class")).exists() {
            continue;
        }
        let expected = std::fs::read_to_string(&path).unwrap();
        eprintln!("{main}");
        let is = std::panic::catch_unwind(|| printed(&home, Path::new(&folder), &main));
        match is {
            Ok(Ok(out)) if out == expected => same += 1,
            Ok(Ok(out)) => {
                wrong += 1;
                if only.is_some() {
                    std::fs::write("target/dex.out", &out).unwrap();
                }
                let differ = out.lines().zip(expected.lines()).find(|(is, should)| is != should);
                println!("{main}: {differ:?}");
            }
            Ok(Err(e)) => {
                wrong += 1;
                println!("{main}: {}", e.chars().take(400).collect::<String>());
            }
            Err(_) => {
                wrong += 1;
                println!("{main}: a panic");
            }
        }
    }
    println!("{same} same, {wrong} not");
    assert_eq!(wrong, 0);
}
