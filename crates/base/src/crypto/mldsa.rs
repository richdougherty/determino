//! ML-DSA (FIPS 204): signatures with keys of polynomials.

use crate::crypto::digests::{shake128, shake256};

const Q: i64 = 8_380_417;
/// The coefficients of a polynomial, or what they transform to, from 0 to below `Q`.
type Poly = [i64; 256];

/// By its number in the name.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Set {
    /// How many polynomials: of what is told, and of what is kept.
    k: usize,
    l: usize,
    /// How large the kept ones are.
    eta: i64,
    /// How many of a challenge aren't 0, and how many bytes stand for it.
    tau: usize,
    challenge: usize,
    /// The bits of a mask's coefficients.
    mask: usize,
    /// Half of what is rounded away.
    rounds: i64,
    /// How many hints at most.
    omega: usize,
}

pub const SETS: [(usize, Set); 3] = [
    (44, Set { k: 4, l: 4, eta: 2, tau: 39, challenge: 32, mask: 18, rounds: (Q - 1) / 88, omega: 80 }),
    (65, Set { k: 6, l: 5, eta: 4, tau: 49, challenge: 48, mask: 20, rounds: (Q - 1) / 32, omega: 55 }),
    (87, Set { k: 8, l: 7, eta: 2, tau: 60, challenge: 64, mask: 20, rounds: (Q - 1) / 32, omega: 75 }),
];

/// The bits that a public key leaves out.
const LEFT: usize = 13;

fn zetas() -> Vec<i64> {
    let mut powers = vec![1];
    (1..256).for_each(|i| powers.push(powers[i - 1] * 1753 % Q));
    (0..=255u8).map(|n| powers[n.reverse_bits() as usize]).collect()
}

fn transformed(mut f: Poly) -> Poly {
    let (zetas, mut i, mut size) = (zetas(), 1, 128);
    while size >= 1 {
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
    let (zetas, mut i, mut size) = (zetas(), 255, 1);
    while size < 256 {
        for start in (0..256).step_by(2 * size) {
            for j in start..start + size {
                let t = f[j];
                f[j] = (t + f[j + size]) % Q;
                f[j + size] = (Q - zetas[i]) * (t + Q - f[j + size]) % Q;
            }
            i -= 1;
        }
        size *= 2;
    }
    f.map(|c| c * 8_347_681 % Q)
}

fn each(a: &Poly, b: &Poly, by: impl Fn(i64, i64) -> i64) -> Poly {
    std::array::from_fn(|i| by(a[i], b[i]).rem_euclid(Q))
}

fn plus(a: &Poly, b: &Poly) -> Poly {
    each(a, b, |a, b| a + b)
}

fn minus(a: &Poly, b: &Poly) -> Poly {
    each(a, b, |a, b| a - b)
}

fn times(a: &Poly, b: &Poly) -> Poly {
    each(a, b, |a, b| a * b)
}

fn products(row: &[Poly], by: &[Poly]) -> Poly {
    row.iter().zip(by).fold([0; 256], |all, (a, b)| plus(&all, &times(a, b)))
}

/// From -Q/2 to Q/2.
fn middle(c: i64) -> i64 {
    if c > Q / 2 {
        c - Q
    } else {
        c
    }
}

fn largest<'a>(all: impl IntoIterator<Item = &'a Poly>) -> i64 {
    all.into_iter().flatten().map(|c| middle(*c).abs()).max().unwrap_or(0)
}

/// So many bits of each.
fn packed(f: impl IntoIterator<Item = i64>, size: usize) -> Vec<u8> {
    let mut out = vec![0; 32 * size];
    for (i, c) in f.into_iter().enumerate() {
        (0..size).for_each(|b| out[(i * size + b) / 8] |= ((c >> b & 1) as u8) << ((i * size + b) % 8));
    }
    out
}

fn unpacked(all: &[u8], size: usize) -> Poly {
    let bit = |n: usize| (all[n / 8] >> (n % 8) & 1) as i64;
    std::array::from_fn(|i| (0..size).fold(0, |c, b| c | bit(i * size + b) << b))
}

/// The first 256 that these bytes hold, of which there are as many as it takes.
fn first(bytes: impl Fn(usize) -> Vec<u8>, size: usize, held: impl Fn(Vec<u8>) -> Vec<i64>) -> Poly {
    let all = (1..).map(|n| held(bytes(size * n)));
    all.filter(|all| all.len() >= 256)
        .map(|all| std::array::from_fn(|i| all[i]))
        .next()
        .expect("there is no end of them")
}

/// A signature's hint: for each polynomial, where its bits are to be changed.
type Hint = Vec<Vec<usize>>;

impl Set {
    pub fn by_number(number: usize) -> Set {
        SETS.iter().find(|s| s.0 == number).expect("one of these").1
    }

    pub fn public_size(&self) -> usize {
        32 + 320 * self.k
    }

    pub fn signature_size(&self) -> usize {
        self.challenge + 32 * self.mask * self.l + self.omega + self.k
    }

    fn matrix(&self, seed: &[u8]) -> Vec<Vec<Poly>> {
        let one = |r: usize, s: usize| {
            let three = |b: &[u8]| b[0] as i64 | (b[1] as i64) << 8 | (b[2] as i64 & 0x7f) << 16;
            let held = |all: Vec<u8>| all.chunks_exact(3).map(three).filter(|c| *c < Q).collect();
            first(|size| shake128(&[seed, &[s as u8, r as u8]], size), 840, held)
        };
        (0..self.k).map(|r| (0..self.l).map(|s| one(r, s)).collect()).collect()
    }

    /// The one that is kept: small coefficients.
    fn small(&self, seed: &[u8], n: usize) -> Poly {
        let of = |b: u8| {
            let b = b as i64;
            match self.eta {
                2 => (b < 15).then(|| (2 - b % 5).rem_euclid(Q)),
                _ => (b < 9).then(|| (4 - b).rem_euclid(Q)),
            }
        };
        let held = |all: Vec<u8>| all.iter().flat_map(|b| [b & 15, b >> 4]).filter_map(of).collect();
        first(|size| shake256(&[seed, &(n as u16).to_le_bytes()], size), 272, held)
    }

    /// From a seed of 32 bytes: the matrix, what is kept, what the public key leaves out, and the public key with the sum
    /// of it.
    fn key(&self, seed: &[u8]) -> Key {
        let all = shake256(&[seed, &[self.k as u8, self.l as u8]], 128);
        let (open, kept, own) = (&all[..32], &all[32..96], &all[96..]);
        let matrix = self.matrix(open);
        let s1: Vec<Poly> = (0..self.l).map(|n| transformed(self.small(kept, n))).collect();
        let s2: Vec<Poly> = (0..self.k).map(|n| self.small(kept, self.l + n)).collect();
        let t: Vec<Poly> = matrix.iter().zip(&s2).map(|(row, s)| plus(&back(products(row, &s1)), s)).collect();
        let high = |c: i64| (c + (1 << (LEFT - 1)) - 1) >> LEFT;
        let public = t.iter().flat_map(|t| packed(t.map(high), 10));
        let public: Vec<u8> = open.iter().copied().chain(public).collect();
        let left = t.iter().map(|t| transformed(t.map(|c| (c - (high(c) << LEFT)).rem_euclid(Q)))).collect();
        let s2 = s2.into_iter().map(transformed).collect();
        Key { matrix, s1, s2, left, own: own.to_vec(), sum: shake256(&[&public], 64), public }
    }

    pub fn public(&self, seed: &[u8]) -> Vec<u8> {
        self.key(seed).public
    }

    /// The part that is kept and what is rounded away.
    fn parts(&self, c: i64) -> (i64, i64) {
        let whole = 2 * self.rounds;
        let left = c % whole;
        let left = if left > self.rounds { left - whole } else { left };
        if c - left == Q - 1 {
            (0, left - 1)
        } else {
            ((c - left) / whole, left)
        }
    }

    fn high(&self, f: &Poly) -> Poly {
        f.map(|c| self.parts(c).0)
    }

    fn sum_of(&self, sum: &[u8], high: &[Poly]) -> Vec<u8> {
        let size = if self.rounds == (Q - 1) / 88 { 6 } else { 4 };
        let high: Vec<u8> = high.iter().flat_map(|f| packed(*f, size)).collect();
        shake256(&[sum, &high], self.challenge)
    }

    /// As many of 1 and -1 as there are to be.
    fn challenge(&self, seed: &[u8]) -> Poly {
        let all = shake256(&[seed], 1024);
        let signs = u64::from_le_bytes(all[..8].try_into().expect("8"));
        let (mut out, mut next) = ([0; 256], all[8..].iter());
        for (n, i) in (256 - self.tau..256).enumerate() {
            let j = *next.find(|j| **j as usize <= i).expect("more than enough") as usize;
            out[i] = out[j];
            out[j] = if signs >> n & 1 == 0 { 1 } else { Q - 1 };
        }
        out
    }

    /// The text goes with a name for what it is for, which is none as a rule. `by_chance`: 32 bytes.
    pub fn signs(&self, seed: &[u8], text: &[u8], of: &[u8], by_chance: &[u8]) -> Vec<u8> {
        let key = self.key(seed);
        let sum = shake256(&[&key.sum, &[0, of.len() as u8], of, text], 64);
        let masks = shake256(&[&key.own, by_chance, &sum], 64);
        let (top, beta) = (1i64 << (self.mask - 1), self.tau as i64 * self.eta);
        let tries = (0u16..).step_by(self.l).find_map(|n| {
            let mask = |r| {
                let all = shake256(&[&masks, &(n + r as u16).to_le_bytes()], 32 * self.mask);
                unpacked(&all, self.mask).map(|c| (top - c).rem_euclid(Q))
            };
            let y: Vec<Poly> = (0..self.l).map(mask).collect();
            let of_y: Vec<Poly> = y.iter().map(|y| transformed(*y)).collect();
            let w: Vec<Poly> = key.matrix.iter().map(|row| back(products(row, &of_y))).collect();
            let high: Vec<Poly> = w.iter().map(|w| self.high(w)).collect();
            let told = self.sum_of(&sum, &high);
            let c = transformed(self.challenge(&told));
            let by = |all: &[Poly]| all.iter().map(|s| back(times(&c, s))).collect::<Vec<_>>();
            let z: Vec<Poly> = y.iter().zip(by(&key.s1)).map(|(y, s)| plus(y, &s)).collect();
            let r: Vec<Poly> = w.iter().zip(by(&key.s2)).map(|(w, s)| minus(w, &s)).collect();
            let low = r.iter().flatten().map(|c| self.parts(*c).1.abs()).max().expect("there are some");
            if largest(&z) >= top - beta || low >= self.rounds - beta {
                return None;
            }
            let left = by(&key.left);
            let hint = |(r, t): (&Poly, &Poly)| {
                let with = self.high(&plus(r, t));
                let without = self.high(r);
                (0..256).filter(|i| with[*i] != without[*i]).collect::<Vec<_>>()
            };
            let hints: Hint = r.iter().zip(&left).map(hint).collect();
            let many = hints.iter().map(Vec::len).sum::<usize>() > self.omega;
            (largest(&left) < self.rounds && !many).then_some((told, z, hints))
        });
        let (mut out, z, hints) = tries.expect("one goes");
        z.iter().for_each(|z| out.extend(packed(z.map(|c| top - middle(c)), self.mask)));
        let (mut places, mut ends) = (vec![], vec![]);
        for hint in hints {
            places.extend(hint.iter().map(|i| *i as u8));
            ends.push(places.len() as u8);
        }
        places.resize(self.omega, 0);
        [out, places, ends].concat()
    }

    fn hint(&self, all: &[u8]) -> Option<Hint> {
        let (places, ends) = all.split_at(self.omega);
        let mut from = 0;
        let hint = ends.iter().map(|end| {
            let places = places.get(from..*end as usize)?;
            from = *end as usize;
            places.is_sorted_by(|a, b| a < b).then(|| places.iter().map(|p| *p as usize).collect())
        });
        let hint = hint.collect::<Option<Hint>>()?;
        places[from..].iter().all(|p| *p == 0).then_some(hint)
    }

    pub fn verifies(&self, public: &[u8], text: &[u8], of: &[u8], signature: &[u8]) -> bool {
        if signature.len() != self.signature_size() || public.len() != self.public_size() {
            return false;
        }
        let (told, rest) = signature.split_at(self.challenge);
        let (z, hint) = rest.split_at(32 * self.mask * self.l);
        let (top, beta) = (1i64 << (self.mask - 1), self.tau as i64 * self.eta);
        let Some(hint) = self.hint(hint) else { return false };
        let z = z.chunks_exact(32 * self.mask).map(|z| unpacked(z, self.mask).map(|c| (top - c).rem_euclid(Q)));
        let z: Vec<Poly> = z.collect();
        if largest(&z) >= top - beta {
            return false;
        }
        let z: Vec<Poly> = z.into_iter().map(transformed).collect();
        let (open, t) = public.split_at(32);
        let sum = shake256(&[&shake256(&[public], 64), &[0, of.len() as u8], of, text], 64);
        let c = transformed(self.challenge(told));
        let high = self.matrix(open).into_iter().zip(t.chunks_exact(320)).zip(hint).map(|((row, t), hint)| {
            let t = transformed(unpacked(t, 10).map(|c| c << LEFT));
            let w = back(minus(&products(&row, &z), &times(&c, &t)));
            let mut high = self.high(&w);
            let most = (Q - 1) / (2 * self.rounds);
            for i in hint {
                let way = if self.parts(w[i]).1 > 0 { 1 } else { most - 1 };
                high[i] = (high[i] + way) % most;
            }
            high
        });
        self.sum_of(&sum, &high.collect::<Vec<_>>()) == told
    }
}

struct Key {
    matrix: Vec<Vec<Poly>>,
    /// Both transformed, as is the next.
    s1: Vec<Poly>,
    s2: Vec<Poly>,
    left: Vec<Poly>,
    own: Vec<u8>,
    sum: Vec<u8>,
    public: Vec<u8>,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::digests::Kind;

    fn hex(text: &str) -> Vec<u8> {
        (0..text.len() / 2).map(|i| u8::from_str_radix(&text[2 * i..2 * i + 2], 16).expect("digits")).collect()
    }

    /// From OpenSSL: the sum of the public key of the seed 0, 1, 2 and so on, and a signature.
    #[test]
    fn agrees_with_openssl() {
        let seed: Vec<u8> = (0..32).collect();
        for ((number, set), line) in SETS.iter().zip(include_str!("mldsa.txt").lines()) {
            let [sum, signature] = line.split(' ').map(hex).collect::<Vec<_>>().try_into().expect("two");
            let public = set.public(&seed);
            assert_eq!(Kind::Sha256.of(&public), sum, "{number}");
            assert!(set.verifies(&public, b"text", b"for a test", &signature), "{number}");
            assert!(!set.verifies(&public, b"text", b"", &signature));
            let made = set.signs(&seed, b"text", b"", &[7; 32]);
            assert_eq!(made.len(), signature.len());
            assert!(set.verifies(&public, b"text", b"", &made), "{number}");
            assert!(!set.verifies(&public, b"test", b"", &made));
        }
    }
}
