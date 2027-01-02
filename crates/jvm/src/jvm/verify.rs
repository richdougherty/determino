//! What a class file's code says of types, looked at before the class is used (JVMS 4.10.1): for each instruction, that
//! what is on the stack and in the locals is what it takes, by the types that the compiler wrote down for each place
//! that is jumped to.
//!
//! This looks at one class file alone. Whether one class is another's subclass isn't in it: that becomes a list of
//! questions, in the order in which HotSpot asks them. Their answers don't change what else is asked. For an answer
//! the classes have to be there, so this is when a program's loaders are asked for many of them, and when one that is
//! missing is noticed: see `Jvm::verifies`.
//!
//! Simple: the methods come in the file's order, in HotSpot by where in memory their names are. Of the message of a
//! `VerifyError` there is the first line and the place, not the frame and the code. Class
//! files before version 50 have no such types: see `verify/flow.rs`. One of version 50 that is found
//! wrong is looked at again in that older way, by which it may be right.

mod flow;

use crate::jvm::classfile::{ClassFile, Code, Const, In, Member};
use crate::jvm::form::{old_code, openj9_code};
use crate::jvm::link::{call, class_in, slots, types, SPECIAL};
use crate::jvm::loaders::{package, plain};
use crate::jvm::native::files::{label, Code as Makes};
use crate::jvm::{Flavour, Handler, If, Ins, Jvm, Ref, Stop, Trouble};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeSet, HashMap};

/// Class files have the types from this version on.
const FIRST: u16 = 50;
const UNSORTED: &str = "Bad lookupswitch instruction";
/// From this version on a class may have no `jsr`.
const WITHOUT_SUBROUTINES: u16 = 51;
const PROTECTED: u16 = 4;
const OBJECT: &str = "java/lang/Object";
const THROWABLE: &str = "java/lang/Throwable";
const INIT: &str = "<init>";

const UNDERFLOW: &str = "Operand stack underflow";
/// Only OpenJ9 has words of its own for that.
const NOT_THROWN: &str = "Not throwable";

/// What a class file gets wrong.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Fault {
    pub says: String,
    /// The number of the method, and the instruction's place in it.
    pub method: u16,
    pub at: u32,
}

/// Is `from`, which may be an array, a subclass of the class `to`? Any object is an interface's.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Ask {
    pub to: String,
    /// Empty: `to` just has to be there.
    pub from: String,
    /// It is asked for the sake of a protected member: then `java.lang.Object` is no interface's.
    pub protected: bool,
    /// What is wrong if not.
    pub fault: Fault,
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(crate) struct Checked {
    pub asks: Vec<Ask>,
    /// What is wrong whatever the answers are, once all are yes.
    pub fault: Option<Fault>,
}

/// What a class has above it.
pub(crate) trait Above {
    fn is_above(&self, class: &str) -> bool;
    /// This member of a class above is protected, and that of another package.
    fn is_protected(&self, class: &str, name: &str, descriptor: &str) -> bool;
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum V {
    /// Not to be used.
    Top,
    Int,
    Float,
    Long,
    Double,
    /// The second halves of these.
    LongEnd,
    DoubleEnd,
    Null,
    /// An object or an array, and nobody knows of which class. Only in code that says nothing of its types.
    Any,
    /// Where a subroutine goes back to.
    Back(u32),
    /// `this`, before the constructor above has been called.
    This,
    /// What this `new` has made, before its constructor.
    New(u16),
    /// A class or an array, by its number in `names`.
    Ref(u32),
}

/// What an instruction takes.
#[derive(Clone, Copy, PartialEq, Eq)]
enum Wants {
    A(V),
    Reference,
}

/// The flag of a field that is set before the constructor above is called, in a class file that may have such.
const STRICT: u16 = 0x800;
/// The kind of a frame that lists strict fields.
const EARLY: u8 = 246;
const AFTER_EARLY: &str = "Early larval frame must be followed by a base frame";

#[derive(Clone, PartialEq, Eq)]
struct Frame {
    locals: Vec<V>,
    /// So many of them were spoken of.
    count: usize,
    stack: Vec<V>,
    /// `this` isn't made yet.
    unmade: bool,
    /// The strict fields of `this`, as `name:descriptor`, that the constructor hasn't set, and has to before it calls the
    /// one above.
    unset: Vec<String>,
}

impl V {
    fn end(self) -> Option<V> {
        match self {
            V::Long => Some(V::LongEnd),
            V::Double => Some(V::DoubleEnd),
            _ => None,
        }
    }

    fn is_end(self) -> bool {
        matches!(self, V::LongEnd | V::DoubleEnd)
    }

    fn is_reference(self) -> bool {
        matches!(self, V::Null | V::Any | V::This | V::New(_) | V::Ref(_))
    }
}

/// `Err`: what is wrong at this instruction.
type Goes<T = ()> = Result<T, String>;

fn wrong<T>(says: impl Into<String>) -> Goes<T> {
    Err(says.into())
}

struct Checker<'a> {
    file: &'a ClassFile,
    above: &'a dyn Above,
    is_openj9: bool,
    this: String,
    names: Vec<String>,
    numbers: HashMap<String, u32>,
    asked: BTreeSet<(u32, u32, bool)>,
    asks: Vec<Ask>,
    // Of the method that is being looked at.
    method: u16,
    at: u32,
    stack: usize,
    /// Where an instruction begins; where one that makes an object does.
    begins: Vec<bool>,
    makes: Vec<bool>,
    frames: Vec<(u32, Frame)>,
    /// Where the instruction goes, in code without frames.
    flows: Option<Vec<usize>>,
}

impl<'a> Checker<'a> {
    fn new(file: &'a ClassFile, above: &'a dyn Above, is_openj9: bool) -> Self {
        Self {
            file,
            above,
            is_openj9,
            this: plain(&file.name),
            names: vec![],
            numbers: HashMap::new(),
            asked: BTreeSet::new(),
            asks: vec![],
            method: 0,
            at: 0,
            stack: 0,
            begins: vec![],
            makes: vec![],
            frames: vec![],
            flows: None,
        }
    }
}

pub(crate) fn check(file: &ClassFile, above: &dyn Above, is_openj9: bool) -> Checked {
    let mut c = Checker::new(file, above, is_openj9);
    let mut fault = None;
    for (i, m) in file.methods.iter().enumerate() {
        let Some(code) = m.code.as_ref().filter(|c| c.dalvik.is_none()) else { continue };
        (c.method, c.at) = (i as u16, 0);
        if let Err(says) = c.goes_through(m, code) {
            fault = Some(c.fault(says));
            break;
        }
    }
    Checked { asks: c.asks, fault }
}

/// How long the instruction at a place is, if there is such a one and it is whole.
pub fn length(b: &[u8], at: usize) -> Option<usize> {
    let four = |i: usize| Some(i32::from_be_bytes(b.get(i..i + 4)?.try_into().ok()?));
    let switch = (at + 4) & !3;
    let n = match *b.get(at)? {
        0x10 | 0x12 | 0x15..=0x19 | 0x36..=0x3a | 0xbc => 2,
        0x11 | 0x13 | 0x14 | 0x84 | 0x99..=0xa7 | 0xb2..=0xb8 | 0xbb | 0xbd | 0xc0 | 0xc1 | 0xc6 | 0xc7 => 3,
        0xc5 => 4,
        0xb9 | 0xba | 0xc8 => 5,
        0xaa => {
            let all = (four(switch + 8)? as i64) - (four(switch + 4)? as i64) + 1;
            switch - at + 12 + 4 * usize::try_from(all).ok().filter(|n| (1..=65535).contains(n))?
        }
        0xab => switch - at + 8 + 8 * usize::try_from(four(switch + 4)?).ok().filter(|n| *n <= 65535)?,
        0xc4 => match b.get(at + 1)? {
            0x84 => 6,
            0x15..=0x19 | 0x36..=0x3a | 0xa9 => 4,
            _ => return None,
        },
        0xa8 => 3,
        0xa9 => 2,
        0xc9 => 5,
        0xcb.. => return None,
        _ => 1,
    };
    (at + n <= b.len()).then_some(n)
}

impl Checker<'_> {
    fn fault(&self, says: String) -> Fault {
        Fault { says, method: self.method, at: self.at }
    }

    fn class(&mut self, name: &str) -> V {
        if let Some(n) = self.numbers.get(name) {
            return V::Ref(*n);
        }
        self.names.push(name.into());
        self.numbers.insert(name.into(), self.names.len() as u32 - 1);
        V::Ref(self.names.len() as u32 - 1)
    }

    fn itself(&mut self) -> V {
        let this = self.this.clone();
        self.class(&this)
    }

    /// The name of what is a class or an array.
    fn name(&self, v: V) -> &str {
        match v {
            V::Ref(n) => &self.names[n as usize],
            _ => "",
        }
    }

    /// Of one in a descriptor. Long and double have a second half.
    fn typed(&mut self, descriptor: &str) -> V {
        match descriptor.as_bytes().first() {
            Some(b'J') => V::Long,
            Some(b'F') => V::Float,
            Some(b'D') => V::Double,
            Some(b'L') => self.class(&plain(class_in(descriptor))),
            Some(b'[') => self.class(&plain(descriptor)),
            Some(b'V') | None => V::Top,
            _ => V::Int,
        }
    }

    /// There is another constant, or none.
    fn no_such_constant(&self, i: u16) -> String {
        let what = if self.file.has(i) { "Illegal type at constant pool entry" } else { "Illegal constant pool index" };
        format!("{what} {i} in class {}", self.this.replace('/', "."))
    }

    /// The class that a constant names.
    fn class_at(&mut self, i: u16) -> Goes<V> {
        match self.file.get(i) {
            Ok(Const::Text(7, _)) => {
                let name = plain(self.file.text(i).map_err(|s| s.0)?);
                Ok(self.class(&name))
            }
            _ => wrong(self.no_such_constant(i)),
        }
    }

    /// One type for the other (JVMS 4.10.1.2); if that depends on the classes, it is asked. `says`: what is wrong if not.
    fn fits(&mut self, from: V, to: V, protected: bool, says: &str) -> bool {
        match (to, from) {
            _ if to == from || to == V::Top => true,
            (V::Ref(_), V::Null | V::Any) => true,
            (V::Ref(t), V::Ref(f)) => self.is_one(f, t, protected, says),
            _ => false,
        }
    }

    fn is_one(&mut self, from: u32, to: u32, protected: bool, says: &str) -> bool {
        let (f, t) = (self.names[from as usize].clone(), self.names[to as usize].clone());
        if f == t || t == OBJECT {
            return true;
        }
        if let Some(of) = t.strip_prefix('[') {
            // Of simple types only the same will do.
            let is_simple = |d: &str| !d.starts_with(['L', '[']);
            return match f.strip_prefix('[') {
                Some(f) if !is_simple(f) && !is_simple(of) => {
                    let (V::Ref(f), V::Ref(of)) = (self.class(class_in(f)), self.class(class_in(of))) else {
                        return false;
                    };
                    self.is_one(f, of, protected, says)
                }
                _ => false,
            };
        }
        if self.asked.insert((from, to, protected)) {
            let fault = self.fault(says.into());
            self.asks.push(Ask { to: t, from: f, protected, fault });
        }
        true
    }

    fn push(&mut self, f: &mut Frame, v: V) -> Goes {
        f.stack.push(v);
        f.stack.extend(v.end());
        if f.stack.len() > self.stack {
            return wrong("Operand stack overflow");
        }
        Ok(())
    }

    fn pop(&mut self, f: &mut Frame, wants: Wants) -> Goes<V> {
        const BAD: &str = "Bad type on operand stack";
        let bad = if !self.is_old() {
            BAD
        } else {
            match wants {
                Wants::A(V::Int) => "Expecting to find integer on stack",
                Wants::A(V::Float) => "Expecting to find float on stack",
                Wants::A(V::Long | V::LongEnd) => "Expecting to find long on stack",
                Wants::A(V::Double | V::DoubleEnd) => "Expecting to find double on stack",
                _ => "Expecting to find object/array on stack",
            }
        };
        if let Wants::A(v @ (V::Long | V::Double)) = wants {
            if self.is_old() && f.stack.last().is_some_and(|top| Some(*top) != v.end()) {
                return wrong(bad);
            }
            if f.stack.len() < 2 {
                return wrong(UNDERFLOW);
            }
            self.pop(f, Wants::A(v.end().expect("it has one")))?;
        }
        let Some(v) = f.stack.pop() else { return wrong(UNDERFLOW) };
        let fits = match wants {
            Wants::A(to) => self.fits(v, to, false, BAD),
            Wants::Reference => v.is_reference(),
        };
        if fits {
            Ok(v)
        } else {
            wrong(bad)
        }
    }

    /// Whether HotSpot's older verifier says what is wrong, which names the types.
    fn is_old(&self) -> bool {
        self.flows.is_some() && !self.is_openj9
    }

    /// Any that is one long; if `end`, the second half of one of two.
    fn pop_slot(&mut self, f: &mut Frame, end: bool) -> Goes<V> {
        match f.stack.pop() {
            None => wrong(UNDERFLOW),
            // What nobody may use is no value to take from the stack either.
            Some(v) if self.is_old() && !end && v.is_end() => wrong("Attempt to split long or double on the stack"),
            Some(V::Long | V::Double | V::Top) if !end => wrong("Bad type on operand stack"),
            Some(v) if v.is_end() == end && !(end && !matches!(f.stack.last(), Some(V::Long | V::Double))) => Ok(v),
            Some(_) => wrong("Bad type on operand stack"),
        }
    }

    fn get(&mut self, f: &Frame, i: usize, wants: Wants) -> Goes<V> {
        let is_wide = matches!(wants, Wants::A(V::Long | V::Double));
        if self.is_old() && i + is_wide as usize >= f.count {
            return wrong(match is_wide {
                true => format!("Accessing value from uninitialized register pair {i}/{}", i + 1),
                false => format!("Accessing value from uninitialized register {i}"),
            });
        }
        if is_wide && i + 1 >= f.count {
            return wrong("get long/double overflows locals");
        }
        let Some(v) = f.locals.get(i).copied() else { return wrong("Local variable table overflow") };
        let fits = match wants {
            Wants::A(to) => v == to && to.end().is_none_or(|e| f.locals.get(i + 1) == Some(&e)),
            Wants::Reference => v.is_reference(),
        };
        if fits {
            Ok(v)
        } else if !self.is_old() {
            wrong("Bad local variable type")
        } else if is_wide {
            wrong(format!("Register pair {i}/{} contains wrong type", i + 1))
        } else if matches!(v, V::Back(_)) {
            wrong(format!("Cannot load return address from register {i}"))
        } else {
            wrong(format!("Register {i} contains wrong type"))
        }
    }

    fn set(&mut self, f: &mut Frame, i: usize, v: V) -> Goes {
        for (i, v) in (i..).zip([Some(v), v.end()].into_iter().flatten()) {
            match f.locals.get(i) {
                None => return wrong("Local variable table overflow"),
                // What was half there isn't any more.
                Some(old) if old.end().is_some() && i + 1 < f.locals.len() => f.locals[i + 1] = V::Top,
                Some(old) if old.is_end() && f.locals[i - 1].end() == Some(*old) => f.locals[i - 1] = V::Top,
                Some(_) => {}
            }
            f.locals[i] = v;
            f.count = f.count.max(i + 1);
        }
        Ok(())
    }

    /// Does a frame fit what was written down for a place?
    fn fits_frame(&mut self, f: &Frame, to: usize, says: &str) -> bool {
        let to = self.frames[to].1.clone();
        let same = f.stack.len() == to.stack.len();
        same && f.locals.iter().chain(&f.stack).zip(to.locals.iter().chain(&to.stack)).all(|(v, t)| {
            // An unmade one is only itself.
            self.fits(*v, *t, false, says)
        }) && (to.unmade || !f.unmade)
            // More fields may be left to set there, and none forgotten.
            && f.unset.iter().all(|n| to.unset.contains(n))
    }

    fn jumps(&mut self, f: &Frame, by: i32) -> Goes {
        let to = self.at as i64 + by as i64;
        if by.unsigned_abs() > 65535 {
            return wrong(format!("Illegal target of jump or branch (bci {} + offset {by})", self.at));
        }
        if let Some(flows) = &mut self.flows {
            flows.push(to as usize);
            return Ok(());
        }
        let Ok(i) = self.frames.binary_search_by_key(&to, |f| f.0 as i64) else {
            return wrong(format!("Expecting a stackmap frame at branch target {to}"));
        };
        let says = format!("Inconsistent stackmap frames at branch target {to}");
        if self.fits_frame(f, i, &says) {
            Ok(())
        } else {
            wrong(says)
        }
    }

    /// Whoever catches what this instruction throws gets the locals as they are.
    fn throws(&mut self, f: &Frame, code: &Code, unmade: bool) -> Goes {
        if self.flows.is_some() {
            return Ok(());
        }
        for &[from, to, at, class] in &code.handlers {
            if !(from as u32..to as u32).contains(&self.at) {
                continue;
            }
            let caught = if class == 0 { self.class(THROWABLE) } else { self.class_at(class)? };
            let mut f = Frame { stack: vec![], unmade: f.unmade || unmade, ..f.clone() };
            self.push(&mut f, caught)?;
            let Ok(i) = self.frames.binary_search_by_key(&(at as u32), |f| f.0) else {
                if self.is_openj9 && self.at == from as u32 {
                    // It looks at the handlers before it goes on from the instruction ahead.
                    let ahead = self.begins[..from as usize].iter().rposition(|b| *b);
                    self.at = ahead.unwrap_or(0) as u32;
                }
                return wrong(format!("Expecting a stackmap frame at branch target {at}"));
            };
            let says = format!("Stack map does not match the one at exception handler {at}");
            if !self.fits_frame(&f, i, &says) {
                return wrong(says);
            }
        }
        Ok(())
    }

    fn first(&mut self, m: &Member, code: &Code) -> Goes<Frame> {
        let mut f = Frame { locals: vec![], count: 0, stack: vec![], unmade: false, unset: vec![] };
        if m.flags & 8 == 0 {
            f.unmade = m.name == INIT && self.this != OBJECT;
            let this = self.itself();
            f.locals.push(if f.unmade { V::This } else { this });
            if f.unmade {
                f.unset = self.strict_fields();
            }
        }
        for d in types(&m.descriptor).0 {
            let v = self.typed(d);
            f.locals.push(v);
            f.locals.extend(v.end());
        }
        f.count = f.locals.len();
        if f.count > code.locals as usize {
            return wrong("Arguments can't fit into locals");
        }
        f.locals.resize(code.locals as usize, V::Top);
        Ok(f)
    }

    /// The frames that the compiler wrote down (JVMS 4.7.4).
    fn written(&mut self, first: &Frame, code: &Code) -> Goes {
        self.frames.clear();
        let Some(bytes) = &code.frames else { return Ok(()) };
        self.reads_frames(first, code, &mut In(bytes)).map_err(|s| match s.is_empty() {
            true => "StackMapTable error: bad format".into(),
            false => s,
        })
    }

    fn reads_frames(&mut self, first: &Frame, code: &Code, r: &mut In) -> Goes {
        let short = |_| String::new();
        let mut f = first.clone();
        let mut next = 0;
        for _ in 0..r.u2().map_err(short)? {
            let mut kind = r.take(1).map_err(short)?[0];
            // One before the call of the constructor above, with the strict fields that aren't set yet, holds another. One
            // without such a list has that of the frame before it.
            let lists = kind == EARLY && self.file.has_strict_fields();
            if lists {
                f.unset = self.reads_unset(first, r)?;
                kind = r.take(1).map_err(|_| AFTER_EARLY.to_string())?[0];
                if kind == EARLY {
                    return wrong(AFTER_EARLY);
                }
            }
            let delta = match kind {
                0..=127 => kind & 63,
                128..=246 => return wrong(""),
                _ => 0,
            };
            let delta = if kind < 128 { delta as u32 } else { r.u2().map_err(short)? as u32 };
            f.stack.clear();
            match kind {
                64..=127 | 247 => f.stack = self.reads_types(r, 1)?,
                248..=250 => {
                    for _ in 0..251 - kind {
                        let n = if f.count > 1 && f.locals[f.count - 1].is_end() { 2 } else { 1 };
                        f.count = f.count.checked_sub(n).ok_or("")?;
                        f.locals[f.count..].fill(V::Top);
                    }
                    f.unmade = f.locals.contains(&V::This);
                }
                252..=254 => {
                    let new = self.reads_types(r, kind as usize - 251)?;
                    f.unmade |= new.contains(&V::This);
                    f.locals.truncate(f.count);
                    f.locals.extend(new);
                }
                255 => {
                    let n = r.u2().map_err(short)?;
                    f.locals = self.reads_types(r, n as usize)?;
                    f.unmade = f.locals.contains(&V::This);
                    let n = r.u2().map_err(short)?;
                    f.stack = self.reads_types(r, n as usize)?;
                }
                _ => {}
            }
            if kind >= 252 {
                f.count = f.locals.len();
            }
            if !f.unmade {
                if lists {
                    return wrong("Cannot have uninitialized strict fields without an uninitializedThis");
                }
                f.unset.clear();
            }
            if f.count > code.locals as usize || f.stack.len() > self.stack {
                return wrong("StackMapTable error: too many");
            }
            f.locals.resize(code.locals as usize, V::Top);
            let at = next + delta;
            next = at + 1;
            if !self.begins.get(at as usize).is_some_and(|b| *b) {
                return wrong("StackMapTable error: bad offset");
            }
            self.frames.push((at, f.clone()));
        }
        if r.0.is_empty() {
            Ok(())
        } else {
            wrong("StackMapTable error: wrong attribute size")
        }
    }

    fn reads_unset(&mut self, first: &Frame, r: &mut In) -> Goes<Vec<String>> {
        let short = |_| String::new();
        let mut out = Vec::new();
        for _ in 0..r.u2().map_err(short)? {
            let i = r.u2().map_err(short)?;
            let named = self.file.pair(i).and_then(|(name, d)| Ok((self.file.text(name)?, self.file.text(d)?)));
            let Ok((name, d)) = named else {
                return wrong(format!("Invalid constant pool index in early larval frame: {i}"));
            };
            let field = format!("{name}:{d}");
            if !first.unset.contains(&field) {
                return wrong(format!("Strict fields not a subset of initial strict instance fields: {field}"));
            }
            out.push(field);
        }
        Ok(out)
    }

    /// The fields that an object has to have before the constructor above is called.
    fn strict_fields(&self) -> Vec<String> {
        if !self.file.has_strict_fields() {
            return vec![];
        }
        let strict = |m: &&Member| m.flags & (STRICT | 8) == STRICT;
        self.file.fields.iter().filter(strict).map(|m| format!("{}:{}", m.name, m.descriptor)).collect()
    }

    fn reads_types(&mut self, r: &mut In, n: usize) -> Goes<Vec<V>> {
        let short = |_| String::new();
        let mut out = Vec::new();
        for _ in 0..n {
            let v = match r.take(1).map_err(short)?[0] {
                0 => V::Top,
                1 => V::Int,
                2 => V::Float,
                3 => V::Double,
                4 => V::Long,
                5 => V::Null,
                6 => V::This,
                7 => {
                    let i = r.u2().map_err(short)?;
                    self.class_at(i).map_err(|_| "StackMapTable error: bad class index")?
                }
                8 => {
                    let at = r.u2().map_err(short)?;
                    if !self.makes.get(at as usize).is_some_and(|m| *m) {
                        return wrong("StackMapTable format error: bad offset for Uninitialized");
                    }
                    V::New(at)
                }
                _ => return wrong("StackMapTable error: bad verification type"),
            };
            out.push(v);
            out.extend(v.end());
        }
        Ok(out)
    }

    fn goes_through(&mut self, m: &Member, code: &Code) -> Goes {
        let b = &code.bytes;
        self.stack = code.stack as usize;
        let mut f = self.first(m, code)?;
        self.begins = vec![false; b.len()];
        self.makes = vec![false; b.len()];
        let mut at = 0;
        while at < b.len() {
            self.at = at as u32;
            let Some(n) = length(b, at) else { return wrong("Bad instruction") };
            (self.begins[at], self.makes[at]) = (true, b[at] == 0xbb);
            at += n;
        }
        self.at = 0;
        let throwable = self.class(THROWABLE);
        for &[from, to, at, class] in &code.handlers {
            let begins = |i: u16| self.begins.get(i as usize).is_some_and(|b| *b);
            for (what, i, is_it) in [
                ("start", from, begins(from)),
                ("end", to, begins(to) || to as usize == b.len()),
                ("handler", at, begins(at)),
            ] {
                if !is_it {
                    return wrong(format!("Illegal exception table {what}_pc {i}"));
                }
            }
            if class != 0 {
                let class = self.class_at(class)?;
                let says = format!("Catch type is not a subclass of Throwable in exception handler {at}");
                self.at = at as u32;
                if !self.fits(class, throwable, false, &says) {
                    return wrong(says);
                }
            }
        }
        self.at = 0;
        self.written(&f, code)?;
        let (mut at, mut last, mut goes_on, mut next) = (0, 0, true, 0);
        while at < b.len() {
            self.at = at as u32;
            let written = self.frames.get(next).filter(|f| f.0 == self.at).is_some();
            if written {
                const SAYS: &str = "Instruction type does not match stack map";
                if goes_on && !self.fits_frame(&f, next, SAYS) {
                    return wrong(SAYS);
                }
                f = self.frames[next].1.clone();
                next += 1;
            } else if !goes_on {
                if self.is_openj9 {
                    self.at = last;
                }
                return wrong("Expecting a stack map frame");
            }
            last = at as u32;
            let n = length(b, at).expect("looked at above");
            let (op, i) = match b[at] {
                0xc4 => (b[at + 1], two(b, at + 2) as usize),
                op => (op, b.get(at + 1).map_or(0, |i| *i as usize)),
            };
            // What is thrown before it has stored.
            let stores = matches!(op, 0x36..=0x4e);
            if stores {
                self.throws(&f, code, false)?;
            }
            let made;
            if self.is_openj9 && f.stack.len() < takes_at_once(op) {
                return wrong(UNDERFLOW);
            }
            (goes_on, made) = self.does(&mut f, m, code, op, i, at)?;
            if !stores {
                self.throws(&f, code, made)?;
            }
            at += n;
        }
        self.at = at as u32;
        if goes_on {
            return wrong("Control flow falls through code end");
        }
        Ok(())
    }

    /// Takes and leaves what these letters say, the last on top: I J F D as in descriptors, A for any object.
    fn simple(&mut self, f: &mut Frame, takes: &str, leaves: &str) -> Goes {
        let of = |c: char| match c {
            'I' => V::Int,
            'J' => V::Long,
            'F' => V::Float,
            _ => V::Double,
        };
        for c in takes.chars().rev() {
            self.pop(f, if c == 'A' { Wants::Reference } else { Wants::A(of(c)) })?;
        }
        leaves.chars().try_for_each(|c| self.push(f, of(c)))
    }

    /// One instruction. Whether the next one follows, and whether it has made `this`.
    fn does(&mut self, f: &mut Frame, m: &Member, code: &Code, op: u8, i: usize, at: usize) -> Goes<(bool, bool)> {
        const KINDS: [&str; 5] = ["I", "J", "F", "D", "A"];
        const DONE: Goes<(bool, bool)> = Ok((true, false));
        const ENDS: Goes<(bool, bool)> = Ok((false, false));
        let b = &code.bytes;
        let four = |i: usize| i32::from_be_bytes(b[i..i + 4].try_into().expect("four"));
        let index = || two(b, at + 1);
        match op {
            0x00 => {}
            0x01 => self.push(f, V::Null)?,
            0x02..=0x08 | 0x10 | 0x11 => self.push(f, V::Int)?,
            0x09 | 0x0a => self.push(f, V::Long)?,
            0x0b..=0x0d => self.push(f, V::Float)?,
            0x0e | 0x0f => self.push(f, V::Double)?,
            0x12..=0x14 => {
                let v = self.constant(if op == 0x12 { i as u16 } else { index() }, op == 0x14)?;
                self.push(f, v)?;
            }
            0x15..=0x2d => {
                let (kind, i) = if op < 0x1a { (op - 0x15, i) } else { ((op - 0x1a) / 4, ((op - 0x1a) % 4) as usize) };
                let wants = match kind {
                    0 => Wants::A(V::Int),
                    1 => Wants::A(V::Long),
                    2 => Wants::A(V::Float),
                    3 => Wants::A(V::Double),
                    _ => Wants::Reference,
                };
                let v = self.get(f, i, wants)?;
                self.push(f, v)?;
            }
            0x2e..=0x35 | 0x4f..=0x56 => self.array(f, op)?,
            0x36..=0x4e => {
                let (kind, i) = if op < 0x3b { (op - 0x36, i) } else { ((op - 0x3b) / 4, ((op - 0x3b) % 4) as usize) };
                let wants = match kind {
                    0 => Wants::A(V::Int),
                    1 => Wants::A(V::Long),
                    2 => Wants::A(V::Float),
                    3 => Wants::A(V::Double),
                    _ => Wants::Reference,
                };
                let v = self.pop(f, wants)?;
                self.set(f, i, v)?;
            }
            0x57..=0x5f => self.moves(f, op)?,
            0x60..=0x73 => {
                let k = KINDS[(op as usize - 0x60) % 4];
                self.simple(f, &k.repeat(2), k)?;
            }
            0x74..=0x77 => self.simple(f, KINDS[op as usize - 0x74], KINDS[op as usize - 0x74])?,
            0x78..=0x7d => self.simple(f, ["II", "JI"][op as usize % 2], KINDS[op as usize % 2])?,
            0x7e..=0x83 => self.simple(f, ["II", "JJ"][op as usize % 2], KINDS[op as usize % 2])?,
            0x84 => {
                self.get(f, i, Wants::A(V::Int))?;
            }
            0x85..=0x93 => {
                const FROM: [&str; 15] = ["I", "I", "I", "J", "J", "J", "F", "F", "F", "D", "D", "D", "I", "I", "I"];
                const TO: [&str; 15] = ["J", "F", "D", "I", "F", "D", "I", "J", "D", "I", "J", "F", "I", "I", "I"];
                self.simple(f, FROM[op as usize - 0x85], TO[op as usize - 0x85])?;
            }
            0x94 => self.simple(f, "JJ", "I")?,
            0x95 | 0x96 => self.simple(f, "FF", "I")?,
            0x97 | 0x98 => self.simple(f, "DD", "I")?,
            0x99..=0xa7 | 0xc6..=0xc8 => {
                let takes = match op {
                    0x99..=0x9e => "I",
                    0x9f..=0xa4 => "II",
                    0xa5 | 0xa6 => "AA",
                    0xc6 | 0xc7 => "A",
                    _ => "",
                };
                self.simple(f, takes, "")?;
                self.jumps(f, if op == 0xc8 { four(at + 1) } else { index() as i16 as i32 })?;
                return Ok((!matches!(op, 0xa7 | 0xc8), false));
            }
            0xaa | 0xab => {
                self.simple(f, "I", "")?;
                let from = (at + 4) & !3;
                if self.file.version < 51 && !self.is_openj9 && b[at + 1..from].iter().any(|b| *b != 0) {
                    return wrong("Nonzero padding byte in lookupswitch or tableswitch");
                }
                let (n, first, each) = match op {
                    0xaa => (four(from + 8) as i64 - four(from + 4) as i64 + 1, from + 12, 4),
                    _ => (four(from + 4) as i64, from + 12, 8),
                };
                let sorted = |k: usize| op == 0xaa || k == 0 || four(from + 8 * k) < four(from + 8 + 8 * k);
                // HotSpot looks at all of the keys first.
                if !self.is_openj9 && !(0..n as usize).all(sorted) {
                    return wrong(UNSORTED);
                }
                self.jumps(f, four(from))?;
                for k in 0..n as usize {
                    // OpenJ9 begins with the last place of a `tableswitch`.
                    let k = if self.is_openj9 && op == 0xaa { n as usize - 1 - k } else { k };
                    if !sorted(k) {
                        return wrong(UNSORTED);
                    }
                    self.jumps(f, four(first + each * k))?;
                }
                return ENDS;
            }
            0xac..=0xb0 => {
                let k = op as usize - 0xac;
                let v = match k {
                    4 => self.pop(f, Wants::Reference)?,
                    _ => {
                        let v = [V::Int, V::Long, V::Float, V::Double][k];
                        // Unlike elsewhere, the upper half is looked at before it matters whether there is a lower one.
                        if v.end().is_some_and(|e| f.stack.last().is_some_and(|top| *top != e)) {
                            return wrong("Bad type on operand stack");
                        }
                        self.pop(f, Wants::A(v))?
                    }
                };
                let to = self.typed(types(&m.descriptor).1);
                if to == V::Top {
                    return wrong("Method does not expect a return value");
                }
                if !self.fits(v, to, false, "Bad return type") {
                    return wrong("Bad return type");
                }
                return ENDS;
            }
            0xb1 => {
                if types(&m.descriptor).1 != "V" {
                    return wrong("Method expects a return value");
                }
                if f.unmade {
                    return wrong("Constructor must call super() or this() before return");
                }
                return ENDS;
            }
            0xb2..=0xb5 => self.field(f, op, index())?,
            0xb6..=0xba => return Ok((true, self.call(f, code, op, index())?)),
            0xbb => {
                let class = self.class_at(index())?;
                // For OpenJ9 an array of numbers is none here. It is when the object is to be made.
                let of = self.name(class).strip_prefix('[');
                if of.is_some_and(|of| !self.is_openj9 || of.len() > 1) {
                    return wrong("Illegal new instruction");
                }
                self.push(f, V::New(at as u16))?;
            }
            0xbc => {
                let Some(name) = i.checked_sub(4).and_then(|i| ["[Z", "[C", "[F", "[D", "[B", "[S", "[I", "[J"].get(i))
                else {
                    return wrong("Illegal newarray instruction");
                };
                self.simple(f, "I", "")?;
                let v = self.class(name);
                self.push(f, v)?;
            }
            0xbd => {
                self.simple(f, "I", "")?;
                let of = self.class_at(index())?;
                let of = self.name(of);
                let name = if of.starts_with('[') { format!("[{of}") } else { format!("[L{of};") };
                let v = self.class(&name);
                self.push(f, v)?;
            }
            0xbe => {
                let v = self.pop(f, Wants::Reference)?;
                if !matches!(v, V::Null | V::Any) && !self.name(v).starts_with('[') {
                    return wrong("Bad type on operand stack in arraylength");
                }
                self.push(f, V::Int)?;
            }
            // Those of subroutines, and a debugger's: they are known, but have no place here.
            0xa9 if b[at] == 0xc4 => return wrong("Bad wide instruction"),
            0xa8 | 0xa9 | 0xc9 | 0xca => return wrong(format!("Bad instruction: {op:x}")),
            0xbf => {
                let throwable = self.class(THROWABLE);
                let Some(v) = f.stack.pop() else { return wrong(UNDERFLOW) };
                let says = if self.is_openj9 { NOT_THROWN } else { "Bad type on operand stack" };
                let says = if self.is_old() { "Expecting to find object on stack" } else { says };
                if !self.fits(v, throwable, false, says) {
                    return wrong(says);
                }
                return ENDS;
            }
            0xc0 | 0xc1 => {
                let (class, object) = (self.class_at(index())?, self.class(OBJECT));
                self.pop(f, Wants::A(object))?;
                self.push(f, if op == 0xc0 { class } else { V::Int })?;
            }
            0xc2 | 0xc3 => self.simple(f, "A", "")?,
            0xc5 => {
                let (class, n) = (self.class_at(index())?, b[at + 3]);
                let deep = self.name(class).bytes().take_while(|b| *b == b'[').count();
                if deep == 0 {
                    return wrong("Illegal constant pool index in multianewarray instruction");
                }
                if n == 0 || deep < n as usize {
                    return wrong(format!("Illegal dimension in multianewarray instruction: {n}"));
                }
                (0..n).try_for_each(|_| self.simple(f, "I", ""))?;
                self.push(f, class)?;
            }
            _ => return wrong(format!("Bad instruction: {op:02x}")),
        }
        DONE
    }

    fn constant(&mut self, i: u16, wide: bool) -> Goes<V> {
        let v = match self.file.get(i) {
            Ok(Const::Int(_)) => V::Int,
            Ok(Const::Float(_)) => V::Float,
            Ok(Const::Long(_)) => V::Long,
            Ok(Const::Double(_)) => V::Double,
            Ok(Const::Text(7, _)) => self.class("java/lang/Class"),
            Ok(Const::Text(8, _)) => self.class("java/lang/String"),
            Ok(Const::Text(16, _)) => self.class("java/lang/invoke/MethodType"),
            Ok(Const::Pair(15, ..)) => self.class("java/lang/invoke/MethodHandle"),
            Ok(Const::Pair(17, _, of)) => {
                let of = self.file.pair(*of).and_then(|p| self.file.text(p.1)).map_err(|s| s.0)?;
                self.typed(of)
            }
            _ => V::Top,
        };
        if v == V::Top || v.end().is_some() != wide {
            return wrong(self.no_such_constant(i));
        }
        Ok(v)
    }

    fn array(&mut self, f: &mut Frame, op: u8) -> Goes {
        let (k, stores) = if op < 0x4f { (op as usize - 0x2e, false) } else { (op as usize - 0x4f, true) };
        let object = self.class(OBJECT);
        let v = [V::Int, V::Long, V::Float, V::Double, object, V::Int, V::Int, V::Int][k];
        if stores {
            // What an array takes is looked at when it is stored.
            self.pop(f, Wants::A(v))?;
        }
        self.pop(f, Wants::A(V::Int))?;
        let array = self.pop(f, Wants::Reference)?;
        let of = self.name(array).strip_prefix('[').unwrap_or("").to_string();
        let right = match k {
            4 => of.starts_with(['L', '[']),
            5 => matches!(&*of, "B" | "Z"),
            k => of == ["I", "J", "F", "D", "", "", "C", "S"][k],
        };
        // Null is each of them.
        let may_be = matches!(array, V::Null | V::Any);
        if !may_be && !right && self.is_old() {
            const OF: [&str; 8] =
                ["ints", "longs", "floats", "doubles", "objects or arrays", "bytes or Booleans", "chars", "shorts"];
            return wrong(format!("Expecting to find array of {} on stack", OF[k]));
        }
        if !may_be && !right {
            return wrong("Bad type on operand stack in an array's instruction");
        }
        if !stores {
            let v = match (k, array) {
                (4, V::Null | V::Any) => array,
                (4, _) => self.class(class_in(&of)),
                _ => v,
            };
            self.push(f, v)?;
        }
        Ok(())
    }

    /// Those that move what is on the stack about: `pop` to `swap`.
    fn moves(&mut self, f: &mut Frame, op: u8) -> Goes {
        // So many are taken, in ones or whole twos, and so many of the first of them are put below the others.
        let two = |c: &mut Self, f: &mut Frame| -> Goes<[V; 2]> {
            let is_wide = f.stack.last().is_some_and(|v| v.is_end());
            if f.stack.last() == Some(&V::Top) {
                let name = ["pop2", "", "", "dup_x2", "dup2", "dup2_x1", "dup2_x2"][op as usize - 0x58];
                return wrong(format!("Bad type on operand stack in {name}"));
            }
            let end = c.pop_slot(f, is_wide)?;
            // The first half of one of two is taken as what it is.
            let first = if is_wide { f.stack.pop().expect("looked at") } else { c.pop_slot(f, false)? };
            Ok([first, end])
        };
        let (mut out, top): (Vec<V>, Vec<V>);
        match op {
            0x57 => return self.pop_slot(f, false).map(|_| ()),
            0x58 => return two(self, f).map(|_| ()),
            0x59..=0x5b => top = vec![self.pop_slot(f, false)?],
            0x5f => {
                let (a, b) = (self.pop_slot(f, false)?, self.pop_slot(f, false)?);
                f.stack.extend([a, b]);
                return Ok(());
            }
            _ => top = two(self, f)?.into(),
        }
        out = match op {
            0x59 | 0x5c => vec![],
            0x5a | 0x5d => vec![self.pop_slot(f, false)?],
            _ => two(self, f)?.into(),
        };
        f.stack.extend(&top);
        f.stack.append(&mut out);
        f.stack.extend(&top);
        if f.stack.len() > self.stack {
            return wrong("Operand stack overflow");
        }
        Ok(())
    }

    fn field(&mut self, f: &mut Frame, op: u8, i: u16) -> Goes {
        let file = self.file;
        let (Ok(Const::Pair(9, class, _)), Ok((_, name, d))) = (file.get(i), file.member(i)) else {
            return wrong(self.no_such_constant(i));
        };
        let (class, v) = (self.class_at(*class)?, self.typed(d));
        match op {
            0xb2 => return self.push(f, v),
            0xb3 => return self.pop(f, Wants::A(v)).map(|_| ()),
            0xb4 => {
                let on = self.pop(f, Wants::A(class))?;
                self.protected(on, class, name, d, "Bad access to protected data in getfield")?;
                self.push(f, v)?;
            }
            _ => {
                self.pop(f, Wants::A(v))?;
                let Some(mut on) = f.stack.pop() else { return wrong(UNDERFLOW) };
                let this = self.itself();
                let own = |m: &Member| m.name == name && plain(&m.descriptor) == plain(d);
                let field = file.fields.iter().find(|m| own(m)).filter(|_| class == this);
                let is_strict = field.is_some_and(|m| m.flags & STRICT != 0) && file.has_strict_fields();
                if on == V::This && field.is_some() {
                    // A constructor may set its own before it calls the one above.
                    on = this;
                    if is_strict {
                        f.unset.retain(|n| *n != format!("{name}:{d}"));
                    }
                } else if is_strict && field.is_some_and(|m| m.flags & 0x10 != 0) {
                    return wrong("Illegal use of putfield on a strict field");
                }
                const SAYS: &str = "Bad type on operand stack in putfield";
                if !self.fits(on, class, false, SAYS) {
                    return wrong(SAYS);
                }
                self.protected(on, class, name, d, "Bad access to protected data in putfield")?;
            }
        }
        Ok(())
    }

    /// A protected member of a class above, in another package, is there only on objects of this class.
    fn protected(&mut self, on: V, class: V, name: &str, descriptor: &str, says: &str) -> Goes {
        let (this, of) = (self.itself(), self.name(class).to_string());
        if on == this || !self.above.is_above(&of) {
            return Ok(());
        }
        if let V::Ref(n) = class {
            if self.asked.insert((n, u32::MAX, false)) {
                let fault = self.fault(String::new());
                self.asks.push(Ask { to: of.clone(), from: String::new(), protected: false, fault });
            }
        }
        // An array has a public `clone`.
        let clones = of == OBJECT && name == "clone" && self.name(on).starts_with('[');
        if !clones && self.above.is_protected(&of, name, descriptor) && !self.fits(on, this, true, says) {
            return wrong(says);
        }
        Ok(())
    }

    /// A call. Whether it has made `this`.
    fn call(&mut self, f: &mut Frame, code: &Code, op: u8, i: u16) -> Goes<bool> {
        let file = self.file;
        let illegal = self.no_such_constant(i);
        let (class, name, d) = match (op, file.get(i)) {
            (0xba, Ok(Const::Pair(18, _, of))) => {
                let (name, d) = file.pair(*of).map_err(|s| s.0)?;
                (V::Top, file.text(name).map_err(|s| s.0)?, file.text(d).map_err(|s| s.0)?)
            }
            (0xb6, Ok(Const::Pair(10, class, _)))
            | (0xb7 | 0xb8, Ok(Const::Pair(10, class, _)))
            | (0xb9, Ok(Const::Pair(11, class, _))) => {
                let (_, name, d) = file.member(i).map_err(|s| s.0)?;
                (self.class_at(*class)?, name, d)
            }
            (0xb7 | 0xb8, Ok(Const::Pair(11, class, _))) if file.version >= 52 => {
                let (_, name, d) = file.member(i).map_err(|s| s.0)?;
                (self.class_at(*class)?, name, d)
            }
            _ => return wrong(illegal),
        };
        let (takes, gives) = types(d);
        let more = |n: usize| code.bytes[self.at as usize + n];
        if op == 0xb9 && more(3) as u32 != slots(&takes) + 1 {
            return wrong("Inconsistent args count operand in invokeinterface");
        }
        if op == 0xb9 && more(4) != 0 {
            return wrong("Fourth operand byte of invokeinterface must be zero");
        }
        if op == 0xba && (more(3), more(4)) != (0, 0) {
            return wrong("Third and fourth operand bytes of invokedynamic must be zero");
        }
        let this = self.itself();
        if name.starts_with('<') {
            if op != 0xb7 || name != INIT {
                return wrong("Illegal call to internal method");
            }
        } else if op == 0xb7 {
            let of = self.name(class).to_string();
            let near = class == this || file.interfaces.iter().chain([&file.super_name]).any(|n| plain(n) == of);
            if !near {
                const SAYS: &str = "Bad invokespecial instruction: current class isn't assignable to reference class.";
                if !self.fits(this, class, false, SAYS) {
                    return wrong(SAYS);
                }
                if matches!(file.get(i), Ok(Const::Pair(11, ..))) {
                    return wrong(
                        "Bad invokespecial instruction: interface method reference is in an indirect superinterface.",
                    );
                }
            }
        }
        for t in takes.iter().rev() {
            let v = self.typed(t);
            self.pop(f, Wants::A(v))?;
        }
        let mut made = false;
        match op {
            _ if name == INIT => made = self.makes(f, code, class, d)?,
            0xb6 => {
                let on = self.pop(f, Wants::A(class))?;
                self.protected(on, class, name, d, "Bad access to protected data in invokevirtual")?;
            }
            0xb7 => {
                self.pop(f, Wants::A(this))?;
            }
            0xb9 => {
                self.pop(f, Wants::A(class))?;
            }
            _ => {}
        }
        if gives != "V" {
            let v = self.typed(gives);
            self.push(f, v)?;
        }
        Ok(made)
    }

    /// A constructor is called: what it was called on is an object from now on, wherever it is.
    fn makes(&mut self, f: &mut Frame, code: &Code, class: V, descriptor: &str) -> Goes<bool> {
        let on = self.pop(f, Wants::Reference)?;
        let this = self.itself();
        let now = match on {
            V::This => {
                if class != this && self.name(class) != plain(&self.file.super_name) {
                    return wrong("Bad <init> method call");
                }
                if class != this && !f.unset.is_empty() {
                    let (n, of) = (f.unset.len(), plain(&self.file.name));
                    return wrong(format!(
                        "All strict fields must be initialized before super(): {n} field(s) in {of}"
                    ));
                }
                // For who catches what it throws it is not made.
                self.throws(f, code, true)?;
                f.unmade = false;
                f.unset.clear();
                this
            }
            V::New(at) => {
                let made = self.class_at(two(&code.bytes, at as usize + 1))?;
                if made != class {
                    return wrong("Call to wrong <init> method");
                }
                self.protected(made, class, INIT, descriptor, "Bad access to protected <init> method")?;
                self.throws(f, code, false)?;
                made
            }
            _ => return wrong("Bad operand type when invoking <init>"),
        };
        for v in f.locals.iter_mut().chain(&mut f.stack) {
            if *v == on {
                *v = now;
            }
        }
        Ok(on == V::This)
    }
}

impl Above for (&Jvm, u32) {
    fn is_above(&self, class: &str) -> bool {
        self.above(class).is_some()
    }

    fn is_protected(&self, class: &str, name: &str, descriptor: &str) -> bool {
        let (jvm, this) = *self;
        let Some(c) = self.above(class) else { return false };
        // A method or a field: which it is, the descriptor says.
        let of = |c: u32| {
            let file = jvm.classes[c as usize].file.as_ref()?;
            let all = if descriptor.starts_with('(') { &file.methods } else { &file.fields };
            let is = |m: &&Member| m.name == name && plain(&m.descriptor) == plain(descriptor);
            all.iter().find(is).map(|m| (c, m.flags))
        };
        let mut all = std::iter::successors(Some(c), |c| jvm.classes[*c as usize].above);
        let found = all.find_map(of);
        let far = |c: u32| package(&jvm.classes[c as usize].name) != package(&jvm.classes[this as usize].name);
        found.is_some_and(|(c, flags)| flags & PROTECTED != 0 && far(c))
    }
}

trait Named {
    fn above(&self, class: &str) -> Option<u32>;
}

impl Named for (&Jvm, u32) {
    fn above(&self, class: &str) -> Option<u32> {
        let (jvm, this) = *self;
        let mut all = std::iter::successors(jvm.classes[this as usize].above, |c| jvm.classes[*c as usize].above);
        all.find(|c| plain(&jvm.classes[*c as usize].name) == class)
    }
}

impl Jvm {
    /// OpenJ9 goes over all methods' instructions as it reads a class: whether there is each, and the local variables and the
    /// places that it names. A class with others isn't defined at all.
    pub(crate) fn has_all_that_is_used(&self, file: &ClassFile, name: &str) -> Result<(), Trouble> {
        let is_not_openj9 = match self.flavour {
            Flavour::HotSpot | Flavour::Art => true,
            Flavour::OpenJ9 => false,
        };
        if is_not_openj9 || !self.choices.verifies {
            return Ok(());
        }
        let codes = || file.methods.iter().filter_map(|m| m.code.as_ref().map(|code| (m, code)));
        const NO_CODE: u16 = 0x500;
        let fault = |m: &Member| match &m.code {
            Some(code) => openj9_code::fault(file, code),
            None => (m.flags & NO_CODE == 0).then_some((0, "JVMCFRE074 no Code attribute specified")),
        };
        let mut found = file.methods.iter().find_map(|m| fault(m).map(|(at, says)| (m, at, says)));
        // It doesn't tell where that is.
        if found.is_none()
            && file.version >= WITHOUT_SUBROUTINES
            && codes().any(|(_, code)| has_subroutines(&code.bytes))
        {
            let says = "JVMCFRE120 jsr and jsr_w opcodes are not valid in class files with versions >= 51.0";
            found = Some((&file.methods[0], 0, says));
        }
        let Some((m, at, says)) = found else { return Ok(()) };
        let (class, method) = (plain(name), format!("{}{}", m.name, plain(&m.descriptor)));
        let first = format!("{says}; class={class}, method={method}, pc={at}");
        // Of the instructions themselves it is another error than of what is around them.
        if says.contains("exception handler") || says.contains("no Code") {
            return Err(Trouble::Throw("java/lang/ClassFormatError", Some(first)));
        }
        let says = format!("{first}\nException Details:\n  Location:\n    {class}.{method} @{at}\n");
        Err(Trouble::Throw("java/lang/VerifyError", Some(says)))
    }

    /// Whether a class has to be looked at before it is used: a program's is, the JDK's are taken to be right. So are those
    /// that reflection makes, whose code no check would let pass.
    pub(crate) fn needs_check(&self, c: u32) -> bool {
        self.choices.verifies
            && self.classes[c as usize].file.as_ref().is_some_and(|f| f.program)
            && !self.checked.contains(&c)
            && !self.is_magic(c)
    }

    /// The method that does that: first for the classes above, then, with the class's lock held, for itself.
    pub(crate) fn checker(&mut self, c: u32) -> u32 {
        let k = &self.classes[c as usize];
        let name = format!("verification of {}", k.name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let above: Vec<_> = k.above.iter().chain(&k.interfaces).map(|c| Ins::CheckThat(*c)).collect();
        let mut code = above;
        code.push(Ins::InitEnter(c));
        let from = code.len() as u32;
        code.extend([Ins::Check(c), Ins::InitLeave(c), Ins::Return]);
        let to = from + 1;
        code.extend([Ins::SetLocal(0), Ins::InitLeave(c), Ins::Local(0), Ins::Throw]);
        let m = self.made(&name, 0, 1, code);
        self.methods[m as usize].handlers.push(Handler { from, to, at: to + 2, class: None });
        m
    }

    /// ART verifies no class below one that has failed.
    fn above_is_sound(&mut self, c: u32) -> Result<(), Trouble> {
        let mut next = self.classes[c as usize].above;
        let failed = |a: &u32| self.classes[*a as usize].init == crate::jvm::Init::Failed;
        let Some(above) = next.filter(failed) else {
            while let Some(a) = next {
                if failed(&a)
                    && self.needs_check(c)
                    && self.classes[c as usize].above.is_some_and(|a| self.needs_check(a))
                {
                    return crate::guest::stop("a class two below one that failed to be initialized on Android")?;
                }
                next = self.classes[a as usize].above;
            }
            return Ok(());
        };
        let [own, above] = [c, above].map(|c| self.shown_class(c));
        let says = format!("Rejecting class {own} that attempts to sub-type erroneous class {above}");
        let name = format!("throw that what is above {c} has failed");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Err(Trouble::Do(*m));
        }
        // The same object for all who come later.
        self.failures.insert(c, 0);
        let (wrong, text) = ("java/lang/VerifyError", self.with_place(c, &says));
        let (new, text) = (self.refer(Ref::New(wrong.into())), self.refer(Ref::Text(text)));
        let init = self.refer(call(SPECIAL, wrong, "<init>(Ljava/lang/String;)V"));
        let mut code = Makes::new(&[Ins::InitFailure(c), Ins::SetLocal(0), Ins::Local(0), Ins::If(If::Ne, label(0))]);
        code.add(&[new, Ins::SetLocal(0), Ins::Local(0), text, init, Ins::Local(0), Ins::InitFails(c)]);
        let code = code.mark(0).add(&[Ins::Local(0), Ins::Throw]).end();
        Err(Trouble::Do(self.made(&name, 0, 1, code)))
    }

    /// Goes on with it. The class that has to be loaded first, or None: it is right.
    pub(crate) fn verifies(&mut self, c: u32) -> Result<Option<String>, Trouble> {
        if self.flavour == Flavour::Art && self.needs_check(c) {
            self.above_is_sound(c)?;
        }
        while self.needs_check(c) {
            if !self.checks.contains_key(&c) {
                let file = self.classes[c as usize].file.clone().expect("it has one");
                let is_old = file.version < FIRST;
                let is_hotspot = match self.flavour {
                    Flavour::HotSpot => true,
                    Flavour::OpenJ9 | Flavour::Art => false,
                };
                if is_old && is_hotspot {
                    if let Some((m, wrong)) = old_fault(&file, &(&*self, c))? {
                        let (class, m) = (plain(&file.name), &file.methods[m]);
                        let (name, descriptor) = (&m.name, plain(&m.descriptor));
                        let says = format!("(class: {class}, method: {name} signature: {descriptor}) {}", wrong.says);
                        let error =
                            if wrong.is_format { "java/lang/ClassFormatError" } else { "java/lang/VerifyError" };
                        return Err(Trouble::Throw(error, Some(says)));
                    }
                }
                let checked = if is_old {
                    // With HotSpot it was looked at just now.
                    let is_openj9 = match self.flavour {
                        Flavour::OpenJ9 => true,
                        Flavour::HotSpot | Flavour::Art => false,
                    };
                    let fault = if is_openj9 { flow_fault(&file, &(&*self, c), true)? } else { None };
                    Checked { asks: vec![], fault }
                } else {
                    check(
                        &file,
                        &(&*self, c),
                        match self.flavour {
                            Flavour::OpenJ9 => true,
                            Flavour::HotSpot | Flavour::Art => false,
                        },
                    )
                };
                self.checks.insert(c, (checked, 0));
            }
            let (all, done) = &self.checks[&c];
            let Some(ask) = all.asks.get(*done).cloned() else {
                match all.fault.clone() {
                    Some(fault) => return self.is_wrong(c, &fault).map(|()| None),
                    None => {
                        self.agrees_with_those_above(c)?;
                        self.is_right(c);
                    }
                }
                continue;
            };
            let to = match self.known(&self.seen(c, &ask.to)) {
                Ok(to) => to,
                Err(missing) => return Ok(Some(missing)),
            };
            let is_array = ask.from.starts_with('[');
            let is = if ask.from.is_empty() {
                true
            } else if self.is_interface(to) && !(ask.protected && ask.from == OBJECT) {
                !is_array || matches!(&*ask.to, "java/lang/Cloneable" | "java/io/Serializable")
            } else if is_array {
                false
            } else {
                match self.known(&self.seen(c, &ask.from)) {
                    Ok(from) => self.is_a(from, to),
                    Err(missing) => return Ok(Some(missing)),
                }
            };
            if !is {
                self.is_wrong(c, &ask.fault)?;
                continue;
            }
            self.checks.get_mut(&c).expect("it is there").1 += 1;
        }
        Ok(None)
    }

    fn is_right(&mut self, c: u32) {
        self.checks.remove(&c);
        self.checked.insert(c);
    }

    fn is_wrong(&mut self, c: u32, fault: &Fault) -> Result<(), Trouble> {
        let file = self.classes[c as usize].file.clone().expect("it has one");
        let mut second = None;
        // HotSpot and OpenJ9 look again at one of this version, without the types that it has.
        if file.version == FIRST && !is_plain_before(&file, fault) {
            let is_format = match self.flavour {
                Flavour::HotSpot | Flavour::Art => old_fault(&file, &(&*self, c))?.map(|(_, wrong)| wrong.is_format),
                Flavour::OpenJ9 => {
                    let found = flow_fault(&file, &(&*self, c), true)?;
                    second = found.clone();
                    found.map(|_| false)
                }
            };
            let Some(is_format) = is_format else {
                self.is_right(c);
                return Ok(());
            };
            if is_format && !fault.says.starts_with("Illegal exception table") {
                // The second look tells the error, the first its words.
                return Err(Trouble::Throw("java/lang/ClassFormatError", Some(fault.says.clone())));
            }
        }
        // HotSpot tells what it found first.
        let fault = second.as_ref().unwrap_or(fault);
        // Whoever uses it next has it looked at again.
        self.checks.remove(&c);
        let (m, class) = (&file.methods[fault.method as usize], plain(&file.name));
        let is_of_file = !fault.says.contains("bad offset") && fault.says.starts_with("StackMapTable");
        if is_of_file || fault.says.starts_with("Illegal exception table") {
            let says =
                format!("{} in method '{}'", fault.says, self.external(c, &format!("{}{}", m.name, m.descriptor)));
            return Err(Trouble::Throw("java/lang/ClassFormatError", Some(says)));
        }
        let at = format!("{class}.{}{} @{}", m.name, plain(&m.descriptor), fault.at);
        let first = match self.flavour {
            Flavour::HotSpot | Flavour::Art => fault.says.clone(),
            Flavour::OpenJ9 => {
                // Of code that ends without a return it tells the last instruction.
                let at = match &m.code {
                    Some(code) if fault.at as usize >= code.bytes.len() => last_instruction(&code.bytes),
                    _ => fault.at as usize,
                };
                let of = format!("method={}{}, pc={at}", m.name, plain(&m.descriptor));
                format!("{}; class={class}, {of}", openj9_says(&fault.says))
            }
        };
        let says = format!("{first}\nException Details:\n  Location:\n    {at}\n");
        Err(Trouble::Throw("java/lang/VerifyError", Some(says)))
    }
}

/// What HotSpot's older verifier has against one of the methods, and the number of that.
fn old_fault(file: &ClassFile, above: &dyn Above) -> Result<Option<(usize, old_code::Wrong)>, Stop> {
    for (i, m) in file.methods.iter().enumerate() {
        if let Some(wrong) = m.code.as_ref().and_then(|code| old_code::fault(file, code)) {
            return Ok(Some((i, wrong)));
        }
        if let Some(fault) = flow::fault(file, above, false, i)? {
            return Ok(Some((i, old_code::Wrong { says: fault.says, is_format: false })));
        }
    }
    Ok(None)
}

fn flow_fault(file: &ClassFile, above: &dyn Above, is_openj9: bool) -> Result<Option<Fault>, Stop> {
    for i in 0..file.methods.len() {
        if let Some(fault) = flow::fault(file, above, is_openj9, i)? {
            return Ok(Some(fault));
        }
    }
    Ok(None)
}

/// Whether an instruction with a fault is reached in one way only, from the method's begin. Then its types don't hang on what the
/// class file says of them, and nobody finds it right. That types are missing where paths meet is no fault.
fn is_plain_before(file: &ClassFile, fault: &Fault) -> bool {
    let Some(code) = &file.methods[fault.method as usize].code else { return false };
    // It may be one for subroutines, which were taken then.
    if fault.says.starts_with("Expecting a stack") || fault.says.starts_with("Bad instruction") {
        return false;
    }
    let b = &code.bytes;
    let mut at = 0;
    while at < b.len().min(fault.at as usize) {
        // Jumps, returns, `athrow` and `ret`.
        let ends = matches!(b[at], 0x99..=0xb1 | 0xbf | 0xc6..=0xc9);
        match length(b, at) {
            Some(n) if !ends => at += n,
            _ => return false,
        }
    }
    code.frames.is_none() && code.handlers.is_empty()
}

/// Whether it has an instruction for subroutines: `jsr`, `jsr_w` or `ret`.
fn has_subroutines(b: &[u8]) -> bool {
    let mut at = 0;
    while let Some(n) = b.get(at).and_then(|_| length(b, at)) {
        if matches!(b[at], 0xa8 | 0xa9 | 0xc9) || b[at] == 0xc4 && b[at + 1] == 0xa9 {
            return true;
        }
        at += n;
    }
    false
}

fn last_instruction(b: &[u8]) -> usize {
    let mut at = 0;
    while let Some(n) = length(b, at).filter(|n| at + n < b.len()) {
        at += n;
    }
    at
}

/// How many places of the stack an instruction takes, where OpenJ9 knows that from the instruction alone and it is more than
/// one: it looks whether so many are there before it looks what they are.
fn takes_at_once(op: u8) -> usize {
    match op {
        // Their kinds go round: int, long, float, double.
        0x60..=0x73 => 2 + 2 * (op as usize & 1),
        0x74..=0x77 => 1 + (op as usize & 1),
        0x78..=0x7d => 2 + (op as usize & 1),
        0x7e..=0x83 => 2 + 2 * (op as usize & 1),
        0x50 | 0x52 | 0x94 | 0x97 | 0x98 => 4,
        0x4f | 0x51 | 0x53..=0x56 => 3,
        0x2e..=0x35 | 0x37 | 0x39 | 0x3f..=0x42 | 0x47..=0x4a | 0x58 | 0x88..=0x8a | 0x8e..=0x90 => 2,
        0x95 | 0x96 | 0x9f..=0xa6 => 2,
        _ => 0,
    }
}

/// OpenJ9's number and words for what is wrong. It has one for most of what doesn't fit.
fn openj9_says(says: &str) -> &'static str {
    let is = |begins: &[&str]| begins.iter().any(|b| says.starts_with(b));
    match says {
        _ if is(&[NOT_THROWN]) => "JVMVRFY021 thrown object not throwable",
        _ if is(&[UNDERFLOW]) => "JVMVRFY036 stack underflow",
        _ if is(&[UNSORTED]) => "JVMCFRE072 entries not sorted in lookupswitch bytecode",
        _ if is(&["Operand stack overflow"]) => "JVMVRFY018 max stack exceeded",
        _ if is(&["Constructor must call"]) => "JVMVRFY017 <init> does not call this <init> or super <init>",
        _ if is(&["Bad instruction"]) => "JVMVRFY039 unknown bytecode",
        _ if is(&["Recursive call to jsr"]) => "JVMVRFY010 multiple jsrs use single return",
        _ if is(&["Illegal new instruction"]) => "JVMVRFY042 new bytecode cannot create arrays",
        _ if is(&["Illegal dimension"]) => "JVMVRFY028 bad dimension",
        _ if is(&["Bad invokespecial"]) => "JVMVRFY038 invokespecial on invalid target",
        _ if is(&["Call to wrong <init>", "Bad <init> method call"]) => "JVMVRFY041 invokespecial of wrong initializer",
        _ => "JVMVRFY012 stack shape inconsistent",
    }
}

pub(crate) fn two(b: &[u8], at: usize) -> u16 {
    (b[at] as u16) << 8 | b[at + 1] as u16
}

/// Follows the code of a class and looks at its types, whatever comes of it.
#[cfg(test)]
pub(crate) fn is_followed(file: &ClassFile, flavour: Flavour) {
    let _ = match flavour {
        Flavour::HotSpot | Flavour::Art => old_fault(file, &tests::Nothing).map(|f| f.is_some()),
        Flavour::OpenJ9 => flow_fault(file, &tests::Nothing, true).map(|f| f.is_some()),
    };
    check(
        file,
        &tests::Nothing,
        match flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        },
    );
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jvm::image::Image;

    pub(super) struct Nothing;

    impl Above for Nothing {
        fn is_above(&self, _: &str) -> bool {
            false
        }

        fn is_protected(&self, _: &str, _: &str, _: &str) -> bool {
            false
        }
    }

    /// What a compiler made is right.
    #[test]
    fn nothing_is_wrong_with_the_jdks_own_classes() {
        let image = Image::of_this_computer().unwrap();
        let (mut classes, mut asks) = (0, 0);
        for path in image.below("") {
            if !path.ends_with(".class") {
                continue;
            }
            let file = ClassFile::read(image.file(path).unwrap()).unwrap();
            let checked = check(&file, &Nothing, false);
            assert_eq!(checked.fault, None, "{path}");
            (classes, asks) = (classes + 1, asks + checked.asks.len());
        }
        assert!(classes > 3000 && asks > classes, "{classes} {asks}");
    }

    /// The types of code are found by following it, too, as is done for files that don't tell them.
    #[test]
    fn following_the_jdks_own_code_finds_nothing_wrong() {
        let image = Image::of_this_computer().unwrap();
        for path in image.below("java/").filter(|p| p.ends_with(".class")) {
            let file = ClassFile::read(image.file(path).unwrap()).unwrap();
            for is_openj9 in [false, true] {
                assert_eq!(flow_fault(&file, &Nothing, is_openj9).unwrap(), None, "{path}");
            }
        }
    }
}
