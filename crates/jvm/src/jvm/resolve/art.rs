//! What ART says where a name in a DEX file doesn't come to what the instruction needs.

use super::{throws, ABSTRACT, ABSTRACT_CALLED, ACCESS, CHANGED, NO_FIELD, NO_METHOD, OVERPASS, PUBLIC, STATIC};
use crate::jvm::link::{INTERFACE, STATICALLY, VIRTUAL};
use crate::jvm::loaders::package;
use crate::jvm::native::invoke::type_shown;
use crate::jvm::{Jvm, Trouble};

const PRIVATE: u16 = 2;

/// `Ljava/lang/String;`, of a class that isn't an array.
fn descriptor_of(name: &str) -> String {
    if name.starts_with('[') {
        name.into()
    } else {
        format!("L{name};")
    }
}

impl Jvm {
    /// With which file this class is from.
    pub(crate) fn with_place(&self, c: u32, says: &str) -> String {
        let place = self.classes[c as usize].file.as_ref().map_or("", |f| &f.place);
        let place = if place.is_empty() { "generated class" } else { place };
        format!("{says} (declaration of '{}' appears in {place})", self.shown_class(c))
    }

    fn told<T>(&self, class: &'static str, of: u32, says: String) -> Result<T, Trouble> {
        throws(class, self.with_place(of, &says))
    }

    /// A class that another may not name.
    pub(crate) fn class_refused_by_art<T>(&self, by: u32, c: u32) -> Result<T, Trouble> {
        let [from, to] = [by, c].map(|c| self.shown_class(c));
        self.told(ACCESS, by, format!("Illegal class access: '{from}' attempting to access '{to}'"))
    }

    /// Of a member with these flags. Nothing of a class that the runtime makes is refused.
    fn art_lets(&self, by: u32, holder: u32, flags: u16) -> bool {
        let (from, to) = (&self.classes[by as usize], &self.classes[holder as usize]);
        let program = |k: &crate::jvm::Class| k.file.as_ref().is_some_and(|f| f.program);
        let near = || package(&from.name) == package(&to.name) && program(from) == program(to);
        by == holder
            || self.is_magic(by)
            || match flags & 7 {
                1 => true,
                2 => self.host(by) == self.host(holder),
                4 => near() || from.all.contains(&holder),
                _ => near(),
            }
    }

    /// `ClassLinker::ResolveMethodWithChecks`.
    pub(super) fn method_on_art(&self, c: u32, op: u8, short: &str, caller: Option<u32>) -> Result<u32, Trouble> {
        let (class, interface) = (self.shown_class(c), self.is_interface(c));
        let found = self.resolve_method(c, short).filter(|m| {
            // Its constructors are the class's own.
            !short.starts_with("<init>") || self.methods[*m as usize].class == c
        });
        match op {
            VIRTUAL if interface => {
                return self.told(CHANGED, c, format!("Found interface {class}, but class was expected"));
            }
            INTERFACE if !interface => {
                return self.told(CHANGED, c, format!("Found class {class}, but interface was expected"));
            }
            _ => {}
        }
        let kind = |direct: bool| match op {
            VIRTUAL => "virtual",
            INTERFACE => "interface",
            STATICALLY => "static",
            _ if direct => "direct",
            _ => "super",
        };
        // Simple: which of the two it was isn't kept, and a compiler writes them so.
        let direct = short.starts_with('<') || caller == Some(c);
        let Some(m) = found else {
            let says = format!(
                "No {} method {short} in class {}",
                kind(direct),
                descriptor_of(&self.classes[c as usize].name)
            );
            return self.told(NO_METHOD, c, says + " or its super classes");
        };
        let of = &self.methods[m as usize];
        let shown = self.external(of.class, short);
        if let Some(by) = caller.filter(|by| !self.art_lets(*by, of.class, of.flags)) {
            let says = format!("Method '{shown}' is inaccessible to class '{}'", self.shown_class(by));
            return self.told(ACCESS, by, says);
        }
        let is_direct = of.flags & (PRIVATE | STATIC) != 0 || short.starts_with('<');
        let wrong = match op {
            STATICALLY => of.flags & STATIC == 0,
            VIRTUAL | INTERFACE => is_direct,
            _ => of.flags & STATIC != 0,
        };
        if wrong {
            let is = match () {
                _ if of.flags & STATIC != 0 => "static",
                _ if self.is_interface(of.class) => "interface",
                _ if is_direct => "direct",
                _ => "virtual",
            };
            let says = format!("The method '{shown}' was expected to be of type {}", kind(direct));
            let says = format!("{says} but instead was found to be of type {is}");
            return match caller {
                Some(by) => self.told(CHANGED, by, says),
                None => throws(CHANGED, says),
            };
        }
        Ok(m)
    }

    /// `ResolveFieldWithAccessChecks`. `caller`: and the method that it is in.
    pub(super) fn field_on_art(
        &self,
        c: u32,
        op: u8,
        (name, descriptor): (&str, &str),
        caller: Option<(u32, &str)>,
    ) -> Result<(u32, usize), Trouble> {
        let Some((k, i, is_static)) = self.resolve_field(c, name, descriptor) else {
            let of = descriptor_of(&self.classes[c as usize].name);
            return self.told(
                NO_FIELD,
                c,
                format!("No field {name} of type {descriptor} in class {of} or its superclasses"),
            );
        };
        let Some((by, within)) = caller else { return Ok((k, i)) };
        let of = &self.classes[k as usize];
        let flags = if is_static { of.statics[i].flags } else { of.fields[i].flags };
        let holder = self.owner_of(k, i, is_static);
        let shown = format!("{}.{name}", self.shown_class(holder));
        let (wants_static, puts) = (op < 0xb4, op & 1 != 0);
        if is_static != wants_static {
            let kind = |s| if s { "static" } else { "instance" };
            let says = format!("Expected '{} {shown}' to be a {} field", type_shown(descriptor), kind(wants_static));
            return self.told(CHANGED, by, format!("{says} rather than a {} field", kind(is_static)));
        }
        if !self.art_lets(by, holder, flags) {
            let says = format!("Field '{shown}' is inaccessible to class '{}'", self.shown_class(by));
            return self.told(ACCESS, by, says);
        }
        // Simple: in the class itself any method may, as in one that was made for an older Android.
        if puts && flags & super::FINAL != 0 && holder != by && !self.is_magic(by) {
            let says = format!("Final field '{shown}' cannot be written to by method '{}'", self.external(by, within));
            return self.told(ACCESS, by, says);
        }
        Ok((k, i))
    }

    /// `ArtMethod::ThrowInvocationTimeError`: the receiver's class, what was resolved, and what that is for the class.
    pub(super) fn lacks_on_art<T>(&self, c: u32, m: u32, found: u32) -> Result<T, Trouble> {
        let short = self.short(found);
        let all = self.defaults(c, &short);
        if all.len() > 1 && self.is_interface(self.methods[found as usize].class) {
            return throws(CHANGED, format!("Conflicting default method implementations {}", self.external(c, &short)));
        }
        let asked = self.external(self.methods[m as usize].class, &short);
        let hidden = self.methods[found as usize].flags & (PUBLIC | ABSTRACT | OVERPASS) == 0;
        if hidden {
            let own = self.external(self.methods[found as usize].class, &short);
            return self.told(
                ACCESS,
                c,
                format!("Method '{own}' implementing interface method '{asked}' is not public"),
            );
        }
        self.abstract_on_art(c, found)
    }

    pub(super) fn abstract_on_art<T>(&self, c: u32, m: u32) -> Result<T, Trouble> {
        let of = self.external(self.methods[m as usize].class, &self.short(m));
        throws(
            ABSTRACT_CALLED,
            format!("abstract method \"{of}\" on receiver java.lang.Class<{}>", self.shown_class(c)),
        )
    }

    /// An object whose class hasn't the interface that the method is of.
    pub(super) fn no_interface_on_art<T>(&self, c: u32, m: u32) -> Result<T, Trouble> {
        let holder = self.methods[m as usize].class;
        let called = self.external(holder, &self.short(m));
        let (c, i) = (self.shown_class(c), self.shown_class(holder));
        throws(CHANGED, format!("Class '{c}' does not implement interface '{i}' in call to '{called}'"))
    }
}
