//! macOS's kqueue, as far as Java uses it: one waits for many sockets and pipes at once. Where Linux's `epoll` has one
//! entry for each number, this has up to two, one for reading and one for writing, and each has its own turn.
//!
//! An entry that has something to tell goes to the end of a list; who asks takes from its beginning, and what still has
//! something to tell goes to the end again. Simple: of files there is nothing to be told here.

use crate::disk::Error;
use crate::net::sockets::Sockets;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// What `register` is told to do, by macOS's numbers.
const ADD: u32 = 1;
const DELETE: u32 = 2;
const ONCE: u32 = 0x10;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Entry {
    pub number: u32,
    pub open: u32,
    pub writes: bool,
    /// It goes when it has told something.
    pub once: bool,
}

#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Queue {
    pub entries: Vec<Entry>,
    /// Whose turn it is to be looked at, by number and what for, in the order in which something happened to them.
    pub list: VecDeque<(u32, bool)>,
}

impl Queue {
    pub fn change(&mut self, number: u32, open: u32, writes: bool, what: u32) -> Result<(), Error> {
        let at = self.entries.iter().position(|e| (e.number, e.open, e.writes) == (number, open, writes));
        let once = what & ONCE != 0;
        match at {
            _ if what & !(ADD | DELETE | ONCE) != 0 => return Err("EINVAL"),
            Some(i) if what & DELETE != 0 => {
                self.entries.remove(i);
                self.list.retain(|l| *l != (number, writes));
            }
            Some(i) => self.entries[i].once = once,
            None if what & ADD != 0 => self.entries.push(Entry { number, open, writes, once }),
            None => return Err("ENOENT"),
        }
        Ok(())
    }

    /// Which have something to tell and aren't on the list. `now`: has this open file something, to who reads or writes?
    fn found(&self, now: impl Fn(u32, bool) -> bool) -> Vec<(u32, bool)> {
        let is_new = |e: &&Entry| !self.list.contains(&(e.number, e.writes)) && now(e.open, e.writes);
        self.entries.iter().filter(is_new).map(|e| (e.number, e.writes)).collect()
    }

    /// The next that have, at the most so many.
    fn takes(&mut self, most: usize, now: impl Fn(u32, bool) -> bool) -> Vec<(u32, bool)> {
        let (mut out, mut again) = (Vec::new(), Vec::new());
        while out.len() < most {
            let Some(of) = self.list.pop_front() else { break };
            let i = self.entries.iter().position(|e| (e.number, e.writes) == of).expect("it leaves the list with that");
            if !now(self.entries[i].open, of.1) {
                continue;
            }
            out.push(of);
            if self.entries[i].once {
                self.entries.remove(i);
            } else {
                again.push(of);
            }
        }
        self.list.extend(again);
        out
    }

    /// The process has closed the number, and its entries go with it, also if another number still has the file open.
    pub fn closes(&mut self, number: u32) {
        self.list.retain(|l| l.0 != number);
        self.entries.retain(|e| e.number != number);
    }

    /// An open file is gone, and its entries with it.
    pub fn forgets(&mut self, open: u32) {
        let gone: Vec<_> = self.entries.iter().filter(|e| e.open == open).map(|e| (e.number, e.writes)).collect();
        self.list.retain(|l| !gone.contains(l));
        self.entries.retain(|e| e.open != open);
    }
}

impl Sockets {
    /// Whatever has something to tell is put on the lists.
    pub fn notice_queues(&mut self, now: impl Fn(&Sockets, u32, bool) -> bool) {
        // One can wait for another, so all are looked at before any changes.
        let all: Vec<_> =
            self.queues.iter().map(|(n, q)| (*n, q.found(|open, writes| now(self, open, writes)))).collect();
        for (n, new) in all {
            self.queues.get_mut(&n).expect("it was there").list.extend(new);
        }
    }

    /// What a kqueue gives: numbers, and whether each is for writing.
    pub fn queued(&mut self, n: u32, most: usize, now: impl Fn(&Sockets, u32, bool) -> bool) -> Vec<(u32, bool)> {
        let mut q = std::mem::take(self.queues.get_mut(&n).expect("open"));
        let out = q.takes(most, |open, writes| now(self, open, writes));
        self.queues.insert(n, q);
        out
    }

    /// Would it give any?
    pub fn has_queued(&self, n: u32, now: impl Fn(&Sockets, u32, bool) -> bool) -> bool {
        self.queues[&n].entries.iter().any(|e| now(self, e.open, e.writes))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reading_and_writing_have_a_turn_each_and_what_is_still_ready_goes_to_the_end() {
        let mut q = Queue::default();
        for (number, writes) in [(5, false), (5, true), (6, false)] {
            q.change(number, number, writes, ADD).unwrap();
        }
        // The sixth is ready first, then the fifth for both.
        let new = q.found(|open, _| open == 6);
        q.list.extend(new);
        let new = q.found(|_, _| true);
        q.list.extend(new);
        assert_eq!(q.takes(2, |_, _| true), [(6, false), (5, false)]);
        assert_eq!(q.takes(9, |_, _| true), [(5, true), (6, false), (5, false)]);
        // What has nothing to tell any more leaves the list.
        assert_eq!(q.takes(9, |_, writes| writes), [(5, true)]);
        assert_eq!(q.list, [(5, true)]);
    }

    #[test]
    fn a_number_that_is_closed_takes_its_entries_along_while_a_copy_keeps_the_file_open() {
        let mut q = Queue::default();
        for (number, writes) in [(5, false), (5, true), (6, false)] {
            q.change(number, 100, writes, ADD).unwrap();
        }
        q.list.extend(q.found(|_, _| true));
        q.closes(5);
        assert_eq!(q.takes(9, |_, _| true), [(6, false)]);
        // Another file has the number now.
        q.change(5, 200, false, ADD).unwrap();
        q.list.extend(q.found(|open, _| open == 200));
        assert_eq!(q.takes(9, |_, _| true), [(6, false), (5, false)]);
    }

    #[test]
    fn an_entry_that_is_good_once_is_gone_with_what_it_told() {
        let mut q = Queue::default();
        q.change(5, 5, false, ADD | ONCE).unwrap();
        q.list.extend(q.found(|_, _| true));
        assert_eq!(q.takes(9, |_, _| true), [(5, false)]);
        assert_eq!(q.change(5, 5, false, DELETE), Err("ENOENT"));
    }
}
