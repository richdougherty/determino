//! What whoever drives a world can ask of the system call that a thread stands before: which errors it can well have, what it
//! changes on the disk, and whether it could be cut short. Nothing here changes anything, and no machine needs it.

use crate::disk::system::System;
use crate::disk::{Error, Place};
use crate::guest::{Bytes, IoTarget, NetCall, PathCall, Request, Stop};
use crate::os::rules::rules;
use crate::os::{flags, Machine, Thing};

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

    /// The errors that this call can well have on such a system, the likeliest first. A script may name others.
    pub fn possible_errors(&self, p: u32, t: u32) -> Result<Vec<Error>, Stop> {
        let Some(r) = self.system_call(p, t)? else { return Ok(vec![]) };
        let mut all = usual_errors(self.system, &r);
        if let Request::Read { fd, .. } | Request::Scatter { fd, .. } | Request::Write { fd, .. } = r {
            let open = self.processes[p as usize].number(fd).map(|o| &self.open[&o].thing);
            let is_file = matches!(open, Some(Thing::File(_) | Thing::HostFile(_)));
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

/// The errors that this call can well have on such a system, the likeliest first.
fn usual_errors(system: System, r: &Request) -> Vec<Error> {
    let windows = system.is_windows();
    let mut all = match r {
        Request::Open { flags, .. } if flags & flags::MAKE != 0 => {
            vec!["ENOSPC", "EACCES", "EMFILE", "EROFS", "EIO"]
        }
        Request::Open { .. } => vec!["EACCES", "EMFILE", "ENOENT", "EIO"],
        Request::Read { .. } | Request::Scatter { .. } => vec!["EIO", "ECONNRESET", "ETIMEDOUT"],
        Request::Write { .. } => vec!["ENOSPC", "EIO", "EPIPE", "ECONNRESET", "EFBIG"],
        Request::Seek { .. } | Request::Mode { .. } | Request::Owner { .. } | Request::Changed { .. } => vec!["EIO"],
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
            NetCall::Shutdown { .. }
            | NetCall::Name { .. }
            | NetCall::Path { .. }
            | NetCall::Option(_)
            | NetCall::Waits(_)
            | NetCall::Partner => vec![],
        },
        _ => vec![],
    };
    all.retain(|e| crate::disk::system::error_named(e).is_some() && !(windows && matches!(*e, "EIO" | "EFBIG")));
    all
}
