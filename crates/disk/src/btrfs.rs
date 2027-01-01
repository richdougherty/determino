//! A disk with Linux's btrfs on it, with its defaults. It has whole commits, and between them a log for `fsync`: that makes
//! the one file safe, and little else.
//!
//! - Names, sizes that a program sets and modes are in the next commit, all of them; contents are if they have arrived.
//!   What arrives brings the size that the file has then. So a page before it, or behind it, that hasn't arrived reads
//!   as noughts after a failure.
//! - `fsync` waits for the file's pages and writes it into the log: contents, size, and all its names. Folders above it
//!   go along if they are new. If the file has got or lost a name since the last commit, so do all names in the folders
//!   that it is in, and new files under those as empty ones.
//! - `fsync` of a folder does that for its names. If something was moved out of it that the log doesn't know, all is
//!   committed instead.
//! - What is in the log already changes its name there too, when it does; the next `fsync` of anything makes that safe.
//! - After a failure there is the last commit, and over it the log as the last `fsync` left it.
//!
//! From Linux 6.18 (`inode.c`, `file.c`, `tree-log.c`), read for facts. Simple: pages arrive one by one, no limit of
//! room, and the log is never given up for reasons of its own; a commit may come before an `fsync` anyway.

use crate::attributes::Attributes;
use crate::{File, FileKind, Node, Owner};
use determino_base::shared::Shared;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

type Nodes = BTreeMap<Node, File>;

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Contents {
    size: usize,
    blocks: BTreeMap<u32, Shared<Vec<u8>>>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Stored {
    /// A folder's names.
    names: Option<BTreeMap<String, Node>>,
    contents: Contents,
    mode: u32,
    #[serde(default, skip_serializing_if = "Owner::is_root")]
    owner: Owner,
    changed: i64,
    attributes: Attributes,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Btrfs {
    pub page: usize,
    /// Pages that aren't on the disk as they are in memory.
    waiting: BTreeMap<Node, BTreeSet<u32>>,
    /// What the next commit would have of each file's contents.
    contents: BTreeMap<Node, Contents>,
    /// What there is after a failure now.
    safe: BTreeMap<Node, Stored>,
    /// What there would be if the log were written now: as `safe`, but for these.
    logged: BTreeMap<Node, Stored>,
    apart: BTreeSet<Node>,
    // Since the last commit:
    /// Changed.
    changed: BTreeSet<Node>,
    /// Changed, and not made safe by an `fsync` of its own.
    unsafe_yet: BTreeSet<Node>,
    /// Written into the log.
    in_log: BTreeSet<Node>,
    /// It lost a name or got another; a folder: something was moved out of it.
    moved: BTreeSet<Node>,
    /// The log can't tell what was done: the next `fsync` commits.
    no_log: bool,
    /// The names of each folder at the last commit; files have none.
    committed: BTreeMap<Node, BTreeMap<String, Node>>,
}

/// The log can't say it.
struct Commit;

fn names(nodes: &Nodes, d: Node) -> Option<&BTreeMap<String, Node>> {
    match &nodes.get(&d)?.what {
        FileKind::Directory(names) => Some(names),
        FileKind::File(_) => None,
    }
}

impl Btrfs {
    /// All that there is is safe.
    pub fn new(page: usize, nodes: &Nodes) -> Btrfs {
        let mut b = Btrfs {
            page,
            waiting: BTreeMap::new(),
            contents: BTreeMap::new(),
            safe: BTreeMap::new(),
            logged: BTreeMap::new(),
            apart: BTreeSet::new(),
            changed: nodes.keys().copied().collect(),
            unsafe_yet: BTreeSet::new(),
            in_log: BTreeSet::new(),
            moved: BTreeSet::new(),
            no_log: false,
            committed: BTreeMap::new(),
        };
        for (n, f) in nodes {
            if let FileKind::File(bytes) = &f.what {
                let blocks = bytes.chunks(page).enumerate().map(|(p, b)| (p as u32, b.to_vec().into())).collect();
                b.contents.insert(*n, Contents { size: bytes.len(), blocks });
            }
        }
        b.commit(nodes);
        b
    }

    /// Changes that aren't safe, and pages that aren't on the disk.
    pub fn waiting(&self) -> (usize, usize) {
        (self.unsafe_yet.len(), self.waiting.values().map(|w| w.len()).sum())
    }

    pub fn can_commit(&self) -> bool {
        !self.changed.is_empty()
    }

    pub fn pages(&self) -> impl Iterator<Item = (Node, u32)> + '_ {
        self.waiting.iter().flat_map(|(n, pages)| pages.iter().map(|p| (*n, *p)))
    }

    /// All of it is safe, or as good as: nothing more happens to it unless a program does something.
    pub fn is_idle(&self, n: Node) -> bool {
        !self.changed.contains(&n) && !self.waiting.contains_key(&n)
    }

    /// An idle file's contents are nothing from here on.
    pub fn emptied(&mut self, n: Node) {
        self.contents.remove(&n);
        for all in [&mut self.safe, &mut self.logged] {
            all.entry(n).and_modify(|s| s.contents = Contents::default());
        }
    }

    fn touched(&mut self, n: Node) {
        self.changed.insert(n);
        self.unsafe_yet.insert(n);
    }

    // What programs do. Each is told of when `nodes` has it already.

    pub fn created(&mut self, d: Node, n: Node, directory: bool) {
        self.touched(d);
        self.touched(n);
        if !directory {
            self.contents.insert(n, Contents::default());
        }
    }

    /// The file was made just now, with these contents.
    pub fn init_file(&mut self, n: Node, bytes: &[u8]) {
        let blocks = (0..).zip(bytes.chunks(self.page).map(|b| b.to_vec().into())).collect();
        self.contents.insert(n, Contents { size: bytes.len(), blocks });
    }

    pub fn time_changed(&mut self, n: Node) {
        self.touched(n);
    }

    pub fn mode_changed(&mut self, n: Node) {
        self.touched(n);
    }

    pub fn written(&mut self, n: Node, was: usize, at: usize, end: usize) {
        let pages = self.waiting.entry(n).or_default();
        pages.extend((at / self.page) as u32..=((end - 1) / self.page) as u32);
        if at > was && !was.is_multiple_of(self.page) {
            // The rest of what was the last page is made noughts.
            pages.insert((was / self.page) as u32);
        }
        self.touched(n);
    }

    pub fn resized(&mut self, nodes: &Nodes, n: Node, was: usize, size: usize) {
        let last = (size / self.page) as u32;
        if size < was {
            let keep = size.div_ceil(self.page) as u32;
            let pages = self.waiting.entry(n).or_default();
            pages.retain(|p| *p < keep);
            // It waits for its new last page, if that was on its way.
            if keep > last && pages.contains(&last) {
                self.flush_page(nodes, n, last);
            }
            self.contents.entry(n).or_default().blocks.retain(|p, _| *p < keep);
        } else if size > was && !was.is_multiple_of(self.page) {
            self.waiting.entry(n).or_default().insert((was / self.page) as u32);
        }
        self.contents.entry(n).or_default().size = size;
        self.touched(n);
    }

    pub fn linked(&mut self, nodes: &Nodes, d: Node, n: Node) {
        self.touched(d);
        self.touched(n);
        self.moved.insert(n);
        if self.in_log.contains(&n) {
            self.no_log |= self.log_with_folders(nodes, n, false).is_err();
        }
    }

    pub fn unlinked(&mut self, (d, name): (Node, &str), n: Node) {
        self.touched(d);
        self.touched(n);
        self.moved.insert(n);
        let was_there = self.committed.get(&d).and_then(|d| d.get(name)) == Some(&n);
        if self.in_log.contains(&d) || self.in_log.contains(&n) && !was_there {
            self.unlog(d, name, n);
        }
    }

    /// `old`: what had the new name.
    pub fn renamed(&mut self, nodes: &Nodes, from: (Node, &str), to: (Node, &str), n: Node, old: Option<Node>) {
        let known = self.in_log.contains(&n) || self.in_log.contains(&from.0);
        if let Some(old) = old {
            self.unlinked(to, old);
        }
        [from.0, to.0, n].into_iter().for_each(|n| self.touched(n));
        self.moved.insert(n);
        if !known {
            self.moved.insert(from.0);
            return;
        }
        if self.in_log.contains(&from.0) {
            self.unlog(from.0, from.1, n);
        }
        self.no_log |= self.log_with_folders(nodes, n, false).is_err();
    }

    pub fn gone(&mut self, n: Node) {
        self.waiting.remove(&n);
        self.contents.remove(&n);
        self.changed.insert(n);
    }

    // The way to the disk.

    /// A page is on the disk; false if it was already.
    pub fn flush_page(&mut self, nodes: &Nodes, n: Node, p: u32) -> bool {
        let Some(FileKind::File(bytes)) = nodes.get(&n).map(|f| &f.what) else { return false };
        let Some(pages) = self.waiting.get_mut(&n).filter(|w| w.contains(&p)) else { return false };
        pages.remove(&p);
        if pages.is_empty() {
            self.waiting.remove(&n);
        }
        let at = p as usize * self.page;
        let block = bytes[at.min(bytes.len())..(at + self.page).min(bytes.len())].to_vec();
        let c = self.contents.entry(n).or_default();
        c.blocks.insert(p, block.into());
        c.size = bytes.len();
        self.touched(n);
        true
    }

    fn stored(&self, nodes: &Nodes, n: Node) -> Option<Stored> {
        let f = nodes.get(&n)?;
        let contents = self.contents.get(&n).cloned().unwrap_or_default();
        Some(Stored {
            names: names(nodes, n).cloned(),
            contents,
            mode: f.mode,
            owner: f.owner,
            changed: f.changed,
            attributes: f.attributes.clone(),
        })
    }

    pub fn commit(&mut self, nodes: &Nodes) {
        for n in std::mem::take(&mut self.changed) {
            match self.stored(nodes, n) {
                Some(s) => {
                    self.committed.insert(n, s.names.clone().unwrap_or_default());
                    self.logged.insert(n, s.clone());
                    self.safe.insert(n, s);
                }
                None => {
                    self.committed.remove(&n);
                    self.logged.remove(&n);
                    self.safe.remove(&n);
                }
            }
        }
        for all in [&mut self.apart, &mut self.unsafe_yet, &mut self.in_log, &mut self.moved] {
            all.clear();
        }
        self.no_log = false;
    }

    pub fn sync(&mut self, nodes: &Nodes, n: Node) {
        while let Some(p) = self.waiting.get(&n).and_then(|w| w.first().copied()) {
            self.flush_page(nodes, n, p);
        }
        if !self.unsafe_yet.contains(&n) {
            return;
        }
        if self.log_with_folders(nodes, n, true).is_err() || self.no_log {
            return self.commit(nodes);
        }
        self.unsafe_yet.remove(&n);
        for n in std::mem::take(&mut self.apart) {
            match self.logged.get(&n) {
                Some(s) => self.safe.insert(n, s.clone()),
                None => self.safe.remove(&n),
            };
        }
    }

    // The log.

    /// A name leads nowhere any more.
    fn unlog(&mut self, d: Node, name: &str, n: Node) {
        if let Some(names) = self.logged.get_mut(&d).and_then(|d| d.names.as_mut()) {
            if names.get(name) == Some(&n) {
                names.remove(name);
                self.apart.insert(d);
            }
        }
    }

    /// `all`: for an `fsync` of it; if not, for a new name of it.
    fn log_with_folders(&mut self, nodes: &Nodes, n: Node, all: bool) -> Result<(), Commit> {
        self.log(nodes, n, all)?;
        if all && names(nodes, n).is_some() {
            self.log_new_below(nodes, n)?;
        }
        if self.moved.contains(&n) {
            for (d, _) in names_of(nodes, n) {
                if self.is_to_log(nodes, d) {
                    self.log(nodes, d, true)?;
                    if all {
                        self.log_new_below(nodes, d)?;
                    }
                }
            }
        }
        Ok(())
    }

    fn is_to_log(&self, nodes: &Nodes, n: Node) -> bool {
        let is_changed = names(nodes, n).is_none() || self.changed.contains(&n);
        is_changed && !self.in_log.contains(&n)
    }

    /// What got its name in this folder since the last commit has to be there too; and so on with folders among it.
    fn log_new_below(&mut self, nodes: &Nodes, d: Node) -> Result<(), Commit> {
        for (name, n) in names(nodes, d).into_iter().flatten() {
            let was_there = self.committed.get(&d).and_then(|d| d.get(name)) == Some(n);
            if !was_there && self.is_to_log(nodes, *n) {
                let is_folder = names(nodes, *n).is_some();
                self.log(nodes, *n, is_folder)?;
                if is_folder {
                    self.log_new_below(nodes, *n)?;
                }
            }
        }
        Ok(())
    }

    /// With contents, or a folder's names, if `all`; if not, only that it is there and what it is called.
    fn log(&mut self, nodes: &Nodes, n: Node, all: bool) -> Result<(), Commit> {
        let folder = names(nodes, n);
        if all && folder.is_some() && self.moved.contains(&n) {
            return Err(Commit);
        }
        if names_of(nodes, n).is_empty() && n != crate::ROOT {
            return Ok(());
        }
        let mut now = self.stored(nodes, n).expect("it has a name");
        let was = self.logged.remove(&n);
        // Where a link leads is in the log always: Linux has no empty links.
        if !all && !nodes[&n].is_link() {
            now.contents = was.as_ref().map(|w| w.contents.clone()).unwrap_or_default();
            now.names = folder.map(|_| was.and_then(|w| w.names).unwrap_or_default());
        }
        self.logged.insert(n, now);
        self.in_log.insert(n);
        self.apart.insert(n);
        self.log_names(nodes, n)
    }

    /// It has the names that it has now, and no others.
    fn log_names(&mut self, nodes: &Nodes, n: Node) -> Result<(), Commit> {
        let now = names_of(nodes, n);
        let folders = self.logged.iter_mut().filter_map(|(d, s)| Some((*d, s.names.as_mut()?)));
        for (d, names) in folders {
            let before = names.len();
            names.retain(|name, to| *to != n || now.contains(&(d, name.clone())));
            if names.len() != before {
                self.apart.insert(d);
            }
        }
        for (d, name) in now {
            if !self.logged.contains_key(&d) {
                self.log(nodes, d, false)?;
            }
            let names = self.logged.get_mut(&d).and_then(|d| d.names.as_mut()).expect("a folder");
            let other = names.insert(name, n);
            if other == Some(n) {
                continue;
            }
            self.apart.insert(d);
            // Who had it has another name now, or none.
            if let Some(other) = other.filter(|o| self.is_to_log(nodes, *o)) {
                self.log(nodes, other, false)?;
            }
        }
        Ok(())
    }

    /// What there is after a failure.
    pub fn after_failure(&self, root: Node) -> Nodes {
        let is_there = |d: &BTreeMap<String, Node>| -> BTreeMap<String, Node> {
            d.iter().filter(|n| self.safe.contains_key(n.1)).map(|(name, n)| (name.clone(), *n)).collect()
        };
        let mut nodes = Nodes::new();
        let mut to_do = vec![root];
        while let Some(n) = to_do.pop() {
            if let Some(f) = nodes.get_mut(&n) {
                f.names += 1;
                continue;
            }
            let s = &self.safe[&n];
            let what = match &s.names {
                Some(names) => {
                    let names = is_there(names);
                    to_do.extend(names.values());
                    FileKind::Directory(names)
                }
                None => {
                    let c = &s.contents;
                    let mut bytes = vec![0; c.size];
                    for (p, b) in &c.blocks {
                        let at = (*p as usize * self.page).min(c.size);
                        let end = (at + b.len()).min(c.size);
                        bytes[at..end].copy_from_slice(&b[..end - at]);
                    }
                    FileKind::File(bytes.into())
                }
            };
            nodes.insert(
                n,
                File {
                    what,
                    names: 1,
                    mode: s.mode,
                    owner: s.owner,
                    changed: s.changed,
                    attributes: s.attributes.clone(),
                    streams: BTreeMap::new(),
                },
            );
        }
        nodes
    }
}

/// The names of a file, each with its folder.
fn names_of(nodes: &Nodes, n: Node) -> Vec<(Node, String)> {
    let folders = nodes.iter().filter_map(|(d, f)| match &f.what {
        FileKind::Directory(names) => Some((*d, names)),
        FileKind::File(_) => None,
    });
    folders.flat_map(|(d, names)| names.iter().filter(|x| *x.1 == n).map(move |x| (d, x.0.clone()))).collect()
}
