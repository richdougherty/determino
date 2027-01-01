//! As HotSpot goes over them: first all constants for what they are, then each for what it names, and then from the front to the
//! back. Of a class's attributes those with lists in them come after all the others.

use super::*;
use std::collections::{BTreeMap, BTreeSet};

/// The longest code that a method can have.
const MOST_CODE: u32 = 65535;

/// The attributes that a field, a method or a part of a record can have only once, if its version knows them.
const ONCE: [&str; 7] = [
    "RuntimeVisibleAnnotations",
    "RuntimeInvisibleAnnotations",
    "RuntimeVisibleTypeAnnotations",
    "RuntimeInvisibleTypeAnnotations",
    "RuntimeVisibleParameterAnnotations",
    "RuntimeInvisibleParameterAnnotations",
    "AnnotationDefault",
];
/// How many of them: not only a method has the first.
const NOT_ONLY_METHODS: usize = 4;

struct Looks<'a> {
    given: Given<'a>,
    /// The class, as an error names it: once the file has told its name, by that.
    class: String,
    r: Bytes<'a>,
    pool: Pool<'a>,
}

pub(super) fn goes_over(given: Given) -> Result<(), Wrong> {
    let mut looks =
        Looks { given, class: given.class.into(), r: Bytes { all: given.bytes, at: 8 }, pool: Pool(vec![]) };
    looks.constants()?;
    looks.class()
}

/// An attribute's name, and how long it says to be.
struct Attribute<'a> {
    name: &'a [u8],
    length: u32,
}

impl Attribute<'_> {
    fn is(&self, name: &str) -> bool {
        self.name == name.as_bytes()
    }
}

impl<'a> Looks<'a> {
    fn wrong<T>(&self, what: impl std::fmt::Display) -> Result<T, Wrong> {
        Err(Wrong::Format(format!("{what} in class file {}", self.class)))
    }

    fn holds(&self, is: bool, what: impl FnOnce() -> String) -> Result<(), Wrong> {
        if is {
            Ok(())
        } else {
            self.wrong(what())
        }
    }

    /// That so many bytes are there, before any of them is looked at.
    fn has(&self, n: usize) -> Result<(), Wrong> {
        Bytes { ..self.r }.take(n).map(|_| ())
    }

    fn u2(&mut self) -> Result<u16, Wrong> {
        self.r.u2()
    }

    fn skips(&mut self, n: u32) -> Result<(), Wrong> {
        self.r.take(n as usize).map(|_| ())
    }

    fn constants(&mut self) -> Result<(), Wrong> {
        // The first one's tag is there too.
        self.has(3)?;
        let n = self.u2()?;
        self.holds(n > 0, || "Illegal constant pool size 0".into())?;
        let mut all = vec![Entry::default()];
        while all.len() < n as usize {
            let at = self.r.at;
            let c = self.constant(all.len(), n as usize)?;
            all.push(Entry { at, ..c });
            if matches!(c.tag, LONG | DOUBLE) {
                all.push(Entry::default());
            }
        }
        self.pool = Pool(all);
        for (i, c) in (0..).zip(&self.pool.0) {
            self.names_others(i, c)?;
        }
        Ok(())
    }

    /// The one of this number, of so many.
    fn constant(&mut self, number: usize, of: usize) -> Result<Entry<'a>, Wrong> {
        let class = &self.class;
        let tag = self.r.u1()?;
        let mut c = Entry { tag, ..Entry::default() };
        // Each is there together with the tag of what comes next.
        let since = |from: u16| {
            if self.given.version >= from {
                return Ok(());
            }
            self.wrong(format!("Class file version does not support constant tag {tag}"))
        };
        match tag {
            TEXT => {
                let n = self.r.u2()? as usize;
                self.has(n + 1)?;
                c.text = self.r.take(n)?;
                let is_loose = self.given.version <= LOOSE_TEXTS;
                self.holds(is_text(c.text, is_loose), || "Illegal UTF8 string in constant pool".into())?;
            }
            CLASS | STRING | TYPE => {
                if tag == TYPE {
                    since(JAVA_7)?;
                }
                self.has(3)?;
                c.first = self.r.u2()?;
            }
            HANDLE => {
                since(JAVA_7)?;
                self.has(4)?;
                (c.first, c.second) = (self.r.u1()? as u16, self.r.u2()?);
            }
            INT | FLOAT | FIELD | METHOD | METHOD_OF_INTERFACE | NAME_AND_TYPE | DYNAMIC | DYNAMIC_CALL => {
                match tag {
                    DYNAMIC => since(JAVA_11)?,
                    DYNAMIC_CALL => since(JAVA_7)?,
                    _ => {}
                }
                self.has(5)?;
                (c.first, c.second) = (self.r.u2()?, self.r.u2()?);
            }
            LONG | DOUBLE => {
                self.holds(number + 1 < of, || format!("Invalid constant pool entry {number}"))?;
                self.has(9)?;
                self.r.take(8)?;
            }
            // Those of modules are told of when their class is known to be none.
            MODULE | PACKAGE if self.given.version >= JAVA_9 => {
                self.has(3)?;
                c.first = self.r.u2()?;
            }
            _ => return Err(Wrong::Format(format!("Unknown constant tag {tag} in class file {class}"))),
        }
        Ok(c)
    }

    /// That what a constant names is there and is what it should be.
    fn names_others(&self, number: u16, c: &Entry) -> Result<(), Wrong> {
        let pool = &self.pool;
        let index = |i: u16, is: bool, kind: &str| {
            if is {
                return Ok(());
            }
            let class = &self.class;
            Err(Wrong::Format(format!("Invalid constant pool index {i} in class file {class}{kind}")))
        };
        match c.tag {
            CLASS | STRING | TYPE => index(c.first, pool.is(c.first, TEXT), ""),
            FIELD | METHOD | METHOD_OF_INTERFACE => {
                index(c.first, pool.is(c.first, CLASS), "")?;
                index(c.second, pool.is(c.second, NAME_AND_TYPE), "")
            }
            NAME_AND_TYPE => {
                index(c.first, pool.is(c.first, TEXT), "")?;
                index(c.second, pool.is(c.second, TEXT), "")
            }
            DYNAMIC | DYNAMIC_CALL => index(c.second, pool.is(c.second, NAME_AND_TYPE), ""),
            HANDLE => {
                let (kind, i) = (c.first, c.second);
                let Some(of) = pool.get(i) else { return index(i, false, "") };
                match kind {
                    1..=4 => index(i, of.tag == FIELD, " (not a field)"),
                    5 | 8 => index(i, of.tag == METHOD, " (not a method)"),
                    6 | 7 => {
                        let is = of.tag == METHOD || of.tag == METHOD_OF_INTERFACE && self.given.version >= JAVA_8;
                        index(i, is, " (not a method)")
                    }
                    9 => index(i, of.tag == METHOD_OF_INTERFACE, " (not an interface method)"),
                    _ => self.wrong(format!("Bad method handle kind at constant pool index {number}")),
                }
            }
            _ => Ok(()),
        }
    }

    fn class(&mut self) -> Result<(), Wrong> {
        self.has(8)?;
        let flags = self.u2()?;
        if flags & IS_MODULE != 0 && self.given.version >= JAVA_9 {
            let what = format!("{} is not a class because access_flag ACC_MODULE is set", self.class);
            return Err(Wrong::Throws("java/lang/NoClassDefFoundError", what));
        }
        let is_array = |name: &[u8]| name.first() == Some(&b'[');
        let this = self.u2()?;
        self.holds(self.pool.is(this, CLASS), || format!("Invalid this class index {this} in constant pool"))?;
        self.holds(!is_array(self.pool.class(this)), || "Bad class name".into())?;
        self.class = java_utf8(self.pool.class(this));
        if let Some(c) = self.pool.0.iter().find(|c| matches!(c.tag, MODULE | PACKAGE)) {
            return self.wrong(format!("Unknown constant tag {}", c.tag));
        }
        let above = self.u2()?;
        let is_object = above == 0 && self.pool.class(this) == b"java/lang/Object";
        self.holds(is_object || self.pool.is(above, CLASS), || format!("Invalid superclass index {above}"))?;
        self.holds(!is_array(self.pool.class(above)), || "Bad superclass name".into())?;
        let n = self.u2()?;
        self.has(2 * n as usize)?;
        for _ in 0..n {
            let i = self.u2()?;
            self.holds(self.pool.is(i, CLASS), || format!("Interface name has bad constant pool index {i}"))?;
            self.holds(!is_array(self.pool.class(i)), || "Bad interface name".into())?;
        }
        for _ in 0..self.u2()? {
            self.field()?;
        }
        for _ in 0..self.u2()? {
            self.method(flags & INTERFACE != 0)?;
        }
        self.attributes_of_class(flags)?;
        if self.r.at < self.r.all.len() {
            return Err(Wrong::Format(format!("Extra bytes at the end of class file {}", self.class)));
        }
        Ok(())
    }

    fn attribute(&mut self, says: &str) -> Result<Attribute<'a>, Wrong> {
        self.has(6)?;
        let (i, length) = (self.u2()?, self.r.u4()?);
        self.holds(self.pool.is(i, TEXT), || format!("{says} index {i}"))?;
        Ok(Attribute { name: self.pool.text(i), length })
    }

    /// One of `Synthetic` and `Deprecated`, which say all by being there. Whether it is.
    fn is_bare(&self, a: &Attribute, of: &str) -> Result<bool, Wrong> {
        let Some(name) = ["Synthetic", "Deprecated"].into_iter().find(|n| a.is(n)) else { return Ok(false) };
        self.holds(a.length == 0, || format!("Invalid {name} {of} attribute length {}", a.length))?;
        Ok(true)
    }

    /// Notes an attribute that there can be only once; `of` is what has it.
    fn notes(&self, seen: &mut BTreeSet<&'a [u8]>, a: &Attribute<'a>, of: &str) -> Result<(), Wrong> {
        self.holds(seen.insert(a.name), || format!("Multiple {} attributes{of}", java_utf8(a.name)))
    }

    /// What a `Signature` names.
    fn signature(&mut self) -> Result<(), Wrong> {
        let i = self.u2()?;
        self.holds(self.pool.is(i, TEXT), || format!("Invalid Signature attribute at constant pool index {i}"))
    }

    fn field(&mut self) -> Result<(), Wrong> {
        self.has(8)?;
        let (flags, name, of) = (self.u2()?, self.u2()?, self.u2()?);
        for (i, what) in [(name, "name"), (of, "signature")] {
            self.holds(self.pool.is(i, TEXT), || format!("Invalid constant pool index {i} for field {what}"))?;
        }
        let mut seen = BTreeSet::new();
        for _ in 0..self.u2()? {
            let a = self.attribute("Invalid field attribute")?;
            if flags & STATIC != 0 && a.is("ConstantValue") {
                self.holds(seen.insert(a.name), || "Duplicate ConstantValue attribute".into())?;
                self.holds(a.length == 2, || format!("Invalid ConstantValue field attribute length {}", a.length))?;
                let i = self.u2()?;
                self.fits_field(i, self.pool.text(of))?;
            } else if self.is_bare(&a, "field")? || self.given.version < JAVA_5 {
                self.skips(a.length)?;
            } else if a.is("Signature") {
                self.notes(&mut seen, &a, " for field")?;
                self.holds(a.length == 2, || format!("Wrong size {} for field's Signature attribute", a.length))?;
                self.signature()?;
            } else {
                if ONCE[..NOT_ONLY_METHODS].iter().any(|n| a.is(n)) {
                    self.notes(&mut seen, &a, " for field")?;
                }
                self.skips(a.length)?;
            }
        }
        Ok(())
    }

    /// That the constant is one for a field of this type.
    fn fits_field(&self, i: u16, of: &[u8]) -> Result<(), Wrong> {
        let Some(c) = self.pool.get(i) else {
            return self.wrong(format!("Bad initial value index {i} in ConstantValue attribute"));
        };
        let wants = match of {
            b"J" => LONG,
            b"F" => FLOAT,
            b"D" => DOUBLE,
            b"B" | b"C" | b"S" | b"Z" | b"I" => INT,
            [b'L', ..] => {
                let is = of == b"Ljava/lang/String;" && c.tag == STRING;
                return self.holds(is, || "Bad string initial value".into());
            }
            _ => return self.wrong(format!("Unable to set initial value {i}")),
        };
        self.holds(c.tag == wants, || "Inconsistent constant value type".into())
    }

    fn method(&mut self, in_interface: bool) -> Result<(), Wrong> {
        self.has(8)?;
        let (flags, name, of) = (self.u2()?, self.u2()?, self.u2()?);
        for (i, what) in [(name, "name"), (of, "signature")] {
            self.holds(self.pool.is(i, TEXT), || format!("Illegal constant pool index {i} for method {what}"))?;
        }
        if in_interface && self.pool.text(name) == b"<init>" {
            let class = &self.class;
            let what = format!("Interface cannot have a method named <init>, class file {class}");
            return Err(Wrong::Format(what));
        }
        let has_no_code = flags & (NATIVE | ABSTRACT) != 0;
        let arguments = slots(self.pool.text(of)) + (flags & STATIC == 0) as usize;
        let mut seen = BTreeSet::new();
        for _ in 0..self.u2()? {
            let a = self.attribute("Invalid method attribute name")?;
            if a.is("Code") {
                self.holds(!has_no_code, || "Code attribute in native or abstract methods".into())?;
                self.notes(&mut seen, &a, "")?;
                self.code(a.length, arguments)?;
            } else if a.is("Exceptions") {
                self.notes(&mut seen, &a, "")?;
                let n = self.u2()?;
                self.has(2 * n as usize)?;
                for _ in 0..n {
                    let i = self.u2()?;
                    let is = self.pool.is(i, CLASS);
                    self.holds(is, || format!("Exception name has bad type at constant pool {i}"))?;
                }
                let is = a.length == 2 + 2 * n as u32;
                self.holds(is, || "Exceptions attribute has wrong length".into())?;
            } else if a.is("MethodParameters") {
                self.notes(&mut seen, &a, "")?;
                let behind = |_| Wrong::Unknown("an attribute MethodParameters behind the end");
                let n = self.r.u1().map_err(behind)?;
                if a.length != 1 + 4 * n as u32 {
                    let what = format!("Invalid MethodParameters method attribute length {} in class file", a.length);
                    return Err(Wrong::Format(what));
                }
                self.r.take(4 * n as usize).map_err(behind)?;
            } else if self.is_bare(&a, "method")? || self.given.version < JAVA_5 {
                self.skips(a.length)?;
            } else if a.is("Signature") {
                self.notes(&mut seen, &a, " for method")?;
                self.holds(a.length == 2, || format!("Invalid Signature attribute length {}", a.length))?;
                self.signature()?;
            } else {
                if ONCE.iter().any(|n| a.is(n)) {
                    self.notes(&mut seen, &a, " for method")?;
                }
                self.skips(a.length)?;
            }
        }
        let is_there = has_no_code || seen.contains(&b"Code"[..]);
        self.holds(is_there, || "Absent Code attribute in method that is not native or abstract".into())
    }

    fn code(&mut self, all: u32, arguments: usize) -> Result<(), Wrong> {
        self.has(8)?;
        let (_stack, locals, length) = (self.u2()?, self.u2()?, self.r.u4()?);
        self.holds(arguments <= locals as usize, || "Arguments can't fit into locals".into())?;
        let is_possible = (1..=MOST_CODE).contains(&length);
        self.holds(is_possible, || format!("Invalid method Code length {length}"))?;
        self.skips(length)?;
        let handlers = self.u2()?;
        self.has(8 * handlers as usize)?;
        for _ in 0..handlers {
            let (from, to, at, class) = (self.u2()?, self.u2()?, self.u2()?, self.u2()?);
            self.holds(from < to && to as u32 <= length, || "Illegal exception table range".into())?;
            self.holds((at as u32) < length, || "Illegal exception table handler".into())?;
            let is_class = class == 0 || self.pool.is(class, CLASS);
            self.holds(is_class, || "Catch type in exception table has bad constant type".into())?;
        }
        let mut found = 12 + length as u64 + 8 * handlers as u64;
        let (mut has_frames, mut variables, mut typed) = (false, vec![], vec![]);
        for _ in 0..self.u2()? {
            let a = self.attribute("Invalid code attribute name")?;
            found += 6 + a.length as u64;
            if a.is("LineNumberTable") {
                let n = self.u2()?;
                let is = a.length == 2 + 4 * n as u32;
                self.holds(is, || "LineNumberTable attribute has wrong length".into())?;
                self.has(4 * n as usize)?;
                for _ in 0..n {
                    let (at, _line) = (self.u2()?, self.u2()?);
                    self.holds((at as u32) < length, || "Invalid pc in LineNumberTable".into())?;
                }
            } else if a.is("LocalVariableTable") {
                self.variables("LocalVariableTable", &a, length, locals, &mut variables)?;
            } else if a.is("LocalVariableTypeTable") && self.given.version >= JAVA_5 {
                self.variables("LocalVariableTypeTable", &a, length, locals, &mut typed)?;
            } else {
                if a.is("StackMapTable") && self.given.version >= JAVA_6 {
                    self.holds(!has_frames, || "Multiple StackMapTable attributes".into())?;
                    has_frames = true;
                }
                self.skips(a.length)?;
            }
        }
        // It counts in 32 bits.
        self.holds(all == found as u32, || "Code segment has wrong length".into())?;
        self.are_one_each(&variables, &typed)
    }

    /// Where local variables are, and which: from where on, how long, name and place.
    fn variables(
        &mut self,
        table: &str,
        a: &Attribute,
        length: u32,
        locals: u16,
        all: &mut Vec<[u16; 4]>,
    ) -> Result<(), Wrong> {
        let n = self.u2()?;
        self.holds(a.length == 2 + 10 * n as u32, || format!("{table} has wrong length"))?;
        self.has(10 * n as usize)?;
        for _ in 0..n {
            let (from, long, name, of, at) = (self.u2()?, self.u2()?, self.u2()?, self.u2()?, self.u2()?);
            self.holds((from as u32) < length, || format!("Invalid start_pc {from} in {table}"))?;
            let is = from as u32 + long as u32 <= length;
            self.holds(is, || format!("Invalid length {long} in {table}"))?;
            let is = self.pool.is(name, TEXT);
            self.holds(is, || format!("Name index {name} in {table} has bad constant type"))?;
            let is = self.pool.is(of, TEXT);
            self.holds(is, || format!("Signature index {of} in {table} has bad constant type"))?;
            let is_wide = table == "LocalVariableTable" && matches!(self.pool.text(of), b"J" | b"D");
            let is = at as u32 + (is_wide as u32) < locals as u32;
            self.holds(is, || format!("Invalid index {at} in {table}"))?;
            all.push([from, long, name, at]);
        }
        Ok(())
    }

    /// No variable is in a table twice, and each with a generic type is in the other table too.
    fn are_one_each(&self, variables: &[[u16; 4]], typed: &[[u16; 4]]) -> Result<(), Wrong> {
        let twice = |table: &str, v: &[u16; 4]| {
            let name = java_utf8(self.pool.text(v[2]));
            self.wrong(format!("Duplicated {table} attribute entry for '{name}'"))
        };
        let mut all = BTreeMap::new();
        for v in variables {
            if all.insert(v, false).is_some() && self.given.version >= JAVA_5 {
                return twice("LocalVariableTable", v);
            }
        }
        for v in typed {
            match all.get_mut(v) {
                None => {
                    let (name, class) = (java_utf8(self.pool.text(v[2])), &self.class);
                    let what = format!("LVTT entry for '{name}' in class file {class} does not match any LVT entry");
                    return Err(Wrong::Format(what));
                }
                Some(true) => return twice("LocalVariableTypeTable", v),
                Some(is_typed) => *is_typed = true,
            }
        }
        Ok(())
    }

    fn attributes_of_class(&mut self, flags: u16) -> Result<(), Wrong> {
        let version = self.given.version;
        let mut seen = BTreeSet::new();
        // Of those that come later: where each is, and how long it says to be.
        let mut lists = BTreeMap::new();
        for _ in 0..self.u2()? {
            let a = self.attribute("Attribute name has bad constant pool")?;
            let needs = match a.name {
                b"SourceFile" | b"SourceDebugExtension" | b"InnerClasses" | b"Synthetic" | b"Deprecated" => 0,
                b"Signature" | b"EnclosingMethod" => JAVA_5,
                n if ONCE[..NOT_ONLY_METHODS].iter().any(|o| o.as_bytes() == n) => JAVA_5,
                b"BootstrapMethods" => JAVA_7,
                b"NestMembers" | b"NestHost" => JAVA_11,
                b"Record" => JAVA_16,
                b"PermittedSubclasses" => JAVA_17,
                _ => u16::MAX,
            };
            if version < needs {
                self.skips(a.length)?;
                continue;
            }
            if self.is_bare(&a, "classfile")? {
                continue;
            }
            if a.is("SourceFile") {
                self.holds(a.length == 2, || "Wrong SourceFile attribute length".into())?;
            }
            self.notes(&mut seen, &a, "")?;
            let has = |other: &str| seen.contains(other.as_bytes());
            match a.name {
                b"SourceFile" => {
                    let i = self.u2()?;
                    let is = self.pool.is(i, TEXT);
                    self.holds(is, || format!("Invalid SourceFile attribute at constant pool index {i}"))?;
                }
                b"Signature" => {
                    self.holds(a.length == 2, || format!("Wrong Signature attribute length {}", a.length))?;
                    let i = self.u2()?;
                    let is = self.pool.is(i, TEXT);
                    self.holds(is, || format!("Invalid constant pool index {i} in Signature attribute"))?;
                }
                b"EnclosingMethod" => {
                    self.holds(a.length == 4, || format!("Wrong EnclosingMethod attribute length {}", a.length))?;
                    let (class, method) = (self.u2()?, self.u2()?);
                    self.holds(class != 0, || "Invalid class index in EnclosingMethod attribute".into())?;
                    let of = |what: &str| format!("Invalid or out-of-bounds {what} index in EnclosingMethod attribute");
                    self.holds(self.pool.is(class, CLASS), || of("class"))?;
                    self.holds(method == 0 || self.pool.is(method, NAME_AND_TYPE), || of("method"))?;
                }
                b"BootstrapMethods" => self.bootstraps(a.length)?,
                b"NestHost" => {
                    let both = "Conflicting NestMembers and NestHost attributes";
                    self.holds(!has("NestMembers"), || both.into())?;
                    self.holds(a.length == 2, || "Wrong NestHost attribute length".into())?;
                    let i = self.u2()?;
                    let is = self.pool.is(i, CLASS);
                    self.holds(is, || format!("Nest-host class_info_index {i} has bad constant type"))?;
                }
                _ => {
                    if a.is("NestMembers") {
                        let both = "Conflicting NestHost and NestMembers attributes";
                        self.holds(!has("NestHost"), || both.into())?;
                    }
                    if a.is("PermittedSubclasses") && flags & FINAL != 0 {
                        let class = &self.class;
                        let what = format!("PermittedSubclasses attribute in final class file {class}");
                        return Err(Wrong::Format(what));
                    }
                    lists.insert(a.name, (self.r.at, a.length));
                    self.skips(a.length)?;
                }
            }
        }
        let end = self.r.at;
        let from = |name: &[u8]| lists.get(name).copied();
        if let Some((at, length)) = from(b"InnerClasses") {
            self.r.at = at;
            let n = self.inner_classes()?;
            let is = version < JAVA_5 || length == 2 + 8 * n as u32;
            self.holds(is, || "Wrong InnerClasses attribute length".into())?;
        }
        if let Some((at, length)) = from(b"NestMembers") {
            self.r.at = at;
            self.classes("Nest member class_info_index", "NestMembers", length)?;
        }
        if let Some((at, length)) = from(b"Record") {
            self.r.at = at;
            let n = self.record()?;
            self.holds(length as u64 == n, || "Record attribute has wrong length".into())?;
        }
        if let Some((at, length)) = from(b"PermittedSubclasses") {
            self.r.at = at;
            self.classes("Permitted subclass class_info_index", "PermittedSubclasses", length)?;
        }
        self.r.at = end;
        let is_dynamic = |c: &Entry| matches!(c.tag, DYNAMIC | DYNAMIC_CALL);
        // That a constant has the descriptor of a method is found with the constants, so it is told instead of this.
        let has_wrong_type = |c: &Entry| {
            let named = self.pool.get(c.second).filter(|_| c.tag == DYNAMIC);
            named.is_some_and(|n| self.pool.text(n.second).starts_with(b"("))
        };
        let all = &self.pool.0;
        let is =
            seen.contains(&b"BootstrapMethods"[..]) || !all.iter().any(is_dynamic) || all.iter().any(has_wrong_type);
        self.holds(is, || "Missing BootstrapMethods attribute".into())
    }

    /// A list of classes.
    fn classes(&mut self, each: &str, attribute: &str, length: u32) -> Result<(), Wrong> {
        let n = self.u2()?;
        self.has(2 * n as usize)?;
        for _ in 0..n {
            let i = self.u2()?;
            self.holds(self.pool.is(i, CLASS), || format!("{each} {i} has bad constant type"))?;
        }
        self.holds(length == 2 + 2 * n as u32, || format!("Wrong {attribute} attribute length"))
    }

    fn bootstraps(&mut self, length: u32) -> Result<(), Wrong> {
        let from = self.r.at;
        self.holds(length >= 2, || format!("Invalid BootstrapMethods attribute length {length}"))?;
        self.has(length as usize)?;
        let n = self.u2()?;
        let dynamic = self.pool.0.iter().filter(|c| matches!(c.tag, DYNAMIC | DYNAMIC_CALL));
        let most = dynamic.map(|c| c.first).max();
        self.holds(most.is_none_or(|i| i < n), || "Short length on BootstrapMethods".into())?;
        let (room, mut used) = ((length as usize - 2) / 2, 0);
        for _ in 0..n {
            self.has(4)?;
            let (handle, arguments) = (self.u2()?, self.u2()?);
            let is = self.pool.is(handle, HANDLE);
            self.holds(is, || format!("bootstrap_method_index {handle} has bad constant type"))?;
            self.holds(used + 1 + (arguments as usize) < room, || {
                "Invalid BootstrapMethods num_bootstrap_methods or num_bootstrap_arguments value".into()
            })?;
            used += 2 + arguments as usize;
            self.has(2 * arguments as usize)?;
            for _ in 0..arguments {
                let i = self.u2()?;
                let is_value = |c: &Entry| matches!(c.tag, INT..=STRING | HANDLE | TYPE | DYNAMIC);
                let is = self.pool.get(i).is_some_and(is_value);
                self.holds(is, || format!("argument_index {i} has bad constant type"))?;
            }
        }
        self.holds(self.r.at == from + length as usize, || "Bad length on BootstrapMethods".into())
    }

    /// How many there are.
    fn inner_classes(&mut self) -> Result<u16, Wrong> {
        let n = self.u2()?;
        self.has(8 * n as usize)?;
        let mut all = vec![];
        for _ in 0..n {
            let inner = self.u2()?;
            let is = self.pool.is(inner, CLASS);
            self.holds(is, || format!("inner_class_info_index {inner} has bad constant type"))?;
            let outer = self.u2()?;
            let is = outer == 0 || self.pool.is(outer, CLASS);
            self.holds(is, || format!("outer_class_info_index {outer} has bad constant type"))?;
            let is_array = self.pool.class(outer).first() == Some(&b'[');
            self.holds(!is_array, || "Outer class is an array class".into())?;
            let name = self.u2()?;
            let is = name == 0 || self.pool.is(name, TEXT);
            self.holds(is, || format!("inner_name_index {name} has bad constant type"))?;
            self.holds(inner != outer, || "Class is both outer and inner class".into())?;
            all.push((inner, outer, name, self.u2()?));
        }
        // The first entry of each class. A class twice, or one that is in itself, ends the search.
        let outer: BTreeMap<u16, u16> = all.iter().rev().map(|e| (e.0, e.1)).collect();
        let mut twice = BTreeMap::new();
        for e in &all {
            twice.entry(e.0).or_insert_with(Vec::new).push(e);
        }
        for e in &all {
            let around = std::iter::successors(Some(e.1), |c| outer.get(c).copied().filter(|c| *c != 0));
            if around.take(all.len() + 1).any(|c| c == e.0) {
                break;
            }
            if let [first, second, ..] = twice[&e.0][..] {
                self.holds(self.given.version < JAVA_5 || first != second, || {
                    "Duplicate entry in InnerClasses attribute".into()
                })?;
                break;
            }
        }
        Ok(n)
    }

    /// How long a `Record` is that has its parts.
    fn record(&mut self) -> Result<u64, Wrong> {
        let mut found = 2;
        for _ in 0..self.u2()? {
            self.has(6)?;
            for what in ["name", "descriptor"] {
                let i = self.u2()?;
                let is = self.pool.is(i, TEXT);
                self.holds(is, || format!("Invalid constant pool index {i} for {what} in Record attribute"))?;
            }
            found += 6;
            let mut seen = BTreeSet::new();
            for _ in 0..self.u2()? {
                let a = self.attribute("Invalid Record attribute name")?;
                found += 6 + a.length as u64;
                let of = " for Record component";
                if a.is("Signature") {
                    self.notes(&mut seen, &a, of)?;
                    let is = a.length == 2;
                    self.holds(is, || format!("Invalid Signature attribute length {} in Record component", a.length))?;
                    self.signature()?;
                } else {
                    if ONCE[..NOT_ONLY_METHODS].iter().any(|n| a.is(n)) {
                        self.notes(&mut seen, &a, of)?;
                    }
                    self.skips(a.length)?;
                }
            }
        }
        Ok(found)
    }
}

/// How many local variables a method's arguments take.
fn slots(descriptor: &[u8]) -> usize {
    let mut rest = descriptor.strip_prefix(b"(").unwrap_or(descriptor);
    let mut n = 0;
    while let Some(first) = rest.first().filter(|b| **b != b')') {
        let dims = rest.iter().take_while(|b| **b == b'[').count();
        let of = rest.get(dims);
        let long = match of {
            Some(b'L') => rest.iter().position(|b| *b == b';').unwrap_or(rest.len() - 1) + 1,
            _ => dims + 1,
        };
        n += if matches!(first, b'J' | b'D') { 2 } else { 1 };
        rest = rest.get(long..).unwrap_or(&[]);
    }
    n
}
