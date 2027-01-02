//! ASN.1 by its distinguished rules (X.690): what keys, signatures and certificates are written in.

use crate::crypto::big::{bits, from_bytes, to_bytes, Limbs};

pub const NUMBER: u8 = 2;
pub const BITS: u8 = 3;
pub const BYTES: u8 = 4;
pub const NULL: u8 = 5;
pub const NAME: u8 = 6;
pub const SEQUENCE: u8 = 0x30;
pub const SET: u8 = 0x31;

/// What is in front of the parts that a kind leaves open: constructed, or not.
pub const fn open(n: u8, is_made_of_others: bool) -> u8 {
    0x80 | n | if is_made_of_others { 0x20 } else { 0 }
}

/// Reads one after another, and nothing where it isn't as it should.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Reader<'a>(pub &'a [u8]);

impl<'a> Reader<'a> {
    pub fn is_done(self) -> bool {
        self.0.is_empty()
    }

    pub fn is_next(self, tag: u8) -> bool {
        self.0.first() == Some(&tag)
    }

    /// The next, whatever it is: its tag's first byte, what it holds, and all of it.
    pub fn any(&mut self) -> Option<(u8, Reader<'a>, &'a [u8])> {
        let all = self.0;
        let tag = *all.first()?;
        let mut at = 1;
        if tag & 0x1f == 0x1f {
            // Its number follows, seven bits a byte, in as few as it goes.
            let of = all[1..].iter().position(|b| b & 0x80 == 0)? + 1;
            let number = all[1..=of].iter().take(5).fold(0u64, |n, b| n << 7 | (b & 0x7f) as u64);
            if of > 5 || all[1] == 0x80 || !(0x1f..1 << 29).contains(&number) {
                return None;
            }
            at += of;
        } else if tag & 0xdf == 0 {
            return None;
        }
        let first = *all.get(at)?;
        at += 1;
        let (from, size) = if first < 0x80 {
            (at, first as usize)
        } else {
            let count = (first & 0x7f) as usize;
            let bytes = all.get(at..at + count).filter(|b| matches!(count, 1..=4) && b[0] != 0)?;
            let size = bytes.iter().fold(0, |n, b| n << 8 | *b as usize);
            // In as few bytes as it goes.
            (at + count, (size >= 0x80).then_some(size)?)
        };
        let held = all.get(from..from.checked_add(size)?)?;
        self.0 = &all[from + size..];
        Some((tag, Reader(held), &all[..from + size]))
    }

    /// The next, if it has this tag.
    pub fn takes(&mut self, tag: u8) -> Option<Reader<'a>> {
        self.is_next(tag).then(|| self.any())?.map(|(_, held, _)| held)
    }

    /// The bytes of a whole number, in as few as it goes.
    pub fn number_bytes(&mut self) -> Option<&'a [u8]> {
        let n = self.takes(NUMBER)?.0;
        let is_short = match n {
            [] => false,
            [0, next, ..] => next & 0x80 != 0,
            [0xff, next, ..] => next & 0x80 == 0,
            _ => true,
        };
        is_short.then_some(n)
    }

    /// One not below 0.
    pub fn number(&mut self) -> Option<Limbs> {
        self.number_bytes().filter(|n| n[0] & 0x80 == 0).map(from_bytes)
    }

    /// The same, or why not as the library behind Android has it.
    pub fn number_or_why(&mut self) -> Result<Limbs, &'static str> {
        match self.number_bytes() {
            None => Err("BAD_ENCODING"),
            Some(n) if n[0] & 0x80 != 0 => Err("NEGATIVE_NUMBER"),
            Some(n) => Ok(from_bytes(n)),
        }
    }

    pub fn small(&mut self) -> Option<u64> {
        let n = self.number()?;
        (n.len() <= 2).then(|| n.iter().rev().fold(0, |all, n| all << 32 | *n as u64))
    }

    /// Bits that fill their bytes.
    pub fn whole_bits(&mut self) -> Option<Reader<'a>> {
        let held = self.takes(BITS)?.0;
        (held.first() == Some(&0)).then(|| Reader(&held[1..]))
    }
}

pub fn item(tag: u8, parts: &[&[u8]]) -> Vec<u8> {
    let size: usize = parts.iter().map(|p| p.len()).sum();
    let mut all = vec![tag];
    if size < 0x80 {
        all.push(size as u8);
    } else {
        let bytes: Vec<u8> = size.to_be_bytes().into_iter().skip_while(|b| *b == 0).collect();
        all.push(0x80 | bytes.len() as u8);
        all.extend(bytes);
    }
    parts.iter().for_each(|p| all.extend(*p));
    all
}

pub fn number(n: &[u32]) -> Vec<u8> {
    // A bit of its own says that it isn't below 0.
    item(NUMBER, &[&to_bytes(n, bits(n) / 8 + 1).expect("room")])
}

/// A name by its numbers: the first two, and the others.
pub fn name(numbers: &[u32]) -> Vec<u8> {
    let mut all = vec![];
    for n in [numbers[0] * 40 + numbers[1]].iter().chain(&numbers[2..]) {
        let parts = (1..5).rev().filter(|i| n >> (7 * i) != 0).map(|i| (n >> (7 * i)) as u8 | 0x80);
        all.extend(parts);
        all.push(*n as u8 & 0x7f);
    }
    item(NAME, &[&all])
}

/// Its numbers, as it is written with points between them.
pub fn name_read(bytes: &[u8]) -> Option<String> {
    let mut all: Vec<String> = vec![];
    for part in bytes.split_inclusive(|b| b & 0x80 == 0) {
        if part[0] == 0x80 || part[part.len() - 1] & 0x80 != 0 {
            return None;
        }
        // As far as 64 bits go.
        let add = |n: u64, b: &u8| (n >> 57 == 0).then_some(n << 7 | (b & 0x7f) as u64);
        let n = part.iter().try_fold(0u64, add)?;
        if all.is_empty() {
            let first = (n / 40).min(2);
            all.push(first.to_string());
            all.push((n - first * 40).to_string());
        } else {
            all.push(n.to_string());
        }
    }
    (!all.is_empty()).then(|| all.join("."))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_written_is_read() {
        let (large, small) = (vec![1, 0x8000_0000], vec![0x80]);
        let all =
            item(SEQUENCE, &[&number(&large), &number(&small), &number(&[]), &name(&[1, 2, 840, 113549, 1, 1, 1])]);
        let mut outer = Reader(&all);
        let mut r = outer.takes(SEQUENCE).unwrap();
        assert!(outer.is_done());
        assert_eq!((r.number().unwrap(), r.number().unwrap(), r.number().unwrap()), (large, small, vec![]));
        assert_eq!(name_read(r.takes(NAME).unwrap().0).unwrap(), "1.2.840.113549.1.1.1");
        assert_eq!(item(BYTES, &[&[7; 300]])[..5], [4, 0x82, 1, 44, 7]);
        // In more bytes than it takes, and one that ends too soon.
        for wrong in [&[2, 2, 0, 1][..], &[2, 0x81, 1, 5], &[2, 2, 1]] {
            assert_eq!(Reader(wrong).number(), None, "{wrong:?}");
        }
    }
}
