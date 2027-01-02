//! Code from a DEX file. A class is made a class file's, with constants of its own, and its methods' instructions, whose
//! registers are locals here, become the machine's own. What a class file says in attributes, a DEX file says in annotations
//! that only the runtime sees: `dalvik/annotation`.

use crate::guest::{stop, Stop};
use crate::jvm::classfile::{ClassFile, Code};
use crate::jvm::flavour::Flavour;
use crate::jvm::instructions::{Do, If, Ins, Narrow, Ty};
use crate::jvm::link::{asked_field, types};
use crate::jvm::link::{INTERFACE, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::{Element, Handler, Jvm, Method, Ref, Switch};
use crate::memory::hotspot::Stays;
use determino_dex::{decode, Annotation, Binary, Class, Cond, Dex, HandleKind, Insn, Invoke, Kind, Registers, Unary};
use determino_dex::{Value, Visible, Wrong};
use std::collections::BTreeMap;

fn told(w: Wrong) -> Stop {
    Stop(format!("a DEX file: {w}"))
}

/// The flag in the file of a method that the program says `synchronized` of.
pub(crate) const DECLARED_SYNCHRONIZED: u32 = 0x2_0000;

/// The constants of the class file that is written.
struct Constants<'a> {
    dex: &'a Dex,
    /// Their bytes, and how many there are.
    bytes: Vec<u8>,
    count: u32,
    /// Each with its bytes: none is there twice.
    places: BTreeMap<Vec<u8>, u16>,
    /// The bootstrap methods, as the attribute has them.
    bootstraps: Vec<Vec<u8>>,
}

fn two(n: usize) -> Result<[u8; 2], Stop> {
    match u16::try_from(n) {
        Ok(n) => Ok(n.to_be_bytes()),
        Err(_) => stop(format!("a class of a DEX file with {n} of something, more than a class file can have")),
    }
}

impl Constants<'_> {
    fn add(&mut self, tag: u8, of: &[&[u8]]) -> Result<u16, Stop> {
        let bytes = [&[tag][..], &of.concat()].concat();
        if let Some(n) = self.places.get(&bytes) {
            return Ok(*n);
        }
        let n = u16::from_be_bytes(two(self.count as usize + 1)?);
        self.count += if matches!(tag, 5 | 6) { 2 } else { 1 };
        self.bytes.extend(&bytes);
        self.places.insert(bytes, n);
        Ok(n)
    }

    fn units(&mut self, units: &[u16]) -> Result<u16, Stop> {
        let mut out = vec![];
        for u in units {
            let low = |shift: u32| 0x80 | (u >> shift) as u8 & 0x3f;
            match u {
                1..=0x7f => out.push(*u as u8),
                0 | 0x80..=0x7ff => out.extend([0xc0 | (u >> 6) as u8, low(0)]),
                _ => out.extend([0xe0 | (u >> 12) as u8, low(6), low(0)]),
            }
        }
        self.add(1, &[&two(out.len())?, &out])
    }

    fn text(&mut self, text: &str) -> Result<u16, Stop> {
        self.units(&text.encode_utf16().collect::<Vec<_>>())
    }

    fn name(&mut self, string: u32) -> Result<u16, Stop> {
        let units = self.dex.units(string).map_err(told)?;
        self.units(&units)
    }

    fn string(&mut self, string: u32) -> Result<u16, Stop> {
        let text = self.name(string)?;
        self.add(8, &[&text.to_be_bytes()])
    }

    fn descriptor(&mut self, ty: u32) -> Result<u16, Stop> {
        let text = self.dex.descriptor(ty).map_err(told)?;
        self.text(&text)
    }

    /// An array by its descriptor, and any other by its name alone.
    fn class(&mut self, ty: u32) -> Result<u16, Stop> {
        let descriptor = self.dex.descriptor(ty).map_err(told)?;
        if primitive(&descriptor).is_some() {
            return stop(format!("a DEX file that has the type {descriptor} where a class file can't"));
        }
        let name = descriptor.strip_prefix('L').and_then(|d| d.strip_suffix(';')).unwrap_or(&descriptor);
        let text = self.text(name)?;
        self.add(7, &[&text.to_be_bytes()])
    }

    fn method_type(&mut self, proto: u32) -> Result<u16, Stop> {
        let text = self.dex.method_type(proto).map_err(told)?;
        let text = self.text(&text)?;
        self.add(16, &[&text.to_be_bytes()])
    }

    fn pair(&mut self, tag: u8, a: u16, b: u16) -> Result<u16, Stop> {
        self.add(tag, &[&a.to_be_bytes(), &b.to_be_bytes()])
    }

    fn field(&mut self, field: u32) -> Result<u16, Stop> {
        let Some(f) = self.dex.fields.get(field as usize).copied() else {
            return stop(format!("a DEX file without its field {field}"));
        };
        let (class, name, ty) = (self.class(f.class as u32)?, self.name(f.name)?, self.descriptor(f.ty as u32)?);
        let named = self.pair(12, name, ty)?;
        self.pair(9, class, named)
    }

    /// As an interface's, or as a class's. `proto`: the types of the call, where the method takes any.
    fn method(&mut self, method: u32, as_interfaces: bool, proto: Option<u32>) -> Result<u16, Stop> {
        let Some(m) = self.dex.methods.get(method as usize).copied() else {
            return stop(format!("a DEX file without its method {method}"));
        };
        let (class, name) = (self.class(m.class as u32)?, self.name(m.name)?);
        let ty = self.dex.method_type(proto.unwrap_or(m.proto as u32)).map_err(told)?;
        let ty = self.text(&ty)?;
        let named = self.pair(12, name, ty)?;
        self.pair(if as_interfaces { 11 } else { 10 }, class, named)
    }

    fn handle(&mut self, handle: u32) -> Result<u16, Stop> {
        let Some(h) = self.dex.handles.get(handle as usize).copied() else {
            return stop(format!("a DEX file without its handle {handle}"));
        };
        let kind = match h.kind {
            HandleKind::InstanceGet => 1u8,
            HandleKind::StaticGet => 2,
            HandleKind::InstancePut => 3,
            HandleKind::StaticPut => 4,
            HandleKind::InvokeInstance => 5,
            HandleKind::InvokeStatic => 6,
            HandleKind::InvokeDirect => 7,
            HandleKind::InvokeConstructor => 8,
            HandleKind::InvokeInterface => 9,
        };
        let member = match kind {
            1..=4 => self.field(h.member as u32)?,
            _ => self.method(h.member as u32, kind == 9, None)?,
        };
        self.add(15, &[&[kind], &member.to_be_bytes()])
    }

    fn call_site(&mut self, site: u32) -> Result<u16, Stop> {
        let dex = self.dex;
        let Some([Value::MethodHandle(handle), Value::String(name), Value::MethodType(ty), rest @ ..]) =
            dex.call_sites.get(site as usize).map(|s| &s[..])
        else {
            return stop(format!("a DEX file whose call site {site} isn't one"));
        };
        let mut bootstrap = [self.handle(*handle)?.to_be_bytes(), two(rest.len())?].concat();
        for v in rest {
            bootstrap.extend(self.constant(v)?.to_be_bytes());
        }
        let n = self.bootstraps.iter().position(|b| *b == bootstrap).unwrap_or_else(|| {
            self.bootstraps.push(bootstrap);
            self.bootstraps.len() - 1
        });
        let ty = dex.method_type(*ty).map_err(told)?;
        let (name, ty) = (self.name(*name)?, self.text(&ty)?);
        let named = self.pair(12, name, ty)?;
        self.add(18, &[&two(n)?, &named.to_be_bytes()])
    }

    fn int(&mut self, v: i32) -> Result<u16, Stop> {
        self.add(3, &[&v.to_be_bytes()])
    }

    fn constant(&mut self, v: &Value) -> Result<u16, Stop> {
        match v {
            Value::Byte(v) => self.int(*v as i32),
            Value::Short(v) => self.int(*v as i32),
            Value::Char(v) => self.int(*v as i32),
            Value::Int(v) => self.int(*v),
            Value::Boolean(v) => self.int(*v as i32),
            Value::Float(v) => self.add(4, &[&v.to_bits().to_be_bytes()]),
            Value::Long(v) => self.add(5, &[&v.to_be_bytes()]),
            Value::Double(v) => self.add(6, &[&v.to_bits().to_be_bytes()]),
            Value::String(s) => self.string(*s),
            Value::Type(t) => self.class(*t),
            Value::MethodType(p) => self.method_type(*p),
            Value::MethodHandle(h) => self.handle(*h),
            other => stop(format!("a DEX file with the constant {other:?}")),
        }
    }

    /// What an annotation says, as a class file has it (JVMS 4.7.16.1).
    fn element(&mut self, v: &Value) -> Result<Vec<u8>, Stop> {
        let tagged = |tag: u8, n: u16| [&[tag][..], &n.to_be_bytes()].concat();
        Ok(match v {
            Value::String(s) => tagged(b's', self.name(*s)?),
            Value::Type(t) => tagged(b'c', self.descriptor(*t)?),
            Value::Enum(f) => {
                let Some(f) = self.dex.fields.get(*f as usize).copied() else {
                    return stop("an annotation's constant that isn't there");
                };
                [tagged(b'e', self.descriptor(f.ty as u32)?), self.name(f.name)?.to_be_bytes().to_vec()].concat()
            }
            Value::Array(all) => {
                let mut out = [&b"["[..], &two(all.len())?].concat();
                for v in all {
                    out.extend(self.element(v)?);
                }
                out
            }
            Value::Annotation(ty, says) => [b"@".to_vec(), self.annotation(*ty, says)?].concat(),
            other => {
                let tag = match other {
                    Value::Byte(_) => b'B',
                    Value::Short(_) => b'S',
                    Value::Char(_) => b'C',
                    Value::Int(_) => b'I',
                    Value::Boolean(_) => b'Z',
                    Value::Float(_) => b'F',
                    Value::Long(_) => b'J',
                    Value::Double(_) => b'D',
                    _ => return stop(format!("an annotation in a DEX file that says {other:?}")),
                };
                tagged(tag, self.constant(other)?)
            }
        })
    }

    fn annotation(&mut self, ty: u32, says: &[(u32, Value)]) -> Result<Vec<u8>, Stop> {
        let mut out = [self.descriptor(ty)?.to_be_bytes(), two(says.len())?].concat();
        for (name, v) in says {
            out.extend(self.name(*name)?.to_be_bytes());
            out.extend(self.element(v)?);
        }
        Ok(out)
    }

    /// Those that the program sees, if there are any.
    fn visible(&mut self, all: &[Annotation]) -> Result<Option<Vec<u8>>, Stop> {
        let all: Vec<_> = all.iter().filter(|a| a.visible == Visible::AtRuntime).collect();
        let mut out = two(all.len())?.to_vec();
        for a in &all {
            out.extend(self.annotation(a.ty, &a.says)?);
        }
        Ok((!all.is_empty()).then_some(out))
    }

    fn attribute(&mut self, out: &mut Attributes, name: &str, bytes: Vec<u8>) -> Result<(), Stop> {
        out.count += 1;
        out.bytes.extend(self.text(name)?.to_be_bytes());
        out.bytes.extend((bytes.len() as u32).to_be_bytes());
        out.bytes.extend(bytes);
        Ok(())
    }

    fn classes(&mut self, v: Option<&Value>) -> Result<Option<Vec<u8>>, Stop> {
        let Some(Value::Array(all)) = v else { return Ok(None) };
        let mut out = two(all.len())?.to_vec();
        for v in all {
            out.extend(self.constant(v)?.to_be_bytes());
        }
        Ok(Some(out))
    }

    /// What is said of a field or a method, but for its code.
    fn of_member(&mut self, out: &mut Attributes, all: &[Annotation]) -> Result<(), Stop> {
        let dex = self.dex;
        if let Some(bytes) = self.visible(all)? {
            self.attribute(out, "RuntimeVisibleAnnotations", bytes)?;
        }
        if let Some(signature) = signature(dex, all)? {
            let n = self.units(&signature)?;
            self.attribute(out, "Signature", n.to_be_bytes().to_vec())?;
        }
        if let Some(bytes) = self.classes(says(dex, all, "Throws", "value")?)? {
            self.attribute(out, "Exceptions", bytes)?;
        }
        let names = says(dex, all, "MethodParameters", "names")?;
        let flags = says(dex, all, "MethodParameters", "accessFlags")?;
        if let (Some(Value::Array(names)), Some(Value::Array(flags))) = (names, flags) {
            let mut bytes = vec![names.len() as u8];
            for (name, flags) in names.iter().zip(flags) {
                let name = if let Value::String(s) = name { self.name(*s)? } else { 0 };
                let flags = if let Value::Int(f) = flags { *f as u16 } else { 0 };
                bytes.extend([name.to_be_bytes(), flags.to_be_bytes()].concat());
            }
            self.attribute(out, "MethodParameters", bytes)?;
        }
        Ok(())
    }

    /// The instruction with this class's constants in place of the file's numbers.
    fn with_constants(&mut self, mut insn: Insn) -> Result<Insn, Stop> {
        if let Insn::ConstClass { to, ty } = insn {
            // A class file has no constant for the class of a primitive type.
            let descriptor = self.dex.descriptor(ty).map_err(told)?;
            if let Some(of) = primitive(&descriptor) {
                let (name, ty) = (self.text("TYPE")?, self.text("Ljava/lang/Class;")?);
                let (class, named) = (self.text(of)?, self.pair(12, name, ty)?);
                let class = self.add(7, &[&class.to_be_bytes()])?;
                return Ok(Insn::StaticGet { kind: Kind::Object, to, field: self.pair(9, class, named)? as u32 });
            }
        }
        match &mut insn {
            Insn::ConstString { string: n, .. } => *n = self.string(*n)? as u32,
            Insn::ConstClass { ty: n, .. }
            | Insn::CheckCast { ty: n, .. }
            | Insn::InstanceOf { ty: n, .. }
            | Insn::NewInstance { ty: n, .. }
            | Insn::NewArray { ty: n, .. }
            | Insn::FilledNewArray { ty: n, .. } => *n = self.class(*n)? as u32,
            Insn::ConstMethodHandle { handle: n, .. } => *n = self.handle(*n)? as u32,
            Insn::ConstMethodType { proto: n, .. } => *n = self.method_type(*n)? as u32,
            Insn::Get { field: n, .. }
            | Insn::Put { field: n, .. }
            | Insn::StaticGet { field: n, .. }
            | Insn::StaticPut { field: n, .. } => *n = self.field(*n)? as u32,
            Insn::Invoke { how, method: n, .. } => *n = self.method(*n, *how == Invoke::Interface, None)? as u32,
            Insn::InvokePolymorphic { method: n, proto, .. } => *n = self.method(*n, false, Some(*proto))? as u32,
            Insn::InvokeCustom { site: n, .. } => *n = self.call_site(*n)? as u32,
            _ => {}
        }
        Ok(insn)
    }

    fn code(&mut self, code: &determino_dex::Code) -> Result<Code, Stop> {
        let size = u16::from_be_bytes(two(code.units.len())?);
        let all = decode(&code.units).map_err(told)?;
        let all = all.into_iter().filter(|(_, i)| *i != Insn::Data);
        let dalvik = all.map(|(at, i)| Ok((at, self.with_constants(i)?))).collect::<Result<Vec<_>, Stop>>()?;
        let mut handlers = vec![];
        for t in &code.tries {
            for h in &t.handlers {
                let class = h.ty.map_or(Ok(0), |t| self.class(t))?;
                handlers.push([t.from as u16, (t.from + t.count as u32).min(size as u32) as u16, h.at as u16, class]);
            }
        }
        Ok(Code {
            stack: code.out,
            locals: code.registers,
            bytes: vec![],
            handlers,
            lines: code.lines.iter().map(|(at, line)| (*at as u16, *line as u16)).collect(),
            names: vec![],
            signatures: vec![],
            frames: None,
            dalvik: Some(dalvik),
            units: code.units.len(),
            synchronized: false,
            number: 0,
        })
    }
}

#[derive(Default)]
struct Attributes {
    count: usize,
    bytes: Vec<u8>,
}

impl Attributes {
    fn all(self) -> Result<Vec<u8>, Stop> {
        Ok([two(self.count)?.to_vec(), self.bytes].concat())
    }
}

/// What the annotation of this name for the runtime says under that name.
fn says<'a>(dex: &Dex, all: &'a [Annotation], name: &str, what: &str) -> Result<Option<&'a Value>, Stop> {
    for a in all.iter().filter(|a| a.visible == Visible::System) {
        let ty = dex.descriptor(a.ty).map_err(told)?;
        if ty.strip_prefix("Ldalvik/annotation/").and_then(|t| t.strip_suffix(';')) == Some(name) {
            for (n, v) in &a.says {
                if dex.name(*n).map_err(told)? == what {
                    return Ok(Some(v));
                }
            }
        }
    }
    Ok(None)
}

/// It is in parts.
fn signature(dex: &Dex, all: &[Annotation]) -> Result<Option<Vec<u16>>, Stop> {
    let Some(Value::Array(parts)) = says(dex, all, "Signature", "value")? else { return Ok(None) };
    joined(dex, parts).map(Some)
}

fn joined(dex: &Dex, parts: &[Value]) -> Result<Vec<u16>, Stop> {
    let mut out = vec![];
    for p in parts {
        if let Value::String(s) = p {
            out.extend(dex.units(*s).map_err(told)?);
        }
    }
    Ok(out)
}

impl ClassFile {
    /// The one class of a DEX file.
    pub fn in_dex(bytes: &[u8]) -> Result<ClassFile, Stop> {
        let dex = Dex::read(bytes).map_err(told)?;
        match &dex.classes[..] {
            [one] => ClassFile::of_dex(&dex, one),
            all => stop(format!("a DEX file with {} classes in the place of one", all.len())),
        }
    }

    /// A class file is written of all but the code, and is read as any other.
    pub fn of_dex(dex: &Dex, class: &Class) -> Result<ClassFile, Stop> {
        let mut c = Constants { dex, bytes: vec![], count: 0, places: BTreeMap::new(), bootstraps: vec![] };
        let this = c.class(class.ty)?;
        let mut out = (class.flags as u16).to_be_bytes().to_vec();
        out.extend(this.to_be_bytes());
        out.extend(class.above.map_or(Ok(0), |a| c.class(a))?.to_be_bytes());
        out.extend(two(class.interfaces.len())?);
        for i in &class.interfaces {
            out.extend(c.class(*i as u32)?.to_be_bytes());
        }
        out.extend(two(class.statics.len() + class.fields.len())?);
        // Simple: the runtime has them by their numbers in the file. `Jvm::art_fields` gives them out in that order.
        for (n, f) in class.statics.iter().chain(&class.fields).enumerate() {
            let Some(id) = dex.fields.get(f.id as usize) else { return stop("a field of a DEX file that isn't there") };
            out.extend([(f.flags as u16).to_be_bytes(), c.name(id.name)?.to_be_bytes()].concat());
            out.extend(c.descriptor(id.ty as u32)?.to_be_bytes());
            let mut a = Attributes::default();
            if let Some(v) = class.values.get(n).filter(|v| n < class.statics.len() && **v != Value::Null) {
                let v = c.constant(v)?;
                c.attribute(&mut a, "ConstantValue", v.to_be_bytes().to_vec())?;
            }
            c.of_member(&mut a, &f.annotations)?;
            out.extend(a.all()?);
        }
        let mut codes = vec![];
        out.extend(two(class.direct.len() + class.virtuals.len())?);
        for m in class.methods() {
            let Some(id) = dex.methods.get(m.id as usize) else {
                return stop("a method of a DEX file that isn't there");
            };
            out.extend([(m.flags as u16).to_be_bytes(), c.name(id.name)?.to_be_bytes()].concat());
            let ty = dex.method_type(id.proto as u32).map_err(told)?;
            out.extend(c.text(&ty)?.to_be_bytes());
            let mut a = Attributes::default();
            c.of_member(&mut a, &m.annotations)?;
            if m.of_arguments.iter().flatten().any(|a| a.visible == Visible::AtRuntime) {
                let mut bytes = vec![m.of_arguments.len() as u8];
                for of in &m.of_arguments {
                    bytes.extend(c.visible(of)?.unwrap_or(vec![0, 0]));
                }
                c.attribute(&mut a, "RuntimeVisibleParameterAnnotations", bytes)?;
            }
            // What the methods of an annotation give if nothing is said stands at the class.
            if let Some(Value::Annotation(_, all)) = says(dex, &class.annotations, "AnnotationDefault", "value")? {
                let name = dex.name(id.name).map_err(told)?;
                for (n, v) in all {
                    if dex.name(*n).map_err(told)? == name {
                        let bytes = c.element(v)?;
                        c.attribute(&mut a, "AnnotationDefault", bytes)?;
                    }
                }
            }
            out.extend(a.all()?);
            let code = m.code.as_ref().map(|code| c.code(code)).transpose()?;
            let synchronized = m.flags & DECLARED_SYNCHRONIZED != 0;
            codes.push(code.map(|code| Code { number: m.id, synchronized, ..code }));
        }
        let mut a = Attributes::default();
        c.of_class(&mut a, class, this)?;
        out.extend(a.all()?);
        let head = [&0xcafe_babe_u32.to_be_bytes()[..], &[0, 0, 0, 61], &two(c.count as usize + 1)?, &c.bytes].concat();
        let mut file = ClassFile::read(&[head, out].concat())?;
        file.methods.iter_mut().zip(codes).for_each(|(m, code)| m.code = code);
        file.dex = Some(dex.signature());
        file.place = dex.place.clone();
        Ok(file)
    }
}

impl Constants<'_> {
    fn of_class(&mut self, out: &mut Attributes, class: &Class, this: u16) -> Result<(), Stop> {
        let (dex, all) = (self.dex, &class.annotations[..]);
        self.of_member(out, all)?;
        if let Some(s) = class.source {
            let n = self.name(s)?;
            self.attribute(out, "SourceFile", n.to_be_bytes().to_vec())?;
        }
        // The class that it is in, if it is a member of it, or the method, or the class of what else it is in.
        let name = says(dex, all, "InnerClass", "name")?;
        let (within, method) =
            (says(dex, all, "EnclosingClass", "value")?, says(dex, all, "EnclosingMethod", "value")?);
        let mut inner = vec![];
        if let Some(Value::Int(flags)) = says(dex, all, "InnerClass", "accessFlags")? {
            let simple = if let Some(Value::String(s)) = name { self.name(*s)? } else { 0 };
            let outer = match within {
                Some(c) if simple != 0 => self.constant(c)?,
                _ => 0,
            };
            inner.push([this, outer, simple, *flags as u16]);
        }
        if let Some(Value::Method(m)) = method {
            let Some(m) = dex.methods.get(*m as usize).copied() else {
                return stop("an enclosing method that isn't there");
            };
            let (of, name) = (self.class(m.class as u32)?, self.name(m.name)?);
            let ty = dex.method_type(m.proto as u32).map_err(told)?;
            let ty = self.text(&ty)?;
            let named = self.pair(12, name, ty)?;
            self.attribute(out, "EnclosingMethod", [of.to_be_bytes(), named.to_be_bytes()].concat())?;
        } else if let (Some(c), false) = (within, matches!(name, Some(Value::String(_)))) {
            let of = self.constant(c)?;
            self.attribute(out, "EnclosingMethod", [of.to_be_bytes(), [0, 0]].concat())?;
        }
        if let Some(Value::Array(members)) = says(dex, all, "MemberClasses", "value")? {
            for m in members {
                let n = self.constant(m)?;
                // Its own file says the rest of it, its name too.
                inner.push([n, this, 0, 0]);
            }
        }
        if !inner.is_empty() {
            let mut bytes = two(inner.len())?.to_vec();
            bytes.extend(inner.iter().flatten().flat_map(|n| n.to_be_bytes()));
            self.attribute(out, "InnerClasses", bytes)?;
        }
        if let Some(host) = says(dex, all, "NestHost", "host")? {
            let n = self.constant(host)?;
            self.attribute(out, "NestHost", n.to_be_bytes().to_vec())?;
        }
        for (annotation, what, name) in
            [("NestMembers", "classes", "NestMembers"), ("PermittedSubclasses", "value", "PermittedSubclasses")]
        {
            if let Some(bytes) = self.classes(says(dex, all, annotation, what)?)? {
                self.attribute(out, name, bytes)?;
            }
        }
        let (names, tys) = (says(dex, all, "Record", "componentNames")?, says(dex, all, "Record", "componentTypes")?);
        if let (Some(Value::Array(names)), Some(Value::Array(tys))) = (names, tys) {
            let of = |what: &str, i: usize| match says(dex, all, "Record", what) {
                Ok(Some(Value::Array(all))) => Ok(all.get(i)),
                Ok(_) => Ok(None),
                Err(e) => Err(e),
            };
            let mut bytes = two(names.len())?.to_vec();
            for (i, (n, t)) in names.iter().zip(tys).enumerate() {
                let (Value::String(n), Value::Type(t)) = (n, t) else {
                    return stop("a record's part without a name or a type");
                };
                bytes.extend([self.name(*n)?.to_be_bytes(), self.descriptor(*t)?.to_be_bytes()].concat());
                let mut a = Attributes::default();
                if let Some(Value::Annotation(_, says)) = of("componentSignatures", i)? {
                    let parts = says.iter().find_map(|(_, v)| if let Value::Array(a) = v { Some(a) } else { None });
                    if let Some(units) = parts.map(|p| joined(dex, p)).transpose()? {
                        let n = self.units(&units)?;
                        self.attribute(&mut a, "Signature", n.to_be_bytes().to_vec())?;
                    }
                }
                let seen = (of("componentAnnotations", i)?, of("componentAnnotationVisibilities", i)?);
                if let (Some(Value::Array(all)), Some(Value::Array(visible))) = seen {
                    let mut out = vec![];
                    for (one, v) in all.iter().zip(visible) {
                        if let (Value::Annotation(ty, says), Value::Byte(1)) = (one, v) {
                            out.push(self.annotation(*ty, says)?);
                        }
                    }
                    let out = [two(out.len())?.to_vec(), out.concat()].concat();
                    self.attribute(&mut a, "RuntimeVisibleAnnotations", out)?;
                }
                bytes.extend(a.all()?);
            }
            self.attribute(out, "Record", bytes)?;
        }
        if !self.bootstraps.is_empty() {
            let all = std::mem::take(&mut self.bootstraps);
            let bytes = [two(all.len())?.to_vec(), all.concat()].concat();
            self.attribute(out, "BootstrapMethods", bytes)?;
        }
        Ok(())
    }
}

/// Which local a register is: the arguments, which have the last registers, have the first locals. What a long or a double is
/// in is one local here, so a pair of registers stays whole even at the border.
#[derive(Clone, Copy)]
struct Places {
    /// The first register with an argument.
    first: u16,
    arguments: u16,
}

impl Places {
    fn of(self, register: u16) -> u16 {
        if register >= self.first {
            register - self.first
        } else {
            register + self.arguments
        }
    }

    fn get(self, kind: Kind, register: u16) -> Ins {
        let i = self.of(register);
        if kind == Kind::Wide {
            Ins::LocalWide(i)
        } else {
            Ins::Local(i)
        }
    }

    fn set(self, kind: Kind, register: u16) -> Ins {
        let i = self.of(register);
        if kind == Kind::Wide {
            Ins::SetLocalWide(i)
        } else {
            Ins::SetLocal(i)
        }
    }

    fn number(self, ty: Ty, register: u16) -> Ins {
        self.get(if ty.wide() { Kind::Wide } else { Kind::Int }, register)
    }

    /// The arguments of a call, each by its type.
    fn arguments(self, types: &[&str], with: Registers) -> Result<Vec<Ins>, Stop> {
        let (all, mut at, mut out) = (with.all(), 0, vec![]);
        for t in types {
            let kind = if matches!(*t, "J" | "D") { Kind::Wide } else { Kind::Int };
            let Some(r) = all.get(at) else { return stop("a call in a DEX file with too few registers") };
            out.push(self.get(kind, *r));
            at += 1 + (kind == Kind::Wide) as usize;
        }
        if at != all.len() {
            return stop("a call in a DEX file with too many registers");
        }
        Ok(out)
    }
}

fn of_kind(kind: Kind) -> Element {
    match kind {
        Kind::Int => Element::Int,
        Kind::Wide => Element::Wide,
        Kind::Object => Element::Reference,
        Kind::Boolean | Kind::Byte => Element::Byte,
        Kind::Char => Element::Char,
        Kind::Short => Element::Short,
    }
}

fn condition(c: Cond) -> If {
    match c {
        Cond::Eq => If::Eq,
        Cond::Ne => If::Ne,
        Cond::Lt => If::Lt,
        Cond::Ge => If::Ge,
        Cond::Gt => If::Gt,
        Cond::Le => If::Le,
    }
}

/// What it is of, and what it does, unless it compares.
fn calculation(b: Binary) -> (Ty, Option<Do>) {
    use Binary::*;
    match b {
        AddInt => (Ty::Int, Some(Do::Add)),
        SubInt | FromInt => (Ty::Int, Some(Do::Sub)),
        MulInt => (Ty::Int, Some(Do::Mul)),
        DivInt => (Ty::Int, Some(Do::Div)),
        RemInt => (Ty::Int, Some(Do::Rem)),
        AndInt => (Ty::Int, Some(Do::And)),
        OrInt => (Ty::Int, Some(Do::Or)),
        XorInt => (Ty::Int, Some(Do::Xor)),
        ShlInt => (Ty::Int, Some(Do::Shl)),
        ShrInt => (Ty::Int, Some(Do::Shr)),
        UshrInt => (Ty::Int, Some(Do::Ushr)),
        AddLong => (Ty::Long, Some(Do::Add)),
        SubLong => (Ty::Long, Some(Do::Sub)),
        MulLong => (Ty::Long, Some(Do::Mul)),
        DivLong => (Ty::Long, Some(Do::Div)),
        RemLong => (Ty::Long, Some(Do::Rem)),
        AndLong => (Ty::Long, Some(Do::And)),
        OrLong => (Ty::Long, Some(Do::Or)),
        XorLong => (Ty::Long, Some(Do::Xor)),
        ShlLong => (Ty::Long, Some(Do::Shl)),
        ShrLong => (Ty::Long, Some(Do::Shr)),
        UshrLong => (Ty::Long, Some(Do::Ushr)),
        AddFloat => (Ty::Float, Some(Do::Add)),
        SubFloat => (Ty::Float, Some(Do::Sub)),
        MulFloat => (Ty::Float, Some(Do::Mul)),
        DivFloat => (Ty::Float, Some(Do::Div)),
        RemFloat => (Ty::Float, Some(Do::Rem)),
        AddDouble => (Ty::Double, Some(Do::Add)),
        SubDouble => (Ty::Double, Some(Do::Sub)),
        MulDouble => (Ty::Double, Some(Do::Mul)),
        DivDouble => (Ty::Double, Some(Do::Div)),
        RemDouble => (Ty::Double, Some(Do::Rem)),
        CmplFloat | CmpgFloat => (Ty::Float, None),
        CmplDouble | CmpgDouble => (Ty::Double, None),
        CmpLong => (Ty::Long, None),
    }
}

/// From what, to what, and the instruction.
fn conversion(u: Unary) -> (Ty, Ty, Vec<Ins>) {
    use Ty::*;
    let converts = |from, to| (from, to, vec![Ins::Convert(from, to)]);
    // All bits the other way is the same as with -1.
    match u {
        Unary::NegInt => (Int, Int, vec![Ins::Neg(Int)]),
        Unary::NotInt => (Int, Int, vec![Ins::Const(-1), Ins::Do(Int, Do::Xor)]),
        Unary::NegLong => (Long, Long, vec![Ins::Neg(Long)]),
        Unary::NotLong => (Long, Long, vec![Ins::ConstWide(-1), Ins::Do(Long, Do::Xor)]),
        Unary::NegFloat => (Float, Float, vec![Ins::Neg(Float)]),
        Unary::NegDouble => (Double, Double, vec![Ins::Neg(Double)]),
        Unary::IntToLong => converts(Int, Long),
        Unary::IntToFloat => converts(Int, Float),
        Unary::IntToDouble => converts(Int, Double),
        Unary::LongToInt => converts(Long, Int),
        Unary::LongToFloat => converts(Long, Float),
        Unary::LongToDouble => converts(Long, Double),
        Unary::FloatToInt => converts(Float, Int),
        Unary::FloatToLong => converts(Float, Long),
        Unary::FloatToDouble => converts(Float, Double),
        Unary::DoubleToInt => converts(Double, Int),
        Unary::DoubleToLong => converts(Double, Long),
        Unary::DoubleToFloat => converts(Double, Float),
        Unary::IntToByte => (Int, Int, vec![Ins::Narrow(Narrow::Byte)]),
        Unary::IntToChar => (Int, Int, vec![Ins::Narrow(Narrow::Char)]),
        Unary::IntToShort => (Int, Int, vec![Ins::Narrow(Narrow::Short)]),
    }
}

/// A method's instructions, the unit each is from, and its handlers.
type Made = (Vec<Ins>, Vec<u16>, Vec<Handler>);

impl Jvm {
    /// A class may come as a DEX file with that class alone. No JVM does this: it is for tests of this file.
    pub fn reads_dex_files(&mut self) {
        self.choices.reads_dex = true;
    }

    pub(crate) fn of_dalvik(
        &mut self,
        m: &Method,
        c: &ClassFile,
        code: &Code,
        all: &[(u32, Insn)],
        freeze: bool,
    ) -> Result<Made, Stop> {
        let Some(first) = (code.locals as u32).checked_sub(m.arguments) else {
            return stop(format!("{} with fewer registers than arguments", m.name));
        };
        let places = Places { first: first as u16, arguments: m.arguments as u16 };
        let gives = types(&m.name[m.name.find('(').unwrap_or(0)..]).1.to_string();
        let first_switch = self.switches.len();
        let (mut out, mut from) = (Vec::new(), Vec::new());
        // Where each instruction of the file begins here.
        let mut begins = BTreeMap::new();
        for (n, (at, insn)) in all.iter().enumerate() {
            begins.insert(*at, out.len() as u32);
            let next = all.get(n + 1).map(|(at, i)| (*at, i));
            let ins = match insn {
                Insn::ReturnVoid if freeze => vec![Ins::StoreFence(Stays::Final), Ins::Return],
                _ => self.of_insn(m.class, c, insn, places, &gives, next)?,
            };
            out.extend(ins);
            from.resize(out.len(), *at as u16);
        }
        let place = |to: u32| match begins.get(&to) {
            Some(p) => Ok(*p),
            None if Some(to) > all.last().map(|a| a.0) => Ok(out.len() as u32),
            None => stop(format!("a jump in {} to the middle of an instruction", m.name)),
        };
        let mut jumps = vec![];
        for (i, ins) in out.iter().enumerate() {
            if let Ins::If(_, to) | Ins::IfTwo(_, to) | Ins::Goto(to) = ins {
                jumps.push((i, place(*to)?));
            }
        }
        for s in &mut self.switches[first_switch..] {
            s.other = place(s.other)?;
            for c in &mut s.cases {
                c.1 = place(c.1)?;
            }
        }
        // A handler that doesn't take what was thrown has it thrown away first, in a place of its own.
        let mut handlers = vec![];
        let mut apart = vec![];
        for [start, end, at, class] in &code.handlers {
            let takes = all.iter().any(|(a, i)| *a == *at as u32 && matches!(i, Insn::MoveException { .. }));
            let to = place(*at as u32)?;
            let at = if takes {
                to
            } else {
                apart.push((to, *at));
                (out.len() + 2 * (apart.len() - 1)) as u32
            };
            let class = if *class == 0 { None } else { Some(c.text(*class)?.into()) };
            handlers.push(Handler { from: place(*start as u32)?, to: place(*end as u32)?, at, class });
        }
        for (i, to) in jumps {
            if let Ins::If(_, t) | Ins::IfTwo(_, t) | Ins::Goto(t) = &mut out[i] {
                *t = to;
            }
        }
        for (to, at) in apart {
            out.extend([Ins::Pop(1), Ins::Goto(to)]);
            from.extend([at; 2]);
        }
        Ok((out, from, handlers))
    }

    /// `next`: the instruction behind it, which may take its result.
    fn of_insn(
        &mut self,
        class: u32,
        c: &ClassFile,
        insn: &Insn,
        places: Places,
        gives: &str,
        next: Option<(u32, &Insn)>,
    ) -> Result<Vec<Ins>, Stop> {
        let get = |kind: Kind, r: &u16| places.get(kind, *r);
        let set = |kind: Kind, r: &u16| places.set(kind, *r);
        let is_taken = matches!(next, Some((_, Insn::MoveResult { .. })));
        Ok(match insn {
            Insn::Nop => vec![Ins::Pop(0)],
            Insn::Data => vec![],
            Insn::Move { kind, to, from } => vec![get(*kind, from), set(*kind, to)],
            Insn::MoveResult { kind, to } => vec![set(*kind, to)],
            Insn::MoveException { to } => vec![set(Kind::Object, to)],
            Insn::ReturnVoid => vec![Ins::Return],
            Insn::Return { kind: Kind::Wide, from } => vec![get(Kind::Wide, from), Ins::ReturnWide],
            Insn::Return { kind: Kind::Int, from } if !matches!(gives, "I" | "F") => {
                vec![get(Kind::Int, from), Ins::ReturnCut(Element::of(gives))]
            }
            Insn::Return { kind, from } => vec![get(*kind, from), Ins::ReturnValue],
            Insn::Const { to, value } => vec![Ins::Const(*value as i64), set(Kind::Int, to)],
            Insn::ConstWide { to, value } => vec![Ins::ConstWide(*value), set(Kind::Wide, to)],
            Insn::ConstString { to, string: n }
            | Insn::ConstClass { to, ty: n }
            | Insn::ConstMethodHandle { to, handle: n }
            | Insn::ConstMethodType { to, proto: n } => {
                let ins = self.constant(class, c, *n as u16)?.0;
                vec![ins, set(Kind::Object, to)]
            }
            Insn::MonitorEnter(r) => vec![get(Kind::Object, r), Ins::Enter],
            Insn::MonitorExit(r) => vec![get(Kind::Object, r), Ins::Leave],
            Insn::CheckCast { of, ty } => {
                let cast = self.refer(Ref::Cast(c.text(*ty as u16)?.into()));
                vec![get(Kind::Object, of), cast, set(Kind::Object, of)]
            }
            Insn::InstanceOf { to, of, ty } => {
                let is = self.refer(Ref::InstanceOf(c.text(*ty as u16)?.into()));
                vec![get(Kind::Object, of), is, set(Kind::Int, to)]
            }
            Insn::ArrayLength { to, array } => vec![get(Kind::Object, array), Ins::Length, set(Kind::Int, to)],
            Insn::NewInstance { to, ty }
                if self.flavour == Flavour::Art && c.text(*ty as u16)? == "java/lang/String" =>
            {
                vec![Ins::Const(0), set(Kind::Object, to)]
            }
            Insn::NewInstance { to, ty } => {
                vec![self.refer(Ref::New(c.text(*ty as u16)?.into())), set(Kind::Object, to)]
            }
            Insn::NewArray { to, length, ty } => {
                let new = self.refer(Ref::NewArray(c.text(*ty as u16)?.into()));
                vec![get(Kind::Int, length), new, set(Kind::Object, to)]
            }
            Insn::FilledNewArray { ty, with } => {
                let ty = c.text(*ty as u16)?;
                let (each, kind) = match &ty[1..] {
                    "I" | "F" => (Element::Int, Kind::Int),
                    of if of.starts_with(['L', '[']) => (Element::Reference, Kind::Object),
                    of => return stop(format!("an array of {of} filled from registers, which no DEX file may have")),
                };
                let all = with.all();
                let mut out = vec![Ins::Const(all.len() as i64), self.refer(Ref::NewArray(ty.into()))];
                for (i, r) in all.iter().enumerate() {
                    out.extend([Ins::Dup(1, 0), Ins::Const(i as i64), get(kind, r), Ins::PutElement(each)]);
                }
                out.extend((!is_taken).then_some(Ins::Pop(1)));
                out
            }
            Insn::FillArrayData { array, size, data } => {
                let each = match size {
                    1 => Element::Byte,
                    2 => Element::Short,
                    4 => Element::Int,
                    8 => Element::Wide,
                    _ => return stop(format!("an array of a DEX file's with {size} bytes in each element")),
                };
                let mut out = vec![];
                for (i, b) in data.chunks_exact(*size as usize).enumerate() {
                    let v = each.cut(b.iter().rev().fold(0, |n, b| n << 8 | *b as i64));
                    let v = if each == Element::Wide { Ins::ConstWide(v) } else { Ins::Const(v) };
                    out.extend([get(Kind::Object, array), Ins::Const(i as i64), v, Ins::PutElement(each)]);
                }
                if out.is_empty() {
                    // Only whether there is an array is asked.
                    out.extend([get(Kind::Object, array), Ins::Length, Ins::Pop(1)]);
                }
                out
            }
            Insn::Throw(r) => vec![get(Kind::Object, r), Ins::Throw],
            Insn::Goto(to) => vec![Ins::Goto(*to)],
            Insn::Switch { of, cases } => {
                let Some((other, _)) = next else { return stop("a switch at the end of a DEX file's method") };
                self.switches.push(Switch { other, cases: cases.clone() });
                vec![get(Kind::Int, of), Ins::Switch(self.switches.len() as u32 - 1)]
            }
            Insn::If { cond, a, b, to } => {
                vec![get(Kind::Int, a), get(Kind::Int, b), Ins::IfTwo(condition(*cond), *to)]
            }
            Insn::IfZero { cond, a, to } => vec![get(Kind::Int, a), Ins::If(condition(*cond), *to)],
            Insn::ArrayGet { kind, to, array, index } => {
                let element = Ins::GetElement(of_kind(*kind));
                vec![get(Kind::Object, array), get(Kind::Int, index), element, set(*kind, to)]
            }
            Insn::ArrayPut { kind, from, array, index } => {
                let element = Ins::PutElement(of_kind(*kind));
                vec![get(Kind::Object, array), get(Kind::Int, index), get(*kind, from), element]
            }
            Insn::Get { kind, to, object, field } => {
                vec![get(Kind::Object, object), self.field_in(c, 0xb4, *field)?, set(*kind, to)]
            }
            Insn::Put { kind, from, object, field } => {
                vec![get(Kind::Object, object), get(*kind, from), self.field_in(c, 0xb5, *field)?]
            }
            Insn::StaticGet { kind, to, field } => vec![self.field_in(c, 0xb2, *field)?, set(*kind, to)],
            Insn::StaticPut { kind, from, field } => vec![get(*kind, from), self.field_in(c, 0xb3, *field)?],
            Insn::Invoke { method, with, .. } | Insn::InvokePolymorphic { method, with, .. } => {
                let op = match insn {
                    Insn::Invoke { how: Invoke::Super | Invoke::Direct, .. } => SPECIAL,
                    Insn::Invoke { how: Invoke::Static, .. } => STATICALLY,
                    Insn::Invoke { how: Invoke::Interface, .. } => INTERFACE,
                    _ => VIRTUAL,
                };
                let (of, name, descriptor) = c.member(*method as u16)?;
                if self.flavour == Flavour::Art && (of, name) == ("java/lang/String", "<init>") {
                    // The object that `new-instance` named isn't there before: this makes it, for the same register.
                    let all = with.all();
                    let mut out = places.arguments(&types(descriptor).0, with.without_first())?;
                    out.extend([self.factory(descriptor), set(Kind::Object, &all[0])]);
                    return Ok(out);
                }
                let (mut arguments, back) = types(descriptor);
                if op != STATICALLY {
                    arguments.insert(0, "L;");
                }
                let mut out = places.arguments(&arguments, *with)?;
                let as_interfaces = Some(op == INTERFACE);
                let called = Ref::Method { op, class: of.into(), name: format!("{name}{descriptor}"), as_interfaces };
                out.push(self.refer(called));
                out.extend(left(back, is_taken));
                out
            }
            Insn::InvokeCustom { site, with } => {
                let (_, name) = c.pair(*site as u16)?;
                let (arguments, back) = types(c.text(c.pair(name)?.1)?);
                let mut out = places.arguments(&arguments, *with)?;
                out.push(self.dynamic(class, c, *site as u16)?);
                out.extend(left(back, is_taken));
                out
            }
            Insn::Unary { what, to, from } => {
                let (of, into, ins) = conversion(*what);
                let to = set(if into.wide() { Kind::Wide } else { Kind::Int }, to);
                [vec![places.number(of, *from)], ins, vec![to]].concat()
            }
            Insn::Binary { what, to, a, b } => {
                let (ty, does) = calculation(*what);
                let shifts = matches!(does, Some(Do::Shl | Do::Shr | Do::Ushr));
                let b = places.number(if shifts { Ty::Int } else { ty }, *b);
                let (ins, kind) = match does {
                    Some(d) => (Ins::Do(ty, d), if ty.wide() { Kind::Wide } else { Kind::Int }),
                    None => {
                        let otherwise = match what {
                            Binary::CmplFloat | Binary::CmplDouble => -1,
                            Binary::CmpgFloat | Binary::CmpgDouble => 1,
                            _ => 0,
                        };
                        (Ins::Compare(ty, otherwise), Kind::Int)
                    }
                };
                vec![places.number(ty, *a), b, ins, set(kind, to)]
            }
            Insn::BinaryNumber { what, to, a, b } => {
                let (a, b) = (get(Kind::Int, a), Ins::Const(*b as i64));
                let (a, b) = if *what == Binary::FromInt { (b, a) } else { (a, b) };
                let Some(does) = calculation(*what).1 else {
                    return stop("a comparison with a number in the instruction");
                };
                vec![a, b, Ins::Do(Ty::Int, does), set(Kind::Int, to)]
            }
        })
    }

    fn field_in(&mut self, c: &ClassFile, op: u8, field: u32) -> Result<Ins, Stop> {
        let (class, name, descriptor) = c.member(field as u16)?;
        if (op, class, name) == (0xb4, "java/lang/Class", "ifTable") {
            // The JVM keeps it, and nothing is in that field here.
            return Ok(Ins::AboutClass(crate::jvm::instructions::About::InterfaceTable));
        }
        if (op, class, name) == (0xb4, "java/lang/Class", "superClass") {
            // Simple: null for an interface, where ART has Object.
            return Ok(Ins::Superclass);
        }
        Ok(self.refer(asked_field(op, class, name, descriptor)))
    }
}

/// Nobody takes what a call gave.
fn left(back: &str, is_taken: bool) -> Option<Ins> {
    match back {
        "V" => None,
        _ if is_taken => None,
        "J" | "D" => Some(Ins::Pop(2)),
        _ => Some(Ins::Pop(1)),
    }
}

/// Whose `TYPE` the class of this type is, if it is a primitive one.
fn primitive(descriptor: &str) -> Option<&'static str> {
    Some(match descriptor {
        "Z" => "java/lang/Boolean",
        "B" => "java/lang/Byte",
        "C" => "java/lang/Character",
        "S" => "java/lang/Short",
        "I" => "java/lang/Integer",
        "J" => "java/lang/Long",
        "F" => "java/lang/Float",
        "D" => "java/lang/Double",
        "V" => "java/lang/Void",
        _ => return None,
    })
}
