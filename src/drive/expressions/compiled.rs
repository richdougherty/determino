//! What a compiler made of an expression, turned into a class that can be given to the program's JVM.
//!
//! The compiler saw a class that extends the one of the thread's call, within others that extend the ones around that, so that each
//! name means what it means there. No such object exists. So the method becomes a static one, whose first argument is the object
//! that is there, and what was said of the classes that extend is said of those that they extended.

use super::stubs::{utf8, STATIC};
use crate::jvm::verify::length;
use std::collections::{BTreeMap, BTreeSet};

/// A class that the source had for one of the program's.
#[derive(Clone, PartialEq, Debug)]
pub(super) struct Extends {
    pub own: String,
    pub real: String,
    /// The field of the program's class that has the object around it, if it has one.
    pub outer_field: Option<String>,
}

#[derive(Clone, PartialEq, Debug)]
pub(super) struct Compiled {
    /// In the order in which they can be defined. The last has the method.
    pub classes: Vec<Vec<u8>>,
    /// Of the last one.
    pub name: String,
    /// The type of the expression, as a descriptor; empty if it has none.
    pub gives: String,
}

/// The method that gives the value, and the variable that it has it in.
pub(super) const METHOD: &str = "eval$";
pub(super) const RESULT: &str = "result$";

type Read<T> = Result<T, String>;

struct Input<'a>(&'a [u8]);

impl<'a> Input<'a> {
    fn take(&mut self, n: usize) -> Read<&'a [u8]> {
        let (a, b) = self.0.split_at_checked(n).ok_or("the compiler's class file ends too early")?;
        self.0 = b;
        Ok(a)
    }

    fn u2(&mut self) -> Read<u16> {
        Ok(two(self.take(2)?, 0))
    }
}

fn two(b: &[u8], at: usize) -> u16 {
    u16::from_be_bytes([b[at], b[at + 1]])
}

struct Member {
    flags: u16,
    name: u16,
    descriptor: u16,
    attributes: Vec<(u16, Vec<u8>)>,
}

struct Parts {
    version: Vec<u8>,
    /// Each with its tag. The second place of a long or a double is empty.
    constants: Vec<Vec<u8>>,
    flags: u16,
    this: u16,
    above: u16,
    interfaces: Vec<u16>,
    fields: Vec<Member>,
    methods: Vec<Member>,
    attributes: Vec<(u16, Vec<u8>)>,
}

impl Parts {
    fn read(bytes: &[u8]) -> Read<Parts> {
        let mut r = Input(bytes);
        let version = r.take(8)?.to_vec();
        let count = r.u2()? as usize;
        let mut constants = vec![vec![]];
        while constants.len() < count {
            let tag = *r.0.first().ok_or("the compiler's class file ends too early")?;
            let size = match tag {
                1 => 3 + two(r.0, 1) as usize,
                7 | 8 | 16 | 19 | 20 => 3,
                15 => 4,
                5 | 6 => 9,
                _ => 5,
            };
            constants.push(r.take(size)?.to_vec());
            if matches!(tag, 5 | 6) {
                constants.push(vec![]);
            }
        }
        let (flags, this, above) = (r.u2()?, r.u2()?, r.u2()?);
        let interfaces = (0..r.u2()?).map(|_| r.u2()).collect::<Read<_>>()?;
        let (fields, methods) = (members(&mut r)?, members(&mut r)?);
        let attributes = attributes(&mut r)?;
        Ok(Parts { version, constants, flags, this, above, interfaces, fields, methods, attributes })
    }

    fn bytes(&self) -> Vec<u8> {
        let mut out = self.version.clone();
        let add = |n: u16| n.to_be_bytes().to_vec();
        out.extend(add(self.constants.len() as u16));
        out.extend(self.constants.concat());
        for n in [self.flags, self.this, self.above, self.interfaces.len() as u16] {
            out.extend(add(n));
        }
        self.interfaces.iter().for_each(|i| out.extend(add(*i)));
        for all in [&self.fields, &self.methods] {
            out.extend(add(all.len() as u16));
            for m in all {
                [m.flags, m.name, m.descriptor].iter().for_each(|n| out.extend(add(*n)));
                put(&mut out, &m.attributes);
            }
        }
        put(&mut out, &self.attributes);
        out
    }

    fn text(&self, n: u16) -> String {
        String::from_utf8_lossy(self.constants.get(n as usize).and_then(|c| c.get(3..)).unwrap_or_default()).into()
    }

    /// The first index of a constant, or its second.
    fn part(&self, n: u16, second: bool) -> u16 {
        two(&self.constants[n as usize], 1 + 2 * second as usize)
    }

    fn class_name(&self, n: u16) -> String {
        self.text(self.part(n, false))
    }

    /// The class that a field's or a method's constant names, its own name and its descriptor.
    fn named(&self, n: u16) -> (String, String, String) {
        let of = self.part(n, true);
        (self.class_name(self.part(n, false)), self.text(self.part(of, false)), self.text(self.part(of, true)))
    }

    fn adds(&mut self, constant: Vec<u8>) -> u16 {
        self.constants.push(constant);
        self.constants.len() as u16 - 1
    }

    fn adds_pair(&mut self, tag: u8, a: u16, b: u16) -> u16 {
        self.adds([vec![tag], a.to_be_bytes().to_vec(), b.to_be_bytes().to_vec()].concat())
    }

    fn adds_class(&mut self, name: &str) -> u16 {
        let n = self.adds(utf8(name));
        self.adds([vec![7], n.to_be_bytes().to_vec()].concat())
    }

    fn adds_name(&mut self, name: &str, descriptor: &str) -> u16 {
        let (name, descriptor) = (self.adds(utf8(name)), self.adds(utf8(descriptor)));
        self.adds_pair(12, name, descriptor)
    }

    fn attribute<'a>(&self, all: &'a [(u16, Vec<u8>)], name: &str) -> Option<&'a [u8]> {
        all.iter().find(|a| self.text(a.0) == name).map(|a| &*a.1)
    }

    fn keeps_only(&mut self, name: &str) {
        let all = std::mem::take(&mut self.attributes);
        self.attributes = all.into_iter().filter(|a| self.text(a.0) == name).collect();
    }
}

fn members(r: &mut Input) -> Read<Vec<Member>> {
    let one =
        |r: &mut Input| Ok(Member { flags: r.u2()?, name: r.u2()?, descriptor: r.u2()?, attributes: attributes(r)? });
    (0..r.u2()?).map(|_| one(r)).collect()
}

fn attributes(r: &mut Input) -> Read<Vec<(u16, Vec<u8>)>> {
    let one = |r: &mut Input| {
        let name = r.u2()?;
        let size = r.take(4)?.iter().fold(0, |n, b| n << 8 | *b as usize);
        Ok((name, r.take(size)?.to_vec()))
    };
    (0..r.u2()?).map(|_| one(r)).collect()
}

fn put(out: &mut Vec<u8>, attributes: &[(u16, Vec<u8>)]) {
    out.extend((attributes.len() as u16).to_be_bytes());
    for (name, bytes) in attributes {
        out.extend(name.to_be_bytes());
        out.extend((bytes.len() as u32).to_be_bytes());
        out.extend(bytes);
    }
}

/// The classes for the program's JVM, of those that the compiler made. `chain`: from the outermost. `name`: what the class with
/// the method is to be called. `above`: the class above the thread's own, if that has or inherits a method with this name and descriptor.
pub(super) fn of(
    files: BTreeMap<String, Vec<u8>>,
    chain: &[Extends],
    name: &str,
    above: &dyn Fn(&str, &str) -> Option<String>,
) -> Read<Compiled> {
    let innermost = chain.last().expect("there is the thread's own class");
    let (mut classes, mut gives) = (vec![], None);
    for (file, bytes) in &files {
        if chain.iter().any(|c| c.own == *file && c.own != innermost.own) {
            continue;
        }
        let mut c = Parts::read(bytes)?;
        let is_last = *file == innermost.own;
        if is_last {
            gives = Some(type_of_result(&c));
            becomes_static(&mut c, innermost, name)?;
        }
        names_the_real(&mut c, chain)?;
        if is_last {
            calls_the_one_above(&mut c, &innermost.real, above)?;
        }
        c.keeps_only("BootstrapMethods");
        match is_last {
            true => classes.push(c.bytes()),
            false => classes.insert(0, c.bytes()),
        }
    }
    let gives = gives.ok_or("the compiler made no class")?;
    Ok(Compiled { classes, name: name.into(), gives })
}

/// By the table of local variables of the method.
fn type_of_result(c: &Parts) -> String {
    let method = c.methods.iter().find(|m| c.text(m.name) == METHOD);
    let find = |m: &Member| {
        let code = c.attribute(&m.attributes, "Code")?;
        let mut r = Input(code.get(4..)?);
        let size = r.take(4).ok()?.iter().fold(0, |n, b| n << 8 | *b as usize);
        r.take(size).ok()?;
        let handlers = r.u2().ok()? as usize;
        r.take(8 * handlers).ok()?;
        let all = attributes(&mut r).ok()?;
        let table = c.attribute(&all, "LocalVariableTable")?;
        table.get(2..)?.chunks_exact(10).find(|l| c.text(two(l, 4)) == RESULT).map(|l| c.text(two(l, 6)))
    };
    method.and_then(find).unwrap_or_default()
}

fn becomes_static(c: &mut Parts, innermost: &Extends, name: &str) -> Read<()> {
    // Its objects are never made, so it needs nothing for them.
    let methods = std::mem::take(&mut c.methods);
    c.methods = methods.into_iter().filter(|m| c.text(m.name) != "<init>").collect();
    c.fields.retain(|f| f.flags & STATIC != 0);
    let named = |m: &Member| (c.text(m.name), c.text(m.descriptor));
    let fields: BTreeSet<_> = c.fields.iter().map(named).collect();
    let on_objects: BTreeMap<_, _> = c.methods.iter().map(|m| (named(m), m.flags & STATIC == 0)).collect();
    let with_object = |descriptor: &str| format!("(L{};{}", innermost.real, &descriptor[1..]);
    let own = c.adds_class(name);
    for n in 1..own - 1 {
        if !matches!(c.constants[n as usize].first(), Some(9..=11)) {
            continue;
        }
        let (class, name, descriptor) = c.named(n);
        if class != innermost.own {
            continue;
        }
        let key = (name, descriptor);
        let (tag, name) = match on_objects.get(&key) {
            _ if fields.contains(&key) => (9, c.part(n, true)),
            Some(true) => (10, c.adds_name(&key.0, &with_object(&key.1))),
            Some(false) => (10, c.part(n, true)),
            None => continue,
        };
        c.constants[n as usize] = [vec![tag], own.to_be_bytes().to_vec(), name.to_be_bytes().to_vec()].concat();
    }
    for n in 1..c.constants.len() {
        // A handle to one of them: it is called as a static one.
        if c.constants[n].first() == Some(&15) {
            let of = two(&c.constants[n], 2);
            if c.part(of, false) == own && c.constants[of as usize][0] == 10 {
                c.constants[n][1] = 6;
            }
        }
    }
    for i in 0..c.methods.len() {
        if c.methods[i].flags & STATIC == 0 {
            let descriptor = with_object(&c.text(c.methods[i].descriptor));
            c.methods[i].descriptor = c.adds(utf8(&descriptor));
        }
        c.methods[i].flags = c.methods[i].flags & !7 | 1 | STATIC;
    }
    // Public, final, and with calls of `super` as they are now.
    c.flags = 0x31;
    c.this = own;
    c.above = c.adds_class("java/lang/Object");
    c.interfaces.clear();
    Ok(())
}

/// The constants that a method's instructions of this kind name.
fn named_by(c: &Parts, m: &Member, instruction: u8) -> Read<Vec<u16>> {
    let Some((place, size)) = code_of(c, m) else { return Ok(vec![]) };
    let (code, mut at, mut all) = (&m.attributes[place].1[8..8 + size], 0, vec![]);
    while at < size {
        if code[at] == instruction {
            all.push(two(code, at + 1));
        }
        at += length(code, at).ok_or("an instruction of the compiler's that isn't known")?;
    }
    Ok(all)
}

/// For the compiler `super.close()` is the method of the thread's class, as that is above the one of the source. It is to be the one
/// above that.
fn calls_the_one_above(c: &mut Parts, real: &str, above: &dyn Fn(&str, &str) -> Option<String>) -> Read<()> {
    for i in 0..c.methods.len() {
        let Some((place, size)) = code_of(c, &c.methods[i]) else { continue };
        let mut at = 0;
        while at < size {
            let code = &c.methods[i].attributes[place].1[8..8 + size];
            let next = at + length(code, at).ok_or("an instruction of the compiler's that isn't known")?;
            if code[at] == 0xb7 {
                let (class, name, descriptor) = c.named(two(code, at + 1));
                if class == real && name != "<init>" {
                    let of = above(&name, &descriptor);
                    let of = of.ok_or_else(|| format!("super.{name}(): the class above has no such method"))?;
                    // The same constant can be that of a call without `super`.
                    let (of, method) = (c.adds_class(&of), c.adds_name(&name, &descriptor));
                    let method = c.adds_pair(10, of, method);
                    let code = &mut c.methods[i].attributes[place].1[8 + at..];
                    code[1..3].copy_from_slice(&method.to_be_bytes());
                }
            }
            at = next;
        }
    }
    Ok(())
}

/// The compiler has each class give the object around it by a method that the program's don't have. To read its field takes the
/// same from the stack, gives the same, and is as long.
fn reads_the_outer(c: &mut Parts, chain: &[Extends]) -> Read<()> {
    for i in 0..c.methods.len() {
        let Some((place, size)) = code_of(c, &c.methods[i]) else { continue };
        let mut at = 0;
        while at < size {
            let code = &c.methods[i].attributes[place].1[8..8 + size];
            let next = at + length(code, at).ok_or("an instruction of the compiler's that isn't known")?;
            if code[at] == 0xb8 {
                let (class, name, descriptor) = c.named(two(code, at + 1));
                let is = |p: &&[Extends]| {
                    p[1].real == class
                        && descriptor == format!("(L{};)L{};", p[1].real, p[0].real)
                        && name.starts_with("access$")
                };
                if let Some(pair) = chain.windows(2).find(is) {
                    let (class, name) = (c.adds_class(&class), c.adds_name("this$", &format!("L{};", pair[0].real)));
                    let field = c.adds_pair(9, class, name);
                    let code = &mut c.methods[i].attributes[place].1[8 + at..];
                    code[0] = 0xb4;
                    code[1..3].copy_from_slice(&field.to_be_bytes());
                }
            }
            at = next;
        }
    }
    Ok(())
}

/// Which of a method's attributes is its code, and how long the instructions are.
fn code_of(c: &Parts, m: &Member) -> Option<(usize, usize)> {
    let place = m.attributes.iter().position(|a| c.text(a.0) == "Code")?;
    let size = m.attributes[place].1.get(4..8)?;
    Some((place, size.iter().fold(0, |n, b| n << 8 | *b as usize)))
}

/// What is said of a class that extends one of the program's is said of that one.
fn names_the_real(c: &mut Parts, chain: &[Extends]) -> Read<()> {
    for n in 1..c.constants.len() {
        let constant = &c.constants[n];
        if constant.first() != Some(&1) {
            continue;
        }
        let text = String::from_utf8_lossy(&constant[3..]).into_owned();
        // From the innermost, whose name has those of the others in it.
        let changed = chain.iter().rev().fold(text.clone(), |text, e| match text == e.own {
            true => e.real.clone(),
            false => text.replace(&format!("L{};", e.own), &format!("L{};", e.real)),
        });
        if changed != text {
            c.constants[n] = utf8(&changed);
        }
    }
    reads_the_outer(c, chain)?;
    // Newer compilers leave out the reference to the object around one if the class doesn't use it.
    let mut used = BTreeSet::new();
    for m in &c.methods {
        used.extend(named_by(c, m, 0xb4)?);
    }
    for n in used {
        let (class, name, descriptor) = c.named(n);
        let Some(of) = chain.iter().find(|e| e.real == class).filter(|_| name.starts_with("this$")) else { continue };
        let missing = || format!("{} has no reference to the object around it", class.replace('/', "."));
        let name = c.adds_name(of.outer_field.as_ref().ok_or_else(missing)?, &descriptor);
        c.constants[n as usize][3..5].copy_from_slice(&name.to_be_bytes());
    }
    Ok(())
}
