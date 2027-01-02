//! What a kernel has beside files: TCP and UDP sockets, sockets with a path, pipes, counters (Linux's `eventfd`), and
//! what waits for many of these at once (its `epoll`; macOS's is in `kqueue.rs`).
//!
//! Each end of a connection knows only itself. What it has sent and the other hasn't got yet stays with it, and
//! arrives in steps of its own (`Step::Arrive`), on one machine too; so does a reset, which
//! stands behind nothing. Only sockets with a path and pipes hand over at once. Simple: nothing that was sent is resent,
//! but only late; a call is one step, or one each time it finds room.

mod changes;
mod completions;
mod epoll;
mod kqueue;
mod limits;
mod pipes;
mod reports;
mod rules;
mod socket;
#[cfg(test)]
mod tests;

pub use crate::guest::calls::{events, Address, Kind};
pub use changes::HEAD;
pub use changes::{happens, Changes, Event, Watched};
pub use completions::{Act, Begun, Completion, Port};
pub use epoll::{Interest, Watch};
pub use kqueue::{Entry, Queue};
pub use limits::{holds, LONGEST, REPEATS};
pub use pipes::Pipe;
pub use reports::Reports;
pub use socket::{options, Socket, State, Way};

use crate::disk::system::System;
use crate::disk::{Error, Node};
use determino_base::ip::{Ip, NEAR};
use limits::*;
use rules::{rules, Asks, Rules, Speaks, Urgent};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

/// A TCP connection that this side ended first: for a while its port isn't as free as others (`TIME_WAIT`).
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Rest {
    pub until: i64,
    /// When it began.
    #[serde(default)]
    pub since: i64,
    /// Its socket had `SO_REUSEADDR`.
    pub reuse: bool,
    pub local: Ip,
    pub remote: Option<Address>,
}

/// All of a machine's.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Sockets {
    pub system: System,
    /// The machine's own, beside 127.0.0.1.
    pub ip: u32,
    /// It has IPv6 too: `::1` for itself, and [`Sockets::six`]. Simple: no link-local addresses.
    pub ipv6: bool,
    /// It speaks with the host, which knows by itself what can be reached from where.
    pub uses_host: bool,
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
    /// TCP ports at rest, with the connections that they had, the oldest first.
    pub resting: BTreeMap<u16, VecDeque<Rest>>,
    /// When each of these is over, and its port, in the order in which they began.
    #[serde(default, skip_serializing_if = "VecDeque::is_empty")]
    pub rests_end: VecDeque<(i64, u16)>,
    /// The next number for one of these: none is used twice.
    next: u32,
    /// The port that is given out next if it's free. Linux takes one at random.
    pub next_port: u16,
    /// Those that reset a connection in this step whose other end isn't on this machine: how much that had room for is
    /// known only to who knows both machines, and is asked for with the same step.
    #[serde(default, skip)]
    pub reset_to_elsewhere: Vec<u32>,
}

impl Default for Sockets {
    fn default() -> Sockets {
        Sockets {
            system: System::Linux,
            ip: 10 << 24 | 1,
            ipv6: false,
            uses_host: false,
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
            rests_end: VecDeque::new(),
            next: 0,
            next_port: System::Linux.ports().0,
            reset_to_elsewhere: Vec::new(),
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

impl Sockets {
    fn rules(&self) -> &'static Rules {
        rules(self.system)
    }

    /// The machine starts again: nothing is open, and no number comes twice, as another machine may know it.
    pub fn restart(&self) -> Sockets {
        let (system, ip, ipv6, next, next_port) = (self.system, self.ip, self.ipv6, self.next, self.next_port);
        Sockets { system, ip, ipv6, next, next_port, ..Sockets::default() }
    }

    /// How long a request for a connection is sent again.
    pub fn request_time(&self) -> i64 {
        self.rules().request_time
    }

    /// This one came to a listener that hasn't heard yet that it is there: how long the kernel sends its answer again.
    pub fn answer_time(&self, s: &Socket) -> Option<i64> {
        let waits = self.has_come(s)?;
        waits.then_some(self.rules().answer_time)
    }

    fn has_come(&self, s: &Socket) -> Option<bool> {
        let listener = self.sockets.get(&s.came_to?).filter(|_| s.kind == Kind::Stream)?;
        Some(!listener.ready.iter().any(|n| std::ptr::eq(&self.sockets[n], s)))
    }

    /// Is this listener full, for one more connection?
    fn is_full(&self, l: u32) -> bool {
        let listener = &self.sockets[&l];
        if self.rules().counts_coming {
            let there = self.sockets.values().filter(|s| s.came_to == Some(l)).count();
            there as u32 >= listener.backlog
        } else {
            listener.ready.len() as u32 > listener.backlog
        }
    }

    fn number(&mut self) -> u32 {
        self.next = self.next.checked_add(1).expect("more than 4 billion sockets in one run");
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
    pub fn rename(&mut self) -> u32 {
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

    /// The machine's address of IPv6 that others know, if it has one: `fd00::1` beside 10.0.0.1.
    pub fn six(&self) -> Option<Ip> {
        self.ipv6.then_some(Ip::Six(NEAR, (self.ip & 0xff_ffff) as u64))
    }

    /// It has this address, which others can reach.
    pub fn is_known_as(&self, ip: Ip) -> bool {
        ip == Ip::Four(self.ip) || self.six() == Some(ip)
    }

    fn is_own(&self, ip: Ip) -> bool {
        (self.is_itself(ip) && (self.ipv6 || ip.is_four())) || self.is_known_as(ip)
    }

    /// One of the addresses by which a machine speaks to itself.
    pub fn is_itself(&self, ip: Ip) -> bool {
        ip == ip.loopback() || (ip.is_loopback() && !self.rules().has_one_loopback)
    }

    /// It has this address: a real one is bound there.
    pub fn set_bound(&mut self, n: u32, a: Address, chose_port: bool) {
        let turn = self.next_turn();
        let s = self.at(n);
        (s.local, s.bound, s.chose_port, s.turn) = (a, true, chose_port, turn);
    }

    /// The last of a connection's three greetings is there.
    pub fn greets(&mut self, n: u32) {
        self.deliver(n, true, vec![], &[], false);
    }

    /// Whether a socket of this kind could have the address, beside the others.
    fn is_free(&self, kind: Kind, a: Address, reuse: bool, reuse_port: bool, now: i64) -> bool {
        let (rules, asks) = (self.rules(), Asks { ip: a.ip, reuse, reuse_port });
        let rests = kind == Kind::Stream && self.rests(a.port, now).any(|r| (rules.rest_keeps_port)(r.reuse, reuse));
        let keeps = |s: &Socket| s.kind == kind && s.local.port == a.port && (rules.keeps_port)(s, &asks);
        !rests && !self.sockets.values().any(keeps)
    }

    /// The connections that this port rests from.
    fn rests(&self, port: u16, now: i64) -> impl Iterator<Item = &Rest> {
        self.resting.get(&port).into_iter().flatten().filter(move |r| r.until > now)
    }

    /// One that nobody has, and that doesn't rest.
    fn port(&mut self, kind: Kind, ip: Ip, now: i64) -> Result<u16, Error> {
        let (first, last) = self.system.ports();
        for _ in first..=last {
            let port = self.next_port;
            self.next_port = if port == last { first } else { port + 1 };
            let rests = kind == Kind::Stream && self.rests(port, now).next().is_some();
            if !rests && self.is_free(kind, Address { ip, port }, false, false, now) {
                return Ok(port);
            }
        }
        Err("EADDRINUSE")
    }

    /// A port for a stream socket that connects without one, where connections to different places can have the same port:
    /// one that no socket has by a call for it, that no connection from this address to that place has, and that rests from
    /// none such; or, between two loopback addresses, has rested from it for `again_after`.
    fn port_to_connect(&mut self, ip: Ip, to: Address, again_after: i64, now: i64) -> Result<u16, Error> {
        let (first, last) = self.system.ports();
        let is_same = |local: Ip, remote: Option<Address>| local == ip && remote == Some(to);
        let is_soon = |r: &Rest| !(ip.is_loopback() && to.ip.is_loopback() && now - r.since >= again_after);
        // Those that some socket keeps from it, found once: there may be as many sockets as ports.
        let mut kept = vec![false; (last - first) as usize + 1];
        let keeps = |s: &&Socket| s.kind == Kind::Stream && (!s.by_connect || is_same(s.local.ip, s.remote));
        for s in self.sockets.values().filter(keeps).filter(|s| (first..=last).contains(&s.local.port)) {
            kept[(s.local.port - first) as usize] = true;
        }
        for _ in first..=last {
            let port = self.next_port;
            self.next_port = if port == last { first } else { port + 1 };
            let rests = self.rests(port, now).any(|r| is_same(r.local, r.remote) && is_soon(r));
            if !rests && !kept[(port - first) as usize] {
                return Ok(port);
            }
        }
        Err(self.rules().no_port_to_connect)
    }

    pub fn bind(&mut self, n: u32, mut a: Address, now: i64) -> Result<(), Error> {
        let s = self.at(n);
        let (kind, reuse, reuse_port) = (s.kind, s.has(options::REUSE), s.has(options::REUSE_PORT));
        if s.state != State::New || s.local.port != 0 || kind == Kind::Path {
            return Err("EINVAL");
        }
        s.knows(a.ip)?;
        let to_group = (self.rules().binds_to_group)(kind, a.ip)?;
        if !a.ip.is_any() && !self.is_own(a.ip) && !to_group {
            return Err("EADDRNOTAVAIL");
        }
        if self.rules().low_ports_everywhere_only && !a.ip.is_any() && (1..1_024).contains(&a.port) {
            return Err("EACCES");
        }
        let chose_port = a.port != 0;
        if !chose_port {
            a.port = self.port(kind, a.ip, now)?;
        } else if !self.is_free(kind, a, reuse, reuse_port, now) {
            return Err("EADDRINUSE");
        }
        let turn = self.next_turn();
        let s = self.at(n);
        (s.local, s.bound, s.chose_port, s.turn) = (a, true, chose_port, turn);
        Ok(())
    }

    pub fn listen(&mut self, n: u32, backlog: u32, now: i64) -> Result<(), Error> {
        let rules = self.rules();
        let s = self.at(n);
        let backlog = backlog.min(rules.most_ready);
        match (s.kind, s.state) {
            (Kind::Datagram, _) => return Err("EOPNOTSUPP"),
            (_, State::Listening) => s.backlog = backlog,
            // Whatever it was bound to since.
            (Kind::Stream, State::New) if s.port_of_failure.is_some() => return Err("EINVAL"),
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
        let (a, reuse) = (s.local, s.has(options::REUSE_PORT));
        let other = |(m, s): (&u32, &Socket)| {
            let meets = s.local.ip.meets(a.ip);
            let is_there = *m != n && s.kind == Kind::Stream && s.state == State::Listening;
            is_there && s.local.port == a.port && meets && !(reuse && s.has(options::REUSE_PORT))
        };
        if rules.refuses_second_listener && a.port != 0 && self.sockets.iter().any(other) {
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
            return Err(self.rules().no_stream_to_group);
        }
        if self.uses_host {
            return Ok(if own.is_any() && to.is_loopback() {
                to.loopback()
            } else if own.is_any() {
                Ip::Four(self.ip)
            } else {
                own
            });
        }
        let has_way = to.is_four() || to.is_loopback() || (self.ipv6 && to.is_near());
        let is_other = !own.is_any() && own.is_four() != to.is_four();
        if let Some(error) = (self.rules().no_way)(&Speaks { is_stream, own, to, has_way, is_other }) {
            return Err(error);
        }
        Ok(match own {
            _ if !own.is_any() => own,
            _ if to.is_loopback() => to.loopback(),
            determino_base::ip::Ip::Four(_) | determino_base::ip::Ip::Six(..) => {
                self.six().filter(|_| !to.is_four()).unwrap_or(Ip::Four(self.ip))
            }
        })
    }

    /// The request goes out; the call waits for what comes of it. Of a datagram socket: whom it speaks with.
    pub fn connect(&mut self, n: u32, to: Option<Address>, now: i64) -> Outcome<()> {
        let rules = self.rules();
        let s = self.at(n);
        let Some(mut to) = to else {
            if s.kind != Kind::Datagram {
                return Err("EINVAL");
            }
            let was = s.remote.take();
            (rules.forgets_remote)(s, was.is_some());
            return Ok(Ok(()));
        };
        match s.state {
            State::Connecting => return Err("EALREADY"),
            State::Connected => return Err("EISCONN"),
            State::Listening => return Err("EISCONN"),
            State::Over => return Err(self.failed(n)),
            State::New => {}
        }
        if let Err(e) = s.knows(to.ip) {
            if s.kind == Kind::Datagram {
                self.has_port(n, now)?;
            }
            return Err(e);
        }
        if to.ip.is_any() && rules.refuses_any || to.port == 0 && rules.refuses_port_0 {
            return Err("EADDRNOTAVAIL");
        } else if to.ip.is_any() {
            to.ip = to.ip.loopback();
        }
        let (kind, local) = (s.kind, s.local);
        let ip = match self.speaks_as(kind, local.ip, to.ip) {
            Ok(ip) => ip,
            // For an IPv4 socket with an address of its own it says so at once all the same.
            Err(e) if rules.says_no_way_later && kind == Kind::Stream && (local.ip.is_any() || !local.ip.is_four()) => {
                self.at(n).ends_with(e);
                return Ok(Err(Waits(0)));
            }
            Err(e) => return Err(e),
        };
        let port = match (local.port, kind, rules.connect_shares_ports) {
            (0, Kind::Stream, Some(again_after)) => {
                let port = self.port_to_connect(ip, to, again_after, now)?;
                self.at(n).by_connect = true;
                port
            }
            (0, ..) => self.port(kind, ip, now)?,
            (port, ..) => port,
        };
        if kind == Kind::Stream && rules.rest_keeps_pair {
            let same = |r: &Rest| r.local == ip && r.remote == Some(to);
            if self.rests(port, now).any(same) {
                return Err("EADDRINUSE");
            }
        }
        let s = self.at(n);
        if s.remote.is_none() {
            s.spoke_as = s.local.ip;
        }
        (s.local, s.remote) = (Address { ip, port }, Some(to));
        if kind == Kind::Datagram {
            return Ok(Ok(()));
        }
        (s.state, s.since, s.port_of_failure) = (State::Connecting, now, None);
        Ok(Err(Waits(0)))
    }

    /// What has become of the request.
    pub fn connected(&mut self, n: u32) -> Outcome<()> {
        let s = self.at(n);
        match s.state {
            State::Connecting => Ok(Err(Waits(0))),
            State::Connected => Ok(Ok(())),
            State::New | State::Listening | State::Over => Err(self.failed(n)),
        }
    }

    fn next_turn(&self) -> u32 {
        1 + self.sockets.values().map(|s| s.turn).max().unwrap_or(0)
    }

    /// What is told of a connection that isn't there.
    fn failed(&mut self, n: u32) -> Error {
        let again = self.rules().connects_again;
        let s = self.at(n);
        // It was there once.
        if again && s.peer.is_some() {
            return "EISCONN";
        }
        let told = s.take_error().err().unwrap_or("ECONNABORTED");
        if again && s.state == State::Over {
            s.is_new_again();
        }
        told
    }

    pub fn has_room_by_path(&self, s: &Socket) -> bool {
        s.peer.and_then(|p| self.sockets.get(&p.1)).is_none_or(|o| o.costs() < s.keeps(options::SENDS, self.system))
    }

    fn listener_by_path(&self, file: u32) -> Option<u32> {
        let there = |s: &Socket| s.kind == Kind::Path && s.file == Some(file) && s.is_listening();
        self.sockets.iter().find(|s| there(s.1)).map(|s| *s.0)
    }

    /// Is there room for one more connection, or nobody to have it?
    pub fn lets_in_by_path(&self, file: u32) -> bool {
        self.listener_by_path(file).is_none_or(|l| !self.is_full(l))
    }

    /// Two of this process that are connected with each other.
    pub fn pair(&mut self, process: u32) -> (u32, u32) {
        let (a, b) = (self.socket(Kind::Path), self.socket(Kind::Path));
        for (n, other) in [(a, b), (b, a)] {
            let s = self.at(n);
            (s.state, s.peer, s.partner) = (State::Connected, Some((HERE, other)), Some(process));
        }
        (a, b)
    }

    /// The file that has this path is known. Both ends are connected at once, before anybody accepts.
    pub fn connect_by_path(&mut self, n: u32, file: u32, process: u32) -> Outcome<()> {
        match self.at(n).state {
            State::New => {}
            State::Listening | State::Connecting | State::Connected | State::Over => return Err("EISCONN"),
        }
        let l = self.listener_by_path(file).ok_or("ECONNREFUSED")?;
        if self.is_full(l) {
            if self.rules().refuses_when_full_by_path {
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
        (s.state, s.path, s.peer, s.came_to) = (State::Connected, path.clone(), Some((HERE, n)), Some(l));
        s.remote_path = theirs;
        s.partner = Some(process);
        let partner = self.at(l).partner;
        let s = self.at(n);
        (s.state, s.peer, s.partner) = (State::Connected, Some((HERE, other)), partner);
        s.remote_path = path;
        self.at(l).ready.push_back(other);
        Ok(Ok(()))
    }

    pub fn accept(&mut self, n: u32) -> Outcome<u32> {
        let s = self.at(n);
        if s.kind == Kind::Datagram {
            return Err("EOPNOTSUPP");
        } else if s.state != State::Listening {
            return Err("EINVAL");
        }
        let Some(new) = s.ready.pop_front() else { return Ok(Err(Waits(0))) };
        self.at(new).came_to = None;
        Ok(Ok(new))
    }

    pub fn shutdown(&mut self, n: u32, receiving: bool, sending: bool) -> Result<(), Error> {
        let (again, though) = (self.rules().connects_again, self.rules().shuts_though_unconnected);
        let s = self.at(n);
        match (s.kind, s.state) {
            (_, State::Listening) => {
                if receiving {
                    self.stops_listening(n);
                }
                return Ok(());
            }
            // For whichever side: who waits for the connection hears of it.
            (Kind::Stream, State::Connecting) if again => {
                s.ends_with("ECONNRESET");
                s.is_new_again();
                return Ok(());
            }
            (Kind::Datagram, _) if s.remote.is_some() => {}
            (Kind::Datagram, _) if though => {
                s.shut_sending |= sending;
                s.shut_receiving |= receiving;
                return Err("ENOTCONN");
            }
            (_, State::Connected) => {}
            _ => return Err("ENOTCONN"),
        }
        if s.kind == Kind::Stream && sending && !s.shut_sending {
            s.ends();
        }
        s.shut_sending |= sending;
        s.shut_receiving |= receiving;
        if s.kind == Kind::Path {
            let (peer, tells) = (s.peer, self.rules().shuts_other_by_path);
            if let Some(o) = peer.and_then(|p| self.sockets.get_mut(&p.1)) {
                o.end |= sending;
                o.shut_receiving |= sending;
                o.shut_sending |= receiving && tells;
            }
        }
        Ok(())
    }

    /// Is it one whose close is done in two steps?
    pub fn can_close_in_two(&self, n: u32) -> bool {
        let s = &self.sockets[&n];
        let is_listener = s.kind == Kind::Stream && s.state == State::Listening;
        self.rules().closes_listener_in_two && is_listener && !s.closing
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
            let room = self.room_there(c);
            let s = self.at(c);
            s.came_to = None;
            if s.kind == Kind::Path {
                self.leaves(c, true);
            } else {
                s.orphan = true;
                s.resets(room);
                self.is_reset_to_elsewhere(c);
                self.tidy(c);
            }
        }
    }

    /// A socket with a path goes, and the other end knows at once.
    fn leaves(&mut self, n: u32, cut: bool) {
        let tells = self.rules().resets_by_path;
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

    /// After a reset: of an end that isn't here, the room wasn't known.
    fn is_reset_to_elsewhere(&mut self, n: u32) {
        let s = &self.sockets[&n];
        if s.way.reset && s.peer.is_some() && self.other_here(n).is_none() {
            self.reset_to_elsewhere.push(n);
        }
    }

    /// The other end of a connection that was reset had room for so much, and no more of what was sent is on its way.
    pub fn had_room_there(&mut self, n: u32, room: usize) {
        if let Some(s) = self.sockets.get_mut(&n).filter(|s| s.way.reset) {
            s.way.cut(room);
        }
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
        if self.rules().loses_what_has_no_room {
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
        let (room, time) = (self.room_there(n), self.rules().rest_time);
        let mut is_reset = false;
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
                    s.resets(room);
                    is_reset = true;
                } else if !s.shut_sending {
                    s.ends();
                }
                if s.first && !s.way.reset {
                    let (port, reuse) = (s.local.port, s.has(options::REUSE));
                    let (local, remote) = (s.local.ip, s.remote);
                    let rest = Rest { until: now.saturating_add(time), since: now, reuse, local, remote };
                    // Those whose time is over, without a look at all the others.
                    while self.rests_end.front().is_some_and(|r| r.0 <= now) {
                        let port = self.rests_end.pop_front().map_or(0, |r| r.1);
                        let Some(all) = self.resting.get_mut(&port) else { continue };
                        if all.front().is_some_and(|r| r.until <= now) {
                            all.pop_front();
                        }
                        if all.is_empty() {
                            self.resting.remove(&port);
                        }
                    }
                    self.rests_end.push_back((rest.until, port));
                    self.resting.entry(port).or_default().push_back(rest);
                }
                if is_reset {
                    self.is_reset_to_elsewhere(n);
                }
                self.tidy(n);
            }
            (Kind::Stream, State::Over) if !s.way.is_answered() => s.orphan = true,
            _ => {
                self.sockets.remove(&n);
            }
        }
    }

    /// Whoever closed it has to wait, if a time is set for that. `waits`: its calls do.
    pub fn lingers(&mut self, n: u32, waits: bool, now: i64) -> bool {
        let rules = self.rules();
        let Some(s) = self.sockets.get_mut(&n).filter(|s| s.orphan && !s.way.reset && !s.way.is_answered()) else {
            return false;
        };
        let time = s.options.get(&options::LINGER).map_or(0, |v| (rules.linger_time)(*v, waits));
        s.lingers = (time > 0).then(|| now.saturating_add(time));
        s.lingers.is_some()
    }

    /// Such a close is over.
    pub fn has_lingered(&mut self, n: u32) {
        let is_lost = |s: &Socket| s.orphan && !s.way.bytes.is_empty();
        if self.rules().resets_after_linger && self.sockets.get(&n).is_some_and(is_lost) {
            // Not a byte more is sent, nor the end.
            self.at(n).way.end = false;
            self.at(n).resets(0);
        }
    }

    /// It has a linger time, and the end hasn't been sent: where nothing may wait, the close can be refused.
    pub fn refuses_to_close(&self, n: u32) -> bool {
        self.rules().refuses_to_linger
            && self.sockets.get(&n).is_some_and(|s| {
                let lingers = s.options.get(&options::LINGER).is_some_and(|v| *v > 0);
                s.state == State::Connected && lingers && !s.shut_sending
            })
    }

    /// Nobody has it, and nothing of it is on its way: it is gone.
    fn tidy(&mut self, n: u32) {
        if self.sockets.get(&n).is_some_and(|s| s.orphan && s.way.is_answered() && s.came_to.is_none()) {
            self.sockets.remove(&n);
        }
    }

    /// Bytes to a connected socket: as many as there is room for.
    pub fn write(&mut self, n: u32, bytes: &[u8]) -> Outcome<usize> {
        let (system, rules) = (self.system, self.rules());
        let s = self.at(n);
        let sends = s.sends(system);
        if s.kind == Kind::Path {
            return self.write_by_path(n, bytes);
        }
        if s.error.is_some() && rules.keeps_error {
            // From now on who reads is told too.
            s.forgets_arrived();
            s.end = false;
        }
        if rules.shut_before_error && s.shut_sending {
            // Who reads is still told of the error.
            return Err(rules.write_when_shut);
        }
        s.tells_on(system)?;
        match s.state {
            State::Connecting => return Ok(Err(Waits(0))),
            State::Connected if !s.shut_sending => {}
            State::New | State::Listening => return Err(rules.write_when_new),
            State::Connected | State::Over => return Err(rules.write_when_shut),
        }
        if rules.takes_whole_writes {
            if s.way.kept() >= sends {
                return Ok(Err(Waits(0)));
            }
            // It takes all, but a long piece keeps who waits until its rest is as short as what it keeps itself.
            s.way.bytes.extend(bytes);
            let waits = bytes.len() > sends && s.way.kept() >= sends;
            return Ok(if waits { Err(Waits(bytes.len())) } else { Ok(bytes.len()) });
        }
        let fits = sends.saturating_sub(s.way.kept()).min(bytes.len());
        s.way.bytes.extend(&bytes[..fits]);
        Ok(if fits < bytes.len() { Err(Waits(fits)) } else { Ok(fits) })
    }

    fn write_by_path(&mut self, n: u32, bytes: &[u8]) -> Outcome<usize> {
        let (system, rules) = (self.system, self.rules());
        let s = self.at(n);
        let keeps = s.keeps(options::SENDS, system);
        let (state, shut, peer) = (s.state, s.shut_sending, s.peer);
        match state {
            State::New | State::Listening => return Err("ENOTCONN"),
            _ if peer.is_none() => return Err(rules.write_when_left),
            _ if shut => return Err(rules.write_when_shut),
            State::Connecting | State::Connected | State::Over => {}
        }
        let Some(o) = peer.and_then(|p| self.sockets.get_mut(&p.1)) else { return Err("EPIPE") };
        let mut done = 0;
        while done < bytes.len() {
            let costs = o.costs();
            if costs >= keeps {
                return Ok(Err(Waits(done)));
            }
            let piece = (rules.piece_by_path)(keeps, costs).min(bytes.len() - done);
            o.arrived.extend(&bytes[done..done + piece]);
            o.pieces.push_back((piece, (rules.cost_by_path)(piece)));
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
            State::Connected | State::Over => {}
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

    /// It is connected, and nothing is there to be read, nor ever said that nothing more comes.
    pub fn awaits_bytes(&self, n: u32) -> bool {
        let s = &self.sockets[&n];
        let is_over = s.end || s.shut_receiving || s.state == State::Over;
        self.system == System::Linux && s.readable(self.system) == 0 && !is_over
    }

    /// One for datagrams gets a port when it first needs one.
    fn has_port(&mut self, n: u32, now: i64) -> Result<(), Error> {
        let local = self.at(n).local;
        if local.port == 0 {
            self.at(n).local.port = self.port(Kind::Datagram, local.ip, now)?;
        }
        Ok(())
    }

    /// A datagram to be sent: from whom to whom.
    pub fn send(&mut self, n: u32, to: Option<Address>, bytes: usize, now: i64) -> Result<(Address, Address), Error> {
        let rules = self.rules();
        let s = self.at(n);
        let Some(mut to) = to.or(s.remote) else { return Err("EDESTADDRREQ") };
        if bytes > (rules.longest)(to.ip, s.asked(options::SENDS)) {
            return Err("EMSGSIZE");
        }
        if rules.sender_is_told {
            s.take_error()?;
        }
        if s.shut_sending {
            return Err("EPIPE");
        }
        if to.ip.is_any() {
            to.ip = to.ip.loopback();
        }
        if to.port == 0 && self.system == System::Linux {
            return Err("EINVAL");
        }
        self.has_port(n, now)?;
        self.at(n).knows(to.ip)?;
        let own = self.sockets[&n].local;
        let ip = match own.ip {
            ip if to.ip.is_group() && to.ip.is_four() && (ip.is_any() || ip.is_group()) => {
                Ip::Four(self.speaks_to_groups_as(&self.sockets[&n]))
            }
            ip if to.ip.is_group() && (ip.is_any() || !ip.is_four()) && !to.ip.is_four() => {
                let by = self.speaks_to_groups_of_six_as(&self.sockets[&n])?;
                if ip.is_any() || ip.is_group() {
                    by
                } else {
                    ip
                }
            }
            // By the machine's own interface, as only that one has the address.
            ip if to.ip.is_group() && ip.is_loopback() && ip.is_four() && self.system == System::Linux => ip,
            ip if ip.is_group() => self.speaks_as(Kind::Datagram, Ip::default(), to.ip)?,
            ip => self.speaks_as(Kind::Datagram, ip, to.ip)?,
        };
        Ok((Address { ip, port: own.port }, to))
    }

    /// The oldest datagram, cut to what was asked for.
    ///
    /// After a shutdown there is an end, which nobody sent. Simple: also for one that doesn't wait, whom Linux tells to try
    /// again.
    pub fn receive(&mut self, n: u32, max: usize) -> Outcome<(Option<Address>, Vec<u8>)> {
        let s = self.at(n);
        s.take_error()?;
        // Whoever comes to a damaged one throws it away and looks at the next.
        s.damaged.retain(|before| *before > 0);
        s.damaged.iter_mut().for_each(|before| *before -= 1);
        match s.datagrams.pop_front() {
            Some((from, mut bytes)) => {
                bytes.truncate(max);
                Ok(Ok((Some(from), bytes)))
            }
            None if s.shut_receiving => Ok(Ok((None, vec![]))),
            None => Ok(Err(Waits(0))),
        }
    }

    /// Whose it is: of the sockets that it fits, the one that says the most about whom it speaks with, and of those the
    /// one that came last to its port.
    pub fn receiver(&self, from: Address, to: Address) -> Option<u32> {
        let fits = |s: &Socket| {
            let mine = s.kind == Kind::Datagram && s.local.port == to.port && s.local.ip.covers(to.ip);
            let theirs = s.remote.is_none_or(|r| r == from);
            (mine && theirs).then_some((s.remote.is_some(), !s.local.ip.is_any()))
        };
        let all = self.sockets.iter().filter_map(|(n, s)| Some((fits(s)?, s.turn, *n)));
        all.max().map(|s| s.2)
    }

    /// A datagram arrives. False: nobody has that port.
    pub fn datagram(&mut self, from: Address, to: Address, bytes: Vec<u8>) -> bool {
        let Some(n) = self.receiver(from, to) else { return false };
        self.keeps_datagram(n, from, bytes);
        true
    }

    /// This socket gets it, if it has room.
    pub fn keeps_datagram(&mut self, n: u32, from: Address, bytes: Vec<u8>) {
        let (system, rules) = (self.system, self.rules());
        let s = self.at(n);
        let most = s.keeps(options::RECEIVES, system);
        // Too much: it is gone, and nobody is told.
        if (rules.keeps_datagram)(&s.datagrams, bytes.len(), most) {
            s.datagrams.push_back((from, bytes));
        }
    }

    /// One whose checksum is wrong stands among those to be read. See `World::damages`.
    pub fn damaged_datagram(&mut self, n: u32) {
        let s = self.at(n);
        s.damaged.push(s.datagrams.len() as u32);
    }

    /// The word comes back that nobody has the port that `from` sent to.
    pub fn unreachable(&mut self, from: Address, to: Address) {
        let error = self.rules().nobody_there;
        if let Some(n) = self.told_unreachable(from, to) {
            self.at(n).error = Some(error.into());
        }
    }

    /// Which socket is told that.
    pub fn told_unreachable(&self, from: Address, to: Address) -> Option<u32> {
        let sender = |s: &Socket| {
            let is_here = s.local.ip == from.ip || s.local.ip.is_any();
            s.kind == Kind::Datagram && s.local.port == from.port && is_here && s.remote == Some(to)
        };
        self.sockets.iter().find(|(_, s)| sender(s)).map(|(n, _)| *n)
    }

    /// What `poll` says of a socket.
    pub fn socket_events(&self, n: u32) -> u32 {
        use events::*;
        let s = &self.sockets[&n];
        let mut out = if s.error.is_some() { ERROR } else { 0 };
        match (s.kind, s.state) {
            (_, State::Listening) => return if s.ready.is_empty() { 0 } else { IN },
            (Kind::Datagram, _) => {
                let is_in = !s.datagrams.is_empty() || !s.damaged.is_empty() || s.shut_receiving;
                return out | OUT | if is_in { IN } else { 0 };
            }
            (_, State::Connecting) => return out,
            (_, State::New) => return if self.rules().new_is_ready { out | OUT | GONE } else { out },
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
                (self.rules().has_room_by_path)(used, keeps)
            }
            Kind::Stream | Kind::Datagram => (self.rules().has_room)(s.way.kept(), s.sends(self.system)),
        };
        out | if s.shut_sending || room { OUT } else { 0 }
    }

    /// How many bytes can be read from it now.
    pub fn readable_bytes(&self, n: u32) -> Result<usize, Error> {
        let s = &self.sockets[&n];
        match (s.kind, s.state) {
            (_, State::Listening) => Err("EINVAL"),
            (Kind::Datagram, _) => Ok(s.datagrams.front().map_or(0, |d| d.1.len())),
            // Up to an urgent byte that isn't to be read.
            _ if self.rules().urgent == Urgent::Stays && !s.reads_urgent() => Ok(s.mark.unwrap_or(s.arrived.len())),
            _ => Ok(s.arrived.len()),
        }
    }

    /// Whom a request for a connection to there comes to, on this machine.
    /// Who listens there, by number: with `SO_REUSEPORT` there can be several. Linux chooses one by a number that it makes up when it
    /// starts, so any can be meant. Simple: on macOS it's the first.
    fn listeners(&self, to: Address) -> Vec<u32> {
        let fits = |s: &Socket| {
            let mine = s.kind == Kind::Stream && s.state == State::Listening && s.local.port == to.port;
            (mine && s.local.ip.covers(to.ip)).then_some(!s.local.ip.is_any())
        };
        let all: Vec<_> = self.sockets.iter().filter_map(|(n, s)| Some((fits(s)?, *n))).collect();
        // One of just this address comes before one of any.
        let is_exact = all.iter().any(|l| l.0);
        let mut best: Vec<u32> = all.into_iter().filter(|l| l.0 == is_exact).map(|l| l.1).collect();
        best.truncate(if self.rules().shares_connections { usize::MAX } else { 1 });
        best
    }

    pub fn has_listener(&self, to: Address) -> bool {
        !self.listeners(to).is_empty()
    }

    /// Which of those can have one more connection, counted from 0. If nobody listens, or if that is told at once when there is no
    /// room, the request can arrive all the same, and 0 stands for that.
    pub fn takes_request(&self, to: Address) -> Vec<u32> {
        let all = self.listeners(to);
        if all.is_empty() {
            return vec![0];
        }
        let has_room = |l: &u32| self.rules().refuses_when_full || !self.is_full(*l);
        (0..).zip(&all).filter(|(_, l)| has_room(l)).map(|(n, _)| n).collect()
    }

    /// The request arrives here, at the listener of this number: the number of this side's end, which the listener has once the
    /// greeting is there. None: nobody listens. It waits: there is no room.
    pub fn request(&mut self, from: Address, to: Address, peer: (u32, u32), which: u32) -> Result<Option<u32>, Waits> {
        let Some(&l) = self.listeners(to).get(which as usize) else { return Ok(None) };
        if self.is_full(l) {
            return if self.rules().refuses_when_full { Ok(None) } else { Err(Waits(0)) };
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
            // If it counted before, there is a place for it since its request.
            let l = s.came_to.filter(|l| self.sockets.contains_key(l) && !self.rules().counts_coming);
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
    pub fn deliver(&mut self, n: u32, greeting: bool, bytes: Vec<u8>, urgent: &[usize], end: bool) -> bool {
        let (system, rules) = (self.system, self.rules());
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
            // To this end it is as if a reset had come.
            (rules.is_reset)(s);
            s.error = s.error.take().filter(|_| rules.deaf_is_told);
            s.way.reset = true;
            return true;
        }
        // Only the last one stays urgent, if it stays.
        let is_out = rules.urgent != Urgent::Stays && !s.reads_urgent();
        for (i, b) in bytes.into_iter().enumerate() {
            let is_urgent = urgent.contains(&i);
            if is_urgent && rules.urgent != Urgent::Unmarked {
                if s.mark == Some(0) && rules.urgent == Urgent::Stays && !s.reads_urgent() {
                    // Who reads had come to it.
                    s.arrived.pop_front();
                }
                (s.mark, s.gave_urgent) = (Some(s.arrived.len()), false);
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
        let rules = self.rules();
        let Some(s) = self.sockets.get_mut(&n) else { return };
        (rules.is_reset)(s);
        // It came to a listener that never had it.
        if s.came_to.is_some_and(|l| !self.sockets[&l].ready.contains(&n)) {
            self.sockets.remove(&n);
        }
        self.tidy(n);
    }

    /// The kernel has sent for long enough without an answer.
    pub fn fail_timeout(&mut self, n: u32, error: Error) {
        // No program has heard of it.
        if self.answer_time(&self.sockets[&n]).is_some() {
            self.sockets.remove(&n);
            return;
        }
        self.at(n).ends_with(error);
        self.tidy(n);
    }

    /// Something of its way has got through, or all.
    pub fn ack_sent(&mut self, n: u32, now: i64) {
        let s = self.at(n);
        (s.since, s.way.unanswered) = (now, 0);
        self.tidy(n);
    }

    /// Nothing of it is on its way any more, nor ever will be.
    pub fn forgets_way(&mut self, n: u32) {
        self.at(n).way = Default::default();
        self.tidy(n);
    }
}
