//! What a class file's flags may be together: of the class, of its fields and of its methods. Each JVM has its own words
//! for those that contradict each other, and they differ in what they let pass of files from before Java 8.

use super::classfile::{ClassFile, In, Member, Part};
use super::flavour::Flavour;
use super::thread::Trouble;
use super::Jvm;
use crate::guest::{stop, Stop};
use std::collections::BTreeSet;

const PUBLIC: u16 = 1;
const PRIVATE: u16 = 2;
const PROTECTED: u16 = 4;
const STATIC: u16 = 8;
const FINAL: u16 = 0x10;
const IDENTITY: u16 = 0x20;
const SYNCHRONIZED: u16 = 0x20;
const VOLATILE: u16 = 0x40;
const BRIDGE: u16 = 0x40;
const TRANSIENT: u16 = 0x80;
const NATIVE: u16 = 0x100;
const INTERFACE: u16 = 0x200;
const ABSTRACT: u16 = 0x400;
/// Of a method. Of a field in a class file with value classes: [`ClassFile::has_strict_fields`].
pub(crate) const STRICT: u16 = 0x800;
const ANNOTATION: u16 = 0x2000;
pub(crate) const ENUM: u16 = 0x4000;
const MODULE: u16 = 0x8000;

const FORMAT: &str = "java/lang/ClassFormatError";
/// Versions of class files: Java 5's, 6's, 8's, 9's and 17's.
const JAVA_5: u16 = 49;
const JAVA_6: u16 = 50;
const JAVA_8: u16 = 52;
const JAVA_9: u16 = 53;
const JAVA_17: u16 = 61;

fn has(flags: u16, any: u16) -> bool {
    flags & any != 0
}

/// It is open in two ways at once.
fn is_open_twice(flags: u16) -> bool {
    (flags & (PUBLIC | PRIVATE | PROTECTED)).count_ones() > 1
}

impl ClassFile {
    /// Its flags as a JVM takes them, which overlooks some that a file of its version can't have.
    pub(crate) fn flags_known(&self) -> u16 {
        let mut known = 0x7631;
        if self.version >= JAVA_9 {
            known |= MODULE;
        }
        let old_interface = has(self.flags, INTERFACE) && self.version < JAVA_6;
        self.flags & known | if old_interface { ABSTRACT } else { 0 }
    }
}

impl Jvm {
    /// The error for the first flags in the file that can't be together.
    pub(crate) fn has_legal_flags(&self, file: &ClassFile, bytes: &[u8]) -> Result<(), Trouble> {
        match self.flavour {
            Flavour::HotSpot => self.has_flags_legal_in_hotspot(file, bytes),
            Flavour::OpenJ9 => Ok(has_flags_legal_in_openj9(file, bytes)?),
        }
    }

    fn has_flags_legal_in_hotspot(&self, file: &ClassFile, bytes: &[u8]) -> Result<(), Trouble> {
        let (name, version) = (&file.name, file.version);
        let throws = |what: String| Err(Trouble::Throw(FORMAT, Some(what)));
        let is_modern = version >= JAVA_5;
        let mut flags = file.flags;
        if self.version.has_value_classes && !file.has_strict_fields() && !has(flags, INTERFACE) {
            flags |= IDENTITY;
        }
        if has(flags, MODULE) {
            let what = format!("{name} is not a class because access_flag ACC_MODULE is set");
            return Err(Trouble::Throw("java/lang/NoClassDefFoundError", Some(what)));
        }
        let (is_interface, is_abstract) = (has(flags, INTERFACE), has(flags, ABSTRACT));
        if is_abstract && has(flags, FINAL)
            || is_interface && (!is_abstract || is_modern && has(flags, IDENTITY | ENUM))
            || !is_interface && is_modern && has(flags, ANNOTATION)
            || file.is_of_values() && !has(flags, ABSTRACT | FINAL)
        {
            return throws(format!("Illegal class modifiers in class {name}: 0x{flags:X}"));
        }
        if let Some((tag, _)) = of_a_module(bytes)? {
            return throws(format!("Unknown constant tag {tag} in class file {name}"));
        }
        for f in &file.fields {
            if let Some(why) = wrong_with_field(file, f.flags) {
                let why = if self.version.has_value_classes { format!(" ({why})") } else { String::new() };
                let known = if file.has_strict_fields() { 0x58df } else { 0x50df };
                return throws(format!("Illegal field modifiers{why} in class {name}: 0x{:X}", f.flags & known));
            }
        }
        let is_strict = |f: &&Member| f.flags & (STRICT | STATIC) == STRICT | STATIC && f.constant.is_none();
        if let Some(f) = file.fields.iter().find(is_strict).filter(|_| file.has_strict_fields()) {
            stop(format!("the static field {} of {name} is strict, and that isn't modelled", f.name))?;
        }
        for m in &file.methods {
            if m.name == "<clinit>" {
                if version >= 51 && !has(m.flags, STATIC) {
                    return throws(format!("Method <clinit> is not static in class file {name}"));
                }
            } else if let Some(why) = wrong_with_method(file, m) {
                let (method, flags) = (&m.name, m.flags & 0x1dff);
                return throws(format!("Method {method} in class {name}{why} has illegal modifiers: 0x{flags:X}"));
            }
        }
        Ok(())
    }
}

fn wrong_with_field(file: &ClassFile, flags: u16) -> Option<&'static str> {
    if has(file.flags, INTERFACE) {
        let never = VOLATILE | TRANSIENT | PRIVATE | PROTECTED | if file.version >= JAVA_5 { ENUM } else { 0 };
        let always = PUBLIC | STATIC | FINAL;
        let is_legal = flags & (always | never) == always;
        return (!is_legal).then_some("interface fields must be public, static and final, and may be synthetic");
    }
    match () {
        _ if is_open_twice(flags) => Some("invalid visibility flags for class field"),
        _ if flags & (FINAL | VOLATILE) == FINAL | VOLATILE => Some("fields cannot be final and volatile"),
        _ if file.is_of_values() && !has(flags, STATIC) && flags & (STRICT | FINAL) != STRICT | FINAL => {
            Some("value class fields must be either non-static final and strict, or static")
        }
        _ => None,
    }
}

/// Some: what the error says behind the class.
fn wrong_with_method(file: &ClassFile, m: &Member) -> Option<&'static str> {
    let (flags, version) = (m.flags, file.version);
    let strict = if version < JAVA_17 { STRICT } else { 0 };
    let is_illegal = if has(file.flags, INTERFACE) {
        if version >= JAVA_8 {
            has(flags, PUBLIC) == has(flags, PRIVATE)
                || has(flags, NATIVE | PROTECTED | FINAL | SYNCHRONIZED)
                || has(flags, ABSTRACT) && has(flags, PRIVATE | STATIC | strict)
        } else {
            let modern = if version >= JAVA_5 { PRIVATE | PROTECTED | SYNCHRONIZED | STRICT } else { 0 };
            let never = STATIC | FINAL | NATIVE | modern;
            flags & (PUBLIC | ABSTRACT | never) != PUBLIC | ABSTRACT
        }
    } else if is_open_twice(flags) {
        true
    } else if m.name == "<init>" {
        let bridge = if version >= JAVA_5 { BRIDGE } else { 0 };
        has(flags, STATIC | FINAL | SYNCHRONIZED | NATIVE | ABSTRACT | bridge)
    } else if file.is_of_values() && flags & (SYNCHRONIZED | STATIC) == SYNCHRONIZED {
        return Some(" (not an identity class)");
    } else {
        let modern = if version >= JAVA_5 { SYNCHRONIZED | strict } else { 0 };
        has(flags, ABSTRACT) && has(flags, FINAL | NATIVE | PRIVATE | STATIC | modern)
    };
    is_illegal.then_some("")
}

/// It tells where in the file it was.
fn has_flags_legal_in_openj9(file: &ClassFile, bytes: &[u8]) -> Result<(), Trouble> {
    let (flags, version) = (file.flags, file.version);
    let is_interface = has(flags, INTERFACE);
    let throws = |what: &str, at: Part| -> Result<(), Trouble> {
        let at = place_of(bytes, at)?;
        let what = format!("{what}; class={}, offset={at}", file.name);
        Err(Trouble::Throw(FORMAT, Some(what)))
    };
    if version >= JAVA_9 && has(flags, MODULE) {
        let at = place_of(bytes, Part::Flags)?;
        let what = format!(
            "JVMCFRE152 module-info is not a class because access_flag ACC_MODULE is set; class={}, offset={at}",
            file.name
        );
        return Err(Trouble::Throw("java/lang/NoClassDefFoundError", Some(what)));
    }
    if let Some((tag, at)) = of_a_module(bytes)? {
        let code = if tag == 19 { 149 } else { 150 };
        let what = format!("JVMCFRE{code} Unknown constant tag {tag} in class file; class={}, offset={at}", file.name);
        return Err(Trouble::Throw(FORMAT, Some(what)));
    }
    let wrong = match () {
        _ if version >= JAVA_5 && is_interface && !has(flags, ABSTRACT) => "JVMCFRE077 interfaces must be abstract",
        _ if version >= JAVA_5 && is_interface && has(flags, FINAL | IDENTITY | ENUM) => {
            "JVMCFRE047 interface class may only be public, abstract, or annotation"
        }
        _ if flags & (FINAL | ABSTRACT) == FINAL | ABSTRACT => "JVMCFRE083 class is both abstract and final",
        _ if version >= JAVA_5 && !is_interface && has(flags, ANNOTATION) => {
            "JVMCFRE095 annotations must be interfaces"
        }
        _ => "",
    };
    if !wrong.is_empty() {
        return throws(wrong, Part::Flags);
    }
    if let Some(i) = again(file.interfaces.iter()) {
        return throws("JVMCFRE005 duplicate interface", Part::Interface(i));
    }
    for (i, f) in file.fields.iter().enumerate() {
        let wrong = match () {
            _ if wrong_with_field(file, f.flags).is_none() => continue,
            _ if is_interface => "JVMCFRE009 interface field must be public static and final",
            _ if is_open_twice(f.flags) => "JVMCFRE104 field can be at most one of public private or protected",
            _ => "JVMCFRE117 field cannot be both final and volatile",
        };
        return throws(wrong, Part::Field(i));
    }
    if let Some(i) = again(file.fields.iter().map(|f| (&f.name, &f.descriptor))) {
        return throws("JVMCFRE021 duplicate field", Part::Field(i));
    }
    for (i, m) in file.methods.iter().enumerate() {
        let never = PRIVATE | STATIC | FINAL | NATIVE | SYNCHRONIZED;
        let wrong = match () {
            _ if m.name == "<clinit>" => match version >= 51 && !has(m.flags, STATIC) {
                true => "JVMCFRE146 Method <clinit> is not static",
                false => continue,
            },
            _ if is_interface && version < JAVA_8 => {
                match m.flags & (PUBLIC | ABSTRACT | PROTECTED | never) == PUBLIC | ABSTRACT {
                    true => continue,
                    false => "JVMCFRE050 interface method must be public and abstract",
                }
            }
            _ if is_interface => {
                // Of these versions it minds strict arithmetic in any file.
                let is_strict = m.flags & (STRICT | ABSTRACT) == STRICT | ABSTRACT;
                match is_strict || wrong_with_method(file, m).is_some() {
                    true => "JVMCFRE136 illegal modifiers for interface method",
                    false => continue,
                }
            }
            _ if is_open_twice(m.flags) => "JVMCFRE093 method can be at most one of public private or protected",
            _ if m.name == "<init>" => match wrong_with_method(file, m) {
                Some(_) => "JVMCFRE082 <init> method may not be static, final, synchronized, native or abstract",
                None => continue,
            },
            _ if has(m.flags, ABSTRACT) && has(m.flags, never | STRICT) => {
                "JVMCFRE103 abstract method may not be private, static, final, native, synchronized or strict"
            }
            _ => continue,
        };
        return throws(wrong, Part::Method(i));
    }
    if let Some(i) = again(file.methods.iter().map(|m| (&m.name, &m.descriptor))) {
        return throws("JVMCFRE106 duplicate method", Part::Method(i));
    }
    Ok(())
}

/// Which is the first that was there before.
pub(crate) fn again<T: Ord>(mut all: impl Iterator<Item = T>) -> Option<usize> {
    let mut seen = BTreeSet::new();
    all.position(|one| !seen.insert(one))
}

/// The tag of the first constant that names a module or a package, which only a module's own class file may have, and where
/// it is.
fn of_a_module(bytes: &[u8]) -> Result<Option<(u8, usize)>, Stop> {
    let found = In(bytes).first_tag(|tag| matches!(tag, 19 | 20))?;
    Ok(found.map(|(tag, rest)| (tag, bytes.len() - rest)))
}

fn place_of(bytes: &[u8], part: Part) -> Result<usize, Stop> {
    Ok(bytes.len() - In(bytes).goes_to(part)?)
}
