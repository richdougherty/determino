//! What is asked of a real system of the POSIX kind, Linux or macOS: a thin layer, and all that this program does on the host goes
//! through it. What goes in and comes out is plain data, so that another can stand in its place, as a made-up one does in
//! tests. Windows would have a layer of its own.
//!
//! What can be done at once has an answer. What can take long is begun, and what comes of it is an [`Event`]. Files, sockets and
//! processes have numbers that the layer gives out, each once.

use crate::disk::system::error_named;
use crate::disk::Error;
use crate::net::sockets::Address;
use serde::{Deserialize, Serialize};
use std::time::Duration;

pub type Number = u32;

/// What the system says of itself and of the process that this program is.
#[derive(Clone, Debug, Default)]
pub struct About {
    pub is_mac: bool,
    pub host: String,
    /// The address by which others reach it, if there is one.
    pub ip: Option<u32>,
    pub ipv6: bool,
    pub process: i64,
    pub directory: String,
    /// `NAME=value` each.
    pub environment: Vec<String>,
    /// By the names that the JDK has for it: see `SystemProps.Raw`.
    pub properties: Vec<(String, String)>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Stat {
    pub mode: u32,
    /// The device, and the number there.
    pub file: (u64, u64),
    pub names: u64,
    pub size: u64,
    /// In nanoseconds since 1970.
    pub changed: i64,
    #[serde(default)]
    pub user: u32,
    #[serde(default)]
    pub group: u32,
}

/// A file by its path, or, where that is a link, the link itself; or one that is open.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum FileTarget<'a> {
    Path(&'a [u8]),
    Itself(&'a [u8]),
    Open(Number),
}

/// What is done to a name.
#[derive(Clone, PartialEq, Eq, Hash, Debug)]
pub enum DirOp {
    MakeDirectory(u32),
    Remove {
        directory: bool,
    },
    Rename(Vec<u8>),
    Link(Vec<u8>),
    /// The path becomes a link to there.
    MakeLink(Vec<u8>),
}

/// What a child has as its input, output or errors.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug)]
pub enum ChildStdio {
    Nothing,
    /// This program's own, by its number.
    Ours(u32),
    File(Number),
    /// A pipe to us.
    Pipe,
    /// The same as its output.
    Same,
}

#[derive(Clone, PartialEq, Eq, Hash, Debug)]
pub struct Command {
    /// The file.
    pub path: Vec<u8>,
    /// The program's name first.
    pub words: Vec<Vec<u8>>,
    pub environment: Vec<Vec<u8>>,
    pub directory: Vec<u8>,
    pub has: [ChildStdio; 3],
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Child {
    pub number: Number,
    pub process: i64,
    /// Of its input, output and errors: those that are pipes.
    pub pipes: [Option<Number>; 3],
}

/// How far a datagram goes. `None`: as the system does it.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Default)]
pub struct Goes {
    /// To an address that is everybody's.
    pub to_all: bool,
    /// Over so many networks, to a group; 0 stays on this computer.
    pub hops: Option<u32>,
    /// Whether this computer's own members of the group get it.
    pub to_ours: Option<bool>,
}

/// An error in what is written down and read again.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Failed(pub Error);

impl Serialize for Failed {
    fn serialize<S: serde::Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        s.serialize_str(self.0)
    }
}

impl<'d> Deserialize<'d> for Failed {
    fn deserialize<D: serde::Deserializer<'d>>(d: D) -> Result<Failed, D::Error> {
        // There are few of them.
        String::deserialize(d).map(|name| Failed(error_named(&name).unwrap_or_else(|| name.leak())))
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Event {
    /// This was read from the terminal, a connection or a pipe. More is read there once [`Posix::goes_on`] is called.
    Bytes(Number, #[serde(with = "super::recording::bytes")] Vec<u8>),
    /// It is at its end, or can't be read any more.
    End(Number, Option<Failed>),
    /// So many bytes are written.
    Wrote(Number, usize),
    /// Nothing more can be.
    Broke(Number),
    /// Its own address, and the other end's.
    Connected(Number, Result<(Address, Address), Failed>),
    /// By that listener: the connection, and the same two.
    Accepted(Number, Number, Address, Address),
    Datagram(Number, Address, #[serde(with = "super::recording::bytes")] Vec<u8>),
    /// What [`Posix::looks_up`] was asked.
    Known(Number, Vec<u32>),
    Named(Number, Option<String>),
    /// What [`Posix::waits_to_lock`] was asked.
    Locked(Number, Result<(), Failed>),
    /// What happened in a directory that is watched: the names, and what as in [`crate::net::sockets::happens`].
    Changed(Number, Vec<(String, u32)>),
    /// The status, or 128 and the signal.
    Exited(Number, i32),
}

pub trait Posix: Send {
    fn about(&mut self) -> About;
    /// Nanoseconds since some time or other, which only grow; and since 1970.
    fn clocks(&mut self) -> (u64, i64);
    fn random(&mut self, count: usize) -> Result<Vec<u8>, Error>;

    /// The flags are those of [`crate::os::flags`].
    fn open(&mut self, path: &[u8], flags: u32, mode: u32) -> Result<Number, Error>;
    /// Whatever has this number.
    fn close(&mut self, n: Number);
    /// From where it stands, or from there.
    fn read(&mut self, file: Number, most: usize, at: Option<u64>) -> Result<Vec<u8>, Error>;
    fn write(&mut self, file: Number, bytes: &[u8], at: Option<u64>) -> Result<usize, Error>;
    /// From the beginning (0), from where it stands (1), or from the end (2).
    fn seek(&mut self, file: Number, to: i64, from: u32) -> Result<u64, Error>;
    fn resize(&mut self, file: Number, size: u64) -> Result<(), Error>;
    fn sync(&mut self, file: Number, contents_only: bool) -> Result<(), Error>;
    /// So many bytes of it from there on, for this process: to read (shared) or to write, or `None`: no more. False: another has them.
    fn locks(&mut self, file: Number, from: u64, count: u64, shared: Option<bool>) -> Result<bool, Error>;
    /// The same when the other lets go: [`Event::Locked`] tells it.
    fn waits_to_lock(&mut self, file: Number, from: u64, count: u64, shared: bool) -> Number;
    fn stat(&mut self, of: FileTarget) -> Result<Stat, Error>;
    fn set_mode(&mut self, of: FileTarget, mode: u32) -> Result<(), Error>;
    /// None: as it was.
    fn set_owner(&mut self, of: FileTarget, user: Option<u32>, group: Option<u32>) -> Result<(), Error>;
    /// When it was changed.
    fn set_time(&mut self, of: FileTarget, at: i64) -> Result<(), Error>;
    fn list(&mut self, path: &[u8]) -> Result<Vec<String>, Error>;
    fn does(&mut self, path: &[u8], what: &DirOp) -> Result<(), Error>;
    /// From now on it is told what happens in this directory, until the number is closed.
    fn watches(&mut self, path: &[u8]) -> Result<Number, Error>;
    fn link_to(&mut self, path: &[u8]) -> Result<Vec<u8>, Error>;
    /// The path without links. All of it has to be there.
    fn real(&mut self, path: &[u8]) -> Result<Vec<u8>, Error>;
    /// As `access`: read 4, write 2, run 1.
    fn may(&mut self, path: &[u8], what: u32) -> Result<(), Error>;
    /// Bytes that are free, and that there are.
    fn space(&mut self, path: &[u8]) -> Result<(u64, u64), Error>;

    /// To its output, or its errors.
    fn prints(&mut self, errors: bool, bytes: &[u8]) -> Result<(), Error>;
    /// What is typed is read from now on.
    fn listens_to_input(&mut self) -> Number;
    /// Who has taken what was read from there wants more.
    fn goes_on(&mut self, n: Number);
    /// To a connection or a pipe. It is told when they are gone out.
    fn sends(&mut self, n: Number, bytes: Vec<u8>);
    /// Nothing more is sent there; the other end is told so after what is on its way.
    fn ends(&mut self, n: Number);

    /// The address with a port that the system chose, if it was 0. Nobody is let in yet.
    fn binds(&mut self, at: Address) -> Result<(Number, Address), Error>;
    fn listens(&mut self, n: Number);
    fn connects(&mut self, to: Address) -> Number;
    fn has_datagrams(&mut self, at: Address) -> Result<(Number, Address), Error>;
    fn sends_datagram(&mut self, n: Number, to: Address, bytes: &[u8], goes: Goes) -> Result<(), Error>;
    /// Joins the group, or leaves it, by the interface with this address.
    fn joins(&mut self, n: Number, group: u32, by: u32, joins: bool) -> Result<(), Error>;
    fn looks_up(&mut self, name: &str) -> Number;
    fn names(&mut self, ip: u32) -> Number;

    fn starts(&mut self, command: &Command) -> Result<Child, Error>;
    fn signals(&mut self, process: i64, signal: i32) -> Result<(), Error>;

    /// What happened next, if something has.
    fn comes(&mut self) -> Option<Event>;
    /// Until something has happened that nobody has heard of, or for so much time at the most.
    fn waits(&mut self, most: Duration);
}
