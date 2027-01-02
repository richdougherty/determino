//! Elliptic curves over a prime: those of FIPS 186 and any other, with ECDH and ECDSA, and Curve25519 for X25519 and Ed25519.
//! Plain arithmetic, as nothing here is a secret.

use crate::crypto::big::{
    bit, bits, compared, difference, from_bytes, halved, inverse, less, power, product, rest, sum, to_bytes, Limbs,
};
use crate::crypto::der;
use crate::crypto::digests::{Kind, Stream};
use serde::{Deserialize, Serialize};
use std::cmp::Ordering::Less;

/// y² = x³ + ax + b, and a point of it with the order of what it makes.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Curve {
    /// 0 for one that has no name here.
    pub number: usize,
    pub p: Limbs,
    pub a: Limbs,
    pub b: Limbs,
    pub g: (Limbs, Limbs),
    pub order: Limbs,
    pub cofactor: u32,
}

/// None: the one at infinity.
pub type Point = Option<(Limbs, Limbs)>;

/// By number from 1 on: its name, the numbers of its name in certificates, and p, b, x, y and the order; a is -3.
pub const NAMED: [(&str, &[u32], [&str; 5]); 4] = [
    (
        "secp224r1",
        &[1, 3, 132, 0, 33],
        [
            "ffffffffffffffffffffffffffffffff000000000000000000000001",
            "b4050a850c04b3abf54132565044b0b7d7bfd8ba270b39432355ffb4",
            "b70e0cbd6bb4bf7f321390b94a03c1d356c21122343280d6115c1d21",
            "bd376388b5f723fb4c22dfe6cd4375a05a07476444d5819985007e34",
            "ffffffffffffffffffffffffffff16a2e0b8f03e13dd29455c5c2a3d",
        ],
    ),
    (
        "prime256v1",
        &[1, 2, 840, 10045, 3, 1, 7],
        [
            "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff",
            "5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b",
            "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296",
            "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5",
            "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551",
        ],
    ),
    (
        "secp384r1",
        &[1, 3, 132, 0, 34],
        [
            "fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffeffffffff0000000000000000ffffffff",
            "b3312fa7e23ee7e4988e056be3f82d19181d9c6efe8141120314088f5013875ac656398d8a2ed19d2a85c8edd3ec2aef",
            "aa87ca22be8b05378eb1c71ef320ad746e1d3b628ba79b9859f741e082542a385502f25dbf55296c3a545e3872760ab7",
            "3617de4a96262c6f5d9e98bf9292dc29f8f41dbd289a147ce9da3113b5f0b8c00a60b1ce1d7e819d7a431d7c90ea0e5f",
            "ffffffffffffffffffffffffffffffffffffffffffffffffc7634d81f4372ddf581a0db248b0a77aecec196accc52973",
        ],
    ),
    (
        "secp521r1",
        &[1, 3, 132, 0, 35],
        [
            "01ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
            "51953eb9618e1c9a1f929a21a0b68540eea2da725b99b315f3b8b489918ef109e156193951ec7e937b1652c0bd3bb1bf073573df883d2c34f1ef451fd46b503f00",
            "c6858e06b70404e9cd9e3ecb662395b4429c648139053fb521f828af606b4d3dbaa14b5e77efe75928fe1dc127a2ffa8de3348b3c1856a429bf97e7e31c2e5bd66",
            "011839296a789a3bc0045c8a5fb42c7d1bd998f54449579b446817afbd17273e662c97ee72995ef42640c550b9013fad0761353c7086a272c24088be94769fd16650",
            "01fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffa51868783bf2f966b7fcc0148f709a5d03bb5c9b8899c47aebb6fb71e91386409",
        ],
    ),
];

fn hex(digits: &str) -> Limbs {
    let bytes = (0..digits.len()).step_by(2).map(|i| u8::from_str_radix(&digits[i..i + 2], 16).expect("hex"));
    from_bytes(&bytes.collect::<Vec<_>>())
}

/// As X, Y and Z, where the point is at X/Z² and Y/Z³: so nothing is divided on the way.
type Thrice = [Limbs; 3];

impl Curve {
    pub fn by_number(number: usize) -> Curve {
        let [p, b, x, y, order] = NAMED[number - 1].2.map(hex);
        let a = difference(&p, &[3]);
        Curve { number, p, a, b, g: (x, y), order, cofactor: 1 }
    }

    pub fn named(name: &str) -> Option<Curve> {
        NAMED.iter().position(|n| n.0 == name).map(|i| Curve::by_number(i + 1))
    }

    /// By its name in a certificate.
    pub fn by_oid(bytes: &[u8]) -> Option<Curve> {
        NAMED.iter().position(|n| der::name(n.1)[2..] == *bytes).map(|i| Curve::by_number(i + 1))
    }

    /// Its name for a certificate.
    pub fn oid(&self) -> Option<Vec<u8>> {
        (self.number != 0).then(|| der::name(NAMED[self.number - 1].1))
    }

    /// How many bytes a coordinate takes.
    pub fn size(&self) -> usize {
        bits(&self.p).div_ceil(8)
    }

    fn times(&self, a: &[u32], b: &[u32]) -> Limbs {
        rest(&product(a, b), &self.p)
    }

    fn plus(&self, a: &[u32], b: &[u32]) -> Limbs {
        let all = sum(a, b);
        if compared(&all, &self.p) == Less {
            all
        } else {
            difference(&all, &self.p)
        }
    }

    fn minus(&self, a: &[u32], b: &[u32]) -> Limbs {
        less(a, b, &self.p)
    }

    /// What y² is at this x.
    fn square_at(&self, x: &[u32]) -> Limbs {
        self.plus(&self.times(&self.plus(&self.times(x, x), &self.a), x), &self.b)
    }

    pub fn has(&self, (x, y): &(Limbs, Limbs)) -> bool {
        let fits = compared(x, &self.p) == Less && compared(y, &self.p) == Less;
        fits && self.times(y, y) == self.square_at(x)
    }

    fn doubled(&self, [x, old, z]: &Thrice) -> Thrice {
        if z.is_empty() || old.is_empty() {
            return Default::default();
        }
        let t = |a: &[u32], b: &[u32]| self.times(a, b);
        let yy = t(old, old);
        let s = t(&[4], &t(x, &yy));
        let (xx, zz) = (t(x, x), t(z, z));
        let m = self.plus(&t(&[3], &xx), &t(&self.a, &t(&zz, &zz)));
        let new = self.minus(&t(&m, &m), &t(&[2], &s));
        let y = self.minus(&t(&m, &self.minus(&s, &new)), &t(&[8], &t(&yy, &yy)));
        [new, y, t(&[2], &t(old, z))]
    }

    fn added(&self, a: &Thrice, b: &Thrice) -> Thrice {
        if a[2].is_empty() {
            return b.clone();
        }
        if b[2].is_empty() {
            return a.clone();
        }
        let t = |a: &[u32], b: &[u32]| self.times(a, b);
        let (za, zb) = (t(&a[2], &a[2]), t(&b[2], &b[2]));
        let (ua, ub) = (t(&a[0], &zb), t(&b[0], &za));
        let (sa, sb) = (t(&a[1], &t(&zb, &b[2])), t(&b[1], &t(&za, &a[2])));
        let (h, r) = (self.minus(&ub, &ua), self.minus(&sb, &sa));
        if h.is_empty() {
            return if r.is_empty() { self.doubled(a) } else { Default::default() };
        }
        let hh = t(&h, &h);
        let (hhh, v) = (t(&h, &hh), t(&ua, &hh));
        let x = self.minus(&self.minus(&t(&r, &r), &hhh), &t(&[2], &v));
        let y = self.minus(&t(&r, &self.minus(&v, &x)), &t(&sa, &hhh));
        let z = t(&t(&a[2], &b[2]), &h);
        [x, y, z]
    }

    fn thrice(point: &Point) -> Thrice {
        point.as_ref().map_or(Default::default(), |(x, y)| [x.clone(), y.clone(), vec![1]])
    }

    fn flat(&self, [x, y, z]: &Thrice) -> Point {
        let i = inverse(z, &self.p)?;
        let ii = self.times(&i, &i);
        (!z.is_empty()).then(|| (self.times(x, &ii), self.times(y, &self.times(&ii, &i))))
    }

    fn goes(&self, n: &[u32], point: &Point) -> Thrice {
        let one = Curve::thrice(point);
        (0..bits(n)).rev().fold(Default::default(), |all, i| {
            let all = self.doubled(&all);
            if bit(n, i) {
                self.added(&all, &one)
            } else {
                all
            }
        })
    }

    /// From 1 to below the order.
    pub fn drawn(&self, random: &mut Stream) -> Limbs {
        loop {
            // Half of them at least are below it.
            let size = bits(&self.order);
            let mut all = random.takes(size.div_ceil(8));
            all[0] &= 0xff >> (all.len() * 8 - size);
            let n = from_bytes(&all);
            if !n.is_empty() && compared(&n, &self.order) == Less {
                return n;
            }
        }
    }

    /// So often this point.
    pub fn multiplied(&self, n: &[u32], point: &Point) -> Point {
        self.flat(&self.goes(n, point))
    }

    pub fn generated(&self, n: &[u32]) -> Point {
        self.multiplied(n, &Some(self.g.clone()))
    }

    /// The sum of two points.
    pub fn both(&self, a: &Point, b: &Point) -> Point {
        self.flat(&self.added(&Curve::thrice(a), &Curve::thrice(b)))
    }

    /// X9.62's form, not compressed.
    pub fn written(&self, (x, y): &(Limbs, Limbs)) -> Vec<u8> {
        let part = |n: &Limbs| to_bytes(n, self.size()).expect("less than p");
        [vec![4], part(x), part(y)].concat()
    }

    pub fn read(&self, bytes: &[u8]) -> Option<(Limbs, Limbs)> {
        let (size, form) = (self.size(), *bytes.first()?);
        let all = match form {
            4 if bytes.len() == 1 + 2 * size => (from_bytes(&bytes[1..=size]), from_bytes(&bytes[1 + size..])),
            2 | 3 if bytes.len() == 1 + size => {
                let x = from_bytes(&bytes[1..]);
                if compared(&x, &self.p) != Less {
                    return None;
                }
                let y = self.root(&self.square_at(&x))?;
                let is_odd = form == 3;
                if y.is_empty() && is_odd {
                    return None;
                }
                let y = if bit(&y, 0) == is_odd { y } else { difference(&self.p, &y) };
                (x, y)
            }
            _ => return None,
        };
        self.has(&all).then_some(all)
    }

    /// By the way of Tonelli and Shanks, as P-224's p is one more than many twos.
    fn root(&self, n: &[u32]) -> Option<Limbs> {
        let to = |n: &[u32], by: &[u32]| power(n, by, &self.p).expect("not by nought");
        let less_one = difference(&self.p, &[1]);
        if n.is_empty() {
            return Some(vec![]);
        }
        let half = halved(&less_one, 1);
        if to(n, &half) != [1] {
            return None;
        }
        let twos = (0..).find(|i| bit(&less_one, *i)).expect("some bit");
        let odd = halved(&less_one, twos);
        let none = (2..).map(|i| vec![i]).find(|i| to(i, &half) == less_one).expect("half of them are none");
        let (mut left, mut c) = (twos, to(&none, &odd));
        let (mut t, mut r) = (to(n, &odd), to(n, &halved(&sum(&odd, &[1]), 1)));
        while t != [1] {
            let (mut i, mut square) = (0, t.clone());
            while square != [1] {
                square = self.times(&square, &square);
                i += 1;
            }
            let by = (i + 1..left).fold(c, |c, _| self.times(&c, &c));
            (left, c) = (i, self.times(&by, &by));
            (t, r) = (self.times(&t, &c), self.times(&r, &by));
        }
        Some(r)
    }

    /// A digest as a number below the order: the first bits of it.
    fn of_digest(&self, digest: &[u8]) -> Limbs {
        let wanted = bits(&self.order);
        let digest = &digest[..digest.len().min(wanted.div_ceil(8))];
        let n = halved(&from_bytes(digest), (digest.len() * 8).saturating_sub(wanted));
        rest(&n, &self.order)
    }

    /// ECDSA with this one random number, from 1 to below the order. Nothing if another is needed.
    pub fn signs(&self, key: &[u32], digest: &[u8], once: &[u32]) -> Option<(Limbs, Limbs)> {
        let n = &self.order;
        let r = rest(&self.generated(once)?.0, n);
        let all = rest(&sum(&self.of_digest(digest), &product(&r, key)), n);
        let s = rest(&product(&inverse(once, n)?, &all), n);
        (!r.is_empty() && !s.is_empty()).then_some((r, s))
    }

    pub fn verifies(&self, key: &(Limbs, Limbs), digest: &[u8], (r, s): &(Limbs, Limbs)) -> bool {
        let n = &self.order;
        if [r, s].iter().any(|i| i.is_empty() || compared(i, n) != Less) {
            return false;
        }
        let Some(back) = inverse(s, n) else { return false };
        let part = |by: &[u32]| rest(&product(&back, by), n);
        let all = self.added(
            &self.goes(&part(&self.of_digest(digest)), &Some(self.g.clone())),
            &self.goes(&part(r), &Some(key.clone())),
        );
        self.flat(&all).is_some_and(|(x, _)| rest(&x, n) == *r)
    }
}

/// Both numbers as they are sent.
pub fn signature((r, s): &(Limbs, Limbs)) -> Vec<u8> {
    der::item(der::SEQUENCE, &[&der::number(r), &der::number(s)])
}

/// 2²⁵⁵ - 19.
fn p25519() -> Limbs {
    let mut p = vec![u32::MAX; 8];
    (p[0], p[7]) = (u32::MAX - 18, i32::MAX as u32);
    p
}

fn from_little(bytes: &[u8]) -> Limbs {
    from_bytes(&bytes.iter().rev().copied().collect::<Vec<_>>())
}

fn little(n: &[u32]) -> [u8; 32] {
    let mut all = to_bytes(n, 32).expect("256 bits");
    all.reverse();
    all.try_into().expect("32")
}

/// RFC 7748. Nothing if all of it is 0.
pub fn x25519(key: &[u8; 32], other: &[u8; 32]) -> Option<[u8; 32]> {
    let p = p25519();
    let t = |a: &[u32], b: &[u32]| rest(&product(a, b), &p);
    let plus = |a: &[u32], b: &[u32]| rest(&sum(a, b), &p);
    let (mut key, mut other) = (*key, *other);
    key[0] &= 248;
    key[31] = key[31] & 127 | 64;
    other[31] &= 127;
    let (n, x) = (from_little(&key), rest(&from_little(&other), &p));
    let mut a = (vec![1], vec![]);
    let mut b = (x.clone(), vec![1]);
    for i in (0..255).rev() {
        let is_set = bit(&n, i);
        if is_set {
            std::mem::swap(&mut a, &mut b);
        }
        let (s, d) = (plus(&a.0, &a.1), less(&a.0, &a.1, &p));
        let (ss, dd) = (t(&s, &s), t(&d, &d));
        let e = less(&ss, &dd, &p);
        let (one, two) = (t(&less(&b.0, &b.1, &p), &s), t(&plus(&b.0, &b.1), &d));
        let (up, down) = (plus(&one, &two), less(&one, &two, &p));
        b = (t(&up, &up), t(&x, &t(&down, &down)));
        a = (t(&ss, &dd), t(&e, &plus(&ss, &t(&[121665], &e))));
        if is_set {
            std::mem::swap(&mut a, &mut b);
        }
    }
    let found = t(&a.0, &inverse(&a.1, &p).unwrap_or_default());
    (!found.is_empty()).then(|| little(&found))
}

pub fn x25519_public(key: &[u8; 32]) -> [u8; 32] {
    let mut nine = [0; 32];
    nine[0] = 9;
    x25519(key, &nine).expect("the base's order is no divisor of a key")
}

/// Ed25519's curve, -x² + y² = 1 + dx²y². RFC 8032.
struct Edwards {
    p: Limbs,
    d: Limbs,
    order: Limbs,
}

/// X, Y, Z and T, where the point is at X/Z and Y/Z, and T is XY/Z.
type Fourth = [Limbs; 4];

impl Edwards {
    fn new() -> Edwards {
        let p = p25519();
        let part = inverse(&[121666], &p).expect("p is a prime");
        let d = rest(&product(&difference(&p, &[121665]), &part), &p);
        let order = hex("1000000000000000000000000000000014def9dea2f79cd65812631a5cf5d3ed");
        Edwards { p, d, order }
    }

    fn t(&self, a: &[u32], b: &[u32]) -> Limbs {
        rest(&product(a, b), &self.p)
    }

    fn base(&self) -> Fourth {
        // y is 4/5, and x is even.
        let y = self.t(&[4], &inverse(&[5], &self.p).expect("p is a prime"));
        self.read(&little(&y)).expect("on the curve")
    }

    fn added(&self, a: &Fourth, b: &Fourth) -> Fourth {
        let plus = |a: &[u32], b: &[u32]| rest(&sum(a, b), &self.p);
        let minus = |a: &[u32], b: &[u32]| less(a, b, &self.p);
        let down = self.t(&minus(&a[1], &a[0]), &minus(&b[1], &b[0]));
        let up = self.t(&plus(&a[1], &a[0]), &plus(&b[1], &b[0]));
        let c = self.t(&self.t(&a[3], &[2]), &self.t(&b[3], &self.d));
        let d = self.t(&self.t(&a[2], &[2]), &b[2]);
        let (e, f, g, h) = (minus(&up, &down), minus(&d, &c), plus(&d, &c), plus(&up, &down));
        [self.t(&e, &f), self.t(&g, &h), self.t(&f, &g), self.t(&e, &h)]
    }

    fn multiplied(&self, n: &[u32], point: &Fourth) -> Fourth {
        let none = [vec![], vec![1], vec![1], vec![]];
        (0..bits(n)).rev().fold(none, |all, i| {
            let all = self.added(&all, &all);
            if bit(n, i) {
                self.added(&all, point)
            } else {
                all
            }
        })
    }

    fn written(&self, [x, y, z, _]: &Fourth) -> [u8; 32] {
        let back = inverse(z, &self.p).expect("never 0");
        let mut all = little(&self.t(y, &back));
        all[31] |= (bit(&self.t(x, &back), 0) as u8) << 7;
        all
    }

    fn read(&self, bytes: &[u8; 32]) -> Option<Fourth> {
        let (is_odd, mut bytes) = (bytes[31] >> 7 == 1, *bytes);
        bytes[31] &= 127;
        let y = rest(&from_little(&bytes), &self.p);
        let yy = self.t(&y, &y);
        let over = less(&yy, &[1], &self.p);
        let under = rest(&sum(&self.t(&self.d, &yy), &[1]), &self.p);
        let square = self.t(&over, &inverse(&under, &self.p)?);
        // p is 5 more than eights, so this is a root of it or of what stands on the other side of 0.
        let to = |n: &[u32], by: &[u32]| power(n, by, &self.p).expect("not by nought");
        let mut x = to(&square, &halved(&sum(&self.p, &[3]), 3));
        if self.t(&x, &x) != square {
            x = self.t(&x, &to(&[2], &halved(&self.p, 2)));
        }
        if self.t(&x, &x) != square {
            return None;
        }
        if bit(&x, 0) != is_odd {
            x = less(&[], &x, &self.p);
        }
        let t = self.t(&x, &y);
        Some([x, y, vec![1], t])
    }

    fn digest(&self, parts: &[&[u8]]) -> Limbs {
        rest(&from_little(&Kind::Sha512.of(&parts.concat())), &self.order)
    }
}

/// The number that the seed stands for, and what signatures begin with.
fn parts_of_seed(seed: &[u8]) -> (Limbs, Vec<u8>) {
    let mut all = Kind::Sha512.of(seed);
    all[0] &= 248;
    all[31] = all[31] & 63 | 64;
    (from_little(&all[..32]), all[32..].to_vec())
}

pub fn ed25519_public(seed: &[u8; 32]) -> [u8; 32] {
    let e = Edwards::new();
    e.written(&e.multiplied(&parts_of_seed(seed).0, &e.base()))
}

pub fn ed25519_signs(seed: &[u8; 32], public: &[u8; 32], text: &[u8]) -> Vec<u8> {
    let (e, (key, begins)) = (Edwards::new(), parts_of_seed(seed));
    let once = e.digest(&[&begins, text]);
    let first = e.written(&e.multiplied(&once, &e.base()));
    let part = e.digest(&[&first, public, text]);
    let second = rest(&sum(&once, &product(&part, &key)), &e.order);
    [first, little(&second)].concat()
}

pub fn ed25519_verifies(public: &[u8; 32], text: &[u8], signature: &[u8]) -> bool {
    let e = Edwards::new();
    let Some((first, second)) = signature.split_at_checked(32).filter(|s| s.1.len() == 32) else { return false };
    let second = from_little(second);
    let Some(mut key) = e.read(public).filter(|_| compared(&second, &e.order) == Less) else { return false };
    let part = e.digest(&[first, public, text]);
    for i in [0, 3] {
        key[i] = less(&[], &key[i], &e.p);
    }
    let all = e.added(&e.multiplied(&second, &e.base()), &e.multiplied(&part, &key));
    e.written(&all) == first
}

#[cfg(test)]
mod tests {
    use super::*;

    fn bytes(digits: &str) -> Vec<u8> {
        (0..digits.len()).step_by(2).map(|i| u8::from_str_radix(&digits[i..i + 2], 16).unwrap()).collect()
    }

    /// So often a generator as its order is nothing, and once less is the generator on the other side.
    #[test]
    fn each_curve_goes_round() {
        for i in 1..=NAMED.len() {
            let c = Curve::by_number(i);
            assert!(c.has(&c.g), "{}", NAMED[i - 1].0);
            assert_eq!(c.generated(&c.order), None);
            let (x, y) = c.generated(&difference(&c.order, &[1])).unwrap();
            assert_eq!((&x, sum(&y, &c.g.1)), (&c.g.0, c.p.clone()));
            let mut short = vec![2 | bit(&y, 0) as u8];
            short.extend(to_bytes(&x, c.size()).unwrap());
            assert_eq!(c.read(&short), Some((x, y)));
        }
    }

    /// From RFC 6979, A.2.5: "sample", with SHA-256.
    #[test]
    fn a_signature_is_that_of_the_standard() {
        let c = Curve::named("prime256v1").unwrap();
        let key = hex("c9afa9d845ba75166b5c215767b1d6934e50c3db36e89b127b8a622b120f6721");
        let once = hex("a6e3c57dd01abe90086538398355dd4c3b17aa873382b0f24d6129493d8aad60");
        let digest = Kind::Sha256.of(b"sample");
        let made = c.signs(&key, &digest, &once).unwrap();
        assert_eq!(made.0, hex("efd48b2aacb6a8fd1140dd9cd45e81d69d2c877b56aaf991c34d0ea84eaf3716"));
        assert_eq!(made.1, hex("f7cb1c942d657c41d436c7a1b6e29f65f3e900dbb9aff4064dc4ab2f843acda8"));
        let public = c.generated(&key).unwrap();
        assert!(c.verifies(&public, &digest, &made));
        assert!(!c.verifies(&public, &Kind::Sha256.of(b"other"), &made));
    }

    /// From RFC 7748, and RFC 8032, 7.1.
    #[test]
    fn curve_25519_is_that_of_the_standards() {
        let all = |s: &str| <[u8; 32]>::try_from(bytes(s)).unwrap();
        // RFC 7748, 5.2: one round from the base, by itself.
        let mut nine = [0; 32];
        nine[0] = 9;
        let once = x25519(&nine, &nine).unwrap();
        assert_eq!(once, all("422c8e7a6227d7bca1350b3e2bb7279f7897b87bb6854b783c60e80311ae3079"));
        let seed = all("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60");
        let public = ed25519_public(&seed);
        assert_eq!(public, all("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a"));
        let signed = ed25519_signs(&seed, &public, b"");
        assert_eq!(signed[..32], bytes("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155"));
        assert!(ed25519_verifies(&public, b"", &signed) && !ed25519_verifies(&public, b"x", &signed));
        // Both get the same.
        let (one, two) = ([7; 32], [9; 32]);
        assert_eq!(x25519(&one, &x25519_public(&two)), x25519(&two, &x25519_public(&one)));
        assert_eq!(x25519(&one, &[0; 32]), None);
    }
}
