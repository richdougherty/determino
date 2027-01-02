//! `VarHandle` on Android: each of its accesses is the runtime's own, which looks at the handle, then at the types of the call,
//! and converts what differs. The code for a handle of these types is made when the first of that kind is used.

use crate::jvm::link::{call, class_in, types, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::invoke::type_shown;
use crate::jvm::native::reflect::{box_of, type_of, widens_to};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Narrow, Ref, Swapping, Tail, Trouble, Ty};
use crate::memory::{Order, Swaps};
use Ins::*;

pub(super) const HANDLE: &str = "java/lang/invoke/VarHandle";
const OF_FIELD: &str = "java/lang/invoke/FieldVarHandle";
/// Of a static one: a class below that.
const OF_STATIC: &str = "java/lang/invoke/StaticFieldVarHandle";
const OF_BYTES: &str = "java/lang/invoke/ByteArrayViewVarHandle";
const OF_BUFFER: &str = "java/lang/invoke/ByteBufferViewVarHandle";
pub(super) const WRONG: &str = "java/lang/invoke/WrongMethodTypeException";
const MIRROR: &str = "Ljava/lang/Class;";

/// The accesses in the order of Java's `AccessMode`, whose numbers are the bits of what a handle supports.
const MODES: [(&str, Does); 31] = [
    ("get", Does::Get(Order::Plain)),
    ("set", Does::Set(Order::Plain)),
    ("getVolatile", Does::Get(Order::Volatile)),
    ("setVolatile", Does::Set(Order::Volatile)),
    ("getAcquire", Does::Get(Order::AcquireRelease)),
    ("setRelease", Does::Set(Order::AcquireRelease)),
    // Simple: as a plain one, which the interpreter's is.
    ("getOpaque", Does::Get(Order::Plain)),
    ("setOpaque", Does::Set(Order::Plain)),
    ("compareAndSet", Does::Swap(Swapping::DID)),
    ("compareAndExchange", Does::Swap(Swapping { tells: true, order: Swaps::Volatile, weak: false })),
    ("compareAndExchangeAcquire", Does::Swap(Swapping { tells: true, order: Swaps::Acquire, weak: false })),
    ("compareAndExchangeRelease", Does::Swap(Swapping { tells: true, order: Swaps::Release, weak: false })),
    ("weakCompareAndSetPlain", Does::Swap(Swapping { tells: false, order: Swaps::Plain, weak: true })),
    ("weakCompareAndSet", Does::Swap(Swapping { tells: false, order: Swaps::Volatile, weak: true })),
    ("weakCompareAndSetAcquire", Does::Swap(Swapping { tells: false, order: Swaps::Acquire, weak: true })),
    ("weakCompareAndSetRelease", Does::Swap(Swapping { tells: false, order: Swaps::Release, weak: true })),
    ("getAndSet", Does::Update(None, Swaps::Volatile)),
    ("getAndSetAcquire", Does::Update(None, Swaps::Acquire)),
    ("getAndSetRelease", Does::Update(None, Swaps::Release)),
    ("getAndAdd", Does::Update(Some(Do::Add), Swaps::Volatile)),
    ("getAndAddAcquire", Does::Update(Some(Do::Add), Swaps::Acquire)),
    ("getAndAddRelease", Does::Update(Some(Do::Add), Swaps::Release)),
    ("getAndBitwiseOr", Does::Update(Some(Do::Or), Swaps::Volatile)),
    ("getAndBitwiseOrRelease", Does::Update(Some(Do::Or), Swaps::Release)),
    ("getAndBitwiseOrAcquire", Does::Update(Some(Do::Or), Swaps::Acquire)),
    ("getAndBitwiseAnd", Does::Update(Some(Do::And), Swaps::Volatile)),
    ("getAndBitwiseAndRelease", Does::Update(Some(Do::And), Swaps::Release)),
    ("getAndBitwiseAndAcquire", Does::Update(Some(Do::And), Swaps::Acquire)),
    ("getAndBitwiseXor", Does::Update(Some(Do::Xor), Swaps::Volatile)),
    ("getAndBitwiseXorRelease", Does::Update(Some(Do::Xor), Swaps::Release)),
    ("getAndBitwiseXorAcquire", Does::Update(Some(Do::Xor), Swaps::Acquire)),
];

#[derive(Clone, Copy)]
enum Does {
    Get(Order),
    Set(Order),
    Swap(Swapping),
    /// Nothing: what is given takes its place.
    Update(Option<Do>, Swaps),
}

pub(super) fn is_wide(d: &str) -> bool {
    matches!(d, "J" | "D")
}

pub(super) fn gives(d: &str) -> Ins {
    match d {
        "V" => Return,
        d if is_wide(d) => ReturnWide,
        _ => ReturnValue,
    }
}

impl Jvm {
    /// What a call of this name and type through a handle is linked to: it has the handle and the call's arguments, and goes
    /// on in the code for that handle.
    pub(crate) fn access_by_handle(&mut self, name: &str) -> u32 {
        let made = format!("{HANDLE}.{name} on Android");
        if let Some(m) = self.method_names.get(made.as_str()) {
            return *m;
        }
        let takes: u32 =
            1 + types(&name[name.find('(').unwrap_or(0)..]).0.iter().map(|d| 1 + is_wide(d) as u32).sum::<u32>();
        let mut code = self.looks_at_handle(HANDLE, name.trim_start_matches('='));
        code.add(&[Local(0), ClassOf]);
        for field in ["varType", "coordinateType0", "coordinateType1"] {
            code.add(&[Local(0), self.get(HANDLE, field, MIRROR)]);
        }
        code.add(&[Local(0), self.get(HANDLE, "accessModesBitMask", "I")]);
        // Its field, or whether its bytes are in the processor's own order.
        for (n, class) in (0..).zip([OF_FIELD, OF_BYTES, OF_BUFFER]) {
            code.add(&[Local(0), self.refer(Ref::InstanceOf(class.into())), If(self::If::Eq, label(n + 1)), Local(0)]);
            match class {
                OF_FIELD => code.add(&[self.get(class, "artField", "J"), Pop(1)]),
                _ => code.add(&[self.get(class, "nativeByteOrder", "Z")]),
            };
            code.add(&[Goto(label(9))]).mark(n + 1);
        }
        self.texts.push(name.into());
        code.add(&[Const(0)]).mark(9).add(&[ByHandle(self.texts.len() as u32 - 1), Jump(Tail::Static)]);
        self.made(&made, takes, takes, code.end())
    }

    /// The method for the handle whose class, types, support and place are on the stack, in place of those.
    pub(crate) fn by_handle(&mut self, call: u32, slots: &mut Slots) -> Result<(), Trouble> {
        let o = slots.split_off(slots.len() - 6);
        let name = self.texts[call as usize].to_string();
        let (mode, descriptor) = name.split_at(name.find('(').unwrap_or(0));
        // By a handle from `varHandleExactInvoker`.
        let (exact, mode) = (mode.starts_with('='), mode.trim_start_matches('='));
        let Some((number, (_, does))) = MODES.iter().enumerate().find(|m| m.1 .0 == mode) else {
            return Err(crate::guest::Stop(format!("the method {HANDLE}.{name}")).into());
        };
        if o[4] >> number & 1 == 0 {
            return Err(Trouble::Throw("java/lang/UnsupportedOperationException", None));
        }
        let of_class = |jvm: &Jvm, mirror: i64| (mirror != 0).then(|| jvm.mirrored(mirror)).transpose();
        let kind = of_class(self, o[0])?.expect("an object has a class");
        let all: Vec<u32> = [o[1], o[2], o[3]]
            .iter()
            .map(|m| of_class(self, *m))
            .collect::<Result<Vec<_>, _>>()?
            .into_iter()
            .flatten()
            .collect();
        let made = format!("{HANDLE}.{name} of {kind} {all:?} {} on Android", o[5]);
        if let Some(m) = self.method_names.get(made.as_str()) {
            slots.push(*m as i64);
            return Ok(());
        }
        let m = self.access_of(&made, (*does, exact), descriptor, kind, &all, o[5])?;
        slots.push(m as i64);
        Ok(())
    }

    /// `place`: of a field, its class's mirror and its number there, as `getArtField` gives them.
    fn access_of(
        &mut self,
        name: &str,
        (does, exact): (Does, bool),
        descriptor: &str,
        kind: u32,
        all: &[u32],
        place: i64,
    ) -> Result<u32, Trouble> {
        let (var, at) = all.split_first().expect("every handle has a type");
        let shown = |jvm: &Jvm, c: u32| jvm.descriptor_by_class(c);
        let d = shown(self, *var);
        let kind = self.classes[kind as usize].name.to_string();
        // What the access itself takes, with the class of each, and gives.
        let values = match does {
            Does::Get(_) => 0,
            Does::Set(_) | Does::Update(..) => 1,
            Does::Swap(_) => 2,
        };
        let wants: Vec<(String, u32)> =
            at.iter().chain(std::iter::repeat_n(var, values)).map(|c| (shown(self, *c), *c)).collect();
        let result = match does {
            Does::Set(_) => "V",
            Does::Swap(s) if !s.tells => "Z",
            _ => &d,
        };
        let (given, asked) = types(descriptor);
        let no = {
            let told = |of: &[&str], gives: &str| {
                let of: Vec<_> = of.iter().map(|d| type_shown(d)).collect();
                format!("({}){}", of.join(", "), type_shown(gives))
            };
            let wants: Vec<_> = wants.iter().map(|w| &*w.0).collect();
            let text = format!("Expected {} but was {}", told(&wants, result), told(&given, asked));
            self.thrower(WRONG, Some(text))
        };
        let arguments = 1 + given.iter().map(|d| 1 + is_wide(d) as u32).sum::<u32>();
        // Each of what is given, as it is wanted, in a local of its own.
        let (mut code, mut from, mut to, mut places) = (Code::new(&[]), 1, arguments as u16, vec![]);
        let same = given.iter().zip(&wants).all(|(a, b)| *a == b.0) && asked == result;
        let fits = given.len() == wants.len() && (same || !exact);
        for (given, (wanted, class)) in given.iter().zip(&wants).filter(|_| fits) {
            let Some(converted) = self.converted(given, wanted, Some(*class), from, no) else {
                return Ok(no);
            };
            code.add(&converted).add(&[if is_wide(wanted) { SetLocalWide(to) } else { SetLocal(to) }]);
            places.push(to);
            from += 1 + is_wide(given) as u16;
            to += 2;
        }
        let back = match (result, asked) {
            (_, "V") => Some(vec![]),
            // Nothing is given as nought.
            ("V", d) => Some(vec![if is_wide(d) { ConstWide(0) } else { Const(0) }]),
            (r, d) => {
                let load = if is_wide(r) { SetLocalWide(to) } else { SetLocal(to) };
                // It is a class that the caller has named.
                let class = d.len() > 1 && r != d && d != "Ljava/lang/Object;";
                let class = match class {
                    true => Some(self.class_of_mirror_of(d)?),
                    false => None,
                };
                self.converted(r, d, class, to, no).map(|c| [&[load][..], &c].concat())
            }
        };
        let Some(back) = back.filter(|_| fits) else {
            return Ok(no);
        };
        let e = Element::of(&d);
        let mut swapped = false;
        // The object, or none, and the place in it or the address.
        let here = match &*kind {
            OF_FIELD | OF_STATIC => {
                let class = self.mirrored(place >> 16)?;
                let (at, flags, _) = self.field_by_number(class, place);
                if flags & 8 != 0 {
                    vec![Const(self.classes[class as usize].statics_at as i64), Const(at as i64)]
                } else {
                    let text = "Attempt to access memory on a null object";
                    self.not_null(&mut code, places[0], text);
                    vec![Local(places[0]), Const(at as i64)]
                }
            }
            OF_BUFFER => {
                code.add(&[self.unmodelled("a handle for the bytes of a ByteBuffer on Android")]);
                vec![]
            }
            _ => {
                let text = "Attempt to access memory on a null object";
                self.not_null(&mut code, places[0], text);
                let is_bytes = kind == OF_BYTES;
                swapped = is_bytes && place == 0;
                let (array, index, first) = (places[0], places[1], if is_bytes { Element::Byte } else { e });
                let size = if is_bytes { 1 } else { e.size() as i64 };
                // The last byte has to be there too.
                let more = if is_bytes { e.size() as i64 - 1 } else { 0 };
                let outside = self.outside_of_array(is_bytes);
                code.add(&[Local(index), If(self::If::Lt, label(1)), Local(array), Length, Const(more)]);
                code.add(&[Do(Ty::Int, self::Do::Sub), Local(index), IfTwo(self::If::Gt, label(2))]).mark(1);
                code.add(&[Local(array), Local(index), Const(more), Call(outside)]).mark(2);
                if d.len() > 1 && !matches!(does, Does::Get(_)) {
                    let refuses = Ins::Objects(super::members::Refuses::Element);
                    code.add(&[Local(array), Local(places[places.len() - 1]), refuses]);
                }
                let plain = matches!(does, Does::Get(Order::Plain) | Does::Set(Order::Plain));
                if is_bytes && !plain {
                    code.add(&[self.unmodelled("more than a plain access by a handle for bytes on Android")]);
                }
                let first = self.first(first) as i64;
                let (mul, add) = (Do(Ty::Int, self::Do::Mul), Do(Ty::Int, self::Do::Add));
                vec![Local(array), Local(index), Const(size), mul, Const(first), add]
            }
        };
        let turns = |jvm: &Jvm| if swapped { jvm.turned(&d) } else { vec![] };
        let above = if is_wide(&d) { vec![Const(0)] } else { vec![] };
        let value = |n: usize| Local(places[places.len() - n]);
        code.add(&here);
        match does {
            Does::Get(order) => code.add(&[GetAt(e, order)]).add(&above).add(&turns(self)),
            Does::Set(order) => {
                if swapped {
                    let load = if is_wide(&d) { LocalWide(places[2]) } else { Local(places[2]) };
                    code.add(&[load]).add(&turns(self)).add(if is_wide(&d) { &[Pop(1)] } else { &[] });
                } else {
                    code.add(&[value(1)]);
                }
                code.add(&[PutAt(e, order)])
            }
            Does::Swap(s) => {
                code.add(&[value(2), value(1), SwapAt(e, s)]);
                code.add(if s.tells { &above } else { &[] })
            }
            // Simple: a loop around a compare-and-swap, where x86-64 has one instruction for some of them.
            Does::Update(what, order) => {
                let old = to + 2;
                code.add(&[Pop(2)]).mark(3).add(&here).add(&[GetAt(e, Order::Plain)]).add(&above);
                code.add(&[if is_wide(&d) { SetLocalWide(old) } else { SetLocal(old) }]);
                let load = |n| if is_wide(&d) { LocalWide(n) } else { Local(n) };
                code.add(&here).add(&[Local(old)]);
                match what {
                    None => code.add(&[value(1)]),
                    Some(what) => {
                        code.add(&[load(old), load(places[places.len() - 1]), Do(type_of(&d), what)]);
                        code.add(match &*d {
                            "B" => &[Narrow(self::Narrow::Byte)],
                            "C" => &[Narrow(self::Narrow::Char)],
                            "S" => &[Narrow(self::Narrow::Short)],
                            "J" | "D" => &[Pop(1)],
                            _ => &[],
                        })
                    }
                };
                code.add(&[SwapAt(e, Swapping { tells: false, order, weak: false }), If(self::If::Eq, label(3))]);
                code.add(&[load(old)])
            }
        };
        code.add(&back).add(&[gives(asked)]);
        let code = code.end();
        Ok(self.made(name, arguments, to as u32 + 4, code))
    }

    /// By what `getArtField` gives: where it is, its flags and its type.
    pub(super) fn field_by_number(&self, class: u32, number: i64) -> (u32, u16, String) {
        let k = &self.classes[class as usize];
        let member = k.file.as_ref().map(|f| f.fields[(number & 0xffff) as usize - 1].clone());
        let m = member.expect("the class of a field");
        let of = if m.flags & 8 != 0 { &k.statics } else { &k.fields };
        let at = of.iter().rfind(|f| f.name == m.name && f.descriptor == m.descriptor).map_or(0, |f| f.at);
        (at, m.flags, m.descriptor)
    }

    fn not_null(&mut self, code: &mut Code, local: u16, text: &str) {
        let null = self.thrower("java/lang/NullPointerException", Some(text.into()));
        code.add(&[Local(local), If(self::If::Ne, label(0)), Call(null)]).mark(0);
    }

    /// Of an array, an index and how many more bytes there have to be: throws that they aren't.
    fn outside_of_array(&mut self, is_bytes: bool) -> u32 {
        let name = if is_bytes { "throw: outside of these bytes" } else { "throw: outside of this array" };
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let class =
            if is_bytes { "java/lang/IndexOutOfBoundsException" } else { "java/lang/ArrayIndexOutOfBoundsException" };
        const BUILDER: &str = "java/lang/StringBuilder";
        let text = |d| call(VIRTUAL, BUILDER, d);
        let (adds, number) = (
            self.refer(text("append(Ljava/lang/String;)Ljava/lang/StringBuilder;")),
            self.refer(text("append(I)Ljava/lang/StringBuilder;")),
        );
        let all = self.refer(text("toString()Ljava/lang/String;"));
        let mut code =
            vec![self.refer(Ref::New(class.into())), Dup(1, 0), self.refer(Ref::New(BUILDER.into())), Dup(1, 0)];
        code.push(self.refer(call(SPECIAL, BUILDER, "<init>()V")));
        code.extend([self.refer(Ref::Text("length=".into())), adds, Local(0), Length]);
        code.extend([number, self.refer(Ref::Text("; index=".into())), adds, Local(1), number, all]);
        code.extend([self.refer(call(SPECIAL, class, "<init>(Ljava/lang/String;)V")), Throw]);
        self.made(name, 3, 3, code)
    }

    /// The value with its bytes the other way around. Those of a float are taken for a whole number.
    fn turned(&self, d: &str) -> Vec<Ins> {
        use crate::jvm::intrinsics::numbers::Calculation;
        let kind = match d {
            "C" => Calculation::ReverseBytesChar,
            "S" => Calculation::ReverseBytesShort,
            "I" | "F" => Calculation::ReverseBytesInt,
            _ => Calculation::ReverseBytesLong,
        };
        vec![Calculate(kind, false)]
    }

    pub(super) fn descriptor_by_class(&self, c: u32) -> String {
        let k = &self.classes[c as usize];
        match k.above.is_none() && k.file.is_none() && k.element.is_none() {
            true => crate::jvm::link::primitive_letter(&k.name).to_string(),
            false => crate::jvm::link::descriptor_of(&crate::jvm::loaders::plain(&k.name)),
        }
    }

    /// The class of a type that the call has; by its name, as the library's own are.
    fn class_of_mirror_of(&mut self, d: &str) -> Result<u32, Trouble> {
        let name = class_in(d);
        let found = self.class_names.get(name).copied();
        found.ok_or_else(|| crate::guest::Stop(format!("the class {d} of a call by a handle on Android")).into())
    }

    /// The value in this local, of one type, as another has it (`MethodType.asType`): the class is that of a wanted reference.
    /// `no`: throws that the types don't agree.
    pub(super) fn converted(
        &mut self,
        from: &str,
        to: &str,
        class: Option<u32>,
        local: u16,
        no: u32,
    ) -> Option<Vec<Ins>> {
        let load = if is_wide(from) { LocalWide(local) } else { Local(local) };
        Some(match (from.len() > 1, to.len() > 1) {
            (false, false) => {
                if !widens_to(to).contains(&from) {
                    return None;
                }
                let (a, b) = (type_of(from), type_of(to));
                if a == b {
                    vec![load]
                } else {
                    vec![load, Convert(a, b)]
                }
            }
            (true, true) => match class.filter(|_| from != to && from != "Ljava/lang/Void;") {
                Some(c) => vec![load, Cast(c)],
                None => vec![load],
            },
            (false, true) => {
                let of = box_of(from)?.0;
                let fits = class.is_none_or(|c| self.class_names.get(of).is_some_and(|b| self.is_a(*b, c)));
                let boxes = self.refer(call(STATICALLY, of, &format!("valueOf({from})L{of};")));
                fits.then(|| vec![load, boxes])?
            }
            (true, false) => {
                let is_numeric = to != "Z" && to != "C";
                let any = from == "Ljava/lang/Object;" || from == "Ljava/lang/Number;" && is_numeric;
                let of = widens_to(to).iter().filter(|d| {
                    any && (from == "Ljava/lang/Object;" || **d != "C")
                        || box_of(d).is_some_and(|b| class_in(from) == b.0)
                });
                let of: Vec<_> = of.copied().collect();
                if of.is_empty() {
                    return None;
                }
                self.unboxed_as(&of, (to, from), local, no)
            }
        })
    }

    /// The value of a box, which is for one of these.
    fn unboxed_as(&mut self, of: &[&str], (to, from): (&str, &str), local: u16, no: u32) -> Vec<Ins> {
        let name = format!("one of {of:?} as {to} from {from}, or {no}, on Android");
        let m = self.method_names.get(name.as_str()).copied().unwrap_or_else(|| {
            let null = format!("Expected to unbox a '{}' primitive type but was returned null", type_shown(from));
            let null = self.thrower("java/lang/NullPointerException", Some(null));
            // The real one names the two the wrong way around.
            let wrong = format!("{} cannot be cast to {}", type_shown(to), type_shown(from));
            let wrong = self.thrower("java/lang/ClassCastException", Some(wrong));
            let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Call(null)]);
            code.mark(0);
            for (i, d) in (1..).zip(of) {
                let (class, method) = box_of(d).expect("a primitive");
                code.add(&[Local(0), self.refer(Ref::InstanceOf(class.into())), If(self::If::Eq, label(i)), Local(0)]);
                code.add(&[self.refer(Ref::Cast(class.into())), self.refer(call(VIRTUAL, class, method))]);
                let (a, b) = (type_of(d), type_of(to));
                code.add(if a == b { vec![] } else { vec![Convert(a, b)] }.as_slice()).add(&[gives(to)]).mark(i);
            }
            let code = code.add(&[Call(wrong)]).end();
            self.made(&name, 1, 1, code)
        });
        vec![Local(local), Call(m)]
    }
}
