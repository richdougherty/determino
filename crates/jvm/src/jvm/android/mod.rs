//! What Android's runtime keeps otherwise than a JVM of OpenJDK's: where the fields of an object are, and Strings, whose
//! characters are in the object itself. As in Android 17's.

pub mod dalvik;
pub(crate) mod dex_files;

use crate::guest::{stop, Bytes, Request};
use crate::jvm::classfile::{text_of, units_of};
use crate::jvm::flavour::Flavour;
use crate::jvm::heap::{Kind, Object};
use crate::jvm::layout::OUTSIDE;
use crate::jvm::link::FINAL;
use crate::jvm::loaders::told;
use crate::jvm::slots::Slots;
use crate::jvm::{Element, Field, Jvm, Trouble};
use crate::memory::width::ByteOrder;
use serde::{Deserialize, Serialize};

/// Where a String has twice its length, and 1 more if its characters have two bytes each; and where they begin. Its hash
/// is between.
pub(crate) const COUNT: u32 = 8;
pub(crate) const LETTERS: u32 = 16;

const STRING: &str = "java/lang/String";

/// Places the fields of a class behind those of the class above, which end at `from`: references first, then the others by
/// their sizes, and of one size by their types. Those of one type stay in the file's order, which is that of their names. What is skipped for a longer one is used for a shorter one of the same class. The size isn't rounded up:
/// the fields of a class below go on from there.
pub(crate) fn place(from: u32, types: &[u8]) -> (Vec<u32>, u32) {
    let mut order: Vec<usize> = (0..types.len()).collect();
    order.sort_by_key(|i| b"JDIFCSZB".iter().position(|t| *t == types[*i]).map_or(0, |n| n + 1));
    let fields: Vec<Element> =
        types.iter().map(|t| Element::of(std::str::from_utf8(&[*t]).expect("a letter"))).collect();
    let (mut at, mut end, mut gaps) = (vec![0; fields.len()], from, Vec::<(u32, u32)>::new());
    for i in order {
        let size = fields[i].size() as u32;
        // Each gap is as long as its own address allows, so the shortest that has room has it without a rest before it.
        let fits = gaps.iter().enumerate().filter(|(_, g)| g.1 >= size).min_by_key(|(_, g)| g.1).map(|f| f.0);
        if let Some(g) = fits {
            let (start, long) = gaps.remove(g);
            at[i] = start;
            add_gaps(&mut gaps, start + size, start + long);
            continue;
        }
        let begins = end.next_multiple_of(size);
        add_gaps(&mut gaps, end, begins);
        at[i] = begins;
        end = begins + size;
    }
    (at, end)
}

fn add_gaps(gaps: &mut Vec<(u32, u32)>, mut from: u32, to: u32) {
    while from < to {
        let long = 1 << from.trailing_zeros().min((to - from).ilog2());
        gaps.push((from, long));
        from += long;
    }
}

/// What is done with a String's characters in one piece. Simple: a real one copies them in a loop or by `memcpy`.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Letters {
    /// A new String of a `char[]`, from where, and how many.
    OfChars,
    /// Of a `byte[]`, from where, how many, and the upper byte of all of them.
    OfBytes,
    /// Of a `byte[]` in UTF-8, from where, and how many.
    OfUtf8,
    /// Of a `byte[]` with the characters' own two bytes each, from which byte, and how many characters.
    OfPairs,
    /// Of a part of another: from where, and how many.
    OfText,
    /// From a String, from where, how many, into a `char[]`, and to where there.
    Into,
    /// The same into a `byte[]`, where each has one byte or two, and to which byte there.
    IntoBytes { wide: bool },
    /// Of a String, from where, and how many: a new `byte[]` in UTF-8.
    ToUtf8,
    /// The one of the same characters that is for all constants.
    Interned,
    /// The number that a native method has for the text.
    Heard,
}

impl Letters {
    pub(crate) fn needs(self) -> usize {
        match self {
            Letters::Interned | Letters::Heard => 1,
            Letters::OfBytes => 4,
            Letters::Into | Letters::IntoBytes { .. } => 5,
            _ => 3,
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let n = slots.len() - self.needs();
        let of = slots[n];
        if of == 0 {
            return Err(Trouble::Throw("java/lang/NullPointerException", None));
        }
        let at = |each: i64| {
            jvm.bytes_at(of, slots[n + 1], slots[n + 2]).map(|_| jvm.bytes_of(of) + (each * slots[n + 1]) as u64)
        };
        Ok(Request::Peek(match self {
            Letters::OfChars => {
                // Java code has looked at the bounds.
                let from = at(2)?;
                Bytes::At { from, count: 2 * slots[n + 2] as u32 }
            }
            Letters::OfPairs => Bytes::At { from: at(1)?, count: 2 * slots[n + 2] as u32 },
            Letters::OfBytes | Letters::OfUtf8 => Bytes::At { from: at(1)?, count: slots[n + 2] as u32 },
            _ => jvm.text_in_object(of)?,
        }))
    }

    /// What is stored next: a new object from where it begins, or only bytes somewhere.
    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, bytes: Vec<u8>) -> Result<Next, Trouble> {
        let a = slots.split_off(slots.len() - self.needs());
        let order = jvm.byte_order();
        let pairs = |b: &[u8]| -> Vec<u16> { b.chunks_exact(2).map(|b| order.number(b) as u16).collect() };
        let units = match self {
            Letters::OfChars | Letters::OfPairs => pairs(&bytes),
            Letters::OfBytes => bytes.iter().map(|b| (a[3] as u16) << 8 | *b as u16).collect(),
            Letters::OfUtf8 => String::from_utf8_lossy(&bytes).encode_utf16().collect(),
            _ => units_in(order, &bytes),
        };
        if self == Letters::Heard {
            slots.push(jvm.hears(text_of(&units)));
            return Ok(Next::Nothing);
        }
        if self == Letters::Interned {
            let s = jvm.interns(text_of(&units), a[0]);
            slots.push(s);
            return Ok(Next::Nothing);
        }
        if matches!(self, Letters::Into | Letters::IntoBytes { .. } | Letters::OfText | Letters::ToUtf8) {
            let (from, count) = (a[1] as usize, a[2] as usize);
            let Some(part) = units.get(from..from + count) else { return stop("characters outside a String")? };
            if self == Letters::ToUtf8 {
                // Half a pair becomes a question mark.
                let bytes = char::decode_utf16(part.iter().copied()).map(|c| c.unwrap_or('?'));
                let bytes = bytes.collect::<String>().into_bytes();
                let Some((array, at)) = jvm.new_bytes(bytes.len() as u32) else { return stop("the class of bytes")? };
                slots.push(array);
                return Ok(if bytes.is_empty() { Next::Nothing } else { Next::Store(at, bytes) });
            }
            if matches!(self, Letters::Into | Letters::IntoBytes { .. }) && part.is_empty() {
                return Ok(Next::Nothing);
            }
            if self == Letters::Into {
                let part = part.iter().flat_map(|u| order.bytes(*u as i64, 2)).collect();
                return Ok(Next::Store(jvm.element(a[3], a[4], Element::Char)?, part));
            }
            if let Letters::IntoBytes { wide } = self {
                let size = if wide { 2 } else { 1 };
                let part = part.iter().flat_map(|u| order.bytes(*u as i64, size)).collect();
                return Ok(Next::Store(jvm.element(a[3], a[4], Element::Byte)?, part));
            }
            let (at, all) = jvm.new_android_text(part)?;
            slots.push(at);
            return Ok(Next::Fill(at, all));
        }
        let (at, all) = jvm.new_android_text(&units)?;
        slots.push(at);
        Ok(Next::Fill(at, all))
    }
}

pub(crate) enum Next {
    Nothing,
    Fill(i64, Vec<u8>),
    Store(u64, Vec<u8>),
}

/// The characters in the bytes of a String from its count on.
pub(crate) fn units_in(order: ByteOrder, bytes: &[u8]) -> Vec<u16> {
    let count = order.number(&bytes[..4]) as u32;
    let letters = &bytes[(LETTERS - COUNT) as usize..];
    match count & 1 {
        0 => letters[..(count / 2) as usize].iter().map(|b| *b as u16).collect(),
        _ => letters[..2 * (count / 2) as usize].chunks_exact(2).map(|b| order.number(b) as u16).collect(),
    }
}

impl Jvm {
    pub(crate) fn is_android_text(&self, class: u32) -> bool {
        self.flavour == Flavour::Art && *self.classes[class as usize].name == *STRING
    }

    /// The bytes of a String from its count to the end of its object.
    pub(crate) fn text_in_object(&self, string: i64) -> Result<Bytes, Trouble> {
        let o = self.object(string)?;
        if !self.is_android_text(o.class) || o.kind != Kind::Instance {
            return stop("another object in the place of a String")?;
        }
        Ok(Bytes::At { from: o.at + COUNT as u64, count: 8 * o.words - COUNT })
    }

    /// A new String, and all its bytes from where it begins.
    pub(crate) fn new_android_text(&mut self, units: &[u16]) -> Result<(i64, Vec<u8>), Trouble> {
        let order = self.byte_order();
        // Those of ASCII but for the nought.
        let is_narrow = units.iter().all(|u| (1..0x80).contains(u));
        let count = 2 * units.len() as i64 + !is_narrow as i64;
        let mut all = vec![0; COUNT as usize];
        all.extend(order.bytes(count, 4));
        all.extend([0; 4]);
        match is_narrow {
            true => all.extend(units.iter().map(|u| *u as u8)),
            false => all.extend(units.iter().flat_map(|u| order.bytes(*u as i64, 2))),
        }
        self.room(all.len() as u64)?;
        let class = self.class_names[STRING];
        Ok((self.make(class, all.len() as u64, Kind::Instance), all))
    }

    /// The checks of `System.arraycopy`, in its order and with its texts.
    pub(super) fn android_copy_checks(&self, from: i64, at: i64, to: i64, to_at: i64, n: i64) -> Result<(), Trouble> {
        let null = |what: &str| Trouble::Throw("java/lang/NullPointerException", Some(format!("{what} == null")));
        let (a, b) = match (from, to) {
            (0, _) => return Err(null("src")),
            (_, 0) => return Err(null("dst")),
            _ => (self.class_of(from)?, self.class_of(to)?),
        };
        for (c, what) in [(a, "source"), (b, "destination")] {
            if c.element.is_none() {
                return Err(self.flavour.no_store(format!("{what} of type {} is not an array", told(&c.name))));
            }
        }
        let length = |array| match self.object(array).map(|o| &o.kind) {
            Ok(Kind::Array(n)) => *n as i64,
            _ => 0,
        };
        let (have, room) = (length(from), length(to));
        if at < 0 || to_at < 0 || n < 0 || at > have - n || to_at > room - n {
            let text = format!("src.length={have} srcPos={at} dst.length={room} dstPos={to_at} length={n}");
            return Err(Trouble::Throw("java/lang/ArrayIndexOutOfBoundsException", Some(text)));
        }
        let of_numbers = |c: &crate::jvm::Class| c.element.as_ref().is_some_and(|e| e.len() == 1);
        if a.name != b.name && (of_numbers(a) || of_numbers(b)) {
            let text = format!("Incompatible types: src={}, dst={}", told(&a.name), told(&b.name));
            return Err(self.flavour.no_store(text));
        }
        Ok(())
    }

    /// What is said of an element of a copy that the other array doesn't take.
    pub(super) fn not_copied(&self, at: i64, element: i64, to: i64) -> Result<String, Trouble> {
        let [of, to] = [told(&self.class_of(element)?.name), told(&self.class_of(to)?.name)];
        Ok(format!("source[{at}] of type {of} cannot be stored in destination array of type {to}"))
    }

    pub(super) fn not_stored(&self, element: i64, to: i64) -> Result<String, Trouble> {
        let [of, to] = [told(&self.class_of(element)?.name), told(&self.class_of(to)?.name)];
        Ok(format!("{of} cannot be stored in an array of type {to}"))
    }

    /// That of a text of the JVM's own.
    pub(crate) fn android_text_of(&mut self, text: &str) -> Result<(i64, Vec<u8>), Trouble> {
        self.new_android_text(&units_of(text))
    }
}

impl Jvm {
    /// The methods of Android's class library that this machine has to have itself but doesn't, and then those that it has
    /// though they have code of their own.
    pub fn natives(&mut self) -> [Vec<String>; 2] {
        let Some(library) = self.library.clone() else { return Default::default() };
        let (mut lacks, mut replaces) = (vec![], vec![]);
        for (dex, class) in library.below("").filter_map(|f| library.file(f)).filter_map(|f| library.in_dex(f)) {
            for m in class.methods() {
                let Some(id) = dex.methods.get(m.id as usize) else { continue };
                let parts = (dex.descriptor(class.ty), dex.name(id.name), dex.method_type(id.proto as u32));
                let (Ok(of), Ok(name), Ok(takes)) = parts else { continue };
                let name = format!("{}.{name}{takes}", of.trim_start_matches('L').trim_end_matches(';'));
                let asks = std::panic::AssertUnwindSafe(|| self.native(&name).is_some());
                match (m.flags & 0x100 != 0, std::panic::catch_unwind(asks).unwrap_or(false)) {
                    (true, false) => lacks.push(name),
                    (false, true) if Self::is_in_place_of_javas(&name) => replaces.push(name),
                    _ => {}
                }
            }
        }
        lacks.sort();
        replaces.sort();
        [lacks, replaces]
    }
}

impl Jvm {
    /// How far into the class's object its static fields begin: behind the fields of `Class`, and behind the table of its
    /// methods if there can be objects of it.
    fn statics_of_android_from(&self, class: u32) -> u32 {
        let c = &self.classes[class as usize];
        let size = self.class_names.get("java/lang/Class").map_or(0, |k| self.classes[*k as usize].size);
        if c.flags & 0x600 != 0 {
            return size;
        }
        // The number of methods, and a pointer to the table for those of interfaces.
        let methods = c.virtuals.iter().filter(|(s, _)| self.is_in_table(class, *s)).count() as u32;
        (size + 4).next_multiple_of(8) + 8 + 8 * methods
    }

    /// Whether the class has a place for this method in its table: one that no class can override has none of its own.
    fn is_in_table(&self, class: u32, selector: u32) -> bool {
        let mut class = class;
        loop {
            let of = &self.classes[class as usize].virtuals;
            let Ok(at) = of.binary_search_by_key(&selector, |v| v.0) else { return false };
            let m = &self.methods[of[at].1 as usize];
            let by = &self.classes[m.class as usize];
            if m.flags & FINAL == 0 || by.flags & 0x200 != 0 {
                return true;
            }
            let Some(above) = by.above else { return false };
            class = above;
        }
    }

    /// What `Unsafe` has as the place of a static field: that in the object of its class. Here it is elsewhere.
    pub(crate) fn offset_of_static(&self, class: u32, at: u32) -> u32 {
        self.statics_of_android_from(class) + at - OUTSIDE
    }

    /// Where the static field is that is meant by this offset in an object, if it is a class's and there is one.
    pub(crate) fn static_by_offset(&self, o: &Object, offset: i64, count: i64) -> Option<u64> {
        let Kind::Mirror(class) = o.kind else { return None };
        if self.flavour != Flavour::Art || offset < self.classes[o.class as usize].size as i64 {
            return None;
        }
        let at = offset - self.statics_of_android_from(class) as i64 + OUTSIDE as i64;
        let c = &self.classes[class as usize];
        let size = |f: &Field| Element::of(&f.descriptor).size() as i64;
        let found = c.statics.iter().any(|f| at >= f.at as i64 && at + count <= f.at as i64 + size(f));
        found.then(|| c.statics_at + at as u64)
    }
}

/// Whether `dalvikvm` takes this option with a meaning that is here: a property, the sizes of the heap and of a thread's stack,
/// the interpreter alone, and the words for assertions, which it takes and does nothing about. It knows none of a JVM's
/// `-XX:` options or those for modules, and says `Unknown argument` to them.
pub(crate) fn is_androids_option(text: &str) -> bool {
    const ASSERTIONS: [&str; 8] = [
        "-ea",
        "-da",
        "-esa",
        "-dsa",
        "-enableassertions",
        "-disableassertions",
        "-enablesystemassertions",
        "-disablesystemassertions",
    ];
    let is_size = ["-Xmx", "-Xms", "-Xss"].iter().any(|o| text.strip_prefix(o).is_some_and(|n| !n.is_empty()));
    text.starts_with("-D") || is_size || text == "-Xint" || ASSERTIONS.contains(&text)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn what_is_skipped_for_a_long_field_is_used_for_shorter_ones() {
        // An int, a long, a byte, a reference and a char, behind a header of 8 bytes.
        assert_eq!(place(8, b"IJBLC"), (vec![12, 16, 26, 8, 24], 27));
        assert_eq!(place(27, b"BC"), (vec![27, 28], 30));
        assert_eq!(place(13, b"JBC"), (vec![16, 13, 14], 24));
    }

    /// As a real Android 17 has them: seen in its compiled code for a class with one field of each type, by their names
    /// `b`, `c`, `d`, `f`, `i`, `l`, `o`, `s` and `z`.
    #[test]
    fn fields_of_one_size_are_placed_by_their_types() {
        assert_eq!(place(8, b"BCDFIJLSZ"), (vec![41, 36, 24, 32, 12, 16, 8, 38, 40], 42));
    }
}
