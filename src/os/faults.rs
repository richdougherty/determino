//! System calls that fail, or do only a part, because a script says so: [`crate::step::Step::Refused`] and
//! [`crate::step::Step::Short`]. Only the answer is another. The file, the socket and the disk stay as they are, so what is
//! done once more can go well.

use crate::disk::Error;
use crate::guest::{Answer, Bytes, IoTarget, NetCall, PathCall, Request, Stop};
use crate::net::sockets::Kind;
use crate::os::{flags, Machine, Program, System, Thing};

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
        let r = self.next_request(p, t)?.filter(|r| !usual_errors(self.system, r).is_empty());
        Ok(r.filter(|r| process.memory.at_rest(t) && !self.is_held_up(p, t, r)))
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
        Ok(all)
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
                // Windows does all that it can of a file.
                Thing::File(_) | Thing::Real(_) => self.system.is_windows(),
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
        Request::Make(_) => vec!["EMFILE", "ENOMEM"],
        Request::Launch(_) => vec!["EAGAIN", "ENOMEM", "EACCES"],
        Request::LookUp(_) => vec!["ENOENT"],
        Request::Net { call, .. } => match call {
            NetCall::Connect(_) | NetCall::ConnectPath(_) => {
                vec!["ECONNREFUSED", "ETIMEDOUT", "EHOSTUNREACH", "ENETUNREACH", "EADDRNOTAVAIL", "EACCES"]
            }
            NetCall::Bind(_) | NetCall::BindPath(_) => vec!["EADDRINUSE", "EADDRNOTAVAIL", "EACCES"],
            NetCall::Listen(_) => vec!["EADDRINUSE"],
            NetCall::Accept => vec!["EMFILE", "ECONNABORTED", "ENOMEM"],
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
