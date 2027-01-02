//! Value classes, which JDK 28 has with `--enable-preview` (JEP 401). Their objects have no identity: `==` compares what
//! two of them hold, their hash comes from that too, and none has a monitor.
//!
//! An object of theirs is an object like any other here, and a field or an element holds a reference to it. HotSpot may lay
//! its fields out in place of that reference. A program sees no difference but in the offsets that `Unsafe` tells, which
//! are those of a HotSpot with `-XX:-UseFieldFlattening -XX:-UseArrayFlattening`.

use crate::jvm::classfile::ClassFile;
use crate::jvm::link::{call, SPECIAL, STATIC, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Trouble, Ty};
use Ins::*;

/// The flag of a class whose objects have identity. Class files from before call it `ACC_SUPER`, and it says nothing there.
pub(crate) const IDENTITY: u16 = 0x20;
const INTERFACE: u16 = 0x200;
const SAME: &str = "whether two values are the same";
const MONITOR: &str = "whether an object has a monitor";
const METHODS: &str = "java/lang/runtime/ValueObjectMethods";

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum AboutValues {
    Same,
    Monitor,
}

impl ClassFile {
    /// Of an abstract class too, which value classes may extend. Only a class file with previews can be of one.
    pub(crate) fn is_of_values(&self) -> bool {
        self.has_strict_fields() && self.flags & (IDENTITY | INTERFACE) == 0
    }

    /// Whether its fields can be strict: from 28's class files on, with previews.
    pub(crate) fn has_strict_fields(&self) -> bool {
        self.is_preview && self.version >= 72
    }
}

impl Jvm {
    /// Whether classes can be of values.
    pub(crate) fn has_values(&self) -> bool {
        self.choices.previews && self.version.has_value_classes
    }

    /// Of the class whose Class object is on top: leaves 0 if its objects have no identity.
    fn identity_of() -> [Ins; 3] {
        [Modifiers, Const((IDENTITY | INTERFACE) as i64), Do(Ty::Int, Do::And)]
    }

    /// The method that says whether two references are the same, as `==` does. Of two objects of one value class the JDK's
    /// own code compares the fields, as in HotSpot.
    pub(crate) fn same_values(&mut self) -> u32 {
        let compare = "isSubstitutable(Ljava/lang/Object;Ljava/lang/Object;)Z";
        let compare = self.refer(call(STATICALLY, METHODS, compare));
        let (other, no) = (label(0), label(1));
        let mut code = Code::new(&[Local(0), Local(1), IfTwo(If::Ne, other), Const(1), ReturnValue]);
        code.mark(0).add(&[Local(0), Local(1), AreOfValues, Ins::If(If::Eq, no)]);
        code.add(&[Local(0), Local(1), compare, ReturnValue]).mark(1).add(&[Const(0), ReturnValue]);
        self.made(SAME, 2, 2, code.end())
    }

    /// Whether this field of a class that is being defined is one where a store of null throws: HotSpot 28 heeds the
    /// annotation if the field's class is a value class that can have objects, and is there already. It loads it ahead
    /// if the class file lists it for that: see `ClassFile::ahead`. Otherwise the annotation means nothing.
    pub(crate) fn never_holds_null(&self, file: &ClassFile, f: &crate::jvm::classfile::Member) -> bool {
        const ABSTRACT: u16 = 0x400;
        let is_concrete = |of: &ClassFile| of.is_of_values() && of.flags & ABSTRACT == 0;
        if !self.has_values() || !file.has_strict_fields() {
            return false;
        }
        let Some(name) = f.descriptor.strip_prefix('L').and_then(|d| d.strip_suffix(';')) else { return false };
        let seen = crate::jvm::loaders::seen_by(file.loader, name);
        if seen == file.name {
            return is_concrete(file);
        }
        let class = self.class_names.get(seen.as_str()).map(|c| &self.classes[*c as usize]);
        class.and_then(|c| c.file.as_deref()).is_some_and(is_concrete)
    }

    /// Whether the field that a class file names so is one where a store of null throws.
    pub(crate) fn is_never_null(&self, by: &ClassFile, class: &str, name: &str, descriptor: &str) -> bool {
        let seen = crate::jvm::loaders::seen_by(by.loader, class);
        let Some(c) = self.class_names.get(seen.as_str()) else { return false };
        let is = |f: &&crate::jvm::Field| f.name == name && f.descriptor == descriptor;
        self.classes[*c as usize].fields.iter().rfind(is).is_some_and(|f| f.never_null)
    }

    /// The store, behind a look at what is stored: null isn't. The error is thrown as for the instruction that stores.
    pub(crate) fn stores_no_null(&mut self, store: Ins) -> u32 {
        // Without brackets, which in a method's name are around the types of what it takes.
        let name = format!("store what isn't null by {store:?}").replace(['(', ')'], " ");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let takes = if matches!(store, Ins::PutStatic(..)) { 1 } else { 2 };
        let throw = Call(self.thrower("java/lang/NullPointerException", None));
        let mut code = Code::new(&[Local(takes - 1), If(crate::jvm::If::Ne, label(0)), throw]);
        code.mark(0).add(&(0..takes).map(Local).collect::<Vec<_>>()).add(&[store, Return]);
        self.made(&name, takes as u32, takes as u32, code.end())
    }

    /// Whether an object of the class is one without identity.
    pub(crate) fn is_of_values(&self, class: u32) -> bool {
        self.has_values() && self.classes[class as usize].file.as_ref().is_some_and(|f| f.is_of_values())
    }

    pub(crate) fn are_of_values(&self, a: i64, b: i64) -> Result<bool, Trouble> {
        if a == 0 || b == 0 {
            return Ok(false);
        }
        let (a, b) = (self.object(a)?.class, self.object(b)?.class);
        Ok(a == b && self.is_of_values(a))
    }

    /// Whether the method is one of these two, which compilers have code of their own for.
    pub(crate) fn about_values(&self, method: u32) -> Option<AboutValues> {
        let m = &self.methods[method as usize];
        match &*m.name {
            _ if m.member.is_some() => None,
            SAME => Some(AboutValues::Same),
            MONITOR => Some(AboutValues::Monitor),
            _ => None,
        }
    }

    /// The method that throws if the object that it is given can have no monitor.
    pub(crate) fn has_a_monitor(&mut self) -> u32 {
        let exception = "java/lang/IdentityException";
        let concat = self.refer(call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;"));
        let name = self.refer(call(VIRTUAL, "java/lang/Class", "getName()Ljava/lang/String;"));
        let text = self.refer(Ref::Text("Cannot synchronize on an instance of value class ".into()));
        let init = self.refer(call(SPECIAL, exception, "<init>(Ljava/lang/String;)V"));
        let new = self.refer(Ref::New(exception.into()));
        let mut code = Code::new(&[Local(0), Ins::If(If::Eq, label(0)), Local(0), ClassOf]);
        code.add(&Self::identity_of()).add(&[Ins::If(If::Ne, label(0))]);
        code.add(&[new, Dup(1, 0), text, Local(0), ClassOf, name, concat, init, Throw]).mark(0).add(&[Return]);
        self.made(MONITOR, 1, 1, code.end())
    }

    /// What `System.identityHashCode` and `Object.hashCode` do with the object in local 0.
    pub(super) fn hash_of_any(&mut self) -> Vec<Ins> {
        if !self.has_values() {
            return vec![Local(0), IdentityHash, ReturnValue];
        }
        let hash = self.refer(call(STATICALLY, METHODS, "valueObjectHashCode(Ljava/lang/Object;)I"));
        let mut code = Code::new(&[Local(0), Ins::If(If::Eq, label(0)), Local(0), ClassOf]);
        code.add(&Self::identity_of()).add(&[Ins::If(If::Ne, label(0))]);
        code.add(&[Local(0), hash, Const(0x7fff_ffff), Do(Ty::Int, Do::And), ReturnValue]);
        code.mark(0).add(&[Local(0), IdentityHash, ReturnValue]).end()
    }

    /// `int` and its like are no value classes, though their flags don't have identity either.
    pub(super) fn says_is_value() -> Vec<Ins> {
        let mut code = Code::new(&[Local(0), IsPrimitive, Ins::If(If::Ne, label(0)), Local(0)]);
        code.add(&Self::identity_of()).add(&[Ins::If(If::Ne, label(0)), Const(1), ReturnValue]);
        code.mark(0).add(&[Const(0), ReturnValue]).end()
    }

    /// A new array like the one in local 0, with its elements from local 1 to local 2 and null behind its end.
    pub(super) fn copy_of_some(&mut self) -> Vec<Ins> {
        let copy = "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V";
        let copy = self.refer(call(STATICALLY, "java/lang/System", copy));
        let less = Do(Ty::Int, Do::Sub);
        let mut code =
            Code::new(&[Local(0), ClassOf, ComponentType, Local(2), Local(1), less, ArrayOfClass, SetLocal(3)]);
        code.add(&[Local(2), Local(0), Length, IfTwo(If::Le, label(0)), Local(0), Length, SetLocal(2)]).mark(0);
        code.add(&[Local(0), Local(1), Local(3), Const(0), Local(2), Local(1), less, copy]);
        code.add(&[Local(3), ReturnValue]).end()
    }

    /// Where the fields of a value class are: how many hold no reference, the place and the size of each of those, and then
    /// the places of the references.
    pub(super) fn field_map(&mut self, class: u32) -> Vec<Ins> {
        let (mut plain, mut references) = (Vec::new(), Vec::new());
        for f in self.classes[class as usize].fields.iter().filter(|f| f.flags & STATIC == 0) {
            match f.descriptor.as_bytes()[0] {
                b'L' | b'[' => references.push(f.at),
                b'Z' | b'B' => plain.push((f.at, 1)),
                b'S' | b'C' => plain.push((f.at, 2)),
                b'J' | b'D' => plain.push((f.at, 8)),
                _ => plain.push((f.at, 4)),
            }
        }
        plain.sort();
        references.sort();
        let sizes = plain.iter().flat_map(|(at, size)| [*at, *size]);
        let all: Vec<u32> = std::iter::once(plain.len() as u32).chain(sizes).chain(references).collect();
        let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray("[I".into()))];
        for (n, v) in (0..).zip(all) {
            code.extend([Dup(1, 0), Const(n), Const(v as i64), PutElement(Element::Int)]);
        }
        code
    }
}
