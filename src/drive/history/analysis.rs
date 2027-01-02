//! The history done again in parts, with what was asked for noted on the way: races, stale loads, the accesses to some places, who
//! stored what. Whoever does it can show how far it is, stop it, and use the session in between.

use super::{nothing_kept, Did, Does, History, Place};
use crate::drive::run::Runner;
use crate::drive::{Point, Run};
use crate::guest::Stop;
use crate::world::World;
use std::sync::Arc;

/// What an [`Analysis`] is to note.
#[derive(Clone, Default, Debug)]
pub struct Wanted {
    /// As [`World::detect_races`], or as the world was told to look for them, such as with [`World::detect_races_in`].
    pub races: bool,
    /// Those too that only a lock put in order ([`World::races_through_locks`]).
    pub potential_races: bool,
    /// As [`History::stale_loads`].
    pub stale_loads: bool,
    /// As [`History::access_log`]. Empty: none.
    pub accesses: Vec<Point>,
    /// As [`History::leaked_files`].
    pub open_files: bool,
    /// As [`History::lock_inversions`].
    pub lock_order_inversions: bool,
    /// As [`History::missed_notifications`].
    pub signals: bool,
    /// As [`History::unsynced_outputs`].
    pub unsynced_outputs: bool,
    /// As [`World::observe`].
    pub observe: bool,
}

impl Wanted {
    /// By their names, which are the same in each binding, and the places whose accesses are logged.
    pub fn of(names: &[impl AsRef<str>], accesses: Vec<Point>) -> Result<Wanted, String> {
        let mut wanted = Wanted { accesses, ..Wanted::default() };
        for name in names {
            *match name.as_ref() {
                "races" => &mut wanted.races,
                "potential races" => &mut wanted.potential_races,
                "stale loads" => &mut wanted.stale_loads,
                "leaked files" => &mut wanted.open_files,
                "lock order inversions" => &mut wanted.lock_order_inversions,
                "missed notifications" => &mut wanted.signals,
                "unsynced outputs" => &mut wanted.unsynced_outputs,
                "origins" => &mut wanted.observe,
                name => return Err(format!("no analysis is called {name:?}")),
            } = true;
        }
        Ok(wanted)
    }
}

/// The history as it was when this was made, done again as far as [`Analysis::advance`] was asked to. Nothing that is done to the
/// original meanwhile changes it.
pub struct Analysis {
    history: History,
    world: World,
    /// How many things are done again.
    done: usize,
    /// The run that is on its way, or how many of a list of steps are done.
    runner: Option<Box<Runner<'static, 'static>>>,
    among: u64,
    steps: u64,
    total: u64,
}

impl History {
    /// All that was done up to here, to be done again in parts with this noted.
    pub fn analyze(&mut self, wanted: &Wanted) -> Result<Analysis, Stop> {
        self.has_changed();
        let mut world = self.begins()?;
        if wanted.races || wanted.potential_races {
            let races = self.now.runtime.notes.races.as_ref().map(|r| r.afresh()).unwrap_or_default();
            world.runtime.notes.races = Some(Arc::new(races));
        }
        if wanted.potential_races {
            world.detect_races_through_locks();
        }
        if wanted.stale_loads {
            world.log_stale_loads();
        }
        if !wanted.accesses.is_empty() {
            world.log_accesses(wanted.accesses.clone());
        }
        if wanted.open_files {
            world.log_open_files();
        }
        if wanted.lock_order_inversions {
            world.log_lock_order();
        }
        if wanted.signals {
            world.log_signals();
        }
        if wanted.unsynced_outputs {
            world.log_unsynced_outputs();
        }
        if wanted.observe {
            world.observe(true);
        }
        let mut history = self.clone();
        history.observed = None;
        history.near.clear();
        let (i, n) = history.at;
        let total = history.done[..i].iter().map(|d| d.steps).sum::<u64>() + n;
        Ok(Analysis { history, world, done: 0, runner: None, among: 0, steps: 0, total })
    }
}

impl Analysis {
    /// How many of the steps are done again.
    pub fn steps(&self) -> u64 {
        self.steps
    }

    /// How many there are.
    pub fn total_steps(&self) -> u64 {
        self.total
    }

    pub fn is_done(&self) -> bool {
        (self.done, self.among) == self.history.at
    }

    /// The world as far as it is done again, with what was noted.
    pub fn world(&self) -> &World {
        &self.world
    }

    /// That world as one of its own without a history, whose [`World::races`], [`History::stale_loads`], [`History::access_log`] and
    /// [`History::leaked_files`] give what was noted.
    pub fn result(&self) -> History {
        History::from(self.world.clone())
    }

    /// Does about so many more steps again, never fewer unless it comes to the end: true, once all are done.
    pub fn advance(&mut self, steps: u64) -> Result<bool, Stop> {
        let until = self.steps.saturating_add(steps.max(1));
        while self.steps < until && !self.is_done() {
            self.goes_on(until - self.steps)?;
        }
        Ok(self.is_done())
    }

    /// Within one of the things that were done, or to its end.
    fn goes_on(&mut self, most: u64) -> Result<(), Stop> {
        let ((i, n), at): (Place, _) = (self.history.at, self.done);
        let did: &Did = &self.history.done[at];
        // Of the last one, maybe only a part.
        let all = if at == i { n } else { did.steps };
        let went = match &did.does {
            Does::Run(run) => {
                let run = Run { most: all, points: vec![], ..(**run).clone() };
                let runner = self.runner.get_or_insert_with(|| Box::new(Runner::new(&self.world, &run, None, None)));
                self.world.is_told_until((all == did.steps).then_some(did.told));
                let ended = runner.goes_until(&mut self.world, runner.n.saturating_add(most));
                self.world.is_told_until(None);
                let went = runner.n - self.among;
                if ended?.is_some() {
                    self.runner = None;
                    if self.among + went != all {
                        return Err(Stop("inconsistent state".into()));
                    }
                }
                went
            }
            Does::Unknown => {
                let mut after = self.history.kept.get(&(at + 1)).cloned().ok_or_else(nothing_kept)?;
                after.takes_notes_of(&mut self.world);
                self.world = after;
                all
            }
            Does::Steps(_) => {
                let went = most.min(all - self.among);
                did.again_from(&mut self.world, self.among, self.among + went)?;
                went
            }
        };
        self.steps += went;
        self.among += went;
        // Its last steps can be done with its end still to come: a run ends only once it looks for the next one.
        if self.among == all && self.runner.is_none() && at < i {
            (self.done, self.among) = (at + 1, 0);
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::{java_machine, started, LoggedAccess, Policy};
    use crate::memory::Memory;

    fn begun(program: &str, memory: &str) -> History {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut world = World::default();
        world.add(started(java_machine("m0", Memory::named(memory).unwrap(), &classes, program).unwrap()).unwrap());
        History::new(world)
    }

    fn wanted() -> Wanted {
        let accesses = vec![Point::Place("HashMap.table".into(), String::new())];
        Wanted { races: true, potential_races: true, stale_loads: true, accesses, ..Wanted::default() }
    }

    /// Runs, runs by chance, single steps and a change by hand are gone over in parts, of any size, with the same result as by the
    /// calls that do it in one go.
    #[test]
    fn an_analysis_in_parts_finds_the_same_as_one_in_one_go() {
        let mut pauses = 0;
        for (program, memory) in [("Contended", "x86"), ("Races", "arm"), ("Formats", "plain"), ("Races", "views")] {
            let mut h = begun(program, memory);
            h.run(&Run { most: 60_000, ..Run::default() }).unwrap();
            for _ in 0..30 {
                let Some(step) = h.can().unwrap().first().copied() else { break };
                h.step(step).unwrap();
            }
            h.run(&Run { most: 20_000, policy: Policy::chaos(7), ..Run::default() }).unwrap();
            h.run(&Run { most: 150_000, policy: Policy::with_quantum(700), ..Run::default() }).unwrap();
            let races = h.with_races(true).unwrap();
            let stale = h.stale_loads().unwrap();
            let accesses: Vec<LoggedAccess> = h.access_log(&wanted().accesses).unwrap();
            for part in [777, 50_000, u64::MAX] {
                let mut a = h.analyze(&wanted()).unwrap();
                let mut before = 0;
                while !a.advance(part).unwrap() {
                    assert!(a.steps() >= before + part && a.steps() < a.total_steps());
                    before = a.steps();
                    pauses += 1;
                }
                assert_eq!((a.steps(), a.total_steps()), (h.steps(), h.steps()));
                let world = a.world();
                assert!(*world == *h.world(), "{program} on {memory}, {part} each");
                assert_eq!(format!("{:?}", world.races()), format!("{:?}", races.races()));
                assert_eq!(world.noted_stale_loads(), &stale[..]);
                assert_eq!(world.logged_accesses(), &accesses[..]);
                let mut result = a.result();
                assert_eq!(result.stale_loads().unwrap(), stale);
                assert_eq!(result.access_log(&wanted().accesses).unwrap(), accesses);
                assert!(result.access_log(&[]).is_err());
            }
        }
        assert!(pauses > 40, "{pauses}");
    }

    /// The history stands exactly between two things that were done; and nothing is asked for.
    #[test]
    fn an_analysis_ends_after_the_last_thing_that_was_done_and_not_after_the_next() {
        let mut h = begun("Formats", "plain");
        for _ in 0..3 {
            h.run(&Run { most: 10_000, ..Run::default() }).unwrap();
        }
        h.back_by(10_000).unwrap();
        assert_eq!(h.steps(), 20_000);
        for part in [3_000, 10_000, u64::MAX] {
            let mut a = h.analyze(&Wanted::default()).unwrap();
            while !a.advance(part).unwrap() {}
            assert_eq!((a.steps(), a.total_steps()), (20_000, 20_000));
            assert!(a.is_done() && *a.world() == *h.world() && a.world().races().is_empty());
        }
    }

    /// The session goes on, or back, while an analysis is under way.
    #[test]
    fn what_the_session_does_meanwhile_changes_nothing_in_an_analysis() {
        let mut h = begun("Formats", "x86");
        h.run(&Run { most: 100_000, ..Run::default() }).unwrap();
        assert_eq!(h.steps(), 100_000);
        let (there, races) = (h.world().clone(), h.with_races(false).unwrap());
        let mut a = h.analyze(&Wanted { races: true, ..Wanted::default() }).unwrap();
        assert!(!a.advance(30_000).unwrap());
        h.back_by(50_000).unwrap();
        h.run(&Run { most: 5_000, policy: Policy::chaos(1), ..Run::default() }).unwrap();
        assert!(!a.advance(30_000).unwrap());
        h.run(&Run { most: 100_000, ..Run::default() }).unwrap();
        while !a.advance(30_000).unwrap() {}
        assert!(*a.world() == there);
        assert_eq!(format!("{:?}", a.world().races()), format!("{:?}", races.races()));
    }
}
