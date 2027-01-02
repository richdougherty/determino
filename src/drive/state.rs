//! A world's own state as a tree: every field of every part, by the names that the code has for them.
//!
//! A place in it is a path of keys and indexes with `/` between them, as `machines/0/processes/0/threads`. What is
//! there is found in the world itself, and only so much of it is written as was asked for: the heap's bytes or a
//! file's contents are never written whole.

use crate::world::World;
use serde::ser::{self, Serialize};
use serde_json::{json, Map, Value};
use std::cell::Cell;
use std::fmt;

/// Of a longer array or object so many elements are given: the first ones.
pub const MOST: usize = 100;
/// The key of what stands for something that isn't given whole: how much there is, in words.
pub const MORE: &str = "...";
/// The key of the first elements of a long array or object, beside [`MORE`].
pub const FIRST: &str = "first";
/// An array of so many plain values at the most is given even where it would be too deep.
const SMALL: usize = 8;
/// So many letters of a longer text are given.
const LONG: usize = 200;

impl World {
    /// What is at a path, so many levels deep. The empty path is the world itself.
    ///
    /// - A struct or a map is an object, a list an array, an enum's variant with something in it an object of one key.
    /// - What is deeper than asked is `{"...": "12 entries"}`, or `{"...": "4096 bytes"}`; an array of a few plain
    ///   values is given all the same.
    /// - Of more than [`MOST`] elements of an array or a map the first are given: `{"...": "5000 entries", "first": [...]}`. A last part
    ///   of the path like `200..300` gives those elements.
    /// - A path that leads nowhere is an error that names the keys where it went wrong.
    pub fn state(&self, path: &str, depth: usize) -> Result<Value, String> {
        self.state_with(path, depth, MOST)
    }

    /// The same, where the first `most` elements of each longer array or object are given.
    pub fn state_with(&self, path: &str, depth: usize, most: usize) -> Result<Value, String> {
        state_with(self, path, depth, most)
    }
}

/// [`World::state`] for any value that can be written down.
pub fn state_of<T: Serialize + ?Sized>(root: &T, path: &str, depth: usize) -> Result<Value, String> {
    state_with(root, path, depth, MOST)
}

fn state_with<T: Serialize + ?Sized>(root: &T, path: &str, depth: usize, most: usize) -> Result<Value, String> {
    let path = path.trim_matches('/');
    match root.serialize(By::Pick(Pick { all: path, rest: path, depth, most })) {
        Ok(v) | Err(Not::Cut(v)) => Ok(v),
        Err(Not::Words(w)) => Err(w),
    }
}

/// Why writing ended early: nothing is there, or all that was asked for is written already.
#[derive(Debug)]
enum Not {
    Words(String),
    Cut(Value),
}

impl fmt::Display for Not {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        match self {
            Not::Words(w) => f.write_str(w),
            Not::Cut(_) => f.write_str("cut"),
        }
    }
}

impl std::error::Error for Not {}

impl ser::Error for Not {
    fn custom<T: fmt::Display>(msg: T) -> Self {
        Not::Words(msg.to_string())
    }
}

/// What a writer gave, whether it came to its end or not.
fn written(done: Result<Value, Not>) -> Result<Value, Not> {
    match done {
        Err(Not::Cut(v)) => Ok(v),
        other => other,
    }
}

fn counted(n: usize, bytes: bool) -> String {
    match (bytes, n) {
        (true, 1) => "1 byte".into(),
        (true, _) => format!("{n} bytes"),
        (false, 1) => "1 entry".into(),
        (false, _) => format!("{n} entries"),
    }
}

/// `200..300` as the numbers.
fn range(part: &str) -> Option<(usize, usize)> {
    let (from, to) = part.split_once("..")?;
    Some((from.parse().ok()?, to.parse().ok()?))
}

/// A map's key as it is in a path.
fn key_of<T: Serialize + ?Sized>(key: &T) -> Result<String, Not> {
    fn text(v: &Value) -> String {
        match v {
            Value::String(s) => s.clone(),
            Value::Array(all) => all.iter().map(text).collect::<Vec<_>>().join(","),
            other @ Value::Null | other @ Value::Bool(_) | other @ Value::Number(_) | other @ Value::Object(_) => {
                other.to_string()
            }
        }
    }
    Ok(text(&written(key.serialize(By::Cut(Cut { depth: 4, most: MOST, peek: true, byte: None })))?))
}

// The way there

/// Writes nothing until the path has ended.
struct Pick<'a> {
    all: &'a str,
    /// What is left of the path.
    rest: &'a str,
    depth: usize,
    most: usize,
}

impl<'a> Pick<'a> {
    fn so_far(&self) -> &'a str {
        match self.all[..self.all.len() - self.rest.len()].trim_end_matches('/') {
            "" => "the top",
            path => path,
        }
    }

    fn here(&self) -> Cut<'static> {
        Cut { depth: self.depth, most: self.most, peek: true, byte: None }
    }

    fn plain(self, what: &str, v: Value) -> Result<Value, Not> {
        if self.rest.is_empty() {
            return Ok(v);
        }
        Err(Not::Words(format!("{} is {what}, which has no entries", self.so_far())))
    }

    /// Past a variant's name, which is one part of the path.
    fn past(self, variant: &str) -> Result<Pick<'a>, Not> {
        let (first, rest) = self.rest.split_once('/').unwrap_or((self.rest, ""));
        if first == variant {
            return Ok(Pick { rest, ..self });
        }
        Err(Not::Words(format!("no entry `{first}` at {}; found: {variant}", self.so_far())))
    }

    /// An array or an object: the place itself, a stretch of it, or one element on the way.
    fn within(self, is_map: bool, len: Option<usize>) -> Result<Way<'a>, Not> {
        if self.rest.is_empty() {
            return Ok(Way::Here(self.here().made(is_map, len, None)?));
        }
        if let Some((from, to)) = range(self.rest) {
            let mut m = Made::new(self.depth, self.most, is_map, len);
            (m.from, m.to, m.stretch) = (from, to.max(from), true);
            return Ok(Way::Here(m));
        }
        let (all, rest, depth, at) = (self.all, self.rest, self.depth, self.so_far());
        Ok(Way::On(Within {
            all,
            rest,
            depth,
            most: self.most,
            at,
            is_map,
            n: 0,
            key: None,
            keys: vec![],
            failed: None,
        }))
    }
}

/// In an array or an object on the way: all but one element is passed by.
struct Within<'a> {
    all: &'a str,
    rest: &'a str,
    depth: usize,
    most: usize,
    at: &'a str,
    is_map: bool,
    n: usize,
    key: Option<String>,
    /// The first keys, to say what there is.
    keys: Vec<String>,
    /// Why a key that fits the path led nowhere.
    failed: Option<String>,
}

impl Within<'_> {
    /// A key can have a `/` in it, as a class's name: it is the one if the path goes on with all of it.
    fn named<T: Serialize + ?Sized>(&mut self, key: &str, v: &T) -> Result<(), Not> {
        self.n += 1;
        let rest = match self.rest.strip_prefix(key) {
            Some("") => Some(""),
            Some(more) => more.strip_prefix('/'),
            None => None,
        };
        if let Some(rest) = rest {
            match written(v.serialize(By::Pick(Pick { all: self.all, rest, depth: self.depth, most: self.most }))) {
                // Nothing more is to be read.
                Ok(found) => return Err(Not::Cut(found)),
                Err(Not::Words(w)) => self.failed = Some(w),
                Err(cut) => return Err(cut),
            }
        }
        if self.keys.len() < 30 {
            self.keys.push(key.into());
        }
        Ok(())
    }

    fn next<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<(), Not> {
        let first = self.rest.split_once('/').map_or(self.rest, |p| p.0);
        // Only a number's own digits name an element: "07" is none.
        if first.parse() == Ok(self.n) && first == self.n.to_string() {
            return self.named(first, v);
        }
        self.n += 1;
        Ok(())
    }

    fn done(self) -> Result<Value, Not> {
        if let Some(why) = self.failed {
            return Err(Not::Words(why));
        }
        let first = self.rest.split_once('/').map_or(self.rest, |p| p.0);
        let there = match (self.is_map, self.n) {
            (_, 0) => "nothing".into(),
            (false, 1) => "0".into(),
            (false, n) => format!("0 to {}", n - 1),
            (true, n) if n > self.keys.len() => format!("{} and {} more", self.keys.join(", "), n - self.keys.len()),
            (true, _) => self.keys.join(", "),
        };
        // `machines.0.counter` is one name to us.
        let joined = first.split_once('.').is_some_and(|(name, _)| self.keys.iter().any(|k| k == name));
        let hint = if joined { " (`/` separates path components)" } else { "" };
        Err(Not::Words(format!("no entry `{first}` at {}; entries: {there}{hint}", self.at)))
    }
}

macro_rules! plain_picks {
    ($($name:ident: $t:ty, $what:expr;)*) => {
        $(fn $name(self, v: $t) -> Result<Value, Not> {
            let shown = written(self.here().$name(v))?;
            self.plain($what, shown)
        })*
    };
}

impl<'a> ser::Serializer for Pick<'a> {
    type Ok = Value;
    type Error = Not;
    type SerializeSeq = Way<'a>;
    type SerializeTuple = Way<'a>;
    type SerializeTupleStruct = Way<'a>;
    type SerializeTupleVariant = Way<'a>;
    type SerializeMap = Way<'a>;
    type SerializeStruct = Way<'a>;
    type SerializeStructVariant = Way<'a>;

    plain_picks!(serialize_bool: bool, "true or false"; serialize_i8: i8, "a number"; serialize_i16: i16, "a number";
        serialize_i32: i32, "a number"; serialize_i64: i64, "a number"; serialize_i128: i128, "a number";
        serialize_u8: u8, "a number"; serialize_u16: u16, "a number"; serialize_u32: u32, "a number";
        serialize_u64: u64, "a number"; serialize_u128: u128, "a number"; serialize_f32: f32, "a number";
        serialize_f64: f64, "a number"; serialize_char: char, "a letter"; serialize_str: &str, "a text";);

    fn serialize_bytes(self, v: &[u8]) -> Result<Value, Not> {
        ser::Serializer::collect_seq(self, v)
    }
    fn serialize_none(self) -> Result<Value, Not> {
        self.plain("null", Value::Null)
    }
    fn serialize_some<T: Serialize + ?Sized>(self, v: &T) -> Result<Value, Not> {
        v.serialize(By::Pick(self))
    }
    fn serialize_unit(self) -> Result<Value, Not> {
        self.serialize_none()
    }
    fn serialize_unit_struct(self, _: &'static str) -> Result<Value, Not> {
        self.serialize_none()
    }
    fn serialize_unit_variant(self, _: &'static str, _: u32, variant: &'static str) -> Result<Value, Not> {
        self.serialize_str(variant)
    }
    fn serialize_newtype_struct<T: Serialize + ?Sized>(self, _: &'static str, v: &T) -> Result<Value, Not> {
        v.serialize(By::Pick(self))
    }
    fn serialize_newtype_variant<T: Serialize + ?Sized>(
        self,
        name: &'static str,
        i: u32,
        variant: &'static str,
        v: &T,
    ) -> Result<Value, Not> {
        if self.rest.is_empty() {
            return self.here().serialize_newtype_variant(name, i, variant, v);
        }
        v.serialize(By::Pick(self.past(variant)?))
    }
    fn serialize_seq(self, len: Option<usize>) -> Result<Way<'a>, Not> {
        self.within(false, len)
    }
    fn serialize_tuple(self, len: usize) -> Result<Way<'a>, Not> {
        self.within(false, Some(len))
    }
    fn serialize_tuple_struct(self, _: &'static str, len: usize) -> Result<Way<'a>, Not> {
        self.within(false, Some(len))
    }
    fn serialize_tuple_variant(
        self,
        name: &'static str,
        i: u32,
        variant: &'static str,
        len: usize,
    ) -> Result<Way<'a>, Not> {
        if self.rest.is_empty() {
            return Ok(Way::Here(self.here().serialize_tuple_variant(name, i, variant, len)?));
        }
        self.past(variant)?.within(false, Some(len))
    }
    fn serialize_map(self, len: Option<usize>) -> Result<Way<'a>, Not> {
        self.within(true, len)
    }
    fn serialize_struct(self, _: &'static str, len: usize) -> Result<Way<'a>, Not> {
        if self.rest.is_empty() {
            return Ok(Way::Here(self.here().fields(len, None)?));
        }
        self.within(true, Some(len))
    }
    fn serialize_struct_variant(
        self,
        name: &'static str,
        i: u32,
        variant: &'static str,
        len: usize,
    ) -> Result<Way<'a>, Not> {
        if self.rest.is_empty() {
            return Ok(Way::Here(self.here().serialize_struct_variant(name, i, variant, len)?));
        }
        self.past(variant)?.within(true, Some(len))
    }
}

/// Either the way goes on through this array or object, or this is the place.
enum Way<'a> {
    On(Within<'a>),
    Here(Made),
}

impl Way<'_> {
    fn element<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<(), Not> {
        match self {
            Way::On(w) => w.next(v),
            Way::Here(m) => m.element(v),
        }
    }

    fn field<T: Serialize + ?Sized>(&mut self, key: &str, v: &T) -> Result<(), Not> {
        match self {
            Way::On(w) => w.named(key, v),
            Way::Here(m) => m.field(key, v),
        }
    }

    fn key<T: Serialize + ?Sized>(&mut self, key: &T) -> Result<(), Not> {
        let key = Some(key_of(key)?);
        match self {
            Way::On(w) => w.key = key,
            Way::Here(m) => m.key = key,
        }
        Ok(())
    }

    fn value<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<(), Not> {
        let key = match self {
            Way::On(w) => w.key.take(),
            Way::Here(m) => m.key.take(),
        };
        self.field(&key.unwrap_or_default(), v)
    }

    fn done(self) -> Result<Value, Not> {
        match self {
            Way::On(w) => w.done(),
            Way::Here(m) => m.done(),
        }
    }
}

macro_rules! lists {
    ($of:ty: $($trait:ident $method:ident),*) => {
        $(impl ser::$trait for $of {
            type Ok = Value;
            type Error = Not;
            fn $method<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<(), Not> {
                self.element(v)
            }
            fn end(self) -> Result<Value, Not> {
                self.done()
            }
        })*
    };
}

macro_rules! objects {
    ($of:ty) => {
        impl ser::SerializeMap for $of {
            type Ok = Value;
            type Error = Not;
            fn serialize_key<T: Serialize + ?Sized>(&mut self, key: &T) -> Result<(), Not> {
                self.key(key)
            }
            fn serialize_value<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<(), Not> {
                self.value(v)
            }
            fn end(self) -> Result<Value, Not> {
                self.done()
            }
        }
        impl ser::SerializeStruct for $of {
            type Ok = Value;
            type Error = Not;
            fn serialize_field<T: Serialize + ?Sized>(&mut self, key: &'static str, v: &T) -> Result<(), Not> {
                self.field(key, v)
            }
            fn end(self) -> Result<Value, Not> {
                self.done()
            }
        }
        impl ser::SerializeStructVariant for $of {
            type Ok = Value;
            type Error = Not;
            fn serialize_field<T: Serialize + ?Sized>(&mut self, key: &'static str, v: &T) -> Result<(), Not> {
                self.field(key, v)
            }
            fn end(self) -> Result<Value, Not> {
                self.done()
            }
        }
    };
}

lists!(Way<'_>: SerializeSeq serialize_element, SerializeTuple serialize_element, SerializeTupleStruct serialize_field,
    SerializeTupleVariant serialize_field);
objects!(Way<'_>);

// What is there, as deep as asked

/// Writes a value so many levels deep.
#[derive(Clone, Copy)]
struct Cut<'c> {
    depth: usize,
    most: usize,
    /// Where nothing more is to be written, a few plain values are still.
    peek: bool,
    /// Set if what is written is a byte.
    byte: Option<&'c Cell<bool>>,
}

impl Cut<'_> {
    /// All fields are given, however many there are: code has written each of them down.
    fn fields(self, len: usize, variant: Option<&'static str>) -> Result<Made, Not> {
        let mut m = self.made(true, Some(len), variant)?;
        m.to = if self.depth > 0 { len.max(1) } else { m.to };
        Ok(m)
    }

    fn made(self, is_map: bool, len: Option<usize>, variant: Option<&'static str>) -> Result<Made, Not> {
        let mut m = Made::new(self.depth, self.most, is_map, len);
        m.variant = variant;
        if self.depth == 0 {
            (m.to, m.small) = if self.peek && !is_map { (SMALL, true) } else { (0, false) };
            // An object's size says all that is said of it.
            if let (true, Some(_)) = (is_map, len) {
                return Err(Not::Cut(m.whole()));
            }
        }
        if len == Some(0) {
            return Err(Not::Cut(m.whole()));
        }
        Ok(m)
    }
}

/// An array or an object that is being written, or only counted.
struct Made {
    depth: usize,
    is_map: bool,
    variant: Option<&'static str>,
    /// How many elements there will be, if that is known: then the rest need not be read.
    len: Option<usize>,
    /// Which elements are kept.
    from: usize,
    to: usize,
    /// Of each longer one in it so many elements are given.
    most: usize,
    /// These and no others were asked for.
    stretch: bool,
    /// Too deep: kept only if they are few and plain.
    small: bool,
    n: usize,
    bytes: bool,
    key: Option<String>,
    items: Vec<Value>,
    fields: Map<String, Value>,
}

impl Made {
    fn new(depth: usize, most: usize, is_map: bool, len: Option<usize>) -> Made {
        let (items, fields) = (vec![], Map::new());
        let (variant, key) = (None, None);
        let (stretch, small, bytes) = (false, false, false);
        Made { depth, is_map, variant, len, from: 0, to: most, most, stretch, small, n: 0, bytes, key, items, fields }
    }

    fn write<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<Option<Value>, Not> {
        let n = self.n;
        self.n += 1;
        let mut found = None;
        if n >= self.from && n < self.to || n == 0 && !self.is_map {
            let byte = Cell::new(false);
            let inner =
                Cut { depth: self.depth.saturating_sub(1), most: self.most, peek: !self.small, byte: Some(&byte) };
            let v = written(v.serialize(By::Cut(inner)))?;
            self.bytes |= n == 0 && byte.get();
            if self.small && (v.is_object() || v.is_array()) {
                self.to = 0;
            }
            found = (n >= self.from && n < self.to).then_some(v);
        }
        Ok(found)
    }

    /// Once all that is kept is there and the number of the rest is known, nothing more is read.
    fn ends_early(&mut self) -> Result<(), Not> {
        if self.n >= self.to && (self.stretch || self.len.is_some()) {
            let all = std::mem::replace(self, Made::new(0, 0, false, None));
            return Err(Not::Cut(all.whole()));
        }
        Ok(())
    }

    fn element<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<(), Not> {
        let found = self.write(v)?;
        self.items.extend(found);
        self.ends_early()
    }

    fn field<T: Serialize + ?Sized>(&mut self, key: &str, v: &T) -> Result<(), Not> {
        if let Some(v) = self.write(v)? {
            self.fields.insert(key.into(), v);
        }
        self.ends_early()
    }

    fn whole(self) -> Value {
        let n = self.len.map_or(self.n, |len| len.max(self.n));
        let kept = if self.is_map { Value::Object(self.fields) } else { Value::Array(self.items) };
        let size = kept.as_array().map_or_else(|| kept.as_object().map_or(0, |o| o.len()), |a| a.len());
        let whole = match self.depth {
            _ if self.stretch || n == 0 => kept,
            0 if self.small && n == size && self.to > 0 => kept,
            0 => json!({ MORE: counted(n, self.bytes) }),
            _ if n > size => json!({ MORE: counted(n, self.bytes), FIRST: kept }),
            _ => kept,
        };
        match self.variant {
            Some(name) => json!({ name: whole }),
            None => whole,
        }
    }
}

lists!(Made: SerializeSeq serialize_element, SerializeTuple serialize_element, SerializeTupleStruct serialize_field,
    SerializeTupleVariant serialize_field);

impl Made {
    fn key<T: Serialize + ?Sized>(&mut self, key: &T) -> Result<(), Not> {
        self.key = Some(key_of(key)?);
        Ok(())
    }

    fn value<T: Serialize + ?Sized>(&mut self, v: &T) -> Result<(), Not> {
        let key = self.key.take().unwrap_or_default();
        self.field(&key, v)
    }

    fn done(self) -> Result<Value, Not> {
        Ok(self.whole())
    }
}

objects!(Made);

macro_rules! plain_cuts {
    ($($name:ident: $t:ty),*) => {
        $(fn $name(self, v: $t) -> Result<Value, Not> {
            Ok(json!(v))
        })*
    };
}

impl ser::Serializer for Cut<'_> {
    type Ok = Value;
    type Error = Not;
    type SerializeSeq = Made;
    type SerializeTuple = Made;
    type SerializeTupleStruct = Made;
    type SerializeTupleVariant = Made;
    type SerializeMap = Made;
    type SerializeStruct = Made;
    type SerializeStructVariant = Made;

    plain_cuts!(serialize_bool: bool, serialize_i8: i8, serialize_i16: i16, serialize_i32: i32, serialize_i64: i64,
        serialize_u16: u16, serialize_u32: u32, serialize_u64: u64, serialize_f32: f32, serialize_f64: f64,
        serialize_char: char);

    fn serialize_u8(self, v: u8) -> Result<Value, Not> {
        self.byte.into_iter().for_each(|b| b.set(true));
        Ok(json!(v))
    }
    fn serialize_i128(self, v: i128) -> Result<Value, Not> {
        Ok(i64::try_from(v).map_or_else(|_| json!(v.to_string()), |v| json!(v)))
    }
    fn serialize_u128(self, v: u128) -> Result<Value, Not> {
        Ok(u64::try_from(v).map_or_else(|_| json!(v.to_string()), |v| json!(v)))
    }
    fn serialize_str(self, v: &str) -> Result<Value, Not> {
        match v.char_indices().nth(LONG) {
            Some((end, _)) => Ok(json!({ MORE: format!("{} letters", v.chars().count()), FIRST: v[..end] })),
            None => Ok(json!(v)),
        }
    }
    fn serialize_bytes(self, v: &[u8]) -> Result<Value, Not> {
        ser::Serializer::collect_seq(self, v)
    }
    fn serialize_none(self) -> Result<Value, Not> {
        Ok(Value::Null)
    }
    fn serialize_some<T: Serialize + ?Sized>(self, v: &T) -> Result<Value, Not> {
        v.serialize(By::Cut(self))
    }
    fn serialize_unit(self) -> Result<Value, Not> {
        Ok(Value::Null)
    }
    fn serialize_unit_struct(self, _: &'static str) -> Result<Value, Not> {
        Ok(Value::Null)
    }
    fn serialize_unit_variant(self, _: &'static str, _: u32, variant: &'static str) -> Result<Value, Not> {
        Ok(json!(variant))
    }
    fn serialize_newtype_struct<T: Serialize + ?Sized>(self, _: &'static str, v: &T) -> Result<Value, Not> {
        v.serialize(By::Cut(self))
    }
    fn serialize_newtype_variant<T: Serialize + ?Sized>(
        self,
        _: &'static str,
        _: u32,
        variant: &'static str,
        v: &T,
    ) -> Result<Value, Not> {
        Ok(json!({ variant: written(v.serialize(By::Cut(Cut { byte: None, ..self })))? }))
    }
    fn serialize_seq(self, len: Option<usize>) -> Result<Made, Not> {
        self.made(false, len, None)
    }
    fn serialize_tuple(self, len: usize) -> Result<Made, Not> {
        self.made(false, Some(len), None)
    }
    fn serialize_tuple_struct(self, _: &'static str, len: usize) -> Result<Made, Not> {
        self.made(false, Some(len), None)
    }
    fn serialize_tuple_variant(self, _: &'static str, _: u32, variant: &'static str, len: usize) -> Result<Made, Not> {
        self.made(false, Some(len), Some(variant))
    }
    fn serialize_map(self, len: Option<usize>) -> Result<Made, Not> {
        self.made(true, len, None)
    }
    fn serialize_struct(self, _: &'static str, len: usize) -> Result<Made, Not> {
        self.fields(len, None)
    }
    fn serialize_struct_variant(self, _: &'static str, _: u32, variant: &'static str, len: usize) -> Result<Made, Not> {
        self.fields(len, Some(variant))
    }
}

// One writer for both

/// The way there, or what is there: the only writer that the types of the state are compiled for. With each of the two as a
/// writer of its own, all the code that writes the state down would be in the program twice.
enum By<'a, 'c> {
    Pick(Pick<'a>),
    Cut(Cut<'c>),
}

macro_rules! by {
    ($($name:ident($($arg:ident: $t:ty),*);)*) => {
        $(fn $name(self $(, $arg: $t)*) -> Result<Value, Not> {
            match self {
                By::Pick(p) => p.$name($($arg),*),
                By::Cut(c) => c.$name($($arg),*),
            }
        })*
    };
}

macro_rules! by_of {
    ($($name:ident($($arg:ident: $t:ty),*);)*) => {
        $(fn $name<T: Serialize + ?Sized>(self $(, $arg: $t)*, v: &T) -> Result<Value, Not> {
            match self {
                By::Pick(p) => p.$name($($arg,)* v),
                By::Cut(c) => c.$name($($arg,)* v),
            }
        })*
    };
}

macro_rules! by_many {
    ($($name:ident($($arg:ident: $t:ty),*);)*) => {
        $(fn $name(self $(, $arg: $t)*) -> Result<Way<'a>, Not> {
            match self {
                By::Pick(p) => p.$name($($arg),*),
                By::Cut(c) => c.$name($($arg),*).map(Way::Here),
            }
        })*
    };
}

impl<'a> ser::Serializer for By<'a, '_> {
    type Ok = Value;
    type Error = Not;
    type SerializeSeq = Way<'a>;
    type SerializeTuple = Way<'a>;
    type SerializeTupleStruct = Way<'a>;
    type SerializeTupleVariant = Way<'a>;
    type SerializeMap = Way<'a>;
    type SerializeStruct = Way<'a>;
    type SerializeStructVariant = Way<'a>;

    by!(serialize_bool(v: bool); serialize_i8(v: i8); serialize_i16(v: i16); serialize_i32(v: i32); serialize_i64(v: i64);
        serialize_i128(v: i128); serialize_u8(v: u8); serialize_u16(v: u16); serialize_u32(v: u32); serialize_u64(v: u64);
        serialize_u128(v: u128); serialize_f32(v: f32); serialize_f64(v: f64); serialize_char(v: char);
        serialize_str(v: &str); serialize_bytes(v: &[u8]); serialize_none(); serialize_unit();
        serialize_unit_struct(name: &'static str);
        serialize_unit_variant(name: &'static str, i: u32, variant: &'static str););
    by_of!(serialize_some(); serialize_newtype_struct(name: &'static str);
        serialize_newtype_variant(name: &'static str, i: u32, variant: &'static str););
    by_many!(serialize_seq(len: Option<usize>); serialize_tuple(len: usize);
        serialize_tuple_struct(name: &'static str, len: usize);
        serialize_tuple_variant(name: &'static str, i: u32, variant: &'static str, len: usize);
        serialize_map(len: Option<usize>); serialize_struct(name: &'static str, len: usize);
        serialize_struct_variant(name: &'static str, i: u32, variant: &'static str, len: usize););
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::drive::toy_machine;
    use crate::memory::Memory;
    use serde::Serialize;
    use std::collections::BTreeMap;

    fn world() -> World {
        let mut w = World::default();
        w.add(toy_machine("first", Memory::x86(), "print one"));
        w.add(toy_machine("second", Memory::plain(), "print two"));
        w
    }

    /// The state of a small world at several places and depths is as it was written down: a change of the writers changes no
    /// letter of it. After a change of the state itself, write it down anew with DETERMINO_WRITE_EXPECTED=1.
    #[test]
    fn the_state_of_a_world_reads_as_it_was_written_down() {
        let w = world();
        let mut text = String::new();
        let places = [
            ("", 0),
            ("", 2),
            ("", 9),
            ("machines/0", 1),
            ("machines/1/processes/0", 3),
            ("machines/0/disk", 2),
            ("machines/0..1", 1),
            ("machines/7", 1),
            ("machines/0/nothing/here", 1),
        ];
        for (path, depth) in places {
            let found = match w.state(path, depth) {
                Ok(v) => serde_json::to_string_pretty(&v).unwrap(),
                Err(e) => e,
            };
            text += &format!("`{path}` at depth {depth}\n{found}\n");
        }
        let file = concat!(env!("CARGO_MANIFEST_DIR"), "/src/drive/state.expected");
        if std::env::var_os("DETERMINO_WRITE_EXPECTED").is_some() {
            std::fs::write(file, &text).unwrap();
        }
        assert_eq!(text, std::fs::read_to_string(file).unwrap().replace("\r\n", "\n"));
    }

    #[test]
    fn a_path_leads_to_a_field_an_element_and_a_variant() {
        let w = world();
        assert_eq!(w.state("machines/1/name", 1), Ok(json!("second")));
        assert_eq!(w.state("/machines/0/system/", 0), Ok(json!("Linux")));
        assert_eq!(w.state("machines/0/counter/is_set", 0), Ok(json!(false)));
        assert_eq!(w.state("machines/0/processes/0/program/Toy/path", 1), Ok(json!("/app/program")));
        assert_eq!(w.state("machines/0/processes/0/ended", 3), Ok(Value::Null));
    }

    #[test]
    fn what_is_deeper_than_asked_is_only_counted() {
        let w = world();
        assert_eq!(w.state("", 0), Ok(json!({"...": "4 entries"})));
        let top = w.state("", 1).unwrap();
        assert_eq!(top["machines"], json!({"...": "2 entries"}));
        assert_eq!(top["passthrough_machine"], Value::Null);
        let machines = w.state("machines", 2).unwrap();
        assert_eq!(machines[1]["name"], json!("second"));
        assert_eq!(machines[1]["counter"], json!({"...": "4 entries"}));
        assert_eq!(w.state("machines/1/counter", 1).unwrap()["hertz"], json!(1_000_000_000));
    }

    #[test]
    /// Only what can be long is cut: a list or a map, not the fields that a struct has.
    fn a_struct_of_many_fields_is_whole() {
        struct Many;
        impl Serialize for Many {
            fn serialize<S: ser::Serializer>(&self, to: S) -> Result<S::Ok, S::Error> {
                use ser::SerializeStruct;
                let mut s = to.serialize_struct("Many", MOST + 5)?;
                for n in 0..MOST + 5 {
                    s.serialize_field(Box::leak(format!("f{n}").into_boxed_str()), &n)?;
                }
                s.end()
            }
        }
        assert_eq!(state_of(&Many, "", 1).unwrap().as_object().map(|o| o.len()), Some(MOST + 5));
    }

    #[test]
    fn an_unknown_path_is_an_error_that_names_the_keys_there() {
        let w = world();
        let e = w.state("machines/0/nothing", 1).unwrap_err();
        assert!(e.starts_with("no entry `nothing` at machines/0; entries: name, system, counter, "), "{e}");
        assert_eq!(w.state("machines/7", 1).unwrap_err(), "no entry `7` at machines; entries: 0 to 1");
        assert_eq!(w.state("engines", 1).unwrap_err().split(';').next(), Some("no entry `engines` at the top"));
        let e = w.state("machines.0.counter", 1).unwrap_err();
        assert!(e.ends_with(" (`/` separates path components)"), "{e}");
        assert_eq!(w.state("machines/0/name/x", 1).unwrap_err(), "machines/0/name is a text, which has no entries");
        let e = w.state("machines/0/processes/0/program/Jvm/main", 1).unwrap_err();
        assert_eq!(e, "no entry `Jvm` at machines/0/processes/0/program; found: Toy");
    }

    #[derive(Serialize)]
    enum Kind {
        Plain,
        Pair(u8, String),
        Named { size: u32 },
    }

    #[derive(Serialize)]
    struct All {
        bytes: Vec<u8>,
        few: (u32, bool),
        many: Vec<u64>,
        by_name: BTreeMap<String, Kind>,
        by_pair: BTreeMap<(u32, u32), Vec<Vec<u8>>>,
        text: String,
    }

    fn all() -> All {
        let by_name = [("a/b".to_string(), Kind::Named { size: 3 }), ("a".into(), Kind::Plain)];
        let by_name = by_name.into_iter().chain([("c".into(), Kind::Pair(1, "x".into()))]).collect();
        let by_pair = [((1, 2), vec![vec![1, 2, 3]])].into_iter().collect();
        let many = (0..5000).collect();
        All { bytes: vec![7; 4096], few: (5, true), many, by_name, by_pair, text: "é".repeat(300) }
    }

    #[test]
    fn long_arrays_and_texts_are_cut_and_small_ones_given() {
        let a = all();
        let top = state_of(&a, "", 1).unwrap();
        assert_eq!(top["bytes"], json!({"...": "4096 bytes"}));
        assert_eq!(top["few"], json!([5, true]));
        assert_eq!(top["many"], json!({"...": "5000 entries"}));
        assert_eq!(top["by_name"], json!({"...": "3 entries"}));
        assert_eq!(top["text"]["..."], json!("300 letters"));
        assert_eq!(top["text"]["first"].as_str().map(|t| t.chars().count()), Some(LONG));
        let many = state_of(&a, "many", 1).unwrap();
        assert_eq!((&many["..."], many["first"].as_array().map(Vec::len)), (&json!("5000 entries"), Some(MOST)));
        assert_eq!(
            state_of(&a, "many/4990..5010", 1),
            Ok(json!([4990, 4991, 4992, 4993, 4994, 4995, 4996, 4997, 4998, 4999]))
        );
        assert_eq!(state_of(&a, "many/4999", 1), Ok(json!(4999)));
        assert_eq!(state_of(&a, "by_name/1..2", 2), Ok(json!({"a/b": {"Named": {"size": 3}}})));
    }

    #[test]
    fn keys_of_maps_are_parts_of_a_path_whatever_they_are() {
        let a = all();
        assert_eq!(state_of(&a, "by_name/a", 1), Ok(json!("Plain")));
        assert_eq!(state_of(&a, "by_name/a/b/Named/size", 1), Ok(json!(3)));
        assert_eq!(state_of(&a, "by_name/c", 1), Ok(json!({"Pair": [1, "x"]})));
        assert_eq!(state_of(&a, "by_name/c/Pair/1", 1), Ok(json!("x")));
        assert_eq!(state_of(&a, "by_pair", 1), Ok(json!({"1,2": {"...": "1 entry"}})));
        assert_eq!(state_of(&a, "by_pair/1,2/0", 1), Ok(json!([1, 2, 3])));
        assert_eq!(state_of(&a, "by_name/a/x", 1).unwrap_err(), "by_name/a is a text, which has no entries");
    }

    #[test]
    fn a_long_array_is_not_read_to_its_end() {
        struct Counts<'a>(&'a Cell<usize>);
        impl Serialize for Counts<'_> {
            fn serialize<S: ser::Serializer>(&self, s: S) -> Result<S::Ok, S::Error> {
                self.0.set(self.0.get() + 1);
                s.serialize_u32(1)
            }
        }
        let read = Cell::new(0);
        let long: Vec<Counts> = (0..100_000).map(|_| Counts(&read)).collect();
        let all = (&long, &long);
        assert_eq!(state_of(&all, "", 1), Ok(json!([{"...": "100000 entries"}, {"...": "100000 entries"}])));
        assert_eq!(state_of(&all, "1/5", 1), Ok(json!(1)));
        assert_eq!(state_of(&all, "0", 1).unwrap()["first"].as_array().map(Vec::len), Some(MOST));
        assert!(read.get() < 3 * MOST, "{} elements were read", read.get());
        let all = state_with(&all, "0", 1, usize::MAX).unwrap();
        assert_eq!(all.as_array().map(Vec::len), Some(100_000), "all of them, and nothing about how many");
    }
}
