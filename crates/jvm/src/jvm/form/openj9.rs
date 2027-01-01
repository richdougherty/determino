//! As OpenJ9 goes over them: twice, both times from the front to the back. First it reads all and sees whether everything is
//! there and is as long as it says; then it looks whether what names a constant names one of the right kind. An error says where
//! in the file it is.

use super::*;
use crate::jvm::names::is_descriptor;
use std::collections::BTreeSet;

const INDEX: &str = "045 constant pool index out of range";
const NO_NAME: &str = "061 name must be a UTF8 string";
const NO_DESCRIPTOR: &str = "064 descriptor must be a UTF8 string";
const NO_BOOTSTRAP: &str = "131 BootstrapMethods attribute required by invokedynamic is absent or too small";
/// Attributes may have attributes in them, and so on. A JVM's stack has an end.
const DEEPEST: usize = 500;

/// Whose attributes they are.
#[derive(Clone, Copy, PartialEq)]
enum Of {
    /// A code of this length.
    Code(u32),
    Other,
}

struct Looks<'a> {
    given: Given<'a>,
    r: Bytes<'a>,
    pool: Pool<'a>,
    /// It goes over them for the second time.
    again: bool,
    flags: u16,
    /// How many methods for dynamic constants and calls there have to be.
    bootstraps: usize,
}

/// What is known of one's attributes once all are read.
#[derive(Default)]
struct Seen {
    code: Option<u32>,
    constant: Option<u16>,
    bootstraps: bool,
}

/// `all`: that what one constant names of another is what it should be too.
pub(super) fn goes_over(given: Given, all: bool) -> Result<(), Wrong> {
    let r = Bytes { all: given.bytes, at: 8 };
    let mut looks = Looks { given, r, pool: Pool(vec![]), again: false, flags: 0, bootstraps: 0 };
    looks.constants()?;
    let from = looks.r.at;
    looks.class()?;
    if !all {
        return Ok(());
    }
    looks.again = true;
    looks.names_others()?;
    looks.r.at = from;
    looks.class()
}

impl<'a> Looks<'a> {
    fn wrong<T>(&self, what: &str, at: usize) -> Result<T, Wrong> {
        Err(Wrong::Format(format!("JVMCFRE{what}; class={}, offset={at}", self.given.class)))
    }

    /// Of the second time.
    fn holds(&self, is: bool, what: &str, at: usize) -> Result<(), Wrong> {
        if is || !self.again {
            Ok(())
        } else {
            self.wrong(what, at)
        }
    }

    /// That a constant of this number is there, and that it is of this kind.
    fn names(&self, i: u16, tag: u8, what: &str, at: usize) -> Result<(), Wrong> {
        self.holds(self.pool.has(i), INDEX, at)?;
        self.holds(self.pool.is(i, tag), what, at)
    }

    fn constants(&mut self) -> Result<(), Wrong> {
        let n = self.r.u2()?;
        if n == 0 {
            return self.wrong("023 constant pool empty", 8);
        }
        let mut all = vec![Entry::default()];
        while all.len() < n as usize {
            let at = self.r.at;
            let tag = self.r.u1()?;
            let mut c = Entry { tag, at, ..Entry::default() };
            let since = match tag {
                HANDLE | TYPE | DYNAMIC_CALL => JAVA_7,
                MODULE | PACKAGE => JAVA_9,
                DYNAMIC => JAVA_11,
                _ => 0,
            };
            if self.given.version < since {
                let (code, a) = match since {
                    JAVA_7 => (129, "constant"),
                    JAVA_9 => (151, "Constant"),
                    _ => (153, "Constant"),
                };
                let what = format!("{code} {a} pool entry not valid in class files with versions < {since}.0");
                return self.wrong(&what, at);
            }
            match tag {
                TEXT => {
                    let n = self.r.u2()? as usize;
                    c.text = self.r.take(n)?;
                    if !is_text(c.text, self.given.version <= LOOSE_TEXTS) {
                        return self.wrong("111 malformed UTF8", at + 2);
                    }
                }
                CLASS | STRING | TYPE | MODULE | PACKAGE => c.first = self.r.u2()?,
                HANDLE => (c.first, c.second) = (self.r.u1()? as u16, self.r.u2()?),
                INT | FLOAT | FIELD | METHOD | METHOD_OF_INTERFACE | NAME_AND_TYPE | DYNAMIC | DYNAMIC_CALL => {
                    (c.first, c.second) = (self.r.u2()?, self.r.u2()?);
                }
                LONG | DOUBLE => {
                    self.r.take(8)?;
                    if all.len() + 1 >= n as usize {
                        return self.wrong(INDEX, self.r.at - 1);
                    }
                }
                _ => return self.wrong("067 unknown constant pool entry tag", at),
            }
            all.push(c);
            if matches!(tag, LONG | DOUBLE) {
                all.push(Entry::default());
            }
        }
        self.pool = Pool(all);
        Ok(())
    }

    fn names_others(&mut self) -> Result<(), Wrong> {
        const NAME_AND_TYPE_WANTED: &str = "089 expecting name and type";
        for c in &self.pool.0 {
            let (first, second, at) = (c.first, c.second, c.at);
            match c.tag {
                CLASS => self.names(first, TEXT, NO_NAME, at)?,
                STRING => self.names(first, TEXT, "051 string constant must be a string", at)?,
                TYPE => self.names(first, TEXT, NO_DESCRIPTOR, at)?,
                FIELD | METHOD | METHOD_OF_INTERFACE => {
                    self.names(first, CLASS, "024 class name must be a string", at)?;
                    self.names(second, NAME_AND_TYPE, NAME_AND_TYPE_WANTED, at)?;
                }
                NAME_AND_TYPE => {
                    self.names(first, TEXT, NO_NAME, at)?;
                    self.names(second, TEXT, NO_DESCRIPTOR, at)?;
                }
                DYNAMIC | DYNAMIC_CALL => {
                    self.names(second, NAME_AND_TYPE, NAME_AND_TYPE_WANTED, at)?;
                    self.bootstraps = self.bootstraps.max(first as usize + 1);
                }
                HANDLE => {
                    let fits = match self.pool.get(second).map(|of| of.tag) {
                        None => false,
                        Some(FIELD) => (1..=4).contains(&first),
                        Some(METHOD) => (5..=8).contains(&first),
                        Some(METHOD_OF_INTERFACE) => {
                            first == 9 || matches!(first, 6 | 7) && self.given.version >= JAVA_8
                        }
                        Some(_) => {
                            let what = "123 MethodHandle constants must refer to either a field or method reference";
                            return self.wrong(what, at);
                        }
                    };
                    self.holds(fits, INDEX, at)?;
                }
                MODULE => return self.wrong("149 Unknown constant tag 19 in class file", at),
                PACKAGE => return self.wrong("150 Unknown constant tag 20 in class file", at),
                _ => {}
            }
        }
        Ok(())
    }

    fn class(&mut self) -> Result<(), Wrong> {
        let from = self.r.at;
        Bytes { ..self.r }.take(8)?;
        self.flags = self.r.u2()?;
        if self.flags & IS_MODULE != 0 && self.given.version >= JAVA_9 {
            let class = self.given.class;
            let what = "module-info is not a class because access_flag ACC_MODULE is set";
            let what = format!("JVMCFRE152 {what}; class={class}, offset={from}");
            return Err(Wrong::Throws("java/lang/NoClassDefFoundError", what));
        }
        let (this, above, n) = (self.r.u2()?, self.r.u2()?, self.r.u2()?);
        self.names(this, CLASS, "022 thisClass must be a class", from + 2)?;
        if above == 0 {
            let is_object = self.pool.class(this) == b"java/lang/Object";
            self.holds(is_object, "030 null superclass", from + 4)?;
        } else {
            self.names(above, CLASS, "105 superClass must be a class", from + 4)?;
        }
        for i in 0..n as usize {
            let interface = self.r.u2()?;
            self.names(interface, CLASS, "015 interfaces must be classes", from + 4 + 2 * i)?;
        }
        if self.flags & INTERFACE != 0 && above != 0 {
            let is = self.pool.class(above) == b"java/lang/Object";
            let what = "032 interface superclass must be java.lang.Object";
            self.holds(is, what, from + 4 + 2 * n as usize)?;
        }
        for _ in 0..self.r.u2()? {
            self.field()?;
        }
        for _ in 0..self.r.u2()? {
            self.method()?;
        }
        let seen = self.attributes(Of::Other, self.bootstraps, 0)?;
        self.holds(seen.bootstraps || self.bootstraps == 0, NO_BOOTSTRAP, 0)?;
        if self.r.at < self.r.all.len() {
            return self.wrong("118 extra bytes after EOF", self.r.at);
        }
        Ok(())
    }

    /// The flags, the name and the descriptor of a field or a method.
    fn member(&mut self) -> Result<(u16, u16, u16), Wrong> {
        let from = self.r.at;
        Bytes { ..self.r }.take(8)?;
        let (flags, name, of) = (self.r.u2()?, self.r.u2()?, self.r.u2()?);
        self.names(name, TEXT, NO_NAME, from + 2)?;
        self.names(of, TEXT, NO_DESCRIPTOR, from + 4)?;
        Ok((flags, name, of))
    }

    fn field(&mut self) -> Result<(), Wrong> {
        let from = self.r.at;
        let (flags, _, of) = self.member()?;
        let seen = self.attributes(Of::Other, 0, 0)?;
        let Some(i) = seen.constant.filter(|_| flags & (STATIC | FINAL) == STATIC | FINAL) else { return Ok(()) };
        let of = self.pool.text(of);
        let wants = match of.first() {
            Some(b'B' | b'C' | b'I' | b'S' | b'Z') => INT,
            Some(b'J') => LONG,
            Some(b'F') => FLOAT,
            Some(b'D') => DOUBLE,
            Some(b'L') => STRING,
            _ => 0,
        };
        let fits = self.pool.is(i, wants) && (wants != STRING || of == b"Ljava/lang/String;");
        self.holds(fits, "110 incompatible constant for field", from + 4)
    }

    fn method(&mut self) -> Result<(), Wrong> {
        let from = self.r.at;
        let (flags, name, _) = self.member()?;
        let in_interface = self.flags & INTERFACE != 0 && self.pool.text(name) == b"<init>";
        self.holds(!in_interface, "148 Interface cannot have a method named <init>", from)?;
        let seen = self.attributes(Of::Other, 0, 0)?;
        let is_long = seen.code.is_some_and(|n| n > 65535);
        self.holds(!is_long, "042 bytecode array size > 65535", from + 4)?;
        let has_none = flags & (NATIVE | ABSTRACT) != 0;
        let what = "014 Code attribute specified for a native or abstract method";
        self.holds(!has_none || seen.code.is_none(), what, from + 4)
    }

    /// Those of one. `bootstraps`: how many of them a list of bootstrap methods has to have.
    fn attributes(&mut self, of: Of, bootstraps: usize, deep: usize) -> Result<Seen, Wrong> {
        if deep > DEEPEST {
            return Err(Wrong::Unknown("attributes in attributes, so many of them,"));
        }
        let mut all = Seen::default();
        // What there can be only once: as it is read, and, later, among a member's.
        let (mut seen, mut twice) = (BTreeSet::new(), None);
        for _ in 0..self.r.u2()? {
            let from = self.r.at;
            Bytes { ..self.r }.take(6)?;
            let (i, length) = (self.r.u2()?, self.r.u4()?);
            if !self.pool.has(i) {
                return self.wrong(INDEX, from);
            } else if !self.pool.is(i, TEXT) {
                return self.wrong(NO_NAME, from);
            }
            let name = self.pool.text(i);
            let start = self.r.at;
            let once = match name {
                b"Signature" => "237 Multiple Signature attributes",
                b"SourceFile" => "119 multiple SourceFile attributes",
                b"SourceDebugExtension" => "139 Class has more than one SourceDebugExtension attribute",
                b"BootstrapMethods" => "130 multiple BootstrapMethods attributes",
                b"Record" => "167 multiple Record attributes",
                b"PermittedSubclasses" => "174 multiple PermittedSubclasses attributes",
                b"NestHost" | b"NestMembers" => "143 Multiple nest mates attributes",
                b"AnnotationDefault" => "140 method_info has more than one AnnotationDefault attribute",
                b"RuntimeVisibleAnnotations" | b"RuntimeInvisibleAnnotations" => {
                    "142 Class has more than one RuntimeInvisibleAnnotations or RuntimeVisibleAnnotations attribute"
                }
                b"RuntimeVisibleParameterAnnotations" | b"RuntimeInvisibleParameterAnnotations" => {
                    "141 method_info has more than one RuntimeInvisibleParameterAnnotations or \
                     RuntimeVisibleParameterAnnotations attribute"
                }
                b"RuntimeVisibleTypeAnnotations" | b"RuntimeInvisibleTypeAnnotations" => {
                    "137 Class has more than one RuntimeVisibleTypeAnnotations or RuntimeInvisibleTypeAnnotations \
                     attribute"
                }
                _ => "",
            };
            let key: &[u8] = if name == b"NestHost" { b"NestMembers" } else { name };
            if !once.is_empty() && !seen.insert(key) {
                return self.wrong(once, from);
            }
            let once = match name {
                b"Code" => "086 method has two Code attributes",
                b"Exceptions" => "038 method has two Exceptions attributes",
                b"MethodParameters" => "133 Method has two MethodParameters attributes",
                b"ConstantValue" => "025 field has two ConstantValue attributes",
                _ => "",
            };
            if !once.is_empty() && deep == 0 && !seen.insert(name) {
                twice = twice.or(Some((once, from)));
            }
            let sure = self.again;
            match name {
                b"SourceFile" => {
                    let i = self.r.u2()?;
                    self.names(i, TEXT, "081 source file must be a UTF8", from)?;
                }
                b"Signature" => {
                    let i = self.r.u2()?;
                    self.names(i, TEXT, "092 signature invalid", from)?;
                }
                b"ConstantValue" => {
                    let i = self.r.u2()?;
                    self.holds(self.pool.has(i), INDEX, from)?;
                    let is = self.pool.get(i).is_some_and(|c| matches!(c.tag, INT..=DOUBLE | STRING));
                    self.holds(is, "012 constant value must be a value", from)?;
                    all.constant = Some(i);
                }
                b"Code" => all.code = Some(self.code(from, deep)?),
                b"Exceptions" => self.classes("031 thrown exception must be a class", from)?,
                b"NestMembers" => {
                    self.classes("144 Member of nest attribute's nest host must be a constant class", from)?
                }
                b"NestHost" => {
                    let i = self.r.u2()?;
                    self.names(i, CLASS, "145 Nest host must be a constant class", from)?;
                }
                b"PermittedSubclasses" => {
                    // In older files nothing of it counts.
                    self.again &= self.given.version >= JAVA_16;
                    self.holds(self.flags & FINAL == 0, "175 final classes cannot be sealed", from)?;
                    self.classes("177 PermittedSubclasses class entry is not a class type", from)?;
                    self.again = sure;
                }
                b"EnclosingMethod" => {
                    let (class, method) = (self.r.u2()?, self.r.u2()?);
                    self.holds(seen.insert(name), "065 multiple enclosing method attributes", from)?;
                    self.names(class, CLASS, "078 enclosing method class index must reference a class", from)?;
                    if method != 0 {
                        let what = "108 enclosing method method index must reference a name and type";
                        self.names(method, NAME_AND_TYPE, what, from)?;
                    }
                }
                b"InnerClasses" => {
                    let is_first = seen.insert(name);
                    self.inner_classes(from, is_first)?;
                }
                b"LineNumberTable" => {
                    let n = self.r.u2()?;
                    Bytes { ..self.r }.take(4 * n as usize)?;
                    for _ in 0..n {
                        let (at, _line) = (self.r.u2()?, self.r.u2()?);
                        let is = matches!(of, Of::Code(n) if (at as u32) < n) || of == Of::Other;
                        self.holds(is, "070 line number PC invalid", from)?;
                    }
                }
                b"LocalVariableTable" | b"LocalVariableTypeTable" => {
                    self.variables(name == b"LocalVariableTable", of, from)?;
                }
                b"StackMapTable" => {
                    self.r.u2()?;
                    self.r.take(length.saturating_sub(2) as usize)?;
                    let what = "073 StackMap/StackMapTable attribute found outside Code attribute";
                    self.holds(of != Of::Other, what, from)?;
                    self.holds(seen.insert(name), "017 multiple StackMap/StackMapTable attributes", from)?;
                }
                b"MethodParameters" => {
                    let n = self.r.u1()?;
                    self.r.take(4 * n as usize)?;
                }
                b"BootstrapMethods" => {
                    all.bootstraps = true;
                    self.methods_for_dynamic(from, bootstraps)?;
                }
                b"Record" => {
                    for _ in 0..self.r.u2()? {
                        Bytes { ..self.r }.take(6)?;
                        let (i, of) = (self.r.u2()?, self.r.u2()?);
                        self.names(i, TEXT, "170 RecordComponent name must be a string", from)?;
                        self.names(of, TEXT, "171 RecordComponent descriptor must be a string", from)?;
                        self.attributes(Of::Other, 0, deep + 1)?;
                    }
                }
                b"RuntimeVisibleAnnotations" => {
                    self.annotations(length, from)?;
                    self.r.take(length as usize)?;
                }
                // Whatever is wrong with them, it goes on behind them, but has looked how many there are.
                b"RuntimeVisibleParameterAnnotations" => {
                    self.r.take(length.max(1) as usize)?;
                }
                b"AnnotationDefault" => {
                    if self.element(0).is_err() {
                        return Err(Wrong::Unknown("an AnnotationDefault with a fault"));
                    }
                }
                _ => {
                    self.r.take(length as usize)?;
                }
            }
            let end = start as u64 + length as u64;
            if self.r.at as u64 != end {
                let what = match (self.r.at as u64) < end {
                    true => "040 attribute length less than attribute data",
                    false => "069 attribute length greater than attribute data",
                };
                return self.wrong(what, from + 2);
            }
        }
        match twice {
            Some((what, at)) => self.wrong(what, at),
            None => Ok(all),
        }
    }

    /// A list of classes.
    fn classes(&mut self, what: &str, at: usize) -> Result<(), Wrong> {
        let n = self.r.u2()?;
        Bytes { ..self.r }.take(2 * n as usize)?;
        for _ in 0..n {
            let i = self.r.u2()?;
            self.names(i, CLASS, what, at)?;
        }
        Ok(())
    }

    /// How long it is.
    fn code(&mut self, at: usize, deep: usize) -> Result<u32, Wrong> {
        Bytes { ..self.r }.take(8)?;
        let (_stack, _locals, length) = (self.r.u2()?, self.r.u2()?, self.r.u4()?);
        self.r.take(length as usize)?;
        self.holds(length > 0, "071 bytecode array is empty", at)?;
        let n = self.r.u2()?;
        Bytes { ..self.r }.take(8 * n as usize)?;
        for _ in 0..n {
            self.r.take(6)?;
            let class = self.r.u2()?;
            if class != 0 {
                self.names(class, CLASS, "057 exception handler type must be a class", at)?;
            }
        }
        self.attributes(Of::Code(length), 0, deep + 1)?;
        Ok(length)
    }

    fn variables(&mut self, has_descriptors: bool, of: Of, at: usize) -> Result<(), Wrong> {
        let length = if let Of::Code(n) = of { n } else { u32::MAX };
        let n = self.r.u2()?;
        Bytes { ..self.r }.take(10 * n as usize)?;
        for _ in 0..n {
            let (from, long, name) = (self.r.u2()? as u32, self.r.u2()? as u32, self.r.u2()?);
            let (descriptor, _place) = (self.r.u2()?, self.r.u2()?);
            self.holds(from <= length, "019 local variable PC start invalid", at)?;
            self.holds(from + long <= length, "013 local variable PC length invalid", at)?;
            self.names(name, TEXT, "088 local variable name must be a string", at)?;
            self.names(descriptor, TEXT, "098 local variable signature must be a string", at)?;
            if has_descriptors {
                let text = java_utf8(self.pool.text(descriptor));
                let is = is_descriptor(&text, self.given.version);
                self.holds(is, "075 local variable signature invalid", at)?;
            }
        }
        Ok(())
    }

    fn inner_classes(&mut self, at: usize, is_first: bool) -> Result<(), Wrong> {
        let n = self.r.u2()?;
        Bytes { ..self.r }.take(8 * n as usize)?;
        self.holds(is_first, "066 multiple InnerClasses attributes", at)?;
        let (mut all, mut outers) = (vec![], std::collections::BTreeMap::new());
        for _ in 0..n {
            let (inner, outer, name, flags) = (self.r.u2()?, self.r.u2()?, self.r.u2()?, self.r.u2()?);
            self.names(inner, CLASS, "018 inner class must be a class", at)?;
            if outer != 0 {
                self.names(outer, CLASS, "052 outer class must be a class", at)?;
                let of = self.pool.class(outer);
                let empty = "182 The length of outer class name is zero in an InnerClasses attribute";
                self.holds(!of.is_empty(), empty, at)?;
                let array = "183 Outer class is an array class in an InnerClasses attribute";
                self.holds(of.first() != Some(&b'['), array, at)?;
            }
            if name != 0 {
                self.names(name, TEXT, "085 inner name must be a string", at)?;
            }
            all.push((inner, outer, name, flags));
            outers.insert(inner, outer);
        }
        if !self.again {
            return Ok(());
        }
        // If a class is in itself it doesn't look whether one is there twice.
        let is_in_itself = |e: &(u16, u16, u16, u16)| {
            let mut around = std::iter::successors(Some(e.1), |c| outers.get(c).copied()).take(all.len() + 2);
            around.any(|c| c != 0 && self.pool.class(c) == self.pool.class(e.0))
        };
        let mut seen = BTreeSet::new();
        let is = all.iter().any(is_in_itself) || all.iter().all(|e| seen.insert(e));
        self.holds(is, "097 duplicate inner class entry in InnerClasses attribute", at)
    }

    fn methods_for_dynamic(&mut self, at: usize, wanted: usize) -> Result<(), Wrong> {
        let n = self.r.u2()?;
        self.holds(wanted <= n as usize, NO_BOOTSTRAP, at)?;
        for j in 0..n {
            Bytes { ..self.r }.take(4)?;
            let (handle, arguments) = (self.r.u2()?, self.r.u2()?);
            let what = "127 bootstrap method index must refer to a MethodHandle constant pool entry";
            self.names(handle, HANDLE, what, at)?;
            Bytes { ..self.r }.take(2 * arguments as usize)?;
            for _ in 0..arguments {
                let i = self.r.u2()?;
                self.holds(self.pool.has(i), INDEX, at)?;
                let tag = self.pool.get(i).map_or(0, |c| c.tag);
                let what = format!(
                    "161 BootstrapMethod ({j}) arguments contain invalid constantpool entry at index (#{i}) of type \
                     ({tag})"
                );
                self.holds(matches!(tag, INT..=STRING | HANDLE | TYPE | DYNAMIC), &what, at)?;
            }
        }
        Ok(())
    }

    /// Goes over annotations, and comes back to where they begin. They may be wrong in any way but one.
    fn annotations(&mut self, length: u32, at: usize) -> Result<(), Wrong> {
        let from = self.r.at;
        let goes = |s: &mut Self| {
            for _ in 0..if length > 1 { s.r.u2()? } else { 0 } {
                s.annotation(0)?;
            }
            Ok(())
        };
        let found = goes(self);
        self.r.at = from;
        match found {
            Err(Wrong::Format(what)) => self.wrong(&what, at),
            Err(Wrong::Unknown(what)) => Err(Wrong::Unknown(what)),
            _ => Ok(()),
        }
    }

    /// `Short`: it is malformed, however. `Format`: what the error says.
    fn annotation(&mut self, deep: usize) -> Result<(), Wrong> {
        if deep > DEEPEST {
            return Err(Wrong::Unknown("annotations in annotations, so many of them,"));
        }
        let (class, n) = (self.r.u2()?, self.r.u2()?);
        self.is_near(class)?;
        for _ in 0..n {
            let name = self.r.u2()?;
            self.is_near(name)?;
            self.element(deep)?;
        }
        Ok(())
    }

    fn is_near(&self, i: u16) -> Result<(), Wrong> {
        if (i as usize) < self.pool.0.len() {
            Ok(())
        } else {
            Err(Wrong::Short)
        }
    }

    fn element(&mut self, deep: usize) -> Result<(), Wrong> {
        if deep > DEEPEST {
            return Err(Wrong::Unknown("annotations in annotations, so many of them,"));
        }
        match self.r.u1()? {
            b'B' | b'C' | b'D' | b'F' | b'I' | b'J' | b'S' | b'Z' | b's' | b'c' => {
                let i = self.r.u2()?;
                self.is_near(i)
            }
            b'e' => {
                let both = [self.r.u2()?, self.r.u2()?];
                let has = |is: fn(&Pool, u16) -> bool| both.iter().all(|i| is(&self.pool, *i));
                match () {
                    _ if !has(|pool, i| pool.has(i)) => Err(Wrong::Format(INDEX.into())),
                    _ if !has(|pool, i| pool.is(i, TEXT)) => Err(Wrong::Format(NO_NAME.into())),
                    _ => Ok(()),
                }
            }
            b'@' => self.annotation(deep + 1),
            b'[' => {
                for _ in 0..self.r.u2()? {
                    self.element(deep + 1)?;
                }
                Ok(())
            }
            _ => Err(Wrong::Short),
        }
    }
}
