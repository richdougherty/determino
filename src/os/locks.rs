//! Locks on parts of files. Linux's and macOS's belong to a process, which loses them when it closes any of its numbers
//! for that file, and hinder only who asks for a lock. Windows's belong to who opened the file, and hinder reading and
//! writing too.

use crate::disk::{Error, Place};
use crate::os::{Machine, Open, Thing};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Whose it is: a process's, or an open file's.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Holder {
    Process(u32),
    Open(u32),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct FileLock {
    pub place: Place,
    pub from: u64,
    /// The first byte that isn't in it.
    pub to: u64,
    pub shared: bool,
    pub holder: Holder,
}

impl FileLock {
    fn meets(&self, o: &FileLock) -> bool {
        self.place == o.place && self.from < o.to && o.from < self.to
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct FileLocks {
    pub held: Vec<FileLock>,
    /// What threads sleep for, by process and thread.
    #[serde(with = "crate::memory::pairs")]
    pub wanted: BTreeMap<(u32, u32), FileLock>,
}

impl FileLocks {
    /// Whose lock hinders this one?
    fn hinders(&self, l: &FileLock) -> Option<Holder> {
        let hinders = |h: &&FileLock| {
            h.meets(l)
                && match l.holder {
                    // Its own become the new one.
                    Holder::Process(_) => h.holder != l.holder && !(h.shared && l.shared),
                    Holder::Open(_) => !(l.shared && (h.shared || h.holder == l.holder)),
                }
        };
        self.held.iter().find(hinders).map(|h| h.holder)
    }

    pub(crate) fn can_have(&self, by: (u32, u32)) -> bool {
        self.wanted.get(&by).is_none_or(|l| self.hinders(l).is_none())
    }

    /// Would the process wait for itself in the end, through others that wait?
    fn is_a_circle(&self, of: Holder, l: &FileLock) -> bool {
        let mut all = self.hinders(l).into_iter().collect::<Vec<_>>();
        let mut i = 0;
        while i < all.len() {
            if all[i] == of {
                return true;
            }
            let next = self.wanted.values().filter(|w| w.holder == all[i]).filter_map(|w| self.hinders(w));
            for o in next.collect::<Vec<_>>() {
                if !all.contains(&o) {
                    all.push(o);
                }
            }
            i += 1;
        }
        false
    }

    /// It is taken, if nobody hinders it.
    fn take(&mut self, l: FileLock) -> bool {
        if self.hinders(&l).is_some() {
            return false;
        }
        if let Holder::Process(_) = l.holder {
            self.cut_out(&l);
        }
        self.held.push(l);
        true
    }

    /// Of the same holder's locks what is in this range goes.
    fn cut_out(&mut self, l: &FileLock) {
        for h in std::mem::take(&mut self.held) {
            if h.holder != l.holder || !h.meets(l) {
                self.held.push(h);
                continue;
            }
            for (from, to) in [(h.from, l.from), (l.to, h.to)] {
                if from < to {
                    self.held.push(FileLock { from, to, ..h.clone() });
                }
            }
        }
    }

    fn all_go(&mut self, holder: Holder, place: &Place) {
        self.held.retain(|h| h.holder != holder || h.place != *place);
    }
}

impl Machine {
    /// A range of no bytes is all from there on, however long the file gets, but for a lock of a handle.
    fn end_of_range(&self, (from, count): (u64, u64)) -> u64 {
        if count == 0 && !self.rules().locks_are_of_handles {
            u64::MAX
        } else {
            from.saturating_add(count)
        }
    }

    fn lock_of(&self, p: u32, open: u32, (from, count): (u64, u64), shared: bool) -> Result<FileLock, Error> {
        let Some(Open { thing: Thing::File(place), flags, .. }) = self.open.get(&open) else { return Err("EINVAL") };
        let by_handle = self.rules().locks_are_of_handles;
        // A process has to be able to read for a shared one, and to write for the other.
        let needs = if shared { crate::os::flags::WRITE } else { 0 };
        if !by_handle && flags & 3 == needs {
            return Err("EBADF");
        }
        let holder = if by_handle { Holder::Open(open) } else { Holder::Process(p) };
        Ok(FileLock { place: place.clone(), from, to: self.end_of_range((from, count)), shared, holder })
    }

    /// Something begun on Windows: is it there now?
    pub(crate) fn has_locked(&mut self, open: u32, range: (u64, u64), shared: bool) -> Result<bool, Error> {
        let l = self.lock_of(0, open, range, shared)?;
        Ok(self.file_locks.take(l))
    }

    /// Whether it has it now. If not, and it waits, that is noted.
    pub(crate) fn locks_file(
        &mut self,
        by: (u32, u32),
        open: u32,
        range: (u64, u64),
        (shared, waits): (bool, bool),
    ) -> Result<bool, Error> {
        let l = self.lock_of(by.0, open, range, shared)?;
        self.file_locks.wanted.remove(&by);
        if self.file_locks.take(l.clone()) {
            return Ok(true);
        }
        if !waits {
            return Err("EAGAIN");
        }
        if matches!(l.holder, Holder::Process(_)) && self.file_locks.is_a_circle(l.holder, &l) {
            return Err("EDEADLK");
        }
        self.file_locks.wanted.insert(by, l);
        Ok(false)
    }

    pub(crate) fn unlocks_file(&mut self, p: u32, open: u32, range: (u64, u64)) -> Result<(), Error> {
        let Some(Open { thing: Thing::File(place), .. }) = self.open.get(&open) else { return Err("EINVAL") };
        let place = place.clone();
        if !self.rules().locks_are_of_handles {
            let l = FileLock {
                place,
                from: range.0,
                to: self.end_of_range(range),
                shared: true,
                holder: Holder::Process(p),
            };
            self.file_locks.cut_out(&l);
            return Ok(());
        }
        // Exactly one that was taken, and of two the one that isn't shared.
        let l = self.lock_of(p, open, range, false)?;
        let held = &mut self.file_locks.held;
        let is = |h: &FileLock, shared: bool| *h == FileLock { shared, ..l.clone() };
        let n = held.iter().position(|h| is(h, false)).or_else(|| held.iter().position(|h| is(h, true)));
        held.remove(n.ok_or("ENOLOCK")?);
        Ok(())
    }

    /// The process has closed one of its numbers for this, whichever; or, on Windows, nobody has it open any more.
    pub(crate) fn loses_locks(&mut self, holder: Holder, place: &Place) {
        let is_process = matches!(holder, Holder::Process(_));
        if is_process != self.rules().locks_are_of_handles {
            self.file_locks.all_go(holder, place);
        }
    }

    /// Does a lock of a handle keep who has this open from these bytes?
    pub(crate) fn may_use(&self, open: u32, from: u64, count: u64, writes: bool) -> Result<(), Error> {
        let Some(place) = self.open[&open].place().filter(|_| self.rules().locks_are_of_handles) else { return Ok(()) };
        let holder = Holder::Open(open);
        let wants = FileLock { place: place.clone(), from, to: from.saturating_add(count), shared: !writes, holder };
        let mut in_the_way = self.file_locks.held.iter().filter(|h| h.meets(&wants));
        if in_the_way.any(|h| if h.shared { writes } else { h.holder != holder }) {
            return Err("ELOCKED");
        }
        Ok(())
    }
}
