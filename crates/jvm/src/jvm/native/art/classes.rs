//! Native methods of `Class`, and what the runtime says of an array's class.

use super::{OfRecord, Tell, EXECUTABLE, FIELD, TEXT};
use crate::jvm::classfile::ClassFile;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::art::annotations::Whose;
use crate::jvm::native::files::{label, Code};
use crate::jvm::{About, Do, Element, If, Ins, Jvm, Ref, Ty};
use Ins::*;

impl Jvm {
    pub(super) fn art_class(&mut self, method: &str) -> Option<Vec<Ins>> {
        let tells = |tell: Tell| [Local(0), Const(0), AndroidTells(tell), ReturnValue];
        match method.split_once('(')?.0 {
            "getDeclaredAnnotation" => {
                let null = Call(self.thrower("java/lang/NullPointerException", Some("annotationClass".into())));
                let mut code = Code::new(&[Local(1), If(self::If::Ne, label(0)), null]);
                return Some(code.mark(0).add(&[Local(1)]).add(&tells(Tell::Annotation(Whose::Class))).end());
            }
            "isDeclaredAnnotationPresent" => {
                return Some([&[Local(1)][..], &tells(Tell::IsAnnotated(Whose::Class))].concat());
            }
            "getDeclaredAnnotations" => return Some(tells(Tell::Annotations(Whose::Class)).to_vec()),
            "getSignatureAnnotation" => return Some(tells(Tell::Signature(Whose::Class)).to_vec()),
            "getNestHostFromAnnotation" => return Some(tells(Tell::Nest { host: true }).to_vec()),
            "getNestMembersFromAnnotation" => return Some(tells(Tell::Nest { host: false }).to_vec()),
            "getPermittedSubclassesFromAnnotation" => return Some(tells(Tell::Permitted).to_vec()),
            "getRecordAnnotationElement" => {
                let equals = self.refer(call(VIRTUAL, TEXT, "equals(Ljava/lang/Object;)Z"));
                let mut code = Code::new(&[]);
                for (n, (name, tell)) in (0..).zip([
                    ("componentNames", OfRecord::Names),
                    ("componentTypes", OfRecord::Types),
                    ("componentSignatures", OfRecord::Signatures),
                    ("componentAnnotationVisibilities", OfRecord::Visibilities),
                    ("componentAnnotations", OfRecord::Annotations),
                ]) {
                    code.add(&[self.refer(Ref::Text(name.into())), Local(1), equals, If(self::If::Eq, label(n))]);
                    code.add(&[Local(2)]).add(&tells(Tell::OfRecord(tell))).mark(n);
                }
                return Some(code.add(&[Const(0), ReturnValue]).end());
            }
            // A class of values, as later versions of Java may have them.
            "isValue" => return Some(vec![Const(0), ReturnValue]),
            "getSimpleNameNative" => {
                let last = self.refer(call(VIRTUAL, TEXT, "lastIndexOf(I)I"));
                let rest = self.refer(call(VIRTUAL, TEXT, "substring(I)Ljava/lang/String;"));
                let name = self.refer(call(VIRTUAL, "java/lang/Class", "getName()Ljava/lang/String;"));
                let anonymous = self.refer(call(VIRTUAL, "java/lang/Class", "isAnonymousClass()Z"));
                let empty = self.refer(Ref::Text(String::new()));
                let mut code = Code::new(&[Local(0), AboutClass(About::SimpleName), SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Eq, label(0)), Local(1), ReturnValue]).mark(0);
                code.add(&[Local(0), anonymous, If(self::If::Eq, label(1)), empty, ReturnValue]).mark(1);
                code.add(&[Local(0), name, SetLocal(1), Local(1), Local(1), Const('.' as i64), last, Const(1)]);
                return Some(code.add(&[Do(Ty::Int, self::Do::Add), rest, ReturnValue]).end());
            }
            "ensureExtDataPresent0" => {
                const MORE: &str = "dalvik/system/ClassExt";
                let data = format!("L{MORE};");
                let (get, put) =
                    (self.get("java/lang/Class", "extData", &data), self.put("java/lang/Class", "extData", &data));
                let init = self.refer(call(SPECIAL, MORE, "<init>()V"));
                let mut code = Code::new(&[Local(0), get, If(self::If::Ne, label(0))]);
                code.add(&[Local(0), self.refer(Ref::New(MORE.into())), Dup(1, 0), init, put]).mark(0);
                return Some(code.add(&[Local(0), get, ReturnValue]).end());
            }
            _ => {}
        }
        Some(match method {
            "getDeclaredMethodInternal(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;" => {
                self.finds_by_name(false, 2)
            }
            "getDeclaredConstructorInternal([Ljava/lang/Class;)Ljava/lang/reflect/Constructor;" => {
                self.finds_by_name(true, 1)
            }
            "newInstance()Ljava/lang/Object;" => {
                vec![Local(0), Const(0), Ins::Wanted(super::members::Wants::News), ReturnValue]
            }
            "getPublicFieldRecursive(Ljava/lang/String;)Ljava/lang/reflect/Field;" => {
                // Each class's own, then those of its interfaces, then the class above it.
                let again = self.refer(call(SPECIAL, "java/lang/Class", method));
                let name = self.refer(call(VIRTUAL, FIELD, "getName()Ljava/lang/String;"));
                let equals = self.refer(call(VIRTUAL, TEXT, "equals(Ljava/lang/Object;)Z"));
                let above = self.refer(call(VIRTUAL, "java/lang/Class", "getSuperclass()Ljava/lang/Class;"));
                let next = |all: u16, i: u16, end: u32| {
                    let loaded = [Local(all), Local(i), GetElement(Element::Reference), SetLocal(4), Inc(i, 1)];
                    [&[Local(i), Local(all), Length, IfTwo(self::If::Ge, label(end))][..], &loaded].concat()
                };
                let mut code = Code::new(&[]);
                code.mark(0).add(&[Local(0), Const(1), FieldsOf, SetLocal(2), Const(0), SetLocal(3)]);
                code.mark(1).add(&next(2, 3, 2)).add(&[Local(4), name, Local(1), equals, If(self::If::Eq, label(1))]);
                code.add(&[Local(4), ReturnValue]);
                code.mark(2).add(&[Local(0), AboutClass(About::Interfaces), SetLocal(2), Const(0), SetLocal(3)]);
                code.mark(3).add(&next(2, 3, 4)).add(&[Local(4), Local(1), again, SetLocal(5), Local(5)]);
                code.add(&[If(self::If::Eq, label(3)), Local(5), ReturnValue]);
                code.mark(4).add(&[Local(0), above, SetLocal(0), Local(0), If(self::If::Ne, label(0))]);
                code.add(&[Const(0), ReturnValue]).end()
            }
            "getDeclaringClass()Ljava/lang/Class;" => vec![Local(0), AboutClass(About::Declaring), ReturnValue],
            "getEnclosingClass()Ljava/lang/Class;" => {
                let mut code = Code::new(&[Local(0), AboutClass(About::Enclosing), SetLocal(1), Local(1)]);
                code.add(&[
                    If(self::If::Eq, label(0)),
                    Local(1),
                    Const(0),
                    GetElement(Element::Reference),
                    ReturnValue,
                ]);
                code.mark(0).add(&[Local(0), AboutClass(About::Declaring), ReturnValue]).end()
            }
            "getInnerClassName()Ljava/lang/String;" => vec![Local(0), AboutClass(About::SimpleName), ReturnValue],
            "getInnerClassFlags(I)I" => vec![Local(0), Modifiers, ReturnValue],
            "getDeclaredClasses()[Ljava/lang/Class;" => vec![Local(0), AboutClass(About::Declared), ReturnValue],
            "isAnonymousClass()Z" => {
                let mut code = Code::new(&[Local(0), AboutClass(About::Enclosing), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), AboutClass(About::SimpleName), If(self::If::Ne, label(0)), Const(1), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "getNameNative()Ljava/lang/String;" => vec![Local(0), ClassName, ReturnValue],
            "getInterfacesInternal()[Ljava/lang/Class;" => vec![Local(0), AboutClass(About::Interfaces), ReturnValue],
            "getDeclaredFields()[Ljava/lang/reflect/Field;" => vec![Local(0), Const(0), FieldsOf, ReturnValue],
            "getDeclaredFieldsUnchecked(Z)[Ljava/lang/reflect/Field;" => {
                vec![Local(0), Local(1), FieldsOf, ReturnValue]
            }
            "getPublicDeclaredFields()[Ljava/lang/reflect/Field;" => vec![Local(0), Const(1), FieldsOf, ReturnValue],
            "getDeclaredMethodsUnchecked(Z)[Ljava/lang/reflect/Method;" => {
                vec![Local(0), Local(1), MethodsOf(false), ReturnValue]
            }
            "getDeclaredConstructorsInternal(Z)[Ljava/lang/reflect/Constructor;" => {
                vec![Local(0), Local(1), MethodsOf(true), ReturnValue]
            }
            "getDeclaredField(Ljava/lang/String;)Ljava/lang/reflect/Field;" => {
                let name = self.refer(call(VIRTUAL, FIELD, "getName()Ljava/lang/String;"));
                let equals = self.refer(call(VIRTUAL, TEXT, "equals(Ljava/lang/Object;)Z"));
                let none = "java/lang/NoSuchFieldException";
                let mut code = Code::new(&[Local(0), Const(0), FieldsOf, SetLocal(2), Const(0), SetLocal(3)]);
                code.mark(0).add(&[Local(3), Local(2), Length, IfTwo(self::If::Ge, label(2))]);
                code.add(&[Local(2), Local(3), GetElement(Element::Reference), SetLocal(4), Local(4), name]);
                code.add(&[Local(1), equals, If(self::If::Eq, label(1)), Local(4), ReturnValue]);
                code.mark(1).add(&[Inc(3, 1), Goto(label(0))]);
                code.mark(2).add(&[self.refer(Ref::New(none.into())), Dup(1, 0), Local(1)]);
                code.add(&[self.refer(call(SPECIAL, none, "<init>(Ljava/lang/String;)V")), Throw]).end()
            }
            _ => return None,
        })
    }

    /// What Java's `getModifiers` says there of an array: what its class says of what it holds in the end.
    pub(crate) fn modifiers_of_arts_array(&self, c: u32) -> Option<i64> {
        let name = &self.classes[c as usize].name;
        let of = self.innermost(name)?;
        // 1: a primitive type's.
        let of = of.map_or(1, |f| f.inner_flags.unwrap_or(f.flags) as i64);
        Some((if of & 0x200 != 0 { of & !0x208 } else { of }) | 0x410)
    }

    /// What the runtime itself has for an array's class.
    pub(crate) fn art_flags_of_array(&self, name: &str) -> Option<i64> {
        Some(self.innermost(name)?.map_or(1, |f| f.flags as i64 & !0x200) | 0x410)
    }

    /// Of an array's class on Android the class of its elements. None within: a primitive type.
    fn innermost(&self, name: &str) -> Option<Option<&ClassFile>> {
        let of = name.trim_start_matches('[');
        if self.flavour != crate::jvm::Flavour::Art || of.len() == name.len() {
            return None;
        }
        let c = self.class_names.get(crate::jvm::link::class_in(of));
        Some(c.and_then(|c| self.classes[*c as usize].file.as_deref()))
    }

    /// Of the members that this gives, the one with the name in local 1, if it isn't a constructor's, and with the
    /// parameters in this local; rather one of the program's own than one of the compiler's. Uses locals from 4 on.
    fn finds_by_name(&mut self, constructors: bool, takes: u16) -> Vec<Ins> {
        let of = if constructors { "java/lang/reflect/Constructor" } else { "java/lang/reflect/Method" };
        let parameters = self.refer(call(VIRTUAL, of, "getParameterTypes()[Ljava/lang/Class;"));
        let same = call(STATICALLY, "java/util/Arrays", "equals([Ljava/lang/Object;[Ljava/lang/Object;)Z");
        let same = self.refer(same);
        let [all, i, one, found] = [4, 5, 6, 7];
        let mut code = Code::new(&[Const(0), SetLocal(found), Const(0), SetLocal(i), Local(0), Const(0)]);
        code.add(&[MethodsOf(constructors), SetLocal(all)]).mark(0);
        code.add(&[Local(i), Local(all), Length, IfTwo(self::If::Ge, label(1)), Local(all), Local(i)]);
        code.add(&[GetElement(Element::Reference), SetLocal(one), Inc(i, 1)]);
        if !constructors {
            let name = self.refer(call(VIRTUAL, of, "getName()Ljava/lang/String;"));
            let equals = self.refer(call(VIRTUAL, TEXT, "equals(Ljava/lang/Object;)Z"));
            code.add(&[Local(1), Local(one), name, equals, If(self::If::Eq, label(0))]);
        }
        code.add(&[
            Local(one),
            parameters,
            Local(takes),
            same,
            If(self::If::Eq, label(0)),
            Local(one),
            SetLocal(found),
        ]);
        let flags = self.get(EXECUTABLE, "accessFlags", "I");
        code.add(&[Local(one), flags, Const(0x1000), Do(Ty::Int, self::Do::And), If(self::If::Ne, label(0))]);
        code.mark(1).add(&[Local(found), ReturnValue]).end()
    }

    /// How many more types of arguments the first method has than the second, or the order of the first that differ.
    pub(super) fn compares_parameters(&mut self) -> Vec<Ins> {
        let takes = self.refer(call(VIRTUAL, EXECUTABLE, "getParameterTypesInternal()[Ljava/lang/Class;"));
        let compares = self.refer(call(VIRTUAL, TEXT, "compareTo(Ljava/lang/String;)I"));
        let one = |all: u16| [Local(all), Local(4), GetElement(Element::Reference), Descriptor];
        let mut code = Code::new(&[Local(0), takes, SetLocal(2), Local(1), takes, SetLocal(3), Const(0), SetLocal(4)]);
        code.add(&[Local(2), Length, Local(3), Length, Do(Ty::Int, self::Do::Sub), SetLocal(5), Local(5)]);
        code.add(&[If(self::If::Eq, label(0)), Local(5), ReturnValue]).mark(0);
        code.add(&[Local(4), Local(2), Length, IfTwo(self::If::Ge, label(1))]).add(&one(2)).add(&one(3));
        code.add(&[compares, SetLocal(5), Inc(4, 1), Local(5), If(self::If::Eq, label(0))]);
        code.add(&[Local(5), If(self::If::Lt, label(2)), Const(1), ReturnValue]).mark(2).add(&[Const(-1), ReturnValue]);
        code.mark(1).add(&[Const(0), ReturnValue]).end()
    }
}
