//! What Windows has beside what its kernel does as others do: paths with a drive, and how an open file is shared.
//!
//! The disk here has paths as Linux's: `C:\tmp\a` is its `/tmp/a`. Java's native methods give paths in Windows's way and
//! are given such; they are translated where they come to the kernel (`inside`) and where they leave (`outside`).
//!
//! Who opens a file says what others may do with it meanwhile: read it, write to it, or take its name away. `java.io`
//! never allows the last. So deletes and renames fail there that go well elsewhere, and only while the file is open.
//!
//! Known from the JDK's sources, read for facts, from Microsoft's pages, and from what a Windows 11 did with NTFS.

use crate::disk::{Error, Node, Place};
use crate::guest::Request;
use crate::os::{flags, Machine};
use determino_base::clock::Deadline;
pub(crate) use determino_disk::windows::*;

/// What `CreateFile` is told, as flags for the kernel here: what for, what others may, what if it is there or isn't, and
/// the rest.
pub(crate) fn flags_of(access: u32, shares: u32, what: u32, more: u32) -> u32 {
    let (read, write) = (access & 0x8000_0001 != 0, access & 0x4000_0002 != 0);
    let append = access & 4 != 0 && !write;
    let mut out = match (read, write || append) {
        (true, true) => flags::READ_AND_WRITE,
        (false, true) => flags::WRITE,
        (true, false) => 0,
        // Only to ask about it, or to give it another time.
        (false, false) => flags::ASKS,
    };
    out |= if append { flags::APPEND } else { 0 };
    for (bit, flag) in [(1, flags::NO_READING), (2, flags::NO_WRITING), (4, flags::NO_DELETING)] {
        out |= if shares & bit == 0 && out & flags::ASKS == 0 { flag } else { 0 };
    }
    out |= match what {
        1 => flags::MAKE | flags::NEW,
        2 => flags::MAKE | flags::CUT,
        4 => flags::MAKE,
        5 => flags::CUT,
        _ => 0,
    };
    // Directories open only if one says so.
    out |= if more & 0x0200_0000 == 0 { flags::NO_DIRECTORY } else { 0 };
    out |= if more & 0x0400_0000 != 0 { flags::GOES } else { 0 };
    out |= if more & 0x0020_0000 != 0 { flags::LINK_ITSELF } else { 0 };
    out | if more & 0x8000_0000 != 0 { flags::ALL_SAFE } else { 0 }
}

/// How long one step of the clock is by which the kernel ends waits, in nanoseconds: 64 in a second.
const TICK: i64 = 15_625_000;

impl Machine {
    /// Before when a timed park or wait can't be over: Windows counts its time from the last step of the coarse clock,
    /// which was up to one step ago. `Thread.sleep` waits on when that happens.
    fn at_the_earliest(&self, r: &Request) -> Option<Deadline> {
        let (Request::Park(until) | Request::Woken { until, .. }) = r else { return None };
        let until = until.filter(|_| self.disk.system.is_windows())?;
        Some(Deadline { at: until.at.saturating_sub(TICK), ..until })
    }

    /// How many cycles until a wait can be over early.
    pub(crate) fn nearly(&self, r: &Request) -> Option<u64> {
        self.clocks.left(&self.counter, self.at_the_earliest(r)?).filter(|n| *n > 0)
    }

    /// Could it be over now, though its time by the finer clock hasn't come?
    pub(crate) fn is_nearly_over(&self, p: u32, t: u32, r: &Request) -> bool {
        self.at_the_earliest(r).is_some_and(|nearly| self.clocks.reached(&self.counter, nearly))
            && self.timer(r).is_some()
            && !self.processes[p as usize].monitors.roused.contains(&t)
    }

    /// May it be opened like that, beside those who have it open?
    pub(crate) fn shares(&self, place: &Place, wants: u32) -> Result<(), Error> {
        let (reads, writes) = (wants & 3 != flags::WRITE, wants & 3 != 0);
        if wants & flags::ASKS != 0 {
            return Ok(());
        }
        for o in self.open.values().filter(|o| o.place() == Some(place) && o.flags & flags::ASKS == 0) {
            let (read, written) = (o.flags & 3 != flags::WRITE, o.flags & 3 != 0);
            let no = |flags: u32, reads: bool, writes: bool| {
                (flags & flags::NO_READING != 0 && reads) || (flags & flags::NO_WRITING != 0 && writes)
            };
            if no(o.flags, reads, writes) || no(wants, read, written) {
                return Err("ESHARED");
            }
        }
        self.may_cut(place, wants & flags::CUT != 0)
    }

    /// Nobody makes a file shorter that is mapped.
    pub(crate) fn may_cut(&self, place: &Place, cuts: bool) -> Result<(), Error> {
        let Place::Node(n) = place else { return Ok(()) };
        if cuts && self.processes.iter().any(|p| p.memory.space.file(*n).is_some()) {
            return Err("EMAPPED");
        }
        Ok(())
    }

    /// May the file's name go, or become another?
    pub(crate) fn may_go(&self, n: Node) -> Result<(), Error> {
        for n in self.disk.streams(n).chain([n]) {
            let mut has = self.open.values().filter(|o| o.place() == Some(&Place::Node(n)));
            if has.any(|o| o.flags & flags::NO_DELETING != 0) {
                return Err("ESHARED");
            }
        }
        Ok(())
    }

    /// Something else is to have this one's name: not while it is in use, however it was opened.
    pub(crate) fn may_be_replaced(&self, n: Node) -> Result<(), Error> {
        let is_open = self.open.values().any(|o| o.place() == Some(&Place::Node(n)));
        let is_mapped = self.processes.iter().any(|p| p.memory.space.file(n).is_some());
        if is_open || is_mapped || self.disk.directory(n).is_some() || self.disk.nodes[&n].mode & 0o200 == 0 {
            return Err("EACCES");
        }
        Ok(())
    }

    /// A directory keeps its name while anything below it is open.
    pub(crate) fn holds_nothing_open(&self, n: Node) -> Result<(), Error> {
        let mut below: Vec<Node> = self.disk.directory(n).into_iter().flat_map(|d| d.values().copied()).collect();
        while let Some(n) = below.pop() {
            if self.open.values().any(|o| o.place() == Some(&Place::Node(n))) {
                return Err("EACCES");
            }
            below.extend(self.disk.directory(n).into_iter().flat_map(|d| d.values()));
        }
        Ok(())
    }
}
