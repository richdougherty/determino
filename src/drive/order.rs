//! Why one access comes before another: from the first one on, who knows of it, and by which locks, volatile accesses and
//! starts of threads they came to know. It goes along with the race detector, which decides what orders anything.

use super::races::At;
use super::{Races, Who};
use crate::world::World;
use std::collections::HashMap;
use std::sync::Arc;

/// A step that passes the order on, or takes it over.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Link {
    pub who: Who,
    pub name: String,
    pub step: u64,
    /// As the step is shown: `unlock shop.Till@4096`.
    pub what: String,
    pub location: String,
}

#[derive(Clone, Debug)]
pub(super) struct Follows {
    /// The two accesses: whose, and the number of the step.
    first: (Who, u64),
    second: (Who, u64),
    /// Whether the second was seen. Then nothing more is noted.
    is_over: bool,
    /// The threads that come after the first access, each with the link by which it does. None: the first one itself.
    known: HashMap<Who, Option<usize>>,
    /// The same for what threads tell one another something by; and whether a reader told it to writers only.
    told: HashMap<(At, bool), usize>,
    /// Each with the one before it.
    links: Vec<(Link, Option<usize>)>,
}

impl Follows {
    /// Whether this step, which was just done, is one to follow.
    pub fn counts(&mut self, who: Who, step: u64) -> bool {
        if (who, step) == self.first {
            self.known.insert(who, None);
        }
        let counts = !self.known.is_empty() && !self.is_over;
        self.is_over |= (who, step) == self.second;
        counts
    }

    fn adds(&mut self, link: Link, after: Option<usize>) -> usize {
        self.links.push((link, after));
        self.links.len() - 1
    }

    pub fn tells(&mut self, at: At, to_writers: bool, link: impl FnOnce() -> Link, who: Who) {
        let Some(after) = self.known.get(&who).copied() else { return };
        if !self.told.contains_key(&(at, to_writers)) {
            let n = self.adds(link(), after);
            self.told.insert((at, to_writers), n);
        }
    }

    pub fn takes(&mut self, at: At, from_readers: bool, link: impl FnOnce() -> Link, who: Who) {
        if self.known.contains_key(&who) {
            return;
        }
        if let Some(told) = self.told.get(&(at, from_readers)).copied() {
            let n = self.adds(link(), Some(told));
            self.known.insert(who, Some(n));
        }
    }

    pub fn starts(&mut self, new: Who, link: impl FnOnce() -> Link, who: Who) {
        let Some(after) = self.known.get(&who).copied() else { return };
        let n = self.adds(link(), after);
        self.known.insert(new, Some(n));
    }
}

impl World {
    /// From now on it is followed who comes after the first access, up to the second: each by its thread and the number of its
    /// step. Races are not kept meanwhile: the detector only says what orders.
    pub fn follow_order(&mut self, first: (Who, u64), second: (Who, u64)) {
        // No package has such a name.
        self.detect_races_in(&["/".into()]);
        if let Some(races) = self.runtime.notes.races.as_mut() {
            let (known, told) = (HashMap::new(), HashMap::new());
            Arc::make_mut(races).follows = Some(Follows { first, second, is_over: false, known, told, links: vec![] });
        }
    }

    /// The links from the first access to the second, the first first; none if nothing orders them. An error if one of the two
    /// wasn't there.
    pub fn followed_order(&self) -> Result<Option<Vec<Link>>, String> {
        let follows = self.runtime.notes.races.as_ref().and_then(|r: &Arc<Races>| r.follows.as_ref());
        let follows =
            follows.filter(|f| f.is_over && !f.known.is_empty()).ok_or("this world did not make the two accesses")?;
        let Some(mut at) = follows.known.get(&follows.second.0).copied() else { return Ok(None) };
        let mut all = vec![];
        while let Some(n) = at {
            let (link, before) = &follows.links[n];
            all.push(link.clone());
            at = *before;
        }
        all.reverse();
        Ok(Some(all))
    }
}
