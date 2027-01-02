//! Worlds near to where somebody went back to, so that the next step back or on is quick.
//!
//! To look for a place in what was done takes some ten times as long as to do it again without looking. So a history first goes the
//! whole way from the last world that it has without looking, and keeps one where half of the way is left, one where half of that
//! is left, and so on. Then it looks for the place from the last of them, and only if it isn't there from the one before. After
//! a few steps back the last one is only a few rounds of the threads away, and there are never many worlds: some for each doubling
//! of the distance, which share what is the same in them.
//!
//! They only save time: what is found with them is what is found without.

use super::{Did, Does, History, Place, Points, Stood};
use crate::drive::run::{Looked, Position, Run, Runner, Tells, Way};
use crate::drive::Who;
use crate::guest::Stop;
use crate::os::Body;
use crate::world::World;
use std::collections::{BTreeMap, HashMap};

/// Within so many steps of a place there is no need for another one. A round of the threads is as long as usual.
const CLOSE: u64 = 10_000;
/// So many are kept for each doubling of the distance.
const EACH: usize = 2;

/// One of them.
#[derive(Clone)]
pub(super) struct Spot {
    pub world: World,
    /// What the run is up to, if it is within one.
    pub way: Option<Way>,
    looked: HashMap<Who, Looked>,
}

#[derive(Clone)]
pub(super) struct Near {
    spots: BTreeMap<Place, Spot>,
    close: u64,
    /// How many steps were done again since, to look for places and to go to them.
    #[cfg(test)]
    again: u64,
}

impl Default for Near {
    fn default() -> Near {
        Near {
            spots: BTreeMap::new(),
            close: CLOSE,
            #[cfg(test)]
            again: 0,
        }
    }
}

impl Near {
    pub fn clear(&mut self) {
        self.spots.clear();
    }

    /// So many steps are done again: a test looks at how many.
    pub fn counts(&mut self, _steps: u64) {
        #[cfg(test)]
        {
            self.again += _steps;
        }
    }

    /// What comes after this place is no longer so. The place itself has another name once steps are added to those before it.
    pub fn ends(&mut self, at: Place) {
        self.spots.retain(|k, _| *k < at);
    }

    /// The last one before this place.
    pub fn before(&self, at: Place) -> Option<(Place, &Spot)> {
        self.spots.range(..at).next_back().map(|(at, spot)| (*at, spot))
    }

    /// The last one before it from which these points can be looked for.
    pub fn before_for(&self, at: Place, points: &Points) -> Option<(Place, &Spot)> {
        let by_position = points.iter().all(|(_, p)| p.is_by_position());
        let all = self.spots.range(..at).rev().map(|(at, spot)| (*at, spot));
        all.into_iter().find(|(_, spot)| by_position || !spot.is_within())
    }
}

impl Spot {
    /// One for this world, unless it can't be said of a thread whether it has been at its instruction: it is between two steps of
    /// one, or within what one needs first, such as the initialization of a class, after which it begins again.
    fn new(world: &World, way: Option<Way>, looked: &HashMap<Who, Looked>) -> Option<Spot> {
        let is_unsure = |who: &Who| match world.process(*who).threads.get(who.2).map(|t| &t.body) {
            Some(Body::Jvm(t)) if !world.is_gone(*who) => {
                let at = world.position(*who);
                t.comes_again() || t.has_begun() && at.1.is_none() || looked.get(who).is_some_and(|l| l.is_unsure(at))
            }
            _ => false,
        };
        let is_it = !world.threads().iter().any(is_unsure);
        is_it.then(|| Spot { world: world.clone(), way, looked: looked.clone() })
    }

    /// Whether a thread is in the middle of an instruction that takes several steps. Whether an earlier one of them was at a point
    /// that asks what a step does isn't known here.
    fn is_within(&self) -> bool {
        self.looked.iter().any(|(who, l)| !self.world.is_gone(*who) && l.is_within(self.world.position(*who)))
    }

    /// The threads that were told of already, if these are the points, and where: those that were looked at where they stand.
    pub fn told(&self, points: &Points) -> Result<Stood, Stop> {
        let (world, mut all) = (&self.world, Stood::new());
        for who in world.threads().into_iter().filter(|who| !world.is_gone(*who)) {
            let at = world.position(who);
            if !self.looked.get(&who).is_some_and(|l| l.is_at(at)) {
                continue;
            }
            for (_, p) in points.iter().filter(|(of, _)| of.is_empty() || of.contains(&who)) {
                if world.is_at(who, std::slice::from_ref(p))?.is_some() {
                    all.insert(who, vec![at]);
                    break;
                }
            }
        }
        Ok(all)
    }

    /// Whether the thread hasn't moved since it stood there.
    pub fn is_still_at(&self, who: Who, at: Position) -> bool {
        self.world.position(who) == at && self.looked.get(&who).is_none_or(|l| l.is_at(at))
    }
}

impl Did {
    /// [`Did::comes_past`], from within the run on. `past`: where those stand that have been told of.
    pub(super) fn comes_past_from(
        &self,
        world: &mut World,
        way: Way,
        n: u64,
        points: &Points,
        past: Stood,
        tells: Tells,
    ) -> Result<Stood, Stop> {
        let Does::Run(run) = &self.does else { return Err(Stop("not a run".into())) };
        let run = Run { points: points.to_vec(), most: n, ..(**run).clone() };
        let mut runner = Runner::goes_on_from(world, &run, way, past, Some(tells));
        runner.goes(world)?;
        Ok(runner.into_told())
    }
}

impl History {
    pub(super) fn steps_at(&self, (i, n): Place) -> u64 {
        self.done[..i].iter().map(|d| d.steps).sum::<u64>() + n
    }

    /// How far it is there from the last world that there is.
    pub(super) fn way_to(&self, to: Place) -> u64 {
        let kept = self.kept.range(..=to.0).next_back().map_or((0, 0), |(from, _)| (*from, 0));
        let near = self.near.before((to.0, to.1 + 1)).map_or((0, 0), |n| n.0);
        self.steps_at(to) - self.steps_at(kept.max(near))
    }

    /// The world there, from a near one. None: none is nearer than those that are kept anyway.
    pub(super) fn world_from_near(&self, (i, n): Place) -> Option<Result<World, Stop>> {
        let (at, spot) = self.near.before((i, n + 1))?;
        if self.kept.range(..=i).next_back().is_some_and(|(from, _)| (*from, 0) >= at) {
            return None;
        }
        let mut world = spot.world.clone();
        let does = |world: &mut World| {
            let mut way = spot.way.clone().filter(|_| at.1 > 0);
            for (k, did) in self.done.iter().enumerate().take(i + 1).skip(at.0) {
                let most = if k == i { n } else { did.steps };
                match way.take() {
                    Some(way) if most > at.1 => {
                        let Does::Run(run) = &did.does else { return Err(Stop("not a run".into())) };
                        let run = Run { most, points: vec![], ..(**run).clone() };
                        let mut runner = Runner::goes_on_from(world, &run, way, Stood::new(), None);
                        runner.goes(world)?;
                        if runner.n != most {
                            return Err(Stop(format!("the run took {} steps to where it had taken {most}", runner.n)));
                        }
                    }
                    Some(_) => {}
                    None if most > 0 => did.again(world, most)?,
                    None => {}
                }
            }
            Ok(())
        };
        Some(does(&mut world).map(|()| world))
    }

    /// Goes the way to this place without looking for anything, if it is long, and keeps worlds on it, ever closer together.
    pub(super) fn keeps_near(&mut self, to: Place) -> Result<(), Stop> {
        // What a recording of the host says is counted by the run that hears it.
        if self.done.iter().any(|d| d.told > 0) {
            return Ok(());
        }
        let Some((from, kept)) = self.kept.range(..=to.0).next_back() else { return Ok(()) };
        let near = self.near.before((to.0, to.1 + 1)).filter(|(at, _)| *at > (*from, 0));
        let (begin, end) = (near.map_or((*from, 0), |n| n.0), self.steps_at(to));
        let (mut steps, close) = (self.steps_at(begin), self.near.close);
        if end - steps < 2 * close {
            return Ok(());
        }
        let (mut world, mut way, mut looked) = match near {
            Some((_, spot)) => (spot.world.clone(), spot.way.clone(), spot.looked.clone()),
            // Who stands somewhere in a world that is kept came there in an earlier part: as [`History::back_to`] has it.
            None if *from > 0 => {
                let all = kept.threads().into_iter().map(|who| (who, Looked::at(kept.position(who))));
                (kept.clone(), None, all.collect())
            }
            None => (kept.clone(), None, HashMap::new()),
        };
        let (mut found, mut goal) = (vec![], steps + (end - steps) / 2);
        for i in begin.0..=to.0 {
            let Some(did) = self.done.get(i).filter(|_| end - steps >= close) else { break };
            match &did.does {
                Does::Unknown => break,
                Does::Steps(all) => {
                    for (n, step) in (0..).zip(all) {
                        let stood =
                            step.thread().filter(|who| !world.is_gone(*who)).map(|who| (who, world.position(who)));
                        did.again_from(&mut world, n, n + 1)?;
                        match stood {
                            // It did one step of an instruction that takes several. Whether it was told of there depends on
                            // the points and on what it did before: no world is kept until it has gone on.
                            Some((who, at)) if !world.is_gone(who) && world.position(who) == at => {
                                looked.insert(who, Looked::unsure_at(at));
                            }
                            _ => step.thread().into_iter().for_each(|who| _ = looked.remove(&who)),
                        }
                    }
                    steps += did.steps;
                }
                Does::Run(run) => {
                    let run = Run { most: did.steps, points: vec![], ..(**run).clone() };
                    let mut runner = match way.take() {
                        Some(way) => Runner::goes_on_from(&world, &run, way, Stood::new(), None),
                        None => Runner::new(&world, &run, None, None),
                    };
                    runner.looked = Some(std::mem::take(&mut looked));
                    let start = steps - runner.n;
                    while end - steps >= close {
                        let ended = runner.goes_until(&mut world, (goal - start).max(runner.n + 1))?;
                        steps = start + runner.n;
                        if ended.is_some() || steps >= end {
                            break;
                        }
                        let all = runner.looked.as_ref().expect("it was given");
                        let spot = Spot::new(&world, Some(runner.way()), all).filter(|_| runner.n < did.steps);
                        // If not here, then after the next round.
                        if let Some(spot) = spot {
                            found.push(((i, runner.n), spot));
                            goal = steps + ((end - steps) / 2).max(1);
                        }
                    }
                    looked = runner.looked.take().unwrap_or_default();
                }
            }
            if steps >= goal && steps < end && (i + 1, 0) <= to {
                found.extend(Spot::new(&world, None, &looked).map(|spot| ((i + 1, 0), spot)));
                goal = steps + ((end - steps) / 2).max(1);
            }
        }
        self.near.counts(steps - self.steps_at(begin));
        self.near.spots.extend(found);
        self.few_are_near(end);
        Ok(())
    }

    /// Of all that are about as far away, on the same side, only the nearest stay.
    fn few_are_near(&mut self, here: u64) {
        let mut all: Vec<_> = self.near.spots.keys().map(|at| (self.steps_at(*at), *at)).collect();
        all.sort_by_key(|(steps, _)| steps.abs_diff(here));
        let mut counts = HashMap::new();
        for (steps, at) in all {
            let count = counts.entry((steps > here, steps.abs_diff(here).max(1).ilog2())).or_insert(0);
            *count += 1;
            if *count > EACH {
                self.near.spots.remove(&at);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::{java_machine, started, Point, Policy, StepScope};
    use crate::memory::Memory;
    use crate::world::Step;
    use std::path::Path;

    fn guest(name: &str, memory: &str, close: u64) -> History {
        let classes = Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut w = World::default();
        w.add(started(java_machine("m0", Memory::named(memory).unwrap(), &classes, name).unwrap()).unwrap());
        let mut h = History::new(w);
        h.near.close = close;
        h
    }

    /// What somebody who debugs asks for, by a number.
    fn asks(h: &mut History, n: u64) -> String {
        let all = h.threads();
        let who = all[(n / 64) as usize % all.len()];
        let place = |name: &str, how: &str| vec![(vec![], Point::Place(name.into(), how.into()))];
        let did = match n % 20 {
            0..=3 => h.line_back(who).map(|b| b.to_string()),
            4 => h.line_back_into(who, vec!["java.*".into()]).map(|b| b.to_string()),
            5 | 6 => h.step_back(who).map(|b| b.to_string()),
            7 => h.call_back(who).map(|b| b.to_string()),
            8 => h.line_on(who, StepScope::Over, vec![]).map(|b| b.to_string()),
            9 => h.step_on(who).map(|b| b.to_string()),
            10 => h.back_by(n / 1024 % 700).map(|()| String::new()),
            11 => h.on_by(n / 1024 % 900).map(|()| String::new()),
            12 => h.back_to(&place("*", "store")).map(|f| format!("{f:?}")),
            13 => h.back_to(&[(vec![], Point::AnyLine(vec!["java.*".into()]))]).map(|f| format!("{f:?}")),
            14 => h.on_to(&[(vec![], Point::AnyLine(vec!["java.*".into()]))]).map(|f| format!("{f:?}")),
            // Something new, after which what was ahead is gone.
            16 => {
                let policy = Policy::with_quantum(n / 4096 % 30 + 1);
                h.run(&Run { most: n / 1024 % 1500, policy, ..Run::default() }).map(|e| format!("{e:?}"))
            }
            17 | 18 => h.step(Step::Thread(who.0, who.1, who.2)).map(|b| b.to_string()),
            19 => h
                .edits(|w| w.step(Step::Tick(0, n / 1024 % 99 + 1)).map_err(|e| e.0))
                .map(|b| b.to_string())
                .map_err(Stop),
            _ => h.back_to(&[(vec![who], Point::Text("".into()))]).map(|f| format!("{f:?}")),
        };
        did.unwrap_or_else(|e| e.0)
    }

    #[test]
    fn with_worlds_near_by_all_is_found_as_without() {
        // With a number of its own in `SEED` it asks a lot more.
        let seed: Option<u64> = std::env::var("SEED").ok().map(|s| s.parse().unwrap());
        let mut number = seed.unwrap_or(7);
        let mut next = || {
            number = number.wrapping_mul(0x5851_f42d_4c95_7f2d).wrapping_add(0x1405_7b7e_f767_814f);
            number >> 20
        };
        let mut kept = 0;
        for (name, memory) in [
            ("Buffers", "x86"),
            ("Evaluates", "plain"),
            ("Buffers", "arm"),
            ("Contended", "x86"),
            ("Entering", "plain"),
        ] {
            let (rounds, policies) = match seed {
                Some(_) => (120, &["quantum=7", "chaos=5", "quantum=40", "chaos=11"][..]),
                None => (20, &["quantum=7", "chaos=5"][..]),
            };
            for policy in policies {
                let policy: Policy = policy.parse().unwrap();
                let (mut with, mut without) = (guest(name, memory, 20), guest(name, memory, u64::MAX / 4));
                for most in [900, 1, 300, 4000, if seed.is_some() { 20_000 } else { 2000 }] {
                    for h in [&mut with, &mut without] {
                        let first = h.threads()[0];
                        h.run(&Run { most, policy: policy.clone(), ..Run::default() }).unwrap();
                        _ = h.step(Step::Thread(first.0, first.1, first.2));
                    }
                }
                for i in 0..rounds {
                    let n = next();
                    let what = format!("{name} {memory} {policy}, {i}: {n} {}", n % 20);
                    let before = with.at;
                    assert_eq!(asks(&mut with, n), asks(&mut without, n), "{what}, from {before:?}");
                    assert_eq!(with.at, without.at, "{what}, from {before:?}");
                    assert!(with.now == without.now, "{what}");
                    kept = kept.max(with.near.spots.len());
                    assert!(without.near.spots.is_empty());
                }
            }
        }
        assert!((5..60).contains(&kept), "{kept}");
    }

    /// A thread that did one step of an instruction that takes several stands where it stood. Whether it was told of there
    /// isn't known to a world kept at the end of such single steps, so none is kept there: going back line by line finds
    /// the same places as without them.
    #[test]
    fn no_world_is_kept_where_a_single_step_left_a_thread_within_an_instruction() {
        let (mut kept, mut within, mut after) = (0, 0, 0);
        for (name, memory) in [("Entering", "plain"), ("Contended", "x86"), ("Buffers", "arm")] {
            for singles in 0..12 {
                let (mut with, mut without) = (guest(name, memory, 20), guest(name, memory, u64::MAX / 4));
                let (mut stands, mut stepped) = (false, with.threads()[0]);
                for h in [&mut with, &mut without] {
                    h.run(&Run { most: 60 + 7 * singles, policy: Policy::with_quantum(7), ..Run::default() }).unwrap();
                    let all = h.threads();
                    let who = all[singles as usize % all.len()];
                    stepped = who;
                    // Until a step leaves it where it was.
                    for n in 0..400 {
                        let was = h.world().position(who);
                        let line = h.world().is_at(who, &[Point::AnyLine(vec![])]).is_ok_and(|at| at.is_some());
                        if h.step(Step::Thread(who.0, who.1, who.2)).is_err() {
                            break;
                        }
                        stands = line && h.world().position(who) == was;
                        if n > 200 && stands {
                            break;
                        }
                    }
                    h.run(&Run { most: 25 + 13 * (singles % 6), policy: Policy::with_quantum(7), ..Run::default() })
                        .unwrap();
                }
                within += stands as usize;
                // Back line by line, through the run and into the single steps.
                for i in 0..200 {
                    let what = format!("{name} {memory}, {singles}, {i}, from {:?}", with.at);
                    let points = [(vec![stepped], Point::AnyLine(vec![]))];
                    let found = (with.back_to(&points).map_err(|e| e.0), without.back_to(&points).map_err(|e| e.0));
                    assert_eq!(format!("{:?}", found.0), format!("{:?}", found.1), "{what}");
                    assert_eq!(with.at, without.at, "{what}");
                    kept = kept.max(with.near.spots.len());
                    after += (stands && with.near.spots.contains_key(&(2, 0))) as usize;
                    if with.at < (1, 150) {
                        break;
                    }
                }
            }
        }
        // None was kept right after such steps.
        assert!(kept > 0 && within > 5 && after == 0, "{kept} {within} {after}");
    }

    #[test]
    fn the_second_step_back_does_little_again() {
        let mut h = guest("Evaluates", "plain", 20);
        h.run(&Run { most: 30_000, policy: Policy::with_quantum(10), ..Run::default() }).unwrap();
        let (main, all) = (h.threads()[0], h.steps());
        let mut costs = vec![];
        for _ in 0..30 {
            let (was, here) = (h.near.again, h.steps());
            if !h.line_back(main).unwrap() {
                break;
            }
            costs.push((h.near.again - was, here - h.steps()));
        }
        assert!(all > 5_000 && costs.len() > 5, "{all} {costs:?}");
        // The first two go the whole way a few times, once to keep worlds on it. Then it is a few times as far as the step back
        // itself, or as worlds are apart.
        assert!(costs[0].0 <= 3 * all && costs[1].0 <= all, "{all} {costs:?}");
        assert!(costs[2..].iter().all(|(again, back)| *again <= 6 * back + 400), "{all} {costs:?}");
    }
}
