//! Back in time. Nothing runs backwards: what was done is written down, and the same is done again, up to an earlier place.
//!
//! What can be done again is data: a list of steps, or a [`Run`], which chooses the steps itself and has no other state than
//! what is written in it. After anything else, the world is kept as it was then. So it is, too, now and then on a long way, so that
//! to go back never takes much longer than some seconds of running. And once somebody goes back, worlds near to there are kept
//! for a while, since the next step back is seldom far: see `near`.
//!
//! What was done on the host can't be done again. But what came from it is written down with the rest: a copy of such a world has it told
//! again, and that one can go back while the real one goes on. There the threads go as they went, and to go on is to go along
//! what was done, up to its end.
//!
//! What a run comes past is found by doing it again and being told where ([`World::run_past`]).

mod analysis;
mod bookmarks;
pub mod file;
mod near;

pub use analysis::{Analysis, Wanted};
pub use bookmarks::Bookmark;

use crate::drive::change::Given;
use crate::drive::expressions::{Evaluated, Named};
use crate::drive::history::file::Line;
use crate::drive::history::near::Near;
use crate::drive::profile::Profile;
use crate::drive::run::{all_told, is_known, Asks, Begins, Runner, Stood, Turns, Watch};
use crate::drive::timeline::{Lane, Lanes};
use crate::drive::Who;
use crate::drive::{
    Ended, LeakedFile, Link, LockInversion, LoggedAccess, MissedNotification, Point, Policy, Run, StaleLoad, StepScope,
    Tells, Told, UnsyncedOutput,
};
use crate::guest::Stop;
use crate::jvm::Jvm;
use crate::os::Body;
use crate::world::{Step, World};
use std::collections::{BTreeMap, BTreeSet};
use std::ops::{Deref, DerefMut};

/// After so many steps the world is kept.
const EVERY: u64 = 1_000_000;
/// Once there are more, every other one goes, and the next are twice as far apart.
const KEPT: usize = 32;
const LIVE: &str = "changes to the host cannot be undone; only a copy of this world can step back";
const AS_IT_WENT: &str = "not possible within a recorded run: go to its end first";

#[derive(Clone, Debug)]
enum Does {
    Steps(Vec<Step>),
    Run(Box<Run>),
    /// Something else: the world after it is kept. It counts as one step.
    Unknown,
}

#[derive(Clone, Debug)]
struct Did {
    does: Does,
    steps: u64,
    /// The place then in what came from the host: some may have come after the last step.
    told: usize,
}

impl Did {
    /// Its first so many steps, on the world before it.
    fn again(&self, world: &mut World, n: u64) -> Result<(), Stop> {
        self.again_from(world, 0, n)
    }

    /// The same, on a world that some of its steps were done on. Only steps can be gone on with: a run would begin a new turn.
    fn again_from(&self, world: &mut World, from: u64, n: u64) -> Result<(), Stop> {
        world.is_told_until((n == self.steps).then_some(self.told));
        let done = match &self.does {
            Does::Steps(all) => all[from as usize..n as usize].iter().try_for_each(|s| world.must_step(*s)),
            Does::Run(run) => world.run(&Run { most: n, ..(**run).clone() }).and_then(|(_, went)| match went == n {
                true => Ok(()),
                false => Err(Stop(format!("the run took {went} steps to where it had taken {n}"))),
            }),
            Does::Unknown if n == 0 => Ok(()),
            Does::Unknown => Err(Stop("a change to the world here was not recorded".into())),
        };
        world.is_told_until(None);
        done
    }

    /// The same, and tells of each time that a thread stands at one of the points and then goes on. At the places in `told` they
    /// have been told of already; those at its end are given back.
    fn comes_past(
        &self,
        world: &mut World,
        n: u64,
        points: &Points,
        mut told: Stood,
        tells: Tells,
    ) -> Result<Stood, Stop> {
        match &self.does {
            Does::Run(run) => {
                world.is_told_until((n == self.steps).then_some(self.told));
                let past = all_told(&run.past, &told);
                let run = Run { points: points.to_vec(), most: n, past, ..(**run).clone() };
                let mut runner = Runner::new(world, &run, None, Some(tells));
                let done = runner.goes(world);
                world.is_told_until(None);
                done?;
                told = runner.into_told();
            }
            Does::Steps(all) => {
                let mut new = Stood::new();
                let mut watch = Watch::new(world, Run { points: points.to_vec(), ..Run::default() }.into(), None);
                for (n, s) in (0..n).zip(all) {
                    let is_told = s.thread().is_some_and(|who| is_known(world, who, &mut told));
                    if let Some(places) = s.thread().filter(|_| is_told).and_then(|who| told.get_mut(&who)) {
                        places.pop();
                    }
                    if let Some(who) = s.thread().filter(|_| !is_told) {
                        let mine = points.iter().map(|(of, p)| (of.is_empty() || of.contains(&who), p));
                        for (i, (_, p)) in mine.enumerate().filter(|(_, (is, _))| *is) {
                            if world.is_at(who, std::slice::from_ref(p))?.is_some() {
                                tells(world, who, i, n);
                                new.insert(who, vec![world.position(who)]);
                                break;
                            }
                        }
                    }
                    world.must_step(*s)?;
                    // What the thread has printed, or a class that it has defined.
                    if let Some(who) = s.thread() {
                        if let Some(i) = watch.says(world, who).or_else(|| watch.defined(world, who)) {
                            tells(world, who, i, n + 1);
                            new.insert(who, vec![world.position(who)]);
                        }
                    }
                }
                told = all_told(&told, &new);
            }
            Does::Unknown => self.again(world, n)?,
        }
        Ok(told)
    }
}

impl Did {
    /// All of it, and tells of each turn that a thread has, and in between after `each` steps.
    fn by_turns(
        &self,
        world: &mut World,
        each: u64,
        mut tells: impl FnMut(&World, Who, u64) + Send,
    ) -> Result<(), Stop> {
        match &self.does {
            Does::Run(run) => {
                world.is_told_until(Some(self.told));
                let done =
                    world.run_by_turns(&Run { most: self.steps, ..(**run).clone() }, Turns { tells: &mut tells, each });
                world.is_told_until(None);
                done.map(|_| ())
            }
            Does::Steps(all) => (1..).zip(all).try_for_each(|(n, s)| {
                world.must_step(*s)?;
                s.thread().into_iter().for_each(|who| tells(world, who, n));
                Ok(())
            }),
            Does::Unknown => self.again(world, self.steps),
        }
    }

    /// All of it, looked at by a profile.
    fn profiled(&self, world: &mut World, profile: &mut Profile) -> Result<(), Stop> {
        match &self.does {
            Does::Run(run) => {
                world.is_told_until(Some(self.told));
                let done = world.run_with(&Run { most: self.steps, ..(**run).clone() }, Some(profile));
                world.is_told_until(None);
                done.map(|_| ())
            }
            Does::Steps(all) => all.iter().try_for_each(|s| {
                let who = s.thread().filter(|_| profile.is_due());
                let seen = who.and_then(|who| profile.looks(world, who));
                world.must_step(*s)?;
                if s.thread().is_some() {
                    profile.passes(1, seen);
                }
                Ok(())
            }),
            Does::Unknown => self.again(world, self.steps),
        }
    }
}

/// Points, each with the threads that it is for: none are all.
type Points = [(Vec<Who>, Point)];
/// So many things were done, and so many steps of the next.
type Place = (usize, u64);
/// What was done, each with its place in the log, where in it the world is, and the worlds that can't be made again, each after so many things.
type Parts<'h> = (Vec<(Vec<Line>, usize)>, Place, Vec<(usize, &'h World)>);

/// A world, and how it came to be as it is. As a world it can be looked at and changed in every way: what isn't one of the methods
/// here can't be done again, but can be gone back over.
#[derive(Clone)]
pub struct History {
    now: World,
    /// Whether anything is written down.
    keeps: bool,
    done: Vec<Did>,
    /// Where in it the world is. What comes after it was gone back over, and is dropped once something else is done.
    at: Place,
    /// Worlds as they were after so many things.
    kept: BTreeMap<usize, World>,
    /// It is being changed in a way that isn't known: what came of it is to be kept.
    changes: bool,
    /// After so many steps the world is kept.
    every: u64,
    /// The observed world that [`History::observed`] made last, and where that is: after something that was done, or among steps.
    observed: Option<(Place, World)>,
    /// Worlds near to where somebody went back to. They only save time.
    near: Near,
    /// In the order of the history.
    bookmarks: Vec<Bookmark>,
}

impl From<World> for History {
    /// Without a history: only the world.
    fn from(now: World) -> History {
        let (done, at, kept) = (vec![], (0, 0), BTreeMap::new());
        let near = Near::default();
        History {
            now,
            keeps: false,
            done,
            at,
            kept,
            changes: false,
            every: EVERY,
            observed: None,
            near,
            bookmarks: vec![],
        }
    }
}

impl Deref for History {
    type Target = World;

    fn deref(&self) -> &World {
        &self.now
    }
}

impl DerefMut for History {
    fn deref_mut(&mut self) -> &mut World {
        if self.keeps && !self.changes {
            self.did(Does::Unknown, 1);
            self.changes = true;
        }
        &mut self.now
    }
}

impl History {
    /// [`World::set_policy`], here and wherever the history goes: nothing of the world changes, so nothing is written down.
    pub fn set_policy(&mut self, policy: Policy) {
        self.now.set_policy(policy);
    }

    /// [`World::set_stop_check`]: it is about who drives, so nothing of it is written down.
    pub fn set_stop_check(&mut self, asks: Option<Asks>) {
        self.now.set_stop_check(asks);
    }

    /// The world is observed from now on, or no longer ([`World::observe`]): here and wherever the history can go
    /// back to, so that what is done again from there is noted too. Nothing of the world itself changes.
    pub fn observe(&mut self, on: bool) {
        self.now.observe(on);
        self.kept.values_mut().for_each(|w| w.observe(on));
        self.near.clear();
        self.observed = None;
    }

    /// [`World::detect_races`], in the same way: what is done from now on is looked at.
    pub fn detect_races(&mut self, on: bool) {
        self.now.detect_races(on);
        self.kept.values_mut().for_each(|w| w.detect_races(on));
        self.near.clear();
    }

    /// The same, as [`World::detect_races_through_locks`].
    pub fn detect_races_through_locks(&mut self) {
        self.now.detect_races_through_locks();
        self.kept.values_mut().for_each(|w| w.detect_races_through_locks());
        self.near.clear();
    }

    /// The same, as [`World::detect_races_in`].
    pub fn detect_races_in(&mut self, packages: &[String]) {
        self.now.detect_races_in(packages);
        self.kept.values_mut().for_each(|w| w.detect_races_in(packages));
        self.near.clear();
    }

    /// [`World::tag`], which changes nothing of the world itself.
    pub fn tag(&mut self, of: (u32, u32), object: u64, name: &str) {
        self.now.tag(of, object, name);
    }

    /// It begins here.
    pub fn new(world: World) -> History {
        let mut h = History::from(world);
        h.set_recording(true);
        h
    }

    pub fn is_kept(&self) -> bool {
        self.keeps
    }

    /// From now on, or no longer.
    pub fn set_recording(&mut self, on: bool) {
        *self = History::from(std::mem::take(&mut self.now));
        self.keeps = on;
        if on {
            self.now.records();
            self.kept.insert(0, self.now.clone());
        }
    }

    pub fn world(&self) -> &World {
        &self.now
    }

    pub(crate) fn parts(&self) -> Parts<'_> {
        let lines = |d: &Did| match &d.does {
            Does::Steps(all) => all.iter().map(|s| Line::Step(*s)).collect(),
            Does::Run(run) => vec![Line::Run(Box::new(Run { most: d.steps, ..(**run).clone() }))],
            Does::Unknown => vec![Line::Changed],
        };
        let mut worlds: Vec<_> =
            self.kept.iter().filter(|(i, _)| is_needed(&self.done, **i)).map(|(i, w)| (*i, w)).collect();
        if self.changes {
            worlds.push((self.done.len(), &self.now));
        }
        (self.done.iter().map(|d| (lines(d), d.told)).collect(), self.at, worlds)
    }

    /// The history that has these parts.
    pub(crate) fn again(
        done: Vec<(Vec<Line>, usize)>,
        at: Place,
        worlds: Vec<(usize, World)>,
    ) -> Result<History, Stop> {
        let wrong = || Stop("inconsistent state".into());
        let mut given: BTreeMap<usize, World> = worlds.into_iter().collect();
        let mut h = History::new(given.remove(&0).ok_or_else(wrong)?);
        for (d, told) in done {
            let n = h.done.len() + 1;
            h.now.is_told_until(Some(told));
            let does = match &d[..] {
                [Line::Changed] => {
                    h.now = given.remove(&n).ok_or_else(wrong)?;
                    h.kept.insert(n, h.now.clone());
                    Does::Unknown
                }
                [Line::Run(run)] => {
                    if h.now.run(&Run { points: vec![], ..(**run).clone() })?.1 != run.most {
                        return Err(wrong());
                    }
                    Does::Run(run.clone())
                }
                all => {
                    let step = |l: &Line| if let Line::Step(s) = l { Ok(*s) } else { Err(wrong()) };
                    let all = all.iter().map(step).collect::<Result<Vec<Step>, Stop>>()?;
                    all.iter().try_for_each(|s| h.now.must_step(*s))?;
                    Does::Steps(all)
                }
            };
            let steps = match &does {
                Does::Steps(all) => all.len() as u64,
                Does::Run(run) => run.most,
                Does::Unknown => 1,
            };
            h.now.is_told_until(None);
            h.done.push(Did { does, steps, told });
            h.at = (n, 0);
            h.keeps_now_and_then();
        }
        if at.0 > h.done.len() || at.1 > 0 && h.done.get(at.0).is_none_or(|d| at.1 >= d.steps) {
            return Err(wrong());
        }
        if at != h.at {
            h.goes_to(at)?;
        }
        Ok(h)
    }

    /// How many steps there are to go back over.
    pub fn steps(&self) -> u64 {
        self.done[..self.at.0].iter().map(|d| d.steps).sum::<u64>() + self.at.1
    }

    /// Goes on as [`World::run_with`] does.
    pub fn run_with(&mut self, run: &Run, profile: Option<&mut Profile>) -> Result<(Ended, u64), Stop> {
        self.run_told(run, profile, &mut Told::default())
    }

    /// Goes on as [`World::run_told`] does. A run that goes along what was done before tells nothing.
    pub fn run_told(
        &mut self,
        run: &Run,
        profile: Option<&mut Profile>,
        tally: &mut Told,
    ) -> Result<(Ended, u64), Stop> {
        self.has_changed();
        if !self.keeps {
            return self.now.run_told(run, profile, tally);
        }
        if self.is_along() {
            return self.goes_along(run);
        }
        let told = self.now.told();
        let begins = match &run.begins {
            Begins::WhereTheLastEnded => Begins::At(self.now.runtime.round.clone().filter(|r| r.is_for(run))),
            at => at.clone(),
        };
        let ended = self.now.run_told(run, profile, tally);
        match &ended {
            // Whatever stopped it, no point does the next time. With host passthrough it may only have waited.
            Ok((_, n)) if *n > 0 || self.now.told() > told => {
                let mut asked =
                    [&run.asked[..], &run.points.iter().flat_map(|p| p.0.clone()).collect::<Vec<_>>()].concat();
                asked.sort();
                asked.dedup();
                self.did(Does::Run(Box::new(Run { points: vec![], asked, begins, ..run.clone() })), *n)
            }
            Ok(_) => {}
            // How far it came isn't known.
            Err(_) => {
                self.did(Does::Unknown, 1);
                self.changes = true;
            }
        }
        ended
    }

    pub fn run(&mut self, run: &Run) -> Result<(Ended, u64), Stop> {
        self.run_with(run, None)
    }

    /// One step. False: it can't be done now.
    pub fn step(&mut self, step: Step) -> Result<bool, Stop> {
        self.has_changed();
        if self.is_along() {
            let Step::Thread(m, p, t) = step else { return Err(Stop(AS_IT_WENT.into())) };
            let run = Run { points: vec![(vec![(m, p, t)], Point::Any)], ..Run::default() };
            return self.goes_along(&run).map(|(ended, _)| matches!(ended, Ended::At(..)));
        }
        let is_recorded = self.keeps && self.next_recorded() == Some(step);
        let could = match self.now.step(step) {
            Ok(could) => could,
            Err(stop) => {
                // What it did before it stopped isn't known.
                if self.keeps {
                    self.did(Does::Unknown, 1);
                    self.changes = true;
                }
                return Err(stop);
            }
        };
        if could && is_recorded {
            // The same run as before: what comes after it stays.
            let (i, n) = self.at;
            self.at = if n + 1 == self.done[i].steps { (i + 1, 0) } else { (i, n + 1) };
        } else if could && self.keeps {
            self.did(Does::Steps(vec![step]), 1);
        }
        Ok(could)
    }

    /// The step that was done next before the world went back, if steps were done one by one there. What a [`Run`] did isn't
    /// written down.
    fn next_recorded(&self) -> Option<Step> {
        match &self.done.get(self.at.0)?.does {
            Does::Steps(all) => all.get(self.at.1 as usize).copied(),
            Does::Run(_) | Does::Unknown => None,
        }
    }

    /// It stands within a recording.
    fn is_along(&self) -> bool {
        self.now.is_recorded() && self.at.0 < self.done.len()
    }

    /// On through what was recorded: to a point, by so many steps, or to its end. Who goes when is as it was, whatever the run says.
    fn goes_along(&mut self, run: &Run) -> Result<(Ended, u64), Stop> {
        let (here, before) = (self.at, self.steps());
        let found = self.on_to(&run.points)?;
        if self.steps() - before > run.most {
            self.goes_to(here)?;
            self.goes_by_steps(before + run.most)?;
            return Ok((Ended::Long, run.most));
        }
        let ended = found.map_or(Ended::Rests, |(who, i)| Ended::At(who, i));
        Ok((ended, self.steps() - before))
    }

    /// A change by hand, which can fail: then the world and what comes after it in the history are as before.
    fn edits<T>(&mut self, edit: impl FnOnce(&mut World) -> Result<T, String>) -> Result<T, String> {
        if !self.keeps || self.now.is_live() {
            return edit(self);
        }
        let before = self.now.clone();
        let done = edit(&mut self.now);
        match &done {
            Ok(_) if !self.changes => {
                self.did(Does::Unknown, 1);
                self.changes = true;
            }
            Ok(_) => {}
            Err(_) => self.now = before,
        }
        done
    }

    /// [`World::change`].
    pub fn change(&mut self, of: (u32, u32), at: u64, value: Given) -> Result<(), String> {
        self.edits(|w| w.change(of, at, value))
    }

    /// [`World::change_local`].
    pub fn change_local(&mut self, who: Who, call: usize, name: &str, value: Given) -> Result<(), String> {
        self.edits(|w| w.change_local(who, call, name, value))
    }

    /// [`World::force_return`].
    pub fn force_return(&mut self, who: Who, value: Option<Given>) -> Result<(), String> {
        self.edits(|w| w.force_return(who, value))
    }

    /// [`World::repeat_call`].
    pub fn repeat_call(&mut self, who: Who) -> Result<(), String> {
        self.edits(|w| w.repeat_call(who))
    }

    /// [`World::detach_call`].
    pub fn detach_call(&mut self, who: Who, value: Option<Given>) -> Result<Who, String> {
        self.edits(|w| w.detach_call(who, value))
    }

    /// [`World::evaluate`].
    pub fn evaluate(
        &mut self,
        who: Who,
        call: usize,
        text: &str,
        names: &[(String, Named)],
    ) -> Result<Evaluated, String> {
        self.edits(|w| w.evaluate(who, call, text, names))
    }

    fn has_changed(&mut self) {
        if std::mem::take(&mut self.changes) {
            self.kept.insert(self.done.len(), self.now.clone());
        }
    }

    /// Writes down what was just done. What was ahead goes.
    fn did(&mut self, does: Does, steps: u64) {
        let (i, n) = self.at;
        if !self.bookmarks.is_empty() {
            let here = self.steps();
            self.bookmarks.retain(|b| b.at <= here);
        }
        self.kept.retain(|k, _| *k <= i);
        self.near.ends((i, n));
        self.observed.take_if(|(at, _)| *at > (i, n));
        self.done.truncate(if n > 0 { i + 1 } else { i });
        if n > 0 {
            // Within a recording only a change by hand is made here, and that hears nothing from the outside.
            (self.done[i].steps, self.done[i].told) = (n, self.now.told());
            if let Does::Steps(all) = &mut self.done[i].does {
                all.truncate(n as usize);
            }
        }
        let told = self.now.told();
        let is_kept_here = self.kept.contains_key(&self.done.len());
        let place = self.done.len().saturating_sub(1);
        match (does, self.done.last_mut()) {
            (Does::Steps(new), Some(Did { does: Does::Steps(all), steps: before, told: last })) if !is_kept_here => {
                if let Some((at, _)) = self.observed.as_mut().filter(|(at, _)| *at == (place + 1, 0)) {
                    *at = (place, *before);
                }
                all.extend(new);
                *before += steps;
                *last = told;
            }
            (does, _) => self.done.push(Did { does, steps, told }),
        }
        self.at = (self.done.len(), 0);
        self.keeps_now_and_then();
    }

    fn keeps_now_and_then(&mut self) {
        // What really goes on isn't held up for it.
        if self.now.is_live() {
            return;
        }
        let last = self.kept.keys().last().copied().unwrap_or(0);
        if self.done[last..].iter().map(|d| d.steps).sum::<u64>() > self.every {
            self.kept.insert(self.done.len(), self.now.clone());
        }
        let done = &self.done;
        if self.kept.len() > KEPT && self.kept.keys().filter(|i| !is_needed(done, **i)).count() > KEPT {
            self.every *= 2;
            let mut goes = false;
            self.kept.retain(|i, _| {
                goes = !goes;
                is_needed(done, *i) || goes
            });
        }
    }

    /// The world as it was there.
    fn world_at(&self, (i, n): Place) -> Result<World, Stop> {
        if let Some(world) = self.world_from_near((i, n)) {
            return world;
        }
        let (from, world) = self.kept.range(..=i).next_back().ok_or_else(nothing_kept)?;
        let mut world = world.clone();
        self.done[*from..i].iter().try_for_each(|d| d.again(&mut world, d.steps))?;
        if n > 0 {
            self.done[i].again(&mut world, n)?;
        }
        Ok(world)
    }

    /// The world as it is now, made again from where the history begins, with all that `notes` turns on noted on the way:
    /// [`World::observe`], [`World::detect_races`]. So a session needn't note anything until somebody asks. What a change by hand
    /// did isn't noted, nor what a process did that a script plays; what was noted before it stays.
    pub fn replay_with(&mut self, notes: impl FnOnce(&mut World)) -> Result<World, Stop> {
        self.has_changed();
        let mut world = self.begins()?;
        notes(&mut world);
        let to = self.at;
        self.goes_on(world, (0, 0), to)
    }

    /// The world with the races of all of its history, for which it is done again. Looked for is what this world was told to look for,
    /// such as [`World::detect_races_in`], or else every race; and [`World::races_through_locks`], too, if that is asked for here.
    pub fn with_races(&mut self, through_locks: bool) -> Result<World, Stop> {
        let races = self.now.runtime.notes.races.as_ref().map(|r| r.afresh()).unwrap_or_default();
        self.replay_with(|w| {
            w.runtime.notes.races = Some(std::sync::Arc::new(races));
            if through_locks {
                w.detect_races_through_locks();
            }
        })
    }

    /// The accesses to these places since the history began, the first first: the history is done again, and the world stays as
    /// it is. Not among them is what [`History::replay_with`] can't note.
    ///
    /// Without a history it has what was noted, as in the world of an [`Analysis`]: only the same places then.
    pub fn access_log(&mut self, places: &[Point]) -> Result<Vec<LoggedAccess>, Stop> {
        if !self.keeps && self.now.is_logging(places) {
            return Ok(self.now.logged_accesses().to_vec());
        }
        let world = self.replay_with(|w| w.log_accesses(places.to_vec()))?;
        Ok(world.logged_accesses().to_vec())
    }

    /// The loads since the history began that gave an older value than another thread's last store, as [`History::access_log`]
    /// has the accesses.
    pub fn stale_loads(&mut self) -> Result<Vec<StaleLoad>, Stop> {
        if !self.keeps && self.now.runtime.notes.stale.is_some() {
            return Ok(self.now.noted_stale_loads().to_vec());
        }
        let world = self.replay_with(World::log_stale_loads)?;
        Ok(world.noted_stale_loads().to_vec())
    }

    /// What the program has left open, as [`World::open_files`] has it, noted since the history began. With `all` also what the program
    /// can still close, and what the JDK has open for itself.
    pub fn leaked_files(&mut self, all: bool) -> Result<Vec<LeakedFile>, Stop> {
        let open = if !self.keeps && self.now.runtime.notes.files.is_some() {
            self.now.open_files()
        } else {
            self.replay_with(World::log_open_files)?.open_files()
        };
        Ok(open.into_iter().filter(|f| all || !f.is_reachable && !f.is_jdks).collect())
    }

    /// Threads that wait for what was notified or signalled before, as [`World::missed_notifications`] has them, looked for since the
    /// history began. With `all` also those that wait within something of the JDK, such as a queue.
    pub fn missed_notifications(&mut self, all: bool) -> Result<Vec<MissedNotification>, Stop> {
        let found = if !self.keeps && self.now.logs_signals() {
            self.now.missed_notifications()
        } else {
            self.replay_with(World::log_signals)?.missed_notifications()
        };
        Ok(found.into_iter().filter(|n| all || n.is_direct).collect())
    }

    /// Output of threads whose last writes to files weren't durable by then, since the history began: [`World::unsynced_outputs`].
    pub fn unsynced_outputs(&mut self) -> Result<Vec<UnsyncedOutput>, Stop> {
        if !self.keeps && self.now.runtime.notes.unsynced.is_some() {
            return Ok(self.now.unsynced_outputs().to_vec());
        }
        Ok(self.replay_with(World::log_unsynced_outputs)?.unsynced_outputs().to_vec())
    }

    /// Locks that threads took in opposite orders since the history began, as [`World::lock_inversions`] has them. With `all` also those
    /// where a further lock keeps the threads from waiting for one another.
    pub fn lock_inversions(&mut self, all: bool) -> Result<Vec<LockInversion>, Stop> {
        let found = if !self.keeps && self.now.runtime.notes.races.as_ref().is_some_and(|r| r.locks.is_some()) {
            self.now.lock_inversions()
        } else {
            self.replay_with(World::log_lock_order)?.lock_inversions()
        };
        Ok(found.into_iter().filter(|i| all || i.guard.is_none()).collect())
    }

    /// What orders two accesses, each by its thread and the number of its step, in the history done again. None: nothing does.
    pub fn happens_before(
        &mut self,
        first: (Who, u64),
        second: (Who, u64),
    ) -> Result<Result<Option<Vec<Link>>, String>, Stop> {
        Ok(self.replay_with(|w| w.follow_order(first, second))?.followed_order())
    }

    /// The world as it is now, observed since the history began, as [`History::replay_with`] makes it. Asked again further on, it
    /// only does again what came since.
    pub fn observed(&mut self) -> Result<World, Stop> {
        self.has_changed();
        if self.now.is_observed() {
            return Ok(self.now.clone());
        }
        let (i, n) = self.at;
        let (from, world) = match self.observed.take().filter(|(at, _)| *at <= self.at) {
            Some(it) => it,
            None => {
                let mut world = self.begins()?;
                world.observe(true);
                ((0, 0), world)
            }
        };
        let is_among_steps = matches!(self.done.get(i), Some(Did { does: Does::Steps(_), .. }));
        let near = if is_among_steps { (i, n) } else { (i, 0) };
        let world = self.goes_on(world, from, near)?;
        self.observed = Some((near, world.clone()));
        self.goes_on(world, near, (i, n))
    }

    /// Whether something was done to the world that can't be done again as steps: a script's calls for a process that it plays.
    pub(super) fn has_unknown(&self) -> bool {
        self.done.iter().any(|d| matches!(d.does, Does::Unknown))
    }

    /// The world that the history begins with. What was done on the host isn't done there again.
    fn begins(&self) -> Result<World, Stop> {
        match self.now.is_live() {
            true => Err(Stop(LIVE.into())),
            false => self.kept.get(&0).cloned().ok_or_else(nothing_kept),
        }
    }

    /// This world, which is as it was at the first place, with what was done from there to the other.
    fn goes_on(&self, mut world: World, (first, mut m): Place, (i, n): Place) -> Result<World, Stop> {
        for (i, did) in self.done[..i].iter().enumerate().skip(first) {
            if let (Does::Unknown, Some(after)) = (&did.does, self.kept.get(&(i + 1))) {
                let mut after = after.clone();
                after.takes_notes_of(&mut world);
                world = after;
            } else {
                did.again_from(&mut world, m, did.steps)?;
            }
            m = 0;
        }
        if n > m {
            self.done[i].again_from(&mut world, m, n)?;
        }
        Ok(world)
    }

    fn goes_to(&mut self, (i, n): Place) -> Result<(), Stop> {
        if self.now.is_live() {
            return Err(Stop(LIVE.into()));
        }
        self.has_changed();
        let to = if self.done.get(i).is_some_and(|d| n > 0 && n >= d.steps) { (i + 1, 0) } else { (i, n) };
        self.near.counts(self.way_to(to));
        let world = self.world_at(to)?;
        self.stands(world, to);
        Ok(())
    }

    /// The world is this one now, which is as it was there. The policy is the session's, wherever that goes.
    fn stands(&mut self, mut world: World, at: Place) {
        world.runtime.policy = std::mem::take(&mut self.now.runtime.policy);
        (self.now, self.at) = (world, at);
    }

    /// Back to the last time before now that a thread stood at one of these points: which, and whose. None: it never did since the
    /// history began, and nothing has changed.
    pub fn back_to(&mut self, points: &Points) -> Result<Option<(Who, usize)>, Stop> {
        self.back_where(points, |_, _| true)
    }

    fn back_where(
        &mut self,
        points: &Points,
        is_it: impl Fn(&World, Who) -> bool + Send + Sync,
    ) -> Result<Option<(Who, usize)>, Stop> {
        self.has_changed();
        if self.now.is_live() {
            return Err(Stop(LIVE.into()));
        }
        self.keeps_near(self.at)?;
        // Where a run ended, a thread stands at a point as well, unless that is where the world is now.
        let here = self.steps();
        // How far one kept world leads, those behind it first.
        let mut end = self.at;
        while end > (0, 0) {
            let before = if end.1 > 0 { end.0 } else { end.0 - 1 };
            let (from, world) = self.kept.range(..=before).next_back().ok_or_else(nothing_kept)?;
            let near = self.near.before_for(end, points).filter(|(at, _)| *at > (*from, 0));
            let (begin, world) = near.map_or(((*from, 0), world), |(at, spot)| (at, &spot.world));
            let mut world = world.clone();
            let mut last = None;
            // Who stands at one already came there in an earlier part, or stood there when the history began.
            let mut told = match near {
                Some((_, spot)) => spot.told(points)?,
                None if *from > 0 => standing(&world, points)?,
                None => Stood::new(),
            };
            let mut way = near.and_then(|(_, spot)| spot.way.clone());
            let mut steps: u64 = self.done[..begin.0].iter().map(|d| d.steps).sum();
            for i in begin.0..=before {
                let did = &self.done[i];
                let most = if (i, did.steps) > end { end.1 } else { did.steps };
                // Of something unknown there is nothing to see.
                if matches!(did.does, Does::Unknown) {
                    break;
                }
                let mut tells = |world: &World, who, point, n| {
                    if steps + n < here && is_it(world, who) {
                        last = Some(((i, n), who, point));
                    }
                };
                told = match way.take() {
                    Some(way) => did.comes_past_from(&mut world, way, most, points, told, &mut tells)?,
                    None => did.comes_past(&mut world, most, points, told, &mut tells)?,
                };
                steps += did.steps;
            }
            self.near.counts(self.steps_at(end) - self.steps_at(begin));
            if let Some((place, who, point)) = last {
                self.goes_to(place)?;
                return Ok(Some((who, point)));
            }
            end = begin;
        }
        Ok(None)
    }

    /// On through what was gone back over, to the next time that a thread stands at one of these points. None: it doesn't, and all
    /// of it has been done again.
    pub fn on_to(&mut self, points: &Points) -> Result<Option<(Who, usize)>, Stop> {
        if self.now.is_live() {
            return Err(Stop(LIVE.into()));
        }
        self.has_changed();
        let here = self.at;
        self.keeps_near(here)?;
        let mut world = self.world_at((here.0, 0))?;
        // Who stands at one now isn't there anew when it goes on, however much later that is.
        let mut told = standing(&world, points)?;
        let near = self.near.before_for((here.0, here.1 + 1), points).filter(|(at, _)| at.0 == here.0);
        let mut way = near.and_then(|(_, spot)| spot.way.clone());
        if let Some((_, spot)) = near.filter(|_| way.is_some()) {
            told.retain(|who, at| at.iter().all(|at| spot.is_still_at(*who, *at)));
            told = all_told(&told, &spot.told(points)?);
            world = spot.world.clone();
        }
        for i in here.0..self.done.len() {
            let did = &self.done[i];
            let mut first = None;
            if let (Does::Unknown, Some(after)) = (&did.does, self.kept.get(&(i + 1))) {
                world = after.clone();
                continue;
            }
            let mut tells = |_: &World, who, point, n| {
                if first.is_none() && (i, n) > here {
                    first = Some(((i, n), who, point));
                }
            };
            told = match way.take() {
                Some(way) => did.comes_past_from(&mut world, way, did.steps, points, told, &mut tells)?,
                None => did.comes_past(&mut world, did.steps, points, told, &mut tells)?,
            };
            if let Some((place, who, point)) = first {
                self.goes_to(place)?;
                return Ok(Some((who, point)));
            }
        }
        self.stands(world, (self.done.len(), 0));
        Ok(None)
    }

    /// Tells of each time between now and the end of the history that a thread stands at one of these points: of the world as it
    /// is there, whose, which point, and after how many steps since the history began. The history stays where it is.
    pub fn for_each_hit(&mut self, points: &Points, tells: Tells) -> Result<(), Stop> {
        self.has_changed();
        if self.now.is_live() {
            return Err(Stop(LIVE.into()));
        }
        let here = self.at;
        let mut world = self.world_at((here.0, 0))?;
        let mut steps: u64 = self.done[..here.0].iter().map(|d| d.steps).sum();
        let mut told = Stood::new();
        for (i, did) in self.done.iter().enumerate().skip(here.0) {
            if let (Does::Unknown, Some(after)) = (&did.does, self.kept.get(&(i + 1))) {
                world = after.clone();
            } else {
                told = did.comes_past(&mut world, did.steps, points, told, &mut |world, who, point, n| {
                    if (i, n) >= here {
                        tells(world, who, point, steps + n);
                    }
                })?;
            }
            steps += did.steps;
        }
        Ok(())
    }

    /// When each thread ran and what it waited for, from where the history began to its end, in the order in which they
    /// came to be. A state that another thread's steps change has its end at most a 5,000th of the history too late, or 20 steps. The history stays where it is.
    pub fn timeline(&mut self) -> Result<Vec<Lane>, Stop> {
        self.has_changed();
        if self.now.is_live() {
            return Err(Stop(LIVE.into()));
        }
        let (mut world, mut lanes, mut steps) = (self.world_at((0, 0))?, Lanes::default(), 0);
        // Fine enough for a picture, and few enough for a run of any length.
        let each = (self.done.iter().map(|d| d.steps).sum::<u64>() / 5_000).max(20);
        for (i, did) in (1..).zip(&self.done) {
            match (&did.does, self.kept.get(&i)) {
                (Does::Unknown, Some(after)) => world = after.clone(),
                _ => did.by_turns(&mut world, each, |world, who, n| lanes.turn(world, who, steps + n))?,
            }
            steps += did.steps;
        }
        Ok(lanes.all())
    }

    /// Where the steps of the whole history went, of so many steps one looked at: see [`Profile`]. The history stays where it is.
    pub fn profile(&mut self, every: u64) -> Result<Profile, Stop> {
        self.has_changed();
        if self.now.is_live() {
            return Err(Stop(LIVE.into()));
        }
        let (mut world, mut profile) = (self.world_at((0, 0))?, Profile::new(every));
        for (i, did) in (1..).zip(&self.done) {
            match (&did.does, self.kept.get(&i)) {
                (Does::Unknown, Some(after)) => world = after.clone(),
                _ => did.profiled(&mut world, &mut profile)?,
            }
        }
        Ok(profile)
    }

    /// Back to before the last thing that was done: a run, a change, or some steps on end. False: there is none.
    pub fn undo(&mut self) -> Result<bool, Stop> {
        let to = match self.at {
            (0, 0) => return Ok(false),
            (i, 0) => i - 1,
            (i, _) => i,
        };
        self.goes_to((to, 0)).map(|_| true)
    }

    /// On to after the next thing that was gone back over. False: there is none.
    pub fn redo(&mut self) -> Result<bool, Stop> {
        let there_is = self.at.0 < self.done.len();
        if there_is {
            self.goes_to((self.at.0 + 1, 0))?;
        }
        Ok(there_is)
    }

    /// Back by so many steps, or to the beginning.
    pub fn back_by(&mut self, steps: u64) -> Result<(), Stop> {
        self.goes_by_steps(self.steps().saturating_sub(steps))
    }

    /// To where so many steps were done.
    fn goes_by_steps(&mut self, mut to: u64) -> Result<(), Stop> {
        let mut i = 0;
        while self.done.get(i).is_some_and(|d| d.steps <= to) {
            to -= self.done[i].steps;
            i += 1;
        }
        self.goes_to((i, if i < self.done.len() { to } else { 0 }))
    }

    /// Back to where a thread began the line before, in the call that it is in or in one of its callers: over the calls in between.
    /// If it is within a line, that is the line's own beginning. False: there is none since the history began.
    pub fn line_back(&mut self, who: Who) -> Result<bool, Stop> {
        let (deep, points) = self.lines_of(who);
        Ok(self.back_where(&points, |world, who| depth(world, who) <= deep)?.is_some())
    }

    /// Back to where a thread last began a line, whatever call that was in: from the line after a call, into the last line of
    /// the method that was called. Not in classes of these names, with a `*` at an end. False: there is none.
    pub fn line_back_into(&mut self, who: Who, without: Vec<String>) -> Result<bool, Stop> {
        Ok(self.back_to(&[(vec![who], Point::AnyLine(without))])?.is_some())
    }

    /// Back to before the last thing that a thread did with memory, a lock or the system. False: there is none.
    pub fn step_back(&mut self, who: Who) -> Result<bool, Stop> {
        Ok(self.back_to(&[(vec![who], Point::Text(String::new()))])?.is_some())
    }

    /// Back to where the call that a thread is in was made: it stands before that, in the method that made it. False: the call is
    /// older than the history, or it is the thread's first.
    pub fn call_back(&mut self, who: Who) -> Result<bool, Stop> {
        let Some((_, methods)) = calls(&self.now, who) else { return Ok(false) };
        let caller = methods.len().checked_sub(2).map(|n| methods[n]);
        let at = self.now.calls(who).get(1).and_then(|c| c.bytecode);
        let Some((caller, at)) = caller.zip(at) else { return Ok(false) };
        let points = [(vec![who], Point::Code((who.0, who.1), caller, at))];
        Ok(self.back_where(&points, |world, who| depth(world, who) + 1 == methods.len())?.is_some())
    }

    /// On through what was gone back over, with all that other threads did there, to this thread's next line, as
    /// [`World::next_line`] has it. False: it doesn't come to one, and the world is at the end of its history.
    pub fn line_on(&mut self, who: Who, goes: StepScope, without: Vec<String>) -> Result<bool, Stop> {
        match self.now.next_line(who, goes, without) {
            Some(next) => Ok(self.on_to(&[(vec![who], next)])?.is_some()),
            None => self.step_on(who),
        }
    }

    /// The same, to where this thread stands before its next step.
    pub fn step_on(&mut self, who: Who) -> Result<bool, Stop> {
        Ok(self.on_to(&[(vec![who], Point::Text(String::new()))])?.is_some())
    }

    /// On by so many steps, or to the end of what was gone back over.
    pub fn on_by(&mut self, steps: u64) -> Result<(), Stop> {
        self.goes_by_steps(self.steps().saturating_add(steps))
    }

    /// How many calls a thread is in, and where the lines of their methods begin.
    fn lines_of(&self, who: Who) -> (usize, Vec<(Vec<Who>, Point)>) {
        let Some((jvm, methods)) = calls(&self.now, who) else { return (0, vec![]) };
        let deep = methods.len();
        let begin = |m: &u32| jvm.lines(*m).into_iter().map(|(at, _)| (*m, at)).collect::<Vec<_>>();
        let all: BTreeSet<(u32, u16)> = methods.iter().flat_map(begin).collect();
        (deep, all.into_iter().map(|(m, at)| (vec![who], Point::Code((who.0, who.1), m, at))).collect())
    }
}

/// The world after so many things can't be made again.
fn is_needed(done: &[Did], i: usize) -> bool {
    i == 0 || matches!(done[i - 1].does, Does::Unknown)
}

/// The threads that stand at one of these points now.
fn standing(world: &World, points: &Points) -> Result<Stood, Stop> {
    let mut all = Stood::new();
    for who in world.threads() {
        for (of, p) in points {
            if (of.is_empty() || of.contains(&who)) && world.is_at(who, std::slice::from_ref(p))?.is_some() {
                all.insert(who, vec![world.position(who)]);
                break;
            }
        }
    }
    Ok(all)
}

fn nothing_kept() -> Stop {
    Stop("no history recorded: turn on the world's `history` before the run".into())
}

fn calls(world: &World, (m, p, t): Who) -> Option<(&Jvm, Vec<u32>)> {
    let process = world.machines.get(m as usize)?.processes.get(p as usize)?;
    let Body::Jvm(thread) = &process.threads.get(t)?.body else { return None };
    Some((process.jvm()?, thread.frames.iter().map(|f| f.method).collect()))
}

fn depth(world: &World, who: Who) -> usize {
    calls(world, who).map_or(0, |c| c.1.len())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn worlds_that_can_be_made_again_get_fewer_and_the_others_stay() {
        let mut h = History::new(World::default());
        for _ in 0..3 * KEPT {
            h.did(Does::Unknown, 1);
            h.kept.insert(h.done.len(), World::default());
        }
        assert_eq!((h.kept.len(), h.every), (3 * KEPT + 1, EVERY));
        for _ in 0..3 * KEPT {
            h.did(Does::Run(Box::default()), 2 * EVERY);
        }
        assert!(h.every > EVERY && h.every <= 8 * EVERY);
        assert!(h.kept.len() <= 4 * KEPT + 1 && (0..=3 * KEPT).all(|i| h.kept.contains_key(&i)));
    }

    #[test]
    fn who_asks_for_the_end_changes_nothing_that_is_written_down() {
        let mut h = History::new(World::default());
        h.set_recording(true);
        h.set_stop_check(Some(Box::new(|| false)));
        h.set_stop_check(None);
        assert!(h.is_kept() && !h.changes && h.done.is_empty());
    }
}
