//! What a kernel has beside files: TCP and UDP sockets, sockets with a path, pipes, counters (Linux's `eventfd`), and
//! what waits for many of these at once (its `epoll`; macOS's is in `os/kqueue.rs`).
//!
//! Each end of a connection knows only itself. What it has sent and the other hasn't got yet stays with it, and
//! arrives in steps of its own ([`Step::Arrive`](crate::world::Step::Arrive)), on one machine too; so does a reset, which
//! stands behind nothing. Only sockets with a path and pipes hand over at once. Simple: nothing that was sent is resent,
//! but only late; a call is one step, or one each time it finds room.

use crate::disk::{Error, Node};
use crate::net::groups::Membership;
use crate::net::ip::Ip;
use crate::os::inotify::Changes;
use crate::os::kqueue::Queue;
use crate::os::ports::{Begun, Port};
use crate::os::reports::Reports;
use crate::os::system::System;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

/// So many bytes a sender keeps that haven't arrived, and so many a receiver that nobody has read. Linux sets both as it
/// goes along; together they are what a Linux 6.18 took from a writer whose reader never read.
const SENDS: usize = 3_781_280;
const HOLDS: usize = 128_000;
/// The same of a macOS 26, that takes from a fifth to a third of that in all: here the most that was seen.
const MAC_SENDS: usize = 1_039_032;
const MAC_HOLDS: usize = 408_300;
/// More room than this no socket is given, on Linux and on a Mac.
const LINUX_MOST: i32 = 4 << 20;
const MAC_MOST: i32 = 6_710_884;
/// The same of datagrams and of sockets with a path, counted with what each costs the kernel beside its bytes.
const KEEPS: usize = 212_992;
/// A write to a socket with a path goes in pieces of the most that lies in one block and pages beside it.
const BLOCK: usize = 3_776;
const PIECE: usize = BLOCK + 8 * PAGE;
/// On macOS datagrams of so many bytes, with as many beside them for each. A socket with a path has less room there, and
/// counts nothing beside; and who waits to write is told of room when there is so much.
const MAC_KEEPS: usize = 786_896;
const MAC_BESIDE: usize = 48;
/// The longest datagram that needs little of the kernel's memory there, on Apple silicon. On Intel it is about 50.
const MAC_SMALL: usize = 256;
/// What a datagram without any bytes counts on Windows.
const WINDOWS_EMPTY: usize = 104;
const MAC_PATH: usize = 8_192;
const MAC_ROOM: usize = 2_048;
/// Windows: who sends may add a whole piece, however long, as long as less than this waits; and what a new socket of any
/// kind keeps that nobody has read. What a TCP socket can have there grows to the last. As seen on Windows 11; a
/// Server 2025 has twice as much.
const WINDOWS_KEEPS: usize = 65_536;
const WINDOWS_HOLDS: usize = 393_216;
/// The most that wait for a listener there, if the program doesn't ask in a special way for more.
const WINDOWS_READY: u32 = 200;
/// Three requests: 3 seconds, 6, and 12.
const WINDOWS_ASKS: i64 = 21_000_000_000;
/// A pipe there: so many bytes in all; and so few go in together or not at all.
const MAC_PIPE: usize = 65_536;
const MAC_WHOLE: usize = 512;
/// A pipe's pages.
const PAGES: usize = 16;
const PAGE: usize = 4096;
/// The longest datagram.
pub const LONGEST: usize = 65_507;
/// The same over IPv6, and on macOS.
const LONGEST_SIX: usize = 65_527;
const MAC_LONGEST_SIX: usize = 65_528;
/// The most that wait at a listener, whatever it asks for.
const MOST_READY: u32 = 4096;
const MAC_READY: u32 = 128;
/// In the place of the machine's number: that of a socket with a path is always the same.
const HERE: u32 = u32::MAX;
/// How long a port rests after a connection that this side ended first, in nanoseconds.
const RESTS: i64 = 60_000_000_000;
const MAC_RESTS: i64 = 30_000_000_000;
/// How long a request for a connection is repeated without an answer.
const ASKS: i64 = 131_000_000_000;
const MAC_ASKS: i64 = 75_000_000_000;
/// How long bytes are sent again without an answer: the least that Linux keeps to. Simple: macOS too.
pub const REPEATS: i64 = 924_600_000_000;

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

/// Options, by Linux's numbers: the level over the name.
pub mod options {
    pub const REUSE: u32 = 1 << 16 | 2;
    pub const ERROR: u32 = 1 << 16 | 4;
    pub const SENDS: u32 = 1 << 16 | 7;
    pub const RECEIVES: u32 = 1 << 16 | 8;
    pub const URGENT_INLINE: u32 = 1 << 16 | 10;
    pub const LINGER: u32 = 1 << 16 | 13;
    /// The address of the machine's that datagrams to a group go out by.
    pub const GROUPS_BY: u32 = 32;
    /// How many routers may hand them on; 0: they stay on the machine.
    pub const GROUPS_HOPS: u32 = 33;
    /// Whether the machine that sends them gets them, too.
    pub const GROUPS_BACK: u32 = 34;
    pub const REUSE_PORT: u32 = 1 << 16 | 15;
    /// IPv6's kind of service, as Windows has its number. There it can be set, and is 0 all the same.
    pub const WINDOWS_CLASS: u32 = 41 << 16 | 39;
    /// How often it asks whether the other end is there.
    pub const ASKED: u32 = 6 << 16 | 6;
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

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum State {
    New,
    Listening,
    Connecting,
    Connected,
    /// Reset, or never to be used.
    Over,
}

/// What one end has sent and the other hasn't got.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Way {
    /// The third packet of three: with it the other side's listener has the connection.
    pub greeting: bool,
    pub bytes: VecDeque<u8>,
    /// Which of them are urgent.
    pub urgent: VecDeque<usize>,
    /// Behind the bytes.
    pub end: bool,
    /// Beside them.
    pub reset: bool,
}

impl Way {
    pub fn is_empty(&self) -> bool {
        !self.greeting && self.bytes.is_empty() && !self.end && !self.reset
    }

    /// The first bytes, as many at the most, and which of them are urgent.
    pub(crate) fn takes(&mut self, most: usize) -> (Vec<u8>, Vec<usize>) {
        let of = most.min(self.bytes.len());
        let urgent = self.urgent.iter().copied().filter(|u| *u < of).collect();
        self.urgent = self.urgent.iter().filter_map(|u| u.checked_sub(of)).collect();
        (self.bytes.drain(..of).collect(), urgent)
    }

    fn cut(&mut self, to: usize) {
        self.bytes.truncate(to);
        self.urgent.retain(|u| *u < to);
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Socket {
    pub kind: Kind,
    /// It is one of IPv6. That speaks IPv4 too, as the JDK asks for.
    pub six: bool,
    pub state: State,
    pub local: Address,
    /// The program chose its port, or let it be chosen, by a call for that.
    pub bound: bool,
    /// The program chose the port itself.
    pub chose_port: bool,
    pub remote: Option<Address>,
    /// Of a datagram socket that speaks with one alone: as whom it spoke before that. Windows gives it that back.
    pub spoke_as: Ip,
    /// The other end: its machine and number. By a path both are on one machine, and none is told.
    pub peer: Option<(u32, u32)>,
    pub options: BTreeMap<u32, i32>,
    pub arrived: VecDeque<u8>,
    /// Where in it the last urgent byte is, or on macOS was. No read goes across that.
    pub mark: Option<usize>,
    /// All of the other end's has arrived.
    pub end: bool,
    pub way: Way,
    /// The other end isn't there any more, and a reset is on its way from where it was.
    pub refused: bool,
    pub shut_sending: bool,
    pub shut_receiving: bool,
    /// It ended its side before the other's end had come.
    pub first: bool,
    /// One, until it is told.
    pub error: Option<String>,
    /// No program has it.
    pub orphan: bool,
    /// Who closed it waits until all has arrived, or until this time on the monotonic clock.
    pub lingers: Option<i64>,
    /// Of a listener: connections that wait to be accepted, the oldest first, and how many may.
    pub ready: VecDeque<u32>,
    pub backlog: u32,
    /// It is being closed: see [`Sockets::begins_to_close`].
    pub closing: bool,
    /// The listener that it came to and that hasn't given it out.
    pub came_to: Option<u32>,
    /// Since when nothing has got through, on the monotonic clock.
    pub since: i64,
    /// Datagrams that arrived, and who sent them.
    pub datagrams: VecDeque<(Address, Vec<u8>)>,
    pub groups: Vec<Membership>,
    /// Of what arrived by a path: how much of each piece is left, and what it costs the sender.
    pub pieces: VecDeque<(usize, usize)>,
    pub path: Vec<u8>,
    /// Of whom it was accepted from.
    pub remote_path: Vec<u8>,
    /// The file of its path.
    pub file: Option<u32>,
    /// The file of the listener that it would connect to and that had no room.
    pub waits_at: Option<u32>,
}

#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Pipe {
    /// Pages in order: where in each its bytes begin, and they. What is read from the beginning makes no room at the end.
    pub pages: VecDeque<(usize, VecDeque<u8>)>,
    /// How many open files read it, and write it.
    pub readers: u32,
    pub writers: u32,
}

/// Linux's `epoll`.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub struct Watch {
    pub interests: Vec<Interest>,
    /// The numbers whose turn it is to be looked at, in the order in which something happened to them.
    pub list: VecDeque<u32>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Interest {
    pub number: u32,
    pub open: u32,
    pub events: u32,
}

/// All of a machine's.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Sockets {
    pub system: System,
    /// The machine's own, beside 127.0.0.1.
    pub ip: u32,
    /// It has IPv6 too, with `::1` for itself. Simple: nothing else of it, so that others are reached by IPv4 only.
    pub ipv6: bool,
    /// It speaks with the real world, which knows by itself what can be reached from where.
    pub is_real: bool,
    pub sockets: BTreeMap<u32, Socket>,
    pub pipes: BTreeMap<u32, Pipe>,
    pub watches: BTreeMap<u32, Watch>,
    pub queues: BTreeMap<u32, Queue>,
    pub counters: BTreeMap<u32, u64>,
    pub ports: BTreeMap<u32, Port>,
    pub changes: BTreeMap<u32, Changes>,
    /// Of Windows's, by the open directory.
    pub reports: BTreeMap<u32, Reports>,
    /// The directories in which names came or went, and nobody who watches was told that they changed.
    pub changed: BTreeSet<Node>,
    /// The names that were deleted a short while ago, and when.
    pub removed: Vec<(Node, String, i64)>,
    /// Which port tells of an open file, and with which key.
    pub joined: BTreeMap<u32, (u32, u32)>,
    /// What was begun and isn't done, the oldest first.
    pub begun: Vec<Begun>,
    /// TCP ports at rest, and until when.
    pub resting: BTreeMap<u16, i64>,
    /// The next number for one of these: none is used twice.
    next: u32,
    /// The port that is given out next if it's free. Linux takes one at random.
    pub next_port: u16,
}

impl Default for Sockets {
    fn default() -> Sockets {
        Sockets {
            system: System::Linux,
            ip: 10 << 24 | 1,
            ipv6: false,
            is_real: false,
            sockets: BTreeMap::new(),
            pipes: BTreeMap::new(),
            watches: BTreeMap::new(),
            queues: BTreeMap::new(),
            counters: BTreeMap::new(),
            ports: BTreeMap::new(),
            changes: BTreeMap::new(),
            reports: BTreeMap::new(),
            changed: BTreeSet::new(),
            removed: Vec::new(),
            joined: BTreeMap::new(),
            begun: Vec::new(),
            resting: BTreeMap::new(),
            next: 0,
            next_port: System::Linux.ports().0,
        }
    }
}

/// A call that has to wait, and how much it has done before.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Waits(pub usize);

/// What a call comes to: an answer, or it waits.
pub type Outcome<T> = Result<Result<T, Waits>, Error>;

/// What an error that waits to be told is called. They are kept as text, to be written down.
const TOLD: [Error; 8] = [
    "ECONNABORTED",
    "ECONNREFUSED",
    "ECONNRESET",
    "EPIPE",
    "ETIMEDOUT",
    "EHOSTUNREACH",
    "ENETUNREACH",
    "EADDRNOTAVAIL",
];

impl std::fmt::Display for Socket {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        let (kind, state) = (format!("{:?}", self.kind).to_lowercase(), format!("{:?}", self.state).to_lowercase());
        write!(f, "{kind}, {state}, {} to {}; {} bytes to read", self.local, self.other(), self.arrived.len())?;
        if !self.way.is_empty() {
            write!(f, "; {} bytes sent and not there yet", self.way.bytes.len())?;
        }
        if self.way.end || self.way.reset {
            write!(f, ", then {}", if self.way.reset { "a reset" } else { "the end" })?;
        }
        self.error.iter().try_for_each(|e| write!(f, "; {e}"))
    }
}

impl Socket {
    fn new(kind: Kind) -> Socket {
        Socket {
            kind,
            six: false,
            state: State::New,
            local: Address::default(),
            bound: false,
            chose_port: false,
            remote: None,
            spoke_as: Ip::default(),
            peer: None,
            options: BTreeMap::new(),
            arrived: VecDeque::new(),
            mark: None,
            end: false,
            way: Way::default(),
            refused: false,
            shut_sending: false,
            shut_receiving: false,
            first: false,
            error: None,
            orphan: false,
            lingers: None,
            ready: VecDeque::new(),
            backlog: 0,
            closing: false,
            came_to: None,
            since: 0,
            datagrams: VecDeque::new(),
            groups: Vec::new(),
            pieces: VecDeque::new(),
            path: Vec::new(),
            remote_path: Vec::new(),
            file: None,
            waits_at: None,
        }
    }

    /// Not bound to one of the machine's addresses.
    fn everywhere(&self, six: bool) -> Address {
        Address { ip: if six { Ip::ANY_SIX } else { Ip::default() }, port: 0 }
    }

    pub fn tells(&mut self) -> Result<(), Error> {
        match self.error.take() {
            Some(e) => Err(TOLD.into_iter().find(|t| *t == e).expect("one of those")),
            None => Ok(()),
        }
    }

    /// The same for who reads and writes a stream. On Windows it is told each time.
    fn tells_on(&mut self, system: System) -> Result<(), Error> {
        let error = self.error.clone();
        let told = self.tells();
        if system.is_windows() {
            self.error = error;
        }
        told
    }

    fn has(&self, option: u32) -> bool {
        self.options.get(&option).is_some_and(|v| *v != 0)
    }

    /// What arrives from now on is answered with a reset. macOS does so once nobody will read it, the others only if
    /// nobody writes here any more, either.
    pub fn is_deaf(&self, system: System) -> bool {
        self.orphan || (self.shut_receiving && (self.shut_sending || system.is_mac()))
    }

    /// The other end's address, as text.
    pub fn other(&self) -> String {
        self.remote.map_or("nobody".into(), |r| r.to_string())
    }

    pub fn listens(&self) -> bool {
        self.state == State::Listening
    }

    /// What an option is: as it was set, or as Linux 6.18 or macOS 26 has it. None: there is none of this number.
    pub fn option(&self, option: u32, system: System) -> Option<i32> {
        if let Some(v) = self.options.get(&option) {
            // Linux counts twice what was asked for, and Java halves it again.
            let twice = matches!(option, options::SENDS | options::RECEIVES) && system == System::Linux;
            return Some(if twice { v.saturating_mul(2) } else { *v });
        }
        if system.is_windows() && option == options::WINDOWS_CLASS {
            return Some(0);
        }
        let is_stream = self.kind == Kind::Stream;
        if system.is_mac() {
            let is_new = matches!(self.state, State::New | State::Listening);
            match (option, self.kind) {
                (options::SENDS, Kind::Stream) => return Some(if is_new { 131_072 } else { 146_988 }),
                (options::RECEIVES, Kind::Stream) => return Some(if is_new { 131_072 } else { MAC_HOLDS as i32 }),
                (options::SENDS | options::RECEIVES, Kind::Path) => return Some(MAC_PATH as i32),
                (options::SENDS, _) => return Some(65_527),
                (options::RECEIVES, _) => return Some(MAC_KEEPS as i32),
                (options::ASKED, Kind::Stream) => return Some(8),
                _ => {}
            }
        }
        if let (options::SENDS | options::RECEIVES, true) = (option, system.is_windows()) {
            return Some(WINDOWS_KEEPS as i32);
        }
        Some(match (option >> 16, option & 0xffff) {
            (1, 7) if is_stream && self.state != State::New => 3_939_840,
            (1, 7) if is_stream => 16_384,
            (1, 8) if is_stream => 131_072,
            (1, 7 | 8) => KEEPS as i32,
            // How it lingers, whether it keeps asking, reads urgent bytes, addresses, broadcasts, which queue it came from.
            (1, 13) => -1,
            (1, 2 | 6 | 9 | 10 | 15 | 56) => 0,
            // Of IP: the kind of service, hops and loops of a group, whether it may be cut.
            (0, 1) => 0,
            (0, 33 | 34) => 1,
            (0, 10 | 32) => 0,
            // Of TCP: small writes at once, when and how often it asks whether the other is there, quick answers.
            (6, 1) if is_stream => 0,
            (6, 4) if is_stream => 7_200,
            (6, 5) if is_stream => 75,
            (6, 6) if is_stream => 9,
            (6, 12) if is_stream => 1,
            _ => return None,
        })
    }

    /// An option is set, to what the system makes of it.
    pub fn set_option(&mut self, option: u32, value: i32, system: System) {
        let is_room = matches!(option, options::SENDS | options::RECEIVES);
        let value = match (system, self.kind) {
            (System::Linux, _) if option == options::RECEIVES => value.clamp(1_152, LINUX_MOST),
            (System::Linux, _) if is_room => value.clamp(2_304, LINUX_MOST),
            (System::Mac, Kind::Stream) if option == options::RECEIVES => value.clamp(1_024, MAC_MOST),
            (System::Mac, _) if is_room => value.min(MAC_MOST),
            _ => value,
        };
        if system.is_windows() && option == options::WINDOWS_CLASS {
            return;
        }
        self.options.insert(option, value);
        // The JDK asks for both there, so that several sockets can have a group's port.
        if system.is_mac() && self.kind == Kind::Datagram && option == options::REUSE {
            self.options.insert(options::REUSE_PORT, value);
        }
    }

    fn asked(&self, option: u32) -> Option<usize> {
        // Of nothing at all nothing would ever move: a socket of Windows without a buffer sends all the same.
        self.options.get(&option).map(|v| (*v).max(1) as usize)
    }

    /// How much a TCP socket keeps that hasn't arrived. Simple: what the program asked for; a Linux was seen to keep up to
    /// twice that, by the lengths of the pieces.
    pub fn sends(&self, system: System) -> usize {
        self.asked(options::SENDS).unwrap_or(match system {
            System::Linux => SENDS,
            System::Mac => MAC_SENDS,
            System::Windows => WINDOWS_KEEPS,
        })
    }

    /// How much it keeps that nobody has read. The same is simple here.
    pub fn holds(&self, system: System) -> usize {
        self.asked(options::RECEIVES).unwrap_or_else(|| holds(system))
    }

    /// The same of a socket with a path that sends, as `costs` counts it; and of datagrams that nobody has read, as
    /// `cost` does. Linux counts to twice what was asked for.
    fn keeps(&self, option: u32, system: System) -> usize {
        self.asked(option).map(|v| if system == System::Linux { 2 * v } else { v }).unwrap_or(match system {
            System::Linux => KEEPS,
            System::Mac if self.kind == Kind::Path => MAC_PATH,
            System::Mac => MAC_KEEPS,
            System::Windows => WINDOWS_KEEPS,
        })
    }

    /// A reset has arrived. What had arrived before can still be read.
    fn is_reset(&mut self, system: System) {
        if system.is_windows() && self.state != State::Connecting {
            // What had arrived is lost there, unless the end had come too: then only who writes is told.
            if !self.end {
                self.forgets_arrived();
            }
            return self.ends_with(if self.end { "ECONNABORTED" } else { "ECONNRESET" });
        }
        let error = match self.state {
            State::Connecting => "ECONNREFUSED",
            _ if self.end && !self.shut_sending && !system.is_mac() => "EPIPE",
            _ => "ECONNRESET",
        };
        self.ends_with(error);
    }

    fn ends_with(&mut self, error: Error) {
        self.error = Some(error.into());
        self.state = State::Over;
        self.way = Way::default();
        (self.shut_sending, self.shut_receiving, self.refused) = (true, true, false);
    }

    /// It throws the connection away itself. What the other's kernel had room for may already be on its way.
    fn resets(&mut self, holds: usize) {
        if self.state == State::Connected {
            self.way.cut(holds);
            self.way.reset = true;
        }
        self.state = State::Over;
        (self.shut_sending, self.shut_receiving) = (true, true);
    }

    fn ends(&mut self) {
        (self.way.end, self.shut_sending, self.first) = (true, true, !self.end);
    }

    fn costs(&self) -> usize {
        self.pieces.iter().map(|p| p.1).sum()
    }

    fn forgets_arrived(&mut self) {
        self.arrived.clear();
        self.mark = None;
    }

    /// The program reads urgent bytes like all others.
    fn reads_urgent(&self) -> bool {
        self.has(options::URGENT_INLINE)
    }

    /// Those that a read could take. A Linux leaves an urgent byte in its place, and it is skipped.
    fn readable(&self, system: System) -> usize {
        let skips = system == System::Linux && self.mark == Some(0) && !self.reads_urgent();
        self.arrived.len() - skips as usize
    }

    fn takes(&mut self, max: usize, system: System) -> Vec<u8> {
        if max > 0 && self.mark == Some(0) {
            if system == System::Linux && !self.reads_urgent() {
                self.arrived.pop_front();
            }
            self.mark = None;
        }
        let n = max.min(self.mark.unwrap_or(usize::MAX)).min(self.arrived.len());
        self.mark = self.mark.map(|m| m - n);
        let mut left = n;
        while let Some(p) = self.pieces.front_mut().filter(|_| left > 0) {
            let of = left.min(p.0);
            (p.0, left) = (p.0 - of, left - of);
            if p.0 == 0 {
                self.pieces.pop_front();
            }
        }
        self.arrived.drain(..n).collect()
    }
}

/// What a new socket keeps that nobody has read.
pub fn holds(system: System) -> usize {
    match system {
        System::Linux => HOLDS,
        System::Mac => MAC_HOLDS,
        System::Windows => WINDOWS_HOLDS,
    }
}

/// What a datagram of so many bytes costs who keeps it: it lies in one block, or a long one in pages beside a small one.
/// As counted on Linux 6.18 for all lengths; no program should rely on it.
fn cost(bytes: usize) -> usize {
    match bytes {
        0..=197 => 832,
        198..=645 => 1_280,
        646..=1_669 => 2_304,
        1_670..=3_717 => 4_352,
        3_718..=7_813 => 8_448,
        7_814..=16_004 => 16_640,
        n => n + 832,
    }
}

/// The same of one piece of a write to a socket with a path. As counted on Linux 6.18 for forty lengths.
fn cost_by_path(bytes: usize) -> usize {
    let paged = bytes.min(bytes.saturating_sub(BLOCK).next_multiple_of(PAGE));
    let block = match bytes - paged {
        0..=192 => 768,
        193..=704 => 1_280,
        705..=1_728 => 2_304,
        _ => 4_352,
    };
    block + paged.next_multiple_of(PAGE)
}

impl Sockets {
    /// The machine starts again: nothing is open, and no number comes twice, as another machine may know it.
    pub fn restarted(&self) -> Sockets {
        let (system, ip, ipv6, next, next_port) = (self.system, self.ip, self.ipv6, self.next, self.next_port);
        Sockets { system, ip, ipv6, next, next_port, ..Sockets::default() }
    }

    pub fn asks(&self) -> i64 {
        match self.system {
            System::Linux => ASKS,
            System::Mac => MAC_ASKS,
            System::Windows => WINDOWS_ASKS,
        }
    }

    /// Is this listener full, for one more connection? Linux lets in one more than was asked for. macOS and Windows count also
    /// those whose greeting is on its way.
    fn is_full(&self, l: u32) -> bool {
        let listener = &self.sockets[&l];
        if self.system != System::Linux {
            let there = self.sockets.values().filter(|s| s.came_to == Some(l)).count();
            there as u32 >= listener.backlog
        } else {
            listener.ready.len() as u32 > listener.backlog
        }
    }

    fn number(&mut self) -> u32 {
        self.next += 1;
        self.next
    }

    pub fn socket(&mut self, kind: Kind) -> u32 {
        let n = self.number();
        self.sockets.insert(n, Socket::new(kind));
        n
    }

    /// One of IPv6, if the machine has that.
    pub fn socket_of_ipv6(&mut self, kind: Kind) -> Result<u32, Error> {
        if !self.ipv6 {
            return Err("EAFNOSUPPORT");
        }
        let n = self.socket(kind);
        let s = self.at(n);
        (s.six, s.local) = (true, s.everywhere(true));
        Ok(n)
    }

    /// One that says "the end" to each read and `EPIPE` to each write.
    pub fn dead(&mut self) -> u32 {
        let n = self.socket(Kind::Path);
        let s = self.at(n);
        (s.state, s.end, s.shut_sending) = (State::Over, true, true);
        n
    }

    pub fn pipe(&mut self) -> u32 {
        let n = self.number();
        self.pipes.insert(n, Pipe { readers: 1, writers: 1, ..Pipe::default() });
        n
    }

    pub fn watch(&mut self) -> u32 {
        let n = self.number();
        self.watches.insert(n, Watch::default());
        n
    }

    pub fn queue(&mut self) -> u32 {
        let n = self.number();
        self.queues.insert(n, Queue::default());
        n
    }

    pub fn watch_of_files(&mut self) -> u32 {
        let n = self.number();
        self.changes.insert(n, Changes::default());
        n
    }

    /// What both ends of a rename are known by.
    pub(crate) fn rename(&mut self) -> u32 {
        self.number()
    }

    pub fn counter(&mut self) -> u32 {
        let n = self.number();
        self.counters.insert(n, 0);
        n
    }

    pub fn port_of_completions(&mut self) -> u32 {
        let n = self.number();
        self.ports.insert(n, Port::new());
        n
    }

    pub fn at(&mut self, n: u32) -> &mut Socket {
        self.sockets.get_mut(&n).expect("an open socket is there")
    }

    fn is_own(&self, ip: Ip) -> bool {
        (self.is_itself(ip) && (self.ipv6 || ip.is_four())) || ip == Ip::Four(self.ip)
    }

    /// macOS has one address of its own for that, and Linux all that begin with 127.
    pub fn is_itself(&self, ip: Ip) -> bool {
        ip == ip.loopback() || (ip.is_loopback() && !self.system.is_mac())
    }

    /// It has this address: a real one is bound there.
    pub(crate) fn is_bound(&mut self, n: u32, a: Address, chose_port: bool) {
        let s = self.at(n);
        (s.local, s.bound, s.chose_port) = (a, true, chose_port);
    }

    /// The last of a connection's three greetings is there.
    pub(crate) fn greets(&mut self, n: u32) {
        self.arrives(n, true, vec![], &[], false);
    }

    /// Whether a socket of this kind could have the address, beside the others.
    fn is_free(&self, kind: Kind, a: Address, reuse: bool, reuse_port: bool, now: i64) -> bool {
        let rests = kind == Kind::Stream && !reuse && self.resting.get(&a.port).is_some_and(|until| *until > now);
        // On macOS who allows it only keeps away from who has the very same address, whatever that one allows.
        let is_mac = self.system.is_mac();
        if self.system.is_windows() {
            // A port at rest is free there. Java always asks to have one alone, unless it allows others.
            return !self.sockets.values().any(|s| {
                let meets = s.local.ip.meets(a.ip);
                let shares = reuse && s.has(options::REUSE);
                s.kind == kind && s.local.port == a.port && meets && !shares && !s.orphan
            });
        }
        !rests
            && !self.sockets.values().any(|s| {
                let is_exact = is_mac && (reuse || reuse_port);
                let meets = s.local.ip == a.ip || (!is_exact && s.local.ip.meets(a.ip));
                let shares = (!is_mac && reuse && s.has(options::REUSE) && s.state != State::Listening)
                    || (reuse_port && s.has(options::REUSE_PORT));
                s.kind == kind && s.local.port == a.port && meets && !shares
            })
    }

    fn port(&mut self, kind: Kind, ip: Ip, now: i64) -> Result<u16, Error> {
        let (first, last) = self.system.ports();
        for _ in first..=last {
            let port = self.next_port;
            self.next_port = if port == last { first } else { port + 1 };
            if self.is_free(kind, Address { ip, port }, false, false, now) {
                return Ok(port);
            }
        }
        Err("EADDRINUSE")
    }

    pub fn bind(&mut self, n: u32, mut a: Address, now: i64) -> Result<(), Error> {
        let s = self.at(n);
        let (kind, reuse, reuse_port) = (s.kind, s.has(options::REUSE), s.has(options::REUSE_PORT));
        if s.state != State::New || s.local.port != 0 || kind == Kind::Path {
            return Err("EINVAL");
        }
        // Datagrams to a group alone. Linux lets a stream have such an address too, of IPv4.
        let to_group = a.ip.is_group()
            && match self.system {
                System::Linux if a.ip.needs_scope() => return Err("EINVAL"),
                System::Linux => kind == Kind::Datagram || a.ip.is_four(),
                System::Mac if kind == Kind::Stream => return Err("EAFNOSUPPORT"),
                System::Mac => true,
                System::Windows => false,
            };
        if a.ip.needs_scope() && self.system == System::Linux {
            return Err("EINVAL");
        }
        if !a.ip.is_any() && !self.is_own(a.ip) && !to_group {
            return Err("EADDRNOTAVAIL");
        }
        // On macOS such a port is for anyone, but at all of the machine's addresses only.
        if self.system.is_mac() && !a.ip.is_any() && (1..1_024).contains(&a.port) {
            return Err("EACCES");
        }
        let chose_port = a.port != 0;
        if !chose_port {
            a.port = self.port(kind, a.ip, now)?;
        } else if !self.is_free(kind, a, reuse, reuse_port, now) {
            return Err("EADDRINUSE");
        }
        let s = self.at(n);
        (s.local, s.bound, s.chose_port) = (a, true, chose_port);
        Ok(())
    }

    pub fn listen(&mut self, n: u32, backlog: u32, now: i64) -> Result<(), Error> {
        let is_linux = self.system == System::Linux;
        let most = match self.system {
            System::Linux => MOST_READY,
            System::Mac => MAC_READY,
            System::Windows => WINDOWS_READY,
        };
        let s = self.at(n);
        let backlog = backlog.min(most);
        match (s.kind, s.state) {
            (Kind::Datagram, _) => return Err("EOPNOTSUPP"),
            (_, State::Listening) => s.backlog = backlog,
            (Kind::Path, State::New) if s.path.is_empty() => return Err("EINVAL"),
            (Kind::Stream, State::New) if s.local.port == 0 => {
                let all = s.everywhere(s.six);
                self.bind(n, all, now)?
            }
            (_, State::New) => {}
            _ => return Err("EINVAL"),
        }
        let s = self.at(n);
        (s.state, s.backlog) = (State::Listening, backlog);
        // Two that both allow it can have a port, but only one of them can listen there.
        let (a, reuse) = (s.local, s.has(options::REUSE_PORT));
        let other = |(m, s): (&u32, &Socket)| {
            let meets = s.local.ip.meets(a.ip);
            let is_there = *m != n && s.kind == Kind::Stream && s.state == State::Listening;
            is_there && s.local.port == a.port && meets && !(reuse && s.has(options::REUSE_PORT))
        };
        if is_linux && a.port != 0 && self.sockets.iter().any(other) {
            self.at(n).state = State::New;
            return Err("EADDRINUSE");
        }
        Ok(())
    }

    /// As whom a socket that has this address, or any, speaks to that one; or what the system says, if it can't. No system
    /// goes from an address of one kind to one of the other, and each has other words for it.
    fn speaks_as(&self, kind: Kind, own: Ip, to: Ip) -> Result<Ip, Error> {
        let is_stream = kind == Kind::Stream;
        if is_stream && to.is_group() {
            return Err(match self.system {
                System::Linux => "ENETUNREACH",
                System::Mac => "EAFNOSUPPORT",
                System::Windows => "EADDRNOTAVAIL",
            });
        }
        if self.is_real {
            return Ok(if own.is_any() && to.is_loopback() {
                to.loopback()
            } else if own.is_any() {
                Ip::Four(self.ip)
            } else {
                own
            });
        }
        let has_way = to.is_four() || to.is_loopback();
        let is_other = !own.is_any() && own.is_four() != to.is_four();
        match self.system {
            System::Linux if !has_way && is_stream && to.needs_scope() => return Err("EINVAL"),
            System::Linux if !has_way => return Err("ENETUNREACH"),
            System::Linux if is_other => return Err(if own.is_four() { "EAFNOSUPPORT" } else { "ENETUNREACH" }),
            System::Mac if is_other && is_stream => return Err("EAFNOSUPPORT"),
            System::Mac if is_other && to.is_four() => return Err("EADDRNOTAVAIL"),
            System::Mac if is_other || !has_way => return Err("EHOSTUNREACH"),
            System::Windows if is_other => {
                return Err(if is_stream && own.is_four() { "ENETUNREACH" } else { "EADDRNOTAVAIL" })
            }
            System::Windows if !has_way => return Err("ENETUNREACH"),
            _ => {}
        }
        Ok(match own {
            _ if !own.is_any() => own,
            _ if to.is_loopback() => to.loopback(),
            _ => Ip::Four(self.ip),
        })
    }

    /// The request goes out; the call waits for what comes of it. Of a datagram socket: whom it speaks with.
    pub fn connect(&mut self, n: u32, to: Option<Address>, now: i64) -> Outcome<()> {
        let (is_windows, is_mac) = (self.system.is_windows(), self.system.is_mac());
        let s = self.at(n);
        let Some(mut to) = to else {
            if s.kind != Kind::Datagram {
                return Err("EINVAL");
            }
            let was = s.remote.take();
            if is_windows && was.is_some() {
                s.local.ip = s.spoke_as;
            } else if !is_windows && !is_mac && s.bound {
                // An address that wasn't one goes, and a port that the system chose. The JDK then takes that port again.
                if was.is_some() {
                    s.local.ip = s.spoke_as;
                }
                if !s.chose_port {
                    s.local.port = 0;
                }
            } else if !s.bound && !is_windows {
                s.local = s.everywhere(s.six);
            }
            return Ok(Ok(()));
        };
        match s.state {
            State::Connecting => return Err("EALREADY"),
            State::Connected => return Err("EISCONN"),
            State::Listening => return Err("EISCONN"),
            State::Over => {
                s.tells()?;
                return Err("ECONNABORTED");
            }
            State::New => {}
        }
        if to.ip.is_any() && is_windows || to.port == 0 && is_mac {
            return Err("EADDRNOTAVAIL");
        } else if to.ip.is_any() {
            to.ip = to.ip.loopback();
        }
        let (kind, local) = (s.kind, s.local);
        let ip = match self.speaks_as(kind, local.ip, to.ip) {
            Ok(ip) => ip,
            // Windows finds that out behind the call, but for one.
            Err(e) if is_windows && kind == Kind::Stream && (local.ip.is_any() || !local.ip.is_four()) => {
                self.at(n).ends_with(e);
                return Ok(Err(Waits(0)));
            }
            Err(e) => return Err(e),
        };
        let port = if local.port == 0 { self.port(kind, ip, now)? } else { local.port };
        let s = self.at(n);
        if s.remote.is_none() {
            s.spoke_as = s.local.ip;
        }
        (s.local, s.remote) = (Address { ip, port }, Some(to));
        if kind == Kind::Datagram {
            return Ok(Ok(()));
        }
        (s.state, s.since) = (State::Connecting, now);
        Ok(Err(Waits(0)))
    }

    /// What has become of the request.
    pub fn connected(&mut self, n: u32) -> Outcome<()> {
        let s = self.at(n);
        match s.state {
            State::Connecting => Ok(Err(Waits(0))),
            State::Connected => Ok(Ok(())),
            _ => {
                s.tells()?;
                Err("ECONNABORTED")
            }
        }
    }

    pub fn has_room_by_path(&self, s: &Socket) -> bool {
        s.peer.and_then(|p| self.sockets.get(&p.1)).is_none_or(|o| o.costs() < s.keeps(options::SENDS, self.system))
    }

    fn listener_by_path(&self, file: u32) -> Option<u32> {
        let there = |s: &Socket| s.kind == Kind::Path && s.file == Some(file) && s.listens();
        self.sockets.iter().find(|s| there(s.1)).map(|s| *s.0)
    }

    /// Is there room for one more connection, or nobody to have it?
    pub fn lets_in_by_path(&self, file: u32) -> bool {
        self.listener_by_path(file).is_none_or(|l| !self.is_full(l))
    }

    /// The file that has this path is known. Both ends are connected at once, before anybody accepts.
    pub fn connect_by_path(&mut self, n: u32, file: u32) -> Outcome<()> {
        match self.at(n).state {
            State::New => {}
            _ => return Err("EISCONN"),
        }
        let l = self.listener_by_path(file).ok_or("ECONNREFUSED")?;
        if self.is_full(l) {
            if self.system != System::Linux {
                return Err("ECONNREFUSED");
            }
            // Whom it waits for: a bound one has a file of its own, that nobody can listen at.
            self.at(n).waits_at = Some(file);
            return Ok(Err(Waits(0)));
        }
        let path = self.sockets[&l].path.clone();
        let other = self.socket(Kind::Path);
        let theirs = self.at(n).path.clone();
        let s = self.at(other);
        (s.state, s.path, s.peer, s.came_to) = (State::Connected, path, Some((HERE, n)), Some(l));
        s.remote_path = theirs;
        let s = self.at(n);
        (s.state, s.peer) = (State::Connected, Some((HERE, other)));
        self.at(l).ready.push_back(other);
        Ok(Ok(()))
    }

    pub fn accept(&mut self, n: u32) -> Outcome<u32> {
        let s = self.at(n);
        if s.state != State::Listening {
            return Err("EINVAL");
        }
        let Some(new) = s.ready.pop_front() else { return Ok(Err(Waits(0))) };
        self.at(new).came_to = None;
        Ok(Ok(new))
    }

    pub fn shutdown(&mut self, n: u32, receiving: bool, sending: bool) -> Result<(), Error> {
        let s = self.at(n);
        match (s.kind, s.state) {
            (_, State::Listening) => {
                if receiving {
                    self.stops_listening(n);
                }
                return Ok(());
            }
            (Kind::Datagram, _) if s.remote.is_some() => {}
            (_, State::Connected) => {}
            _ => return Err("ENOTCONN"),
        }
        if s.kind == Kind::Stream && sending && !s.shut_sending {
            s.ends();
        }
        s.shut_sending |= sending;
        s.shut_receiving |= receiving;
        if s.kind == Kind::Path {
            // On macOS what is sent to who doesn't want it goes there all the same.
            let (peer, tells) = (s.peer, !self.system.is_mac());
            if let Some(o) = peer.and_then(|p| self.sockets.get_mut(&p.1)) {
                o.end |= sending;
                o.shut_receiving |= sending;
                o.shut_sending |= receiving && tells;
            }
        }
        Ok(())
    }

    /// Is it one whose close Linux does in two steps?
    pub fn can_close_in_two(&self, n: u32) -> bool {
        let s = &self.sockets[&n];
        self.system == System::Linux && s.kind == Kind::Stream && s.state == State::Listening && !s.closing
    }

    /// Linux marks a listener as shut before it stops to listen. A connection that is made between the two has the mark
    /// too, and so it is ended at once, and then reset with the others.
    pub fn begins_to_close(&mut self, n: u32) {
        self.at(n).closing = true;
    }

    /// Who wait there, and who are about to, are all reset.
    fn stops_listening(&mut self, n: u32) {
        let s = self.at(n);
        s.state = State::New;
        s.ready.clear();
        let came: Vec<u32> = self.sockets.iter().filter(|s| s.1.came_to == Some(n)).map(|s| *s.0).collect();
        for c in came {
            let holds = self.holds_there(c);
            let s = self.at(c);
            s.came_to = None;
            if s.kind == Kind::Path {
                self.leaves(c, true);
            } else {
                s.orphan = true;
                s.resets(holds);
                self.tidy(c);
            }
        }
    }

    /// A socket with a path goes, and the other end knows at once. Only on Linux it is told that something was lost.
    fn leaves(&mut self, n: u32, cut: bool) {
        let tells = self.system == System::Linux;
        let s = self.sockets.remove(&n).expect("the same");
        if let Some(o) = s.peer.and_then(|p| self.sockets.get_mut(&p.1)) {
            (o.end, o.shut_sending, o.shut_receiving, o.peer) = (true, true, true, None);
            if tells && (cut || !s.arrived.is_empty()) {
                o.error = Some("ECONNRESET".into());
            }
        }
    }

    /// The other end, if it is on this machine: of another's it isn't known here.
    fn other_here(&self, n: u32) -> Option<&Socket> {
        let s = &self.sockets[&n];
        let there = s.peer.and_then(|p| self.sockets.get(&p.1)).filter(|o| o.peer.is_some_and(|p| p.1 == n));
        there.filter(|o| Some(o.local) == s.remote && o.remote == Some(s.local))
    }

    fn holds_there(&self, n: u32) -> usize {
        self.other_here(n).map_or(holds(self.system), |o| o.holds(self.system))
    }

    /// How much more could arrive of what this end has sent.
    fn room_there(&self, n: u32) -> usize {
        self.holds_there(n).saturating_sub(self.other_here(n).map_or(0, |o| o.arrived.len()))
    }

    /// Nobody has the socket open any more. Simple: it doesn't wait, whatever the linger time: see [`Sockets::lingers`].
    /// `cut`: a thread was writing to it.
    pub fn close(&mut self, n: u32, now: i64, cut: bool) {
        if self.system.is_windows() {
            let room = self.room_there(n);
            let s = self.at(n);
            // What had no room at the other end is lost with a write that hadn't ended; and if there was something to
            // read, the connection with it. If all had got through the end comes first, and then a reset.
            if s.kind == Kind::Stream && s.state == State::Connected {
                let (unread, stuck) = (!s.arrived.is_empty(), s.way.bytes.len() > room);
                if cut {
                    s.way.cut(room);
                }
                // A reset that goes instead of the end.
                s.way.end &= !(unread && stuck);
                if unread && !stuck && s.options.get(&options::LINGER) != Some(&0) {
                    if !s.shut_sending {
                        s.ends();
                    }
                    (s.orphan, s.way.reset) = (true, true);
                    return;
                }
            }
        }
        let (holds, time) = (self.holds_there(n), if self.system.is_mac() { MAC_RESTS } else { RESTS });
        let s = self.at(n);
        match (s.kind, s.state) {
            (_, State::Listening) => {
                self.stops_listening(n);
                self.sockets.remove(&n);
            }
            (Kind::Path, _) => self.leaves(n, false),
            (Kind::Stream, State::Connected) => {
                s.orphan = true;
                if !s.arrived.is_empty() || s.options.get(&options::LINGER) == Some(&0) {
                    s.resets(holds);
                } else if !s.shut_sending {
                    s.ends();
                }
                let (rests, port) = (s.first && !s.way.reset, s.local.port);
                if rests {
                    self.resting.insert(port, now.saturating_add(time));
                }
                self.tidy(n);
            }
            (Kind::Stream, State::Over) if !s.way.is_empty() => s.orphan = true,
            _ => {
                self.sockets.remove(&n);
            }
        }
    }

    /// Whoever closed it has to wait, if a time is set for that. macOS takes the JDK's seconds for hundredths, in 16 bits,
    /// and doesn't let one wait who never does.
    pub fn lingers(&mut self, n: u32, waits: bool, now: i64) -> bool {
        const HUNDREDTH: i64 = 10_000_000;
        let system = self.system;
        let Some(s) = self.sockets.get_mut(&n).filter(|s| s.orphan && !s.way.reset && !s.way.is_empty()) else {
            return false;
        };
        let time = s.options.get(&options::LINGER).map_or(0, |v| match system {
            System::Linux => *v as i64 * 100 * HUNDREDTH,
            System::Mac if waits => *v as i16 as i64 * HUNDREDTH,
            System::Windows if waits => *v as i64 * 100 * HUNDREDTH,
            _ => 0,
        });
        s.lingers = (time > 0).then(|| now.saturating_add(time));
        s.lingers.is_some()
    }

    /// Such a close is over. On Windows what hasn't arrived by then is lost.
    pub fn has_lingered(&mut self, n: u32) {
        if self.system.is_windows() && self.sockets.get(&n).is_some_and(|s| s.orphan && !s.way.bytes.is_empty()) {
            // Not a byte more is sent, nor the end.
            self.at(n).way.end = false;
            self.at(n).resets(0);
        }
    }

    /// Windows refuses to close a connection that has a linger time, if nothing may wait and the end hasn't been sent.
    pub fn refuses_to_close(&self, n: u32) -> bool {
        self.system.is_windows()
            && self.sockets.get(&n).is_some_and(|s| {
                let lingers = s.options.get(&options::LINGER).is_some_and(|v| *v > 0);
                s.state == State::Connected && lingers && !s.shut_sending
            })
    }

    /// Nobody has it, and nothing of it is on its way: it is gone.
    fn tidy(&mut self, n: u32) {
        if self.sockets.get(&n).is_some_and(|s| s.orphan && s.way.is_empty() && s.came_to.is_none()) {
            self.sockets.remove(&n);
        }
    }

    /// Bytes to a connected socket: as many as there is room for.
    pub fn write(&mut self, n: u32, bytes: &[u8]) -> Outcome<usize> {
        let (system, is_windows) = (self.system, self.system.is_windows());
        let s = self.at(n);
        let sends = s.sends(system);
        if s.kind == Kind::Path {
            return self.write_by_path(n, bytes);
        }
        if s.error.is_some() && is_windows {
            // From now on who reads is told too.
            s.forgets_arrived();
            s.end = false;
        }
        if system.is_mac() && s.shut_sending {
            // It looks at this first, and who reads is still told of the error.
            return Err("EPIPE");
        }
        s.tells_on(system)?;
        match s.state {
            State::Connecting => return Ok(Err(Waits(0))),
            State::Connected if !s.shut_sending => {}
            State::New | State::Listening if is_windows => return Err("ENOTCONN"),
            _ => return Err(if is_windows { "ESHUTDOWN" } else { "EPIPE" }),
        }
        if is_windows {
            if s.way.bytes.len() >= sends {
                return Ok(Err(Waits(0)));
            }
            // It takes all, but a long piece keeps who waits until its rest is as short as what it keeps itself.
            s.way.bytes.extend(bytes);
            let waits = bytes.len() > sends && s.way.bytes.len() >= sends;
            return Ok(if waits { Err(Waits(bytes.len())) } else { Ok(bytes.len()) });
        }
        let fits = sends.saturating_sub(s.way.bytes.len()).min(bytes.len());
        s.way.bytes.extend(&bytes[..fits]);
        Ok(if fits < bytes.len() { Err(Waits(fits)) } else { Ok(fits) })
    }

    fn write_by_path(&mut self, n: u32, bytes: &[u8]) -> Outcome<usize> {
        let system = self.system;
        let s = self.at(n);
        let keeps = s.keeps(options::SENDS, system);
        let (state, shut, peer) = (s.state, s.shut_sending, s.peer);
        match state {
            State::New | State::Listening => return Err("ENOTCONN"),
            _ if system.is_windows() && peer.is_none() => return Err("ECONNABORTED"),
            _ if shut => return Err(if system.is_windows() { "ESHUTDOWN" } else { "EPIPE" }),
            _ => {}
        }
        let Some(o) = peer.and_then(|p| self.sockets.get_mut(&p.1)) else { return Err("EPIPE") };
        let mut done = 0;
        while done < bytes.len() {
            let costs = o.costs();
            if costs >= keeps {
                return Ok(Err(Waits(done)));
            }
            let most = match system {
                System::Linux => PIECE.min(keeps / 2 - 64),
                System::Mac => keeps - costs,
                System::Windows => usize::MAX,
            };
            let piece = most.min(bytes.len() - done);
            o.arrived.extend(&bytes[done..done + piece]);
            o.pieces.push_back((piece, if system == System::Linux { cost_by_path(piece) } else { piece }));
            done += piece;
        }
        Ok(Ok(done))
    }

    /// What there is, then the end; an error stands before the end of a socket with a path, and behind that of the
    /// others.
    pub fn read(&mut self, n: u32, max: usize) -> Outcome<Vec<u8>> {
        let system = self.system;
        let s = self.at(n);
        match s.state {
            State::New | State::Listening => return Err("ENOTCONN"),
            State::Connecting => return Ok(Err(Waits(0))),
            _ => {}
        }
        if max == 0 || s.readable(system) > 0 {
            return Ok(Ok(s.takes(max, system)));
        }
        if s.end && s.kind == Kind::Stream {
            return Ok(Ok(vec![]));
        }
        s.tells_on(system)?;
        let is_over = s.end || s.shut_receiving || s.state == State::Over;
        Ok(if is_over { Ok(vec![]) } else { Err(Waits(0)) })
    }

    /// A datagram to be sent: from whom to whom.
    pub fn send(&mut self, n: u32, to: Option<Address>, bytes: usize, now: i64) -> Result<(Address, Address), Error> {
        let (is_windows, is_mac) = (self.system.is_windows(), self.system.is_mac());
        let s = self.at(n);
        let Some(mut to) = to.or(s.remote) else { return Err("EDESTADDRREQ") };
        // On macOS one has to have room in the sender's own.
        let longest = match to.ip {
            Ip::Four(_) => LONGEST,
            Ip::Six(..) if is_mac && s.asked(options::SENDS).is_some() => MAC_LONGEST_SIX,
            Ip::Six(..) => LONGEST_SIX,
        };
        let most = s.asked(options::SENDS).filter(|_| is_mac).map_or(longest, |m| m.min(longest));
        if bytes > most {
            return Err("EMSGSIZE");
        }
        // On Windows only who receives hears of it.
        if !is_windows {
            s.tells()?;
        }
        if s.shut_sending {
            return Err("EPIPE");
        }
        if to.ip.is_any() {
            to.ip = to.ip.loopback();
        }
        if s.local.port == 0 {
            let ip = s.local.ip;
            let port = self.port(Kind::Datagram, ip, now)?;
            self.at(n).local.port = port;
        }
        let own = self.sockets[&n].local;
        let ip = match own.ip {
            ip if to.ip.is_group() && to.ip.is_four() && (ip.is_any() || ip.is_group()) => {
                Ip::Four(self.speaks_to_groups_as(&self.sockets[&n]))
            }
            ip if ip.is_group() => self.speaks_as(Kind::Datagram, Ip::default(), to.ip)?,
            ip => self.speaks_as(Kind::Datagram, ip, to.ip)?,
        };
        Ok((Address { ip, port: own.port }, to))
    }

    /// The oldest datagram, cut to what was asked for.
    pub fn receive(&mut self, n: u32, max: usize) -> Outcome<(Address, Vec<u8>)> {
        let s = self.at(n);
        s.tells()?;
        match s.datagrams.pop_front() {
            Some((from, mut bytes)) => {
                bytes.truncate(max);
                Ok(Ok((from, bytes)))
            }
            None if s.shut_receiving => Ok(Ok((Address::default(), vec![]))),
            None => Ok(Err(Waits(0))),
        }
    }

    /// Whose it is: of the sockets that it fits, the one that says the most about whom it speaks with, and of those the
    /// one that came last to its port.
    fn receiver(&self, from: Address, to: Address) -> Option<u32> {
        let fits = |s: &Socket| {
            let mine = s.kind == Kind::Datagram && s.local.port == to.port && s.local.ip.covers(to.ip);
            let theirs = s.remote.is_none_or(|r| r == from);
            (mine && theirs).then_some((s.remote.is_some(), !s.local.ip.is_any()))
        };
        let all = self.sockets.iter().filter_map(|(n, s)| Some((fits(s)?, *n)));
        all.max().map(|s| s.1)
    }

    /// A datagram arrives. False: nobody has that port.
    pub fn datagram(&mut self, from: Address, to: Address, bytes: Vec<u8>) -> bool {
        let Some(n) = self.receiver(from, to) else { return false };
        self.keeps_datagram(n, from, bytes);
        true
    }

    /// This socket gets it, if it has room.
    pub(crate) fn keeps_datagram(&mut self, n: u32, from: Address, bytes: Vec<u8>) {
        let (is_linux, is_windows, is_mac) =
            (self.system == System::Linux, self.system.is_windows(), self.system.is_mac());
        let cost: fn(usize) -> usize = match self.system {
            System::Linux => cost,
            System::Mac => |n| n + MAC_BESIDE,
            System::Windows => |n| if n == 0 { WINDOWS_EMPTY } else { n },
        };
        let system = self.system;
        let s = self.at(n);
        let most = s.keeps(options::RECEIVES, system);
        let kept: usize = s.datagrams.iter().map(|d| cost(d.1.len())).sum();
        // Too much: it is gone, and nobody is told.
        // Windows looks only at what is there already.
        let has_room = if is_windows { kept < most } else { kept + cost(bytes.len()) <= most };
        // On macOS many small ones fill the memory first. Only what is there already counts.
        let blocks = |d: &(Address, Vec<u8>)| match d.1.len() {
            0 => 2_048,
            1..=MAC_SMALL => 1_536,
            _ => 3_584,
        };
        let has_room = has_room && !(is_mac && s.datagrams.iter().map(blocks).sum::<usize>() >= 8 * most);
        if (s.datagrams.is_empty() && is_linux) || has_room {
            s.datagrams.push_back((from, bytes));
        }
    }

    /// The word comes back that nobody has the port that `from` sent to.
    pub fn unreachable(&mut self, from: Address, to: Address) {
        let sender = |s: &&mut Socket| s.kind == Kind::Datagram && s.local.port == from.port && s.remote == Some(to);
        let error = if self.system.is_windows() { "ECONNRESET" } else { "ECONNREFUSED" };
        if let Some(s) = self.sockets.values_mut().find(sender) {
            s.error = Some(error.into());
        }
    }

    pub fn pipe_reads(&mut self, n: u32, max: usize) -> Outcome<Vec<u8>> {
        let p = self.pipes.get_mut(&n).expect("open");
        if p.pages.is_empty() && max > 0 {
            return Ok(if p.writers == 0 { Ok(vec![]) } else { Err(Waits(0)) });
        }
        let mut out = Vec::new();
        while let Some(page) = p.pages.front_mut().filter(|_| out.len() < max) {
            let of = page.1.len().min(max - out.len());
            out.extend(page.1.drain(..of));
            page.0 += of;
            if page.1.is_empty() {
                p.pages.pop_front();
            }
        }
        Ok(Ok(out))
    }

    /// `again`: it has waited, and doesn't look any more whether the last page has room.
    pub fn pipe_writes(&mut self, n: u32, bytes: &[u8], again: bool) -> Outcome<usize> {
        let p = self.pipes.get_mut(&n).expect("open");
        if bytes.is_empty() {
            return Ok(Ok(0));
        }
        if p.readers == 0 {
            return Err("EPIPE");
        }
        let mut done = 0;
        if self.system.is_mac() {
            let room = MAC_PIPE - p.pages.iter().map(|p| p.1.len()).sum::<usize>();
            let fits = if bytes.len() <= MAC_WHOLE && room < bytes.len() { 0 } else { room.min(bytes.len()) };
            if fits > 0 {
                p.pages.push_back((0, bytes[..fits].iter().copied().collect()));
            }
            return Ok(if fits < bytes.len() { Err(Waits(fits)) } else { Ok(fits) });
        }
        let over = bytes.len() % PAGE;
        if let Some(last) = p.pages.back_mut().filter(|l| over > 0 && !again && l.0 + l.1.len() + over <= PAGE) {
            last.1.extend(&bytes[..over]);
            done = over;
        }
        while done < bytes.len() {
            if p.pages.len() >= PAGES {
                return Ok(Err(Waits(done)));
            }
            let of = PAGE.min(bytes.len() - done);
            p.pages.push_back((0, bytes[done..done + of].iter().copied().collect()));
            done += of;
        }
        Ok(Ok(done))
    }

    /// One open file less on one side of the pipe.
    pub fn pipe_closes(&mut self, n: u32, writes: bool) {
        let p = self.pipes.get_mut(&n).expect("open");
        *(if writes { &mut p.writers } else { &mut p.readers }) -= 1;
        if p.readers + p.writers == 0 {
            self.pipes.remove(&n);
        }
    }

    /// What `poll` says of a socket.
    pub fn socket_events(&self, n: u32) -> u32 {
        use events::*;
        let s = &self.sockets[&n];
        let mut out = if s.error.is_some() { ERROR } else { 0 };
        match (s.kind, s.state) {
            (_, State::Listening) => return if s.ready.is_empty() { 0 } else { IN },
            (Kind::Datagram, _) => {
                let is_in = !s.datagrams.is_empty() || s.shut_receiving;
                return out | OUT | if is_in { IN } else { 0 };
            }
            (_, State::Connecting) => return out,
            (_, State::New) if self.system != System::Linux => return out,
            (_, State::New) => return out | OUT | GONE,
            _ => {}
        }
        let shut = s.shut_receiving || s.end;
        if s.state == State::Over || (shut && s.shut_sending) {
            out |= GONE;
        }
        if shut || s.readable(self.system) > 0 {
            out |= IN;
        }
        let room = match s.kind {
            Kind::Path => {
                let keeps = s.keeps(options::SENDS, self.system);
                let used = s.peer.and_then(|p| self.sockets.get(&p.1)).map_or(0, |o| o.costs());
                match self.system {
                    System::Linux => used * 4 <= keeps,
                    System::Mac => used + MAC_ROOM.min(keeps) <= keeps,
                    System::Windows => used < keeps,
                }
            }
            _ => {
                let (used, sends) = (s.way.bytes.len(), s.sends(self.system));
                match self.system {
                    System::Linux => used * 3 <= sends * 2,
                    System::Mac => used + MAC_ROOM.min(sends) <= sends,
                    System::Windows => used < sends,
                }
            }
        };
        out | if s.shut_sending || room { OUT } else { 0 }
    }

    pub fn pipe_events(&self, n: u32, writes: bool) -> u32 {
        use events::*;
        let p = &self.pipes[&n];
        if writes {
            let room = match self.system {
                System::Linux | System::Windows => p.pages.len() < PAGES,
                System::Mac => p.pages.iter().map(|p| p.1.len()).sum::<usize>() + MAC_WHOLE <= MAC_PIPE,
            };
            (if room { OUT } else { 0 }) | if p.readers == 0 { ERROR } else { 0 }
        } else {
            (if p.pages.is_empty() { 0 } else { IN }) | if p.writers == 0 { GONE } else { 0 }
        }
    }

    /// How many bytes can be read from it now.
    pub fn left(&self, n: u32) -> Result<usize, Error> {
        let s = &self.sockets[&n];
        match (s.kind, s.state) {
            (_, State::Listening) => Err("EINVAL"),
            (Kind::Datagram, _) => Ok(s.datagrams.front().map_or(0, |d| d.1.len())),
            // On Linux up to an urgent byte that isn't to be read.
            _ if self.system == System::Linux && !s.reads_urgent() => Ok(s.mark.unwrap_or(s.arrived.len())),
            _ => Ok(s.arrived.len()),
        }
    }

    /// Whom a request for a connection to there comes to, on this machine.
    fn listener(&self, to: Address) -> Option<u32> {
        let fits = |s: &Socket| {
            let mine = s.kind == Kind::Stream && s.state == State::Listening && s.local.port == to.port;
            (mine && s.local.ip.covers(to.ip)).then_some(!s.local.ip.is_any())
        };
        let all = self.sockets.iter().filter_map(|(n, s)| Some((fits(s)?, std::cmp::Reverse(*n))));
        all.max().map(|s| s.1 .0)
    }

    pub(crate) fn has_listener(&self, to: Address) -> bool {
        self.listener(to).is_some()
    }

    /// Whether there is room for one more connection there, or nobody to have it. Windows says at once that there is
    /// none.
    pub fn takes_request(&self, to: Address) -> bool {
        self.system.is_windows() || self.listener(to).is_none_or(|l| !self.is_full(l))
    }

    /// The request arrives here: the number of this side's end, which the listener has once the greeting is there.
    /// None: nobody listens. It waits: there is no room.
    pub fn request(&mut self, from: Address, to: Address, peer: (u32, u32)) -> Result<Option<u32>, Waits> {
        let Some(l) = self.listener(to) else { return Ok(None) };
        if self.is_full(l) && self.system.is_windows() {
            return Ok(None);
        }
        if self.is_full(l) {
            return Err(Waits(0));
        }
        let (options, six) = (self.sockets[&l].options.clone(), self.sockets[&l].six);
        let n = self.socket(Kind::Stream);
        let s = self.at(n);
        (s.state, s.local, s.remote, s.peer) = (State::Connected, to, Some(from), Some(peer));
        (s.options, s.six, s.came_to) = (options, six, Some(l));
        Ok(Some(n))
    }

    /// Whether what stands next on its way to this end can arrive.
    pub fn lets_in(&self, n: u32, way: &Way) -> bool {
        // Who isn't there any more answers with a reset.
        let Some(s) = self.sockets.get(&n) else { return !way.is_empty() };
        if way.greeting {
            // On macOS and Windows there is a place for it since its request.
            let l = s.came_to.filter(|l| self.sockets.contains_key(l) && self.system == System::Linux);
            return l.is_none_or(|l| !self.is_full(l));
        }
        (way.end && way.bytes.is_empty())
            || (!way.bytes.is_empty() && (s.is_deaf(self.system) || s.arrived.len() < s.holds(self.system)))
    }

    /// How many more bytes this end would keep.
    pub fn room(&self, n: u32) -> usize {
        self.sockets.get(&n).map_or(0, |s| s.holds(self.system).saturating_sub(s.arrived.len()))
    }

    /// This arrives at that end. False: a reset goes back, as it isn't there.
    pub fn arrives(&mut self, n: u32, greeting: bool, bytes: Vec<u8>, urgent: &[usize], end: bool) -> bool {
        let system = self.system;
        let Some(s) = self.sockets.get_mut(&n) else { return false };
        if greeting {
            if let Some(l) = s.came_to {
                self.at(l).ready.push_back(n);
                if self.at(l).closing {
                    self.at(n).ends();
                }
            }
            return true;
        }
        if !bytes.is_empty() && s.is_deaf(system) {
            // To this end it is as if a reset had come, but macOS keeps no error of it.
            s.is_reset(system);
            s.error = s.error.take().filter(|_| !system.is_mac());
            s.way.reset = true;
            return true;
        }
        // Linux leaves an urgent byte among the others, and only the last one stays urgent. The others take it out, and
        // Windows doesn't even mark where it was.
        let is_out = system != System::Linux && !s.reads_urgent();
        for (i, b) in bytes.into_iter().enumerate() {
            let is_urgent = urgent.contains(&i);
            if is_urgent && !system.is_windows() {
                if s.mark == Some(0) && system == System::Linux && !s.reads_urgent() {
                    // Who reads had come to it.
                    s.arrived.pop_front();
                }
                s.mark = Some(s.arrived.len());
            }
            if !(is_urgent && is_out) {
                s.arrived.push_back(b);
            }
        }
        s.end |= end;
        true
    }

    /// The reset arrives at that end.
    pub fn reset(&mut self, n: u32) {
        let system = self.system;
        let Some(s) = self.sockets.get_mut(&n) else { return };
        s.is_reset(system);
        // It came to a listener that never had it.
        if s.came_to.is_some_and(|l| !self.sockets[&l].ready.contains(&n)) {
            self.sockets.remove(&n);
        }
        self.tidy(n);
    }

    /// The kernel has sent for long enough without an answer.
    pub fn gives_up(&mut self, n: u32, error: Error) {
        self.at(n).ends_with(error);
        self.tidy(n);
    }

    /// Something of its way has got through, or all.
    pub fn sent(&mut self, n: u32, now: i64) {
        self.at(n).since = now;
        self.tidy(n);
    }

    /// Whatever has something to tell is put on the list of who watches it. `now`: what an open file has to tell.
    pub fn notice(&mut self, now: impl Fn(&Sockets, u32) -> u32) {
        // One can watch another, so all are looked at before any changes.
        let has = |i: &Interest| now(self, i.open) & i.wants() != 0;
        let new = |w: &Watch| {
            w.interests.iter().filter(|i| !w.list.contains(&i.number) && has(i)).map(|i| i.number).collect()
        };
        let all: Vec<(u32, Vec<u32>)> = self.watches.iter().map(|(n, w)| (*n, new(w))).collect();
        for (n, new) in all {
            self.watches.get_mut(&n).expect("it was there").list.extend(new);
        }
    }

    /// What `epoll_wait` gives: number and events of each, at the most so many.
    pub fn watched(&mut self, n: u32, most: usize, now: impl Fn(&Sockets, u32) -> u32) -> Vec<(u32, u32)> {
        let mut w = std::mem::take(self.watches.get_mut(&n).expect("open"));
        let mut out = Vec::new();
        let mut again = Vec::new();
        while out.len() < most {
            let Some(number) = w.list.pop_front() else { break };
            let i = w.interests.iter_mut().find(|i| i.number == number).expect("it is taken off the list with that");
            let events = now(self, i.open) & i.wants();
            if events == 0 {
                continue;
            }
            out.push((number, events));
            if i.events & events::ONCE != 0 {
                i.events = events::ONCE;
            } else {
                again.push(number);
            }
        }
        w.list.extend(again);
        self.watches.insert(n, w);
        out
    }

    /// Would it give any?
    pub fn has_any(&self, n: u32, now: impl Fn(&Sockets, u32) -> u32) -> bool {
        self.watches[&n].interests.iter().any(|i| now(self, i.open) & i.wants() != 0)
    }

    /// Adds (1), takes away (2) or changes (3).
    pub fn watches(&mut self, n: u32, what: u32, number: u32, open: u32, events: u32) -> Result<(), Error> {
        let w = self.watches.get_mut(&n).ok_or("EINVAL")?;
        let at = w.interests.iter().position(|i| i.number == number && i.open == open);
        match (what, at) {
            (1, Some(_)) => return Err("EEXIST"),
            (1, None) => w.interests.push(Interest { number, open, events }),
            (2 | 3, None) => return Err("ENOENT"),
            (2, Some(i)) => {
                w.interests.remove(i);
                w.list.retain(|l| *l != number);
            }
            (3, Some(i)) => w.interests[i].events = events,
            _ => return Err("EINVAL"),
        }
        Ok(())
    }

    /// An open file is gone, and with it whoever waited for it.
    pub fn forgets(&mut self, open: u32) {
        self.queues.values_mut().for_each(|q| q.forgets(open));
        for w in self.watches.values_mut() {
            for i in w.interests.iter().filter(|i| i.open == open) {
                w.list.retain(|n| *n != i.number);
            }
            w.interests.retain(|i| i.open != open);
        }
    }
}

impl Interest {
    /// Errors are told unasked, unless it was told once and not asked again.
    fn wants(&self) -> u32 {
        if self.events & !(events::ONCE | events::EDGE) == 0 && self.events & events::ONCE != 0 {
            0
        } else {
            self.events | events::ERROR | events::GONE
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// How many writes of a length went in before there was no room, on Linux 6.18 (212,992 bytes).
    #[test]
    fn as_many_writes_fit_into_a_socket_with_a_path_as_into_a_real_one() {
        for (bytes, count) in [
            (1, 278),
            (192, 278),
            (193, 167),
            (705, 93),
            (1_729, 49),
            (3_777, 44),
            (5_000, 34),
            (7_872, 26),
            (7_873, 24),
            (10_000, 17),
            (14_000, 15),
            (17_000, 13),
            (28_000, 8),
            (36_000, 6),
        ] {
            assert_eq!(212_992_usize.div_ceil(cost_by_path(bytes)), count, "{bytes}");
        }
    }

    #[test]
    fn a_macs_pipe_takes_a_small_write_whole_or_not_at_all_and_a_part_of_a_large_one() {
        let mut s = Sockets { system: System::Mac, ..Sockets::default() };
        s.pipes.insert(1, Pipe { readers: 1, writers: 1, ..Pipe::default() });
        assert_eq!(s.pipe_writes(1, &[0; 65_000], false), Ok(Ok(65_000)));
        assert_eq!(s.pipe_events(1, true), events::OUT);
        assert_eq!(s.pipe_writes(1, &[0; 100], false), Ok(Ok(100)));
        // 436 bytes of room are left.
        assert_eq!(s.pipe_events(1, true), 0);
        assert_eq!(s.pipe_writes(1, &[0; 500], false), Ok(Err(Waits(0))));
        assert_eq!(s.pipe_writes(1, &[0; 600], false), Ok(Err(Waits(436))));
    }

    /// As many as real ones kept of a length: macOS 15 on Apple silicon, Windows 11
    /// and Server 2025.
    #[test]
    fn as_many_datagrams_wait_for_a_reader_as_on_a_real_mac_and_a_real_windows() {
        let kept = |system, room: Option<i32>, bytes: usize| {
            let mut s = Sockets { system, ..Sockets::default() };
            let n = s.socket(Kind::Datagram);
            if let Some(room) = room {
                s.at(n).options.insert(options::RECEIVES, room);
            }
            for _ in 0..10_000 {
                s.keeps_datagram(n, Address { ip: Ip::Four(1), port: 1 }, vec![0; bytes]);
            }
            s.sockets[&n].datagrams.len()
        };
        for (bytes, count) in [(50, 4_099), (1_000, 750), (9_000, 86)] {
            assert_eq!(kept(System::Mac, None, bytes), count, "{bytes}");
        }
        assert_eq!(kept(System::Mac, Some(8_192), 9_000), 0);
        assert_eq!(kept(System::Windows, Some(131_072), 0), 1_261);
        assert_eq!(kept(System::Windows, Some(8_192), 0), 79);
        assert_eq!(kept(System::Windows, Some(8_192), 9_000), 1);
    }

    #[test]
    fn on_a_mac_a_low_port_is_for_all_addresses_only() {
        let binds = |system, ip| {
            let mut s = Sockets { system, ip: 0x0a00_0001, ..Sockets::default() };
            let n = s.socket(Kind::Stream);
            s.bind(n, Address { ip: Ip::Four(ip), port: 80 }, 0)
        };
        assert_eq!(binds(System::Mac, 0x7f00_0001), Err("EACCES"));
        assert_eq!(binds(System::Mac, 0x0a00_0001), Err("EACCES"));
        assert_eq!(binds(System::Mac, 0), Ok(()));
        assert_eq!(binds(System::Linux, 0x7f00_0001), Ok(()));
    }
}
