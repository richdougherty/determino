//! The kernel's calls as the JVM's native code makes them: operands off the stack, and an answer that is below zero
//! if it went wrong, minus Linux's number for the error.

use crate::guest::{
    stop, Answer, AttributeCall, Bytes, CreateKind, IoTarget, NetCall, PathCall, PortCall, Request, Stop,
};
use crate::jvm::slots::Slots;
use crate::jvm::{Jvm, Kind, Trouble};
use crate::net::ip::Ip;
use crate::net::sockets::{events, Address, Kind as SocketKind};
use crate::os::clock::{Clock, Deadline};
use crate::os::flags;
use crate::os::inotify::happens;
use crate::os::spawn::{Launch, SignalAction};
use crate::os::system::System;
use crate::os::windows::{self, Layout};
use serde::{Deserialize, Serialize};

/// What each needs on the stack, the last on top; and what it leaves, if that isn't just 0 or what is said here. A
/// path is an array of bytes or an address of bytes that end in a nought; a place in memory is an array and an index,
/// or 0 and an address.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Sys {
    /// Path, flags, mode: a number.
    Open,
    /// The same, with the flags that the system has for Java.
    OpenFor,
    /// Path and the mode as RandomAccessFile has it: a number.
    OpenAs,
    /// Number, place in memory, how many, and with `at` from where: how many.
    Read {
        at: bool,
    },
    /// Number: a byte, or -1 at the end; and above it 0.
    ReadOne,
    /// As for a read.
    Write {
        at: bool,
    },
    /// Number, byte.
    WriteOne,
    /// The same, as an urgent one to a socket.
    WriteUrgent,
    /// Number, to where, from what: where it is.
    Seek,
    /// Number: how much can be read.
    Left,
    /// Number, size.
    Resize,
    /// Number, and 1 for only contents, 2 for macOS's way that a drive's own memory doesn't outlast.
    Sync,
    /// Number, from where (a long), how many (a long), 1 to write, 1 for a copy of one's own: its address, a long.
    Map,
    /// All of the JDK's file of modules: its address and how many bytes, two longs.
    MapJdk,
    /// Address and count, two longs.
    Unmap,
    SyncMapped,
    /// Number.
    Close,
    /// What a close answered that isn't over yet: until when it lasts. And that and the time: it is over.
    LingersUntil,
    Lingers,
    /// A path or a number: when changed, size, names, number of the file, mode, and 0.
    Stat {
        path: bool,
    },
    /// The same of a path, but of a link itself.
    StatItself,
    /// Of a path's disk, like `Stat`: how many pages are free, and how many there are.
    Space,
    /// Path of a link: bytes and 0.
    LinkTo,
    /// Where it leads, and the link's path.
    MakeLink,
    /// As Time, but of a link itself.
    TimeItself,
    /// Path: what NextName takes.
    List,
    /// What List gave: a name as bytes, or null after the last.
    NextName,
    /// Path, whose last name may be a star: what is there, as for List, and with a star `.` and `..` too.
    Find,
    /// Path: the names of its streams, as for List.
    Streams,
    /// Two numbers: what streams the first has the second gets.
    CopyStreams,
    /// Path: the same from the drive on, by its letters alone.
    Whole,
    /// Number: another for the same.
    Twin,
    /// What List gave, and an address: there what the next name is, as Windows says it.
    NextFound,
    /// What List gave: nobody wants the rest.
    Forget,
    /// Path; and as `CreateFile` has them: what for, what others may, what if it is there, and the rest.
    Create,
    /// Two paths, and may something be there?
    Move,
    /// Number: its path as bytes, and 0.
    PathOf,
    /// Of a part of a file: from where on, how much, whether others may have it too, and whether to wait.
    LockPart,
    UnlockPart,
    /// A path or a number, and an address: there what it is, as Windows says it.
    Attributes {
        path: bool,
    },
    /// What List gave: how many are left.
    NamesLeft,
    /// Path, mode.
    MakeDirectory,
    /// Path.
    Remove {
        directory: bool,
    },
    /// Two paths.
    Rename,
    Link,
    /// Two paths: the second is a copy of the first, all at once.
    Clone,
    /// A name as bytes: the same with letters and their accents as one.
    Joined,
    /// Path, mode.
    Mode,
    /// Path, Windows's attributes.
    SetAttributes,
    /// Those of a path.
    AttributesOf,
    /// The same of a link, not of what it leads to.
    AttributesItself,
    /// Where an open link leads, in the form of Windows's, into memory.
    LinkData,
    /// Where it is, where it leads, and whether to a directory.
    MakeLinkFor,
    /// Path, nanoseconds.
    Time,
    /// Number, nanoseconds.
    TimeOf,
    /// Number, the mode's bits.
    ModeOf,
    /// Number, name, address, how many bytes there: how many it has.
    Attribute,
    /// The same: sets it to these.
    SetAttribute,
    /// Number, name.
    RemoveAttribute,
    /// Number, address, how many bytes there: how many the names have.
    AttributeNames,
    /// Path, what for.
    May,
    /// Path: bytes and 0.
    Real {
        must: bool,
    },
    /// Array, from where in it, how many: random bytes.
    Random,
    /// The number of this process.
    Me,
    /// The number of a process: when it began, or -1.
    Since,
    /// The same: how long its threads have run, or -1.
    Ran,
    /// The same: what it was started with, as bytes.
    CommandLine,
    /// The program, the words after it, the environment and the directory as bytes or null; three numbers of open files.
    Launch,
    /// The number of a child, whether nothing is to be left of it: how it ended.
    WaitFor,
    /// The number of a process, and until when.
    Awaits,
    /// The number of a process, a signal.
    Signals,
    /// A signal, what to do with it: 0 the kernel's way, 1 nothing, 2 to tell Java's code. The answer is what it was.
    Heeds,
    /// The number of a process: that of the one which started it, or 0.
    Parent,
    /// The highest number of a process.
    Processes,
    /// The machine's name as bytes.
    Host,
    /// Status.
    End,
    // What isn't a file. An address is a number and a port, and a time is as `Until` leaves it.
    /// A number; or of a pipe the one to write, and above it the one to read.
    Make(What),
    /// From, to.
    Same,
    /// The number leads to the process's dead socket from now on.
    Kill,
    /// Number, address in four numbers, port.
    Bind,
    Connect,
    /// Number, path.
    BindPath,
    ConnectPath,
    /// Number.
    Disconnect,
    /// Number, how many may wait.
    Listen,
    /// Number: port, address in four numbers, and above them the new number.
    Accept,
    /// Number, which way: 0 receiving, 1 sending, 2 both.
    Shutdown,
    /// Number: port, address in four numbers, and 0.
    Name {
        other: bool,
    },
    /// Number: bytes, and 0.
    PathName {
        other: bool,
    },
    /// Number, level, name: what it is, and 0.
    Option,
    /// Number, level, name, value.
    SetOption,
    /// Number, a group's address, that of an interface or 0, and of the only sender that is meant or 0.
    Group(crate::net::groups::Change),
    /// Number, may its calls wait?
    Waits,
    /// Number, what for, until when: what it is ready for.
    Poll,
    /// Number of the watch, what, number, what for.
    Watch,
    /// Number, address for what it finds, how many at the most, until when: how many.
    Watched,
    /// The same two for macOS's kqueue: its number, what number, what for (-1 reading, -2 writing), and what is to be done.
    Change,
    Queued,
    /// Number of an inotify, path, what for: the watch's number.
    WatchPath,
    /// Number of an inotify, the watch's.
    EndWatch,
    /// A thread as a number one higher than its own.
    Signal,
    /// Number, address, how many, address of who is to get it, or 0.
    Send,
    /// Number, address, how many: from whom, as what the system has of it in memory from the 16th byte on, from the 8th, and
    /// from the first, and above them how many.
    Receive,
    /// Number, address of a list of places, how many places.
    ReadParts,
    WriteParts,
    /// A name as bytes: an array of addresses.
    LookUp,
    /// An address: a name as bytes, and 0.
    NameOf,
    /// Of completion ports. A port, a number, a key.
    JoinPort,
    /// A port, a key.
    Post,
    /// A port: the address of what was begun, its key, how many bytes, and the error's number or 0.
    TakeDone,
    /// A number: what was begun with it ends without having been done.
    Cancel,
    /// A number, the address that this will be known by, and two more: 1 if it is done already.
    Begin(Begins),
}

/// Something that a completion port tells of, and what it needs.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Begins {
    /// A list of places in memory, and how many they are.
    Receive,
    Send,
    /// Address, in four numbers, and port.
    Connect,
    /// The number of the socket that is for it; and anything.
    Accept,
    /// Of a file: from where on, how much, and whether others may have it too.
    Lock,
    /// Of a directory's changes: where to, room for how much, and whether of the tree.
    Changes,
    /// It is done: how many bytes, and anything.
    Done,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum What {
    Stream,
    Datagram,
    /// The same of IPv6.
    StreamOfSix,
    DatagramOfSix,
    Path,
    Dead,
    Pipe,
    Watch,
    Queue,
    Counter,
    Port,
    Changes,
}

impl What {
    fn made(self) -> CreateKind {
        match self {
            What::Stream => CreateKind::Socket(SocketKind::Stream),
            What::Datagram => CreateKind::Socket(SocketKind::Datagram),
            What::StreamOfSix => CreateKind::SocketOfIpv6(SocketKind::Stream),
            What::DatagramOfSix => CreateKind::SocketOfIpv6(SocketKind::Datagram),
            What::Path => CreateKind::Socket(SocketKind::Path),
            What::Dead => CreateKind::Dead,
            What::Pipe => CreateKind::Pipe { waits: true },
            What::Watch => CreateKind::Watch,
            What::Queue => CreateKind::Queue,
            What::Counter => CreateKind::Counter,
            What::Port => CreateKind::Port,
            What::Changes => CreateKind::Changes,
        }
    }
}

/// How long an entry is that `epoll` leaves in memory, and where in it the number stands: Linux packs it on x86
/// with 64 bits, and with 32 it is no longer.
pub(crate) fn event_layout(system: System, architecture: &str) -> (usize, usize) {
    if matches!(architecture, "amd64" | "i386") && system == System::Linux {
        (12, 4)
    } else {
        (16, 8)
    }
}

/// How long an entry is that a kqueue leaves in memory: the number is its first, and then what it was asked for.
pub(crate) const QUEUED: usize = 32;
const READING: i64 = -1;
const WRITING: i64 = -2;

/// A number of a file that Java has closed. No error of the kernel's.
pub(crate) const CLOSED: i64 = 10_000;

/// Linux's numbers, and the C library's words.
pub(crate) const ERRORS: [(&str, i64, &str); 62] = [
    ("EPERM", 1, "Operation not permitted"),
    ("ENOENT", 2, "No such file or directory"),
    ("EIO", 5, "Input/output error"),
    ("ENOEXEC", 8, "Exec format error"),
    ("EBADF", 9, "Bad file descriptor"),
    ("EACCES", 13, "Permission denied"),
    ("EBUSY", 16, "Device or resource busy"),
    ("EEXIST", 17, "File exists"),
    ("EXDEV", 18, "Invalid cross-device link"),
    ("ENOTDIR", 20, "Not a directory"),
    ("EISDIR", 21, "Is a directory"),
    ("EINVAL", 22, "Invalid argument"),
    ("ENODEV", 19, "No such device"),
    ("ENOMEM", 12, "Cannot allocate memory"),
    ("EMFILE", 24, "Too many open files"),
    ("EFBIG", 27, "File too large"),
    ("ENOSPC", 28, "No space left on device"),
    ("ESPIPE", 29, "Illegal seek"),
    ("EROFS", 30, "Read-only file system"),
    ("ENAMETOOLONG", 36, "File name too long"),
    ("ENODATA", 61, "No data available"),
    ("ENOTEMPTY", 39, "Directory not empty"),
    ("E2BIG", 7, "Argument list too long"),
    ("ERANGE", 34, "Numerical result out of range"),
    // Only macOS's, by its number there.
    ("ENOATTR", 93, "Attribute not found"),
    ("ELOOP", 40, "Too many levels of symbolic links"),
    ("EINTR", 4, "Interrupted system call"),
    ("EAGAIN", 11, "Resource temporarily unavailable"),
    ("EPIPE", 32, "Broken pipe"),
    ("ENOTSOCK", 88, "Socket operation on non-socket"),
    ("EDESTADDRREQ", 89, "Destination address required"),
    ("EMSGSIZE", 90, "Message too long"),
    ("ENOPROTOOPT", 92, "Protocol not available"),
    ("EOPNOTSUPP", 95, "Operation not supported"),
    ("EADDRINUSE", 98, "Address already in use"),
    ("EADDRNOTAVAIL", 99, "Cannot assign requested address"),
    ("EAFNOSUPPORT", 97, "Address family not supported by protocol"),
    ("ENETUNREACH", 101, "Network is unreachable"),
    ("ECONNABORTED", 103, "Software caused connection abort"),
    ("ECONNRESET", 104, "Connection reset by peer"),
    ("EISCONN", 106, "Transport endpoint is already connected"),
    ("ENOTCONN", 107, "Transport endpoint is not connected"),
    ("ETIMEDOUT", 110, "Connection timed out"),
    ("ESHUTDOWN", 108, "Cannot send after transport endpoint shutdown"),
    ("ECONNREFUSED", 111, "Connection refused"),
    ("EHOSTUNREACH", 113, "No route to host"),
    ("EALREADY", 114, "Operation already in progress"),
    ("EINPROGRESS", 115, "Operation now in progress"),
    ("EMLINK", 31, "Too many links"),
    ("ENXIO", 6, "No such device or address"),
    ("EFAULT", 14, "Bad address"),
    ("EDEADLK", 35, "Resource deadlock avoided"),
    // Windows's own.
    ("ESHARED", 10_032, "The process cannot access the file because it is being used by another process"),
    ("EMAPPED", 11_224, "The requested operation cannot be performed on a file with a user-mapped section open"),
    ("ELOCKED", 10_033, LOCKED),
    ("ENOLOCK", 10_158, "The segment is already unlocked"),
    ("ENONAME", 10_123, "The filename, directory name, or volume label syntax is incorrect"),
    ("ENOSHARE", 10_053, "The network path was not found"),
    ("ENOPRIVILEGE", 11_314, "A required privilege is not held by the client"),
    ("ENOLINK", 14_390, "The file or directory is not a reparse point"),
    ("ENODIRECTORY", 10_267, "The directory name is invalid"),
    ("", CLOSED, "Stream Closed"),
];

pub(crate) const LOCKED: &str =
    "The process cannot access the file because another process has locked a portion of the file";

/// Of an error by its name.
pub(crate) fn number_of(error: &str) -> i64 {
    ERRORS.iter().find(|e| e.0 == error).map_or(0, |e| e.1)
}

/// What a call leaves for the guest to do.
pub(crate) enum Left {
    Nothing,
    /// Bytes to be stored one by one from there on.
    Store(u64, Vec<u8>),
    /// The same in several places.
    Scatter(Vec<(u64, Vec<u8>)>),
    /// An array was made, to be filled.
    Fill(i64, Vec<u8>),
}

impl Sys {
    fn operands(self) -> usize {
        match self {
            Sys::Read { at } | Sys::Write { at } => 4 + at as usize,
            Sys::Open | Sys::OpenFor | Sys::Seek | Sys::Random => 3,
            Sys::OpenAs
            | Sys::WriteOne
            | Sys::WriteUrgent
            | Sys::Resize
            | Sys::TimeOf
            | Sys::ModeOf
            | Sys::Sync
            | Sys::MakeDirectory => 2,
            Sys::Attribute | Sys::SetAttribute => 4,
            Sys::AttributeNames => 3,
            Sys::RemoveAttribute | Sys::CopyStreams => 2,
            Sys::Create => 5,
            Sys::Move => 3,
            Sys::Attributes { .. } | Sys::NextFound => 2,
            Sys::PathOf | Sys::Forget | Sys::Find | Sys::Streams | Sys::Whole | Sys::Twin | Sys::AttributesOf => 1,
            Sys::AttributesItself => 1,
            Sys::LinkData => 2,
            Sys::MakeLinkFor => 3,
            Sys::Rename | Sys::Link | Sys::Clone | Sys::Mode | Sys::SetAttributes | Sys::Time | Sys::May => 2,
            Sys::MakeLink | Sys::TimeItself => 2,
            Sys::StatItself | Sys::LinkTo | Sys::Space => 1,
            Sys::ReadOne | Sys::Left | Sys::Close | Sys::Stat { .. } | Sys::List | Sys::NextName => 1,
            Sys::NamesLeft | Sys::Remove { .. } | Sys::Real { .. } | Sys::End => 1,
            Sys::Lingers => 2,
            Sys::LingersUntil | Sys::Since | Sys::Ran | Sys::CommandLine | Sys::Parent => 1,
            Sys::Launch => 7,
            Sys::Awaits => 3,
            Sys::WaitFor | Sys::Signals | Sys::Heeds => 2,
            Sys::Me | Sys::Processes | Sys::Host | Sys::Make(_) => 0,
            Sys::Disconnect | Sys::Accept | Sys::Name { .. } | Sys::PathName { .. } | Sys::Signal => 1,
            Sys::Kill | Sys::Joined => 1,
            Sys::LookUp => 2,
            Sys::NameOf => 4,
            Sys::Same | Sys::BindPath | Sys::ConnectPath | Sys::Listen | Sys::Shutdown | Sys::Waits => 2,
            Sys::Option | Sys::Receive | Sys::ReadParts | Sys::WriteParts => 3,
            Sys::Bind | Sys::Connect => 6,
            Sys::SetOption | Sys::Group(_) | Sys::Poll | Sys::Watch | Sys::Change | Sys::Send => 4,
            Sys::Watched | Sys::Queued => 5,
            Sys::Unmap | Sys::SyncMapped => 4,
            Sys::Map => 7,
            Sys::MapJdk => 0,
            Sys::JoinPort | Sys::WatchPath => 3,
            Sys::Post | Sys::EndWatch => 2,
            Sys::TakeDone | Sys::Cancel => 1,
            Sys::LockPart => 5,
            Sys::UnlockPart => 3,
            Sys::Begin(Begins::Connect) => 7,
            Sys::Begin(what) => 4 + matches!(what, Begins::Lock | Begins::Changes) as usize,
        }
    }

    /// Is the first operand the number of a file?
    fn of_number(self) -> bool {
        use Sys::*;
        matches!(
            self,
            Read { .. }
                | ReadOne
                | Write { .. }
                | WriteOne
                | WriteUrgent
                | Seek
                | Left
                | Resize
                | TimeOf
                | ModeOf
                | CopyStreams
                | Attribute
                | SetAttribute
                | RemoveAttribute
                | AttributeNames
                | Sync
                | Close
                | PathOf
                | LinkData
                | LockPart
                | UnlockPart
                | Twin
                | Attributes { path: false }
        ) || matches!(self, Bind | Connect | BindPath | ConnectPath | Disconnect | Listen | Accept | Shutdown)
            || matches!(self, JoinPort | Post | TakeDone | Cancel | Begin(_))
            || matches!(
                self,
                Name { .. } | PathName { .. } | Option | SetOption | Group(_) | Waits | Poll | Send | Receive
            )
            || matches!(
                self,
                WatchPath
                    | EndWatch
                    | Watch
                    | Watched
                    | Change
                    | Queued
                    | ReadParts
                    | WriteParts
                    | Same
                    | Kill
                    | Stat { path: false }
            )
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let o = &slots[slots.len() - self.operands()..];
        if self.of_number() && o[0] < 0 {
            return Ok(Request::Own);
        }
        let path = |i: usize| -> Result<Bytes, Trouble> {
            Ok(match jvm.object(o[i])?.kind {
                Kind::Array(count) => Bytes::At { from: jvm.bytes_of(o[i]), count },
                Kind::Bytes(_) if jvm.system.is_windows() => Bytes::Wide { from: o[i] as u64 },
                Kind::Bytes(_) => Bytes::Text { from: o[i] as u64 },
                _ => stop("a path that isn't bytes")?,
            })
        };
        let at = |yes: bool| yes.then(|| o[4] as u64);
        let of = |call| -> Result<Request, Trouble> { Ok(Request::Path { path: path(0)?, call }) };
        let fd = o.first().map_or(0, |n| *n as u32);
        let net = |call| Ok(Request::Net { fd, call });
        let address = |i: usize| {
            let ip = Ip::of_numbers(&o[i..i + 4]).expect("four numbers");
            Address { ip, port: o[i + 4] as u16 }
        };
        let option = || {
            let (level, name) = jvm.system.option(o[1], o[2]);
            (level as u32) << 16 | name as u32
        };
        let until = |i: usize| (o[i] != 0).then_some(Deadline { clock: Clock::Monotonic, at: o[i + 1] });
        // What `java.io` opens on Windows nobody can take away meanwhile.
        let alone = if jvm.system.is_windows() { flags::NO_DELETING | flags::NO_DIRECTORY } else { 0 };
        Ok(match self {
            Sys::Open => Request::Open { path: path(0)?, flags: o[1] as u32 | alone, mode: o[2] as u32 },
            Sys::Create => {
                let flags = windows::flags_of(o[1] as u32, o[2] as u32, o[3] as u32, o[4] as u32);
                // An attribute that only new files get.
                let mode = if o[4] & 1 != 0 { 0o444 } else { 0o666 };
                Request::Open { path: path(0)?, flags, mode }
            }
            Sys::Move => return of(PathCall::Move { to: path(1)?, replaces: o[2] != 0 }),
            Sys::PathOf => Request::PathOf { fd },
            Sys::Twin => Request::Twin { fd },
            Sys::LockPart => {
                let (shared, waits) = (o[3] != 0, o[4] != 0);
                Request::LockPart { fd, from: o[1] as u64, count: o[2] as u64, shared, waits }
            }
            Sys::UnlockPart => Request::UnlockPart { fd, from: o[1] as u64, count: o[2] as u64 },
            Sys::Find => Request::Find(path(0)?),
            Sys::Streams => Request::Streams(path(0)?),
            Sys::CopyStreams => Request::CopyStreams { fd, to: o[1] as u32 },
            Sys::Whole => Request::Peek(path(0)?),
            Sys::Attributes { path: false } => Request::Stat(IoTarget::Number(fd)),
            Sys::Attributes { path: true } | Sys::AttributesItself => Request::Stat(IoTarget::Itself(path(0)?)),
            Sys::LinkData => Request::LinkOf { fd },
            Sys::MakeLinkFor => return of(PathCall::MakeLink { to: path(1)?, directory: o[2] != 0 }),
            Sys::OpenFor => {
                let flags = jvm.system.flags(o[1] as u32 as i64) as u32;
                Request::Open { path: path(0)?, flags, mode: o[2] as u32 }
            }
            Sys::OpenAs => {
                let kept = [(4, flags::ALL_SAFE), (8, flags::CONTENTS_SAFE)];
                let kept = kept.iter().find(|k| o[1] & k.0 != 0).map_or(0, |k| k.1);
                let flags = if o[1] & 2 != 0 { flags::READ_AND_WRITE | flags::MAKE | kept } else { 0 };
                Request::Open { path: path(0)?, flags: flags | alone, mode: 0o666 }
            }
            Sys::Read { at: a } => {
                jvm.bytes_at(o[1], o[2], o[3])?;
                Request::Read { fd, max: o[3] as u32, at: at(a) }
            }
            Sys::ReadOne => Request::Read { fd, max: 1, at: None },
            Sys::Write { at: a } => {
                let bytes = Bytes::At { from: jvm.bytes_at(o[1], o[2], o[3])?, count: o[3] as u32 };
                Request::Write { fd, bytes, at: at(a) }
            }
            Sys::WriteUrgent => Request::Write { fd, bytes: Bytes::Urgent(o[1] as u8), at: None },
            Sys::WriteOne => Request::Write { fd, bytes: Bytes::Own(vec![o[1] as u8]), at: None },
            Sys::Seek => Request::Seek { fd, to: o[1], from: o[2] as u32 },
            Sys::Left => Request::Left { fd },
            Sys::Resize => Request::Resize { fd, size: o[1] as u64 },
            Sys::TimeOf => Request::Changed { fd, at: o[1] },
            Sys::ModeOf => Request::Mode { fd, mode: o[1] as u32 },
            Sys::Attribute => Request::Attribute { fd, call: AttributeCall::Get { name: path(1)?, most: o[3] as u32 } },
            Sys::SetAttribute => {
                let value = Bytes::At { from: o[2] as u64, count: o[3] as u32 };
                Request::Attribute { fd, call: AttributeCall::Set { name: path(1)?, value } }
            }
            Sys::RemoveAttribute => Request::Attribute { fd, call: AttributeCall::Remove { name: path(1)? } },
            Sys::AttributeNames => Request::Attribute { fd, call: AttributeCall::Names { most: o[2] as u32 } },
            Sys::Sync => Request::Sync { fd, contents_only: o[1] == 1, full: o[1] == 2 },
            Sys::Close => Request::Close { fd },
            Sys::Map => {
                let (from, count) = (o[1] as u64, o[3] as u64);
                Request::Map { of: IoTarget::Number(fd), from, count, writes: o[5] != 0, private: o[6] != 0 }
            }
            Sys::MapJdk => {
                let of = IoTarget::Path(Bytes::Own(b"/jdk/lib/modules".to_vec()));
                Request::Map { of, from: 0, count: u64::MAX, writes: false, private: false }
            }
            Sys::Unmap => Request::Unmap { at: o[0] as u64, count: o[2] as u64 },
            Sys::SyncMapped => Request::SyncMapped { at: o[0] as u64, count: o[2] as u64 },
            Sys::Stat { path: false } => Request::Stat(IoTarget::Number(fd)),
            Sys::Stat { path: true } | Sys::AttributesOf => Request::Stat(IoTarget::Path(path(0)?)),
            Sys::StatItself => Request::Stat(IoTarget::Itself(path(0)?)),
            Sys::LinkTo => return of(PathCall::LinkTo),
            Sys::MakeLink => {
                Request::Path { path: path(1)?, call: PathCall::MakeLink { to: path(0)?, directory: false } }
            }
            Sys::List => Request::List(path(0)?),
            Sys::NextName | Sys::NamesLeft | Sys::NextFound | Sys::Forget => Request::Own,
            Sys::MakeDirectory => return of(PathCall::MakeDirectory(o[1] as u32)),
            Sys::Remove { directory } => return of(PathCall::Remove { directory }),
            Sys::Rename => return of(PathCall::Rename(path(1)?)),
            Sys::Link => return of(PathCall::Link(path(1)?)),
            Sys::Clone => return of(PathCall::Clone(path(1)?)),
            Sys::Joined => Request::Peek(path(0)?),
            Sys::Mode => return of(PathCall::Mode(o[1] as u32)),
            Sys::SetAttributes => return of(PathCall::Attributes(o[1] as u32)),
            Sys::Time => return of(PathCall::Time { at: o[1], itself: false }),
            Sys::TimeItself => return of(PathCall::Time { at: o[1], itself: true }),
            Sys::Space => return of(PathCall::Space),
            Sys::May => return of(PathCall::May(o[1] as u32)),
            Sys::Real { must } => return of(PathCall::Real { must }),
            Sys::Random => {
                jvm.bytes_at(o[0], o[1], o[2])?;
                Request::Random(o[2] as u32)
            }
            Sys::Me => Request::Me,
            Sys::Since => Request::Since(o[0]),
            Sys::LingersUntil => Request::LingersUntil(o[0]),
            Sys::Lingers => Request::Lingers { socket: o[0], until: Deadline { clock: Clock::Monotonic, at: o[1] } },
            Sys::Ran => Request::Ran(o[0]),
            Sys::CommandLine => Request::CommandLine(o[0]),
            Sys::Processes => Request::Processes,
            Sys::Launch => {
                let maybe = |i: usize| if o[i] == 0 { Ok(None) } else { path(i).map(Some) };
                let (program, words) = (path(0)?, path(1)?);
                let (environment, directory) = (maybe(2)?, maybe(3)?);
                let numbers = [o[4] as u32, o[5] as u32, o[6] as u32];
                Request::Launch(Launch { program, words, environment, directory, numbers })
            }
            Sys::WaitFor => Request::WaitFor { process: o[0], reaps: o[1] != 0 },
            Sys::Awaits => Request::Awaits { process: o[0], until: until(1) },
            Sys::Signals => Request::Signals { process: o[0], signal: o[1] as i32 },
            Sys::Heeds => {
                let how = [None, Some(SignalAction::Ignores), Some(SignalAction::Tells)];
                Request::Heeds { signal: o[0] as i32, how: how[(o[1] as usize).min(2)] }
            }
            Sys::Parent => Request::Parent(o[0]),
            Sys::Host => Request::Host,
            Sys::End => Request::End(o[0] as i32),
            Sys::Make(what) => Request::Make(what.made()),
            Sys::Same => Request::Same { from: fd, to: o[1] as u32 },
            Sys::Kill => Request::Same { from: jvm.dead, to: fd },
            Sys::Bind => return net(NetCall::Bind(address(1))),
            Sys::Connect => return net(NetCall::Connect(Some(address(1)))),
            Sys::BindPath => return net(NetCall::BindPath(path(1)?)),
            Sys::ConnectPath => return net(NetCall::ConnectPath(path(1)?)),
            Sys::Disconnect => return net(NetCall::Connect(None)),
            // Below nought it is as if it were very many.
            Sys::Listen => return net(NetCall::Listen(o[1] as u32)),
            Sys::Accept => return net(NetCall::Accept),
            Sys::Shutdown => return net(NetCall::Shutdown { receiving: o[1] != 1, sending: o[1] != 0 }),
            Sys::Name { other } => return net(NetCall::Name { other }),
            Sys::PathName { other } => return net(NetCall::Path { other }),
            Sys::Option => return net(NetCall::Option(option())),
            Sys::SetOption => return net(NetCall::SetOption(option(), o[3] as i32)),
            Sys::Group(what) => {
                let [group, by, sender] = [o[1], o[2], o[3]].map(|a| a as u32);
                return net(NetCall::Group { what, group, by, sender });
            }
            Sys::Waits => return net(NetCall::Waits(o[1] != 0)),
            Sys::Poll => Request::Poll { fd, events: o[1] as u32, until: until(2) },
            Sys::Watch if o[3] as u32 & events::EDGE != 0 => stop("an edge-triggered epoll")?,
            Sys::Watch => Request::Watch { fd, what: o[1] as u32, of: o[2] as u32, events: o[3] as u32 },
            Sys::Watched => {
                jvm.bytes_at(0, o[1], o[2] * event_layout(jvm.system, &jvm.architecture).0 as i64)?;
                Request::Watched { fd, most: o[2] as u32, until: until(3) }
            }
            // Simple: no more than what the JDK asks for.
            Sys::WatchPath if o[2] as u32 & !(happens::ALL | happens::ONLY_DIRECTORY) != 0 => {
                stop("such a watch of files")?
            }
            Sys::WatchPath => Request::WatchPath { fd, path: path(1)?, what: o[2] as u32 },
            Sys::EndWatch => Request::EndWatch { fd, watch: o[1] as i32 },
            Sys::Change => Request::Change { fd, of: o[1] as u32, writes: o[2] == WRITING, what: o[3] as u32 },
            Sys::Queued => {
                jvm.bytes_at(0, o[1], o[2] * QUEUED as i64)?;
                Request::Queued { fd, most: o[2] as u32, until: until(3) }
            }
            Sys::Signal => Request::Signal(o[0] as u32 - 1),
            Sys::Send => {
                let bytes = Bytes::At { from: jvm.bytes_at(0, o[1], o[2])?, count: o[2] as u32 };
                // An address of IPv4 is shorter, but there is always room for one of IPv6.
                let count = if jvm.ipv6 { 28 } else { 16 };
                let to = (o[3] != 0).then_some(Bytes::At { from: o[3] as u64, count });
                return net(NetCall::Send { to, bytes });
            }
            Sys::Receive => {
                jvm.bytes_at(0, o[1], o[2])?;
                return net(NetCall::Receive { max: o[2] as u32 });
            }
            Sys::WriteParts => {
                jvm.bytes_at(0, o[1], 2 * jvm.width.address() * o[2])?;
                Request::Write { fd, bytes: Bytes::Parts { from: o[1] as u64, count: o[2] as u32 }, at: None }
            }
            Sys::ReadParts => {
                jvm.bytes_at(0, o[1], 2 * jvm.width.address() * o[2])?;
                Request::Scatter { fd, from: o[1] as u64, count: o[2] as u32 }
            }
            Sys::LookUp => Request::LookUp(path(0)?),
            Sys::NameOf => Request::NameOf(Ip::of_numbers(&o[..4]).expect("four numbers")),
            Sys::JoinPort => Request::Port { fd, call: PortCall::Join { of: o[1] as u32, key: o[2] as u32 } },
            Sys::Post => Request::Port { fd, call: PortCall::Post { key: o[1] as u32 } },
            Sys::TakeDone => Request::Port { fd, call: PortCall::Take },
            Sys::Cancel => Request::Port { fd, call: PortCall::Cancel },
            Sys::Begin(what) => {
                let (overlapped, from, count) = (o[1] as u64, o[2] as u64, o[3] as u32);
                if let Begins::Receive | Begins::Send = what {
                    jvm.bytes_at(0, o[2], 16 * o[3])?;
                }
                let call = match what {
                    Begins::Receive => PortCall::Receive { overlapped, from, count },
                    Begins::Send => PortCall::Send { overlapped, from, count },
                    Begins::Connect => PortCall::Connect { overlapped, to: address(2) },
                    Begins::Lock => {
                        PortCall::Lock { overlapped, from: o[2] as u64, count: o[3] as u64, shared: o[4] != 0 }
                    }
                    Begins::Changes => {
                        jvm.bytes_at(0, o[2], o[3])?;
                        PortCall::Changes { overlapped, to: from, room: count, tree: o[4] != 0 }
                    }
                    Begins::Accept => PortCall::Accept { overlapped, by: o[2] as u32 },
                    Begins::Done => PortCall::Done { overlapped, bytes: o[2] as u32 },
                };
                Request::Port { fd, call }
            }
        })
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, answer: Answer) -> Result<Left, Stop> {
        let o = slots.split_off(slots.len() - self.operands());
        if self.of_number() && o[0] < 0 {
            slots.push(-CLOSED);
            return Ok(Left::Nothing);
        }
        let fill = |jvm: &mut Jvm, bytes: Vec<u8>| {
            let at = jvm.make_array(jvm.array_of_bytes(), bytes.len() as u32);
            (at, Left::Fill(jvm.bytes_of(at) as i64, bytes))
        };
        match (self, answer) {
            (_, Answer::Error(e)) => {
                let Some(known) = ERRORS.iter().find(|k| k.0 == e) else { return stop(format!("the error {e}")) };
                slots.push(-known.1);
            }
            (Sys::Read { .. }, Answer::Bytes(b)) => {
                slots.push(b.len() as i64);
                if !b.is_empty() {
                    let from = jvm.bytes_at(o[1], o[2], b.len() as i64);
                    return Ok(Left::Store(from.map_err(|_| Stop("a place that was there before".into()))?, b));
                }
            }
            (Sys::Attribute | Sys::AttributeNames, Answer::Bytes(b)) => {
                slots.push(b.len() as i64);
                return Ok(Left::Store(o[if self == Sys::Attribute { 2 } else { 1 }] as u64, b));
            }
            (Sys::Random, Answer::Bytes(b)) => return Ok(Left::Store(jvm.bytes_of(o[0]) + o[1] as u64, b)),
            (Sys::ReadParts, Answer::Parts(p)) => {
                slots.push(p.iter().map(|p| p.1.len() as i64).sum());
                return Ok(Left::Scatter(p));
            }
            (Sys::Make(What::Dead), Answer::Word(w)) => {
                jvm.dead = w as u32;
                slots.push(w);
            }
            (Sys::Make(_) | Sys::Accept | Sys::Name { .. }, Answer::Words(w)) => {
                slots.extend(w.into_iter().rev());
                if let Sys::Name { .. } = self {
                    slots.push(0);
                }
            }
            (Sys::Map, Answer::Words(w)) => slots.push(w[0]),
            (Sys::TakeDone, Answer::Words(w)) => slots.extend(w),
            (Sys::MapJdk, Answer::Words(w)) => slots.extend([w[0], 0, w[1], 0]),
            (Sys::Option, Answer::Word(w)) => slots.extend([w, 0]),
            (Sys::Watched, Answer::Words(w)) => {
                slots.push(w.len() as i64 / 2);
                let (size, number) = event_layout(jvm.system, &jvm.architecture);
                let mut all = vec![0; w.len() / 2 * size];
                for (entry, w) in all.chunks_exact_mut(size).zip(w.chunks_exact(2)) {
                    entry[..4].copy_from_slice(&(w[1] as u32).to_le_bytes());
                    entry[number..number + 4].copy_from_slice(&(w[0] as u32).to_le_bytes());
                }
                if !all.is_empty() {
                    return Ok(Left::Store(o[1] as u64, all));
                }
            }
            (Sys::Queued, Answer::Words(w)) => {
                slots.push(w.len() as i64 / 2);
                let mut all = vec![0; w.len() / 2 * QUEUED];
                for (entry, w) in all.chunks_exact_mut(QUEUED).zip(w.chunks_exact(2)) {
                    entry[..8].copy_from_slice(&w[0].to_le_bytes());
                    entry[8..10].copy_from_slice(&(if w[1] != 0 { WRITING } else { READING } as i16).to_le_bytes());
                }
                if !all.is_empty() {
                    return Ok(Left::Store(o[1] as u64, all));
                }
            }
            (Sys::Receive, Answer::From(a, six, b)) => {
                // The family; on macOS with how long all this is before it, each in a byte.
                let port = (a.port.swap_bytes() as i64) << 16;
                let family = |family: i64, long: i64| if jvm.system.is_mac() { long | family << 8 } else { family };
                let parts = match six {
                    false => {
                        let ip = a.ip.four().unwrap_or(0).swap_bytes() as i64;
                        [0, 0, family(2, 16) | port | ip << 32]
                    }
                    true => {
                        let bytes = a.ip.bytes();
                        let [x, y] = [0, 8].map(|i| i64::from_le_bytes(bytes[i..i + 8].try_into().expect("eight")));
                        [y, x, family(jvm.system.family_of_ipv6() as i64, 28) | port]
                    }
                };
                slots.extend(parts);
                slots.push(b.len() as i64);
                if !b.is_empty() {
                    return Ok(Left::Store(o[1] as u64, b));
                }
            }
            (Sys::LookUp, Answer::Addresses(all)) => {
                let is_wanted = |ip: &&Ip| o[1] & if ip.is_four() { 1 } else { 2 } != 0;
                let mut wanted: Vec<_> = all.iter().filter(is_wanted).collect();
                // Else in the system's order.
                match o[1] & 12 {
                    4 => wanted.sort_by_key(|ip| !ip.is_four()),
                    8 => wanted.sort_by_key(|ip| ip.is_four()),
                    _ => {}
                }
                let numbers = wanted.iter().flat_map(|ip| ip.numbers());
                let told: Vec<_> = std::iter::once(!all.is_empty() as i64).chain(numbers).collect();
                let ints = jvm.class_names["[I"];
                let at = jvm.make_array(ints, told.len() as u32);
                slots.push(at);
                let bytes = told.iter().flat_map(|w| (*w as i32).to_le_bytes()).collect();
                return Ok(Left::Fill(at + jvm.first(crate::jvm::Element::Int) as i64, bytes));
            }
            // As much as an int can say.
            (Sys::Left, Answer::Word(w)) => slots.push(w.min(i32::MAX as i64)),
            (Sys::ReadOne, Answer::Bytes(b)) => slots.extend([b.first().map_or(-1, |b| *b as i64), 0]),
            (Sys::LinkData, Answer::Bytes(b)) => {
                slots.push(0);
                return Ok(Left::Store(o[1] as u64, windows::link_data(&String::from_utf8_lossy(&b))));
            }
            (Sys::AttributesOf | Sys::AttributesItself, Answer::Words(w)) => {
                slots.push(windows::attributes(w[0]) as i64)
            }
            (Sys::Stat { .. } | Sys::StatItself | Sys::Space, Answer::Words(mut w)) => {
                if jvm.is_in_the_real_world() && self != Sys::Space {
                    // The JDK's own files have no device and nobody that they belong to.
                    w.resize(8, 0);
                }
                slots.extend(w.into_iter().rev());
                slots.push(0);
            }
            (Sys::List | Sys::Find | Sys::Streams, Answer::Names(names, stats)) => {
                // Never that of an old one: whoever closes that one again would take this one's names.
                jvm.listed += 1;
                let n = jvm.listed;
                jvm.listings.insert(n, {
                    let stats = stats.into_iter().chain(std::iter::repeat(Vec::new()));
                    let mut all: Vec<_> = names.into_iter().zip(stats).collect();
                    all.reverse();
                    all
                });
                slots.push(n);
            }
            (Sys::NextFound, _) => {
                let next = jvm.listings.get(&o[0]).and_then(|l| l.last());
                slots.push(0);
                if let Some((_, stat)) = next {
                    return Ok(Left::Store(o[1] as u64, windows::laid_out(stat, Layout::Found)));
                }
            }
            (Sys::Forget, _) => {
                jvm.listings.remove(&o[0]);
                slots.push(0);
            }
            (Sys::Attributes { path }, Answer::Words(w)) => {
                slots.push(0);
                let layout = if path { Layout::ByPath } else { Layout::ByHandle };
                return Ok(Left::Store(o[1] as u64, windows::laid_out(&w, layout)));
            }
            (Sys::NamesLeft, _) => slots.push(jvm.listings.get(&o[0]).map_or(0, |l| l.len() as i64)),
            (Sys::NextName, _) => match jvm.listings.get_mut(&o[0]).and_then(|l| l.pop()) {
                None => {
                    jvm.listings.remove(&o[0]);
                    slots.push(0);
                }
                Some((name, _)) => {
                    let (at, left) = fill(jvm, name.into_bytes());
                    slots.push(at);
                    return Ok(left);
                }
            },
            (Sys::Real { .. } | Sys::LinkTo | Sys::PathName { .. } | Sys::NameOf | Sys::PathOf, Answer::Bytes(b)) => {
                let (at, left) = fill(jvm, b);
                slots.extend([at, 0]);
                return Ok(left);
            }
            (Sys::Joined, Answer::Bytes(b)) => {
                let joined = String::from_utf8(b).map(|t| crate::disk::letters::joined(&t).into_bytes());
                let (at, left) = fill(jvm, joined.unwrap_or_else(|e| e.into_bytes()));
                slots.push(at);
                return Ok(left);
            }
            (Sys::Whole, Answer::Bytes(b)) => match windows::inside(&jvm.whole_path(&String::from_utf8_lossy(&b))) {
                Ok(path) => {
                    let (at, left) = fill(jvm, windows::outside(&crate::disk::plain(&path)).into_bytes());
                    slots.push(at);
                    return Ok(left);
                }
                Err(e) => slots.push(-number_of(e)),
            },
            (Sys::Host | Sys::CommandLine, Answer::Bytes(b)) => {
                let (at, left) = fill(jvm, b);
                slots.push(at);
                return Ok(left);
            }
            (_, Answer::Word(w)) => slots.push(w),
            _ => slots.push(0),
        }
        Ok(Left::Nothing)
    }
}
