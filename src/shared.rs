//! What copies of a world have in common until one of them changes it. A world is copied far more often than most of it
//! changes: the classes and methods that its JVM has read, the files on its disk. It is still plain data: a copy is
//! equal to what it was copied from, is written the same, and nothing that is done to the one is seen in the other.

use serde::{Deserialize, Serialize};
use std::ops::{Deref, DerefMut};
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

#[cfg(test)]
mod tests {
    use super::*;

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
