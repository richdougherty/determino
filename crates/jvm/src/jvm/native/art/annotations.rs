//! Annotations on Android, whose runtime makes them from what the DEX file has: each that is asked for anew, by
//! `AnnotationFactory`, of one `AnnotationMember` for each thing that it says.

use super::{OfRecord, Tell};
use crate::guest::{stop, Stop};
use crate::jvm::classfile::{ClassFile, Const, Member};
use crate::jvm::link::{call, class_in, types, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::reflect::{box_of, type_of};
use crate::jvm::{Element, Handler, If, Ins, Jvm, Ref, Ty};
use serde::{Deserialize, Serialize};
use Ins::*;

const ANNOTATION: &str = "java/lang/annotation/Annotation";
const CLASS: &str = "java/lang/Class";
const MEMBER: &str = "libcore/reflect/AnnotationMember";
const FACTORY: &str = "libcore/reflect/AnnotationFactory";

/// What has them: with its place in the class, but for the class itself.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Whose {
    Class,
    Field,
    Method,
}

/// A value, as it stands in the file.
#[derive(Clone, PartialEq, Debug)]
enum Says {
    /// By the letter of its type.
    Number(char, i64),
    Text(String),
    /// The class that has the constant, and its name.
    Enum(String, String),
    Class(String),
    Annotation(Annotation),
    Array(Vec<Says>),
}

#[derive(Clone, PartialEq, Debug)]
struct Annotation {
    descriptor: String,
    says: Vec<(String, Says)>,
}

struct Bytes<'a> {
    file: &'a ClassFile,
    left: &'a [u8],
}

impl Bytes<'_> {
    fn one(&mut self) -> Result<u8, Stop> {
        let (first, left) = self.left.split_first().ok_or_else(|| Stop("an annotation that is cut off".into()))?;
        self.left = left;
        Ok(*first)
    }

    fn two(&mut self) -> Result<u16, Stop> {
        Ok(u16::from_be_bytes([self.one()?, self.one()?]))
    }

    fn text(&mut self) -> Result<String, Stop> {
        let n = self.two()?;
        Ok(self.file.text(n)?.to_string())
    }

    fn all(&mut self) -> Result<Vec<Annotation>, Stop> {
        (0..self.two()?).map(|_| self.annotation()).collect()
    }

    fn annotation(&mut self) -> Result<Annotation, Stop> {
        let descriptor = self.text()?;
        let says = (0..self.two()?).map(|_| Ok((self.text()?, self.says()?))).collect::<Result<_, Stop>>()?;
        Ok(Annotation { descriptor, says })
    }

    fn says(&mut self) -> Result<Says, Stop> {
        Ok(match self.one()? {
            b's' => Says::Text(self.text()?),
            b'c' => Says::Class(self.text()?),
            b'e' => Says::Enum(self.text()?, self.text()?),
            b'@' => Says::Annotation(self.annotation()?),
            b'[' => Says::Array((0..self.two()?).map(|_| self.says()).collect::<Result<_, _>>()?),
            letter => {
                let n = self.two()?;
                Says::Number(
                    letter as char,
                    match self.file.get(n)? {
                        Const::Int(n) => *n as i64,
                        Const::Long(n) => *n,
                        Const::Float(n) => *n as i32 as i64,
                        Const::Double(n) => *n as i64,
                        c => return stop(format!("an annotation with {c:?}")),
                    },
                )
            }
        })
    }
}

fn read(file: &ClassFile, bytes: &Option<Vec<u8>>) -> Result<Vec<Annotation>, Stop> {
    bytes.as_ref().map_or(Ok(vec![]), |b| Bytes { file, left: b }.all())
}

impl Jvm {
    /// The member of this class that is asked about. None for the class.
    fn member_told(file: &ClassFile, slot: u32, of: Whose) -> Option<&Member> {
        match of {
            Whose::Class => None,
            Whose::Field => file.fields.get(slot as usize),
            Whose::Method => file.methods.get(slot as usize),
        }
    }

    fn annotations_of(file: &ClassFile, slot: u32, of: Whose) -> Result<Vec<Annotation>, Stop> {
        read(file, Jvm::member_told(file, slot, of).map_or(&file.annotations, |m| &m.annotations[0]))
    }

    /// The arguments of a method, as many as are kept with the file, and how many the file leaves out at the front.
    fn annotations_of_arguments(file: &ClassFile, slot: u32) -> Result<(Vec<Vec<Annotation>>, usize), Stop> {
        let Some(m) = file.methods.get(slot as usize) else { return stop("a method that no class file has") };
        let Some(bytes) = &m.annotations[1] else { return Ok((vec![], 0)) };
        let mut r = Bytes { file, left: bytes };
        let all = (0..r.one()?).map(|_| r.all()).collect::<Result<Vec<_>, _>>()?;
        // A constructor's may be without what the compiler added.
        let plain =
            m.name == "<init>" && file.enclosing.as_ref().is_none_or(|e| e.1.is_none()) && file.flags & 0x4000 == 0;
        let left_out = if plain { types(&m.descriptor).0.len().saturating_sub(all.len()) } else { 0 };
        Ok((all, left_out))
    }

    /// What a made method does for one of `Tell`'s about annotations. The locals: what is asked with it, if anything.
    pub(super) fn art_tells_of_annotations(&mut self, c: u32, slot: u32, tell: Tell) -> Result<Vec<Ins>, Stop> {
        let Some(file) = self.classes[c as usize].file.clone() else {
            // An array, or a primitive type.
            return Ok(match tell {
                Tell::Annotations(_) => {
                    vec![Const(0), self.refer(Ref::NewArray(format!("[L{ANNOTATION};"))), ReturnValue]
                }
                _ => vec![Const(0), ReturnValue],
            });
        };
        let m = match tell {
            Tell::Annotations(of) | Tell::Annotation(of) | Tell::IsAnnotated(of) | Tell::Signature(of) => {
                Jvm::member_told(&file, slot, of)
            }
            _ => file.methods.get(slot as usize),
        };
        let mut code = Code::new(&[]);
        match tell {
            Tell::Signature(_) => {
                let n = m.map_or(file.signature, |m| m.signature);
                if n == 0 {
                    return Ok(vec![Const(0), ReturnValue]);
                }
                let text = file.text(n)?.to_string();
                code.add(&self.texts(1, &[(0, &text)]));
            }
            Tell::Annotations(of) => {
                let all = Jvm::annotations_of(&file, slot, of)?;
                let all = self.array_of_annotations(c, &all);
                code.add(&all).add(&[ReturnValue]);
            }
            Tell::Annotation(of) => {
                let all = Jvm::annotations_of(&file, slot, of)?;
                self.one_annotation(&mut code, c, &all, 0, 0);
                code.add(&[Const(0), ReturnValue]);
            }
            Tell::IsAnnotated(of) => {
                for (n, a) in (0u32..).zip(&Jvm::annotations_of(&file, slot, of)?) {
                    let of = self.class_of_annotation(c, &a.descriptor);
                    code.add(&[of, Local(0), IfTwo(self::If::Ne, label(n)), Const(1), ReturnValue]).mark(n);
                }
                code.add(&[Const(0), ReturnValue]);
            }
            Tell::OfArguments => {
                let (all, left_out) = Jvm::annotations_of_arguments(&file, slot)?;
                if all.is_empty() {
                    return Ok(vec![Const(0), ReturnValue]);
                }
                let arrays = self.refer(Ref::NewArray(format!("[[L{ANNOTATION};")));
                code.add(&[Const((left_out + all.len()) as i64), arrays, SetLocal(0)]);
                for n in 0..left_out + all.len() {
                    let one = self.array_of_annotations(c, n.checked_sub(left_out).map_or(&[], |n| &all[n]));
                    code.add(&[Local(0), Const(n as i64)]).add(&one).add(&[PutElement(Element::Reference)]);
                }
                code.add(&[Local(0), ReturnValue]);
            }
            Tell::OfArgument => {
                // Local 0: which; 1: the class of the annotation.
                let Some(m) = m else { return stop("a method that no class file has") };
                let (all, left_out) = Jvm::annotations_of_arguments(&file, slot)?;
                let count = types(&m.descriptor).0.len();
                let text = "java/lang/String";
                let of = self.external(c, &format!("{}{}", m.name, m.descriptor));
                code.add(&[Local(0), If(self::If::Lt, label(1)), Local(0), Const(count as i64)]);
                code.add(&[IfTwo(self::If::Lt, label(0))]).mark(1);
                let concat = self.refer(call(VIRTUAL, text, "concat(Ljava/lang/String;)Ljava/lang/String;"));
                const ILLEGAL: &str = "java/lang/IllegalArgumentException";
                code.add(&[self.refer(Ref::New(ILLEGAL.into())), Dup(1, 0)]);
                code.add(&[self.refer(Ref::Text("Illegal parameterIndex ".into())), Local(0)]);
                code.add(&[self.refer(call(STATICALLY, text, "valueOf(I)Ljava/lang/String;")), concat]);
                let rest = format!(" for {of}, parameter_count is {count}");
                code.add(&[self.refer(Ref::Text(rest)), concat]);
                code.add(&[self.refer(call(SPECIAL, ILLEGAL, "<init>(Ljava/lang/String;)V")), Throw]).mark(0);
                for (n, all) in all.iter().enumerate() {
                    let next = 2 + n as u32;
                    code.add(&[Local(0), Const((n + left_out) as i64), IfTwo(self::If::Ne, label(next))]);
                    self.one_annotation(&mut code, c, all, 1, 1000 * (n as u32 + 1));
                    code.mark(next);
                }
                code.add(&[Const(0), ReturnValue]);
            }
            Tell::Default => {
                let Some((m, bytes)) = m.and_then(|m| Some((m, m.annotations[2].as_ref()?))) else {
                    return Ok(vec![Const(0), ReturnValue]);
                };
                let says = Bytes { file: &file, left: bytes }.says()?;
                let gives = self.mirror_of(types(&self.types_seen(c, &m.descriptor)).1);
                code.add(&[gives, SetLocal(0)]);
                let value = self.value_said(c, &says, 0);
                code.add(&value).add(&[ReturnValue]);
            }
            Tell::Parameters => {
                // Local 0: the method.
                const PARAMETER: &str = "java/lang/reflect/Parameter";
                let Some(all) = m.and_then(|m| m.parameters.clone()) else {
                    return Ok(vec![Const(0), ReturnValue]);
                };
                let init = "<init>(Ljava/lang/String;ILjava/lang/reflect/Executable;I)V";
                let init = self.refer(call(SPECIAL, PARAMETER, init));
                code.add(&[Const(all.len() as i64), self.refer(Ref::NewArray(format!("[L{PARAMETER};"))), SetLocal(1)]);
                for (n, (name, flags)) in (0..).zip(all) {
                    let name = match name {
                        0 => Const(0),
                        n => self.refer(Ref::Text(file.text(n)?.to_string())),
                    };
                    code.add(&[Local(1), Const(n), self.refer(Ref::New(PARAMETER.into())), Dup(1, 0), name]);
                    code.add(&[Const(flags as i64), Local(0), Const(n), init, PutElement(Element::Reference)]);
                }
                code.add(&[Local(1), ReturnValue]);
            }
            Tell::Nest { host: true } => {
                let host = file.nest_host.as_ref().map(|h| self.refer(Ref::Mirror(self.seen(c, h))));
                code.add(&[host.unwrap_or(Const(0)), ReturnValue]);
            }
            Tell::Nest { .. } | Tell::Permitted => {
                let all =
                    if tell == Tell::Permitted { file.permitted.clone() } else { Some(file.nest_members.clone()) };
                let Some(all) = all.filter(|a| tell == Tell::Permitted || !a.is_empty()) else {
                    return Ok(vec![Const(0), ReturnValue]);
                };
                code.add(&[
                    Const(all.len() as i64),
                    self.refer(Ref::NewArray("[Ljava/lang/Class;".into())),
                    SetLocal(0),
                ]);
                for (n, name) in (0..).zip(all) {
                    let one = self.refer(Ref::Mirror(self.seen(c, &name)));
                    code.add(&[Local(0), Const(n), one, PutElement(Element::Reference)]);
                }
                code.add(&[Local(0), ReturnValue]);
            }
            Tell::OfRecord(what) => {
                if !file.record {
                    return Ok(vec![Const(0), ReturnValue]);
                }
                let parts = file.parts.clone();
                let array = match what {
                    OfRecord::Names => "[Ljava/lang/String;",
                    OfRecord::Types => "[Ljava/lang/Class;",
                    OfRecord::Signatures => "[Ldalvik/annotation/Signature;",
                    OfRecord::Visibilities => "[[B",
                    OfRecord::Annotations => "[[Ljava/lang/annotation/Annotation;",
                };
                // Simple: the DEX file leaves out those that no part has, and here the array is there.
                code.add(&[Const(parts.len() as i64), self.refer(Ref::NewArray(array.into())), SetLocal(1)]);
                for (n, part) in (0..).zip(&parts) {
                    let seen = read(&file, &part.annotations[0])?;
                    code.add(&[Local(1), Const(n)]);
                    match what {
                        OfRecord::Names => code.add(&[self.refer(Ref::Text(part.name.clone()))]),
                        OfRecord::Types => code.add(&[self.mirror_of(&self.types_seen(c, &part.descriptor))]),
                        OfRecord::Signatures if part.signature == 0 => code.add(&[Const(0)]),
                        OfRecord::Signatures => {
                            let text = Says::Array(vec![Says::Text(file.text(part.signature)?.to_string())]);
                            let descriptor = "Ldalvik/annotation/Signature;".into();
                            let made = self
                                .makes_annotation(c, &Annotation { descriptor, says: vec![("value".into(), text)] });
                            code.add(&[Call(made)])
                        }
                        OfRecord::Annotations => code.add(&self.array_of_annotations(c, &seen)),
                        OfRecord::Visibilities => {
                            let new = self.refer(Ref::NewArray("[B".into()));
                            code.add(&[Const(seen.len() as i64), new]);
                            for i in 0..seen.len() as i64 {
                                code.add(&[Dup(1, 0), Const(i), Const(1), PutElement(Element::Byte)]);
                            }
                            &mut code
                        }
                    };
                    code.add(&[PutElement(Element::Reference)]);
                }
                code.add(&[Local(1), ReturnValue]);
            }
            _ => unreachable!("not of annotations"),
        }
        Ok(code.end())
    }

    /// The array of these, without those that the runtime can't make.
    fn array_of_annotations(&mut self, c: u32, all: &[Annotation]) -> Vec<Ins> {
        let of = self.refer(Ref::NewArray(format!("[L{ANNOTATION};")));
        if all.is_empty() {
            return vec![Const(0), of];
        }
        let made: Vec<_> = all.iter().map(|a| self.makes_annotation(c, a)).collect();
        let name = format!("the annotations {} for {}", self.methods.len(), self.classes[c as usize].name);
        // Local 0: the array; 1: how many are in it; 2: the next one, and later the shorter array.
        let mut code = Code::new(&[Const(all.len() as i64), of, SetLocal(0), Const(0), SetLocal(1)]);
        for (n, m) in (0u32..).zip(made) {
            code.add(&[Call(m), SetLocal(2), Local(2), If(self::If::Eq, label(n))]);
            code.add(&[Local(0), Local(1), Local(2), PutElement(Element::Reference), Inc(1, 1)]).mark(n);
        }
        let copies = "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V";
        code.add(&[Local(1), Const(all.len() as i64), IfTwo(self::If::Ne, label(900)), Local(0), ReturnValue])
            .mark(900);
        code.add(&[Local(1), of, SetLocal(2), Local(0), Const(0), Local(2), Const(0), Local(1)]);
        code.add(&[self.refer(call(STATICALLY, "java/lang/System", copies)), Local(2), ReturnValue]);
        vec![Call(self.made_unnamed(&name, 0, 3, code.end()))]
    }

    /// Returns the one of these whose class is in this local, and goes on if there is none.
    fn one_annotation(&mut self, code: &mut Code, c: u32, all: &[Annotation], local: u16, marks: u32) {
        for (n, a) in (marks..).zip(all) {
            let (of, make) = (self.class_of_annotation(c, &a.descriptor), self.makes_annotation(c, a));
            code.add(&[of, Local(local), IfTwo(self::If::Ne, label(n)), Call(make), ReturnValue]).mark(n);
        }
    }

    /// The class of an annotation, or null if it can't be found.
    fn class_of_annotation(&mut self, c: u32, descriptor: &str) -> Ins {
        let class = self.seen(c, class_in(descriptor));
        let name = format!("the annotation's class {class}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        let mirror = self.refer(Ref::Mirror(class));
        let m = self.made(&name, 0, 0, vec![mirror, ReturnValue, Const(0), ReturnValue]);
        self.methods[m as usize].handlers.push(Handler { from: 0, to: 1, at: 2, class: None });
        Call(m)
    }

    /// A method that makes it, or gives null if its class or a method of that isn't there.
    fn makes_annotation(&mut self, c: u32, a: &Annotation) -> u32 {
        let class = self.class_of_annotation(c, &a.descriptor);
        let name =
            format!("the annotation {} {} for {}", self.methods.len(), a.descriptor, self.classes[c as usize].name);
        let find = "getDeclaredMethodInternal(Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;";
        let find = self.refer(call(SPECIAL, CLASS, find));
        let none = self.refer(Ref::NewArray("[Ljava/lang/Class;".into()));
        let gives = call(VIRTUAL, "java/lang/reflect/Method", "getReturnType()Ljava/lang/Class;");
        let gives = self.refer(gives);
        let init = "<init>(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/reflect/Method;)V";
        let (init, new) = (self.refer(call(SPECIAL, MEMBER, init)), self.refer(Ref::New(MEMBER.into())));
        // Local 0: the class; 1: the members; 2: a method; 3: what it gives; 4: the value.
        let mut code = Code::new(&[class, SetLocal(0), Local(0), If(self::If::Eq, label(0))]);
        if a.says.is_empty() {
            code.add(&[Const(0), SetLocal(1)]);
        } else {
            code.add(&[Const(a.says.len() as i64), self.refer(Ref::NewArray(format!("[L{MEMBER};"))), SetLocal(1)]);
        }
        for (n, (what, says)) in (0..).zip(&a.says) {
            let what = self.refer(Ref::Text(what.clone()));
            code.add(&[Local(0), what, Const(0), none, find, SetLocal(2), Local(2), If(self::If::Eq, label(0))]);
            code.add(&[Local(2), gives, SetLocal(3)]).add(&self.value_said(c, says, 3)).add(&[SetLocal(4)]);
            if matches!(says, Says::Annotation(_)) {
                code.add(&[Local(4), If(self::If::Eq, label(0))]);
            }
            code.add(&[Local(1), Const(n), new, Dup(1, 0), what, Local(4), Local(3), Local(2), init]);
            code.add(&[PutElement(Element::Reference)]);
        }
        let make = format!("createAnnotation(Ljava/lang/Class;[L{MEMBER};)L{ANNOTATION};");
        code.add(&[Local(0), Local(1), self.refer(call(STATICALLY, FACTORY, &make)), ReturnValue]);
        code.mark(0).add(&[Const(0), ReturnValue]);
        self.made_unnamed(&name, 0, 5, code.end())
    }

    /// Leaves it on the stack as an object. The class of the array, if it is one, is in this local.
    fn value_said(&mut self, c: u32, says: &Says, kind: u16) -> Vec<Ins> {
        match says {
            Says::Number(letter, n) => {
                let d = letter.to_string();
                let (holder, _) = box_of(&d).expect("a primitive");
                let put_in = self.refer(call(STATICALLY, holder, &format!("valueOf({d})L{holder};")));
                let wide = matches!(type_of(&d), Ty::Long | Ty::Double);
                vec![if wide { ConstWide(*n) } else { Const(*n) }, put_in]
            }
            Says::Text(s) => vec![self.refer(Ref::Text(s.clone()))],
            Says::Enum(descriptor, name) => {
                let class = self.seen(c, class_in(descriptor));
                vec![self.field_of(0xb2, &class, name, &self.types_seen(c, descriptor))]
            }
            Says::Annotation(a) => vec![Call(self.makes_annotation(c, a))],
            Says::Class(descriptor) => vec![self.class_said(c, descriptor)],
            Says::Array(all) => {
                let name = format!("the values {} for {}", self.methods.len(), self.classes[c as usize].name);
                let holds = self.refer(call(VIRTUAL, CLASS, "getComponentType()Ljava/lang/Class;"));
                // Local 0: the array.
                let mut code = Code::new(&[Local(0), holds, Const(all.len() as i64), ArrayOfClass, SetLocal(0)]);
                for (n, says) in (0..).zip(all) {
                    code.add(&[Local(0), Const(n)]);
                    if let Says::Number(letter, n) = says {
                        let of = Element::of(&letter.to_string());
                        let wide = matches!(type_of(&letter.to_string()), Ty::Long | Ty::Double);
                        code.add(&[if wide { ConstWide(*n) } else { Const(*n) }, PutElement(of)]);
                    } else {
                        code.add(&self.value_said(c, says, 0)).add(&[PutElement(Element::Reference)]);
                    }
                }
                code.add(&[Local(0), ReturnValue]);
                vec![Local(kind), Call(self.made_unnamed(&name, 1, 1, code.end()))]
            }
        }
    }

    /// A class; or, where there is none, what would be thrown for it, which is thrown once it is asked for.
    fn class_said(&mut self, c: u32, descriptor: &str) -> Ins {
        let seen = self.types_seen(c, descriptor);
        let name = format!("the class {seen} that an annotation names");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Call(*m);
        }
        const ABSENT: &str = "java/lang/TypeNotPresentException";
        let mirror = self.mirror_of(&seen);
        let code = vec![
            mirror,
            ReturnValue,
            SetLocal(0),
            self.refer(Ref::New(ABSENT.into())),
            Dup(1, 0),
            self.refer(Ref::Text(descriptor.into())),
            Local(0),
            self.refer(call(SPECIAL, ABSENT, "<init>(Ljava/lang/String;Ljava/lang/Throwable;)V")),
            ReturnValue,
        ];
        let m = self.made(&name, 0, 1, code);
        self.methods[m as usize].handlers.push(Handler { from: 0, to: 1, at: 2, class: None });
        Call(m)
    }
}
