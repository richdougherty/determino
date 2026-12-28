//! Windows's completion ports: a program begins to read, write, accept or connect, goes on, and hears from the port what
//! came of it. Simple: what can be done at once is, as soon as it is begun; and what is written is taken from memory
//! then, too, though the system may do that later.

use crate::disk::Error;
use crate::jvm::native::sys::number_of;
use crate::memory::Key;
use crate::net::sockets::{Address, Waits};
use crate::os::{Machine, Thing};
use serde::{Deserialize, Serialize};
use std::collections::VecDeque;

/// What came of something that was begun.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Completion {
    /// The system's number, or 0.
    pub error: i64,
    pub bytes: u32,
    /// What the program chose for that file or socket.
    pub key: u32,
    /// The address that it gave for this, or 0.
    pub overlapped: u64,
}

pub type Port = VecDeque<Completion>;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Act {
    /// Where to, each with how many.
    Receive(Vec<(u64, u64)>),
    /// What, and how much of it went.
    Send(Vec<u8>, usize),
    Connect(Address),
    /// The open file of a new socket that will be the connection's.
    Accept(u32),
    /// A part of the file, from where on and how much, and whether others may have it too.
    Lock((u64, u64), bool),
    /// It is done: so many bytes.
    Done(u32),
    /// What happens in a directory: where to, with room for how much, and whether of those below it, too.
    Changes(u64, u32, bool),
}

/// Something begun that isn't done.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Begun {
    pub open: u32,
    pub process: u32,
    pub overlapped: u64,
    pub act: Act,
}

/// The file or socket was closed, or its thread is gone.
const ABORTED: i64 = 995;

/// Of the system's own numbers, which aren't Winsock's: name, number, words.
pub(crate) const PORT_ERRORS: [(&str, i64, &str); 8] = [
    ("", ABORTED, "The I/O operation has been aborted because of either a thread exit or an application request"),
    ("EACCES", 5, "Access is denied"),
    ("ECONNRESET", 64, "The specified network name is no longer available"),
    ("ETIMEDOUT", 121, "The semaphore timeout period has expired"),
    ("ECONNREFUSED", 1225, "The remote computer refused the network connection"),
    (
        "ENETUNREACH",
        1231,
        "The network location cannot be reached. For information about network troubleshooting, see Windows Help",
    ),
    (
        "EHOSTUNREACH",
        1232,
        "The network location cannot be reached. For information about network troubleshooting, see Windows Help",
    ),
    ("ECONNABORTED", 1236, "The network connection was aborted by the local system"),
];

fn number(error: Error) -> i64 {
    PORT_ERRORS.iter().find(|e| e.0 == error).map_or_else(|| number_of(error), |e| e.1)
}

impl Machine {
    /// Begins it. Was it done at once? The port is told also then; but not of an error that comes at once.
    pub(crate) fn begins(&mut self, mut b: Begun) -> Result<bool, Error> {
        if let Act::Connect(to) = b.act {
            let (s, now) = (self.socket_of(b.open)?, self.now());
            _ = self.sockets.connect(s, Some(to), now)?;
        }
        let waits = self.sockets.begun.iter().any(|o| o.goes_before(&b));
        match if waits { None } else { self.goes_on(&mut b) } {
            None => {
                self.sockets.begun.push(b);
                Ok(false)
            }
            Some(outcome) => {
                self.completes(b.open, b.overlapped, Ok(outcome?));
                Ok(true)
            }
        }
    }

    fn socket_of(&self, open: u32) -> Result<u32, Error> {
        match self.open.get(&open).map(|o| &o.thing) {
            Some(Thing::Socket(s)) => Ok(*s),
            _ => Err("ENOTSOCK"),
        }
    }

    /// As far as it can now; what came of it if it is done.
    fn goes_on(&mut self, b: &mut Begun) -> Option<Result<u32, Error>> {
        self.tries(b).map_or_else(|e| Some(Err(e)), |done| done.map(Ok))
    }

    fn tries(&mut self, b: &mut Begun) -> Result<Option<u32>, Error> {
        if let Act::Done(n) = b.act {
            return Ok(Some(n));
        }
        if let Act::Lock(range, shared) = b.act {
            return Ok(self.has_locked(b.open, range, shared)?.then_some(0));
        }
        if let Act::Changes(at, room, tree) = b.act {
            let told = self.reads_changes(b.open, room as usize, tree)?;
            return Ok(told.map(|told| {
                self.processes[b.process as usize].memory.store_from_outside(at, &told, Key::Told(b.overlapped));
                told.len() as u32
            }));
        }
        let s = self.socket_of(b.open)?;
        match &mut b.act {
            Act::Receive(places) => {
                let most: u64 = places.iter().map(|p| p.1).sum();
                let Ok(bytes) = self.sockets.read(s, most as usize)? else { return Ok(None) };
                let mut left = &bytes[..];
                for (at, n) in places {
                    let (here, rest) = left.split_at(left.len().min(*n as usize));
                    self.processes[b.process as usize].memory.store_from_outside(*at, here, Key::Told(b.overlapped));
                    left = rest;
                }
                Ok(Some(bytes.len() as u32))
            }
            Act::Send(bytes, done) => match self.sends_by(s, |sockets| sockets.write(s, &bytes[*done..]))? {
                Ok(n) => Ok(Some((*done + n) as u32)),
                Err(Waits(n)) => {
                    *done += n;
                    Ok(None)
                }
            },
            Act::Connect(_) => Ok(self.sockets.connected(s)?.ok().map(|()| 0)),
            Act::Accept(other) => {
                let old = self.socket_of(*other).map_err(|_| "")?;
                let Ok(new) = self.sockets.accept(s)? else { return Ok(None) };
                self.sockets.sockets.remove(&old);
                self.open.get_mut(other).expect("the same").thing = Thing::Socket(new);
                Ok(Some(0))
            }
            Act::Lock(..) | Act::Done(_) | Act::Changes(..) => unreachable!("said above"),
        }
    }

    /// Whatever was begun goes on as far as it can.
    pub(crate) fn all_go_on(&mut self) {
        let mut i = 0;
        while i < self.sockets.begun.len() {
            let mut b = self.sockets.begun[i].clone();
            let waits = self.sockets.begun[..i].iter().any(|o| o.goes_before(&b));
            match if waits { None } else { self.goes_on(&mut b) } {
                None => {
                    self.sockets.begun[i] = b;
                    i += 1;
                }
                Some(outcome) => {
                    self.sockets.begun.remove(i);
                    self.completes(b.open, b.overlapped, outcome);
                }
            }
        }
    }

    /// What was begun with it ends, as it is closed.
    pub(crate) fn ends_what_was_begun(&mut self, open: u32) {
        self.cancels(open);
        self.sockets.joined.remove(&open);
        self.sockets.reports.remove(&open);
    }

    pub(crate) fn cancels(&mut self, open: u32) {
        let (gone, stay) = std::mem::take(&mut self.sockets.begun).into_iter().partition(|b: &Begun| b.open == open);
        self.sockets.begun = stay;
        for b in gone {
            self.completes(open, b.overlapped, Err(""));
        }
    }

    fn completes(&mut self, open: u32, overlapped: u64, outcome: Result<u32, Error>) {
        let Some((port, key)) = self.sockets.joined.get(&open).copied() else { return };
        let (error, bytes) = outcome.map_or_else(|e| (number(e), 0), |n| (0, n));
        if let Some(p) = self.sockets.ports.get_mut(&port) {
            p.push_back(Completion { error, bytes, key, overlapped });
        }
    }
}

impl Begun {
    /// Two of one kind about one socket come one after the other; locks each by themselves.
    fn goes_before(&self, other: &Begun) -> bool {
        let is_lock = matches!(self.act, Act::Lock(..));
        !is_lock && self.open == other.open && std::mem::discriminant(&self.act) == std::mem::discriminant(&other.act)
    }
}
