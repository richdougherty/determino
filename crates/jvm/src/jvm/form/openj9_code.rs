//! What OpenJ9 has against a method's instructions as it reads the class. It goes over them twice: whether there is each, then for
//! what they name and where they jump to.

use crate::jvm::classfile::{ClassFile, Code, Const};
use crate::jvm::link::{slots, types};
use crate::jvm::verify::{length, two};

/// It doesn't take a `tableswitch` of more.
const MOST_CASES: i64 = 16383;

struct Look<'a> {
    file: &'a ClassFile,
    code: &'a Code,
    begins: Vec<bool>,
}

/// The first place that it has something against, and what.
pub(crate) fn fault(file: &ClassFile, code: &Code) -> Option<(usize, &'static str)> {
    let b = &code.bytes;
    let mut look = Look { file, code, begins: vec![false; b.len()] };
    let four = |at: usize| b.get(at..at + 4).map(|b| i32::from_be_bytes(b.try_into().expect("four")) as i64);
    let (mut at, mut ends_early) = (0, false);
    while at < b.len() {
        look.begins[at] = true;
        let switch = (at + 4) & !3;
        match (b[at], length(b, at)) {
            (0xca.., _) => return Some((at, "JVMCFRE004 unknown bytecode")),
            (0xaa, n) => {
                let cases = four(switch + 8).zip(four(switch + 4)).map(|(high, low)| high - low + 1);
                if cases.is_some_and(|n| !(1..=MOST_CASES).contains(&n)) {
                    return Some((at, "JVMCFRE008 high < low in tableswitch bytecode"));
                }
                ends_early = n.is_none();
                at += n.unwrap_or(b.len());
            }
            (0xab, n) => {
                if four(switch + 4).is_some_and(|n| n < 0) {
                    return Some((at, "JVMCFRE010 negative count for match and offset pairs in lookupswitch bytecode"));
                }
                ends_early = n.is_none();
                at += n.unwrap_or(b.len());
            }
            (_, Some(n)) => at += n,
            // What follows it is looked at later. Here it is the last one.
            (_, None) => (ends_early, at) = (true, b.len()),
        }
    }
    if !ends_early {
        if let Some(fault) = look.handlers() {
            return Some(fault);
        }
    }
    let begins: Vec<usize> = (0..b.len()).filter(|at| look.begins[*at]).collect();
    let last = begins.last().copied();
    for at in begins {
        if ends_early && Some(at) == last {
            let is_wide = |op| matches!(op, 0x15..=0x19 | 0x36..=0x3a | 0x84 | 0xa9);
            return Some(match b[at] {
                0xc4 if !b.get(at + 1).is_some_and(|op| is_wide(*op)) => {
                    (at, "JVMCFRE043 bytecode cannot be made wide")
                }
                // It reads on behind them, where the tables are, and those have mostly nothing in them.
                0xaa if four((at + 4) & !3).is_none() => (at, "JVMCFRE008 high < low in tableswitch bytecode"),
                0xaa | 0xab => return look.switch(at).or(Some((at, "JVMCFRE034 bytecode incomplete"))),
                _ => (at, "JVMCFRE034 bytecode incomplete"),
            });
        }
        if let Some(says) = look.local(at).or_else(|| look.names(at)).or_else(|| look.jumps(at)) {
            return Some((at, says));
        }
        if let Some(fault) = look.switch(at) {
            return Some(fault);
        }
    }
    None
}

impl Look<'_> {
    fn handlers(&self) -> Option<(usize, &'static str)> {
        let end = self.begins.len();
        // Whether an instruction begins there; none if it is behind them all.
        let begins = |at: u16| self.begins.get(at as usize).copied();
        self.code.handlers.iter().find_map(|&[from, to, at, _]| {
            let wrong = |at: u16, says| Some((at as usize, says));
            match (begins(from), begins(to), begins(at)) {
                (None, ..) => wrong(from, "JVMCFRE020 exception handler start PC is invalid"),
                (Some(false), ..) => wrong(from, "JVMCFRE091 exception handler start PC is not an instruction"),
                (_, None, _) if to as usize > end => wrong(to, "JVMCFRE055 exception handler end PC is invalid"),
                (_, Some(false), _) => wrong(
                    to,
                    "JVMCFRE060 exception handler end PC is not an instruction or the end of the bytecode array",
                ),
                _ if from >= to => wrong(to, "JVMCFRE033 exception handler range is empty"),
                (.., None) => wrong(at, "JVMCFRE079 exception handler PC is invalid"),
                (.., Some(false)) => wrong(at, "JVMCFRE059 exception handler PC is not an instruction"),
                _ => None,
            }
        })
    }

    fn local(&self, at: usize) -> Option<&'static str> {
        let b = &self.code.bytes;
        let (op, local) = match b[at] {
            0xc4 => (b[at + 1], two(b, at + 2) as usize),
            op => (op, b.get(at + 1).map_or(0, |i| *i as usize)),
        };
        // Those with the number in them are four of each kind: int, long, float, double, object.
        let (kind, local, says) = match op {
            0x15..=0x19 => (op - 0x15, local, "JVMCFRE039 local variable index out of range in load"),
            0x1a..=0x2d => {
                let i = op - 0x1a;
                (i / 4, i as usize % 4, "JVMCFRE039 local variable index out of range in load")
            }
            0x36..=0x3a => (op - 0x36, local, "JVMCFRE048 local variable index out of range in store"),
            0x3b..=0x4e => {
                let i = op - 0x3b;
                (i / 4, i as usize % 4, "JVMCFRE048 local variable index out of range in store")
            }
            0x84 => (0, local, "JVMCFRE016 local variable index out of range in increment"),
            0xa9 => (0, local, "JVMCFRE058 local variable index out of range in subroutine return"),
            _ => return None,
        };
        (local + matches!(kind, 1 | 3) as usize >= self.code.locals as usize).then_some(says)
    }

    fn goes_to(&self, at: usize, by: i32, [outside, inside]: [&'static str; 2]) -> Option<&'static str> {
        match usize::try_from(at as i64 + by as i64).ok().and_then(|to| self.begins.get(to)) {
            None => Some(outside),
            Some(true) => None,
            Some(false) => Some(inside),
        }
    }

    fn jumps(&self, at: usize) -> Option<&'static str> {
        let b = &self.code.bytes;
        let by = match b[at] {
            0x99..=0xa8 | 0xc6 | 0xc7 => two(b, at + 1) as i16 as i32,
            0xc8 | 0xc9 => i32::from_be_bytes(b[at + 1..at + 5].try_into().expect("four")),
            _ => return None,
        };
        const SAYS: [&str; 2] =
            ["JVMCFRE107 offset out of range in jump bytecode", "JVMCFRE036 target not instruction in jump bytecode"];
        let is_own = (by == 0 && matches!(b[at], 0xa8 | 0xc9))
            .then_some("JVMCFRE180 A jsr instruction illegally points to its own bytecode index");
        self.goes_to(at, by, SAYS).or(is_own)
    }

    /// The instructions may end within its cases.
    fn switch(&self, at: usize) -> Option<(usize, &'static str)> {
        let b = &self.code.bytes;
        let first = (at + 4) & !3;
        let four = |at: usize| b.get(at..at + 4).map(|b| i32::from_be_bytes(b.try_into().expect("four")));
        let each = match b[at] {
            0xaa => 4,
            0xab => 8,
            _ => return None,
        };
        const SAYS: [&str; 2] = [
            "JVMCFRE101 offset out of range in switch bytecode",
            "JVMCFRE096 target not instruction in switch bytecode",
        ];
        let count = match each {
            4 => four(first + 8)? as i64 - four(first + 4)? as i64 + 1,
            _ => four(first + 4)? as i64,
        };
        // Of one that isn't whole it reads the places that there are first, if it is a `tableswitch`.
        let is_whole = first as i64 + 8 + 4 * (each == 4) as i64 + each * count <= b.len() as i64;
        let cases = (0..count as usize).map_while(|k| four(first + 12 + each as usize * k));
        four(first)
            .into_iter()
            .chain(cases.filter(|_| is_whole || each == 4))
            .find_map(|by| Some((at, self.goes_to(at, by, SAYS)?)))
    }

    fn names(&self, at: usize) -> Option<&'static str> {
        let (file, b) = (self.file, &self.code.bytes);
        let op = b[at];
        let i = match op {
            0x12 => b[at + 1] as u16,
            0x13 | 0x14 | 0xb2..=0xbb | 0xbd | 0xc0 | 0xc1 | 0xc5 => two(b, at + 1),
            0xbc => {
                let is = (4..=11).contains(&b[at + 1]);
                return (!is).then_some("JVMCFRE026 newarray bytecode type unrecognized");
            }
            _ => return None,
        };
        let Some(constant) = file.get(i).ok().filter(|_| i > 0) else {
            return Some("JVMCFRE045 constant pool index out of range");
        };
        let class = |says| (!matches!(constant, Const::Text(7, _))).then_some(says);
        match op {
            0x12..=0x14 => self.loads(constant, op == 0x14),
            0xb2..=0xb5 => (!matches!(constant, Const::Pair(9, ..)))
                .then_some("JVMCFRE054 field bytecode must reference a Fieldref"),
            0xb6..=0xb8 => {
                let is = match constant {
                    Const::Pair(10, ..) => true,
                    Const::Pair(11, ..) => op != 0xb6 && file.version >= 52,
                    _ => false,
                };
                if !is {
                    return Some("JVMCFRE116 invoke bytecode must reference a Methodref");
                }
                let name = file.member(i).ok()?.1;
                (name.starts_with('<') && !(op == 0xb7 && name == "<init>"))
                    .then_some("JVMCFRE063 invoke bytecode calls invalid method")
            }
            0xb9 => {
                if !matches!(constant, Const::Pair(11, ..)) {
                    return Some("JVMCFRE087 interface method bytecode must reference an InterfaceMethodref");
                }
                let (_, name, descriptor) = file.member(i).ok()?;
                if name.starts_with('<') {
                    return Some("JVMCFRE063 invoke bytecode calls invalid method");
                }
                if slots(&types(descriptor).0) + 1 != b[at + 3] as u32 {
                    return Some("JVMCFRE056 invokeinterface bytecode argument count wrong");
                }
                (b[at + 4] != 0).then_some("JVMCFRE044 invokeinterface bytecode reserved slot not zero")
            }
            0xba => {
                let Const::Pair(18, _, of) = constant else {
                    return Some(
                        "JVMCFRE125 invokedynamic bytecode must reference an InvokeDynamic constant pool entry",
                    );
                };
                if file.pair(*of).and_then(|p| file.text(p.0)).is_ok_and(|name| name.starts_with('<')) {
                    return Some("JVMCFRE063 invoke bytecode calls invalid method");
                }
                (two(b, at + 3) != 0).then_some("JVMCFRE126 invokedynamic bytecode reserved slots not zero")
            }
            0xbb => class("JVMCFRE035 new bytecode must reference a class"),
            0xbd => class("JVMCFRE011 anewarray bytecode must reference a class"),
            0xc0 => class("JVMCFRE049 checkcast bytecode must reference a class"),
            0xc1 => class("JVMCFRE094 instanceof bytecode must reference a class"),
            _ => {
                let Const::Text(7, _) = constant else {
                    return Some("JVMCFRE029 multianewarray bytecode must reference a class");
                };
                let deep = file.text(i).ok()?.bytes().take_while(|b| *b == b'[').count();
                if deep == 0 {
                    return Some("JVMCFRE027 multianewarray bytecode must reference an array class");
                }
                let n = b[at + 3] as usize;
                (n == 0 || n > deep).then_some("JVMCFRE100 too many dimensions requested in multianewarray bytecode")
            }
        }
    }

    /// What `ldc` and its kind may leave.
    fn loads(&self, constant: &Const, is_wide: bool) -> Option<&'static str> {
        let file = self.file;
        if let Const::Pair(17, _, of) = constant {
            let descriptor = file.pair(*of).and_then(|p| file.text(p.1)).unwrap_or("");
            return match matches!(descriptor, "J" | "D") {
                _ if file.version < 55 => {
                    Some("JVMCFRE160 Constant pool entry not valid in class files with versions < 55.0")
                }
                true if !is_wide => Some(
                    "JVMCFRE156 Constant_Dynamic entries referenced by the ldc and ldc_w bytecodes must not return 'long' or 'double'",
                ),
                false if is_wide => Some(
                    "JVMCFRE157 Constant_Dynamic entries referenced by the ldc2_w bytecode must return 'long' or 'double'",
                ),
                _ => None,
            };
        }
        match constant {
            Const::Long(_) | Const::Double(_) if is_wide => None,
            _ if is_wide => Some("JVMCFRE155 The ldc2_w bytecode must reference a constant or a Constant_Dynamic"),
            Const::Int(_) | Const::Float(_) | Const::Text(8, _) => None,
            Const::Text(7, _) => (file.version < 49)
                .then_some("JVMCFRE158 Constant pool entry not valid in class files with versions < 49.0"),
            Const::Text(16, _) | Const::Pair(15, ..) => (file.version < 51)
                .then_some("JVMCFRE159 Constant pool entry not valid in class files with versions < 51.0"),
            _ => Some("JVMCFRE154 The ldc and ldc_2 bytecodes must reference a constant or a Constant_Dynamic"),
        }
    }
}
