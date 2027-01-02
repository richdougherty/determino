//! What a POWER processor does with loads, stores and barriers on ordinary memory. Nothing here knows of Java.
//!
//! There is no one memory. A store that goes out is with its own thread at first, and reaches each of the others by itself.
//! Two threads may see two stores in opposite orders. What orders them are barriers, which travel in the same way:
//!
//! - A barrier (`lwsync`, `sync`) takes along what its thread had seen by then, others' stores too: all that has to have
//!   reached a thread before the barrier can.
//! - A store carries the barriers that had reached its thread: it reaches no thread before them.
//! - After a `sync` its thread waits until that has reached all.
//!
//! An ARM processor before ARMv8 is the same machine with other barriers: `dmb` is `sync`, and `dmb st` takes along only
//! its thread's own stores, for later stores alone, which wait until those have reached all.
//!
//! Within a thread it is as on ARM (`memory/arm.rs`): the thread comes to its instructions in the program's order, a load may
//! take what was there at an earlier moment, and what a processor does late is put off. Here each thread counts its own
//! moments: one for each store that reaches it.
//!
//! The machine is the one of Sarkar and others, "Understanding POWER Multiprocessors" (2011, and with exclusives 2012), as
//! worked out in a program of ours that was compared with herd7. That one has a step by which the order of
//! the stores to a place is settled. Here an order that must come out so is known at once, and nothing goes the way that
//! would end there.

use crate::arm::{Barrier, Deferred, Known, Moment, Open, Part};
use determino_base::shared::Pieces;
use determino_base::sparse::Sparse;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// Of a store or a barrier that has gone out. 64 bits, so that no run comes to the end of them.
pub type Number = u64;

#[derive(Clone, PartialEq, Eq, Hash, Debug, Default, Serialize, Deserialize)]
pub struct Power {
    /// A second thread has begun. Until then memory is what it is, and nothing is on its way.
    several: bool,
    next: Number,
    /// What that was when all threads had seen all last.
    #[serde(default, skip_serializing_if = "is_zero")]
    last_settled: Number,
    /// What has gone out, until it makes no difference any more: it is everywhere, and so is all that was before it.
    sent: BTreeMap<Number, Sent>,
    /// Of each of the stores among those, which of them come later: at its place, or as a barrier says.
    later: BTreeMap<Number, BTreeSet<Number>>,
    /// The last store by which a lock was let go.
    locks: BTreeMap<u64, Number>,
    /// Of the threads that haven't ended.
    cores: Sparse<Core>,
    /// Stores that are everywhere, in their order: for the memory.
    settled: Vec<(Part, i64)>,
    /// A load can take the value of its thread's own store that is still put off, also while an earlier load of that
    /// place is. ARMv7 allows that, and POWER doesn't.
    forwards: bool,
    /// Cells from here on are of files that another process has mapped too. Simple: a store to those reaches all at once.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    shared_from: Option<u64>,
}

#[derive(Clone, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub struct Sent {
    pub by: u32,
    pub what: SentKind,
    /// The threads that it hasn't reached.
    pub missing: BTreeSet<u32>,
    /// The barriers that reach a thread before it.
    barriers: BTreeSet<Number>,
    /// Of a barrier: the stores that do.
    stores: BTreeSet<Number>,
    /// Of an exclusive store: the stores that its load read, and which bytes. 0 is one that is long everywhere.
    read: BTreeMap<Number, u8>,
}

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub enum SentKind {
    Store {
        part: Part,
        value: i64,
    },
    /// A store to something that isn't in this memory: a lock is let go, by its number.
    LetsGo(u64),
    /// Full is `sync` or `dmb`, Light `lwsync`, Stores `dmb st`.
    Barrier(Barrier),
}

impl SentKind {
    fn over(&self, o: &SentKind) -> bool {
        match (self, o) {
            (SentKind::Store { part, .. }, SentKind::Store { part: p, .. }) => part.over(*p),
            (SentKind::LetsGo(a), SentKind::LetsGo(b)) => a == b,
            _ => false,
        }
    }

    fn is_barrier(&self) -> bool {
        matches!(self, SentKind::Barrier(_))
    }
}

impl Sent {
    fn of(by: u32, what: SentKind) -> Sent {
        let (missing, barriers, stores, read) = Default::default();
        Sent { by, what, missing, barriers, stores, read }
    }
}

/// What a processor has to know of its thread's past.
#[derive(Clone, PartialEq, Eq, Hash, Debug, Default, Serialize, Deserialize)]
struct Core {
    /// How many stores have reached it.
    now: Moment,
    /// No later load takes memory from before this.
    floor: Moment,
    /// When the latest address was known that an access had.
    addresses: Moment,
    /// By cell, the stores that reached it, as far as a load may look back; the first is what was there before.
    came: Pieces<Vec<Came>>,
    /// By cell, for each byte the latest moment at which it was read.
    read: Pieces<[Moment; 8]>,
    /// When each lock was let go, as far as it has heard.
    locks: BTreeMap<u64, Moment>,
    /// When a store of another process came last.
    #[serde(default, skip_serializing_if = "is_zero")]
    elsewhere: Moment,
    /// The barrier in front of the access that the thread stands before has gone out: of the access to this address.
    ahead: Option<u64>,
    /// What was put off, in the program's order, and barriers that it is before.
    put_off: Vec<Deferred>,
    next: u64,
    /// What was read and stored since it began to note that.
    noted: Vec<Vec<Part>>,
}

#[derive(Clone, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
struct Came {
    moment: Moment,
    /// The thread's own store: from when on it could take that value itself.
    own: Option<Moment>,
    number: Number,
    mask: u8,
    /// The whole cell after it.
    cell: u64,
}

/// A load can go so.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Read {
    pub value: i64,
    pub moment: Moment,
    /// Of each byte, the moment of the store that it came from.
    from: [Moment; 8],
}

fn is_zero(m: &Moment) -> bool {
    *m == 0
}

/// What a compare-and-swap can do.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Way {
    Stores(Read),
    Fails(Read),
}

/// Whether an access waits for something that was put off before it: a barrier, or an access to the same place. A load may
/// go first in a processor, but nothing can come of its value until the other is done: it can as well be put off too.
fn holds(before: &[Deferred], part: Part, loads: bool) -> bool {
    before.iter().any(|l| match l {
        Deferred::Load(Open { part: p, .. }) | Deferred::Store { part: p, .. } => p.over(part),
        l @ Deferred::Barrier(_) | l @ Deferred::Swap { .. } | l @ Deferred::LetsGo(_) | l @ Deferred::Frees(_) => {
            !loads || keeps_loads(l)
        }
    })
}

/// Whether it is a barrier that later loads stay behind.
fn keeps_loads(l: &Deferred) -> bool {
    matches!(l, Deferred::Barrier(b) if *b != Barrier::Stores)
}

/// Whether a barrier can go out before all this that was put off: one of stores can before loads.
fn lets_barrier_go(before: &[Deferred], kind: Barrier) -> bool {
    before.iter().all(|l| kind == Barrier::Stores && matches!(l, Deferred::Load(_)))
}

impl Power {
    fn core(&mut self, t: u32) -> &mut Core {
        debug_assert!(!self.has_ended(t), "nothing is asked of a thread that has ended");
        self.cores.or_default(t)
    }

    /// Of an ARM processor before version 8.
    pub fn of_armv7() -> Power {
        Power { forwards: true, ..Power::default() }
    }

    /// How many stores and barriers went out since all threads had seen all. What a thread that stands still could read of
    /// them is kept for it.
    pub fn kept(&self) -> u64 {
        self.next.saturating_sub(self.last_settled)
    }

    pub fn several(&self) -> bool {
        self.several
    }

    /// The threads that haven't ended.
    pub fn threads(&self) -> impl Iterator<Item = u32> + '_ {
        self.cores.numbers()
    }

    /// The cells with stores that came to a processor lately, and which bytes each was to. The first is what was there before.
    pub fn stores(&self) -> impl Iterator<Item = (u64, u8)> + '_ {
        let of = |c: &'_ Core| {
            c.came.iter().flat_map(|(cell, all)| all.iter().skip(1).map(|s| (*cell, s.mask))).collect::<Vec<_>>()
        };
        self.cores.iter().flat_map(of)
    }

    pub fn put_off(&self, t: u32) -> &[Deferred] {
        self.cores.get(t).map_or(&[], |c| &c.put_off)
    }

    /// What is on its way or may still make a difference, by number.
    pub fn sent(&self) -> impl Iterator<Item = (Number, &Sent)> {
        self.sent.iter().map(|(n, s)| (*n, s))
    }

    /// The thread begins with all that the one has that starts it.
    pub fn begin(&mut self, by: u32, t: u32) {
        self.several = true;
        self.core(by);
        self.core(t);
        if by == t {
            return;
        }
        let from = self.cores.living(by);
        let mut came = from.came.clone();
        // The rest it shares with the other.
        let own: Vec<_> =
            came.iter().filter(|(_, all)| all.iter().any(|c| c.own.is_some())).map(|(at, _)| *at).collect();
        for at in own {
            came.get_mut(&at).into_iter().flatten().for_each(|c| c.own = None);
        }
        let (now, locks) = (from.now, from.locks.clone());
        *self.cores.living_mut(t) = Core { now, floor: now, came, locks, ..Core::default() };
        for s in self.sent.values_mut() {
            if s.missing.contains(&by) {
                s.missing.insert(t);
            }
        }
    }

    /// Another process has mapped a file that this one has: it stores to cells from there on.
    pub fn shares_from(&mut self, cell: u64, last: &impl Fn(u64) -> u64) {
        self.several = true;
        self.core(0);
        self.propagate_all(last);
        self.shared_from = Some(cell);
    }

    /// The thread called the kernel: what other processes stored before is before what it loads next.
    pub fn sees_elsewhere(&mut self, t: u32) {
        let c = self.core(t);
        c.rise(c.elsewhere);
    }

    pub fn has_ended(&self, t: u32) -> bool {
        t < self.cores.ever() && self.cores.get(t).is_none()
    }

    /// It reads and stores nothing any more.
    pub fn ends(&mut self, t: u32) {
        debug_assert!(self.at_rest(t), "the order of its stores is decided where they and others arrive");
        debug_assert!(self.core(t).put_off.is_empty());
        self.cores.retain(|o, _| o != t);
        for s in self.sent.values_mut() {
            if s.missing.remove(&t) && s.missing.is_empty() && s.what == SentKind::Barrier(Barrier::Full) {
                if let Some(c) = self.cores.get_mut(s.by) {
                    c.rise(c.now);
                }
            }
        }
        self.tidies();
    }

    // ---- what is on its way ----

    fn is_at(&self, n: Number, t: u32) -> bool {
        self.sent.get(&n).is_none_or(|s| !s.missing.contains(&t))
    }

    fn comes_later(&self, n: Number, than: Number) -> bool {
        self.later.get(&than).is_some_and(|l| l.contains(&n))
    }

    /// The order of stores if in each of these pairs the first is before the second, with all that follows from it. None
    /// if it can't be so.
    fn ordered(&self, mut pairs: Vec<(Number, Number)>) -> Option<BTreeMap<Number, BTreeSet<Number>>> {
        let mut later = self.later.clone();
        loop {
            for (x, y) in std::mem::take(&mut pairs) {
                if x == y || later[&y].contains(&x) {
                    return None;
                }
                if later[&x].contains(&y) {
                    continue;
                }
                let mut behind = later[&y].clone();
                behind.insert(y);
                for (n, l) in &mut later {
                    if *n == x || l.contains(&x) {
                        l.extend(&behind);
                    }
                }
            }
            // No other thread's store is between an exclusive one and what its load read.
            for (w, e) in self.sent.iter().filter(|(_, e)| !e.read.is_empty()) {
                for (z, o) in self.sent.iter().filter(|(_, o)| o.by != e.by && o.what.over(&e.what)) {
                    let SentKind::Store { part, .. } = o.what else { continue };
                    for (s, _) in e.read.iter().filter(|(s, mask)| *s != z && *mask & part.mask != 0) {
                        let before_it = self.sent.contains_key(s) && !later[s].contains(z);
                        if !before_it && !later[w].contains(z) {
                            pairs.push((*w, *z));
                        } else if before_it && later[z].contains(w) && !later[z].contains(s) {
                            pairs.push((*z, *s));
                        }
                    }
                }
            }
            if pairs.is_empty() {
                return Some(later);
            }
        }
    }

    /// The stores to some of the same bytes that have reached this thread, and whose order with this one isn't known.
    fn open_to(&self, n: Number, t: u32) -> Vec<Number> {
        let what = self.sent[&n].what;
        let there = self.sent.iter().filter(|(m, s)| **m != n && !s.missing.contains(&t) && s.what.over(&what));
        there.map(|(m, _)| *m).filter(|m| !self.comes_later(*m, n) && !self.comes_later(n, *m)).collect()
    }

    /// Whether this can reach the thread now.
    fn can_come(&self, n: Number, t: u32) -> bool {
        let s = &self.sent[&n];
        s.missing.contains(&t)
            && s.barriers.iter().all(|b| self.is_at(*b, t))
            && (!s.what.is_barrier() || s.stores.iter().all(|w| self.is_at(*w, t)))
    }

    /// The same of any number, also one that nothing has or has any more.
    pub fn can_reach_one(&self, n: Number, t: u32) -> bool {
        self.sent.contains_key(&n) && self.can_come(n, t)
    }

    /// Everything that can reach a thread next: its number, and the thread.
    pub fn can_reach(&self) -> Vec<(Number, u32)> {
        let all = self.sent.iter().flat_map(|(n, s)| s.missing.iter().map(|t| (*n, *t)));
        all.filter(|(n, t)| self.can_come(*n, *t)).collect()
    }

    /// It does. `last`: a cell as the memory has it.
    pub fn propagate(&mut self, n: Number, t: u32, last: &impl Fn(u64) -> u64) {
        debug_assert!(self.can_come(n, t));
        self.comes(n, t, None, last);
        self.tidies();
    }

    fn comes(&mut self, n: Number, t: u32, own: Option<Moment>, last: &impl Fn(u64) -> u64) {
        // What is there already was before it, unless that can't be.
        for v in self.open_to(n, t) {
            if self.comes_later(v, n) || self.comes_later(n, v) {
                continue;
            }
            let order = self.ordered(vec![(v, n)]).or_else(|| self.ordered(vec![(n, v)]));
            self.later = order.expect("two stores to a place have an order");
        }
        let s = self.sent.get_mut(&n).expect("it is on its way");
        s.missing.remove(&t);
        let (what, by, everywhere) = (s.what, s.by, s.missing.is_empty());
        match what {
            // Loads after a sync have waited until now.
            SentKind::Barrier(Barrier::Full) if everywhere => self.sees_all(by),
            SentKind::Barrier(_) => {}
            SentKind::LetsGo(lock) => {
                let c = self.core(t);
                c.now += 1;
                c.locks.insert(lock, c.now);
            }
            SentKind::Store { part, value, .. } => {
                let there = self.sent.iter().filter(|(_, s)| !s.missing.contains(&t));
                let newer = there.filter(|(m, _)| self.comes_later(**m, n)).filter_map(|(_, s)| match s.what {
                    SentKind::Store { part: p, .. } if p.cell == part.cell => Some(p.mask),
                    SentKind::Store { .. } | SentKind::LetsGo(_) | SentKind::Barrier(_) => None,
                });
                let mask = part.mask & !newer.fold(0, |all, m| all | m);
                if mask != 0 {
                    self.core(t).comes(n, Part { mask, ..part }, part.put(0, value), own, last(part.cell));
                }
            }
        }
    }

    /// It reaches the thread now, and first all that has to.
    fn brings(&mut self, n: Number, t: u32, last: &impl Fn(u64) -> u64) {
        let Some(s) = self.sent.get(&n).filter(|s| s.missing.contains(&t)) else { return };
        let mut first: Vec<_> = s.barriers.iter().copied().collect();
        if s.what.is_barrier() {
            first.extend(&s.stores);
        }
        first.into_iter().for_each(|m| self.brings(m, t, last));
        if self.is_at(n, t) {
            return;
        }
        self.comes(n, t, None, last);
        // What it passes over has nothing to do there any more.
        self.passes_over();
    }

    /// It reaches all threads now.
    pub fn brings_to_all(&mut self, n: Number, last: &impl Fn(u64) -> u64) {
        let missing = self.sent.get(&n).map_or(vec![], |s| s.missing.iter().copied().collect());
        missing.into_iter().for_each(|t| self.brings(n, t, last));
        self.tidies();
    }

    /// Everything reaches everyone.
    pub fn propagate_all(&mut self, last: &impl Fn(u64) -> u64) {
        while let Some((n, _)) = self.sent.iter().find(|(_, s)| !s.missing.is_empty()) {
            self.brings_to_all(*n, last);
        }
    }

    /// A store has nothing to do with a thread that has newer ones for all its bytes.
    fn passes_over(&mut self) {
        let mut over = vec![];
        for (n, s) in self.sent.iter().filter(|(_, s)| !s.what.is_barrier()) {
            for t in &s.missing {
                let newer = self.later[n].iter().map(|m| &self.sent[m]).filter(|m| !m.missing.contains(t));
                let newer = newer.filter(|m| m.what.over(&s.what));
                let covered = match s.what {
                    SentKind::Store { part, .. } => {
                        let masks =
                            newer.map(|m| if let SentKind::Store { part, .. } = m.what { part.mask } else { 0 });
                        part.mask & !masks.fold(0, |all, m| all | m) == 0
                    }
                    SentKind::LetsGo(_) | SentKind::Barrier(_) => newer.count() > 0,
                };
                if covered {
                    over.push((*n, *t));
                }
            }
        }
        for (n, t) in over {
            self.sent.get_mut(&n).expect("seen above").missing.remove(&t);
        }
    }

    /// Lets go of what makes no difference any more.
    fn tidies(&mut self) {
        if self.sent.is_empty() {
            return;
        }
        self.passes_over();
        loop {
            let ends = self.sent.iter().find(|(n, s)| {
                if s.what.is_barrier() {
                    // All that it holds back things for is everywhere.
                    return s.stores.is_empty() && s.barriers.is_empty();
                }
                // Two that newer ones have passed over everywhere have an order too, but nothing depends on it.
                let known = |m: &Number| {
                    self.comes_later(*m, **n) || self.comes_later(**n, *m) || self.sent[m].missing.is_empty()
                };
                let mut others = self.sent.iter().filter(|(m, o)| m != n && o.what.over(&s.what));
                s.missing.is_empty() && !self.later.values().any(|l| l.contains(n)) && others.all(|(m, _)| known(m))
            });
            let Some(n) = ends.map(|(n, _)| *n) else { return };
            let gone = self.sent.remove(&n).expect("found above");
            self.later.remove(&n);
            for s in self.sent.values_mut() {
                s.barriers.remove(&n);
                if s.what.is_barrier() {
                    s.stores.remove(&n);
                }
            }
            match gone.what {
                SentKind::Store { part, value, .. } => self.settled.push((part, value)),
                SentKind::Barrier(Barrier::Full) if !gone.missing.is_empty() => {
                    if !self.has_ended(gone.by) {
                        self.sees_all(gone.by);
                    }
                }
                SentKind::LetsGo(lock) if self.locks.get(&lock) == Some(&n) => _ = self.locks.remove(&lock),
                SentKind::LetsGo(_) | SentKind::Barrier(_) => {}
            }
        }
    }

    /// Stores for the memory: they are everywhere, and so is what was before them.
    pub fn settled(&mut self) -> Vec<(Part, i64)> {
        std::mem::take(&mut self.settled)
    }

    /// Something goes out: it is with its own thread. None if there is no order of stores in which it can.
    fn goes_out(&mut self, t: u32, sent: Sent, own: Moment, last: &impl Fn(u64) -> u64) -> Option<Number> {
        let is_shared =
            self.shared_from.is_some_and(|from| matches!(sent.what, SentKind::Store { part, .. } if part.cell >= from));
        let n = self.is_sent(t, sent, self.cores.numbers().collect())?;
        self.comes(n, t, Some(own), last);
        if is_shared {
            self.brings_to_all(n, last);
        }
        Some(n)
    }

    /// It has a place in the order of stores, if there is one. So far no thread has it, not even its own.
    fn is_sent(&mut self, t: u32, sent: Sent, missing: BTreeSet<u32>) -> Option<Number> {
        self.next += 1;
        let n = self.next;
        let there = |s: &&Sent| !s.missing.contains(&t);
        let barriers: BTreeSet<_> =
            self.sent.iter().filter(|(_, s)| s.what.is_barrier() && there(s)).map(|(n, _)| *n).collect();
        if !sent.what.is_barrier() {
            let mut before: BTreeSet<_> = barriers.iter().flat_map(|b| self.sent[b].stores.iter().copied()).collect();
            before.extend(self.sent.iter().filter(|(_, s)| there(s) && s.what.over(&sent.what)).map(|(n, _)| *n));
            self.sent.insert(n, Sent { missing, barriers, ..sent });
            self.later.insert(n, BTreeSet::new());
            self.later = self.ordered(before.into_iter().map(|v| (v, n)).collect())?;
        } else {
            self.sent.insert(n, Sent { missing, barriers, ..sent });
        }
        Some(n)
    }

    /// Whether the thread waits for a `sync` that hasn't reached all.
    pub fn is_waiting_for_sync(&self, t: u32) -> bool {
        self.sent.values().any(|s| s.by == t && s.what == SentKind::Barrier(Barrier::Full) && !s.missing.is_empty())
    }

    /// Whether anything is on its way or may still be: only then does it matter by which way something goes.
    pub fn is_calm(&self) -> bool {
        self.sent.is_empty()
    }

    /// Whether all that the thread has seen is everywhere, and nothing of its own is put off.
    pub fn at_rest(&self, t: u32) -> bool {
        self.put_off(t).is_empty()
            && self.sent.values().all(|s| s.what.is_barrier() || s.missing.contains(&t) || s.missing.is_empty())
    }

    // ---- barriers ----

    /// The thread comes to a barrier: it goes out, or waits behind what was put off. Its number.
    pub fn barrier(&mut self, t: u32, kind: Barrier, last: &impl Fn(u64) -> u64) -> Option<Number> {
        if !self.several {
            return None;
        }
        let c = self.core(t);
        c.ahead = None;
        if !lets_barrier_go(&c.put_off, kind) {
            c.put_off.push(Deferred::Barrier(kind));
            return None;
        }
        Some(self.barrier_goes(t, kind, last))
    }

    fn barrier_goes(&mut self, t: u32, kind: Barrier, last: &impl Fn(u64) -> u64) -> Number {
        let of_stores = kind == Barrier::Stores;
        let seen = self.sent.iter().filter(|(_, s)| !s.what.is_barrier() && !s.missing.contains(&t));
        let stores = seen.filter(|(_, s)| !of_stores || s.by == t).map(|(n, _)| *n).collect();
        let n = self.goes_out(t, Sent { stores, ..Sent::of(t, SentKind::Barrier(kind)) }, 0, last);
        if !of_stores {
            // All before it is done, and nothing after it has begun.
            self.sees_all(t);
        }
        self.tidies();
        n.expect("a barrier has no order")
    }

    /// The one in front of the access to this address goes out, and the thread stays there.
    pub fn issue_leading_barrier(&mut self, t: u32, at: u64, kind: Barrier, last: &impl Fn(u64) -> u64) {
        self.barrier_goes(t, kind, last);
        self.core(t).ahead = Some(at);
    }

    /// Whether it has.
    pub fn is_ahead(&self, t: u32, at: u64) -> bool {
        self.cores.get(t).is_some_and(|c| c.ahead == Some(at))
    }

    pub fn clear_leading_barrier(&mut self, t: u32) {
        self.core(t).ahead = None;
    }

    /// `isync`, behind a branch on what was read then. What comes after it waits for that, and for the addresses of all
    /// before it. Simple: not for what earlier branches waited for, which compiled code may not have.
    pub fn stands(&mut self, t: u32, read: Moment) {
        let c = self.core(t);
        c.rise(read.max(c.addresses));
    }

    // ---- loads ----

    /// The ways a load can go now, the newest store first: none if it has to wait. `behind`: a barrier comes right before
    /// it.
    pub fn reads(&self, t: u32, part: Part, address: Known, behind: bool, last: u64) -> Vec<Read> {
        self.forwarded(t, part).map_or_else(|| self.reads_what_came(t, part, address, behind, last), |r| vec![r])
    }

    /// What the load takes of a store that is put off.
    fn forwarded(&self, t: u32, part: Part) -> Option<Read> {
        if !self.forwards || self.is_waiting_for_sync(t) {
            return None;
        }
        let stops = |l: &&Deferred| match l {
            Deferred::Load(Open { part: p, .. }) | Deferred::Store { part: p, .. } => p.over(part),
            l @ Deferred::Barrier(_) | l @ Deferred::Swap { .. } | l @ Deferred::LetsGo(_) | l @ Deferred::Frees(_) => {
                keeps_loads(l)
            }
        };
        match self.put_off(t).iter().rev().find(stops)? {
            Deferred::Store { part: p, value, known, address, .. }
                if p.cell == part.cell && p.mask & part.mask == part.mask && known.open().is_none() =>
            {
                let moment = known.and(*address).moment();
                Some(Read { value: part.cut(p.put(0, *value)), moment, from: [0; 8] })
            }
            Deferred::Barrier(_)
            | Deferred::Load(_)
            | Deferred::Store { .. }
            | Deferred::Swap { .. }
            | Deferred::LetsGo(_)
            | Deferred::Frees(_) => None,
        }
    }

    fn reads_what_came(&self, t: u32, part: Part, address: Known, behind: bool, last: u64) -> Vec<Read> {
        let Some(c) = self.cores.get(t).filter(|_| self.several) else {
            return vec![Read { value: part.cut(last), moment: 0, from: [0; 8] }];
        };
        // One that is still to come at the same place: this could go before it only where nobody could tell.
        if holds(&c.put_off, part, true) || self.is_waiting_for_sync(t) || behind && !c.put_off.is_empty() {
            return vec![];
        }
        let floor = if behind { c.now } else { c.floor };
        c.ways(part, floor.max(address.moment()), c.read(part), last)
    }

    pub fn load(&mut self, t: u32, part: Part, address: Known, r: Read) {
        if self.several {
            let c = self.core(t);
            c.addresses = c.addresses.max(address.moment());
            c.has_read(part, r.moment);
        }
    }

    pub fn can_leave_open(&self, t: u32) -> bool {
        self.several && !self.put_off(t).iter().any(keeps_loads) && !self.is_waiting_for_sync(t)
    }

    pub fn leave_open(&mut self, t: u32, part: Part, address: Known) -> Known {
        let c = self.core(t);
        c.addresses = c.addresses.max(address.moment());
        let number = c.number();
        let (floor, read) = (c.floor.max(address.moment()), c.read(part));
        c.put_off.push(Deferred::Load(Open { number, part, floor, read, passed: vec![] }));
        Known::of_load(number)
    }

    // ---- stores ----

    /// Whether its stores wait for a barrier of stores that hasn't reached all.
    fn waits_to_store(&self, t: u32) -> bool {
        let kind = SentKind::Barrier(Barrier::Stores);
        self.is_waiting_for_sync(t) || self.sent.values().any(|s| s.by == t && s.what == kind && !s.missing.is_empty())
    }

    /// Whether a store can go out as soon as the thread comes to it. `behind`: a barrier comes right before it.
    pub fn can_store(&self, t: u32, part: Part, known: Known, behind: bool) -> bool {
        let put_off = self.put_off(t);
        known.open().is_none()
            && !self.waits_to_store(t)
            && if behind { put_off.is_empty() } else { !holds(put_off, part, false) }
    }

    /// It goes out. Its number.
    pub fn store(
        &mut self,
        t: u32,
        part: Part,
        value: i64,
        known: Known,
        address: Known,
        last: &impl Fn(u64) -> u64,
    ) -> Number {
        let c = self.core(t);
        c.addresses = c.addresses.max(address.moment());
        c.note(part);
        let own = known.and(address).moment();
        if !self.several {
            self.settled.push((part, value));
            return 0;
        }
        let n = self.goes_out(t, Sent::of(t, SentKind::Store { part, value }), own, last);
        self.tidies();
        n.expect("nothing is after it yet")
    }

    pub fn put_off_store(&mut self, t: u32, part: Part, address: Known, value: i64, known: Known) {
        let c = self.core(t);
        c.addresses = c.addresses.max(address.moment());
        let number = c.number();
        c.put_off.push(Deferred::Store { number, part, value, known, address, releases: false, loaded: None });
    }

    // ---- lwarx and stwcx. ----

    /// What a pair can do. `wants`: whether it stores where that was read. `weak`: it isn't tried again when the
    /// `stwcx.` fails, which that may for no reason.
    #[allow(clippy::too_many_arguments)]
    pub fn ways_to_swap(
        &self,
        t: u32,
        part: Part,
        address: Known,
        known: Known,
        behind: bool,
        wants: impl Fn(i64) -> bool,
        weak: bool,
        last: u64,
    ) -> Vec<Way> {
        let mut out = vec![];
        let reads = self.reads_what_came(t, part, address, behind, last);
        if let Some(r) = reads.first().filter(|r| wants(r.value)) {
            let held = self.waits_to_store(t) || self.put_off(t).iter().any(|l| matches!(l, Deferred::Barrier(_)));
            if known.open().is_none() && !held && (!self.several || self.could_store(t, part, r)) {
                out.push(Way::Stores(*r));
            }
        }
        out.extend(reads.into_iter().filter(|r| weak || !wants(r.value)).map(Way::Fails));
        out
    }

    /// The stores that these bytes came from, by number, and which bytes: 0 for one that is long everywhere.
    fn sources(&self, t: u32, part: Part, r: &Read) -> BTreeMap<Number, u8> {
        let came = self.cores.living(t).came.get(&part.cell);
        let mut out = BTreeMap::new();
        for b in part.bytes() {
            let from = came.into_iter().flatten().find(|c| c.moment == r.from[b] && c.mask >> b & 1 != 0);
            *out.entry(from.map_or(0, |c| c.number)).or_default() |= 1 << b;
        }
        out
    }

    /// Whether a store there can come right after what was read.
    fn could_store(&self, t: u32, part: Part, r: &Read) -> bool {
        // What each thread has seen has no part in that, and can be long.
        let (sent, later) = (self.sent.clone(), self.later.clone());
        let mut then = Power { sent, later, next: self.next, ..Power::default() };
        let what = SentKind::Store { part, value: 0 };
        then.is_sent(t, Sent { read: self.sources(t, part, r), ..Sent::of(t, what) }, self.cores.numbers().collect())
            .is_some()
    }

    fn exclusive(
        &mut self,
        t: u32,
        part: Part,
        value: i64,
        r: &Read,
        own: Moment,
        last: &impl Fn(u64) -> u64,
    ) -> Option<Number> {
        let read = self.sources(t, part, r);
        self.goes_out(t, Sent { read, ..Sent::of(t, SentKind::Store { part, value }) }, own, last)
    }

    /// It does that. Its number if it stores.
    #[allow(clippy::too_many_arguments)]
    pub fn swap(
        &mut self,
        t: u32,
        part: Part,
        address: Known,
        new: i64,
        way: Way,
        last: &impl Fn(u64) -> u64,
    ) -> Option<Number> {
        let (Way::Stores(r) | Way::Fails(r)) = way;
        self.load(t, part, address, r);
        if matches!(way, Way::Fails(_)) || !self.several {
            return None;
        }
        self.core(t).note(part);
        // A later load doesn't take it before it is out.
        let own = self.core(t).now + 1;
        let n = self.exclusive(t, part, new, &r, own, last).expect("it was asked");
        self.tidies();
        Some(n)
    }

    /// The moment at which the thread's last store went out, or another's reached it.
    pub fn now(&self, t: u32) -> Moment {
        self.cores.get(t).map_or(0, |c| c.now)
    }

    // ---- what was put off ----

    /// The ways in which what was put off as number `n` can be done now.
    pub fn late(&self, t: u32, n: usize, last: impl Fn(u64) -> u64) -> usize {
        if self.is_waiting_for_sync(t) {
            return 0;
        }
        let put_off = self.put_off(t);
        let can_go = |part, known: &Known| {
            known.open().is_none() && !holds(&put_off[..n], part, false) && !self.waits_to_store(t)
        };
        match put_off.get(n) {
            Some(Deferred::Load(_)) => self.late_reads(t, n, last).len(),
            // To all at once, or to its own thread alone.
            Some(Deferred::Store { part, known, .. }) if can_go(*part, known) => 2,
            _ => 0,
        }
    }

    fn late_reads(&self, t: u32, n: usize, last: impl Fn(u64) -> u64) -> Vec<Read> {
        let c = self.cores.living(t);
        let Some(Deferred::Load(o)) = c.put_off.get(n) else { return vec![] };
        if holds(&c.put_off[..n], o.part, true) {
            return vec![];
        }
        c.ways(o.part, o.floor, o.read.max(c.read(o.part)), last(o.part.cell))
    }

    /// Does it. If that is a load: its number, its value, and when that was known.
    pub fn done(&mut self, t: u32, n: usize, way: usize, last: &impl Fn(u64) -> u64) -> Option<(u64, i64, Known)> {
        let reads = self.late_reads(t, n, last);
        let mut loaded = None;
        match self.core(t).put_off.remove(n) {
            Deferred::Load(o) => {
                let r = reads[way];
                self.core(t).has_read(o.part, r.moment);
                loaded = Some((o.number, r.value, Known::at(r.moment)));
            }
            Deferred::Store { part, value, known, address, .. } => {
                let number = self.store(t, part, value, known, address, last);
                if way == 0 {
                    self.brings_to_all(number, last);
                }
            }
            l @ Deferred::Barrier(_) | l @ Deferred::Swap { .. } | l @ Deferred::LetsGo(_) | l @ Deferred::Frees(_) => {
                unreachable!("not put off by itself: {l:?}")
            }
        }
        let goes = |all: &[Deferred]| {
            let one = |i: usize| if let Deferred::Barrier(b) = all[i] { Some((i, b)) } else { None };
            (0..all.len()).filter_map(one).find(|(i, b)| lets_barrier_go(&all[..*i], *b))
        };
        while let Some((i, b)) = goes(self.put_off(t)) {
            self.core(t).put_off.remove(i);
            self.barrier_goes(t, b, last);
        }
        loaded
    }

    /// A number that was still to come is known now: stores of it can go out.
    pub fn number_comes(&mut self, t: u32, number: u64, result: i64, moment: Known) {
        for l in &mut self.core(t).put_off {
            if let Deferred::Store { value, known, .. } = l {
                if known.open() == Some(number) {
                    (*value, *known) = (result, moment);
                }
            }
        }
    }

    // ---- what isn't in this memory ----

    /// Whether the thread can take a lock that nobody has: it has to have heard that. `barrier`: an `lwsync` comes first.
    pub fn can_take(&self, t: u32, lock: u64, barrier: bool) -> bool {
        let put_off = self.put_off(t);
        let waits = if barrier { !put_off.is_empty() } else { put_off.iter().any(keeps_loads) };
        !waits && !self.is_waiting_for_sync(t) && self.has_heard(t, lock)
    }

    /// Whether the store by which a lock was let go last has reached the thread.
    pub fn has_heard(&self, t: u32, lock: u64) -> bool {
        self.locks.get(&lock).is_none_or(|n| self.is_at(*n, t))
    }

    pub fn takes(&mut self, t: u32, lock: u64, barrier: bool, last: &impl Fn(u64) -> u64) {
        if barrier {
            self.barrier(t, Barrier::Light, last);
        }
        let heard = self.core(t).locks.get(&lock).copied().unwrap_or(0);
        self.stands(t, heard);
    }

    /// For a driver that looks for states it has seen: what has gone out is numbered by its thread and its place among
    /// that thread's, whichever thread went first.
    pub fn renumber(&mut self) {
        let mut all: Vec<_> = self.sent.iter().map(|(n, s)| (s.by, *n)).collect();
        all.sort_unstable();
        let new: BTreeMap<_, _> = (1..).zip(all).map(|(new, (_, n))| (n, new)).collect();
        let set = |s: &BTreeSet<Number>| -> BTreeSet<_> { s.iter().map(|n| new[n]).collect() };
        // What is long everywhere.
        let or_0 = |n: &Number| new.get(n).copied().unwrap_or(0);
        let sent = std::mem::take(&mut self.sent).into_iter();
        let anew = |(n, mut s): (Number, Sent)| {
            (s.barriers, s.stores) = (set(&s.barriers), set(&s.stores));
            let read = std::mem::take(&mut s.read);
            read.iter().for_each(|(n, mask)| *s.read.entry(or_0(n)).or_default() |= mask);
            (new[&n], s)
        };
        self.sent = sent.map(anew).collect();
        self.later = self.later.iter().map(|(n, l)| (new[n], set(l))).collect();
        self.locks.values_mut().for_each(|n| *n = or_0(n));
        self.cores.iter_mut().flat_map(|c| c.came.values_mut().flatten()).for_each(|c| c.number = or_0(&c.number));
        (self.next, self.last_settled) = (new.len() as Number, 0);
    }

    /// Whether there is another thread that something may not have reached.
    pub fn is_seen_by_others(&self) -> bool {
        self.several && self.cores.count() > 1
    }

    /// Whether the thread can go on, so that a barrier goes out.
    pub fn can_go_on(&self, t: u32) -> bool {
        self.put_off(t).is_empty() && !self.is_waiting_for_sync(t)
    }

    /// `lwsync`, and the store.
    pub fn lets_go(&mut self, t: u32, lock: u64, last: &impl Fn(u64) -> u64) -> Option<Number> {
        if !self.several {
            return None;
        }
        self.barrier(t, Barrier::Light, last);
        let n = self.goes_out(t, Sent::of(t, SentKind::LetsGo(lock)), 0, last).expect("nothing is after it yet");
        self.locks.insert(lock, n);
        self.tidies();
        Some(n)
    }

    /// How many stores to some of these bytes haven't reached the thread. None: one of them went out before another that has.
    pub fn newer(&self, t: u32, part: Part) -> Option<usize> {
        let over = self.sent.values().filter(|s| matches!(&s.what, SentKind::Store { part: p, .. } if p.over(part)));
        let missing: Vec<bool> = over.map(|s| s.missing.contains(&t)).collect();
        missing.is_sorted().then(|| missing.iter().filter(|m| **m).count())
    }

    /// Nothing that the thread does later is before now.
    pub fn sees_all(&mut self, t: u32) {
        let c = self.core(t);
        c.rise(c.now);
    }

    /// From now on it notes what it reads and stores.
    pub fn notes(&mut self, t: u32) {
        self.core(t).noted.push(vec![]);
    }

    /// What it noted is everywhere: no thread sees older values of it from now on.
    pub fn tells_all(&mut self, t: u32) {
        let all = self.core(t).noted.pop().unwrap_or_default();
        for c in self.cores.iter_mut() {
            for part in &all {
                let newest = |c: &Vec<Came>| c.iter().rev().find(|c| c.mask & part.mask != 0).map(|c| c.moment);
                if let Some(m) = c.came.get(&part.cell).and_then(newest) {
                    c.reads_from(*part, m);
                }
            }
        }
        if let Some(outer) = self.core(t).noted.last_mut() {
            outer.extend(all);
        }
    }

    /// The kernel put these bytes there: everyone has them, after what was on its way to that place. The thread whose call
    /// that was sees nothing older.
    pub fn is_put(&mut self, part: Part, value: i64, by: Option<u32>, last: &impl Fn(u64) -> u64) {
        let meets = |s: &Sent| matches!(s.what, SentKind::Store { part: p, .. } if p.cell == part.cell && p.mask & part.mask != 0);
        let before: Vec<_> = self.sent.iter().filter(|(_, s)| meets(s)).map(|(n, _)| *n).collect();
        before.into_iter().for_each(|n| self.brings_to_all(n, last));
        for c in self.cores.iter_mut().filter(|c| c.came.contains_key(&part.cell)) {
            c.comes(0, part, part.put(0, value), None, 0);
        }
        if let Some(t) = by {
            let c = self.core(t);
            c.reads_from(part, c.now);
        }
    }

    /// Another process stored it: it comes to all at once, and a load may still take what was there before.
    pub fn stored_elsewhere(&mut self, part: Part, value: i64, last: &impl Fn(u64) -> u64) {
        if self.several {
            for c in self.cores.iter_mut() {
                c.comes(0, part, part.put(0, value), None, last(part.cell));
                c.elsewhere = c.now;
            }
        }
    }

    /// The same as if every store to these bytes that went out had stored this.
    pub fn init_bytes(&mut self, part: Part, value: i64, last: &impl Fn(u64) -> u64) {
        self.is_put(part, value, None, last);
        for c in self.cores.iter_mut().filter_map(|c| c.came.get_mut(&part.cell)).flatten() {
            c.cell = part.put(c.cell, value);
        }
    }

    /// A cell as this thread sees it now.
    pub fn seen(&self, t: u32, cell: u64) -> Option<u64> {
        self.cores.get(t)?.came.get(&cell)?.last().map(|c| c.cell)
    }

    /// Its threads did other things meanwhile: no barrier that has gone out is the one before what they stand before now.
    pub fn begins_anew(&mut self) {
        self.cores.iter_mut().for_each(|c| c.ahead = None);
    }

    /// All is everywhere, and all have seen it.
    pub fn settle(&mut self, last: &impl Fn(u64) -> u64) {
        self.propagate_all(last);
        self.tidies();
        debug_assert!(self.sent.is_empty(), "{:?}", self.sent);
        self.last_settled = self.next;
        for c in self.cores.iter_mut() {
            debug_assert!(c.put_off.is_empty());
            c.floor = c.now;
            c.came.clear();
            c.read.clear();
            c.locks.clear();
            c.noted.iter_mut().for_each(Vec::clear);
        }
    }
}

impl Core {
    fn number(&mut self) -> u64 {
        self.next += 1;
        self.next - 1
    }

    fn rise(&mut self, floor: Moment) {
        self.floor = self.floor.max(floor);
    }

    /// The latest moment at which it read some of these bytes.
    fn read(&self, part: Part) -> Moment {
        self.read.get(&part.cell).and_then(|r| part.bytes().map(|b| r[b]).max()).unwrap_or(0)
    }

    fn has_read(&mut self, part: Part, moment: Moment) {
        // Of a cell that nobody stored to there is nothing older.
        if self.came.contains_key(&part.cell) {
            self.reads_from(part, moment);
            self.note(part);
        }
    }

    fn reads_from(&mut self, part: Part, moment: Moment) {
        let r = self.read.get_or_default(part.cell);
        part.bytes().for_each(|b| r[b] = r[b].max(moment));
    }

    fn note(&mut self, part: Part) {
        if let Some(n) = self.noted.last_mut() {
            n.push(part);
        }
    }

    /// A store reaches it: these bytes of `value`, which has them at their place in the cell.
    fn comes(&mut self, number: Number, part: Part, value: u64, own: Option<Moment>, last: u64) {
        self.now += 1;
        let (floor, moment) = (self.floor, self.now);
        let first = || vec![Came { moment: 0, own: None, number: 0, mask: 0xff, cell: last }];
        let came = self.came.get_or_insert_with(part.cell, first);
        let before = came.last().expect("it has one").cell;
        if self.put_off.is_empty() {
            // No load looks further back than to the last before the floor. They are in the order of their moments.
            let mut covered = 0;
            for i in (0..came.partition_point(|c| c.moment <= floor)).rev() {
                let mask = came[i].mask;
                if mask & !covered == 0 {
                    came.remove(i);
                }
                covered |= mask;
            }
        }
        let bytes = (0..8).filter(|b| part.mask >> b & 1 != 0).fold(0u64, |all, b| all | 0xff << (8 * b));
        let cell = before & !bytes | value & bytes;
        came.push(Came { moment, own, number, mask: part.mask, cell });
    }

    /// Of a load of these bytes at a moment from the floor on: what it can read, the newest first. `read`: when some of
    /// them were read by a load before it.
    fn ways(&self, part: Part, floor: Moment, read: Moment, last: u64) -> Vec<Read> {
        let Some(came) = self.came.get(&part.cell) else {
            return vec![Read { value: part.cut(last), moment: floor, from: [0; 8] }];
        };
        // For each byte: the thread's own last store, if nothing newer was read; else the newest of what was read, or of
        // what came before it. A load takes its thread's own last store, which others see only later, or what had come by
        // then; and loads of one place don't go backwards. So this one is no earlier than when it could take the thread's
        // own store, or than what was read. Later it can always be.
        let last_of = |b: usize| {
            let mut to = came.iter().rev().filter(|c| c.mask >> b & 1 != 0);
            to.find(|c| c.own.is_some() || c.moment <= read).unwrap_or(&came[0])
        };
        let mut lasts = [&came[0]; 8];
        part.bytes().for_each(|b| lasts[b] = last_of(b));
        let first = part.bytes().map(|b| lasts[b].own.unwrap_or(lasts[b].moment)).fold(floor, Moment::max);
        // It takes the same until another store comes, or, if all is the thread's own, until one comes after that.
        let own_until = |b: usize| if lasts[b].own.is_some() { lasts[b].moment } else { 0 };
        let until = part.bytes().map(own_until).min().unwrap_or(0);
        let after = &came[came.partition_point(|c| c.moment <= first || c.moment < until)..];
        let moments = after.iter().filter(|c| c.mask & part.mask != 0).map(|c| c.moment);
        let mut out: Vec<Read> = vec![];
        for m in std::iter::once(first).chain(moments) {
            let (mut cell, mut from) = (0, [0; 8]);
            let come = &came[..came.partition_point(|c| c.moment <= m)];
            for b in part.bytes() {
                let own = Some(lasts[b]).filter(|c| c.own.is_some() && c.moment > m);
                let c = own.or_else(|| come.iter().rev().find(|c| c.mask >> b & 1 != 0)).unwrap_or(&came[0]);
                cell |= c.cell & 0xff << (8 * b);
                from[b] = c.moment;
            }
            // What it takes only gets newer from one to the next.
            if out.last().is_none_or(|r| r.from != from) {
                out.push(Read { value: part.cut(cell), moment: m, from });
            }
        }
        out.reverse();
        #[cfg(test)]
        if came.len() < 100 {
            assert_eq!(out, self.ways_plainly(part, floor, read, last));
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    impl Core {
        /// What [`Core::ways`] gives, by looking at every moment and every store that came: each load of the tests is held
        /// against it.
        pub(super) fn ways_plainly(&self, part: Part, floor: Moment, read: Moment, last: u64) -> Vec<Read> {
            let Some(came) = self.came.get(&part.cell) else {
                return vec![Read { value: part.cut(last), moment: floor, from: [0; 8] }];
            };
            // Between these nothing changes.
            let mut moments = vec![floor];
            moments.extend(
                came.iter().filter(|c| c.mask & part.mask != 0).flat_map(|c| [Some(c.moment), c.own]).flatten(),
            );
            moments.retain(|m| *m >= floor);
            moments.sort_unstable();
            moments.dedup();
            let to = |b: usize| came.iter().rev().filter(move |c| c.mask >> b & 1 != 0);
            let mut out: Vec<Read> = vec![];
            for m in moments {
                let (mut cell, mut from, mut can) = (0, [0; 8], true);
                for b in part.bytes() {
                    // Its own last store, which others see only later, or what had come by then.
                    let own = to(b).find(|c| c.own.is_some()).filter(|c| c.moment > m);
                    let c = own.or_else(|| to(b).find(|c| c.moment <= m)).unwrap_or(&came[0]);
                    can &= own.is_none_or(|c| c.own.is_some_and(|o| o <= m));
                    cell |= c.cell & 0xff << (8 * b);
                    from[b] = c.moment;
                }
                // Loads of one place don't go backwards.
                let newer = |c: &&Came| {
                    c.own.is_none()
                        && c.moment <= read
                        && part.bytes().any(|b| c.mask >> b & 1 != 0 && c.moment > from[b])
                };
                can &= m >= read || !came.iter().any(|c| newer(&c));
                if can && !out.iter().any(|r| r.from == from) {
                    out.push(Read { value: part.cut(cell), moment: m, from });
                }
            }
            out.reverse();
            out
        }
    }

    /// An instruction of a small program. Each names earlier ones, of its own thread, that its address or its value is
    /// from.
    #[derive(Clone, Copy, Debug)]
    enum Does {
        Load {
            at: u64,
            address: Option<usize>,
        },
        Store {
            at: u64,
            address: Option<usize>,
            value: i64,
            adds: Option<usize>,
            from: Option<usize>,
        },
        /// A `lwarx`, and the `stwcx.` that comes next: it stores whatever was there, or fails if it may.
        Pair {
            at: u64,
            address: Option<usize>,
            value: i64,
            fails: bool,
        },
        /// That was done with the last one.
        Done,
        Barrier(Barrier),
        Branch(usize),
        Isync,
    }

    type Code = Vec<Vec<Does>>;

    #[derive(Clone, PartialEq, Eq, Hash)]
    struct State {
        power: Power,
        cells: Vec<u64>,
        got: Vec<Vec<(i64, Known)>>,
        /// Of each thread, the latest moment that a branch waited for.
        branched: Vec<Moment>,
    }

    /// The name, the threads, how many places, and the outcomes.
    /// `armv7`: a branch on what a store-exclusive answers waits for nothing there, and the outcomes are those in which
    /// each of them stores.
    fn read(line: &str, armv7: bool) -> (&str, Code, usize, BTreeSet<String>) {
        let (program, outcomes) = line.split_once("||").unwrap();
        let mut parts = program.split('|');
        let (name, places) = parts.next().unwrap().split_once(' ').unwrap();
        let thread = |t: &str| {
            let all: Vec<Vec<_>> = t.split(';').map(|s| s.split(' ').collect()).collect();
            let does = |i: usize| {
                let w = &all[i];
                let n = |i: usize| w[i].parse::<i64>().unwrap();
                let of = |i: usize| usize::try_from(n(i)).ok();
                match w[0] {
                    "load" => Does::Load { at: n(1) as u64, address: of(2) },
                    "store" => Does::Store { at: n(1) as u64, address: of(2), value: n(3), adds: of(4), from: of(5) },
                    "reserve" => {
                        let value = all[i + 1][3].parse().unwrap();
                        Does::Pair { at: n(1) as u64, address: of(2), value, fails: !armv7 }
                    }
                    "condition" => Does::Done,
                    "sync" => Does::Barrier(Barrier::Full),
                    "lwsync" => Does::Barrier(Barrier::Light),
                    "stores" => Does::Barrier(Barrier::Stores),
                    "isync" => Does::Isync,
                    "branch" if armv7 && all[n(1) as usize][0] == "condition" => Does::Done,
                    "branch" => Does::Branch(of(1).unwrap()),
                    _ => panic!("{w:?}"),
                }
            };
            (0..all.len()).map(does).collect()
        };
        (name, parts.map(thread).collect(), places.parse().unwrap(), outcomes.split('|').map(String::from).collect())
    }

    /// Whether what reaches this thread from now on can matter to anyone: it reads or has barriers, or somebody's sync
    /// may wait for it.
    fn listens(code: &Code, s: &State, t: u32) -> bool {
        let done = |u: usize| s.got[u].len();
        let reads = |d: &Does| matches!(d, Does::Load { .. } | Does::Pair { .. } | Does::Barrier(_));
        let of_store = |l: &Deferred| matches!(l, Deferred::Store { .. });
        let own = code[t as usize][done(t as usize)..].iter().any(reads) || !s.power.put_off(t).iter().all(of_store);
        let ended = |u: usize| done(u) == code[u].len() && s.power.put_off(u as u32).is_empty();
        let sync =
            |u: usize| !ended(u) && code[u].iter().any(|d| matches!(d, Does::Barrier(Barrier::Full | Barrier::Stores)));
        own || (0..code.len()).any(sync) || (0..code.len()).all(ended)
    }

    /// Takes what makes no difference to what can follow out of a state: a program has far fewer of them then.
    fn forgets(code: &Code, s: &mut State) {
        for (t, code) in code.iter().enumerate() {
            let rest = &code[s.got[t].len()..];
            let Some(c) = s.power.cores.get_mut(t as u32) else { continue };
            let open = |cell: u64| c.put_off.iter().any(|l| matches!(l, Deferred::Load(o) if o.part.cell == cell));
            let reads = |cell: u64| {
                let there = |d: &Does| matches!(d, Does::Load { at, .. } | Does::Pair { at, .. } if *at == cell);
                open(cell) || rest.iter().any(there)
            };
            let used: Vec<_> = c.came.keys().copied().filter(|cell| reads(*cell)).collect();
            c.came.retain(|cell, _| used.contains(cell));
            c.read.retain(|cell, _| used.contains(cell));
            // What is made from which, later.
            let mut from = BTreeSet::new();
            for d in rest {
                match *d {
                    Does::Load { address, .. } | Does::Pair { address, .. } => from.extend(address),
                    Does::Store { address, from: f, .. } => from.extend(address.into_iter().chain(f)),
                    Does::Branch(on) => _ = from.insert(on),
                    _ => {}
                }
            }
            for (i, g) in s.got[t].iter_mut().enumerate() {
                if g.1.open().is_none() && !from.contains(&i) {
                    g.1 = Known::default();
                }
            }
            if !rest.iter().any(|d| matches!(d, Does::Isync)) {
                (s.branched[t], c.addresses) = (0, 0);
            }
            if used.is_empty() && !rest.iter().any(|d| matches!(d, Does::Load { .. } | Does::Pair { .. })) {
                (c.floor, c.now) = (0, 0);
            }
            // Of moments only their order matters, and none before the first at which a load can still look.
            let open = c.put_off.iter().filter_map(|l| if let Deferred::Load(o) = l { Some(o.floor) } else { None });
            let first = open.fold(c.floor, Moment::min);
            let mut all: Vec<_> = c.came.values().flatten().map(|c| c.moment).filter(|m| *m > first).collect();
            all.sort_unstable();
            let new = |m: Moment| all.partition_point(|a| *a <= m) as Moment;
            let anew = |k: &mut Known| {
                if k.open().is_none() {
                    *k = Known::at(new(k.moment()))
                }
            };
            for came in c.came.values_mut() {
                for c in came.iter_mut() {
                    c.moment = new(c.moment);
                    c.own = c.own.map(new);
                }
                // Of those that no load can tell apart the last counts.
                while came.len() > 1 && came[1].moment == 0 {
                    came.remove(0);
                }
            }
            c.read.values_mut().flatten().for_each(|m| *m = new(*m));
            c.read.retain(|_, r| *r != [0; 8]);
            for l in &mut c.put_off {
                match l {
                    Deferred::Load(o) => (o.floor, o.read) = (new(o.floor), new(o.read)),
                    Deferred::Store { known, address, .. } => {
                        anew(known);
                        anew(address);
                    }
                    _ => {}
                }
            }
            s.got[t].iter_mut().for_each(|g| anew(&mut g.1));
            (c.floor, c.now, c.addresses) = (new(c.floor), all.len() as Moment, new(c.addresses));
            s.branched[t] = new(s.branched[t]);
        }
    }

    /// All that can come next.
    fn next(code: &Code, s: &State) -> Vec<State> {
        let mut out = vec![];
        let last = |cell: u64| s.cells[cell as usize];
        let mut push = |mut o: State| {
            for (part, value) in o.power.settled() {
                let cell = &mut o.cells[part.cell as usize];
                *cell = part.put(*cell, value);
            }
            for (t, c) in (0..).zip(code).skip(1) {
                if o.got[t as usize].len() == c.len() && o.power.at_rest(t) && !o.power.has_ended(t) {
                    o.power.ends(t);
                }
            }
            for (part, value) in o.power.settled() {
                let cell = &mut o.cells[part.cell as usize];
                *cell = part.put(*cell, value);
            }
            forgets(code, &mut o);
            o.power.renumber();
            out.push(o);
        };
        // Where nothing is sent to a thread that doesn't listen any more, what would be decided by that has to be so.
        let orders: Vec<_> = s.power.later.keys().copied().collect();
        for (v, w) in orders.iter().flat_map(|v| orders.iter().map(|w| (*v, *w))) {
            let (one, other) = (&s.power.sent[&v], &s.power.sent[&w]);
            let open = v != w && one.what.over(&other.what) && !s.power.comes_later(v, w) && !s.power.comes_later(w, v);
            if open && !(listens(code, s, one.by) && listens(code, s, other.by)) {
                if let Some(later) = s.power.ordered(vec![(v, w)]) {
                    let mut o = s.clone();
                    o.power.later = later;
                    o.power.tidies();
                    push(o);
                }
            }
        }
        for (n, t) in s.power.can_reach() {
            if !listens(code, s, t) {
                continue;
            }
            let mut o = s.clone();
            o.power.propagate(n, t, &last);
            push(o);
        }
        for (t, c) in (0..).zip(code) {
            for n in 0..s.power.put_off(t).len() {
                for way in 0..s.power.late(t, n, last) {
                    let mut o = s.clone();
                    if let Some((number, value, known)) = o.power.done(t, n, way, &last) {
                        let is_it = |g: &(i64, Known)| g.1.open() == Some(number);
                        for (i, does) in c.iter().enumerate().take(s.got[t as usize].len()) {
                            if let Does::Store { value: v, adds, from: Some(from), .. } = does {
                                if is_it(&s.got[t as usize][*from]) {
                                    let made = Known::made(i as u64).open().unwrap();
                                    let v = if adds.is_some() { v + value } else { *v };
                                    o.power.number_comes(t, made, v, known);
                                }
                            }
                        }
                        o.got[t as usize].iter_mut().filter(|g| is_it(g)).for_each(|g| *g = (value, known));
                    }
                    push(o);
                }
            }
            let got = &s.got[t as usize];
            let Some(does) = c.get(got.len()) else { continue };
            let mut add = |answer: (i64, Known), f: &dyn Fn(&mut State)| {
                let mut o = s.clone();
                f(&mut o);
                o.got[t as usize].push(answer);
                push(o);
            };
            let nothing = (0, Known::default());
            let known = |of: Option<usize>| of.map_or(Known::default(), |i| got[i].1);
            match *does {
                Does::Done => add(nothing, &|_| {}),
                Does::Barrier(kind) => add(nothing, &|o| _ = o.power.barrier(t, kind, &last)),
                Does::Isync => add(nothing, &|o| o.power.stands(t, o.branched[t as usize])),
                Does::Branch(on) => {
                    // That on a stwcx. waits until it is done.
                    // Simple: until now, as it comes next.
                    let on = if matches!(c[on], Does::Done) {
                        s.power.now(t)
                    } else {
                        if got[on].1.open().is_some() {
                            continue;
                        }
                        got[on].1.moment()
                    };
                    add(nothing, &|o| o.branched[t as usize] = o.branched[t as usize].max(on));
                }
                Does::Load { address: a, .. } | Does::Store { address: a, .. } | Does::Pair { address: a, .. }
                    if known(a).open().is_some() => {}
                Does::Load { at, address } => {
                    let (part, a) = (Part::of(8 * at, 4), known(address));
                    for r in s.power.reads(t, part, a, false, last(at)) {
                        add((r.value, Known::at(r.moment)), &|o| o.power.load(t, part, a, r));
                    }
                    if s.power.can_leave_open(t) {
                        let mut o = s.clone();
                        let known = o.power.leave_open(t, part, a);
                        o.got[t as usize].push((0, known));
                        push(o);
                    }
                }
                Does::Store { at, address, value, adds, from } => {
                    let (part, a) = (Part::of(8 * at, 4), known(address));
                    let v = known(from);
                    let value = value + adds.map_or(0, |i| got[i].0);
                    let here = got.len() as u64;
                    let v = if v.open().is_some() { Known::made(here) } else { v };
                    if s.power.can_store(t, part, v, false) {
                        for all in [false, true] {
                            add(nothing, &|o| {
                                let n = o.power.store(t, part, value, v, a, &last);
                                if all {
                                    o.power.brings_to_all(n, &last);
                                }
                            });
                        }
                    }
                    add(nothing, &|o| o.power.put_off_store(t, part, a, value, v));
                }
                Does::Pair { at, address, value, fails } => {
                    let (part, a) = (Part::of(8 * at, 4), known(address));
                    for way in s.power.ways_to_swap(t, part, a, Known::default(), false, |_| true, fails, last(at)) {
                        let (Way::Stores(r) | Way::Fails(r)) = way;
                        add((r.value, Known::at(r.moment)), &|o| _ = o.power.swap(t, part, a, value, way, &last));
                    }
                }
            }
        }
        out
    }

    fn outcomes(code: &Code, places: usize, armv7: bool) -> (BTreeSet<String>, usize) {
        let mut power = if armv7 { Power::of_armv7() } else { Power::default() };
        (0..code.len() as u32).for_each(|t| power.begin(t, t));
        let first =
            State { power, cells: vec![0; places], got: vec![vec![]; code.len()], branched: vec![0; code.len()] };
        let (mut seen, mut to_do, mut out) = (HashSet::from([first.clone()]), vec![first], BTreeSet::new());
        while let Some(s) = to_do.pop() {
            let ended =
                (0..).zip(code).all(|(t, c)| s.got[t as usize].len() == c.len() && s.power.put_off(t).is_empty());
            if ended && s.power.is_calm() {
                let mut o = String::new();
                for (t, c) in code.iter().enumerate() {
                    for (i, does) in c.iter().enumerate() {
                        if matches!(does, Does::Load { .. } | Does::Pair { .. }) {
                            o += &format!("{t}:{i}={} ", s.got[t][i].0);
                        }
                    }
                }
                let last = (0..places).map(|p| format!("{p}={}", s.cells[p]));
                o += &last.collect::<Vec<_>>().join(" ");
                out.insert(o);
                continue;
            }
            let all = next(code, &s);
            assert!(!all.is_empty(), "stands still: {:#?}", s.power);
            for n in all {
                if seen.insert(n.clone()) {
                    to_do.push(n);
                }
            }
        }
        (out, seen.len())
    }

    fn compare(all: &str, armv7: bool) {
        let (mut wrong, mut states, mut said) = (0, 0, String::new());
        for line in all.lines() {
            let (name, code, places, expected) = read(line, armv7);
            let (ours, n) = outcomes(&code, places, armv7);
            states += n;
            if std::env::var("POWER_PROGRAMS").is_ok() {
                println!("{name}: {n} states");
            }
            if ours != expected {
                wrong += 1;
                if wrong <= 3 {
                    let more: Vec<_> = ours.difference(&expected).collect();
                    let less: Vec<_> = expected.difference(&ours).collect();
                    said += &format!("{name}: {line:.300}\ngives too: {more:?}\ndoesn't give: {less:?}\n");
                }
            }
        }
        assert_eq!(wrong, 0, "of {} programs, {states} states\n{said}", all.lines().count());
        println!("{} programs, {states} states", all.lines().count());
    }

    /// Some milliseconds; a minute if each asks after all that the threads have ever been sent.
    #[test]
    fn whether_a_pair_can_store_takes_no_longer_after_many_stores() {
        let (mut power, nothing, last) = (Power::default(), Known::default(), |_| 0);
        power.begin(0, 1);
        for i in 0..20_000 {
            let n = power.store(0, Part::of(8 * i, 4), 1, nothing, nothing, &last);
            power.brings_to_all(n, &last);
        }
        let begun = std::time::Instant::now();
        for i in 0..20_000 {
            let ways = power.ways_to_swap(1, Part::of(8 * i, 4), nothing, nothing, false, |v| v == 1, false, 0);
            assert!(matches!(ways[0], Way::Stores(_)));
        }
        assert!(begun.elapsed().as_secs() < 10, "{:?}", begun.elapsed());
    }

    /// The same for a load of a place that others have stored to again and again, and its own thread too, with no barrier.
    #[test]
    fn a_load_takes_no_longer_after_many_stores_to_its_place() {
        for by in [0, 1] {
            let (mut power, nothing, last) = (Power::default(), Known::default(), |_| 0);
            power.begin(0, 1);
            let mut rounds = |from: i64| {
                let begun = std::time::Instant::now();
                for i in from..from + 3_000 {
                    let n = power.store(by, Part::of(0, 4), i, nothing, nothing, &last);
                    power.brings_to_all(n, &last);
                    let ways = power.reads(1, Part::of(0, 4), nothing, false, 0);
                    assert_eq!(ways[0].value, i);
                    power.load(1, Part::of(0, 4), nothing, ways[0]);
                }
                begun.elapsed()
            };
            let first = rounds(1);
            (1..10).for_each(|n| _ = rounds(3_000 * n + 1));
            let later = rounds(30_001);
            println!("by {by}: {first:?}, then {later:?}");
            assert!(later.as_millis() < 5 * first.as_millis().max(20), "by {by}: {first:?}, then {later:?}");
        }
    }

    /// On ARMv8 a load passes one that was put off over some of the same bytes, and could leave it without a way. Here it waits for that.
    #[test]
    fn a_load_waits_for_one_before_it_that_has_some_of_its_bytes() {
        let (mut power, nothing, last) = (Power::default(), Known::default(), |_| 0);
        power.begin(0, 1);
        for at in [4, 0] {
            let n = power.store(0, Part::of(at, 4), 1, nothing, nothing, &last);
            power.brings_to_all(n, &last);
        }
        let (low, whole, high) = (Part::of(0, 4), Part::of(0, 8), Part::of(4, 4));
        let newest = power.reads(1, low, nothing, false, 0)[0];
        power.load(1, low, nothing, newest);
        assert_eq!(power.reads(1, high, nothing, false, 0).len(), 2);
        power.leave_open(1, whole, nothing);
        assert_eq!((power.reads(1, high, nothing, false, 0).len(), power.late(1, 0, last)), (0, 1));
    }

    /// Whether a program can end so.
    fn gives(program: &str, outcome: &str) -> bool {
        let line = format!("one 2|{program}||{outcome}");
        let (_, code, places, expected) = read(&line, false);
        outcomes(&code, places, false).0.is_superset(&expected)
    }

    #[test]
    fn a_barrier_of_stores_orders_its_threads_stores_and_nothing_else() {
        let (x, y) = ("store 0 -1 1 -1 -1", "store 1 -1 1 -1 -1");
        // Message passing: the second loads by an address that it read.
        let reads = "load 1 -1;load 0 0";
        assert!(gives(&format!("{x};{y}|{reads}"), "1:0=1 1:1=0 0=1 1=1"));
        assert!(!gives(&format!("{x};stores;{y}|{reads}"), "1:0=1 1:1=0 0=1 1=1"));
        // A load before it can still wait, and one behind it needn't.
        let waits = |a: &str, b: &str| format!("load 0 -1;{a}{y}|load 1 -1;{b}{x}");
        assert!(gives(&waits("stores;", "stores;"), "0:0=1 1:0=1 0=1 1=1"));
        assert!(!gives(&waits("sync;", "sync;"), "0:0=1 1:0=1 0=1 1=1"));
        assert!(gives(&format!("{x};stores;load 1 -1|{y};stores;load 0 -1"), "0:2=0 1:2=0 0=1 1=1"));
        assert!(!gives(&format!("{x};sync;load 1 -1|{y};sync;load 0 -1"), "0:2=0 1:2=0 0=1 1=1"));
        // Another's store that its thread has seen doesn't go before its own.
        let passes = |b: &str| format!("{x}|load 0 -1;{b};store 1 -1 1 -1 0|{reads}");
        assert!(gives(&passes("stores"), "1:0=1 2:0=1 2:1=0 0=1 1=1"));
        assert!(!gives(&passes("lwsync"), "1:0=1 2:0=1 2:1=0 0=1 1=1"));
    }

    /// In `power-programs.txt`, a line each: the name, how many places, the threads, the outcomes. They are what another
    /// program gave that was compared with herd7 and with what real machines gave: HotSpot's volatile accesses, and random
    /// ones. `POWER_PROGRAMS` can name a longer file.
    #[test]
    fn small_programs_have_all_the_outcomes_that_a_powers_model_gives_and_no_others() {
        match std::env::var("POWER_PROGRAMS") {
            Ok(f) => compare(&std::fs::read_to_string(f).unwrap(), false),
            Err(_) => compare(include_str!("../tests/power-programs.txt"), false),
        }
    }

    /// The same for ARM before version 8, in `armv7-programs.txt`: the outcomes are what herd7 gives with `arm.cat` (374 were compared; here are those that take the least time).
    /// `ARMV7_PROGRAMS` can name a longer file.
    #[test]
    fn small_programs_have_all_the_outcomes_that_a_model_of_armv7_gives_and_no_others() {
        match std::env::var("ARMV7_PROGRAMS") {
            Ok(f) => compare(&std::fs::read_to_string(f).unwrap(), true),
            Err(_) => compare(include_str!("../tests/armv7-programs.txt"), true),
        }
    }
}
