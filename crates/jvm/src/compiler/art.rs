//! What Android 17's optimizing compiler does with the loads and stores of a method. It is one fixed list of passes, so
//! little of it is a choice: equal loads become one, loads that no turn changes go ahead of their loop, then loads whose
//! value is known and stores that nobody can see go, and barriers behind new objects that another one stands for. All else
//! stays where the program has it, but for what the scheduler for ARM swaps in loops. From facts about ART's sources, 17.
//!
//! The graph is the one of the other compilers, without its chains of states: here each pass looks at the blocks in the
//! program's order. A check that throws ends a block in this graph and none in ART's.
//!
//! Left out, as it can be seen by nobody else: what it moves into blocks that end with a throw. Simple: loops aren't
//! unrolled, peeled or made of vectors, and no check of an index goes, where a store ahead of it may then go in ART.

use crate::compiler::flow::{Tree, B};
use crate::compiler::graph::{About, Block, Draw, End, Exit, Graph, Op, Place, Slice, N};
use crate::compiler::rewrite::User;
use crate::compiler::Writer;
use crate::guest::Stop;
use crate::jvm::{Check, Ins, Jvm};
use crate::memory::hotspot::Stays;
use crate::memory::Order;
use std::collections::{BTreeMap, BTreeSet, HashMap};

/// What a store may change, as far as the first passes look: all fields of one type, or all arrays of one.
type Kind = (bool, u8);

#[derive(Clone, Default, Debug)]
struct Writes {
    all: bool,
    kinds: BTreeSet<Kind>,
}

impl Writes {
    fn has(&self, k: Kind) -> bool {
        self.all || self.kinds.contains(&k)
    }
}

/// The place of an access: a field and its object, or an array and the number.
type At = (Slice, Vec<N>);

/// Which of the places that the method goes to.
type L = usize;

/// The last pass over loads and stores isn't done for a method with more places.
const MOST_PLACES: usize = 32;

/// What is in a place.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Is {
    Node(N),
    /// What it was on each way to this block.
    Joined(B, L),
}

type Known = BTreeMap<L, Is>;

/// What the last pass found.
struct Places {
    all: Vec<At>,
    of: BTreeMap<N, L>,
    /// By two of them: whether they can be one.
    alike: Vec<Vec<bool>>,
}

/// A barrier behind a new object or at a constructor's end.
#[derive(Clone, Copy)]
enum Barrier {
    Behind(B),
    Ends(N),
}

impl Graph<'_> {
    pub(super) fn rewrite_for_android(&mut self, jvm: &Jvm) -> Result<(), Stop> {
        self.nodes.iter_mut().for_each(|n| n.states.clear());
        self.blocks.iter_mut().for_each(|b| b.states.clear());
        self.tidy(jvm)?;
        self.equal_loads_go(jvm)?;
        self.loads_leave_loops(jvm)?;
        self.tidy(jvm)?;
        self.known_loads_and_unseen_stores_go(jvm)?;
        self.tidy(jvm)?;
        self.barriers_go(jvm)?;
        self.equal_loads_go(jvm)?;
        self.tidy(jvm)
    }

    /// The accesses, locks and fences of each block, in the program's order.
    fn acts(&self) -> BTreeMap<B, Vec<N>> {
        let mut all: BTreeMap<B, Vec<N>> = BTreeMap::new();
        for n in self.alive() {
            if matches!(self.nodes[n].op, Op::Load(..) | Op::Store(..) | Op::Wide(Some(_)) | Op::Own(_)) {
                all.entry(self.nodes[n].block).or_default().push(n);
            }
        }
        all
    }

    fn is_volatile(&self, n: N) -> bool {
        let (Op::Load(ins, _) | Op::Store(ins, _)) = self.nodes[n].op else { return false };
        crate::compiler::rewrite::element(ins).is_none_or(|e| e.1 != Order::Plain)
    }

    fn kind_of(&self, jvm: &Jvm, s: Slice) -> Kind {
        let first = |d: &str| match d.as_bytes()[0] {
            b'[' => b'L',
            c => c,
        };
        let field = match s.place {
            Place::Array(code) => return (true, code),
            Place::Field(k, at) => {
                let all = &jvm.classes[k as usize].fields;
                all.iter().find(|f| f.at == at).map(|f| first(&f.descriptor))
            }
            Place::Static(at) => jvm.classes.iter().filter(|c| c.statics_at != 0 && c.statics_at <= at).find_map(|c| {
                c.statics.iter().find(|f| c.statics_at + f.at as u64 == at).map(|f| first(&f.descriptor))
            }),
            _ => None,
        };
        (false, field.unwrap_or(0))
    }

    /// Whether the call at a block's end can do anything to fields and arrays. One that makes an object can't.
    fn calls(&self, jvm: &Jvm, b: B) -> bool {
        match self.blocks[b].end {
            End::Call(Ins::New(_) | Ins::NewArray(_) | Ins::Lambda(..), ..) => false,
            End::Call(ins, ..) => !self.is_passed(jvm, self.blocks[b].at.0, ins),
            _ => false,
        }
    }

    /// What a pass before the last thinks that this does. A volatile access, a lock and a fence do everything, a barrier at a
    /// constructor's end nothing.
    fn writes(&self, n: N, kinds: &HashMap<Slice, Kind>) -> Option<Writes> {
        let all = Writes { all: true, ..Writes::default() };
        match self.nodes[n].op {
            Op::Load(..) | Op::Store(..) if self.is_volatile(n) => Some(all),
            Op::Store(_, s) => Some(Writes { all: false, kinds: [kinds[&s]].into() }),
            Op::Wide(Some(Ins::StoreFence(Stays::Final))) => None,
            Op::Wide(Some(_)) => Some(all),
            _ => None,
        }
    }

    fn kinds(&self, jvm: &Jvm) -> HashMap<Slice, Kind> {
        let mut kinds = HashMap::new();
        for node in &self.nodes {
            if let Op::Load(_, s) | Op::Store(_, s) = node.op {
                kinds.entry(s).or_insert_with(|| self.kind_of(jvm, s));
            }
        }
        kinds
    }

    fn writes_in(&self, jvm: &Jvm, all: &BTreeSet<B>, kinds: &HashMap<Slice, Kind>) -> Writes {
        let acts = self.acts();
        let mut found = Writes { all: all.iter().any(|b| self.calls(jvm, *b)), kinds: BTreeSet::new() };
        for w in all.iter().filter_map(|b| acts.get(b)).flatten().filter_map(|n| self.writes(*n, kinds)) {
            found.all |= w.all;
            found.kinds.extend(w.kinds);
        }
        found
    }

    /// A load whose place an equal one has loaded before, on every way, with nothing between that stores to its kind.
    fn equal_loads_go(&mut self, jvm: &Jvm) -> Result<(), Stop> {
        let (tree, acts, kinds) = (self.tree()?, self.acts(), self.kinds(jvm));
        let loops: BTreeMap<B, Writes> =
            tree.loops.iter().map(|(h, all)| (*h, self.writes_in(jvm, all, &kinds))).collect();
        let mut by: BTreeMap<N, N> = BTreeMap::new();
        let mut ends: BTreeMap<B, BTreeMap<At, N>> = BTreeMap::new();
        for &b in &tree.order {
            let mut known = if b == 0 { BTreeMap::new() } else { ends[&tree.above(b)].clone() };
            let forget = |known: &mut BTreeMap<At, N>, w: &Writes| known.retain(|at, _| !w.has(kinds[&at.0]));
            if let Some(w) = loops.get(&b) {
                forget(&mut known, w);
            } else {
                for p in self.blocks[b].before.iter().filter_map(|p| ends.get(p)) {
                    known.retain(|at, n| p.get(at) == Some(n));
                }
            }
            for &n in acts.get(&b).into_iter().flatten() {
                if let Some(w) = self.writes(n, &kinds) {
                    forget(&mut known, &w);
                } else if let Op::Load(_, s) = self.nodes[n].op {
                    let of = self.nodes[n].of.iter().map(|o| by.get(o).copied().unwrap_or(*o)).collect();
                    match known.get(&(s, of)) {
                        Some(m) => {
                            by.insert(n, *m);
                        }
                        None => {
                            let of = self.nodes[n].of.iter().map(|o| by.get(o).copied().unwrap_or(*o)).collect();
                            known.insert((s, of), n);
                        }
                    }
                }
            }
            if self.calls(jvm, b) {
                known.clear();
            }
            ends.insert(b, known);
        }
        self.replace(&by);
        self.are_gone(by.into_keys());
        Ok(())
    }

    fn are_gone(&mut self, all: impl IntoIterator<Item = N>) {
        for n in all {
            (self.nodes[n].op, self.nodes[n].of) = (Op::Const(0), vec![]);
        }
    }

    /// From a loop goes ahead of it what each full turn does, if it is of values from outside and nothing in the loop stores to
    /// its kind. A check goes along only if nothing that somebody could see comes before it in the loop.
    fn loads_leave_loops(&mut self, jvm: &Jvm) -> Result<(), Stop> {
        let kinds = self.kinds(jvm);
        // Those within others first.
        let mut loops = self.tree()?.loops;
        loops.sort_by_key(|l| (l.1.len(), l.0));
        for (first, _) in loops {
            let tree = self.tree()?;
            let Some((_, all)) = tree.loops.iter().find(|l| l.0 == first).cloned() else { continue };
            let writes = self.writes_in(jvm, &all, &kinds);
            let acts = self.acts();
            let back: Vec<B> = self.blocks[first].before.iter().copied().filter(|b| all.contains(b)).collect();
            let is_always = |b: &B| tree.turns[*b] == tree.turns[first] && back.iter().all(|e| tree.is_above(*b, *e));
            let mut ahead = None;
            // The loop's first block in ART goes on behind a check.
            let (mut next, mut can_throw) = (Some(first), true);
            for &b in tree.order.iter().filter(|b| all.contains(b)) {
                if !is_always(&b) {
                    continue;
                }
                can_throw &= next == Some(b);
                for &n in acts.get(&b).into_iter().flatten() {
                    let goes = match self.nodes[n].op {
                        Op::Load(_, s) => {
                            !self.is_volatile(n)
                                && !writes.has(kinds[&s])
                                && self.nodes[n].guards.iter().all(|g| !all.contains(g))
                                && self.nodes[n].of.iter().all(|o| self.is_fixed(*o, &all))
                        }
                        _ => false,
                    };
                    if goes {
                        let to = *ahead.get_or_insert_with(|| self.ahead_of(first, &all));
                        self.nodes[n].block = to;
                    } else if self.writes(n, &kinds).is_some() {
                        can_throw = false;
                    }
                }
                let end = self.blocks[b].end.clone();
                let goes_on = |to: B| (self.blocks[to].before.len() == 1).then_some(to);
                match end {
                    End::Goto(to) => next = goes_on(to),
                    End::Branch(Ins::Unless(c, _), of, fails, on) if c != Check::Kept => {
                        next = goes_on(on);
                        let may_move = matches!(c, Check::NotNull | Check::Index | Check::NotZero(_) | Check::Is(_));
                        let fixed = of.iter().all(|o| self.is_fixed(*o, &all));
                        let End::Leaves(exit) = self.blocks[fails].end.clone() else { continue };
                        if !may_move || !fixed || !can_throw {
                            can_throw = false;
                            continue;
                        }
                        // What the interpreter goes on with is then what comes into the loop.
                        let to = *ahead.get_or_insert_with(|| self.ahead_of(first, &all));
                        let Some(exit) = self.as_outside(exit, first, to, &all) else {
                            can_throw = false;
                            continue;
                        };
                        ahead = Some(self.checks_ahead(to, (b, on), exit, Ins::Unless(c, 0), of));
                    }
                    _ => next = None,
                }
            }
        }
        Ok(())
    }

    /// A block that all come through who come to the loop from outside, and nobody else.
    fn ahead_of(&mut self, first: B, all: &BTreeSet<B>) -> B {
        let new = self.blocks.len();
        let (back, out): (Vec<B>, Vec<B>) = self.blocks[first].before.iter().partition(|b| all.contains(b));
        for b in &out {
            self.blocks[*b].end.leads(first, new);
        }
        let at = self.blocks[out[0]].at;
        self.blocks.push(Block { end: End::Goto(first), before: out.clone(), states: vec![], at });
        self.blocks[first].before = back.into_iter().chain([new]).collect();
        for n in 0..self.nodes.len() {
            if self.nodes[n].block != first || !matches!(self.nodes[n].op, Op::Phi(None)) {
                continue;
            }
            let ways = self.nodes[n].from.iter().copied().zip(self.nodes[n].of.iter().copied());
            let (within, outside): (Vec<_>, Vec<_>) = ways.partition(|w| all.contains(&w.0));
            let of = match outside[..] {
                [(_, one)] => one,
                _ => {
                    let at = self.nodes[n].at;
                    let joined = self.node(Op::Phi(None), outside.iter().map(|w| w.1).collect(), new, at);
                    self.nodes[joined].from = outside.iter().map(|w| w.0).collect();
                    joined
                }
            };
            (self.nodes[n].from, self.nodes[n].of) = within.into_iter().chain([(new, of)]).unzip();
        }
        new
    }

    /// The values as they are ahead of the loop, if all of them are there.
    fn as_outside(&self, mut exit: Exit, first: B, ahead: B, all: &BTreeSet<B>) -> Option<Exit> {
        let values = exit.frames.iter_mut().flat_map(|f| f.values.iter_mut().chain(&mut f.monitor));
        for v in values.chain(&mut exit.again) {
            let node = &self.nodes[*v];
            if matches!(node.op, Op::Phi(None)) && node.block == first {
                *v = node.of[node.from.iter().position(|f| *f == ahead)?];
            } else if !self.is_fixed(*v, all) {
                return None;
            }
        }
        Some(exit)
    }

    /// The check is done at the end of the block ahead of the loop, and no longer in it. Gives the block that is ahead now.
    fn checks_ahead(&mut self, ahead: B, (was, on): (B, B), exit: Exit, ins: Ins, of: Vec<N>) -> B {
        let (fails, new) = (self.blocks.len(), self.blocks.len() + 1);
        let at = self.blocks[was].at;
        self.blocks.push(Block { end: End::Leaves(exit), before: vec![ahead], states: vec![], at });
        let end = std::mem::replace(&mut self.blocks[ahead].end, End::Branch(ins, of, fails, new));
        let End::Goto(first) = end else { unreachable!("it goes to the loop") };
        self.blocks.push(Block { end: End::Goto(first), before: vec![ahead], states: vec![], at });
        self.blocks[ahead].at = at;
        self.blocks[first].before.iter_mut().filter(|b| **b == ahead).for_each(|b| *b = new);
        for n in self.nodes.iter_mut() {
            n.guards.iter_mut().filter(|g| **g == on).for_each(|g| *g = new);
            if n.block == first {
                n.from.iter_mut().filter(|f| **f == ahead).for_each(|f| *f = new);
            }
        }
        self.blocks[was].end = End::Goto(on);
        new
    }

    /// The pass that ART calls load-store elimination. Simple: what a pass before it has unrolled it would see too.
    fn known_loads_and_unseen_stores_go(&mut self, jvm: &Jvm) -> Result<(), Stop> {
        let (tree, acts) = (self.tree()?, self.acts());
        let Some(places) = self.places_of(&tree, &acts) else { return Ok(()) };
        // In a turn a number that changes is another place than in the one before.
        let other_in: BTreeMap<B, Vec<L>> = tree
            .loops
            .iter()
            .map(|(h, all)| {
                let moves = |l: &L| places.all[*l].1.iter().any(|n| !self.is_fixed(*n, all));
                (*h, (0..places.all.len()).filter(moves).collect())
            })
            .collect();
        let zero = self.constant(0);
        let (ends, loads, same) = self.what_is_known(jvm, &tree, &acts, &places, &other_in, zero);
        let unseen = self.what_nobody_sees(jvm, &tree, &acts, &places, &other_in, (&loads, &same));
        let mut joined = BTreeMap::new();
        let mut by = BTreeMap::new();
        for (&n, &is) in &loads {
            let Op::Load(ins, _) = self.nodes[n].op else { unreachable!("a load") };
            let value = self.value_of(is, &ends, &mut joined);
            let e = crate::compiler::rewrite::element(ins).expect("a load").0;
            let at = self.nodes[n].at;
            by.insert(n, self.cut(e, value, at));
        }
        self.replace(&by);
        self.are_gone(by.into_keys().chain(same).chain(unseen));
        Ok(())
    }

    /// None: it isn't done for this method.
    fn places_of(&self, tree: &Tree, acts: &BTreeMap<B, Vec<N>>) -> Option<Places> {
        let (mut all, mut of): (Vec<At>, _) = (vec![], BTreeMap::new());
        let mut stores = false;
        for &n in tree.order.iter().filter_map(|b| acts.get(b)).flatten() {
            let (Op::Load(_, s) | Op::Store(_, s)) = self.nodes[n].op else { continue };
            let count = match self.nodes[n].op {
                Op::Load(..) => self.nodes[n].of.len(),
                _ => self.places(n),
            };
            stores |= matches!(self.nodes[n].op, Op::Store(..));
            let at = (s, self.nodes[n].of[..count].to_vec());
            let l = all.iter().position(|a| *a == at).unwrap_or_else(|| {
                all.push(at);
                all.len() - 1
            });
            of.insert(n, l);
        }
        if !stores || all.len() > MOST_PLACES {
            return None;
        }
        let alike = all.iter().map(|a| all.iter().map(|b| self.may_be_one(tree, a, b)).collect()).collect();
        Some(Places { all, of, alike })
    }

    fn may_be_one(&self, tree: &Tree, (s, a): &At, (t, b): &At) -> bool {
        if s != t {
            return false;
        }
        match (&a[..], &b[..]) {
            ([x], [y]) => self.may_be_same(tree, *x, *y),
            ([x, i], [y, j]) => {
                let is_known = |n| self.number(n).is_some();
                let apart = is_known(*i) && is_known(*j) && self.number(*i) != self.number(*j)
                    || self.how_far(&[*x, *i], &[*x, *j]).is_some_and(|far| far != 0);
                !apart && self.may_be_same(tree, *x, *y)
            }
            // A static field.
            _ => true,
        }
    }

    /// Two references, one of which may be to an object that was made here after the other was there.
    fn may_be_same(&self, tree: &Tree, x: N, y: N) -> bool {
        let is_new = |n: N| {
            let node = &self.nodes[n];
            let makes = |e: &End| matches!(e, End::Call(Ins::New(_) | Ins::NewArray(_), ..));
            node.op == Op::Result && makes(&self.blocks[node.block].end)
        };
        let was_there = |old: N, new: N| {
            let (o, n) = (&self.nodes[old], &self.nodes[new]);
            matches!(o.op, Op::Const(_) | Op::Param(_))
                || is_new(old)
                || tree.is_above(o.block, n.block) && (o.block != n.block || old < new)
        };
        x == y || !(is_new(x) && was_there(y, x) || is_new(y) && was_there(x, y))
    }

    /// At the end of each block; of each load whose value is known, that; and the stores of what is there already.
    #[allow(clippy::type_complexity)]
    fn what_is_known(
        &self,
        jvm: &Jvm,
        tree: &Tree,
        acts: &BTreeMap<B, Vec<N>>,
        places: &Places,
        other_in: &BTreeMap<B, Vec<L>>,
        zero: N,
    ) -> (BTreeMap<B, Known>, BTreeMap<N, Is>, BTreeSet<N>) {
        // Equal numbers are one, and zero is what a new object has.
        let one_of = |n: N| match self.number(n) {
            Some(0) => zero,
            Some(v) => (0..n).find(|m| self.number(*m) == Some(v)).unwrap_or(n),
            None => n,
        };
        let is_new = |l: &L, b: B| {
            let of = places.all[*l].1.first().map(|n| &self.nodes[*n]);
            of.is_some_and(|n| n.op == Op::Result && n.block == b)
        };
        let mut ends: BTreeMap<B, Known> = BTreeMap::new();
        let mut begins: BTreeMap<B, Known> = BTreeMap::new();
        loop {
            let (mut loads, mut same) = (BTreeMap::new(), BTreeSet::new());
            let mut changes = false;
            for &b in &tree.order {
                // A way that wasn't looked at yet says nothing. What was found to be joined stays so, and what isn't known.
                let mut ways = self.blocks[b].before.iter().filter_map(|p| ends.get(p));
                let mut now = ways.next().cloned().unwrap_or_default();
                for way in ways {
                    now.retain(|l, _| way.contains_key(l));
                    now.iter_mut().filter(|(l, is)| way[l] != **is).for_each(|(l, is)| *is = Is::Joined(b, *l));
                }
                other_in.get(&b).into_iter().flatten().for_each(|l| {
                    now.remove(l);
                });
                if let Some(before) = begins.get(&b) {
                    now.retain(|l, _| before.contains_key(l));
                    now.iter_mut().filter(|(l, is)| before[l] != **is).for_each(|(l, is)| *is = Is::Joined(b, *l));
                }
                changes |= begins.get(&b) != Some(&now);
                begins.insert(b, now.clone());
                let others_change = |now: &mut Known| now.retain(|l, _| places.all[*l].0.own != 0);
                for &n in acts.get(&b).into_iter().flatten() {
                    let node = &self.nodes[n];
                    match node.op {
                        Op::Load(..) if self.is_volatile(n) => others_change(&mut now),
                        Op::Load(..) => match now.get(&places.of[&n]) {
                            Some(is) => {
                                loads.insert(n, *is);
                            }
                            None => {
                                now.insert(places.of[&n], Is::Node(n));
                            }
                        },
                        Op::Store(..) if self.is_volatile(n) => {}
                        Op::Store(..) => {
                            let l = places.of[&n];
                            let value = node.of[self.places(n)];
                            let is = loads.get(&value).copied().unwrap_or(Is::Node(one_of(value)));
                            if now.get(&l) == Some(&is) {
                                same.insert(n);
                                continue;
                            }
                            now.retain(|m, _| !places.alike[l][*m]);
                            now.insert(l, is);
                        }
                        Op::Wide(Some(Ins::Enter)) => others_change(&mut now),
                        Op::Own(_) => {
                            let its = (0..places.all.len()).filter(|l| places.all[*l].1.first() == Some(&n));
                            now.extend(its.map(|l| (l, Is::Node(zero))));
                        }
                        Op::Wide(Some(Ins::Fence | Ins::LoadFence | Ins::StoreFence(Stays::All | Stays::Stores))) => {
                            others_change(&mut now)
                        }
                        // The release of a lock changes nothing for this thread.
                        _ => {}
                    }
                }
                if self.calls(jvm, b) {
                    others_change(&mut now);
                }
                if matches!(self.blocks[b].end, End::Call(Ins::New(_) | Ins::NewArray(_), ..)) {
                    now.extend((0..places.all.len()).filter(|l| is_new(l, b)).map(|l| (l, Is::Node(zero))));
                }
                ends.insert(b, now);
            }
            if !changes {
                return (ends, loads, same);
            }
        }
    }

    /// The stores that another surely writes over, or that no way goes on from, before anybody can look.
    fn what_nobody_sees(
        &self,
        jvm: &Jvm,
        tree: &Tree,
        acts: &BTreeMap<B, Vec<N>>,
        places: &Places,
        other_in: &BTreeMap<B, Vec<L>>,
        (loads, same): (&BTreeMap<N, Is>, &BTreeSet<N>),
    ) -> BTreeSet<N> {
        let all = || 0..places.all.len();
        let of_others = || all().filter(|l| places.all[*l].0.own == 0);
        // The places that somebody may look at from the beginning of each block on.
        let mut looked: BTreeMap<B, BTreeSet<L>> = BTreeMap::new();
        loop {
            let (mut unseen, mut changes) = (BTreeSet::new(), false);
            for &b in tree.order.iter().rev() {
                let mut now = BTreeSet::new();
                self.blocks[b].end.next().iter().filter_map(|n| looked.get(n)).for_each(|n| now.extend(n));
                match &self.blocks[b].end {
                    // The interpreter goes on with the objects that were only here.
                    End::Leaves(_) => now.extend(all()),
                    End::Return(..) => now.extend(of_others()),
                    End::Call(..) => {
                        now.extend(all().filter(|l| places.all[*l].0.own != 0));
                        let throws = !matches!(&self.blocks[b].end, End::Call(i, ..) if self.is_passed(jvm, self.blocks[b].at.0, *i));
                        if throws {
                            now.extend(of_others());
                        }
                    }
                    _ => {}
                }
                for &n in acts.get(&b).into_iter().flatten().rev() {
                    let alike = |l: L| all().filter(move |m| places.alike[l][*m]);
                    match self.nodes[n].op {
                        Op::Load(..) | Op::Store(..) if self.is_volatile(n) => now.extend(of_others()),
                        Op::Load(..) if !loads.contains_key(&n) => now.extend(alike(places.of[&n])),
                        Op::Store(..) if !same.contains(&n) => {
                            let l = places.of[&n];
                            if !now.remove(&l) {
                                unseen.insert(n);
                            }
                            now.extend(alike(l).filter(|m| *m != l));
                        }
                        Op::Wide(Some(Ins::Enter | Ins::Leave | Ins::Fence | Ins::LoadFence)) => {
                            now.extend(of_others())
                        }
                        Op::Wide(Some(Ins::StoreFence(Stays::All | Stays::Stores))) => now.extend(of_others()),
                        _ => {}
                    }
                }
                now.extend(other_in.get(&b).into_iter().flatten());
                changes |= looked.get(&b) != Some(&now);
                looked.insert(b, now);
            }
            if !changes {
                return unseen;
            }
        }
    }

    fn value_of(&mut self, is: Is, ends: &BTreeMap<B, Known>, joined: &mut BTreeMap<(B, L), N>) -> N {
        let (b, l) = match is {
            Is::Node(n) => return n,
            Is::Joined(b, l) => (b, l),
        };
        if let Some(n) = joined.get(&(b, l)) {
            return *n;
        }
        let n = self.node(Op::Phi(None), vec![], b, (0, 0));
        joined.insert((b, l), n);
        for p in self.blocks[b].before.clone() {
            let of = self.value_of(ends[&p][&l], ends, joined);
            self.nodes[n].of.push(of);
            self.nodes[n].from.push(p);
        }
        n
    }

    /// Arrays that no other code can come by and that nothing is loaded from. ART makes none of them. Here they are made, and only
    /// what others could tell goes, which is the barrier.
    fn arrays_nobody_needs(&self, jvm: &Jvm) -> Vec<B> {
        let users = self.users();
        let needs = |n: N, u: &User| match *u {
            User::Node(u) => match self.nodes[u].op {
                Op::Store(..) => self.nodes[u].of[self.places(u)] == n,
                Op::Pure(Ins::Length) => false,
                _ => true,
            },
            User::Joins(..) => true,
            User::End(b) => match &self.blocks[b].end {
                End::Branch(..) | End::Leaves(_) => false,
                End::Call(ins, of, ..) => of.contains(&n) && !self.is_passed(jvm, self.blocks[b].at.0, *ins),
                _ => true,
            },
        };
        let made = self.nodes.iter().enumerate().filter(|(_, node)| node.op == Op::Result);
        let arrays = made.filter(|(_, node)| match &self.blocks[node.block].end {
            End::Call(Ins::NewArray(_), of, ..) => self.number(of[0]).is_some_and(|l| l >= 0),
            _ => false,
        });
        let goes = arrays.filter(|(n, _)| !users.get(n).into_iter().flatten().any(|u| needs(*n, u)));
        goes.map(|(_, node)| node.block).collect()
    }

    /// Of the barriers in one of ART's blocks the last stands for all, as long as none of their objects can have been found before it.
    fn barriers_go(&mut self, jvm: &Jvm) -> Result<(), Stop> {
        let (tree, acts) = (self.tree()?, self.acts());
        let mut seen = BTreeSet::new();
        let (mut bare, mut ends) = (vec![], vec![]);
        for &start in &tree.order {
            let mut b = start;
            let (mut all, mut of): (Vec<Barrier>, BTreeSet<N>) = (vec![], BTreeSet::new());
            let mut found = |all: &mut Vec<Barrier>, of: &mut BTreeSet<N>| {
                all.pop();
                for one in all.drain(..) {
                    match one {
                        Barrier::Behind(b) => bare.push(b),
                        Barrier::Ends(n) => ends.push(n),
                    }
                }
                of.clear();
            };
            while seen.insert(b) {
                for &n in acts.get(&b).into_iter().flatten() {
                    match self.nodes[n].op {
                        Op::Store(..) if of.contains(&self.nodes[n].of[self.places(n)]) => found(&mut all, &mut of),
                        Op::Wide(Some(Ins::StoreFence(Stays::Final))) => {
                            all.push(Barrier::Ends(n));
                            let part = &self.parts[self.nodes[n].at.0];
                            of.extend(part.given_first());
                        }
                        _ => {}
                    }
                }
                let result = |b: B| self.nodes.iter().position(|n| n.op == Op::Result && n.block == b);
                let next = match &self.blocks[b].end {
                    End::Goto(to) => *to,
                    End::Call(Ins::New(_) | Ins::NewArray(_), _, _, to, _) => {
                        all.push(Barrier::Behind(b));
                        of.extend(result(b));
                        *to
                    }
                    End::Call(_, with, _, to, _) => {
                        if self.calls(jvm, b) && with.iter().any(|n| of.contains(n)) {
                            found(&mut all, &mut of);
                        }
                        *to
                    }
                    End::Branch(Ins::Unless(c, _), _, _, on) => {
                        if matches!(c, Check::Has(..)) {
                            found(&mut all, &mut of);
                        }
                        *on
                    }
                    _ => break,
                };
                if self.blocks[next].before.len() != 1 {
                    break;
                }
                b = next;
            }
            found(&mut all, &mut of);
        }
        self.bare.extend(bare);
        self.bare.extend(self.arrays_nobody_needs(jvm));
        self.are_gone(ends);
        Ok(())
    }
}

impl Writer<'_> {
    /// All in the program's order. In a loop ART's scheduler for ARM may swap two loads, or a load and a store that can't be to one
    /// place; not in a block with a volatile access, a lock, a fence or a call. Simple: across a check nothing is swapped.
    pub(super) fn body_for_android(&mut self, jvm: &Jvm, draw: &mut Draw, b: B) {
        let g = self.g;
        let acts = |n: &N| matches!(g.nodes[*n].op, Op::Load(..) | Op::Store(..) | Op::Wide(_) | Op::Free | Op::Own(_));
        let mut left: Vec<N> = self.placed.block.iter().filter(|p| *p.1 == b).map(|p| *p.0).filter(acts).collect();
        let is_plain = |n: &N| matches!(g.nodes[*n].op, Op::Load(..) | Op::Store(..)) && !g.is_volatile(*n);
        let swaps = &*jvm.architecture == "aarch64"
            && self.placed.tree.turns[b] > 0
            && left.iter().all(is_plain)
            && !matches!(g.blocks[b].end, End::Call(..));
        let stores = |n: N| matches!(g.nodes[n].op, Op::Store(..));
        let at = |n: N| {
            let (Op::Load(_, s) | Op::Store(_, s)) = g.nodes[n].op else { unreachable!("an access") };
            let count = if stores(n) { g.places(n) } else { g.nodes[n].of.len() };
            (s, g.nodes[n].of[..count].to_vec())
        };
        while !left.is_empty() {
            let can_be_next = |i: &usize| {
                let n = left[*i];
                left[..*i].iter().all(|m| {
                    let apart = || !g.may_be_one(&self.placed.tree, &at(*m), &at(n));
                    !self.comes_of(n, *m) && !(stores(*m) && stores(n)) && (!stores(*m) && !stores(n) || apart())
                })
            };
            let ready: Vec<usize> = match swaps {
                true => (0..left.len()).filter(can_be_next).collect(),
                false => vec![0],
            };
            let what = || ready.iter().map(|i| g.named(jvm, left[*i])).collect::<Vec<_>>().join(" or ");
            let n = left[ready[draw.pick(About::Next, ready.len(), what)]];
            left.retain(|m| *m != n);
            self.does(jvm, b, n);
        }
    }

    /// Whether a value is made of another, in one block.
    fn comes_of(&self, n: N, of: N) -> bool {
        self.g.nodes[n]
            .of
            .iter()
            .any(|m| *m == of || matches!(self.g.nodes[*m].op, Op::Pure(_)) && self.comes_of(*m, of))
    }
}
