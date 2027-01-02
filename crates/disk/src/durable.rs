//! What a disk has of its files, which is what outlasts the power: pages and changes on their way to it, `fsync`, and
//! what is left when the power fails.

use super::*;
use crate::apfs::Apfs;
use crate::btrfs::Btrfs;
use determino_base::shared::Shared;
use std::collections::{BTreeMap, HashSet, VecDeque};

/// Of a page of the page cache that isn't on the disk as it is there.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum PageState {
    Dirty,
    /// On its way: a block of the disk is chosen.
    Writeback,
}

impl Disk {
    /// From here on as ext4 does; what there is now is safe.
    pub fn with_ext4(&mut self, page: usize) {
        self.ext4 = Some(Ext4 {
            page,
            kept: Shared::default(),
            journal: Vec::new(),
            arrived: BTreeMap::new(),
            count: 0,
            files: Shared::default(),
            blocks: BTreeMap::new(),
        });
        self.settle();
    }

    /// From here on as btrfs does; what there is now is safe.
    pub fn with_btrfs(&mut self, page: usize) {
        self.btrfs = Some(Btrfs::new(page, &self.nodes));
    }

    /// From here on as macOS's APFS does, on a drive that has a memory; what there is now is safe.
    pub fn with_apfs(&mut self, page: usize) {
        self.apfs = Some(Apfs::new(page, &self.nodes));
    }

    /// All that there is is safe, as if for a long time nothing had been done.
    pub fn settle(&mut self) {
        if let Some(b) = &mut self.btrfs {
            *b = Btrfs::new(b.page, &self.nodes);
        }
        if let Some(a) = &mut self.apfs {
            *a = Apfs::new(a.page, &self.nodes);
        }
        let Some(e) = &mut self.ext4 else { return };
        (e.kept, e.journal, e.arrived) = Default::default();
        (e.files, e.blocks) = Default::default();
        for (n, f) in &self.nodes {
            let (names, size) = match &f.what {
                FileKind::Directory(d) => (Some(d.clone()), 0),
                FileKind::File(b) => {
                    let pages = b.chunks(e.page).enumerate().map(|(p, b)| (p as u32, b.to_vec()));
                    e.blocks.insert(*n, pages.collect::<BTreeMap<_, _>>().into());
                    let placed = (0..b.len().div_ceil(e.page) as u32).collect();
                    e.kept.insert(*n, Kept { size: b.len(), placed, ..Kept::default() });
                    (None, b.len())
                }
            };
            e.files.insert(
                *n,
                Safe {
                    names,
                    streams: f.streams.clone(),
                    size,
                    mode: f.mode,
                    owner: f.owner,
                    changed: f.changed,
                    attributes: f.attributes.clone(),
                },
            );
        }
    }

    /// What can happen by itself now.
    pub fn pending_actions(&self) -> Vec<BackgroundOp> {
        if let Some(b) = &self.btrfs {
            let commit = b.can_commit().then_some(BackgroundOp::Commit);
            return b.pages().map(|(n, p)| BackgroundOp::Page(n, p)).chain(commit).collect();
        }
        if let Some(a) = &self.apfs {
            let commit = a.can_commit().then_some(BackgroundOp::Commit);
            return a
                .pages()
                .map(|(n, p)| BackgroundOp::Page(n, p))
                .chain(commit)
                .chain(a.given().map(BackgroundOp::Written))
                .collect();
        }
        let Some(e) = &self.ext4 else { return Vec::new() };
        let mut out = Vec::new();
        for (n, k) in &e.kept {
            if k.pages.values().any(|p| *p == Page::Delayed) {
                out.push(BackgroundOp::Send(*n));
            }
            out.extend(k.pages.iter().filter(|p| *p.1 != Page::Delayed).map(|(p, _)| BackgroundOp::Page(*n, *p)));
        }
        if !e.journal.is_empty() {
            out.push(BackgroundOp::Commit);
        }
        out
    }

    /// The pages of each file that aren't on the disk as they are in memory.
    pub fn dirty_pages(&self) -> BTreeMap<Node, Vec<(u32, PageState)>> {
        let mut all: BTreeMap<Node, Vec<(u32, PageState)>> = BTreeMap::new();
        if let Some(e) = &self.ext4 {
            for (n, k) in e.kept.iter().filter(|(_, k)| !k.pages.is_empty()) {
                let state = |p: &Page| if *p == Page::Delayed { PageState::Dirty } else { PageState::Writeback };
                all.insert(*n, k.pages.iter().map(|(p, is)| (*p, state(is))).collect());
            }
        }
        let btrfs = self.btrfs.iter().flat_map(|b| b.pages());
        let apfs = self.apfs.iter().flat_map(|a| a.pages());
        btrfs.chain(apfs).for_each(|(n, p)| all.entry(n).or_default().push((p, PageState::Dirty)));
        all
    }

    /// Bytes in a page.
    pub fn page(&self) -> u64 {
        let of = [
            self.ext4.as_ref().map(|e| e.page),
            self.btrfs.as_ref().map(|b| b.page),
            self.apfs.as_ref().map(|a| a.page),
        ];
        of.into_iter().flatten().next().unwrap_or(4096) as u64
    }

    /// Does it; false if it can't happen now.
    pub fn step_action(&mut self, what: BackgroundOp) -> bool {
        if let Some(b) = &mut self.btrfs {
            return match what {
                BackgroundOp::Send(_) | BackgroundOp::Written(_) => false,
                BackgroundOp::Page(n, p) => b.flush_page(&self.nodes, n, p),
                BackgroundOp::Commit => {
                    if !b.can_commit() {
                        return false;
                    }
                    b.commit(&self.nodes);
                    true
                }
            };
        }
        if let Some(a) = &mut self.apfs {
            return match what {
                BackgroundOp::Send(_) => false,
                BackgroundOp::Page(n, p) => a.enqueue_page(&self.nodes, n, p),
                BackgroundOp::Commit => a.commit(&self.nodes),
                BackgroundOp::Written(number) => a.flush_one(number),
            };
        }
        let Some(e) = &mut self.ext4 else { return false };
        match what {
            BackgroundOp::Written(_) => return false,
            BackgroundOp::Send(n) => return self.send(n, 0..=u32::MAX),
            BackgroundOp::Page(n, p) => {
                let (Some(k), Some(f)) = (e.kept.get_mut(&n), self.nodes.get(&n)) else { return false };
                let FileKind::File(b) = &f.what else { return false };
                let at = p as usize * e.page;
                let bytes = b[at.min(b.len())..(at + e.page).min(b.len())].to_vec();
                match k.pages.get(&p) {
                    // The kernel doesn't try again, and keeps what programs see.
                    Some(state) if *state != Page::Delayed && self.refuses.remove(&(n, p)) => {
                        if *state == Page::Sent {
                            k.placed.insert(p);
                            k.lost.insert(p);
                        }
                        let r = self.refused.entry(n).or_default();
                        if r.told || r.times == 0 {
                            *r = Refused { times: r.times + 1, told: false };
                        }
                    }
                    Some(Page::Sent) => {
                        e.count += 1;
                        e.arrived.insert(e.count, (n, p, bytes));
                        e.journal.push(Entry { of: n, change: Change::Placed(p, e.count) });
                        k.placed.insert(p);
                    }
                    Some(Page::Written) if k.lost.contains(&p) => {}
                    Some(Page::Written) => {
                        // Its place is the last that it was given, whether the journal says so yet or not.
                        match e.arrived.values_mut().rev().find(|a| (a.0, a.1) == (n, p)) {
                            Some(a) => a.2 = bytes,
                            None => drop(e.blocks.entry(n).or_default().insert(p, bytes)),
                        }
                    }
                    _ => return false,
                }
                k.pages.remove(&p);
            }
            BackgroundOp::Commit => {
                let Some(first) = e.journal.first().cloned() else { return false };
                if let Change::Cut { size, .. } = first.change {
                    // Contents that go before the commit.
                    let end = (size / e.page) as u32;
                    if size % e.page > 0
                        && e.kept.get(&first.of).and_then(|k| k.pages.get(&end)) == Some(&Page::Written)
                    {
                        self.step_action(BackgroundOp::Page(first.of, end));
                    }
                }
                let e = self.ext4.as_mut().expect("the same");
                e.journal.remove(0);
                e.commit(first);
            }
        }
        true
    }

    /// Those of its pages that have no place get one, and are on their way.
    pub(super) fn send(&mut self, n: Node, pages: std::ops::RangeInclusive<u32>) -> bool {
        let Some(e) = &mut self.ext4 else { return false };
        let (Some(k), Some(f)) = (e.kept.get_mut(&n), self.nodes.get(&n)) else { return false };
        let FileKind::File(b) = &f.what else { return false };
        let mut last = None;
        for (p, state) in k.pages.iter_mut().filter(|p| pages.contains(p.0) && *p.1 == Page::Delayed) {
            *state = Page::Sent;
            last = Some(*p as usize);
        }
        let Some(last) = last else { return false };
        let size = b.len().min((last + 1) * e.page);
        if size > k.size {
            k.size = size;
            e.journal.push(Entry { of: n, change: Change::Size { size, changed: f.changed } });
        }
        true
    }

    /// The drive has written these sectors of a page, and not the others yet: the page still waits. Only of one that is
    /// written over where it is, on ext4: a new page isn't there before all of it is, and btrfs writes elsewhere.
    pub fn tear(&mut self, n: Node, p: u32, from: u32, to: u32) -> bool {
        let (Some(e), Some(File { what: FileKind::File(b), .. })) = (&mut self.ext4, self.nodes.get(&n)) else {
            return false;
        };
        let (from, to) = (from as usize, to as usize);
        let Some(k) = e.kept.get(&n) else { return false };
        let is_over = k.pages.get(&p) == Some(&Page::Written) && !k.lost.contains(&p);
        if !is_over || from >= to || to > e.page || from % SECTOR != 0 || to % SECTOR != 0 {
            return false;
        }
        let at = p as usize * e.page;
        // What isn't there reads as noughts.
        let mut new = b[at.min(b.len())..(at + e.page).min(b.len())].to_vec();
        new.resize(e.page, 0);
        let there = match e.arrived.values_mut().rev().find(|a| (a.0, a.1) == (n, p)) {
            Some(a) => &mut a.2,
            None => e.blocks.entry(n).or_default().entry(p).or_default(),
        };
        there.resize(e.page, 0);
        there[from..to].copy_from_slice(&new[from..to]);
        true
    }

    /// One bit of a byte of a file is another on the drive, though nobody wrote it, as on a drive whose contents decay.
    /// The kernel doesn't notice: whoever reads the byte gets it so, and so it is after a failure of the power. Simple:
    /// no page is still in the kernel's memory as it was. Only of a page that the drive has as memory has it, on ext4
    /// or a disk that is sure: btrfs keeps a sum of each page and would tell, which isn't modelled, and neither is APFS.
    pub fn rot(&mut self, n: Node, at: usize, bit: u32) -> bool {
        if bit > 7 || self.btrfs.is_some() || self.apfs.is_some() || !self.on_drive(n, at) {
            return false;
        }
        let Some(File { what: FileKind::File(b), .. }) = self.nodes.get_mut(&n) else { return false };
        b[at] ^= 1 << bit;
        let Some(e) = &mut self.ext4 else { return true };
        let (p, within) = ((at / e.page) as u32, at % e.page);
        let there = match e.arrived.values_mut().rev().find(|a| (a.0, a.1) == (n, p)) {
            Some(a) => Some(&mut a.2),
            None => e.blocks.entry(n).or_default().get_mut(&p),
        };
        if let Some(byte) = there.and_then(|bytes| bytes.get_mut(within)) {
            *byte ^= 1 << bit;
        }
        true
    }

    /// The kernel lets go of its copy of a page, as it does when it needs the memory: whoever reads that next has what the drive has.
    /// That is something else only if the drive refused it. Gives where the page begins and what it has now. None: it waits to be
    /// written, or it is the same. Only on ext4.
    pub fn evict(&mut self, n: Node, p: u32) -> Option<(usize, Vec<u8>)> {
        let (e, file) = (self.ext4.as_mut()?, self.nodes.get_mut(&n)?);
        let FileKind::File(b) = &mut file.what else { return None };
        let k = e.kept.get_mut(&n)?;
        if k.pages.contains_key(&p) || !k.placed.contains(&p) {
            return None;
        }
        let from = (p as usize * e.page).min(b.len());
        let to = (from + e.page).min(b.len());
        let arrived = e.arrived.values().rev().find(|a| (a.0, a.1) == (n, p)).map(|a| &a.2);
        let mut there = arrived.or_else(|| e.blocks.get(&n)?.get(&p)).cloned().unwrap_or_default();
        there.resize(to - from, 0);
        // From here on the page is like any other.
        let was_lost = k.lost.remove(&p);
        if !was_lost && b[from..to] == there[..] {
            return None;
        }
        b[from..to].copy_from_slice(&there);
        Some((from, there))
    }

    /// Whether this byte of a file's contents is on the drive as programs read it: the file isn't a link, and on ext4
    /// the byte's page has a place and doesn't wait to be written.
    fn on_drive(&self, n: Node, at: usize) -> bool {
        let is_there = |f: &File| matches!(&f.what, FileKind::File(b) if at < b.len()) && !f.is_link();
        if !self.nodes.get(&n).is_some_and(is_there) {
            return false;
        }
        let Some(e) = &self.ext4 else { return true };
        let p = (at / e.page) as u32;
        e.kept.get(&n).is_some_and(|k| k.placed.contains(&p) && !k.pages.contains_key(&p) && !k.lost.contains(&p))
    }

    /// The next time that this page of a file is brought to the drive, it can't write it. Only on ext4.
    pub fn fail_next_write(&mut self, n: Node, page: u32) -> bool {
        self.ext4.is_some() && self.nodes.contains_key(&n) && self.refuses.insert((n, page))
    }

    /// What somebody who opens the file now has been told of it: all, unless nobody has been told of the last time.
    pub fn reported_error_epoch(&self, place: &Place) -> u32 {
        let Place::Node(n) = place else { return 0 };
        self.refused.get(n).filter(|r| r.told).map_or(0, |r| r.times)
    }

    /// Who has synced the file, and was told so much of it, is told once of a page that was refused since; without that,
    /// if nobody was.
    pub fn take_write_error(&mut self, n: Node, told: Option<&mut u32>) -> Result<(), Error> {
        let Some(r) = self.refused.get_mut(&n) else { return Ok(()) };
        let knows = told.as_ref().map_or(r.told, |t| **t == r.times);
        if knows {
            return Ok(());
        }
        r.told = true;
        if let Some(t) = told {
            *t = r.times;
        }
        Err("EIO")
    }

    /// Until all of this file is safe; for `fdatasync` it may do less than for `fsync`.
    pub fn sync(&mut self, n: Node, contents_only: bool) {
        self.sync_pages(n, 0..=u32::MAX, contents_only);
    }

    /// macOS's `F_FULLFSYNC`: with that the drive writes all that it was given. On other disks there is nothing left to
    /// do then.
    pub fn full_sync(&mut self, n: Node) {
        self.sync(n, false);
        if let Some(a) = &mut self.apfs {
            a.commit(&self.nodes);
            a.flush_all();
        }
    }

    /// As `msync` does it: until the pages with these bytes are safe, from here and to there, and with them the file's
    /// size.
    pub fn sync_part(&mut self, n: Node, (from, to): (u64, u64)) {
        let pages = [self.ext4.as_ref().map(|e| e.page), self.apfs.as_ref().map(|a| a.page)];
        let page = pages.into_iter().flatten().next().unwrap_or(1) as u64;
        if from < to {
            self.sync_pages(n, (from / page) as u32..=((to - 1) / page) as u32, true);
        }
    }

    /// Until these pages of it are, and what the journal has to say of the file.
    pub(super) fn sync_pages(&mut self, n: Node, pages: std::ops::RangeInclusive<u32>, contents_only: bool) {
        if let Some(b) = &mut self.btrfs {
            // It never does less.
            return b.sync(&self.nodes, n);
        }
        if let Some(a) = &mut self.apfs {
            return a.fsync(&self.nodes, n, pages);
        }
        self.send(n, pages.clone());
        let among = |o: &BackgroundOp| matches!(o, BackgroundOp::Page(of, p) if *of == n && pages.contains(p));
        while let Some(p) = self.pending_actions().into_iter().find(among) {
            self.step_action(p);
        }
        // There is one journal for all: what was changed before, of any file, is safe with it.
        let counts = |e: &Entry| match e.change {
            Change::Names(_) | Change::Mode(_) | Change::Owner(_) | Change::Attributes(_) => !contents_only,
            Change::New { .. } | Change::Size { .. } | Change::Cut { .. } | Change::Placed(..) => true,
        };
        let in_directory = |e: &Entry| match &e.change {
            Change::New { name, .. } => name.0 == n,
            Change::Names(names) => names.iter().any(|c| c.0 == n),
            Change::Size { .. }
            | Change::Cut { .. }
            | Change::Mode(_)
            | Change::Owner(_)
            | Change::Attributes(_)
            | Change::Placed(..) => false,
        };
        let waits = |e: &Ext4| e.journal.iter().any(|c| (c.of == n && counts(c)) || in_directory(c));
        if self.ext4.as_ref().is_some_and(waits) {
            while self.step_action(BackgroundOp::Commit) {}
        }
        // The file's times go along, unless only the contents are asked for.
        let now = self.nodes.get(&n).map(|f| f.changed).filter(|_| !contents_only);
        if let (Some(now), Some(f)) = (now, self.ext4.as_mut().and_then(|e| e.files.get_mut(&n))) {
            f.changed = now;
        }
    }

    /// Something isn't safe yet.
    pub(super) fn has_unsafe(&self) -> bool {
        !self.pending_actions().is_empty()
    }

    /// Some of what `after_power_cuts` tells, for a disk with too much that waits to tell all: a number that grows with
    /// how much waits, and not with its ways to be combined. They are those that mistakes are found with: nothing more is
    /// done; all is, in order, up to each step, and there the changes in the journal too or not; and of the contents that
    /// wait, all but one page, or one file's, and only that one.
    pub fn after_representative_power_cuts(&self, under: &str) -> Vec<Contents> {
        let under = format!("{}/", under.trim_end_matches('/'));
        if let Some(a) = &self.apfs {
            let of = |nodes: &_| paths(nodes).into_iter().filter(|p| p.0.starts_with(&under)).collect();
            return a.after_failures(&self.nodes, ROOT, None, of).unwrap_or_default();
        }
        let (mut out, mut known) = (Vec::new(), HashSet::new());
        let mut keep = |d: &Disk| {
            let contents = d.left_under(&under);
            if known.insert(contents.clone()) {
                out.push(contents);
            }
        };
        let start = self.without_idle_files(&under);
        keep(&start);
        let is_commit = |o: BackgroundOp| o == BackgroundOp::Commit;
        let mut contents = Vec::new();
        start.clone().finish(
            |_| true,
            |d, op| {
                keep(d);
                if !is_commit(op) {
                    contents.push(op);
                    let mut with_names = d.clone();
                    with_names.finish(is_commit, |_, _| ());
                    keep(&with_names);
                }
            },
        );
        start.clone().finish(is_commit, |d, _| keep(d));
        for one in contents {
            // A page can only be sent alone once its file's pages have a place.
            let same = |o: BackgroundOp| {
                o == one || matches!((o, one), (BackgroundOp::Send(n), BackgroundOp::Page(of, _)) if n == of)
            };
            for only in [false, true] {
                let mut d = start.clone();
                d.finish(|o| if only { is_commit(o) || same(o) } else { o != one }, |_, _| ());
                keep(&d);
            }
        }
        out
    }

    /// Does what waits, in order, as long as anything does of which this is true, and tells of each step.
    fn finish(&mut self, may: impl Fn(BackgroundOp) -> bool, mut done: impl FnMut(&Disk, BackgroundOp)) {
        loop {
            let mut went_on = false;
            for op in self.pending_actions().into_iter().filter(|o| may(*o)) {
                if self.step_action(op) {
                    went_on = true;
                    done(self, op);
                }
            }
            if !went_on {
                return;
            }
        }
    }

    /// What is in this directory, whose name ends in a slash, if the power fails now and nothing more was done.
    fn left_under(&self, under: &str) -> Contents {
        let mut left = self.clone();
        left.power_fail();
        let all = left.all().into_iter().filter(|f| f.0.starts_with(under));
        all.map(|(path, _, f)| (path, if let FileKind::File(b) = &f.what { Some(b.to_vec()) } else { None })).collect()
    }

    /// What can be in this directory if the power fails now: one for each way in which the disk may have done what waits, or
    /// some of it; the first is that where it did nothing. Files with their contents, and directories. None: it would
    /// have to look at more than so many states of the disk.
    pub fn after_power_cuts(&self, under: &str, most: usize) -> Option<Vec<Contents>> {
        let under = format!("{}/", under.trim_end_matches('/'));
        if let Some(a) = &self.apfs {
            return a.after_failures(&self.nodes, ROOT, Some(most), |nodes| {
                paths(nodes).into_iter().filter(|p| p.0.starts_with(&under)).collect()
            });
        }
        let (mut out, mut known) = (Vec::new(), HashSet::new());
        let mut to_do = VecDeque::from([self.without_idle_files(&under)]);
        // No program goes on meanwhile, so the contents are the same in all of them.
        let mut seen = HashSet::from([self.waits()]);
        while let Some(d) = to_do.pop_front() {
            for what in d.pending_actions() {
                // A page that is given a place, or arrives in a new one, shows by a change at the journal's end: only when all
                // before it are safe, and it too. So one that comes while others wait leaves nothing that it wouldn't leave
                // if it came after them, and the many orders in which pages may come needn't be told apart.
                if !d.shows_without_journal(what) && d.ext4.as_ref().is_some_and(|e| !e.journal.is_empty()) {
                    continue;
                }
                let mut next = d.clone();
                if next.step_action(what) && seen.insert(next.waits()) {
                    to_do.push_back(next);
                }
            }
            if seen.len() > most {
                return None;
            }
            let contents = d.left_under(&under);
            if known.insert(contents.clone()) {
                out.push(contents);
            }
        }
        Some(out)
    }

    pub(super) fn shows_without_journal(&self, what: BackgroundOp) -> bool {
        match (what, &self.ext4) {
            (BackgroundOp::Commit, _) => true,
            (BackgroundOp::Page(n, p), Some(e)) => e.kept.get(&n).and_then(|k| k.pages.get(&p)) == Some(&Page::Written),
            _ => false,
        }
    }

    /// The same disk, but files hold nothing that are neither in this directory, now or after a power cut now, nor
    /// waited for. They can be large, and who looks at many states of a disk copies it as often.
    pub(super) fn without_idle_files(&self, under: &str) -> Disk {
        let mut slim = self.clone();
        slim.jdk = None;
        let mut matter: HashSet<Node> = HashSet::new();
        if let Some(e) = &self.ext4 {
            matter.extend(e.kept.iter().filter(|k| !k.1.pages.is_empty()).map(|k| *k.0));
            for c in &e.journal {
                matter.insert(c.of);
                if let Change::Names(names) = &c.change {
                    matter.extend(names.iter().filter_map(|n| n.2));
                }
            }
        }
        if let Some(b) = &self.btrfs {
            matter.extend(self.nodes.keys().filter(|n| !b.is_idle(**n)));
        }
        let mut dark = slim.clone();
        dark.power_fail();
        for d in [&slim, &dark] {
            let inside = d.all().into_iter().map(|f| f.0).filter(|path| path.starts_with(under));
            matter.extend(inside.filter_map(|path| match d.find_nofollow(&path) {
                Ok(Place::Node(n)) => Some(n),
                _ => None,
            }));
        }
        for (n, f) in slim.nodes.iter_mut().filter(|n| !matter.contains(n.0)) {
            let FileKind::File(bytes) = &mut f.what else { continue };
            *bytes = Shared::default();
            if let Some(e) = &mut slim.ext4 {
                e.blocks.remove(n);
                e.files.entry(*n).and_modify(|f| f.size = 0);
            }
            if let Some(b) = &mut slim.btrfs {
                b.emptied(*n);
            }
        }
        slim
    }

    /// Which pages and changes aren't safe yet: with the same contents it is the same state of the disk. On btrfs, where a
    /// commit makes safe all that has arrived, it matters which pages haven't, and whether there was a commit since.
    pub(super) fn waits(&self) -> String {
        if let Some(b) = &self.btrfs {
            return format!("{:?} {}", b.pages().collect::<Vec<_>>(), b.can_commit());
        }
        let pages = |e: &Ext4| e.kept.iter().map(|(n, k)| (*n, k.pages.clone())).collect::<Vec<_>>();
        self.ext4.as_ref().map(|e| format!("{:?} {:?}", pages(e), e.journal)).unwrap_or_default()
    }

    /// The power fails and comes back: what was safe is all there is.
    pub fn power_fail(&mut self) {
        self.refused.clear();
        let was = self.room.as_ref().map(|r| r.all_of(&self.nodes));
        self.fails();
        if let (Some(r), Some(was)) = (&mut self.room, was) {
            r.begins_again(&self.nodes, was);
        }
    }

    pub(super) fn fails(&mut self) {
        if let Some(b) = &self.btrfs {
            self.nodes = b.after_failure(ROOT).into();
            return self.settle();
        }
        if let Some(a) = &self.apfs {
            self.nodes = a.after_failure(ROOT).into();
            return self.settle();
        }
        let Some(e) = &self.ext4 else {
            self.nodes.retain(|_, f| f.names > 0);
            return;
        };
        let mut names: BTreeMap<Node, u32> = BTreeMap::from([(ROOT, 1)]);
        for n in e.files.values().filter_map(|f| f.names.as_ref()).flat_map(|d| d.values()) {
            *names.entry(*n).or_default() += 1;
        }
        let streams = |(n, f): (&Node, &'_ Safe)| names.contains_key(n).then(|| f.streams.clone());
        let hang: Vec<_> = e.files.iter().filter_map(streams).flat_map(BTreeMap::into_values).collect();
        names.extend(hang.into_iter().map(|n| (n, 1)));
        self.nodes = Shared::default();
        for (n, f) in &e.files {
            // Without a name and not cleared away: the kernel does that when it starts.
            let Some(names) = names.get(n) else { continue };
            let what = match &f.names {
                Some(d) => FileKind::Directory(d.clone()),
                None => {
                    let mut bytes = vec![0; f.size];
                    for (p, b) in e.blocks.get(n).into_iter().flatten() {
                        let at = (*p as usize * e.page).min(f.size);
                        let end = (at + b.len()).min(f.size);
                        bytes[at..end].copy_from_slice(&b[..end - at]);
                    }
                    FileKind::File(bytes.into())
                }
            };
            self.nodes.insert(
                *n,
                File {
                    what,
                    names: *names,
                    mode: f.mode,
                    owner: f.owner,
                    changed: f.changed,
                    attributes: f.attributes.clone(),
                    streams: f.streams.clone(),
                },
            );
        }
        self.settle();
    }
}
