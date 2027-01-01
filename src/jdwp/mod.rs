//! A debugger that speaks Java's own protocol, JDWP, and looks at one JVM of a world: the JDK's `jdb`, IntelliJ, VS Code.
//! Here is what is said, as bytes in and bytes out; whoever has the connection carries them.
//!
//! Nothing moves while the debugger looks, whatever it asked to be stopped: a real JVM would let the other threads go on, and
//! what is seen would depend on how long somebody took to read it. Once it lets something go, whatever isn't held goes on, in the
//! order of a [`Run`]. So the same commands give the same run each time.
//!
//! An object's number is its address, a class's and a method's is one more than the JVM's own, and a field's has its class's.

mod answers;
mod calls;
pub mod connection;
mod turns;
mod values;
pub mod wire;

use crate::drive::Who;
use crate::drive::{is_like, Ended, Point, Policy, Run, StepScope};
use crate::guest::Stop;
use crate::jvm::{self, Jvm};
use crate::os::{Body, Process, Program};
use crate::world::World;
use std::collections::{BTreeMap, BTreeSet};
use turns::Met;
use values::Standing;
use wire::{told, Asked, In, Out, Refused, NOT_HERE, NO_COUNT, TWICE, WRONG};

/// The command that ends a `HoldEvents`.
const RELEASES_EVENTS: (u8, u8) = (1, 16);

/// The kinds of events, by the protocol's numbers.
const STEP: u8 = 1;
const BREAKPOINT: u8 = 2;
const THROWS: u8 = 4;
const THREAD_BEGINS: u8 = 6;
const THREAD_ENDS: u8 = 7;
const CLASS: u8 = 8;
/// A method returns, without and with what it returns.
const LEAVES: u8 = 41;
const LEAVES_WITH: u8 = 42;
/// A thread comes to a monitor that another has, and then gets it.
const CONTENDS: u8 = 43;
const CONTENDED: u8 = 44;
/// It is about to wait, and has waited.
const WAITS: u8 = 45;
const WAITED: u8 = 46;
const READS: u8 = 20;
const WRITES: u8 = 21;
const ENTERS: u8 = 40;
const BEGINS: u8 = 90;
const ENDS: u8 = 99;

/// Something that the debugger wants to be told of.
#[derive(Clone, Debug)]
struct Wish {
    id: i32,
    kind: u8,
    /// What stands still then: 0 nothing, 1 the thread, 2 all.
    stops: u8,
    /// None is one that nothing here ever comes to.
    points: Vec<Point>,
    threads: Vec<u32>,
    /// Names of classes: one of these, and none of those.
    of: Vec<String>,
    not: Vec<String>,
    /// Or this class and those under it.
    class: Option<u32>,
    /// Only where a call of this object's stands.
    this: Option<i64>,
    /// So many times it comes before it is told, once. 0: it is told each time.
    left: Option<i32>,
    field: Option<i64>,
    /// Of exceptions: of which class, or of any, and whether of those that are caught and of those that aren't.
    thrown: Option<(Option<u32>, bool, bool)>,
}

pub struct Debugger {
    pub world: World,
    of: (u32, u32),
    wishes: Vec<Wish>,
    count: i32,
    /// How often each thread was told to stand still.
    held: BTreeMap<u32, i32>,
    /// Threads that were told of where they stand.
    past: BTreeSet<Who>,
    goes: bool,
    ended: bool,
    /// What the debugger said the program is to end with.
    exits_with: Option<i32>,
    left: bool,
    /// Classes with a number below this were told of.
    known: u32,
    /// What each thread was last seen to throw.
    thrown: BTreeMap<u32, i64>,
    /// Who waits for a monitor: which one, and where it stands.
    contended: BTreeMap<u32, (i64, Standing)>,
    /// Who is in a wait.
    waits: BTreeSet<u32>,
    /// Who returns early as soon as it goes on: the JVM's method for that, and where the thread stands for a debugger.
    returning: BTreeMap<u32, (u32, Standing)>,
    /// How many of ours were sent.
    sent: u32,
    /// What it isn't told of until it asks for events again, if it said so.
    kept: Option<Vec<u8>>,
    /// Who goes on where the debugger doesn't say it.
    pub policy: Policy,
}

impl Debugger {
    /// Of this process of a machine. Its JVM should be past its own start: [`World::run_until_main`].
    pub fn new(world: World, of: (u32, u32)) -> Debugger {
        Debugger {
            world,
            of,
            wishes: vec![],
            count: 0,
            held: BTreeMap::new(),
            past: BTreeSet::new(),
            goes: false,
            ended: false,
            exits_with: None,
            left: false,
            known: 0,
            thrown: BTreeMap::new(),
            contended: BTreeMap::new(),
            waits: BTreeSet::new(),
            returning: BTreeMap::new(),
            sent: 0,
            kept: None,
            policy: Policy::default(),
        }
    }

    /// The first that it says: the JVM has begun. If `stops`, all stand still and wait for the debugger.
    pub fn begin(&mut self, stops: bool) -> Vec<u8> {
        self.left = false;
        let mut out = Out::default();
        out.byte(if stops { 2 } else { 0 }).int(1).byte(BEGINS).int(0).long(self.thread_number(0));
        if stops {
            self.holds_all();
        } else {
            self.goes = true;
        }
        self.tells(out)
    }

    /// Whether it goes on, until something comes that is waited for, and not stands still for the debugger.
    pub fn is_running(&self) -> bool {
        self.goes && !self.ended
    }

    /// The debugger said that it leaves. The program goes on without it.
    pub fn is_detached(&self) -> bool {
        self.left
    }

    /// The program goes on without any debugger.
    pub fn detach(&mut self) {
        self.wishes.clear();
        self.held.clear();
        self.jvm_mut().kept_for_debugger.clear();
        self.kept = None;
        self.left = true;
        self.resume_all();
    }

    pub fn resume_all(&mut self) {
        self.goes = true;
    }

    /// The program's exit status, once it has ended.
    pub fn status(&self) -> Option<i32> {
        self.exits_with.or(self.process().ended)
    }

    pub fn has_ended(&self) -> bool {
        self.ended
    }

    /// What is said to a packet of the debugger's.
    pub fn handle_packet(&mut self, packet: &[u8]) -> Vec<u8> {
        let Some(asked) = Asked::of(packet) else { return vec![] };
        let with = self.answer(asked.what, &mut In(&asked.data));
        let mut said = asked.answered(with);
        if asked.what == RELEASES_EVENTS {
            said.extend(self.kept.take().unwrap_or_default());
        }
        said
    }

    /// Goes on for so many steps at most, or until there is something to say: that. And whether anything could happen.
    pub fn run_for(&mut self, most: u64) -> Result<(Vec<u8>, bool), Stop> {
        let mut run = self.run(most);
        while self.is_running() {
            let (ended, n) = self.world.run(&run)?;
            run.most -= n;
            // Who has gone on from where it was told of is told of again when it comes there.
            if n > 0 {
                self.past.clear();
            }
            let has_ended = self.process().ended.is_some();
            if has_ended {
                self.ended = true;
                let mut out = Out::default();
                let wished = self.wishes.iter().find(|w| w.kind == ENDS).map(|w| w.id);
                out.byte(0).count(1 + wished.is_some() as usize).byte(ENDS).int(0);
                wished.into_iter().for_each(|id| out.byte(ENDS).int(id).end());
                return Ok((self.tells(out), true));
            }
            match ended {
                Ended::At(who, _) => {
                    let said = self.comes_to(who)?;
                    self.past.insert(who);
                    run.past = self.past.iter().copied().collect();
                    if !said.is_empty() {
                        return Ok((said, true));
                    }
                }
                Ended::Rests | Ended::Blocked => return Ok((vec![], false)),
                Ended::Long | Ended::Time | Ended::Interrupted | Ended::Scripted(_) | Ended::Native(_) => {
                    return Ok((vec![], true))
                }
            }
        }
        Ok((vec![], true))
    }

    fn run(&self, most: u64) -> Run {
        let who = |t: &u32| (self.of.0, self.of.1, *t);
        let points = self.wishes.iter().filter(|w| w.left != Some(0)).flat_map(|w| {
            let threads: Vec<Who> = w.threads.iter().map(who).collect();
            w.points.iter().map(move |p| (threads.clone(), p.clone()))
        });
        // Each of these has come to something already, and the end of that is told of.
        let met = self.contended.keys().chain(&self.waits).map(|t| (vec![who(t)], Point::Any));
        let points = points.chain(met);
        let hold = self.held.iter().filter(|h| *h.1 > 0).map(|h| who(h.0)).collect();
        let past = self.past.iter().copied().collect();
        Run { hold, points: points.collect(), most, past, policy: self.policy.clone(), ..Run::default() }
    }

    /// Tells of all that a thread has come to, if anybody wants to know it.
    fn comes_to(&mut self, who: Who) -> Result<Vec<u8>, Stop> {
        let (mut stops, mut events) = (0, vec![]);
        if (who.0, who.1) != self.of {
            return Ok(vec![]);
        }
        let t = who.2;
        let met = self.meets(who)?;
        for i in 0..self.wishes.len() {
            let w = &self.wishes[i];
            if w.left == Some(0) || !(w.threads.is_empty() || w.threads.contains(&t)) {
                continue;
            }
            let of_class = |c: u32| {
                let name = self.class_name(c);
                (w.of.is_empty() || w.of.iter().any(|p| is_like(&name, p)))
                    && !w.not.iter().any(|p| is_like(&name, p))
                    && w.class.is_none_or(|above| self.jvm().is_a(c, above))
            };
            let about: Vec<Out> = match w.kind {
                CONTENDS..=WAITED => {
                    let is_it = |met: &&Met| met.kind == w.kind && of_class(met.class);
                    let is_of = |met: &&Met| w.this.is_none_or(|o| o == met.this);
                    met.iter().filter(is_it).filter(is_of).map(|met| self.met_told(t, met)).collect()
                }
                CLASS => self.new_classes(&of_class).into_iter().map(|c| self.class_told(t, c)).collect(),
                // One that has ended stands nowhere.
                _ => {
                    let is_there = self.world.is_at(who, &w.points)?.is_some();
                    let f = self.frames(t).into_iter().next();
                    let class = f.as_ref().map(|f| self.jvm().methods[f.method as usize].class);
                    let this = || f.as_ref().map_or(0, |f| self.this(t, f));
                    let wanted = is_there && class.is_none_or(of_class) && w.this.is_none_or(|o| o == this());
                    let told = match w.kind {
                        _ if !wanted => None,
                        THROWS => self.throw_told(w, t),
                        ENTERS | LEAVES | LEAVES_WITH => self.call_told(w.kind, t),
                        _ => Some(self.event_told(w, t)),
                    };
                    told.into_iter().collect()
                }
            };
            for mut out in about {
                let w = &mut self.wishes[i];
                if let Some(left) = &mut w.left {
                    *left -= 1;
                    if *left > 0 {
                        continue;
                    }
                }
                stops = stops.max(w.stops);
                let mut event = Out::default();
                event.byte(w.kind).int(w.id);
                event.0.append(&mut out.0);
                events.push(event);
                if w.left == Some(0) {
                    break;
                }
            }
        }
        self.classes_told();
        if let Some((e, _)) = self.thread(t).and_then(|t| t.throws(self.jvm())) {
            self.thrown.insert(t, e);
        }
        if events.is_empty() {
            return Ok(vec![]);
        }
        match stops {
            0 => {}
            1 => self.holds(t),
            _ => self.holds_all(),
        }
        let mut out = Out::default();
        out.byte(stops).count(events.len());
        events.into_iter().for_each(|e| out.0.extend(e.0));
        Ok(self.tells(out))
    }

    fn tells(&mut self, out: Out) -> Vec<u8> {
        self.sent += 1;
        let said = told(self.sent, out);
        match &mut self.kept {
            Some(kept) => {
                kept.extend(said);
                vec![]
            }
            None => said,
        }
    }

    /// Whether the thread stands still for the debugger.
    fn stands(&self, t: u32) -> bool {
        !self.goes || self.held.get(&t).is_some_and(|n| *n > 0)
    }

    fn holds(&mut self, t: u32) {
        *self.held.entry(t).or_default() += 1;
        self.goes = false;
    }

    fn holds_all(&mut self) {
        let all: Vec<u32> = self.jvm_threads().map(|t| t.0).collect();
        all.into_iter().for_each(|t| self.holds(t));
        self.goes = false;
    }

    fn lets_go(&mut self, t: u32) {
        if let Some(n) = self.held.get_mut(&t) {
            *n -= 1;
            if *n <= 0 {
                self.held.remove(&t);
            }
        }
        self.goes = true;
    }

    /// `EventRequest`: Set.
    fn wishes_for(&mut self, data: &mut In) -> Result<Out, Refused> {
        let (kind, stops) = (data.byte()?, data.byte()?);
        self.count += 1;
        let (mut points, mut threads, mut of, mut not) = (vec![], vec![], vec![], vec![]);
        let (mut left, mut field, mut step, mut thrown) = (None, None, None, None);
        let (mut class, mut this) = (None, None);
        for _ in 0..data.count()? {
            match data.byte()? {
                1 => left = Some(data.int().and_then(|n| if n > 0 { Ok(n) } else { Err(NO_COUNT) })?),
                3 => threads.push(self.thread_of(data.long()?)?),
                4 => class = Some(self.class_of(data.long()?)?),
                5 => of.push(data.text()?),
                6 => not.push(data.text()?),
                7 => {
                    let (_, class, method, at) = (data.byte()?, data.long()?, data.long()?, data.long()?);
                    let method = self.method_in(self.class_of(class)?, method)?;
                    points.push(Point::Code(self.of, method, self.place_in(method, at)?));
                }
                8 => {
                    let class = data.long()?;
                    let class = if class == 0 { None } else { Some(self.class_of(class)?) };
                    thrown = Some((class, data.byte()? != 0, data.byte()? != 0));
                }
                9 => {
                    let (_, id) = (self.class_of(data.long()?)?, data.long()?);
                    let (class, f, _) = self.field_of(id)?;
                    let name = format!("{}.{}", self.class_name(class), f.name);
                    let kinds: &[&str] = if kind == READS { &["load"] } else { &["store", "swap"] };
                    points.extend(kinds.iter().map(|k| Point::Place(name.clone(), (*k).into())));
                    field = Some(id);
                }
                10 => {
                    let (t, size, depth) = (self.thread_of(data.long()?)?, data.int()?, data.int()?);
                    threads.push(t);
                    step = Some((t, size, depth));
                }
                11 => {
                    let id = data.long()?;
                    this = Some(self.made(id)?);
                }
                13 => {}
                _ => return Err(NOT_HERE),
            }
        }
        match kind {
            STEP => {
                let (t, size, depth) = step.ok_or(WRONG)?;
                if self.wishes.iter().any(|w| w.kind == STEP && w.left != Some(0) && w.threads.contains(&t)) {
                    return Err(TWICE);
                }
                let goes = [StepScope::Into, StepScope::Over, StepScope::Out]
                    [usize::try_from(depth).ok().filter(|d| *d < 3).ok_or(WRONG)?];
                let line = if size == 1 { self.line_of(t) } else { None };
                points.push(Point::Next { deep: self.deep(t), line, goes, without: not.clone() });
            }
            CLASS => {
                points.push(Point::Defines(if of.is_empty() { vec!["*".into()] } else { of.clone() }));
                self.classes_told();
            }
            THREAD_BEGINS => points.push(Point::Begins(String::new())),
            THREAD_ENDS => points.push(Point::Ends),
            THROWS => points.push(Point::Throws),
            BREAKPOINT | READS | WRITES if points.is_empty() => return Err(WRONG),
            BREAKPOINT | READS | WRITES => {}
            ENTERS | LEAVES | LEAVES_WITH => {
                // `*`, or the classes that it is asked of.
                let names = if of.is_empty() { vec!["*".to_string()] } else { of.clone() };
                let of_each = |name: String| match kind {
                    ENTERS => Point::Method(format!("{name}.*")),
                    _ => Point::Returns(format!("{name}.*")),
                };
                points.extend(names.into_iter().map(of_each));
            }
            CONTENDS | CONTENDED => points.push(Point::Blocks(String::new())),
            WAITS | WAITED => points.push(Point::Method(self.waiting_method().ok_or(NOT_HERE)?)),
            // Taken, and it never comes: see the page of the protocol.
            _ => {}
        }
        // A real JVM asks those only of what they are about.
        let id = self.count;
        self.wishes.push(Wish { id, kind, stops, points, threads, of, not, class, this, left, field, thrown });
        let mut out = Out::default();
        out.int(id);
        Ok(out)
    }

    fn process(&self) -> &Process {
        &self.world.machines[self.of.0 as usize].processes[self.of.1 as usize]
    }

    fn process_mut(&mut self) -> &mut Process {
        &mut self.world.machines[self.of.0 as usize].processes[self.of.1 as usize]
    }

    fn jvm_mut(&mut self) -> &mut Jvm {
        match &mut self.process_mut().program {
            Program::Jvm(j) => j,
            _ => unreachable!("a debugger is of a JVM"),
        }
    }

    fn jvm(&self) -> &Jvm {
        match &self.process().program {
            Program::Jvm(j) => j,
            _ => unreachable!("a debugger looks at a JVM"),
        }
    }

    fn thread(&self, t: u32) -> Option<&jvm::Thread> {
        match self.process().threads.get(t as usize) {
            Some(crate::os::Thread { gone: false, body: Body::Jvm(t), .. }) => Some(t),
            _ => None,
        }
    }

    /// Those that have a Thread object, and haven't ended.
    fn jvm_threads(&self) -> impl Iterator<Item = (u32, &jvm::Thread)> + '_ {
        self.process().platform_threads(self.jvm()).into_iter()
    }

    fn deep(&self, t: u32) -> usize {
        self.thread(t).map_or(0, |t| t.frames.len())
    }
}
