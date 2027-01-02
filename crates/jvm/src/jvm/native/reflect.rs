//! Reflection: the Method and Constructor objects of a class, and how they call. Each method is called by one made for
//! it, that takes the arguments out of their array and gives the answer back as an object.

use std::sync::Arc;

use serde::{Deserialize, Serialize};

use crate::guest::{stop, Stop};
use crate::jvm::classfile::{ClassFile, Member};
use crate::jvm::link::{call, class_in, descriptor_of, types, INTERFACE, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::{hidden_told, plain};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::invoke::{HANDLE, VAR_HANDLE};
use crate::jvm::{About, ClassLibrary, Do, Element, Flavour, Handler, If, Ins, Jvm, Ref, Ty};
use Ins::*;

const STATIC: u16 = 8;
const PRIVATE: u16 = 2;
const CLASSES: &str = "[Ljava/lang/Class;";
const ILLEGAL: &str = "java/lang/IllegalArgumentException";

/// The class that a primitive's values are put into, and what takes them out.
pub(crate) fn box_of(d: &str) -> Option<(&'static str, &'static str)> {
    Some(match d {
        "Z" => ("java/lang/Boolean", "booleanValue()Z"),
        "B" => ("java/lang/Byte", "byteValue()B"),
        "C" => ("java/lang/Character", "charValue()C"),
        "S" => ("java/lang/Short", "shortValue()S"),
        "I" => ("java/lang/Integer", "intValue()I"),
        "J" => ("java/lang/Long", "longValue()J"),
        "F" => ("java/lang/Float", "floatValue()F"),
        "D" => ("java/lang/Double", "doubleValue()D"),
        _ => return None,
    })
}

/// Which primitives' values can be given for one (JLS 5.1.2).
pub(super) fn widens_to(d: &str) -> &'static [&'static str] {
    match d {
        "Z" => &["Z"],
        "B" => &["B"],
        "C" => &["C"],
        "S" => &["S", "B"],
        "I" => &["I", "B", "S", "C"],
        "J" => &["J", "I", "B", "S", "C"],
        "F" => &["F", "J", "I", "B", "S", "C"],
        _ => &["D", "F", "J", "I", "B", "S", "C"],
    }
}

pub(super) fn type_of(d: &str) -> Ty {
    match d {
        "J" => Ty::Long,
        "F" => Ty::Float,
        "D" => Ty::Double,
        _ => Ty::Int,
    }
}

/// What a member of a class is asked for beside what its object was made with.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Told {
    /// Of a method, whose object is on the stack: its Parameter objects, or null if the compiler wrote nothing of them.
    Parameters,
    /// The annotations of the types in a method.
    TypedMethod,
    /// And in a field.
    TypedField,
}

impl Jvm {
    pub(crate) fn mirror_of(&mut self, d: &str) -> Ins {
        if d.len() > 1 {
            return self.refer(Ref::Mirror(class_in(d).into()));
        }
        let p = self.class_by_descriptor(d).expect("a primitive one is always there");
        Const(self.mirror(p))
    }

    /// An array of Class objects.
    pub(crate) fn mirrors<'a>(&mut self, of: impl ExactSizeIterator<Item = &'a str>) -> Vec<Ins> {
        let mut code = vec![Const(of.len() as i64), self.refer(Ref::NewArray(CLASSES.into()))];
        for (i, d) in of.enumerate() {
            code.extend([Dup(1, 0), Const(i as i64), self.mirror_of(d), PutElement(Element::Reference)]);
        }
        code
    }

    /// The same but for those that aren't there: the method that makes the array leaves them out. What says that the JVM
    /// itself can't go on is thrown.
    fn mirrors_there(&mut self, name: &str, by: u32, of: &[String]) -> Ins {
        const COPY: &str = "copyOf([Ljava/lang/Object;I)[Ljava/lang/Object;";
        let ends = self.refer(Ref::InstanceOf("java/lang/VirtualMachineError".into()));
        let copy = self.refer(call(STATICALLY, "java/util/Arrays", COPY));
        let array = self.refer(Ref::NewArray(CLASSES.into()));
        // Local 0 has the array, 1 how many there are, and 2 one of them.
        let mut code = vec![Const(of.len() as i64), array, SetLocal(0), Const(0), SetLocal(1)];
        let mut handlers = vec![];
        for d in of {
            let from = code.len() as u32;
            code.extend([self.refer(Ref::Named { by, class: class_in(d).into() }), SetLocal(2)]);
            let to = code.len() as u32;
            code.extend([Local(0), Local(1), Local(2), PutElement(Element::Reference), Inc(1, 1), Goto(to + 12)]);
            let at = code.len() as u32;
            code.extend([SetLocal(2), Local(2), ends, If(self::If::Eq, at + 6), Local(2), Throw]);
            handlers.push(Handler { from, to, at, class: None });
        }
        let end = code.len() as u32;
        code.extend([Local(1), Const(of.len() as i64), IfTwo(self::If::Ne, end + 5), Local(0), ReturnValue]);
        code.extend([Local(0), Local(1), copy, ReturnValue]);
        let m = self.made(name, 0, 3, code);
        self.methods[m as usize].handlers = handlers;
        Call(m)
    }

    /// A generic signature, null if there is none.
    pub(crate) fn signature(&mut self, file: &ClassFile, constant: u16) -> Ins {
        match file.text(constant) {
            Ok(text) if constant > 0 => self.refer(Ref::Text(text.into())),
            _ => Const(0),
        }
    }

    /// An array of the bytes that the class file has, which the JDK reads: null if there are none.
    pub(crate) fn annotated(&mut self, bytes: &Option<Vec<u8>>) -> Vec<Ins> {
        let Some(bytes) = bytes else { return vec![Const(0)] };
        self.bytes.push(bytes.clone());
        // An array of none, so that the class is there.
        let none = self.refer(Ref::NewArray("[B".into()));
        vec![Const(0), none, Pop(1), NewBytes(self.bytes.len() as u32 - 1)]
    }

    /// The method that makes the Method objects of a class, or the Constructor objects. The slot of one is its number
    /// in the class file. HotSpot gives them in another order, that nothing promises.
    pub(crate) fn methods_of(&mut self, c: u32, constructors: bool, public: bool) -> u32 {
        self.some_methods_of(c, constructors, public, None)
    }

    /// The method that makes only those Method objects whose methods have this name, and these parameters as a descriptor has
    /// them: the types that others name are not loaded for it.
    pub(crate) fn methods_named(&mut self, c: u32, which: &(String, String)) -> u32 {
        self.some_methods_of(c, false, false, Some(which))
    }

    fn some_methods_of(&mut self, c: u32, constructors: bool, public: bool, named: Option<&(String, String)>) -> u32 {
        if self.flavour == Flavour::Art && named.is_none() {
            return self.art_methods(c, constructors, public);
        }
        let what = if constructors { "constructors" } else { "methods" };
        let of = if constructors { "java/lang/reflect/Constructor" } else { "java/lang/reflect/Method" };
        let which = if public { "public " } else { "" };
        let only = named.map_or(String::new(), |(name, takes)| format!(" with the name {name}{takes}"));
        let name = format!("the {which}{what} of {}{only}", self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let file = self.classes[c as usize].file.clone();
        let all: Vec<_> = file.iter().flat_map(|f| f.methods.iter().enumerate().map(move |(i, m)| (f, i, m))).collect();
        let mine = |n: &str| if constructors { n == "<init>" } else { !n.starts_with('<') };
        let is_named = |m: &crate::jvm::classfile::Member| {
            named.is_none_or(|(name, takes)| m.name == *name && plain(&m.descriptor).starts_with(takes.as_str()))
        };
        let all = all.into_iter().filter(|(.., m)| mine(&m.name) && (!public || m.flags & 1 != 0) && is_named(m));
        let all: Vec<_> = all.collect();
        let mut all = all;
        if self.salt != 0 && !self.flavour.gives_methods_in_order {
            all.sort_by_key(|(_, slot, _)| self.mixed(*slot as u64));
        }
        let mirror = Const(self.mirror(c));
        let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray(format!("[L{of};")))];
        for (at, (file, slot, m)) in all.into_iter().enumerate() {
            let descriptor = self.types_seen(c, &m.descriptor);
            let (takes, gives) = types(&descriptor);
            code.extend([Dup(1, 0), Const(at as i64), self.refer(Ref::New(of.into())), Dup(1, 0), mirror]);
            if !constructors {
                code.push(self.refer(Ref::Text(m.name.clone())));
            }
            code.extend(self.mirrors(takes.iter().copied()));
            if !constructors {
                code.push(self.mirror_of(gives));
            }
            let thrown: Vec<_> = m.exceptions.iter().map(|e| file.text(*e).unwrap_or("")).collect();
            let thrown: Vec<_> = thrown.iter().map(|e| format!("L{};", self.seen(c, e))).collect();
            code.extend(self.mirrors(thrown.iter().map(|e| e.as_str())));
            // Without what the class file says for the JVM alone.
            code.extend([Const((m.flags & 0x1fff) as i64), Const(slot as i64), self.signature(file, m.signature)]);
            for bytes in &m.annotations[..if constructors { 2 } else { 3 }] {
                code.extend(self.annotated(bytes));
            }
            let init = match constructors {
                true => "<init>(Ljava/lang/Class;[Ljava/lang/Class;[Ljava/lang/Class;IILjava/lang/String;[B[B)V",
                false => {
                    "<init>(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Class;Ljava/lang/Class;[Ljava/lang/Class;II\
                     Ljava/lang/String;[B[B[B)V"
                }
            };
            code.extend([self.refer(call(SPECIAL, of, init)), PutElement(Element::Reference)]);
        }
        code.push(ReturnValue);
        self.made(&name, 0, 0, code)
    }

    /// The method that gives what the class file says of a member.
    pub(crate) fn about_member(&mut self, c: u32, slot: u32, flags: u16, what: Told) -> Result<u32, Stop> {
        const PARAMETER: &str = "java/lang/reflect/Parameter";
        let k = &self.classes[c as usize];
        let is_static = flags & STATIC != 0;
        let name = format!("{what:?} of {}, {slot}{}", k.name, if is_static { ", static" } else { "" });
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Ok(*m);
        }
        let field = {
            // Its slot is its offset, and those of the classes above have others.
            let all = if is_static { &k.statics } else { &k.fields };
            all.iter().rfind(|f| f.at == slot).map(|f| (f.name.clone(), f.descriptor.clone()))
        };
        let file = k.file.clone();
        let member = file.as_ref().and_then(|f| match what {
            Told::TypedField => {
                f.fields.iter().find(|m| field.as_ref().is_some_and(|k| (&m.name, &m.descriptor) == (&k.0, &k.1)))
            }
            _ => f.methods.get(slot as usize),
        });
        let Some((file, member)) = file.as_ref().zip(member) else { return stop(name) };
        let mut code = match (what, &member.parameters) {
            (Told::Parameters, None) => vec![Const(0)],
            (Told::Parameters, Some(all)) => {
                let bad = |i: u16| match file.consts.get(i as usize) {
                    None => Some("Constant pool index out of bounds"),
                    Some(_) if i != 0 && file.text(i).is_err() => Some("Wrong type at constant pool index"),
                    _ => None,
                };
                if let Some(bad) = all.iter().find_map(|p| bad(p.0)) {
                    vec![Call(self.thrower(ILLEGAL, Some(bad.into()))), Const(0)]
                } else {
                    let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray(format!("[L{PARAMETER};")))];
                    for (i, (name, flags)) in all.iter().enumerate() {
                        let init = "<init>(Ljava/lang/String;ILjava/lang/reflect/Executable;I)V";
                        let made = [Dup(1, 0), Const(i as i64), self.refer(Ref::New(PARAMETER.into())), Dup(1, 0)];
                        code.extend(made);
                        // Written as a signature is: by the number of its constant, or 0.
                        code.extend([self.signature(file, *name), Const(*flags as i64), Local(0), Const(i as i64)]);
                        code.extend([self.refer(call(SPECIAL, PARAMETER, init)), PutElement(Element::Reference)]);
                    }
                    code
                }
            }
            _ => self.annotated(&member.typed),
        };
        code.push(ReturnValue);
        let takes = (what == Told::Parameters) as u16;
        Ok(self.made(&name, takes.into(), takes.into(), code))
    }

    /// The method that calls one: from an object, or null, and an array of arguments, or null.
    pub(crate) fn invoker(&mut self, c: u32, slot: u32) -> Result<u32, Stop> {
        let k = &self.classes[c as usize];
        let (class, is_interface) = (k.name.to_string(), k.flags & 0x200 != 0);
        let file: Arc<ClassFile> = k.file.clone().ok_or_else(|| Stop(format!("a call of {class} by reflection")))?;
        let m = &file.methods[slot as usize];
        let target = format!("{}{}", m.name, m.descriptor);
        let name = format!("reflection's call of {class}.{target}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Ok(*m);
        }
        let descriptor = self.types_seen(c, &m.descriptor);
        let (takes, gives) = types(&descriptor);
        let made = m.name == "<init>";
        let of_object = m.flags & STATIC == 0 && !made;
        let mismatch = Call(self.thrower(ILLEGAL, Some("argument type mismatch".into())));

        // Local 0: the object; 1: the arguments; 2: one of them.
        let mut code = Code::new(&[]);
        let is_hotspot = match self.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        // HotSpot initializes the class before it looks at anything.
        let initializes = [self.refer(Ref::Mirror(class.clone())), InitClass];
        if is_hotspot {
            code.add(&initializes);
        }
        if of_object {
            let none = Call(self.thrower("java/lang/NullPointerException", None));
            code.add(&[Local(0), If(self::If::Ne, label(0)), none]).mark(0);
            // Its message names the object's class.
            let another = "object is not an instance of declaring class".into();
            let another = self.thrower(ILLEGAL, Some(another));
            let of = self.refer(Ref::InstanceOf(class.clone()));
            code.add(&[Local(0), of, If(self::If::Ne, label(1)), Call(another)]).mark(1);
        }
        // How many there are: local 2.
        code.add(&[Const(0), SetLocal(2), Local(1), If(self::If::Eq, label(2)), Local(1), Length, SetLocal(2)]).mark(2);
        code.add(&[Local(2), Const(takes.len() as i64), IfTwo(self::If::Eq, label(3))]);
        if !self.version.counts_wrong_arguments {
            code.add(&[Call(self.thrower(ILLEGAL, Some("wrong number of arguments".into())))]);
        }
        code.add(&[
            self.refer(Ref::New(ILLEGAL.into())),
            Dup(1, 0),
            self.refer(Ref::Text("wrong number of arguments: ".into())),
        ]);
        code.add(&[Local(2), self.refer(call(STATICALLY, "java/lang/String", "valueOf(I)Ljava/lang/String;"))]);
        let concat = self.refer(call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;"));
        code.add(&[concat, self.refer(Ref::Text(format!(" expected: {}", takes.len()))), concat]);
        code.add(&[self.refer(call(SPECIAL, ILLEGAL, "<init>(Ljava/lang/String;)V")), Throw]).mark(3);
        if !of_object && !is_hotspot {
            code.add(&initializes);
        }
        if made {
            code.add(&[self.refer(Ref::New(class.clone())), Dup(1, 0)]);
        } else if of_object {
            code.add(&[Local(0)]);
        }
        for (i, d) in (0u32..).zip(&takes) {
            let done = label(1000 + 20 * i);
            code.add(&[Local(1), Const(i as i64), GetElement(Element::Reference), SetLocal(2)]);
            if box_of(d).is_none() {
                let is = self.refer(Ref::InstanceOf(class_in(d).into()));
                code.add(&[Local(2), If(self::If::Eq, done), Local(2), is, If(self::If::Ne, done), mismatch]);
                code.mark(1000 + 20 * i).add(&[Local(2)]);
                continue;
            }
            if is_hotspot {
                let some = label(1000 + 20 * i + 19);
                code.add(&[Local(2), If(self::If::Ne, some), Call(self.thrower(ILLEGAL, None))]);
                code.mark(1000 + 20 * i + 19);
            }
            for (n, from) in (1u32..).zip(widens_to(d)) {
                let (holder, out) = box_of(from).expect("a primitive");
                let is = self.refer(Ref::InstanceOf(holder.into()));
                let next = 1000 + 20 * i + n;
                code.add(&[Local(2), is, If(self::If::Eq, label(next)), Local(2)]);
                code.add(&[self.refer(call(VIRTUAL, holder, out))]);
                if type_of(from) != type_of(d) {
                    code.add(&[Convert(type_of(from), type_of(d))]);
                }
                code.add(&[Goto(done)]).mark(next);
            }
            code.add(&[mismatch]).mark(1000 + 20 * i);
        }
        let how = match m.flags {
            _ if made => SPECIAL,
            f if f & STATIC != 0 => STATICALLY,
            f if f & PRIVATE != 0 => SPECIAL,
            _ if is_interface => INTERFACE,
            _ => VIRTUAL,
        };
        // Those that take whatever they are given are only for calls in the code itself.
        const UNSUPPORTED: &str = "java/lang/UnsupportedOperationException";
        let calls = match (&*class, self.flavour) {
            (HANDLE | VAR_HANDLE, _) if !self.takes_any(c, &target) => self.refer(call(how, &class, &target)),
            (HANDLE | VAR_HANDLE, Flavour::OpenJ9) => Call(self.thrower(UNSUPPORTED, None)),
            (HANDLE, _) => {
                let says = format!("MethodHandle.{} cannot be invoked reflectively", m.name);
                Call(self.thrower(UNSUPPORTED, Some(says)))
            }
            (VAR_HANDLE, _) if self.version.refuses_var_handles_by_reflection => {
                let says = "VarHandle access mode methods cannot be invoked reflectively".into();
                Call(self.thrower(UNSUPPORTED, Some(says)))
            }
            (VAR_HANDLE, _) => Call(self.native_missing(c, &target)),
            _ => self.refer(call(how, &class, &target)),
        };
        let from = code.len();
        code.add(&[calls]);
        let to = code.len();
        match box_of(gives) {
            Some((holder, _)) => {
                code.add(&self.new_box(gives, holder, 2));
            }
            None if gives == "V" && !made => drop(code.add(&[Const(0)])),
            None => {}
        }
        code.add(&[ReturnValue]);
        let at = code.len();
        const WITHIN: &str = "java/lang/reflect/InvocationTargetException";
        code.add(&[SetLocal(2), self.refer(Ref::New(WITHIN.into())), Dup(1, 0), Local(2)]);
        code.add(&[self.refer(call(SPECIAL, WITHIN, "<init>(Ljava/lang/Throwable;)V")), Throw]);
        let m = self.made(&name, 2, 4, code.end());
        self.methods[m as usize].handlers.push(Handler { from, to, at, class: None });
        Ok(m)
    }

    /// Arrays in arrays, of a class, local 0, and the lengths in local 1.
    pub(crate) fn nested_arrays(&mut self) -> Vec<Ins> {
        const NAME: &str = "the JVM's array of arrays";
        let nest = self.method_names.get(NAME).copied().unwrap_or_else(|| {
            // Local 2: which of the lengths. 3: the class of what the array holds. 4: counts. 5: the array.
            let m = self.made(NAME, 3, 6, vec![]);
            let holds = [Local(3), Const(0), ArrayOfClass, ClassOf, SetLocal(3), Inc(4, 1), Goto(label(0))];
            let mut code = Code::new(&[Local(0), SetLocal(3), Local(2), SetLocal(4), Inc(4, 1)]);
            code.mark(0).add(&[Local(4), Local(1), Length, IfTwo(self::If::Ge, label(1))]).add(&holds).mark(1);
            code.add(&[Local(3), Local(1), Local(2), GetElement(Element::Int), ArrayOfClass, SetLocal(5)]);
            code.add(&[Local(2), Const(1), Ins::Do(Ty::Int, Do::Add), SetLocal(2), Const(0), SetLocal(4)]);
            code.add(&[Local(2), Local(1), Length, IfTwo(self::If::Ge, label(3))]).mark(2);
            code.add(&[Local(4), Local(5), Length, IfTwo(self::If::Ge, label(3)), Local(5), Local(4)]);
            code.add(&[Local(0), Local(1), Local(2), Call(m), PutElement(Element::Reference), Inc(4, 1)]);
            code.add(&[Goto(label(2))]).mark(3).add(&[Local(5), ReturnValue]);
            self.methods[m as usize].code = code.end();
            m
        });
        let empty = Call(self.thrower(ILLEGAL, None));
        let mut nothing = Vec::new();
        match self.class_library {
            ClassLibrary::Semeru => {
                let says = "Cannot read the array length because \"dimensions\" is null";
                let throw = Call(self.thrower("java/lang/NullPointerException", Some(says.into())));
                nothing = vec![Local(1), If(self::If::Ne, 3), throw];
            }
            ClassLibrary::OpenJdk | ClassLibrary::Android => {}
        }
        // Whether any length is negative is asked before an array is made, by making none of that length.
        let art = self.flavour == Flavour::Art;
        let of_wrong = if art { self.negative_dimension() } else { vec![] };
        let mut code = Code::new(&nothing);
        code.add(&[Local(1), Length, If(self::If::Ne, label(0)), empty]);
        code.mark(0).add(&[Const(0), SetLocal(2)]).mark(1);
        code.add(&[Local(2), Local(1), Length, IfTwo(self::If::Ge, label(3))]);
        code.add(&[Local(1), Local(2), GetElement(Element::Int), If(self::If::Ge, label(2))]);
        code.add(&of_wrong);
        code.add(&[Local(0), Local(1), Local(2), GetElement(Element::Int), ArrayOfClass, Pop(1)]).mark(2);
        code.add(&[Inc(2, 1), Goto(label(1))]).mark(3);
        code.add(&[Local(0), Local(1), Const(0), Call(nest), ReturnValue]).end()
    }

    /// Throws of the lengths in local 1 that the one with the number in local 2 is below zero, as ART does.
    fn negative_dimension(&mut self) -> Vec<Ins> {
        const WRONG: &str = "java/lang/NegativeArraySizeException";
        const TEXT: &str = "Ljava/lang/String;";
        let show = self.refer(call(STATICALLY, "java/lang/String", &format!("valueOf(I){TEXT}")));
        let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
        let init = self.refer(call(SPECIAL, WRONG, &format!("<init>({TEXT})V")));
        let [dimension, colon] = ["Dimension ", ": "].map(|t| self.refer(Ref::Text(t.into())));
        let number = [Local(1), Local(2), GetElement(Element::Int), show, concat, init, Throw];
        let begins = [self.refer(Ref::New(WRONG.into())), Dup(1, 0), dimension, Local(2), show, concat, colon, concat];
        [&begins[..], &number].concat()
    }

    /// The primitive on the stack in an object of its own, and not in one that the JDK keeps. It needs this local, and the next.
    fn new_box(&mut self, of: &str, holder: &str, local: u16) -> [Ins; 5] {
        let (puts, gets) = match of {
            "J" | "D" => (SetLocalWide(local), LocalWide(local)),
            _ => (SetLocal(local), Local(local)),
        };
        let made = self.refer(call(SPECIAL, holder, &format!("<init>({of})V")));
        [puts, self.refer(Ref::New(holder.into())), Dup(1, 0), gets, made]
    }

    /// What `java.lang.reflect.Array`'s getters and setters do: local 0 is the array, 1 the index, 2 what is put there.
    pub(crate) fn of_arrays(&mut self, m: &str) -> Vec<Ins> {
        const NOT_ONE: &str = "Argument is not an array";
        let (arguments, answer) = m[m.find('(').unwrap_or(0) + 1..].split_once(')').expect("a descriptor");
        let (sets, given) = (answer == "V", arguments.trim_start_matches("Ljava/lang/Object;I"));
        // The primitive that is given or asked for; none if it is any object.
        let one = Some(if sets { given } else { answer }).filter(|d| d.len() == 1);
        let mut throw = |class: &str, text: Option<&str>| Call(self.thrower(class, text.map(String::from)));
        let (null, outside) =
            (throw("java/lang/NullPointerException", None), throw("java/lang/ArrayIndexOutOfBoundsException", None));
        let (mismatch, not_there) = (throw(ILLEGAL, Some("argument type mismatch")), throw(ILLEGAL, None));
        let other = throw(ILLEGAL, Some("array element type mismatch"));
        let not_one = throw(ILLEGAL, Some(NOT_ONE));
        let not_primitives = throw(ILLEGAL, Some(&format!("{NOT_ONE} of primitive type")));
        let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), null]);
        code.mark(0);
        let mut n = 1;
        let mut new = || {
            n += 1;
            n
        };
        let within = |code: &mut Code, bad: u32, good: u32| {
            code.add(&[Local(1), If(self::If::Lt, label(bad)), Local(1), Local(0), Length]);
            code.add(&[IfTwo(self::If::Lt, label(good))]).mark(bad).add(&[outside]).mark(good);
        };
        for of in ["Z", "B", "C", "S", "I", "J", "F", "D"] {
            let (next, e) = (new(), Element::of(of));
            let is = self.refer(Ref::InstanceOf(format!("[{of}")));
            code.add(&[Local(0), is, If(self::If::Eq, label(next))]);
            let element = [Local(0), Local(1), GetElement(e)];
            let (boxes, _) = box_of(of).expect("a primitive");
            let changes = |a: &str, b: &str| (type_of(a) != type_of(b)).then(|| Convert(type_of(a), type_of(b)));
            match one {
                None if sets => {
                    let some = new();
                    code.add(&[Local(2), If(self::If::Ne, label(some)), not_there]).mark(some);
                    within(&mut code, new(), new());
                    for from in widens_to(of) {
                        let (holder, out) = box_of(from).expect("a primitive");
                        let (another, is) = (new(), self.refer(Ref::InstanceOf(holder.into())));
                        code.add(&[Local(2), is, If(self::If::Eq, label(another))]);
                        code.add(&[Local(0), Local(1), Local(2), self.refer(call(VIRTUAL, holder, out))]);
                        code.add(changes(from, of).as_slice()).add(&[PutElement(e), Return]).mark(another);
                    }
                    code.add(&[mismatch]);
                }
                None => {
                    within(&mut code, new(), new());
                    code.add(&element);
                    match self.flavour {
                        Flavour::HotSpot => code.add(&self.new_box(of, boxes, 2)),
                        Flavour::OpenJ9 | Flavour::Art => {
                            let put_in = format!("valueOf({of})L{boxes};");
                            code.add(&[self.refer(call(STATICALLY, boxes, &put_in))])
                        }
                    };
                    code.add(&[ReturnValue]);
                }
                Some(d) => {
                    within(&mut code, new(), new());
                    let (from, to) = if sets { (d, of) } else { (of, d) };
                    let change = changes(from, to);
                    let wide = "JD".contains(d);
                    if !widens_to(to).contains(&from) {
                        code.add(&[mismatch]);
                    } else if sets {
                        code.add(&[Local(0), Local(1), if wide { LocalWide(2) } else { Local(2) }]);
                        code.add(change.as_slice()).add(&[PutElement(e), Return]);
                    } else {
                        code.add(&element).add(change.as_slice());
                        code.add(&[if wide { ReturnWide } else { ReturnValue }]);
                    }
                }
            }
            code.mark(next);
        }
        let (last, array) = (new(), new());
        let is = self.refer(Ref::InstanceOf("[Ljava/lang/Object;".into()));
        code.add(&[Local(0), is, If(self::If::Ne, label(array)), not_one]).mark(array);
        match one {
            Some(_) => drop(code.add(&[not_primitives])),
            None => {
                within(&mut code, new(), new());
                if sets {
                    let component = self.refer(call(VIRTUAL, "java/lang/Class", "getComponentType()Ljava/lang/Class;"));
                    let is = self.refer(call(VIRTUAL, "java/lang/Class", "isInstance(Ljava/lang/Object;)Z"));
                    code.add(&[Local(2), If(self::If::Eq, label(last)), Local(0), ClassOf, component, Local(2), is]);
                    code.add(&[If(self::If::Ne, label(last)), other]).mark(last);
                    code.add(&[Local(0), Local(1), Local(2), PutElement(Element::Reference), Return]);
                } else {
                    code.add(&[Local(0), Local(1), GetElement(Element::Reference), ReturnValue]);
                }
            }
        }
        code.end()
    }

    /// The method that gives what a class file says of its class.
    pub(crate) fn about_class(&mut self, c: u32, what: About) -> Result<u32, Stop> {
        let k = &self.classes[c as usize];
        let (class, file, flags) = (k.name.to_string(), k.file.clone(), k.flags);
        let name = format!("{what:?} of {class}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Ok(*m);
        }
        let mirror = |j: &mut Jvm, c: &str| j.refer(Ref::Mirror(c.into()));
        let is_hotspot = match self.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        let mut code = match (what, &file) {
            (About::Interfaces, f) => {
                let all: Vec<String> = match f {
                    Some(f) => f.interfaces.clone(),
                    None if class.starts_with('[') => vec!["java/lang/Cloneable".into(), "java/io/Serializable".into()],
                    None => k.interfaces.iter().map(|i| self.classes[*i as usize].name.to_string()).collect(),
                };
                let all: Vec<_> = all.iter().map(|n| format!("L{n};")).collect();
                self.mirrors(all.iter().map(|n| n.as_str()))
            }
            (About::InterfaceTable, _) => {
                let mut all = vec![];
                self.interface_table(c, &mut all);
                let mut code =
                    vec![Const(2 * all.len() as i64), self.refer(Ref::NewArray("[Ljava/lang/Object;".into()))];
                for (n, i) in (0..).zip(all) {
                    code.extend([Dup(1, 0), Const(2 * n), Const(self.mirror(i)), PutElement(Element::Reference)]);
                }
                code
            }
            (About::Program, Some(f)) => vec![Const(f.program as i64)],
            (About::Program, None) => vec![Const(self.is_programs(&class) as i64)],
            (About::Asserts, f) => {
                let is_system = !f.as_ref().is_some_and(|f| f.program);
                vec![Const(self.choices.asserts.has(&plain(&class), is_system) as i64)]
            }
            (About::Loader, _) => vec![Const(self.loader_object(&class))],
            (About::Holds(inner), f) => {
                const DISAGREE: &str = "java/lang/IncompatibleClassChangeError";
                let (outer, name) = (self.shown_class(c), self.shown_class(inner));
                // A hidden class has a number in its name, which both tell after a slash.
                let name = if self.classes[inner as usize].is_hidden() { hidden_told(&name) } else { name };
                let says = match self.flavour {
                    Flavour::HotSpot | Flavour::Art => format!("{outer} and {name} disagree on InnerClasses attribute"),
                    Flavour::OpenJ9 => {
                        let [outer, name] = [c, inner].map(|c| {
                            let (c, name) = (&self.classes[c as usize], plain(&self.classes[c as usize].name));
                            if c.is_hidden() {
                                hidden_told(&name)
                            } else {
                                name
                            }
                        });
                        format!("incompatible InnerClasses attribute between \"{name}\" and \"{outer}\"")
                    }
                };
                let throws = Call(self.thrower(DISAGREE, Some(says)));
                let own = self.classes[inner as usize].name.to_string();
                let is_member = |f: &Arc<ClassFile>| f.outer.as_ref().is_some_and(|o| o.0.is_some());
                let is_member = self.classes[inner as usize].file.as_ref().is_none_or(is_member);
                let others = f.iter().filter(|_| !is_member).flat_map(|f| &f.other_inner);
                let same = f.iter().flat_map(|f| &f.inner).chain(others).find(|n| plain(n) == plain(&own));
                let mut code = Code::new(&[]);
                if let Some(n) = same {
                    let there = if *n == own { Const(self.mirror(inner)) } else { mirror(self, n) };
                    code.add(&[Const(self.mirror(inner)), there, IfTwo(self::If::Ne, label(0))]);
                    code.add(&[Const(1), ReturnValue]);
                }
                code.mark(0).add(&[throws, Const(0)]).end()
            }
            (About::Domain, _) => vec![Const(self.domains.get(&c).copied().unwrap_or(0))],
            (About::Flags, f) => {
                // Only `int` and its like have none here. They are public, final and abstract.
                let flags = f.as_ref().map_or(flags, |f| f.flags);
                let of_array = self.art_flags_of_array(&self.classes[c as usize].name);
                vec![Const(of_array.unwrap_or(if f.is_none() && flags == 0 { 0x411 } else { flags as i64 }))]
            }
            // What a class within another says of itself stands with that one, without this flag.
            (About::Super, f) => {
                let is_outer = |f: &&Arc<ClassFile>| f.inner_flags.is_none();
                vec![Const(f.as_ref().filter(is_outer).map_or(0, |f| f.flags & 0x20) as i64)]
            }
            (About::Version, Some(f)) => vec![Const(f.version as i64)],
            // `int` and arrays have that of the JDK's classes.
            (About::Version, None) => {
                let object = self.classes.iter().find(|k| &*k.name == "java/lang/Object");
                vec![Const(object.and_then(|k| k.file.as_ref()).map_or(0, |f| f.version) as i64)]
            }
            (About::Parts, Some(f)) => {
                const PART: &str = "java/lang/reflect/RecordComponent";
                const METHOD: &str = "Ljava/lang/reflect/Method;";
                let mirror = Const(self.mirror(c));
                let mut code = vec![Const(f.parts.len() as i64), self.refer(Ref::NewArray(format!("[L{PART};")))];
                for (i, p) in f.parts.iter().enumerate() {
                    let (name, of) =
                        (self.refer(Ref::Text(p.name.clone())), self.mirror_of(&self.types_seen(c, &p.descriptor)));
                    code.extend([Dup(1, 0), Const(i as i64), self.refer(Ref::New(PART.into()))]);
                    code.extend([Dup(1, 0), mirror, self.put(PART, "clazz", "Ljava/lang/Class;")]);
                    code.extend([Dup(1, 0), name, self.put(PART, "name", "Ljava/lang/String;")]);
                    code.extend([Dup(1, 0), of, self.put(PART, "type", "Ljava/lang/Class;")]);
                    // The class file may have none for it.
                    let gets = |m: &Member| m.name == p.name && m.descriptor == format!("(){}", p.descriptor);
                    let accessor = match f.methods.iter().any(gets) {
                        true => {
                            let which = (p.name.clone(), format!("(){}", p.descriptor));
                            vec![Call(self.methods_named(c, &which)), Const(0), GetElement(Element::Reference)]
                        }
                        false => vec![Const(0)],
                    };
                    code.push(Dup(1, 0));
                    code.extend(accessor);
                    code.push(self.put(PART, "accessor", METHOD));
                    code.extend([Dup(1, 0), self.signature(f, p.signature)]);
                    code.extend([self.put(PART, "signature", "Ljava/lang/String;"), Dup(1, 0)]);
                    code.extend(self.annotated(&p.annotations[0]));
                    code.extend([self.put(PART, "annotations", "[B"), Dup(1, 0)]);
                    code.extend(self.annotated(&p.typed));
                    code.extend([self.put(PART, "typeAnnotations", "[B"), PutElement(Element::Reference)]);
                }
                code
            }
            (About::FieldMap, _) => self.field_map(c),
            (About::HasInitializer, f) => {
                let has = f.as_ref().is_some_and(|f| f.methods.iter().any(|m| m.name == "<clinit>"));
                vec![Const(has as i64)]
            }
            (About::Hidden, _) => vec![Const(self.classes[c as usize].is_hidden() as i64)],
            (About::Nest, f) => {
                let members = f.iter().flat_map(|f| &f.nest_members).map(|n| descriptor_of(&self.seen(c, n)));
                let all: Vec<_> = [descriptor_of(&class)].into_iter().chain(members).collect();
                match self.flavour {
                    Flavour::HotSpot | Flavour::Art => {
                        vec![self.mirrors_there(&format!("the nest of {class}"), c, &all)]
                    }
                    Flavour::OpenJ9 => self.mirrors(all.iter().map(|n| n.as_str())),
                }
            }
            (About::Declared, None) => self.mirrors([].into_iter()),
            (_, None) => vec![Const(0)],
            (About::Declared, Some(f)) => {
                let mut code = vec![Const(f.inner.len() as i64), self.refer(Ref::NewArray(CLASSES.into()))];
                for (i, n) in f.inner.iter().enumerate() {
                    // OpenJ9 looks for them by name, not by the constant.
                    let by = if is_hotspot { c } else { 0 };
                    let class = self.refer(Ref::Named { by, class: n.clone() });
                    code.extend([Dup(1, 0), Const(i as i64), class, PutElement(Element::Reference)]);
                }
                code
            }
            (About::DeclaredNames | About::InnerNames | About::PermittedNames, Some(f)) => {
                let names = match what {
                    About::DeclaredNames => [&f.inner[..], &[]],
                    About::InnerNames => [&f.inner[..], &f.other_inner[..]],
                    _ => [f.permitted.as_deref().unwrap_or(&[]), &[]],
                };
                let all: Vec<String> = names.into_iter().flatten().map(|n| crate::jvm::loaders::shown(n)).collect();
                let all: Vec<_> = (0..).zip(&all).map(|(i, n)| (i, n.as_str())).collect();
                let mut code = self.texts(all.len() as i64, &all);
                code.pop();
                code
            }
            (About::Permitted, Some(f)) => match &f.permitted {
                Some(all) => {
                    let all: Vec<_> = all.iter().map(|n| format!("L{n};")).collect();
                    vec![self.mirrors_there(&format!("what {class} permits"), c, &all)]
                }
                None => vec![Const(0)],
            },
            (About::Declaring, Some(f)) => match &f.outer {
                // The JDK's own classes always agree.
                Some((Some(outer), _)) if f.program => {
                    vec![mirror(self, outer), Dup(1, 0), AboutClass(About::Holds(c)), Pop(1)]
                }
                Some((Some(outer), _)) => vec![mirror(self, outer)],
                // It has none, but HotSpot looks whether the class around its method lists it. OpenJ9's library asks for that itself.
                Some((None, _)) if f.program && is_hotspot => match &f.enclosing {
                    Some((of, _)) => vec![mirror(self, of), AboutClass(About::Holds(c)), Pop(1), Const(0)],
                    None => vec![Const(0)],
                },
                _ => vec![Const(0)],
            },
            (About::SimpleName, Some(f)) => match &f.outer {
                Some((_, Some(simple))) => vec![self.refer(Ref::Text(simple.clone()))],
                _ => vec![Const(0)],
            },
            (About::EnclosingMember { constructor }, Some(f)) => {
                match &f.enclosing {
                    Some((of, Some((name, descriptor)))) if (name == "<init>") == constructor => {
                        let mut code = vec![mirror(self, of)];
                        code.extend((!constructor).then(|| self.refer(Ref::Text(name.clone()))));
                        let descriptor = self.types_seen(c, descriptor);
                        code.extend(self.mirrors(types(&descriptor).0.iter().copied()));
                        let finds = match constructor {
                        true => "getDeclaredConstructorInternal([Ljava/lang/Class;)Ljava/lang/reflect/Constructor;",
                        false => "getDeclaredMethodInternal(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;",
                    };
                        code.push(self.refer(call(SPECIAL, "java/lang/Class", finds)));
                        code
                    }
                    _ => vec![Const(0)],
                }
            }
            (About::Enclosing, Some(f)) => match &f.enclosing {
                None => vec![Const(0)],
                Some((of, method)) => {
                    let mut code = vec![Const(3), self.refer(Ref::NewArray("[Ljava/lang/Object;".into()))];
                    code.extend([Dup(1, 0), Const(0), mirror(self, of), PutElement(Element::Reference)]);
                    if let Some((name, descriptor)) = method {
                        for (i, text) in [(1, name), (2, descriptor)] {
                            let text = self.refer(Ref::Text(text.clone()));
                            code.extend([Dup(1, 0), Const(i), text, PutElement(Element::Reference)]);
                        }
                    }
                    code
                }
            },
            (About::Signature, Some(f)) => vec![self.signature(f, f.signature)],
            (About::Annotated, Some(f)) => self.annotated(&f.annotations),
            (About::Typed, Some(f)) => self.annotated(&f.typed),
            (About::IsSealed, Some(f)) => vec![Const(f.permitted.is_some() as i64)],
            (About::IsRecord, Some(f)) => vec![Const(f.record as i64)],
        };
        if code.is_empty() {
            return stop(name);
        }
        code.push(ReturnValue);
        Ok(self.made(&name, 0, 0, code))
    }
}
