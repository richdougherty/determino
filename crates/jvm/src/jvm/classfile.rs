//! Reads a class file (JVMS chapter 4): as much of it as [`crate::jvm::link`] uses.

use crate::guest::{stop, Stop};
use crate::jvm::loaders::seen_by;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum Const {
    Utf8(String),
    Int(i32),
    Long(i64),
    /// Their bits.
    Float(u32),
    Double(u64),
    /// Class, String, MethodType: the index of a text.
    Text(u8, u16),
    /// Two indexes, by tag: a field, a method, a name and type, a method handle, an invokedynamic.
    Pair(u8, u16, u16),
    /// Of a kind nothing here reads.
    Other(u8),
}

const TOO_SHORT: &str = "a class file that ends too early";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Member {
    pub flags: u16,
    pub name: String,
    pub descriptor: String,
    pub code: Option<Code>,
    /// Of a static field: the constant it begins with.
    pub constant: Option<u16>,
    /// The JDK says that HotSpot may compile it in place, with no call: `@IntrinsicCandidate`.
    pub in_place: bool,
    /// Of a method: only who has a word with `Reflection.getCallerClass` in it says so, `@CallerSensitive`.
    pub sensitive: bool,
    /// If the stack ends in it, it finishes first: `@ReservedStackAccess`.
    pub reserved: bool,
    /// It touches memory of a session that can be closed: `@Scoped`.
    pub scoped: bool,
    /// HotSpot compiles it within whoever calls it: `@ForceInline`.
    pub forced: bool,
    /// Of a field: once it has a value that isn't zero, compilers take it for a constant: `@Stable`.
    #[serde(default)]
    pub stable: bool,
    /// Of a field: it can't hold null, `@NullRestricted` of the JDK's own. Anybody's class can say so.
    #[serde(default)]
    pub null_restricted: bool,
    /// Traces leave it out: `@Hidden`.
    pub veiled: bool,
    /// Made of a form of `java.lang.invoke`: who asks for its caller doesn't mean it. `@Compiled`.
    pub of_form: bool,
    /// The annotations that a program can ask for, as the file has them: its own, those of its parameters, and what a
    /// method of an annotation gives if nothing is said.
    pub annotations: [Option<Vec<u8>>; 3],
    /// And those of the types in it: `RuntimeVisibleTypeAnnotations`.
    pub typed: Option<Vec<u8>>,
    /// The parameters of a method, where the compiler wrote them down: the number of the constant with the name, or 0,
    /// and the flags.
    pub parameters: Option<Vec<(u16, u16)>>,
    /// Its generic signature, by the number of the constant; 0 is none.
    pub signature: u16,
    /// The classes that a method says it throws.
    pub exceptions: Vec<u16>,
    /// `@Contended`, and the group it names.
    pub contended: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Code {
    /// Of a DEX file, which knows no stack: the registers that it has for the arguments of its calls.
    pub stack: u16,
    pub locals: u16,
    pub bytes: Vec<u8>,
    /// From, to (not included), where the handler is, and the class it is for (0: any), in this order.
    pub handlers: Vec<[u16; 4]>,
    /// From which byte on, which line of the source.
    pub lines: Vec<(u16, u16)>,
    /// If the compiler kept them, the names of the locals: from which byte on, for how many, the numbers of the name and the
    /// descriptor, and which local.
    pub names: Vec<[u16; 5]>,
    /// And the generic types of some: from which byte on, for how many, which local, and the number of the signature.
    #[serde(default)]
    pub signatures: Vec<[u16; 4]>,
    /// The types at the places that are jumped to, as the file has them (`StackMapTable`).
    pub frames: Option<Vec<u8>>,
    /// In place of the bytes, if it is from a DEX file: each instruction with the unit where it begins, and the constants of
    /// this class in place of the numbers in that file. See `jvm/android/dalvik.rs`.
    #[serde(default)]
    pub dalvik: Option<Vec<(u32, determino_dex::Insn)>>,
    /// And how many units it has in that file, with the tables of its switches.
    #[serde(default)]
    pub units: usize,
    /// Whether the program says `synchronized`: there the monitor is taken by instructions, and the method's flag is another.
    #[serde(default)]
    pub synchronized: bool,
    /// The method's number in that file.
    #[serde(default)]
    pub number: u32,
}

impl Code {
    /// It only returns.
    pub(crate) fn is_empty(&self) -> bool {
        match &self.dalvik {
            Some(all) => matches!(all[..], [(_, determino_dex::Insn::ReturnVoid)]),
            None => self.bytes == [0xb1],
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ClassFile {
    pub name: String,
    /// 52 is Java 8's, and so on.
    pub version: u16,
    /// It was compiled with this version's preview features.
    pub is_preview: bool,
    pub flags: u16,
    /// As its source declares it, if it is a class within a class.
    pub inner_flags: Option<u16>,
    /// Its source file's name.
    pub source: Option<String>,
    /// The signature of the DEX file it is from.
    #[serde(default)]
    pub dex: Option<String>,
    /// And where that is.
    #[serde(default)]
    pub place: String,
    pub super_name: String,
    /// The classes of its fields that can't hold null, which the file lists to be loaded ahead of it (`LoadableDescriptors`):
    /// whether such a field is one depends on what its class is.
    #[serde(default)]
    pub ahead: Vec<String>,
    pub annotations: Option<Vec<u8>>,
    /// And those of the types that it extends.
    pub typed: Option<Vec<u8>>,
    /// Its generic signature, by the number of the constant; 0 is none.
    pub signature: u16,
    /// The class it shares private members with; none is itself.
    pub nest_host: Option<String>,
    pub nest_members: Vec<String>,
    /// Of a class within another: that one, unless it is within a method, and its simple name, unless it has none.
    pub outer: Option<(Option<String>, Option<String>)>,
    /// The classes declared in it.
    pub inner: Vec<String>,
    /// The other classes within a class that it names, itself left out: those within its methods, and those that it uses.
    pub other_inner: Vec<String>,
    /// The class it is within, and the method and its descriptor.
    pub enclosing: Option<(String, Option<(String, String)>)>,
    pub record: bool,
    /// The number of the program's own loader that defined it. 0: one of the JDK's.
    pub loader: u32,
    /// Each part of a record, with no code and no flags.
    pub parts: Vec<Member>,
    /// Of a sealed class: who may extend it.
    pub permitted: Option<Vec<String>>,
    /// It isn't the JDK's.
    pub program: bool,
    /// A debugger's: it may use what is private too, and is taken to be right.
    #[serde(default)]
    pub trusted: bool,
    /// Nobody finds it by its name, which has a number.
    pub hidden: bool,
    /// Of a hidden one: it stays as long as its loader. Else only as long as somebody has it.
    pub strong: bool,
    /// The constant that is the class itself.
    this: u16,
    /// Of a module: each service that it provides, and by which classes.
    pub provides: Vec<(String, Vec<String>)>,
    /// `@Contended`: its fields are kept off the cache lines of others.
    pub contended: bool,
    pub interfaces: Vec<String>,
    pub consts: Vec<Const>,
    pub fields: Vec<Member>,
    pub methods: Vec<Member>,
    /// Each bootstrap method: its handle and its arguments, as indexes.
    pub bootstraps: Vec<(u16, Vec<u16>)>,
}

impl ClassFile {
    /// Its constants as its bytes had them, without their number.
    pub fn constant_pool(&self) -> Vec<u8> {
        let mut out = vec![];
        for c in self.consts.iter().skip(1) {
            match c {
                Const::Utf8(t) => {
                    let bytes = utf8_of(t);
                    out.push(1);
                    out.extend((bytes.len() as u16).to_be_bytes());
                    out.extend(bytes);
                }
                Const::Int(n) => (out.push(3), out.extend(n.to_be_bytes())).1,
                Const::Float(n) => (out.push(4), out.extend(n.to_be_bytes())).1,
                Const::Long(n) => (out.push(5), out.extend(n.to_be_bytes())).1,
                Const::Double(n) => (out.push(6), out.extend(n.to_be_bytes())).1,
                Const::Text(tag, n) => (out.push(*tag), out.extend(n.to_be_bytes())).1,
                // A handle's first part has one byte.
                Const::Pair(15, kind, n) => (out.extend([15, *kind as u8]), out.extend(n.to_be_bytes())).1,
                Const::Pair(tag, a, b) => (out.push(*tag), out.extend(a.to_be_bytes()), out.extend(b.to_be_bytes())).2,
                Const::Other(_) => {}
            }
        }
        out
    }
}

/// A text as a class file has it, without its length.
pub fn utf8_of(text: &str) -> Vec<u8> {
    let mut bytes = vec![];
    for unit in units_of(text) {
        match unit {
            1..=0x7f => bytes.push(unit as u8),
            0 | 0x80..=0x7ff => bytes.extend([0xc0 | (unit >> 6) as u8, 0x80 | (unit & 0x3f) as u8]),
            _ => bytes.extend([0xe0 | (unit >> 12) as u8, 0x80 | (unit >> 6 & 0x3f) as u8, 0x80 | (unit & 0x3f) as u8]),
        }
    }
    bytes
}

/// Before the number of a constant that a class or a String names, and that is no text.
pub(crate) const NO_TEXT: &str = "a class file whose constant should be a text: ";

const TYPED: &str = "RuntimeVisibleTypeAnnotations";
const CONTENDED: &str = "Ljdk/internal/vm/annotation/Contended;";

pub(crate) struct In<'a>(pub(crate) &'a [u8]);

/// Where in a class file something is.
#[derive(Clone, Copy)]
pub(crate) enum Part {
    Flags,
    /// Which one, counted from 0.
    Interface(usize),
    Field(usize),
    Method(usize),
}

impl<'a> In<'a> {
    pub(crate) fn take(&mut self, n: usize) -> Result<&'a [u8], Stop> {
        if n > self.0.len() {
            return stop(TOO_SHORT);
        }
        let (a, b) = self.0.split_at(n);
        self.0 = b;
        Ok(a)
    }
    fn u1(&mut self) -> Result<u8, Stop> {
        Ok(self.take(1)?[0])
    }
    pub(crate) fn u2(&mut self) -> Result<u16, Stop> {
        Ok(self.take(2)?.iter().fold(0, |n, b| n << 8 | *b as u16))
    }
    fn u4(&mut self) -> Result<u32, Stop> {
        Ok(self.take(4)?.iter().fold(0, |n, b| n << 8 | *b as u32))
    }

    fn goes_over_constants(&mut self) -> Result<(), Stop> {
        let count = self.u2()? as usize;
        let mut at = 1;
        while at < count {
            let tag = self.u1()?;
            let size = match tag {
                1 => self.u2()? as usize,
                7 | 8 | 16 | 19 | 20 => 2,
                15 => 3,
                5 | 6 => 8,
                _ => 4,
            };
            self.take(size)?;
            at += 1 + matches!(tag, 5 | 6) as usize;
        }
        Ok(())
    }

    /// From the beginning of a class file: how many bytes there are from a part of it to the end.
    pub(crate) fn goes_to(mut self, part: Part) -> Result<usize, Stop> {
        self.take(8)?;
        self.goes_over_constants()?;
        let (fields, methods) = match part {
            Part::Flags => return Ok(self.0.len()),
            Part::Interface(n) => {
                // As OpenJ9 counts, which leaves out the class itself and how many interfaces there are.
                self.take(4 + 2 * n)?;
                return Ok(self.0.len());
            }
            Part::Field(n) => (n, None),
            Part::Method(n) => (usize::MAX, Some(n)),
        };
        self.take(6)?;
        let interfaces = self.u2()? as usize;
        self.take(2 * interfaces)?;
        self.skips_members(fields)?;
        if let Some(n) = methods {
            self.skips_members(n)?;
        }
        Ok(self.0.len())
    }

    /// Goes over the count of them, and as many of them as there are, but no more than these.
    fn skips_members(&mut self, most: usize) -> Result<(), Stop> {
        let count = self.u2()? as usize;
        for _ in 0..count.min(most) {
            self.take(6)?;
            for _ in 0..self.u2()? {
                self.take(2)?;
                let size = self.u4()? as usize;
                self.take(size)?;
            }
        }
        Ok(())
    }
}

impl ClassFile {
    /// Of bytes that are taken to have a class file's form. Those of a program are looked at before: see `jvm/form`.
    pub fn read(bytes: &[u8]) -> Result<ClassFile, Stop> {
        let mut r = In(bytes);
        if r.u4()? != 0xCAFE_BABE {
            return stop("a file that isn't a class file");
        }
        let version = r.u4()?;
        // The minor one is before it, and says this from 12's class files on.
        let (is_preview, version) = (version >> 16 == 0xffff && version as u16 >= 56, version as u16);
        let count = r.u2()?;
        let mut consts = vec![Const::Other(0)];
        while consts.len() < count as usize {
            let tag = r.u1()?;
            let read = match tag {
                1 => {
                    let n = r.u2()? as usize;
                    let text = java_utf8(r.take(n)?)?;
                    Const::Utf8(text)
                }
                3 => Const::Int(r.u4()? as i32),
                4 => Const::Float(r.u4()?),
                5 | 6 => {
                    let v = (r.u4()? as u64) << 32 | r.u4()? as u64;
                    // A long or a double takes two places.
                    consts.push(if tag == 5 { Const::Long(v as i64) } else { Const::Double(v) });
                    Const::Other(tag)
                }
                7 | 8 | 16 | 19 | 20 => Const::Text(tag, r.u2()?),
                9..=12 | 17 | 18 => Const::Pair(tag, r.u2()?, r.u2()?),
                15 => Const::Pair(tag, r.u1()? as u16, r.u2()?),
                _ => return stop(format!("a constant of tag {tag} in a class file")),
            };
            consts.push(read);
        }
        let mut c = ClassFile {
            name: String::new(),
            version,
            is_preview,
            flags: 0,
            inner_flags: None,
            source: None,
            dex: None,
            place: String::new(),
            super_name: String::new(),
            ahead: Vec::new(),
            contended: false,
            annotations: None,
            typed: None,
            signature: 0,
            nest_host: None,
            nest_members: Vec::new(),
            outer: None,
            inner: Vec::new(),
            other_inner: Vec::new(),
            enclosing: None,
            record: false,
            loader: 0,
            parts: Vec::new(),
            permitted: None,
            program: false,
            trusted: false,
            hidden: false,
            strong: false,
            this: 0,
            provides: Vec::new(),
            interfaces: Vec::new(),
            consts,
            fields: Vec::new(),
            methods: Vec::new(),
            bootstraps: Vec::new(),
        };
        c.flags = r.u2()?;
        c.flags = c.flags_known();
        c.this = r.u2()?;
        c.name = c.text(c.this)?.into();
        let above = r.u2()?;
        c.super_name = if above == 0 { String::new() } else { c.text(above)?.into() };
        for _ in 0..r.u2()? {
            let i = c.text(r.u2()?)?.into();
            c.interfaces.push(i);
        }
        c.fields = c.members(&mut r)?;
        c.methods = c.members(&mut r)?;
        for _ in 0..r.u2()? {
            let (name, n) = (c.text(r.u2()?)?, r.u4()? as usize);
            let bytes = r.take(n)?;
            let name = name.to_string();
            match c.attribute(&name, bytes) {
                // To a file of before there was such an attribute it means nothing, whatever is in it.
                Err(_) if version < since(&name) => {}
                read => read?,
            }
        }
        Ok(c)
    }

    /// One of the class itself.
    fn attribute(&mut self, name: &str, bytes: &[u8]) -> Result<(), Stop> {
        let mut a = In(bytes);
        if name == "RuntimeVisibleAnnotations" {
            self.contended = self.annotations(&mut a).iter().any(|a| a.0 == CONTENDED);
            self.annotations = Some(bytes.to_vec());
        } else if name == TYPED {
            self.typed = Some(bytes.to_vec());
        } else if name == "Signature" {
            self.signature = a.u2()?;
        } else if name == "LoadableDescriptors" && self.is_preview && self.version >= 72 {
            // HotSpot 28 loads these ahead, for its fields. Here only those count whose field can't hold null.
            let all = (0..a.u2()?).map(|_| Ok(self.text(a.u2()?)?.to_string())).collect::<Result<Vec<_>, Stop>>()?;
            let never_null = |d: &&String| self.fields.iter().any(|f| f.null_restricted && f.descriptor == **d);
            let named = |d: &String| d.strip_prefix('L').and_then(|d| d.strip_suffix(';')).map(String::from);
            self.ahead = all.iter().filter(never_null).filter_map(named).filter(|n| *n != self.name).collect();
        } else if name == "Module" && self.flags & crate::jvm::flags::MODULE != 0 {
            a.take(6)?;
            let required = a.u2()?;
            a.take(6 * required as usize)?;
            // What it exports, and what it opens.
            for _ in 0..2 {
                for _ in 0..a.u2()? {
                    a.take(4)?;
                    let to = a.u2()?;
                    a.take(2 * to as usize)?;
                }
            }
            let used = a.u2()?;
            a.take(2 * used as usize)?;
            for _ in 0..a.u2()? {
                let mut names = Vec::new();
                let service = self.text(a.u2()?)?.replace('/', ".");
                for _ in 0..a.u2()? {
                    names.push(self.text(a.u2()?)?.replace('/', "."));
                }
                self.provides.push((service, names));
            }
        } else if name == "Record" {
            self.record = true;
            for _ in 0..a.u2()? {
                let part = self.member_of(&mut a, 0)?;
                self.parts.push(part);
            }
        } else if name == "PermittedSubclasses" {
            let mut all = Vec::new();
            for _ in 0..a.u2()? {
                all.push(self.text(a.u2()?)?.to_string());
            }
            self.permitted = Some(all);
        } else if name == "NestHost" {
            self.nest_host = Some(self.text(a.u2()?)?.into());
        } else if name == "NestMembers" {
            for _ in 0..a.u2()? {
                let member = self.text(a.u2()?)?.to_string();
                self.nest_members.push(member);
            }
        } else if name == "EnclosingMethod" {
            let (class, method) = (self.text(a.u2()?)?.to_string(), a.u2()?);
            let method = match method {
                0 => None,
                m => match self.get(m)? {
                    Const::Pair(_, name, descriptor) => {
                        Some((self.text(*name)?.to_string(), self.text(*descriptor)?.to_string()))
                    }
                    _ => return stop("an enclosing method that is none"),
                },
            };
            self.enclosing = Some((class, method));
        } else if name == "InnerClasses" {
            for _ in 0..a.u2()? {
                let inner = a.u2()?;
                let (outer, simple) = (a.u2()?, a.u2()?);
                let flags = a.u2()?;
                let named = |i: u16| (i != 0).then(|| self.text(i).map(String::from)).transpose();
                let (outer, simple) = (named(outer)?, named(simple)?);
                let inner = self.text(inner)?.to_string();
                if inner == self.name {
                    self.inner_flags = Some(flags);
                    self.outer = Some((outer, simple));
                } else if outer.as_ref() == Some(&self.name) {
                    self.inner.push(inner);
                } else {
                    self.other_inner.push(inner);
                }
            }
        } else if name == "SourceFile" {
            self.source = Some(self.text(a.u2()?)?.into());
        } else if name == "BootstrapMethods" {
            let mut all = Vec::new();
            for _ in 0..a.u2()? {
                let handle = a.u2()?;
                let n = a.u2()?;
                all.push((handle, (0..n).map(|_| a.u2()).collect::<Result<_, _>>()?));
            }
            self.bootstraps = all;
        }
        Ok(())
    }

    /// A JVM heeds the JDK's own annotations in the JDK's classes alone, but for `@Contended` if an option says so.
    pub(crate) fn not_the_jdks(&mut self, keeps_apart: bool) {
        self.program = true;
        self.contended &= keeps_apart;
        for m in self.fields.iter_mut().chain(&mut self.methods) {
            m.contended.take_if(|_| !keeps_apart);
            (m.in_place, m.sensitive, m.forced) = (false, false, false);
            (m.veiled, m.of_form, m.reserved, m.scoped, m.stable) = (false, false, false, false, false);
        }
    }

    /// It is a loader's of the program: it, and the classes that it names, are as that one sees them. See `jvm/loaders.rs`.
    pub(crate) fn defined_by(&mut self, loader: u32) {
        let at = self.this as usize;
        self.loader = loader;
        self.name = seen_by(loader, &self.name);
        self.consts[at] = Const::Text(7, self.consts.len() as u16);
        self.consts.push(Const::Utf8(self.name.clone()));
        let outer = self.outer.iter_mut().filter_map(|o| o.0.as_mut());
        let enclosing = self.enclosing.iter_mut().map(|e| &mut e.0);
        let lists = [&mut self.interfaces, &mut self.inner, &mut self.other_inner, &mut self.ahead]
            .into_iter()
            .chain(&mut self.permitted)
            .flatten();
        for n in lists.chain([&mut self.super_name]).chain(&mut self.nest_host).chain(outer).chain(enclosing) {
            if !n.is_empty() && !n.contains("//") {
                *n = seen_by(loader, n);
            }
        }
    }

    /// Under this name nobody finds it. What it says of itself is of this class (JVMS 5.4.3.1 and `defineHiddenClass`).
    pub(crate) fn hide(&mut self, name: String) {
        self.consts[self.this as usize] = Const::Text(7, self.consts.len() as u16);
        self.consts.push(Const::Utf8(name.clone()));
        (self.name, self.hidden) = (name, true);
        // No trace shows their frames.
        self.methods.iter_mut().for_each(|m| m.veiled = true);
    }

    /// Their types, and of each the text that is its last value. A JVM looks for a few of them. If they aren't as they should be, it
    /// finds none, and it is only reflection that minds.
    fn annotations(&self, a: &mut In) -> Vec<(String, String)> {
        self.annotations_of(a).unwrap_or_default()
    }

    fn annotations_of(&self, a: &mut In) -> Result<Vec<(String, String)>, Stop> {
        let mut out = Vec::new();
        for _ in 0..a.u2()? {
            let name = self.text(a.u2()?)?.to_string();
            let mut value = String::new();
            for _ in 0..a.u2()? {
                a.u2()?;
                if a.0.first() == Some(&b's') {
                    a.take(1)?;
                    value = self.text(a.u2()?)?.into();
                } else {
                    skip_value(a, 0)?;
                }
            }
            out.push((name, value));
        }
        Ok(out)
    }

    fn members(&self, r: &mut In) -> Result<Vec<Member>, Stop> {
        let count = r.u2()?;
        (0..count).map(|_| r.u2().and_then(|flags| self.member_of(r, flags))).collect()
    }

    fn member_of(&self, r: &mut In, flags: u16) -> Result<Member, Stop> {
        let (name, descriptor): (String, String) = (self.text(r.u2()?)?.into(), self.text(r.u2()?)?.into());
        let (mut code, mut constant, mut in_place, mut contended) = (None, None, false, None);
        let (mut veiled, mut of_form, mut reserved, mut scoped, mut forced) = (false, false, false, false, false);
        let (mut typed, mut parameters, mut stable, mut null_restricted) = (None, None, false, false);
        let (mut sensitive, mut annotations, mut signature, mut exceptions) =
            (false, [None, None, None], 0, Vec::new());
        for _ in 0..r.u2()? {
            let (what, n) = (self.text(r.u2()?)?, r.u4()? as usize);
            let bytes = r.take(n)?;
            let mut a = In(bytes);
            if what == "ConstantValue" {
                constant = Some(a.u2()?);
            }
            if what == TYPED {
                typed = Some(bytes.to_vec());
            }
            if what == "MethodParameters" {
                let count = a.take(1)?[0];
                parameters = Some((0..count).map(|_| Ok((a.u2()?, a.u2()?))).collect::<Result<_, Stop>>()?);
            }
            if what == "Signature" && self.version >= since("Signature") {
                signature = a.u2()?;
            }
            if what == "Exceptions" {
                exceptions = (0..a.u2()?).map(|_| a.u2()).collect::<Result<_, _>>()?;
            }
            let kinds = ["RuntimeVisibleAnnotations", "RuntimeVisibleParameterAnnotations", "AnnotationDefault"];
            if let Some(i) = kinds.iter().position(|k| *k == what) {
                annotations[i] = Some(bytes.to_vec());
            }
            if what == "RuntimeVisibleAnnotations" {
                for (name, value) in self.annotations(&mut a) {
                    forced |= name == "Ljdk/internal/vm/annotation/ForceInline;";
                    stable |= name == "Ljdk/internal/vm/annotation/Stable;";
                    null_restricted |= name == "Ljdk/internal/vm/annotation/NullRestricted;";
                    in_place |= name == "Ljdk/internal/vm/annotation/IntrinsicCandidate;";
                    sensitive |= name == "Ljdk/internal/reflect/CallerSensitive;";
                    veiled |= name == "Ljdk/internal/vm/annotation/Hidden;";
                    scoped |= name == "Ljdk/internal/misc/ScopedMemoryAccess$Scoped;";
                    reserved |= name == "Ljdk/internal/vm/annotation/ReservedStackAccess;";
                    of_form |= name == "Ljava/lang/invoke/LambdaForm$Compiled;";
                    if name == CONTENDED {
                        contended = Some(value);
                    }
                }
            }
            if what == "Code" {
                let stack = a.u2()?;
                let locals = a.u2()?;
                let n = a.u4()? as usize;
                let bytes = a.take(n)?.to_vec();
                let mut handlers = Vec::new();
                for _ in 0..a.u2()? {
                    handlers.push([a.u2()?, a.u2()?, a.u2()?, a.u2()?]);
                }
                let (mut lines, mut names, mut signatures, mut frames) = (Vec::new(), Vec::new(), Vec::new(), None);
                for _ in 0..a.u2()? {
                    let (what, n) = (self.text(a.u2()?)?, a.u4()? as usize);
                    let bytes = a.take(n)?;
                    let mut l = In(bytes);
                    if what == "LineNumberTable" {
                        for _ in 0..l.u2()? {
                            lines.push((l.u2()?, l.u2()?));
                        }
                    } else if what == "LocalVariableTable" {
                        for _ in 0..l.u2()? {
                            names.push([l.u2()?, l.u2()?, l.u2()?, l.u2()?, l.u2()?]);
                        }
                    } else if what == "LocalVariableTypeTable" {
                        for _ in 0..l.u2()? {
                            let (from, size, _, signature, local) = (l.u2()?, l.u2()?, l.u2()?, l.u2()?, l.u2()?);
                            signatures.push([from, size, local, signature]);
                        }
                    } else if what == "StackMapTable" {
                        frames = Some(bytes.to_vec());
                    }
                }
                // Who looks at a frame finds no local there that the frame hasn't got.
                names.retain(|n: &[u16; 5]| {
                    let is_wide = self.text(n[3]).is_ok_and(|d| matches!(d, "J" | "D"));
                    n[4] as usize + (is_wide as usize) < locals as usize
                });
                code = Some(Code {
                    stack,
                    locals,
                    bytes,
                    handlers,
                    lines,
                    names,
                    signatures,
                    frames,
                    dalvik: None,
                    units: 0,
                    synchronized: false,
                    number: 0,
                });
            }
        }
        // HotSpot 28 makes such a field strict itself.
        let is_strict = null_restricted && self.is_preview && self.version >= 72 && descriptor.starts_with('L');
        let flags = if is_strict { flags | 0x800 } else { flags };
        Ok(Member {
            flags,
            name,
            descriptor,
            code,
            constant,
            in_place,
            forced,
            stable,
            null_restricted,
            sensitive,
            reserved,
            scoped,
            veiled,
            of_form,
            annotations,
            signature,
            exceptions,
            typed,
            parameters,
            contended,
        })
    }

    /// Whether there is a constant of this number. None has 0.
    pub(crate) fn has(&self, i: u16) -> bool {
        (1..self.consts.len()).contains(&(i as usize))
    }

    pub fn get(&self, i: u16) -> Result<&Const, Stop> {
        self.consts.get(i as usize).ok_or_else(|| Stop("a constant that isn't there".into()))
    }

    /// The text at an index, or the one that a class or a String there names.
    pub fn text(&self, i: u16) -> Result<&str, Stop> {
        match self.get(i)? {
            Const::Utf8(s) => Ok(s),
            // One that names another such, or itself, names no text.
            Const::Text(_, i) => match self.consts.get(*i as usize) {
                Some(Const::Utf8(s)) => Ok(s),
                _ => stop(format!("{NO_TEXT}{i}")),
            },
            c => stop(format!("a text was looked for in a class file, and there is {c:?}")),
        }
    }

    pub fn pair(&self, i: u16) -> Result<(u16, u16), Stop> {
        match self.get(i)? {
            Const::Pair(_, a, b) => Ok((*a, *b)),
            c => stop(format!("a pair was looked for in a class file, and there is {c:?}")),
        }
    }

    /// A field or a method that is named: its class, its name, its descriptor.
    pub fn member(&self, i: u16) -> Result<(&str, &str, &str), Stop> {
        let (class, name) = self.pair(i)?;
        let (name, descriptor) = self.pair(name)?;
        Ok((self.text(class)?, self.text(name)?, self.text(descriptor)?))
    }
}

/// Java's variant of UTF-8 (JVMS 4.4.7): zero in two bytes, and a character beyond 16 bits as two halves of three.
pub(crate) fn java_utf8(b: &[u8]) -> Result<String, Stop> {
    let mut units = Vec::new();
    let mut i = 0;
    while i < b.len() {
        let low = |j: usize| b.get(i + j).map(|b| (b & 0x3f) as u16).unwrap_or(0);
        let (unit, n) = match b[i] >> 4 {
            0..=7 => (b[i] as u16, 1),
            12 | 13 => ((b[i] as u16 & 0x1f) << 6 | low(1), 2),
            _ => ((b[i] as u16 & 0xf) << 12 | low(1) << 6 | low(2), 3),
        };
        units.push(unit);
        i += n;
    }
    Ok(text_of(&units))
}

/// The version of class files that an attribute of a class came with.
fn since(attribute: &str) -> u16 {
    match attribute {
        "Signature" | "EnclosingMethod" => 49,
        "BootstrapMethods" => 51,
        "NestHost" | "NestMembers" => 55,
        "Record" => 60,
        "PermittedSubclasses" => 61,
        _ => 0,
    }
}

/// A value in an annotation (JVMS 4.7.16.1), which nobody asked for. So many in each other are none that a JVM looks for.
fn skip_value(a: &mut In, deep: usize) -> Result<(), Stop> {
    if deep > 100 {
        return stop("annotations in annotations");
    }
    match a.take(1)?[0] {
        b'e' => {
            a.u4()?;
        }
        b'@' => {
            a.u2()?;
            for _ in 0..a.u2()? {
                a.u2()?;
                skip_value(a, deep + 1)?;
            }
        }
        b'[' => {
            for _ in 0..a.u2()? {
                skip_value(a, deep + 1)?;
            }
        }
        _ => {
            a.u2()?;
        }
    }
    Ok(())
}

/// Java's Strings can have half of a pair of surrogates, and Rust's can't. This stands before what stands for one: a
/// code point that isn't a character's, and before itself for itself. So no two of Java's are the same here.
const ESCAPE: char = '\u{10ffff}';
/// Half of a pair is so much higher after it.
const HALF: u32 = 0xf0000 - 0xd800;

/// UTF-16 as a text.
pub(crate) fn text_of(units: &[u16]) -> String {
    let mut out = String::new();
    for c in char::decode_utf16(units.iter().copied()) {
        match c {
            Ok(ESCAPE) => out.extend([ESCAPE; 2]),
            Ok(c) => out.push(c),
            Err(half) => {
                let c = char::from_u32(half.unpaired_surrogate() as u32 + HALF);
                out.extend([ESCAPE, c.expect("one for private use")]);
            }
        }
    }
    out
}

/// And back.
pub(crate) fn units_of(text: &str) -> Vec<u16> {
    let (mut out, mut all) = (Vec::new(), text.chars());
    while let Some(c) = all.next() {
        match if c == ESCAPE { all.next() } else { None } {
            Some(c) if c != ESCAPE => out.push((c as u32 - HALF) as u16),
            _ => out.extend_from_slice(c.encode_utf16(&mut [0; 2])),
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A table may name places that a frame hasn't got. Of a long there have to be both halves.
    #[test]
    fn locals_that_no_frame_has_are_left_out() {
        let two = |n: u16| n.to_be_bytes().to_vec();
        let text = |s: &str| [vec![1], two(s.len() as u16), s.as_bytes().to_vec()].concat();
        let attribute = |name: u16, b: Vec<u8>| [two(name), (b.len() as u32).to_be_bytes().to_vec(), b].concat();
        let locals = [(7, 0), (7, 2), (8, 1), (8, 2), (7, 3), (7, 65535)];
        let table = locals.iter().flat_map(|(d, at)| [0, 1, 6, *d, *at]).flat_map(two);
        let table = attribute(5, two(locals.len() as u16).into_iter().chain(table).collect());
        // The most on the stack, three locals, one instruction, no handlers, one attribute.
        let code = [two(0), two(3), vec![0, 0, 0, 1, 0xb1], two(0), two(1), table].concat();
        let constants = [text("A"), vec![7, 0, 1], text("()V"), text("Code"), text("LocalVariableTable"), text("x")];
        let parts = [
            vec![0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 52],
            two(9),
            constants.concat(),
            text("I"),
            text("J"),
            // Its flags, itself, nobody above, no interfaces, no fields, one method.
            [0x21, 2, 0, 0, 0, 1, 9, 6, 3, 1].into_iter().flat_map(two).collect(),
            attribute(4, code),
            two(0),
        ];
        let file = ClassFile::read(&parts.concat()).unwrap();
        let kept: Vec<_> = file.methods[0].code.as_ref().unwrap().names.iter().map(|n| (n[3], n[4])).collect();
        assert_eq!(kept, [(7, 0), (7, 2), (8, 1)]);
    }
}
