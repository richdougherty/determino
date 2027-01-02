//! What goes from one machine to another, and from one socket of a machine to another: when it can arrive, what it does there,
//! and who has which name. The networks and the sockets themselves are in [`crate::net`].

use super::{Step, World};
use crate::disk::system::System;
use crate::guest::{Answer, Bytes, NetCall, Request, Stop};
use crate::net::sockets::{events, Address, Kind, Socket, State, REPEATS};
use crate::net::{Bandwidth, Packet, PacketKind};
use crate::os::{Machine, Thing};
use determino_base::clock::{Clock, Deadline};
use determino_base::ip::Ip;

/// How many bytes of a connection go over a link of some bandwidth at a time: what is in a packet of Ethernet's size.
const SEGMENT: usize = 1460;

/// What can happen to what a socket has sent, and to the socket.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Next {
    /// Its request for a connection comes to this machine.
    Request(u32),
    /// What stands next arrives at the other end, there or gone.
    More(u32, u32),
    /// One of these, but it is still on its way: until then, on the clock of the machine that sent it.
    Later(i64),
    Nothing,
}

impl World {
    /// The machine that has this address, for one that asks from there.
    pub fn machine_at(&self, from: u32, ip: Ip) -> Option<u32> {
        if self.machines.get(from as usize).is_some_and(|m| m.sockets.is_itself(ip)) {
            return Some(from);
        }
        self.machines.iter().position(|m| m.sockets.is_known_as(ip)).map(|m| m as u32)
    }

    /// Whether this address is the host's to reach for that machine: no emulated machine has it, or it is the machine's own and
    /// nobody listens there.
    pub(crate) fn routed_to_host(&self, m: u32, to: Address) -> bool {
        self.passthrough_machine == Some(m)
            && match self.machine_at(m, to.ip) {
                None => true,
                Some(other) => other == m && !self.machines[m as usize].sockets.has_listener(to),
            }
    }

    /// Injects a datagram with any sender address. It arrives by a network step, like any
    /// other datagram. The sender's address need not belong to a machine; if it doesn't, the datagram starts next to the receiver.
    pub fn inject_datagram(&mut self, from: Address, to: Address, bytes: &[u8]) -> Result<(), String> {
        let named = |ip: Ip| self.machines.iter().position(|m| !ip.is_loopback() && m.sockets.is_known_as(ip));
        let (by, there) = (named(from.ip), named(to.ip));
        let all: Vec<_> = match there {
            Some(m) => vec![m],
            None if to.ip.is_group() => (0..self.machines.len()).filter(|m| Some(*m) != by).collect(),
            None => return Err(format!("no machine has the address {}", to.ip)),
        };
        for m in all {
            let what = PacketKind::Datagram(from, to, bytes.to_vec());
            self.network.send(by.unwrap_or(m) as u32, m as u32, what);
        }
        // No step sent it, and its way begins now.
        self.stamps_what_was_sent();
        Ok(())
    }

    fn next_of(&self, m: u32, s: u32) -> Next {
        let Some(machine) = self.machines.get(m as usize) else { return Next::Nothing };
        let Some(socket) = machine.sockets.sockets.get(&s).filter(|s| s.kind == Kind::Stream) else {
            return Next::Nothing;
        };
        if socket.state == State::Connecting {
            let to = socket.remote.and_then(|r| self.machine_at(m, r.ip));
            return match to {
                Some(_) if socket.remote.is_some_and(|r| self.routed_to_host(m, r)) => Next::Nothing,
                Some(to) if !self.is_apart(m, to) && !self.takes_request(to, socket.remote).is_empty() => {
                    // There, and the answer back.
                    let took = self.network.takes(m, to) + self.network.takes(to, m);
                    match socket.since.saturating_add(took) {
                        due if took > 0 && self.left(m, Some(due)) != Some(0) => Next::Later(due),
                        _ => Next::Request(to),
                    }
                }
                _ => Next::Nothing,
            };
        }
        let Some((to, other)) = socket.peer.filter(|_| !socket.way.is_empty()) else { return Next::Nothing };
        let there = &self.machines[to as usize].sockets;
        if self.network.is_cut(m, to) || !there.lets_in(other, &socket.way) {
            return Next::Nothing;
        }
        match socket.way.due.first() {
            Some(due) if self.left(m, Some(due)) != Some(0) => Next::Later(due),
            _ => Next::More(to, other),
        }
    }

    /// When what this socket has sent next arrives, if it is still on its way.
    pub(crate) fn arrives_at(&self, m: u32, s: u32) -> Option<i64> {
        match self.next_of(m, s) {
            Next::Later(due) => Some(due),
            Next::Request(_) | Next::More(..) | Next::Nothing => None,
        }
    }

    /// In how many cycles the machine's monotonic clock says that. None: it never does.
    pub(crate) fn left(&self, m: u32, due: Option<i64>) -> Option<u64> {
        let Some(at) = due else { return Some(0) };
        let machine = &self.machines[m as usize];
        machine.clocks.left(&machine.counter, Deadline { clock: Clock::Monotonic, at })
    }

    /// How many of the things that the socket has sent can arrive by now.
    fn ready(&self, m: u32, s: u32) -> usize {
        let machine = &self.machines[m as usize];
        let way = &machine.sockets.sockets[&s].way;
        way.due.ready(way.length(), machine.clocks.read(&machine.counter, Clock::Monotonic))
    }

    /// From now on the link carries so many bytes in a second. 0: as many as there are.
    pub(crate) fn sets_bandwidth(&mut self, from: u32, to: u32, bytes_per_second: u64) -> bool {
        if from.max(to) as usize >= self.machines.len() || from == to {
            return false;
        }
        self.stamps();
        if bytes_per_second == 0 {
            self.network.bandwidth.remove(&(from, to));
        } else {
            let busy = self.network.bandwidth.get(&(from, to)).map_or(i64::MIN, |b| b.busy);
            self.network.bandwidth.insert((from, to), Bandwidth { bytes_per_second, busy });
        }
        true
    }

    /// From now on what the one machine sends takes so long to the other.
    pub(crate) fn sets_latency(&mut self, from: u32, to: u32, nanoseconds: u64) -> bool {
        if from.max(to) as usize >= self.machines.len() || from == to {
            return false;
        }
        // What is on its way has the times of before.
        self.stamps();
        let n = i64::try_from(nanoseconds).unwrap_or(i64::MAX);
        if n == 0 {
            self.network.latency.remove(&(from, to));
        } else {
            self.network.latency.insert((from, to), n);
        }
        true
    }

    /// After each step. A machine that reset a connection to another machine couldn't know how much room that end had:
    /// only so much of what it had sent can be on its way, as a sender has no more on the wire than the receiver said it
    /// has room for.
    pub(super) fn cuts_what_was_reset(&mut self) {
        for m in 0..self.machines.len() {
            for s in std::mem::take(&mut self.machines[m].sockets.reset_to_elsewhere) {
                let peer = self.machines[m].sockets.sockets.get(&s).and_then(|s| s.peer);
                let Some((to, other)) = peer.filter(|p| p.0 as usize != m) else { continue };
                let there = self.machines.get(to as usize).map(|t| &t.sockets);
                let is_its_end = |o: &Socket| o.peer == Some((m as u32, s));
                if let Some(room) =
                    there.filter(|t| t.sockets.get(&other).is_some_and(is_its_end)).map(|t| t.room(other))
                {
                    self.machines[m].sockets.had_room_there(s, room);
                }
            }
        }
    }

    /// After each step.
    pub(super) fn stamps_what_was_sent(&mut self) {
        if self.network.is_timed() {
            self.stamps();
        }
    }

    /// Whatever was sent and has no time yet can arrive when its link has taken what it takes.
    fn stamps(&mut self) {
        let network = &mut self.network;
        let time = |m: &Machine| m.clocks.read(&m.counter, Clock::Monotonic);
        let now: Vec<i64> = self.machines.iter().map(time).collect();
        let due = |takes: i64, m: u32| if takes == 0 { i64::MIN } else { now[m as usize].saturating_add(takes) };
        for i in 0..network.travelling.len() {
            let (from, to) = (network.travelling[i].from, network.travelling[i].to);
            if network.travelling[i].due.is_none() {
                let bytes = match &network.travelling[i].what {
                    PacketKind::ToPort(_, b) | PacketKind::Datagram(_, _, b) => b.len(),
                    PacketKind::Unreachable(..) => 0,
                };
                let at = network.arrives(from, to, bytes, now[from as usize]);
                network.travelling[i].due = Some(at.unwrap_or(i64::MIN));
            }
        }
        for (m, machine) in (0..).zip(&mut self.machines) {
            for s in machine.sockets.sockets.values_mut() {
                let Some((other, _)) = s.peer.filter(|_| s.kind == Kind::Stream) else { continue };
                let at = due(network.takes(m, other), m);
                let length = s.way.length();
                // Over a link of some bandwidth, in segments one after the other.
                while network.bandwidth.contains_key(&(m, other)) && s.way.due.count() < length {
                    let n = (length - s.way.due.count()).min(SEGMENT);
                    let at = network.arrives(m, other, n, now[m as usize]).expect("it takes time");
                    s.way.due.stamp(s.way.due.count() + n, at);
                }
                s.way.due.stamp(length, at);
                if s.way.reset {
                    s.way.reset_due.get_or_insert(at);
                }
                if s.refused {
                    s.refused_due.get_or_insert(due(network.takes(other, m), m));
                }
            }
        }
    }

    /// Nothing gets through from there to there any more. A kernel's patience begins with that: before, it had its answers.
    pub(crate) fn cuts(&mut self, from: u32, to: u32) -> bool {
        let is_new = (from.max(to) as usize) < self.machines.len() && from != to;
        let was_apart = self.is_apart(from, to);
        if !is_new || !self.network.cut.insert((from, to)) {
            return false;
        }
        if !was_apart {
            self.hears_again(from, to, false);
        }
        true
    }

    /// Things get through again; once both ways are whole, each end hears of all that has arrived.
    pub(crate) fn mends(&mut self, from: u32, to: u32) -> bool {
        let was_cut = self.network.cut.remove(&(from, to));
        if was_cut && !self.is_apart(from, to) {
            self.hears_again(from, to, true);
            self.notice(&[from, to]);
        }
        was_cut
    }

    /// The connections between the two: their patience begins now, if they have sent something; and, or not, it is answered.
    fn hears_again(&mut self, a: u32, b: u32, is_answered: bool) {
        for (m, other) in [(a, b), (b, a)] {
            let machine = &mut self.machines[m as usize];
            let now = machine.clocks.read(&machine.counter, Clock::Monotonic);
            let system = machine.system;
            let is_theirs = |s: &Socket| {
                let is_connected = s.kind == Kind::Stream && s.state != State::Connecting;
                let waits = !s.way.is_answered() || (!is_answered && s.keeps_alive(system).is_some());
                is_connected && s.peer.is_some_and(|p| p.0 == other) && waits
            };
            let all: Vec<u32> = machine.sockets.sockets.iter().filter(|s| is_theirs(s.1)).map(|s| *s.0).collect();
            for s in all {
                match is_answered {
                    true => machine.sockets.ack_sent(s, now),
                    false => machine.sockets.at(s).since = now,
                }
            }
        }
    }

    /// Asking and answering needs both ways.
    fn is_apart(&self, a: u32, b: u32) -> bool {
        self.network.is_cut(a, b) || self.network.is_cut(b, a)
    }

    /// The listeners there that it can come to.
    fn takes_request(&self, to: u32, address: Option<Address>) -> Vec<u32> {
        address.map_or(vec![], |a| self.machines[to as usize].sockets.takes_request(a))
    }

    /// Whether a reset that is on its way to this socket can arrive.
    fn reset_comes(&self, m: u32, s: u32) -> bool {
        let Some(socket) = self.machines.get(m as usize).and_then(|m| m.sockets.sockets.get(&s)) else { return false };
        let Some((from, other)) = socket.peer.filter(|_| socket.kind == Kind::Stream) else { return false };
        let there = &self.machines[from as usize];
        let is_later = |o: &Socket| o.way.end && there.rules().ends_before_it_resets;
        let came = |of: u32, due: Option<i64>| self.left(of, due) == Some(0);
        let sends = |o: &Socket| o.way.reset && !is_later(o) && came(from, o.way.reset_due);
        let sent = there.sockets.sockets.get(&other).is_some_and(sends);
        ((socket.refused && came(m, socket.refused_due)) || sent) && !self.network.is_cut(from, m)
    }

    /// Until when a socket's kernel goes on sending what doesn't get through.
    pub(crate) fn patience(&self, m: u32, s: u32) -> Option<Deadline> {
        let machine = self.machines.get(m as usize)?;
        let socket = machine.sockets.sockets.get(&s).filter(|s| s.kind == Kind::Stream)?;
        let until = |time: i64| Some(Deadline { clock: Clock::Monotonic, at: socket.since.saturating_add(time) });
        if socket.state == State::Connecting {
            return if matches!(self.next_of(m, s), Next::Nothing | Next::Later(_)) {
                until(machine.sockets.request_time())
            } else {
                None
            };
        }
        if let (Some(time), Some((to, other))) = (machine.sockets.answer_time(socket), socket.peer) {
            let is_gone = !self.machines[to as usize].sockets.sockets.contains_key(&other);
            return if is_gone || self.is_apart(m, to) { until(time) } else { None };
        }
        if let Some((after, answers)) = socket.keeps_alive(machine.system) {
            // Simple: it counts from when the other end got out of reach, which is the latest that the question comes.
            return match socket.peer {
                Some((to, _)) if self.is_apart(m, to) => until(after.saturating_add(answers)),
                Some(_) if self.is_forgotten(socket) => until(after),
                _ => None,
            };
        }
        let (to, _) = socket.peer.filter(|_| !socket.way.is_answered() && !socket.way.reset)?;
        // Who has no room for more answers all the same.
        if self.is_apart(m, to) {
            until(REPEATS)
        } else {
            None
        }
    }

    /// The machine of the other end has lost its power since, and knows nothing of the connection. Nobody told this one.
    fn is_forgotten(&self, socket: &Socket) -> bool {
        let is_gone = |(to, other): (u32, u32)| !self.machines[to as usize].sockets.sockets.contains_key(&other);
        !socket.end && !socket.refused && socket.peer.is_some_and(is_gone)
    }

    /// That machine has just lost its power: who asks whether it is there counts from now.
    pub(crate) fn is_out_of_reach(&mut self, lost: u32) {
        for m in (0..self.machines.len() as u32).filter(|m| *m != lost && !self.is_apart(*m, lost)).collect::<Vec<_>>()
        {
            let machine = &mut self.machines[m as usize];
            let now = machine.clocks.read(&machine.counter, Clock::Monotonic);
            for s in machine.sockets.sockets.values_mut() {
                if s.peer.is_some_and(|p| p.0 == lost) && s.keeps_alive(machine.system).is_some() {
                    s.since = now;
                }
            }
        }
    }

    /// What can happen to the sockets by themselves, and the cycles until a kernel's patience ends.
    pub(crate) fn sockets_can(&self, out: &mut Vec<Step>, ticks: &mut Vec<Step>) {
        for (m, machine) in (0..).zip(&self.machines) {
            for (s, socket) in &machine.sockets.sockets {
                let s = *s;
                let mut waits = |of: u32, due| {
                    let left = self.left(of, due).filter(|n| *n > 0 && !self.machines[of as usize].counter.is_set);
                    ticks.extend(left.map(|n| Step::Tick(of, n)));
                };
                if socket.way.reset {
                    waits(m, socket.way.reset_due);
                }
                if socket.refused {
                    waits(m, socket.refused_due);
                }
                match self.next_of(m, s) {
                    Next::Nothing => {}
                    Next::Later(due) => waits(m, Some(due)),
                    Next::More(..) if !socket.way.greeting && self.ready(m, s).min(socket.way.bytes.len()) > 1 => {
                        out.extend([Step::Arrive(m, s, 0), Step::Arrive(m, s, 1)]);
                    }
                    Next::Request(to) => {
                        out.extend(self.takes_request(to, socket.remote).into_iter().map(|l| Step::Arrive(m, s, l)));
                    }
                    _ => out.push(Step::Arrive(m, s, 0)),
                }
                if self.reset_comes(m, s) {
                    out.push(Step::Reset(m, s));
                }
                if let Some(d) = self.patience(m, s) {
                    match machine.clocks.left(&machine.counter, d) {
                        Some(0) => out.push(Step::GiveUp(m, s)),
                        _ if machine.counter.is_set => {}
                        n => ticks.extend(n.map(|n| Step::Tick(m, n))),
                    }
                }
            }
        }
    }

    /// The first arrival that can be, if there is any.
    pub(crate) fn arriving(&self) -> Option<Step> {
        for (m, machine) in (0..).zip(&self.machines) {
            for (s, socket) in &machine.sockets.sockets {
                match self.next_of(m, *s) {
                    Next::Nothing | Next::Later(_) => {}
                    Next::Request(to) => {
                        return self.takes_request(to, socket.remote).first().map(|l| Step::Arrive(m, *s, *l));
                    }
                    Next::More(..) => return Some(Step::Arrive(m, *s, 0)),
                }
                if self.reset_comes(m, *s) {
                    return Some(Step::Reset(m, *s));
                }
            }
        }
        // A datagram to the machine itself: the kernel hands it over within the call that sends it, and so it does with
        // the answer that nobody has that port. One to a group, or one that takes time, travels like those to others.
        // Not one that a script sent in the name of an address that no machine has: it starts next to the receiver, and
        // comes by a step of the network like any other.
        let own = |m: u32, ip: Ip| ip.is_loopback() || self.machines[m as usize].sockets.is_known_as(ip);
        let to_itself = |p: &&Packet| {
            let is_one = match &p.what {
                PacketKind::Datagram(from, there, _) => !there.ip.is_group() && own(p.to, from.ip),
                PacketKind::Unreachable(from, _) => own(p.to, from.ip),
                PacketKind::ToPort(..) => false,
            };
            is_one && p.from == p.to && !self.network.is_cut(p.from, p.to) && self.left(p.from, p.due) == Some(0)
        };
        self.network.travelling.iter().find(to_itself).map(|p| Step::Deliver(p.number))
    }

    /// The next of what this socket has sent arrives. Of a request `n` says at which listener of that port. Of the rest: so many bytes, or all that the other end has room for; and with
    /// the last of them the end, if that is next.
    pub(crate) fn arrives(&mut self, m: u32, s: u32, n: u32) -> bool {
        let next = self.next_of(m, s);
        let now = |m: &Machine| m.clocks.read(&m.counter, Clock::Monotonic);
        match next {
            Next::Nothing | Next::Later(_) => return false,
            Next::Request(to) => {
                let caller = &self.machines[m as usize].sockets.sockets[&s];
                let (from, there) = (caller.local, caller.remote.expect("it asks for one"));
                if !self.takes_request(to, Some(there)).contains(&n) {
                    return false;
                }
                let came = self.machines[to as usize].sockets.request(from, there, (m, s), n);
                let machine = &mut self.machines[m as usize];
                let time = now(machine);
                match came {
                    Err(_) => return false,
                    Ok(None) => machine.sockets.reset(s),
                    Ok(Some(new)) => {
                        let there = &mut self.machines[to as usize];
                        there.sockets.at(new).since = now(there);
                        let machine = &mut self.machines[m as usize];
                        let caller = machine.sockets.at(s);
                        (caller.state, caller.peer) = (State::Connected, Some((to, new)));
                        caller.way.greeting = true;
                        caller.since = time;
                    }
                }
                self.notice(&[m, to]);
            }
            Next::More(to, other) => {
                let ready = self.ready(m, s);
                let most = self.machines[to as usize].taken_in(other, n as usize).min(ready);
                let is_there = self.machines[to as usize].sockets.sockets.contains_key(&other);
                let is_heard = !self.network.is_cut(to, m);
                let socket = self.machines[m as usize].sockets.at(s);
                let (has_ended, way) = (socket.end, &mut socket.way);
                if way.reset && !is_there {
                    // Both ends have gone, and nobody asks what the reset was about.
                    *way = Default::default();
                }
                let greeting = std::mem::take(&mut way.greeting);
                let (bytes, urgent) = if greeting { (vec![], vec![]) } else { way.takes(most) };
                let is_ready = way.bytes.is_empty() && ready > bytes.len();
                let end = !greeting && is_ready && n == 0 && std::mem::take(&mut way.end);
                way.due.took(greeting as usize + bytes.len() + end as usize);
                let sent = bytes.len() + end as usize;
                // Who has had the other's end knows that it went in order, and then it has nothing to say to ours.
                let had = greeting || !bytes.is_empty() || (end && !has_ended);
                let is_there = self.machines[to as usize].sockets.deliver(other, greeting, bytes, &urgent, end);
                let machine = &mut self.machines[m as usize];
                if !is_there && had {
                    machine.sockets.at(s).refused = true;
                }
                if is_heard {
                    let time = now(machine);
                    machine.sockets.ack_sent(s, time);
                } else {
                    machine.sockets.at(s).way.unanswered += sent;
                }
                self.notice(&[m, to]);
            }
        }
        true
    }

    /// A reset arrives at this socket.
    pub(crate) fn is_reset(&mut self, m: u32, s: u32) -> bool {
        if !self.reset_comes(m, s) {
            return false;
        }
        let (from, other) = self.machines[m as usize].sockets.at(s).peer.expect("it came from there");
        self.machines[m as usize].sockets.reset(s);
        let there = &mut self.machines[from as usize].sockets;
        if there.sockets.contains_key(&other) {
            there.forgets_way(other);
        }
        self.notice(&[m, from]);
        true
    }

    /// What it does when its patience ends is to ask, and the other machine, which has forgotten it, answers with a reset.
    pub(crate) fn asks_in_vain(&self, m: u32, s: u32) -> bool {
        let Some(machine) = self.machines.get(m as usize) else { return false };
        machine.sockets.sockets.get(&s).is_some_and(|socket| {
            let is_near = socket.peer.is_some_and(|p| !self.is_apart(m, p.0));
            is_near && self.is_forgotten(socket) && socket.keeps_alive(machine.system).is_some()
        })
    }

    pub(crate) fn gives_up(&mut self, m: u32, s: u32) -> bool {
        let Some(d) = self.patience(m, s) else { return false };
        let machine = &self.machines[m as usize];
        if !machine.clocks.reached(&machine.counter, d) {
            return false;
        }
        let asks = self.asks_in_vain(m, s);
        let machine = &mut self.machines[m as usize];
        if asks {
            machine.sockets.at(s).refused = true;
            return true;
        }
        machine.sockets.fail_timeout(s, "ETIMEDOUT");
        machine.notice();
        true
    }

    fn notice(&mut self, all: &[u32]) {
        all.iter().for_each(|m| self.machines[*m as usize].notice());
    }

    /// The packet arrives, and stays on its way too if it comes twice.
    pub(crate) fn delivers(&mut self, number: u32, twice: bool) -> bool {
        let Some(p) = self.network.find(number).cloned() else { return false };
        let is_there = !self.network.is_cut(p.from, p.to) && self.left(p.from, p.due) == Some(0);
        if !is_there || (twice && !self.network.lossy) {
            return false;
        }
        if !twice {
            self.network.take(number);
        }
        let to = &mut self.machines[p.to as usize];
        match p.what {
            PacketKind::ToPort(port, bytes) => to.inbox.entry(port).or_default().push_back(bytes),
            PacketKind::Datagram(from, there, bytes) if there.ip.is_group() => {
                to.sockets.datagram_to_group(from, there, &bytes, p.from == p.to);
            }
            PacketKind::Datagram(from, there, bytes) => {
                let is_there = to.sockets.datagram(from, there, bytes);
                // An injected one can name a sender that no machine is, who can't be told.
                let has_sent = from.ip.is_loopback() || self.machines[p.from as usize].sockets.is_known_as(from.ip);
                if !is_there && has_sent {
                    self.network.send(p.to, p.from, PacketKind::Unreachable(from, there));
                }
            }
            PacketKind::Unreachable(from, there) => to.sockets.unreachable(from, there),
        }
        self.notice(&[p.to]);
        true
    }

    /// The oldest datagram that can arrive now at this open socket, or at one that this selector watches for something to
    /// read. The word that nobody has a port is one too. If there is none, and one of these is for datagrams: the oldest
    /// that can arrive anywhere, as what is asked for may be the answer to it.
    pub(crate) fn datagram_for(&self, m: u32, open: u32) -> Option<u32> {
        let machine = &self.machines[m as usize];
        let socket = |open: &u32| match machine.open.get(open)?.thing {
            Thing::Socket(s) => Some(s),
            _ => None,
        };
        let sockets = &machine.sockets;
        let asked: Vec<u32> = match machine.open.get(&open)?.thing {
            Thing::Socket(s) => vec![s],
            Thing::Watch(w) => {
                let reads = sockets.watches[&w].interests.iter().filter(|i| i.wants() & events::IN != 0);
                reads.filter_map(|i| socket(&i.open)).collect()
            }
            Thing::Queue(q) => {
                let reads = sockets.queues[&q].entries.iter().filter(|e| !e.writes);
                reads.filter_map(|e| socket(&e.open)).collect()
            }
            _ => return None,
        };
        let is_for = |p: &Packet| {
            let gets = |n: Option<u32>| n.is_some_and(|n| asked.contains(&n));
            p.to == m
                && match &p.what {
                    PacketKind::ToPort(..) => false,
                    PacketKind::Datagram(from, there, _) if there.ip.is_group() => {
                        sockets.receivers_in_group(*from, *there, p.from == p.to).into_iter().any(|n| gets(Some(n)))
                    }
                    PacketKind::Datagram(from, there, _) => gets(sockets.receiver(*from, *there)),
                    PacketKind::Unreachable(from, there) => gets(sockets.told_unreachable(*from, *there)),
                }
        };
        let can = |p: &&Packet| !self.network.is_cut(p.from, p.to) && self.left(p.from, p.due) == Some(0);
        let of_datagrams = |n: &u32| sockets.sockets.get(n).is_some_and(|s| s.kind == Kind::Datagram);
        if !asked.iter().any(of_datagrams) {
            return None;
        }
        // Those for others come after all that are for these.
        self.network.travelling.iter().filter(can).map(|p| (!is_for(p), p.number)).min().map(|p| p.1)
    }

    /// From now on a name has these addresses, the first first; or nobody knows it, if there are none.
    pub fn set_addresses(&mut self, name: &str, addresses: &[String]) -> Result<(), String> {
        let of = |a: &String| {
            let bytes = match a.parse::<std::net::IpAddr>() {
                Ok(std::net::IpAddr::V4(a)) => a.octets().to_vec(),
                Ok(std::net::IpAddr::V6(a)) => a.octets().to_vec(),
                Err(_) => vec![],
            };
            Ip::of_bytes(&bytes)
                .ok_or_else(|| format!("{a:?} is not a valid IP address (e.g. \"10.0.0.1\" or \"fd00::1\")"))
        };
        let all = addresses.iter().map(of).collect::<Result<_, _>>()?;
        self.network.names.insert(name.to_lowercase(), all);
        Ok(())
    }

    /// A datagram arrives with a wrong checksum. Linux looks at once if it is a short one, and throws it away. Else it looks
    /// when somebody reads it, or, of a socket whose reads wait, asks for it: only who doesn't wait is told that there is
    /// something to read, and then finds nothing. Measured on Linux 6.18; of others nothing is known here.
    pub(crate) fn damages(&mut self, number: u32) -> bool {
        const LOOKS_AT_ONCE: usize = 76;
        let Some(p) = self.network.find(number).cloned() else { return false };
        let late = self.left(p.from, p.due) != Some(0);
        let to = &mut self.machines[p.to as usize];
        let PacketKind::Datagram(from, there, bytes) = p.what else { return false };
        if self.network.is_cut(p.from, p.to) || late || to.system != System::Linux || there.ip.is_group() {
            return false;
        }
        self.network.take(number);
        if bytes.len() + 8 > LOOKS_AT_ONCE {
            to.gets_damaged(from, there);
        }
        self.notice(&[p.to]);
        true
    }

    /// What a thread asks that is not its machine's alone. None: it is.
    pub(crate) fn asks(&mut self, (m, p, t): (u32, u32, u32), r: &Request) -> Result<Option<Answer>, Stop> {
        let machine = &mut self.machines[m as usize];
        let text = |b: &Bytes| String::from_utf8_lossy(&machine.processes[p as usize].bytes(t, b)).into_owned();
        Ok(Some(match r {
            Request::Send { machine: to, port, bytes } => {
                let bytes = machine.processes[p as usize].bytes(t, bytes);
                if *to as usize >= self.machines.len() {
                    return crate::guest::stop(format!("packet to unknown machine {to}"));
                }
                self.network.send(m, *to, PacketKind::ToPort(*port, bytes));
                Answer::Done
            }
            // As if each machine had a file with the names of all.
            Request::LookUp(name) => {
                let name = text(name);
                let own = |m: &&Machine| m.name.eq_ignore_ascii_case(&name);
                let itself = self.machines.get(m as usize).filter(own);
                if let (None, Some(all)) = (itself, self.network.names.get(&name.to_lowercase())) {
                    return Ok(Some(Answer::Addresses(all.clone())));
                }
                let there = itself.or_else(|| self.machines.iter().find(own));
                Answer::Addresses(match there {
                    _ if name.eq_ignore_ascii_case("localhost") => {
                        let six = self.machines[m as usize].sockets.ipv6.then_some(Ip::ANY_SIX.loopback());
                        six.into_iter().chain([Ip::default().loopback()]).collect()
                    }
                    Some(m) => m.sockets.six().into_iter().chain([Ip::Four(m.sockets.ip)]).collect(),
                    None => vec![],
                })
            }
            Request::NameOf(ip) => {
                let name = match self.machines.iter().find(|m| m.sockets.is_known_as(*ip)) {
                    _ if ip.is_loopback() => "localhost".into(),
                    Some(m) => m.name.clone(),
                    None => return Ok(Some(Answer::Error("ENOENT".into()))),
                };
                Answer::Bytes(name.into_bytes())
            }
            Request::Write { .. } | Request::Net { call: NetCall::Send { .. }, .. } => match machine.sends(p, t, r) {
                Ok(None) => return Ok(None),
                Err(e) => Answer::Error(e.into()),
                Ok(Some((s, from, to, bytes))) => {
                    let n = bytes.len() as i64;
                    // Something new can arrive: see `World::deliver_after`.
                    machine.served.0 += 1;
                    if to.ip.is_group() {
                        let (itself, others) = machine.sockets.reaches(s, from, to.ip);
                        for other in (0..self.machines.len() as u32).filter(|o| if *o == m { itself } else { others }) {
                            self.network.send(m, other, PacketKind::Datagram(from, to, bytes.clone()));
                        }
                        return Ok(Some(Answer::Word(n)));
                    }
                    // To nobody's address it goes all the same, and is never heard of.
                    if let Some(other) = self.machine_at(m, to.ip) {
                        self.network.send(m, other, PacketKind::Datagram(from, to, bytes));
                    }
                    Answer::Word(n)
                }
            },
            _ => return Ok(None),
        }))
    }
}
