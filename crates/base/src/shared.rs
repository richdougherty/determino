//! What copies of a world have in common until one of them changes it. A world is copied far more often than most of it
//! changes: the classes and methods that its JVM has read, the files on its disk. It is still plain data: a copy is
//! equal to what it was copied from, is written the same, and nothing that is done to the one is seen in the other.

use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::collections::BTreeMap;
use std::hash::{Hash, Hasher};
use std::ops::{Deref, DerefMut, Index, IndexMut};
use std::sync::Arc;

/// Used as what it holds. The first change after a copy makes the thing itself anew, all of it: so not for what most
/// steps change.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
#[serde(transparent)]
pub struct Shared<T: Clone>(Arc<T>);

impl<T: Clone> Shared<T> {
    /// Whether both are still one and the same.
    pub fn is_same(&self, other: &Shared<T>) -> bool {
        Arc::ptr_eq(&self.0, &other.0)
    }
}

impl<T: Clone> From<T> for Shared<T> {
    fn from(t: T) -> Shared<T> {
        Shared(Arc::new(t))
    }
}

impl<T: Clone> Deref for Shared<T> {
    type Target = T;

    #[inline]
    fn deref(&self) -> &T {
        &self.0
    }
}

impl<T: Clone> DerefMut for Shared<T> {
    #[inline]
    fn deref_mut(&mut self) -> &mut T {
        Arc::make_mut(&mut self.0)
    }
}

impl<'a, T: Clone> IntoIterator for &'a Shared<T>
where
    &'a T: IntoIterator,
{
    type Item = <&'a T as IntoIterator>::Item;
    type IntoIter = <&'a T as IntoIterator>::IntoIter;

    fn into_iter(self) -> Self::IntoIter {
        (**self).into_iter()
    }
}

/// A list that copies of a world have in common, and to which one of them can add without making all of it anew: what it adds is
/// its own. Changing an entry that they share still does that. For a list that is long, and grows by a few in many a short-lived
/// copy: the methods of a JVM, of which each call in a debugger's expression is one more.
#[derive(Clone, Debug)]
pub struct Grown<T: Clone> {
    base: Arc<Vec<T>>,
    /// What comes after it. Never many, since each copy copies them.
    own: Vec<T>,
}

impl<T: Clone> Grown<T> {
    /// So many are its own at most. With one more it makes a list of all that nobody shares.
    const OWN: usize = 256;

    pub fn push(&mut self, t: T) {
        if self.own.is_empty() {
            if let Some(base) = Arc::get_mut(&mut self.base) {
                return base.push(t);
            }
        }
        self.own.push(t);
        if self.own.len() > Self::OWN {
            Arc::make_mut(&mut self.base).append(&mut self.own);
        }
    }

    #[inline]
    pub fn len(&self) -> usize {
        self.base.len() + self.own.len()
    }

    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }

    #[inline]
    pub fn get(&self, i: usize) -> Option<&T> {
        self.base.get(i).or_else(|| self.own.get(i - self.base.len()))
    }

    pub fn iter(&self) -> std::iter::Chain<std::slice::Iter<'_, T>, std::slice::Iter<'_, T>> {
        self.base.iter().chain(&self.own)
    }

    /// Out of the way of the usual case, which is all that a run without a script has.
    #[cold]
    fn own_at(&self, i: usize) -> &T {
        &self.own[i - self.base.len()]
    }

    /// Whether both are still one and the same.
    pub fn is_same(&self, other: &Grown<T>) -> bool {
        Arc::ptr_eq(&self.base, &other.base) && self.own.is_empty() && other.own.is_empty()
    }

    /// Whether they have in common what there was before one was copied, whatever each has added since.
    pub fn is_grown_from_the_same(&self, other: &Grown<T>) -> bool {
        Arc::ptr_eq(&self.base, &other.base)
    }
}

impl<T: Clone> Default for Grown<T> {
    fn default() -> Grown<T> {
        vec![].into()
    }
}

impl<T: Clone> From<Vec<T>> for Grown<T> {
    fn from(all: Vec<T>) -> Grown<T> {
        Grown { base: Arc::new(all), own: vec![] }
    }
}

impl<T: Clone> Index<usize> for Grown<T> {
    type Output = T;

    #[inline]
    fn index(&self, i: usize) -> &T {
        match self.base.get(i) {
            Some(t) => t,
            None => self.own_at(i),
        }
    }
}

impl<T: Clone> IndexMut<usize> for Grown<T> {
    #[inline]
    fn index_mut(&mut self, i: usize) -> &mut T {
        match i.checked_sub(self.base.len()) {
            Some(i) => &mut self.own[i],
            None => &mut Arc::make_mut(&mut self.base)[i],
        }
    }
}

impl<T: Clone + PartialEq> PartialEq for Grown<T> {
    fn eq(&self, other: &Grown<T>) -> bool {
        match Arc::ptr_eq(&self.base, &other.base) {
            true => self.own == other.own,
            false => self.len() == other.len() && self.iter().eq(other.iter()),
        }
    }
}

impl<T: Clone + Eq> Eq for Grown<T> {}

impl<T: Clone + Serialize> Serialize for Grown<T> {
    fn serialize<S: Serializer>(&self, to: S) -> Result<S::Ok, S::Error> {
        to.collect_seq(self.iter())
    }
}

impl<'de, T: Clone + Deserialize<'de>> Deserialize<'de> for Grown<T> {
    fn deserialize<D: Deserializer<'de>>(from: D) -> Result<Grown<T>, D::Error> {
        Vec::deserialize(from).map(Grown::from)
    }
}

impl<'a, T: Clone> IntoIterator for &'a Grown<T> {
    type Item = &'a T;
    type IntoIter = std::iter::Chain<std::slice::Iter<'a, T>, std::slice::Iter<'a, T>>;

    fn into_iter(self) -> Self::IntoIter {
        self.iter()
    }
}

/// A map by address (or by cell, or any number whose neighbours are used together) that copies of a world have in common by
/// pieces: a copy costs next to nothing, and a change makes only the pieces anew that it is in. For what the models of memory know
/// of each place, which is much after some million steps and stays as it is for nearly all of them.
///
/// It is equal to, hashed and written as the [`BTreeMap`] with the same in it.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Pieces<V>(BTreeMap<u64, Arc<Middle<V>>>);

type Leaf<V> = BTreeMap<u64, V>;
type Middle<V> = BTreeMap<u64, Arc<Leaf<V>>>;

/// The neighbours in a leaf, and those in a leaf or in its neighbours. None of either is kept empty.
const LEAF: u32 = 6;
const MIDDLE: u32 = 14;

impl<V> Pieces<V> {
    pub fn new() -> Pieces<V> {
        Pieces(BTreeMap::new())
    }

    #[inline]
    pub fn get(&self, at: &u64) -> Option<&V> {
        self.0.get(&(at >> MIDDLE))?.get(&(at >> LEAF))?.get(at)
    }

    #[inline]
    pub fn contains_key(&self, at: &u64) -> bool {
        self.get(at).is_some()
    }

    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    pub fn len(&self) -> usize {
        self.leaves().map(|l| l.len()).sum()
    }

    pub fn clear(&mut self) {
        self.0.clear();
    }

    fn leaves(&self) -> impl Iterator<Item = &Leaf<V>> {
        self.0.values().flat_map(|m| m.values().map(|l| &**l))
    }

    /// In the order of their addresses.
    pub fn iter(&self) -> impl Iterator<Item = (&u64, &V)> {
        self.leaves().flatten()
    }

    pub fn keys(&self) -> impl Iterator<Item = &u64> {
        self.iter().map(|(at, _)| at)
    }

    pub fn values(&self) -> impl Iterator<Item = &V> {
        self.iter().map(|(_, v)| v)
    }
}

impl<V: Clone> Pieces<V> {
    #[inline]
    pub fn get_mut(&mut self, at: &u64) -> Option<&mut V> {
        // Whoever finds nothing makes nothing anew.
        if !self.contains_key(at) {
            return None;
        }
        let middle = Arc::make_mut(self.0.get_mut(&(at >> MIDDLE))?);
        Arc::make_mut(middle.get_mut(&(at >> LEAF))?).get_mut(at)
    }

    #[inline]
    pub fn get_or_insert_with(&mut self, at: u64, new: impl FnOnce() -> V) -> &mut V {
        let middle = Arc::make_mut(self.0.entry(at >> MIDDLE).or_default());
        Arc::make_mut(middle.entry(at >> LEAF).or_default()).entry(at).or_insert_with(new)
    }

    pub fn insert(&mut self, at: u64, v: V) {
        let mut v = Some(v);
        let there = self.get_or_insert_with(at, || v.take().expect("it is asked for once"));
        if let Some(v) = v {
            *there = v;
        }
    }

    /// Makes all of it anew that is shared.
    pub fn values_mut(&mut self) -> impl Iterator<Item = &mut V> {
        self.0.values_mut().flat_map(|m| Arc::make_mut(m).values_mut()).flat_map(|l| Arc::make_mut(l).values_mut())
    }

    pub fn retain(&mut self, mut stays: impl FnMut(&u64, &V) -> bool) {
        self.0.retain(|_, middle| {
            Arc::make_mut(middle).retain(|_, leaf| {
                if !leaf.iter().all(|(at, v)| stays(at, v)) {
                    Arc::make_mut(leaf).retain(|at, v| stays(at, v));
                }
                !leaf.is_empty()
            });
            !middle.is_empty()
        });
    }

    /// Takes in another one: where both have something, `join` makes one of the two, unless one of them `has` the other's, too. What
    /// they share is not looked at, and they share from now on what the other one has as this one is to have it. So whoever takes in
    /// the same again and again is soon done.
    pub fn join(&mut self, from: &Pieces<V>, has: impl Fn(&V, &V) -> bool, join: impl Fn(&mut V, &V)) {
        let all = |of: &Leaf<V>, other: &Leaf<V>| {
            of.len() >= other.len() && other.iter().all(|(at, o)| of.get(at).is_some_and(|v| has(v, o)))
        };
        for (at, theirs) in &from.0 {
            let Some(ours) = self.0.get_mut(at) else {
                self.0.insert(*at, theirs.clone());
                continue;
            };
            if Arc::ptr_eq(ours, theirs) {
                continue;
            }
            for (at, theirs) in &**theirs {
                match ours.get(at) {
                    Some(leaf) if Arc::ptr_eq(leaf, theirs) => {}
                    Some(leaf) if !all(theirs, leaf) => {
                        if !all(leaf, theirs) {
                            let leaf = Arc::make_mut(Arc::make_mut(ours).get_mut(at).expect("seen above"));
                            for (at, v) in &**theirs {
                                match leaf.get_mut(at) {
                                    Some(o) => join(o, v),
                                    None => _ = leaf.insert(*at, v.clone()),
                                }
                            }
                        }
                    }
                    _ => _ = Arc::make_mut(ours).insert(*at, theirs.clone()),
                }
            }
            if ours.len() == theirs.len() && ours.values().zip(theirs.values()).all(|(a, b)| Arc::ptr_eq(a, b)) {
                *ours = theirs.clone();
            }
        }
    }
}

impl<V: Clone + Default> Pieces<V> {
    pub fn get_or_default(&mut self, at: u64) -> &mut V {
        self.get_or_insert_with(at, V::default)
    }
}

impl<V> Default for Pieces<V> {
    fn default() -> Pieces<V> {
        Pieces::new()
    }
}

impl<V> Index<&u64> for Pieces<V> {
    type Output = V;

    #[inline]
    fn index(&self, at: &u64) -> &V {
        self.get(at).expect("nothing is there")
    }
}

impl<V: Clone> FromIterator<(u64, V)> for Pieces<V> {
    fn from_iter<I: IntoIterator<Item = (u64, V)>>(all: I) -> Pieces<V> {
        let mut out = Pieces::new();
        all.into_iter().for_each(|(at, v)| out.insert(at, v));
        out
    }
}

impl<V: Hash> Hash for Pieces<V> {
    fn hash<H: Hasher>(&self, to: &mut H) {
        // As a BTreeMap does.
        to.write_usize(self.len());
        self.iter().for_each(|e| e.hash(to));
    }
}

impl<V: Serialize> Serialize for Pieces<V> {
    fn serialize<S: Serializer>(&self, to: S) -> Result<S::Ok, S::Error> {
        to.collect_map(self.iter())
    }
}

impl<'de, V: Clone + Deserialize<'de>> Deserialize<'de> for Pieces<V> {
    fn deserialize<D: Deserializer<'de>>(from: D) -> Result<Pieces<V>, D::Error> {
        Ok(BTreeMap::deserialize(from)?.into_iter().collect())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hash(v: impl Hash) -> u64 {
        let mut h = std::hash::DefaultHasher::new();
        v.hash(&mut h);
        h.finish()
    }

    /// The same is done to both, with copies on the way: they stay equal, and a copy as it was.
    #[test]
    fn a_map_in_pieces_is_as_the_map_that_it_stands_for() {
        let (mut a, mut b, mut seed) = (Pieces::new(), BTreeMap::new(), 1u64);
        let mut next = |n: u64| {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            (seed >> 33) % n
        };
        let mut copies = vec![];
        for i in 0..20_000u64 {
            // Near to each other, in some places far apart.
            let at = next(5) * 40_000 + next(3) * 100 + next(100) + if next(50) == 0 { u64::MAX - 200_000 } else { 0 };
            match next(8) {
                0 => assert_eq!(
                    a.get_mut(&at).map(|v| std::mem::replace(v, i)),
                    b.get_mut(&at).map(|v| std::mem::replace(v, i))
                ),
                1 => {
                    a.insert(at, i);
                    b.insert(at, i);
                }
                2..5 => *a.get_or_default(at) += i % 7,
                _ => assert_eq!((a.get(&at), a.contains_key(&at)), (b.get(&at), b.contains_key(&at))),
            }
            if let Some(v) = a.get(&at) {
                b.insert(at, *v);
            }
            if i % 1000 == 0 {
                copies.push((a.clone(), b.clone()));
                let keep = next(7);
                a.retain(|at, _| at % 7 != keep);
                b.retain(|at, _| at % 7 != keep);
                a.values_mut().for_each(|v| *v += 1);
                b.values_mut().for_each(|v| *v += 1);
            }
        }
        copies.push((a, b));
        for (a, b) in &copies {
            assert!(a.iter().eq(b.iter()) && a.keys().eq(b.keys()) && a.values().eq(b.values()) && a.len() == b.len());
            assert_eq!((hash(a), serde_json::to_string(a).unwrap()), (hash(b), serde_json::to_string(b).unwrap()));
            let read: Pieces<u64> = serde_json::from_str(&serde_json::to_string(b).unwrap()).unwrap();
            assert!(read == *a && (a == &copies[0].0) == (b == &copies[0].1));
            assert!(a.0.values().all(|m| !m.is_empty() && m.values().all(|l| !l.is_empty())), "none is kept empty");
        }
        // One takes in another.
        for w in copies.windows(2) {
            let ((mut a, mut b), (from, all)) = (w[0].clone(), &w[1]);
            a.join(from, |ours, theirs| ours >= theirs, |ours, theirs| *ours = *theirs.max(ours));
            all.iter().for_each(|(at, v)| _ = b.entry(*at).and_modify(|o| *o = *v.max(o)).or_insert(*v));
            assert!(a.iter().eq(b.iter()) && w[0].0.iter().eq(w[0].1.iter()));
        }
        let (mut all, none) = (copies[1].0.clone(), Pieces::new());
        all.retain(|_, _| false);
        assert!(all.is_empty() && all == none);
    }

    #[test]
    fn a_change_makes_only_its_own_piece_anew() {
        let a: Pieces<u64> = (0..100_000).map(|i| (i, i)).collect();
        let mut b = a.clone();
        *b.get_mut(&70_000).unwrap() = 1;
        assert!(b.get_mut(&200_000).is_none());
        let mut c = b.clone();
        c.join(&a, |ours, theirs| ours >= theirs, |ours, theirs| *ours = *theirs.max(ours));
        *b.get_mut(&3).unwrap() = 4;
        *b.get_mut(&3).unwrap() = 3;
        assert_eq!((a[&70_000], b[&70_000], c[&70_000]), (70_000, 1, 70_000));
        let anew = |o: &Pieces<u64>| a.leaves().zip(o.leaves()).filter(|(a, b)| !std::ptr::eq(*a, *b)).count();
        // What was made anew is shared again once it is the same.
        assert_eq!((anew(&b), anew(&c)), (2, 0));
        b.join(&a, |ours, theirs| ours >= theirs, |ours, theirs| *ours = *theirs.max(ours));
        assert!(anew(&b) == 0 && a.0.values().zip(b.0.values()).all(|(a, b)| Arc::ptr_eq(a, b)));
    }

    #[test]
    fn what_a_copy_adds_is_its_own_and_makes_nothing_anew() {
        let mut a = Grown::from(vec![1, 2]);
        let mut b = a.clone();
        assert!(a.is_same(&b) && a == b);
        b.push(3);
        b[2] = 4;
        assert!(a.is_grown_from_the_same(&b) && !a.is_same(&b) && a != b);
        assert_eq!((a.len(), b.len(), b[1], b[2], b.get(2), b.get(3), a.get(2)), (2, 3, 2, 4, Some(&4), None, None));
        // Another list with the same in it is equal, and all are written as one list.
        assert!(b == Grown::from(vec![1, 2, 4]) && b.iter().rev().eq(&[4, 2, 1]));
        assert_eq!(serde_json::to_string(&b).unwrap(), "[1,2,4]");
        assert_eq!(serde_json::from_str::<Grown<i32>>("[1,2,4]").unwrap(), b);
        // A change of what they share is seen in the one only.
        b[0] = 9;
        a.push(5);
        assert_eq!(
            (a.iter().copied().collect::<Vec<_>>(), b.iter().copied().collect::<Vec<_>>()),
            (vec![1, 2, 5], vec![9, 2, 4])
        );
        // Not many are kept apart.
        let c = b.clone();
        (0..1000).for_each(|i| b.push(i));
        assert!(b.own.len() <= Grown::<i32>::OWN && b.len() == 1003 && b[1002] == 999 && c.len() == 3);
    }

    #[test]
    fn what_is_done_to_one_copy_isnt_seen_in_the_other() {
        let a = Shared::from(vec![1, 2]);
        let mut b = a.clone();
        assert!(a.is_same(&b) && a == b);
        b.push(3);
        assert!(!a.is_same(&b) && (a.len(), b.len()) == (2, 3) && a != b);
        // Made anew it is still equal, and written it is no other than what it holds.
        b.pop();
        assert!(!a.is_same(&b) && a == b);
        assert_eq!(serde_json::to_string(&a).unwrap(), "[1,2]");
        assert_eq!(serde_json::from_str::<Shared<Vec<i32>>>("[1,2]").unwrap(), a);
    }
}
