//! Plain accesses by `Unsafe`, and by a `VarHandle` where the field is static or volatile, in OpenJ9's compiler.
//!
//! What it knows of the object decides. If its class is known, the access is that of the field at this offset or of the
//! array's elements. If there is no object, the place is outside the heap, and has nothing to do with any field or array.
//! Else it may be any place of the heap: then no store passes a load, nor does the load pass a store, while other plain
//! loads pass it both ways. A store that may be any place holds everything.
//!
//! For such loads the heap has a state of its own ([`HEAP`]), which every store that others can see makes anew beside its
//! own slice's. It is there only where a method has such a load.
//!
//! Simple: a store by `Unsafe` stays in its loop, as does a field's store in a method with a load of any place.

use crate::compiler::directly::Base;
use crate::compiler::flow::B;
use crate::compiler::graph::{End, Graph, Op, Place, Slice, N};
use crate::compiler::rewrite::{element, User};
use crate::guest::Stop;
use crate::jvm::link::{FINAL, VOLATILE};
use crate::jvm::{Element, Ins, Jvm};
use crate::memory::Order;
use std::collections::BTreeMap;

/// All that a load of any place may read.
pub(super) const HEAP: Slice = Slice { place: Place::Heap, fixed: false, own: 0 };
pub(super) const NATIVE: Slice = Slice { place: Place::Native, fixed: false, own: 0 };

/// Where a value of this kind is in arrays, by the bytecode that loads one.
pub(super) fn array_of(descriptor: &str) -> Option<u8> {
    Some(match descriptor.strip_prefix('[')?.as_bytes().first()? {
        b'I' => 0x2e,
        b'J' => 0x2f,
        b'F' => 0x30,
        b'D' => 0x31,
        b'L' | b'[' => 0x32,
        b'B' | b'Z' => 0x33,
        b'C' => 0x34,
        _ => 0x35,
    })
}

/// Whether one instruction loads or writes over just what the other has stored, if both are of one place.
pub(super) fn are_alike(store: Ins, other: Ins) -> bool {
    match (store, other) {
        (Ins::PutAt(a, _), Ins::GetAt(b, _) | Ins::PutAt(b, _)) => a == b,
        (Ins::PutAt(..), _) | (_, Ins::GetAt(..) | Ins::PutAt(..)) => false,
        _ => true,
    }
}

impl Graph<'_> {
    /// Whether a load or a store is one that others can pass.
    pub(super) fn is_plain(&self, n: N) -> bool {
        match self.nodes[n].op {
            Op::Load(Ins::GetAt(..), s) | Op::Store(Ins::PutAt(..), s) => s.place != Place::Any,
            Op::Load(ins, _) | Op::Store(ins, _) => element(ins).is_some_and(|e| e.1 == Order::Plain),
            _ => false,
        }
    }

    /// A load at the head of a loop is made whenever the loop is come to, so it can as well be made ahead of the loop, though
    /// nothing says that its place is there. OpenJ9's compiler makes no difference there between a field and `Unsafe`.
    pub(super) fn loads_can_leave_loops(&mut self) -> Result<(), Stop> {
        let tree = self.tree()?;
        let mut ahead = BTreeMap::new();
        for (first, _) in &tree.loops {
            let mut b = *first;
            while tree.loops.iter().any(|l| l.0 == b)
                && matches!(self.blocks[tree.above(b)].end, End::Goto(to) if to == b)
            {
                b = tree.above(b);
            }
            ahead.insert(*first, b);
        }
        for node in self.nodes.iter_mut().filter(|n| matches!(n.op, Op::Load(..))) {
            node.guards.iter_mut().for_each(|g| *g = *ahead.get(g).unwrap_or(g));
        }
        Ok(())
    }

    /// How many of a store's operands say where it is.
    pub(super) fn places(&self, store: N) -> usize {
        match self.nodes[store].op {
            Op::Store(Ins::PutAt(..), _) => 2,
            Op::Store(ins, _) => self.nodes[store].of.len() - 1 - element(ins).expect("a store").0.wide(),
            _ => unreachable!("a store"),
        }
    }

    /// Whether a store makes the heap's state anew.
    pub(super) fn is_in_the_heap(&self, s: Slice) -> bool {
        s.is_held() && s.place != Place::Any && self.slices.binary_search(&HEAP).is_ok()
    }

    /// The state in this slice before a store, if the store makes one there.
    pub(super) fn before_store(&self, store: N, s: Slice) -> Option<N> {
        match self.nodes[store].op {
            Op::Store(_, of) if of == s => Some(self.nodes[store].states[0]),
            Op::Store(..) if s == HEAP => self.nodes[store].states.get(1).copied(),
            _ => None,
        }
    }

    /// Whether a store writes what a load of this slice reads, that found this state.
    pub(super) fn writes_over(&self, store: N, s: Slice, state: N) -> bool {
        let Op::Store(_, of) = self.nodes[store].op else { return false };
        of == s || self.before_store(store, s) == Some(state)
    }

    /// A store goes: whoever took a state from it takes the one that it took.
    pub(super) fn store_is_gone(&mut self, store: N) {
        let states = std::mem::take(&mut self.nodes[store].states);
        let of = |s: Slice| if s == HEAP { *states.last().expect("a state") } else { states[0] };
        for node in &mut self.nodes {
            match node.op {
                Op::Wide(_) => {
                    let all = node.states.iter_mut().zip(&self.slices).filter(|n| *n.0 == store);
                    all.for_each(|(n, s)| *n = of(*s));
                }
                Op::Phi(Some(s)) => node.of.iter_mut().filter(|n| **n == store).for_each(|n| *n = of(s)),
                Op::Load(_, s) | Op::Store(_, s) => {
                    let all = node.states.iter_mut().zip([s, HEAP]).filter(|n| *n.0 == store);
                    all.for_each(|(n, s)| *n = of(s));
                }
                _ => {}
            }
        }
        for b in &mut self.blocks {
            let all = b.states.iter_mut().zip(&self.slices).filter(|n| *n.0 == store);
            all.for_each(|(n, s)| *n = of(*s));
        }
        self.nodes[store].op = Op::Const(0);
        self.nodes[store].of.clear();
    }

    /// Whether a load of any place stands between two stores of one straight stretch.
    pub(super) fn has_heap_load(&self, users: &BTreeMap<N, Vec<User>>, from: N, to: N) -> bool {
        let Some(mut state) = self.before_store(to, HEAP) else { return false };
        let is_load = |u: &User| matches!(u, User::Node(n) if matches!(self.nodes[*n].op, Op::Load(_, HEAP)));
        loop {
            if users.get(&state).is_some_and(|u| u.iter().any(is_load)) {
                return true;
            }
            if state == from {
                return false;
            }
            let before = match self.nodes[state].op {
                Op::Wide(_) => self.slices.binary_search(&HEAP).ok().map(|i| self.nodes[state].states[i]),
                _ => self.before_store(state, HEAP),
            };
            let Some(before) = before else { return true };
            state = before;
        }
    }

    /// Of each plain access by `Unsafe` whose object's class is known, that class.
    pub(super) fn classes_of_bases(&self, jvm: &Jvm) -> BTreeMap<usize, Base> {
        let class = |n: N| match self.number(n) {
            Some(v) => jvm.object(v).ok().map(|o| o.class),
            None => self.declared(jvm, n),
        };
        let is_known = |c: &u32| !matches!(&*jvm.classes[*c as usize].name, "java/lang/Object" | "java/lang/Class");
        let all = self.bases.iter().enumerate();
        let known = |c| Base { class: Some(c), ..Base::default() };
        all.filter_map(|(i, (n, _))| Some((i, known(class(*n).filter(is_known)?)))).collect()
    }

    /// The field or the array's elements that an access of this kind is of, and the instruction that a field has for it.
    fn place_at(&self, jvm: &Jvm, class: u32, at: Option<i64>, e: Element, puts: bool) -> Option<(Slice, Option<Ins>)> {
        // The pass that looks for the place does so for each store, but for no load of less than four bytes.
        let is_small = matches!(e, Element::Byte | Element::Short | Element::Char | Element::Truth);
        if let Some(op) = array_of(&jvm.classes[class as usize].name) {
            return (puts || !is_small).then_some((Slice { place: Place::Array(op), ..NATIVE }, None));
        }
        if is_small {
            return None;
        }
        let at = at?;
        let above = |c: &u32| jvm.classes[*c as usize].above;
        let has = |c: &u32| jvm.classes[*c as usize].fields.iter().any(|f| f.at as i64 == at);
        let k = std::iter::successors(Some(class), above).take_while(has).last()?;
        let f = jvm.classes[k as usize].fields.iter().find(|f| f.at as i64 == at)?;
        let is_final = f.flags & FINAL != 0;
        if f.flags & VOLATILE != 0 || Element::of(&f.descriptor) != e || puts && is_final {
            return None;
        }
        let ins = if puts { Ins::PutField(f.at, Order::Plain, e) } else { Ins::GetField(f.at, Order::Plain, e) };
        Some((Slice { place: Place::Field(k, f.at), fixed: is_final, own: 0 }, Some(ins)))
    }

    /// A plain access by `Unsafe`. None: a store that may be any place. `values`: with both slots of a wide one.
    pub(super) fn plain_at(
        &mut self,
        jvm: &Jvm,
        b: B,
        (e, puts): (Element, bool),
        [base, offset]: [N; 2],
        values: &[N],
        at: (usize, u32),
    ) -> Option<Option<N>> {
        let none = self.number(base) == Some(0);
        let class = self.classes.get(&self.bases.len()).and_then(|k| k.class);
        self.bases.push((base, b));
        let known = class.and_then(|c| self.place_at(jvm, c, self.number(offset), e, puts));
        let (slice, ins) = match known {
            _ if none => (NATIVE, None),
            Some((s, Some(ins))) => (Slice { own: self.is_own(base), ..s }, Some(ins)),
            Some((s, None)) => (s, None),
            None if puts => return None,
            None => (HEAP, None),
        };
        let mut of = if ins.is_some() { vec![base] } else { vec![base, offset] };
        if puts {
            // By an address a value has one slot, whatever it is.
            of.extend(&values[..if ins.is_some() { values.len() } else { 1 }]);
            self.store_of(b, ins.unwrap_or(Ins::PutAt(e, Order::Plain)), slice, of, at);
            return Some(None);
        }
        Some(Some(self.load_of(b, ins.unwrap_or(Ins::GetAt(e, Order::Plain)), slice, of, vec![b], at)))
    }
}
