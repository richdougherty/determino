//! Fields and methods by reflection on Android, whose runtime does all of it itself: it looks at the object, at who asks and
//! at the values, each with words of its own. One piece of code is made for each member.

use crate::guest::Stop;
use crate::jvm::classfile::Member;
use crate::jvm::link::{call, class_in, types, INTERFACE, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::package;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::invoke::type_shown;
use crate::jvm::native::reflect::{box_of, type_of, widens_to};
use crate::jvm::{Do, Element, Handler, If, Ins, Jvm, Ref, Trouble, Ty};
use serde::{Deserialize, Serialize};
use Ins::*;

const ILLEGAL: &str = "java/lang/IllegalArgumentException";
const ACCESS: &str = "java/lang/IllegalAccessException";
const ACCESSIBLE: &str = "java/lang/reflect/AccessibleObject";
const WITHIN: &str = "java/lang/reflect/InvocationTargetException";
const PUBLIC: u16 = 1;
const PRIVATE: u16 = 2;
const PROTECTED: u16 = 4;
const STATIC: u16 = 8;
const FINAL: u16 = 0x10;
const INTERFACE_FLAG: u16 = 0x200;
const ABSTRACT: u16 = 0x400;

/// What is wanted of a member, with the letter of a type for those that are of one.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Wants {
    /// Of an object: its value, in an object or as it is.
    Gets,
    GetsAs(char),
    /// Of an object and a value: nothing.
    Sets,
    SetsAs(char),
    /// Of an object and an array of arguments: what it returns.
    Invokes,
    /// Of an array of arguments: the new object.
    Makes,
    /// Of a class itself: the new object, by the constructor that takes nothing, if there is one.
    News,
    /// Of a class itself: its constructor that takes nothing, on the object in local 0.
    Begins,
}

/// What may be wrong; each throws. The last two on the stack are the member's class as a Class and its number there.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Refuses {
    /// An object that isn't one of the member's class.
    Receiver,
    /// An object or null, who asks: goes on if it may see this field or method.
    Sight { field: bool },
    /// Who asks: goes on if it may see the class.
    SightOfClass,
    /// Who asks: goes on if it may see this constructor.
    SightOfConstructor,
    /// What a handler gave, which the method can't return.
    Result,
    /// A value that isn't for the field.
    Value,
    /// Nothing and nobody: whether it is a field that never changes is answered.
    Changes,
    /// An array of references and what is to be in it, and nothing below: goes on if it takes that.
    Element,
    /// An object and an argument that isn't for this parameter of its method, or no object and one of a constructor.
    Argument(u16),
}

/// A class as the runtime tells of it in most of its messages.
fn class_told(name: &str) -> String {
    format!("java.lang.Class<{}>", descriptor_told(name))
}

/// A class by its name here.
fn descriptor_told(name: &str) -> String {
    if name.starts_with('[') {
        type_shown(name)
    } else {
        crate::jvm::loaders::shown(name)
    }
}

/// The words before a member.
fn flags_told(flags: u16, field: bool) -> String {
    let words = [
        (PUBLIC, "public"),
        (PROTECTED, "protected"),
        (PRIVATE, "private"),
        (ABSTRACT, "abstract"),
        (STATIC, "static"),
        (FINAL, "final"),
        (0x80, "transient"),
        (0x40, "volatile"),
        (0x20, "synchronized"),
    ];
    // Two of them mean something else of a method.
    let told = words.iter().filter(|w| flags & w.0 != 0 && (field || ![0x80, 0x40].contains(&w.0)));
    told.map(|w| w.1).collect::<Vec<_>>().join(" ")
}

impl Jvm {
    /// Whether not even reflection changes this field: `Field.isUnmodifiable` as of Android 17, for a program that
    /// doesn't say which version it is made for.
    fn never_changes(&self, c: u32, f: &Member) -> bool {
        const BOXES: [&str; 8] = ["Boolean", "Byte", "Character", "Short", "Integer", "Float", "Long", "Double"];
        if f.flags & FINAL == 0 {
            return false;
        }
        if f.flags & STATIC != 0 {
            return true;
        }
        let class = &self.classes[c as usize];
        if self.loader_of(c) == 0 {
            let name = &*class.name;
            let of_updaters = name
                .strip_prefix("java/util/concurrent/atomic/Atomic")
                .is_some_and(|n| n.ends_with("FieldUpdaterImpl") || n == "LongFieldUpdater$CASUpdater");
            let kept = name.strip_prefix("java/lang/").is_some_and(|n| BOXES.contains(&n) || n.starts_with("invoke/"));
            if kept || of_updaters || ["jdk/internal/misc/Unsafe", "sun/misc/Unsafe"].contains(&name) {
                return true;
            }
        }
        class.above.is_some_and(|p| &*self.classes[p as usize].name == "java/lang/Record")
    }
}

impl Refuses {
    pub(crate) fn done(self, jvm: &Jvm, slots: &mut crate::jvm::slots::Slots) -> Result<(), Trouble> {
        if self == Refuses::Element {
            let o = slots.split_off(slots.len() - 2);
            return match jvm.takes(o[0], o[1])? {
                true => Ok(()),
                false => Err(jvm.flavour.no_store(jvm.not_stored(o[1], o[0])?)),
            };
        }
        let n = match self {
            Refuses::Sight { .. } | Refuses::Argument(_) => 4,
            Refuses::Changes => 2,
            _ => 3,
        };
        let o = slots.split_off(slots.len() - n);
        let (c, slot) = (jvm.mirrored(o[n - 2])?, o[n - 1] as usize);
        let of = &jvm.classes[c as usize];
        let class = descriptor_told(&of.name);
        let told = |o: i64| -> Result<String, Trouble> {
            if o == 0 {
                return Ok("null".into());
            }
            let name = descriptor_told(&jvm.class_of(o)?.name);
            Ok(match jvm.mirrored(o) {
                Ok(c) if name == "java.lang.Class" => {
                    format!("{name}<{}>", descriptor_told(&jvm.classes[c as usize].name))
                }
                _ => name,
            })
        };
        let file = of.file.as_ref().ok_or_else(|| Stop("a member by reflection that no class file has".into()))?;
        // The class that has the method which a call on this object ends in.
        let whose = |o: i64, m: &Member| -> Result<u32, Trouble> {
            if o == 0 || m.flags & (STATIC | PRIVATE) != 0 || m.name == "<init>" {
                return Ok(c);
            }
            let selector = jvm.selectors.get(format!("{}{}", m.name, m.descriptor).as_str());
            selector.map_or(Ok(c), |s| Ok(jvm.methods[jvm.virtual_method(o, *s)? as usize].class))
        };
        let says = match self {
            Refuses::Element => unreachable!("done above"),
            Refuses::Changes => {
                slots.push(jvm.never_changes(c, &file.fields[slot]) as i64);
                return Ok(());
            }
            Refuses::Receiver => format!("Expected receiver of type {class}, but got {}", told(o[0])?),
            Refuses::SightOfClass => {
                let asks = &jvm.classes[jvm.mirrored(o[0])? as usize].name;
                if of.flags & PUBLIC != 0 || package(asks) == package(&of.name) {
                    return Ok(());
                }
                let text = format!("{} is not accessible from {}", class_told(&of.name), class_told(asks));
                return Err(Trouble::Throw(ACCESS, Some(text)));
            }
            Refuses::Sight { field } => {
                let m = if field { &file.fields[slot] } else { &file.methods[slot] };
                let asks = jvm.mirrored(o[1])?;
                let by = &jvm.classes[asks as usize].name;
                let near = package(by) == package(&of.name);
                let sees = match m.flags {
                    _ if asks == c => true,
                    f if f & PUBLIC != 0 => true,
                    f if f & PRIVATE != 0 => false,
                    f if f & PROTECTED != 0 && !near => {
                        let of_its = o[0] == 0 || jvm.is_a(jvm.object(o[0])?.class, asks);
                        of_its && jvm.is_a(asks, c)
                    }
                    _ => near,
                };
                if sees {
                    return Ok(());
                }
                let told = if field {
                    format!("field {} {class}.{}", type_shown(&m.descriptor), m.name)
                } else {
                    format!("method {}", jvm.external(whose(o[0], m)?, &format!("{}{}", m.name, m.descriptor)))
                };
                let whole = if field { c } else { whose(o[0], m)? };
                let (by, flags, whole) =
                    (class_told(by), flags_told(m.flags, field), &jvm.classes[whole as usize].name);
                let text = format!("Class {by} cannot access {flags} {told} of class {}", class_told(whole));
                return Err(Trouble::Throw(ACCESS, Some(text)));
            }
            Refuses::Result => {
                let m = &file.methods[slot];
                let d = types(&m.descriptor).1;
                let gives = type_shown(d);
                let (null, cast) = ("java/lang/NullPointerException", "java/lang/ClassCastException");
                let text = match (o[0], box_of(d)) {
                    (0, _) => format!("Expected to unbox a '{gives}' primitive type but was returned null"),
                    (o, Some(_)) => {
                        let of = &jvm.class_of(o)?.name;
                        let letters = ["Z", "B", "C", "S", "I", "J", "F", "D"];
                        match letters.iter().find(|d| box_of(d).is_some_and(|b| b.0 == &**of)) {
                            Some(from) => format!("Couldn't convert result of type {} to {gives}", type_shown(from)),
                            None => {
                                let says = format!("result has type {gives}, got {}", descriptor_told(of));
                                return Err(Trouble::Throw(ILLEGAL, Some(says)));
                            }
                        }
                    }
                    (o, None) => format!("Couldn't convert result of type {} to {gives}", told(o)?),
                };
                return Err(Trouble::Throw(if o[0] == 0 { null } else { cast }, Some(text)));
            }
            Refuses::SightOfConstructor => {
                let (m, asks) = (&file.methods[slot], jvm.mirrored(o[0])?);
                let by = &jvm.classes[asks as usize].name;
                let near = package(by) == package(&of.name);
                if m.flags & PRIVATE == 0 && (near || m.flags & PROTECTED != 0 && jvm.is_a(asks, c)) || asks == c {
                    return Ok(());
                }
                let of = jvm.external(c, &format!("{}{}", m.name, m.descriptor));
                return Err(Trouble::Throw(ACCESS, Some(format!("{of} is not accessible from {}", class_told(by)))));
            }
            Refuses::Value => {
                let f = &file.fields[slot];
                let primitive = f.descriptor.len() == 1 && o[0] != 0;
                format!(
                    "field {class}.{} has type {}, got {}",
                    f.name,
                    type_shown(&f.descriptor),
                    if primitive { descriptor_told(&jvm.class_of(o[0])?.name) } else { told(o[0])? }
                )
            }
            Refuses::Argument(i) => {
                let m = &file.methods[slot];
                let class = descriptor_told(&jvm.classes[whose(o[0], m)? as usize].name);
                let takes = type_shown(types(&m.descriptor).0[i as usize]);
                format!("method {class}.{} argument {} has type {takes}, got {}", m.name, i + 1, told(o[1])?)
            }
        };
        Err(Trouble::Throw(ILLEGAL, Some(says)))
    }
}

impl Jvm {
    /// The field or the method in local 0, as its class and its number there.
    fn asks_of(&mut self, of: &str, slot: &str) -> [Ins; 4] {
        [Local(0), self.get(of, "declaringClass", "Ljava/lang/Class;"), Local(0), self.get(of, slot, "I")]
    }

    pub(super) fn art_field_method(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (name, descriptor) = method.split_once('(')?;
        let asks = self.asks_of("java/lang/reflect/Field", "artFieldIndex");
        let wide = |d: &str| matches!(d, "J" | "D");
        // What is called has the same arguments as this.
        let code = match name {
            "get" => vec![Local(0), Local(1), Wanted(Wants::Gets), ReturnValue],
            "set" => vec![Local(0), Local(1), Local(2), Wanted(Wants::Sets), Return],
            "isUnmodifiable0" => return Some([&asks[..], &[Ins::Objects(Refuses::Changes), ReturnValue]].concat()),
            "getArtField" => {
                // Simple: a number that only stands for it, the address of its class's object above the place there.
                let slot = self.get("java/lang/reflect/Field", "artFieldIndex", "I");
                let class = self.get("java/lang/reflect/Field", "declaringClass", "Ljava/lang/Class;");
                let (mul, add) = (Do(Ty::Long, self::Do::Mul), Do(Ty::Long, self::Do::Add));
                let mut code = vec![Local(0), class, Const(0), ConstWide(1 << 16), mul];
                code.extend([Local(0), slot, Const(1), Do(Ty::Int, self::Do::Add), Const(0), add, ReturnWide]);
                return Some(code);
            }
            _ if descriptor.starts_with("Ljava/lang/Object;)") && name.starts_with("get") => {
                let d = &descriptor["Ljava/lang/Object;)".len()..];
                let gives = if wide(d) { ReturnWide } else { ReturnValue };
                vec![Local(0), Local(1), Wanted(Wants::GetsAs(d.chars().next()?)), gives]
            }
            _ if descriptor.starts_with("Ljava/lang/Object;")
                && descriptor.ends_with(")V")
                && name.starts_with("set") =>
            {
                let d = descriptor.strip_prefix("Ljava/lang/Object;")?.strip_suffix(")V")?;
                let value = if wide(d) { LocalWide(2) } else { Local(2) };
                vec![Local(0), Local(1), value, Wanted(Wants::SetsAs(d.chars().next()?)), Return]
            }
            _ => return None,
        };
        // Before the last but one: which member.
        let at = code.len() - 2;
        Some([&code[..at], &asks, &code[at..]].concat())
    }

    pub(super) fn art_invokes(&mut self, makes: bool) -> Vec<Ins> {
        let asks = self.asks_of("java/lang/reflect/Executable", "dexMethodIndex");
        let code = [Local(0), Local(1), Local(2)];
        let wants = if makes { Wants::Makes } else { Wants::Invokes };
        [&code[..3 - makes as usize], &asks, &[Wanted(wants), ReturnValue]].concat()
    }

    /// The method that does it for this member: of the Field or the Method itself, and what else there is.
    pub(crate) fn wanted(&mut self, c: u32, slot: u32, wants: Wants) -> Result<u32, Stop> {
        let name = format!("{wants:?} by reflection, {slot} of {}", self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Ok(*m);
        }
        match wants {
            Wants::Invokes => self.invokes_on_android(name, c, slot),
            Wants::Makes => self.makes_on_android(name, c, slot),
            Wants::News => Ok(self.news_on_android(name, c)),
            Wants::Begins => {
                let class = self.classes[c as usize].name.to_string();
                let init = self.refer(call(SPECIAL, &class, "<init>()V"));
                Ok(self.made(&name, 1, 1, vec![Local(0), init, Return]))
            }
            _ => self.field_on_android(name, c, slot, wants),
        }
    }

    /// Unless `setAccessible` was called on the member in local 0: goes on if its caller may see it.
    fn unless_accessible(&mut self, code: &mut Code, mark: u32, checks: &[Ins]) {
        let of = self.get(ACCESSIBLE, "override", "Z");
        code.add(&[Local(0), of, If(self::If::Ne, label(mark))]).add(checks).mark(mark);
    }

    /// The object in local 1 is one of this class.
    fn is_receiver(&mut self, code: &mut Code, class: &str, slot: u32) {
        let none = Call(self.thrower("java/lang/NullPointerException", Some("null receiver".into())));
        let (is, mirror) = (self.refer(Ref::InstanceOf(class.into())), self.refer(Ref::Mirror(class.into())));
        code.add(&[Local(1), If(self::If::Ne, label(90)), none]).mark(90);
        code.add(&[Local(1), is, If(self::If::Ne, label(91)), Local(1), mirror, Const(slot as i64)]);
        code.add(&[Ins::Objects(Refuses::Receiver)]).mark(91);
    }

    fn field_on_android(&mut self, name: String, c: u32, slot: u32, wants: Wants) -> Result<u32, Stop> {
        let (class, file) = (self.classes[c as usize].name.to_string(), self.classes[c as usize].file.clone());
        let Some(f) = file.as_ref().and_then(|f| f.fields.get(slot as usize)) else {
            return crate::guest::stop("a field by reflection that no class file has");
        };
        let d = self.types_seen(c, &f.descriptor);
        let (is_static, primitive) = (f.flags & STATIC != 0, box_of(&d));
        let mirror = self.refer(Ref::Mirror(class.clone()));
        let asks = [mirror, Const(slot as i64)];
        let sets = matches!(wants, Wants::Sets | Wants::SetsAs(_));
        let told = format!("{}.{}", descriptor_told(&class), f.name);
        // With its type.
        let whole = format!("{} {told}", type_shown(&f.descriptor));
        let mut code = Code::new(&[]);
        if is_static {
            code.add(&[mirror, InitClass]);
        } else {
            self.is_receiver(&mut code, &class, slot);
        }
        let object: &[Ins] = if is_static { &[] } else { &[Local(1)] };
        let flags = flags_told(f.flags, true);
        let never = format!("Cannot set {flags} field {whole} of class {}", class_told(&class));
        if sets && self.never_changes(c, f) {
            // Whatever it is set to, and whoever may see it.
            code.add(&[Call(self.thrower(ACCESS, Some(never.clone())))]);
        }
        // May who asks see it, and change it?
        let mut sight = vec![];
        if sets && f.flags & FINAL != 0 {
            sight.push(Call(self.thrower(ACCESS, Some(never))));
        } else if f.flags & PUBLIC == 0 {
            sight.extend([if is_static { mirror } else { Local(1) }, Const(0), CallerAt]);
            sight.extend(asks);
            sight.push(Ins::Objects(Refuses::Sight { field: true }));
        }
        let wide = |d: &str| matches!(d, "J" | "D");
        let no_primitive = Call(self.thrower(ILLEGAL, Some(format!("Not a primitive field: {whole}"))));
        let between = |from: &str, to: &str| {
            format!("Invalid primitive conversion from {} to {}", type_shown(from), type_shown(to))
        };
        match wants {
            Wants::Gets | Wants::GetsAs(_) => {
                self.unless_accessible(&mut code, 0, &sight);
                let get = self.field_of(if is_static { 0xb2 } else { 0xb4 }, &class, &f.name, &d);
                match (wants, primitive) {
                    (Wants::Gets, Some((holder, _))) => {
                        let put_in = self.refer(call(STATICALLY, holder, &format!("valueOf({d})L{holder};")));
                        code.add(object).add(&[get, put_in, ReturnValue]);
                    }
                    (Wants::Gets, None) => drop(code.add(object).add(&[get, ReturnValue])),
                    (_, None) => drop(code.add(&[no_primitive])),
                    (Wants::GetsAs(to), _) => {
                        let to = to.to_string();
                        if widens_to(&to).contains(&&*d) {
                            code.add(object).add(&[get]);
                            if type_of(&d) != type_of(&to) {
                                code.add(&[Convert(type_of(&d), type_of(&to))]);
                            }
                            code.add(&[if wide(&to) { ReturnWide } else { ReturnValue }]);
                        } else {
                            code.add(&[Call(self.thrower(ILLEGAL, Some(between(&d, &to))))]);
                        }
                    }
                    _ => unreachable!("one that gets"),
                }
            }
            Wants::SetsAs(from) => {
                let from = from.to_string();
                let put = self.field_of(if is_static { 0xb3 } else { 0xb5 }, &class, &f.name, &d);
                if primitive.is_none() {
                    code.add(&[no_primitive]);
                } else if !widens_to(&d).contains(&&*from) {
                    code.add(&[Call(self.thrower(ILLEGAL, Some(between(&from, &d))))]);
                } else {
                    self.unless_accessible(&mut code, 0, &sight);
                    code.add(object).add(&[if wide(&from) { LocalWide(2) } else { Local(2) }]);
                    if type_of(&from) != type_of(&d) {
                        code.add(&[Convert(type_of(&from), type_of(&d))]);
                    }
                    code.add(&[put, Return]);
                }
            }
            _ => {
                let put = self.field_of(if is_static { 0xb3 } else { 0xb5 }, &class, &f.name, &d);
                let refused = [&[Local(2)][..], &asks, &[Ins::Objects(Refuses::Value)]].concat();
                if primitive.is_none() {
                    let is = self.refer(Ref::InstanceOf(class_in(&d).into()));
                    code.add(&[Local(2), If(self::If::Eq, label(1)), Local(2), is, If(self::If::Ne, label(1))]);
                    code.add(&refused).mark(1);
                    self.unless_accessible(&mut code, 0, &sight);
                    code.add(object).add(&[Local(2), put, Return]);
                } else {
                    code.add(&[Local(2), If(self::If::Eq, label(2))]);
                    for (i, from) in (0u32..).zip(["Z", "B", "C", "S", "I", "J", "F", "D"]) {
                        let (holder, out) = box_of(from).expect("a primitive");
                        let is = self.refer(Ref::InstanceOf(holder.into()));
                        code.add(&[Local(2), is, If(self::If::Eq, label(10 + i))]);
                        if widens_to(&d).contains(&from) {
                            self.unless_accessible(&mut code, 20 + i, &sight);
                            code.add(object).add(&[Local(2), self.refer(call(VIRTUAL, holder, out))]);
                            if type_of(from) != type_of(&d) {
                                code.add(&[Convert(type_of(from), type_of(&d))]);
                            }
                            code.add(&[put, Return]);
                        } else {
                            code.add(&[Call(self.thrower(ILLEGAL, Some(between(from, &d))))]);
                        }
                        code.mark(10 + i);
                    }
                    code.mark(2).add(&refused);
                }
            }
        }
        let arguments = match wants {
            Wants::Sets => 3,
            Wants::SetsAs(from) => 3 + wide(&from.to_string()) as u32,
            _ => 2,
        };
        Ok(self.made(&name, arguments, 4, code.end()))
    }

    /// Puts the arguments in the array in this local on the stack, each as its parameter has it. Uses the local after that.
    fn lays_out(&mut self, code: &mut Code, object: Ins, all: u16, takes: &[&str], asks: &[Ins]) {
        for (i, d) in (0u32..).zip(takes) {
            let (one, done) = (all + 1, label(1000 + 20 * i));
            let refused = [&[object, Local(one)][..], asks, &[Ins::Objects(Refuses::Argument(i as u16))]].concat();
            code.add(&[Local(all), Const(i as i64), GetElement(Element::Reference), SetLocal(one)]);
            if box_of(d).is_none() {
                let is = self.refer(Ref::InstanceOf(class_in(d).into()));
                code.add(&[Local(one), If(self::If::Eq, done), Local(one), is, If(self::If::Ne, done)]);
                code.add(&refused).mark(1000 + 20 * i).add(&[Local(one)]);
                continue;
            }
            for (n, from) in (1u32..).zip(widens_to(d)) {
                let (holder, out) = box_of(from).expect("a primitive");
                let (is, next) = (self.refer(Ref::InstanceOf(holder.into())), 1000 + 20 * i + n);
                code.add(&[Local(one), is, If(self::If::Eq, label(next)), Local(one)]);
                code.add(&[self.refer(call(VIRTUAL, holder, out))]);
                if type_of(from) != type_of(d) {
                    code.add(&[Convert(type_of(from), type_of(d))]);
                }
                code.add(&[Goto(done)]).mark(next);
            }
            code.add(&refused).mark(1000 + 20 * i);
        }
    }

    /// The array in this local has so many.
    fn counts_arguments(&mut self, code: &mut Code, all: u16, count: usize) {
        const TEXT: &str = "java/lang/String";
        let given = all + 1;
        let (of, concat) = (
            self.refer(call(STATICALLY, TEXT, "valueOf(I)Ljava/lang/String;")),
            self.refer(call(VIRTUAL, TEXT, "concat(Ljava/lang/String;)Ljava/lang/String;")),
        );
        let begins = self.refer(Ref::Text(format!("Wrong number of arguments; expected {count}, got ")));
        code.add(&[Const(0), SetLocal(given), Local(all), If(self::If::Eq, label(92)), Local(all), Length]);
        code.add(&[SetLocal(given)]).mark(92).add(&[Local(given), Const(count as i64), IfTwo(self::If::Eq, label(93))]);
        code.add(&[self.refer(Ref::New(ILLEGAL.into())), Dup(1, 0), begins, Local(given), of, concat]);
        code.add(&[self.refer(call(SPECIAL, ILLEGAL, "<init>(Ljava/lang/String;)V")), Throw]).mark(93);
    }

    /// What the instructions between these throw comes within another.
    fn wraps(&mut self, name: &str, arguments: u32, mut code: Code, (from, to): (u32, u32)) -> u32 {
        let (at, local) = (code.len(), arguments as u16);
        code.add(&[SetLocal(local), self.refer(Ref::New(WITHIN.into())), Dup(1, 0), Local(local)]);
        code.add(&[self.refer(call(SPECIAL, WITHIN, "<init>(Ljava/lang/Throwable;)V")), Throw]);
        let m = self.made(name, arguments, arguments + 1, code.end());
        self.methods[m as usize].handlers.push(Handler { from, to, at, class: None });
        m
    }

    fn invokes_on_android(&mut self, name: String, c: u32, slot: u32) -> Result<u32, Stop> {
        let k = &self.classes[c as usize];
        let (class, is_interface) = (k.name.to_string(), k.flags & INTERFACE_FLAG != 0);
        let Some(m) = k.file.as_ref().and_then(|f| f.methods.get(slot as usize)).cloned() else {
            return crate::guest::stop("a method by reflection that no class file has");
        };
        let (target, seen) = (format!("{}{}", m.name, m.descriptor), self.types_seen(c, &m.descriptor));
        let (takes, gives) = types(&seen);
        let (is_static, mirror) = (m.flags & STATIC != 0, self.refer(Ref::Mirror(class.clone())));
        let asks = [mirror, Const(slot as i64)];
        let mut code = Code::new(&[mirror, InitClass]);
        if !is_static {
            self.is_receiver(&mut code, &class, slot);
        }
        self.counts_arguments(&mut code, 2, takes.len());
        if m.flags & PUBLIC == 0 {
            let of = [if is_static { Const(0) } else { Local(1) }, Const(0), CallerAt];
            let sight = [&of[..], &asks, &[Ins::Objects(Refuses::Sight { field: false })]].concat();
            self.unless_accessible(&mut code, 0, &sight);
        }
        let how = match m.flags {
            f if f & STATIC != 0 => STATICALLY,
            f if f & PRIVATE != 0 => SPECIAL,
            _ if is_interface => INTERFACE,
            _ => VIRTUAL,
        };
        const TAKES_ANY: [&str; 2] = ["java/lang/invoke/MethodHandle", "java/lang/invoke/VarHandle"];
        // The method itself, and not what a call of it is linked to.
        let itself = TAKES_ANY.contains(&&*class) && self.takes_any(c, &target);
        let itself = self.resolve_method(c, &target).filter(|_| itself);
        code.add(if is_static { &[] } else { &[Local(1)] });
        self.lays_out(&mut code, if is_static { Const(0) } else { Local(1) }, 2, &takes, &asks);
        let from = code.len();
        code.add(&[itself.map_or_else(|| self.refer(call(how, &class, &target)), CallDirect)]);
        let to = code.len();
        match box_of(gives) {
            Some((holder, _)) => {
                code.add(&[self.refer(call(STATICALLY, holder, &format!("valueOf({gives})L{holder};")))]);
            }
            None if gives == "V" => drop(code.add(&[Const(0)])),
            None => {}
        }
        code.add(&[ReturnValue]);
        Ok(self.wraps(&name, 3, code, (from, to)))
    }

    fn news_on_android(&mut self, name: String, c: u32) -> u32 {
        const CANNOT: &str = "java/lang/InstantiationException";
        let k = &self.classes[c as usize];
        let (class, flags, file) = (k.name.to_string(), k.flags, k.file.clone());
        let told = class_told(&class);
        let file = file.filter(|_| flags & (ABSTRACT | INTERFACE_FLAG) == 0);
        let Some(file) = file else {
            let throws = Call(self.thrower(CANNOT, Some(format!("{told} cannot be instantiated"))));
            return self.made(&name, 0, 0, vec![throws]);
        };
        let mirror = self.refer(Ref::Mirror(class.clone()));
        let mut code = Code::new(&[]);
        if flags & PUBLIC == 0 {
            code.add(&[Const(0), CallerAt, mirror, Const(0), Ins::Objects(Refuses::SightOfClass)]);
        }
        let Some(slot) = file.methods.iter().position(|m| m.name == "<init>" && m.descriptor == "()V") else {
            code.add(&[Call(self.thrower(CANNOT, Some(format!("{told} has no zero argument constructor"))))]);
            return self.made(&name, 0, 0, code.end());
        };
        if class == "java/lang/String" {
            code.add(&[self.factory("()V"), ReturnValue]);
            return self.made(&name, 0, 0, code.end());
        }
        code.add(&[self.refer(Ref::New(class.clone())), SetLocal(0)]);
        if file.methods[slot].flags & PUBLIC == 0 {
            code.add(&[Const(0), CallerAt, mirror, Const(slot as i64), Ins::Objects(Refuses::SightOfConstructor)]);
        }
        code.add(&[mirror, InitClass, Local(0), self.refer(call(SPECIAL, &class, "<init>()V")), Local(0), ReturnValue]);
        self.made(&name, 0, 1, code.end())
    }

    fn makes_on_android(&mut self, name: String, c: u32, slot: u32) -> Result<u32, Stop> {
        let k = &self.classes[c as usize];
        let (class, flags) = (k.name.to_string(), k.flags);
        let Some(m) = k.file.as_ref().and_then(|f| f.methods.get(slot as usize)).cloned() else {
            return crate::guest::stop("a constructor by reflection that no class file has");
        };
        let (target, seen) = (format!("{}{}", m.name, m.descriptor), self.types_seen(c, &m.descriptor));
        let (takes, mirror) = (types(&seen).0, self.refer(Ref::Mirror(class.clone())));
        let asks = [mirror, Const(slot as i64)];
        let mut code = Code::new(&[]);
        if flags & ABSTRACT != 0 {
            let what = if flags & INTERFACE_FLAG != 0 { "interface" } else { "abstract class" };
            let text = format!("Can't instantiate {what} {}", descriptor_told(&class));
            code.add(&[Call(self.thrower("java/lang/InstantiationException", Some(text)))]);
            return Ok(self.made(&name, 2, 2, code.end()));
        }
        if flags & PUBLIC == 0 {
            let sight = [&[Const(1), CallerAt][..], &asks, &[Ins::Objects(Refuses::SightOfClass)]].concat();
            self.unless_accessible(&mut code, 0, &sight);
        }
        code.add(&[mirror, InitClass]);
        let of_text = class == "java/lang/String";
        let news = if of_text { self.factory(&m.descriptor) } else { self.refer(call(SPECIAL, &class, &target)) };
        if !of_text {
            code.add(&[self.refer(Ref::New(class.clone())), Dup(1, 0)]);
        }
        self.counts_arguments(&mut code, 1, takes.len());
        self.lays_out(&mut code, Const(0), 1, &takes, &asks);
        let from = code.len();
        code.add(&[news]);
        let to = code.len();
        code.add(&[ReturnValue]);
        Ok(self.wraps(&name, 2, code, (from, to)))
    }
}
