//! What a world carries that isn't a part of its state: how many steps it has done, its run policy, what is recorded of it, and the
//! connection to the host, if it has one.

use crate::drive::{Asks, Policy, Round, Stood};
use crate::host::{has, Host};
use serde::{Deserialize, Deserializer, Serialize, Serializer};
use std::sync::Mutex;

/// It isn't a part of what the world is: all are equal. A copy has what came from the host since, if that is written down, and tells
/// it again; else nothing.
#[derive(Default)]
pub struct Runtime {
    /// How many steps the world has done.
    pub(crate) steps: u64,
    /// Whoever wants to be asked whether a run is to end, in a world without host passthrough, and at which step that
    /// was last. Not in a copy.
    pub(crate) asks: Option<(Mutex<Asks>, u64)>,
    pub(crate) host: Option<Box<Mutex<Host>>>,
    /// What was changed by hand in this world so far, the first first. So a history that is done again can note it, as no step did it.
    pub(crate) changed: std::sync::Arc<Vec<crate::drive::ByHand>>,
    /// What a run does here where nothing else is said ([`World::policy`]).
    pub(crate) policy: Policy,
    /// Where the last run was in its round of the threads when it ended, if the next can go on from there.
    pub(crate) round: Option<Box<Round>>,
    /// Where threads stood when a run told of them, as far as they haven't gone on since.
    pub(crate) told: Stood,
    /// What is noted of each step while the world is observed.
    pub(crate) notes: crate::drive::Recorders,
    /// A step has begun and not ended: see [`crate::world::World::begins_to_change`].
    pub(crate) is_midway: bool,
}

impl Clone for Runtime {
    fn clone(&self) -> Runtime {
        let host = self.host.as_ref().and_then(|r| has(r).again());
        Runtime {
            steps: self.steps,
            asks: None,
            host: host.map(|r| Box::new(Mutex::new(r))),
            changed: self.changed.clone(),
            policy: self.policy.clone(),
            round: self.round.clone(),
            told: self.told.clone(),
            notes: self.notes.clone(),
            is_midway: self.is_midway,
        }
    }
}

#[derive(Serialize, Deserialize)]
struct Written<R>(u64, Option<R>, String, String, String);

impl Serialize for Runtime {
    fn serialize<S: Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
        let host = self.host.as_ref().map(|r| has(r));
        // One text, and not a list in which each change would be looked at as a part of the world's state.
        let changed = match self.changed.is_empty() {
            true => String::new(),
            false => serde_json::to_string(&*self.changed).map_err(serde::ser::Error::custom)?,
        };
        let told: Vec<_> = self.told.iter().collect();
        let stopped = match (&self.round, &told[..]) {
            (None, []) => String::new(),
            both => serde_json::to_string(&both).map_err(serde::ser::Error::custom)?,
        };
        Written(self.steps, host.as_deref(), self.policy.to_string(), changed, stopped).serialize(s)
    }
}

impl<'d> Deserialize<'d> for Runtime {
    fn deserialize<D: Deserializer<'d>>(d: D) -> Result<Runtime, D::Error> {
        let Written(steps, host, policy, changed, stopped) = Written::<Host>::deserialize(d)?;
        let (round, told): (_, Vec<_>) = match &*stopped {
            "" => Default::default(),
            both => serde_json::from_str(both).map_err(serde::de::Error::custom)?,
        };
        Ok(Runtime {
            steps,
            asks: None,
            round,
            told: told.into_iter().collect(),
            notes: Default::default(),
            is_midway: false,
            changed: match &*changed {
                "" => Default::default(),
                all => serde_json::from_str::<Vec<_>>(all).map_err(serde::de::Error::custom)?.into(),
            },
            policy: policy.parse().map_err(serde::de::Error::custom)?,
            host: host.map(|r| Box::new(Mutex::new(r))),
        })
    }
}

impl PartialEq for Runtime {
    fn eq(&self, _: &Runtime) -> bool {
        true
    }
}

impl Eq for Runtime {}

impl std::fmt::Debug for Runtime {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str(if self.host.is_some() { "connected to the host" } else { "not connected to the host" })
    }
}
