//! Graphs of blocks: what comes before what on every way, and the loops.

use crate::guest::{stop, Stop};
use std::collections::BTreeSet;

pub(crate) type B = usize;

pub(crate) struct Tree {
    /// Those that can be come to, each after those before it but for the way back in a loop.
    pub order: Vec<B>,
    /// Of each, the last block that every way to it goes through; of the first, itself.
    above: Vec<B>,
    depth: Vec<u32>,
    /// The first block of each, and all of them.
    pub loops: Vec<(B, BTreeSet<B>)>,
    /// How many loops it is in.
    pub turns: Vec<u32>,
}

impl Tree {
    /// `next`: of each block, those that can come right after it. The first is number 0.
    pub fn of(next: &[Vec<B>]) -> Result<Tree, Stop> {
        let n = next.len();
        let (mut order, mut seen, mut to_do) = (vec![], vec![false; n], vec![(0, 0)]);
        seen[0] = true;
        while let Some((b, i)) = to_do.pop() {
            match next[b].get(i) {
                None => order.push(b),
                Some(&s) => {
                    to_do.push((b, i + 1));
                    if !std::mem::replace(&mut seen[s], true) {
                        to_do.push((s, 0));
                    }
                }
            }
        }
        order.reverse();
        let mut place = vec![usize::MAX; n];
        order.iter().enumerate().for_each(|(i, b)| place[*b] = i);
        let mut before = vec![vec![]; n];
        for b in &order {
            next[*b].iter().for_each(|s| before[*s].push(*b));
        }
        // Cooper, Harvey and Kennedy: "A simple, fast dominance algorithm".
        let mut above = vec![usize::MAX; n];
        above[0] = 0;
        let mut changes = true;
        while std::mem::take(&mut changes) {
            for &b in &order[1..] {
                let mut new = usize::MAX;
                for &p in before[b].iter().filter(|p| above[**p] != usize::MAX) {
                    if new == usize::MAX {
                        new = p;
                        continue;
                    }
                    let mut o = p;
                    while new != o {
                        while place[new] > place[o] {
                            new = above[new];
                        }
                        while place[o] > place[new] {
                            o = above[o];
                        }
                    }
                }
                changes |= std::mem::replace(&mut above[b], new) != new;
            }
        }
        let mut depth = vec![0; n];
        order[1..].iter().for_each(|b| depth[*b] = depth[above[*b]] + 1);
        let mut tree = Tree { order, above, depth, loops: vec![], turns: vec![0; n] };
        for &h in &tree.order {
            let back: Vec<_> = before[h].iter().copied().filter(|p| place[*p] >= place[h]).collect();
            if back.is_empty() {
                continue;
            }
            if back.iter().any(|b| !tree.is_above(h, *b)) {
                return stop("a loop that is entered in two places isn't compiled");
            }
            let (mut all, mut to_do) = (BTreeSet::from([h]), back);
            while let Some(b) = to_do.pop() {
                if all.insert(b) {
                    to_do.extend(&before[b]);
                }
            }
            tree.loops.push((h, all));
        }
        for (_, all) in &tree.loops {
            all.iter().for_each(|b| tree.turns[*b] += 1);
        }
        Ok(tree)
    }

    /// Whether every way to `b` goes through `a`.
    pub fn is_above(&self, a: B, mut b: B) -> bool {
        while self.depth[b] > self.depth[a] {
            b = self.above[b];
        }
        a == b
    }

    pub fn above(&self, b: B) -> B {
        self.above[b]
    }

    /// The last block that every way to either goes through.
    pub fn common(&self, mut a: B, mut b: B) -> B {
        while a != b {
            if self.depth[a] >= self.depth[b] {
                a = self.above[a];
            } else {
                b = self.above[b];
            }
        }
        a
    }

    /// Of two on one way, the later.
    pub fn later(&self, a: B, b: B) -> B {
        if self.depth[a] >= self.depth[b] {
            a
        } else {
            b
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_loop_in_a_loop_with_a_way_out_of_both() {
        // 0 -> 1; 1 -> 2 or 5; 2 -> 3; 3 -> 2, 4 or 5; 4 -> 1.
        let t = Tree::of(&[vec![1], vec![2, 5], vec![3], vec![2, 4, 5], vec![1], vec![], vec![5]]).unwrap();
        assert_eq!(t.order.len(), 6);
        assert_eq!(t.loops, [(1, [1, 2, 3, 4].into()), (2, [2, 3].into())]);
        assert_eq!(t.turns[..6], [0, 1, 2, 2, 1, 0]);
        assert_eq!((t.above(5), t.common(4, 5), t.later(1, 3)), (1, 1, 3));
        assert!(t.is_above(2, 4) && !t.is_above(4, 2));
        assert!(Tree::of(&[vec![1, 2], vec![2], vec![1]]).is_err());
    }
}
