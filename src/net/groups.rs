//! Groups of datagram sockets (multicast): who is in one gets what anybody sends to its address, each a datagram of its
//! own that arrives at its own time, or never.
//!
//! As seen on Linux 6.18: a socket hears only the groups that it joined itself (the JDK asks for that), and by the
//! interface that it joined by. What goes out by the machine's own interface stays on the machine; what goes out by the
//! other comes back to it unless the sender has turned that off, and to the others unless its hops are none.
//! Simple: all machines are on one network, no router between them.

use crate::disk::Error;
use crate::net::sockets::{options, Address, Kind, Socket, Sockets};
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

/// That a socket is in a group, by one of the machine's two interfaces.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Membership {
    group: u32,
    /// By the one that leads to the machine itself.
    is_own: bool,
    /// It hears only these senders; or if not, all but these.
    only: bool,
    senders: BTreeSet<u32>,
}

/// What is to be done to a membership.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Change {
    Join,
    Leave,
    /// Not to hear a sender any more, and to hear it again.
    Block,
    Unblock,
}

impl Sockets {
    /// `by`: the address of an interface, or 0. `sender`: only this one is meant, or 0 for all.
    pub fn change_membership(&mut self, n: u32, what: Change, group: u32, by: u32, sender: u32) -> Result<(), Error> {
        let is_own = Ip::Four(by).is_loopback();
        if by != 0 && !is_own && by != self.ip {
            return Err("ENODEV");
        }
        let s = self.at(n);
        if !Ip::Four(group).is_group() || s.kind != Kind::Datagram {
            return Err("EINVAL");
        }
        let found = s.groups.iter().position(|m| (m.group, m.is_own) == (group, is_own));
        let done = match (what, found.map(|i| &mut s.groups[i])) {
            (Change::Join, None) => {
                let senders = Some(sender).filter(|s| *s != 0).into_iter().collect();
                s.groups.push(Membership { group, is_own, only: sender != 0, senders });
                true
            }
            (Change::Join, Some(_)) if sender == 0 => return Err("EADDRINUSE"),
            (Change::Join, Some(m)) if m.only => m.senders.insert(sender),
            (Change::Leave, Some(m)) if m.only && sender != 0 => m.senders.remove(&sender),
            (Change::Leave, Some(m)) if sender == 0 => {
                m.only = true;
                m.senders.clear();
                true
            }
            (Change::Block, Some(m)) if !m.only => m.senders.insert(sender),
            (Change::Unblock, Some(m)) if !m.only => m.senders.remove(&sender),
            (_, Some(_)) => return Err("EINVAL"),
            (Change::Leave, None) => false,
            (_, None) => return Err("EINVAL"),
        };
        // Who hears nobody has left.
        s.groups.retain(|m| !m.only || !m.senders.is_empty());
        if done {
            Ok(())
        } else {
            Err("EADDRNOTAVAIL")
        }
    }

    /// As whom a socket that has no address of its own speaks to a group: by the interface that it goes out by.
    pub(crate) fn speaks_to_groups_as(&self, s: &Socket) -> u32 {
        match s.options.get(&options::GROUPS_BY) {
            Some(by) if *by != 0 => *by as u32,
            _ => self.ip,
        }
    }

    /// Whether what this socket sends to a group from that address comes to this machine, and to the others.
    pub(crate) fn reaches(&self, n: u32, from: Address) -> (bool, bool) {
        let Some(s) = self.sockets.get(&n) else { return (false, false) };
        let option = |o| s.option(o, self.system).unwrap_or(1) != 0;
        let is_own = from.ip.is_loopback();
        // Windows asks the one who receives.
        (is_own || self.system.is_windows() || option(options::GROUPS_BACK), !is_own && option(options::GROUPS_HOPS))
    }

    /// One arrives, for all who are in the group. `is_back`: this machine sent it.
    pub fn datagram_to_group(&mut self, from: Address, to: Address, bytes: &[u8], is_back: bool) {
        let is_own = from.ip.is_loopback();
        let is_windows = self.system.is_windows();
        let (Some(group), Some(sender)) = (to.ip.four(), from.ip.four()) else { return };
        let hears = |s: &Socket| {
            let is_in =
                |m: &Membership| (m.group, m.is_own) == (group, is_own) && m.senders.contains(&sender) == m.only;
            let wants = !is_back || is_own || !is_windows || s.option(options::GROUPS_BACK, self.system) != Some(0);
            let mine = s.kind == Kind::Datagram && s.local.port == to.port && s.local.ip.covers(to.ip);
            mine && wants && s.remote.is_none_or(|r| r == from) && s.groups.iter().any(is_in)
        };
        let all: Vec<_> = self.sockets.iter().filter(|(_, s)| hears(s)).map(|(n, _)| *n).collect();
        for n in all {
            self.keeps_datagram(n, from, bytes.to_vec());
        }
    }
}
