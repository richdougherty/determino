//! SCSU: text of one alphabet in single bytes, which stand for characters in one of eight windows that the text itself
//! moves about; and UTF-16 where that isn't shorter.

use super::Fault::*;
use super::{Converter, Decoding, Encoding, Fault, Own};
use serde::{Deserialize, Serialize};

/// Commands among single bytes. Those with a window's number end at 7 more.
const QUOTE: u8 = 0x01;
const DEFINE_FAR: u8 = 0x0b;
const QUOTE_UNIT: u8 = 0x0e;
const TO_UNITS: u8 = 0x0f;
const CHANGE: u8 = 0x10;
const DEFINE: u8 = 0x18;
/// And among units.
const TO_BYTES: u8 = 0xe0;
const DEFINE_TO_BYTES: u8 = 0xe8;
const QUOTE_IN_UNITS: u8 = 0xf0;
const DEFINE_FAR_TO_BYTES: u8 = 0xf1;
const RESERVED: u8 = 0xf2;

/// The windows that don't move, and where the others are at first.
const FIXED: [u32; 8] = [0, 0x80, 0x100, 0x300, 0x2000, 0x2080, 0x2100, 0x3000];
const AT_FIRST: [u32; 8] = [0x80, 0xc0, 0x400, 0x600, 0x900, 0x3040, 0x30a0, 0xff00];
/// Places for windows that have numbers of their own, from 0xf9.
const SPECIAL: [u32; 7] = [0xc0, 0x250, 0x370, 0x530, 0x3040, 0x30a0, 0xff60];
/// Numbers from here mean places past the Han and Hangul characters.
const GAP: u8 = 0x68;
const PAST_GAP: u32 = 0xac00;

#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
enum Step {
    #[default]
    Command,
    /// The two bytes of a unit, one character by another window, and the numbers of a new window.
    High,
    Low,
    Quoted,
    FarHigh,
    FarLow,
    Place,
}

/// What one direction remembers.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Half {
    in_units: bool,
    window: usize,
    windows: [u32; 8],
    /// Encoding: the windows in the order in which they were used, as a ring, and where in it the oldest is.
    used: [usize; 8],
    oldest: usize,
    /// Decoding: what the next byte is.
    step: Step,
    quotes: usize,
    first: u8,
}

impl Default for Half {
    fn default() -> Self {
        Self {
            in_units: false,
            window: 0,
            windows: AT_FIRST,
            used: [7, 0, 3, 2, 4, 5, 6, 1],
            oldest: 0,
            step: Step::Command,
            quotes: 0,
            first: 0,
        }
    }
}

fn find(windows: &[u32], c: u32) -> Option<usize> {
    windows.iter().position(|w| c.wrapping_sub(*w) <= 0x7f)
}

/// A control character that stands for itself.
fn is_kept(c: u32) -> bool {
    matches!(c, 0 | 9 | 10 | 13)
}

/// Characters of two bytes that no window is for, so that units are as short.
fn is_wide(c: u32) -> bool {
    (0x3400..0xd800).contains(&c)
}

/// Where a window for a character begins, and the number for that.
fn place_for(c: u32) -> Option<(u32, u32)> {
    if let Some(n) = find(&SPECIAL, c) {
        return Some((SPECIAL[n], 0xf9 + n as u32));
    }
    let place = c & !0x7f;
    match c {
        0x80..=0x33ff | 0x1_0000..=0x1_3fff | 0x1_d000..=0x1_ffff => Some((place, c >> 7)),
        0xfeff => None,
        0xe000..=0xffef => Some((place, (c - PAST_GAP) >> 7)),
        _ => None,
    }
}

impl Half {
    fn use_window(&mut self, window: usize) {
        let before = |n: usize| (n + 7) % 8;
        let mut at = before(self.oldest);
        while self.used[at] != window {
            at = before(at);
        }
        loop {
            let next = (at + 1) % 8;
            if next == self.oldest {
                break;
            }
            self.used[at] = self.used[next];
            at = next;
        }
        self.used[at] = window;
        self.window = window;
    }

    fn define(&mut self, place: u32) -> u8 {
        let window = self.used[self.oldest];
        self.oldest = (self.oldest + 1) % 8;
        self.use_window(window);
        self.windows[window] = place;
        window as u8
    }

    fn here(&self, c: u32) -> Option<u8> {
        let distance = c.wrapping_sub(self.windows[self.window]);
        (distance <= 0x7f).then_some(distance as u8 | 0x80)
    }

    fn in_window(&mut self, window: usize, c: u32) -> u8 {
        self.use_window(window);
        self.here(c).expect("the window was found for it")
    }

    /// Defines a window past 0xffff: two bytes after the command.
    fn far(&mut self, command: u8, (place, number): (u32, u32), c: u32) -> Vec<u8> {
        let (window, number) = (self.define(place), number - 0x200);
        vec![command, window << 5 | (number >> 8) as u8, number as u8, self.here(c).expect("as above")]
    }

    fn near(&mut self, command: u8, (place, number): (u32, u32), c: u32) -> Vec<u8> {
        vec![command + self.define(place), number as u8, self.here(c).expect("as above")]
    }
}

fn units_of(c: u32) -> Vec<u8> {
    let units = if c > 0xffff { super::pair_of(c).to_vec() } else { vec![c as u16] };
    units.iter().flat_map(|u| u.to_be_bytes()).collect()
}

impl Converter {
    pub(super) fn encode_scsu(&mut self, run: &mut Encoding) -> Result<(), Fault> {
        let Own::Scsu(mut half) = std::mem::take(&mut self.encode_own) else { return Err(Internal) };
        let made = self.encode_in_windows(&mut half, run);
        self.encode_own = Own::Scsu(half);
        made
    }

    fn encode_in_windows(&mut self, half: &mut Half, run: &mut Encoding) -> Result<(), Fault> {
        while let Some(c) = self.character(run)? {
            let next = run.rest().first().map(|u| *u as u32);
            let bytes = if half.in_units { half.among_units(c, next) } else { half.among_bytes(c, next) };
            self.write(run, &bytes)?;
        }
        Ok(())
    }

    pub(super) fn decode_scsu(&mut self, run: &mut Decoding) -> Result<(), Fault> {
        let Own::Scsu(mut half) = std::mem::take(&mut self.decode_own) else { return Err(Internal) };
        let made = self.decode_in_windows(&mut half, run);
        if made.is_err_and(|f| f != NoRoom) {
            half.step = Step::Command;
        } else if half.step == Step::Command {
            self.begun.clear();
        }
        self.decode_own = Own::Scsu(half);
        made
    }

    fn decode_in_windows(&mut self, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        while let Some(b) = run.next()? {
            let step = std::mem::take(&mut half.step);
            match step {
                Step::Command => {
                    self.begun = vec![b];
                    half.step = match b {
                        _ if half.in_units => match b {
                            TO_BYTES..DEFINE_TO_BYTES => {
                                (half.window, half.in_units) = ((b - TO_BYTES) as usize, false);
                                Step::Command
                            }
                            DEFINE_TO_BYTES..QUOTE_IN_UNITS => {
                                (half.window, half.in_units) = ((b - DEFINE_TO_BYTES) as usize, false);
                                Step::Place
                            }
                            QUOTE_IN_UNITS => Step::High,
                            DEFINE_FAR_TO_BYTES => {
                                half.in_units = false;
                                Step::FarHigh
                            }
                            RESERVED => return Err(Illegal),
                            _ => {
                                half.first = b;
                                Step::Low
                            }
                        },
                        0x20..=0x7f | 0 | 9 | 10 | 13 => {
                            self.put(run, &[b as u16])?;
                            Step::Command
                        }
                        0x80.. => {
                            self.put_character(run, half.windows[half.window] + (b & 0x7f) as u32)?;
                            Step::Command
                        }
                        QUOTE..=8 => {
                            half.quotes = (b - QUOTE) as usize;
                            Step::Quoted
                        }
                        DEFINE_FAR => Step::FarHigh,
                        QUOTE_UNIT => Step::High,
                        TO_UNITS => {
                            half.in_units = true;
                            Step::Command
                        }
                        CHANGE..DEFINE => {
                            half.window = (b - CHANGE) as usize;
                            Step::Command
                        }
                        DEFINE..0x20 => {
                            half.window = (b - DEFINE) as usize;
                            Step::Place
                        }
                        _ => return Err(Illegal),
                    };
                }
                Step::High => {
                    (half.first, half.step) = (b, Step::Low);
                    self.begun.push(b);
                }
                Step::Low => self.put(run, &[u16::from_be_bytes([half.first, b])])?,
                Step::Quoted if b < 0x80 => self.put(run, &[FIXED[half.quotes] as u16 + b as u16])?,
                Step::Quoted => {
                    let made = self.put_character(run, half.windows[half.quotes] + (b & 0x7f) as u32);
                    if made.is_err() {
                        // Then ICU takes the next byte for a quoted one too.
                        half.step = Step::Quoted;
                    }
                    made?;
                }
                Step::FarHigh => {
                    (half.window, half.first, half.step) = ((b >> 5) as usize, b & 0x1f, Step::FarLow);
                    self.begun.push(b);
                }
                Step::FarLow => {
                    half.windows[half.window] = 0x10000 + ((half.first as u32) << 15 | (b as u32) << 7);
                }
                Step::Place => {
                    half.windows[half.window] = match b {
                        1..GAP => (b as u32) << 7,
                        GAP..0xa8 => ((b as u32) << 7) + PAST_GAP,
                        0xf9.. => SPECIAL[(b - 0xf9) as usize],
                        // No place has this number. ICU takes the next byte for it.
                        _ => {
                            self.begun.truncate(1);
                            self.begun.push(b);
                            half.step = Step::Place;
                            return Ok(());
                        }
                    };
                }
            }
        }
        Ok(())
    }
}

impl Half {
    fn among_bytes(&mut self, c: u32, next: Option<u32>) -> Vec<u8> {
        if is_kept(c) || (0x20..=0x7f).contains(&c) {
            return vec![c as u8];
        }
        if c < 0x20 {
            return vec![QUOTE, c as u8];
        }
        if let Some(b) = self.here(c) {
            return vec![b];
        }
        if c <= 0xffff {
            if c < 0xa0 {
                return vec![QUOTE + 1, c as u8 & 0x7f];
            }
            if c == 0xfeff || c >= 0xfff0 {
                return vec![QUOTE_UNIT, (c >> 8) as u8, c as u8];
            }
        }
        if let Some(window) = find(&self.windows, c) {
            // One alone is quoted, so that the window stays.
            let at = self.windows[window];
            let stays = |n: u32| (at..=at + 0x7f).contains(&n) || (0x20..=0x7f).contains(&n) || is_kept(n);
            if c > 0xffff || next.is_none_or(stays) {
                return vec![CHANGE + window as u8, self.in_window(window, c)];
            }
            return vec![QUOTE + window as u8, (c - at) as u8 | 0x80];
        }
        if let (Some(window), 0..=0xffff) = (find(&FIXED, c), c) {
            return vec![QUOTE + window as u8, (c - FIXED[window]) as u8];
        }
        match place_for(c) {
            Some(place) if c > 0xffff => self.far(DEFINE_FAR, place, c),
            Some(place) => self.near(DEFINE, place, c),
            None if c > 0xffff || is_wide(c) && next.is_none_or(is_wide) => {
                self.in_units = true;
                [vec![TO_UNITS], units_of(c)].concat()
            }
            None => vec![QUOTE_UNIT, (c >> 8) as u8, c as u8],
        }
    }

    fn among_units(&mut self, c: u32, next: Option<u32>) -> Vec<u8> {
        if is_wide(c) {
            return units_of(c);
        }
        if (0xe000..0xf300).contains(&c) {
            return [vec![QUOTE_IN_UNITS], units_of(c)].concat();
        }
        if next.is_some_and(is_wide) {
            return units_of(c);
        }
        let back = |half: &mut Self| half.in_units = false;
        if c <= 0xffff && u8::try_from(c).is_ok_and(|b| b.is_ascii_alphanumeric()) {
            back(self);
            return vec![TO_BYTES + self.window as u8, c as u8];
        }
        if let Some(window) = find(&self.windows, c) {
            back(self);
            return vec![TO_BYTES + window as u8, self.in_window(window, c)];
        }
        match place_for(c) {
            // Past 0xffff only if there are more of them.
            Some(place) if c > 0xffff && next == Some(super::pair_of(c)[0] as u32) => {
                back(self);
                self.far(DEFINE_FAR_TO_BYTES, place, c)
            }
            Some(place) if c <= 0xffff => {
                back(self);
                self.near(DEFINE_TO_BYTES, place, c)
            }
            _ => units_of(c),
        }
    }
}
