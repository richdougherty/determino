//! What a path leads to: names for files, which whoever has a file's bytes and whoever has its name agree on.

use serde::{Deserialize, Serialize};

/// In an address of a process's memory: whether it can be used has to be looked at first. No address is as high itself.
pub const SUSPECT: u64 = 1 << 62;

/// A file or a directory of a disk, by its number.
pub type Node = u32;

/// What a path leads to.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Place {
    Node(Node),
    /// A class file of the JDK's, or a directory above one.
    Jdk(String),
    /// On no disk: the kernel's own.
    Device(Device),
}

/// The files under `/dev` that every program may use, and that folder. Simple: `/` doesn't list it, and nothing else is in it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Device {
    Folder,
    Null,
    Zero,
    /// Noughts, and no room for what is written.
    Full,
    Random,
    Urandom,
}
