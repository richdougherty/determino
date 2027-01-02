//! C2 as a component. A compile is one step of whoever drives: it makes other instructions of a method's, with one order
//! of one set of loads and stores, and from then on whoever calls the method runs those. What C2 leaves open is in the
//! number that the step has: see [`Choice`]. The instructions are the interpreter's own, so all else in the machine sees
//! what it always sees: a thread that loads and stores.
//!
//! `compiler/graph.rs` makes the graph, `compiler/rewrite.rs` leaves out and joins, and here each access gets its place: as late as it can
//! be, but not in a loop that it can stay out of.

mod access;
mod anywhere;
mod art;
mod directly;
pub(crate) mod flow;
pub mod graph;
mod handles;
mod j9;
mod joins;
mod leaf;
mod packed;
mod quick;
mod regions;
pub(crate) mod rewrite;

use crate::compiler::flow::{Tree, B};
use crate::compiler::graph::{Draw, End, Exit, Graph, Op, Place, Slice, N};
use crate::compiler::rewrite::User;
use crate::guest::{stop, Stop};
pub use crate::jvm::compiled::{About, Choice, Compiled};
use crate::jvm::compiled::{From, Ready, ReadyFrame, Uncompiled};
use crate::jvm::link::{Found, NATIVE};
use crate::jvm::resolve::ABSTRACT;
use crate::jvm::{Check, Element, Frame, Init, Ins, Jvm, Method, Switch, Thread, Trouble};
use crate::memory::hotspot::{FullBarriers, Runs, Stays};
use crate::memory::{Memory, Order};
use crate::quirks::Quirk;
use std::collections::{BTreeMap, BTreeSet};

impl Graph<'_> {
    pub(crate) fn number(&self, n: N) -> Option<i64> {
        match self.nodes[n].op {
            Op::Const(v) => Some(v),
            Op::Phi(None) if !self.by_statements => self.joined_number(n, 8),
            _ => None,
        }
    }

    /// C2 sees that a constant that comes on each of the ways that meet is one still.
    fn joined_number(&self, n: N, deep: usize) -> Option<i64> {
        let mut found = None;
        for of in self.nodes[n].of.iter().filter(|of| **of != n) {
            let v = match self.nodes[*of].op {
                Op::Const(v) => v,
                Op::Phi(None) if deep > 0 => self.joined_number(*of, deep - 1)?,
                _ => return None,
            };
            if found.replace(v).is_some_and(|f| f != v) {
                return None;
            }
        }
        found
    }
}

/// Where everything is.
struct Placed {
    block: BTreeMap<N, B>,
    /// Of each loop, its blocks.
    loops: Vec<BTreeSet<B>>,
    tree: Tree,
    users: BTreeMap<N, Vec<User>>,
}

impl Placed {
    fn of(g: &Graph, jvm: &Jvm, draw: &mut Draw) -> Result<Placed, Stop> {
        let tree = g.tree()?;
        let loops = tree.loops.iter().map(|l| l.1.clone()).collect();
        let mut p = Placed { block: BTreeMap::new(), loops, tree, users: g.users() };
        for n in g.alive() {
            p.place(g, jvm, draw, n)?;
        }
        Ok(p)
    }

    /// The deepest of the blocks that it can't come before.
    fn first(&self, g: &Graph, n: N) -> B {
        let node = &g.nodes[n];
        match node.op {
            Op::Const(_) | Op::Param(_) | Op::Start => 0,
            Op::Pure(_) | Op::Load(..) => {
                let of = node.of.iter().chain(&node.states).chain(&node.behind).map(|n| self.first(g, *n));
                of.chain(node.guards.iter().copied()).fold(0, |a, b| self.tree.later(a, b))
            }
            // What a call gives is there behind it.
            Op::Result | Op::After => match g.blocks[node.block].end {
                End::Call(_, _, _, next, _) => next,
                _ => node.block,
            },
            _ => node.block,
        }
    }

    /// Whether a block is in no loop that this one isn't in.
    fn no_deeper(&self, b: B, than: B) -> bool {
        self.loops.iter().all(|l| !l.contains(&b) || l.contains(&than))
    }

    /// Whoever takes it is placed before it is.
    fn place(&mut self, g: &Graph, jvm: &Jvm, draw: &mut Draw, n: N) -> Result<(), Stop> {
        if self.block.contains_key(&n) {
            return Ok(());
        }
        let node = &g.nodes[n];
        let users = self.users.get(&n).cloned().unwrap_or_default();
        // Those that write what a load reads.
        let writes: Vec<User> = match node.op {
            Op::Load(_, s) if !g.is_art => {
                let all = self.users.get(&node.states[0]).into_iter().flatten().copied();
                all.filter(|u| match *u {
                    User::Node(w) => match g.nodes[w].op {
                        Op::Store(..) => g.writes_over(w, s, node.states[0]),
                        Op::Wide(_) => s.is_held(),
                        _ => false,
                    },
                    User::Joins(w, _) => g.nodes[w].op == Op::Phi(Some(s)),
                    // A call that isn't taken in.
                    User::End(b) => {
                        let makes = |i| matches!(i, Ins::New(_) | Ins::NewArray(_) | Ins::Lambda(..));
                        s.is_held()
                            && matches!(g.blocks[b].end, End::Call(i, ..)
                                if !makes(i) && !g.is_passed(jvm, g.blocks[b].at.0, i) || g.changes_native(s, i))
                    }
                })
                .collect()
            }
            _ => vec![],
        };
        for u in users.iter().chain(&writes) {
            if let User::Node(u) = u {
                self.place(g, jvm, draw, *u)?;
            }
        }
        let block = |p: &Placed, u: &User| match *u {
            User::Node(u) => p.block[&u],
            User::Joins(_, b) | User::End(b) => b,
        };
        let last = users.iter().map(|u| block(self, u)).reduce(|a, b| self.tree.common(a, b));
        let to = match node.op {
            Op::Pure(_) => last.expect("somebody takes it"),
            Op::Load(..) | Op::Store(..) if g.is_art => node.block,
            Op::Load(..) | Op::Store(..) => {
                let is_load = matches!(node.op, Op::Load(..));
                let first = if is_load { self.first(g, n) } else { node.block };
                // A store of a new object's making is in its initialization, and stays where the object is made.
                let stays = !is_load && g.is_of_its_objects_making(n, &self.users);
                let last = if stays { node.block } else { last.unwrap_or(node.block) };
                // Of two equal loads that are one now, the other may be further up, and in a loop that this one isn't in.
                let home = self.tree.common(node.block, last);
                let passed = self.after(g, &writes, node.states[0]);
                let (mut b, mut can) = (last, vec![]);
                // By statements a load only goes down, but for out of a loop, and a store stays.
                let is_there = |b: B| match self.tree.is_above(home, b) {
                    _ if !g.by_statements => true,
                    true => is_load || b == home,
                    false => is_load && self.tree.turns[b] < self.tree.turns[home],
                };
                loop {
                    if self.no_deeper(b, home) && !passed.contains(&b) && is_there(b) {
                        can.push(b);
                    }
                    if b == first {
                        break;
                    }
                    if b == 0 {
                        return stop(format!(
                            "the compiler found no way from {first} to {last} for {}",
                            g.named(jvm, n)
                        ));
                    }
                    b = self.tree.above(b);
                }
                // Simple: as if each block ran as often as those round it, but for loops.
                let turns = |b: &B| self.tree.turns[*b];
                let least = can.first().map(&turns);
                can.retain(|b| Some(turns(b)) <= least);
                can.sort_by_key(&turns);
                if can.is_empty() {
                    return stop(format!("the compiler found no place for {}", g.named(jvm, n)));
                }
                can[draw.pick(About::Place, can.len(), || g.named(jvm, n))]
            }
            _ => node.block,
        };
        self.block.insert(n, to);
        Ok(())
    }

    /// The blocks that can only be come to when one of these has written, without the state being made anew.
    fn after(&self, g: &Graph, writes: &[User], state: N) -> BTreeSet<B> {
        let mut seen = BTreeSet::new();
        let mut to_do: Vec<B> = vec![];
        for w in writes {
            let b = match *w {
                User::Node(w) => self.block[&w],
                User::Joins(_, b) | User::End(b) => b,
            };
            to_do.extend(g.blocks[b].end.next());
        }
        let anew = match g.nodes[state].op {
            Op::Start => None,
            Op::After => Some(self.first(g, state)),
            _ => Some(g.nodes[state].block),
        };
        while let Some(b) = to_do.pop() {
            if Some(b) != anew && seen.insert(b) {
                to_do.extend(g.blocks[b].end.next());
            }
        }
        seen
    }
}

struct Writer<'a> {
    g: &'a Graph<'a>,
    placed: Placed,
    code: Vec<Ins>,
    bytecode: Vec<u16>,
    /// The local that each value has.
    locals: BTreeMap<N, u32>,
    count: u32,
    /// Where each block begins.
    begins: BTreeMap<B, u32>,
    exits: Vec<Ready>,
    thrown: BTreeMap<u32, u32>,
    /// Of those, the ones that need monitors first: behind which instruction, where the program has it, and what it needs.
    waiting: Vec<(u32, (usize, u32), Exit)>,
    uncompiled: BTreeSet<Uncompiled>,
    /// See [`Compiled::bare`].
    bare: BTreeSet<u32>,
}

/// The barrier behind an allocation, among what a block does.
const BARRIER: N = N::MAX;

/// Of an access to an array: which kind.
fn of_array(g: &Graph, n: N) -> Option<Slice> {
    match g.nodes[n].op {
        Op::Load(Ins::GetElement(_), s) | Op::Store(Ins::PutElement(_), s) => Some(s),
        _ => None,
    }
}

/// Whether all that these need is done, but for themselves.
fn is_ready(these: &[N], needs: &BTreeMap<N, BTreeSet<N>>, done: &BTreeSet<N>) -> bool {
    these.iter().all(|n| needs[n].iter().all(|m| done.contains(m) || these.contains(m) && m != n))
}

impl Writer<'_> {
    fn local(&mut self, n: N) -> u32 {
        if let Op::Param(i) = self.g.nodes[n].op {
            return i;
        }
        let next = self.count;
        *self.locals.entry(n).or_insert_with(|| {
            // Room for a long's other half, whatever it is.
            self.count += 2;
            next
        })
    }

    fn write(&mut self, jvm: &Jvm, at: (usize, u32), ins: Ins) {
        // Of what was taken in: where the method itself has the call.
        let mut at = at;
        while let (true, Some(caller)) = (at.0 > 0, &self.g.parts[at.0].caller) {
            at = (self.g.parts[at.0].parent, caller.at - 1);
        }
        let bytecode = &jvm.methods[self.g.parts[0].method as usize].bytecode;
        self.bytecode.push(bytecode[at.1 as usize]);
        self.code.push(ins);
    }

    fn push(&mut self, jvm: &Jvm, at: (usize, u32), n: N) {
        let ins = match self.g.number(n) {
            Some(v) => Ins::Const(v),
            None => Ins::Local(self.local(n) as u16),
        };
        self.write(jvm, at, ins);
    }

    fn from(&mut self, n: N) -> From {
        self.g.number(n).map_or_else(|| From::Local(self.local(n)), From::Const)
    }

    fn exit(&mut self, e: &Exit) -> u32 {
        let mut frames = vec![];
        for f in &e.frames {
            let values = f.values.iter().map(|n| self.from(*n)).collect();
            frames.push(ReadyFrame { method: f.method, at: f.at, values, monitor: f.monitor.map(|n| self.from(n)) });
        }
        self.exits.push(Ready(frames));
        self.exits.len() as u32 - 1
    }

    /// The loads, stores and fences of a block in the order that is drawn, each with what it needs calculated before it.
    fn body(&mut self, jvm: &Jvm, draw: &mut Draw, b: B) {
        let g = self.g;
        if g.is_art {
            return self.body_for_android(jvm, draw, b);
        }
        let here: BTreeSet<N> = self.placed.block.iter().filter(|p| *p.1 == b).map(|p| *p.0).collect();
        let acts = |n: &N| matches!(g.nodes[*n].op, Op::Load(..) | Op::Store(..) | Op::Wide(_) | Op::Free | Op::Own(_));
        let left: Vec<N> = here.iter().copied().filter(|n| acts(n)).collect();
        // What has to be done before each.
        let mut needs: BTreeMap<N, BTreeSet<N>> = BTreeMap::new();
        // Of those, what its values come from.
        let mut values: BTreeMap<N, BTreeSet<N>> = BTreeMap::new();
        for &n in &left {
            let (mut all, mut seen, mut to_do) = (BTreeSet::new(), BTreeSet::new(), vec![n]);
            while let Some(m) = to_do.pop() {
                let node = &g.nodes[m];
                for of in node.of.iter().chain(&node.behind).filter(|x| here.contains(x)) {
                    if acts(of) {
                        all.insert(*of);
                    } else if matches!(g.nodes[*of].op, Op::Pure(_)) && seen.insert(*of) {
                        to_do.push(*of);
                    }
                }
            }
            values.insert(n, all.clone());
            all.extend(g.nodes[n].states.iter().filter(|x| here.contains(x) && acts(x)));
            needs.entry(n).or_default().extend(all);
        }
        // Behind a lock's exit stays all but loads from the heap. The numbers are in the program's order.
        let stays = |n: &N| match g.nodes[*n].op {
            Op::Store(..) | Op::Wide(_) | Op::Free => true,
            Op::Load(_, s) => g.changes_native(s, Ins::Leave),
            _ => false,
        };
        for &n in left.iter().filter(|n| stays(n)) {
            let exits = left.iter().filter(|m| **m < n && g.nodes[**m].op == Op::Free);
            needs.get_mut(&n).expect("it acts here").extend(exits);
        }
        // A load comes before the next that writes what it reads.
        for &n in &left {
            let Op::Load(_, s) = g.nodes[n].op else { continue };
            for u in self.placed.users.get(&g.nodes[n].states[0]).into_iter().flatten() {
                let User::Node(w) = u else { continue };
                let writes = match g.nodes[*w].op {
                    Op::Store(..) => g.writes_over(*w, s, g.nodes[n].states[0]),
                    Op::Wide(_) => s.is_held(),
                    _ => false,
                };
                if writes && here.contains(w) {
                    needs.get_mut(w).expect("it acts here").insert(n);
                }
            }
        }
        let mut others = needs.clone();
        if g.by_statements {
            self.in_statements(&left, &[], &mut needs);
        }
        self.without_other_elements(b, &left, &mut others);
        for (n, all) in values {
            needs.get_mut(&n).expect("it acts here").extend(&all);
            others.get_mut(&n).expect("it acts here").extend(&all);
        }
        let copies_only = &*jvm.architecture == "s390x" && !g.by_statements;
        let vectors = match &*jvm.architecture {
            "riscv64" => vec![],
            _ => self.vectors(&left, &others, copies_only),
        };
        if !vectors.is_empty() {
            needs = others;
            if g.by_statements {
                self.in_statements(&left, &vectors, &mut needs);
            }
        }
        let barrier = self.barrier_of_new(jvm, b);
        if barrier.is_some() {
            let made = |n: &&N| {
                matches!(g.nodes[**n].op, Op::Store(..)) && g.is_of_its_objects_making(**n, &self.placed.users)
            };
            let before: BTreeSet<N> = left.iter().filter(made).copied().collect();
            for &n in left.iter().filter(|n| !before.contains(n) && !matches!(g.nodes[**n].op, Op::Load(..))) {
                needs.get_mut(&n).expect("it acts here").insert(BARRIER);
            }
            needs.insert(BARRIER, before);
        }
        // Each is an instruction, for one access or for several.
        let mut left: Vec<Vec<N>> = {
            let is_in_one = |n: &N| vectors.iter().any(|v| v.contains(n));
            let alone = left.iter().copied().filter(|n| !is_in_one(n)).map(|n| vec![n]);
            alone.chain(vectors.iter().cloned()).chain(barrier.map(|_| vec![BARRIER])).collect()
        };
        left.sort_by_key(|v| v.iter().min().copied());
        let mut done = BTreeSet::new();
        while !left.is_empty() {
            let mut ready: Vec<&Vec<N>> = left.iter().filter(|v| is_ready(v, &needs, &done)).collect();
            if g.by_statements {
                // First of all what needs no more loads: these come where they are asked for.
                ready.sort_by_key(|v| matches!(g.nodes[v[0]].op, Op::Load(..)));
            }
            // What has no instruction is nothing to choose, nor are fences: nothing that isn't done can pass them.
            // When its own object is made nobody can see.
            let wide =
                ready.iter().position(|v| v[0] == BARRIER || matches!(g.nodes[v[0]].op, Op::Wide(_) | Op::Own(_)));
            let i = wide.unwrap_or_else(|| {
                draw.pick(About::Next, ready.len(), || {
                    let name = |v: &[N]| match v {
                        [n] => g.named(jvm, *n),
                        _ => format!("{} for {} elements", g.named(jvm, v[0]), v.len()),
                    };
                    ready.iter().map(|v| name(v)).collect::<Vec<_>>().join(" or ")
                })
            });
            let these = (*ready.get(i).expect("something is always ready")).clone();
            match these[..] {
                [BARRIER] => self.write(jvm, barrier.expect("it is there"), Ins::StoreFence(Stays::Stores)),
                [n] => self.does(jvm, b, n),
                _ => self.does_vector(jvm, b, &these),
            }
            left.retain(|v| *v != these);
            done.extend(these);
        }
    }

    /// By statements the stores stay in their order, no load goes up past one, and none past a lock's exit. A vector is where
    /// the first of its accesses was.
    fn in_statements(&self, left: &[N], vectors: &[Vec<N>], needs: &mut BTreeMap<N, BTreeSet<N>>) {
        let first = |n: N| vectors.iter().find(|v| v.contains(&n)).map_or(n, |v| *v.iter().min().expect("two or more"));
        let first: BTreeMap<N, N> = left.iter().map(|n| (*n, first(*n))).collect();
        let stays: Vec<N> =
            left.iter().copied().filter(|n| matches!(self.g.nodes[*n].op, Op::Store(..) | Op::Free)).collect();
        for &n in left {
            let before = stays.iter().filter(|m| first[*m] < first[&n]);
            needs.get_mut(&n).expect("it acts here").extend(before);
        }
    }

    /// Where the block before has made an object that other threads can come by, C2 has a barrier of stores behind the
    /// allocation, which the stores of the object's making are part of. On x86 and s390x that is nothing. There is none if the
    /// constructor ends in one of its own. Simple: any such constructor in the method counts, and an object that is only
    /// handed to a call counts as one that stays.
    fn barrier_of_new(&self, jvm: &Jvm, b: B) -> Option<(usize, u32)> {
        let g = self.g;
        if g.by_statements || matches!(&*jvm.architecture, "amd64" | "i386" | "s390x") {
            return None;
        }
        // `Object`'s constructor asks whether the class has a finalizer: the stores come behind that.
        let asks = |b: B| matches!(g.blocks[b].end, End::Branch(Ins::Unless(Check::NotFinalized, _), ..));
        let [mut before] = g.blocks[b].before[..] else { return None };
        while asks(before) {
            let [earlier] = g.blocks[before].before[..] else { return None };
            before = earlier;
        }
        if asks(b) {
            return None;
        }
        let End::Call(Ins::New(_) | Ins::NewArray(_), ..) = g.blocks[before].end else { return None };
        let is_it = |n: &N| g.nodes[*n].op == Op::Result && g.nodes[*n].block == before;
        let is_final = |n: &N| g.nodes[*n].op == Op::Wide(Some(Ins::StoreFence(Stays::Final)));
        let is_there = |n: &N| self.placed.block.contains_key(n);
        let is_seen = |n: N| match g.nodes[n].op {
            Op::Store(..) => g.nodes[n].of[g.places(n)..].iter().any(is_it),
            _ => false,
        };
        let is_returned = |b: &B| matches!(&g.blocks[*b].end, End::Return(_, of) if of.iter().any(is_it));
        let seen =
            (0..g.nodes.len()).any(|n| is_there(&n) && is_seen(n)) || self.placed.tree.order.iter().any(is_returned);
        (seen && !self.placed.block.keys().any(is_final)).then_some(g.blocks[before].at)
    }

    /// Where several turns of a loop have become one, C2 makes vector instructions of their accesses to an array: of the same
    /// instruction in each turn, if their elements are neighbours and none needs another. The lowest element first.
    /// `copies_only`: so it is on s390x (`s390.ad`), where a vector is one register of 8 bytes, and C2 has no instruction that
    /// calculates with several numbers in it.
    fn vectors(&self, left: &[N], needs: &BTreeMap<N, BTreeSet<N>>, copies_only: bool) -> Vec<Vec<N>> {
        let g = self.g;
        let mut all: BTreeMap<_, Vec<N>> = BTreeMap::new();
        let accesses = || left.iter().copied().filter(|n| of_array(g, *n).is_some());
        // An access has no check of its own to choose about if another's stands for it. Then it goes as those of its array do.
        let is_chosen = |n: &N| g.vectors.contains(&g.nodes[*n].at);
        let arrays: BTreeSet<N> = accesses().filter(is_chosen).map(|n| g.nodes[n].of[0]).collect();
        let goes_along =
            |n: &N| !g.by_statements && arrays.contains(&g.nodes[*n].of[0]) && !g.alone.contains(&g.nodes[*n].at);
        for n in accesses().filter(|n| is_chosen(n) || goes_along(n)) {
            all.entry((g.nodes[n].at, g.nodes[n].of[0])).or_default().push(n);
        }
        let mut vectors: Vec<Vec<N>> = vec![];
        for mut v in all.into_values() {
            let from = |n: &N| g.how_far(&g.nodes[v[0]].of, &g.nodes[*n].of);
            let Some(mut places) = v.iter().map(|n| from(n).map(|i| (i, *n))).collect::<Option<Vec<_>>>() else {
                continue;
            };
            places.sort();
            let size = crate::compiler::rewrite::element(match g.nodes[v[0]].op {
                Op::Load(ins, _) | Op::Store(ins, _) => ins,
                _ => unreachable!("an access"),
            });
            let each = size.expect("an access").0;
            let bytes = v.len() * each.size() as usize;
            // C2 packs only numbers: a reference has barriers of its own to go through.
            let is_number = !matches!(each, Element::Reference | Element::Any);
            let fits = is_number && v.len().is_power_of_two() && (8..=64).contains(&bytes) && v.len() > 1;
            if g.by_statements {
                let elements = packed::elements(each.size() as u64);
                let is_whole = |c: &&[(i32, N)]| c.len() == elements && c.windows(2).all(|p| p[0].0 + 1 == p[1].0);
                vectors.extend(places.chunks(elements).filter(is_whole).map(|c| c.iter().map(|p| p.1).collect()));
                continue;
            }
            if copies_only {
                let elements = 8 / each.size() as usize;
                let is_whole = |c: &&[(i32, N)]| c.len() == elements && c.windows(2).all(|p| p[0].0 + 1 == p[1].0);
                let whole = places.chunks(elements).filter(|_| is_number && elements > 1).filter(is_whole);
                vectors.extend(whole.map(|c| c.iter().map(|p| p.1).collect()));
                continue;
            }
            if fits && places.windows(2).all(|p| p[0].0 + 1 == p[1].0) {
                v = places.into_iter().map(|p| p.1).collect();
                vectors.push(v);
            }
        }
        if copies_only {
            let stored = |v: &Vec<N>| -> Vec<N> {
                let value = |n: &N| matches!(g.nodes[*n].op, Op::Store(..)).then(|| g.nodes[*n].of[g.places(*n)]);
                v.iter().filter_map(value).collect()
            };
            let all: Vec<Vec<N>> = vectors.iter().map(stored).collect();
            let is_one = |v: &[N]| !v.is_empty() && v.iter().all(|n| *n == v[0]);
            let kept: Vec<bool> = (0..vectors.len())
                .map(|i| is_one(&all[i]) || vectors.contains(&all[i]) || all.contains(&vectors[i]))
                .collect();
            let mut kept = kept.iter();
            vectors.retain(|_| *kept.next().expect("one for each"));
        }
        // One goes after the other if there is a way at all. If not, the last isn't one.
        loop {
            let mut ordered = None;
            if g.by_statements && !vectors.is_empty() {
                self.in_statements(left, &vectors, ordered.insert(needs.clone()));
            }
            let needs = ordered.as_ref().unwrap_or(needs);
            let mut units: Vec<Vec<N>> =
                left.iter().filter(|n| !vectors.iter().any(|v| v.contains(n))).map(|n| vec![*n]).collect();
            units.extend(vectors.iter().cloned());
            let mut done = BTreeSet::new();
            while let Some(i) = units.iter().position(|v| is_ready(v, needs, &done)) {
                done.extend(units.remove(i));
            }
            if units.is_empty() {
                return vectors;
            }
            let i = vectors.iter().rposition(|v| units.contains(v)).expect("each alone goes in the program's order");
            vectors.remove(i);
        }
    }

    /// What each needs if two accesses to different elements of an array don't hold each other.
    fn without_other_elements(&self, b: B, left: &[N], needs: &mut BTreeMap<N, BTreeSet<N>>) {
        let g = self.g;
        let here: BTreeSet<N> = left.iter().copied().collect();
        let of_array = |n: N| of_array(g, n);
        let are_apart =
            |n: N, m: N| g.by_statements && g.are_asked_apart(&self.placed.tree, b, g.nodes[n].of[0], g.nodes[m].of[0]);
        let are_others = |n: N, m: N| g.are_others(n, m) || are_apart(n, m);
        // By `Unsafe` it may be any of the elements.
        let may_be_any = |n: N| {
            matches!(
                g.nodes[n].op,
                Op::Load(Ins::GetAt(..), Slice { place: Place::Array(_), .. })
                    | Op::Store(Ins::PutAt(..), Slice { place: Place::Array(_), .. })
            )
        };
        for &n in left {
            let node = &g.nodes[n];
            let states = match node.op {
                Op::Load(..) | Op::Store(..) if of_array(n).is_some() || may_be_any(n) => &node.states[..1],
                Op::Wide(_) => &node.states[..],
                _ => continue,
            };
            let writes = !matches!(node.op, Op::Load(..));
            // What stands before it in its place's order, back to the block's beginning or to what is wide.
            for &(mut state) in states {
                loop {
                    let slice = of_array(state).filter(|_| here.contains(&state));
                    let holds = |m: N| of_array(n).is_none() || !are_others(n, m);
                    let all = needs.get_mut(&n).expect("it acts here");
                    if writes {
                        let reads = self.placed.users.get(&state).into_iter().flatten().filter_map(|u| match u {
                            User::Node(l) if matches!(g.nodes[*l].op, Op::Load(..)) && here.contains(l) => Some(*l),
                            _ => None,
                        });
                        let of_it = |l: &N| of_array(n).is_none() || of_array(*l) == of_array(n);
                        let holds = |l: &N| of_array(*l).is_some() && of_it(l) && holds(*l) || may_be_any(*l);
                        all.extend(reads.filter(|l| *l != n && holds(l)));
                    }
                    if may_be_any(state) && here.contains(&state) {
                        all.insert(state);
                        state = g.nodes[state].states[0];
                        continue;
                    }
                    if slice.is_none() {
                        break;
                    }
                    if holds(state) {
                        all.insert(state);
                    } else {
                        all.remove(&state);
                    }
                    state = g.nodes[state].states[0];
                    if here.contains(&state) && of_array(state).is_none() {
                        all.insert(state);
                    }
                }
            }
        }
        // A load no longer comes before a store of another element.
        for &n in left.iter().filter(|n| matches!(g.nodes[**n].op, Op::Store(..)) && of_array(**n).is_some()) {
            let is_other = |m: &N| of_array(*m) == of_array(n) && are_others(n, *m) && !g.nodes[n].of.contains(m);
            needs.get_mut(&n).expect("it acts here").retain(|m| !is_other(m));
        }
    }

    /// One instruction for several accesses: the array, the lowest number, and what is stored.
    fn does_vector(&mut self, jvm: &Jvm, b: B, all: &[N]) {
        let g = self.g;
        let first = &g.nodes[all[0]];
        self.calculates(jvm, b, &first.of[..2]);
        let values: Vec<N> = all.iter().flat_map(|n| &g.nodes[*n].of[2..]).copied().collect();
        self.calculates(jvm, b, &values);
        for n in first.of[..2].iter().chain(&values) {
            self.push(jvm, first.at, *n);
        }
        match first.op {
            Op::Store(Ins::PutElement(e), _) => self.write(jvm, first.at, Ins::PutVector(e, all.len() as u8)),
            Op::Load(Ins::GetElement(e), _) => {
                self.write(jvm, first.at, Ins::GetVector(e, all.len() as u8));
                for n in all.iter().rev() {
                    let to = self.local(*n) as u16;
                    self.write(jvm, first.at, if e.wide() > 0 { Ins::SetLocalWide(to) } else { Ins::SetLocal(to) });
                }
            }
            _ => unreachable!("an access to an array"),
        }
    }

    /// Calculates what is still missing of these values.
    fn calculates(&mut self, jvm: &Jvm, b: B, of: &[N]) {
        for &n in of {
            let node = &self.g.nodes[n];
            if matches!(node.op, Op::Pure(_)) && self.placed.block.get(&n) == Some(&b) && !self.locals.contains_key(&n)
            {
                self.does(jvm, b, n);
            }
        }
    }

    fn does(&mut self, jvm: &Jvm, b: B, n: N) {
        let node = &self.g.nodes[n];
        if let Op::Own(c) = node.op {
            self.write(jvm, node.at, Ins::Own(c));
            let to = self.local(n) as u16;
            self.write(jvm, node.at, Ins::SetLocal(to));
        }
        let (ins, of) = match node.op {
            Op::Wide(Some(Ins::Leave)) => return,
            // A volatile load that nobody takes the value of is gone, and its barrier isn't.
            Op::Wide(None)
                if !self.g.by_statements
                    && self.g.loads.get(&n).is_some_and(|l| !self.placed.block.contains_key(l)) =>
            {
                (if jvm.full_barriers == FullBarriers::BeforeLoads { Ins::Fence } else { Ins::LoadFence }, &node.of[..])
            }
            Op::Free => (Ins::Leave, &node.of[..1]),
            Op::Pure(ins) | Op::Load(ins, _) | Op::Store(ins, _) | Op::Wide(Some(ins)) => (ins, &node.of[..]),
            _ => return,
        };
        self.calculates(jvm, b, of);
        for of in of {
            self.push(jvm, node.at, *of);
        }
        self.write(jvm, node.at, ins);
        let wide = match node.op {
            Op::Pure(ins) => Thread::calculates(ins).is_some_and(|c| c.1),
            // One slot, whatever it is.
            Op::Load(Ins::GetAt(..), _) => false,
            Op::Load(ins, _) => crate::compiler::rewrite::element(ins).expect("a load").0.wide() > 0,
            _ => return,
        };
        let to = self.local(n) as u16;
        self.write(jvm, node.at, if wide { Ins::SetLocalWide(to) } else { Ins::SetLocal(to) });
    }

    /// A block's end. The jumps have the numbers of blocks until all is written.
    fn end(&mut self, jvm: &mut Jvm, b: B, next: Option<B>) {
        let g = self.g;
        let block = &g.blocks[b];
        let at = block.at;
        // What the end takes, and what others need that come after it.
        let here: Vec<N> = self.placed.block.iter().filter(|p| *p.1 == b).map(|p| *p.0).collect();
        self.calculates(jvm, b, &here);
        match &block.end {
            End::None => {}
            End::Goto(to) => {
                let is_joined = |(n, node): (N, &crate::compiler::graph::Node)| {
                    let is =
                        matches!(node.op, Op::Phi(None)) && node.block == *to && self.placed.block.contains_key(&n);
                    let from = if is { node.from.iter().position(|f| *f == b) } else { None };
                    from.map(|f| (n, node.of[f])).filter(|(n, of)| n != of)
                };
                let joined: Vec<(N, N)> = g.nodes.iter().enumerate().filter_map(is_joined).collect();
                joined.iter().for_each(|j| self.push(jvm, at, j.1));
                for (n, _) in joined.iter().rev() {
                    let to = self.local(*n) as u16;
                    self.write(jvm, at, Ins::SetLocal(to));
                }
                self.goes(jvm, at, *to, next);
            }
            End::Branch(ins, of, yes, no) => {
                of.iter().for_each(|n| self.push(jvm, at, *n));
                let to = *yes as u32;
                let ins = match *ins {
                    Ins::If(c, _) => Ins::If(c, to),
                    Ins::IfTwo(c, _) => Ins::IfTwo(c, to),
                    Ins::Unless(c, _) => Ins::Unless(c, to),
                    i => i,
                };
                self.write(jvm, at, ins);
                self.goes(jvm, at, *no, next);
            }
            End::Switch(of, other, cases) => {
                of.iter().for_each(|n| self.push(jvm, at, *n));
                let cases = cases.iter().map(|c| (c.0, c.1 as u32)).collect();
                jvm.switches.push(Switch { other: *other as u32, cases });
                self.write(jvm, at, Ins::Switch(jvm.switches.len() as u32 - 1));
            }
            End::Call(ins, of, gives, to, e) => {
                of.iter().for_each(|n| self.push(jvm, at, *n));
                let result = |n: &N| g.nodes[*n].op == Op::Result && g.nodes[*n].block == b;
                let result = self.placed.block.keys().copied().find(result);
                let unused = match *ins {
                    Ins::Call(m) if result.is_none() && jvm.quirks.contains(&Quirk::C2UnusedAdd) => {
                        graph::exchange_for(jvm, m, true)
                    }
                    _ => None,
                };
                if g.bare.contains(&b) {
                    self.bare.insert(self.code.len() as u32);
                }
                self.write(jvm, at, unused.map_or(*ins, Ins::Call));
                let exit = self.exit(e);
                self.thrown.insert(self.code.len() as u32, exit);
                if !e.again.is_empty() {
                    self.waiting.push((self.code.len() as u32, at, e.clone()));
                }
                match result {
                    Some(n) => {
                        let to = self.local(n) as u16;
                        self.write(jvm, at, if *gives > 1 { Ins::SetLocalWide(to) } else { Ins::SetLocal(to) });
                    }
                    None if *gives > 0 => self.write(jvm, at, Ins::Pop(*gives)),
                    None => {}
                }
                self.goes(jvm, at, *to, next);
            }
            End::Return(ins, of) => {
                of.iter().for_each(|n| self.push(jvm, at, *n));
                self.write(jvm, at, *ins);
            }
            End::Leaves(e) => {
                let here = e.frames.last().zip(e.why);
                self.uncompiled.extend(here.map(|(f, why)| Uncompiled { method: f.method, at: f.at, why }));
                for n in &e.again {
                    self.push(jvm, at, *n);
                    self.write(jvm, at, Ins::Enter);
                }
                let exit = self.exit(e);
                self.write(jvm, at, Ins::Trap(exit));
            }
        }
    }

    /// What a call threw goes on in the interpreter, which lets go of the monitors that it finds held. Those that were left
    /// out are taken before that. Gives where that begins, for each such call, and the ways out behind it.
    fn takes_monitors(&mut self, jvm: &Jvm) -> (BTreeMap<u32, u32>, BTreeSet<u32>) {
        let (mut takes, mut rethrows) = (BTreeMap::new(), BTreeSet::new());
        for (behind, at, e) in std::mem::take(&mut self.waiting) {
            takes.insert(behind, self.code.len() as u32);
            let thrown = self.count as u16;
            self.count += 1;
            self.write(jvm, at, Ins::SetLocal(thrown));
            for n in &e.again {
                self.push(jvm, at, *n);
                self.write(jvm, at, Ins::Enter);
            }
            self.write(jvm, at, Ins::Local(thrown));
            let exit = self.exit(&e);
            rethrows.insert(exit);
            self.write(jvm, at, Ins::Trap(exit));
        }
        (takes, rethrows)
    }

    fn goes(&mut self, jvm: &Jvm, at: (usize, u32), to: B, next: Option<B>) {
        if next != Some(to) {
            self.write(jvm, at, Ins::Goto(to as u32));
        }
    }
}

/// Leaves out a full barrier where another comes before the next volatile load, with no branch between. Behind a
/// volatile store that is right, as only volatile loads have to stay behind that. A full fence of the program's (if `all`)
/// goes too, and then the plain loads between the two aren't held. Ahead of a monitor it stays: C2 looks for the lock, but
/// comes to the branch on its outcome first, as the code of 21 and 25 shows.
fn leaves_out_fences(code: &mut [Ins], switches: &[Switch], all: bool) {
    // How many ways lead to each.
    let mut ways = vec![0; code.len() + 1];
    for (i, ins) in code.iter().enumerate() {
        match *ins {
            Ins::Goto(to) => ways[to as usize] += 1,
            Ins::If(_, to) | Ins::IfTwo(_, to) | Ins::Unless(_, to) => {
                ways[to as usize] += 1;
                ways[i + 1] += 1;
            }
            Ins::Switch(s) => {
                let s = &switches[s as usize];
                s.cases.iter().map(|c| c.1).chain([s.other]).for_each(|to| ways[to as usize] += 1);
            }
            Ins::Return | Ins::ReturnValue | Ins::ReturnWide | Ins::ReturnCut(_) | Ins::Trap(_) => {}
            _ => ways[i + 1] += 1,
        }
    }
    let another_comes = |code: &[Ins], from: usize| {
        let mut i = from + 1;
        // More than there are: round and round.
        for _ in 0..code.len() {
            if ways[i] != 1 {
                return false;
            }
            match code[i] {
                Ins::Fence | Ins::PutStatic(_, Order::Volatile, _) | Ins::PutField(_, Order::Volatile, _) => {
                    return true
                }
                Ins::Goto(to) => i = to as usize,
                Ins::GetStatic(_, Order::Plain, _)
                | Ins::GetField(_, Order::Plain, _)
                | Ins::PutStatic(..)
                | Ins::PutField(..)
                | Ins::GetElement(_)
                | Ins::PutElement(_)
                | Ins::StoreFence(_)
                | Ins::Const(_)
                | Ins::Local(_)
                | Ins::LocalWide(_)
                | Ins::SetLocal(_)
                | Ins::SetLocalWide(_)
                | Ins::Pop(_)
                | Ins::Length
                | Ins::InstanceOf(_)
                | Ins::AreOfValues
                | Ins::Own(_) => i += 1,
                ins if Thread::calculates(ins).is_some() => i += 1,
                _ => return false,
            }
        }
        false
    };
    for i in 0..code.len() {
        let without = match code[i] {
            Ins::PutStatic(f, Order::Volatile, e) => Ins::PutStatic(f, Order::AcquireRelease, e),
            Ins::PutField(f, Order::Volatile, e) => Ins::PutField(f, Order::AcquireRelease, e),
            Ins::Fence if all => Ins::Pop(0),
            _ => continue,
        };
        if another_comes(code, i) {
            code[i] = without;
        }
    }
}

/// The number that these choices are taken by.
fn number_of(choices: &[Choice]) -> Result<u64, Stop> {
    let (mut number, mut unit) = (0, Some(1u64));
    for c in choices {
        // What comes when a number is used up is always the first.
        if c.taken > 0 {
            let part = unit.and_then(|u: u64| u.checked_mul(c.taken as u64)?.checked_add(number));
            let Some(n) = part else { return stop("a compile with too many choices for one number") };
            number = n;
        }
        unit = unit.and_then(|u| u.checked_mul(c.of as u64));
    }
    Ok(number)
}

impl Jvm {
    /// Compiles a method, or one of its loops by the instruction that it begins with, with these choices. From now on
    /// whoever calls it runs that code; who is in the loop can go over to it.
    pub fn compile(&mut self, memory: &Memory, method: u32, entry: u32, number: u64) -> Result<u32, Stop> {
        self.compiled_by(memory, method, entry, Draw::new(number))
    }

    /// For tests of the compiler: gives a method the instructions that it has once each of them was run, as far as its classes
    /// are loaded. They then count as initialized without having been, so nothing should run after this.
    #[doc(hidden)]
    pub fn resolve_ahead(&mut self, method: u32) -> Result<(), Stop> {
        self.can_compile(method, 0)?;
        for at in 0..self.methods[method as usize].code.len() {
            let Ins::Find(r) = self.methods[method as usize].code[at] else { continue };
            while let Ok(found) = self.find(r, 0, method) {
                match found {
                    Found::Init(c) => self.classes[c as usize].init = Init::Done,
                    Found::Keep(ins) => {
                        self.methods[method as usize].code[at] = ins;
                        break;
                    }
                    _ => break,
                }
            }
        }
        Ok(())
    }

    /// Whether there is anything to compile, whose instructions are then there.
    fn can_compile(&mut self, method: u32, entry: u32) -> Result<(), Stop> {
        let Some(m) = self.methods.get(method as usize) else { return stop("a compile of a method that isn't there") };
        // One without a library, or an abstract one, can have an instruction all the same, which throws.
        let has_none = m.flags & (NATIVE | ABSTRACT) != 0;
        if m.member.is_none()
            || has_none
            || self.compiled.contains_key(&method)
            || self.native(&m.name.clone()).is_some()
        {
            return stop(format!("{} has no bytecode to compile", self.methods[method as usize].name));
        }
        if self.methods[method as usize].code.is_empty() {
            self.translate(method)?;
        }
        if self.methods[method as usize].bytecode.is_empty() {
            return stop(format!("{} has no bytecode to compile", self.methods[method as usize].name));
        }
        if entry as usize >= self.methods[method as usize].code.len() {
            return stop("a compile from an instruction that isn't there");
        }
        Ok(())
    }

    /// From now on this is what callers of the method run, or who goes over.
    fn is_compiled(&mut self, code: Method, how: Compiled) -> u32 {
        let id = self.methods.len() as u32;
        self.methods.push(code);
        self.versions.insert((how.of, how.entry), id);
        self.compiled.insert(id, how);
        id
    }

    fn compiled_by(&mut self, memory: &Memory, method: u32, entry: u32, draw: Draw) -> Result<u32, Stop> {
        self.can_compile(method, entry)?;
        let (mut g, mut draw) = Graph::of(self, memory, method, entry, draw)?;
        // Those that come later only add to it, and that can take long.
        number_of(&draw.choices)?;
        g.rewrite(self, &mut draw)?;
        let placed = Placed::of(&g, self, &mut draw)?;
        let order = placed.tree.order.clone();
        let count = self.methods[method as usize].locals;
        let (locals, begins) = (BTreeMap::new(), BTreeMap::new());
        let (code, bytecode, exits, thrown) = Default::default();
        let mut w = Writer {
            g: &g,
            placed,
            code,
            bytecode,
            locals,
            count,
            begins,
            exits,
            thrown,
            waiting: vec![],
            uncompiled: BTreeSet::new(),
            bare: BTreeSet::new(),
        };
        let first_switch = self.switches.len();
        for (i, &b) in order.iter().enumerate() {
            w.begins.insert(b, w.code.len() as u32);
            w.body(self, &mut draw, b);
            w.end(self, b, order.get(i + 1).copied());
        }
        let (takes, rethrows) = w.takes_monitors(self);
        let Writer { mut code, bytecode, count, begins, exits, thrown, uncompiled, bare, .. } = w;
        let place = |to: &mut u32| *to = begins[&(*to as usize)];
        for i in &mut code {
            if let Ins::If(_, to) | Ins::IfTwo(_, to) | Ins::Goto(to) | Ins::Unless(_, to) = i {
                place(to);
            }
        }
        for s in &mut self.switches[first_switch..] {
            place(&mut s.other);
            s.cases.iter_mut().for_each(|c| place(&mut c.1));
        }
        if self.full_barriers == FullBarriers::Last && !g.by_statements {
            leaves_out_fences(&mut code, &self.switches, self.quirks.contains(&Quirk::C2FirstFence));
        }
        if count > u16::MAX as u32 {
            return stop("a compile with too many values");
        }
        let own = &self.methods[method as usize];
        let arguments = if entry == 0 { own.arguments } else { own.locals };
        let new = Method { code, bytecode, arguments, locals: count, handlers: vec![], ..own.clone() };
        let choices = draw.choices;
        let number = number_of(&choices)?;
        let is_scoped = g.parts.iter().any(|p| self.is_scoped(p.method));
        let how = Compiled {
            of: method,
            entry,
            is_quick: false,
            number,
            choices,
            exits,
            thrown,
            takes,
            rethrows,
            uncompiled,
            gone: false,
            is_scoped,
            sites: g.sites,
            bare,
        };
        Ok(self.is_compiled(new, how))
    }

    /// Whose frames this one is, the outermost first, with the instruction that each is in: of compiled code that is in a call,
    /// also those of the methods that were taken in.
    pub(crate) fn frames_in(&self, method: u32, at: u32) -> impl DoubleEndedIterator<Item = (u32, u32)> + '_ {
        let of = self.compiled.get(&method);
        let ready = of.and_then(|c| c.thrown.get(&(at + 1)).map(|e| &c.exits[*e as usize].0));
        let ready = ready.filter(|r| r.len() > 1);
        let own = ready.is_none().then_some((method, at));
        ready.into_iter().flatten().map(|f| (f.method, f.at.saturating_sub(1))).chain(own)
    }

    /// Whether it touches the memory of a session that can be closed: the JVM looks for its frames.
    pub(crate) fn is_scoped(&self, method: u32) -> bool {
        self.member_of(&self.methods[method as usize]).is_some_and(|m| m.scoped)
    }

    /// Whether this is compiled code that has taken such a method in.
    pub(crate) fn is_scoped_code(&self, method: u32) -> bool {
        self.compiled.get(&method).is_some_and(|c| c.is_scoped)
    }

    /// The frames that compiled code stands for where a call returns to.
    pub(crate) fn taken_in_at(&self, method: u32, at: u32) -> Option<&Ready> {
        let c = self.compiled.get(&method)?;
        c.thrown.get(&at).map(|e| &c.exits[*e as usize])
    }

    /// Where the interpreter goes on, if compiled code leaves from here.
    pub(crate) fn way_out(&self, method: u32, at: u32) -> Option<&Ready> {
        let c = self.compiled.get(&method)?;
        let mut code = self.methods[method as usize].code[at as usize..].iter();
        code.find_map(|i| if let Ins::Trap(e) = i { Some(&c.exits[*e as usize]) } else { None })
    }

    /// Throws a method's compiled code away. False: there is none.
    pub fn discard(&mut self, method: u32) -> bool {
        let there = self.versions.len();
        let all = self.compiled.values_mut().filter(|c| c.of == method);
        all.for_each(|c| c.gone = true);
        self.versions.retain(|v, _| v.0 != method);
        there > self.versions.len()
    }

    /// Throws away the compiled code that takes this call site's target for a constant. False: there is none.
    pub(crate) fn discard_for(&mut self, site: i64) -> bool {
        let of: BTreeSet<u32> = self.compiled.iter().filter(|c| c.1.sites.contains(&site)).map(|c| *c.0).collect();
        let was_kept = of.iter().any(|id| !self.compiled[id].gone);
        of.iter().for_each(|id| self.compiled.get_mut(id).expect("seen").gone = true);
        self.versions.retain(|_, id| !of.contains(id));
        was_kept
    }

    /// Whether it is code that was thrown away because a site that it took for a constant was set.
    pub(crate) fn is_outdated(&self, method: u32) -> bool {
        self.compiled.get(&method).is_some_and(|c| c.gone && !c.sites.is_empty())
    }

    /// Their numbers are those below this.
    pub fn count_of_methods(&self) -> u32 {
        self.methods.len() as u32
    }

    /// Whether the method has been called, and has bytecode of its own.
    pub fn has_run(&self, method: u32) -> bool {
        self.methods.get(method as usize).is_some_and(|m| m.member.is_some() && !m.code.is_empty())
            && !self.compiled.contains_key(&method)
    }

    /// A method's number, by its name as in `Main.run(I)V`.
    pub fn method_named(&self, name: &str) -> Option<u32> {
        self.method_names.get(name).copied()
    }

    pub fn name_of(&self, method: u32) -> Option<String> {
        self.methods.get(method as usize).map(|m| m.name.to_string())
    }

    pub fn compiled_of(&self, method: u32) -> impl Iterator<Item = (u32, &Compiled)> {
        self.compiled.iter().filter(move |c| c.1.of == method).map(|c| (*c.0, c.1))
    }

    /// All that was compiled, by its number as a method: with the compiler's name, and whether it is the code that
    /// runs when its method is called or its loop is reached.
    pub fn all_compiled(&self) -> impl Iterator<Item = (u32, &Compiled, &'static str, bool)> {
        self.compiled.iter().map(|(id, c)| {
            let by = match (self.flavour, c.is_quick) {
                (crate::jvm::flavour::Flavour::OpenJ9, _) => "the JIT",
                (crate::jvm::flavour::Flavour::Art, _) => "ART's compiler",
                (_, true) => "C1",
                (_, false) => "C2",
            };
            (*id, c, by, self.versions.get(&(c.of, c.entry)) == Some(id))
        })
    }

    /// How many methods have compiled code that isn't thrown away, and how many have been called at all.
    pub fn compiled_count(&self) -> (usize, usize) {
        let compiled: BTreeSet<u32> = self.compiled.values().filter(|c| !c.gone).map(|c| c.of).collect();
        let is_called =
            |(id, m): &(u32, &Method)| !m.code.is_empty() && m.member.is_some() && !self.compiled.contains_key(id);
        (compiled.len(), (0..).zip(self.methods.iter()).filter(is_called).count())
    }

    /// Its instructions, one in a line.
    pub fn disassemble(&self, method: u32) -> Vec<String> {
        let shown = |i: &Ins| match *i {
            Ins::Switch(s) => format!("{:?}", self.switches[s as usize]),
            i => self.named(i),
        };
        let bare = self.compiled.get(&method).map(|c| &c.bare);
        let is_bare = |at: usize| bare.is_some_and(|b| b.contains(&(at as u32)));
        let all = self.methods[method as usize].code.iter().enumerate();
        all.map(|(at, i)| shown(i) + if is_bare(at) { " without a barrier" } else { "" }).collect()
    }

    /// The number that takes these ways: `way` is asked at each choice, in their order; what it gives past the last way
    /// counts as the last.
    pub fn number_for(
        &self,
        memory: &Memory,
        method: u32,
        entry: u32,
        mut way: impl FnMut(&Choice) -> u32,
    ) -> Result<u64, Stop> {
        let mut own = self.clone();
        let mut taken: Vec<u32> = vec![];
        loop {
            let id = own.compiled_by(memory, method, entry, Draw::taking(taken.clone()))?;
            let of = &own.compiled[&id];
            // A way that was taken changes which choices come after it, so go up to the first that isn't the first way.
            let asked = taken.len();
            for c in &of.choices[asked.min(of.choices.len())..] {
                taken.push(way(c).min(c.of - 1));
                if taken.last() != Some(&0) {
                    break;
                }
            }
            if taken.len() == asked || taken[asked..].iter().all(|t| *t == 0) {
                return Ok(of.number);
            }
        }
    }

    /// The numbers with which this method gives different code: each of the choices that `free` lets go through all that
    /// it can be, the others at their first. An error if there are more than `most`.
    pub fn compile_variants(
        &self,
        memory: &Memory,
        method: u32,
        entry: u32,
        free: impl Fn(&Choice) -> bool,
        most: usize,
    ) -> Result<Vec<u64>, Stop> {
        let mut own = self.clone();
        let (mut seen, mut out, mut taken) = (BTreeSet::new(), vec![], vec![]);
        for _ in 0..most * 50 {
            let id = own.compiled_by(memory, method, entry, Draw::taking(std::mem::take(&mut taken)))?;
            let of = &own.compiled[&id];
            if seen.insert((own.disassemble(id), format!("{:?}", of.exits))) {
                out.push(of.number);
            }
            if out.len() > most {
                break;
            }
            // The next: the last that can go on does, and those after it begin anew.
            taken = of.choices.iter().map(|c| c.taken).collect();
            loop {
                let Some(t) = taken.pop() else { return Ok(out) };
                let c = &of.choices[taken.len()];
                if free(c) && t + 1 < c.of {
                    taken.push(t + 1);
                    break;
                }
            }
        }
        stop(format!("{} can be compiled in too many ways", self.methods[method as usize].name))
    }
}

impl Thread {
    /// What runs the method that it is in. A native one counts as its caller's: those that load or store are made a part of
    /// that.
    pub fn runs(&self, jvm: &Jvm) -> Runs {
        // OpenJ9's compiler has the JDK's own ways to a field or an element (a `VarHandle`, `Unsafe`, the atomic
        // classes) as instructions in the method that calls them. Here they stay calls, and count as their caller's.
        let within = crate::compiler::j9::WITHIN;
        let is_openj9 = jvm.flavour == crate::jvm::flavour::Flavour::OpenJ9;
        let is_own = |f: &&Frame| {
            let m = &jvm.methods[f.method as usize];
            let is_within = is_openj9 && within.iter().any(|w| m.name.starts_with(w));
            m.member.is_some() && !m.bytecode.is_empty() && !is_within
        };
        match self.frames.iter().rev().find(is_own).and_then(|f| jvm.compiled.get(&f.method)) {
            Some(c) if c.is_quick => Runs::Quick,
            Some(_) => Runs::Compiled,
            None => Runs::Interpreter,
        }
    }

    /// If it stands where a loop begins that was compiled, that code.
    pub fn can_go_over(&self, jvm: &Jvm) -> Option<u32> {
        let f = self.frames.last()?;
        let to = *jvm.versions.get(&(f.method, f.at))?;
        let empty = self.slots.len() == f.base as usize + jvm.methods[f.method as usize].locals as usize;
        (empty && self.is_between()).then_some(to)
    }

    pub fn goes_over(&mut self, jvm: &Jvm) -> bool {
        let Some(to) = self.can_go_over(jvm) else { return false };
        let f = self.frames.last_mut().expect("it stands in it");
        (f.method, f.at) = (to, 0);
        let base = f.base as usize;
        self.slots.fill_up(base + jvm.methods[to as usize].locals as usize);
        true
    }

    /// Whether the innermost frame is one of compiled code whose call threw something.
    pub(crate) fn throws_in_compiled(&self, jvm: &Jvm) -> Option<u32> {
        let f = self.frames.last()?;
        jvm.compiled.get(&f.method)?.thrown.get(&f.at).copied()
    }

    /// Leaves compiled code: its frame becomes those of the interpreter.
    pub(crate) fn leaves(&mut self, jvm: &Jvm, exit: u32) -> Result<(), Trouble> {
        let Some(f) = self.frames.pop() else { return stop("a way out of no frame")? };
        let Some(ready) = jvm.compiled.get(&f.method).and_then(|c| c.exits.get(exit as usize)) else {
            return stop("a way out of what isn't compiled")?;
        };
        let base = f.base as usize;
        let value = |t: &Thread, from: &From| match *from {
            From::Const(v) => (v, Default::default()),
            From::Local(i) => (t.slots[base + i as usize], t.slots.known_at(base + i as usize)),
        };
        let mut slots = vec![];
        let mut frames = vec![];
        for (i, r) in ready.0.iter().enumerate() {
            let own = Frame { method: r.method, at: r.at, base: (base + slots.len()) as u32, ..f };
            slots.extend(r.values.iter().map(|v| value(self, v)));
            let monitor = r.monitor.as_ref().map_or(0, |m| value(self, m).0);
            frames.push(if i == 0 { own } else { Frame { monitor, fences: false, ..own } });
        }
        self.slots.truncate(base);
        slots.into_iter().for_each(|(v, k)| self.slots.put(v, k));
        for f in frames {
            let below = self.below(jvm, f.base as usize);
            self.frames.push(Frame { below, ..f });
        }
        Ok(())
    }

    /// Whether the check that compiled code makes holds, of the operands on top.
    pub(crate) fn checks(&self, jvm: &Jvm, c: Check) -> Result<bool, Trouble> {
        let top = |n: usize| self.slots[self.slots.len() - 1 - n];
        Ok(match c {
            Check::NotNull => top(0) != 0,
            Check::NotNegative => top(0) >= 0,
            // A long's second slot is on top.
            Check::NotZero(wide) => top(wide as usize) != 0,
            Check::Index => (0..jvm.length(top(1))?).contains(&top(0)),
            Check::Is(k) => top(0) == 0 || jvm.is_a(jvm.object(top(0))?.class, k),
            Check::Takes => jvm.takes(top(1), top(0))?,
            Check::Has(selector, m) => jvm.virtual_method(top(0), selector)? == m,
            Check::NotFinalized => !jvm.class_of(top(0))?.finalizes,
            Check::HasIdentity => top(0) == 0 || !jvm.is_of_values(jvm.object(top(0))?.class),
            Check::Kept => {
                let f = self.frames.last().expect("a frame");
                jvm.compiled.get(&f.method).is_none_or(|c| !c.gone)
            }
        })
    }
}
