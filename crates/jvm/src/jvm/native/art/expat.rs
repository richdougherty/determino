//! `org.apache.harmony.xml.ExpatParser` and its attributes: the parser behind SAX on Android, which calls back into Java as it
//! reads. The parser itself is `determino_base::xml`.

use crate::guest::{stop, Bytes, Request};
use crate::jvm::android::{units_in, Next};
use crate::jvm::link::{call, SPECIAL, VIRTUAL};
use crate::jvm::slots::Slots;
use crate::jvm::{Element, Handler, If, Ins, Jvm, Ref, Trouble};
use determino_base::shared::Shared;
use determino_base::xml::{Event, Name, Parser, Step};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use Ins::*;

use crate::jvm::native::files::{label, Code};

const PARSER: &str = "org/apache/harmony/xml/ExpatParser";
const ERROR: &str = "org/apache/harmony/xml/ExpatException";
const READS: &str = "the parser's calls of its handlers";

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Expat {
    /// An encoding's name and whether it is to look at namespaces: a new parser's number.
    Opens,
    /// Of a parser and a context: one for an entity that stands elsewhere.
    Child,
    /// A parser, an array of bytes or of chars, where in it and how many.
    Feeds {
        wide: bool,
    },
    /// A parser, a String and whether it is the last.
    Ends,
    /// Of a parser: which of `CALLS` is next, or `DONE`, or `FAILED`.
    Next,
    /// Of a parser: the String of what it told of last with this number, or null.
    Says(u8),
    /// How many bytes of text it told of, in UTF-8.
    Length,
    /// Its array for text, if it has one that is long enough for that.
    Buffer,
    /// A parser and a new array.
    Keeps,
    /// Of a parser: the array gets the text. It gives the array and how many chars there are.
    Text,
    Count,
    /// One of its handlers threw: it reads on to the end without them.
    Mutes,
    Line,
    Column,
    Closes,
    /// Of an element's attributes: some that stay.
    Clones,
    Frees,
    /// Attributes and the number of one: that part of it.
    Part(Part),
    /// Attributes and a qualified name: the number of the one with it, or -1.
    ByName,
    /// Attributes, a local name and a number: the next one from there on with it, or -1.
    ByLocal,
    /// Attributes, a URI and a number: whether that is of that one's name.
    IsUri,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Part {
    Uri,
    Local,
    Whole,
    Value,
}

/// A parser with what is between it and Java.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Reading {
    parser: Parser,
    /// Of an entity's: the document's, which has the two below for both, and the one that it is a part of.
    within: Option<(u32, u32)>,
    /// Names for the ends of what was begun.
    names: Vec<String>,
    /// An array that the next text goes into.
    buffer: i64,
    /// What it told of last.
    says: Vec<Option<String>>,
    is_entity: bool,
    is_start: bool,
}

/// By number. An element's attributes have that of their parser.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Readings {
    all: Shared<BTreeMap<u32, Reading>>,
    attributes: Shared<BTreeMap<u32, Vec<(Name, String)>>>,
    opened: u32,
}

const DONE: i64 = -1;
const FAILED: i64 = -2;
const START: i64 = 2;
const TEXTS: [i64; 2] = [4, 5];

/// The handlers, and which of what was said each of them gets; an interned String has an exclamation mark.
const CALLS: [(&str, &str); 14] = [
    ("startNamespace(SS)V", "0!1!"),
    ("endNamespace(S)V", "0!"),
    ("startElement(SSSJI)V", "0!1!2!"),
    ("endElement(SSS)V", "0!1!2!"),
    ("text([CI)V", ""),
    ("comment([CI)V", ""),
    ("startCdata()V", ""),
    ("endCdata()V", ""),
    ("startDtd(SSS)V", "0!1!2!"),
    ("endDtd()V", ""),
    ("processingInstruction(SS)V", "0!1"),
    ("handleExternalEntity(SSS)V", "012"),
    ("notationDecl(SSS)V", "012"),
    ("unparsedEntityDecl(SSSS)V", "0123"),
];

const ENTITY: i64 = 11;

fn whole(name: &Name) -> String {
    if name.prefix.is_empty() {
        name.local.clone()
    } else {
        format!("{}:{}", name.prefix, name.local)
    }
}

/// Without a colon or a prefix only the local name has to be the same.
fn is_named(name: &Name, asked: &str) -> bool {
    match asked.rsplit_once(':') {
        Some((prefix, local)) if !name.prefix.is_empty() => prefix == name.prefix && local == name.local,
        _ => asked == name.local,
    }
}

impl Readings {
    /// The arrays that parsers hold.
    pub(crate) fn buffers(&self) -> impl Iterator<Item = i64> + '_ {
        self.all.values().map(|r| r.buffer).filter(|at| *at != 0)
    }
}

impl Expat {
    fn operands(self) -> usize {
        match self {
            Expat::Feeds { .. } => 4,
            Expat::Ends | Expat::ByLocal | Expat::IsUri => 3,
            Expat::Opens | Expat::Child | Expat::Keeps | Expat::Part(_) | Expat::ByName => 2,
            _ => 1,
        }
    }

    pub(crate) fn request(self, jvm: &Jvm, slots: &[i64]) -> Result<Request, Trouble> {
        let o = &slots[slots.len() - self.operands()..];
        let text = match self {
            Expat::Opens => o[0],
            Expat::Child | Expat::Ends | Expat::ByName | Expat::ByLocal | Expat::IsUri | Expat::Feeds { .. } => o[1],
            _ => return Ok(Request::Own),
        };
        if text == 0 {
            return Err(Trouble::Throw("java/lang/NullPointerException", None));
        }
        let Expat::Feeds { wide } = self else { return Ok(Request::Peek(jvm.text_in_object(text)?)) };
        let (e, size) = if wide { (Element::Char, 2) } else { (Element::Byte, 1) };
        Ok(match o[3] as u32 {
            0 => Request::Own,
            n => Request::Peek(Bytes::At { from: (text + o[2] * size) as u64 + jvm.first(e), count: n * size as u32 }),
        })
    }

    pub(crate) fn done(self, jvm: &mut Jvm, slots: &mut Slots, input: Vec<u8>) -> Result<Next, Trouble> {
        let o = slots.split_off(slots.len() - self.operands());
        let order = jvm.byte_order();
        let units = || units_in(order, &input);
        let text = || String::from_utf16_lossy(&units());
        let n = o[0] as u32;
        let answer = match self {
            Expat::Opens => jvm.expat.opens(Parser::new(&text(), o[1] != 0), None),
            Expat::Child => {
                let r = jvm.reading(n)?;
                let (parser, document) = (r.parser.child(&text()), r.within.map_or(n, |w| w.0));
                jvm.expat.opens(parser, Some((document, n)))
            }
            Expat::Feeds { .. } | Expat::Ends => {
                let (bytes, is_last) = match self {
                    // As chars stand in memory.
                    Expat::Ends => (units().iter().flat_map(|u| order.bytes(*u as i64, 2)).collect(), o[2] != 0),
                    _ => (input, false),
                };
                jvm.reading(n)?.parser.feed(&bytes, is_last);
                return Ok(Next::Nothing);
            }
            Expat::Next => jvm.reads_on(n)?,
            Expat::Says(i) => {
                let Some(text) = jvm.reading(n)?.says[i as usize].clone() else {
                    slots.push(0);
                    return Ok(Next::Nothing);
                };
                let (at, all) = jvm.android_text_of(&text)?;
                slots.push(at);
                return Ok(Next::Fill(at, all));
            }
            Expat::Length => jvm.reading(n)?.told().len() as i64,
            Expat::Buffer => {
                let (length, document) = (jvm.reading(n)?.told().len() as u32, jvm.document(n)?);
                let buffer = jvm.reading(document)?.buffer;
                if buffer != 0 && jvm.length(buffer)? >= length as i64 {
                    buffer
                } else {
                    0
                }
            }
            Expat::Keeps => {
                let document = jvm.document(n)?;
                jvm.reading(document)?.buffer = o[1];
                return Ok(Next::Nothing);
            }
            Expat::Text => {
                let document = jvm.document(n)?;
                let bytes = jvm.reading(n)?.told().encode_utf16().flat_map(|u| order.bytes(u.into(), 2)).collect();
                let buffer = jvm.reading(document)?.buffer;
                slots.push(buffer);
                return Ok(Next::Store(buffer as u64 + jvm.first(Element::Char), bytes));
            }
            Expat::Count if jvm.reading(n)?.is_start => jvm.expat.attributes.get(&n).map_or(0, |a| a.len() as i64),
            Expat::Count => jvm.reading(n)?.told().encode_utf16().count() as i64,
            Expat::Mutes => {
                let r = jvm.reading(n)?;
                let mut is_entity = r.is_entity;
                loop {
                    if is_entity {
                        r.parser.refuse();
                    }
                    let Step::Event(e) = r.parser.step() else { return Ok(Next::Nothing) };
                    is_entity = matches!(e, Event::Entity { .. });
                }
            }
            Expat::Line => jvm.reading(n)?.parser.place().0 as i64,
            Expat::Column => jvm.reading(n)?.parser.place().1 as i64,
            Expat::Closes => {
                jvm.expat.all.remove(&n);
                jvm.expat.attributes.remove(&n);
                return Ok(Next::Nothing);
            }
            Expat::Clones => {
                let all = jvm.expat.of(n)?.clone();
                jvm.expat.opened += 1;
                let n = jvm.expat.opened;
                jvm.expat.attributes.insert(n, all);
                n.into()
            }
            Expat::Frees => {
                jvm.expat.attributes.remove(&n);
                return Ok(Next::Nothing);
            }
            Expat::Part(part) => {
                let (name, value) = &jvm.expat.of(n)?[o[1] as usize];
                let text = match part {
                    Part::Uri => name.uri.clone(),
                    Part::Local => name.local.clone(),
                    Part::Whole => whole(name),
                    Part::Value => value.clone(),
                };
                let (at, all) = jvm.android_text_of(&text)?;
                slots.push(at);
                return Ok(Next::Fill(at, all));
            }
            Expat::ByName => {
                let asked = text();
                jvm.expat.of(n)?.iter().position(|a| is_named(&a.0, &asked)).map_or(-1, |i| i as i64)
            }
            Expat::ByLocal => {
                let asked = text();
                let all = jvm.expat.of(n)?;
                (o[2]..all.len() as i64).find(|i| all[*i as usize].0.local == asked).unwrap_or(-1)
            }
            Expat::IsUri => (jvm.expat.of(n)?[o[2] as usize].0.uri == text()).into(),
        };
        slots.push(answer);
        Ok(Next::Nothing)
    }
}

impl Reading {
    /// The text that it told of last.
    fn told(&self) -> &str {
        self.says[0].as_deref().unwrap_or("")
    }
}

impl Readings {
    fn opens(&mut self, parser: Parser, within: Option<(u32, u32)>) -> i64 {
        self.opened += 1;
        let (names, says) = (vec![], vec![]);
        let reading = Reading { parser, within, names, buffer: 0, says, is_entity: false, is_start: false };
        self.all.insert(self.opened, reading);
        self.opened.into()
    }

    fn of(&self, attributes: u32) -> Result<&Vec<(Name, String)>, Trouble> {
        match self.attributes.get(&attributes) {
            Some(all) => Ok(all),
            None => Ok(stop("attributes of an element that Expat has let go of")?),
        }
    }
}

impl Jvm {
    fn reading(&mut self, n: u32) -> Result<&mut Reading, Trouble> {
        match self.expat.all.get_mut(&n) {
            Some(r) => Ok(r),
            None => Ok(stop("a parser of XML that there isn't")?),
        }
    }

    fn document(&mut self, n: u32) -> Result<u32, Trouble> {
        Ok(self.reading(n)?.within.map_or(n, |w| w.0))
    }

    /// The parser's next step: what it says is kept.
    fn reads_on(&mut self, n: u32) -> Result<i64, Trouble> {
        let document = self.document(n)?;
        let r = self.reading(n)?;
        let step = r.parser.step();
        let within = r.within;
        let event = match step {
            Step::Event(e) => e,
            end => {
                if let Some((_, of)) = within {
                    let parser = r.parser.clone();
                    self.reading(of)?.parser.counts(&parser);
                }
                let Step::Failed(error) = end else { return Ok(DONE) };
                self.reading(n)?.says = vec![Some(error.says().into())];
                return Ok(FAILED);
            }
        };
        let (is_entity, is_start) = (matches!(event, Event::Entity { .. }), matches!(event, Event::Start { .. }));
        let mut names = std::mem::take(&mut self.reading(document)?.names);
        let (which, says) = match event {
            Event::StartNamespace { prefix, uri } => {
                names.push(prefix.clone());
                (0, vec![Some(prefix), Some(uri)])
            }
            Event::EndNamespace => (1, vec![names.pop()]),
            Event::Start { name, attributes } => {
                self.expat.attributes.insert(n, attributes);
                let has_namespaces = self.reading(n)?.parser.has_namespaces();
                let qualified = whole(&name);
                let (uri, local) = if has_namespaces { (name.uri, name.local) } else { Default::default() };
                names.extend([qualified.clone(), uri.clone(), local.clone()]);
                (START, vec![Some(uri), Some(local), Some(qualified)])
            }
            Event::End => {
                let (local, uri) = (names.pop(), names.pop());
                (3, vec![uri, local, names.pop()])
            }
            Event::Text(text) => (TEXTS[0], vec![Some(text)]),
            Event::Comment(text) => (TEXTS[1], vec![Some(text)]),
            Event::StartCdata => (6, vec![]),
            Event::EndCdata => (7, vec![]),
            Event::StartDoctype { name, system, public } => (8, vec![Some(name), public, system]),
            Event::EndDoctype => (9, vec![]),
            Event::Instruction { target, data } => (10, vec![Some(target), Some(data)]),
            Event::Entity { context, system, public } => (ENTITY, vec![Some(context), public, Some(system)]),
            Event::Notation { name, system, public } => (12, vec![Some(name), public, system]),
            Event::Unparsed { name, system, public, notation } => {
                (13, vec![Some(name), public, Some(system), Some(notation)])
            }
        };
        self.reading(document)?.names = names;
        let r = self.reading(n)?;
        (r.says, r.is_entity, r.is_start) = (says, is_entity, is_start);
        Ok(which)
    }

    /// Calls what there is to call for the parser in local 1, until it is done with what it was given.
    fn calls_handlers(&mut self) -> Ins {
        if let Some(m) = self.method_names.get(READS) {
            return Call(*m);
        }
        let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
        let (again, throws) = (label(0), label(1));
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(1), Ins::Expat(Expat::Next), SetLocal(2), Local(2), Const(DONE)]);
        code.add(&[IfTwo(self::If::Ne, label(2)), Return]).mark(2);
        code.add(&[Local(2), Const(FAILED), IfTwo(self::If::Eq, throws)]);
        for (i, (method, gets)) in (0i64..).zip(CALLS) {
            let (next, mut marks) = (10 * (i as u32 + 1), 10 * (i as u32 + 1)..);
            marks.next();
            code.add(&[Local(2), Const(i), IfTwo(self::If::Ne, label(next))]);
            let mut count = 0;
            for g in gets.chars() {
                if g != '!' {
                    code.add(&[Local(1), Ins::Expat(Expat::Says(g as u8 - b'0')), SetLocal(3 + count)]);
                    count += 1;
                    continue;
                }
                let (at, is_null) = (2 + count, marks.next().expect("enough of them"));
                code.add(&[Local(at), If(self::If::Eq, label(is_null)), Local(at), intern, SetLocal(at)]);
                code.mark(is_null);
            }
            if TEXTS.contains(&i) {
                let has = marks.next().expect("enough of them");
                let array = self.refer(Ref::NewArray("[C".into()));
                code.add(&[Local(1), Ins::Expat(Expat::Buffer), If(self::If::Ne, label(has))]);
                code.add(&[Local(1), Local(1), Ins::Expat(Expat::Length), array, Ins::Expat(Expat::Keeps)]).mark(has);
            }
            code.add(&[Local(0)]);
            code.add(&(3..3 + count).map(Local).collect::<Vec<_>>());
            if TEXTS.contains(&i) {
                code.add(&[Local(1), Ins::Expat(Expat::Text), Local(1), Ins::Expat(Expat::Count)]);
            }
            if i == START {
                code.add(&[Local(1), Const(0), Local(1), Ins::Expat(Expat::Count)]);
            }
            let (named, takes) = method.split_once('(').expect("its descriptor");
            let method = format!("{named}({}", takes.replace('S', "Ljava/lang/String;"));
            code.add(&[self.refer(call(VIRTUAL, PARSER, &method)), Goto(again)]).mark(next);
        }
        let to = code.mark(1).len();
        code.add(&[self.refer(Ref::New(ERROR.into())), Dup(1, 0), Local(1), Ins::Expat(Expat::Says(0))]);
        code.add(&[self.refer(call(SPECIAL, ERROR, "<init>(Ljava/lang/String;)V")), Throw]);
        // One of them threw.
        let at = code.len();
        code.add(&[SetLocal(2), Local(1), Ins::Expat(Expat::Mutes), Local(2), Throw]);
        let m = self.made(READS, 2, 7, code.end());
        self.methods[m as usize].handlers.push(Handler { from: 0, to, at, class: None });
        Call(m)
    }

    pub(super) fn art_expat(&mut self, class: &str, name: &str) -> Option<Vec<Ins>> {
        let text = |part: Part| [Local(2), Local(4), Ins::Expat(Expat::Part(part))];
        let mut code = Code::new(&[]);
        Some(match (class.rsplit('/').next()?, name) {
            ("ExpatParser$JniInitializer", "staticInitialize") => vec![Return],
            ("ExpatParser", "initialize") => vec![Local(1), Local(2), Ins::Expat(Expat::Opens), Const(0), ReturnWide],
            ("ExpatParser", "createEntityParser") => {
                vec![Local(0), Local(2), Ins::Expat(Expat::Child), Const(0), ReturnWide]
            }
            ("ExpatParser", "appendString") => {
                let feeds = [Local(1), Local(3), Local(4), Ins::Expat(Expat::Ends)];
                [&feeds[..], &[Local(0), Local(1), self.calls_handlers(), Return]].concat()
            }
            ("ExpatParser", "appendBytes" | "appendChars") => {
                let feeds = Ins::Expat(Expat::Feeds { wide: name == "appendChars" });
                let calls = [Local(0), Local(1), self.calls_handlers(), Return];
                [&[Local(1), Local(3), Local(4), Local(5), feeds][..], &calls].concat()
            }
            ("ExpatParser", "line") => vec![Local(0), Ins::Expat(Expat::Line), ReturnValue],
            ("ExpatParser", "column") => vec![Local(0), Ins::Expat(Expat::Column), ReturnValue],
            ("ExpatParser", "release") => vec![Local(1), Ins::Expat(Expat::Closes), Return],
            ("ExpatParser", "releaseParser") => vec![Local(0), Ins::Expat(Expat::Closes), Return],
            ("ExpatParser", "cloneAttributes") => vec![Local(0), Ins::Expat(Expat::Clones), Const(0), ReturnWide],
            ("ExpatAttributes", "freeAttributes") => vec![Local(1), Ins::Expat(Expat::Frees), Return],
            ("ExpatAttributes", "getURI" | "getLocalName" | "getQName") => {
                let intern = self.refer(call(VIRTUAL, "java/lang/String", "intern()Ljava/lang/String;"));
                let part = match name {
                    "getURI" => Part::Uri,
                    "getLocalName" => Part::Local,
                    _ => Part::Whole,
                };
                [&text(part)[..], &[intern, ReturnValue]].concat()
            }
            ("ExpatAttributes", "getValueByIndex") => {
                vec![Local(0), Local(2), Ins::Expat(Expat::Part(Part::Value)), ReturnValue]
            }
            ("ExpatAttributes", "getIndexForQName" | "getValueForQName") => {
                code.add(&[Local(0), Local(2), Ins::Expat(Expat::ByName), SetLocal(5)]);
                self.ends_search(name, code)
            }
            ("ExpatAttributes", "getIndex" | "getValue") => {
                let null = self.thrower("java/lang/NullPointerException", None);
                code.add(&[Local(2), If(self::If::Ne, label(0)), Call(null)]).mark(0);
                code.add(&[Const(-1), SetLocal(5)]).mark(1).add(&[Inc(5, 1)]);
                code.add(&[Local(0), Local(3), Local(5), Ins::Expat(Expat::ByLocal), SetLocal(5)]);
                code.add(&[Local(5), If(self::If::Lt, label(2))]);
                code.add(&[Local(0), Local(2), Local(5), Ins::Expat(Expat::IsUri), If(self::If::Eq, label(1))]);
                code.mark(2);
                self.ends_search(name, code)
            }
            _ => return None,
        })
    }

    /// Gives the number in local 5 or the value of that attribute, if there is one.
    fn ends_search(&mut self, name: &str, mut code: Code) -> Vec<Ins> {
        if name.starts_with("getIndex") {
            return code.add(&[Local(5), ReturnValue]).end();
        }
        code.add(&[Local(5), If(self::If::Ge, label(9)), Const(0), ReturnValue]).mark(9);
        code.add(&[Local(0), Local(5), Ins::Expat(Expat::Part(Part::Value)), ReturnValue]).end()
    }
}
