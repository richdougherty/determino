//! Two long lists in pieces that copies share until one of them changes a piece, and of which whole pieces can be let go: what a
//! heap needs to say what is at each place ([`Numbers`]), and what each of its objects is ([`Numbered`]). An entry is found by
//! its number as quickly as in a vector, or nearly.

use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;

/// So many numbers are in a piece of [`Numbers`].
pub const PIECE: usize = 512;

/// A list of numbers of which neighbours are mostly the same.
#[derive(Clone, Default, Debug)]
pub struct Numbers {
    /// Behind the end the last has zeros. Neighbours that are one number all through are one piece in memory, mostly.
    pieces: Vec<Arc<[u32; PIECE]>>,
    len: usize,
}

impl Numbers {
    #[inline]
    pub fn len(&self) -> usize {
        self.len
    }

    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    /// 0 past the end, too.
    #[inline]
    pub fn get(&self, i: usize) -> u32 {
        self.pieces.get(i / PIECE).map_or(0, |p| p[i % PIECE])
    }

    /// So many more of this one at the end.
    #[inline]
    pub fn extend(&mut self, count: usize, n: u32) {
        let from = self.len;
        self.len += count;
        if self.len > self.pieces.len() * PIECE {
            self.grows();
        }
        if n != 0 {
            self.set(from, self.len, n);
        }
    }

    #[cold]
    fn grows(&mut self) {
        self.pieces.resize(self.len.div_ceil(PIECE), Arc::new([0; PIECE]));
    }

    /// Makes those from there up to there this one.
    #[inline]
    pub fn set(&mut self, from: usize, to: usize, n: u32) {
        let (mut at, mut whole) = (from, None);
        while at < to {
            let (piece, end) = (&mut self.pieces[at / PIECE], to.min((at / PIECE + 1) * PIECE));
            if end - at == PIECE {
                *piece = whole.get_or_insert_with(|| Arc::new([n; PIECE])).clone();
            } else {
                Arc::make_mut(piece)[at % PIECE..(end - 1) % PIECE + 1].fill(n);
            }
            at = end;
        }
    }

    /// The runs of whole pieces that have this number all through: where each begins and where it ends.
    pub fn pieces_of(&self, n: u32) -> impl Iterator<Item = (usize, usize)> + '_ {
        let mut p = 0;
        // Neighbours are the same piece often, and then what is known of one is known of the next.
        let mut last: Option<(&Arc<_>, bool)> = None;
        let mut is = move |p: usize| {
            let piece = &self.pieces[p];
            let all = match last {
                Some((l, all)) if Arc::ptr_eq(l, piece) => all,
                _ => piece.iter().all(|m| *m == n),
            };
            last = Some((piece, all));
            all
        };
        let end = self.len / PIECE;
        std::iter::from_fn(move || {
            let from = (p..end).find(|p| is(*p))?;
            p = (from..end).find(|p| !is(*p)).unwrap_or(end);
            Some((from * PIECE, p * PIECE))
        })
    }

    /// Whole pieces that have this number all through become one piece in memory.
    pub fn joins(&mut self, n: u32) {
        let mut first: Option<Arc<_>> = None;
        for piece in &mut self.pieces[..self.len / PIECE] {
            match &first {
                Some(f) if Arc::ptr_eq(f, piece) => {}
                _ if piece.iter().any(|m| *m != n) => {}
                Some(f) => *piece = f.clone(),
                None => first = Some(piece.clone()),
            }
        }
    }

    /// How many pieces it has in memory.
    pub fn in_memory(&self) -> usize {
        self.pieces.iter().map(Arc::as_ptr).collect::<BTreeSet<_>>().len()
    }

    /// The runs of the same number: where each begins, where it ends, and the number.
    pub fn runs(&self) -> impl Iterator<Item = (usize, usize, u32)> + '_ {
        let mut at = 0;
        std::iter::from_fn(move || {
            let (from, n) = (at, (at < self.len).then(|| self.get(at))?);
            // A piece with nothing else in it, and all that are the same piece in memory.
            let mut whole: Option<&Arc<[u32; PIECE]>> = None;
            while at < self.len && self.get(at) == n {
                let piece = &self.pieces[at / PIECE];
                let is_known = whole.is_some_and(|w| Arc::ptr_eq(w, piece));
                if at % PIECE == 0 && (is_known || piece.iter().all(|m| *m == n)) {
                    (at, whole) = (at + PIECE, Some(piece));
                } else {
                    at += 1;
                }
            }
            at = at.min(self.len);
            Some((from, at, n))
        })
    }
}

impl PartialEq for Numbers {
    fn eq(&self, other: &Numbers) -> bool {
        let is_same = |(a, b)| Arc::ptr_eq(a, b) || a == b;
        self.len == other.len && self.pieces.iter().zip(&other.pieces).all(is_same)
    }
}

impl Eq for Numbers {}

/// By its runs: how long each is, and of which number.
impl Serialize for Numbers {
    fn serialize<S: Serializer>(&self, to: S) -> Result<S::Ok, S::Error> {
        to.collect_seq(self.runs().map(|(from, end, n)| (end - from, n)))
    }
}

impl<'d> Deserialize<'d> for Numbers {
    fn deserialize<D: Deserializer<'d>>(from: D) -> Result<Numbers, D::Error> {
        let mut all = Numbers::default();
        Vec::<(usize, u32)>::deserialize(from)?.into_iter().for_each(|(count, n)| all.extend(count, n));
        Ok(all)
    }
}

/// So many entries are in a piece of a [`Numbered`].
const ENTRIES: usize = 256;

type Entries<T> = Arc<[Option<T>; ENTRIES]>;

/// Things that are numbered as they come, from 0. Some have gone since, and their numbers aren't used again.
#[derive(Clone, Debug)]
pub struct Numbered<T: Clone> {
    /// None: all of it has gone.
    pieces: Vec<Option<Entries<T>>>,
    len: usize,
}

impl<T: Clone> Default for Numbered<T> {
    fn default() -> Numbered<T> {
        Numbered { pieces: vec![], len: 0 }
    }
}

fn nothing<T>() -> Entries<T> {
    Arc::new([const { None }; ENTRIES])
}

impl<T: Clone> Numbered<T> {
    /// How many there have been: the number of the next.
    #[inline]
    pub fn len(&self) -> usize {
        self.len
    }

    pub fn is_empty(&self) -> bool {
        self.len == 0
    }

    #[inline]
    pub fn push(&mut self, t: T) {
        self.adds(Some(t));
    }

    #[inline]
    fn adds(&mut self, t: Option<T>) {
        if self.len == self.pieces.len() * ENTRIES {
            self.pieces.push(None);
        }
        if t.is_some() {
            let piece = self.pieces[self.len / ENTRIES].get_or_insert_with(nothing);
            Arc::make_mut(piece)[self.len % ENTRIES] = t;
        }
        self.len += 1;
    }

    /// None: there was none yet, or it has gone.
    #[inline]
    pub fn get(&self, n: usize) -> Option<&T> {
        self.pieces.get(n / ENTRIES)?.as_ref()?[n % ENTRIES].as_ref()
    }

    pub fn get_mut(&mut self, n: usize) -> Option<&mut T> {
        self.get(n)?;
        Arc::make_mut(self.pieces[n / ENTRIES].as_mut()?)[n % ENTRIES].as_mut()
    }

    /// Those that are still there of these numbers, each with its own.
    pub fn range(&self, from: usize, to: usize) -> impl Iterator<Item = (usize, &T)> {
        let pieces = from / ENTRIES..to.div_ceil(ENTRIES).min(self.pieces.len());
        let all = pieces.filter_map(|p| Some((p, self.pieces[p].as_ref()?)));
        let all = all.flat_map(|(p, all)| (p * ENTRIES..).zip(all.iter()));
        all.filter_map(move |(n, t)| (from..to).contains(&n).then_some((n, t.as_ref()?)))
    }

    pub fn iter(&self) -> impl Iterator<Item = &T> {
        self.range(0, self.len()).map(|(_, t)| t)
    }

    /// Lets go of those that this isn't true of.
    pub fn retain(&mut self, mut stays: impl FnMut(usize, &T) -> bool) {
        for p in 0..self.pieces.len() {
            let Some(all) = &self.pieces[p] else { continue };
            let there = (p * ENTRIES..).zip(all.iter()).filter_map(|(n, t)| Some((n, t.as_ref()?)));
            let (mut goes, mut left) = (vec![], 0);
            there.for_each(|(n, t)| if stays(n, t) { left += 1 } else { goes.push(n % ENTRIES) });
            if left == 0 {
                self.pieces[p] = None;
            } else if !goes.is_empty() {
                let all = Arc::make_mut(self.pieces[p].as_mut().expect("just now"));
                goes.into_iter().for_each(|i| all[i] = None);
            }
        }
    }
}

impl<T: Clone + PartialEq> PartialEq for Numbered<T> {
    fn eq(&self, other: &Numbered<T>) -> bool {
        let is_same = |(a, b): (&Option<Entries<T>>, &Option<Entries<T>>)| match (a, b) {
            (Some(a), Some(b)) => Arc::ptr_eq(a, b) || a == b,
            _ => a.as_ref().or(b.as_ref()).is_none_or(|all| all.iter().all(|t| t.is_none())),
        };
        self.len == other.len && self.pieces.iter().zip(&other.pieces).all(is_same)
    }
}

impl<T: Clone + Eq> Eq for Numbered<T> {}

/// Each under its number. The last one is there though it has gone: it says how many there were.
impl<T: Clone + Serialize> Serialize for Numbered<T> {
    fn serialize<S: Serializer>(&self, to: S) -> Result<S::Ok, S::Error> {
        let last = self.len().checked_sub(1).filter(|n| self.get(*n).is_none()).map(|n| (n, None));
        to.collect_map(self.range(0, self.len()).map(|(n, t)| (n, Some(t))).chain(last))
    }
}

impl<'d, T: Clone + Deserialize<'d>> Deserialize<'d> for Numbered<T> {
    fn deserialize<D: Deserializer<'d>>(from: D) -> Result<Numbered<T>, D::Error> {
        let mut all = Numbered::default();
        for (n, t) in BTreeMap::<usize, Option<T>>::deserialize(from)? {
            (all.len()..n).for_each(|_| all.adds(None));
            all.adds(t);
        }
        Ok(all)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A row of numbers that is easy to repeat.
    fn numbers(seed: u64) -> impl FnMut(u64) -> usize {
        let mut seed = seed;
        move |most| {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            ((seed >> 33) % most) as usize
        }
    }

    #[test]
    fn numbers_are_what_a_vector_has_and_a_copy_keeps_its_own() {
        let (mut all, mut plain, mut next) = (Numbers::default(), Vec::<u32>::new(), numbers(3));
        let mut copies = vec![];
        for round in 0..600 {
            let count = [0, 1, 3, PIECE - 1, PIECE, PIECE + 1, 3 * PIECE, next(700)][next(8)];
            all.extend(count, round);
            plain.resize(plain.len() + count, round);
            if round % 3 == 0 && !plain.is_empty() {
                let from = next(plain.len() as u64);
                let to = from + next((plain.len() - from) as u64 + 1);
                all.set(from, to, 0);
                plain[from..to].fill(0);
            }
            if round % 100 == 50 {
                copies.push((all.clone(), plain.clone()));
            }
            if round % 50 == 0 {
                let whole: Vec<bool> = plain.chunks_exact(PIECE).map(|p| p.iter().all(|n| *n == 0)).collect();
                let mut found = vec![false; whole.len()];
                all.pieces_of(0).for_each(|(from, to)| found[from / PIECE..to / PIECE].fill(true));
                assert_eq!(found, whole);
            }
            let i = next(plain.len() as u64 + 9);
            assert_eq!((all.len(), all.get(i)), (plain.len(), plain.get(i).copied().unwrap_or(0)));
        }
        copies.push((all, plain));
        for (all, plain) in &copies {
            assert!((0..plain.len()).all(|i| all.get(i) == plain[i]));
            assert!(all.runs().all(|(from, to, n)| from < to && plain[from..to].iter().all(|m| *m == n)));
            let text = serde_json::to_string(all).unwrap();
            assert_eq!(serde_json::from_str::<Numbers>(&text).unwrap(), *all);
        }
        assert!(copies[0].0 != copies[1].0);
        // The list that this was before is no such text.
        assert!(serde_json::from_str::<Numbers>("[0,0,1,1]").is_err());
    }

    #[test]
    fn pieces_that_became_one_number_little_by_little_are_one_piece_again() {
        let mut all = Numbers::default();
        (1..=5 * PIECE as u32).for_each(|n| all.extend(4, n));
        assert_eq!(all.in_memory(), 20);
        // All but what the sixth piece has goes, four at a time.
        (0..5 * PIECE).filter(|n| n * 4 / PIECE != 5).for_each(|n| all.set(4 * n, 4 * n + 4, 0));
        let before = all.clone();
        all.joins(0);
        assert!(all == before);
        assert_eq!((before.in_memory(), all.in_memory()), (20, 2));
    }

    /// Counted, not timed: a copy costs a list of pieces, a change after it the pieces that it is in, and a long run of one number
    /// a single piece however long it is.
    #[test]
    fn a_change_after_a_copy_makes_only_the_pieces_anew_that_it_is_in() {
        fn anew<P>(a: &[Arc<P>], b: &[Arc<P>]) -> usize {
            a.iter().zip(b).filter(|(a, b)| !Arc::ptr_eq(a, b)).count() + a.len().abs_diff(b.len())
        }
        let mut numbers = Numbers::default();
        (0..100_000).for_each(|n| numbers.extend(5, n));
        let copy = numbers.clone();
        numbers.extend(3, 7);
        numbers.set(PIECE - 1, PIECE + 1, 0);
        assert_eq!(anew(&numbers.pieces, &copy.pieces), 3);
        numbers.extend(1000 * PIECE, 8);
        let mut all: Vec<_> = numbers.pieces[copy.pieces.len()..].iter().map(Arc::as_ptr).collect();
        all.dedup();
        assert_eq!((numbers.pieces.len() - copy.pieces.len(), all.len()), (1000, 2));

        let mut things = Numbered::default();
        (0..100_000).for_each(|n| things.push(n));
        let copy = things.clone();
        things.push(1);
        *things.get_mut(5).unwrap() = 6;
        // None goes here, so nothing is written.
        things.retain(|_, _| true);
        let of = |all: &Numbered<i32>| all.pieces.iter().flatten().cloned().collect::<Vec<_>>();
        assert_eq!(anew(&of(&things), &of(&copy)), 2);
    }

    #[test]
    fn what_has_gone_leaves_its_number_and_no_piece_of_the_list() {
        let (mut all, mut next) = (Numbered::default(), numbers(5));
        let mut plain: Vec<Option<usize>> = vec![];
        for round in 0..12 {
            for _ in 0..next(900) {
                all.push(plain.len());
                plain.push(Some(plain.len()));
            }
            let before = (all.clone(), plain.clone());
            // In some rounds nearly all go, in some a few.
            let goes: Vec<bool> = plain.iter().map(|_| next(100) < [2, 99][round % 2]).collect();
            all.retain(|n, t| n == *t && !goes[n]);
            plain.iter_mut().zip(goes).for_each(|(t, goes)| *t = t.filter(|_| !goes));
            for (all, plain) in [(&all, &plain), (&before.0, &before.1)] {
                assert_eq!(all.len(), plain.len());
                assert!((0..plain.len() + 300).all(|n| all.get(n).copied() == plain.get(n).copied().flatten()));
                assert!(all.iter().copied().eq(plain.iter().flatten().copied()));
                let (from, to) = (next(plain.len() as u64 + 1), next(plain.len() as u64 + 300));
                assert!(all.range(from, to).map(|t| t.0).eq(plain
                    .iter()
                    .flatten()
                    .copied()
                    .filter(|n| (from..to).contains(n))));
            }
            let text = serde_json::to_string(&all).unwrap();
            assert_eq!(serde_json::from_str::<Numbered<usize>>(&text).unwrap(), all);
        }
        all.retain(|_, _| false);
        assert!(all.pieces.iter().filter(|p| p.is_some()).count() <= 1 && all.len() == plain.len());
        all.push(7);
        *all.get_mut(plain.len()).unwrap() = 8;
        assert!(all.get_mut(0).is_none());
        assert_eq!((all.iter().count(), all.get(plain.len())), (1, Some(&8)));
        assert!(serde_json::from_str::<Numbered<usize>>("[1,2,3]").is_err());
    }
}
