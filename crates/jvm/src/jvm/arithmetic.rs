//! The arithmetic of the bytecodes, on slots: an int is its value as a long, a float or double its bits.

use crate::jvm::*;

pub(crate) fn holds(c: If, a: i64, b: i64) -> bool {
    match c {
        If::Eq => a == b,
        If::Ne => a != b,
        If::Lt => a < b,
        If::Ge => a >= b,
        If::Gt => a > b,
        If::Le => a <= b,
    }
}

pub(super) fn fl(v: i64) -> f32 {
    f32::from_bits(v as u32)
}

pub(super) fn db(v: i64) -> f64 {
    f64::from_bits(v as u64)
}

pub(super) fn of_f(v: f32) -> i64 {
    v.to_bits() as i32 as i64
}

pub(super) fn of_d(v: f64) -> i64 {
    v.to_bits() as i64
}

pub(super) fn negated(ty: Ty, v: i64) -> i64 {
    match ty {
        Ty::Int => (v as i32).wrapping_neg() as i64,
        Ty::Long => v.wrapping_neg(),
        Ty::Float => of_f(-fl(v)),
        Ty::Double => of_d(-db(v)),
    }
}

pub(super) fn narrowed(n: Narrow, v: i64) -> i64 {
    match n {
        Narrow::Byte => v as i8 as i64,
        Narrow::Char => v as u16 as i64,
        Narrow::Short => v as i16 as i64,
    }
}

pub(super) fn compared(ty: Ty, otherwise: i8, a: i64, b: i64) -> i64 {
    let order = match ty {
        Ty::Float => fl(a).partial_cmp(&fl(b)),
        Ty::Double => db(a).partial_cmp(&db(b)),
        _ => Some(a.cmp(&b)),
    };
    order.map_or(otherwise as i64, |o| o as i64)
}

/// What such an instruction makes of these slots.
pub(crate) fn calculate(nans: Nans, ins: Ins, of: &[i64]) -> i64 {
    match ins {
        Ins::Do(ty, what) => match calculated(nans, ty, what, of[0], of[1 + ty.wide() as usize]) {
            Ok(v) => v,
            Err(_) => unreachable!("a division waits for its numbers"),
        },
        Ins::Neg(ty) => negated(ty, of[0]),
        Ins::Convert(from, to) => converted(from, to, of[0]),
        Ins::Narrow(n) => narrowed(n, of[0]),
        Ins::Exact(f) => of_d(f.of(db(of[0]), of.get(2).map_or(0.0, |y| db(*y)))),
        Ins::Calculate(c, asks) => c.of(asks, of),
        Ins::High => of[0] >> 32,
        Ins::IsSame => (of[0] == of[1]) as i64,
        Ins::Split(each, n) => each.cut(of[0] >> (8 * each.size() as u32 * n as u32)),
        Ins::Together(e, each) => {
            let bits = 8 * each.size() as u32;
            e.cut(of.iter().rev().fold(0, |all, part| all << bits | part & ((1 << bits) - 1)))
        }
        Ins::Join => of[1] << 32 | of[0] as u32 as i64,
        Ins::Compare(ty, otherwise) => compared(ty, otherwise, of[0], of[1 + ty.wide() as usize]),
        Ins::Sum(s) => s.calculated(of),
        Ins::Scan(s) => s.calculated(of),
        _ => unreachable!("it only calculates"),
    }
}

/// Which bits a result has that isn't a number. Java leaves that open, and processors differ, so it isn't left to the one
/// that this runs on: they are those of each JVM's interpreter on x86-64, as a real one printed them (guests `Nans` and
/// `Remainders`).
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub enum Nans {
    /// HotSpot, with the processor's old instruction for a remainder.
    #[default]
    Remainder,
    /// HotSpot up to 17, which asks the C library for a remainder.
    LibrarysRemainder,
    OpenJ9,
    /// Android's, whose C library has the processor's old instruction for a remainder and keeps what that gives.
    Art,
}

enum Nan {
    First,
    Second,
    /// That of the larger significand, and of two equal ones the positive.
    Larger,
    FirstWithoutSign,
    SecondWithoutSign,
    /// Of two numbers, such as 0 / 0.
    Made,
    MadeWithoutSign,
}

/// Whether each operand is no number. `infinite`: whether the first is infinite.
fn not_a_number(of: Nans, what: Do, first: bool, second: bool, infinite: bool) -> Nan {
    match (what, first, second) {
        // OpenJ9's code for a remainder gives the same for all, and the others take the first operand first.
        (Do::Rem, ..) if of == Nans::OpenJ9 => Nan::MadeWithoutSign,
        (Do::Rem, true, true) if of == Nans::Art => Nan::Larger,
        (_, true, _) if matches!(of, Nans::OpenJ9 | Nans::Art) => Nan::First,
        (_, false, false) => Nan::Made,
        (Do::Rem, true, _) if of == Nans::LibrarysRemainder => Nan::First,
        (Do::Rem, true, false) => Nan::FirstWithoutSign,
        (Do::Rem, true, true) => Nan::SecondWithoutSign,
        (Do::Rem, ..) if infinite && of == Nans::Remainder => Nan::SecondWithoutSign,
        (Do::Sub | Do::Div, true, _) => Nan::First,
        (_, _, true) => Nan::Second,
        _ => Nan::First,
    }
}

/// A whole number divided by 0.
#[derive(Debug)]
pub(super) struct ByZero;

pub(super) fn calculated(nans: Nans, ty: Ty, what: Do, a: i64, b: i64) -> Result<i64, ByZero> {
    let whole = matches!(ty, Ty::Int | Ty::Long);
    if whole && matches!(what, Do::Div | Do::Rem) && b == 0 {
        return Err(ByZero);
    }
    macro_rules! whole {
        ($t:ty, $u:ty) => {{
            let (a, s, b) = (a as $t, b as u32, b as $t);
            (match what {
                Do::Add => a.wrapping_add(b),
                Do::Sub => a.wrapping_sub(b),
                Do::Mul => a.wrapping_mul(b),
                Do::Div => a.wrapping_div(b),
                Do::Rem => a.wrapping_rem(b),
                // A shift takes the low five or six bits of how far.
                Do::Shl => a.wrapping_shl(s),
                Do::Shr => a.wrapping_shr(s),
                Do::Ushr => (a as $u).wrapping_shr(s) as $t,
                Do::And => a & b,
                Do::Or => a | b,
                Do::Xor => a ^ b,
            }) as i64
        }};
    }
    macro_rules! floating {
        ($from:ident, $to:ident, $sign:expr, $quiet:expr, $made:expr) => {{
            let (x, y) = ($from(a), $from(b));
            let v = match what {
                Do::Add => x + y,
                Do::Sub => x - y,
                Do::Mul => x * y,
                Do::Div => x / y,
                Do::Rem => x % y,
                _ => unreachable!("no such bytecode"),
            };
            if !v.is_nan() {
                $to(v)
            } else {
                let significand = |v: i64| v & i64::wrapping_sub($sign, 1) | $quiet;
                let is_first_larger = match significand(a).cmp(&significand(b)) {
                    std::cmp::Ordering::Equal => x.is_sign_positive(),
                    order => order.is_gt(),
                };
                $to($from(match not_a_number(nans, what, x.is_nan(), y.is_nan(), x.is_infinite()) {
                    Nan::Larger if is_first_larger => a | $quiet,
                    Nan::Larger => b | $quiet,
                    Nan::First => a | $quiet,
                    Nan::Second => b | $quiet,
                    Nan::FirstWithoutSign => (a | $quiet) & !$sign,
                    Nan::SecondWithoutSign => (b | $quiet) & !$sign,
                    Nan::Made => $sign | $made,
                    Nan::MadeWithoutSign => $made,
                }))
            }
        }};
    }
    Ok(match ty {
        Ty::Int => whole!(i32, u32),
        Ty::Long => whole!(i64, u64),
        Ty::Float => floating!(fl, of_f, 1 << 31, 1 << 22, 0x7fc0_0000),
        Ty::Double => floating!(db, of_d, i64::MIN, 1 << 51, 0x7ff8 << 48),
    })
}

pub(super) fn converted(from: Ty, to: Ty, v: i64) -> i64 {
    // Rust's `as` from a floating number is Java's: towards zero, to the nearest end, and 0 for what isn't a number.
    match (from, to) {
        (Ty::Long, Ty::Int) => v as i32 as i64,
        (Ty::Int | Ty::Long, Ty::Float) => of_f(v as f32),
        (Ty::Int | Ty::Long, Ty::Double) => of_d(v as f64),
        (Ty::Float, Ty::Int) => fl(v) as i32 as i64,
        (Ty::Float, Ty::Long) => fl(v) as i64,
        // Of what isn't a number the sign stays and as many of its bits as fit, and it is a quiet one, as processors do it.
        // Rust leaves that open.
        (Ty::Float, Ty::Double) if fl(v).is_nan() => {
            let bits = v as u32 as u64;
            ((bits >> 31) << 63 | 0xfff << 51 | (bits & 0x7f_ffff) << 29) as i64
        }
        (Ty::Double, Ty::Float) if db(v).is_nan() => {
            let bits = v as u64;
            ((bits >> 63) << 31 | 0x1ff << 22 | (bits >> 29) & 0x7f_ffff) as i32 as i64
        }
        (Ty::Float, Ty::Double) => of_d(fl(v) as f64),
        (Ty::Double, Ty::Int) => db(v) as i32 as i64,
        (Ty::Double, Ty::Long) => db(v) as i64,
        (Ty::Double, Ty::Float) => of_f(db(v) as f32),
        _ => v,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// As a real Android 17 printed them on x86-64 (guest `LeftOpen`).
    #[test]
    fn arts_bits_of_what_is_no_number() {
        let floats = |what, a: u32, b: u32| {
            calculated(Nans::Art, Ty::Float, what, a as i32 as i64, b as i32 as i64).unwrap() as u32
        };
        for (what, a, b, gives) in [
            (Do::Add, 0x7fc0_0001, 0xffc0_0002, 0x7fc0_0001),
            (Do::Mul, 0xffc0_0002, 0x7fc0_0001, 0xffc0_0002),
            (Do::Rem, 0x7fc0_0001, 0xffc0_0002, 0xffc0_0002),
            (Do::Rem, 0x7fc0_0001, 0x7f80_0003, 0x7fc0_0003),
            (Do::Rem, 0xffc0_0456, 0x7fc0_0123, 0xffc0_0456),
        ] {
            assert_eq!(floats(what, a, b), gives, "{what:?} of {a:x} and {b:x}");
        }
        let doubles = |a: u64, b: u64| calculated(Nans::Art, Ty::Double, Do::Rem, a as i64, b as i64).unwrap() as u64;
        assert_eq!(doubles(0x7ff8 << 48, 0xfff8_0000_0000_0001), 0xfff8_0000_0000_0001);
        assert_eq!(doubles(0x7ff0_0000_0000_0001, 0x7ff8_0000_0000_0123), 0x7ff8_0000_0000_0123);
    }
}
