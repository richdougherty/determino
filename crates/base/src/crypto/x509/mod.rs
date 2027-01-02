//! Certificates and revocation lists (X.509), as BoringSSL reads, compares and prints them: what it finds wrong, and in which
//! order, and what it lets pass.

pub mod names;
pub mod pem;
pub mod printed;
pub mod shapes;

use crate::crypto::der::{item, Reader, BITS, BYTES, NAME, NUMBER, SEQUENCE, SET};
use shapes::{Node, Shape};
use std::cmp::Ordering;

/// The part of the library that finds something wrong first, and its reason. Both empty where it doesn't say.
pub type Wrong = (&'static str, &'static str);

pub const UNTOLD: Wrong = ("", "");

const fn asn1(reason: &'static str) -> Wrong {
    ("ASN1", reason)
}

const BAD: Wrong = asn1("DECODE_ERROR");

/// Tags by their numbers.
const UTF8: u8 = 12;
const T61: u8 = 20;
const IA5: u8 = 22;
const UTC_TIME: u8 = 23;
const LONG_TIME: u8 = 24;
const VISIBLE: u8 = 26;
const GENERAL: u8 = 27;
const UNIVERSAL: u8 = 28;
const BMP: u8 = 30;
/// What the library has no kind for.
pub const OTHER: u8 = 0xff;

/// The bits of both kinds of time.
const TIME: u32 = 1 << UTC_TIME | 1 << LONG_TIME;

/// A value as the library keeps it.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Value {
    /// The number of its tag.
    pub kind: u8,
    /// A whole number without its sign, bits without what is in front; all of it where it is made of others.
    pub data: Vec<u8>,
    /// How many of the last byte's bits don't count.
    pub left: u8,
    pub is_below_0: bool,
    /// All of it, as it came.
    pub whole: Vec<u8>,
}

/// The characters of one of these kinds, or none if they aren't such.
fn characters(kind: u8, all: &[u8]) -> Option<Vec<u32>> {
    let is_one = |c: u32| c <= 0x10ffff && c & 0xfffe != 0xfffe && !matches!(c, 0xfdd0..=0xfdef | 0xd800..=0xdfff);
    let made: Vec<u32> = match kind {
        UTF8 => std::str::from_utf8(all).ok()?.chars().map(|c| c as u32).collect(),
        BMP | UNIVERSAL => {
            let size = if kind == BMP { 2 } else { 4 };
            if !all.len().is_multiple_of(size) {
                return None;
            }
            all.chunks(size).map(|c| c.iter().fold(0, |n, b| n << 8 | *b as u32)).collect()
        }
        _ => return Some(all.iter().map(|b| *b as u32).collect()),
    };
    made.iter().all(|c| is_one(*c)).then_some(made)
}

impl Value {
    /// One of this kind under this tag.
    fn read(r: &mut Reader, kind: u8, tag: u8) -> Result<Value, Wrong> {
        let (_, held, whole) = r.is_next(tag).then(|| r.any()).flatten().ok_or(BAD)?;
        let held = held.0;
        let mut made = Value { kind, data: held.to_vec(), left: 0, is_below_0: false, whole: whole.to_vec() };
        match kind {
            2 | 10 => {
                let is_short = match held {
                    [] => false,
                    [0, next, ..] => next & 0x80 != 0,
                    [0xff, next, ..] => next & 0x80 == 0,
                    _ => true,
                };
                if !is_short {
                    return Err(asn1("INVALID_INTEGER"));
                }
                if held[0] & 0x80 != 0 {
                    made.is_below_0 = true;
                    let mut carries = true;
                    for b in made.data.iter_mut().rev() {
                        (*b, carries) = (!*b).overflowing_add(carries as u8);
                    }
                }
                let empty = made.data.iter().take_while(|b| **b == 0).count();
                made.data.drain(..empty);
            }
            3 => {
                let [left, data @ ..] = held else { return Err(asn1("STRING_TOO_SHORT")) };
                if *left > 7 {
                    return Err(asn1("INVALID_BIT_STRING_BITS_LEFT"));
                }
                if *left != 0 && data.last().is_none_or(|b| b & ((1 << left) - 1) != 0) {
                    return Err(asn1("INVALID_BIT_STRING_PADDING"));
                }
                (made.left, made.data) = (*left, data.to_vec());
            }
            6 if !is_name(held) => return Err(asn1("INVALID_OBJECT_ENCODING")),
            16 => made.data = whole.to_vec(),
            UTC_TIME | LONG_TIME if Time::read(kind, held, kind == UTC_TIME).is_none() => return Err(BAD),
            UTF8 | BMP | UNIVERSAL if characters(kind, held).is_none() => {
                return Err(asn1(match kind {
                    UTF8 => "INVALID_UTF8STRING",
                    BMP => "INVALID_BMPSTRING",
                    _ => "INVALID_UNIVERSALSTRING",
                }))
            }
            _ => {}
        }
        Ok(made)
    }

    /// Whatever is next, as text if it can be.
    fn any_text(r: &mut Reader) -> Result<Value, Wrong> {
        let mut peek = *r;
        let (first, held, whole) = peek.any().ok_or(BAD)?;
        let held = held.0;
        let number = match (first & 0x1f, whole) {
            (0x1f, [_, n @ ..]) => {
                n.iter().take_while(|b| **b & 0x80 != 0).fold(0u64, |n, b| n << 7 | (b & 0x7f) as u64)
            }
            (n, _) => n as u64,
        };
        // The last seven bits of a long one.
        let number = if first & 0x1f == 0x1f {
            let last = whole[1..].iter().find(|b| **b & 0x80 == 0).expect("where it ends");
            number << 7 | *last as u64
        } else {
            number
        };
        let (is_common, has_parts) = (first & 0xc0 == 0, first & 0x20 != 0);
        if is_common && number <= 36 && number != 15 {
            let is_made_of_parts = matches!(number, 8 | 11 | 16 | 17 | 29);
            if is_made_of_parts != has_parts {
                return Err(asn1(if has_parts { "TYPE_NOT_PRIMITIVE" } else { "TYPE_NOT_CONSTRUCTED" }));
            }
        }
        if is_common && number > 0xff {
            return Err(BAD);
        }
        match (first, held) {
            (5, [_, ..]) => return Err(asn1("NULL_IS_WRONG_LENGTH")),
            (1, [1..=0xfe]) => return Err(BAD),
            (1, [] | [_, _, ..]) => return Err(asn1("BOOLEAN_IS_WRONG_LENGTH")),
            _ => {}
        }
        if matches!(first, 2 | 3 | 4 | 6 | 10 | 12 | 18..=28 | 30) {
            let one = Value::read(r, first, first)?;
            // A name is only looked at.
            return Ok(if first == 6 { Value { kind: OTHER, data: one.whole.clone(), ..one } } else { one });
        }
        *r = peek;
        let kind = if matches!(first, 0x30 | 0x31) { first & 0x1f } else { OTHER };
        Ok(Value { kind, data: whole.to_vec(), left: 0, is_below_0: false, whole: whole.to_vec() })
    }

    /// Whatever is next.
    fn any(r: &mut Reader) -> Result<Value, Wrong> {
        let mut peek = *r;
        let (first, held, whole) = peek.any().ok_or(BAD)?;
        let is_right = match (first, held.0) {
            (6, name) if !is_name(name) => return Err(asn1("INVALID_OBJECT_ENCODING")),
            (6, _) | (5, []) | (1, [0 | 0xff]) => true,
            (1 | 5, _) => return Err(BAD),
            _ => false,
        };
        if !is_right {
            return Value::any_text(r);
        }
        *r = peek;
        Ok(Value { kind: first, data: held.0.to_vec(), left: 0, is_below_0: false, whole: whole.to_vec() })
    }

    /// Of a whole number: if it isn't below 0 and fits.
    pub fn small(&self) -> Option<u64> {
        let fits = !self.is_below_0 && self.data.len() <= 8;
        fits.then(|| self.data.iter().fold(0, |n, b| n << 8 | *b as u64))
    }

    /// Of a whole number as C's `long`, or -1.
    pub fn long(&self) -> i64 {
        let n = self.data.iter().fold(0i128, |n, b| (n << 8 | *b as i128).min(1 << 64));
        i64::try_from(if self.is_below_0 { -n } else { n }).unwrap_or(-1)
    }

    /// Of bits.
    pub fn has_bit(&self, n: usize) -> bool {
        self.data.get(n / 8).is_some_and(|b| b & 0x80 >> (n % 8) != 0)
    }

    /// As the library orders what it keeps.
    pub fn compared(&self, other: &Value) -> Ordering {
        let sizes = self.data.len().cmp(&other.data.len()).then(other.left.cmp(&self.left));
        let kind = |v: &Value| v.kind as u32 + if v.is_below_0 { 0x100 } else { 0 };
        sizes.then_with(|| self.data.cmp(&other.data)).then_with(|| kind(self).cmp(&kind(other)))
    }

    /// What its digits say, wherever it is.
    pub fn digits(&self) -> Option<Time> {
        self.time(true)?;
        let plain = [&self.data[..if self.kind == UTC_TIME { 12 } else { 14 }], b"Z"].concat();
        Time::read(self.kind, &plain, false)
    }

    /// The moment that a time is of. None for one that isn't at Greenwich, unless it may be elsewhere.
    pub fn time(&self, elsewhere: bool) -> Option<Time> {
        Time::read(self.kind, &self.data, elsewhere)
    }
}

/// Whether these bytes are a name's numbers.
pub fn is_name(all: &[u8]) -> bool {
    let begins = |i: usize| i == 0 || all[i - 1] & 0x80 == 0;
    all.last().is_some_and(|b| b & 0x80 == 0) && (0..all.len()).all(|i| !begins(i) || all[i] != 0x80)
}

/// A moment at Greenwich.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Time {
    pub year: i64,
    pub month: i64,
    pub day: i64,
    pub hour: i64,
    pub minute: i64,
    pub second: i64,
}

impl Time {
    fn read(kind: u8, all: &[u8], elsewhere: bool) -> Option<Time> {
        let mut at = 0;
        let mut two = |to: std::ops::RangeInclusive<i64>| {
            let pair = all.get(at..at + 2).filter(|p| p.iter().all(|b| b.is_ascii_digit()))?;
            at += 2;
            Some((pair[0] - b'0') as i64 * 10 + (pair[1] - b'0') as i64).filter(|n| to.contains(n))
        };
        let year = match kind {
            UTC_TIME => two(0..=99).map(|n| n + if n < 50 { 2000 } else { 1900 })?,
            _ => two(0..=99)? * 100 + two(0..=99)?,
        };
        let (month, day) = (two(1..=12)?, two(1..=31)?);
        let days = match month {
            4 | 6 | 9 | 11 => 30,
            2 if year % 4 == 0 && year % 100 != 0 || year % 400 == 0 => 29,
            2 => 28,
            _ => 31,
        };
        if day > days {
            return None;
        }
        let made = Time { year, month, day, hour: two(0..=23)?, minute: two(0..=59)?, second: two(0..=59)? };
        match &all[at..] {
            [b'Z'] => return Some(made),
            [b'+' | b'-', zone @ ..] if elsewhere && zone.len() == 4 => {}
            _ => return None,
        }
        let sign = if all[at] == b'+' { -1 } else { 1 };
        at += 1;
        let mut two = |most: i64| {
            let pair = all[at..at + 2].iter().all(|b| b.is_ascii_digit()).then(|| &all[at..at + 2])?;
            at += 2;
            Some((pair[0] - b'0') as i64 * 10 + (pair[1] - b'0') as i64).filter(|n| *n <= most)
        };
        made.later(sign * (two(23)? * 60 + two(59)?))
    }

    fn later(self, minutes: i64) -> Option<Time> {
        // Days since 1 March of the year 0, so that a leap day is a year's last.
        let (y, m) = if self.month > 2 { (self.year, self.month - 3) } else { (self.year - 1, self.month + 9) };
        let day = y * 365 + y.div_euclid(4) - y.div_euclid(100) + y.div_euclid(400) + (m * 153 + 2) / 5 + self.day - 1;
        let all = day * 1440 + self.hour * 60 + self.minute + minutes;
        let (day, rest) = (all.div_euclid(1440), all.rem_euclid(1440));
        let (ages, of_age) = (day.div_euclid(146097), day.rem_euclid(146097));
        let y = (of_age - of_age / 1460 + of_age / 36524 - of_age / 146096) / 365;
        let of_year = of_age - (y * 365 + y / 4 - y / 100);
        let m = (of_year * 5 + 2) / 153;
        let (year, month) = (ages * 400 + y + (m >= 10) as i64, if m < 10 { m + 3 } else { m - 9 });
        let made = Time {
            year,
            month,
            day: of_year - (m * 153 + 2) / 5 + 1,
            hour: rest / 60,
            minute: rest % 60,
            second: self.second,
        };
        (0..=9999).contains(&made.year).then_some(made)
    }
}

/// One of a name's parts: which of them belong together, what it is called, and what it is.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Entry {
    pub set: usize,
    pub name: Vec<u8>,
    pub value: Value,
}

impl Entry {
    fn read(r: &mut Reader, set: usize) -> Result<Entry, Wrong> {
        let mut held = r.takes(SEQUENCE).ok_or(BAD)?;
        let name = Value::read(&mut held, NAME, NAME)?.data;
        let value = Value::any_text(&mut held)?;
        if !held.is_done() {
            return Err(BAD);
        }
        Ok(Entry { set, name, value })
    }

    fn written(&self) -> Vec<u8> {
        item(SEQUENCE, &[&item(NAME, &[&self.name]), &self.value.whole])
    }

    /// As it is compared: without what only looks different.
    fn plain(&self) -> Vec<u8> {
        if !matches!(self.value.kind, UTF8 | BMP | UNIVERSAL | 19 | T61 | IA5 | VISIBLE) {
            return self.written();
        }
        let all = characters(self.value.kind, &self.value.data).expect("read before");
        // Of a byte alone it may be no character, but it can be written.
        let text: String = all.into_iter().filter_map(char::from_u32).collect();
        let is_space = |c: char| matches!(c, ' ' | '\t'..='\r');
        let words: Vec<&str> = text.split(is_space).filter(|w| !w.is_empty()).collect();
        let text = words.join(" ").to_ascii_lowercase();
        item(SEQUENCE, &[&item(NAME, &[&self.name]), &item(UTF8, &[text.as_bytes()])])
    }
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Name(pub Vec<Entry>);

impl Name {
    pub fn read(r: &mut Reader) -> Result<Name, Wrong> {
        let mut held = r.takes(SEQUENCE).filter(|h| h.0.len() <= 1 << 20).ok_or(BAD)?;
        let mut all = vec![];
        for set in 0.. {
            if held.is_done() {
                break;
            }
            let mut one = held.takes(SET).filter(|s| !s.is_done()).ok_or(BAD)?;
            while !one.is_done() {
                all.push(Entry::read(&mut one, set)?);
            }
        }
        Ok(Name(all))
    }

    fn sets(&self, one: impl Fn(&Entry) -> Vec<u8>) -> Vec<u8> {
        let sets = self.0.chunk_by(|a, b| a.set == b.set);
        let set = |all: &[Entry]| {
            let mut parts: Vec<Vec<u8>> = all.iter().map(&one).collect();
            parts.sort();
            item(SET, &[&parts.concat()])
        };
        sets.flat_map(set).collect()
    }

    pub fn written(&self) -> Vec<u8> {
        item(SEQUENCE, &[&self.sets(Entry::written)])
    }

    /// Shorter ones first.
    pub fn compared(&self, other: &Name) -> Ordering {
        let (a, b) = (self.sets(Entry::plain), other.sets(Entry::plain));
        a.len().cmp(&b.len()).then_with(|| a.cmp(&b))
    }

    pub fn is_same(&self, other: &Name) -> bool {
        self.compared(other).is_eq()
    }
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Algorithm {
    pub name: Vec<u8>,
    pub parameter: Option<Value>,
}

impl Algorithm {
    pub fn read(r: &mut Reader) -> Result<Algorithm, Wrong> {
        let mut held = r.takes(SEQUENCE).ok_or(BAD)?;
        let name = Value::read(&mut held, NAME, NAME)?.data;
        let parameter = if held.is_done() { None } else { Some(Value::any(&mut held)?) };
        if !held.is_done() {
            return Err(BAD);
        }
        Ok(Algorithm { name, parameter })
    }

    pub fn written(&self) -> Vec<u8> {
        let parameter = self.parameter.as_ref().map_or(&[][..], |p| &p.whole);
        item(SEQUENCE, &[&item(NAME, &[&self.name]), parameter])
    }
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Extension {
    pub name: Vec<u8>,
    /// None where nothing is said about it.
    pub is_critical: Option<bool>,
    pub value: Vec<u8>,
}

impl Extension {
    pub fn read(all: &[u8]) -> Result<Extension, Wrong> {
        match Shape::Extension.read(&mut Reader(all))? {
            Node::Extension(e) => Ok(e),
            _ => unreachable!("one of those"),
        }
    }

    pub fn written(&self) -> Vec<u8> {
        let critical = self.is_critical.map_or(vec![], |c| vec![1, 1, if c { 0xff } else { 0 }]);
        item(SEQUENCE, &[&item(NAME, &[&self.name]), &critical, &item(BYTES, &[&self.value])])
    }

    /// Its value again with its tag.
    pub fn value_written(&self) -> Vec<u8> {
        item(BYTES, &[&self.value])
    }

    pub fn is_critical(&self) -> bool {
        self.is_critical == Some(true)
    }

    /// Whether the library knows what it asks for.
    pub fn is_supported(&self) -> bool {
        const ALL: [&str; 9] = ["15", "17", "19", "32", "37", "36", "30", "33", "54"];
        ALL.iter().any(|n| names::is(&self.name, &format!("2.5.29.{n}")))
    }
}

fn extensions_of(node: &Node) -> Option<Vec<Extension>> {
    let Node::Many(all) = node else { return None };
    let one = |n: &Node| if let Node::Extension(e) = n { Some(e.clone()) } else { None };
    Some(all.iter().filter_map(one).collect())
}

/// What is looked for by its name among the extensions.
pub enum Found {
    Missing,
    /// Twice, or not as it should be: what is wrong.
    Bad(Wrong),
    One(Node),
}

impl Found {
    fn is_bad(&self) -> bool {
        matches!(self, Found::Bad(_))
    }

    fn node(self) -> Option<Node> {
        match self {
            Found::One(n) => Some(n),
            Found::Missing | Found::Bad(_) => None,
        }
    }
}

fn found(all: &Option<Vec<Extension>>, numbers: &str, shape: &Shape) -> Found {
    let mut those = all.iter().flatten().filter(|e| names::is(&e.name, numbers));
    let (Some(one), other) = (those.next(), those.next()) else { return Found::Missing };
    if other.is_some() {
        return Found::Bad(UNTOLD);
    }
    let mut r = Reader(&one.value);
    match shape.read(&mut r) {
        Ok(_) if !r.is_done() => Found::Bad(("X509V3", "TRAILING_DATA_IN_EXTENSION")),
        Ok(n) => Found::One(n),
        Err(w) => Found::Bad(w),
    }
}

/// What a check finds, as the library numbers it.
pub const UNSPECIFIED: i64 = 1;
const OTHER_ISSUER: i64 = 29;
const OTHER_KEY: i64 = 30;
const OTHER_SERIAL: i64 = 31;
const MAY_NOT_SIGN: i64 = 32;

const KEY_ID: &str = "2.5.29.35";
const ISSUING_POINT: &str = "2.5.29.28";

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Certificate {
    /// What is signed, as it came.
    pub signed: Vec<u8>,
    /// One less than it is called.
    pub version: u64,
    pub serial: Value,
    pub algorithm_within: Algorithm,
    pub issuer: Name,
    pub from: Value,
    pub to: Value,
    pub subject: Name,
    pub key_algorithm: Algorithm,
    pub key: Value,
    pub issuer_id: Option<Value>,
    pub subject_id: Option<Value>,
    pub extensions: Option<Vec<Extension>>,
    pub algorithm: Algorithm,
    pub signature: Value,
}

/// A certificate's bits may say their size in more bytes than it takes.
fn loose_bits(r: &mut Reader) -> Result<Value, Wrong> {
    let all = r.0;
    let (&[BITS, first, ref rest @ ..], count) = (all, all.get(1).map_or(0, |n| (n & 0x7f) as usize)) else {
        return Err(BAD);
    };
    let (size, from) = match first {
        0..0x80 => (first as usize, 0),
        _ if matches!(count, 1..=4) && rest.len() >= count => {
            (rest[..count].iter().fold(0, |n, b| n << 8 | *b as usize), count)
        }
        _ => return Err(BAD),
    };
    let held = rest.get(from..from + size).ok_or(BAD)?;
    r.0 = &rest[from + size..];
    Value::read(&mut Reader(&item(BITS, &[held])), BITS, BITS)
}

fn time_of(r: &mut Reader) -> Result<Value, Wrong> {
    let kind = if r.is_next(UTC_TIME) { UTC_TIME } else { LONG_TIME };
    Value::read(r, kind, kind)
}

impl Certificate {
    /// The next one: more may be behind.
    pub fn read(r: &mut Reader) -> Result<Certificate, Wrong> {
        let mut outer = r.takes(SEQUENCE).ok_or(BAD)?;
        let (_, mut t, signed) = outer.is_next(SEQUENCE).then(|| outer.any()).flatten().ok_or(BAD)?;
        let algorithm = Algorithm::read(&mut outer)?;
        let signature = loose_bits(&mut outer)?;
        if !outer.is_done() {
            return Err(BAD);
        }
        let mut version = 0;
        if t.is_next(0xa0) {
            let mut held = t.takes(0xa0).ok_or(BAD)?;
            version = held.small().filter(|_| held.is_done()).ok_or(BAD)?;
            if version > 2 {
                return Err(("X509", "INVALID_VERSION"));
            }
        }
        let serial = Value::read(&mut t, NUMBER, NUMBER)?;
        let algorithm_within = Algorithm::read(&mut t)?;
        let issuer = Name::read(&mut t)?;
        let mut valid = t.takes(SEQUENCE).ok_or(BAD)?;
        let (from, to) = (time_of(&mut valid)?, time_of(&mut valid)?);
        if !valid.is_done() {
            return Err(BAD);
        }
        let subject = Name::read(&mut t)?;
        let mut held = t.takes(SEQUENCE).ok_or(BAD)?;
        let (key_algorithm, key) = (Algorithm::read(&mut held)?, Value::read(&mut held, BITS, BITS)?);
        if !held.is_done() {
            return Err(BAD);
        }
        let mut id = |tag: u8| (version > 0 && t.is_next(tag)).then(|| Value::read(&mut t, BITS, tag)).transpose();
        let (issuer_id, subject_id) = (id(0x81)?, id(0x82)?);
        let mut extensions = None;
        if version == 2 && t.is_next(0xa3) {
            let mut held = t.takes(0xa3).ok_or(BAD)?;
            extensions = extensions_of(&shapes::EXTENSIONS.read(&mut held)?);
            if !held.is_done() {
                return Err(BAD);
            }
        }
        if !t.is_done() {
            return Err(BAD);
        }
        Ok(Certificate {
            signed: signed.to_vec(),
            version,
            serial,
            algorithm_within,
            issuer,
            from,
            to,
            subject,
            key_algorithm,
            key,
            issuer_id,
            subject_id,
            extensions,
            algorithm,
            signature,
        })
    }

    pub fn written(&self) -> Vec<u8> {
        item(SEQUENCE, &[&self.signed, &self.algorithm.written(), &self.signature.whole])
    }

    pub fn key_written(&self) -> Vec<u8> {
        item(SEQUENCE, &[&self.key_algorithm.written(), &self.key.whole])
    }

    /// What would be signed without the first extension of this name, if there is one.
    pub fn signed_without(&self, name: &[u8]) -> Option<Vec<u8>> {
        let mut extensions = self.extensions.clone()?;
        extensions.remove(extensions.iter().position(|e| e.name == name)?);
        let version = item(0xa0, &[&[2, 1, self.version as u8]]);
        let valid = item(SEQUENCE, &[&self.from.whole, &self.to.whole]);
        let id = |id: &Option<Value>| id.as_ref().map_or(vec![], |v| v.whole.clone());
        let extensions: Vec<u8> = extensions.iter().flat_map(|e| e.written()).collect();
        Some(item(
            SEQUENCE,
            &[
                if self.version == 0 { &[] } else { &version },
                &self.serial.whole,
                &self.algorithm_within.written(),
                &self.issuer.written(),
                &valid,
                &self.subject.written(),
                &self.key_written(),
                &id(&self.issuer_id),
                &id(&self.subject_id),
                &item(0xa3, &[&item(SEQUENCE, &[&extensions])]),
            ],
        ))
    }

    pub fn found(&self, numbers: &str, shape: &Shape) -> Found {
        found(&self.extensions, numbers, shape)
    }

    pub fn usage(&self) -> Option<Value> {
        self.found("2.5.29.15", &shapes::BITS).node().and_then(|n| n.value().cloned())
    }

    /// The names of what it is for.
    pub fn purposes(&self) -> Option<Vec<Vec<u8>>> {
        let all = self.found("2.5.29.37", &shapes::PURPOSES).node()?;
        Some(all.parts().iter().filter_map(|n| n.value()).map(|v| v.data.clone()).collect())
    }

    /// Whether it says that it may sign others, and through how many more.
    pub fn constraints(&self) -> Option<(bool, Option<Value>)> {
        let all = self.found("2.5.29.19", &shapes::BASIC_CONSTRAINTS).node()?;
        Some((all.parts()[0].is_set(), all.parts()[1].value().cloned()))
    }

    fn may_sign(&self) -> bool {
        self.usage().is_none_or(|u| u.has_bit(5))
    }

    fn key_id(&self) -> Option<Node> {
        self.found(KEY_ID, &shapes::KEY_ID).node()
    }

    /// Whether what another says about its issuer fits this one.
    fn fits(&self, id: &Option<Node>) -> i64 {
        let Some(id) = id else { return 0 };
        let [key, names, serial] = id.parts() else { unreachable!("as described") };
        let own = self.found("2.5.29.14", &shapes::OCTETS).node();
        if let (Some(a), Some(b)) = (key.value(), own.as_ref().and_then(|n| n.value())) {
            if a.data != b.data {
                return OTHER_KEY;
            }
        }
        if serial.value().is_some_and(|s| (s.is_below_0, &s.data) != (self.serial.is_below_0, &self.serial.data)) {
            return OTHER_SERIAL;
        }
        let name = names.parts().iter().find_map(|n| match n {
            Node::Either(4, name) => Some(&**name),
            _ => None,
        });
        match name {
            Some(Node::Name(n)) if !n.is_same(&self.issuer) => OTHER_SERIAL,
            _ => 0,
        }
    }

    /// The library's `EXFLAG_`s.
    pub fn flags(&self) -> i64 {
        const INVALID: i64 = 0x80;
        // That it was looked at.
        let mut flags = 0x100;
        if self.version == 0 {
            flags |= 0x40;
        }
        if let Some((may, through)) = self.constraints() {
            flags |= 1 | if may { 0x10 } else { 0 };
            if through.is_some_and(|n| n.is_below_0 || !may) {
                flags |= INVALID;
            }
        }
        flags |= if self.usage().is_some() { 2 } else { 0 };
        flags |= if self.purposes().is_some() { 4 } else { 0 };
        if self.subject.is_same(&self.issuer) {
            flags |= 0x20;
            if self.fits(&self.key_id()) == 0 && self.may_sign() {
                flags |= 0x2000;
            }
        }
        let all = [
            ("2.5.29.19", &shapes::BASIC_CONSTRAINTS),
            ("2.5.29.15", &shapes::BITS),
            ("2.5.29.37", &shapes::PURPOSES),
            ("2.5.29.14", &shapes::OCTETS),
            (KEY_ID, &shapes::KEY_ID),
            ("2.5.29.17", &shapes::GENERAL_NAMES),
            ("2.5.29.30", &shapes::NAME_CONSTRAINTS),
            ("2.5.29.31", &shapes::POINTS),
        ];
        if all.iter().any(|(name, shape)| self.found(name, shape).is_bad()) {
            flags |= INVALID;
        }
        if self.extensions.iter().flatten().any(|e| e.is_critical() && !e.is_supported()) {
            flags |= 0x200;
        }
        flags
    }

    /// Through how many more it may sign others: -1 if it doesn't say, or may not.
    pub fn depth(&self) -> i64 {
        match self.constraints() {
            Some((true, Some(n))) if !n.is_below_0 => i32::try_from(n.long()).map_or(-1, |n| n as i64),
            _ => -1,
        }
    }

    /// Whether this one may have issued the other: 0, or what speaks against it.
    pub fn issued(&self, other: &Certificate) -> i64 {
        let is_invalid = |c: &Certificate| c.flags() & 0x80 != 0;
        if !self.subject.is_same(&other.issuer) {
            return OTHER_ISSUER;
        }
        if is_invalid(self) || is_invalid(other) {
            return UNSPECIFIED;
        }
        match self.fits(&other.key_id()) {
            0 if !self.may_sign() => MAY_NOT_SIGN,
            n => n,
        }
    }
}

/// One of the certificates that a list takes back.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Revoked {
    pub serial: Value,
    pub date: Value,
    pub extensions: Option<Vec<Extension>>,
}

impl Revoked {
    fn of(node: &Node) -> Revoked {
        let [Node::Value(serial), Node::Value(date), extensions] = node.parts() else { unreachable!("as described") };
        Revoked { serial: serial.clone(), date: date.clone(), extensions: extensions_of(extensions) }
    }

    pub fn read(all: &[u8]) -> Result<Revoked, Wrong> {
        shapes::REVOKED.read(&mut Reader(all)).map(|n| Revoked::of(&n))
    }

    pub fn written(&self) -> Vec<u8> {
        let all = |e: &Vec<Extension>| e.iter().flat_map(|e| e.written()).collect::<Vec<u8>>();
        let extensions = self.extensions.as_ref().map_or(vec![], |e| item(SEQUENCE, &[&all(e)]));
        item(SEQUENCE, &[&self.serial.whole, &self.date.whole, &extensions])
    }
}

/// A list of certificates that are taken back.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct List {
    pub whole: Vec<u8>,
    /// What is signed.
    pub signed: Vec<u8>,
    pub version: u64,
    pub algorithm_within: Algorithm,
    pub issuer: Name,
    pub last: Value,
    pub next: Option<Value>,
    pub revoked: Option<Vec<Revoked>>,
    pub extensions: Option<Vec<Extension>>,
    pub algorithm: Algorithm,
    pub signature: Value,
}

impl List {
    /// The next one: more may be behind.
    pub fn read(r: &mut Reader) -> Result<List, Wrong> {
        let mut peek = *r;
        let all = shapes::LIST.read(&mut peek)?;
        let whole = r.0[..r.0.len() - peek.0.len()].to_vec();
        let [inner, Node::Algorithm(algorithm), Node::Value(signature)] = all.parts() else {
            unreachable!("as described")
        };
        let [version, Node::Algorithm(within), Node::Name(issuer), Node::Value(last), next, revoked, extensions] =
            inner.parts()
        else {
            unreachable!("as described")
        };
        let signed = Reader(&whole).takes(SEQUENCE).and_then(|mut held| held.any()).expect("read before").2.to_vec();
        let made = List {
            signed,
            version: version.is_there() as u64,
            algorithm_within: within.clone(),
            issuer: issuer.clone(),
            last: last.clone(),
            next: next.value().cloned(),
            revoked: revoked.is_there().then(|| revoked.parts().iter().map(Revoked::of).collect()),
            extensions: extensions_of(extensions),
            algorithm: algorithm.clone(),
            signature: signature.clone(),
            whole,
        };
        if version.value().is_some_and(|v| v.long() != 1) {
            return Err(("X509", "INVALID_VERSION"));
        }
        match &made.extensions {
            Some(_) if made.version == 0 => return Err(("X509", "INVALID_FIELD_FOR_VERSION")),
            Some(all) if all.is_empty() => return Err(BAD),
            _ => {}
        }
        for (name, shape) in [(ISSUING_POINT, &shapes::ISSUING_POINT), (KEY_ID, &shapes::KEY_ID)] {
            match found(&made.extensions, name, shape) {
                Found::Bad(UNTOLD) => return Err(asn1("AUX_ERROR")),
                Found::Bad(wrong) => return Err(wrong),
                Found::Missing | Found::One(_) => {}
            }
        }
        for one in made.revoked.iter().flatten() {
            match &one.extensions {
                Some(_) if made.version == 0 => return Err(("X509", "INVALID_VERSION")),
                Some(all) if all.is_empty() => return Err(BAD),
                _ => {}
            }
            // The others aren't looked at any more.
            if found(&one.extensions, "2.5.29.21", &shapes::ENUMERATED).is_bad() {
                break;
            }
        }
        *r = peek;
        Ok(made)
    }

    /// The library sorts them the first time that it looks for one.
    pub fn sorts(&mut self) {
        self.revoked.iter_mut().for_each(|all| all.sort_by(|a, b| a.serial.compared(&b.serial)));
    }

    /// Whether the C++ library's sort leaves equal ones as they stood: a short list goes one by one, a longer one in parts.
    pub fn sorts_plainly(&self) -> bool {
        let mut all: Vec<&Value> = self.revoked.iter().flatten().map(|r| &r.serial).collect();
        all.sort_by(|a, b| a.compared(b));
        all.len() < 24 || all.windows(2).all(|two| two[0].compared(two[1]).is_ne())
    }

    /// Which of them has this number, once they are sorted.
    pub fn place_of(&self, serial: &Value) -> Option<usize> {
        let is_same = |r: &Revoked| r.serial.compared(serial).is_eq();
        self.revoked.iter().flatten().position(is_same)
    }
}

/// A whole number as it is written, from its bytes as `BigInteger.toByteArray` has them.
pub fn number_of(bytes: &[u8]) -> Value {
    let all = if bytes.is_empty() { &[0][..] } else { bytes };
    let same = |w: &&[u8]| w.len() > 1 && (w[0] == 0 && w[1] & 0x80 == 0 || w[0] == 0xff && w[1] & 0x80 != 0);
    let from = (0..all.len()).find(|i| !same(&&all[*i..])).expect("the last");
    Value::read(&mut Reader(&item(NUMBER, &[&all[from..]])), NUMBER, NUMBER).expect("as short as it goes")
}

/// What signs: with which digest, or none, and which kind of key.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Signs {
    Rsa(&'static str),
    Dsa(&'static str),
    Curve(&'static str),
    RsaPss,
    Ed25519,
    /// The first, second or third of its sizes.
    MlDsa(i64),
}

impl Algorithm {
    pub fn signs(&self) -> Option<Signs> {
        let numbers = crate::crypto::der::name_read(&self.name)?;
        Some(match &*numbers {
            "1.2.840.113549.1.1.3" => Signs::Rsa("md4"),
            "1.2.840.113549.1.1.4" => Signs::Rsa("md5"),
            "1.2.840.113549.1.1.5" | "1.3.14.3.2.29" => Signs::Rsa("sha1"),
            "1.2.840.113549.1.1.14" => Signs::Rsa("sha224"),
            "1.2.840.113549.1.1.11" => Signs::Rsa("sha256"),
            "1.2.840.113549.1.1.12" => Signs::Rsa("sha384"),
            "1.2.840.113549.1.1.13" => Signs::Rsa("sha512"),
            "1.2.840.113549.1.1.10" => Signs::RsaPss,
            "1.2.840.10040.4.3" | "1.3.14.3.2.27" => Signs::Dsa("sha1"),
            "2.16.840.1.101.3.4.3.1" => Signs::Dsa("sha224"),
            "2.16.840.1.101.3.4.3.2" => Signs::Dsa("sha256"),
            "1.2.840.10045.4.1" => Signs::Curve("sha1"),
            "1.2.840.10045.4.3.1" => Signs::Curve("sha224"),
            "1.2.840.10045.4.3.2" => Signs::Curve("sha256"),
            "1.2.840.10045.4.3.3" => Signs::Curve("sha384"),
            "1.2.840.10045.4.3.4" => Signs::Curve("sha512"),
            "1.3.101.112" => Signs::Ed25519,
            "2.16.840.1.101.3.4.3.17" => Signs::MlDsa(0),
            "2.16.840.1.101.3.4.3.18" => Signs::MlDsa(1),
            "2.16.840.1.101.3.4.3.19" => Signs::MlDsa(2),
            _ => return None,
        })
    }

    /// With which digest PSS goes: only as the library would write it itself, with a salt as long as the digest.
    pub fn pss(&self) -> Option<&'static str> {
        const DIGESTS: [(&str, &str, u64); 3] = [
            ("2.16.840.1.101.3.4.2.1", "sha256", 32),
            ("2.16.840.1.101.3.4.2.2", "sha384", 48),
            ("2.16.840.1.101.3.4.2.3", "sha512", 64),
        ];
        let digest = |r: &mut Reader| {
            let mut held = r.takes(SEQUENCE)?;
            let name = held.takes(NAME)?.0;
            // Nothing behind it, or that it is nothing.
            if !held.is_done() && !(held.takes(5)?.is_done() && held.is_done()) {
                return None;
            }
            DIGESTS.iter().find(|d| names::is(name, d.0))
        };
        let parameter = self.parameter.as_ref().filter(|p| p.kind == 16)?;
        let mut all = Reader(&parameter.whole).takes(SEQUENCE)?;
        let (mut hash, mut mask, mut salt) = (all.takes(0xa0)?, all.takes(0xa1)?, all.takes(0xa2)?);
        let mut by = mask.takes(SEQUENCE)?;
        let is_mgf1 = names::is(by.takes(NAME)?.0, "1.2.840.113549.1.1.8");
        let size = salt.small()?;
        if !all.is_done() && all.takes(0xa3)?.small()? != 1 {
            return None;
        }
        let (one, other) = (digest(&mut hash)?, digest(&mut by)?);
        let done = [all, hash, mask, salt, by].iter().all(|r| r.is_done());
        (is_mgf1 && done && one == other && one.2 == size).then_some(one.1)
    }
}

#[cfg(test)]
mod tests;
