//! Ciphers as their standards describe them: AES (FIPS 197), DES (FIPS 46-3), RC4, ChaCha20 and Poly1305 (RFC 8439), and the
//! ways to use a block cipher for more than a block: GCM (SP 800-38D), GCM-SIV (RFC 8452) and CMAC (SP 800-38B).
//!
//! Plain rather than fast, and not safe against who measures how long something takes: what is enciphered here belongs to an
//! emulated machine.

use super::digests::{hmac, Kind};
use serde::{Deserialize, Serialize};

pub type Block = [u8; 16];

/// Twice a number of AES's field.
const fn doubled(a: u8) -> u8 {
    (a << 1) ^ if a & 0x80 != 0 { 0x1b } else { 0 }
}

const fn times(mut a: u8, mut b: u8) -> u8 {
    let mut all = 0;
    while b != 0 {
        if b & 1 != 0 {
            all ^= a;
        }
        a = doubled(a);
        b >>= 1;
    }
    all
}

/// The box of substitutions and the way back: the inverse in the field, and then a mix of its bits.
const fn boxes() -> ([u8; 256], [u8; 256]) {
    let (mut to, mut back) = ([0; 256], [0; 256]);
    // All powers of 3, and beside each its inverse, which are the powers of 1/3.
    let (mut p, mut q) = (1u8, 1u8);
    loop {
        p = times(p, 3);
        q = times(q, 0xf6);
        let s = q ^ q.rotate_left(1) ^ q.rotate_left(2) ^ q.rotate_left(3) ^ q.rotate_left(4) ^ 0x63;
        to[p as usize] = s;
        back[s as usize] = p;
        if p == 1 {
            break;
        }
    }
    to[0] = 0x63;
    back[0x63] = 0;
    (to, back)
}

const BOXES: ([u8; 256], [u8; 256]) = boxes();
static TO: [u8; 256] = BOXES.0;
static BACK: [u8; 256] = BOXES.1;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Aes(Vec<Block>);

impl Aes {
    /// With a key of 16, 24 or 32 bytes.
    pub fn new(key: &[u8]) -> Option<Aes> {
        let n = key.len() / 4;
        if !matches!(key.len(), 16 | 24 | 32) {
            return None;
        }
        let mut words: Vec<[u8; 4]> = key.chunks_exact(4).map(|w| w.try_into().unwrap()).collect();
        let mut round = 1;
        for i in n..4 * (n + 7) {
            let mut w = words[i - 1];
            if i % n == 0 {
                w.rotate_left(1);
                w = w.map(|b| TO[b as usize]);
                w[0] ^= round;
                round = doubled(round);
            } else if n > 6 && i % n == 4 {
                w = w.map(|b| TO[b as usize]);
            }
            let before = words[i - n];
            words.push(std::array::from_fn(|k| w[k] ^ before[k]));
        }
        Some(Aes(words.chunks_exact(4).map(|c| c.concat().try_into().unwrap()).collect()))
    }

    pub fn enciphers(&self, b: &mut Block) {
        mixes(b, &self.0[0]);
        for (i, key) in self.0.iter().enumerate().skip(1) {
            // Bytes stand in columns; each row is moved by its number.
            let s: Block = std::array::from_fn(|k| TO[b[(k + 4 * (k % 4)) % 16] as usize]);
            *b = s;
            if i + 1 < self.0.len() {
                for c in b.chunks_exact_mut(4) {
                    let all = c[0] ^ c[1] ^ c[2] ^ c[3];
                    let first = c[0];
                    for k in 0..4 {
                        let next = if k == 3 { first } else { c[k + 1] };
                        c[k] ^= all ^ doubled(c[k] ^ next);
                    }
                }
            }
            mixes(b, key);
        }
    }

    pub fn deciphers(&self, b: &mut Block) {
        for (i, key) in self.0.iter().enumerate().skip(1).rev() {
            mixes(b, key);
            if i + 1 < self.0.len() {
                for c in b.chunks_exact_mut(4) {
                    let d: [u8; 4] = c.try_into().unwrap();
                    for k in 0..4 {
                        let of = |n: usize, by| times(d[(k + n) % 4], by);
                        c[k] = of(0, 14) ^ of(1, 11) ^ of(2, 13) ^ of(3, 9);
                    }
                }
            }
            let s: Block = std::array::from_fn(|k| BACK[b[(k + 12 * (k % 4)) % 16] as usize]);
            *b = s;
        }
        mixes(b, &self.0[0]);
    }

    fn of(&self, mut b: Block) -> Block {
        self.enciphers(&mut b);
        b
    }
}

fn mixes(b: &mut [u8], with: &[u8]) {
    b.iter_mut().zip(with).for_each(|(b, w)| *b ^= w);
}

// DES: where each bit of what comes out comes from, counted from 1 at the highest one.
const FIRST: [u8; 64] = [
    58, 50, 42, 34, 26, 18, 10, 2, 60, 52, 44, 36, 28, 20, 12, 4, 62, 54, 46, 38, 30, 22, 14, 6, 64, 56, 48, 40, 32,
    24, 16, 8, 57, 49, 41, 33, 25, 17, 9, 1, 59, 51, 43, 35, 27, 19, 11, 3, 61, 53, 45, 37, 29, 21, 13, 5, 63, 55, 47,
    39, 31, 23, 15, 7,
];
const MOVED: [u8; 32] = [
    16, 7, 20, 21, 29, 12, 28, 17, 1, 15, 23, 26, 5, 18, 31, 10, 2, 8, 24, 14, 32, 27, 3, 9, 19, 13, 30, 6, 22, 11, 4,
    25,
];
const KEY: [u8; 56] = [
    57, 49, 41, 33, 25, 17, 9, 1, 58, 50, 42, 34, 26, 18, 10, 2, 59, 51, 43, 35, 27, 19, 11, 3, 60, 52, 44, 36, 63, 55,
    47, 39, 31, 23, 15, 7, 62, 54, 46, 38, 30, 22, 14, 6, 61, 53, 45, 37, 29, 21, 13, 5, 28, 20, 12, 4,
];
const ROUND: [u8; 48] = [
    14, 17, 11, 24, 1, 5, 3, 28, 15, 6, 21, 10, 23, 19, 12, 4, 26, 8, 16, 7, 27, 20, 13, 2, 41, 52, 31, 37, 47, 55, 30,
    40, 51, 45, 33, 48, 44, 49, 39, 56, 34, 53, 46, 42, 50, 36, 29, 32,
];
/// Each box's four rows of 16, a digit each.
const SUBSTITUTES: [&[u8; 64]; 8] = [
    b"e4d12fb83a6c59070f74e2d1a6cb953841e8d62bfc973a50fc8249175b3ea06d",
    b"f18e6b34972dc05a3d47f28ec01a69b50e7ba4d158c6932fd8a13f42b67c05e9",
    b"a09e63f51dc7b428d709346a285ecbf1d6498f30b12c5ae71ad069874fe3b52c",
    b"7de3069a1285bc4fd8b56f03472c1ae9a690cb7df13e52843f06a1d8945bc72e",
    b"2c417ab6853fd0e9eb2c47d150fa3986421bad78f9c5630eb8c71e2d6f09a453",
    b"c1af92680d34e75baf427c9561de0b389ef528c3704a1db6432c95fabe17608d",
    b"4b2ef08d3c975a61d0b7491ae35c2f8614bdc37eaf6805926bd814a7950fe23c",
    b"d2846fb1a93e50c71fd8a374c56b0e927b419ce206adf35821e74a8dfc90356b",
];

/// Bits of a number of so many, by where each comes from.
fn picks(n: u64, bits: u32, from: &[u8]) -> u64 {
    from.iter().fold(0, |all, f| all << 1 | n >> (bits - *f as u32) & 1)
}

/// DES, or three of them in a row: for that the key has 16 or 24 bytes.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Des(Vec<Vec<u64>>);

impl Des {
    pub fn new(key: &[u8]) -> Option<Des> {
        let one = |k: &[u8]| {
            let all = picks(u64::from_be_bytes(k.try_into().unwrap()), 64, &KEY);
            let (mut c, mut d) = (all >> 28, all & 0xfff_ffff);
            let turned = |n: u64, by: u32| (n << by | n >> (28 - by)) & 0xfff_ffff;
            let round = |i: u32| {
                let by = if matches!(i, 0 | 1 | 8 | 15) { 1 } else { 2 };
                (c, d) = (turned(c, by), turned(d, by));
                picks(c << 28 | d, 56, &ROUND)
            };
            (0..16).map(round).collect::<Vec<_>>()
        };
        let keys: Vec<_> = key.chunks(8).filter(|k| k.len() == 8).map(one).collect();
        match key.len() {
            8 | 24 => Some(Des(keys)),
            16 => Some(Des(vec![keys[0].clone(), keys[1].clone(), keys[0].clone()])),
            _ => None,
        }
    }

    fn goes(keys: &[u64], back: bool, b: u64) -> u64 {
        let all = picks(b, 64, &FIRST);
        let (mut l, mut r) = ((all >> 32) as u32, all as u32);
        for i in 0..16 {
            let key = keys[if back { 15 - i } else { i }];
            let mut out = 0;
            for (k, s) in SUBSTITUTES.iter().enumerate() {
                // Six bits: four, and the one on each side.
                let six = r.rotate_left(4 * k as u32 + 5) as u64 & 63 ^ key >> (42 - 6 * k) & 63;
                let at = (six >> 4 & 2 | six & 1) << 4 | six >> 1 & 15;
                out = out << 4 | (s[at as usize] as char).to_digit(16).unwrap();
            }
            (l, r) = (r, l ^ picks(out as u64, 32, &MOVED) as u32);
        }
        let all = (r as u64) << 32 | l as u64;
        // The way back of the first change.
        FIRST.iter().enumerate().fold(0, |b, (i, f)| b | (all >> (63 - i) & 1) << (64 - *f as u32))
    }

    pub fn goes_through(&self, back: bool, b: &mut [u8; 8]) {
        let mut n = u64::from_be_bytes(*b);
        for i in 0..self.0.len() {
            // Forth, back and forth again.
            let keys = &self.0[if back { self.0.len() - 1 - i } else { i }];
            n = Des::goes(keys, back != (i == 1), n);
        }
        *b = n.to_be_bytes();
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Rc4(Vec<u8>, u8, u8);

impl Rc4 {
    pub fn new(key: &[u8]) -> Option<Rc4> {
        if key.is_empty() {
            return None;
        }
        let mut s: Vec<u8> = (0..=255).collect();
        let mut j = 0u8;
        for i in 0..256 {
            j = j.wrapping_add(s[i]).wrapping_add(key[i % key.len()]);
            s.swap(i, j as usize);
        }
        Some(Rc4(s, 0, 0))
    }

    pub fn goes_over(&mut self, all: &mut [u8]) {
        let Rc4(s, i, j) = self;
        for b in all {
            *i = i.wrapping_add(1);
            *j = j.wrapping_add(s[*i as usize]);
            s.swap(*i as usize, *j as usize);
            *b ^= s[s[*i as usize].wrapping_add(s[*j as usize]) as usize];
        }
    }
}

fn words<const N: usize>(all: &[u8]) -> [u32; N] {
    std::array::from_fn(|i| u32::from_le_bytes(all[4 * i..4 * i + 4].try_into().unwrap()))
}

pub fn chacha20(key: &[u8; 32], nonce: &[u8; 12], mut counter: u32, all: &mut [u8]) {
    for part in all.chunks_mut(64) {
        let mut begin = [0; 16];
        begin[..4].copy_from_slice(&words::<4>(b"expand 32-byte k"));
        begin[4..12].copy_from_slice(&words::<8>(key));
        begin[12] = counter;
        begin[13..].copy_from_slice(&words::<3>(nonce));
        let mut s = begin;
        let mut quarter = |a: usize, b: usize, c: usize, d: usize| {
            for (into, of, other, by) in [(a, b, d, 16), (c, d, b, 12), (a, b, d, 8), (c, d, b, 7)] {
                s[into] = s[into].wrapping_add(s[of]);
                s[other] = (s[other] ^ s[into]).rotate_left(by);
            }
        };
        for _ in 0..10 {
            (0..4).for_each(|i| quarter(i, 4 + i, 8 + i, 12 + i));
            (0..4).for_each(|i| quarter(i, 4 + (i + 1) % 4, 8 + (i + 2) % 4, 12 + (i + 3) % 4));
        }
        let stream = s.iter().zip(begin).flat_map(|(a, b)| a.wrapping_add(b).to_le_bytes()).collect::<Vec<_>>();
        mixes(part, &stream);
        counter = counter.wrapping_add(1);
    }
}

pub fn poly1305(key: &[u8; 32], all: &[u8]) -> Block {
    const PART: u64 = (1 << 26) - 1;
    let parts = |n: u128, top: u64| -> [u64; 5] {
        std::array::from_fn(|i| (n >> (26 * i)) as u64 & PART | if i == 4 { top << 24 } else { 0 })
    };
    let r = parts(u128::from_le_bytes(key[..16].try_into().unwrap()) & 0x0ffffffc_0ffffffc_0ffffffc_0fffffff, 0);
    let mut h = [0u64; 5];
    for part in all.chunks(16) {
        let mut b = [0; 17];
        b[..part.len()].copy_from_slice(part);
        b[part.len()] = 1;
        let n = parts(u128::from_le_bytes(b[..16].try_into().unwrap()), b[16] as u64);
        (0..5).for_each(|i| h[i] += n[i]);
        // What is over the top comes in again below, five times.
        let mut d: [u64; 5] =
            std::array::from_fn(|i| (0..5).map(|k| h[k] * r[(i + 5 - k) % 5] * if k > i { 5 } else { 1 }).sum());
        for i in 0..6 {
            let over = d[i % 5] >> 26;
            d[i % 5] &= PART;
            d[(i + 1) % 5] += over * if i % 5 == 4 { 5 } else { 1 };
        }
        h = d;
    }
    for i in 0..10 {
        let over = h[i % 5] >> 26;
        h[i % 5] &= PART;
        h[(i + 1) % 5] += over * if i % 5 == 4 { 5 } else { 1 };
    }
    // Less 2^130 - 5, if it is that or more.
    let mut g = h;
    g[0] += 5;
    for i in 0..4 {
        g[i + 1] += g[i] >> 26;
        g[i] &= PART;
    }
    if g[4] >> 26 != 0 {
        h = g;
    }
    let n = (0..5).fold(0u128, |all, i| all.wrapping_add((h[i] as u128).wrapping_shl(26 * i as u32)));
    n.wrapping_add(u128::from_le_bytes(key[16..].try_into().unwrap())).to_le_bytes()
}

/// Half of a number of GCM's field, whose lowest bit is the one at the top.
fn halved(v: u128) -> u128 {
    v >> 1 ^ if v & 1 != 0 { 0xe1 << 120 } else { 0 }
}

/// Goes on with GCM's sum: of what is filled up with noughts to whole blocks.
fn ghash(h: u128, mut sum: u128, all: &[u8]) -> u128 {
    for part in all.chunks(16) {
        let mut b = [0; 16];
        b[..part.len()].copy_from_slice(part);
        let (x, mut v) = (sum ^ u128::from_be_bytes(b), h);
        sum = 0;
        for i in (0..128).rev() {
            if x >> i & 1 != 0 {
                sum ^= v;
            }
            v = halved(v);
        }
    }
    sum
}

/// Ciphers that say whether what comes back is what was given.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Sealed {
    AesGcm,
    AesGcmSiv,
    ChaCha20Poly1305,
}

pub const TAG: usize = 16;

impl Sealed {
    /// What is enciphered, and its tag. Nothing if the key's or the nonce's length is none of this cipher's.
    fn goes(
        self,
        key: &[u8],
        nonce: &[u8],
        beside: &[u8],
        text: &[u8],
        back: Option<&[u8]>,
    ) -> Option<(Vec<u8>, Block)> {
        let sizes = |order: fn(u64) -> [u8; 8], plain: usize, of: u64| {
            [order(beside.len() as u64 * of), order(plain as u64 * of)].concat()
        };
        let mut all = text.to_vec();
        match self {
            Sealed::AesGcm => {
                let aes = Aes::new(key)?;
                let h = u128::from_be_bytes(aes.of([0; 16]));
                let mut first = [0; 16];
                match nonce.len() {
                    0 => return None,
                    12 => {
                        first[..12].copy_from_slice(nonce);
                        first[15] = 1;
                    }
                    n => {
                        let sum = ghash(h, 0, nonce);
                        first = ghash(h, sum, &(n as u128 * 8).to_be_bytes()).to_be_bytes();
                    }
                }
                let mut counter = first;
                next(&mut counter);
                counts(&aes, &mut counter, &mut all);
                let sum = ghash(h, ghash(h, 0, beside), if back.is_some() { text } else { &all });
                let sum = ghash(h, sum, &sizes(u64::to_be_bytes, text.len(), 8));
                let mut tag = aes.of(first);
                mixes(&mut tag, &sum.to_be_bytes());
                Some((all, tag))
            }
            Sealed::AesGcmSiv => {
                if !matches!(key.len(), 16 | 32) || nonce.len() != 12 {
                    return None;
                }
                let aes = Aes::new(key)?;
                let half = |i: u32| aes.of([&i.to_le_bytes(), nonce].concat().try_into().unwrap())[..8].to_vec();
                let keys = (0..2 + key.len() as u32 / 8).flat_map(half).collect::<Vec<_>>();
                let (h, aes) = (halved(u128::from_le_bytes(keys[..16].try_into().unwrap())), Aes::new(&keys[16..])?);
                let over = |tag: &Block, all: &mut [u8]| {
                    let mut counter = *tag;
                    counter[15] |= 0x80;
                    for part in all.chunks_mut(16) {
                        mixes(part, &aes.of(counter));
                        let n = u32::from_le_bytes(counter[..4].try_into().unwrap()).wrapping_add(1);
                        counter[..4].copy_from_slice(&n.to_le_bytes());
                    }
                };
                if let Some(tag) = back {
                    over(tag.try_into().ok()?, &mut all);
                }
                // The same sum as GCM's, of blocks that are turned round.
                let turned = |all: &[u8]| {
                    let one = |part: &[u8]| {
                        let mut b = [0; 16];
                        b[..part.len()].copy_from_slice(part);
                        b.reverse();
                        b
                    };
                    all.chunks(16).flat_map(one).collect::<Vec<u8>>()
                };
                let sum = ghash(h, ghash(h, 0, &turned(beside)), &turned(&all));
                let sum = ghash(h, sum, &turned(&sizes(u64::to_le_bytes, text.len(), 8)));
                let mut tag = sum.to_le_bytes();
                mixes(&mut tag[..12], nonce);
                tag[15] &= 0x7f;
                aes.enciphers(&mut tag);
                if back.is_none() {
                    over(&tag, &mut all);
                }
                Some((all, tag))
            }
            Sealed::ChaCha20Poly1305 => {
                let (key, nonce) = (key.try_into().ok()?, nonce.try_into().ok()?);
                let mut once = [0; 32];
                chacha20(key, nonce, 0, &mut once);
                chacha20(key, nonce, 1, &mut all);
                let mut sums = Vec::new();
                for part in [beside, if back.is_some() { text } else { &all }] {
                    sums.extend(part);
                    sums.resize(sums.len().next_multiple_of(16), 0);
                }
                sums.extend(sizes(u64::to_le_bytes, text.len(), 1));
                Some((all, poly1305(&once, &sums)))
            }
        }
    }

    /// What is enciphered and so many bytes of its tag after it, [`TAG`] at most.
    pub fn seals(self, size: usize, key: &[u8], nonce: &[u8], beside: &[u8], text: &[u8]) -> Option<Vec<u8>> {
        let (mut all, tag) = self.goes(key, nonce, beside, text, None)?;
        all.extend(&tag[..size]);
        Some(all)
    }

    /// Nothing if it isn't what was sealed.
    pub fn opens(self, size: usize, key: &[u8], nonce: &[u8], beside: &[u8], all: &[u8]) -> Option<Vec<u8>> {
        let (text, tag) = all.split_at(all.len().checked_sub(size)?);
        let (text, found) = self.goes(key, nonce, beside, text, Some(tag))?;
        (found[..size] == *tag).then_some(text)
    }
}

/// The next of GCM's counters, which are 32 bits wide.
fn next(counter: &mut Block) {
    let n = u32::from_be_bytes(counter[12..].try_into().unwrap()).wrapping_add(1);
    counter[12..].copy_from_slice(&n.to_be_bytes());
}

fn counts(aes: &Aes, counter: &mut Block, all: &mut [u8]) {
    for part in all.chunks_mut(16) {
        mixes(part, &aes.of(*counter));
        next(counter);
    }
}

pub fn cmac(aes: &Aes, all: &[u8]) -> Block {
    let twice = |n: u128| n << 1 ^ if n >> 127 != 0 { 0x87 } else { 0 };
    let key = twice(u128::from_be_bytes(aes.of([0; 16])));
    let whole = all.len().saturating_sub(1) / 16 * 16;
    let mut sum = [0; 16];
    for part in all[..whole].chunks(16) {
        mixes(&mut sum, part);
        aes.enciphers(&mut sum);
    }
    let rest = &all[whole..];
    mixes(&mut sum, rest);
    let key = if rest.len() < 16 {
        sum[rest.len()] ^= 0x80;
        twice(key)
    } else {
        key
    };
    mixes(&mut sum, &key.to_be_bytes());
    aes.of(sum)
}

/// RFC 7914: `n` is a power of two.
pub fn scrypt(password: &[u8], salt: &[u8], n: usize, r: usize, p: usize, size: usize) -> Vec<u8> {
    // PBKDF2 (RFC 8018) in one round.
    let stretched = |salt: &[u8], size| {
        let one = |i: u32| hmac(Kind::Sha256, password, &[salt, &i.to_be_bytes()]);
        (1..).flat_map(one).take(size).collect::<Vec<u8>>()
    };
    let mut all = stretched(salt, p * 128 * r);
    all.chunks_exact_mut(128 * r).for_each(|b| scrypt_mixes(b, r, n));
    stretched(&all, size)
}

/// What makes it want so much memory: there are 128 * r bytes.
fn scrypt_mixes(all: &mut [u8], r: usize, n: usize) {
    fn salsa(b: &mut [u32; 16]) {
        let mut s = *b;
        for round in 0..8 {
            // By columns, and then by rows.
            let at = |i: usize, k: usize| if round % 2 == 0 { (i * 5 + k * 4) % 16 } else { i * 4 + (i + k) % 4 };
            for i in 0..4 {
                for (k, by) in [(1, 7), (2, 9), (3, 13), (4, 18)] {
                    let sum = s[at(i, (k + 3) % 4)].wrapping_add(s[at(i, (k + 2) % 4)]);
                    s[at(i, k % 4)] ^= sum.rotate_left(by);
                }
            }
        }
        b.iter_mut().zip(s).for_each(|(b, s)| *b = b.wrapping_add(s));
    }
    fn mix(x: &[[u32; 16]], r: usize) -> Vec<[u32; 16]> {
        let mut y = vec![[0; 16]; 2 * r];
        let mut last = x[2 * r - 1];
        for (i, b) in x.iter().enumerate() {
            last.iter_mut().zip(b).for_each(|(l, b)| *l ^= b);
            salsa(&mut last);
            y[i / 2 + i % 2 * r] = last;
        }
        y
    }
    let mut x: Vec<[u32; 16]> = all.chunks_exact(64).map(words).collect();
    let mut kept = Vec::with_capacity(n);
    for _ in 0..n {
        let y = mix(&x, r);
        kept.push(std::mem::replace(&mut x, y));
    }
    for _ in 0..n {
        let j = x[2 * r - 1][0] as usize & (n - 1);
        x.iter_mut().zip(&kept[j]).for_each(|(x, k)| x.iter_mut().zip(k).for_each(|(x, k)| *x ^= k));
        x = mix(&x, r);
    }
    let bytes = x.iter().flatten().flat_map(|w| w.to_le_bytes());
    all.iter_mut().zip(bytes).for_each(|(a, b)| *a = b);
}

#[cfg(test)]
mod tests {
    use super::*;

    fn bytes(hex: &str) -> Vec<u8> {
        (0..hex.len()).step_by(2).map(|i| u8::from_str_radix(&hex[i..i + 2], 16).unwrap()).collect()
    }

    /// From FIPS 197, RFC 4493, and for DES a well-known worked example.
    #[test]
    fn blocks_are_those_of_the_standards() {
        let text = bytes("00112233445566778899aabbccddeeff");
        for (size, wanted) in [
            (16, "69c4e0d86a7b0430d8cdb78070b4c55a"),
            (24, "dda97ca4864cdfe06eaf70a0ec0d7191"),
            (32, "8ea2b7ca516745bfeafc49904b496089"),
        ] {
            let aes = Aes::new(&(0..size).collect::<Vec<u8>>()).unwrap();
            let mut block: [u8; 16] = text[..].try_into().unwrap();
            aes.enciphers(&mut block);
            assert_eq!(block[..], bytes(wanted));
            aes.deciphers(&mut block);
            assert_eq!(block[..], text);
        }
        let des = Des::new(&bytes("133457799bbcdff1")).unwrap();
        let mut block: [u8; 8] = bytes("0123456789abcdef").try_into().unwrap();
        des.goes_through(false, &mut block);
        assert_eq!(block[..], bytes("85e813540f0ab405"));
        let aes = Aes::new(&bytes("2b7e151628aed2a6abf7158809cf4f3c")).unwrap();
        assert_eq!(cmac(&aes, b"")[..], bytes("bb1d6929e95937287fa37d129b756746"));
        let one = bytes("6bc1bee22e409f96e93d7e117393172a");
        assert_eq!(cmac(&aes, &one)[..], bytes("070a16b46b4d4144f79bdd9dd04a287c"));
    }

    /// From the specification of GCM, RFC 8452 and RFC 8439.
    #[test]
    fn what_is_sealed_is_as_in_the_standards() {
        let none = [0; 16];
        let sealed = Sealed::AesGcm.seals(TAG, &none, &none[..12], b"", &none).unwrap();
        assert_eq!(sealed, bytes("0388dace60b6a392f328c2b971b2fe78ab6e47d42cec13bdf53a67b21257bddf"));
        let (key, nonce) = (bytes("01000000000000000000000000000000"), bytes("030000000000000000000000"));
        let sealed = Sealed::AesGcmSiv.seals(TAG, &key, &nonce, b"", &bytes("0100000000000000")).unwrap();
        assert_eq!(sealed, bytes("b5d839330ac7b786578782fff6013b815b287c22493a364c"));
        let text = b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";
        let (key, nonce) = ((0x80..0xa0).collect::<Vec<u8>>(), bytes("070000004041424344454647"));
        let beside = bytes("50515253c0c1c2c3c4c5c6c7");
        let mut sealed = Sealed::ChaCha20Poly1305.seals(TAG, &key, &nonce, &beside, text).unwrap();
        assert_eq!(sealed[..16], bytes("d31a8d34648e60db7b86afbc53ef7ec2"));
        assert_eq!(sealed[text.len()..], bytes("1ae10b594f09e26a7e902ecbd0600691"));
        assert_eq!(Sealed::ChaCha20Poly1305.opens(TAG, &key, &nonce, &beside, &sealed).unwrap(), text);
        sealed[3] ^= 1;
        assert_eq!(Sealed::ChaCha20Poly1305.opens(TAG, &key, &nonce, &beside, &sealed), None);
    }
}
