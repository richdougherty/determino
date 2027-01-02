//! Plain accesses by `Unsafe` in C2. What it knows of the object and the offset decides which places the access is of:
//!
//! - no object: outside the heap, which has a state of its own. A lock, its exit and the making of an object change that
//!   state, too, as they work on memory that is of no class.
//! - an array: its elements, however many bytes the access has.
//! - a field of this type, at an offset that is a constant: the field's own access.
//! - anything else: nothing passes it, as with an opaque one.
//!
//! An object that may be null, with an offset that isn't small, may be no object at all. Then C2 goes by what it has seen,
//! which is a choice: both, never null, or always null. With one of the last two the code is left if it comes otherwise.
//!
//! A load from an array or from outside the heap isn't made ahead of a branch that the program has before it, nor ahead of
//! its loop, as nothing says that its place is there. One from an array that is a constant may be.
//!
//! Simple: a store to an array or outside the heap stays in its loop, though C2 may move it out. The class of an object is
//! known from what declares it and from casts, not from `instanceof`.

use crate::compiler::anywhere::{array_of, NATIVE};
use crate::compiler::flow::{Tree, B};
use crate::compiler::graph::{End, Graph, Op, Place, Slice, N};
use crate::jvm::link::FINAL;
use crate::jvm::{Check, Do, Element, If, Ins, Jvm, Ty};
use crate::memory::Order;
use std::collections::BTreeMap;

/// An offset below this can't be an address: nothing is mapped there.
const SMALL: std::ops::Range<i64> = 0..4096;

/// What is known of the object that such an access is given.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub(crate) struct Base {
    pub class: Option<u32>,
    pub not_null: bool,
    pub is_null: bool,
    /// The block from which on this holds, by what was asked of it there.
    pub since: B,
}

/// What such an access becomes.
pub(super) enum Becomes {
    /// An instruction, with this value if it is a load, and the code goes on in this block.
    Done(B, Option<N>),
    /// An instruction that nothing passes.
    Ordered(B),
    Call,
}

enum Where {
    Outside,
    Elements(Slice),
    Field(Slice, u32),
    Static(Slice, u64),
    Any,
    Unknown,
}

impl Graph<'_> {
    /// Of each object that a plain access by `Unsafe` is given, what is known of it there.
    pub(super) fn known_bases(&self, jvm: &Jvm, tree: &Tree) -> BTreeMap<usize, Base> {
        let is_there = |b: B| b == 0 || !self.blocks[b].before.is_empty();
        let all = self.bases.iter().enumerate().filter(|(_, (_, b))| is_there(*b));
        let of = |(i, (n, b)): (usize, &(N, B))| (i, self.known_base(jvm, tree, *n, *b));
        all.map(of).filter(|(_, k)| *k != Base::default()).collect()
    }

    fn known_base(&self, jvm: &Jvm, tree: &Tree, n: N, b: B) -> Base {
        if let Some(v) = self.number(n) {
            return Base { class: jvm.object(v).ok().map(|o| o.class), not_null: v != 0, is_null: v == 0, since: 0 };
        }
        // The branches on it above, by the block that each leads to.
        let mut above = vec![];
        for from in &tree.order {
            if let End::Branch(ins, of, yes, no) = &self.blocks[*from].end {
                // Where it is something, and where nothing.
                let ways = match ins {
                    Ins::Unless(Check::Is(_), _) => vec![(*no, true)],
                    Ins::Unless(Check::NotNull, _) | Ins::If(If::Eq, _) => vec![(*no, true), (*yes, false)],
                    Ins::If(If::Ne, _) => vec![(*yes, true), (*no, false)],
                    _ => continue,
                };
                let leads = |to: &B| self.blocks[*to].before.len() == 1 && tree.is_above(*to, b);
                let Some((to, is_some)) = ways.into_iter().find(|w| leads(&w.0)) else { continue };
                if **of == [n] && is_some {
                    above.push((*ins, to));
                } else if **of == [n] {
                    return Base { is_null: true, ..Base::default() };
                }
            }
        }
        let cast = above.iter().rev().find_map(|(i, to)| match i {
            Ins::Unless(Check::Is(c), _) => Some((*c, *to)),
            _ => None,
        });
        let asked = above.iter().find(|(i, _)| !matches!(i, Ins::Unless(Check::Is(_), _))).map(|(_, to)| *to);
        let nature = self.is_never_null(jvm, n);
        let since = cast.map_or(0, |c| c.1);
        Base {
            class: cast.map(|c| c.0).or_else(|| self.declared_or_made(jvm, n)),
            not_null: asked.is_some() || nature,
            is_null: false,
            since: if nature { since } else { asked.map_or(since, |to| tree.later(since, to)) },
        }
    }

    /// What is declared for a value, also where a static field, a method or an array's making gives it.
    pub(super) fn declared_or_made(&self, jvm: &Jvm, n: N) -> Option<u32> {
        let node = &self.nodes[n];
        match (&node.op, &self.blocks[node.block].end) {
            (Op::Load(_, Slice { place: Place::Static(at), .. }), _) => {
                let mut all = jvm.classes.iter().enumerate().filter(|(_, c)| c.statics_at != 0);
                all.find_map(|(k, c)| {
                    let f = c.statics.iter().find(|f| c.statics_at + f.at as u64 == *at)?;
                    self.class_named(jvm, k as u32, &f.descriptor)
                })
            }
            // One or none, or several of one kind.
            (Op::Phi(None), _) => {
                let some =
                    node.of.iter().filter(|o| self.number(**o) != Some(0) && !matches!(self.nodes[**o].op, Op::Phi(_)));
                let mut all = some.map(|o| self.declared_or_made(jvm, *o));
                let first = all.next()??;
                (all.all(|c| c == Some(first)) && node.of.iter().all(|o| !matches!(self.nodes[*o].op, Op::Phi(_))))
                    .then_some(first)
            }
            (Op::Result, End::Call(Ins::NewArray(c), ..)) => Some(*c),
            (
                Op::Result,
                End::Call(
                    Ins::Call(m)
                    | Ins::CallDirect(m)
                    | Ins::CallDirectIn(m, _)
                    | Ins::CallVirtual(_, m)
                    | Ins::CallInterface(_, m, _),
                    ..,
                ),
            ) => {
                let m = &jvm.methods[*m as usize];
                self.class_named(jvm, m.class, m.name.rsplit_once(')')?.1)
            }
            _ => self.declared(jvm, n),
        }
    }

    /// A long as a value and what is added to it. Without a value it is a constant.
    fn and_more(&self, n: N) -> (Option<N>, i64) {
        let (mut n, mut more) = (n, 0i64);
        loop {
            if let Some(v) = self.number(n) {
                return (None, more.wrapping_add(v));
            }
            let (a, b) = match (&self.nodes[n].op, &self.nodes[n].of[..]) {
                (Op::Pure(Ins::Do(Ty::Long, Do::Add)), [a, _, b, _]) => (*a, *b),
                _ => return (Some(n), more),
            };
            (n, more) = match (self.and_more(a), self.and_more(b)) {
                ((None, v), _) => (b, more.wrapping_add(v)),
                (_, (None, v)) => (a, more.wrapping_add(v)),
                _ => return (Some(n), more),
            };
        }
    }

    /// Whether two accesses by an object and an offset have no byte in common, by constants added to one offset.
    pub(super) fn are_clear(&self, (one, a): (&[N], Element), (other, b): (&[N], Element)) -> bool {
        let same = |a: N, b: N| a == b || self.number(a).is_some() && self.number(a) == self.number(b);
        let (x, y) = (self.and_more(one[1]), self.and_more(other[1]));
        let far = y.1.wrapping_sub(x.1);
        same(one[0], other[0]) && x.0 == y.0 && (far >= a.size() as i64 || far <= -(b.size() as i64))
    }

    /// Whether a value is the same wherever in the method it is asked for.
    fn is_the_methods(&self, n: N) -> bool {
        match self.nodes[n].op {
            Op::Const(_) | Op::Param(_) => true,
            Op::Pure(_) => self.nodes[n].guards.is_empty() && self.nodes[n].of.iter().all(|n| self.is_the_methods(*n)),
            _ => false,
        }
    }

    fn where_is(&self, jvm: &Jvm, base: N, offset: N, known: Base, e: Element) -> Option<Where> {
        let is_reference = e == Element::Reference;
        let at = Some(self.and_more(offset)).filter(|o| o.0.is_none()).map(|o| o.1);
        if self.number(base) == Some(0) || known.is_null {
            return (!is_reference && at != Some(0)).then_some(Where::Outside);
        }
        let on_heap = known.not_null || is_reference || at.is_some_and(|a| SMALL.contains(&a));
        // The fields of a class are at its mirror's.
        if let (Some(mirror), Some(at)) = (self.number(base), at) {
            let to = mirror.wrapping_add(at) as u64;
            let all = jvm.classes.iter().filter(|c| c.statics_at != 0);
            let found = all.flat_map(|c| c.statics.iter().map(move |f| (c, f)));
            if let Some((_, f)) = found.into_iter().find(|(c, f)| c.statics_at + f.at as u64 == to) {
                let of = Element::of(&f.descriptor);
                let slice = Slice { place: Place::Static(to), fixed: f.flags & FINAL != 0, own: 0 };
                return ((of == Element::Reference) == is_reference).then_some(if of == e {
                    Where::Static(slice, to)
                } else {
                    Where::Any
                });
            }
        }
        let class = known.class.map(|c| (c, array_of(&jvm.classes[c as usize].name)));
        if let Some((_, Some(op))) = class {
            // Not of its length, nor what it is.
            if (op == 0x32) != is_reference || at.is_some_and(|a| a < jvm.offset_of_first(e) as i64) {
                return None;
            }
            return Some(if on_heap {
                Where::Elements(Slice { place: Place::Array(op), fixed: false, own: 0 })
            } else {
                Where::Unknown
            });
        }
        if let (Some((class, _)), Some(at)) = (class, at.filter(|a| SMALL.contains(a))) {
            let above = |c: &u32| jvm.classes[*c as usize].above;
            let has = |c: &u32| jvm.classes[*c as usize].fields.iter().any(|f| f.at as i64 == at);
            if let Some(k) = std::iter::successors(Some(class), above).take_while(has).last() {
                let f = jvm.classes[k as usize].fields.iter().find(|f| f.at as i64 == at).expect("just seen");
                let of = Element::of(&f.descriptor);
                let slice = Slice { place: Place::Field(k, f.at), fixed: f.flags & FINAL != 0, own: 0 };
                return ((of == Element::Reference) == is_reference).then_some(if of == e {
                    Where::Field(slice, f.at)
                } else {
                    Where::Any
                });
            }
        }
        Some(if on_heap { Where::Any } else { Where::Unknown })
    }

    /// A plain access by `Unsafe`. `seen` chooses what C2 has seen of an object that may be null: of so many.
    /// `values`: with both slots of a wide one. `depth`: with all that the call takes.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn plain_in_c2(
        &mut self,
        jvm: &Jvm,
        mut b: B,
        (e, puts): (Element, bool),
        [base, offset]: [N; 2],
        values: &[N],
        at: (usize, u32),
        depth: usize,
        seen: impl FnOnce(&mut Self, usize) -> usize,
    ) -> Becomes {
        let known = self.classes.get(&self.bases.len()).copied().unwrap_or_default();
        self.bases.push((base, b));
        let Some(mut to) = self.where_is(jvm, base, offset, known, e) else { return Becomes::Call };
        let mut base = if known.is_null { self.constant(0) } else { base };
        if let Where::Unknown = to {
            let sure = Base { not_null: true, ..known };
            to = self.where_is(jvm, base, offset, sure, e).unwrap_or(Where::Any);
            // To know that there is an object says something only if it is known which.
            let is_known = !matches!(to, Where::Any);
            match (seen(self, 2 + is_known as usize), is_known) {
                (0, _) => return Becomes::Ordered(b),
                (1, true) => b = self.check(b, Check::NotNull, vec![base], at, depth),
                _ => {
                    b = self.is_null(b, base, at, depth);
                    base = self.constant(0);
                    to = Where::Outside;
                }
            }
        }
        // A load has to be where the program has it, unless its place is sure to be there.
        let is_free = self.number(base).is_some_and(|v| v != 0) && self.is_the_methods(offset);
        let (slice, ins, of, guards) = match to {
            Where::Any | Where::Unknown => return Becomes::Ordered(b),
            Where::Outside => (NATIVE, None, vec![base, offset], vec![b]),
            Where::Elements(s) => (s, None, vec![base, offset], if is_free { vec![] } else { vec![b] }),
            Where::Static(s, to) => {
                if let Some(v) = self.constant_static(jvm, s, e).filter(|_| !puts) {
                    return Becomes::Done(b, Some(self.constant(v)));
                }
                let ins = if puts { Ins::PutStatic(to, Order::Plain, e) } else { Ins::GetStatic(to, Order::Plain, e) };
                (s, Some(ins), vec![], vec![])
            }
            Where::Field(s, f) => {
                let ins = if puts { Ins::PutField(f, Order::Plain, e) } else { Ins::GetField(f, Order::Plain, e) };
                // Simple: C2 asks nothing of one that may be null, at an offset that is a field's.
                let guards = vec![if known.not_null { known.since } else { b }];
                (Slice { own: self.is_own(base), ..s }, Some(ins), vec![base], guards)
            }
        };
        if puts {
            let mut of = of;
            // By an address a value has one slot, whatever it is.
            of.extend(&values[..if ins.is_some() { values.len() } else { 1 }]);
            self.store_of(b, ins.unwrap_or(Ins::PutAt(e, Order::Plain)), slice, of, at);
            return Becomes::Done(b, None);
        }
        Becomes::Done(b, Some(self.load_of(b, ins.unwrap_or(Ins::GetAt(e, Order::Plain)), slice, of, guards, at)))
    }

    /// Whether this has something to do with the memory outside the heap, for C2: a lock's exit, and what makes objects.
    pub(super) fn changes_native(&self, s: Slice, ins: Ins) -> bool {
        !self.by_statements
            && s == NATIVE
            && matches!(ins, Ins::Leave | Ins::New(_) | Ins::NewArray(_) | Ins::Lambda(..))
    }
}
