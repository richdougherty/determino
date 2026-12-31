//! Loops that copy the characters of a text into another array, of a byte or of two for each: HotSpot has code of its own for them.
//! One instruction does it, and comes again for each load and each store, in the order of the JDK's Java loop.

use crate::guest::{Answer, Request};
use crate::jvm::link::{call, STATICALLY};
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Trouble, Ty};
use crate::memory::Order;
use serde::{Deserialize, Serialize};
use Ins::*;

/// It takes an array and from where, one and to where, how many, 0 and [`NONE`], the last on top. It gives how many it copied.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Text {
    /// How many bytes a character has there.
    from: u8,
    to: u8,
    /// It ends before one that is larger, if any here is.
    most: u16,
}

/// Where a character will be that was loaded and not stored.
const NONE: i64 = i64::MIN;
const FROM: usize = 0;
const TO: usize = 2;
const COUNT: usize = 4;
const DONE: usize = 5;
const LOADED: usize = 6;
const OPERANDS: usize = 7;

impl Text {
    /// The next character that is loaded or stored: its place in memory.
    fn next(self, jvm: &Jvm, o: &[i64]) -> Result<Option<u64>, Trouble> {
        if o[DONE] >= o[COUNT] || self.is_over(o) {
            return Ok(None);
        }
        let (array, each) = if o[LOADED] == NONE { (FROM, self.from) } else { (TO, self.to) };
        let i = o[array + 1] + o[DONE];
        // A string's bytes, two for each character.
        if each == 2 && jvm.each(o[array], Element::Any)? == Element::Byte {
            return Ok(Some(jvm.bytes_at(o[array], 2 * i, 2)?));
        }
        Ok(Some(jvm.element(o[array], i, element(each))?))
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &Slots) -> Result<Request, Trouble> {
        let first = slots.len() - OPERANDS;
        let o = &slots[first..];
        let Some(at) = self.next(jvm, o)? else { return Ok(Request::Own) };
        let known = |i: usize| slots.known_at(first + i);
        let address = |array: usize| known(array).and(known(array + 1));
        let order = Order::Plain;
        Ok(if o[LOADED] == NONE {
            Request::Load { at, size: self.from, order, base: o[FROM], leads: false, address: address(FROM) }
        } else {
            let value = element(self.to).cut(o[LOADED]);
            Request::Store { at, size: self.to, value, order, address: address(TO), known: known(LOADED) }
        })
    }

    /// Whether it is through.
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots, answer: Answer) -> Result<bool, Trouble> {
        let first = slots.len() - OPERANDS;
        let is_there = self.next(jvm, &slots[first..])?.is_some();
        if is_there && slots[first + LOADED] == NONE {
            // Without a sign, also if the load is put off.
            let e = if self.from == 1 { Element::Unsigned } else { Element::Char };
            slots.promised(e);
            slots.set(first + LOADED, e.cut(answer.word()?));
            slots.end();
            // One that is still to come is looked at later.
            if slots.known(0).open().is_some() || !self.is_over(&slots[first..]) {
                return Ok(false);
            }
        } else if is_there {
            slots.set(first + DONE, slots[first + DONE] + 1);
            slots.set(first + LOADED, NONE);
            if slots[first + DONE] < slots[first + COUNT] {
                return Ok(false);
            }
        }
        slots.set(first, slots[first + DONE]);
        slots.truncate(first + 1);
        Ok(true)
    }

    fn is_over(self, o: &[i64]) -> bool {
        o[LOADED] > self.most as i64
    }

    /// How many of its operands, from the top, have to be known now: not what it stores, unless it branches on that.
    pub(crate) fn needs(self) -> std::ops::Range<usize> {
        (self.most == u16::MAX) as usize..OPERANDS
    }
}

fn element(bytes: u8) -> Element {
    if bytes == 1 {
        Element::Byte
    } else {
        Element::Char
    }
}

impl Jvm {
    /// `compress(from, start, to, at, length)` of `StringUTF16`, `inflate` of `StringLatin1`, and `StringCoding`'s two
    /// `implEncode…` for what is ISO 8859-1 and what is ASCII, whose operands are the same. Each gives how many it copied.
    pub(crate) fn copied_text(&mut self, method: &str) -> Vec<Ins> {
        let text = match method {
            m if m.contains("inflate") => Text { from: 1, to: 2, most: u16::MAX },
            m if m.contains("Ascii") => Text { from: 2, to: 1, most: 0x7f },
            _ => Text { from: 2, to: 1, most: 0xff },
        };
        let mut code = Code::new(&[]);
        // The JDK's loop over a string's bytes has no check of its own, but one before it.
        if method.contains("StringUTF16.compress([B") {
            code.add(&self.checks_a_part(&[Local(1), Local(4), Local(0)]));
        } else if method.contains("StringLatin1.inflate([BI[B") {
            code.add(&self.checks_a_part(&[Local(3), Local(4), Local(2)]));
        }
        code.add(&[Local(0), Local(1), Local(2), Local(3), Local(4), Const(0), Const(NONE), Ins::Text(text)]);
        code.add(&[if method.ends_with('I') { ReturnValue } else { Return }]).end()
    }

    /// Of the array, from there on and so many, unless whoever calls has done it.
    fn checks_a_part(&mut self, part: &[Ins]) -> Vec<Ins> {
        if self.version.checks_texts_first {
            return vec![];
        }
        let check = self.refer(call(STATICALLY, "java/lang/StringUTF16", "checkBoundsOffCount(II[B)V"));
        [part, &[check]].concat()
    }

    /// `StringUTF16.getChars(bytes, from, to, chars, at)`.
    pub(crate) fn text_as_chars(&mut self) -> Vec<Ins> {
        let count = [Local(2), Local(1), Do(Ty::Int, self::Do::Sub)];
        let mut code = Code::new(&[Local(1), Local(2), IfTwo(self::If::Ge, label(0))]);
        code.add(&self.checks_a_part(&[&[Local(1)], &count[..], &[Local(0)]].concat()));
        code.add(&[Local(0), Local(1), Local(3), Local(4)]).add(&count);
        code.add(&[Const(0), Const(NONE), Ins::Text(Text { from: 2, to: 2, most: u16::MAX })])
            .mark(0)
            .add(&[Return])
            .end()
    }

    /// `StringUTF16.toBytes(chars, from, length)`: a new array.
    pub(crate) fn chars_as_text(&mut self) -> Vec<Ins> {
        let new = self.refer(call(STATICALLY, "java/lang/StringUTF16", "newBytesFor(I)[B"));
        let mut code = Code::new(&[Local(2), new, SetLocal(3), Local(0), Local(1), Local(3), Const(0), Local(2)]);
        code.add(&[Const(0), Const(NONE), Ins::Text(Text { from: 2, to: 2, most: u16::MAX }), Local(3), ReturnValue])
            .end()
    }
}
