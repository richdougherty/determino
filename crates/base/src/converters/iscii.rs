//! ISCII: nine scripts of India by the same bytes, with a mark where the script changes. In Unicode each has a block of
//! 0x80 characters, with the same letters at the same places.

use super::Fault::*;
use super::{Characters, Converter, Decoding, Encoding, Fault, Own};
use serde::{Deserialize, Serialize};

/// The next byte says the script.
const SCRIPT: u8 = 0xef;
/// The next byte is of a second table.
const EXTENDED: u8 = 0xf0;
/// Stands for a letter that isn't shown.
const INVISIBLE: u8 = 0xd9;
const NUKTA: u8 = 0xe9;
const VIRAMA: u8 = 0xe8;
const DANDA: u8 = 0xea;
const SIGN_E: u8 = 0xe0;

const BLOCKS: u32 = 0x900;
const NO_JOIN: u32 = 0x200c;
const JOIN: u32 = 0x200d;
const ONE_DANDA: u32 = 0x964;
const TWO_DANDAS: u32 = 0x965;

// Scripts by their blocks.
const GURMUKHI: usize = 2;
const TELUGU: usize = 6;
/// The letter that Telugu has though its table says otherwise.
const RRA: u32 = 0x31;

// Gurmukhi's own.
const BINDI: u32 = 0xa02;
const TIPPI: u32 = 0xa70;
const ADDAK: u32 = 0xa71;
const ITS_VIRAMA: u32 = 0xa4d;
const ITS_RRA: u32 = 0xa5c;
const ITS_HA: u32 = 0xa39;

/// The last byte of each script's mark, and the places in its block that have a letter here.
const SCRIPTS: [(u8, &[(u32, u32)]); 9] = [
    (0x42, &[(0x01, 0x39), (0x3c, 0x4d), (0x50, 0x54), (0x58, 0x70)]),
    (
        0x43,
        &[
            (0x01, 0x03),
            (0x05, 0x0c),
            (0x0f, 0x10),
            (0x13, 0x28),
            (0x2a, 0x30),
            (0x32, 0x32),
            (0x36, 0x39),
            (0x3c, 0x3c),
            (0x3e, 0x44),
            (0x47, 0x48),
            (0x4b, 0x4d),
            (0x57, 0x57),
            (0x5c, 0x5d),
            (0x5f, 0x63),
            (0x66, 0x6f),
        ],
    ),
    (
        0x4b,
        &[
            (0x01, 0x03),
            (0x05, 0x0a),
            (0x0f, 0x10),
            (0x13, 0x28),
            (0x2a, 0x30),
            (0x32, 0x33),
            (0x35, 0x36),
            (0x38, 0x39),
            (0x3c, 0x3c),
            (0x3e, 0x42),
            (0x47, 0x48),
            (0x4b, 0x4d),
            (0x59, 0x5c),
            (0x5e, 0x5e),
            (0x66, 0x70),
        ],
    ),
    (
        0x4a,
        &[
            (0x01, 0x03),
            (0x05, 0x0b),
            (0x0d, 0x0d),
            (0x0f, 0x11),
            (0x13, 0x28),
            (0x2a, 0x30),
            (0x32, 0x33),
            (0x35, 0x39),
            (0x3e, 0x45),
            (0x47, 0x49),
            (0x4b, 0x4d),
            (0x50, 0x50),
            (0x60, 0x60),
            (0x66, 0x6f),
        ],
    ),
    (
        0x47,
        &[
            (0x01, 0x03),
            (0x05, 0x0c),
            (0x0f, 0x10),
            (0x13, 0x28),
            (0x2a, 0x30),
            (0x32, 0x33),
            (0x35, 0x39),
            (0x3c, 0x3c),
            (0x3e, 0x43),
            (0x47, 0x48),
            (0x4b, 0x4d),
            (0x56, 0x57),
            (0x5d, 0x5d),
            (0x5f, 0x61),
            (0x66, 0x6f),
        ],
    ),
    (
        0x44,
        &[
            (0x02, 0x03),
            (0x05, 0x0a),
            (0x0e, 0x10),
            (0x12, 0x15),
            (0x19, 0x1a),
            (0x1c, 0x1c),
            (0x1e, 0x1f),
            (0x23, 0x24),
            (0x28, 0x2a),
            (0x2e, 0x35),
            (0x37, 0x39),
            (0x3e, 0x42),
            (0x46, 0x48),
            (0x4a, 0x4d),
            (0x66, 0x6f),
        ],
    ),
    (0x45, OF_TELUGU),
    // Both have the same.
    (0x48, OF_TELUGU),
    (
        0x49,
        &[
            (0x02, 0x03),
            (0x05, 0x0c),
            (0x0e, 0x10),
            (0x12, 0x28),
            (0x2a, 0x39),
            (0x3e, 0x43),
            (0x46, 0x48),
            (0x4a, 0x4d),
            (0x57, 0x57),
            (0x60, 0x61),
            (0x66, 0x6f),
        ],
    ),
];

const OF_TELUGU: &[(u32, u32)] = &[
    (0x02, 0x03),
    (0x05, 0x0c),
    (0x0e, 0x10),
    (0x12, 0x28),
    (0x2a, 0x30),
    (0x32, 0x33),
    (0x35, 0x39),
    (0x3e, 0x44),
    (0x46, 0x48),
    (0x4a, 0x4d),
    (0x55, 0x56),
    (0x60, 0x61),
    (0x66, 0x6f),
];

/// The place in a block for each byte from 0xa1 on: a first byte, and the places from there.
const PLACES: [(u8, u32, u32); 17] = [
    (0xa1, 0x01, 0x03),
    (0xa4, 0x05, 0x0b),
    (0xab, 0x0e, 0x10),
    (0xae, 0x0d, 0x0d),
    (0xaf, 0x12, 0x14),
    (0xb2, 0x11, 0x11),
    (0xb3, 0x15, 0x2f),
    (0xce, 0x5f, 0x5f),
    (0xcf, 0x30, 0x39),
    (0xda, 0x3e, 0x43),
    (0xe0, 0x46, 0x48),
    (0xe3, 0x45, 0x45),
    (0xe4, 0x4a, 0x4c),
    (0xe7, 0x49, 0x49),
    (0xe8, 0x4d, 0x4d),
    (0xe9, 0x3c, 0x3c),
    (0xf1, 0x66, 0x6f),
];

/// Places that two bytes stand for: a letter with a nukta, and others.
const OF_TWO: [(u32, [u8; 2]); 16] = [
    (0x04, [0xa4, SIGN_E]),
    (0x0c, [0xa6, NUKTA]),
    (0x3d, [DANDA, NUKTA]),
    (0x44, [0xdf, NUKTA]),
    (0x50, [0xa1, NUKTA]),
    (0x58, [0xb3, NUKTA]),
    (0x59, [0xb4, NUKTA]),
    (0x5a, [0xb5, NUKTA]),
    (0x5b, [0xba, NUKTA]),
    (0x5c, [0xbf, NUKTA]),
    (0x5d, [0xc0, NUKTA]),
    (0x5e, [0xc9, NUKTA]),
    (0x60, [0xaa, NUKTA]),
    (0x61, [0xa7, NUKTA]),
    (0x62, [0xdb, NUKTA]),
    (0x63, [0xdc, NUKTA]),
];
/// Those of the second table.
const OF_EXTENDED: [(u32, [u8; 2]); 2] = [(0x52, [EXTENDED, 0xb8]), (0x70, [EXTENDED, 0xbf])];

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Half {
    script: usize,
    /// Encoding: a mark is due though the script is the one of the version.
    says_none_yet: bool,
    after_line: bool,
    /// What came before, where the next may depend on it: a byte or character, 0 for none when encoding.
    context: Option<u32>,
    /// Decoding: a character that the next may still change, and in Gurmukhi the one before it.
    held: Option<u32>,
    before_held: Option<u32>,
    script_ends: bool,
}

impl Half {
    pub(super) fn new(version: u32) -> Self {
        Self {
            script: version as usize,
            says_none_yet: true,
            after_line: false,
            context: None,
            held: None,
            before_held: None,
            script_ends: false,
        }
    }

    fn mark(&self) -> [u8; 2] {
        [SCRIPT, SCRIPTS[self.script].0]
    }

    fn has(&self, place: u32) -> bool {
        SCRIPTS[self.script].1.iter().any(|r| (r.0..=r.1).contains(&place))
    }

    fn is_gurmukhi(&self) -> bool {
        self.script == GURMUKHI
    }

    /// The character that a byte stands for by itself, as if it were of the first script.
    fn character(&self, byte: u8) -> Option<u32> {
        if byte <= 0xa0 {
            return Some(byte as u32);
        }
        let place = match byte {
            DANDA => ONE_DANDA - BLOCKS,
            _ => {
                let (first, from, to) = PLACES.iter().rev().find(|p| p.0 <= byte)?;
                Some(from + (byte - first) as u32).filter(|p| p <= to)?
            }
        };
        (self.has(place) || self.script == TELUGU && place == RRA).then_some(BLOCKS + place)
    }

    /// In the block of the script.
    fn moved(&self, c: u32) -> u16 {
        match c {
            0..=0xa0 | NO_JOIN | JOIN | ONE_DANDA | TWO_DANDAS => c as u16,
            _ => c as u16 + 0x80 * self.script as u16,
        }
    }
}

fn bytes_of(place: u32) -> Option<Vec<u8>> {
    if let Some((_, bytes)) = OF_TWO.iter().chain(&OF_EXTENDED).find(|t| t.0 == place) {
        return Some(bytes.to_vec());
    }
    match place {
        0x64 => return Some(vec![DANDA]),
        0x65 => return Some(vec![DANDA, DANDA]),
        _ => {}
    }
    PLACES.iter().find(|p| (p.1..=p.2).contains(&place)).map(|p| vec![p.0 + (place - p.1) as u8])
}

/// May it be doubled in Gurmukhi?
fn is_consonant(c: u32) -> bool {
    matches!(c, 0xa15..=0xa28 | 0xa2a..=0xa30 | 0xa35 | 0xa36 | 0xa38 | 0xa39)
}

/// Is a nasal after it a tippi?
fn takes_tippi(c: u32) -> bool {
    is_consonant(c) || matches!(c, 0xa05 | 0xa07 | 0xa3f | 0xa41 | 0xa42)
}

impl Converter {
    pub(super) fn encode_iscii(&mut self, run: &mut Encoding) -> Result<(), Fault> {
        let Own::Iscii(mut half) = std::mem::take(&mut self.encode_own) else { return Err(Internal) };
        let made = self.encode_scripts(&mut half, run);
        self.encode_own = Own::Iscii(half);
        made
    }

    fn encode_scripts(&mut self, half: &mut Half, run: &mut Encoding) -> Result<(), Fault> {
        if self.pending != 0 {
            return self.halves_lack(run);
        }
        while let Some(unit) = run.rest().first().copied() {
            if std::mem::take(&mut half.after_line) {
                self.write(run, &half.mark())?;
            }
            run.at += 1;
            let mut c = unit as u32;
            if c <= 0xa0 {
                half.after_line = c == 0x0a;
                self.write(run, &[c as u8])?;
                continue;
            }
            let before = half.context;
            let mut made = Ok(());
            let bytes = match c {
                NO_JOIN if half.context.take().is_none() => continue,
                NO_JOIN => Some(vec![VIRAMA]),
                JOIN => Some(vec![if half.context.take().is_some() { NUKTA } else { INVISIBLE }]),
                0x900..=0xd7f => {
                    let mut changes = false;
                    if c != ONE_DANDA && c != TWO_DANDAS {
                        let script = ((c - BLOCKS) / 0x80) as usize;
                        changes = script != half.script || half.says_none_yet;
                        (half.script, half.says_none_yet) = (script, false);
                        if half.is_gurmukhi() {
                            match c {
                                TIPPI => c = BINDI,
                                ADDAK => half.context = Some(c),
                                _ => {}
                            }
                        }
                        c -= 0x80 * script as u32;
                    }
                    let place = c - BLOCKS;
                    let has = half.has(place) || half.script == TELUGU && place == RRA;
                    if changes {
                        made = self.write(run, &half.mark());
                    }
                    if made.is_ok() {
                        if half.is_gurmukhi() && c + 0x100 == ADDAK {
                            continue;
                        }
                        half.context = None;
                    }
                    bytes_of(place).filter(|_| has)
                }
                _ => {
                    half.context = None;
                    None
                }
            };
            let Some(mut bytes) = bytes else {
                self.pending = c;
                return match c {
                    0xd800..=0xdbff => self.halves_lack(run),
                    0xdc00..=0xdfff => Err(Illegal),
                    _ => Err(Unassigned),
                };
            };
            if half.is_gurmukhi() && before == Some(ADDAK) && is_consonant(c + 0x100) {
                half.context = None;
                bytes = vec![bytes[0], VIRAMA, bytes[0]];
            } else if bytes == [VIRAMA] {
                half.context = Some(VIRAMA as u32);
            }
            self.write(run, &bytes)?;
            made?;
        }
        Ok(())
    }

    pub(super) fn decode_iscii(&mut self, run: &mut Decoding) -> Result<(), Fault> {
        let Own::Iscii(mut half) = std::mem::take(&mut self.decode_own) else { return Err(Internal) };
        let made = self.decode_scripts(&mut half, run);
        self.decode_own = Own::Iscii(half);
        made
    }

    /// Writes what was held back before what was held back.
    fn let_go(&mut self, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        half.before_held.take().map_or(Ok(()), |c| self.put(run, &[c as u16]))
    }

    fn decode_scripts(&mut self, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        while let Some(b) = run.next()? {
            self.decode_one(half, b, run)?;
        }
        if !run.ends {
            return Ok(());
        }
        self.begun.clear();
        if let Some(mark) = half.context.filter(|c| [SCRIPT, EXTENDED, INVISIBLE].contains(&(*c as u8)) && *c <= 0xff) {
            self.begun.push(mark as u8);
            half.context = None;
        }
        half.held.take().map_or(Ok(()), |c| self.put(run, &[half.moved(c)]))
    }

    fn decode_one(&mut self, half: &mut Half, b: u8, run: &mut Decoding) -> Result<(), Fault> {
        // What has no room doesn't stop it: the rest of what this byte makes goes aside too.
        let mut made = Ok(());
        let context = half.context.map(|c| c as u8);
        match context {
            Some(SCRIPT) => {
                half.context = None;
                match b {
                    0x42..=0x4b => {
                        // Assamese is Bengali's.
                        let b = if b == 0x46 { 0x43 } else { b };
                        half.script = SCRIPTS.iter().position(|s| s.0 == b).expect("all have one");
                    }
                    0x40 => half.script = self.version as usize,
                    // How it is shown.
                    0x21..=0x3f => {}
                    _ => {
                        self.begun = vec![b];
                        return Err(Illegal);
                    }
                }
                return Ok(());
            }
            Some(EXTENDED) => {
                if let Some((place, _)) = OF_EXTENDED.iter().find(|(p, bytes)| bytes[1] == b && half.has(*p)) {
                    half.context = None;
                    made = self.let_go(half, run);
                    return self.put(run, &[half.moved(BLOCKS + place)]).and(made);
                }
                self.begun = vec![b];
                if (0xa1..=0xee).contains(&b) {
                    return Err(Unassigned);
                }
                half.context = None;
                return Err(Illegal);
            }
            Some(INVISIBLE) => {
                made = self.let_go(half, run);
                made = self.put(run, &[if b == VIRAMA { 0x20 } else { JOIN as u16 }]).and(made);
                half.context = None;
            }
            _ => {}
        }
        let context = half.context.map(|c| c as u8);
        let joined = |list: &[(u32, [u8; 2])]| {
            let place = list.iter().find(|(_, bytes)| bytes[1] == b && Some(bytes[0]) == context);
            place.map(|p| p.0).filter(|p| half.has(*p)).map(|p| BLOCKS + p)
        };
        let c = match b {
            INVISIBLE | EXTENDED | SCRIPT => {
                half.context = Some(b as u32);
                if let Some(c) = half.held.take() {
                    made = self.let_go(half, run).and(made);
                    made = self.put(run, &[half.moved(c)]).and(made);
                }
                return made;
            }
            DANDA if context == Some(DANDA) => {
                (half.context, half.held) = (None, None);
                Some(TWO_DANDAS)
            }
            VIRAMA if context == Some(VIRAMA) => {
                half.context = None;
                Some(NO_JOIN)
            }
            NUKTA if context == Some(VIRAMA) => {
                half.context = None;
                Some(JOIN)
            }
            NUKTA if half.is_gurmukhi() && context == Some(0xc0) => {
                // It has no such letter of its own.
                made = self.let_go(half, run).and(made);
                (half.context, half.held) = (None, None);
                return self.put(run, &[ITS_RRA as u16, ITS_VIRAMA as u16, ITS_HA as u16]).and(made);
            }
            NUKTA | SIGN_E if joined(&OF_TWO).is_some() => {
                let c = joined(&OF_TWO);
                (half.context, half.held) = (None, None);
                if let (NUKTA, true, Some(c)) = (b, half.is_gurmukhi(), c) {
                    made = self.let_go(half, run).and(made);
                    return self.put(run, &[half.moved(c)]).and(made);
                }
                c
            }
            _ => {
                half.script_ends |= b == b'\n' || b == b'\r';
                half.context = Some(b as u32);
                half.character(b)
            }
        };
        let (mut c, its) = (c, |c: u32| c + 0x100);
        if let Some(held) = half.held.take() {
            let before = half.before_held.filter(|b| is_consonant(*b));
            if half.is_gurmukhi() && before.is_some() && its(held) == ITS_VIRAMA && c.map(its) == before {
                made = self.put(run, &[ADDAK as u16]).and(made);
                return self.let_go(half, run).and(made);
            }
            made = self.let_go(half, run).and(made);
            if half.is_gurmukhi() && c.map(its) == Some(ITS_VIRAMA) && is_consonant(its(held)) {
                half.before_held = Some(its(held));
            } else {
                if half.is_gurmukhi() && c.map(its) == Some(BINDI) && takes_tippi(its(held)) {
                    c = Some(TIPPI - 0x100);
                }
                made = self.put(run, &[half.moved(held)]).and(made);
            }
        }
        if c.is_none() {
            self.begun = vec![b];
            return Err(Unassigned);
        }
        half.held = c;
        if std::mem::take(&mut half.script_ends) {
            half.script = self.version as usize;
        }
        made
    }
}

pub(super) fn characters(all: &mut Characters) {
    all.add_range(0, 0xa0);
    for (n, (_, places)) in SCRIPTS.iter().enumerate() {
        let block = BLOCKS + 0x80 * n as u32;
        for (from, to) in *places {
            all.add_range(block + from, block + to);
        }
        if n == TELUGU {
            all.add(block + RRA);
        }
    }
    for c in [ONE_DANDA, TWO_DANDAS, NO_JOIN, JOIN] {
        all.add(c);
    }
}
