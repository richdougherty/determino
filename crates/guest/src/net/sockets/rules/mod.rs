//! What the sockets and pipes of the three systems differ in. All else in `sockets` is the same on each, and asks here.
//! Every system says each thing, so that none has something only because another has it.

mod linux;
mod mac;
mod windows;

use super::{Error, Ip, Kind, Socket};
use crate::disk::system::System;
use std::collections::VecDeque;

pub(super) use linux::PAGE;

/// Those that nobody has read, each with where it is from.
pub(super) type Datagrams = VecDeque<(super::Address, Vec<u8>)>;

/// A system's table.
pub(super) fn rules(system: System) -> &'static Rules {
    match system {
        System::Linux => &linux::RULES,
        System::Mac => &mac::RULES,
        System::Windows => &windows::RULES,
    }
}

pub(super) struct Rules {
    // How long it waits, in nanoseconds.
    /// A request for a connection is repeated so long without an answer.
    pub request_time: i64,
    /// And the answer to one. Simple: on macOS and Windows as long as a request.
    pub answer_time: i64,
    /// A port rests so long after a connection that this side ended first.
    pub rest_time: i64,
    /// How long a close waits for the rest to arrive: by the option's value, and by whether the socket's calls wait.
    pub linger_time: fn(i32, bool) -> i64,

    // How much it keeps, if the program doesn't ask for a size.
    /// Of a TCP socket: what it sent and hasn't arrived, and what arrived and nobody has read.
    pub stream_sends: usize,
    pub stream_holds: usize,
    /// Of datagrams, and of a socket with a path.
    pub datagrams: usize,
    pub by_path: usize,
    /// It counts to so many times what a program asked for, for those two.
    pub asked_times: usize,

    // Addresses and ports.
    /// Only 127.0.0.1 is the machine itself, not all that begin with 127.
    pub has_one_loopback: bool,
    /// Whether an address of a group can be bound; and what it says of one that it knows nothing of.
    pub binds_to_group: fn(Kind, Ip) -> Result<bool, Error>,
    /// A port below 1024 is for anyone, but only at all of the machine's addresses.
    pub low_ports_everywhere_only: bool,
    /// Whether a port that rests can't be had: by whether the socket before had `SO_REUSEADDR`, and who asks has it.
    pub rest_keeps_port: fn(bool, bool) -> bool,
    /// From there nobody connects to the same place as before while it rests.
    pub rest_keeps_pair: bool,
    /// A connect that takes a port by itself can take one that other connections have, or rest from, to other places; and
    /// after so many nanoseconds one that rests from a connection to the same place, if both addresses are loopback ones.
    /// None: it takes a port that no socket has and that doesn't rest.
    pub connect_shares_ports: Option<i64>,
    /// What a connect says that finds no port.
    pub no_port_to_connect: Error,
    /// Whether this other socket, of the same kind and port, keeps the address from who asks for it.
    pub keeps_port: fn(&Socket, &Asks) -> bool,
    /// Two sockets can have one port, but only one of them can listen there.
    pub refuses_second_listener: bool,

    // Connections.
    /// The most that wait for a listener.
    pub most_ready: u32,
    /// Those whose greeting is on its way count too, and there are no more than was asked for: not one more.
    pub counts_coming: bool,
    /// A request that finds no room is refused at once; else it is repeated.
    pub refuses_when_full: bool,
    /// Each of several that listen at one port gets some of the connections.
    pub shares_connections: bool,
    /// The same by a path; else the call waits.
    pub refuses_when_full_by_path: bool,
    /// An address that nobody can connect to: by its address, and by its port.
    pub refuses_any: bool,
    pub refuses_port_0: bool,
    /// What it says of a stream to a group, and of an address that it can't speak to. It may say the latter behind the call.
    pub no_stream_to_group: Error,
    pub no_way: fn(&Speaks) -> Option<Error>,
    pub says_no_way_later: bool,
    /// A stream socket whose connection failed is as new once it was told of that, and a shutdown ends a request.
    pub connects_again: bool,
    /// A shutdown of a datagram socket that speaks with nobody fails, but is done all the same: who waits there hears of it.
    pub shuts_though_unconnected: bool,
    /// A datagram socket speaks with nobody any more. `was`: it spoke with somebody.
    pub forgets_remote: fn(&mut Socket, bool),

    // The end of a connection.
    /// A listener is marked as shut before it stops to listen.
    pub closes_listener_in_two: bool,
    /// What had no room at the other end is lost with the close.
    pub loses_what_has_no_room: bool,
    /// What hasn't arrived when the linger time is over is lost.
    pub resets_after_linger: bool,
    /// A close is refused that would have to wait where nothing may.
    pub refuses_to_linger: bool,
    /// The other end by a path hears of bytes that nobody read, and of a shutdown for reading.
    pub resets_by_path: bool,
    pub shuts_other_by_path: bool,
    /// What arrives where nobody reads any more is answered with a reset, though somebody still writes there; and whoever
    /// has that end hears of the reset.
    pub deaf_once_shut: bool,
    pub deaf_is_told: bool,
    /// What a reset makes of a socket that had been connected, or had asked for it.
    pub is_reset: fn(&mut Socket),
    /// What it says of a datagram that nobody has the port of.
    pub nobody_there: Error,

    // Reading and writing.
    /// A write to a TCP socket is taken whole, if there is any room.
    pub takes_whole_writes: bool,
    /// An error is told to each who reads or writes, and who writes throws away what had arrived; else it is told once.
    pub keeps_error: bool,
    /// Who writes after a shutdown hears of that before any error.
    pub shut_before_error: bool,
    /// What it says of a write after a shutdown, to a socket that never was connected, and by a path whose other end went.
    pub write_when_shut: Error,
    pub write_when_new: Error,
    pub write_when_left: Error,
    /// The most of a write by a path that goes in one piece, of what it keeps and what is there; and what a piece counts.
    pub piece_by_path: fn(usize, usize) -> usize,
    pub cost_by_path: fn(usize) -> usize,
    /// Whether `poll` says that there is room, of what waits and what is kept at most: by a path, and by TCP.
    pub has_room_by_path: fn(usize, usize) -> bool,
    pub has_room: fn(usize, usize) -> bool,
    /// `poll` says of a socket that was never connected that it is ready and gone.
    pub new_is_ready: bool,
    pub urgent: Urgent,

    // Datagrams.
    /// The longest that goes to an address, if the program asked for this much room to send.
    pub longest: fn(Ip, Option<usize>) -> usize,
    /// Who sends hears of an error of the one before.
    pub sender_is_told: bool,
    /// Whether one of this length finds room beside these, of so many bytes at most.
    pub keeps_datagram: fn(&Datagrams, usize, usize) -> bool,

    // Options.
    /// As it is without being set, if that isn't as on Linux.
    pub option: fn(&Socket, u32) -> Option<i32>,
    /// What it makes of a value. None: it takes no note of it.
    pub sets: fn(&Socket, u32, i32) -> Result<Option<i32>, Error>,
    /// `SO_REUSEADDR` of a datagram socket sets `SO_REUSEPORT` too.
    pub reuse_sets_port: bool,

    // Pipes.
    pub pipe: PipeRules,
}

/// A socket that asks for an address.
pub(super) struct Asks {
    pub ip: Ip,
    pub reuse: bool,
    pub reuse_port: bool,
}

/// A socket that would speak to an address.
pub(super) struct Speaks {
    pub is_stream: bool,
    /// Its own address, or any.
    pub own: Ip,
    pub to: Ip,
    /// The machine can reach that address.
    pub has_way: bool,
    /// Its own is of the other kind of the two, IPv4 and IPv6.
    pub is_other: bool,
}

impl Speaks {
    /// Nothing goes to another machine from the address that each has for itself.
    pub(super) fn leaves_loopback(&self) -> bool {
        self.own.is_loopback() && !self.to.is_loopback() && !self.to.is_any()
    }
}

/// An urgent byte that the program doesn't read like the others.
#[derive(Clone, Copy, PartialEq, Eq)]
pub(super) enum Urgent {
    /// It stays among the others, and is skipped.
    Stays,
    /// It is taken out, and a read ends where it was.
    TakenOut,
    /// It is taken out, and nothing tells where it was.
    Unmarked,
}

/// How a pipe keeps what is written.
#[derive(Clone, Copy)]
pub(super) enum PipeRules {
    /// In so many pages.
    Pages(usize),
    /// All bytes alike, so many; and so few go in together or not at all.
    Bytes { most: usize, whole: usize },
}
