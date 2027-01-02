//! HZ: GB 2312 among ASCII, between `~{` and `~}`.

use super::table::{Simple, Table};
use super::Fault::*;
use super::{Converter, Decoding, Encoding, Fault, Own};
use serde::{Deserialize, Serialize};

/// The table that has its characters, with both bytes 0x80 higher.
pub(super) const TABLE: &str = "GBK";

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(super) struct Half {
    in_pairs: bool,
    /// Encoding: has the text said yet which it is?
    has_said: bool,
    /// Decoding: a `~` or the first of two bytes came just before.
    after_mark: bool,
    first: Option<u8>,
    /// Nothing came since the last change.
    is_empty: bool,
}

/// Is it a character of GB 2312 as the table has it?
pub(super) fn is_pair(bytes: u32) -> bool {
    (0xa1a1..=0xfdfe).contains(&bytes) && (0xa1..=0xfe).contains(&(bytes & 0xff))
}

impl Converter {
    pub(super) fn encode_hz(&mut self, table: &Table, run: &mut Encoding) -> Result<(), Fault> {
        let Own::Hz(mut half) = std::mem::take(&mut self.encode_own) else { return Err(Internal) };
        let made = self.encode_among_marks(table, &mut half, run);
        self.encode_own = Own::Hz(half);
        made
    }

    fn encode_among_marks(&mut self, table: &Table, half: &mut Half, run: &mut Encoding) -> Result<(), Fault> {
        if self.pending != 0 && !run.is_full() {
            let made = self.halves_lack(run);
            if made != Err(Unassigned) {
                // ICU forgets it here.
                self.pending = 0;
            }
            return made;
        }
        while let Some(c) = run.next()? {
            let bytes = match c {
                0x7e => {
                    self.write(run, b"~~")?;
                    continue;
                }
                0..=0x7f => vec![c as u8],
                _ => match table.simple_bytes(c as u32) {
                    Some((2, pair)) if is_pair(pair) => vec![(pair >> 8) as u8 & 0x7f, pair as u8 & 0x7f],
                    _ => {
                        self.pending = c as u32;
                        return match c {
                            0xd800..=0xdbff => self.halves_lack(run),
                            0xdc00..=0xdfff => Err(Illegal),
                            _ => Err(Unassigned),
                        };
                    }
                },
            };
            let in_pairs = bytes.len() == 2;
            let mark = if in_pairs { b"~{" } else { b"~}" };
            let says = !half.has_said || half.in_pairs != in_pairs;
            (half.has_said, half.in_pairs) = (true, in_pairs);
            self.write(run, &if says { [mark.to_vec(), bytes].concat() } else { bytes })?;
        }
        Ok(())
    }

    /// The first half of a pair waits: no character with two halves is there.
    pub(super) fn halves_lack(&mut self, run: &mut Encoding) -> Result<(), Fault> {
        match run.rest().first().copied() {
            None => Ok(()),
            Some(low @ 0xdc00..=0xdfff) => {
                run.at += 1;
                self.pending = 0x10000 + ((self.pending - 0xd800) << 10) + (low as u32 - 0xdc00);
                Err(Unassigned)
            }
            Some(_) => Err(Illegal),
        }
    }

    pub(super) fn decode_hz(&mut self, table: &Table, run: &mut Decoding) -> Result<(), Fault> {
        let Own::Hz(mut half) = std::mem::take(&mut self.decode_own) else { return Err(Internal) };
        let made = self.decode_among_marks(table, &mut half, run);
        self.decode_own = Own::Hz(half);
        made
    }

    fn decode_among_marks(&mut self, table: &Table, half: &mut Half, run: &mut Decoding) -> Result<(), Fault> {
        while let Some(b) = run.next()? {
            if std::mem::take(&mut half.after_mark) {
                let was_empty = b != b'\n' && std::mem::take(&mut half.is_empty);
                match b {
                    b'\n' => {}
                    b'~' => self.put(run, &[b as u16])?,
                    b'{' | b'}' => {
                        half.in_pairs = b == b'{';
                        if was_empty {
                            self.begun = vec![b'~', b];
                            return Err(IllegalEscape);
                        }
                        half.is_empty = true;
                    }
                    _ => {
                        self.begun = vec![b'~', b];
                        if if half.in_pairs { (0x21..=0x7e).contains(&b) } else { b <= 0x7f } {
                            self.begun.pop();
                            run.at -= 1;
                        }
                        return Err(IllegalEscape);
                    }
                }
                continue;
            }
            if half.first.is_none() && b == b'~' {
                half.after_mark = true;
                continue;
            }
            half.is_empty = false;
            if !half.in_pairs {
                if b > 0x7f {
                    self.begun = vec![b];
                    return Err(Illegal);
                }
                self.put(run, &[b as u16])?;
                continue;
            }
            let Some(first) = half.first.take() else {
                half.first = Some(b);
                continue;
            };
            self.begun = vec![first, b];
            let made = match (first, b) {
                (0x21..=0x7d, 0x21..=0x7e) => table.simple_character(&[first | 0x80, b | 0x80]),
                (_, 0x21..=0x7e) => {
                    run.at -= 1;
                    self.begun.pop();
                    Simple::Illegal
                }
                _ => Simple::Illegal,
            };
            self.take_simple(made, run)?;
        }
        Ok(())
    }
}
