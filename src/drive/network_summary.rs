//! What became of all data that was sent while a world was observed.

use std::collections::{BTreeSet, HashMap};
use std::fmt;
use std::hash::Hash;

use crate::drive::history::History;
use crate::guest::Stop;
use crate::net::sockets::Address;
use crate::os::Program;
use crate::world::World;

/// The bytes in one direction of a connection.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Flow {
    pub sender: Address,
    pub receiver: Address,
    pub written: usize,
    pub read: usize,
    /// In the receive buffer.
    pub unread: usize,
    /// In the sender's send buffer or on the network.
    pub in_flight: usize,
    /// An end was closed or reset before they were read.
    pub dropped: usize,
}

/// One distinct datagram, and how often each thing happened to it. Those with the same ports and data count as one.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Datagram {
    pub sender: u16,
    pub receiver: u16,
    pub data: Vec<u8>,
    pub sent: usize,
    pub failed: usize,
    pub received: usize,
    /// In flight or in the receive buffer.
    pub pending: usize,
    /// It went to a multicast group: each member can receive it once, or nobody.
    pub to_group: bool,
}

impl Datagram {
    pub fn is_never_sent(&self) -> bool {
        self.failed > 0 && self.sent == 0
    }

    pub fn is_resent(&self) -> bool {
        self.sent > 1
    }

    pub fn is_undelivered(&self) -> bool {
        self.sent > self.received + self.pending && !self.to_group
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Default)]
pub struct NetworkSummary {
    /// Of each direction of each connection that carried bytes.
    pub flows: Vec<Flow>,
    pub datagrams: Vec<Datagram>,
}

/// So many datagrams of each list are shown.
const MOST: usize = 10;
/// So many bytes of each.
const MOST_BYTES: usize = 40;

/// The number of each key, and the keys in the order in which they came.
struct Counts<K, const N: usize>(HashMap<K, [usize; N]>, Vec<K>);

impl<K: Hash + Eq + Clone, const N: usize> Counts<K, N> {
    fn add(&mut self, key: K, which: usize, n: usize) {
        let keys = &mut self.1;
        let counts = self.0.entry(key).or_insert_with_key(|k| {
            keys.push(k.clone());
            [0; N]
        });
        counts[which] += n;
    }
}

impl World {
    /// What became of the data: connections with the same addresses and ports count as one.
    pub fn network_summary(&self) -> NetworkSummary {
        self.summed_up(false)
    }

    /// The same. If the traffic is without what scripted processes read and wrote, their part comes from the other end's: then what
    /// they closed before they read it counts as read.
    pub(super) fn summed_up(&self, without_scripted: bool) -> NetworkSummary {
        let is_scripted = |m: u32| {
            let machine = &self.machines[m as usize];
            machine.processes.iter().any(|p| matches!(p.program, Program::Scripted(_)))
        };
        let scripted: Vec<u32> =
            (0..self.machines.len() as u32).filter(|m| without_scripted && is_scripted(*m)).collect();
        let is_unseen = |a: Address| scripted.iter().any(|m| self.machine_at(*m, a.ip) == Some(*m));
        let mut bytes = Counts::<(Address, Address), 2>(HashMap::new(), vec![]);
        let mut datagrams = Counts::<(u16, u16, &[u8]), 3>(HashMap::new(), vec![]);
        let mut to_groups = BTreeSet::new();
        for t in self.all_traffic() {
            let remote = t.remote.unwrap_or_default();
            let (from, to) = if t.sent { (t.local, remote) } else { (remote, t.local) };
            if !t.datagram {
                if t.refused.is_none() {
                    bytes.add((from, to), if t.sent { 0 } else { 1 }, t.bytes.len());
                }
                continue;
            }
            let key = (from.port, to.port, t.bytes.as_slice());
            datagrams.add(
                key,
                if t.refused.is_some() {
                    1
                } else if t.sent {
                    0
                } else {
                    2
                },
                1,
            );
            if t.sent && remote.ip.is_group() {
                to_groups.insert(key);
            }
        }
        let mut pending: HashMap<_, usize> = HashMap::new();
        for d in self.undelivered() {
            *pending.entry((d.from.port, d.to.port, d.bytes)).or_default() += 1;
        }
        let mut held: HashMap<_, [usize; 2]> = HashMap::new();
        for s in self.socket_states().iter().filter(|s| !s.datagram) {
            let Some(remote) = s.remote else { continue };
            held.entry((remote, s.local)).or_default()[0] += s.unread;
            held.entry((s.local, remote)).or_default()[1] += s.unsent;
        }
        let flow = |key: &(Address, Address)| {
            let ([mut written, mut read], [unread, in_flight]) =
                (bytes.0[key], held.get(key).copied().unwrap_or_default());
            if is_unseen(key.0) {
                written = written.max(read + unread + in_flight);
            }
            if is_unseen(key.1) {
                read = read.max(written.saturating_sub(unread + in_flight));
            }
            let dropped = written.saturating_sub(read + unread + in_flight);
            Flow { sender: key.0, receiver: key.1, written, read, unread, in_flight, dropped }
        };
        let datagram = |key: &(u16, u16, &[u8])| {
            let (data, [sent, failed, received]) = (key.2.to_vec(), datagrams.0[key]);
            let pending = pending.get(&(key.0, key.1, data.clone())).copied().unwrap_or(0);
            let (sender, receiver, to_group) = (key.0, key.1, to_groups.contains(key));
            Datagram { sender, receiver, data, sent, failed, received, pending, to_group }
        };
        NetworkSummary {
            flows: bytes.1.iter().map(flow).collect(),
            datagrams: datagrams.1.iter().map(datagram).collect(),
        }
    }
}

impl History {
    /// Of the whole history if it is kept, or else since the world was observed.
    pub fn network_summary(&mut self) -> Result<NetworkSummary, Stop> {
        match self.is_kept() {
            true => Ok(self.observed()?.summed_up(self.has_unknown())),
            false => Ok(self.world().network_summary()),
        }
    }
}

impl fmt::Display for Flow {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        write!(f, "{} -> {}: {} bytes written, {} read", self.sender, self.receiver, self.written, self.read)?;
        let parts = [(self.unread, "in receive buffer"), (self.in_flight, "in flight"), (self.dropped, "DROPPED")];
        parts.iter().filter(|p| p.0 > 0).try_for_each(|(n, what)| write!(f, ", {n} {what}"))
    }
}

impl fmt::Display for Datagram {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        let data = &self.data[..self.data.len().min(MOST_BYTES)];
        write!(f, "{} -> {} \"{}\"", self.sender, self.receiver, data.escape_ascii())?;
        if data.len() < self.data.len() {
            write!(f, "... ({} bytes)", self.data.len())?;
        }
        let Datagram { sent, failed, received, pending, .. } = self;
        write!(f, ": sent {sent}, failed {failed}, received {received}, pending {pending}")
    }
}

impl fmt::Display for NetworkSummary {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        let all = &self.datagrams;
        let mut lines: Vec<String> = self.flows.iter().map(Flow::to_string).collect();
        if !all.is_empty() {
            let sum = |of: fn(&Datagram) -> usize| all.iter().map(of).sum::<usize>();
            let (sent, received) = (sum(|d| d.sent), sum(|d| d.received));
            let (pending, failed) = (sum(|d| d.pending), sum(|d| d.failed));
            lines.push(format!("datagrams: {sent} sent, {received} received, {pending} pending, {failed} failed"));
        }
        type Is = fn(&Datagram) -> bool;
        let lists: [(&str, Is); 3] = [
            ("failed and never sent", Datagram::is_never_sent),
            ("resent", Datagram::is_resent),
            ("undelivered", Datagram::is_undelivered),
        ];
        for (title, is_in) in lists {
            let found: Vec<_> = all.iter().filter(|d| is_in(d)).collect();
            if found.is_empty() {
                continue;
            }
            lines.push(format!("{title}: {}", found.len()));
            lines.extend(found.iter().take(MOST).map(|d| format!("  {d}")));
            if found.len() > MOST {
                lines.push(format!("  and {} more", found.len() - MOST));
            }
        }
        f.write_str(if lines.is_empty() { "no data sent" } else { "" })?;
        f.write_str(&lines.join("\n"))
    }
}
