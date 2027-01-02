//! A certificate, a list or one of its entries as the library keeps it, and who signed it.

use crate::jvm::native::art::crypto::errors::Why;
use crate::jvm::native::art::crypto::keys::{self, Key};
use crate::jvm::native::art::crypto::Thing;
use determino_base::crypto::der::Reader;
use determino_base::crypto::digests::{Kind, KINDS};
use determino_base::crypto::x509::{Algorithm, Certificate, Extension, List, Revoked, Signs, Value};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Of {
    Certificate,
    List,
    Revoked,
}

/// One of them as the library would write it.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Paper {
    pub(super) of: Of,
    pub(super) bytes: Vec<u8>,
    /// Whether the library has looked for an entry of a list, for which it sorts them.
    pub(super) is_sorted: bool,
    /// What has a number inside, by where it is.
    pub(super) inner: BTreeMap<i64, i64>,
}

impl Paper {
    pub(super) fn thing(of: Of, bytes: Vec<u8>) -> Thing {
        Thing::Paper(Paper { of, bytes, is_sorted: false, inner: BTreeMap::new() })
    }

    pub(super) fn certificate(&self) -> Certificate {
        Certificate::read(&mut Reader(&self.bytes)).expect("read before")
    }

    pub(super) fn list(&self) -> List {
        let mut list = List::read(&mut Reader(&self.bytes)).expect("read before");
        if self.is_sorted {
            list.sorts();
        }
        list
    }

    pub(super) fn revoked(&self) -> Revoked {
        Revoked::read(&self.bytes).expect("read before")
    }

    pub(super) fn extensions(&self) -> Vec<Extension> {
        let all = match self.of {
            Of::Certificate => self.certificate().extensions,
            Of::List => self.list().extensions,
            Of::Revoked => self.revoked().extensions,
        };
        all.unwrap_or_default()
    }
}

fn kind_of(name: &str) -> Kind {
    KINDS.iter().find(|k| k.0 == name).expect("one of those").1
}

/// Whether this key signed it, as it says it is signed.
pub(super) fn verified(
    within: &Algorithm,
    by: &Algorithm,
    signature: &Value,
    text: &[u8],
    key: &Key,
) -> Result<(), Why> {
    if within != by {
        return Err(("X509", "SIGNATURE_ALGORITHM_MISMATCH"));
    }
    if signature.left != 0 {
        return Err(("X509", "INVALID_BIT_STRING_BITS_LEFT"));
    }
    let signs = by.signs().ok_or(("ASN1", "UNKNOWN_SIGNATURE_ALGORITHM"))?;
    let (number, digest) = match signs {
        Signs::Rsa(d) => (keys::RSA, d),
        Signs::RsaPss => (keys::RSA, ""),
        Signs::Curve(d) => (keys::EC, d),
        Signs::Ed25519 => (keys::ED25519, ""),
        Signs::Dsa(d) => (keys::DSA, d),
        Signs::MlDsa(n) => (keys::ML_DSA + n, ""),
    };
    if key.number() != number {
        return Err(("ASN1", "WRONG_PUBLIC_KEY_TYPE"));
    }
    if matches!(digest, "md4" | "md5") {
        return Err(("ASN1", "DIGEST_AND_KEY_TYPE_NOT_SUPPORTED"));
    }
    let kind = match (signs, &by.parameter) {
        (Signs::RsaPss, Some(p)) if p.kind == 16 => Some(kind_of(by.pss().ok_or(("RSA", "BAD_ENCODING"))?)),
        (Signs::RsaPss, _) => return Err(("X509", "INVALID_PSS_PARAMETERS")),
        (Signs::Ed25519 | Signs::MlDsa(_), None) => None,
        (Signs::Ed25519 | Signs::MlDsa(_), _) => return Err(("X509", "INVALID_PARAMETER")),
        (_, Some(p)) if p.kind != 5 => return Err(("X509", "INVALID_PARAMETER")),
        _ => Some(kind_of(digest)),
    };
    key.verified(kind, signs == Signs::RsaPss, text, &signature.data)
}

/// The key that a certificate is about, if the library can read it.
pub(super) fn key_of(c: &Certificate) -> Option<Key> {
    Key::read_public(&mut Reader(&c.key_written()), &|_| true).ok()
}
