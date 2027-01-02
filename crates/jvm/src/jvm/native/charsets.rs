//! Android's converters between characters and bytes: what its library asks of ICU. How they work and what they remember is
//! in `determino_base::converters`, which reads their tables from the system's own data file.

use crate::guest::{stop, Bytes, Request};
use crate::jvm::android::{units_in, Next};
use crate::jvm::link::{call, SPECIAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::slots::Slots;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Trouble, Ty};
use determino_base::converters::{About, Fault, Library};
use determino_base::icu::FOLDER;
use serde::{Deserialize, Serialize};
use std::sync::Arc;
use Ins::*;

const TEXT: &str = "Ljava/lang/String;";
const CHARSET: &str = "com/android/icu/charset/CharsetICU";
/// So many bytes, or characters, can stand for one that can't be converted.
const ROOM_INSTEAD: usize = 32;
/// ICU's number for a name that it doesn't know.
const NO_SUCH_FILE: &str = "U_FILE_ACCESS_ERROR";

/// The name that Java has for one of ICU's.
fn java_name(library: &Library, name: &str) -> String {
    for standard in ["MIME", "IANA"] {
        if let Some(n) = library.standard_names(name, standard).first() {
            return n.to_string();
        }
    }
    let others = library.aliases(name);
    if let Some(n) = others.iter().find(|n| n.starts_with("x-")) {
        return n.to_string();
    }
    let plain = library.standard_names(name, "UTR22").first().copied();
    let second = if name.contains(',') { others.get(1).copied() } else { None };
    format!("x-{}", plain.or(second).unwrap_or(name))
}

/// What Java is told of the charset with this name: its own name for it, ICU's, and then the others.
fn names_of(library: &Library, name: &str) -> Vec<String> {
    let first = |standard: &str| library.standard_names(name, standard).first().map(|n| n.to_string());
    let own = first("MIME").or_else(|| first("IANA")).or_else(|| library.aliases(name).first().map(|n| n.to_string()));
    let own = own.or_else(|| name.strip_prefix("x-").filter(|n| library.open(n).is_some()).map(String::from));
    let Some(own) = own.filter(|n| library.open(n).is_some()) else { return vec![] };
    // The one that begins with the mark of its order and has the highest byte first, as Java wants it.
    let icus = if own == "UTF-16" { "UTF-16,version=2".into() } else { own.clone() };
    let others = ["IANA", "MIME", "JAVA", "WINDOWS"].into_iter().flat_map(|s| library.standard_names(&own, s));
    let others = others.filter(|n| !n.contains(['+', ','])).map(String::from);
    [java_name(library, &own), icus].into_iter().chain(others).collect()
}

fn thrown(what: &str, error: &str) -> Trouble {
    let class = match error {
        "U_ILLEGAL_ARGUMENT_ERROR" => "java/lang/IllegalArgumentException",
        _ => "java/lang/RuntimeException",
    };
    Trouble::Throw(class, Some(format!("{what} failed: {error}")))
}

fn told(fault: i64) -> &'static str {
    const ALL: [(Fault, &str); 7] = [
        (Fault::Internal, "U_INTERNAL_PROGRAM_ERROR"),
        (Fault::Unassigned, "U_INVALID_CHAR_FOUND"),
        (Fault::Truncated, "U_TRUNCATED_CHAR_FOUND"),
        (Fault::Illegal, "U_ILLEGAL_CHAR_FOUND"),
        (Fault::NoRoom, "U_BUFFER_OVERFLOW_ERROR"),
        (Fault::IllegalEscape, "U_ILLEGAL_ESCAPE_SEQUENCE"),
        (Fault::UnsupportedEscape, "U_UNSUPPORTED_ESCAPE_SEQUENCE"),
    ];
    ALL.iter().find(|(f, _)| *f as i64 == fault).expect("one of them").1
}

/// What each needs on the stack, the last on top.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Charsets {
    /// A name, or null for all charsets there are: how many names there are to tell of it, or of them.
    Names,
    /// The same, and a number: that one of them.
    Name,
    /// A name: a converter, or 0.
    Open,
    /// The same, which throws instead of giving 0.
    OpenOrThrow,
    /// Converter.
    Close,
    ResetEncoding,
    ResetDecoding,
    /// Converter: how many bytes its longest character has.
    Widest,
    /// Converter: how many a character has in the middle, as a float.
    Middle,
    /// Converter: a new `byte[]` with what stands for what it can't convert.
    Substitute,
    /// Two converters, of which one may be 0: has the first all characters of the second? It closes both.
    Contains,
    /// Converter, what to do about what is malformed and what is unmappable, and a `byte[]` instead, and how long it is.
    SetEncoder,
    /// The same with a String.
    SetDecoder,
    /// Converter, `char[]`, from, how many, `byte[]`, to, room, is it the end?: how many it took, put, and were wrong, or -1
    /// if nothing was, and the error.
    Encode,
    /// The same from bytes to characters.
    Decode,
    /// The error, and was it the end?: throws if Java code doesn't know what to do about it.
    Throw {
        encodes: bool,
    },
}

impl Charsets {
    fn needs(self) -> usize {
        match self {
            Charsets::Name | Charsets::Contains | Charsets::Throw { .. } => 2,
            Charsets::SetDecoder => 4,
            Charsets::SetEncoder => 5,
            Charsets::Encode | Charsets::Decode => 8,
            _ => 1,
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let o = &slots[slots.len() - self.needs()..];
        Ok(match self {
            Charsets::Names | Charsets::Name if o[0] == 0 => Request::Own,
            Charsets::Names | Charsets::Name | Charsets::Open | Charsets::OpenOrThrow => {
                Request::Peek(jvm.text_in_object(o[0])?)
            }
            Charsets::SetDecoder => Request::Peek(jvm.text_in_object(o[3])?),
            Charsets::SetEncoder if o[4] > 0 => {
                Request::Peek(Bytes::At { from: jvm.bytes_at(o[3], 0, o[4])?, count: o[4] as u32 })
            }
            Charsets::Encode | Charsets::Decode if o[3] > 0 => {
                let (each, size) = if self == Charsets::Encode { (Element::Char, 2) } else { (Element::Byte, 1) };
                jvm.element(o[1], o[2] + o[3] - 1, each)?;
                Request::Peek(Bytes::At { from: jvm.element(o[1], o[2], each)?, count: size * o[3] as u32 })
            }
            Charsets::Throw { encodes } => {
                let known: &[Fault] = match o[1] {
                    0 => &[Fault::NoRoom, Fault::Unassigned, Fault::Illegal],
                    _ => &[Fault::NoRoom, Fault::Truncated],
                };
                if o[0] != 0 && !known.iter().any(|f| *f as i64 == o[0]) {
                    return Err(thrown(if encodes { "ucnv_fromUnicode" } else { "ucnv_toUnicode" }, told(o[0])));
                }
                Request::Own
            }
            _ => Request::Own,
        })
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<Next, Trouble> {
        let o = slots.split_off(slots.len() - self.needs());
        let order = jvm.byte_order();
        let library = jvm.converters_of_icu()?;
        match self {
            Charsets::Names | Charsets::Name => {
                let all = match o[0] {
                    0 => library.all().iter().map(|n| java_name(&library, n)).collect(),
                    _ => names_of(&library, &String::from_utf16_lossy(&units_in(order, &input))),
                };
                if self == Charsets::Names {
                    slots.push(all.len() as i64);
                    return Ok(Next::Nothing);
                }
                let (at, bytes) = jvm.android_text_of(&all[o[1] as usize])?;
                slots.push(at);
                return Ok(Next::Fill(at, bytes));
            }
            Charsets::Open | Charsets::OpenOrThrow => {
                let n = match library.open(&String::from_utf16_lossy(&units_in(order, &input))) {
                    Some(converter) => {
                        let n = jvm.converters.last_key_value().map_or(1, |l| l.0 + 1);
                        jvm.converters.insert(n, converter);
                        n
                    }
                    None if self == Charsets::OpenOrThrow => return Err(thrown("ucnv_open", NO_SUCH_FILE)),
                    None => 0,
                };
                slots.push(n);
                return Ok(Next::Nothing);
            }
            Charsets::Close => {
                jvm.converters.remove(&o[0]);
                return Ok(Next::Nothing);
            }
            Charsets::Contains => {
                let both = [0, 1].map(|i| jvm.converters.remove(&o[i]).map(|c| c.characters(&library)));
                slots.push(matches!(both, [Some(a), Some(b)] if a.has_all_of(&b)) as i64);
                return Ok(Next::Nothing);
            }
            Charsets::Throw { .. } => return Ok(Next::Nothing),
            _ => {}
        }
        let Some(c) = jvm.converters.get_mut(&o[0]) else {
            return stop("a converter of ICU's that isn't there")?;
        };
        match self {
            Charsets::ResetEncoding => c.reset_encoding(),
            Charsets::ResetDecoding => c.reset_decoding(),
            Charsets::Widest => slots.push(c.widest as i64),
            Charsets::Middle => slots.push(((c.widest + c.narrowest) as f32 / 2.0).to_bits() as i32 as i64),
            Charsets::Substitute => {
                let bytes = c.substitute.clone();
                let Some((array, at)) = jvm.new_bytes(bytes.len() as u32) else { return stop("the class of bytes")? };
                slots.push(array);
                return Ok(if bytes.is_empty() { Next::Nothing } else { Next::Store(at, bytes) });
            }
            Charsets::SetEncoder | Charsets::SetDecoder => {
                let (instead, with, what) = match self {
                    Charsets::SetEncoder => {
                        (&mut c.encodes_instead, input.iter().map(|b| *b as u16).collect(), "replacementBytes")
                    }
                    _ => (&mut c.decodes_instead, units_in(order, &input), "replacement"),
                };
                let about = |n: i64| [About::Report, About::Ignore, About::Replace][n as usize];
                (instead.malformed, instead.unmappable) = (about(o[1]), about(o[2]));
                if with.len() > ROOM_INSTEAD {
                    return Err(thrown(what, "U_ILLEGAL_ARGUMENT_ERROR"));
                }
                if self == Charsets::SetEncoder {
                    // ICU's function that leaves something out is given more than it asks for, and then does so only if that
                    // begins with an `i`, and with what is unmappable. Otherwise it reports, and Java code leaves out as much
                    // again.
                    let about = |a| if a == About::Ignore { About::Report } else { a };
                    instead.malformed = about(instead.malformed);
                    if with.first() != Some(&(b'i' as u16)) {
                        instead.unmappable = about(instead.unmappable);
                    }
                }
                instead.with = with;
            }
            _ => {
                let (room, ends) = (o[6].max(0) as usize, o[7] != 0);
                let (took, put, wrong, fault, each, bytes) = match self {
                    Charsets::Encode => {
                        let units: Vec<_> = input.chunks_exact(2).map(|b| order.number(b) as u16).collect();
                        let made = c.encode(&library, &units, room, ends);
                        (made.took, made.made.len(), c.wrong_units, made.fault, Element::Byte, made.made)
                    }
                    _ => {
                        let made = c.decode(&library, &input, room, ends);
                        let bytes = made.made.iter().flat_map(|u| order.bytes(*u as i64, 2)).collect();
                        (made.took, made.made.len(), c.wrong_bytes, made.fault, Element::Char, bytes)
                    }
                };
                let is_wrong = matches!(fault, Some(Fault::Unassigned | Fault::Truncated | Fault::Illegal));
                let wrong = if is_wrong { wrong as i64 } else { -1 };
                slots.extend([took as i64, put as i64, wrong, fault.map_or(0, |f| f as i64)]);
                if !bytes.is_empty() {
                    return Ok(Next::Store(jvm.element(o[4], o[5], each)?, bytes));
                }
            }
        }
        Ok(Next::Nothing)
    }
}

impl Jvm {
    /// Those of ICU's data file in the system.
    fn converters_of_icu(&mut self) -> Result<Arc<Library>, Trouble> {
        if self.charsets.is_none() {
            self.charsets = self.file_of_icu().and_then(Library::read);
        }
        match &self.charsets {
            Some(library) => Ok(library.clone()),
            None => stop(format!("a system of Android without ICU's data file in {FOLDER}"))?,
        }
    }

    /// The methods of `NativeConverter`.
    pub(crate) fn charsets_native(&mut self, method: &str) -> Option<Vec<Ins>> {
        use self::Charsets as C;
        let (name, takes) = method.split_once('(')?;
        let on = |does: C| vec![Local(0), Charsets(does), Return];
        let gives = |does: C| vec![Local(0), Charsets(does), ReturnValue];
        let texts = self.refer(Ref::NewArray("[Ljava/lang/String;".into()));
        // Of the name in this local, those from this one on, which are at least none, in a new array.
        let array = |code: &mut Code, name: Ins, from: i64, [count, array, at]: [u16; 3]| {
            code.add(&[Local(count), Const(from), Do(Ty::Int, self::Do::Sub), texts, SetLocal(array)]);
            code.add(&[Const(0), SetLocal(at)]).mark(0);
            code.add(&[Local(at), Local(array), Length, IfTwo(self::If::Ge, label(1)), Local(array), Local(at), name]);
            code.add(&[Local(at), Const(from), Do(Ty::Int, self::Do::Add), Charsets(C::Name)]);
            code.add(&[PutElement(Element::Reference), Inc(at, 1), Goto(label(0))]).mark(1);
        };
        Some(match name {
            "getAvailableCharsetNames" => {
                let mut code = Code::new(&[Const(0), Charsets(C::Names), SetLocal(0)]);
                array(&mut code, Const(0), 0, [0, 1, 2]);
                code.add(&[Local(1), ReturnValue]).end()
            }
            "charsetForName" => {
                let init = self.refer(call(SPECIAL, CHARSET, &format!("<init>({TEXT}{TEXT}[{TEXT})V")));
                let new = self.refer(Ref::New(CHARSET.into()));
                let name = |n: i64| [Local(0), Const(n), Charsets(C::Name)];
                let mut code = Code::new(&[Local(0), Charsets(C::Names), SetLocal(1), Local(1)]);
                code.add(&[If(self::If::Eq, label(9))]);
                array(&mut code, Local(0), 2, [1, 2, 3]);
                code.add(&[new, Dup(1, 0)]).add(&name(0)).add(&name(1)).add(&[Local(2), init, ReturnValue]);
                code.mark(9).add(&[Const(0), ReturnValue]).end()
            }
            "contains" => {
                let open = Charsets(C::Open);
                vec![Local(0), open, Local(1), open, Charsets(C::Contains), ReturnValue]
            }
            "getSubstitutionBytes" => gives(C::Substitute),
            "openConverter" => vec![Local(0), Charsets(C::OpenOrThrow), Const(0), ReturnWide],
            "closeConverter" => on(C::Close),
            "resetByteToChar" => on(C::ResetDecoding),
            "resetCharToByte" => on(C::ResetEncoding),
            "getNativeFinalizer" => vec![ConstWide(super::art::collect::FREED[0]), ReturnWide],
            "getMaxBytesPerChar" => gives(C::Widest),
            "getAveBytesPerChar" => gives(C::Middle),
            "getAveCharsPerByte" => {
                let one = Const(1f32.to_bits() as i32 as i64);
                let widest = [one, Local(0), Charsets(C::Widest), Convert(Ty::Int, Ty::Float)];
                [&widest[..], &[Do(Ty::Float, self::Do::Div), ReturnValue]].concat()
            }
            "setCallbackEncode" if takes.starts_with("JII") => {
                let of = [Local(0), Local(2), Local(3), Local(4), Local(4), Length];
                [&of[..], &[Charsets(C::SetEncoder), Return]].concat()
            }
            "setCallbackDecode" if takes.starts_with("JII") => {
                vec![Local(0), Local(2), Local(3), Local(4), Charsets(C::SetDecoder), Return]
            }
            "encode" | "decode" => {
                // Converter, from, where that ends, to, where that ends, both places and how many were wrong, is it the
                // end?
                let encodes = name == "encode";
                let does = if encodes { C::Encode } else { C::Decode };
                let at = |i: i64| [Local(6), Const(i), GetElement(Element::Int)];
                let less = Do(Ty::Int, self::Do::Sub);
                let mut code = Code::new(&[Local(0), Local(2)]);
                code.add(&at(0)).add(&[Local(3)]).add(&at(0)).add(&[less, Local(4)]).add(&at(1)).add(&[Local(5)]);
                code.add(&at(1)).add(&[less, Local(7), Charsets(does)]);
                code.add(&[SetLocal(8), SetLocal(9), SetLocal(10), SetLocal(11)]);
                code.add(&[Local(6), Const(0), Local(11), PutElement(Element::Int), Local(6), Const(1), Local(10)]);
                if encodes {
                    // Where the bytes end is told by its place in the array, all else by how many.
                    code.add(&at(1)).add(&[Do(Ty::Int, self::Do::Add)]);
                }
                code.add(&[PutElement(Element::Int), Local(9), If(self::If::Lt, label(0))]);
                code.add(&[Local(6), Const(2), Local(9), PutElement(Element::Int)]).mark(0);
                code.add(&[Local(8), Local(7), Charsets(C::Throw { encodes }), Local(8), ReturnValue]).end()
            }
            _ => return None,
        })
    }
}
