//! What C2 leaves out of a method's graph, joins, or takes out of a loop. Each such rewrite that isn't sure to
//! be done is a choice.

use crate::compiler::flow::{Tree, B};
use crate::compiler::graph::{About, Draw, End, Graph, Node, Op, Slice, N};
use crate::guest::Stop;
use crate::jvm::link::STATIC;
use crate::jvm::{holds, Check, Element, If, Ins, Jvm};
use crate::memory::hotspot::Stays;
use crate::memory::Order;
use std::collections::{BTreeMap, BTreeSet, HashMap};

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
        _ => None,
    }
}

impl Graph {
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
    fn replace(&mut self, by: &BTreeMap<N, N>) {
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
        self.objects.iter_mut().for_each(to);
        let locks = std::mem::take(&mut self.locks);
        for (n, (mut goes, mut held)) in locks {
            goes.iter_mut().chain(&mut held).for_each(to);
            self.locks.insert(n, (goes, held));
        }
    }

    /// What is wide goes: whoever took a state from it takes the one that it took.
    fn goes_away(&mut self, w: N) {
        let states = std::mem::take(&mut self.nodes[w].states);
        for n in 0..self.nodes.len() {
            if let Some(s) = self.slice_of(n) {
                let to = states[self.place_of(s)];
                let node = &mut self.nodes[n];
                let of = if let Op::Phi(_) = node.op { &mut node.of } else { &mut node.states };
                of.iter_mut().filter(|n| **n == w).for_each(|n| *n = to);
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
        let mut by = BTreeMap::new();
        for n in 0..self.nodes.len() {
            let (op, block) = (self.nodes[n].op.clone(), self.nodes[n].block);
            if !matches!(op, Op::Phi(_)) || !there.contains(&block) {
                continue;
            }
            let before = self.blocks[block].before.clone();
            let node = &mut self.nodes[n];
            let all = node.of.iter().zip(&node.from).filter(|f| before.contains(f.1)).map(|(n, f)| (*n, *f));
            (node.of, node.from) = all.unzip();
            let mut others = node.of.iter().filter(|o| **o != n);
            if let Some(one) = others.next() {
                if others.all(|o| o == one) {
                    by.insert(n, *one);
                    // One at a time where they hang together: the next look finds the rest.
                    break;
                }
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

    fn simpler_ways(&mut self, jvm: &Jvm) -> Result<bool, Stop> {
        let tree = self.tree()?;
        let mut seen: HashMap<Vec<N>, Vec<(Ins, B, B)>> = HashMap::new();
        for &b in &tree.order {
            match self.blocks[b].end.clone() {
                End::Branch(ins, of, yes, no) => {
                    let ins = match ins {
                        Ins::Unless(c, _) => Ins::Unless(c, 0),
                        Ins::If(c, _) => Ins::If(c, 0),
                        Ins::IfTwo(c, _) => Ins::IfTwo(c, 0),
                        i => i,
                    };
                    if ins == Ins::Unless(Check::Kept, 0) {
                        continue;
                    }
                    let made = |n: N| {
                        let own = matches!(self.nodes[n].op, Op::Own(_));
                        own || matches!(
                            (&self.nodes[n].op, &self.blocks[self.nodes[n].block].end),
                            (Op::Result, End::Call(Ins::New(_) | Ins::NewArray(_), ..))
                        )
                    };
                    let root = &jvm.methods[self.parts[0].method as usize];
                    let this = |n: N| self.nodes[n].op == Op::Param(0) && root.flags & STATIC == 0 && !self.begins_late;
                    let known = match (ins, &*of) {
                        // It is so wherever that value is.
                        (Ins::Unless(Check::NotNull, _), [n]) if made(*n) || this(*n) => Some((no, 0)),
                        (Ins::Unless(Check::Is(_), _), [n]) if self.nodes[*n].op == Op::Const(0) => Some((no, 0)),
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
                    for n in &mut self.nodes {
                        n.guards.iter_mut().filter(|g| **g == to).for_each(|g| *g = was);
                    }
                    return Ok(true);
                }
                // Two that are one.
                End::Goto(to) if to != b && to != 0 && *self.blocks[to].before == [b] => {
                    let last = self.blocks[to].clone();
                    for next in last.end.next() {
                        self.blocks[next].before.iter_mut().filter(|p| **p == to).for_each(|p| *p = b);
                    }
                    (self.blocks[b].end, self.blocks[b].states, self.blocks[b].at) = (last.end, last.states, last.at);
                    self.blocks[to].end = End::None;
                    self.blocks[to].before.clear();
                    let all = self.nodes.iter_mut();
                    all.flat_map(|n| n.from.iter_mut().chain([&mut n.block]).chain(&mut n.guards))
                        .filter(|x| **x == to)
                        .for_each(|x| *x = b);
                    return Ok(true);
                }
                _ => {}
            }
        }
        Ok(false)
    }

    /// Everything that C2 may leave out or move out of a loop, until there is nothing more.
    pub fn rewrite(&mut self, jvm: &Jvm, draw: &mut Draw) -> Result<(), Stop> {
        let mut refused = BTreeSet::new();
        self.tidy(jvm)?;
        while self.load_goes(jvm, draw, &mut refused)?
            || self.store_goes(jvm, draw, &mut refused)
            || self.lock_goes(jvm, draw, &mut refused)
            || self.store_leaves(jvm, draw, &mut refused)?
        {
            self.tidy(jvm)?;
        }
        Ok(())
    }

    pub fn named(&self, jvm: &Jvm, n: N) -> String {
        self.named_at(jvm, self.nodes[n].at)
    }

    pub fn named_at(&self, jvm: &Jvm, at: (usize, u32)) -> String {
        let m = &jvm.methods[self.parts[at.0].method as usize];
        format!("{}:{} {}", m.name, at.1, jvm.named(m.code[at.1 as usize]))
    }

    /// A load whose value the thread has already: by a store of its own, or by an equal load.
    fn load_goes(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> Result<bool, Stop> {
        let tree = self.tree()?;
        let alive = self.alive();
        let loads: Vec<N> = alive.into_iter().filter(|n| matches!(self.nodes[*n].op, Op::Load(..))).collect();
        for &n in &loads {
            let Op::Load(ins, s) = self.nodes[n].op else { unreachable!() };
            let (e, order) = element(ins).expect("a load");
            let state = self.seen_through(self.nodes[n].states[0], s, &self.nodes[n].of);
            let places = self.nodes[n].of.len();
            let own = &self.nodes[state];
            // Which of the two a byte of an array is, a byte or a boolean, the bytecode doesn't say.
            let unclear = matches!(ins, Ins::GetElement(Element::Byte));
            if let (Op::Store(..), Order::Plain, false) = (&own.op, order, unclear) {
                if own.of[..places] == self.nodes[n].of && refused.insert((n, state)) {
                    let value = own.of[places];
                    if draw.pick(About::Load, 2, || format!("{} by its own store", self.named(jvm, n))) == 0 {
                        let value = self.cut(e, value, self.nodes[n].at);
                        self.replace(&BTreeMap::from([(n, value)]));
                        return Ok(true);
                    }
                }
            }
            for &m in &loads {
                let (one, other) = (&self.nodes[m], &self.nodes[n]);
                if m == n || one.op != other.op || one.of != other.of || one.states != other.states {
                    continue;
                }
                let above = tree.is_above(one.block, other.block);
                let mutual = above && one.block == other.block;
                // On two ways that don't come by each other it is one all the same, made ahead of both.
                let can = one.guards.iter().all(|g| tree.is_above(*g, other.block));
                let apart = !above && !tree.is_above(other.block, one.block);
                if !(above && !mutual || (mutual || apart && can) && m < n) || !refused.insert((n, m)) {
                    continue;
                }
                let what = || format!("{} by the load at {}", self.named(jvm, n), self.nodes[m].at.1);
                if draw.pick(About::Load, 2, what) == 0 {
                    self.nodes[m].block = tree.common(one.block, other.block);
                    self.replace(&BTreeMap::from([(n, m)]));
                    self.nodes[m].behind.retain(|b| *b != m);
                    return Ok(true);
                }
                if above {
                    self.nodes[n].behind.push(m);
                }
            }
            if self.load_comes_apart(jvm, draw, refused, &tree, n, &loads) {
                return Ok(true);
            }
        }
        Ok(false)
    }

    /// The last state before this one that a load of the slice, from this place, may have to do with.
    fn seen_through(&self, mut state: N, s: Slice, of: &[N]) -> N {
        loop {
            let node = &self.nodes[state];
            state = match node.op {
                // Past a constructor's end and a lock's exit.
                Op::Wide(Some(Ins::StoreFence(Stays::Final) | Ins::Leave)) => node.states[self.place_of(s)],
                // Two elements with other numbers are never one, of whatever arrays.
                Op::Store(Ins::PutElement(_), _) if self.are_apart(of, &node.of) => node.states[0],
                _ => return state,
            };
        }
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
        tree: &Tree,
        n: N,
        loads: &[N],
    ) -> bool {
        let (node, Op::Load(ins, s)) = (self.nodes[n].clone(), self.nodes[n].op.clone()) else { return false };
        let (state, e) = (node.states[0], element(ins).expect("a load").0);
        let Op::Phi(Some(_)) = self.nodes[state].op else { return false };
        let meet = self.nodes[state].block;
        // It is made there, as late as it can be, and nothing that it needs is.
        let users = self.users();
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
            let before = &self.nodes[self.seen_through(was, s, &of)];
            let unclear = matches!(ins, Ins::GetElement(Element::Byte));
            let stored = matches!(before.op, Op::Store(..)) && before.of[..of.len()] == of && !unclear;
            let stored = stored.then(|| before.of[of.len()]);
            let equal = loads.iter().copied().find(|m| {
                let other = &self.nodes[*m];
                let same = other.op == node.op && other.of == of && other.states == [was];
                *m != n && same && other.guards.iter().all(|g| tree.is_above(*g, *b))
            });
            ways.push((of, was, stored, equal));
        }
        let known = ways.iter().filter(|w| w.2.is_some() || w.3.is_some()).count();
        // With many ways it takes more than one to be worth it.
        if known <= (ways.len() + 1) / 4
            || draw.pick(About::Load, 2, || format!("{} on each way", self.named(jvm, n))) > 0
        {
            return false;
        }
        let joined = self.node(Op::Phi(None), vec![], meet, node.at);
        for (b, (of, was, stored, equal)) in from.into_iter().zip(ways) {
            let value = match (stored, equal) {
                (Some(v), _) => self.cut(e, v, node.at),
                (_, Some(m)) => m,
                _ => {
                    let own = self.nodes.len();
                    self.nodes.push(Node { of, states: vec![was], block: b, ..node.clone() });
                    if was == state {
                        refused.insert((own, was));
                    }
                    own
                }
            };
            self.nodes[joined].of.push(value);
            self.nodes[joined].from.push(b);
        }
        self.replace(&BTreeMap::from([(n, joined)]));
        true
    }

    /// A store that is written over before anything can read it, or that changes nothing.
    fn store_goes(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> bool {
        let users = self.users();
        let there: BTreeSet<B> = self.blocks_there().into_iter().collect();
        for n in 0..self.nodes.len() {
            let node = &self.nodes[n];
            let Op::Store(ins, slice) = node.op else { continue };
            // Volatile ones stand between two that are wide: no other store finds their state, nor they another's.
            if !there.contains(&node.block) || element(ins).is_none_or(|e| e.1 != Order::Plain) {
                continue;
            }
            let state = node.states[0];
            let places = node.of.len() - 1 - element(ins).expect("a store").0.wide();
            let before = &self.nodes[state];
            let same = |of: &[N]| of.len() >= places && of[..places] == node.of[..places];
            let nothing_new = match before.op {
                Op::Store(..) => same(&before.of) && before.of[places] == node.of[places],
                _ => false,
            };
            let value = &self.nodes[node.of[places]];
            let loaded = matches!(value.op, Op::Load(_, s) if s == slice);
            let loaded = loaded && value.states == node.states && value.of == node.of[..places];
            // By the next, or by one behind others that nothing else finds the states of.
            let mut written_over = false;
            let mut last = n;
            while let Some([User::Node(next)]) = users.get(&last).map(Vec::as_slice) {
                let Op::Store(..) = self.nodes[*next].op else { break };
                written_over |= same(&self.nodes[*next].of);
                last = *next;
            }
            let why = if nothing_new || loaded { "changes nothing" } else { "is written over" };
            if (nothing_new || loaded || written_over) && refused.insert((n, n)) {
                let what = || format!("{} {why}", self.named(jvm, n));
                if draw.pick(About::Store, 2, what) == 0 {
                    self.nodes[n].op = Op::Const(0);
                    self.nodes[n].of.clear();
                    self.replace(&BTreeMap::from([(n, state)]));
                    return true;
                }
            }
        }
        false
    }

    /// Two regions of one lock become one, or one within another goes. Of objects that others can have.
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
            let calls = self
                .blocks_there()
                .into_iter()
                .any(|b| matches!(&self.blocks[b].end, End::Call(.., e) if e.locks.contains(&n)));
            if has && !calls && !goes.is_empty() && refused.insert((n, n)) {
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
            // The region before it on the same object, with nothing but plain loads and stores between.
            let mut last = None;
            let mut one = true;
            let states = self.slices.iter().zip(&self.nodes[n].states).filter(|s| s.0.own == 0).map(|s| s.1);
            for mut s in states.copied() {
                while let Op::Store(..) = self.nodes[s].op {
                    s = self.nodes[s].states[0];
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
    fn is_fixed(&self, n: N, all: &BTreeSet<B>) -> bool {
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
                let Op::Store(ins, _) = store.op else { continue };
                let outside: Vec<N> =
                    node.of.iter().zip(&node.from).filter(|f| !all.contains(f.1)).map(|f| *f.0).collect();
                let back = node.of.iter().zip(&node.from).filter(|f| all.contains(f.1)).all(|f| *f.0 == s);
                let places = store.of.len() - 1 - element(ins).expect("a store").0.wide();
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
                let mut to = vec![None];
                if self.is_fixed(store.of[places], all) {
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
