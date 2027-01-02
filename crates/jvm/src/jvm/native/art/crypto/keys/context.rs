//! What a key is at work with, an `EVP_PKEY_CTX`: signing, enciphering, and with which padding.

use super::in_java::{Asked, ForJava};
use super::key::Key;
use crate::jvm::native::art::crypto::errors::{wrong, ELSE, PADDING, UNTOLD};
use crate::jvm::Trouble;
use determino_base::crypto::digests::{Kind, Stream};
use determino_base::crypto::rsa::{self, Padding};
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Way {
    Signs,
    Verifies,
    Enciphers,
    Deciphers,
}

/// What is to be done with a key, and how: an `EVP_PKEY_CTX`.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Context {
    pub(super) key: Key,
    pub(super) way: Way,
    pub(super) padding: i64,
    pub(super) kind: Option<Kind>,
    mask: Option<Kind>,
    salt: i32,
    /// Of OAEP, or what ML-DSA's signature is for.
    pub(super) label: Vec<u8>,
}

pub(crate) const PKCS1: i64 = 1;
pub(crate) const NO_PADDING: i64 = 3;
pub(crate) const OAEP: i64 = 4;
pub(crate) const PSS: i64 = 6;

impl Context {
    pub(crate) fn new(key: &Key, way: Way) -> Context {
        Context { key: key.clone(), way, padding: PKCS1, kind: None, mask: None, salt: -1, label: vec![] }
    }

    pub(crate) fn is_crypt(&self) -> bool {
        matches!(self.way, Way::Enciphers | Way::Deciphers)
    }

    /// Whether this may be set at all, and for what it is used.
    fn is_of_rsa(&self, fits: bool) -> Result<(), &'static str> {
        match self.key {
            Key::Rsa(_) | Key::JavasRsa(..) if fits => Ok(()),
            Key::Rsa(_) | Key::JavasRsa(..) => Err("INVALID_OPERATION"),
            Key::Ed25519(..) | Key::MlDsa(..) => Err("COMMAND_NOT_SUPPORTED"),
            _ => Err("OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE"),
        }
    }

    pub(crate) fn sets_padding(&mut self, padding: i64) -> Result<(), &'static str> {
        const ILLEGAL: &str = "ILLEGAL_OR_UNSUPPORTED_PADDING_MODE";
        self.is_of_rsa(true)?;
        match padding {
            NO_PADDING if self.kind.is_some() => return Err("INVALID_PADDING_MODE"),
            PSS if self.is_crypt() => return Err(ILLEGAL),
            OAEP if !self.is_crypt() => return Err(ILLEGAL),
            PKCS1 | NO_PADDING | PSS => {}
            OAEP => self.kind = self.kind.or(Some(Kind::Sha1)),
            _ => return Err(ILLEGAL),
        }
        self.padding = padding;
        Ok(())
    }

    pub(crate) fn sets_salt(&mut self, size: i64) -> Result<(), &'static str> {
        self.is_of_rsa(!self.is_crypt())?;
        if self.padding != PSS {
            return Err("INVALID_PSS_SALTLEN");
        }
        if size < -2 {
            return Err(UNTOLD);
        }
        self.salt = size as i32;
        Ok(())
    }

    pub(crate) fn sets_mask(&mut self, kind: Kind) -> Result<(), &'static str> {
        self.is_of_rsa(true)?;
        if !matches!(self.padding, PSS | OAEP) {
            return Err("INVALID_MGF1_MD");
        }
        self.mask = Some(kind);
        Ok(())
    }

    pub(crate) fn for_oaep(&self) -> Result<(), &'static str> {
        self.is_of_rsa(self.is_crypt())?;
        if self.padding == OAEP {
            Ok(())
        } else {
            Err("INVALID_PADDING_MODE")
        }
    }

    fn kinds(&self, kind: Kind) -> [Kind; 2] {
        [kind, self.mask.unwrap_or(kind)]
    }

    pub(crate) fn signs(&self, digest: &[u8], random: &mut Stream) -> Result<Vec<u8>, Trouble> {
        match &self.key {
            Key::Rsa(k) => {
                let kind = self.kind.expect("there from the beginning");
                let made = match self.padding {
                    PSS => k.signs_pss(digest, self.kinds(kind), self.salt, random),
                    _ => k.signs(kind, digest),
                };
                made.map_err(|e| wrong("RSA", e, ELSE))
            }
            Key::Ec(k) => k.signs(digest, random),
            Key::JavasRsa(..) | Key::JavasEc(..) => unreachable!("asked for before"),
            _ => Err(wrong("EVP", "OPERATION_NOT_SUPPORTED_FOR_THIS_KEYTYPE", ELSE)),
        }
    }

    /// To sign this, where the key is one of Java's.
    pub(crate) fn asks_to_sign(&self, digest: &[u8], random: &mut Stream) -> Result<Option<ForJava>, Trouble> {
        Ok(Some(match &self.key {
            Key::JavasRsa(k, at) => {
                let kind = self.kind.expect("there from the beginning");
                let (padding, text) = match self.padding {
                    PSS => {
                        let text = k.padded_pss(digest, self.kinds(kind), self.salt, random);
                        (NO_PADDING, text.map_err(|e| wrong("RSA", e, ELSE))?)
                    }
                    _ => (PKCS1, rsa::with_kind(kind, digest)),
                };
                ForJava::to_rsa(Asked::SignsRsa, (k, *at), padding, text, ELSE)
            }
            Key::JavasEc(curve, at) => ForJava::to_ec((curve, *at), digest),
            _ => return Ok(None),
        }))
    }

    pub(crate) fn verifies(&self, digest: &[u8], signature: &[u8]) -> bool {
        match (&self.key, self.kind) {
            (Key::Rsa(k) | Key::JavasRsa(k, _), Some(kind)) if self.padding == PSS => {
                k.verifies_pss(digest, self.kinds(kind), self.salt, signature)
            }
            (Key::Rsa(k) | Key::JavasRsa(k, _), Some(kind)) => k.verifies(kind, digest, signature),
            (Key::Ec(k), _) => k.verifies(digest, signature),
            _ => false,
        }
    }

    pub(crate) fn kinds_in_oaep(&self) -> [Kind; 2] {
        self.kinds(self.kind.unwrap_or(Kind::Sha1))
    }

    pub(crate) fn goes(&self, text: &[u8], random: &mut Stream) -> Result<Vec<u8>, Trouble> {
        let (Key::Rsa(k) | Key::JavasRsa(k, _)) = &self.key else { unreachable!("only for RSA") };
        let kinds = self.kinds_in_oaep();
        let padding = if self.padding == NO_PADDING { Padding::None } else { Padding::Pkcs1 };
        let made = match (self.way == Way::Enciphers, self.padding == OAEP) {
            (true, true) => k.enciphers_oaep(text, kinds, &self.label, random),
            (true, false) => k.enciphers(text, padding, random),
            (false, true) => k.deciphers_oaep(text, kinds, &self.label),
            (false, false) => k.deciphers(text, padding),
        };
        made.map_err(|e| wrong("RSA", e, PADDING))
    }
}
