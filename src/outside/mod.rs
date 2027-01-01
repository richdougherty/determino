//! The real world: this computer's clock, files, network, processes and terminal, for a machine that has them in place of its own.
//!
//! What a thread asks of the system is a [`Request`], and the emulated kernel still does what is its own: which threads wait, what
//! `epoll` tells, how much a socket holds. Only what comes from outside is got outside. The clock is set by the computer's before
//! it is read. Files are the computer's, call by call. Of a connection the other end is a socket on a machine named `outside`,
//! and what that one is sent goes out by a real one; so a link can be cut there as between two emulated machines.
//!
//! All of it goes through a thin layer: [`posix::Posix`] is what is asked of a real system, `here` answers it with this
//! computer's, and another can stand in its place ([`World::connect_to`]), as in tests.
//!
//! What is open outside isn't data. A copy of such a world hasn't got it. But what comes from there can be written down, in a `tape`:
//! then a copy has it told again, and is a world like any other, to go on in and back.

mod children;
mod files;
#[cfg(unix)]
mod host;
mod network;
pub mod posix;
mod real;
mod recording;
#[cfg(test)]
mod tests;

use crate::drive::Policy;
use crate::drive::Who;
use crate::guest::{stop, Answer, Request, Stop};
use crate::world::World;
use posix::Posix;
use real::Real;
pub use recording::Log;
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::sync::{Mutex, MutexGuard};

/// What a world has of the real one. It isn't a part of what the world is: all are equal. A copy has what came from there since, if
/// that is written down, and tells it again; else nothing.
#[derive(Default)]
pub struct Outside {
    /// How many steps the world has done.
    pub(crate) steps: u64,
    real: Option<Box<Mutex<Real>>>,
    /// What was changed by hand in this world so far, the first first. So a history that is done again can note it, as no step did it.
    pub(crate) changed: std::sync::Arc<Vec<crate::drive::ByHand>>,
    /// What a run does here where nothing else is said ([`World::policy`]).
    pub(crate) policy: Policy,
    /// What is noted of each step while the world is observed. See [`crate::drive::Ledgers`].
    pub(crate) ledgers: Option<Box<crate::drive::Ledgers>>,
    /// See [`crate::drive::Races`]: while they are looked for.
    pub(crate) races: Option<std::sync::Arc<crate::drive::Races>>,
    /// What came of the last step's access, for those.
    pub(crate) carried: crate::step::Carried,
    /// A step has begun and not ended: see [`crate::world::World::begins_to_change`].
    pub(crate) is_midway: bool,
    /// See [`crate::drive::AccessLog`]: while accesses are noted.
    pub(crate) accesses: Option<Box<crate::drive::AccessLog>>,
    /// The same of [`crate::drive::StaleLoads`].
    pub(crate) stale: Option<Box<crate::drive::StaleLoads>>,
    /// The same of [`crate::drive::OpenFiles`].
    pub(crate) files: Option<Box<crate::drive::OpenFiles>>,
    /// The same of [`crate::drive::Unsynced`].
    pub(crate) unsynced: Option<Box<crate::drive::Unsynced>>,
    /// Notifications that nobody waited for.
    pub(crate) notices: Option<std::sync::Arc<crate::drive::Notices>>,
}

impl Outside {
    /// What was noted beside another world goes on beside this one.
    pub(crate) fn takes_notes_of(&mut self, other: &mut Outside) {
        (self.ledgers, self.races) = (other.ledgers.take(), other.races.take());
        self.accesses = other.accesses.take();
        self.stale = other.stale.take();
        self.files = other.files.take();
        self.notices = other.notices.take();
        self.unsynced = other.unsynced.take();
        let known = other.changed.len().min(self.changed.len());
        if let Some(ledgers) = &mut self.ledgers {
            self.changed[known..].iter().for_each(|c| ledgers.notes_change(c));
        }
    }
}

fn has(real: &Mutex<Real>) -> MutexGuard<'_, Real> {
    real.lock().expect("nobody panics with it")
}

impl Clone for Outside {
    fn clone(&self) -> Outside {
        let real = self.real.as_ref().and_then(|r| has(r).again());
        Outside {
            steps: self.steps,
            real: real.map(|r| Box::new(Mutex::new(r))),
            changed: self.changed.clone(),
            policy: self.policy.clone(),
            ledgers: self.ledgers.clone(),
            races: self.races.clone(),
            carried: self.carried,
            is_midway: self.is_midway,
            accesses: self.accesses.clone(),
            stale: self.stale.clone(),
            files: self.files.clone(),
            notices: self.notices.clone(),
            unsynced: self.unsynced.clone(),
        }
    }
}

#[derive(Serialize, Deserialize)]
struct Written<R>(u64, Option<R>, String, String);

impl Serialize for Outside {
    fn serialize<S: Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        let real = self.real.as_ref().map(|r| has(r));
        // One text, and not a list in which each change would be looked at as a part of the world's state.
        let changed = match self.changed.is_empty() {
            true => String::new(),
            false => serde_json::to_string(&*self.changed).map_err(serde::ser::Error::custom)?,
        };
        Written(self.steps, real.as_deref(), self.policy.to_string(), changed).serialize(s)
    }
}

impl<'d> Deserialize<'d> for Outside {
    fn deserialize<D: Deserializer<'d>>(d: D) -> Result<Outside, D::Error> {
        let Written(steps, real, policy, changed) = Written::<Real>::deserialize(d)?;
        Ok(Outside {
            steps,
            carried: Default::default(),
            is_midway: false,
            changed: match &*changed {
                "" => Default::default(),
                all => serde_json::from_str::<Vec<_>>(all).map_err(serde::de::Error::custom)?.into(),
            },
            policy: policy.parse().map_err(serde::de::Error::custom)?,
            real: real.map(|r| Box::new(Mutex::new(r))),
            ledgers: None,
            races: None,
            accesses: None,
            stale: None,
            files: None,
            notices: None,
            unsynced: None,
        })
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
        f.write_str(if self.real.is_some() { "Outside" } else { "Nothing outside" })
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

const NOWHERE: &str = "a copy of a world that is in touch with the real one has nothing outside";

impl World {
    /// From now on this machine, whose one process hasn't begun, has what this computer has in place of its own. Only one can.
    pub fn connect_to_host(&mut self, m: u32) -> Result<(), String> {
        #[cfg(unix)]
        return self.connect_to(m, Box::<host::Here>::default());
        #[cfg(not(unix))]
        return Err(format!("the real world can be had on Linux and macOS only, so far, and not by machine {m}"));
    }

    /// The same with another system in the place of this computer's.
    pub fn connect_to(&mut self, m: u32, system: Box<dyn Posix>) -> Result<(), String> {
        if self.real.is_some() {
            return Err("only one machine of a world can be in touch with the real one".into());
        }
        let real = Real::new(self, m, system)?;
        (self.real, self.outside.real) = (Some(m), Some(Box::new(Mutex::new(real))));
        Ok(())
    }

    /// See [`Asks`].
    pub fn set_stop_check(&mut self, asks: Option<Asks>) {
        if let Some(real) = &mut self.outside.real {
            real.get_mut().expect("nobody panics with it").asks = asks;
        }
    }

    fn has_outside<T>(&self, asks: impl Fn(&Real) -> T) -> Option<T> {
        self.outside.real.as_ref().map(|r| asks(&has(r)))
    }

    /// Whether what it does has its effect outside, and what comes from there comes now.
    pub fn is_live(&self) -> bool {
        self.has_outside(Real::is_live) == Some(true)
    }

    /// Whether what came from outside is only told again.
    pub fn is_recorded(&self) -> bool {
        self.has_outside(Real::is_live) == Some(false)
    }

    /// From now on what comes from outside is written down.
    pub(crate) fn records(&mut self) {
        if let Some(real) = &mut self.outside.real {
            real.get_mut().expect("nobody panics with it").records();
        }
    }

    /// Where it is in what is written down.
    pub(crate) fn told(&self) -> usize {
        self.has_outside(Real::place).unwrap_or(0)
    }

    /// In a recording: what is done again now ended when this was the place in it. A run of so many steps may have gone on
    /// for a while without one.
    pub(crate) fn is_told_until(&mut self, place: Option<usize>) {
        if let Some(real) = &mut self.outside.real {
            real.get_mut().expect("nobody panics with it").tells_until(place);
        }
    }

    pub(crate) fn is_before_that(&self) -> bool {
        self.has_outside(Real::is_before_that) == Some(true)
    }

    /// What was written down since. It isn't written into a file with the world: [`World::set_log`] gives it back.
    pub(crate) fn log(&self) -> Option<Log> {
        self.has_outside(|r| r.log().cloned()).flatten()
    }

    pub(crate) fn set_log(&mut self, log: &Log) {
        if let Some(real) = &mut self.outside.real {
            real.get_mut().expect("nobody panics with it").has(log);
        }
    }

    fn with_outside<T>(&mut self, does: impl FnOnce(&mut Real, &mut World) -> Result<T, Stop>) -> Result<T, Stop> {
        let Some(mut real) = self.outside.real.take() else { return stop(NOWHERE) };
        let done = does(real.get_mut().expect("nobody panics with it"), self);
        self.outside.real = Some(real);
        done
    }

    /// The answer to what a thread asks, if that is outside.
    pub(crate) fn asks_outside(&mut self, who: Who, r: &Request) -> Result<Option<Answer>, Stop> {
        if self.real != Some(who.0) || !r.is_of_the_system() {
            return Ok(None);
        }
        self.with_outside(|real, world| real.answers(world, who, r))
    }

    /// Whether the outside has answered the thread already, and it hasn't heard.
    pub(crate) fn has_answer_from_outside(&self, who: Who) -> bool {
        self.has_outside(|real| real.has_answered(who)).unwrap_or(false)
    }

    /// What has come from outside since the last time, and the time it is. True: the run is to end.
    pub(crate) fn hears(&mut self, arrives: bool) -> Result<bool, Stop> {
        if self.real.is_none() {
            return Ok(false);
        }
        let step = self.outside.steps;
        self.with_outside(|real, world| real.hears(world, step, arrives))
    }

    /// Nothing goes on inside: waits for the outside, until its machine's count of cycles among these at the most.
    pub(crate) fn waits_outside(&mut self, last: &[u64], arrives: bool) -> Result<Waited, Stop> {
        let Some(m) = self.real else { return Ok(Waited::Rests) };
        let last = last.get(m as usize).copied().unwrap_or(u64::MAX);
        let step = self.outside.steps;
        self.with_outside(|real, world| real.waits(world, step, last, arrives))
    }
}
