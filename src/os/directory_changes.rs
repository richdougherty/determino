//! Windows's `ReadDirectoryChangesW`: a program begins to read what happens in a directory, and a completion port tells it
//! when something did. `WatchService` is made of it there.
//!
//! From the first call on the system keeps what happens until the program asks again, as much as that call had room for.
//! If it is more, all of it is lost, and the next answer has no bytes. Simple: whatever a program asks to be told of, it is
//! told of everything, as the JDK asks for nearly all; and what comes and goes of a file's streams isn't told.
//!
//! What it tells of what was seen on Windows Server 2025 and Windows 11, with NTFS. That a file was written to is told when
//! it is flushed or closed. That a directory below changed, because names came or went in it, is told late: when a next
//! file is made or opened to be written in it, after a file in it is renamed, and before it is deleted. No page of
//! Microsoft's says so; it is what fits all that was seen.

use crate::disk::{Error, Node, Place};
use crate::os::inotify::happens;
use crate::os::Machine;
use determino_base::clock::Clock;
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// What has happened to a name, by Windows's numbers.
pub mod action {
    pub const ADDED: u32 = 1;
    pub const REMOVED: u32 = 2;
    pub const MODIFIED: u32 = 3;
    pub const OLD_NAME: u32 = 4;
    pub const NEW_NAME: u32 = 5;
}

/// What is kept for one open directory.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Reports {
    pub directory: Node,
    /// Of what is in directories below, too.
    pub tree: bool,
    pub room: usize,
    pub events: VecDeque<(u32, String)>,
    /// There were too many.
    pub lost: bool,
    /// The directory was deleted.
    pub gone: bool,
}

/// For so long, 15 seconds, a name that was deleted gives what gets the name next the time when it was made.
const REMEMBERS: i64 = 15_000_000_000;

/// How long an event is without its name: where the next begins, what, and how long the name is.
const HEAD: usize = 12;

fn size(name: &str) -> usize {
    (HEAD + 2 * name.encode_utf16().count()).next_multiple_of(4)
}

impl Reports {
    fn push(&mut self, what: u32, name: String) {
        let all: usize = self.events.iter().map(|e| size(&e.1)).sum();
        if self.lost || all + size(&name) > self.room {
            self.events.clear();
            self.lost = true;
        } else {
            self.events.push_back((what, name));
        }
    }

    /// All that there is to tell. None: nothing.
    fn read(&mut self, room: usize) -> Option<Vec<u8>> {
        let all: usize = self.events.iter().map(|e| size(&e.1)).sum();
        if std::mem::take(&mut self.lost) || all > room {
            self.events.clear();
            return Some(Vec::new());
        }
        let mut out = Vec::new();
        while let Some((what, name)) = self.events.pop_front() {
            let next = if self.events.is_empty() { 0 } else { size(&name) };
            let letters: Vec<u8> = name.encode_utf16().flat_map(u16::to_le_bytes).collect();
            for n in [next as u32, what, letters.len() as u32] {
                out.extend(n.to_le_bytes());
            }
            out.extend(letters);
            out.resize(out.len().next_multiple_of(4), 0);
        }
        (!out.is_empty()).then_some(out)
    }
}

impl Machine {
    /// Goes on with what `Act::Changes` began.
    pub(crate) fn reads_changes(&mut self, open: u32, room: usize, tree: bool) -> Result<Option<Vec<u8>>, Error> {
        let Some(Place::Node(directory)) = self.open[&open].place().cloned() else { return Err("EINVAL") };
        if self.disk.directory(directory).is_none() {
            return Err("EINVAL");
        }
        let new = || Reports { directory, tree, room, events: VecDeque::new(), lost: false, gone: false };
        let r = self.sockets.reports.entry(open).or_insert_with(new);
        match r.read(room) {
            None if r.gone => Err("EACCES"),
            told => Ok(told),
        }
    }

    /// What `tells_of` tells, in Windows's words.
    pub(crate) fn reports(&mut self, all: &[(Node, &str, u32)]) {
        if self.sockets.reports.is_empty() {
            return;
        }
        let stays = all.len() > 1 && all[0].0 == all[1].0;
        for &(d, name, what) in all {
            let what = match what {
                happens::MOVED_FROM if stays => action::OLD_NAME,
                happens::MOVED_TO if stays => action::NEW_NAME,
                happens::MADE | happens::MOVED_TO => action::ADDED,
                happens::REMOVED | happens::MOVED_FROM => action::REMOVED,
                _ => action::MODIFIED,
            };
            match name.split_once(':') {
                Some((file, _)) if what == action::MODIFIED => self.report(d, file, what),
                Some(_) => {}
                None => self.report(d, name, what),
            }
            if what != action::MODIFIED {
                self.sockets.changed.insert(d);
            }
        }
        if let [_, (d, name, happens::MOVED_TO)] = *all {
            if stays {
                self.report_directory(d);
            }
            // The file that had the name had another time of its making, and that comes back to the name.
            let now = self.clocks.read(&self.counter, Clock::Monotonic);
            let is_it = |r: &(Node, String, i64)| (r.0, &r.1[..]) == (d, name) && now - r.2 < REMEMBERS;
            if self.sockets.removed.iter().any(is_it) {
                self.report(d, name, action::MODIFIED);
            }
        }
        self.notice();
    }

    fn report(&mut self, d: Node, name: &str, what: u32) {
        let name = self.disk.stored_name(d, name);
        for r in self.sockets.reports.values_mut().filter(|r| r.directory == d || r.tree) {
            if r.directory == d {
                r.push(what, name.clone());
            } else if let (Some(top), Some(path)) = (self.disk.path_of(r.directory), self.disk.path_of(d)) {
                if let Some(below) = path.strip_prefix(top.trim_end_matches('/')).and_then(|p| p.strip_prefix('/')) {
                    r.push(what, format!("{}\\{name}", below.replace('/', "\\")));
                }
            }
        }
    }

    /// Something is made in this file's directory, or opened to be written: if other names came or went there before, that is
    /// told now.
    pub(crate) fn tells_directory(&mut self, path: &str) {
        if let (false, Ok((d, _))) = (self.sockets.changed.is_empty(), self.disk.name(path)) {
            self.report_directory(d);
            self.notice();
        }
    }

    fn report_directory(&mut self, d: Node) {
        if self.sockets.changed.remove(&d) {
            let named = self.disk.path_of(d).and_then(|path| Some((self.disk.name(&path).ok()?.0, path)));
            if let Some((above, path)) = named {
                self.report(above, path.rsplit('/').next().expect("one at least"), action::MODIFIED);
            }
        }
    }

    /// This name has gone, and what it led to is deleted if it was a directory: who reads its changes can't any more.
    pub(crate) fn reports_end(&mut self, (d, name): (Node, &str), n: Node) {
        if self.sockets.reports.is_empty() {
            return;
        }
        if self.sockets.changed.remove(&n) {
            self.report(d, name, action::MODIFIED);
        }
        let now = self.clocks.read(&self.counter, Clock::Monotonic);
        self.sockets.removed.retain(|r| now - r.2 < REMEMBERS && (r.0, &r.1[..]) != (d, name));
        self.sockets.removed.push((d, name.into(), now));
        for r in self.sockets.reports.values_mut().filter(|r| r.directory == n) {
            r.gone = true;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn some(room: usize) -> Reports {
        Reports { directory: 1, tree: false, room, events: VecDeque::new(), lost: false, gone: false }
    }

    #[test]
    fn an_event_says_where_the_next_begins_and_how_long_its_name_is() {
        let mut r = some(100);
        assert_eq!(r.read(100), None);
        r.push(action::ADDED, "a".into());
        r.push(action::MODIFIED, "bc".into());
        let all = r.read(100).unwrap();
        let expected: [&[u8]; 2] = [
            &[16, 0, 0, 0, 1, 0, 0, 0, 2, 0, 0, 0, b'a', 0, 0, 0],
            &[0, 0, 0, 0, 3, 0, 0, 0, 4, 0, 0, 0, b'b', 0, b'c', 0],
        ];
        assert_eq!(all, expected.concat());
        assert_eq!(r.read(100), None);
    }

    #[test]
    fn if_there_are_too_many_all_are_lost() {
        let mut r = some(32);
        ["a", "b", "c", "d"].iter().for_each(|n| r.push(action::ADDED, n.to_string()));
        assert_eq!(r.read(32), Some(vec![]));
        assert_eq!(r.read(32), None);
        r.push(action::ADDED, "e".into());
        assert_eq!(r.read(32).unwrap().len(), 16);
    }
}
