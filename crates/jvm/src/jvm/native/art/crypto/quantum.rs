//! What BoringSSL has of its own behind Android's library beside keys as such: HPKE, SLH-DSA, and the public keys that come of
//! the seeds of ML-KEM, ML-DSA and X-Wing.
//!
//! Each method here is one of `NativeCrypto`'s, under its name; its arguments come as those of [`super::keys`].

use super::ciphers;
use super::errors::{gone, null, says, wrong, ARGUMENT, ELSE};
use super::{part, Objects, Thing};
use crate::jvm::Trouble;
use determino_base::crypto::digests::Stream;
use determino_base::crypto::hpke::{Agrees, Side, MOST};
use determino_base::crypto::{mldsa, mlkem, slhdsa};
use serde::{Deserialize, Serialize};

#[allow(non_camel_case_types, clippy::upper_case_acronyms)]
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Quantum {
    MLDSA44_public_key_from_seed,
    MLDSA65_public_key_from_seed,
    MLDSA87_public_key_from_seed,
    MLKEM768_public_key_from_seed,
    MLKEM1024_public_key_from_seed,
    XWING_public_key_from_seed,
    SLHDSA_SHA2_128S_generate_key,
    SLHDSA_SHA2_128S_sign,
    SLHDSA_SHA2_128S_prehash_sign,
    SLHDSA_SHA2_128S_verify,
    SLHDSA_SHA2_128S_prehash_verify,
    EVP_HPKE_CTX_setup_base_mode_recipient,
    EVP_HPKE_CTX_setup_base_mode_sender,
    EVP_HPKE_CTX_setup_base_mode_sender_with_seed_for_testing,
    EVP_HPKE_CTX_seal,
    EVP_HPKE_CTX_open,
    EVP_HPKE_CTX_export,
}

/// The name of SHA-384 as it stands before a digest that is signed; the only one that goes here.
const SHA384: [u8; 11] = [6, 9, 0x60, 0x86, 0x48, 1, 0x65, 3, 4, 2, 2];

fn bad_size(what: &str, size: usize) -> Trouble {
    says(ARGUMENT, &format!("{what} length != {size}"))
}

/// A text of SLH-DSA's, or a digest: with what stands before it.
fn signed(text: &[u8], kind: Option<i64>) -> Option<[&[u8]; 3]> {
    const OF_SHA384: i64 = 673;
    match kind {
        None => Some([&[0, 0], &[], text]),
        Some(OF_SHA384) if text.len() == 48 => Some([&[1, 0], &SHA384, text]),
        Some(_) => None,
    }
}

impl Objects {
    fn side(&mut self, n: i64) -> Result<&mut Side, Trouble> {
        self.there(n)?;
        match self.things.get_mut(&n) {
            Some(Thing::Side(s, _)) => Ok(s),
            _ => Err(gone("a side of HPKE")),
        }
    }

    /// Which ways a side goes, by their numbers.
    fn ways(&mut self, a: &[i64]) -> Result<(Agrees, u16), Trouble> {
        let other = |what: &str| says(ARGUMENT, &format!("{what} is not supported"));
        let agrees = Agrees::by_number(a[0]).ok_or_else(|| other("KEM"))?;
        match (a[1], a[2]) {
            (1, 1..=3) => Ok((agrees, a[2] as u16)),
            (1, _) => Err(other("AEAD")),
            _ => Err(other("KDF")),
        }
    }

    fn adds_side(&mut self, side: Side, sent: Vec<u8>) -> Result<Option<i64>, Trouble> {
        Ok(Some(self.adds(Thing::Side(side, sent))))
    }

    fn named(&mut self, n: i64, name: &str) -> Result<Vec<u8>, Trouble> {
        self.bytes(n).ok_or_else(|| null(Some(&format!("{name} == null"))))
    }
}

impl Quantum {
    pub(super) fn named(name: &str) -> Option<Quantum> {
        use serde::de::value::{Error, StrDeserializer};
        Quantum::deserialize(StrDeserializer::<Error>::new(name)).ok()
    }

    /// Whether it wants something by chance, as in [`super::keys::Keys::draws`].
    pub(super) fn draws(self) -> bool {
        use Quantum::*;
        let signs = matches!(self, SLHDSA_SHA2_128S_sign | SLHDSA_SHA2_128S_prehash_sign);
        signs || matches!(self, SLHDSA_SHA2_128S_generate_key | EVP_HPKE_CTX_setup_base_mode_sender)
    }

    pub(super) fn goes(self, all: &mut Objects, a: &[i64]) -> Result<Option<i64>, Trouble> {
        use Quantum::*;
        let failed = |e| wrong("EVP", e, ELSE);
        let untold = || says(ELSE, "Unknown BoringSSL error");
        let mut random = Stream::new(&[]);
        let a = match a.split_last() {
            Some((seed, a)) if self.draws() => {
                random = Stream::new(&all.needed(*seed)?);
                a
            }
            _ => a,
        };
        match self {
            MLDSA44_public_key_from_seed | MLDSA65_public_key_from_seed | MLDSA87_public_key_from_seed => {
                let seed = all.needed(a[0])?;
                let seed: [u8; 32] = seed.try_into().map_err(|_| untold())?;
                let number = [44, 65, 87][self as usize - MLDSA44_public_key_from_seed as usize];
                all.adds_bytes(mldsa::Set::by_number(number).public(&seed))
            }
            MLKEM768_public_key_from_seed | MLKEM1024_public_key_from_seed => {
                let seed = all.needed(a[0])?;
                if seed.len() != 64 {
                    return Err(bad_size("privateKeySeed", 64));
                }
                all.adds_bytes(mlkem::public(if self == MLKEM768_public_key_from_seed { 3 } else { 4 }, &seed))
            }
            XWING_public_key_from_seed => {
                let seed = all.needed(a[0])?;
                if seed.len() != 32 {
                    return Err(bad_size("privateKeySeed", 32));
                }
                all.adds_bytes(mlkem::wing_public(&seed))
            }
            SLHDSA_SHA2_128S_generate_key => {
                let (public, secret) = (all.needed(a[0])?, all.needed(a[1])?);
                if public.len() != slhdsa::PUBLIC {
                    return Err(bad_size("Output public key array", slhdsa::PUBLIC));
                }
                if secret.len() != slhdsa::SECRET {
                    return Err(bad_size("Output private key array", slhdsa::SECRET));
                }
                let key = slhdsa::key(&random.takes(48));
                all.adds_parts(vec![Some(key[32..].to_vec()), Some(key)])
            }
            SLHDSA_SHA2_128S_sign | SLHDSA_SHA2_128S_prehash_sign => {
                let is_plain = self == SLHDSA_SHA2_128S_sign;
                let key = all.needed(a[if is_plain { 2 } else { 3 }])?;
                if key.len() != slhdsa::SECRET {
                    return Err(bad_size("Private key array", slhdsa::SECRET));
                }
                let text = all.needed(a[0])?;
                let text = signed(part(&text, 0, a[1], "dataLen")?, (!is_plain).then_some(a[2])).ok_or_else(untold)?;
                all.adds_bytes(slhdsa::signs(&key, &text, &random.takes(16)))
            }
            SLHDSA_SHA2_128S_verify | SLHDSA_SHA2_128S_prehash_verify => {
                let is_plain = self == SLHDSA_SHA2_128S_verify;
                let key = all.needed(a[if is_plain { 3 } else { 4 }])?;
                if key.len() != slhdsa::PUBLIC {
                    return Err(bad_size("Public key array", slhdsa::PUBLIC));
                }
                let text = all.needed(a[0])?;
                let text = part(&text, 0, a[1], "dataLen")?;
                let signature = all.needed(a[2])?;
                let text = signed(text, (!is_plain).then(|| a[3]));
                Ok(Some(text.is_some_and(|t| slhdsa::verifies(&key, &t, &signature)) as i64))
            }
            EVP_HPKE_CTX_setup_base_mode_recipient => {
                let (agrees, sealed) = all.ways(a)?;
                let secret = all.named(a[3], "privateKeyArray")?;
                let sent = all.named(a[4], "encArray")?;
                let info = all.bytes(a[5]).unwrap_or_default();
                let side = Side::receiver(agrees, sealed, &secret, &sent, &info).map_err(failed)?;
                all.adds_side(side, vec![])
            }
            EVP_HPKE_CTX_setup_base_mode_sender => {
                let (agrees, sealed) = all.ways(a)?;
                let public = all.named(a[3], "publicKeyArray")?;
                let info = all.bytes(a[4]).unwrap_or_default();
                let seed = random.takes(agrees.seed());
                let (side, sent) = Side::sender(agrees, sealed, &public, &info, &seed).map_err(failed)?;
                all.adds_side(side, sent)
            }
            EVP_HPKE_CTX_setup_base_mode_sender_with_seed_for_testing => {
                let (agrees, sealed) = all.ways(a)?;
                let public = all.named(a[3], "publicKeyArray or seedArray")?;
                let seed = all.named(a[5], "publicKeyArray or seedArray")?;
                let info = all.bytes(a[4]).unwrap_or_default();
                let (side, sent) = Side::sender(agrees, sealed, &public, &info, &seed).map_err(failed)?;
                all.adds_side(side, sent)
            }
            EVP_HPKE_CTX_seal | EVP_HPKE_CTX_open => {
                all.there(a[0])?;
                let sends = self == EVP_HPKE_CTX_seal;
                let text = all.named(a[1], if sends { "plaintextArray" } else { "ciphertextArray" })?;
                let beside = all.bytes(a[2]).unwrap_or_default();
                let side = all.side(a[0])?;
                if side.sends != sends {
                    return Err(failed("function should not have been called"));
                }
                let made = match sends {
                    true => side.seals(&beside, &text),
                    false => side.opens(&beside, &text).ok_or_else(|| ciphers::wrong("BAD_DECRYPT"))?,
                };
                all.adds_bytes(made)
            }
            EVP_HPKE_CTX_export => {
                all.there(a[0])?;
                let context = all.bytes(a[1]).unwrap_or_default();
                if a[2] < 0 {
                    let what = "a length below 0 for HPKE on Android, which ends the process, isn't modelled";
                    return Err(crate::guest::Stop(what.into()).into());
                }
                if a[2] as usize > MOST {
                    return Err(super::errors::fails(ELSE, 31 << 24 | 100, "HKDF functions", "OUTPUT_TOO_LARGE"));
                }
                let made = all.side(a[0])?.exports(&context, a[2] as usize);
                all.adds_bytes(made)
            }
        }
    }
}
