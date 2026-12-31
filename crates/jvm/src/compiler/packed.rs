//! Which loops OpenJ9's compiler makes of vector instructions, and what it asks ahead of a group of their turns.
//!
//! A vector has 16 bytes. Every statement of the turn becomes one instruction for as many turns as fill it, in the
//! statements' order; then come the next turns. The compiler takes a loop only as a whole.

use crate::compiler::flow::Tree;
use crate::compiler::graph::{Counted, End, Graph, Op, Var};
use crate::jvm::{Check, Do, Element, If, Ins, Ty};
use std::collections::BTreeMap;

const BYTES: usize = 16;

/// A loop whose turns come in groups that vectors make.
#[derive(Clone, Default, PartialEq, Debug)]
pub(super) struct Packed {
    /// The numbers of the instructions that load or store an element.
    pub accesses: Vec<u32>,
    /// The local that has each array, with the least and the most that the turn adds to the counter for an index.
    pub arrays: BTreeMap<u16, (i64, i64)>,
    /// Two locals that must not have the same array.
    pub apart: Vec<(u16, u16)>,
}

#[derive(Clone, Copy, PartialEq)]
enum Is {
    /// The counter and so much more.
    Count(i64),
    /// What a local has had since before the loop.
    Local(u16),
    Const(i64),
    Made,
}

struct Access {
    at: u32,
    array: u16,
    ahead: i64,
    stores: bool,
    of: Element,
}

/// What comes of a loop with this turn, the test left out, if so many of them become one. None: it stays as it is.
/// Simple: the arrays are in locals, and the turn has neither branches nor calls. The real compiler can take in a call first.
pub(super) fn packed(code: &[Ins], turn: &[u32], counter: u16, turns: usize) -> Option<Packed> {
    let sets = |l: u16| {
        let is_it = |i: &u32| match code[*i as usize] {
            Ins::SetLocal(x) => x == l,
            Ins::SetLocalWide(x) => x == l || x + 1 == l,
            _ => false,
        };
        turn.iter().any(is_it)
    };
    let mut stack: Vec<Is> = vec![];
    let mut set: BTreeMap<u16, Is> = BTreeMap::new();
    let mut all: Vec<Access> = vec![];
    let mut size = None;
    // Everything in the turn is as wide as its elements.
    let mut has = |bytes: usize| *size.get_or_insert(bytes) == bytes;
    let mut is_counted = false;
    for &at in turn {
        let ins = code[at as usize];
        if is_counted && !matches!(ins, Ins::Goto(_)) {
            return None;
        }
        match ins {
            Ins::Goto(_) => {}
            Ins::Const(c) => stack.push(Is::Const(c)),
            Ins::ConstWide(_) => stack.extend([Is::Made; 2]),
            Ins::Local(l) if l == counter => stack.push(Is::Count(0)),
            Ins::Local(l) => match set.get(&l) {
                Some(v) => stack.push(*v),
                None if sets(l) => return None,
                None => stack.push(Is::Local(l)),
            },
            Ins::LocalWide(l) => {
                if sets(l) && !set.contains_key(&l) {
                    return None;
                }
                stack.extend([Is::Made; 2]);
            }
            Ins::SetLocal(l) => {
                let v = stack.pop()?;
                if l == counter || matches!(v, Is::Count(_)) {
                    return None;
                }
                set.insert(l, v);
            }
            Ins::SetLocalWide(l) => {
                stack.truncate(stack.len().checked_sub(2)?);
                set.insert(l, Is::Made);
            }
            Ins::Inc(l, 1) if l == counter => is_counted = true,
            Ins::Dup(n, under) => {
                let from = stack.len().checked_sub(n as usize)?;
                let to = from.checked_sub(under as usize)?;
                let top = stack[from..].to_vec();
                stack.splice(to..to, top);
            }
            Ins::Do(ty, what) => {
                let slots = 1 + ty.wide() as usize;
                let of = stack.split_off(stack.len().checked_sub(2 * slots)?);
                let made = match (what, &of[..]) {
                    (Do::Add, [Is::Count(n), Is::Const(c)] | [Is::Const(c), Is::Count(n)]) => Is::Count(n + c),
                    (Do::Sub, [Is::Count(n), Is::Const(c)]) => Is::Count(n - c),
                    _ => {
                        let is_real = matches!(ty, Ty::Float | Ty::Double);
                        let is_known = matches!(what, Do::Add | Do::Sub | Do::Mul)
                            || is_real && what == Do::Div
                            || !is_real && matches!(what, Do::And | Do::Or | Do::Xor);
                        let counts = of.iter().any(|v| matches!(v, Is::Count(_)));
                        if !is_known || counts || !has(4 * slots) {
                            return None;
                        }
                        Is::Made
                    }
                };
                stack.extend(vec![made; slots]);
            }
            Ins::GetElement(e) | Ins::PutElement(e) => {
                let stores = matches!(ins, Ins::PutElement(_));
                if stores {
                    let of = stack.split_off(stack.len().checked_sub(1 + e.wide())?);
                    if of.iter().any(|v| matches!(v, Is::Count(_))) {
                        return None;
                    }
                }
                let (Is::Count(ahead), Is::Local(array)) = (stack.pop()?, stack.pop()?) else { return None };
                if matches!(e, Element::Reference | Element::Any) || !has(e.size() as usize) {
                    return None;
                }
                all.push(Access { at, array, ahead, stores, of: e });
                if !stores {
                    stack.extend(vec![Is::Made; 1 + e.wide()]);
                }
            }
            _ => return None,
        }
    }
    let fills = (turns * size?).is_multiple_of(BYTES);
    if !fills || !is_counted || !stack.is_empty() || !all.iter().any(|a| a.stores) {
        return None;
    }
    let mut of = Packed::default();
    for (i, one) in all.iter().enumerate() {
        of.accesses.push(one.at);
        let (least, most) = of.arrays.entry(one.array).or_insert((one.ahead, one.ahead));
        (*least, *most) = ((*least).min(one.ahead), (*most).max(one.ahead));
        for next in all[i + 1..].iter().filter(|n| one.stores || n.stores) {
            if one.array == next.array {
                // A turn may load what a later one stores, but not the other way round.
                let is_first = !one.stores && one.ahead > next.ahead;
                if one.ahead != next.ahead && !is_first {
                    return None;
                }
            } else if one.of == next.of {
                let pair = (one.array.min(next.array), one.array.max(next.array));
                if !of.apart.contains(&pair) {
                    of.apart.push(pair);
                }
            }
        }
    }
    Some(of)
}

/// How many elements of so many bytes are in one instruction.
pub(super) fn elements(bytes: u64) -> usize {
    BYTES / bytes as usize
}

impl Graph<'_> {
    /// Asks ahead of a group whether its arrays are there, long enough and apart. If not, the turns come one by one.
    pub(super) fn packs(
        &mut self,
        mut b: usize,
        part: usize,
        at: (usize, u32),
        of: &Packed,
        counter: Counted,
        mut fails: impl FnMut(usize),
    ) -> usize {
        let mut ask = |g: &mut Self, b: &mut usize, ins: Ins, of: Vec<usize>| {
            let (no, on) = (g.after(*b), g.after(*b));
            (g.blocks[*b].end, g.blocks[*b].at) = (End::Branch(ins, of, no, on), at);
            fails(no);
            *b = on;
        };
        for (local, (least, most)) in &of.arrays {
            let array = self.read(b, Var::Local(part, *local as u32));
            ask(self, &mut b, Ins::Unless(Check::NotNull, 0), vec![array]);
            for more in [*least, most + counter.by] {
                let i = self.read(b, Var::Local(part, counter.local as u32));
                let more = self.constant(more);
                let i = self.node(Op::Pure(Ins::Do(Ty::Int, Do::Add)), vec![i, more], b, at);
                ask(self, &mut b, Ins::Unless(Check::Index, 0), vec![array, i]);
            }
        }
        for (one, other) in &of.apart {
            let two = [*one, *other].map(|l| self.read(b, Var::Local(part, l as u32)));
            ask(self, &mut b, Ins::IfTwo(If::Eq, 0), two.to_vec());
        }
        b
    }

    /// Whether the way to this block has asked that these two aren't the same array.
    pub(super) fn are_asked_apart(&self, tree: &Tree, b: usize, one: usize, other: usize) -> bool {
        let are_constants = matches!((self.number(one), self.number(other)), (Some(a), Some(b)) if a != b);
        are_constants
            || one != other
                && self.blocks_there().into_iter().any(|d| match &self.blocks[d].end {
                    End::Branch(Ins::IfTwo(If::Eq, _), of, _, on) => {
                        (of[..] == [one, other] || of[..] == [other, one]) && tree.is_above(*on, b)
                    }
                    _ => false,
                })
    }
}
