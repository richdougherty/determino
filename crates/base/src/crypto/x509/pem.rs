//! Text with a beginning and an end around base64 (PEM), and certificates and lists in a bundle (PKCS #7).

use super::{Certificate, List, Wrong, BAD, UNTOLD};
use crate::crypto::der::{item, Reader, NUMBER, SEQUENCE, SET};
use serde::{Deserialize, Serialize};

/// What a block may be called.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Wants {
    Certificate,
    List,
    Bundle,
    PublicKey,
    PrivateKey,
}

impl Wants {
    fn is(self, name: &str) -> bool {
        match self {
            Wants::Certificate => matches!(name, "CERTIFICATE" | "X509 CERTIFICATE"),
            Wants::List => name == "X509 CRL",
            Wants::Bundle => matches!(name, "PKCS7" | "CERTIFICATE" | "PKCS #7 SIGNED DATA"),
            Wants::PublicKey => name == "PUBLIC KEY",
            Wants::PrivateKey => matches!(
                name,
                "ENCRYPTED PRIVATE KEY" | "PRIVATE KEY" | "RSA PRIVATE KEY" | "EC PRIVATE KEY" | "DSA PRIVATE KEY"
            ),
        }
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum At {
    Begins,
    Header,
    Body,
}

/// A block as it is read line by line.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Block {
    wants: Wants,
    at: At,
    name: Vec<u8>,
    header: Vec<u8>,
    body: Vec<u8>,
}

/// What a block was called, and what it held.
pub type Held = (String, Vec<u8>);

/// Without what is behind its last character, as C's signed ones go, and with one end.
fn line_of(mut line: Vec<u8>) -> Vec<u8> {
    let count = line.iter().rposition(|b| (*b as i8) > b' ' as i8).map_or(0, |i| i + 1);
    line.truncate(count);
    line.push(b'\n');
    line
}

const fn pem(reason: &'static str) -> Wrong {
    ("PEM", reason)
}

impl Block {
    pub fn new(wants: Wants) -> Block {
        Block { wants, at: At::Begins, name: vec![], header: vec![], body: vec![] }
    }

    /// The next line that was read, as far as it was: an empty one is the end of all. What came of it, or None if there has
    /// to be more.
    pub fn takes(&mut self, line: Vec<u8>) -> Option<Result<Held, Wrong>> {
        let is_end = line.is_empty();
        let line = line_of(line);
        let ends = line.starts_with(b"-----END ");
        match self.at {
            At::Begins if is_end => return Some(Err(pem("NO_START_LINE"))),
            At::Begins => {
                // A text of C's ends where a 0 stands.
                let line = if line.contains(&0) { &[] } else { &line[..] };
                let name = line.strip_prefix(b"-----BEGIN ").and_then(|l| l.strip_suffix(b"-----\n"));
                if let Some(name) = name {
                    (self.name, self.at) = (name.to_vec(), At::Header);
                }
            }
            At::Header if line == b"\n" && !is_end => self.at = At::Body,
            At::Header if ends || is_end => {
                // There was no header.
                self.body = std::mem::take(&mut self.header);
                return self.ends(line);
            }
            At::Header => self.header.extend(line),
            At::Body if is_end || ends => return self.ends(line),
            At::Body => self.body.extend(line),
        }
        None
    }

    fn ends(&mut self, line: Vec<u8>) -> Option<Result<Held, Wrong>> {
        let own = [b"-----END ", &self.name[..], b"-----\n"].concat();
        if line != own {
            return Some(Err(pem("BAD_END_LINE")));
        }
        let body = match decoded(&self.body) {
            Ok(body) => body,
            Err(wrong) => return Some(Err(wrong)),
        };
        let name = String::from_utf8_lossy(&self.name).into_owned();
        if !self.wants.is(&name) {
            // The next one, then.
            *self = Block::new(self.wants);
            return None;
        }
        Some(is_plain(&self.header).map(|()| (name, body)))
    }
}

fn decoded(text: &[u8]) -> Result<Vec<u8>, Wrong> {
    let all: Vec<u8> = text.iter().copied().filter(|b| !matches!(b, b' ' | b'\t' | b'\r' | b'\n')).collect();
    if all.is_empty() {
        return Err(pem("NO_DATA"));
    }
    let bad = pem("BAD_BASE64_DECODE");
    let digit = |b: u8| match b {
        b'A'..=b'Z' => Some(b - b'A'),
        b'a'..=b'z' => Some(b - b'a' + 26),
        b'0'..=b'9' => Some(b - b'0' + 52),
        b'+' => Some(62),
        b'/' => Some(63),
        _ => None,
    };
    let mut made = vec![];
    let count = all.chunks(4).len();
    for (i, four) in all.chunks(4).enumerate() {
        let held = four.iter().position(|b| *b == b'=').unwrap_or(4);
        let is_filled = four.len() == 4 && four[held..].iter().all(|b| *b == b'=');
        if !is_filled || held < 2 || held < 4 && i + 1 != count {
            return Err(bad);
        }
        let digits = four[..held].iter().map(|b| digit(*b)).collect::<Option<Vec<u8>>>().ok_or(bad)?;
        let n = digits.iter().fold(0u32, |n, d| n << 6 | *d as u32) << (6 * (4 - held));
        made.extend(&n.to_be_bytes()[1..held]);
    }
    Ok(made)
}

/// One that is enciphered asks for a password, and nobody has one.
fn is_plain(header: &[u8]) -> Result<(), Wrong> {
    if header.is_empty() || header[0] == b'\n' {
        return Ok(());
    }
    let rest = header.strip_prefix(b"Proc-Type: ").ok_or(pem("NOT_PROC_TYPE"))?;
    let rest = rest.strip_prefix(b"4,").ok_or(pem("UNSUPPORTED_PROC_TYPE_VERSION"))?;
    let rest = rest.strip_prefix(b"ENCRYPTED").ok_or(pem("NOT_ENCRYPTED"))?;
    let line = rest.iter().position(|b| *b == b'\n').ok_or(pem("SHORT_HEADER"))?;
    let rest = rest[line + 1..].strip_prefix(b"DEK-Info: ").ok_or(pem("NOT_DEK_INFO"))?;
    let count = rest.iter().take_while(|b| matches!(b, b'A'..=b'Z' | b'0'..=b'9' | b'-')).count();
    let size = match &rest[..count] {
        b"DES-CBC" | b"DES-EDE3-CBC" => 8,
        b"AES-128-CBC" | b"AES-192-CBC" | b"AES-256-CBC" => 16,
        _ => return Err(pem("UNSUPPORTED_ENCRYPTION")),
    };
    let start = rest.get(count + 1..).unwrap_or_default();
    if start.len() < 2 * size || !start[..2 * size].iter().all(|b| b.is_ascii_hexdigit()) {
        return Err(pem("BAD_IV_CHARS"));
    }
    Err(pem("BAD_PASSWORD_READ"))
}

const DEEPEST: u32 = 128;

/// An element by the loose rules: its tag's first byte, its header's and its content's size, where that is said.
fn loose(all: &[u8]) -> Option<(u8, usize, Option<usize>, bool)> {
    let tag = *all.first()?;
    let mut at = 1;
    if tag & 0x1f == 0x1f {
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
    let count = (first & 0x7f) as usize;
    let (size, is_loose) = match first {
        0..0x80 => (first as usize, false),
        0x80 if tag & 0x20 != 0 => return Some((tag, at, None, true)),
        _ if matches!(count, 1..=4) => {
            let bytes = all.get(at..at + count)?;
            at += count;
            let size = bytes.iter().fold(0, |n, b| n << 8 | *b as usize);
            (size, size < 0x80 || bytes[0] == 0)
        }
        _ => return None,
    };
    (all.len() - at >= size).then_some((tag, at, Some(size), is_loose))
}

fn is_text(tag: u8) -> bool {
    matches!(tag, 4 | 12 | 18..=22 | 25..=28 | 30)
}

/// Whether it has to be written anew.
fn is_loose(mut all: &[u8], depth: u32) -> Option<bool> {
    if depth > DEEPEST {
        return None;
    }
    while !all.is_empty() {
        let (tag, header, size, loose) = loose(all)?;
        if loose || tag & 0x20 != 0 && is_text(tag & !0x20) {
            return Some(true);
        }
        let size = size.expect("no other is loose");
        if tag & 0x20 != 0 && is_loose(&all[header..header + size], depth + 1)? {
            return Some(true);
        }
        all = &all[header + size..];
    }
    Some(false)
}

/// The same strictly, up to an end mark if one is looked for. In a text made of pieces they have its tag, and only their
/// content counts.
fn strict(all: &mut &[u8], piece: Option<u8>, to_mark: bool, depth: u32) -> Option<Vec<u8>> {
    if depth > DEEPEST {
        return None;
    }
    let mut made = vec![];
    while !all.is_empty() {
        if to_mark && all.starts_with(&[0, 0]) {
            *all = &all[2..];
            return Some(made);
        }
        let (tag, header, size, _) = loose(all)?;
        let content = &all[header..];
        let more = if tag & 0x1f == 0x1f { all[1..].iter().take_while(|b| **b & 0x80 != 0).count() + 1 } else { 0 };
        let number = &all[..1 + more];
        let own = tag & !0x20;
        if piece.is_some_and(|p| p != own) {
            return None;
        }
        let pieces = piece.or((tag & 0x20 != 0 && is_text(own)).then_some(own));
        let held = match size {
            Some(size) if tag & 0x20 == 0 => {
                *all = &content[size..];
                content[..size].to_vec()
            }
            Some(size) => {
                *all = &content[size..];
                strict(&mut &content[..size], pieces, false, depth + 1)?
            }
            None => {
                *all = content;
                strict(all, pieces, true, depth + 1)?
            }
        };
        match (piece, pieces) {
            (Some(_), _) => made.extend(held),
            (None, Some(own)) => made.extend(item(own, &[&held])),
            _ => {
                made.extend(number);
                made.extend(&item(tag, &[&held])[1..]);
            }
        }
    }
    (!to_mark).then_some(made)
}

/// What a bundle holds of one kind: certificates, or else lists.
pub enum Bundled {
    Certificates(Vec<Certificate>),
    Lists(Vec<List>),
}

/// The next, which is to be made of parts.
fn whole<'a>(r: &mut Reader<'a>) -> Result<&'a [u8], Wrong> {
    r.is_next(SEQUENCE).then(|| r.any()).flatten().map(|a| a.2).ok_or(UNTOLD)
}

pub fn unbundled(all: &[u8], lists: bool) -> Result<Bundled, Wrong> {
    let all = match is_loose(all, 0).ok_or(UNTOLD)? {
        true => strict(&mut &all[..], None, false, 0).ok_or(UNTOLD)?,
        false => all.to_vec(),
    };
    let mut outer = Reader(&all).takes(SEQUENCE).ok_or(UNTOLD)?;
    let kind = outer.takes(6).ok_or(UNTOLD)?;
    if !super::names::is(kind.0, "1.2.840.113549.1.7.2") {
        return Err(("PKCS7", "NOT_PKCS7_SIGNED_DATA"));
    }
    let mut held = outer.takes(0xa0).and_then(|mut w| w.takes(SEQUENCE)).ok_or(UNTOLD)?;
    let version = held.small().ok_or(UNTOLD)?;
    held.takes(SET).and_then(|_| held.takes(SEQUENCE)).ok_or(UNTOLD)?;
    if version < 1 {
        return Err(("PKCS7", "BAD_PKCS7_VERSION"));
    }
    let mut certificates = Reader(&[]);
    if held.is_next(0xa0) {
        certificates = held.takes(0xa0).ok_or(UNTOLD)?;
    }
    if !lists {
        // All of them are taken before the first is read.
        let mut each = vec![];
        while !certificates.is_done() {
            each.push(whole(&mut certificates)?);
        }
        let read = |one: &&[u8]| Certificate::read(&mut Reader(one));
        return Ok(Bundled::Certificates(each.iter().map(read).collect::<Result<_, _>>()?));
    }
    let mut made = vec![];
    if held.is_next(0xa1) {
        let mut all = held.takes(0xa1).ok_or(UNTOLD)?;
        while !all.is_done() {
            made.push(List::read(&mut Reader(whole(&mut all)?))?);
        }
    }
    Ok(Bundled::Lists(made))
}

/// Certificates in a bundle that nothing signs.
pub fn bundled(all: &[Vec<u8>]) -> Vec<u8> {
    let mut sorted = all.to_vec();
    sorted.sort();
    const SIGNED: [u32; 7] = [1, 2, 840, 113549, 1, 7, 2];
    const DATA: [u32; 7] = [1, 2, 840, 113549, 1, 7, 1];
    let name = crate::crypto::der::name;
    let held = item(
        SEQUENCE,
        &[
            &item(NUMBER, &[&[1]]),
            &item(SET, &[]),
            &item(SEQUENCE, &[&name(&DATA)]),
            &item(0xa0, &[&sorted.concat()]),
            &item(SET, &[]),
        ],
    );
    item(SEQUENCE, &[&name(&SIGNED), &item(0xa0, &[&held])])
}

/// How the library takes one element from a stream: what it still wants.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Element {
    most: u64,
    /// Whether nothing read means that there is no more, and not only nothing yet.
    ends: bool,
    held: Vec<u8>,
    /// How much there is to be, once that is known. None for all that there is.
    size: Option<usize>,
    has_size: bool,
    room: usize,
}

impl Element {
    pub fn new(most: u64, ends: bool) -> Element {
        Element { most, ends, held: vec![], size: None, has_size: false, room: 0 }
    }

    /// How many bytes to read next. None if it has all.
    pub fn wants(&self) -> Option<usize> {
        let count = match self.held.len() {
            0 => 2,
            _ if self.has_size => match self.size {
                Some(size) => size - self.held.len(),
                None => self.room - self.held.len(),
            },
            // One byte alone is an error by now.
            _ => (self.held[1] & 0x7f) as usize,
        };
        (count > 0).then_some(count)
    }

    /// What was read: nothing at the end.
    pub fn takes(&mut self, read: &[u8]) -> Result<(), Wrong> {
        let (bad, short) = (BAD, ("ASN1", "NOT_ENOUGH_DATA"));
        let had = self.held.len();
        if self.has_size {
            if read.is_empty() {
                if self.size.is_some() || !self.ends {
                    return Err(short);
                }
                self.size = Some(had);
                return Ok(());
            }
            self.held.extend(read);
            if self.size.is_none() {
                if self.held.len() as u64 > self.most {
                    return Err(("ASN1", "TOO_LONG"));
                }
                if self.room - self.held.len() < 2048 {
                    self.room += 4096;
                }
            }
            return Ok(());
        }
        if had == 0 {
            match read.len() {
                0 if self.ends => return Err(("ASN1", "HEADER_TOO_LONG")),
                0 => return Err(short),
                1 => return Err(short),
                _ => {}
            }
            self.held = read.to_vec();
            if read[0] & 0x1f == 0x1f {
                return Err(bad);
            }
            match read[1] {
                n @ 0..0x80 => return self.is_to_be(n as u64),
                0x80 if read[0] & 0x20 != 0 => {
                    (self.has_size, self.room) = (true, 2 + 4096);
                    return Ok(());
                }
                0x81..=0x84 => return Ok(()),
                _ => return Err(bad),
            }
        }
        if read.len() < (self.held[1] & 0x7f) as usize {
            return Err(short);
        }
        self.held.extend(read);
        let size = read.iter().fold(0, |n, b| n << 8 | *b as u64);
        if size < 0x80 || read[0] == 0 {
            return Err(bad);
        }
        self.is_to_be(size)
    }

    fn is_to_be(&mut self, size: u64) -> Result<(), Wrong> {
        if size + self.held.len() as u64 > self.most {
            return Err(("ASN1", "TOO_LONG"));
        }
        (self.has_size, self.size) = (true, Some(self.held.len() + size as usize));
        Ok(())
    }

    pub fn held(self) -> Vec<u8> {
        self.held
    }
}
