//! Linux's inotify: a program watches directories, and is told of what happens to the names in them and to the files
//! that those lead to. `WatchService` is made of it.
//!
//! What it does was seen on Linux 6.18. An event that is the same as the last in the queue isn't told again. A write is
//! told by the name that the file was opened by, or that this name has been renamed to since; one through a mapping
//! isn't told at all. Simple: it isn't told that something is read, opened or closed, and of what goes on with a file
//! that is watched itself only that it was written to or that its mode or time was set.

use crate::disk::{Error, Node, Place};
use crate::guest::{Answer, Bytes};
use crate::net::sockets::{happens, Changes, Watched};
use crate::os::Machine;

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
        Ok(Answer::Word(self.changes(changes).watch(Watched::Here(place), what) as i64))
    }

    pub(crate) fn ends_watch(&mut self, changes: u32, watch: i32) -> Result<Answer, Error> {
        self.changes(changes).ends(watch).map(|()| Answer::Done)
    }

    pub(crate) fn changes(&mut self, n: u32) -> &mut Changes {
        self.sockets.changes.get_mut(&n).expect("it is open")
    }

    /// The name that a path ends in, for who opens it or asks about it: where links lead.
    pub(crate) fn name_in(&self, path: &str) -> Option<Name> {
        if !self.rules().watchers_hear_names {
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
