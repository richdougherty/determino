//! Back in time. Nothing runs backwards: what was done is written down, and the same is done again, up to an earlier place.
//!
//! What can be done again is data: a list of steps, or a [`Run`], which chooses the steps itself and has no other state than
//! what is written in it. After anything else, the world is kept as it was then. So it is, too, now and then on a long way, so that
//! to go back never takes much longer than some seconds of running.
//!
//! What a run comes past is found by doing it again and being told where ([`World::run_past`]).

use crate::drive::Who;
use crate::guest::Stop;
use crate::jvm::Jvm;
use crate::os::Body;
use crate::profile::Profile;
use crate::script::{Ended, Point, Run, Tells};
use crate::session::Line;
use crate::world::{Step, World};
use std::collections::{BTreeMap, BTreeSet};
use std::ops::{Deref, DerefMut};

/// After so many steps the world is kept.
const EVERY: u64 = 1_000_000;

#[derive(Clone, Debug)]
enum Does {
    Steps(Vec<Step>),
    Run(Run),
    /// Something else: the world after it is kept. It counts as one step.
    Unknown,
}

#[derive(Clone, Debug)]
struct Did {
    does: Does,
    steps: u64,
}

impl Did {
    /// Its first so many steps, on the world before it.
    fn again(&self, world: &mut World, n: u64) -> Result<(), Stop> {
        match &self.does {
            Does::Steps(all) => all[..n as usize].iter().try_for_each(|s| world.must(*s)),
            Does::Run(run) => world.run(&Run { most: n, ..run.clone() }).map(|_| ()),
            Does::Unknown if n == 0 => Ok(()),
            Does::Unknown => Err(Stop("what was done to the world here isn't known".into())),
        }
    }

    /// The same, and tells of each time that a thread stands at one of the points and then goes on.
    fn comes_past(&self, world: &mut World, n: u64, points: &Points, tells: Tells) -> Result<(), Stop> {
        match &self.does {
            Does::Run(run) => {
                world.run_past(&Run { points: points.to_vec(), most: n, ..run.clone() }, tells)?;
            }
            Does::Steps(all) => {
                for (n, s) in (0..n).zip(all) {
                    if let Some(who) = s.thread() {
                        let mine = points.iter().map(|(of, p)| (of.is_empty() || of.contains(&who), p));
                        for (i, (_, p)) in mine.enumerate().filter(|(_, (is, _))| *is) {
                            if world.is_at(who, std::slice::from_ref(p))?.is_some() {
                                tells(world, who, i, n);
                                break;
                            }
                        }
                    }
                    world.must(*s)?;
                }
            }
            Does::Unknown => self.again(world, n)?,
        }
        Ok(())
    }
}

/// Points, each with the threads that it is for: none are all.
type Points = [(Vec<Who>, Point)];
/// So many things were done, and so many steps of the next.
type Place = (usize, u64);
/// What was done, where in it the world is, and the worlds that can't be made again, each after so many things.
type Parts<'h> = (Vec<Vec<Line>>, Place, Vec<(usize, &'h World)>);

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
}

impl From<World> for History {
    /// Without a history: only the world.
    fn from(now: World) -> History {
        let (done, at, kept) = (vec![], (0, 0), BTreeMap::new());
        History { now, keeps: false, done, at, kept, changes: false }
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
    /// It begins here.
    pub fn new(world: World) -> History {
        let mut h = History::from(world);
        h.keeps(true);
        h
    }

    pub fn is_kept(&self) -> bool {
        self.keeps
    }

    /// From now on, or no longer.
    pub fn keeps(&mut self, on: bool) {
        *self = History::from(std::mem::take(&mut self.now));
        self.keeps = on;
        if on {
            self.kept.insert(0, self.now.clone());
        }
    }

    pub fn world(&self) -> &World {
        &self.now
    }

    pub(crate) fn parts(&self) -> Parts<'_> {
        let lines = |d: &Did| match &d.does {
            Does::Steps(all) => all.iter().map(|s| Line::Step(*s)).collect(),
            Does::Run(run) => vec![Line::Run(Run { most: d.steps, ..run.clone() })],
            Does::Unknown => vec![Line::Changed],
        };
        let is_needed = |i: usize| i == 0 || matches!(self.done[i - 1].does, Does::Unknown);
        let mut worlds: Vec<_> = self.kept.iter().filter(|(i, _)| is_needed(**i)).map(|(i, w)| (*i, w)).collect();
        if self.changes {
            worlds.push((self.done.len(), &self.now));
        }
        (self.done.iter().map(lines).collect(), self.at, worlds)
    }

    /// The history that has these parts.
    pub(crate) fn again(done: Vec<Vec<Line>>, at: Place, worlds: Vec<(usize, World)>) -> Result<History, Stop> {
        let wrong = || Stop("its parts don't fit together".into());
        let mut given: BTreeMap<usize, World> = worlds.into_iter().collect();
        let mut h = History::new(given.remove(&0).ok_or_else(wrong)?);
        for d in done {
            let n = h.done.len() + 1;
            let does = match &d[..] {
                [Line::Changed] => {
                    h.now = given.remove(&n).ok_or_else(wrong)?;
                    h.kept.insert(n, h.now.clone());
                    Does::Unknown
                }
                [Line::Run(run)] => {
                    if h.now.run(&Run { points: vec![], ..run.clone() })?.1 != run.most {
                        return Err(wrong());
                    }
                    Does::Run(run.clone())
                }
                all => {
                    let step = |l: &Line| if let Line::Step(s) = l { Ok(*s) } else { Err(wrong()) };
                    let all = all.iter().map(step).collect::<Result<Vec<Step>, Stop>>()?;
                    all.iter().try_for_each(|s| h.now.must(*s))?;
                    Does::Steps(all)
                }
            };
            let steps = match &does {
                Does::Steps(all) => all.len() as u64,
                Does::Run(run) => run.most,
                Does::Unknown => 1,
            };
            h.done.push(Did { does, steps });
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
        self.has_changed();
        if !self.keeps {
            return self.now.run_with(run, profile);
        }
        let ended = self.now.run_with(run, profile);
        match &ended {
            // Whatever stopped it, no point does the next time.
            Ok((_, n)) if *n > 0 => self.did(Does::Run(Run { points: vec![], ..run.clone() }), *n),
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
        let could = self.now.step(step)?;
        if could && self.keeps {
            self.did(Does::Steps(vec![step]), 1);
        }
        Ok(could)
    }

    fn has_changed(&mut self) {
        if std::mem::take(&mut self.changes) {
            self.kept.insert(self.done.len(), self.now.clone());
        }
    }

    /// Writes down what was just done. What was ahead goes.
    fn did(&mut self, does: Does, steps: u64) {
        let (i, n) = self.at;
        self.kept.retain(|k, _| *k <= i);
        self.done.truncate(if n > 0 { i + 1 } else { i });
        if n > 0 {
            self.done[i].steps = n;
            if let Does::Steps(all) = &mut self.done[i].does {
                all.truncate(n as usize);
            }
        }
        let is_kept_here = self.kept.contains_key(&self.done.len());
        match (does, self.done.last_mut()) {
            (Does::Steps(new), Some(Did { does: Does::Steps(all), steps: before })) if !is_kept_here => {
                all.extend(new);
                *before += steps;
            }
            (does, _) => self.done.push(Did { does, steps }),
        }
        self.at = (self.done.len(), 0);
        self.keeps_now_and_then();
    }

    fn keeps_now_and_then(&mut self) {
        let last = self.kept.keys().last().copied().unwrap_or(0);
        if self.done[last..].iter().map(|d| d.steps).sum::<u64>() > EVERY {
            self.kept.insert(self.done.len(), self.now.clone());
        }
    }

    /// The world as it was there.
    fn world_at(&self, (i, n): Place) -> Result<World, Stop> {
        let (from, world) = self.kept.range(..=i).next_back().ok_or_else(nothing_kept)?;
        let mut world = world.clone();
        self.done[*from..i].iter().try_for_each(|d| d.again(&mut world, d.steps))?;
        if n > 0 {
            self.done[i].again(&mut world, n)?;
        }
        Ok(world)
    }

    fn goes_to(&mut self, (i, n): Place) -> Result<(), Stop> {
        self.has_changed();
        let to = if self.done.get(i).is_some_and(|d| n >= d.steps) { (i + 1, 0) } else { (i, n) };
        self.now = self.world_at(to)?;
        self.at = to;
        Ok(())
    }

    /// Back to the last time before now that a thread stood at one of these points: which, and whose. None: it never did since the
    /// history began, and nothing has changed.
    pub fn back_to(&mut self, points: &Points) -> Result<Option<(Who, usize)>, Stop> {
        self.back_where(points, |_, _| true)
    }

    fn back_where(
        &mut self,
        points: &Points,
        is_it: impl Fn(&World, Who) -> bool,
    ) -> Result<Option<(Who, usize)>, Stop> {
        self.has_changed();
        // How far one kept world leads, those behind it first.
        let mut end = self.at;
        while end > (0, 0) {
            let before = if end.1 > 0 { end.0 } else { end.0 - 1 };
            let (from, world) = self.kept.range(..=before).next_back().ok_or_else(nothing_kept)?;
            let mut world = world.clone();
            let mut last = None;
            for i in *from..=before {
                let did = &self.done[i];
                let most = if (i, did.steps) > end { end.1 } else { did.steps };
                // Of something unknown there is nothing to see.
                if matches!(did.does, Does::Unknown) {
                    break;
                }
                did.comes_past(&mut world, most, points, &mut |world, who, point, n| {
                    if n < most && is_it(world, who) {
                        last = Some(((i, n), who, point));
                    }
                })?;
            }
            if let Some((place, who, point)) = last {
                self.goes_to(place)?;
                return Ok(Some((who, point)));
            }
            end = (*from, 0);
        }
        Ok(None)
    }

    /// On through what was gone back over, to the next time that a thread stands at one of these points. None: it doesn't, and all
    /// of it has been done again.
    pub fn on_to(&mut self, points: &Points) -> Result<Option<(Who, usize)>, Stop> {
        self.has_changed();
        let here = self.at;
        let mut world = self.world_at((here.0, 0))?;
        for i in here.0..self.done.len() {
            let did = &self.done[i];
            let mut first = None;
            if let (Does::Unknown, Some(after)) = (&did.does, self.kept.get(&(i + 1))) {
                world = after.clone();
                continue;
            }
            did.comes_past(&mut world, did.steps, points, &mut |_, who, point, n| {
                if first.is_none() && (i, n) > here {
                    first = Some(((i, n), who, point));
                }
            })?;
            if let Some((place, who, point)) = first {
                self.goes_to(place)?;
                return Ok(Some((who, point)));
            }
        }
        (self.now, self.at) = (world, (self.done.len(), 0));
        Ok(None)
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
        let mut to = self.steps().saturating_sub(steps);
        let mut i = 0;
        while self.done.get(i).is_some_and(|d| d.steps <= to) {
            to -= self.done[i].steps;
            i += 1;
        }
        self.goes_to((i, to))
    }

    /// Back to where a thread began the line before, in the call that it is in or in one of its callers: over the calls in between.
    /// If it is within a line, that is the line's own beginning. False: there is none since the history began.
    pub fn line_back(&mut self, who: Who) -> Result<bool, Stop> {
        let (deep, points) = self.lines_of(who);
        Ok(self.back_where(&points, |world, who| depth(world, who) <= deep)?.is_some())
    }

    /// Back to before the last thing that a thread did with memory, a lock or the system. False: there is none.
    pub fn step_back(&mut self, who: Who) -> Result<bool, Stop> {
        Ok(self.back_to(&[(vec![who], Point::Text(String::new()))])?.is_some())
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

fn nothing_kept() -> Stop {
    Stop("the world has no history: it wasn't kept".into())
}

fn calls(world: &World, (m, p, t): Who) -> Option<(&Jvm, Vec<u32>)> {
    let process = world.machines.get(m as usize)?.processes.get(p as usize)?;
    let Body::Jvm(thread) = &process.threads.get(t as usize)?.body else { return None };
    Some((process.jvm()?, thread.frames.iter().map(|f| f.method).collect()))
}

fn depth(world: &World, who: Who) -> usize {
    calls(world, who).map_or(0, |c| c.1.len())
}
