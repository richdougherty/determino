//! OpenJ9's words for what was null.
//!
//! The first half of the message is as HotSpot has it. The second half comes from another way through the bytecode, and
//! that shows in the words. This is from reading `extendedMessageNPE.cpp` of 0.63.1 and from what guests `Nulls` and
//! `Causes` print on Semeru 17, 21 and 25:
//!
//! - It goes from the first byte on. A place that is jumped to is kept with what is on the operand stack there, and what
//!   was kept first is gone through first. It stops at the instruction that failed, so that what comes later isn't seen.
//! - A name ends at the instruction that a value is from, however long the name gets. What was computed is "...".
//! - Any exception of this kind is asked for its words, also one that the program made itself.
//! - `aload_0` and a `getfield` after it are one instruction of the interpreter, which there are no words for.

use super::Reader;
use crate::jvm::classfile::{Const, Member};
use crate::jvm::link::{slots, types, STATIC};
use crate::jvm::loaders::shown;
use std::collections::{BTreeMap, VecDeque};

/// Where a value on the stack is from, or what is known of a local.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Source {
    /// The instruction there.
    At(usize),
    /// The method's argument of this number, not stored to so far.
    Argument(usize),
    /// A local that was stored to, or `this`.
    Stored,
    /// It isn't the same on all ways.
    Several,
}

use Source::{Argument, At, Several, Stored};

/// The locals and above them the operand stack, in one piece, as OpenJ9 has them: it can take the one for the other.
#[derive(Clone, Default)]
struct State {
    all: Vec<Source>,
    base: usize,
}

impl State {
    fn push(&mut self, from: Source, n: u32) {
        self.all.extend((0..n).map(|_| from));
    }

    /// None: there isn't that much.
    fn pop(&mut self, n: u32) -> Option<()> {
        let left = self.all.len().checked_sub(n as usize).filter(|n| *n >= self.base)?;
        self.all.truncate(left);
        Some(())
    }

    /// Counted from the top.
    fn top(&self, n: u32) -> Option<Source> {
        self.all.len().checked_sub(n as usize + 1).map(|i| self.all[i])
    }

    /// Takes as many as the highest number says, and puts them back in this order, 0 being the top. The last of them are
    /// from this instruction.
    fn turn(&mut self, order: &[u32], at: usize, copies: u32) -> Option<()> {
        let back = order.iter().map(|i| self.top(*i)).collect::<Option<Vec<_>>>()?;
        self.pop(order.iter().max()? + 1)?;
        self.all.extend(back);
        self.push(At(at), copies);
        Some(())
    }
}

/// A place that is jumped to.
type Kept = BTreeMap<usize, State>;

pub(super) struct Way<'a, 'b> {
    pub(super) r: &'b Reader<'a>,
    /// For each instruction so far: where the object is from that it needs, and an index.
    needs: BTreeMap<usize, (Source, Source)>,
    kept: Kept,
    waiting: VecDeque<usize>,
    now: State,
    /// The word is of a method's result.
    is_result: bool,
}

fn wide(d: &str) -> u32 {
    slots(&[d])
}

impl<'a, 'b> Way<'a, 'b> {
    pub(super) fn new(r: &'b Reader<'a>, member: &Member) -> Self {
        let mut now = State::default();
        if member.flags & STATIC == 0 {
            now.push(Stored, 1);
        }
        // Behind an array each argument counts as one.
        let mut arrays = false;
        for (i, t) in (1..).zip(types(&member.descriptor).0) {
            arrays |= t.starts_with('[');
            now.push(Argument(i), if arrays { 1 } else { wide(t) });
        }
        let all = types(&member.descriptor).0;
        let own = (r.code.locals as u32).saturating_sub(slots(&all) + (member.flags & STATIC == 0) as u32);
        now.push(Stored, own);
        now.base = now.all.len();
        Way { r, needs: BTreeMap::new(), kept: Kept::new(), waiting: VecDeque::new(), now, is_result: false }
    }

    /// The whole message, if there is one.
    pub(super) fn says(&mut self, failed: usize, is_17: bool) -> Option<String> {
        let r = self.r;
        let is_begun = |at: &usize| r.byte(*at) == 0x2a && self.jumps().1.contains_key(at);
        // Simple: a `getfield` that is jumped to as well is taken to have been.
        let is_one = r.byte(failed) == 0xb4 && !self.jumps().0.contains(&failed);
        if is_one && failed.checked_sub(1).as_ref().is_some_and(is_begun) {
            return None;
        }
        let first = match r.byte(failed) {
            0xb6..=0xb9 => {
                let (class, name, _) = r.member(failed);
                let makes_it = (class, name) == ("java/lang/NullPointerException", "<init>");
                let reflects = class == "jdk/internal/reflect/DirectConstructorHandleAccessor" && name == "invokeImpl";
                if makes_it || reflects && !is_17 {
                    return None;
                }
                format!("Cannot invoke \"{}\"", r.method(failed))
            }
            _ => r.failed(failed)?.0,
        };
        self.follow(failed)?;
        // What it didn't get to needs what the first instruction gives.
        let (object, _) = self.needs.get(&failed).copied().unwrap_or((At(0), At(0)));
        let stores = matches!(r.byte(failed), 0x4f..=0x56);
        let of_no_index = stores && self.needs.get(&failed).is_some_and(|n| n.1 == Several);
        let is_of_a_handle = matches!(r.byte(failed), 0xb6) && self.is_of_a_handle(failed);
        let cause = if of_no_index || is_of_a_handle { None } else { self.word(object) };
        Some(match cause {
            None => first,
            Some(w) if self.is_result => format!("{first} because the return value of \"{w}\" is null"),
            Some(w) => format!("{first} because \"{w}\" is null"),
        })
    }

    /// Whether this calls what a method handle or a VarHandle stands for, which is an instruction of its own there.
    fn is_of_a_handle(&self, at: usize) -> bool {
        let (class, name, _) = self.r.member(at);
        match class {
            "java/lang/invoke/MethodHandle" => matches!(name, "invoke" | "invokeExact"),
            "java/lang/invoke/VarHandle" => {
                ["get", "set", "compareAnd", "weakCompareAnd"].iter().any(|n| name.starts_with(n))
            }
            _ => false,
        }
    }

    /// Goes to the instruction that failed. None: it gives up.
    fn follow(&mut self, failed: usize) -> Option<()> {
        let code = self.r.code;
        let (jumped_to, ends) = self.jumps();
        let (mut at, mut was_kept, mut found) = (0, false, false);
        while at < code.bytes.len() {
            found |= at == failed;
            let from = at;
            if was_kept || code.handlers.iter().any(|h| h[0] as usize == at && h[0] != h[2]) {
                for h in code.handlers.iter().filter(|h| (h[0] as usize..h[1] as usize).contains(&at)) {
                    let mut s = self.now.clone();
                    s.all.truncate(s.base);
                    s.push(At(at), 1);
                    let own = std::mem::replace(&mut self.now, s);
                    self.keeps(h[2] as usize)?;
                    self.now = own;
                }
            }
            let mut goes_on = true;
            if !was_kept && jumped_to.contains(&at) {
                self.keeps(at)?;
                goes_on = false;
            } else {
                at = ends[&at];
                goes_on &= self.step(from)?;
            }
            was_kept = false;
            if goes_on {
                if found {
                    return Some(());
                }
                continue;
            }
            // Having found it, it leaves off behind the next instruction that another follows, wherever that is.
            was_kept = true;
            if let Some(next) = self.waiting.pop_front() {
                at = next;
                self.now = self.kept[&next].clone();
            }
        }
        found.then_some(())
    }

    /// Where the code is jumped to, and where each instruction ends.
    fn jumps(&self) -> (Vec<usize>, BTreeMap<usize, usize>) {
        let mut to: Vec<_> = self.r.code.handlers.iter().map(|h| h[2] as usize).collect();
        let (mut ends, mut at) = (BTreeMap::new(), 0);
        while at < self.r.code.bytes.len() {
            let (size, there) = self.shape(at);
            to.extend(there);
            ends.insert(at, at + size);
            at += size;
        }
        (to, ends)
    }

    /// How long an instruction is, and where it jumps to.
    fn shape(&self, at: usize) -> (usize, Vec<usize>) {
        let r = self.r;
        let to = |by: i32| (at as i64 + by as i64) as usize;
        let size = match r.byte(at) {
            0x10 | 0x12 | 0x15..=0x19 | 0x36..=0x3a | 0xa9 | 0xbc => 2,
            0x11 | 0x13 | 0x14 | 0x84 | 0xb2..=0xb8 | 0xbb | 0xbd | 0xc0 | 0xc1 => 3,
            0x99..=0xa8 | 0xc6 | 0xc7 => return (3, vec![to(r.two(at + 1) as i16 as i32)]),
            0xc8 | 0xc9 => return (5, vec![to(r.four(at + 1))]),
            0xb9 | 0xba => 5,
            0xc4 => 4 + 2 * (r.byte(at + 1) == 0x84) as usize,
            0xc5 => 4,
            op @ (0xaa | 0xab) => {
                let p = (at + 4) & !3;
                let (first, each, n) = match op {
                    0xaa => (p + 12, 4, r.four(p + 8) as i64 - r.four(p + 4) as i64 + 1),
                    _ => (p + 12, 8, r.four(p + 4) as i64),
                };
                let n = n.max(0) as usize;
                let all = (0..n).map(|i| r.four(first + each * i)).map(to);
                let end = if op == 0xaa { first } else { p + 8 } + each * n;
                return (end - at, std::iter::once(to(r.four(p))).chain(all).collect());
            }
            _ => 1,
        };
        (size, vec![])
    }

    /// What is known here is known where it jumps to; if that has something already, only what is the same in both. The
    /// locals are as they are here then.
    fn keeps(&mut self, to: usize) -> Option<()> {
        let Some(there) = self.kept.get_mut(&to) else {
            self.kept.insert(to, self.now.clone());
            self.waiting.push_back(to);
            return Some(());
        };
        if there.all.len() != self.now.all.len() {
            return None;
        }
        for i in self.now.base..self.now.all.len() {
            if self.now.all[i] != there.all[i] {
                self.now.all[i] = Several;
            }
        }
        *there = self.now.clone();
        Some(())
    }

    fn needs(&mut self, at: usize, object: u32, index: Option<u32>) -> Option<()> {
        let n = (self.now.top(object)?, index.map_or(Some(At(0)), |i| self.now.top(i))?);
        self.needs.insert(at, n);
        Some(())
    }

    /// One instruction. Whether the next one follows it. None: it gives up.
    fn step(&mut self, at: usize) -> Option<bool> {
        let r = self.r;
        let of_kind = super::of_kind;
        let is_wide = r.byte(at) == 0xc4;
        let op = if is_wide { r.byte(at + 1) } else { r.byte(at) };
        let mine = At(at);
        match op {
            // What is stored to by `iinc` counts as it was.
            0x00 | 0x84 | 0xc0 => {}
            0x01..=0x08 | 0x0b..=0x0d | 0x10..=0x13 | 0xbb => self.now.push(mine, 1),
            0x09 | 0x0a | 0x0e | 0x0f | 0x14 => self.now.push(mine, 2),
            0x15..=0x2d => self.now.push(mine, of_kind(r.local(at).0)),
            0x2e..=0x35 => {
                self.needs(at, 1, Some(0))?;
                self.now.pop(2)?;
                self.now.push(mine, of_kind(op - 0x2e));
            }
            0x36..=0x4e => {
                let (kind, i) = r.local(at);
                self.now.pop(of_kind(kind))?;
                for i in i as usize..i as usize + of_kind(kind) as usize {
                    if let Some(l) = self.now.all.get_mut(i) {
                        *l = Stored;
                    }
                }
            }
            0x4f..=0x56 => {
                let n = of_kind(op - 0x4f);
                self.needs(at, n + 1, Some(n))?;
                self.now.pop(n + 2)?;
            }
            0x57 | 0x58 => self.now.pop(op as u32 - 0x56)?,
            0x59..=0x5e => {
                self.needs(at, 0, None)?;
                match op {
                    0x59 => self.now.turn(&[0], at, 1)?,
                    0x5a => self.now.turn(&[0, 1], at, 1)?,
                    0x5b => self.now.turn(&[0, 2, 1], at, 1)?,
                    0x5c => self.now.turn(&[1, 0], at, 2)?,
                    0x5d => self.now.turn(&[1, 0, 2], at, 2)?,
                    _ => self.now.turn(&[1, 0, 3, 2], at, 2)?,
                }
            }
            0x5f => self.now.turn(&[0, 1], at, 0)?,
            0x60..=0x73 => {
                self.now.pop(2 * of_kind(op % 4))?;
                self.now.push(mine, of_kind(op % 4));
            }
            // These leave where the value is from.
            0x74..=0x77 | 0x91..=0x93 => {}
            0x78..=0x7d => self.now.pop(1)?,
            0x7e..=0x83 => {
                self.now.pop(2 * of_kind(op % 2))?;
                self.now.push(mine, of_kind(op % 2));
            }
            0x85..=0x90 => {
                self.needs(at, 0, None)?;
                let (from, to) = ((op - 0x85) / 3, (op - 0x85) % 3);
                self.now.pop(of_kind(from))?;
                self.now.push(mine, of_kind(to + (to >= from) as u8));
            }
            0x94..=0x98 => {
                self.now.pop(if matches!(op, 0x95 | 0x96) { 2 } else { 4 })?;
                self.now.push(mine, 1);
            }
            0x99..=0xa7 | 0xaa | 0xab | 0xc6..=0xc8 => {
                let n = match op {
                    0x9f..=0xa6 => 2,
                    0xa7 | 0xc8 => 0,
                    _ => 1,
                };
                self.now.pop(n)?;
                let mut to = self.shape(at).1;
                if op == 0xaa {
                    // The table from its end.
                    to[1..].reverse();
                }
                for t in to {
                    self.keeps(t)?;
                }
                return Some(!matches!(op, 0xa7 | 0xc8 | 0xaa | 0xab));
            }
            0xac..=0xb1 => return Some(false),
            0xb2..=0xb5 => {
                let n = wide(r.member(at).2);
                match op {
                    0xb2 => self.now.push(mine, n),
                    0xb3 => self.now.pop(n)?,
                    0xb4 => {
                        self.needs(at, 0, None)?;
                        self.now.pop(1)?;
                        self.now.push(mine, n);
                    }
                    _ => {
                        // Of a long or a double it takes the value for the object.
                        self.needs(at, 1, None)?;
                        self.now.pop(1 + n)?;
                    }
                }
            }
            0xb6..=0xba => {
                let named = r.file.pair(r.two(at + 1)).and_then(|p| r.file.pair(p.1)).and_then(|p| r.file.text(p.1));
                let (takes, gives) = types(named.ok()?);
                self.now.pop(slots(&takes))?;
                if !matches!(op, 0xb8 | 0xba) {
                    self.needs(at, 0, None)?;
                    self.now.pop(1)?;
                }
                self.now.push(mine, if gives == "V" { 0 } else { wide(gives) });
            }
            0xbc | 0xbd => {
                self.now.pop(1)?;
                self.now.push(mine, 1);
            }
            0xbe | 0xc1 => {
                self.needs(at, 0, None)?;
                self.now.pop(1)?;
                self.now.push(mine, 1);
            }
            0xbf => {
                self.needs(at, 0, None)?;
                return Some(false);
            }
            0xc2 | 0xc3 => {
                self.needs(at, 0, None)?;
                self.now.pop(1)?;
            }
            0xc5 => {
                self.now.pop(r.byte(at + 3) as u32)?;
                self.now.push(mine, 1);
            }
            _ => return None,
        }
        Some(true)
    }

    /// As Java would write what this instruction gives. None: it has no words for that.
    fn word(&mut self, from: Source) -> Option<String> {
        let At(at) = from else { return None };
        let r = self.r;
        let is_wide = r.byte(at) == 0xc4;
        let op = if is_wide { r.byte(at + 1) } else { r.byte(at) };
        let needs = self.needs.get(&at).copied().unwrap_or((At(0), At(0)));
        Some(match op {
            0x01 => "null".into(),
            0x02..=0x08 => (op as i32 - 3).to_string(),
            0x09..=0x0f => [0, 1, 0, 1, 2, 0, 1][op as usize - 9].to_string(),
            // These have no sign there.
            0x10 => r.byte(at + 1).to_string(),
            0x11 => r.two(at + 1).to_string(),
            0x12 | 0x13 => {
                let i = if op == 0x12 { r.byte(at + 1) as u16 } else { r.two(at + 1) };
                match r.file.get(i).ok()? {
                    Const::Int(i) => (*i as u32).to_string(),
                    Const::Float(bits) => bits.to_string(),
                    _ => return None,
                }
            }
            0x15..=0x2d => {
                let i = r.local(at).1;
                match self.now.all.get(i as usize) {
                    _ if r.named_local(at, i).is_some() => r.named_local(at, i)?,
                    _ if i == 0 && !r.is_static => "this".into(),
                    Some(Argument(n) | At(n)) => format!("<parameter{n}>"),
                    _ => format!("<local{i}>"),
                }
            }
            0x2e..=0x35 => {
                let array = match needs.0 {
                    Several => "<array>".into(),
                    a => self.word(a)?,
                };
                let index = match needs.1 {
                    Several => "...".into(),
                    i => self.word(i)?,
                };
                self.is_result = false;
                format!("{array}[{index}]")
            }
            0x59..=0x5e | 0x85..=0x90 | 0xbe | 0xbf | 0xc2 | 0xc3 => self.word(needs.0)?,
            0x60..=0x84 | 0x94..=0x98 => "...".into(),
            0xb2 => {
                let (class, name, _) = r.member(at);
                format!("{}.{name}", shown(class))
            }
            0xb4 => {
                let of = self.word(needs.0).map_or(String::new(), |o| o + ".");
                self.is_result = false;
                of + r.member(at).1
            }
            0xb6..=0xb9 => {
                if self.is_of_a_handle(at) {
                    return None;
                }
                self.is_result = true;
                r.method(at)
            }
            0xbd => shown(r.file.text(r.two(at + 1)).ok()?).to_string(),
            _ => return None,
        })
    }
}
