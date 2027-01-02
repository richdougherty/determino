//! What a 64-bit ARM processor does with loads, stores and barriers on ordinary memory. Nothing here knows of Java.
//!
//! There is one memory: a store that one other thread sees, all can. What is odd about ARM happens inside each thread,
//! whose instructions may act in another order than the program's. A thread here comes to them in the program's order all
//! the same, and has the same outcomes: what a processor does early, is done late here, on memory as it was.
//!
//! - Every store that goes out has a number, its moment. A load takes memory as it was at a moment of its choice, from
//!   the last thing that holds it back (its floor) until now.
//! - A store goes out now, or is put off, and the thread goes on. So may a load, as long as its value isn't needed: that
//!   is how a store passes an earlier load.
//! - An atomic instruction is a load and a store. Its store can be put off by itself, and then nobody else can store
//!   there until it is done; or the whole is put off.
//!
//! The rules are Arm's (the manual's B2.3, and its model for herd7), worked out as steps in a program of ours that was
//! compared with herd7; the tests here have programs with their outcomes from there.
//!
//! It is the model of RISC-V too (the unprivileged manual, chapter "RVWMO"), whose processors keep the same pairs of
//! accesses in order. Two things differ: it has more kinds of barriers, and a thread can't load what its own atomic
//! instruction stores until all others can.

use determino_base::shared::Pieces;
use determino_base::sparse::Sparse;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// How many stores had gone out. 64 bits, so that no run comes to the end of them.
pub type Moment = u64;

/// A number that is made of loaded ones: when the last of those was read, or which load it still waits for.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Default, Serialize, Deserialize)]
pub struct Known(u64);

const OPEN: u64 = 1 << 63;
/// Of the numbers of what is still to come, those of what the guest makes of loads.
const MADE: u64 = 1 << 62;

impl Known {
    pub fn at(m: Moment) -> Known {
        Known(m)
    }

    /// The load that it is still to come from.
    pub fn open(self) -> Option<u64> {
        (self.0 & OPEN != 0).then_some(self.0 & !OPEN)
    }

    /// Of a load that is still to come.
    pub fn of_load(number: u64) -> Known {
        Known(OPEN | number)
    }

    /// What the guest makes of loads that are still to come, by a number of its own.
    pub fn made(number: u64) -> Known {
        Known(OPEN | MADE | number)
    }

    pub fn moment(self) -> Moment {
        debug_assert!(self.open().is_none(), "a value that isn't known");
        self.0
    }

    /// Of a number made from both. An open one stays open: whoever asks for it has to see to that first.
    pub fn and(self, o: Known) -> Known {
        Known(self.0.max(o.0))
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub enum Barrier {
    /// DMB: all before it, before all after it.
    Full,
    /// DMB LD: loads before it, before all after it.
    Loads,
    /// DMB ST: stores before it, before stores after it.
    Stores,
    /// Only on POWER, `lwsync`: see [`crate::power`].
    Light,
    /// Only on RISC-V, `fence rw,w`: all before it, before stores after it.
    ToStores,
    /// Only on RISC-V, `fence w,r`: stores before it, before loads after it.
    StoresToLoads,
    /// Only on RISC-V, `fence w,rw`: stores before it, before all after it.
    FromStores,
}

impl Barrier {
    /// Whether loads before it are before what it holds back.
    fn has_loads_before(self) -> bool {
        matches!(self, Barrier::Full | Barrier::Loads | Barrier::Light | Barrier::ToStores)
    }

    fn has_stores_before(self) -> bool {
        self != Barrier::Loads
    }

    /// Whether it holds back loads after it.
    pub fn holds_loads(self) -> bool {
        !matches!(self, Barrier::Stores | Barrier::ToStores)
    }

    fn holds_stores(self) -> bool {
        self != Barrier::StoresToLoads
    }

    /// Whether nothing after it goes on without what is before it.
    pub fn holds_all(self) -> bool {
        self.holds_loads() && self.holds_stores()
    }
}

/// Bytes of one cell of eight: accesses are aligned, so each is within one.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub struct Part {
    pub cell: u64,
    /// A bit for each byte.
    pub mask: u8,
}

impl Part {
    pub fn of(at: u64, size: u8) -> Part {
        debug_assert!(matches!(size, 1 | 2 | 4 | 8) && at.is_multiple_of(size as u64), "{size} bytes at {at}");
        Part { cell: at / 8, mask: (((1u16 << size) - 1) << (at % 8)) as u8 }
    }

    /// Where it begins.
    pub fn at(self) -> u64 {
        8 * self.cell + self.mask.trailing_zeros() as u64
    }

    fn has(self, byte: usize) -> bool {
        self.mask >> byte & 1 != 0
    }

    pub fn bytes(self) -> impl Iterator<Item = usize> {
        (0..8).filter(move |b| self.has(*b))
    }

    pub fn over(self, o: Part) -> bool {
        self.cell == o.cell && self.mask & o.mask != 0
    }

    pub fn size(self) -> u8 {
        self.mask.count_ones() as u8
    }

    /// These bytes of the cell, as a number without a sign.
    pub fn cut(self, cell: u64) -> i64 {
        let from = 8 * self.mask.trailing_zeros();
        (cell >> from & u64::MAX >> (64 - 8 * self.mask.count_ones())) as i64
    }

    /// The cell with this in these bytes.
    pub fn put(self, cell: u64, value: i64) -> u64 {
        let from = 8 * self.mask.trailing_zeros();
        let these = (u64::MAX >> (64 - 8 * self.mask.count_ones())) << from;
        cell & !these | (value as u64) << from & these
    }
}

#[derive(Clone, PartialEq, Eq, Hash, Debug, Default, Serialize, Deserialize)]
pub struct Arm {
    /// The processor is a RISC-V one.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    riscv: bool,
    /// A second thread has begun. Until then memory is what it is, and nothing is put off.
    several: bool,
    now: Moment,
    /// By cell, the stores that went out since, in their order; the first is what was there before.
    history: Pieces<Vec<Store>>,
    /// When each lock was let go last.
    locks: BTreeMap<u64, Moment>,
    /// Of the threads that haven't ended.
    cores: Sparse<Core>,
    /// Cells from here on are of files that another process has mapped too.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    shared_from: Option<u64>,
    /// What `now` was when all threads had seen all last.
    #[serde(default, skip_serializing_if = "is_zero")]
    settled: Moment,
    /// When another process stored to one of those last.
    #[serde(default, skip_serializing_if = "is_zero")]
    elsewhere: Moment,
}

fn is_zero(m: &Moment) -> bool {
    *m == 0
}

#[derive(Clone, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
struct Store {
    moment: Moment,
    by: u32,
    mask: u8,
    /// The whole cell after it.
    cell: u64,
    /// Each so many, by byte: the place in the history of the last store to it before this one.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    before: Option<Box<[u32; 8]>>,
}

impl Store {
    /// What was there before all of them, which counts as a store to every byte.
    fn first(cell: u64) -> Store {
        Store { moment: 0, by: u32::MAX, mask: 0xff, cell, before: None }
    }
}

/// Adds the newest store to a cell, after the first one.
fn add(history: &mut Vec<Store>, mut s: Store) {
    // So often that a look back is short, and so seldom that it takes little room.
    const EACH: usize = 64;
    if history.len().is_multiple_of(EACH) {
        let last = |byte: usize| last_to(history, 1 << byte).expect("the first is to all") as u32;
        s.before = Some(Box::new(std::array::from_fn(last)));
    }
    history.push(s);
}

/// The place of the last store to any of these bytes. It doesn't look at all that came after it: a thread can store to one
/// field again and again while the other in its cell stays as it was.
fn last_to(history: &[Store], mask: u8) -> Option<usize> {
    let mut next = history.len();
    while let Some(s) = history[..next].last() {
        if s.mask & mask != 0 {
            return Some(next - 1);
        }
        next = match &s.before {
            Some(b) => (0..8).filter(|n| mask >> n & 1 != 0).map(|n| b[n] as usize + 1).max().unwrap_or(0),
            None => next - 1,
        };
    }
    None
}

/// The stores to some of these bytes from this place on, the newest first.
fn stores_to(history: &[Store], mask: u8, from: usize) -> impl Iterator<Item = &Store> {
    let mut next = history.len();
    std::iter::from_fn(move || {
        next = last_to(&history[..next], mask).filter(|n| *n >= from)?;
        Some(&history[next])
    })
}

/// What a processor has to know of its thread's past.
#[derive(Clone, PartialEq, Eq, Hash, Debug, Default, Serialize, Deserialize)]
struct Core {
    /// No later load takes memory from before this: for barriers and acquiring loads.
    floor: Moment,
    /// Nor an acquiring one from before this, its last releasing store.
    released: Moment,
    /// The latest moment that a load took, and that a store went out.
    loaded: Moment,
    stored: Moment,
    /// Of cells that others stored to: what is needed until the floor is above it.
    places: Pieces<Place>,
    /// The latest moment in those.
    latest: Moment,
    /// What was put off, in the program's order, and barriers that it is before.
    put_off: Vec<Deferred>,
    next: u64,
    /// What was read and stored since it began to note that, by when.
    noted: Vec<Vec<(Part, Moment)>>,
}

#[derive(Clone, PartialEq, Eq, Hash, Debug, Default, Serialize, Deserialize)]
struct Place {
    /// Of each byte, the latest moment at which it was read.
    read: [Moment; 8],
    /// The thread's own last store to it that went out: when, and from when on it could take that value itself.
    own: [(Moment, Moment); 8],
    /// The same for an acquiring load: it waits for an atomic instruction's own load.
    own_acquired: [Moment; 8],
    values: [u8; 8],
}

/// Something that was put off, or a barrier that something put off is before.
#[derive(Clone, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub enum Deferred {
    Barrier(Barrier),
    Load(Open),
    Store {
        number: u64,
        part: Part,
        /// What it will store, if that isn't open.
        value: i64,
        known: Known,
        /// Of its address, which is known.
        address: Known,
        releases: bool,
        /// Of an atomic instruction, whose load took this moment. Until it is done nobody else stores to its place.
        loaded: Option<Moment>,
    },
    /// An atomic instruction of which nothing is done yet.
    Swap {
        load: Open,
        swap: Swap,
        address: Known,
    },
    /// A releasing store to something that isn't in this memory: a lock is let go, by its number.
    LetsGo(u64),
    /// The same by a plain store, which waits for no load before it.
    Frees(u64),
}

/// How an atomic instruction, or a loop of a load-exclusive and a store-exclusive, holds back what is around it.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub struct Atomic {
    /// Its load does, as LDAR.
    pub acquires: bool,
    /// Its store does, as STLR.
    pub releases: bool,
    /// One instruction. If it acquires and releases, what is after it waits for its store too. In a loop it doesn't; and
    /// stores after a loop wait for its load, as there is a branch between.
    pub single: bool,
    /// A loop that isn't gone through again when the store-exclusive fails, which it may for no reason.
    pub weak: bool,
}

impl Atomic {
    fn how(self) -> Loads {
        if self.acquires {
            Loads::Acquires
        } else {
            Loads::Plain
        }
    }

    /// Whether everything after it waits for all of it.
    pub fn is_barrier(self) -> bool {
        self.single && self.acquires && self.releases
    }
}

/// A compare-and-swap: if the old number is there, stores the new one.
#[derive(Clone, Copy, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub struct Swap {
    pub old: i64,
    pub new: i64,
    /// Of the new one.
    pub known: Known,
    pub how: Atomic,
    /// Its result is what was there; if not, whether it stored.
    pub tells: bool,
}

impl Swap {
    fn result(self, w: Way) -> i64 {
        match w {
            Way::Whole(r) | Way::Loads(r) | Way::Fails(r) if self.tells => r.value,
            w @ Way::Whole(_) | w @ Way::Loads(_) | w @ Way::Fails(_) => !matches!(w, Way::Fails(_)) as i64,
        }
    }
}

/// What a compare-and-swap can do.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Way {
    /// Loads and stores.
    Whole(Read),
    /// Loads, and will store: that is put off.
    Loads(Read),
    /// Stores nothing.
    Fails(Read),
}

#[derive(Clone, PartialEq, Eq, Hash, Debug, Serialize, Deserialize)]
pub struct Open {
    pub number: u64,
    pub part: Part,
    pub floor: Moment,
    /// The latest moment at which a load before it read some of its bytes.
    pub read: Moment,
    /// Loads after it that read some of its bytes: which bytes, from where, and when.
    pub passed: Vec<(Part, [Source; 8], Moment)>,
}

/// The moment of the store that a byte came from; or of one that is still put off its number, beyond all moments.
type Source = Moment;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Read {
    pub value: i64,
    pub moment: Moment,
    from: [Source; 8],
}

/// How a load holds back what comes after it, and is held back.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Loads {
    /// LDR.
    Plain,
    /// LDAR, and the load of an atomic instruction with acquire that then stores nothing.
    Acquires,
}

impl Arm {
    pub fn riscv() -> Arm {
        Arm { riscv: true, ..Arm::default() }
    }

    pub fn is_riscv(&self) -> bool {
        self.riscv
    }

    fn core(&mut self, t: u32) -> &mut Core {
        debug_assert!(!self.has_ended(t), "nothing is asked of a thread that has ended");
        self.cores.or_default(t)
    }

    /// It reads and stores nothing any more.
    pub fn ends(&mut self, t: u32) {
        debug_assert!(self.core(t).put_off.is_empty());
        self.cores.retain(|o, _| o != t);
    }

    pub fn has_ended(&self, t: u32) -> bool {
        t < self.cores.ever() && self.cores.get(t).is_none()
    }

    fn cores(&self) -> impl Iterator<Item = (u32, &Core)> {
        self.cores.numbered()
    }

    /// The thread begins, and has seen all; who starts it has nothing put off.
    pub fn begin(&mut self, by: u32, t: u32) {
        self.several = true;
        self.core(by);
        self.sees_all(t);
    }

    /// Another process has mapped a file that this one has: it stores to cells from there on.
    pub fn shares_from(&mut self, cell: u64) {
        self.several = true;
        self.core(0);
        self.shared_from = Some(cell);
    }

    fn is_shared(&self, part: Part) -> bool {
        self.shared_from.is_some_and(|from| part.cell >= from)
    }

    /// Whether some thread's atomic instruction has loaded from a cell from there on, and is still to store.
    pub fn keeps_any(&self, from: u64) -> bool {
        let is = |l: &Deferred| matches!(l, Deferred::Store { part, loaded: Some(_), .. } if part.cell >= from);
        self.cores().flat_map(|(_, c)| &c.put_off).any(is)
    }

    /// The thread called the kernel: what other processes stored before is before what it loads next.
    pub fn sees_elsewhere(&mut self, t: u32) {
        let last = self.elsewhere;
        self.core(t).rise(last);
    }

    /// An atomic instruction that acquires, on the last value of something: whatever went out is before it.
    pub fn sees_all(&mut self, t: u32) {
        let now = self.now;
        self.core(t).rise(now);
    }

    /// The cells with a history, and which of its bytes each store was to. The first of a cell is what was there before.
    pub fn stores(&self) -> impl Iterator<Item = (u64, u8)> + '_ {
        self.history.iter().flat_map(|(cell, all)| all.iter().skip(1).map(move |s| (*cell, s.mask)))
    }

    pub fn put_off(&self, t: u32) -> &[Deferred] {
        self.cores.get(t).map_or(&[], |c| &c.put_off)
    }

    pub fn barrier(&mut self, t: u32, b: Barrier) {
        let c = self.core(t);
        c.rise(c.behind(b));
        if c.put_off.iter().any(|l| l.before(b)) {
            c.put_off.push(Deferred::Barrier(b));
        }
    }

    /// The ways a load can go now, the last store first: none if something that was put off holds it back.
    /// `behind`: barriers that come right before it.
    pub fn reads(&self, t: u32, part: Part, address: Known, behind: &[Barrier], how: Loads, last: u64) -> Vec<Read> {
        let Some(c) = self.cores.get(t).filter(|_| self.several) else {
            return vec![Read { value: part.cut(last), moment: 0, from: [0; 8] }];
        };
        let loads = behind.iter().filter(|b| b.holds_loads());
        if loads.clone().any(|b| c.put_off.iter().any(|l| l.before(*b))) {
            return vec![];
        }
        let mut floor = loads.map(|b| c.behind(*b)).max().unwrap_or(0).max(c.floor).max(address.moment());
        if how == Loads::Acquires {
            floor = floor.max(c.released);
        }
        let held = c.put_off.iter().any(|l| match l {
            Deferred::Barrier(b) => b.holds_loads(),
            l @ Deferred::Load(_)
            | l @ Deferred::Store { .. }
            | l @ Deferred::Swap { .. }
            | l @ Deferred::LetsGo(_)
            | l @ Deferred::Frees(_) => l.releases() && how == Loads::Acquires,
        });
        if held {
            return vec![];
        }
        if c.put_off.is_empty() && !self.history.contains_key(&part.cell) {
            // Most loads: nobody has stored there since all threads saw the same.
            let read = Read { value: part.cut(last), moment: floor, from: [0; 8] };
            debug_assert_eq!(self.ways(t, 0, part, how, floor, c.read(part), &[], last), [read]);
            return vec![read];
        }
        let read = c.read(part);
        let mut ways = self.ways(t, c.put_off.len(), part, how, floor, read, &[], last);
        ways.retain(|r| self.leaves_all_a_way(t, c.put_off.len(), part, r, last));
        ways
    }

    /// How many of the stores to some of these bytes went out after those that a load took its value from.
    pub fn skips(&self, part: Part, r: &Read) -> usize {
        let from = part.bytes().map(|b| r.from[b]).max().unwrap_or(0);
        // One of the thread's own that isn't out.
        if from & OPEN != 0 {
            return 0;
        }
        let history = self.history.get(&part.cell).map_or(&[][..], |h| h);
        history.iter().skip(1).filter(|s| s.mask & part.mask != 0 && s.moment > from).count()
    }

    /// Whether each load over some of these bytes that was put off can still be done some time, if the one in this place, or a new
    /// one behind all, takes that. Say a long was put off, the int before it read the new lower half, and the int after it now
    /// takes the old upper half, though memory had the new one first: no moment has what the long would need. A processor
    /// does the last load again then, so it never took that.
    fn leaves_all_a_way(&self, t: u32, n: usize, part: Part, r: &Read, last: u64) -> bool {
        #[cfg(test)]
        if tests::OFFERS_ALL.get() {
            return true;
        }
        let put_off = self.put_off(t);
        put_off.iter().enumerate().all(|(i, l)| {
            let (Deferred::Load(o) | Deferred::Swap { load: o, .. }) = l else { return true };
            // With one size the other can take the same, if that isn't from before what its address comes from.
            let is_alike = o.part == part && o.floor <= r.moment && o.passed.iter().all(|p| p.0 == part);
            if i == n || !o.part.over(part) || is_alike {
                return true;
            }
            // What it waits for itself, or whose value is still to come, is not known yet.
            let is_open = |l: &Deferred| match l {
                Deferred::Swap { load, .. } => load.part.over(o.part),
                Deferred::Store { part, known, .. } => part.over(o.part) && known.open().is_some(),
                Deferred::Barrier(_) | Deferred::Load(_) | Deferred::LetsGo(_) | Deferred::Frees(_) => false,
            };
            if put_off[..i].iter().any(is_open) {
                return true;
            }
            let (mut read, mut passed) = (o.read, o.passed.clone());
            match i > n {
                true => read = read.max(r.moment),
                false => passed.push((part, r.from, r.moment)),
            }
            let ways = self.ways(t, i, o.part, Loads::Plain, o.floor, read, &passed, last);
            match l {
                // It stores on the last value there is, or finds another than it wants.
                Deferred::Swap { swap: s, .. } => {
                    let old = o.part.cut(o.part.put(0, s.old));
                    ways.iter().any(|w| w.value != old || s.how.weak || self.is_the_last(o.part, w))
                }
                Deferred::Barrier(_)
                | Deferred::Load(_)
                | Deferred::Store { .. }
                | Deferred::LetsGo(_)
                | Deferred::Frees(_) => !ways.is_empty(),
            }
        })
    }

    /// Whether nothing has been stored to these bytes since what was read of them.
    fn is_the_last(&self, part: Part, r: &Read) -> bool {
        let history = self.history.get(&part.cell).map_or(&[][..], |h| h);
        part.bytes()
            .all(|b| r.from[b] & OPEN != 0 || r.from[b] == last_to(history, 1 << b).map_or(0, |n| history[n].moment))
    }

    /// Of a load in this place among what was put off.
    #[allow(clippy::too_many_arguments)]
    fn ways(
        &self,
        t: u32,
        before: usize,
        part: Part,
        how: Loads,
        floor: Moment,
        read: Moment,
        passed: &[(Part, [Source; 8], Moment)],
        last: u64,
    ) -> Vec<Read> {
        let c = self.cores.living(t);
        let history = self.history.get(&part.cell).map_or(&[][..], |h| h);
        // Simple: Arm's model lets a load take the value of an atomic instruction that hasn't loaded yet, on the bet that
        // it will store. Here it waits, or is put off too.
        if c.put_off[..before].iter().any(|l| matches!(l, Deferred::Swap { load, .. } if load.part.over(part))) {
            return vec![];
        }
        // Its own stores that others don't see yet.
        let waits: Vec<_> = (0..before)
            .rev()
            .filter_map(|i| match &c.put_off[i] {
                // The place of what isn't known yet: the load waits until that store is out.
                Deferred::Store { number, part: p, value, loaded: Some(_), .. } if self.riscv && p.over(part) => {
                    Some((*number, *p, *value, Known::of_load(*number)))
                }
                Deferred::Store { number, part: p, value, known, address, loaded, .. } if p.over(part) => {
                    let loaded = loaded.filter(|_| how == Loads::Acquires).unwrap_or(0);
                    Some((*number, *p, *value, known.and(*address).and(Known::at(loaded))))
                }
                Deferred::Barrier(_)
                | Deferred::Load(_)
                | Deferred::Store { .. }
                | Deferred::Swap { .. }
                | Deferred::LetsGo(_)
                | Deferred::Frees(_) => None,
            })
            .collect();
        let place = c.places.get(&part.cell);
        let own_known = |p: &Place, b: usize| if how == Loads::Acquires { p.own_acquired[b] } else { p.own[b].1 };
        // Until its own last store went out, a load of the same bytes gives that store's value, whatever others stored by
        // then. It can from the moment on at which the value was known. Whether loads of one place would go backwards is
        // the same at all of these moments: only a store of another after that one, seen before, rules them out, and then it
        // rules out all. So where nothing passed the load, the floor and the moments at which the value was known, which are
        // looked at below, give all that the stores between can. A thread that stores to one place again and again would look
        // at each of its stores otherwise.
        let own = place.filter(|_| waits.is_empty() && passed.is_empty());
        let own = own.and_then(|p| part.bytes().map(|b| p.own[b].0).min()).unwrap_or(0);
        // At moments between these nothing changes.
        let mut moments = vec![floor];
        let later = |m: &Moment| *m > floor;
        // Their moments rise. A cell that is stored to all the time has very many, and few are after the floor.
        let after = history.partition_point(|s| s.moment <= floor || s.moment < own);
        moments.extend(stores_to(history, part.mask, after).map(|s| s.moment));
        moments.extend(waits.iter().filter(|w| w.3.open().is_none()).map(|w| w.3.moment()).filter(later));
        moments.extend(place.into_iter().flat_map(|p| part.bytes().map(|b| own_known(p, b))).filter(later));
        moments.sort_unstable();
        moments.dedup();
        let ways = |moments: &[Moment]| {
            let mut out: Vec<Read> = Vec::new();
            for &m in moments {
                let then = history.partition_point(|s| s.moment <= m).checked_sub(1);
                let (mut cell, mut from, mut can) = (then.map_or(last, |i| history[i].cell), [0; 8], true);
                for b in part.bytes() {
                    let own = place.map(|p| ((p.own[b].0, own_known(p, b)), p.values[b])).filter(|o| o.0 .0 > m);
                    let mut set = |value: u8| cell = cell & !(0xff << (8 * b)) | (value as u64) << (8 * b);
                    if let Some((i, p, value, known)) = waits.iter().find(|w| w.1.has(b)) {
                        can &= known.open().is_none() && known.moment() <= m;
                        set((p.put(0, *value) >> (8 * b)) as u8);
                        from[b] = OPEN | i;
                    } else if let Some(((out, known), value)) = own {
                        can &= known <= m;
                        set(value);
                        from[b] = out;
                    } else if let Some(i) = then {
                        from[b] = last_to(&history[..=i], 1 << b).map_or(0, |n| history[n].moment);
                    }
                }
                // Loads of one place don't go backwards: one before it that took a later moment has seen nothing newer, and
                // none after it that took an earlier one has seen something older.
                can &= m >= read || !self.newer(t, part, &from, read);
                can &= passed.iter().all(|(p, from, at)| *at > m || !self.newer(t, *p, from, m));
                if can && !out.iter().any(|r| r.from == from) {
                    out.push(Read { value: part.cut(cell), moment: m, from });
                }
            }
            out.reverse();
            out
        };
        #[cfg(debug_assertions)]
        if history.len() < 100 {
            let mut all: Vec<Moment> = history.iter().map(|s| s.moment).filter(later).chain(moments.clone()).collect();
            all.sort_unstable();
            all.dedup();
            debug_assert_eq!(ways(&moments), ways(&all));
        }
        #[cfg(test)]
        tests::LOOKED_AT.set(tests::LOOKED_AT.get() + moments.len());
        ways(&moments)
    }

    /// Whether others had stored to these bytes by then, after what was read of them.
    fn newer(&self, t: u32, part: Part, from: &[Source; 8], until: Moment) -> bool {
        let history = self.history.get(&part.cell).map_or(&[][..], |h| h);
        let first = part.bytes().map(|b| from[b]).min().unwrap_or(0);
        let up_to = |m: Moment| history.partition_point(|s| s.moment <= m);
        let (after, end) = (up_to(first), up_to(until));
        let mut others = stores_to(&history[..end], part.mask, after).filter(|s| s.by != t);
        others.any(|s| part.bytes().any(|b| s.mask >> b & 1 != 0 && s.moment > from[b]))
    }

    /// The load is done so.
    pub fn load(&mut self, t: u32, part: Part, how: Loads, r: Read) {
        if !self.several {
            return;
        }
        let has_history = self.history.contains_key(&part.cell);
        let c = self.core(t);
        for l in &mut c.put_off {
            if let Deferred::Load(o) | Deferred::Swap { load: o, .. } = l {
                if o.part.over(part) {
                    o.passed.push((part, r.from, r.moment));
                }
            }
        }
        c.has_read(part, r.moment, has_history);
        if how == Loads::Acquires {
            c.rise(r.moment);
        }
    }

    /// Whether an atomic instruction that acquires and doesn't release can be done: what comes before it may still be put
    /// off, but for a barrier and a releasing store.
    pub fn can_acquire(&self, t: u32) -> bool {
        !self.put_off(t).iter().any(|l| matches!(l, Deferred::Barrier(_)) || l.releases())
    }

    /// Of a compare-and-swap what can be done now, where `before` of what was put off are before it, and its load can go
    /// in these ways.
    fn swaps(&self, t: u32, before: usize, part: Part, s: Swap, reads: Vec<Read>, last: u64) -> Vec<Way> {
        let old = part.cut(part.put(0, s.old));
        let mut out = vec![];
        // Nothing comes between its load and its store: it takes the last value that there is.
        let stores =
            reads.iter().find(|r| self.is_the_last(part, r)).filter(|r| r.value == old && !self.is_kept(t, part));
        if let Some(&r) = stores {
            let own = &self.put_off(t)[..before];
            let held = own.iter().any(|l| l.holds(part, s.how.releases));
            if s.known.open().is_none() && !held {
                debug_assert!(r.from.iter().all(|f| f & OPEN == 0) && (!self.several || part.cut(last) == old));
                out.push(Way::Whole(r));
            }
            // Simple: of a cell that other processes store to, the load and the store are one step.
            if self.several
                && !self.is_shared(part)
                && !s.how.is_barrier()
                && !(self.riscv && s.how.single)
                && !self.would_lock(t, before, part, s.how.releases)
            {
                out.push(Way::Loads(r));
            }
        }
        out.extend(reads.into_iter().filter(|r| r.value != old || s.how.weak).map(Way::Fails));
        out
    }

    /// What a compare-and-swap that the thread comes to can do. `behind`: barriers that come right before it.
    pub fn ways_to_swap(&self, t: u32, part: Part, address: Known, behind: &[Barrier], s: Swap, last: u64) -> Vec<Way> {
        let reads = self.reads(t, part, address, behind, s.how.how(), last);
        let mut ways = self.swaps(t, self.put_off(t).len(), part, s, reads, last);
        if !self.waits_behind(t, behind) {
            return ways;
        }
        ways.retain(|w| !matches!(w, Way::Whole(_)));
        ways
    }

    /// It does that, and gives its result, when that was known, and the cell if it stored.
    pub fn swap(
        &mut self,
        t: u32,
        part: Part,
        address: Known,
        s: Swap,
        w: Way,
        last: u64,
    ) -> (i64, Known, Option<u64>) {
        let r = self.read_by(s.how, w);
        self.load(t, part, s.how.how(), r);
        let mut after = None;
        match w {
            Way::Whole(_) => {
                let known = s.known.and(address);
                after = Some(self.store(t, part, s.new, known, s.how.releases, Some(r.moment), last));
                if s.how.is_barrier() {
                    self.sees_all(t);
                }
            }
            Way::Loads(_) => {
                self.put_off_store(t, part, address, s.new, s.known, s.how.releases, Some(r.moment));
                if self.riscv {
                    // The branch behind the store-conditional hangs on whether that stored, and stores wait for it.
                    self.core(t).put_off.push(Deferred::Barrier(Barrier::Stores));
                }
            }
            Way::Fails(_) => {}
        }
        (r.value, Known(r.moment), after)
    }

    /// What it reads, and when. An atomic instruction of RISC-V's is one access that loads and stores: what comes after its
    /// load comes after its store.
    fn read_by(&self, how: Atomic, w: Way) -> Read {
        let (Way::Whole(r) | Way::Loads(r) | Way::Fails(r)) = w;
        let is_one = self.riscv && self.several && how.single && matches!(w, Way::Whole(_));
        Read { moment: if is_one { self.now + 1 } else { r.moment }, ..r }
    }

    /// Whether the thread can go on without any of it. Not past a loop, whose branch the stores after it wait for.
    pub fn can_leave_swap(&self, t: u32, how: Atomic) -> bool {
        how.single && !how.acquires && self.can_leave_open(t)
    }

    pub fn leave_swap(&mut self, t: u32, part: Part, address: Known, swap: Swap) -> Known {
        let c = self.core(t);
        let load = c.open(part, address);
        let number = load.number;
        c.put_off.push(Deferred::Swap { load, swap, address });
        Known(OPEN | number)
    }

    /// Whether another thread's atomic instruction has loaded some of these bytes from what is there, and is still to
    /// store.
    fn is_kept(&self, t: u32, part: Part) -> bool {
        self.cores.numbers().any(|o| o != t && self.kept_by(o, part).is_some())
    }

    /// Which of the things that this thread put off keeps others from storing there.
    fn kept_by(&self, t: u32, part: Part) -> Option<usize> {
        let mut own = 0;
        for (i, l) in self.put_off(t).iter().enumerate() {
            if let Deferred::Store { part: p, loaded, .. } = l {
                if p.cell == part.cell {
                    // Bytes that it took from its own store are free until that is done.
                    if loaded.is_some() && p.mask & part.mask & !own != 0 {
                        return Some(i);
                    }
                    own |= p.mask;
                }
            }
        }
        None
    }

    /// Whether a store there, kept free for it from now on, would wait for ever: for its thread's earlier stores, of which
    /// one waits for another thread's atomic instruction, and so on back to this one. A processor would have the
    /// store-exclusive fail.
    fn would_lock(&self, t: u32, before: usize, part: Part, releases: bool) -> bool {
        // Bytes that its own thread is still to store to before it are free until then.
        let own = self.put_off(t)[..before].iter().filter_map(|l| l.stores()).filter(|s| s.0.cell == part.cell);
        let mask = own.fold(part.mask, |mask, (p, _)| mask & !p.mask);
        let kept = (mask != 0).then_some(Part { mask, ..part });
        let mut to_see = vec![(t, before, part, releases)];
        let mut seen = std::collections::BTreeSet::new();
        while let Some((o, n, p, releases)) = to_see.pop() {
            for (i, l) in self.put_off(o)[..n].iter().enumerate() {
                if !l.holds(p, releases) || !seen.insert((o, i)) {
                    continue;
                }
                let (p, releases) = match l {
                    Deferred::Barrier(b) => {
                        for (j, l) in self.put_off(o)[..i].iter().enumerate() {
                            if let (true, Some((p, releases))) = (l.before(*b), l.stores()) {
                                to_see.push((o, j + 1, p, releases));
                            }
                        }
                        continue;
                    }
                    l @ Deferred::Load(_)
                    | l @ Deferred::Store { .. }
                    | l @ Deferred::Swap { .. }
                    | l @ Deferred::LetsGo(_)
                    | l @ Deferred::Frees(_) => match l.stores() {
                        Some(s) => s,
                        None => continue,
                    },
                };
                // What it waits for in its own thread, and in others.
                to_see.push((o, i, p, releases));
                if o != t && kept.is_some_and(|k| p.over(k)) {
                    return true;
                }
                for u in self.cores.numbers().filter(|u| *u != o) {
                    if let Some(k) = self.kept_by(u, p) {
                        let (p, releases) = self.put_off(u)[k].stores().expect("it is one");
                        to_see.push((u, k, p, releases));
                    }
                }
            }
        }
        false
    }

    /// The thread takes a lock that isn't in this memory, and that nobody has. Whether it can now.
    pub fn can_take(&self, t: u32, how: Atomic) -> bool {
        if how.is_barrier() {
            self.put_off(t).is_empty()
        } else {
            // Its store may wait: nobody could see that but by wanting the lock.
            self.can_acquire(t)
        }
    }

    pub fn acquire_lock(&mut self, t: u32, lock: u64, how: Atomic) {
        // It loads what the last store there was, and that is all that it need have seen.
        let from = if how.is_barrier() { self.now } else { self.locks.get(&lock).copied().unwrap_or(0) };
        self.core(t).rise(from);
    }

    /// A lock is let go, and all that the thread did before is done.
    pub fn release_lock(&mut self, t: u32, lock: u64, how: Atomic) {
        self.let_go(t, lock);
        if how.is_barrier() {
            self.sees_all(t);
        }
    }

    fn let_go(&mut self, t: u32, lock: u64) {
        if self.several {
            self.locks.insert(lock, self.now);
        }
        self.has_let_go(t);
    }

    /// Something that isn't in this memory was let go by a releasing store, and that was the last thing to go out.
    pub fn has_let_go(&mut self, t: u32) {
        let now = self.now;
        let c = self.core(t);
        (c.released, c.stored) = (now, now);
    }

    /// A lock is let go by a plain store, and that was the last thing to go out: nothing is released by it.
    pub fn free_lock(&mut self, t: u32, lock: u64) {
        if self.several {
            self.locks.insert(lock, self.now);
        }
        let now = self.now;
        self.core(t).stored = now;
    }

    /// The thread goes on, and lets it go later.
    pub fn defer_unlock(&mut self, t: u32, lock: u64) {
        self.core(t).put_off.push(Deferred::LetsGo(lock));
    }

    /// The same where that is a plain store.
    pub fn defer_freeing(&mut self, t: u32, lock: u64) {
        self.core(t).put_off.push(Deferred::Frees(lock));
    }

    /// Whether some thread still has to let it go, though it has gone on.
    pub fn has_deferred_unlock(&self, lock: u64) -> bool {
        let lets_go = |l: &Deferred| matches!(l, Deferred::LetsGo(a) | Deferred::Frees(a) if *a == lock);
        self.cores().any(|(_, c)| c.put_off.iter().any(lets_go))
    }

    /// The threads that haven't ended.
    pub fn threads(&self) -> impl Iterator<Item = u32> + '_ {
        self.cores.numbers()
    }

    /// How many stores went out since all threads had seen all: so many are kept.
    pub fn kept(&self) -> u64 {
        self.now - self.settled
    }

    pub fn several(&self) -> bool {
        self.several
    }

    /// Whether going on without the load's value can make a difference: not where all that comes after waits for it.
    pub fn can_leave_open(&self, t: u32) -> bool {
        self.several && !self.put_off(t).iter().any(|l| matches!(l, Deferred::Barrier(b) if b.holds_all()))
    }

    /// The thread goes on without the load's value. Its number.
    pub fn leave_open(&mut self, t: u32, part: Part, address: Known) -> Known {
        let c = self.core(t);
        let load = c.open(part, address);
        let number = load.number;
        c.put_off.push(Deferred::Load(load));
        Known(OPEN | number)
    }

    /// Something waits behind one of these.
    fn waits_behind(&self, t: u32, behind: &[Barrier]) -> bool {
        behind.iter().any(|b| self.put_off(t).iter().any(|l| l.before(*b)))
    }

    /// Whether a store can go out as soon as the thread comes to it.
    pub fn can_store(&self, t: u32, part: Part, known: Known, behind: &[Barrier], releases: bool) -> bool {
        known.open().is_none()
            && !self.put_off(t).iter().any(|l| l.holds(part, releases))
            && !self.waits_behind(t, behind)
            && !self.is_kept(t, part)
    }

    /// `loaded`: it is an atomic instruction's, whose load took that moment.
    #[allow(clippy::too_many_arguments)]
    pub fn put_off_store(
        &mut self,
        t: u32,
        part: Part,
        address: Known,
        value: i64,
        known: Known,
        releases: bool,
        loaded: Option<Moment>,
    ) {
        let c = self.core(t);
        let number = c.number();
        c.put_off.push(Deferred::Store { number, part, value, known, address, releases, loaded });
    }

    /// A store goes out; `last` is the cell before it, and what comes back is the cell after it.
    #[allow(clippy::too_many_arguments)]
    pub fn store(
        &mut self,
        t: u32,
        part: Part,
        value: i64,
        known: Known,
        releases: bool,
        loaded: Option<Moment>,
        last: u64,
    ) -> u64 {
        let cell = part.put(last, value);
        if !self.several {
            return cell;
        }
        self.now += 1;
        let moment = self.now;
        let known = if self.riscv && loaded.is_some() { Known::at(moment) } else { known };
        let first = Store::first(last);
        let h = self.history.get_or_insert_with(part.cell, || vec![first]);
        add(h, Store { moment, by: t, mask: part.mask, cell, before: None });
        let c = self.core(t);
        c.stored = moment;
        c.latest = moment;
        if releases {
            c.released = moment;
        }
        let place = c.places.get_or_default(part.cell);
        for b in part.bytes() {
            place.own[b] = (moment, known.moment());
            place.own_acquired[b] = known.moment().max(loaded.unwrap_or(0));
            place.values[b] = (cell >> (8 * b)) as u8;
        }
        c.note(part, moment);
        cell
    }

    /// The ways in which what was put off as number `n` can be done now: one for a store, or as many as a load has.
    pub fn late(&self, t: u32, n: usize, last: impl Fn(u64) -> u64) -> usize {
        match self.put_off(t).get(n) {
            Some(Deferred::Load(_)) => self.late_reads(t, n, last).len(),
            Some(Deferred::Swap { .. }) => self.late_swaps(t, n, last).len(),
            Some(Deferred::Store { part, known, releases, .. }) => {
                let before = &self.cores.living(t).put_off[..n];
                let held = before.iter().any(|l| l.holds(*part, *releases)) || self.is_kept(t, *part);
                (known.open().is_none() && !held) as usize
            }
            Some(Deferred::LetsGo(_)) => (n == 0) as usize,
            // Loads before it may still be open. A store or a barrier before it leaves a barrier there that it waits
            // behind, as whoever puts it off has one of stores right before it.
            Some(Deferred::Frees(_)) => {
                let before = &self.cores.living(t).put_off[..n];
                before.iter().all(|l| matches!(l, Deferred::Load(_))) as usize
            }
            _ => 0,
        }
    }

    fn late_swaps(&self, t: u32, n: usize, last: impl Fn(u64) -> u64) -> Vec<Way> {
        let Some(Deferred::Swap { load, swap, .. }) = self.put_off(t).get(n) else { return vec![] };
        let last_there = last(load.part.cell);
        self.swaps(t, n, load.part, *swap, self.late_reads(t, n, last), last_there)
    }

    fn late_reads(&self, t: u32, n: usize, last: impl Fn(u64) -> u64) -> Vec<Read> {
        let c = self.cores.living(t);
        let Some(Deferred::Load(o) | Deferred::Swap { load: o, .. }) = c.put_off.get(n) else { return vec![] };
        if c.put_off[..n].iter().any(|l| matches!(l, Deferred::Barrier(b) if b.holds_loads())) {
            return vec![];
        }
        let last = last(o.part.cell);
        let mut ways = self.ways(t, n, o.part, Loads::Plain, o.floor, o.read, &o.passed, last);
        ways.retain(|r| self.leaves_all_a_way(t, n, o.part, r, last));
        ways
    }

    /// Does it, and tells what came of it. If that is a number, whoever has the thread says by [`Arm::resolve_register`] what it is to
    /// him, for stores that wait for it.
    pub fn done(&mut self, t: u32, n: usize, way: usize, last: impl Fn(u64) -> u64) -> Done {
        let (reads, swaps) = (self.late_reads(t, n, &last), self.late_swaps(t, n, &last));
        let mut done = Done::default();
        match self.core(t).put_off.remove(n) {
            Deferred::Store { number, part, value, known, address, releases, loaded } => {
                let known = known.and(address);
                done.stored = Some(self.goes_out(t, n, number, part, value, known, releases, loaded, &last));
            }
            Deferred::Load(o) => done.loaded = Some(self.comes_in(t, n, &o, reads[way], reads[way].value)),
            Deferred::Swap { load: o, swap: s, address } => {
                let way = swaps[way];
                let r = self.read_by(s.how, way);
                done.loaded = Some(self.comes_in(t, n, &o, r, s.result(way)));
                let (part, releases, loaded) = (o.part, s.how.releases, Some(r.moment));
                let number = self.core(t).number();
                if let Way::Whole(_) = way {
                    let known = s.known.and(address);
                    done.stored = Some(self.goes_out(t, n, number, part, s.new, known, releases, loaded, &last));
                } else if let Way::Loads(_) = way {
                    let (value, known) = (s.new, s.known);
                    let store = Deferred::Store { number, part, value, known, address, releases, loaded };
                    self.core(t).put_off.insert(n, store);
                }
            }
            Deferred::LetsGo(lock) => {
                self.let_go(t, lock);
                let moment = self.now;
                self.core(t).passes(n, moment, true);
                done.lets_go = Some(lock);
            }
            Deferred::Frees(lock) => {
                self.free_lock(t, lock);
                let moment = self.now;
                self.core(t).passes(n, moment, true);
                done.lets_go = Some(lock);
            }
            Deferred::Barrier(_) => unreachable!("it goes with what is before it"),
        }
        let c = self.core(t);
        let mut i = 0;
        while i < c.put_off.len() {
            let Deferred::Barrier(b) = c.put_off[i] else {
                i += 1;
                continue;
            };
            if c.put_off[..i].iter().any(|l| l.before(b)) {
                i += 1;
            } else {
                c.put_off.remove(i);
            }
        }
        done
    }

    /// A store that stood at this place among what was put off, and isn't there any more.
    #[allow(clippy::too_many_arguments)]
    fn goes_out(
        &mut self,
        t: u32,
        n: usize,
        number: u64,
        part: Part,
        value: i64,
        known: Known,
        releases: bool,
        loaded: Option<Moment>,
        last: impl Fn(u64) -> u64,
    ) -> (u64, u64) {
        let after = self.store(t, part, value, known, releases, loaded, last(part.cell));
        let moment = self.now;
        let c = self.core(t);
        c.passes(n, moment, true);
        // Loads that had its value before others could see it.
        for l in &mut c.put_off {
            let (Deferred::Load(o) | Deferred::Swap { load: o, .. }) = l else { continue };
            let from = o.passed.iter_mut().flat_map(|p| &mut p.1);
            from.filter(|f| **f == OPEN | number).for_each(|f| *f = moment);
        }
        (part.cell, after)
    }

    /// The same of a load: it took that. Its number, its result, and when that was known.
    fn comes_in(&mut self, t: u32, n: usize, o: &Open, r: Read, result: i64) -> (u64, i64, Known) {
        let has_history = self.history.contains_key(&o.part.cell);
        let c = self.core(t);
        c.has_read(o.part, r.moment, has_history);
        c.passes(n, r.moment, false);
        for (i, l) in c.put_off.iter_mut().enumerate() {
            if let Deferred::Load(l) | Deferred::Swap { load: l, .. } = l {
                if l.part.over(o.part) && i >= n {
                    l.read = l.read.max(r.moment);
                } else if l.part.over(o.part) {
                    l.passed.push((o.part, r.from, r.moment));
                }
            }
        }
        (o.number, result, Known(r.moment))
    }

    /// A number that was still to come is known now: stores of it can go out.
    pub fn resolve_register(&mut self, t: u32, number: u64, result: i64, moment: Known) {
        for l in &mut self.core(t).put_off {
            match l {
                Deferred::Store { value, known, .. } | Deferred::Swap { swap: Swap { new: value, known, .. }, .. }
                    if known.open() == Some(number) =>
                {
                    (*value, *known) = (result, moment);
                }
                Deferred::Barrier(_)
                | Deferred::Load(_)
                | Deferred::Store { .. }
                | Deferred::Swap { .. }
                | Deferred::LetsGo(_)
                | Deferred::Frees(_) => {}
            }
        }
    }

    /// The kernel puts these bytes there. The thread whose call that was sees nothing older.
    pub fn kernel_write(&mut self, part: Part, value: i64, by: Option<u32>) {
        if let Some(h) = self.history.get_mut(&part.cell) {
            self.now += 1;
            let last = h.last().expect("it has the first").cell;
            add(
                h,
                Store { moment: self.now, by: u32::MAX, mask: part.mask, cell: part.put(last, value), before: None },
            );
            let now = self.now;
            if let Some(t) = by {
                self.core(t).reads_from(part, now);
            }
        }
    }

    /// Another process stored it. All see that from the same moment on, but a load may still take what was there before:
    /// `last`, if nobody had stored there.
    pub fn stored_elsewhere(&mut self, part: Part, value: i64, last: u64) {
        if self.several {
            let first = Store::first(last);
            self.history.get_or_insert_with(part.cell, || vec![first]);
            self.kernel_write(part, value, None);
            self.elsewhere = self.now;
        }
    }

    /// All stores to these bytes that went out are as if they had stored this.
    pub fn init_bytes(&mut self, part: Part, value: i64) {
        for s in self.history.get_mut(&part.cell).into_iter().flatten() {
            s.cell = part.put(s.cell, value);
        }
        // What a thread stored itself it may have from there.
        for p in self.cores.iter_mut().filter_map(|c| c.places.get_mut(&part.cell)) {
            let bytes = part.put(0, value).to_le_bytes();
            part.bytes().for_each(|b| p.values[b] = bytes[b]);
        }
    }

    /// From now on it notes what it reads and stores.
    pub fn start_tracking(&mut self, t: u32) {
        self.core(t).noted.push(vec![]);
    }

    /// What it noted, no thread sees older values of from now on.
    pub fn publish_tracked(&mut self, t: u32) {
        let all = self.core(t).noted.pop().unwrap_or_default();
        for (part, moment) in &all {
            self.cores.iter_mut().for_each(|c| c.reads_from(*part, *moment));
        }
        if let Some(outer) = self.core(t).noted.last_mut() {
            outer.extend(all);
        }
    }

    /// Everything went out, and all have seen it.
    pub fn settle(&mut self) {
        self.history.clear();
        self.locks.clear();
        let now = self.now;
        self.settled = now;
        for c in self.cores.iter_mut() {
            debug_assert!(c.put_off.is_empty());
            c.rise(now);
            c.noted.iter_mut().for_each(Vec::clear);
        }
    }
}

/// What came of something that was put off.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub struct Done {
    /// A cell, and what it is now.
    pub stored: Option<(u64, u64)>,
    /// The number of a load or an atomic instruction, its result, and when that was known.
    pub loaded: Option<(u64, i64, Known)>,
    /// A lock.
    pub lets_go: Option<u64>,
}

impl Deferred {
    /// Whether such a barrier waits for it.
    fn before(&self, b: Barrier) -> bool {
        match self {
            Deferred::Barrier(_) => false,
            Deferred::Load(_) => b.has_loads_before(),
            Deferred::Store { .. } | Deferred::LetsGo(_) | Deferred::Frees(_) => b.has_stores_before(),
            Deferred::Swap { .. } => true,
        }
    }

    fn releases(&self) -> bool {
        match self {
            Deferred::Store { releases, .. } => *releases,
            Deferred::Swap { swap, .. } => swap.how.releases,
            Deferred::LetsGo(_) => true,
            Deferred::Barrier(_) | Deferred::Load(_) | Deferred::Frees(_) => false,
        }
    }

    /// Where it stores, and whether that releases.
    fn stores(&self) -> Option<(Part, bool)> {
        match self {
            Deferred::Store { part, .. } => Some((*part, self.releases())),
            Deferred::Swap { load, .. } => Some((load.part, self.releases())),
            Deferred::Barrier(_) | Deferred::Load(_) | Deferred::LetsGo(_) | Deferred::Frees(_) => None,
        }
    }

    /// Whether a store after it waits for it.
    fn holds(&self, part: Part, releases: bool) -> bool {
        match self {
            Deferred::Barrier(b) => b.holds_stores(),
            Deferred::Load(Open { part: p, .. }) | Deferred::Swap { load: Open { part: p, .. }, .. } => {
                releases || p.over(part)
            }
            Deferred::Store { part: p, .. } => releases || p.over(part),
            Deferred::LetsGo(_) | Deferred::Frees(_) => releases,
        }
    }
}

impl Core {
    fn number(&mut self) -> u64 {
        self.next += 1;
        self.next - 1
    }

    fn open(&mut self, part: Part, address: Known) -> Open {
        let (floor, read) = (self.floor.max(address.moment()), self.read(part));
        Open { number: self.number(), part, floor, read, passed: vec![] }
    }

    /// The floor of loads behind such a barrier, but for what was put off.
    fn behind(&self, b: Barrier) -> Moment {
        match b {
            b if !b.holds_loads() => 0,
            Barrier::Full | Barrier::Light => self.loaded.max(self.stored),
            Barrier::Loads => self.loaded,
            Barrier::Stores | Barrier::ToStores | Barrier::StoresToLoads | Barrier::FromStores => self.stored,
        }
    }

    fn rise(&mut self, floor: Moment) {
        self.floor = self.floor.max(floor);
        // A load that is open can still take memory from before.
        if self.floor >= self.latest
            && !self.put_off.iter().any(|l| matches!(l, Deferred::Load(_) | Deferred::Swap { .. }))
        {
            self.places.clear();
        }
    }

    /// The latest moment at which it read some of these bytes.
    fn read(&self, part: Part) -> Moment {
        self.places.get(&part.cell).and_then(|p| part.bytes().map(|b| p.read[b]).max()).unwrap_or(0)
    }

    fn has_read(&mut self, part: Part, moment: Moment, has_history: bool) {
        self.loaded = self.loaded.max(moment);
        // Of a cell that nobody stored to there is nothing older.
        if has_history {
            self.reads_from(part, moment);
            self.note(part, moment);
        }
    }

    fn reads_from(&mut self, part: Part, moment: Moment) {
        if moment > self.floor {
            self.latest = self.latest.max(moment);
            let p = self.places.get_or_default(part.cell);
            part.bytes().for_each(|b| p.read[b] = p.read[b].max(moment));
        }
    }

    fn note(&mut self, part: Part, moment: Moment) {
        if let Some(n) = self.noted.last_mut() {
            n.push((part, moment));
        }
    }

    /// What was number `n` was done at that moment: loads behind a barrier that it was before come after it.
    fn passes(&mut self, n: usize, moment: Moment, store: bool) {
        let mut behind = false;
        for l in &mut self.put_off[n..] {
            match l {
                Deferred::Barrier(b) => {
                    behind |= b.holds_loads() && if store { b.has_stores_before() } else { b.has_loads_before() };
                }
                Deferred::Load(o) | Deferred::Swap { load: o, .. } if behind => o.floor = o.floor.max(moment),
                Deferred::Load(_)
                | Deferred::Store { .. }
                | Deferred::Swap { .. }
                | Deferred::LetsGo(_)
                | Deferred::Frees(_) => {}
            }
        }
        if behind {
            self.rise(moment);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::{BTreeSet, HashMap, HashSet};

    /// An instruction of a small program. Each names earlier ones, of its own thread, that its address or its value is
    /// from.
    #[derive(Clone, Copy, Debug)]
    enum Does {
        Load { at: u64, size: u8, how: Loads, address: Option<usize> },
        Store { at: u64, size: u8, releases: bool, address: Option<usize>, from: Option<usize>, value: i64 },
        Swap { at: u64, size: u8, address: Option<usize>, old: i64, from: Option<usize>, new: i64, how: Atomic },
        Barrier(Barrier),
        Branch(usize),
    }

    type Code = Vec<Vec<Does>>;

    thread_local! {
        /// How many moments the loads of a test looked at.
        pub(super) static LOOKED_AT: std::cell::Cell<usize> = const { std::cell::Cell::new(0) };
        /// Also what leaves another load without a way.
        pub(super) static OFFERS_ALL: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
    }

    /// However long the history, the look back gives what looking at each store would.
    #[test]
    fn the_last_store_to_some_bytes_is_found_without_a_look_at_each() {
        let (mut history, mut seed) = (vec![Store::first(0)], 1u64);
        for moment in 1..1000 {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            // Most are to two of the fields, and few to the others.
            let mask = [3, 0xc, 3, 0xc, 3, 0xc, 3, if seed >> 60 == 0 { 0xf0 } else { 3 }][(seed >> 40) as usize % 8];
            add(&mut history, Store { moment, by: 0, mask, cell: 0, before: None });
            for mask in [1, 4, 0x10, 0x80, 0xf, 0xff] {
                let each = |s: &Store| s.mask & mask != 0;
                assert_eq!(last_to(&history, mask), history.iter().rposition(each));
                let from = history.len() / 2;
                let all: Vec<_> = history[from..].iter().rev().filter(|s| each(s)).collect();
                assert_eq!(stores_to(&history, mask, from).collect::<Vec<_>>(), all);
            }
        }
    }

    /// As a stream does with its position, before anything holds the thread's loads back. Each load looked at all the stores.
    #[test]
    fn a_load_doesnt_look_at_each_store_that_its_own_thread_did_there_before() {
        let (mut arm, part) = (Arm::default(), Part::of(0, 4));
        (0..2).for_each(|t| arm.begin(0, t));
        let mut cell = 0;
        for n in 1..=1000 {
            cell = arm.store(0, part, n, Known::at(0), false, None, cell);
            let ways = arm.reads(0, part, Known::at(0), &[], Loads::Plain, cell);
            assert_eq!(ways.iter().map(|r| r.value).collect::<Vec<_>>(), [n]);
            arm.load(0, part, Loads::Plain, ways[0]);
        }
        assert!(LOOKED_AT.get() < 4000, "{}", LOOKED_AT.get());
        // Another thread can still take each of them.
        assert_eq!(arm.reads(1, part, Known::at(0), &[], Loads::Plain, cell).len(), 1001);
    }

    /// Added to what a weak compare-and-swap found, where it failed; what is stored from that is without it.
    const FAILED: i64 = 1 << 40;

    #[derive(Clone, PartialEq, Eq, Hash)]
    struct State {
        arm: Arm,
        cells: Vec<u64>,
        /// What each thread's instructions read.
        got: Vec<Vec<(i64, Known)>>,
        /// The weak compare-and-swaps that failed, by thread and place there.
        failed: BTreeSet<(usize, usize)>,
    }

    /// The name, the threads, how many places of how many bytes, and the outcomes.
    fn read(line: &str) -> (&str, Code, u64, u8, BTreeSet<String>) {
        let (program, outcomes) = line.split_once("||").unwrap();
        let mut parts = program.split('|');
        let head: Vec<_> = parts.next().unwrap().split(' ').collect();
        let does = |s: &str| {
            let w: Vec<_> = s.split(' ').collect();
            let n = |i: usize| w[i].parse::<i64>().unwrap();
            let of = |i: usize| usize::try_from(n(i)).ok();
            let (at, size) = if w.len() > 3 { (8 * n(1) as u64 + n(2) as u64, n(3) as u8) } else { (0, 0) };
            match w[0] {
                "load" => {
                    let how = if w[4] == "true" { Loads::Acquires } else { Loads::Plain };
                    Does::Load { at, size, how, address: of(5) }
                }
                "store" => Does::Store { at, size, releases: w[4] == "true", address: of(5), from: of(6), value: n(7) },
                // CASAL.
                "swap" => {
                    let how = Atomic { acquires: true, releases: true, single: true, weak: false };
                    Does::Swap { at, size, address: of(4), old: n(5), from: None, new: n(6), how }
                }
                "cas" => {
                    let how = w[8].as_bytes();
                    let [acquires, releases, single, weak] = [0, 1, 2, 3].map(|i| how[i] == b"alsw"[i]);
                    let how = Atomic { acquires, releases, single, weak };
                    Does::Swap { at, size, address: of(4), old: n(5), from: of(6), new: n(7), how }
                }
                "full" => Does::Barrier(Barrier::Full),
                "loads" => Does::Barrier(Barrier::Loads),
                "stores" => Does::Barrier(Barrier::Stores),
                "tostores" => Does::Barrier(Barrier::ToStores),
                "storestoloads" => Does::Barrier(Barrier::StoresToLoads),
                "fromstores" => Does::Barrier(Barrier::FromStores),
                "branch" => Does::Branch(of(1).unwrap()),
                _ => panic!("{s}"),
            }
        };
        let code = parts.map(|t| t.split(';').map(does).collect()).collect();
        let outcomes = outcomes.split('|').map(String::from).collect();
        (head[0], code, head[1].parse().unwrap(), head[2].parse().unwrap(), outcomes)
    }

    /// All that can come next.
    fn next(code: &Code, s: &State) -> Vec<State> {
        let mut out = vec![];
        for (t, c) in (0..).zip(code) {
            let at_most = |cell: u64| s.cells[cell as usize];
            for n in 0..s.arm.put_off(t).len() {
                for way in 0..s.arm.late(t, n, at_most) {
                    let mut o = s.clone();
                    let done = o.arm.done(t, n, way, at_most);
                    if let Some((cell, after)) = done.stored {
                        o.cells[cell as usize] = after;
                    }
                    if let Some((number, value, known)) = done.loaded {
                        o.arm.resolve_register(t, number, value, known);
                        let open = |g: &&mut (i64, Known)| g.1.open() == Some(number);
                        o.got[t as usize].iter_mut().filter(open).for_each(|g| *g = (value, known));
                    }
                    out.push(o);
                }
            }
            let got = &s.got[t as usize];
            let Some(does) = c.get(got.len()) else { continue };
            let mut add = |answer: (i64, Known), f: &dyn Fn(&mut State)| {
                let mut o = s.clone();
                f(&mut o);
                o.got[t as usize].push(answer);
                out.push(o);
            };
            let nothing = (0, Known::default());
            let address = |of: Option<usize>| of.map_or(Known::default(), |i| got[i].1);
            match *does {
                Does::Barrier(b) => add(nothing, &|o| o.arm.barrier(t, b)),
                Does::Branch(on) if got[on].1.open().is_none() => add(nothing, &|_| {}),
                Does::Branch(_) => {}
                Does::Load { address: a, .. } | Does::Store { address: a, .. } | Does::Swap { address: a, .. }
                    if address(a).open().is_some() => {}
                Does::Load { at, size, how, address: a } => {
                    let (part, a) = (Part::of(at, size), address(a));
                    for r in s.arm.reads(t, part, a, &[], how, at_most(part.cell)) {
                        add((r.value, Known::at(r.moment)), &|o| o.arm.load(t, part, how, r));
                    }
                    if how == Loads::Plain && s.arm.can_leave_open(t) {
                        let mut o = s.clone();
                        let known = o.arm.leave_open(t, part, a);
                        o.got[t as usize].push((0, known));
                        out.push(o);
                    }
                }
                Does::Store { at, size, releases, address: a, from, value } => {
                    let (part, a) = (Part::of(at, size), address(a));
                    let (value, known) = from.map_or((value, Known::default()), |i| got[i]);
                    if known.open().is_none() && s.arm.can_store(t, part, known, &[], releases) {
                        add(nothing, &|o| {
                            let last = o.cells[part.cell as usize];
                            o.cells[part.cell as usize] =
                                o.arm.store(t, part, value, known.and(a), releases, None, last);
                        });
                    }
                    add(nothing, &|o| o.arm.put_off_store(t, part, a, value, known, releases, None));
                }
                Does::Swap { at, size, address: a, old, from, new, how } => {
                    let (part, a) = (Part::of(at, size), address(a));
                    let last = at_most(part.cell);
                    let (new, known) = from.map_or((new, Known::default()), |i| got[i]);
                    let swap = super::Swap { old, new, known, how, tells: true };
                    for way in s.arm.ways_to_swap(t, part, a, &[], swap, last) {
                        let mut o = s.clone();
                        let (value, known, after) = o.arm.swap(t, part, a, swap, way, last);
                        if let Some(after) = after {
                            o.cells[part.cell as usize] = after;
                        }
                        let failed = how.weak && matches!(way, Way::Fails(_));
                        if failed {
                            o.failed.insert((t as usize, got.len()));
                        }
                        o.got[t as usize].push((value, known));
                        out.push(o);
                    }
                    if s.arm.can_leave_swap(t, how) {
                        let mut o = s.clone();
                        let known = o.arm.leave_swap(t, part, a, swap);
                        o.got[t as usize].push((0, known));
                        out.push(o);
                    }
                }
            }
        }
        out
    }

    fn outcomes(code: &Code, places: u64, width: u8) -> (BTreeSet<String>, usize) {
        outcomes_from(first(code.len() as u32, places as usize), code, places, width)
    }

    fn outcomes_from(first: State, code: &Code, places: u64, width: u8) -> (BTreeSet<String>, usize) {
        let (mut seen, mut to_do, mut out) = (HashSet::from([first.clone()]), vec![first], BTreeSet::new());
        while let Some(s) = to_do.pop() {
            let ended = has_ended(code, &s);
            if ended {
                let mut o = String::new();
                for (t, c) in code.iter().enumerate() {
                    for (i, does) in c.iter().enumerate() {
                        if matches!(does, Does::Load { .. } | Does::Swap { .. }) {
                            let failed = if s.failed.contains(&(t, i)) { FAILED } else { 0 };
                            o += &format!("{t}:{i}={} ", s.got[t][i].0 + failed);
                        }
                    }
                }
                let last = (0..places).map(|p| Part::of(8 * p, width).cut(s.cells[p as usize]));
                o += &"xyz".chars().zip(last).map(|(p, v)| format!("{p}={v}")).collect::<Vec<_>>().join(" ");
                out.insert(o);
            }
            let all = next(code, &s);
            assert!(ended || !all.is_empty(), "stands still: {code:?}\n{:?}", s.arm.cores);
            for n in all {
                if seen.insert(n.clone()) {
                    to_do.push(n);
                }
            }
        }
        (out, seen.len())
    }

    fn compare(all: &str) {
        compare_on(&Arm::default(), all);
    }

    fn compare_on(arm: &Arm, all: &str) {
        let (mut wrong, mut states, mut said) = (0, 0, String::new());
        for line in all.lines() {
            let (name, code, places, width, expected) = read(line);
            let mut first = first(code.len() as u32, places as usize);
            first.arm.riscv = arm.riscv;
            let (ours, n) = outcomes_from(first, &code, places, width);
            states += n;
            if ours != expected {
                wrong += 1;
                if wrong <= 3 {
                    let more: Vec<_> = ours.difference(&expected).collect();
                    let less: Vec<_> = expected.difference(&ours).collect();
                    said += &format!("{name}: {code:#?}\ngives too: {more:?}\ndoesn't give: {less:?}\n");
                }
            }
        }
        assert_eq!(wrong, 0, "of {} programs, {states} states\n{said}", all.lines().count());
        println!("{} programs, {states} states", all.lines().count());
    }

    /// Numbers that look random, below the one that is asked for.
    fn random(mut seed: u64) -> impl FnMut(u64) -> u64 {
        move |n| {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            (seed >> 33) % n
        }
    }

    /// Two threads with so many accesses each to the first `bytes`, of all sizes or of four bytes. Some store what an earlier one loaded.
    fn random_program(any: &mut impl FnMut(u64) -> u64, each: usize, bytes: u64, all_sizes: bool) -> Code {
        let mut code: Code = vec![vec![], vec![]];
        for n in 0..2 * each {
            let size = if all_sizes { 1 << any(4) } else { 4 };
            let at = any(bytes) & !(size as u64 - 1);
            let how = Atomic { acquires: any(2) == 0, releases: any(2) == 0, single: any(2) == 0, weak: false };
            let loads = if any(4) == 0 { Loads::Acquires } else { Loads::Plain };
            let code = &mut code[n % 2];
            let earlier: Vec<usize> = (0..code.len()).filter(|i| matches!(code[*i], Does::Load { .. })).collect();
            let from = (!earlier.is_empty() && any(3) == 0).then(|| earlier[any(earlier.len() as u64) as usize]);
            code.push(match any(20) {
                0 => Does::Barrier([Barrier::Full, Barrier::Loads, Barrier::Stores][any(3) as usize]),
                1..=2 => Does::Swap { at, size, address: None, old: any(2) as i64, from, new: any(3) as i64, how },
                3..=10 => Does::Load { at, size, how: loads, address: None },
                _ => Does::Store { at, size, releases: any(6) == 0, address: None, from, value: any(100) as i64 },
            });
        }
        code
    }

    fn first(threads: u32, places: usize) -> State {
        let mut arm = Arm::default();
        (0..threads).for_each(|t| arm.begin(t, t));
        State { arm, cells: vec![0; places], got: vec![vec![]; threads as usize], failed: BTreeSet::new() }
    }

    fn has_ended(code: &Code, s: &State) -> bool {
        (0..).zip(code).all(|(t, c)| s.got[t as usize].len() == c.len() && s.arm.put_off(t).is_empty())
    }

    /// Threads that go one way through long programs. With debug assertions, each load holds the moments it looks at against all there
    /// are. And no thread is left before a load that nothing in memory's past can answer: of programs with several sizes, one
    /// in 150 stood still.
    #[test]
    fn a_load_that_skips_moments_gives_the_same_ways_in_the_same_order() {
        let mut any = random(1);
        let mut several = 0;
        for program in 0..5000 {
            let code = random_program(&mut any, 40, 16, program % 3 > 0);
            let mut s = first(2, 2);
            loop {
                let mut all = next(&code, &s);
                if all.is_empty() {
                    break;
                }
                several += (all.len() > 4) as usize;
                s = all.swap_remove(any(all.len() as u64) as usize);
            }
            assert!(has_ended(&code, &s), "program {program} stands still: {:#?}", s.arm.cores);
        }
        assert!(several > 10_000, "{several}");
    }

    /// The states that a program comes to, each with those after it.
    fn states(code: &Code, places: usize) -> HashMap<State, Vec<State>> {
        let (mut all, mut to_do) = (HashMap::new(), vec![first(code.len() as u32, places)]);
        while let Some(s) = to_do.pop() {
            if let std::collections::hash_map::Entry::Vacant(new) = all.entry(s) {
                let after = next(code, new.key());
                to_do.extend(after.iter().cloned());
                new.insert(after);
            }
        }
        all
    }

    /// Of all the ways that small programs can go: a choice that isn't offered, as it leaves a load without a way, never comes to an
    /// end, whatever is chosen after it.
    #[test]
    fn a_choice_that_isnt_offered_leads_nowhere_and_all_that_are_lead_to_an_end() {
        let mut any = random(2);
        let mut left_out = 0;
        for _ in 0..60 {
            // It takes two stores of one thread and three loads of the other, so that there are enough of these.
            let mut code = random_program(&mut any, 1, 8, true);
            code[0] = [0, 4]
                .map(|at| Does::Store { at, size: 4, releases: any(2) == 0, address: None, from: None, value: 1 })
                .into();
            for n in 0..3 {
                let size = if n == 1 || any(3) == 0 { 8 } else { 4 };
                let at = if size == 4 { 4 * any(2) } else { 0 };
                code[1].insert(any(n + 1) as usize, Does::Load { at, size, how: Loads::Plain, address: None });
            }
            OFFERS_ALL.set(true);
            let all = states(&code, 1);
            OFFERS_ALL.set(false);
            // Backwards from the ends.
            let mut before: HashMap<&State, Vec<&State>> = HashMap::new();
            all.iter().for_each(|(s, after)| after.iter().for_each(|a| before.entry(a).or_default().push(s)));
            let mut to_do: Vec<&State> = all.keys().filter(|s| has_ended(&code, s)).collect();
            let mut ends: HashSet<&State> = to_do.iter().copied().collect();
            while let Some(s) = to_do.pop() {
                to_do.extend(before.get(s).into_iter().flatten().filter(|b| ends.insert(b)));
            }
            #[allow(clippy::iter_over_hash_type)] // only whether each has an end
            for s in states(&code, 1).keys() {
                assert!(ends.contains(s), "stands still: {code:#?}\n{:#?}", s.arm.cores);
                let offered: HashSet<State> = next(&code, s).into_iter().collect();
                for o in all[s].iter().filter(|o| !offered.contains(o)) {
                    left_out += 1;
                    assert!(!ends.contains(o), "left out, but it leads to an end: {code:#?}\n{:#?}", o.arm.cores);
                }
            }
        }
        println!("{left_out} choices left out");
        assert!(left_out > 30, "{left_out}");
    }

    /// The writer stores the upper half and then the lower one. The reader loads the lower half, the whole, and the upper half; the
    /// whole is put off. Once the first has the new lower half, the last can't have the old upper one.
    #[test]
    fn a_load_takes_nothing_that_leaves_one_before_it_without_a_way() {
        let load = |at, size| Does::Load { at, size, how: Loads::Plain, address: None };
        let store = |at| Does::Store { at, size: 4, releases: at == 0, address: None, from: None, value: 1 };
        let code = vec![vec![store(4), store(0)], vec![load(0, 4), load(0, 8), load(4, 4)]];
        let mut s = first(2, 1);
        let arm = &mut s.arm;
        for at in [4, 0] {
            s.cells[0] = arm.store(0, Part::of(at, 4), 1, Known::at(0), false, None, s.cells[0]);
        }
        let (low, whole, high) = (Part::of(0, 4), Part::of(0, 8), Part::of(4, 4));
        let values = |arm: &Arm, part| {
            let ways = arm.reads(1, part, Known::at(0), &[], Loads::Plain, s.cells[0]);
            ways.iter().map(|r| r.value).collect::<Vec<_>>()
        };
        let newest = arm.reads(1, low, Known::at(0), &[], Loads::Plain, s.cells[0])[0];
        arm.load(1, low, Loads::Plain, newest);
        assert_eq!(values(arm, high), [1, 0]);
        arm.leave_open(1, whole, Known::at(0));
        assert_eq!(values(arm, high), [1]);
        // The low half can be old with the new upper one: that is how memory was in between.
        let (outcomes, _) = outcomes(&code, 1, 8);
        assert!(outcomes.iter().any(|o| o.starts_with("1:0=0 1:1=4294967296 1:2=1 ")), "{outcomes:?}");
        assert!(!outcomes.iter().any(|o| o.starts_with("1:0=1 ") && o.contains("1:2=0")), "{outcomes:?}");
    }

    /// In `arm-programs.txt`, a line each: the name, how many places of how many bytes, the threads, the outcomes. They
    /// are what another program gave that was compared with herd7: named shapes, and random ones. `ARM_PROGRAMS` can
    /// name a longer file.
    #[test]
    fn small_programs_have_all_the_outcomes_that_arms_model_gives_and_no_others() {
        match std::env::var("ARM_PROGRAMS") {
            Ok(f) => compare(&std::fs::read_to_string(f).unwrap()),
            Err(_) => compare(include_str!("../tests/arm-programs.txt")),
        }
    }

    /// The same for RISC-V, in `riscv-programs.txt`: the outcomes are what the rules of RVWMO allow, listed by another
    /// program that was compared with herd7. `RISCV_PROGRAMS` can name a longer file.
    #[test]
    fn small_programs_have_all_the_outcomes_that_riscvs_model_gives_and_no_others() {
        match std::env::var("RISCV_PROGRAMS") {
            Ok(f) => compare_on(&Arm::riscv(), &std::fs::read_to_string(f).unwrap()),
            Err(_) => compare_on(&Arm::riscv(), include_str!("../tests/riscv-programs.txt")),
        }
    }
}
