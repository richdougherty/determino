//! What ICU's data file says of characters: their kinds, their values as numbers, and the same letters in the other case. The
//! file is an Android system's own, so each has the Unicode version of that system.

pub mod regex;

use std::sync::Arc;

/// Where an Android system has it.
pub const FOLDER: &str = "apex/com.android.i18n/etc/icu/";

/// A table by character of 16 bits each, as ICU packs it ("Trie2").
#[derive(Clone)]
struct Trie {
    /// The index, and behind it the values.
    words: Vec<u16>,
    values_end: usize,
    high: u32,
}

/// A file of the data file, without its header.
struct Part<'a>(&'a [u8]);

impl Part<'_> {
    fn u32(&self, at: usize) -> Option<u32> {
        Some(u32::from_le_bytes(self.0.get(at..at + 4)?.try_into().ok()?))
    }

    fn words(&self, at: usize, count: usize) -> Option<Vec<u16>> {
        let bytes = self.0.get(at..at + 2 * count)?;
        Some(bytes.chunks_exact(2).map(|b| u16::from_le_bytes([b[0], b[1]])).collect())
    }

    fn trie(&self, at: usize) -> Option<Trie> {
        let head = self.words(at, 8)?;
        // Simple: only those with values of 16 bits, which all that are read here have.
        if self.u32(at)? != 0x5472_6932 || head[2] & 15 != 0 {
            return None;
        }
        let (index, values) = (head[3] as usize, (head[4] as usize) << 2);
        let words = self.words(at + 16, index + values)?;
        Some(Trie { values_end: words.len(), words, high: (head[7] as u32) << 11 })
    }

    fn small_trie(&self, at: usize) -> Option<SmallTrie> {
        let head = self.words(at, 8)?;
        // Simple: only a small one with values of 16 bits, as the one that is read here.
        if self.u32(at)? != 0x5472_6933 || head[2] & 0xc7 != 0x40 {
            return None;
        }
        let (index, values) = (head[3] as usize, head[4] as usize | (head[2] as usize & 0xf000) << 4);
        let values = self.words(at + 16 + 2 * index, values)?;
        Some(SmallTrie { index: self.words(at + 16, index)?, values, high: (head[7] as u32) << 9 })
    }
}

impl Trie {
    fn of(&self, c: u32) -> u16 {
        let (w, low) = (|i: u32| self.words[i as usize] as u32, c & 31);
        let at = match c {
            // Lone surrogates that come first have a part of their own.
            0xd800..=0xdbff => (w(320 + (c >> 5)) << 2) + low,
            0..=0xffff => (w(c >> 5) << 2) + low,
            0x11_0000.. => return 0,
            _ if c >= self.high => self.values_end as u32 - 4,
            _ => (w(w(2112 - 32 + (c >> 11)) + (c >> 5 & 63)) << 2) + low,
        };
        self.words[at as usize]
    }
}

/// The newer table, "UCPTrie", in its small form.
#[derive(Clone)]
struct SmallTrie {
    index: Vec<u16>,
    values: Vec<u16>,
    high: u32,
}

impl SmallTrie {
    fn of(&self, c: u32) -> u16 {
        let w = |i: u32| self.index[i as usize] as u32;
        let at = match c {
            0..=0xfff => w(c >> 6) + (c & 63),
            // The last two are for what is above, and for what is no character.
            _ if c >= self.high => self.values.len() as u32 - 2,
            _ => {
                let (block, n) = (w(w(64 + (c >> 14)) + (c >> 9 & 31)), c >> 4 & 31);
                let values = if block & 0x8000 == 0 {
                    w(block + n)
                } else {
                    // Eight places of 18 bits, whose high ones are in a word ahead of them.
                    let (from, n) = ((block & 0x7fff) + (n & !7) + (n >> 3), n & 7);
                    w(from) << (2 + 2 * n) & 0x30000 | w(from + 1 + n)
                };
                values + (c & 15)
            }
        };
        self.values[at as usize]
    }
}

/// The file `name` of ICU's data file.
/// What is in ICU's data file, by the end of its name.
pub(crate) fn parts(data: &[u8]) -> Option<Vec<(&str, &[u8])>> {
    let all = Part(data.get(u16::from_le_bytes(data.get(..2)?.try_into().ok()?) as usize..)?);
    let count = all.u32(0)? as usize;
    let place = |n: usize| all.u32(8 + 8 * n).map(|at| at as usize);
    let one = |n: usize| {
        let text = all.0.get(all.u32(4 + 8 * n)? as usize..)?.split(|b| *b == 0).next()?;
        let to = if n + 1 < count { place(n + 1)? } else { all.0.len() };
        Some((std::str::from_utf8(text).ok()?.rsplit('/').next()?, all.0.get(place(n)?..to)?))
    };
    (0..count).map(one).collect()
}

fn part<'a>(data: &'a [u8], name: &str) -> Option<Part<'a>> {
    let (_, of) = parts(data)?.into_iter().find(|(n, _)| *n == name)?;
    Some(Part(of.get(u16::from_le_bytes(of.get(..2)?.try_into().ok()?) as usize..)?))
}

/// Kinds, by ICU's numbers.
pub mod kind {
    pub const UPPER: u32 = 1;
    pub const LOWER: u32 = 2;
    pub const TITLE: u32 = 3;
    pub const DIGIT: u32 = 9;
    pub const FORMAT: u32 = 16;
    /// As sets of them.
    pub const LETTERS: u32 = 0b11_1110;
    pub const SPACES: u32 = 0b111 << 12;
    pub const MARKS_IN_WORDS: u32 = 1 << 6 | 1 << 8;
    pub const LETTER_NUMBER: u32 = 1 << 10;
    pub const CONNECTOR: u32 = 1 << 22;
}

/// Places of what a character is or isn't.
pub const ALPHABETIC: u32 = 8;
pub const IDEOGRAPHIC: u32 = 9;

/// What a letter may be several of, in the order of the file.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Whole {
    Lower,
    Folded,
    Upper,
    Title,
}

/// Numbers and the names of each.
type Named = Vec<(u32, Vec<String>)>;

#[derive(Clone)]
pub struct Characters {
    main: Trie,
    more: Trie,
    rows: Vec<u32>,
    /// Of characters that several scripts have: their own, and then the others.
    extensions: Vec<u16>,
    /// By the character without its last four bits.
    blocks: SmallTrie,
    cases: Trie,
    exceptions: Vec<u16>,
    directions: Trie,
    /// The names of properties, by ICU's number of each, and then of the values of some.
    names: Named,
    values: Vec<(u32, Named)>,
}

/// Of properties with values: their numbers.
pub const BLOCK: u32 = 0x1001;
pub const SCRIPT: u32 = 0x100a;
/// The kinds as sets of them.
pub const KINDS: u32 = 0x2000;

/// As names are compared: spaces, dashes and the case don't count.
pub fn plain(name: &str) -> String {
    name.chars().filter(|c| !matches!(c, ' ' | '_' | '-' | '\t'..='\r')).collect::<String>().to_ascii_lowercase()
}

/// `pnames.icu`: of each property, the names, and where its values are.
struct Names<'a> {
    of: Part<'a>,
    maps: usize,
    groups: usize,
}

impl Names<'_> {
    fn map(&self, at: u32) -> Option<u32> {
        self.of.u32(self.maps + 4 * at as usize)
    }

    /// A group: how many names, and then each to its 0.
    fn group(&self, at: u32) -> Option<Vec<String>> {
        let text = self.of.0.get(self.groups + at as usize..)?;
        let all = text[1..].split(|b| *b == 0).take(text[0] as usize);
        Some(all.filter(|n| !n.is_empty()).map(|n| plain(&String::from_utf8_lossy(n))).collect())
    }

    fn values(&self, at: u32) -> Option<Named> {
        // Ahead is where the tree of its names is, which isn't used here.
        let (count, mut at, mut all) = (self.map(at + 1)?, at + 2, vec![]);
        if count >= 16 {
            for n in 0..count - 16 {
                all.push((self.map(at + n)?, self.group(self.map(at + count - 16 + n)?)?));
            }
            return Some(all);
        }
        for _ in 0..count {
            let (from, to) = (self.map(at)?, self.map(at + 1)?);
            for value in from..to {
                all.push((value, self.group(self.map(at + 2 + value - from)?)?));
            }
            at += 2 + to - from;
        }
        Some(all)
    }
}

impl Characters {
    pub fn read(data: &[u8]) -> Option<Arc<Self>> {
        let of = part(data, "uprops.icu")?;
        let (trie, rows, end) = (of.u32(12)? as usize, of.u32(16)? as usize, of.u32(24)? as usize);
        let (main, more) = (of.trie(64)?, of.trie(4 * trie)?);
        let extensions = of.words(4 * end, 2 * (of.u32(28)? as usize).checked_sub(end)?)?;
        let rows = (rows..end).map(|n| of.u32(4 * n)).collect::<Option<_>>()?;
        let blocks = of.small_trie(4 * of.u32(28)? as usize)?;
        let of = part(data, "ucase.icu")?;
        let (top, size) = (4 * of.u32(0)? as usize, of.u32(8)? as usize);
        let (cases, exceptions) = (of.trie(top)?, of.words(top + size, of.u32(12)? as usize)?);
        let of = part(data, "ubidi.icu")?;
        let directions = of.trie(4 * of.u32(0)? as usize)?;
        let of = part(data, "pnames.icu")?;
        let of = Names { maps: of.u32(0)? as usize, groups: of.u32(8)? as usize, of };
        let (mut at, mut names, mut values) = (1, vec![], vec![]);
        for _ in 0..of.map(0)? {
            let (from, to) = (of.map(at)?, of.map(at + 1)?);
            for property in from..to {
                let place = at + 2 + 2 * (property - from);
                names.push((property, of.group(of.map(place)?)?));
                if [BLOCK, SCRIPT, KINDS].contains(&property) {
                    values.push((property, of.values(of.map(place + 1)?)?));
                }
            }
            at += 2 + 2 * (to - from);
        }
        Some(Arc::new(Self { main, more, rows, extensions, blocks, cases, exceptions, directions, names, values }))
    }

    /// Its kind ("general category").
    pub fn kind(&self, c: u32) -> u32 {
        self.main.of(c) as u32 & 31
    }

    pub fn is_of(&self, c: u32, kinds: u32) -> bool {
        kinds >> self.kind(c) & 1 != 0
    }

    pub fn is(&self, c: u32, what: u32) -> bool {
        let row = self.more.of(c) as usize;
        self.rows.get(row + 1).is_some_and(|r| r >> what & 1 != 0)
    }

    /// Its value if it is a digit, or a letter that stands for one up to this radix. None: no digit of it.
    pub fn digit(&self, c: u32, radix: u32) -> Option<u32> {
        if !(2..=36).contains(&radix) {
            return None;
        }
        let value = match (self.main.of(c) as u32) >> 6 {
            n @ 1..=10 => n - 1,
            _ => match c {
                0x41..=0x5a => c - 0x41 + 10,
                0x61..=0x7a => c - 0x61 + 10,
                0xff21..=0xff3a => c - 0xff21 + 10,
                0xff41..=0xff5a => c - 0xff41 + 10,
                _ => return None,
            },
        };
        Some(value).filter(|v| *v < radix)
    }

    /// What it stands for as a number, which may be a fraction.
    pub fn number(&self, c: u32) -> Option<f64> {
        let n = (self.main.of(c) as u32 >> 6) as i32;
        Some(match n {
            1..=10 => (n - 1) as f64,
            11..=20 => (n - 11) as f64,
            21..=0xaf => (n - 21) as f64,
            0xb0..=0x1df => ((n >> 4) - 12) as f64 / ((n & 15) + 1) as f64,
            0x1e0..=0x2ff => {
                // Four noughts at a time, and then the rest at once: of large ones that says how they are rounded.
                let zeros = (n & 31) + 2;
                let most = (0..zeros / 4).fold(((n >> 5) - 14) as f64, |all, _| all * 10_000.0);
                most * 10i64.pow(zeros as u32 % 4) as f64
            }
            0x300..=0x323 => ((n >> 2) - 0xbf) as f64 * 60i64.pow((n & 3) as u32 + 1) as f64,
            0x324..=0x33b => (2 * ((n - 0x324) & 3) + 1) as f64 / (20 << ((n - 0x324) >> 2)) as f64,
            0x33c..=0x34b => (2 * ((n - 0x33c) & 3) + 1) as f64 / (32 << ((n - 0x33c) >> 2)) as f64,
            _ => return None,
        })
    }

    /// The number in this place of an exception, if it has one.
    fn slot(&self, at: usize, place: u32) -> Option<u32> {
        let word = self.exceptions[at] as u32;
        if word >> place & 1 == 0 {
            return None;
        }
        let before = (word & ((1 << place) - 1)).count_ones() as usize;
        Some(match word & 0x100 == 0 {
            true => self.exceptions[at + 1 + before] as u32,
            false => (self.exceptions[at + 1 + 2 * before] as u32) << 16 | self.exceptions[at + 2 + 2 * before] as u32,
        })
    }

    /// In another case, each letter alone: `from` tells which of them change, `places` where an exception has it.
    fn other(&self, c: u32, from: impl Fn(u16) -> bool, places: &[u32]) -> u32 {
        let says = self.cases.of(c);
        let changes = from(says & 3);
        if says & 8 == 0 {
            return if changes { c.wrapping_add_signed((says as i16 >> 7) as i32) } else { c };
        }
        let at = (says >> 4) as usize;
        if let Some(by) = self.slot(at, 4).filter(|_| changes) {
            return if self.exceptions[at] & 0x400 == 0 { c + by } else { c - by };
        }
        places.iter().find_map(|p| self.slot(at, *p)).unwrap_or(c)
    }

    pub fn lower(&self, c: u32) -> u32 {
        self.other(c, |kind| kind >= 2, &[0])
    }

    pub fn upper(&self, c: u32) -> u32 {
        self.other(c, |kind| kind == 1, &[2])
    }

    pub fn title(&self, c: u32) -> u32 {
        self.other(c, |kind| kind == 1, &[3, 2])
    }

    /// What it is as several letters, with those of which it is one. None: only one letter, or itself.
    pub fn whole(&self, c: u32, to: Whole) -> Option<Vec<u32>> {
        let says = self.cases.of(c);
        if says & 8 == 0 {
            return None;
        }
        let at = (says >> 4) as usize;
        let lengths = self.slot(at, 7)?;
        let word = self.exceptions[at] as u32;
        let slots = (word & 0xff).count_ones() as usize * (1 + (word >> 8 & 1) as usize);
        let length = |n: u32| (lengths >> (4 * n) & 15) as usize;
        let from = at + 1 + slots + (0..to as u32).map(length).sum::<usize>();
        let text = self.exceptions.get(from..from + length(to as u32)).filter(|t| !t.is_empty())?;
        Some(char::decode_utf16(text.iter().copied()).filter_map(|c| c.ok().map(|c| c as u32)).collect())
    }

    /// As `folded`, with those that become several.
    pub fn folds(&self, c: u32) -> Vec<u32> {
        match c {
            0x130 => vec![0x69, 0x307],
            _ => self.whole(c, Whole::Folded).unwrap_or_else(|| vec![self.folded(c)]),
        }
    }

    /// What all its cases become where case doesn't count.
    pub fn folded(&self, c: u32) -> u32 {
        let says = self.cases.of(c);
        if says & 8 == 0 {
            return if says & 2 != 0 { c.wrapping_add_signed((says as i16 >> 7) as i32) } else { c };
        }
        let at = (says >> 4) as usize;
        let word = self.exceptions[at];
        // The i's with and without a dot, and one that only becomes two letters.
        match c {
            _ if word & 0x8000 == 0 => {}
            0x49 => return 0x69,
            0x130 => return c,
            _ => {}
        }
        if word & 0x200 != 0 {
            return c;
        }
        if let Some(by) = self.slot(at, 4).filter(|_| says & 2 != 0) {
            return if word & 0x400 == 0 { c + by } else { c - by };
        }
        self.slot(at, 1).or_else(|| self.slot(at, 0)).unwrap_or(c)
    }

    pub fn is_lower(&self, c: u32) -> bool {
        self.cases.of(c) & 3 == 1
    }

    pub fn is_upper(&self, c: u32) -> bool {
        self.cases.of(c) & 3 == 2
    }

    /// The number of the property with this name, as `plain` has it.
    pub fn property(&self, name: &str) -> Option<u32> {
        self.names.iter().find(|n| n.1.iter().any(|n| n == name)).map(|n| n.0)
    }

    /// The value with this name of one of those with values.
    pub fn value(&self, property: u32, name: &str) -> Option<u32> {
        let all = &self.values.iter().find(|v| v.0 == property)?.1;
        all.iter().find(|n| n.1.iter().any(|n| n == name)).map(|n| n.0)
    }

    pub fn block(&self, c: u32) -> u32 {
        self.blocks.of(c >> 4) as u32
    }

    /// Its script by ICU's number. None: several have it.
    pub fn script(&self, c: u32) -> Option<u32> {
        let row = *self.rows.get(self.more.of(c) as usize)?;
        // Two bits say whether it is one alone.
        let low = row & 0x3ff;
        match row >> 10 & 3 {
            0 => Some(low),
            1 => Some(0),
            2 => Some(1),
            _ => self.extensions.get(low as usize).map(|s| *s as u32),
        }
    }

    /// The direction it is written in, by ICU's numbers.
    pub fn direction(&self, c: u32) -> u32 {
        self.directions.of(c) as u32 & 31
    }

    pub fn is_mirrored(&self, c: u32) -> bool {
        self.directions.of(c) >> 12 & 1 != 0
    }
}

/// All are read from the same file of a run's system.
impl PartialEq for Characters {
    fn eq(&self, _: &Self) -> bool {
        true
    }
}

impl Eq for Characters {}

impl std::fmt::Debug for Characters {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str("Characters")
    }
}
