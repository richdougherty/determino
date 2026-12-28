//! The real world: this computer's clock, files, network, processes and terminal, for a machine that has them in place of its own.
//!
//! What a thread asks of the system is a [`Request`], and the emulated kernel still does what is its own: which threads wait, what
//! `epoll` tells, how much a socket holds. Only what comes from outside is got outside. The clock is set by the computer's before
//! it is read. Files are the computer's, call by call. Of a connection the other end is a socket on a machine named `outside`,
//! and what that one is sent goes out by a real one; so a link can be cut there as between two emulated machines.
//!
//! All of it goes through a thin layer: [`posix::Posix`] is what is asked of a real system, `here` answers it with this
//! computer's, and another can stand in its place ([`World::goes_outside_by`]), as in tests.
//!
//! What is open outside isn't data. A copy of such a world hasn't got it, and stops where it would need it.

mod children;
mod files;
#[cfg(unix)]
mod here;
mod network;
pub mod posix;
mod real;
#[cfg(test)]
mod tests;

use crate::drive::Who;
use crate::guest::{stop, Answer, Request, Stop};
use crate::world::World;
use posix::Posix;
use real::Real;
use std::sync::Mutex;

/// Not a part of what the world is: a copy has none, and all are equal.
#[derive(Default)]
pub struct Outside(Option<Box<Mutex<Real>>>);

impl Clone for Outside {
    fn clone(&self) -> Outside {
        Outside(None)
    }
}

impl PartialEq for Outside {
    fn eq(&self, _: &Outside) -> bool {
        true
    }
}

impl Eq for Outside {}

impl std::fmt::Debug for Outside {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str(if self.0.is_some() { "Outside" } else { "Nothing outside" })
    }
}

/// Asked now and then whether the run is to end, as when somebody presses a key for that.
pub type Asks = Box<dyn FnMut() -> bool + Send>;

/// What came of waiting.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum Waited {
    /// Something happened, or a time has come.
    Goes,
    /// Nothing can happen any more.
    Rests,
    Interrupted,
}

const NOWHERE: &str = "a copy of a world that is in touch with the real one has nothing outside any more";

impl World {
    /// From now on this machine, whose one process hasn't begun, has what this computer has in place of its own. Only one can.
    pub fn goes_outside(&mut self, m: u32) -> Result<(), String> {
        #[cfg(unix)]
        return self.goes_outside_by(m, Box::<here::Here>::default());
        #[cfg(not(unix))]
        return Err(format!("the real world can be had on Linux and macOS only, so far, and not by machine {m}"));
    }

    /// The same with another system in the place of this computer's.
    pub fn goes_outside_by(&mut self, m: u32, system: Box<dyn Posix>) -> Result<(), String> {
        if self.real.is_some() {
            return Err("only one machine of a world can be in touch with the real one".into());
        }
        let real = Real::new(self, m, system)?;
        (self.real, self.outside) = (Some(m), Outside(Some(Box::new(Mutex::new(real)))));
        Ok(())
    }

    /// See [`Asks`].
    pub fn asks_to_end(&mut self, asks: Option<Asks>) {
        if let Some(real) = &mut self.outside.0 {
            real.get_mut().expect("nobody panics with it").asks = asks;
        }
    }

    fn with_outside<T>(&mut self, does: impl FnOnce(&mut Real, &mut World) -> Result<T, Stop>) -> Result<T, Stop> {
        let Some(mut real) = self.outside.0.take() else { return stop(NOWHERE) };
        let done = does(real.get_mut().expect("nobody panics with it"), self);
        self.outside.0 = Some(real);
        done
    }

    /// The answer to what a thread asks, if that is outside.
    pub(crate) fn asks_outside(&mut self, who: Who, r: &Request) -> Result<Option<Answer>, Stop> {
        if self.real != Some(who.0) || !r.is_of_the_system() {
            return Ok(None);
        }
        self.with_outside(|real, world| real.answers(world, who, r))
    }

    /// What has come from outside since the last time, and the time it is. True: the run is to end.
    pub(crate) fn hears(&mut self, arrives: bool) -> Result<bool, Stop> {
        if self.real.is_none() {
            return Ok(false);
        }
        self.with_outside(|real, world| real.hears(world, arrives))
    }

    /// Nothing goes on inside: waits for the outside, until its machine's count of cycles among these at the most.
    pub(crate) fn waits_outside(&mut self, last: &[u64], arrives: bool) -> Result<Waited, Stop> {
        let Some(m) = self.real else { return Ok(Waited::Rests) };
        let last = last.get(m as usize).copied().unwrap_or(u64::MAX);
        self.with_outside(|real, world| real.waits(world, last, arrives))
    }
}

impl Request {
    /// Not the thread's own work, its memory's or its locks'.
    fn is_of_the_system(&self) -> bool {
        use Request::*;
        !self.is_of_a_monitor()
            && !matches!(
                self,
                Own | Load { .. }
                    | Store { .. }
                    | Swap(_)
                    | Fence
                    | AfterVolatile
                    | LoadFence
                    | StoreFence(_)
                    | Fill { .. }
            )
    }
}
