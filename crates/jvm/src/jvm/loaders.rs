//! The classes of a program's own class loaders.
//!
//! A class that such a loader defined has a name within the JVM that says which: `a/B//3` is the class `a/B` as the
//! third loader sees it, and no class file can have such a name. The classes that a class file names are those that its
//! own loader finds. So the JVM asks the loader, once for each name, by a call of its `loadClass`, and `class_names`
//! says under `a/C//3` what it was given: whichever loader defined that.
//!
//! Where a class of one loader names a method or a field of another's, or overrides one, both must mean the same classes by
//! the names in its descriptor (JVMS 5.3.4). As HotSpot does, this keeps which loaders have to agree on a name, also
//! before any of them has a class for it: whichever comes later and is another isn't let in.

use crate::guest::Stop;
use crate::jvm::classfile::ClassFile;
use crate::jvm::heap::Kind;
use crate::jvm::link::{call, class_in, descriptor_of, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::invoke::type_shown;
use crate::jvm::resolve::{ABSTRACT, IS_INTERFACE, OVERPASS, PUBLIC};
use crate::jvm::Ins::{self, *};
use crate::jvm::{Class, ClassLibrary, Flavour, Jvm, Ref, Trouble};
use serde::{Deserialize, Serialize};
use std::collections::BTreeSet;
use std::sync::Arc;

const TEXT: &str = "Ljava/lang/String;";
const THROWS: &str = "java/lang/Throwable";
const ABSENT: &str = "java/lang/ClassNotFoundException";
const NONE: &str = "java/lang/NoClassDefFoundError";
const LINKAGE: &str = "java/lang/LinkageError";
const LOADERS: &str = "jdk/internal/loader/ClassLoaders";
const LOADER: &str = "java/lang/ClassLoader";
const ACCESS: &str = "java/lang/IllegalAccessError";

/// Of a message: a loader is shown with its name and identity hash, which are known only when it is thrown.
pub(crate) enum Piece {
    Text(String),
    Loader(i64),
    /// The one above it, which may be the JVM's own.
    Parent(i64),
    /// OpenJ9 names a loader by its class, as in the class file, and its hash.
    Hashed(i64),
    /// The identity hash of the module that the class of this object is in.
    ModuleHash(i64),
}

/// How OpenJ9 says who may use a class or a member with these flags.
fn access_shown(flags: u16) -> &'static str {
    match flags & 7 {
        1 => "\"public\"",
        2 => "\"private\"",
        4 => "\"protected\"",
        _ => "\"package private\"",
    }
}

/// A class's name as this loader sees it.
pub(crate) fn seen_by(loader: u32, name: &str) -> String {
    match loader {
        0 => name.into(),
        // It says so already.
        _ if name.contains("//") => name.into(),
        _ if name.starts_with('[') => types_seen_by(loader, name),
        n => format!("{name}//{n}"),
    }
}

/// The loader that sees the classes in this name so. 0: none of the program's.
pub(crate) fn loader_in(name: &str) -> u32 {
    let Some((_, rest)) = name.split_once("//") else { return 0 };
    let digits = rest.find(|c: char| !c.is_ascii_digit()).unwrap_or(rest.len());
    rest[..digits].parse().unwrap_or(0)
}

/// The same for all the classes in a descriptor.
pub(crate) fn types_seen_by(loader: u32, descriptor: &str) -> String {
    if loader == 0 || descriptor.contains("//") {
        return descriptor.into();
    }
    // Only a class's name ends in one.
    descriptor.replace(';', &format!("//{loader};"))
}

/// The name of the class for a lambda that stands in this one: as other hidden ones have it, with a number for HotSpot's
/// address. `which`: the one that JDK 17 counts, `$3`, or nothing.
pub(crate) fn lambda_in(class: &str, which: &str, number: usize) -> String {
    let (name, loader) = class.split_at(class.find("//").unwrap_or(class.len()));
    format!("{}{loader}", hidden_name(&format!("{name}$$Lambda{which}"), number))
}

/// What is before and after the mark of a lambda in the name of its class.
fn around_lambda(name: &str) -> Option<(&str, &str)> {
    let (class, rest) = name.split_once("$$Lambda")?;
    let which = rest.strip_prefix('$').map_or(rest, |r| r.trim_start_matches(|c: char| c.is_ascii_digit()));
    which.strip_prefix('+').map(|rest| (class, rest))
}

/// HotSpot has an address there.
pub(crate) fn hidden_name(class: &str, number: usize) -> String {
    format!("{class}+0x{number:016x}")
}

/// As it is told: the number comes after a slash. A `+` may stand in the class's own name, too.
pub(crate) fn hidden_told(name: &str) -> String {
    match name.rsplit_once('+') {
        Some((class, number)) => format!("{class}/{number}"),
        None => name.into(),
    }
}

pub fn is_lambda(name: &str) -> bool {
    around_lambda(name).is_some()
}

/// The class that a lambda's stands in; of any other class itself.
pub(crate) fn stands_in(name: &str) -> String {
    let Some((class, rest)) = around_lambda(name) else { return name.into() };
    format!("{class}{}", rest.find("//").map_or("", |at| &rest[at..]))
}

/// Can there be a class of this name? An array's says what it is of.
pub(crate) const MOST_DIMENSIONS: usize = 255;

pub(crate) fn is_name(name: &str) -> bool {
    let is_plain = |of: &str| of.split('/').all(|part| !part.is_empty()) && !of.contains([';', '[']);
    match name.trim_start_matches('[') {
        of if of.len() == name.len() => is_plain(of),
        of if name.len() - of.len() > MOST_DIMENSIONS => false,
        of => {
            let is_object = of.strip_prefix('L').and_then(|o| o.strip_suffix(';')).is_some_and(is_plain);
            is_object || matches!(of, "Z" | "B" | "C" | "S" | "I" | "J" | "F" | "D")
        }
    }
}

/// `class`, `interface` or `abstract class`, as HotSpot calls it.
pub(crate) fn kind_of(flags: u16) -> &'static str {
    match flags & (IS_INTERFACE | ABSTRACT) {
        0 => "class",
        ABSTRACT => "abstract class",
        _ => "interface",
    }
}

/// A type as HotSpot names it in some of its messages: an array as in a descriptor.
fn type_named(descriptor: &str) -> String {
    let name = descriptor.strip_prefix('L').and_then(|d| d.strip_suffix(';')).unwrap_or(descriptor);
    name.replace('/', ".")
}

/// Without the loaders.
pub fn plain(name: &str) -> String {
    let mut parts = name.split("//");
    let mut out = parts.next().unwrap_or_default().to_string();
    for p in parts {
        out += p.trim_start_matches(|c: char| c.is_ascii_digit());
    }
    out
}

/// As a program is shown it.
pub fn shown(name: &str) -> String {
    plain(name).replace('/', ".")
}

/// A class's own name, or of an array what it is of in the end: `shop/Till` for `[[Lshop/Till;`.
pub fn of_what(class: &str) -> &str {
    let inner = class.trim_start_matches('[');
    let name = if inner.len() < class.len() { inner.strip_prefix('L') } else { None };
    name.map_or(inner, |name| name.trim_end_matches(';'))
}

/// The same of an array's element, which is a descriptor: `shop/Till` for `Lshop/Till;` and `[Lshop/Till;`.
pub fn of_element(descriptor: &str) -> &str {
    let inner = descriptor.trim_start_matches('[');
    inner.strip_prefix('L').map_or(inner, |name| name.trim_end_matches(';'))
}

/// As whoever looks at the world is shown it: an array as `int[]`.
pub fn told(name: &str) -> String {
    let class = if name.starts_with('[') { type_shown(name) } else { shown(name) };
    match name.rsplit_once("//") {
        Some((_, loader)) => format!("{class} of loader {}", loader.trim_end_matches(';')),
        None => class,
    }
}

/// Who wants a class of a loader.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) enum For {
    /// This class, whose file names it. If it isn't there: `NoClassDefFoundError`, now and each time.
    Class(u32),
    /// One that is being defined, with this one above it. The same error, but the next one asks again.
    Definition,
    /// Whoever asks by reflection, and is given what the loader throws.
    Reflection,
}

/// Its package, which is another in each loader (JVMS 5.3).
pub(crate) fn package(class: &str) -> String {
    let (name, loader) = class.split_once("//").unwrap_or((class, ""));
    format!("{}//{loader}", name.rsplit_once('/').map_or("", |c| c.0))
}

/// Loaders, by their numbers, that must mean the same by a class's name, and that class if one of them has it.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(crate) struct Agreed {
    pub(crate) loaders: Vec<u32>,
    pub(crate) class: Option<u32>,
}

/// The classes in a descriptor: how each is written there, and its name.
fn classes_in(descriptor: &str) -> impl Iterator<Item = (&str, &str)> {
    let mut left = descriptor;
    std::iter::from_fn(move || {
        let at = left.find('L')?;
        let end = at + left[at..].find(';')?;
        let from = left[..at].trim_end_matches('[').len();
        let found = (&left[from..=end], &left[at + 1..end]);
        left = &left[end + 1..];
        Some(found)
    })
}

impl Jvm {
    /// These two loaders have to agree on each class in this descriptor. The first on which they don't, as it is written.
    fn agree(&mut self, descriptor: &str, one: u32, other: u32) -> Option<String> {
        if one == other {
            return None;
        }
        let differs = |(written, name): (&str, &str)| (!self.agree_on(name, one, other)).then(|| written.to_string());
        classes_in(descriptor).find_map(differs)
    }

    fn agree_on(&mut self, name: &str, one: u32, other: u32) -> bool {
        let has = |l| self.class_names.get(seen_by(l, name).as_str()).copied();
        let mut classes: Vec<u32> = [has(one), has(other)].into_iter().flatten().collect();
        if let [a, b] = classes[..] {
            return a == b;
        }
        let all = self.agreed.entry(name.into()).or_default();
        let (with, mut rest): (Vec<_>, Vec<_>) =
            std::mem::take(all).into_iter().partition(|a| a.loaders.contains(&one) || a.loaders.contains(&other));
        classes.extend(with.iter().filter_map(|a| a.class));
        classes.dedup();
        if classes.len() > 1 {
            rest.extend(with);
            *all = rest;
            return false;
        }
        let mut loaders: Vec<u32> = with.into_iter().flat_map(|a| a.loaders).chain([one, other]).collect();
        loaders.sort();
        loaders.dedup();
        rest.push(Agreed { loaders, class: classes.first().copied() });
        *all = rest;
        true
    }

    /// A loader has found or defined this class. Err: it had to agree on another with other loaders, and this throws that.
    pub(crate) fn may_have(&mut self, loader: u32, name: &str, class: Option<u32>, kind: &str) -> Result<(), u32> {
        let name = plain(name);
        let Some(all) = self.agreed.get_mut(&name) else { return Ok(()) };
        let Some(agreed) = all.iter_mut().find(|a| a.loaders.contains(&loader)) else { return Ok(()) };
        let Some(there) = agreed.class else {
            agreed.class = class;
            return Ok(());
        };
        if class == Some(there) {
            return Ok(());
        }
        let object = self.loader_object(&seen_by(loader, &name));
        match self.flavour {
            Flavour::OpenJ9 => {
                let mut says = vec![Piece::Text("loading constraint violation: loader ".into())];
                let then = format!(
                    " previously initiated loading for a different type with name \"{name}\" defined by loader "
                );
                says.extend(self.hashed_loader(self.key_of(object), &then));
                says.extend(self.hashed(there, ""));
                return Err(self.throws(
                    LINKAGE,
                    &format!("throw that loader {loader} may not have {name}, as {there} is"),
                    says,
                ));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let mut says = vec![Piece::Text("loader constraint violation: loader ".into()), Piece::Loader(object)];
        let wants = format!(" wants to load {kind} {}. A different ", shown(&name));
        let what = format!("{wants}{} with the same name was previously loaded by ", self.kind_shown(there));
        says.extend([Piece::Text(what), self.loader_piece(there), Piece::Text(". (".into())]);
        says.extend(self.home_shown(there));
        says.push(Piece::Text(")".into()));
        Err(self.throws(
            LINKAGE,
            &format!("throw that loader {loader} may not have {kind} {name}, as {there} is"),
            says,
        ))
    }

    /// After a collection: loaders that went have to agree with nobody.
    pub fn let_go_of_agreed(&mut self) {
        if self.unloaded.is_empty() || self.agreed.is_empty() {
            return;
        }
        // A hidden class can go without its loader.
        let whole = self.unloaded.iter().filter_map(|c| self.classes[*c as usize].file.as_ref()).filter(|f| !f.hidden);
        let went: BTreeSet<u32> = whole.map(|f| f.loader).collect();
        for all in self.agreed.values_mut() {
            for a in all.iter_mut() {
                a.loaders.retain(|l| !went.contains(l));
                a.class = a.class.filter(|c| !self.unloaded.contains(c));
            }
            all.retain(|a| a.loaders.len() > 1);
        }
        self.agreed.retain(|_, all| !all.is_empty());
    }

    /// `class`, `interface` or `abstract class`, as HotSpot calls it.
    pub(crate) fn kind_shown(&self, c: u32) -> &'static str {
        kind_of(self.classes[c as usize].flags)
    }

    /// A class that calls a method, or uses a field, and the one that has it.
    pub(crate) fn agrees_on_member(
        &mut self,
        by: u32,
        of: u32,
        kind: &str,
        (name, shown_as): (&str, &str),
        types: &str,
    ) -> Result<(), Trouble> {
        let Some(on) = self.agree(types, self.loader_of(by), self.loader_of(of)) else { return Ok(()) };
        let is_field = kind == "field";
        match self.flavour {
            Flavour::OpenJ9 => {
                if is_field {
                    return Err(Trouble::Throw("java/lang/VerifyError", None));
                }
                let begins = format!("when resolving method \"{}\" : loader ", self.in_full(of, name, types));
                return self.disagree_on_openj9(&begins, by, of, &format!("{name}{types} of {of} for {by}"));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let class = |c: u32| match is_field {
            true => shown(&self.classes[c as usize].name),
            false => plain(&self.classes[c as usize].name),
        };
        // Of an array both say all of its descriptor, and of a method's class its name as in the class file.
        let on = match is_field || on.starts_with('[') {
            true if !is_field => on,
            true => type_named(&on),
            false => on[1..on.len() - 1].to_string(),
        };
        let what = match is_field {
            true => format!("\"{shown_as}\" of type {on},"),
            false => format!("'{shown_as}'"),
        };
        let begins = format!("loader constraint violation: when resolving {kind} {what} the class loader ");
        let middle = format!(" of the current class, {}, and the class loader ", class(by));
        let ends = match is_field {
            true => format!(" for the field's defining {}, {}, have different Class objects for type {on} (", self.kind_shown(of), class(of)),
            false => format!(
                " for the method's defining class, {}, have different Class objects for the type {on} used in the signature (",
                class(of)
            ),
        };
        let mut says = vec![Piece::Text(begins), self.loader_piece(by), Piece::Text(middle), self.loader_piece(of)];
        says.push(Piece::Text(ends));
        self.disagree(says, by, of, &format!("{kind} {shown_as} of {of} for {by}"))
    }

    fn in_full(&self, of: u32, name: &str, types: &str) -> String {
        format!("{}.{name}{types}", plain(&self.classes[of as usize].name))
    }

    /// The same in OpenJ9's words.
    fn disagree_on_openj9(&mut self, begins: &str, by: u32, of: u32, what: &str) -> Result<(), Trouble> {
        let name = |j: &Jvm, c: u32| plain(&j.classes[c as usize].name);
        let mut says = vec![Piece::Text(format!("loading constraint violation {begins}"))];
        says.extend(self.hashed(by, &format!(" of class \"{}\" and loader ", name(self, by))));
        let ends = format!(" of class \"{}\" have different types for the method signature", name(self, of));
        says.extend(self.hashed(of, &ends));
        Err(Trouble::Do(self.throws(LINKAGE, &format!("throw that two loaders disagree: {what}"), says)))
    }

    /// The end of each of these messages: where the two classes are.
    fn disagree(&mut self, mut says: Vec<Piece>, a: u32, b: u32, what: &str) -> Result<(), Trouble> {
        says.extend(self.home_shown(a));
        says.push(Piece::Text("; ".into()));
        says.extend(self.home_shown(b));
        says.push(Piece::Text(")".into()));
        Err(Trouble::Do(self.throws(LINKAGE, &format!("throw that two loaders disagree: {what}"), says)))
    }

    /// Before a class is first used: its methods and those they override or implement.
    pub(crate) fn agrees_with_those_above(&mut self, c: u32) -> Result<(), Trouble> {
        let k = &self.classes[c as usize];
        let differs = |a: &u32| self.loader_of(*a) != self.loader_of(c);
        if self.loaders.is_empty() || self.is_interface(c) || !k.all.iter().any(differs) {
            return Ok(());
        }
        let (above, own) = (k.above, k.virtuals.clone());
        let was = above.map_or(vec![], |a| self.classes[a as usize].virtuals.clone());
        let mut pairs: Vec<(u32, u32)> = own
            .iter()
            .filter_map(|(s, m)| was.binary_search_by_key(s, |v| v.0).ok().map(|i| (was[i].1, *m)))
            .filter(|(old, new)| old != new && self.methods[*new as usize].flags & OVERPASS == 0)
            .collect();
        // In the order in which they were declared.
        pairs.sort();
        for (old, new) in pairs {
            let [of, by] = [old, new].map(|m| self.methods[m as usize].class);
            let descriptor = self.descriptor_of_method(new);
            let Some(on) = self.agree(&descriptor, self.loader_of(by), self.loader_of(of)) else { continue };
            match self.flavour {
                Flavour::OpenJ9 => {
                    return self.overrides_wrongly(c, new, of, by);
                }
                Flavour::HotSpot | Flavour::Art => {}
            }
            let [c, by_name, of_name] = [c, by, of].map(|c| shown(&self.classes[c as usize].name));
            let begins = format!(
                "loader constraint violation for class {c}: when selecting overriding method '{}' the class loader ",
                self.external_of(new)
            );
            let middle = format!(" of the selected method's type {by_name}, and the class loader ");
            let ends = format!(
                " for its super type {of_name} have different Class objects for the type {} used in the signature (",
                type_named(&on)
            );
            let mut says = vec![Piece::Text(begins), self.loader_piece(by), Piece::Text(middle), self.loader_piece(of)];
            says.push(Piece::Text(ends));
            return self.disagree(says, by, of, &format!("method {new} over {old} in {c}"));
        }
        let interfaces: Vec<u32> =
            self.classes[c as usize].all.iter().copied().filter(|i| self.is_interface(*i)).collect();
        let mut pairs = vec![];
        for i in interfaces {
            for (s, m) in &self.classes[i as usize].virtuals {
                let Ok(at) = own.binary_search_by_key(s, |v| v.0) else { continue };
                let (asked, found) = (&self.methods[*m as usize], &self.methods[own[at].1 as usize]);
                if asked.class == i && found.flags & (ABSTRACT | OVERPASS) == 0 && found.flags & PUBLIC != 0 {
                    pairs.push((*m, own[at].1));
                }
            }
        }
        pairs.sort();
        for (asked, found) in pairs {
            let [of, by] = [asked, found].map(|m| self.methods[m as usize].class);
            let descriptor = self.descriptor_of_method(found);
            let Some(on) = self.agree(&descriptor, self.loader_of(by), self.loader_of(of)) else { continue };
            match self.flavour {
                Flavour::OpenJ9 => {
                    return self.overrides_wrongly(c, found, of, by);
                }
                Flavour::HotSpot | Flavour::Art => {}
            }
            let [c, by_name, of_name] = [c, by, of].map(|c| shown(&self.classes[c as usize].name));
            let begins = format!(
                "loader constraint violation in interface itable initialization for class {c}: when selecting method '{}' the class loader ",
                self.external_of(asked)
            );
            let middle = format!(" for super interface {of_name}, and the class loader ");
            let ends = format!(
                " of the selected method's {}, {by_name} have different Class objects for the type {} used in the signature (",
                self.kind_shown(by),
                type_named(&on)
            );
            let mut says = vec![Piece::Text(begins), self.loader_piece(of), Piece::Text(middle), self.loader_piece(by)];
            says.push(Piece::Text(ends));
            return self.disagree(says, of, by, &format!("method {found} for {asked} in {c}"));
        }
        Ok(())
    }

    fn overrides_wrongly(&mut self, c: u32, m: u32, of: u32, by: u32) -> Result<(), Trouble> {
        let short = self.methods[m as usize].name.split_once('.').map_or("", |n| n.1).to_string();
        let named = self.in_full(of, &short, "");
        let begins = format!(
            "when overriding method \"{named}\" during creation of class \"{}\": loader ",
            plain(&self.classes[c as usize].name)
        );
        self.disagree_on_openj9(&begins, by, of, &format!("{short} of {of} and {by} in {c}"))
    }

    /// Without the brackets, and with the loader above if it is a program's own.
    fn home_shown(&self, c: u32) -> Vec<Piece> {
        let of = format!("{} is in {} of loader ", shown(&self.classes[c as usize].name), self.module_shown(c));
        let mut says = vec![Piece::Text(of), self.loader_piece(c)];
        if let Some(Piece::Loader(l)) = says.last().filter(|p| matches!(p, Piece::Loader(l) if !self.is_builtin(*l))) {
            let parent = Piece::Parent(*l);
            says.extend([Piece::Text(", parent loader ".into()), parent]);
        }
        says
    }

    /// The method that is given a loader, and gives how the one above it is called.
    fn parents_name(&mut self) -> u32 {
        const NAME: &str = "the name of the loader above";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let above = self.get(LOADER, "parent", "Ljava/lang/ClassLoader;");
        let first = self.refer(Ref::Text("'bootstrap'".into()));
        let of = self.get(LOADER, "nameAndId", TEXT);
        let mut code =
            Code::new(&[Local(0), above, If(crate::jvm::If::Eq, label(0)), Local(0), above, of, ReturnValue]);
        let code = code.mark(0).add(&[first, ReturnValue]).end();
        self.made(NAME, 1, 1, code)
    }

    pub(crate) fn loader_of(&self, class: u32) -> u32 {
        // At the very start there is none yet.
        self.classes.get(class as usize).and_then(|k| k.file.as_ref()).map_or(0, |f| f.loader)
    }

    /// What a class of this class's file is called here, and what a descriptor of it says.
    pub(crate) fn seen(&self, by: u32, name: &str) -> String {
        seen_by(self.loader_of(by), name)
    }

    /// The loaded class of this name, as the loader of another has it.
    pub fn class_seen(&self, by: u32, name: &str) -> Option<u32> {
        let seen = self.class_names.get(self.seen(by, name).as_str());
        seen.or_else(|| self.class_names.get(name)).copied()
    }

    pub(crate) fn types_seen(&self, by: u32, descriptor: &str) -> String {
        types_seen_by(self.loader_of(by), descriptor)
    }

    /// The same for the type of a method that is called through a handle or made by a bootstrap. HotSpot takes the
    /// classes of `java.lang` and `java.lang.invoke` as they are, until the first other one: from there on it asks the
    /// loader for each.
    pub(crate) fn method_type_seen(&self, by: u32, descriptor: &str) -> String {
        let (loader, mut out, mut left) = (self.loader_of(by), String::new(), descriptor);
        while let Some(end) = left.find(';') {
            let (these, rest) = left.split_at(end + 1);
            let of = these.trim_start_matches(|c| c != 'L').trim_end_matches(';');
            let of = of.strip_prefix('L').unwrap_or(of);
            if !matches!(of.rsplit_once('/'), Some(("java/lang" | "java/lang/invoke", _))) {
                break;
            }
            out += these;
            left = rest;
        }
        out + &types_seen_by(loader, left)
    }

    /// Is it one of the JDK's own loaders?
    pub(crate) fn is_builtin(&self, loader: i64) -> bool {
        if self.flavour == Flavour::Art {
            let boot = self.class_names.get("java/lang/BootClassLoader").copied();
            return self.is_app(loader) || self.object(loader).is_ok_and(|o| Some(o.class) == boot);
        }
        let own = self.class_names.get("jdk/internal/loader/BuiltinClassLoader").copied();
        own.is_some_and(|own| self.object(loader).is_ok_and(|o| self.is_a(o.class, own)))
    }

    pub(crate) fn is_platforms(&self, loader: i64) -> bool {
        self.is_builtin(loader) && !self.is_app(loader)
    }

    pub(crate) fn is_app(&self, loader: i64) -> bool {
        const APP: &str = "jdk/internal/loader/ClassLoaders$AppClassLoader";
        if self.flavour == Flavour::Art {
            return loader != 0 && loader == self.programs_loader;
        }
        self.object(loader).is_ok_and(|o| &*self.classes[o.class as usize].name == APP)
    }

    /// The object of the loader that defined this class, for whoever looks from outside. 0 for the boot loader.
    pub fn loader_told(&self, class: u32) -> i64 {
        let Some(k) = self.classes.get(class as usize) else { return 0 };
        match &k.file {
            Some(f) if f.loader > 0 => self.loaders[f.loader as usize - 1],
            Some(f) if f.program => {
                let app = self.objects.iter().find(|o| o.kind == Kind::Instance && self.is_app(o.at as i64));
                app.map_or(0, |o| o.at as i64)
            }
            Some(_) => self.loader_of_module(class),
            None => 0,
        }
    }

    /// The number of a loader. Null and the JDK's own have none.
    pub(crate) fn number_of_loader(&mut self, loader: i64) -> Result<u32, Stop> {
        if loader == 0 {
            return Ok(0);
        }
        self.object(loader).map_err(|_| Stop("something else as a class loader".into()))?;
        // The one of the program's classes is as any other, unless the JVM does its work.
        if self.is_builtin(loader) && !(self.java_loads && self.is_app(loader)) {
            return Ok(0);
        }
        if let Some(i) = self.loaders.iter().position(|l| *l == loader) {
            return Ok(i as u32 + 1);
        }
        self.loaders.push(loader);
        Ok(self.loaders.len() as u32)
    }

    /// The object of the loader of a class of this name, if it is one of the program's.
    /// Is it a hidden class, or an array of one?
    pub(crate) fn is_of_hidden(&self, k: &Class) -> bool {
        let of = k.element.as_ref().map(|e| of_element(e));
        match of.and_then(|e| self.class_names.get(e)) {
            Some(e) => self.classes[*e as usize].is_hidden(),
            None => k.is_hidden(),
        }
    }

    pub(crate) fn loader_object(&self, class: &str) -> i64 {
        let number = class.rsplit_once("//").and_then(|(_, n)| n.trim_end_matches(';').parse::<usize>().ok());
        number.map_or(0, |n| self.loaders[n - 1])
    }

    /// The same class as `known` gives it: an array of what another loader defined is that one's.
    pub(crate) fn known_array(&mut self, name: &str, of: u32) -> Option<Result<u32, String>> {
        let real = format!("[{}", descriptor_of(&self.classes[of as usize].name));
        if real == name {
            return None;
        }
        let c = self.known(&real);
        if let Ok(c) = c {
            self.class_names.insert(name.into(), c);
        }
        Some(c)
    }

    /// A method that does this, which leaves a value, with the monitor of the loader, local 0, held: HotSpot does so
    /// unless the loader has said that it can do several things at once.
    fn holding(&mut self, name: &str, arguments: u32, does: &[Ins]) -> u32 {
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let finds_by_itself = match self.class_library {
            ClassLibrary::Semeru | ClassLibrary::Android => true,
            ClassLibrary::OpenJdk => false,
        };
        if finds_by_itself {
            // OpenJ9 has locks of its own for that, and Android takes none.
            return self.made(name, arguments, arguments, [does, &[ReturnValue]].concat());
        }
        let several = self.get(LOADER, "parallelLockMap", "Ljava/util/concurrent/ConcurrentHashMap;");
        let left = arguments as u16;
        let mut code = Code::new(&[Local(0), If(crate::jvm::If::Eq, label(0)), Local(0), several]);
        code.add(&[If(crate::jvm::If::Ne, label(0)), Local(0), Enter]);
        let from = code.len();
        code.add(does).add(&[SetLocal(left)]);
        let to = code.len();
        code.add(&[Local(0), Leave, Local(left), ReturnValue]).mark(0).add(does).add(&[ReturnValue]);
        let at = code.len();
        code.add(&[SetLocal(left), Local(0), Leave, Local(left), Throw]);
        let m = self.made(name, arguments, arguments + 1, code.end());
        self.methods[m as usize].handlers.push(crate::jvm::Handler { from, to, at, class: None });
        m
    }

    /// The method that has a loader find the class of this name.
    pub(crate) fn loading(&mut self, name: &str, asks: For) -> u32 {
        let kept = self.kept_plainly(name);
        self.loading_as(name, asks, &kept)
    }

    /// The same for a class that is only loaded ahead: what is thrown on the way is dropped.
    pub(crate) fn loading_ahead(&mut self, name: &str) -> u32 {
        let method = format!("the loading of {name} ahead");
        if let Some(m) = self.method_names.get(method.as_str()) {
            return *m;
        }
        let code = vec![Call(self.loading(name, For::Definition)), Return, Pop(1), Return];
        let m = self.made(&method, 0, 0, code);
        self.methods[m as usize].handlers.push(crate::jvm::Handler { from: 0, to: 1, at: 2, class: None });
        m
    }

    /// `kept`: under which name the failure is kept, of a class that is asked for by its class file.
    pub(crate) fn loading_as(&mut self, name: &str, asks: For, kept: &str) -> u32 {
        let mut method = format!("the loading of {name} for {asks:?}");
        if kept != name {
            method += &format!(" as {kept}");
        }
        if let Some(m) = self.method_names.get(method.as_str()) {
            return *m;
        }
        let told = self.told_as(name, kept);
        let loader = self.loader_object(name);
        if loader == 0 {
            // The JVM's own has no object to ask.
            let code = vec![self.refer(Ref::Mirror(name.into())), Pop(1), Return];
            return self.made(&method, 0, 0, code);
        }
        self.texts.push(name.into());
        let (text, dotted) = (self.texts.len() as u32 - 1, self.refer(Ref::Text(shown(name))));
        let load = self.refer(call(VIRTUAL, LOADER, &format!("loadClass({TEXT})Ljava/lang/Class;")));
        let load = Call(self.holding("the JVM's call of a class loader", 2, &[Local(0), Local(1), load]));
        let (error, says) = match asks {
            For::Reflection => (ABSENT, dotted),
            _ => (NONE, self.refer(Ref::Text(plain(told)))),
        };
        let (error, says) = match self.flavour {
            Flavour::Art => {
                let says = format!("ClassLoader.loadClass returned null for {}", shown(name));
                ("java/lang/NullPointerException", self.refer(Ref::Text(says)))
            }
            Flavour::HotSpot | Flavour::OpenJ9 => (error, says),
        };
        let mut code = Code::new(&[Const(loader), dotted, load, Initiated(text)]);
        code.add(&[If(crate::jvm::If::Ne, label(0)), self.refer(Ref::New(error.into())), Dup(1, 0), says]);
        code.add(&[self.refer(call(SPECIAL, error, &format!("<init>({TEXT})V"))), Throw]).mark(0).add(&[Return]);
        let to = code.len();
        if asks != For::Reflection {
            code.add(&[SetLocal(0)]);
            // The JVM's own methods work for others: each asks anew.
            if let (For::Class(c @ 1..), true) = (asks, self.flavour != Flavour::Art) {
                self.texts.push(kept.into());
                let text = self.texts.len() as u32 - 1;
                code.add(&[Local(0), self.refer(Ref::InstanceOf(ABSENT.into())), If(crate::jvm::If::Ne, label(1))]);
                code.add(&[Local(0), self.refer(Ref::InstanceOf("java/lang/LinkageError".into()))]);
                let cause = self.get(THROWS, "cause", &format!("L{THROWS};"));
                code.add(&[If(crate::jvm::If::Eq, label(2))]).mark(1);
                code.add(&[Local(0), Local(0), cause, Unresolved(c, text)]).mark(2);
            }
            code.add(&[Local(0), self.refer(Ref::InstanceOf(ABSENT.into())), If(crate::jvm::If::Ne, label(3))]);
            code.add(&[Local(0), Throw]).mark(3).add(&[Local(0), Call(self.absent(told)), Return]);
        }
        let m = self.made(&method, 0, 1, code.end());
        if asks != For::Reflection {
            self.methods[m as usize].handlers.push(crate::jvm::Handler { from: 0, to, at: to, class: None });
        }
        m
    }

    /// Throws that there is no file of such a class. The JDK's loader of the program says so itself, with its methods in
    /// the trace of the cause. `told`: what the error calls it. `asks`: the class that asks for it, and what
    /// its instruction is about.
    pub(crate) fn not_there(&mut self, name: &str, told: &str, asks: (u32, Option<u32>)) -> u32 {
        if self.flavour == Flavour::Art {
            let (caller, asked) = asks;
            if self.classes[caller as usize].file.as_ref().is_some_and(|f| !f.program) {
                return self.not_of_boot();
            }
            // The runtime knows it without asking the loader.
            let new = [self.refer(Ref::New(ABSENT.into())), Dup(1, 0), self.refer(Ref::Text(shown(name)))];
            let init = self.refer(call(SPECIAL, ABSENT, &format!("<init>({TEXT})V")));
            let asked = match asked.map(|r| &self.refs[r as usize]) {
                Some(Ref::NewArray(c)) => c.clone(),
                _ => name.to_string(),
            };
            let code = [&new[..], &[init, Call(self.absent(&asked)), Return]].concat();
            return self.made(&format!("throw that there is no class {asked}"), 0, 0, code);
        }
        let key = format!("throw that there is no file of {name} for {told}");
        if let Some(m) = self.method_names.get(key.as_str()) {
            return *m;
        }
        let app = "appClassLoader()Ljava/lang/ClassLoader;";
        let app = self.refer(call(STATICALLY, "jdk/internal/loader/ClassLoaders", app));
        let load = self.refer(call(VIRTUAL, LOADER, &format!("loadClass({TEXT})Ljava/lang/Class;")));
        let mut code = Code::new(&[app, self.refer(Ref::Text(shown(name))), load, Pop(1), Return]);
        let at = code.len();
        code.add(&[SetLocal(0), Local(0), self.refer(Ref::InstanceOf(ABSENT.into()))]);
        code.add(&[If(crate::jvm::If::Ne, label(0)), Local(0), Throw]);
        code.mark(0).add(&[Local(0), Call(self.absent(told)), Return]);
        let m = self.made(&key, 0, 1, code.end());
        let handler = crate::jvm::Handler { from: 0, to: at, at, class: None };
        if self.methods[m as usize].handlers.is_empty() {
            self.methods[m as usize].handlers.push(handler);
        }
        m
    }

    /// Throws that there is no such class, by the cause that it is given.
    fn absent(&mut self, name: &str) -> u32 {
        let method = format!("throw that there is no {name}");
        if let Some(m) = self.method_names.get(method.as_str()) {
            return *m;
        }
        if self.flavour == Flavour::Art {
            let says = Ref::Text(format!("Failed resolution of: {}", descriptor_of(name)));
            let init = self.refer(call(SPECIAL, NONE, &format!("<init>({TEXT})V")));
            let cause = self.put(THROWS, "cause", &format!("L{THROWS};"));
            let code = [self.refer(Ref::New(NONE.into())), Dup(1, 0), self.refer(says), init, Dup(1, 0), Local(0)];
            return self.made(&method, 1, 1, [&code[..], &[cause, Throw]].concat());
        }
        let text = self.refer(Ref::Text(plain(name)));
        let init = self.refer(call(SPECIAL, NONE, &format!("<init>({TEXT}L{THROWS};)V")));
        let code = vec![self.refer(Ref::New(NONE.into())), Dup(1, 0), text, Local(0), init, Throw];
        self.made(&method, 1, 1, code)
    }

    /// Under which name it is kept that this class, which the instruction asks for, isn't there. OpenJ9 keeps that for each
    /// class as the class file names it: for a new array by what it holds, and else for an array apart from that. HotSpot
    /// does so with arrays.
    pub(crate) fn kept_as(&self, r: u32, name: &str) -> String {
        let named = match &self.refs[r as usize] {
            Ref::NewArray(c) => class_in(&c[1..]),
            Ref::New(c)
            | Ref::NewArrays(c, _)
            | Ref::Cast(c)
            | Ref::InstanceOf(c)
            | Ref::Mirror(c)
            | Ref::Named { class: c, .. } => c,
            _ => return self.kept_plainly(name),
        };
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        match is_openj9 || named.starts_with('[') {
            true => plain(named),
            false => name.into(),
        }
    }

    /// What an error calls a class that isn't there. OpenJ9 names the one that it looked for, HotSpot the one that it was
    /// asked for, which may be an array of it.
    pub(crate) fn told_as<'a>(&self, name: &'a str, kept: &'a str) -> &'a str {
        match self.flavour {
            Flavour::HotSpot | Flavour::Art => kept,
            Flavour::OpenJ9 => name,
        }
    }

    pub(crate) fn kept_plainly(&self, name: &str) -> String {
        match self.flavour {
            Flavour::OpenJ9 => plain(name),
            Flavour::HotSpot | Flavour::Art => name.into(),
        }
    }

    /// Throws again why a class wasn't there when it was asked for first, by a new error with the same message, and as
    /// HotSpot has it a new cause of the same class and message as that one's. `why`: the first, and its cause.
    pub(crate) fn absent_again(&mut self, name: &str, why: (i64, i64)) -> Result<u32, Stop> {
        let first = "something else as why a class isn't there";
        let init = |class: &str, takes: &str| call(SPECIAL, class, &format!("<init>({takes})V"));
        let says = self.refer(Ref::Text(plain(name)));
        match self.flavour {
            Flavour::OpenJ9 => {
                // It keeps only that it failed. What throws this takes the reason off the stack.
                let (new, init) = (self.refer(Ref::New(NONE.into())), self.refer(init(NONE, TEXT)));
                let method = format!("throw again that there is no {name}");
                return Ok(self.made(&method, 1, 1, vec![new, Dup(1, 0), says, init, Throw]));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let named = |j: &Jvm, o: i64| -> Result<String, Stop> {
            let class = j.object(o).map_err(|_| Stop(first.into()))?.class;
            Ok(j.classes[class as usize].name.to_string())
        };
        let message = self.refer(call(VIRTUAL, THROWS, &format!("getMessage(){TEXT}")));
        let class = named(self, why.0)?;
        let is_absent = self.class_names.get(ABSENT).is_some_and(|a| self.is_a(self.class_names[class.as_str()], *a));
        // What there is to make: the error's class, and the cause's.
        let (error, cause) = match why.1 {
            _ if is_absent => (NONE.to_string(), Some(class)),
            c if c == 0 || c == why.0 => (class, None),
            c => (class, Some(named(self, c)?)),
        };
        let method = format!("throw {error} because of {cause:?} again{}", if is_absent { name } else { "" });
        if let Some(m) = self.method_names.get(method.as_str()) {
            return Ok(*m);
        }
        let mut code = vec![self.refer(Ref::New(error.clone())), Dup(1, 0)];
        code.extend(if is_absent { vec![says] } else { vec![Local(0), message] });
        code.push(self.refer(init(&error, TEXT)));
        if let Some(cause) = cause {
            code.extend([self.refer(Ref::New(cause.clone())), Dup(1, 0), Local(0)]);
            if !is_absent {
                code.push(self.get(THROWS, "cause", &format!("L{THROWS};")));
            }
            code.extend([message, self.refer(init(&cause, TEXT))]);
            let because = call(VIRTUAL, THROWS, &format!("initCause(L{THROWS};)L{THROWS};"));
            code.push(self.refer(because));
        }
        code.push(Throw);
        Ok(self.made(&method, 1, 1, code))
    }

    /// Throws again what is in flight, once the class that a handler is for is there.
    pub(crate) fn after_loading(&mut self, name: &str, asks: u32) -> u32 {
        let load = Call(self.loading(name, For::Class(asks)));
        self.made(&format!("throw it on, {name} being there"), 1, 1, vec![load, Local(0), Throw])
    }

    /// The host of a class's nest (JVMS 5.4.4): itself, if the class it names isn't there or doesn't have it.
    pub(crate) fn host(&self, c: u32) -> u32 {
        let k = &self.classes[c as usize];
        let Some(file) = k.file.as_ref() else {
            // A lambda is of the nest where it stands.
            let of = is_lambda(&k.name).then(|| self.class_names.get(stands_in(&k.name).as_str())).flatten();
            return of.filter(|_| !k.name.starts_with('[')).map_or(c, |of| self.host(*of));
        };
        let host = file.nest_host.as_deref().filter(|_| !self.hostless.contains_key(&c));
        let Some(host) = host.and_then(|h| self.class_names.get(h)).copied() else { return c };
        // A hidden class was given its host when it was made.
        if file.hidden || self.no_member(c, host).is_none() {
            host
        } else {
            c
        }
    }

    /// Why a class isn't in the nest of the one that it says is the host.
    fn no_member(&self, c: u32, host: u32) -> Option<&'static str> {
        let (k, h) = (&self.classes[c as usize], &self.classes[host as usize]);
        if package(&k.name) != package(&h.name) {
            return Some("types are in different packages");
        }
        let name = plain(&k.name);
        let lists = h.file.as_ref().is_some_and(|f| f.nest_members.contains(&name));
        (!lists).then_some("current type is not listed as a nest member")
    }

    /// The method that looks for a class's host, if that has to be done first. If there is none, that is no error.
    pub(crate) fn host_first(&mut self, c: u32) -> Option<u32> {
        let host = self.classes[c as usize].file.as_ref()?.nest_host.clone()?;
        if self.class_names.contains_key(host.as_str()) || self.hostless.contains_key(&c) {
            return None;
        }
        let method = format!("the host of {}", self.classes[c as usize].name);
        if let Some(m) = self.method_names.get(method.as_str()) {
            return Some(*m);
        }
        let code = match host.contains("//") {
            true => vec![Call(self.loading(&host, For::Definition)), Return, Hostless(c), Return],
            false => vec![self.refer(Ref::Mirror(host)), Return, Hostless(c), Return],
        };
        let m = self.made(&method, 0, 0, code);
        self.methods[m as usize].handlers.push(crate::jvm::Handler { from: 0, to: 1, at: 2, class: None });
        Some(m)
    }

    /// Why a class has itself as its host, in HotSpot's words, if it names another.
    fn why_alone(&self, c: u32) -> Vec<Piece> {
        let k = &self.classes[c as usize];
        let Some(named) = k.file.as_ref().and_then(|f| f.nest_host.as_deref()) else { return vec![] };
        let (name, host) = (shown(&k.name), shown(named));
        if let Some(why) = self.hostless.get(&c) {
            let mut why = shown(why);
            if why == shown(NONE) {
                why += &format!(": {}", plain(named));
            }
            return vec![Piece::Text(format!("Nest host resolution of {name} with host {host} failed: {why}"))];
        }
        let Some((h, why)) = self.class_names.get(named).and_then(|h| Some((*h, self.no_member(c, *h)?))) else {
            return vec![];
        };
        let mut out = vec![Piece::Text(format!("Type {name} (loader: "))];
        out.push(self.loader_piece(c));
        out.push(Piece::Text(format!(") is not a nest member of type {host} (loader: ")));
        out.extend([self.loader_piece(h), Piece::Text(format!("): {why}"))]);
        out
    }

    /// Whether a class is the program's: an array is of what it holds, and a class made here of that it is made for.
    pub(crate) fn is_programs(&self, name: &str) -> bool {
        let of = name.trim_start_matches('[');
        let of = if of.len() < name.len() { class_in(of) } else { of };
        let of = &*stands_in(of);
        let file = self.class_names.get(name).or(self.class_names.get(of)).copied();
        let file = file.and_then(|c| self.classes[c as usize].file.as_ref());
        let file = file.or_else(|| self.class_names.get(of).and_then(|c| self.classes[*c as usize].file.as_ref()));
        file.is_some_and(|f| f.program)
    }

    fn loader_piece(&self, c: u32) -> Piece {
        match self.loader_key(c) {
            0 => Piece::Text("'bootstrap'".into()),
            -1 => Piece::Text("'app'".into()),
            loader => Piece::Loader(loader),
        }
    }

    /// The loader of this class in OpenJ9's words, and this after it.
    fn hashed(&self, c: u32, then: &str) -> [Piece; 3] {
        self.hashed_loader(self.loader_key(c), then)
    }

    fn hashed_loader(&self, loader: i64, then: &str) -> [Piece; 3] {
        let name = match loader {
            0 => LOADER.to_string(),
            -1 => format!("{LOADERS}$AppClassLoader"),
            l => self.class_of(l).map_or(String::new(), |c| plain(&c.name)),
        };
        [Piece::Text(format!("\"{name}@")), Piece::Hashed(loader), Piece::Text(format!("\"{then}"))]
    }

    /// Where a class is, as HotSpot says it.
    pub(crate) fn where_it_is(&self, c: u32) -> Vec<Piece> {
        let name = shown(&self.classes[c as usize].name);
        let of = format!("({name} is in {} of loader ", self.module_shown(c));
        vec![Piece::Text(of), self.loader_piece(c), Piece::Text(")".into())]
    }

    /// The same for two classes.
    fn whereabouts(&self, a: u32, b: u32) -> Vec<Piece> {
        let [x, y] = [a, b].map(|c| shown(&self.classes[c as usize].name));
        let [m, n] = [a, b].map(|c| (self.module_shown(c), self.loader_key(c)));
        let mut says = if m == n {
            vec![Piece::Text(format!("({x} and {y} are in {} of loader ", n.0))]
        } else {
            let of = Piece::Text(format!("({x} is in {} of loader ", m.0));
            vec![of, self.loader_piece(a), Piece::Text(format!("; {y} is in {} of loader ", n.0))]
        };
        says.extend([self.loader_piece(b), Piece::Text(")".into())]);
        says
    }

    /// The method that throws this, with these pieces for its message.
    pub(crate) fn throws(&mut self, class: &str, method: &str, says: Vec<Piece>) -> u32 {
        if let Some(m) = self.method_names.get(method) {
            return *m;
        }
        let concat = self.refer(call(VIRTUAL, "java/lang/String", &format!("concat({TEXT}){TEXT}")));
        let mut code = vec![self.refer(Ref::New(class.into())), Dup(1, 0)];
        for (i, p) in says.into_iter().enumerate() {
            match p {
                Piece::Text(t) => code.push(self.refer(Ref::Text(t))),
                Piece::Loader(l) => code.extend([Const(l), self.get(LOADER, "nameAndId", TEXT)]),
                Piece::Hashed(l) => {
                    let hex = call(STATICALLY, "java/lang/Integer", &format!("toHexString(I){TEXT}"));
                    let app = call(STATICALLY, LOADERS, "appClassLoader()Ljava/lang/ClassLoader;");
                    let loader = if l == -1 { self.refer(app) } else { Const(l) };
                    code.extend([loader, IdentityHash, self.refer(hex)]);
                }
                Piece::Parent(l) => code.extend([Const(l), Call(self.parents_name())]),
                Piece::ModuleHash(of) => {
                    let module = self.refer(call(VIRTUAL, "java/lang/Class", "getModule()Ljava/lang/Module;"));
                    let hex = call(STATICALLY, "java/lang/Integer", &format!("toHexString(I){TEXT}"));
                    code.extend([Const(of), module, IdentityHash, self.refer(hex)]);
                }
            }
            if i > 0 {
                code.push(concat);
            }
        }
        code.extend([self.refer(call(SPECIAL, class, &format!("<init>({TEXT})V"))), Throw]);
        self.made(method, 0, 0, code)
    }

    /// Throws that an object of one class isn't of another.
    pub(crate) fn no_cast(&mut self, from: u32, to: u32) -> u32 {
        let [a, b] = [from, to].map(|c| shown(&self.classes[c as usize].name));
        let says = match self.flavour.no_cast(&a, &b) {
            Some(all) => vec![Piece::Text(all)],
            None => {
                let mut says = vec![Piece::Text(format!("class {a} cannot be cast to class {b} "))];
                says.extend(self.whereabouts(from, to));
                says
            }
        };
        self.throws("java/lang/ClassCastException", &format!("throw that {from} is no {to}"), says)
    }

    /// Reflection makes classes that HotSpot lets do anything.
    pub(crate) fn is_magic(&self, c: u32) -> bool {
        if self.classes[c as usize].file.as_ref().is_some_and(|f| f.trusted) {
            return true;
        }
        self.class_names.get("jdk/internal/reflect/MagicAccessorImpl").is_some_and(|m| self.is_a(c, *m))
    }

    /// May a class's code name another class (JVMS 5.4.4)? Asked only for the program's.
    pub(crate) fn may_name(&mut self, caller: u32, c: u32) -> Result<(), Trouble> {
        let programs = |j: &Jvm, c: u32| j.classes[c as usize].file.as_ref().is_some_and(|f| f.program);
        if caller == c || !programs(self, caller) || self.is_magic(caller) {
            return Ok(());
        }
        // An array is as what it holds in the end.
        let name = self.classes[c as usize].name.to_string();
        let of = name.trim_start_matches('[');
        let c = match self.class_names.get(if of.len() < name.len() { class_in(of) } else { of }) {
            Some(c) => *c,
            None => c,
        };
        let (from, to) = (&self.classes[caller as usize], &self.classes[c as usize]);
        let near = package(&from.name) == package(&to.name) && programs(self, c);
        let public = to.flags & 1 != 0;
        if near || to.file.is_none() {
            return Ok(());
        }
        if self.flavour == Flavour::Art {
            return if public { Ok(()) } else { self.class_refused_by_art(caller, c) };
        }
        let name = format!("throw that {caller} may not name {c}");
        if public {
            // What was refused once stays so (JVMS 5.4.3), though the module may export it by now.
            if !self.method_names.contains_key(&*name) {
                let Some(says) = self.module_refuses(caller, c) else { return Ok(()) };
                self.throws(ACCESS, &name, says);
            }
            return Err(Trouble::Do(self.method_names[&*name]));
        }
        match self.flavour {
            Flavour::OpenJ9 => {
                return Err(self.refused_by_openj9(caller, c, to.flags));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let what = format!("failed to access class {} from class {} ", shown(&to.name), shown(&from.name));
        let mut says = vec![Piece::Text(what)];
        says.extend(self.whereabouts(c, caller));
        Err(Trouble::Do(self.throws(ACCESS, &name, says)))
    }

    /// How OpenJ9's library refuses a type that names a class that its caller may not.
    pub(crate) fn type_refused(&self, by: u32, c: u32, why: Trouble) -> Trouble {
        match self.class_library {
            ClassLibrary::OpenJdk | ClassLibrary::Android => {
                return why;
            }
            ClassLibrary::Semeru => {}
        }
        let [by, c] = [by, c].map(|c| {
            let c = &self.classes[c as usize];
            format!("{} {}", if c.flags & IS_INTERFACE != 0 { "interface" } else { "class" }, shown(&c.name))
        });
        Trouble::Throw(ACCESS, Some(format!("Class '{by}' no access to: class '{c}'")))
    }

    /// What OpenJ9 says of a class that another may not name, or that has a member that it may not use.
    fn refused_by_openj9(&self, caller: u32, of: u32, flags: u16) -> Trouble {
        let [from, to] = [caller, of].map(|c| plain(&self.classes[c as usize].name));
        let says = format!("Class {from} illegally accessing {} member of class {to}", access_shown(flags));
        Trouble::Throw(ACCESS, Some(says))
    }

    /// May a class use a member of another, with these flags (JVMS 5.4.4)? `what` is the member, in HotSpot's words.
    pub(crate) fn may(&mut self, caller: u32, holder: u32, flags: u16, what: &str) -> Result<(), Trouble> {
        if caller == holder || self.is_magic(caller) {
            return Ok(());
        }
        let private = flags & 7 == 2;
        if private {
            for c in [caller, holder] {
                if let Some(m) = self.host_first(c) {
                    return Err(Trouble::First(m));
                }
            }
        }
        let (from, to) = (&self.classes[caller as usize], &self.classes[holder as usize]);
        let program = |k: &crate::jvm::Class| k.file.as_ref().is_some_and(|f| f.program);
        let near = package(&from.name) == package(&to.name) && program(from) == program(to);
        let ok = match flags & 7 {
            1 => true,
            2 => self.host(caller) == self.host(holder),
            4 => near || from.all.contains(&holder),
            _ => near,
        };
        if ok {
            return Ok(());
        }
        match self.flavour {
            Flavour::OpenJ9 => {
                return Err(self.refused_by_openj9(caller, holder, flags));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let how = ["", "", "private ", "", "protected "][flags as usize & 4 | flags as usize & 2];
        let mut says = vec![Piece::Text(format!("class {} tried to access {how}{what} ", shown(&from.name)))];
        says.extend(self.whereabouts(caller, holder));
        if private {
            let why = [self.why_alone(caller), self.why_alone(holder)];
            let mut before = ", (";
            for w in why.into_iter().filter(|w| !w.is_empty()) {
                says.push(Piece::Text(before.into()));
                says.extend(w);
                before = ", ";
            }
            if before == ", " {
                says.push(Piece::Text(")".into()));
            }
        }
        Err(Trouble::Do(self.throws(ACCESS, &format!("throw that {caller} may not use {what} of {holder}"), says)))
    }

    /// The first number with which no class has the name, nor one that a thread has read and not yet defined.
    pub(crate) fn unused(&self, name: impl Fn(usize) -> String) -> usize {
        let is_there = |n: String| self.class_names.contains_key(n.as_str()) || self.texts.contains(&n);
        (self.classes.len()..).find(|n| !is_there(name(*n))).expect("there are more numbers than classes")
    }

    /// Throws that a loader has a class of that name.
    pub(crate) fn duplicate(&mut self, name: &str, kind: &str) -> u32 {
        match self.flavour {
            Flavour::OpenJ9 => {
                let says = format!("A duplicate class definition for {} is found", plain(name));
                return self.thrower(LINKAGE, Some(says));
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let (class, loader) = (shown(name), self.loader_object(name));
        let attempts =
            format!(" attempted duplicate {kind} definition for {class}. ({class} is in unnamed module of loader ");
        let says = vec![
            Piece::Text("loader ".into()),
            Piece::Loader(loader),
            Piece::Text(attempts),
            Piece::Loader(loader),
            Piece::Text(", parent loader ".into()),
            Piece::Parent(loader),
            Piece::Text(")".into()),
        ];
        self.throws(LINKAGE, &format!("throw that {name} is there already"), says)
    }

    /// Has a class beside another, of the same loader, as if it had been defined there, but with no check and no step: for a
    /// debugger, whose class may use what is private too. Its number. An error: nothing was defined.
    pub fn define_trusted(&mut self, bytes: &[u8], beside: u32) -> Result<u32, String> {
        let mut file = ClassFile::read(bytes).map_err(|e| e.0)?;
        let Some(of) = self.classes[beside as usize].file.as_ref() else {
            return Err(format!("{} has no class file", told(&self.classes[beside as usize].name)));
        };
        (file.program, file.trusted) = (of.program, true);
        if of.loader > 0 {
            file.defined_by(of.loader);
        }
        if let Some(c) = self.class_names.get(file.name.as_str()) {
            return Ok(*c);
        }
        if let Some(n) =
            file.interfaces.iter().chain([&file.super_name]).find(|n| !self.class_names.contains_key(n.as_str()))
        {
            return Err(format!("{} is not loaded yet", told(n)));
        }
        let name = file.name.clone();
        self.define(Arc::new(file)).map_err(|e| e.0)?;
        let c = self.class_names[name.as_str()];
        self.checked.insert(c);
        Ok(c)
    }

    /// Which locals have the loader, the name, the bytes, from where, how many, and the protection domain.
    pub(crate) fn defines(&mut self, all: [u16; 6]) -> Vec<Ins> {
        let hears = self.hearing();
        let name = all[1];
        let mut code = Code::new(&[]);
        self.asks_agents(&mut code, all);
        code.add(&[Local(name), If(crate::jvm::If::Eq, label(0)), Local(name), hears, SetLocal(name)]).mark(0);
        code.add(&all.map(Local));
        // Name, loader, nest, bytes, from, count, flags; and the protection domain.
        let of = [Local(1), Local(0), Const(0), Local(2), Local(3), Local(4), Const(0), Define, Local(5), Defined];
        let define = self.holding("the JVM's definition of a class", 6, &of);
        code.add(&[Call(define), ReturnValue]).end()
    }

    pub(crate) fn loader_native(&mut self, method: &str) -> Option<Vec<Ins>> {
        let hears = self.hearing();
        Some(match method {
            "defineClass1" => self.defines([0, 1, 2, 3, 4, 5]),
            "defineClass0" => {
                // Loader, class of the nest, bytes, from, count, protection domain, flags.
                let of =
                    [Const(0), Local(0), Local(1), Local(2), Local(3), Local(4), Local(6), Define, Local(5), Defined];
                let define = Call(self.holding("the JVM's definition of a hidden class", 7, &of));
                let mut code = Code::new(&[Local(0), Local(1), Local(3), Local(4), Local(5), Local(6), Local(8)]);
                // It is looked at now, and not only when it is initialized.
                code.add(&[define, SetLocal(10), Local(10), CheckClass, Local(9)]);
                let data = self.put("java/lang/Class", "classData", "Ljava/lang/Object;");
                code.add(&[data, Local(7), If(crate::jvm::If::Eq, label(0))]);
                code.add(&[Local(10), InitClass]).mark(0).add(&[Local(10), ReturnValue]).end()
            }
            "findLoadedClass0" => {
                // Asked for null, it has none.
                let mut code = Code::new(&[Local(1), If(crate::jvm::If::Eq, label(0)), Local(1), hears, Local(0)]);
                code.add(&[LoadedBy(false), ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            _ => return None,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Also where the name itself begins with the letter that stands before it.
    #[test]
    fn an_array_is_of_its_class() {
        for (class, of) in [
            ("Ledger", "Ledger"),
            ("shop/Ledger", "shop/Ledger"),
            ("[LLedger;", "Ledger"),
            ("[[Lshop/Till;", "shop/Till"),
            ("[I", "I"),
        ] {
            assert_eq!(of_what(class), of);
        }
    }

    /// Without the loader it would be taken for a class of the JDK's of the same package.
    #[test]
    fn a_lambda_stands_in_a_class_of_the_same_loader() {
        for class in ["jdk/internal/util/Own//1", "Main"] {
            assert_eq!(stands_in(&lambda_in(class, "", 7)), class);
            assert_eq!(package(&lambda_in(class, "$12", 7)), package(class));
            assert_eq!(stands_in(&lambda_in(class, "$12", 7)), class);
        }
    }
}
