//! Compound text of the X window system: escape sequences change between twenty charsets.

use super::table::Table;
use super::Fault::*;
use super::{Characters, Converter, Decoding, Encoding, Fault, Library};
use std::sync::Arc;

/// Each charset's escape sequence and its table. The first is Latin-1, which has none.
const SETS: [(&[u8], &str); 20] = [
    (b"\x1b-A", ""),
    (b"\x1b-M", "icu-internal-compound-s1"),
    (b"\x1b-F", "icu-internal-compound-s2"),
    (b"\x1b-G", "icu-internal-compound-s3"),
    (b"\x1b$)A", "icu-internal-compound-d1"),
    (b"\x1b$)B", "icu-internal-compound-d2"),
    (b"\x1b$)C", "icu-internal-compound-d3"),
    (b"\x1b$)D", "icu-internal-compound-d4"),
    (b"\x1b$)G", "icu-internal-compound-d5"),
    (b"\x1b$)H", "icu-internal-compound-d6"),
    (b"\x1b$)I", "icu-internal-compound-d7"),
    (b"\x1b%G", "icu-internal-compound-t"),
    (b"\x1b-L", "ibm-915_P100-1995"),
    (b"\x1b-H", "ibm-916_P100-1995"),
    (b"\x1b-D", "ibm-914_P100-1995"),
    (b"\x1b-T", "ibm-874_P100-1995"),
    (b"\x1b-B", "ibm-912_P100-1995"),
    (b"\x1b-C", "ibm-913_P100-2000"),
    (b"\x1b-_", "iso-8859_14-1998"),
    (b"\x1b-b", "ibm-923_P100-1998"),
];

/// Characters that are always written in a certain charset. The others are looked for in the first tables.
const OF: [(usize, &[(u32, u32)]); 12] = [
    (0, &[(0, 0), (9, 10), (0x20, 0x7f), (0xa0, 0xff)]),
    (
        16,
        &[
            (0x102, 0x107),
            (0x10c, 0x111),
            (0x118, 0x11b),
            (0x139, 0x13a),
            (0x13d, 0x13e),
            (0x141, 0x144),
            (0x147, 0x147),
            (0x150, 0x151),
            (0x154, 0x155),
            (0x158, 0x15b),
            (0x15e, 0x165),
            (0x16e, 0x171),
            (0x179, 0x17e),
            (0x2c7, 0x2c7),
            (0x2d8, 0x2d9),
            (0x2db, 0x2db),
            (0x2dd, 0x2dd),
        ],
    ),
    (
        17,
        &[
            (0x108, 0x10b),
            (0x11c, 0x11d),
            (0x120, 0x121),
            (0x124, 0x127),
            (0x134, 0x135),
            (0x15c, 0x15d),
            (0x16c, 0x16d),
        ],
    ),
    (
        18,
        &[
            (0x174, 0x177),
            (0x1e0a, 0x1e0b),
            (0x1e1e, 0x1e1f),
            (0x1e40, 0x1e41),
            (0x1e56, 0x1e57),
            (0x1e60, 0x1e61),
            (0x1e6a, 0x1e6b),
            (0x1e80, 0x1e85),
            (0x1ef2, 0x1ef3),
        ],
    ),
    (19, &[(0x152, 0x153), (0x178, 0x178), (0x20ac, 0x20ac)]),
    (15, &[(0xe01, 0xe3a), (0xe3f, 0xe5b)]),
    (
        14,
        &[
            (0x100, 0x101),
            (0x112, 0x113),
            (0x116, 0x117),
            (0x122, 0x123),
            (0x128, 0x12b),
            (0x12e, 0x12f),
            (0x136, 0x138),
            (0x13b, 0x13c),
            (0x145, 0x146),
            (0x14a, 0x14d),
            (0x156, 0x157),
            (0x166, 0x16b),
            (0x172, 0x173),
        ],
    ),
    (2, &[(0x2bc, 0x2bd), (0x384, 0x3ce), (0x2015, 0x2015)]),
    (
        3,
        &[
            (0x60c, 0x60c),
            (0x61b, 0x61b),
            (0x61f, 0x61f),
            (0x621, 0x63a),
            (0x640, 0x652),
            (0x660, 0x66d),
            (0x200b, 0x200b),
            (0xfe70, 0xfe72),
            (0xfe74, 0xfe74),
            (0xfe76, 0xfebe),
        ],
    ),
    (13, &[(0x5d0, 0x5ea), (0x2017, 0x2017), (0x203e, 0x203e)]),
    (12, &[(0x401, 0x45f), (0x2116, 0x2116)]),
    (1, &[(0x11e, 0x11f), (0x130, 0x131), (0x218, 0x21b)]),
];

/// How many of the first are looked through.
const SEARCHED: usize = 12;

fn tables(library: &Library) -> Result<Vec<Arc<Table>>, Fault> {
    SETS[1..].iter().map(|(_, name)| library.named_table(name)).collect::<Option<_>>().ok_or(Internal)
}

pub(super) fn can_open(library: &Library) -> bool {
    tables(library).is_ok()
}

impl Converter {
    pub(super) fn encode_compound(&mut self, library: &Library, run: &mut Encoding) -> Result<(), Fault> {
        let tables = tables(library)?;
        while let Some(c) = self.character(run)? {
            let fixed = OF.iter().find(|(_, all)| all.iter().any(|r| (r.0..=r.1).contains(&c))).map(|f| f.0);
            let (set, found) = match fixed {
                Some(0) => (Some(0), Some((1, c))),
                Some(set) => (Some(set), tables[set - 1].simple_bytes(c)),
                None => {
                    let mut all = (1..SEARCHED).filter_map(|n| Some((n, tables[n - 1].simple_bytes(c)?)));
                    all.next().map_or((None, None), |(n, found)| (Some(n), Some(found)))
                }
            };
            // A character that none has vanishes.
            let Some(set) = set else { continue };
            let mut bytes = vec![];
            if self.compound != set {
                self.compound = set;
                bytes.extend(SETS[set].0);
            }
            if let Some((count, number)) = found {
                bytes.extend(&number.to_be_bytes()[4 - count..]);
            }
            self.write(run, &bytes)?;
        }
        Ok(())
    }

    pub(super) fn decode_compound(&mut self, library: &Library, run: &mut Decoding) -> Result<(), Fault> {
        let tables = tables(library)?;
        while !run.is_done() {
            if run.is_full() {
                return Err(NoRoom);
            }
            if self.begun.first().unwrap_or(&run.rest()[0]) == &0x1b {
                let had = self.begun.len();
                let all = [&self.begun, run.rest()].concat();
                if SETS.iter().any(|(s, _)| s.len() > all.len() && s.starts_with(&all)) {
                    (self.begun, run.at) = (all, run.from.len());
                    break;
                }
                let Some(set) = SETS.iter().position(|(s, _)| all.starts_with(s)) else {
                    run.at += (had == 0) as usize;
                    return Err(Illegal);
                };
                self.compound = set;
                run.at += SETS[set].0.len() - had;
                self.begun.clear();
            }
            if self.compound == 0 {
                while let Some(b) = run.rest().first().copied().filter(|b| *b != 0x1b) {
                    if run.is_full() {
                        return Err(NoRoom);
                    }
                    run.at += 1;
                    self.put(run, &[b as u16])?;
                }
            } else if !run.is_done() {
                let end = run.at + 1 + run.rest()[1..].iter().take_while(|b| **b != 0x1b).count();
                self.decode_part(&tables[self.compound - 1], end, run)?;
            }
        }
        Ok(())
    }

    /// Bytes of a table up to a place in the input.
    pub(super) fn decode_part(&mut self, table: &Table, end: usize, run: &mut Decoding) -> Result<(), Fault> {
        let rest = run.from.split_off(end);
        let made = self.decode_by(table, run);
        run.from.extend(rest);
        made
    }
}

pub(super) fn characters(library: &Library, all: &mut Characters) {
    for table in tables(library).unwrap_or_default() {
        table.characters(all, table.own_filter());
    }
    for (from, to) in OF[0].1 {
        all.add_range(*from, *to);
    }
}
