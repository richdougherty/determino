//! Memory in which each thread has a view: every store is kept, and a load may see any that its thread's view doesn't rule out.
//! Two of the models are made of it: `views`, a little weaker than x86, and `jam`, Java's access modes.

use super::*;
use crate::hotspot::Stays;
use determino_base::shared::{Pieces, Quick};
use determino_base::sparse::Sparse;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// For each byte that was stored to, which store is the oldest that may still be seen: by its number among those to
/// the same cell, eight bytes at a multiple of eight. Bytes of a cell are each for themselves: having seen the last
/// store to one says nothing about its neighbour.
pub(super) type View = Pieces<[u32; 8]>;

/// Some neighbouring bytes of a cell: what one access is of.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) struct Part {
    pub(super) cell: u64,
    pub(super) from: usize,
    pub(super) size: usize,
}

impl Part {
    pub(super) fn of(at: u64, size: u8) -> Part {
        debug_assert!(matches!(size, 1 | 2 | 4 | 8) && at.is_multiple_of(size as u64), "{size} bytes at {at}");
        Part { cell: at / 8, from: at as usize % 8, size: size as usize }
    }

    pub(super) fn bytes(self) -> std::ops::Range<usize> {
        self.from..self.from + self.size
    }

    /// A bit for each byte.
    pub(super) fn mask(self) -> u8 {
        (((1u16 << self.size) - 1) << self.from) as u8
    }

    /// The newest store to any of these bytes that this view knows.
    pub(super) fn newest(self, v: &View) -> u32 {
        v.get(&self.cell).map_or(0, |c| c[self.bytes()].iter().copied().max().unwrap_or(0))
    }

    /// Of the cell's value, these bytes, as a number without a sign.
    pub(super) fn cut(self, cell: u64) -> i64 {
        (cell >> (8 * self.from) & low(self.size as u8)) as i64
    }

    /// The cell's value with this in these bytes.
    pub(super) fn put(self, cell: u64, value: i64) -> u64 {
        let these = low(self.size as u8) << (8 * self.from);
        cell & !these | (value as u64) << (8 * self.from) & these
    }
}

/// All the bits that a number of so many bytes has.
pub(super) fn low(size: u8) -> u64 {
    u64::MAX >> (64 - 8 * size as u32)
}

/// A model in the manner of C11's with views: a store adds to its word's history, and carries what whoever reads it
/// with acquire must have seen too. Weaker than x86, near to what ARM's processors do. What it leaves out, so that no
/// run here shows it though some processor may: a load that sees a store made after it in the order of the run (load
/// buffering), and two stores to one place taking another order than they were made in.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(super) struct Views {
    /// JAM: as weak as Java's access modes, whatever a processor would do: only final fields are seen through a reference, and a
    /// compare-and-swap is as strong as its name says.
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub(super) jam: bool,
    /// A second thread has begun. Until then no history is kept: whoever comes later has seen it all.
    pub(super) several: bool,
    /// By cell, those stored to since: the first is what was there before.
    pub(super) history: Pieces<Vec<Stored>>,
    /// How many stores that has.
    #[serde(default, skip_serializing_if = "is_none")]
    pub(super) kept: u64,
    pub(super) threads: Sparse<Seen>,
    /// Of each cell the bytes that were read or stored to as volatile, a bit for each.
    pub(super) volatile: Pieces<u8>,
    /// What the volatile accesses so far had before them, in the one order that all volatile accesses have (JLS
    /// 17.4.4), by cell and by which of its bytes they were of: the next store to any of these has it before it too.
    pub(super) before: Pieces<Vec<(u8, View)>>,
    /// How far threads had come with the volatile bytes at their volatile loads: a full fence has seen it.
    pub(super) agreed: View,
    /// What was seen at the full fences: a thread at a fence has seen it all.
    pub(super) fenced: View,
    /// What came before the full fences, in the order of the volatile accesses.
    pub(super) before_fences: View,
    /// What was handed over with a lock, a thread's end and so on, by its key: what was seen, and what came before in
    /// the order of the volatile accesses, which locks and the like have a place in.
    #[serde(with = "pairs")]
    pub(super) handed: BTreeMap<Key, (View, View)>,
    /// Of JAM: by object, a multiple of eight, how the ends of its constructors froze its final fields (JLS 17.5). A view has the
    /// number of those that it knows of under `freezes_of` the object.
    #[serde(default, skip_serializing_if = "Pieces::is_empty")]
    pub(super) freezes: Pieces<Vec<Freeze>>,
    /// How many stores other processes made to files that this one has mapped.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub(super) elsewhere: u32,
}

/// What a view says of this cell is how many of the other processes' stores it has. They are seen in their order.
const ELSEWHERE: u64 = u64::MAX;

/// The last store to some of these bytes that the cell's store of this number knows of, itself too.
fn last_to(h: &[Stored], n: u32, p: Part) -> u32 {
    h[n as usize].last[p.bytes()].iter().copied().max().unwrap_or(0)
}

/// The stores to some of these bytes after that one, the last first.
pub(super) fn later(h: &[Stored], p: Part, than: u32) -> impl Iterator<Item = u32> + '_ {
    let last = h.len().checked_sub(1).map(|n| last_to(h, n as u32, p));
    std::iter::successors(last, move |n| n.checked_sub(1).map(|n| last_to(h, n, p))).take_while(move |n| *n > than)
}

/// What `Stored::last` is of a store to these bytes that comes now.
fn with_this(h: &[Stored], p: Part) -> [u32; 8] {
    let mut last = h.last().expect("what was there before").last;
    last[p.bytes()].fill(h.len() as u32);
    last
}

fn is_nothing(n: &[u32; 2]) -> bool {
    *n == [0; 2]
}

fn is_none(n: &u64) -> bool {
    *n == 0
}

fn is_zero(n: &u32) -> bool {
    *n == 0
}

/// Where a view has how many freezes of this object it knows of.
fn freezes_of(object: i64) -> u64 {
    (1 << 63) | (object as u64 / 8)
}

/// The end of a constructor: whoever loads one of these fields has before that what the thread had seen then.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Freeze {
    /// Where they begin and how long they are.
    fields: Vec<(u64, u8)>,
    seen: View,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) struct Stored {
    /// Which of the cell's bytes it was to.
    pub(super) mask: u8,
    /// Of each of the cell's bytes the last store to it till then, this one too, by its number. 0: what was there before.
    last: [u32; 8],
    /// The whole cell after it: stores to a cell have one order, so whoever sees this one and none later sees this.
    pub(super) cell: u64,
    pub(super) carries: View,
    /// Of JAM: how many freezes there were, as far as the thread knew, of the object that is stored in each half of the cell.
    #[serde(default, skip_serializing_if = "is_nothing")]
    freezes: [u32; 2],
    /// Of JAM: `Seen::frozen` of who stored it.
    #[serde(default, skip_serializing_if = "View::is_empty")]
    pub(super) frozen: View,
    /// Of a volatile store: the volatile stores up to it, itself too, in the order of the volatile accesses.
    pub(super) before: View,
    /// Which of the other processes' stores it is; 0: a thread of this one made it.
    #[serde(default, skip_serializing_if = "is_zero")]
    pub(super) elsewhere: u32,
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(super) struct Seen {
    pub(super) view: View,
    /// The volatile stores that come before the thread's next volatile access, in the one order of them all; whether
    /// it has seen them or not.
    pub(super) before: View,
    /// Carried by plain loads: counts after a fence.
    pub(super) after_fence: View,
    /// What a plain store carries: what was seen at the last fence, and what comes before an acquiring load since then,
    /// as later stores stay behind such a load. That is the store it read, with what that carries; and for a volatile
    /// load also `at_volatile`.
    pub(super) at_fence: View,
    /// What was seen at the last volatile store: it stays before later volatile loads, not before a plain access.
    pub(super) at_volatile: View,
    /// Carried by the store a reference was read from: counts for loads through that reference, as processors keep
    /// a load after the one that gave its address. Simple: goes by the reference, not by the register it is in.
    pub(super) through: BTreeMap<i64, View>,
    /// Of JAM: how many freezes of an object come with the references to it that were loaded.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub(super) freezes: BTreeMap<i64, u32>,
    /// Of JAM: what was seen when it last ended a constructor in compiled code, which doesn't say whose. It counts for loads
    /// through any reference that is stored later.
    #[serde(default, skip_serializing_if = "View::is_empty")]
    pub(super) frozen: View,
    /// What was seen when each initialization that isn't over began.
    pub(super) remembered: Vec<View>,
    /// Its `view`, and which bytes were `volatile`, when it last agreed: all of that is in `agreed`.
    #[serde(skip)]
    pub(super) has_agreed: Quick<(View, Pieces<u8>)>,
}

pub(super) fn join(to: &mut View, from: &View) {
    let has = |to: &[u32; 8], from: &[u32; 8]| to.iter().zip(from).all(|(t, i)| t >= i);
    to.join(from, has, |to, from| to.iter_mut().zip(from).for_each(|(t, i)| *t = (*t).max(*i)));
}

impl Views {
    /// The cells with a history, and which of its bytes each store was to. The first of a cell is what was there before.
    pub(super) fn stores(&self) -> impl Iterator<Item = (u64, u8)> + '_ {
        self.history.iter().flat_map(|(cell, all)| all.iter().skip(1).map(move |s| (*cell, s.mask)))
    }

    pub(super) fn thread(&mut self, t: u32) -> &mut Seen {
        self.threads.or_default(t)
    }

    /// The oldest store to the cell after which the thread may still see these bytes.
    pub(super) fn oldest(&self, t: u32, p: Part, order: Order, base: i64) -> u32 {
        let Some(s) = self.threads.get(t) else { return 0 };
        let through = [s.through.get(&base), self.frozen(t, p, base)].into_iter().flatten();
        let seen = through.clone().map(|v| p.newest(v)).fold(p.newest(&s.view), u32::max);
        // Whether those stores were volatile nobody knows: a volatile load sees all.
        let all = [self.elsewhere; 8];
        let stores = through.chain([&s.view]).filter_map(|v| v.get(&ELSEWHERE));
        let stores = stores.chain((order == Order::Volatile).then_some(&all));
        let seen = seen.max(self.last_elsewhere(p, stores.map(|n| n[0]).max().unwrap_or(0)));
        if order == Order::Volatile {
            seen.max(p.newest(&s.before)).max(p.newest(&self.fenced))
        } else {
            seen
        }
    }

    /// How many freezes of the object come before what the thread does through a reference to it.
    fn knows_freezes(&self, t: u32, object: i64) -> u32 {
        let Some(s) = self.threads.get(t).filter(|_| object != 0) else { return 0 };
        let seen = s.view.get(&freezes_of(object)).map_or(0, |n| n[0]);
        seen.max(s.freezes.get(&object).copied().unwrap_or(0))
    }

    /// What comes before the thread's load of this, if it is a final field of this object.
    fn frozen(&self, t: u32, p: Part, object: i64) -> Option<&View> {
        let all = self.freezes.get(&(object as u64 / 8)).filter(|_| object != 0)?;
        let (from, to) = (8 * p.cell + p.from as u64, 8 * p.cell + (p.from + p.size) as u64);
        let has = |f: &&Freeze| f.fields.iter().any(|(at, size)| *at <= from && to <= at + *size as u64);
        all[..self.knows_freezes(t, object) as usize].iter().find(has).map(|f| &f.seen)
    }

    /// The end of a constructor of this object, which froze these fields: where each begins, and its size. One that is frozen
    /// stays as it was then: a constructor that calls another one of its class ends after it.
    pub(super) fn freeze(&mut self, t: u32, object: i64, mut fields: Vec<(u64, u8)>) {
        let before = self.freezes.get(&(object as u64 / 8));
        fields.retain(|f| !before.into_iter().flatten().any(|b| b.fields.contains(f)));
        if !self.several || fields.is_empty() {
            return;
        }
        let seen = self.thread(t).view.clone();
        let all = self.freezes.get_or_default(object as u64 / 8);
        all.push(Freeze { fields, seen });
        let n = all.len() as u32;
        self.thread(t).view.insert(freezes_of(object), [n; 8]);
    }

    /// The last store to these bytes among so many of the other processes'.
    fn last_elsewhere(&self, p: Part, count: u32) -> u32 {
        let Some(h) = self.history.get(&p.cell).filter(|_| count > 0) else { return 0 };
        later(h, p, 0).find(|n| (1..=count).contains(&h[*n as usize].elsewhere)).unwrap_or(0)
    }

    /// The thread called the kernel: what other processes stored before is before what it loads next.
    pub(super) fn sees_elsewhere(&mut self, t: u32) {
        let all = self.elsewhere;
        if all > 0 {
            self.thread(t).view.insert(ELSEWHERE, [all; 8]);
        }
    }

    /// The numbers of the stores after which the thread may see these bytes, the last first: each of them gives another
    /// value or at least another history.
    pub(super) fn choices(&self, t: u32, p: Part, order: Order, base: i64) -> Vec<u32> {
        let Some(h) = self.history.get(&p.cell) else { return vec![0] };
        let oldest = self.oldest(t, p, order, base);
        later(h, p, oldest).chain([oldest]).collect()
    }

    /// How many of the stores to some of these bytes came after the one that a load sees if it is done in this way.
    pub(super) fn newer(&self, t: u32, p: Part, order: Order, base: i64, way: usize) -> Option<usize> {
        let last = *self.choices(t, p, order, base).get(way)?;
        let h = self.history.get(&p.cell).map_or(&[][..], |h| h);
        Some(if h.is_empty() { 0 } else { later(h, p, last).count() })
    }

    /// The thread's volatile stores, and those that it has seen, come before its volatile load of now.
    pub(super) fn agree(&mut self, t: u32) {
        let (agreed, volatile, s) = (&mut self.agreed, &self.volatile, self.threads.living_mut(t));
        let (view, before) = (&s.view, &s.has_agreed.0);
        let mut joins = |cell, mask: &u8, seen: &[u32; 8]| {
            let is_new = |to: &[u32; 8], b: usize| mask >> b & 1 != 0 && seen[b] > to[b];
            if (0..8).any(|b| is_new(agreed.get(&cell).unwrap_or(&[0; 8]), b)) {
                let to = agreed.get_or_default(cell);
                (0..8).filter(|b| mask >> b & 1 != 0).for_each(|b| to[b] = to[b].max(seen[b]));
            }
        };
        // Simple would be: each volatile byte that the view knows. But this is asked at every volatile load, and only what it has
        // learned since, and what became volatile since, can add something.
        view.for_changed(&before.0, |cell, seen| _ = volatile.get(&cell).map(|mask| joins(cell, mask, seen)));
        volatile.for_changed(&before.1, |cell, mask| _ = view.get(&cell).map(|seen| joins(cell, mask, seen)));
        s.has_agreed = Quick((s.view.clone(), volatile.clone()));
    }

    pub(super) fn fence(&mut self, t: u32) {
        self.sees_elsewhere(t);
        self.load_fence(t);
        let s = self.threads.living_mut(t);
        join(&mut s.view, &self.agreed);
        join(&mut s.view, &self.fenced);
        self.fenced.clone_from(&s.view);
        s.at_fence = s.view.clone();
        join(&mut s.before, &self.before_fences);
        self.before_fences.clone_from(&s.before);
    }

    pub(super) fn load_fence(&mut self, t: u32) {
        let s = self.thread(t);
        let after = std::mem::take(&mut s.after_fence);
        join(&mut s.view, &after);
    }

    /// Of the cell's stores up to that one, the last to each of these bytes: what a load that sees it has read.
    pub(super) fn sources(&self, p: Part, last: u32) -> [u32; 8] {
        let h = self.history.get(&p.cell).map_or(&[][..], |h| h);
        let mut out = [0; 8];
        for b in p.bytes() {
            out[b] = h.get(last as usize).map_or(0, |s| s.last[b]);
        }
        out
    }

    /// `leads`: what it loads is a reference, and loads through that come after this one. `value` is the last one.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn load(
        &mut self,
        t: u32,
        p: Part,
        order: Order,
        base: i64,
        older: usize,
        leads: bool,
        value: i64,
    ) -> i64 {
        let last = self.choices(t, p, order, base)[older];
        let sources = self.sources(p, last);
        let value = self.history.get(&p.cell).map_or(value, |h| p.cut(h[last as usize].cell));
        let mut carries = View::new();
        for (n, b) in p.bytes().enumerate() {
            if sources[b] > 0 && !sources[p.from..p.from + n].contains(&sources[b]) {
                join(&mut carries, &self.history[&p.cell][sources[b] as usize].carries);
            }
        }
        if self.jam {
            self.follows_freezes(t, p, base, sources, value);
        }
        let follows = if self.jam {
            self.history.get(&p.cell).map(|h| h[sources[p.from] as usize].frozen.clone()).unwrap_or_default()
        } else if order == Order::Plain {
            carries.clone()
        } else {
            View::new()
        };
        let is_known = self.history.contains_key(&p.cell);
        let s = self.thread(t);
        if is_known {
            let seen = s.view.get_or_default(p.cell);
            p.bytes().for_each(|b| seen[b] = seen[b].max(sources[b]));
            if order == Order::Plain {
                join(&mut s.after_fence, &carries);
            } else {
                join(&mut s.view, &carries);
                let read = s.at_fence.get_or_default(p.cell);
                p.bytes().for_each(|b| read[b] = read[b].max(sources[b]));
                join(&mut s.at_fence, &carries);
            }
        }
        let to = if leads { crate::reference_of(value) } else { 0 };
        // What comes through the first reference comes through one that is read by it, too.
        if let Some(more) = s.through.get(&base).filter(|_| to != 0 && to != base).cloned() {
            join(s.through.entry(to).or_default(), &more);
        }
        if to != 0 && !follows.is_empty() {
            join(s.through.entry(to).or_default(), &follows);
        }
        if order == Order::Volatile && self.several {
            let s = self.thread(t);
            let stored = std::mem::take(&mut s.at_volatile);
            join(&mut s.at_fence, &stored);
            self.ordered_load(t, p, last, sources);
            *self.volatile.get_or_default(p.cell) |= p.mask();
            self.agree(t);
        }
        value
    }

    /// What was loaded, a reference or two, comes with the freezes that it was stored with. And who got it from a final field
    /// has through it what comes before that field's freeze. Simple: eight bytes that are no references may be taken for two.
    fn follows_freezes(&mut self, t: u32, p: Part, base: i64, sources: [u32; 8], value: i64) {
        let frozen = self.frozen(t, p, base).cloned();
        let through = (p.size == 8).then(|| self.threads.get(t)?.through.get(&base).cloned()).flatten();
        for (n, half) in (p.from / 4..(p.from + p.size) / 4).enumerate() {
            let to = crate::reference_of(value >> (32 * n));
            let stored = self.history.get(&p.cell).map_or(0, |h| h[sources[4 * half] as usize].freezes[half]);
            let s = self.thread(t);
            if to != 0 && stored > 0 {
                let known = s.freezes.entry(to).or_default();
                *known = stored.max(*known);
            }
            for more in frozen.iter().chain(&through).filter(|_| to != 0) {
                join(s.through.entry(to).or_default(), more);
            }
        }
    }

    /// A volatile load saw the cell as it was after its store number `last`. In the order of the volatile accesses it
    /// comes after what it read, and before all later stores to these bytes: so also before whatever comes after those,
    /// some of which has been done.
    pub(super) fn ordered_load(&mut self, t: u32, p: Part, last: u32, sources: [u32; 8]) {
        let mut before = std::mem::take(&mut self.thread(t).before);
        let stores = self.history.get(&p.cell).map_or(&[][..], |h| h);
        // The volatile stores to a byte are in that order too: the last has the others before it.
        for b in p.bytes().filter(|b| sources[*b] > 0) {
            let up_to = &stores[..=sources[b] as usize];
            let mut to_it = later(up_to, Part { from: b, size: 1, ..p }, 0).map(|n| &stores[n as usize]);
            if let Some(s) = to_it.find(|s| !s.before.is_empty()) {
                join(&mut before, &s.before);
            }
        }
        if later(stores, p, last).next().is_some() {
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
        self.threads.living_mut(t).before = before;
    }

    pub(super) fn before_part(&mut self, p: Part) -> &mut View {
        let all = self.before.get_or_default(p.cell);
        let i = all.iter().position(|b| b.0 == p.mask()).unwrap_or_else(|| {
            all.push((p.mask(), View::new()));
            all.len() - 1
        });
        &mut all[i].1
    }

    /// Another process stored it. Simple: who sees it, acquiring, sees what other processes stored before.
    pub(super) fn stored_elsewhere(&mut self, p: Part, was: u64, value: i64) {
        if self.several {
            self.elsewhere += 1;
            let one = |mask, last, cell, elsewhere, carries| Stored {
                mask,
                last,
                cell,
                carries,
                freezes: [0; 2],
                frozen: View::new(),
                before: View::new(),
                elsewhere,
            };
            let carries = View::from_iter([(ELSEWHERE, [self.elsewhere; 8])]);
            let all = self.history.get_or_insert_with(p.cell, || vec![one(0xff, [0; 8], was, 0, View::new())]);
            all.push(one(p.mask(), with_this(all, p), p.put(was, value), self.elsewhere, carries));
        }
    }

    /// All stores to these bytes till now are as if they had stored this.
    pub(super) fn had_always(&mut self, p: Part, value: i64) {
        for s in self.history.get_mut(&p.cell).into_iter().flatten() {
            s.cell = p.put(s.cell, value);
        }
    }

    /// The cell was this before.
    pub(super) fn store(&mut self, t: u32, p: Part, was: u64, value: i64, order: Order) {
        if !self.several {
            return;
        }
        if order == Order::Volatile {
            *self.volatile.get_or_default(p.cell) |= p.mask();
        }
        let mut freezes = [0; 2];
        for (n, half) in (p.from / 4..(p.from + p.size) / 4).enumerate().filter(|_| self.jam) {
            freezes[half] = self.knows_freezes(t, crate::reference_of(value >> (32 * n)));
        }
        let h = self.history.get_or_insert_with(p.cell, || {
            vec![Stored {
                mask: 0xff,
                last: [0; 8],
                cell: was,
                carries: View::new(),
                freezes: [0; 2],
                frozen: View::new(),
                before: View::new(),
                elsewhere: 0,
            }]
        });
        self.kept += 1;
        let at = h.len();
        h.push(Stored {
            mask: p.mask(),
            last: with_this(h, p),
            cell: p.put(was, value),
            carries: View::new(),
            freezes,
            frozen: View::new(),
            before: View::new(),
            elsewhere: 0,
        });
        let s = self.thread(t);
        let seen = s.view.get_or_default(p.cell);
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
            let own = before.get_or_default(p.cell);
            p.bytes().for_each(|b| own[b] = at as u32);
            self.before_part(p).clone_from(&before);
            self.history.get_mut(&p.cell).expect("made above")[at].before.clone_from(&before);
            let s = self.threads.living_mut(t);
            s.before = before;
            s.at_volatile.clone_from(&s.view);
        }
    }
}

impl Views {
    pub(super) fn store_fence(&mut self, t: u32, stays: Stays) {
        if matches!(stays, Stays::Return | Stays::Made) {
            return;
        }
        let jam = self.jam;
        let s = self.thread(t);
        if jam && stays == Stays::Final {
            s.frozen.clone_from(&s.view);
        } else {
            s.at_fence.clone_from(&s.view);
        }
    }
}
