//! BOCU-1: each character is the distance from one near the character before it, so that text stays in order.

use super::Fault::*;
use super::{Converter, Decoding, Encoding, Fault};

/// How many values the bytes after the first have.
const VALUES: i32 = 243;
const MIDDLE: i32 = 0x90;
/// The first lead bytes for two and more bytes, above and below, and the farthest distance of fewer bytes.
const ABOVE: [(i32, i32); 3] = [(0xd0, 63), (0xfb, 10512), (0xfe, 187_659)];
const BELOW: [(i32, i32); 3] = [(0x50, -64), (0x25, -10513), (0x22, -187_660)];
/// Forgets the character before it.
const RESET: i32 = 0xff;
const START: i32 = 0x40;

/// The values below 20 are those of the control characters that no program gives a meaning to.
fn byte_of(value: i32) -> u8 {
    match value {
        0..=5 => value as u8 + 1,
        6..=15 => value as u8 - 6 + 0x10,
        16..=19 => value as u8 - 16 + 0x1c,
        _ => (value - 20 + 0x21) as u8,
    }
}

fn value_of(byte: u8) -> Option<i32> {
    Some(match byte {
        0x01..=0x06 => byte as i32 - 1,
        0x10..=0x19 => byte as i32 - 0x10 + 6,
        0x1c..=0x1f => byte as i32 - 0x1c + 16,
        0x21..=0xff => byte as i32 - 0x21 + 20,
        _ => return None,
    })
}

/// What the next character's distance is from.
fn near(c: i32) -> i32 {
    match c {
        0x3040..=0x309f => 0x3070,
        0x4e00..=0x9fa5 => 0x4e00 + 10513,
        0xac00..=0xd7a3 => (0xac00 + 0xd7a3) / 2,
        _ => (c & !0x7f) + 0x40,
    }
}

fn is_single(distance: i32) -> bool {
    (-64..=63).contains(&distance)
}

fn bytes_of(distance: i32) -> Vec<u8> {
    if is_single(distance) {
        return vec![(MIDDLE + distance) as u8];
    }
    let (more, (lead, rest)) = if distance > 0 {
        let more = ABOVE.iter().rposition(|(_, reach)| distance > *reach).expect("it isn't single");
        (more, (ABOVE[more].0, distance - ABOVE[more].1 - 1))
    } else {
        let more = BELOW.iter().rposition(|(_, reach)| distance < *reach).expect("it isn't single");
        (more, (BELOW[more].0, distance - BELOW[more].1))
    };
    let mut bytes = vec![];
    let mut rest = rest;
    for _ in 0..=more {
        bytes.insert(0, byte_of(rest.rem_euclid(VALUES)));
        rest = rest.div_euclid(VALUES);
    }
    bytes.insert(0, (lead + rest) as u8);
    bytes
}

/// The distance that the first of several bytes begins, and how many follow.
fn of_lead(lead: i32) -> (i32, i32) {
    let (more, (first, start)) = match lead {
        0xfe.. => (3, (0xfe, ABOVE[2].1 + 1)),
        0xfb.. => (2, (0xfb, ABOVE[1].1 + 1)),
        0xd0.. => (1, (0xd0, ABOVE[0].1 + 1)),
        0x25.. => (1, BELOW[0]),
        0x22.. => (2, BELOW[1]),
        _ => (3, BELOW[2]),
    };
    ((lead - first) * VALUES.pow(more as u32) + start, more)
}

impl Converter {
    pub(super) fn encode_bocu(&mut self, run: &mut Encoding) -> Result<(), Fault> {
        let mut before = if self.encode_state == 0 { START } else { self.encode_state as i32 };
        let made = self.encode_distances(&mut before, run);
        self.encode_state = before as u32;
        made
    }

    fn encode_distances(&mut self, before: &mut i32, run: &mut Encoding) -> Result<(), Fault> {
        let mut waits = std::mem::take(&mut self.pending);
        if run.is_full() {
            // ICU forgets the first half of a pair here.
            waits = 0;
        }
        loop {
            let mut c = match std::mem::take(&mut waits) {
                0 => match run.next()? {
                    Some(c) => c as i32,
                    None => return Ok(()),
                },
                c => c as i32,
            };
            if c <= 0x20 {
                if c != 0x20 {
                    *before = START;
                }
                self.write(run, &[c as u8])?;
                continue;
            }
            if c & 0xfc00 == 0xd800 {
                match run.rest().first().copied() {
                    None => {
                        self.pending = c as u32;
                        return Ok(());
                    }
                    Some(low @ 0xdc00..=0xdfff) => {
                        run.at += 1;
                        c = 0x10000 + ((c - 0xd800) << 10) + (low as i32 - 0xdc00);
                    }
                    Some(_) => {}
                }
            }
            let distance = c - *before;
            *before = near(c);
            self.write(run, &bytes_of(distance))?;
        }
    }

    pub(super) fn decode_bocu(&mut self, run: &mut Decoding) -> Result<(), Fault> {
        let mut before = if self.decode_state == 0 { START } else { self.decode_state as i32 };
        // What has been added up of a distance, and how many bytes it still needs.
        let (mut distance, mut needs) = (self.mode >> 2, self.mode & 3);
        let made = self.decode_distances(&mut before, &mut distance, &mut needs, run);
        if made == Err(Illegal) {
            (self.decode_state, self.mode) = (START as u32, 0);
        } else {
            (self.decode_state, self.mode) = (before as u32, distance << 2 | needs);
        }
        made
    }

    fn decode_distances(
        &mut self,
        before: &mut i32,
        distance: &mut i32,
        needs: &mut i32,
        run: &mut Decoding,
    ) -> Result<(), Fault> {
        let mut goes_on = *needs > 0 && !self.begun.is_empty() && !run.is_full();
        loop {
            if !goes_on {
                // ICU uses both as counters here, and so loses what was begun when there was no room.
                *distance = run.rest().len() as i32;
                *needs = (run.room - run.to.len()).min(run.rest().len()) as i32;
                while *needs > 0 {
                    let b = run.rest()[0] as i32;
                    let c = if b <= 0x20 { b } else { *before + b - MIDDLE };
                    if !(b <= 0x20 || (BELOW[0].0..ABOVE[0].0).contains(&b) && c < 0x3000) {
                        break;
                    }
                    if b != 0x20 {
                        *before = if b < 0x20 { START } else { near(c) };
                    }
                    self.put(run, &[c as u16])?;
                    run.at += 1;
                    *needs -= 1;
                }
            }
            loop {
                let c = if std::mem::take(&mut goes_on) {
                    match self.decode_rest(*before, distance, needs, run)? {
                        Some(c) => c,
                        None => return Ok(()),
                    }
                } else {
                    let Some(b) = run.next()? else { return Ok(()) };
                    let b = b as i32;
                    if b <= 0x20 {
                        if b != 0x20 {
                            *before = START;
                        }
                        self.put(run, &[b as u16])?;
                        continue;
                    }
                    if b == RESET {
                        *before = START;
                        continue;
                    }
                    if (BELOW[0].0..ABOVE[0].0).contains(&b) {
                        let c = *before + b - MIDDLE;
                        if c < 0x3000 {
                            self.put(run, &[c as u16])?;
                            *before = near(c);
                            break;
                        }
                        c
                    } else if (BELOW[1].0..ABOVE[1].0).contains(&b) && !run.is_done() {
                        *distance = of_lead(b).0;
                        let second = run.rest()[0];
                        run.at += 1;
                        let c = value_of(second).map(|v| *before + *distance + v);
                        match c {
                            Some(c @ 0..=0x10ffff) => c,
                            _ => {
                                self.begun = vec![b as u8, second];
                                return Err(Illegal);
                            }
                        }
                    } else {
                        self.begun = vec![b as u8];
                        (*distance, *needs) = of_lead(b);
                        goes_on = true;
                        continue;
                    }
                };
                *before = near(c);
                self.put_character(run, c as u32)?;
            }
        }
    }

    /// The bytes after the first. None: there are no more yet.
    fn decode_rest(
        &mut self,
        before: i32,
        distance: &mut i32,
        needs: &mut i32,
        run: &mut Decoding,
    ) -> Result<Option<i32>, Fault> {
        while let Some(b) = run.rest().first().copied() {
            run.at += 1;
            self.begun.push(b);
            let Some(value) = value_of(b) else { return Err(Illegal) };
            *distance += value * VALUES.pow(*needs as u32 - 1);
            *needs -= 1;
            if *needs == 0 {
                self.begun.clear();
                let c = before + *distance;
                return if (0..=0x10ffff).contains(&c) { Ok(Some(c)) } else { Err(Illegal) };
            }
        }
        Ok(None)
    }
}
