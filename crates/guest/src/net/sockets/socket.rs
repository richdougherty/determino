//! One socket: what it is, its options, and what has arrived for it or waits to be sent.

use super::*;
use crate::disk::system::System;
use crate::disk::Error;
use crate::net::groups::Membership;
use crate::net::latency::Due;
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, VecDeque};

/// Options, by Linux's numbers: the level over the name.
pub mod options {
    /// The kind of service that datagrams ask for.
    pub const SERVICE: u32 = 1;
    pub const REUSE: u32 = 1 << 16 | 2;
    pub const ERROR: u32 = 1 << 16 | 4;
    pub const SENDS: u32 = 1 << 16 | 7;
    pub const RECEIVES: u32 = 1 << 16 | 8;
    pub const URGENT_INLINE: u32 = 1 << 16 | 10;
    /// An idle connection asks now and then whether the other end is there; after how many seconds, and how many between two.
    pub const KEEPS_ALIVE: u32 = 1 << 16 | 9;
    pub const ASKS_AFTER: u32 = 6 << 16 | 4;
    pub const ASKS_EVERY: u32 = 6 << 16 | 5;
    pub const LINGER: u32 = 1 << 16 | 13;
    /// How long a call waits for what it receives, and until it has sent: in milliseconds, 0 for as long as it takes.
    pub const RECEIVE_TIME: u32 = 1 << 16 | 20;
    pub const SEND_TIME: u32 = 1 << 16 | 21;
    /// The address of the machine's that datagrams to a group go out by.
    pub const GROUPS_BY: u32 = 32;
    /// How many routers may hand them on; 0: they stay on the machine.
    pub const GROUPS_HOPS: u32 = 33;
    /// Whether the machine that sends them gets them, too.
    pub const GROUPS_BACK: u32 = 34;
    /// Whether it hears the groups, too, that other sockets of the machine are in.
    pub const GROUPS_ALL: u32 = 49;
    /// The same of groups of IPv6, where Linux knows them apart: an interface by its number, and the others.
    pub const GROUPS_BY_SIX: u32 = 41 << 16 | 17;
    pub const GROUPS_HOPS_SIX: u32 = 41 << 16 | 18;
    pub const GROUPS_BACK_SIX: u32 = 41 << 16 | 19;
    pub const GROUPS_ALL_SIX: u32 = 41 << 16 | 29;
    pub const REUSE_PORT: u32 = 1 << 16 | 15;
    /// Linux's number of the kind of its addresses.
    pub const FAMILY: u32 = 1 << 16 | 39;
    /// IPv6's kind of service, as Windows has its number. There it can be set, and is 0 all the same.
    pub const WINDOWS_CLASS: u32 = 41 << 16 | 39;
    /// How often it asks whether the other end is there.
    pub const ASKED: u32 = 6 << 16 | 6;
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
    /// What has arrived, while no answer could come back: it still takes up room here, and is sent again.
    #[serde(default)]
    pub unanswered: usize,
    /// When the greeting, the bytes and the end can arrive, and when the reset can.
    pub due: Due,
    pub reset_due: Option<i64>,
}

impl Way {
    pub fn is_empty(&self) -> bool {
        !self.greeting && self.bytes.is_empty() && !self.end && !self.reset
    }

    /// The other end has all of it, and has said so.
    pub fn is_answered(&self) -> bool {
        self.is_empty() && self.unanswered == 0
    }

    /// Bytes that the kernel keeps for it.
    pub fn kept(&self) -> usize {
        self.bytes.len() + self.unanswered
    }

    /// How many things are in it, but for the reset: the greeting, each byte, the end.
    pub fn length(&self) -> usize {
        self.greeting as usize + self.bytes.len() + self.end as usize
    }

    /// The first bytes, as many at the most, and which of them are urgent.
    pub fn takes(&mut self, most: usize) -> (Vec<u8>, Vec<usize>) {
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
    /// A connect took the port by itself. Where the system has it so, other connections can have the same port, to other places.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub by_connect: bool,
    /// A connection failed, and it asked for no other since: the port that it had then. Only its name still tells of it.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub port_of_failure: Option<u16>,
    /// Who was bound later has a higher one.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub turn: u32,
    pub remote: Option<Address>,
    /// Of a datagram socket that speaks with one alone: as whom it spoke before that. Windows gives it that back.
    pub spoke_as: Ip,
    /// The other end: its machine and number. By a path both are on one machine, and none is told.
    pub peer: Option<(u32, u32)>,
    pub options: BTreeMap<u32, i32>,
    pub arrived: VecDeque<u8>,
    /// Where in it the last urgent byte is, or on macOS was. No read goes across that.
    pub mark: Option<usize>,
    /// A program has asked for that byte alone and has it.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub gave_urgent: bool,
    /// All of the other end's has arrived.
    pub end: bool,
    pub way: Way,
    /// The other end isn't there any more, and a reset is on its way from where it was.
    pub refused: bool,
    /// When that reset can arrive, on this machine's monotonic clock. None: at once.
    pub refused_due: Option<i64>,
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
    /// Of one with a path: the process that had the other end when they met; of a listener the one that made it that.
    pub partner: Option<u32>,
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

fn is_zero(n: &u32) -> bool {
    *n == 0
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
            by_connect: false,
            port_of_failure: None,
            turn: 0,
            remote: None,
            spoke_as: Ip::default(),
            peer: None,
            options: BTreeMap::new(),
            arrived: VecDeque::new(),
            mark: None,
            gave_urgent: false,
            end: false,
            way: Way::default(),
            refused: false,
            refused_due: None,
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
            partner: None,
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

    /// The same for who reads and writes a stream: there it may be told each time.
    pub(super) fn tells_on(&mut self, system: System) -> Result<(), Error> {
        let error = self.error.clone();
        let told = self.take_error();
        if rules(system).keeps_error {
            self.error = error;
        }
        told
    }

    /// Its own address, as the system tells it.
    pub fn name(&self) -> Address {
        match self.port_of_failure {
            Some(port) if self.local.port == 0 => Address { port, ..self.local },
            _ => self.local,
        }
    }

    /// No address of IPv6 is one for a socket of IPv4.
    pub(super) fn knows(&self, ip: Ip) -> Result<(), Error> {
        if self.six || ip.is_four() {
            Ok(())
        } else {
            Err("EAFNOSUPPORT")
        }
    }

    pub(in crate::net) fn has(&self, option: u32) -> bool {
        self.options.get(&option).is_some_and(|v| *v != 0)
    }

    /// What arrives from now on is answered with a reset.
    pub fn is_deaf(&self, system: System) -> bool {
        self.orphan || (self.shut_receiving && (self.shut_sending || rules(system).deaf_once_shut))
    }

    /// The other end's address, as text.
    pub fn other(&self) -> String {
        self.remote.map_or("nobody".into(), |r| r.to_string())
    }

    pub fn is_listening(&self) -> bool {
        self.state == State::Listening
    }

    /// What it is by its making, as Linux tells it (SO_TYPE, SO_ACCEPTCONN, SO_PROTOCOL, SO_DOMAIN): nobody sets that.
    pub fn nature(&self, option: u32) -> Option<i32> {
        let (kind, protocol) = match self.kind {
            Kind::Stream => (1, 6),
            Kind::Datagram => (2, 17),
            Kind::Path => (1, 0),
        };
        Some(match (option >> 16, option & 0xffff) {
            (1, 3) => kind,
            (1, 30) => self.is_listening() as i32,
            (1, 38) => protocol,
            (1, 39) if self.kind == Kind::Path => 1,
            (1, 39) => {
                if self.six {
                    10
                } else {
                    2
                }
            }
            _ => return None,
        })
    }

    /// What an option is: as it was set, or as Linux 6.18 or macOS 26 has it. None: there is none of this number.
    pub fn option(&self, option: u32, system: System) -> Option<i32> {
        if let Some(v) = self.options.get(&option) {
            // Of what Linux counts twice Java takes the half again.
            let is_room = matches!(option, options::SENDS | options::RECEIVES);
            return Some(if is_room { v.saturating_mul(rules(system).asked_times as i32) } else { *v });
        }
        if let Some(own) = (rules(system).option)(self, option) {
            return Some(own);
        }
        let is_stream = self.kind == Kind::Stream;
        if let Some(v) = self.nature(option).filter(|_| system == System::Linux) {
            return Some(v);
        }
        Some(match (option >> 16, option & 0xffff) {
            (1, 7) if is_stream && self.state != State::New => 3_939_840,
            (1, 7) if is_stream => 16_384,
            (1, 8) if is_stream => 131_072,
            (1, 7 | 8) => rules(system).datagrams as i32,
            // How it lingers, whether it keeps asking, reads urgent bytes, addresses, broadcasts, which queue it came from.
            (1, 13) => -1,
            (1, 2 | 6 | 9 | 10 | 15 | 56) => 0,
            // How long a receive and a send wait, in milliseconds.
            (1, 20 | 21) if system == System::Linux => 0,
            // Whether it is looked into, goes past routers, and tells who wrote; and how many bytes make it ready.
            (1, 1 | 5 | 16) if system == System::Linux => 0,
            (1, 18 | 19) if system == System::Linux => 1,
            // Of IP: the kind of service, hops and loops of a group, whether it may be cut.
            (0, 1) => 0,
            (0, 33 | 34) => 1,
            (0, 10 | 32) => 0,
            // On Linux itself it is 1, and the JDK makes it 0 at once.
            (0, 49) if system == System::Linux => 0,
            // Of IPv6, on Linux: hops; the way out, the hops and the loops of a group; whether it is for that alone; the kind of
            // service.
            (0, 2) if system == System::Linux => 64,
            (41, 16) if self.six && system == System::Linux => 64,
            (41, 17 | 26 | 29 | 67) if self.six && system == System::Linux => 0,
            // Whether who reads is told the kind of service, and which address a datagram went to.
            (41, 49 | 66) if self.six && system == System::Linux => 0,
            (0, 13) if system == System::Linux => 0,
            // How long what is sent may wait for its answer.
            (6, 18) if is_stream && system == System::Linux => 0,
            (41, 18 | 19) if self.six && system == System::Linux => 1,
            // Of TCP: small writes at once, when and how often it asks whether the other is there, quick answers.
            (6, 1) if is_stream => 0,
            (6, 4) if is_stream => 7_200,
            (6, 5) if is_stream => 75,
            (6, 6) if is_stream => 9,
            (6, 12) if is_stream => 1,
            _ => return None,
        })
    }

    /// It asks for itself whether the other end is there: after so many nanoseconds without a word, and how long it then
    /// waits for an answer to any of its questions.
    pub fn keeps_alive(&self, system: System) -> Option<(i64, i64)> {
        let is_on = self.kind == Kind::Stream && self.options.get(&options::KEEPS_ALIVE).is_some_and(|v| *v != 0);
        let is_idle = self.state == State::Connected && self.way.is_answered();
        if !is_on || !is_idle {
            return None;
        }
        let [after, every, times] = [options::ASKS_AFTER, options::ASKS_EVERY, options::ASKED]
            .map(|o| i64::from(self.option(o, system).unwrap_or(0)));
        Some((after * 1_000_000_000, every * times * 1_000_000_000))
    }

    /// An option is set, to what the system makes of it.
    pub fn set_option(&mut self, option: u32, value: i32, system: System) -> Result<(), Error> {
        let Some(value) = (rules(system).sets)(self, option, value)? else { return Ok(()) };
        self.options.insert(option, value);
        if rules(system).reuse_sets_port && self.kind == Kind::Datagram && option == options::REUSE {
            self.options.insert(options::REUSE_PORT, value);
        }
        Ok(())
    }

    /// The urgent byte alone, which stays in its place: only Linux has it there, and gives it once.
    pub fn takes_urgent(&mut self, peeks: bool) -> Outcome<u8> {
        let found = self.mark.filter(|_| !self.reads_urgent() && !self.gave_urgent).ok_or("EINVAL")?;
        self.gave_urgent = !peeks;
        Ok(Ok(self.arrived[found]))
    }

    pub(super) fn asked(&self, option: u32) -> Option<usize> {
        // Of nothing at all nothing would ever move: a socket of Windows without a buffer sends all the same.
        self.options.get(&option).map(|v| (*v).max(1) as usize)
    }

    /// How much a TCP socket keeps that hasn't arrived. Simple: what the program asked for; a Linux was seen to keep up to
    /// twice that, by the lengths of the pieces.
    pub fn sends(&self, system: System) -> usize {
        self.asked(options::SENDS).unwrap_or(rules(system).stream_sends)
    }

    /// How much it keeps that nobody has read. The same is simple here.
    pub fn holds(&self, system: System) -> usize {
        self.asked(options::RECEIVES).unwrap_or_else(|| holds(system))
    }

    /// The same of a socket with a path that sends, as `costs` counts it; and of datagrams that nobody has read.
    pub(super) fn keeps(&self, option: u32, system: System) -> usize {
        let rules = rules(system);
        let own = if self.kind == Kind::Path { rules.by_path } else { rules.datagrams };
        self.asked(option).map_or(own, |v| rules.asked_times * v)
    }

    pub(super) fn ends_with(&mut self, error: Error) {
        self.error = Some(error.into());
        self.state = State::Over;
        self.way = Way::default();
        (self.shut_sending, self.shut_receiving) = (true, true);
        (self.refused, self.refused_due) = (false, None);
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

    /// Nothing is left of a connection that failed: it can ask for another.
    pub(super) fn is_new_again(&mut self) {
        let local = if self.bound { Address { ip: self.spoke_as, ..self.local } } else { self.everywhere(self.six) };
        self.port_of_failure = Some(self.local.port);
        (self.state, self.local, self.remote) = (State::New, local, None);
        (self.shut_sending, self.shut_receiving) = (false, false);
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

    /// Those that a read could take. An urgent byte that was left in its place is skipped.
    pub(super) fn readable(&self, system: System) -> usize {
        let skips = rules(system).urgent == Urgent::Stays && self.mark == Some(0) && !self.reads_urgent();
        self.arrived.len() - skips as usize
    }

    pub(super) fn takes(&mut self, max: usize, system: System) -> Vec<u8> {
        if max > 0 && self.mark == Some(0) {
            if rules(system).urgent == Urgent::Stays && !self.reads_urgent() {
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
