//! What each socket holds now, and who asks for it: which side of a connection is stuck, and on what.

use super::Who;
use crate::guest::calls::events;
use crate::guest::{NetCall, Request};
use crate::net::sockets::{Address, Kind, State};
use crate::net::PacketKind;
use crate::os::{Open, Thing};
use crate::world::World;

/// One socket of a machine's: one end of a connection, a listener, or a socket for datagrams.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct SocketState {
    pub machine: u32,
    /// By the machine's own count, as the steps `arrive` and `reset` name it.
    pub number: u32,
    /// The process that has it open, if one still has.
    pub process: Option<u32>,
    pub datagram: bool,
    pub state: State,
    pub local: Address,
    pub remote: Option<Address>,
    /// Bytes that have arrived and that the program hasn't read.
    pub unread: usize,
    /// How many datagrams these are in, if it is a socket for them.
    pub unread_datagrams: usize,
    /// Bytes that the program has written and that haven't arrived at the other end.
    pub unsent: usize,
    /// How many more bytes this end takes in before its program reads.
    pub room: usize,
    /// All of the other end's has arrived: a read behind the unread bytes says "the end".
    pub ended: bool,
    /// The program writes no more to it.
    pub shut: bool,
    /// Threads that sleep in a call until there is something to read, or until there is room to write.
    pub readers: Vec<Who>,
    pub writers: Vec<Who>,
    /// Whether a selector watches it for something to read, and for room to write.
    pub watched: (bool, bool),
}

impl SocketState {
    /// Whether anyone will hear of what there is to read.
    pub fn is_asked_for(&self) -> bool {
        !self.readers.is_empty() || self.watched.0
    }
}

/// A datagram that was sent and that no program has received.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Undelivered {
    pub from: Address,
    pub to: Address,
    pub bytes: Vec<u8>,
    /// It is at the socket already, and unread. Or else it is on its way.
    pub arrived: bool,
}

impl World {
    /// The sockets of all machines, by machine and number.
    pub fn socket_states(&self) -> Vec<SocketState> {
        let mut all = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            let sockets = &machine.sockets;
            for (&number, s) in sockets.sockets.iter().filter(|(_, s)| s.kind != Kind::Path) {
                let is_its = |o: &Open| o.thing == Thing::Socket(number);
                let open = machine.open.iter().find(|(_, o)| is_its(o)).map(|(n, _)| *n);
                let has = |p: &crate::os::Process| open.is_some_and(|o| p.numbers.contains(&Some(o)));
                let process = (0..).zip(&machine.processes).find(|(_, p)| has(p)).map(|(n, _)| n);
                let (mut readers, mut writers) = (vec![], vec![]);
                for (p, process) in (0..).zip(&machine.processes) {
                    for t in process.calls.iter().filter(|(_, c)| Some(c.open) == open).map(|(t, _)| *t) {
                        match machine.next_request(p, t) {
                            Ok(Some(Request::Write { .. })) => writers.push((m, p, t)),
                            Ok(Some(Request::Net { call: NetCall::Connect(_), .. })) => writers.push((m, p, t)),
                            Ok(Some(Request::Poll { events: e, .. })) if e & events::IN == 0 => writers.push((m, p, t)),
                            _ => readers.push((m, p, t)),
                        }
                    }
                }
                let by_epoll = sockets.watches.values().flat_map(|w| &w.interests).filter(|i| Some(i.open) == open);
                let watched = by_epoll.fold(0, |all, i| all | i.events);
                let mut watched = (watched & events::IN != 0, watched & events::OUT != 0);
                for e in sockets.queues.values().flat_map(|q| &q.entries).filter(|e| Some(e.open) == open) {
                    if e.writes {
                        watched.1 = true
                    } else {
                        watched.0 = true
                    }
                }
                all.push(SocketState {
                    machine: m,
                    number,
                    process,
                    datagram: s.kind == Kind::Datagram,
                    state: s.state,
                    local: s.local,
                    remote: s.remote,
                    unread: s.arrived.len() + s.datagrams.iter().map(|d| d.1.len()).sum::<usize>(),
                    unread_datagrams: s.datagrams.len(),
                    unsent: s.way.bytes.len(),
                    room: sockets.room(number),
                    ended: s.end,
                    shut: s.shut_sending,
                    readers,
                    writers,
                    watched,
                });
            }
        }
        all
    }

    /// Datagrams that were sent and not received, those at a socket first.
    pub fn undelivered(&self) -> Vec<Undelivered> {
        let at_sockets = self.machines.iter().flat_map(|m| m.sockets.sockets.values()).flat_map(|s| {
            let to = s.local;
            s.datagrams.iter().map(move |(from, b)| Undelivered { from: *from, to, bytes: b.clone(), arrived: true })
        });
        let on_their_way = self.network.travelling.iter().filter_map(|p| match &p.what {
            PacketKind::Datagram(from, to, b) => {
                Some(Undelivered { from: *from, to: *to, bytes: b.clone(), arrived: false })
            }
            _ => None,
        });
        at_sockets.chain(on_their_way).collect()
    }
}
