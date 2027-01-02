//! The instructions of a method, which are made of units of 16 bits.

use crate::{wrong, Wrong};
use serde::{Deserialize, Serialize};

/// What a move, an access or a result is of.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Kind {
    /// An int or a float.
    Int,
    /// A long or a double, in two registers.
    Wide,
    Object,
    Boolean,
    Byte,
    Char,
    Short,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Cond {
    Eq,
    Ne,
    Lt,
    Ge,
    Gt,
    Le,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Invoke {
    Virtual,
    Super,
    /// A private method or a constructor.
    Direct,
    Static,
    Interface,
}

/// Of one number.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Unary {
    NegInt,
    NotInt,
    NegLong,
    NotLong,
    NegFloat,
    NegDouble,
    IntToLong,
    IntToFloat,
    IntToDouble,
    LongToInt,
    LongToFloat,
    LongToDouble,
    FloatToInt,
    FloatToLong,
    FloatToDouble,
    DoubleToInt,
    DoubleToLong,
    DoubleToFloat,
    IntToByte,
    IntToChar,
    IntToShort,
}

/// Of two numbers. The last ones compare.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Binary {
    AddInt,
    SubInt,
    MulInt,
    DivInt,
    RemInt,
    AndInt,
    OrInt,
    XorInt,
    ShlInt,
    ShrInt,
    UshrInt,
    AddLong,
    SubLong,
    MulLong,
    DivLong,
    RemLong,
    AndLong,
    OrLong,
    XorLong,
    ShlLong,
    ShrLong,
    UshrLong,
    AddFloat,
    SubFloat,
    MulFloat,
    DivFloat,
    RemFloat,
    AddDouble,
    SubDouble,
    MulDouble,
    DivDouble,
    RemDouble,
    /// The other number less the register: with a number in the instruction alone.
    FromInt,
    /// -1 if one isn't a number; the ones with G give 1.
    CmplFloat,
    CmpgFloat,
    CmplDouble,
    CmpgDouble,
    CmpLong,
}

use {Binary::*, Unary::*};

const UNARY: [Unary; 21] = [
    NegInt,
    NotInt,
    NegLong,
    NotLong,
    NegFloat,
    NegDouble,
    IntToLong,
    IntToFloat,
    IntToDouble,
    LongToInt,
    LongToFloat,
    LongToDouble,
    FloatToInt,
    FloatToLong,
    FloatToDouble,
    DoubleToInt,
    DoubleToLong,
    DoubleToFloat,
    IntToByte,
    IntToChar,
    IntToShort,
];
const BINARY: [Binary; 32] = [
    AddInt, SubInt, MulInt, DivInt, RemInt, AndInt, OrInt, XorInt, ShlInt, ShrInt, UshrInt, AddLong, SubLong, MulLong,
    DivLong, RemLong, AndLong, OrLong, XorLong, ShlLong, ShrLong, UshrLong, AddFloat, SubFloat, MulFloat, DivFloat,
    RemFloat, AddDouble, SubDouble, MulDouble, DivDouble, RemDouble,
];
const COMPARE: [Binary; 5] = [CmplFloat, CmpgFloat, CmplDouble, CmpgDouble, CmpLong];
const WITH_NUMBER: [Binary; 11] =
    [AddInt, FromInt, MulInt, DivInt, RemInt, AndInt, OrInt, XorInt, ShlInt, ShrInt, UshrInt];
const KINDS: [Kind; 7] = [Kind::Int, Kind::Wide, Kind::Object, Kind::Boolean, Kind::Byte, Kind::Char, Kind::Short];
const CONDS: [Cond; 6] = [Cond::Eq, Cond::Ne, Cond::Lt, Cond::Ge, Cond::Gt, Cond::Le];
const INVOKES: [Invoke; 5] = [Invoke::Virtual, Invoke::Super, Invoke::Direct, Invoke::Static, Invoke::Interface];

/// The arguments of a call: a long or a double has two of them.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Registers {
    /// So many of these.
    Few(u8, [u8; 5]),
    /// From that one on, so many.
    Row(u16, u8),
}

impl Registers {
    /// The others.
    pub fn without_first(self) -> Registers {
        match self {
            Registers::Few(count, [_, rest @ ..]) => {
                let mut of = [0; 5];
                of[..4].copy_from_slice(&rest);
                Registers::Few(count.saturating_sub(1), of)
            }
            Registers::Row(from, count) => Registers::Row(from + 1, count.saturating_sub(1)),
        }
    }

    pub fn all(self) -> Vec<u16> {
        match self {
            Registers::Few(n, r) => r[..n as usize].iter().map(|r| *r as u16).collect(),
            Registers::Row(from, n) => (0..n as u16).map(|i| from.wrapping_add(i)).collect(),
        }
    }
}

/// One instruction. Registers are `u16`; strings, types, fields, methods and their types are numbers in the file's tables; where
/// it goes is counted in units from the method's beginning.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Insn {
    Nop,
    Move {
        kind: Kind,
        to: u16,
        from: u16,
    },
    /// What the call before gave.
    MoveResult {
        kind: Kind,
        to: u16,
    },
    MoveException {
        to: u16,
    },
    ReturnVoid,
    Return {
        kind: Kind,
        from: u16,
    },
    Const {
        to: u16,
        value: i32,
    },
    ConstWide {
        to: u16,
        value: i64,
    },
    ConstString {
        to: u16,
        string: u32,
    },
    ConstClass {
        to: u16,
        ty: u32,
    },
    ConstMethodHandle {
        to: u16,
        handle: u32,
    },
    ConstMethodType {
        to: u16,
        proto: u32,
    },
    MonitorEnter(u16),
    MonitorExit(u16),
    CheckCast {
        of: u16,
        ty: u32,
    },
    InstanceOf {
        to: u16,
        of: u16,
        ty: u32,
    },
    ArrayLength {
        to: u16,
        array: u16,
    },
    NewInstance {
        to: u16,
        ty: u32,
    },
    NewArray {
        to: u16,
        length: u16,
        ty: u32,
    },
    /// The next instruction takes it, as the result of a call.
    FilledNewArray {
        ty: u32,
        with: Registers,
    },
    /// The elements stand in the code, so many bytes each.
    FillArrayData {
        array: u16,
        size: u16,
        data: Vec<u8>,
    },
    Throw(u16),
    Goto(u32),
    /// The keys and where each goes; else on to the next instruction.
    Switch {
        of: u16,
        cases: Vec<(i32, u32)>,
    },
    If {
        cond: Cond,
        a: u16,
        b: u16,
        to: u32,
    },
    /// Against zero or null.
    IfZero {
        cond: Cond,
        a: u16,
        to: u32,
    },
    ArrayGet {
        kind: Kind,
        to: u16,
        array: u16,
        index: u16,
    },
    ArrayPut {
        kind: Kind,
        from: u16,
        array: u16,
        index: u16,
    },
    Get {
        kind: Kind,
        to: u16,
        object: u16,
        field: u32,
    },
    Put {
        kind: Kind,
        from: u16,
        object: u16,
        field: u32,
    },
    StaticGet {
        kind: Kind,
        to: u16,
        field: u32,
    },
    StaticPut {
        kind: Kind,
        from: u16,
        field: u32,
    },
    Invoke {
        how: Invoke,
        method: u32,
        with: Registers,
    },
    /// A `MethodHandle`'s or a `VarHandle`'s, with the types of this very call.
    InvokePolymorphic {
        method: u32,
        proto: u32,
        with: Registers,
    },
    InvokeCustom {
        site: u32,
        with: Registers,
    },
    Unary {
        what: Unary,
        to: u16,
        from: u16,
    },
    Binary {
        what: Binary,
        to: u16,
        a: u16,
        b: u16,
    },
    BinaryNumber {
        what: Binary,
        to: u16,
        a: u16,
        b: i16,
    },
    /// What the instructions ahead of it refer to, and nobody runs: a switch's or an array's.
    Data,
}

struct At<'a> {
    units: &'a [u16],
    at: usize,
}

impl At<'_> {
    fn unit(&self, n: usize) -> Result<u16, Wrong> {
        match self.units.get(self.at + n) {
            Some(u) => Ok(*u),
            None => wrong(format!("a method that ends within the instruction at {}", self.at)),
        }
    }

    fn two(&self, n: usize) -> Result<u32, Wrong> {
        Ok(self.unit(n)? as u32 | (self.unit(n + 1)? as u32) << 16)
    }

    fn goes(&self, by: i32) -> Result<u32, Wrong> {
        match (self.at as i64 + by as i64).try_into() {
            Ok(to) if (to as usize) < self.units.len() => Ok(to),
            _ => wrong(format!("the instruction at {} goes {by} units, out of its method", self.at)),
        }
    }

    fn few(&self, a: u8) -> Result<Registers, Wrong> {
        let of = self.unit(2)?;
        let n = a >> 4;
        if n > 5 {
            return wrong(format!("the call at {} has {n} arguments in few registers", self.at));
        }
        Ok(Registers::Few(n, [of as u8 & 15, (of >> 4) as u8 & 15, (of >> 8) as u8 & 15, (of >> 12) as u8, a & 15]))
    }

    fn switch(&self, is_packed: bool) -> Result<Vec<(i32, u32)>, Wrong> {
        let table = At { units: self.units, at: self.goes(self.two(1)? as i32)? as usize };
        if table.unit(0)? != if is_packed { 0x100 } else { 0x200 } {
            return wrong(format!("the switch at {} has no table", self.at));
        }
        let count = table.unit(1)? as usize;
        let one = |n: usize| {
            let (key, to) = match is_packed {
                true => ((table.two(2)? as i32).wrapping_add(n as i32), table.two(4 + 2 * n)?),
                false => (table.two(2 + 2 * n)? as i32, table.two(2 + 2 * count + 2 * n)?),
            };
            Ok((key, self.goes(to as i32)?))
        };
        (0..count).map(one).collect()
    }

    fn array_data(&self) -> Result<(u16, Vec<u8>), Wrong> {
        let table = At { units: self.units, at: self.goes(self.two(1)? as i32)? as usize };
        if table.unit(0)? != 0x300 {
            return wrong(format!("the fill-array-data at {} has no data", self.at));
        }
        let (size, count) = (table.unit(1)?, table.two(2)?);
        let bytes = size as usize * count as usize;
        let units = (0..bytes.div_ceil(2)).map(|n| table.unit(4 + n)).collect::<Result<Vec<_>, _>>()?;
        let mut data: Vec<u8> = units.into_iter().flat_map(u16::to_le_bytes).collect();
        data.truncate(bytes);
        Ok((size, data))
    }

    /// The instruction here, and how many units it has.
    fn read(&self) -> Result<(Insn, usize), Wrong> {
        let first = self.unit(0)?;
        let (op, aa) = (first as u8, first >> 8);
        // Two registers of four bits each.
        let (a, b) = (aa & 15, aa >> 4);
        let of = |from: u8| (op - from) as usize;
        Ok(match op {
            0x00 => match aa {
                0 => (Insn::Nop, 1),
                1 => (Insn::Data, 4 + 2 * self.unit(1)? as usize),
                2 => (Insn::Data, 2 + 4 * self.unit(1)? as usize),
                3 => (Insn::Data, 4 + (self.unit(1)? as usize * self.two(2)? as usize).div_ceil(2)),
                _ => return wrong(format!("an instruction {first:#06x}")),
            },
            0x01..=0x09 => {
                let kind = KINDS[of(1) / 3];
                let (to, from, size) = match of(1) % 3 {
                    0 => (a, b, 1),
                    1 => (aa, self.unit(1)?, 2),
                    _ => (self.unit(1)?, self.unit(2)?, 3),
                };
                (Insn::Move { kind, to, from }, size)
            }
            0x0a..=0x0c => (Insn::MoveResult { kind: KINDS[of(0x0a)], to: aa }, 1),
            0x0d => (Insn::MoveException { to: aa }, 1),
            0x0e => (Insn::ReturnVoid, 1),
            0x0f..=0x11 => (Insn::Return { kind: KINDS[of(0x0f)], from: aa }, 1),
            0x12 => (Insn::Const { to: a, value: (b as i32) << 28 >> 28 }, 1),
            0x13 => (Insn::Const { to: aa, value: self.unit(1)? as i16 as i32 }, 2),
            0x14 => (Insn::Const { to: aa, value: self.two(1)? as i32 }, 3),
            0x15 => (Insn::Const { to: aa, value: (self.unit(1)? as i32) << 16 }, 2),
            0x16 => (Insn::ConstWide { to: aa, value: self.unit(1)? as i16 as i64 }, 2),
            0x17 => (Insn::ConstWide { to: aa, value: self.two(1)? as i32 as i64 }, 3),
            0x18 => (Insn::ConstWide { to: aa, value: self.two(1)? as i64 | (self.two(3)? as i64) << 32 }, 5),
            0x19 => (Insn::ConstWide { to: aa, value: (self.unit(1)? as i64) << 48 }, 2),
            0x1a => (Insn::ConstString { to: aa, string: self.unit(1)? as u32 }, 2),
            0x1b => (Insn::ConstString { to: aa, string: self.two(1)? }, 3),
            0x1c => (Insn::ConstClass { to: aa, ty: self.unit(1)? as u32 }, 2),
            0x1d => (Insn::MonitorEnter(aa), 1),
            0x1e => (Insn::MonitorExit(aa), 1),
            0x1f => (Insn::CheckCast { of: aa, ty: self.unit(1)? as u32 }, 2),
            0x20 => (Insn::InstanceOf { to: a, of: b, ty: self.unit(1)? as u32 }, 2),
            0x21 => (Insn::ArrayLength { to: a, array: b }, 1),
            0x22 => (Insn::NewInstance { to: aa, ty: self.unit(1)? as u32 }, 2),
            0x23 => (Insn::NewArray { to: a, length: b, ty: self.unit(1)? as u32 }, 2),
            0x24 => (Insn::FilledNewArray { ty: self.unit(1)? as u32, with: self.few(aa as u8)? }, 3),
            0x25 => {
                (Insn::FilledNewArray { ty: self.unit(1)? as u32, with: Registers::Row(self.unit(2)?, aa as u8) }, 3)
            }
            0x26 => {
                let (size, data) = self.array_data()?;
                (Insn::FillArrayData { array: aa, size, data }, 3)
            }
            0x27 => (Insn::Throw(aa), 1),
            0x28 => (Insn::Goto(self.goes(aa as i8 as i32)?), 1),
            0x29 => (Insn::Goto(self.goes(self.unit(1)? as i16 as i32)?), 2),
            0x2a => (Insn::Goto(self.goes(self.two(1)? as i32)?), 3),
            0x2b | 0x2c => (Insn::Switch { of: aa, cases: self.switch(op == 0x2b)? }, 3),
            0x2d..=0x31 => {
                let bc = self.unit(1)?;
                (Insn::Binary { what: COMPARE[of(0x2d)], to: aa, a: bc & 255, b: bc >> 8 }, 2)
            }
            0x32..=0x37 => (Insn::If { cond: CONDS[of(0x32)], a, b, to: self.goes(self.unit(1)? as i16 as i32)? }, 2),
            0x38..=0x3d => {
                (Insn::IfZero { cond: CONDS[of(0x38)], a: aa, to: self.goes(self.unit(1)? as i16 as i32)? }, 2)
            }
            0x44..=0x4a => {
                let bc = self.unit(1)?;
                (Insn::ArrayGet { kind: KINDS[of(0x44)], to: aa, array: bc & 255, index: bc >> 8 }, 2)
            }
            0x4b..=0x51 => {
                let bc = self.unit(1)?;
                (Insn::ArrayPut { kind: KINDS[of(0x4b)], from: aa, array: bc & 255, index: bc >> 8 }, 2)
            }
            0x52..=0x58 => (Insn::Get { kind: KINDS[of(0x52)], to: a, object: b, field: self.unit(1)? as u32 }, 2),
            0x59..=0x5f => (Insn::Put { kind: KINDS[of(0x59)], from: a, object: b, field: self.unit(1)? as u32 }, 2),
            0x60..=0x66 => (Insn::StaticGet { kind: KINDS[of(0x60)], to: aa, field: self.unit(1)? as u32 }, 2),
            0x67..=0x6d => (Insn::StaticPut { kind: KINDS[of(0x67)], from: aa, field: self.unit(1)? as u32 }, 2),
            0x6e..=0x72 => {
                (Insn::Invoke { how: INVOKES[of(0x6e)], method: self.unit(1)? as u32, with: self.few(aa as u8)? }, 3)
            }
            0x74..=0x78 => {
                let with = Registers::Row(self.unit(2)?, aa as u8);
                (Insn::Invoke { how: INVOKES[of(0x74)], method: self.unit(1)? as u32, with }, 3)
            }
            0x7b..=0x8f => (Insn::Unary { what: UNARY[of(0x7b)], to: a, from: b }, 1),
            0x90..=0xaf => {
                let bc = self.unit(1)?;
                (Insn::Binary { what: BINARY[of(0x90)], to: aa, a: bc & 255, b: bc >> 8 }, 2)
            }
            0xb0..=0xcf => (Insn::Binary { what: BINARY[of(0xb0)], to: a, a, b }, 1),
            0xd0..=0xd7 => {
                (Insn::BinaryNumber { what: WITH_NUMBER[of(0xd0)], to: a, a: b, b: self.unit(1)? as i16 }, 2)
            }
            0xd8..=0xe2 => {
                let bc = self.unit(1)?;
                (Insn::BinaryNumber { what: WITH_NUMBER[of(0xd8)], to: aa, a: bc & 255, b: (bc >> 8) as i8 as i16 }, 2)
            }
            0xfa => {
                let (method, proto) = (self.unit(1)? as u32, self.unit(3)? as u32);
                (Insn::InvokePolymorphic { method, proto, with: self.few(aa as u8)? }, 4)
            }
            0xfb => {
                let (method, proto) = (self.unit(1)? as u32, self.unit(3)? as u32);
                (Insn::InvokePolymorphic { method, proto, with: Registers::Row(self.unit(2)?, aa as u8) }, 4)
            }
            0xfc => (Insn::InvokeCustom { site: self.unit(1)? as u32, with: self.few(aa as u8)? }, 3),
            0xfd => {
                (Insn::InvokeCustom { site: self.unit(1)? as u32, with: Registers::Row(self.unit(2)?, aa as u8) }, 3)
            }
            0xfe => (Insn::ConstMethodHandle { to: aa, handle: self.unit(1)? as u32 }, 2),
            0xff => (Insn::ConstMethodType { to: aa, proto: self.unit(1)? as u32 }, 2),
            _ => return wrong(format!("an instruction {op:#04x}, which DEX doesn't have")),
        })
    }
}

/// Each instruction with the unit where it begins.
pub fn decode(units: &[u16]) -> Result<Vec<(u32, Insn)>, Wrong> {
    let (mut at, mut out) = (0, vec![]);
    while at < units.len() {
        let (insn, size) = At { units, at }.read()?;
        if at + size > units.len() {
            return wrong(format!("a method that ends within the instruction at {at}"));
        }
        out.push((at as u32, insn));
        at += size;
    }
    Ok(out)
}
