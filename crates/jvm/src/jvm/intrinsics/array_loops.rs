//! Loops over arrays that HotSpot has code of its own for, mostly of strings: a hash code, what is equal, where a byte is.
//! One instruction does them, and comes again for each element: it makes the loads that the JDK's Java loop makes, in the
//! same order, each a step, and what the loop does between them is no step.

use crate::guest::{Answer, Request, Stop};
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Narrow, Trouble, Ty, Width};
use crate::memory::Order;
use serde::{Deserialize, Serialize};
use Ins::*;

/// What it takes, the last on top, and gives.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Scan {
    /// A number, an array, from where, to where, and what HotSpot calls the elements' type: 31 times the number and the
    /// next element, again and again.
    Hash,
    /// One of those. Only made by [`Scan::Hash`].
    Hashed,
    /// A byte, an array of bytes, from where, to where, and [`NONE`]: where the first such is, or -1.
    Find,
    /// The same for the first that is less than 0, whatever the number.
    Negative,
    /// [`NONE`], an array of bytes, from where, another, from where, to where in the first, and [`NONE`]: 1 if they are the same.
    Same,
    /// [`Scan::Find`] and [`Scan::Same`] with two bytes of the array for each character.
    FindChar,
    SameChars,
    /// The first array has two for each, the other one.
    SameMixed,
    /// The first has one, the other two; and it gives the difference of the first two that aren't the same, or 0.
    Apart,
    /// 0, an object, from which offset, another, from which offset, how many bytes, 0, and 0: how many bytes there are from
    /// the first that differs on. Each load is as wide as fits.
    Differs,
}

/// Where a loaded byte will be.
pub(crate) const NONE: i64 = i64::MIN;

impl Scan {
    fn operands(self) -> usize {
        match self {
            Scan::Hash | Scan::Find | Scan::FindChar | Scan::Negative => 5,
            Scan::Same | Scan::SameChars | Scan::SameMixed | Scan::Apart => 7,
            Scan::Differs => 8,
            Scan::Hashed => unreachable!("it stands in no code"),
        }
    }

    /// Whether it compares two arrays, one element after the other.
    fn is_of_two(self) -> bool {
        matches!(self, Scan::Same | Scan::SameChars | Scan::SameMixed | Scan::Apart)
    }

    /// Whether the characters in the first array have two bytes, and those in the second.
    fn two_bytes(self) -> [bool; 2] {
        match self {
            Scan::FindChar | Scan::SameChars => [true, true],
            Scan::SameMixed => [true, false],
            Scan::Apart => [false, true],
            _ => [false, false],
        }
    }

    /// The next load: the array, the index and the element, and which operands the first two are.
    fn next(self, jvm: &Jvm, o: &[i64]) -> Result<Option<(u64, Element, [usize; 2])>, Trouble> {
        let one = |array: usize, i: usize| {
            Ok(Some(match self.two_bytes()[array / 3] {
                false => (jvm.bytes_at(o[array], o[i], 1)?, Element::Byte, [array, i]),
                true => (jvm.bytes_at(o[array], 2 * o[i], 2)?, Element::Char, [array, i]),
            }))
        };
        match self {
            Scan::Hash if o[2] < o[3] => {
                let e = match o[4] {
                    4 | 8 => Element::Byte,
                    5 => Element::Char,
                    9 => Element::Short,
                    10 => Element::Int,
                    t => return Err(Stop(format!("a hash code of elements of type {t}")).into()),
                };
                // A string's bytes, two for each char.
                let at = match e {
                    Element::Char if jvm.each(o[1], Element::Any)? == Element::Byte => {
                        jvm.bytes_at(o[1], 2 * o[2], 2)?
                    }
                    _ => jvm.element(o[1], o[2], e)?,
                };
                Ok(Some((at, e, [1, 2])))
            }
            Scan::Find | Scan::FindChar | Scan::Negative if o[4] == NONE && o[2] < o[3] => one(1, 2),
            _ if self.is_of_two() && o[6] == NONE && o[2] < o[5] => {
                if o[0] == NONE {
                    one(1, 2)
                } else {
                    one(3, 4)
                }
            }
            // The last says how many of the two it has loaded.
            Scan::Differs if o[7] < 2 && o[5] > 0 => {
                let e = wide(jvm, o);
                let i = if o[7] == 0 { 1 } else { 3 };
                Ok(Some((jvm.at_offset(o[i], o[i + 1], e.size() as i64)?, e, [i, i + 1])))
            }
            _ => Ok(None),
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &Slots) -> Result<Request, Trouble> {
        let from = slots.len() - self.operands();
        Ok(match self.next(jvm, &slots[from..])? {
            None => Request::Own,
            Some((at, e, of)) => {
                let address = slots.known_at(from + of[0]).and(slots.known_at(from + of[1]));
                let base = slots[from + of[0]];
                Request::Load { at, size: e.size(), order: Order::Plain, base, leads: false, address }
            }
        })
    }

    /// Whether it is through.
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots, answer: Answer) -> Result<bool, Trouble> {
        let from = slots.len() - self.operands();
        let next = self.next(jvm, &slots[from..])?;
        if let Some((_, e, of)) = next {
            // A Latin-1 character has no sign. So it is too if the load is put off.
            let is_character = match self {
                Scan::Hash => slots[from + 4] == 4,
                _ => matches!(self, Scan::SameMixed | Scan::Apart) && e == Element::Byte,
            };
            let e = if is_character { Element::Unsigned } else { e };
            slots.promised(e);
            let v = e.cut(answer.word()?);
            if self == Scan::Hash {
                slots.push(v);
                let loaded = (v, slots.known(0));
                slots.leave(1);
                slots.makes(Ins::Scan(Scan::Hashed), &[from], Some(loaded));
            } else {
                let to = match (self, of[0]) {
                    (_, 1) if self.is_of_two() => 0,
                    (_, _) if self.is_of_two() => 6,
                    (Scan::Differs, 1) => 0,
                    (Scan::Differs, _) => 6,
                    _ => 4,
                };
                slots.set(from + to, v);
                if self == Scan::Differs {
                    // How many it has loaded isn't what was loaded, which may still be to come.
                    slots.end();
                    slots.set(from + 7, slots[from + 7] + 1);
                }
            }
            slots.end();
        }
        let given = match self {
            Scan::Hash => {
                if next.is_some() {
                    slots.set(from + 2, slots[from + 2] + 1);
                }
                (slots[from + 2] >= slots[from + 3]).then_some(None)
            }
            // It branches: what was loaded has to be there.
            _ if (from..slots.len()).any(|i| slots.known_at(i).open().is_some()) => None,
            Scan::Differs => differs(jvm, slots, from).map(Some),
            _ => self.tests(slots, from).map(Some),
        };
        let Some(given) = given else { return Ok(false) };
        if let Some(v) = given {
            slots.set(from, v);
        }
        slots.truncate(from + 1);
        Ok(true)
    }

    /// Looks at what was loaded, and goes on by one. What it gives, if it is through.
    fn tests(self, slots: &mut Slots, from: usize) -> Option<i64> {
        let o = &slots[from..];
        let (at, end) = match self {
            _ if self.is_of_two() => {
                let same = (self != Scan::Apart) as i64;
                if o[2] >= o[5] {
                    return Some(same);
                }
                if o[6] == NONE {
                    return None;
                }
                if o[0] != o[6] {
                    return Some(if self == Scan::Apart { o[0] - o[6] } else { 0 });
                }
                (&[2, 4][..], 5)
            }
            _ => {
                if o[2] >= o[3] {
                    return Some(-1);
                }
                if if self != Scan::Negative { o[4] == o[0] } else { o[4] < 0 } {
                    return Some(o[2]);
                }
                (&[2][..], 3)
            }
        };
        let through = o[2] + 1 == o[end];
        for i in at {
            slots.set(from + i, slots[from + i] + 1);
        }
        for i in if self.is_of_two() { &[0, 6][..] } else { &[4][..] } {
            slots.set(from + i, NONE);
        }
        match self {
            _ if !through => None,
            _ if self.is_of_two() => Some((self != Scan::Apart) as i64),
            _ => Some(-1),
        }
    }

    pub(crate) fn calculated(self, of: &[i64]) -> i64 {
        (of[0] as i32).wrapping_mul(31).wrapping_add(of[1] as i32) as i64
    }

    /// How many of its operands, from the top, have to be known now.
    pub(crate) fn needs(self, slots: &Slots) -> usize {
        match self {
            // Not the hash code so far.
            Scan::Hash => 4,
            // It loads the second before it compares.
            Scan::Differs if slots[slots.len() - 1] == 1 => 7,
            _ if self.is_of_two() && slots.last() == Some(&NONE) => 6,
            _ => self.operands(),
        }
    }
}

/// What [`Scan::Differs`] loads next: as many bytes as both offsets are multiples of and as there are still, up to a register.
fn wide(jvm: &Jvm, o: &[i64]) -> Element {
    let most = if jvm.width == Width::Bits32 { 4 } else { 8 };
    let fits = 1 << (o[2] | o[4] | most).trailing_zeros();
    let left = o[5].ilog2();
    match fits.min(1 << left) {
        8 => Element::Wide,
        4 => Element::Int,
        2 => Element::Char,
        _ => Element::Byte,
    }
}

/// [`Scan::tests`] for [`Scan::Differs`].
fn differs(jvm: &Jvm, slots: &mut Slots, from: usize) -> Option<i64> {
    let o = &slots[from..];
    let left = o[5];
    if left == 0 {
        return Some(0);
    }
    if o[7] < 2 {
        return None;
    }
    let size = wide(jvm, o).size() as i64;
    // The lowest byte is then the first.
    let differ = jvm.byte_order().as_little(o[0] ^ o[6], size as u8);
    if differ != 0 {
        return Some(left - (differ.trailing_zeros() / 8) as i64);
    }
    for (i, by) in [(2, size), (4, size), (5, -size)] {
        slots.set(from + i, slots[from + i] + by);
    }
    slots.set(from + 7, 0);
    (left == size).then_some(0)
}

impl Jvm {
    /// `vectorizedMismatch(a, from, b, from, length, the binary logarithm of an element's size)`: it leaves what is less than
    /// an int, or of ints and longs less than a long, and says how many elements that is, inverted.
    pub(crate) fn first_that_differs(&mut self) -> Vec<Ins> {
        // Behind the parameters: how many bytes there are, and at how many of them it looks.
        let (size, bytes, end, at) = (7, 8, 9, 10);
        // A long in one slot, as there may be more bytes than an int can count.
        let long = |by| [Const(0), Do(Ty::Long, by), Pop(1)];
        let shift = |by| [Const(0), Local(size), Do(Ty::Long, by), Pop(1)];
        let mut code = Code::new(&[Local(6)]);
        code.add(&shift(self::Do::Shl)).add(&[
            SetLocal(bytes),
            Local(bytes),
            Const(0),
            Const(-8),
            Local(size),
            Const(2),
        ]);
        code.add(&[IfTwo(self::If::Ge, label(0)), Pop(1), Const(-4)]).mark(0);
        code.add(&long(self::Do::And)).add(&[SetLocal(end)]);
        code.add(&[Const(0), Local(0), Local(1), Local(3), Local(4), Local(end), Const(0), Const(0)]);
        code.add(&[Scan(Scan::Differs), SetLocal(at), Local(end), Const(0), Local(at)]);
        code.add(&long(self::Do::Sub)).add(&[SetLocal(at)]);
        code.add(&[Local(at), Local(end), IfTwo(self::If::Eq, label(1))]);
        code.add(&[Local(at)]).add(&shift(self::Do::Shr)).add(&[ReturnValue]);
        code.mark(1).add(&[Local(end), Const(0), Local(bytes)]).add(&long(self::Do::Sub)).add(&shift(self::Do::Shr));
        // So many are left, but below 0: with 1 less it is the inverse.
        code.add(&[Const(1), Do(Ty::Int, self::Do::Sub), ReturnValue]).end()
    }

    /// `Arrays.equals(a, b)` for arrays of bytes, or of chars.
    pub(crate) fn same_arrays(&mut self, each: Element) -> Vec<Ins> {
        let (yes, no, first) = (label(0), label(1), self.offset_of_first(each) as i64);
        let mut code = Code::new(&[Local(0), Local(1), IfTwo(self::If::Eq, yes)]);
        code.add(&[Local(0), If(self::If::Eq, no), Local(1), If(self::If::Eq, no)]);
        code.add(&[Local(0), Length, Local(1), Length, IfTwo(self::If::Ne, no)]);
        code.add(&[Const(0), Local(0), Const(first), Local(1), Const(first), Local(0), Length]);
        code.add(&[
            Const(0),
            Const(each.size().ilog2() as i64),
            Do(Ty::Long, self::Do::Shl),
            Pop(1),
            Const(0),
            Const(0),
        ]);
        code.add(&[Scan(Scan::Differs), If(self::If::Ne, no)]);
        code.mark(0).add(&[Const(1), ReturnValue]).mark(1).add(&[Const(0), ReturnValue]).end()
    }

    /// `vectorizedHashCode(array, from, length, first, type)`.
    pub(crate) fn hash_of_array(&mut self) -> Vec<Ins> {
        let end = [Local(1), Local(2), Do(Ty::Int, self::Do::Add)];
        Code::new(&[Local(3), Local(0), Local(1)]).add(&end).add(&[Local(4), Scan(Scan::Hash), ReturnValue]).end()
    }

    /// `countPositives(bytes, from, length)`: exactly how many there are before the first negative one. A JVM may say fewer.
    pub(crate) fn count_positives(&mut self) -> Vec<Ins> {
        let end = [Local(1), Local(2), Do(Ty::Int, self::Do::Add)];
        let mut code = Code::new(&[Const(0), Local(0), Local(1)]);
        code.add(&end).add(&[Const(NONE), Scan(Scan::Negative), Dup(1, 0), If(self::If::Lt, label(0))]);
        code.add(&[Local(1), Do(Ty::Int, self::Do::Sub), ReturnValue]);
        code.mark(0).add(&[Local(2), ReturnValue]).end()
    }

    /// `hasNegatives(bytes, from, length)`, which JDK 17 has for it.
    pub(crate) fn has_negatives(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Const(0), Local(0), Local(1), Local(1), Local(2), Do(Ty::Int, self::Do::Add)]);
        code.add(&[Const(NONE), Scan(Scan::Negative), If(self::If::Lt, label(0)), Const(1), ReturnValue]);
        code.mark(0).add(&[Const(0), ReturnValue]).end()
    }

    /// `indexOfChar(bytes, char, from, to)`, and `indexOf(bytes, length, others, their length, from)`.
    pub(crate) fn index_of(&mut self, method: &str) -> Vec<Ins> {
        if method.contains("indexOfChar") {
            let mut code = Code::new(&[Local(1), Narrow(self::Narrow::Byte), Local(0), Local(2), Local(3)]);
            return code.add(&[Const(NONE), Scan(Scan::Find), ReturnValue]).end();
        }
        let (first, end) = (5, 6);
        let mut code = Code::new(&[]);
        if self.version.searches_for_empty_texts {
            code.add(&[Local(3), If(self::If::Ne, label(3)), Const(0), ReturnValue]).mark(3);
            code.add(&[Local(1), Local(4), Do(Ty::Int, self::Do::Sub), Local(3), IfTwo(self::If::Lt, label(1))]);
        }
        code.add(&[Local(2), Const(0), GetElement(Element::Byte), SetLocal(first)]);
        code.add(&[Local(1), Local(3), Do(Ty::Int, self::Do::Sub), SetLocal(end), Inc(end, 1)]);
        code.mark(0).add(&[Local(first), Local(0), Local(4), Local(end), Const(NONE), Scan(Scan::Find)]);
        code.add(&[Dup(1, 0), SetLocal(4), If(self::If::Lt, label(1))]);
        // The first byte is there. Are the others?
        code.add(&[Const(NONE), Local(0), Local(4), Const(1), Do(Ty::Int, self::Do::Add), Local(2), Const(1)]);
        code.add(&[Local(4), Local(3), Do(Ty::Int, self::Do::Add), Const(NONE), Scan(Scan::Same)]);
        code.add(&[If(self::If::Ne, label(2)), Inc(4, 1), Goto(label(0))]);
        code.mark(1).add(&[Const(-1), ReturnValue]);
        code.mark(2).add(&[Local(4), ReturnValue]).end()
    }
}
