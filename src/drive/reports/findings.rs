//! What the analyses found in a history, all in one form.

use super::{id, is_jdks};
use crate::drive::history::{History, Wanted};
use crate::drive::{Access, LoggedAccess, Origin, PairedCall, Race, Taken};
use crate::guest::Stop;
use crate::world::World;
use serde::{Deserialize, Serialize};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "kebab-case")]
pub(super) enum Kind {
    DataRace,
    /// Of a class that only one thread at a time may use, if the world was told to look for them.
    ConcurrentCalls,
    PotentialRace,
    LostUpdate,
    StaleLoad,
    LeakedFile,
    LockOrderInversion,
    MissedNotification,
    UnsyncedOutput,
    UnpairedCall,
}

const KINDS: [Kind; 9] = [
    Kind::DataRace,
    Kind::ConcurrentCalls,
    Kind::PotentialRace,
    Kind::LostUpdate,
    Kind::StaleLoad,
    Kind::LeakedFile,
    Kind::LockOrderInversion,
    Kind::MissedNotification,
    Kind::UnsyncedOutput,
];

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Options {
    /// None: all of [`KINDS`], or those that an analysis has noted; and [`Kind::UnpairedCall`] if there are `calls`.
    kinds: Option<Vec<Kind>>,
    /// Pairs of methods for [`Kind::UnpairedCall`].
    #[serde(default)]
    calls: Vec<(String, String)>,
}

#[derive(Serialize)]
pub(super) struct Findings {
    findings: Vec<Finding>,
}

#[derive(Serialize)]
struct Finding {
    kind: Kind,
    /// The field, file, object or locks.
    subject: String,
    count: u64,
    /// All of it is the JDK's.
    is_jdk: bool,
    accesses: Vec<Did>,
}

/// An access, or whatever else a thread did.
#[derive(Serialize)]
struct Did {
    thread: String,
    thread_name: String,
    operation: &'static str,
    /// What it was done to, if that isn't the finding's subject.
    #[serde(skip_serializing_if = "Option::is_none")]
    object: Option<String>,
    location: String,
    /// The world's number for it. None: it goes on.
    step: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")]
    value: Option<String>,
    /// The calls, the innermost first, if they are known.
    #[serde(skip_serializing_if = "Vec::is_empty")]
    stack: Vec<String>,
}

impl Did {
    fn new(origin: Origin, thread_name: &str, operation: &'static str, location: String) -> Did {
        let (object, value) = (None, None);
        let (thread, thread_name) = (id(origin.who), thread_name.into());
        Did { thread, thread_name, operation, object, location, step: Some(origin.step), value, stack: vec![] }
    }

    /// `java.util.ArrayList.add:483 from Till.pay:15` is the program's.
    fn is_jdks(&self) -> bool {
        self.location.split(" from ").all(|at| at.is_empty() || is_jdks(at))
    }

    fn of_call(call: PairedCall, operation: &'static str) -> Did {
        Did::new(call.origin, &call.thread, operation, call.location)
    }

    fn of_logged(a: LoggedAccess) -> Did {
        Did { value: a.loaded.or(a.stored), ..Did::new(a.origin, &a.name, a.kind, a.location) }
    }

    fn of_lock(thread: &str, t: Taken) -> Did {
        Did { object: Some(t.lock), stack: t.stack, ..Did::new(t.origin, thread, "lock", t.location) }
    }
}

impl Finding {
    fn new(kind: Kind, subject: impl Into<String>, count: u64, accesses: Vec<Did>) -> Finding {
        let is_jdk = accesses.iter().all(Did::is_jdks);
        Finding { kind, subject: subject.into(), count, is_jdk, accesses }
    }

    fn in_order(mut self) -> Finding {
        self.accesses.sort_by_key(|a| a.step.unwrap_or(u64::MAX));
        self
    }
}

impl History {
    pub(super) fn findings(&mut self, options: &Options) -> Result<Findings, Stop> {
        let mut kinds = match &options.kinds {
            Some(kinds) => kinds.clone(),
            None if self.is_kept() => KINDS.to_vec(),
            None => KINDS.into_iter().filter(|k| self.has_noted(*k)).collect(),
        };
        if options.kinds.is_none() && !options.calls.is_empty() {
            kinds.push(Kind::UnpairedCall);
        }
        if kinds.contains(&Kind::UnpairedCall) && options.calls.is_empty() {
            return Err(Stop("unpaired-call needs calls: [[acquire, release], ...]".into()));
        }
        if kinds.is_empty() && !self.is_kept() {
            return Err(Stop("no history recorded: turn on the world's `history` before the run".into()));
        }
        let mut all = vec![];
        if kinds.contains(&Kind::UnpairedCall) {
            for (acquire, release) in &options.calls {
                all.extend(self.unpaired_calls(acquire, release)?.into_iter().map(|c| {
                    let call = Did::of_call(c.call, if c.is_release { "release" } else { "acquire" });
                    let earlier = c.earlier.map(|e| Did::of_call(e, "release"));
                    Finding::new(Kind::UnpairedCall, c.object, 1, earlier.into_iter().chain([call]).collect())
                }));
            }
        }
        kinds.retain(|k| *k != Kind::UnpairedCall);
        if self.is_kept() && !kinds.is_empty() {
            self.noted(&kinds)?.adds(&kinds, &mut all)?;
        } else if let Some(kind) = kinds.iter().find(|k| !self.has_noted(**k)) {
            let kind = serde_json::to_string(kind).unwrap_or_default();
            return Err(Stop(format!(
                "no history recorded, nor an analysis for {kind}: turn on the world's `history` before the run"
            )));
        } else {
            self.adds(&kinds, &mut all)?;
        }
        all.sort_by_key(|f| (f.is_jdk, f.accesses.iter().filter_map(|a| a.step).min()));
        Ok(Findings { findings: all })
    }

    /// The history done again once, with all of this noted.
    fn noted(&mut self, kinds: &[Kind]) -> Result<History, Stop> {
        let has = |k| kinds.contains(&k);
        let mut replay = self.analyze(&Wanted {
            races: has(Kind::DataRace) || has(Kind::ConcurrentCalls) || has(Kind::LostUpdate),
            potential_races: has(Kind::PotentialRace),
            stale_loads: has(Kind::StaleLoad),
            open_files: has(Kind::LeakedFile),
            lock_order_inversions: has(Kind::LockOrderInversion),
            signals: has(Kind::MissedNotification),
            unsynced_outputs: has(Kind::UnsyncedOutput),
            ..Wanted::default()
        })?;
        replay.advance(u64::MAX)?;
        Ok(replay.result())
    }

    fn has_noted(&self, kind: Kind) -> bool {
        let (races, outside) = (self.runtime.notes.races.as_ref(), &self.runtime);
        match kind {
            Kind::DataRace | Kind::ConcurrentCalls | Kind::LostUpdate => races.is_some_and(|r| r.looks_for_races()),
            Kind::PotentialRace => races.is_some_and(|r| r.looks_through_locks()),
            Kind::StaleLoad => outside.notes.stale.is_some(),
            Kind::LeakedFile => outside.notes.files.is_some(),
            Kind::LockOrderInversion => races.is_some_and(|r| r.locks.is_some()),
            Kind::MissedNotification => self.logs_signals(),
            Kind::UnsyncedOutput => outside.notes.unsynced.is_some(),
            Kind::UnpairedCall => false,
        }
    }

    /// Those of these kinds that are noted here.
    fn adds(&mut self, kinds: &[Kind], all: &mut Vec<Finding>) -> Result<(), Stop> {
        for kind in kinds {
            match kind {
                Kind::DataRace => all.extend(races(self, *kind, self.races().iter().filter(|r| !r.first.calls))),
                Kind::ConcurrentCalls => all.extend(races(self, *kind, self.races().iter().filter(|r| r.first.calls))),
                Kind::PotentialRace => all.extend(races(self, *kind, self.races_through_locks().into_iter())),
                Kind::LostUpdate => all.extend(self.lost_updates().iter().map(|u| {
                    let accesses = [&u.load, &u.store, &u.other].map(|a| access(self, u.of, a));
                    Finding::new(*kind, &*u.name, 1, accesses.into())
                })),
                Kind::StaleLoad => all.extend(self.stale_loads()?.into_iter().map(|s| {
                    Finding::new(*kind, s.name, s.times, [s.store, s.load].map(Did::of_logged).into()).in_order()
                })),
                Kind::LeakedFile => all.extend(self.leaked_files(false)?.into_iter().map(|f| {
                    let opened = Did { stack: f.stack(), ..Did::new(f.opened, &f.thread, "open", f.location) };
                    Finding::new(*kind, f.name, 1, vec![Did { object: Some(f.kind.into()), ..opened }])
                })),
                Kind::LockOrderInversion => all.extend(self.lock_inversions(false)?.into_iter().map(|i| {
                    let locks: Vec<_> = i.acquisitions.iter().map(|a| &*a.held.lock).collect();
                    let locks = locks.join(", ");
                    // Two for each thread: the lock it held, and the one it took then.
                    let pair = |n: crate::drive::Nested| [n.held, n.acquired].map(|t| Did::of_lock(&n.thread, t));
                    Finding::new(*kind, locks, i.times, i.acquisitions.into_iter().flat_map(pair).collect())
                })),
                Kind::MissedNotification => all.extend(self.missed_notifications(false)?.into_iter().map(|n| {
                    let notified = Did::new(n.origin, &n.notified_by, n.does, n.location);
                    let waits = Did::new(Origin { who: n.who, ..n.origin }, &n.thread, "wait", n.waits_at);
                    Finding::new(*kind, n.on, 1, vec![notified, Did { step: None, ..waits }])
                })),
                Kind::UnsyncedOutput => all.extend(self.unsynced_outputs()?.into_iter().map(|o| {
                    let written = Did::new(o.written, &o.thread, o.does, o.written_at);
                    let sent = Did { object: Some(o.to), ..Did::new(o.sent, &o.thread, "write", o.sent_at) };
                    Finding::new(*kind, o.path, o.times, vec![written, sent])
                })),
                Kind::UnpairedCall => (),
            }
        }
        Ok(())
    }
}

fn access(world: &World, of: (u32, u32), a: &Access) -> Did {
    Did::new(a.origin, &world.name_then(a.origin).unwrap_or_default(), a.op(), world.access_shown(of, a))
}

fn races<'a>(world: &World, kind: Kind, all: impl Iterator<Item = &'a Race>) -> Vec<Finding> {
    let accesses = |r: &Race| [&r.first, &r.second].map(|a| access(world, r.of, a)).into();
    all.map(|r| Finding::new(kind, &*r.name, r.times, accesses(r)).in_order()).collect()
}
