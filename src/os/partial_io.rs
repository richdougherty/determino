//! Reads and writes of files that are done in several goes, as Linux does them: while a thread is in the middle of one,
//! others see what it has written so far.
//!
//! Linux copies a write into the file's pages one after the other and holds the file's lock for writers meanwhile. Who
//! reads takes no such lock. So a read can get the new beginning and the old end, or the other way round, or several such
//! pieces; two writes are never mixed. A file that grows has its new size after each page.

use serde::{Deserialize, Serialize};

use crate::disk::{BackgroundOp, Node, Place};
use crate::guest::{AttributeCall, Bytes, PathCall, Request, Stop};
use crate::os::{flags, Machine};
use determino_base::clock::Clock;

/// A read or a write that a thread is in the middle of. It uses the open file itself, as a [`crate::os::Call`] does.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Half {
    pub open: u32,
    pub node: Node,
    /// Where in the file it began.
    pub from: u64,
    /// It goes from the open file's position, which moves at its end.
    pub moves: bool,
    pub writes: bool,
    /// How many bytes it wants, and how many it has done.
    pub count: u64,
    pub done: u64,
    /// What it has read.
    pub read: Vec<u8>,
    /// What the wall clock said when it began: a write's time.
    pub since: i64,
}

impl Half {
    /// The page that it is in the middle of writing. Linux has that one locked.
    fn page(&self, size: u64) -> Option<u64> {
        let at = self.from + self.done;
        (self.writes && !at.is_multiple_of(size)).then_some(at / size)
    }
}

impl Machine {
    pub(super) fn halves(&self) -> impl Iterator<Item = ((u32, u32), &Half)> {
        (0..).zip(&self.processes).flat_map(|(p, process)| process.halves.iter().map(move |(t, h)| ((p, *t), h)))
    }

    /// The read or write of a file that the thread stands before, or is in the middle of.
    pub(crate) fn half(&self, p: u32, t: u32, r: &Request) -> Option<Half> {
        let process = &self.processes[p as usize];
        if let Some(h) = process.halves.get(&t) {
            return Some(h.clone());
        }
        let (fd, at, count, writes) = match r {
            Request::Read { fd, max, at } => (*fd, *at, *max as u64, false),
            Request::Scatter { fd, from, count } => (
                *fd,
                None,
                process.parts(t, *from, *count).iter().map(|l| l.1).sum::<u64>().min(i32::MAX as u64),
                false,
            ),
            Request::Write { fd, bytes, at } => (*fd, *at, process.bytes(t, bytes).len() as u64, true),
            _ => return None,
        };
        let open = process.number(fd)?;
        let o = &self.open[&open];
        let may = if writes { o.flags & 3 != 0 } else { o.flags & 3 != flags::WRITE };
        let Some(Place::Node(node)) = o.place().filter(|_| may).cloned() else { return None };
        let size = self.disk.bytes(&Place::Node(node)).ok()?.len() as u64;
        // Windows' last offset means the end of the file, as for the write itself.
        let is_end = at == Some(u64::MAX) && self.rules().last_offset_is_the_end;
        let from = if writes && (o.flags & flags::APPEND > 0 || is_end) { size } else { at.unwrap_or(o.at) };
        let since = self.clocks.read(&self.counter, Clock::Real);
        Some(Half { open, node, from, moves: at.is_none(), writes, count, done: 0, read: vec![], since })
    }

    /// Does the next `n` bytes of the read or write that the thread stands before, and not the last. False if it can't
    /// be: for a read there must be so many; a write that makes the file longer comes to the end of a page.
    pub(crate) fn does_half(&mut self, p: u32, t: u32, n: u32) -> Result<bool, Stop> {
        let n = n as u64;
        let Some(r) = self.next_request(p, t)? else { return Ok(false) };
        if !self.rules().splits_file_calls || !self.ready(p, t, &r) {
            return Ok(false);
        }
        let Some(mut h) = self.half(p, t, &r) else { return Ok(false) };
        if n == 0 || h.done + n >= h.count {
            return Ok(false);
        }
        let (at, size) = (h.from + h.done, self.disk.bytes(&Place::Node(h.node)).map_or(0, |b| b.len() as u64));
        let end = at + n;
        if let Request::Write { bytes, .. } = &r {
            let grows = end > size && !end.is_multiple_of(self.disk.page());
            if grows || self.disk.available_bytes(h.node, at, n as usize) != Ok(n as usize) {
                return Ok(false);
            }
            let bytes = self.processes[p as usize].bytes(t, bytes);
            self.puts(h.node, at, &bytes[h.done as usize..(h.done + n) as usize], h.since, (p, t));
        } else {
            if end > size {
                return Ok(false);
            }
            let all = self.disk.bytes(&Place::Node(h.node)).unwrap_or_default();
            h.read.extend_from_slice(&all[at as usize..end as usize]);
        }
        if h.done == 0 {
            self.open.get_mut(&h.open).expect("the same").users += 1;
        }
        h.done += n;
        self.processes[p as usize].halves.insert(t, h);
        Ok(true)
    }

    /// Bytes of a write are in the file, and in memory where that is mapped.
    pub(super) fn puts(&mut self, n: Node, at: u64, bytes: &[u8], now: i64, by: (u32, u32)) {
        let was = self.disk.bytes(&Place::Node(n)).map_or(0, |b| b.len());
        self.disk.write(n, at as usize, bytes, now);
        self.grows(n, was);
        self.shows(n, at, bytes, (by.0, Some(by.1)));
    }

    /// Does the thread wait because another is in the middle of a read or a write? One for the position of an open file
    /// that both go by; one who would change a file for the end of the write; and one who wants it safe for its page.
    pub(crate) fn is_held_up(&self, p: u32, t: u32, r: &Request) -> bool {
        let others = || self.halves().filter(|(who, _)| *who != (p, t)).map(|(_, h)| h);
        if others().next().is_none() {
            return false;
        }
        let process = &self.processes[p as usize];
        let open = |fd: &u32| process.halves.get(&t).map(|h| h.open).or(process.number(*fd));
        let node = |fd: &u32| match open(fd).and_then(|n| self.open[&n].place()) {
            Some(Place::Node(n)) => Some(*n),
            _ => None,
        };
        let path = |b: &Bytes, itself: bool| {
            let path =
                self.disk.here(&process.whole(String::from_utf8_lossy(&process.bytes(t, b)).into_owned())).ok()?;
            match if itself { self.disk.find_nofollow(&path) } else { self.disk.find(&path) } {
                Ok(Place::Node(n)) => Some(n),
                _ => None,
            }
        };
        let by_position = match r {
            Request::Read { fd, at: None, .. } | Request::Write { fd, at: None, .. } => open(fd),
            Request::Scatter { fd, .. } | Request::Seek { fd, .. } | Request::Left { fd, .. } => open(fd),
            _ => None,
        };
        let changed = match r {
            Request::Write { fd, .. }
            | Request::Resize { fd, .. }
            | Request::Mode { fd, .. }
            | Request::Owner { fd, .. }
            | Request::CopyStreams { fd, .. }
            | Request::Changed { fd, .. }
            | Request::Attribute {
                of: crate::guest::IoTarget::Number(fd),
                call: AttributeCall::Set { .. } | AttributeCall::Remove { .. },
            } => [node(fd), None],
            Request::Attribute {
                of: crate::guest::IoTarget::Path(at),
                call: AttributeCall::Set { .. } | AttributeCall::Remove { .. },
            } => [path(at, false), None],
            Request::Open { path: at, flags, .. } if flags & flags::CUT > 0 => [path(at, false), None],
            Request::Path { path: at, call } => match call {
                PathCall::Rename(to) => [path(at, true), path(to, true)],
                PathCall::Remove { .. } | PathCall::Link(_) => [path(at, true), None],
                PathCall::Mode(_) => [path(at, false), None],
                PathCall::Time { itself, .. } | PathCall::Owner { itself, .. } => [path(at, *itself), None],
                _ => [None, None],
            },
            _ => [None, None],
        };
        let safe = match r {
            Request::Sync { fd, .. } => node(fd),
            Request::SyncMapped { at, .. } => {
                let of = process
                    .memory
                    .space
                    .files()
                    .find(|f| f.1.parts.iter().any(|p| f.0 + p.0 <= *at && *at < f.0 + p.0 + p.1));
                match of.and_then(|f| f.1.of.clone()) {
                    Some(Place::Node(n)) => Some(n),
                    _ => None,
                }
            }
            _ => None,
        };
        let page = self.disk.page();
        others().any(|h| {
            h.moves && by_position == Some(h.open)
                || h.writes && changed.contains(&Some(h.node))
                || h.page(page).is_some() && safe == Some(h.node)
        })
    }

    /// What the disk may do by itself now: it leaves alone a page that a write is in the middle of.
    pub(crate) fn disk_may(&self, what: &BackgroundOp) -> bool {
        let size = self.disk.page();
        !self.halves().any(|(_, h)| match (h.page(size), what) {
            (Some(_), BackgroundOp::Send(n)) => h.node == *n,
            (Some(page), BackgroundOp::Page(n, p)) => h.node == *n && page == *p as u64,
            _ => false,
        })
    }
}
