//! What HotSpot has code of its own for: digests, sums, ciphers and loops over arrays.

use crate::support::*;
use determino::drive::{Point, Run};
use determino::guest::Request;
use determino::jvm::collect::Collects;
use determino::memory::Memory;
use determino::world::{Step, World};

/// With `-XX:-` HotSpot leaves its own code for them out as well.
/// Those of `Digests` and `Hashed`.
const DIGESTS_IN_JAVA: [&str; 5] = [
    "-XX:-UseMD5Intrinsics",
    "-XX:-UseSHA1Intrinsics",
    "-XX:-UseSHA256Intrinsics",
    "-XX:-UseSHA512Intrinsics",
    "-XX:-UseSHA3Intrinsics",
];

#[test]
fn digests_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    let run = |m: Option<determino::os::Machine>, options: &[&str]| {
        let mut m = m?;
        options.iter().for_each(|o| m.add_option(o).unwrap());
        let mut w = World::default();
        w.add(m);
        let steps = w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Digests.expected"), "{options:?}");
        Some(steps)
    };
    let on_21 = || Some(from_the_start(CLASSES, "Digests", Memory::plain()).machines.remove(0));
    let (own, java) = (run(on_21(), &[]).unwrap(), run(on_21(), &DIGESTS_IN_JAVA).unwrap());
    // It is why there are intrinsics here.
    assert!(own * 3 < java, "{own} and {java} steps");
    run(machine_25("Digests"), &[]);
    run(machine_25("Digests"), &DIGESTS_IN_JAVA);
}

/// A block is one load and one store then, on a processor with store buffers, too.
#[test]
fn a_digest_takes_each_block_whole_if_told_to() {
    let steps = ["element", "whole"].map(|way| {
        let mut w = from_the_start(CLASSES, "Digests", Memory::x86());
        for name in ["MD5", "SHA1", "SHA256", "SHA512", "SHA3"] {
            w.must_step(format!("intrinsic 0/0/Use{name}Intrinsics/{way}").parse().unwrap()).unwrap();
        }
        let steps = w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Digests.expected"), "{way}");
        steps
    });
    assert!(steps[0] - steps[1] > 400_000, "{steps:?}");
}

/// Before the first load from the block that `Hashed` hashes, by HotSpot's code or by Java's.
fn until_it_hashes(w: &mut World) {
    let point = Point::Method("sun.security.provider.SHA2.implCompress0".into());
    w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
    until(w, MAIN, "load byte[]");
}

/// Each byte is a load of its own, so whoever hashes what another thread writes can see any part of it.
#[test]
fn a_digest_can_have_some_of_what_another_thread_stores_meanwhile() {
    for (before, between, seen) in
        [(0, 0, "saw 0 and 0\n"), (0, 2, "saw 0 and 2\n"), (1, 0, "saw 1 and 0\n"), (1, 1, "saw 1 and 2\n")]
    {
        let mut w = java("Hashed", Memory::plain());
        until_it_hashes(&mut w);
        until(&mut w, A, "store byte[]");
        let stores = |w: &mut World, n: usize| {
            for _ in 0..n {
                until(w, A, "store byte[]");
                w.must_step(step(A)).unwrap();
            }
        };
        stores(&mut w, before);
        w.must_step(step(MAIN)).unwrap();
        stores(&mut w, between);
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), seen);
    }
}

#[test]
fn sums_are_a_real_jvms_in_each_way() {
    let run = |m: Option<determino::os::Machine>, way: &str| {
        let mut w = World::default();
        w.add(m?);
        w.must_step(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
        let steps = w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Sums.expected"), "{way}");
        Some(steps)
    };
    let steps = ["element", "word", "whole", "off"].map(|way| {
        let m = from_the_start(CLASSES, "Sums", Memory::plain()).machines.remove(0);
        run(Some(m), way).unwrap()
    });
    assert!(steps[2] < steps[1] && steps[1] < steps[0] && steps[0] < steps[3], "{steps:?}");
    run(machine_25("Sums"), "element");
}

/// One that sums `Sums.SHARED`, before its first load of it. The other thread has nothing stored yet.
fn before_the_sum(kind: &str, places: [u32; 2], way: &str, memory: Memory) -> World {
    let mut w = from_the_start(CLASSES, "Sums", memory);
    w.machines[0].set_arguments(&[kind.into(), places[0].to_string(), places[1].to_string()]);
    w = start(w);
    w.must_step(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
    let method = match kind {
        "CRC32" => "java.util.zip.CRC32.updateBytes0",
        _ => "java.util.zip.CRC32C.updateBytes",
    };
    let run = Run { only: vec![MAIN], points: vec![(vec![], Point::Method(method.into()))], ..Run::default() };
    w.run(&run).unwrap();
    until(&mut w, A, "store byte[]");
    w
}

/// So many loads of the sum.
fn loads(w: &mut World, n: usize) {
    for _ in 0..n {
        until(w, MAIN, "load byte[]");
        w.must_step(step(MAIN)).unwrap();
    }
}

/// Another thread stores the first and then the last of the bytes. In one step the sum could have only neither or both.
#[test]
fn a_sum_can_have_some_of_what_another_thread_stores_meanwhile() {
    for (way, first) in [("element", 9), ("word", 2)] {
        let mut w = before_the_sum("CRC32", [8, 600], way, Memory::plain());
        loads(&mut w, first);
        w.run(&Run { only: vec![A], ..Run::default() }).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "saw 0 and 2\n", "{way}");
    }
}

/// HotSpot's code on x86 takes three pieces of 72 bytes at once. So it can miss the first store, though it sees the second one
/// at an earlier place. The JDK's Java code goes from front to back and can't.
#[test]
fn a_crc32c_is_loaded_in_the_order_of_hotspots_code() {
    let mut w = before_the_sum("CRC32C", [144, 60], "element", Memory::plain());
    // Four bytes of each piece: the third begins at 144.
    loads(&mut w, 12);
    w.run(&Run { only: vec![A], ..Run::default() }).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "saw 0 and 2\n");
}

/// A load that was put off is done at last after all others, and after the sum is through: nothing needed it until then.
#[test]
fn on_arm_a_sum_goes_on_without_a_load() {
    for kind in ["CRC32", "CRC32C"] {
        let mut w = before_the_sum(kind, [0, 600], "element", Memory::named("arm").unwrap());
        until(&mut w, MAIN, "load byte[]");
        w.must_step(Step::Later(0, 0, 0)).unwrap();
        loads(&mut w, 699);
        w.run(&Run { only: vec![A], ..Run::default() }).unwrap();
        w.must_step(Step::Settle(0)).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), "saw 1 and 0\n", "{kind}");
    }
}

/// Hash codes, equal strings and what is where in them: HotSpot's code takes a step for each load, and the JDK's many more.
#[test]
fn scans_of_arrays_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    let (own, java) = by_both("Scans", include_str!("../guests/Scans.expected"));
    assert!(own * 5 < java * 4, "{own} and {java} steps");
}

/// Where two arrays differ, and powers of large numbers by Montgomery's way.
#[test]
fn comparisons_and_powers_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    let (own, java) = by_both("Compared", include_str!("../guests/Compared.expected"));
    assert!(own * 2 < java, "{own} and {java} steps");
}

/// The steps by HotSpot's code and by the JDK's of a program that says what is expected in either way, on JDK 21 and 25.
fn by_both(guest: &str, expected: &str) -> (u64, u64) {
    let run = |m: Option<determino::os::Machine>, kind: &str, way: &str| {
        let mut w = World::default();
        w.add(m?);
        w.must_step(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
        let steps = w.run_cooperative(u64::MAX).unwrap();
        let said = w.console(0);
        let differ = said.lines().zip(expected.lines()).find(|(is, should)| is != should);
        assert_eq!(differ, None, "{way}, {kind}");
        Some(steps)
    };
    let on = |memory| Some(from_the_start(CLASSES, guest, memory).machines.remove(0));
    let (own, java) =
        (run(on(Memory::plain()), "JDK 21", "element").unwrap(), run(on(Memory::plain()), "JDK 21", "off").unwrap());
    run(on(Memory::named("arm").unwrap()), "ARM", "element");
    for way in ["element", "off"] {
        run(machine_25(guest), "JDK 25", way);
    }
    (own, java)
}

/// Texts, Base64, large numbers, ciphers or a curve.
fn coders(argument: &str, expected: &str, jdks: &[u16], ways: &[&str]) {
    for way in ways {
        for jdk in jdks {
            let machine = match jdk {
                21 => Some(from_the_start(CLASSES, "Coders", Memory::plain()).machines.remove(0)),
                28 => std::env::var("JDK28").ok().and_then(|home| new_with(&home, Memory::plain(), "Coders")),
                _ => machine_25("Coders"),
            };
            let Some(mut m) = machine else { continue };
            if !argument.is_empty() {
                m.set_arguments(&[argument.into()]);
            }
            let mut w = World::default();
            w.add(m);
            w.must_step(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
            w.run_cooperative(u64::MAX).unwrap();
            assert_eq!(w.console(0), expected, "{way} on {jdk}");
        }
    }
}

#[test]
fn texts_and_large_numbers_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    coders("", include_str!("../guests/Coders.expected"), &[21, 25, 28], &["element", "whole", "off"]);
}

#[test]
fn ciphers_are_a_real_jvms_by_hotspots_code_and_by_the_jdks() {
    coders("ciphers", include_str!("../guests/Coders-ciphers.expected"), &[21, 25, 28], &["element", "whole", "off"]);
}

/// In Java it takes minutes. JDK 21 has no intrinsic for it.
#[test]
fn a_key_agreement_on_p256_is_a_real_jvms_by_hotspots_code() {
    coders("curve", include_str!("../guests/Coders-curve.expected"), &[25, 28], &["element", "whole"]);
}

/// The JDK's methods that only calculate, each in one step with its arrays, by the Java code of each curve's numbers.
#[test]
fn key_agreements_and_signatures_are_a_real_jvms_with_whole_numbers() {
    let curves = ["secp256r1", "secp384r1", "secp521r1", "X25519", "X448", "Ed25519", "Ed448"].map(String::from);
    let on_21 = from_the_start(CLASSES, "Curves", Memory::plain()).machines.remove(0);
    for mut m in std::iter::once(on_21).chain(machine_25("Curves")) {
        m.set_arguments(&curves);
        let mut w = World::default();
        w.add(m);
        w.must_step("intrinsic 0/0/all/whole".parse().unwrap()).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Curves.expected"));
    }
}

/// Before the first load of the hash code that `Scans` makes of `SHARED`, and before the first store of the other thread.
fn before_the_hash_code(memory: Memory) -> World {
    let mut w = from_the_start(CLASSES, "Scans", memory);
    w.machines[0].set_arguments(&["meanwhile".into()]);
    w = start(w);
    let point = Point::Method("java.util.Arrays.hashCode".into());
    w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
    until(&mut w, MAIN, "load int[]");
    until(&mut w, A, "store int[]");
    w
}

#[test]
fn a_hash_code_can_have_some_of_what_another_thread_stores_meanwhile() {
    let all = Run { only: vec![A], ..Run::default() };
    let mut w = before_the_hash_code(Memory::plain());
    w.must_step(step(MAIN)).unwrap();
    w.run(&all).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "saw 0 and 2\n");
    // ARM can put the first load off, and does the others meanwhile.
    let mut w = before_the_hash_code(Memory::named("arm").unwrap());
    w.must_step(Step::Later(0, 0, 0)).unwrap();
    for _ in 1..8 {
        until(&mut w, MAIN, "load int[]");
        w.must_step(step(MAIN)).unwrap();
    }
    w.run(&all).unwrap();
    w.must_step(Step::Settle(0)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "saw 1 and 0\n");
}

/// Whether two bytes are equal is a branch: that waits for a load that was put off, and then goes the right way.
#[test]
fn on_arm_a_search_waits_for_the_byte_it_looks_at() {
    let mut w = from_the_start(CLASSES, "Scans", Memory::named("arm").unwrap());
    w.machines[0].set_arguments(&["beside".into()]);
    w = start(w);
    let started = Run {
        only: vec![MAIN],
        points: vec![(vec![], Point::Method("java.util.Arrays.hashCode".into()))],
        ..Run::default()
    };
    w.run(&started).unwrap();
    let mut later = 0;
    for method in ["java.lang.StringLatin1.indexOf", "java.lang.StringCoding.countPositives"] {
        for _ in 0..3 {
            let point = Point::Method(method.into());
            w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
            for _ in 0..5 {
                while !w.run_until(MAIN, "load byte[]").unwrap() {
                    w.must_step(Step::Settle(0)).unwrap();
                }
                later += w.step(Step::Later(0, 0, 0)).unwrap() as u32;
            }
        }
    }
    assert_eq!(later, 30);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Scans.expected"));
}

/// `Arrays.mismatch` and `equals` load from both arrays before they compare. If the first load is put off, the second is made all
/// the same, and equal arrays are equal.
#[test]
fn on_arm_a_comparison_loads_from_both_arrays_though_the_first_load_is_put_off() {
    let mut w = java("ComparedBeside", Memory::named("arm").unwrap());
    let to =
        |method: &str| Run { only: vec![MAIN], points: vec![(vec![], Point::Method(method.into()))], ..Run::default() };
    w.run(&to("ComparedBeside.compare")).unwrap();
    let mut later = 0;
    for _ in 0..10 {
        w.run(&to("jdk.internal.util.ArraysSupport.vectorizedMismatch")).unwrap();
        while !w.run_until(MAIN, "load byte[]").unwrap() {
            w.must_step(Step::Settle(0)).unwrap();
        }
        later += w.step(Step::Later(0, 0, 0)).unwrap() as u32;
    }
    assert_eq!(later, 10);
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "0 wrong\n");
}

/// The next element's load is made from where the copy began, and not from the element before it.
#[test]
fn on_arm_a_copys_next_load_is_not_made_from_the_one_before() {
    let mut w = java("HalfCopied", Memory::named("arm").unwrap());
    let point = Point::Line("HalfCopied.main".into(), 14);
    w.run(&Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() }).unwrap();
    let mut made_from = Vec::new();
    for _ in 0..2 {
        until(&mut w, MAIN, "load int[]");
        let Ok(Some(Request::Load { address, .. })) = w.next_request(MAIN) else { panic!("it stands before a load") };
        made_from.push(address);
        w.must_step(step(MAIN)).unwrap();
    }
    assert_eq!(made_from[0], made_from[1]);
}

/// HotSpot stops no thread in code of its own for an intrinsic, and a collection needs all to be stopped.
#[test]
fn no_collection_comes_in_the_middle_of_an_intrinsic() {
    let collect = Step::Collect(0, 0, false);
    let can = |w: &World| w.clone().step(collect).unwrap();
    for way in ["element", "off"] {
        let mut w = from_the_start(CLASSES, "Hashed", Memory::plain());
        w.machines[0].set_collects(Collects::Always);
        w.must_step(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
        w = start(w);
        until_it_hashes(&mut w);
        assert_eq!(can(&w), way == "off");
        until(&mut w, MAIN, "store int[]");
        assert_eq!(can(&w), way == "off");
        let rest = (0..100).position(|_| can(&w) || !w.step(step(MAIN)).unwrap());
        assert!(rest.is_some() && can(&w));
        w.must_step(collect).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert!(w.console(0).starts_with("saw "));
    }
}

/// Processors that put loads off do so here too. The digest waits for all of them.
#[test]
fn on_arm_the_loads_of_an_intrinsic_come_in_any_order() {
    let mut w = java("Hashed", Memory::named("arm").unwrap());
    until_it_hashes(&mut w);
    until(&mut w, A, "store byte[]");
    w.must_step(Step::Later(0, 0, 0)).unwrap();
    // It has read the other 63 bytes, and can't calculate yet.
    let mut loads = 0;
    loop {
        let is_load = w.describe(step(MAIN)).starts_with("0/0/0 load byte[]");
        if !w.step(step(MAIN)).unwrap() {
            break;
        }
        loads += is_load as u32;
    }
    assert_eq!((loads, &*w.describe(step(MAIN))), (63, "0/0/0 a value that isn't loaded yet"));
    w.must_step(step(A)).unwrap();
    w.must_step(Step::Settle(0)).unwrap();
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), "saw 1 and 0\n");
}

#[test]
fn an_intrinsic_is_off_from_the_start_by_hotspots_options() {
    let mut w = from_the_start(CLASSES, "Hello", Memory::plain());
    // HotSpot takes the first only after the option for its diagnostic ones.
    let names = "-XX:DisableIntrinsic=_countPositives";
    assert!(w.machines[0].add_option(names).unwrap_err().contains("only after -XX:+UnlockDiagnosticVMOptions"));
    for option in ["-XX:+UnlockDiagnosticVMOptions", names, "-XX:-SpecialStringEquals"] {
        w.machines[0].add_option(option).unwrap();
    }
    // A name that HotSpot doesn't have, or that isn't modelled, among others: none of them is off then.
    for none in
        ["-XX:-_countPositives", "-XX:DisableIntrinsic=SpecialStringEquals", "-XX:DisableIntrinsic=_dcbrt,_none"]
    {
        assert!(w.machines[0].add_option(none).is_err(), "{none}");
    }
    let off = |w: &World| {
        let all = w.jvm(0, 0).unwrap().intrinsics().into_iter();
        all.filter(|i| i.1 == "off").map(|i| i.0).collect::<Vec<_>>()
    };
    // The last is no JVM's: only a script switches it on.
    assert_eq!(off(&w), ["_countPositives", "SpecialStringEquals", "bignum"]);
    // Several names in one option, as HotSpot takes them: with commas, blanks or lines between.
    w.machines[0].add_option("-XX:DisableIntrinsic=_float16ToFloat,_floatToFloat16 _dcbrt\n_dsqrt").unwrap();
    let now = off(&w);
    for name in ["_float16ToFloat", "_floatToFloat16", "_dcbrt", "_dsqrt"] {
        assert!(now.contains(&name), "{name} of {now:?}");
    }
}

#[test]
fn an_intrinsic_is_switched_from_its_next_call_on() {
    let off: Step = "intrinsic 0/0/UseSHA256Intrinsics/off".parse().unwrap();
    let all: Step = "intrinsic 0/0/all/element".parse().unwrap();
    assert_eq!(
        [off, all].map(|s| s.to_string()),
        ["intrinsic 0/0/UseSHA256Intrinsics/off", "intrinsic 0/0/all/element"]
    );
    assert_eq!("intrinsic 0/0/sun.security.provider.SHA2.implCompress0/off".parse(), Ok(off));
    assert!("intrinsic 0/0/all/on".parse::<Step>().unwrap_err().contains("element, word, whole, vector, off"));
    assert!("intrinsic 0/0/UseSHA/off".parse::<Step>().unwrap_err().contains("UseSHA512Intrinsics"));
    let mut w = java("Hashed", Memory::plain());
    until_it_hashes(&mut w);
    let mut java = w.clone();
    java.must_step(off).unwrap();
    assert!(java != w);
    java = World::read(&java.written()).unwrap();
    let (in_java, own) = (java.run_cooperative(u64::MAX).unwrap(), w.run_cooperative(u64::MAX).unwrap());
    assert_eq!(java.console(0), w.console(0));
    // What is hashed after the first block takes the Java code.
    assert!(in_java > own + 10_000, "{in_java} and {own}");
}

/// By vector instructions, of 32 bytes each, and the rest one by one.
#[test]
fn a_copy_by_vector_instructions_gives_what_a_real_jvm_does() {
    for (memory, way) in [("plain", "vector"), ("arm", "vector"), ("plain", "element")] {
        let mut w = java("Copying", Memory::named(memory).unwrap());
        w.must_step(format!("intrinsic 0/0/java.lang.System.arraycopy/{way}").parse().unwrap()).unwrap();
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), include_str!("../guests/Copying.expected"), "{memory}, {way}");
    }
}

/// Of the first eight ints any can come first, and the ninth none before them.
#[test]
fn a_copys_elements_are_seen_in_any_order_if_a_vector_instruction_stores_them() {
    let mut w = java("Copying", Memory::plain());
    w.must_step("intrinsic 0/0/java.lang.System.arraycopy/vector".parse().unwrap()).unwrap();
    let copier = (0, 0, 1);
    until(&mut w, MAIN, "spawn");
    w.must_step(step(MAIN)).unwrap();
    until(&mut w, copier, "store int[]");
    let others = |w: &World| {
        let can = w.can().unwrap().into_iter();
        can.filter_map(|s| if let Step::Element(0, 0, 1, n) = s { Some(n) } else { None }).collect::<Vec<_>>()
    };
    assert_eq!(others(&w), [1, 2, 3, 4, 5, 6, 7]);
    let mut stored = vec![];
    for (first, left) in [(7, vec![1, 2, 3, 4, 5, 6]), (0, vec![2, 3, 4, 5, 6]), (3, vec![2, 4, 5, 6])] {
        w.must_step(Step::Element(0, 0, 1, first)).unwrap();
        // It is chosen.
        assert!(first == 0 || others(&w).is_empty());
        stored.push(w.describe(step(copier)));
        w.must_step(step(copier)).unwrap();
        assert_eq!(others(&w), left);
    }
    let of = |s: &String| s[s.find('[').unwrap()..].to_string();
    assert!(stored.iter().map(of).zip([7, 0, 3]).all(|(s, n)| s.ends_with(&format!("[{n}] = 1"))), "{stored:?}");
    assert!(!w.step(Step::Element(0, 0, 1, 7)).unwrap());
}

/// There the processor puts elements off, among them those of a vector whose others are done.
#[test]
fn on_arm_a_copys_elements_can_be_put_off_and_none_is_lost() {
    let mut w = java("Copying", Memory::named("arm").unwrap());
    w.must_step("intrinsic 0/0/java.lang.System.arraycopy/vector".parse().unwrap()).unwrap();
    let copier = (0, 0, 1);
    until(&mut w, MAIN, "spawn");
    w.must_step(step(MAIN)).unwrap();
    until(&mut w, copier, "load int[]");
    let (mut later, mut chosen) = (0, 0);
    for n in 0..60 {
        if n % 3 == 0 {
            chosen += w.step(Step::Element(0, 0, 1, n * 7 % 8)).unwrap() as u32;
        }
        if w.next_request(copier).unwrap().is_none() || !(n % 2 == 0 && w.step(Step::Later(0, 0, 1)).unwrap()) {
            w.step(step(copier)).unwrap();
        } else {
            later += 1;
        }
    }
    assert!(later > 5 && chosen > 2, "{later} and {chosen}");
    w.run_cooperative(u64::MAX).unwrap();
    assert_eq!(w.console(0), include_str!("../guests/Copying.expected"));
}

/// Numbers that are special and others, through each method that only calculates, and comparisons of strings: by the
/// machine's own code and by the JDK's, on both JDKs.
#[test]
fn what_only_calculates_and_compared_strings_are_a_real_jvms_by_the_machines_code_and_by_the_jdks() {
    let run = |mut m: determino::os::Machine, way: &str, arguments: &[String]| {
        m.set_arguments(arguments);
        let mut w = World::default();
        w.add(m);
        w.must_step(format!("intrinsic 0/0/all/{way}").parse().unwrap()).unwrap();
        let steps = w.run_cooperative(u64::MAX).unwrap();
        (steps, w.console(0).to_string())
    };
    let on_21 = || from_the_start(CLASSES, "Calculates", Memory::plain()).machines.remove(0);
    let (own, java) = (run(on_21(), "element", &[]), run(on_21(), "off", &[]));
    let real = include_str!("../guests/Calculates.expected");
    assert_eq!(own.1, real);
    assert_eq!(java.1, real);
    assert!(own.0 * 2 < java.0, "{} and {} steps", own.0, java.0);
    if let Some(m) = machine_25("Calculates") {
        assert_eq!(run(m, "element", &[]).1, real);
    }
    // Of these a real JVM may give another last digit than StrictMath; the machine's own code and the JDK's give the same.
    let functions = ["functions".to_string()];
    let on_25 = || machine_25("Calculates").into_iter();
    for (own, java) in std::iter::once((on_21(), on_21())).chain(on_25().zip(on_25())) {
        let (own, java) = (run(own, "element", &functions).1, run(java, "off", &functions).1);
        // NaNs of 16 bits: the processor's instruction keeps other bits of them than the Java code. Both are a real JVM's.
        let (own, own_halves) = own.split_once("all halves ").unwrap();
        let (java, halves) = java.split_once("all halves ").unwrap();
        assert_eq!((own_halves, halves), ("ce71a621696c528e\n", "46ffec438341fbe\n"));
        assert_eq!(own, java);
    }
}

/// Two strings of 26 characters: both coders, both arrays, and the bytes, 8, 8, 8 and 2 of each. Only these are steps, and
/// what brings the two strings and takes the answer.
#[test]
fn two_strings_are_compared_in_a_step_for_each_load() {
    let steps = |way: &str| {
        let mut w = from_the_start(CLASSES, "Calculates", Memory::plain());
        w.machines[0].set_arguments(&["same".into()]);
        w = start(w);
        w.must_step(format!("intrinsic 0/0/java.lang.String.equals/{way}").parse().unwrap()).unwrap();
        let until = |point: Point| Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() };
        w.run(&until(Point::Method("Calculates.same".into()))).unwrap();
        w.run(&until(Point::Method("java.io.PrintStream.println".into()))).unwrap().1
    };
    let (own, java) = (steps("element"), steps("off"));
    assert!(own <= 4 + 8 + 20, "{own} steps");
    assert!(java > 40, "{java} steps");
}

/// `charAt` and `length`, by the machine's own code and by the JDK's: the same characters, and the same exceptions from the same
/// methods. Of eight characters each takes its three loads, and what the loop and the calls need.
#[test]
fn the_parts_of_a_string_are_found_in_a_step_for_each_load() {
    let real = include_str!("../guests/CharsAt.expected");
    let steps = |way: &str, memory: &str| {
        let mut w = start(from_the_start(CLASSES, "CharsAt", Memory::named(memory).unwrap()));
        for method in ["charAt", "length"] {
            w.must_step(format!("intrinsic 0/0/java.lang.String.{method}/{way}").parse().unwrap()).unwrap();
        }
        let until = |point: Point| Run { only: vec![MAIN], points: vec![(vec![], point)], ..Run::default() };
        w.run(&until(Point::Method("CharsAt.eight".into()))).unwrap();
        let steps = w.run(&until(Point::Method("java.io.PrintStream.println".into()))).unwrap().1;
        w.run_cooperative(u64::MAX).unwrap();
        assert_eq!(w.console(0), real, "{way}");
        steps
    };
    for memory in ["plain", "x86", "arm"] {
        let (own, java) = (steps("element", memory), steps("off", memory));
        assert!(own * 2 < java, "{own} and {java} steps");
    }
    assert!(steps("element", "plain") < 8 * 20 + 30);
}
