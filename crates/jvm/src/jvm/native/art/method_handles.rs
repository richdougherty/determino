//! Calls through a `MethodHandle` on Android: the runtime looks at the handle's kind, its type and the call's, and converts what
//! differs. Handles that change a call have Java code, which is given all arguments in an `EmulatedStackFrame`. The code for a
//! call of these types through a handle of this kind is made when the first is used.

use super::handles::{gives, is_wide, HANDLE as VAR_HANDLE, WRONG};
use crate::guest::{Bytes, Request, Stop};
use crate::jvm::link::{call, types, SPECIAL, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::invoke::type_shown;
use crate::jvm::slots::Slots;
use crate::jvm::{Element, If, Ins, Jvm, Ref, Tail, Trouble};
use crate::memory::Order;
use serde::{Deserialize, Serialize};
use Ins::*;

/// The kind of a handle with Java code of its own.
const TRANSFORMS: i64 = 5;
const NULL: &str = "java/lang/NullPointerException";
const METHOD_HANDLE: &str = "java/lang/invoke/MethodHandle";
const TYPE: &str = "java/lang/invoke/MethodType";
const OF_TYPE: &str = "Ljava/lang/invoke/MethodType;";
const FRAME: &str = "dalvik/system/EmulatedStackFrame";
const OF_FRAME: &str = "Ldalvik/system/EmulatedStackFrame;";
const OBJECTS: &str = "[Ljava/lang/Object;";

/// What a MethodType says: the class that it gives, then those it takes.
pub(crate) type Shapes = Vec<Vec<u32>>;

impl Jvm {
    /// What a call by a handle is linked to: it has the handle, the call's arguments and the call's type.
    pub(crate) fn call_by_handle(&mut self, name: &str) -> u32 {
        let made = format!("{METHOD_HANDLE}.{name} on Android");
        if let Some(m) = self.method_names.get(made.as_str()) {
            return *m;
        }
        let takes = types(&name[name.find('(').unwrap_or(0)..]).0;
        let count = 2 + takes.iter().map(|d| 1 + is_wide(d) as u32).sum::<u32>();
        let mut code = self.looks_at_handle(METHOD_HANDLE, name);
        code.add(&[Local(count as u16 - 1)]).add(&self.shape());
        code.add(&self.finds_way(if name.starts_with("invokeExact(") { Calls::Exactly } else { Calls::Adapted }));
        self.made(&made, count, count, code.end())
    }

    /// With the number of the call's type on the stack: goes on to the method for that and the handle in local 0.
    fn finds_way(&mut self, how: Calls) -> Vec<Ins> {
        let mut code = vec![Local(0), self.get(METHOD_HANDLE, "type", OF_TYPE)];
        code.extend(self.shape());
        code.extend([Local(0), self.get(METHOD_HANDLE, "handleKind", "I")]);
        code.extend([Local(0), self.get(METHOD_HANDLE, "artFieldOrMethod", "J"), Pop(1)]);
        code.extend([ByMethodHandle(how), Jump(Tail::Static)]);
        code
    }

    /// `invokeExactWithFrame`: the handle's Java code gives the arguments in a frame, and finds the result there.
    pub(super) fn call_with_frame(&mut self) -> Vec<Ins> {
        let mut code = vec![Local(1), self.get(FRAME, "type", OF_TYPE)];
        code.extend(self.shape());
        code.extend(self.finds_way(Calls::WithFrame));
        code
    }

    /// Throws if there is no handle.
    pub(super) fn looks_at_handle(&mut self, class: &str, name: &str) -> Code {
        let (class, name) = (class.replace('/', "."), name.split('(').next().unwrap_or(""));
        let gives = match name {
            "compareAndSet" => "boolean",
            n if n.starts_with("weak") => "boolean",
            n if n.starts_with("set") => "void",
            _ => "java.lang.Object",
        };
        let what = format!("'{gives} {class}.{name}(java.lang.Object[])'");
        let text = format!("Attempt to invoke virtual method {what} on a null object reference");
        let null = self.thrower("java/lang/NullPointerException", Some(text));
        let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Call(null)]);
        code.mark(0);
        code
    }

    /// Of a MethodType on the stack: its number among those with these classes.
    fn shape(&mut self) -> Vec<Ins> {
        let [gives, takes] = [("rtype", "Ljava/lang/Class;"), ("ptypes", "[Ljava/lang/Class;")];
        vec![Dup(1, 0), self.get(TYPE, gives.0, gives.1), Swap, self.get(TYPE, takes.0, takes.1), ShapeOf]
    }

    pub(crate) fn asks_shape(&self, slots: &Slots) -> Result<Request, Trouble> {
        let array = slots[slots.len() - 1];
        Ok(match self.whole(array)? {
            // References have four bytes each.
            Bytes::At { count, .. } if count > 0 => {
                Request::Peek(Bytes::At { from: array as u64 + self.first(Element::Reference), count: 4 * count })
            }
            _ => Request::Own,
        })
    }

    pub(crate) fn has_shape(&mut self, slots: &mut Slots, input: Vec<u8>) -> Result<(), Trouble> {
        let mut shape = vec![self.mirrored(slots[slots.len() - 2])?];
        let order = self.byte_order();
        for one in input.chunks_exact(4) {
            shape.push(self.mirrored(crate::memory::reference_of(order.number(one)))?);
        }
        let known = self.shapes.iter().position(|s| *s == shape);
        slots.truncate(slots.len() - 2);
        slots.push(known.unwrap_or(self.shapes.len()) as i64);
        if known.is_none() {
            self.shapes.push(shape);
        }
        Ok(())
    }

    /// The method for the handle whose types, kind and target are on the stack, in place of those.
    pub(crate) fn by_method_handle(&mut self, how: Calls, slots: &mut Slots) -> Result<(), Trouble> {
        let o = slots.split_off(slots.len() - 4);
        let name = format!("a call {o:?} {how:?} by a handle on Android");
        let m = match self.method_names.get(name.as_str()) {
            Some(m) => *m,
            None => {
                let shape = |n: i64| self.shapes[n as usize].clone();
                self.way(&name, Asked { how, site: shape(o[0]), of: shape(o[1]), kind: o[2], target: o[3] })?
            }
        };
        slots.push(m as i64);
        Ok(())
    }

    fn way(&mut self, name: &str, c: Asked) -> Result<u32, Trouble> {
        let d: Vec<String> = c.site.iter().map(|k| self.descriptor_by_class(*k)).collect();
        let with_frame = c.how == Calls::WithFrame;
        // The handle, the arguments and the call's own type come before these; or the handle and the frame.
        let first = if with_frame { 2 } else { 1 + d[1..].iter().map(|d| 1 + is_wide(d) as u16).sum::<u16>() };
        let takes = first as u32 + !with_frame as u32;
        let mut w = Way { code: Code::new(&[]), takes, next: takes as u16, marks: 0, type_of_call: first };
        if c.site != c.of && c.how != Calls::Adapted {
            return Ok(self.no_agreement(&c.of, &c.site));
        }
        if c.site != c.of && !self.fits_in_place(&c.site, &c.of) {
            self.by_adapter(&mut w, &d);
        } else if c.kind == TRANSFORMS {
            self.by_transform(&mut w, &c);
        } else {
            self.by_target(&mut w, &c, &d)?;
        }
        let code = w.code.end();
        Ok(self.made(name, w.takes, w.next as u32 + 2, code))
    }

    /// Whether the call's values are, as they are in registers, what the handle takes, and its result what the call wants.
    fn fits_in_place(&self, site: &[u32], of: &[u32]) -> bool {
        let fits = |from: u32, to: u32| {
            let [a, b] = [from, to].map(|c| self.descriptor_by_class(c));
            match (&*a, &*b) {
                _ if from == to => true,
                ("B", "S" | "I") | ("C" | "S", "I") => true,
                _ => a.len() > 1 && b.len() > 1 && self.is_a(from, to),
            }
        };
        let void = self.descriptor_by_class(site[0]) == "V";
        site.len() == of.len()
            && site[1..].iter().zip(&of[1..]).all(|(a, b)| fits(*a, *b))
            && (void || fits(of[0], site[0]))
    }

    /// The handle that `asType` gives for the call is called in its place: the last one of these is kept.
    fn by_adapter(&mut self, w: &mut Way, site: &[String]) {
        let own = Local(w.type_of_call);
        let cache = self.get(METHOD_HANDLE, "asTypeCache", "Ljava/lang/invoke/MethodHandle;");
        let of_type = self.get(METHOD_HANDLE, "type", OF_TYPE);
        let adapts =
            self.refer(call(VIRTUAL, METHOD_HANDLE, &format!("asType({OF_TYPE})Ljava/lang/invoke/MethodHandle;")));
        let (kept, has) = (w.local(), w.local());
        w.code.add(&[Local(0), cache, SetLocal(kept), Local(kept), If(self::If::Eq, label(0))]);
        w.code.add(&[Local(kept), of_type, SetLocal(has), Local(has)]).add(&self.shape());
        w.code.add(&[own]).add(&self.shape()).add(&[IfTwo(self::If::Eq, label(1))]).mark(0);
        w.code.add(&[Local(0), own, adapts, SetLocal(kept)]).mark(1).add(&[Local(kept)]);
        let mut from = 1;
        for d in &site[1..] {
            w.code.add(&[if is_wide(d) { LocalWide(from) } else { Local(from) }]);
            from += 1 + is_wide(d) as u16;
        }
        let exact = self.call_by_handle(&format!("invokeExact({}){}", site[1..].concat(), site[0]));
        w.code.add(&[own, Call(exact), gives(&site[0])]);
    }

    fn no_agreement(&mut self, wants: &[u32], is: &[u32]) -> u32 {
        let text = format!("Expected {} but was {}", self.type_told(wants), self.type_told(is));
        self.thrower(WRONG, Some(text))
    }

    fn type_told(&self, shape: &[u32]) -> String {
        let all: Vec<_> = shape.iter().map(|c| type_shown(&self.descriptor_by_class(*c))).collect();
        format!("({}){}", all[1..].join(", "), all[0])
    }

    /// The handle's own Java code, with all arguments in a frame.
    fn by_transform(&mut self, w: &mut Way, c: &Asked) {
        let transform = self.refer(call(SPECIAL, METHOD_HANDLE, &format!("transformInternal({OF_FRAME})V")));
        if c.how == Calls::WithFrame {
            // Simple: it gets this frame, and not another with the same in it.
            w.code.add(&[Local(0), Local(1), transform, Return]);
            return;
        }
        let of: Vec<String> = c.of.iter().map(|k| self.descriptor_by_class(*k)).collect();
        let (references, size) = places(&of);
        let (objects, bytes, frame) = (w.local(), w.local(), w.local());
        w.code.add(&[Const(references.0), self.refer(Ref::NewArray(OBJECTS.into())), SetLocal(objects)]);
        w.code.add(&[Const(references.1), self.refer(Ref::NewArray("[B".into())), SetLocal(bytes)]);
        let mut from = 1;
        for (i, d) in of.iter().enumerate().skip(1) {
            let value = [if is_wide(d) { LocalWide(from) } else { Local(from) }];
            self.stores(w, d, size[i], (objects, bytes), &value);
            from += 1 + is_wide(d) as u16;
        }
        w.code.add(&[self.refer(Ref::New(FRAME.into())), SetLocal(frame)]);
        let own = [Local(0), self.get(METHOD_HANDLE, "type", OF_TYPE)];
        let fields: [(_, _, &[Ins]); 3] = [
            ("type", OF_TYPE, &own),
            ("references", OBJECTS, &[Local(objects)]),
            ("stackFrame", "[B", &[Local(bytes)]),
        ];
        for (field, d, value) in fields {
            w.code.add(&[Local(frame)]).add(value).add(&[self.put(FRAME, field, d)]);
        }
        w.code.add(&[Local(0), Local(frame), transform]);
        if of[0] != "V" {
            self.loads(w, &of[0], size[0], frame);
        }
        self.returns(w, &of[0], c);
    }

    /// A method, a field or a VarHandle's access, with the arguments as they are.
    fn by_target(&mut self, w: &mut Way, c: &Asked, site: &[String]) -> Result<(), Trouble> {
        let of: Vec<String> = c.of.iter().map(|k| self.descriptor_by_class(*k)).collect();
        let places = places(site).1;
        let (mut from, mut arguments) = (1, vec![]);
        for (i, d) in site.iter().enumerate().skip(1) {
            let local = if c.how == Calls::WithFrame {
                let local = w.local();
                w.next += 1;
                self.loads(w, d, places[i], 1);
                w.code.add(&[if is_wide(d) { SetLocalWide(local) } else { SetLocal(local) }]);
                local
            } else {
                from
            };
            arguments.push(if is_wide(d) { LocalWide(local) } else { Local(local) });
            from += 1 + is_wide(d) as u16;
        }
        match c.kind {
            0..=4 => self.calls(w, c, &arguments)?,
            8..=11 => self.accesses(w, c, &of, &arguments)?,
            _ => {
                let (method, descriptor) = self.accessor(c.target, &of);
                let text = "Expected argument 1 to be a non-null VarHandle";
                let null = self.thrower(NULL, Some(text.into()));
                let m = self.access_by_handle(&format!("{}{method}{descriptor}", if c.kind == 7 { "=" } else { "" }));
                let over = w.mark();
                w.code.add(&[arguments[0], If(self::If::Ne, label(over)), Call(null)]).mark(over);
                w.code.add(&arguments).add(&[Call(m)]);
            }
        }
        if c.how == Calls::WithFrame && of[0] != "V" {
            let result = w.kept(&of[0]);
            let (objects, bytes) = (w.local(), w.local());
            let (o, b) = (self.get(FRAME, "references", OBJECTS), self.get(FRAME, "stackFrame", "[B"));
            w.code.add(&[Local(1), o, SetLocal(objects), Local(1), b, SetLocal(bytes)]);
            let value = [if is_wide(&of[0]) { LocalWide(result) } else { Local(result) }];
            self.stores(w, &of[0], places[0], (objects, bytes), &value);
            w.code.add(&value);
        }
        self.returns(w, &of[0], c);
        Ok(())
    }

    /// Simple: the method is known, so what it is called by is too.
    fn calls(&mut self, w: &mut Way, c: &Asked, arguments: &[Ins]) -> Result<(), Trouble> {
        let mut m = c.target as u32 - 1;
        let class = self.methods[m as usize].class;
        let short = self.methods[m as usize].name.split_once('.').map_or(String::new(), |n| n.1.to_string());
        let is_private = self.methods[m as usize].flags & 2 != 0;
        let is_interface = self.is_interface(class);
        if c.kind == 3 {
            w.code.add(&[Const(self.mirror(class)), InitClass]);
        }
        if matches!(c.kind, 0 | 2 | 4) {
            let null = self.thrower(NULL, Some("null receiver".into()));
            let over = w.mark();
            w.code.add(&[arguments[0], If(self::If::Ne, label(over)), Call(null)]).mark(over);
        }
        if matches!(c.kind, 0 | 4) {
            let is = w.mark();
            w.code.add(&[arguments[0], Dup(1, 0), InstanceOf(class), If(self::If::Ne, label(is))]);
            let wrong = self.wrong_receiver(class);
            w.code.add(&[Call(wrong)]).mark(is).add(&[Pop(1)]);
        }
        w.code.add(arguments);
        let by = match c.kind {
            3 => Call(m),
            2 if short.starts_with("<init>") && self.classes[class as usize].name.as_ref() == "java/lang/String" => {
                let descriptor = self.descriptor_of_method(m);
                self.factory(&descriptor)
            }
            1 => {
                if c.of[1] != class && !is_interface {
                    let above = self.classes[c.of[1] as usize].above;
                    m = above.and_then(|a| self.resolve_method(a, &short)).unwrap_or(m);
                }
                CallDirect(m)
            }
            0 | 4 if !is_private => {
                let selector = self.selector_of(m);
                if is_interface {
                    CallInterface(selector, m, class)
                } else {
                    CallVirtual(selector, m)
                }
            }
            _ => CallDirect(m),
        };
        w.code.add(&[by]);
        Ok(())
    }

    /// Of an object: throws that it isn't of this class.
    fn wrong_receiver(&mut self, class: u32) -> u32 {
        let name = format!("throw that a receiver is no {class} on Android");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        const WRONG: &str = "java/lang/IllegalArgumentException";
        let wants = format!("Expected receiver of type {}, but got ", type_shown(&self.descriptor_by_class(class)));
        let shown = self.refer(call(VIRTUAL, "java/lang/Class", "getTypeName()Ljava/lang/String;"));
        let concat = self.refer(call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;"));
        let init = self.refer(call(SPECIAL, WRONG, "<init>(Ljava/lang/String;)V"));
        let code = vec![self.refer(Ref::New(WRONG.into())), Dup(1, 0), self.refer(Ref::Text(wants)), Local(0), ClassOf];
        self.made(&name, 1, 1, [code, vec![shown, concat, init, Throw]].concat())
    }

    fn accesses(&mut self, w: &mut Way, c: &Asked, of: &[String], arguments: &[Ins]) -> Result<(), Trouble> {
        let class = self.mirrored(c.target >> 16)?;
        let (at, flags, d) = self.field_by_number(class, c.target);
        let (is_static, puts) = (flags & 8 != 0, matches!(c.kind, 9 | 11));
        let order = if flags & 0x40 != 0 { Order::Volatile } else { Order::Plain };
        let e = Element::of(&d);
        if is_static {
            w.code.add(&[Const(c.target >> 16), InitClass]);
        } else {
            let null = self.thrower(NULL, Some("Receiver is null".into()));
            let over = w.mark();
            w.code.add(&[arguments[0], If(self::If::Ne, label(over)), Call(null)]).mark(over);
        }
        w.code.add(arguments);
        let there = self.classes[class as usize].statics_at + at as u64;
        w.code.add(&[match (is_static, puts) {
            (true, true) => PutStatic(there, order, e),
            (true, false) => GetStatic(there, order, e),
            (false, true) => PutField(at, order, e),
            (false, false) => GetField(at, order, e),
        }]);
        debug_assert!(puts || of[0] == d);
        Ok(())
    }

    /// Of a VarHandle's method: its name, and the type without the handle.
    fn accessor(&self, target: i64, of: &[String]) -> (String, String) {
        let name = &self.methods[target as usize - 1].name;
        let name = name.strip_prefix(VAR_HANDLE).map_or(&**name, |n| &n[1..]);
        let name = name.split('(').next().unwrap_or("").to_string();
        (name, format!("({}){}", of[2..].concat(), of[0]))
    }

    /// Gives back the result of this type that is on the stack, if the call wants it.
    fn returns(&mut self, w: &mut Way, is: &str, c: &Asked) {
        let nobody = c.how == Calls::WithFrame || self.descriptor_by_class(c.site[0]) == "V";
        w.code.add(&[if nobody { Return } else { gives(is) }]);
    }

    /// Puts a value of this type into a frame's arrays.
    fn stores(&mut self, w: &mut Way, d: &str, at: i64, (objects, bytes): (u16, u16), value: &[Ins]) {
        if d.len() > 1 {
            w.code.add(&[Local(objects), Const(at)]).add(value).add(&[PutElement(Element::Reference)]);
            return;
        }
        let first = self.first(Element::Byte) as i64;
        w.code.add(&[Local(bytes), Const(first + at)]).add(value);
        // All but the two long ones have four bytes.
        w.code.add(if is_wide(d) { &[Pop(1)] } else { &[] }).add(&[PutAt(of_frame(d), Order::Plain)]);
    }

    fn loads(&mut self, w: &mut Way, d: &str, at: i64, frame: u16) {
        if d.len() > 1 {
            w.code.add(&[Local(frame), self.get(FRAME, "references", OBJECTS), Const(at)]);
            w.code.add(&[GetElement(Element::Reference)]);
            return;
        }
        let first = self.first(Element::Byte) as i64;
        w.code.add(&[Local(frame), self.get(FRAME, "stackFrame", "[B"), Const(first + at)]);
        w.code.add(&[GetAt(of_frame(d), Order::Plain)]).add(if is_wide(d) { &[Const(0)] } else { &[] });
    }

    /// `MethodHandleImpl.getMemberInternal`: the object that reflection has for the method or the field.
    pub(super) fn art_member_of_handle(&mut self, method: &str) -> Option<Vec<Ins>> {
        if method != "getMemberInternal()Ljava/lang/reflect/Member;" {
            return None;
        }
        let kind = self.get(METHOD_HANDLE, "handleKind", "I");
        let target = self.get(METHOD_HANDLE, "artFieldOrMethod", "J");
        Some(vec![
            Local(0),
            kind,
            Local(0),
            target,
            Pop(1),
            MemberOfHandle,
            Swap,
            GetElement(Element::Reference),
            ReturnValue,
        ])
    }

    /// In place of a handle's kind and target: the method that makes the objects of all of that class's, to be called, and
    /// which one it is, below it.
    pub(crate) fn member_of_handle(&mut self, kind: i64, target: i64) -> Result<(u32, i64), Trouble> {
        if kind >= 8 {
            let c = self.mirrored(target >> 16)?;
            let of_file = (target & 0xffff) as usize - 1;
            let before = self.fields_by_number(c).iter().position(|i| *i == of_file).unwrap_or(0);
            return Ok((self.art_fields(c, false), before as i64));
        }
        let m = &self.methods[target as usize - 1];
        let (c, short) = (m.class, m.name.split_once('.').map_or("", |n| n.1).to_string());
        let constructor = short.starts_with("<init>");
        let all = self.classes[c as usize].file.iter().flat_map(|f| f.methods.iter());
        let all = all.filter(|m| if constructor { m.name == "<init>" } else { !m.name.starts_with('<') });
        let at = all.map(|m| format!("{}{}", m.name, m.descriptor)).position(|n| n == short);
        let at = at.ok_or_else(|| Stop(format!("the method {short} of a handle on Android")))?;
        Ok((self.art_methods(c, constructor, false), at as i64))
    }
}

/// How a handle is called.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Calls {
    Exactly,
    /// By the handle that `asType` gives, if the types aren't near enough.
    Adapted,
    WithFrame,
}

struct Asked {
    how: Calls,
    site: Vec<u32>,
    of: Vec<u32>,
    kind: i64,
    target: i64,
}

struct Way {
    code: Code,
    takes: u32,
    next: u16,
    marks: u32,
    type_of_call: u16,
}

impl Way {
    fn local(&mut self) -> u16 {
        self.next += 1;
        self.next - 1
    }

    fn mark(&mut self) -> u32 {
        self.marks += 1;
        self.marks - 1
    }

    /// Puts what is on the stack into a new local.
    fn kept(&mut self, d: &str) -> u16 {
        let local = self.local();
        self.next += 1;
        self.code.add(&[if is_wide(d) { SetLocalWide(local) } else { SetLocal(local) }]);
        local
    }
}

fn of_frame(d: &str) -> Element {
    if d.len() == 1 && !is_wide(d) && d != "F" {
        Element::Int
    } else {
        Element::of(d)
    }
}

/// Of a frame of these types, the result's first: how many references and bytes it has, and where each is among those. The
/// result comes last.
fn places(of: &[String]) -> ((i64, i64), Vec<i64>) {
    let (mut references, mut size, mut all) = (0, 0, vec![0; of.len()]);
    for i in (1..of.len()).chain([0]) {
        if of[i].len() > 1 {
            all[i] = references;
            references += 1;
        } else {
            all[i] = size;
            size += if is_wide(&of[i]) { 8 } else { 4 };
        }
    }
    ((references, size), all)
}
