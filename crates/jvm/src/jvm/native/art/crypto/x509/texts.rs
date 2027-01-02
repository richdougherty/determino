//! Names, numbers and addresses in certificates as Java gets them.

use crate::jvm::native::art::crypto::errors::{says, ELSE};
use crate::jvm::Trouble;
use determino_base::crypto::der::name_read;
use determino_base::crypto::x509::Value;

/// A name's numbers as the library gives them to Java.
pub(super) fn oid(name: &[u8]) -> Result<String, Trouble> {
    let text = name_read(name).ok_or_else(|| says(ELSE, "Unknown BoringSSL error"))?;
    match text.len() {
        128.. => Err(says(ELSE, "ASN1_OBJECT_to_OID_string buffer too small")),
        _ => Ok(text),
    }
}

/// A whole number as `BigInteger` takes it.
pub(super) fn told(n: &Value) -> Vec<u8> {
    let mut all = [&[0], &n.data[..]].concat();
    if n.is_below_0 {
        let mut carries = true;
        for b in all.iter_mut().rev() {
            (*b, carries) = (!*b).overflowing_add(carries as u8);
        }
    }
    all
}

pub(super) fn flags(bits: &Value) -> Vec<i64> {
    (0..bits.data.len() * 8 - bits.left as usize).map(|i| bits.has_bit(i) as i64).collect()
}

/// What `NewStringUTF` makes of bytes up to the first 0, as UTF-16, each with its first byte first. It looks only at how long each character says it is.
pub(in crate::jvm::native::art::crypto) fn text_of(all: &[u8]) -> Vec<u8> {
    let mut left = all.split(|b| *b == 0).next().expect("the first");
    let mut units: Vec<u16> = vec![];
    while let [first, ..] = left {
        let size = match first {
            0..0x80 => 1,
            _ if first & 0x20 == 0 => 2,
            _ if first & 0x10 == 0 => 3,
            _ => 4,
        };
        let Some((one, rest)) = left.split_at_checked(size) else {
            units.push(b'?' as u16);
            break;
        };
        left = rest;
        let begins = (*first as u32) & [0x7f, 0x1f, 0x0f, 0x0f][size - 1];
        let n = one[1..].iter().fold(begins, |n, b| n << 6 | (*b & 0x3f) as u32);
        match size {
            // Always a pair, whatever the bits say.
            4 => units.extend([0xd800 | (n.wrapping_sub(0x10000) >> 10 & 0x3ff) as u16, 0xdc00 | (n & 0x3ff) as u16]),
            _ => units.push(n as u16),
        }
    }
    units.iter().flat_map(|u| u.to_be_bytes()).collect()
}

/// As C's `inet_ntop` has an address, if it is as long as one.
pub(super) fn address(all: &[u8]) -> Option<String> {
    let dotted = |b: &[u8]| b.iter().map(|b| b.to_string()).collect::<Vec<_>>().join(".");
    if all.len() == 4 {
        return Some(dotted(all));
    }
    if all.len() != 16 {
        return None;
    }
    let words: Vec<u32> = all.chunks(2).map(|c| (c[0] as u32) << 8 | c[1] as u32).collect();
    // The first of the longest runs of nought, if there are two or more.
    let run = |from: usize| words[from..].iter().take_while(|w| **w == 0).count();
    let (size, from) =
        (0..8).map(|i| (run(i), i)).max_by_key(|(n, i)| (*n, 8 - i)).filter(|r| r.0 > 1).unwrap_or((0, 8));
    let hex = |w: &[u32]| w.iter().map(|w| format!("{w:x}")).collect::<Vec<_>>().join(":");
    // With four bytes behind noughts alone, or behind ffff.
    let is_old = from == 0 && (size == 6 || size == 7 && words[7] != 1 || size == 5 && words[5] == 0xffff);
    Some(match is_old {
        true => format!("::{}{}", if size == 5 { "ffff:" } else { "" }, dotted(&all[12..])),
        false if size > 0 => format!("{}::{}", hex(&words[..from]), hex(&words[from + size..])),
        false => hex(&words),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_address_leaves_out_its_first_longest_run_of_nought() {
        let of = |words: [u16; 8]| address(&words.iter().flat_map(|w| w.to_be_bytes()).collect::<Vec<_>>()).unwrap();
        assert_eq!(of([0x2001, 0xdb8, 0, 0, 1, 0, 0, 1]), "2001:db8::1:0:0:1");
        assert_eq!(of([1, 0, 3, 4, 5, 6, 7, 8]), "1:0:3:4:5:6:7:8");
        assert_eq!(of([0; 8]), "::");
        assert_eq!(of([0, 0, 0, 0, 0, 0, 0, 1]), "::1");
        assert_eq!(of([0, 0, 0, 0, 0, 0xffff, 0x102, 0x304]), "::ffff:1.2.3.4");
        assert_eq!(of([0, 0, 0, 0, 0, 0, 0x102, 0x304]), "::1.2.3.4");
        assert_eq!(address(&[1, 2, 3, 4]).unwrap(), "1.2.3.4");
        assert_eq!(address(&[1, 2, 3]), None);
    }

    /// As `NewStringUTF` has it: nobody looks at the bytes behind the first of a character.
    #[test]
    fn a_name_in_latin_1_is_read_as_utf_8_without_a_look() {
        let text = |all: &[u8]| {
            let units: Vec<_> = text_of(all).chunks(2).map(|u| (u[0] as u16) << 8 | u[1] as u16).collect();
            String::from_utf16(&units).ok()
        };
        assert_eq!(text(b"CN=a\xc3\xa9\0b").unwrap(), "CN=a\u{e9}");
        assert_eq!(text(b"caf\xe9").unwrap(), "caf?");
        assert_eq!(text(b"Z\xfcrich").unwrap(), "Z\u{32a63}h");
    }
}
