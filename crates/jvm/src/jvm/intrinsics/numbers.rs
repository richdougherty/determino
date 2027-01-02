//! Methods that only calculate and that HotSpot has instructions for: of `Math`, of the bits of numbers, of what a
//! character is, and the check of an index. Each is one step here, but for its parameters and its return.
//!
//! What they give is what the JDK's Java code gives, to the last bit. Where that throws, it is run: see
//! [`Ins::InJava`].

use crate::jvm::arithmetic::{db, fl, of_d, of_f};
use crate::jvm::link::STATIC;
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Flavour, If, Ins, Jvm};
use determino_base::strict_math::Function;
use serde::{Deserialize, Serialize};
use Ins::*;

macro_rules! calculations {
    ($($name:ident $hotspots:literal $method:literal,)*) => {
        #[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Debug, Serialize, Deserialize)]
        pub enum Calculation { $($name),* }

        /// Each with the name that `-XX:DisableIntrinsic=` takes, and its method.
        pub(crate) const CALCULATIONS: &[(Calculation, &str, &str)] = &[$((Calculation::$name, $hotspots, $method)),*];

        /// How many slots each takes, without an object and what isn't looked at, and whether it gives a long or a double.
        const SHAPES: &[(u8, bool)] = &[$(shape($method.as_bytes())),*];
    };
}

calculations! {
    AbsInt "_iabs" "java/lang/Math.abs(I)I",
    AbsLong "_labs" "java/lang/Math.abs(J)J",
    AbsFloat "_fabs" "java/lang/Math.abs(F)F",
    AbsDouble "_dabs" "java/lang/Math.abs(D)D",
    MaxInt "_max" "java/lang/Math.max(II)I",
    MinInt "_min" "java/lang/Math.min(II)I",
    MaxLong "_maxL" "java/lang/Math.max(JJ)J",
    MinLong "_minL" "java/lang/Math.min(JJ)J",
    MaxFloat "_maxF" "java/lang/Math.max(FF)F",
    MinFloat "_minF" "java/lang/Math.min(FF)F",
    MaxDouble "_maxD" "java/lang/Math.max(DD)D",
    MinDouble "_minD" "java/lang/Math.min(DD)D",
    AddInt "_addExactI" "java/lang/Math.addExact(II)I",
    AddLong "_addExactL" "java/lang/Math.addExact(JJ)J",
    SubtractInt "_subtractExactI" "java/lang/Math.subtractExact(II)I",
    SubtractLong "_subtractExactL" "java/lang/Math.subtractExact(JJ)J",
    MultiplyInt "_multiplyExactI" "java/lang/Math.multiplyExact(II)I",
    MultiplyLong "_multiplyExactL" "java/lang/Math.multiplyExact(JJ)J",
    IncrementInt "_incrementExactI" "java/lang/Math.incrementExact(I)I",
    IncrementLong "_incrementExactL" "java/lang/Math.incrementExact(J)J",
    DecrementInt "_decrementExactI" "java/lang/Math.decrementExact(I)I",
    DecrementLong "_decrementExactL" "java/lang/Math.decrementExact(J)J",
    NegateInt "_negateExactI" "java/lang/Math.negateExact(I)I",
    NegateLong "_negateExactL" "java/lang/Math.negateExact(J)J",
    MultiplyHigh "_multiplyHigh" "java/lang/Math.multiplyHigh(JJ)J",
    UnsignedMultiplyHigh "_unsignedMultiplyHigh" "java/lang/Math.unsignedMultiplyHigh(JJ)J",
    Sqrt "_dsqrt" "java/lang/Math.sqrt(D)D",
    StrictSqrt "_dsqrt_strict" "java/lang/StrictMath.sqrt(D)D",
    Floor "_floor" "java/lang/Math.floor(D)D",
    Ceil "_ceil" "java/lang/Math.ceil(D)D",
    Rint "_rint" "java/lang/Math.rint(D)D",
    RoundDouble "_roundD" "java/lang/Math.round(D)J",
    RoundFloat "_roundF" "java/lang/Math.round(F)I",
    FmaDouble "_fmaD" "java/lang/Math.fma(DDD)D",
    FmaFloat "_fmaF" "java/lang/Math.fma(FFF)F",
    SignumDouble "_dsignum" "java/lang/Math.signum(D)D",
    SignumFloat "_fsignum" "java/lang/Math.signum(F)F",
    CopySignDouble "_dcopySign" "java/lang/Math.copySign(DD)D",
    CopySignFloat "_fcopySign" "java/lang/Math.copySign(FF)F",
    Sin "_dsin" "java/lang/Math.sin(D)D",
    Cos "_dcos" "java/lang/Math.cos(D)D",
    Tan "_dtan" "java/lang/Math.tan(D)D",
    Sinh "_dsinh" "java/lang/Math.sinh(D)D",
    Tanh "_dtanh" "java/lang/Math.tanh(D)D",
    Log "_dlog" "java/lang/Math.log(D)D",
    Log10 "_dlog10" "java/lang/Math.log10(D)D",
    Exp "_dexp" "java/lang/Math.exp(D)D",
    Pow "_dpow" "java/lang/Math.pow(DD)D",
    StrictMaxInt "_max_strict" "java/lang/StrictMath.max(II)I",
    StrictMinInt "_min_strict" "java/lang/StrictMath.min(II)I",
    StrictMaxFloat "_maxF_strict" "java/lang/StrictMath.max(FF)F",
    StrictMinFloat "_minF_strict" "java/lang/StrictMath.min(FF)F",
    StrictMaxDouble "_maxD_strict" "java/lang/StrictMath.max(DD)D",
    StrictMinDouble "_minD_strict" "java/lang/StrictMath.min(DD)D",
    Cbrt "_dcbrt" "java/lang/Math.cbrt(D)D",
    HalfToFloat "_float16ToFloat" "java/lang/Float.float16ToFloat(S)F",
    FloatToHalf "_floatToFloat16" "java/lang/Float.floatToFloat16(F)S",
    DoubleBits "_doubleToLongBits" "java/lang/Double.doubleToLongBits(D)J",
    FloatBits "_floatToIntBits" "java/lang/Float.floatToIntBits(F)I",
    DoubleIsFinite "_doubleIsFinite" "java/lang/Double.isFinite(D)Z",
    DoubleIsInfinite "_doubleIsInfinite" "java/lang/Double.isInfinite(D)Z",
    FloatIsFinite "_floatIsFinite" "java/lang/Float.isFinite(F)Z",
    FloatIsInfinite "_floatIsInfinite" "java/lang/Float.isInfinite(F)Z",
    BitCountInt "_bitCount_i" "java/lang/Integer.bitCount(I)I",
    BitCountLong "_bitCount_l" "java/lang/Long.bitCount(J)I",
    LeadingZerosInt "_numberOfLeadingZeros_i" "java/lang/Integer.numberOfLeadingZeros(I)I",
    LeadingZerosLong "_numberOfLeadingZeros_l" "java/lang/Long.numberOfLeadingZeros(J)I",
    TrailingZerosInt "_numberOfTrailingZeros_i" "java/lang/Integer.numberOfTrailingZeros(I)I",
    TrailingZerosLong "_numberOfTrailingZeros_l" "java/lang/Long.numberOfTrailingZeros(J)I",
    ReverseInt "_reverse_i" "java/lang/Integer.reverse(I)I",
    ReverseLong "_reverse_l" "java/lang/Long.reverse(J)J",
    ReverseBytesInt "_reverseBytes_i" "java/lang/Integer.reverseBytes(I)I",
    ReverseBytesLong "_reverseBytes_l" "java/lang/Long.reverseBytes(J)J",
    ReverseBytesChar "_reverseBytes_c" "java/lang/Character.reverseBytes(C)C",
    ReverseBytesShort "_reverseBytes_s" "java/lang/Short.reverseBytes(S)S",
    CompressInt "_compress_i" "java/lang/Integer.compress(II)I",
    CompressLong "_compress_l" "java/lang/Long.compress(JJ)J",
    ExpandInt "_expand_i" "java/lang/Integer.expand(II)I",
    ExpandLong "_expand_l" "java/lang/Long.expand(JJ)J",
    CompareUnsignedInt "_compareUnsigned_i" "java/lang/Integer.compareUnsigned(II)I",
    CompareUnsignedLong "_compareUnsigned_l" "java/lang/Long.compareUnsigned(JJ)I",
    DivideUnsignedInt "_divideUnsigned_i" "java/lang/Integer.divideUnsigned(II)I",
    DivideUnsignedLong "_divideUnsigned_l" "java/lang/Long.divideUnsigned(JJ)J",
    RemainderUnsignedInt "_remainderUnsigned_i" "java/lang/Integer.remainderUnsigned(II)I",
    RemainderUnsignedLong "_remainderUnsigned_l" "java/lang/Long.remainderUnsigned(JJ)J",
    IsDigit "_isDigit" "java/lang/CharacterDataLatin1.isDigit(I)Z",
    IsLowerCase "_isLowerCase" "java/lang/CharacterDataLatin1.isLowerCase(I)Z",
    IsUpperCase "_isUpperCase" "java/lang/CharacterDataLatin1.isUpperCase(I)Z",
    IsWhitespace "_isWhitespace" "java/lang/CharacterDataLatin1.isWhitespace(I)Z",
    CheckIndex "_Preconditions_checkIndex" "jdk/internal/util/Preconditions.checkIndex(IILjava/util/function/BiFunction;)I",
    CheckLongIndex "_Preconditions_checkLongIndex" "jdk/internal/util/Preconditions.checkIndex(JJLjava/util/function/BiFunction;)J",
}

const fn shape(method: &[u8]) -> (u8, bool) {
    let (mut i, mut n) = (0, 0);
    while method[i] != b'(' {
        i += 1;
    }
    i += 1;
    // An object is the last parameter, and none of these looks at it.
    while method[i] != b')' && method[i] != b'L' {
        n += 1 + is_wide(method[i]) as u8;
        i += 1;
    }
    (n, is_wide(method[method.len() - 1]))
}

const fn is_wide(descriptor: u8) -> bool {
    matches!(descriptor, b'J' | b'D')
}

const SIGN: u64 = 1 << 63;
const QUIET: u64 = 1 << 51;
/// The bits of `Double.NaN` and of `Float.NaN`.
const NAN: i64 = 0x7ff8 << 48;
const NAN_FLOAT: i64 = 0x7fc0 << 16;

/// What fits in an int is given, else nothing: so for a long with `i64`.
fn fits(v: i128, wide: bool) -> Option<i64> {
    if wide {
        v.try_into().ok()
    } else {
        i32::try_from(v).ok().map(i64::from)
    }
}

/// Of two numbers the one that `Math.max` gives, by whether it is that of these two; for `Math.min` likewise.
fn one_of(a: i64, b: i64, [x, y]: [f64; 2], max: bool, zero_with_sign: i64) -> i64 {
    // The first of two zeros isn't larger than the second only by its sign; and what isn't a number is given as it is.
    let is_first = match (x, y) {
        _ if x.is_nan() => true,
        (0.0, 0.0) if max => a != zero_with_sign,
        (0.0, 0.0) => b != zero_with_sign,
        _ if max => x >= y,
        _ => x <= y,
    };
    if is_first {
        a
    } else {
        b
    }
}

/// The nearest whole number, of two as near the larger one; 0 for what isn't a number.
fn rounded(v: f64) -> f64 {
    let below = v.floor();
    below + (v - below >= 0.5) as u8 as f64
}

/// The bits of `v` that `mask` names, one beside the other from the lowest on; or the other way round.
fn moved_bits(v: u64, mask: u64, together: bool) -> u64 {
    let places = (0..64).filter(|i| mask >> i & 1 == 1);
    places.enumerate().fold(0, |all, (n, i)| {
        let (from, to) = if together { (i, n as u32) } else { (n as u32, i) };
        all | (v >> from & 1) << to
    })
}

/// The float that a number of 16 bits is: 5 for its exponent, 10 behind the point.
fn of_half(bits: u16) -> i64 {
    let (sign, exponent, behind) = ((bits >> 15) as u32, bits as u32 >> 10 & 31, bits as u32 & 0x3ff);
    let v = match exponent {
        31 => 0xff << 23 | behind << 13,
        0 => (behind as f32 / (1 << 24) as f32).to_bits(),
        e => (e + 112) << 23 | behind << 13,
    };
    (sign << 31 | v) as i32 as i64
}

/// The nearest number of 16 bits, of two as near the even one.
fn half(v: f32) -> u16 {
    let bits = v.to_bits();
    let sign = (bits >> 16) as u16 & 0x8000;
    if v.is_nan() {
        // A processor cuts off what has no room, and makes it a quiet one. The JDK's Java code mixes the low bits into the others.
        return sign | 0x7e00 | (bits >> 13 & 0x1ff) as u16;
    }
    let a = v.abs() as f64;
    if a >= 65520.0 {
        return sign | 0x7c00;
    }
    // Whole steps of its last bit: below the normal numbers always 2 to the power of -24.
    let exponent = ((bits >> 23 & 0xff) as i32 - 127).max(-14);
    let steps = (a * power_of_two(10 - exponent)).round_ties_even() as u16;
    // With a bit for the number in front of the point, which counts one into the exponent.
    sign | ((((exponent + 14) as u16) << 10) + steps)
}

/// 2 to the power of this, for a normal number: exact, as Rust does not promise of `powi`.
fn power_of_two(exponent: i32) -> f64 {
    f64::from_bits(((1023 + exponent) as u64) << 52)
}

impl Calculation {
    /// Of how many slots, and whether it gives a long or a double.
    pub(crate) fn shape(self) -> (usize, bool) {
        let (n, wide) = SHAPES[self as usize];
        (n as usize, wide)
    }

    /// Of these slots; none where the JDK's code throws.
    fn tried(self, of: &[i64]) -> Option<i64> {
        use Calculation::*;
        let wide = self.shape().1;
        let a = of[0];
        // The second of two, which stands behind both slots of a first that has two.
        let b = match of.len() {
            1 => 0,
            2 => of[1],
            _ => of[2],
        };
        let (large, more) = (a as i128, b as i128);
        let int = |v: i32| v as i64;
        let exact = |f: Function| of_d(f.of(db(a), 0.0));
        Some(match self {
            AbsInt => int((a as i32).wrapping_abs()),
            AbsLong => a.wrapping_abs(),
            AbsFloat => int(a as i32 & i32::MAX),
            AbsDouble => a & i64::MAX,
            MaxInt | MaxLong | StrictMaxInt => a.max(b),
            MinInt | MinLong | StrictMinInt => a.min(b),
            MaxFloat | MinFloat | StrictMaxFloat | StrictMinFloat => {
                let both = [fl(a) as f64, fl(b) as f64];
                one_of(a, b, both, matches!(self, MaxFloat | StrictMaxFloat), of_f(-0.0))
            }
            MaxDouble | MinDouble | StrictMaxDouble | StrictMinDouble => {
                one_of(a, b, [db(a), db(b)], matches!(self, MaxDouble | StrictMaxDouble), of_d(-0.0))
            }
            AddInt | AddLong => fits(large + more, wide)?,
            SubtractInt | SubtractLong => fits(large - more, wide)?,
            MultiplyInt | MultiplyLong => fits(large * more, wide)?,
            IncrementInt | IncrementLong => fits(large + 1, wide)?,
            DecrementInt | DecrementLong => fits(large - 1, wide)?,
            NegateInt | NegateLong => fits(-large, wide)?,
            MultiplyHigh => ((large * more) >> 64) as i64,
            UnsignedMultiplyHigh => ((a as u64 as u128 * b as u64 as u128) >> 64) as i64,
            Sqrt | StrictSqrt => match db(a) {
                v if v.is_nan() => a | QUIET as i64,
                // As processors of x86-64 make one: with the sign.
                v if v < 0.0 => SIGN as i64 | NAN,
                v => of_d(v.sqrt()),
            },
            Floor | Ceil if db(a).is_nan() => a,
            Rint if db(a).is_nan() => (a | QUIET as i64) & !(SIGN as i64),
            Floor => of_d(db(a).floor()),
            Ceil => of_d(db(a).ceil()),
            Rint => of_d(db(a).round_ties_even()),
            RoundDouble => rounded(db(a)) as i64,
            RoundFloat => int(rounded(fl(a) as f64) as i32),
            // As the instruction of x86-64 that HotSpot takes: the second goes before the first, and that before the third.
            FmaDouble => match [b, a, of[4]].into_iter().find(|v| db(*v).is_nan()) {
                Some(v) => v | QUIET as i64,
                None => match db(a).mul_add(db(b), db(of[4])) {
                    v if v.is_nan() => SIGN as i64 | NAN,
                    v => of_d(v),
                },
            },
            FmaFloat => match [of[1], a, of[2]].into_iter().find(|v| fl(*v).is_nan()) {
                Some(v) => v | 1 << 22,
                None => match fl(a).mul_add(fl(of[1]), fl(of[2])) {
                    v if v.is_nan() => int(i32::MIN) | NAN_FLOAT,
                    v => of_f(v),
                },
            },
            SignumDouble if db(a) == 0.0 || db(a).is_nan() => a,
            SignumDouble => of_d(1f64.copysign(db(a))),
            SignumFloat if fl(a) == 0.0 || fl(a).is_nan() => a,
            SignumFloat => of_f(1f32.copysign(fl(a))),
            CopySignDouble => a & i64::MAX | b & i64::MIN,
            CopySignFloat => int(a as i32 & i32::MAX | b as i32 & i32::MIN),
            Sin => exact(Function::Sin),
            Cos => exact(Function::Cos),
            Tan => exact(Function::Tan),
            Sinh => exact(Function::Sinh),
            Tanh => exact(Function::Tanh),
            Log => exact(Function::Log),
            Log10 => exact(Function::Log10),
            Exp => exact(Function::Exp),
            Pow => of_d(Function::Pow.of(db(a), db(b))),
            Cbrt => exact(Function::Cbrt),
            HalfToFloat => match of_half(a as u16) {
                v if fl(v).is_nan() => v | 1 << 22,
                v => v,
            },
            FloatToHalf => int(half(fl(a)) as i16 as i32),
            DoubleBits if db(a).is_nan() => NAN,
            DoubleBits => a,
            FloatBits if fl(a).is_nan() => NAN_FLOAT,
            FloatBits => a,
            DoubleIsFinite => db(a).is_finite() as i64,
            DoubleIsInfinite => db(a).is_infinite() as i64,
            FloatIsFinite => fl(a).is_finite() as i64,
            FloatIsInfinite => fl(a).is_infinite() as i64,
            BitCountInt => (a as u32).count_ones() as i64,
            BitCountLong => a.count_ones() as i64,
            LeadingZerosInt => (a as u32).leading_zeros() as i64,
            LeadingZerosLong => a.leading_zeros() as i64,
            TrailingZerosInt => (a as u32).trailing_zeros() as i64,
            TrailingZerosLong => a.trailing_zeros() as i64,
            ReverseInt => int((a as i32).reverse_bits()),
            ReverseLong => a.reverse_bits(),
            ReverseBytesInt => int((a as i32).swap_bytes()),
            ReverseBytesLong => a.swap_bytes(),
            ReverseBytesChar => (a as u16).swap_bytes() as i64,
            ReverseBytesShort => (a as i16).swap_bytes() as i64,
            CompressInt | ExpandInt => int(moved_bits(a as u32 as u64, b as u32 as u64, self == CompressInt) as i32),
            CompressLong | ExpandLong => moved_bits(a as u64, b as u64, self == CompressLong) as i64,
            CompareUnsignedInt => (a as u32).cmp(&(b as u32)) as i64,
            CompareUnsignedLong => (a as u64).cmp(&(b as u64)) as i64,
            DivideUnsignedInt => int((a as u32).checked_div(b as u32)? as i32),
            DivideUnsignedLong => (a as u64).checked_div(b as u64)? as i64,
            RemainderUnsignedInt => int((a as u32).checked_rem(b as u32)? as i32),
            RemainderUnsignedLong => (a as u64).checked_rem(b as u64)? as i64,
            IsDigit => matches!(a, 0x30..=0x39) as i64,
            IsLowerCase => matches!(a, 0x61..=0x7a | 0xaa | 0xb5 | 0xba | 0xdf..=0xf6 | 0xf8..=0xff) as i64,
            IsUpperCase => matches!(a, 0x41..=0x5a | 0xc0..=0xd6 | 0xd8..=0xde) as i64,
            IsWhitespace => matches!(a, 9..=13 | 0x1c..=0x20) as i64,
            CheckIndex | CheckLongIndex => (0 <= a && a < b).then_some(a)?,
        })
    }

    /// Whether the JDK's code may throw.
    fn may_throw(self) -> bool {
        use Calculation::*;
        let exact = AddInt as u8..=NegateLong as u8;
        let divides = DivideUnsignedInt as u8..=RemainderUnsignedLong as u8;
        exact.contains(&(self as u8)) || divides.contains(&(self as u8)) || matches!(self, CheckIndex | CheckLongIndex)
    }

    /// What the instruction gives: the result, or with `asks` whether the JDK's code throws.
    pub(crate) fn of(self, asks: bool, of: &[i64]) -> i64 {
        let v = self.tried(of);
        if asks {
            v.is_none() as i64
        } else {
            v.expect("it was asked before whether it throws")
        }
    }

    /// The code for its method.
    pub(crate) fn code(self, jvm: &Jvm, id: u32) -> Vec<Ins> {
        use Calculation::*;
        let is_openj9 = match jvm.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        if matches!(self, HalfToFloat | FloatToHalf) && is_openj9 {
            return vec![InJava(id)];
        }
        let m = &jvm.methods[id as usize];
        let descriptor = m.name.split_once('(').expect("a method has one").1;
        // An object that is the first isn't looked at either.
        let mut at = (m.flags & STATIC == 0) as u16;
        let mut parameters = vec![];
        for wide in descriptor.bytes().take_while(|d| !matches!(d, b')' | b'L')).map(is_wide) {
            parameters.push(if wide { LocalWide(at) } else { Local(at) });
            at += 1 + wide as u16;
        }
        let mut code = Code::new(&[]);
        if self.may_throw() {
            code.add(&parameters).add(&[Calculate(self, true), If(self::If::Ne, label(0))]);
        }
        // OpenJ9 gives what the JDK's code does, and HotSpot what the processor has, for what isn't a number.
        let asks = match self {
            FmaDouble => Some(DoubleIsFinite),
            FmaFloat => Some(FloatIsFinite),
            _ => None,
        };
        let asks = asks.filter(|_| match jvm.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        });
        if let Some(asks) = asks {
            for p in &parameters {
                code.add(&[*p, Calculate(asks, false), If(self::If::Eq, label(0))]);
            }
        }
        code.add(&parameters).add(&[Calculate(self, false), if self.shape().1 { ReturnWide } else { ReturnValue }]);
        if self.may_throw() || asks.is_some() {
            code.mark(0).add(&[InJava(id)]);
        }
        code.end()
    }
}
