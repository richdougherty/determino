//! Linux's inotify: a program watches directories, and is told of what happens to the names in them and to the files
//! that those lead to. `WatchService` is made of it.
//!
//! What it does was seen on Linux 6.18. An event that is the same as the last in the queue isn't told again. A write is
//! told by the name that the file was opened by, or that this name has been renamed to since; one through a mapping
//! isn't told at all. Simple: it isn't told that something is read, opened or closed, and of what goes on with a file
//! that is watched itself only that it was written to or that its mode or time was set.

use crate::disk::{Error, Node, Place};
use crate::guest::{Answer, Bytes};
use crate::os::Machine;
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
pub(crate) const HEAD: usize = 16;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Event {
    pub watch: i32,
    pub what: u32,
    pub rename: u32,
    /// Empty: it is about what is watched itself.
    pub name: String,
}

/// One that `inotify_init` has made.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Changes {
    /// What each watches, and what it wants to know of it. No number is given twice.
    pub watches: BTreeMap<i32, (Place, u32)>,
    pub last: i32,
    pub events: VecDeque<Event>,
}

impl Changes {
    fn watch(&mut self, place: Place, what: u32) -> i32 {
        if let Some((n, w)) = self.watches.iter_mut().find(|(_, w)| w.0 == place) {
            w.1 = what;
            return *n;
        }
        self.last += 1;
        self.watches.insert(self.last, (place, what));
        self.last
    }

    fn ends(&mut self, watch: i32) -> Result<(), Error> {
        self.watches.remove(&watch).ok_or("EINVAL")?;
        self.push(Event { watch, what: happens::ENDED, rename: 0, name: String::new() });
        Ok(())
    }

    fn watch_of(&self, n: Node) -> Option<(i32, u32)> {
        self.watches.iter().find(|w| w.1 .0 == Place::Node(n)).map(|w| (*w.0, w.1 .1))
    }

    fn tell(&mut self, n: Node, what: u32, rename: u32, name: &str) {
        if let Some((watch, _)) = self.watch_of(n).filter(|w| w.1 & what & happens::ALL != 0) {
            self.push(Event { watch, what, rename, name: name.into() });
        }
    }

    fn push(&mut self, e: Event) {
        let is_same = |l: &Event| (l.watch, l.what, &l.name) == (e.watch, e.what, &e.name) && l.what != happens::ENDED;
        if self.events.len() >= MOST {
            if self.events.back().is_none_or(|l| l.what != happens::OVERFLOW) {
                self.events.push_back(Event { watch: -1, what: happens::OVERFLOW, rename: 0, name: String::new() });
            }
        } else if !self.events.back().is_some_and(is_same) {
            self.events.push_back(e);
        }
    }

    /// As many whole events as there is room for. None: there is nothing to tell.
    pub(crate) fn read(&mut self, room: usize) -> Result<Option<Vec<u8>>, Error> {
        let mut out = Vec::new();
        while let Some(e) = self.events.front() {
            let name = if e.name.is_empty() { 0 } else { (e.name.len() + 1).next_multiple_of(HEAD) };
            if out.len() + HEAD + name > room {
                return if out.is_empty() { Err("EINVAL") } else { Ok(Some(out)) };
            }
            for n in [e.watch as u32, e.what, e.rename, name as u32] {
                out.extend(n.to_le_bytes());
            }
            let end = out.len() + name;
            out.extend(e.name.as_bytes());
            out.resize(end, 0);
            self.events.pop_front();
        }
        Ok((!out.is_empty()).then_some(out))
    }
}

/// A name in a directory.
pub(crate) type Name = (Node, String);

impl Machine {
    pub(crate) fn watches_path(
        &mut self,
        p: u32,
        t: u32,
        changes: u32,
        path: &Bytes,
        what: u32,
    ) -> Result<Answer, Error> {
        let by = &self.processes[p as usize];
        let path = self.disk.here(&by.whole(String::from_utf8_lossy(&by.bytes(t, path)).into_owned()))?;
        let place = self.disk.find(&path)?;
        if what & happens::ONLY_DIRECTORY != 0 && self.disk.names(&place).is_none() {
            return Err("ENOTDIR");
        }
        self.may(&place, 4)?;
        if what & happens::ALL == 0 {
            return Err("EINVAL");
        }
        Ok(Answer::Word(self.changes(changes).watch(place, what) as i64))
    }

    pub(crate) fn ends_watch(&mut self, changes: u32, watch: i32) -> Result<Answer, Error> {
        self.changes(changes).ends(watch).map(|()| Answer::Done)
    }

    pub(crate) fn changes(&mut self, n: u32) -> &mut Changes {
        self.sockets.changes.get_mut(&n).expect("it is open")
    }

    /// The name that a path ends in, for who opens it or asks about it: where links lead.
    pub(crate) fn name_in(&self, path: &str) -> Option<Name> {
        if self.system.is_mac() {
            return None;
        }
        let path = self.disk.without_links(path, true).ok()?;
        self.disk.name(&path).ok().map(|(d, name)| (d, name.to_string()))
    }

    /// Something has happened to this name.
    pub(crate) fn tells(&mut self, (d, name): (Node, &str), what: u32, is_directory: bool) {
        self.tells_of(&[(d, name, what)], is_directory);
    }

    /// The file was renamed: who has it open by the old name has it by the new one.
    pub(crate) fn tells_rename(&mut self, n: Node, from: (Node, &str), to: (Node, &str)) {
        for o in self.open.values_mut().filter(|o| o.place() == Some(&Place::Node(n))) {
            if let Some(by) = o.by.as_mut().filter(|by| (by.0, &by.1[..]) == from) {
                *by = (to.0, to.1.into());
            }
        }
        let both = [(from.0, from.1, happens::MOVED_FROM), (to.0, to.1, happens::MOVED_TO)];
        self.tells_of(&both, self.disk.directory(n).is_some());
    }

    fn tells_of(&mut self, all: &[(Node, &str, u32)], is_directory: bool) {
        self.reports(all);
        if self.sockets.changes.is_empty() {
            return;
        }
        let kind = if is_directory { happens::IS_DIRECTORY } else { 0 };
        let rename = if all.len() > 1 { self.sockets.rename() } else { 0 };
        for c in self.sockets.changes.values_mut() {
            all.iter().for_each(|(d, name, what)| c.tell(*d, what | kind, rename, name));
        }
        self.notice();
    }

    /// The file has other contents, or its mode or time was set: by this name.
    pub(crate) fn tells_change(&mut self, n: Node, by: Option<Name>, what: u32) {
        if let Some((d, name)) = by.as_ref().filter(|(d, name)| self.disk.points_to(*d, name, n)) {
            self.reports(&[(*d, name, what)]);
        }
        if self.sockets.changes.is_empty() {
            return;
        }
        let kind = if self.disk.directory(n).is_some() { happens::IS_DIRECTORY } else { 0 };
        for c in self.sockets.changes.values_mut() {
            if let Some((d, name)) = &by {
                c.tell(*d, what | kind, 0, name);
            }
            c.tell(n, what | kind, 0, "");
        }
        self.notice();
    }

    /// The file is gone, and nobody can watch it any more.
    pub(crate) fn tells_end(&mut self, n: Node) {
        for c in self.sockets.changes.values_mut() {
            if let Some((watch, _)) = c.watch_of(n) {
                c.ends(watch).expect("it is there");
            }
        }
        self.notice();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn watched() -> Changes {
        let mut c = Changes::default();
        assert_eq!(c.watch(Place::Node(7), happens::ALL), 1);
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
        assert_eq!(c.read(31), Err("EINVAL"));
        assert_eq!(c.read(79).unwrap().unwrap().len(), 32);
        let next = c.read(48).unwrap().unwrap();
        assert_eq!((next.len(), next[12], next[31]), (48, 32, b'f'));
        assert_eq!(next[32..], [0; 16]);
        assert_eq!(c.read(8192).unwrap().unwrap(), [&[1, 0, 0, 0, 4][..], &[0; 11]].concat());
        assert_eq!(c.read(8192), Ok(None));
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
        assert_eq!(c.watch(Place::Node(7), happens::MADE), 1);
        c.ends(1).unwrap();
        assert_eq!(c.ends(1), Err("EINVAL"));
        assert_eq!(c.watch(Place::Node(7), happens::MADE), 2);
        assert_eq!(c.events.back().map(|e| e.what), Some(happens::ENDED));
    }
}
