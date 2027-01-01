//! epoll: which open files somebody watches, and for what.

use super::*;
use crate::disk::Error;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// Linux's `epoll`.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Watch {
    pub interests: Vec<Interest>,
    /// Whose turn it is to be looked at, in the order in which something happened to them: the number and the open file, since a
    /// number can be given to another while a copy of it still has the first one open.
    pub list: VecDeque<(u32, u32)>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Interest {
    pub number: u32,
    pub open: u32,
    pub events: u32,
}

impl Interest {
    fn is_of(&self) -> (u32, u32) {
        (self.number, self.open)
    }

    /// Errors are told unasked, unless it was told once and not asked again.
    pub fn wants(&self) -> u32 {
        if self.events & !(events::ONCE | events::EDGE) == 0 && self.events & events::ONCE != 0 {
            0
        } else {
            self.events | events::ERROR | events::GONE
        }
    }
}

impl Sockets {
    pub fn watch(&mut self) -> u32 {
        let n = self.number();
        self.watches.insert(n, Watch::default());
        n
    }

    /// Whatever has something to tell is put on the list of who watches it. `now`: what an open file has to tell.
    pub fn notice(&mut self, now: impl Fn(&Sockets, u32) -> u32) {
        // One can watch another, so all are looked at before any changes.
        let has = |i: &Interest| now(self, i.open) & i.wants() != 0;
        let new = |w: &Watch| {
            w.interests.iter().filter(|i| !w.list.contains(&i.is_of()) && has(i)).map(|i| i.is_of()).collect()
        };
        let all: Vec<(u32, Vec<_>)> = self.watches.iter().map(|(n, w)| (*n, new(w))).collect();
        for (n, new) in all {
            self.watches.get_mut(&n).expect("it was there").list.extend(new);
        }
    }

    /// What `epoll_wait` gives: number and events of each, at the most so many.
    pub fn watched(&mut self, n: u32, most: usize, now: impl Fn(&Sockets, u32) -> u32) -> Vec<(u32, u32)> {
        let mut w = std::mem::take(self.watches.get_mut(&n).expect("open"));
        let mut out = Vec::new();
        let mut again = Vec::new();
        while out.len() < most {
            let Some(of) = w.list.pop_front() else { break };
            let i = w.interests.iter_mut().find(|i| i.is_of() == of).expect("it is taken off the list with that");
            let events = now(self, i.open) & i.wants();
            if events == 0 {
                continue;
            }
            out.push((of.0, events));
            if i.events & events::ONCE != 0 {
                i.events = events::ONCE;
            } else {
                again.push(of);
            }
        }
        w.list.extend(again);
        self.watches.insert(n, w);
        out
    }

    /// Would it give any?
    pub fn has_any(&self, n: u32, now: impl Fn(&Sockets, u32) -> u32) -> bool {
        self.watches[&n].interests.iter().any(|i| now(self, i.open) & i.wants() != 0)
    }

    /// Adds (1), takes away (2) or changes (3).
    /// How many watches one behind the other there are from this on, itself among them. `next`: which one an open thing is. None: it comes
    /// to `not`.
    pub fn watches_below(&self, n: u32, not: u32, next: &impl Fn(u32) -> Option<u32>) -> Option<u32> {
        if n == not {
            return None;
        }
        let below = self.watches[&n].interests.iter().filter_map(|i| next(i.open));
        below.map(|w| self.watches_below(w, not, next)).try_fold(0, |most, d| Some(most.max(d?))).map(|d| d + 1)
    }

    /// The same of those that watch this one.
    pub fn watches_above(&self, n: u32, next: &impl Fn(u32) -> Option<u32>) -> u32 {
        let has_it = |w: &Watch| w.interests.iter().any(|i| next(i.open) == Some(n));
        let above = self.watches.iter().filter(|(_, w)| has_it(w));
        above.map(|(w, _)| self.watches_above(*w, next)).max().unwrap_or(0) + 1
    }

    pub fn watches(&mut self, n: u32, what: u32, number: u32, open: u32, events: u32) -> Result<(), Error> {
        let w = self.watches.get_mut(&n).ok_or("EINVAL")?;
        let at = w.interests.iter().position(|i| i.number == number && i.open == open);
        match (what, at) {
            (1, Some(_)) => return Err("EEXIST"),
            (1, None) => w.interests.push(Interest { number, open, events }),
            (2 | 3, None) => return Err("ENOENT"),
            (2, Some(i)) => {
                w.interests.remove(i);
                w.list.retain(|l| *l != (number, open));
            }
            (3, Some(i)) => w.interests[i].events = events,
            _ => return Err("EINVAL"),
        }
        Ok(())
    }

    /// An open file is gone, and with it whoever waited for it.
    pub fn forgets(&mut self, open: u32) {
        self.queues.values_mut().for_each(|q| q.forgets(open));
        for w in self.watches.values_mut() {
            w.list.retain(|l| l.1 != open);
            w.interests.retain(|i| i.open != open);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// As on Linux: number 5 was closed and given to another file, while a copy of it keeps the first one open.
    #[test]
    fn a_number_can_be_watched_twice_for_two_open_files() {
        let mut sockets = Sockets::default();
        let n = sockets.watch();
        sockets.watches(n, 1, 5, 100, events::IN).unwrap();
        sockets.watches(n, 1, 5, 200, events::OUT).unwrap();
        let now = |_: &Sockets, open: u32| if open == 100 { events::IN } else { events::OUT };
        sockets.notice(now);
        assert_eq!(sockets.watched(n, 9, now), [(5, events::IN), (5, events::OUT)]);
        // The number is the second one's now, and only that is taken away with it.
        sockets.watches(n, 2, 5, 200, 0).unwrap();
        assert_eq!(sockets.watched(n, 9, now), [(5, events::IN)]);
        sockets.forgets(100);
        assert!(sockets.watched(n, 9, now).is_empty() && !sockets.has_any(n, now));
    }
}
