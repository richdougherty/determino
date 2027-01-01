//! Class files of before version 50 say nothing of the types at a place, and HotSpot has a verifier of its own for them, in a
//! library. Here is what it has against the instructions themselves. Then it follows the code to find the types, which
//! `verify/flow.rs` does.

use crate::jvm::classfile::{ClassFile, Code, Const};
use crate::jvm::link::{slots, types};
use crate::jvm::verify::{length, two};

/// What is wrong, and whether that is an error of the file's form.
pub(crate) struct Wrong {
    pub says: String,
    pub is_format: bool,
}

/// The first thing that is wrong with a method's code.
pub(crate) fn fault(file: &ClassFile, code: &Code) -> Option<Wrong> {
    let b = &code.bytes;
    let is = |says: &str| Some(Wrong { says: says.into(), is_format: false });
    let mut begins = vec![false; b.len()];
    let mut at = 0;
    while at < b.len() {
        begins[at] = true;
        match length(b, at) {
            Some(n) if b[at] < 0xca => at += n,
            None if has_length(b, at) => {
                return is(&format!("Code stops in the middle of instruction  starting at offset {at}"));
            }
            _ => return is(&format!("Illegal instruction found at offset {at}")),
        }
    }
    for at in (0..b.len()).filter(|at| begins[*at]) {
        if let Some(says) = of_one(file, code, &begins, at) {
            return is(says);
        }
    }
    let begins_at = |at: u16| begins.get(at as usize).is_some_and(|b| *b);
    let is_format = |says: &str| Some(Wrong { says: says.into(), is_format: true });
    if code.stack == 0 && !code.handlers.is_empty() {
        return is("Stack size too large");
    }
    for &[from, to, at, _] in &code.handlers {
        if !(from < to && begins_at(from) && (to as usize == b.len() || begins_at(to))) {
            return is_format("Illegal exception table range");
        }
        if at == 0 || !begins_at(at) {
            return is_format("Illegal exception table handler");
        }
    }
    None
}

/// Whether an instruction that isn't whole is one at all.
fn has_length(b: &[u8], at: usize) -> bool {
    let four = |at: usize| b.get(at..at + 4).map(|b| i32::from_be_bytes(b.try_into().expect("four")) as i64);
    let switch = (at + 4) & !3;
    const MOST: i64 = 65535;
    match b[at] {
        0xaa => four(switch + 8).zip(four(switch + 4)).is_some_and(|(high, low)| (0..=MOST).contains(&(high - low))),
        0xab => four(switch + 4).is_some_and(|n| (0..=MOST).contains(&n)),
        0xc4 => b.get(at + 1).is_some_and(|op| matches!(op, 0x15..=0x19 | 0x36..=0x3a | 0x84 | 0xa9)),
        op => op <= 0xc9,
    }
}

fn of_one(file: &ClassFile, code: &Code, begins: &[bool], at: usize) -> Option<&'static str> {
    const FAR: i32 = 65535;
    let b = &code.bytes;
    let four = |at: usize| i32::from_be_bytes(b[at..at + 4].try_into().expect("looked at above"));
    let goes_to = |by: i32| {
        (-FAR..=FAR).contains(&by)
            && usize::try_from(at as i64 + by as i64).ok().and_then(|to| begins.get(to)).is_some_and(|b| *b)
    };
    let local = |kind: u8, local: usize| {
        (local + matches!(kind, 1 | 3) as usize >= code.locals as usize).then_some("Illegal local variable number")
    };
    let (op, number) = match b[at] {
        0xc4 => (b[at + 1], two(b, at + 2) as usize),
        op => (op, b.get(at + 1).map_or(0, |i| *i as usize)),
    };
    // A constant that has to be one of these.
    let constant = |i: u16, is: &dyn Fn(&Const) -> bool| match file.get(i) {
        Ok(c) if i > 0 => (!is(c)).then_some("Illegal type in constant pool"),
        _ => Some("Illegal constant pool index"),
    };
    let is_class = |c: &Const| matches!(c, Const::Text(7, _));
    match op {
        0x12 | 0x13 => constant(if op == 0x12 { number as u16 } else { two(b, at + 1) }, &|c| match c {
            Const::Int(_) | Const::Float(_) | Const::Text(8, _) => true,
            Const::Text(7, _) => file.version >= 49,
            _ => false,
        }),
        0x14 => constant(two(b, at + 1), &|c| matches!(c, Const::Long(_) | Const::Double(_))),
        0x15..=0x19 => local(op - 0x15, number),
        0x1a..=0x2d => local((op - 0x1a) / 4, (op - 0x1a) as usize % 4),
        0x36..=0x3a => local(op - 0x36, number),
        0x3b..=0x4e => local((op - 0x3b) / 4, (op - 0x3b) as usize % 4),
        0x84 | 0xa9 => local(0, number),
        0x99..=0xa8 | 0xc6 | 0xc7 if !goes_to(two(b, at + 1) as i16 as i32) => Some("Illegal target of jump or branch"),
        0xc8 | 0xc9 if !goes_to(four(at + 1)) => Some("Illegal target of jump or branch"),
        0xaa | 0xab => {
            let first = (at + 4) & !3;
            if b[at + 1..first].iter().any(|b| *b != 0) {
                return Some("Non zero padding bytes in switch");
            }
            let (count, each) = match op {
                0xaa => (four(first + 8) as i64 - four(first + 4) as i64 + 1, 4),
                _ => (four(first + 4) as i64, 8),
            };
            let key = |k: usize| four(first + 8 + 8 * k);
            if op == 0xab && (1..count as usize).any(|k| key(k - 1) >= key(k)) {
                return Some("Unsorted lookup switch");
            }
            if !goes_to(four(first)) {
                return Some("Illegal default target in switch");
            }
            (!(0..count as usize).all(|k| goes_to(four(first + 12 + each * k))))
                .then_some("Illegal branch in tableswitch")
        }
        0xb2..=0xb5 => constant(two(b, at + 1), &|c| matches!(c, Const::Pair(9, ..))),
        0xb6..=0xb9 => {
            let kind = if op == 0xb9 { 11 } else { 10 };
            if let Some(says) = constant(two(b, at + 1), &|c| matches!(c, Const::Pair(k, ..) if *k == kind)) {
                return Some(says);
            }
            let (_, name, descriptor) = file.member(two(b, at + 1)).ok()?;
            if name == "<init>" {
                return (op != 0xb7).then_some("Must call initializers using invokespecial");
            }
            if name.starts_with('<') {
                return Some("Illegal call to internal method");
            }
            if op == 0xb9 && slots(&types(descriptor).0) + 1 != b[at + 3] as u32 {
                return Some("Inconsistent args_size for invokeinterface");
            }
            (op == 0xb9 && b[at + 4] != 0).then_some("Fourth operand byte of invokeinterface must be zero")
        }
        0xba => Some("invokedynamic bytecode is not supported in this class file version"),
        0xbc => (!(4..=11).contains(&b[at + 1])).then_some("Bad type passed to newarray"),
        0xbb | 0xbd | 0xc0 | 0xc1 | 0xc5 => {
            if let Some(says) = constant(two(b, at + 1), &is_class) {
                return Some(says);
            }
            let deep = file.text(two(b, at + 1)).ok()?.bytes().take_while(|b| *b == b'[').count();
            match op {
                0xbb if deep > 0 => Some("Illegal creation of multi-dimensional array"),
                0xbd if deep >= 255 => Some("Array with too many dimensions"),
                0xc5 if b[at + 3] == 0 || b[at + 3] as usize > deep => Some("Illegal dimension argument"),
                _ => None,
            }
        }
        _ => None,
    }
}
