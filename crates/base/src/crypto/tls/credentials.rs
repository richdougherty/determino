//! Who a side is: its certificates, which are only skimmed for what TLS needs of them, and the key that goes with them.

use super::errors::{Errors, Told};
use super::records::{with2, Bytes};
use super::signatures::{Private, Public};
use super::told;
use crate::crypto::der::{open, Reader, BITS, BYTES, NAME, NUMBER, SEQUENCE};
use serde::{Deserialize, Serialize};

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Credential {
    /// Its own first.
    pub certificates: Vec<Vec<u8>>,
    pub public: Option<Public>,
    pub private: Option<Private>,
    pub scts: Option<Vec<u8>>,
    pub ocsp: Option<Vec<u8>>,
}

/// What a key may be used for, by the bit's place.
pub const SIGNS: usize = 0;
pub const ENCIPHERS_KEYS: usize = 2;

fn bad(line: u32) -> Told {
    told!("CANNOT_PARSE_LEAF_CERT", "ssl_cert", line)
}

/// What stands in a certificate from its key on.
fn from_key(certificate: &[u8]) -> Option<Reader<'_>> {
    let mut all = Reader(certificate);
    let mut inner = all.takes(SEQUENCE).filter(|_| all.is_done())?.takes(SEQUENCE)?;
    if inner.is_next(open(0, true)) {
        inner.any()?;
    }
    inner.takes(NUMBER)?;
    (0..4).try_for_each(|_| inner.takes(SEQUENCE).map(|_| ()))?;
    Some(inner)
}

/// If it can't be read, all that the library tells but the last goes to the errors.
pub fn public_of(certificate: &[u8], errors: &mut Errors) -> Result<Public, Told> {
    let key = from_key(certificate).filter(|r| r.is_next(SEQUENCE)).and_then(|mut r| r.any());
    Public::read(key.ok_or_else(|| bad(305))?.2).map_err(|mut all| {
        let last = all.pop().expect("at least one");
        all.into_iter().for_each(|told| errors.adds(told));
        last
    })
}

pub fn may_be_used(certificate: &[u8], bit: usize) -> Result<(), Told> {
    let extensions = || {
        let mut r = from_key(certificate)?;
        r.takes(SEQUENCE)?;
        for n in [1, 2] {
            if r.is_next(open(n, false)) {
                r.any()?;
            }
        }
        if r.is_next(open(3, true)) {
            r.any().map(|e| Some(e.1))
        } else {
            Some(None)
        }
    };
    let Some(mut outer) = extensions().ok_or_else(|| bad(349))? else { return Ok(()) };
    let mut all = outer.takes(SEQUENCE).ok_or_else(|| bad(359))?;
    while !all.is_done() {
        let mut one = || {
            let mut one = all.takes(SEQUENCE)?;
            let name = one.takes(NAME)?;
            if one.is_next(1) {
                one.any()?;
            }
            Some((name.0, one.takes(BYTES).filter(|_| one.is_done())?))
        };
        let (name, mut held) = one().ok_or_else(|| bad(371))?;
        if name != [0x55, 0x1d, 0x0f] {
            continue;
        }
        let bits = held.takes(BITS).filter(|_| held.is_done()).ok_or_else(|| bad(385))?.0;
        let is_right = match bits {
            [0] => true,
            [left @ 0..=7, .., last] => last & ((1u16 << left) - 1) as u8 == 0,
            _ => false,
        };
        if !is_right {
            return Err(bad(392));
        }
        let has = bits[1..].get(bit / 8).is_some_and(|b| b << (bit % 8) & 0x80 != 0);
        return if has { Ok(()) } else { Err(told!("KEY_USAGE_BIT_INCORRECT", "ssl_cert", 397)) };
    }
    Ok(())
}

/// Whether all of it are entries that aren't empty.
pub fn is_sct_list(list: &[u8]) -> bool {
    let mut r = Bytes(list);
    let Some(mut all) = r.with2().filter(|all| r.is_done() && !all.is_done()) else { return false };
    while !all.is_done() {
        if all.with2().is_none_or(|one| one.is_done()) {
            return false;
        }
    }
    true
}

impl Credential {
    pub fn is_whole(&self) -> bool {
        !self.certificates.is_empty() && self.public.is_some() && self.private.is_some()
    }

    /// In place of what was there before, which goes even if this fails.
    pub fn sets(&mut self, certificates: Vec<Vec<u8>>, key: Private, errors: &mut Errors) -> bool {
        let sets = self.sets_or(certificates, key, errors);
        sets.map_err(|told| errors.adds(told)).is_ok()
    }

    fn sets_or(&mut self, certificates: Vec<Vec<u8>>, key: Private, errors: &mut Errors) -> Result<(), Told> {
        (self.certificates, self.public, self.private) = (vec![], None, None);
        let Some(first) = certificates.first() else {
            return Err(told!("passed a null parameter", "ssl_cert", 89));
        };
        let public = public_of(first, errors)?;
        if matches!(public, Public::Ec(..)) {
            may_be_used(first, SIGNS).map_err(|told| {
                errors.adds(told);
                told!("UNKNOWN_CERTIFICATE_TYPE", "ssl_credential", 266)
            })?;
        }
        let goes = public.goes_with(&key);
        let is_same = public.number() == key.number();
        (self.certificates, self.public) = (certificates, Some(public));
        if !goes {
            let x509 = (11, "X.509 certificate routines");
            let (reason, line) =
                if is_same { ((116, "KEY_VALUES_MISMATCH"), 324) } else { ((115, "KEY_TYPE_MISMATCH"), 322) };
            let told = Told::of(x509, reason, "", line);
            return Err(Told { file: "external/boringssl/src/ssl/ssl_cert.cc".into(), ..told });
        }
        self.private = Some(key);
        Ok(())
    }
}

/// A chain as TLS 1.2 sends it, and the first one's key.
pub type Chain = (Vec<Vec<u8>>, Option<Public>);

/// The reason if it is told, in every case with the same alert.
pub fn chain(r: &mut Bytes, errors: &mut Errors) -> Result<Chain, Told> {
    let mut all = r.with3().ok_or_else(|| told!("DECODE_ERROR", "ssl_cert", 138))?;
    let (mut chain, mut key) = (vec![], None);
    while !all.is_done() {
        let one = all.with3().filter(|one| !one.is_done());
        let one = one.ok_or_else(|| told!("CERT_LENGTH_MISMATCH", "ssl_cert", 158))?.0;
        if chain.is_empty() {
            key = Some(public_of(one, errors)?);
        }
        chain.push(one.to_vec());
    }
    Ok((chain, key))
}

/// Names of who may have signed a certificate.
pub fn names(r: &mut Bytes, errors: &mut Errors) -> Option<Vec<Vec<u8>>> {
    let Some(mut all) = r.with2() else {
        errors.adds(told!("LENGTH_MISMATCH", "ssl_cert", 422));
        return None;
    };
    let mut names = vec![];
    while !all.is_done() {
        let Some(one) = all.with2() else {
            errors.adds(told!("CA_DN_TOO_LONG", "ssl_cert", 430));
            return None;
        };
        names.push(one.0.to_vec());
    }
    Some(names)
}

pub fn names_written(names: &[Vec<u8>]) -> Vec<u8> {
    with2(&names.iter().flat_map(|n| with2(n)).collect::<Vec<u8>>())
}
