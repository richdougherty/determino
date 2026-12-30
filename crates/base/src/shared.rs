//! What copies of a world have in common until one of them changes it. A world is copied far more often than most of it
//! changes: the classes and methods that its JVM has read, the files on its disk. It is still plain data: a copy is
//! equal to what it was copied from, is written the same, and nothing that is done to the one is seen in the other.

use serde::{Deserialize, Deserializer, Serialize, Serializer};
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

#[cfg(test)]
mod tests {
    use super::*;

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
