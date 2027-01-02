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

/// What is kept only to be quick, and can be lost at any time: two are always equal, and it is never written.
#[derive(Clone, Default, Debug)]
pub struct Quick<T>(pub T);

impl<T> PartialEq for Quick<T> {
    fn eq(&self, _: &Quick<T>) -> bool {
        true
    }
}

impl<T> Eq for Quick<T> {}

/// A map by address (or by cell, or any number whose neighbours are used together) that copies of a world have in common by
/// pieces: a copy costs next to nothing, and a change makes only the pieces anew that it is in. For what the models of memory know
/// of each place, which is much after some million steps and stays as it is for nearly all of them.
///
/// It is a tree: fans of 32, three deep, over leaves of 16 neighbours. So little is copied for a change, and where two have
/// most in common what differs is found soon. None of its pieces is kept empty.
///
/// It is equal to, hashed and written as the [`BTreeMap`] with the same in it.
#[derive(Clone, PartialEq, Eq)]
pub struct Pieces<V>(BTreeMap<u64, Arc<Top<V>>>);

type Top<V> = Fan<Fan<Fan<Leaf<V>>>>;

/// What is at up to 16 neighbouring places, each with its place.
#[derive(Clone, PartialEq, Eq)]
struct Leaf<V>([Option<(u64, V)>; 16]);

/// Up to 32 neighbouring pieces.
#[derive(Clone, PartialEq, Eq)]
struct Fan<P>([Option<Arc<P>>; 32]);

/// A part of a tree: of the places with the same beginning, all but the last `BITS` bits.
trait Piece: Clone {
    type Value;
    const BITS: u32;

    fn new() -> Self;
    fn is_empty(&self) -> bool;
    fn get(&self, at: u64) -> Option<&Self::Value>;
    fn get_or_insert_with(&mut self, at: u64, new: impl FnOnce() -> Self::Value) -> &mut Self::Value;
    fn retain(this: &mut Arc<Self>, stays: &mut impl FnMut(&u64, &Self::Value) -> bool);
    /// See [`Pieces::for_changed`].
    fn for_changed(&self, since: Option<&Self>, each: &mut impl FnMut(u64, &Self::Value));

    /// This one with all of the other in it, if that isn't what it is already. See [`Pieces::join`].
    fn joined(
        this: &Arc<Self>,
        from: &Arc<Self>,
        has: &impl Fn(&Self::Value, &Self::Value) -> bool,
        join: &impl Fn(&mut Self::Value, &Self::Value),
    ) -> Option<Arc<Self>>;
}

impl<V: Clone> Piece for Leaf<V> {
    type Value = V;
    const BITS: u32 = 4;

    fn new() -> Self {
        Leaf(std::array::from_fn(|_| None))
    }

    fn is_empty(&self) -> bool {
        self.0.iter().all(|v| v.is_none())
    }

    #[inline]
    fn get(&self, at: u64) -> Option<&V> {
        self.0[at as usize % 16].as_ref().map(|(_, v)| v)
    }

    #[inline]
    fn get_or_insert_with(&mut self, at: u64, new: impl FnOnce() -> V) -> &mut V {
        &mut self.0[at as usize % 16].get_or_insert_with(|| (at, new())).1
    }

    fn retain(this: &mut Arc<Self>, stays: &mut impl FnMut(&u64, &V) -> bool) {
        if !this.0.iter().flatten().all(|(at, v)| stays(at, v)) {
            let goes = |v: &&mut Option<(u64, V)>| v.as_ref().is_some_and(|(at, v)| !stays(at, v));
            Arc::make_mut(this).0.iter_mut().filter(goes).for_each(|v| *v = None);
        }
    }

    fn for_changed(&self, _: Option<&Self>, each: &mut impl FnMut(u64, &V)) {
        self.0.iter().flatten().for_each(|(at, v)| each(*at, v));
    }

    fn joined(
        this: &Arc<Self>,
        from: &Arc<Self>,
        has: &impl Fn(&V, &V) -> bool,
        join: &impl Fn(&mut V, &V),
    ) -> Option<Arc<Self>> {
        let all = |of: &Self, other: &Self| {
            of.0.iter().zip(&other.0).all(|(v, o)| match (v, o) {
                (_, None) => true,
                (None, _) => false,
                (Some((_, v)), Some((_, o))) => has(v, o),
            })
        };
        if all(from, this) {
            return Some(from.clone());
        }
        if all(this, from) {
            return None;
        }
        let mut made = (**this).clone();
        for (ours, theirs) in made.0.iter_mut().zip(&from.0) {
            match (ours, theirs) {
                (_, None) => {}
                (Some((_, ours)), Some((_, theirs))) => join(ours, theirs),
                (ours, theirs) => ours.clone_from(theirs),
            }
        }
        Some(Arc::new(made))
    }
}

impl<P: Piece> Fan<P> {
    #[inline]
    fn of(at: u64) -> usize {
        (at >> P::BITS) as usize % 32
    }
}

impl<P: Piece> Piece for Fan<P> {
    type Value = P::Value;
    const BITS: u32 = P::BITS + 5;

    fn new() -> Self {
        Fan(std::array::from_fn(|_| None))
    }

    fn is_empty(&self) -> bool {
        self.0.iter().all(|p| p.is_none())
    }

    #[inline]
    fn get(&self, at: u64) -> Option<&P::Value> {
        self.0[Self::of(at)].as_ref()?.get(at)
    }

    #[inline]
    fn get_or_insert_with(&mut self, at: u64, new: impl FnOnce() -> P::Value) -> &mut P::Value {
        let piece = self.0[Self::of(at)].get_or_insert_with(|| Arc::new(P::new()));
        Arc::make_mut(piece).get_or_insert_with(at, new)
    }

    fn retain(this: &mut Arc<Self>, stays: &mut impl FnMut(&u64, &P::Value) -> bool) {
        for piece in Arc::make_mut(this).0.iter_mut() {
            if let Some(p) = piece {
                P::retain(p, stays);
                if p.is_empty() {
                    *piece = None;
                }
            }
        }
    }

    fn for_changed(&self, since: Option<&Self>, each: &mut impl FnMut(u64, &P::Value)) {
        for (n, ours) in self.0.iter().enumerate() {
            let Some(ours) = ours else { continue };
            let before = since.and_then(|s| s.0[n].as_ref());
            if !before.is_some_and(|b| Arc::ptr_eq(b, ours)) {
                ours.for_changed(before.map(|b| &**b), each);
            }
        }
    }

    fn joined(
        this: &Arc<Self>,
        from: &Arc<Self>,
        has: &impl Fn(&P::Value, &P::Value) -> bool,
        join: &impl Fn(&mut P::Value, &P::Value),
    ) -> Option<Arc<Self>> {
        // Made when something in it is another: nearly always nothing is.
        let (mut made, mut same) = (None::<Self>, true);
        for (n, (ours, theirs)) in this.0.iter().zip(&from.0).enumerate() {
            let piece = match (ours, theirs) {
                (None, None) => continue,
                (Some(_), None) => None,
                (None, Some(theirs)) => Some(theirs.clone()),
                (Some(ours), Some(theirs)) if Arc::ptr_eq(ours, theirs) => continue,
                (Some(ours), Some(theirs)) => P::joined(ours, theirs, has, join),
            };
            same &= piece.as_ref().zip(theirs.as_ref()).is_some_and(|(p, t)| Arc::ptr_eq(p, t));
            if let Some(p) = piece {
                made.get_or_insert_with(|| (**this).clone()).0[n] = Some(p);
            }
        }
        if same {
            return Some(from.clone());
        }
        made.map(Arc::new)
    }
}

impl<V> Pieces<V> {
    pub fn new() -> Pieces<V> {
        Pieces(BTreeMap::new())
    }

    pub fn is_empty(&self) -> bool {
        self.0.is_empty()
    }

    pub fn len(&self) -> usize {
        self.iter().count()
    }

    pub fn clear(&mut self) {
        self.0.clear();
    }

    fn leaves(&self) -> impl Iterator<Item = &Leaf<V>> {
        let all = self.0.values().flat_map(|p| p.0.iter().flatten()).flat_map(|p| p.0.iter().flatten());
        all.flat_map(|p| p.0.iter().flatten()).map(|l| &**l)
    }

    /// In the order of their addresses.
    pub fn iter(&self) -> impl Iterator<Item = (&u64, &V)> {
        self.leaves().flat_map(|l| l.0.iter().flatten()).map(|(at, v)| (at, v))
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
    pub fn get(&self, at: &u64) -> Option<&V> {
        self.0.get(&(at >> Top::<V>::BITS))?.get(*at)
    }

    #[inline]
    pub fn contains_key(&self, at: &u64) -> bool {
        self.get(at).is_some()
    }

    #[inline]
    pub fn get_mut(&mut self, at: &u64) -> Option<&mut V> {
        // Whoever finds nothing makes nothing anew.
        self.contains_key(at).then(|| self.get_or_insert_with(*at, || unreachable!("it is there")))
    }

    #[inline]
    pub fn get_or_insert_with(&mut self, at: u64, new: impl FnOnce() -> V) -> &mut V {
        let top = self.0.entry(at >> Top::<V>::BITS).or_insert_with(|| Arc::new(Piece::new()));
        Arc::make_mut(top).get_or_insert_with(at, new)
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
        let all = self.0.values_mut().flat_map(|p| Arc::make_mut(p).0.iter_mut().flatten());
        let all = all.flat_map(|p| Arc::make_mut(p).0.iter_mut().flatten());
        let leaves = all.flat_map(|p| Arc::make_mut(p).0.iter_mut().flatten());
        leaves.flat_map(|l| Arc::make_mut(l).0.iter_mut().flatten()).map(|(_, v)| v)
    }

    pub fn retain(&mut self, mut stays: impl FnMut(&u64, &V) -> bool) {
        self.0.retain(|_, top| {
            Piece::retain(top, &mut stays);
            !top.is_empty()
        });
    }

    /// Takes in another one: where both have something, `join` makes one of the two, unless one of them `has` the other's, too. What
    /// they share is not looked at, and they share from now on what the other one has as this one is to have it. So whoever takes in
    /// the same again and again is soon done.
    pub fn join(&mut self, from: &Pieces<V>, has: impl Fn(&V, &V) -> bool, join: impl Fn(&mut V, &V)) {
        for (at, theirs) in &from.0 {
            match self.0.get_mut(at) {
                None => _ = self.0.insert(*at, theirs.clone()),
                Some(ours) if Arc::ptr_eq(ours, theirs) => {}
                Some(ours) => {
                    if let Some(made) = Piece::joined(ours, theirs, &has, &join) {
                        *ours = made;
                    }
                }
            }
        }
    }
}

impl<V: Clone> Pieces<V> {
    /// All that is another than in this earlier copy, or new; and its neighbours with it, though they may be the same.
    pub fn for_changed(&self, since: &Pieces<V>, mut each: impl FnMut(u64, &V)) {
        for (at, ours) in &self.0 {
            let before = since.0.get(at);
            if !before.is_some_and(|b| Arc::ptr_eq(b, ours)) {
                ours.for_changed(before.map(|b| &**b), &mut each);
            }
        }
    }
}

impl<V: std::fmt::Debug> std::fmt::Debug for Pieces<V> {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_map().entries(self.iter()).finish()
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

impl<V: Clone> Index<&u64> for Pieces<V> {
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
            let (tops, leaves) = (|| a.0.values().map(|t| &**t), a.leaves().all(|l| !l.is_empty()));
            let fans = tops()
                .flat_map(|t| t.0.iter().flatten())
                .all(|f| !f.is_empty() && f.0.iter().flatten().all(|f| !f.is_empty()));
            assert!(tops().all(|t| !t.is_empty()) && fans && leaves, "none is kept empty");
        }
        // One takes in another.
        for w in copies.windows(2) {
            // And tells what is another in it.
            let mut told = vec![];
            w[1].0.for_changed(&w[0].0, |at, v| told.push((at, *v)));
            assert!(told.iter().all(|(at, v)| w[1].1[at] == *v));
            let is_told = |at: &u64| told.binary_search_by_key(at, |t| t.0).is_ok();
            assert!(w[1].1.iter().all(|(at, v)| w[0].1.get(at) == Some(v) || is_told(at)));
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

    /// Each barrier joins what threads know of all places, which is nearly the same each time.
    #[test]
    fn to_join_what_is_nearly_the_same_looks_at_little() {
        let a: Pieces<u64> = (0..1_000_000).map(|i| (i, i)).collect();
        let (mut b, mut c) = (a.clone(), a.clone());
        *b.get_mut(&70_000).unwrap() += 1;
        *c.get_mut(&900_000).unwrap() += 1;
        let looks = std::cell::Cell::new(0);
        let has = |ours: &u64, theirs: &u64| {
            looks.set(looks.get() + 1);
            ours >= theirs
        };
        b.join(&c, has, |ours, theirs| *ours = *theirs.max(ours));
        assert_eq!((b[&70_000], b[&900_000]), (70_001, 900_001));
        assert!(looks.get() <= 4 * 16, "{}", looks.get());
        let mut told = vec![];
        b.for_changed(&a, |at, _| told.push(at));
        assert!(told.contains(&70_000) && told.contains(&900_000) && told.len() == 2 * 16, "{told:?}");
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
