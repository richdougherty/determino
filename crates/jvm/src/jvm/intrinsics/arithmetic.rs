//! Methods of the JDK that only calculate, on numbers in arrays: a processor has no instructions for them, and neither
//! HotSpot nor OpenJ9 has code of its own. By [`Way::Whole`] each is a load of every array, the method's own Java code in one
//! step, and a store of the arrays that it changed.
//!
//! What the Java code does here beside its numbers and these arrays ends that, and so does whatever would throw. The
//! thread runs the method step by step then, as if nothing had been.
//!
//! [`Way::Whole`]: super::Way::Whole

use crate::jvm::arithmetic::{calculate, holds};
use crate::jvm::intrinsics::rows::Row;
use crate::jvm::intrinsics::strings::HERE;
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Kind, Ty};
use Ins::*;

/// Elliptic curves, and large numbers where `BigInteger` has them in arrays.
pub(super) const METHODS: &[&str] = &[
    "java/math/BigInteger.addOne([IIII)I",
    "java/math/BigInteger.destructiveMulAdd([III)V",
    "java/math/BigInteger.primitiveLeftShift([III)V",
    "java/math/BigInteger.primitiveRightShift([III)V",
    "java/math/BigInteger.subN([I[II)I",
    "java/math/MutableBigInteger.divadd([I[II)I",
    "java/math/MutableBigInteger.mulsub([I[IIII)I",
    "sun/security/util/math/intpoly/Curve25519OrderField.mult([J[J[J)V",
    "sun/security/util/math/intpoly/Curve25519OrderField.reduce([J)V",
    "sun/security/util/math/intpoly/Curve25519OrderField.square([J[J)V",
    "sun/security/util/math/intpoly/Curve448OrderField.mult([J[J[J)V",
    "sun/security/util/math/intpoly/Curve448OrderField.reduce([J)V",
    "sun/security/util/math/intpoly/Curve448OrderField.square([J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial.addLimbs([J[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial.conditionalAssign(I[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial.conditionalSwap(I[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial.multByInt([JJ)V",
    "sun/security/util/math/intpoly/IntegerPolynomial1305.mult([J[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial1305.reduce([J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial1305.square([J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial25519.mult([J[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial25519.reduce([J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial25519.square([J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial448.mult([J[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial448.reduce([J)V",
    "sun/security/util/math/intpoly/IntegerPolynomial448.square([J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP256.mult([J[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP256.reduce([J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP256.square([J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP384.mult([J[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP384.reduce([J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP384.square([J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP521.mult([J[J[J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP521.reduce([J)V",
    "sun/security/util/math/intpoly/IntegerPolynomialP521.square([J[J)V",
    "sun/security/util/math/intpoly/P256OrderField.mult([J[J[J)V",
    "sun/security/util/math/intpoly/P256OrderField.reduce([J)V",
    "sun/security/util/math/intpoly/P256OrderField.square([J[J)V",
    "sun/security/util/math/intpoly/P384OrderField.mult([J[J[J)V",
    "sun/security/util/math/intpoly/P384OrderField.reduce([J)V",
    "sun/security/util/math/intpoly/P384OrderField.square([J[J)V",
    "sun/security/util/math/intpoly/P521OrderField.mult([J[J[J)V",
    "sun/security/util/math/intpoly/P521OrderField.reduce([J)V",
    "sun/security/util/math/intpoly/P521OrderField.square([J[J)V",
];

/// So many instructions at the most: the arrays are short.
const MOST: u32 = 1 << 20;

/// An array while a method calculates.
struct Array {
    at: i64,
    each: Element,
    now: Vec<i64>,
    is_changed: bool,
}

/// A method that runs with nothing but its numbers and arrays.
struct Alone<'a> {
    jvm: &'a mut Jvm,
    arrays: Vec<Array>,
    left: u32,
}

impl Alone<'_> {
    fn array(&mut self, at: i64) -> Option<&mut Array> {
        self.arrays.iter_mut().find(|a| a.at == at)
    }

    /// The slots that it returns, or None if it needs something else. `arguments` with the object, a long in two slots.
    fn runs(&mut self, method: u32, mut slots: Vec<i64>) -> Option<Vec<i64>> {
        let m = &self.jvm.methods[method as usize];
        let is_synchronized = m.flags & 0x20 != 0;
        if m.code.is_empty() || is_synchronized {
            return None;
        }
        slots.resize(m.locals.max(m.arguments) as usize, 0);
        let push = |slots: &mut Vec<i64>, wide: bool, v: i64| {
            slots.push(v);
            if wide {
                slots.push(0);
            }
        };
        let mut at = 0;
        loop {
            self.left = self.left.checked_sub(1)?;
            let ins = *self.jvm.methods[method as usize].code.get(at)?;
            at += 1;
            match ins {
                Const(v) => slots.push(v),
                ConstWide(v) => push(&mut slots, true, v),
                Local(i) => slots.push(slots[i as usize]),
                LocalWide(i) => {
                    let v = slots[i as usize];
                    push(&mut slots, true, v);
                }
                SetLocal(i) => slots[i as usize] = slots.pop()?,
                SetLocalWide(i) => {
                    slots.pop()?;
                    slots[i as usize] = slots.pop()?;
                }
                Inc(i, by) => {
                    let i = i as usize;
                    slots[i] = (slots[i] as i32).wrapping_add(by as i32) as i64;
                }
                // One of numbers that throws, or doesn't say the same on each processor.
                Ins::Do(_, Do::Div | Do::Rem) | Ins::Do(Ty::Float | Ty::Double, _) => return None,
                Ins::Do(ty, what) => {
                    let is_shift = matches!(what, Do::Shl | Do::Shr | Do::Ushr);
                    let second = if is_shift { 1 } else { 1 + ty.wide() as usize };
                    let from = slots.len().checked_sub(1 + ty.wide() as usize + second)?;
                    let v = calculate(self.jvm.nans(), ins, &slots[from..]);
                    slots.truncate(from);
                    push(&mut slots, ty.wide(), v);
                }
                Neg(ty @ (Ty::Int | Ty::Long)) => {
                    let from = slots.len().checked_sub(1 + ty.wide() as usize)?;
                    slots[from] = calculate(self.jvm.nans(), ins, &slots[from..]);
                }
                Convert(from @ (Ty::Int | Ty::Long), to @ (Ty::Int | Ty::Long)) => {
                    let first = slots.len().checked_sub(1 + from.wide() as usize)?;
                    let v = calculate(self.jvm.nans(), ins, &slots[first..]);
                    slots.truncate(first);
                    push(&mut slots, to.wide(), v);
                }
                Compare(Ty::Long, _) => {
                    let from = slots.len().checked_sub(4)?;
                    let v = calculate(self.jvm.nans(), ins, &slots[from..]);
                    slots.truncate(from);
                    slots.push(v);
                }
                Narrow(_) => {
                    let v = slots.pop()?;
                    slots.push(calculate(self.jvm.nans(), ins, &[v]));
                }
                Ins::If(c, to) => {
                    if holds(c, slots.pop()?, 0) {
                        at = to as usize;
                    }
                }
                IfTwo(c, to) => {
                    let (b, a) = (slots.pop()?, slots.pop()?);
                    if holds(c, a, b) {
                        at = to as usize;
                    }
                }
                Goto(to) => at = to as usize,
                Pop(n) => slots.truncate(slots.len().checked_sub(n as usize)?),
                Dup(n, under) => {
                    let from = slots.len().checked_sub(n as usize)?;
                    let these = slots[from..].to_vec();
                    let to = from.checked_sub(under as usize)?;
                    slots.splice(to..to, these);
                }
                Length => match self.jvm.object(slots.pop()?).ok()?.kind {
                    Kind::Array(n) => slots.push(n as i64),
                    _ => return None,
                },
                GetElement(e) => {
                    let (i, array) = (slots.pop()?, slots.pop()?);
                    let array = self.array(array).filter(|a| a.each == e)?;
                    let v = *array.now.get(usize::try_from(i).ok()?)?;
                    push(&mut slots, e == Element::Wide, v);
                }
                PutElement(e) => {
                    if e == Element::Wide {
                        slots.pop()?;
                    }
                    let (v, i, array) = (slots.pop()?, slots.pop()?, slots.pop()?);
                    let array = self.array(array).filter(|a| a.each == e)?;
                    *array.now.get_mut(usize::try_from(i).ok()?)? = e.cut(v);
                    array.is_changed = true;
                }
                Call(m) | CallDirect(m) | CallDirectIn(m, _) | CallVirtual(_, m) => {
                    let from = slots.len().checked_sub(self.jvm.methods[m as usize].arguments as usize)?;
                    let given = slots.split_off(from);
                    let m = match ins {
                        CallVirtual(selector, _) if given[0] != 0 => {
                            self.jvm.selected(given[0], selector, m, None, false).ok()?
                        }
                        CallVirtual(..) => return None,
                        CallDirect(_) if given[0] == 0 => return None,
                        CallDirectIn(..) => return None,
                        _ => m,
                    };
                    slots.extend(self.runs(m, given)?);
                }
                Return => return Some(vec![]),
                ReturnValue => return slots.pop().map(|v| vec![v]),
                ReturnWide => {
                    slots.pop()?;
                    return slots.pop().map(|v| vec![v, 0]);
                }
                _ => return None,
            }
        }
    }
}

/// The arguments that are arrays, by their first slot, and all slots; and what the method returns.
fn arguments(method: &str, is_static: bool) -> (Vec<(u16, Element)>, Ins) {
    let (given, back) = method.split_once('(').and_then(|m| m.1.split_once(')')).expect("a method has a descriptor");
    let (mut arrays, mut slot, mut of) = (vec![], !is_static as u16, given.chars());
    while let Some(c) = of.next() {
        if c == '[' {
            arrays.push((slot, Element::of(of.as_str().get(..1).unwrap_or_default())));
            of.next();
        }
        slot += 1 + (c == 'J') as u16;
    }
    let back = match back {
        "V" => Return,
        "J" => ReturnWide,
        _ => ReturnValue,
    };
    (arrays, back)
}

impl Jvm {
    /// Loads the arrays, calculates, and stores what has changed; or gives the call to the Java code.
    pub(crate) fn calculated_alone(&mut self, method: &str, is_static: bool) -> Vec<Ins> {
        let (arrays, back) = arguments(method, is_static);
        let mut code = Code::new(&[]);
        for (i, _) in &arrays {
            code.add(&[Local(*i), Ins::If(If::Eq, label(0))]);
        }
        for (i, e) in &arrays {
            code.add(&[Local(*i), Const(0), Local(*i), Length, Const(0), Ins::Row(Row::Load(*e))]);
        }
        code.add(&[RunsAlone(HERE), Ins::If(If::Eq, label(0))]);
        for (_, e) in arrays.iter().rev() {
            code.add(&[Const(0), Ins::Row(Row::Store(*e))]);
        }
        code.add(&[back]).mark(0).add(&[InJava(HERE)]).end()
    }

    /// The method by its Java code, with the arrays as the rows on top. Leaves what it returns, a row for each array, without
    /// elements if nothing was stored there, and 1; or 0 if it can't be done so.
    pub(crate) fn runs_alone(&mut self, method: u32, base: usize, slots: &mut Slots) {
        let m = &self.methods[method as usize];
        let (count, name) = (m.arguments as usize, m.name.clone());
        let (rows, _) = arguments(&name, m.flags & 0x8 != 0);
        let mut arrays: Vec<Array> = vec![];
        let mut order = vec![];
        for (_, each) in rows.iter().rev() {
            let now = slots.take_row(self, *each).into_iter().map(|v| v as i64).collect();
            slots.leave(1);
            let at = slots.pop().unwrap_or(0);
            order.push((at, *each));
            if arrays.iter().all(|a| a.at != at) {
                arrays.push(Array { at, each: *each, now, is_changed: false });
            }
        }
        let given = slots[base..base + count].to_vec();
        let mut alone = Alone { jvm: self, arrays, left: MOST };
        let back = alone.runs(method, given);
        let mut arrays = alone.arrays;
        slots.end();
        let Some(back) = back else { return slots.push(0) };
        slots.extend(back);
        for (at, each) in order.into_iter().rev() {
            slots.extend([at, 0]);
            // One that is there twice is stored once.
            let array = arrays.iter().position(|a| a.at == at && a.is_changed).map(|i| arrays.swap_remove(i));
            let row: Vec<u64> = array.map_or(vec![], |a| a.now.into_iter().map(|v| v as u64).collect());
            slots.give_row(self, each, &row);
        }
        slots.push(1);
    }
}
