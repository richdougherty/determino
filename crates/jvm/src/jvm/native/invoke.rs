//! What HotSpot does beneath `java.lang.invoke`; all above it is the JDK's own code. A call through a method handle or
//! an invokedynamic asks the JDK once which method it stands for, and from then on calls that. Members are looked up
//! for a MemberName, the last step of a call goes to the method that such a name holds, and classes are made of bytes.

use crate::guest::{stop, Stop};
use crate::jvm::classfile::{ClassFile, Const};
use crate::jvm::layout::Width;
use crate::jvm::link::{call, class_in, slots, types, INTERFACE, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::{hidden_name, plain, seen_by, shown};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::reflect::box_of;
use crate::jvm::resolve::ABSTRACT;
use crate::jvm::{Asked, Do, Element, Flavour, Handler, If, Ins, Jvm, Ref, Tail, Trouble, Ty};
use serde::{Deserialize, Serialize};
use Ins::*;

pub(crate) const HANDLE: &str = "java/lang/invoke/MethodHandle";
pub(crate) const VAR_HANDLE: &str = "java/lang/invoke/VarHandle";
const NATIVES: &str = "java/lang/invoke/MethodHandleNatives";
const MEMBER: &str = "java/lang/invoke/MemberName";
pub(crate) const RESOLVED: &str = "java/lang/invoke/ResolvedMethodName";
const HELD: &str = "Ljava/lang/invoke/ResolvedMethodName;";
pub(crate) const MIRROR: &str = "Ljava/lang/Class;";
const OBJECT: &str = "Ljava/lang/Object;";
const TEXT: &str = "Ljava/lang/String;";

// A MemberName's flags.
const IS_METHOD: i64 = 0x1_0000;
const IS_CONSTRUCTOR: i64 = 0x2_0000;
const IS_FIELD: i64 = 0x4_0000;
const SENSITIVE: i64 = 0x10_0000;
const TRUSTED: i64 = 0x20_0000;
/// 28 with previews: a store of null throws, and `java.lang.invoke` looks at it first.
const NEVER_NULL: i64 = 0x80_0000;
const KIND: u32 = 24;
// Its kinds of reference: those of the class file (JVMS 5.4.3.5).
const GET_FIELD: i64 = 1;
const GET_STATIC: i64 = 2;
const PUT_FIELD: i64 = 3;
const PUT_STATIC: i64 = 4;
pub(crate) const CALL_VIRTUAL: i64 = 5;
const CALL_STATIC: i64 = 6;
const CALL_SPECIAL: i64 = 7;
const NEW: i64 = 8;
const CALL_INTERFACE: i64 = 9;

/// Of a class that is defined: another may see its private members; nobody finds it by its name.
const NEST_MATE: i64 = 1;
const HIDDEN: i64 = 2;
/// It is let go only with its loader.
const STRONG: i64 = 4;
/// HotSpot heeds the JDK's own annotations in it.
const HEEDED: i64 = 8;

/// The class of an exception, and its message.
type Thrown = (String, Option<String>);

/// Why something couldn't be linked, and the cause of that.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Unlinked {
    error: Thrown,
    cause: Option<Thrown>,
}

/// What a MemberName is told: the class that has it, its flags, the method (none: -1), and where it is: a field's
/// offset, or the selector of a method that depends on the object.
type Member = [i64; 4];

/// A type as an error's message has it.
pub(crate) fn type_shown(d: &str) -> String {
    let dims = d.bytes().take_while(|b| *b == b'[').count();
    let of = &d[dims..];
    let of = if of.len() > 1 { shown(class_in(of)) } else { Jvm::primitive_name(of).to_string() };
    of + &"[]".repeat(dims)
}

/// A method in HotSpot's words.
pub(crate) fn method_shown(class: &str, name: &str, takes: Vec<&str>, gives: &str) -> String {
    let takes: Vec<_> = takes.iter().map(|t| type_shown(t)).collect();
    format!("method '{} {class}.{name}({})'", type_shown(gives), takes.join(", "))
}

impl Jvm {
    /// The methods of MethodHandle that take whatever they are given and are the JVM's: each jumps to the method that a
    /// MemberName holds, its last argument, or the one of the handle's form. None: it isn't one of them.
    pub(crate) fn jump(&mut self, name: &str) -> Option<u32> {
        let (short, descriptor) = (name.split('(').next()?, &name[name.find('(')?..]);
        let how = match short {
            "linkToStatic" => Tail::Static,
            "linkToSpecial" | "invokeBasic" => Tail::Special,
            "linkToVirtual" => Tail::Virtual,
            "linkToInterface" => Tail::Interface,
            _ => return None,
        };
        let named = format!("the JVM's {name}");
        if let Some(m) = self.method_names.get(named.as_str()) {
            return Some(*m);
        }
        let n = slots(&types(descriptor).0) + (short == "invokeBasic") as u32;
        let mut code = if short == "invokeBasic" {
            let form = "java/lang/invoke/LambdaForm";
            vec![
                Local(0),
                self.get(HANDLE, "form", &format!("L{form};")),
                self.get(form, "vmentry", &format!("L{MEMBER};")),
            ]
        } else {
            vec![Local(n as u16 - 1)]
        };
        match how {
            Tail::Static | Tail::Special => {
                code.push(self.get(MEMBER, "method", HELD));
                code.extend(self.word(RESOLVED, "vmtarget"));
            }
            Tail::Virtual | Tail::Interface => code.extend(self.word(MEMBER, "vmindex")),
        }
        code.push(Jump(how));
        Some(self.made(&named, n, n, code))
    }

    /// Adds: the MethodType of a descriptor.
    fn method_type(&mut self, by: u32, descriptor: &str) -> Vec<Ins> {
        let descriptor = &self.method_type_seen(by, descriptor);
        let (takes, gives) = types(descriptor);
        let mut code = Vec::new();
        if self.loader_of(by) > 0 || !self.is_jdks(by) {
            // Each is looked for in turn, and may not be there or not be for this class.
            for d in takes.iter().chain([&gives]).filter(|d| d.len() > 1) {
                code.extend([self.mirror_of(d), Sees(by, true), Pop(1)]);
            }
        }
        code.push(self.mirror_of(gives));
        code.extend(self.mirrors(takes.iter().copied()));
        let takes = "(Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/invoke/MethodType;";
        code.push(self.refer(match self.flavour == Flavour::Art {
            true => call(STATICALLY, "java/lang/invoke/MethodType", &format!("methodType{takes}")),
            false => call(STATICALLY, NATIVES, &format!("findMethodHandleType{takes}")),
        }));
        code
    }

    /// The method that asks the JDK, for one call through a method handle or a VarHandle, what to call.
    pub(crate) fn link_call(&mut self, site: u32, caller: u32, class: &str, name: &str) -> u32 {
        let (short, descriptor) = name.split_at(name.find('(').unwrap_or(0));
        let by = caller;
        if self.flavour == Flavour::Art {
            let m = self.call_by_handle(name);
            let code = [vec![Const(m as i64)], self.method_type(by, descriptor), vec![Links(site), Return]].concat();
            return self.made_linking(&format!("the linking of the call {site}"), None, 1, code);
        }
        let caller = Const(self.mirror(caller));
        let mut ask = vec![caller, Const(CALL_VIRTUAL), self.refer(Ref::Mirror(class.into()))];
        ask.push(self.refer(Ref::Text(short.into())));
        ask.extend(self.method_type(by, descriptor));
        let link = format!("linkMethod({MIRROR}I{MIRROR}{TEXT}{OBJECT}[{OBJECT})L{MEMBER};");
        self.linking(site, None, ask, &link)
    }

    /// The same for an invokedynamic.
    pub(crate) fn link_site(&mut self, site: u32, class: u32, index: u16) -> Result<u32, Stop> {
        let file = self.classes[class as usize].file.clone().expect("it has an invokedynamic");
        let (mut ask, name, descriptor) = self.bootstrap(class, &file, index)?;
        ask.push(self.refer(Ref::Text(name)));
        ask.extend(self.method_type(class, &descriptor));
        ask.extend(self.static_arguments(class, &file, index)?);
        let number = if self.version.numbers_what_it_links { "I" } else { "" };
        let link = format!("linkCallSite({OBJECT}{number}{OBJECT}{OBJECT}{OBJECT}{OBJECT}[{OBJECT})L{MEMBER};");
        match self.flavour {
            Flavour::OpenJ9 => {
                let takes = slots(&types(&descriptor).0);
                return Ok(self.linking_once(site, takes, ask, &link));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        Ok(self.linking(site, Some(Asked::Site(site)), ask, &link))
    }

    /// OpenJ9 asks a bootstrap method once, whatever it throws. If that isn't a call site, the call is linked to code that
    /// throws a new error at each call, always because of the same object. What fails before the bootstrap is asked, such as
    /// the classes of the call's type, isn't kept.
    fn linking_once(&mut self, site: u32, takes: u32, ask: Vec<Ins>, link: &str) -> u32 {
        const FAILED: &str = "java/lang/BootstrapMethodError";
        const THROWABLE: &str = "java/lang/Throwable";
        let [known, unknown] = [(Local(takes as u16), 1), (Const(0), 0)].map(|(cause, with)| {
            let init = self.refer(call(SPECIAL, FAILED, &format!("<init>(L{THROWABLE};)V")));
            let code = vec![self.refer(Ref::New(FAILED.into())), Dup(1, 0), cause, init, Throw];
            self.made(
                &format!("throw that the bootstrap of a call of {takes} and {with} failed"),
                takes + with,
                takes + with,
                code,
            )
        });
        let mut code = Code::new(&[LinkBegins]);
        code.add(&self.link_code(site, ask, link));
        let at = code.len();
        let is_one = self.refer(Ref::InstanceOf(FAILED.into()));
        let cause = self.refer(call(VIRTUAL, THROWABLE, &format!("getCause()L{THROWABLE};")));
        let message = self.refer(call(VIRTUAL, THROWABLE, &format!("getMessage(){TEXT}")));
        let cast = self.refer(call(VIRTUAL, "java/lang/Class", &format!("cast({OBJECT}){OBJECT}")));
        code.add(&[SetLocal(1), Local(1), is_one, If(self::If::Eq, label(0))]);
        code.add(&[Local(1), cause, SetLocal(2), Local(2), If(self::If::Ne, label(1))]);
        // Without a cause the library takes its message for one, and that can't be, unless it has none either.
        code.add(&[self.refer(Ref::Mirror(THROWABLE.into())), Local(1), message, cast, Pop(1)]);
        code.add(&[Const(unknown as i64), Const(0), Links(site), Return]);
        code.mark(1).add(&[Local(2), SetLocal(1)]);
        code.mark(0).add(&[Const(known as i64), Local(1), Links(site), Return]);
        let fails = code.len();
        code.add(&[LinkFails(None), Throw]);
        let code = code.end();
        // The call of `linkCallSite`: right before what takes its answer apart.
        let asks =
            code[..at as usize].iter().rposition(|i| *i == Local(0)).expect("the array that it answers in") as u32;
        let asks =
            code[..asks as usize].iter().rposition(|i| *i == Local(0)).expect("the same, that it is given") as u32 + 1;
        let m = self.made(&format!("the linking of the call {site}"), 0, 3, code);
        let of = |from, to, at| Handler { from, to, at, class: None };
        self.methods[m as usize].handlers = vec![of(asks, asks + 1, at), of(1, fails, fails)];
        m
    }

    /// The JDK's code is asked, with an array to answer in, and the call linked to that.
    fn link_code(&mut self, site: u32, ask: Vec<Ins>, link: &str) -> Vec<Ins> {
        let mut code = vec![Const(1), self.refer(Ref::NewArray(format!("[{OBJECT}"))), SetLocal(0)];
        code.extend(ask);
        code.extend([Local(0), self.refer(call(STATICALLY, NATIVES, link))]);
        code.push(self.get(MEMBER, "method", HELD));
        code.extend(self.word(RESOLVED, "vmtarget"));
        code.extend([Local(0), Const(0), GetElement(Element::Reference), Links(site), Return]);
        code
    }

    fn linking(&mut self, site: u32, keeps: Option<Asked>, ask: Vec<Ins>, link: &str) -> u32 {
        let code = self.link_code(site, ask, link);
        self.made_linking(&format!("the linking of the call {site}"), keeps, 1, code)
    }

    /// A JVM loads each class that a call's bootstrap names before the call is linked, whether it is used then or not. The
    /// method that loads those of them that aren't there yet, or throws what it threw before; None if all are there.
    /// The JDK's own calls are left out: its classes are there.
    pub(crate) fn loads_named(&mut self, site: u32, by: u32, named: Vec<&str>) -> Option<u32> {
        if self.is_jdks(by) {
            return None;
        }
        let missing: Vec<_> = named.into_iter().filter(|name| self.class_seen(by, name).is_none()).collect();
        if missing.is_empty() {
            return None;
        }
        if let Some(throws) = self.throws_again(Asked::Site(site)) {
            return Some(throws);
        }
        let mut code: Vec<_> =
            missing.iter().flat_map(|name| [self.refer(Ref::Mirror((*name).into())), Pop(1)]).collect();
        code.push(Return);
        // OpenJ9 asks anew each time.
        let is_hotspot = match self.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        let keeps = is_hotspot.then_some(Asked::Site(site));
        Some(self.made_linking(&format!("the loading of {missing:?} for the call {site}"), keeps, 0, code))
    }

    /// A method that ends by `Links` or `Keeps`, and by `LinkFails` if the JDK's code throws.
    /// If it `keeps` the error, nobody is asked again, and who comes too late takes what another thread was given.
    fn made_linking(&mut self, name: &str, keeps: Option<Asked>, locals: u32, mut code: Vec<Ins>) -> u32 {
        code.insert(0, LinkBegins);
        let to = code.len() as u32 - 2;
        if keeps.is_some() {
            const THROWABLE: &str = "java/lang/Throwable";
            let (error, message) = (locals as u16, Call(self.message_kept()));
            let cause = self.get(THROWABLE, "cause", "Ljava/lang/Throwable;");
            code.extend([SetLocal(error), Local(error), Local(error), message]);
            code.extend([Local(error), cause, Local(error), cause, message, LinkFails(keeps)]);
            let at = code.len() as u32;
            code.extend([If(self::If::Eq, at + 2), Return, Local(error), Throw]);
        } else {
            code.extend([LinkFails(None), Throw]);
        }
        let m = self.made(name, 0, locals + keeps.is_some() as u32, code);
        self.methods[m as usize].handlers.push(Handler { from: 1, to, at: to + 2, class: None });
        m
    }

    /// The method that gives an exception's message as a constant. Null if it has none, or is none.
    fn message_kept(&mut self) -> u32 {
        const NAME: &str = "the message of an exception to keep";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let message = self.get("java/lang/Throwable", "detailMessage", TEXT);
        let hears = self.hearing();
        let mut code = Code::new(&[Local(0), If(self::If::Eq, label(0)), Local(0), message, SetLocal(0), Local(0)]);
        code.add(&[If(self::If::Eq, label(0)), Local(0), hears, ReturnValue]);
        let code = code.mark(0).add(&[Const(0), ReturnValue]).end();
        self.made(NAME, 1, 1, code)
    }

    /// The JDK's code threw this instead of linking: the error and its message, and the same of its cause. Whether
    /// another thread has found an answer meanwhile. Only a `LinkageError` is for good: there may be more room later.
    /// Simple: one of a class of the program's own isn't kept.
    pub(crate) fn could_not_link(&mut self, asked: Asked, told: [(i64, i64); 2]) -> Result<bool, Trouble> {
        let is_there = match asked {
            Asked::Site(site) => self.linked.contains_key(&site),
            Asked::Constant(class, index) => self.resolved.contains_key(&((class as u64) << 16 | index as u64)),
        };
        if is_there || self.unlinked.iter().any(|u| u.0 == asked) {
            return Ok(true);
        }
        let [error, cause] = told;
        let words = |(object, message): (i64, i64)| -> Result<Option<Thrown>, Trouble> {
            if object == 0 {
                return Ok(None);
            }
            let text = if message == 0 { None } else { Some(self.literal(message)?.to_string()) };
            Ok(Some((self.class_of(object)?.name.to_string(), text)))
        };
        let (error_told, cause) =
            (words(error)?.expect("it was thrown"), if cause == error { None } else { words(cause)? });
        let thrown = self.object(error.0)?.class;
        let lasts = self.known("java/lang/LinkageError").is_ok_and(|l| self.is_a(thrown, l));
        if lasts && !self.is_programs(&error_told.0) {
            // Of a call HotSpot keeps no cause.
            let cause = cause.filter(|_| matches!(asked, Asked::Constant(..)));
            self.unlinked.push((asked, Unlinked { error: error_told, cause }));
        }
        Ok(false)
    }

    /// The method that throws the error with which this couldn't be linked before, a new one.
    pub(crate) fn throws_again(&mut self, asked: Asked) -> Option<u32> {
        let Unlinked { error, cause } = self.unlinked.iter().find(|u| u.0 == asked)?.1.clone();
        let Some(cause) = cause else { return Some(self.thrower(&error.0, error.1)) };
        let name = format!("throw again {error:?} because of {cause:?}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Some(*m);
        }
        let mut code = vec![];
        for (class, message) in [&error, &cause] {
            code.extend([self.refer(Ref::New(class.clone())), Dup(1, 0)]);
            code.extend(message.as_ref().map(|m| self.refer(Ref::Text(m.clone()))));
            let init = if message.is_some() { format!("<init>({TEXT})V") } else { "<init>()V".into() };
            code.push(self.refer(call(SPECIAL, class, &init)));
        }
        let because = "initCause(Ljava/lang/Throwable;)Ljava/lang/Throwable;";
        code.extend([self.refer(call(VIRTUAL, "java/lang/Throwable", because)), Throw]);
        Some(self.made(&name, 0, 0, code))
    }

    /// Who asks, and the bootstrap's handle; its name and descriptor.
    fn bootstrap(&mut self, class: u32, file: &ClassFile, index: u16) -> Result<(Vec<Ins>, String, String), Stop> {
        let (bootstrap, name) = file.pair(index)?;
        let (name, descriptor) = file.pair(name)?;
        let Some((handle, _)) = file.bootstraps.get(bootstrap as usize) else {
            return stop("a constant without its bootstrap");
        };
        let mut ask = vec![Const(self.mirror(class))];
        if self.version.numbers_what_it_links {
            // It is told the constant's number too, and does nothing with it.
            ask.push(Const(index as i64));
        }
        ask.push(self.refer(Ref::Constant { class, index: *handle }));
        Ok((ask, file.text(name)?.into(), file.text(descriptor)?.into()))
    }

    /// None is null, one is itself, and more are in an array.
    fn static_arguments(&mut self, class: u32, file: &ClassFile, index: u16) -> Result<Vec<Ins>, Stop> {
        let all = &file.bootstraps[file.pair(index)?.0 as usize].1;
        let mut code = Vec::new();
        if all.is_empty() {
            code.push(Const(0));
        }
        if all.len() > 1 {
            code.extend([Const(all.len() as i64), self.refer(Ref::NewArray(format!("[{OBJECT}")))]);
        }
        for (i, a) in all.iter().enumerate() {
            if all.len() > 1 {
                code.extend([Dup(1, 0), Const(i as i64)]);
            }
            let (load, of) = self.constant(class, file, *a)?;
            code.push(load);
            code.extend(self.boxed(&of));
            if all.len() > 1 {
                code.push(PutElement(Element::Reference));
            }
        }
        Ok(code)
    }

    /// Loads a constant, and its type.
    pub(crate) fn constant(&mut self, class: u32, file: &ClassFile, i: u16) -> Result<(Ins, String), Stop> {
        Ok(match file.get(i)? {
            Const::Int(v) => (Const(*v as i64), "I".into()),
            Const::Float(v) => (Const(*v as i32 as i64), "F".into()),
            Const::Long(v) => (ConstWide(*v), "J".into()),
            Const::Double(v) => (ConstWide(*v as i64), "D".into()),
            Const::Text(8, _) => (self.refer(Ref::Text(file.text(i)?.into())), OBJECT.into()),
            Const::Text(7, _) => (self.refer(Ref::Mirror(self.seen(class, file.text(i)?))), OBJECT.into()),
            Const::Text(16, _) | Const::Pair(15, ..) => (self.refer(Ref::Constant { class, index: i }), OBJECT.into()),
            Const::Pair(17, _, name) => {
                let of = file.text(file.pair(*name)?.1)?.into();
                (self.refer(Ref::Constant { class, index: i }), of)
            }
            k => return stop(format!("loading the constant {k:?}")),
        })
    }

    /// The method that makes a constant that the JDK's code is needed for, when it is first used.
    pub(crate) fn link_constant(&mut self, class: u32, index: u16) -> Result<u32, Stop> {
        let file = self.classes[class as usize].file.clone().expect("it has a constant");
        let mut code = Vec::new();
        match file.get(index)? {
            Const::Text(16, _) => code.extend(self.method_type(class, file.text(index)?)),
            Const::Pair(15, kind, member) => {
                let (of, name, descriptor) = file.member(*member)?;
                let of = self.seen(class, of);
                // HotSpot looks for it itself before it asks the JDK, so what is thrown is an Error without a cause.
                let c = self.known(&of).map_err(|n| Stop(format!("a handle's class {n}, which was there")))?;
                let its_own = &*self.classes[c as usize].name;
                if !(matches!(its_own, HANDLE | VAR_HANDLE) && self.takes_any(c, &format!("{name}{descriptor}"))) {
                    let sort = if *kind as i64 <= PUT_STATIC { IS_FIELD } else { IS_METHOD };
                    code.extend([Const(self.mirror(c)), self.refer(Ref::Text(name.into()))]);
                    code.extend([self.refer(Ref::Text(descriptor.into())), Const(sort | (*kind as i64) << KIND)]);
                    code.extend([Const(self.mirror(class)), Const(0), FindMember, Pop(4)]);
                }
                code.extend([
                    Const(self.mirror(class)),
                    Const(*kind as i64),
                    self.refer(Ref::Mirror(of)),
                    Sees(class, false),
                ]);
                code.push(self.refer(Ref::Text(name.into())));
                match *kind as i64 {
                    ..=PUT_STATIC => code.push(self.mirror_of(&self.types_seen(class, descriptor))),
                    _ => code.extend(self.method_type(class, descriptor)),
                }
                let link = format!("linkMethodHandleConstant({MIRROR}I{MIRROR}{TEXT}{OBJECT})L{HANDLE};");
                code.push(self.refer(call(STATICALLY, NATIVES, &link)));
            }
            _ => {
                let (ask, name, descriptor) = self.bootstrap(class, &file, index)?;
                code.extend(ask);
                code.extend([self.refer(Ref::Text(name)), self.mirror_of(&self.types_seen(class, &descriptor))]);
                code.extend(self.static_arguments(class, &file, index)?);
                let number = if self.version.numbers_what_it_links { "I" } else { "" };
                let link = format!("linkDynamicConstant({OBJECT}{number}{OBJECT}{OBJECT}{OBJECT}{OBJECT}){OBJECT}");
                code.push(self.refer(call(STATICALLY, NATIVES, &link)));
                code.extend(self.unboxed(&descriptor));
                if matches!(&*descriptor, "J" | "D") {
                    code.push(Pop(1));
                }
            }
        }
        code.extend([Keeps(class, index), Return]);
        let name = format!("the constant {index} of {}", self.classes[class as usize].name);
        Ok(self.made_linking(&name, Some(Asked::Constant(class, index)), 0, code))
    }

    /// Looks up what a MemberName names, as HotSpot does before the JDK's own checks: whether it is there, and whether
    /// it is static, and whether the caller (if one is given) may.
    pub(crate) fn member(
        &mut self,
        c: u32,
        name: &str,
        of: &str,
        flags: i64,
        caller: Option<u32>,
    ) -> Result<Member, Trouble> {
        let kind = flags >> KIND & 0xf;
        if flags & IS_FIELD != 0 {
            // HotSpot takes the one that there is, whichever was asked for.
            let asked = matches!(kind, GET_STATIC | PUT_STATIC);
            let is_static = self.resolve_field(c, name, of).map_or(asked, |f| f.2);
            let puts = matches!(kind, PUT_FIELD | PUT_STATIC);
            // Whether a final field may be put is for the JDK's code to say, so it is looked for as if to get it.
            let op = if is_static { 0xb2 } else { 0xb4 };
            let (k, i) = self.field_for(c, op, name, of, caller.map(|c| (c, "")))?;
            let mut m = self.member_of_field(k, i, is_static);
            if puts {
                m[1] += (PUT_FIELD - GET_FIELD) << KIND;
            }
            return Ok(m);
        }
        let full = format!("{name}{of}");
        if &*self.classes[c as usize].name == HANDLE {
            if let Some(m) = self.jump(&full) {
                let kind = if name == "invokeBasic" { CALL_SPECIAL } else { CALL_STATIC };
                let of = 0x110 | if kind == CALL_STATIC { 8 } else { 0 };
                return Ok([self.mirror(c), of | IS_METHOD | kind << KIND, m as i64, -2]);
            }
        }
        let op = match kind {
            CALL_STATIC => STATICALLY,
            CALL_INTERFACE => INTERFACE,
            CALL_VIRTUAL => VIRTUAL,
            _ => SPECIAL,
        };
        let m = self.method_for(c, op, None, &full, caller)?;
        // HotSpot also looks for what the call would come to. For Semeru's class library, that is found when it is called.
        let is_hotspot = match self.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        if op == SPECIAL && kind != NEW && is_hotspot && self.methods[m as usize].flags & ABSTRACT != 0 {
            let what = format!("'{}'", self.external(c, &full));
            return Err(Trouble::Throw("java/lang/AbstractMethodError", Some(what)));
        }
        Ok(self.member_of_method(c, m, kind))
    }

    /// A field of a class above is that one's: the last above that hasn't got it.
    pub(crate) fn owner_of(&self, c: u32, i: usize, is_static: bool) -> u32 {
        if is_static {
            return c;
        }
        let mut owner = c;
        while let Some(a) = self.classes[owner as usize].above.filter(|a| self.classes[*a as usize].fields.len() > i) {
            owner = a;
        }
        owner
    }

    pub(crate) fn member_of_field(&mut self, c: u32, i: usize, is_static: bool) -> Member {
        let k = &self.classes[c as usize];
        let f = if is_static { &k.statics[i] } else { &k.fields[i] };
        // Of these the JDK takes it that they never change once they are set.
        let file = k.file.as_ref();
        let trusted = f.flags & 0x10 != 0 && (is_static || file.is_some_and(|f| f.record || f.hidden));
        let kind = if is_static { GET_STATIC } else { GET_FIELD };
        let never_null = if f.never_null { NEVER_NULL } else { 0 };
        let flags = f.flags as i64 | IS_FIELD | kind << KIND | if trusted { TRUSTED } else { 0 } | never_null;
        let at = f.at as i64;
        let owner = self.owner_of(c, i, is_static);
        [self.mirror(owner), flags, -1, at]
    }

    /// `c` is the class it was looked for in.
    pub(crate) fn member_of_method(&mut self, c: u32, method: u32, asked: i64) -> Member {
        let m = &self.methods[method as usize];
        let holder = m.class;
        let file = self.classes[holder as usize].file.as_ref();
        let member = m.member.and_then(|i| file?.methods.get(i as usize));
        let mut flags = (m.flags & 0x1fff) as i64;
        if member.is_some_and(|m| m.sensitive) {
            flags |= SENSITIVE;
        }
        if member.is_some_and(|m| m.name == "<init>") {
            return [self.mirror(holder), flags | IS_CONSTRUCTOR | NEW << KIND, method as i64, -2];
        }
        let of_interface = |c: u32| self.classes[c as usize].flags & 0x200 != 0;
        // Static, private or final, or a method of a final class: the object doesn't decide.
        let fixed = m.flags & 0x12 != 0 || self.classes[holder as usize].flags & 0x10 != 0;
        let (kind, owner) = match () {
            _ if m.flags & 8 != 0 => (CALL_STATIC, holder),
            _ if fixed || asked == CALL_SPECIAL => (CALL_SPECIAL, holder),
            _ if of_interface(holder) && of_interface(c) => (CALL_INTERFACE, holder),
            _ if of_interface(holder) => (CALL_VIRTUAL, c),
            _ => (CALL_VIRTUAL, holder),
        };
        let at = match kind {
            CALL_VIRTUAL | CALL_INTERFACE => self.selector_of(method) as i64,
            _ => -2,
        };
        [self.mirror(owner), flags | IS_METHOD | kind << KIND, method as i64, at]
    }

    /// Of a Field, Method or Constructor object: its class, slot and modifiers.
    pub(crate) fn member_of_slot(&mut self, c: u32, slot: i64, modifiers: i64, field: bool) -> Result<Member, Stop> {
        if field {
            let k = &self.classes[c as usize];
            let is_static = modifiers & 8 != 0;
            let all = if is_static { &k.statics } else { &k.fields };
            let Some(i) = all.iter().position(|f| f.at as i64 == slot) else { return stop("a Field of no field") };
            return Ok(self.member_of_field(c, i, is_static));
        }
        let k = &self.classes[c as usize];
        let m = k.file.as_ref().and_then(|f| f.methods.get(slot as usize));
        let Some(m) = m else { return stop("a Method of no method") };
        let m = self.method_names[format!("{}.{}{}", k.name, m.name, m.descriptor).as_str()];
        Ok(self.member_of_method(c, m, CALL_VIRTUAL))
    }

    /// What the JVM keeps in this field for itself: as long as an address, and only its first slot matters.
    pub(crate) fn word(&mut self, class: &str, name: &str) -> [Ins; 2] {
        match self.width {
            Width::Bits64 => [self.get(class, name, "J"), Pop(1)],
            Width::Bits32 => [self.get(class, name, "I"), Pop(0)],
        }
    }

    /// The same is stored, from two locals.
    pub(crate) fn put_word(&mut self, class: &str, name: &str, from: u16) -> [Ins; 2] {
        match self.width {
            Width::Bits64 => [LocalWide(from), self.put(class, name, "J")],
            Width::Bits32 => [Local(from), self.put(class, name, "I")],
        }
    }

    /// Ends a method that has a [`Member`] on top: tells the MemberName in local 0. Uses the locals from 4 on.
    pub(crate) fn tell(&mut self, code: &mut Code) {
        code.add(&[SetLocal(7), SetLocal(6), SetLocal(5), SetLocal(4)]);
        code.add(&[Local(0), Local(4), self.put(MEMBER, "clazz", MIRROR)]);
        code.add(&[Local(0), Local(5), self.put(MEMBER, "flags", "I")]);
        code.add(&[Local(0)]).add(&self.put_word(MEMBER, "vmindex", 7));
        code.add(&[Local(6), If(self::If::Lt, label(9))]);
        code.add(&[self.refer(Ref::New(RESOLVED.into())), SetLocal(8)]);
        code.add(&[Local(8)]).add(&self.put_word(RESOLVED, "vmtarget", 6));
        if self.version.frames_are_objects {
            code.add(&[Local(8), Local(4), self.put(RESOLVED, "vmholder", MIRROR)]);
        }
        code.add(&[Local(0), Local(8), self.put(MEMBER, "method", HELD)]).mark(9);
    }

    fn boxed(&mut self, d: &str) -> Vec<Ins> {
        match box_of(d) {
            Some((holder, _)) => vec![self.refer(call(STATICALLY, holder, &format!("valueOf({d})L{holder};")))],
            None => vec![],
        }
    }

    fn unboxed(&mut self, d: &str) -> Vec<Ins> {
        match box_of(d) {
            Some((holder, out)) => vec![self.refer(Ref::Cast(holder.into())), self.refer(call(VIRTUAL, holder, out))],
            None => vec![],
        }
    }

    pub(crate) fn invoke_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        const LOADER: &str = "java/lang/ClassLoader";
        const SITE: &str = "java/lang/invoke/CallSite";
        const FIELD: &str = "java/lang/reflect/Field";
        Some(match (class, method.split('(').next()?) {
            (NATIVES, "expand") => {
                // Of a frame's method: it holds that and the class, and nobody has asked for more yet.
                let [target, cut] = self.word(RESOLVED, "vmtarget");
                let target = [self.get(MEMBER, "method", HELD), target, cut];
                let mut code = vec![Local(0), Local(0)];
                code.extend(target);
                code.extend([MethodText(false), self.put(MEMBER, "name", "Ljava/lang/String;"), Local(0), Local(0)]);
                code.extend(target);
                code.extend([MethodText(true), self.put(MEMBER, "type", "Ljava/lang/Object;"), Return]);
                code
            }
            (NATIVES, "resolve") => {
                let hears = self.hearing();
                let mut code = Code::new(&[Local(0), self.get(MEMBER, "clazz", MIRROR)]);
                code.add(&[Local(0), self.get(MEMBER, "name", TEXT), hears]);
                code.add(&[Local(0), self.get(MEMBER, "flags", "I"), Const(IS_FIELD)]);
                code.add(&[Do(Ty::Int, self::Do::And), If(self::If::Eq, label(0))]);
                code.add(&[
                    Local(0),
                    self.get(MEMBER, "type", OBJECT),
                    self.refer(Ref::Cast("java/lang/Class".into())),
                ]);
                code.add(&[self.refer(call(VIRTUAL, "java/lang/Class", &format!("descriptorString(){TEXT}")))]);
                code.add(&[Goto(label(1))]).mark(0).add(&[Local(0)]);
                code.add(&[self.refer(call(VIRTUAL, MEMBER, &format!("getMethodDescriptor(){TEXT}")))]).mark(1);
                code.add(&[hears, Local(0), self.get(MEMBER, "flags", "I"), Local(1), Local(3), FindMember]);
                self.tell(&mut code);
                // It has no class if it isn't there and that was only a question.
                code.add(&[Local(4), If(self::If::Eq, label(2)), Local(0), ReturnValue]);
                code.mark(2).add(&[Const(0), ReturnValue]).end()
            }
            (NATIVES, "init") => {
                let mut code = Code::new(&[Local(1), self.refer(Ref::InstanceOf(FIELD.into()))]);
                code.add(&[If(self::If::Eq, label(0))]);
                for (i, of) in [(0, FIELD), (1, "java/lang/reflect/Method"), (2, "java/lang/reflect/Constructor")] {
                    if i == 1 {
                        code.mark(0).add(&[Local(1), self.refer(Ref::InstanceOf(of.into()))]);
                        code.add(&[If(self::If::Eq, label(1))]);
                    } else if i == 2 {
                        code.mark(1);
                    }
                    code.add(&[Local(1), self.get(of, "clazz", MIRROR), Local(1), self.get(of, "slot", "I")]);
                    code.add(&[Local(1), self.get(of, "modifiers", "I"), MemberOfSlot(i == 0), Goto(label(2))]);
                }
                code.mark(2);
                self.tell(&mut code);
                code.add(&[Return]).end()
            }
            // Asked for only by the JDK's own assertions: where it is, and its class if it is a field, or else the name itself.
            (NATIVES, "getMemberVMInfo") => {
                let long = "java/lang/Long";
                let boxed = self.refer(call(STATICALLY, long, &format!("valueOf(J)L{long};")));
                let mut code =
                    Code::new(&[Const(2), self.refer(Ref::NewArray("[Ljava/lang/Object;".into())), SetLocal(1)]);
                code.add(&[Local(1), Const(0), Local(0)]).add(&self.word(MEMBER, "vmindex")).add(&[Const(0), boxed]);
                code.add(&[
                    PutElement(Element::Reference),
                    Local(1),
                    Const(1),
                    Local(0),
                    self.get(MEMBER, "flags", "I"),
                ]);
                code.add(&[Const(IS_FIELD), Do(Ty::Int, self::Do::And), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), self.get(MEMBER, "clazz", MIRROR), Goto(label(1))]).mark(0).add(&[Local(0)]);
                code.mark(1).add(&[PutElement(Element::Reference), Local(1), ReturnValue]).end()
            }
            (NATIVES, "objectFieldOffset" | "staticFieldOffset") => {
                let [index, cut] = self.word(MEMBER, "vmindex");
                vec![Local(0), index, cut, Const(0), ReturnWide]
            }
            (NATIVES, "staticFieldBase") => {
                vec![Local(0), self.get(MEMBER, "clazz", MIRROR), StaticBase, ReturnValue]
            }
            (NATIVES, "setCallSiteTargetNormal") => {
                let put = self.put(SITE, "target", &format!("L{HANDLE};"));
                self.sets_target(&[Local(0), Local(1), put])
            }
            (NATIVES, "setCallSiteTargetVolatile") => {
                let put = self.put(SITE, "target", &format!("L{HANDLE};"));
                self.sets_target(&[Local(0), Local(1), put, Fence])
            }
            (LOADER, method) => return self.loader_native(method),
            _ => return None,
        })
    }

    /// Compiled code that took the old target for a constant is thrown away, and it is waited for each thread that is in it.
    fn sets_target(&mut self, stores: &[Ins]) -> Vec<Ins> {
        let mut code = Code::new(stores);
        code.add(&[Local(0), Outdates, If(self::If::Eq, label(1)), Fence, Const(0), SetLocal(2)]).mark(0);
        code.add(&[Local(2), ThreadAfter, SetLocal(2), Local(2), If(self::If::Eq, label(1))]);
        code.add(&[CurrentCarrier, Local(2), IfTwo(self::If::Eq, label(0))]);
        code.add(&[Local(2), Local(0), Const(0), LookInside, Pop(1), Goto(label(0))]).mark(1).add(&[Return]).end()
    }

    /// Its bytes read, or the error of this JVM if they are no class file, or none that it takes. If it isn't a program's, all is
    /// taken to be right but the version.
    pub(crate) fn parsed(&self, bytes: &[u8], name: Option<&str>, is_programs: bool) -> Result<ClassFile, Trouble> {
        if let Some((dex, class)) = self.library.as_ref().and_then(|l| l.in_dex(bytes)) {
            return Ok(ClassFile::of_dex(dex, class)?);
        }
        if let Some(file) = self.at_place_in_dex(bytes).or_else(|| self.proxy_at(bytes)) {
            return Ok(file?);
        }
        if self.choices.reads_dex && bytes.starts_with(b"dex\n") {
            return Ok(ClassFile::in_dex(bytes)?);
        }
        self.has_form(bytes, name, is_programs)?;
        let file = ClassFile::read(bytes)?;
        let is_looked_at = is_programs && self.choices.verifies;
        if is_looked_at {
            self.has_legal_constants(&file)?;
        }
        self.has_legal_flags(&file, bytes)?;
        if is_looked_at {
            self.has_legal_members(&file)?;
        }
        Ok(file)
    }

    /// That it is the class of this name.
    pub(crate) fn is_as_asked_for(&self, file: &ClassFile, name: Option<&str>) -> Result<(), Trouble> {
        self.has_all_that_is_used(file, name.unwrap_or(&file.name))?;
        if let Some(name) = name.filter(|n| *n != file.name) {
            let (first, second) = match self.flavour {
                Flavour::HotSpot | Flavour::Art => (name, &*file.name),
                Flavour::OpenJ9 => (&*file.name, name),
            };
            let what = format!("{first} (wrong name: {second})");
            return Err(Trouble::Throw("java/lang/NoClassDefFoundError", Some(what)));
        }
        Ok(())
    }

    /// Reads a class from the bytes it is to be made of. `nest` is the class whose private members it may see.
    pub(crate) fn read_class(
        &mut self,
        bytes: &[u8],
        name: Option<&str>,
        loader: i64,
        nest: u32,
        flags: i64,
    ) -> Result<ClassFile, Trouble> {
        let mut file = self.parsed(bytes, name, loader != 0)?;
        self.is_as_asked_for(&file, name)?;
        let number = self.number_of_loader(loader)?;
        if loader != 0 && flags & HEEDED == 0 {
            file.not_the_jdks(self.choices.contended_in_programs);
        }
        // What the platform loader defines is of the JDK, as all in its modules: that gives it its loader.
        file.program = loader != 0 && !self.is_platforms(loader);
        if flags & NEST_MATE != 0 {
            if let Some(m) = self.host_first(nest) {
                return Err(Trouble::First(m));
            }
            file.nest_host = Some(self.classes[self.host(nest) as usize].name.to_string());
        }
        if flags & HIDDEN != 0 {
            let is_enum = file.flags & crate::jvm::flags::ENUM != 0
                && file.super_name == "java/lang/Enum"
                && !file.fields.is_empty();
            let is_openj9 = match self.flavour {
                Flavour::OpenJ9 => true,
                Flavour::HotSpot | Flavour::Art => false,
            };
            if is_openj9 && (file.record || is_enum) {
                let what = "Hidden Class cannot be a record or enum".into();
                return Err(Trouble::Throw("java/lang/NoClassDefFoundError", Some(what)));
            }
            let n = self.unused(|n| seen_by(number, &hidden_name(&file.name, n)));
            file.hide(hidden_name(&file.name, n));
            file.strong = flags & STRONG != 0;
        }
        if number > 0 {
            file.defined_by(number);
            // Whether there is one of that name already is asked when it is defined.
            return Ok(file);
        }
        if self.class_names.contains_key(file.name.as_str()) {
            let name = shown(&file.name);
            let what = match self.flavour {
                Flavour::OpenJ9 => format!("A duplicate class definition for {} is found", plain(&file.name)),
                Flavour::HotSpot | Flavour::Art => {
                    let loader = if file.program { "'app'" } else { "'bootstrap'" };
                    let module = if file.program {
                        format!(" ({name} is in unnamed module of loader 'app')")
                    } else {
                        String::new()
                    };
                    format!("loader {loader} attempted duplicate class definition for {name}.{module}")
                }
            };
            return Err(Trouble::Throw("java/lang/LinkageError", Some(what)));
        }
        Ok(file)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::jvm::image::Image;
    use crate::jvm::verify::is_followed;
    use crate::jvm::version::Version;
    use std::sync::Arc;

    /// Whatever a program hands over as a class file gives a class or an error, here and in the code of its methods.
    #[test]
    fn no_bytes_of_a_class_file_end_the_run() {
        let image = Image::of_this_computer().unwrap();
        let object = Arc::new(ClassFile::read(image.file("java/lang/Object.class").unwrap()).unwrap());
        let classes = ["Told", "Shapes", "ClassFlags", "MadeFiles", "Cut", "Verifies"];
        let rounds: u32 = std::env::var("ROUNDS").map_or(300, |r| r.parse().unwrap());
        // Any numbers will do, as long as they are the same each time.
        let mut number = 0x2545_f491_4f6c_dd1du64;
        let mut next = |below: usize| {
            number ^= number << 13;
            number ^= number >> 7;
            number ^= number << 17;
            (number >> 20) as usize % below
        };
        let mut defined = 0;
        for class in classes {
            let path = format!("{}/../../tests/guests/classes/{class}.class", env!("CARGO_MANIFEST_DIR"));
            let whole = std::fs::read(&path).unwrap_or_else(|e| panic!("{path}: {e}"));
            for round in 0..rounds {
                let mut bytes = whole.clone();
                for _ in 0..1 + next(3) {
                    let at = next(bytes.len());
                    bytes[at] = [0, 1, 0x7f, 0x80, 0xff, next(256) as u8, next(256) as u8, bytes[at] ^ 1][next(8)];
                }
                // An old file says nothing of types.
                if next(3) == 0 {
                    bytes[7] = 49;
                }
                if next(20) == 0 {
                    bytes.truncate(next(whole.len()));
                }
                let flavour = [Flavour::HotSpot, Flavour::OpenJ9][round as usize % 2];
                let mut jvm = Jvm::with_path("Main", "/app", Version(21));
                jvm.flavour = flavour;
                jvm.choices.verifies = next(4) != 0;
                let Ok(mut file) = jvm.parsed(&bytes, None, true) else { continue };
                if jvm.is_as_asked_for(&file, None).is_err() {
                    continue;
                }
                if jvm.choices.verifies {
                    is_followed(&file, flavour);
                }
                // Only the code is looked at, which needs no others.
                (file.super_name, file.interfaces) = ("java/lang/Object".into(), vec![]);
                jvm.define(object.clone()).unwrap();
                let from = jvm.methods.len() as u32;
                if jvm.define(Arc::new(file)).is_err() {
                    continue;
                }
                defined += 1;
                for m in from..jvm.methods.len() as u32 {
                    let _ = jvm.translate(m);
                }
            }
        }
        assert!(defined > 300, "{defined}");
    }
}
