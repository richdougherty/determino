//! `String.charAt` and `String.length`: one instruction that comes again for each load of the JDK's Java code, and then gives the
//! answer. What that code does between its loads is no step.

use crate::guest::{Answer, Request};
use crate::jvm::slots::Slots;
use crate::jvm::{Element, Ins, Jvm, Trouble};
use crate::memory::Order;
use serde::{Deserialize, Serialize};
use Ins::*;

/// Where a String has its two fields, and what is asked of it. It takes the string, the index or 0, and three zeros.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct StringPart {
    value: u32,
    coder: u32,
    /// A character, or else the length.
    is_char: bool,
}

const STRING: usize = 0;
const INDEX: usize = 1;
const CODER: usize = 2;
const ARRAY: usize = 3;
/// How many loads were made.
const LOADS: usize = 4;
const OPERANDS: usize = 5;

/// How it goes on after a step.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum Then {
    /// The instruction comes again.
    Again,
    Through,
    /// There is no such character: the JDK's code finds that out once more, and throws.
    InJava,
}

/// A load: of which operand, how far behind where that begins, what, and which operand it is for. The character is for none.
type Load = (usize, u64, Element, Option<usize>);

impl StringPart {
    /// The next load, if there is one.
    fn next(self, jvm: &Jvm, o: &[i64]) -> Result<Option<Load>, Trouble> {
        let coder = (STRING, self.coder as u64, Element::Byte, Some(CODER));
        let value = (STRING, self.value as u64, Element::Reference, Some(ARRAY));
        let fields = if self.is_char { [coder, value] } else { [value, coder] };
        if let Some(field) = fields.get(o[LOADS] as usize) {
            return Ok(Some(*field));
        }
        let (each, i) = (if o[CODER] == 0 { Element::Unsigned } else { Element::Char }, o[INDEX]);
        let is_there = self.is_char && 0 <= i && i < jvm.length(o[ARRAY])? >> o[CODER];
        Ok(is_there.then(|| (ARRAY, jvm.first(each) + i as u64 * each.size() as u64, each, None)))
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &Slots) -> Result<Request, Trouble> {
        let from = slots.len() - OPERANDS;
        let Some((of, behind, e, to)) = self.next(jvm, &slots[from..])? else { return Ok(Request::Own) };
        let base = slots[from + of];
        let known = slots.known_at(from + of);
        let address = if to.is_none() { known.and(slots.known_at(from + INDEX)) } else { known };
        let at = jvm.object(base)?.at + behind;
        let leads = e == Element::Reference;
        Ok(Request::Load { at, size: e.size(), order: Order::Plain, base, leads, address })
    }

    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots, answer: Answer) -> Result<Then, Trouble> {
        let from = slots.len() - OPERANDS;
        let n = slots[from + LOADS];
        let Some((_, _, e, to)) = self.next(jvm, &slots[from..])? else {
            if self.is_char {
                return Ok(Then::InJava);
            }
            return self.length(jvm, slots, from);
        };
        slots.promised(e);
        slots.set(from + to.unwrap_or(STRING), e.loaded(answer.word()?));
        slots.end();
        let Some(to) = to else {
            slots.truncate(from + 1);
            return Ok(Then::Through);
        };
        slots.set(from + LOADS, n + 1);
        // The length needs both to be there.
        match self.is_char || n == 0 || slots.known_at(from + to).open().is_some() {
            true => Ok(Then::Again),
            false => self.length(jvm, slots, from),
        }
    }

    fn length(self, jvm: &Jvm, slots: &mut Slots, from: usize) -> Result<Then, Trouble> {
        let n = jvm.length(slots.take(from + ARRAY))? >> slots.take(from + CODER);
        slots.set(from, n);
        slots.end();
        slots.truncate(from + 1);
        Ok(Then::Through)
    }

    pub(crate) fn needs(self) -> usize {
        OPERANDS
    }
}

impl Jvm {
    /// `String.charAt(index)` or `String.length()`. None: its fields aren't these.
    pub(crate) fn part_of_string(&mut self, id: u32, is_char: bool) -> Option<Vec<Ins>> {
        let fields = &self.classes[self.methods[id as usize].class as usize].fields;
        let at = |name: &str| fields.iter().find(|f| f.name == name).map(|f| f.at);
        let part = StringPart { value: at("value")?, coder: at("coder")?, is_char };
        let index = if is_char { Local(1) } else { Const(0) };
        Some(vec![Local(0), index, Const(0), Const(0), Const(0), Ins::StringPart(part, id), ReturnValue])
    }
}
