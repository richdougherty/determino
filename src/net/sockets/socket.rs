//! One socket: what it is, its options, and what has arrived for it or waits to be sent.

use super::*;
use crate::disk::system::System;
use crate::disk::Error;
use crate::net::groups::Membership;
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, VecDeque};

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

    pub(super) fn cut(&mut self, to: usize) {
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
    /// Of each that came damaged and that nobody has looked at yet: how many of the good ones are to be read before it.
    pub damaged: Vec<u32>,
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
    pub(super) fn new(kind: Kind) -> Socket {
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
            damaged: vec![],
            groups: Vec::new(),
            pieces: VecDeque::new(),
            path: Vec::new(),
            remote_path: Vec::new(),
            file: None,
            waits_at: None,
        }
    }

    /// Not bound to one of the machine's addresses.
    pub(super) fn everywhere(&self, six: bool) -> Address {
        Address { ip: if six { Ip::ANY_SIX } else { Ip::default() }, port: 0 }
    }

    pub fn take_error(&mut self) -> Result<(), Error> {
        match self.error.take() {
            Some(e) => Err(TOLD.into_iter().find(|t| *t == e).expect("one of those")),
            None => Ok(()),
        }
    }

    /// The same for who reads and writes a stream. On Windows it is told each time.
    pub(super) fn tells_on(&mut self, system: System) -> Result<(), Error> {
        let error = self.error.clone();
        let told = self.take_error();
        if system.is_windows() {
            self.error = error;
        }
        told
    }

    pub(super) fn has(&self, option: u32) -> bool {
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

    pub fn is_listening(&self) -> bool {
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

    pub(super) fn asked(&self, option: u32) -> Option<usize> {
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
    pub(super) fn keeps(&self, option: u32, system: System) -> usize {
        self.asked(option).map(|v| if system == System::Linux { 2 * v } else { v }).unwrap_or(match system {
            System::Linux => KEEPS,
            System::Mac if self.kind == Kind::Path => MAC_PATH,
            System::Mac => MAC_KEEPS,
            System::Windows => WINDOWS_KEEPS,
        })
    }

    /// A reset has arrived. What had arrived before can still be read.
    pub(super) fn is_reset(&mut self, system: System) {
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

    pub(super) fn ends_with(&mut self, error: Error) {
        self.error = Some(error.into());
        self.state = State::Over;
        self.way = Way::default();
        (self.shut_sending, self.shut_receiving, self.refused) = (true, true, false);
    }

    /// It throws the connection away itself. What the other's kernel had room for may already be on its way.
    pub(super) fn resets(&mut self, holds: usize) {
        if self.state == State::Connected {
            self.way.cut(holds);
            self.way.reset = true;
        }
        self.state = State::Over;
        (self.shut_sending, self.shut_receiving) = (true, true);
    }

    pub(super) fn ends(&mut self) {
        (self.way.end, self.shut_sending, self.first) = (true, true, !self.end);
    }

    pub(super) fn costs(&self) -> usize {
        self.pieces.iter().map(|p| p.1).sum()
    }

    pub(super) fn forgets_arrived(&mut self) {
        self.arrived.clear();
        self.mark = None;
    }

    /// The program reads urgent bytes like all others.
    pub(super) fn reads_urgent(&self) -> bool {
        self.has(options::URGENT_INLINE)
    }

    /// Those that a read could take. A Linux leaves an urgent byte in its place, and it is skipped.
    pub(super) fn readable(&self, system: System) -> usize {
        let skips = system == System::Linux && self.mark == Some(0) && !self.reads_urgent();
        self.arrived.len() - skips as usize
    }

    pub(super) fn takes(&mut self, max: usize, system: System) -> Vec<u8> {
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
