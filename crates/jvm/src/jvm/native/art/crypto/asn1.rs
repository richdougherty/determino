//! What Conscrypt reads and writes of ASN.1 itself, in Java by way of BoringSSL's `CBS` and `CBB`: the parameters of keys and
//! of ciphers.

use super::{Objects, Thing};
use crate::jvm::Trouble;
use determino_base::crypto::der::{self, item, number, open, Reader, BITS, BYTES, NAME, NULL, SEQUENCE};
use serde::{Deserialize, Serialize};

/// Named as in `NativeCrypto`.
#[allow(non_camel_case_types)]
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Asn1 {
    asn1_read_init,
    asn1_read_sequence,
    asn1_read_next_tag_is,
    asn1_read_tagged,
    asn1_read_octetstring,
    asn1_read_uint64,
    asn1_read_null,
    asn1_read_oid,
    asn1_read_oid_raw,
    asn1_read_bitstring_payload,
    asn1_read_is_empty,
    asn1_read_free,
    asn1_write_init,
    asn1_write_sequence,
    asn1_write_tag,
    asn1_write_octetstring,
    asn1_write_bitstring,
    asn1_write_uint64,
    asn1_write_null,
    asn1_write_oid,
    asn1_write_oid_raw,
    asn1_write_flush,
    asn1_write_finish,
    asn1_write_cleanup,
    asn1_write_free,
}

/// What is being written: the whole, or an element in another, which takes it once it goes on or is flushed.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Writer {
    /// For an element.
    tag: Option<u8>,
    bytes: Vec<u8>,
    /// The element in it that is being written.
    within: Option<i64>,
    /// No more goes into it: the whole was given back, or the element is in the other.
    is_done: bool,
}

/// The algorithms that parameters name. BoringSSL knows many names more: for those it stops.
const KNOWN: [&str; 25] = [
    "2.5.4.3",
    "1.2.840.113549.1.1.1",
    "1.2.840.113549.1.1.4",
    "1.2.840.113549.1.1.5",
    "1.2.840.113549.1.1.7",
    "1.2.840.113549.1.1.8",
    "1.2.840.113549.1.1.9",
    "1.2.840.113549.1.1.10",
    "1.2.840.113549.1.1.11",
    "1.2.840.113549.1.1.12",
    "1.2.840.113549.1.1.13",
    "1.2.840.113549.1.1.14",
    "1.2.840.113549.2.5",
    "1.3.14.3.2.26",
    "2.16.840.1.101.3.4.2.1",
    "2.16.840.1.101.3.4.2.2",
    "2.16.840.1.101.3.4.2.3",
    "2.16.840.1.101.3.4.2.4",
    "1.2.840.10045.2.1",
    "1.2.840.10045.3.1.7",
    "1.3.132.0.33",
    "1.3.132.0.34",
    "1.3.132.0.35",
    "1.3.101.110",
    "1.3.101.112",
];

fn known(name: &str) -> Result<(), Trouble> {
    match KNOWN.contains(&name) {
        true => Ok(()),
        false => Err(crate::guest::Stop(format!("whether BoringSSL on Android knows {name} isn't modelled")).into()),
    }
}

fn io(text: &str) -> Trouble {
    Trouble::Throw("java/io/IOException", Some(text.into()))
}

/// A name's numbers, if they are right: the second below 40 under 0 and 1.
pub(super) fn numbers_of(text: &str) -> Option<Vec<u8>> {
    let all: Option<Vec<u64>> = text
        .split('.')
        .map(|n| {
            (!n.is_empty() && n.bytes().all(|b| b.is_ascii_digit()) && (n == "0" || !n.starts_with('0')))
                .then(|| n.parse().ok())?
        })
        .collect();
    let all = all?;
    let (first, rest) = all.split_first()?;
    let (second, rest) = rest.split_first()?;
    if *first > 2 || *first < 2 && *second > 39 {
        return None;
    }
    let mut out = vec![];
    for n in std::iter::once(&first.checked_mul(40)?.checked_add(*second)?).chain(rest) {
        let size = (64 - n.leading_zeros()).div_ceil(7).max(1);
        out.extend((0..size).rev().map(|i| (n >> (7 * i)) as u8 & 0x7f | if i > 0 { 0x80 } else { 0 }));
    }
    Some(out)
}

impl Objects {
    fn read_from<T>(&mut self, n: i64, does: impl FnOnce(&mut Reader) -> Option<T>) -> Result<T, Trouble> {
        let Some(Thing::Reads(bytes)) = self.things.get_mut(&n) else {
            return Err(crate::guest::Stop("what reads ASN.1 after it was freed on Android".into()).into());
        };
        let mut r = Reader(bytes);
        let made = does(&mut r);
        let rest = r.0.to_vec();
        if made.is_some() {
            *bytes = rest;
        }
        made.ok_or_else(|| io("Error reading ASN.1 encoding"))
    }

    fn writer(&mut self, n: i64) -> Result<&mut Writer, Trouble> {
        match self.things.get_mut(&n) {
            Some(Thing::Writes(w)) => Ok(w),
            _ => Err(crate::guest::Stop("what writes ASN.1 after it was freed on Android".into()).into()),
        }
    }

    /// The elements that were being written in it go into it.
    fn flushes(&mut self, n: i64) -> Result<&mut Writer, Trouble> {
        let writer = self.writer(n)?;
        if writer.is_done {
            return Err(io("Error writing ASN.1 encoding"));
        }
        if let Some(within) = writer.within.take() {
            let one = self.flushes(within)?;
            one.is_done = true;
            let made = item(one.tag.expect("an element"), &[&one.bytes]);
            self.writer(n)?.bytes.extend(made);
        }
        self.writer(n)
    }

    fn begins_within(&mut self, n: i64, tag: u8) -> Result<Option<i64>, Trouble> {
        self.flushes(n)?;
        let one = self.adds(Thing::Writes(Writer { tag: Some(tag), ..Writer::default() }));
        self.writer(n)?.within = Some(one);
        Ok(Some(one))
    }
}

/// Tags of context, 0 to 30.
fn tag_of(n: i64) -> Result<u8, Trouble> {
    match n {
        0..=30 => Ok(open(n as u8, true)),
        _ => Err(crate::guest::Stop(format!("the tag {n} in ASN.1 on Android isn't modelled")).into()),
    }
}

impl Asn1 {
    pub(super) fn named(name: &str) -> Option<Asn1> {
        use serde::de::value::{Error, StrDeserializer};
        Asn1::deserialize(StrDeserializer::<Error>::new(name)).ok()
    }

    pub(super) fn goes(self, all: &mut Objects, a: &[i64]) -> Result<Option<i64>, Trouble> {
        use Asn1::*;
        let wrong = |text: &str| io(&format!("Error reading ASN.1 encoding: {text}"));
        let null = || Trouble::Throw("java/lang/NullPointerException", None);
        let reads = |bytes: Reader| Thing::Reads(bytes.0.to_vec());
        match self {
            asn1_read_init => {
                let bytes = all.bytes(a[0]).ok_or_else(|| {
                    // It throws twice, which the real one ends at.
                    Trouble::from(crate::guest::Stop(
                        "Conscrypt reads ASN.1 from null, which ends Android's process".into(),
                    ))
                })?;
                Ok(Some(all.adds(Thing::Reads(bytes))))
            }
            asn1_read_sequence => {
                let one = all.read_from(a[0], |r| r.takes(SEQUENCE).map(reads))?;
                Ok(Some(all.adds(one)))
            }
            asn1_read_next_tag_is => {
                let tag = tag_of(a[1])?;
                all.read_from(a[0], |r| Some(r.0.first() == Some(&tag))).map(|is| Some(is as i64))
            }
            asn1_read_tagged => {
                let one = all.read_from(a[0], |r| r.any().map(|a| reads(a.1)))?;
                Ok(Some(all.adds(one)))
            }
            asn1_read_octetstring => {
                let bytes = all.read_from(a[0], |r| r.takes(BYTES).map(|b| b.0.to_vec()))?;
                Ok(Some(all.adds(Thing::Bytes(bytes))))
            }
            asn1_read_uint64 => all.read_from(a[0], |r| r.small()).map(|n| Some(n as i64)),
            // Also one with something in it.
            asn1_read_null => all.read_from(a[0], |r| r.takes(NULL).map(|_| ())).map(|()| None),
            asn1_read_oid | asn1_read_oid_raw => {
                let bytes = all.read_from(a[0], |r| r.takes(NAME).map(|b| b.0.to_vec()))?;
                let text = der::name_read(&bytes);
                if self == asn1_read_oid {
                    known(text.as_ref().ok_or_else(|| wrong("OID not found"))?)?;
                }
                let text = text.ok_or_else(|| wrong("OID not valid"))?;
                Ok(Some(all.adds(Thing::Bytes(text.into_bytes()))))
            }
            asn1_read_bitstring_payload => {
                let bytes = all.read_from(a[0], |r| r.takes(BITS).map(|b| b.0.to_vec()))?;
                let (unused, bytes) = bytes.split_first().ok_or_else(|| wrong("empty bitstring"))?;
                if *unused != a[1] as u8 {
                    return Err(wrong("unexpected padding byte"));
                }
                Ok(Some(all.adds(Thing::Bytes(bytes.to_vec()))))
            }
            asn1_read_is_empty => all.read_from(a[0], |r| Some(r.is_done())).map(|is| Some(is as i64)),
            asn1_read_free | asn1_write_free => {
                all.things.remove(&a[0]);
                Ok(None)
            }
            asn1_write_init => Ok(Some(all.adds(Thing::Writes(Writer::default())))),
            asn1_write_sequence => all.begins_within(a[0], SEQUENCE),
            asn1_write_tag => {
                let tag = tag_of(a[1])?;
                all.begins_within(a[0], tag)
            }
            asn1_write_octetstring | asn1_write_bitstring => {
                let bytes = all.bytes(a[1]).ok_or_else(null)?;
                let made = match self {
                    asn1_write_octetstring => item(BYTES, &[&bytes]),
                    _ => item(BITS, &[&[0], &bytes]),
                };
                all.flushes(a[0])?.bytes.extend(made);
                Ok(None)
            }
            asn1_write_uint64 => {
                let made = number(&determino_base::crypto::big::trimmed(vec![a[1] as u32, (a[1] as u64 >> 32) as u32]));
                all.flushes(a[0])?.bytes.extend(made);
                Ok(None)
            }
            asn1_write_null => {
                all.flushes(a[0])?.bytes.extend(item(NULL, &[]));
                Ok(None)
            }
            asn1_write_oid | asn1_write_oid_raw => {
                let text = all.bytes(a[1]).ok_or_else(null)?;
                let text = String::from_utf8_lossy(&text);
                if self == asn1_write_oid {
                    known(&text)?;
                }
                let Some(made) = numbers_of(&text) else {
                    // What was begun for it hangs on.
                    all.flushes(a[0])?.within = Some(0);
                    return Err(io("Error writing ASN.1 encoding"));
                };
                all.flushes(a[0])?.bytes.extend(item(NAME, &[&made]));
                Ok(None)
            }
            asn1_write_flush => all.flushes(a[0]).map(|_| None),
            asn1_write_finish => {
                if all.writer(a[0])?.tag.is_some() {
                    return Err(io("Error writing ASN.1 encoding"));
                }
                let whole = all.flushes(a[0])?;
                whole.is_done = true;
                let bytes = std::mem::take(&mut whole.bytes);
                Ok(Some(all.adds(Thing::Bytes(bytes))))
            }
            asn1_write_cleanup => {
                let writer = all.writer(a[0])?;
                writer.is_done |= writer.tag.is_none();
                Ok(None)
            }
        }
    }
}
