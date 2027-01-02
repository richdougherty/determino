//! What C2 leaves out of a method's graph, joins, or takes out of a loop. Each such rewrite that isn't sure to
//! be done is a choice.

use crate::compiler::anywhere::{are_alike, HEAP, NATIVE};
use crate::compiler::flow::{Tree, B};
use crate::compiler::graph::{About, Block, Draw, End, Graph, Node, Op, Place, Slice, N};
use crate::guest::Stop;
use crate::jvm::layout::Width;
use crate::jvm::link::{types, IS_INTERFACE, STATIC};
use crate::jvm::loaders::{loader_in, seen_by};
use crate::jvm::{holds, Check, Do, Element, If, Ins, Jvm, Ty};
use crate::memory::hotspot::Stays;
use crate::memory::Order;
use crate::quirks::Quirk;
use std::collections::{BTreeMap, BTreeSet, HashMap};

/// How many choices a method's graph can take. A very large method takes some thousands.
const MOST_CHOICES: usize = 20_000;

/// Who takes a value or a state.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum User {
    Node(N),
    /// A joined value, at the end of the block that it comes from.
    Joins(N, B),
    /// What the block ends with.
    End(B),
}

/// The class and the element that an access is of.
pub(crate) fn element(ins: Ins) -> Option<(Element, Order)> {
    match ins {
        Ins::GetStatic(_, o, e) | Ins::PutStatic(_, o, e) | Ins::GetField(_, o, e) | Ins::PutField(_, o, e) => {
            Some((e, o))
        }
        Ins::GetElement(e) | Ins::PutElement(e) => Some((e, Order::Plain)),
        // Whatever its order is, nothing is to be done about it.
        Ins::GetAt(e, _) | Ins::PutAt(e, _) => Some((e, Order::Volatile)),
        _ => None,
    }
}

/// What a pass over the loads looks up in the graph, which stays as it is until one goes.
struct Found {
    tree: Tree,
    /// The loads of one place in one state.
    alike: HashMap<(Vec<N>, Vec<N>), Vec<N>>,
    /// None: not looked for yet.
    users: Option<BTreeMap<N, Vec<User>>>,
}

impl Graph<'_> {
    fn place_of(&self, s: Slice) -> usize {
        self.slices.binary_search(&s).expect("all slices are known")
    }

    fn slice_of(&self, n: N) -> Option<Slice> {
        match self.nodes[n].op {
            Op::Load(_, s) | Op::Store(_, s) | Op::Phi(Some(s)) => Some(s),
            _ => None,
        }
    }

    pub fn blocks_there(&self) -> Vec<B> {
        let (mut seen, mut to_do) = (BTreeSet::new(), vec![0]);
        while let Some(b) = to_do.pop() {
            if seen.insert(b) {
                to_do.extend(self.blocks[b].end.next());
            }
        }
        seen.into_iter().collect()
    }

    /// Every use of `a` as this kind of thing is one of `b`.
    pub(super) fn replace(&mut self, by: &BTreeMap<N, N>) {
        let to = |n: &mut N| {
            // One that is replaced may be replaced by one that is, too.
            while let Some(m) = by.get(n) {
                *n = *m;
            }
        };
        for node in &mut self.nodes {
            node.of.iter_mut().chain(&mut node.states).chain(&mut node.behind).for_each(to);
        }
        for b in &mut self.blocks {
            b.states.iter_mut().chain(b.end.values_mut()).for_each(to);
        }
        self.objects.iter_mut().chain(self.bases.iter_mut().map(|b| &mut b.0)).for_each(to);
        let locks = std::mem::take(&mut self.locks);
        for (n, (mut goes, mut held)) in locks {
            goes.iter_mut().chain(&mut held).for_each(to);
            self.locks.insert(n, (goes, held));
        }
    }

    /// What is wide goes: whoever took a state from it takes the one that it took.
    pub(super) fn goes_away(&mut self, w: N) {
        let states = std::mem::take(&mut self.nodes[w].states);
        for n in 0..self.nodes.len() {
            if let Some(s) = self.slice_of(n) {
                let to = states[self.place_of(s)];
                let heap = (self.nodes[n].states.len() > 1).then(|| states[self.place_of(HEAP)]);
                let node = &mut self.nodes[n];
                if let Op::Phi(_) = node.op {
                    node.of.iter_mut().filter(|n| **n == w).for_each(|n| *n = to);
                }
                let all = node.states.iter_mut().zip([Some(to), heap]).filter(|n| *n.0 == w);
                all.for_each(|(n, to)| *n = to.expect("a store's second state is the heap's"));
            }
            if let Op::Wide(_) = self.nodes[n].op {
                self.nodes[n].states.iter_mut().zip(&states).filter(|n| *n.0 == w).for_each(|(n, to)| *n = *to);
            }
        }
        for b in &mut self.blocks {
            b.states.iter_mut().zip(&states).filter(|n| *n.0 == w).for_each(|(n, to)| *n = *to);
        }
        let its_exit = |n: &Node| n.op == Op::Free && n.of[1] == w;
        let exit = self.nodes.iter().position(its_exit);
        for n in [Some(w), exit].into_iter().flatten() {
            self.nodes[n].op = Op::Const(0);
            self.nodes[n].of.clear();
        }
    }

    /// The nodes that something comes of.
    pub fn alive(&self) -> BTreeSet<N> {
        let (mut alive, mut to_do) = (BTreeSet::new(), vec![]);
        let there: BTreeSet<B> = self.blocks_there().into_iter().collect();
        for b in &there {
            to_do.extend(self.end_values(*b));
            to_do.extend(&self.blocks[*b].states);
        }
        for (n, node) in self.nodes.iter().enumerate() {
            if matches!(node.op, Op::Wide(_) | Op::Free | Op::Store(..)) && there.contains(&node.block) {
                to_do.push(n);
            }
        }
        while let Some(n) = to_do.pop() {
            if alive.insert(n) {
                let node = &self.nodes[n];
                to_do.extend(node.of.iter().chain(&node.states).chain(&node.behind));
            }
        }
        alive
    }

    pub fn end_values(&self, b: B) -> Vec<N> {
        self.blocks[b].end.clone().values_mut().into_iter().map(|n| *n).collect()
    }

    pub fn users(&self) -> BTreeMap<N, Vec<User>> {
        let mut users: BTreeMap<N, Vec<User>> = BTreeMap::new();
        for n in self.alive() {
            let node = &self.nodes[n];
            for (i, of) in node.of.iter().enumerate() {
                let user = if let Op::Phi(_) = node.op { User::Joins(n, node.from[i]) } else { User::Node(n) };
                users.entry(*of).or_default().push(user);
            }
            node.states.iter().chain(&node.behind).for_each(|s| users.entry(*s).or_default().push(User::Node(n)));
        }
        for b in self.blocks_there() {
            for n in self.end_values(b).iter().chain(&self.blocks[b].states) {
                users.entry(*n).or_default().push(User::End(b));
            }
        }
        users
    }

    pub fn tree(&self) -> Result<Tree, Stop> {
        let there: BTreeSet<B> = self.blocks_there().into_iter().collect();
        let next = |(b, block): (B, &crate::compiler::graph::Block)| {
            if there.contains(&b) {
                block.end.next()
            } else {
                vec![]
            }
        };
        Tree::of(&self.blocks.iter().enumerate().map(next).collect::<Vec<_>>())
    }

    /// What needs no choice: joined values that are one, equal calculations, checks that were made already, blocks that
    /// nothing comes to.
    pub fn tidy(&mut self, jvm: &Jvm) -> Result<(), Stop> {
        while self.simpler_values() || self.simpler_ways(jvm)? {}
        Ok(())
    }

    fn simpler_values(&mut self) -> bool {
        let there: BTreeSet<B> = self.blocks_there().into_iter().collect();
        for b in &there {
            let before = &mut self.blocks[*b].before;
            before.retain(|p| there.contains(p));
        }
        let mut joins = vec![];
        let mut comes: BTreeMap<B, BTreeSet<B>> = BTreeMap::new();
        for n in 0..self.nodes.len() {
            let block = self.nodes[n].block;
            if !matches!(self.nodes[n].op, Op::Phi(_)) || !there.contains(&block) {
                continue;
            }
            let before = comes.entry(block).or_insert_with(|| self.blocks[block].before.iter().copied().collect());
            let node = &mut self.nodes[n];
            let all = node.of.iter().zip(&node.from).filter(|f| before.contains(f.1)).map(|(n, f)| (*n, *f));
            (node.of, node.from) = all.unzip();
            joins.push(n);
        }
        // One that goes can make another go that takes it, so again until none does: here, as a pass over the whole graph
        // for each takes minutes in a large one.
        let mut by: BTreeMap<N, N> = BTreeMap::new();
        loop {
            let went = by.len();
            for &n in joins.iter().filter(|n| !by.contains_key(n)).collect::<Vec<_>>() {
                let last = |mut o: N| {
                    while let Some(to) = by.get(&o) {
                        o = *to;
                    }
                    o
                };
                let mut others = self.nodes[n].of.iter().map(|o| last(*o)).filter(|o| *o != n);
                if let Some(one) = others.next() {
                    if others.all(|o| o == one) {
                        by.insert(n, one);
                    }
                }
            }
            if by.len() == went {
                break;
            }
        }
        if by.is_empty() {
            // By what they are made of; numbers by themselves.
            let mut seen: HashMap<(Option<i64>, Vec<N>), Vec<N>> = HashMap::new();
            let tree = self.tree().ok();
            for n in self.alive() {
                let node = &self.nodes[n];
                if !matches!(node.op, Op::Pure(_) | Op::Const(_) | Op::Param(_) | Op::Start) {
                    continue;
                }
                let same = seen.entry((self.number(n), node.of.clone())).or_default();
                let one = same.iter().filter(|m| self.nodes[**m].op == node.op).find(|m| {
                    let is_above = |t: &Tree| t.is_above(self.nodes[**m].block, node.block);
                    node.guards.is_empty() || tree.as_ref().is_some_and(is_above)
                });
                match one {
                    Some(m) => {
                        by.insert(n, *m);
                    }
                    None => same.push(n),
                }
            }
        }
        self.replace(&by);
        for n in by.keys() {
            // Nobody takes it any more.
            (self.nodes[*n].op, self.nodes[*n].of) = (Op::Const(0), vec![]);
        }
        !by.is_empty()
    }

    /// Where one block always goes to another that nothing else goes to, they become one. All at once: there are thousands
    /// where much was taken in, and a pass over the whole graph for each takes minutes.
    fn joins_blocks(&mut self) -> bool {
        let mut into: BTreeMap<B, B> = BTreeMap::new();
        for b in self.blocks_there() {
            if into.contains_key(&b) {
                continue;
            }
            while let End::Goto(to) = self.blocks[b].end {
                if to == b || to == 0 || *self.blocks[to].before != [b] || self.apart.contains(&b) {
                    break;
                }
                let last = self.blocks[to].clone();
                for next in last.end.next() {
                    self.blocks[next].before.iter_mut().filter(|p| **p == to).for_each(|p| *p = b);
                }
                (self.blocks[b].end, self.blocks[b].states, self.blocks[b].at) = (last.end, last.states, last.at);
                self.blocks[to].end = End::None;
                self.blocks[to].before.clear();
                into.insert(to, b);
                if self.apart.remove(&to) {
                    self.apart.insert(b);
                }
            }
        }
        for n in &mut self.nodes {
            for b in n.from.iter_mut().chain([&mut n.block]).chain(&mut n.guards) {
                while let Some(to) = into.get(b) {
                    *b = *to;
                }
            }
        }
        for (_, b) in &mut self.bases {
            while let Some(to) = into.get(b) {
                *b = *to;
            }
        }
        !into.is_empty()
    }

    fn simpler_ways(&mut self, jvm: &Jvm) -> Result<bool, Stop> {
        if self.joins_blocks() {
            return Ok(true);
        }
        // What is above what stays so while branches go.
        let tree = self.tree()?;
        let mut simpler = false;
        let mut seen: HashMap<Vec<N>, Vec<(Ins, B, B)>> = HashMap::new();
        for &b in &tree.order {
            let End::Branch(ins, of, yes, no) = self.blocks[b].end.clone() else { continue };
            let ins = match ins {
                Ins::Unless(c, _) => Ins::Unless(c, 0),
                Ins::If(c, _) => Ins::If(c, 0),
                Ins::IfTwo(c, _) => Ins::IfTwo(c, 0),
                i => i,
            };
            if ins == Ins::Unless(Check::Kept, 0) {
                continue;
            }
            let known = match (ins, &*of) {
                // It is so wherever that value is.
                (Ins::Unless(Check::NotNull, _), [n]) if self.is_never_null(jvm, *n) => Some((no, 0)),
                (Ins::Unless(Check::Is(_), _), [n]) if self.nodes[*n].op == Op::Const(0) => Some((no, 0)),
                (Ins::Unless(Check::Is(c), _), [n]) if self.is_declared(jvm, *n, c) => Some((no, 0)),
                (Ins::If(c, _), [a]) => match self.nodes[*a].op {
                    Op::Const(a) if holds(c, a, 0) => Some((yes, yes)),
                    Op::Const(_) => Some((no, no)),
                    _ => None,
                },
                (Ins::IfTwo(c, _), [x, y]) => match (&self.nodes[*x].op, &self.nodes[*y].op) {
                    (Op::Const(x), Op::Const(y)) if holds(c, *x, *y) => Some((yes, yes)),
                    (Op::Const(_), Op::Const(_)) => Some((no, no)),
                    _ => None,
                },
                _ => None,
            };
            let same = seen.entry(of).or_default();
            let known = known.or_else(|| {
                // By where the value is 0, or null, and where it isn't.
                let zero = |ins, yes, no| match ins {
                    Ins::Unless(Check::NotNull, _) | Ins::If(If::Eq, _) => Some((yes, no)),
                    Ins::If(If::Ne, _) => Some((no, yes)),
                    _ => None,
                };
                same.iter().find_map(|&(i, y, n)| {
                    let was = match (zero(ins, yes, no), zero(i, y, n)) {
                        (Some(now), Some(then)) => [(now.0, then.0), (now.1, then.1)],
                        _ if i == ins => [(yes, y), (no, n)],
                        _ => return None,
                    };
                    was.into_iter().find(|w| tree.is_above(w.1, b))
                })
            });
            let Some((to, was)) = known else {
                same.push((ins, yes, no));
                continue;
            };
            self.blocks[b].end = End::Goto(to);
            self.blocks[b].states.clear();
            // One by an address stays in C2 where the program has it, whatever was asked there.
            let stays = |op: &Op| !self.by_statements && matches!(op, Op::Load(Ins::GetAt(..), _));
            for n in self.nodes.iter_mut().filter(|n| !stays(&n.op)) {
                n.guards.iter_mut().filter(|g| **g == to).for_each(|g| *g = was);
            }
            simpler = true;
        }
        Ok(simpler)
    }

    /// Wherever the value is: what has just been made, the method's own object, and a constant.
    pub(super) fn is_never_null(&self, jvm: &Jvm, n: N) -> bool {
        let root = &jvm.methods[self.parts[0].method as usize];
        match (&self.nodes[n].op, &self.blocks[self.nodes[n].block].end) {
            (Op::Own(_), _) | (Op::Result, End::Call(Ins::New(_) | Ins::NewArray(_) | Ins::Lambda(..), ..)) => true,
            (Op::Param(0), _) => root.flags & STATIC == 0 && !self.begins_late,
            (Op::Const(v), _) => *v != 0,
            _ => false,
        }
    }

    /// Whether a value is of this class by what the program says of it: of a parameter, of a field that it was loaded from, or of what
    /// was made. An interface says nothing, as the verifier doesn't ask.
    fn is_declared(&self, jvm: &Jvm, n: N, c: u32) -> bool {
        self.declared(jvm, n).is_some_and(|k| jvm.is_a(k, c))
    }

    /// Whether it can be an object of a value class, by the same. Any interface can be one's, and `Object` is above them.
    pub(super) fn can_be_of_values(&self, jvm: &Jvm, n: N) -> bool {
        match self.number(n) {
            Some(0) => false,
            Some(v) => jvm.object(v).is_ok_and(|o| jvm.is_of_values(o.class)),
            None => self.declared_or_made(jvm, n).is_none_or(|k| {
                k == jvm.class_names["java/lang/Object"] && !matches!(self.nodes[n].op, Op::Own(_))
                    || jvm.is_of_values(k)
            }),
        }
    }

    /// The class or the array that a descriptor in this class says.
    pub(super) fn class_named(&self, jvm: &Jvm, class: u32, descriptor: &str) -> Option<u32> {
        let name = descriptor.strip_prefix('L').map_or(descriptor, |d| d.trim_end_matches(';'));
        let of = *jvm.class_names.get(&*seen_by(loader_in(&jvm.classes[class as usize].name), name))?;
        (jvm.classes[of as usize].flags & IS_INTERFACE == 0).then_some(of)
    }

    pub(super) fn declared(&self, jvm: &Jvm, n: N) -> Option<u32> {
        let of = |class: u32, descriptor: &str| self.class_named(jvm, class, descriptor);
        let node = &self.nodes[n];
        match node.op {
            Op::Own(of) => Some(of),
            Op::Result => match self.blocks[node.block].end {
                End::Call(Ins::New(of) | Ins::Lambda(of, _), ..) => Some(of),
                _ => None,
            },
            Op::Param(i) if !self.begins_late => {
                let m = &jvm.methods[self.parts[0].method as usize];
                let is_static = m.flags & STATIC != 0;
                if i == 0 && !is_static {
                    Some(m.class)
                } else {
                    let mut at = !is_static as u32;
                    let types = types(&m.name[m.name.find('(').unwrap_or(m.name.len())..]).0;
                    let found = types.into_iter().find(|t| {
                        let here = at;
                        at += 1 + matches!(*t, "J" | "D") as u32;
                        here == i
                    });
                    found.filter(|t| t.starts_with(['L', '['])).and_then(|t| of(m.class, t))
                }
            }
            Op::Load(Ins::GetField(..), Slice { place: Place::Field(k, at), .. }) => {
                let f = jvm.classes[k as usize].fields.iter().find(|f| f.at == at);
                f.filter(|f| f.descriptor.starts_with(['L', '['])).and_then(|f| of(k, &f.descriptor))
            }
            _ => None,
        }
    }

    /// Everything that C2 may leave out or move out of a loop, until there is nothing more.
    pub fn rewrite(&mut self, jvm: &Jvm, draw: &mut Draw) -> Result<(), Stop> {
        if self.is_art {
            return self.rewrite_for_android(jvm);
        }
        let mut refused = BTreeSet::new();
        self.tidy(jvm)?;
        if self.by_statements {
            self.loads_can_leave_loops()?;
        }
        // The vectors are C2's.
        while !self.by_statements && self.index_widens(jvm, draw) {
            self.tidy(jvm)?;
        }
        // Each choice makes less to choose, so this only catches a fault of a rule's.
        for _ in 0..MOST_CHOICES {
            let goes = self.volatile_load_goes(jvm, draw, &mut refused)
                || self.load_goes(jvm, draw, &mut refused)?
                || self.store_goes(jvm, draw, &mut refused)
                || self.lock_goes(jvm, draw, &mut refused)
                || self.by_statements && self.regions_join(jvm, draw, &mut refused)
                || self.store_leaves(jvm, draw, &mut refused)?;
            if !goes {
                return Ok(());
            }
            self.tidy(jvm)?;
        }
        let method = &jvm.methods[self.parts[0].method as usize].name;
        crate::guest::stop(format!("the compiler found no end of the choices for {method}"))
    }

    /// Of several turns of a loop that have become one, C2 tests the last index together with the first. If either is wrong, the
    /// interpreter goes on from the first, whose turn it is. So nothing is left between the turns, and their accesses can become
    /// vectors.
    fn index_widens(&mut self, jvm: &Jvm, draw: &mut Draw) -> bool {
        let check = |b: B| match &self.blocks[b].end {
            End::Branch(Ins::Unless(Check::Index, _), of, fails, on) => Some((of.clone(), *fails, *on)),
            _ => None,
        };
        if jvm.width == Width::Bits32 {
            return false;
        }
        let all: Vec<_> = self.blocks_there().into_iter().filter_map(|b| Some((b, check(b)?))).collect();
        for (b, (of, fails, on)) in &all {
            let at = self.blocks[*b].at;
            let other = all.iter().find(|(o, (other, out, _))| {
                o != b
                    && out != fails
                    && self.blocks[*o].at == at
                    && self.are_others_of(of, other)
                    && self.is_only_way(*on, *o)
                    && !all.iter().any(|(_, (there, to, _))| to == fails && there == other)
            });
            let Some((_, (other, ..))) = other.filter(|_| self.whole.contains(fails)) else { continue };
            if !self.vectors.contains(&at)
                && (self.alone.contains(&at) || draw.pick(About::Vector, 2, || self.named_at(jvm, at)) == 0)
            {
                self.alone.insert(at);
                self.whole.remove(fails);
                continue;
            }
            let (b, fails, on, other) = (*b, *fails, *on, other.clone());
            self.vectors.insert(at);
            let next = self.blocks.len();
            let end = End::Branch(Ins::Unless(Check::Index, 0), other, fails, on);
            self.blocks.push(Block { end, before: vec![b], states: vec![], at });
            let End::Branch(_, _, _, to) = &mut self.blocks[b].end else { unreachable!("a check") };
            *to = next;
            self.blocks[fails].before.push(next);
            self.blocks[on].before.iter_mut().filter(|p| **p == b).for_each(|p| *p = next);
            self.nodes
                .iter_mut()
                .filter(|n| n.block == on)
                .flat_map(|n| &mut n.from)
                .filter(|f| **f == b)
                .for_each(|f| *f = next);
            return true;
        }
        false
    }

    /// Whether whoever comes to `from` goes on to this block without a choice but to leave, and nobody comes from elsewhere.
    fn is_only_way(&self, from: B, to: B) -> bool {
        let (mut b, mut seen) = (from, BTreeSet::new());
        while self.blocks[b].before.len() == 1 && b != to && seen.insert(b) {
            b = match self.blocks[b].end {
                End::Goto(to) => to,
                End::Branch(_, _, out, on) if matches!(self.blocks[out].end, End::Leaves(_)) => on,
                _ => return false,
            };
        }
        b == to && self.blocks[to].before.len() == 1
    }

    pub fn named(&self, jvm: &Jvm, n: N) -> String {
        self.named_at(jvm, self.nodes[n].at)
    }

    pub fn named_at(&self, jvm: &Jvm, at: (usize, u32)) -> String {
        let m = &jvm.methods[self.parts[at.0].method as usize];
        format!("{}:{} {}", m.name, at.1, jvm.named(m.code[at.1 as usize]))
    }

    /// A load whose value the thread has already: by a store of its own, or by an equal load.
    /// Each load from an object that stays becomes what the thread itself has stored there last, where that is one store:
    /// only to find out which objects are where, as the code may still load it.
    pub(super) fn takes_what_objects_were_given(&mut self, jvm: &Jvm) -> Result<(), Stop> {
        loop {
            let given = |n: &N| {
                let Op::Load(_, s) = self.nodes[*n].op else { return None };
                let store = &self.nodes[*self.nodes[*n].states.first()?];
                let is_its = s.own != 0 && matches!(store.op, Op::Store(_, of) if of == s);
                is_its.then(|| (*n, *store.of.last().expect("what is stored")))
            };
            let by: BTreeMap<N, N> = self.alive().iter().filter_map(given).collect();
            if by.is_empty() {
                return Ok(());
            }
            self.replace(&by);
            self.tidy(jvm)?;
        }
    }

    fn load_goes(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> Result<bool, Stop> {
        let alive = self.alive();
        let loads: Vec<N> = alive.into_iter().filter(|n| matches!(self.nodes[*n].op, Op::Load(..))).collect();
        // Those of one place in one state. A large method has thousands of loads, so each looks only among these.
        let mut found = Found { tree: self.tree()?, alike: HashMap::new(), users: None };
        for &n in &loads {
            found.alike.entry((self.nodes[n].of.clone(), self.nodes[n].states.clone())).or_default().push(n);
        }
        for &n in &loads {
            let Op::Load(ins, s) = self.nodes[n].op else { unreachable!() };
            let (e, is_plain) = (element(ins).expect("a load").0, self.is_plain(n));
            let state = self.seen_through(self.nodes[n].states[0], s, ins, &self.nodes[n].of);
            let places = self.nodes[n].of.len();
            let own = &self.nodes[state];
            // Which of the two a byte of an array is, a byte or a boolean, the bytecode doesn't say.
            let unclear = matches!(ins, Ins::GetElement(Element::Byte));
            let is_its = matches!(own.op, Op::Store(by, of) if of == s && are_alike(by, ins));
            let is_its = is_its && is_plain && !unclear && own.of[..places] == self.nodes[n].of;
            if is_its && refused.insert((n, state)) {
                let value = own.of[places];
                if draw.pick(About::Load, 2, || format!("{} by its own store", self.named(jvm, n))) == 0 {
                    let value = self.cut(e, value, self.nodes[n].at);
                    self.replace(&BTreeMap::from([(n, value)]));
                    return Ok(true);
                }
            }
            for &m in &found.alike[&(self.nodes[n].of.clone(), self.nodes[n].states.clone())] {
                let (one, other) = (&self.nodes[m], &self.nodes[n]);
                if m == n || one.op != other.op {
                    continue;
                }
                // Outside the heap C2 looks for one with the same branch before it.
                if !self.by_statements && s == NATIVE && one.guards != other.guards {
                    continue;
                }
                let above = found.tree.is_above(one.block, other.block);
                let mutual = above && one.block == other.block;
                // On two ways that don't come by each other it is one all the same, made ahead of both.
                let can = one.guards.iter().all(|g| found.tree.is_above(*g, other.block));
                let apart = !above && !found.tree.is_above(other.block, one.block);
                // One that has been made in a place further up since may be before what it was behind.
                let is_first = above && !mutual || (mutual || apart && can) && m < n;
                if !is_first || self.is_behind(m, n) || !refused.insert((n, m)) {
                    continue;
                }
                let what = || format!("{} by the load at {}", self.named(jvm, n), self.nodes[m].at.1);
                if draw.pick(About::Load, 2, what) == 0 {
                    self.nodes[m].block = found.tree.common(one.block, other.block);
                    self.replace(&BTreeMap::from([(n, m)]));
                    self.nodes[m].behind.retain(|b| *b != m);
                    return Ok(true);
                }
                if above {
                    self.nodes[n].behind.push(m);
                    found.users = None;
                }
            }
            if self.load_comes_apart(jvm, draw, refused, &mut found, n) {
                return Ok(true);
            }
        }
        Ok(false)
    }

    /// OpenJ9 makes one of two loads of a volatile, with nothing between them but plain loads and stores. Java allows that.
    fn volatile_load_goes(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> bool {
        if !self.by_statements {
            return false;
        }
        for (barrier, n) in self.loads.clone() {
            // What is wide before it, and after the one before that.
            let before = self.nodes[n].states[0];
            let states = self.slices.iter().zip(&self.nodes[before].states).filter(|s| s.0.own == 0);
            let last: BTreeSet<N> = states.map(|(s, n)| self.before_plain_stores(*n, *s)).collect();
            let Some(m) = last.first().and_then(|l| self.loads.get(l)).copied().filter(|_| last.len() == 1) else {
                continue;
            };
            let (one, other) = (&self.nodes[m], &self.nodes[n]);
            if one.op != other.op || one.of != other.of || !refused.insert((n, m)) {
                continue;
            }
            let what = || format!("{} by the load at {}", self.named(jvm, n), self.nodes[m].at.1);
            if draw.pick(About::Load, 2, what) == 0 {
                self.loads.remove(&barrier);
                self.goes_away(barrier);
                self.goes_away(before);
                self.replace(&BTreeMap::from([(n, m)]));
                return true;
            }
        }
        false
    }

    fn before_plain_stores(&self, mut state: N, s: Slice) -> N {
        while let Some(before) = self.before_store(state, s).filter(|_| self.is_plain(state)) {
            state = before;
        }
        state
    }

    /// Whether the one load has to come after the other, by what was chosen for them.
    fn is_behind(&self, one: N, other: N) -> bool {
        self.nodes[one].behind.iter().any(|b| *b == other || self.is_behind(*b, other))
    }

    /// The last state before this one that a load of the slice, from this place, may have to do with.
    fn seen_through(&self, mut state: N, s: Slice, ins: Ins, of: &[N]) -> N {
        loop {
            let node = &self.nodes[state];
            state = match node.op {
                // Past a constructor's end and a lock's exit, for a field.
                Op::Wide(Some(Ins::StoreFence(Stays::Final) | Ins::Leave))
                    if !self.by_statements && matches!(s.place, Place::Field(..) | Place::Static(_)) =>
                {
                    node.states[self.place_of(s)]
                }
                // Two elements with other numbers are never one, of whatever arrays.
                Op::Store(by @ Ins::PutElement(_), slice)
                    if slice == s && are_alike(by, ins) && self.are_apart(of, &node.of) =>
                {
                    node.states[0]
                }
                Op::Store(Ins::PutAt(e, _), slice)
                    if slice == s
                        && !self.by_statements
                        && matches!(ins, Ins::GetAt(..))
                        && self.are_clear((of, element(ins).expect("a load").0), (&node.of, e)) =>
                {
                    node.states[0]
                }
                _ => return state,
            };
        }
    }

    /// Whether two accesses are surely of different elements of one array: the numbers are the same but for a constant.
    pub fn are_others(&self, one: N, other: N) -> bool {
        self.are_others_of(&self.nodes[one].of, &self.nodes[other].of)
    }

    fn are_others_of(&self, one: &[N], other: &[N]) -> bool {
        self.how_far(one, other).is_some_and(|n| n != 0)
    }

    /// How many elements the second is behind the first, if they are surely of one array: each an array and a number.
    pub fn how_far(&self, one: &[N], other: &[N]) -> Option<i32> {
        let of = |i: N| {
            let (mut i, mut more) = (i, 0);
            loop {
                match (&self.nodes[i].op, &self.nodes[i].of[..]) {
                    (Op::Pure(Ins::Do(Ty::Int, Do::Add)), [a, b]) => match (self.number(*a), self.number(*b)) {
                        (_, Some(b)) => (i, more) = (*a, more + b),
                        (Some(a), _) => (i, more) = (*b, more + a),
                        _ => return (i, more),
                    },
                    _ => return (i, more),
                }
            }
        };
        let ((a, more), (b, by)) = (of(one[1]), of(other[1]));
        let same = a == b || self.number(a).is_some() && self.number(b).is_some();
        let (more, by) = (more + self.number(a).unwrap_or(0), by + self.number(b).unwrap_or(0));
        (one[0] == other[0] && same).then_some((by as i32).wrapping_sub(more as i32))
    }

    fn are_apart(&self, one: &[N], other: &[N]) -> bool {
        matches!((self.number(one[1]), self.number(other[1])), (Some(a), Some(b)) if a != b)
    }

    /// A load right behind where ways meet may be made on each of them instead, if one way has its value already: by the
    /// thread's own store there, or by an equal load.
    fn load_comes_apart(
        &mut self,
        jvm: &Jvm,
        draw: &mut Draw,
        refused: &mut BTreeSet<(N, N)>,
        found: &mut Found,
        n: N,
    ) -> bool {
        let Found { tree, alike, users } = found;
        let (node, Op::Load(ins, s)) = (self.nodes[n].clone(), self.nodes[n].op.clone()) else { return false };
        let (state, e) = (node.states[0], element(ins).expect("a load").0);
        let Op::Phi(Some(_)) = self.nodes[state].op else { return false };
        let meet = self.nodes[state].block;
        // It is made there, as late as it can be, and nothing that it needs is.
        let users = users.get_or_insert_with(|| self.users());
        let writes = users.get(&state).into_iter().flatten().filter(|u| match u {
            User::Node(w) => matches!(self.nodes[*w].op, Op::Store(..) | Op::Wide(_)),
            _ => true,
        });
        let block = |u: &User| match *u {
            User::Node(u) => self.nodes[u].block,
            User::Joins(_, b) | User::End(b) => b,
        };
        let own = users.get(&n).into_iter().flatten();
        let last = own.chain(writes).map(block).reduce(|a, b| tree.common(a, b));
        let is_joined = |x: N| matches!(self.nodes[x].op, Op::Phi(None)) && self.nodes[x].block == meet;
        let above = |b: B| b != meet && tree.is_above(b, meet);
        let fixed = |x: N| {
            let v = &self.nodes[x];
            matches!(v.op, Op::Const(_) | Op::Param(_) | Op::Start)
                || above(v.block) && v.guards.iter().all(|g| above(*g))
        };
        if last != Some(meet)
            || !node.guards.iter().all(|g| above(*g))
            || !node.of.iter().chain(&node.behind).all(|x| is_joined(*x) || fixed(*x))
            || node.behind.iter().any(|x| is_joined(*x))
            || !refused.insert((n, state))
        {
            return false;
        }
        let from = self.nodes[state].from.clone();
        let mut ways = vec![];
        for (i, b) in from.iter().enumerate() {
            let of: Vec<N> = node
                .of
                .iter()
                .map(|x| {
                    let way = self.nodes[*x].from.iter().position(|f| f == b);
                    if is_joined(*x) {
                        self.nodes[*x].of[way.expect("it comes from there")]
                    } else {
                        *x
                    }
                })
                .collect();
            let was = self.nodes[state].of[i];
            let before = &self.nodes[self.seen_through(was, s, ins, &of)];
            let unclear = matches!(ins, Ins::GetElement(Element::Byte));
            let stored = matches!(before.op, Op::Store(by, slice) if slice == s && are_alike(by, ins));
            let stored = stored && before.of[..of.len()] == of && !unclear;
            let stored = stored.then(|| before.of[of.len()]);
            let key = (of, vec![was]);
            let equal = alike.get(&key).into_iter().flatten().copied().find(|m| {
                let other = &self.nodes[*m];
                *m != n && other.op == node.op && other.guards.iter().all(|g| tree.is_above(*g, *b))
            });
            ways.push((key.0, was, stored, equal));
        }
        let known = ways.iter().filter(|w| w.2.is_some() || w.3.is_some()).count();
        // With many ways it takes more than one to be worth it.
        if known <= (ways.len() + 1) / 4
            || draw.pick(About::Load, 2, || format!("{} on each way", self.named(jvm, n))) > 0
        {
            return false;
        }
        let is_state = |s: &N| matches!(self.nodes[*s].op, Op::Phi(Some(_)));
        let apart_at: Vec<N> = refused.range((n, 0)..=(n, N::MAX)).map(|r| r.1).filter(is_state).collect();
        let joined = self.node(Op::Phi(None), vec![], meet, node.at);
        for (b, (of, was, stored, equal)) in from.into_iter().zip(ways) {
            let value = match (stored, equal) {
                (Some(v), _) => self.cut(e, v, node.at),
                (_, Some(m)) => {
                    if self.by_statements {
                        self.nodes[m].block = tree.common(self.nodes[m].block, b);
                    }
                    m
                }
                _ => {
                    let own = self.nodes.len();
                    self.nodes.push(Node { of, states: vec![was], block: b, ..node.clone() });
                    // It doesn't come apart where this one has, or it would go round two loops, one in the other, for ever.
                    refused.extend(apart_at.iter().map(|s| (own, *s)));
                    own
                }
            };
            self.nodes[joined].of.push(value);
            self.nodes[joined].from.push(b);
        }
        self.replace(&BTreeMap::from([(n, joined)]));
        true
    }

    /// Whether a store is to a field of an object that the method has just made, with nothing but such stores done
    /// with the object before it: C2 takes those into the object's initialization as it reads them. Simple: a call
    /// that got the object between counts for nothing here, so that some stores after one stay that C2 could leave out.
    pub(super) fn is_of_its_objects_making(&self, n: N, users: &BTreeMap<N, Vec<User>>) -> bool {
        let Some(&object) = self.nodes[n].of.first() else { return false };
        let is_new = self.nodes[object].op == Op::Result
            && matches!(self.blocks[self.nodes[object].block].end, End::Call(Ins::New(_), ..));
        let stores_to_it = |m: N| {
            let of = &self.nodes[m].of;
            matches!(self.nodes[m].op, Op::Store(..)) && of[0] == object && !of[1..].contains(&object)
        };
        let used = users.get(&object).map_or(&[][..], |u| u);
        is_new && used.iter().all(|u| !matches!(u, User::Node(m) | User::Joins(m, _) if *m < n && !stores_to_it(*m)))
    }

    /// A store that is written over before anything can read it, or that changes nothing.
    fn store_goes(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> bool {
        let users = self.users();
        let there: BTreeSet<B> = self.blocks_there().into_iter().collect();
        let over_fences = self.by_statements && jvm.quirks.contains(&Quirk::Openj9StoreOverFence);
        for n in 0..self.nodes.len() {
            let node = &self.nodes[n];
            let Op::Store(ins, slice) = node.op else { continue };
            // Volatile ones stand between two that are wide: no other store finds their state, nor they another's.
            if !there.contains(&node.block) || !self.is_plain(n) {
                continue;
            }
            let state = node.states[0];
            let places = self.places(n);
            let before = &self.nodes[state];
            let same = |of: &[N]| of.len() >= places && of[..places] == node.of[..places];
            let nothing_new = match before.op {
                Op::Store(by, _) => are_alike(by, ins) && same(&before.of) && before.of[places] == node.of[places],
                _ => false,
            };
            let value = &self.nodes[node.of[places]];
            let loaded = matches!(value.op, Op::Load(by, s) if s == slice && are_alike(ins, by));
            let loaded = loaded && value.states[0] == state && value.of == node.of[..places];
            // By the next, or by one behind others that nothing else finds the states of.
            let mut written_over = false;
            let mut last = n;
            // By statements a store of a new object's making goes like any other, if nothing is between it and the one
            // that writes over it: what holds a store there is a load of the place, a call, a lock, a check, the making of
            // an object, an access that isn't plain or a branch, and each of them ends this walk as well.
            let made = !self.by_statements && self.is_of_its_objects_making(n, &users);
            while let Some([User::Node(next)]) = self.finds(&users, last, slice).as_deref() {
                if self.by_statements && !self.follows_straight(node.block, self.nodes[*next].block, &there) {
                    break;
                }
                match self.nodes[*next].op {
                    Op::Store(by, _) => {
                        if self.has_heap_load(&users, last, *next) {
                            break;
                        }
                        // What belongs to the making of a new object stays, unless the other does too: C2 has those
                        // stores in the object's initialization before it sees any later one.
                        let may = !made || self.is_of_its_objects_making(*next, &users);
                        written_over |= may && are_alike(by, ins) && same(&self.nodes[*next].of);
                    }
                    // With the quirk a fence of `VarHandle` doesn't end the walk; all else that isn't a store does.
                    Op::Wide(Some(Ins::Fence | Ins::LoadFence | Ins::StoreFence(Stays::All | Stays::Stores)))
                        if over_fences => {}
                    _ => break,
                }
                last = *next;
            }
            let why = if nothing_new || loaded { "changes nothing" } else { "is written over" };
            if (nothing_new || loaded || written_over) && refused.insert((n, n)) {
                let what = || format!("{} {why}", self.named(jvm, n));
                if draw.pick(About::Store, 2, what) == 0 {
                    self.store_is_gone(n);
                    return true;
                }
            }
        }
        false
    }

    /// Who takes this state of a slice. That of something wide is each slice's.
    fn finds(&self, users: &BTreeMap<N, Vec<User>>, state: N, s: Slice) -> Option<Vec<User>> {
        let all = users.get(&state)?;
        let i = self.place_of(s);
        if self.nodes[state].states.len() == 2 && self.before_store(state, s).is_some() {
            // Others find it as the heap's.
            let is_its = |u: &User| match *u {
                User::Node(n) if matches!(self.nodes[n].op, Op::Wide(_)) => self.nodes[n].states[i] == state,
                User::Node(n) => self.slice_of(n) == Some(s) && self.nodes[n].states[0] == state,
                User::Joins(n, _) => self.slice_of(n) == Some(s),
                User::End(b) => self.blocks[b].states.get(i).is_none_or(|n| *n == state),
            };
            let mut its: Vec<User> = all.iter().copied().filter(is_its).collect();
            its.dedup();
            return Some(its);
        }
        if !matches!(self.nodes[state].op, Op::Wide(_)) {
            return Some(all.clone());
        }
        let is_it = |u: &User| match *u {
            User::Node(n) if matches!(self.nodes[n].op, Op::Wide(_)) => self.nodes[n].states[i] == state,
            User::Node(n) | User::Joins(n, _) => self.slice_of(n) == Some(s),
            User::End(b) => self.blocks[b].states.get(i).is_none_or(|n| *n == state),
        };
        Some(all.iter().copied().filter(is_it).collect())
    }

    /// Whether the one block comes to the other with no branch on the way and no other way in.
    fn follows_straight(&self, from: B, to: B, there: &BTreeSet<B>) -> bool {
        let mut b = from;
        for _ in 0..self.blocks.len() {
            if b == to {
                return true;
            }
            let End::Goto(next) = self.blocks[b].end else { return false };
            let ways_in = there.iter().filter(|p| self.blocks[**p].end.next().contains(&next)).count();
            if ways_in != 1 {
                return false;
            }
            b = next;
        }
        false
    }

    /// Two regions of one lock become one, or one within another goes. Of objects that others can have. For OpenJ9's
    /// compiler only the second is here, and [`Graph::regions_join`] has the first.
    fn lock_goes(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> bool {
        let alive = self.alive();
        let is = |g: &Graph, n: N, ins| alive.contains(&n) && g.nodes[n].op == Op::Wide(Some(ins));
        for (&n, (goes, held)) in &self.locks.clone() {
            if !is(self, n, Ins::Enter) {
                continue;
            }
            let on = self.nodes[n].of[0];
            // The thread has it anyway: what is held further out.
            let has = held.iter().any(|h| is(self, *h, Ins::Enter) && self.nodes[*h].of[0] == on);
            let is_call = |b: B| matches!(&self.blocks[b].end, End::Call(.., e) if e.locks.contains(&n));
            let calls = || self.blocks_there().into_iter().any(is_call);
            // Regions that were joined can have an exit in common.
            let is_one_of_two =
                self.by_statements && self.locks.iter().any(|o| *o.0 != n && o.1 .0.iter().any(|l| goes.contains(l)));
            let may = !self.by_statements || self.took_in_a_monitor() && !self.is_a_class(jvm, on) && !is_one_of_two;
            if has && may && !calls() && !goes.is_empty() && refused.insert((n, n)) {
                let what = || format!("{} within another", self.named(jvm, n));
                if draw.pick(About::Lock, 2, what) == 0 {
                    for b in &mut self.blocks {
                        if let Some(e) = b.end.exit_mut().filter(|e| e.locks.contains(&n)) {
                            e.again.push(on);
                        }
                    }
                    goes.iter().chain([&n]).for_each(|w| self.goes_away(*w));
                    return true;
                }
            }
            if self.by_statements {
                continue;
            }
            // The region before it on the same object, with nothing but plain loads and stores between.
            let mut last = None;
            let mut one = true;
            let states = self.slices.iter().zip(&self.nodes[n].states).filter(|s| s.0.own == 0);
            for (slice, &(mut s)) in states {
                while let Some(before) = self.before_store(s, *slice) {
                    s = before;
                }
                one &= *last.get_or_insert(s) == s;
            }
            // With no field at all in the method nothing says what is before what.
            let Some(l) = last.filter(|_| one) else { continue };
            let next =
                is(self, l, Ins::Leave) && self.nodes[l].of[0] == on && self.nodes[l].block == self.nodes[n].block;
            let first = self.locks.iter().find(|x| x.1 .0.contains(&l)).map(|x| *x.0);
            if let (true, Some(first)) = (next && refused.insert((n, l)), first) {
                let what = || format!("{} with the one before", self.named(jvm, n));
                if draw.pick(About::Lock, 2, what) == 0 {
                    self.goes_away(n);
                    self.goes_away(l);
                    // The first region's lock is now the second's.
                    let (goes, _) = self.locks.remove(&n).expect("it is there");
                    let of_first = &mut self.locks.get_mut(&first).expect("it is there").0;
                    of_first.retain(|x| *x != l);
                    of_first.extend(goes);
                    let ends = self.blocks.iter_mut().filter_map(|b| b.end.exit_mut());
                    let held = self.locks.values_mut().map(|l| &mut l.1).chain(ends.map(|e| &mut e.locks));
                    held.flatten().filter(|x| **x == n).for_each(|x| *x = first);
                    return true;
                }
            }
        }
        false
    }

    /// Whether a value is the same in all turns.
    pub(super) fn is_fixed(&self, n: N, all: &BTreeSet<B>) -> bool {
        let node = &self.nodes[n];
        match node.op {
            Op::Const(_) | Op::Param(_) | Op::Start => true,
            Op::Pure(_) => {
                node.guards.iter().all(|g| !all.contains(g)) && node.of.iter().all(|n| self.is_fixed(*n, all))
            }
            _ => !all.contains(&node.block),
        }
    }

    /// A store that each turn does is done once, behind the loop. The loop has to test behind the store, which the choice [`About::Loop`] can bring about.
    fn store_leaves(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> Result<bool, Stop> {
        let tree = self.tree()?;
        let users = self.users();
        for (first, all) in &tree.loops {
            let joined = |p: &N| matches!(self.nodes[*p].op, Op::Phi(Some(_))) && self.nodes[*p].block == *first;
            for p in users.values().flatten().filter_map(|u| if let User::Joins(p, _) = u { Some(*p) } else { None }) {
                if !joined(&p) || users.get(&p).is_none_or(|u| u.len() != 1) {
                    continue;
                }
                let (User::Node(s), node) = (users[&p][0], &self.nodes[p]) else { continue };
                let store = &self.nodes[s];
                if !matches!(store.op, Op::Store(ins, _) if !matches!(ins, Ins::PutAt(..))) {
                    continue;
                }
                let outside: Vec<N> =
                    node.of.iter().zip(&node.from).filter(|f| !all.contains(f.1)).map(|f| *f.0).collect();
                let back = node.of.iter().zip(&node.from).filter(|f| all.contains(f.1)).all(|f| *f.0 == s);
                let places = self.places(s);
                let ([was], true) = (&*outside, back && all.contains(&store.block)) else { continue };
                if tree.turns[store.block] != tree.turns[*first]
                    || !store.of[..places].iter().all(|n| self.is_fixed(*n, all))
                {
                    continue;
                }
                // Nothing in the loop takes its state.
                let within = |u: &User| match u {
                    User::Node(n) => all.contains(&self.nodes[*n].block),
                    User::Joins(n, b) => *n != p && all.contains(b),
                    User::End(b) => all.contains(b),
                };
                if users[&s].iter().any(within) {
                    continue;
                }
                let ways_out: Vec<(B, B)> = all
                    .iter()
                    .flat_map(|b| self.blocks[*b].end.next().into_iter().map(|n| (*b, n)))
                    .filter(|(_, n)| !all.contains(n))
                    .collect();
                let behind = ways_out.iter().all(|(b, _)| tree.is_above(store.block, *b));
                if !behind || !refused.insert((s, p)) {
                    continue;
                }
                // By statements never ahead of the loop: a field that a loop keeps to itself is written at the ways out.
                let mut to = vec![None];
                if !self.by_statements && self.is_fixed(store.of[places], all) {
                    to.push(Some(tree.above(*first)));
                }
                if let [(_, out)] = *ways_out {
                    to.push(Some(out));
                }
                let what = || format!("{} its loop", self.named(jvm, s));
                if let Some(to) = to[draw.pick(About::Leaves, to.len(), what)] {
                    let was = *was;
                    (self.nodes[s].block, self.nodes[s].states) = (to, vec![was]);
                    self.replace(&BTreeMap::from([(p, s)]));
                    return Ok(true);
                }
            }
        }
        Ok(false)
    }
}
