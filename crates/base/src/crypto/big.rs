//! Whole numbers of any size, as libraries in C have them: 32 bits each, the lowest first, and no 0 at the end.

use std::cmp::Ordering;

pub type Limbs = Vec<u32>;

pub fn trimmed(mut of: Limbs) -> Limbs {
    of.truncate(of.iter().rposition(|n| *n != 0).map_or(0, |i| i + 1));
    of
}

pub fn compared(a: &[u32], b: &[u32]) -> Ordering {
    a.len().cmp(&b.len()).then_with(|| a.iter().rev().cmp(b.iter().rev()))
}

pub fn product(a: &[u32], b: &[u32]) -> Limbs {
    let mut all = vec![0; a.len() + b.len()];
    for (i, x) in a.iter().enumerate() {
        let mut carry = 0;
        for (j, y) in b.iter().enumerate() {
            let sum = *x as u64 * *y as u64 + all[i + j] as u64 + carry;
            (all[i + j], carry) = (sum as u32, sum >> 32);
        }
        all[i + b.len()] = carry as u32;
    }
    trimmed(all)
}

/// All of them by so many bits, less than 32, to the left, and one more.
fn moved(of: &[u32], by: u32) -> Limbs {
    let mut above = 0;
    let mut all: Limbs = of
        .iter()
        .map(|n| {
            let wide = (*n as u64) << by | above;
            above = wide >> 32;
            wide as u32
        })
        .collect();
    all.push(above as u32);
    all
}

/// How often it goes, and what is left. None: by nought.
pub fn divided(of: &[u32], by: &[u32]) -> Option<(Limbs, Limbs)> {
    let top = *by.last()?;
    if compared(of, by) == Ordering::Less {
        return Some((vec![], of.to_vec()));
    }
    if let [by] = by {
        let (mut times, mut left) = (vec![0; of.len()], 0);
        for (i, n) in of.iter().enumerate().rev() {
            let n = left << 32 | *n as u64;
            (times[i], left) = ((n / *by as u64) as u32, n % *by as u64);
        }
        return Some((trimmed(times), trimmed(vec![left as u32])));
    }
    // As on paper, a digit of 32 bits at a time. Each is guessed from the upper ones, which is at most two too many once
    // the divisor's highest bit is set.
    let (shift, n) = (top.leading_zeros(), by.len());
    let (mut left, by) = (moved(of, shift), trimmed(moved(by, shift)));
    let mut times = vec![0; of.len() - n + 1];
    for j in (0..times.len()).rev() {
        let upper = (left[j + n] as u64) << 32 | left[j + n - 1] as u64;
        let (mut guess, mut rest) = (upper / by[n - 1] as u64, upper % by[n - 1] as u64);
        while guess >> 32 != 0 || guess * by[n - 2] as u64 > (rest << 32 | left[j + n - 2] as u64) {
            guess -= 1;
            rest += by[n - 1] as u64;
            if rest >> 32 != 0 {
                break;
            }
        }
        let (mut carry, mut borrow) = (0, 0i64);
        for i in 0..=n {
            let part = guess * by.get(i).copied().unwrap_or(0) as u64 + carry;
            carry = part >> 32;
            let less = left[i + j] as i64 - (part as u32) as i64 + borrow;
            (left[i + j], borrow) = (less as u32, less >> 32);
        }
        if borrow < 0 {
            guess -= 1;
            let mut carry = 0;
            for i in 0..=n {
                let sum = left[i + j] as u64 + by.get(i).copied().unwrap_or(0) as u64 + carry;
                (left[i + j], carry) = (sum as u32, sum >> 32);
            }
        }
        times[j] = guess as u32;
    }
    let left = (0..n).map(|i| ((left[i] as u64 | (left[i + 1] as u64) << 32) >> shift) as u32).collect();
    Some((trimmed(times), trimmed(left)))
}

/// The remainder of a power. None: by nought.
pub fn power(of: &[u32], to: &[u32], by: &[u32]) -> Option<Limbs> {
    let rest = |n: &[u32]| Some(divided(n, by)?.1);
    let (of, mut all) = (rest(of)?, rest(&[1])?);
    for bit in (0..to.len() * 32).rev() {
        all = rest(&product(&all, &all))?;
        if to[bit / 32] >> (bit % 32) & 1 == 1 {
            all = rest(&product(&all, &of))?;
        }
    }
    Some(all)
}

/// From bytes, the highest first.
pub fn from_bytes(bytes: &[u8]) -> Limbs {
    trimmed(bytes.rchunks(4).map(|b| b.iter().fold(0, |n, b| n << 8 | *b as u32)).collect())
}

/// In so many bytes, the highest first. None if it is larger.
pub fn to_bytes(of: &[u32], size: usize) -> Option<Vec<u8>> {
    if bits(of).div_ceil(8) > size {
        return None;
    }
    let mut all: Vec<u8> = of.iter().flat_map(|n| n.to_le_bytes()).collect();
    all.resize(size, 0);
    all.reverse();
    Some(all)
}

/// How many it takes, without zeros in front.
pub fn bits(of: &[u32]) -> usize {
    of.last().map_or(0, |n| of.len() * 32 - n.leading_zeros() as usize)
}

pub fn bit(of: &[u32], n: usize) -> bool {
    of.get(n / 32).is_some_and(|w| w >> (n % 32) & 1 == 1)
}

pub fn sum(a: &[u32], b: &[u32]) -> Limbs {
    let mut carry = 0;
    let digits = (0..=a.len().max(b.len())).map(|i| {
        let n = a.get(i).copied().unwrap_or(0) as u64 + b.get(i).copied().unwrap_or(0) as u64 + carry;
        carry = n >> 32;
        n as u32
    });
    trimmed(digits.collect())
}

/// The second is no larger.
pub fn difference(a: &[u32], b: &[u32]) -> Limbs {
    let mut borrow = 0;
    let digits = (0..a.len()).map(|i| {
        let n = a[i] as i64 - b.get(i).copied().unwrap_or(0) as i64 + borrow;
        borrow = n >> 32;
        n as u32
    });
    trimmed(digits.collect())
}

/// By so many bits.
pub fn halved(of: &[u32], by: usize) -> Limbs {
    let (words, by) = (by / 32, by % 32);
    let of = of.get(words..).unwrap_or(&[]);
    trimmed(
        (0..of.len())
            .map(|i| ((of[i] as u64 | (of.get(i + 1).copied().unwrap_or(0) as u64) << 32) >> by) as u32)
            .collect(),
    )
}

/// What is left of one by another, which isn't 0.
pub fn rest(of: &[u32], by: &[u32]) -> Limbs {
    divided(of, by).expect("not by nought").1
}

/// That which times this leaves 1. None if both have a divisor in common.
pub fn inverse(of: &[u32], by: &[u32]) -> Option<Limbs> {
    // Each is so often the number, without what makes a multiple of the modulus.
    let (mut a, mut b) = (by.to_vec(), rest(of, by));
    let (mut x, mut y) = (vec![], rest(&[1], by));
    while !b.is_empty() {
        let (times, left) = divided(&a, &b)?;
        let z = less(&x, &rest(&product(&times, &y), by), by);
        (a, b, x, y) = (b, left, y, z);
    }
    (a == [1]).then_some(x)
}

/// Both less than the modulus.
pub fn less(a: &[u32], b: &[u32], by: &[u32]) -> Limbs {
    if compared(a, b) == Ordering::Less {
        difference(&sum(a, by), b)
    } else {
        difference(a, b)
    }
}

pub fn common_divisor(a: &[u32], b: &[u32]) -> Limbs {
    let (mut a, mut b) = (a.to_vec(), b.to_vec());
    while !b.is_empty() {
        (a, b) = (b.clone(), rest(&a, &b));
    }
    a
}

/// By the test of Miller and Rabin with these, and none that it isn't by.
pub fn is_prime(n: &[u32], with: &[Limbs]) -> bool {
    if matches!(n, [] | [1]) {
        return false;
    }
    for p in (2u32..2000).filter(|p| (2..*p).take_while(|d| d * d <= *p).all(|d| p % d != 0)) {
        if n.iter().rev().fold(0, |left, w| (left << 32 | *w as u64) % p as u64) == 0 {
            return n == [p];
        }
    }
    let less_one = difference(n, &[1]);
    let twos = (0..).find(|i| bit(&less_one, *i)).expect("some bit");
    let odd = halved(&less_one, twos);
    with.iter().all(|a| {
        let mut x = power(a, &odd, n).expect("not by nought");
        let mut last = x == [1];
        for _ in 0..twos {
            last |= x == less_one;
            x = rest(&product(&x, &x), n);
        }
        last
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    /// With digits of few kinds, which the guesses are wrong for most often.
    #[test]
    fn what_goes_so_often_and_what_is_left_make_the_whole() {
        let digits = [0, 1, 0x7fff_ffff, 0x8000_0000, 0x8000_0001, u32::MAX - 1, u32::MAX];
        let number = |mut n: usize, size: usize| {
            let mut all = vec![];
            (0..size).for_each(|_| {
                all.push(digits[n % 7]);
                n /= 7;
            });
            trimmed(all)
        };
        for a in 0..7usize.pow(4) {
            for b in 1..7usize.pow(3) {
                let (a, b) = (number(a, 4), number(b, 3));
                let (times, left) = divided(&a, &b).unwrap();
                assert!(compared(&left, &b).is_lt(), "{a:x?} {b:x?}");
                assert_eq!(sum(&product(&times, &b), &left), a, "{a:x?} {b:x?}");
            }
        }
        assert_eq!(divided(&[1], &[]), None);
        assert_eq!(power(&[3], &[200], &[1_000_003]), Some(vec![(0..200).fold(1u64, |n, _| n * 3 % 1_000_003) as u32]));
    }
}
