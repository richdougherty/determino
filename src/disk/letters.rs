//! Names of files as macOS's file system compares them: a letter with an accent is the same as the letter and then the
//! accent, and large letters are the same as small ones. From Unicode's own table, in `letters.txt`.
//!
//! Simple: a letter that is two when it is small, or that has two small ones, is only itself.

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

/// The same for all names that macOS takes for one.
pub fn folded(name: &str) -> String {
    if name.is_ascii() {
        return name.to_ascii_lowercase();
    }
    let small = |c: char| {
        let mut all = c.to_lowercase();
        match (all.next(), all.next()) {
            (Some(one), None) => one,
            _ => c,
        }
    };
    apart(name).into_iter().map(small).collect()
}

/// The same for all names that Windows takes for one: letter by letter, and none becomes two.
pub fn large(name: &str) -> String {
    let large = |c: char| {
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
}
