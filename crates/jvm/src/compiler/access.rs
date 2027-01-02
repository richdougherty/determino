//! What C2 knows without a load, and what it makes of the accesses that the JDK has methods for: those of `Unsafe`, and
//! those by a `VarHandle` that is a constant. A plain one is the field's or the element's own access. Any other is an
//! instruction between two barriers that nothing passes in the compiler, whatever its mode; what the processor may do is
//! in its order.
//!
//! OpenJ9's compiler has the same, but for this ([`Graph::by_statements`]): two loads that aren't plain, of one place and
//! with one mode, can become one, and one that nobody takes the value of goes. A plain access is the field's own only if
//! the field isn't static and isn't volatile; else it may be of any place ([`super::anywhere`]). A volatile one of a
//! volatile field is the field's own. Compare-and-swaps are instructions for an `int`, a `long` and a reference, adds and
//! exchanges for an `int` and a `long`; the others are loops in Java, which stay calls.

use crate::compiler::anywhere::HEAP;
use crate::compiler::directly::Becomes;
use crate::compiler::flow::B;
use crate::compiler::graph::{exchange, gives, Draw, Graph, Op, Place, Slice, N};
use crate::guest::Stop;
use crate::jvm::link::{FINAL, VOLATILE};
use crate::jvm::native::objects::{access, Access};
use crate::jvm::{Check, Do, Element, Init, Ins, Jvm, Kind, Swapping, Ty};
use crate::memory::{Memory, Order, Swaps};
use crate::quirks::Quirk;

const UNSAFE: &str = "jdk/internal/misc/Unsafe.";

/// What such a method of `Unsafe`'s does. C2 has one access also for those that may be at any address, where the JDK's code
/// makes several.
fn of_unsafe(name: &str, by_statements: bool) -> Option<Access> {
    let name = name.strip_prefix(UNSAFE)?;
    if let Some((of, rest)) = name.split_once("Unaligned(").filter(|_| !by_statements) {
        return access(&format!("{of}({rest}"));
    }
    match name.split_once("(J") {
        // By an address alone, as `getInt(long)`: the same without an object.
        Some((of, rest)) => access(&format!("{of}(Ljava/lang/Object;J{rest}")),
        _ => access(name),
    }
}

/// Whether the compiler has instructions for a call of it that nothing passes.
pub(super) fn is_ordered(name: &str, by_statements: bool) -> bool {
    of_unsafe(name, by_statements).is_some_and(|a| !by_statements || is_one_for_openj9(a))
}

/// OpenJ9's compiler has a compare-and-swap of 4 or 8 bytes alone. The JDK makes the smaller ones of those, in Java.
fn is_one_for_openj9(access: Access) -> bool {
    !matches!(access, Access::Swap(e, _) if !matches!(e, Element::Int | Element::Wide | Element::Reference))
}

/// Which part an instruction is in, and where there.
type At = (usize, u32);

/// What a `VarHandle` is for. Offsets as `Unsafe` has them.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Variable {
    /// The class that an object has to be of.
    Field {
        of: u32,
        at: i64,
    },
    Static {
        base: i64,
        at: i64,
    },
    /// The class that the array has to be of, where the first element is, and by how many bits its number is shifted.
    Array {
        of: u32,
        first: i64,
        shift: i64,
    },
}

/// One access by a `VarHandle`, as C2 finds it when all is constant.
struct ByHandle {
    variable: Variable,
    /// The descriptor of what is in it; `L` is any reference.
    kind: char,
    access: Handled,
    /// The class that a reference has to be of to be stored in it.
    holds: Option<u32>,
    /// The call takes nothing back though there is something.
    drops: bool,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Handled {
    One(Access),
    Set,
    Add,
}

/// What each access mode does, by its number: loads, stores, compare-and-swaps, and the two that put or add. For the others the JDK
/// has loops, which stay calls.
fn by_mode(mode: i64, e: Element, kind: char) -> Option<Handled> {
    let opaque = if e == Element::Wide { Element::Whole } else { e };
    let swap = |tells, order, weak| Handled::One(Access::Swap(e, Swapping { tells, order, weak }));
    let get = |e, order, opaque| Handled::One(Access::Get(e, order, opaque));
    let put = |e, order, opaque| Handled::One(Access::Put(e, order, opaque));
    let exchanges = matches!(kind, 'I' | 'J' | 'L');
    Some(match mode {
        0 => get(e, Order::Plain, false),
        1 => put(e, Order::Plain, false),
        2 => get(e, Order::Volatile, false),
        3 => put(e, Order::Volatile, false),
        4 => get(e, Order::AcquireRelease, false),
        5 => put(e, Order::AcquireRelease, false),
        6 => get(opaque, Order::Plain, true),
        7 => put(opaque, Order::Plain, true),
        8 => swap(false, Swaps::Volatile, false),
        9 => swap(true, Swaps::Volatile, false),
        10 => swap(true, Swaps::Acquire, false),
        11 => swap(true, Swaps::Release, false),
        12 => swap(false, Swaps::Plain, true),
        13 => swap(false, Swaps::Volatile, true),
        14 => swap(false, Swaps::Acquire, true),
        15 => swap(false, Swaps::Release, true),
        16 if exchanges => Handled::Set,
        19 if matches!(kind, 'I' | 'J') => Handled::Add,
        _ => return None,
    })
}

/// A field of an object that never changes once the object is made.
pub(super) fn field(jvm: &Jvm, memory: &Memory, object: i64, name: &str) -> Option<i64> {
    let o = jvm.object(object).ok()?;
    let f = jvm.classes[o.class as usize].fields.iter().find(|f| f.name == name)?;
    let e = Element::of(&f.descriptor);
    Some(e.loaded(memory.at(object as u64 + f.at as u64, e.size())))
}

fn elements(jvm: &Jvm, memory: &Memory, array: i64) -> Option<Vec<i64>> {
    let Kind::Array(n) = jvm.object(array).ok()?.kind else { return None };
    let e = Element::Reference;
    let at = array as u64 + jvm.first(e);
    Some((0..n as u64).map(|i| e.loaded(memory.at(at + i * e.size() as u64, e.size()))).collect())
}

/// What the access that a site is linked to comes to, if the handle is this one.
fn by_handle(jvm: &Jvm, memory: &Memory, handle: i64, described: i64) -> Option<ByHandle> {
    let of = |object: i64, name: &str| field(jvm, memory, object, name);
    let class = &*jvm.classes[jvm.object(handle).ok()?.class as usize].name;
    let (kind, what) = class.strip_prefix("java/lang/invoke/VarHandle")?.split_once('$')?;
    let kind = match kind {
        "Ints" => 'I',
        "Longs" => 'J',
        "References" => 'L',
        "Booleans" => 'Z',
        "Bytes" => 'B',
        "Shorts" => 'S',
        "Chars" => 'C',
        "Floats" => 'F',
        "Doubles" => 'D',
        _ => return None,
    };
    let (mode, number) = (of(described, "mode")?, of(described, "type")? as usize);
    if of(handle, "exact")? != 0 {
        let own = elements(jvm, memory, of(handle, "methodTypeTable")?)?;
        if *own.get(number)? != of(described, "symbolicMethodTypeExact")? {
            return None;
        }
    }
    // As the JDK asks: of the same types, or but for a value that nobody takes.
    let own = *elements(jvm, memory, of(of(handle, "vform")?, "methodType_table")?)?.get(number)?;
    let asked = of(described, "symbolicMethodTypeErased")?;
    let mut drops = false;
    if own != asked {
        let types = |t: i64| Some((of(t, "rtype")?, elements(jvm, memory, of(t, "ptypes")?)?));
        let (own, asked) = (types(own)?, types(asked)?);
        let is_void =
            matches!(jvm.object(asked.0).ok()?.kind, Kind::Mirror(c) if &*jvm.classes[c as usize].name == "void");
        if own.1 != asked.1 || !is_void {
            return None;
        }
        drops = true;
    }
    let mirrored = |name: &str| jvm.mirrored(of(handle, name)?).ok();
    let (variable, holds) = match what {
        "FieldInstanceReadOnly" | "FieldInstanceReadWrite" => {
            (Variable::Field { of: mirrored("receiverType")?, at: of(handle, "fieldOffset")? }, "fieldType")
        }
        "FieldStaticReadOnly" | "FieldStaticReadWrite" => {
            (Variable::Static { base: of(handle, "base")?, at: of(handle, "fieldOffset")? }, "fieldType")
        }
        "Array" => {
            // One of a primitive kind casts to that array's class: the handle has been made from it, so it is there.
            let class =
                if kind == 'L' { mirrored("arrayType")? } else { *jvm.class_names.get(&*format!("[{kind}"))? };
            (Variable::Array { of: class, first: of(handle, "abase")?, shift: of(handle, "ashift")? }, "componentType")
        }
        _ => return None,
    };
    let holds = if kind == 'L' { Some(mirrored(holds)?) } else { None };
    let access = by_mode(mode, Element::of(&kind.to_string()), kind)?;
    let reads = matches!(access, Handled::One(Access::Get(..)));
    if what.ends_with("ReadOnly") && !reads {
        return None;
    }
    // What the call gives is of the class that the site says: only if that is sure is there nothing to look at.
    let gives = !matches!(access, Handled::One(Access::Put(..) | Access::Swap(_, Swapping { tells: false, .. })));
    if let Some(holds) = holds.filter(|_| gives && !drops) {
        let wanted = jvm.mirrored(of(described, "returnType")?).ok()?;
        if !jvm.is_a(holds, wanted) {
            return None;
        }
    }
    Some(ByHandle { variable, kind, access, holds, drops })
}

impl Graph<'_> {
    /// The value of a static field that is final and has got its value. Not of the three that `System` itself
    /// changes. OpenJ9's compiler has the same rule: the class has to be initialized, and it isn't `System`.
    pub(super) fn constant_static(&self, jvm: &Jvm, s: Slice, e: Element) -> Option<i64> {
        let Place::Static(at) = s.place else { return None };
        let class = jvm
            .classes
            .iter()
            .find(|c| c.statics_at != 0 && c.statics.iter().any(|f| c.statics_at + f.at as u64 == at))?;
        if !s.fixed || class.init != Init::Done || &*class.name == "java/lang/System" {
            return None;
        }
        // Simple: nothing is known of one that is 0, or whose value still waits in a thread.
        Some(e.loaded(self.memory.at(at, e.size()))).filter(|v| *v != 0)
    }

    /// What C2 makes of a call of such a method, with these arguments: from which block it goes on. None: it stays a call. What the
    /// call gives are operands from `depth` on, and `before` was the depth with its arguments.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn of_the_jdk(
        &mut self,
        jvm: &mut Jvm,
        draw: &mut Draw,
        b: B,
        ins: Ins,
        of: &[N],
        at: At,
        before: usize,
        depth: &mut usize,
    ) -> Result<Option<B>, Stop> {
        let m = match ins {
            Ins::LinkedOn(_, with) if with != 0 => {
                let Some(handle) = self.number(of[0]) else { return Ok(None) };
                let Some(found) = by_handle(jvm, self.memory, handle, with) else { return Ok(None) };
                return self.by_handle(jvm, b, found, &of[1..], at, before, depth);
            }
            Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) | Ins::CallVirtual(_, m) => m,
            _ => return Ok(None),
        };
        let Some(access) = of_unsafe(&jvm.methods[m as usize].name, self.by_statements) else { return Ok(None) };
        if self.by_statements && !is_one_for_openj9(access) {
            return Ok(None);
        }
        let two = gives(jvm, m)? == 2;
        // Past Unsafe itself; an offset has two slots.
        let (base, offset, values) = match jvm.methods[m as usize].name.contains("(J") {
            true => (self.constant(0), of[1], of[3..].to_vec()),
            false => (of[1], of[2], of[4..].to_vec()),
        };
        let plain = match access {
            Access::Get(e, Order::Plain, false) => Some((e, false)),
            Access::Put(e, Order::Plain, false) => Some((e, true)),
            _ => None,
        };
        let mut b = b;
        if let (Some(p), false) = (plain, self.by_statements) {
            let what = |g: &Graph| format!("{} of an object or none", g.named_at(jvm, at));
            let seen = |g: &mut Graph, of| {
                let what = what(g);
                g.has_seen(draw, at, of, || what)
            };
            b = match self.plain_in_c2(jvm, b, p, [base, offset], &values, at, before, seen) {
                Becomes::Done(b, n) => {
                    if let Some(n) = n {
                        self.gives(b, n, two, at, depth);
                    }
                    return Ok(Some(b));
                }
                Becomes::Ordered(b) => b,
                Becomes::Call => return Ok(None),
            };
        } else if let Some(did) = plain.and_then(|p| self.plain_at(jvm, b, p, [base, offset], &values, at)) {
            if let Some(n) = did {
                self.gives(b, n, two, at, depth);
            }
            return Ok(Some(b));
        }
        Ok(Some(self.ordered(jvm, b, access, [base, offset], &values, two, at, depth)))
    }

    /// One access that has an order, or is opaque, or swaps.
    #[allow(clippy::too_many_arguments)]
    fn ordered(
        &mut self,
        jvm: &Jvm,
        b: B,
        access: Access,
        [base, offset]: [N; 2],
        values: &[N],
        two: bool,
        at: At,
        depth: &mut usize,
    ) -> B {
        let any = Slice { place: Place::Any, fixed: false, own: 0 };
        let mut b = b;
        self.wide(b, None, vec![], at);
        match access {
            Access::Get(e, order, opaque) => {
                let n = self.load_of(b, Ins::GetAt(e, order), any, vec![base, offset], vec![b], at);
                let may_go =
                    self.by_statements || order == Order::Volatile && jvm.quirks.contains(&Quirk::C2UnusedVolatileLoad);
                let barrier = self.wide(b, None, if may_go { vec![] } else { vec![n] }, at);
                if order == Order::Volatile || self.by_statements && (opaque || order != Order::Plain) {
                    self.loads.insert(barrier, n);
                }
                self.gives(b, n, two, at, depth);
            }
            Access::Put(e, order, _) => {
                self.store_of(b, Ins::PutAt(e, order), any, vec![base, offset, values[0]], at);
                self.wide(b, None, vec![], at);
            }
            Access::Swap(e, how) => {
                let of = vec![base, offset, values[0], values[1 + e.wide()]];
                let n = self.node(Op::After, vec![], b, at);
                b = self.ends_in_call(b, Ins::SwapAt(e, how), of, 1, false, at, depth);
                self.is_wide(b, n);
                if two {
                    let none = self.constant(0);
                    self.is_operand(b, at.0, *depth, none);
                    *depth += 1;
                }
            }
        }
        b
    }

    /// A volatile load or store of a field, as its bytecode's in OpenJ9's compiler. A load that nobody takes goes.
    #[allow(clippy::too_many_arguments)]
    fn volatile(
        &mut self,
        b: B,
        to: u32,
        e: Element,
        s: Slice,
        of: Vec<N>,
        guards: Vec<B>,
        puts: bool,
        at: At,
    ) -> Option<N> {
        self.wide(b, None, vec![], at);
        if puts {
            self.store_of(b, Ins::PutField(to, Order::Volatile, e), s, of, at);
            self.wide(b, None, vec![], at);
            return None;
        }
        let n = self.load_of(b, Ins::GetField(to, Order::Volatile, e), s, of, guards, at);
        let barrier = self.wide(b, None, vec![], at);
        self.loads.insert(barrier, n);
        Some(n)
    }

    fn gives(&mut self, b: B, n: N, two: bool, at: At, depth: &mut usize) {
        self.is_operand(b, at.0, *depth, n);
        *depth += 1;
        if two {
            let none = self.constant(0);
            self.is_operand(b, at.0, *depth, none);
            *depth += 1;
        }
    }

    /// `of`: what the call was given behind the handle.
    #[allow(clippy::too_many_arguments)]
    fn by_handle(
        &mut self,
        jvm: &mut Jvm,
        mut b: B,
        found: ByHandle,
        of: &[N],
        at: At,
        before: usize,
        depth: &mut usize,
    ) -> Result<Option<B>, Stop> {
        let ByHandle { variable, kind, access, holds, drops } = found;
        let e = Element::of(&kind.to_string());
        if self.by_statements {
            let is_one = match access {
                Handled::One(access) => is_one_for_openj9(access),
                Handled::Set | Handled::Add => super::graph::has_exchange(jvm, kind),
            };
            // One whose value the site doesn't take is called by a method handle.
            if drops || !is_one {
                return Ok(None);
            }
        }
        let order = match access {
            Handled::One(Access::Get(_, order, false) | Access::Put(_, order, false)) => Some(order),
            _ => None,
        };
        let mut plain = order == Some(Order::Plain);
        // A volatile access that is the field's own.
        let mut own_volatile = false;
        let puts = !matches!(access, Handled::One(Access::Get(..)));
        // The field, or the array's kind, that a plain access is of.
        let slice = match variable {
            Variable::Field { of, at } => {
                let above = |c: &u32| jvm.classes[*c as usize].above;
                let has = |c: &u32| jvm.classes[*c as usize].fields.iter().any(|f| f.at as i64 == at);
                let Some(k) = std::iter::successors(Some(of), above).take_while(has).last() else { return Ok(None) };
                let f = jvm.classes[k as usize].fields.iter().find(|f| f.at as i64 == at).expect("just seen");
                if self.by_statements {
                    let is_volatile = f.flags & VOLATILE != 0;
                    own_volatile = is_volatile && order == Some(Order::Volatile);
                    plain &= !is_volatile;
                }
                Slice { place: Place::Field(k, f.at), fixed: f.flags & FINAL != 0, own: 0 }
            }
            Variable::Static { base, at } => {
                let to = (base + at) as u64;
                let all = jvm.classes.iter().filter(|c| c.statics_at != 0);
                let of = |c: &crate::jvm::Class| {
                    c.statics.iter().find(|f| c.statics_at + f.at as u64 == to).map(|f| f.flags & FINAL != 0)
                };
                let mut all = all.filter_map(|c| of(c).map(|f| (c.init, f)));
                let Some((Init::Done, fixed)) = all.next() else { return Ok(None) };
                plain &= !self.by_statements;
                Slice { place: Place::Static(to), fixed, own: 0 }
            }
            Variable::Array { .. } => {
                // The bytecode that loads one.
                let op = match kind {
                    'I' => 0x2e,
                    'J' => 0x2f,
                    'F' => 0x30,
                    'D' => 0x31,
                    'L' => 0x32,
                    'B' | 'Z' => 0x33,
                    'C' => 0x34,
                    _ => 0x35,
                };
                Slice { place: Place::Array(op), fixed: false, own: 0 }
            }
        };
        // The object, or the array and the number, and the values.
        let places = match variable {
            Variable::Field { .. } => 1,
            Variable::Static { .. } => 0,
            Variable::Array { .. } => 2,
        };
        let (place, values) = (of[..places].to_vec(), &of[places..]);
        let class = match variable {
            Variable::Field { of, .. } | Variable::Array { of, .. } => Some(of),
            Variable::Static { .. } => None,
        };
        // If one of these isn't so, the call throws.
        let mut checks = vec![];
        if places > 0 {
            checks.push((Check::NotNull, vec![place[0]]));
        }
        checks.extend(class.map(|c| (Check::Is(c), vec![place[0]])));
        if places > 1 {
            checks.push((Check::Index, place.clone()));
        }
        let holds = holds.filter(|h| puts && &*jvm.classes[*h as usize].name != "java/lang/Object");
        for v in values.iter().filter(|_| holds.is_some()) {
            checks.push(match (variable, holds) {
                (Variable::Array { .. }, _) => (Check::Takes, vec![place[0], *v]),
                (_, holds) => (Check::Is(holds.expect("just seen")), vec![*v]),
            });
        }
        let mut guards = vec![];
        for (check, of_check) in checks {
            b = self.check_or_throw(b, check, of_check, at, before, of.len() + 1);
            guards.push(b);
        }
        let two = e.wide() > 0;
        if let (true, Variable::Field { at: to, .. }) = (own_volatile, variable) {
            let mut all = place;
            all.extend(values);
            if let Some(n) = self.volatile(b, to as u32, e, slice, all, guards, puts, at) {
                self.gives(b, n, two, at, depth);
            }
            return Ok(Some(b));
        }
        if plain {
            let own = if let Variable::Field { .. } = variable { self.is_own(place[0]) } else { 0 };
            let slice = Slice { own, ..slice };
            // Java's arrays of boolean and of byte have the same instructions.
            let of_array = if e == Element::Truth { Element::Byte } else { e };
            let mut all = place;
            all.extend(values);
            match (variable, puts) {
                (Variable::Field { at: to, .. }, false) => {
                    let n = self.load_of(b, Ins::GetField(to as u32, Order::Plain, e), slice, all, guards, at);
                    self.gives(b, n, two, at, depth);
                }
                (Variable::Field { at: to, .. }, true) => {
                    self.store_of(b, Ins::PutField(to as u32, Order::Plain, e), slice, all, at)
                }
                (Variable::Static { base, at: to }, false) => {
                    let ins = Ins::GetStatic((base + to) as u64, Order::Plain, e);
                    let n = self.load_of(b, ins, slice, all, guards, at);
                    self.gives(b, n, two, at, depth);
                }
                (Variable::Static { base, at: to }, true) => {
                    self.store_of(b, Ins::PutStatic((base + to) as u64, Order::Plain, e), slice, all, at)
                }
                (Variable::Array { .. }, false) => {
                    let n = self.load_of(b, Ins::GetElement(of_array), slice, all, guards, at);
                    self.gives(b, n, two, at, depth);
                }
                (Variable::Array { .. }, true) => self.store_of(b, Ins::PutElement(of_array), slice, all, at),
            }
            return Ok(Some(b));
        }
        let (base, offset) = match variable {
            Variable::Field { at, .. } => (place[0], self.constant(at)),
            Variable::Static { base, at } => (self.constant(base), self.constant(at)),
            Variable::Array { first, shift, .. } => {
                let (none, by, first) = (self.constant(0), self.constant(shift), self.constant(first));
                let long = self.node(Op::Pure(Ins::Convert(Ty::Int, Ty::Long)), vec![place[1]], b, at);
                let shifted = self.node(Op::Pure(Ins::Do(Ty::Long, Do::Shl)), vec![long, none, by], b, at);
                let to = self.node(Op::Pure(Ins::Do(Ty::Long, Do::Add)), vec![shifted, none, first, none], b, at);
                (place[0], to)
            }
        };
        let from = *depth;
        match access {
            Handled::One(Access::Get(e, Order::Plain, false)) if self.by_statements => {
                let n = self.load_of(b, Ins::GetAt(e, Order::Plain), HEAP, vec![base, offset], vec![b], at);
                self.gives(b, n, two, at, depth);
            }
            Handled::One(access) => {
                let two = two && matches!(access, Access::Get(..) | Access::Swap(_, Swapping { tells: true, .. }));
                b = self.ordered(jvm, b, access, [base, offset], values, two, at, depth);
            }
            Handled::Set | Handled::Add => {
                let name = match (access, kind) {
                    (Handled::Add, 'I') => "getAndAddInt(Ljava/lang/Object;JI)I",
                    (Handled::Add, _) => "getAndAddLong(Ljava/lang/Object;JJ)J",
                    (_, 'I') => "getAndSetInt(Ljava/lang/Object;JI)I",
                    (_, 'J') => "getAndSetLong(Ljava/lang/Object;JJ)J",
                    _ => "getAndSetReference(Ljava/lang/Object;JLjava/lang/Object;)Ljava/lang/Object;",
                };
                let m = exchange(jvm, name, false).expect("it is one of them");
                let none = self.constant(0);
                let mut all = vec![none, base, offset, none];
                all.extend(values);
                b = self.exchanges(jvm, b, m, all, at, depth)?;
            }
        }
        if drops {
            *depth = from;
        }
        Ok(Some(b))
    }
}
