//! ICU's converters between UTF-16 and the bytes of other charsets, from the tables in its own data file, with its
//! behaviour where input comes in pieces, output has no room and something can't be converted.
//!
//! A conversion is run by [`Converter::encode`] and [`Converter::decode`]. They call the converter's own code, which
//! stops at what it can't convert, and then do about that what was asked for.

mod bocu;
mod compound;
mod hz;
mod iscii;
mod iso2022;
mod lmbcs;
mod names;
mod scsu;
mod seven;
mod table;
#[cfg(test)]
mod tests;
mod unicode;

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::{Arc, Mutex, OnceLock};
use table::{Filter, Simple, Table};
use unicode::Order;

/// Why a converter stopped, by ICU's numbers.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
#[repr(i32)]
pub enum Fault {
    /// What ICU calls an internal error.
    Internal = 5,
    /// A character that the other side doesn't have.
    Unassigned = 10,
    /// The input ends in the middle of a character.
    Truncated = 11,
    /// No character at all.
    Illegal = 12,
    NoRoom = 15,
    IllegalEscape = 18,
    UnsupportedEscape = 19,
}

use Fault::*;

/// What to do about what can't be converted.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum About {
    Report,
    Ignore,
    #[default]
    Replace,
}

/// The same for both kinds of it, and what is put in its place: bytes, or units of UTF-16.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Instead {
    pub malformed: About,
    pub unmappable: About,
    pub with: Vec<u16>,
}

/// Input and output of one call. `F` and `T` are the units of both sides.
pub(crate) struct Run<F, T> {
    from: Vec<F>,
    at: usize,
    ends: bool,
    to: Vec<T>,
    room: usize,
}

impl<F: Copy, T> Run<F, T> {
    fn is_full(&self) -> bool {
        self.to.len() >= self.room
    }

    fn is_done(&self) -> bool {
        self.at >= self.from.len()
    }

    fn rest(&self) -> &[F] {
        &self.from[self.at..]
    }

    /// The next unit; for loops that end at the end of the input and stop where there is no room for anything.
    fn next(&mut self) -> Result<Option<F>, Fault> {
        match self.from.get(self.at) {
            None => Ok(None),
            Some(_) if self.is_full() => Err(NoRoom),
            Some(f) => {
                self.at += 1;
                Ok(Some(*f))
            }
        }
    }
}

type Encoding = Run<u16, u8>;
type Decoding = Run<u8, u16>;

/// What a call did.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Outcome<T> {
    /// How many units of the input it used.
    pub took: usize,
    pub made: Vec<T>,
    pub fault: Option<Fault>,
}

/// How a converter works.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Kind {
    Table,
    /// Those from here on compute what stands for a character, perhaps with the help of tables. ASCII and Latin-1 end at
    /// this one.
    To(u8),
    Utf8,
    /// CESU-8.
    Utf8InHalves,
    Utf16(Order),
    Utf32(Order),
    Utf7,
    Imap,
    Bocu,
    Scsu,
    Hz,
    Japanese,
    Korean,
    Compound,
    Iscii,
    Lmbcs,
}

/// What a direction of some of them remembers beyond a few numbers.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
enum Own {
    #[default]
    Nothing,
    Scsu(scsu::Half),
    Hz(hz::Half),
    Iso2022(iso2022::Half),
    Iscii(iscii::Half),
}

impl Kind {
    /// By the name as it is compared. Ok(None): it has a table.
    fn of(name: &str, locale: &str) -> Result<Option<Self>, Fault> {
        Ok(Some(match names::compared(name).as_str() {
            "usascii" => Kind::To(0x7f),
            "iso88591" => Kind::To(0xff),
            "utf8" => Kind::Utf8,
            "cesu8" => Kind::Utf8InHalves,
            "utf16" => Kind::Utf16(Order::Marked),
            "utf16be" | "utf16oppositeendian" => Kind::Utf16(Order::High),
            "utf16le" | "utf16platformendian" => Kind::Utf16(Order::Low),
            "utf32" => Kind::Utf32(Order::Marked),
            "utf32be" | "utf32oppositeendian" => Kind::Utf32(Order::High),
            "utf32le" | "utf32platformendian" => Kind::Utf32(Order::Low),
            "utf7" => Kind::Utf7,
            "imapmailboxname" => Kind::Imap,
            "bocu1" => Kind::Bocu,
            "scsu" => Kind::Scsu,
            "hz" => Kind::Hz,
            "iso2022" => match locale.split('_').next() {
                Some("ja" | "jp") => Kind::Japanese,
                Some("ko" | "kr") => Kind::Korean,
                // Those of China need tables that ICU's data doesn't have.
                _ => return Err(Internal),
            },
            "x11compoundtext" => Kind::Compound,
            "iscii" => Kind::Iscii,
            "lmbcs1" => Kind::Lmbcs,
            _ => return Ok(None),
        }))
    }

    /// The highest version that there is of it, its narrowest and widest characters, and its substitute.
    fn about(self) -> (u32, u8, u8, &'static [u8]) {
        match self {
            Kind::Table => (9, 1, 1, b""),
            Kind::To(_) => (9, 1, 1, b"\x1a"),
            Kind::Utf8 | Kind::Utf8InHalves => (9, 1, 3, b"\xef\xbf\xbd"),
            Kind::Utf16(Order::High) => (1, 2, 2, b"\xff\xfd"),
            Kind::Utf16(Order::Low) => (1, 2, 2, b"\xfd\xff"),
            Kind::Utf16(Order::Marked) => (2, 2, 2, b"\xfd\xff"),
            Kind::Utf32(Order::High) => (9, 4, 4, b"\x00\x00\xff\xfd"),
            Kind::Utf32(_) => (9, 4, 4, b"\xfd\xff\x00\x00"),
            Kind::Utf7 | Kind::Imap => (1, 1, 4, b"?"),
            Kind::Bocu | Kind::Hz => (9, 1, 4, b"\x1a"),
            Kind::Scsu => (9, 1, 3, b""),
            Kind::Japanese => (4, 1, 6, b"\x1a"),
            Kind::Korean => (1, 1, 8, b"\x1a"),
            Kind::Compound => (9, 1, 6, b"\xef"),
            Kind::Iscii => (8, 1, 4, b"\x1a"),
            Kind::Lmbcs => (9, 1, 3, b"?"),
        }
    }

    fn own(self, version: u32) -> Own {
        match self {
            Kind::Scsu => Own::Scsu(scsu::Half::default()),
            Kind::Hz => Own::Hz(hz::Half::default()),
            Kind::Japanese | Kind::Korean => Own::Iso2022(iso2022::Half::default()),
            Kind::Iscii => Own::Iscii(iscii::Half::new(version)),
            _ => Own::Nothing,
        }
    }
}

/// One of ICU's converters with what it has to remember between calls. Both directions are apart from each other, except
/// in compound text.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Converter {
    kind: Kind,
    /// Of its table, if it has one.
    table: String,
    version: u32,
    /// GB 18030 computes most characters that its table lacks.
    is_of_18030: bool,
    pub widest: u8,
    pub narrowest: u8,
    /// Its own bytes for what it can't convert.
    pub substitute: Vec<u8>,
    /// The charset of compound text in use, which a reset leaves as it is.
    compound: usize,

    pub encodes_instead: Instead,
    /// The first half of a pair, or the character that couldn't be converted. 0: none.
    pending: u32,
    encode_state: u32,
    encode_own: Own,
    /// The start of several characters that may be converted together: the first, and the units after it.
    joined_first: Option<u32>,
    joined: Vec<u16>,
    /// They didn't match, and are to be converted again.
    joined_again: bool,
    spilt_bytes: Vec<u8>,
    /// How many units the last that couldn't be converted had.
    pub wrong_units: usize,

    pub decodes_instead: Instead,
    decode_state: u32,
    decode_own: Own,
    mode: i32,
    /// The bytes of a character so far.
    begun: Vec<u8>,
    before_first: usize,
    before: Vec<u8>,
    before_again: bool,
    /// What can't be converted is a character that Unicode lacks, whatever the error says.
    lacks: bool,
    spilt_units: Vec<u16>,
    pub wrong_bytes: usize,
}

/// Those that Unicode lets a program leave out if it can't show them.
#[rustfmt::skip]
fn is_invisible(c: u32) -> bool {
    matches!(c,
        0xad | 0x34f | 0x61c | 0x115f | 0x1160 | 0x17b4 | 0x17b5 | 0x3164 | 0xfeff | 0xffa0
        | 0x180b..=0x180f | 0x200b..=0x200f | 0x202a..=0x202e | 0x2060..=0x206f | 0xfe00..=0xfe0f
        | 0xfff0..=0xfff8 | 0x1bca0..=0x1bca3 | 0x1d173..=0x1d17a | 0xe0000..=0xe0fff)
}

impl Converter {
    fn write(&mut self, run: &mut Encoding, bytes: &[u8]) -> Result<(), Fault> {
        let fits = bytes.len().min(run.room - run.to.len());
        run.to.extend(&bytes[..fits]);
        if fits == bytes.len() {
            return Ok(());
        }
        self.spilt_bytes.extend(&bytes[fits..]);
        Err(NoRoom)
    }

    fn put(&mut self, run: &mut Decoding, units: &[u16]) -> Result<(), Fault> {
        let fits = units.len().min(run.room - run.to.len());
        run.to.extend(&units[..fits]);
        if fits == units.len() {
            return Ok(());
        }
        self.spilt_units.extend(&units[fits..]);
        Err(NoRoom)
    }

    fn put_character(&mut self, run: &mut Decoding, c: u32) -> Result<(), Fault> {
        if c <= 0xffff {
            return self.put(run, &[c as u16]);
        }
        self.put(run, &pair_of(c))
    }

    /// The next character of UTF-16. None: the input is used up; the first half of a pair then waits.
    fn character(&mut self, run: &mut Encoding) -> Result<Option<u32>, Fault> {
        if self.pending == 0 {
            let Some(unit) = run.next()? else { return Ok(None) };
            if unit & 0xf800 != 0xd800 {
                return Ok(Some(unit as u32));
            }
            self.pending = unit as u32;
            if unit >= 0xdc00 {
                return Err(Illegal);
            }
        } else if run.is_full() {
            return if run.is_done() { Ok(None) } else { Err(NoRoom) };
        }
        match run.rest().first().copied() {
            None => Ok(None),
            Some(low @ 0xdc00..=0xdfff) => {
                run.at += 1;
                let c = 0x10000 + ((self.pending - 0xd800) << 10) + (low as u32 - 0xdc00);
                self.pending = 0;
                Ok(Some(c))
            }
            Some(_) => Err(Illegal),
        }
    }

    /// UTF-16 to bytes, at most so many. `ends`: there is no more input after this.
    pub fn encode(&mut self, library: &Library, from: &[u16], room: usize, ends: bool) -> Outcome<u8> {
        let mut run = Run { from: from.to_vec(), at: 0, ends, to: vec![], room };
        let spilt = std::mem::take(&mut self.spilt_bytes);
        let mut fault = self.write(&mut run, &spilt).err();
        if fault.is_none() && (ends || !from.is_empty() || self.joined_again) {
            fault = self.encodes(library, &mut run).err();
        }
        Outcome { took: run.at, made: run.to, fault }
    }

    fn encodes(&mut self, library: &Library, run: &mut Encoding) -> Result<(), Fault> {
        // What the run had before the units that are converted again.
        let mut real: Option<(Vec<u16>, usize, bool)> = None;
        loop {
            if self.joined_again {
                self.joined_again = false;
                let again = std::mem::take(&mut self.joined);
                real = Some((std::mem::replace(&mut run.from, again), run.at, run.ends));
                (run.at, run.ends) = (0, false);
            }
            let made = self.encode_by_kind(library, run);
            let was_last = made.is_ok() && run.ends && run.is_done() && self.pending == 0;
            if self.joined_again && real.is_none() && made.is_ok() {
                continue;
            }
            let fault = match made {
                Err(fault) => fault,
                Ok(()) if !run.is_done() => continue,
                Ok(()) if real.is_some() => {
                    (run.from, run.at, run.ends) = real.take().expect("just seen");
                    continue;
                }
                Ok(()) if run.ends && self.pending != 0 => Truncated,
                Ok(()) if run.ends && !was_last => continue,
                Ok(()) => {
                    if run.ends {
                        self.reset_encoding();
                    }
                    return Ok(());
                }
            };
            if let Err(fault) = self.about_character(run, fault) {
                if let Some((from, at, ends)) = real {
                    let rest = run.rest().to_vec();
                    if !rest.is_empty() {
                        (self.joined, self.joined_again) = (rest, true);
                    }
                    (run.from, run.at, run.ends) = (from, at, ends);
                }
                return Err(fault);
            }
        }
    }

    fn about_character(&mut self, run: &mut Encoding, fault: Fault) -> Result<(), Fault> {
        if !matches!(fault, Unassigned | Illegal | Truncated) {
            return Err(fault);
        }
        self.wrong_units = if self.pending > 0xffff { 2 } else { 1 };
        let c = std::mem::take(&mut self.pending);
        let about = &self.encodes_instead;
        match if fault == Unassigned { about.unmappable } else { about.malformed } {
            // Nobody would see it, so ICU doesn't tell of it either.
            About::Report if fault == Unassigned && is_invisible(c) => Ok(()),
            About::Report => Err(fault),
            About::Ignore => Ok(()),
            About::Replace => {
                let with: Vec<_> = about.with.iter().map(|b| *b as u8).collect();
                if run.to.len() + with.len() > run.room {
                    // It takes the place of what was there.
                    self.spilt_bytes.clear();
                }
                self.write(run, &with)
            }
        }
    }

    /// Bytes to UTF-16.
    pub fn decode(&mut self, library: &Library, from: &[u8], room: usize, ends: bool) -> Outcome<u16> {
        let mut run = Run { from: from.to_vec(), at: 0, ends, to: vec![], room };
        let spilt = std::mem::take(&mut self.spilt_units);
        let mut fault = self.put(&mut run, &spilt).err();
        if fault.is_none() && (ends || !from.is_empty() || self.before_again) {
            fault = self.decodes(library, &mut run).err();
        }
        Outcome { took: run.at, made: run.to, fault }
    }

    fn decodes(&mut self, library: &Library, run: &mut Decoding) -> Result<(), Fault> {
        let mut real: Option<(Vec<u8>, usize, bool)> = None;
        loop {
            if self.before_again {
                self.before_again = false;
                let again = std::mem::take(&mut self.before);
                real = Some((std::mem::replace(&mut run.from, again), run.at, run.ends));
                (run.at, run.ends) = (0, false);
            }
            let made = self.decode_by_kind(library, run);
            let was_last = made.is_ok() && run.ends && run.is_done() && self.begun.is_empty();
            if self.before_again && real.is_none() && made.is_ok() {
                continue;
            }
            let fault = match made {
                Err(fault) => fault,
                Ok(()) if !run.is_done() => continue,
                Ok(()) if real.is_some() => {
                    (run.from, run.at, run.ends) = real.take().expect("just seen");
                    continue;
                }
                Ok(()) if run.ends && !self.begun.is_empty() => Truncated,
                Ok(()) if run.ends && !was_last => continue,
                Ok(()) => {
                    if run.ends {
                        self.reset_decoding();
                    }
                    return Ok(());
                }
            };
            if let Err(fault) = self.about_bytes(run, fault) {
                if let Some((from, at, ends)) = real {
                    let rest = run.rest().to_vec();
                    if !rest.is_empty() {
                        (self.before, self.before_again) = (rest, true);
                    }
                    (run.from, run.at, run.ends) = (from, at, ends);
                }
                return Err(fault);
            }
        }
    }

    fn about_bytes(&mut self, run: &mut Decoding, fault: Fault) -> Result<(), Fault> {
        if matches!(fault, NoRoom | Internal) {
            return Err(fault);
        }
        self.wrong_bytes = std::mem::take(&mut self.begun).len();
        let lacks = std::mem::take(&mut self.lacks) || fault == Unassigned;
        let about = &self.decodes_instead;
        match if lacks { about.unmappable } else { about.malformed } {
            About::Report => Err(fault),
            About::Ignore => Ok(()),
            About::Replace => {
                let with = about.with.clone();
                if run.to.len() + with.len() > run.room {
                    self.spilt_units.clear();
                }
                self.put(run, &with)
            }
        }
    }

    /// What a table says about the bytes in `begun`.
    fn take_simple(&mut self, made: Simple, run: &mut Decoding) -> Result<(), Fault> {
        match made {
            Simple::Is(c) => {
                self.begun.clear();
                // Only the low half of what doesn't fit.
                self.put(run, &[c as u16])
            }
            Simple::Unassigned => Err(Unassigned),
            Simple::Illegal => Err(Illegal),
        }
    }

    /// The same for a character as a number, or what ICU has for none.
    fn take_number(&mut self, c: u32, run: &mut Decoding) -> Result<(), Fault> {
        self.take_simple(
            match c {
                0xffff => Simple::Illegal,
                0xfffe => Simple::Unassigned,
                _ => Simple::Is(c),
            },
            run,
        )
    }

    pub fn reset_encoding(&mut self) {
        (self.encode_state, self.pending, self.joined_first, self.joined_again) = (0, 0, None, false);
        (self.joined, self.spilt_bytes) = (vec![], vec![]);
        self.encode_own = self.kind.own(self.version);
        // Some begin with a mark of their order.
        self.encode_state = match self.kind {
            Kind::Utf16(Order::Marked) | Kind::Utf32(Order::Marked) => 1,
            Kind::Utf16(_) if self.version == 1 => 1,
            _ => 0,
        };
        if self.kind == Kind::Korean {
            self.spilt_bytes = self.header();
        }
    }

    pub fn reset_decoding(&mut self) {
        (self.decode_state, self.mode, self.before_again) = (0, 0, false);
        (self.begun, self.before, self.spilt_units) = (vec![], vec![], vec![]);
        self.decode_own = self.kind.own(self.version);
        if let (Kind::Utf16(order @ (Order::High | Order::Low)), 0) = (self.kind, self.version) {
            self.mode = unicode::knows(order);
        }
    }

    fn encode_by_kind(&mut self, library: &Library, run: &mut Encoding) -> Result<(), Fault> {
        match self.kind {
            Kind::Table => self.encode_by(&*library.table(&self.table).ok_or(Internal)?, run),
            Kind::To(last) => self.encode_to(last as u32, run),
            Kind::Utf8 => self.encode_utf8(false, run),
            Kind::Utf8InHalves => self.encode_utf8(true, run),
            Kind::Utf16(order) => self.encode_utf16(order, run),
            Kind::Utf32(order) => self.encode_utf32(order, run),
            Kind::Utf7 => self.encode_seven(false, run),
            Kind::Imap => self.encode_seven(true, run),
            Kind::Bocu => self.encode_bocu(run),
            Kind::Scsu => self.encode_scsu(run),
            Kind::Hz => self.encode_hz(&*library.named_table(hz::TABLE).ok_or(Internal)?, run),
            Kind::Japanese => self.encode_japanese(library, run),
            Kind::Korean => self.encode_korean(library, run),
            Kind::Compound => self.encode_compound(library, run),
            Kind::Iscii => self.encode_iscii(run),
            Kind::Lmbcs => self.encode_lmbcs(library, run),
        }
    }

    fn decode_by_kind(&mut self, library: &Library, run: &mut Decoding) -> Result<(), Fault> {
        match self.kind {
            Kind::Table => self.decode_by(&*library.table(&self.table).ok_or(Internal)?, run),
            Kind::To(last) => self.decode_to(last, run),
            Kind::Utf8 => self.decode_utf8(false, run),
            Kind::Utf8InHalves => self.decode_utf8(true, run),
            Kind::Utf16(order) => self.decode_utf16(order, run),
            Kind::Utf32(order) => self.decode_utf32(order, run),
            Kind::Utf7 => self.decode_seven(false, run),
            Kind::Imap => self.decode_seven(true, run),
            Kind::Bocu => self.decode_bocu(run),
            Kind::Scsu => self.decode_scsu(run),
            Kind::Hz => self.decode_hz(&*library.named_table(hz::TABLE).ok_or(Internal)?, run),
            Kind::Japanese => self.decode_japanese(library, run),
            Kind::Korean => self.decode_korean(library, run),
            Kind::Compound => self.decode_compound(library, run),
            Kind::Iscii => self.decode_iscii(run),
            Kind::Lmbcs => self.decode_lmbcs(library, run),
        }
    }

    /// The characters that survive the way there and back.
    pub fn characters(&self, library: &Library) -> Characters {
        let mut all = Characters::default();
        match self.kind {
            _ if self.is_of_18030 => all.add_all_but_halves(),
            Kind::Table => {
                if let Some(table) = library.table(&self.table) {
                    table.characters(&mut all, table.own_filter());
                }
            }
            Kind::To(last) => all.add_range(0, last as u32),
            Kind::Utf8 | Kind::Utf16(_) | Kind::Utf32(_) => all.add_all_but_halves(),
            Kind::Utf8InHalves | Kind::Utf7 | Kind::Imap | Kind::Bocu | Kind::Scsu | Kind::Lmbcs => {
                all.add_range(0, 0x10ffff);
            }
            Kind::Japanese => self.characters_of_japanese(library, &mut all),
            Kind::Korean => self.characters_of_korean(library, &mut all),
            Kind::Compound => compound::characters(library, &mut all),
            Kind::Iscii => iscii::characters(&mut all),
            Kind::Hz => {
                all.add_range(0, 0x7f);
                if let Some(table) = library.named_table(hz::TABLE) {
                    table.characters(&mut all, Filter::Hz);
                }
            }
        }
        all
    }
}

fn pair_of(c: u32) -> [u16; 2] {
    [(0xd7c0 + (c >> 10)) as u16, (0xdc00 + (c & 0x3ff)) as u16]
}

/// A set of characters, and of sequences of them that are converted as one.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Characters {
    each: Vec<u64>,
    joined: BTreeSet<Vec<u16>>,
}

impl Default for Characters {
    fn default() -> Self {
        Self { each: vec![0; 0x110000 / 64], joined: BTreeSet::new() }
    }
}

impl Characters {
    fn add(&mut self, c: u32) {
        self.each[c as usize / 64] |= 1 << (c % 64);
    }

    fn add_range(&mut self, from: u32, to: u32) {
        (from..=to).for_each(|c| self.add(c));
    }

    fn add_all_but_halves(&mut self) {
        self.add_range(0, 0xd7ff);
        self.add_range(0xe000, 0x10ffff);
    }

    /// Without what starts and ends a shift, and those of the second half that are controls.
    fn remove_controls(&mut self) {
        for c in [0x0e, 0x0f, 0x1b].into_iter().chain(0x80..0xa0) {
            self.each[c / 64] &= !(1 << (c % 64));
        }
    }

    /// The single characters.
    pub fn list(&self) -> Vec<u32> {
        (0..0x110000).filter(|c| self.each[*c as usize / 64] >> (c % 64) & 1 != 0).collect()
    }

    /// The single ones as bits, and how many sequences of several there are.
    pub fn raw(&self) -> (&[u64], usize) {
        (&self.each, self.joined.len())
    }

    pub fn has_all_of(&self, other: &Self) -> bool {
        self.each.iter().zip(&other.each).all(|(a, b)| b & !a == 0) && other.joined.is_subset(&self.joined)
    }
}

/// The parts of ICU's data file that converters need: names and tables.
#[derive(Debug)]
pub struct Library {
    names: names::Names,
    /// The tables as they are in the file, by name.
    files: BTreeMap<String, Vec<u8>>,
    read: Mutex<BTreeMap<String, Option<Arc<Table>>>>,
    all: OnceLock<Vec<String>>,
}

/// It is all of one file, and what was read of it makes no difference.
impl PartialEq for Library {
    fn eq(&self, other: &Self) -> bool {
        self.files == other.files
    }
}

impl Eq for Library {}

impl Library {
    pub fn read(data: &[u8]) -> Option<Arc<Self>> {
        let mut files = BTreeMap::new();
        for (name, part) in crate::icu::parts(data)? {
            if let Some(name) = name.strip_suffix(".cnv") {
                files.insert(name.into(), part.to_vec());
            } else if name == "cnvalias.icu" {
                files.insert("".into(), part.to_vec());
            }
        }
        let names = names::Names::read(&files.remove("")?)?;
        Some(Arc::new(Self { names, files, read: Mutex::default(), all: OnceLock::new() }))
    }

    /// `name` may have `,swaplfnl` behind it, which exchanges EBCDIC's two ends of a line.
    fn table(&self, name: &str) -> Option<Arc<Table>> {
        if let Some(there) = self.read.lock().expect("nothing panics with it").get(name) {
            return there.clone();
        }
        let made = match name.strip_suffix(names::SWAP) {
            Some(plain) => self.table(plain).and_then(|t| t.with_ends_of_lines_exchanged()),
            None => self.files.get(name).and_then(|f| Table::read(name, f, |base| self.table(base))),
        };
        let made = made.map(Arc::new);
        self.read.lock().expect("as above").insert(name.into(), made.clone());
        made
    }

    /// By any of its names.
    fn named_table(&self, name: &str) -> Option<Arc<Table>> {
        self.table(&self.names.resolve(name).0)
    }

    /// Opens one by any of its names, which may have options after commas.
    pub fn open(&self, name: &str) -> Option<Converter> {
        let (name, options) = self.names.resolve(name);
        let mut c = Converter {
            kind: Kind::Table,
            table: String::new(),
            version: options.version,
            is_of_18030: false,
            widest: 1,
            narrowest: 1,
            substitute: vec![],
            compound: 0,
            encodes_instead: Instead::default(),
            pending: 0,
            encode_state: 0,
            encode_own: Own::Nothing,
            joined_first: None,
            joined: vec![],
            joined_again: false,
            spilt_bytes: vec![],
            wrong_units: 0,
            decodes_instead: Instead::default(),
            decode_state: 0,
            decode_own: Own::Nothing,
            mode: 0,
            begun: vec![],
            before_first: 0,
            before: vec![],
            before_again: false,
            lacks: false,
            spilt_units: vec![],
            wrong_bytes: 0,
        };
        if let Some(kind) = Kind::of(&name, &options.locale).ok()? {
            let (versions, narrowest, widest, substitute) = kind.about();
            if c.version > versions {
                return None;
            }
            (c.kind, c.narrowest, c.widest, c.substitute) = (kind, narrowest, widest, substitute.to_vec());
            if kind == Kind::Utf16(Order::Marked) && c.version == 2 {
                c.substitute.reverse();
            }
            match kind {
                Kind::Korean => c.substitute = iso2022::substitute_of_korean(self, c.version)?,
                Kind::Japanese if !iso2022::can_open_japanese(self, c.version) => return None,
                Kind::Compound if !compound::can_open(self) => return None,
                Kind::Lmbcs if !lmbcs::can_open(self) => return None,
                _ => {}
            }
            c.reset_encoding();
            c.reset_decoding();
            return Some(c);
        }
        let swapped = format!("{name}{}", names::SWAP);
        let table = if options.swaps { self.table(&swapped).map(|t| (swapped, t)) } else { None };
        let (name, table) = match table {
            Some(both) => both,
            None => (name.clone(), self.table(&name)?),
        };
        c.is_of_18030 = name.contains("gb18030") || name.contains("GB18030");
        (c.widest, c.narrowest, c.substitute, c.table) =
            (table.widest, table.narrowest, table.substitute.clone(), name);
        Some(c)
    }

    /// ICU's own name for any of a converter's names.
    pub fn name_of(&self, name: &str) -> Option<&str> {
        self.names.converter(name).map(|n| self.names.names[n].as_str())
    }

    /// The names that a standard ("IANA", "MIME", ...) has for it.
    pub fn standard_names(&self, name: &str, standard: &str) -> Vec<&str> {
        self.names.of_standard(name, standard)
    }

    /// All its names.
    pub fn aliases(&self, name: &str) -> Vec<&str> {
        self.names.all_of(name)
    }

    /// ICU's own names of all that can be opened.
    pub fn all(&self) -> &[String] {
        self.all.get_or_init(|| {
            let has = |name: &String| match self.files.contains_key(name) {
                true => true,
                // One without a table.
                false => self.open(name).is_some(),
            };
            self.names.names.iter().filter(|n| has(n)).cloned().collect()
        })
    }
}
