//! What a run's [`Policy`] leaves to chance: an order and a timing that are legal but odd ([`Policy::chaos`]). A correct program ends as ever under it.
//!
//! All comes from one seed, so the same run on the same world goes the same way. Nothing fails, no value is one that the
//! program may not see, and each thing that is held back comes in the end: a run doesn't look for faults, it only leaves the
//! usual path.

use super::policy::{Network, Threads};
use super::*;
use crate::jvm::collect::Collects;
use std::collections::HashMap;

/// A run of numbers that seem random: Steele, Lea and Flood's SplitMix.
#[derive(Clone)]
struct Dice(u64);

impl Dice {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let z = (self.0 ^ (self.0 >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        let z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn below(&mut self, n: u64) -> u64 {
        self.next() % n.max(1)
    }

    fn one_in(&mut self, n: u64) -> bool {
        self.below(n) == 0
    }

    /// From 1 to 2^bits, each size of number as likely as another.
    fn any_size(&mut self, bits: u64) -> u64 {
        let size = self.below(bits + 1);
        1 + self.below(1 << size)
    }

    /// Some of so many.
    fn part_of(&mut self, all: usize) -> u32 {
        self.any_size(all.max(1).ilog2() as u64) as u32
    }

    fn one_of<T: Copy>(&mut self, all: &[T]) -> Option<T> {
        (!all.is_empty()).then(|| all[self.below(all.len() as u64) as usize])
    }

    fn shuffle<T>(&mut self, all: &mut [T]) {
        for i in (1..all.len()).rev() {
            all.swap(i, self.below(i as u64 + 1) as usize);
        }
    }
}

/// So much a thread puts off at most: each more makes it slower to say what can come next.
const PUT_OFF: usize = 4;

/// What a run by chance is up to.
#[derive(Clone)]
pub(super) struct Chaos {
    /// Which parts are by chance. Where one isn't, no number is taken for it.
    policy: Policy,
    dice: Dice,
    /// This one has no turn, unless no other can go, until the run has so many steps.
    slow: Option<Who>,
    /// With [`Threads::RandomPriority`]: until then each thread keeps its place in the order.
    until: u64,
    /// Each thread's place with [`Threads::RandomPriority`], the highest first, and the lowest that one has.
    ranks: HashMap<Who, i64>,
    lowest: i64,
    /// From so many steps on, the next load, store or fence happens in another way than usual, if there is one.
    pub odd: u64,
}

impl Chaos {
    /// The seed, and how far the world is: a run that goes on from where another stopped doesn't begin with the same turns.
    pub fn new(policy: &Policy, world: &World) -> Option<Chaos> {
        if !policy.has_chance() {
            return None;
        }
        let processes = world.machines.iter().flat_map(|m| &m.processes);
        let gone = processes.fold(0u64, |sum, p| sum.wrapping_add(p.spent_by_all().0));
        let odd = if policy.memory.is_random() { 0 } else { u64::MAX };
        let dice = Dice(policy.seed ^ Dice(gone).next());
        Some(Chaos { policy: policy.clone(), dice, slow: None, until: 0, ranks: HashMap::new(), lowest: 0, odd })
    }

    /// For how many steps the next thread goes: mostly few, so that all lie close together; now and then very many.
    pub fn turn(&mut self, n: u64) -> u64 {
        match self.policy.threads {
            Threads::RandomQuantum => {}
            Threads::RandomPriority => return self.until.saturating_sub(n).max(1),
            Threads::RoundRobin | Threads::Random => return self.policy.quantum,
        }
        let bits = if self.dice.one_in(32) { 17 } else { 12 };
        self.dice.any_size(bits)
    }

    /// Those that take part, in the order in which they are asked whether they can go.
    /// `last`: who had the last turn.
    pub fn order(&mut self, mut threads: Vec<Who>, n: u64, last: Option<Who>) -> Vec<Who> {
        match self.policy.threads {
            Threads::RoundRobin => return threads,
            Threads::RandomPriority => {
                self.rank(&threads, n, last);
                threads.sort_by_key(|who| std::cmp::Reverse(self.ranks[who]));
                return threads;
            }
            Threads::Random | Threads::RandomQuantum => {}
        }
        if n >= self.until && self.policy.threads == Threads::RandomQuantum {
            self.slow = if self.dice.one_in(2) { self.dice.one_of(&threads) } else { None };
            self.until = n + self.dice.any_size(18);
        }
        self.dice.shuffle(&mut threads);
        threads.sort_by_key(|who| Some(*who) == self.slow);
        threads
    }

    /// New threads get their places, anywhere among those that were never last, and if it is time the one that went becomes the last.
    fn rank(&mut self, threads: &[Who], n: u64, last: Option<Who>) {
        for who in threads {
            let dice = &mut self.dice;
            self.ranks.entry(*who).or_insert_with(|| (dice.next() >> 2) as i64);
        }
        if n >= self.until {
            if let Some(last) = last {
                self.lowest -= 1;
                self.ranks.insert(last, self.lowest);
            }
            let quantum = self.policy.quantum;
            self.until = if quantum == u64::MAX { quantum } else { n + 1 + self.dice.below(quantum.saturating_mul(2)) };
        }
    }

    /// Another way to do what the thread stands before, or something that comes before it, if there is one and it is its turn.
    /// It is asked at the same steps whether or not many are done in one go, so that a run goes alike with points and without.
    /// `begins`: the thread's turn begins here.
    pub fn instead(&mut self, world: &World, who: Who, n: u64, begins: bool) -> Result<Option<Step>, Stop> {
        let (m, p, t) = who;
        let (transfers, wakeups) = (self.policy.transfers.is_random(), self.policy.wakeups.is_random());
        if !transfers && !wakeups && !self.policy.memory.is_random() {
            return Ok(None);
        }
        let Some(r) = world.next_request(who)? else { return Ok(None) };
        let machine = &world.machines[m as usize];
        // A read or write does only a part.
        let most = match &r {
            Request::Read { max, .. } => *max as usize,
            Request::Write { bytes, .. } => machine.processes[p as usize].bytes(t, bytes).len(),
            _ => 0,
        };
        if most > 0 && transfers {
            let short = Step::Short(m, p, t, self.dice.part_of(most));
            return Ok(self.dice.one_in(4).then_some(short));
        }
        // One that has just come to its park is through it at once. Not those that are asked again whether they can go: of
        // many, one always would, and time never go by.
        if wakeups && matches!(r, Request::Park(_)) && !begins && self.dice.one_in(8) {
            return Ok(Some(Step::Wake(m, p, t)));
        }
        if n < self.odd || !r.is_of_memory() {
            return Ok(None);
        }
        self.odd = n + self.dice.any_size(10);
        let mut all: Vec<Step> = (1..machine.ways(p, t, &r) as u32).map(|n| Step::Older(m, p, t, n)).collect();
        let has_room = machine.processes[p as usize].memory.put_off(t).len() < PUT_OFF;
        all.extend((has_room && machine.can_put_off(p, t, &r)).then_some(Step::Later(m, p, t)));
        all.extend(machine.processes[p as usize].may_begin_high(t).then_some(Step::High(m, p, t)));
        all.extend(machine.processes[p as usize].others_of_vector(t).into_iter().map(|n| Step::Element(m, p, t, n)));
        Ok(self.dice.one_of(&all))
    }

    /// What happens of itself between two turns, one thing after another until none is chosen.
    pub fn between(
        &mut self,
        world: &World,
        run: &Run,
        takes_part: impl Fn(&Who) -> bool,
    ) -> Result<Option<Step>, Stop> {
        if !self.policy.has_chance_between() {
            return Ok(None);
        }
        let (memory, network) = (self.policy.memory.is_random(), run.arrives && self.policy.network == Network::Random);
        // Half of the time nothing more. So a store waits for a few turns, and a packet on its way is overtaken.
        if self.dice.one_in(2) {
            return Ok(None);
        }
        // Now and then all threads have seen all there is, as after any longer while on a real computer.
        if memory && run.hold.is_empty() && run.hold_named.is_empty() && run.only.is_empty() && self.dice.one_in(16) {
            return Ok(Some(Step::Settle(self.dice.below(world.machines.len() as u64) as u32)));
        }
        let mut all = vec![];
        for s in world.can()? {
            match s {
                Step::Drain(m, p, t) | Step::Late(m, p, t, ..) | Step::Reach(m, p, _, t)
                    if memory && takes_part(&(m, p, t)) =>
                {
                    all.push(s)
                }
                Step::Deliver(_) | Step::Lose(_) | Step::Reset(..) if network => all.push(s),
                // In pieces: one letter, some, or all that there is.
                // A request for a connection, to one of the listeners.
                Step::Arrive(m, n, _) if network && world.machines[m as usize].sockets.sockets[&n].peer.is_none() => {
                    all.push(s)
                }
                Step::Arrive(m, s, 0) if network => {
                    let sent = world.machines[m as usize].sockets.sockets[&s].way.bytes.len();
                    let n = if self.dice.one_in(4) { 0 } else { self.dice.part_of(sent) };
                    all.push(Step::Arrive(m, s, n));
                }
                Step::Disk(..) if run.disk && self.policy.disk.is_random() && self.dice.one_in(4) => all.push(s),
                _ => {}
            }
        }
        Ok(self.dice.one_of(&all))
    }

    /// A thread's park or wait ends for no reason, as Java allows for both.
    pub fn wakes(&mut self, world: &World, threads: &[Who]) -> Result<Option<Step>, Stop> {
        if !self.policy.wakeups.is_random() || !self.dice.one_in(8) {
            return Ok(None);
        }
        let mut all = vec![];
        for who in threads {
            let waits = matches!(world.next_request(*who)?, Some(Request::Park(_) | Request::Woken { .. }));
            if waits && !world.can_go(*who)? {
                all.push(Step::Wake(who.0, who.1, who.2));
            }
        }
        Ok(self.dice.one_of(&all))
    }

    /// A collection now and then, where a script may ask for one.
    pub fn collects(&mut self, world: &World, (m, p, _): Who) -> Option<Step> {
        let jvm = world.process_of((m, p))?.jvm()?;
        (self.policy.gc.is_random() && jvm.collects == Collects::Always && self.dice.one_in(1024))
            .then(|| Step::Collect(m, p, self.dice.one_in(4)))
    }

    /// So many nanoseconds during which no thread got to run: the computer was busy with something else.
    pub fn pause(&mut self) -> Option<u64> {
        (self.policy.time.is_random() && self.dice.one_in(64)).then(|| self.dice.any_size(24))
    }

    /// By how much a wait lasts longer than it was to.
    pub fn oversleeps(&mut self) -> u64 {
        if self.policy.time.is_random() && self.dice.one_in(2) {
            self.dice.any_size(23)
        } else {
            0
        }
    }
}
