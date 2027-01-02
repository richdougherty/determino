//! ML-KEM (FIPS 203): a secret that two agree on, one of whom has the other's public key. Also X-Wing, which goes with an
//! elliptic curve's as well.

use crate::crypto::curves::{x25519, x25519_public};
use crate::crypto::digests::{sha3_256, sha3_512, shake128, shake256};

const Q: u32 = 3329;
/// The coefficients of a polynomial, or what they transform to.
type Poly = [u32; 256];
/// How many polynomials a key has: 3 or 4.
type Size = usize;

/// 17 to the power of `n` with its seven bits turned round, times whatever.
fn zeta(n: usize, twice: bool) -> u32 {
    let n = (n as u8).reverse_bits() as u32 >> 1;
    let n = if twice { 2 * n + 1 } else { n };
    (0..n).fold(1, |z, _| z * 17 % Q)
}

fn zetas(twice: bool) -> Vec<u32> {
    (0..128).map(|n| zeta(n, twice)).collect()
}

fn transformed(mut f: Poly) -> Poly {
    let (zetas, mut i, mut size) = (zetas(false), 1, 128);
    while size >= 2 {
        for start in (0..256).step_by(2 * size) {
            for j in start..start + size {
                let t = zetas[i] * f[j + size] % Q;
                f[j + size] = (f[j] + Q - t) % Q;
                f[j] = (f[j] + t) % Q;
            }
            i += 1;
        }
        size /= 2;
    }
    f
}

fn back(mut f: Poly) -> Poly {
    let (zetas, mut i, mut size) = (zetas(false), 127, 2);
    while size <= 128 {
        for start in (0..256).step_by(2 * size) {
            for j in start..start + size {
                let t = f[j];
                f[j] = (t + f[j + size]) % Q;
                f[j + size] = zetas[i] * (f[j + size] + Q - t) % Q;
            }
            i -= 1;
        }
        size *= 2;
    }
    f.map(|c| c * 3303 % Q)
}

fn plus(a: Poly, b: &Poly) -> Poly {
    std::array::from_fn(|i| (a[i] + b[i]) % Q)
}

/// The sum of the products of each two, which are transformed.
fn products(a: &[Poly], b: &[Poly]) -> Poly {
    let (gammas, mut out) = (zetas(true), [0; 256]);
    for (a, b) in a.iter().zip(b) {
        for i in 0..128 {
            let ([a0, a1], [b0, b1]) = ([a[2 * i], a[2 * i + 1]], [b[2 * i], b[2 * i + 1]]);
            out[2 * i] = (out[2 * i] + a0 * b0 + a1 * b1 % Q * gammas[i]) % Q;
            out[2 * i + 1] = (out[2 * i + 1] + a0 * b1 + a1 * b0) % Q;
        }
    }
    out
}

/// By chance, but the same for the same seed: what stands at this place of the matrix.
fn drawn(seed: &[u8], x: usize, y: usize) -> Poly {
    let of = |b: &[u8]| {
        let [b0, b1, b2] = [b[0] as u32, b[1] as u32, b[2] as u32];
        [b0 | (b1 & 15) << 8, b1 >> 4 | b2 << 4]
    };
    // Hardly ever more than the first size.
    let all = (1..).map(|n| shake128(&[seed, &[x as u8, y as u8]], 840 * n));
    let mut all = all.map(|all| all.chunks_exact(3).flat_map(of).filter(|d| *d < Q).take(256).collect::<Vec<_>>());
    all.find_map(|all| all.try_into().ok()).expect("there is no end of them")
}

/// Small coefficients, from -2 to 2.
fn small(seed: &[u8], n: usize) -> Poly {
    let all = shake256(&[seed, &[n as u8]], 128);
    std::array::from_fn(|i| {
        let four = (all[i / 2] >> (i % 2 * 4)) as u32;
        ((four & 1) + (four >> 1 & 1) + Q - (four >> 2 & 1) - (four >> 3 & 1)) % Q
    })
}

/// So many bits of each.
fn packed(f: &Poly, size: usize) -> Vec<u8> {
    let mut out = vec![0; 32 * size];
    for (i, c) in f.iter().enumerate() {
        (0..size).for_each(|b| out[(i * size + b) / 8] |= ((c >> b & 1) as u8) << ((i * size + b) % 8));
    }
    out
}

fn unpacked(all: &[u8], size: usize) -> Poly {
    let bit = |n: usize| (all[n / 8] >> (n % 8) & 1) as u32;
    std::array::from_fn(|i| (0..size).fold(0, |c, b| c | bit(i * size + b) << b))
}

fn rounded(f: &Poly, size: usize) -> Poly {
    f.map(|c| (((c << size) + Q / 2) / Q) & ((1 << size) - 1))
}

fn unrounded(f: &Poly, size: usize) -> Poly {
    f.map(|c| (c * Q + (1 << (size - 1))) >> size)
}

/// How many bits of a coefficient are sent, of the one part and of the other.
fn sent(k: Size) -> (usize, usize) {
    if k == 3 {
        (10, 4)
    } else {
        (11, 5)
    }
}

pub fn public_size(k: Size) -> usize {
    384 * k + 32
}

pub fn sent_size(k: Size) -> usize {
    32 * (sent(k).0 * k + sent(k).1)
}

/// From a seed of 64 bytes: what is kept as it goes into sums, and what is told.
fn key(k: Size, seed: &[u8]) -> (Vec<Poly>, Vec<u8>) {
    let both = sha3_512(&[&seed[..32], &[k as u8]]);
    let (public, secret) = both.split_at(32);
    let small: Vec<Poly> = (0..2 * k).map(|n| transformed(small(secret, n))).collect();
    let (s, e) = small.split_at(k);
    let mut told = vec![];
    for (i, e) in e.iter().enumerate() {
        let row: Vec<Poly> = (0..k).map(|j| drawn(public, j, i)).collect();
        told.extend(packed(&plus(products(&row, s), e), 12));
    }
    told.extend(public);
    (s.to_vec(), told)
}

pub fn public(k: Size, seed: &[u8]) -> Vec<u8> {
    key(k, seed).1
}

/// Whether it is one: of its size, and each coefficient as small as it goes.
pub fn is_public(k: Size, all: &[u8]) -> bool {
    all.len() == public_size(k) && all[..384 * k].chunks_exact(384).all(|p| unpacked(p, 12).iter().all(|c| *c < Q))
}

fn enciphered(k: Size, public: &[u8], text: &[u8], seed: &[u8]) -> Vec<u8> {
    let (told, rest) = public.split_at(384 * k);
    let told: Vec<Poly> = told.chunks_exact(384).map(|p| unpacked(p, 12)).collect();
    let y: Vec<Poly> = (0..k).map(|n| transformed(small(seed, n))).collect();
    let (du, dv) = sent(k);
    let mut out = vec![];
    for i in 0..k {
        let column: Vec<Poly> = (0..k).map(|j| drawn(rest, i, j)).collect();
        out.extend(packed(&rounded(&plus(back(products(&column, &y)), &small(seed, k + i)), du), du));
    }
    let v = plus(back(products(&told, &y)), &small(seed, 2 * k));
    out.extend(packed(&rounded(&plus(v, &unrounded(&unpacked(text, 1), 1)), dv), dv));
    out
}

/// To this public key: the secret, and what is sent for it. `seed`: 32 bytes by chance.
pub fn agrees(k: Size, public: &[u8], seed: &[u8]) -> (Vec<u8>, Vec<u8>) {
    let both = sha3_512(&[seed, &sha3_256(&[public])]);
    (both[..32].to_vec(), enciphered(k, public, seed, &both[32..]))
}

/// The same secret, from the seed of the key and what was sent.
pub fn opens(k: Size, seed: &[u8], all: &[u8]) -> Vec<u8> {
    let (secret, public) = key(k, seed);
    let (du, dv) = sent(k);
    let (first, last) = all.split_at(32 * du * k);
    let u: Vec<Poly> = first.chunks_exact(32 * du).map(|p| transformed(unrounded(&unpacked(p, du), du))).collect();
    let v = unrounded(&unpacked(last, dv), dv);
    let taken = back(products(&secret, &u));
    let text = packed(&rounded(&std::array::from_fn(|i| (v[i] + Q - taken[i]) % Q), 1), 1);
    let both = sha3_512(&[&text, &sha3_256(&[&public])]);
    if enciphered(k, &public, &text, &both[32..]) == all {
        both[..32].to_vec()
    } else {
        shake256(&[&seed[32..64], all], 32)
    }
}

/// X-Wing (draft-connolly-cfrg-xwing-kem): from 32 bytes the seed of the one and the key of the other.
fn both_seeds(seed: &[u8]) -> (Vec<u8>, [u8; 32]) {
    let all = shake256(&[seed], 96);
    (all[..64].to_vec(), all[64..].try_into().expect("32"))
}

fn combined(parts: &[&[u8]]) -> Vec<u8> {
    sha3_256(&[parts, &[br"\.//^\"]].concat())
}

pub const WING_PUBLIC: usize = 1184 + 32;
pub const WING_SENT: usize = 1088 + 32;

pub fn wing_public(seed: &[u8]) -> Vec<u8> {
    let (one, other) = both_seeds(seed);
    [public(3, &one), x25519_public(&other).to_vec()].concat()
}

/// `seed`: 64 bytes by chance. None where the curve's part is none to agree with.
pub fn wing_agrees(public: &[u8], seed: &[u8]) -> Option<(Vec<u8>, Vec<u8>)> {
    let (one, other) = public.split_at_checked(1184).filter(|p| p.1.len() == 32 && is_public(3, p.0))?;
    let own: [u8; 32] = seed[32..64].try_into().expect("32");
    let sent = x25519_public(&own);
    let second = x25519(&own, other.try_into().expect("32"))?;
    let (first, text) = agrees(3, one, &seed[..32]);
    Some((combined(&[&first, &second, &sent, other]), [text, sent.to_vec()].concat()))
}

pub fn wing_opens(seed: &[u8], all: &[u8]) -> Option<Vec<u8>> {
    let (text, sent) = all.split_at_checked(1088).filter(|p| p.1.len() == 32)?;
    let (one, other) = both_seeds(seed);
    let second = x25519(&other, sent.try_into().expect("32"))?;
    Some(combined(&[&opens(3, &one, text), &second, sent, &x25519_public(&other)]))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::digests::Kind;

    fn hex(text: &str) -> Vec<u8> {
        (0..text.len() / 2).map(|i| u8::from_str_radix(&text[2 * i..2 * i + 2], 16).expect("digits")).collect()
    }

    /// From OpenSSL: the sum of the public key of the seed 0, 1, 2 and so on, what was sent, the secret, and the one where the
    /// first bit of what was sent is another.
    #[test]
    fn agrees_with_openssl() {
        let seed: Vec<u8> = (0..64).collect();
        for (k, line) in [(3, 0), (4, 1)] {
            let line = include_str!("mlkem.txt").lines().nth(line).expect("two lines");
            let [sum, sent, secret, other] = line.split(' ').map(hex).collect::<Vec<_>>().try_into().expect("four");
            let public = public(k, &seed);
            assert!(is_public(k, &public));
            assert_eq!(Kind::Sha256.of(&public), sum);
            assert_eq!(opens(k, &seed, &sent), secret);
            let mut wrong = sent.clone();
            wrong[0] ^= 1;
            assert_eq!(opens(k, &seed, &wrong), other);
            let (secret, sent) = agrees(k, &public, &[7; 32]);
            assert_eq!(opens(k, &seed, &sent), secret);
        }
    }

    #[test]
    fn two_agree_with_x_wing() {
        let seed = [3; 32];
        let (secret, sent) = wing_agrees(&wing_public(&seed), &[9; 64]).expect("a point");
        assert_eq!(sent.len(), WING_SENT);
        assert_eq!(wing_opens(&seed, &sent), Some(secret));
    }
}
