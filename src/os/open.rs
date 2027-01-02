//! What is open: files, and what else has a number.

use crate::disk::Place;
use crate::os::inotify::Name;
use determino_base::clock::Deadline;
use serde::{Deserialize, Serialize};

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Open {
    pub thing: Thing,
    pub at: u64,
    pub flags: u32,
    /// How many numbers lead here.
    pub users: u32,
    /// How often it has been told that the drive refused a page of its file.
    pub told: u32,
    /// The directory and the name there that a file was opened by. Linux tells whoever watches of what is written by it.
    pub by: Option<Name>,
    /// On Windows: it has written since it last told of that, which it does when it is flushed or closed.
    pub wrote: bool,
}

/// What can be open: a file, or one of `Sockets` by its number there.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Thing {
    Console,
    File(Place),
    Socket(u32),
    Pipe {
        of: u32,
        writes: bool,
    },
    Watch(u32),
    Queue(u32),
    Counter(u32),
    Port(u32),
    Changes(u32),
    /// A file of the host's, by its number in [`crate::host`].
    HostFile(u32),
}

impl Open {
    pub fn place(&self) -> Option<&Place> {
        match &self.thing {
            Thing::File(place) => Some(place),
            _ => None,
        }
    }
}

/// A call of the kernel's that a thread sleeps in. It uses the open file itself: closing the number beside it doesn't end
/// it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Call {
    pub open: u32,
    /// The number that it was made with, which may lead elsewhere by now.
    pub fd: u32,
    /// How many bytes it has taken so far.
    pub done: u32,
    /// A signal has come for the thread.
    pub signalled: bool,
    /// The socket's own options say how long it waits.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub until: Option<Deadline>,
}

#[cfg(test)]
mod tests {
    use crate::disk::system::System;

    #[test]
    fn flags_for_open_come_out_as_linuxs() {
        use crate::guest::calls::flags::*;
        assert_eq!(System::Mac.flags(0x200 | 0x400 | 1), (MAKE | CUT | WRITE) as i64);
        assert_eq!(System::Mac.flags(0x800 | 0x200 | 0x8 | 2), (NEW | MAKE | APPEND | READ_AND_WRITE) as i64);
        assert_eq!(System::Linux.flags(0o2101), 0o2101);
    }
}
