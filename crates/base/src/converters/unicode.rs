//! ASCII, Latin-1 and the forms of Unicode whose characters stand for themselves.

use super::Fault::*;
use super::{Converter, Decoding, Encoding, Fault};
use serde::{Deserialize, Serialize};

/// Which byte comes first.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) enum Order {
    High,
    Low,
    /// A mark ahead of the text says it.
    Marked,
}

impl Order {
    fn bytes(self, number: u32, size: usize) -> Vec<u8> {
        match self {
            Order::Low => number.to_le_bytes()[..size].to_vec(),
            Order::High | Order::Marked => number.to_be_bytes()[4 - size..].to_vec(),
        }
    }

    fn number(self, bytes: &[u8]) -> u32 {
        let add = |n, b: &u8| n << 8 | *b as u32;
        if self == Order::Low {
            bytes.iter().rev().fold(0, add)
        } else {
            bytes.iter().fold(0, add)
        }
    }
}

/// The state of a converter that looks for no mark.
pub(super) fn knows(order: Order) -> i32 {
    if order == Order::Low {
        IS_LOW
    } else {
        IS_HIGH
    }
}

const MARK: u32 = 0xfeff;

/// The states of looking for a mark: nothing seen, and the order that was found.
const UNSEEN: i32 = 0;
const SEEN_ONE: i32 = 1;
const IS_HIGH: i32 = 8;
const IS_LOW: i32 = 9;
/// Both marks of UTF-32, one after the other.
const MARKS: [u8; 8] = [0, 0, 0xfe, 0xff, 0xff, 0xfe, 0, 0];

pub(super) fn utf8(c: u32) -> Vec<u8> {
    let low = |shift: u32| (c >> shift & 0x3f) as u8 | 0x80;
    match c {
        0..=0x7f => vec![c as u8],
        0x80..=0x7ff => vec![(c >> 6) as u8 | 0xc0, low(0)],
        0x800..=0xffff => vec![(c >> 12) as u8 | 0xe0, low(6), low(0)],
        _ => vec![(c >> 18) as u8 | 0xf0, low(12), low(6), low(0)],
    }
}

fn is_half(c: u32) -> bool {
    c & 0xffff_f800 == 0xd800
}

impl Converter {
    /// To a charset that is the start of Unicode, to this character.
    pub(super) fn encode_to(&mut self, last: u32, run: &mut Encoding) -> Result<(), Fault> {
        while let Some(c) = self.character(run)? {
            if c > last {
                self.pending = c;
                return Err(Unassigned);
            }
            self.write(run, &[c as u8])?;
        }
        Ok(())
    }

    pub(super) fn decode_to(&mut self, last: u8, run: &mut Decoding) -> Result<(), Fault> {
        while let Some(b) = run.next()? {
            if b > last {
                self.begun = vec![b];
                return Err(Illegal);
            }
            self.put(run, &[b as u16])?;
        }
        Ok(())
    }

    /// `in_halves`: each half of a pair is a character of its own (CESU-8).
    pub(super) fn encode_utf8(&mut self, in_halves: bool, run: &mut Encoding) -> Result<(), Fault> {
        loop {
            // A second half at the end of the input waits too, until there is more: only then it is wrong.
            if !in_halves && !run.is_full() {
                if self.pending == 0 && matches!(run.rest(), [0xdc00..=0xdfff]) {
                    self.pending = run.rest()[0] as u32;
                    run.at += 1;
                }
                if self.pending >= 0xdc00 {
                    return if run.is_done() { Ok(()) } else { Err(Illegal) };
                }
            }
            let Some(c) = (if in_halves { run.next()?.map(|u| u as u32) } else { self.character(run)? }) else {
                return Ok(());
            };
            self.write(run, &utf8(c))?;
        }
    }

    pub(super) fn decode_utf8(&mut self, in_halves: bool, run: &mut Decoding) -> Result<(), Fault> {
        while !run.is_done() {
            if self.begun.is_empty() {
                let Some(first) = run.next()? else { break };
                if first < 0x80 {
                    self.put(run, &[first as u16])?;
                    continue;
                }
                self.begun = vec![first];
                if !matches!(first, 0xc2..=0xf4) {
                    return Err(Illegal);
                }
            } else if run.is_full() {
                return Err(NoRoom);
            }
            let first = self.begun[0];
            let needs = 2 + (first >= 0xe0) as usize + (first >= 0xf0) as usize;
            while self.begun.len() < needs {
                let Some(next) = run.rest().first().copied() else { return Ok(()) };
                let fits = match (first, self.begun.len()) {
                    (0xe0, 1) => next >= 0xa0,
                    (0xed, 1) => next < 0xa0 || in_halves,
                    (0xf0, 1) => next >= 0x90,
                    (0xf4, 1) => next < 0x90,
                    _ => true,
                };
                if next & 0xc0 != 0x80 || !fits {
                    return Err(Illegal);
                }
                self.begun.push(next);
                run.at += 1;
            }
            if in_halves && needs == 4 {
                return Err(Illegal);
            }
            let start = first as u32 & (0x7f >> needs);
            let c = self.begun[1..].iter().fold(start, |c, b| c << 6 | (*b & 0x3f) as u32);
            self.begun.clear();
            self.put_character(run, c)?;
        }
        Ok(())
    }

    /// The order to write in. The machine's own is the low byte first.
    fn order_to_write(&self, order: Order) -> Order {
        match order {
            Order::Marked if self.version < 2 => Order::Low,
            Order::Marked => Order::High,
            order => order,
        }
    }

    fn write_mark(&mut self, order: Order, size: usize, run: &mut Encoding) -> Result<(), Fault> {
        if std::mem::take(&mut self.encode_state) != 0 {
            self.write(run, &order.bytes(MARK, size))
        } else {
            Ok(())
        }
    }

    pub(super) fn encode_utf16(&mut self, order: Order, run: &mut Encoding) -> Result<(), Fault> {
        let order = self.order_to_write(order);
        if run.is_done() {
            return Ok(());
        }
        self.write_mark(order, 2, run)?;
        while let Some(c) = self.character(run)? {
            let units = if c > 0xffff { super::pair_of(c).to_vec() } else { vec![c as u16] };
            let bytes: Vec<_> = units.iter().flat_map(|u| order.bytes(*u as u32, 2)).collect();
            self.write(run, &bytes)?;
        }
        Ok(())
    }

    pub(super) fn decode_utf16(&mut self, order: Order, run: &mut Decoding) -> Result<(), Fault> {
        let start = run.at;
        while !run.is_done() {
            match self.mode {
                UNSEEN => {
                    self.begun = vec![run.rest()[0]];
                    run.at += 1;
                    self.mode = SEEN_ONE;
                }
                SEEN_ONE => {
                    let second = run.rest()[0];
                    let (found, fits) = match (self.begun[0], second) {
                        (0xfe, 0xff) => (Some(IS_HIGH), order != Order::Low),
                        (0xff, 0xfe) => (Some(IS_LOW), order != Order::High),
                        _ => (None, order != Order::Marked || self.version != 1),
                    };
                    self.mode = match (fits, found, order) {
                        // The wrong mark doesn't change the order, nor does none where there has to be one.
                        (true, Some(found), _) => found,
                        (_, _, Order::Low) => IS_LOW,
                        _ => IS_HIGH,
                    };
                    if !fits {
                        self.begun.push(second);
                        run.at += 1;
                        return Err(IllegalEscape);
                    }
                    if found.is_some() {
                        run.at += 1;
                        self.begun.clear();
                    } else if run.at != start {
                        run.at = start;
                        self.begun.clear();
                    }
                }
                IS_LOW => self.decode_units(Order::Low, run)?,
                _ => self.decode_units(Order::High, run)?,
            }
        }
        if self.decode_state != 0 && self.mode >= IS_HIGH {
            self.decode_units(Order::High, run)?;
        }
        Ok(())
    }

    fn decode_units(&mut self, order: Order, run: &mut Decoding) -> Result<(), Fault> {
        // A byte of the last call that was taken too early.
        let aside = std::mem::take(&mut self.decode_state);
        if aside != 0 {
            self.begun = vec![aside as u8];
        }
        let mut was_begun = !self.begun.is_empty();
        while let Some(b) = run.next()? {
            self.begun.push(b);
            if !self.begun.len().is_multiple_of(2) {
                continue;
            }
            let unit = |n: usize| order.number(&self.begun[n..n + 2]) as u16;
            let units = match (self.begun.len(), unit(0)) {
                (2, 0xd800..=0xdbff) => continue,
                (2, 0xdc00..=0xdfff) => return Err(Illegal),
                (2, unit) => vec![unit],
                (4, high) if unit(2) & 0xfc00 == 0xdc00 => vec![high, unit(2)],
                (4, _) => {
                    run.at -= 1;
                    if was_begun {
                        self.decode_state = 0x100 | self.begun[2] as u32;
                    } else {
                        run.at -= 1;
                    }
                    self.begun.truncate(2);
                    return Err(Illegal);
                }
                _ => continue,
            };
            self.begun.clear();
            was_begun = false;
            self.put(run, &units)?;
        }
        Ok(())
    }

    pub(super) fn encode_utf32(&mut self, order: Order, run: &mut Encoding) -> Result<(), Fault> {
        let order = if order == Order::High { order } else { Order::Low };
        if run.is_done() {
            return Ok(());
        }
        let mut made = self.write_mark(order, 4, run);
        let mut waits = std::mem::take(&mut self.pending);
        while waits != 0 || !run.is_done() {
            if waits == 0 && run.is_full() {
                return Err(NoRoom);
            }
            let mut c = match std::mem::take(&mut waits) {
                0 => {
                    run.at += 1;
                    run.from[run.at - 1] as u32
                }
                c => c,
            };
            if is_half(c) {
                match run.rest().first().copied() {
                    Some(low @ 0xdc00..=0xdfff) if c < 0xdc00 => {
                        run.at += 1;
                        c = 0x10000 + ((c - 0xd800) << 10) + (low as u32 - 0xdc00);
                    }
                    rest => {
                        self.pending = c;
                        return if c < 0xdc00 && rest.is_none() && !run.ends { made } else { Err(Illegal) };
                    }
                }
            }
            made = self.write(run, &order.bytes(c, 4));
        }
        made
    }

    pub(super) fn decode_utf32(&mut self, order: Order, run: &mut Decoding) -> Result<(), Fault> {
        if order != Order::Marked {
            return self.decode_fours(order, run);
        }
        let start = run.at;
        while !run.is_done() {
            let next = run.rest()[0];
            match self.mode {
                UNSEEN if next == 0 || next == 0xff => {
                    self.mode = if next == 0 { 1 } else { 5 };
                    run.at += 1;
                }
                UNSEEN => self.mode = IS_HIGH,
                IS_HIGH => self.decode_fours(Order::High, run)?,
                IS_LOW => self.decode_fours(Order::Low, run)?,
                seen if next == MARKS[seen as usize] => {
                    run.at += 1;
                    self.mode = match seen + 1 {
                        4 => IS_HIGH,
                        8 => IS_LOW,
                        seen => seen,
                    };
                }
                seen => {
                    // No mark after all. The bytes of this call are still there, those before are known.
                    let here = run.at - start;
                    run.at = start;
                    self.mode = IS_HIGH;
                    self.decode_start_of_mark(seen, here, run)?;
                }
            }
        }
        if run.ends && !matches!(self.mode, UNSEEN | IS_HIGH | IS_LOW) {
            let seen = std::mem::replace(&mut self.mode, IS_HIGH);
            self.decode_start_of_mark(seen, 0, run)?;
        }
        Ok(())
    }

    /// As many bytes of a mark as were seen, without those that were seen `here`.
    fn decode_start_of_mark(&mut self, seen: i32, here: usize, run: &mut Decoding) -> Result<(), Fault> {
        let (from, count) = ((seen & 4) as usize, (seen & 3) as usize - here);
        let (real, at) = (std::mem::replace(&mut run.from, MARKS[from..from + count].to_vec()), run.at);
        run.at = 0;
        let made = self.decode_fours(Order::High, run);
        (run.from, run.at) = (real, at);
        made
    }

    fn decode_fours(&mut self, order: Order, run: &mut Decoding) -> Result<(), Fault> {
        while !run.is_done() {
            if run.is_full() {
                return Err(NoRoom);
            }
            let count = run.rest().len().min(4 - self.begun.len());
            self.begun.extend(&run.from[run.at..run.at + count]);
            run.at += count;
            if self.begun.len() == 4 {
                let c = order.number(&self.begun);
                if c > 0x10ffff || is_half(c) {
                    return Err(Illegal);
                }
                self.begun.clear();
                self.put_character(run, c)?;
            }
        }
        Ok(())
    }
}
