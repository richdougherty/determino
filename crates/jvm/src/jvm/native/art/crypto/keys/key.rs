//! A key, and how each kind is read and written: as ASN.1, as its bytes alone, and as text.

use super::dsa::DsaKey;
use super::ec::{curve_read, point_read, EcKey};
use super::no_point;
use crate::jvm::native::art::crypto::errors::{says, wrong, Why, BAD_KEY, ELSE, NO_CURVE, PARSING};
use crate::jvm::Trouble;
use determino_base::crypto::curves::{self, Curve};
use determino_base::crypto::der::{self, item, number, Reader, BITS, BYTES, NAME, NULL, SEQUENCE};
use determino_base::crypto::digests::Kind;
use determino_base::crypto::mldsa::{self, Set};
use determino_base::crypto::rsa::{self};
use serde::{Deserialize, Serialize};

/// What `EVP_PKEY_id` says.
pub(crate) const RSA: i64 = 6;
pub(crate) const EC: i64 = 408;
pub(crate) const X25519: i64 = 948;
pub(crate) const ED25519: i64 = 949;
pub(crate) const DSA: i64 = 116;

/// ML-DSA-44; the other two come after it.
pub(crate) const ML_DSA: i64 = 967;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Key {
    Rsa(rsa::Key),
    Ec(EcKey),
    /// The one that is kept, perhaps, and the one that is told.
    X25519(Option<[u8; 32]>, [u8; 32]),
    Ed25519(Option<[u8; 32]>, [u8; 32]),
    Dsa(DsaKey),
    /// By the number in its name: the seed of the one that is kept, perhaps, and the one that is told.
    MlDsa(usize, Option<[u8; 32]>, Vec<u8>),
    /// Of which only this much is known here: what is to be done with the one that is kept is asked of this object.
    JavasRsa(rsa::Key, i64),
    JavasEc(Curve, i64),
}

const OF_RSA: [u32; 7] = [1, 2, 840, 113549, 1, 1, 1];
const OF_EC: [u32; 6] = [1, 2, 840, 10045, 2, 1];
const OF_X25519: [u32; 4] = [1, 3, 101, 110];
const OF_ED25519: [u32; 4] = [1, 3, 101, 112];
pub(crate) const OF_DSA: [u32; 6] = [1, 2, 840, 10040, 4, 1];

/// ML-DSA-44, and the two after it.
const OF_ML_DSA: [u32; 9] = [2, 16, 840, 1, 101, 3, 4, 3, 17];

/// Which of ML-DSA's a key's number means, by the number in its name.
pub(crate) fn ml_dsa(number: i64) -> Option<usize> {
    (ML_DSA..ML_DSA + 3).contains(&number).then(|| mldsa::SETS[(number - ML_DSA) as usize].0)
}

fn place_of(set: usize) -> usize {
    mldsa::SETS.iter().position(|s| s.0 == set).expect("one of them")
}

fn name_of(set: usize) -> Vec<u8> {
    let mut name = OF_ML_DSA;
    name[8] += place_of(set) as u32;
    der::name(&name)
}

/// Which kind of key has this name.
fn number_of(name: &[u8]) -> Option<i64> {
    let all: [(&[u32], i64); 5] =
        [(&OF_RSA, RSA), (&OF_EC, EC), (&OF_X25519, X25519), (&OF_ED25519, ED25519), (&OF_DSA, DSA)];
    if let Some(set) = mldsa::SETS.iter().find(|s| name_of(s.0)[2..] == *name) {
        return Some(ML_DSA + place_of(set.0) as i64);
    }
    all.iter().find(|a| name_is(name, a.0)).map(|a| a.1)
}

/// The key, or this for what is wrong with it.
pub(crate) fn or_says(key: Result<Key, Why>, text: &str) -> Result<Key, Trouble> {
    key.map_err(|e| if let ("", 1..) = (e.0, e.1.len()) { wrong("", e.1, PARSING) } else { says(PARSING, text) })
}

pub(crate) fn name_is(bytes: &[u8], numbers: &[u32]) -> bool {
    der::name(numbers)[2..] == *bytes
}

pub(crate) fn bytes32(b: &[u8]) -> Option<[u8; 32]> {
    b.try_into().ok()
}

impl Key {
    pub(crate) fn number(&self) -> i64 {
        match self {
            Key::Rsa(_) | Key::JavasRsa(..) => RSA,
            Key::Ec(_) | Key::JavasEc(..) => EC,
            Key::X25519(..) => X25519,
            Key::Ed25519(..) => ED25519,
            Key::Dsa(_) => DSA,
            Key::MlDsa(set, ..) => ML_DSA + place_of(*set) as i64,
        }
    }

    pub(crate) fn rsa(&self, class: &'static str) -> Result<&rsa::Key, Trouble> {
        match self {
            Key::Rsa(k) | Key::JavasRsa(k, _) => Ok(k),
            _ => Err(wrong("EVP", "EXPECTING_AN_RSA_KEY", class)),
        }
    }

    pub(crate) fn ec(&self, class: &'static str) -> Result<&EcKey, Trouble> {
        match self {
            Key::Ec(k) => Ok(k),
            Key::JavasEc(..) => Err(no_point()),
            _ => Err(wrong("EVP", "EXPECTING_A_EC_KEY", class)),
        }
    }

    /// From SubjectPublicKeyInfo (RFC 5280), if it is one of these.
    pub(crate) fn read_public(all: &mut Reader, of: &dyn Fn(i64) -> bool) -> Result<Key, Why> {
        let (bad, other) = (BAD_KEY, ("EVP", "UNSUPPORTED_ALGORITHM"));
        let mut info = all.takes(SEQUENCE).ok_or(bad)?;
        let mut which = info.takes(SEQUENCE).ok_or(bad)?;
        let name = which.takes(NAME).ok_or(bad)?.0;
        let held = info.takes(BITS).filter(|_| info.is_done()).ok_or(bad)?.0;
        let number = number_of(name).filter(|n| of(*n)).ok_or(other)?;
        let held = held.strip_prefix(&[0]).ok_or(bad)?;
        let plain = || bytes32(held).filter(|_| which.is_done()).ok_or(bad);
        Ok(match number {
            X25519 => Key::X25519(None, plain()?),
            ED25519 => Key::Ed25519(None, plain()?),
            RSA => {
                which.takes(NULL).filter(|n| n.is_done() && which.is_done()).ok_or(bad)?;
                Key::Rsa(rsa::Key::read_or_why(held, false)?)
            }
            EC => {
                let name = which.takes(NAME).ok_or(("EC", "DECODE_ERROR"))?.0;
                let curve = Curve::by_oid(name).ok_or(other)?;
                which.is_done().then_some(()).ok_or(bad)?;
                let point = point_read(&curve, held)?;
                Key::Ec(EcKey { curve, point, secret: None, alone: false })
            }
            DSA => Key::Dsa(DsaKey::read(&mut which, &mut Reader(held), false)?),
            _ => {
                let set = ml_dsa(number).filter(|_| which.is_done()).ok_or(bad)?;
                Key::told_ml_dsa(set, held).ok_or(bad)?
            }
        })
    }

    /// From PrivateKeyInfo (RFC 5208).
    pub(crate) fn read_secret(all: &mut Reader, of: &dyn Fn(i64) -> bool) -> Result<Key, Why> {
        let (bad, other) = (BAD_KEY, ("EVP", "UNSUPPORTED_ALGORITHM"));
        let mut info = all.takes(SEQUENCE).ok_or(bad)?;
        if info.small().ok_or(bad)? != 0 {
            return Err(bad);
        }
        let mut which = info.takes(SEQUENCE).ok_or(bad)?;
        let name = which.takes(NAME).ok_or(bad)?.0;
        let mut held = info.takes(BYTES).ok_or(bad)?;
        let number = number_of(name).filter(|n| of(*n)).ok_or(other)?;
        let mut plain = || {
            let held = held.takes(BYTES).filter(|_| held.is_done() && which.is_done());
            held.and_then(|h| bytes32(h.0)).ok_or(bad)
        };
        Ok(match number {
            X25519 => Key::secret_x25519(plain()?),
            ED25519 => Key::secret_ed25519(plain()?),
            RSA => {
                which.takes(NULL).filter(|n| n.is_done() && which.is_done()).ok_or(bad)?;
                Key::Rsa(rsa::Key::read_or_why(held.0, true)?)
            }
            EC => {
                let curve = curve_read(&mut which).map_err(|e| if e == NO_CURVE { other } else { e })?;
                which.is_done().then_some(()).ok_or(bad)?;
                let key = EcKey::read(&mut held, Some(curve))?;
                Key::Ec(if held.is_done() { key } else { return Err(bad) })
            }
            DSA => Key::Dsa(DsaKey::read(&mut which, &mut held, true)?),
            _ => {
                let set = ml_dsa(number).filter(|_| which.is_done()).ok_or(bad)?;
                // The seed alone; other ways to write such a key aren't read.
                let seed = held.takes(0x80).ok_or(("EVP", "PRIVATE_KEY_WAS_NOT_SEED"))?;
                Key::secret_ml_dsa(set, seed.0).filter(|_| held.is_done()).ok_or(bad)?
            }
        })
    }

    /// One of its own kind (`RSA PRIVATE KEY`, `EC PRIVATE KEY`, `DSA PRIVATE KEY`), or else as the one above, but of that kind.
    pub(crate) fn read_old(number: i64, bytes: &[u8]) -> Result<Key, Why> {
        let first = Reader(bytes).any().map_or(&[][..], |f| f.2);
        let old = match number {
            RSA => rsa::Key::read_or_why(first, true).map(Key::Rsa),
            DSA => DsaKey::read_old(&mut Reader(bytes)).map(Key::Dsa).ok_or(BAD_KEY),
            _ => EcKey::read(&mut Reader(bytes), None).map(Key::Ec),
        };
        old.or_else(|_| Key::read_secret(&mut Reader(bytes), &|_| true)).and_then(|k| match k.number() == number {
            true => Ok(k),
            false => Err(("EVP", "DIFFERENT_KEY_TYPES")),
        })
    }

    /// Whether this signature is right: for RSA with the digest in it, or with PSS and a salt as long as the digest.
    pub(crate) fn verified(&self, kind: Option<Kind>, pss: bool, text: &[u8], signature: &[u8]) -> Result<(), Why> {
        let digest = kind.map_or(vec![], |k| k.of(text));
        match (self, kind) {
            (Key::Rsa(k), Some(kind)) if pss => {
                k.verified_pss(&digest, [kind; 2], -1, signature).map_err(|e| ("RSA", e))
            }
            (Key::Rsa(k), Some(kind)) => k.verified(kind, &digest, signature).map_err(|e| ("RSA", e)),
            (Key::Ec(k), _) => k.verified(&digest, signature),
            (k, None) if k.is_whole() && k.verifies_whole(text, &[], signature) => Ok(()),
            (Key::Dsa(_), _) => Err(("EVP", "UNSUPPORTED_ALGORITHM")),
            _ => Err(("EVP", "INVALID_SIGNATURE")),
        }
    }

    pub(crate) fn verifies_whole(&self, text: &[u8], of: &[u8], signature: &[u8]) -> bool {
        match self {
            Key::Ed25519(_, k) => curves::ed25519_verifies(k, text, signature),
            Key::MlDsa(set, _, k) => Set::by_number(*set).verifies(k, text, of, signature),
            _ => unreachable!("no whole one"),
        }
    }

    pub(crate) fn secret_x25519(secret: [u8; 32]) -> Key {
        Key::X25519(Some(secret), curves::x25519_public(&secret))
    }

    pub(crate) fn secret_ed25519(seed: [u8; 32]) -> Key {
        Key::Ed25519(Some(seed), curves::ed25519_public(&seed))
    }

    pub(crate) fn told_ml_dsa(set: usize, all: &[u8]) -> Option<Key> {
        (all.len() == Set::by_number(set).public_size()).then(|| Key::MlDsa(set, None, all.to_vec()))
    }

    pub(crate) fn secret_ml_dsa(set: usize, seed: &[u8]) -> Option<Key> {
        let seed = bytes32(seed)?;
        Some(Key::MlDsa(set, Some(seed), Set::by_number(set).public(&seed)))
    }

    /// One that signs and verifies a text at once, with no digest of its own before: what it is called here.
    pub(crate) fn is_whole(&self) -> bool {
        matches!(self, Key::Ed25519(..) | Key::MlDsa(..))
    }

    pub(crate) fn written_public(&self) -> Result<Vec<u8>, Trouble> {
        let info = |which: &[u8], held: &[u8]| item(SEQUENCE, &[&item(SEQUENCE, &[which]), &item(BITS, &[&[0], held])]);
        Ok(match self {
            Key::Rsa(k) | Key::JavasRsa(k, _) => {
                let held = k.written(false).ok_or_else(|| wrong("RSA", "VALUE_MISSING", ELSE))?;
                info(&[der::name(&OF_RSA), item(NULL, &[])].concat(), &held)
            }
            Key::Ec(k) => {
                let named = k.curve.oid().ok_or_else(|| wrong("EC", "UNKNOWN_GROUP", ELSE))?;
                info(&[der::name(&OF_EC), named].concat(), &k.curve.written(&k.point))
            }
            Key::JavasEc(..) => return Err(no_point()),
            Key::X25519(_, k) => info(&der::name(&OF_X25519), k),
            Key::Ed25519(_, k) => info(&der::name(&OF_ED25519), k),
            Key::Dsa(k) => info(&k.which(), &number(&k.public)),
            Key::MlDsa(set, _, k) => info(&name_of(*set), k),
        })
    }

    pub(crate) fn written_secret(&self) -> Result<Vec<u8>, Trouble> {
        let info = |which: &[u8], held: &[u8]| {
            item(SEQUENCE, &[&number(&[]), &item(SEQUENCE, &[which]), &item(BYTES, &[held])])
        };
        let plain = |which: &[u32], k: &Option<[u8; 32]>| {
            let k = k.ok_or_else(|| wrong("EVP", "NOT_A_PRIVATE_KEY", ELSE))?;
            Ok(info(&der::name(which), &item(BYTES, &[&k])))
        };
        match self {
            Key::JavasEc(..) => Err(wrong("EC", "passed a null parameter", ELSE)),
            Key::Rsa(k) | Key::JavasRsa(k, _) => {
                // The first number that is missing says so.
                let held = k.written(true).ok_or_else(|| wrong("RSA", "VALUE_MISSING", ELSE))?;
                Ok(info(&[der::name(&OF_RSA), item(NULL, &[])].concat(), &held))
            }
            Key::Ec(k) => {
                let named = k.curve.oid().ok_or_else(|| wrong("EC", "UNKNOWN_GROUP", ELSE))?;
                let held = k.written(false, !k.alone).ok_or_else(|| wrong("EC", "passed a null parameter", ELSE))?;
                Ok(info(&[der::name(&OF_EC), named].concat(), &held))
            }
            Key::X25519(k, _) => plain(&OF_X25519, k),
            Key::Ed25519(k, _) => plain(&OF_ED25519, k),
            Key::Dsa(k) => {
                let secret = k.secret.as_ref().ok_or_else(|| wrong("EVP", "MISSING_PARAMETERS", ELSE))?;
                Ok(info(&k.which(), &number(secret)))
            }
            Key::MlDsa(set, seed, _) => {
                let seed = seed.ok_or_else(|| wrong("EVP", "NOT_A_PRIVATE_KEY", ELSE))?;
                Ok(info(&name_of(*set), &item(0x80, &[&seed])))
            }
        }
    }

    pub(crate) fn is_same(&self, other: &Key) -> i64 {
        let same = match (self, other) {
            (Key::Rsa(a) | Key::JavasRsa(a, _), Key::Rsa(b) | Key::JavasRsa(b, _)) => a.n == b.n && a.e == b.e,
            (Key::Ec(a), Key::Ec(b)) => a.curve == b.curve && a.point == b.point,
            (Key::X25519(_, a), Key::X25519(_, b)) | (Key::Ed25519(_, a), Key::Ed25519(_, b)) => a == b,
            (Key::Dsa(a), Key::Dsa(b)) => a.parameters == b.parameters && a.public == b.public,
            (Key::MlDsa(a, _, x), Key::MlDsa(b, _, y)) => a == b && x == y,
            _ => false,
        };
        same as i64
    }
}
