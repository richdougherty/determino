//! The objects of `java.lang.reflect`, and what they ask the runtime of the member that they are for.

use super::{Tell, EXECUTABLE, FIELD};
use crate::jvm::android::dalvik::DECLARED_SYNCHRONIZED;
use crate::jvm::classfile::Member;
use crate::jvm::link::{types, ABSTRACT, STATIC};
use crate::jvm::native::art::annotations::Whose;
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Element, If, Ins, Jvm, Ref};
use Ins::*;

const PRIVATE: u16 = 2;

impl Jvm {
    /// The places of a class's fields in the order of their numbers in the DEX file, which go by the names there, and then
    /// by the types.
    pub(crate) fn fields_by_number(&self, c: u32) -> Vec<usize> {
        let fields = self.classes[c as usize].file.as_ref().map_or(&[][..], |f| &f.fields);
        let mut all: Vec<_> = (0..fields.len()).collect();
        all.sort_by_key(|i| (fields[*i].name.encode_utf16().collect::<Vec<_>>(), fields[*i].descriptor.clone()));
        all
    }

    /// As `fields_of` does it, with what Android's objects have: the JVM sets their fields without a constructor.
    pub(crate) fn art_fields(&mut self, c: u32, public: bool) -> u32 {
        let name = format!("the {}fields of {}", if public { "public " } else { "" }, self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let k = &self.classes[c as usize];
        let own = |m: &crate::jvm::classfile::Member| {
            let is_static = m.flags & 8 != 0;
            let all = if is_static { &k.statics } else { &k.fields };
            let at = all.iter().rfind(|f| f.name == m.name && f.descriptor == m.descriptor).map_or(0, |f| f.at);
            if is_static {
                self.offset_of_static(c, at)
            } else {
                at
            }
        };
        let fields = k.file.as_ref().map_or(&[][..], |f| &f.fields);
        let all = self.fields_by_number(c).into_iter().map(|i| (i, &fields[i]));
        let all = all.filter(|(_, m)| !public || m.flags & 1 != 0);
        let all: Vec<_> = all.map(|(i, m)| (i, m.flags, own(m), m.descriptor.clone())).collect();
        let mirror = Const(self.mirror(c));
        let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray(format!("[L{FIELD};")))];
        for (n, (slot, flags, at, descriptor)) in all.into_iter().enumerate() {
            let of = self.mirror_of(&self.types_seen(c, &descriptor));
            let class = "Ljava/lang/Class;";
            code.extend([Dup(1, 0), Const(n as i64), self.refer(Ref::New(FIELD.into()))]);
            for (field, d, value) in [
                ("accessFlags", "I", Const(flags as i64)),
                ("declaringClass", class, mirror),
                ("artFieldIndex", "I", Const(slot as i64)),
                ("offset", "I", Const(at as i64)),
                ("type", class, of),
            ] {
                code.extend([Dup(1, 0), value, self.put(FIELD, field, d)]);
            }
            code.push(PutElement(Element::Reference));
        }
        code.push(ReturnValue);
        self.made(&name, 0, 0, code)
    }

    /// A method's flags with Android's own: that it has code in an interface, and that the program says `synchronized`.
    pub(crate) fn art_flags(&self, c: u32, m: &Member) -> i64 {
        let of_interface = self.is_interface(c) && m.flags & (STATIC | PRIVATE | ABSTRACT) == 0;
        // D8 doesn't say it of native ones, and reflection doesn't either then.
        let synchronized = m.code.as_ref().is_some_and(|c| c.synchronized);
        let own = [(of_interface, 0x40_0000), (synchronized, DECLARED_SYNCHRONIZED as i64)];
        own.iter().filter(|o| o.0).fold(m.flags as i64, |all, o| all | o.1)
    }

    /// A new Method or Constructor for the one at this place of the class.
    pub(crate) fn method_object(&mut self, c: u32, slot: u32, of: &str, flags: i64) -> Vec<Ins> {
        let mirror = Const(self.mirror(c));
        let mut code = vec![self.refer(Ref::New(of.into()))];
        for (field, d, value) in [
            ("accessFlags", "I", Const(flags)),
            ("declaringClass", "Ljava/lang/Class;", mirror),
            ("declaringClassOfOverriddenMethod", "Ljava/lang/Class;", mirror),
            ("dexMethodIndex", "I", Const(slot as i64)),
        ] {
            code.extend([Dup(1, 0), value, self.put(EXECUTABLE, field, d)]);
        }
        // Simple: a number that only stands for the address.
        let m = self.classes[c as usize].file.as_ref().map(|f| &f.methods[slot as usize]);
        let m = m.map(|m| format!("{}.{}{}", self.classes[c as usize].name, m.name, m.descriptor));
        let number = m.and_then(|m| self.method_names.get(m.as_str())).map_or(0, |m| *m as i64 + 1);
        code.extend([Dup(1, 0), ConstWide(number), self.put(EXECUTABLE, "artMethod", "J")]);
        code
    }

    /// The same of methods or constructors.
    pub(crate) fn art_methods(&mut self, c: u32, constructors: bool, public: bool) -> u32 {
        let what = if constructors { "constructors" } else { "methods" };
        let of = if constructors { "java/lang/reflect/Constructor" } else { "java/lang/reflect/Method" };
        let name = format!("the {}{what} of {}", if public { "public " } else { "" }, self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let mine = |n: &str| if constructors { n == "<init>" } else { !n.starts_with('<') };
        let all = self.classes[c as usize].file.iter().flat_map(|f| f.methods.iter().enumerate());
        let all = all.filter(|(_, m)| mine(&m.name) && (!public || m.flags & 1 != 0));
        let all: Vec<_> = all.map(|(i, m)| (i as i64, self.art_flags(c, m))).collect();
        let mut code = vec![Const(all.len() as i64), self.refer(Ref::NewArray(format!("[L{of};")))];
        for (n, (slot, flags)) in all.into_iter().enumerate() {
            code.extend([Dup(1, 0), Const(n as i64)]);
            code.extend(self.method_object(c, slot as u32, of, flags));
            code.push(PutElement(Element::Reference));
        }
        code.push(ReturnValue);
        self.made(&name, 0, 0, code)
    }

    pub(crate) fn art_tells(&mut self, c: u32, slot: u32, tell: Tell) -> Result<u32, crate::guest::Stop> {
        let name = format!("what {tell:?} is of {slot} in {}", self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Ok(*m);
        }
        // With how many arguments.
        let of_annotations = match tell {
            Tell::Annotations(_) | Tell::Signature(_) | Tell::OfArguments | Tell::Default => Some(0),
            Tell::Nest { .. } | Tell::Permitted => Some(0),
            Tell::Annotation(_) | Tell::IsAnnotated(_) | Tell::Parameters | Tell::OfRecord(_) => Some(1),
            Tell::OfArgument => Some(2),
            _ => None,
        };
        if let Some(arguments) = of_annotations {
            let code = self.art_tells_of_annotations(c, slot, tell)?;
            return Ok(self.made(&name, arguments, arguments + 2, code));
        }
        let file = self.classes[c as usize].file.clone();
        let all = file.as_ref().map(|f| if tell == Tell::FieldName { &f.fields } else { &f.methods });
        let Some((file, m)) = file.as_ref().zip(all.and_then(|a| a.get(slot as usize))) else {
            return crate::guest::stop("a member by reflection that no class file has");
        };
        let descriptor = self.types_seen(c, &m.descriptor);
        let (takes, gives) = types(&descriptor);
        let mut code = match tell {
            Tell::FieldName | Tell::MethodName => vec![self.refer(Ref::Text(m.name.clone()))],
            Tell::Takes => self.mirrors(takes.iter().copied()),
            Tell::Count => vec![Const(takes.len() as i64)],
            Tell::Gives => vec![self.mirror_of(gives)],
            Tell::Throws => {
                let thrown: Vec<_> = m.exceptions.iter().map(|e| file.text(*e).unwrap_or("")).collect();
                let thrown: Vec<_> = thrown.iter().map(|e| format!("L{};", self.seen(c, e))).collect();
                self.mirrors(thrown.iter().map(|e| e.as_str()))
            }
            _ => unreachable!("of annotations"),
        };
        code.push(ReturnValue);
        Ok(self.made(&name, 0, 0, code))
    }

    pub(super) fn art_member(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let of = if class == FIELD { FIELD } else { EXECUTABLE };
        let slot = if class == FIELD { "artFieldIndex" } else { "dexMethodIndex" };
        let asks = [Local(0), self.get(of, "declaringClass", "Ljava/lang/Class;"), Local(0), self.get(of, slot, "I")];
        match method {
            "invoke(Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;" => return Some(self.art_invokes(false)),
            "newInstance0([Ljava/lang/Object;)Ljava/lang/Object;" => return Some(self.art_invokes(true)),
            _ => {}
        }
        if let Some(code) = (class == FIELD).then(|| self.art_field_method(method)).flatten() {
            return Some(code);
        }
        let of = if class == FIELD { Whose::Field } else { Whose::Method };
        // With the class of an annotation.
        let with = |tell: Tell| Some([&[Local(1)][..], &asks, &[AndroidTells(tell), ReturnValue]].concat());
        match method.split_once('(')?.0 {
            "getAnnotationNative" if class != "java/lang/reflect/Parameter" => return with(Tell::Annotation(of)),
            "isAnnotationPresentNative" => return with(Tell::IsAnnotated(of)),
            "getParameters0" => {
                return Some([&[Local(0)][..], &asks, &[AndroidTells(Tell::Parameters), ReturnValue]].concat());
            }
            "getAnnotationNative" => {
                // Of a method's argument: local 0 is the method.
                let null = Call(self.thrower("java/lang/NullPointerException", Some("javaMethod == null".into())));
                let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), null]);
                code.mark(0).add(&[Local(1), Local(2)]).add(&asks);
                return Some(code.add(&[AndroidTells(Tell::OfArgument), ReturnValue]).end());
            }
            "compareMethodParametersInternal" => return Some(self.compares_parameters()),
            _ => {}
        }
        let tell = match method {
            "getDeclaredAnnotationsNative()[Ljava/lang/annotation/Annotation;" => Tell::Annotations(of),
            "getDeclaredAnnotations()[Ljava/lang/annotation/Annotation;" if class == FIELD => Tell::Annotations(of),
            "getSignatureAnnotation()[Ljava/lang/String;" => Tell::Signature(of),
            "getParameterAnnotationsNative()[[Ljava/lang/annotation/Annotation;" => Tell::OfArguments,
            "getDefaultValue()Ljava/lang/Object;" => Tell::Default,
            "getNameInternal()Ljava/lang/String;" => Tell::FieldName,
            "getMethodNameInternal()Ljava/lang/String;" => Tell::MethodName,
            "getParameterTypesInternal()[Ljava/lang/Class;" => Tell::Takes,
            "getParameterCountInternal()I" => Tell::Count,
            "getMethodReturnTypeInternal()Ljava/lang/Class;" => Tell::Gives,
            "getExceptionTypes()[Ljava/lang/Class;" => Tell::Throws,
            _ => return None,
        };
        Some([&asks[..], &[AndroidTells(tell), ReturnValue]].concat())
    }
}
