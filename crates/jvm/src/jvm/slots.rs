//! A Java thread's locals and operands. Of each it can say which loads it was made from: a processor that lets loads
//! act out of order still has to wait for those before it can use the value, as an address for one.

use crate::jvm::{calculate, Element, Flavour, Ins};
use crate::memory::arm::Known;
use serde::{Deserialize, Serialize};
use std::ops::Deref;

/// Numbers, the innermost frame's operands last. To read one by its place says nothing of what is made from it; what is
/// pushed or set is made from all that was taken since [`Slots::begin`].
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Slots {
    /// Whose arithmetic it is.
    pub(super) flavour: Flavour,
    values: Vec<i64>,
    /// Of each, when it was known. Those that are missing at the end were from the beginning.
    known: Vec<Known>,
    taken: Known,
    /// Loads that some of them are still to come from, and what each is of.
    open: Vec<(u32, Element)>,
    /// What was made from those: it is still to come too.
    made: Vec<Made>,
    /// How many of these there have been.
    count: u32,
}

/// What an instruction makes that only calculates.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Made {
    number: u32,
    ins: Ins,
    /// The slots it takes, and when each was known.
    of: Vec<(i64, Known)>,
}

impl Deref for Slots {
    type Target = [i64];

    fn deref(&self) -> &[i64] {
        &self.values
    }
}

impl Slots {
    pub fn new(flavour: Flavour) -> Slots {
        Slots { flavour, ..Slots::default() }
    }

    /// An instruction begins, with a number that it was given.
    pub fn begin(&mut self, with: Known) {
        self.taken = with;
    }

    pub fn end(&mut self) {
        self.taken = Known::default();
    }

    /// The one at this place, for what is made next.
    pub fn take(&mut self, i: usize) -> i64 {
        self.taken = self.taken.and(self.known_at(i));
        self.values[i]
    }

    pub fn push(&mut self, v: i64) {
        self.values.push(v);
        if self.taken != Known::default() || self.known.len() == self.values.len() {
            self.know(self.values.len() - 1, self.taken);
        }
    }

    /// One that was somewhere else, with when it was known.
    pub fn put(&mut self, v: i64, k: Known) {
        self.values.push(v);
        if k != Known::default() || self.known.len() == self.values.len() {
            self.know(self.values.len() - 1, k);
        }
    }

    /// The second slot of a long or a double.
    pub fn push_second(&mut self) {
        self.values.push(0);
    }

    fn know(&mut self, i: usize, k: Known) {
        if self.known.len() <= i {
            self.known.resize(i + 1, Known::default());
        }
        self.known[i] = k;
    }

    pub fn pop(&mut self) -> Option<i64> {
        let i = self.values.len().checked_sub(1)?;
        let v = self.take(i);
        self.truncate(i);
        Some(v)
    }

    /// Takes so many.
    pub fn drop(&mut self, n: usize) {
        let to = self.values.len() - n;
        for k in self.known.iter().skip(to) {
            self.taken = self.taken.and(*k);
        }
        self.truncate(to);
    }

    /// Takes so many off that nothing is made from.
    pub fn leave(&mut self, n: usize) {
        self.truncate(self.values.len() - n);
    }

    /// So many are left; what goes isn't used.
    pub fn truncate(&mut self, n: usize) {
        self.values.truncate(n);
        self.known.truncate(n);
    }

    pub fn split_off(&mut self, at: usize) -> Vec<i64> {
        let these = self.values[at..].to_vec();
        self.drop(these.len());
        these
    }

    pub fn extend(&mut self, all: impl IntoIterator<Item = i64>) {
        all.into_iter().for_each(|v| self.push(v));
    }

    /// Zeros, until there are so many.
    pub fn fill_up(&mut self, n: usize) {
        self.values.resize(n, 0);
    }

    pub fn set(&mut self, i: usize, v: i64) {
        self.values[i] = v;
        if self.taken != Known::default() || i < self.known.len() {
            self.know(i, self.taken);
        }
    }

    /// Copies of the last ones, under so many more.
    pub fn duplicate(&mut self, n: usize, under: usize) {
        let from = self.values.len() - n;
        let to = from - under;
        if self.known.len() > to {
            self.known.resize(self.values.len(), Known::default());
            self.known.extend_from_within(from..);
            self.known[to..].rotate_right(n);
        }
        self.values.extend_from_within(from..);
        self.values[to..].rotate_right(n);
    }

    /// The last two change places.
    pub fn swap(&mut self) {
        let n = self.values.len();
        self.values.swap(n - 1, n - 2);
        if self.known.len() > n - 2 {
            self.known.resize(n, Known::default());
            self.known.swap(n - 1, n - 2);
        }
    }

    pub fn known_at(&self, i: usize) -> Known {
        self.known.get(i).copied().unwrap_or_default()
    }

    /// Of the n-th from the top: 0 is the top.
    pub fn known(&self, n: usize) -> Known {
        self.known_at(self.values.len() - 1 - n)
    }

    /// What the instruction was given may be only the promise of a value, of this kind.
    pub fn promised(&mut self, e: Element) {
        if let Some(n) = self.taken.open() {
            self.open.push((n, e));
        }
    }

    /// None is still to come: so it is but where whoever drives left a load open.
    pub fn all_there(&self) -> bool {
        self.open.is_empty() && self.made.is_empty()
    }

    /// The first load that any of them is still to come from.
    pub fn first_open(&self) -> Option<u32> {
        self.known.iter().find_map(|k| k.open())
    }

    /// What the instruction begun gives is made from these, of which some are still to come.
    pub fn make(&mut self, ins: Ins, of: Vec<(i64, Known)>) {
        let known = Known::made(self.count);
        self.made.push(Made { number: known.open().expect("it is open"), ins, of });
        self.count += 1;
        self.taken = known;
    }

    /// Pushes what such an instruction gives of these. If one is still to come, so is that.
    pub fn makes_of(&mut self, ins: Ins, of: Vec<(i64, Known)>) {
        let v = if of.iter().any(|o| o.1.open().is_some()) {
            self.make(ins, of);
            0
        } else {
            self.taken = of.iter().fold(Known::default(), |k, o| k.and(o.1));
            calculate(self.flavour, ins, &of.iter().map(|o| o.0).collect::<Vec<_>>())
        };
        self.push(v);
        self.end();
    }

    /// The first of these places is what such an instruction gives of them all and of one more number. If one is still to
    /// come, so is that.
    pub fn makes(&mut self, ins: Ins, places: &[usize], more: Option<(i64, Known)>) {
        let mut numbers = [0; 4];
        let mut known = Known::default();
        let mut is_open = false;
        let of = places.iter().map(|i| (self.values[*i], self.known_at(*i))).chain(more);
        let mut n = 0;
        for (v, k) in of.clone() {
            numbers[n] = v;
            n += 1;
            is_open |= k.open().is_some();
            known = known.and(k);
        }
        let v = if is_open {
            let of = of.collect();
            self.make(ins, of);
            0
        } else {
            self.taken = known;
            calculate(self.flavour, ins, &numbers[..n])
        };
        self.set(places[0], v);
    }

    /// The load of this number has come with this: its kind, and what it is as a value of that.
    pub fn loaded(&mut self, number: u32, value: i64) -> Option<(Element, i64)> {
        let i = self.open.iter().position(|o| o.0 == number)?;
        let kind = self.open.remove(i).1;
        Some((kind, kind.loaded(value)))
    }

    /// The number of this number is known now, wherever it stands.
    pub fn is(&mut self, number: u32, value: i64, known: Known) {
        let slots = self.values.iter_mut().zip(&mut self.known);
        let of = self.made.iter_mut().flat_map(|m| m.of.iter_mut().map(|(v, k)| (v, k)));
        for (v, k) in slots.chain(of) {
            if k.open() == Some(number) {
                (*v, *k) = (value, known);
            }
        }
    }

    /// One that can be made now: its number, what it is and when that was known.
    pub fn next_made(&mut self) -> Option<(u32, i64, Known)> {
        let i = self.made.iter().position(|m| m.of.iter().all(|o| o.1.open().is_none()))?;
        let m = self.made.remove(i);
        let known = m.of.iter().fold(Known::default(), |k, o| k.and(o.1));
        let of: Vec<_> = m.of.iter().map(|o| o.0).collect();
        Some((m.number, calculate(self.flavour, m.ins, &of), known))
    }
}
