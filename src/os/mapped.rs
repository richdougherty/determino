//! The bytes of a process: those at low addresses are its own, and higher up are files that it mapped (`mmap`).
//!
//! A mapping and its file are the same pages of the kernel's: what a store leaves in memory is in the file with the same
//! step, and what a call writes to the file is in memory. This keeps a copy for each process, and the machine carries
//! the changes over within the step (`Space::take_touched`, `Memory::kernel_stores`); nobody can
//! see the two differ. How far a file's pages are on their way to the disk is the disk's matter.
//!
//! Simple: all that a process maps of one file, shared, is at one place, so that the memory's rules, which go by
//! address, see one location where there is one. Linux would give each mapping another address. A private mapping is a
//! copy of what the file held then; POSIX leaves open whether it sees later changes.

use crate::disk::{Node, Place};
use crate::jvm::image::Image;
use serde::{Deserialize, Serialize};

/// Where mapped files begin; nothing else has an address as high.
pub const FILES: u64 = 1 << 44;
/// Each file has so many addresses.
const EACH: u64 = 1 << 33;
/// Linux's page.
pub const PAGE: u64 = 4096;

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Space {
    pub(crate) own: Vec<u8>,
    /// By number; none if nothing of it is mapped any more. No address is given twice.
    files: Vec<Option<Mapped>>,
    /// What stores changed of files, by number: from where, and how many bytes. Empty between two steps.
    touched: Vec<(usize, u64, u64)>,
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
    Bytes(Vec<u8>),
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

/// Which file, and where in it.
fn place(at: u64) -> Option<(usize, u64)> {
    (at >= FILES).then(|| (((at - FILES) / EACH) as usize, (at - FILES) % EACH))
}

fn start(n: usize) -> u64 {
    FILES + n as u64 * EACH
}

fn in_pages(mut bytes: Vec<u8>) -> Vec<u8> {
    bytes.resize(bytes.len().next_multiple_of(PAGE as usize), 0);
    bytes
}

impl Space {
    /// The bytes from there on, of that file or of the process's own; none where nothing was ever stored.
    #[inline]
    pub fn from(&self, at: u64) -> &[u8] {
        match self.own.get(at as usize..) {
            Some(b) => b,
            None => self.of_file(at),
        }
    }

    #[cold]
    fn of_file(&self, at: u64) -> &[u8] {
        let Some((n, from)) = place(at) else { return &[] };
        let file = self.files.get(n).and_then(Option::as_ref);
        file.and_then(|f| f.bytes().get(from as usize..)).unwrap_or(&[])
    }

    #[inline]
    pub fn put(&mut self, at: u64, bytes: &[u8]) {
        if at >= FILES {
            return self.put_in_file(at, bytes);
        }
        let (from, to) = (at as usize, at as usize + bytes.len());
        if to > self.own.len() {
            self.own.resize(to, 0);
        }
        self.own[from..to].copy_from_slice(bytes);
    }

    #[cold]
    fn put_in_file(&mut self, at: u64, bytes: &[u8]) {
        let (n, from) = place(at).expect("a file's address");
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
    pub(crate) fn put_by_kernel(&mut self, at: u64, bytes: &[u8]) {
        if let Some((n, from)) = place(at) {
            self.set(n, from, bytes);
        }
    }

    /// Is this in a mapping, but past the end of its file? Who uses that gets a signal, and what isn't mapped another one.
    pub fn is_past_end(&self, at: u64) -> bool {
        let Some((n, from)) = place(at) else { return false };
        let within = |f: &Mapped| f.parts.iter().any(|p| p.0 <= from && from < p.0 + p.1.next_multiple_of(PAGE));
        self.files.get(n).and_then(Option::as_ref).is_some_and(|f| within(f) && from >= f.end())
    }

    /// Can a thread use all of these? Not what isn't mapped, nor pages past the end of the file.
    pub fn is_there(&self, at: u64, count: u64) -> bool {
        let Some((n, from)) = place(at) else { return true };
        let within =
            |f: &Mapped| f.parts.iter().any(|p| p.0 <= from && from + count <= p.0 + p.1.next_multiple_of(PAGE));
        self.files.get(n).and_then(Option::as_ref).is_some_and(|f| within(f) && from + count <= f.end())
    }

    pub fn files(&self) -> impl Iterator<Item = (u64, &Mapped)> {
        self.files.iter().enumerate().filter_map(|(n, f)| Some((start(n), f.as_ref()?)))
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
        if part.0.checked_add(part.1)? > EACH - PAGE || bytes.len() as u64 > EACH - PAGE {
            return None;
        }
        let known = self.files.iter().position(|f| f.as_ref().is_some_and(|f| !private && f.of.as_ref() == Some(&of)));
        let n = known.unwrap_or_else(|| {
            let holds = match (&of, jdk) {
                (Place::Jdk(name), Some(jdk)) if !private => Holds::Jdk(jdk.clone(), name.clone()),
                _ => Holds::Bytes(in_pages(bytes.to_vec())),
            };
            self.files.push(Some(Mapped { of: (!private).then_some(of), holds, parts: vec![] }));
            self.files.len() - 1
        });
        self.files[n].as_mut().expect("it is there").parts.push(part);
        Some(start(n) + part.0)
    }

    /// False if just that wasn't mapped.
    pub fn unmap(&mut self, at: u64, count: u64) -> bool {
        let Some((n, from)) = place(at) else { return false };
        let Some(Some(f)) = self.files.get_mut(n) else { return false };
        let Some(i) = f.parts.iter().position(|p| *p == (from, count)) else { return false };
        f.parts.remove(i);
        if f.parts.is_empty() {
            self.files[n] = None;
        }
        true
    }

    /// The process has ended.
    pub(crate) fn unmap_all(&mut self) {
        self.files.iter_mut().for_each(|f| *f = None);
    }

    /// The file has this size now. Gives what is noughts since: from its end, or the end that it had, to that of a page.
    pub(crate) fn resize(&mut self, of: Node, was: u64, size: u64) -> Option<(u64, u64)> {
        let at = self.file(of)?;
        let (n, _) = place(at)?;
        if let Some(Mapped { holds: Holds::Bytes(b), .. }) = &mut self.files[n] {
            b.resize(size.next_multiple_of(PAGE) as usize, 0);
        }
        let from = was.min(size);
        Some((at + from, at + from.next_multiple_of(PAGE)))
    }

    pub(crate) fn is_touched(&self) -> bool {
        !self.touched.is_empty()
    }

    /// What stores changed since it was last asked: of which file, from where, and what is there now.
    pub(crate) fn take_touched(&mut self) -> Vec<(Node, u64, Vec<u8>)> {
        let touched = std::mem::take(&mut self.touched);
        let now = |(n, from, count): (usize, u64, u64)| {
            let f = self.files[n].as_ref()?;
            let Some(Place::Node(of)) = f.of else { return None };
            Some((of, from, f.bytes()[from as usize..(from + count) as usize].to_vec()))
        };
        touched.into_iter().filter_map(now).collect()
    }
}
