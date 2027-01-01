//! The files of a machine's disk as data: as programs see them, and as they would be if the power failed now.

use crate::disk::{Disk, File, FileKind, Node, Owner, PageState};
use crate::world::World;
use std::collections::BTreeMap;

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct FileState {
    pub path: String,
    pub inode: Node,
    /// `file`, `directory` or `symlink`.
    pub kind: &'static str,
    pub mode: u32,
    /// How many names lead to it.
    pub links: u32,
    /// The numbers of the user and the group that it belongs to.
    pub owner: Owner,
    pub size: usize,
    /// In nanoseconds since 1970.
    pub modified: i64,
    /// Pages of the page cache that aren't on the disk as they are here.
    pub dirty_pages: Vec<(u32, PageState)>,
    /// A power failure now would leave the name, the contents, the mode and the owner as they are.
    pub is_durable: bool,
    /// The size after a power failure now. None: there would be no file of this name.
    pub durable_size: Option<usize>,
    /// Programs don't see it any more, but a power failure now would bring it back.
    pub is_unlinked: bool,
}

impl std::fmt::Display for FileState {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        let kind = match self.kind {
            "directory" => 'd',
            "symlink" => 'l',
            _ => '-',
        };
        let bit = |b: u32| if self.mode >> b & 1 != 0 { ['x', 'w', 'r'][b as usize % 3] } else { '-' };
        write!(f, "{kind}{} {}: inode {}", (0..9).rev().map(bit).collect::<String>(), self.path, self.inode)?;
        if self.kind == "file" {
            write!(f, ", {} bytes", self.size)?;
            if self.links > 1 {
                write!(f, ", {} links", self.links)?;
            }
        }
        for (state, name) in [(PageState::Dirty, "dirty"), (PageState::Writeback, "writeback")] {
            match self.dirty_pages.iter().filter(|p| p.1 == state).count() {
                0 => {}
                1 => write!(f, ", 1 page {name}")?,
                n => write!(f, ", {n} pages {name}")?,
            }
        }
        match self.durable_size {
            _ if self.is_unlinked => write!(f, ", removed, removal not durable"),
            _ if self.is_durable => Ok(()),
            None => write!(f, ", not on disk"),
            Some(n) if self.kind == "file" => write!(f, ", contents, mode, or owner not durable ({n} bytes on disk)"),
            Some(_) => write!(f, ", contents, mode, or owner not durable"),
        }
    }
}

fn kind_of(f: &File) -> &'static str {
    match f.what {
        FileKind::Directory(_) => "directory",
        _ if f.is_link() => "symlink",
        _ => "file",
    }
}

fn size_of(f: &File) -> usize {
    match &f.what {
        FileKind::File(b) => b.len(),
        FileKind::Directory(_) => 0,
    }
}

fn is_same(a: &File, b: &File) -> bool {
    let contents = match (&a.what, &b.what) {
        (FileKind::File(a), FileKind::File(b)) => a == b,
        // The names in it are files of their own here.
        (FileKind::Directory(_), FileKind::Directory(_)) => true,
        _ => false,
    };
    contents && (a.mode, a.owner) == (b.mode, b.owner)
}

impl World {
    /// The files of a machine at and under a path, sorted by path. Not those of the JDK. `None`: no such machine.
    pub fn list_files(&self, m: u32, under: &str) -> Option<Vec<FileState>> {
        let disk = &self.machines.get(m as usize)?.disk;
        let mut after = disk.clone();
        after.power_fail();
        Some(files_of(disk, &after, under))
    }
}

fn files_of(disk: &Disk, after: &Disk, under: &str) -> Vec<FileState> {
    let under = under.trim_end_matches('/');
    let is_in = |path: &str| path.strip_prefix(under).is_some_and(|rest| rest.is_empty() || rest.starts_with('/'));
    let mut durable: BTreeMap<String, (Node, &File)> =
        after.all().into_iter().filter(|(path, ..)| is_in(path)).map(|(path, n, f)| (path, (n, f))).collect();
    let mut pages = disk.dirty_pages();
    let state = |path: String, inode, f: &File| FileState {
        path,
        inode,
        kind: kind_of(f),
        mode: f.mode & 0o7777,
        links: f.names,
        owner: f.owner,
        size: size_of(f),
        modified: f.changed,
        dirty_pages: vec![],
        is_durable: false,
        durable_size: None,
        is_unlinked: false,
    };
    let mut all: Vec<FileState> = vec![];
    for (path, n, f) in disk.all().into_iter().filter(|(path, ..)| is_in(path)) {
        let then = durable.remove(&path);
        all.push(FileState {
            dirty_pages: if f.names > 1 { pages.get(&n).cloned() } else { pages.remove(&n) }.unwrap_or_default(),
            is_durable: then.is_some_and(|(_, then)| is_same(f, then)),
            durable_size: then.map(|(_, then)| size_of(then)),
            ..state(path, n, f)
        });
    }
    for (path, (n, f)) in durable {
        all.push(FileState { durable_size: Some(size_of(f)), is_unlinked: true, ..state(path, n, f) });
    }
    all.sort_by(|a, b| a.path.cmp(&b.path));
    all
}
