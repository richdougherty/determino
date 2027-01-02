//! HPKE (RFC 9180) in its base mode, with the ways to agree on a secret that Android's library has: X25519, ML-KEM and
//! X-Wing.

use crate::crypto::ciphers::{Sealed, TAG};
use crate::crypto::curves::{x25519, x25519_public};
use crate::crypto::digests::{hmac, Kind};
use crate::crypto::mlkem;
use serde::{Deserialize, Serialize};

/// How two agree on a secret.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Agrees {
    X25519,
    MlKem768,
    MlKem1024,
    XWing,
}

/// What is wrong, as the library names it.
pub type Wrong = &'static str;
const DECODES: Wrong = "DECODE_ERROR";
const PEER: Wrong = "INVALID_PEER_KEY";
const INSIDE: Wrong = "internal error";

impl Agrees {
    pub fn by_number(n: i64) -> Option<Agrees> {
        [Agrees::X25519, Agrees::MlKem768, Agrees::MlKem1024, Agrees::XWing]
            .into_iter()
            .find(|a| a.number() as i64 == n)
    }

    fn number(self) -> u16 {
        match self {
            Agrees::X25519 => 0x20,
            Agrees::MlKem768 => 0x41,
            Agrees::MlKem1024 => 0x42,
            Agrees::XWing => 0x647a,
        }
    }

    /// How many bytes by chance a sender wants.
    pub fn seed(self) -> usize {
        if self == Agrees::XWing {
            64
        } else {
            32
        }
    }

    /// How many polynomials, for ML-KEM.
    fn size(self) -> usize {
        if self == Agrees::MlKem1024 {
            4
        } else {
            3
        }
    }

    /// The secret, and what is sent.
    fn sends(self, public: &[u8], seed: &[u8]) -> Result<(Vec<u8>, Vec<u8>), Wrong> {
        if seed.len() != self.seed() {
            return Err(DECODES);
        }
        match self {
            Agrees::X25519 => {
                let seed = seed.try_into().expect("32");
                let sent = x25519_public(seed);
                let common = public.try_into().ok().and_then(|p| x25519(seed, p)).ok_or(PEER)?;
                Ok((self.drawn(&common, &[&sent, public]), sent.to_vec()))
            }
            Agrees::XWing if public.len() != mlkem::WING_PUBLIC => Err(DECODES),
            Agrees::XWing => mlkem::wing_agrees(public, seed).ok_or(INSIDE),
            _ if !mlkem::is_public(self.size(), public) => Err(DECODES),
            Agrees::MlKem768 | Agrees::MlKem1024 => Ok(mlkem::agrees(self.size(), public, seed)),
        }
    }

    fn receives(self, secret: &[u8], sent: &[u8]) -> Result<Vec<u8>, Wrong> {
        if secret.len() != if matches!(self, Agrees::MlKem768 | Agrees::MlKem1024) { 64 } else { 32 } {
            return Err(DECODES);
        }
        match self {
            Agrees::X25519 => {
                let secret = secret.try_into().expect("32");
                let common = sent.try_into().ok().and_then(|s| x25519(secret, s)).ok_or(PEER)?;
                Ok(self.drawn(&common, &[sent, &x25519_public(secret)]))
            }
            Agrees::XWing if sent.len() != mlkem::WING_SENT => Err(DECODES),
            Agrees::XWing => mlkem::wing_opens(secret, sent).ok_or(INSIDE),
            _ if sent.len() != mlkem::sent_size(self.size()) => Err(INSIDE),
            Agrees::MlKem768 | Agrees::MlKem1024 => Ok(mlkem::opens(self.size(), secret, sent)),
        }
    }

    fn drawn(self, common: &[u8], beside: &[&[u8]]) -> Vec<u8> {
        let names = [&b"KEM"[..], &self.number().to_be_bytes()].concat();
        expanded(&extracted(&[], &names, "eae_prk", common), &names, "shared_secret", &beside.concat(), 32)
    }
}

/// HKDF's two steps (RFC 5869), with HPKE's names before what goes in.
fn extracted(salt: &[u8], names: &[u8], name: &str, text: &[u8]) -> Vec<u8> {
    hmac(Kind::Sha256, salt, &[b"HPKE-v1", names, name.as_bytes(), text])
}

fn expanded(key: &[u8], names: &[u8], name: &str, text: &[u8], size: usize) -> Vec<u8> {
    let parts = [&(size as u16).to_be_bytes()[..], b"HPKE-v1", names, name.as_bytes(), text];
    let (mut out, mut last) = (vec![], vec![]);
    for n in 1..=size.div_ceil(32) {
        last = hmac(Kind::Sha256, key, &[&[&last[..]], &parts[..], &[&[n as u8]]].concat());
        out.extend(&last);
    }
    out.truncate(size);
    out
}

/// One side of a conversation that goes one way.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Side {
    names: Vec<u8>,
    pub sealed: u16,
    key: Vec<u8>,
    nonce: Vec<u8>,
    exports: Vec<u8>,
    next: u64,
    pub sends: bool,
}

/// The most that can be exported at once.
pub const MOST: usize = 255 * 32;

impl Side {
    fn new(agrees: Agrees, sealed: u16, secret: &[u8], info: &[u8], sends: bool) -> Side {
        let numbers = [agrees.number(), 1, sealed].map(u16::to_be_bytes).concat();
        let names = [&b"HPKE"[..], &numbers].concat();
        let context =
            [&[0][..], &extracted(&[], &names, "psk_id_hash", &[])[..], &extracted(&[], &names, "info_hash", info)];
        let (context, secret) = (context.concat(), extracted(secret, &names, "secret", &[]));
        let part = |name, size| expanded(&secret, &names, name, &context, size);
        let (key, nonce, exports) =
            (part("key", if sealed == 1 { 16 } else { 32 }), part("base_nonce", 12), part("exp", 32));
        Side { sealed, key, nonce, exports, next: 0, sends, names }
    }

    /// `sealed`: 1 and 2 for AES-GCM with 128 and 256 bits, 3 for ChaCha20 with Poly1305. Also what is to be sent.
    pub fn sender(a: Agrees, sealed: u16, to: &[u8], info: &[u8], seed: &[u8]) -> Result<(Side, Vec<u8>), Wrong> {
        let (secret, sent) = a.sends(to, seed)?;
        Ok((Side::new(a, sealed, &secret, info, true), sent))
    }

    pub fn receiver(a: Agrees, sealed: u16, secret: &[u8], sent: &[u8], info: &[u8]) -> Result<Side, Wrong> {
        Ok(Side::new(a, sealed, &a.receives(secret, sent)?, info, false))
    }

    fn goes(&mut self, by: impl Fn(Sealed, &[u8], &[u8]) -> Option<Vec<u8>>) -> Option<Vec<u8>> {
        let mut nonce = self.nonce.clone();
        nonce[4..].iter_mut().zip(self.next.to_be_bytes()).for_each(|(n, b)| *n ^= b);
        let kind = if self.sealed == 3 { Sealed::ChaCha20Poly1305 } else { Sealed::AesGcm };
        let made = by(kind, &self.key, &nonce)?;
        self.next += 1;
        Some(made)
    }

    pub fn seals(&mut self, beside: &[u8], text: &[u8]) -> Vec<u8> {
        self.goes(|kind, key, nonce| kind.seals(TAG, key, nonce, beside, text)).expect("the sizes fit")
    }

    /// None for what the other side didn't send like this.
    pub fn opens(&mut self, beside: &[u8], all: &[u8]) -> Option<Vec<u8>> {
        self.goes(|kind, key, nonce| kind.opens(TAG, key, nonce, beside, all))
    }

    pub fn exports(&self, context: &[u8], size: usize) -> Vec<u8> {
        expanded(&self.exports, &self.names, "sec", context, size)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_one_side_seals_the_other_opens() {
        for (agrees, size) in
            [(Agrees::X25519, 32), (Agrees::MlKem768, 64), (Agrees::MlKem1024, 64), (Agrees::XWing, 32)]
        {
            let secret: Vec<u8> = (0..size).collect();
            let public = match agrees {
                Agrees::X25519 => x25519_public(&secret[..].try_into().expect("32")).to_vec(),
                Agrees::XWing => mlkem::wing_public(&secret),
                _ => mlkem::public(agrees.size(), &secret),
            };
            for sealed in 1..=3 {
                let seed = vec![5; agrees.seed()];
                let (mut one, sent) = Side::sender(agrees, sealed, &public, b"info", &seed).expect("a key");
                let mut other = Side::receiver(agrees, sealed, &secret, &sent, b"info").expect("a key");
                for text in ["first", "second"] {
                    let all = one.seals(b"beside", text.as_bytes());
                    assert_eq!(other.opens(b"", &all), None);
                    assert_eq!(other.opens(b"beside", &all).as_deref(), Some(text.as_bytes()));
                }
                assert_eq!(one.exports(b"for", 50), other.exports(b"for", 50));
            }
        }
    }
}
