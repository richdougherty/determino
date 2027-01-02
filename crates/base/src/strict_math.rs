//! The functions of `StrictMath` that are native in JDK 17. What they answer is laid down to the last bit: it is what Sun's
//! fdlibm 5.3 gives. So the way that each takes, its polynomials and the order of the sums are fdlibm's; the later JDKs have
//! the same in Java. The notice that comes with it:
//!
//! Copyright (C) 1993, 2004 by Sun Microsystems, Inc. All rights reserved. Developed at SunSoft, a Sun Microsystems, Inc.
//! business. Permission to use, copy, modify, and distribute this software is freely granted, provided that this notice is
//! preserved.

// `x - x` is a NaN for an infinity or a NaN, and a constant has the bits that fdlibm gives it.
#![allow(clippy::eq_op, clippy::approx_constant, clippy::match_overlapping_arm)]

use serde::{Deserialize, Serialize};
use std::f64::consts::{FRAC_PI_2, FRAC_PI_4, PI};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Function {
    Sin,
    Cos,
    Tan,
    Asin,
    Acos,
    Atan,
    Atan2,
    Sinh,
    Cosh,
    Tanh,
    Log,
    Log10,
    Log1p,
    Expm1,
    Exp,
    Pow,
    /// As C libraries have it: a one stays a one whatever the power, and -1 too if it is infinite.
    PowOfC,
    Cbrt,
    Hypot,
    Sqrt,
    Remainder,
}

impl Function {
    /// Of how many numbers.
    pub fn takes(self) -> usize {
        1 + matches!(self, Function::Atan2 | Function::Pow | Function::PowOfC | Function::Hypot | Function::Remainder)
            as usize
    }

    /// By the name of a method that is native in JDK 17.
    pub fn named(name: &str) -> Option<Function> {
        use Function::*;
        Some(match name {
            "sin(D)D" => Sin,
            "cos(D)D" => Cos,
            "tan(D)D" => Tan,
            "asin(D)D" => Asin,
            "acos(D)D" => Acos,
            "atan(D)D" => Atan,
            "atan2(DD)D" => Atan2,
            "sinh(D)D" => Sinh,
            "cosh(D)D" => Cosh,
            "tanh(D)D" => Tanh,
            "log(D)D" => Log,
            "log10(D)D" => Log10,
            "log1p(D)D" => Log1p,
            "expm1(D)D" => Expm1,
            "sqrt(D)D" => Sqrt,
            "IEEEremainder(DD)D" => Remainder,
            _ => return None,
        })
    }

    /// The second argument is of no account where there is one alone. Java leaves open which bits an answer has that isn't a
    /// number: here an argument's, or those that x86-64 makes. Of two, `pow` keeps the first, and the others the second.
    pub fn of(self, x: f64, y: f64) -> f64 {
        let v = self.calculated(x, y);
        let keeps_second = self.takes() == 2 && !matches!(self, Function::Pow | Function::PowOfC) && y.is_nan();
        let (x, y) = if keeps_second { (y, x) } else { (x, y) };
        match (v.is_nan(), x.is_nan(), self.takes() == 2 && y.is_nan()) {
            (false, ..) => v,
            (_, true, _) => f64::from_bits(x.to_bits() | 1 << 51),
            (_, _, true) => f64::from_bits(y.to_bits() | 1 << 51),
            _ => f64::from_bits(0xfff8 << 48),
        }
    }

    fn calculated(self, x: f64, y: f64) -> f64 {
        match self {
            Function::Sin => circle(x, 0),
            Function::Cos => circle(x, 1),
            Function::Tan => tan(x),
            Function::Asin => asin(x),
            Function::Acos => acos(x),
            Function::Atan => atan(x),
            Function::Atan2 => atan2(x, y),
            Function::Sinh => sinh(x),
            Function::Cosh => cosh(x),
            Function::Tanh => tanh(x),
            Function::Log => log(x),
            Function::Log10 => log10(x),
            Function::Log1p => log1p(x),
            Function::Expm1 => expm1(x),
            Function::Exp => exp(x),
            Function::Pow => pow(x, y),
            Function::PowOfC if x == 1.0 || (x == -1.0 && y.is_infinite()) => 1.0,
            Function::PowOfC => pow(x, y),
            Function::Cbrt => cbrt(x),
            Function::Hypot => hypot(x, y),
            Function::Sqrt => x.sqrt(),
            Function::Remainder => remainder(x, y),
        }
    }
}

/// Whether this thread's processor rounds to the nearest number and knows subnormal ones, as Java does and as all begin. A
/// library can change that for its whole process.
pub fn is_usual() -> bool {
    let (one, little) = std::hint::black_box((1.0f64, f64::MIN_POSITIVE));
    let subnormal = std::hint::black_box(little / 4.0);
    one + little == one && one - little == one && subnormal.to_bits() != 0 && subnormal * 4.0 == little
}

/// The upper half of its bits: the sign, the exponent and the first 20 bits behind the point.
fn upper(x: f64) -> i32 {
    (x.to_bits() >> 32) as i32
}

/// The same without the sign, by which the functions tell how large a number is.
fn size(x: f64) -> i32 {
    upper(x) & 0x7fff_ffff
}

fn lower(x: f64) -> u32 {
    x.to_bits() as u32
}

fn with_upper(x: f64, upper: i32) -> f64 {
    f64::from_bits((upper as u32 as u64) << 32 | lower(x) as u64)
}

/// The number without the lower half of its bits, so that products of such are exact.
fn cut(x: f64) -> f64 {
    f64::from_bits(x.to_bits() >> 32 << 32)
}

/// Times 2 to the power of `k`, by its exponent alone.
fn raised(x: f64, k: i32) -> f64 {
    with_upper(x, upper(x).wrapping_add(k << 20))
}

/// Times 2 to the power of `k`, where nothing is lost.
fn scaled(x: f64, k: i32) -> f64 {
    x * f64::from_bits(((1023 + k) as u64) << 52)
}

/// c0 + z * (c1 + z * (c2 + ...))
fn sum(z: f64, all: &[f64]) -> f64 {
    let (last, before) = all.split_last().expect("there are some");
    before.iter().rev().fold(*last, |s, c| c + z * s)
}

const INFINITE: i32 = 0x7ff0_0000;
const ONE: i32 = 0x3ff0_0000;
const HALF_PI_LOW: f64 = 6.123233995736766e-17;
const LN2: (f64, f64) = (0.6931471803691238, 1.9082149292705877e-10);
const TWO54: f64 = 18014398509481984.0;

/// Between a quarter of pi below 0 and above it; `y` is the rest of `x`, 0 if there is none.
fn sin_near(x: f64, y: f64, rest: bool) -> f64 {
    const S: [f64; 6] = [
        -0.16666666666666632,
        0.00833333333332249,
        -0.0001984126982985795,
        2.7557313707070068e-06,
        -2.5050760253406863e-08,
        1.58969099521155e-10,
    ];
    if size(x) < 0x3e40_0000 {
        return x;
    }
    let z = x * x;
    let v = z * x;
    let r = sum(z, &S[1..]);
    if rest {
        x - ((z * (0.5 * y - v * r) - y) - v * S[0])
    } else {
        x + v * (S[0] + z * r)
    }
}

fn cos_near(x: f64, y: f64) -> f64 {
    const C: [f64; 6] = [
        0.0416666666666666,
        -0.001388888888887411,
        2.480158728947673e-05,
        -2.7557314351390663e-07,
        2.087572321298175e-09,
        -1.1359647557788195e-11,
    ];
    let large = size(x);
    if large < 0x3e40_0000 {
        return 1.0;
    }
    let z = x * x;
    let r = z * sum(z, &C);
    if large < 0x3fd3_3333 {
        return 1.0 - (0.5 * z - (z * r - x * y));
    }
    // About a quarter of x, so that 1 less it is exact.
    let q = if large > 0x3fe9_0000 { 0.28125 } else { with_upper(0.0, large - 0x20_0000) };
    (1.0 - q) - ((0.5 * z - q) - (z * r - x * y))
}

const QUARTER: i32 = 0x3fe9_21fb;

fn circle(x: f64, first: i32) -> f64 {
    if size(x) <= QUARTER {
        return if first == 0 { sin_near(x, 0.0, false) } else { cos_near(x, 0.0) };
    }
    if size(x) >= INFINITE {
        return x - x;
    }
    let (n, y, rest) = less_half_pis(x);
    match (n + first) & 3 {
        0 => sin_near(y, rest, true),
        1 => cos_near(y, rest),
        2 => -sin_near(y, rest, true),
        _ => -cos_near(y, rest),
    }
}

/// `turned`: -1 over it is asked for.
fn tan_near(x: f64, y: f64, turned: bool) -> f64 {
    const T: [f64; 13] = [
        0.3333333333333341,
        0.13333333333320124,
        0.05396825397622605,
        0.021869488294859542,
        0.0088632398235993,
        0.0035920791075913124,
        0.0014562094543252903,
        0.0005880412408202641,
        0.0002464631348184699,
        7.817944429395571e-05,
        7.140724913826082e-05,
        -1.8558637485527546e-05,
        2.590730518636337e-05,
    ];
    let (large, is_below) = (size(x), upper(x) < 0);
    // -1 / (w + v), without what a single division loses.
    let turn = |w: f64, v: f64| {
        let (z, a) = (cut(w), -1.0 / w);
        let t = cut(a);
        t + a * ((1.0 + t * z) + t * v)
    };
    if large < 0x3e30_0000 {
        return match (turned, x == 0.0) {
            (true, true) => 1.0 / x.abs(),
            (true, false) => turn(x + y, y - (cut(x + y) - x)),
            (false, _) => x,
        };
    }
    let (mut x, mut y) = (x, y);
    let is_large = large >= 0x3fe5_9428;
    if is_large {
        if is_below {
            (x, y) = (-x, -y);
        }
        x = (FRAC_PI_4 - x) + (3.061616997868383e-17 - y);
        y = 0.0;
    }
    let z = x * x;
    let w = z * z;
    let odd = sum(w, &[T[1], T[3], T[5], T[7], T[9], T[11]]);
    let even = z * sum(w, &[T[2], T[4], T[6], T[8], T[10], T[12]]);
    let s = z * x;
    let r = y + z * (s * (odd + even) + y) + T[0] * s;
    let w = x + r;
    if is_large {
        let v = if turned { -1.0 } else { 1.0 };
        let sign = if is_below { -1.0 } else { 1.0 };
        return sign * (v - 2.0 * (x - (w * w / (w + v) - r)));
    }
    if turned {
        turn(w, r - (cut(w) - x))
    } else {
        w
    }
}

fn tan(x: f64) -> f64 {
    if size(x) <= QUARTER {
        return tan_near(x, 0.0, false);
    }
    if size(x) >= INFINITE {
        return x - x;
    }
    let (n, y, rest) = less_half_pis(x);
    tan_near(y, rest, n & 1 != 0)
}

/// How many halves of pi have to be taken away to be within a quarter of 0, and what stays, in two numbers.
fn less_half_pis(x: f64) -> (i32, f64, f64) {
    // Half of pi in three parts of 33 bits, each with the rest from there on.
    const PARTS: [(f64, f64); 3] = [
        (1.5707963267341256, 6.077100506506192e-11),
        (6.077100506303966e-11, 2.0222662487959506e-21),
        (2.0222662487111665e-21, 8.4784276603689e-32),
    ];
    let large = size(x);
    let signed = |(n, a, b): (i32, f64, f64)| if x < 0.0 { (-n, -a, -b) } else { (n, a, b) };
    if large < 0x4002_d97c {
        let z = x.abs() - PARTS[0].0;
        // Near to it, the first part isn't enough.
        let (z, less) = if large != 0x3ff9_21fb { (z, PARTS[0].1) } else { (z - PARTS[1].0, PARTS[1].1) };
        let y = z - less;
        return signed((1, y, (z - y) - less));
    }
    if large <= 0x4139_21fb {
        let n = (x.abs() * 0.6366197723675814 + 0.5) as i32;
        let times = n as f64;
        let mut r = x.abs() - times * PARTS[0].0;
        let mut w = times * PARTS[0].1;
        let mut y = r - w;
        // So many bits have gone that the next part has to be taken too. Away from a whole number of halves nobody looks.
        let looks = n >= 32 || large == size(times * FRAC_PI_2);
        for (part, most) in [(PARTS[1], 16), (PARTS[2], 49)] {
            if !looks || (large >> 20) - (upper(y) >> 20 & 0x7ff) <= most {
                break;
            }
            let t = r;
            w = times * part.0;
            r = t - w;
            w = times * part.1 - ((t - r) - w);
            y = r - w;
        }
        return signed((n, y, (r - y) - w));
    }
    signed(less_many(x.abs()))
}

/// 2 / pi, 24 bits in each.
const TWO_OVER_PI: [i32; 66] = [
    0xa2f983, 0x6e4e44, 0x1529fc, 0x2757d1, 0xf534dd, 0xc0db62, 0x95993c, 0x439041, 0xfe5163, 0xabdebb, 0xc561b7,
    0x246e3a, 0x424dd2, 0xe00649, 0x2eea09, 0xd1921c, 0xfe1deb, 0x1cb129, 0xa73ee8, 0x8235f5, 0x2ebb44, 0x84e99c,
    0x7026b4, 0x5f7e41, 0x3991d6, 0x398353, 0x39f49c, 0x845f8b, 0xbdf928, 0x3b1ff8, 0x97ffde, 0x05980f, 0xef2f11,
    0x8b5a0a, 0x6d1f6d, 0x367ecf, 0x27cb09, 0xb74f46, 0x3f669e, 0x5fea2d, 0x7527ba, 0xc7ebe5, 0xf17b3d, 0x0739f7,
    0x8a5292, 0xea6bfb, 0x5fb11f, 0x8d5d08, 0x560330, 0x46fc7b, 0x6babf0, 0xcfbc20, 0x9af436, 0x1da9e3, 0x91615e,
    0xe61b08, 0x659985, 0x5f14a0, 0x68408d, 0xffd880, 0x4d7327, 0x310606, 0x1556ca, 0x73a8c9, 0x60e27b, 0xc08c6b,
];

/// The same for the large: only so many bits of 2 / pi are taken as have a say in the last quarters of the product.
fn less_many(x: f64) -> (i32, f64, f64) {
    const HALF_PI: [f64; 8] = [
        1.570796251296997,
        7.549789415861596e-08,
        5.390302529957765e-15,
        3.282003415807913e-22,
        1.270655753080676e-29,
        1.2293330898111133e-36,
        2.7337005381646456e-44,
        2.1674168387780482e-51,
    ];
    const LEAST: usize = 4;
    const TWO24: f64 = 16777216.0;
    // The number in pieces of 24 bits.
    let e = (size(x) >> 20) - 1046;
    let mut z = with_upper(x, upper(x) - (e << 20));
    let mut pieces = [0.0; 3];
    for p in &mut pieces[..2] {
        *p = z.trunc();
        z = (z - *p) * TWO24;
    }
    pieces[2] = z;
    let nx = 1 + pieces.iter().rposition(|p| *p != 0.0).expect("it isn't 0");
    let last = nx - 1;
    let from = ((e - 3) / 24).max(0);
    let mut shift = e - 24 * (from + 1);
    let digit = |i: i32| if i < 0 { 0.0 } else { TWO_OVER_PI[i as usize] as f64 };
    // The product's term at this place.
    let term = |i: usize| (0..=last).fold(0.0, |s, j| s + pieces[j] * digit(from + i as i32 - j as i32));
    let mut q: Vec<f64> = (0..=LEAST).map(term).collect();
    let (mut whole, mut n, mut half);
    loop {
        // Into whole numbers of 24 bits, the smallest first.
        let mut z = *q.last().expect("there are some");
        whole = Vec::new();
        for before in q[..q.len() - 1].iter().rev() {
            let carried = (z / TWO24).trunc();
            whole.push((z - TWO24 * carried) as i32);
            z = before + carried;
        }
        let end = whole.len();
        z = scaled(z, shift);
        z -= 8.0 * (z * 0.125).floor();
        n = z as i32;
        z -= n as f64;
        half = 0;
        if shift > 0 {
            let more = whole[end - 1] >> (24 - shift);
            n += more;
            whole[end - 1] -= more << (24 - shift);
            half = whole[end - 1] >> (23 - shift);
        } else if shift == 0 {
            half = whole[end - 1] >> 23;
        } else if z >= 0.5 {
            half = 2;
        }
        if half > 0 {
            // Over a half: 1 less it.
            n += 1;
            let mut carries = false;
            for w in &mut whole {
                if carries {
                    *w = 0xff_ffff - *w;
                } else if *w != 0 {
                    carries = true;
                    *w = 0x100_0000 - *w;
                }
            }
            match shift {
                1 => whole[end - 1] &= 0x7f_ffff,
                2 => whole[end - 1] &= 0x3f_ffff,
                _ => {}
            }
            if half == 2 {
                z = 1.0 - z;
                if carries {
                    z -= scaled(1.0, shift);
                }
            }
        }
        if z != 0.0 {
            z = scaled(z, -shift);
            if z >= TWO24 {
                let carried = (z / TWO24).trunc();
                whole.push((z - TWO24 * carried) as i32);
                shift += 24;
                whole.push(carried as i32);
            } else {
                whole.push(z as i32);
            }
            break;
        }
        if whole[..].iter().skip(LEAST).all(|w| *w == 0) {
            // All that stays is gone: more terms are needed.
            let more = 1 + (1..=LEAST).take_while(|k| whole[LEAST - k] == 0).count();
            let had = q.len();
            q.extend((had..had + more).map(term));
            continue;
        }
        shift -= 24;
        while whole.last() == Some(&0) {
            whole.pop();
            shift -= 24;
        }
        break;
    }
    // Times half of pi, the largest first.
    let mut by = scaled(1.0, shift);
    let mut q: Vec<f64> = whole.iter().map(|w| *w as f64).collect();
    for q in q.iter_mut().rev() {
        *q *= by;
        by /= TWO24;
    }
    let end = q.len();
    let product = |i: usize| (0..(end - i).min(LEAST + 1)).fold(0.0, |s, k| s + HALF_PI[k] * q[i + k]);
    let terms: Vec<f64> = (0..end).rev().map(product).collect();
    let y = terms.iter().rev().fold(0.0, |s, t| s + t);
    let rest = terms[1..].iter().fold(terms[0] - y, |s, t| s + t);
    if half == 0 {
        (n & 7, y, rest)
    } else {
        (n & 7, -y, -rest)
    }
}

/// What `asin` and `acos` have in common, of a square.
fn arc(t: f64) -> f64 {
    const P: [f64; 6] = [
        0.16666666666666666,
        -0.3255658186224009,
        0.20121253213486293,
        -0.04005553450067941,
        0.0007915349942898145,
        3.479331075960212e-05,
    ];
    const Q: [f64; 5] = [1.0, -2.403394911734414, 2.0209457602335057, -0.6882839716054533, 0.07703815055590194];
    t * sum(t, &P) / sum(t, &Q)
}

fn asin(x: f64) -> f64 {
    let large = size(x);
    if x.abs() == 1.0 {
        return x * FRAC_PI_2 + x * HALF_PI_LOW;
    }
    if large >= ONE {
        return (x - x) / (x - x);
    }
    if large < 0x3fe0_0000 {
        return if large < 0x3e40_0000 { x } else { x + x * arc(x * x) };
    }
    let t = (1.0 - x.abs()) * 0.5;
    let (s, r) = (t.sqrt(), arc(t));
    let y = if large >= 0x3fef_3333 {
        FRAC_PI_2 - (2.0 * (s + s * r) - HALF_PI_LOW)
    } else {
        let w = cut(s);
        let c = (t - w * w) / (s + w);
        FRAC_PI_4 - ((2.0 * s * r - (HALF_PI_LOW - 2.0 * c)) - (FRAC_PI_4 - 2.0 * w))
    };
    if x > 0.0 {
        y
    } else {
        -y
    }
}

fn acos(x: f64) -> f64 {
    let large = size(x);
    if x.abs() == 1.0 {
        return if x > 0.0 { 0.0 } else { PI + 2.0 * HALF_PI_LOW };
    }
    if large >= ONE {
        return (x - x) / (x - x);
    }
    if large <= 0x3c60_0000 {
        return FRAC_PI_2 + HALF_PI_LOW;
    }
    if large < 0x3fe0_0000 {
        return FRAC_PI_2 - (x - (HALF_PI_LOW - x * arc(x * x)));
    }
    if x < 0.0 {
        let z = (1.0 + x) * 0.5;
        let s = z.sqrt();
        return PI - 2.0 * (s + (arc(z) * s - HALF_PI_LOW));
    }
    let z = (1.0 - x) * 0.5;
    let s = z.sqrt();
    let d = cut(s);
    let c = (z - d * d) / (s + d);
    2.0 * (d + (arc(z) * s + c))
}

fn atan(x: f64) -> f64 {
    // Of a half, 1, one and a half, and without end.
    const KNOWN: [(f64, f64); 4] = [
        (0.4636476090008061, 2.2698777452961687e-17),
        (0.7853981633974483, 3.061616997868383e-17),
        (0.982793723247329, 1.3903311031230998e-17),
        (1.5707963267948966, 6.123233995736766e-17),
    ];
    const EVEN: [f64; 6] = [
        0.3333333333333293,
        0.14285714272503466,
        0.09090887133436507,
        0.06661073137387531,
        0.049768779946159324,
        0.016285820115365782,
    ];
    const ODD: [f64; 5] =
        [-0.19999999999876483, -0.11111110405462356, -0.0769187620504483, -0.058335701337905735, -0.036531572744216916];
    let large = size(x);
    if x.is_nan() {
        return x + x;
    }
    if large >= 0x4410_0000 {
        return (KNOWN[3].0 + KNOWN[3].1).copysign(x);
    }
    let a = x.abs();
    let (near, x_near) = match large {
        ..0x3e20_0000 => return x,
        ..0x3fdc_0000 => (None, x),
        ..0x3fe6_0000 => (Some(KNOWN[0]), (2.0 * a - 1.0) / (2.0 + a)),
        ..0x3ff3_0000 => (Some(KNOWN[1]), (a - 1.0) / (a + 1.0)),
        ..0x4003_8000 => (Some(KNOWN[2]), (a - 1.5) / (1.0 + 1.5 * a)),
        _ => (Some(KNOWN[3]), -1.0 / a),
    };
    let z = x_near * x_near;
    let w = z * z;
    let s = z * sum(w, &EVEN) + w * sum(w, &ODD);
    match near {
        None => x - x * s,
        Some((high, low)) => (high - ((x_near * s - low) - x_near)).copysign(x),
    }
}

/// The arguments are as Java has them: first y, then x.
fn atan2(y: f64, x: f64) -> f64 {
    const PI_LOW: f64 = 1.2246467991473532e-16;
    if x.is_nan() || y.is_nan() {
        return x + y;
    }
    if x == 1.0 {
        return atan(y);
    }
    let is_left = x.is_sign_negative();
    if y == 0.0 {
        return if is_left { PI.copysign(y) } else { y };
    }
    if x == 0.0 {
        return FRAC_PI_2.copysign(y);
    }
    if x.is_infinite() {
        let angle = match (y.is_infinite(), is_left) {
            (true, false) => FRAC_PI_4,
            (true, true) => 3.0 * FRAC_PI_4,
            (false, false) => 0.0,
            (false, true) => PI,
        };
        return angle.copysign(y);
    }
    if y.is_infinite() {
        return FRAC_PI_2.copysign(y);
    }
    let apart = (size(y) - size(x)) >> 20;
    let z = if apart > 60 {
        FRAC_PI_2 + 0.5 * PI_LOW
    } else if is_left && apart < -60 {
        0.0
    } else {
        atan((y / x).abs())
    };
    match (is_left, y.is_sign_negative()) {
        (false, false) => z,
        (false, true) => -z,
        (true, false) => PI - (z - PI_LOW),
        (true, true) => (z - PI_LOW) - PI,
    }
}

/// The exponent's part of a number of this many halves of ln 2, rounded to the nearest, and what is left in two numbers.
fn less_ln2s(x: f64) -> (i32, f64, f64) {
    if size(x) < 0x3ff0_a2b2 {
        return if x > 0.0 { (1, x - LN2.0, LN2.1) } else { (-1, x + LN2.0, -LN2.1) };
    }
    let k = (1.4426950408889634 * x + 0.5_f64.copysign(x)) as i32;
    (k, x - k as f64 * LN2.0, k as f64 * LN2.1)
}

const HALF_LN2: i32 = 0x3fd6_2e42;
/// Above it e to its power has no end.
const TOP: f64 = 709.782712893384;

fn exp(x: f64) -> f64 {
    const P: [f64; 5] = [
        0.16666666666666602,
        -0.0027777777777015593,
        6.613756321437934e-05,
        -1.6533902205465252e-06,
        4.1381367970572385e-08,
    ];
    if x.is_nan() {
        return x + x;
    }
    if x > TOP {
        return f64::INFINITY;
    }
    if x < -745.1332191019411 {
        return 0.0;
    }
    let large = size(x);
    if large < 0x3e30_0000 {
        return 1.0 + x;
    }
    let (k, high, low) = if large > HALF_LN2 { less_ln2s(x) } else { (0, x, 0.0) };
    let x = high - low;
    let t = x * x;
    let c = x - t * sum(t, &P);
    if k == 0 {
        return 1.0 - ((x * c) / (c - 2.0) - x);
    }
    let y = 1.0 - ((low - (x * c) / (2.0 - c)) - high);
    if k >= -1021 {
        raised(y, k)
    } else {
        raised(y, k + 1000) * f64::from_bits(23 << 52)
    }
}

/// Whether a number is whole and odd, whole and even, or not whole. It is none of the infinities.
#[derive(PartialEq)]
enum Whole {
    No,
    Odd,
    Even,
}

fn whole(y: f64) -> Whole {
    if y.trunc() != y {
        Whole::No
    } else if y % 2.0 == 0.0 {
        Whole::Even
    } else {
        Whole::Odd
    }
}

/// x to the power of y: 2 to that of y * log2(x), with the logarithm in two numbers.
fn pow(x: f64, y: f64) -> f64 {
    if y == 0.0 {
        return 1.0;
    }
    if x.is_nan() || y.is_nan() {
        return x + y;
    }
    let (large_x, large_y) = (size(x), size(y));
    let a = x.abs();
    if y.is_infinite() {
        return match (a == 1.0, (a > 1.0) == (y > 0.0)) {
            (true, _) => y - y,
            (_, true) => f64::INFINITY,
            _ => 0.0,
        };
    }
    match y {
        1.0 => return x,
        -1.0 => return 1.0 / x,
        2.0 => return x * x,
        0.5 if x >= 0.0 && x.is_sign_positive() => return x.sqrt(),
        _ => {}
    }
    let kind = if x.is_sign_negative() { whole(y) } else { Whole::No };
    if a == 0.0 || a == 1.0 || a.is_infinite() {
        let z = if y < 0.0 { 1.0 / a } else { a };
        return match kind {
            _ if x.is_sign_positive() => z,
            Whole::No if a == 1.0 => f64::NAN,
            Whole::Odd => -z,
            Whole::No | Whole::Even => z,
        };
    }
    if x.is_sign_negative() && kind == Whole::No {
        return f64::NAN;
    }
    let sign = if kind == Whole::Odd { -1.0 } else { 1.0 };
    const HUGE: f64 = 1e300;
    const TINY: f64 = 1e-300;
    let (high, low) = if large_y > 0x41e0_0000 {
        // So large a power has an end only next to 1.
        if large_y > 0x43f0_0000 {
            if large_x < ONE {
                return if y < 0.0 { f64::INFINITY } else { 0.0 };
            }
            if large_x >= ONE {
                return if y > 0.0 { f64::INFINITY } else { 0.0 };
            }
        }
        if large_x < 0x3fef_ffff {
            return if y < 0.0 { sign * HUGE * HUGE } else { sign * TINY * TINY };
        }
        if large_x > ONE {
            return if y > 0.0 { sign * HUGE * HUGE } else { sign * TINY * TINY };
        }
        log2_near_1(a)
    } else {
        log2(a)
    };
    let first = cut(y);
    let low = (y - first) * high + y * low;
    let high = first * high;
    let z = low + high;
    let (upper_z, lower_z) = (upper(z), lower(z) as i32);
    if upper_z >= 0x4090_0000 {
        if (upper_z - 0x4090_0000) | lower_z != 0 || low + 8.008_566_259_537_294e-17 > z - high {
            return sign * HUGE * HUGE;
        }
    } else if upper_z & 0x7fff_ffff >= 0x4090_cc00
        && (upper_z.wrapping_sub(0xc090_cc00_u32 as i32) | lower_z != 0 || low <= z - high)
    {
        return sign * TINY * TINY;
    }
    sign * two_to(high, low, upper_z)
}

/// log2 of a number next to 1.
fn log2_near_1(a: f64) -> (f64, f64) {
    let t = a - 1.0;
    let w = (t * t) * (0.5 - t * (0.3333333333333333 - t * 0.25));
    let u = 1.442_695_021_629_333_5 * t;
    let v = t * 1.925_962_991_126_617_5e-8 - w * 1.442_695_040_888_963_4;
    let high = cut(u + v);
    (high, v - (high - u))
}

/// log2 of a finite number above 0, that is none of the powers of 2 to be exact.
fn log2(a: f64) -> (f64, f64) {
    const L: [f64; 6] = [
        5.999_999_999_999_946e-1,
        4.285_714_285_785_502e-1,
        3.333_333_298_183_774_3e-1,
        2.727_281_238_085_34e-1,
        2.306_607_457_755_617_5e-1,
        2.069_750_178_003_384_2e-1,
    ];
    // 2 / (3 ln 2), whole and in two.
    const CP: (f64, f64, f64) = (9.617_966_939_259_756e-1, 9.617_967_009_544_373e-1, -7.028_461_650_952_758e-9);
    let (mut n, a) = if size(a) < 0x0010_0000 { (-53, a * 9007199254740992.0) } else { (0, a) };
    n += (size(a) >> 20) - 0x3ff;
    let behind = size(a) & 0x000f_ffff;
    let mut large = behind | ONE;
    // Between sqrt(3/4) and sqrt(3/2), or sqrt(3) after a division by 3/2.
    let above = if behind <= 0x3988e {
        false
    } else if behind < 0xbb67a {
        true
    } else {
        n += 1;
        large -= 0x0010_0000;
        false
    };
    let (by, of_by) =
        if above { (1.5, (5.849_624_872_207_642e-1, 1.350_039_202_129_749e-8)) } else { (1.0, (0.0, 0.0)) };
    let a = with_upper(a, large);
    let u = a - by;
    let v = 1.0 / (a + by);
    let ss = u * v;
    let s = cut(ss);
    let t = with_upper(0.0, ((large >> 1) | 0x2000_0000) + 0x0008_0000 + ((above as i32) << 18));
    let t_low = a - (t - by);
    let s_low = v * ((u - s * t) - s * t_low);
    let s2 = ss * ss;
    let r = s2 * s2 * sum(s2, &L) + s_low * (s + ss);
    let s2 = s * s;
    let t = cut(3.0 + s2 + r);
    let t_low = r - ((t - 3.0) - s2);
    let u = s * t;
    let v = s_low * t + t_low * ss;
    let p = cut(u + v);
    let p_low = v - (p - u);
    let z = CP.1 * p;
    let z_low = CP.2 * p + p_low * CP.0 + of_by.1;
    let t = n as f64;
    let high = cut(((z + z_low) + of_by.0) + t);
    (high, z_low - (((high - t) - of_by.0) - z))
}

/// 2 to the power of a sum, whose upper half is given.
fn two_to(mut high: f64, low: f64, sum_upper: i32) -> f64 {
    const P: [f64; 5] = [
        1.666_666_666_666_660_2e-1,
        -2.777_777_777_701_559_3e-3,
        6.613_756_321_437_934e-5,
        -1.653_390_220_546_525_2e-6,
        4.138_136_797_057_238_5e-8,
    ];
    let i = sum_upper & 0x7fff_ffff;
    let k = (i >> 20) - 0x3ff;
    let mut n = 0;
    if i > 0x3fe0_0000 {
        let i = sum_upper.wrapping_add(0x0010_0000 >> (k + 1));
        let k = ((i & 0x7fff_ffff) >> 20) - 0x3ff;
        high -= with_upper(0.0, i & !(0x000f_ffff >> k));
        n = ((i & 0x000f_ffff) | 0x0010_0000) >> (20 - k);
        if sum_upper < 0 {
            n = -n;
        }
    }
    let t = cut(low + high);
    let u = t * 6.931_471_824_645_996e-1;
    let v = (low - (t - high)) * 6.931_471_805_599_453e-1 + t * -1.904_654_299_957_768e-9;
    let z = u + v;
    let w = v - (z - u);
    let t = z * z;
    let t = z - t * sum(t, &P);
    let r = (z * t) / (t - 2.0) - (w + z * w);
    let z = 1.0 - (r - z);
    if (upper(z).wrapping_add(n << 20)) >> 20 <= 0 {
        // Below the normal numbers: rounded once.
        return scaled(raised(z, n + 54), -54);
    }
    raised(z, n)
}

/// The third root.
fn cbrt(x: f64) -> f64 {
    let large = size(x);
    if large >= INFINITE {
        return x + x;
    }
    if x == 0.0 {
        return x;
    }
    let a = x.abs();
    // To 5 bits, to 23, and once more by Newton's way.
    let t = if large < 0x0010_0000 {
        let t = with_upper(0.0, 0x4350_0000) * a;
        with_upper(t, upper(t) / 3 + 696219795)
    } else {
        with_upper(0.0, large / 3 + 715094163)
    };
    let r = t * t / a;
    let s = 5.428_571_428_571_428e-1 + r * t;
    let t = t
        * (3.571_428_571_428_571_5e-1
            + 1.607_142_857_142_857_2 / (s + 1.414_285_714_285_714_4 + -7.053_061_224_489_796e-1 / s));
    let t = with_upper(0.0, upper(t) + 1);
    let r = a / (t * t);
    let r = (r - t) / (t + t + r);
    (t + t * r).copysign(x)
}

/// The root of x * x + y * y, with the larger one's square taken apart. Where both are scaled up from next to nothing, the
/// parts are still those of the numbers before that, as fdlibm has it.
fn hypot(x: f64, y: f64) -> f64 {
    let (x, y) = (x.abs(), y.abs());
    if x.is_infinite() || y.is_infinite() {
        return f64::INFINITY;
    }
    let (mut a, mut b) = if size(y) > size(x) { (y, x) } else { (x, y) };
    let (mut upper_a, mut upper_b) = (size(a), size(b));
    if upper_a - upper_b > 0x3c0_0000 || a.is_nan() || b.is_nan() {
        return a + b;
    }
    // By which power of two the answer has to be brought back.
    let mut back = 0;
    if upper_a > 0x5f30_0000 {
        (a, b) = (raised(a, -600), raised(b, -600));
        (upper_a, upper_b, back) = (size(a), size(b), 600);
    }
    if upper_b < 0x20b0_0000 {
        if b == 0.0 {
            return a;
        }
        if upper_b < 0x10_0000 {
            let up = f64::from_bits(0x7fd << 52);
            (a, b, back) = (a * up, b * up, -1022);
        } else {
            (a, b) = (raised(a, 600), raised(b, 600));
            (upper_a, upper_b, back) = (size(a), size(b), back - 600);
        }
    }
    let less = a - b;
    let root = if less > b {
        let first = with_upper(0.0, upper_a);
        let rest = a - first;
        first * first - (b * -b - rest * (a + first))
    } else {
        let twice = a + a;
        let (first, first_b) = (with_upper(0.0, upper_a + 0x10_0000), with_upper(0.0, upper_b));
        let (rest, rest_b) = (twice - first, b - first_b);
        first * first_b - (less * -less - (first * rest_b + rest * b))
    };
    match back {
        0 => root.sqrt(),
        k => f64::from_bits(((1023 + k) as u64) << 52) * root.sqrt(),
    }
}

fn expm1(x: f64) -> f64 {
    const Q: [f64; 6] = [
        1.0,
        -0.03333333333333313,
        0.0015873015872548146,
        -7.93650757867488e-05,
        4.008217827329362e-06,
        -2.0109921818362437e-07,
    ];
    if x.is_nan() {
        return x + x;
    }
    if x > TOP {
        return f64::INFINITY;
    }
    let large = size(x);
    if x < 0.0 && large >= 0x4043_687a {
        return -1.0;
    }
    if large < 0x3c90_0000 {
        return x;
    }
    let (k, high, low) = if large > HALF_LN2 { less_ln2s(x) } else { (0, x, 0.0) };
    let x = high - low;
    let c = (high - x) - low;
    let half = 0.5 * x;
    let square = x * half;
    let r = sum(square, &Q);
    let t = 3.0 - r * half;
    let e = square * ((r - t) / (6.0 - x * t));
    if k == 0 {
        return x - (x * e - square);
    }
    let e = (x * (e - c) - c) - square;
    match k {
        -1 => 0.5 * (x - e) - 0.5,
        1 if x < -0.25 => -2.0 * (e - (x + 0.5)),
        1 => 1.0 + 2.0 * (x - e),
        _ if k <= -2 || k > 56 => raised(1.0 - (e - x), k) - 1.0,
        // Less 2 to the power of -k, which is taken away where it is exact.
        _ if k < 20 => raised(with_upper(0.0, ONE - (0x20_0000 >> k)) - (e - x), k),
        _ => raised(x - (e + with_upper(0.0, (0x3ff - k) << 20)) + 1.0, k),
    }
}

/// Of a number above 0 its exponent, and how much it is without it, which is about 1.
fn apart(x: f64) -> (i32, f64) {
    let (k, x) = if size(x) < 0x10_0000 { (-54, x * TWO54) } else { (0, x) };
    (k + (upper(x) >> 20) - 1023, x)
}

const LG: [f64; 7] = [
    0.6666666666666735,
    0.3999999999940942,
    0.2857142874366239,
    0.22222198432149784,
    0.1818357216161805,
    0.15313837699209373,
    0.14798198605116586,
];

/// The answer to what has no logarithm.
fn no_log(x: f64) -> Option<f64> {
    if x == 0.0 {
        Some(f64::NEG_INFINITY)
    } else if x < 0.0 {
        Some((x - x) / 0.0)
    } else if size(x) >= INFINITE {
        Some(x + x)
    } else {
        None
    }
}

fn log(x: f64) -> f64 {
    if let Some(y) = no_log(x) {
        return y;
    }
    let (k, x) = apart(x);
    let part = upper(x) & 0xf_ffff;
    // Between the root of a half and that of 2.
    let up = (part + 0x9_5f64) & 0x10_0000;
    let f = with_upper(x, part | (up ^ ONE)) - 1.0;
    let k = (k + (up >> 20)) as f64;
    if 0xf_ffff & (2 + part) < 3 {
        if f == 0.0 {
            return if k == 0.0 { 0.0 } else { k * LN2.0 + k * LN2.1 };
        }
        let r = f * f * (0.5 - 0.3333333333333333 * f);
        return if k == 0.0 { f - r } else { k * LN2.0 - ((r - k * LN2.1) - f) };
    }
    let s = f / (2.0 + f);
    let z = s * s;
    let w = z * z;
    let r = z * sum(w, &[LG[0], LG[2], LG[4], LG[6]]) + w * sum(w, &[LG[1], LG[3], LG[5]]);
    if (part - 0x6_147a) | (0x6_b851 - part) > 0 {
        let h = 0.5 * f * f;
        let all = s * (h + r);
        return if k == 0.0 { f - (h - all) } else { k * LN2.0 - ((h - (all + k * LN2.1)) - f) };
    }
    if k == 0.0 {
        f - s * (f - r)
    } else {
        k * LN2.0 - ((s * (f - r) - k * LN2.1) - f)
    }
}

fn log10(x: f64) -> f64 {
    if let Some(y) = no_log(x) {
        return y;
    }
    let (k, x) = apart(x);
    let below = (k < 0) as i32;
    let y = (k + below) as f64;
    let x = with_upper(x, upper(x) & 0xf_ffff | (0x3ff - below) << 20);
    let z = y * 3.694239077158931e-13 + 0.4342944819032518 * log(x);
    z + y * 0.30102999566361177
}

fn log1p(x: f64) -> f64 {
    if x == -1.0 {
        return f64::NEG_INFINITY;
    }
    if x < -1.0 {
        return f64::NAN;
    }
    if size(x) >= INFINITE {
        return x + x;
    }
    if size(x) < 0x3c90_0000 {
        return x;
    }
    if size(x) < 0x3e20_0000 {
        return x - x * x * 0.5;
    }
    let high = upper(x);
    let is_near = high < 0x3fda_827a && (high > 0 || high <= 0xbfd2_bec3_u32 as i32);
    // How far from 1, how many halvings that took, what was lost by it, and whether it is all but nothing.
    let (f, k, c, is_small) = if is_near {
        (x, 0.0, 0.0, false)
    } else {
        let u = if high < 0x4340_0000 { 1.0 + x } else { x };
        let k = (upper(u) >> 20) - 1023;
        let c = match high {
            0x4340_0000.. => 0.0,
            _ if k > 0 => (1.0 - (u - x)) / u,
            _ => (x - (u - 1.0)) / u,
        };
        let part = upper(u) & 0xf_ffff;
        if part < 0x6_a09e {
            (with_upper(u, part | ONE) - 1.0, k as f64, c, part == 0)
        } else {
            (with_upper(u, part | 0x3fe0_0000) - 1.0, (k + 1) as f64, c, (0x10_0000 - part) >> 2 == 0)
        }
    };
    let h = 0.5 * f * f;
    if is_small {
        if f == 0.0 {
            return if k == 0.0 { 0.0 } else { k * LN2.0 + (c + k * LN2.1) };
        }
        let r = h * (1.0 - 0.6666666666666666 * f);
        return if k == 0.0 { f - r } else { k * LN2.0 - ((r - (k * LN2.1 + c)) - f) };
    }
    let s = f / (2.0 + f);
    let z = s * s;
    let all = s * (h + z * sum(z, &LG));
    if k == 0.0 {
        f - (h - all)
    } else {
        k * LN2.0 - ((h - (all + (k * LN2.1 + c))) - f)
    }
}

/// Up to it half of e to the power of a number fits, though the whole doesn't.
const LAST: f64 = f64::from_bits(0x4086_33ce_8fb9_f87d);

/// Half of e to the power of a number of 22 or more.
fn half_exp(a: f64) -> f64 {
    if size(a) < 0x4086_2e42 {
        0.5 * exp(a)
    } else if a <= LAST {
        let w = exp(0.5 * a);
        0.5 * w * w
    } else {
        f64::INFINITY
    }
}

const TWENTY_TWO: i32 = 0x4036_0000;

fn sinh(x: f64) -> f64 {
    let large = size(x);
    if large >= INFINITE {
        return x + x;
    }
    if large < 0x3e30_0000 {
        return x;
    }
    if large >= TWENTY_TWO {
        return half_exp(x.abs()).copysign(x);
    }
    let t = expm1(x.abs());
    let h = 0.5_f64.copysign(x);
    if large < ONE {
        h * (2.0 * t - t * t / (t + 1.0))
    } else {
        h * (t + t / (t + 1.0))
    }
}

fn cosh(x: f64) -> f64 {
    let large = size(x);
    if large >= INFINITE {
        return x * x;
    }
    if large < 0x3fd6_2e43 {
        let t = expm1(x.abs());
        let w = 1.0 + t;
        return if large < 0x3c80_0000 { w } else { 1.0 + (t * t) / (w + w) };
    }
    if large < TWENTY_TWO {
        let t = exp(x.abs());
        return 0.5 * t + 0.5 / t;
    }
    half_exp(x.abs())
}

fn tanh(x: f64) -> f64 {
    let large = size(x);
    if large >= INFINITE {
        return if upper(x) >= 0 { 1.0 / x + 1.0 } else { 1.0 / x - 1.0 };
    }
    if large < 0x3c80_0000 {
        return x * (1.0 + x);
    }
    let z = if large >= TWENTY_TWO {
        1.0
    } else if large >= ONE {
        1.0 - 2.0 / (expm1(2.0 * x.abs()) + 2.0)
    } else {
        let t = expm1(-2.0 * x.abs());
        -t / (t + 2.0)
    };
    if upper(x) >= 0 {
        z
    } else {
        -z
    }
}

/// What is left of `x` less the nearest whole number of times `p`, of two as near the even one. It is exact.
fn remainder(x: f64, p: f64) -> f64 {
    if p == 0.0 || !x.is_finite() || p.is_nan() {
        return (x * p) / (x * p);
    }
    let p = p.abs();
    // Twice so much would have no end only where x can't be more than that.
    let mut a = if p <= f64::MAX / 2.0 { x.abs() % (p + p) } else { x.abs() };
    // Of the smallest numbers a half isn't exact, of the largest twice as much isn't.
    let is_small = p < f64::MIN_POSITIVE * 2.0;
    let is_over = |a: f64| if is_small { a + a > p } else { a > 0.5 * p };
    let is_half = |a: f64| if is_small { a + a == p } else { a == 0.5 * p };
    if is_over(a) {
        a -= p;
        if is_over(a) || is_half(a) {
            a -= p;
        }
    }
    // The sign of x is taken over, also by a 0.
    if x.is_sign_negative() {
        -a
    } else {
        a
    }
}
