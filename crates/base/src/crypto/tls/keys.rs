//! What the secrets of a connection are made into, and how a record is enciphered with them.

use super::errors::Told;
use super::suites::{Enciphers, Suite};
use super::{told, TLS_1, TLS_1_3};
use crate::crypto::ciphers::{Aes, Des, Sealed};
use crate::crypto::digests::{hmac, Kind, Stream};
use serde::{Deserialize, Serialize};

/// What a handshake is summed with. None stands for MD5 and SHA-1, one after the other, as it was before TLS 1.2.
pub type Sums = Option<Kind>;

pub fn sum(sums: Sums, bytes: &[u8]) -> Vec<u8> {
    match sums {
        Some(kind) => kind.of(bytes),
        None => [Kind::Md5.of(bytes), Kind::Sha1.of(bytes)].concat(),
    }
}

/// What both have said so far.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Said {
    pub all: Vec<u8>,
}

impl Said {
    pub fn hash(&self, sums: Sums) -> Vec<u8> {
        sum(sums, &self.all)
    }

    /// Only the sum of the first hello goes on, once a server asked for another (RFC 8446, 4.4.1).
    pub fn begins_again(&mut self, sums: Sums) {
        let hash = self.hash(sums);
        self.all = [&[254, 0, 0, hash.len() as u8], &hash[..]].concat();
    }
}

/// So many bytes from a secret (RFC 2246 and 5246, 5).
pub fn from_secret(sums: Sums, size: usize, secret: &[u8], label: &str, seeds: &[&[u8]]) -> Vec<u8> {
    let goes = |kind: Kind, secret: &[u8]| {
        let seeds = [&[label.as_bytes()], seeds].concat();
        let (mut all, mut a) = (vec![], hmac(kind, secret, &seeds));
        while all.len() < size {
            all.extend(hmac(kind, secret, &[&[&a[..]], &seeds[..]].concat()));
            a = hmac(kind, secret, &[&a]);
        }
        all.truncate(size);
        all
    };
    match sums {
        Some(kind) => goes(kind, secret),
        None => {
            let half = secret.len().div_ceil(2);
            let (one, other) = (goes(Kind::Md5, &secret[..half]), goes(Kind::Sha1, &secret[secret.len() - half..]));
            one.iter().zip(other).map(|(a, b)| a ^ b).collect()
        }
    }
}

pub fn extracted(kind: Kind, salt: &[u8], secret: &[u8]) -> Vec<u8> {
    hmac(kind, salt, &[secret])
}

/// HKDF-Expand-Label (RFC 8446, 7.1).
pub fn expanded(kind: Kind, secret: &[u8], label: &str, context: &[u8], size: usize) -> Vec<u8> {
    let label = format!("tls13 {label}");
    let info =
        [&(size as u16).to_be_bytes()[..], &[label.len() as u8], label.as_bytes(), &[context.len() as u8], context]
            .concat();
    let (mut all, mut last) = (vec![], vec![]);
    for n in 1..=255 {
        if all.len() >= size {
            break;
        }
        last = hmac(kind, secret, &[&last, &info, &[n]]);
        all.extend(&last);
    }
    all.truncate(size);
    all
}

/// One way of a connection, once it is enciphered.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Way {
    pub suite: u16,
    version: u16,
    key: Vec<u8>,
    mac: Vec<u8>,
    /// In TLS 1.0 the last block that went, or else what each record's own number goes into.
    iv: Vec<u8>,
    /// How many records went.
    count: u64,
}

/// How long the key of a record's sum, the cipher's key and its fixed bytes are.
pub fn sizes(suite: &Suite, version: u16) -> (usize, usize, usize) {
    let iv = match suite.with {
        Enciphers::ChaCha20 => 12,
        Enciphers::Aes128Gcm | Enciphers::Aes256Gcm => 4,
        _ if version == TLS_1 => suite.block(),
        Enciphers::TripleDes | Enciphers::Aes128 | Enciphers::Aes256 => 0,
    };
    (suite.mac.map_or(0, Kind::size), suite.key_size(), if version >= TLS_1_3 { 12 } else { iv })
}

enum Block {
    Aes(Aes),
    Des(Des),
}

impl Block {
    fn goes(&self, back: bool, b: &mut [u8]) {
        match self {
            Block::Aes(aes) => {
                let b = b.try_into().expect("a block");
                if back {
                    aes.deciphers(b)
                } else {
                    aes.enciphers(b)
                }
            }
            Block::Des(des) => des.goes_through(back, b.try_into().expect("a block")),
        }
    }
}

impl Way {
    pub fn new(suite: u16, version: u16, mac: &[u8], key: &[u8], iv: &[u8]) -> Way {
        Way { suite, version, key: key.to_vec(), mac: mac.to_vec(), iv: iv.to_vec(), count: 0 }
    }

    /// As TLS 1.3 has both from one secret.
    pub fn of_secret(suite: u16, kind: Kind, secret: &[u8]) -> Way {
        let key = expanded(kind, secret, "key", &[], Suite::known(suite).key_size());
        Way::new(suite, TLS_1_3, &[], &key, &expanded(kind, secret, "iv", &[], 12))
    }

    fn suite(&self) -> &'static Suite {
        Suite::known(self.suite)
    }

    fn sealed(&self) -> Sealed {
        match self.suite().with {
            Enciphers::ChaCha20 => Sealed::ChaCha20Poly1305,
            Enciphers::TripleDes
            | Enciphers::Aes128
            | Enciphers::Aes256
            | Enciphers::Aes128Gcm
            | Enciphers::Aes256Gcm => Sealed::AesGcm,
        }
    }

    fn block(&self) -> Block {
        match self.suite().with {
            Enciphers::TripleDes => Block::Des(Des::new(&self.key).expect("24 bytes")),
            Enciphers::Aes128
            | Enciphers::Aes256
            | Enciphers::Aes128Gcm
            | Enciphers::Aes256Gcm
            | Enciphers::ChaCha20 => Block::Aes(Aes::new(&self.key).expect("16 or 32 bytes")),
        }
    }

    /// How much of a record's own number, or of chance, stands at its front.
    fn in_front(&self) -> usize {
        match self.suite().with {
            _ if self.version >= TLS_1_3 => 0,
            Enciphers::ChaCha20 => 0,
            Enciphers::Aes128Gcm | Enciphers::Aes256Gcm => 8,
            _ if self.version == TLS_1 => 0,
            Enciphers::TripleDes | Enciphers::Aes128 | Enciphers::Aes256 => self.suite().block(),
        }
    }

    /// How much longer a record may get, without its header.
    pub fn most_more(&self) -> usize {
        let of_cipher = self.suite().mac.map_or(16, |m| m.size() + self.suite().block());
        self.in_front() + of_cipher + (self.version >= TLS_1_3) as usize
    }

    fn nonce(&self) -> Vec<u8> {
        let count = self.count.to_be_bytes();
        if self.in_front() == 8 {
            return [&self.iv[..], &count].concat();
        }
        let mut nonce = self.iv.clone();
        nonce[4..].iter_mut().zip(count).for_each(|(a, b)| *a ^= b);
        nonce
    }

    fn beside(&self, head: &[u8], size: usize) -> Vec<u8> {
        if self.version >= TLS_1_3 {
            return head.to_vec();
        }
        [&self.count.to_be_bytes()[..], &head[..3], &(size as u16).to_be_bytes()].concat()
    }

    /// A whole record.
    pub fn seals(&mut self, kind: u8, wire: u16, text: &[u8], random: &mut Stream) -> Vec<u8> {
        let is_new = self.version >= TLS_1_3;
        let head = |size: usize| {
            [&[if is_new { 23 } else { kind }][..], &wire.to_be_bytes(), &(size as u16).to_be_bytes()].concat()
        };
        let body = if let Some(mac) = self.suite().mac {
            let size = self.suite().block();
            let mut all = [text, &hmac(mac, &self.mac, &[&self.beside(&head(0), text.len()), text])].concat();
            let more = size - all.len() % size;
            all.extend(vec![more as u8 - 1; more]);
            let front = if self.in_front() == 0 { self.iv.clone() } else { random.takes(size) };
            let (block, mut last) = (self.block(), front.clone());
            for part in all.chunks_mut(size) {
                part.iter_mut().zip(&last).for_each(|(a, b)| *a ^= b);
                block.goes(false, part);
                last = part.to_vec();
            }
            if self.in_front() == 0 {
                self.iv = last;
                all
            } else {
                [front, all].concat()
            }
        } else {
            let text = if is_new { &[text, &[kind]].concat() } else { text };
            let beside = self.beside(&head(text.len() + 16), text.len());
            let sealed = self.sealed().seals(16, &self.key, &self.nonce(), &beside, text).expect("sizes that go");
            let front = if self.in_front() == 8 { &self.count.to_be_bytes()[..] } else { &[] };
            [front, &sealed].concat()
        };
        self.count += 1;
        [head(body.len()), body].concat()
    }

    /// What a record holds; else what went wrong, if it is told.
    pub fn opens(&mut self, head: &[u8], body: &[u8]) -> Result<Vec<u8>, Told> {
        let bad = |file: &str, line| Told::of((30, "Cipher functions"), (101, "BAD_DECRYPT"), file, line);
        let front = self.in_front();
        let Some(mac) = self.suite().mac else {
            if body.len() < front + 16 {
                return Err(told!("BAD_PACKET_LENGTH", "ssl_aead_ctx", 242));
            }
            let (own, body) = body.split_at(front);
            let nonce = if front == 8 { [&self.iv[..], own].concat() } else { self.nonce() };
            let beside = self.beside(head, body.len() - 16);
            let text = self.sealed().opens(16, &self.key, &nonce, &beside, body);
            let text = text.ok_or_else(|| match self.sealed() {
                Sealed::AesGcm => bad("fipsmodule/cipher/e_aes.cc.inc", 862),
                Sealed::AesGcmSiv | Sealed::ChaCha20Poly1305 => bad("cipher/e_chacha20poly1305.cc", 328),
            })?;
            self.count += 1;
            return Ok(text);
        };
        if body.len() < front {
            return Err(told!("BAD_PACKET_LENGTH", "ssl_aead_ctx", 269));
        }
        let (own, body) = body.split_at(front);
        let size = self.suite().block();
        if body.len() < mac.size() {
            return Err(bad("cipher/e_tls.cc", 282));
        } else if body.len() % size != 0 {
            return Err(bad("cipher/e_tls.cc", 318));
        }
        let (block, mut last) = (self.block(), if front == 0 { self.iv.clone() } else { own.to_vec() });
        let mut all = body.to_vec();
        for (part, sent) in all.chunks_mut(size).zip(body.chunks(size)) {
            block.goes(true, part);
            part.iter_mut().zip(&last).for_each(|(a, b)| *a ^= b);
            last = sent.to_vec();
        }
        if front == 0 {
            self.iv = last;
        }
        if mac.size() + 1 > all.len() {
            return Err(bad("cipher/e_tls.cc", 351));
        }
        let more = all[all.len() - 1] as usize + 1;
        let text = all
            .len()
            .checked_sub(more + mac.size())
            .filter(|_| all[all.len().saturating_sub(more)..].iter().all(|b| *b as usize == more - 1));
        let is_right = |text: &usize| {
            let found = hmac(mac, &self.mac, &[&self.beside(head, *text), &all[..*text]]);
            found == all[*text..*text + mac.size()]
        };
        let text = text.filter(is_right).ok_or_else(|| bad("cipher/e_tls.cc", 395))?;
        all.truncate(text);
        self.count += 1;
        Ok(all)
    }
}
