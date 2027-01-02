//! One extension of what a certificate's issuer says of it (RFC 6960).

use super::stop;
use crate::jvm::native::art::crypto::asn1::numbers_of;
use crate::jvm::native::art::crypto::errors::null;
use crate::jvm::native::art::crypto::Objects;
use crate::jvm::Trouble;
use determino_base::crypto::der::{open, Reader, BYTES, NAME, NUMBER, SEQUENCE};
use determino_base::crypto::digests::Kind;
use determino_base::crypto::x509::names;
use determino_base::crypto::x509::{number_of, Certificate, Extension};

const ENUMERATED: u8 = 10;

/// The answers, one after another.
fn answers(all: &[u8]) -> Option<Reader<'_>> {
    let mut answer = Reader(all).takes(SEQUENCE)?;
    answer.takes(ENUMERATED)?;
    let mut held = answer.takes(open(0, true))?.takes(SEQUENCE)?;
    let (kind, mut basic) = (held.takes(NAME)?, held.takes(BYTES)?);
    if !names::is(kind.0, "1.3.6.1.5.5.7.48.1.1") {
        return None;
    }
    let mut data = basic.takes(SEQUENCE)?.takes(SEQUENCE)?;
    if data.is_next(open(0, true)) {
        data.any()?;
    }
    data.any()?;
    data.any()?;
    data.takes(SEQUENCE)
}

fn kind_of(name: &[u8]) -> Option<Kind> {
    const ALL: [(&str, Kind); 6] = [
        ("1.2.840.113549.2.5", Kind::Md5),
        ("1.3.14.3.2.26", Kind::Sha1),
        ("2.16.840.1.101.3.4.2.4", Kind::Sha224),
        ("2.16.840.1.101.3.4.2.1", Kind::Sha256),
        ("2.16.840.1.101.3.4.2.2", Kind::Sha384),
        ("2.16.840.1.101.3.4.2.3", Kind::Sha512),
    ];
    ALL.iter().find(|k| names::is(name, k.0)).map(|k| k.1)
}

/// Whether an answer is about this certificate by that issuer.
fn is_of(id: &mut Reader, one: &Certificate, issuer: &Certificate) -> Option<bool> {
    let hash = id.takes(SEQUENCE)?.takes(NAME)?;
    let (name, key, serial) = (id.takes(BYTES)?, id.takes(BYTES)?, id.takes(NUMBER)?);
    let kind = kind_of(hash.0)?;
    // A number has no more bytes than it needs.
    let is_short = !matches!(serial.0, [] | [0, 0..0x80, ..] | [0xff, 0x80..=0xff, ..]);
    let is_it = is_short && one.serial.compared(&number_of(serial.0)).is_eq();
    Some(is_it && name.0 == kind.of(&issuer.subject.written()) && key.0 == kind.of(&issuer.key.data))
}

fn extensions(mut all: Reader, one: &Certificate, issuer: &Certificate) -> Option<Vec<Extension>> {
    let mut found = loop {
        if all.is_done() {
            return None;
        }
        let answer = all.takes(SEQUENCE)?;
        let mut rest = answer;
        if rest.takes(SEQUENCE).and_then(|mut id| is_of(&mut id, one, issuer)) == Some(true) {
            break answer;
        }
    };
    (0..3).try_for_each(|_| found.any().map(|_| ()))?;
    if found.is_next(open(0, true)) {
        found.any()?;
    }
    let mut held = found.takes(open(1, true))?.takes(SEQUENCE)?;
    let mut all = vec![];
    while !held.is_done() {
        all.push(Extension::read(held.any()?.2).ok()?);
    }
    Some(all)
}

/// The answer, an extension's name in numbers, the certificate and its issuer. Nothing is told of what can't be read.
pub(super) fn extension(all: &mut Objects, a: &[i64]) -> Result<Option<i64>, Trouble> {
    let answer = all.needed(a[0])?;
    let Some(answers) = answers(&answer) else { return Ok(Some(0)) };
    if a[2] == 0 || a[3] == 0 {
        return stop("an answer about no certificate, which ends Android's process");
    }
    let (one, issuer) = (all.certificate(a[2])?, all.certificate(a[3])?);
    let Some(those) = extensions(answers, &one, &issuer) else { return Ok(Some(0)) };
    let name = all.bytes(a[1]).ok_or_else(|| null(None))?;
    let name = std::str::from_utf8(&name).ok().and_then(numbers_of);
    match those.iter().find(|e| Some(&e.name) == name.as_ref()) {
        Some(e) => all.adds_bytes(e.value_written()),
        None => Ok(Some(0)),
    }
}
