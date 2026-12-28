//! A process's memory: bytes by address, zero until written. Five backends behind one interface. A load or a store is
//! of 1, 2, 4 or 8 bytes at an address that is a multiple of that, and is never seen in part.

pub mod arm;
pub mod hotspot;
pub mod power;

use crate::guest::Request;
use crate::jvm::layout::Width;
use crate::memory::arm::{Arm, Atomic, Barrier, Done, Known, Later, Loads, Part as Bytes, Way};
use crate::memory::hotspot::{Code, Cpu, FullBarriers, Runs, Stays};
use crate::memory::power::Power;
use crate::os::mapped::Space;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Memory {
    /// What each byte holds: with the last backend, what was stored last.
    pub space: Space,
    backend: Backend,
    /// The processor's, while whoever drives has each load and store happen at once ([`Memory::in_order`]). It has seen all
    /// that was stored before, and is told of nothing but the threads that begin and end.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    aside: Option<Box<Backend>>,
}

/// How a load or a store is ordered with the thread's others.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Order {
    Plain,
    /// A load that later ones stay after, a store that earlier ones stay before.
    AcquireRelease,
    /// Java's volatile: that, and one order of all of them that everyone agrees on.
    Volatile,
}

/// How a compare-and-swap is ordered with the thread's others: Java's names for it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Swaps {
    Volatile,
    Acquire,
    Release,
    Plain,
    /// A volatile one in C2's code of which nobody takes what was there.
    Unused,
}

/// If the old number is there, puts the new.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Swap {
    pub at: u64,
    pub size: u8,
    pub old: i64,
    pub new: i64,
    pub order: Swaps,
    /// It may fail for no reason.
    pub weak: bool,
    /// Its result is what was there, without a sign; if not, 1 if it stored and 0 if it didn't.
    pub tells: bool,
    /// Of its address.
    pub address: Known,
    /// Of the new number.
    pub known: Known,
}

impl Swap {
    /// As a volatile one, of an address and a number that are known. Tells what was there.
    pub fn whole(at: u64, size: u8, old: i64, new: i64) -> Swap {
        let known = Known::default();
        Swap { at, size, old, new, order: Swaps::Volatile, weak: false, tells: true, address: known, known }
    }

    fn with(self, how: Atomic) -> arm::Swap {
        arm::Swap { old: self.old, new: self.new, known: self.known, how, tells: self.tells }
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Backend {
    /// Each load and store happens at once, for everyone.
    Plain,
    /// x86's: a store waits in its thread's buffer, first in first out, and reaches memory later (Intel SDM 3A 8.2.2).
    StoreBuffers(Vec<Vec<Waiting>>),
    /// A load may still see an older value than the last, unless something orders it after a newer one.
    Views(Views),
    /// A 64-bit ARM processor, with what HotSpot makes of Java's accesses for it: see `memory/arm.rs` and `memory/hotspot.rs`.
    Arm { arm: Arm, code: Codes },
    /// A POWER processor, with what HotSpot makes of Java's accesses for it: see `memory/power.rs` and `memory/hotspot.rs`.
    Power { power: Power, code: Codes },
}

/// A store in a store buffer.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Waiting {
    pub at: u64,
    pub size: u8,
    pub value: i64,
}

impl Waiting {
    fn overlaps(&self, at: u64, size: u8) -> bool {
        self.at < at + size as u64 && at < self.at + self.size as u64
    }
}

/// For each byte that was stored to, which store is the oldest that may still be seen: by its number among those to
/// the same cell, eight bytes at a multiple of eight. Bytes of a cell are each for themselves: having seen the last
/// store to one says nothing about its neighbour.
type View = BTreeMap<u64, [u32; 8]>;

/// Some neighbouring bytes of a cell: what one access is of.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
struct Part {
    cell: u64,
    from: usize,
    size: usize,
}

impl Part {
    fn of(at: u64, size: u8) -> Part {
        debug_assert!(matches!(size, 1 | 2 | 4 | 8) && at.is_multiple_of(size as u64), "{size} bytes at {at}");
        Part { cell: at / 8, from: at as usize % 8, size: size as usize }
    }

    fn bytes(self) -> std::ops::Range<usize> {
        self.from..self.from + self.size
    }

    /// A bit for each byte.
    fn mask(self) -> u8 {
        (((1u16 << self.size) - 1) << self.from) as u8
    }

    /// The newest store to any of these bytes that this view knows.
    fn newest(self, v: &View) -> u32 {
        v.get(&self.cell).map_or(0, |c| c[self.bytes()].iter().copied().max().unwrap_or(0))
    }

    /// Of the cell's value, these bytes, as a number without a sign.
    fn cut(self, cell: u64) -> i64 {
        (cell >> (8 * self.from) & low(self.size as u8)) as i64
    }

    /// The cell's value with this in these bytes.
    fn put(self, cell: u64, value: i64) -> u64 {
        let these = low(self.size as u8) << (8 * self.from);
        cell & !these | (value as u64) << (8 * self.from) & these
    }
}

/// All the bits that a number of so many bytes has.
fn low(size: u8) -> u64 {
    u64::MAX >> (64 - 8 * size as u32)
}

/// A model in the manner of C11's with views: a store adds to its word's history, and carries what whoever reads it
/// with acquire must have seen too. Weaker than x86, near to what ARM's processors do. What it leaves out, so that no
/// run here shows it though some processor may: a load that sees a store made after it in the order of the run (load
/// buffering), and two stores to one place taking another order than they were made in.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Views {
    /// JAM: as weak as Java's access modes, whatever a processor would do: only final fields are seen through a reference, and a
    /// compare-and-swap is as strong as its name says.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    jam: bool,
    /// A second thread has begun. Until then no history is kept: whoever comes later has seen it all.
    several: bool,
    /// By cell, those stored to since: the first is what was there before.
    history: BTreeMap<u64, Vec<Stored>>,
    threads: Vec<Seen>,
    /// Of each cell the bytes that were read or stored to as volatile, a bit for each.
    volatile: BTreeMap<u64, u8>,
    /// What the volatile accesses so far had before them, in the one order that all volatile accesses have (JLS
    /// 17.4.4), by cell and by which of its bytes they were of: the next store to any of these has it before it too.
    before: BTreeMap<u64, Vec<(u8, View)>>,
    /// How far threads had come with the volatile bytes at their volatile loads: a full fence has seen it.
    agreed: View,
    /// What was seen at the full fences: a thread at a fence has seen it all.
    fenced: View,
    /// What came before the full fences, in the order of the volatile accesses.
    before_fences: View,
    /// What was handed over with a lock, a thread's end and so on, by its key: what was seen, and what came before in
    /// the order of the volatile accesses, which locks and the like have a place in.
    #[serde(with = "pairs")]
    handed: BTreeMap<Key, (View, View)>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Stored {
    /// Which of the cell's bytes it was to.
    mask: u8,
    /// The whole cell after it: stores to a cell have one order, so whoever sees this one and none later sees this.
    cell: u64,
    carries: View,
    /// By Java's rules: what the thread had seen when it last ended a constructor. It counts for loads through what is stored.
    #[serde(default, skip_serializing_if = "View::is_empty")]
    frozen: View,
    /// Of a volatile store: the volatile stores up to it, itself too, in the order of the volatile accesses.
    before: View,
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Seen {
    view: View,
    /// The volatile stores that come before the thread's next volatile access, in the one order of them all; whether
    /// it has seen them or not.
    before: View,
    /// Carried by plain loads: counts after a fence.
    after_fence: View,
    /// What a plain store carries: what was seen at the last fence, and what comes before an acquiring load since then,
    /// as later stores stay behind such a load. That is the store it read, with what that carries; and for a volatile
    /// load also `at_volatile`.
    at_fence: View,
    /// What was seen at the last volatile store: it stays before later volatile loads, not before a plain access.
    at_volatile: View,
    /// Carried by the store a reference was read from: counts for loads through that reference, as processors keep
    /// a load after the one that gave its address. Simple: goes by the reference, not by the register it is in.
    through: BTreeMap<i64, View>,
    /// What was seen when it last ended a constructor.
    #[serde(default, skip_serializing_if = "View::is_empty")]
    frozen: View,
    /// What was seen when each initialization that isn't over began.
    remembered: Vec<View>,
}

/// What one thread leaves for another that comes after it.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub enum Key {
    Lock(u64),
    End(u32),
    Permit(u32),
    Interrupt(u32),
    Meeting(u32),
    /// What a completion port tells of what was begun with this address.
    Told(u64),
}

/// A map as a list of pairs: JSON has only texts for keys.
pub(crate) mod pairs {
    use super::{BTreeMap, Deserialize, Serialize};
    use serde::{Deserializer, Serializer};

    pub fn serialize<K: Serialize, V: Serialize, S: Serializer>(m: &BTreeMap<K, V>, s: S) -> Result<S::Ok, S::Error> {
        m.iter().collect::<Vec<_>>().serialize(s)
    }

    pub fn deserialize<'d, K, V, D>(d: D) -> Result<BTreeMap<K, V>, D::Error>
    where
        K: Deserialize<'d> + Ord,
        V: Deserialize<'d>,
        D: Deserializer<'d>,
    {
        Ok(Vec::deserialize(d)?.into_iter().collect())
    }
}

fn join(to: &mut View, from: &View) {
    for (a, i) in from {
        let t = to.entry(*a).or_default();
        t.iter_mut().zip(i).for_each(|(t, i)| *t = (*t).max(*i));
    }
}

impl Views {
    fn thread(&mut self, t: u32) -> &mut Seen {
        if self.threads.len() <= t as usize {
            self.threads.resize(t as usize + 1, Seen::default());
        }
        &mut self.threads[t as usize]
    }

    /// The oldest store to the cell after which the thread may still see these bytes.
    fn oldest(&self, t: u32, p: Part, order: Order, base: i64) -> u32 {
        let Some(s) = self.threads.get(t as usize) else { return 0 };
        let seen = p.newest(&s.view).max(s.through.get(&base).map_or(0, |v| p.newest(v)));
        if order == Order::Volatile {
            seen.max(p.newest(&s.before)).max(p.newest(&self.fenced))
        } else {
            seen
        }
    }

    /// The numbers of the stores after which the thread may see these bytes, the last first: each of them gives another
    /// value or at least another history.
    fn choices(&self, t: u32, p: Part, order: Order, base: i64) -> Vec<u32> {
        let Some(h) = self.history.get(&p.cell) else { return vec![0] };
        let oldest = self.oldest(t, p, order, base);
        let later = (oldest as usize + 1..h.len()).rev().filter(|i| h[*i].mask & p.mask() != 0);
        later.map(|i| i as u32).chain([oldest]).collect()
    }

    /// The thread's volatile stores, and those that it has seen, come before its volatile load of now.
    fn agree(&mut self, t: u32) {
        let view = &self.threads[t as usize].view;
        for (cell, mask) in &self.volatile {
            if let Some(seen) = view.get(cell) {
                let to = self.agreed.entry(*cell).or_default();
                for b in (0..8).filter(|b| mask >> b & 1 != 0) {
                    to[b] = to[b].max(seen[b]);
                }
            }
        }
    }

    fn fence(&mut self, t: u32) {
        self.load_fence(t);
        let s = &mut self.threads[t as usize];
        join(&mut s.view, &self.agreed);
        join(&mut s.view, &self.fenced);
        self.fenced.clone_from(&s.view);
        s.at_fence = s.view.clone();
        join(&mut s.before, &self.before_fences);
        self.before_fences.clone_from(&s.before);
    }

    fn load_fence(&mut self, t: u32) {
        let s = self.thread(t);
        let after = std::mem::take(&mut s.after_fence);
        join(&mut s.view, &after);
    }

    /// Of the cell's stores up to that one, the last to each of these bytes: what a load that sees it has read.
    fn sources(&self, p: Part, last: u32) -> [u32; 8] {
        let h = self.history.get(&p.cell).map_or(&[][..], |h| h);
        let mut out = [0; 8];
        for b in p.bytes() {
            out[b] = (1..=last).rev().find(|i| h[*i as usize].mask >> b & 1 != 0).unwrap_or(0);
        }
        out
    }

    /// `leads`: what it loads is a reference, and loads through that come after this one.
    fn load(&mut self, t: u32, p: Part, order: Order, base: i64, older: usize, leads: bool) -> Option<i64> {
        let last = self.choices(t, p, order, base)[older];
        let sources = self.sources(p, last);
        let value = self.history.get(&p.cell).map(|h| p.cut(h[last as usize].cell));
        let mut carries = View::new();
        for (n, b) in p.bytes().enumerate() {
            if sources[b] > 0 && !sources[p.from..p.from + n].contains(&sources[b]) {
                join(&mut carries, &self.history[&p.cell][sources[b] as usize].carries);
            }
        }
        let follows = if self.jam {
            let store = self.history.get(&p.cell).map(|h| &h[sources[p.from] as usize].frozen);
            store.cloned().unwrap_or_default()
        } else if order == Order::Plain {
            carries.clone()
        } else {
            View::new()
        };
        if let Some(v) = value {
            let s = self.thread(t);
            let seen = s.view.entry(p.cell).or_default();
            p.bytes().for_each(|b| seen[b] = seen[b].max(sources[b]));
            if order == Order::Plain {
                join(&mut s.after_fence, &carries);
            } else {
                join(&mut s.view, &carries);
                let read = s.at_fence.entry(p.cell).or_default();
                p.bytes().for_each(|b| read[b] = read[b].max(sources[b]));
                join(&mut s.at_fence, &carries);
            }
            // What comes through the first reference comes through one that is read by it, too.
            if let Some(more) = s.through.get(&base).filter(|_| leads && v != 0 && v != base).cloned() {
                join(s.through.entry(v).or_default(), &more);
            }
            if leads && v != 0 && !follows.is_empty() {
                join(s.through.entry(v).or_default(), &follows);
            }
        }
        if order == Order::Volatile && self.several {
            let s = self.thread(t);
            let stored = std::mem::take(&mut s.at_volatile);
            join(&mut s.at_fence, &stored);
            self.ordered_load(t, p, last, sources);
            *self.volatile.entry(p.cell).or_default() |= p.mask();
            self.agree(t);
        }
        value
    }

    /// A volatile load saw the cell as it was after its store number `last`. In the order of the volatile accesses it
    /// comes after what it read, and before all later stores to these bytes: so also before whatever comes after those,
    /// some of which has been done.
    fn ordered_load(&mut self, t: u32, p: Part, last: u32, sources: [u32; 8]) {
        let mut before = std::mem::take(&mut self.thread(t).before);
        let stores = self.history.get(&p.cell).map_or(&[][..], |h| h);
        // The volatile stores to a byte are in that order too: the last has the others before it.
        for b in p.bytes() {
            let mut to_it = (1..=sources[b]).rev().map(|i| &stores[i as usize]).filter(|s| s.mask >> b & 1 != 0);
            if let Some(s) = to_it.find(|s| !s.before.is_empty()) {
                join(&mut before, &s.before);
            }
        }
        if stores.iter().skip(last as usize + 1).any(|s| s.mask & p.mask() != 0) {
            let views = self.threads.iter_mut().map(|s| &mut s.before);
            let views = views.chain(self.history.values_mut().flatten().map(|s| &mut s.before));
            let views = views.chain(self.before.values_mut().flatten().map(|b| &mut b.1));
            for v in views.chain(self.handed.values_mut().map(|h| &mut h.1)).chain([&mut self.before_fences]) {
                if p.newest(v) > last {
                    join(v, &before);
                }
            }
        }
        if !before.is_empty() {
            join(self.before_part(p), &before);
        }
        self.threads[t as usize].before = before;
    }

    fn before_part(&mut self, p: Part) -> &mut View {
        let all = self.before.entry(p.cell).or_default();
        let i = all.iter().position(|b| b.0 == p.mask()).unwrap_or_else(|| {
            all.push((p.mask(), View::new()));
            all.len() - 1
        });
        &mut all[i].1
    }

    /// Another process stored it: who sees it knows nothing more by that.
    fn stored_elsewhere(&mut self, p: Part, was: u64, value: i64) {
        if self.several {
            let one =
                |mask, cell| Stored { mask, cell, carries: View::new(), frozen: View::new(), before: View::new() };
            self.history.entry(p.cell).or_insert_with(|| vec![one(0xff, was)]).push(one(p.mask(), p.put(was, value)));
        }
    }

    /// All stores to these bytes till now are as if they had stored this.
    fn had_always(&mut self, p: Part, value: i64) {
        for s in self.history.get_mut(&p.cell).into_iter().flatten() {
            s.cell = p.put(s.cell, value);
        }
    }

    /// The cell was this before.
    fn store(&mut self, t: u32, p: Part, was: u64, value: i64, order: Order) {
        if !self.several {
            return;
        }
        if order == Order::Volatile {
            *self.volatile.entry(p.cell).or_default() |= p.mask();
        }
        let h = self.history.entry(p.cell).or_insert_with(|| {
            vec![Stored { mask: 0xff, cell: was, carries: View::new(), frozen: View::new(), before: View::new() }]
        });
        let at = h.len();
        h.push(Stored {
            mask: p.mask(),
            cell: p.put(was, value),
            carries: View::new(),
            frozen: View::new(),
            before: View::new(),
        });
        let s = self.thread(t);
        let seen = s.view.entry(p.cell).or_default();
        p.bytes().for_each(|b| seen[b] = at as u32);
        let carries = if order == Order::Plain { s.at_fence.clone() } else { s.view.clone() };
        let frozen = s.frozen.clone();
        let stored = &mut self.history.get_mut(&p.cell).expect("made above")[at];
        (stored.carries, stored.frozen) = (carries, frozen);
        if order == Order::Volatile {
            let mut before = std::mem::take(&mut self.thread(t).before);
            for (mask, b) in self.before.get(&p.cell).into_iter().flatten() {
                if mask & p.mask() != 0 {
                    join(&mut before, b);
                }
            }
            let own = before.entry(p.cell).or_default();
            p.bytes().for_each(|b| own[b] = at as u32);
            self.before_part(p).clone_from(&before);
            self.history.get_mut(&p.cell).expect("made above")[at].before.clone_from(&before);
            let s = &mut self.threads[t as usize];
            s.before = before;
            s.at_volatile.clone_from(&s.view);
        }
    }
}

fn number(space: &Space, a: u64, size: u8) -> i64 {
    // Each length by itself: to gather the bytes one by one would make the processor wait for its own stores.
    let there = space.from(a);
    match size {
        1 => there.first_chunk().map(|b| u8::from_le_bytes(*b) as i64),
        2 => there.first_chunk().map(|b| u16::from_le_bytes(*b) as i64),
        4 => there.first_chunk().map(|b| u32::from_le_bytes(*b) as i64),
        _ => there.first_chunk().map(|b| i64::from_le_bytes(*b)),
    }
    .unwrap_or_else(|| (0..size as usize).filter_map(|i| Some((*there.get(i)? as i64) << (8 * i))).sum())
}

/// A barrier that Java's code asks for by itself.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Fences {
    Full,
    Loads,
    Stores(Stays),
}

impl Fences {
    fn on_power(self, code: Code) -> Option<Barrier> {
        match self {
            Fences::Full => Some(Barrier::Full),
            Fences::Loads => code.fence_on_power(None),
            Fences::Stores(stays) => code.fence_on_power(Some(stays)),
        }
    }
}

/// An access as HotSpot makes it for POWER.
struct OnPower {
    at: u64,
    part: Bytes,
    address: Known,
    made: hotspot::OnPower,
    what: Access,
}

enum Access {
    Load,
    Store { value: i64, known: Known },
    Swap(Swap),
}

/// A way in which it can go.
#[derive(Clone, Copy)]
enum Goes {
    /// Only the barrier before it goes out, and the thread stays where it is.
    Barrier,
    Load(power::Read),
    /// All have it at once, or the others hear of it later.
    Store {
        all: bool,
    },
    Swap {
        way: power::Way,
        all: bool,
    },
}

impl OnPower {
    fn load(at: u64, size: u8, made: hotspot::OnPower) -> OnPower {
        OnPower { at, part: Bytes::of(at, size), address: Known::default(), made, what: Access::Load }
    }

    fn store(at: u64, size: u8, value: i64, made: hotspot::OnPower, address: Known, known: Known) -> OnPower {
        OnPower { at, part: Bytes::of(at, size), address, made, what: Access::Store { value, known } }
    }

    fn swap(s: &Swap, code: Code) -> OnPower {
        let weak = s.weak && code.has_weak_swaps_on_power();
        let (part, what) = (Bytes::of(s.at, s.size), Access::Swap(Swap { weak, ..*s }));
        OnPower { at: s.at, part, address: s.address, made: code.swap_on_power(s.order), what }
    }

    fn of(r: &Request, code: Code) -> Option<OnPower> {
        Some(match *r {
            Request::Load { at, size, order, address, .. } => {
                OnPower { address, ..OnPower::load(at, size, code.load_on_power(order)) }
            }
            Request::Store { at, size, value, order, address, known } => {
                OnPower::store(at, size, value, code.store_on_power(order), address, known)
            }
            Request::Swap(ref s) => OnPower::swap(s, code),
            _ => return None,
        })
    }

    /// The ways to do it, if the barrier before it has gone out or comes with it.
    fn ways(&self, power: &Power, thread: u32, behind: bool, last: u64) -> Vec<Goes> {
        // Whoever goes alone makes a difference only where there are others.
        let alone = power.is_seen_by_others();
        match &self.what {
            Access::Load => {
                let reads = power.reads(thread, self.part, self.address, behind, last);
                reads.into_iter().map(Goes::Load).collect()
            }
            Access::Store { known, .. } if !power.can_store(thread, self.part, *known, behind) => vec![],
            Access::Store { .. } if alone => vec![Goes::Store { all: true }, Goes::Store { all: false }],
            Access::Store { .. } => vec![Goes::Store { all: true }],
            Access::Swap(s) => {
                let old = self.part.cut(self.part.put(0, s.old));
                let ways =
                    power.ways_to_swap(thread, self.part, self.address, s.known, behind, |v| v == old, s.weak, last);
                let stores = |w: &power::Way| alone && matches!(w, power::Way::Stores(_));
                let late: Vec<_> = ways.iter().copied().filter(stores).collect();
                let at_once = ways.into_iter().map(|way| Goes::Swap { way, all: true });
                at_once.chain(late.into_iter().map(|way| Goes::Swap { way, all: false })).collect()
            }
        }
    }
}

/// What makes the code: one for all threads, or what each has.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Codes {
    all: Code,
    /// Of each thread, what runs the method that it is in. None: the same for all.
    by_thread: Option<Vec<Runs>>,
}

impl Codes {
    fn of(&self, thread: u32) -> Code {
        let own = self.by_thread.as_ref().and_then(|b| b.get(thread as usize));
        Code { runs: own.copied().unwrap_or(self.all.runs), ..self.all }
    }
}

impl Memory {
    pub fn plain() -> Memory {
        Memory { space: Space::default(), backend: Backend::Plain, aside: None }
    }

    pub fn x86() -> Memory {
        Memory { space: Space::default(), backend: Backend::StoreBuffers(Vec::new()), aside: None }
    }

    pub fn views() -> Memory {
        Memory { space: Space::default(), backend: Backend::Views(Views::default()), aside: None }
    }

    pub fn arm(runs: Runs) -> Memory {
        Memory::arm_with(runs, Cpu::default())
    }

    pub fn arm_with(runs: Runs, cpu: Cpu) -> Memory {
        Memory {
            space: Space::default(),
            backend: Backend::Arm {
                arm: Arm::default(),
                code: Codes { all: Code { runs, jdk: 21, cpu, bare: false }, by_thread: None },
            },
            aside: None,
        }
    }

    /// The processor's, also while it is set aside.
    fn own(&self) -> &Backend {
        self.aside.as_deref().unwrap_or(&self.backend)
    }

    fn own_mut(&mut self) -> &mut Backend {
        self.aside.as_deref_mut().unwrap_or(&mut self.backend)
    }

    /// From now on each load and store happens at once, for everyone, as if there were one processor; or again as the
    /// processor does it. Each of them allows the one order that there is then, and leaves out all others.
    ///
    /// It takes a memory that was settled, and gives one. So neither side knows anything of the other's time.
    pub(crate) fn in_order(&mut self, on: bool) {
        debug_assert!(self.put_off(0).is_empty(), "it wasn't settled");
        match (on, self.aside.take()) {
            (true, None) => self.aside = Some(Box::new(std::mem::replace(&mut self.backend, Backend::Plain))),
            (true, aside) => self.aside = aside,
            (false, None) => {}
            (false, Some(own)) => {
                self.backend = *own;
                self.settle();
                if let Backend::Power { power, .. } = &mut self.backend {
                    power.begins_anew();
                }
            }
        }
    }

    pub fn is_in_order(&self) -> bool {
        self.aside.is_some()
    }

    /// What a JVM of this version makes for the processor.
    pub fn for_jdk(&mut self, version: u32) {
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            code.all.jdk = version;
            code.all.bare = version >= 25;
        }
    }

    /// Whether the interpreter of 32-bit ARM leaves out the barrier for final fields.
    pub fn has_bare_final_fields(&mut self, bare: bool) {
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            code.all.bare = bare;
        }
    }

    /// The JVM is one for 32 bits: on ARM that is another port of HotSpot, with other barriers. No for a processor that
    /// has none.
    pub fn runs_32_bits(&mut self) -> bool {
        self.space.has_32_bits();
        match self.own_mut() {
            Backend::Arm { code, .. } => code.all.cpu = Cpu::Narrow,
            Backend::Power { code, .. } => return code.all.cpu == Cpu::Narrow,
            _ => {}
        }
        true
    }

    /// Whether the processor has 32 bits and no more.
    pub fn is_of_32_bits(&self) -> bool {
        matches!(self.own(), Backend::Power { code, .. } if code.all.cpu == Cpu::Narrow)
    }

    /// What C2 does about full barriers.
    pub fn full_barriers(&self) -> FullBarriers {
        match self.own() {
            Backend::StoreBuffers(_) => FullBarriers::Last,
            Backend::Arm { code, .. } | Backend::Power { code, .. } if code.all.cpu == Cpu::Narrow => {
                FullBarriers::Last
            }
            Backend::Power { .. } => FullBarriers::BeforeLoads,
            _ => FullBarriers::All,
        }
    }

    /// Whether it asks what each thread runs.
    pub fn is_mixed(&self) -> bool {
        matches!(self.own(), Backend::Arm { code, .. } | Backend::Power { code, .. } if code.by_thread.is_some())
    }

    /// What this thread runs from now on.
    pub fn runs(&mut self, thread: u32, runs: Runs) {
        if let Backend::Arm { code, .. } | Backend::Power { code, .. } = self.own_mut() {
            let Codes { all, by_thread: Some(by) } = code else { return };
            if by.len() <= thread as usize {
                by.resize(thread as usize + 1, all.runs);
            }
            by[thread as usize] = runs;
        }
    }

    /// Of the machine that it is in, by the name that Java has for it.
    pub fn architecture(&self, width: Width) -> &'static str {
        match (self.own(), width) {
            (Backend::Arm { .. }, Width::Bits64) => "aarch64",
            (Backend::Arm { .. }, Width::Bits32) => "arm",
            _ if self.is_of_32_bits() => "arm",
            (Backend::Power { .. }, _) => "ppc64le",
            (_, Width::Bits64) => "amd64",
            (_, Width::Bits32) => "i386",
        }
    }

    /// What Java's access modes allow, whatever the processor.
    pub fn jam() -> Memory {
        let views = Views { jam: true, ..Views::default() };
        Memory { space: Space::default(), backend: Backend::Views(views), aside: None }
    }

    pub fn named(name: &str) -> Option<Memory> {
        match name {
            "plain" => Some(Memory::plain()),
            "x86" => Some(Memory::x86()),
            "views" => Some(Memory::views()),
            "jam" => Some(Memory::jam()),
            _ => {
                let mixed = name.strip_suffix("-mixed");
                let (cpu, runs) = match mixed.or(name.strip_suffix("-interpreted")) {
                    Some(cpu) => (cpu, Runs::Interpreter),
                    None => (name, Runs::Compiled),
                };
                let cpu = match cpu {
                    "power" | "armv7" => {
                        let cpu = if cpu == "armv7" { Cpu::Narrow } else { Cpu::default() };
                        let all = Code { runs, jdk: 21, cpu, bare: false };
                        let code = Codes { all, by_thread: mixed.map(|_| vec![]) };
                        let power = if cpu == Cpu::Narrow { Power::of_armv7() } else { Power::default() };
                        let backend = Backend::Power { power, code };
                        return Some(Memory { space: Space::default(), backend, aside: None });
                    }
                    "arm" => Cpu::Atomics,
                    "arm-8.0" => Cpu::Pairs,
                    "arm-neoverse" => Cpu::Neoverse,
                    _ => return None,
                };
                let mut memory = Memory::arm_with(runs, cpu);
                if let (Backend::Arm { code, .. }, Some(_)) = (&mut memory.backend, mixed) {
                    code.by_thread = Some(vec![]);
                }
                Some(memory)
            }
        }
    }

    /// What is in memory itself, whatever waits in a buffer; a number without a sign.
    pub fn at(&self, a: u64, size: u8) -> i64 {
        number(&self.space, a, size)
    }

    fn put(&mut self, a: u64, size: u8, v: i64) {
        match size {
            1 => self.space.put(a, &(v as u8).to_le_bytes()),
            2 => self.space.put(a, &(v as u16).to_le_bytes()),
            4 => self.space.put(a, &(v as u32).to_le_bytes()),
            _ => self.space.put(a, &v.to_le_bytes()),
        }
    }

    /// The kernel stores by itself what a thread began to read. Who takes the key has seen it, and whoever hears of it from
    /// that one.
    pub fn arrives(&mut self, at: u64, bytes: &[u8], key: Key) {
        if let Backend::Views(v) = &mut self.backend {
            for (a, b) in (at..).zip(bytes) {
                let (part, was) = (Part::of(a, 1), number(&self.space, a / 8 * 8, 8) as u64);
                v.stored_elsewhere(part, was, *b as i64);
                self.space.put(a, &[*b]);
                if let Some(h) = v.history.get(&part.cell) {
                    let seen = v.handed.entry(key).or_default().0.entry(part.cell).or_default();
                    part.bytes().for_each(|b| seen[b] = h.len() as u32 - 1);
                }
            }
        }
        self.all_have(None, at, bytes);
        self.space.put(at, bytes);
    }

    /// The kernel changes a file that is mapped here, for a thread of this process or for another process.
    pub(crate) fn kernel_stores(&mut self, thread: Option<u32>, at: u64, bytes: &[u8]) {
        self.stores_at_once(thread, at, bytes, Space::put_by_kernel);
    }

    /// Whoever looks at the world from outside puts these there, for all threads at once: no load gives what was there before.
    pub(crate) fn debugger_stores(&mut self, at: u64, bytes: &[u8]) {
        for (a, b) in (at..).zip(bytes) {
            let (part, value) = (Bytes::of(a, 1), *b as i64);
            match &mut self.backend {
                Backend::Views(v) => v.had_always(Part::of(a, 1), value),
                Backend::Arm { arm, .. } => arm.had_always(part, value),
                Backend::Power { power, .. } => {
                    power.had_always(part, value, &|cell| number(&self.space, 8 * cell, 8) as u64)
                }
                _ => {}
            }
            self.space.put(a, &[*b]);
        }
    }

    /// The thread stores all of these in one step, and in memory at once: whoever loads them later sees all.
    pub(crate) fn thread_stores(&mut self, thread: u32, at: u64, bytes: &[u8]) {
        self.stores_at_once(Some(thread), at, bytes, Space::put);
    }

    fn stores_at_once(&mut self, thread: Option<u32>, at: u64, bytes: &[u8], put: fn(&mut Space, u64, &[u8])) {
        if let Backend::Views(v) = &mut self.backend {
            for (a, b) in (at..).zip(bytes) {
                let was = number(&self.space, a / 8 * 8, 8) as u64;
                match thread {
                    Some(t) => v.store(t, Part::of(a, 1), was, *b as i64, Order::Plain),
                    None => v.stored_elsewhere(Part::of(a, 1), was, *b as i64),
                }
                put(&mut self.space, a, &[*b]);
            }
        }
        self.all_have(thread, at, bytes);
        put(&mut self.space, at, bytes);
    }

    /// The kernel puts these there, by a call of this thread. Simple: on ARM and POWER every thread has them then.
    fn all_have(&mut self, by: Option<u32>, at: u64, bytes: &[u8]) {
        for (a, b) in (at..).zip(bytes) {
            let part = Bytes::of(a, 1);
            match &mut self.backend {
                Backend::Arm { arm, .. } => arm.is_put(part, *b as i64, by),
                Backend::Power { power, .. } => {
                    power.is_put(part, *b as i64, by, &|cell| number(&self.space, 8 * cell, 8) as u64)
                }
                _ => return,
            }
        }
    }

    /// The thread's stores that haven't reached memory, oldest first.
    pub fn waiting(&self, thread: u32) -> &[Waiting] {
        match &self.backend {
            Backend::StoreBuffers(b) => b.get(thread as usize).map_or(&[], |b| b),
            _ => &[],
        }
    }

    /// The newest of the thread's waiting stores to any of these bytes.
    fn newest(&self, thread: u32, a: u64, size: u8) -> Option<&Waiting> {
        self.waiting(thread).iter().rev().find(|w| w.overlaps(a, size))
    }

    /// Can the thread load this now? Not if a waiting store has only a part of it: the processor then waits until that
    /// has reached memory (Intel's optimization manual on store forwarding).
    pub fn whole(&self, thread: u32, a: u64, size: u8) -> bool {
        let within = |w: &Waiting| w.at <= a && a + size as u64 <= w.at + w.size as u64;
        self.newest(thread, a, size).is_none_or(within)
    }

    /// How many older values than the last a load may see.
    pub fn older(&self, thread: u32, a: u64, size: u8, order: Order, base: i64) -> usize {
        match &self.backend {
            Backend::Views(v) => v.choices(thread, Part::of(a, size), order, base).len() - 1,
            _ => 0,
        }
    }

    /// A number without a sign, as the thread sees it: its own waiting stores first; and so many stores older than the
    /// last. The base is the reference that the address was made from, or 0; `leads`: what it loads is one.
    #[allow(clippy::too_many_arguments)]
    pub fn load(&mut self, thread: u32, a: u64, size: u8, order: Order, base: i64, leads: bool, older: usize) -> i64 {
        let last = self.seen(thread, a, size);
        match &mut self.backend {
            Backend::Views(v) => v.load(thread, Part::of(a, size), order, base, older, leads).unwrap_or(last),
            _ => last,
        }
    }

    /// The newest that the thread can see, changing nothing: what the kernel reads for it.
    pub fn seen(&self, thread: u32, a: u64, size: u8) -> i64 {
        if let Backend::Power { power, .. } = &self.backend {
            if let Some(cell) = power.seen(thread, a / 8) {
                return Bytes::of(a, size).cut(cell);
            }
        }
        match self.newest(thread, a, size) {
            Some(w) => ((w.value as u64) >> (8 * a.saturating_sub(w.at)) & low(size)) as i64,
            None => self.at(a, size),
        }
    }

    pub fn store(&mut self, thread: u32, a: u64, size: u8, value: i64, order: Order) {
        let was = self.at(a / 8 * 8, 8) as u64;
        match &mut self.backend {
            Backend::Plain => {}
            Backend::Arm { .. } | Backend::Power { .. } => unreachable!("they have `write`"),
            Backend::StoreBuffers(b) => {
                let t = thread as usize;
                if b.len() <= t {
                    b.resize(t + 1, Vec::new());
                }
                b[t].push(Waiting { at: a, size, value });
                return;
            }
            Backend::Views(views) => views.store(thread, Part::of(a, size), was, value, order),
        }
        self.put(a, size, value);
    }

    /// Compare and swap, in one step, on the last value, and as volatile. Gives what was there.
    pub fn swap(&mut self, thread: u32, a: u64, size: u8, old: i64, new: i64) -> i64 {
        self.swap_as(thread, (a, size), old, new, (Order::Volatile, Order::Volatile))
    }

    /// Its load and its store are ordered so.
    fn swap_as(&mut self, thread: u32, (a, size): (u64, u8), old: i64, new: i64, order: (Order, Order)) -> i64 {
        // The thread's buffer is empty: it waited for that.
        let was = self.load(thread, a, size, order.0, 0, false, 0);
        if was as u64 != old as u64 & low(size) {
            return was;
        }
        let p = Part::of(a, size);
        let cell = self.at(8 * p.cell, 8) as u64;
        if let Backend::Views(v) = &mut self.backend {
            v.store(thread, p, cell, new, order.1);
            v.thread(thread);
            if order.1 == Order::Volatile {
                v.agree(thread);
            }
        }
        self.put(a, size, new);
        was
    }

    /// Bytes that no other thread has the address of yet.
    pub fn fill(&mut self, at: u64, bytes: &[u8]) {
        self.space.put(at, bytes);
    }

    /// How many ways there are for a barrier, this one or the full one: on POWER a `sync` may take its time.
    pub fn ways_to_fence(&self, thread: u32, kind: Fences) -> usize {
        match &self.backend {
            Backend::Power { power, code }
                if matches!(kind.on_power(code.of(thread)), Some(Barrier::Full | Barrier::Stores)) =>
            {
                let splits = power.can_go_on(thread) && !power.is_calm();
                1 + splits as usize
            }
            _ => 1,
        }
    }

    pub fn fences(&mut self, thread: u32, kind: Fences, way: usize) {
        if let Backend::Power { power, code } = &mut self.backend {
            let last = |cell| number(&self.space, 8 * cell, 8) as u64;
            if let Some(kind) = kind.on_power(code.of(thread)) {
                // Nobody waits for a light one: it goes on its way like a store.
                let n = power.barrier(thread, kind, &last);
                if let (Some(n), true) = (n, kind != Barrier::Light && way == 0) {
                    power.brings_to_all(n, &last);
                }
            }
            return self.settles();
        }
        match kind {
            Fences::Full => self.fence(thread),
            Fences::Loads => self.load_fence(thread),
            Fences::Stores(stays) => self.store_fence(thread, stays),
        }
    }

    /// Stores that all threads have on POWER are in memory.
    fn settles(&mut self) {
        let Backend::Power { power, .. } = &mut self.backend else { return };
        for (part, value) in power.settled() {
            self.put(part.at(), part.size(), value);
        }
    }

    pub fn fence(&mut self, thread: u32) {
        match &mut self.backend {
            Backend::Views(v) => v.fence(thread),
            Backend::Arm { arm, .. } => arm.barrier(thread, Barrier::Full),
            _ => {}
        }
    }

    /// Earlier loads stay before whatever comes later.
    pub fn load_fence(&mut self, thread: u32) {
        match &mut self.backend {
            Backend::Views(v) => v.load_fence(thread),
            Backend::Arm { arm, code } => arm.barrier(thread, code.of(thread).load_fence()),
            _ => {}
        }
    }

    /// Earlier stores stay before later ones, and maybe loads. Simple: with views they always do.
    pub fn store_fence(&mut self, thread: u32, stays: Stays) {
        match &mut self.backend {
            Backend::Views(v) => v.store_fence(thread, stays),
            Backend::Arm { arm, code } => {
                code.of(thread).store_fence(stays).iter().for_each(|b| arm.barrier(thread, *b));
            }
            _ => {}
        }
    }

    /// What the thread has seen is seen by whoever takes this key later.
    pub fn hand(&mut self, thread: u32, key: Key) {
        if let Backend::Arm { arm, .. } = &mut self.backend {
            arm.has_let_go(thread);
        }
        if let (Backend::Power { power, .. }, Key::End(_)) = (self.own_mut(), key) {
            power.ends(thread);
            self.settles();
        }
        if let Backend::Views(v) = &mut self.backend {
            let (seen, before) = (v.thread(thread).view.clone(), v.thread(thread).before.clone());
            let handed = v.handed.entry(key).or_default();
            join(&mut handed.0, &seen);
            join(&mut handed.1, &before);
        }
    }

    /// The one makes the other stand still for a moment: each has seen from here on what the other had.
    pub fn meet(&mut self, one: u32, other: u32) {
        for (from, to) in [(one, other), (other, one)] {
            self.hand(from, Key::Meeting(from));
            self.take(to, Key::Meeting(from));
        }
    }

    pub fn take(&mut self, thread: u32, key: Key) {
        // Whoever takes something does it by an atomic instruction.
        if let Backend::Arm { arm, .. } = &mut self.backend {
            arm.sees_all(thread);
        }
        // All that is told so had reached everyone before.
        if let Backend::Power { power, .. } = &mut self.backend {
            power.sees_all(thread);
        }
        if let Backend::Views(v) = &mut self.backend {
            let handed = v.handed.get(&key).cloned().unwrap_or_default();
            join(&mut v.thread(thread).view, &handed.0);
            join(&mut v.thread(thread).before, &handed.1);
        }
    }

    /// It takes that, and nobody else will.
    pub fn take_last(&mut self, thread: u32, key: Key) {
        self.take(thread, key);
        if let Backend::Views(v) = &mut self.backend {
            v.handed.remove(&key);
        }
    }

    pub fn remember(&mut self, thread: u32) {
        if let Backend::Arm { arm, .. } = self.own_mut() {
            arm.notes(thread);
        }
        if let Backend::Power { power, .. } = self.own_mut() {
            power.notes(thread);
        }
        if let Backend::Views(v) = self.own_mut() {
            let s = v.thread(thread);
            s.remembered.push(s.view.clone());
        }
    }

    /// What the thread has seen since it last remembered, all have.
    pub fn publish(&mut self, thread: u32, threads: u32) {
        if let Backend::Arm { arm, .. } = self.own_mut() {
            arm.tells_all(thread);
        }
        if let Backend::Power { power, .. } = self.own_mut() {
            power.tells_all(thread);
        }
        if let Backend::Views(v) = self.own_mut() {
            let s = v.thread(thread);
            let before = s.remembered.pop().unwrap_or_default();
            let mut view = s.view.clone();
            view.retain(|cell, seen| {
                let then = before.get(cell).copied().unwrap_or_default();
                seen.iter_mut().zip(then).filter(|(s, t)| **s == *t).for_each(|(s, _)| *s = 0);
                *seen != [0; 8]
            });
            (0..threads).for_each(|t| join(&mut v.thread(t).view, &view));
        }
    }

    /// A thread begins knowing what the one that started it does.
    pub fn begin(&mut self, by: u32, thread: u32) {
        if let Backend::Arm { arm, .. } = self.own_mut() {
            arm.begin(by, thread);
        }
        if let Backend::Power { power, .. } = self.own_mut() {
            power.begin(by, thread);
        }
        if let Backend::Views(v) = self.own_mut() {
            let (view, before) = (v.thread(by).view.clone(), v.thread(by).before.clone());
            v.thread(thread).view = view;
            v.thread(thread).before = before;
            v.several = true;
        }
    }

    /// The ARM processor, if it has one.
    pub fn processor(&self) -> Option<&Arm> {
        if let Backend::Arm { arm, .. } = &self.backend {
            Some(arm)
        } else {
            None
        }
    }

    pub fn power(&self) -> Option<&Power> {
        if let Backend::Power { power, .. } = &self.backend {
            Some(power)
        } else {
            None
        }
    }

    /// On POWER: something that has gone out reaches a thread, if it can.
    pub fn reaches(&mut self, n: power::Number, thread: u32) -> bool {
        let Backend::Power { power, .. } = &mut self.backend else { return false };
        let can = power.can_reach().contains(&(n, thread));
        if can {
            power.reaches(n, thread, &|cell| number(&self.space, 8 * cell, 8) as u64);
            self.settles();
        }
        can
    }

    /// How many ways there are to do this load now, the last value's first: 0 if it has to wait.
    pub fn ways_to_load(&self, thread: u32, a: u64, size: u8, order: Order, base: i64, address: Known) -> usize {
        match &self.backend {
            Backend::Arm { arm, code } => {
                let (part, made) = (Bytes::of(a, size), code.of(thread).load(order));
                arm.reads(thread, part, address, made.before, made.how, self.cell(part.cell)).len()
            }
            Backend::Power { power, code } => {
                let on = OnPower { address, ..OnPower::load(a, size, code.of(thread).load_on_power(order)) };
                self.on_power(power, thread, &on).len()
            }
            _ if !self.whole(thread, a, size) => 0,
            _ => 1 + self.older(thread, a, size, order, base),
        }
    }

    /// One of them: a number without a sign, and when it was known.
    #[allow(clippy::too_many_arguments)]
    pub fn read(
        &mut self,
        thread: u32,
        a: u64,
        size: u8,
        order: Order,
        base: i64,
        leads: bool,
        address: Known,
        way: usize,
    ) -> (i64, Known) {
        if let Backend::Power { code, .. } = &self.backend {
            let on = OnPower { address, ..OnPower::load(a, size, code.of(thread).load_on_power(order)) };
            return self.goes_on_power(thread, &on, way);
        }
        let last = self.cell(a / 8);
        let Backend::Arm { arm, code } = &mut self.backend else {
            return (self.load(thread, a, size, order, base, leads, way), Known::default());
        };
        let (part, made) = (Bytes::of(a, size), code.of(thread).load(order));
        let r = arm.reads(thread, part, address, made.before, made.how, last)[way];
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        arm.load(thread, part, made.how, r);
        made.after.into_iter().for_each(|b| arm.barrier(thread, b));
        (r.value, Known::at(r.moment))
    }

    /// In how many ways the store can be done now.
    pub fn ways_to_store(&self, thread: u32, a: u64, size: u8, order: Order, address: Known, known: Known) -> usize {
        match &self.backend {
            Backend::Power { power, code } => {
                let made = code.of(thread).store_on_power(order);
                self.on_power(power, thread, &OnPower::store(a, size, 0, made, address, known)).len()
            }
            Backend::Arm { arm, code } => {
                let made = code.of(thread).store(order);
                arm.can_store(thread, Bytes::of(a, size), known.and(address), made.before, made.how) as usize
            }
            _ => 1,
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub fn write(
        &mut self,
        thread: u32,
        a: u64,
        size: u8,
        value: i64,
        order: Order,
        address: Known,
        known: Known,
        way: usize,
    ) {
        if let Backend::Power { code, .. } = &self.backend {
            let made = code.of(thread).store_on_power(order);
            self.goes_on_power(thread, &OnPower::store(a, size, value, made, address, known), way);
            return;
        }
        let last = self.cell(a / 8);
        let Backend::Arm { arm, code } = &mut self.backend else {
            return self.store(thread, a, size, value, order);
        };
        let (part, made) = (Bytes::of(a, size), code.of(thread).store(order));
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        let after = arm.store(thread, part, value, known.and(address), made.how, None, last);
        made.after.into_iter().for_each(|b| arm.barrier(thread, b));
        self.put(8 * part.cell, 8, after as i64);
    }

    /// Whether the thread can go on and leave this for later: no, where all that comes after would wait for it.
    pub fn can_put_off(&self, order: Order, thread: u32, loads: bool) -> bool {
        if let Backend::Power { power, code } = &self.backend {
            let code = code.of(thread);
            return if loads {
                code.load_on_power(order) == Default::default() && power.can_leave_open(thread)
            } else {
                !code.store_on_power(order).after && power.several()
            };
        }
        let Backend::Arm { arm, code } = &self.backend else { return false };
        let all_waits = |b: Option<Barrier>| b.is_some_and(|b| b != Barrier::Stores);
        if loads {
            let made = code.of(thread).load(order);
            made.how == Loads::Plain && !all_waits(made.after) && arm.can_leave_open(thread)
        } else {
            arm.several() && !all_waits(code.of(thread).store(order).after)
        }
    }

    /// A load that the thread goes on without: what stands for its value.
    pub fn leave_open(&mut self, thread: u32, a: u64, size: u8, address: Known) -> Known {
        if let Backend::Power { power, .. } = &mut self.backend {
            return power.leave_open(thread, Bytes::of(a, size), address);
        }
        let Backend::Arm { arm, .. } = &mut self.backend else { unreachable!("it can be put off") };
        arm.leave_open(thread, Bytes::of(a, size), address)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn put_off_store(
        &mut self,
        thread: u32,
        a: u64,
        size: u8,
        value: i64,
        order: Order,
        address: Known,
        known: Known,
    ) {
        if let Backend::Power { power, code } = &mut self.backend {
            let last = |cell| number(&self.space, 8 * cell, 8) as u64;
            if let Some(kind) = code.of(thread).store_on_power(order).before.filter(|_| !power.is_ahead(thread, a)) {
                power.barrier(thread, kind, &last);
            }
            power.has_gone_on(thread);
            power.put_off_store(thread, Bytes::of(a, size), address, value, known);
            return self.settles();
        }
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("it can be put off") };
        let made = code.of(thread).store(order);
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        arm.put_off_store(thread, Bytes::of(a, size), address, value, known, made.how, None);
    }

    /// What a compare-and-swap can do; on ARM only.
    fn swaps(&self, thread: u32, s: &Swap) -> Vec<Way> {
        let Backend::Arm { arm, code } = &self.backend else { return vec![] };
        let (part, made) = (Bytes::of(s.at, s.size), code.of(thread).swap(s.order, s.weak));
        arm.ways_to_swap(thread, part, s.address, made.before, s.with(made.how), self.cell(part.cell))
    }

    /// Whether it can only fail, though it would find the old value: a store of its own that was put off has to go before.
    pub fn is_held_by_its_own(&self, thread: u32, s: &Swap) -> bool {
        let part = Bytes::of(s.at, s.size);
        let old = part.cut(part.put(0, s.old));
        let ways = if self.has_put_off(thread) { self.swaps(thread, s) } else { vec![] };
        let is_whole = |w: &Way| matches!(w, Way::Whole(_));
        ways.iter().any(|w| matches!(w, Way::Fails(r) if r.value == old)) && !ways.iter().any(is_whole)
    }

    /// On ARM: whether something of the thread's is still to be done that it has gone past.
    pub fn has_put_off(&self, thread: u32) -> bool {
        matches!(&self.backend, Backend::Arm { arm, .. } if !arm.put_off(thread).is_empty())
    }

    /// How many ways there are to do all of it now: where the old value is there and nothing has to go before it, that is
    /// the first; in the others it stores nothing.
    pub fn ways_to_swap(&self, thread: u32, s: &Swap) -> usize {
        if let Backend::Power { power, code } = &self.backend {
            self.on_power(power, thread, &OnPower::swap(s, code.of(thread))).len()
        } else if let Backend::Arm { .. } = self.backend {
            self.swaps(thread, s).iter().filter(|w| !matches!(w, Way::Loads(_))).count()
        } else {
            let is_weak = s.weak && matches!(&self.backend, Backend::Views(v) if v.jam);
            self.waiting(thread).is_empty() as usize * (1 + is_weak as usize)
        }
    }

    /// One of them. Gives its result, and when that was known.
    pub fn swap_so(&mut self, thread: u32, s: &Swap, way: usize) -> (i64, Known) {
        if let Backend::Arm { .. } = self.backend {
            let way = self.swaps(thread, s).into_iter().filter(|w| !matches!(w, Way::Loads(_))).nth(way);
            return self.swaps_in_this(thread, s, way.expect("it can be done so"));
        }
        if let Backend::Power { code, .. } = &self.backend {
            let on = OnPower::swap(s, code.of(thread));
            return self.goes_on_power(thread, &on, way);
        }
        let order = match (&self.backend, s.order) {
            (Backend::Views(v), Swaps::Acquire) if v.jam => (Order::AcquireRelease, Order::Plain),
            (Backend::Views(v), Swaps::Release) if v.jam => (Order::Plain, Order::AcquireRelease),
            (Backend::Views(v), Swaps::Plain) if v.jam => (Order::Plain, Order::Plain),
            _ => (Order::Volatile, Order::Volatile),
        };
        if way == 1 {
            // A weak one that fails for no reason.
            self.load(thread, s.at, s.size, order.0, 0, false, 0);
            return (0, Known::default());
        }
        let was = self.swap_as(thread, (s.at, s.size), s.old, s.new, order);
        let result = if s.tells { was } else { (was == (s.old as u64 & low(s.size)) as i64) as i64 };
        (result, Known::default())
    }

    fn swaps_in_this(&mut self, thread: u32, s: &Swap, way: Way) -> (i64, Known) {
        let last = self.cell(s.at / 8);
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("asked before") };
        let (part, made) = (Bytes::of(s.at, s.size), code.of(thread).swap(s.order, s.weak));
        made.before.iter().for_each(|b| arm.barrier(thread, *b));
        let (result, known, after) = arm.swap(thread, part, s.address, s.with(made.how), way, last);
        made.after.into_iter().for_each(|b| arm.barrier(thread, b));
        if let Some(after) = after {
            self.put(8 * part.cell, 8, after as i64);
        }
        (result, known)
    }

    /// Whether the thread can go on before all of it is done.
    pub fn can_put_off_swap(&self, thread: u32, s: &Swap) -> bool {
        let Backend::Arm { arm, code } = &self.backend else { return false };
        let made = code.of(thread).swap(s.order, s.weak);
        let whole = made.after.is_none() && arm.can_leave_swap(thread, made.how);
        made.after != Some(Barrier::Full) && (whole || self.swaps(thread, s).iter().any(|w| matches!(w, Way::Loads(_))))
    }

    /// It puts off as much as can be: its store, or its load too. Then what comes back stands for the result.
    pub fn put_off_swap(&mut self, thread: u32, s: &Swap) -> (i64, Known) {
        let Backend::Arm { arm, code } = &mut self.backend else { unreachable!("it can be put off") };
        let made = code.of(thread).swap(s.order, s.weak);
        if made.after.is_none() && arm.can_leave_swap(thread, made.how) {
            made.before.iter().for_each(|b| arm.barrier(thread, *b));
            return (0, arm.leave_swap(thread, Bytes::of(s.at, s.size), s.address, s.with(made.how)));
        }
        let way = self.swaps(thread, s).into_iter().find(|w| matches!(w, Way::Loads(_)));
        self.swaps_in_this(thread, s, way.expect("it can be put off"))
    }

    fn cell(&self, cell: u64) -> u64 {
        self.at(8 * cell, 8) as u64
    }

    /// Whether all that the thread stored is in memory, and all that it loaded is there.
    pub fn at_rest(&self, thread: u32) -> bool {
        match &self.backend {
            Backend::Power { power, .. } => power.at_rest(thread),
            Backend::Arm { arm, .. } => arm.put_off(thread).is_empty(),
            _ => self.waiting(thread).is_empty(),
        }
    }

    /// Whether the thread can enter a monitor now that nobody has, or that it has itself already.
    pub fn can_enter(&self, thread: u32, lock: u64, again: bool) -> bool {
        match &self.backend {
            // Nothing is ordered by that.
            Backend::Power { .. } if again => true,
            Backend::Power { power, code } => {
                power.can_take(thread, lock, code.of(thread).enters_behind_a_barrier_on_power())
            }
            Backend::Arm { arm, code } if again => {
                !code.of(thread).entering_again_acquires() || arm.can_acquire(thread)
            }
            Backend::Arm { arm, code } => arm.can_take(thread, code.of(thread).enter()),
            _ => self.at_rest(thread),
        }
    }

    /// Whether letting a monitor go that the thread has more than once orders nothing. Simple: elsewhere it waits.
    pub fn lets_go_unseen(&self) -> bool {
        matches!(self.backend, Backend::Arm { .. } | Backend::Power { .. })
    }

    /// Whether the thread has heard that a lock was let go, if it was: on POWER that may still be on its way.
    pub fn has_heard(&self, thread: u32, lock: u64) -> bool {
        self.power().is_none_or(|p| p.has_heard(thread, lock))
    }

    pub fn enter(&mut self, thread: u32, lock: u64) {
        match &mut self.backend {
            Backend::Power { power, code } => {
                let last = |cell| number(&self.space, 8 * cell, 8) as u64;
                power.takes(thread, lock, code.of(thread).enters_behind_a_barrier_on_power(), &last);
                if code.of(thread).has_barriers_at_monitors() {
                    // To all at once: that it is taken already can be seen only by who then waits for it.
                    if let Some(n) = power.barrier(thread, Barrier::Full, &last) {
                        power.brings_to_all(n, &last);
                    }
                }
                self.settles();
            }
            Backend::Arm { arm, code } => {
                arm.takes(thread, lock, code.of(thread).enter());
                if code.of(thread).has_barriers_at_monitors() {
                    arm.barrier(thread, Barrier::Full);
                }
            }
            _ => self.take(thread, Key::Lock(lock)),
        }
    }

    /// In how many ways it can leave one now that it has once: on POWER the others may hear of it later.
    pub fn ways_to_leave(&self, thread: u32) -> Option<usize> {
        self.power().map(|p| if p.can_go_on(thread) { 1 + p.is_seen_by_others() as usize } else { 0 })
    }

    /// The thread enters one that it has already.
    pub fn enters_again(&mut self, thread: u32) {
        let code = match &self.backend {
            Backend::Arm { code, .. } | Backend::Power { code, .. } => code.of(thread),
            _ => return,
        };
        if code.entering_again_has_a_barrier() {
            self.fences(thread, Fences::Full, 0);
        }
    }

    pub fn leave(&mut self, thread: u32, lock: u64, way: usize) {
        match &mut self.backend {
            Backend::Power { power, code } => {
                let last = |cell| number(&self.space, 8 * cell, 8) as u64;
                if code.of(thread).has_barriers_at_monitors() {
                    if let Some(n) = power.barrier(thread, Barrier::Full, &last) {
                        power.brings_to_all(n, &last);
                    }
                }
                let mut n = power.lets_go(thread, lock, &last);
                if code.of(thread).has_barriers_at_monitors() {
                    n = power.barrier(thread, Barrier::Full, &last);
                }
                if let (Some(n), 0) = (n, way) {
                    power.brings_to_all(n, &last);
                }
                self.settles();
            }
            Backend::Arm { arm, code } => {
                if code.of(thread).has_barriers_at_monitors() {
                    arm.barrier(thread, Barrier::Full);
                }
                arm.lets_go(thread, lock, code.of(thread).leave());
                if code.of(thread).has_barriers_at_monitors() {
                    arm.barrier(thread, Barrier::Full);
                }
            }
            _ => self.hand(thread, Key::Lock(lock)),
        }
    }

    /// Whether leaving a monitor for the last time can be put off, so that later stores are seen before it. `inflated`: it
    /// may be more than a mark in its object.
    pub fn can_put_off_leaving(&self, thread: u32, inflated: bool) -> bool {
        let Backend::Arm { arm, code } = &self.backend else { return false };
        arm.several()
            && !code.of(thread).leave().is_barrier()
            && !code.of(thread).has_barriers_at_monitors()
            && (!inflated || code.of(thread).leaves_inflated_by_a_store())
    }

    pub fn put_off_leaving(&mut self, thread: u32, lock: u64) {
        let Backend::Arm { arm, .. } = &mut self.backend else { unreachable!("it can be put off") };
        arm.puts_off_letting_go(thread, lock);
    }

    /// Whether some thread has gone on and is still to leave it.
    pub fn is_left_late(&self, lock: u64) -> bool {
        matches!(&self.backend, Backend::Arm { arm, .. } if arm.is_let_go_late(lock))
    }

    /// The ways to do an access on POWER now.
    fn on_power(&self, power: &Power, thread: u32, on: &OnPower) -> Vec<Goes> {
        let last = self.cell(on.part.cell);
        let Some(kind) = on.made.before.filter(|_| power.several() && !power.is_ahead(thread, on.at)) else {
            return on.ways(power, thread, false, last);
        };
        if !power.can_go_on(thread) {
            return vec![];
        }
        if power.is_calm() {
            return on.ways(power, thread, true, last);
        }
        // What the barrier brings to others may decide the order of stores.
        let mut then = power.clone();
        let mut space = BTreeMap::new();
        self.barrier_comes(&mut then, thread, kind, &mut space);
        let mut ways = on.ways(&then, thread, true, space.get(&on.part.cell).copied().unwrap_or(last));
        ways.push(Goes::Barrier);
        ways
    }

    /// The barrier before an access goes out; a `sync` reaches everyone. What is in memory by that goes to `space`.
    fn barrier_comes(&self, power: &mut Power, thread: u32, kind: Barrier, space: &mut BTreeMap<u64, u64>) {
        let n = power.barrier(thread, kind, &|cell| self.cell(cell));
        if let (Some(n), Barrier::Full) = (n, kind) {
            power.brings_to_all(n, &|cell| self.cell(cell));
        }
        for (part, value) in power.settled() {
            let cell = space.entry(part.cell).or_insert_with(|| self.cell(part.cell));
            *cell = part.put(*cell, value);
        }
    }

    /// Whether this way of an access sends out only the barrier before it.
    pub fn is_only_a_barrier(&self, thread: u32, r: &Request, way: usize) -> bool {
        let Backend::Power { power, code } = &self.backend else { return false };
        let Some(on) = OnPower::of(r, code.of(thread)) else { return false };
        // The last way, if it is one: and the only one where a compare-and-swap can't store now.
        let splits = on.made.before.is_some() && !power.is_calm() && !power.is_ahead(thread, on.at);
        splits && matches!(self.on_power(power, thread, &on).get(way), Some(Goes::Barrier))
    }

    pub fn sends_barrier(&mut self, thread: u32, r: &Request, way: usize) {
        let Backend::Power { code, .. } = &self.backend else { return };
        if let Some(on) = OnPower::of(r, code.of(thread)) {
            self.goes_on_power(thread, &on, way);
        }
    }

    /// It does an access in one of the ways. Its result, and when that was known.
    fn goes_on_power(&mut self, thread: u32, on: &OnPower, way: usize) -> (i64, Known) {
        let Backend::Power { power, .. } = &self.backend else { unreachable!("asked before") };
        let goes = self.on_power(power, thread, on)[way];
        let Backend::Power { power, .. } = &mut self.backend else { unreachable!("asked before") };
        if !power.several() {
            // Nothing is ever on its way.
            let was = on.part.cut(number(&self.space, 8 * on.part.cell, 8) as u64);
            let (result, new) = match (&on.what, goes) {
                (Access::Store { value, .. }, _) => (0, Some(*value)),
                (Access::Swap(s), Goes::Swap { way: power::Way::Stores(_), .. }) => {
                    (if s.tells { was } else { 1 }, Some(s.new))
                }
                (Access::Swap(s), _) => (if s.tells { was } else { 0 }, None),
                _ => (was, None),
            };
            if let Some(new) = new {
                self.put(on.part.at(), on.part.size(), new);
            }
            return (result, Known::default());
        }
        let last = |cell| number(&self.space, 8 * cell, 8) as u64;
        if let Goes::Barrier = goes {
            power.goes_ahead(thread, on.at, on.made.before.expect("it has one"), &last);
            self.settles();
            return (0, Known::default());
        }
        if let Some(kind) = on.made.before.filter(|_| !power.is_ahead(thread, on.at)) {
            let n = power.barrier(thread, kind, &last);
            if let (Some(n), Barrier::Full) = (n, kind) {
                power.brings_to_all(n, &last);
            }
            self.settles();
        }
        let Backend::Power { power, .. } = &mut self.backend else { unreachable!("asked before") };
        let last = |cell| number(&self.space, 8 * cell, 8) as u64;
        power.has_gone_on(thread);
        let at_once = !matches!(goes, Goes::Swap { all: false, .. });
        let mut out = (0, Known::default());
        let mut sent = None;
        match (&on.what, goes) {
            (_, Goes::Load(r)) => {
                power.load(thread, on.part, on.address, r);
                out = (r.value, Known::at(r.moment));
                if on.made.stands {
                    power.stands(thread, r.moment);
                }
            }
            (Access::Store { value, known }, Goes::Store { all }) => {
                let n = power.store(thread, on.part, *value, *known, on.address, &last);
                sent = all.then_some(n);
            }
            (Access::Swap(s), Goes::Swap { way, all }) => {
                let n = power.swap(thread, on.part, on.address, s.new, way, &last);
                sent = n.filter(|_| all);
                let (power::Way::Stores(r) | power::Way::Fails(r)) = way;
                out = (if s.tells { r.value } else { n.is_some() as i64 }, Known::at(r.moment));
                if on.made.stands && n.is_some() {
                    // The branch behind the stwcx. waits for that.
                    power.stands(thread, power.now(thread));
                } else if on.made.stands && !s.weak {
                    power.stands(thread, r.moment);
                }
            }
            _ => unreachable!("a way of that access"),
        }
        if let Some(n) = sent {
            power.brings_to_all(n, &last);
        }
        if on.made.after {
            if let (Some(n), true) = (power.barrier(thread, Barrier::Full, &last), at_once) {
                power.brings_to_all(n, &last);
            }
        }
        self.settles();
        out
    }

    /// Whether a fence can be passed though not all before it is done yet: what comes after it waits by itself.
    pub fn fences_wait(&self) -> bool {
        !matches!(self.backend, Backend::Arm { .. } | Backend::Power { .. })
    }

    /// What the thread put off, and barriers that it is before, in the program's order.
    pub fn put_off(&self, thread: u32) -> &[Later] {
        match &self.backend {
            Backend::Arm { arm, .. } => arm.put_off(thread),
            Backend::Power { power, .. } => power.put_off(thread),
            _ => &[],
        }
    }

    /// How many ways there are now to do what the thread put off as number `n`.
    pub fn late(&self, thread: u32, n: usize) -> usize {
        match &self.backend {
            Backend::Arm { arm, .. } => arm.late(thread, n, |cell| self.cell(cell)),
            Backend::Power { power, .. } => power.late(thread, n, |cell| self.cell(cell)),
            _ => 0,
        }
    }

    /// Does it, and tells what came of it.
    pub fn do_late(&mut self, thread: u32, n: usize, way: usize) -> Done {
        if let Backend::Power { power, .. } = &mut self.backend {
            let loaded = power.done(thread, n, way, &|cell| number(&self.space, 8 * cell, 8) as u64);
            self.settles();
            return Done { loaded, ..Done::default() };
        }
        let Backend::Arm { arm, .. } = &mut self.backend else { return Done::default() };
        let space = &self.space;
        let done = arm.done(thread, n, way, |cell| number(space, 8 * cell, 8) as u64);
        if let Some((cell, after)) = done.stored {
            self.put(8 * cell, 8, after as i64);
        }
        done
    }

    /// A number that was made of loads left open is there: what was put off with it can go on.
    pub fn comes(&mut self, thread: u32, number: u32, value: i64, known: Known) {
        if let Backend::Arm { arm, .. } = &mut self.backend {
            arm.comes(thread, number, value, known);
        }
        if let Backend::Power { power, .. } = &mut self.backend {
            power.number_comes(thread, number, value, known);
        }
    }

    /// The machine by itself: the thread's oldest waiting store reaches memory.
    pub fn drain(&mut self, thread: u32) {
        if let Backend::StoreBuffers(b) = &mut self.backend {
            let w = b[thread as usize].remove(0);
            self.put(w.at, w.size, w.value);
        }
    }

    /// On POWER everything that has gone out reaches everyone.
    pub fn brings_all(&mut self) {
        if let Backend::Power { power, .. } = &mut self.backend {
            power.brings_all(&|cell| number(&self.space, 8 * cell, 8) as u64);
            self.settles();
        }
    }

    /// All stores reach memory, and all threads have seen them. Any thread may see the last value at any time, so this
    /// takes one of the ways a run can go, and from then on there is less to go back to. It is for whoever drives to
    /// say, where a run would otherwise keep more than it can afford: the memory doesn't leave anything out by itself.
    ///
    /// On ARM all that was put off has to be done before: `Process::settle` does.
    pub fn settle(&mut self) {
        match &mut self.backend {
            Backend::Plain => {}
            Backend::Arm { arm, .. } => arm.settle(),
            Backend::Power { power, .. } => {
                power.settle(&|cell| number(&self.space, 8 * cell, 8) as u64);
                self.settles();
            }
            Backend::StoreBuffers(b) => {
                let all: Vec<_> = b.iter_mut().flat_map(std::mem::take).collect();
                for w in all {
                    self.put(w.at, w.size, w.value);
                }
            }
            Backend::Views(v) => {
                // A cell without a history has one value, and a view says nothing of it: that is the last value, seen.
                v.history.clear();
                v.before.clear();
                v.before_fences.clear();
                v.agreed.clear();
                v.fenced.clear();
                v.handed.clear();
                for s in &mut v.threads {
                    let going_on = s.remembered.len();
                    *s = Seen { remembered: vec![View::new(); going_on], ..Seen::default() };
                }
            }
        }
    }

    /// The first byte from there on that isn't zero.
    pub fn written(&self, from: u64) -> Option<u64> {
        let rest = self.space.own.get(from as usize..)?;
        rest.iter().position(|b| *b != 0).map(|n| from + n as u64)
    }
}

impl Views {
    fn store_fence(&mut self, t: u32, stays: Stays) {
        let jam = self.jam;
        let s = self.thread(t);
        if jam && stays == Stays::Final {
            s.frozen.clone_from(&s.view);
        } else {
            s.at_fence.clone_from(&s.view);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeSet;
    use Order::*;

    // Neighbours in one cell, as two int fields are: nothing here may depend on that.
    const X: u64 = 8;
    const Y: u64 = 12;
    const Z: u64 = 16;
    const W: u64 = 20;

    /// And two more that only read.
    fn two_threads() -> Memory {
        let mut m = Memory::views();
        (1..4).for_each(|t| m.begin(0, t));
        m
    }

    #[test]
    fn what_was_stored_before_a_second_thread_began_leaves_nothing_older() {
        let mut m = Memory::views();
        m.store(0, X, 4, 1, Plain);
        m.store(0, X, 4, 2, Plain);
        m.begin(0, 1);
        assert_eq!((m.older(1, X, 4, Plain, 0), m.load(1, X, 4, Plain, 0, true, 0)), (0, 2));
    }

    #[test]
    fn after_settling_all_see_the_last_values_and_from_there_on_older_ones_again() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.store_fence(0, Stays::Stores);
        m.remember(0);
        m.store(0, Y, 4, 1, Volatile);
        assert_eq!((m.older(1, X, 4, Plain, 0), m.older(1, Y, 4, Plain, 0)), (1, 1));
        m.settle();
        assert_eq!((m.older(1, X, 4, Plain, 0), m.load(1, X, 4, Plain, 0, true, 0)), (0, 1));
        assert_eq!((m.older(1, Y, 4, Plain, 0), m.load(1, Y, 4, Plain, 0, true, 0)), (0, 1));
        m.store(0, X, 4, 2, Plain);
        assert_eq!((m.older(1, X, 4, Plain, 0), m.load(1, X, 4, Plain, 0, true, 1)), (1, 1));
        // An initialization that was going on ends as it would have.
        m.publish(0, 2);
        assert_eq!(m.older(1, X, 4, Plain, 0), 0);
    }

    #[test]
    fn what_a_debugger_stores_is_there_for_all_and_nothing_older() {
        for name in ["plain", "views", "jam", "arm", "power"] {
            let mut m = Memory::named(name).unwrap();
            (1..4).for_each(|t| m.begin(0, t));
            m.write(0, X, 4, 1, Plain, Known::default(), Known::default(), 0);
            m.debugger_stores(X, &5u32.to_le_bytes());
            for t in 0..3 {
                for way in 0..m.ways_to_load(t, X, 4, Plain, 0, Known::default()) {
                    let got = m.clone().read(t, X, 4, Plain, 0, false, Known::default(), way).0;
                    assert_eq!(got, 5, "thread {t}, way {way} on {name}");
                }
            }
        }
    }

    #[test]
    fn who_makes_another_thread_stand_still_has_it_see_what_was_stored_and_sees_what_it_stored() {
        for mut m in [Memory::views(), Memory::named("arm").unwrap()] {
            (1..4).for_each(|t| m.begin(0, t));
            m.write(0, X, 4, 1, Plain, Known::default(), Known::default(), 0);
            m.write(1, Y, 4, 1, Plain, Known::default(), Known::default(), 0);
            let ways = |m: &Memory, t, at| m.ways_to_load(t, at, 4, Plain, 0, Known::default());
            assert_eq!((ways(&m, 1, X), ways(&m, 0, Y), ways(&m, 2, X)), (2, 2, 2));
            m.meet(0, 1);
            assert_eq!((ways(&m, 1, X), ways(&m, 0, Y), ways(&m, 2, X)), (1, 1, 2));
        }
    }

    #[test]
    fn settling_store_buffers_is_draining_them_all() {
        let mut m = Memory::x86();
        m.store(0, X, 4, 1, Plain);
        m.store(0, X, 4, 2, Plain);
        m.store(1, Y, 4, 3, Plain);
        let mut drained = m.clone();
        [0, 0, 1].into_iter().for_each(|t| drained.drain(t));
        m.settle();
        assert_eq!(m, drained);
    }

    #[test]
    fn a_plain_flag_doesnt_bring_what_was_stored_before_it_and_a_volatile_one_does() {
        for (order, older) in [(Plain, 1), (AcquireRelease, 0), (Volatile, 0)] {
            let mut m = two_threads();
            m.store(0, X, 4, 1, Plain);
            m.store(0, Y, 4, 1, order);
            assert_eq!(m.load(1, Y, 4, order, 0, true, 0), 1);
            assert_eq!(m.older(1, X, 4, Plain, 0), older, "{order:?}");
        }
    }

    /// Thread 1 sees the last of the stores to Z by an acquiring load. Can it still see the first word as it was?
    fn sees_after(m: &mut Memory, x: u64) -> bool {
        assert_eq!(m.load(1, Z, 4, AcquireRelease, 0, false, 0), 1);
        m.older(1, x, 4, Volatile, 0) == 0
    }

    #[test]
    fn a_plain_store_stays_behind_a_volatile_load_or_a_swap_and_so_behind_a_volatile_store_before_that() {
        for swaps in [true, false] {
            let mut m = two_threads();
            m.store(0, W, 4, 1, Plain);
            m.store(0, X, 4, 1, Volatile);
            if swaps {
                assert_eq!(m.swap(0, Y, 4, 0, 1), 0);
            } else {
                m.load(0, Y, 4, Volatile, 0, false, 0);
            }
            m.store(0, Z, 4, 1, Plain);
            let mut other = m.clone();
            assert!(sees_after(&mut m, X), "swaps: {swaps}");
            assert!(sees_after(&mut other, W), "swaps: {swaps}");
        }
    }

    #[test]
    fn a_plain_store_stays_behind_what_an_acquiring_load_read() {
        let mut m = two_threads();
        m.store(2, X, 4, 1, Plain);
        m.store(2, Y, 4, 1, AcquireRelease);
        assert_eq!(m.load(0, Y, 4, AcquireRelease, 0, false, 0), 1);
        m.store(0, Z, 4, 1, Plain);
        assert!(sees_after(&mut m.clone(), Y));
        assert!(sees_after(&mut m, X));
    }

    #[test]
    fn a_plain_store_can_be_seen_before_earlier_ones_that_nothing_holds_back() {
        // Straight after a volatile store; after a volatile load, but with the other store plain; after a swap, whose own
        // store can come later than its load.
        let mut m = two_threads();
        m.store(0, X, 4, 1, Volatile);
        m.store(0, Z, 4, 1, Plain);
        assert!(!sees_after(&mut m, X));
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.load(0, Y, 4, Volatile, 0, false, 0);
        m.store(0, Z, 4, 1, Plain);
        assert!(!sees_after(&mut m, X));
        let mut m = two_threads();
        m.swap(0, X, 4, 0, 1);
        m.store(0, Z, 4, 1, Plain);
        assert!(!sees_after(&mut m, X));
    }

    #[test]
    fn the_end_of_an_initialization_shows_what_it_did_and_nothing_from_before() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.remember(0);
        m.store(0, Y, 4, 1, Plain);
        m.publish(0, 2);
        assert_eq!((m.older(1, X, 4, Plain, 0), m.older(1, Y, 4, Plain, 0)), (1, 0));
    }

    #[test]
    fn a_word_never_goes_back() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.store(0, X, 4, 2, Plain);
        assert_eq!(m.older(1, X, 4, Plain, 0), 2);
        assert_eq!(m.load(1, X, 4, Plain, 0, true, 1), 1);
        assert_eq!(m.older(1, X, 4, Plain, 0), 1);
        assert_eq!(m.older(0, X, 4, Plain, 0), 0);
    }

    #[test]
    fn volatile_stores_are_seen_in_one_order_by_two_readers() {
        // Independent reads of independent writes: thread 2 sees X and not Y, thread 3 sees Y; then it sees X too.
        let mut m = two_threads();
        m.store(0, X, 4, 1, Volatile);
        m.store(1, Y, 4, 1, Volatile);
        assert_eq!(m.load(2, X, 4, Volatile, 0, true, 0), 1);
        assert_eq!(m.load(2, Y, 4, Volatile, 0, true, 1), 0);
        assert_eq!(m.load(3, Y, 4, Volatile, 0, true, 0), 1);
        assert_eq!(m.older(3, X, 4, Volatile, 0), 0);
        // With acquire and release alone nobody has to agree.
        let mut m = two_threads();
        m.store(0, X, 4, 1, AcquireRelease);
        m.store(1, Y, 4, 1, AcquireRelease);
        m.load(2, X, 4, AcquireRelease, 0, true, 0);
        m.load(2, Y, 4, AcquireRelease, 0, true, 1);
        m.load(3, Y, 4, AcquireRelease, 0, true, 0);
        assert_eq!(m.older(3, X, 4, AcquireRelease, 0), 1);
    }

    /// What each thread's loads give, and what is there at the end, in all interleavings and with all older values.
    /// A thread's program: an address, how many bytes, and what is stored there, or nothing for a load. All volatile.
    fn outcomes(memory: Memory, threads: &[Vec<(u64, u8, Option<i64>)>]) -> BTreeSet<Vec<i64>> {
        let mut m = memory;
        (1..threads.len() as u32).for_each(|t| m.begin(0, t));
        let mut out = BTreeSet::new();
        let mut to_do = vec![(m, vec![0; threads.len()], vec![vec![]; threads.len()])];
        while let Some((m, at, seen)) = to_do.pop() {
            let mut over = true;
            for (t, ops) in threads.iter().enumerate() {
                let Some((a, size, stored)) = ops.get(at[t]) else { continue };
                over = false;
                let last = if stored.is_some() { 0 } else { m.older(t as u32, *a, *size, Volatile, 0) };
                for older in 0..=last {
                    let (mut m, mut at, mut seen) = (m.clone(), at.clone(), seen.clone());
                    at[t] += 1;
                    match stored {
                        Some(v) => m.store(t as u32, *a, *size, *v, Volatile),
                        None => seen[t].push(m.load(t as u32, *a, *size, Volatile, 0, false, older)),
                    }
                    to_do.push((m, at, seen));
                }
            }
            if over {
                out.insert(seen.into_iter().flatten().chain([m.at(X, 8)]).collect());
            }
        }
        out
    }

    /// Every program of so many threads with so many accesses each to these places.
    fn volatile_alone(threads: usize, each: usize, places: &[(u64, u8)]) {
        let kinds = 2 * places.len();
        for program in 0..kinds.pow((threads * each) as u32) {
            let access = |n: usize| {
                let kind = program / kinds.pow(n as u32) % kinds;
                let (at, size) = places[kind / 2];
                // Each store is of a number that none of the others has, in each of its halves.
                (at, size, (!kind.is_multiple_of(2)).then_some((n as i64 + 1) * 0x1_0000_0001))
            };
            let ops: Vec<Vec<_>> = (0..threads).map(|t| (t * each..(t + 1) * each).map(access).collect()).collect();
            assert_eq!(outcomes(Memory::views(), &ops), outcomes(Memory::plain(), &ops), "{ops:?}");
        }
    }

    #[test]
    fn all_programs_of_two_threads_with_three_volatile_accesses_each_are_as_on_plain_memory() {
        volatile_alone(2, 3, &[(X, 4), (Y, 4)]);
    }

    #[test]
    fn all_programs_of_three_threads_with_two_volatile_accesses_each_are_as_on_plain_memory() {
        volatile_alone(3, 2, &[(X, 4), (Y, 4)]);
    }

    #[test]
    fn all_programs_of_two_threads_with_two_volatile_accesses_each_to_halves_and_whole_are_as_on_plain_memory() {
        volatile_alone(2, 2, &[(X, 4), (Y, 4), (X, 8)]);
    }

    #[test]
    fn all_programs_of_three_threads_with_one_volatile_access_each_to_halves_and_whole_are_as_on_plain_memory() {
        volatile_alone(3, 1, &[(X, 4), (Y, 4), (X, 8)]);
    }

    #[test]
    fn who_sees_a_half_of_a_release_store_sees_what_came_before_it() {
        let mut m = two_threads();
        m.store(0, 16, 1, 7, Plain);
        m.store(0, X, 8, 0x1_0000_0001, AcquireRelease);
        assert_eq!(m.older(1, 16, 1, Plain, 0), 1);
        assert_eq!(m.load(1, Y, 4, AcquireRelease, 0, false, 0), 1);
        assert_eq!(m.older(1, 16, 1, Plain, 0), 0);
    }

    #[test]
    fn a_load_never_sees_a_part_of_a_store() {
        let mut m = two_threads();
        m.store(0, X, 8, 0x1_0000_0001, Plain);
        m.store(0, X, 8, 0x2_0000_0002, Plain);
        let all: Vec<i64> =
            (0..=m.older(1, X, 8, Plain, 0)).map(|n| m.clone().load(1, X, 8, Plain, 0, false, n)).collect();
        assert_eq!(all, [0x2_0000_0002, 0x1_0000_0001, 0]);
        // Who has seen a half of the last sees the last if it loads the whole; the other half alone may be older.
        assert_eq!(m.load(1, Y, 4, Plain, 0, false, 0), 2);
        assert_eq!((m.older(1, X, 8, Plain, 0), m.older(1, X, 4, Plain, 0)), (0, 2));
    }

    #[test]
    fn a_load_of_two_halves_can_see_the_one_new_and_the_other_old() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.store(2, Y, 4, 2, Plain);
        let all: Vec<i64> =
            (0..=m.older(1, X, 8, Plain, 0)).map(|n| m.clone().load(1, X, 8, Plain, 0, false, n)).collect();
        assert_eq!(all, [0x2_0000_0001, 1, 0]);
    }

    #[test]
    fn a_store_to_one_byte_leaves_its_neighbour_as_old_as_it_was() {
        // Store buffering between the bytes of one cell.
        let mut m = two_threads();
        m.store(0, X, 1, 1, Plain);
        m.store(1, X + 1, 1, 1, Plain);
        assert_eq!((m.older(0, X + 1, 1, Plain, 0), m.older(1, X, 1, Plain, 0)), (1, 1));
        assert_eq!((m.older(0, X, 1, Plain, 0), m.at(X, 8)), (0, 0x101));
    }

    #[test]
    fn a_load_that_a_waiting_store_has_only_a_part_of_waits_for_it() {
        let mut m = Memory::x86();
        m.store(0, X, 8, -2, Plain);
        assert!(m.whole(0, Y, 4) && m.whole(0, X + 3, 1));
        assert_eq!((m.seen(0, Y, 4), m.seen(0, X, 1), m.seen(1, X, 8)), (0xffff_ffff, 0xfe, 0));
        m.store(0, Y, 2, 5, Plain);
        assert!(!m.whole(0, X, 8) && !m.whole(0, Y, 4) && m.whole(0, X, 4) && m.whole(0, Y, 2) && m.whole(1, X, 8));
        m.drain(0);
        assert!(!m.whole(0, X, 8));
        m.drain(0);
        assert!(m.whole(0, X, 8));
        assert_eq!(m.seen(0, Y, 4), 0xffff_0005);
    }

    #[test]
    fn a_volatile_store_after_another_to_its_word_comes_after_what_that_one_came_after() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Volatile);
        m.store(0, Y, 4, 1, Volatile);
        m.store(1, Y, 4, 2, Volatile);
        assert_eq!((m.older(1, X, 4, Volatile, 0), m.older(1, X, 4, Plain, 0)), (0, 1));
    }

    #[test]
    fn a_volatile_load_can_come_before_what_another_thread_did_before_its_own() {
        // Thread 1 has seen, plainly, what thread 0 did last; its volatile load may still have come first.
        let mut m = two_threads();
        m.store(0, X, 4, 1, Volatile);
        m.load(0, Y, 4, Volatile, 0, true, 0);
        m.store(0, 16, 4, 1, Plain);
        assert_eq!(m.load(1, 16, 4, Plain, 0, true, 0), 1);
        assert_eq!(m.older(1, X, 4, Volatile, 0), 1);
    }

    #[test]
    fn volatile_accesses_agree_about_each_other_and_say_nothing_of_plain_data() {
        let mut m = two_threads();
        m.store(0, Y, 4, 1, Volatile);
        m.store(0, X, 4, 1, Plain); // after the volatile store: whoever sees that hasn't seen this
        m.load(0, Y, 4, Volatile, 0, true, 0);
        assert_eq!(m.load(1, Y, 4, Volatile, 0, true, 0), 1);
        assert_eq!(m.older(1, X, 4, Plain, 0), 1);
    }

    #[test]
    fn volatile_store_and_load_in_each_of_two_threads_leave_no_two_zeros() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Volatile);
        m.store(1, Y, 4, 1, Volatile);
        assert_eq!(m.load(0, Y, 4, Volatile, 0, true, 1), 0);
        assert_eq!(m.older(1, X, 4, Volatile, 0), 0);
        // The same if one of them has a plain store and load with a full fence between.
        let mut m = two_threads();
        m.store(0, X, 4, 1, Volatile);
        m.store(1, Y, 4, 1, Plain);
        assert_eq!(m.load(0, Y, 4, Volatile, 0, true, 1), 0);
        m.fence(1);
        assert_eq!(m.older(1, X, 4, Plain, 0), 0);
    }

    #[test]
    fn a_fence_between_each_threads_store_and_load_leaves_no_two_zeros() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.store(1, Y, 4, 1, Plain);
        assert_eq!((m.older(0, Y, 4, Plain, 0), m.older(1, X, 4, Plain, 0)), (1, 1));
        m.fence(0);
        assert_eq!(m.load(0, Y, 4, Plain, 0, true, 1), 0);
        m.fence(1);
        assert_eq!(m.older(1, X, 4, Plain, 0), 0);
    }

    #[test]
    fn an_object_is_seen_whole_through_its_reference_if_a_store_fence_came_before() {
        for fence in [false, true] {
            let mut m = two_threads();
            m.store(0, 40, 4, 7, Plain); // a field of the object 9
            if fence {
                m.store_fence(0, Stays::Stores);
            }
            m.store(0, X, 4, 9, Plain);
            let object = m.load(1, X, 4, Plain, 0, true, 0);
            assert_eq!(m.older(1, 40, 4, Plain, object), if fence { 0 } else { 1 });
            // Another way to the field than through the reference isn't ordered.
            assert_eq!(m.older(1, 40, 4, Plain, 0), 1);
        }
    }

    #[test]
    fn a_lock_hands_over_what_was_seen_under_it() {
        let mut m = two_threads();
        m.store(0, X, 4, 1, Plain);
        m.hand(0, Key::Lock(5));
        m.take(1, Key::Lock(6));
        assert_eq!(m.older(1, X, 4, Plain, 0), 1);
        m.take(1, Key::Lock(5));
        assert_eq!(m.older(1, X, 4, Plain, 0), 0);
    }

    /// Two threads that both know a place already, so that there is a history of it.
    #[test]
    fn what_the_kernel_puts_somewhere_is_the_newest_there_for_every_thread_of_arm_and_power() {
        for name in ["arm", "power"] {
            let mut m = Memory::named(name).unwrap();
            (1..3).for_each(|t| m.begin(0, t));
            m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), 0);
            m.arrives(X, &7i32.to_le_bytes(), Key::Told(0));
            assert_eq!(m.at(X, 4), 7);
            for t in 0..3 {
                let read = m.read(t, X, 4, Plain, 0, false, Known::default(), 0).0;
                assert_eq!((m.seen(t, X, 4), read), (7, 7), "{name}, {t}");
            }
        }
    }

    /// `write` to a file that the thread has mapped too: its own call is behind it when it looks there.
    #[test]
    fn what_a_threads_own_call_put_there_it_sees() {
        for name in ["views", "arm", "power", "armv7"] {
            let (mut m, none) = (Memory::named(name).unwrap(), Known::default());
            (1..3).for_each(|t| m.begin(0, t));
            let x = m.space.map(crate::disk::Place::Node(1), &[0; 8], None, true, (0, 8)).unwrap();
            m.write(1, x, 4, 1, Plain, none, none, 0);
            m.kernel_stores(Some(2), x, &7i32.to_le_bytes());
            for way in 0..m.ways_to_load(2, x, 4, Plain, 0, none) {
                assert_eq!(m.clone().read(2, x, 4, Plain, 0, false, none, way).0, 7, "{name}, {way}");
            }
        }
    }

    /// Processors keep the order through an object's reference; Java's rules have none for who reads that plainly.
    #[test]
    fn by_javas_rules_an_object_that_is_read_plainly_can_come_without_its_field() {
        let (element, field) = (Y, Y + 0x100);
        let olders = |name: &str, stored: Order, read: Order| {
            let (mut m, none) = (Memory::named(name).unwrap(), Known::default());
            (1..3).for_each(|t| m.begin(0, t));
            m.write(1, field, 4, 42, Plain, none, none, 0);
            m.write(1, element, 4, field as i64, stored, none, none, 0);
            let (item, known) = m.read(2, element, 4, read, 0, true, none, 0);
            assert_eq!(item, field as i64);
            m.ways_to_load(2, field, 4, Plain, item, known) - 1
        };
        assert_eq!(olders("jam", AcquireRelease, Plain), 1);
        assert_eq!(olders("views", AcquireRelease, Plain), 0);
        assert_eq!(olders("jam", AcquireRelease, AcquireRelease), 0);
        assert_eq!(olders("jam", Plain, AcquireRelease), 1);
        assert_eq!(olders("views", Plain, AcquireRelease), 1);
    }

    /// What a program's loads can give, in the order of its threads. An access is `x=1.rel`, `x.acq` or `x+1.rel` (a
    /// compare-and-swap to one more, whose old value counts as loaded); without an ending it is plain. A word alone is a fence.
    fn seen(memory: Memory, program: &str) -> BTreeSet<String> {
        let threads: Vec<Vec<&str>> = program.split('|').map(|t| t.split(';').map(str::trim).collect()).collect();
        let mut m = memory;
        (1..threads.len() as u32).for_each(|t| m.begin(0, t));
        let mut out = BTreeSet::new();
        let mut to_do = vec![(m, vec![0; threads.len()], vec![String::new(); threads.len()])];
        while let Some((m, at, seen)) = to_do.pop() {
            if at.iter().zip(&threads).all(|(at, ops)| *at == ops.len()) {
                out.insert(seen.concat());
            }
            for (t, ops) in threads.iter().enumerate().filter(|(t, ops)| at[*t] < ops.len()) {
                let (what, ending) = ops[at[t]].split_once('.').unwrap_or((ops[at[t]], ""));
                let a = if what.starts_with('x') { X } else { Y };
                let order = match ending {
                    "" => Plain,
                    "acq" | "rel" => AcquireRelease,
                    _ => Volatile,
                };
                let (mut done, thread) = (vec![], t as u32);
                if let Some((_, v)) = what.split_once('=') {
                    let mut m = m.clone();
                    m.store(thread, a, 4, v.parse().unwrap(), order);
                    done.push((m, None));
                } else if what.ends_with("+1") {
                    let (mut m, was) = (m.clone(), m.at(a, 4));
                    let order = match ending {
                        "" => Swaps::Plain,
                        "acq" => Swaps::Acquire,
                        "rel" => Swaps::Release,
                        _ => Swaps::Volatile,
                    };
                    m.swap_so(thread, &Swap { order, ..Swap::whole(a, 4, was, was + 1) }, 0);
                    done.push((m, Some(was)));
                } else if what.len() > 1 {
                    let mut m = m.clone();
                    match what {
                        "full" => m.fence(thread),
                        "acquire" => m.load_fence(thread),
                        _ => m.store_fence(thread, Stays::All),
                    }
                    done.push((m, None));
                } else {
                    for older in 0..=m.older(thread, a, 4, order, 0) {
                        let mut m = m.clone();
                        let v = m.load(thread, a, 4, order, 0, false, older);
                        done.push((m, Some(v)));
                    }
                }
                for (m, v) in done {
                    let (mut at, mut seen) = (at.clone(), seen.clone());
                    at[t] += 1;
                    seen[t].extend(v.map(|v| v.to_string()));
                    to_do.push((m, at, seen));
                }
            }
        }
        out
    }

    /// What to expect was worked out beforehand from the rules in "A Formalization of Java's Concurrent Access Modes".
    #[test]
    fn small_programs_give_what_javas_access_modes_allow() {
        let programs = [
            // Is what was stored before the flag there for who sees the flag?
            ("x=1; y=1 | y; x", "10", true),
            ("x=1; y=1.rel | y; x", "10", true),
            ("x=1; y=1 | y.acq; x", "10", true),
            ("x=1; y=1.rel | y.acq; x", "10", false),
            ("x=1; y=1.vol | y.vol; x", "10", false),
            ("x=1; release; y=1 | y; acquire; x", "10", false),
            ("x=1; release; y=1 | y; x", "10", true),
            ("x=1; full; y=1 | y; full; x", "10", false),
            // A later plain store to the flag hands nothing over.
            ("x=1; y=1.rel; y=2 | y.acq; x", "20", true),
            // A flag set by a compare-and-swap, and one that is taken by it.
            ("x=1; y+1 | y.acq; x", "010", true),
            ("x=1; y+1.acq | y.acq; x", "010", true),
            ("x=1; y+1.rel | y.acq; x", "010", false),
            ("x=1; y+1.vol | y.acq; x", "010", false),
            ("x=1; y=1.rel | y+1; x", "10", true),
            ("x=1; y=1.rel | y+1.rel; x", "10", true),
            ("x=1; y=1.rel | y+1.acq; x", "10", false),
            ("x=1; y=1.rel | y+1.vol; x", "10", false),
            // Each stores, and then looks at the other's.
            ("x=1.rel; y.acq | y=1.rel; x.acq", "00", true),
            ("x=1.vol; y.vol | y=1.vol; x.vol", "00", false),
            ("x=1; full; y | y=1; full; x", "00", false),
            ("x=1; release; y | y=1; release; x", "00", true),
            // Two stores, seen in two orders.
            ("x=1.rel | y=1.rel | x.acq; y.acq | y.acq; x.acq", "1010", true),
            ("x=1.vol | y=1.vol | x.vol; y.vol | y.vol; x.vol", "1010", false),
            ("x=1 | y=1 | x; full; y | y; full; x", "1010", false),
            // One place: nobody goes back, and all agree.
            ("x=1 | x; x", "10", false),
            ("x=1; x=2 | x; x", "21", false),
            ("x=1 | x=2 | x; x | x; x", "1221", false),
            // Each loads, and then stores for the other.
            ("x.acq; y=1.rel | y.acq; x=1.rel", "11", false),
        ];
        for (program, given, is_allowed) in programs {
            assert_eq!(seen(Memory::jam(), program).contains(given), is_allowed, "{program}: {given}");
        }
    }

    /// Where `jam` isn't as the paper has it: `docs/reference/emulated/memory.md` tells of these.
    #[test]
    fn what_differs_from_the_rules_of_javas_access_modes() {
        // The rules allow it: plain loads can be put off.
        assert!(!seen(Memory::jam(), "x; y=1 | y; x=1").contains("11"));
        // They don't, and HotSpot on ARM does it: a plain load goes before a volatile store.
        assert!(seen(Memory::jam(), "x=1.vol; y | y=1.vol; x").contains("00"));
        // Nor do they allow this, which ARMv8.0 does: a plain store is seen before that of the compare-and-swap that it follows.
        assert!(seen(Memory::jam(), "x+1.vol; y=1 | y.acq; x").contains("010"));
    }

    /// A String's bytes: who has the String has its array, and so what is in that.
    #[test]
    fn what_was_there_before_a_constructors_end_is_seen_through_two_references() {
        let (published, object, array) = (X, Y, Y + 0x100);
        for name in ["views", "jam", "arm", "power", "armv7"] {
            let (mut m, none) = (Memory::named(name).unwrap(), Known::default());
            (1..3).for_each(|t| m.begin(0, t));
            m.write(1, array, 4, 7, Plain, none, none, 0);
            m.write(1, object, 4, array as i64, Plain, none, none, 0);
            m.fences(1, Fences::Stores(crate::memory::hotspot::Stays::Final), 0);
            m.write(1, published, 4, object as i64, Plain, none, none, 0);
            let (o, known) = m.read(2, published, 4, Plain, 0, true, none, 0);
            assert_eq!(o, object as i64);
            assert_eq!(m.ways_to_load(2, object, 4, Plain, o, known), 1, "{name}");
            let (a, known) = m.read(2, object, 4, Plain, o, true, known, 0);
            for way in 0..m.ways_to_load(2, a as u64, 4, Plain, a, known) {
                assert_eq!(m.clone().read(2, a as u64, 4, Plain, a, false, known, way).0, 7, "{name}, {way}");
            }
        }
    }

    /// Or the last value of all would be another for one than for the others.
    #[test]
    fn a_store_on_its_way_on_power_doesnt_come_after_what_the_kernel_put_there() {
        let (mut m, none) = (Memory::named("power").unwrap(), Known::default());
        (1..3).for_each(|t| m.begin(0, t));
        m.write(1, X, 4, 1, Plain, none, none, 1);
        m.kernel_stores(None, X, &7i32.to_le_bytes());
        while let Some((n, t)) = m.power().unwrap().can_reach().first().copied() {
            assert!(m.reaches(n, t));
        }
        assert_eq!([0, 1, 2].map(|t| m.seen(t, X, 4)), [7; 3]);
    }

    /// The other's store is out and hasn't come here: the thread can't see that it fails, nor store.
    #[test]
    fn a_compare_and_swap_on_power_that_can_only_send_its_barrier_isnt_done_by_that() {
        let mut m = Memory::named("power").unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        let none = Known::default();
        let of = |new| Swap { address: none, known: none, ..Swap::whole(X, 4, 0, new) };
        let alone = m.ways_to_swap(1, &of(1));
        assert_eq!((alone, m.swap_so(1, &of(1), 1).0), (2, 0));
        assert_eq!((m.seen(1, X, 4), m.seen(2, X, 4), m.ways_to_swap(2, &of(2))), (1, 0, 1));
        assert!(m.is_only_a_barrier(2, &Request::Swap(of(2)), 0));
        let n = m.power().unwrap().can_reach().iter().find(|r| r.1 == 2).unwrap().0;
        assert!(m.reaches(n, 2));
        assert_eq!(m.swap_so(2, &of(2), 0).0, 1);
    }

    #[test]
    fn a_constructors_barrier_on_32_bit_arm_is_there_but_with_the_quirk() {
        for (bare, count) in [(true, 0), (false, 1)] {
            let mut m = Memory::named("armv7-interpreted").unwrap();
            m.for_jdk(25);
            m.has_bare_final_fields(bare);
            let (Backend::Arm { code, .. } | Backend::Power { code, .. }) = &m.backend else { panic!("not ARM") };
            assert_eq!(code.all.store_fence(Stays::Final).len(), count);
        }
    }

    /// It stood before a volatile store whose barrier had gone out, and did it in order. The next one has a barrier too.
    #[test]
    fn a_barrier_of_power_that_went_out_before_a_time_in_order_is_none_of_a_later_store() {
        let mut m = Memory::named("power").unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        let none = Known::default();
        // Another store is on its way, so the barrier can go out by itself: the last way there is.
        let sends_barrier = |m: &mut Memory, v| {
            m.write(1, Y, 4, v, Plain, none, none, 1);
            let way = m.ways_to_store(1, X, 4, Volatile, none, none) - 1;
            m.write(1, X, 4, v, Volatile, none, none, way);
            m.power().unwrap().is_ahead(1, X)
        };
        assert!(sends_barrier(&mut m, 1) && m.at(X, 4) == 0);
        m.settle();
        m.in_order(true);
        m.write(1, X, 4, 1, Volatile, none, none, 0);
        assert_eq!((m.at(X, 4), m.ways_to_load(2, X, 4, Plain, 0, none)), (1, 1));
        m.in_order(false);
        assert!(!m.power().unwrap().is_ahead(1, X), "that one is for the store that was done meanwhile");
        assert!(sends_barrier(&mut m, 2) && m.at(X, 4) == 1);
    }

    #[test]
    fn a_light_barrier_on_power_brings_nothing_to_others_by_itself() {
        for (kind, there) in [(Fences::Stores(Stays::Final), 0), (Fences::Loads, 0), (Fences::Full, 1)] {
            let mut m = Memory::named("power").unwrap();
            (1..3).for_each(|t| m.begin(0, t));
            m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), 1);
            m.fences(1, kind, 0);
            assert_eq!(m.seen(2, X, 4), there, "{kind:?}");
        }
    }

    /// The thread stays before its volatile load until all have what the sync before that holds back.
    #[test]
    fn a_sync_can_go_out_and_take_its_time_before_a_volatile_load_on_power() {
        let mut m = Memory::named("power").unwrap();
        (1..3).for_each(|t| m.begin(0, t));
        let none = Known::default();
        // Its own thread alone has it.
        assert_eq!(m.ways_to_store(1, X, 4, Plain, none, none), 2);
        m.write(1, X, 4, 1, Plain, none, none, 1);
        assert_eq!((m.seen(1, X, 4), m.seen(2, X, 4), m.at(X, 4)), (1, 0, 0));
        let load = Request::Load { at: Y, size: 4, order: Volatile, base: 0, leads: false, address: none };
        let ways = m.ways_to_load(1, Y, 4, Volatile, 0, none);
        assert!(m.is_only_a_barrier(1, &load, ways - 1) && !m.is_only_a_barrier(1, &load, 0));
        m.sends_barrier(1, &load, ways - 1);
        assert_eq!(m.ways_to_load(1, Y, 4, Volatile, 0, none), 0);
        while let Some((n, t)) = m.power().unwrap().can_reach().first().copied() {
            assert_eq!(m.ways_to_load(1, Y, 4, Volatile, 0, none), 0);
            assert!(m.reaches(n, t));
        }
        // It has gone out: there isn't another.
        assert_eq!(m.ways_to_load(1, Y, 4, Volatile, 0, none), 1);
        assert_eq!((m.at(X, 4), m.seen(2, X, 4)), (1, 1));
    }

    /// Which of a monitor's comings and goings are full barriers in HotSpot's port for 32-bit ARM.
    #[test]
    fn on_32_bit_arm_only_jdk_25_has_a_barrier_at_entering_a_monitor_again() {
        let there = |jdk, does: &dyn Fn(&mut Memory)| {
            let mut m = Memory::named("armv7").unwrap();
            m.for_jdk(jdk);
            (1..3).for_each(|t| m.begin(0, t));
            m.enter(1, 100);
            // Its own thread alone has it.
            m.write(1, X, 4, 1, Plain, Known::default(), Known::default(), 1);
            does(&mut m);
            m.seen(2, X, 4)
        };
        for jdk in [21, 25] {
            assert_eq!(there(jdk, &|m| m.enter(1, 200)), 1);
            assert_eq!(there(jdk, &|m| m.leave(1, 100, 0)), 1);
            assert_eq!(there(jdk, &|m| m.enters_again(1)), (jdk == 25) as i64);
        }
    }
}
