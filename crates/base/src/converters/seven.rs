//! UTF-7, and its variant for the names of mailboxes in IMAP: what isn't plain stands there in Base64.

use super::Fault::*;
use super::{Converter, Decoding, Encoding, Fault};

const DIGITS: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

/// What both differ in.
#[derive(Clone, Copy)]
struct Form {
    is_imap: bool,
    /// UTF-7 writes fewer characters plainly.
    is_strict: bool,
}

/// Where a text is in Base64: how many digits since the start of a unit, and the bits that were left over. None: in
/// plain text. Before the first digit the count is -1 when reading.
#[derive(Clone, Copy)]
struct Place {
    inside: bool,
    count: i32,
    bits: u32,
}

impl Place {
    fn of(state: u32) -> Self {
        Self { inside: state >> 24 != 0, count: (state >> 16 & 0xff) as i32 - 1, bits: state & 0xffff }
    }

    fn state(self) -> u32 {
        (self.inside as u32) << 24 | ((self.count + 1) as u32) << 16 | self.bits
    }
}

impl Form {
    fn escape(self) -> u8 {
        if self.is_imap {
            b'&'
        } else {
            b'+'
        }
    }

    fn may_read(self, b: u8) -> bool {
        match b {
            b' '..=b'~' if self.is_imap => true,
            b'\t' | b'\n' | b'\r' | b' '..=b'}' => !self.is_imap && b != b'\\',
            _ => false,
        }
    }

    fn is_plain(self, c: u16) -> bool {
        let Ok(b) = u8::try_from(c) else { return false };
        b != self.escape()
            && self.may_read(b)
            && (!self.is_strict || b.is_ascii_alphanumeric() || b"\t\n\r '(),-./:?".contains(&b))
    }

    fn digit(self, n: u32) -> u8 {
        if n == 63 && self.is_imap {
            b','
        } else {
            DIGITS[n as usize]
        }
    }

    fn value(self, b: u8) -> Option<u32> {
        match b {
            b',' if self.is_imap => Some(63),
            b'/' if self.is_imap => None,
            _ => DIGITS.iter().position(|d| *d == b).map(|n| n as u32),
        }
    }
}

impl Converter {
    fn form(&self, is_imap: bool) -> Form {
        Form { is_imap, is_strict: !is_imap && self.version == 1 }
    }

    pub(super) fn encode_seven(&mut self, is_imap: bool, run: &mut Encoding) -> Result<(), Fault> {
        let form = self.form(is_imap);
        let mut place = Place::of(self.encode_state);
        let mut made = self.encode_plain_and_digits(form, &mut place, run);
        if run.ends && run.is_done() {
            if place.inside {
                let mut end = vec![b'-'];
                if place.count != 0 {
                    end.insert(0, form.digit(place.bits));
                }
                made = made.and(self.write(run, &end));
            }
            place = Place::of(0);
        }
        self.encode_state = place.state();
        made
    }

    fn encode_plain_and_digits(&mut self, form: Form, place: &mut Place, run: &mut Encoding) -> Result<(), Fault> {
        while let Some(c) = run.next()? {
            if !place.inside {
                if form.is_plain(c) {
                    self.write(run, &[c as u8])?;
                } else if c == form.escape() as u16 {
                    self.write(run, &[c as u8, b'-'])?;
                } else {
                    run.at -= 1;
                    *place = Place { inside: true, count: 0, bits: 0 };
                    self.write(run, &[form.escape()])?;
                }
                continue;
            }
            if form.is_plain(c) || form.is_imap && c == form.escape() as u16 {
                run.at -= 1;
                place.inside = false;
                let mut end = vec![];
                if place.count != 0 {
                    end.push(form.digit(place.bits));
                }
                if form.is_imap || c == b'-' as u16 || form.value(c as u8).is_some() {
                    end.push(b'-');
                }
                self.write(run, &end)?;
                continue;
            }
            let c = c as u32;
            let (digits, bits) = match place.count {
                0 => (vec![c >> 10, c >> 4], (c & 15) << 2),
                1 => (vec![place.bits | c >> 14, c >> 8, c >> 2], (c & 3) << 4),
                _ => (vec![place.bits | c >> 12, c >> 6, c], 0),
            };
            (place.count, place.bits) = ((place.count + 1) % 3, bits);
            let digits: Vec<_> = digits.into_iter().map(|d| form.digit(d & 0x3f)).collect();
            self.write(run, &digits)?;
        }
        Ok(())
    }

    pub(super) fn decode_seven(&mut self, is_imap: bool, run: &mut Decoding) -> Result<(), Fault> {
        let form = self.form(is_imap);
        let mut place = Place::of(self.decode_state);
        let mut made = self.decode_plain_and_digits(form, &mut place, run);
        if made.is_ok() && run.ends && run.is_done() {
            if !is_imap && place.bits == 0 {
                self.begun.clear();
            } else if is_imap && place.inside && self.begun.is_empty() {
                // Here the text has to end in plain text.
                if place.count == -1 {
                    self.begun = vec![form.escape()];
                }
                place.inside = false;
                made = Err(Truncated);
            }
        }
        self.decode_state = place.state();
        made
    }

    fn decode_plain_and_digits(&mut self, form: Form, place: &mut Place, run: &mut Decoding) -> Result<(), Fault> {
        if !place.inside {
            self.begun.clear();
        }
        while let Some(b) = run.next()? {
            if !place.inside {
                if !form.may_read(b) {
                    self.begun = vec![b];
                    return Err(Illegal);
                }
                if b == form.escape() {
                    *place = Place { inside: true, count: -1, bits: 0 };
                } else {
                    self.put(run, &[b as u16])?;
                }
                continue;
            }
            self.begun.push(b);
            if let Some(value) = form.value(b) {
                let unit = match place.count {
                    -1 | 0 => {
                        (place.count, place.bits) = (1, value);
                        continue;
                    }
                    2 => place.bits << 4 | value >> 2,
                    5 => place.bits << 2 | value >> 4,
                    7 => place.bits << 6 | value,
                    _ => {
                        (place.count, place.bits) = (place.count + 1, (place.bits << 6 | value) & 0xffff);
                        continue;
                    }
                } as u16;
                if form.is_imap && u8::try_from(unit).is_ok_and(|b| form.may_read(b)) {
                    place.inside = false;
                    return Err(Illegal);
                }
                self.begun = vec![b];
                (place.count, place.bits) = match place.count {
                    2 => (3, value & 3),
                    5 => (6, value & 15),
                    _ => {
                        self.begun.clear();
                        (0, 0)
                    }
                };
                self.put(run, &[unit])?;
                continue;
            }
            place.inside = false;
            if b == b'-' {
                if place.count == -1 {
                    self.put(run, &[form.escape() as u16])?;
                } else if place.bits != 0 || form.is_imap && !matches!(place.count, 0 | 3 | 6) {
                    return Err(Illegal);
                }
                self.begun.clear();
                continue;
            }
            if form.is_imap {
                if place.count == -1 && b <= b'~' {
                    self.begun = vec![form.escape(), b];
                }
                return Err(Illegal);
            }
            // UTF-7 may go on with plain text without a mark.
            if place.count == -1 || place.bits != 0 {
                run.at -= 1;
                self.begun.pop();
                if place.count == -1 {
                    self.begun = vec![form.escape()];
                }
                return Err(Illegal);
            }
            if !form.may_read(b) {
                return Err(Illegal);
            }
            run.at -= 1;
            self.begun.clear();
        }
        Ok(())
    }
}
