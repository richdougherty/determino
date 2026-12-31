//! System calls that fail, or do only a part, because a script says so: [`crate::step::Step::Refused`] and
//! [`crate::step::Step::Short`]. Only the answer is another. The file, the socket and the disk stay as they are, so what is
//! done once more can go well.

use crate::disk::{Error, Place};
use crate::guest::{Answer, Bytes, IoTarget, NetCall, PathCall, Request, Stop};
use crate::net::sockets::Kind;
use crate::os::rules::rules;
use crate::os::{flags, Machine, Program, System, Thing};
use determino_base::clock::{Clock, Deadline};

/// What a system call changes on the disk.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct FileChange {
    /// `write`, `sync`, `rename` and so on.
    pub does: &'static str,
    /// The file, as a program names it. One that has no name any more is `(deleted)`.
    pub path: String,
    /// The other path of a call with two.
    pub to: Option<String>,
    /// How many bytes it writes, or how long it makes the file.
    pub size: u64,
    /// How many more pages the disk needs for it.
    pub pages: u64,
}

impl Machine {
    /// What the system call that a thread of the program stands before changes on the disk: a file's bytes or size, whether
    /// they are safe, or a name. Not the modes and the times of files, nor what is stored to mapped ones.
    pub fn file_change(&self, p: u32, t: u32) -> Result<Option<FileChange>, Stop> {
        Ok(self.system_call(p, t)?.and_then(|r| self.change_of(p, t, &r)))
    }

    fn change_of(&self, p: u32, t: u32, r: &Request) -> Option<FileChange> {
        let process = &self.processes[p as usize];
        let shown = |n| self.disk.path_of(n).map_or("(deleted)".into(), |path| self.disk.absolute(&path));
        let node = |fd: &u32| match self.open.get(&process.number(*fd)?)?.place() {
            Some(Place::Node(n)) => Some(*n),
            _ => None,
        };
        let change = |does, path, size, pages| Some(FileChange { does, path, to: None, size, pages });
        let given = |path: &Bytes| Some(self.disk.absolute(&self.path_given(p, t, path).ok()?));
        match r {
            Request::Write { .. } => {
                let h = self.half(p, t, r)?;
                let pages = self.disk.pages_needed(h.node, h.from as usize, h.count as usize);
                change("write", shown(h.node), h.count, pages)
            }
            Request::Resize { fd, size } => change("resize", shown(node(fd)?), *size, 0),
            Request::Sync { fd, .. } => change("sync", shown(node(fd)?), 0, 0),
            Request::SyncMapped { at, .. } => {
                let mut files = process.memory.space.files();
                let is_in = |start: u64, parts: &[(u64, u64)]| {
                    parts.iter().any(|(from, count)| start + from <= *at && *at < start + from + count)
                };
                let (_, file) = files.find(|(start, file)| is_in(*start, &file.parts))?;
                let Some(Place::Node(n)) = &file.of else { return None };
                change("sync", shown(*n), 0, 0)
            }
            Request::Open { path, flags, .. } => {
                let inside = self.path_given(p, t, path).ok()?;
                let there = self.disk.find(&inside).ok();
                let is_empty = there.as_ref().is_none_or(|place| self.disk.bytes(place).map_or(true, |b| b.is_empty()));
                let does = match there {
                    None if flags & flags::MAKE != 0 => "create",
                    Some(Place::Node(_)) if flags & flags::CUT != 0 && !is_empty => "empty",
                    _ => return None,
                };
                change(does, self.disk.absolute(&inside), 0, 0)
            }
            Request::Path { path, call } => {
                let (does, to, pages) = match call {
                    PathCall::MakeDirectory(_) => ("make directory", None, 1),
                    PathCall::Remove { .. } => ("remove", None, 0),
                    PathCall::Rename(to) | PathCall::Move { to, .. } => ("rename", Some(to), 0),
                    PathCall::Link(to) => ("link", Some(to), 0),
                    PathCall::MakeLink { to, .. } => ("make link", Some(to), 0),
                    PathCall::Clone(to) => ("clone", Some(to), 0),
                    _ => return None,
                };
                let to = to.and_then(given);
                Some(FileChange { to, ..change(does, given(path)?, 0, pages)? })
            }
            _ => None,
        }
    }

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
        let r = self.next_request(p, t)?.filter(|r| !usual_errors(self.system, r).is_empty());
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

    /// The errors that this call can well have on such a system, the likeliest first. A script may name others.
    pub fn possible_errors(&self, p: u32, t: u32) -> Result<Vec<Error>, Stop> {
        let Some(r) = self.system_call(p, t)? else { return Ok(vec![]) };
        let mut all = usual_errors(self.system, &r);
        if let Request::Read { fd, .. } | Request::Scatter { fd, .. } | Request::Write { fd, .. } = r {
            let open = self.processes[p as usize].number(fd).map(|o| &self.open[&o].thing);
            let is_file = matches!(open, Some(Thing::File(_) | Thing::Real(_)));
            all.retain(|e| is_file != matches!(*e, "ECONNRESET" | "ETIMEDOUT" | "EPIPE"));
        }
        if let Request::Write { fd, .. } | Request::Net { fd, call: NetCall::Send { .. } } = r {
            // Its buffer can be full, whoever filled it.
            let open = self.processes[p as usize].number(fd).map(|o| &self.open[&o]);
            if open.is_some_and(|o| matches!(o.thing, Thing::Socket(_)) && o.flags & flags::NO_WAIT != 0) {
                all.push("EAGAIN");
            }
        }
        Ok(all)
    }

    /// Whether the call reads or writes a socket whose calls wait until they can.
    pub(crate) fn waits_at_socket(&self, p: u32, r: &Request) -> bool {
        let fd = match *r {
            Request::Read { fd, .. } | Request::Write { fd, .. } => fd,
            Request::Net { fd, call: NetCall::Send { .. } | NetCall::Receive { .. } } => fd,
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
                Thing::File(_) | Thing::Real(_) => self.rules().files_are_done_whole,
                _ => true,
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

impl Machine {
    /// The read or write that the thread stands before and could do now, if it would transfer more than `n` bytes and a
    /// system may do only so many of them: `read` or `write`, the file or the other end of the connection, and how many
    /// bytes it would transfer.
    pub(crate) fn could_be_short(&self, p: u32, t: u32, n: u32) -> Result<Option<FileChange>, Stop> {
        let Some(r) = self.system_call(p, t)? else { return Ok(None) };
        let (Request::Read { fd, .. } | Request::Write { fd, .. }) = &r else { return Ok(None) };
        if self.cut_short(p, t, n)?.is_none() || !self.ready(p, t, &r) {
            return Ok(None);
        }
        let process = &self.processes[p as usize];
        let Some(open) = process.number(*fd).and_then(|o| self.open.get(&o)) else { return Ok(None) };
        let (does, most) = match &r {
            Request::Read { max, .. } => ("read", *max as u64),
            Request::Write { bytes, .. } => ("write", process.bytes(t, bytes).len() as u64),
            _ => return Ok(None),
        };
        let (path, there) = match &open.thing {
            Thing::Socket(s) => {
                let Some(s) = self.sockets.sockets.get(s) else { return Ok(None) };
                (s.remote.map_or("(socket)".into(), |a| a.to_string()), s.arrived.len() as u64)
            }
            Thing::File(_) => {
                let Some(h) = self.half(p, t, &r) else { return Ok(None) };
                let size = self.disk.bytes(&Place::Node(h.node)).map_or(0, |b| b.len() as u64);
                let path = self.disk.path_of(h.node).map_or("(deleted)".into(), |path| self.disk.absolute(&path));
                (path, size.saturating_sub(h.from))
            }
            Thing::Console => ("(console)".into(), most),
            _ => ("(pipe)".into(), most),
        };
        let size = if does == "read" { most.min(there) } else { most };
        Ok((size > n as u64).then_some(FileChange { does, path, to: None, size, pages: 0 }))
    }
}

fn usual_errors(system: System, r: &Request) -> Vec<Error> {
    let windows = system.is_windows();
    let mut all = match r {
        Request::Open { flags, .. } if flags & flags::MAKE != 0 => {
            vec!["ENOSPC", "EACCES", "EMFILE", "EROFS", "EIO"]
        }
        Request::Open { .. } => vec!["EACCES", "EMFILE", "ENOENT", "EIO"],
        Request::Read { .. } | Request::Scatter { .. } => vec!["EIO", "ECONNRESET", "ETIMEDOUT"],
        Request::Write { .. } => vec!["ENOSPC", "EIO", "EPIPE", "ECONNRESET", "EFBIG"],
        Request::Seek { .. } | Request::Mode { .. } | Request::Changed { .. } => vec!["EIO"],
        Request::Resize { .. } => vec!["EIO", "ENOSPC", "EFBIG"],
        Request::Sync { .. } | Request::SyncMapped { .. } => vec!["EIO", "ENOSPC"],
        Request::Close { .. } => vec!["EIO", "ENOSPC"],
        Request::Stat(IoTarget::Number(_)) => vec!["EIO"],
        Request::Stat(_) => vec!["EACCES", "ENOENT", "EIO"],
        Request::List(_) | Request::Find(_) => vec!["EACCES", "EMFILE", "ENOENT", "EIO"],
        Request::Path { call, .. } => match call {
            PathCall::MakeLink { .. } if windows => vec!["ENOPRIVILEGE", "ENOSPC", "EACCES"],
            PathCall::MakeDirectory(_) | PathCall::Link(_) | PathCall::MakeLink { .. } | PathCall::Clone(_) => {
                vec!["ENOSPC", "EACCES", "EROFS", "EIO"]
            }
            PathCall::Rename(_) | PathCall::Move { .. } => vec!["EACCES", "EXDEV", "EBUSY", "ENOSPC", "EROFS", "EIO"],
            PathCall::Remove { .. } => vec!["EACCES", "EBUSY", "EROFS", "EIO"],
            _ => vec!["EACCES", "ENOENT", "EIO"],
        },
        Request::Map { .. } => vec!["ENOMEM", "EACCES"],
        Request::LockPart { .. } => vec!["EIO"],
        Request::Make(kind) => vec![rules(system).when_full(*kind), "ENOMEM"],
        Request::Launch(_) => vec!["EAGAIN", "ENOMEM", "EACCES"],
        Request::LookUp(_) => vec!["ENOENT"],
        Request::Net { call, .. } => match call {
            NetCall::Connect(_) | NetCall::ConnectPath(_) => {
                vec!["ECONNREFUSED", "ETIMEDOUT", "EHOSTUNREACH", "ENETUNREACH", "EADDRNOTAVAIL", "EACCES"]
            }
            NetCall::Bind(_) | NetCall::BindPath(_) => vec!["EADDRINUSE", "EADDRNOTAVAIL", "EACCES"],
            NetCall::Listen(_) => vec!["EADDRINUSE"],
            NetCall::Accept => vec![rules(system).no_more_sockets, "ECONNABORTED", "ENOMEM"],
            NetCall::Send { .. } => vec!["ENETUNREACH", "EHOSTUNREACH", "EMSGSIZE", "EPERM"],
            NetCall::Receive { .. } => vec!["ECONNREFUSED", "ENOMEM"],
            NetCall::SetOption(..) | NetCall::Group { .. } => vec!["EINVAL", "ENOMEM"],
            _ => vec![],
        },
        _ => vec![],
    };
    all.retain(|e| crate::disk::system::error_named(e).is_some() && !(windows && matches!(*e, "EIO" | "EFBIG")));
    all
}
