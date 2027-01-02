//! C1, the quick compiler, as far as others can see what it does. It keeps a method's loads and stores in their order. But
//! as long as it goes straight on, it remembers what the method has stored in fields, and a load of such a field takes
//! that. Only a call or a monitor makes it forget. A volatile access doesn't (JDK-8391181), so a thread can find its own
//! old value though it has seen that another thread wrote a newer one.
//!
//! Of an object that the method has made itself it knows more: that its fields hold zeros. So it leaves out the first
//! store of a zero to one of them. It stops to think so when the object is stored in a field or an array, but not when that
//! is a static field. Then others can have written to it by the time of that store.
//!
//! Small methods are taken in, constructors most of all, and are no calls then. Simple: only those that go straight on
//! and can throw nothing. It also makes one of two equal loads: see `joins`.

use crate::compiler::graph::{gives, only_one};
use crate::compiler::handles::ahead;
use crate::compiler::joins::{self, joins, Line, Settled};
use crate::compiler::Compiled;
use crate::guest::{stop, Stop};
use crate::jvm::compiled::{live, next, From, Ready, ReadyFrame, Uncompiled, WhyNot};
use crate::jvm::link::{ABSTRACT, IS_INTERFACE, NATIVE, STATIC, SYNCHRONIZED};
use crate::jvm::{Check, Do, Element, Handler, Ins, Jvm, Method, Narrow, Thread, Ty};
use crate::memory::Order;
use crate::quirks::Quirk;
use std::collections::{BTreeMap, BTreeSet};
use std::rc::Rc;

/// HotSpot's `C1MaxInlineSize` in bytes, and `C1MaxInlineLevel`.
const LARGEST: usize = 35;
const DEEPEST: usize = 9;
/// `MaxForceInlineLevel`, of the JDK's methods with `@ForceInline`.
const DEEPEST_FORCED: usize = 100;
/// So small a method is never too large.
const TRIVIAL: usize = 6;

/// Something that was calculated, by a number that nothing else has.
type Value = u32;

/// An instruction's place in [`Taken::all`].
type At = usize;

/// What becomes of a load or a store.
enum Turns {
    Stays,
    /// The load takes what this store put there.
    Takes(At),
    /// The store is left out.
    Goes,
}

/// What is known where the code goes straight on.
#[derive(Clone, Default)]
struct Known {
    /// The top slots. What is below them isn't known.
    slots: Vec<Value>,
    locals: BTreeMap<u32, Value>,
    /// By offset: the object that a field there was last stored in, and the store.
    stored: BTreeMap<u32, (Value, At)>,
    /// Objects made here, and the stores to their fields.
    made: BTreeMap<Value, BTreeMap<u32, At>>,
    zeros: BTreeSet<Value>,
    /// They aren't null.
    objects: BTreeSet<Value>,
    /// Those whose class is known.
    classes: BTreeMap<Value, u32>,
    /// Whether it goes on knowing that after a volatile load, too: [`Quirk::C1KeepsOwnStores`].
    keeps: bool,
    /// The method's own object is in the first local all the time.
    has_this: bool,
    last: Value,
}

impl Known {
    fn another(&mut self) -> Value {
        self.last += 1;
        self.last
    }

    fn push(&mut self, slots: usize) {
        for _ in 0..slots {
            let v = self.another();
            self.slots.push(v);
        }
    }

    fn pop(&mut self) -> Value {
        self.slots.pop().unwrap_or_else(|| self.another())
    }

    fn drop(&mut self, slots: usize) {
        self.slots.truncate(self.slots.len().saturating_sub(slots));
    }

    fn local(&mut self, l: u32) -> Value {
        let new = self.another();
        if l == 0 && self.has_this && !self.locals.contains_key(&0) {
            self.objects.insert(new);
        }
        *self.locals.entry(l).or_insert(new)
    }

    fn forget(&mut self) {
        *self = Known { last: self.last, has_this: self.has_this, keeps: self.keeps, ..Known::default() };
    }

    fn loads(&mut self, order: Order) {
        if order == Order::Volatile && !self.keeps {
            self.stored.clear();
            self.made.clear();
        }
    }

    /// The instruction is done, whose place is this.
    fn after(&mut self, at: At, ins: Ins) -> Turns {
        match ins {
            Ins::Const(v) | Ins::ConstWide(v) => {
                self.push(1 + matches!(ins, Ins::ConstWide(_)) as usize);
                if v == 0 {
                    self.zeros.insert(self.last);
                }
            }
            Ins::Local(l) => {
                let v = self.local(l as u32);
                self.slots.push(v);
            }
            Ins::LocalWide(l) => {
                for l in [l as u32, l as u32 + 1] {
                    let v = self.local(l);
                    self.slots.push(v);
                }
            }
            Ins::SetLocal(l) => {
                let v = self.pop();
                self.locals.insert(l as u32, v);
            }
            Ins::SetLocalWide(l) => {
                let (second, first) = (self.pop(), self.pop());
                self.locals.extend([(l as u32, first), (l as u32 + 1, second)]);
            }
            Ins::Inc(l, _) => _ = self.locals.remove(&(l as u32)),
            Ins::Pop(n) => self.drop(n as usize),
            Ins::Dup(n, under) => {
                let mut all: Vec<_> = (0..n + under).map(|_| self.pop()).collect();
                all.reverse();
                let (below, top) = all.split_at(under as usize);
                self.slots.extend(top.iter().chain(below).chain(top));
            }
            Ins::Swap => {
                let (top, below) = (self.pop(), self.pop());
                self.slots.extend([top, below]);
            }
            Ins::New(c) => {
                self.push(1);
                self.objects.insert(self.last);
                self.classes.insert(self.last, c);
                self.made.insert(self.last, BTreeMap::new());
            }
            Ins::GetStatic(_, order, e) => {
                self.loads(order);
                self.push(1 + e.wide());
            }
            // An object that was made here is thought to be nobody else's still.
            Ins::PutStatic(.., e) => self.drop(1 + e.wide()),
            Ins::GetField(field, order, e) => {
                let object = self.pop();
                self.objects.insert(object);
                self.push(1 + e.wide());
                let store = match self.made.get(&object) {
                    Some(fields) => fields.get(&field).copied(),
                    None => self.stored.get(&field).filter(|s| s.0 == object).map(|s| s.1),
                };
                if let Some(store) = store.filter(|_| order == Order::Plain) {
                    return Turns::Takes(store);
                }
                self.loads(order);
            }
            Ins::PutField(field, _, e) => {
                let (value, _) = (self.pop(), self.drop(e.wide()));
                let object = self.pop();
                self.objects.insert(object);
                match self.made.get_mut(&object) {
                    Some(fields) if !fields.contains_key(&field) && self.zeros.contains(&value) => return Turns::Goes,
                    Some(fields) => _ = fields.insert(field, at),
                    None => _ = self.stored.insert(field, (object, at)),
                }
                self.made.remove(&value);
            }
            Ins::GetElement(e) => {
                self.drop(2);
                self.push(1 + e.wide());
            }
            Ins::PutElement(e) => {
                let value = self.pop();
                self.made.remove(&value);
                self.drop(2 + e.wide());
            }
            Ins::Length | Ins::Cast(_) | Ins::InstanceOf(_) => {
                self.drop(1);
                self.push(1);
            }
            // Of a method that was taken in: a constructor's.
            Ins::StoreFence(_) => {}
            Ins::Unless(check, _) => self.drop(check.takes()),
            ins => match Thread::calculates(ins) {
                Some((takes, wide)) => {
                    self.drop(takes);
                    self.push(1 + wide as usize);
                }
                // A call, a monitor, or something that isn't known here.
                None => self.forget(),
            },
        }
        Turns::Stays
    }
}

fn is_wide(ins: Ins) -> bool {
    match ins {
        Ins::GetField(.., e) | Ins::PutField(.., e) | Ins::GetStatic(.., e) | Ins::GetElement(e) => e.wide() > 0,
        _ => false,
    }
}

/// Makes of the int that was stored what a load of the field gives.
fn cut(e: Element) -> &'static [Ins] {
    match e {
        Element::Truth => &[Ins::Const(1), Ins::Do(Ty::Int, Do::And)],
        Element::Byte => &[Ins::Narrow(Narrow::Byte)],
        Element::Char => &[Ins::Narrow(Narrow::Char)],
        Element::Short => &[Ins::Narrow(Narrow::Short)],
        _ => &[],
    }
}

/// By what a jump's numbers are.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum To {
    /// Instructions of the method itself.
    Own,
    /// To where a call is made after all: see [`Taken::calls`].
    Call,
    /// Instructions of a method that was taken in with its branches: see [`Taken::others`].
    Other(usize),
    /// One of [`Taken::exits`].
    Exit,
}

#[derive(Clone, Copy, Debug)]
struct Entry {
    ins: Ins,
    /// The instruction of the method that it is for.
    own: u32,
    /// The one that it is, in the method that was taken in.
    of: (u32, u32),
    to: To,
}

/// The method's instructions with those of others taken in.
struct Taken {
    all: Vec<Entry>,
    /// Of each method that was taken in with its branches, where its instructions are, and what comes after it.
    others: Vec<Vec<At>>,
    /// Their handlers, and whose they are. The interpreter goes on where something is thrown, so nobody comes to them.
    handlers: Vec<(usize, Handler)>,
    /// Ways out of those methods, where they would throw: what is on the stack goes to these locals, and then the
    /// interpreter goes on with this.
    exits: Vec<(std::ops::Range<u32>, Ready, u32)>,
    /// Those that are for what hasn't been found yet, and where in the method that was taken in C1's own code goes on
    /// behind that: to an instruction, or its end.
    unfound: Vec<(At, usize, Vec<u32>)>,
    /// What the interpreter goes on with if a new object there finds no room.
    thrown: Vec<(At, Ready)>,
    turns: BTreeMap<At, Turns>,
    known: Known,
    /// So many are used.
    locals: u32,
    /// Checks that the method that was taken in is the one that is meant. If not, the call is made: the check's place, the
    /// call, and the locals that its arguments are in.
    calls: Vec<(At, u32, std::ops::Range<u32>)>,
}

impl Taken {
    fn add(&mut self, ins: Ins, own: u32) {
        self.add_of(ins, own, (0, 0));
    }

    fn add_of(&mut self, ins: Ins, own: u32, of: (u32, u32)) {
        let at = self.all.len();
        self.all.push(Entry { ins, own, of, to: if let Ins::Unless(..) = ins { To::Call } else { To::Own } });
        match self.known.after(at, ins) {
            Turns::Stays => {}
            t => _ = self.turns.insert(at, t),
        }
    }

    /// The method that is called is taken in, if it can be. If not, there can be something of it left to throw away.
    fn takes_in(&mut self, jvm: &mut Jvm, ins: Ins, own: u32, callers: &mut Vec<u32>) -> Result<bool, Stop> {
        let (m, selector) = match ins {
            Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) => (m, None),
            Ins::CallVirtual(s, m) | Ins::CallInterface(s, m, _) if callers.len() == 1 => {
                match only_one_of(jvm, ins, s, m) {
                    Some(m) => (m, Some(s)),
                    None => return Ok(false),
                }
            }
            _ => return Ok(false),
        };
        let of = &jvm.methods[m as usize];
        let name = of.name.clone();
        let never = of.member.is_none() || of.flags & (NATIVE | ABSTRACT | SYNCHRONIZED) != 0;
        // That one is ours, since it looks for a finalizer.
        let is_first = &*name == "java/lang/Object.<init>()V";
        let is_native = !is_first && jvm.native(&name).is_some();
        if never || callers.contains(&m) || callers.len() > DEEPEST || is_native {
            return Ok(false);
        }
        if jvm.methods[m as usize].code.is_empty() {
            jvm.translate(m)?;
        }
        let of = Method { code: ahead(jvm, m), ..jvm.methods[m as usize].clone() };
        if jvm.call_stays(m) {
            return Ok(false);
        }
        let base = self.locals;
        self.locals += of.locals;
        let is_large = is_large(jvm, &of, callers.len()) || self.locals > u16::MAX as u32;
        if is_large || !of.handlers.is_empty() {
            return Ok(false);
        }
        let arguments = base..base + of.arguments;
        for l in arguments.clone().rev() {
            self.add(Ins::SetLocal(l as u16), own);
        }
        if of.flags & STATIC == 0 {
            let object = self.known.local(base);
            let isnt_null = (!self.known.objects.contains(&object)).then_some(Check::NotNull);
            for check in isnt_null.into_iter().chain(selector.map(|s| Check::Has(s, m))) {
                if callers.len() > 1 {
                    return Ok(false);
                }
                self.add(Ins::Local(base as u16), own);
                self.calls.push((self.all.len(), own, arguments.clone()));
                self.add(Ins::Unless(check, 0), own);
            }
            self.known.objects.insert(object);
        }
        let deep = self.known.slots.len();
        callers.push(m);
        for (at, ins) in (0..).zip(of.code.clone()) {
            let l = |l: u16| (base + l as u32) as u16;
            let is_object = |k: &Known, under: usize| {
                k.slots.len().checked_sub(under + 1).is_some_and(|i| k.objects.contains(&k.slots[i]))
            };
            let ins = match ins {
                Ins::Const(_) | Ins::ConstWide(_) | Ins::Pop(_) | Ins::Dup(..) | Ins::Swap => ins,
                Ins::Local(i) => Ins::Local(l(i)),
                Ins::LocalWide(i) => Ins::LocalWide(l(i)),
                Ins::SetLocal(i) => Ins::SetLocal(l(i)),
                Ins::SetLocalWide(i) => Ins::SetLocalWide(l(i)),
                Ins::Inc(i, by) => Ins::Inc(l(i), by),
                Ins::GetStatic(..) | Ins::PutStatic(..) | Ins::InstanceOf(_) | Ins::StoreFence(_) => ins,
                Ins::GetField(..) if is_object(&self.known, 0) => ins,
                Ins::PutField(.., e) if is_object(&self.known, 1 + e.wide()) => ins,
                Ins::Do(Ty::Int | Ty::Long, Do::Div | Do::Rem) => return Ok(false),
                Ins::Call(_) | Ins::CallDirect(_) | Ins::CallDirectIn(..) => {
                    if !self.takes_in(jvm, ins, own, callers)? {
                        return Ok(false);
                    }
                    continue;
                }
                Ins::UnlessFinalized => {
                    let object = self.known.local(base);
                    let class = self.known.classes.get(&object);
                    if class.is_none_or(|c| jvm.classes[*c as usize].finalizes) {
                        return Ok(false);
                    }
                    Ins::Return
                }
                Ins::Return | Ins::ReturnValue | Ins::ReturnWide | Ins::ReturnCut(_) => ins,
                _ if Thread::calculates(ins).is_some() => ins,
                _ => return Ok(false),
            };
            let gives = match ins {
                Ins::Return => 0,
                Ins::ReturnValue => 1,
                Ins::ReturnWide => 2,
                Ins::ReturnCut(e) => {
                    cut(e).iter().for_each(|i| self.add(*i, own));
                    1
                }
                ins => {
                    self.add_of(ins, own, (m, at));
                    continue;
                }
            };
            callers.pop();
            return Ok(self.known.slots.len() == deep + gives);
        }
        callers.pop();
        Ok(false)
    }
}

/// So many operands, and what must be so of which of them.
type Needs = (usize, Vec<(Check, Vec<u32>)>);

/// A method that calls one that is taken in.
#[derive(Clone)]
struct Caller {
    method: u32,
    /// The instruction after the call.
    next: u32,
    locals: std::ops::Range<u32>,
    /// So many slots are on its stack below the arguments.
    rest: usize,
    /// Of a constructor, the class of the new object, if that is known.
    makes: Option<u32>,
    /// Which of the locals may still be read before each instruction.
    live: Rc<Vec<Vec<bool>>>,
}

impl Caller {
    /// The class of the object that is in this slot of the stack before the instruction, if it was made for it.
    fn made(&self, code: &[Ins], depths: &[Option<usize>], at: u32, slot: usize) -> Option<u32> {
        let mut slot = slot;
        for i in (0..at as usize).rev() {
            match code[i] {
                Ins::Dup(1, 0) if depths[i] == Some(slot) => slot = slot.checked_sub(1)?,
                Ins::New(c) if depths[i] == Some(slot) => return Some(c),
                Ins::Local(0) if depths[i] == Some(slot) => return self.makes,
                _ if depths[i] == Some(slot) => return None,
                _ => {}
            }
        }
        None
    }
}

impl Taken {
    /// Where each of the method's own instructions begins, and where all ends.
    fn place(&self, instructions: usize) -> Vec<u32> {
        let mut place = vec![];
        for (at, e) in (0..).zip(&self.all) {
            place.resize((e.own as usize + 1).max(place.len()), at);
        }
        place.resize(instructions + 1, self.all.len() as u32);
        place
    }

    /// The same for a method that has branches, or could throw. Where it would throw, the interpreter goes on, with a frame
    /// for each method. What is known of the method's own stores ends here, as at a call.
    fn takes_in_with_branches(
        &mut self,
        jvm: &mut Jvm,
        ins: Ins,
        own: u32,
        depth: usize,
        callers: &mut Vec<Caller>,
    ) -> Result<bool, Stop> {
        let (all, others, handlers) = (self.all.len(), self.others.len(), self.handlers.len());
        let (exits, thrown, locals) = (self.exits.len(), self.thrown.len(), self.locals);
        let has_it = self.takes_in_whole(jvm, ins, own, depth, callers)?;
        if !has_it {
            self.all.truncate(all);
            self.others.truncate(others);
            self.handlers.truncate(handlers);
            self.unfound.retain(|u| u.0 < all);
            self.exits.truncate(exits);
            self.thrown.truncate(thrown);
            self.locals = locals;
        }
        Ok(has_it)
    }

    fn takes_in_whole(
        &mut self,
        jvm: &mut Jvm,
        ins: Ins,
        own: u32,
        depth: usize,
        callers: &mut Vec<Caller>,
    ) -> Result<bool, Stop> {
        let m = match ins {
            Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) => m,
            Ins::CallVirtual(s, m) | Ins::CallInterface(s, m, _) => match only_one_of(jvm, ins, s, m) {
                Some(m) => m,
                None => return Ok(false),
            },
            _ => return Ok(false),
        };
        let of = &jvm.methods[m as usize];
        let name = of.name.clone();
        let makes = callers.last_mut().expect("somebody calls").makes.take();
        if &*name == "java/lang/Object.<init>()V" && makes.is_some_and(|c| !jvm.classes[c as usize].finalizes) {
            self.raw(Ins::Pop(1), own, (0, 0));
            return Ok(true);
        }
        let throwable = jvm.class_names.get("java/lang/Throwable");
        let throws = |m: &Method| throwable.is_some_and(|t| jvm.is_a(m.class, *t));
        let never = of.member.is_none() || jvm.member_of(of).is_some_and(|m| m.reserved);
        let never =
            never || name.contains(".<init>(") && throws(of) && !throws(&jvm.methods[callers[0].method as usize]);
        let never = never || of.flags & (NATIVE | ABSTRACT | SYNCHRONIZED) != 0 || of.arguments as usize > depth;
        let deepest = if jvm.member_of(of).is_some_and(|m| m.forced) { DEEPEST_FORCED } else { DEEPEST };
        // Once within itself.
        let is_deep = callers.len() > deepest || callers.iter().filter(|c| c.method == m).count() > 1;
        if never || is_deep || jvm.native(&name).is_some() || jvm.call_stays(m) || jvm.is_scoped(m) {
            return Ok(false);
        }
        if jvm.methods[m as usize].code.is_empty() {
            jvm.translate(m)?;
        }
        let of = Method { code: ahead(jvm, m), ..jvm.methods[m as usize].clone() };
        let base = self.locals;
        self.locals += of.locals;
        // With room for what its ways out put away.
        if is_large(jvm, &of, callers.len()) || self.locals > 1 << 14 {
            return Ok(false);
        }
        let rest = depth - of.arguments as usize;
        let caller = callers.last_mut().expect("somebody calls");
        caller.rest = rest;
        let call = (caller.method, caller.next - 1);
        if of.flags & STATIC == 0 {
            // As the call itself does it, on what is below the other arguments.
            let arguments = self.puts_away(of.arguments as usize, own);
            let has = match ins {
                Ins::CallVirtual(s, _) | Ins::CallInterface(s, ..) => Some(Check::Has(s, m)),
                _ => None,
            };
            let mut before = callers.clone();
            let caller = before.pop().expect("somebody calls");
            for check in [Some(Check::NotNull), has].into_iter().flatten() {
                self.raw(Ins::Local(arguments.start as u16), own, call);
                self.leaves_unless(check, own, call, &before, &caller, rest, arguments.clone());
            }
            for l in arguments {
                self.raw(Ins::Local(l as u16), own, call);
            }
        }
        for l in (base..base + of.arguments).rev() {
            self.raw(Ins::SetLocal(l as u16), own, call);
        }
        let depths = jvm.depths(&of);
        let this = of.flags & STATIC == 0 && !of.code.contains(&Ins::SetLocal(0));
        let other = self.others.len();
        self.others.push(vec![]);
        self.handlers.extend(of.handlers.iter().map(|h| (other, h.clone())));
        let mut places = vec![];
        let come_to: BTreeSet<u32> = (0..)
            .zip(&of.code)
            .flat_map(|(at, i)| next(jvm, *i, at).into_iter().filter(move |to| *to != at + 1))
            .chain(of.handlers.iter().map(|h| h.at))
            .collect();
        let live = Rc::new(live(jvm, m));
        let own_frame = |at: u32| {
            let locals = base..base + of.locals;
            Caller { method: m, next: at + 1, locals, rest: 0, makes: None, live: live.clone() }
        };
        let by = Caller { makes, ..own_frame(0) };
        for (at, ins) in (0..).zip(of.code.clone()) {
            places.push(self.all.len());
            // Nobody comes there.
            let Some(depth) = depths[at as usize] else { continue };
            let is_this = |s: &Self| {
                this && s.all.last().is_some_and(|e| e.of == (m, at - 1) && e.ins == Ins::Local(base as u16))
            };
            let l = |l: u16| (base + l as u32) as u16;
            let ins = match ins {
                Ins::Local(i) => Ins::Local(l(i)),
                Ins::LocalWide(i) => Ins::LocalWide(l(i)),
                Ins::SetLocal(i) => Ins::SetLocal(l(i)),
                Ins::SetLocalWide(i) => Ins::SetLocalWide(l(i)),
                Ins::Inc(i, by) => Ins::Inc(l(i), by),
                ins => ins,
            };
            let gives = match ins {
                Ins::Return => 0,
                Ins::ReturnValue | Ins::ReturnCut(_) => 1,
                Ins::ReturnWide => 2,
                _ => usize::MAX,
            };
            if gives < usize::MAX {
                if depth != gives {
                    return Ok(false);
                }
                if let Ins::ReturnCut(e) = ins {
                    cut(e).iter().for_each(|i| self.raw(*i, own, (m, at)));
                }
                if at as usize + 1 < of.code.len() {
                    self.raw(Ins::Goto(of.code.len() as u32), own, (m, at));
                    self.all.last_mut().expect("it was put there").to = To::Other(other);
                }
                continue;
            }
            match ins {
                // They are there once somebody has been there.
                Ins::Find(_) | Ins::Throw => {
                    if ins != Ins::Throw {
                        self.unfound.push((self.all.len(), other, behind(jvm, &of.code, &depths, at)));
                    }
                    self.leaves_from(own, (m, at), callers, &own_frame(at), depth);
                    continue;
                }
                Ins::Call(_) if joins::changes_nothing(jvm, ins) => {}
                Ins::New(_)
                | Ins::NewArray(_)
                | Ins::Lambda(..)
                | Ins::Call(_)
                | Ins::CallDirect(_)
                | Ins::CallDirectIn(..)
                | Ins::CallVirtual(..)
                | Ins::CallInterface(..) => {
                    let makes = jvm.is_made(&by, &of.code, &depths, at);
                    callers.push(Caller { makes, ..own_frame(at) });
                    let has_it = self.takes_in_with_branches(jvm, ins, own, depth, callers)?;
                    callers.pop();
                    if !has_it {
                        // Whoever looks for frames, or unwinds them, finds those of all these methods there.
                        let below = callers.iter().map(|c| c.rest).sum::<usize>();
                        let slots = self.puts_away(below + depth, own);
                        slots_back(self, slots.clone(), own, (m, at));
                        self.raw(ins, own, (m, at));
                        let mut frames = callers.clone();
                        frames.push(own_frame(at));
                        self.thrown.push((self.all.len() - 1, ready(&frames, slots, None)));
                    }
                    continue;
                }
                ins if !is_simple(ins) => return Ok(false),
                _ => {}
            }
            let knows_it = matches!(ins, Ins::GetField(..)) && at > 0 && !come_to.contains(&at) && is_this(self);
            let checks = if knows_it { None } else { needs(ins) };
            if let Some((takes, checks)) = checks {
                let slots = self.puts_away(takes, own);
                for (check, of) in checks {
                    of.iter().for_each(|i| self.raw(Ins::Local((slots.start + i) as u16), own, (m, at)));
                    self.leaves_unless(check, own, (m, at), callers, &own_frame(at), depth - takes, slots.clone());
                }
                slots_back(self, slots, own, (m, at));
            }
            self.raw(ins, own, (m, at));
            if let Ins::If(..) | Ins::IfTwo(..) | Ins::Goto(_) | Ins::Switch(_) = ins {
                self.all.last_mut().expect("it was put there").to = To::Other(other);
            }
        }
        places.push(self.all.len());
        self.others[other] = places;
        Ok(true)
    }

    fn raw(&mut self, ins: Ins, own: u32, of: (u32, u32)) {
        self.all.push(Entry { ins, own, of, to: To::Own });
    }

    /// So many slots from the top go to locals that nothing else has.
    fn puts_away(&mut self, slots: usize, own: u32) -> std::ops::Range<u32> {
        let to = self.locals..self.locals + slots as u32;
        self.locals = to.end;
        to.clone().rev().for_each(|l| self.raw(Ins::SetLocal(l as u16), own, (0, 0)));
        to
    }

    /// If what the check asks for isn't so, the interpreter goes on with this instruction, and will throw. On its stack
    /// it has so many slots, and then what is in these locals.
    #[allow(clippy::too_many_arguments)]
    fn leaves_unless(
        &mut self,
        check: Check,
        own: u32,
        of: (u32, u32),
        callers: &[Caller],
        last: &Caller,
        rest: usize,
        then: std::ops::Range<u32>,
    ) {
        let exit = self.exits.len() as u32;
        self.all.push(Entry { ins: Ins::Unless(check, exit), own, of, to: To::Exit });
        self.way_out(own, of, callers, last, rest, then);
    }

    fn leaves_from(&mut self, own: u32, of: (u32, u32), callers: &[Caller], last: &Caller, depth: usize) {
        let exit = self.exits.len() as u32;
        self.all.push(Entry { ins: Ins::Goto(exit), own, of, to: To::Exit });
        self.way_out(own, of, callers, last, depth, 0..0);
    }

    fn way_out(
        &mut self,
        own: u32,
        of: (u32, u32),
        callers: &[Caller],
        last: &Caller,
        rest: usize,
        then: std::ops::Range<u32>,
    ) {
        let mut frames = callers.to_vec();
        frames.push(Caller { next: of.1, rest, ..last.clone() });
        let all: usize = frames.iter().map(|f| f.rest).sum();
        let slots = self.locals..self.locals + all as u32;
        self.locals = slots.end;
        self.exits.push((slots.clone(), ready(&frames, slots, Some(then)), own));
    }
}

/// The interpreter's frames, whose operands are in these locals, one after the other, and on top of the last one's these.
fn ready(frames: &[Caller], slots: std::ops::Range<u32>, then: Option<std::ops::Range<u32>>) -> Ready {
    let mut slots = slots;
    let mut of = |c: &Caller| {
        let rest = slots.by_ref().take(c.rest).collect::<Vec<_>>();
        // Before the call, too: a handler there can read them.
        let is_live = |l: &u32| {
            let l = (l - c.locals.start) as usize;
            [c.next, c.next.saturating_sub(1)].iter().any(|at| c.live.get(*at as usize).is_some_and(|live| live[l]))
        };
        let locals = c.locals.clone().map(|l| if is_live(&l) { From::Local(l) } else { From::Const(0) });
        let values = locals.chain(rest.into_iter().map(From::Local)).collect();
        ReadyFrame { method: c.method, at: c.next, values, monitor: None }
    };
    let mut all: Vec<_> = frames.iter().map(&mut of).collect();
    all.last_mut().expect("one leaves").values.extend(then.into_iter().flatten().map(From::Local));
    Ready(all)
}

/// What must be so for the instruction not to throw, of so many operands, by their numbers.
fn needs(ins: Ins) -> Option<Needs> {
    let not_null = (Check::NotNull, vec![0]);
    let in_array = [not_null.clone(), (Check::Index, vec![0, 1])];
    Some(match ins {
        Ins::GetField(..) | Ins::Length => (1, vec![not_null]),
        Ins::PutField(.., e) => (2 + e.wide(), vec![not_null]),
        Ins::GetElement(_) => (2, in_array.into()),
        Ins::PutElement(e) => {
            let is_reference = matches!(e, Element::Reference | Element::Any);
            let takes = is_reference.then(|| (Check::Takes, vec![0, 2]));
            (3 + e.wide(), in_array.into_iter().chain(takes).collect())
        }
        Ins::Cast(k) => (1, vec![(Check::Is(k), vec![0])]),
        Ins::Do(Ty::Int, Do::Div | Do::Rem) => (2, vec![(Check::NotZero(false), vec![1])]),
        Ins::Do(Ty::Long, Do::Div | Do::Rem) => (4, vec![(Check::NotZero(true), vec![2, 3])]),
        _ => return None,
    })
}

/// Where one comes to behind this instruction, of those places that are known: see [`Jvm::depths`]. Or to the end.
fn behind(jvm: &Jvm, code: &[Ins], depths: &[Option<usize>], at: u32) -> Vec<u32> {
    let (mut seen, mut left, mut to) = (BTreeSet::new(), vec![at + 1], vec![]);
    while let Some(at) = left.pop().filter(|at| (*at as usize) < code.len()) {
        match code[at as usize] {
            _ if !seen.insert(at) => {}
            _ if depths[at as usize].is_some() => to.push(at),
            Ins::Return | Ins::ReturnValue | Ins::ReturnCut(_) | Ins::ReturnWide => to.push(code.len() as u32),
            ins => left.extend(next(jvm, ins, at)),
        }
    }
    to
}

pub(super) fn can_throw(ins: Ins) -> bool {
    needs(ins).is_some() || !is_simple(ins)
}

/// The one method that a call comes to. By an interface C1 only looks for it if one class implements that, counting those
/// that are abstract or only loaded, and not what is below one of them.
fn only_one_of(jvm: &Jvm, ins: Ins, selector: u32, m: u32) -> Option<u32> {
    if let Ins::CallInterface(.., of) = ins {
        let implements = |c: &u32| {
            let class = &jvm.classes[*c as usize];
            class.flags & IS_INTERFACE == 0 && jvm.is_a(*c, of) && !class.above.is_some_and(|above| jvm.is_a(above, of))
        };
        if (0..jvm.classes.len() as u32).filter(implements).count() != 1 {
            return None;
        }
    }
    only_one(jvm, selector, m)
}

/// Whether all that the instruction can do besides its work is to throw what [`needs`] knows of.
fn is_simple(ins: Ins) -> bool {
    needs(ins).is_some()
        || Thread::calculates(ins).is_some()
        || matches!(
            ins,
            Ins::Const(_)
                | Ins::ConstWide(_)
                | Ins::Pop(_)
                | Ins::Dup(..)
                | Ins::Swap
                | Ins::Local(_)
                | Ins::LocalWide(_)
                | Ins::SetLocal(_)
                | Ins::SetLocalWide(_)
                | Ins::Inc(..)
                | Ins::GetStatic(..)
                | Ins::PutStatic(..)
                | Ins::InstanceOf(_)
                | Ins::AreOfValues
                | Ins::StoreFence(_)
                | Ins::Goto(_)
                | Ins::If(..)
                | Ins::IfTwo(..)
                | Ins::Switch(_)
        )
}

/// Whether the method's code is too large to be taken in so deep. The limit is a tenth lower at each level.
fn is_large(jvm: &Jvm, of: &Method, deep: usize) -> bool {
    let most = (1..deep).fold(LARGEST, |most, _| (most * 9 / 10).max(TRIVIAL));
    let is_forced = jvm.member_of(of).is_some_and(|m| m.forced);
    !is_forced && jvm.code_size(of) > most
}

fn slots_back(taken: &mut Taken, slots: impl Iterator<Item = u32>, own: u32, of: (u32, u32)) {
    slots.for_each(|l| taken.raw(Ins::Local(l as u16), own, of));
}

impl Jvm {
    /// How many slots are on the stack before each of the method's instructions, if one can come there as far as this can
    /// tell: what comes after an instruction that hasn't been found yet isn't known.
    fn depths(&self, of: &Method) -> Vec<Option<usize>> {
        let mut depths = vec![None; of.code.len()];
        let mut left: Vec<(u32, usize)> = of.handlers.iter().map(|h| (h.at, 1)).chain([(0, 0)]).collect();
        while let Some((at, depth)) = left.pop() {
            let Some(old) = depths.get_mut(at as usize).filter(|d| d.is_none()) else { continue };
            *old = Some(depth);
            let ins = of.code[at as usize];
            let Some((takes, leaves)) = self.takes_and_leaves(ins) else { continue };
            let Some(depth) = depth.checked_sub(takes) else { continue };
            left.extend(next(self, ins, at).into_iter().map(|to| (to, depth + leaves)));
        }
        depths
    }

    /// Of a call of a constructor: see [`Caller::made`].
    fn is_made(&self, by: &Caller, code: &[Ins], depths: &[Option<usize>], at: u32) -> Option<u32> {
        let Ins::CallDirect(m) = code[at as usize] else { return None };
        let slot = depths[at as usize]?.checked_sub(self.methods[m as usize].arguments as usize)?;
        by.made(code, depths, at, slot)
    }

    /// Slots of the stack.
    fn takes_and_leaves(&self, ins: Ins) -> Option<(usize, usize)> {
        Some(match ins {
            Ins::Const(_) | Ins::Local(_) | Ins::New(_) => (0, 1),
            Ins::ConstWide(_) | Ins::LocalWide(_) => (0, 2),
            Ins::SetLocal(_) | Ins::If(..) | Ins::Switch(_) | Ins::Enter | Ins::Leave => (1, 0),
            Ins::SetLocalWide(_) | Ins::IfTwo(..) => (2, 0),
            Ins::Inc(..) | Ins::StoreFence(_) | Ins::Goto(_) => (0, 0),
            Ins::Pop(n) => (n as usize, 0),
            Ins::Dup(n, under) => ((n + under) as usize, (2 * n + under) as usize),
            Ins::Swap => (2, 2),
            Ins::GetStatic(.., e) => (0, 1 + e.wide()),
            Ins::PutStatic(.., e) => (1 + e.wide(), 0),
            Ins::GetField(.., e) => (1, 1 + e.wide()),
            Ins::PutField(.., e) => (2 + e.wide(), 0),
            Ins::GetElement(e) => (2, 1 + e.wide()),
            Ins::PutElement(e) => (3 + e.wide(), 0),
            Ins::Length | Ins::Cast(_) | Ins::InstanceOf(_) | Ins::NewArray(_) => (1, 1),
            Ins::AreOfValues => (2, 1),
            Ins::Lambda(_, n) => (n as usize, 1),
            Ins::Call(m)
            | Ins::CallDirect(m)
            | Ins::CallDirectIn(m, _)
            | Ins::CallVirtual(_, m)
            | Ins::CallInterface(_, m, _) => {
                (self.methods[m as usize].arguments as usize, gives(self, m).ok()? as usize)
            }
            ins => {
                let (takes, wide) = Thread::calculates(ins)?;
                (takes, 1 + wide as usize)
            }
        })
    }

    /// C1 compiles the method, from this instruction on: 0, or where a loop begins.
    pub fn compile_quickly(&mut self, method: u32, entry: u32) -> Result<u32, Stop> {
        self.can_compile(method, entry)?;
        let own = Method { code: ahead(self, method), ..self.methods[method as usize].clone() };
        let taken = self.takes_all_in(method, &own, entry)?;
        let joined = self.joined(&taken, &own, entry)?;
        let (mut kept, mut locals) = (BTreeMap::new(), taken.locals);
        let stores = taken.turns.values().filter_map(|t| if let Turns::Takes(store) = t { Some(store) } else { None });
        for by in stores.chain(joined.values()) {
            if !kept.contains_key(by) {
                kept.insert(*by, locals as u16);
                locals += 1 + is_wide(taken.all[*by].ins) as u32;
            }
        }
        if locals > u16::MAX as u32 {
            return stop("a compile with too many values");
        }
        let (mut code, mut bytecode) = (vec![], vec![]);
        // Where each line is now, and then each of the method's instructions.
        let mut lines = vec![];
        let place = taken.place(own.code.len());
        if entry > 0 {
            code.push(Ins::Goto(place[entry as usize]));
            bytecode.push(own.bytecode[entry as usize]);
        }
        let mut checks = vec![];
        for (at, Entry { ins, own: of, to, .. }) in taken.all.iter().enumerate() {
            lines.push(code.len() as u32);
            let wide = is_wide(*ins);
            match taken.turns.get(&at) {
                Some(Turns::Takes(store)) => {
                    let (Ins::GetField(.., e), l) = (ins, kept[store]) else { return stop("no load takes a value") };
                    code.extend([Ins::Pop(1), if wide { Ins::LocalWide(l) } else { Ins::Local(l) }]);
                    code.extend(cut(*e));
                }
                Some(Turns::Goes) => code.push(Ins::Pop(2 + wide as u8)),
                _ if joined.contains_key(&at) => {
                    let l = kept[&joined[&at]];
                    match ins {
                        Ins::GetField(..) => code.push(Ins::Pop(1)),
                        Ins::GetElement(_) => code.push(Ins::Pop(2)),
                        _ => {}
                    }
                    code.push(if wide { Ins::LocalWide(l) } else { Ins::Local(l) });
                }
                _ => {
                    let keep = kept.get(&at).map(|&l| {
                        [Ins::Dup(1 + wide as u8, 0), if wide { Ins::SetLocalWide(l) } else { Ins::SetLocal(l) }]
                    });
                    let is_store = matches!(ins, Ins::PutField(..));
                    code.extend(keep.into_iter().flatten().filter(|_| is_store));
                    if *to == To::Call {
                        checks.push(code.len());
                    }
                    code.push(*ins);
                    code.extend(keep.into_iter().flatten().filter(|_| !is_store));
                }
            }
            bytecode.resize(code.len(), own.bytecode[*of as usize]);
        }
        lines.push(code.len() as u32);
        let mut handlers = vec![];
        self.moves_ways(&mut code, &lines);
        for i in &mut code {
            if let Ins::Unless(_, to) = i {
                *to = lines[*to as usize];
            }
        }
        let place: Vec<u32> = place.into_iter().map(|p| lines[p as usize]).collect();
        handlers.extend(own.handlers.iter().map(|h| moved(h, &place)));
        if !taken.calls.is_empty() {
            // Where another method is meant than the one that was taken in, all goes on in the method as it was.
            let first = code.len() as u32;
            let place: Vec<u32> = (0..=own.code.len() as u32).map(|i| first + i).collect();
            let mut as_it_was = own.code.clone();
            self.moves_ways(&mut as_it_was, &place);
            code.extend(as_it_was);
            bytecode.extend(&own.bytecode);
            handlers.extend(own.handlers.iter().map(|h| moved(h, &place)));
            for (check, (_, call, arguments)) in checks.into_iter().zip(taken.calls) {
                let here = code.len() as u32;
                let Ins::Unless(_, to) = &mut code[check] else { return stop("a check that isn't there") };
                *to = here;
                code.extend(arguments.map(|l| Ins::Local(l as u16)));
                code.push(Ins::Goto(first + call));
                bytecode.resize(code.len(), own.bytecode[call as usize]);
            }
        }
        let is_unresolved = |e: &&Entry| matches!(e.ins, Ins::Find(_));
        let own_ones = taken.all.iter().filter(is_unresolved).map(|e| e.of);
        let taken_in = taken.unfound.iter().map(|u| taken.all[u.0].of);
        let uncompiled = |(method, at)| Uncompiled { method, at, why: WhyNot::Unresolved };
        let uncompiled = own_ones.chain(taken_in).map(uncompiled).collect();
        let mut exits: Vec<Ready> = taken.exits.into_iter().map(|e| e.1).collect();
        let mut thrown = BTreeMap::new();
        for (at, ready) in taken.thrown {
            thrown.insert(lines[at + 1], exits.len() as u32);
            exits.push(ready);
        }
        let arguments = if entry == 0 { own.arguments } else { own.locals };
        let new = Method { code, bytecode, arguments, locals, handlers, ..own };
        Ok(self.is_compiled(
            new,
            Compiled {
                of: method,
                entry,
                is_quick: true,
                number: 0,
                choices: vec![],
                exits,
                thrown,
                takes: BTreeMap::new(),
                rethrows: BTreeSet::new(),
                uncompiled,
                gone: false,
                is_scoped: false,
                sites: BTreeSet::new(),
                bare: BTreeSet::new(),
            },
        ))
    }

    /// Which loads take the value of an earlier one.
    fn joined(&mut self, taken: &Taken, own: &Method, entry: u32) -> Result<BTreeMap<At, At>, Stop> {
        let place = taken.place(own.code.len());
        let lines: Vec<_> = taken.all.iter().map(|e| Line { ins: e.ins, method: e.of.0, at: e.of.1 }).collect();
        let mut handlers: Vec<_> = own.handlers.iter().map(|h| moved(h, &place)).collect();
        for (of, h) in &taken.handlers {
            handlers.push(moved(h, &taken.others[*of].iter().map(|a| *a as u32).collect::<Vec<_>>()));
        }
        let unfound = |(at, of, to): &(At, usize, Vec<u32>)| {
            (*at, to.iter().map(|to| taken.others[*of][*to as usize]).collect::<Vec<_>>())
        };
        let unfound = taken.unfound.iter().map(unfound).collect();
        let settled = |at: usize| match taken.turns.get(&at)? {
            Turns::Takes(store) => {
                let Ins::GetField(.., e) = taken.all[at].ins else { return None };
                Some(Settled::Takes(*store, cut(e).is_empty()))
            }
            Turns::Goes => Some(Settled::Goes),
            Turns::Stays => None,
        };
        let locals = taken.locals as usize;
        joins(self, &lines, locals, place[entry as usize] as usize, &handlers, &unfound, &settled)
    }

    fn takes_all_in(&mut self, method: u32, own: &Method, entry: u32) -> Result<Taken, Stop> {
        // Where it doesn't go straight on: all that can be come to in another way than from the instruction before.
        let mut begins: BTreeSet<u32> = own.handlers.iter().map(|h| h.at).chain([entry]).collect();
        for (at, ins) in (0..).zip(&own.code) {
            let to = match *ins {
                Ins::Jsr(to) => vec![at + 1, to],
                Ins::Ret(_) => vec![],
                ins => next(self, ins, at),
            };
            if to != [at + 1] {
                begins.extend(to);
            }
        }
        let keeps = self.quirks.contains(&Quirk::C1KeepsOwnStores);
        let has_this = own.flags & STATIC == 0 && !own.code.contains(&Ins::SetLocal(0));
        let known = Known { has_this, keeps, ..Known::default() };
        let (all, turns, calls, others, handlers, exits, thrown, unfound) = Default::default();
        let mut taken =
            Taken { all, others, handlers, exits, thrown, unfound, turns, known, locals: own.locals, calls };
        let (depths, live) = (self.depths(own), Rc::new(live(self, method)));
        for (at, ins) in (0..).zip(&own.code) {
            if begins.contains(&at) {
                taken.known.forget();
            }
            let (all, calls, locals) = (taken.all.len(), taken.calls.len(), taken.locals);
            let known = taken.known.clone();
            if !taken.takes_in(self, *ins, at, &mut vec![method])? {
                taken.all.truncate(all);
                taken.calls.truncate(calls);
                taken.turns.split_off(&all);
                (taken.known, taken.locals) = (known, locals);
                let mut by =
                    Caller { method, next: at + 1, locals: 0..own.locals, rest: 0, makes: None, live: live.clone() };
                by.makes = self.is_made(&by, &own.code, &depths, at);
                match depths[at as usize] {
                    Some(depth) if taken.takes_in_with_branches(self, *ins, at, depth, &mut vec![by])? => {
                        taken.known.forget();
                    }
                    _ => taken.add_of(*ins, at, (method, at)),
                }
            }
        }
        // Behind all of it.
        let last = own.code.len() as u32 - 1;
        let mut exits = vec![];
        for (locals, ..) in &taken.exits {
            exits.push(taken.all.len() as u32);
            let exit = |ins| Entry { ins, own: last, of: (method, last), to: To::Own };
            taken.all.extend(locals.clone().rev().map(|l| exit(Ins::SetLocal(l as u16))));
            taken.all.push(exit(Ins::Trap(exits.len() as u32 - 1)));
        }
        let place = taken.place(own.code.len());
        for i in 0..taken.all.len() {
            let Entry { ins, to, .. } = taken.all[i];
            let place = match to {
                To::Own => &place,
                To::Call => continue,
                To::Other(n) => &taken.others[n].iter().map(|a| *a as u32).collect(),
                To::Exit => &exits,
            };
            let mut ins = [ins];
            self.moves_ways(&mut ins, place);
            if let Ins::Unless(_, to) = &mut ins[0] {
                *to = place[*to as usize];
            }
            taken.all[i].ins = ins[0];
        }
        Ok(taken)
    }

    /// Lets all that goes elsewhere go to where that is now.
    fn moves_ways(&mut self, code: &mut [Ins], place: &[u32]) {
        for i in code {
            match i {
                Ins::If(_, to) | Ins::IfTwo(_, to) | Ins::Goto(to) | Ins::Jsr(to) => *to = place[*to as usize],
                Ins::Switch(s) => {
                    let mut new = self.switches[*s as usize].clone();
                    new.other = place[new.other as usize];
                    new.cases.iter_mut().for_each(|c| c.1 = place[c.1 as usize]);
                    *s = self.switches.len() as u32;
                    self.switches.push(new);
                }
                _ => {}
            }
        }
    }
}

fn moved(h: &Handler, place: &[u32]) -> Handler {
    let to = |at: u32| place[at as usize];
    Handler { from: to(h.from), to: to(h.to), at: to(h.at), ..h.clone() }
}
