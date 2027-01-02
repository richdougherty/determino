//! Class files as a compiler is given them to compile an expression against: names, types and signatures, and no code. So it can
//! be let use what Java hides from other classes, and extend what can't be extended.

use crate::jvm::classfile::{utf8_of, ClassFile, Const, Member};
use crate::jvm::loaders::plain;
use std::collections::{BTreeSet, HashMap};

pub(super) const PUBLIC: u16 = 1;
pub const PRIVATE: u16 = 2;
pub const PROTECTED: u16 = 4;
const ACCESS: u16 = 7;
pub(super) const STATIC: u16 = 8;
const FINAL: u16 = 0x10;
const SYNTHETIC: u16 = 0x1000;
const NATIVE_VARARGS: u16 = 0x180;
const ENUM: u16 = 0x4000;
pub(super) const INTERFACE: u16 = 0x200;

/// What a class file's constants are written to, each once.
#[derive(Default)]
struct Pool {
    bytes: Vec<u8>,
    count: u16,
    known: HashMap<Vec<u8>, u16>,
}

impl Pool {
    fn add(&mut self, constant: Vec<u8>) -> u16 {
        if let Some(n) = self.known.get(&constant) {
            return *n;
        }
        self.count += 1;
        let n = self.count;
        // A long or a double takes two places.
        self.count += matches!(constant[0], 5 | 6) as u16;
        self.bytes.extend(&constant);
        self.known.insert(constant, n);
        n
    }

    fn text(&mut self, text: &str) -> u16 {
        self.add(utf8(text))
    }

    fn of_text(&mut self, tag: u8, text: &str) -> u16 {
        let n = self.text(text);
        self.add([vec![tag], n.to_be_bytes().to_vec()].concat())
    }

    fn class(&mut self, name: &str) -> u16 {
        self.of_text(7, name)
    }
}

/// A text as a constant.
pub(super) fn utf8(text: &str) -> Vec<u8> {
    let bytes = utf8_of(text);
    [vec![1], (bytes.len() as u16).to_be_bytes().to_vec(), bytes].concat()
}

/// How much of a class another may use.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(super) enum Opens {
    /// What Java lets it.
    Nothing,
    /// Its private members too, as a class within the same one can.
    Private,
    All,
}

pub(super) struct Stub<'a> {
    pub file: &'a ClassFile,
    pub opens: Opens,
    /// The class of the expression extends this one, and its constructor calls one that has four of these.
    pub extended_by: Option<&'a str>,
    /// The class whose objects the first argument of its constructors is, if it is an inner one.
    pub outer: Option<&'a str>,
    /// Members of these names stay hidden where they are: a class below this one is around the expression or its own, and there the
    /// name is that of a member of a class further out.
    pub hides: Option<&'a BTreeSet<String>>,
}

impl Stub<'_> {
    fn access(&self, flags: u16) -> u16 {
        match self.opens {
            Opens::Nothing => flags,
            Opens::Private if flags & PRIVATE != 0 => flags & !ACCESS,
            Opens::Private => flags,
            Opens::All => flags & !ACCESS | PUBLIC,
        }
    }

    fn signature(&self, pool: &mut Pool, signature: u16) -> Option<Vec<u8>> {
        let text = self.file.text(signature).ok().filter(|_| signature != 0)?;
        let n = pool.text(text).to_be_bytes().to_vec();
        Some(attribute(pool, "Signature", n))
    }

    fn members(&self, pool: &mut Pool, all: &[Member], are_methods: bool) -> Vec<u8> {
        let (mut out, mut count) = (vec![], 0u16);
        for m in all.iter().filter(|m| m.flags & SYNTHETIC == 0 && m.name != "<clinit>") {
            let mut attributes: Vec<Vec<u8>> = self.signature(pool, m.signature).into_iter().collect();
            if let Some(constant) = m.constant.and_then(|c| self.file.get(c).ok()) {
                let n = match constant {
                    Const::Int(n) => pool.add([vec![3], n.to_be_bytes().to_vec()].concat()),
                    Const::Float(n) => pool.add([vec![4], n.to_be_bytes().to_vec()].concat()),
                    Const::Long(n) => pool.add([vec![5], n.to_be_bytes().to_vec()].concat()),
                    Const::Double(n) => pool.add([vec![6], n.to_be_bytes().to_vec()].concat()),
                    Const::Text(8, n) => pool.of_text(8, self.file.text(*n).unwrap_or_default()),
                    Const::Utf8(_) | Const::Text(..) | Const::Pair(..) | Const::Other(_) => 0,
                };
                if n != 0 {
                    attributes.push(attribute(pool, "ConstantValue", n.to_be_bytes().to_vec()));
                }
            }
            let thrown: Vec<String> = m.exceptions.iter().filter_map(|e| self.file.text(*e).ok()).map(plain).collect();
            if !thrown.is_empty() {
                let mut all = (thrown.len() as u16).to_be_bytes().to_vec();
                thrown.iter().for_each(|t| all.extend(pool.class(t).to_be_bytes()));
                attributes.push(attribute(pool, "Exceptions", all));
            }
            let is_polymorphic =
                matches!(&*self.file.name, "java/lang/invoke/MethodHandle" | "java/lang/invoke/VarHandle");
            if are_methods && is_polymorphic && m.flags & NATIVE_VARARGS == NATIVE_VARARGS {
                let kind = pool.text("Ljava/lang/invoke/MethodHandle$PolymorphicSignature;");
                let one = [1u16, kind, 0].iter().flat_map(|n| n.to_be_bytes()).collect();
                attributes.push(attribute(pool, "RuntimeVisibleAnnotations", one));
            }
            let stays = m.flags & (PUBLIC | PROTECTED) == 0 && self.hides.is_some_and(|h| h.contains(&m.name));
            let flags = if stays { m.flags } else { self.access(m.flags) };
            out.extend(member(pool, flags, &m.name, &m.descriptor, &attributes));
            count += 1;
        }
        if let (true, Some(by)) = (are_methods && self.file.flags & INTERFACE == 0, self.extended_by) {
            let outer = self.outer.map_or(String::new(), |o| format!("L{o};"));
            let descriptor = format!("({outer}{})V", format!("L{by};").repeat(4));
            out.extend(member(pool, PUBLIC, "<init>", &descriptor, &[]));
            count += 1;
        }
        [count.to_be_bytes().to_vec(), out].concat()
    }

    pub fn bytes(&self) -> Vec<u8> {
        let (f, mut pool) = (self.file, Pool::default());
        let is_extended = self.extended_by.is_some();
        let name = plain(&f.name);
        let freed = if is_extended { FINAL | ENUM } else { 0 };
        // What a class is declared as within another is in the list of those; here it is either public or not.
        let class_flags = |flags: u16| self.access(flags) & !freed;
        let mut body = vec![];
        let this = pool.class(&name);
        let above = if f.super_name.is_empty() { 0 } else { pool.class(&plain(&f.super_name)) };
        for n in [class_flags(f.flags) & !(PRIVATE | 4 | STATIC), this, above, f.interfaces.len() as u16] {
            body.extend(n.to_be_bytes());
        }
        f.interfaces.iter().for_each(|i| body.extend(pool.class(&plain(i)).to_be_bytes()));
        body.extend(self.members(&mut pool, &f.fields, false));
        body.extend(self.members(&mut pool, &f.methods, true));

        let mut attributes: Vec<Vec<u8>> = self.signature(&mut pool, f.signature).into_iter().collect();
        // One with no name, or within a method, is as one by itself, so that it can be named.
        let mut within = vec![];
        if let Some((Some(outer), Some(simple))) = &f.outer {
            let flags = class_flags(f.inner_flags.unwrap_or(f.flags));
            within.push((name.clone(), plain(outer), simple.clone(), flags));
        }
        for inner in f.inner.iter().map(|i| plain(i)) {
            if let Some(simple) = inner.strip_prefix(&*name).and_then(|s| s.strip_prefix('$')) {
                within.push((inner.clone(), name.clone(), simple.into(), PUBLIC | STATIC));
            }
        }
        if !within.is_empty() {
            let mut all = (within.len() as u16).to_be_bytes().to_vec();
            for (inner, outer, simple, flags) in within {
                for n in [pool.class(&inner), pool.class(&outer), pool.text(&simple), flags] {
                    all.extend(n.to_be_bytes());
                }
            }
            attributes.push(attribute(&mut pool, "InnerClasses", all));
        }
        if let Some(permitted) = f.permitted.as_ref().filter(|_| !is_extended) {
            let mut all = (permitted.len() as u16).to_be_bytes().to_vec();
            permitted.iter().for_each(|p| all.extend(pool.class(&plain(p)).to_be_bytes()));
            attributes.push(attribute(&mut pool, "PermittedSubclasses", all));
        }
        if f.record && !is_extended {
            let mut all = (f.parts.len() as u16).to_be_bytes().to_vec();
            for p in &f.parts {
                let signature: Vec<Vec<u8>> = self.signature(&mut pool, p.signature).into_iter().collect();
                all.extend(member(&mut pool, 0, &p.name, &p.descriptor, &signature).split_off(2));
            }
            attributes.push(attribute(&mut pool, "Record", all));
        }
        body.extend((attributes.len() as u16).to_be_bytes());
        body.extend(attributes.concat());
        let begin = [0xcafe_babe_u32.to_be_bytes(), (f.version.min(61) as u32).to_be_bytes()].concat();
        [begin, (pool.count + 1).to_be_bytes().to_vec(), pool.bytes, body].concat()
    }
}

fn attribute(pool: &mut Pool, name: &str, bytes: Vec<u8>) -> Vec<u8> {
    [pool.text(name).to_be_bytes().to_vec(), (bytes.len() as u32).to_be_bytes().to_vec(), bytes].concat()
}

fn member(pool: &mut Pool, flags: u16, name: &str, descriptor: &str, attributes: &[Vec<u8>]) -> Vec<u8> {
    let begin = [flags, pool.text(name), pool.text(descriptor), attributes.len() as u16];
    [begin.iter().flat_map(|n| n.to_be_bytes()).collect(), attributes.concat()].concat()
}
