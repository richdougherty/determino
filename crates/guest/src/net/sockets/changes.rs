//! What one inotify keeps: the directories that it watches, and what it hasn't told yet. How it comes to know is in
//! `os/inotify.rs`.

use crate::disk::{Error, Node, Place};
use crate::memory::ByteOrder;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, VecDeque};

/// What can happen, by Linux's numbers.
pub mod happens {
    pub const WRITTEN: u32 = 0x2;
    /// Its mode or its time, or how many names it has.
    pub const ABOUT: u32 = 0x4;
    pub const MOVED_FROM: u32 = 0x40;
    pub const MOVED_TO: u32 = 0x80;
    pub const MADE: u32 = 0x100;
    pub const REMOVED: u32 = 0x200;
    pub const OVERFLOW: u32 = 0x4000;
    /// The watch has ended.
    pub const ENDED: u32 = 0x8000;
    pub const IS_DIRECTORY: u32 = 0x4000_0000;
    /// Asked for with the others: only a directory is to be watched.
    pub const ONLY_DIRECTORY: u32 = 0x0100_0000;
    pub const ALL: u32 = 0xfff;
}

/// So many events wait at the most, unless root has set it otherwise.
const MOST: usize = 16384;

/// How long an event is without its name: number of the watch, what, a number that is the same for both ends of a
/// rename, and how long the name is with the noughts behind it.
pub const HEAD: usize = 16;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Event {
    pub watch: i32,
    pub what: u32,
    pub rename: u32,
    /// Empty: it is about what is watched itself.
    pub name: String,
}

/// A directory that is watched.
#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(untagged)]
pub enum Watched {
    Here(Place),
    /// With host passthrough: its disk on the host and its number there.
    HostFile(u64, u64),
}

impl std::fmt::Debug for Watched {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Watched::Here(place) => place.fmt(f),
            Watched::HostFile(disk, file) => write!(f, "host file {file} of disk {disk}"),
        }
    }
}

/// One that `inotify_init` has made.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Changes {
    /// What each watches, and what it wants to know of it. No number is given twice.
    pub watches: BTreeMap<i32, (Watched, u32)>,
    pub last: i32,
    pub events: VecDeque<Event>,
}

impl Changes {
    pub fn watch(&mut self, place: Watched, what: u32) -> i32 {
        if let Some((n, w)) = self.watches.iter_mut().find(|(_, w)| w.0 == place) {
            w.1 = what;
            return *n;
        }
        self.last += 1;
        self.watches.insert(self.last, (place, what));
        self.last
    }

    pub fn ends(&mut self, watch: i32) -> Result<(), Error> {
        self.watches.remove(&watch).ok_or("EINVAL")?;
        self.push(Event { watch, what: happens::ENDED, rename: 0, name: String::new() });
        Ok(())
    }

    pub fn watch_of(&self, n: Node) -> Option<(i32, u32)> {
        self.watches.iter().find(|w| w.1 .0 == Watched::Here(Place::Node(n))).map(|w| (*w.0, w.1 .1))
    }

    pub fn tell(&mut self, n: Node, what: u32, rename: u32, name: &str) {
        if let Some((watch, _)) = self.watch_of(n).filter(|w| w.1 & what & happens::ALL != 0) {
            self.push(Event { watch, what, rename, name: name.into() });
        }
    }

    /// Something happened where this watch is, which isn't on an emulated disk.
    pub fn hears(&mut self, watch: i32, what: u32, name: String) {
        if what == happens::ENDED {
            _ = self.ends(watch);
        } else if self.watches.get(&watch).is_some_and(|w| w.1 & what & happens::ALL != 0) {
            self.push(Event { watch, what, rename: 0, name });
        }
    }

    pub(crate) fn push(&mut self, e: Event) {
        let is_same = |l: &Event| (l.watch, l.what, &l.name) == (e.watch, e.what, &e.name) && l.what != happens::ENDED;
        if self.events.len() >= MOST {
            // One tells it for all that are lost, wherever it stands by now.
            if !self.events.iter().any(|l| l.what == happens::OVERFLOW) {
                self.events.push_back(Event { watch: -1, what: happens::OVERFLOW, rename: 0, name: String::new() });
            }
        } else if !self.events.back().is_some_and(is_same) {
            self.events.push_back(e);
        }
    }

    /// As many whole events as there is room for, with numbers as the reader's processor has them. None: there is nothing to tell.
    pub fn read(&mut self, room: usize, order: ByteOrder) -> Result<Option<Vec<u8>>, Error> {
        let mut out = Vec::new();
        while let Some(e) = self.events.front() {
            let name = if e.name.is_empty() { 0 } else { (e.name.len() + 1).next_multiple_of(HEAD) };
            if out.len() + HEAD + name > room {
                return if out.is_empty() { Err("EINVAL") } else { Ok(Some(out)) };
            }
            for n in [e.watch as u32, e.what, e.rename, name as u32] {
                out.extend(order.bytes(n as i64, 4));
            }
            let end = out.len() + name;
            out.extend(e.name.as_bytes());
            out.resize(end, 0);
            self.events.pop_front();
        }
        Ok((!out.is_empty()).then_some(out))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn watched() -> Changes {
        let mut c = Changes::default();
        assert_eq!(c.watch(Watched::Here(Place::Node(7)), happens::ALL), 1);
        c
    }

    #[test]
    fn an_event_like_the_last_isnt_told_again() {
        let mut c = watched();
        for (what, name) in [(happens::MADE, "a"), (happens::WRITTEN, "a"), (happens::WRITTEN, "a")] {
            c.tell(7, what, 0, name);
        }
        c.tell(7, happens::WRITTEN, 0, "b");
        c.tell(7, happens::WRITTEN, 0, "a");
        c.tell(8, happens::WRITTEN, 0, "elsewhere");
        let names: Vec<_> = c.events.iter().map(|e| (e.what, &e.name[..])).collect();
        assert_eq!(
            names,
            [(happens::MADE, "a"), (happens::WRITTEN, "a"), (happens::WRITTEN, "b"), (happens::WRITTEN, "a")]
        );
    }

    #[test]
    fn events_are_read_whole_and_names_end_in_noughts() {
        let mut c = watched();
        c.tell(7, happens::MADE, 0, "0123456789abcde");
        c.tell(7, happens::MADE, 0, "0123456789abcdef");
        c.tell(7, happens::ABOUT, 0, "");
        assert_eq!(c.read(31, ByteOrder::Little), Err("EINVAL"));
        assert_eq!(c.read(79, ByteOrder::Little).unwrap().unwrap().len(), 32);
        let next = c.read(48, ByteOrder::Little).unwrap().unwrap();
        assert_eq!((next.len(), next[12], next[31]), (48, 32, b'f'));
        assert_eq!(next[32..], [0; 16]);
        assert_eq!(c.read(8192, ByteOrder::Little).unwrap().unwrap(), [&[1, 0, 0, 0, 4][..], &[0; 11]].concat());
        assert_eq!(c.read(8192, ByteOrder::Little), Ok(None));
    }

    #[test]
    fn a_full_queue_says_once_that_events_are_lost() {
        let mut c = watched();
        for i in 0..MOST + 5 {
            c.tell(7, happens::WRITTEN, 0, ["a", "b"][i % 2]);
        }
        assert_eq!(c.events.len(), MOST + 1);
        assert_eq!(c.events.back().map(|e| (e.watch, e.what)), Some((-1, happens::OVERFLOW)));
    }

    #[test]
    fn a_watch_that_has_ended_gives_its_number_to_none() {
        let mut c = watched();
        assert_eq!(c.watch(Watched::Here(Place::Node(7)), happens::MADE), 1);
        c.ends(1).unwrap();
        assert_eq!(c.ends(1), Err("EINVAL"));
        assert_eq!(c.watch(Watched::Here(Place::Node(7)), happens::MADE), 2);
        assert_eq!(c.events.back().map(|e| e.what), Some(happens::ENDED));
    }

    /// As Linux 6.18 does with a queue that was read a little and filled again.
    #[test]
    fn a_full_queue_says_once_that_events_were_lost() {
        let mut c = watched();
        let write = |c: &mut Changes, times: usize| {
            (0..times).for_each(|n| c.tell(7, happens::WRITTEN, 0, ["a", "b"][n % 2]));
        };
        write(&mut c, MOST + 6);
        assert_eq!(c.events.len(), MOST + 1);
        c.read(64, ByteOrder::Little).unwrap();
        write(&mut c, 4);
        let lost: Vec<_> = (0..).zip(&c.events).filter(|e| e.1.what == happens::OVERFLOW).map(|e| e.0).collect();
        assert_eq!((c.events.len(), lost), (MOST, vec![MOST - 2]));
    }
}
