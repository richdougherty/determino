//! Two regions of one monitor that OpenJ9's compiler makes one. Between them there can be branches: then each way that
//! leaves the stretch between them lets the monitor go, and each way that comes into it from elsewhere takes it.
//!
//! OpenJ9 has a pass for this at its levels hot and above. It runs only if a method with a monitor was taken in, and joins
//! only regions that are synchronized methods. A `synchronized` block stays as it is. A monitor that is held already is taken
//! no second time by the same pass. It doesn't see that two monitors of one class are the same, as it loads the `Class`
//! object for each.
//!
//! Simple: a call between two regions keeps them apart. OpenJ9 can look into it, and joins them if it finds nothing there
//! that forbids it.

use crate::compiler::anywhere::HEAP;
use crate::compiler::flow::{Tree, B};
use crate::compiler::graph::{About, Block, Draw, End, Graph, Op, Slice, N};
use crate::jvm::{Check, Ins, Jvm};
use crate::memory::hotspot::Stays;
use std::collections::{BTreeMap, BTreeSet};

/// What becomes one region: where it is let go before the stretch and taken behind it, and the edges where that is made up for.
struct Joined {
    enter: N,
    leaves: Vec<N>,
    out: Vec<(B, B)>,
    into: Vec<(B, B)>,
}

impl Graph<'_> {
    /// The monitor of a synchronized method that was taken in, and not of a block.
    fn is_a_methods(&self, n: N) -> bool {
        let (part, at) = self.nodes[n].at;
        !matches!(self.parts[part].code[at as usize], Ins::Enter | Ins::Leave)
    }

    pub(super) fn took_in_a_monitor(&self) -> bool {
        self.parts[1..].iter().any(|p| p.monitor.is_some() || p.code.contains(&Ins::Enter))
    }

    /// Whether this is an object of `Class`.
    pub(super) fn is_a_class(&self, jvm: &Jvm, on: N) -> bool {
        let Op::Const(v) = self.nodes[on].op else { return false };
        jvm.classes.iter().any(|c| c.mirror == v)
    }

    /// A slice that all which is wide has to do with, and its place among all.
    fn shared_slice(&self) -> Option<usize> {
        self.slices.iter().position(|s| s.own == 0)
    }

    /// The state in this place that a node finds, if it is one that makes a state of its own.
    fn state_before(&self, n: N, place: usize) -> Option<N> {
        match self.nodes[n].op {
            Op::Wide(_) => self.nodes[n].states.get(place).copied(),
            _ => self.before_store(n, self.slices[place]),
        }
    }

    /// All that is wide in a block, in its order.
    fn wide_in(&self, b: B, place: usize) -> Vec<N> {
        let its = |n: N| self.nodes[n].block == b;
        let all: Vec<N> =
            (0..self.nodes.len()).filter(|n| its(*n) && matches!(self.nodes[*n].op, Op::Wide(_))).collect();
        let mut before: Vec<(usize, N)> = all
            .iter()
            .map(|n| {
                let (mut n, mut count) = (*n, 0);
                while let Some(s) = self.state_before(n, place).filter(|s| its(*s)) {
                    count += matches!(self.nodes[s].op, Op::Wide(_)) as usize;
                    n = s;
                }
                count
            })
            .zip(all.iter().copied())
            .collect();
        before.sort();
        before.into_iter().map(|w| w.1).collect()
    }

    /// A barrier of the program's can be between two regions: it stays.
    fn is_a_fence(&self, n: N) -> bool {
        let Op::Wide(Some(ins)) = self.nodes[n].op else { return false };
        matches!(ins, Ins::Fence | Ins::LoadFence | Ins::StoreFence(Stays::All | Stays::Stores))
    }

    fn is_a_leave(&self, n: N, on: N) -> bool {
        self.nodes[n].op == Op::Wide(Some(Ins::Leave)) && self.nodes[n].of[0] == on && self.is_a_methods(n)
    }

    /// Whether an access in this block that isn't plain stands behind the first and before the second, where they are given.
    fn has_ordered_access(&self, b: B, behind: Option<N>, before: Option<N>) -> bool {
        let comes_after = |n: N, w: N, place: usize| {
            let mut s = self.nodes[n].states[0];
            while s != w {
                match self.state_before(s, place).filter(|_| self.nodes[s].block == b) {
                    Some(next) => s = next,
                    None => return false,
                }
            }
            true
        };
        (0..self.nodes.len()).filter(|n| self.nodes[*n].block == b).any(|n| match self.nodes[n].op {
            Op::Load(_, s) | Op::Store(_, s) if s.own == 0 && !self.is_plain(n) => {
                let place = self.slices.binary_search(&s).expect("all slices are known");
                behind.is_none_or(|w| comes_after(n, w, place)) && !before.is_some_and(|w| comes_after(n, w, place))
            }
            _ => false,
        })
    }

    /// The regions that can be one with that which begins here.
    fn can_join(&self, enter: N, tree: &Tree) -> Option<Joined> {
        let place = self.shared_slice()?;
        let (on, last) = (self.nodes[enter].of[0], self.nodes[enter].block);
        let wide = |b: B| self.wide_in(b, place);
        let loops = |b: B| -> Vec<B> { tree.loops.iter().filter(|l| l.1.contains(&b)).map(|l| l.0).collect() };
        let is_first = |b: B| tree.loops.iter().any(|l| l.0 == b);
        let before: Vec<N> = wide(last).into_iter().take_while(|n| *n != enter).collect();
        if let Some(i) = before.iter().rposition(|n| !self.is_a_fence(*n)) {
            // Both in one block.
            let leave = before[i];
            let may = self.is_a_leave(leave, on) && !self.has_ordered_access(last, Some(leave), Some(enter));
            return may.then(|| Joined { enter, leaves: vec![leave], out: vec![], into: vec![] });
        }
        if is_first(last) || self.has_ordered_access(last, None, Some(enter)) {
            return None;
        }
        // Back from there, until a block that lets it go or that nothing can be joined over.
        let (mut leaves, mut clear, mut others) = (BTreeMap::new(), BTreeSet::new(), BTreeSet::new());
        let mut to_do = self.blocks[last].before.clone();
        while let Some(b) = to_do.pop() {
            if leaves.contains_key(&b) || clear.contains(&b) || others.contains(&b) {
                continue;
            }
            let is_call = matches!(self.blocks[b].end, End::Call(..));
            let wide = wide(b).into_iter().rfind(|n| !self.is_a_fence(*n));
            let may = !is_call && loops(b) == loops(last);
            match wide {
                Some(l) if may && self.is_a_leave(l, on) && !self.has_ordered_access(b, Some(l), None) => {
                    leaves.insert(b, l);
                }
                None if may && !is_first(b) && !self.has_ordered_access(b, None, None) => {
                    clear.insert(b);
                    to_do.extend(&self.blocks[b].before);
                }
                _ => {
                    others.insert(b);
                }
            }
        }
        // What lies between them comes behind one of the first, but not by way of a loop's next turn.
        let (mut behind, mut to_do) = (BTreeSet::new(), leaves.keys().copied().collect::<Vec<_>>());
        while let Some(b) = to_do.pop() {
            for next in self.blocks[b].end.next() {
                if !tree.is_above(next, b) && behind.insert(next) {
                    to_do.push(next);
                }
            }
        }
        if leaves.is_empty() || others.iter().chain(leaves.keys()).any(|b| behind.contains(b)) {
            return None;
        }
        clear.retain(|b| behind.contains(b));
        let within = |b: &B| clear.contains(b) || leaves.contains_key(b);
        let (mut out, mut into) = (vec![], vec![]);
        for b in clear.iter().chain(leaves.keys()) {
            out.extend(
                self.blocks[*b].end.next().into_iter().filter(|n| *n != last && !clear.contains(n)).map(|n| (*b, n)),
            );
        }
        for b in clear.iter().chain([&last]) {
            into.extend(self.blocks[*b].before.iter().filter(|p| !within(p)).map(|p| (*p, *b)));
        }
        let mut all: Vec<_> = out.iter().chain(&into).collect();
        all.sort();
        all.dedup();
        // Two ways of one branch to the same block.
        if all.len() != out.len() + into.len() || !into.iter().all(|e| tree.is_above(self.nodes[on].block, e.0)) {
            return None;
        }
        // Of an object that the compiler knows, only regions with nothing but checks between them. Which method it has
        // is known as well.
        let only_checks = || {
            let is_check = |b: &B| match &self.blocks[*b].end {
                End::Goto(_) => true,
                End::Branch(Ins::Unless(c, _), ..) => !matches!(c, Check::Is(_) | Check::Takes | Check::Kept),
                _ => false,
            };
            into.is_empty() && leaves.len() == 1 && clear.iter().chain(leaves.keys()).all(is_check)
        };
        let is_known = matches!(self.nodes[on].op, Op::Const(_));
        (!is_known || only_checks()).then(|| Joined { enter, leaves: leaves.into_values().collect(), out, into })
    }

    /// Joins two regions, or more that lead to the same one.
    pub(super) fn regions_join(&mut self, jvm: &Jvm, draw: &mut Draw, refused: &mut BTreeSet<(N, N)>) -> bool {
        if !self.took_in_a_monitor() {
            return false;
        }
        let Ok(tree) = self.tree() else { return false };
        let there: BTreeSet<B> = self.blocks_there().into_iter().collect();
        let enters: Vec<N> = self.locks.keys().copied().collect();
        for n in enters {
            let is_there = self.nodes[n].op == Op::Wide(Some(Ins::Enter)) && there.contains(&self.nodes[n].block);
            if !is_there || !self.is_a_methods(n) || self.is_a_class(jvm, self.nodes[n].of[0]) {
                continue;
            }
            let Some(joined) = self.can_join(n, &tree) else { continue };
            if !refused.insert((n, joined.leaves[0])) {
                continue;
            }
            let what = || format!("{} with the one before", self.named(jvm, n));
            if draw.pick(About::Lock, 2, what) == 0 {
                self.join_regions(joined);
                return true;
            }
        }
        false
    }

    fn join_regions(&mut self, joined: Joined) {
        let Joined { enter, leaves, out, into } = joined;
        let on = self.nodes[enter].of[0];
        let (at_enter, at_leave) = (self.nodes[enter].at, self.nodes[leaves[0]].at);
        self.goes_away(enter);
        leaves.iter().for_each(|l| self.goes_away(*l));
        let (goes, held) = self.locks.remove(&enter).expect("it is there");
        let firsts: Vec<N> =
            self.locks.iter().filter(|x| x.1 .0.iter().any(|l| leaves.contains(l))).map(|x| *x.0).collect();
        let mut new = vec![];
        for (from, to) in out {
            let b = self.on_the_way(from, to);
            let l = self.node(Op::Wide(Some(Ins::Leave)), vec![on], b, at_leave);
            self.node(Op::Free, vec![on, l], b, at_leave);
            new.push(l);
        }
        for f in &firsts {
            let of_first = &mut self.locks.get_mut(f).expect("it is there").0;
            of_first.retain(|l| !leaves.contains(l));
            of_first.extend(goes.iter().chain(&new));
        }
        for (from, to) in into {
            let b = self.on_the_way(from, to);
            let e = self.node(Op::Wide(Some(Ins::Enter)), vec![on], b, at_enter);
            self.locks.insert(e, (goes.clone(), held.clone()));
            new.push(e);
        }
        // Whoever held the second's lock holds that of the first, or of one of them: it is the same object's.
        let ends = self.blocks.iter_mut().filter_map(|b| b.end.exit_mut());
        let all = self.locks.values_mut().map(|l| &mut l.1).chain(ends.map(|e| &mut e.locks));
        all.flatten().filter(|x| **x == enter).for_each(|x| *x = firsts[0]);
        self.finds_states_again(&new);
    }

    /// A new block between two.
    fn on_the_way(&mut self, from: B, to: B) -> B {
        let new = self.blocks.len();
        let at = self.blocks[from].at;
        self.blocks.push(Block { end: End::Goto(to), before: vec![from], states: vec![], at });
        self.blocks[from].end.leads(to, new);
        self.apart.insert(new);
        self.blocks[to].before.iter_mut().filter(|p| **p == from).for_each(|p| *p = new);
        let joins = self.nodes.iter_mut().filter(|n| n.block == to).flat_map(|n| &mut n.from);
        joins.filter(|f| **f == from).for_each(|f| *f = new);
        new
    }

    /// Each of these is wide and alone in its block, and nobody knows of it yet. What takes a state that was made before
    /// it, and comes behind it, takes its own.
    fn finds_states_again(&mut self, new: &[N]) {
        let mut behind: BTreeSet<B> = new.iter().map(|n| self.nodes[*n].block).collect();
        let mut to_do: Vec<B> = behind.iter().copied().collect();
        while let Some(b) = to_do.pop() {
            to_do.extend(self.blocks[b].end.next().into_iter().filter(|n| behind.insert(*n)));
        }
        let start = self.node(Op::Start, vec![], 0, (0, 0));
        for n in new {
            self.nodes[*n].states = vec![start; self.slices.len()];
        }
        let old = self.nodes.len();
        for (place, slice) in self.slices.clone().into_iter().enumerate().filter(|s| s.1.own == 0) {
            let mut finder = Finder { slice, start, at_first: BTreeMap::new(), at_last: self.last_states(place) };
            for n in new {
                self.nodes[*n].states[place] = finder.at_first(self, self.nodes[*n].block);
            }
            for n in (0..old).filter(|n| !new.contains(n)) {
                let b = self.nodes[n].block;
                match self.nodes[n].op {
                    Op::Phi(Some(s)) if s == slice => {
                        for i in 0..self.nodes[n].of.len() {
                            let from = self.nodes[n].from[i];
                            if behind.contains(&from) {
                                self.nodes[n].of[i] = finder.at_last(self, from);
                            }
                        }
                    }
                    Op::Load(_, s) | Op::Store(_, s) if behind.contains(&b) => {
                        let which = if s == slice { 0 } else { 1 };
                        let found = self.nodes[n].states.get(which).filter(|_| s == slice || slice == HEAP);
                        if found.is_some_and(|f| self.nodes[*f].block != b) {
                            self.nodes[n].states[which] = finder.at_first(self, b);
                        }
                    }
                    Op::Wide(_) if behind.contains(&b) && self.nodes[self.nodes[n].states[place]].block != b => {
                        self.nodes[n].states[place] = finder.at_first(self, b);
                    }
                    _ => {}
                }
            }
            for b in &behind {
                if self.blocks[*b].states.get(place).is_some_and(|s| self.nodes[*s].block != *b) {
                    self.blocks[*b].states[place] = finder.at_first(self, *b);
                }
            }
        }
    }

    /// Of each block that makes a state in this place, the last.
    fn last_states(&self, place: usize) -> BTreeMap<B, N> {
        let slice = self.slices[place];
        let makes = |n: &N| match self.nodes[*n].op {
            Op::Wide(_) => true,
            Op::Phi(Some(s)) => s == slice,
            Op::Store(..) => self.before_store(*n, slice).is_some(),
            _ => false,
        };
        let all: Vec<N> = (0..self.nodes.len()).filter(makes).collect();
        // The states that another of the same block is made of.
        let block = |n: N| self.nodes[n].block;
        let is_within = |n: &N| self.state_before(*n, place).filter(|s| block(*s) == block(*n));
        let within: BTreeSet<N> = all.iter().filter_map(is_within).collect();
        let mut last = BTreeMap::new();
        // One that joins others is a block's first.
        let (joins, others): (Vec<N>, Vec<N>) = all.into_iter().partition(|n| matches!(self.nodes[*n].op, Op::Phi(_)));
        for n in joins.into_iter().chain(others) {
            if !within.contains(&n) {
                last.insert(block(n), n);
            }
        }
        // A call makes all of them, at the end.
        for (n, node) in self.nodes.iter().enumerate().filter(|n| n.1.op == Op::After) {
            last.insert(node.block, n);
        }
        last
    }
}

/// Which state of a slice each block begins and ends with.
struct Finder {
    slice: Slice,
    start: N,
    at_first: BTreeMap<B, N>,
    at_last: BTreeMap<B, N>,
}

impl Finder {
    fn at_last(&mut self, g: &mut Graph, b: B) -> N {
        match self.at_last.get(&b) {
            Some(n) => *n,
            None => self.at_first(g, b),
        }
    }

    fn at_first(&mut self, g: &mut Graph, b: B) -> N {
        if let Some(n) = self.at_first.get(&b) {
            return *n;
        }
        let is_there = |n: &N| g.nodes[*n].block == b && g.nodes[*n].op == Op::Phi(Some(self.slice));
        let is_joined = (0..g.nodes.len()).find(is_there);
        let n = match (is_joined, &*g.blocks[b].before) {
            (Some(n), _) => n,
            (_, []) => self.start,
            (_, &[one]) => self.at_last(g, one),
            _ => {
                let p = g.node(Op::Phi(Some(self.slice)), vec![], b, (0, 0));
                // Before the others, as a loop comes back to it.
                self.at_first.insert(b, p);
                for from in g.blocks[b].before.clone() {
                    let n = self.at_last(g, from);
                    g.nodes[p].of.push(n);
                    g.nodes[p].from.push(from);
                }
                p
            }
        };
        self.at_first.insert(b, n);
        n
    }
}
