//! How much room a disk still has, once a script has said so.
//!
//! The kernel finds room at the write, a page of 4096 bytes at a time: what fits is written, and the call says how much
//! that was; the next one fails. Linux from 6.16 on asks for several pages at once if a write has them, and writes nothing
//! if there are fewer: for that say that there is no room at all. A new directory takes a page. An empty file, a longer
//! one with nothing in it, a link and a name take none.
//!
//! macOS and Windows write all of it or nothing, and on Windows a file has no holes: `setLength` takes room.
//!
//! Simple: what a store in a mapped file needs is always there, files that had holes before the script spoke are counted
//! as whole, and the pages of a file that is gone are free at once.

use crate::system::System;
use crate::{Disk, Error, File, FileKind, Node};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Room {
    /// So many pages are free.
    pub left: u64,
    /// Files have no holes here: what makes one longer takes room.
    whole: bool,
    /// Pages within a file's size that take no room.
    holes: BTreeMap<Node, BTreeSet<usize>>,
}

const PAGE: usize = 4096;

impl Room {
    fn takes(&mut self, pages: u64) {
        self.left = self.left.saturating_sub(pages);
    }

    /// The file has another size. What is added is a hole.
    pub(super) fn resized(&mut self, n: Node, was: usize, size: usize) {
        let (was, now) = (was.div_ceil(PAGE), size.div_ceil(PAGE));
        let holes = self.holes.entry(n).or_default();
        if now > was && self.whole {
            self.left = self.left.saturating_sub((now - was) as u64);
        } else if now > was {
            holes.extend(was..now);
        } else {
            let gone = holes.split_off(&now).len();
            self.left += (was - now - gone) as u64;
        }
        if holes.is_empty() {
            self.holes.remove(&n);
        }
    }

    /// Something is in these bytes of the file now, which had this size.
    pub(super) fn written(&mut self, n: Node, was: usize, from: usize, to: usize) {
        self.resized(n, was, was.max(to));
        let Some(holes) = self.holes.get_mut(&n) else { return };
        let filled = (from / PAGE..to.div_ceil(PAGE)).filter(|p| holes.remove(p)).count();
        self.takes(filled as u64);
    }

    pub(super) fn new_directory(&mut self) {
        self.takes(1);
    }

    pub(super) fn gone(&mut self, n: Node, file: &File) {
        self.left += self.of(n, file);
        self.holes.remove(&n);
    }

    fn of(&self, n: Node, file: &File) -> u64 {
        let holes = self.holes.get(&n).map_or(0, BTreeSet::len);
        match &file.what {
            FileKind::Directory(_) => 1,
            FileKind::File(_) if file.is_link() => 0,
            FileKind::File(b) => (b.len().div_ceil(PAGE) - holes) as u64,
        }
    }

    pub(super) fn all_of(&self, nodes: &BTreeMap<Node, File>) -> u64 {
        nodes.iter().map(|(n, f)| self.of(*n, f)).sum()
    }

    /// After a failure of the power there are these files, and there was so much in the ones before.
    pub(super) fn begins_again(&mut self, nodes: &BTreeMap<Node, File>, was: u64) {
        self.holes.retain(|n, holes| {
            let Some(File { what: FileKind::File(b), .. }) = nodes.get(n) else { return false };
            holes.split_off(&b.len().div_ceil(PAGE));
            !holes.is_empty()
        });
        self.left = (self.left + was).saturating_sub(self.all_of(nodes));
    }
}

impl Disk {
    /// Other programs have filled the disk but for so many pages, or there is always room again.
    pub fn has_room(&mut self, pages: Option<u64>) {
        let holes = self.room.take().map(|r| r.holes).unwrap_or_default();
        self.room = pages.map(|left| Room { left, whole: self.system.is_windows(), holes });
    }

    /// So many pages are free, and so many there are in all.
    pub fn space(&self) -> (u64, u64) {
        const ALL: u64 = 1 << 28;
        let free = self.room.as_ref().map_or(ALL, |r| r.left.min(ALL));
        (free, ALL)
    }

    /// How many of these bytes there is room for.
    pub fn available_bytes(&self, n: Node, at: u64, count: usize) -> Result<usize, Error> {
        self.allows(at.saturating_add(count as u64))?;
        let at = at as usize;
        let (Some(room), Some(File { what: FileKind::File(b), .. })) = (&self.room, self.nodes.get(&n)) else {
            return Ok(count);
        };
        let holes = room.holes.get(&n);
        // What lies between the file's end and these bytes is to be there too.
        if room.whole && !self.fits_size(n, at) {
            return Err("ENOSPC");
        }
        let mut wants = new_pages(b.len(), holes, at, count);
        // The first page that finds no room ends it.
        let fits = wants.nth(room.left as usize).map_or(count, |p| (p * PAGE).saturating_sub(at));
        let is_all_or_nothing = self.system != System::Linux;
        if (fits == 0 || is_all_or_nothing && fits < count) && count > 0 {
            Err("ENOSPC")
        } else {
            Ok(fits)
        }
    }

    /// How many more pages the disk needs for these bytes. The holes are known only where a script said how much room there is.
    pub fn pages_needed(&self, n: Node, at: usize, count: usize) -> u64 {
        let Some(File { what: FileKind::File(b), .. }) = self.nodes.get(&n) else { return 0 };
        let holes = self.room.as_ref().and_then(|r| r.holes.get(&n));
        new_pages(b.len(), holes, at, count).count() as u64
    }

    /// The file can be made so long.
    pub fn fits_size(&self, n: Node, size: usize) -> bool {
        let Some(room) = self.room.as_ref().filter(|r| r.whole) else { return true };
        let was = match self.nodes.get(&n) {
            Some(File { what: FileKind::File(b), .. }) => b.len().div_ceil(PAGE),
            _ => 0,
        };
        size.div_ceil(PAGE).saturating_sub(was) as u64 <= room.left
    }

    pub fn fits_directory(&self) -> Result<(), Error> {
        if self.room.as_ref().is_some_and(|r| r.left == 0) {
            Err("ENOSPC")
        } else {
            Ok(())
        }
    }
}

/// The pages of these bytes that a file of this size with these holes doesn't have yet.
fn new_pages(
    size: usize,
    holes: Option<&BTreeSet<usize>>,
    at: usize,
    count: usize,
) -> impl Iterator<Item = usize> + '_ {
    let is_there = move |p: &usize| *p < size.div_ceil(PAGE) && !holes.is_some_and(|h| h.contains(p));
    (at / PAGE..(at + count).div_ceil(PAGE)).filter(move |p| !is_there(p))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ROOT;

    #[test]
    fn a_write_that_finds_too_little_room_is_short_and_what_is_lost_with_the_power_is_free_again() {
        let mut d = Disk::default();
        d.put("/a", vec![1; 2 * PAGE]).unwrap();
        d.with_ext4(PAGE);
        d.has_room(Some(3));
        let left = |d: &Disk| d.room.as_ref().unwrap().left;
        let a = d.make((ROOT, "b"), false, 0o644, 0);
        // From the middle of a page: the first two pages have room, and the hole before them takes none.
        assert_eq!(d.available_bytes(a, (5 * PAGE + 10) as u64, 4 * PAGE), Ok(3 * PAGE - 10));
        d.write(a, 5 * PAGE + 10, &vec![1; 2 * PAGE], 0);
        assert_eq!(
            (left(&d), d.available_bytes(a, 0, 1), d.available_bytes(a, (5 * PAGE) as u64, 3 * PAGE)),
            (0, Err("ENOSPC"), Ok(3 * PAGE))
        );
        // Cut in the middle, and longer again: what is new is a hole.
        d.resize(a, 6 * PAGE, 0);
        d.resize(a, 7 * PAGE, 0);
        assert_eq!((left(&d), d.space().0), (2, 2));
        // None of it was safe.
        d.power_fail();
        assert_eq!((left(&d), d.names(&crate::Place::Node(ROOT)).unwrap().contains(&"b".into())), (3, false));
        d.has_room(None);
        assert_eq!(d.available_bytes(2, 0, 100 * PAGE), Ok(100 * PAGE));
    }

    /// Seen on small full volumes of macOS 15 (APFS) and Windows Server 2025 (NTFS).
    #[test]
    fn macos_and_windows_write_all_or_nothing_and_a_longer_file_takes_room_on_windows() {
        for (system, long_fits) in [(System::Mac, true), (System::Windows, false)] {
            let mut d = Disk { system, ..Disk::default() };
            let a = d.make((ROOT, "a"), false, 0o644, 0);
            d.has_room(Some(3));
            assert_eq!(d.available_bytes(a, 0, 4 * PAGE), Err("ENOSPC"));
            assert_eq!(d.available_bytes(a, 0, 3 * PAGE), Ok(3 * PAGE));
            // A byte far behind the end, and only the size.
            assert_eq!(
                (d.available_bytes(a, (9 * PAGE) as u64, 1).is_ok(), d.fits_size(a, 9 * PAGE)),
                (long_fits, long_fits)
            );
            d.resize(a, 2 * PAGE, 0);
            assert_eq!(d.space().0, if long_fits { 3 } else { 1 });
            // The bytes that a longer file got have their room on Windows already.
            assert_eq!(d.available_bytes(a, 0, 2 * PAGE), Ok(2 * PAGE));
            d.write(a, 0, &vec![1; 2 * PAGE], 0);
            assert_eq!(d.space().0, 1);
        }
    }
}
