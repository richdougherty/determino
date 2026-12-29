//! Comparisons of strings. `String.equals` is one instruction that comes again for each load: the objects' coders, their
//! arrays, and then the bytes, as many at a time as fit. What the Java code does between its loads is no step.

use crate::guest::{Answer, Request};
use crate::jvm::instructions::Element;
use crate::jvm::intrinsics::array_loops::Scan;
use crate::jvm::intrinsics::numbers::Calculation;
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, If, Ins, Jvm, Trouble, Ty, Width};
use crate::memory::Order;
use serde::{Deserialize, Serialize};
use Ins::*;

const STRING: &str = "java/lang/String";

/// `a.equals(b)` of a String: where its two fields are. It takes the two objects and seven slots of its own, which begin
/// with 0, and gives 1 or 0.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct SameText {
    value: u32,
    coder: u32,
}

const A: usize = 0;
const B: usize = 1;
/// The arrays of both.
const ARRAY: usize = 2;
const OTHER: usize = 3;
/// The two that are compared.
const FIRST: usize = 4;
const SECOND: usize = 5;
/// How many loads were made: two of coders, two of arrays, and then of the bytes in turn.
const LOADS: usize = 6;
/// Whether the last of them is still to be looked at.
const LOADED: usize = 7;
/// How many bytes are the same so far.
const SAME: usize = 8;
const OPERANDS: usize = 9;

impl SameText {
    /// The answer if it needs no load.
    fn at_once(jvm: &Jvm, o: &[i64]) -> Result<Option<i64>, Trouble> {
        Ok(match (o[A], o[B]) {
            (a, b) if a == b => Some(1),
            (_, 0) => Some(0),
            (_, b) if &*jvm.class_of(b)?.name != STRING => Some(0),
            _ => None,
        })
    }

    /// As many bytes as there are still, up to a register, at a multiple of that.
    fn piece(jvm: &Jvm, o: &[i64]) -> Result<Element, Trouble> {
        let most = if jvm.width == Width::Bits32 { 4 } else { 8 };
        let at = jvm.first(Element::Byte) as i64 + o[SAME];
        let left = jvm.length(o[ARRAY])? - o[SAME];
        let fits = 1 << (at | most).trailing_zeros();
        Ok(match fits.min(1i64 << left.ilog2()) {
            8 => Element::Wide,
            4 => Element::Int,
            2 => Element::Char,
            _ => Element::Byte,
        })
    }

    /// The next load: of which operand, how far behind where that begins, and what.
    fn next(self, jvm: &Jvm, o: &[i64]) -> Result<Option<(usize, u64, Element)>, Trouble> {
        if o[LOADED] != 0 || o[LOADS] == 0 && SameText::at_once(jvm, o)?.is_some() {
            return Ok(None);
        }
        Ok(Some(match o[LOADS] {
            n @ (0 | 1) => ([A, B][n as usize], self.coder as u64, Element::Byte),
            n @ (2 | 3) => ([A, B][n as usize - 2], self.value as u64, Element::Reference),
            n => {
                let array = [ARRAY, OTHER][n as usize % 2];
                (array, jvm.first(Element::Byte) + o[SAME] as u64, SameText::piece(jvm, o)?)
            }
        }))
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &Slots) -> Result<Request, Trouble> {
        let from = slots.len() - OPERANDS;
        let Some((of, behind, e)) = self.next(jvm, &slots[from..])? else { return Ok(Request::Own) };
        let base = slots[from + of];
        // Each object is there: null has no field.
        let at = jvm.object(base)?.at + behind;
        let (leads, address) = (e == Element::Reference, slots.known_at(from + of));
        Ok(Request::Load { at, size: e.size(), order: Order::Plain, base, leads, address })
    }

    /// Whether it is through.
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut Slots, answer: Answer) -> Result<bool, Trouble> {
        let from = slots.len() - OPERANDS;
        if let Some((_, _, e)) = self.next(jvm, &slots[from..])? {
            let n = slots[from + LOADS];
            let to = [FIRST, SECOND, ARRAY, OTHER].get(n as usize).copied().unwrap_or([FIRST, SECOND][n as usize % 2]);
            slots.promised(e);
            slots.set(from + to, e.cut(answer.word()?));
            slots.end();
            slots.set(from + LOADS, n + 1);
            slots.set(from + LOADED, 1);
            // It branches on it, or goes where it says: it has to be there.
            if slots.known_at(from + to).open().is_some() {
                return Ok(false);
            }
        }
        let Some(is_same) = self.looks(jvm, slots, from)? else { return Ok(false) };
        slots.set(from, is_same);
        slots.truncate(from + 1);
        Ok(true)
    }

    /// Looks at what was loaded last. The answer, if that settles it.
    fn looks(self, jvm: &Jvm, slots: &mut Slots, from: usize) -> Result<Option<i64>, Trouble> {
        let o = &slots[from..];
        let (loads, is_same) = (o[LOADS], o[FIRST] == o[SECOND]);
        let answer = match loads {
            0 => return SameText::at_once(jvm, o),
            2 => (!is_same).then_some(0),
            4 => match (jvm.length(o[ARRAY])?, jvm.length(o[OTHER])?) {
                (0, 0) => Some(1),
                (n, other) => (n != other).then_some(0),
            },
            n if n % 2 == 1 => None,
            _ if !is_same => Some(0),
            _ => {
                let (same, all) = (o[SAME] + SameText::piece(jvm, o)?.size() as i64, jvm.length(o[ARRAY])?);
                slots.set(from + SAME, same);
                (same == all).then_some(1)
            }
        };
        slots.set(from + LOADED, 0);
        Ok(answer)
    }

    pub(crate) fn needs(self) -> usize {
        OPERANDS
    }
}

impl Jvm {
    /// `String.equals(other)`. None: its fields aren't these.
    pub(crate) fn same_text(&mut self, id: u32) -> Option<Vec<Ins>> {
        let fields = &self.classes[self.methods[id as usize].class as usize].fields;
        let at = |name: &str| fields.iter().find(|f| f.name == name).map(|f| f.at);
        let same = SameText { value: at("value")?, coder: at("coder")? };
        let own = [Const(0); OPERANDS - 2];
        Some([&[Local(0), Local(1)][..], &own, &[SameText(same), ReturnValue]].concat())
    }

    /// `equals(a, b)` of two strings' bytes.
    pub(crate) fn same_bytes(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[Local(0), Length, Local(1), Length, IfTwo(self::If::Ne, label(0))]);
        code.add(&self.differ(&[Local(0), Length])).add(&[If(self::If::Ne, label(0)), Const(1), ReturnValue]);
        code.mark(0).add(&[Const(0), ReturnValue]).end()
    }

    /// How many of so many first bytes of the arrays there are from the first that differs on.
    fn differ(&self, bytes: &[Ins]) -> Vec<Ins> {
        let first = Const(self.first(Element::Byte) as i64);
        let from = [Const(0), Local(0), first, Local(1), first];
        [&from[..], bytes, &[Const(0), Const(0), Scan(self::Scan::Differs)]].concat()
    }

    /// `compareTo(a, b)` of two strings' bytes, of one or of two for each character: the difference of the first two
    /// characters that aren't the same, or if one text begins the other, of their lengths.
    pub(crate) fn compared_text(&mut self, each: Element) -> Vec<Ins> {
        let (bytes, at) = (2, 3);
        let shift = [Const(each.size().ilog2() as i64), Do(Ty::Int, self::Do::Shr)];
        let minus = Do(Ty::Int, self::Do::Sub);
        let of = |array| [Local(array), Local(at), GetElement(each)];
        let cut = [Const(0xff), Do(Ty::Int, self::Do::And)];
        let cut = if each == Element::Byte { &cut[..] } else { &[] };
        let mut code = Code::new(&[Local(0), Length, Local(1), Length, Calculate(Calculation::MinInt, false)]);
        code.add(&[SetLocal(bytes)]).add(&self.differ(&[Local(bytes)]));
        code.add(&[Dup(1, 0), SetLocal(at), If(self::If::Eq, label(0))]);
        code.add(&[Local(bytes), Local(at), minus]).add(&shift).add(&[SetLocal(at)]);
        code.add(&of(0)).add(cut).add(&of(1)).add(cut).add(&[minus, ReturnValue]);
        code.mark(0).add(&[Local(0), Length]).add(&shift).add(&[Local(1), Length]).add(&shift);
        code.add(&[minus, ReturnValue]).end()
    }

    /// `StringUTF16.getChar(bytes, index)` and `putChar(bytes, index, char)`: two bytes in one access.
    pub(crate) fn one_char(&mut self, method: &str) -> Vec<Ins> {
        let place = [Local(0), Local(1)];
        match method.contains("getChar") {
            true => [&place[..], &[GetElement(Element::Char), ReturnValue]].concat(),
            false => [&place[..], &[Local(2), PutElement(Element::Char), Return]].concat(),
        }
    }
}
