//! What HotSpot's code for large numbers makes of rows of their digits, and for Base64 of its characters.

use crate::jvm::intrinsics::rows::Row;
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use serde::{Deserialize, Serialize};
use Ins::*;

/// Of [rows](crate::jvm::intrinsics::rows), the last on top, it makes another, for the array and the index below them.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Number {
    /// Two numbers with their highest digits first: their product.
    Product,
    /// One: its square.
    Square,
    /// A digit, a number and part of another: the number times the digit is added. Under the row it leaves what is over.
    Added,
    /// A digit, two numbers and an odd one, all as long: the product by Montgomery's way, modulo the last. The digit is what
    /// that one's lowest has to be multiplied by to be -1.
    Montgomery,
    /// The same with one number, for its square.
    MontgomerySquare,
    /// How many bits, and a number: it goes left, and has one digit less.
    Left,
    Right,
    /// Two of five digits of 52 bits, the lowest first: the product by Montgomery's way, modulo the prime of the curve P-256.
    P256,
    /// 1 or 0, and two numbers: the second, or the first.
    Chosen,
    /// Whether it is for a URL, and three bytes: four characters.
    Encoded,
    /// The same with four characters: three bytes, or if one of them stands for nothing, none.
    Decoded,
}

impl Number {
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots) {
        let e = match self {
            Number::P256 | Number::Chosen => Element::Wide,
            Number::Encoded | Number::Decoded => Element::Byte,
            _ => Element::Int,
        };
        let take = |slots: &mut Slots| {
            let row = slots.take_row(jvm, e);
            slots.leave(2);
            row
        };
        let b = take(slots);
        let made = match self {
            Number::Product => product(&take(slots), &b),
            Number::Square => product(&b, &b),
            Number::Montgomery | Number::MontgomerySquare => {
                let second = take(slots);
                let first = if self == Number::Montgomery { take(slots) } else { second.clone() };
                montgomery(&first, &second, &b, slots.pop().unwrap_or(0) as u32)
            }
            Number::P256 => p256(&take(slots), &b).to_vec(),
            Number::Added => {
                let a = take(slots);
                let by = slots.pop().unwrap_or(0) as u32;
                let (sum, over) = added(&b, &a, by);
                // Below the array and the index.
                let at = slots.len() - 3;
                slots.set(at, over as i32 as i64);
                sum
            }
            Number::Left | Number::Right => {
                let by = slots.pop().unwrap_or(0) as u32;
                let by = if self == Number::Left { by } else { 32 - by };
                b.windows(2).map(|w| ((w[0] << 32 | w[1] as u32 as u64) << by) >> 32 & 0xffff_ffff).collect()
            }
            Number::Chosen => {
                let a = take(slots);
                if slots.pop() == Some(1) {
                    b
                } else {
                    a
                }
            }
            Number::Encoded => {
                let last = if slots.pop() == Some(1) { b"-_" } else { b"+/" };
                let bits = b.iter().fold(0, |bits, b| bits << 8 | *b as u8 as usize);
                let of = |n: usize| match n as u8 {
                    n @ 0..26 => b'A' + n,
                    n @ 26..52 => b'a' + n - 26,
                    n @ 52..62 => b'0' + n - 52,
                    n => last[n as usize - 62],
                };
                (0..4).rev().map(|i| of(bits >> (6 * i) & 0x3f) as u64).collect()
            }
            Number::Decoded => {
                let last = if slots.pop() == Some(1) { b"-_" } else { b"+/" };
                let of = |b: u8| match b {
                    b'A'..=b'Z' => Some(b - b'A'),
                    b'a'..=b'z' => Some(b - b'a' + 26),
                    b'0'..=b'9' => Some(b - b'0' + 52),
                    b => last.iter().position(|l| *l == b).map(|i| i as u8 + 62),
                };
                let bits = b.iter().try_fold(0u32, |bits, b| Some(bits << 6 | of(*b as u8)? as u32));
                bits.map_or(vec![], |bits| bits.to_be_bytes()[1..].iter().map(|b| *b as u64).collect())
            }
        };
        slots.give_row(jvm, e, &made);
    }
}

const LOW: u64 = 0xffff_ffff;

/// `b` times a digit is added to the lowest digits of `a`, which are as many; and what is over.
fn added(a: &[u64], b: &[u64], by: u32) -> (Vec<u64>, u32) {
    let (mut sum, mut over) = (a.to_vec(), 0);
    for (a, b) in sum.iter_mut().zip(b).rev() {
        let p = (b & LOW) * by as u64 + (*a & LOW) + over;
        (*a, over) = (p & LOW, p >> 32);
    }
    (sum, over as u32)
}

fn product(a: &[u64], b: &[u64]) -> Vec<u64> {
    let mut all = vec![0; a.len() + b.len()];
    for (i, digit) in a.iter().enumerate().rev() {
        let (sum, over) = added(&all[i + 1..i + 1 + b.len()], b, *digit as u32);
        all[i + 1..i + 1 + b.len()].copy_from_slice(&sum);
        all[i] = over as u64;
    }
    all
}

/// `a * b / 2^bits` modulo `n`, where all have so many bits. `inverse * n` is -1 modulo 2³².
fn montgomery(a: &[u64], b: &[u64], n: &[u64], inverse: u32) -> Vec<u64> {
    let count = n.len();
    // A digit is loaded with its sign.
    let n: Vec<u64> = n.iter().map(|digit| digit & LOW).collect();
    let mut all = product(a, b);
    let mut top = 0;
    for low in (count..2 * count).rev() {
        // So many of `n` make the lowest digit 0.
        let (sum, carry) = added(&all[low + 1 - count..=low], &n, (all[low] as u32).wrapping_mul(inverse));
        all[low + 1 - count..=low].copy_from_slice(&sum);
        let mut over = carry as u64;
        for digit in all[..=low - count].iter_mut().rev() {
            over += *digit & LOW;
            *digit = over & LOW;
            over >>= 32;
        }
        top += over;
    }
    all.truncate(count);
    // From here on the highest digit may have more than its 32 bits.
    all[0] += top << 32;
    while all[0] > LOW || all >= n {
        let mut under = 0;
        for (i, (digit, n)) in all.iter_mut().zip(&n).enumerate().rev() {
            let less = (*digit as i64) - (*n as i64) + under;
            (*digit, under) = if i == 0 { (less as u64, 0) } else { (less as u64 & LOW, less >> 32) };
        }
    }
    all
}

/// The prime 2²⁵⁶ - 2²²⁴ + 2¹⁹² + 2⁹⁶ - 1.
const PRIME: [u64; 5] = [0xf_ffff_ffff_ffff, 0xfff_ffff_ffff, 0, 0x10_0000_0000, 0xffff_ffff_0000];
const DIGIT: u64 = (1 << 52) - 1;

/// `a * b / 2²⁶⁰`, less than the prime.
fn p256(a: &[u64], b: &[u64]) -> [u64; 5] {
    let mut sum = [0u128; 6];
    for a in a {
        for (s, b) in sum.iter_mut().zip(b) {
            *s += *a as u128 * *b as u128;
        }
        // The prime is -1 modulo 2⁵², so that so many of it make the lowest digit 0, which goes.
        let n = sum[0] as u64 & DIGIT;
        for (s, p) in sum.iter_mut().zip(PRIME) {
            *s += n as u128 * p as u128;
        }
        let over = sum[0] >> 52;
        sum.rotate_left(1);
        (sum[0], sum[5]) = (sum[0] + over, 0);
    }
    let mut over = 0;
    let all: [u64; 5] = std::array::from_fn(|i| {
        let s = sum[i] + over;
        over = if i < 4 { s >> 52 } else { 0 };
        if i < 4 {
            s as u64 & DIGIT
        } else {
            s as u64
        }
    });
    let mut under = 0;
    let less: [i64; 5] = std::array::from_fn(|i| {
        let s = all[i] as i64 - PRIME[i] as i64 + under;
        under = s >> 52;
        if i < 4 {
            s & DIGIT as i64
        } else {
            s
        }
    });
    if less[4] < 0 {
        all
    } else {
        less.map(|d| d as u64)
    }
}

impl Jvm {
    /// `implMultiplyToLen(int[] a, int digits, int[] b, int digits, int[] to)`, which makes a new array if that is too small.
    pub(crate) fn times(&mut self) -> Vec<Ins> {
        let both = [Local(1), Local(3), Do(Ty::Int, self::Do::Add)];
        let mut code = Code::new(&[Local(4), If(self::If::Eq, label(0)), Local(4), Length]);
        code.add(&both).add(&[IfTwo(self::If::Ge, label(1))]);
        code.mark(0).add(&both).add(&[self.refer(Ref::NewArray("[I".into())), SetLocal(4)]);
        code.mark(1).add(&[Local(4), Const(0)]);
        for array in [0, 2] {
            code.add(&[Local(array), Const(0), Local(array + 1), Const(0), Ins::Row(Row::Load(Element::Int))]);
        }
        code.add(&[Ins::Number(Number::Product), Const(0), Ins::Row(Row::Store(Element::Int)), Local(4), ReturnValue])
            .end()
    }

    /// `implSquareToLen(int[] a, int digits, int[] to, int digits)`.
    pub(crate) fn square(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Local(2), Const(0), Local(0), Const(0), Local(1), Const(0)]);
        code.add(&[Ins::Row(Row::Load(Element::Int)), Ins::Number(Number::Square)]);
        code.add(&[Const(0), Ins::Row(Row::Store(Element::Int)), Local(2), ReturnValue]).end()
    }

    /// `implMontgomeryMultiply(int[] a, int[] b, int[] n, int digits, long inverse, int[] to)`, and without `b` for a square.
    pub(crate) fn by_montgomery(&mut self, is_square: bool) -> Vec<Ins> {
        let (numbers, kind): (&[u16], _) =
            if is_square { (&[0, 1], Number::MontgomerySquare) } else { (&[0, 1, 2], Number::Montgomery) };
        let digits = numbers.len() as u16;
        let to = digits + 3;
        let mut code = Code::new(&[Local(to), Const(0), Local(digits + 1)]);
        for array in numbers {
            code.add(&[Local(*array), Const(0), Local(digits), Const(0), Ins::Row(Row::Load(Element::Int))]);
        }
        code.add(&[Ins::Number(kind), Const(0), Ins::Row(Row::Store(Element::Int)), Local(to), ReturnValue]).end()
    }

    /// `implMulAdd(int[] to, int[] a, int before the end, int digits, int by)`: what is over.
    pub(crate) fn times_and_added(&mut self) -> Vec<Ins> {
        let first = 5;
        let mut code = Code::new(&[Local(0), Length, Local(2), Do(Ty::Int, self::Do::Sub), Local(3)]);
        code.add(&[Do(Ty::Int, self::Do::Sub), SetLocal(first), Const(0), Local(0), Local(first), Local(4)]);
        code.add(&[Local(1), Const(0), Local(3), Const(0), Ins::Row(Row::Load(Element::Int))]);
        code.add(&[Local(0), Local(first), Local(3), Const(0), Ins::Row(Row::Load(Element::Int))]);
        code.add(&[Ins::Number(Number::Added), Const(0), Ins::Row(Row::Store(Element::Int)), ReturnValue]).end()
    }

    /// `shiftLeftImplWorker(int[] to, int[] from, int at, int bits, int digits)`, and to the right, where the first digit to
    /// store has nothing before it or not, by `at`.
    pub(crate) fn shift(&mut self, kind: Number) -> Vec<Ins> {
        let mut code = Code::new(&[Local(0), Local(2), Local(3), Local(1), Const(0), Local(4), Const(1)]);
        code.add(&[Do(Ty::Int, self::Do::Add), Const(0), Ins::Row(Row::Load(Element::Int)), Ins::Number(kind)]);
        code.add(&[Const(0), Ins::Row(Row::Store(Element::Int)), Return]).end()
    }

    /// `MontgomeryIntegerPolynomialP256.mult(long[] a, long[] b, long[] to)`.
    pub(crate) fn times_on_p256(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Local(3), Const(0)]);
        for array in [1, 2] {
            code.add(&[Local(array), Const(0), Const(5), Const(0), Ins::Row(Row::Load(Element::Wide))]);
        }
        code.add(&[Ins::Number(Number::P256), Const(0), Ins::Row(Row::Store(Element::Wide)), Return]).end()
    }

    /// `IntegerPolynomial.conditionalAssign(int whether, long[] to, long[] from)`: `to` is stored to always.
    pub(crate) fn chosen(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Local(1), Const(0), Local(0)]);
        for array in [1, 2] {
            code.add(&[Local(array), Const(0), Local(1), Length, Const(0), Ins::Row(Row::Load(Element::Wide))]);
        }
        code.add(&[Ins::Number(Number::Chosen), Const(0), Ins::Row(Row::Store(Element::Wide)), Return]).end()
    }

    /// `Base64.Encoder.encodeBlock(byte[] from, int start, int end, byte[] to, int at, boolean for a URL)`.
    pub(crate) fn encoded(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(2), Local(3), IfTwo(self::If::Ge, label(1)), Local(4), Local(5), Local(6)]);
        code.add(&[Local(1), Local(2), Const(3), Const(0), Ins::Row(Row::Load(Element::Byte))]);
        code.add(&[Ins::Number(Number::Encoded), Const(0), Ins::Row(Row::Store(Element::Byte))]);
        code.add(&[Inc(2, 3), Inc(5, 4), Goto(label(0))]).mark(1).add(&[Return]).end()
    }

    /// `Base64.Decoder.decodeBlock(byte[] from, int start, int end, byte[] to, int at, boolean for a URL, boolean)`: how many
    /// bytes it makes, up to four characters of which one stands for nothing. A JVM may stop earlier.
    pub(crate) fn decoded(&mut self) -> Vec<Ins> {
        let start = 8;
        let mut code = Code::new(&[Local(5), SetLocal(start)]);
        code.mark(0).add(&[Local(3), Local(2), Do(Ty::Int, self::Do::Sub), Const(4), IfTwo(self::If::Lt, label(1))]);
        code.add(&[Local(4), Local(5), Local(6), Local(1), Local(2), Const(4), Const(0)]);
        code.add(&[Ins::Row(Row::Load(Element::Byte)), Ins::Number(Number::Decoded), Dup(1, 0)]);
        code.add(&[If(self::If::Eq, label(1)), Const(0), Ins::Row(Row::Store(Element::Byte))]);
        code.add(&[Inc(2, 4), Inc(5, 3), Goto(label(0))]);
        code.mark(1).add(&[Local(5), Local(start), Do(Ty::Int, self::Do::Sub), ReturnValue]).end()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_product_by_montgomerys_way_undoes_itself() {
        // 2²⁶⁰ and 2⁵²⁰ modulo the prime: times the second gives the number with a factor, and times 1 takes it away.
        let squared = [0x300, 0xf_ffff_fff0_0000, 0xf_fffe_ffff_fffb, 0xf_dfff_ffff_ffff, 0x4ff_ffff];
        let n = [5, 7, 11, 13, 17];
        assert_eq!(p256(&p256(&n, &squared), &[1, 0, 0, 0, 0]), n);
        // 11 * 13⁻¹ modulo 2⁶⁴ - 59, and back. -1/(2⁶⁴ - 59) is 1/59 modulo 2³².
        let (n, inverse) = ([LOW, LOW - 58], 59u32);
        let inverse = (0..5).fold(inverse, |i, _| i.wrapping_mul(2u32.wrapping_sub(inverse.wrapping_mul(i))));
        let made = montgomery(&[7, 11], &[LOW, 13], &n, inverse);
        // As they are loaded, with their signs.
        assert_eq!(montgomery(&[7, 11], &[u64::MAX, 13], &n.map(|digit| digit as i32 as u64), inverse), made);
        // Times 2⁶⁴, which is 59 modulo the number.
        let number = |d: &[u64]| (d[0] as u128) << 32 | d[1] as u128;
        assert_eq!(number(&made) * 59 % number(&n), number(&[7, 11]) * number(&[LOW, 13]) % number(&n));
        assert_eq!(product(&[1, 2], &[LOW, LOW]), [1, 1, LOW - 1, LOW - 1]);
    }
}
