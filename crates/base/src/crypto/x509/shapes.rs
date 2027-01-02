//! How the library reads what is described by its parts: revocation lists and the extensions. What it finds wrong first is
//! what it tells of.

use super::{asn1, Algorithm, Entry, Extension, Name, Value, Wrong, TIME};
use crate::crypto::der::{Reader, NAME};
use Shape::*;

pub enum Shape {
    /// One with this number.
    One(u8),
    Any,
    /// A text or time whose number is one of these, a bit for each.
    Of(u32),
    Name,
    Entry,
    Algorithm,
    Extension,
    /// Parts one after another.
    All(&'static [Field]),
    /// The first that it may be.
    Either(&'static [Field]),
    Many(&'static Shape),
    /// A policy's qualifier: what it is depends on its name.
    Qualifier,
}

#[derive(Clone, Copy, PartialEq, Eq)]
pub enum Tag {
    Own,
    /// In place of its own, or around it.
    For(u8),
    Around(u8),
}

pub struct Field {
    pub tag: Tag,
    pub may_miss: bool,
    /// As many as there are, and whether in a set.
    pub many: Option<bool>,
    pub shape: &'static Shape,
}

/// What was read.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Node {
    Missing,
    Value(Value),
    Is(u8),
    Nothing,
    Name(Name),
    Entry(Entry),
    Algorithm(Algorithm),
    Extension(Extension),
    All(Vec<Node>),
    /// Which one it was.
    Either(usize, Box<Node>),
    Many(Vec<Node>),
}

impl Node {
    pub fn is_there(&self) -> bool {
        *self != Node::Missing
    }

    /// Its parts, or none.
    pub fn parts(&self) -> &[Node] {
        match self {
            Node::All(p) | Node::Many(p) => p,
            _ => &[],
        }
    }

    pub fn value(&self) -> Option<&Value> {
        match self {
            Node::Value(v) => Some(v),
            _ => None,
        }
    }

    /// As a number of C's goes, where it says yes.
    pub fn is_set(&self) -> bool {
        matches!(self, Node::Is(1..))
    }
}

const fn must(tag: Tag, shape: &'static Shape) -> Field {
    Field { tag, may_miss: false, many: None, shape }
}

const fn may(tag: Tag, shape: &'static Shape) -> Field {
    Field { tag, may_miss: true, many: None, shape }
}

const fn many(tag: Tag, may_miss: bool, shape: &'static Shape) -> Field {
    Field { tag, may_miss, many: Some(false), shape }
}

const BOOLEAN: Shape = One(1);
pub const INTEGER: Shape = One(2);
pub const BITS: Shape = One(3);
pub const OCTETS: Shape = One(4);
pub const NOTHING: Shape = One(5);
const OID: Shape = One(6);
pub const ENUMERATED: Shape = One(10);
const RAW: Shape = One(16);
pub const IA5: Shape = One(22);
pub const GENERALIZED_TIME: Shape = One(24);
const DIRECTORY: Shape = Of(1 << 12 | 1 << 19 | 1 << 20 | 1 << 28 | 1 << 30);
const DISPLAYED: Shape = Of(1 << 12 | 1 << 22 | 1 << 26 | 1 << 30);

use Tag::{Around, For, Own};

pub const GENERAL_NAME: Shape = Either(&[
    must(For(0), &All(&[must(Own, &OID), must(Around(0), &Any)])),
    must(For(1), &IA5),
    must(For(2), &IA5),
    must(For(3), &RAW),
    must(Around(4), &Shape::Name),
    must(For(5), &All(&[may(Around(0), &DIRECTORY), must(Around(1), &DIRECTORY)])),
    must(For(6), &IA5),
    must(For(7), &OCTETS),
    must(For(8), &OID),
]);
pub const GENERAL_NAMES: Shape = Many(&GENERAL_NAME);
pub const EXTENSIONS: Shape = Many(&Shape::Extension);
pub const BASIC_CONSTRAINTS: Shape = All(&[may(Own, &BOOLEAN), may(Own, &INTEGER)]);
pub const PURPOSES: Shape = Many(&OID);
const POINT_NAME: Shape = Either(&[
    many(For(0), false, &GENERAL_NAME),
    Field { tag: For(1), may_miss: false, many: Some(true), shape: &Shape::Entry },
]);
pub const POINTS: Shape =
    Many(&All(&[may(Around(0), &POINT_NAME), may(For(1), &BITS), many(For(2), true, &GENERAL_NAME)]));
pub const ISSUING_POINT: Shape = All(&[
    may(Around(0), &POINT_NAME),
    may(For(1), &BOOLEAN),
    may(For(2), &BOOLEAN),
    may(For(3), &BITS),
    may(For(4), &BOOLEAN),
    may(For(5), &BOOLEAN),
]);
pub const POLICIES: Shape = Many(&All(&[must(Own, &OID), many(Own, true, &Qualifier)]));
const NOTICE: Shape =
    All(&[may(Own, &All(&[must(Own, &DISPLAYED), many(Own, false, &INTEGER)])), may(Own, &DISPLAYED)]);
pub const CPS: &str = "1.3.6.1.5.5.7.2.1";
pub const USER_NOTICE: &str = "1.3.6.1.5.5.7.2.2";
const QUALIFIERS: [[Field; 2]; 3] =
    [[must(Own, &OID), must(Own, &IA5)], [must(Own, &OID), must(Own, &NOTICE)], [must(Own, &OID), must(Own, &Any)]];
const SUBTREE: Shape = All(&[must(Own, &GENERAL_NAME), may(For(0), &INTEGER), may(For(1), &INTEGER)]);
pub const NAME_CONSTRAINTS: Shape = All(&[many(For(0), true, &SUBTREE), many(For(1), true, &SUBTREE)]);
pub const POLICY_CONSTRAINTS: Shape = All(&[may(For(0), &INTEGER), may(For(1), &INTEGER)]);
pub const POLICY_MAPPINGS: Shape = Many(&All(&[must(Own, &OID), must(Own, &OID)]));
pub const ACCESS: Shape = Many(&All(&[must(Own, &OID), must(Own, &GENERAL_NAME)]));
pub const KEY_ID: Shape = All(&[may(For(0), &OCTETS), many(For(1), true, &GENERAL_NAME), may(For(2), &INTEGER)]);

const TIMES: Shape = Of(TIME);
pub const REVOKED: Shape = All(&[must(Own, &INTEGER), must(Own, &TIMES), many(Own, true, &Shape::Extension)]);
pub const LIST: Shape = All(&[
    must(
        Own,
        &All(&[
            may(Own, &INTEGER),
            must(Own, &Shape::Algorithm),
            must(Own, &Shape::Name),
            must(Own, &TIMES),
            may(Own, &TIMES),
            many(Own, true, &REVOKED),
            many(Around(0), true, &Shape::Extension),
        ]),
    ),
    must(Own, &Shape::Algorithm),
    must(Own, &BITS),
]);

const ATTRIBUTE: Shape = All(&[must(Own, &OID), Field { tag: Own, may_miss: false, many: Some(true), shape: &Any }]);
/// A key that is kept (RFC 5208), and one that is enciphered.
pub const SECRET_KEY: Shape = All(&[
    must(Own, &INTEGER),
    must(Own, &Shape::Algorithm),
    must(Own, &OCTETS),
    Field { tag: For(0), may_miss: true, many: Some(true), shape: &ATTRIBUTE },
]);
pub const HIDDEN_KEY: Shape = All(&[must(Own, &Shape::Algorithm), must(Own, &OCTETS)]);

const EXTENSION: [Field; 3] = [must(Own, &OID), may(Own, &BOOLEAN), must(Own, &OCTETS)];

/// Nothing where it may miss and does.
type Read = Result<Option<Node>, Wrong>;

const DEEPEST: u32 = 30;

/// What one of this tag holds. Nothing for another that may miss.
fn held<'a>(r: &mut Reader<'a>, tag: u8, may_miss: bool) -> Result<Option<Reader<'a>>, Wrong> {
    if may_miss && !r.is_next(tag) {
        return Ok(None);
    }
    r.takes(tag).map(Some).ok_or(asn1("DECODE_ERROR"))
}

/// One with a number of its own, under this tag.
fn one(r: &mut Reader, kind: u8, tag: Option<u8>, may_miss: bool) -> Read {
    let own = if kind == 16 { 0x30 } else { kind };
    let tag = tag.map_or(own, |t| t | own & 0x20);
    if may_miss && !r.is_next(tag) {
        return Ok(None);
    }
    Ok(Some(match kind {
        1 | 5 => {
            let held = r.takes(tag).ok_or(asn1("DECODE_ERROR"))?.0;
            match (kind, held) {
                (1, [b]) => Node::Is(*b),
                (1, _) => return Err(asn1("BOOLEAN_IS_WRONG_LENGTH")),
                (_, []) => Node::Nothing,
                _ => return Err(asn1("NULL_IS_WRONG_LENGTH")),
            }
        }
        _ => Node::Value(Value::read(r, kind, tag)?),
    }))
}

fn all_of(fields: &[Field], r: &mut Reader, tag: Option<u8>, may_miss: bool, depth: u32) -> Read {
    let Some(mut held) = held(r, tag.unwrap_or(0x30) | 0x20, may_miss)? else {
        return Ok(None);
    };
    let parts: Result<_, Wrong> =
        fields.iter().map(|f| Ok(field(f, &mut held, f.may_miss, depth)?.unwrap_or(Node::Missing))).collect();
    let parts = parts?;
    if held.is_done() {
        Ok(Some(Node::All(parts)))
    } else {
        Err(asn1("SEQUENCE_LENGTH_MISMATCH"))
    }
}

fn several(shape: &Shape, r: &mut Reader, tag: u8, may_miss: bool, depth: u32) -> Read {
    let Some(mut held) = held(r, tag | 0x20, may_miss)? else { return Ok(None) };
    let mut all = vec![];
    while !held.is_done() {
        all.extend(read(shape, &mut held, None, false, depth)?);
    }
    Ok(Some(Node::Many(all)))
}

fn field(f: &Field, r: &mut Reader, may_miss: bool, depth: u32) -> Read {
    let inner = |r: &mut Reader, may_miss: bool, tag: Option<u8>| match f.many {
        Some(is_set) => several(f.shape, r, tag.unwrap_or(0x30 | is_set as u8), may_miss, depth),
        None => read(f.shape, r, tag, may_miss, depth),
    };
    match f.tag {
        Own => inner(r, may_miss, None),
        For(n) => inner(r, may_miss, Some(0x80 | n)),
        Around(n) => {
            let Some(mut held) = held(r, 0xa0 | n, may_miss)? else { return Ok(None) };
            let made = inner(&mut held, false, None)?;
            if held.is_done() {
                Ok(made)
            } else {
                Err(asn1("EXPLICIT_LENGTH_MISMATCH"))
            }
        }
    }
}

fn read(shape: &Shape, r: &mut Reader, tag: Option<u8>, may_miss: bool, depth: u32) -> Read {
    let depth = depth + 1;
    if depth > DEEPEST {
        return Err(asn1("NESTED_TOO_DEEP"));
    }
    // What has its own way to be read.
    let is_own = matches!(shape, Shape::Name | Shape::Entry | Shape::Algorithm);
    if is_own && may_miss && !r.is_next(0x30) {
        return Ok(None);
    }
    Ok(Some(match shape {
        One(kind) => return one(r, *kind, tag, may_miss),
        Any if may_miss && r.is_done() => return Ok(None),
        Any => Node::Value(Value::any(r)?),
        Of(which) => match r.0.first() {
            Some(n @ 0..0x1f) if which >> n & 1 != 0 => Node::Value(Value::any_text(r)?),
            _ if may_miss => return Ok(None),
            _ => return Err(asn1("MSTRING_WRONG_TAG")),
        },
        Shape::Name => Node::Name(Name::read(r)?),
        Shape::Entry => Node::Entry(Entry::read(r, 0)?),
        Shape::Algorithm => Node::Algorithm(Algorithm::read(r)?),
        Shape::Extension => {
            let Some(Node::All(p)) = all_of(&EXTENSION, r, tag, may_miss, depth)? else { return Ok(None) };
            let [Node::Value(name), is_critical, Node::Value(value)] = &p[..] else { unreachable!("as described") };
            let is_critical = if let Node::Is(n) = is_critical { Some(*n != 0) } else { None };
            Node::Extension(Extension { name: name.data.clone(), is_critical, value: value.data.clone() })
        }
        All(fields) => return all_of(fields, r, tag, may_miss, depth),
        Either(fields) => {
            for (i, f) in fields.iter().enumerate() {
                if let Some(made) = field(f, r, true, depth)? {
                    return Ok(Some(Node::Either(i, made.into())));
                }
            }
            return if may_miss { Ok(None) } else { Err(asn1("NO_MATCHING_CHOICE_TYPE")) };
        }
        Many(shape) => return several(shape, r, 0x30, may_miss, depth),
        Qualifier => {
            let mut peek = *r;
            let name = peek.takes(0x30).and_then(|mut held| held.takes(NAME)).map(|n| n.0).unwrap_or_default();
            let fields = match name {
                _ if super::names::is(name, CPS) => &QUALIFIERS[0],
                _ if super::names::is(name, USER_NOTICE) => &QUALIFIERS[1],
                _ => &QUALIFIERS[2],
            };
            return all_of(fields, r, tag, may_miss, depth);
        }
    }))
}

impl Shape {
    /// What stands first of this. More may be behind.
    pub fn read(&self, r: &mut Reader) -> Result<Node, Wrong> {
        read(self, r, None, false, 0).map(|n| n.expect("one that may not miss"))
    }
}
