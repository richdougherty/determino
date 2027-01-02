//! The line between a machine and what runs on it. A thread of a guest always stands before one [`Request`]. When it
//! has been done the guest is given the [`Answer`] and stands before the next. A guest never sees the machine, and
//! the machine never looks inside a guest.

pub mod calls;
pub mod scripted;
pub mod toy;

use crate::disk::{About, Asked};
use crate::guest::calls::{Address, Change, Kind, Launch, Report, SignalAction};
use crate::memory::arm::Known;
use crate::memory::hotspot::Stays;
use crate::memory::{Instruction, Order, Swap, Swapped};
use determino_base::clock::{Clock, Deadline};
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};

/// Something that isn't modelled, by its name. A run stops there; nothing is guessed.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Stop(pub String);

/// How the text of a [`Stop`] begins that a fault of the program led to, in its memory outside the heap.
pub const NATIVE_MEMORY_ERROR: &str = "native memory error: ";

impl Stop {
    /// Whether the program did something wrong, and nothing is missing here.
    pub fn is_an_error_of_the_program(&self) -> bool {
        self.0.starts_with(NATIVE_MEMORY_ERROR)
    }
}

impl std::fmt::Display for Stop {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        // One of the program's own errors has its name in it.
        if self.is_an_error_of_the_program() {
            return write!(f, "{}", self.0);
        }
        write!(f, "not modelled: {}", self.0)
    }
}

impl std::error::Error for Stop {}

pub fn stop<T>(what: impl Into<String>) -> Result<T, Stop> {
    Err(Stop(what.into()))
}

/// In place of a mode of a terminal: what was typed and not read is thrown away.
pub const TYPED_IS_GONE: u8 = 100;

#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Request {
    /// An instruction of the guest's own, that touches nothing of the machine.
    Own,
    // The processor's, on the process's memory: 1, 2, 4 or 8 bytes at a multiple of that. A number that is loaded has no
    // sign.
    /// The base is the reference the address was made from, or 0: a load comes after the one that gave its address.
    /// `leads`: what it loads is a reference itself.
    Load {
        at: u64,
        size: u8,
        order: Order,
        base: i64,
        leads: bool,
        /// Of its address.
        address: Known,
    },
    /// The thread needs the value of this load, which was left open.
    Loaded(u64),
    Store {
        at: u64,
        size: u8,
        value: i64,
        order: Order,
        address: Known,
        /// Of its value.
        known: Known,
    },
    /// Answers its result.
    Swap(Swap),
    Fence,
    /// The guest frees memory outside its heap that isn't a block of it: at this address.
    BadFree(u64),
    /// The guest is in a native method that a script plays: nothing answers it, the script does.
    Native,
    /// Earlier stores stay before later ones.
    StoreFence(Stays),
    /// The guest itself reads bytes that never change once they are there. Simple: at once.
    Peek(Bytes),
    /// Earlier loads stay before what comes later.
    LoadFence,
    /// Bytes that nobody else has the address of yet: what the allocator hands out, already written.
    Fill {
        at: u64,
        bytes: Vec<u8>,
    },
    /// Stores of the thread's own, all of them in one step and in memory at once.
    Put {
        at: u64,
        bytes: Vec<u8>,
    },
    /// After each volatile store: on x86 HotSpot puts a fence there, on ARM the store itself is enough.
    AfterVolatile,
    /// A class's initialization begins.
    Remember,
    /// It ends: what the thread stored and saw since it began, every thread has seen from here on. Simple: real
    /// threads see it when they come to use the class.
    Publish,
    /// The guest's memory is looked through for what can still be reached. All its threads stand still for it.
    Collect,
    /// Classes get the new versions that the thread has read, all at once. All threads stand still for it.
    NewVersions,
    /// Room for so many bytes in the guest's heap, for which it looks through its memory likewise. Answers 1 if there is.
    Room(u64),
    // The thread library's.
    Lock(u64),
    /// Takes the mutex if it is free. Answers 1 if so. The second: how that is done.
    TryLock(u64, MonitorActor),
    /// Answers the object of the virtual thread that waits for it and is to be told, or 0.
    Unlock(u64, MonitorActor),
    /// Wakes a thread that waited for the mutex that this one has let go. Answers nothing to the guest.
    Wakes,
    /// A thread that begins with this argument. Answers its number.
    Spawn(i64),
    Join(u32),
    /// Waits until this is the last thread but for the JVM's daemons.
    Last,
    Exit,
    /// Lets the mutex go, however often it is held, and waits to be notified: three steps, and this is the first. Answers
    /// as [`Request::Unlock`].
    Wait {
        at: u64,
        /// A virtual thread, that leaves its carrier now.
        leaves: bool,
    },
    /// Once notified, interrupted or out of time. Answers 1 if it was notified; if not it leaves the others that wait.
    Woken {
        at: u64,
        /// An interrupt ends it. The JVM's own waits go on.
        heeds: bool,
        until: Option<Deadline>,
    },
    /// Once the mutex is free: takes it back as it was.
    Again(u64),
    /// The same if it is free. Answers 1 if so. If not, and the JVM has queues for its monitors, the thread is in the queue
    /// after it. Without a wait before, it takes the mutex once.
    TryAgain {
        at: u64,
        leaves: bool,
    },
    /// Waits until this word isn't 0, and puts a 0 there. Answers what it was.
    TakeList(u64),
    /// Waits until a mutex is free that virtual threads without carriers wait for. Answers all of those, as in
    /// [`Request::Notify`], who have waited longest first; they no longer wait.
    TakeFreed,
    /// Wakes the thread that has waited longest, or all. Answers their numbers; for a virtual thread without a carrier,
    /// the place of its object as a negative number.
    Notify {
        at: u64,
        all: bool,
    },
    /// Takes the thread's permit; waits for one, or until then.
    Park(Option<Deadline>),
    Unpark(u32),
    /// Ends the thread's wait or its park, now or the next one.
    Interrupt(u32),
    ClearInterrupt,
    /// The thread stands still for a moment and tells what it is in. The guest knows what it asks about, and what the
    /// numbers mean that it is answered. HotSpot does it with a handshake.
    Look {
        thread: u32,
        about: i64,
    },
    /// The thread stands still for a moment, and it is looked whether it touches memory of this session, which is
    /// being closed. If so, and there is an error to throw, that is what it does next. Answers 1 if so.
    LookInside {
        thread: u32,
        session: i64,
        error: i64,
    },
    /// An object's identity hash is asked for, which has no place in an object whose monitor is kept for a thread: it isn't any
    /// more. HotSpot's with `-XX:+UseBiasedLocking`.
    Unbias(u64),
    /// The thread is to throw this as soon as it is in Java code. A wait, a park or a sleep of it ends. Answers 1 if it lives.
    ThrowInto {
        thread: u32,
        error: i64,
    },
    /// The thread does nothing from now on, or may go on. HotSpot's goes on in a native method, and stops behind it.
    Suspend {
        thread: u32,
        on: bool,
    },
    /// All threads stand still for a moment, or none if no trace is asked for, and it is told what they do and wait for:
    /// see `os/thread_info.rs`.
    Report(Report),
    /// Has the thread this lock?
    Holds(u64),
    // The kernel's.
    /// Answers what the clock shows, in nanoseconds. It orders nothing: earlier stores may still wait.
    Clock(Clock),
    /// An interrupt ends it too.
    Sleep(Deadline),
    /// The flags as Linux has them.
    Open {
        path: Bytes,
        flags: u32,
        mode: u32,
    },
    /// From the open file's position, which moves; or from a place, and it doesn't.
    Read {
        fd: u32,
        max: u32,
        at: Option<u64>,
    },
    Write {
        fd: u32,
        bytes: Bytes,
        at: Option<u64>,
    },
    /// Moves the position: to there from the beginning (0), from where it is (1) or from the end (2). Answers it.
    Seek {
        fd: u32,
        to: i64,
        from: u32,
    },
    /// How many files and sockets the process has open.
    OpenNumbers,
    /// How many it may have.
    MostOpen,
    /// How long a thread has run, in nanoseconds, or how many bytes it has made: by its Java number, 0 for the one that
    /// asks, -1 for all together. -1 if there is none.
    Spent {
        of: i64,
        bytes: bool,
    },
    /// How much there is to be read now.
    Left {
        fd: u32,
        /// By the bare call, which some devices refuse. Otherwise as a C library with other ways to find out.
        by_ioctl: bool,
    },
    Resize {
        fd: u32,
        size: u64,
    },
    /// A part of a file: `count` bytes from there on. Answers 1.
    LockPart {
        fd: u32,
        from: u64,
        count: u64,
        shared: bool,
        waits: bool,
    },
    UnlockPart {
        fd: u32,
        from: u64,
        count: u64,
    },
    /// What is there, as Windows looks for it: all in a directory for a star, or the last name as it is kept.
    Find(Bytes),
    /// The names of all contents of a file or directory, as Windows has them.
    Streams(Bytes),
    /// The second has all of the first's contents that have names of their own.
    CopyStreams {
        fd: u32,
        to: u32,
    },
    /// Another number for the same open file.
    Twin {
        fd: u32,
    },
    /// The path that leads to an open file.
    /// Where a link leads that was opened itself.
    LinkOf {
        fd: u32,
    },
    PathOf {
        fd: u32,
    },
    /// Who may read and write it.
    Mode {
        fd: u32,
        mode: u32,
    },
    /// Whose it is. None: as it was.
    Owner {
        fd: u32,
        user: Option<u32>,
        group: Option<u32>,
    },
    /// When its contents were changed, as its disk is to say.
    Changed {
        fd: u32,
        at: i64,
    },
    /// One of what a program keeps beside a file's contents, or all their names.
    Attribute {
        of: IoTarget,
        call: AttributeCall,
    },
    /// What a new file's mode may not have from now on. Answers what it was.
    Umask(u32),
    Sync {
        fd: u32,
        contents_only: bool,
        /// Not only until the drive has it, but until it has written it.
        full: bool,
    },
    /// A part of a file into memory; a count of [`u64::MAX`] is all of it. Answers its address and how many bytes.
    Map {
        of: IoTarget,
        from: u64,
        count: u64,
        writes: bool,
        private: bool,
    },
    Unmap {
        at: u64,
        count: u64,
    },
    /// Until what is there of a mapped file is safe.
    SyncMapped {
        at: u64,
        count: u64,
    },
    Close {
        fd: u32,
    },
    /// Answers kind and mode, number, names, size, and when it was changed.
    Stat(IoTarget),
    /// A directory's names. Simple: all at once.
    List(Bytes),
    Path {
        path: Bytes,
        call: PathCall,
    },
    /// Leads to something new that isn't a file. Answers its number; two for a pipe, the first to read.
    Make(CreateKind),
    /// Reads into several places, one after the other: address and length of each stand from there on, as with
    /// [`Bytes::Parts`]. Answers each place that gets some, with its bytes.
    Scatter {
        fd: u32,
        from: u64,
        count: u32,
    },
    /// From now on `to` leads where `from` does.
    Same {
        from: u32,
        to: u32,
    },
    Net {
        fd: u32,
        call: NetCall,
    },
    /// Waits until one of these can be said of what the number leads to, or until then. Answers what can.
    Poll {
        fd: u32,
        events: u32,
        until: Option<Deadline>,
    },
    /// That number is watched for these (1), or no more (2), or for others (3).
    Watch {
        fd: u32,
        what: u32,
        of: u32,
        events: u32,
    },
    /// Waits until something can be said of what is watched, or until then. Answers number and events of each.
    Watched {
        fd: u32,
        most: u32,
        until: Option<Deadline>,
    },
    /// So late on the wall clock: how late that is on the monotonic one, as both stand now.
    Length(i64),
    /// A kqueue is to tell of that number, for who reads or who writes, or no more.
    Change {
        fd: u32,
        of: u32,
        writes: bool,
        what: u32,
    },
    /// An inotify is to tell of what happens in this directory, see [`crate::net::sockets::happens`]: the watch's number.
    WatchPath {
        fd: u32,
        path: Bytes,
        what: u32,
    },
    EndWatch {
        fd: u32,
        watch: i32,
    },
    /// Waits as Watched does. Answers numbers, and 1 with each that is for writing.
    Queued {
        fd: u32,
        most: u32,
        until: Option<Deadline>,
    },
    /// About a completion port of Windows's, or something begun that one is to tell of.
    Port {
        fd: u32,
        call: PortCall,
    },
    /// If the thread sleeps in a call of the kernel's, that ends.
    Signal(u32),
    /// The same for each thread of the process that sleeps in a call about this number.
    SignalAll {
        fd: u32,
    },
    /// The addresses of a machine's name, those of IPv6 first as a system gives them. Simple: one step, whoever is asked.
    LookUp(Bytes),
    /// The name of a machine's address.
    NameOf(Ip),
    /// The number of the process, as `getpid` gives it.
    Me,
    /// When the process of this number began, in milliseconds since 1970, or -1 if there is none.
    Since(i64),
    /// Whoever closed this socket waits, as `Close` answered: until when; and it does.
    LingersUntil(i64),
    Lingers {
        socket: i64,
        until: Deadline,
    },
    /// How long the threads of this process have run, in nanoseconds, or -1.
    Ran(i64),
    /// What this process was started with, the program first, with a nought after each word.
    CommandLine(i64),
    /// Starts another process: its number.
    Launch(Launch),
    /// A JVM of the machine gets a Java agent, and a thread that starts it: the agent's number there.
    Attach {
        process: i64,
        agent: String,
    },
    /// The JVM that asks gets one, which this thread will start: its number.
    HasAgent(String),
    /// Whether a JVM of this number runs. OpenJ9's library asks, and names the process by a text.
    IsJvm(String),
    /// A JVM gets a thread that calls back the one who attaches: its number, a port and a key, with spaces between.
    CallsBack(String),
    /// The JVMs of the machine, two lines each: the number, and the main class with what it was given.
    Jvms,
    /// Until it has started: what came of it, or -1 if its process has ended.
    Attached {
        process: i64,
        agent: u32,
    },
    /// Until this child has ended: how. `reaps`: nothing is left of it then.
    WaitFor {
        process: i64,
        reaps: bool,
    },
    /// Until this process has ended, or until then, or an interrupt.
    Awaits {
        process: i64,
        until: Option<Deadline>,
    },
    /// The process of this number gets the signal.
    Signals {
        process: i64,
        signal: i32,
    },
    /// What this process does with a signal from now on, or None for the kernel's own way. The answer is what it did: 0
    /// for that way, 1 nothing, 2 it tells its code.
    Heeds {
        signal: i32,
        how: Option<SignalAction>,
    },
    /// The number of the process that started this one, or 0.
    Parent(i64),
    /// The highest number that a process has.
    Processes,
    /// The machine's name.
    Host,
    /// Whether what is written to an open file always goes to its end.
    Appends(u32),
    /// Whether an open file is a terminal.
    IsTerminal(u32),
    /// A number of a terminal's `struct termios`, by the bytes before it, or one of its `struct winsize`, from 60 on; or it
    /// gets this one. -1 if the open file is no terminal.
    TerminalMode {
        fd: u32,
        at: u8,
        to: Option<u32>,
    },
    /// The terminal shows what is typed, or no longer: whether it did.
    Echo(bool),
    /// So many random bytes.
    Random(u32),
    /// The process ends, with all its threads.
    End(i32),
    /// Simple: a datagram to a port of a machine, by the machine's number; no socket is made first.
    Send {
        machine: u32,
        port: u32,
        bytes: Bytes,
    },
    Receive {
        port: u32,
    },
}

/// Who takes a mutex or lets it go.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum MonitorActor {
    /// The program's code itself, by the few instructions that a compiler or the interpreter has for it.
    Code,
    /// The JVM or the kernel: all that the thread did before is done, and nothing after it has begun.
    Call,
}

impl Request {
    /// A mutex, a permit to park or an interrupt: the thread library's, see `os/monitors.rs`.
    pub fn is_of_a_monitor(&self) -> bool {
        use Request::*;
        matches!(
            self,
            Lock(_) | TryLock(..) | Unlock(..) | Wakes | Wait { .. } | Woken { .. } | Again(_) | TryAgain { .. }
        ) || matches!(
            self,
            Notify { .. } | Park(_) | Unpark(_) | Interrupt(_) | Unbias(_) | ClearInterrupt | Holds(_) | TakeFreed
        )
    }

    /// Not the thread's own work, its memory's or its locks'.
    pub fn is_of_the_system(&self) -> bool {
        use Request::*;
        !self.is_of_a_monitor() && !self.is_of_memory() && !matches!(self, Own | Fill { .. })
    }

    /// A load, a store, a compare-and-set or a fence.
    pub fn is_of_memory(&self) -> bool {
        use Request::*;
        matches!(self, Load { .. } | Store { .. } | Swap(_) | Fence | AfterVolatile | LoadFence | StoreFence(_))
    }

    /// When it can be done if nothing else comes first.
    pub fn deadline(&self) -> Option<Deadline> {
        match self {
            Request::Park(until) | Request::Woken { until, .. } => *until,
            Request::Awaits { until, .. }
            | Request::Poll { until, .. }
            | Request::Watched { until, .. }
            | Request::Queued { until, .. } => *until,
            Request::Sleep(until) | Request::Lingers { until, .. } => Some(*until),
            _ => None,
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum CreateKind {
    Socket(Kind),
    /// One of IPv6, if the machine has that.
    SocketOfIpv6(Kind),
    /// One that is connected with nobody any more.
    Dead,
    Pipe {
        waits: bool,
    },
    /// Two that are connected with each other, without a path. Answers both numbers.
    SocketPair,
    /// A file without a name, as Linux's `memfd_create` makes it. Simple: it takes its room on the disk.
    Memory,
    /// Linux's `epoll`, and its `eventfd`.
    Watch,
    Queue,
    Counter,
    /// Windows's completion port.
    Port,
    /// Linux's `inotify`.
    Changes,
}

/// See `os/completion_ports.rs`. What is begun is known by the address that the program gives for it.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum PortCall {
    /// The port tells of all that is begun with that file or socket, with this key.
    Join {
        of: u32,
        key: u32,
    },
    /// It tells this, with nothing done.
    Post {
        key: u32,
    },
    /// Waits until it has something to tell. Answers the address, the key, how many bytes, and the error's number or 0.
    Take,
    /// The rest begins something, and answers 1 if it is done already. Places in memory as a list has them that stands
    /// there: length, and address.
    Receive {
        overlapped: u64,
        from: u64,
        count: u32,
    },
    Send {
        overlapped: u64,
        from: u64,
        count: u32,
    },
    Connect {
        overlapped: u64,
        to: Address,
    },
    Lock {
        overlapped: u64,
        from: u64,
        count: u64,
        shared: bool,
    },
    /// For the connection there is that socket already.
    Accept {
        overlapped: u64,
        by: u32,
    },
    /// What happens in a directory, and in those below it if it is for the tree.
    Changes {
        overlapped: u64,
        to: u64,
        room: u32,
        tree: bool,
    },
    /// What was begun ends without having been done.
    Cancel,
    /// It was done by another call.
    Done {
        overlapped: u64,
        bytes: u32,
    },
}

/// Calls about a socket.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum NetCall {
    Bind(Address),
    BindPath(Bytes),
    Listen(u32),
    /// A datagram socket: speaks with that address alone, or with none more than others.
    Connect(Option<Address>),
    ConnectPath(Bytes),
    /// Answers number, address and port.
    Accept,
    Shutdown {
        receiving: bool,
        sending: bool,
    },
    /// Its address and port, or the other end's.
    Name {
        other: bool,
    },
    Path {
        other: bool,
    },
    /// See [`crate::net::sockets::options`].
    Option(u32),
    SetOption(u32, i32),
    /// Whether calls about it may wait.
    Waits(bool),
    /// See [`crate::net::groups`].
    Group {
        what: Change,
        group: Ip,
        by: u32,
        sender: Ip,
    },
    /// To an address as Linux has it in memory (`struct sockaddr_in`), or to the one it speaks with. A stream takes no note
    /// of an address.
    Send {
        to: Option<Bytes>,
        bytes: Bytes,
        /// As with [`NetCall::Receive`].
        at_once: bool,
        /// Of a stream: the last byte is urgent.
        urgent: bool,
    },
    /// Answers address and port, and the bytes; of a stream the bytes alone.
    Receive {
        max: u32,
        /// It stays there for the next call.
        peeks: bool,
        /// This call doesn't wait, whatever holds for the others.
        at_once: bool,
        /// Of a stream: only the byte that was marked as urgent, if it isn't read like the others.
        urgent: bool,
    },
    /// The number of the process at the other end when they met, or of the one that listens. Only of one with a path.
    Partner,
}

/// Calls that take a path and leave nothing open.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum PathCall {
    MakeDirectory(u32),
    Remove {
        directory: bool,
    },
    Rename(Bytes),
    /// Windows's. Without `replaces` it is an error if something is there.
    Move {
        to: Bytes,
        replaces: bool,
    },
    /// Another name for the same file.
    Link(Bytes),
    /// A new file with the contents of this one, all at once. On Windows a new link like this one.
    Clone(Bytes),
    Mode(u32),
    /// Whose it is. None: as it was. `itself`: of a link, not of what it leads to.
    Owner {
        user: Option<u32>,
        group: Option<u32>,
        itself: bool,
    },
    /// Windows's: what `SetFileAttributes` is told.
    Attributes(u32),
    /// When it was changed, in nanoseconds since 1970. `itself`: of a link, not of what it leads to.
    Time {
        at: i64,
        itself: bool,
    },
    /// Where a link leads, as it was written.
    LinkTo,
    /// A link that leads there. Windows is told whether that is a directory.
    MakeLink {
        to: Bytes,
        directory: bool,
    },
    /// May the process read (4), write (2), run (1) it?
    May(u32),
    /// The disk that it is on: how many pages are free, and how many there are.
    Space,
    /// The path without detours. `must`: it is an error if it leads nowhere.
    Real {
        must: bool,
    },
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub enum AttributeCall {
    /// Its bytes, if they are no more than so many; or how many there are, if asked for none.
    Get {
        name: Bytes,
        most: u32,
    },
    Set {
        name: Bytes,
        value: Bytes,
        /// It is an error if there is one already, or if there is none.
        new: Option<bool>,
    },
    Remove {
        name: Bytes,
    },
    /// The names, each with a nought after it; as with the bytes of one.
    Names {
        most: u32,
    },
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub enum IoTarget {
    Number(u32),
    Path(Bytes),
    /// Of a link itself, not of what it leads to.
    Itself(Bytes),
}

/// What a guest gives to the kernel to write or to send.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Bytes {
    /// Of its memory, so many.
    At { from: u64, count: u32 },
    /// Of several places, one after the other: address and length of each stand here, eight bytes each.
    Parts { from: u64, count: u32 },
    /// Of its memory, up to a nought.
    Text { from: u64 },
    /// The same of letters in two bytes each, as Windows has them: what they are in UTF-8.
    Wide { from: u64 },
    /// What it keeps outside its memory.
    Own(Vec<u8>),
    /// One, to a TCP socket, that is marked as urgent.
    Urgent(u8),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Answer {
    /// To a request of the guest's own, and only to that.
    Own,
    Done,
    Word(i64),
    /// Of a load.
    Read(i64, Known),
    Swapped(Swapped),
    Words(Vec<i64>),
    /// To `stat`.
    About(About),
    Bytes(Vec<u8>),
    Names(Vec<String>, Vec<Vec<i64>>),
    /// Of a name; none if nobody has it.
    Addresses(Vec<Ip>),
    /// A datagram: from whom, whether it came to a socket of IPv6, and what.
    From(Address, bool, Vec<u8>),
    Parts(Vec<(u64, Vec<u8>)>),
    /// None yet: the thread sleeps in the call, and will be asked again.
    Asleep,
    /// An error, by the name POSIX gives it.
    Error(String),
}

impl From<Asked> for Answer {
    fn from(a: Asked) -> Answer {
        match a {
            Asked::About(a) => Answer::About(a),
            Asked::Bytes(b) => Answer::Bytes(b),
        }
    }
}

impl Answer {
    pub fn known(&self) -> Known {
        match self {
            Answer::Read(_, k) => *k,
            Answer::Swapped(s) => s.known,
            _ => Known::default(),
        }
    }

    pub fn word(self) -> Result<i64, Stop> {
        match self {
            Answer::Word(w) | Answer::Read(w, _) | Answer::Swapped(Swapped { result: w, .. }) => Ok(w),
            Answer::Error(e) => stop(format!("what a guest does about {e}")),
            a => stop(format!("a number was asked for, and the answer is {a:?}")),
        }
    }
    pub fn bytes(self) -> Result<Vec<u8>, Stop> {
        match self {
            Answer::Bytes(b) => Ok(b),
            Answer::Error(e) => stop(format!("what a guest does about {e}")),
            a => stop(format!("bytes were asked for, and the answer is {a:?}")),
        }
    }
}

impl Request {
    /// The processor's instruction, if it is one on the process's memory.
    pub fn instruction(&self) -> Option<Instruction> {
        Some(match *self {
            Request::Load { at, size, order, address, .. } => Instruction::Load { at, size, order, address },
            Request::Store { at, size, value, order, address, known } => {
                Instruction::Store { at, size, value, order, address, known }
            }
            Request::Swap(s) => Instruction::Swap(s),
            _ => return None,
        })
    }
}

/// What a JVM has of its own in how threads wait for a monitor. Without one, and by default: anyone may have a mutex that is free, in any order.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub struct MonitorRules {
    /// There is an account of who waits for a mutex: see `Queue` in `os/monitors.rs`.
    pub queues: bool,
    /// Only virtual threads that have left their carriers stand in such a queue, and nobody is named: when it is
    /// free they are all told of it (see [`Request::TakeFreed`]). They wait to be notified apart from the others too: a
    /// notice is for the newest of them that isn't interrupted, and only if there is none for who has waited longest.
    pub virtual_apart: bool,
    /// A platform thread that waits behind a virtual one doesn't look by itself: a fault.
    pub strands: bool,
    /// See `Process::can_wake`.
    pub wakes_too_late: bool,
    /// See `Machine::may_be_overlooked`.
    pub notifies_in_two_steps: bool,
    /// HotSpot on Windows, and OpenJ9: see [`Request::Park`].
    pub looks_at_the_time_first: bool,
    /// OpenJ9: a thread that is interrupted doesn't park, but there is no permit for a later time when it isn't any more.
    pub interrupts_leave_no_permit: bool,
    /// Android: who is notified goes on waiting until the monitor is let go for good. Then one of them wakes, and the next when
    /// that one lets it go. An interrupt is heard all the same. And a monitor that somebody waited on stays inflated.
    pub wakes_when_let_go: bool,
    /// HotSpot: a thread that is stopped is interrupted too. And one that is suspended goes on in a native method.
    pub stops_interrupt: bool,
}
