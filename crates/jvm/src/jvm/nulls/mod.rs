//! What a `NullPointerException` that the JVM itself throws says: what couldn't be done, and what was null.
//!
//! HotSpot finds that out when it is asked for the message, from the method's bytecode alone: which instruction put each
//! value on the operand stack, followed from the method's start to the one that failed. This is from reading its
//! `bytecodeUtils.cpp` (21 and 25 do the same) and from what guest `Nulls` prints on real ones. How it goes through the
//! code shows in the words, so that is the same here:
//!
//! - From the first byte to the last, again and again as long as that reaches something new, but no further than to where
//!   the failing instruction is first reached. What a loop does after that instruction isn't seen.
//! - Where two ways meet, a value that isn't from the same instruction on both is from none, and then only the first half
//!   of the message is there.
//! - A parameter is called so until the method stores to its local, on any way seen.

use crate::jvm::classfile::{ClassFile, Code};
use crate::jvm::link::{slots, types, NATIVE, STATIC};
use crate::jvm::loaders::shown;
use crate::jvm::native::invoke::type_shown;
use crate::jvm::{Flavour, Jvm};

mod art;
mod openj9;

/// How far it goes back from what was null: `a.b.c.d.e`.
const DEEPEST: u32 = 5;

/// It gives up on a method beyond this many values, of all its stacks together.
const MOST: usize = 1_000_000;

/// The operand stack before an instruction.
#[derive(Clone, Default)]
struct Stack {
    /// For each slot the instruction that its value is from, if that is one. A long or a double has two.
    from: Vec<Option<usize>>,
    /// The locals that were stored to, of the first 64. The others count as stored to.
    stored: u64,
}

impl Stack {
    fn meets(&mut self, other: &Stack) {
        #[cfg(test)]
        assert_eq!(self.from.len(), other.from.len());
        for (a, b) in self.from.iter_mut().zip(&other.from) {
            *a = a.filter(|_| a == b);
        }
        self.stored |= other.stored;
    }

    fn pop(&mut self, n: u32) {
        self.from.truncate(self.from.len().saturating_sub(n as usize));
    }

    fn push(&mut self, from: usize, n: u32) {
        self.from.extend((0..n).map(|_| Some(from)));
    }

    /// Takes as many as the highest number here says, and puts them back in this order; 0 was the top.
    fn turn(&mut self, order: &[usize]) {
        let n = self.from.len();
        let Some(new) = order.iter().map(|i| self.from.get(n.wrapping_sub(i + 1)).copied()).collect::<Option<Vec<_>>>()
        else {
            return;
        };
        self.pop(order.iter().max().map_or(0, |i| *i as u32 + 1));
        self.from.extend(new);
    }

    fn is_stored(&self, local: u16) -> bool {
        local > 63 || self.stored >> local & 1 != 0
    }
}

/// A method's bytecode with the names in it.
struct Reader<'a> {
    /// `String` and `Object` stand without their package.
    shortens: bool,
    file: &'a ClassFile,
    code: &'a Code,
    /// Whether it is static, and its descriptor.
    is_static: bool,
    descriptor: &'a str,
    /// For each byte, if an instruction that was reached begins there.
    stacks: Vec<Option<Stack>>,
}

/// How many slots a value of the kinds int, long, float, double and reference takes.
fn of_kind(k: u8) -> u32 {
    1 + matches!(k, 1 | 3) as u32
}

impl<'a> Reader<'a> {
    fn byte(&self, at: usize) -> u8 {
        self.code.bytes.get(at).copied().unwrap_or(0)
    }

    fn two(&self, at: usize) -> u16 {
        u16::from_be_bytes([self.byte(at), self.byte(at + 1)])
    }

    fn four(&self, at: usize) -> i32 {
        (self.two(at) as i32) << 16 | self.two(at + 2) as i32
    }

    /// The field or method that an instruction names: its class, its name, its descriptor.
    fn member(&self, at: usize) -> (&'a str, &'a str, &'a str) {
        self.file.member(self.two(at + 1)).unwrap_or_default()
    }

    /// The local that an instruction loads (from 0x15 on) or stores (from 0x36 on): its kind and its number.
    fn local(&self, at: usize) -> (u8, u16) {
        let (op, wide) = if self.byte(at) == 0xc4 { (self.byte(at + 1), true) } else { (self.byte(at), false) };
        let base = if op < 0x36 { 0x15 } else { 0x36 };
        match op - base {
            k @ 0..=4 if wide => (k, self.two(at + 2)),
            k @ 0..=4 => (k, self.byte(at + 1) as u16),
            k => ((k - 5) / 4, ((k - 5) % 4) as u16),
        }
    }

    /// Goes on from this instruction, if it was reached: the stack after it is that of what comes next, and of where it
    /// jumps to. Answers its length, and whether something was reached for the first time.
    fn step(&mut self, at: usize, values: &mut usize) -> (usize, bool) {
        let was = self.stacks[at].clone();
        let mut s = was.clone().unwrap_or_default();
        let mut to = Vec::new();
        let mut goes_on = true;
        let mut size = 1;
        let jump = |by: i32| (at as i64 + by as i64) as usize;
        let short = jump(self.two(at + 1) as i16 as i32);
        let op = self.byte(at);
        let wide = op == 0xc4;
        match if wide { self.byte(at + 1) } else { op } {
            0x00 | 0xc0 => size = if op == 0 { 1 } else { 3 },
            0x01..=0x08 | 0x0b..=0x0d => s.push(at, 1),
            0x09 | 0x0a | 0x0e | 0x0f => s.push(at, 2),
            0x10 => (size, _) = (2, s.push(at, 1)),
            0x11 | 0xbb => (size, _) = (3, s.push(at, 1)),
            // Any constant counts as one value here.
            0x12 => (size, _) = (2, s.push(at, 1)),
            0x13 => (size, _) = (3, s.push(at, 1)),
            0x14 => (size, _) = (3, s.push(at, 2)),
            op @ 0x15..=0x2d => {
                s.push(at, of_kind(self.local(at).0));
                size = if wide { 4 } else { 1 + (op < 0x1a) as usize };
            }
            op @ 0x2e..=0x35 => {
                s.pop(2);
                s.push(at, of_kind(op - 0x2e));
            }
            op @ 0x36..=0x4e => {
                let (kind, i) = self.local(at);
                s.pop(of_kind(kind));
                s.stored |= if i < 64 { 1 << i } else { 0 };
                size = if wide { 4 } else { 1 + (op < 0x3b) as usize };
            }
            op @ 0x4f..=0x56 => s.pop(2 + of_kind(op - 0x4f)),
            op @ (0x57 | 0x58) => s.pop(op as u32 - 0x56),
            0x59 => s.turn(&[0, 0]),
            0x5a => s.turn(&[0, 1, 0]),
            0x5b => s.turn(&[0, 2, 1, 0]),
            0x5c => s.turn(&[1, 0, 1, 0]),
            0x5d => s.turn(&[1, 0, 2, 1, 0]),
            0x5e => s.turn(&[1, 0, 3, 2, 1, 0]),
            0x5f => s.turn(&[0, 1]),
            op @ 0x60..=0x73 => {
                s.pop(2 * of_kind(op % 4));
                s.push(at, of_kind(op % 4));
            }
            op @ 0x74..=0x77 => {
                s.pop(of_kind(op % 4));
                s.push(at, of_kind(op % 4));
            }
            op @ 0x78..=0x83 => {
                let n = of_kind(op % 2);
                s.pop(n + if op < 0x7e { 1 } else { n });
                s.push(at, n);
            }
            0x84 => size = if wide { 6 } else { 3 },
            op @ 0x85..=0x90 => {
                let (from, to) = ((op - 0x85) / 3, (op - 0x85) % 3);
                s.pop(of_kind(from));
                s.push(at, of_kind(to + (to >= from) as u8));
            }
            0x91..=0x93 | 0xbe => {
                s.pop(1);
                s.push(at, 1);
            }
            op @ 0x94..=0x98 => {
                s.pop(if matches!(op, 0x95 | 0x96) { 2 } else { 4 });
                s.push(at, 1);
            }
            op @ (0x99..=0xa6 | 0xc6 | 0xc7) => {
                s.pop(if matches!(op, 0x9f..=0xa6) { 2 } else { 1 });
                size = 3;
                to.push(short);
            }
            op @ (0xa7 | 0xa8 | 0xc8 | 0xc9) => {
                s.push(at, matches!(op, 0xa8 | 0xc9) as u32);
                size = if op < 0xc8 { 3 } else { 5 };
                to.push(if op < 0xc8 { short } else { jump(self.four(at + 1)) });
                goes_on = false;
            }
            0xa9 => (size, goes_on) = (if wide { 4 } else { 2 }, false),
            // As HotSpot has it, a switch also goes on to what follows it.
            op @ (0xaa | 0xab) => {
                s.pop(1);
                let p = (at + 4) & !3;
                to.push(jump(self.four(p)));
                let (first, each, n) = match op {
                    0xaa => (12, 4, self.four(p + 8) as i64 - self.four(p + 4) as i64 + 1),
                    _ => (12, 8, self.four(p + 4) as i64),
                };
                let n = n.max(0) as usize;
                to.extend((0..n).map(|i| jump(self.four(p + first + each * i))));
                size = p - at + first - 4 * (op == 0xab) as usize + each * n;
            }
            0xac..=0xb1 | 0xbf => goes_on = false,
            op @ 0xb2..=0xb5 => {
                let n = slots(&[self.member(at).2]);
                s.pop((op > 0xb3) as u32 + if op % 2 == 1 { n } else { 0 });
                s.push(at, if op % 2 == 0 { n } else { 0 });
                size = 3;
            }
            op @ 0xb6..=0xba => {
                let index = self.two(at + 1);
                let named = self.file.pair(index).and_then(|p| self.file.pair(p.1)).and_then(|p| self.file.text(p.1));
                let (takes, gives) = types(named.unwrap_or("()V"));
                s.pop(slots(&takes) + !matches!(op, 0xb8 | 0xba) as u32);
                s.push(at, if gives == "V" { 0 } else { slots(&[gives]) });
                size = if op < 0xb9 { 3 } else { 5 };
            }
            op @ (0xbc | 0xbd | 0xc1) => {
                s.pop(1);
                s.push(at, 1);
                size = if op == 0xbc { 2 } else { 3 };
            }
            0xc2 | 0xc3 => s.pop(1),
            0xc5 => {
                s.pop(self.byte(at + 3) as u32);
                s.push(at, 1);
                size = 4;
            }
            _ => {}
        }
        let mut is_new = false;
        if was.is_some() {
            for next in goes_on.then_some(at + size).into_iter().chain(to) {
                let Some(there) = self.stacks.get_mut(next) else { continue };
                match there {
                    // What it met there goes with it to the next place.
                    Some(t) => s.meets(t),
                    None => (is_new, *values) = (true, *values + s.from.len()),
                }
                *there = Some(s.clone());
            }
        }
        (size, is_new)
    }

    /// Finds the stacks as far as they are needed for this instruction.
    fn follow(&mut self, failed: usize) {
        self.stacks = vec![None; self.code.bytes.len() + 1];
        self.stacks[0] = Some(Stack::default());
        for h in &self.code.handlers {
            let at = h[2] as usize;
            self.stacks[at].get_or_insert(Stack { from: vec![Some(at)], stored: 0 });
        }
        let mut values = 0;
        loop {
            let (mut at, mut found, mut left) = (0, false, false);
            while at < self.code.bytes.len() {
                left |= self.stacks[at].is_none();
                let (size, is_new) = self.step(at, &mut values);
                found |= is_new;
                at += size;
                if at == failed && self.stacks[at].is_some() || values > MOST {
                    return;
                }
            }
            if !(found && left) {
                return;
            }
        }
    }

    /// Its name in the source, if the compiler kept that.
    fn named_local(&self, load: usize, local: u16) -> Option<String> {
        let named = self.code.names.iter().find(|[from, n, _, _, slot]| {
            let from = *from as usize;
            *slot == local && (from..from + *n as usize).contains(&load)
        });
        self.file.text(named?[2]).ok().map(String::from)
    }

    fn local_name(&self, load: usize, local: u16, stored: bool) -> String {
        if let Some(name) = self.named_local(load, local) {
            return name;
        }
        if stored {
            return format!("<local{local}>");
        }
        let mut next = !self.is_static as u32;
        if (local as u32) < next {
            return "this".into();
        }
        for (i, t) in (1..).zip(types(self.descriptor).0) {
            next += slots(&[t]);
            if (local as u32) < next {
                return format!("<parameter{i}>");
            }
        }
        format!("<local{local}>")
    }

    fn method(&self, at: usize) -> String {
        let (class, name, descriptor) = self.member(at);
        let takes: Vec<_> = types(descriptor).0.iter().map(|t| self.named(type_shown(t), true)).collect();
        format!("{}.{name}({})", self.named(shown(class).to_string(), false), takes.join(", "))
    }

    /// The instruction that a slot's value is from, counted from the top, before this instruction.
    fn source(&self, at: usize, slot: u32) -> Option<usize> {
        let from = &self.stacks.get(at)?.as_ref()?.from;
        *from.get(from.len().checked_sub(slot as usize + 1)?)?
    }

    /// As Java would write what this slot holds. None: it has no words for that.
    fn value(&self, at: usize, slot: u32, deep: u32) -> Option<String> {
        if deep == 0 {
            return None;
        }
        let source = self.source(at, slot)?;
        let op = if self.byte(source) == 0xc4 { self.byte(source + 1) } else { self.byte(source) };
        Some(match op {
            0x01 => "null".into(),
            0x02..=0x08 => (op as i32 - 3).to_string(),
            0x10 => (self.byte(source + 1) as i8).to_string(),
            0x11 => self.two(source + 1).to_string(),
            // An int or a reference. Whether the local was stored to is asked of where the value is used.
            0x15 | 0x19 | 0x1a..=0x1d | 0x2a..=0x2d => {
                let i = self.local(source).1;
                self.local_name(source, i, self.stacks[at].as_ref().is_some_and(|s| s.is_stored(i)))
            }
            0x2e | 0x32 => {
                let array = self.value(source, 1, deep - 1).unwrap_or("<array>".into());
                // It goes no less deep for the index.
                format!("{array}[{}]", self.value(source, 0, deep).unwrap_or("...".into()))
            }
            0xb2 => {
                let (class, name, _) = self.member(source);
                format!("{}.{name}", self.named(shown(class).to_string(), false))
            }
            0xb4 => {
                let of = self.value(source, 0, deep - 1).map_or(String::new(), |o| o + ".");
                of + self.member(source).1
            }
            0xb6..=0xb9 => self.method(source),
            _ => return None,
        })
    }

    fn named(&self, name: String, begins: bool) -> String {
        if self.shortens {
            short_name(&name, begins)
        } else {
            name
        }
    }

    /// What this instruction couldn't do, and in which slot, from the top, the null must have been. None: it can't fail
    /// so, or it is a constructor's call, where a program has made the exception itself.
    fn failed(&self, at: usize) -> Option<(String, u32)> {
        const ELEMENTS: [&str; 8] = ["int", "long", "float", "double", "object", "byte/boolean", "char", "short"];
        let op = self.byte(at);
        Some(match op {
            0x2e..=0x35 => (format!("Cannot load from {} array", ELEMENTS[op as usize - 0x2e]), 1),
            0x4f..=0x56 => (format!("Cannot store to {} array", ELEMENTS[op as usize - 0x4f]), 1 + of_kind(op - 0x4f)),
            0xb4 => (format!("Cannot read field \"{}\"", self.member(at).1), 0),
            0xb5 => (format!("Cannot assign field \"{}\"", self.member(at).1), slots(&[self.member(at).2])),
            // Only a field that can't hold null throws there.
            0xb3 => (format!("Cannot assign field \"{}\"", self.member(at).1), 0),
            0xb6 | 0xb7 | 0xb9 if self.member(at).1 != "<init>" => {
                (format!("Cannot invoke \"{}\"", self.method(at)), slots(&types(self.member(at).2).0))
            }
            0xbe => ("Cannot read the array length".into(), 0),
            0xbf => ("Cannot throw exception".into(), 0),
            0xc2 => ("Cannot enter synchronized block".into(), 0),
            0xc3 => ("Cannot exit synchronized block".into(), 0),
            _ => return None,
        })
    }
}

/// Without the package, if it is Object or String. Of a method's arguments HotSpot looks only at how the name begins.
fn short_name(name: &str, begins: bool) -> String {
    match name.strip_prefix("java.lang.") {
        Some(n) if n == "Object" || n == "String" => n.into(),
        Some(n) if begins && (n.starts_with("Object") || n.starts_with("String")) => n.into(),
        _ => name.into(),
    }
}

impl Jvm {
    /// The message of a `NullPointerException` that has none of its own, if the JVM threw it.
    pub(crate) fn what_was_null(&self, exception: i64) -> Option<String> {
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        if self.hidden_tops.contains(&exception) && !is_openj9 {
            return None;
        }
        let (m, at) = *self.traces.get(&exception)?.first()?;
        let m = &self.methods[m as usize];
        let file = self.classes[m.class as usize].file.as_ref()?;
        let member = &file.methods[m.member? as usize];
        let code = member.code.as_ref().filter(|c| m.flags & NATIVE == 0 && c.dalvik.is_none())?;
        let at = *m.bytecode.get(at as usize)? as usize;
        let is_static = m.flags & STATIC != 0;
        let mut r = Reader {
            shortens: self.flavour.shortens_names,
            file,
            code,
            is_static,
            descriptor: &member.descriptor,
            stacks: Vec::new(),
        };
        if is_openj9 {
            return openj9::Way::new(&r, member).says(at, self.version.tells_nulls_as_before);
        }
        let (mut says, slot) = r.failed(at)?;
        r.follow(at);
        let Some(source) = r.source(at, slot) else { return Some(says) };
        let value = r.value(at, slot, DEEPEST);
        says += if matches!(r.byte(source), 0xb6..=0xb9) { " because the return value of \"" } else { " because \"" };
        // HotSpot has begun the second half before it finds that it has no words for it, and leaves it so.
        let (class, field, descriptor) = r.member(at);
        let is = match r.byte(at) {
            0x53 if self.version.speaks_of_null_free_arrays => {
                "\" is null or is a null-free array and there's an attempt to store null in it".to_string()
            }
            0xb5 if self.is_never_null(file, class, field, descriptor) => format!(
                "\" is null or \"{field}\" is a null restricted field and there's an attempt to store null in it"
            ),
            0xb3 => "\" cannot be stored into a null restricted field".to_string(),
            _ => "\" is null".to_string(),
        };
        says += &value.map_or(String::new(), |v| v + &is);
        Some(says)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jvm::image::Image;

    /// Each instruction's length, and what it takes and leaves: with one of them wrong, a method wouldn't end where it
    /// does, or two ways would meet with stacks of other sizes, which `meets` looks at.
    #[test]
    fn the_stacks_of_the_jdks_own_methods_fit_wherever_two_ways_meet() {
        let image = Image::of_this_computer().unwrap();
        let (mut methods, mut ops) = (0, std::collections::BTreeSet::new());
        for class in image.below("java/").filter(|c| c.ends_with(".class")) {
            let file = ClassFile::read(image.file(class).unwrap()).unwrap();
            for m in &file.methods {
                let Some(code) = &m.code else { continue };
                let is_static = m.flags & STATIC != 0;
                let (descriptor, stacks) = (&m.descriptor, Vec::new());
                let mut r = Reader { file: &file, code, is_static, descriptor, shortens: true, stacks };
                r.follow(usize::MAX);
                let mut at = 0;
                while at < code.bytes.len() {
                    ops.insert(code.bytes[at]);
                    assert!(r.stacks[at].is_some(), "{class}.{} at {at}", m.name);
                    at += r.step(at, &mut 0).0;
                }
                assert_eq!(at, code.bytes.len(), "{class}.{}", m.name);
                methods += 1;
            }
        }
        assert!(methods > 20_000 && ops.len() > 180, "{methods} methods, {} bytecodes", ops.len());
    }
}
