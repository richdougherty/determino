//! Converters by a table, from ICU's `.cnv` files: one for the way from bytes, which goes from state to state, and
//! another for the way to them, in stages by the bits of a character. An extension behind it has characters that it lacks,
//! and sequences of several that are converted as one.

use super::{Characters, Converter, Decoding, Encoding, Fault};
use Fault::*;

// How the bytes of a character are kept.
const ONE: u8 = 0;
const TWO: u8 = 1;
const THREE: u8 = 2;
const FOUR: u8 = 3;
/// EUC, where the first of the most bytes is one of two and is left out.
const THREE_OF_EUC: u8 = 8;
const FOUR_OF_EUC: u8 = 9;
/// One byte or two, with a byte where it changes.
const SHIFTED: u8 = 12;
/// There is only an extension, of another table.
const EXTENDS: u8 = 14;
/// The characters of two bytes alone, of a table that has others too.
const ONLY_TWO: u8 = 0xdb;

const TO_ONE: u8 = 0x0f;
const TO_TWO: u8 = 0x0e;

// What an entry of a state says, if it ends a character.
const DIRECT: u32 = 0;
const DIRECT_20: u32 = 1;
const FALLBACK_16: u32 = 2;
const FALLBACK_20: u32 = 3;
const UNIT: u32 = 4;
const PAIR: u32 = 5;
const NONE: u32 = 6;
const WRONG: u32 = 7;
const CHANGE: u32 = 8;

/// A sequence has at most so many.
const MOST_UNITS: usize = 19;
const MOST_BYTES: usize = 31;

type State = [u32; 256];

fn ends(entry: u32) -> bool {
    entry >> 31 != 0
}

fn state_of(entry: u32) -> usize {
    (entry >> 24 & 0x7f) as usize
}

fn action(entry: u32) -> u32 {
    entry >> 20 & 0xf
}

fn is_private(c: u32) -> bool {
    matches!(c, 0xe000..=0xf8ff | 0xf0000..=0x10ffff)
}

#[derive(Clone, Debug)]
pub(crate) struct Table {
    pub(super) widest: u8,
    pub(super) narrowest: u8,
    pub(super) substitute: Vec<u8>,
    output: u8,
    /// Has it characters past 0xffff, and halves of pairs as characters?
    has_pairs: bool,
    has_halves: bool,
    states: Vec<State>,
    /// What comes of a character of several bytes.
    units: Vec<u16>,
    /// The same by its place, for those that don't come back.
    fallbacks: Vec<(u32, u32)>,
    /// The first two stages, and the third.
    stages: Vec<u16>,
    bytes: Vec<u8>,
    /// A shorter way through the stages for those below 0xd800, if there is one.
    index: Vec<u16>,
    /// Which fours of ASCII are themselves, both ways.
    plain: u32,
    /// The state for two bytes, if there is no other.
    only_state: usize,
    extension: Option<Extension>,
}

/// What one character's bytes are, for a converter that looks them up in a table.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) enum Simple {
    Is(u32),
    Unassigned,
    Illegal,
}

/// Which characters count, for a converter that uses a part of a table.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) enum Filter {
    All,
    OnlyTwo,
    /// Those of a part of the table that another converter uses.
    Shifted,
    Pairs,
    Hz,
}

impl Filter {
    fn takes(self, length: usize, value: u32) -> bool {
        match self {
            Filter::All => length >= 1,
            Filter::OnlyTwo => length >= 2 && (length > 2 || value >= 0x100),
            Filter::Shifted => length == 2 && (0x8140..=0xeffc).contains(&value),
            Filter::Pairs => {
                length == 2 && (0xa1a1..=0xfefe).contains(&value) && (0xa1..=0xfe).contains(&(value & 0xff))
            }
            Filter::Hz => length == 2 && super::hz::is_pair(value),
        }
    }

    fn shortest(self) -> usize {
        if self == Filter::All {
            1
        } else {
            2
        }
    }
}

fn u16_at(data: &[u8], at: usize) -> Option<u16> {
    Some(u16::from_le_bytes(data.get(at..at + 2)?.try_into().ok()?))
}

fn u32_at(data: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_le_bytes(data.get(at..at + 4)?.try_into().ok()?))
}

fn units_at(data: &[u8], from: usize, to: usize) -> Option<Vec<u16>> {
    (from..to).step_by(2).map(|at| u16_at(data, at)).collect()
}

impl Table {
    pub(super) fn read(name: &str, file: &[u8], other: impl Fn(&str) -> Option<std::sync::Arc<Table>>) -> Option<Self> {
        let of = file.get(u16_at(file, 0)? as usize..)?;
        // Its own sizes and the like come first, and then the table.
        let (data, head) = (of.get(u32_at(of, 0)? as usize..)?, |n: usize| of.get(n).copied());
        let (narrowest, widest, sizes) = (head(70)?, head(71)?, head(79)?);
        let substitute = of.get(72..72 + head(76)? as usize)?.to_vec();
        let field = |n: usize| u32_at(data, 4 * n).map(|f| f as usize);
        let version = data.get(..3)?;
        let (head_size, lacks_bytes) = match version[0] {
            4 => (32, false),
            5 if version[1] >= 3 && field(8)? & 0xff80 == 0 => (4 * (field(8)? & 0x3f), field(8)? & 0x40 != 0),
            _ => return None,
        };
        let (output, extension) = (field(6)? as u8, field(6)? >> 8);
        let extension = if extension == 0 { None } else { Some(Extension::read(data.get(extension..)?)?) };
        let mut made = if output == EXTENDS {
            let base = data.get(head_size..)?.split(|b| *b == 0).next()?;
            let base = std::str::from_utf8(base).ok().filter(|b| *b != name)?;
            let mut made = Table::clone(&*other(base)?);
            made.extension = Some(extension?);
            if narrowest >= 2 {
                made.leave_only_two();
            }
            Table { widest, narrowest, substitute, ..made }
        } else {
            let count = field(1)?;
            let entry = |s: usize, b: usize| u32_at(data, head_size + 1024 * s + 4 * b);
            let state = |s| (0..256).map(|b| entry(s, b)).collect::<Option<Vec<_>>>()?.try_into().ok();
            let behind = head_size + 1024 * count;
            let fallback = |n: usize| Some((u32_at(data, behind + 8 * n)?, u32_at(data, behind + 8 * n + 4)?));
            let (units, stages, bytes, length) = (field(3)?, field(4)?, field(5)?, field(7)?);
            let mut made = Self {
                widest,
                narrowest,
                substitute,
                output,
                has_pairs: sizes & 1 != 0,
                has_halves: sizes & 2 != 0,
                states: (0..count).map(state).collect::<Option<_>>()?,
                units: units_at(data, units, stages)?,
                fallbacks: (0..field(2)?).map(fallback).collect::<Option<_>>()?,
                stages: units_at(data, stages, bytes)?,
                bytes: if lacks_bytes { vec![0; length] } else { data.get(bytes..bytes + length)?.to_vec() },
                index: vec![],
                plain: 0,
                only_state: 0,
                extension,
            };
            if version[1] >= 3 && !made.has_halves && count != 1 && version[2] >= 0xd7 {
                let at = bytes + if lacks_bytes { 0 } else { length };
                made.index = units_at(data, at, at + 2 * ((version[2] as usize + 1) << 2))?;
            }
            let is_plain = |four: &u32| (4 * four..4 * four + 4).all(|b| made.states[0][b as usize] == 0x8000_0000 | b);
            made.plain = (0..32).filter(is_plain).map(|n| 1 << n).sum();
            if lacks_bytes {
                made.complete(4 * field(9)?)?;
            }
            made
        };
        if matches!(made.output, SHIFTED | ONLY_TWO) {
            made.plain = 0;
        }
        if made.output == SHIFTED {
            made.widest = 3;
        }
        if let Some(extension) = &made.extension {
            let widest = extension.head(17) as u8 + (made.output == SHIFTED) as u8;
            made.widest = made.widest.max(widest);
        }
        Some(made)
    }

    /// For a charset that is the part with two bytes of another.
    fn leave_only_two(&mut self) {
        if self.output == SHIFTED {
            let entry = self.states[0][TO_TWO as usize];
            if ends(entry) && action(entry) == CHANGE && state_of(entry) != 0 {
                (self.only_state, self.output) = (state_of(entry), ONLY_TWO);
            }
        } else if self.narrowest == 1 && self.widest == 2 {
            let wrong = self.states.len() as u32;
            self.states[0].iter_mut().filter(|e| ends(**e)).for_each(|e| *e = wrong << 24);
            self.states.push([0x8000_0000 | WRONG << 20; 256]);
            self.output = ONLY_TWO;
        }
    }

    /// Some files leave out what the other way's table says too: the third stage and most of the second, which has so
    /// many bytes.
    fn complete(&mut self, size: usize) -> Option<()> {
        let first = if self.has_pairs { 0x440 } else { 0x40 };
        let there = self.stages.split_off(first);
        self.stages.resize((first + size / 2).checked_sub(there.len())?, 0);
        self.stages.extend(there);
        let mut blocks = self.index.chunks(16);
        for top in 0..first {
            let Some(block) = blocks.next() else { break };
            let second = self.stages[top] as usize;
            if second == first / 2 {
                continue;
            }
            for (n, third) in block.iter().enumerate().filter(|(_, t)| **t != 0) {
                (0..4).for_each(|i| self.stages[2 * (second + 4 * n + i)] = (third >> 4) + i as u16);
            }
        }
        // Where can a character begin?
        let mut begins = vec![false; self.states.len()];
        let (mut seen, mut next) = (vec![false; self.states.len()], vec![0]);
        while let Some(state) = next.pop() {
            if std::mem::replace(&mut seen[state], true) {
                continue;
            }
            for entry in self.states[state] {
                next.push(state_of(entry));
                if ends(entry) {
                    begins[state_of(entry)] = true;
                    begins[state] |= action(entry) <= FALLBACK_20;
                }
            }
        }
        for state in (0..self.states.len()).filter(|s| begins[*s]) {
            self.complete_from(state, 0, 0);
        }
        Some(())
    }

    fn complete_from(&mut self, state: usize, place: u32, before: u32) {
        for (byte, entry) in (0..).zip(self.states[state]) {
            let bytes = before << 8 | byte;
            if !ends(entry) {
                if state_of(entry) != state {
                    self.complete_from(state_of(entry), place + (entry & 0xff_ffff), bytes);
                }
                continue;
            }
            let at = (place + (entry & 0xffff)) as usize;
            let unit = |at: usize| self.units.get(at).map_or(0xffff, |u| *u as u32);
            let c = match action(entry) {
                DIRECT => entry & 0xffff,
                DIRECT_20 => (entry & 0xf_ffff) + 0x10000,
                UNIT if unit(at) < 0xfffe => unit(at),
                PAIR => match unit(at) {
                    c @ 0..=0xd7ff => c,
                    c @ 0xd800..=0xdbff => 0x10000 + ((c & 0x3ff) << 10) + (unit(at + 1) & 0x3ff),
                    0xe000 => unit(at + 1),
                    _ => continue,
                },
                _ => continue,
            };
            self.keep(c, bytes);
        }
    }

    fn keep(&mut self, c: u32, bytes: u32) {
        let second = 2 * (self.stages[c as usize >> 10] as usize + (c as usize >> 4 & 0x3f));
        let at = 16 * self.stages[second] as usize + (c as usize & 0xf);
        let bytes = match (self.output, bytes) {
            (THREE_OF_EUC, 0x1_0000..=0x8e_ffff) => bytes & 0x7fff,
            (THREE_OF_EUC, 0x8f_0000..) => bytes & 0xff7f,
            (FOUR_OF_EUC, 0x100_0000..=0x8eff_ffff) => bytes & 0x7f_ffff,
            (FOUR_OF_EUC, 0x8f00_0000..) => bytes & 0xff_7fff,
            _ => bytes,
        };
        let all = match self.size() {
            3 => bytes.to_be_bytes()[1..].to_vec(),
            size => bytes.to_le_bytes()[..size].to_vec(),
        };
        self.bytes[at * all.len()..][..all.len()].copy_from_slice(&all);
        self.stages[second + 1] |= 1 << (c & 0xf);
    }

    /// Of a character in the third stage.
    fn size(&self) -> usize {
        match self.output {
            THREE | FOUR_OF_EUC => 3,
            FOUR => 4,
            _ => 2,
        }
    }

    fn kept(&self, at: usize) -> u32 {
        let size = self.size();
        let Some(all) = self.bytes.get(at * size..(at + 1) * size) else { return 0 };
        let high_first = size == 3;
        (0..size).map(|n| (all[n] as u32) << (8 * if high_first { size - 1 - n } else { n })).sum()
    }

    /// A table of EBCDIC with the numbers of its two ends of a line exchanged, as on z/OS. None: it isn't one.
    pub(super) fn with_ends_of_lines_exchanged(&self) -> Option<Self> {
        const ENDS: [(u32, u32); 2] = [(0xa, 0x25), (0x85, 0x15)];
        let mut made = self.clone();
        if !matches!(self.output, ONE | SHIFTED) || ENDS.iter().any(|(c, b)| self.states[0][*b as usize] != 1 << 31 | c)
        {
            return None;
        }
        made.states[0].swap(0x15, 0x25);
        let place = |c: u32| {
            let (top, middle) = (self.stages[c as usize >> 10] as usize, c as usize >> 4 & 0x3f);
            let of = if self.output == ONE { top + middle } else { 2 * (top + middle) };
            let more = if self.output == ONE { self.stages[of] as usize } else { 16 * self.stages[of] as usize };
            more + (c as usize & 0xf)
        };
        for (c, other) in [(0xa, 0x85), (0x85, 0xa)] {
            made.bytes[2 * place(c)..][..2].copy_from_slice(&self.bytes[2 * place(other)..][..2]);
        }
        Some(made)
    }

    /// The bytes of a character as one number, and how many; its extension isn't asked.
    fn bytes_of(&self, c: u32) -> Option<(u32, usize)> {
        if c > 0xffff && !self.has_pairs {
            return None;
        }
        let second = self.stages[c as usize >> 10] as usize + (c as usize >> 4 & 0x3f);
        let low = c as usize & 0xf;
        if self.output == ONE {
            let value = self.kept(self.stages[second] as usize + low);
            // Above are marks of whether it comes back, or is for private use.
            return (value >= 0xc00).then_some((value & 0xff, 1));
        }
        let (value, returns) = if c <= 0xd7ff && !self.index.is_empty() {
            let value = self.kept(self.index[c as usize >> 6] as usize + (c as usize & 0x3f));
            (value, value != 0)
        } else {
            let value = self.kept(16 * self.stages[2 * second] as usize + low);
            (value, self.stages[2 * second + 1] >> low & 1 != 0)
        };
        if self.output == ONLY_TWO && value <= 0xff || !(returns || is_private(c) && value != 0) {
            return None;
        }
        Some(match (self.output, value) {
            (_, 0..=0xff) => (value, 1),
            (THREE_OF_EUC, _) if value & 0x8000 == 0 => (value | 0x8e_8000, 3),
            (THREE_OF_EUC, _) if value & 0x80 == 0 => (value | 0x8f_0080, 3),
            (_, 0..=0xffff) => (value, 2),
            (FOUR_OF_EUC, _) if value & 0x80_0000 == 0 => (value | 0x8e80_0000, 4),
            (FOUR_OF_EUC, _) if value & 0x8000 == 0 => (value | 0x8f00_8000, 4),
            (_, 0..=0xff_ffff) => (value, 3),
            _ => (value, 4),
        })
    }

    /// The same for a converter that uses the table for single characters, with the extension: how many bytes, and the
    /// bytes as one number.
    pub(super) fn simple_bytes(&self, c: u32) -> Option<(usize, u32)> {
        if !matches!(self.output, ONE | TWO) && (c <= 0xffff || self.has_pairs) {
            return None;
        }
        self.entry_or_extension(c).map(|(count, bytes, _)| (count, bytes))
    }

    /// The same as if all its characters had one byte or two, and whether they come back as the same character.
    pub(super) fn entry_or_extension(&self, c: u32) -> Option<(usize, u32, bool)> {
        self.entry(c).or_else(|| match self.extension.as_ref()?.of_character(c, &[], &[], true) {
            Match::Is(0, value) if length_of(value) <= 3 => {
                Some((length_of(value), value & 0xff_ffff, value >> 31 != 0))
            }
            Match::None | Match::Open(_) | Match::Is(..) => None,
        })
    }

    pub(super) fn entry(&self, c: u32) -> Option<(usize, u32, bool)> {
        if c > 0xffff && !self.has_pairs {
            return None;
        }
        let second = self.stages[c as usize >> 10] as usize + (c as usize >> 4 & 0x3f);
        let low = c as usize & 0xf;
        if self.output == ONE {
            let value = self.kept(self.stages[second] as usize + low);
            return (value >= 0xc00).then_some((1, value & 0xff, value >= 0xf00));
        }
        let value = self.kept(16 * self.stages[2 * second] as usize + low);
        let comes_back = self.stages[2 * second + 1] >> low & 1 != 0;
        let counts = comes_back || is_private(c) && value != 0;
        counts.then_some((if value <= 0xff { 1 } else { 2 }, value, comes_back))
    }

    /// What one byte is in a table that has no others; above 0xfffd: nothing.
    pub(super) fn single(&self, byte: u8) -> u32 {
        self.states[0][byte as usize] & 0xffff
    }

    /// Exactly one character from all these bytes.
    pub(super) fn simple_character(&self, bytes: &[u8]) -> Simple {
        let (mut state, mut place) = (self.only_state, 0);
        for (n, byte) in bytes.iter().enumerate() {
            let entry = self.states[state][*byte as usize];
            if !ends(entry) {
                state = state_of(entry);
                place += entry & 0xff_ffff;
                continue;
            }
            let at = place + (entry & 0xffff);
            let unit = |at: u32| self.units.get(at as usize).map_or(0xffff, |u| *u as u32);
            let c = match action(entry) {
                DIRECT | FALLBACK_16 => Some(entry & 0xffff),
                DIRECT_20 | FALLBACK_20 => Some((entry & 0xf_ffff) + 0x10000),
                UNIT if unit(at) == 0xfffe => self.fallback(at),
                UNIT => Some(unit(at)),
                PAIR => match unit(at) {
                    c @ 0..=0xd7ff => Some(c),
                    c @ 0xd800..=0xdfff => Some(((c & 0x3ff) << 10) + unit(at + 1) + 0x10000 - 0xdc00),
                    0xe000 | 0xe001 => Some(unit(at + 1)),
                    0xffff => return Simple::Illegal,
                    _ => None,
                },
                NONE => None,
                _ => return Simple::Illegal,
            };
            if n + 1 != bytes.len() {
                return Simple::Illegal;
            }
            return match c {
                Some(0xffff) => Simple::Illegal,
                Some(c) if c != 0xfffe => Simple::Is(c),
                _ => match self.extension.as_ref().map(|e| e.of_bytes(None, &[], bytes, true)) {
                    Some(Match::Is(count, value)) if count == bytes.len() && value <= 0x2f_ffff => {
                        Simple::Is(value - 0x1f_0000)
                    }
                    _ => Simple::Unassigned,
                },
            };
        }
        Simple::Illegal
    }

    fn fallback(&self, place: u32) -> Option<u32> {
        self.fallbacks.binary_search_by_key(&place, |f| f.0).ok().map(|n| self.fallbacks[n].1)
    }

    pub(super) fn own_filter(&self) -> Filter {
        if self.output == ONLY_TWO {
            Filter::OnlyTwo
        } else {
            Filter::All
        }
    }

    /// Adds those that come back as they were.
    pub(super) fn characters(&self, all: &mut Characters, filter: Filter) {
        for c in 0..if self.has_pairs { 0x110000 } else { 0x10000 } {
            let second = self.stages[c as usize >> 10] as usize + (c as usize >> 4 & 0x3f);
            let low = c as usize & 0xf;
            let has = if self.output == ONE {
                self.stages[second] != 0 && self.kept(self.stages[second] as usize + low) >= 0xf00
            } else {
                let value = || self.kept(16 * self.stages[2 * second] as usize + low);
                self.stages[2 * second + 1] >> low & 1 != 0 && (filter == Filter::All || filter.takes(2, value()))
            };
            if has {
                all.add(c);
            }
        }
        if let Some(extension) = &self.extension {
            extension.characters(all, filter);
        }
    }
}

/// Characters that a table lacks, and sequences.
#[derive(Clone, Debug)]
struct Extension(Vec<u8>);

/// What a sequence of bytes or units begins.
enum Match<T> {
    None,
    /// It may still become something with more.
    Open(usize),
    /// So many of them make this.
    Is(usize, T),
}

impl Extension {
    fn read(data: &[u8]) -> Option<Self> {
        let size = u32_at(data, 4 * 31)? as usize;
        Some(Self(data.get(..size)?.to_vec()))
    }

    fn head(&self, n: usize) -> usize {
        u32_at(&self.0, 4 * n).expect("as long as it says") as usize
    }

    fn unit(&self, part: usize, n: usize) -> u16 {
        u16_at(&self.0, self.head(part) + 2 * n).unwrap_or(0)
    }

    fn word(&self, part: usize, n: usize) -> u32 {
        u32_at(&self.0, self.head(part) + 4 * n).unwrap_or(0)
    }

    /// Bytes to characters. `shifted`: is it about one byte alone, or about more? None: about any.
    fn of_bytes(&self, shifted: Option<bool>, before: &[u8], rest: &[u8], last: bool) -> Match<u32> {
        if self.head(2) == 0 {
            return Match::None;
        }
        let (mut rest, mut last) = (rest, last);
        if shifted == Some(false) {
            match before.len() {
                0 => rest = &rest[..rest.len().min(1)],
                1 => rest = &[],
                _ => return Match::None,
            }
            last = true;
        }
        let fits = |count: usize| shifted.is_none_or(|more| more == (count != 1));
        let (mut at, mut found) = (0, Match::None);
        for count in 0.. {
            let head = self.word(1, at);
            let value = head & 0xff_ffff;
            if value != 0 && fits(count) {
                found = Match::Is(count, value);
            }
            let Some(byte) = before.iter().chain(rest).nth(count) else {
                if !last && count <= MOST_BYTES {
                    return Match::Open(count);
                }
                break;
            };
            let entries = (1..=(head >> 24) as usize).map(|n| self.word(1, at + n));
            let value = entries.into_iter().find(|e| e >> 24 == *byte as u32).unwrap_or(0) & 0xff_ffff;
            if value == 0 {
                break;
            }
            if value >= 0x1f_0000 {
                if fits(count + 1) {
                    found = Match::Is(count + 1, value);
                }
                break;
            }
            at = value as usize;
        }
        match found {
            Match::Is(0, _) => Match::None,
            Match::Is(count, value) => Match::Is(count, value & !(1 << 23)),
            Match::None | Match::Open(_) => found,
        }
    }

    fn units_of(&self, value: u32) -> Vec<u16> {
        if value <= 0x2f_ffff {
            let c = value - 0x1f_0000;
            return if c > 0xffff { super::pair_of(c).to_vec() } else { vec![c as u16] };
        }
        let (from, count) = ((value & 0x3_ffff) as usize, (value >> 18) as usize - 12);
        (from..from + count).map(|n| self.unit(3, n)).collect()
    }

    fn of_first(&self, c: u32) -> u32 {
        let (top, c) = ((c >> 10) as usize, c as usize);
        if top >= self.head(11) {
            return 0;
        }
        let second = self.unit(10, top) as usize + (c >> 4 & 0x3f);
        let third = ((self.unit(10, second) as usize) << 2) + (c & 0xf);
        self.word(15, self.unit(13, third) as usize)
    }

    /// A character and the units after it to bytes. What it counts are the units.
    fn of_character(&self, c: u32, before: &[u16], rest: &[u16], last: bool) -> Match<u32> {
        // It comes back, or is the best there is, or is for private use.
        let counts = |value: u32| (value >> 30 != 0 || is_private(c)) && value >> 29 & 1 == 0;
        let first = self.of_first(c);
        if first == 0 {
            return Match::None;
        }
        let mut found = Match::None;
        if first >> 24 != 0 {
            if counts(first) {
                found = Match::Is(0, first);
            }
        } else {
            let mut at = first as usize;
            for count in 0.. {
                let (entries, value) = (self.unit(5, at) as usize, self.word(6, at));
                if value != 0 && counts(value) {
                    found = Match::Is(count, value);
                }
                let Some(unit) = before.iter().chain(rest).nth(count) else {
                    if !last && count <= MOST_UNITS {
                        return Match::Open(count);
                    }
                    break;
                };
                let Some(n) = (at + 1..=at + entries).find(|n| self.unit(5, *n) == *unit) else { break };
                let value = self.word(6, n);
                if value >> 24 != 0 {
                    if counts(value) {
                        found = Match::Is(count + 1, value);
                    }
                    break;
                }
                at = value as usize;
            }
        }
        match found {
            // No bytes for it, and only which of two others to put there.
            Match::Is(_, 0x8000_0001) => Match::None,
            Match::None | Match::Open(_) | Match::Is(..) => found,
        }
    }

    fn bytes_of(&self, value: u32) -> Vec<u8> {
        let (count, value) = (length_of(value), value & 0xff_ffff);
        if count <= 3 {
            return value.to_be_bytes()[4 - count..].to_vec();
        }
        self.0[self.head(8) + value as usize..][..count].to_vec()
    }

    fn characters(&self, all: &mut Characters, filter: Filter) {
        for c in 0..(self.head(11) as u32) << 10 {
            let value = self.of_first(c);
            if value == 0 {
                continue;
            }
            if value >> 24 == 0 {
                let mut text = if c > 0xffff { super::pair_of(c).to_vec() } else { vec![c as u16] };
                self.sequences(all, filter, c, &mut text, value as usize);
            } else if returns(value, filter) && filter.takes(length_of(value), value & 0xff_ffff) {
                all.add(c);
            }
        }
    }

    fn sequences(&self, all: &mut Characters, filter: Filter, first: u32, text: &mut Vec<u16>, at: usize) {
        if returns(self.word(6, at), filter) {
            if text.len() == if first > 0xffff { 2 } else { 1 } {
                all.add(first);
            } else {
                all.joined.insert(text.clone());
            }
        }
        for n in at + 1..=at + self.unit(5, at) as usize {
            let value = self.word(6, n);
            text.push(self.unit(5, n));
            if value != 0 && value >> 24 == 0 {
                self.sequences(all, filter, first, text, value as usize);
            } else if returns(value, filter) {
                all.joined.insert(text.clone());
            }
            text.pop();
        }
    }
}

fn length_of(value: u32) -> usize {
    (value >> 24 & 0x1f) as usize
}

fn returns(value: u32, filter: Filter) -> bool {
    value >> 31 != 0 && value >> 29 & 1 == 0 && length_of(value) >= filter.shortest()
}

/// Characters that GB 18030 has in order, by a number that is computed: from, to, and the first number.
const COMPUTED: [(u32, u32, u32); 14] = {
    const fn number(bytes: u32) -> u32 {
        let [a, b, c, d] = bytes.to_be_bytes();
        ((a as u32 - 0x81) * 10 + b as u32 - 0x30) * 1260 + (c as u32 - 0x81) * 10 + d as u32 - 0x30
    }
    [
        (0x0452, 0x1e3e, number(0x8130_d330)),
        (0x1e40, 0x200f, number(0x8135_f438)),
        (0x2643, 0x2e80, number(0x8137_a839)),
        (0x361b, 0x3917, number(0x8230_a633)),
        (0x3ce1, 0x4055, number(0x8231_d438)),
        (0x4160, 0x4336, number(0x8232_c937)),
        (0x44d7, 0x464b, number(0x8233_a339)),
        (0x478e, 0x4946, number(0x8233_e838)),
        (0x49b8, 0x4c76, number(0x8234_a131)),
        (0x9fa6, 0xd7ff, number(0x8235_8f33)),
        (0xe865, 0xf92b, number(0x8336_d030)),
        (0xfa2a, 0xfe2f, number(0x8430_9c38)),
        (0xffe6, 0xffff, number(0x8431_a234)),
        (0x10000, 0x10ffff, number(0x9030_8130)),
    ]
};

impl Converter {
    pub(super) fn encode_by(&mut self, table: &Table, run: &mut Encoding) -> Result<(), Fault> {
        let shifts = table.output == SHIFTED;
        if let (Some(first), Some(extension)) = (self.joined_first, &table.extension) {
            match extension.of_character(first, &self.joined, run.rest(), run.ends) {
                Match::Is(count, value) => {
                    let had = self.joined.len();
                    self.joined_first = None;
                    self.joined.drain(..count.min(had));
                    run.at += count.saturating_sub(had);
                    self.joined_again = count < had;
                    self.write_joined(extension, value, run)?;
                }
                Match::Open(count) => {
                    self.joined.extend(&run.rest()[..count - self.joined.len()]);
                    run.at = run.from.len();
                }
                Match::None => {
                    (self.pending, self.joined_first) = (first, None);
                    self.joined_again = !self.joined.is_empty();
                    return Err(Unassigned);
                }
            }
            if self.joined_again {
                return Ok(());
            }
        }
        if shifts {
            self.encode_state = self.encode_state.max(1);
        }
        loop {
            let c = if table.has_halves { run.next()?.map(|u| u as u32) } else { self.character(run)? };
            let Some(c) = c else { break };
            if c <= 0x7f && table.plain >> (c >> 2) & 1 != 0 {
                run.to.push(c as u8);
                continue;
            }
            let Some((value, length)) = table.bytes_of(c) else {
                self.extend_encoding(table, c, run)?;
                continue;
            };
            let bytes = value.to_be_bytes();
            let bytes = &bytes[4 - length..];
            if shifts && self.encode_state != length as u32 {
                self.encode_state = length as u32;
                self.write(run, &[&[if length == 1 { TO_ONE } else { TO_TWO }], bytes].concat())?;
            } else {
                self.write(run, bytes)?;
            }
        }
        if shifts && self.encode_state == 2 && run.ends && self.pending == 0 {
            self.encode_state = 1;
            self.write(run, &[TO_ONE])?;
        }
        Ok(())
    }

    fn write_joined(&mut self, extension: &Extension, value: u32, run: &mut Encoding) -> Result<(), Fault> {
        let mut bytes = extension.bytes_of(value);
        if self.encode_state != 0 {
            let state = bytes.len().min(2) as u32;
            if std::mem::replace(&mut self.encode_state, state) != state {
                bytes.insert(0, if state == 1 { TO_ONE } else { TO_TWO });
            }
        }
        self.write(run, &bytes)
    }

    fn extend_encoding(&mut self, table: &Table, c: u32, run: &mut Encoding) -> Result<(), Fault> {
        if let Some(extension) = &table.extension {
            match extension.of_character(c, &[], run.rest(), run.ends) {
                Match::Is(_, value) if table.output == ONLY_TWO && length_of(value) == 1 => {}
                Match::Is(count, value) => {
                    run.at += count;
                    return self.write_joined(extension, value, run);
                }
                Match::Open(_) => {
                    (self.joined_first, self.joined) = (Some(c), run.rest().to_vec());
                    run.at = run.from.len();
                    return Ok(());
                }
                Match::None => {}
            }
        }
        if let Some((from, _, number)) = COMPUTED.iter().find(|r| self.is_of_18030 && (r.0..=r.1).contains(&c)) {
            let n = number + (c - from);
            let all = [0x81 + n / 12600, 0x30 + n / 1260 % 10, 0x81 + n / 10 % 126, 0x30 + n % 10];
            return self.write(run, &all.map(|b| b as u8));
        }
        self.pending = c;
        Err(Unassigned)
    }

    /// Of a table that changes between one byte and two: in which it is.
    fn shifted(&self, table: &Table) -> Option<bool> {
        match table.output {
            SHIFTED => Some(self.mode != 0),
            ONLY_TWO => Some(true),
            _ => None,
        }
    }

    pub(super) fn decode_by(&mut self, table: &Table, run: &mut Decoding) -> Result<(), Fault> {
        if let (Some(extension), false) = (&table.extension, self.before.is_empty()) {
            match extension.of_bytes(self.shifted(table), &self.before, run.rest(), run.ends) {
                Match::Is(count, value) => {
                    let had = self.before.len();
                    self.before.drain(..count.min(had));
                    run.at += count.saturating_sub(had);
                    self.before_again = count < had;
                    self.put(run, &extension.units_of(value))?;
                }
                Match::Open(count) => {
                    self.before.extend(&run.rest()[..count - self.before.len()]);
                    run.at = run.from.len();
                }
                Match::None => {
                    let rest = self.before.split_off(self.before_first);
                    self.begun = std::mem::replace(&mut self.before, rest);
                    self.before_again = !self.before.is_empty();
                    return Err(Unassigned);
                }
            }
            if self.before_again {
                return Ok(());
            }
        }
        let is_single = table.states.len() == 1;
        let mut state = self.mode as usize;
        if state == 0 {
            state = table.only_state;
        }
        let start = run.at;
        let made = self.decode_from(table, run, &mut state, is_single, start);
        if !is_single {
            self.mode = state as i32;
        }
        made
    }

    fn decode_from(
        &mut self,
        table: &Table,
        run: &mut Decoding,
        state: &mut usize,
        is_single: bool,
        start: usize,
    ) -> Result<(), Fault> {
        while let Some(byte) = run.next()? {
            let entry = table.states[*state][byte as usize];
            self.begun.push(byte);
            if !ends(entry) {
                *state = state_of(entry);
                self.decode_state += entry & 0xff_ffff;
                continue;
            }
            self.mode = *state as i32;
            *state = state_of(entry);
            let place = std::mem::take(&mut self.decode_state) + (entry & 0xffff);
            let unit = |more: u32| table.units.get((place + more) as usize).map_or(0xffff, |u| *u as u32);
            let mut wrong = false;
            let c = match action(entry) {
                DIRECT | FALLBACK_16 => Some(entry & 0xffff),
                DIRECT_20 | FALLBACK_20 => Some((entry & 0xf_ffff) + 0x10000),
                UNIT => match unit(0) {
                    0xfffe => table.fallback(place),
                    0xffff => {
                        wrong = true;
                        None
                    }
                    c => Some(c),
                },
                PAIR => match unit(0) {
                    c @ 0..=0xd7ff => Some(c),
                    c @ 0xd800..=0xdfff => Some(0x10000 + ((c & 0x3ff) << 10) + (unit(1) & 0x3ff)),
                    0xe000 | 0xe001 => Some(unit(1)),
                    c => {
                        wrong = c == 0xffff;
                        None
                    }
                },
                NONE => None,
                CHANGE if table.only_state == 0 => {
                    self.begun.clear();
                    continue;
                }
                CHANGE => {
                    *state = self.mode as usize;
                    wrong = true;
                    None
                }
                WRONG => {
                    wrong = true;
                    None
                }
                _ => {
                    self.begun.clear();
                    continue;
                }
            };
            if let Some(c) = c {
                self.begun.clear();
                self.put_character(run, c)?;
            } else if wrong {
                if is_single {
                    self.begun.clear();
                } else {
                    self.leave_what_may_begin(table, run, *state, start);
                }
                return Err(Illegal);
            } else {
                self.extend_decoding(table, run)?;
            }
        }
        Ok(())
    }

    /// What was wrong is the first byte, and those after it up to one that may begin a character.
    fn leave_what_may_begin(&mut self, table: &Table, run: &mut Decoding, state: usize, start: usize) {
        fn has_end(table: &Table, state: usize) -> bool {
            let row = &table.states[state];
            row.iter().any(|e| ends(*e) && action(*e) != WRONG)
                || row.iter().any(|e| !ends(*e) && has_end(table, state_of(*e)))
        }
        let begins = |byte: &u8| {
            let entry = table.states[state][*byte as usize];
            if !ends(entry) {
                return has_end(table, state_of(entry));
            }
            action(entry) != WRONG && !(action(entry) == CHANGE && table.only_state != 0)
        };
        let Some(n) = self.begun.iter().skip(1).position(begins) else { return };
        let rest = self.begun.split_off(n + 1);
        if rest.len() <= run.at - start {
            run.at -= rest.len();
        } else {
            self.before = rest[..rest.len() - (run.at - start)].to_vec();
            (self.before_again, run.at) = (true, start);
        }
    }

    fn extend_decoding(&mut self, table: &Table, run: &mut Decoding) -> Result<(), Fault> {
        if let Some(extension) = &table.extension {
            match extension.of_bytes(self.shifted(table), &self.begun, run.rest(), run.ends) {
                Match::Is(count, value) => {
                    run.at += count - self.begun.len();
                    self.begun.clear();
                    return self.put(run, &extension.units_of(value));
                }
                Match::Open(_) => {
                    self.before_first = self.begun.len();
                    self.before = std::mem::take(&mut self.begun);
                    self.before.extend(run.rest());
                    run.at = run.from.len();
                    return Ok(());
                }
                Match::None => {}
            }
        }
        if let (true, [a, b, c, d]) = (self.is_of_18030, &self.begun[..]) {
            let digit = |byte: u8, from: u8| (byte - from) as u32;
            let n = (digit(*a, 0x81) * 10 + digit(*b, 0x30)) * 1260 + digit(*c, 0x81) * 10 + digit(*d, 0x30);
            let of = COMPUTED.iter().find(|r| (r.2..=r.2 + (r.1 - r.0)).contains(&n));
            if let Some((from, _, number)) = of {
                self.begun.clear();
                return self.put_character(run, from + (n - number));
            }
        }
        Err(Unassigned)
    }
}
