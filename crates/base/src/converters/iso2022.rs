//! ISO 2022: escape sequences say which charset comes next. The Japanese and the Korean kind of it, by version.

use super::table::Table;
use super::Fault::*;
use super::{Converter, Decoding, Encoding, Fault, Library, Own};
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use Set::*;

const ESCAPE: u8 = 0x1b;
const OUT: u8 = 0x0e;
const IN: u8 = 0x0f;

/// A charset that a Japanese text may change to. Ascii stands for none too, where there can be none.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
enum Set {
    #[default]
    Ascii,
    Latin1,
    Greek,
    /// JIS X 0201 without its katakana, and these alone.
    Roman,
    Kana,
    /// JIS X 0208 and 0212, GB 2312 and KS C 5601.
    Japanese,
    MoreJapanese,
    Chinese,
    Korean,
}

/// Those with a table, in order.
const TABLES: [(Set, &str); 5] = [
    (Greek, "ISO8859_7"),
    (Japanese, "Shift-JIS"),
    (MoreJapanese, "jisx-212"),
    (Chinese, "noop-gb2312_gl"),
    (Korean, "ksc_5601"),
];

/// The table of the Korean kind, by version.
const KOREAN: [&str; 2] = ["ksc_5601", "icu-internal-25546"];
/// A Korean text begins with this.
const HEADER: &[u8] = b"\x1b$)C";

/// All that there is of escape sequences: what is between ESC and the last byte, and that.
const SEQUENCES: [(&[u8], &[u8]); 11] = [
    (b"(", b"@ABCDEFGHIJKR"),
    (b"$", b"@AB"),
    (b"$(", b"@ABCDEGHIJKLM"),
    (b"$)", b"ACEG"),
    (b"$*", b"H"),
    (b"$+", b"IJKLM"),
    (b"%", b"B"),
    (b"%/", b"@ACDEF"),
    (b".", b"AF"),
    (b"&", b"@"),
    (b"", b"NO"),
];

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(super) struct Half {
    /// The charsets that were named for the three places, and the place in use.
    sets: [Set; 3],
    place: usize,
    /// The place to go back to after one character of the last.
    place_before: usize,
    /// Nothing came since the last change.
    is_empty: bool,
    /// An escape sequence so far.
    seen: Vec<u8>,
}

impl Set {
    /// Two bytes each.
    fn is_wide(self) -> bool {
        matches!(self, Japanese | MoreJapanese | Chinese | Korean)
    }

    fn is_in(self, version: u32) -> bool {
        match self {
            Ascii | Roman | Kana | Japanese => true,
            MoreJapanese => version >= 1,
            Latin1 | Greek | Chinese | Korean => version >= 2,
        }
    }

    fn sequence(self) -> &'static [u8] {
        match self {
            Ascii => b"\x1b(B",
            Latin1 => b"\x1b.A",
            Greek => b"\x1b.F",
            Roman => b"\x1b(J",
            Kana => b"\x1b(I",
            Japanese => b"\x1b$B",
            MoreJapanese => b"\x1b$(D",
            Chinese => b"\x1b$A",
            Korean => b"\x1b$(C",
        }
    }

    fn named_by(sequence: &[u8]) -> Option<Self> {
        Some(match &sequence[1..] {
            b"(B" => Ascii,
            b".A" => Latin1,
            b".F" => Greek,
            b"(J" | b"(H" => Roman,
            b"(I" => Kana,
            b"$B" | b"$@" | b"&@" => Japanese,
            b"$(D" => MoreJapanese,
            b"$A" => Chinese,
            b"$(C" => Korean,
            _ => return None,
        })
    }
}

fn is_control(c: u32) -> bool {
    matches!(c, 0x0e | 0x0f | 0x1b)
}

fn is_seven(b: u8) -> bool {
    (0x21..=0x7e).contains(&b)
}

/// Bytes above 0xa0 as those of a table, without the highest bits.
fn lowered(bytes: u32) -> Option<u32> {
    let fits = (0xa1a1..=0xfefe).contains(&bytes) && (0xa1..=0xfe).contains(&(bytes & 0xff));
    fits.then(|| bytes - 0x8080)
}

/// Two bytes of Shift-JIS as those of JIS X 0208, which has 94 to a row where that has two rows in one.
fn of_shift_jis(bytes: u32) -> Option<u32> {
    if bytes > 0xeffc {
        return None;
    }
    let (lead, trail) = (bytes >> 8, bytes & 0xff);
    let row = (lead.wrapping_sub(if lead <= 0x9f { 0x70 } else { 0xb0 }) & 0xff) << 1;
    let pair = match trail {
        0..=0x7e => ((row - 1) << 8) | trail.wrapping_sub(0x1f),
        0x7f..=0x9e => ((row - 1) << 8) | (trail - 0x20),
        _ => (row << 8) | (trail - 0x7e),
    };
    (pair != 0).then_some(pair)
}

fn to_shift_jis(lead: u8, trail: u8) -> [u8; 2] {
    let (row, trail) = match (lead & 1, trail) {
        (1, 0..=0x5f) => (lead + 1, trail + 0x1f),
        (1, _) => (lead + 1, trail + 0x20),
        _ => (lead, trail + 0x7e),
    };
    let row = row >> 1;
    [if row <= 0x2f { row + 0x70 } else { row + 0xb0 }, trail]
}

struct Tables(Vec<(Set, Arc<Table>)>);

impl Tables {
    fn of(library: &Library, version: u32) -> Result<Self, Fault> {
        let has = TABLES.iter().filter(|(set, _)| set.is_in(version));
        has.map(|(set, name)| Some((*set, library.named_table(name)?))).collect::<Option<_>>().map(Self).ok_or(Internal)
    }

    fn of_set(&self, set: Set) -> Result<&Table, Fault> {
        self.0.iter().find(|t| t.0 == set).map(|t| &*t.1).ok_or(Internal)
    }
}

/// The charsets for the next character of a Japanese text, those in use first.
fn choices(version: u32, half: &Half) -> Vec<Set> {
    let mut all = vec![];
    if version >= 3 {
        all.push(Kana);
    }
    all.push(half.sets[0]);
    if half.sets[2] != Ascii {
        all.push(half.sets[2]);
    }
    for set in [Ascii, Roman, Latin1, Japanese, Greek, MoreJapanese, Chinese, Korean] {
        if set.is_in(version) && !all.contains(&set) {
            all.push(set);
        }
    }
    all
}

/// What a set has for a character: the charset to name and its place, the bytes as a number, how many, and do they come
/// back as the same character?
type Found = (Set, usize, u32, usize, bool);

fn in_set(set: Set, tables: &Tables, version: u32, half: &Half, c: u32) -> Result<Option<Found>, Fault> {
    let one = |place, byte| Ok(Some((set, place, byte, 1, true)));
    match set {
        Ascii if c <= 0x7f => one(0, c),
        Latin1 if (0xa0..=0xff).contains(&c) => one(2, c - 0x80),
        Roman => match c {
            0x5c | 0x7e => Ok(None),
            0..=0x7f => one(0, c),
            0xa5 => one(0, 0x5c),
            0x203e => one(0, 0x7e),
            _ => Ok(None),
        },
        Kana if (0xff61..=0xff9f).contains(&c) && version == 3 => one(1, c - 0xff61 + 0x21),
        Kana if (0xff61..=0xff9f).contains(&c) => {
            // As a byte with the highest bit, among those of one byte.
            let of = if half.sets[0].is_wide() { Roman } else { half.sets[0] };
            Ok(Some((of, 0, c - 0xff61 + 0xa1, 1, true)))
        }
        Ascii | Latin1 | Kana => Ok(None),
        Greek => Ok(match tables.of_set(set)?.entry(c) {
            Some((_, byte, comes_back)) if byte >= 0xa0 => Some((set, 2, byte - 0x80, 1, comes_back)),
            _ => None,
        }),
        Japanese | MoreJapanese | Chinese | Korean => Ok(match tables.of_set(set)?.entry_or_extension(c) {
            Some((2, bytes, comes_back)) => match set {
                Japanese => of_shift_jis(bytes),
                Korean => lowered(bytes),
                _ => Some(bytes),
            }
            .map(|bytes| (set, 0, bytes, 2, comes_back)),
            _ => None,
        }),
    }
}

impl Converter {
    pub(super) fn encode_japanese(&mut self, library: &Library, run: &mut Encoding) -> Result<(), Fault> {
        let Own::Iso2022(mut half) = std::mem::take(&mut self.encode_own) else { return Err(Internal) };
        let made = Tables::of(library, self.version).and_then(|t| self.encode_among_sets(&t, &mut half, run));
        self.encode_own = Own::Iso2022(half);
        made
    }

    fn encode_among_sets(&mut self, tables: &Tables, half: &mut Half, run: &mut Encoding) -> Result<(), Fault> {
        while let Some(c) = self.character(run)? {
            if is_control(c) {
                self.pending = c;
                return Err(Illegal);
            }
            // The first that comes back; else the first at all.
            let mut best = None;
            for set in choices(self.version, half) {
                match in_set(set, tables, self.version, half, c)? {
                    Some(found) if found.4 => {
                        best = Some(found);
                        break;
                    }
                    found => best = best.or(found),
                }
            }
            let Some((set, place, number, count, _)) = best else {
                self.pending = c;
                return Err(Unassigned);
            };
            let mut bytes = vec![];
            if half.place == 1 && place == 0 {
                bytes.push(IN);
                half.place = 0;
            }
            if place == 1 {
                half.sets[1] = Kana;
            } else if set != half.sets[place] {
                bytes.extend(set.sequence());
                half.sets[place] = set;
            }
            if place == 1 && half.place != 1 {
                bytes.push(OUT);
                half.place = 1;
            } else if place == 2 {
                // For one character.
                bytes.extend(b"\x1bN");
            }
            bytes.extend(&number.to_be_bytes()[4 - count..]);
            if c == 0x0d || c == 0x0a {
                half.sets[2] = Ascii;
            }
            self.write(run, &bytes)?;
        }
        if run.ends && self.pending == 0 && (half.place != 0 || half.sets[0] != Ascii) {
            let mut bytes = vec![];
            if std::mem::take(&mut half.place) != 0 {
                bytes.push(IN);
            }
            if std::mem::take(&mut half.sets[0]) != Ascii {
                bytes.extend(Ascii.sequence());
            }
            self.write(run, &bytes)?;
        }
        Ok(())
    }

    /// Goes on with an escape sequence. None: it needs more.
    fn escape(&mut self, half: &mut Half, run: &mut Decoding) -> Result<Option<Vec<u8>>, Fault> {
        let had = self.begun.len();
        while let Some(b) = run.rest().first().copied() {
            run.at += 1;
            self.begun.push(b);
            half.seen.push(b);
            if half.seen == [ESCAPE] {
                continue;
            }
            let rest = &half.seen[1..];
            let (before, last) = (&rest[..rest.len() - 1], &rest[rest.len() - 1..]);
            if half.seen[0] == ESCAPE {
                if SEQUENCES.iter().any(|(middle, all)| *middle == before && all.contains(&last[0])) {
                    return Ok(Some(std::mem::take(&mut half.seen)));
                }
                if SEQUENCES.iter().any(|(middle, _)| middle.starts_with(rest)) {
                    continue;
                }
            }
            half.seen.clear();
            self.give_back(had, run);
            return Err(IllegalEscape);
        }
        Ok(None)
    }

    /// Only the ESC was wrong: what came after it is read again.
    fn give_back(&mut self, had: usize, run: &mut Decoding) {
        if self.begun.len() <= 1 {
            return;
        }
        let (back, here) = (self.begun.len() - 1, self.begun.len() - had);
        if back > here {
            (self.before, self.before_again) = (self.begun[1..1 + back - here].to_vec(), true);
        }
        run.at -= back.min(here);
        self.begun.truncate(1);
    }

    fn escape_in_japanese(&mut self, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        let had = self.begun.len();
        if let Some(sequence) = self.escape(half, run)? {
            match Set::named_by(&sequence) {
                None if sequence == b"\x1bN" && half.sets[2] == Ascii => {
                    self.give_back(had, run);
                    return Err(IllegalEscape);
                }
                None if sequence == b"\x1bN" => {
                    if half.place < 2 {
                        half.place_before = half.place;
                    }
                    half.place = 2;
                }
                Some(set) if set.is_in(self.version) => {
                    half.sets[if matches!(set, Latin1 | Greek) { 2 } else { 0 }] = set;
                }
                _ => {
                    self.lacks = true;
                    return Err(UnsupportedEscape);
                }
            }
            if self.version == 0 && half.is_empty {
                return Err(IllegalEscape);
            }
            self.begun.clear();
        }
        Ok(())
    }

    pub(super) fn decode_japanese(&mut self, library: &Library, run: &mut Decoding) -> Result<(), Fault> {
        let Own::Iso2022(mut half) = std::mem::take(&mut self.decode_own) else { return Err(Internal) };
        let made = Tables::of(library, self.version).and_then(|t| self.decode_among_sets(&t, &mut half, run));
        self.decode_own = Own::Iso2022(half);
        made
    }

    fn decode_among_sets(&mut self, tables: &Tables, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        let mut first = None;
        let mut goes_on = !half.seen.is_empty();
        if !goes_on && self.begun.len() == 1 && !run.is_done() && !run.is_full() {
            first = self.begun.pop();
        }
        loop {
            if std::mem::take(&mut goes_on) {
                let made = self.escape_in_japanese(half, run);
                if made.is_err() || half.seen.is_empty() {
                    half.is_empty = made.is_ok();
                }
                made?;
                continue;
            }
            if let Some(lead) = first.take() {
                self.decode_wide(half.sets[half.place], lead, tables, run)?;
                continue;
            }
            let Some(b) = run.next()? else { return Ok(()) };
            match b {
                IN | OUT if self.version == 3 => {
                    half.place = (b == OUT) as usize;
                    if b == OUT {
                        half.sets[1] = Kana;
                    }
                    continue;
                }
                IN | OUT => {
                    half.is_empty = false;
                    self.begun = vec![b];
                    return Err(Illegal);
                }
                ESCAPE => {
                    run.at -= 1;
                    goes_on = true;
                    continue;
                }
                b'\r' | b'\n' => {
                    if half.sets[0] != Roman {
                        half.sets[0] = Ascii;
                    }
                    half.sets[2] = Ascii;
                    half.place = 0;
                }
                _ => {}
            }
            half.is_empty = false;
            let set = half.sets[half.place];
            if set.is_wide() {
                if run.is_done() {
                    self.begun = vec![b];
                    return Ok(());
                }
                first = Some(b);
                continue;
            }
            let c = b as u32;
            let made = match set {
                _ if (0xa1..=0xdf).contains(&b) && self.version == 4 => c + 0xff61 - 0xa1,
                Kana if (0x21..=0x5f).contains(&b) => c + 0xff61 - 0x21,
                Ascii if b <= 0x7f => c,
                Latin1 if b <= 0x7f => c + 0x80,
                Greek if b <= 0x7f => tables.of_set(Greek)?.single(b + 0x80),
                Roman if b <= 0x7f => match b {
                    0x5c => 0xa5,
                    0x7e => 0x203e,
                    _ => c,
                },
                _ => 0xffff,
            };
            if half.place == 2 {
                half.place = half.place_before;
            }
            self.begun = vec![b];
            self.take_number(made, run)?;
        }
    }

    /// A character of two bytes, the second of which is the next.
    fn decode_wide(&mut self, set: Set, lead: u8, tables: &Tables, run: &mut Decoding) -> Result<(), Fault> {
        let bytes = self.two_of_seven(lead, run)?;
        let raised = bytes.map(|b| b | 0x80);
        let bytes = match set {
            Japanese => to_shift_jis(bytes[0], bytes[1]),
            Korean => raised,
            _ => bytes,
        };
        self.take_simple(tables.of_set(set)?.simple_character(&bytes), run)
    }

    fn two_of_seven(&mut self, lead: u8, run: &mut Decoding) -> Result<[u8; 2], Fault> {
        let trail = run.rest()[0];
        self.begun = vec![lead];
        let fits = is_seven(lead) && is_seven(trail);
        if fits || !is_seven(trail) && !is_control(trail as u32) {
            run.at += 1;
            self.begun.push(trail);
        }
        if fits {
            Ok([lead, trail])
        } else {
            Err(Illegal)
        }
    }

    pub(super) fn encode_korean(&mut self, library: &Library, run: &mut Encoding) -> Result<(), Fault> {
        let table = library.named_table(KOREAN[self.version as usize]).ok_or(Internal)?;
        if self.version == 1 {
            return self.encode_by(&table, run);
        }
        while let Some(c) = self.character(run)? {
            if is_control(c) {
                self.pending = c;
                return Err(Illegal);
            }
            let bytes = match table.entry_or_extension(c) {
                Some((1, byte @ 0..=0x7f, _)) if c <= 0xffff => Some(vec![byte as u8]),
                Some((2, bytes, _)) if c <= 0xffff => lowered(bytes).map(|b| vec![(b >> 8) as u8, b as u8]),
                _ => None,
            };
            let Some(mut bytes) = bytes else {
                self.pending = c;
                return Err(Unassigned);
            };
            let state = bytes.len() as u32 - 1;
            if std::mem::replace(&mut self.encode_state, state) != state {
                bytes.insert(0, if state == 1 { OUT } else { IN });
            }
            self.write(run, &bytes)?;
        }
        if run.ends && self.pending == 0 && std::mem::take(&mut self.encode_state) == 1 {
            self.write(run, &[IN])?;
        }
        Ok(())
    }

    pub(super) fn header(&self) -> Vec<u8> {
        HEADER.to_vec()
    }

    /// The header is the only sequence there, and may come again.
    fn escape_in_korean(&mut self, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        if let Some(sequence) = self.escape(half, run)? {
            if sequence != HEADER {
                self.lacks = true;
                return Err(UnsupportedEscape);
            }
            self.begun.clear();
        }
        Ok(())
    }

    pub(super) fn decode_korean(&mut self, library: &Library, run: &mut Decoding) -> Result<(), Fault> {
        let table = library.named_table(KOREAN[self.version as usize]).ok_or(Internal)?;
        let Own::Iso2022(mut half) = std::mem::take(&mut self.decode_own) else { return Err(Internal) };
        let made = match self.version {
            0 => self.decode_shifted(&table, &mut half, run),
            _ => self.decode_between_escapes(&table, &mut half, run),
        };
        self.decode_own = Own::Iso2022(half);
        made
    }

    fn decode_between_escapes(&mut self, table: &Table, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        if !half.seen.is_empty() {
            self.escape_in_korean(half, run)?;
        }
        while !run.is_done() {
            let end = run.at + run.rest().iter().take_while(|b| **b != ESCAPE).count();
            if end > run.at {
                self.decode_part(table, end, run)?;
            }
            if run.is_done() {
                break;
            }
            self.escape_in_korean(half, run)?;
        }
        Ok(())
    }

    fn decode_shifted(&mut self, table: &Table, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        let mut first = None;
        let mut goes_on = !half.seen.is_empty();
        if !goes_on && self.begun.len() == 1 && !run.is_done() && !run.is_full() {
            first = self.begun.pop();
        }
        loop {
            if std::mem::take(&mut goes_on) {
                half.is_empty = false;
                self.escape_in_korean(half, run)?;
                continue;
            }
            if let Some(lead) = first.take() {
                let bytes = self.two_of_seven(lead, run);
                if bytes.is_err() && self.begun.len() == 2 && lead == 0 {
                    // As one number, which it then takes for one byte.
                    self.begun.remove(0);
                }
                self.take_simple(table.simple_character(&bytes?.map(|b| b | 0x80)), run)?;
                continue;
            }
            let Some(b) = run.next()? else { return Ok(()) };
            match b {
                IN => {
                    half.place = 0;
                    if std::mem::take(&mut half.is_empty) {
                        self.begun = vec![b];
                        return Err(IllegalEscape);
                    }
                    continue;
                }
                OUT => {
                    (half.place, half.is_empty) = (1, true);
                    continue;
                }
                ESCAPE => {
                    run.at -= 1;
                    goes_on = true;
                    continue;
                }
                _ => half.is_empty = false,
            }
            if half.place == 1 {
                if run.is_done() {
                    self.begun = vec![b];
                    return Ok(());
                }
                first = Some(b);
                continue;
            }
            self.begun = vec![b];
            if b > 0x7f {
                return Err(Illegal);
            }
            self.take_simple(table.simple_character(&[b]), run)?;
        }
    }

    pub(super) fn characters_of_japanese(&self, library: &Library, all: &mut super::Characters) {
        use super::table::Filter;
        all.add(0xa5);
        all.add(0x203e);
        all.add_range(0, if Latin1.is_in(self.version) { 0xff } else { 0x7f });
        if self.version >= 3 {
            all.add_range(0xff61, 0xff9f);
        }
        for (set, table) in Tables::of(library, self.version).map_or(vec![], |t| t.0) {
            table.characters(
                all,
                match set {
                    Japanese => Filter::Shifted,
                    Korean => Filter::Pairs,
                    _ => table.own_filter(),
                },
            );
        }
        all.remove_controls();
    }

    pub(super) fn characters_of_korean(&self, library: &Library, all: &mut super::Characters) {
        if let Some(table) = library.named_table(KOREAN[self.version as usize]) {
            table.characters(all, table.own_filter());
        }
        all.remove_controls();
    }
}

/// Versions from 2 on need a table that ICU's data may lack.
pub(super) fn can_open_japanese(library: &Library, version: u32) -> bool {
    Tables::of(library, version).is_ok()
}

/// The substitute is that of the table in version 1.
pub(super) fn substitute_of_korean(library: &Library, version: u32) -> Option<Vec<u8>> {
    let table = library.named_table(KOREAN[version as usize])?;
    Some(if version == 1 { table.substitute.clone() } else { vec![0x1a] })
}
