//! Host passthrough: the host's clock, files, network, processes and terminal, for a machine that has them in place of emulated ones.
//!
//! What a thread asks of the system is a [`Request`], and the emulated kernel still does what is its own: which threads wait, what
//! `epoll` tells, how much a socket holds. Only what comes from the host is asked of the host. The clock is set by the host's before
//! it is read. Files are the host's, call by call. Of a connection the other end is a socket on a machine named `external`,
//! and what that one is sent goes out by a real one; so a link can be cut there as between two emulated machines.
//!
//! All of it goes through a thin layer: [`posix::Posix`] is what is asked of a host, `unix` answers it with this
//! computer's, and another can stand in its place ([`World::connect_to`]), as in tests.
//!
//! What is open on the host isn't data. A copy of such a world hasn't got it. But what comes from there can be written down, in a `tape`:
//! then a copy has it told again, and is a world like any other, to go on in and back.

mod children;
mod connection;
mod files;
mod network;
pub mod posix;
mod recording;
#[cfg(test)]
mod tests;
#[cfg(unix)]
mod unix;

use crate::drive::Asks;
use crate::drive::Who;
use crate::guest::{stop, Answer, Request, Stop};
use crate::world::World;
pub(crate) use connection::Host;
use posix::Posix;
pub use recording::Log;
use std::sync::{Mutex, MutexGuard};

pub(crate) fn has(host: &Mutex<Host>) -> MutexGuard<'_, Host> {
    host.lock().expect("nobody panics with it")
}

/// Some milliseconds of a run.
const STEPS_BETWEEN: u64 = 1 << 16;

/// What came of waiting.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum Waited {
    /// Something happened, or a time has come.
    Goes,
    /// Nothing can happen any more.
    Rests,
    Interrupted,
}

const NOWHERE: &str = "a copy of a world with host passthrough has no connection to the host";

impl World {
    /// From now on this machine, whose one process hasn't begun, has what this computer has in place of its own. Only one can.
    pub fn connect_to_host(&mut self, m: u32) -> Result<(), String> {
        #[cfg(unix)]
        return self.connect_to(m, Box::<unix::Here>::default());
        #[cfg(not(unix))]
        return Err(format!("host passthrough for machine {m} is available only on Linux and macOS"));
    }

    /// The same with another system in the place of this computer's.
    pub fn connect_to(&mut self, m: u32, system: Box<dyn Posix>) -> Result<(), String> {
        if self.passthrough_machine.is_some() {
            return Err("only one machine of a world can have host passthrough".into());
        }
        let host = Host::new(self, m, system)?;
        (self.passthrough_machine, self.runtime.host) = (Some(m), Some(Box::new(Mutex::new(host))));
        Ok(())
    }

    /// See [`Asks`].
    pub fn set_stop_check(&mut self, asks: Option<Asks>) {
        if let Some(host) = &mut self.runtime.host {
            host.get_mut().expect("nobody panics with it").asks = asks;
        } else {
            self.runtime.asks = asks.map(|a| (Mutex::new(a), self.runtime.steps));
        }
    }

    fn with_host<T>(&self, asks: impl Fn(&Host) -> T) -> Option<T> {
        self.runtime.host.as_ref().map(|r| asks(&has(r)))
    }

    /// Whether what it does has its effect on the host, and what comes from there comes now.
    pub fn is_live(&self) -> bool {
        self.with_host(Host::is_live) == Some(true)
    }

    /// Whether what came from the host is only told again.
    pub fn is_recorded(&self) -> bool {
        self.with_host(Host::is_live) == Some(false)
    }

    /// From now on what comes from the host is written down.
    pub(crate) fn records(&mut self) {
        if let Some(host) = &mut self.runtime.host {
            host.get_mut().expect("nobody panics with it").records();
        }
    }

    /// Where it is in what is written down.
    pub(crate) fn told(&self) -> usize {
        self.with_host(Host::place).unwrap_or(0)
    }

    /// In a recording: what is done again now ended when this was the place in it. A run of so many steps may have gone on
    /// for a while without one.
    pub(crate) fn is_told_until(&mut self, place: Option<usize>) {
        if let Some(host) = &mut self.runtime.host {
            host.get_mut().expect("nobody panics with it").tells_until(place);
        }
    }

    pub(crate) fn is_before_that(&self) -> bool {
        self.with_host(Host::is_before_that) == Some(true)
    }

    /// What was written down since. It isn't written into a file with the world: [`World::set_log`] gives it back.
    pub(crate) fn log(&self) -> Option<Log> {
        self.with_host(|r| r.log().cloned()).flatten()
    }

    pub(crate) fn set_log(&mut self, log: &Log) {
        if let Some(host) = &mut self.runtime.host {
            host.get_mut().expect("nobody panics with it").has(log);
        }
    }

    fn with_host_mut<T>(&mut self, does: impl FnOnce(&mut Host, &mut World) -> Result<T, Stop>) -> Result<T, Stop> {
        let Some(mut host) = self.runtime.host.take() else { return stop(NOWHERE) };
        let done = does(host.get_mut().expect("nobody panics with it"), self);
        self.runtime.host = Some(host);
        done
    }

    /// The answer to what a thread asks, if that is the host's.
    pub(crate) fn ask_host(&mut self, who: Who, r: &Request) -> Result<Option<Answer>, Stop> {
        if self.passthrough_machine != Some(who.0) || !r.is_of_the_system() {
            return Ok(None);
        }
        self.with_host_mut(|host, world| host.answers(world, who, r))
    }

    /// Whether the host has answered the thread already, and it hasn't heard.
    pub(crate) fn has_host_answer(&self, who: Who) -> bool {
        self.with_host(|host| host.has_answered(who)).unwrap_or(false)
    }

    /// What has come from the host since the last time, and the time it is. True: the run is to end.
    pub(crate) fn hears(&mut self, arrives: bool) -> Result<bool, Stop> {
        let step = self.runtime.steps;
        if self.passthrough_machine.is_none() {
            let Some((asks, last)) = self.runtime.asks.as_mut().filter(|a| step - a.1 >= STEPS_BETWEEN) else {
                return Ok(false);
            };
            *last = step;
            return Ok((asks.get_mut().expect("nobody panics with it"))());
        }
        self.with_host_mut(|host, world| host.hears(world, step, arrives))
    }

    /// Nothing goes on in the emulated machines: waits for the host, until its machine's count of cycles among these at the most.
    pub(crate) fn wait_for_host(&mut self, last: &[u64], arrives: bool) -> Result<Waited, Stop> {
        let Some(m) = self.passthrough_machine else { return Ok(Waited::Rests) };
        let last = last.get(m as usize).copied().unwrap_or(u64::MAX);
        let step = self.runtime.steps;
        self.with_host_mut(|host, world| host.waits(world, step, last, arrives))
    }
}
