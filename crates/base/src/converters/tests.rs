//! Those converters that need no table. All of them, with the tables of a real system, are in the guest `Charsets`.

use super::*;

fn library() -> Library {
    Library { names: names::Names::default(), files: BTreeMap::new(), read: Mutex::default(), all: OnceLock::new() }
}

fn converter(name: &str, about: About) -> (Library, Converter) {
    let library = library();
    let mut c = library.open(name).expect("one without a table");
    c.encodes_instead = Instead { malformed: about, unmappable: about, with: vec![b'?' as u16] };
    c.decodes_instead = Instead { with: vec![0xfffd], ..c.encodes_instead.clone() };
    (library, c)
}

fn units(text: &str) -> Vec<u16> {
    text.encode_utf16().collect()
}

/// A whole text both ways, in pieces of each size and with little room, which must make no difference.
fn both_ways(name: &str, text: &str, bytes: &[u8]) {
    for piece in 1..5 {
        for room in [1, 2, 3, 50] {
            let (library, mut c) = converter(name, About::Report);
            let (text, mut made, mut at) = (units(text), vec![], 0);
            loop {
                let to = text.len().min(at + piece);
                let o = c.encode(&library, &text[at..to], room, to == text.len());
                at += o.took;
                made.extend(o.made);
                match o.fault {
                    None if to == text.len() => break,
                    None | Some(NoRoom) => {}
                    Some(f) => panic!("{name}: {f:?}"),
                }
            }
            assert_eq!(made, bytes, "{name} in pieces of {piece} with room for {room}");
            let (mut made, mut at) = (vec![], 0);
            loop {
                let to = bytes.len().min(at + piece);
                let o = c.decode(&library, &bytes[at..to], room, to == bytes.len());
                at += o.took;
                made.extend(o.made);
                match o.fault {
                    None if to == bytes.len() => break,
                    None | Some(NoRoom) => {}
                    Some(f) => panic!("{name}: {f:?}"),
                }
            }
            assert_eq!(made, text, "{name} back in pieces of {piece} with room for {room}");
        }
    }
}

#[test]
fn those_of_unicode_go_both_ways_in_any_pieces() {
    both_ways("UTF-8", "a\u{e9}\u{20ac}\u{1f600}", b"a\xc3\xa9\xe2\x82\xac\xf0\x9f\x98\x80");
    both_ways("CESU-8", "\u{1f600}", b"\xed\xa0\xbd\xed\xb8\x80");
    both_ways("UTF-16LE", "a\u{1f600}", b"a\0\x3d\xd8\0\xde");
    both_ways("UTF-16,version=2", "a", b"\xfe\xff\0a");
    both_ways("UTF-32BE", "\u{1f600}", b"\0\x01\xf6\0");
    both_ways("UTF-7", "a+\u{20ac}b", b"a+-+IKw-b");
    both_ways("IMAP-mailbox-name", "a&\u{20ac}", b"a&-&IKw-");
    both_ways("ISO-8859-1", "a\u{e9}", b"a\xe9");
}

#[test]
fn a_character_without_room_comes_with_the_next_call() {
    let (l, mut c) = converter("UTF-8", About::Report);
    let o = c.encode(&l, &[0x41, 0x20ac], 2, false);
    assert_eq!((o.took, &o.made[..], o.fault), (2, &[0x41, 0xe2][..], Some(NoRoom)));
    let o = c.encode(&l, &[0x42], 9, true);
    assert_eq!((o.took, &o.made[..], o.fault), (1, &[0x82, 0xac, 0x42][..], None));
}

#[test]
fn half_a_character_waits_for_its_rest() {
    let (l, mut c) = converter("UTF-8", About::Report);
    let o = c.encode(&l, &[0xd83d], 9, false);
    assert_eq!((o.took, o.made.len(), o.fault), (1, 0, None));
    assert_eq!(c.encode(&l, &[0xde00], 9, false).made, [0xf0, 0x9f, 0x98, 0x80]);
    let o = c.encode(&l, &[0xd83d], 9, true);
    assert_eq!((o.took, c.wrong_units, o.fault), (1, 1, Some(Truncated)));
}

#[test]
fn bytes_that_are_no_character_end_at_the_first_that_cannot_follow() {
    let (l, mut c) = converter("UTF-8", About::Report);
    let o = c.decode(&l, &[0x41, 0xe2, 0x82, 0x41], 9, true);
    assert_eq!((o.took, &o.made[..], c.wrong_bytes, o.fault), (3, &[0x41][..], 2, Some(Illegal)));
    let (l, mut c) = converter("UTF-8", About::Replace);
    assert_eq!(c.decode(&l, &[0x41, 0xe2, 0x82, 0x41], 9, true).made, [0x41, 0xfffd, 0x41]);
}

#[test]
fn nobody_is_told_of_an_invisible_character_that_has_no_bytes() {
    let (l, mut c) = converter("US-ASCII", About::Report);
    let o = c.encode(&l, &units("a\u{200b}b\u{e9}c"), 9, true);
    assert_eq!((o.took, &o.made[..], o.fault), (4, &b"ab"[..], Some(Unassigned)));
    let (l, mut c) = converter("US-ASCII", About::Replace);
    assert_eq!(c.encode(&l, &units("a\u{200b}b"), 9, true).made, b"a?b");
}

#[test]
fn what_stands_for_a_character_takes_the_place_of_what_had_no_room() {
    // As a real ICU does it: U+0973 isn't in the charset, and the change of script ahead of it has room for only one byte.
    let (l, mut c) = converter("ISCII,version=5", About::Replace);
    let o = c.encode(&l, &[0x3a, 0xf, 0x973], 3, false);
    assert_eq!((o.took, &o.made[..], o.fault), (3, &[0x3a, 0xf, 0xef][..], Some(NoRoom)));
    assert_eq!(c.encode(&l, &[], 9, false).made, b"?");
}

#[test]
fn iscii_changes_its_script_by_a_mark() {
    both_ways("ISCII,version=0", "\u{915}\u{b95}1", b"\xef\x42\xb3\xef\x44\xb31");
}

#[test]
fn one_that_needs_a_table_which_is_not_there_cannot_be_opened() {
    for name in ["ISO_2022,locale=ja,version=0", "ISO_2022,locale=zh", "x11-compound-text", "LMBCS-1", "nope"] {
        assert!(library().open(name).is_none(), "{name}");
    }
}
