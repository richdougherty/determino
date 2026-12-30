//! Names of files as macOS's file system compares them: a letter with an accent is the same as the letter and then the
//! accent, and large letters are the same as small ones. What is made of what is from Unicode's own table, in
//! `letters.txt`; what is large and what is small, from Rust's library.

use std::collections::HashMap;
use std::sync::OnceLock;

struct Table {
    /// What a letter is made of: one or two others.
    parts: HashMap<char, Vec<char>>,
    /// Two that are put together to one.
    whole: HashMap<(char, char), char>,
    /// The order in which marks behind a letter stand.
    class: HashMap<char, u8>,
}

fn letter(hex: &str) -> char {
    u32::from_str_radix(hex, 16).ok().and_then(char::from_u32).expect("the table has letters")
}

fn table() -> &'static Table {
    static TABLE: OnceLock<Table> = OnceLock::new();
    TABLE.get_or_init(|| {
        let mut lines = include_str!("letters.txt").lines().skip(1);
        let mut t = Table { parts: HashMap::new(), whole: HashMap::new(), class: HashMap::new() };
        for one in lines.next().unwrap_or_default().split(',') {
            let (of, once) = one.strip_suffix(" !").map_or((one, false), |of| (of, true));
            let all: Vec<char> = of.split(' ').map(letter).collect();
            if let ([whole, a, b], false) = (&all[..], once) {
                t.whole.insert((*a, *b), *whole);
            }
            t.parts.insert(all[0], all[1..].to_vec());
        }
        for one in lines.next().unwrap_or_default().split(',') {
            let (class, of) = one.split_once(' ').expect("a class and its marks");
            for run in of.split(' ') {
                let (from, to) = run.split_once('-').unwrap_or((run, run));
                let class = class.parse().expect("a number below 256");
                t.class.extend((letter(from)..=letter(to)).map(|c| (c, class)));
            }
        }
        t
    })
}

fn class(c: char) -> u8 {
    table().class.get(&c).copied().unwrap_or(0)
}

// Korean syllables are made by counting.
const SYLLABLES: u32 = 0xac00;
const FIRST: u32 = 0x1100;
const MIDDLE: u32 = 0x1161;
const LAST: u32 = 0x11a7;

fn take_apart(c: char, out: &mut Vec<char>) {
    let n = (c as u32).wrapping_sub(SYLLABLES);
    if n < 11_172 {
        out.extend(char::from_u32(FIRST + n / 588));
        out.extend(char::from_u32(MIDDLE + n % 588 / 28));
        out.extend(char::from_u32(LAST + n % 28).filter(|_| !n.is_multiple_of(28)));
    } else if let Some(parts) = table().parts.get(&c) {
        parts.iter().for_each(|p| take_apart(*p, out));
    } else {
        out.push(c);
    }
}

/// Every letter in its parts, and marks in their order.
fn apart(text: &str) -> Vec<char> {
    let mut out = Vec::new();
    text.chars().for_each(|c| take_apart(c, &mut out));
    out.chunk_by_mut(|a, b| class(*a) > 0 && class(*b) > 0).for_each(|marks| marks.sort_by_key(|m| class(*m)));
    out
}

fn put_together(a: char, b: char) -> Option<char> {
    let (first, middle) = ((a as u32).wrapping_sub(FIRST), (b as u32).wrapping_sub(MIDDLE));
    if first < 19 && middle < 21 {
        return char::from_u32(SYLLABLES + (first * 21 + middle) * 28);
    }
    let (syllable, last) = ((a as u32).wrapping_sub(SYLLABLES), (b as u32).wrapping_sub(LAST));
    if syllable < 11_172 && syllable.is_multiple_of(28) && (1..28).contains(&last) {
        return char::from_u32(a as u32 + last);
    }
    table().whole.get(&(a, b)).copied()
}

/// Letters and their marks as one wherever there is one.
pub fn joined(text: &str) -> String {
    if text.is_ascii() {
        return text.into();
    }
    let mut out: Vec<char> = Vec::new();
    // Where the last letter stands that a mark can go to.
    let mut base = None;
    for c in apart(text) {
        let (mine, last) = (class(c), out.last().map_or(0, |l| class(*l)));
        // Another of the same class between them, or one that isn't a mark, keeps it off.
        let one = base.filter(|b| *b + 1 == out.len() || last < mine).and_then(|b| Some((b, put_together(out[b], c)?)));
        match one {
            Some((b, one)) => out[b] = one,
            None => {
                if mine == 0 {
                    base = Some(out.len());
                }
                out.push(c);
            }
        }
    }
    out.into_iter().collect()
}

/// Letters that are large, whose small ones macOS 26.6 doesn't take for the same. The first is as Unicode has it. The
/// others are newer than Unicode 15: of five of them this was seen, of the rest it is a guess.
const ONLY_THEMSELVES: [(char, char); 10] = [
    ('ı', 'ı'),
    ('\u{1c89}', '\u{1c89}'),
    ('\u{a7cb}', '\u{a7cc}'),
    ('\u{a7ce}', '\u{a7ce}'),
    ('\u{a7d2}', '\u{a7d2}'),
    ('\u{a7d4}', '\u{a7d4}'),
    ('\u{a7da}', '\u{a7da}'),
    ('\u{a7dc}', '\u{a7dc}'),
    ('\u{10d50}', '\u{10d65}'),
    ('\u{16ea0}', '\u{16eb8}'),
];

/// The same for all names that macOS takes for one: `ß` is `ss`, and `ﬁ` is `fi`. This is Unicode's full case folding
/// between two takings apart.
pub fn folded(name: &str) -> String {
    if name.is_ascii() {
        return name.to_ascii_lowercase();
    }
    let mut out = String::new();
    for c in apart(name) {
        if ONLY_THEMSELVES.iter().any(|l| (l.0..=l.1).contains(&c)) {
            out.push(c);
        } else {
            // Small, large and small again: that brings together all that are one in either.
            out.extend(c.to_lowercase().flat_map(char::to_uppercase).flat_map(char::to_lowercase));
        }
    }
    apart(&out).into_iter().collect()
}

/// Small letters that have a large one by Unicode, but not by NTFS's own table, which is older. Seen on a Windows Server
/// 2025, with every pair of letters that Java's `toUpperCase` makes one of.
const NOT_LARGE: &str = "b5 131 17f 1c5 1c8 1cb 1f2 23f-240 252 25c 261 265-266 26a 26c 282 287 29d-29e 345 3c2 3d0-3d1 \
    3d5-3d6 3f0-3f1 3f3 3f5 525 527 529 52b 52d 52f 10d0-10fa 10fd-10ff 13f8-13fd 1c80-1c88 1d8e 1e9b 1fbe 2c5f 2cec 2cee \
    2cf3 2d27 2d2d a661 a699 a69b a791 a793-a794 a797 a799 a79b a79d a79f a7a1 a7a3 a7a5 a7a7 a7a9 a7b5 a7b7 a7b9 a7bb a7bd \
    a7bf a7c1 a7c3 a7c8 a7ca a7d1 a7d7 a7d9 a7f6 ab53 ab70-abbf";

fn has_no_large(c: char) -> bool {
    static ALL: OnceLock<Vec<(char, char)>> = OnceLock::new();
    let all = ALL.get_or_init(|| {
        let run = |run: &str| {
            let (from, to) = run.split_once('-').unwrap_or((run, run));
            (letter(from), letter(to))
        };
        NOT_LARGE.split_whitespace().map(run).collect()
    });
    // It goes by halves of two bytes, so that it knows nothing of those that are of two.
    c > '\u{ffff}' || all.iter().any(|run| (run.0..=run.1).contains(&c))
}

/// The same for all names that Windows takes for one: letter by letter, and none becomes two.
pub fn large(name: &str) -> String {
    if name.is_ascii() {
        return name.to_ascii_uppercase();
    }
    let large = |c: char| {
        if has_no_large(c) {
            return c;
        }
        let mut all = c.to_uppercase();
        match (all.next(), all.next()) {
            (Some(one), None) => one,
            _ => c,
        }
    };
    name.chars().map(large).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn windows_takes_fewer_letters_for_one_than_unicode() {
        for (a, b) in [("é", "É"), ("я", "Я"), ("σ", "Σ"), ("ÿ", "Ÿ"), ("ǆ", "Ǆ")] {
            assert_eq!(large(a), large(b), "{a} {b}");
        }
        for (a, b) in [
            ("ſ", "s"),
            ("ı", "i"),
            ("İ", "i"),
            ("\u{212a}", "k"),
            ("ß", "ss"),
            ("ς", "σ"),
            ("µ", "μ"),
            ("𐐨", "𐐀"),
            ("ǅ", "ǆ"),
        ] {
            assert_ne!(large(a), large(b), "{a} {b}");
        }
    }

    #[test]
    fn a_letter_and_its_accent_are_the_same_as_the_letter_that_has_it() {
        for (one, two) in
            [("é", "e\u{301}"), ("Ä", "A\u{308}"), ("ǖ", "u\u{308}\u{304}"), ("한", "\u{1112}\u{1161}\u{11ab}")]
        {
            assert_eq!(joined(two), one);
            assert_eq!(joined(one), one);
            assert_eq!(folded(two), folded(one));
        }
        assert_eq!(folded("ÉTÉ"), folded("e\u{301}te\u{301}"));
        assert_ne!(folded("ete"), folded("été"));
        // Below, then above, however they were written.
        assert_eq!(joined("e\u{301}\u{323}"), joined("e\u{323}\u{301}"));
        // One that Unicode never puts together: it stays in its parts.
        assert_eq!(joined("\u{958}"), "\u{915}\u{93c}");
    }

    #[test]
    fn names_are_one_as_on_a_real_mac() {
        // Seen on macOS 26.6, as are those that aren't.
        let one = [("ß", "ss"), ("ẞ", "SS"), ("ﬀ", "ff"), ("ﬁ", "fi"), ("ſ", "s"), ("µ", "μ"), ("\u{212a}", "k")];
        for (a, b) in one.into_iter().chain([("Å", "å"), ("İ", "i\u{307}"), ("Ǆ", "ǆ"), ("ǅ", "ǆ"), ("Ꮏ", "ꮏ")])
        {
            assert_eq!(folded(a), folded(b), "{a} {b}");
        }
        assert_eq!(folded("Straße"), folded("STRASSE"));
        let others = [("dž", "ǅ"), ("1", "①"), (" ", "\u{a0}"), ("I", "Ｉ"), ("ı", "i"), ("\u{1c89}", "\u{1c8a}")];
        for (a, b) in others {
            assert_ne!(folded(a), folded(b), "{a} {b}");
        }
    }
}
