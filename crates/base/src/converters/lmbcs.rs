//! LMBCS-1, Lotus's charset: a byte says from which of several charsets the next character is, and those of code page 850
//! go without it.

use super::table::{Simple, Table};
use super::Fault::*;
use super::{Converter, Decoding, Encoding, Fault, Library};
use std::sync::Arc;

/// The groups that have a table.
const TABLES: [(u8, &str); 13] = [
    (EXCEPTIONS, "lmb-excp"),
    (OWN, "ibm-850"),
    (GREEK, "ibm-851"),
    (HEBREW, "windows-1255"),
    (ARABIC, "windows-1256"),
    (CYRILLIC, "windows-1251"),
    (0x06, "ibm-852"),
    (0x08, "windows-1254"),
    (THAI, "windows-874"),
    (JAPANESE, "windows-932"),
    (KOREAN, "windows-949"),
    (TAIWAN, "windows-950"),
    (CHINA, "windows-936"),
];

const EXCEPTIONS: u8 = 0;
const OWN: u8 = 1;
const GREEK: u8 = 2;
const HEBREW: u8 = 3;
const ARABIC: u8 = 4;
const CYRILLIC: u8 = 5;
const THAI: u8 = 0x0b;
const CONTROL: u8 = 0x0f;
/// From here on characters may have two bytes.
const JAPANESE: u8 = 0x10;
const KOREAN: u8 = 0x11;
const TAIWAN: u8 = 0x12;
const CHINA: u8 = 0x13;
const UNICODE: u8 = 0x14;
/// Ahead of the high byte where the low one is 0, which must not be in a text.
const LOW_IS_ZERO: u8 = 0xf6;

// Which groups may have a character.
const OF_ONE_BYTE: u8 = 0x80;
const OF_TWO_BYTES: u8 = 0x81;
const ANY: u8 = 0x82;

type Ranges = &'static [(u16, u16)];

/// Characters by the group to look in. Those of none are written as Unicode.
const GROUPS: [(u8, Ranges); 13] = [
    (CONTROL, &[(1, 0x1f), (0x80, 0x9f)]),
    (
        OF_ONE_BYTE,
        &[
            (0xa0, 0xa6),
            (0xa9, 0xaf),
            (0xb2, 0xb3),
            (0xb5, 0xb5),
            (0xb7, 0xd6),
            (0xd8, 0xf6),
            (0xf8, 0x1cd),
            (0x1cf, 0x2b9),
            (0x2bc, 0x2c8),
            (0x2d8, 0x2dd),
            (0x384, 0x390),
            (0x3aa, 0x3b0),
            (0x3ca, 0x3ce),
            (0x200c, 0x200f),
            (0x2013, 0x2014),
            (0x2017, 0x2017),
            (0x201a, 0x201b),
            (0x201e, 0x201f),
            (0x2022, 0x2024),
            (0x2031, 0x2031),
            (0x2039, 0x203a),
            (0x20a4, 0x20ac),
            (0x2111, 0x2120),
            (0x2122, 0x2126),
            (0x2135, 0x2135),
            (0x2500, 0x2500),
            (0x2667, 0x2669),
            (0x266b, 0x266c),
            (0x266e, 0x266e),
            (0x2670, 0x2e7f),
            (0xfb00, 0xfeff),
        ],
    ),
    (
        OF_TWO_BYTES,
        &[
            (0x2c9, 0x2d0),
            (0x2010, 0x2010),
            (0x2015, 0x2016),
            (0x2025, 0x2025),
            (0x2032, 0x2033),
            (0x2035, 0x2035),
            (0x203b, 0x203b),
            (0x2103, 0x2109),
            (0x2121, 0x2121),
            (0x212b, 0x212b),
            (0x2160, 0x2179),
            (0x2196, 0x2199),
            (0x21d2, 0x21d2),
            (0x21d4, 0x21d4),
            (0x2200, 0x2200),
            (0x2202, 0x2203),
            (0x2207, 0x2208),
            (0x220b, 0x220b),
            (0x220f, 0x2215),
            (0x221a, 0x221a),
            (0x221d, 0x221e),
            (0x2220, 0x2220),
            (0x2223, 0x223d),
            (0x2252, 0x2252),
            (0x2260, 0x2261),
            (0x2266, 0x226f),
            (0x2282, 0x2283),
            (0x2286, 0x2287),
            (0x2299, 0x22bf),
            (0x2312, 0x2312),
            (0x2460, 0x24e9),
            (0x2501, 0x2501),
            (0x2503, 0x2503),
            (0x266d, 0x266d),
            (0x2e80, 0xf861),
            (0xf900, 0xfa2d),
            (0xff01, 0xffee),
        ],
    ),
    (
        ANY,
        &[
            (0xa7, 0xa8),
            (0xb0, 0xb1),
            (0xb4, 0xb4),
            (0xb6, 0xb6),
            (0xd7, 0xd7),
            (0xf7, 0xf7),
            (0x391, 0x3a9),
            (0x3b1, 0x3c9),
            (0x401, 0x401),
            (0x410, 0x431),
            (0x44f, 0x44f),
            (0x2018, 0x2019),
            (0x201c, 0x201d),
            (0x2020, 0x2021),
            (0x2026, 0x2026),
            (0x2030, 0x2030),
            (0x2190, 0x2193),
            (0x2502, 0x2502),
            (0x2506, 0x2665),
            (0x266a, 0x266a),
        ],
    ),
    (
        EXCEPTIONS,
        &[
            (0x203c, 0x203c),
            (0x207f, 0x207f),
            (0x215b, 0x215e),
            (0x2194, 0x2195),
            (0x21a8, 0x21a8),
            (0x21d0, 0x21d1),
            (0x21d3, 0x21d3),
            (0x21d5, 0x21d5),
            (0x2201, 0x2201),
            (0x2204, 0x2206),
            (0x2209, 0x220a),
            (0x2219, 0x2219),
            (0x221b, 0x221c),
            (0x221f, 0x221f),
            (0x2245, 0x2248),
            (0x2262, 0x2265),
            (0x2284, 0x2285),
            (0x2288, 0x2297),
            (0x22c0, 0x22c0),
            (0x2310, 0x2310),
            (0x2318, 0x2321),
            (0x2666, 0x2666),
            (0xf862, 0xf8ff),
        ],
    ),
    (CYRILLIC, &[(0x400, 0x400), (0x402, 0x40f), (0x432, 0x44e), (0x450, 0x491)]),
    (HEBREW, &[(0x5b0, 0x5f2)]),
    (ARABIC, &[(0x60c, 0x6af)]),
    (THAI, &[(0xe01, 0xe5b)]),
    (JAPANESE, &[(0x266f, 0x266f)]),
    (KOREAN, &[(0x2074, 0x2074), (0x2081, 0x2084), (0x2153, 0x2154)]),
    (TAIWAN, &[(0x1ce, 0x1ce), (0x2027, 0x2027), (0x224c, 0x224c), (0x2504, 0x2505)]),
    (CHINA, &[(0x2ba, 0x2ba), (0x21b8, 0x21b9), (0x21e7, 0x21e7)]),
];

/// These stand for themselves.
fn is_plain(c: u16) -> bool {
    matches!(c, 0 | 0x09 | 0x0a | 0x0d | 0x19 | 0x20..=0x7f)
}

/// May a group have it, by what the ranges say?
fn may_have(says: u8, group: u8) -> bool {
    match says {
        OF_ONE_BYTE => group < JAPANESE,
        OF_TWO_BYTES => group >= JAPANESE,
        _ => says == ANY,
    }
}

struct Tables(Vec<(u8, Arc<Table>)>);

impl Tables {
    fn of(library: &Library) -> Result<Self, Fault> {
        TABLES
            .iter()
            .map(|(n, name)| Some((*n, library.named_table(name)?)))
            .collect::<Option<_>>()
            .map(Self)
            .ok_or(Internal)
    }

    fn of_group(&self, group: u8) -> Option<&Table> {
        self.0.iter().find(|t| t.0 == group).map(|t| &*t.1)
    }

    /// The bytes of a character in a group, which then is the last that had one.
    fn bytes(&self, group: u8, c: u16, last: &mut u8) -> Option<Vec<u8>> {
        let (count, number) = self.of_group(group)?.simple_bytes(c as u32)?;
        *last = group;
        let bytes = &number.to_be_bytes()[4 - count..];
        if count == 1 && bytes[0] < 0x20 {
            return None;
        }
        let ahead: &[u8] = match group {
            EXCEPTIONS | OWN => &[],
            JAPANESE.. if count == 1 => &[group, group],
            _ => &[group],
        };
        Some([ahead, bytes].concat())
    }
}

pub(super) fn can_open(library: &Library) -> bool {
    Tables::of(library).is_ok()
}

fn number(made: Simple) -> u32 {
    match made {
        Simple::Is(c) => c & 0xffff,
        Simple::Unassigned => 0xfffe,
        Simple::Illegal => 0xffff,
    }
}

fn encoded(tables: &Tables, c: u16, last: &mut u8) -> Vec<u8> {
    if is_plain(c) {
        return vec![c as u8];
    }
    let says = GROUPS.iter().find(|(_, all)| all.iter().any(|r| (r.0..=r.1).contains(&c))).map_or(UNICODE, |g| g.0);
    let found = match says {
        UNICODE => None,
        CONTROL => return vec![CONTROL, if c < 0x20 { c as u8 + 0x20 } else { c as u8 }],
        _ => {
            // A character of Latin-1 is looked for in its own first, and another in the last that had one.
            let own = ((0x80..=0xff).contains(&c) && may_have(says, OWN)).then_some(OWN);
            let all = match says {
                OF_TWO_BYTES => JAPANESE..=CHINA,
                ANY => OWN..=CHINA,
                _ => OWN..=THAI,
            };
            let mut found = if says < UNICODE { tables.bytes(says, c, last) } else { None };
            found = found.or_else(|| tables.bytes(own?, c, last));
            if found.is_none() && *last != 0 && may_have(says, *last) {
                found = tables.bytes(*last, c, last);
            }
            for group in all {
                found = found.or_else(|| tables.bytes(group, c, last));
            }
            if says == OF_TWO_BYTES {
                found
            } else {
                found.or_else(|| tables.bytes(EXCEPTIONS, c, last))
            }
        }
    };
    found.unwrap_or(match c.to_be_bytes() {
        [high, 0] => vec![UNICODE, LOW_IS_ZERO, high],
        [high, low] => vec![UNICODE, high, low],
    })
}

/// The character at the start of some bytes, and how many it has. Ok(None): there are too few.
fn decoded(tables: &Tables, bytes: &[u8]) -> Option<(usize, Result<u32, Fault>)> {
    let first = bytes[0];
    let more = |n: usize| bytes.get(1..1 + n);
    Some(match first {
        _ if is_plain(first as u16) => (1, Ok(first as u32)),
        CONTROL => {
            let b = more(1)?[0] as u32;
            (2, Ok(if b < 0x80 { b.wrapping_sub(0x20) & 0xffff } else { b }))
        }
        UNICODE => {
            let (high, low) = (more(2)?[0] as u32, more(2)?[1] as u32);
            (3, Ok(if high == LOW_IS_ZERO as u32 { low << 8 } else { high << 8 | low }))
        }
        0x80.. => (1, Ok(tables.of_group(OWN).map_or(0xffff, |t| t.single(first)))),
        _ => match tables.of_group(first) {
            None => (1, Err(Unassigned)),
            Some(table) if first >= JAPANESE => {
                let two = more(2)?;
                let two = if two[0] == first { &two[1..] } else { two };
                (3, Ok(number(table.simple_character(two))))
            }
            Some(table) => match more(1)?[0] {
                b @ 0x80.. => (2, Ok(table.single(b))),
                b => (2, Ok(number(tables.of_group(EXCEPTIONS)?.simple_character(&[first, b])))),
            },
        },
    })
}

impl Converter {
    pub(super) fn encode_lmbcs(&mut self, library: &Library, run: &mut Encoding) -> Result<(), Fault> {
        let tables = Tables::of(library)?;
        // Only for as long as one call.
        let mut last = 0;
        while let Some(c) = run.next()? {
            self.write(run, &encoded(&tables, c, &mut last))?;
        }
        Ok(())
    }

    pub(super) fn decode_lmbcs(&mut self, library: &Library, run: &mut Decoding) -> Result<(), Fault> {
        let tables = Tables::of(library)?;
        while !run.is_done() {
            if run.is_full() {
                return Err(NoRoom);
            }
            let had = self.begun.len();
            let rest = run.rest();
            let all = if had == 0 { rest.to_vec() } else { [&self.begun, &rest[..rest.len().min(3 - had)]].concat() };
            let Some((count, made)) = decoded(&tables, &all) else {
                (self.begun, run.at) = (all, run.from.len());
                break;
            };
            run.at = run.at + count - had;
            // All that it put together counts as wrong, if it had to.
            self.begun = if had == 0 { all[..count].to_vec() } else { all };
            self.take_number(made?, run)?;
        }
        Ok(())
    }
}
