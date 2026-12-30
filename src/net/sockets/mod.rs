//! What a kernel has beside files: TCP and UDP sockets, sockets with a path, pipes, counters (Linux's `eventfd`), and
//! what waits for many of these at once (its `epoll`; macOS's is in `os/kqueue.rs`).
//!
//! Each end of a connection knows only itself. What it has sent and the other hasn't got yet stays with it, and
//! arrives in steps of its own ([`Step::Arrive`](crate::world::Step::Arrive)), on one machine too; so does a reset, which
//! stands behind nothing. Only sockets with a path and pipes hand over at once. Simple: nothing that was sent is resent,
//! but only late; a call is one step, or one each time it finds room.

mod epoll;
mod limits;
mod pipes;
mod socket;
#[cfg(test)]
mod tests;

pub use epoll::{Interest, Watch};
pub use limits::{holds, LONGEST, REPEATS};
pub use pipes::Pipe;
pub use socket::{options, Kind, Socket, State, Way};

use crate::disk::system::System;
use crate::disk::{Error, Node};
use crate::os::completion_ports::{Begun, Port};
use crate::os::directory_changes::Reports;
use crate::os::inotify::Changes;
use crate::os::kqueue::Queue;
use determino_base::ip::{Ip, NEAR};
use limits::*;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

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

/// All of a machine's.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Sockets {
    pub system: System,
    /// The machine's own, beside 127.0.0.1.
    pub ip: u32,
    /// It has IPv6 too: `::1` for itself, and [`Sockets::six`]. Simple: no link-local addresses.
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

impl Sockets {
    /// The machine starts again: nothing is open, and no number comes twice, as another machine may know it.
    pub fn restart(&self) -> Sockets {
        let (system, ip, ipv6, next, next_port) = (self.system, self.ip, self.ipv6, self.next, self.next_port);
        Sockets { system, ip, ipv6, next, next_port, ..Sockets::default() }
    }

    pub fn next_id(&self) -> i64 {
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

    /// macOS has one address of its own for that, and Linux all that begin with 127.
    pub fn is_itself(&self, ip: Ip) -> bool {
        ip == ip.loopback() || (ip.is_loopback() && !self.system.is_mac())
    }

    /// It has this address: a real one is bound there.
    pub(crate) fn set_bound(&mut self, n: u32, a: Address, chose_port: bool) {
        let s = self.at(n);
        (s.local, s.bound, s.chose_port) = (a, true, chose_port);
    }

    /// The last of a connection's three greetings is there.
    pub(crate) fn greets(&mut self, n: u32) {
        self.deliver(n, true, vec![], &[], false);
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
        let has_way = to.is_four() || to.is_loopback() || (self.ipv6 && to.is_near());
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
            _ => self.six().filter(|_| !to.is_four()).unwrap_or(Ip::Four(self.ip)),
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
                s.take_error()?;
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
                s.take_error()?;
                Err("ECONNABORTED")
            }
        }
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
            s.take_error()?;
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
        s.take_error()?;
        // Whoever comes to a damaged one throws it away and looks at the next.
        s.damaged.retain(|before| *before > 0);
        s.damaged.iter_mut().for_each(|before| *before -= 1);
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
    pub(crate) fn receiver(&self, from: Address, to: Address) -> Option<u32> {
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

    /// One whose checksum is wrong stands among those to be read. See [`World::damages`](crate::world::World).
    pub(crate) fn damaged_datagram(&mut self, n: u32) {
        let s = self.at(n);
        s.damaged.push(s.datagrams.len() as u32);
    }

    /// The word comes back that nobody has the port that `from` sent to.
    pub fn unreachable(&mut self, from: Address, to: Address) {
        let sender = |s: &&mut Socket| s.kind == Kind::Datagram && s.local.port == from.port && s.remote == Some(to);
        let error = if self.system.is_windows() { "ECONNRESET" } else { "ECONNREFUSED" };
        if let Some(s) = self.sockets.values_mut().find(sender) {
            s.error = Some(error.into());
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
                let is_in = !s.datagrams.is_empty() || !s.damaged.is_empty() || s.shut_receiving;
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

    /// How many bytes can be read from it now.
    pub fn readable_bytes(&self, n: u32) -> Result<usize, Error> {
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
    pub fn deliver(&mut self, n: u32, greeting: bool, bytes: Vec<u8>, urgent: &[usize], end: bool) -> bool {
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
    pub fn fail_timeout(&mut self, n: u32, error: Error) {
        self.at(n).ends_with(error);
        self.tidy(n);
    }

    /// Something of its way has got through, or all.
    pub fn ack_sent(&mut self, n: u32, now: i64) {
        self.at(n).since = now;
        self.tidy(n);
    }
}
