//! What names and descriptors a program's class file can have: those of classes, fields and methods, wherever a constant or
//! a member says one. Each JVM has its own words for those that can't be, and they differ in where they look.

use super::classfile::{ClassFile, Const, In, Member};
use super::flags::again;
use super::flavour::Flavour;
use super::loaders::MOST_DIMENSIONS;
use super::thread::Trouble;
use super::Jvm;
use crate::guest::Stop;

const FORMAT: &str = "java/lang/ClassFormatError";
const STATIC: u16 = 8;
/// Tags of constants.
const CLASS: u8 = 7;
const FIELD: u8 = 9;
const METHOD: u8 = 10;
const METHOD_OF_INTERFACE: u8 = 11;
const NAME_AND_TYPE: u8 = 12;
const HANDLE: u8 = 15;
const TYPE: u8 = 16;
const DYNAMIC: u8 = 17;
const DYNAMIC_CALL: u8 = 18;
/// The kinds of a handle for a method: from that of a virtual one on. The last but one makes an object.
const HANDLES_OF_METHODS: std::ops::RangeInclusive<u16> = 5..=9;
const MAKES: u16 = 8;
/// From this version of class files on, a name can have any letters but a few. Before, it was one of Java's identifiers.
const ANY_LETTERS: u16 = 49;
const JAVA_7: u16 = 51;

#[derive(Clone, Copy, PartialEq)]
enum Of {
    Class,
    Field,
    Method,
}

/// What is wrong with a descriptor.
enum Wrong {
    TooManyDimensions,
    /// It has the name of a class, which can't be one.
    Class,
    Else,
}

fn format(what: String) -> Trouble {
    Trouble::Throw(FORMAT, Some(what))
}

/// By the rules from Java 5 on.
fn is_unqualified(name: &str, of: Of) -> bool {
    let wrong: &[char] = match of {
        Of::Class => &['.', ';', '['],
        Of::Field => &['.', ';', '[', '/'],
        Of::Method => &['.', ';', '[', '/', '<', '>'],
    };
    !name.contains(wrong) && name.split('/').all(|part| !part.is_empty())
}

/// How much of it is an identifier, or several with `/` between them. HotSpot asks Java which other letters can be in one.
fn identifier(text: &str, slashes: bool) -> usize {
    let (mut was_slash, mut end) = (false, 0);
    for c in text.chars() {
        let can_be = match c {
            '/' => slashes && !was_slash,
            '0'..='9' => end > 0,
            _ => c == '_' || c == '$' || if c.is_ascii() { c.is_ascii_alphabetic() } else { c.is_alphanumeric() },
        };
        if !can_be {
            return end;
        }
        was_slash = c == '/';
        end += c.len_utf8();
    }
    if was_slash {
        0
    } else {
        end
    }
}

/// What is behind the first type in a descriptor.
fn behind_type(text: &str, version: u16, can_be_void: bool) -> Result<&str, Wrong> {
    let element = text.trim_start_matches('[');
    let dimensions = text.len() - element.len();
    if dimensions > MOST_DIMENSIONS {
        return Err(Wrong::TooManyDimensions);
    }
    match element.bytes().next().ok_or(Wrong::Else)? {
        b'Z' | b'B' | b'C' | b'S' | b'I' | b'J' | b'F' | b'D' => Ok(&element[1..]),
        b'V' if can_be_void && dimensions == 0 => Ok(&element[1..]),
        b'L' if version < ANY_LETTERS => match identifier(&element[1..], true) {
            0 => Err(Wrong::Else),
            n => element[1 + n..].strip_prefix(';').ok_or(Wrong::Else),
        },
        b'L' => match element[1..].split_once(';').ok_or(Wrong::Else)? {
            (name, behind) if is_unqualified(name, Of::Class) => Ok(behind),
            _ => Err(Wrong::Class),
        },
        _ => Err(Wrong::Else),
    }
}

fn is_type(text: &str, version: u16) -> Result<(), Wrong> {
    match behind_type(text, version, false)? {
        "" => Ok(()),
        _ => Err(Wrong::Else),
    }
}

fn is_of_method(text: &str, version: u16) -> Result<(), Wrong> {
    let mut rest = text.strip_prefix('(').ok_or(Wrong::Else)?;
    while !rest.starts_with(')') {
        rest = behind_type(rest, version, false)?;
    }
    match behind_type(&rest[1..], version, true)? {
        "" => Ok(()),
        _ => Err(Wrong::Else),
    }
}

impl ClassFile {
    /// Two texts by the number of the constant that has both.
    fn named(&self, at: u16) -> Result<(u16, &str, u16, &str), Stop> {
        let Const::Pair(NAME_AND_TYPE, name, descriptor) = *self.get(at)? else {
            return Err(Stop("a class file whose constant should be a name and a type".into()));
        };
        Ok((name, self.text(name)?, descriptor, self.text(descriptor)?))
    }
}

/// The version of class files that a constant came with, if there is one of this tag.
fn since(tag: u8) -> Option<u16> {
    match tag {
        1 | 3..=12 => Some(0),
        HANDLE | TYPE | DYNAMIC_CALL => Some(JAVA_7),
        // Of modules and packages.
        19 | 20 => Some(53),
        DYNAMIC => Some(55),
        _ => None,
    }
}

impl Jvm {
    /// The error for the first constant of a kind that there isn't, or not in class files of its version.
    pub(crate) fn has_known_constants(&self, bytes: &[u8], class: &str) -> Result<(), Trouble> {
        let version = bytes.get(6..8).map_or(0, |v| u16::from_be_bytes([v[0], v[1]]));
        // Bytes that end too early are told so later.
        let found = In(bytes).first_tag(|tag| since(tag).is_none_or(|from| version < from));
        let Ok(Some((tag, rest))) = found else { return Ok(()) };
        let is_of_module = matches!(tag, 19 | 20);
        Err(format(match (self.flavour, since(tag)) {
            (Flavour::HotSpot, Some(_)) if !is_of_module => {
                format!("Class file version does not support constant tag {tag} in class file {class}")
            }
            (Flavour::HotSpot, _) => format!("Unknown constant tag {tag} in class file {class}"),
            (Flavour::OpenJ9, from) => {
                let what = match from {
                    None => "JVMCFRE067 unknown constant pool entry tag".into(),
                    Some(JAVA_7) => {
                        "JVMCFRE129 constant pool entry not valid in class files with versions < 51.0".into()
                    }
                    Some(from) => {
                        let code = if is_of_module { 151 } else { 153 };
                        format!("JVMCFRE{code} Constant pool entry not valid in class files with versions < {from}.0")
                    }
                };
                format!("{what}; class={class}, offset={}", bytes.len() - rest)
            }
        }))
    }

    fn hotspots<'a>(&self, file: &'a ClassFile) -> Hotspots<'a> {
        let (tells_of_class, need_void) =
            (self.version.tells_of_class_in_descriptor, self.version.initializers_return_nothing);
        Hotspots { file, tells_of_class, need_void }
    }

    fn openj9s<'a>(&self, file: &'a ClassFile) -> Openj9s<'a> {
        let (looks_at_all, calls_need_void) =
            (self.version.looks_at_all_names, self.version.initializers_return_nothing);
        Openj9s { file, looks_at_all, calls_need_void }
    }

    /// The error for the first name or descriptor among the constants of a program's class that can't be one.
    pub(crate) fn has_legal_constants(&self, file: &ClassFile) -> Result<(), Trouble> {
        match self.flavour {
            Flavour::HotSpot => self.hotspots(file).constants(),
            Flavour::OpenJ9 => Ok(()),
        }
    }

    /// And among its fields and methods.
    pub(crate) fn has_legal_members(&self, file: &ClassFile) -> Result<(), Trouble> {
        match self.flavour {
            Flavour::HotSpot => self.hotspots(file).members(),
            Flavour::OpenJ9 => self.openj9s(file).all(),
        }
    }
}

struct Hotspots<'a> {
    file: &'a ClassFile,
    /// That it is the class's name that is wrong in a field's descriptor.
    tells_of_class: bool,
    /// Wherever `<init>` and `<clinit>` have a descriptor, it is one that returns nothing.
    need_void: bool,
}

impl Hotspots<'_> {
    fn constants(&self) -> Result<(), Trouble> {
        let class = &self.file.name;
        for (i, c) in self.file.consts.iter().enumerate() {
            match *c {
                Const::Text(CLASS, name) => self.class(self.file.text(name)?)?,
                Const::Text(TYPE, descriptor) => self.of_method("type", self.file.text(descriptor)?)?,
                Const::Pair(NAME_AND_TYPE, ..) => {
                    let (name_at, name, descriptor_at, descriptor) = self.file.named(i as u16)?;
                    if let Some(at) =
                        [(descriptor, descriptor_at), (name, name_at)].iter().find(|t| t.0.is_empty()).map(|t| t.1)
                    {
                        let what = format!("Illegal zero length constant pool entry at {at} in class {class}");
                        return Err(format(what));
                    }
                    if descriptor.starts_with('(') {
                        self.name(name, Of::Method)?;
                        self.of_method(name, descriptor)?;
                    } else {
                        self.name(name, Of::Field)?;
                        self.of_field(name, descriptor)?;
                    }
                }
                Const::Pair(tag @ (FIELD | DYNAMIC), _, named) => {
                    let (_, name, _, descriptor) = self.file.named(named)?;
                    if descriptor.starts_with('(') {
                        let what = if tag == FIELD { "Field" } else { "CONSTANT_Dynamic" };
                        return Err(self.illegal(what, name, descriptor));
                    }
                }
                Const::Pair(tag @ (METHOD | METHOD_OF_INTERFACE | DYNAMIC_CALL), _, named) => {
                    let (at, name, _, descriptor) = self.file.named(named)?;
                    if !descriptor.starts_with('(') {
                        return Err(self.illegal("Method", name, descriptor));
                    }
                    if tag == METHOD && name.starts_with('<') {
                        if name != "<init>" {
                            return Err(self.bad("method", at));
                        } else if !descriptor.ends_with(")V") {
                            return Err(self.illegal("Method", name, descriptor));
                        }
                    }
                }
                Const::Pair(HANDLE, kind, of) if HANDLES_OF_METHODS.contains(&kind) => {
                    let Const::Pair(_, _, named) = *self.file.get(of)? else { continue };
                    let (at, name, ..) = self.file.named(named)?;
                    match (kind, name) {
                        (MAKES, "<init>") | (9, _) => {}
                        (MAKES, _) => return Err(self.bad("constructor", at)),
                        (_, "<init>") => return Err(self.bad("method", at)),
                        _ => {}
                    }
                }
                _ => {}
            }
        }
        Ok(())
    }

    fn members(&self) -> Result<(), Trouble> {
        let class = &self.file.name;
        if let Some(name) = again(self.file.interfaces.iter()).map(|i| &self.file.interfaces[i]) {
            return Err(format(format!("Duplicate interface name \"{name}\" in class file {class}")));
        }
        let twice = |all: &[Member], what: &str| {
            let again = &all[again(all.iter().map(|m| (&m.name, &m.descriptor)))?];
            let (name, descriptor) = (&again.name, &again.descriptor);
            Some(format(format!(
                "Duplicate {what} name \"{name}\" with signature \"{descriptor}\" in class file {class}"
            )))
        };
        for f in &self.file.fields {
            self.name(&f.name, Of::Field)?;
            self.of_field(&f.name, &f.descriptor)?;
        }
        if let Some(error) = twice(&self.file.fields, "field") {
            return Err(error);
        }
        for m in &self.file.methods {
            self.name(&m.name, Of::Method)?;
            self.of_method(&m.name, &m.descriptor)?;
            if places(&m.descriptor) + (m.flags & STATIC == 0) as usize > MOST_ARGUMENTS {
                return Err(format(format!("Too many arguments in method signature in class file {class}")));
            }
            // From before Java 7 it is no initializer if it isn't static, or anything.
            let is_wrong = match &*m.name {
                "<init>" => !m.descriptor.ends_with(")V"),
                "<clinit>" => self.file.version >= JAVA_7 && m.descriptor != "()V",
                _ => false,
            };
            if is_wrong {
                return Err(self.illegal("Method", &m.name, &m.descriptor));
            }
        }
        twice(&self.file.methods, "method").map_or(Ok(()), Err)
    }

    fn name(&self, name: &str, of: Of) -> Result<(), Trouble> {
        let is_legal = match name {
            "<init>" | "<clinit>" if of == Of::Method => true,
            _ if self.file.version < ANY_LETTERS => !name.is_empty() && identifier(name, false) == name.len(),
            _ => is_unqualified(name, of),
        };
        let what = if of == Of::Field { "field" } else { "method" };
        let error = || format(format!("Illegal {what} name \"{name}\" in class {}", self.file.name));
        is_legal.then_some(()).ok_or_else(error)
    }

    fn class(&self, name: &str) -> Result<(), Trouble> {
        let is_legal = if name.starts_with('[') {
            match is_type(name, self.file.version) {
                Err(Wrong::Else) => false,
                Err(wrong) => return Err(self.wrong(&wrong)),
                Ok(()) => true,
            }
        } else if self.file.version < ANY_LETTERS {
            !name.is_empty() && identifier(name, true) == name.len()
        } else {
            is_unqualified(name, Of::Class)
        };
        let error = || format(format!("Illegal class name \"{name}\" in class file {}", self.file.name));
        is_legal.then_some(()).ok_or_else(error)
    }

    fn of_field(&self, name: &str, descriptor: &str) -> Result<(), Trouble> {
        is_type(descriptor, self.file.version).map_err(|wrong| match wrong {
            Wrong::Else => self.illegal("Field", name, descriptor),
            _ if !self.tells_of_class => self.illegal("Field", name, descriptor),
            _ => self.wrong(&wrong),
        })
    }

    fn of_method(&self, name: &str, descriptor: &str) -> Result<(), Trouble> {
        if self.need_void && name.starts_with('<') {
            let is_free = name != "<clinit>" || self.file.version < JAVA_7 || descriptor == "()V";
            if !is_free || is_of_method(descriptor, self.file.version).is_ok() && !descriptor.ends_with(")V") {
                return Err(self.illegal("Method", name, descriptor));
            }
        }
        is_of_method(descriptor, self.file.version).map_err(|wrong| match wrong {
            Wrong::Else => self.illegal("Method", name, descriptor),
            _ => self.wrong(&wrong),
        })
    }

    fn wrong(&self, wrong: &Wrong) -> Trouble {
        let what = match wrong {
            Wrong::TooManyDimensions => "Array type descriptor has more than 255 dimensions",
            _ => "Class name is empty or contains illegal character in descriptor",
        };
        format(format!("{what} in class file {}", self.file.name))
    }

    fn bad(&self, what: &str, at: u16) -> Trouble {
        format(format!("Bad {what} name at constant pool index {at} in class file {}", self.file.name))
    }

    fn illegal(&self, what: &str, name: &str, descriptor: &str) -> Trouble {
        let class = &self.file.name;
        format(format!("{what} \"{name}\" in class {class} has illegal signature \"{descriptor}\""))
    }
}

struct Openj9s<'a> {
    file: &'a ClassFile,
    /// Of names with a type, too, that no other constant has.
    looks_at_all: bool,
    /// A call by `invokedynamic` of an `<init>` gives nothing, either.
    calls_need_void: bool,
}

const CLASS_NAME: &str = "JVMCFRE068 class name is invalid";
const FIELD_NAME: &str = "JVMCFRE114 field name is invalid";
const METHOD_NAME: &str = "JVMCFRE002 method name is invalid";
const FIELD_TYPE: &str = "JVMCFRE102 field signature invalid";
const METHOD_TYPE: &str = "JVMCFRE109 method signature invalid";
const TYPE_OF_METHOD: &str = "JVMCFRE128 methodtype signature invalid";
const DIMENSIONS: &str = "JVMCFRE115 array dimensions > 255";
const ARGUMENTS: &str = "JVMCFRE053 method has more than 255 argument slots";
/// How many places a method's arguments can take.
const MOST_ARGUMENTS: usize = 255;

/// How many places the arguments of a method take. A long and a double take two.
fn places(descriptor: &str) -> usize {
    let (mut rest, mut n) = (&descriptor[1..], 0);
    while !rest.starts_with(')') {
        n += if rest.starts_with(['J', 'D']) { 2 } else { 1 };
        let Ok(behind) = behind_type(rest, ANY_LETTERS, false) else { break };
        rest = behind;
    }
    n
}

impl Openj9s<'_> {
    fn all(&self) -> Result<(), Trouble> {
        for (i, c) in self.file.consts.iter().enumerate() {
            match *c {
                Const::Text(CLASS, name) => self.class(self.file.text(name)?)?,
                Const::Text(TYPE, descriptor) => {
                    self.of_method(self.file.text(descriptor)?).or_else(|_| self.wrong(TYPE_OF_METHOD))?;
                }
                Const::Pair(NAME_AND_TYPE, ..) if self.looks_at_all => {
                    let (_, name, _, descriptor) = self.file.named(i as u16)?;
                    if descriptor.starts_with('(') {
                        self.method(name)?;
                        self.of_method(descriptor)?;
                    } else {
                        self.of_field(descriptor)?;
                    }
                }
                Const::Pair(FIELD | DYNAMIC, _, named) => {
                    let (_, name, _, descriptor) = self.file.named(named)?;
                    self.field(name)?;
                    self.of_field(descriptor)?;
                }
                Const::Pair(tag @ (METHOD | METHOD_OF_INTERFACE | DYNAMIC_CALL), _, named) => {
                    let (_, name, _, descriptor) = self.file.named(named)?;
                    self.method(name)?;
                    if tag == METHOD && name == "<clinit>" {
                        return self.wrong(METHOD_NAME);
                    }
                    self.of_method(descriptor)?;
                    let gives_nothing = tag != DYNAMIC_CALL || self.calls_need_void;
                    if gives_nothing && name.starts_with('<') && !descriptor.ends_with('V') {
                        return self.wrong(METHOD_TYPE);
                    }
                    if places(descriptor) > MOST_ARGUMENTS {
                        return self.wrong(ARGUMENTS);
                    }
                }
                Const::Pair(HANDLE, kind, of) if HANDLES_OF_METHODS.contains(&kind) => {
                    let Const::Pair(_, _, named) = *self.file.get(of)? else { continue };
                    let (_, name, ..) = self.file.named(named)?;
                    if name == "<clinit>" || name == "<init>" && kind != MAKES {
                        return self.wrong(METHOD_NAME);
                    }
                }
                _ => {}
            }
        }
        for f in &self.file.fields {
            self.of_field(&f.descriptor).or_else(|_| self.wrong(FIELD_TYPE))?;
            self.field(&f.name)?;
        }
        for m in &self.file.methods {
            self.method(&m.name)?;
            self.of_method(&m.descriptor)?;
            let itself = (m.flags & STATIC == 0) as usize;
            let n = places(&m.descriptor);
            if self.file.version >= JAVA_7 && m.name == "<clinit>" && n != 0 {
                return self.wrong("JVMCFRE155 Method <clinit> has illegal signature");
            }
            if n + itself > MOST_ARGUMENTS {
                return self.wrong(ARGUMENTS);
            }
            if m.name.starts_with('<') && !m.descriptor.ends_with('V') {
                return self.wrong(METHOD_TYPE);
            }
        }
        Ok(())
    }

    /// It doesn't tell where that is.
    fn wrong(&self, what: &str) -> Result<(), Trouble> {
        Err(format(format!("{what}; class={}, offset=0", self.file.name)))
    }

    fn class(&self, name: &str) -> Result<(), Trouble> {
        let element = name.trim_start_matches('[');
        // One `/` before it is no matter.
        if element.len() == name.len() {
            let name = name.strip_prefix('/').unwrap_or(name);
            return if is_unqualified(name, Of::Class) { Ok(()) } else { self.wrong(CLASS_NAME) };
        }
        let plain = element.strip_suffix(';').unwrap_or(element);
        let is_legal = match element.bytes().next() {
            // It doesn't look whether there is a name between the two.
            Some(b'L') => element.ends_with(';') && is_unqualified(plain, Of::Class),
            Some(b'Z' | b'B' | b'C' | b'S' | b'I' | b'J' | b'F' | b'D') => element.len() == 1,
            _ => false,
        };
        match is_legal {
            _ if name.len() - element.len() > MOST_DIMENSIONS && is_unqualified(plain, Of::Class) => {
                self.wrong(DIMENSIONS)
            }
            true => Ok(()),
            false => self.wrong(CLASS_NAME),
        }
    }

    fn field(&self, name: &str) -> Result<(), Trouble> {
        if is_unqualified(name, Of::Field) {
            Ok(())
        } else {
            self.wrong(FIELD_NAME)
        }
    }

    fn method(&self, name: &str) -> Result<(), Trouble> {
        let is_legal = matches!(name, "<init>" | "<clinit>") || is_unqualified(name, Of::Method);
        if is_legal {
            Ok(())
        } else {
            self.wrong(METHOD_NAME)
        }
    }

    fn of_field(&self, descriptor: &str) -> Result<(), Trouble> {
        match is_type(&self.read(descriptor), ANY_LETTERS) {
            Ok(()) => Ok(()),
            Err(Wrong::TooManyDimensions) => self.wrong(DIMENSIONS),
            Err(_) => self.wrong(FIELD_TYPE),
        }
    }

    fn of_method(&self, descriptor: &str) -> Result<(), Trouble> {
        is_of_method(&self.read(descriptor), ANY_LETTERS).or_else(|_| self.wrong(METHOD_TYPE))
    }

    /// Before 25 a name of a class in it can begin with a `/`.
    fn read<'a>(&self, descriptor: &'a str) -> std::borrow::Cow<'a, str> {
        if self.looks_at_all {
            descriptor.into()
        } else {
            descriptor.replace("L/", "L").into()
        }
    }
}
