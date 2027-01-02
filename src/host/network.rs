//! The real network. A connection to somewhere else is one between the program's socket and one on the machine `external`, and what
//! goes by there is carried from and to a real one. So selectors, time limits and options are the emulated kernel's. A
//! listener has a real one beside it from the time that it is bound, and a datagram socket too.
//!
//! What there is no way to is told or left: urgent bytes go among the others, two listeners can't share a port, and sockets with a
//! path aren't here.

use super::connection::{Reader, WAITS};
use super::posix::{Goes, Number, Posix};
use crate::disk::Error;
use crate::guest::calls::Change;
use crate::guest::{stop, Answer, NetCall, Request, Stop};
use crate::net::sockets::{options, Address, Kind, Socket, State};
use crate::os::{Machine, Thing};
use crate::world::World;
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, VecDeque};

const PIECE: usize = 1 << 16;
/// The option that lets datagrams go to everybody.
const BROADCAST: u32 = 1 << 16 | 6;

#[derive(Clone, Serialize, Deserialize)]
struct Stream {
    /// Of the socket on the machine `external`.
    ghost: u32,
    reader: Reader,
    /// So many bytes are on their way out.
    waits: usize,
    /// The end from there, or an error, was told to the program; and the program's end there.
    ended: bool,
    sent: bool,
}

#[derive(Clone, Serialize, Deserialize)]
struct Listener {
    n: Number,
    listens: bool,
    came: VecDeque<Came>,
}

/// Who was let in by the host, and not yet by the emulated machine.
#[derive(Clone, Serialize, Deserialize)]
struct Came {
    n: Number,
    /// The program's address, and theirs.
    at: (Address, Address),
    /// What they have said already.
    reader: Reader,
}

#[derive(Clone, Serialize, Deserialize)]
pub(super) struct Network {
    pub(super) there: u32,
    streams: BTreeMap<Number, Stream>,
    /// The machine's sockets whose request is on its way.
    asks: BTreeMap<Number, u32>,
    /// By the machine's sockets.
    listeners: BTreeMap<u32, Listener>,
    datagrams: BTreeMap<u32, Number>,
}

impl Network {
    pub(super) fn new(there: u32) -> Network {
        let (streams, asks, listeners, datagrams) = Default::default();
        Network { there, streams, asks, listeners, datagrams }
    }

    pub(super) fn reader(&mut self, n: Number) -> Option<&mut Reader> {
        let came = self.listeners.values_mut().flat_map(|l| &mut l.came).filter(|c| c.n == n).map(|c| &mut c.reader);
        self.streams.get_mut(&n).map(|s| &mut s.reader).or(came.last())
    }

    pub(super) fn wrote(&mut self, n: Number, count: usize) {
        if let Some(s) = self.streams.get_mut(&n) {
            s.waits -= count;
        }
    }

    /// None: the emulated kernel does it, as it is, or after what was done here.
    pub(super) fn answers(
        &mut self,
        machine: &mut Machine,
        os: &mut dyn Posix,
        (p, t): (u32, u32),
        r: &Request,
    ) -> Result<Option<Result<Answer, Error>>, Stop> {
        let (Request::Net { fd, .. } | Request::Write { fd, at: None, .. }) = r else { return Ok(None) };
        let open = machine.processes[p as usize].number(*fd).map(|n| &machine.open[&n].thing);
        let Some(Thing::Socket(s)) = open else { return Ok(None) };
        let s = *s;
        let kind = machine.sockets.at(s).kind;
        let done = match r {
            Request::Write { .. } | Request::Net { call: NetCall::Send { .. }, .. } if kind == Kind::Datagram => {
                self.sends(machine, os, (p, t), s, r).map(Some)
            }
            Request::Net { call: NetCall::Bind(a), .. } if kind != Kind::Path => {
                self.binds(machine, os, s, *a).map(Some)
            }
            Request::Net { call: NetCall::Listen(_), .. } if kind == Kind::Stream => self.listens(machine, os, s),
            Request::Net { call: NetCall::Connect(Some(_)), .. } if kind == Kind::Datagram => {
                self.has_real(machine, os, s).map(|_| None)
            }
            Request::Net { call: NetCall::Connect(_), .. } => {
                // Where it was bound to is only a place to come from.
                if self.listeners.get(&s).is_some_and(|l| !l.listens) {
                    self.listeners.remove(&s).into_iter().for_each(|l| os.close(l.n));
                }
                Ok(None)
            }
            Request::Net { call: NetCall::Group { what, group, by, sender }, .. } => {
                self.has_real(machine, os, s).and_then(|n| match (what, group.four()) {
                    (Change::Join | Change::Leave, Some(group)) if sender.is_any() => {
                        os.joins(n, group, *by, *what == Change::Join).map(|()| None)
                    }
                    _ => Err("EOPNOTSUPP"),
                })
            }
            Request::Net { call: NetCall::BindPath(_) | NetCall::ConnectPath(_), .. } => {
                return stop("not emulated: Unix domain sockets with host passthrough");
            }
            _ => Ok(None),
        };
        // An error or an answer, or on to the kernel.
        Ok(done.transpose())
    }

    fn binds(&mut self, machine: &mut Machine, os: &mut dyn Posix, s: u32, a: Address) -> Result<Answer, Error> {
        let socket = machine.sockets.at(s);
        if socket.state != State::New || socket.local.port != 0 {
            return Err("EINVAL");
        }
        let kind = socket.kind;
        // A port that was let go is free at once.
        self.closes(machine, os);
        let port = if kind == Kind::Stream {
            let (n, at) = os.binds(a)?;
            self.listeners.insert(s, Listener { n, listens: false, came: VecDeque::new() });
            at.port
        } else {
            let (n, at) = os.has_datagrams(a)?;
            self.datagrams.insert(s, n);
            at.port
        };
        machine.sockets.set_bound(s, Address { ip: a.ip, port }, a.port != 0);
        Ok(Answer::Done)
    }

    fn listens(&mut self, machine: &mut Machine, os: &mut dyn Posix, s: u32) -> Result<Option<Answer>, Error> {
        let socket = machine.sockets.at(s);
        if socket.state != State::New {
            return Ok(None);
        }
        if socket.local.port == 0 {
            let any = any(socket);
            self.binds(machine, os, s, any)?;
        }
        if let Some(l) = self.listeners.get_mut(&s).filter(|l| !l.listens) {
            os.listens(l.n);
            l.listens = true;
        }
        Ok(None)
    }

    /// The datagram socket has a real one, whatever it is bound to.
    fn has_real(&mut self, machine: &mut Machine, os: &mut dyn Posix, s: u32) -> Result<Number, Error> {
        if let Some(n) = self.datagrams.get(&s) {
            return Ok(*n);
        }
        let any = any(machine.sockets.at(s));
        self.binds(machine, os, s, any)?;
        // The program didn't ask for it.
        machine.sockets.at(s).bound = false;
        Ok(self.datagrams[&s])
    }

    fn sends(
        &mut self,
        machine: &mut Machine,
        os: &mut dyn Posix,
        (p, t): (u32, u32),
        s: u32,
        r: &Request,
    ) -> Result<Answer, Error> {
        let n = self.has_real(machine, os, s)?;
        let (_, _, to, bytes) = machine.sends(p, t, r)?.ok_or("ENOTSOCK")?;
        let mut option = |o| machine.sockets.at(s).options.get(&o).copied();
        let goes = Goes {
            to_all: option(BROADCAST).is_some_and(|v| v != 0),
            hops: option(options::GROUPS_HOPS).map(|v| v as u32),
            to_ours: option(options::GROUPS_BACK).map(|v| v != 0),
        };
        os.sends_datagram(n, to, &bytes, goes).map(|()| Answer::Word(bytes.len() as i64))
    }

    /// Who was asked for a connection is there, or isn't.
    pub(super) fn connected(
        &mut self,
        world: &mut World,
        m: u32,
        os: &mut dyn Posix,
        n: Number,
        at: Result<(Address, Address), Error>,
    ) {
        let Some(s) = self.asks.remove(&n) else { return os.close(n) };
        let machine = &mut world.machines[m as usize];
        // It may have been closed meanwhile.
        if machine.sockets.sockets.get(&s).is_none_or(|s| s.state != State::Connecting) {
            return os.close(n);
        }
        let now = machine.now();
        match at {
            Err(e) => machine.sockets.fail_timeout(s, e),
            Ok((here, there)) => {
                let ghost = self.carries(world, (m, s), n, (here, there), Reader::default());
                let socket = world.machines[m as usize].sockets.at(s);
                (socket.state, socket.peer) = (State::Connected, Some((self.there, ghost)));
                (socket.local, socket.since) = (here, now);
            }
        }
        world.machines[m as usize].notice();
    }

    /// The other end of a connection, on the machine `external`: its number.
    fn carries(
        &mut self,
        world: &mut World,
        peer: (u32, u32),
        n: Number,
        (here, there): (Address, Address),
        reader: Reader,
    ) -> u32 {
        let sockets = &mut world.machines[self.there as usize].sockets;
        let ghost = sockets.socket(Kind::Stream);
        let g = sockets.at(ghost);
        (g.state, g.peer, g.local, g.remote) = (State::Connected, Some(peer), there, Some(here));
        self.streams.insert(n, Stream { ghost, reader, waits: 0, ended: false, sent: false });
        ghost
    }

    pub(super) fn accepted(&mut self, os: &mut dyn Posix, by: Number, n: Number, at: (Address, Address)) {
        match self.listeners.values_mut().find(|l| l.n == by) {
            Some(l) => l.came.push_back(Came { n, at, reader: Reader::default() }),
            None => os.close(n),
        }
    }

    pub(super) fn datagram(&mut self, machine: &mut Machine, n: Number, from: Address, bytes: Vec<u8>) {
        let Some(s) = self.datagrams.iter().find(|d| *d.1 == n).map(|d| *d.0) else { return };
        // One that speaks with one alone hears nobody else.
        if machine.sockets.sockets.get(&s).is_some_and(|s| s.remote.is_none_or(|r| r == from)) {
            machine.sockets.keeps_datagram(s, from, bytes);
            machine.notice();
        }
    }

    /// Nothing more can be written there.
    pub(super) fn broke(&mut self, world: &mut World, n: Number) {
        if let Some(s) = self.streams.get_mut(&n) {
            (s.sent, s.ended, s.waits) = (true, true, 0);
            if let Some(g) = world.machines[self.there as usize].sockets.sockets.get_mut(&s.ghost) {
                g.way.reset = true;
            }
        }
    }

    /// Host ones whose own is gone.
    fn closes(&mut self, machine: &Machine, os: &mut dyn Posix) {
        let there = &machine.sockets.sockets;
        self.listeners.retain(|s, l| {
            let stays = there.get(s).is_some_and(|s| !l.listens || s.state == State::Listening);
            if !stays {
                os.close(l.n);
                l.came.iter().for_each(|c| os.close(c.n));
            }
            stays
        });
        self.datagrams.retain(|s, n| {
            let stays = there.contains_key(s);
            if !stays {
                os.close(*n);
            }
            stays
        });
    }

    /// All that can go on its way does.
    pub(super) fn moves(&mut self, world: &mut World, m: u32, os: &mut dyn Posix, arrives: bool) -> Result<(), Stop> {
        self.closes(&world.machines[m as usize], os);
        self.lets_in(world, m);
        self.ask_host(world, m, os);
        loop {
            if arrives {
                world.deliver_all(u64::MAX)?;
            }
            let there = &mut world.machines[self.there as usize];
            let mut moved = false;
            self.streams.retain(|n, s| {
                let (goes, stays) = s.moves(*n, there, os);
                if !stays {
                    os.close(*n);
                }
                moved |= goes;
                stays
            });
            if !moved {
                return Ok(());
            }
            there.notice();
        }
    }

    fn lets_in(&mut self, world: &mut World, m: u32) {
        let listening: Vec<u32> = self.listeners.iter().filter(|l| !l.1.came.is_empty()).map(|l| *l.0).collect();
        for by in listening {
            while let Some((here, there)) = self.listeners.get(&by).and_then(|l| l.came.front()).map(|c| c.at) {
                // The number that its other end is about to have isn't known yet.
                let Ok(s) = world.machines[m as usize].sockets.request(there, here, (self.there, 0), 0) else {
                    // It is asked again when there is room.
                    break;
                };
                let came = self.listeners.get_mut(&by).and_then(|l| l.came.pop_front()).expect("the same");
                let Some(s) = s else { continue };
                let ghost = self.carries(world, (m, s), came.n, came.at, came.reader);
                let machine = &mut world.machines[m as usize];
                machine.sockets.at(s).peer = Some((self.there, ghost));
                machine.sockets.greets(s);
                machine.notice();
            }
        }
    }

    /// Whoever asks for a connection that no emulated machine could answer.
    fn ask_host(&mut self, world: &World, m: u32, os: &mut dyn Posix) {
        for (s, socket) in &world.machines[m as usize].sockets.sockets {
            let asks = socket.kind == Kind::Stream && socket.state == State::Connecting;
            let to = socket.remote.filter(|to| asks && world.routed_to_host(m, *to));
            if let Some(to) = to.filter(|_| !self.asks.values().any(|a| a == s)) {
                self.asks.insert(os.connects(to), *s);
            }
        }
    }

    /// Something could come from there.
    pub(super) fn can_come(&self) -> bool {
        let listens = self.listeners.values().any(|l| l.listens);
        listens || !self.asks.is_empty() || !self.datagrams.is_empty() || !self.streams.is_empty()
    }

    /// Something of a program that has ended is still on its way.
    pub(super) fn has_unsent(&self, world: &World, m: u32) -> bool {
        let sockets = |m: u32| &world.machines[m as usize].sockets.sockets;
        let goes = |s: &Socket| s.state == State::Connected && !s.way.is_empty() && !s.way.reset;
        self.streams
            .values()
            .any(|s| s.waits > 0 || sockets(self.there).get(&s.ghost).is_some_and(|g| !g.arrived.is_empty()))
            || sockets(m)
                .values()
                .any(|s| s.kind == Kind::Stream && s.peer.is_some_and(|p| p.0 == self.there) && goes(s))
    }
}

/// Where a socket is that hasn't said where.
fn any(socket: &Socket) -> Address {
    Address { ip: if socket.six { Ip::ANY_SIX } else { Ip::default() }, port: 0 }
}

impl Stream {
    /// Whether something went on its way, and whether the connection is still needed.
    fn moves(&mut self, n: Number, there: &mut Machine, os: &mut dyn Posix) -> (bool, bool) {
        let sockets = &mut there.sockets;
        if !sockets.sockets.contains_key(&self.ghost) {
            return (false, false);
        }
        let (mut moved, r) = (false, &mut self.reader);
        while !r.left.is_empty() {
            let (first, _) = r.left.as_slices();
            let count = match sockets.write(self.ghost, first) {
                Ok(Ok(n)) => n,
                Ok(Err(waits)) => waits.0,
                // The program has closed it. So is the real one, once what the program sent is gone out: whoever sends
                // more is told so by the system.
                Err(_) => {
                    self.ended = true;
                    first.len()
                }
            };
            r.left.drain(..count);
            moved |= count > 0;
            if count == 0 {
                break;
            }
        }
        r.goes_on(n, os);
        if let (Some(e), true, false) = (&r.end, r.left.is_empty(), self.ended) {
            match e {
                None => _ = sockets.shutdown(self.ghost, false, true),
                Some(_) => sockets.at(self.ghost).way.reset = true,
            }
            (self.ended, moved) = (true, true);
        }
        while !self.sent && self.waits < WAITS {
            match sockets.read(self.ghost, PIECE) {
                Ok(Ok(bytes)) if !bytes.is_empty() => {
                    self.waits += bytes.len();
                    os.sends(n, bytes);
                }
                Ok(Err(_)) => break,
                // The end.
                Ok(Ok(_)) => {
                    os.ends(n);
                    self.sent = true;
                }
                // A reset.
                Err(_) => (self.sent, self.ended) = (true, true),
            }
            moved = true;
        }
        // Both ways are at their end, and all of it has been told.
        let over = self.ended && self.sent && self.waits == 0 && sockets.at(self.ghost).way.is_empty();
        if over {
            sockets.sockets.remove(&self.ghost);
        }
        (moved, !over)
    }
}
