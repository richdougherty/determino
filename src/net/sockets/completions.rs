//! What was begun on Windows and isn't done, and what a completion port has to tell. How it is done is in
//! `os/completion_ports.rs`.

use super::Address;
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

impl Begun {
    /// Two of one kind about one socket come one after the other; locks each by themselves.
    pub(crate) fn goes_before(&self, other: &Begun) -> bool {
        let is_lock = matches!(self.act, Act::Lock(..));
        !is_lock && self.open == other.open && std::mem::discriminant(&self.act) == std::mem::discriminant(&other.act)
    }
}
