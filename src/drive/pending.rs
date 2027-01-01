//! What waits for a clock: what it is, on which machine, and how long until then. Nothing of it is kept: it is asked of the threads,
//! the sockets and the network each time, as [`World::can`] asks them for its ticks.

use crate::guest::Stop;
use crate::world::{Step, Who, World};

/// What is due then.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Due {
    /// The wait or the delay of a thread ends.
    Thread(Who),
    /// This datagram arrives, by its number.
    Datagram(u32),
    /// What this socket has sent, or its request for a connection, arrives.
    Data(u32),
    /// The reset that this socket has sent, or the refusal that it is sent, arrives.
    Reset(u32),
    /// The kernel no longer sends again what doesn't get through from this socket.
    GiveUp(u32),
}

impl Due {
    pub fn name(self) -> &'static str {
        match self {
            Due::Thread(_) => "thread",
            Due::Datagram(_) => "datagram",
            Due::Data(_) => "data",
            Due::Reset(_) => "reset",
            Due::GiveUp(_) => "give-up",
        }
    }
}

/// Something that happens once a clock of its machine has come so far.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Pending {
    pub machine: u32,
    /// How many more of the machine's cycles that are: never 0.
    pub cycles: u64,
    pub due: Due,
}

impl World {
    /// All that waits for a clock, the next first. What is due already isn't here: that is among [`World::can`].
    pub fn pending(&self) -> Result<Vec<Pending>, Stop> {
        let mut pending = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            // One of the real world goes by itself.
            if machine.counter.is_set {
                continue;
            }
            let mut waits = |cycles: Option<u64>, due| {
                pending.extend(cycles.filter(|n| *n > 0).map(|cycles| Pending { machine: m, cycles, due }));
            };
            for (p, process) in (0..).zip(&machine.processes) {
                for t in 0..process.threads.len() as u32 {
                    let request = machine.next_request(p, t)?;
                    waits(request.and_then(|r| machine.timer(p, t, &r)), Due::Thread((m, p, t)));
                }
            }
            for d in self.network.travelling.iter().filter(|d| d.from == m && !self.network.is_cut(d.from, d.to)) {
                waits(self.left(m, d.due), Due::Datagram(d.number));
            }
            for (s, socket) in &machine.sockets.sockets {
                if socket.way.reset {
                    waits(self.left(m, socket.way.reset_due), Due::Reset(*s));
                }
                if socket.refused {
                    waits(self.left(m, socket.refused_due), Due::Reset(*s));
                }
                if let Some(at) = self.arrives_at(m, *s) {
                    waits(self.left(m, Some(at)), Due::Data(*s));
                }
                if let Some(until) = self.patience(m, *s) {
                    waits(machine.clocks.left(&machine.counter, until), Due::GiveUp(*s));
                }
            }
        }
        pending.sort_by_key(|p| self.picoseconds(p.machine, p.cycles));
        Ok(pending)
    }

    /// How long a machine's processor takes for so many cycles.
    fn picoseconds(&self, m: u32, cycles: u64) -> u128 {
        (cycles as u128 * 1_000_000_000_000).div_ceil(self.machines[m as usize].counter.hertz.max(1) as u128)
    }

    /// The same in nanoseconds, rounded up.
    pub fn nanoseconds(&self, m: u32, cycles: u64) -> u64 {
        u64::try_from(self.picoseconds(m, cycles).div_ceil(1000)).unwrap_or(u64::MAX)
    }

    /// The ticks by which the clocks of all machines go on alike until the first of what is pending is due. Empty: nothing is.
    /// The machines of the real world have clocks that go by themselves.
    pub fn ticks_to_next(&self) -> Result<Vec<Step>, Stop> {
        let Some(next) = self.pending()?.first().copied() else { return Ok(vec![]) };
        Ok(self.ticks_alike(next.machine, next.cycles, &[]))
    }

    /// As long as so many cycles of one machine take, on every machine. `drift` is as [`Run::drift`](crate::drive::Run::drift).
    pub(crate) fn ticks_alike(&self, of: u32, cycles: u64, drift: &[i64]) -> Vec<Step> {
        let goes = |m: &u32| !self.machines[*m as usize].counter.is_set;
        let each = |m| (cycles as u128 * self.speed(m, drift)).div_ceil(self.speed(of, drift));
        let tick = |m| Step::Tick(m, u64::try_from(each(m)).unwrap_or(u64::MAX));
        (0..self.machines.len() as u32).filter(goes).map(tick).collect()
    }

    /// How many cycles a machine's counter goes in a billion seconds of whoever drives.
    pub(crate) fn speed(&self, m: u32, drift: &[i64]) -> u128 {
        let billionths = 1_000_000_000 + drift.get(m as usize).map_or(0, |n| (*n).clamp(-999_999_999, 1_000_000_000));
        self.machines[m as usize].counter.hertz.max(1) as u128 * billionths as u128
    }
}
