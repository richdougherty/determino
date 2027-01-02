//! System calls that fail, or do only a part, because a script says so: [`crate::step::Step::Refused`] and
//! [`crate::step::Step::Short`]. Only the answer is another. The file, the socket and the disk stay as they are, so what is
//! done once more can go well.

use crate::disk::{Error, Place};
use crate::guest::{Answer, Bytes, NetCall, Request, Stop};
use crate::net::sockets::Kind;
use crate::os::{flags, Machine, Program, Thing};
use determino_base::clock::{Clock, Deadline};

impl Machine {
    /// The system call that a thread of the program stands before, if a script can let it fail. Not one that the JVM does
    /// for itself, as it loads a class, nor one that is half done.
    pub fn system_call(&self, p: u32, t: u32) -> Result<Option<Request>, Stop> {
        let Some(process) = self.processes.get(p as usize) else { return Ok(None) };
        let is_the_programs = match &process.program {
            Program::Jvm(_) => process.jvm_thread(t).is_some_and(|(j, t)| t.is_at_a_system_call(j)),
            Program::Scripted(_) => true,
            Program::Toy(_) => false,
        };
        let begun = process.halves.contains_key(&t) || process.calls.get(&t).is_some_and(|c| c.done > 0);
        if !is_the_programs || begun || self.awaits.contains(&(p, t)) {
            return Ok(None);
        }
        let r = self.next_request(p, t)?.filter(can_fail);
        Ok(r.filter(|r| process.memory.at_rest(t) && !self.is_held_up(p, t, r)))
    }

    /// The system call that the thread stands before takes so long from now on, and does its work then: 0 for at once.
    pub(crate) fn delays(&mut self, p: u32, t: u32, nanoseconds: u64) {
        let now = self.clocks.read(&self.counter, Clock::Monotonic);
        let at = now.saturating_add(i64::try_from(nanoseconds).unwrap_or(i64::MAX));
        self.processes[p as usize].delays.insert(t, Deadline { clock: Clock::Monotonic, at });
    }

    /// Whether this call comes back only when the drive has done something: a sync, or a write to a file that was opened to
    /// be safe with each. All others are the page cache's.
    fn waits_for_the_drive(&self, p: u32, r: &Request) -> bool {
        match r {
            Request::Sync { .. } | Request::SyncMapped { .. } => true,
            Request::Write { fd, .. } => {
                let open = self.processes[p as usize].number(*fd).and_then(|n| self.open.get(&n));
                open.is_some_and(|o| o.flags & flags::ALL_SAFE != 0 && matches!(o.place(), Some(Place::Node(_))))
            }
            _ => false,
        }
    }

    /// Whether the thread has just begun such a call, on a machine whose drive takes its time.
    pub(crate) fn begins_to_wait_for_the_drive(&mut self, p: u32, t: u32, r: &Request) -> bool {
        let begins = (self.disk_latency > 0 || self.disk_bandwidth > 0)
            && !self.processes[p as usize].delays.contains_key(&t)
            && self.waits_for_the_drive(p, r);
        let lasts =
            if begins { self.disk_latency.saturating_add(self.gives_the_drive(self.to_write(p, t, r))) } else { 0 };
        if lasts > 0 {
            self.delays(p, t, lasts);
        }
        lasts > 0
    }

    /// The bytes that the drive has to write before such a call comes back: those of its own, or the pages of its file that
    /// are only in memory. A disk without a file system's rules doesn't know which those are.
    fn to_write(&self, p: u32, t: u32, r: &Request) -> u64 {
        let process = &self.processes[p as usize];
        let (file, from, count) = match r {
            Request::Write { bytes, .. } => return process.bytes(t, bytes).len() as u64,
            Request::Sync { fd, .. } => (process.number(*fd).and_then(|n| self.open[&n].place()), 0, u64::MAX),
            Request::SyncMapped { at, count } => {
                let of = process.memory.space.files();
                let of = of.into_iter().find(|f| f.1.parts.iter().any(|p| f.0 + p.0 <= *at && *at < f.0 + p.0 + p.1));
                let Some((start, file)) = of else { return 0 };
                (file.of.as_ref(), at - start, *count)
            }
            _ => return 0,
        };
        let Some(Place::Node(n)) = file else { return 0 };
        let page = self.disk.page();
        let within = |i: &&(u32, _)| (i.0 as u64 + 1) * page > from && i.0 as u64 * page < from.saturating_add(count);
        self.disk.dirty_pages().get(n).map_or(0, |all| all.iter().filter(within).count() as u64 * page)
    }

    /// The drive writes so many bytes more, after all that it was given before. In how many nanoseconds it is through.
    fn gives_the_drive(&mut self, bytes: u64) -> u64 {
        if self.disk_bandwidth == 0 || bytes == 0 {
            return 0;
        }
        let now = self.clocks.read(&self.counter, Clock::Monotonic).max(0) as u64;
        let takes = (bytes as u128 * 1_000_000_000).div_ceil(self.disk_bandwidth as u128);
        let begins = self.disk_busy_until.max(now);
        self.disk_busy_until = begins.saturating_add(u64::try_from(takes).unwrap_or(u64::MAX));
        self.disk_busy_until - now
    }

    /// Whether the call reads or writes a socket whose calls wait until they can.
    pub(crate) fn waits_at_socket(&self, p: u32, r: &Request) -> bool {
        let fd = match *r {
            Request::Read { fd, .. } | Request::Write { fd, .. } => fd,
            Request::Net { fd, call: NetCall::Send { .. } | NetCall::Receive { at_once: false, .. } } => fd,
            _ => return false,
        };
        let open = self.processes[p as usize].number(fd).map(|o| &self.open[&o]);
        open.is_some_and(|o| matches!(o.thing, Thing::Socket(_)) && o.flags & flags::NO_WAIT == 0)
    }

    /// The answer of a call that fails so. If the thread slept in it, it no longer does.
    pub(crate) fn refuses(&mut self, p: u32, t: u32, r: &Request, error: Error) -> Answer {
        self.served.0 += 1;
        self.file_locks.wanted.remove(&(p, t));
        if let Some(c) = self.processes[p as usize].calls.remove(&t) {
            self.closed(c.open);
            self.notice();
        }
        match r {
            // A name without an address has no error of its own here.
            Request::LookUp(_) => Answer::Addresses(vec![]),
            _ => Answer::Error(error.into()),
        }
    }

    /// The read or write that the thread stands before, of so many bytes at the most. None: it is of no more, or it is one
    /// that is never cut short.
    pub(crate) fn cut_short(&self, p: u32, t: u32, n: u32) -> Result<Option<Request>, Stop> {
        let Some(r) = self.system_call(p, t)? else { return Ok(None) };
        let process = &self.processes[p as usize];
        let sleeps = process.calls.contains_key(&t);
        let whole = |fd: u32| {
            process.number(fd).is_none_or(|o| match &self.open[&o].thing {
                // A datagram goes in one piece or not at all.
                Thing::Socket(s) => self.sockets.sockets.get(s).is_none_or(|s| s.kind == Kind::Datagram),
                Thing::Pipe { .. } | Thing::Console => false,
                Thing::File(_) | Thing::HostFile(_) => self.rules().files_are_done_whole,
                Thing::Watch(_) | Thing::Queue(_) | Thing::Counter(_) | Thing::Port(_) | Thing::Changes(_) => true,
            })
        };
        let first = |b: &Bytes| {
            let mut bytes = process.bytes(t, b);
            let shorter = n > 0 && (n as usize) < bytes.len() && !sleeps && !matches!(b, Bytes::Urgent(_));
            bytes.truncate(n as usize);
            shorter.then_some(Bytes::Own(bytes))
        };
        Ok(match r {
            Request::Read { fd, max, at } if n > 0 && n < max && !whole(fd) => Some(Request::Read { fd, max: n, at }),
            Request::Write { fd, bytes, at } if !whole(fd) => {
                first(&bytes).map(|bytes| Request::Write { fd, bytes, at })
            }
            _ => None,
        })
    }
}

/// Whether it is a system call that can give an error, whichever that is.
fn can_fail(r: &Request) -> bool {
    use NetCall::{Name, Option, Path, Shutdown, Waits};
    match r {
        Request::Net { call, .. } => {
            !matches!(call, Shutdown { .. } | Name { .. } | Path { .. } | Option(_) | Waits(_))
        }
        Request::Open { .. }
        | Request::Read { .. }
        | Request::Scatter { .. }
        | Request::Write { .. }
        | Request::Seek { .. }
        | Request::Mode { .. }
        | Request::Owner { .. }
        | Request::Changed { .. }
        | Request::Resize { .. }
        | Request::Sync { .. }
        | Request::SyncMapped { .. }
        | Request::Close { .. }
        | Request::Stat(_)
        | Request::List(_)
        | Request::Find(_)
        | Request::Path { .. }
        | Request::Map { .. }
        | Request::LockPart { .. }
        | Request::Make(_)
        | Request::Launch(_)
        | Request::LookUp(_) => true,
        _ => false,
    }
}
