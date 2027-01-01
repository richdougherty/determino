//! The bytes of a process: those at low addresses are its own, and higher up are files that it mapped (`mmap`).
//!
//! A mapping and its file are the same pages of the kernel's: what a store leaves in memory is in the file with the same
//! step, and what a call writes to the file is in memory. Another process's thread may still load what was there before, as
//! the processor allows (`Memory::other_process_stores`). This keeps a copy for each process, and the machine carries
//! the changes over within the step (`Space::take_touched`, `Memory::kernel_stores`); nobody can
//! see the two differ. How far a file's pages are on their way to the disk is the disk's matter.
//!
//! Simple: all that a process maps of one file, shared, is at one place, so that the memory's rules, which go by
//! address, see one location where there is one. Linux would give each mapping another address. A private mapping is a
//! copy of what the file held then; POSIX leaves open whether it sees later changes.

use crate::pages::Pages;
use crate::width::ByteOrder;
use determino_base::modules::Image;
use determino_base::places::{Node, Place, SUSPECT};
use determino_base::shared::Shared;
use serde::{Deserialize, Serialize};

/// Where mapped files begin; nothing else has an address as high. In a process of 32 bits, and where its addresses end.
pub const FILES: u64 = 1 << 44;
pub const FILES_32: u64 = 1 << 31;
const END_32: u64 = 0xf000_0000;
/// Each file has so many addresses. With 32 bits that is four times what is mapped of it first, and so many at least:
/// a part further on that isn't within them can't be mapped, nor anything once all are given.
const EACH: u64 = 1 << 33;
const LEAST_32: u64 = 1 << 20;
/// Linux's page.
pub const PAGE: u64 = 4096;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Space {
    pub own: Pages,
    /// Where files begin.
    from: u64,
    /// Where each file begins, and last where the next will.
    starts: Vec<u64>,
    /// By number; none if nothing of it is mapped any more. No address is given twice.
    files: Vec<Option<Mapped>>,
    /// What stores changed of files, by number: from where, and how many bytes. Empty between two steps.
    touched: Vec<(usize, u64, u64)>,
    /// How the processor has numbers there.
    #[serde(default, skip_serializing_if = "is_little")]
    pub byte_order: ByteOrder,
}

fn is_little(order: &ByteOrder) -> bool {
    !order.is_big()
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Mapped {
    /// None: a private copy.
    pub of: Option<Place>,
    holds: Holds,
    /// From where and how many bytes: each that was mapped and not taken away.
    pub parts: Vec<(u64, u64)>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Holds {
    /// The whole file, up to the end of its last page.
    Bytes(Shared<Vec<u8>>),
    /// A file of the JDK's, by name. Nobody changes it.
    Jdk(Image, String),
}

impl Mapped {
    fn bytes(&self) -> &[u8] {
        match &self.holds {
            Holds::Bytes(b) => b,
            Holds::Jdk(image, name) => image.file(name).unwrap_or(&[]),
        }
    }

    /// The end of the last page that there is.
    fn end(&self) -> u64 {
        (self.bytes().len() as u64).next_multiple_of(PAGE)
    }
}

fn in_pages(mut bytes: Vec<u8>) -> Vec<u8> {
    bytes.resize(bytes.len().next_multiple_of(PAGE as usize), 0);
    bytes
}

impl Default for Space {
    fn default() -> Space {
        let byte_order = ByteOrder::Little;
        Space { own: Pages::default(), from: FILES, starts: vec![FILES], files: vec![], touched: vec![], byte_order }
    }
}

impl Space {
    /// Before anything is mapped.
    pub fn has_32_bits(&mut self) {
        (self.from, self.starts) = (FILES_32, vec![FILES_32]);
    }

    /// Where the first file can begin.
    pub fn first_of_files(&self) -> u64 {
        self.from
    }

    /// Which file, and where in it.
    fn place(&self, at: u64) -> Option<(usize, u64)> {
        let n = self.starts.partition_point(|s| *s <= at).checked_sub(1)?;
        (n < self.files.len()).then(|| (n, at - self.starts[n]))
    }

    /// Whether no mapped file is there.
    #[inline]
    pub fn is_own(&self, at: u64) -> bool {
        self.place(at).is_none()
    }

    /// Bytes from there on, of that file or of the process's own: at least one, unless nothing was ever stored there.
    /// How many more come with it is as they happen to be kept.
    #[inline]
    pub fn from(&self, at: u64) -> &[u8] {
        match self.own.from(at) {
            Some(b) => b,
            None => self.of_file(at),
        }
    }

    #[cold]
    fn of_file(&self, at: u64) -> &[u8] {
        let Some((n, from)) = self.place(at) else { return &[] };
        let file = self.files.get(n).and_then(Option::as_ref);
        file.and_then(|f| f.bytes().get(usize::try_from(from).ok()?..)).unwrap_or(&[])
    }

    #[inline]
    pub fn put(&mut self, at: u64, bytes: &[u8]) {
        if at >= self.from {
            return self.put_in_file(at, bytes);
        }
        self.own.put(at, bytes);
    }

    #[cold]
    fn put_in_file(&mut self, at: u64, bytes: &[u8]) {
        let Some((n, from)) = self.place(at) else { return };
        if self.set(n, from, bytes) && self.files[n].as_ref().is_some_and(|f| f.of.is_some()) {
            self.touched.push((n, from, bytes.len() as u64));
        }
    }

    /// False if there is nothing.
    fn set(&mut self, n: usize, from: u64, bytes: &[u8]) -> bool {
        let Some(Some(Mapped { holds: Holds::Bytes(b), .. })) = self.files.get_mut(n) else { return false };
        let to = from as usize + bytes.len();
        let Some(there) = b.get_mut(from as usize..to) else { return false };
        there.copy_from_slice(bytes);
        true
    }

    /// From the kernel's side: it isn't to be carried back.
    pub fn put_by_kernel(&mut self, at: u64, bytes: &[u8]) {
        if let Some((n, from)) = self.place(at) {
            self.set(n, from, bytes);
        }
    }

    /// Is this in a mapping, but past the end of its file? Who uses that gets a signal, and what isn't mapped another one.
    pub fn is_past_end(&self, at: u64) -> bool {
        let Some((n, from)) = self.place(at) else { return false };
        let within = |f: &Mapped| f.parts.iter().any(|p| p.0 <= from && from < p.0 + p.1.next_multiple_of(PAGE));
        self.files.get(n).and_then(Option::as_ref).is_some_and(|f| within(f) && from >= f.end())
    }

    /// Can a thread use all of these? Not what isn't mapped, nor pages past the end of the file.
    pub fn is_there(&self, at: u64, count: u64) -> bool {
        let Some((n, from)) = self.place(at) else { return at < SUSPECT };
        let Some(to) = from.checked_add(count) else { return false };
        let within = |f: &Mapped| f.parts.iter().any(|p| p.0 <= from && to <= p.0 + p.1.next_multiple_of(PAGE));
        self.files.get(n).and_then(Option::as_ref).is_some_and(|f| within(f) && to <= f.end())
    }

    pub fn files(&self) -> impl Iterator<Item = (u64, &Mapped)> {
        self.files.iter().enumerate().filter_map(|(n, f)| Some((self.starts[n], f.as_ref()?)))
    }

    /// Where the file begins, if some of it is mapped and shared.
    pub fn file(&self, of: Node) -> Option<u64> {
        self.files().find(|(_, f)| f.of == Some(Place::Node(of))).map(|(at, _)| at)
    }

    /// Maps a part of a file that holds this; gives its address.
    pub fn map(
        &mut self,
        of: Place,
        bytes: &[u8],
        jdk: Option<&Image>,
        private: bool,
        part: (u64, u64),
    ) -> Option<u64> {
        let needs = part.0.checked_add(part.1)?.max(bytes.len() as u64).checked_add(PAGE)?;
        let known = self.files.iter().position(|f| f.as_ref().is_some_and(|f| !private && f.of.as_ref() == Some(&of)));
        let next = self.starts[self.files.len()];
        let (room, end) = match self.from {
            FILES_32 => (needs.saturating_mul(4).next_multiple_of(PAGE).max(LEAST_32).min(END_32 - next), END_32),
            _ => (EACH, u64::MAX),
        };
        let has = known.map_or(room, |n| self.starts[n + 1] - self.starts[n]);
        if needs > has || known.is_none() && next + room > end {
            return None;
        }
        let n = known.unwrap_or_else(|| {
            let holds = match (&of, jdk) {
                (Place::Jdk(name), Some(jdk)) if !private => Holds::Jdk(jdk.clone(), name.clone()),
                _ => Holds::Bytes(in_pages(bytes.to_vec()).into()),
            };
            self.files.push(Some(Mapped { of: (!private).then_some(of), holds, parts: vec![] }));
            self.starts.push(next + room);
            self.files.len() - 1
        });
        self.files[n].as_mut().expect("it is there").parts.push(part);
        Some(self.starts[n] + part.0)
    }

    /// False if just that wasn't mapped.
    pub fn unmap(&mut self, at: u64, count: u64) -> bool {
        let Some((n, from)) = self.place(at) else { return false };
        let Some(Some(f)) = self.files.get_mut(n) else { return false };
        let Some(i) = f.parts.iter().position(|p| *p == (from, count)) else { return false };
        f.parts.remove(i);
        if f.parts.is_empty() {
            self.files[n] = None;
        }
        true
    }

    /// The process has ended.
    pub fn unmap_all(&mut self) {
        self.files.iter_mut().for_each(|f| *f = None);
    }

    /// The file has this size now. Gives what is noughts since: from its end, or the end that it had, to that of a page.
    pub fn resize(&mut self, of: Node, was: u64, size: u64) -> Option<(u64, u64)> {
        let at = self.file(of)?;
        let (n, _) = self.place(at)?;
        if let Some(Mapped { holds: Holds::Bytes(b), .. }) = &mut self.files[n] {
            b.resize(size.next_multiple_of(PAGE) as usize, 0);
        }
        let from = was.min(size);
        Some((at + from, at + from.next_multiple_of(PAGE)))
    }

    pub fn is_touched(&self) -> bool {
        !self.touched.is_empty()
    }

    /// What stores changed since it was last asked: of which file, from where, and what is there now.
    pub fn take_touched(&mut self) -> Vec<(Node, u64, Vec<u8>)> {
        let touched = std::mem::take(&mut self.touched);
        let now = |(n, from, count): (usize, u64, u64)| {
            let f = self.files[n].as_ref()?;
            let Some(Place::Node(of)) = f.of else { return None };
            Some((of, from, f.bytes()[from as usize..(from + count) as usize].to_vec()))
        };
        touched.into_iter().filter_map(now).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn with_32_bits_files_are_apart_and_below_4_gigabytes_until_no_more_fit() {
        let mut space = Space::default();
        space.has_32_bits();
        let mut map = |n: Node, part| space.map(Place::Node(n), &[1; 100], None, false, part);
        let first = map(1, (0, 100)).unwrap();
        // Further on in the same file, and too far.
        assert_eq!(map(1, (PAGE, 10)), Some(first + PAGE));
        assert_eq!(map(1, (LEAST_32, 10)), None);
        assert_eq!(map(2, (0, 1 << 30)), Some(first + LEAST_32));
        // That one took all that there was.
        assert_eq!(map(3, (0, 100)), None);
        assert_eq!(space.place(first + LEAST_32 - 1), Some((0, LEAST_32 - 1)));
        assert_eq!(space.place(first + LEAST_32 + 5), Some((1, 5)));
        assert_eq!(space.place(first - 1), None);
    }
}
