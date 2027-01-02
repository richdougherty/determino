//! What the JVM does with class files: makes classes of them, turns a method's bytecode into the interpreter's
//! instructions when it is first called, and finds what an instruction names when a thread first comes to it. What
//! isn't modelled becomes an instruction that stops by name, if a run comes to it.

use crate::guest::{stop, Stop};
use crate::jvm::android;
use crate::jvm::classfile::{units_of, ClassFile, Const, Member};
use crate::jvm::flags::STRICT;
use crate::jvm::layout::{self, Wanted, Width, OUTSIDE};
use crate::jvm::layout_openj9::{self, Fits};
use crate::jvm::loaders::{hidden_told, lambda_in, package, seen_by, shown};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::invoke::{HANDLE, VAR_HANDLE};
use crate::jvm::verify::length;
use crate::jvm::{
    Asked, Class, ClassLibrary, Collects, Do, Element, Field, Flavour, Handler, If, Init, Ins, Jvm, Kind, Method, Must,
    Narrow, Ref, Switch, Trouble, Ty,
};
use crate::memory::Order;
use determino_base::locales::misread;
use std::collections::BTreeSet;
use std::sync::Arc;

const PRIVATE: u16 = 0x2;
pub(crate) const STATIC: u16 = 0x8;
pub(crate) const FINAL: u16 = 0x10;
pub(crate) const SYNCHRONIZED: u16 = 0x20;
pub(crate) const VOLATILE: u16 = 0x40;
pub(crate) const NATIVE: u16 = 0x100;
pub(crate) const IS_INTERFACE: u16 = 0x200;
pub const ABSTRACT: u16 = 0x400;

/// How the names of the methods begin that initialize classes; the class's name comes after it.
pub(crate) const INITIALIZATION: &str = "initialization of ";

/// What an instruction's name turned out to be.
pub(crate) enum Found {
    /// The instruction from now on, for everybody.
    Keep(Ins),
    /// For this thread, this time: it is initializing the class, and others must not go on yet.
    Once(Ins),
    /// First this class has to be loaded.
    Load(String),
    /// First this class has to be initialized.
    Init(u32),
    /// First there has to be a String of this text.
    Text(String),
    /// First this method has to find out what it stands for.
    Ask(u32),
}

/// The field that a bytecode names. HotSpot fills two of `Class`'s. Here they stay empty, and the JVM is asked.
pub(crate) fn asked_field(op: u8, class: &str, name: &str, descriptor: &str) -> Ref {
    let asks = match (op, class, name) {
        (0xb4, "java/lang/Class", "classLoader") => "getClassLoader0()Ljava/lang/ClassLoader;",
        (0xb4, "java/lang/Class", "module") => "getModule()Ljava/lang/Module;",
        _ => return Ref::Field { op, class: class.into(), name: name.into(), descriptor: descriptor.into() },
    };
    call(VIRTUAL, class, asks)
}

/// The types of the arguments, and what is given back.
pub fn types(descriptor: &str) -> (Vec<&str>, &str) {
    let mut out = Vec::new();
    let mut rest = descriptor.strip_prefix('(').unwrap_or(descriptor);
    while !rest.is_empty() && !rest.starts_with(')') {
        let dims = rest.bytes().take_while(|b| *b == b'[').count();
        let n = match rest.as_bytes().get(dims) {
            Some(b'L') => rest.find(';').map_or(rest.len(), |at| at + 1),
            // None has a letter of two bytes: that is only so that nothing is cut in the middle of one.
            _ => dims + rest[dims..].chars().next().map_or(0, char::len_utf8),
        };
        let (one, more) = rest.split_at(n.min(rest.len()));
        out.push(one);
        rest = more;
    }
    (out, rest.strip_prefix(')').unwrap_or(""))
}

/// Whether it is a class's or an array's.
fn descends(descriptor: &str) -> bool {
    descriptor.starts_with(['L', '['])
}

fn wide(descriptor: &str) -> bool {
    matches!(descriptor, "J" | "D")
}

pub(crate) fn slots(types: &[&str]) -> u32 {
    types.iter().map(|t| 1 + wide(t) as u32).sum()
}

/// The class that a descriptor of a class or an array names.
pub(crate) fn class_in(descriptor: &str) -> &str {
    descriptor.strip_prefix('L').map_or(descriptor, |d| d.strip_suffix(';').unwrap_or(d))
}

pub fn descriptor_of(class: &str) -> String {
    if class.starts_with('[') {
        class.into()
    } else {
        format!("L{class};")
    }
}

pub(crate) fn call(op: u8, class: &str, name: &str) -> Ref {
    Ref::Method { op, class: class.into(), name: name.into(), as_interfaces: None }
}

pub(crate) const VIRTUAL: u8 = 0xb6;
pub(crate) const SPECIAL: u8 = 0xb7;
pub(crate) const STATICALLY: u8 = 0xb8;
pub(crate) const INTERFACE: u8 = 0xb9;

/// Public or protected.
const OPEN: u16 = 0x5;

impl Method {
    /// One of the JVM's own.
    fn own(name: &str, arguments: u32, locals: u32, code: Vec<Ins>) -> Method {
        let (bytecode, handlers) = (vec![], vec![]);
        let name = name.into();
        let fences = false;
        Method {
            name,
            class: 0,
            flags: 0,
            member: None,
            arguments,
            locals,
            fences,
            code,
            bytecode,
            handlers,
            instead: None,
            own: None,
        }
    }
}

impl Jvm {
    pub(crate) fn refer(&mut self, r: Ref) -> Ins {
        self.refs.push(r);
        Ins::Find(self.refs.len() as u32 - 1)
    }

    pub(crate) fn refuse(&mut self, what: String) -> Ins {
        self.texts.push(what);
        Ins::Stop(self.texts.len() as u32 - 1)
    }

    pub(crate) fn selector(&mut self, name: &str) -> u32 {
        let next = self.selectors.len() as u32;
        match self.selectors.get(name) {
            Some(s) => *s,
            None => *self.selectors.entry(name.into()).or_insert(next),
        }
    }

    fn method(&mut self, m: Method) -> u32 {
        self.method_names.insert(m.name.clone(), self.methods.len() as u32);
        self.methods.push(m);
        self.methods.len() as u32 - 1
    }

    /// A method that no class file has.
    pub fn made(&mut self, name: &str, arguments: u32, locals: u32, code: Vec<Ins>) -> u32 {
        self.method(Method::own(name, arguments, locals, code))
    }

    /// The same for what is looked up by more than its name says, which would be long to read.
    pub(crate) fn made_for(&mut self, key: String, name: &str, arguments: u32, locals: u32, code: Vec<Ins>) -> u32 {
        let m = self.made_unnamed(name, arguments, locals, code);
        self.method_names.insert(key.into(), m);
        m
    }

    /// One that nobody will look for by its name, such as a debugger's call: so many are made in short-lived copies of a world that
    /// none of what they share may be made anew for it.
    pub fn made_unnamed(&mut self, name: &str, arguments: u32, locals: u32, code: Vec<Ins>) -> u32 {
        self.methods.push(Method::own(name, arguments, locals, code));
        self.methods.len() as u32 - 1
    }

    /// Is it one of VarHandle's that take whatever they are given (JVMS 2.9.3)?
    pub(crate) fn takes_any(&self, c: u32, method: &str) -> bool {
        let named = |m: &&Member| method.split('(').next() == Some(&m.name);
        let found = self.classes[c as usize].file.as_ref().and_then(|f| f.methods.iter().find(named));
        found.is_some_and(|m| m.flags & NATIVE != 0 && m.descriptor.starts_with("([Ljava/lang/Object;)"))
    }

    /// The method that makes and throws an exception of a class that the class of this method knows by that name.
    pub(crate) fn thrower_for(&mut self, method: u32, class: &str, message: Option<String>) -> u32 {
        let by = self.methods[method as usize].class;
        let own = self.thrower(class, message.clone());
        let name = format!("throw {class} {message:?} for {by}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        // What it refers to is found once for each place in the code.
        let code = self.methods[own as usize].code.clone();
        let code = code.into_iter().map(|i| match i {
            Ins::Find(r) => self.refer(self.refs[r as usize].clone()),
            i => i,
        });
        let code = code.collect();
        let made = self.made(&name, 0, 0, code);
        self.methods[made as usize].class = by;
        made
    }

    /// The method that makes and throws one of the JVM's own exceptions.
    pub(crate) fn thrower(&mut self, class: &str, message: Option<String>) -> u32 {
        let name = format!("throw {class} {message:?}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let mut code = vec![self.refer(Ref::New(class.into())), Ins::Dup(1, 0)];
        let with = message.is_some();
        if let Some(m) = message {
            code.push(self.refer(Ref::Text(m)));
        }
        code.push(self.refer(call(SPECIAL, class, if with { "<init>(Ljava/lang/String;)V" } else { "<init>()V" })));
        code.push(Ins::Throw);
        self.made(&name, 0, 0, code)
    }

    /// It leaves the monitor that it is given, and throws an exception for that in the method that calls it.
    pub(crate) fn leaves_and_throws(&mut self) -> u32 {
        const NAME: &str = "throw after leaving a monitor";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let class = "java/lang/IllegalMonitorStateException";
        let new = self.refer(Ref::New(class.into()));
        let init = self.refer(call(SPECIAL, class, "<init>()V"));
        let code = vec![Ins::Local(0), Ins::Leave, new, Ins::Dup(1, 0), init, Ins::Throw];
        self.made(NAME, 1, 1, code)
    }

    pub(crate) fn needs_init(&self, c: u32, thread: u32) -> bool {
        !matches!(self.classes[c as usize].init, Init::Done) && self.classes[c as usize].init != Init::By(thread)
    }

    /// Sets the constants that the class file gives. Simple: a JVM does it when it makes the class. Here it is done when the
    /// class is initialized, and before that for whoever asks where its static fields are.
    fn constants(&mut self, c: u32) -> Vec<Ins> {
        let of = &self.classes[c as usize];
        let Some(file) = of.file.clone() else { return vec![] };
        let at: Vec<u64> = of.statics.iter().map(|f| of.statics_at + f.at as u64).collect();
        let mut code = vec![];
        for (i, f) in file.fields.iter().filter(|f| f.flags & STATIC != 0).enumerate() {
            let Some(k) = f.constant else { continue };
            let v = match file.get(k) {
                Ok(Const::Int(v)) => Ins::Const(*v as i64),
                Ok(Const::Float(v)) => Ins::Const(*v as i32 as i64),
                Ok(Const::Long(v)) => Ins::ConstWide(*v),
                Ok(Const::Double(v)) => Ins::ConstWide(*v as i64),
                _ => self.refer(Ref::Text(file.text(k).unwrap_or("").into())),
            };
            code.extend([v, Ins::PutStatic(at[i], Order::Plain, Element::of(&f.descriptor))]);
        }
        code
    }

    /// The method that does so for a class that isn't initialized yet, if it has any.
    pub(crate) fn sets_constants(&mut self, c: u32) -> Option<u32> {
        if self.classes[c as usize].init != Init::No {
            return None;
        }
        let name = format!("the JVM's constants of {}", self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Some(*m);
        }
        let mut code = self.constants(c);
        if code.is_empty() {
            return None;
        }
        code.push(Ins::Return);
        Some(self.made(&name, 0, 0, code))
    }

    /// The method that initializes a class (JVMS 5.5), as HotSpot 21 does it: the class's lock is held only to look at
    /// how far the class is and to say so. Whoever finds another thread at it waits, and no interrupt ends that.
    pub(crate) fn initializer(&mut self, c: u32) -> u32 {
        let of = &self.classes[c as usize];
        let class = of.name.clone();
        let name = format!("{INITIALIZATION}{class}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let (at, file) = (of.statics_at, of.file.clone());
        let of_file: Vec<u32> = of.statics.iter().map(|f| f.at).collect();
        let [again, waits, ours, failed] = [0, 1, 2, 3].map(label);
        let first = self.needs_check(c).then_some(Ins::CheckThat(c));
        let mut code = Code::new(&first.into_iter().chain([Ins::InitEnter(c)]).collect::<Vec<_>>());
        code.mark(0).add(&[Ins::InitBegins(c), Ins::SetLocal(1)]);
        for (state, to) in [(Must::Initialize, ours), (Must::Wait, waits), (Must::Fail, failed)] {
            code.add(&[Ins::Local(1), Ins::Const(state as i64), Ins::IfTwo(If::Eq, to)]);
        }
        code.add(&[Ins::InitLeave(c), Ins::Return]);
        let wait = [
            Ins::Wait(false),
            Ins::Const(at as i64),
            Ins::Const(0),
            Ins::Const(0),
            Ins::Woken(false),
            Ins::SetLocal(1),
        ];
        code.mark(1).add(&[Ins::Const(at as i64)]).add(&wait).add(&[Ins::Const(at as i64), Ins::Again]);
        code.add(&self.says_runnable()).add(&[Ins::Goto(again)]);
        let throw = Ins::Call(self.not_initialized(c, &class));
        code.mark(3).add(&[Ins::InitLeave(c), throw]).mark(2).add(&[Ins::InitLeave(c)]);
        let from = code.len();
        // First the constants that the class file gives, then the classes above.
        code.add(&self.constants(c));
        if self.classes[c as usize].flags & IS_INTERFACE == 0 {
            let mut above: Vec<u32> = self.classes[c as usize].above.into_iter().collect();
            self.with_bodies(c, &mut above);
            code.add(&above.into_iter().map(Ins::InitThat).collect::<Vec<_>>());
        }
        if let Some(m) = self.method_names.get(format!("{class}.<clinit>()V").as_str()) {
            code.add(&[Ins::Call(*m)]);
        }
        if *class == *"java/lang/SecurityManager" && self.collects == Collects::Asked {
            code.add(&[self.collectors_threads()]);
        }
        if *class == *"java/lang/String" && !self.strings_are_compact() {
            let of = file.iter().flat_map(|f| f.fields.iter().filter(|f| f.flags & STATIC != 0));
            let i = of.into_iter().position(|f| f.name == "COMPACT_STRINGS").expect("a String has it");
            code.add(&[Ins::Const(0), Ins::PutStatic(at + of_file[i] as u64, Order::Plain, Element::Truth)]);
        }
        let to = code.len();
        let tells = Ins::Call(self.tells_the_initialized());
        code.add(&[Ins::InitEnter(c), Ins::InitEnds(c), Ins::Const(at as i64), tells, Ins::InitLeave(c), Ins::Return]);
        // An Error goes on as it is, and what isn't one within one.
        const WITHIN: &str = "java/lang/ExceptionInInitializerError";
        let handler = code.len();
        code.add(&[Ins::SetLocal(0)]);
        match self.class_library {
            ClassLibrary::OpenJdk | ClassLibrary::Android => {
                code.add(&[Ins::Local(0), Ins::Call(self.kept_failure())]);
            }
            ClassLibrary::Semeru => {}
        }
        if self.flavour.keeps_what_an_initializer_threw && !self.has_semerus_library() {
            code.add(&[Ins::SetLocal(0), Ins::Local(0)]);
        }
        // The method that tells OpenJ9's library of it throws in the end.
        let telling = (code.len(), code.len() + 3);
        match self.class_library {
            ClassLibrary::Semeru => {
                let tell = "recordInitializationFailure(Ljava/lang/Class;Ljava/lang/Throwable;)V";
                let tell = self.refer(call(STATICALLY, "java/lang/J9VMInternals", tell));
                code.add(&[Ins::Const(self.mirror(c)), Ins::Local(0), tell]);
                code.add(&[Ins::SetLocal(0), Ins::Const(0)]);
            }
            ClassLibrary::OpenJdk | ClassLibrary::Android => {}
        }
        code.add(&[Ins::InitEnter(c), Ins::InitFails(c)]);
        code.add(&[Ins::Const(at as i64), tells, Ins::InitLeave(c), Ins::Local(0)]);
        match self.class_library {
            ClassLibrary::Semeru => {
                let m = self.made(&name, 0, 2, code.add(&[Ins::Throw]).end());
                let (from_telling, to_telling) = telling;
                self.methods[m as usize].handlers.extend([
                    Handler { from, to, at: handler, class: None },
                    Handler { from: from_telling, to: to_telling, at: to_telling, class: None },
                ]);
                return m;
            }
            ClassLibrary::OpenJdk | ClassLibrary::Android => {}
        }
        code.add(&[self.refer(Ref::InstanceOf("java/lang/Error".into())), Ins::If(If::Eq, label(4))]);
        code.add(&[Ins::Local(0), Ins::Throw]).mark(4);
        let init = self.refer(call(SPECIAL, WITHIN, "<init>(Ljava/lang/Throwable;)V"));
        code.add(&[self.refer(Ref::New(WITHIN.into())), Ins::Dup(1, 0), Ins::Local(0), init, Ins::Throw]);
        let m = self.made(&name, 0, 2, code.end());
        self.methods[m as usize].handlers.push(Handler { from, to, at: handler, class: None });
        m
    }

    /// Those of the interfaces above that declare a method with a body, each after its own. OpenJ9: each before its own.
    fn with_bodies(&self, c: u32, out: &mut Vec<u32>) {
        for i in &self.classes[c as usize].interfaces {
            if self.flavour.has_bodies_above_first {
                self.with_bodies(*i, out);
            }
            let of = self.classes[*i as usize].file.as_ref();
            if of.is_some_and(|f| f.methods.iter().any(|m| m.flags & (ABSTRACT | STATIC) == 0)) && !out.contains(i) {
                out.push(*i);
            }
            if !self.flavour.has_bodies_above_first {
                self.with_bodies(*i, out);
            }
        }
    }

    /// Throws what a class gives whose initialization has failed.
    fn not_initialized(&mut self, c: u32, class: &str) -> u32 {
        const NONE: &str = "java/lang/NoClassDefFoundError";
        let name = format!("throw that {class}, {c}, isn't initialized");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        match self.class_library {
            ClassLibrary::Semeru => {
                let says = "initializationAlreadyFailed(Ljava/lang/Class;)V";
                let says = self.refer(call(STATICALLY, "java/lang/J9VMInternals", says));
                let code = vec![Ins::Const(self.mirror(c)), says, Ins::Return];
                return self.made(&name, 0, 0, code);
            }
            ClassLibrary::OpenJdk | ClassLibrary::Android => {}
        }
        let text = self.refer(Ref::Text(self.flavour.not_initialized(class)));
        let init = self.refer(call(SPECIAL, NONE, "<init>(Ljava/lang/String;Ljava/lang/Throwable;)V"));
        let new = self.refer(Ref::New(NONE.into()));
        let code = vec![new, Ins::Dup(1, 0), text, Ins::InitFailure(c), init, Ins::Throw];
        self.made(&name, 0, 0, code)
    }

    /// Of what an initializer threw: what is kept of it, for all who come to the class later. HotSpot keeps no other
    /// object of the program's by it. If that can't be made: null, or in 25 one that all share.
    fn kept_failure(&mut self) -> u32 {
        let name = "the JVM's note of a failed initialization";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        const WITHIN: &str = "java/lang/ExceptionInInitializerError";
        if self.flavour.keeps_what_an_initializer_threw {
            let is_error = self.refer(Ref::InstanceOf("java/lang/Error".into()));
            let init = self.refer(call(SPECIAL, WITHIN, "<init>(Ljava/lang/Throwable;)V"));
            let mut code = Code::new(&[Ins::Local(0), is_error, Ins::If(If::Eq, label(0)), Ins::Local(0)]);
            code.add(&[Ins::ReturnValue]).mark(0).add(&[self.refer(Ref::New(WITHIN.into())), Ins::Dup(1, 0)]);
            return self.made(name, 1, 1, code.add(&[Ins::Local(0), init, Ins::ReturnValue]).end());
        }
        const THROWABLE: &str = "java/lang/Throwable";
        const TRACE: &str = "[Ljava/lang/StackTraceElement;";
        let mut on = |class: &str, method: &str| self.refer(call(VIRTUAL, class, method));
        let concat = on("java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;");
        let class = on("java/lang/Object", "getClass()Ljava/lang/Class;");
        let class_name = on("java/lang/Class", "getName()Ljava/lang/String;");
        let thread = on("java/lang/Thread", "getName()Ljava/lang/String;");
        let trace = on(THROWABLE, &format!("getStackTrace(){TRACE}"));
        let set_trace = on(THROWABLE, &format!("setStackTrace({TRACE})V"));
        let mut text = |t: &str| self.refer(Ref::Text(t.into()));
        let [begins, colon, within, ends] = ["Exception ", ": ", " [in thread \"", "\"]"].map(&mut text);
        let message = self.get(THROWABLE, "detailMessage", "Ljava/lang/String;");
        let init = self.refer(call(SPECIAL, WITHIN, "<init>(Ljava/lang/String;)V"));
        let mut code = Code::new(&[begins, Ins::Local(0), class, class_name, concat]);
        code.add(&[Ins::Local(0), message, Ins::If(If::Eq, label(0))]);
        code.add(&[colon, concat, Ins::Local(0), message, concat]).mark(0);
        code.add(&[within, concat, Ins::CurrentCarrier, thread, concat, ends, concat, Ins::SetLocal(1)]);
        code.add(&[self.refer(Ref::New(WITHIN.into())), Ins::SetLocal(2), Ins::Local(2), Ins::Local(1), init]);
        code.add(&[Ins::Local(2), Ins::Local(0), trace, set_trace, Ins::Local(2), Ins::ReturnValue]);
        let to = code.len();
        code.add(&[Ins::Pop(1)]);
        if self.version.keeps_what_there_was_no_room_to_tell {
            self.shares_error(&mut code, label(1));
        }
        code.mark(1).add(&[Ins::Const(0), Ins::ReturnValue]);
        let m = self.made(name, 1, 3, code.end());
        self.methods[m as usize].handlers.push(Handler { from: 0, to, at: to, class: None });
        m
    }

    fn placed_by_openj9(&self, file: &ClassFile, above: Option<u32>) -> layout_openj9::Placed {
        let above = above.map(|a| {
            let k = &self.classes[a as usize];
            layout_openj9::Above {
                size: k.size,
                free: k.free,
                has_lock_word: k.has_lock_word,
                has_finalizer_link: k.has_finalizer_link,
                is_first: k.above.is_none(),
            }
        });
        let own = file.fields.iter().filter(|f| f.flags & STATIC == 0).map(|f| match Element::of(&f.descriptor) {
            Element::Reference => Fits::Reference,
            e if e.size() == 8 => Fits::Double,
            _ => Fits::Single,
        });
        let own: Vec<_> = own.collect();
        let has = |m: &Member| m.name == "finalize" && m.descriptor == "()V";
        let finalizes = above.is_some() && file.methods.iter().any(has);
        let more = layout_openj9::hidden(&file.name, self.version, self.class_library);
        // As the processors have it that the memory models are of.
        let line = file.contended.then_some(match &*self.architecture {
            "ppc64le" => 128,
            "s390x" => 256,
            _ => 64,
        });
        layout_openj9::place(&file.name, above, &own, more, finalizes, line)
    }

    /// A class of its class file, all above it being there.
    pub(crate) fn define(&mut self, file: Arc<ClassFile>) -> Result<(), Stop> {
        if self.class_names.contains_key(file.name.as_str()) {
            return Ok(());
        }
        let known = |j: &Jvm, n: &String| j.class_names[n.as_str()];
        let above = (!file.super_name.is_empty()).then(|| known(self, &file.super_name));
        let interfaces: Vec<u32> = file.interfaces.iter().map(|n| known(self, n)).collect();
        let is = |f: &Member, s: bool| (f.flags & STATIC != 0) == s;
        let mut all = above.map_or(vec![], |a| (*self.classes[a as usize].fields).clone());
        let mut hidden_above = above.map_or(vec![], |a| self.classes[a as usize].hidden.clone());
        let placed = |s: bool, above: &[Field], from: u32, apart: bool, above_apart: bool| {
            let these: Vec<_> = file.fields.iter().filter(|f| is(f, s)).collect();
            let size = |d: &str| Element::of(d).size() as u32;
            let mut wanted: Vec<Wanted> = these
                .iter()
                .map(|f| Wanted {
                    size: size(&f.descriptor),
                    reference: Element::of(&f.descriptor) == Element::Reference,
                    contended: f.contended.clone(),
                })
                .collect();
            let mut above: Vec<_> = above.iter().map(|f| (f.at, size(&f.descriptor))).collect();
            let hidden = match s {
                true => vec![],
                false => layout::hidden(&file.name, self.version, self.width),
            };
            above.extend(hidden_above.iter().filter(|_| !s));
            wanted.extend(hidden.iter().map(|&(size, reference)| Wanted { size, reference, contended: None }));
            // The last field above; those that Java doesn't see are never references where a class can be below.
            let last = above.iter().max().map(|l| l.0);
            let joins = self.version.joins_references
                && all.iter().any(|f| Some(f.at) == last && Element::of(&f.descriptor) == Element::Reference);
            let out = layout::place(
                &above,
                from,
                &wanted,
                apart,
                above_apart,
                joins && !s,
                self.version.fills_behind_padding,
            );
            let hidden = out.at[these.len()..].iter().zip(&hidden).map(|(at, h)| (*at, h.0)).collect::<Vec<_>>();
            let fields = these.iter().zip(out.at).map(|(f, at)| Field::at(f, at));
            (fields.collect::<Vec<_>>(), hidden, out.size)
        };
        let above_apart = above.is_some_and(|a| self.classes[a as usize].apart);
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let openj9 = is_openj9.then(|| self.placed_by_openj9(&file, above));
        let art = (self.flavour == Flavour::Art).then(|| {
            let of: Vec<_> = file.fields.iter().filter(|f| is(f, false)).map(|f| f.descriptor.as_bytes()[0]).collect();
            android::place(above.map_or(0, |a| self.classes[a as usize].size), &of)
        });
        let (own, mut hidden, mut size) = match &openj9 {
            None if art.is_some() => {
                let (at, size) = art.expect("just asked");
                let own = file.fields.iter().filter(|f| is(f, false)).zip(at).map(|(f, at)| Field::at(f, at));
                (own.collect(), vec![], size)
            }
            Some(p) => {
                let own = file.fields.iter().filter(|f| is(f, false)).zip(&p.at).map(|(f, at)| Field::at(f, *at));
                (own.collect(), p.hidden.iter().map(|at| (*at, 4)).collect(), p.size)
            }
            None => placed(false, &all, self.header(), file.contended, above_apart),
        };
        let (mut statics, ..) = placed(true, &[], OUTSIDE, false, false);
        if self.flavour == Flavour::Art {
            let of: Vec<_> = statics.iter().map(|f| f.descriptor.as_bytes()[0]).collect();
            for (f, at) in statics.iter_mut().zip(android::place(OUTSIDE, &of).0) {
                f.at = at;
            }
        }
        let apart = above_apart || file.contended || file.fields.iter().any(|f| is(f, false) && f.contended.is_some());
        let mut own: Vec<Field> = own;
        for f in file.fields.iter().filter(|f| f.null_restricted && self.never_holds_null(&file, f)) {
            let fields = if is(f, true) { &mut statics } else { &mut own };
            let same = |of: &&mut Field| of.name == f.name && of.descriptor == f.descriptor;
            if let Some(of) = fields.iter_mut().find(same) {
                of.never_null = true;
            }
        }
        all.extend(own);
        if openj9.is_some() && self.has_semerus_library() && file.name == "java/lang/ref/Reference" {
            // OpenJ9 has one link there. The other is where it has the word of the monitor, which is not in the memory here.
            hidden.insert(0, (layout_openj9::HEADER, 4));
            for ((at, _), name) in std::mem::take(&mut hidden).into_iter().zip(["next", "discovered"]) {
                all.push(Field::of_the_jvm(name, "Ljava/lang/ref/Reference;", at));
            }
        }
        if self.has_openj9s_thread() && file.name == "java/lang/Thread" {
            // The JVM keeps it outside the object, where nothing in Java can see it.
            let at = hidden[0].0;
            all.push(Field::of_the_jvm("interrupted", "Z", at));
        }
        if self.flavour == Flavour::Art && file.name == "java/lang/Thread" {
            // Simple: what the runtime has in its own memory is here behind the object's fields, where no Java code looks.
            let from = size.next_multiple_of(8);
            for (name, d, at) in
                [("eetop", "J", from), ("threadStatus", "I", from + 8), ("interrupted", "Z", from + 12)]
            {
                // 17's class has the first itself, and never looks at it.
                if all.iter().all(|f| f.name != name) {
                    all.push(Field::of_the_jvm(name, d, at));
                }
            }
            size = from + 16;
        }
        // What `java.lang.invoke`'s own objects are told by the JVM moves with a copy of them.
        let told = match &*file.name {
            "java/lang/invoke/MemberName" => Some("vmindex"),
            "java/lang/invoke/ResolvedMethodName" => Some("vmtarget"),
            _ => None,
        };
        if let Some(name) = told {
            // As long as an address.
            let d = if self.width == Width::Bits32 { "I" } else { "J" };
            all.push(Field::of_the_jvm(name, d, hidden[0].0));
        }
        if self.version.hides_a_pools_class && file.name == "jdk/internal/reflect/ConstantPool" {
            all.push(Field::of_the_jvm("constantPoolOop", "Ljava/lang/Object;", hidden[0].0));
        }
        let c = self.class(&file.name, file.flags, above, interfaces, all, statics, Some(file.clone()));
        hidden_above.extend(hidden);
        let k = &mut self.classes[c as usize];
        (k.size, k.apart, k.hidden) = (size, apart, hidden_above);
        if let Some(p) = openj9 {
            (k.free, k.has_lock_word, k.has_finalizer_link) = (p.free, p.has_lock_word, p.has_finalizer_link);
        }
        for (i, m) in file.methods.iter().enumerate() {
            let short = format!("{}{}", m.name, m.descriptor);
            let is_static = m.flags & STATIC != 0;
            let arguments = slots(&types(&m.descriptor).0) + !is_static as u32;
            let id = self.method(Method {
                name: format!("{}.{short}", file.name).into(),
                class: c,
                flags: m.flags,
                member: Some(i as u32),
                arguments,
                locals: m.code.as_ref().map_or(arguments, |c| c.locals as u32),
                // The JDK marks these two as well, and HotSpot calls them all the same.
                fences: m.flags & NATIVE != 0 && (!m.in_place || matches!(&*m.name, "park" | "unpark")),
                code: vec![],
                bytecode: vec![],
                handlers: vec![],
                instead: None,
                own: None,
            });
            if !is_static && m.flags & PRIVATE == 0 && !m.name.starts_with('<') {
                self.replace(c, &short, id);
            }
        }
        // One that is empty doesn't count, as in HotSpot.
        let finalize = self.selectors.get("finalize()V").copied();
        let virtuals = &self.classes[c as usize].virtuals;
        let found = finalize.and_then(|f| virtuals.binary_search_by_key(&f, |v| v.0).ok()).map(|i| virtuals[i].1);
        let does = |m: u32| {
            let m = &self.methods[m as usize];
            let file = self.classes[m.class as usize].file.as_ref()?;
            Some(!file.methods[m.member? as usize].code.as_ref()?.is_empty())
        };
        self.classes[c as usize].finalizes = found.and_then(does).unwrap_or(false);
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn class(
        &mut self,
        name: &str,
        flags: u16,
        above: Option<u32>,
        interfaces: Vec<u32>,
        fields: Vec<Field>,
        statics: Vec<Field>,
        file: Option<Arc<ClassFile>>,
    ) -> u32 {
        let id = self.classes.len() as u32;
        let mut all = BTreeSet::from([id]);
        let mut virtuals = above.map_or(vec![], |a| self.classes[a as usize].virtuals.clone());
        for a in above.iter().chain(&interfaces) {
            all.extend(&self.classes[*a as usize].all);
        }
        // An interface's method is there unless a class above has one, or there is one from an interface below it.
        let mut in_doubt = vec![];
        for i in &interfaces {
            for (s, m) in self.classes[*i as usize].virtuals.clone() {
                let new = &self.methods[m as usize];
                match virtuals.binary_search_by_key(&s, |v| v.0) {
                    Err(at) => {
                        in_doubt.extend(self.within.contains_key(&s).then_some(s));
                        virtuals.insert(at, (s, m));
                    }
                    Ok(at) => {
                        in_doubt.extend((virtuals[at].1 != m).then_some(s));
                        let old = &self.methods[virtuals[at].1 as usize];
                        let of_interface = self.classes[old.class as usize].flags & 0x200 != 0;
                        let below = self.classes[new.class as usize].all.contains(&old.class);
                        let better = old.flags & ABSTRACT != 0 && new.flags & ABSTRACT == 0;
                        if of_interface && (below || better) {
                            virtuals[at].1 = m;
                        }
                    }
                }
            }
        }
        let end = |f: &Field| f.at + Element::of(&f.descriptor).size() as u32;
        let size = statics.iter().map(end).max().unwrap_or(OUTSIDE) as u64;
        self.class_names.insert(name.into(), id);
        let header = self.header();
        self.classes.push(Class {
            name: name.into(),
            flags,
            above,
            interfaces,
            all: all.into_iter().collect(),
            fields: Arc::new(fields),
            size: header,
            free: 0,
            has_lock_word: !name.starts_with('['),
            has_finalizer_link: false,
            apart: false,
            hidden: vec![],
            statics: Arc::new(statics),
            statics_at: 0,
            finalizes: false,
            virtuals,
            init: if file.is_some() { Init::No } else { Init::Done },
            file,
            mirror: 0,
            element: name.strip_prefix('[').map(Arc::from),
            now: None,
            each: name.strip_prefix('[').map_or(Element::Reference, Element::of),
        });
        self.classes[id as usize].statics_at = self.make(id, size, Kind::Statics) as u64;
        self.mend_defaults(id, &in_doubt);
        id
    }

    /// The selector of a method: a package-private one has its package's own.
    pub fn selector_of(&mut self, method: u32) -> u32 {
        let m = &self.methods[method as usize];
        let (name, open) = (m.name.clone(), m.flags & OPEN != 0);
        let (class, short) = name.split_once('.').expect("a class and a method");
        let all = self.selector(short);
        if open {
            return all;
        }
        let own = self.selector(&format!("{short} within {}", package(class)));
        let within = self.within.entry(all).or_default();
        if !within.contains(&own) {
            within.push(own);
        }
        own
    }

    /// A class's own method takes the places of those that it overrides (JVMS 5.4.5): the public and protected ones,
    /// the package-private ones of its own package, and what a method that it overrides had overridden.
    fn replace(&mut self, class: u32, short: &str, method: u32) {
        let own = self.selector_of(method);
        let all = self.selector(short);
        let mine = self.selector(&format!("{short} within {}", package(&self.classes[class as usize].name)));
        for s in [all].into_iter().chain(self.within.get(&all).cloned().unwrap_or_default()) {
            let virtuals = &self.classes[class as usize].virtuals;
            let Ok(i) = virtuals.binary_search_by_key(&s, |v| v.0) else { continue };
            if s == all || s == mine || self.methods[virtuals[i].1 as usize].flags & OPEN != 0 {
                self.declare(class, s, method);
            }
        }
        self.declare(class, own, method);
    }

    pub(crate) fn declare(&mut self, class: u32, selector: u32, method: u32) {
        let all = &mut self.classes[class as usize].virtuals;
        match all.binary_search_by_key(&selector, |v| v.0) {
            Ok(i) => all[i].1 = method,
            Err(i) => all.insert(i, (selector, method)),
        }
    }

    /// A class by its name, or the name of the one that has to be loaded first. An array's class is made here.
    pub(crate) fn known(&mut self, name: &str) -> Result<u32, String> {
        if let Some(c) = self.class_names.get(name) {
            return Ok(*c);
        }
        let Some(of) = name.strip_prefix('[') else { return Err(name.into()) };
        if of.len() > 1 {
            let of = self.known(class_in(of))?;
            if let Some(c) = self.known_array(name, of) {
                return c;
            }
        }
        let object = self.known("java/lang/Object")?;
        let interfaces = vec![self.known("java/lang/Cloneable")?, self.known("java/io/Serializable")?];
        Ok(self.class(name, 0, Some(object), interfaces, vec![], vec![], None))
    }

    pub(crate) fn array_of(&mut self, c: u32) -> Result<u32, Stop> {
        let k = &self.classes[c as usize];
        let of = match k.above.is_none() && k.file.is_none() {
            true => primitive_letter(&k.name).to_string(),
            false => descriptor_of(&k.name),
        };
        self.known(&format!("[{of}")).map_err(|n| Stop(format!("an array made by reflection before {n} was loaded")))
    }

    pub(crate) fn primitive_name(letter: &str) -> &'static str {
        let names = ["int", "long", "float", "double", "byte", "char", "short", "boolean"];
        names.into_iter().find(|n| primitive_letter(n) == letter).unwrap_or("void")
    }

    pub(crate) fn class_by_descriptor(&mut self, d: &str) -> Result<u32, Stop> {
        match d {
            _ if d.len() > 1 => self.known(class_in(d)).map_err(|n| Stop(format!("the class {n}, not loaded yet"))),
            _ => Ok(self.primitive(Jvm::primitive_name(d))),
        }
    }

    /// `byte[]`: there from the first String on.
    pub(crate) fn array_of_bytes(&self) -> u32 {
        self.class_names["[B"]
    }

    pub(crate) fn primitive(&mut self, name: &str) -> u32 {
        match self.class_names.get(name) {
            Some(c) => *c,
            None => self.class(name, 0, None, vec![], vec![], vec![], None),
        }
    }

    /// The Class object. `java.lang.Class` has been loaded: nothing asks before.
    pub fn mirror(&mut self, c: u32) -> i64 {
        let c = self.now(c);
        if self.classes[c as usize].mirror == 0 {
            let k = self.class_names["java/lang/Class"];
            let size = self.classes[k as usize].size as u64;
            self.classes[c as usize].mirror = self.make(k, size, Kind::Mirror(c));
        }
        self.classes[c as usize].mirror
    }

    /// The number that a native method has for a text.
    /// `String.intern` of this String with this text: the one that stands for the text, which is this one if there was none.
    pub(crate) fn interns(&mut self, text: String, s: i64) -> i64 {
        if let Some(there) = self.interned.get(&text) {
            return *there;
        }
        self.interned.insert(text, s);
        self.interned_by_call.insert(s);
        s
    }

    pub(crate) fn hears(&mut self, text: String) -> i64 {
        if let Some(n) = self.heard_as.get(&text) {
            return !(*n as i64);
        }
        let n = self.heard.len() as u32;
        self.heard.push(text.clone());
        self.heard_as.insert(text, n);
        !(n as i64)
    }

    /// What makes such a number of the String on the stack.
    pub(crate) fn hearing(&mut self) -> Ins {
        const NAME: &str = "the text that a native method is given";
        if let Some(m) = self.method_names.get(NAME) {
            return Ins::Call(*m);
        }
        const STRING: &str = "java/lang/String";
        if self.flavour == Flavour::Art {
            let hears = Ins::Letters(crate::jvm::android::Letters::Heard);
            return Ins::Call(self.made(NAME, 1, 1, vec![Ins::Local(0), hears, Ins::ReturnValue]));
        }
        let (value, coder) = (self.get(STRING, "value", "[B"), self.get(STRING, "coder", "B"));
        let code = vec![Ins::Local(0), Ins::Local(0), value, Ins::Local(0), coder, Ins::Heard, Ins::ReturnValue];
        Ins::Call(self.made(NAME, 1, 1, code))
    }

    /// The text of a String that is a constant, or of one that a native method was given.
    pub(crate) fn literal(&self, reference: i64) -> Result<&str, Stop> {
        if reference < 0 {
            return Ok(&self.heard[!reference as usize]);
        }
        let found = self.interned.iter().find(|t| *t.1 == reference);
        found.map(|t| t.0.as_str()).ok_or_else(|| Stop("a native method given a String that isn't a constant".into()))
    }

    /// Whether a String of Latin letters has one byte for each, not two: but for HotSpot's port to ARM of 32 bits.
    pub(crate) fn strings_are_compact(&self) -> bool {
        self.choices.compact_strings && self.architecture != "arm"
    }

    /// OpenJ9's library takes every String for one of Latin letters until its `String.compressionFlag` isn't null. Its
    /// constructors put an object there with the first String that isn't, and the JVM does with the first such constant.
    /// Where that field is and a new object for it, if this text is that one; or the class to load first.
    pub fn tells_of_wide_texts(&mut self, text: &str) -> Result<Option<(u64, i64)>, String> {
        const FLAG: &str = "java/lang/String$StringCompressionFlag";
        if !self.has_semerus_library() || self.knows_of_wide_texts || text.chars().all(|c| (c as u32) < 256) {
            return Ok(None);
        }
        let string = self.known("java/lang/String")?;
        let of = &self.classes[string as usize];
        let field = of.statics.iter().find(|f| f.name == "compressionFlag").filter(|_| of.statics_at != 0);
        let Some(at) = field.map(|f| of.statics_at + f.at as u64) else { return Ok(None) };
        let class = self.known(FLAG)?;
        let size = self.classes[class as usize].size as u64;
        Ok(Some((at, self.make(class, size, Kind::Instance))))
    }

    /// A new String of a text, with its bytes: where it is, and all its bytes from there on. Or the class to load first.
    #[allow(clippy::type_complexity)]
    pub fn new_text(&mut self, text: &str) -> Result<Result<(i64, Vec<u8>), String>, Stop> {
        if self.flavour == Flavour::Art {
            if let Err(n) = self.known("java/lang/String") {
                return Ok(Err(n));
            }
            return match self.android_text_of(text) {
                Ok(made) => Ok(Ok(made)),
                Err(Trouble::Stop(s)) => Err(s),
                Err(_) => stop("no room for a text of the JVM's"),
            };
        }
        let (string, array) = match (self.known("java/lang/String"), self.known("[B")) {
            (Ok(s), Ok(a)) => (s, a),
            (Err(n), _) | (_, Err(n)) => return Ok(Err(n)),
        };
        // Latin-1 if it can be: a byte for a character; else two, as the processor has them.
        let order = self.byte_order();
        let narrow = self.strings_are_compact() && text.chars().all(|c| (c as u32) < 256);
        let bytes: Vec<u8> = match narrow {
            true => text.chars().map(|c| c as u32 as u8).collect(),
            false => units_of(text).into_iter().flat_map(|u| order.bytes(u as i64, 2)).collect(),
        };
        let fields = self.classes[string as usize].fields.clone();
        let s = self.make(string, self.classes[string as usize].size as u64, Kind::Instance);
        let value = self.make_array(array, bytes.len() as u32);
        let mut all = vec![0; (self.bytes_of(value) - s as u64) as usize];
        for f in fields.iter() {
            let at = f.at as usize;
            match f.name.as_str() {
                "value" => all[at..at + 4].copy_from_slice(&order.bytes(Element::Reference.stored(value), 4)),
                "coder" => all[at] = !narrow as u8,
                _ => {}
            }
        }
        all.extend(bytes);
        Ok(Ok((s, all)))
    }

    /// `by`: the method that the instruction is in.
    pub(crate) fn find(&mut self, r: u32, thread: u32, by: u32) -> Result<Found, Trouble> {
        let caller = self.now(self.methods[by as usize].class);
        let site = r;
        let r = match self.refs[r as usize].clone() {
            Ref::Main => Ref::Text(self.main.clone()),
            Ref::Command => Ref::Text(self.program_line()),
            Ref::UncaughtOfMain { usual } => {
                let is_there = self.java_loads || self.known(&self.main.replace('.', "/")).is_ok();
                let m = if is_there { usual } else { self.tells_of_no_main_class(usual) };
                return Ok(Found::Keep(Ins::Call(m)));
            }
            Ref::MainMethod if self.known(&self.main.replace('.', "/")).is_ok_and(|c| self.usual_main(c).is_none()) => {
                return Ok(Found::Keep(Ins::Call(self.looks_for_main())))
            }
            Ref::MainMethod => call(STATICALLY, &self.main.replace('.', "/"), "main([Ljava/lang/String;)V"),
            Ref::Arguments if self.arguments.is_empty() => Ref::NewArray("[Ljava/lang/String;".into()),
            Ref::Arguments => {
                let letters = self.letters();
                let all: Vec<_> = self.arguments.iter().map(|a| misread(a, &letters)).collect();
                let all: Vec<_> = (0..).zip(all.iter().map(String::as_str)).collect();
                let code = self.texts(all.len() as i64, &all);
                return Ok(Found::Keep(Ins::Call(self.made("the arguments of main", 1, 1, code))));
            }
            r => r,
        };
        let loader = self.loader_of(caller);
        let seen;
        let name = match &r {
            Ref::Field { class, .. } | Ref::Method { class, .. } => class,
            Ref::New(c)
            | Ref::NewArray(c)
            | Ref::NewArrays(c, _)
            | Ref::Cast(c)
            | Ref::InstanceOf(c)
            | Ref::Mirror(c)
            | Ref::Named { class: c, .. } => c,
            Ref::Text(t) => {
                return Ok(match self.interned.get(t).copied() {
                    Some(s) => {
                        // A constant from now on.
                        self.interned_by_call.remove(&s);
                        Found::Keep(Ins::Const(s))
                    }
                    None => Found::Text(t.clone()),
                });
            }
            Ref::Lambda { interface, method, captured, site: (of, _), .. } => {
                let (takes, gives) = types(&method[method.find('(').unwrap_or(0)..]);
                let captured = captured.iter().map(|d| &**d).filter(|d| d.len() > 1).map(class_in);
                let of_method = takes.into_iter().chain([gives]).filter(|d| d.len() > 1).map(class_in);
                let named = captured.chain([&**interface]).chain(of_method).collect();
                if let Some(loads) = self.loads_named(site, *of, named) {
                    return Ok(Found::Ask(loads));
                }
                interface
            }
            Ref::Switch { on, labels, site: (of, _) } => {
                let classes = labels.iter().filter_map(|l| if let Ref::InstanceOf(c) = l { Some(&**c) } else { None });
                let named = [class_in(on)].into_iter().chain(classes).collect();
                return Ok(match self.loads_named(site, *of, named) {
                    Some(loads) => Found::Ask(loads),
                    None => Found::Keep(Ins::Call(self.type_switch(labels))),
                });
            }
            Ref::Main | Ref::Command | Ref::MainMethod | Ref::UncaughtOfMain { .. } | Ref::Arguments => {
                unreachable!("above")
            }
            // What follows returns.
            Ref::Constant { class, index } => {
                let file = self.classes[*class as usize].file.clone().expect("it has a constant");
                let wide = matches!(self.constant(*class, &file, *index)?.1.as_str(), "J" | "D");
                return Ok(match self.resolved.get(&(((*class as u64) << 16) | *index as u64)) {
                    Some(v) => Found::Keep(if wide { Ins::ConstWide(*v) } else { Ins::Const(*v) }),
                    None => {
                        if let Some(throws) = self.throws_again(Asked::Constant(*class, *index)) {
                            return Ok(Found::Ask(throws));
                        }
                        if let Const::Pair(15, _, member) = file.get(*index)? {
                            let (of, name, descriptor) = file.member(*member)?;
                            let c = match self.known(&self.seen(*class, of)) {
                                Ok(c) => c,
                                Err(missing) => return Ok(Found::Load(missing)),
                            };
                            let tag = |n| matches!(file.get(*member), Ok(Const::Pair(t, ..)) if *t == n);
                            if tag(if self.is_interface(c) { 10 } else { 11 }) {
                                return Err(self.wrong_kind(c, &format!("{name}{descriptor}"), *index));
                            }
                        }
                        Found::Ask(self.link_constant(*class, *index)?)
                    }
                });
            }
            Ref::Site { class, index } => {
                return Ok(match self.linked.get(&site) {
                    Some((m, with)) => Found::Keep(Ins::Linked(*m, *with)),
                    None => Found::Ask(match self.throws_again(Asked::Site(site)) {
                        Some(throws) => throws,
                        None => self.link_site(site, *class, *index)?,
                    }),
                });
            }
        };
        // A class that a class file names is the one that its loader finds.
        let name = match loader {
            0 => name,
            n => {
                seen = seen_by(n, name);
                &seen
            }
        };
        let c = match self.known(name) {
            Ok(c) => c,
            Err(n) => return Ok(Found::Load(n)),
        };
        let programs = caller > 0 && self.classes[caller as usize].file.as_ref().is_some_and(|f| f.program);
        if programs {
            self.may_name(caller, c)?;
        }
        let initialized = |j: &Jvm, c: u32, ins: Ins| match j.classes[c as usize].init {
            Init::Done => Found::Keep(ins),
            Init::By(t) if t == thread => Found::Once(ins),
            _ => Found::Init(c),
        };
        Ok(match r {
            Ref::New(_) => {
                self.may_be_made(c)?;
                initialized(self, c, Ins::New(c))
            }
            Ref::NewArray(_) => Found::Keep(Ins::NewArray(c)),
            Ref::NewArrays(_, levels) => {
                let class = self.classes[c as usize].name.clone();
                Found::Keep(Ins::Call(self.arrays(&class, levels)))
            }
            Ref::Cast(_) => Found::Keep(Ins::Cast(c)),
            Ref::InstanceOf(_) => Found::Keep(Ins::InstanceOf(c)),
            Ref::Mirror(_) | Ref::Named { .. } => {
                if let Err(n) = self.known("java/lang/Class") {
                    return Ok(Found::Load(n));
                }
                Found::Keep(Ins::Const(self.mirror(c)))
            }
            Ref::Field { op, name, descriptor, .. } => {
                let short = self.methods[by as usize].name.split('(').next().unwrap_or("").to_string();
                let within = short.rsplit('.').next().unwrap_or("");
                let (k, i) = self.field_for(c, op, &name, &descriptor, programs.then_some((caller, within)))?;
                let of = &self.classes[k as usize];
                let field = if op < 0xb4 { &of.statics[i] } else { &of.fields[i] };
                let order = if field.flags & VOLATILE != 0 { Order::Volatile } else { Order::Plain };
                let (at, e) = (of.statics_at + field.at as u64, Element::of(&descriptor));
                if field.never_null && matches!(op, 0xb3 | 0xb5) {
                    let store =
                        if op == 0xb3 { Ins::PutStatic(at, order, e) } else { Ins::PutField(field.at, order, e) };
                    let m = Ins::Call(self.stores_no_null(store));
                    return Ok(if op == 0xb3 { initialized(self, k, m) } else { Found::Keep(m) });
                }
                match op {
                    0xb2 => initialized(self, k, Ins::GetStatic(at, order, e)),
                    0xb3 => initialized(self, k, Ins::PutStatic(at, order, e)),
                    0xb4 => Found::Keep(Ins::GetField(field.at, order, e)),
                    _ => Found::Keep(Ins::PutField(field.at, order, e)),
                }
            }
            // Those that take whatever they are given (JVMS 2.9.3).
            Ref::Method { op, class, name, .. }
                if matches!(&*class, HANDLE | VAR_HANDLE) && self.takes_any(c, &name) =>
            {
                if self.flavour == Flavour::Art && class == VAR_HANDLE {
                    return Ok(Found::Keep(Ins::Call(self.access_by_handle(&name))));
                }
                if self.flavour == Flavour::Art {
                    return Ok(match self.linked.get(&site) {
                        Some((m, with)) => Found::Keep(Ins::LinkedOn(*m, *with)),
                        None => Found::Ask(self.link_call(site, caller, &class, &name)),
                    });
                }
                match self.jump(&name) {
                    Some(m) if class == HANDLE => {
                        Found::Keep(if op == VIRTUAL { Ins::CallDirect(m) } else { Ins::Call(m) })
                    }
                    _ => match self.linked.get(&site) {
                        Some((m, with)) => Found::Keep(Ins::LinkedOn(*m, *with)),
                        None => Found::Ask(self.link_call(site, caller, &class, &name)),
                    },
                }
            }
            Ref::Method { op, name, as_interfaces, .. } => {
                let m = match as_interfaces {
                    Some(_) => {
                        // A DEX file doesn't tell them apart.
                        let named = as_interfaces.filter(|_| !self.choices.reads_dex);
                        self.method_for(c, op, named, &name, programs.then_some(caller))?
                    }
                    // The JVM's own calls say what they mean: one for a constructor may do with that of the class above.
                    None => match self.resolve_method(c, &name) {
                        Some(m) => m,
                        None => return Ok(stop(format!("the method {}.{name}", self.classes[c as usize].name))?),
                    },
                };
                let of = &self.methods[m as usize];
                match op {
                    STATICALLY => {
                        if of.flags & SYNCHRONIZED != 0 {
                            let k = of.class;
                            if let Err(n) = self.known("java/lang/Class") {
                                return Ok(Found::Load(n));
                            }
                            self.mirror(k);
                        }
                        initialized(self, self.methods[m as usize].class, Ins::Call(m))
                    }
                    SPECIAL => {
                        let found = self.special(c, m, caller)?;
                        if programs && found != m {
                            let of = self.methods[found as usize].class;
                            let (shown_as, types) = (self.external(c, &name), self.descriptor_of_method(m));
                            self.agrees_on_member(
                                caller,
                                of,
                                "method",
                                (name.split('(').next().unwrap_or(""), &shown_as),
                                &types,
                            )?;
                        }
                        let in_interface = programs && !self.choices.reads_dex && self.is_interface(caller);
                        match in_interface && !name.starts_with("<init>") {
                            true => Found::Keep(Ins::CallDirectIn(found, caller)),
                            false => Found::Keep(Ins::CallDirect(found)),
                        }
                    }
                    _ if of.flags & PRIVATE != 0 => Found::Keep(Ins::CallDirect(m)),
                    INTERFACE => Found::Keep(Ins::CallInterface(self.selector_of(m), m, c)),
                    _ => Found::Keep(Ins::CallVirtual(self.selector_of(m), m)),
                }
            }
            Ref::Lambda {
                method, checked, captured, kind, as_interfaces, class, target, site: (of, index), ..
            } => {
                if let Some((m, with)) = self.linked.get(&site) {
                    return Ok(Found::Keep(Ins::Linked(*m, *with)));
                }
                if let Some(throws) = self.throws_again(Asked::Site(site)) {
                    return Ok(Found::Ask(throws));
                }
                let there = match self.target_is_there(kind, as_interfaces, &class, &target) {
                    Ok(there) => there,
                    Err(missing) => return Ok(Found::Load(missing)),
                };
                let descriptor = &target[target.find('(').unwrap_or(0)..];
                let ((a, x), (b, y)) = (types(descriptor), types(&checked));
                let named = a.into_iter().chain([x]).chain(b).chain([y]).filter(|d| d.len() > 1).map(class_in);
                if let Some(loads) = self.loads_named(site, of, named.collect()) {
                    return Ok(Found::Ask(loads));
                }
                // The call's type names what is captured, and refuses a class that isn't for this one.
                let sees = captured.iter().filter(|d| d.len() > 1).all(|d| {
                    let name = if d.starts_with('[') { d } else { class_in(d) };
                    self.class_seen(of, name).is_some_and(|c| self.may_name(of, c).is_ok())
                });
                let made = (there && sees && self.is_interface(c))
                    .then(|| self.lambda(caller, c, &method, &checked, &captured, kind, &class, &target));
                match made.flatten() {
                    Some(found) => found,
                    None => Found::Ask(self.link_site(site, of, index)?),
                }
            }
            Ref::Main
            | Ref::Command
            | Ref::MainMethod
            | Ref::UncaughtOfMain { .. }
            | Ref::Arguments
            | Ref::Text(_)
            | Ref::Constant { .. }
            | Ref::Switch { .. }
            | Ref::Site { .. } => {
                unreachable!("above")
            }
        })
    }

    /// Makes a value of one type into one of another, as a lambda's caller or its method needs it.
    fn adapt(&mut self, from: &str, to: &str, code: &mut Vec<Ins>) -> bool {
        const BOXES: [(&str, &str, &str); 8] = [
            ("I", "java/lang/Integer", "int"),
            ("J", "java/lang/Long", "long"),
            ("F", "java/lang/Float", "float"),
            ("D", "java/lang/Double", "double"),
            ("Z", "java/lang/Boolean", "boolean"),
            ("B", "java/lang/Byte", "byte"),
            ("C", "java/lang/Character", "char"),
            ("S", "java/lang/Short", "short"),
        ];
        let of = |d: &str| BOXES.iter().find(|b| b.0 == d);
        match (of(from), of(to)) {
            (None, None) => {}
            (Some((p, class, _)), None) => {
                code.push(self.refer(call(STATICALLY, class, &format!("valueOf({p})L{class};"))));
            }
            (None, Some((p, class, word))) if class_in(from) == *class => {
                code.push(self.refer(call(VIRTUAL, class, &format!("{word}Value(){p}"))));
            }
            (Some(_), Some(_)) if from == to => {}
            (Some(_), Some(_)) if from == "I" && to == "J" => code.push(Ins::Convert(Ty::Int, Ty::Long)),
            (Some(_), Some(_)) if from == "I" && to == "D" => code.push(Ins::Convert(Ty::Int, Ty::Double)),
            _ => return false,
        }
        true
    }

    /// Whether what is of one type may be given as the other: no, if both are classes that are there and aren't one the other.
    fn may_be(&self, from: &str, to: &str) -> bool {
        if from == to || !descends(from) || !descends(to) {
            return true;
        }
        let find = |d| self.class_names.get(class_in(d)).copied();
        find(from).zip(find(to)).is_none_or(|(a, b)| self.is_a(a, b))
    }

    /// A class for one lambda or method reference, with one method that calls what it stands for. Nothing of
    /// java.lang.invoke runs. `method` is the interface's; `checked` its types as javac knows them here. None if a type
    /// needs a conversion that isn't here: the JDK then makes the class. It is of the package and the loader of `caller`,
    /// where the lambda stands.
    #[allow(clippy::too_many_arguments)]
    fn lambda(
        &mut self,
        caller: u32,
        interface: u32,
        method: &str,
        checked: &str,
        captured: &[String],
        kind: u8,
        class: &str,
        target: &str,
    ) -> Option<Found> {
        let (arguments, back) = types(&method[method.find('(').unwrap_or(0)..]);
        let (takes, gives) = types(&target[target.find('(').unwrap_or(0)..]);
        let on = descriptor_of(class);
        // What the target is called on is the first of what it takes.
        let on_one = (kind != 6 && kind != 8).then_some(on.as_str());
        let takes: Vec<&str> = on_one.into_iter().chain(takes).collect();
        let gives = if kind == 8 { on.as_str() } else { gives };
        let mut code = Vec::new();
        if kind == 8 {
            code.extend([self.refer(Ref::New(class.into())), Ins::Dup(1, 0)]);
        }
        code.push(Ins::Captured);
        let (given, wanted) = types(&checked[checked.find('(').unwrap_or(0)..]);
        let mut fits = takes.len() == captured.len() + arguments.len()
            && captured.iter().map(String::as_str).chain(given).zip(&takes).all(|(a, b)| self.may_be(a, b))
            // What a generic method gives is cast, as in `Map.Entry::getKey` for what gives a String.
            && (self.may_be(gives, wanted) || self.may_be(wanted, gives));
        let mut at = 1;
        for (i, (a, b)) in arguments.iter().zip(types(checked).0).enumerate() {
            code.push(if wide(a) { Ins::LocalWide(at) } else { Ins::Local(at) });
            at += 1 + wide(a) as u16;
            if a != &b {
                code.push(self.refer(Ref::Cast(class_in(b).into())));
            }
            fits = fits && self.adapt(b, takes[captured.len() + i], &mut code);
        }
        let op = match kind {
            5 => VIRTUAL,
            6 => STATICALLY,
            7 | 8 => SPECIAL,
            _ => INTERFACE,
        };
        code.push(self.refer(call(op, class, target)));
        match back {
            "V" if gives == "V" => {}
            "V" => code.push(Ins::Pop(1 + wide(gives) as u8)),
            _ => {
                if !self.may_be(gives, back) {
                    code.push(self.refer(Ref::Cast(class_in(back).into())));
                }
                fits = fits && self.adapt(gives, back, &mut code);
            }
        }
        code.push(match back {
            "V" => Ins::Return,
            b if wide(b) => Ins::ReturnWide,
            _ => Ins::ReturnValue,
        });
        if !fits {
            return None;
        }
        let object = self.class_names["java/lang/Object"];
        self.lambdas += 1;
        let which = if self.version.numbers_lambdas { format!("${}", self.lambdas) } else { String::new() };
        let named = |n| lambda_in(&self.classes[caller as usize].name, &which, n);
        let name = named(self.unused(named));
        let k = self.class(&name, 0, Some(object), vec![interface], vec![], vec![], None);
        const PUBLIC: u16 = 1;
        let n = slots(&arguments) + 1;
        let m = self.made(&format!("{name}.{method}"), n, n, code);
        (self.methods[m as usize].class, self.methods[m as usize].flags) = (k, PUBLIC);
        let s = self.selector(method);
        self.declare(k, s, m);
        if captured.is_empty() {
            // One object for this place in the code, as HotSpot has it.
            return Some(Found::Keep(Ins::Const(self.make(k, self.header() as u64, Kind::Lambda(vec![])))));
        }
        let captured: Vec<&str> = captured.iter().map(String::as_str).collect();
        Some(Found::Keep(Ins::Lambda(k, slots(&captured))))
    }

    /// Where each line of a method begins in its bytes, and which it is.
    pub fn lines(&self, method: u32) -> Vec<(u16, u16)> {
        let m = &self.methods[method as usize];
        let file = self.classes[m.class as usize].file.as_ref();
        let code = file.zip(m.member).and_then(|(f, i)| f.methods[i as usize].code.as_ref());
        code.map_or(vec![], |c| c.lines.clone())
    }

    /// The line of the source that an instruction is from.
    pub fn line(&self, m: &Method, at: usize) -> Option<u16> {
        let member = m.member? as usize;
        let file = self.classes[m.class as usize].file.as_ref()?;
        let lines = &file.methods[member].code.as_ref()?.lines;
        let b = *m.bytecode.get(at)?;
        let line = lines.iter().filter(|l| l.0 <= b).max_by_key(|l| l.0).map(|l| l.1);
        // ART says where in the code it is instead.
        line.or((self.flavour == Flavour::Art).then_some(b))
    }

    /// An instruction with names in place of numbers.
    pub fn named(&self, i: Ins) -> String {
        match i {
            Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) => {
                format!("call {}", self.methods[m as usize].name)
            }
            Ins::CallVirtual(s, _) | Ins::CallInterface(s, ..) => {
                format!("call virtual {}", self.selectors.iter().find(|x| *x.1 == s).map_or("?", |x| x.0))
            }
            Ins::Own(c) => format!("own new {}", self.classes[c as usize].name),
            Ins::New(c) | Ins::NewArray(c) => format!("new {}", self.classes[c as usize].name),
            Ins::GetStatic(a, ..) => format!("get {}", self.place(a).unwrap_or_default()),
            Ins::PutStatic(a, ..) => format!("put {}", self.place(a).unwrap_or_default()),
            // Not linked yet: what it will be.
            Ins::Find(r) => match &self.refs[r as usize] {
                Ref::Field { op, class, name, .. } => {
                    let does = if matches!(op, 0xb2 | 0xb4) { "get" } else { "put" };
                    format!("links {does} {class}.{name}")
                }
                Ref::Method { class, name, .. } => format!("links call {class}.{name}"),
                Ref::New(class) => format!("links new {class}"),
                Ref::Text(text) => format!("links {text:?}"),
                other => format!("links {other:?}"),
            },
            Ins::Stop(t) => format!("not modelled: {}", self.texts[t as usize]),
            i => format!("{i:?}"),
        }
    }

    pub(crate) fn translate(&mut self, id: u32) -> Result<(), Stop> {
        let m = self.methods[id as usize].clone();
        // As in a HotSpot built without the flight recorder: the JDK takes the first error for its answer.
        let is_recorder = m.name.starts_with("jdk/jfr/internal/JVM.");
        // `Net`: see tests/guests/Net.java.
        if m.flags & NATIVE != 0 && (is_recorder || !self.is_jdks(m.class) && !m.name.starts_with("Net.")) {
            if !self.libraries.names.is_empty() && !is_recorder {
                let gives = types(&m.name[m.name.find('(').unwrap_or(0)..]).1;
                let ends = match gives {
                    "V" => Ins::Return,
                    gives if wide(gives) => Ins::ReturnWide,
                    _ => Ins::ReturnValue,
                };
                self.methods[id as usize].code = vec![Ins::Native, ends];
                return Ok(());
            }
            // No library can be loaded that has it.
            let throw = self.native_missing(m.class, &m.name);
            self.methods[id as usize].code = vec![Ins::Call(throw)];
            return Ok(());
        }
        if self.own_native(id) {
            return Ok(());
        }
        let without = self.without_prefix(id);
        let is_replaced = self.not_native.contains(&*m.name);
        if let Some(code) =
            self.native(&m.name).filter(|_| !is_replaced && !self.runs_itself(&m)).or_else(|| self.native(&without?))
        {
            let to = &mut self.methods[id as usize];
            // The most that it names, where eight besides its arguments aren't enough.
            let named = code.iter().filter_map(|i| match i {
                Ins::Local(n) | Ins::SetLocal(n) | Ins::Inc(n, _) => Some(*n as u32 + 1),
                Ins::LocalWide(n) | Ins::SetLocalWide(n) => Some(*n as u32 + 2),
                _ => None,
            });
            to.locals = named.max().unwrap_or(0).max(to.locals + 8);
            to.code = code;
            return Ok(());
        }
        if !self.proxies.is_empty() && self.of_proxy(id)? {
            return Ok(());
        }
        let file = self.classes[m.class as usize].file.clone().expect("only a class file's method has no code yet");
        let Some(code) = &file.methods[m.member.expect("the same") as usize].code else {
            // A handle for `super` can lead to it on OpenJ9: HotSpot makes none.
            let is_openj9 = match self.flavour {
                Flavour::OpenJ9 => true,
                Flavour::HotSpot | Flavour::Art => false,
            };
            if m.flags & ABSTRACT != 0 && is_openj9 {
                let throw = self.thrower("java/lang/AbstractMethodError", Some(m.name.to_string()));
                self.methods[id as usize].code = vec![Ins::Call(throw)];
                return Ok(());
            }
            let what = if m.flags & NATIVE != 0 { "native" } else { "abstract" };
            return stop(format!("the {what} method {}", m.name));
        };
        // A constructor that stores to a final field ends with a fence, so that who gets the object sees it (JLS 17.5). So
        // HotSpot's compilers have it; for OpenJ9 it is enough that the class has one. HotSpot's interpreter has a barrier
        // before each return, see `ends_behind_stores`.
        // Strict fields are all set before the constructor above is called, and the fence is there: see `values.rs`.
        let strict = if self.has_values() && file.has_strict_fields() { STRICT } else { 0 };
        let finals = |of: u16| file.fields.iter().any(|f| f.flags & (FINAL | STATIC | strict) == FINAL | of);
        let is_constructor = m.name.contains(".<init>(");
        // On POWER HotSpot's barrier of a volatile store is before the next volatile load, so a constructor ends with one too if it
        // stores to such a field. Simple: of its own class.
        let volatile = || {
            let is = file.fields.iter().any(|f| f.flags & (VOLATILE | STATIC) == VOLATILE);
            let is_hotspot = match self.flavour {
                Flavour::HotSpot => true,
                Flavour::OpenJ9 | Flavour::Art => false,
            };
            is && is_hotspot && self.architecture == "ppc64le"
        };
        if let Some(all) = &code.dalvik {
            let (ins, at, handlers) = self.of_dalvik(&m, &file, code, all, finals(0) && is_constructor)?;
            let to = &mut self.methods[id as usize];
            (to.code, to.bytecode, to.handlers) = (ins, at, handlers);
            self.own_code_for(id, file.methods[m.member.expect("the same") as usize].in_place);
            return Ok(());
        }
        let asks = |f: &Member| f.flags & (FINAL | STATIC | strict) == FINAL || f.flags & VOLATILE != 0 && volatile();
        let stores = || {
            let is_not_hotspot = match self.flavour {
                Flavour::OpenJ9 | Flavour::Art => true,
                Flavour::HotSpot => false,
            };
            is_not_hotspot || stores_to(&file, &code.bytes, asks)
        };
        let at_end = (finals(0) || volatile()) && is_constructor && stores();
        let freeze = [at_end, strict != 0 && finals(strict) && is_constructor];
        let (ins, bytecode) =
            self.instructions(m.class, &file, &code.bytes, types(&m.name[m.name.find('(').unwrap_or(0)..]).1, freeze)?;
        let place = |b: u16| bytecode.partition_point(|x| *x < b) as u32;
        let mut handlers = Vec::new();
        for [from, to, at, class] in &code.handlers {
            let class = if *class == 0 { None } else { Some(file.text(*class)?.into()) };
            handlers.push(Handler { from: place(*from), to: place(*to), at: place(*at), class });
        }
        let to = &mut self.methods[id as usize];
        (to.code, to.bytecode, to.handlers) = (ins, bytecode, handlers);
        // Not in every JDK that has the method.
        self.own_code_for(id, file.methods[m.member.expect("the same") as usize].in_place);
        Ok(())
    }

    fn instructions(
        &mut self,
        class: u32,
        c: &ClassFile,
        b: &[u8],
        back: &str,
        [freeze, freeze_strict]: [bool; 2],
    ) -> Result<(Vec<Ins>, Vec<u16>), Stop> {
        let (mut code, mut from) = (Vec::new(), Vec::new());
        let first_switch = self.switches.len();
        let mut at = 0;
        const IFS: [If; 6] = [If::Eq, If::Ne, If::Lt, If::Ge, If::Gt, If::Le];
        const TYPES: [Ty; 4] = [Ty::Int, Ty::Long, Ty::Float, Ty::Double];
        let byte = |i: usize| b.get(i).copied().unwrap_or(0);
        let two = |i: usize| (byte(i) as u16) << 8 | byte(i + 1) as u16;
        let four = |i: usize| ((two(i) as u32) << 16 | two(i + 2) as u32) as i32;
        // How many objects of the class above are being made for the constructor's own use.
        let mut others = 0;
        let mut ends = false;
        while at < b.len() {
            let op = byte(at);
            // Only code that nobody has verified.
            if length(b, at).is_none() && op < 0xca {
                code.push(self.refuse(format!("an instruction of {} that isn't whole, at {at},", c.name)));
                from.push(at as u16);
                break;
            }
            ends = matches!(op, 0xa7 | 0xa9..=0xb1 | 0xbf | 0xc8) || op == 0xc4 && byte(at + 1) == 0xa9;
            let to = || (at as i32 + two(at + 1) as i16 as i32) as u32;
            // Long and double are the second and the fourth of the five kinds of local.
            let get = |k: u8, i: u16| if k == 1 || k == 3 { Ins::LocalWide(i) } else { Ins::Local(i) };
            let set = |k: u8, i: u16| if k == 1 || k == 3 { Ins::SetLocalWide(i) } else { Ins::SetLocal(i) };
            // Each is one instruction, but for what value classes add to it.
            if self.has_values() && matches!(op, 0xa5 | 0xa6 | 0xc2) {
                code.extend(match op {
                    0xc2 => vec![Ins::Dup(1, 0), Ins::Call(self.has_a_monitor())],
                    _ => vec![Ins::Call(self.same_values())],
                });
                from.resize(code.len(), at as u16);
            }
            if freeze_strict && op == 0xbb && c.text(two(at + 1))? == c.super_name {
                others += 1;
            } else if freeze_strict && op == SPECIAL {
                let (of, name, _) = c.member(two(at + 1))?;
                match others {
                    _ if name != "<init>" || of != c.super_name => {}
                    0 => {
                        code.push(Ins::StoreFence(crate::memory::hotspot::Stays::Final));
                        from.push(at as u16);
                    }
                    _ => others -= 1,
                }
            }
            let (ins, size) = match op {
                0x00 => (Ins::Pop(0), 1),
                0x01 => (Ins::Const(0), 1),
                0x02..=0x08 => (Ins::Const(op as i64 - 3), 1),
                0x09 | 0x0a => (Ins::ConstWide(op as i64 - 9), 1),
                0x0b..=0x0d => (Ins::Const(((op - 0x0b) as f32).to_bits() as i64), 1),
                0x0e | 0x0f => (Ins::ConstWide(((op - 0x0e) as f64).to_bits() as i64), 1),
                0x10 => (Ins::Const(byte(at + 1) as i8 as i64), 2),
                0x11 => (Ins::Const(two(at + 1) as i16 as i64), 3),
                0x12..=0x14 => {
                    let i = if op == 0x12 { byte(at + 1) as u16 } else { two(at + 1) };
                    let ins = self.constant(class, c, i)?.0;
                    (ins, if op == 0x12 { 2 } else { 3 })
                }
                0x15..=0x19 => (get(op - 0x15, byte(at + 1) as u16), 2),
                0x1a..=0x2d => (get((op - 0x1a) / 4, ((op - 0x1a) % 4) as u16), 1),
                0x2e..=0x35 => {
                    use Element::*;
                    (Ins::GetElement([Int, Wide, Int, Wide, Reference, Byte, Char, Short][op as usize - 0x2e]), 1)
                }
                0x36..=0x3a => (set(op - 0x36, byte(at + 1) as u16), 2),
                0x3b..=0x4e => (set((op - 0x3b) / 4, ((op - 0x3b) % 4) as u16), 1),
                0x4f..=0x56 => {
                    use Element::*;
                    (Ins::PutElement([Int, Wide, Int, Wide, Reference, Byte, Char, Short][op as usize - 0x4f]), 1)
                }
                0x57 | 0x58 => (Ins::Pop(op - 0x56), 1),
                0x59..=0x5b => (Ins::Dup(1, op - 0x59), 1),
                0x5c..=0x5e => (Ins::Dup(2, op - 0x5c), 1),
                0x5f => (Ins::Swap, 1),
                0x60..=0x73 => {
                    let what = [Do::Add, Do::Sub, Do::Mul, Do::Div, Do::Rem][(op as usize - 0x60) / 4];
                    (Ins::Do(TYPES[op as usize % 4], what), 1)
                }
                0x74..=0x77 => (Ins::Neg(TYPES[op as usize % 4]), 1),
                0x78..=0x83 => {
                    let what = [Do::Shl, Do::Shr, Do::Ushr, Do::And, Do::Or, Do::Xor][(op as usize - 0x78) / 2];
                    (Ins::Do(TYPES[op as usize % 2], what), 1)
                }
                0x84 => (Ins::Inc(byte(at + 1) as u16, byte(at + 2) as i8 as i16), 3),
                0x85..=0x90 => {
                    let (i, j) = ((op as usize - 0x85) / 3, (op as usize - 0x85) % 3);
                    (Ins::Convert(TYPES[i], TYPES[j + (j >= i) as usize]), 1)
                }
                0x91..=0x93 => (Ins::Narrow([Narrow::Byte, Narrow::Char, Narrow::Short][op as usize - 0x91]), 1),
                0x94 => (Ins::Compare(Ty::Long, 0), 1),
                0x95 | 0x96 => (Ins::Compare(Ty::Float, if op == 0x95 { -1 } else { 1 }), 1),
                0x97 | 0x98 => (Ins::Compare(Ty::Double, if op == 0x97 { -1 } else { 1 }), 1),
                0x99..=0x9e => (Ins::If(IFS[op as usize - 0x99], to()), 3),
                0x9f..=0xa4 => (Ins::IfTwo(IFS[op as usize - 0x9f], to()), 3),
                0xa5 | 0xa6 if self.has_values() => (Ins::If(IFS[0xa6 - op as usize], to()), 3),
                0xa5 | 0xa6 => (Ins::IfTwo(IFS[op as usize - 0xa5], to()), 3),
                0xa7 => (Ins::Goto(to()), 3),
                0xa8 => (Ins::Jsr(to()), 3),
                0xa9 => (Ins::Ret(byte(at + 1) as u16), 2),
                0xc6 | 0xc7 => (Ins::If(IFS[op as usize - 0xc6], to()), 3),
                0xaa | 0xab => {
                    let p = (at + 4) & !3;
                    let to = |i: usize| (at as i32 + four(i)) as u32;
                    let (cases, size): (Vec<_>, usize) = if op == 0xaa {
                        let (low, n) = (four(p + 4), (four(p + 8) as i64 - four(p + 4) as i64 + 1) as usize);
                        ((0..n).map(|i| (low.wrapping_add(i as i32), to(p + 12 + 4 * i))).collect(), 12 + 4 * n)
                    } else {
                        let n = four(p + 4) as usize;
                        ((0..n).map(|i| (four(p + 8 + 8 * i), to(p + 12 + 8 * i))).collect(), 8 + 8 * n)
                    };
                    self.switches.push(Switch { other: to(p), cases });
                    (Ins::Switch(self.switches.len() as u32 - 1), p - at + size)
                }
                0xac => match back {
                    "I" => (Ins::ReturnValue, 1),
                    _ => (Ins::ReturnCut(Element::of(back)), 1),
                },
                0xae | 0xb0 => (Ins::ReturnValue, 1),
                0xad | 0xaf => (Ins::ReturnWide, 1),
                0xb1 => (Ins::Return, 1),
                0xb2..=0xb5 => {
                    let (class, name, descriptor) = c.member(two(at + 1))?;
                    let ins = asked_field(op, class, name, descriptor);
                    (self.refer(ins), 3)
                }
                0xb6..=0xb9 => {
                    let (class, name, descriptor) = c.member(two(at + 1))?;
                    let as_interfaces = Some(matches!(c.get(two(at + 1))?, Const::Pair(11, ..)));
                    let (class, name) = (class.into(), format!("{name}{descriptor}"));
                    (self.refer(Ref::Method { op, class, name, as_interfaces }), if op == 0xb9 { 5 } else { 3 })
                }
                0xba => (self.dynamic(class, c, two(at + 1))?, 5),
                0xbb => (self.refer(Ref::New(c.text(two(at + 1))?.into())), 3),
                0xbc => {
                    let of = ["Z", "C", "F", "D", "B", "S", "I", "J"].get((byte(at + 1) as usize).wrapping_sub(4));
                    (self.refer(Ref::NewArray(format!("[{}", of.unwrap_or(&"?")))), 2)
                }
                0xbd => (self.refer(Ref::NewArray(format!("[{}", descriptor_of(c.text(two(at + 1))?)))), 3),
                0xbe => (Ins::Length, 1),
                0xbf => (Ins::Throw, 1),
                0xc0 => (self.refer(Ref::Cast(c.text(two(at + 1))?.into())), 3),
                0xc1 => (self.refer(Ref::InstanceOf(c.text(two(at + 1))?.into())), 3),
                0xc2 => (Ins::Enter, 1),
                0xc3 => (Ins::Leave, 1),
                0xc4 => {
                    // The bytecode after it, with an index of two bytes.
                    let (op, i) = (byte(at + 1), two(at + 2));
                    match op {
                        0x15..=0x19 => (get(op - 0x15, i), 4),
                        0x36..=0x3a => (set(op - 0x36, i), 4),
                        0x84 => (Ins::Inc(i, two(at + 4) as i16), 6),
                        0xa9 => (Ins::Ret(i), 4),
                        _ => (self.refuse(format!("the wide bytecode {op:#04x}")), 4),
                    }
                }
                0xc5 => (self.refer(Ref::NewArrays(c.text(two(at + 1))?.into(), byte(at + 3))), 4),
                0xc9 => (Ins::Jsr((at as i32 + four(at + 1)) as u32), 5),
                0xc8 => (Ins::Goto((at as i32 + four(at + 1)) as u32), 5),
                _ => (self.refuse(format!("the bytecode {op:#04x}")), 1),
            };
            if freeze && ins == Ins::Return {
                code.push(Ins::StoreFence(crate::memory::hotspot::Stays::Final));
                from.push(at as u16);
            }
            code.push(ins);
            from.push(at as u16);
            at += size;
        }
        if !ends {
            code.push(self.refuse(format!("what follows the last instruction of a method of {}", c.name)));
            from.push(at as u16);
        }
        // Jumps were to places in the bytes.
        let place = |to: &mut u32| {
            let p = from.partition_point(|f| (*f as u32) < *to);
            if from.get(p).is_none_or(|f| *f as u32 != *to) {
                return stop(format!("a jump in {} to the middle of a bytecode", c.name));
            }
            *to = p as u32;
            Ok(())
        };
        for i in &mut code {
            if let Ins::If(_, to) | Ins::IfTwo(_, to) | Ins::Goto(to) | Ins::Jsr(to) = i {
                place(to)?;
            }
        }
        for s in &mut self.switches[first_switch..] {
            place(&mut s.other)?;
            s.cases.iter_mut().try_for_each(|c| place(&mut c.1))?;
        }
        Ok((code, from))
    }

    /// An invokedynamic. What javac makes for joined texts, lambdas, records and switches is made here, without
    /// `java.lang.invoke`; for any other the JDK is asked.
    pub(crate) fn dynamic(&mut self, id: u32, c: &ClassFile, i: u16) -> Result<Ins, Stop> {
        let (bootstrap, name) = c.pair(i)?;
        let (name, descriptor) = c.pair(name)?;
        let (name, descriptor) = (c.text(name)?, c.text(descriptor)?);
        let Some((handle, rest)) = c.bootstraps.get(bootstrap as usize) else {
            return stop("an invokedynamic without its bootstrap");
        };
        let general = Ref::Site { class: id, index: i };
        let Const::Pair(15, kind, of) = *c.get(*handle)? else { return Ok(self.refer(general)) };
        let (factory, how, takes) = c.member(of)?;
        let (captured, made) = types(descriptor);
        // Each of them has the same first three.
        const LOOKUP: &str = "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/invoke/";
        let takes = takes.strip_prefix(LOOKUP).filter(|_| kind == 6).unwrap_or("");
        // The classes that would be made here are in none of the program's own loaders: for those the JDK makes them.
        if self.loader_of(id) > 0 {
            return Ok(self.refer(general));
        }
        // Another order, number or kind of arguments than those that javac gives is for the JDK to judge.
        let text = |i: u16, tag: u8| match c.get(i) {
            Ok(Const::Text(t, _)) if *t == tag => c.text(i).ok(),
            _ => None,
        };
        let handle = |i: u16| match c.get(i) {
            Ok(Const::Pair(15, kind, of)) => Some((*kind, *of)),
            _ => None,
        };
        const TEXT: &str = "Ljava/lang/String;";
        match (factory, how, takes) {
            (
                "java/lang/invoke/StringConcatFactory",
                "makeConcatWithConstants",
                "MethodType;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
            ) => {
                let all: Option<Vec<_>> = rest.iter().map(|r| text(*r, 8)).collect();
                let Some([recipe, constants @ ..]) = all.as_deref() else { return Ok(self.refer(general)) };
                let has = |mark| recipe.matches(mark).count();
                // It makes no more than a method with 200 arguments.
                let fits = has('\u{1}') == captured.len() && has('\u{2}') == constants.len();
                if !fits || slots(&captured) > 200 || made != TEXT {
                    return Ok(self.refer(general));
                }
                Ok(Ins::Call(self.joining(&captured, recipe, constants)))
            }
            (
                "java/lang/invoke/LambdaMetafactory",
                "metafactory",
                "MethodType;Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/CallSite;",
            ) => {
                let &[erased, of, checked] = &rest[..] else { return Ok(self.refer(general)) };
                let (Some(erased), Some((kind, target)), Some(checked)) = (text(erased, 16), handle(of), text(checked, 16))
                else {
                    return Ok(self.refer(general));
                };
                // A lambda's own types may say more than its interface's, but not something else.
                let same = |(a, b): (&&str, &&str)| a == b || descends(a) && descends(b);
                let ((a, x), (b, y)) = (types(erased), types(checked));
                if !made.starts_with('L') || a.len() != b.len() || !a.iter().zip(&b).all(same) || !same((&x, &y)) {
                    return Ok(self.refer(general));
                }
                let as_interfaces = matches!(c.get(target)?, Const::Pair(11, ..));
                let (class, target, d) = c.member(target)?;
                Ok(self.refer(Ref::Lambda {
                    interface: class_in(made).into(),
                    method: format!("{name}{erased}"),
                    checked: checked.into(),
                    captured: captured.iter().map(|s| s.to_string()).collect(),
                    kind: kind as u8,
                    as_interfaces,
                    class: class.into(),
                    target: format!("{target}{d}"),
                    site: (id, i),
                }))
            }
            (
                "java/lang/runtime/ObjectMethods",
                "bootstrap",
                "TypeDescriptor;Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/invoke/MethodHandle;)Ljava/lang/Object;",
            ) => {
                let [of, names, getters @ ..] = &rest[..] else { return Ok(self.refer(general)) };
                let itself = descriptor_of(&c.name);
                let is_right = match name {
                    "equals" => *descriptor == format!("({itself}Ljava/lang/Object;)Z"),
                    "hashCode" => *descriptor == format!("({itself})I"),
                    "toString" => *descriptor == format!("({itself}){TEXT}"),
                    _ => false,
                };
                let getter = |r: &u16| handle(*r).filter(|h| h.0 == 1).and_then(|h| c.member(h.1).ok());
                let fields: Option<Vec<_>> = getters.iter().map(getter).collect();
                let Some(fields) = fields.filter(|_| is_right) else { return Ok(self.refer(general)) };
                let names_are = fields.iter().map(|f| f.1).collect::<Vec<_>>().join(";");
                let is_own = text(*of, 7) == Some(&c.name) && fields.iter().all(|f| f.0 == c.name);
                if !is_own || text(*names, 8) != Some(&names_are) {
                    return Ok(self.refer(general));
                }
                Ok(Ins::Call(self.of_record(c, name, &fields)))
            }
            (
                "java/lang/runtime/SwitchBootstraps",
                "typeSwitch",
                "MethodType;[Ljava/lang/Object;)Ljava/lang/invoke/CallSite;",
            ) if matches!(captured[..], [on, "I"] if descends(on)) && made == "I" => {
                let mut labels = Vec::new();
                for r in rest {
                    labels.push(match c.get(*r)? {
                        Const::Text(7, _) => Ref::InstanceOf(c.text(*r)?.into()),
                        Const::Text(8, _) => Ref::Text(c.text(*r)?.into()),
                        _ => return Ok(self.refer(general)),
                    });
                }
                Ok(self.refer(Ref::Switch { on: captured[0].into(), labels, site: (id, i) }))
            }
            _ => Ok(self.refer(general)),
        }
    }

    /// The method for an array of arrays, so many levels of it made at once: its arguments are their sizes.
    fn arrays(&mut self, class: &str, levels: u8) -> u32 {
        let name = format!("new {class} of {levels} sizes");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let n = levels as u16;
        let mut code: Vec<Ins> = (0..n).flat_map(|i| [Ins::Local(i), Ins::CheckSize(i)]).collect();
        self.array_level(class, 0, n, &mut code);
        code.push(Ins::ReturnValue);
        self.made(&name, n as u32, 3 * n as u32, code)
    }

    /// Leaves the array of one level, filled with those of the next.
    fn array_level(&mut self, class: &str, level: u16, n: u16, code: &mut Vec<Ins>) {
        code.extend([Ins::Local(level), self.refer(Ref::NewArray(class.into()))]);
        if level + 1 == n {
            return;
        }
        let (array, i) = (n + level, 2 * n + level);
        code.extend([Ins::SetLocal(array), Ins::Const(0), Ins::SetLocal(i)]);
        let again = code.len() as u32;
        code.extend([Ins::Local(i), Ins::Local(level), Ins::IfTwo(If::Ge, 0), Ins::Local(array), Ins::Local(i)]);
        self.array_level(&class[1..], level + 1, n, code);
        code.extend([Ins::PutElement(Element::Reference), Ins::Inc(i, 1), Ins::Goto(again)]);
        code[again as usize + 2] = Ins::IfTwo(If::Ge, code.len() as u32);
        code.push(Ins::Local(array));
    }

    /// A record's equals, hashCode or toString: the JDK makes them with method handles, field by field.
    fn of_record(&mut self, c: &ClassFile, what: &str, fields: &[(&str, &str, &str)]) -> u32 {
        let name = format!("{what} of the record {}", c.name);
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let get = |j: &mut Jvm, (class, name, descriptor): &(&str, &str, &str)| {
            let (class, name, descriptor) = (class.to_string(), name.to_string(), descriptor.to_string());
            j.refer(Ref::Field { op: 0xb4, class, name, descriptor })
        };
        // The class whose static hashCode and compare are for this type.
        let of = |d: &str| match d {
            "I" => "Integer",
            "J" => "Long",
            "F" => "Float",
            "D" => "Double",
            "Z" => "Boolean",
            "B" => "Byte",
            "C" => "Character",
            "S" => "Short",
            _ => "",
        };
        let mut code = Vec::new();
        let mut arguments = 1;
        match what {
            "toString" => {
                let own = c.outer.as_ref().and_then(|o| o.1.as_deref());
                let simple = own.unwrap_or_else(|| c.name.rsplit('/').next().unwrap_or(""));
                let all: Vec<_> = fields.iter().map(|f| format!("{}=\u{1}", f.1)).collect();
                for f in fields {
                    code.extend([Ins::Local(0), get(self, f)]);
                }
                let types: Vec<&str> = fields.iter().map(|f| f.2).collect();
                code.push(Ins::Call(self.joining(&types, &format!("{simple}[{}]", all.join(", ")), &[])));
            }
            "hashCode" => {
                code.push(Ins::Const(0));
                for f in fields {
                    code.extend([Ins::Const(31), Ins::Do(Ty::Int, Do::Mul), Ins::Local(0), get(self, f)]);
                    let hash = match of(f.2) {
                        "" => call(STATICALLY, "java/util/Objects", "hashCode(Ljava/lang/Object;)I"),
                        class => call(STATICALLY, &format!("java/lang/{class}"), &format!("hashCode({})I", f.2)),
                    };
                    code.extend([self.refer(hash), Ins::Do(Ty::Int, Do::Add)]);
                }
            }
            _ => {
                arguments = 2;
                code.extend([Ins::Local(1), self.refer(Ref::InstanceOf(c.name.clone())), Ins::If(If::Eq, 0)]);
                // The JDK puts each component's test around those before it.
                for f in fields.iter().rev() {
                    code.extend([Ins::Local(0), get(self, f), Ins::Local(1), get(self, f)]);
                    let (same, c) = match of(f.2) {
                        "" => (
                            call(STATICALLY, "java/util/Objects", "equals(Ljava/lang/Object;Ljava/lang/Object;)Z"),
                            If::Eq,
                        ),
                        class => {
                            (call(STATICALLY, &format!("java/lang/{class}"), &format!("compare({0}{0})I", f.2)), If::Ne)
                        }
                    };
                    code.extend([self.refer(same), Ins::If(c, 0)]);
                }
                code.extend([Ins::Const(1), Ins::ReturnValue]);
                let no = code.len() as u32;
                for i in &mut code {
                    if let Ins::If(_, to) = i {
                        *to = no;
                    }
                }
                code.push(Ins::Const(0));
            }
        }
        code.push(Ins::ReturnValue);
        self.made(&name, arguments, arguments, code)
    }

    /// Which label from a place on fits an object: the number of them all if none, -1 for null.
    fn type_switch(&mut self, labels: &[Ref]) -> u32 {
        let name = format!("a switch on {labels:?}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let mut code = vec![Ins::Local(0), Ins::If(If::Ne, 4), Ins::Const(-1), Ins::ReturnValue];
        let n = labels.len() as i64;
        for (i, l) in (0..).zip(labels) {
            let next = code.len() as u32 + if matches!(l, Ref::Text(_)) { 9 } else { 8 };
            code.extend([Ins::Local(1), Ins::Const(i), Ins::IfTwo(If::Gt, next)]);
            if let Ref::Text(_) = l {
                let equals = self.refer(call(VIRTUAL, "java/lang/String", "equals(Ljava/lang/Object;)Z"));
                code.extend([self.refer(l.clone()), Ins::Local(0), equals]);
            } else {
                code.extend([Ins::Local(0), self.refer(l.clone())]);
            }
            code.extend([Ins::If(If::Eq, next), Ins::Const(i), Ins::ReturnValue]);
        }
        code.extend([Ins::Const(n), Ins::ReturnValue]);
        self.made(&name, 2, 2, code)
    }

    /// The method that fills an array of trace elements for an exception: the array, and the exception. One for all of
    /// them, which asks for each frame's own: a program that throws from ever new stacks makes no code by that.
    pub(crate) fn trace_elements(&mut self) -> u32 {
        const NAME: &str = "the trace of an exception";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        // Local 2: the place.
        let mut code = Code::new(&[Ins::Const(0), Ins::SetLocal(2)]);
        code.mark(0).add(&[Ins::Local(0), Ins::Local(2), Ins::Local(1), Ins::TraceElement]);
        code.add(&[Ins::If(If::Eq, label(1)), Ins::Inc(2, 1), Ins::Goto(label(0))]);
        let code = code.mark(1).add(&[Ins::Return]).end();
        self.made(NAME, 2, 3, code)
    }

    /// The method that fills the element of a trace for a frame in this method at this instruction: the array, and the
    /// place in it. It leaves 1. A program that throws again and again does so at the same places.
    pub(crate) fn trace_element(&mut self, m: u32, at: u32) -> u32 {
        const ELEMENT: &str = "java/lang/StackTraceElement";
        let put = |j: &mut Jvm, name: &str, descriptor: &str| {
            let (class, name, descriptor) = (ELEMENT.into(), name.into(), descriptor.into());
            j.refer(Ref::Field { op: 0xb5, class, name, descriptor })
        };
        const STRING: &str = "Ljava/lang/String;";
        let key = format!("the trace element of {m} at {at}");
        if let Some(m) = self.method_names.get(key.as_str()) {
            return *m;
        }
        let element = [Ins::Local(0), Ins::Local(1), Ins::GetElement(Element::Reference)];
        let mut code = Vec::new();
        let told = self.frame_told(m, at);
        let (loader, line, of_app) = (told.loader, told.line, told.app);
        let texts = [
            ("declaringClass", Some(told.class)),
            ("methodName", Some(told.method)),
            ("fileName", told.source),
            ("moduleName", told.module),
            ("moduleVersion", told.version),
            ("classLoaderName", told.app.then(|| "app".to_string())),
        ];
        let m = self.methods[m as usize].class;
        for (field, text) in texts {
            let Some(text) = text else { continue };
            if self.flavour == Flavour::Art && matches!(field, "moduleName" | "moduleVersion" | "classLoaderName") {
                continue;
            }
            let text = self.refer(Ref::Text(text));
            code.extend(element);
            code.extend([text, put(self, field, STRING)]);
        }
        if loader != 0 && self.flavour != Flavour::Art {
            let field = if self.has_semerus_library() { "classLoaderName" } else { "name" };
            let name = self.get("java/lang/ClassLoader", field, STRING);
            code.extend(element);
            code.extend([Ins::Const(loader), name, put(self, "classLoaderName", STRING)]);
        }
        // From the class the JDK's code finds what of this isn't worth showing.
        let class = Ins::Const(self.mirror(m));
        let line = ("lineNumber", "I", Ins::Const(line));
        let of_class = ("declaringClassObject", "Ljava/lang/Class;", class);
        let named = Ins::Const((loader != 0 && !self.is_builtin(loader)) as i64);
        let versioned = Ins::Const((of_app || loader != 0 && !self.is_platforms(loader)) as i64);
        let shows = [("includeClassLoaderName", "Z", named), ("includeModuleVersion", "Z", versioned)];
        let fields = match self.flavour {
            Flavour::Art => vec![line],
            _ if self.has_semerus_library() => [&[line][..], &shows].concat(),
            Flavour::HotSpot | Flavour::OpenJ9 => vec![line, of_class],
        };
        for (field, d, v) in fields {
            code.extend(element);
            code.extend([v, put(self, field, d)]);
        }
        code.extend([Ins::Const(1), Ins::ReturnValue]);
        self.made_for(key, "an element of an exception's trace", 2, 2, code)
    }

    /// The method of a place in an array, how many are wanted, whether only classes are, the array, a kept trace and
    /// a place in it: it puts the trace's frames from that place on into the array, and answers the place after the
    /// last. One for all walks, which asks for each frame's own.
    pub(crate) fn walked_on_art(&mut self) -> u32 {
        const NAME: &str = "the frames of a trace for a walk";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        // Locals 6: the place in the array; 5 goes on as the place in the trace.
        let mut code = Code::new(&[Ins::Local(0), Ins::SetLocal(6)]);
        code.mark(0).add(&[Ins::Local(6), Ins::Local(0), Ins::Do(Ty::Int, Do::Sub), Ins::Local(1)]);
        code.add(&[Ins::IfTwo(If::Ge, label(1)), Ins::Local(6), Ins::Local(3), Ins::Length]);
        code.add(&[Ins::IfTwo(If::Ge, label(1))]);
        code.add(&[Ins::Local(3), Ins::Local(6), Ins::Local(2), Ins::Local(4), Ins::Local(5), Ins::WalkedFrame]);
        code.add(&[Ins::If(If::Eq, label(1)), Ins::Inc(6, 1), Ins::Inc(5, 1), Ins::Goto(label(0))]);
        let code = code.mark(1).add(&[Ins::Local(6), Ins::ReturnValue]).end();
        self.made(NAME, 6, 7, code)
    }

    /// The method of an array, a place in it and whether only classes are wanted, that puts the frame of this method
    /// at this instruction there: its class, or what a `StackFrameInfo` that is there already says. Answers 1.
    pub(crate) fn walked_frame_on_art(&mut self, m: u32, at: u32) -> u32 {
        const FRAME: &str = "java/lang/StackFrameInfo";
        const TEXT: &str = "Ljava/lang/String;";
        const TYPE: &str = "Ljava/lang/invoke/MethodType;";
        let key = format!("the frame of {m} at {at} for a walk");
        if let Some(m) = self.method_names.get(key.as_str()) {
            return *m;
        }
        let told = self.frame_told(m, at);
        let of = self.methods[m as usize].clone();
        let mirror = Ins::Const(self.mirror(of.class));
        let mut code = Code::new(&[Ins::Local(2), Ins::If(If::Eq, label(0))]);
        code.add(&[Ins::Local(0), Ins::Local(1), mirror, Ins::PutElement(Element::Reference)]);
        code.add(&[Ins::Const(1), Ins::ReturnValue]).mark(0);
        code.add(&[Ins::Local(0), Ins::Local(1), Ins::GetElement(Element::Reference), Ins::SetLocal(3)]);
        let pc = of.bytecode.get(at as usize).map_or(-1, |b| *b as i64);
        // Without a line it is the place in the code. The name here is the file's alone, unlike that in a trace.
        let line = if told.line == -1 { pc } else { told.line };
        let source = self.classes[of.class as usize].file.as_ref().and_then(|f| f.source.clone());
        let source = source.map_or(Ins::Const(0), |s| self.refer(Ref::Text(s)));
        let method = self.refer(Ref::Text(told.method));
        let descriptor = of.name[of.name.find('(').unwrap_or(0)..].to_string();
        let makes =
            "fromMethodDescriptorString(Ljava/lang/String;Ljava/lang/ClassLoader;)Ljava/lang/invoke/MethodType;";
        let makes = self.refer(call(STATICALLY, "java/lang/invoke/MethodType", makes));
        let of_type = [self.refer(Ref::Text(descriptor)), Ins::Const(told.loader), makes];
        code.add(&[Ins::Local(3), mirror, self.put(FRAME, "declaringClass", "Ljava/lang/Class;"), Ins::Local(3)]);
        code.add(&of_type).add(&[self.put(FRAME, "methodType", TYPE)]);
        code.add(&[Ins::Local(3), method, self.put(FRAME, "methodName", TEXT)]);
        code.add(&[Ins::Local(3), source, self.put(FRAME, "fileName", TEXT)]);
        code.add(&[Ins::Local(3), Ins::Const(line), self.put(FRAME, "lineNumber", "I")]);
        code.add(&[Ins::Local(3), Ins::Const(pc), self.put(FRAME, "bci", "I")]);
        let code = code.add(&[Ins::Const(1), Ins::ReturnValue]).end();
        self.made_for(key, "a frame for a walk", 3, 4, code)
    }

    /// What a trace says of a method, at one of its instructions.
    pub(crate) fn frame_told(&self, method: u32, at: u32) -> FrameTold {
        let m = &self.methods[method as usize];
        let k = &self.classes[m.class as usize];
        let loader = self.loader_object(&k.name);
        let (module, version) = self.module_names(m.class);
        // A lambda's class is the JVM's own here, and is as the one that has the lambda.
        let host = k.name.split_once("$$Lambda").and_then(|(host, _)| self.class_names.get(host));
        let host = host.filter(|_| k.file.is_none()).map_or(k, |c| &self.classes[*c as usize]);
        FrameTold {
            // A hidden class has a number in its name, which is told after a slash.
            class: if k.is_hidden() { hidden_told(&shown(&k.name)) } else { shown(&k.name) },
            method: m.name[k.name.len() + 1..].split('(').next().unwrap_or("").to_string(),
            source: k.file.as_ref().and_then(|f| f.source.clone().or_else(|| self.named_by_dex(f, m))),
            line: if m.flags & NATIVE != 0 { -2 } else { self.line(m, at as usize).map_or(-1, |l| l as i64) },
            module,
            version,
            app: host.file.as_ref().is_some_and(|f| f.program) && loader == 0,
            loader: if loader == 0 { self.loader_of_module(m.class) } else { loader },
        }
    }

    /// What ART says in place of a source file's name that isn't known.
    fn named_by_dex(&self, file: &ClassFile, m: &Method) -> Option<String> {
        let (dex, member) = (file.dex.as_ref().filter(|_| self.flavour == Flavour::Art)?, m.member?);
        let number = file.methods[member as usize].code.as_ref()?.number;
        Some(format!("dex-id-{dex}-{number}"))
    }

    /// Texts are joined with the JDK's StringBuilder, as javac did it before Java 9.
    fn joining(&mut self, arguments: &[&str], recipe: &str, constants: &[&str]) -> u32 {
        let name = format!("joining {recipe:?} with {arguments:?} and {constants:?}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        const BUILDER: &str = "java/lang/StringBuilder";
        let append = |of: &str| call(VIRTUAL, BUILDER, &format!("append({of})Ljava/lang/StringBuilder;"));
        const STRING: &str = "Ljava/lang/String;";
        let mut code = vec![self.refer(Ref::New(BUILDER.into())), Ins::Dup(1, 0)];
        code.push(self.refer(call(SPECIAL, BUILDER, "<init>()V")));
        let (mut arguments_left, mut constants_left) = (arguments.iter(), constants.iter());
        let mut at = 0;
        let mut text = String::new();
        for ch in recipe.chars().map(Some).chain([None]) {
            match ch {
                Some('\u{2}') => text += constants_left.next().unwrap_or(&""),
                Some(ch) if ch != '\u{1}' => text.push(ch),
                _ => {
                    if !text.is_empty() {
                        code.push(self.refer(Ref::Text(std::mem::take(&mut text))));
                        code.push(self.refer(append(STRING)));
                    }
                    let Some(a) = ch.and(arguments_left.next()) else { continue };
                    code.push(if wide(a) { Ins::LocalWide(at) } else { Ins::Local(at) });
                    at += 1 + wide(a) as u16;
                    let of = match *a {
                        "B" | "S" => "I",
                        a if a.len() == 1 || a == STRING => a,
                        _ => "Ljava/lang/Object;",
                    };
                    code.push(self.refer(append(of)));
                }
            }
        }
        code.push(self.refer(call(VIRTUAL, BUILDER, "toString()Ljava/lang/String;")));
        code.push(Ins::ReturnValue);
        let n = slots(arguments);
        self.made(&name, n, n, code)
    }
}

pub(crate) fn primitive_letter(name: &str) -> &'static str {
    match name {
        "int" => "I",
        "long" => "J",
        "float" => "F",
        "double" => "D",
        "byte" => "B",
        "char" => "C",
        "short" => "S",
        "boolean" => "Z",
        _ => "V",
    }
}

pub(crate) struct FrameTold {
    pub class: String,
    pub method: String,
    pub source: Option<String>,
    /// -1: not known. -2: a native method.
    pub line: i64,
    pub module: Option<String>,
    pub version: Option<String>,
    /// Its loader is the JDK's for programs, which has no object of its own among the loaders here.
    pub app: bool,
    /// Another loader's object, or 0.
    pub loader: i64,
}

/// Whether a method of this class stores to one of its fields that are such, in any branch.
fn stores_to(c: &ClassFile, b: &[u8], is_such: impl Fn(&Member) -> bool) -> bool {
    let mut at = 0;
    while let Some(size) = length(b, at) {
        let index = || (b[at + 1] as u16) << 8 | b[at + 2] as u16;
        let is = |(of, name, descriptor): (&str, &str, &str)| {
            let field = c.fields.iter().find(|f| *f.name == *name && *f.descriptor == *descriptor);
            of == c.name && field.is_some_and(&is_such)
        };
        // A `putfield`.
        if b[at] == 0xb5 && c.member(index()).is_ok_and(is) {
            return true;
        }
        at += size;
    }
    false
}
