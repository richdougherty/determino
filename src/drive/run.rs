//! For whoever drives a world by a program of their own, in another language too: what a debugger would answer, as data and
//! not as text, and a run that stops at places. Nothing here is part of a world, and nothing is chosen
//! in secret: a [`Run`]'s [`Policy`] says in which order it goes.

use super::*;
use crate::drive::chaos::Chaos;
use crate::drive::file_calls::{Calls, FileSyscall, SyscallFault};
use crate::drive::point::{Places, Touch};
use crate::drive::policy::{Network, Threads};
use crate::drive::profile::Profile;
use crate::drive::Who;
use crate::guest::{Request, Stop};
use crate::host::Waited;
use crate::jvm::loaders::shown;
use crate::jvm::Jvm;
use crate::os::fast_path::{IsOne, Stretch};
use crate::os::{Body, Machine};
use crate::world::{Step, World};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::sync::Arc;

/// Asked now and then whether the run is to end, as when somebody presses a key for that.
pub type Asks = Box<dyn FnMut() -> bool + Send>;

/// Whoever is told where a run comes past: the world as it is there, which thread, which point, and after how many steps.
pub type Tells<'t> = &'t mut (dyn FnMut(&World, Who, usize, u64) + Send);

/// Whoever is told of each turn that a thread has had: the world after it, which thread, and after how many steps.
pub(super) struct Turns<'t> {
    pub tells: &'t mut (dyn FnMut(&World, Who, u64) + Send),
    /// Of a longer turn it is told about each time that the thread has done so many steps.
    pub each: u64,
}

/// How a run ended.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Ended {
    /// This thread stands at the point of this number.
    At(Who, usize),
    /// Nothing can happen, but perhaps what is held.
    Rests,
    /// Each thread that a point is for waits for a monitor of one that stands still ([`Run::ends_blocked`]).
    Blocked,
    /// So many steps were done as were allowed.
    Long,
    /// As much time has gone by as was allowed, while a thread was still busy ([`Run::time`]).
    Time,
    /// Whoever drives was asked and wanted the end ([`World::set_stop_check`]).
    Interrupted,
    /// This thread is in a native method that a script plays: whoever plays it says what it does now ([`World::native_call`]).
    Native(Who),
    /// A scripted process was woken from its wait ([`World::scripted_waits`]): whoever plays it says what it does now.
    Scripted(Who),
}

/// Where the steps of a run went, and how much time went by in it.
#[derive(Clone, PartialEq, Eq, Debug, Default)]
pub struct Told {
    /// The steps done in each thread's turns, for the threads that had any.
    pub threads: Vec<(Who, u64)>,
    /// How many nanoseconds each machine's clock went on.
    pub nanoseconds: Vec<u64>,
    /// The calls that change files, if the run was to note them ([`Run::calls`]).
    pub calls: Vec<FileSyscall>,
}

/// How many stores of a thread wait at most in a [`Run`]: with one more the first goes to memory. x86 processors have room
/// for some 50 to 110. A world itself allows any number; but each load looks through them all, so that a thread that
/// stores a hundred thousand and goes on alone would take minutes.
const ROOM: usize = 64;

/// How many stores of a process a [`Run`] has the memory keep at most, for threads that may still read what was there before:
/// then it settles the machine, as a collection of garbage does, if it holds no thread. A program that goes on for hours
/// and allocates nothing would take all of the host's memory otherwise. No processor is so far behind.
const KEPT: u64 = 1 << 18;

/// A run, by its [`Policy`]. As usual the first thread that can go does so for a quantum of steps at most, then the next that
/// can, and round again. Where there are several, the stores and loads that wait are done after each round, so that a thread that spins sees in
/// the end what it waits for. If no thread can go, the machines' own steps come: stores that wait, the disk, packets. If there is none of these
/// either, time goes by, on all machines alike, as much as the first wait that ends needs. A packet is never lost.
/// A datagram comes sooner if a thread asks for it without waiting: after the turn in which it found nothing.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Run {
    /// These threads stand still, and so does what they stored or put off and isn't in memory yet.
    pub hold: Vec<Who>,
    /// So do the threads that begin with a name like one of these, also those that begin during the run: `*` for any
    /// characters, `?` for one, `[abc]` for one of these.
    pub hold_named: Vec<String>,
    /// If it isn't empty, all but these stand still.
    pub only: Vec<Who>,
    /// Each with the threads that it is for: none are all.
    pub points: Vec<(Vec<Who>, Point)>,
    /// What comes next where nothing here says it.
    pub policy: Policy,
    pub most: u64,
    /// So many nanoseconds may go by on each machine. A wait that is over later isn't begun: the run rests. Where a thread's steps take time
    /// ([`Counter::pace`](crate::os::clock::Counter)), it takes none beyond that. With 0 time goes by only so.
    pub time: u64,
    /// From when the time counts, by each machine's counter: a run that goes on with an earlier one has that one's beginning here. A machine
    /// that isn't here counts from now.
    pub since: Vec<u64>,
    /// By how many billionths each machine's clocks go faster while time goes by, or slower. A machine that isn't here goes as it should.
    /// The machine knows nothing of it: its clocks are moved by more or less.
    pub drift: Vec<i64>,
    /// At the end all machines' clocks have gone on by the whole time, also where nothing waited for it.
    pub uses_up_time: bool,
    /// What was sent arrives, when the policy says. If not, only the steps that whoever drives does himself let it.
    pub arrives: bool,
    /// The disks do what waits, when the policy says. If not, what programs don't sync stays unsafe.
    pub disk: bool,
    /// Where these stood when they were told of ([`World::told_at`]): they count again once they have gone on.
    pub past: Stood,
    /// With whose turn it begins.
    pub begins: Begins,
    /// The run ends where only time could go on and no point can be reached however much of it goes by: each is for certain
    /// threads, and these are blocked by threads that stand still.
    pub ends_blocked: bool,
    /// The calls that change files are noted, in [`Told::calls`].
    pub calls: bool,
    /// Of these the one of this number fails, from 1.
    pub fails: Option<(u64, SyscallFault)>,
    /// The threads that its points were for, of a run that is done again without them: it goes on for a cleaner among them, as it did.
    pub asked: Vec<Who>,
}

impl Default for Run {
    fn default() -> Run {
        Run {
            hold: vec![],
            hold_named: vec![],
            only: vec![],
            points: vec![],
            policy: Policy::default(),
            most: u64::MAX,
            time: u64::MAX,
            since: vec![],
            drift: vec![],
            uses_up_time: false,
            arrives: true,
            disk: true,
            past: Stood::new(),
            begins: Begins::default(),
            ends_blocked: false,
            calls: false,
            fails: None,
            asked: vec![],
        }
    }
}

impl World {
    /// Who chooses in a run of this world where whoever drives it doesn't: a script, a debugger. A [`Run`] has its own, so a driver
    /// takes this one for those that were given none. It goes with a copy and into a file, and is no part of what the world is.
    pub fn policy(&self) -> &Policy {
        &self.runtime.policy
    }

    /// The one that these words say, or without any the world's own.
    pub fn chosen_policy(&self, words: Option<&str>) -> Result<Policy, String> {
        words.map_or_else(|| Ok(self.policy().clone()), str::parse)
    }

    pub fn set_policy(&mut self, policy: Policy) {
        self.runtime.policy = policy;
    }

    /// The thread alone until it has jumped back in the method that it is in, to where a loop begins: that method's number
    /// and the instruction's, for a compile. None: it can't go on, or left the method.
    pub fn run_until_loop(&mut self, who: Who) -> Result<Option<(u32, u32)>, Stop> {
        let at = |w: &World| match &w.process_of((who.0, who.1))?.threads.get(who.2)?.body {
            Body::Jvm(t) => t.frames.last().map(|f| (t.frames.len(), f.method, f.at)),
            Body::Toy(_) | Body::Scripted(_) => None,
        };
        let Some((deep, method, mut last)) = at(self) else { return Ok(None) };
        while self.step(Step::Thread(who.0, who.1, who.2))? {
            match at(self) {
                Some((d, m, now)) if (d, m) == (deep, method) => {
                    if now < last {
                        return Ok(Some((method, now)));
                    }
                    last = now;
                }
                Some((d, ..)) if d > deep => {}
                _ => break,
            }
        }
        Ok(None)
    }

    /// What was put off and has to be done before the compare-and-set that the thread stands at can do anything but fail.
    /// Without it a loop round that would go on for ever.
    fn keeps_it_back(&self, who: Who) -> Result<Option<Step>, Stop> {
        let memory = &self.process(who).memory;
        if !memory.has_put_off(who.2) {
            return Ok(None);
        }
        let Some(Request::Swap(s)) = self.next_request(who)? else { return Ok(None) };
        if !memory.is_blocked_by_deferred(who.2, &s) {
            return Ok(None);
        }
        let is_its_own = |s: &Step| matches!(*s, Step::Late(m, p, t, ..) if (m, p, t) == who);
        Ok(self.can()?.into_iter().find(is_its_own))
    }

    /// What a machine's counter says when the time of a run is over that begins with it there.
    fn ends_at(&self, m: u32, now: u64, run: &Run) -> u64 {
        if run.time == u64::MAX {
            return u64::MAX;
        }
        let from = run.since.get(m as usize).copied().unwrap_or(now);
        let more = run.time as u128 * self.speed(m, &run.drift) / 1_000_000_000_000_000_000;
        from.saturating_add(u64::try_from(more).unwrap_or(u64::MAX))
    }

    /// Where threads stood when a run told of them, as far as they haven't gone on since.
    pub(crate) fn places_told(&self) -> &Stood {
        &self.runtime.told
    }

    /// For [`Run::past`]: these were told of where they stand now. What an instruction needs first can have led one from a place where
    /// it was told of to another, and then it comes back: such places are here too, if there is any thread.
    pub fn told_at(&self, now: &[Who]) -> Stood {
        let mut all = Stood::new();
        if now.is_empty() {
            return all;
        }
        for (who, places) in &self.runtime.told {
            let at = self.position(*who);
            let left: Vec<_> = places.iter().copied().filter(|p| *p != at && is_within(*p, at)).collect();
            if !left.is_empty() && !self.is_gone(*who) {
                all.insert(*who, left);
            }
        }
        now.iter().for_each(|who| all.entry(*who).or_default().push(self.position(*who)));
        all
    }

    /// A run, and how many steps it was. A thread that stands at one of its points when it begins stops it at once.
    pub fn run(&mut self, run: &Run) -> Result<(Ended, u64), Stop> {
        self.run_with(run, None)
    }

    /// The same run, and where its steps went. Only the threads' are counted.
    pub fn run_with(&mut self, run: &Run, profile: Option<&mut Profile>) -> Result<(Ended, u64), Stop> {
        self.run_told(run, profile, &mut Told::default())
    }

    /// The same run, and which threads its steps were and how much time went by: also when it ends with an error.
    pub fn run_told(
        &mut self,
        run: &Run,
        profile: Option<&mut Profile>,
        told: &mut Told,
    ) -> Result<(Ended, u64), Stop> {
        let before: Vec<u64> = self.machines.iter().map(|m| m.counter.cycles).collect();
        let mut runner = Runner::new(self, run, profile, None);
        let ended = runner.goes(self);
        told.threads = runner.took.iter().map(|(who, n)| (*who, *n)).collect();
        let gone = |(m, before): (&Machine, &u64)| {
            let cycles = (m.counter.cycles.saturating_sub(*before)) as u128;
            (cycles * 1_000_000_000 / m.counter.hertz.max(1) as u128).min(u64::MAX as u128) as u64
        };
        told.calls = runner.calls.take().map_or(vec![], |c| c.found);
        told.nanoseconds = self.machines.iter().zip(&before).map(gone).collect();
        Ok((ended?, runner.n))
    }

    /// The same run, but its points stop nothing: each time a thread comes to one, it is told of, with the number of steps until
    /// then. A run with that number as its `most`, and else the same, ends there.
    pub fn run_past(&mut self, run: &Run, tells: Tells) -> Result<(Ended, u64), Stop> {
        self.runs(run, None, Some(tells))
    }

    /// The same run, told of a turn at a time.
    pub(super) fn run_by_turns(&mut self, run: &Run, turns: Turns) -> Result<(Ended, u64), Stop> {
        let mut runner = Runner::new(self, run, None, None);
        runner.turns = Some(turns);
        let ended = runner.goes(self)?;
        Ok((ended, runner.n))
    }

    fn runs(&mut self, run: &Run, profile: Option<&mut Profile>, tells: Option<Tells>) -> Result<(Ended, u64), Stop> {
        let mut runner = Runner::new(self, run, profile, tells);
        let ended = runner.goes(self)?;
        Ok((ended, runner.n))
    }
}

/// What a run looks for at its points, and what it has seen so far.
pub(super) struct Watch<'t> {
    run: Arc<Run>,
    /// If there is one, no point ends the run.
    tells: Option<Tells<'t>>,
    /// For each point.
    known: Vec<Known>,
    /// Where those stand that have been told of.
    past: Stood,
    /// For each machine, how long its console was at the beginning, and when it was last looked at.
    consoles: Vec<(usize, usize)>,
    /// Whether a point waits for classes, and then of each process, how many it had when it was last looked at.
    defines: bool,
    classes: HashMap<(u32, u32), usize>,
}

impl<'t> Watch<'t> {
    pub(super) fn new(world: &World, run: Arc<Run>, tells: Option<Tells<'t>>) -> Watch<'t> {
        let defines = run.points.iter().any(|p| matches!(p.1, Point::Defines(_)));
        let mut classes = HashMap::new();
        if defines {
            let all = world.threads().into_iter().map(|w| (w.0, w.1));
            classes.extend(all.filter_map(|of| Some((of, world.process_of(of)?.jvm()?.classes.len()))));
        }
        Watch {
            tells,
            known: vec![Known::new(); run.points.len()],
            past: run.past.clone(),
            run,
            consoles: world.machines.iter().map(|m| (m.console.len(), m.console.len())).collect(),
            defines,
            classes,
        }
    }

    /// The point that the thread stands at now.
    fn stands(&mut self, world: &World, who: Who) -> Result<Option<usize>, Stop> {
        if is_known(world, who, &mut self.past) {
            return Ok(None);
        }
        // What the step has to do with is the same for all the points that ask for a place.
        let mut touches = None;
        for (i, (threads, point)) in self.run.points.iter().enumerate() {
            if !is_for(threads, who) {
                continue;
            }
            let is_there = if matches!(point, Point::Place(..)) {
                if touches.is_none() {
                    let process = world.process_of((who.0, who.1)).filter(|_| !world.is_gone(who));
                    let next = world.next_request(who)?;
                    touches = Some(process.zip(next).and_then(|(p, r)| Some((p, Touch::of(p, who.2, &r)?))));
                }
                touches.as_ref().is_some_and(|t| t.as_ref().is_some_and(|(p, what)| point.is_touched(p, what)))
            } else {
                point.is_at(world, who, &mut self.known[i])?
            };
            if is_there {
                if self.tells.is_some() {
                    self.past.entry(who).or_default().push(world.position(who));
                }
                return Ok(Some(i));
            }
        }
        Ok(None)
    }

    /// The point whose text the thread's last step has completed on the console.
    pub(super) fn says(&mut self, world: &World, who: Who) -> Option<usize> {
        let (from, seen) = &mut self.consoles[who.0 as usize];
        let console = &world.machines[who.0 as usize].console;
        if console.len() == *seen {
            return None;
        }
        let was = std::mem::replace(seen, console.len());
        self.run.points.iter().position(|(threads, point)| match point {
            Point::Says(m, text) if m.is_none_or(|m| m == who.0) && is_for(threads, who) => {
                has(&console[(was + 1).saturating_sub(text.len()).max(*from).min(console.len())..], text)
            }
            _ => false,
        })
    }

    /// The point that waits for a class that the thread's last steps have defined.
    pub(super) fn defined(&mut self, world: &World, who: Who) -> Option<usize> {
        let jvm = world.process_of((who.0, who.1))?.jvm().filter(|_| self.defines)?;
        let was = self.classes.insert((who.0, who.1), jvm.classes.len()).unwrap_or(0);
        let new = &jvm.classes[was.min(jvm.classes.len())..];
        self.run.points.iter().position(|(threads, point)| match point {
            Point::Defines(names) if is_for(threads, who) => {
                new.iter().any(|c| names.iter().any(|n| is_like(&shown(&c.name), n)))
            }
            _ => false,
        })
    }

    /// The end of the run, if the thread has come to a point and nobody is told of it instead.
    fn ends(&mut self, world: &World, who: Who, point: Option<usize>, n: u64) -> Option<Ended> {
        let i = point?;
        match &mut self.tells {
            Some(tells) => tells(world, who, i, n),
            None => return Some(Ended::At(who, i)),
        }
        None
    }
}

/// Whether this output has the text.
fn has(output: &[u8], text: &str) -> bool {
    text.is_empty() || output.windows(text.len()).any(|w| w == text.as_bytes())
}

/// No threads stands for all.
fn is_for(threads: &[Who], who: Who) -> bool {
    threads.is_empty() || threads.contains(&who)
}

/// Where a thread stands: how many calls deep, and before which instruction of which method.
pub type Position = (usize, Option<(u32, u32)>);

/// Where threads stood when they were told of, and haven't left: of each the last place last. Those before it are of instructions
/// that needed something first, which led to the next.
pub type Stood = BTreeMap<Who, Vec<Position>>;

/// What an instruction needs first, such as a class that is initialised, may take steps and calls of its own, and
/// then the instruction begins anew. Its place is left once the thread stands at another, as deep or less deep.
fn is_within(was: Position, now: Position) -> bool {
    was.1.is_some() && (now.0 > was.0 || now.0 == was.0 && now.1.is_none())
}

/// Whether the thread stands where it was told of. The places that it has left go.
pub(super) fn is_known(world: &World, who: Who, told: &mut Stood) -> bool {
    let Some(places) = told.get_mut(&who) else { return false };
    let (now, is_gone) = (world.position(who), world.is_gone(who));
    while let Some(was) = places.last().filter(|was| is_gone || !is_within(**was, now)) {
        if !is_gone && now == *was {
            return true;
        }
        places.pop();
    }
    if places.is_empty() {
        told.remove(&who);
    }
    false
}

/// The places of both.
pub(super) fn all_told(one: &Stood, other: &Stood) -> Stood {
    let mut all = one.clone();
    for (who, places) in other {
        let mine = all.entry(*who).or_default();
        mine.extend(places);
        mine.sort();
        mine.dedup();
    }
    all
}

/// With whose turn a run begins.
#[derive(Clone, PartialEq, Eq, Debug, Default)]
pub enum Begins {
    /// Where the world's last run ended, if it had the same policy, without chance, and the same threads stood still: so many short runs go as
    /// one long one. Else with the first thread.
    #[default]
    WhereTheLastEnded,
    /// Where one ended after which this was so. None: with the first thread. So it is written in a history.
    At(Option<Box<Round>>),
}

/// How far a run was in its round of the threads when it ended.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Round {
    /// Another run goes on from here only if it has the same of these.
    policy: String,
    hold: Vec<Who>,
    hold_named: Vec<String>,
    only: Vec<Who>,
    last_to_go: Option<Who>,
    left: Option<Left>,
}

/// What is left of a round.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Left {
    /// Those whose turn is still to come, and before them the one that is in the middle of its own, if one is. None: only what comes after
    /// the turns is left.
    turns: Vec<Who>,
    now: Now,
    /// How many have had a turn, with the one that is in the middle of its own.
    several: usize,
    /// Whether any of them did something.
    moved: bool,
}

/// How far the thread is whose turn it is.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Now {
    /// How many steps of its turn it has had.
    done: u64,
    cut: Cut,
    /// When a kernel was last asked for something in this round, and which machine's.
    served: Option<(u32, u64)>,
    /// The open things, each with its machine, that a turn has asked in vain without waiting.
    in_vain: Vec<(u32, u32)>,
}

impl Now {
    fn is_begun(&self) -> bool {
        self.done > 0 || self.cut != Cut::Nothing
    }
}

/// What belongs to a thread's last step and has still to be done, as the run had no steps left for it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
enum Cut {
    #[default]
    Nothing,
    /// What was sent arrives, and the oldest of many stores goes to memory.
    Brings,
    /// It waits for its own stores.
    Drains,
}

/// Where a thread was when it was last looked at, before a step.
#[derive(Clone, Copy)]
pub(super) struct Looked {
    at: Position,
    /// It has done a step since.
    stepped: bool,
    /// It had done one there already.
    again: bool,
    /// It came from between two instructions, and whether this one has begun before isn't known.
    unsure: bool,
}

impl Looked {
    /// At a place that it came to in an earlier part.
    pub(super) fn at(at: Position) -> Looked {
        Looked { at, stepped: false, again: false, unsure: false }
    }

    /// At a place where it stands after a single step, as before it: whether it was looked at there isn't known.
    pub(super) fn unsure_at(at: Position) -> Looked {
        Looked { stepped: true, unsure: true, ..Looked::at(at) }
    }

    /// It is looked at again, and is here now.
    fn then(was: Option<&Looked>, at: Position) -> Looked {
        let Some(was) = was else { return Looked::at(at) };
        let comes_back = at.1.is_some() && was.at == (at.0, None);
        Looked { again: was.is_within(at), unsure: comes_back || was.unsure && was.at == at, ..Looked::at(at) }
    }

    pub(super) fn is_at(&self, at: Position) -> bool {
        self.at == at
    }

    /// Whether it is there in the middle of an instruction that takes several steps.
    pub(super) fn is_within(&self, at: Position) -> bool {
        self.at == at && (self.stepped || self.again)
    }

    /// Whether nobody can say if it has been looked at where it is now.
    pub(super) fn is_unsure(&self, at: Position) -> bool {
        Looked::then(Some(self), at).unsure
    }
}

/// What a [`Runner`] is up to between two rounds, whatever its points are: with the world as it is there another can go on.
#[derive(Clone)]
pub(super) struct Way {
    n: u64,
    last: Vec<u64>,
    chaos: Option<Chaos>,
    calls: Option<Calls>,
    priorities: HashMap<Who, i32>,
    last_to_go: Option<Who>,
    held: Vec<Who>,
    asked: BTreeMap<(u32, u32), u32>,
    /// How long each machine's console was when the run began.
    consoles: Vec<usize>,
}

/// A run while it goes on.
pub(super) struct Runner<'t, 'p> {
    run: Arc<Run>,
    watch: Watch<'t>,
    profile: Option<&'p mut Profile>,
    turns: Option<Turns<'t>>,
    /// What many steps may be done in one go for: those that are the thread's own, and loads and stores.
    own: bool,
    memory: bool,
    /// Else loads and stores can be, as far as they aren't of one of the points' places.
    places: Option<Places>,
    is_in_none: Free,
    /// Up to when time may go by, on each machine's counter.
    last: Vec<u64>,
    /// How many steps there were.
    pub(super) n: u64,
    /// Whether it has begun.
    is_on_its_way: bool,
    /// How many of them in each thread's turns.
    took: BTreeMap<Who, u64>,
    chaos: Option<Chaos>,
    calls: Option<Calls>,
    /// Each thread's priority, for its name when it was first asked, if the policy has any.
    priorities: HashMap<Who, i32>,
    /// Who had the last turn, for a round that begins anew after each.
    last_to_go: Option<Who>,
    /// With [`Threads::RandomPriority`]: those that go before the one whose turn it is, as soon as they can.
    above: Vec<Who>,
    /// What an earlier run left of its round, or this one at its end.
    left: Option<Left>,
    now: Now,
    /// The threads that stand still for their name, and how many of each process's have been asked for it.
    held: Vec<Who>,
    asked: BTreeMap<(u32, u32), u32>,
    /// Where each thread was last looked at, if that is to be noted.
    pub(super) looked: Option<HashMap<Who, Looked>>,
}

/// Whether a thread's name is as one of these patterns says.
pub(super) fn is_one_of<'p>(name: &str, patterns: impl IntoIterator<Item = &'p String>) -> bool {
    let name: Vec<char> = name.chars().collect();
    patterns.into_iter().any(|p| is_named(&name, &p.chars().collect::<Vec<_>>()))
}

/// Whether a name is as a shell's pattern says.
fn is_named(name: &[char], pattern: &[char]) -> bool {
    let (mut n, mut p) = (0, 0);
    // Behind the last star, and how much of the name it has taken. Only that one has to be tried with more.
    let mut star = None;
    loop {
        let rest = &pattern[p..];
        // One of none is no pattern: the bracket stands for itself.
        let end = rest.iter().skip(2).position(|c| *c == ']').filter(|_| rest[0] == '[');
        let fits = match (name.get(n), rest.first()) {
            (None, None) => return true,
            (_, Some('*')) => {
                p += 1;
                star = Some((p, n));
                continue;
            }
            (Some(c), Some(first)) => end.map_or(*first == '?' || first == c, |e| is_among(*c, &rest[1..e + 2])),
            _ => false,
        };
        if fits {
            (n, p) = (n + 1, p + end.map_or(1, |e| e + 3));
            continue;
        }
        let Some((behind, taken)) = star.filter(|s| s.1 < name.len()) else { return false };
        (n, p) = (taken + 1, behind);
        star = Some((behind, taken + 1));
    }
}

/// What stands between brackets: letters, and `a-c` for all from one to another; after `!` all but these.
fn is_among(c: char, set: &[char]) -> bool {
    if let ['!', but @ ..] = set {
        return !but.is_empty() && !is_among(c, but);
    }
    match set {
        [from, '-', to, rest @ ..] => (*from..=*to).contains(&c) || is_among(c, rest),
        [one, rest @ ..] => *one == c || is_among(c, rest),
        [] => false,
    }
}

impl Round {
    pub(super) fn is_for(&self, run: &Run) -> bool {
        (&self.hold, &self.hold_named, &self.only) == (&run.hold, &run.hold_named, &run.only)
            && self.policy == run.policy.to_string()
    }
}

impl<'t, 'p> Runner<'t, 'p> {
    pub(super) fn new(
        world: &World,
        run: &Run,
        profile: Option<&'p mut Profile>,
        tells: Option<Tells<'t>>,
    ) -> Runner<'t, 'p> {
        let run = Arc::new(run.clone());
        let chaos = Chaos::new(&run.policy, world);
        let from = match &run.begins {
            Begins::WhereTheLastEnded => world.runtime.round.as_deref(),
            Begins::At(round) => round.as_deref(),
        };
        let from = from.filter(|r| chaos.is_none() && r.is_for(&run));
        let (left, last_to_go) = from.map_or((None, None), |r| (r.left.clone(), r.last_to_go));
        let marks = run.points.iter().map(|p| p.1.is_at_marks());
        let (own, memory) = marks.fold((true, true), |a, b| (a.0 && b.0, a.1 && b.1));
        Runner {
            watch: Watch::new(world, run.clone(), tells),
            profile,
            turns: None,
            own,
            memory,
            places: if memory { None } else { Places::of(run.points.iter().map(|p| &p.1)) },
            is_in_none: Free::default(),
            last: (0..)
                .zip(&world.machines)
                .map(|(m, machine)| world.ends_at(m, machine.counter.cycles, &run))
                .collect(),
            n: 0,
            took: BTreeMap::new(),
            chaos,
            priorities: HashMap::new(),
            last_to_go,
            above: vec![],
            left,
            now: Now::default(),
            calls: Calls::of(&run),
            run,
            is_on_its_way: false,
            held: vec![],
            asked: BTreeMap::new(),
            looked: None,
        }
    }

    /// What another needs to go on from here. Only between two rounds: after [`Runner::goes_until`] gave `None`.
    pub(super) fn way(&self) -> Way {
        Way {
            n: self.n,
            last: self.last.clone(),
            chaos: self.chaos.clone(),
            calls: self.calls.clone(),
            priorities: self.priorities.clone(),
            last_to_go: self.last_to_go,
            held: self.held.clone(),
            asked: self.asked.clone(),
            consoles: self.watch.consoles.iter().map(|c| c.0).collect(),
        }
    }

    /// The same run goes on from there, with points of its own. `past`: where threads stand that have been told of.
    pub(super) fn goes_on_from(
        world: &World,
        run: &Run,
        way: Way,
        past: Stood,
        tells: Option<Tells<'t>>,
    ) -> Runner<'t, 'p> {
        let mut runner = Runner::new(world, run, None, tells);
        runner.watch.past = past;
        runner.watch.consoles.iter_mut().zip(way.consoles).for_each(|(c, from)| c.0 = from);
        runner.is_on_its_way = true;
        runner.left = None;
        (runner.n, runner.last, runner.chaos, runner.calls) = (way.n, way.last, way.chaos, way.calls);
        (runner.priorities, runner.last_to_go) = (way.priorities, way.last_to_go);
        (runner.held, runner.asked) = (way.held, way.asked);
        runner
    }

    /// Those that take part. A new one is asked for its name once.
    fn who_takes_part(&mut self, world: &World) -> Vec<Who> {
        let mut threads = world.living_threads();
        if !self.run.hold_named.is_empty() {
            for who in &threads {
                let asked = self.asked.entry((who.0, who.1)).or_default();
                if who.2 < *asked {
                    continue;
                }
                *asked = who.2 + 1;
                if is_one_of(&world.own_name(*who).unwrap_or_default(), &self.run.hold_named) {
                    self.held.push(*who);
                }
            }
        }
        threads.retain(|who| self.takes_part(who) && self.steps_left_in_time(world, *who) != Some(0));
        threads
    }

    /// Whether the thread takes part.
    fn takes_part(&self, who: &Who) -> bool {
        !self.run.hold.contains(who)
            && !self.held.contains(who)
            && (self.run.only.is_empty() || self.run.only.contains(who))
    }

    pub(super) fn goes(&mut self, world: &mut World) -> Result<Ended, Stop> {
        loop {
            if let Some(ended) = self.goes_until(world, u64::MAX)? {
                return Ok(ended);
            }
        }
    }

    /// As far as its end, or as the first place between two rounds of the threads after so many steps: then it is `None`, and can be
    /// gone on with on the same world. It takes the same steps as in one go.
    pub(super) fn goes_until(&mut self, world: &mut World, until: u64) -> Result<Option<Ended>, Stop> {
        let ended = self.goes_on_until(world, until);
        match &ended {
            Ok(None) => {}
            Ok(Some(ended)) => {
                world.runtime.round = self.leaves_round();
                // Of those that the run wasn't told of, whoever has gone on may have come back.
                let took = &self.took;
                world.runtime.told.retain(|who, _| !took.contains_key(who));
                world.runtime.told.extend(self.watch.past.iter().map(|(who, places)| (*who, places.clone())));
                if let Ended::At(who, _) = ended {
                    let (at, places) = (world.position(*who), world.runtime.told.entry(*who).or_default());
                    if places.last() != Some(&at) {
                        places.push(at);
                    }
                }
            }
            Err(_) => (world.runtime.round, world.runtime.told) = (None, Stood::new()),
        }
        ended
    }

    /// For the next run. A run by chance begins anew, with its seed and how far the world is.
    fn leaves_round(&mut self) -> Option<Box<Round>> {
        let (run, left) = (self.run.clone(), self.left.take());
        if self.chaos.is_some() || left.is_none() && self.last_to_go.is_none() {
            return None;
        }
        Some(Box::new(Round {
            policy: run.policy.to_string(),
            hold: run.hold.clone(),
            hold_named: run.hold_named.clone(),
            only: run.only.clone(),
            last_to_go: self.last_to_go,
            left,
        }))
    }

    /// Where the threads stand that were told of.
    pub(super) fn into_told(self) -> Stood {
        self.watch.past
    }

    fn goes_on_until(&mut self, world: &mut World, until: u64) -> Result<Option<Ended>, Stop> {
        if !std::mem::replace(&mut self.is_on_its_way, true) {
            if !determino_base::strict_math::is_usual() {
                return Err(Stop(
                    "the process's floating-point environment was modified (rounding mode or flush-to-zero), so execution would \
                     diverge from other hosts. A native library compiled with -ffast-math typically causes this when it is loaded"
                        .into(),
                ));
            }
            world.machines.iter_mut().for_each(|m| m.served.1 = None);
            // One that is gone already has no turn below.
            for (i, (threads, _)) in self.run.points.iter().enumerate().filter(|p| p.1 .1 == Point::Ends) {
                if let Some(who) = threads.iter().find(|t| self.watch.tells.is_none() && world.is_gone(**t)) {
                    return Ok(Some(Ended::At(*who, i)));
                }
            }
        }
        loop {
            if self.n >= until {
                return Ok(None);
            }
            if world.hears(self.run.arrives)? {
                return Ok(Some(Ended::Interrupted));
            }
            if let Some(ended) = self.round(world)? {
                return if self.uses_up_time(world, &ended)? { Ok(Some(ended)) } else { Ok(Some(Ended::Long)) };
            }
        }
    }

    /// What is left of the run's time goes by on all machines, if it is to. False: the run has no steps left for that.
    fn uses_up_time(&mut self, world: &mut World, ended: &Ended) -> Result<bool, Stop> {
        let run = self.run.clone();
        if !run.uses_up_time || !matches!(ended, Ended::Rests | Ended::Time) || matches!(run.time, 0 | u64::MAX) {
            return Ok(true);
        }
        for (m, last) in (0..).zip(self.last.clone()) {
            let counter = &world.machines[m as usize].counter;
            let left = last.saturating_sub(counter.cycles);
            if counter.is_set || left == 0 {
                continue;
            }
            if self.n >= run.most {
                return Ok(false);
            }
            self.n += world.step(Step::Tick(m, left))? as u64;
        }
        Ok(true)
    }

    /// Each thread has a turn, or, where the policy asks anew after each who is next, one of them; then comes what happens of
    /// itself.
    fn round(&mut self, world: &mut World) -> Result<Option<Ended>, Stop> {
        let before = self.n;
        // What comes after the turns waits until there are steps for it. But a thread may stand at a point.
        let waits = self.left.take_if(|left| left.turns.is_empty() && before >= self.run.most);
        let ended = self.round_of(world)?;
        if waits.is_some() && ended.is_some() && self.n == before {
            self.left = waits;
        }
        Ok(ended)
    }

    fn round_of(&mut self, world: &mut World) -> Result<Option<Ended>, Stop> {
        let (run, before) = (self.run.clone(), self.n);
        let threads = self.who_takes_part(world);
        let left = self.left.take();
        let (from, mut several, moved) = match left {
            Some(left) => {
                self.now = left.now;
                (Some(left.turns), left.several, left.moved)
            }
            None => {
                self.now = Now::default();
                (None, 0, false)
            }
        };
        if run.policy.threads == Threads::RoundRobin && run.policy.priorities.is_empty() {
            // Those that begin on the way have their turn in the next round.
            let turns = from.as_ref().unwrap_or(&threads);
            for (i, who) in turns.iter().enumerate() {
                if world.is_gone(*who) {
                    self.ends_turn(world)?;
                    continue;
                }
                several += !self.now.is_begun() as usize;
                let before_it = self.n;
                if let Some(ended) = self.turn(world, *who, run.policy.quantum)? {
                    self.leaves(&turns[i..], several, moved || self.n > before, &ended);
                    return Ok(Some(ended));
                }
                if self.n > before_it && self.chaos.is_some() {
                    self.leaves_to_chance(world, &threads)?;
                }
            }
        } else {
            several = several.max(threads.len());
            let threads = if let Some(turns) = from { turns } else { self.order(world, threads) };
            let quantum = self.chaos.as_mut().map_or(run.policy.quantum, |c| c.turn(before));
            for (i, who) in threads.iter().enumerate() {
                if run.policy.threads == Threads::RandomPriority {
                    self.above = threads[..i].to_vec();
                }
                if world.is_gone(*who) {
                    self.ends_turn(world)?;
                } else if let Some(ended) = self.turn(world, *who, quantum)? {
                    self.leaves(&threads[i..=i], several, moved || self.n > before, &ended);
                    return Ok(Some(ended));
                }
                if moved || self.n > before {
                    self.last_to_go = Some(*who);
                    self.leaves_to_chance(world, &threads)?;
                    break;
                }
            }
        }
        if !moved && self.n == before {
            return self.rests(world);
        }
        self.ends_turn(world)?;
        if !run.policy.memory.is_random() {
            self.brings_what_waits(world, several > 1)?;
        }
        self.settles(world)?;
        if self.n >= run.most {
            self.left = Some(Left { turns: vec![], now: self.now.clone(), several, moved: true });
        }
        Ok(None)
    }

    /// The run ends in the turn of the first of these.
    fn leaves(&mut self, turns: &[Who], several: usize, moved: bool, ended: &Ended) {
        // Its turn was over.
        let is_over = matches!(ended, Ended::Scripted(_)) as usize;
        let several = several - (is_over == 0 && !self.now.is_begun()) as usize;
        // As long as nobody has moved, to begin anew is the same.
        self.left = moved.then(|| Left { turns: turns[is_over..].to_vec(), now: self.now.clone(), several, moved });
    }

    /// Where a process has very many stores that only a thread far behind could still tell apart, all threads see them.
    fn settles(&mut self, world: &mut World) -> Result<(), Stop> {
        if !self.run.hold.is_empty() || !self.held.is_empty() || !self.run.only.is_empty() {
            return Ok(());
        }
        for m in 0..world.machines.len() {
            let is_due = world.machines[m].processes.iter().any(|p| p.memory.kept_stores() >= KEPT);
            if is_due && self.n < self.run.most {
                self.n += world.step(Step::Settle(m as u32))? as u64;
            }
        }
        Ok(())
    }

    /// In which order the threads are asked whether they can go, where only one of them does.
    fn order(&mut self, world: &World, mut threads: Vec<Who>) -> Vec<Who> {
        if self.run.policy.threads == Threads::RoundRobin {
            let next = threads.iter().position(|who| Some(*who) > self.last_to_go).unwrap_or(0);
            threads.rotate_left(next);
        }
        if let Some(chaos) = &mut self.chaos {
            threads = chaos.order(threads, self.n, self.last_to_go);
        }
        let all = &self.run.policy.priorities;
        if !all.is_empty() {
            for who in &threads {
                let priority = || {
                    let name = world.own_name(*who).unwrap_or_default();
                    all.iter().find(|p| is_one_of(&name, [&p.0])).map_or(0, |p| p.1)
                };
                self.priorities.entry(*who).or_insert_with(priority);
            }
            threads.sort_by_key(|who| std::cmp::Reverse(self.priorities[who]));
        }
        threads
    }

    /// Between two turns, what the policy leaves to chance.
    fn leaves_to_chance(&mut self, world: &mut World, threads: &[Who]) -> Result<(), Stop> {
        let (run, held) = (self.run.clone(), &self.held);
        let takes_part = |who: &Who| {
            !run.hold.contains(who) && !held.contains(who) && (run.only.is_empty() || run.only.contains(who))
        };
        let Some(chaos) = &mut self.chaos else { return Ok(()) };
        while self.n < run.most {
            let Some(s) = chaos.between(world, &run, takes_part)? else { break };
            self.n += world.step(s)? as u64;
        }
        for s in [chaos.wakes(world, threads)?, threads.first().and_then(|who| chaos.collects(world, *who))] {
            if let Some(s) = s.filter(|_| self.n < run.most) {
                self.n += world.step(s)? as u64;
            }
        }
        if let Some(time) = chaos.pause() {
            self.passes(world, time)?;
        }
        Ok(())
    }

    /// So many nanoseconds go by on each machine whose time isn't the real one, if the run may let them.
    fn passes(&mut self, world: &mut World, time: u64) -> Result<(), Stop> {
        for m in 0..world.machines.len() as u32 {
            let c = &world.machines[m as usize].counter;
            let (now, then) = (c.cycles, c.after(time));
            let may = !c.is_set && self.run.time > 0 && self.last.get(m as usize).is_none_or(|last| then <= *last);
            if may && then > now && self.n < self.run.most {
                self.n += world.step(Step::Tick(m, then - now))? as u64;
            }
        }
        Ok(())
    }

    /// A thread's turn, counted as its own.
    fn turn(&mut self, world: &mut World, who: Who, turn: u64) -> Result<Option<Ended>, Stop> {
        if !self.now.is_begun() {
            self.ends_turn(world)?;
        }
        let before = self.n;
        let ended = self.turn_of(world, who, turn);
        if self.n > before {
            *self.took.entry(who).or_default() += self.n - before;
            if let Some(turns) = &mut self.turns {
                (turns.tells)(world, who, self.n);
            }
            let woken = world.machines[who.0 as usize].scripted(who.1).is_some_and(|t| t.woken.is_some());
            if woken && matches!(ended, Ok(None)) {
                (self.now.done, self.now.cut) = (0, Cut::Nothing);
                return Ok(Some(Ended::Scripted(who)));
            }
        }
        if matches!(ended, Ok(None)) {
            self.ends_turn(world)?;
        }
        ended
    }

    /// After a turn, or what an earlier run had no steps left for of that.
    fn ends_turn(&mut self, world: &mut World) -> Result<(), Stop> {
        (self.now.done, self.now.cut) = (0, Cut::Nothing);
        // Who asks again and again, and never waits, would keep them away for good.
        let is_late = self.run.policy.network == Network::Delayed;
        while self.n < self.run.most && !self.now.in_vain.is_empty() {
            let (m, open) = self.now.in_vain.remove(0);
            let arrives = |s: &Step| matches!(s, Step::Arrive(..) | Step::Reset(..) | Step::Deliver(_));
            let next = match world.datagram_for(m, open) {
                Some(n) => Some(Step::Deliver(n)),
                None if is_late => world.can()?.into_iter().find(arrives),
                None => None,
            };
            if let Some(s) = next {
                self.n += world.step(s)? as u64;
            }
        }
        Ok(())
    }

    /// What a step of the thread's brings with it.
    fn brings(&mut self, world: &mut World, who: Who) -> Result<(), Stop> {
        if self.run.arrives && self.run.policy.network == Network::Immediate {
            let most = self.run.most.saturating_sub(self.n);
            self.n += world.deliver_after(Step::Thread(who.0, who.1, who.2), &mut self.now.served, most)?;
        }
        if self.n < self.run.most && world.process(who).memory.waiting(who.2).len() > ROOM {
            self.n += world.step(Step::Drain(who.0, who.1, who.2))? as u64;
        }
        if self.n >= self.run.most {
            self.now.cut = Cut::Brings;
        }
        Ok(())
    }

    /// One that waits for its own stores has them go to memory and goes on. If its turn ended here, the others
    /// would always look between a volatile store and its arrival, and a lock that is let go would seem held.
    /// False: there are none.
    fn drains(&mut self, world: &mut World, who: Who) -> Result<bool, Stop> {
        let (before, most) = (self.n, self.run.most.max(self.n + 1));
        while !world.process(who).memory.waiting(who.2).is_empty() {
            if self.n >= most {
                self.now.cut = Cut::Drains;
                break;
            }
            if !world.step(Step::Drain(who.0, who.1, who.2))? {
                break;
            }
            self.n += 1;
        }
        Ok(self.n > before)
    }

    /// A thread goes for a turn, or until it can't.
    fn turn_of(&mut self, world: &mut World, who: Who, turn: u64) -> Result<Option<Ended>, Stop> {
        let run = self.run.clone();
        let at_once = run.arrives && run.policy.network == Network::Immediate;
        let turn = match self.steps_left_in_time(world, who) {
            Some(0) => return Ok(None),
            left => turn.min(left.map_or(u64::MAX, |n| n.saturating_add(self.now.done))),
        };
        if self.n < run.most {
            match std::mem::take(&mut self.now.cut) {
                Cut::Nothing => {}
                Cut::Brings => {
                    self.now.served = None;
                    self.brings(world, who)?;
                }
                Cut::Drains => _ = self.drains(world, who)?,
            }
        }
        while self.now.done < turn || self.now.cut != Cut::Nothing {
            if let Some(looked) = &mut self.looked {
                let now = Looked::then(looked.get(&who), world.position(who));
                looked.insert(who, now);
            }
            let at = self.watch.stands(world, who)?;
            if let Some(ended) = self.watch.ends(world, who, at, self.n) {
                return Ok(Some(ended));
            }
            if self.n >= run.most && !world.is_before_that() {
                return Ok(Some(Ended::Long));
            }
            self.now.cut = Cut::Nothing;
            if self.now.done >= turn {
                break;
            }
            let mut seen = match &mut self.profile {
                Some(p) if p.is_due() => p.looks(world, who),
                _ => None,
            };
            // Before the kernel was last asked for something nothing new can arrive.
            let is_quiet = !at_once || self.now.served == Some((who.0, world.machines[who.0 as usize].served.0));
            if is_quiet && self.own {
                // To have been looked at before its last step, that isn't one of many.
                let most = if self.looked.is_some() { (turn - self.now.done - 1).max(1) } else { turn - self.now.done };
                let went = self.goes_far(world, who, most)?;
                if went > 0 {
                    self.has_stepped(who);
                    (self.n, self.now.done) = (self.n + went, self.now.done + went);
                    if let Some(p) = &mut self.profile {
                        p.passes(went, seen);
                    }
                    if let Some(turns) = &mut self.turns {
                        (turns.tells)(world, who, self.n);
                    }
                    let defined = self.watch.defined(world, who);
                    if let Some(ended) = self.watch.ends(world, who, defined, self.n) {
                        return Ok(Some(ended));
                    }
                    continue;
                }
            }
            self.now.done += 1;
            if let Some(s) = world.keeps_it_back(who)? {
                self.n += world.step(s)? as u64;
                continue;
            }
            if let Some(s) = self.calls.as_mut().map_or(Ok(None), |c| c.comes(world, who))? {
                if world.step(s)? {
                    self.n += 1;
                    continue;
                }
            }
            if let Some(s) =
                self.chaos.as_mut().map_or(Ok(None), |c| c.instead(world, who, self.n, self.now.done == 1))?
            {
                if world.step(s)? {
                    self.n += 1;
                    continue;
                }
            }
            let asked = if run.policy.threads == Threads::RandomPriority { world.next_request(who)? } else { None };
            if !world.step(Step::Thread(who.0, who.1, who.2))? {
                if !self.drains(world, who)? {
                    if world.process(who).memory.at_rest(who.2) && world.native_call(who).is_some() {
                        return Ok(Some(Ended::Native(who)));
                    }
                    break;
                }
                continue;
            }
            self.n += 1;
            self.has_stepped(who);
            if let Some(p) = &mut self.profile {
                p.passes(1, seen.take());
            }
            if run.arrives && run.policy.network != Network::Random {
                self.now.in_vain.extend(world.machines[who.0 as usize].served.1.take().map(|open| (who.0, open)));
            }
            let past = self.watch.says(world, who).or_else(|| self.watch.defined(world, who));
            if let Some(ended) = self.watch.ends(world, who, past, self.n) {
                self.now.cut = Cut::Brings;
                return Ok(Some(ended));
            }
            self.brings(world, who)?;
            if asked.is_some_and(|r| self.is_overtaken(world, &r)) {
                break;
            }
        }
        let at = if world.is_gone(who) { self.watch.stands(world, who)? } else { None };
        Ok(self.watch.ends(world, who, at, self.n))
    }

    fn has_stepped(&mut self, who: Who) {
        if let Some(l) = self.looked.as_mut().and_then(|all| all.get_mut(&who)) {
            l.stepped = true;
        }
    }

    /// How many steps the thread can take until the run's time is over, where its steps take time. None: any number.
    fn steps_left_in_time(&self, world: &World, who: Who) -> Option<u64> {
        let c = &world.machines[who.0 as usize].counter;
        let is_timed = c.pace > 0 && !c.is_set && self.run.time > 0 && self.run.time < u64::MAX;
        let last = self.last.get(who.0 as usize).filter(|_| is_timed)?;
        Some(last.saturating_sub(c.cycles) / c.pace)
    }

    /// Whether this, which the thread has just done, let one go that goes before it. Not looked for after its own loads and stores,
    /// which [`Runner::goes_far`] does many of at once.
    fn is_overtaken(&self, world: &World, done: &Request) -> bool {
        match done {
            Request::Own | Request::Load { .. } | Request::Loaded(_) | Request::Store { .. } => false,
            // The new thread has no place yet.
            Request::Spawn(_) => true,
            _ => self.above.iter().any(|who| world.can_go(*who).unwrap_or(false)),
        }
    }

    /// Many of a thread's steps in one go, as far as no point can be among them: how many. See [`Stretch`].
    fn goes_far(&mut self, world: &mut World, who: Who, turn: u64) -> Result<u64, Stop> {
        let (run, is_in_none) = (self.run.clone(), &mut self.is_in_none);
        let mut through = |jvm: &Jvm, method: u32| {
            let m = &jvm.methods[method as usize];
            run.points.is_empty()
                || !m.code.is_empty() && is_in_none.is_in_none(&run.points, jvm, (who.0, who.1, method))
        };
        let looks = self.profile.as_ref().map_or(u64::MAX, |p| p.most());
        let odd = self.chaos.as_ref().map_or(u64::MAX, |c| c.odd.saturating_sub(self.n));
        let each = self.turns.as_ref().map_or(u64::MAX, |t| t.each);
        let most = turn.min(run.most - self.n).min(looks).min(odd).min(each);
        // While a thread is within an instruction that a point was at, each of its places is looked at, to see when it is left.
        let places = self.places.as_ref().filter(|_| !self.watch.past.contains_key(&who));
        let is_one = |jvm: &Jvm, at: u64| places.is_some_and(|p| p.may_have(jvm, (who.0, who.1), at));
        let before = places.map(|_| &is_one as &IsOne);
        let (memory, defines) = (self.memory || places.is_some(), self.watch.defines);
        world.stretch(who, Stretch { most, memory, room: ROOM, defines, through: &mut through, before, notes: None })
    }

    /// Whether it is a store or a load that waits, of a thread that takes part.
    fn waits(&self, s: &Step) -> bool {
        match *s {
            Step::Drain(m, p, t) | Step::Late(m, p, t, ..) | Step::Reach(m, p, _, t) => self.takes_part(&(m, p, t)),
            _ => false,
        }
    }

    /// After a round: the stores and loads that wait are done, if somebody is there who could see it.
    fn brings_what_waits(&mut self, world: &mut World, are_several: bool) -> Result<(), Stop> {
        // One that has ended may have left a store that hasn't come to the only one there is.
        let reaches = |p: &Process| p.memory.power().is_some_and(|p| !p.can_reach().is_empty());
        let is_awaited = are_several || world.machines.iter().flat_map(|m| &m.processes).any(reaches);
        while is_awaited && self.n < self.run.most {
            let Some(s) = world.can()?.into_iter().find(|s| self.waits(s)) else { break };
            self.n += world.step(s)? as u64;
        }
        Ok(())
    }

    /// Whether the run was given a cleaner's thread by name.
    fn is_for_cleaners(&self, world: &World) -> bool {
        let points = self.run.points.iter().flat_map(|p| &p.0);
        let mut named = self.run.only.iter().chain(&self.run.asked).chain(points);
        named.any(|who| world.is_idle_cleaner(*who))
    }

    /// No thread can go: a step of the machines' own, or the end if there is none. Some may only have no time left.
    fn rests(&mut self, world: &mut World) -> Result<Option<Ended>, Stop> {
        let ended = self.rests_or_ends(world)?;
        if ended == Some(Ended::Rests) {
            for who in world.living_threads() {
                if self.takes_part(&who) && self.steps_left_in_time(world, who) == Some(0) && world.can_go(who)? {
                    return Ok(Some(Ended::Time));
                }
            }
        }
        Ok(ended)
    }

    fn rests_or_ends(&mut self, world: &mut World) -> Result<Option<Ended>, Stop> {
        let run = self.run.clone();
        if run.ends_blocked && world.is_blocked(&run) {
            return Ok(Some(Ended::Blocked));
        }
        let own = |s: &Step| match *s {
            Step::Drain(..) | Step::Late(..) | Step::Reach(..) => self.waits(s),
            Step::Deliver(_) => run.arrives,
            Step::Disk(..) => run.disk,
            Step::Arrive(..) | Step::Reset(..) => run.arrives,
            Step::Tick(m, n) => {
                let end = world.machines[m as usize].counter.cycles.saturating_add(n);
                run.time > 0 && self.last.get(m as usize).is_none_or(|last| end <= *last)
            }
            Step::GiveUp(..) => run.time > 0,
            _ => false,
        };
        let can = world.can()?;
        let next = can.iter().copied().find(own);
        // Nobody would ever come to anything: the cleaners would go round until the run has had all its steps.
        if matches!(next, Some(Step::Tick(..)))
            && !self.is_for_cleaners(world)
            && world.is_time_for_cleaners_only(&can)?
        {
            return Ok(Some(Ended::Rests));
        }
        if let Some(s) = next {
            let left = run.most.saturating_sub(self.n).max(1);
            self.n += if let Step::Tick(..) = s {
                world.passes_to_next(&self.last, &run.drift, left)?
            } else {
                world.step(s)? as u64
            };
            let late = self.chaos.as_mut().filter(|_| matches!(s, Step::Tick(..))).map_or(0, |c| c.oversleeps());
            self.passes(world, late)?;
            return Ok(None);
        }
        Ok(match world.wait_for_host(&self.last, run.arrives)? {
            Waited::Goes => None,
            Waited::Rests => Some(Ended::Rests),
            Waited::Interrupted => Some(Ended::Interrupted),
        })
    }
}

#[cfg(test)]
mod tests {
    use crate::drive::history::History;
    use crate::drive::{java_machine, started, Ended, Point, Policy, Run, Who};
    use crate::memory::Memory;
    use crate::world::World;

    fn guest(program: &str, memory: &str) -> World {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let m = java_machine("m0", Memory::named(memory).unwrap(), &classes, program).unwrap();
        let mut world = World::default();
        world.add(started(m).unwrap());
        world
    }

    fn methods(names: &[&str]) -> Vec<(Vec<Who>, Point)> {
        names.iter().map(|n| (vec![], Point::read(n).unwrap())).collect()
    }

    /// Wherever they end, also at points, and in a world that was saved in between.
    #[test]
    fn many_short_runs_do_what_a_long_one_does() {
        for (program, memory, policy, all) in [
            ("Contended", "x86", "", 40_000),
            ("Contended", "power", "quantum=37", 20_000),
            ("Buffers", "arm", "quantum=7", 5_000),
            ("Contended", "x86", "quantum=50 priority=main:-1", 20_000),
            ("Sockets", "x86", "quantum=300", 60_000),
            ("Sockets", "plain", "network=delayed quantum=90", 60_000),
        ] {
            let what = format!("{program} on {memory}, {policy}");
            let policy: Policy = policy.parse().unwrap();
            let run = |most| Run { most, policy: policy.clone(), ..Run::default() };
            let begin = guest(program, memory);
            let mut once = begin.clone();
            let (_, went) = once.run(&run(all)).unwrap();
            assert!(went > 1000, "{what}: {went}");
            for (each, points) in [(1, vec![]), (13, vec![]), (1_000, vec![]), (211, methods(&["Object.<init>"]))] {
                let (mut world, mut past, mut n, mut stops) = (begin.clone(), vec![], 0, 0);
                while n < went {
                    let past_ = world.told_at(&past);
                    let most = each.min(went - n);
                    let (ended, more) = world.run(&Run { points: points.clone(), past: past_, ..run(most) }).unwrap();
                    n += more;
                    past = if let Ended::At(who, _) = ended { vec![who] } else { vec![] };
                    stops += past.len();
                    if each == 1_000 && n < 4_000 {
                        let saved = serde_json::to_string(&world).unwrap();
                        world = serde_json::from_str(&saved).unwrap();
                    }
                }
                assert!(world == once, "{what}: {} by {each}, {stops} stops", went);
                assert!(points.is_empty() || stops > 0, "{what}");
            }
        }
    }

    #[test]
    fn who_stops_in_a_loop_has_the_others_go_on_as_well() {
        let mut h = History::new(guest("ToldOnce", "x86"));
        let (mut past, mut stops) = (vec![], 0);
        while let (Ended::At(who, _), _) =
            h.run(&Run { points: methods(&["ToldOnce.spins"]), past: h.told_at(&past), ..Run::default() }).unwrap()
        {
            (past, stops) = (vec![who], stops + 1);
            assert!(stops < 100_000);
        }
        assert!(stops > 1 && h.machines[0].console == b"over\n");
        // All of it is done again as it was.
        let (end, steps) = (h.clone(), h.steps());
        h.back_by(steps / 2).unwrap();
        h.on_by(steps / 2).unwrap();
        assert!(*h == *end);
    }

    /// The call needs its class initialized first, which comes to another point, and then begins anew at the same place.
    #[test]
    fn a_call_that_initializes_a_class_is_told_of_once() {
        let begin = guest("ToldOnce", "x86");
        let points = methods(&["ToldOnce.main:22", "ToldOnce.setsUp"]);
        let mut h = History::new(begin.clone());
        let (mut past, mut stops) = (vec![], vec![]);
        while let (Ended::At(who, i), _) =
            h.run(&Run { points: points.clone(), past: h.told_at(&past), ..Run::default() }).unwrap()
        {
            past = vec![who];
            stops.push((i, h.steps()));
        }
        assert_eq!(stops.iter().map(|s| s.0).collect::<Vec<_>>(), [0, 1]);
        let mut told = vec![];
        let run = Run { points: points.clone(), ..Run::default() };
        begin.clone().run_past(&run, &mut |_, _, i, n| told.push((i, n))).unwrap();
        assert_eq!(told, stops);
        let mut back = vec![];
        while let Some((_, i)) = h.back_to(&points).unwrap() {
            back.insert(0, (i, h.steps()));
        }
        assert_eq!(back, stops);
        let mut on = vec![back[0]];
        while let Some((_, i)) = h.on_to(&points).unwrap() {
            on.push((i, h.steps()));
        }
        assert_eq!(on, stops);
    }

    /// Loads and stores that aren't of a point's place go in long stretches, and none that is may be missed. With a point that asks
    /// for each load and store, and is never reached, all are looked at.
    #[test]
    fn points_with_places_are_come_past_at_the_same_steps_in_long_stretches_as_one_by_one() {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let place = |name: &str, kind: &str| (vec![], Point::Place(name.into(), kind.into()));
        let places = [
            place("HashMap.size", ""),
            place("String.hash", "store"),
            place("Map.Node.next", "load"),
            place("AbstractStringBuilder.count", "changes"),
            place("HashMap$Node[]", "store"),
            place("Integer.value", ""),
            place("Object", "lock"),
            place("System.out", ""),
            (vec![], Point::Throws),
        ];
        let mut all = 0;
        for (program, memory) in [
            ("Formats", "plain"),
            ("Formats", "x86"),
            ("InheritedFields", "arm"),
            ("Lambdas", "armv7"),
            ("Contended", "power"),
            ("Formats", "views"),
        ] {
            let m = java_machine("m0", Memory::named(memory).unwrap(), &classes, program).unwrap();
            let mut world = World::default();
            world.add(started(m).unwrap());
            let past = |also: Option<Point>, points: &[(Vec<_>, Point)]| {
                let (mut world, mut at) = (world.clone(), vec![]);
                let points = points.iter().cloned().chain(also.map(|p| (vec![], p))).collect();
                let run = Run { points, most: 150_000, ..Run::default() };
                let ended = world.run_past(&run, &mut |w, who, i, n| at.push((n, who, i, w.position(who)))).unwrap();
                (at, ended, world)
            };
            let quick = past(None, &places);
            assert!(quick == past(Some(Point::UsesMemory(Some(1))), &places), "{program} on {memory}");
            all += quick.0.len();
            // One of a single object, by its address.
            let mut name = String::new();
            let run = Run { points: places[..5].to_vec(), most: 150_000, ..Run::default() };
            let tells = &mut |w: &World, who, _, _| {
                let request = w.next_request(who).unwrap().unwrap();
                name = w.process(who).place(crate::drive::point::touched(&request).unwrap().1);
            };
            world.clone().run_past(&run, tells).unwrap();
            assert!(name.contains('@'), "{program}: {name}");
            let of_one = [place(&name, "")];
            let quick = past(None, &of_one);
            assert!(
                !quick.0.is_empty() && quick == past(Some(Point::UsesMemory(Some(1))), &of_one),
                "{program}: {name}"
            );
        }
        assert!(all > 3000, "{all}");
    }

    /// Tried in every way, this would take longer than anybody waits.
    #[test]
    fn a_pattern_of_many_stars_takes_no_longer() {
        let (name, pattern): (Vec<char>, Vec<char>) =
            ("a".repeat(200).chars().collect(), "*a".repeat(60).chars().collect());
        assert!(super::is_named(&name, &pattern));
        assert!(!super::is_named(&name, &[pattern, vec!['b']].concat()));
    }

    #[test]
    fn a_pattern_of_names_is_a_shells() {
        let is =
            |name: &str, p: &str| super::is_named(&name.chars().collect::<Vec<_>>(), &p.chars().collect::<Vec<_>>());
        for (name, p) in [
            ("pool-1", "pool-*"),
            ("pool-", "pool-*"),
            ("a1b", "a?b"),
            ("a1b", "a[12]b"),
            ("a]b", "a[]]b"),
            ("a[b", "a[b"),
            ("pool-3", "pool-[0-4]"),
            ("a-b", "a[x-]b"),
            ("a3b", "a[!12]b"),
        ] {
            assert!(is(name, p), "{name} {p}");
        }
        for (name, p) in [
            ("pool", "pool-*"),
            ("ab", "a?b"),
            ("a3b", "a[12]b"),
            ("pool-5", "pool-[0-4]"),
            ("a1b", "a[!0-2]b"),
            ("", "?"),
            ("a", ""),
        ] {
            assert!(!is(name, p), "{name} {p}");
        }
    }
}
