//! What goes into the calls of a kernel, and what comes of them: numbers, addresses, and what a new process is to be. The
//! kernel's side is in [`crate::os`] and [`crate::net`].

use super::Bytes;
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};

/// Linux's, on x86.
pub mod flags {
    pub const WRITE: u32 = 0o1;
    pub const READ_AND_WRITE: u32 = 0o2;
    pub const MAKE: u32 = 0o100;
    pub const NEW: u32 = 0o200;
    pub const CUT: u32 = 0o1000;
    pub const APPEND: u32 = 0o2000;
    pub const NO_WAIT: u32 = 0o4000;
    pub const CONTENTS_SAFE: u32 = 0o10000;
    pub const ALL_SAFE: u32 = 0o4010000;
    pub const DIRECTORY: u32 = 0o200000;
    pub const NO_LINK: u32 = 0o400000;
    // Windows's, which others haven't: what nobody else may while it is open; it is only asked about; it isn't to be a
    // directory; and its name goes with the last who has it open.
    pub const NO_READING: u32 = 1 << 24;
    pub const NO_WRITING: u32 = 1 << 25;
    pub const NO_DELETING: u32 = 1 << 26;
    pub const ASKS: u32 = 1 << 27;
    pub const NO_DIRECTORY: u32 = 1 << 28;
    pub const GOES: u32 = 1 << 29;
    /// Not what a link leads to, but the link: Windows opens it.
    pub const LINK_ITSELF: u32 = 1 << 31;
    /// The console, for what a program says of its errors.
    pub const ERRORS: u32 = 1 << 30;
}

/// What `poll` and `epoll` tell, by Linux's numbers.
pub mod events {
    pub const IN: u32 = 1;
    pub const OUT: u32 = 4;
    pub const ERROR: u32 = 8;
    pub const GONE: u32 = 16;
    pub const NO_NUMBER: u32 = 32;
    /// Once, until it is asked for again.
    pub const ONCE: u32 = 1 << 30;
    pub const EDGE: u32 = 1 << 31;
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default, Debug, Serialize, Deserialize)]
pub struct Address {
    pub ip: Ip,
    pub port: u16,
}

impl std::fmt::Display for Address {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        match self.ip {
            Ip::Four(_) => write!(f, "{}:{}", self.ip, self.port),
            Ip::Six(..) => write!(f, "[{}]:{}", self.ip, self.port),
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Kind {
    Stream,
    Datagram,
    /// A stream between two sockets of one machine, whose name is a path.
    Path,
}

/// What is to be done to a membership.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Change {
    Join,
    Leave,
    /// Not to hear a sender any more, and to hear it again.
    Block,
    Unblock,
}

/// How a process starts another: what `fork` and `exec` do together.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Launch {
    pub program: Bytes,
    /// The words after it, with a nought behind each.
    pub words: Bytes,
    /// `NAME=value`, likewise. None: as the one that starts it.
    pub environment: Option<Bytes>,
    /// None: as the one that starts it.
    pub directory: Option<Bytes>,
    /// Which of its open files are to be the new one's input, output and errors.
    pub numbers: [u32; 3],
}

/// What a process has said of a signal.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum SignalAction {
    Ignores,
    /// Its JVM tells Java's code of it, in a thread of its own.
    Tells,
}

/// What a JVM is to tell of its threads while they all stand still: of which, and what.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Report {
    /// Of those with these numbers, which are so many longs from there; or of all.
    Some { ids: Option<(u64, u32)>, depth: i64, monitors: bool, locks: bool },
    /// Those who wait for one another in a circle: for monitors, or for locks as well.
    Circles { locks: bool },
}

impl Report {
    /// Without a trace each thread goes on meanwhile.
    pub(crate) fn stops_all(&self) -> bool {
        !matches!(self, Report::Some { depth: 0, .. })
    }
}
