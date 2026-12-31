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

use crate::compiler::graph::only_one;
use crate::compiler::joins::{joins, Line, Settled};
use crate::compiler::Compiled;
use crate::guest::{stop, Stop};
use crate::jvm::compiled::next;
use crate::jvm::link::{ABSTRACT, NATIVE, STATIC, SYNCHRONIZED};
use crate::jvm::{Check, Do, Element, Handler, Ins, Jvm, Method, Narrow, Thread, Ty};
use crate::memory::Order;
use crate::quirks::Quirk;
use std::collections::{BTreeMap, BTreeSet};

/// HotSpot's `C1MaxInlineSize` in bytes, and `C1MaxInlineLevel`.
const LARGEST: u16 = 35;
const DEEPEST: usize = 9;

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

/// The method's instructions with those of others taken in.
struct Taken {
    /// Each with the instruction of the method that it is for, and the one that it is, in the method that was taken in.
    all: Vec<(Ins, u32, (u32, u32))>,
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
        self.all.push((ins, own, of));
        match self.known.after(at, ins) {
            Turns::Stays => {}
            t => _ = self.turns.insert(at, t),
        }
    }

    /// The method that is called is taken in, if it can be. If not, there can be something of it left to throw away.
    fn takes_in(&mut self, jvm: &mut Jvm, ins: Ins, own: u32, callers: &mut Vec<u32>) -> Result<bool, Stop> {
        let (m, selector) = match ins {
            Ins::Call(m) | Ins::CallDirect(m) => (m, None),
            Ins::CallVirtual(s, m) | Ins::CallInterface(s, m, _) if callers.len() == 1 => match only_one(jvm, s, m) {
                Some(m) => (m, Some(s)),
                None => return Ok(false),
            },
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
        let of = jvm.methods[m as usize].clone();
        if jvm.call_stays(m) {
            return Ok(false);
        }
        let base = self.locals;
        self.locals += of.locals;
        let is_large = of.bytecode.last().is_some_and(|b| *b >= LARGEST) || self.locals > u16::MAX as u32;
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
                Ins::Call(_) | Ins::CallDirect(_) => {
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

impl Jvm {
    /// C1 compiles the method, from this instruction on: 0, or where a loop begins.
    pub fn compile_quickly(&mut self, method: u32, entry: u32) -> Result<u32, Stop> {
        self.can_compile(method, entry)?;
        let own = self.methods[method as usize].clone();
        let taken = self.takes_all_in(method, &own, entry)?;
        let joined = self.joined(&taken, &own, entry)?;
        let (mut kept, mut locals) = (BTreeMap::new(), taken.locals);
        let stores = taken.turns.values().filter_map(|t| if let Turns::Takes(store) = t { Some(store) } else { None });
        for by in stores.chain(joined.values()) {
            if !kept.contains_key(by) {
                kept.insert(*by, locals as u16);
                locals += 1 + is_wide(taken.all[*by].0) as u32;
            }
        }
        if locals > u16::MAX as u32 {
            return stop("a compile with too many values");
        }
        let (mut code, mut bytecode) = (vec![], vec![]);
        // Of each of the method's instructions, where it is now.
        let mut place = vec![];
        if entry > 0 {
            code.push(Ins::Goto(entry));
            bytecode.push(own.bytecode[entry as usize]);
        }
        let mut checks = vec![];
        for (at, (ins, of, _)) in taken.all.iter().enumerate() {
            place.resize((*of as usize + 1).max(place.len()), code.len() as u32);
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
                    if let Ins::Unless(..) = ins {
                        checks.push(code.len());
                    }
                    code.push(*ins);
                    code.extend(keep.into_iter().flatten().filter(|_| !is_store));
                }
            }
            bytecode.resize(code.len(), own.bytecode[*of as usize]);
        }
        place.resize(own.code.len() + 1, code.len() as u32);
        let mut handlers = vec![];
        self.moves_ways(&mut code, &place);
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
                exits: vec![],
                thrown: BTreeMap::new(),
                takes: BTreeMap::new(),
                rethrows: BTreeSet::new(),
                gone: false,
                is_scoped: false,
            },
        ))
    }

    /// Which loads take the value of an earlier one.
    fn joined(&mut self, taken: &Taken, own: &Method, entry: u32) -> Result<BTreeMap<At, At>, Stop> {
        let mut place = vec![];
        for (at, (_, of, _)) in taken.all.iter().enumerate() {
            place.resize((*of as usize + 1).max(place.len()), at as u32);
        }
        place.resize(own.code.len() + 1, taken.all.len() as u32);
        let mut code: Vec<Ins> = taken.all.iter().map(|a| a.0).collect();
        self.moves_ways(&mut code, &place);
        let of = taken.all.iter().map(|a| a.2);
        let lines: Vec<Line> = code.into_iter().zip(of).map(|(ins, (method, at))| Line { ins, method, at }).collect();
        let handlers: Vec<_> = own.handlers.iter().map(|h| moved(h, &place)).collect();
        let settled = |at: usize| match taken.turns.get(&at)? {
            Turns::Takes(store) => {
                let Ins::GetField(.., e) = taken.all[at].0 else { return None };
                Some(Settled::Takes(*store, cut(e).is_empty()))
            }
            Turns::Goes => Some(Settled::Goes),
            Turns::Stays => None,
        };
        joins(self, &lines, taken.locals as usize, place[entry as usize] as usize, &handlers, &settled)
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
        let (all, turns, calls) = Default::default();
        let mut taken = Taken { all, turns, known, locals: own.locals, calls };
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
                taken.add_of(*ins, at, (method, at));
            }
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
