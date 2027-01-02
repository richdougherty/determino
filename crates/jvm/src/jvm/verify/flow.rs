//! Class files of before version 50 don't say what types there are at a place that is jumped to. Here they are found by following
//! the code, until no place gets another type than it had.
//!
//! Simple: of two classes that meet at a place nobody asks what they have in common. Such an object is taken for one of any class. So what
//! is found is whether each instruction has as much on the stack as it takes, and of which kind: numbers, objects, what a `new`
//! has made, and where a subroutine goes back to.

use super::*;
use crate::guest::stop;
use std::collections::BTreeMap;
use std::ops::Bound;

/// More of them nobody writes: each is a place, by the subroutines that it is reached through.
const MOST: usize = 1 << 17;
const TOO_MANY: &str = "so many ways through subroutines";

/// The subroutines that the code is in: where each begins, and where it goes back to.
type Within = Vec<(usize, usize)>;
type Place = (usize, Within);

/// The first method in which something is wrong, and what.
pub(super) fn fault(
    file: &ClassFile,
    above: &dyn Above,
    is_openj9: bool,
    method: usize,
) -> Result<Option<Fault>, Stop> {
    let m = &file.methods[method];
    let Some(code) = &m.code else { return Ok(None) };
    let mut c = Checker::new(file, above, is_openj9);
    (c.method, c.flows) = (method as u16, Some(vec![]));
    match c.follows(m, code) {
        Ok(()) => Ok(None),
        Err(says) if says == TOO_MANY => stop(format!("a method of {} with {TOO_MANY}", file.name)),
        Err(says) if is_openj9 => Ok(Some(c.fault(says))),
        Err(says) => Ok(Some(c.fault(old_words(says)))),
    }
}

/// How HotSpot's older verifier says it.
fn old_words(says: String) -> String {
    let now = match &*says {
        UNDERFLOW => "Unable to pop operand off an empty stack",
        "Operand stack overflow" => "Stack size too large",
        "Constructor must call super() or this() before return" => "Constructor must call super() or this()",
        "Bad return type" | "Method does not expect a return value" | "Method expects a return value" => {
            "Wrong return type in function"
        }
        "Bad type on operand stack in arraylength" => "Expecting to find array on stack",
        "Bad type on operand stack in putfield" => "Expecting to find object/array on stack",
        "Call to wrong <init> method" | "Bad <init> method call" => "Call to wrong initialization method",
        "Bad operand type when invoking <init>" => "Expecting to find uninitialized object on stack",
        _ => return says,
    };
    now.into()
}

/// What a place has that is reached with both.
fn both(a: V, b: V) -> V {
    let is_made = |v| matches!(v, V::Null | V::Ref(_) | V::Any);
    match (a, b) {
        _ if a == b => a,
        (V::Null, v) | (v, V::Null) if is_made(v) => v,
        _ if is_made(a) && is_made(b) => V::Any,
        _ => V::Top,
    }
}

#[derive(Default)]
struct Flow {
    places: BTreeMap<Place, Frame>,
    /// How much is on the stack at a place, however it is reached.
    heights: BTreeMap<usize, usize>,
    changed: BTreeSet<Place>,
}

impl Flow {
    fn reaches(&mut self, mut to: Place, f: &Frame) -> Goes {
        // A jump leaves a subroutine, too: a place that was reached from outside of it isn't in it.
        let known = self.places.range((to.0, vec![])..).map(|(place, _)| place).take_while(|place| place.0 == to.0);
        let is_before = |w: &&Within| w.len() < to.1.len() && to.1.starts_with(w);
        if let Some(n) = known.map(|place| &place.1).find(is_before).map(|w| w.len()) {
            to.1.truncate(n);
        }
        let height = *self.heights.entry(to.0).or_insert(f.stack.len());
        if f.stack.len() != height {
            return wrong(format!("Inconsistent stack height {} != {height}", f.stack.len()));
        }
        let Some(there) = self.places.get_mut(&to) else {
            self.places.insert(to.clone(), f.clone());
            self.changed.insert(to);
            return if self.places.len() > MOST { wrong(TOO_MANY) } else { Ok(()) };
        };
        let pairs = |a: &[V], b: &[V]| a.iter().zip(b).map(|(a, b)| both(*a, *b)).collect::<Vec<_>>();
        let (locals, stack) = (pairs(&there.locals, &f.locals), pairs(&there.stack, &f.stack));
        if stack.iter().zip(&there.stack).any(|(now, was)| *now == V::Top && *was != V::Top) {
            return wrong("Mismatched stack types");
        }
        // The last ones that are of no use count as never set.
        let count = there.count.min(f.count);
        let count = locals[..count.min(locals.len())].iter().rposition(|v| *v != V::Top).map_or(0, |last| last + 1);
        let now = Frame { locals, count, stack, unmade: there.unmade || f.unmade, unset: vec![] };
        if now != *there {
            *there = now;
            self.changed.insert(to);
        }
        Ok(())
    }
}

impl Checker<'_> {
    fn follows(&mut self, m: &Member, code: &Code) -> Goes {
        self.stack = code.stack as usize;
        let mut flow = Flow::default();
        let first = Frame { unset: vec![], ..self.first(m, code)? };
        flow.reaches((0, vec![]), &first)?;
        // It goes over the code from its begin to its end, and again.
        let mut last = None;
        loop {
            let after = last.take().map_or(Bound::Unbounded, Bound::Excluded);
            let Some(place) = flow.changed.range((after.clone(), Bound::Unbounded)).next().cloned() else {
                match after {
                    Bound::Unbounded => return Ok(()),
                    _ => continue,
                }
            };
            flow.changed.remove(&place);
            self.follows_one(&mut flow, m, code, &place)?;
            last = Some(place);
        }
    }

    fn follows_one(&mut self, flow: &mut Flow, m: &Member, code: &Code, place: &Place) -> Goes {
        let (b, (at, within)) = (&code.bytes, place);
        let at = *at;
        self.at = at as u32;
        let before = flow.places[place].clone();
        let mut f = before.clone();
        let (op, i) = match b[at] {
            0xc4 => (b[at + 1], two(b, at + 2) as usize),
            op => (op, b.get(at + 1).map_or(0, |i| *i as usize)),
        };
        let next = at + length(b, at).expect("its form is right");
        let goes_to: Vec<Place> = match op {
            0xa8 | 0xc9 => {
                let by = match op {
                    0xa8 => two(b, at + 1) as i16 as i64,
                    _ => i32::from_be_bytes(b[at + 1..at + 5].try_into().expect("four")) as i64,
                };
                let to = (at as i64 + by) as usize;
                if within.iter().any(|w| w.0 == to) {
                    return wrong("Recursive call to jsr entry");
                }
                self.push(&mut f, V::Back(next as u32))?;
                vec![(to, [&within[..], &[(to, next)]].concat())]
            }
            0xa9 => {
                let Some(V::Back(to)) = f.locals.get(i) else {
                    return wrong(format!("Register {i} contains wrong type"));
                };
                let Some(k) = within.iter().position(|w| w.1 == *to as usize) else {
                    return wrong("Illegal return from subroutine");
                };
                vec![(*to as usize, within[..k].to_vec())]
            }
            // A subroutine keeps where it goes back to.
            0x3a | 0x4b..=0x4e if matches!(f.stack.last(), Some(V::Back(_))) => {
                let back = f.stack.pop().expect("looked at");
                self.set(&mut f, if op == 0x3a { i } else { op as usize - 0x4b }, back)?;
                vec![(next, within.clone())]
            }
            _ => {
                if self.is_openj9 && f.stack.len() < takes_at_once(op) {
                    return wrong(UNDERFLOW);
                }
                let (goes_on, _) = self.does(&mut f, m, code, op, i, at)?;
                let jumps = self.flows.replace(vec![]).unwrap_or_default();
                let all = goes_on.then_some(next).into_iter().chain(jumps);
                all.map(|to| (to, within.clone())).collect()
            }
        };
        // Whoever catches what it throws gets the locals of before it. With HotSpot's verifier also those of after it if it
        // is a call of a constructor, and with OpenJ9's always.
        let states = if self.is_openj9 || op == 0xb7 { vec![&before, &f] } else { vec![&before] };
        for &[from, to, handler, class] in &code.handlers {
            if (from as usize..to as usize).contains(&at) {
                let caught = if class == 0 { self.class(THROWABLE) } else { self.class_at(class)? };
                for f in &states {
                    let mut f = Frame { stack: vec![], ..(*f).clone() };
                    self.push(&mut f, caught)?;
                    let found = flow.reaches((handler as usize, within.clone()), &f);
                    if found.is_err() && self.is_openj9 {
                        self.at = handler as u32;
                    }
                    found?;
                }
            }
        }
        for to in goes_to {
            if to.0 >= b.len() {
                return wrong("Falling off the end of the code");
            }
            flow.reaches(to, &f)?;
        }
        Ok(())
    }
}
