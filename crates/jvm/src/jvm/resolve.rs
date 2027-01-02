//! Which field or method a class file's name stands for (JVMS 5.4.3 and 5.4.6), and what HotSpot throws, in its words,
//! if there is none, or if it isn't what it was when the program was compiled.
mod art;

use crate::jvm::classfile::ClassFile;
use crate::jvm::link::{call, types, INTERFACE, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::{package, plain, shown, Piece};
use crate::jvm::native::invoke::{method_shown, type_shown};
use crate::jvm::{Flavour, Ins, Jvm, Method, Ref, Trouble};

const CHANGED: &str = "java/lang/IncompatibleClassChangeError";
const ABSTRACT_CALLED: &str = "java/lang/AbstractMethodError";
const ACCESS: &str = "java/lang/IllegalAccessError";
const NO_FIELD: &str = "java/lang/NoSuchFieldError";
const NO_METHOD: &str = "java/lang/NoSuchMethodError";

pub(crate) const PUBLIC: u16 = 1;
const PRIVATE: u16 = 2;
pub(crate) const STATIC: u16 = 8;
const FINAL: u16 = 0x10;
pub(crate) const IS_INTERFACE: u16 = 0x200;
pub(crate) const ABSTRACT: u16 = 0x400;
/// A method that HotSpot makes for a class whose interfaces leave it without one: it throws. No class file has this flag.
pub(crate) const OVERPASS: u16 = 0x8000;

fn throws<T>(class: &'static str, message: String) -> Result<T, Trouble> {
    Err(Trouble::Throw(class, Some(message)))
}

/// Its name, and its descriptor.
fn parts(short: &str) -> (&str, &str) {
    short.split_at(short.find('(').unwrap_or(short.len()))
}

impl Jvm {
    pub(crate) fn shown_class(&self, c: u32) -> String {
        shown(&self.classes[c as usize].name)
    }

    pub(crate) fn is_interface(&self, c: u32) -> bool {
        self.classes[c as usize].flags & IS_INTERFACE != 0
    }

    /// `void A.b(int)`, as if it were this class's.
    pub(crate) fn external(&self, class: u32, short: &str) -> String {
        let ((name, descriptor), class) = (parts(short), self.shown_class(class));
        let (takes, gives) = types(descriptor);
        let takes: Vec<_> = takes.iter().map(|t| type_shown(t)).collect();
        format!("{} {class}.{name}({})", type_shown(gives), takes.join(", "))
    }

    /// OpenJ9 names the method by its class file, and where the two classes are from: its library says that, and with another
    /// library it is left out.
    fn no_method_on_openj9(
        &mut self,
        class: &'static str,
        by: Option<u32>,
        asked: u32,
        holder: u32,
        short: &str,
    ) -> Trouble {
        let named = format!("{}.{short}", plain(&self.classes[holder as usize].name));
        let Some(by) = by.filter(|_| self.has_semerus_library()) else { return Trouble::Throw(class, Some(named)) };
        const TEXT: &str = "Ljava/lang/String;";
        const CLASS: &str = "Ljava/lang/Class;";
        let name = format!("throw {class} of {named} of {asked} for {by}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return Trouble::Do(*m);
        }
        let tells = format!("formatNoSuchMethod({TEXT}{CLASS}{TEXT}{CLASS}{TEXT}){TEXT}");
        let tells = self.refer(call(STATICALLY, "java/lang/J9VMInternals", &tells));
        let init = self.refer(call(SPECIAL, class, &format!("<init>({TEXT})V")));
        let (new, text) = (self.refer(Ref::New(class.into())), self.refer(Ref::Text(named.clone())));
        let [asked_for, asks] = [asked, by].map(|c| Ins::Const(self.mirror(c)));
        let code =
            vec![new, Ins::Dup(1, 0), text, asked_for, Ins::Const(0), asks, Ins::Const(0), tells, init, Ins::Throw];
        Trouble::Do(self.made(&name, 0, 0, code))
    }

    /// What throws that no library has this native method.
    pub(crate) fn native_missing(&mut self, class: u32, name: &str) -> u32 {
        let short = name.split_once('.').map_or(name, |n| n.1);
        let message = self.flavour.no_native(&self.external(class, short), &self.shown_class(class), short);
        self.thrower("java/lang/UnsatisfiedLinkError", Some(message))
    }

    pub(crate) fn external_of(&self, method: u32) -> String {
        self.external(self.methods[method as usize].class, &self.short(method))
    }

    pub(crate) fn descriptor_of_method(&self, method: u32) -> String {
        parts(&self.short(method)).1.into()
    }

    fn short(&self, method: u32) -> String {
        let name = &self.methods[method as usize].name;
        name.split_once('.').map_or(&**name, |n| n.1).into()
    }

    /// The field of this name and type (JVMS 5.4.3.2): the class it is found by, its place there, and if it is static.
    pub(crate) fn resolve_field(&self, c: u32, name: &str, descriptor: &str) -> Option<(u32, usize, bool)> {
        let k = &self.classes[c as usize];
        let is = |f: &crate::jvm::Field| f.name == name && plain(&f.descriptor) == plain(descriptor);
        // A class's own come after those above.
        let above = k.above.map_or(0, |a| self.classes[a as usize].fields.len());
        let own = k.fields[above.min(k.fields.len())..].iter().position(is).map(|i| (c, above + i, false));
        let own = own.or_else(|| k.statics.iter().position(is).map(|i| (c, i, true)));
        let mut others = k.interfaces.iter().chain(&k.above);
        own.or_else(|| others.find_map(|a| self.resolve_field(*a, name, descriptor)))
    }

    /// The same for an instruction, by its bytecode. `caller`: whose right to it is to be looked at, and in which method.
    pub(crate) fn field_for(
        &mut self,
        c: u32,
        op: u8,
        name: &str,
        descriptor: &str,
        caller: Option<(u32, &str)>,
    ) -> Result<(u32, usize), Trouble> {
        if self.flavour == Flavour::Art {
            return self.field_on_art(c, op, (name, descriptor), caller);
        }
        let class = self.shown_class(c);
        let Some((k, i, is_static)) = self.resolve_field(c, name, descriptor) else {
            let what = match self.flavour {
                Flavour::HotSpot if self.version.names_only_the_field => name.into(),
                Flavour::OpenJ9 => self.flavour.no_field(&plain(&self.classes[c as usize].name), "", name),
                // Android's has its own words before this.
                Flavour::HotSpot | Flavour::Art => self.flavour.no_field(&class, &type_shown(descriptor), name),
            };
            return throws(NO_FIELD, what);
        };
        let of = &self.classes[k as usize];
        let flags = if is_static { of.statics[i].flags } else { of.fields[i].flags };
        let holder = self.owner_of(k, i, is_static);
        if let Some((caller, _)) = caller {
            self.may(caller, holder, flags, &format!("field {class}.{name}"))?;
            self.agrees_on_member(caller, holder, "field", (name, name), descriptor)?;
        }
        let (wants_static, puts) = (op < 0xb4, op & 1 != 0);
        let kind = |s| if s { "static" } else { "non-static" };
        if is_static != wants_static {
            return throws(CHANGED, format!("Expected {} field {class}.{name}", kind(wants_static)));
        }
        let Some((caller, within)) = caller.filter(|c| puts && flags & FINAL != 0 && !self.is_magic(c.0)) else {
            return Ok((k, i));
        };
        let of = format!("Update to {} final field {class}.{name} attempted from a different", kind(is_static));
        if holder != caller {
            let by = self.shown_class(caller);
            return throws(ACCESS, format!("{of} class ({by}) than the field's declaring class"));
        }
        let only = if is_static { "<clinit>" } else { "<init>" };
        if within != only && self.classes[holder as usize].file.as_ref().is_some_and(|f| f.version >= 53) {
            return throws(ACCESS, format!("{of} method ({within}) than the initializer method {only} "));
        }
        Ok((k, i))
    }

    /// A class's method, its own or of a class above, not of an interface.
    fn of_classes(&self, c: u32, short: &str, is: impl Fn(&Method) -> bool) -> Option<u32> {
        let mut next = Some(c);
        while let Some(c) = next {
            let k = &self.classes[c as usize];
            let found = self.method_names.get(format!("{}.{short}", k.name).as_str());
            if let Some(m) = found.filter(|m| is(&self.methods[**m as usize])) {
                return Some(*m);
            }
            next = k.above;
        }
        None
    }

    /// The method of this name and descriptor (JVMS 5.4.3.3 and 5.4.3.4).
    pub(crate) fn resolve_method(&self, c: u32, short: &str) -> Option<u32> {
        let interface = self.is_interface(c);
        // An interface doesn't have what of Object isn't public.
        let is = |m: &Method| !interface || m.class == c || m.flags & (PUBLIC | STATIC) == PUBLIC;
        self.of_classes(c, short, is).or_else(|| {
            let (s, all) = (self.selectors.get(short)?, &self.classes[c as usize].virtuals);
            all.binary_search_by_key(s, |v| v.0).ok().map(|i| all[i].1)
        })
    }

    /// The same for an instruction, by its bytecode. `named_as_interfaces`: how the class file names it, if one does.
    /// `caller`: whose right to it is to be looked at.
    pub(crate) fn method_for(
        &mut self,
        c: u32,
        op: u8,
        named_as_interfaces: Option<bool>,
        short: &str,
        caller: Option<u32>,
    ) -> Result<u32, Trouble> {
        if self.flavour == Flavour::Art {
            return self.method_on_art(c, op, short, caller);
        }
        let (class, interface) = (self.shown_class(c), self.is_interface(c));
        match op {
            VIRTUAL if interface => {
                return throws(CHANGED, format!("Found interface {class}, but class was expected"));
            }
            INTERFACE if !interface => {
                return throws(CHANGED, format!("Found class {class}, but interface was expected"));
            }
            _ => {}
        }
        if named_as_interfaces.is_some_and(|n| n != interface) {
            let kind = if interface { "InterfaceMethodref" } else { "Methodref" };
            return throws(CHANGED, format!("Method '{}' must be {kind} constant", self.external(c, short)));
        }
        let Some(m) = self.resolve_method(c, short) else {
            match self.flavour {
                Flavour::OpenJ9 => {
                    return Err(self.no_method_on_openj9(NO_METHOD, caller, c, c, short));
                }
                Flavour::HotSpot | Flavour::Art => {}
            }
            return throws(NO_METHOD, format!("'{}'", self.external(c, short)));
        };
        let (holder, flags) = (self.methods[m as usize].class, self.methods[m as usize].flags);
        let (name, descriptor) = parts(short);
        if let Some(caller) = caller {
            let (takes, gives) = types(descriptor);
            self.may(caller, holder, flags, &method_shown(&class, name, takes, gives))?;
            let kind = if op == INTERFACE { "interface method" } else { "method" };
            self.agrees_on_member(caller, holder, kind, (name, &self.external(c, short)), descriptor)?;
        }
        if name == "<init>" && holder != c {
            let (takes, gives) = types(descriptor);
            let takes: Vec<_> = takes.iter().map(|t| type_shown(t)).collect();
            let what = format!("{class}: method '{} {name}({})' not found", type_shown(gives), takes.join(", "));
            return throws(NO_METHOD, what);
        }
        if (flags & STATIC != 0) != (op == STATICALLY) {
            match self.flavour {
                Flavour::OpenJ9 => {
                    return Err(self.no_method_on_openj9(CHANGED, caller, c, holder, short));
                }
                Flavour::HotSpot | Flavour::Art => {}
            }
            let (what, of) = match op {
                STATICALLY => ("Expected static", holder),
                INTERFACE => ("Expected instance not static", c),
                _ => ("Expecting non-static", holder),
            };
            return throws(CHANGED, format!("{what} method '{}'", self.external(of, short)));
        }
        Ok(m)
    }

    /// What `invokespecial` calls: what a method of a class above stands for is looked for again, from the class above
    /// the caller (JVMS 6.5).
    pub(crate) fn special(&mut self, c: u32, m: u32, caller: u32) -> Result<u32, Trouble> {
        let short = self.short(m);
        let from = self.classes[caller as usize]
            .above
            .filter(|_| caller != c && !short.starts_with('<') && !self.is_interface(c) && self.is_a(caller, c));
        // What no class has the class above may have by its interfaces.
        let has = |a| self.of_classes(a, &short, |m| m.flags & STATIC == 0).or_else(|| self.resolve_method(a, &short));
        let found = from.and_then(has).unwrap_or(m);
        let by_interface =
            |a: &u32| found != m && self.is_interface(self.methods[found as usize].class) && !self.is_interface(*a);
        if self.methods[found as usize].flags & ABSTRACT != 0 {
            if self.flavour == Flavour::Art {
                return self.abstract_on_art(caller, found);
            }
            let is_hotspot = match self.flavour {
                Flavour::HotSpot => true,
                Flavour::OpenJ9 | Flavour::Art => false,
            };
            return match from.filter(by_interface) {
                Some(a) if is_hotspot => Ok(self.overpass(a, &short, &[])),
                Some(_) => throws(ABSTRACT_CALLED, plain(&self.methods[found as usize].name)),
                None => throws(ABSTRACT_CALLED, format!("'{}'", self.external(c, &short))),
            };
        }
        if let Some(a) = from.filter(|_| match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        }) {
            if self.methods[found as usize].flags & OVERPASS != 0 {
                let (name, descriptor) = parts(&short);
                let class = plain(&self.classes[a as usize].name);
                let says = format!("class {class} has conflicting defaults for method {name}{}", plain(descriptor));
                return throws(CHANGED, says);
            }
        }
        Ok(found)
    }

    /// A private method of an interface is called without a look at the object's class for what overrides it. But the verifier takes
    /// any object for an interface's, so whether it is one has to be asked.
    pub(crate) fn has_private(&self, receiver: i64, m: u32) -> Result<(), Trouble> {
        let of = &self.methods[m as usize];
        if of.flags & PRIVATE == 0 || !self.is_interface(of.class) || self.is_a(self.object(receiver)?.class, of.class)
        {
            return Ok(());
        }
        Err(self.is_of_another(self.object(receiver)?.class, of.class))
    }

    /// A direct call in an interface's own code, of whatever method: the object must be of that interface (JVMS 6.5,
    /// `invokespecial`). The verifier doesn't see to it, for the same reason.
    pub(crate) fn is_of_callers(&self, receiver: i64, interface: u32) -> Result<(), Trouble> {
        let c = self.object(receiver)?.class;
        if self.is_a(c, interface) {
            return Ok(());
        }
        let shown = |c: u32| match self.flavour {
            Flavour::OpenJ9 => plain(&self.classes[c as usize].name),
            _ => self.shown_class(c),
        };
        let says = format!(
            "Receiver class {} must be the current class or a subtype of interface {}",
            shown(c),
            shown(interface)
        );
        Err(Trouble::Throw(ACCESS, Some(says)))
    }

    /// An object's class isn't of the interface that a call names. OpenJ9 has no words for it.
    fn is_of_another(&self, c: u32, i: u32) -> Trouble {
        let says = || {
            format!("Class {} does not implement the requested interface {}", self.shown_class(c), self.shown_class(i))
        };
        let is_hotspot = match self.flavour {
            Flavour::HotSpot => true,
            Flavour::OpenJ9 | Flavour::Art => false,
        };
        Trouble::Throw(CHANGED, is_hotspot.then(says))
    }

    /// What of a receiver's class a call comes to (JVMS 5.4.6). `m` is what was resolved, `interface` the one that it was
    /// resolved in if the instruction says so. `first`: the instruction hasn't worked yet.
    pub fn selected(
        &mut self,
        receiver: i64,
        selector: u32,
        m: u32,
        interface: Option<u32>,
        first: bool,
    ) -> Result<u32, Trouble> {
        let c = self.object(receiver)?.class;
        let of_interface = interface.is_some() && self.is_interface(self.methods[m as usize].class);
        if let Some(i) = interface.filter(|i| (first || of_interface) && !self.is_a(c, *i)) {
            if self.flavour == Flavour::Art {
                return self.no_interface_on_art(c, m);
            }
            return Err(self.is_of_another(c, i));
        }
        let found = self.virtual_method(receiver, selector)?;
        let flags = self.methods[found as usize].flags;
        if flags & (ABSTRACT | OVERPASS) == 0 && (!of_interface || flags & PUBLIC != 0) {
            return Ok(found);
        }
        self.lacks(c, m, found, of_interface, first)
    }

    /// The same for a call that has worked, without its rarer ways: `interface` is what was resolved, and in which one. None: it is one
    /// of those, or it throws.
    pub(crate) fn simply_selected(&self, receiver: i64, selector: u32, interface: Option<(u32, u32)>) -> Option<u32> {
        let c = self.object(receiver).ok()?.class;
        let class = &self.classes[c as usize];
        let of_interface = interface.is_some_and(|(m, _)| self.is_interface(self.methods[m as usize].class));
        if of_interface && !interface.is_some_and(|(_, i)| self.is_a(c, i)) {
            return None;
        }
        let found = class.virtuals[class.virtuals.binary_search_by_key(&selector, |v| v.0).ok()?].1;
        let flags = self.methods[found as usize].flags;
        (flags & (ABSTRACT | OVERPASS) == 0 && (!of_interface || flags & PUBLIC != 0)).then_some(found)
    }

    /// The same for a receiver whose class has nothing that can be called.
    fn lacks(&mut self, c: u32, m: u32, found: u32, of_interface: bool, first: bool) -> Result<u32, Trouble> {
        if self.flavour == Flavour::Art {
            return self.lacks_on_art(c, m, found);
        }
        let short = self.short(m);
        // HotSpot has made a method that throws, if an interface has any method that isn't abstract.
        let by_interface = self.is_interface(self.methods[found as usize].class);
        let hidden = self.methods[found as usize].flags & (PUBLIC | ABSTRACT | OVERPASS) == 0;
        let overpass = match self.methods[found as usize].flags & OVERPASS != 0 {
            true => Some(found),
            false if (by_interface || hidden) && self.has_defaults(c) && self.defaults(c, &short).len() != 1 => {
                Some(self.overpass(c, &short, &[]))
            }
            false => None,
        };
        if of_interface && hidden {
            if first && overpass.is_none() {
                return throws(ACCESS, format!("'{}'", self.external(c, &short)));
            }
            let throws = "jdk/internal/misc/Unsafe.throwIllegalAccessError()V";
            return Err(Trouble::Do(self.method_names[throws]));
        }
        if let Some(o) = overpass.filter(|_| !of_interface || self.version.calls_what_stands_for_no_default) {
            return Ok(o);
        }
        let told = |j: &Jvm, m: u32| {
            let (of, (name, descriptor)) = (&j.methods[m as usize], parts(&short));
            let (takes, gives) = types(descriptor);
            let takes: Vec<_> = takes.iter().map(|t| type_shown(t)).collect();
            let k = j.classes[of.class as usize].flags;
            let kind = match () {
                _ if k & IS_INTERFACE != 0 => "interface",
                _ if k & ABSTRACT != 0 => "abstract class",
                _ => "class",
            };
            let how = if of.flags & ABSTRACT != 0 { "abstract " } else { "" };
            let (gives, class) = (type_shown(gives), j.shown_class(of.class));
            format!("resolved method '{how}{gives} {name}({})' of {kind} {class}.", takes.join(", "))
        };
        // An instruction that has worked goes by a table that doesn't say who was called.
        if !first && !of_interface {
            return throws(ABSTRACT_CALLED, format!("Missing implementation of {}", told(self, found)));
        }
        let class = self.shown_class(c);
        let mut what =
            format!("Receiver class {class} does not define or inherit an implementation of the {}", told(self, m));
        if first && overpass.is_none() && found != m && (!of_interface || !by_interface) {
            what += &format!(
                " Selected method is 'abstract {}'.",
                self.external(self.methods[found as usize].class, &short)
            );
        }
        throws(ABSTRACT_CALLED, what)
    }

    /// Has any interface of it a method that isn't abstract?
    fn has_defaults(&self, c: u32) -> bool {
        let has = |i: &u32| {
            let k = &self.classes[*i as usize];
            let file = k.file.as_ref().filter(|_| k.flags & IS_INTERFACE != 0);
            file.is_some_and(|f| f.methods.iter().any(|m| m.flags & (STATIC | ABSTRACT) == 0))
        };
        self.classes[c as usize].all.iter().any(has)
    }

    /// The interfaces of a class, those of the class above first, each before those above it.
    pub(crate) fn interfaces_of(&self, c: u32, out: &mut Vec<u32>) {
        let k = &self.classes[c as usize];
        for a in k.above.iter().chain(&k.interfaces) {
            if self.is_interface(*a) && !out.contains(a) {
                out.push(*a);
            }
            self.interfaces_of(*a, out);
        }
    }

    /// The order in which Android's runtime has them: those of the class above it, then each of its own behind those above that.
    pub(crate) fn interface_table(&self, c: u32, out: &mut Vec<u32>) {
        let k = &self.classes[c as usize];
        if let Some(above) = k.above {
            self.interface_table(above, out);
        }
        for i in &k.interfaces {
            if !out.contains(i) {
                self.interface_table(*i, out);
                out.push(*i);
            }
        }
    }

    /// The default methods that a class could have from its interfaces: none counts that another interface below it has
    /// again (JVMS 5.4.3.3).
    pub(crate) fn defaults(&self, c: u32, short: &str) -> Vec<u32> {
        let mut interfaces = vec![];
        self.interfaces_of(c, &mut interfaces);
        let own = |i: &u32| {
            let m = *self.method_names.get(format!("{}.{short}", self.classes[*i as usize].name).as_str())?;
            (self.methods[m as usize].flags & (STATIC | PRIVATE) == 0).then_some(m)
        };
        let all: Vec<u32> = interfaces.iter().filter_map(own).collect();
        let class = |m: &u32| self.methods[*m as usize].class;
        let last = |m: &u32| !all.iter().any(|o| o != m && self.is_a(class(o), class(m)));
        let real = |m: &u32| self.methods[*m as usize].flags & ABSTRACT == 0;
        all.iter().copied().filter(|m| last(m) && real(m)).collect()
    }

    /// The method that HotSpot makes for a class that has none by its interfaces, or several.
    pub(crate) fn overpass(&mut self, c: u32, short: &str, defaults: &[u32]) -> u32 {
        let name = format!("{}.{short}", self.classes[c as usize].name);
        // Not under its own name: whoever looks for that finds what the class files have.
        let key = format!("what HotSpot makes for {name}");
        if let Some(m) = self.method_names.get(key.as_str()) {
            return *m;
        }
        let (class, says) = match defaults {
            [] => {
                let (method, descriptor) = parts(short);
                let class = plain(&self.classes[c as usize].name);
                (ABSTRACT_CALLED, format!("Method {class}.{method}{} is abstract", plain(descriptor)))
            }
            _ => {
                let of = |m: &u32| plain(parts(&self.methods[*m as usize].name).0);
                let all: Vec<_> = defaults.iter().map(of).collect();
                (CHANGED, format!("Conflicting default methods: {}", all.join(" ")))
            }
        };
        let thrower = self.thrower(class, Some(says));
        let code = self.methods[thrower as usize].code.clone();
        let arguments = crate::jvm::link::slots(&types(parts(short).1).0) + 1;
        let m = self.made(&key, arguments, arguments, code);
        let of = &mut self.methods[m as usize];
        (of.name, of.class, of.flags) = (name.into(), c, PUBLIC | OVERPASS);
        m
    }

    /// In a new class, before its own methods: the slots that its interfaces have several methods for, or that a hidden
    /// method of a class above stands before.
    pub(crate) fn mend_defaults(&mut self, c: u32, in_doubt: &[u32]) {
        if self.is_interface(c) {
            return;
        }
        for i in 0..self.classes[c as usize].virtuals.len() {
            let (selector, m) = self.classes[c as usize].virtuals[i];
            let of = &self.methods[m as usize];
            // HotSpot makes a new one for each class below, too.
            let conflicts = of.flags & OVERPASS != 0;
            if !conflicts && (!in_doubt.contains(&selector) || !self.is_interface(of.class)) {
                continue;
            }
            let short = self.short(m);
            let (name, descriptor) = parts(&short);
            let own = |m: &crate::jvm::classfile::Member| m.name == name && m.descriptor == descriptor;
            if self.classes[c as usize].file.as_ref().is_some_and(|f| f.methods.iter().any(own)) {
                continue;
            }
            let to = match self.of_classes(c, &short, |m| m.flags & (STATIC | PRIVATE) == 0) {
                Some(hidden) => hidden,
                None => match &self.defaults(c, &short)[..] {
                    [] => continue,
                    [one] => *one,
                    all => self.overpass(c, &short, all),
                },
            };
            self.classes[c as usize].virtuals[i].1 = to;
        }
    }

    /// May a class be made of this file, now that those above it are there (JVMS 5.3.5)? Asked only for the program's.
    pub(crate) fn may_be_defined(&mut self, file: &ClassFile) -> Result<(), Trouble> {
        let Some(above) = self.class_names.get(file.super_name.as_str()).copied().filter(|_| file.program) else {
            return Ok(());
        };
        let name = shown(&file.name);
        for i in &file.interfaces {
            let i = self.class_names[i.as_str()];
            if !self.is_interface(i) {
                let other = self.shown_class(i);
                let what = format!("class {name} can not implement {other}, because it is not an interface ");
                let mut says = vec![Piece::Text(what)];
                says.extend(self.where_it_is(i));
                let method = format!("throw that {} can't implement {i}", file.name);
                return Err(Trouble::Do(self.throws(CHANGED, &method, says)));
            }
        }
        let (a, flags) = (self.shown_class(above), self.classes[above as usize].flags);
        if flags & IS_INTERFACE != 0 {
            return throws(CHANGED, format!("class {name} has interface {a} as super class"));
        }
        if flags & FINAL != 0 {
            return throws(CHANGED, format!("class {name} cannot inherit from final class {a}"));
        }
        let of = self.classes[above as usize].file.as_ref();
        if file.is_of_values() && plain(&file.super_name) != "java/lang/Object" && !of.is_some_and(|f| f.is_of_values())
        {
            let name = plain(&file.name);
            return throws(CHANGED, format!("Value type {name} has an identity type as supertype"));
        }
        let interfaces: Vec<u32> = file.interfaces.iter().map(|i| self.class_names[i.as_str()]).collect();
        for k in [above].into_iter().chain(interfaces) {
            let of = &self.classes[k as usize];
            let Some(permitted) = of.file.as_ref().and_then(|f| f.permitted.as_ref()) else { continue };
            // Simple: a class of another package or loader isn't told apart, though HotSpot says so if it was listed.
            let near = package(&of.name) == package(&file.name) || file.flags & PUBLIC != 0;
            if near && permitted.iter().any(|p| plain(p) == plain(&file.name)) {
                continue;
            }
            let (other, how) = match self.is_interface(k) {
                true => (self.shown_class(k), "cannot implement sealed interface"),
                false => (self.shown_class(k), "cannot inherit from sealed class"),
            };
            return throws(
                CHANGED,
                match self.version.says_why_a_class_is_not_permitted {
                    true => format!(
                        "Failed listed permitted subclass check: class {name} is not a permitted subclass of {other}"
                    ),
                    false => format!("class {name} {how} {other}"),
                },
            );
        }
        let own = |m: &&crate::jvm::classfile::Member| m.flags & (STATIC | PRIVATE) == 0 && !m.name.starts_with('<');
        for m in file.methods.iter().filter(own) {
            let short = format!("{}{}", m.name, m.descriptor);
            let mut from = Some(above);
            while let Some(o) = from.and_then(|a| self.of_classes(a, &short, |_| true)) {
                let of = &self.methods[o as usize];
                let near = of.flags & 5 != 0 || package(&self.classes[of.class as usize].name) == package(&file.name);
                if of.flags & (FINAL | STATIC | PRIVATE) == FINAL && near {
                    let holder = self.shown_class(of.class);
                    return throws(CHANGED, format!("class {name} overrides final method {holder}.{}", plain(&short)));
                }
                from = self.classes[of.class as usize].above;
            }
        }
        Ok(())
    }

    /// May an object of a class be made by `new`?
    pub(crate) fn may_be_made(&self, c: u32) -> Result<(), Trouble> {
        let k = &self.classes[c as usize];
        match () {
            _ if k.flags & (IS_INTERFACE | ABSTRACT) != 0 || k.name.starts_with('[') => {
                throws("java/lang/InstantiationError", shown(&k.name))
            }
            _ if &*k.name == "java/lang/Class" => throws(ACCESS, shown(&k.name)),
            _ => Ok(()),
        }
    }

    /// Is what a method reference names as it was when the program was compiled? Else the JDK's code is to find out what
    /// to throw. If the class isn't there yet: its name.
    pub(crate) fn target_is_there(
        &mut self,
        kind: u8,
        as_interfaces: bool,
        class: &str,
        short: &str,
    ) -> Result<bool, String> {
        let c = self.known(class)?;
        let op = match kind {
            5 => VIRTUAL,
            6 => STATICALLY,
            7 | 8 => SPECIAL,
            _ => INTERFACE,
        };
        let made = kind != 8 || self.may_be_made(c).is_ok();
        // An array has the methods of Object, by its own name.
        let named = self.is_interface(c) == as_interfaces;
        Ok(made && named && self.method_for(c, op, None, short, None).is_ok())
    }

    /// What HotSpot says of a method handle's constant that names an interface's method as a class's, or the other way.
    pub(crate) fn wrong_kind(&self, c: u32, short: &str, index: u16) -> Trouble {
        const NAMES: [&str; 2] = ["CONSTANT_MethodRef", "CONSTANT_InterfaceMethodRef"];
        let (name, descriptor) = parts(short);
        let (takes, gives) = types(descriptor);
        let takes: Vec<_> = takes.iter().map(|t| type_shown(t)).collect();
        let i = self.is_interface(c) as usize;
        let says = format!(
            "Inconsistent constant pool data in classfile for class {}. Method '{} {name}({})' at index {index} is {} and should be {}",
            plain(&self.classes[c as usize].name),
            type_shown(gives),
            takes.join(", "),
            NAMES[1 - i],
            NAMES[i],
        );
        Trouble::Throw(CHANGED, Some(says))
    }

    /// What a method handle comes to on this object.
    pub(crate) fn selected_by_handle(&mut self, on: i64, selector: u32, interface: bool) -> Result<u32, Trouble> {
        let found = self.virtual_method(on, selector)?;
        let flags = self.methods[found as usize].flags;
        if flags & (ABSTRACT | OVERPASS) == 0 && (!interface || flags & PUBLIC != 0) {
            return Ok(found);
        }
        let c = self.object(on)?.class;
        match self.lacks(c, found, found, interface, false) {
            // Its table has nothing there, and no more is known.
            Err(Trouble::Throw(class, _)) if interface => Err(Trouble::Throw(class, None)),
            other => other,
        }
    }
}
