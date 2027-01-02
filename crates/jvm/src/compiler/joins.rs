//! The loads that C1 makes one of. A load takes the value of an equal one that comes before it on every way, unless
//! something between them, on any way, stands against it: a store of the same field or to an array of such elements, a
//! volatile access, a monitor, or a call. Other loads don't, nor do branches, new objects or plain stores elsewhere. So a
//! thread can see a newer `y` and then again its older `x`.
//!
//! A short loop keeps what was loaded ahead of it, as long as nothing in the loop stands against it, and then each turn has
//! the same value. Of a loop with more than 8 blocks C1 keeps nothing.

use crate::compiler::graph::{place_of, Place};
use crate::compiler::quick::can_throw;
use crate::guest::Stop;
use crate::jvm::compiled::next;
use crate::jvm::{holds, Handler, Ins, Jvm, Thread};
use crate::memory::Order;
use std::collections::{BTreeMap, BTreeSet, VecDeque};

/// HotSpot's `ValueMapMaxLoopSize`.
const LARGEST_LOOP: usize = 8;

/// Calls that C1 has instructions for, of which it knows that they change nothing.
const CHANGE_NOTHING: [&str; 20] = [
    "java/lang/Thread.currentThread()",
    "java/lang/Thread.currentCarrierThread()",
    "java/lang/Object.getClass()",
    "java/lang/Class.isInstance(",
    "java/lang/System.nanoTime()",
    "java/lang/System.currentTimeMillis()",
    "java/lang/Float.floatToRawIntBits(",
    "java/lang/Float.intBitsToFloat(",
    "java/lang/Double.doubleToRawLongBits(",
    "java/lang/Double.longBitsToDouble(",
    "java/lang/Math.abs(D)",
    "java/lang/Math.sqrt(",
    "java/lang/Math.sin(",
    "java/lang/Math.cos(",
    "java/lang/Math.tan(",
    "java/lang/Math.log(",
    "java/lang/Math.log10(",
    "java/lang/Math.exp(",
    "java/lang/Math.pow(",
    "java/lang/Math.fma(",
];

/// Of code with other methods taken in, an instruction and the one of a method that it is for.
#[derive(Clone, Copy, Debug)]
pub(super) struct Line {
    /// Goes to other lines, by their numbers here.
    pub ins: Ins,
    pub method: u32,
    pub at: u32,
}

/// What was calculated, so that two that are the same have the same value.
#[derive(Clone, PartialEq, Eq, PartialOrd, Ord, Debug)]
enum What {
    /// This line left it, in that one of its slots.
    By(usize, usize),
    /// Where ways meet, in a local or a slot from the top.
    Meets(usize, bool, usize),
    Const(i64),
    Pure(String, Vec<Value>, usize),
}

type Value = u32;

#[derive(Clone, PartialEq, Debug, Default)]
struct State {
    /// The top ones; nothing is known of those below them.
    slots: Vec<Value>,
    locals: Vec<Value>,
    /// Which load has it, by the place and the object or array, with the index.
    loads: BTreeMap<(Place, Vec<Value>), usize>,
}

struct Joins<'a> {
    lines: &'a [Line],
    /// Of these the value is known, since a store comes before them, or they are left out.
    settled: &'a dyn Fn(usize) -> Option<Settled>,
    values: BTreeMap<What, Value>,
    constants: BTreeMap<Value, i64>,
    /// What each loads or stores, if that is known.
    places: Vec<Option<Place>>,
    /// What each store has stored.
    stored: BTreeMap<usize, Value>,
    joined: BTreeMap<usize, usize>,
}

/// What has become of a load or a store otherwise.
pub(super) enum Settled {
    /// The load takes what this store put there, as it is or cut to the field's size.
    Takes(usize, bool),
    /// The store is left out.
    Goes,
}

/// By load, the earlier one whose value it takes. Of `unfound`, C1's code goes on with something that isn't known yet, and
/// that can change anything, where this one leaves; and then to those lines.
pub(super) fn joins(
    jvm: &Jvm,
    lines: &[Line],
    locals: usize,
    entry: usize,
    handlers: &[Handler],
    unfound: &BTreeMap<usize, Vec<usize>>,
    settled: &dyn Fn(usize) -> Option<Settled>,
) -> Result<BTreeMap<usize, usize>, Stop> {
    if lines.iter().any(|l| matches!(l.ins, Ins::Jsr(_) | Ins::Ret(_))) {
        return Ok(BTreeMap::new());
    }
    let mut places = vec![];
    for l in lines {
        places.push(match l.ins {
            Ins::GetField(..)
            | Ins::PutField(..)
            | Ins::GetStatic(..)
            | Ins::PutStatic(..)
            | Ins::GetElement(_)
            | Ins::PutElement(_) => place_of(jvm, l.method, l.at, l.ins).ok().map(|p| p.0),
            _ => None,
        });
    }
    let mut j = Joins {
        lines,
        settled,
        values: BTreeMap::new(),
        constants: BTreeMap::new(),
        places,
        stored: BTreeMap::new(),
        joined: BTreeMap::new(),
    };
    let blocks = Blocks::of(jvm, lines, entry, handlers, unfound);
    let mut begins: BTreeMap<usize, State> = BTreeMap::new();
    let first =
        State { locals: (0..locals).map(|l| j.value(What::Meets(entry, true, l))).collect(), ..State::default() };
    begins.insert(entry, first);
    let mut waiting = VecDeque::from([entry]);
    // The last round, with what is known in the end, says which are joined.
    let mut is_last = false;
    loop {
        let Some(b) = waiting.pop_front() else {
            if is_last {
                return Ok(j.joined);
            }
            (is_last, j.joined) = (true, BTreeMap::new());
            waiting.extend(begins.keys());
            continue;
        };
        let mut s = begins[&b].clone();
        let end = blocks.end(b, lines.len());
        let mut stands = Stands::default();
        let mut is_taken = None;
        let mut set = BTreeSet::new();
        for (at, line) in lines.iter().enumerate().take(end).skip(b) {
            if let Ins::SetLocal(l) | Ins::SetLocalWide(l) | Ins::Inc(l, _) = line.ins {
                set.extend([l as usize, l as usize + matches!(line.ins, Ins::SetLocalWide(_)) as usize]);
            }
            is_taken = j.is_taken(&s, line.ins);
            j.after(jvm, at, &mut s, &mut stands);
            if unfound.contains_key(&at) {
                s.slots.clear();
                s.loads.clear();
                stands.all = true;
            }
        }
        // An exception leaves the block anywhere, with what was there when it began and nothing in it stands against. No
        // block begins with a `try`: a handler doesn't know what was loaded straight ahead of one.
        let throws = |h: &&Handler| {
            let covered = b.max(h.from as usize)..end.min(h.to as usize);
            lines.get(covered).is_some_and(|of| of.iter().any(|l| can_throw(l.ins)))
        };
        for h in handlers.iter().filter(throws) {
            let mut out = begins[&b].clone();
            stands.against(&mut out);
            out.slots = vec![];
            for l in &set {
                out.locals[*l] = j.value(What::Meets(h.at as usize, true, *l));
            }
            if j.meets(&mut begins, &blocks, h.at as usize, out) {
                waiting.push_back(h.at as usize);
                is_last = false;
            }
        }
        let goes = |to: &usize| is_taken.is_none_or(|is| (*to == end) != is || blocks.after[&b] == [end, end]);
        for to in blocks.after[&b].iter().copied().filter(goes) {
            if j.meets(&mut begins, &blocks, to, s.clone()) {
                waiting.push_back(to);
                is_last = false;
            }
        }
    }
}

/// What a block has that stands against taking an earlier load.
#[derive(Default)]
struct Stands {
    all: bool,
    places: BTreeSet<Place>,
}

impl Stands {
    fn against(&self, s: &mut State) {
        s.loads.retain(|(p, _), _| !self.all && !self.places.contains(p));
    }
}

struct Blocks {
    /// The first line of each, and the blocks that come after it.
    after: BTreeMap<usize, Vec<usize>>,
    /// Loops of which nothing is kept, by their first block.
    long: BTreeSet<usize>,
}

impl Blocks {
    fn of(
        jvm: &Jvm,
        lines: &[Line],
        entry: usize,
        handlers: &[Handler],
        unfound: &BTreeMap<usize, Vec<usize>>,
    ) -> Self {
        let goes = |at: usize| -> Vec<usize> {
            match lines[at].ins {
                _ if unfound.contains_key(&at) => unfound[&at].clone(),
                // If the check fails, code goes on that takes nothing from here.
                Ins::Unless(..) => vec![at + 1],
                ins => next(jvm, ins, at as u32).into_iter().map(|t| t as usize).filter(|t| *t < lines.len()).collect(),
            }
        };
        let mut first: BTreeSet<usize> = [0, entry].into();
        first.extend(handlers.iter().map(|h| h.at as usize));
        for at in 0..lines.len() {
            let to = goes(at);
            if to != [at + 1] {
                first.extend(to.into_iter().chain([at + 1]));
            }
        }
        first.retain(|f| *f < lines.len());
        let mut b = Blocks { after: BTreeMap::new(), long: BTreeSet::new() };
        for f in &first {
            let end = first.range(f + 1..).next().copied().unwrap_or(lines.len());
            b.after.insert(*f, goes(end - 1));
        }
        let mut before: BTreeMap<usize, BTreeSet<usize>> = BTreeMap::new();
        for (f, to) in &b.after {
            to.iter().for_each(|t| _ = before.entry(*t).or_default().insert(*f));
        }
        for (&head, from) in &before {
            let mut of = BTreeSet::from([head]);
            let mut left: Vec<usize> = from.iter().copied().filter(|f| *f >= head).collect();
            while let Some(f) = left.pop() {
                if of.insert(f) {
                    left.extend(before.get(&f).into_iter().flatten());
                }
            }
            // C1 puts a block between one that goes several ways and one that is come to by several.
            let between = |f: &usize| {
                let to = &b.after[f];
                to.iter().filter(|t| to.len() > 1 && of.contains(t) && before[t].len() > 1).count()
            };
            let is_loop = from.iter().any(|f| *f >= head);
            let has_handler = handlers.iter().any(|h| of.contains(&(h.at as usize)));
            if is_loop && (has_handler || of.len() + of.iter().map(between).sum::<usize>() > LARGEST_LOOP) {
                b.long.insert(head);
            }
        }
        b
    }

    fn end(&self, b: usize, all: usize) -> usize {
        self.after.range(b + 1..).next().map_or(all, |n| *n.0)
    }
}

impl Joins<'_> {
    fn value(&mut self, of: What) -> Value {
        let next = self.values.len() as Value;
        *self.values.entry(of).or_insert(next)
    }

    /// Whether the branch goes elsewhere, if that is known: C1 has no branch by a constant.
    fn is_taken(&self, s: &State, ins: Ins) -> Option<bool> {
        let constant = |under: usize| {
            let v = s.slots[s.slots.len().checked_sub(under + 1)?];
            self.constants.get(&v).copied()
        };
        match ins {
            Ins::If(how, _) => Some(holds(how, constant(0)?, 0)),
            Ins::IfTwo(how, _) => Some(holds(how, constant(1)?, constant(0)?)),
            _ => None,
        }
    }

    /// One more way comes to the block. Whether less is known there now.
    fn meets(&mut self, begins: &mut BTreeMap<usize, State>, blocks: &Blocks, at: usize, mut out: State) -> bool {
        if blocks.long.contains(&at) {
            out.loads.clear();
        }
        let Some(old) = begins.get(&at) else {
            begins.insert(at, out);
            return true;
        };
        let mut new = old.clone();
        for (l, v) in out.locals.iter().enumerate() {
            if new.locals[l] != *v {
                new.locals[l] = self.value(What::Meets(at, true, l));
            }
        }
        let n = new.slots.len().min(out.slots.len());
        new.slots.drain(..new.slots.len() - n);
        for (i, v) in out.slots[out.slots.len() - n..].iter().enumerate() {
            if new.slots[i] != *v {
                new.slots[i] = self.value(What::Meets(at, false, n - i));
            }
        }
        new.loads.retain(|k, l| out.loads.get(k) == Some(l));
        let changed = new != *old;
        begins.insert(at, new);
        changed
    }

    fn after(&mut self, jvm: &Jvm, at: usize, s: &mut State, stands: &mut Stands) {
        let ins = self.lines[at].ins;
        let mut fresh = 0;
        macro_rules! by {
            () => {{
                fresh += 1;
                self.value(What::By(at, fresh))
            }};
        }
        macro_rules! pop {
            () => {
                match s.slots.pop() {
                    Some(v) => v,
                    None => by!(),
                }
            };
        }
        macro_rules! drops {
            ($n:expr) => {
                s.slots.truncate(s.slots.len().saturating_sub($n))
            };
        }
        match ins {
            Ins::Const(c) => {
                let v = self.value(What::Const(c));
                self.constants.insert(v, c);
                s.slots.push(v);
            }
            Ins::ConstWide(v) => {
                s.slots.push(self.value(What::Const(v)));
                s.slots.push(by!());
            }
            Ins::Local(l) => s.slots.push(s.locals[l as usize]),
            Ins::LocalWide(l) => s.slots.extend([s.locals[l as usize], s.locals[l as usize + 1]]),
            Ins::SetLocal(l) => s.locals[l as usize] = pop!(),
            Ins::SetLocalWide(l) => {
                s.locals[l as usize + 1] = pop!();
                s.locals[l as usize] = pop!();
            }
            Ins::Inc(l, by) => {
                let of = vec![s.locals[l as usize]];
                s.locals[l as usize] = self.value(What::Pure(format!("+{by}"), of, 0));
            }
            Ins::Pop(n) => drops!(n as usize),
            Ins::Dup(n, under) => {
                let mut all: Vec<_> = (0..n + under).map(|_| pop!()).collect();
                all.reverse();
                let (below, top) = all.split_at(under as usize);
                s.slots.extend(top.iter().chain(below).chain(top));
            }
            Ins::Swap => {
                let (top, below) = (pop!(), pop!());
                s.slots.extend([top, below]);
            }
            Ins::New(_) => s.slots.push(by!()),
            Ins::GetField(_, order, e) | Ins::GetStatic(_, order, e) => {
                let mut of = vec![];
                if let Ins::GetField(..) = ins {
                    of.push(pop!());
                }
                let is_plain = order == Order::Plain;
                if !is_plain {
                    s.loads.clear();
                    stands.all = true;
                }
                self.load(at, s, of, e.wide(), is_plain);
            }
            Ins::GetElement(e) => {
                let index = pop!();
                let array = pop!();
                self.load(at, s, vec![array, index], e.wide(), true);
            }
            Ins::PutField(_, order, e) | Ins::PutStatic(_, order, e) => {
                drops!(e.wide());
                let v = pop!();
                self.stored.insert(at, v);
                if let Ins::PutField(..) = ins {
                    drops!(1);
                }
                if let Some(Settled::Goes) = (self.settled)(at) {
                    return;
                }
                self.stands_against(at, order != Order::Plain, s, stands);
            }
            Ins::PutElement(e) => {
                drops!(3 + e.wide());
                self.stands_against(at, false, s, stands);
            }
            Ins::Length | Ins::Cast(_) | Ins::InstanceOf(_) => {
                drops!(1);
                s.slots.push(by!());
            }
            Ins::AreOfValues => {
                drops!(2);
                s.slots.push(by!());
            }
            Ins::StoreFence(_) | Ins::Goto(_) | Ins::Return => {}
            Ins::ReturnValue | Ins::ReturnCut(_) | Ins::ReturnWide | Ins::Throw => s.slots.clear(),
            Ins::If(..) | Ins::Switch(_) => drops!(1),
            Ins::IfTwo(..) => drops!(2),
            Ins::Unless(check, _) => drops!(check.takes()),
            ins => match Thread::calculates(ins) {
                Some((takes, wide)) => {
                    let mut of: Vec<_> = (0..takes).map(|_| pop!()).collect();
                    of.reverse();
                    for i in 0..1 + wide as usize {
                        s.slots.push(self.value(What::Pure(format!("{ins:?}"), of.clone(), i)));
                    }
                }
                // A call, a monitor, or something that isn't known here.
                None => {
                    s.slots.clear();
                    if !changes_nothing(jvm, ins) {
                        s.loads.clear();
                        stands.all = true;
                    }
                }
            },
        }
    }

    fn load(&mut self, at: usize, s: &mut State, of: Vec<Value>, wide: usize, is_plain: bool) {
        let mut by = at;
        match (self.settled)(at) {
            Some(Settled::Takes(store, true)) if wide == 0 => {
                if let Some(v) = self.stored.get(&store) {
                    s.slots.push(*v);
                    return;
                }
            }
            Some(_) => {}
            None => {
                if let Some(place) = self.places[at].filter(|_| is_plain) {
                    by = *s.loads.entry((place, of)).or_insert(at);
                    if by != at {
                        self.joined.insert(at, by);
                    }
                }
            }
        }
        for i in 0..1 + wide {
            // Apart from what it takes of slots that aren't known.
            s.slots.push(self.value(What::By(by, 10 + i)));
        }
    }

    fn stands_against(&mut self, at: usize, all: bool, s: &mut State, stands: &mut Stands) {
        let (place, all) = (self.places[at].unwrap_or(Place::Any), all || self.places[at].is_none());
        // To C1 the elements of a `byte[]`, `char[]`, `short[]` and `int[]` are all of one kind.
        const INTS: [u8; 4] = [0x2e, 0x33, 0x34, 0x35];
        let places = match place {
            Place::Array(op) if INTS.contains(&op) => INTS.map(Place::Array).into(),
            _ => BTreeSet::from([place]),
        };
        let own = Stands { all, places };
        own.against(s);
        stands.all |= all;
        stands.places.extend(own.places);
    }
}

pub(super) fn changes_nothing(jvm: &Jvm, ins: Ins) -> bool {
    match ins {
        // Not a lambda with something captured: `Unsafe.allocateInstance` makes that, a native method to C1.
        Ins::NewArray(_) | Ins::CurrentThread => true,
        Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) | Ins::CallVirtual(_, m) => {
            let name = &jvm.methods[m as usize].name;
            // What two values hold never changes, and there C1 has no call that could load anything else.
            jvm.about_values(m).is_some() || CHANGE_NOTHING.iter().any(|n| name.starts_with(n))
        }
        _ => false,
    }
}
