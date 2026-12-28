//! epoll: which open files somebody watches, and for what.

use super::*;
use crate::disk::Error;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// Linux's `epoll`.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Watch {
    pub interests: Vec<Interest>,
    /// The numbers whose turn it is to be looked at, in the order in which something happened to them.
    pub list: VecDeque<u32>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Interest {
    pub number: u32,
    pub open: u32,
    pub events: u32,
}

impl Interest {
    /// Errors are told unasked, unless it was told once and not asked again.
    pub(super) fn wants(&self) -> u32 {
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
            w.interests.iter().filter(|i| !w.list.contains(&i.number) && has(i)).map(|i| i.number).collect()
        };
        let all: Vec<(u32, Vec<u32>)> = self.watches.iter().map(|(n, w)| (*n, new(w))).collect();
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
            let Some(number) = w.list.pop_front() else { break };
            let i = w.interests.iter_mut().find(|i| i.number == number).expect("it is taken off the list with that");
            let events = now(self, i.open) & i.wants();
            if events == 0 {
                continue;
            }
            out.push((number, events));
            if i.events & events::ONCE != 0 {
                i.events = events::ONCE;
            } else {
                again.push(number);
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
    pub fn watches(&mut self, n: u32, what: u32, number: u32, open: u32, events: u32) -> Result<(), Error> {
        let w = self.watches.get_mut(&n).ok_or("EINVAL")?;
        let at = w.interests.iter().position(|i| i.number == number && i.open == open);
        match (what, at) {
            (1, Some(_)) => return Err("EEXIST"),
            (1, None) => w.interests.push(Interest { number, open, events }),
            (2 | 3, None) => return Err("ENOENT"),
            (2, Some(i)) => {
                w.interests.remove(i);
                w.list.retain(|l| *l != number);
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
            for i in w.interests.iter().filter(|i| i.open == open) {
                w.list.retain(|n| *n != i.number);
            }
            w.interests.retain(|i| i.open != open);
        }
    }
}
