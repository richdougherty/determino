//! A disk with macOS's APFS on it, and a drive with a memory of its own: what the kernel hands to the drive isn't safe
//! before the drive has written it, and that goes in any order.
//!
//! - `fsync`, which is Java's `FileDescriptor.sync`, hands over the file's pages and nothing else. So do `msync` and each
//!   write to a file that was opened to be always safe. The file's new size, its name and where its pages are stay in
//!   memory: what was added to a file is lost with the power though it was synced.
//! - Those are handed over by `F_FULLFSYNC`, Java's `FileChannel.force`, all of them of all files; it then waits until the
//!   drive has written all that it was given. Or by the system itself: every 30 s on a real one, here at any time.
//! - What was done to names, sizes and modes is there up to one moment, all of it. A page that isn't there reads as it was
//!   before, or as noughts where the file had nothing. A copy that the file system made shares its pages, until
//!   one of the two is written to.
//!
//! APFS has no open source. The first two were seen on macOS 26 in a virtual machine, in what it asked of its disk and in
//! what was left when it was killed. That what the drive has isn't safe yet is from Apple's manual pages; whether a Mac
//! tells its drive to write all wasn't seen there. That pages go one by one is an assumption.

use crate::attributes::Attributes;
use crate::{Contents, File, FileKind, Node, Owner};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

type Nodes = BTreeMap<Node, File>;
/// Of a file's pages: where on the disk each is. Those that aren't here are noughts.
type Places = BTreeMap<u32, u32>;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Stored {
    /// A folder's names.
    names: Option<BTreeMap<String, Node>>,
    size: usize,
    mode: u32,
    #[serde(default, skip_serializing_if = "Owner::is_root")]
    owner: Owner,
    changed: i64,
    attributes: Attributes,
}

/// All that isn't contents, at one moment.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Tree {
    files: BTreeMap<Node, Stored>,
    places: BTreeMap<Node, Places>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Given {
    Page { place: u32, bytes: Vec<u8> },
    Tree(Tree),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Apfs {
    pub page: usize,
    count: u32,
    /// Pages that the drive doesn't have as they are in memory.
    waiting: BTreeSet<(Node, u32)>,
    places: BTreeMap<Node, Places>,
    /// Places that two files have had: who writes takes another.
    shared: BTreeSet<u32>,
    /// Something but contents was changed since the drive was told.
    changed: bool,
    /// What the drive has only in its own memory, the oldest first.
    given: BTreeMap<u32, Given>,
    /// What is safe; and which of those that were given its names are from.
    safe: Tree,
    since: u32,
    pages: BTreeMap<u32, Vec<u8>>,
}

impl Tree {
    fn of(nodes: &Nodes, places: &BTreeMap<Node, Places>) -> Tree {
        let stored = |f: &File| {
            let (names, size) = match &f.what {
                FileKind::Directory(names) => (Some(names.clone()), 0),
                FileKind::File(b) => (None, b.len()),
            };
            Stored { names, size, mode: f.mode, owner: f.owner, changed: f.changed, attributes: f.attributes.clone() }
        };
        Tree { files: nodes.iter().map(|(n, f)| (*n, stored(f))).collect(), places: places.clone() }
    }
}

impl Apfs {
    /// All that there is is safe.
    pub fn new(page: usize, nodes: &Nodes) -> Apfs {
        let mut a = Apfs {
            page,
            count: 0,
            waiting: BTreeSet::new(),
            places: BTreeMap::new(),
            shared: BTreeSet::new(),
            changed: false,
            given: BTreeMap::new(),
            safe: Tree::default(),
            since: 0,
            pages: BTreeMap::new(),
        };
        for (n, f) in nodes {
            if let FileKind::File(b) = &f.what {
                a.written(*n, 0, b.len());
            }
        }
        for (n, p) in a.pages().collect::<Vec<_>>() {
            a.enqueue_page(nodes, n, p);
        }
        a.commit(nodes);
        a.flush_all();
        a
    }

    // What is done to files, after it was done.

    pub fn changed(&mut self) {
        self.changed = true;
    }

    /// The file was made just now, with these contents.
    pub fn init_file(&mut self, n: Node, bytes: &[u8]) {
        self.written(n, 0, bytes.len());
        for (p, b) in (0..).zip(bytes.chunks(self.page)) {
            self.waiting.remove(&(n, p));
            self.pages.insert(self.places[&n][&p], b.to_vec());
        }
    }

    pub fn written(&mut self, n: Node, from: usize, to: usize) {
        if from == to {
            return;
        }
        self.changed = true;
        for p in (from / self.page) as u32..=((to - 1) / self.page) as u32 {
            self.waiting.insert((n, p));
            let places = self.places.entry(n).or_default();
            if places.get(&p).is_none_or(|at| self.shared.contains(at)) {
                self.count += 1;
                places.insert(p, self.count);
            }
        }
    }

    /// A page that is cut goes elsewhere, so that nobody finds what was behind the cut.
    pub fn resized(&mut self, n: Node, was: usize, size: usize) {
        self.changed = true;
        if size < was {
            let end = (size / self.page) as u32;
            let places = self.places.entry(n).or_default();
            let cut = !size.is_multiple_of(self.page) && places.contains_key(&end);
            places.retain(|p, _| *p < end);
            self.waiting.retain(|w| w.0 != n || w.1 < end);
            if cut {
                self.written(n, size - 1, size);
            }
        }
    }

    pub fn copied(&mut self, from: Node, to: Node) {
        self.changed = true;
        let places = self.places.get(&from).cloned().unwrap_or_default();
        self.shared.extend(places.values());
        self.places.insert(to, places);
        let waiting: Vec<_> = self.waiting.iter().filter(|w| w.0 == from).map(|w| (to, w.1)).collect();
        self.waiting.extend(waiting);
    }

    pub fn gone(&mut self, n: Node) {
        self.changed = true;
        self.places.remove(&n);
        self.waiting.retain(|w| w.0 != n);
    }

    // What the kernel and the drive do.

    pub fn pages(&self) -> impl Iterator<Item = (Node, u32)> + '_ {
        self.waiting.iter().copied()
    }

    pub fn can_commit(&self) -> bool {
        self.changed
    }

    /// What the drive can write, by number.
    pub fn given(&self) -> impl Iterator<Item = u32> + '_ {
        self.given.keys().copied()
    }

    /// The drive is given a page.
    pub fn enqueue_page(&mut self, nodes: &Nodes, n: Node, p: u32) -> bool {
        if !self.waiting.remove(&(n, p)) {
            return false;
        }
        let Some(FileKind::File(b)) = nodes.get(&n).map(|f| &f.what) else { return false };
        let at = (p as usize * self.page).min(b.len());
        let bytes = b[at..(at + self.page).min(b.len())].to_vec();
        let place = self.places[&n][&p];
        // Its memory has each place once.
        self.given.retain(|_, g| !matches!(g, Given::Page { place: q, .. } if *q == place));
        self.count += 1;
        self.given.insert(self.count, Given::Page { place, bytes });
        true
    }

    /// The drive is given all that was done to names, sizes and modes.
    pub fn commit(&mut self, nodes: &Nodes) -> bool {
        if self.changed {
            self.count += 1;
            self.given.insert(self.count, Given::Tree(Tree::of(nodes, &self.places)));
        }
        std::mem::take(&mut self.changed)
    }

    /// The drive writes one thing that it was given.
    pub fn flush_one(&mut self, number: u32) -> bool {
        match self.given.remove(&number) {
            None => return false,
            Some(Given::Page { place, bytes }) => _ = self.pages.insert(place, bytes),
            // An older one than it has: nobody will look at that.
            Some(Given::Tree(_)) if number < self.since => {}
            Some(Given::Tree(tree)) => {
                (self.safe, self.since) = (tree, number);
                // What nobody can come to any more.
                let trees =
                    self.given.values().filter_map(|g| if let Given::Tree(t) = g { Some(&t.places) } else { None });
                let all = [&self.places, &self.safe.places].into_iter().chain(trees);
                let used: BTreeSet<u32> = all.flat_map(|p| p.values()).flat_map(|p| p.values()).copied().collect();
                self.pages.retain(|p, _| used.contains(p));
                self.shared.retain(|p| used.contains(p));
            }
        }
        true
    }

    /// These pages of the file are given to the drive.
    pub fn fsync(&mut self, nodes: &Nodes, of: Node, pages: std::ops::RangeInclusive<u32>) {
        let among: Vec<_> = self.pages().filter(|(n, p)| *n == of && pages.contains(p)).collect();
        for (n, p) in among {
            self.enqueue_page(nodes, n, p);
        }
    }

    /// The drive writes all that it was given.
    pub fn flush_all(&mut self) {
        while let Some(first) = self.given.keys().next().copied() {
            self.flush_one(first);
        }
    }

    /// Of a safe file.
    fn contents(&self, n: Node, size: usize) -> Vec<u8> {
        let mut bytes = vec![0; size];
        for (p, place) in self.safe.places.get(&n).into_iter().flatten() {
            let at = (*p as usize * self.page).min(size);
            if let Some(b) = self.pages.get(place) {
                let end = (at + b.len()).min(size);
                bytes[at..end].copy_from_slice(&b[..end - at]);
            }
        }
        bytes
    }

    /// The power failed.
    pub fn after_failure(&self, root: Node) -> Nodes {
        let mut names: BTreeMap<Node, u32> = BTreeMap::from([(root, 1)]);
        for n in self.safe.files.values().filter_map(|f| f.names.as_ref()).flat_map(|d| d.values()) {
            *names.entry(*n).or_default() += 1;
        }
        let named = self.safe.files.iter().filter_map(|(n, f)| Some((*n, f, *names.get(n)?)));
        let file = |(n, f, names): (Node, &Stored, u32)| {
            let what = match &f.names {
                Some(d) => FileKind::Directory(d.clone()),
                None => FileKind::File(self.contents(n, f.size).into()),
            };
            (
                n,
                File {
                    what,
                    names,
                    mode: f.mode,
                    owner: f.owner,
                    changed: f.changed,
                    attributes: f.attributes.clone(),
                    streams: BTreeMap::new(),
                },
            )
        };
        named.map(file).collect()
    }

    /// What could be there if the power failed now, the kernel and the drive having done any part of what waits before: the
    /// first is that where they did none. `of` picks files by the names that are left; only those get their contents.
    /// None: there are more than so many. Without a number, only some of them.
    ///
    /// The drive writes pages, and all that isn't contents as it was at some moment, in any order. So each of those moments
    /// goes with each choice of what was written to each page.
    pub fn after_failures(
        &self,
        nodes: &Nodes,
        root: Node,
        most: Option<usize>,
        of: impl Fn(&Nodes) -> Vec<(String, Node)>,
    ) -> Option<Vec<Contents>> {
        let mut trees = vec![self.safe.clone()];
        trees.extend(self.given.iter().filter(|g| *g.0 > self.since).filter_map(|g| match g.1 {
            Given::Tree(t) => Some(t.clone()),
            Given::Page { .. } => None,
        }));
        if self.changed {
            trees.push(Tree::of(nodes, &self.places));
        }
        // What each place can have that isn't safe there: as the drive was given it, and as it is in memory.
        let mut later: BTreeMap<u32, BTreeSet<Vec<u8>>> = BTreeMap::new();
        for g in self.given.values() {
            if let Given::Page { place, bytes } = g {
                later.entry(*place).or_default().insert(bytes.clone());
            }
        }
        for (n, p) in &self.waiting {
            if let Some(FileKind::File(b)) = nodes.get(n).map(|f| &f.what) {
                let at = (*p as usize * self.page).min(b.len());
                let bytes = b[at..(at + self.page).min(b.len())].to_vec();
                later.entry(self.places[n][p]).or_default().insert(bytes);
            }
        }
        let (mut out, mut known) = (Vec::new(), BTreeSet::new());
        for safe in trees {
            let mut then = Apfs { safe, ..self.clone() };
            let files = of(&then.after_failure(root));
            let of_files = files.iter().filter_map(|f| then.safe.places.get(&f.1)).flat_map(|p| p.values());
            let open: Vec<(u32, Vec<Option<Vec<u8>>>)> = of_files
                .collect::<BTreeSet<_>>()
                .into_iter()
                .filter_map(|p| Some((*p, later.get(p)?.iter().cloned().map(Some))))
                .map(|(p, later)| {
                    // Two that read the same are one choice: else a file of noughts has as many as there are sets of pages.
                    let mut known = BTreeSet::new();
                    let read = |b: &Option<Vec<u8>>| {
                        let mut page = b.clone().unwrap_or_default();
                        page.resize(self.page.max(page.len()), 0);
                        page
                    };
                    let all = std::iter::once(self.pages.get(&p).cloned()).chain(later);
                    (p, all.filter(|b| known.insert(read(b))).collect::<Vec<_>>())
                })
                .filter(|(_, all)| all.len() > 1)
                .collect();
            let counts: Vec<usize> = open.iter().map(|o| o.1.len()).collect();
            let choices: &mut dyn Iterator<Item = Vec<usize>> =
                if most.is_some() { &mut each_choice(counts) } else { &mut some_choices(&counts).into_iter() };
            for choice in choices {
                for ((place, all), i) in open.iter().zip(&choice) {
                    match &all[*i] {
                        Some(b) => _ = then.pages.insert(*place, b.clone()),
                        None => _ = then.pages.remove(place),
                    }
                }
                let contents = files.iter().map(|(path, n)| {
                    let f = &then.safe.files[n];
                    (path.clone(), f.names.is_none().then(|| then.contents(*n, f.size)))
                });
                let contents: Contents = contents.collect();
                if known.insert(contents.clone()) {
                    out.push(contents);
                }
                if most.is_some_and(|most| out.len() > most) {
                    return None;
                }
            }
        }
        Some(out)
    }

    /// For who looks at it: pages that the drive wasn't given, and things that it has but didn't write.
    pub fn waiting(&self) -> (usize, usize) {
        (self.waiting.len(), self.given.len())
    }
}

/// Every way to choose one of so many things for each place, as one counts.
fn each_choice(counts: Vec<usize>) -> impl Iterator<Item = Vec<usize>> {
    std::iter::successors(Some(vec![0; counts.len()]), move |last: &Vec<usize>| {
        let i = (0..counts.len()).find(|i| last[*i] + 1 < counts[*i])?;
        let mut next = last.clone();
        next[i] += 1;
        next[..i].fill(0);
        Some(next)
    })
}

/// Some of them: the first of all and the newest of all, in order from one to the other; and each thing alone among the
/// first, and among the newest.
fn some_choices(counts: &[usize]) -> Vec<Vec<usize>> {
    let (first, newest) = (vec![0; counts.len()], counts.iter().map(|c| c - 1).collect::<Vec<_>>());
    let mut out: Vec<_> = (0..=counts.len()).map(|n| [&newest[..n], &first[n..]].concat()).collect();
    for (i, count) in counts.iter().enumerate() {
        for (others, which) in [(&first, 1..*count), (&newest, 0..count - 1)] {
            out.extend(which.map(|w| {
                let mut choice = others.clone();
                choice[i] = w;
                choice
            }));
        }
    }
    out
}
