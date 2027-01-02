use super::*;
use printed::{Out, Style};

/// One that signs itself, made for this: C=NZ, O="Ngā, Pou", CN=" One  Two", from 2020-02-29 to 2050-01-01.
const ONE: &[u8] = include_bytes!("one.der");

fn read(all: &[u8]) -> Result<Certificate, Wrong> {
    Certificate::read(&mut Reader(all))
}

#[test]
fn a_certificate_is_read_and_written_as_it_was() {
    let one = read(ONE).unwrap();
    assert_eq!(one.written(), ONE);
    assert_eq!((one.version, one.depth(), one.flags()), (2, 3, 0x100 | 1 | 2 | 0x10 | 0x20 | 0x2000));
    assert_eq!(one.issued(&one), 0);
    let mut out = Out::default();
    out.styled(&one.subject, Style::Spaced);
    assert_eq!(out.all(), br#"C = NZ, O = "Ng\C4\81, Pou", CN = " One  Two""#);
    let mut out = Out::default();
    out.styled(&one.subject, Style::Rfc2253);
    assert_eq!(out.all(), br"CN=\ One  Two,O=Ng\U0101\, Pou,C=NZ");
    let mut out = Out::default();
    out.certificate(&one, 1 << 7 | 1 << 9, None).unwrap();
    let text = String::from_utf8(out.all()).unwrap();
    assert!(text.contains("Serial Number:\n            12:34:56:78:90:ab:cd:ef:12:34\n"), "{text}");
    assert!(text.contains("Not Before: Feb 29 00:00:00 2020 GMT\n"), "{text}");
    assert!(text.contains("X509v3 Basic Constraints: critical\n                CA:TRUE, pathlen:3\n"), "{text}");
    assert!(text.contains("                DNS:a.example, IP Address:10.0.0.1\n"), "{text}");
}

/// Whatever byte is wrong, it is read or refused.
#[test]
fn a_wrong_byte_is_no_end() {
    for i in 0..ONE.len() {
        for n in [0, 1, 0x20, 0x80, 0xff] {
            let mut all = ONE.to_vec();
            all[i] ^= n;
            if let Ok(c) = read(&all) {
                c.flags();
                let mut out = Out::default();
                let _ = out.certificate(&c, 0, None);
            }
            let _ = List::read(&mut Reader(&all));
            let _ = pem::unbundled(&all, false);
        }
    }
}

#[test]
fn names_are_the_same_without_regard_to_spaces_and_cases() {
    let name = |text: &str, tag: u8| {
        let entry = item(SEQUENCE, &[&[6, 3, 0x55, 4, 3], &item(tag, &[text.as_bytes()])]);
        Name::read(&mut Reader(&item(SEQUENCE, &[&item(SET, &[&entry])]))).unwrap()
    };
    assert!(name("  A  b\tC ", UTF8).is_same(&name("a B c", 19)));
    assert!(!name("a b", UTF8).is_same(&name("ab", UTF8)));
    // Its characters aren't compared.
    assert!(!name("A b", 27).is_same(&name("a b", 27)));
}

#[test]
fn a_time_may_be_elsewhere() {
    let time =
        |text: &str| Time::read(UTC_TIME, text.as_bytes(), true).map(|t| (t.year, t.month, t.day, t.hour, t.minute));
    assert_eq!(time("200229233000-0100"), Some((2020, 3, 1, 0, 30)));
    assert_eq!(time("200229233000+0100"), Some((2020, 2, 29, 22, 30)));
    assert_eq!(time("500101000000+0001"), Some((1949, 12, 31, 23, 59)));
    assert_eq!((time("210229000000Z"), time("200101000000"), time("200101000000+2400")), (None, None, None));
}

#[test]
fn a_bundle_by_the_loose_rules_is_read() {
    let strict = pem::bundled(&[ONE.to_vec()]);
    let count = |all: &[u8]| match pem::unbundled(all, false) {
        Ok(pem::Bundled::Certificates(all)) => Ok(all.len()),
        Ok(_) => unreachable!("asked for certificates"),
        Err(w) => Err(w),
    };
    assert_eq!(count(&strict), Ok(1));
    let held = Reader(&strict).takes(SEQUENCE).unwrap().0;
    let loose = [&[0x30, 0x80], held, &[0, 0]].concat();
    assert_eq!(count(&loose), Ok(1));
    assert_eq!(count(&loose[..loose.len() - 2]), Err(UNTOLD));
    assert_eq!(count(ONE), Err(UNTOLD));
}

#[test]
fn a_block_is_read_by_its_lines() {
    let text = |lines: &[&str]| {
        let mut block = pem::Block::new(pem::Wants::PublicKey);
        lines.iter().chain(&[""]).find_map(|l| block.takes(l.as_bytes().to_vec())).unwrap()
    };
    let (begins, ends) = ("-----BEGIN PUBLIC KEY-----", "-----END PUBLIC KEY-----");
    assert_eq!(text(&["x", begins, "AQID", ends]).unwrap().1, [1, 2, 3]);
    assert_eq!(text(&["-----BEGIN X-----", "AQID", "-----END X-----", begins, "AQ==", ends]).unwrap().1, [1]);
    assert_eq!(text(&[begins, "AQI", ends]), Err(("PEM", "BAD_BASE64_DECODE")));
    assert_eq!(text(&[begins, "AQID"]), Err(("PEM", "BAD_END_LINE")));
    assert_eq!(text(&["AQID"]), Err(("PEM", "NO_START_LINE")));
    assert_eq!(text(&[begins, ends]), Err(("PEM", "NO_DATA")));
    // However long its lines are, and with a header before.
    assert_eq!(text(&[begins, " ", "A", "QIDBA", " ", "==", ends]).unwrap().1, [1, 2, 3, 4]);
}
