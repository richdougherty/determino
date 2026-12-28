//! Rows of elements that HotSpot's code takes from an array at once, or gives to one: here each is a step.
//!
//! On the stack a row is the array, the index of its first, all elements, and how many they are.

use crate::guest::{Answer, Request};
use crate::jvm::slots::Slots;
use crate::jvm::{Element, Jvm, Trouble, Width};
use crate::memory::Order;
use serde::{Deserialize, Serialize};

/// One instruction for a row, which comes again for each. On top it has how many slots it has done, which begins with 0.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Row {
    /// Has only the ones that it has loaded; and leaves the row.
    Load(Element),
    /// Leaves nothing.
    Store(Element),
}

/// The next access of a row.
struct Next {
    /// Where its array stands.
    array: usize,
    /// Where the value stands, or will.
    value: usize,
    at: u64,
    /// What is loaded or stored: a long is two halves on a machine of 32 bits, the lower one first.
    part: Element,
}

impl Row {
    fn element(self) -> Element {
        match self {
            Row::Load(e) | Row::Store(e) => e,
        }
    }

    /// How many slots of the row are there.
    fn there(self, slots: &Slots) -> usize {
        match self {
            Row::Load(_) => slots[slots.len() - 1] as usize,
            Row::Store(e) => slots[slots.len() - 2] as usize * (1 + e.wide()),
        }
    }

    fn next(self, jvm: &Jvm, slots: &Slots) -> Result<Option<Next>, Trouble> {
        let (e, top) = (self.element(), slots.len() - 1);
        let (done, each) = (slots[top] as usize, 1 + e.wide());
        if done >= slots[top - 1] as usize * each {
            return Ok(None);
        }
        let array = top - 3 - self.there(slots);
        let at = jvm.element(slots[array], slots[array + 1] + (done / each) as i64, e)? + 4 * (done % each) as u64;
        let part = if e == Element::Wide && jvm.width == Width::Bits32 { Element::Int } else { e };
        Ok(Some(Next { array, value: array + 2 + done, at, part }))
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &Slots) -> Result<Request, Trouble> {
        let Some(n) = self.next(jvm, slots)? else { return Ok(Request::Own) };
        let address = slots.known_at(n.array).and(slots.known_at(n.array + 1));
        let (at, size, order) = (n.at, n.part.size(), Order::Plain);
        Ok(match self {
            Row::Load(_) => Request::Load { at, size, order, base: slots[n.array], leads: false, address },
            Row::Store(_) => {
                let value = n.part.cut(slots[n.value]);
                Request::Store { at, size, value, order, address, known: slots.known_at(n.value) }
            }
        })
    }

    /// Whether it is through.
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots, answer: Answer) -> Result<bool, Trouble> {
        let next = self.next(jvm, slots)?;
        let top = slots.len() - 1;
        let (count, mut done) = (slots[top - 1], slots[top]);
        if let Some(n) = &next {
            // A long that is one access has its second slot too.
            let is_whole = n.part == Element::Wide;
            if let Row::Load(_) = self {
                slots.leave(2);
                slots.promised(n.part);
                slots.push(n.part.cut(answer.word()?));
                if is_whole {
                    slots.push_second();
                }
                slots.end();
                slots.push(count);
                slots.push(0);
            }
            done += 1 + is_whole as i64;
        }
        let is_through = done >= count * (1 + self.element().wide() as i64);
        slots.end();
        match self {
            _ if !is_through => {
                let top = slots.len() - 1;
                slots.set(top, done);
            }
            Row::Load(_) => slots.leave(1),
            Row::Store(_) => slots.leave(4 + self.there(slots)),
        }
        Ok(is_through)
    }

    /// Which operands, from the top, have to be known: the array and the index.
    pub(crate) fn needs(self, slots: &Slots) -> std::ops::Range<usize> {
        let there = self.there(slots);
        there + 2..there + 4
    }
}

/// What these slots hold.
fn elements(jvm: &Jvm, e: Element, slots: &[i64]) -> Vec<u64> {
    let halves = jvm.width == Width::Bits32;
    let whole = |s: &[i64]| if halves && s.len() > 1 { s[1] << 32 | s[0] as u32 as i64 } else { s[0] };
    slots.chunks(1 + e.wide()).map(|s| whole(s) as u64).collect()
}

impl Slots {
    /// The elements of the row on top. Its array and index stay.
    pub(crate) fn take_row(&mut self, jvm: &Jvm, e: Element) -> Vec<u64> {
        let each = 1 + e.wide();
        let count = self.pop().unwrap_or(0) as usize * each;
        let all = self.split_off(self.len() - count);
        elements(jvm, e, &all)
    }

    /// The elements of a row that stays, under so many other slots.
    pub(crate) fn row_under(&self, jvm: &Jvm, e: Element, slots: usize) -> Vec<u64> {
        let top = self.len() - slots - 1;
        let count = self[top] as usize * (1 + e.wide());
        elements(jvm, e, &self[top - count..top])
    }

    /// These as a row, for the array and the index on top.
    pub(crate) fn give_row(&mut self, jvm: &Jvm, e: Element, all: &[u64]) {
        for v in all.iter().map(|v| *v as i64) {
            match (e, jvm.width) {
                (Element::Wide, Width::Bits32) => self.extend([v as i32 as i64, v >> 32]),
                (Element::Wide, _) => {
                    self.push(v);
                    self.push_second();
                }
                _ => self.push(e.cut(v)),
            }
        }
        self.end();
        self.push(all.len() as i64);
    }
}
