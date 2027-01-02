//! The kernel's calls about what isn't a file: see [`crate::net::sockets`].

use crate::disk::{About, Error, Place};
use crate::guest::{Answer, Bytes, CreateKind, IoTarget, NetCall, PortCall, Request};
use crate::memory::Key;
use crate::net::sockets::{events, options, Address, Kind, Outcome, Sockets, State, Waits};
use crate::net::sockets::{happens, Act, Begun, Completion};
use crate::os::{flags, Call, Machine, Open, Thing};
use determino_base::clock::{Clock, Deadline};
use determino_base::ip::Ip;

/// As many of Linux's `epoll` may watch each other in a row.
const MOST_WATCHES: u32 = 5;

/// What can be said of an open thing now, for `poll` and `epoll`.
fn events_of(open: &std::collections::BTreeMap<u32, Open>, sockets: &Sockets, n: u32) -> u32 {
    let always = events::IN | events::OUT;
    match open.get(&n).map(|o| &o.thing) {
        None => events::NO_NUMBER,
        Some(Thing::Socket(s)) => sockets.socket_events(*s),
        Some(Thing::Pipe { of, writes }) => sockets.pipe_events(*of, *writes),
        Some(Thing::Counter(c)) => events::OUT | if sockets.counters[c] > 0 { events::IN } else { 0 },
        // Simple: one that watches another says that there is something, as soon as there is.
        Some(Thing::Watch(w)) if sockets.has_any(*w, |s, n| events_of(open, s, n)) => events::IN,
        Some(Thing::Watch(_)) => 0,
        Some(Thing::Queue(q)) if sockets.has_queued(*q, |s, n, writes| tells_queue(open, s, n, writes)) => events::IN,
        Some(Thing::Changes(c)) if !sockets.changes[c].events.is_empty() => events::IN,
        Some(Thing::Queue(_) | Thing::Port(_) | Thing::Changes(_)) => 0,
        Some(Thing::File(_) | Thing::Console | Thing::HostFile(_)) => always,
    }
}

/// Has the open thing something for who waits with macOS's kqueue to read it, or to write? The end and an error count as
/// something, as whoever goes to it is told.
fn tells_queue(open: &std::collections::BTreeMap<u32, Open>, sockets: &Sockets, n: u32, writes: bool) -> bool {
    let what = if writes { events::OUT } else { events::IN };
    events_of(open, sockets, n) & (what | events::ERROR | events::GONE) != 0
}

/// What was read, for the places that it goes to one after the other.
pub(crate) fn in_parts(places: Vec<(u64, u64)>, mut bytes: Vec<u8>) -> Answer {
    let mut out = Vec::new();
    for (at, n) in places {
        let left = bytes.split_off(bytes.len().min(n as usize));
        out.push((at, std::mem::replace(&mut bytes, left)));
    }
    out.retain(|p: &(u64, Vec<u8>)| !p.1.is_empty());
    Answer::Parts(out)
}

type Sent = (u32, Address, Address, Vec<u8>);

impl Machine {
    pub(crate) fn now(&self) -> i64 {
        self.clocks.read(&self.counter, Clock::Monotonic)
    }

    /// Is there something for a thread that sleeps in this call, or comes to it?
    pub(crate) fn goes(&self, open: u32, r: &Request) -> bool {
        let said = |of: u32| events_of(&self.open, &self.sockets, open) & of != 0;
        let socket = match self.open.get(&open).map(|o| &o.thing) {
            Some(Thing::Socket(s)) => Some(&self.sockets.sockets[s]),
            _ => None,
        };
        match r {
            Request::Read { .. } | Request::Scatter { .. } | Request::Net { call: NetCall::Receive { .. }, .. } => {
                said(events::IN | events::ERROR | events::GONE)
            }
            // Any room will do, and that isn't yet enough for `poll`.
            Request::Write { .. } | Request::Net { call: NetCall::Send { .. }, .. } => match socket {
                Some(s) if s.state == State::Connecting => false,
                Some(s) if s.state != State::Connected || s.shut_sending || s.error.is_some() => true,
                Some(s) if s.kind == Kind::Path => self.sockets.has_room_by_path(s),
                Some(s) => s.way.kept() < s.sends(self.sockets.system),
                None => said(events::OUT | events::ERROR),
            },
            Request::Net { call: NetCall::Accept, .. } => said(events::IN) || socket.is_none_or(|s| !s.is_listening()),
            Request::Net { call: NetCall::Connect(_), .. } => socket.is_none_or(|s| s.state != State::Connecting),
            Request::Net { call: NetCall::ConnectPath(_), .. } => {
                socket.and_then(|s| s.waits_at).is_none_or(|f| self.sockets.lets_in_by_path(f))
            }
            Request::Poll { events, .. } => said(events | events::ERROR | events::GONE | events::NO_NUMBER),
            Request::Watched { .. } => match self.open.get(&open).map(|o| &o.thing) {
                Some(Thing::Watch(w)) => self.sockets.has_any(*w, |s, n| events_of(&self.open, s, n)),
                _ => true,
            },
            Request::Queued { .. } => match self.open.get(&open).map(|o| &o.thing) {
                Some(Thing::Queue(q)) => {
                    self.sockets.has_queued(*q, |s, n, writes| tells_queue(&self.open, s, n, writes))
                }
                _ => true,
            },
            Request::LockPart { .. } => unreachable!("[`Machine::ready`] asks for the thread's"),
            Request::Port { call: PortCall::Take, .. } => match self.open.get(&open).map(|o| &o.thing) {
                Some(Thing::Port(n)) => !self.sockets.ports[n].is_empty(),
                _ => true,
            },
            _ => true,
        }
    }

    /// Whatever has something to tell since the last step is on the lists of who watches it.
    pub(crate) fn notice(&mut self) {
        self.all_go_on();
        let open = &self.open;
        self.sockets.notice(|s, n| events_of(open, s, n));
        self.sockets.notice_queues(|s, n, writes| tells_queue(open, s, n, writes));
    }

    /// The kernel's patience with the other end begins when there is something to send, not with what came last.
    pub(super) fn sends_by<T>(&mut self, s: u32, does: impl FnOnce(&mut Sockets) -> T) -> T {
        let nothing = |sockets: &Sockets| sockets.sockets.get(&s).is_some_and(|s| s.way.is_empty());
        let before = nothing(&self.sockets);
        let done = does(&mut self.sockets);
        if before && !nothing(&self.sockets) {
            let now = self.clocks.read(&self.counter, Clock::Monotonic);
            self.sockets.sockets.entry(s).and_modify(|s| s.since = now);
        }
        done
    }

    /// The calls about what isn't a file. None: it's about one, or about the console.
    pub(crate) fn kernel(&mut self, p: u32, t: u32, r: &Request) -> Option<Result<Answer, Error>> {
        let process = &mut self.processes[p as usize];
        let fd = match r {
            Request::Make(m) => return Some(self.makes(p, *m)),
            Request::Signal(o) => {
                if let Some(c) = process.calls.get_mut(o) {
                    c.signalled = true;
                }
                return Some(Ok(Answer::Done));
            }
            Request::SignalAll { fd } => {
                process.calls.values_mut().filter(|c| c.fd == *fd).for_each(|c| c.signalled = true);
                return Some(Ok(Answer::Done));
            }
            Request::Same { from, to } => return Some(self.same(p, *from, *to)),
            Request::Twin { fd } => return Some(self.twin(p, *fd)),
            Request::Stat(IoTarget::Number(fd)) => *fd,
            Request::Read { fd, .. }
            | Request::Scatter { fd, .. }
            | Request::Write { fd, .. }
            | Request::Left { fd, .. }
            | Request::Seek { fd, .. }
            | Request::Resize { fd, .. }
            | Request::Changed { fd, .. }
            | Request::Mode { fd, .. }
            | Request::Owner { fd, .. }
            | Request::CopyStreams { fd, .. }
            | Request::Attribute { of: IoTarget::Number(fd), .. }
            | Request::PathOf { fd }
            | Request::LinkOf { fd }
            | Request::Sync { fd, .. }
            | Request::Net { fd, .. }
            | Request::Watch { fd, .. }
            | Request::Watched { fd, .. }
            | Request::Change { fd, .. }
            | Request::WatchPath { fd, .. }
            | Request::EndWatch { fd, .. }
            | Request::Queued { fd, .. }
            | Request::Port { fd, .. }
            | Request::LockPart { fd, .. }
            | Request::UnlockPart { fd, .. }
            | Request::Poll { fd, .. } => *fd,
            _ => return None,
        };
        let asleep = process.calls.get(&t).copied();
        let Some(open) = asleep.map(|c| c.open).or(process.number(fd)) else {
            // To `poll` that is no error.
            let none = Ok(Answer::Word(events::NO_NUMBER as i64));
            return Some(if matches!(r, Request::Poll { .. }) { none } else { Err("EBADF") });
        };
        let is_net =
            matches!(r, Request::Net { .. } | Request::Watch { .. } | Request::Watched { .. } | Request::Poll { .. })
                || matches!(r, Request::Change { .. } | Request::Queued { .. } | Request::Port { .. })
                || matches!(r, Request::LockPart { .. } | Request::UnlockPart { .. })
                || matches!(r, Request::WatchPath { .. } | Request::EndWatch { .. });
        if matches!(self.open[&open].thing, Thing::File(_) | Thing::Console) && !is_net {
            return None;
        }
        let done = asleep.map_or(0, |c| c.done);
        // There a signal means that the socket was closed.
        let is_gone = self.rules().close_wakes_all && asleep.is_some_and(|c| c.signalled);
        let outcome = match is_gone {
            true => Err("EINTR"),
            false => self.attempt(p, t, r, open, asleep.is_some(), done as usize),
        };
        let found_nothing = matches!(outcome, Ok(Err(_)));
        let answer = match outcome {
            Ok(Ok(a)) => Ok(a),
            Err(e) => Err(e),
            Ok(Err(Waits(n))) => {
                let done = done + n as u32;
                let waits_anyway = matches!(r, Request::Poll { .. } | Request::Watched { .. } | Request::Queued { .. });
                let waits_anyway = waits_anyway || matches!(r, Request::Port { .. } | Request::LockPart { .. });
                let until = match asleep {
                    Some(c) => c.until,
                    None => self.waits_as_long(open, r),
                };
                let over = r.deadline().is_some_and(|d| self.clocks.reached(&self.counter, d));
                let is_late = until.is_some_and(|d| self.clocks.reached(&self.counter, d));
                let at_once = matches!(
                    r,
                    Request::Net {
                        call: NetCall::Receive { at_once: true, .. } | NetCall::Send { at_once: true, .. },
                        ..
                    }
                );
                let may_wait =
                    asleep.is_some() || waits_anyway || !at_once && self.open[&open].flags & flags::NO_WAIT == 0;
                if over {
                    Ok(if let Request::Poll { .. } = r { Answer::Word(0) } else { Answer::Words(vec![]) })
                } else if asleep.is_some_and(|c| c.signalled) {
                    if done > 0 {
                        Ok(Answer::Word(done as i64))
                    } else {
                        Err("EINTR")
                    }
                } else if may_wait && !is_late {
                    if asleep.is_none() {
                        self.open.get_mut(&open).expect("the same").users += 1;
                    }
                    let c = Call { open, fd, done, signalled: false, until };
                    self.processes[p as usize].calls.insert(t, c);
                    self.notice();
                    return Some(Ok(Answer::Asleep));
                } else if done > 0 {
                    Ok(Answer::Word(done as i64))
                } else if let Request::Net { call: NetCall::Connect(_), .. } = r {
                    Err("EINPROGRESS")
                } else {
                    Err("EAGAIN")
                }
            }
        };
        self.file_locks.wanted.remove(&(p, t));
        if found_nothing && asleep.is_none() {
            self.served.1 = Some(open);
        }
        if asleep.is_some() {
            self.processes[p as usize].calls.remove(&t);
            self.closed(open);
        }
        self.notice();
        Some(answer)
    }

    /// Until when a call of a socket waits that has a time for what it receives, or for what it sends.
    fn waits_as_long(&self, open: u32, r: &Request) -> Option<Deadline> {
        let Thing::Socket(s) = self.open[&open].thing else { return None };
        let option = match r {
            Request::Read { .. } | Request::Net { call: NetCall::Receive { .. } | NetCall::Accept, .. } => {
                options::RECEIVE_TIME
            }
            Request::Write { .. } | Request::Net { call: NetCall::Send { .. } | NetCall::Connect(_), .. } => {
                options::SEND_TIME
            }
            _ => return None,
        };
        let millis = *self.sockets.sockets.get(&s)?.options.get(&option)?;
        let now = self.clocks.read(&self.counter, Clock::Monotonic);
        (millis > 0).then(|| Deadline { clock: Clock::Monotonic, at: now.saturating_add(millis as i64 * 1_000_000) })
    }

    fn makes(&mut self, p: u32, m: CreateKind) -> Result<Answer, Error> {
        let count = if matches!(m, CreateKind::Pipe { .. } | CreateKind::SocketPair) { 2 } else { 1 };
        self.may_open(p, count).map_err(|_| self.rules().when_full(m))?;
        let flags = flags::READ_AND_WRITE;
        let thing = match m {
            CreateKind::Socket(kind) => Thing::Socket(self.sockets.socket(kind)),
            CreateKind::SocketOfIpv6(kind) => Thing::Socket(self.sockets.socket_of_ipv6(kind)?),
            CreateKind::Dead => Thing::Socket(self.sockets.dead()),
            CreateKind::Watch => Thing::Watch(self.sockets.watch()),
            CreateKind::Queue => Thing::Queue(self.sockets.queue()),
            CreateKind::Counter => Thing::Counter(self.sockets.counter()),
            CreateKind::Changes => Thing::Changes(self.sockets.watch_of_files()),
            CreateKind::Port => Thing::Port(self.sockets.port_of_completions()),
            CreateKind::SocketPair => {
                let (a, b) = self.sockets.pair(p);
                let first = self.leads_to(p, Thing::Socket(a), flags)?;
                let second = self.leads_to(p, Thing::Socket(b), flags)?;
                return Ok(Answer::Words(vec![first as i64, second as i64]));
            }
            CreateKind::Memory if self.system != crate::os::System::Linux => return Err("ENOSYS"),
            CreateKind::Memory => {
                let now = self.clocks.read(&self.counter, Clock::Real);
                Thing::File(Place::Node(self.disk.make_unnamed(0o100777, now)))
            }
            CreateKind::Pipe { waits } => {
                let flags = if waits { flags } else { flags | flags::NO_WAIT };
                let of = self.sockets.pipe();
                let reads = self.leads_to(p, Thing::Pipe { of, writes: false }, flags)?;
                let writes = self.leads_to(p, Thing::Pipe { of, writes: true }, flags)?;
                return Ok(Answer::Words(vec![reads as i64, writes as i64]));
            }
        };
        Ok(Answer::Word(self.leads_to(p, thing, flags)? as i64))
    }

    fn twin(&mut self, p: u32, fd: u32) -> Result<Answer, Error> {
        let n = self.processes[p as usize].number(fd).ok_or("EBADF")?;
        let twin = self.may_open(p, 1)?;
        self.open.get_mut(&n).expect("it is open").users += 1;
        self.processes[p as usize].put_number(twin, n);
        Ok(Answer::Word(twin as i64))
    }

    fn same(&mut self, p: u32, from: u32, to: u32) -> Result<Answer, Error> {
        let process = &mut self.processes[p as usize];
        let n = process.number(from).ok_or("EBADF")?;
        let old = process.number(to);
        if from != to {
            process.put_number(to as usize, n);
            self.open.get_mut(&n).expect("the same").users += 1;
            if let Some(old) = old {
                self.gives_up(p, to, old);
                self.closed(old);
            }
            self.notice();
        }
        Ok(Answer::Word(to as i64))
    }

    /// The call as far as it can go now. `again`: the thread slept in it, and had taken so many bytes.
    fn attempt(&mut self, p: u32, t: u32, r: &Request, open: u32, again: bool, done: usize) -> Outcome<Answer> {
        let bytes = |b| self.processes[p as usize].bytes(t, b);
        let word = |o: Outcome<usize>| o.map(|o| o.map(|n| Answer::Word((done + n) as i64)));
        let thing = self.open[&open].thing.clone();
        if let Request::Scatter { fd, from, count } = r {
            let list = self.processes[p as usize].parts(t, *from, *count);
            let max = list.iter().map(|l| l.1).sum::<u64>().min(i32::MAX as u64) as u32;
            let read = self.attempt(p, t, &Request::Read { fd: *fd, max, at: None }, open, again, done)?;
            return Ok(read.map(|answer| {
                let Answer::Bytes(bytes) = answer else { unreachable!("it read") };
                in_parts(list, bytes)
            }));
        }
        match (r, &thing) {
            (Request::Poll { events, .. }, _) => {
                let wanted = events | events::ERROR | events::GONE;
                let said = events_of(&self.open, &self.sockets, open) & wanted;
                Ok(if said == 0 { Err(Waits(0)) } else { Ok(Answer::Word(said as i64)) })
            }
            (Request::Watch { what, of, events, .. }, Thing::Watch(w)) => {
                let of_open = self.processes[p as usize].number(*of).ok_or("EBADF")?;
                if let Thing::File(_) | Thing::HostFile(_) = self.open[&of_open].thing {
                    return Err("EPERM");
                }
                let next = |open: u32| match self.open.get(&open)?.thing {
                    Thing::Watch(w) => Some(w),
                    _ => None,
                };
                if let (1, Some(other)) = (*what, next(of_open)) {
                    if other == *w {
                        return Err("EINVAL");
                    }
                    let below = self.sockets.watches_below(other, *w, &next).ok_or("ELOOP")?;
                    if below + self.sockets.watches_above(*w, &next) > MOST_WATCHES {
                        return Err("ELOOP");
                    }
                }
                self.sockets.watches(*w, *what, *of, of_open, *events)?;
                Ok(Ok(Answer::Done))
            }
            (Request::Watched { most, .. }, Thing::Watch(w)) => {
                let open = &self.open;
                let all = self.sockets.watched(*w, *most as usize, |s, n| events_of(open, s, n));
                let words = all.into_iter().flat_map(|(n, e)| [n as i64, e as i64]).collect::<Vec<_>>();
                Ok(if words.is_empty() { Err(Waits(0)) } else { Ok(Answer::Words(words)) })
            }
            (Request::Change { of, writes, what, .. }, Thing::Queue(q)) => {
                let of_open = self.processes[p as usize].number(*of).ok_or("EBADF")?;
                if let Thing::File(_) | Thing::Console = self.open[&of_open].thing {
                    return Err("EINVAL");
                }
                self.sockets.queues.get_mut(q).expect("open").change(*of, of_open, *writes, *what)?;
                Ok(Ok(Answer::Done))
            }
            (Request::Queued { most, .. }, Thing::Queue(q)) => {
                let open = &self.open;
                let all = self.sockets.queued(*q, *most as usize, |s, n, writes| tells_queue(open, s, n, writes));
                let words = all.into_iter().flat_map(|(n, w)| [n as i64, w as i64]).collect::<Vec<_>>();
                Ok(if words.is_empty() { Err(Waits(0)) } else { Ok(Answer::Words(words)) })
            }
            (Request::Port { call, .. }, _) => self.about_port(p, t, call, open),
            (Request::LockPart { fd, from, count, shared, waits }, _) => {
                let has = self.locks_file((p, t), open, (*from, *count), (*shared, *waits))?;
                // Another thread closed it meanwhile.
                if has && !self.rules().locks_are_of_handles && self.processes[p as usize].number(*fd) != Some(open) {
                    self.unlocks_file(p, open, (*from, *count))?;
                    return Err("EBADF");
                }
                Ok(if has { Ok(Answer::Word(1)) } else { Err(Waits(0)) })
            }
            (Request::UnlockPart { from, count, .. }, _) => {
                self.unlocks_file(p, open, (*from, *count))?;
                Ok(Ok(Answer::Done))
            }
            (Request::WatchPath { path, what, .. }, Thing::Changes(c)) => {
                self.watches_path(p, t, *c, path, *what).map(Ok)
            }
            (Request::EndWatch { watch, .. }, Thing::Changes(c)) => self.ends_watch(*c, *watch).map(Ok),
            (Request::Read { max, at: None, .. }, Thing::Changes(c)) => {
                let order = self.processes[p as usize].memory.byte_order();
                Ok(self.changes(*c).read(*max as usize, order)?.map(Answer::Bytes).ok_or(Waits(0)))
            }
            (Request::WatchPath { .. } | Request::EndWatch { .. }, _) => Err("EINVAL"),
            (Request::Watch { .. } | Request::Watched { .. }, _) => Err("EINVAL"),
            (Request::Change { .. } | Request::Queued { .. }, _) => Err("EINVAL"),
            (Request::Read { max, at: None, .. }, Thing::Pipe { of, writes: false }) => {
                Ok(self.sockets.pipe_reads(*of, *max as usize)?.map(Answer::Bytes))
            }
            (Request::Read { max, at: None, .. }, Thing::Socket(s)) => {
                if self.sockets.at(*s).kind == Kind::Datagram {
                    return Ok(self.sockets.receive(*s, *max as usize)?.map(|d| Answer::Bytes(d.1)));
                }
                Ok(self.sockets.read(*s, *max as usize)?.map(Answer::Bytes))
            }
            (Request::Read { .. }, Thing::Counter(c)) => {
                let n = std::mem::take(self.sockets.counters.get_mut(c).expect("open"));
                Ok(if n == 0 {
                    Err(Waits(0))
                } else {
                    Ok(Answer::Bytes(self.processes[p as usize].memory.byte_order().bytes(n as i64, 8)))
                })
            }
            (Request::Write { bytes: b, at: None, .. }, Thing::Pipe { of, writes: true }) => {
                let b = &bytes(b)[done..];
                if done > 0 && self.sockets.pipes[of].readers == 0 {
                    return Ok(Ok(Answer::Word(done as i64)));
                }
                word(self.sockets.pipe_writes(*of, b, again))
            }
            (Request::Write { bytes: b, at: None, .. }, Thing::Socket(s)) => {
                self.writes_stream(*s, &bytes(b)[done..], done, matches!(b, Bytes::Urgent(_)))
            }
            (Request::Net { call: NetCall::Send { bytes: b, urgent, .. }, .. }, Thing::Socket(s)) => {
                self.writes_stream(*s, &bytes(b)[done..], done, *urgent)
            }
            (Request::Write { bytes: b, .. }, Thing::Counter(c)) => {
                let b: [u8; 8] = bytes(b).try_into().map_err(|_| "EINVAL")?;
                let more = self.processes[p as usize].memory.byte_order().number(&b) as u64;
                let count = self.sockets.counters.get_mut(c).expect("open");
                match count.checked_add(more) {
                    _ if more == u64::MAX => Err("EINVAL"),
                    Some(n) if n < u64::MAX => {
                        *count = n;
                        Ok(Ok(Answer::Word(8)))
                    }
                    // Until somebody reads it.
                    _ => Ok(Err(Waits(0))),
                }
            }
            (Request::Read { .. } | Request::Write { .. }, Thing::Pipe { .. }) => Err("EBADF"),
            (Request::Left { .. }, Thing::Socket(s)) => Ok(Ok(Answer::Word(self.sockets.readable_bytes(*s)? as i64))),
            (Request::Left { .. }, Thing::Pipe { of, .. }) => {
                Ok(Ok(Answer::Word(self.sockets.pipes[of].pages.iter().map(|p| p.1.len() as i64).sum())))
            }
            (Request::Seek { to: 0, from: 1, .. }, Thing::Pipe { .. }) if self.rules().pipes_have_a_place => {
                Ok(Ok(Answer::Word(0)))
            }
            (Request::Seek { .. }, _) => Err("ESPIPE"),
            // When it was changed, its size, names, number, and mode.
            (Request::Stat(_), of) => {
                let mode = match of {
                    Thing::Socket(_) => 0o140777,
                    Thing::Pipe { .. } => 0o010600,
                    _ => 0o600,
                };
                Ok(Ok(Answer::About(About::of(vec![mode, open as i64, 1, 0, 0]))))
            }
            (Request::Net { call: NetCall::Waits(yes), .. }, _) => {
                let o = self.open.get_mut(&open).expect("the same");
                o.flags = if *yes { o.flags & !flags::NO_WAIT } else { o.flags | flags::NO_WAIT };
                Ok(Ok(Answer::Done))
            }
            (Request::Net { call, .. }, Thing::Socket(s)) => self.about_socket(p, t, call, *s, again),
            (Request::Net { .. }, _) => Err("ENOTSOCK"),
            _ => Err("EINVAL"),
        }
    }

    /// Writes what is left to a socket that is no datagram socket, `done` bytes after the call began.
    fn writes_stream(&mut self, s: u32, b: &[u8], done: usize, is_urgent: bool) -> Outcome<Answer> {
        let socket = &self.sockets.sockets[&s];
        // What stopped it is told to the next call.
        let is_over = socket.shut_sending || socket.error.is_some();
        if done > 0 && is_over && self.rules().tells_partial_sends {
            return Ok(Ok(Answer::Word(done as i64)));
        }
        let had = socket.way.bytes.len();
        let more = self.sends_by(s, |sockets| sockets.write(s, b));
        let way = &mut self.sockets.at(s).way;
        // The last one, once it is on its way.
        if is_urgent && !b.is_empty() && way.bytes.len() == had + b.len() {
            way.urgent.push_back(way.bytes.len() - 1);
        }
        // All that the call wrote, also before it slept.
        Ok(more?.map(|n| Answer::Word((done + n) as i64)))
    }

    fn about_port(&mut self, p: u32, t: u32, call: &PortCall, open: u32) -> Outcome<Answer> {
        let process = &self.processes[p as usize];
        let port = match self.open[&open].thing {
            Thing::Port(n) => Ok(n),
            _ => Err("EINVAL"),
        };
        let (overlapped, act) = match *call {
            PortCall::Join { of, key } => {
                let of = process.number(of).ok_or("EBADF")?;
                if self.sockets.joined.contains_key(&of) {
                    return Err("EINVAL");
                }
                self.sockets.joined.insert(of, (port?, key));
                return Ok(Ok(Answer::Done));
            }
            PortCall::Post { key } => {
                let told = Completion { error: 0, bytes: 0, key, overlapped: 0 };
                self.processes[p as usize].memory.release_key(t, Key::Told(0));
                self.sockets.ports.get_mut(&port?).expect("open").push_back(told);
                return Ok(Ok(Answer::Done));
            }
            PortCall::Take => {
                let Some(c) = self.sockets.ports.get_mut(&port?).expect("open").pop_front() else {
                    return Ok(Err(Waits(0)));
                };
                self.processes[p as usize].memory.take_last(t, Key::Told(c.overlapped));
                let told = vec![c.overlapped as i64, c.key as i32 as i64, c.bytes as i32 as i64, c.error];
                return Ok(Ok(Answer::Words(told)));
            }
            PortCall::Cancel => {
                self.cancels(open);
                return Ok(Ok(Answer::Done));
            }
            PortCall::Changes { overlapped, to, room, tree } => (overlapped, Act::Changes(to, room, tree)),
            PortCall::Receive { overlapped, from, count } => {
                (overlapped, Act::Receive(process.buffers(t, from, count)))
            }
            PortCall::Send { overlapped, from, count } => {
                let all = process.buffers(t, from, count).into_iter();
                let bytes = all.flat_map(|(from, n)| process.bytes(t, &Bytes::At { from, count: n as u32 })).collect();
                (overlapped, Act::Send(bytes, 0))
            }
            PortCall::Lock { overlapped, from, count, shared } => (overlapped, Act::Lock((from, count), shared)),
            PortCall::Connect { overlapped, to } => (overlapped, Act::Connect(to)),
            PortCall::Accept { overlapped, by } => (overlapped, Act::Accept(process.number(by).ok_or("EBADF")?)),
            PortCall::Done { overlapped, bytes } => (overlapped, Act::Done(bytes)),
        };
        self.processes[p as usize].memory.release_key(t, Key::Told(overlapped));
        let is_done = self.begins(Begun { open, process: p, overlapped, act })?;
        Ok(Ok(Answer::Word(is_done as i64)))
    }

    fn about_socket(&mut self, p: u32, t: u32, call: &NetCall, s: u32, again: bool) -> Outcome<Answer> {
        let (now, system) = (self.now(), self.sockets.system);
        let done = |()| Ok(Answer::Done);
        // A path ends before the first nought.
        let text = |b| {
            let bytes: Vec<u8> = self.processes[p as usize].bytes(t, b);
            bytes.split(|b| *b == 0).next().unwrap_or(&[]).to_vec()
        };
        let whole = |b: &[u8]| self.processes[p as usize].whole(String::from_utf8_lossy(b).into_owned());
        match call {
            NetCall::Bind(a) => self.sockets.bind(s, *a, now).map(done),
            NetCall::BindPath(path) => {
                let path = text(path);
                if self.sockets.at(s).file.is_some() {
                    return Err("EINVAL");
                }
                let name = self.disk.here(&whole(&path))?;
                let (d, name) = self.new_name(&name).map_err(|e| if e == "EEXIST" { "EADDRINUSE" } else { e })?;
                let time = self.clocks.read(&self.counter, Clock::Real);
                let file = self.disk.make((d, name), false, 0o140755, time);
                self.tells((d, name), happens::MADE, false);
                let socket = self.sockets.at(s);
                (socket.path, socket.file, socket.bound) = (path, Some(file), true);
                Ok(Ok(Answer::Done))
            }
            NetCall::Listen(backlog) => {
                self.sockets.at(s).partner = Some(p);
                self.sockets.listen(s, *backlog, now).map(done)
            }
            NetCall::Connect(_) if again => Ok(self.sockets.connected(s)?.map(|()| Answer::Done)),
            NetCall::Connect(to) => Ok(self.sockets.connect(s, *to, now)?.map(|()| Answer::Done)),
            NetCall::ConnectPath(path) => {
                let path = self.disk.here(&whole(&text(path)))?;
                let found = self.disk.find(&path);
                if found.is_err() && self.rules().no_name_is_refused {
                    return Err("ECONNREFUSED");
                }
                let Place::Node(file) = found? else {
                    return Err("ECONNREFUSED");
                };
                self.may(&Place::Node(file), 2)?;
                if self.rules().only_sockets_are_connected && self.disk.nodes[&file].mode & 0o170000 != 0o140000 {
                    return Err("ENOTSOCK");
                }
                Ok(self.sockets.connect_by_path(s, file, p)?.map(|()| Answer::Done))
            }
            NetCall::Accept => {
                self.may_open(p, 1).map_err(|_| self.rules().no_more_sockets)?;
                let Ok(new) = self.sockets.accept(s)? else { return Ok(Err(Waits(0))) };
                let fd = self.leads_to(p, Thing::Socket(new), flags::READ_AND_WRITE)?;
                let from = self.sockets.at(new).remote.unwrap_or_default();
                let [a, b, c, d] = from.ip.numbers();
                Ok(Ok(Answer::Words(vec![fd as i64, d, c, b, a, from.port as i64])))
            }
            NetCall::Shutdown { receiving, sending } => {
                self.sends_by(s, |sockets| sockets.shutdown(s, *receiving, *sending)).map(done)
            }
            NetCall::Name { other } => {
                let socket = self.sockets.at(s);
                let is_there = socket.kind == Kind::Datagram || socket.state == State::Connected;
                let name = match other {
                    false => socket.name(),
                    true => socket.remote.filter(|_| is_there).ok_or("ENOTCONN")?,
                };
                let [a, b, c, d] = name.ip.numbers();
                Ok(Ok(Answer::Words(vec![d, c, b, a, name.port as i64])))
            }
            NetCall::Path { other } => {
                let socket = self.sockets.at(s);
                if *other && socket.kind == Kind::Path && socket.state != State::Connected {
                    return Err("ENOTCONN");
                }
                Ok(Ok(Answer::Bytes(if *other { socket.remote_path.clone() } else { socket.path.clone() })))
            }
            NetCall::Option(options::ERROR) => {
                let error = self.sockets.at(s).error.take();
                Ok(Ok(Answer::Word(error.map_or(0, |e| crate::disk::system::number_of(&e)))))
            }
            NetCall::Option(o) => {
                Ok(Ok(Answer::Word(self.sockets.at(s).option(*o, system).ok_or("ENOPROTOOPT")? as i64)))
            }
            NetCall::SetOption(o, value) => {
                let socket = self.sockets.at(s);
                socket.option(*o, system).filter(|_| socket.nature(*o).is_none()).ok_or("ENOPROTOOPT")?;
                socket.set_option(*o, *value, system)?;
                Ok(Ok(Answer::Done))
            }
            NetCall::Group { what, group, by, sender } => {
                self.sockets.change_membership(s, *what, *group, *by, *sender)?;
                Ok(Ok(Answer::Done))
            }
            NetCall::Partner => {
                let socket = self.sockets.at(s);
                let is_one = socket.kind == Kind::Path;
                let n = if is_one { socket.partner } else { return Err("ENOPROTOOPT") };
                Ok(Ok(Answer::Word(n.map_or(0, |p| self.number_of(p)))))
            }
            NetCall::Receive { peeks, urgent: true, .. } if self.sockets.at(s).kind == Kind::Stream => {
                Ok(self.sockets.at(s).takes_urgent(*peeks)?.map(|b| Answer::Bytes(vec![b])))
            }
            NetCall::Receive { max, peeks, .. } => {
                // Simple: the whole socket as it was is put back after a look.
                let before = peeks.then(|| self.sockets.at(s).clone());
                let six = self.sockets.at(s).six;
                let got = if self.sockets.at(s).kind == Kind::Datagram {
                    self.sockets.receive(s, *max as usize)?.map(|(from, b)| match from {
                        Some(from) => Answer::From(from, six, b),
                        None => Answer::Bytes(b),
                    })
                } else {
                    match self.sockets.read(s, *max as usize)? {
                        // Unlike a read, a receive waits even for no bytes.
                        Ok(b) if *max == 0 && b.is_empty() && self.sockets.awaits_bytes(s) => Err(Waits(0)),
                        got => got.map(Answer::Bytes),
                    }
                };
                if let Some(before) = before {
                    *self.sockets.at(s) = before;
                }
                Ok(got)
            }
            NetCall::Send { .. } => unreachable!("the world's"),
            NetCall::Waits(_) => unreachable!("done before"),
        }
    }

    /// A datagram that is too long to be looked at as it arrives has a wrong checksum. Simple: whether the socket's reads wait
    /// is asked now, not when somebody asks for the socket.
    pub(crate) fn gets_damaged(&mut self, from: Address, to: Address) {
        let Some(n) = self.sockets.receiver(from, to) else { return };
        let of = |o: &&Open| o.thing == Thing::Socket(n);
        if self.open.values().find(of).is_some_and(|o| o.flags & flags::NO_WAIT != 0) {
            self.sockets.damaged_datagram(n);
        }
    }

    /// A datagram that a thread sends, for the world to take on its way: by which socket, from whom, to whom, and what.
    pub(crate) fn sends(&mut self, p: u32, t: u32, r: &Request) -> Result<Option<Sent>, Error> {
        let (fd, to, bytes) = match r {
            Request::Net { fd, call: NetCall::Send { to, bytes, .. } } => (*fd, to.as_ref(), bytes),
            Request::Write { fd, bytes, at: None } => (*fd, None, bytes),
            _ => return Ok(None),
        };
        let process = &self.processes[p as usize];
        let Some(open) = process.number(fd) else { return Ok(None) };
        let Thing::Socket(s) = self.open[&open].thing else { return Ok(None) };
        if self.sockets.sockets[&s].kind != Kind::Datagram {
            return Ok(None);
        }
        let (bytes, now) = (process.bytes(t, bytes), self.now());
        let to = match to.map(|to| self.processes[p as usize].bytes(t, to)) {
            Some(to) => Some(self.address_in(&to).ok_or("EINVAL")?),
            None => None,
        };
        let (from, to) = self.sockets.send(s, to, bytes.len(), now)?;
        Ok(Some((s, from, to, bytes)))
    }

    /// The address that a program wrote down for the kernel: family, port and address, the last two with their first byte
    /// first.
    pub(crate) fn address_in(&self, words: &[u8]) -> Option<Address> {
        let six = self.system.family_of_ipv6();
        match words {
            // On macOS the first of the family's two is how long it is.
            [2, 0, a, b, ip @ ..] | [_, 2, a, b, ip @ ..] if ip.len() >= 4 => {
                Some(Address { ip: Ip::of_bytes(&ip[..4])?, port: u16::from_be_bytes([*a, *b]) })
            }
            [f, g, a, b, _, _, _, _, ip @ ..] if ip.len() >= 16 && (*f == six || *g == six) => {
                Some(Address { ip: Ip::of_bytes(&ip[..16])?, port: u16::from_be_bytes([*a, *b]) })
            }
            _ => None,
        }
    }

    /// What a way to this end holds that can arrive, or none of it. `n`: so many bytes at the most, or all.
    pub(crate) fn taken_in(&self, s: u32, n: usize) -> usize {
        let is_deaf = self.sockets.sockets.get(&s).is_none_or(|s| s.is_deaf(self.system));
        let most = if is_deaf { crate::net::sockets::holds(self.sockets.system) } else { self.sockets.room(s) };
        if n == 0 {
            most
        } else {
            n.min(most)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A machine with a process, and there a socket for datagrams that nobody sends any.
    fn listens() -> (Machine, u32) {
        let mut m = crate::drive::empty_machine("m0");
        m.add_scripted("p", vec![]);
        let Some(Ok(Answer::Word(fd))) = m.kernel(0, 0, &Request::Make(CreateKind::Socket(Kind::Datagram))) else {
            panic!("no socket")
        };
        (m, fd as u32)
    }

    fn word(answer: Option<Result<Answer, Error>>) -> u32 {
        let Some(Ok(Answer::Word(n))) = answer else { panic!("{answer:?}") };
        n as u32
    }

    /// As on a Linux 6.18: the shutdown fails for want of a peer, and the receive that waited ends with nothing from nobody.
    #[test]
    fn a_shutdown_ends_a_receive_that_waits_at_a_datagram_socket_without_a_peer() {
        let (mut m, fd) = listens();
        let receive =
            Request::Net { fd, call: NetCall::Receive { max: 9, peeks: false, at_once: false, urgent: false } };
        assert_eq!(m.kernel(0, 0, &receive), Some(Ok(Answer::Asleep)));
        let shutdown = Request::Net { fd, call: NetCall::Shutdown { receiving: true, sending: true } };
        assert_eq!(m.kernel(0, 1, &shutdown), Some(Err("ENOTCONN")));
        assert_eq!(m.kernel(0, 0, &receive), Some(Ok(Answer::Bytes(vec![]))));
    }

    #[test]
    fn a_pair_of_sockets_is_connected_and_each_knows_whose_the_other_is() {
        let (mut m, _) = listens();
        let Some(Ok(Answer::Words(w))) = m.kernel(0, 0, &Request::Make(CreateKind::SocketPair)) else { panic!() };
        let [a, b] = [w[0] as u32, w[1] as u32];
        let write = Request::Write { fd: a, bytes: Bytes::Own(b"over".to_vec()), at: None };
        assert_eq!(m.kernel(0, 0, &write), Some(Ok(Answer::Word(4))));
        // Who looks first leaves it there.
        let receive =
            |peeks| Request::Net { fd: b, call: NetCall::Receive { max: 9, peeks, at_once: true, urgent: false } };
        for peeks in [true, false] {
            let Some(Ok(answer)) = m.kernel(0, 0, &receive(peeks)) else { panic!() };
            assert!(format!("{answer:?}").contains("[111, 118, 101, 114]"), "{answer:?}");
        }
        assert_eq!(m.kernel(0, 0, &receive(false)), Some(Err("EAGAIN")));
        let partner = Request::Net { fd: a, call: NetCall::Partner };
        assert_eq!(word(m.kernel(0, 0, &partner)), m.number_of(0) as u32);
        let path = Request::Net { fd: a, call: NetCall::Path { other: true } };
        assert_eq!(m.kernel(0, 0, &path), Some(Ok(Answer::Bytes(vec![]))));
    }

    #[test]
    fn a_write_that_slept_says_how_much_it_wrote_in_all() {
        let (mut m, _) = listens();
        let Some(Ok(Answer::Words(w))) = m.kernel(0, 0, &Request::Make(CreateKind::SocketPair)) else { panic!() };
        let [a, b] = [w[0] as u32, w[1] as u32];
        let count = 3_000_000;
        let write = Request::Write { fd: a, bytes: Bytes::Own(vec![7; count]), at: None };
        let receive = Request::Net {
            fd: b,
            call: NetCall::Receive { max: u32::MAX, peeks: false, at_once: true, urgent: false },
        };
        assert_eq!(m.kernel(0, 0, &write), Some(Ok(Answer::Asleep)));
        let mut came = 0;
        for _ in 0..1000 {
            if let Some(Ok(Answer::Bytes(b))) = m.kernel(0, 1, &receive) {
                came += b.len();
            }
            match m.kernel(0, 0, &write) {
                Some(Ok(Answer::Asleep)) => {}
                answer => {
                    assert_eq!(answer, Some(Ok(Answer::Word(count as i64))));
                    while let Some(Ok(Answer::Bytes(b))) = m.kernel(0, 1, &receive) {
                        came += b.len();
                    }
                    assert_eq!(came, count);
                    return;
                }
            }
        }
        panic!("it never ended, after {came} bytes");
    }

    /// As seen on Linux 6.8. To a socket with a path there are none, so the pair here is made one of TCP.
    #[test]
    fn the_last_byte_of_an_urgent_send_is_read_by_itself_and_once() {
        let (mut m, _) = listens();
        let Some(Ok(Answer::Words(w))) = m.kernel(0, 0, &Request::Make(CreateKind::SocketPair)) else { panic!() };
        let numbers = [w[0] as u32, w[1] as u32];
        let [a, b] = numbers.map(|fd| match m.open[&m.processes[0].number(fd).unwrap()].thing {
            Thing::Socket(s) => s,
            _ => panic!("no socket"),
        });
        m.sockets.at(a).kind = Kind::Stream;
        let [a_fd, fd] = numbers;
        let send = NetCall::Send { to: None, bytes: Bytes::Own(b"abc".to_vec()), at_once: true, urgent: true };
        assert_eq!(m.kernel(0, 0, &Request::Net { fd: a_fd, call: send }), Some(Ok(Answer::Word(3))));
        assert_eq!(m.sockets.at(a).way.urgent, [2]);
        let there = m.sockets.at(b);
        (there.kind, there.mark) = (Kind::Stream, Some(2));
        there.arrived = b"abcd".iter().copied().collect();
        let mut receive = |peeks, urgent| {
            m.kernel(0, 0, &Request::Net { fd, call: NetCall::Receive { max: 9, peeks, at_once: true, urgent } })
        };
        let bytes = |b: &[u8]| Some(Ok(Answer::Bytes(b.to_vec())));
        assert_eq!(receive(true, true), bytes(b"c"));
        assert_eq!(receive(false, true), bytes(b"c"));
        assert_eq!(receive(false, true), Some(Err("EINVAL")));
        assert_eq!(receive(false, false), bytes(b"ab"));
        assert_eq!(receive(false, false), bytes(b"d"));
        assert_eq!(receive(false, false), Some(Err("EAGAIN")));
    }

    #[test]
    fn a_path_ends_at_its_nought_and_only_who_is_connected_has_another_end() {
        let (mut m, _) = listens();
        let path = |bytes: &[u8]| Bytes::Own(bytes.to_vec());
        let make = Request::Make(CreateKind::Socket(Kind::Path));
        let [a, b] = [0; 2].map(|_| word(m.kernel(0, 0, &make)));
        let mut net = |fd, call| m.kernel(0, 0, &Request::Net { fd, call });
        assert_eq!(net(a, NetCall::BindPath(path(b"/s\0more"))), Some(Ok(Answer::Done)));
        assert_eq!(net(a, NetCall::Listen(1)), Some(Ok(Answer::Done)));
        assert_eq!(net(b, NetCall::Path { other: true }), Some(Err("ENOTCONN")));
        assert_eq!(net(b, NetCall::ConnectPath(path(b"/s\0"))), Some(Ok(Answer::Done)));
        assert_eq!(net(b, NetCall::Path { other: true }), Some(Ok(Answer::Bytes(b"/s".to_vec()))));
    }

    #[test]
    fn a_file_without_a_name_has_bytes_and_is_in_no_directory() {
        let (mut m, _) = listens();
        let files = m.disk.nodes.len();
        let fd = word(m.kernel(0, 0, &Request::Make(CreateKind::Memory)));
        let write = Request::Write { fd, bytes: Bytes::Own(b"kept".to_vec()), at: None };
        assert_eq!(m.serve(0, 0, write, 0), Ok(Answer::Word(4)));
        let Ok(Answer::Bytes(b)) = m.serve(0, 0, Request::Read { fd, max: 9, at: Some(0) }, 0) else { panic!() };
        assert_eq!((b, m.disk.nodes.len()), (b"kept".to_vec(), files + 1));
        m.serve(0, 0, Request::Close { fd }, 0).unwrap();
        assert_eq!(m.disk.nodes.len(), files);
        m.system = crate::os::System::Mac;
        assert_eq!(m.kernel(0, 0, &Request::Make(CreateKind::Memory)), Some(Err("ENOSYS")));
    }

    /// As seen on Linux 6.18. To look into one that watches itself would never end.
    #[test]
    fn watches_dont_watch_themselves_nor_each_other() {
        let mut m = listens().0;
        let makes = |m: &mut Machine, what| match m.kernel(0, 0, &Request::Make(what)) {
            Some(Ok(Answer::Word(fd))) => fd as u32,
            other => panic!("{other:?}"),
        };
        let all: Vec<u32> = (0..6).map(|_| makes(&mut m, CreateKind::Watch)).collect();
        let watch = |m: &mut Machine, fd, of| m.kernel(0, 0, &Request::Watch { fd, what: 1, of, events: events::IN });
        assert_eq!(watch(&mut m, all[0], all[0]), Some(Err("EINVAL")));
        for (fd, of) in all.iter().zip(&all[1..5]) {
            assert_eq!(watch(&mut m, *fd, *of), Some(Ok(Answer::Done)));
        }
        assert_eq!(watch(&mut m, all[4], all[5]), Some(Err("ELOOP")));
        assert_eq!(watch(&mut m, all[5], all[0]), Some(Err("ELOOP")));
        assert_eq!(watch(&mut m, all[2], all[0]), Some(Err("ELOOP")));
        m.notice();
    }

    /// As seen on Linux 6.18.
    #[test]
    fn a_counter_doesnt_go_beyond_its_largest_number() {
        let mut m = listens().0;
        let Some(Ok(Answer::Word(fd))) = m.kernel(0, 0, &Request::Make(CreateKind::Counter)) else { panic!() };
        let mut write = |n: u64| {
            let bytes = Bytes::Own(n.to_le_bytes().to_vec());
            m.kernel(0, 0, &Request::Write { fd: fd as u32, bytes, at: None })
        };
        assert_eq!(write(u64::MAX), Some(Err("EINVAL")));
        assert_eq!(write(u64::MAX - 1), Some(Ok(Answer::Word(8))));
        assert!(!matches!(write(1), Some(Ok(Answer::Word(_)))));
    }

    #[test]
    fn a_receive_ends_when_the_time_is_over_that_its_socket_was_given() {
        let (mut m, fd) = listens();
        let set = |value| Request::Net { fd, call: NetCall::SetOption(options::RECEIVE_TIME, value) };
        let receives =
            Request::Net { fd, call: NetCall::Receive { max: 10, peeks: false, at_once: false, urgent: false } };
        assert_eq!(m.kernel(0, 0, &set(50)), Some(Ok(Answer::Done)));
        assert_eq!(m.kernel(0, 0, &receives), Some(Ok(Answer::Asleep)));
        assert!(!m.ready(0, 0, &receives));
        let left = m.timer(0, 0, &receives).expect("it has a time");
        m.counter.goes_by(left - 1);
        assert!(!m.ready(0, 0, &receives));
        m.counter.goes_by(1);
        assert!(m.ready(0, 0, &receives));
        assert_eq!(m.kernel(0, 0, &receives), Some(Err("EAGAIN")));
        // With none, it sleeps for good.
        m.kernel(0, 0, &set(0));
        assert_eq!(m.kernel(0, 0, &receives), Some(Ok(Answer::Asleep)));
        assert_eq!(m.timer(0, 0, &receives), None);
    }

    #[test]
    fn a_signal_to_all_who_sleep_in_a_call_about_a_number_ends_their_calls_alone() {
        let (mut m, fd) = listens();
        let Some(Ok(Answer::Word(other))) = m.kernel(0, 0, &Request::Make(CreateKind::Socket(Kind::Datagram))) else {
            panic!("no socket")
        };
        let receives =
            |fd| Request::Net { fd, call: NetCall::Receive { max: 10, peeks: false, at_once: false, urgent: false } };
        for (t, fd) in [(0, fd), (1, fd), (2, other as u32)] {
            assert_eq!(m.kernel(0, t, &receives(fd)), Some(Ok(Answer::Asleep)));
        }
        // The number may lead elsewhere before the signal comes, as Java's sockets on Android are closed.
        assert!(m.kernel(0, 3, &Request::Same { from: other as u32, to: fd }).is_some_and(|a| a.is_ok()));
        assert_eq!(m.kernel(0, 3, &Request::SignalAll { fd }), Some(Ok(Answer::Done)));
        assert_eq!([0, 1, 2].map(|t| m.processes[0].calls[&t].signalled), [true, true, false]);
        assert_eq!(m.kernel(0, 1, &receives(fd)), Some(Err("EINTR")));
    }

    /// The handshake goes on without the call, and the next one is told so.
    #[test]
    fn a_connect_that_runs_out_of_its_sockets_time_is_still_under_way() {
        let (mut m, _) = listens();
        let to = |port| Address { ip: Ip::from(determino_base::ip::LOOPBACK), port };
        let mut socket = |calls: &[NetCall]| {
            let Some(Ok(Answer::Word(fd))) = m.kernel(0, 0, &Request::Make(CreateKind::Socket(Kind::Stream))) else {
                panic!("no socket")
            };
            for call in calls {
                let r = Request::Net { fd: fd as u32, call: call.clone() };
                assert_eq!(m.kernel(0, 0, &r), Some(Ok(Answer::Done)));
            }
            fd as u32
        };
        // Nothing of the network goes on here by itself, so nobody answers.
        socket(&[NetCall::Bind(to(80)), NetCall::Listen(1)]);
        let fd = socket(&[NetCall::SetOption(options::SEND_TIME, 50)]);
        let connects = Request::Net { fd, call: NetCall::Connect(Some(to(80))) };
        assert_eq!(m.kernel(0, 0, &connects), Some(Ok(Answer::Asleep)));
        let left = m.timer(0, 0, &connects).expect("it has a time");
        m.counter.goes_by(left);
        assert!(m.ready(0, 0, &connects));
        assert_eq!(m.kernel(0, 0, &connects), Some(Err("EINPROGRESS")));
        assert_eq!(m.kernel(0, 0, &connects), Some(Err("EALREADY")));
    }
}
