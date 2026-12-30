//! What is between machines, and between the sockets of one: datagrams on their way, each delivered at some time and in
//! any order; and of each connection, what one end has sent and the other hasn't got yet, which stays in order. How it
//! gets from one machine to another is in `world/network.rs`.

pub mod groups;
pub use determino_base::ip;
pub mod latency;
pub mod sockets;

use crate::net::sockets::Address;
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// By machines.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Packet {
    pub number: u32,
    pub from: u32,
    pub to: u32,
    pub what: PacketKind,
    /// When it can arrive, on the monotonic clock of the machine that it is from. None: at once.
    pub due: Option<i64>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum PacketKind {
    /// The toy's: to a port, and nobody asks whose it is.
    ToPort(u32, Vec<u8>),
    Datagram(Address, Address, Vec<u8>),
    /// Nobody has the port that a datagram from the first went to, which is the second.
    Unreachable(Address, Address),
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Network {
    /// The second backend: a packet may also be lost, or come twice.
    pub lossy: bool,
    pub travelling: Vec<Packet>,
    /// Links that are cut, from one machine to another: nothing gets through that way.
    pub cut: BTreeSet<(u32, u32)>,
    /// Links that take time, from one machine to another: how many nanoseconds. See [`latency`].
    pub latency: BTreeMap<(u32, u32), i64>,
    /// The addresses of names, as a name server would give them: in this order, and none for one that it doesn't know. A
    /// machine always finds itself by its own name. Names that aren't here are those of machines.
    pub names: BTreeMap<String, Vec<Ip>>,
    sent: u32,
}

impl std::fmt::Display for Packet {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        let text = String::from_utf8_lossy;
        match &self.what {
            PacketKind::ToPort(port, b) => write!(f, "from {} to {}:{port} {:?}", self.from, self.to, text(b)),
            PacketKind::Datagram(from, to, b) => write!(f, "from {from} to {to} {:?}", text(b)),
            PacketKind::Unreachable(from, to) => write!(f, "to {from}: nobody is at {to}"),
        }
    }
}

impl Network {
    pub fn send(&mut self, from: u32, to: u32, what: PacketKind) {
        self.sent += 1;
        self.travelling.push(Packet { number: self.sent, from, to, what, due: None });
    }

    pub fn find(&self, number: u32) -> Option<&Packet> {
        self.travelling.iter().find(|p| p.number == number)
    }

    pub fn take(&mut self, number: u32) -> Option<Packet> {
        let i = self.travelling.iter().position(|p| p.number == number)?;
        Some(self.travelling.remove(i))
    }

    pub fn takes(&self, from: u32, to: u32) -> i64 {
        self.latency.get(&(from, to)).copied().unwrap_or(0)
    }

    pub fn is_cut(&self, from: u32, to: u32) -> bool {
        self.cut.contains(&(from, to))
    }
}
