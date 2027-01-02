//! The ciphers of BoringSSL behind Android's `javax.crypto`, as its `EVP_CIPHER_CTX`, `EVP_AEAD_CTX` and `CMAC_CTX` go.

pub(super) use super::errors::fails;
use crate::jvm::Trouble;
use determino_base::crypto::ciphers::{Aes, Des, Rc4, Sealed};
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Way {
    /// A block by itself.
    Ecb,
    /// Each block with the one before.
    Cbc,
    /// A counter is enciphered, and covers what there is.
    Ctr,
    Gcm,
    Stream,
}

/// By number from 1 on: the name, the sizes of its key and of the vector it begins with, and its way.
const CIPHERS: [(&str, usize, usize, Way); 16] = [
    ("rc4", 16, 0, Way::Stream),
    ("des-cbc", 8, 8, Way::Cbc),
    ("des-ede-cbc", 16, 8, Way::Cbc),
    ("des-ede3-cbc", 24, 8, Way::Cbc),
    ("aes-128-ecb", 16, 0, Way::Ecb),
    ("aes-128-cbc", 16, 16, Way::Cbc),
    ("aes-128-ctr", 16, 16, Way::Ctr),
    ("aes-128-gcm", 16, 12, Way::Gcm),
    ("aes-192-ecb", 24, 0, Way::Ecb),
    ("aes-192-cbc", 24, 16, Way::Cbc),
    ("aes-192-ctr", 24, 16, Way::Ctr),
    ("aes-192-gcm", 24, 12, Way::Gcm),
    ("aes-256-ecb", 32, 0, Way::Ecb),
    ("aes-256-cbc", 32, 16, Way::Cbc),
    ("aes-256-ctr", 32, 16, Way::Ctr),
    ("aes-256-gcm", 32, 12, Way::Gcm),
];

/// 0 for a name that isn't known.
pub(super) fn named(name: &str) -> i64 {
    CIPHERS.iter().position(|c| c.0.eq_ignore_ascii_case(name)).map_or(0, |i| i as i64 + 1)
}

pub(super) fn vector_size(cipher: i64) -> i64 {
    CIPHERS[cipher as usize - 1].2 as i64
}

/// The errors of ciphers, and what Conscrypt throws for each.
pub(super) fn wrong(name: &str) -> Trouble {
    const SIZE: &str = "javax/crypto/IllegalBlockSizeException";
    const KEY: &str = "java/security/InvalidKeyException";
    const ELSE: &str = "java/lang/RuntimeException";
    let (class, number) = match name {
        "BAD_DECRYPT" => ("javax/crypto/BadPaddingException", 101),
        "BUFFER_TOO_SMALL" => ("javax/crypto/ShortBufferException", 103),
        "DATA_NOT_MULTIPLE_OF_BLOCK_LENGTH" => (SIZE, 106),
        "WRONG_FINAL_BLOCK_LENGTH" => (SIZE, 123),
        "INVALID_KEY_LENGTH" => (KEY, 110),
        "UNSUPPORTED_KEY_SIZE" => (KEY, 120),
        "INVALID_NONCE_SIZE" => (ELSE, 111),
        "UNSUPPORTED_NONCE_SIZE" => (ELSE, 121),
        "NO_CIPHER_SET" => (ELSE, 114),
        "TAG_TOO_LARGE" => (ELSE, 116),
        "UNSUPPORTED_TAG_SIZE" => (ELSE, 122),
        _ => unreachable!("{name} isn't an error of a cipher"),
    };
    fails(class, 0x1e00_0000 | number, "Cipher functions", name)
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Key {
    Aes(Aes),
    Des(Des),
    Rc4(Rc4),
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Cipher {
    /// Its number, 0 for none yet.
    which: usize,
    key_size: usize,
    key: Option<Key>,
    back: bool,
    no_padding: bool,
    /// The one it began with, and as it is now.
    vector: Vec<u8>,
    /// In what is enciphered for the counter: how many bytes of it are used.
    used: usize,
    cover: Vec<u8>,
    /// What doesn't fill a block yet.
    pub rest: Vec<u8>,
    /// Deciphered already, and perhaps the padding: known only at the end.
    pub last: Option<Vec<u8>>,
}

impl Cipher {
    fn way(&self) -> Way {
        CIPHERS[self.which - 1].3
    }

    /// 1 for those that take any number of bytes.
    pub fn block(&self) -> usize {
        match self.which {
            0 => 0,
            _ if matches!(self.way(), Way::Ctr | Way::Gcm | Way::Stream) => 1,
            2..=4 => 8,
            _ => 16,
        }
    }

    pub fn sets_padding(&mut self, on: bool) {
        self.no_padding = !on;
    }

    pub fn sets_key_size(&mut self, size: usize) -> Result<(), Trouble> {
        // Only that of RC4 is free.
        let is_free = self.which == 1 && size > 0;
        if size != self.key_size && !is_free {
            return Err(wrong("INVALID_KEY_LENGTH"));
        }
        self.key_size = size;
        Ok(())
    }

    /// What isn't given stays as it is.
    pub fn begins(&mut self, which: i64, key: Option<&[u8]>, vector: Option<&[u8]>, back: bool) -> Result<(), Trouble> {
        if which != 0 {
            *self = Cipher { which: which as usize, key_size: CIPHERS[which as usize - 1].1, ..Cipher::default() };
        }
        if self.which == 0 {
            return Err(wrong("NO_CIPHER_SET"));
        }
        if self.way() == Way::Gcm {
            return Err(crate::guest::Stop("GCM by EVP_CipherInit_ex on Android isn't modelled".into()).into());
        }
        self.back = back;
        if let Some(v) = vector {
            self.vector = v.iter().copied().take(CIPHERS[self.which - 1].2).collect();
        }
        if let Some(key) = key {
            let key = &key[..self.key_size.min(key.len())];
            self.key = match self.which {
                1 => Rc4::new(key).map(Key::Rc4),
                2..=4 => Des::new(key).map(Key::Des),
                _ => Aes::new(key).map(Key::Aes),
            };
        }
        (self.rest, self.last) = (vec![], None);
        (self.cover, self.used) = (vec![], 0);
        Ok(())
    }

    /// Whole blocks, or any bytes where it takes those.
    fn goes_over(&mut self, all: &mut [u8]) -> Result<(), Trouble> {
        let (way, size) = (self.way(), self.block());
        let Some(key) = &mut self.key else {
            return Err(crate::guest::Stop("a cipher without a key on Android isn't modelled".into()).into());
        };
        let one = |key: &Key, back: bool, b: &mut [u8]| match key {
            Key::Aes(aes) => {
                let b = b.try_into().expect("a block of AES");
                if back {
                    aes.deciphers(b)
                } else {
                    aes.enciphers(b)
                }
            }
            Key::Des(des) => des.goes_through(back, b.try_into().expect("a block of DES")),
            Key::Rc4(_) => {}
        };
        let mixes = |b: &mut [u8], with: &[u8]| b.iter_mut().zip(with).for_each(|(b, w)| *b ^= w);
        match way {
            Way::Stream => {
                if let Key::Rc4(rc4) = key {
                    rc4.goes_over(all);
                }
            }
            Way::Ctr => {
                for b in all {
                    if self.cover.is_empty() || self.used == 16 {
                        self.cover = self.vector.clone();
                        one(key, false, &mut self.cover);
                        self.used = 0;
                        for n in self.vector.iter_mut().rev() {
                            *n = n.wrapping_add(1);
                            if *n != 0 {
                                break;
                            }
                        }
                    }
                    *b ^= self.cover[self.used];
                    self.used += 1;
                }
            }
            _ => {
                for b in all.chunks_exact_mut(size) {
                    let given = b.to_vec();
                    if way == Way::Cbc && !self.back {
                        mixes(b, &self.vector);
                    }
                    one(key, self.back, b);
                    if way == Way::Cbc {
                        if self.back {
                            mixes(b, &self.vector);
                            self.vector = given;
                        } else {
                            self.vector = b.to_vec();
                        }
                    }
                }
            }
        }
        Ok(())
    }

    /// What comes out of these.
    pub fn takes(&mut self, more: &[u8], room: usize) -> Result<Vec<u8>, Trouble> {
        if more.is_empty() {
            return Ok(vec![]);
        }
        let size = self.block();
        let mut all = std::mem::take(&mut self.rest);
        all.extend(more);
        self.rest = all.split_off(all.len() / size.max(1) * size);
        let holds_back = self.back && !self.no_padding && size > 1;
        // That is there before it is known whether there will be room.
        let count = all.len() + self.last.as_ref().map_or(0, |l| l.len());
        if count > room + if holds_back { size } else { 0 } {
            return Err(wrong("BUFFER_TOO_SMALL"));
        }
        self.goes_over(&mut all)?;
        if !holds_back {
            return Ok(all);
        }
        let mut out = self.last.take().unwrap_or_default();
        out.extend(all);
        if self.rest.is_empty() {
            self.last = Some(out.split_off(out.len() - size));
        }
        Ok(out)
    }

    pub fn ends(&mut self, room: usize) -> Result<Vec<u8>, Trouble> {
        let size = self.block();
        if size <= 1 {
            return Ok(vec![]);
        }
        if self.no_padding {
            return match self.rest.is_empty() {
                true => Ok(vec![]),
                false => Err(wrong("DATA_NOT_MULTIPLE_OF_BLOCK_LENGTH")),
            };
        }
        if !self.back {
            let n = size - self.rest.len();
            let mut all = self.rest.clone();
            all.resize(size, n as u8);
            if size > room {
                return Err(wrong("BUFFER_TOO_SMALL"));
            }
            self.goes_over(&mut all)?;
            return Ok(all);
        }
        let Some(mut last) = self.last.clone().filter(|_| self.rest.is_empty()) else {
            return Err(wrong("WRONG_FINAL_BLOCK_LENGTH"));
        };
        let n = last[size - 1] as usize;
        if n == 0 || n > size || last[size - n..].iter().any(|b| *b as usize != n) {
            return Err(wrong("BAD_DECRYPT"));
        }
        last.truncate(size - n);
        Ok(last)
    }
}

/// By number from 1 on, with the size of its key.
const SEALED: [(&str, Sealed, usize); 5] = [
    ("EVP_aead_aes_128_gcm", Sealed::AesGcm, 16),
    ("EVP_aead_aes_256_gcm", Sealed::AesGcm, 32),
    ("EVP_aead_chacha20_poly1305", Sealed::ChaCha20Poly1305, 32),
    ("EVP_aead_aes_128_gcm_siv", Sealed::AesGcmSiv, 16),
    ("EVP_aead_aes_256_gcm_siv", Sealed::AesGcmSiv, 32),
];

pub(super) fn sealed_named(name: &str) -> Option<i64> {
    SEALED.iter().position(|s| s.0 == name).map(|i| i as i64 + 1)
}

/// What is given to one that says whether all came back as it was.
pub(super) struct Given<'a> {
    pub key: &'a [u8],
    pub tag: usize,
    pub nonce: &'a [u8],
    pub beside: &'a [u8],
    pub text: &'a [u8],
}

pub(super) fn seals(which: i64, g: &Given, back: bool, room: usize) -> Result<Vec<u8>, Trouble> {
    let (_, cipher, size) = SEALED[which as usize - 1];
    if g.key.len() != size {
        return Err(wrong("UNSUPPORTED_KEY_SIZE"));
    }
    let tag = if g.tag == 0 { 16 } else { g.tag };
    if tag > 16 {
        return Err(wrong("TAG_TOO_LARGE"));
    }
    if cipher == Sealed::AesGcmSiv && tag != 16 {
        return Err(wrong("UNSUPPORTED_TAG_SIZE"));
    }
    if cipher == Sealed::AesGcm && g.nonce.is_empty() {
        return Err(wrong("INVALID_NONCE_SIZE"));
    }
    if cipher != Sealed::AesGcm && g.nonce.len() != 12 {
        return Err(wrong("UNSUPPORTED_NONCE_SIZE"));
    }
    let bad = || wrong("BAD_DECRYPT");
    let wanted = if back { g.text.len().checked_sub(tag).ok_or_else(bad)? } else { g.text.len() + tag };
    if wanted > room {
        return Err(wrong("BUFFER_TOO_SMALL"));
    }
    let all = match back {
        true => cipher.opens(tag, g.key, g.nonce, g.beside, g.text),
        false => cipher.seals(tag, g.key, g.nonce, g.beside, g.text),
    };
    all.ok_or_else(bad)
}
