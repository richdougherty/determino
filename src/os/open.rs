//! What is open: files, and what else has a number.

use crate::disk::Place;
use crate::os::inotify::Name;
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
    /// A file of the real world's, by its number in [`crate::outside`].
    Real(u32),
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
    /// How many bytes it has taken so far.
    pub done: u32,
    /// A signal has come for the thread.
    pub signalled: bool,
}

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

/// How many numbers a process may have open.
pub(crate) const MOST_OPEN: usize = 1024;

#[cfg(test)]
mod tests {
    use crate::disk::system::System;

    #[test]
    fn flags_for_open_come_out_as_linuxs() {
        use super::flags::*;
        assert_eq!(System::Mac.flags(0x200 | 0x400 | 1), (MAKE | CUT | WRITE) as i64);
        assert_eq!(System::Mac.flags(0x800 | 0x200 | 0x8 | 2), (NEW | MAKE | APPEND | READ_AND_WRITE) as i64);
        assert_eq!(System::Linux.flags(0o2101), 0o2101);
    }
}
