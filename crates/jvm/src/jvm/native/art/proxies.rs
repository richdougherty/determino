//! The classes of `java.lang.reflect.Proxy` on Android. The runtime makes them itself, with no class file: each method leads
//! straight to the handler.

use super::members::Refuses;
use crate::guest::{stop, Stop};
use crate::jvm::classfile::ClassFile;
use crate::jvm::link::{call, class_in, types, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::seen_by;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::reflect::box_of;
use crate::jvm::slots::Slots;
use crate::jvm::{Element, Handler, If, Ins, Jvm, Ref, Trouble};
use serde::{Deserialize, Serialize};
use Ins::*;

const PROXY: &str = "java/lang/reflect/Proxy";
const METHOD: &str = "java/lang/reflect/Method";
/// What the bytes of such a class begin with here, in the place of a class file's.
const PLACE: &[u8] = b"proxy\n";

/// The steps by which one is described. The last on the stack is its number.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Proxies {
    /// None yet: gives it.
    Begins,
    /// The class of an interface.
    Implements,
    /// The class of a method, and its place in that. Gives whether it is one that can be called on an object.
    Has,
    /// A class that the last of them may throw.
    Throws,
    /// Its name and its loader.
    Ends,
}

#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Proxy {
    /// As this JVM keeps it, with its loader.
    name: String,
    interfaces: Vec<u32>,
    /// The class that each is from, its place there, and what it may throw.
    methods: Vec<(u32, u32, Vec<u32>)>,
}

/// The parts of a class file.
#[derive(Default)]
struct Writer {
    count: u16,
    bytes: Vec<u8>,
}

impl Writer {
    fn add(&mut self, tag: u8, of: &[u8]) -> [u8; 2] {
        self.count += 1;
        self.bytes.push(tag);
        self.bytes.extend(of);
        self.count.to_be_bytes()
    }

    fn text(&mut self, text: &str) -> [u8; 2] {
        // Simple: names with characters that the file would have in another form than UTF-8 stay as they are.
        let of = [&(text.len() as u16).to_be_bytes()[..], text.as_bytes()].concat();
        self.add(1, &of)
    }

    fn class(&mut self, name: &str) -> [u8; 2] {
        let text = self.text(name);
        self.add(7, &text)
    }
}

impl Proxies {
    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots) -> Result<(), Trouble> {
        let mut pop = || slots.pop().expect("its operands");
        if self == Proxies::Begins {
            jvm.proxies.push(Proxy::default());
            slots.push(jvm.proxies.len() as i64 - 1);
            return Ok(());
        }
        let n = pop() as usize;
        match self {
            Proxies::Implements => {
                let c = jvm.mirrored(pop())?;
                jvm.proxies[n].interfaces.push(c);
            }
            Proxies::Has => {
                let slot = pop() as u32;
                let c = jvm.mirrored(pop())?;
                let of = jvm.classes[c as usize].file.as_ref().and_then(|f| f.methods.get(slot as usize));
                let calls = of.is_some_and(|m| m.flags & 0xa == 0);
                if calls {
                    jvm.proxies[n].methods.push((c, slot, vec![]));
                }
                slots.push(calls as i64);
            }
            Proxies::Throws => {
                let c = jvm.mirrored(pop())?;
                jvm.proxies[n].methods.last_mut().expect("one came before").2.push(c);
            }
            _ => {
                let loader = pop();
                let name = jvm.literal(pop())?.replace('.', "/");
                let loader = jvm.number_of_loader(loader)?;
                jvm.proxies[n].name = seen_by(loader, &name);
            }
        }
        Ok(())
    }
}

impl Jvm {
    pub(super) fn makes_proxies(&mut self) -> Vec<Ins> {
        // Name, interfaces, loader, methods, what each of those throws. Local 5: its number; 6: which; 7: a method, and what
        // it throws; 8: which of those.
        let class = self.get("java/lang/reflect/Executable", "declaringClass", "Ljava/lang/Class;");
        let slot = self.get("java/lang/reflect/Executable", "dexMethodIndex", "I");
        let next = |all: u16, i: u16, end: u32| [Local(i), Local(all), Length, IfTwo(self::If::Ge, label(end))];
        let proxies = Ins::Proxies;
        let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
        let mut code = Code::new(&[proxies(Proxies::Begins), SetLocal(5), Const(0), SetLocal(6)]);
        code.mark(0).add(&next(1, 6, 1)).add(&[Local(1), Local(6), GetElement(Element::Reference), Local(5)]);
        code.add(&[proxies(Proxies::Implements), Inc(6, 1), Goto(label(0))]).mark(1).add(&[Const(0), SetLocal(6)]);
        code.mark(2).add(&next(3, 6, 5)).add(&[Local(3), Local(6), GetElement(Element::Reference), SetLocal(7)]);
        code.add(&[Local(7), class, Local(7), slot, Local(5), proxies(Proxies::Has), If(self::If::Eq, label(4))]);
        code.add(&[Local(4), Local(6), GetElement(Element::Reference), SetLocal(7), Const(0), SetLocal(8)]);
        code.mark(3).add(&next(7, 8, 4)).add(&[Local(7), Local(8), GetElement(Element::Reference), Local(5)]);
        code.add(&[proxies(Proxies::Throws), Inc(8, 1), Goto(label(3))]).mark(4).add(&[Inc(6, 1), Goto(label(2))]);
        code.mark(5).add(&[
            Local(0),
            intern,
            SetLocal(0),
            Local(0),
            Local(2),
            Local(5),
            proxies(Proxies::Ends),
            Const(0),
            SetLocal(7),
        ]);
        code.add(&[Const(-1), SetLocal(6)]);
        let at = code.len();
        let mut code = code.end();
        let define = self.defines([2, 0, 7, 6, 5, 7]);
        code.extend(define.into_iter().map(|i| match i {
            If(how, to) => If(how, to + at),
            IfTwo(how, to) => IfTwo(how, to + at),
            Goto(to) => Goto(to + at),
            i => i,
        }));
        code
    }

    pub(crate) fn place_of_proxy(n: i64) -> Vec<u8> {
        [PLACE, &(n as u32).to_be_bytes()].concat()
    }

    /// A class without code: that is made as each method is first called.
    pub(crate) fn proxy_at(&self, bytes: &[u8]) -> Option<Result<ClassFile, Stop>> {
        let n = u32::from_be_bytes(bytes.strip_prefix(PLACE)?.try_into().ok()?);
        let p = self.proxies.get(n as usize)?;
        let mut w = Writer::default();
        let plain = crate::jvm::loaders::plain(&p.name).to_string();
        let mut out = [[0, 0x11], w.class(&plain), w.class(PROXY), (p.interfaces.len() as u16).to_be_bytes()].concat();
        for i in &p.interfaces {
            out.extend(w.class(&self.classes[*i as usize].name));
        }
        out.extend([0, 2]);
        for (name, ty) in [("interfaces", "[Ljava/lang/Class;"), ("throws", "[[Ljava/lang/Class;")] {
            out.extend([[0, 0x19], w.text(name), w.text(ty), [0, 0]].concat());
        }
        out.extend((p.methods.len() as u16 + 2).to_be_bytes());
        // A file's method is native or has code. Its flags are set right afterwards.
        let init = [w.text("<init>"), w.text("(Ljava/lang/reflect/InvocationHandler;)V"), [0, 0]].concat();
        out.extend([&[1, 1][..], &init].concat());
        out.extend([&[1, 8][..], &w.text("<clinit>"), &w.text("()V"), &[0, 0]].concat());
        for (c, slot, throws) in &p.methods {
            let m = &self.classes[*c as usize].file.as_ref().expect("it has methods").methods[*slot as usize];
            let flags = m.flags & !0x500 | 0x110;
            out.extend(
                [flags.to_be_bytes(), w.text(&m.name), w.text(&m.descriptor), [0, 1], w.text("Exceptions")].concat(),
            );
            out.extend((2 + 2 * throws.len() as u32).to_be_bytes());
            out.extend((throws.len() as u16).to_be_bytes());
            for t in throws {
                out.extend(w.class(&self.classes[*t as usize].name));
            }
        }
        out.extend([0, 0]);
        let head = [&[0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 61][..], &(w.count + 1).to_be_bytes(), &w.bytes].concat();
        Some(ClassFile::read(&[head, out].concat()).map(|mut file| {
            file.methods.iter_mut().for_each(|m| m.flags &= !0x100);
            file
        }))
    }

    /// The code of a method of such a class, if this is one.
    pub(crate) fn of_proxy(&mut self, id: u32) -> Result<bool, Stop> {
        let (c, slot) = (self.methods[id as usize].class, self.methods[id as usize].member);
        let Some((p, slot)) = self.proxies.iter().find(|p| p.name == *self.classes[c as usize].name).cloned().zip(slot)
        else {
            return Ok(false);
        };
        let class = p.name.clone();
        if slot < 2 {
            let code = match slot {
                0 => {
                    let init = "<init>(Ljava/lang/reflect/InvocationHandler;)V";
                    vec![Local(0), Local(1), self.refer(call(SPECIAL, PROXY, init)), Return]
                }
                _ => self.sets_up_proxy(&p, &class),
            };
            let to = &mut self.methods[id as usize];
            (to.code, to.locals) = (code, to.locals + 2);
            return Ok(true);
        }
        let (of, place, throws) = p.methods[slot as usize - 2].clone();
        let Some(m) = self.classes[of as usize].file.as_ref().map(|f| f.methods[place as usize].clone()) else {
            return stop("a method of a proxy that no class file has");
        };
        let seen = self.types_seen(of, &m.descriptor);
        let (takes, gives) = types(&seen);
        let wide = |d: &str| matches!(d, "J" | "D");
        let invoke = format!("invoke(L{PROXY};L{METHOD};[Ljava/lang/Object;)Ljava/lang/Object;");
        let flags = self.art_flags(of, &m);
        // These are the JVM's own steps, which may use what is private in the library.
        let object = [&self.method_object(of, place, METHOD, flags)[..], &[ReturnValue]].concat();
        let object = self.made(
            &format!("the method {place} of {} for its proxies", self.classes[of as usize].name),
            0,
            0,
            object,
        );
        let invoke = [Local(0), Local(1), Local(2), self.refer(call(STATICALLY, PROXY, &invoke)), ReturnValue];
        let invoke = self.made("the JVM's call of a proxy's handler", 3, 3, invoke.to_vec());
        let mut code = Code::new(&[Local(0), Call(object)]);
        if takes.is_empty() {
            code.add(&[Const(0)]);
        } else {
            code.add(&[Const(takes.len() as i64), self.refer(Ref::NewArray("[Ljava/lang/Object;".into()))]);
        }
        let mut local = 1;
        for (n, d) in (0..).zip(&takes) {
            code.add(&[Dup(1, 0), Const(n), if wide(d) { LocalWide(local) } else { Local(local) }]);
            if let Some((holder, _)) = box_of(d) {
                code.add(&[self.refer(call(STATICALLY, holder, &format!("valueOf({d})L{holder};")))]);
            }
            code.add(&[PutElement(Element::Reference)]);
            local += 1 + wide(d) as u16;
        }
        let from = code.len();
        code.add(&[Call(invoke)]);
        let (to, one) = (code.len(), local);
        code.add(&[SetLocal(one)]);
        let asks = [self.refer(Ref::Mirror(class.clone())), Const(slot as i64)];
        let refuses = [&[Local(one)][..], &asks, &[Ins::Objects(Refuses::Result)]].concat();
        match box_of(gives) {
            _ if gives == "V" => drop(code.add(&[Return])),
            None => {
                let is = self.refer(Ref::InstanceOf(class_in(gives).into()));
                code.add(&[Local(one), If(self::If::Eq, label(0)), Local(one), is, If(self::If::Ne, label(0))]);
                code.add(&refuses).mark(0).add(&[Local(one), ReturnValue]);
            }
            Some(_) => {
                for (n, from) in (1u32..).zip(crate::jvm::native::reflect::widens_to(gives)) {
                    let (holder, out) = box_of(from).expect("a primitive");
                    let is = self.refer(Ref::InstanceOf(holder.into()));
                    code.add(&[Local(one), is, If(self::If::Eq, label(n)), Local(one)]);
                    code.add(&[self.refer(call(VIRTUAL, holder, out))]);
                    let (is, to) =
                        (crate::jvm::native::reflect::type_of(from), crate::jvm::native::reflect::type_of(gives));
                    if is != to {
                        code.add(&[Convert(is, to)]);
                    }
                    code.add(&[if wide(gives) { ReturnWide } else { ReturnValue }]).mark(n);
                }
                code.add(&refuses);
            }
        }
        // What the method doesn't say that it throws comes within another.
        let at = code.len();
        code.add(&[SetLocal(one)]);
        let unchecked = ["java/lang/RuntimeException", "java/lang/Error"].map(String::from);
        let throws = throws.iter().map(|t| self.classes[*t as usize].name.to_string());
        for t in unchecked.into_iter().chain(throws).collect::<Vec<_>>() {
            code.add(&[Local(one), self.refer(Ref::InstanceOf(t)), If(self::If::Ne, label(99))]);
        }
        const WITHIN: &str = "java/lang/reflect/UndeclaredThrowableException";
        code.add(&[self.refer(Ref::New(WITHIN.into())), Dup(1, 0), Local(one)]);
        code.add(&[self.refer(call(SPECIAL, WITHIN, "<init>(Ljava/lang/Throwable;)V")), Throw]);
        code.mark(99).add(&[Local(one), Throw]);
        let to_code = &mut self.methods[id as usize];
        to_code.locals = one as u32 + 1;
        to_code.code = code.end();
        to_code.handlers.push(Handler { from, to, at, class: None });
        Ok(true)
    }

    /// Its two static fields.
    fn sets_up_proxy(&mut self, p: &Proxy, class: &str) -> Vec<Ins> {
        let array = |jvm: &mut Jvm, all: &[u32]| {
            let mut code = vec![Const(all.len() as i64), jvm.refer(Ref::NewArray("[Ljava/lang/Class;".into()))];
            for (n, c) in (0..).zip(all) {
                code.extend([Dup(1, 0), Const(n), Const(jvm.mirror(*c)), PutElement(Element::Reference)]);
            }
            code
        };
        let mut code = array(self, &p.interfaces);
        code.push(self.field_of(0xb3, class, "interfaces", "[Ljava/lang/Class;"));
        code.extend([Const(p.methods.len() as i64), self.refer(Ref::NewArray("[[Ljava/lang/Class;".into()))]);
        for (n, m) in (0..).zip(&p.methods) {
            code.extend([Dup(1, 0), Const(n)]);
            code.extend(array(self, &m.2));
            code.push(PutElement(Element::Reference));
        }
        code.extend([self.field_of(0xb3, class, "throws", "[[Ljava/lang/Class;"), Return]);
        code
    }
}
