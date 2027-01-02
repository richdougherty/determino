//! Groups of datagram sockets (multicast): who is in one gets what anybody sends to its address, each a datagram of its
//! own that arrives at its own time, or never.
//!
//! As seen on Linux 6.18: a socket hears only the groups that it joined itself (the JDK asks for that), and by the
//! interface that it joined by. What goes out by the machine's own interface stays on the machine; what goes out by the
//! other comes back to it unless the sender has turned that off, and to the others unless its hops are none.
//! Of IPv6 the machine's own interface has no way to a group, though one can be joined there; and one that is for a
//! single interface (`ff01::`) never goes out.
//! Simple: all machines are on one network, no router between them. And what is to go out by the machine's own interface
//! comes from that one's address, whoever chose the interface by its number.

use crate::disk::Error;
use crate::guest::calls::{Address, Change, Kind};
use crate::net::sockets::{options, Socket, Sockets};
use determino_base::ip::Ip;
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;

/// That a socket is in a group, by one of the machine's two interfaces.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Membership {
    group: Ip,
    /// By the one that leads to the machine itself.
    is_own: bool,
    /// It hears only these senders; or if not, all but these.
    only: bool,
    senders: BTreeSet<Ip>,
}

impl Sockets {
    /// `by`: the address of IPv4 of an interface, or 0. `sender`: only this one is meant, if it is an address.
    pub fn change_membership(&mut self, n: u32, what: Change, group: Ip, by: u32, sender: Ip) -> Result<(), Error> {
        let is_own = Ip::Four(by).is_loopback();
        let is_six = !group.is_four();
        if by != 0 && !is_own && by != self.ip || is_six && !self.ipv6 {
            return Err("ENODEV");
        }
        let s = self.at(n);
        if !group.is_group() || s.kind != Kind::Datagram {
            return Err("EINVAL");
        }
        let found = s.groups.iter().position(|m| (m.group, m.is_own) == (group, is_own));
        let done = match (what, found.map(|i| &mut s.groups[i])) {
            (Change::Join, None) => {
                let senders = Some(sender).filter(|s| !s.is_any()).into_iter().collect();
                s.groups.push(Membership { group, is_own, only: !sender.is_any(), senders });
                true
            }
            (Change::Join, Some(_)) if sender.is_any() => return Err("EADDRINUSE"),
            (Change::Join, Some(m)) if m.only => m.senders.insert(sender),
            (Change::Leave, Some(m)) if m.only && !sender.is_any() => m.senders.remove(&sender),
            (Change::Leave, Some(m)) if sender.is_any() => {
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

    /// The same of IPv6.
    pub(crate) fn speaks_to_groups_of_six_as(&self, s: &Socket) -> Result<Ip, Error> {
        let by_own = match s.options.get(&options::GROUPS_BY_SIX) {
            Some(by) if *by != 0 => *by == 1,
            _ => s.options.get(&options::GROUPS_BY).is_some_and(|by| Ip::Four(*by as u32).is_loopback()),
        };
        self.six().filter(|_| !by_own).ok_or("ENETUNREACH")
    }

    /// Whether what this socket sends to a group from that address comes to this machine, and to the others.
    pub fn reaches(&self, n: u32, from: Address, to: Ip) -> (bool, bool) {
        let Some(s) = self.sockets.get(&n) else { return (false, false) };
        let option = |o| s.option(o, self.system).unwrap_or(1) != 0;
        let is_own = from.ip.is_loopback();
        if let Ip::Six(first, _) = to {
            // Nobody believes one that says it comes from there.
            let own = |six, four| s.options.get(&six).map_or(option(four), |v| *v != 0);
            let goes = own(options::GROUPS_HOPS_SIX, options::GROUPS_HOPS) && first >> 48 & 0xf > 1;
            return (!is_own && own(options::GROUPS_BACK_SIX, options::GROUPS_BACK), !is_own && goes);
        }
        // Windows asks the one who receives.
        (is_own || self.system.is_windows() || option(options::GROUPS_BACK), !is_own && option(options::GROUPS_HOPS))
    }

    /// One arrives, for all who are in the group. `is_back`: this machine sent it.
    pub fn datagram_to_group(&mut self, from: Address, to: Address, bytes: &[u8], is_back: bool) {
        for n in self.receivers_in_group(from, to, is_back) {
            self.keeps_datagram(n, from, bytes.to_vec());
        }
    }

    pub fn receivers_in_group(&self, from: Address, to: Address, is_back: bool) -> Vec<u32> {
        let is_own = from.ip.is_loopback();
        let is_windows = self.system.is_windows();
        let (group, sender) = (to.ip, from.ip);
        let all = if group.is_four() { options::GROUPS_ALL } else { options::GROUPS_ALL_SIX };
        let is_joined = self.sockets.values().any(|s| s.groups.iter().any(|m| (m.group, m.is_own) == (group, is_own)));
        let hears = |s: &Socket| {
            let is_in =
                |m: &Membership| (m.group, m.is_own) == (group, is_own) && m.senders.contains(&sender) == m.only;
            let wants = !is_back || is_own || !is_windows || s.option(options::GROUPS_BACK, self.system) != Some(0);
            let mine = s.kind == Kind::Datagram && s.local.port == to.port && s.local.ip.covers(to.ip);
            let heard = match s.groups.iter().any(|m| (m.group, m.is_own) == (group, is_own)) {
                true => s.groups.iter().any(is_in),
                false => s.has(all) && is_joined,
            };
            mine && wants && s.remote.is_none_or(|r| r == from) && heard
        };
        self.sockets.iter().filter(|(_, s)| hears(s)).map(|(n, _)| *n).collect()
    }
}
