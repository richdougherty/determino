//! A parser of XML that says what it finds as it is given the text, piece by piece: the one behind Android's
//! `org.apache.harmony.xml.ExpatParser`, so it finds, orders and refuses things as Expat 2.7 does with what that class asks of
//! it. No parameter entity is read, and an external one only by who asks with [`Parser::child`].

mod declare;
mod letters;
mod scan;
#[cfg(test)]
mod tests;

use crate::shared::Shared;
use declare::Stage;
use scan::{Attribute, Coding, Scan, Span, Stop, Token};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, VecDeque};

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Error {
    Syntax,
    NoElements,
    InvalidToken,
    UnclosedToken,
    PartialCharacter,
    TagMismatch,
    DuplicateAttribute,
    JunkAfterElement,
    ParameterEntity,
    UndefinedEntity,
    RecursiveEntity,
    AsyncEntity,
    BadCharacter,
    BinaryEntity,
    ExternalInAttribute,
    MisplacedDeclaration,
    UnknownEncoding,
    UnclosedCdata,
    ExternalEntity,
    UnboundPrefix,
    UndeclaringPrefix,
    Declaration,
    PublicId,
    Finished,
    ReservedXml,
    ReservedXmlns,
    ReservedUri,
    Amplification,
}

impl Error {
    /// What Expat says of it.
    pub fn says(self) -> &'static str {
        match self {
            Error::Syntax => "syntax error",
            Error::NoElements => "no element found",
            Error::InvalidToken => "not well-formed (invalid token)",
            Error::UnclosedToken => "unclosed token",
            Error::PartialCharacter => "partial character",
            Error::TagMismatch => "mismatched tag",
            Error::DuplicateAttribute => "duplicate attribute",
            Error::JunkAfterElement => "junk after document element",
            Error::ParameterEntity => "illegal parameter entity reference",
            Error::UndefinedEntity => "undefined entity",
            Error::RecursiveEntity => "recursive entity reference",
            Error::AsyncEntity => "asynchronous entity",
            Error::BadCharacter => "reference to invalid character number",
            Error::BinaryEntity => "reference to binary entity",
            Error::ExternalInAttribute => "reference to external entity in attribute",
            Error::MisplacedDeclaration => "XML or text declaration not at start of entity",
            Error::UnknownEncoding => "unknown encoding",
            Error::UnclosedCdata => "unclosed CDATA section",
            Error::ExternalEntity => "error in processing external entity reference",
            Error::UnboundPrefix => "unbound prefix",
            Error::UndeclaringPrefix => "must not undeclare prefix",
            Error::Declaration => "XML declaration not well-formed",
            Error::PublicId => "illegal character(s) in public id",
            Error::Finished => "parsing finished",
            Error::ReservedXml => "reserved prefix (xml) must not be undeclared or bound to another namespace name",
            Error::ReservedXmlns => "reserved prefix (xmlns) must not be declared or undeclared",
            Error::ReservedUri => "prefix must not be bound to one of the reserved namespace names",
            Error::Amplification => "limit on input amplification factor (from DTD and entities) breached",
        }
    }
}

/// Of an element or an attribute. The URI and the prefix are empty where there is none, and always so where namespaces aren't
/// looked at: then a prefix is part of the local name.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct Name {
    pub uri: String,
    pub local: String,
    pub prefix: String,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Event {
    /// The prefix is empty for the default namespace, and the URI if there is to be none.
    StartNamespace {
        prefix: String,
        uri: String,
    },
    EndNamespace,
    Start {
        name: Name,
        attributes: Vec<(Name, String)>,
    },
    End,
    Text(String),
    Comment(String),
    StartCdata,
    EndCdata,
    StartDoctype {
        name: String,
        system: Option<String>,
        public: Option<String>,
    },
    EndDoctype,
    Instruction {
        target: String,
        data: String,
    },
    /// One that stands somewhere else. Its answer is [`Parser::refuse`] or nothing, ahead of what comes next.
    Entity {
        context: String,
        system: String,
        public: Option<String>,
    },
    Notation {
        name: String,
        system: Option<String>,
        public: Option<String>,
    },
    Unparsed {
        name: String,
        system: String,
        public: Option<String>,
        notation: String,
    },
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Step {
    Event(Event),
    /// All that can be said of what was given.
    Done,
    Failed(Error),
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
struct Entity {
    /// Of one that stands here.
    text: Option<Shared<Vec<u8>>>,
    system: String,
    public: Option<String>,
    notation: Option<String>,
    is_open: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Default_ {
    name: String,
    /// Otherwise the spaces in its value are made fewer.
    is_cdata: bool,
    value: Option<String>,
}

/// What a document says about itself ahead of its element.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Dtd {
    entities: BTreeMap<String, Entity>,
    /// By element.
    defaults: BTreeMap<String, Vec<Default_>>,
    /// That there may be more said where nobody looks: then an entity may be missing.
    has_more: bool,
    is_alone: bool,
    /// Until what nobody looks at could have changed what follows.
    counts: bool,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Tag {
    /// As it was written.
    name: Vec<u8>,
    prefixes: Vec<String>,
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
struct Open {
    entity: String,
    at: usize,
    level: usize,
    has_more: bool,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
enum Phase {
    Ahead,
    Within,
    Behind,
}

/// Where a part of the text comes from.
#[derive(Clone, Copy, PartialEq)]
enum From {
    Document,
    Entity,
    /// Counted with what it is a part of.
    Counted,
}

enum Flow {
    On(usize),
    /// Into an entity.
    Into(usize),
    /// All of it up to here, and what is left waits for more.
    Until(usize),
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Parser {
    has_namespaces: bool,
    /// None for one that it doesn't know; for an entity of a document none was given.
    encoding: Option<String>,
    is_child: bool,
    coding: Option<Coding>,
    /// What isn't done with yet, from `at` on.
    buffer: Shared<Vec<u8>>,
    at: usize,
    /// What Expat's buffer could hold, and how much it keeps of what it is done with: that says when a token that wasn't whole
    /// is looked at again.
    holds: (usize, usize),
    asked: usize,
    partial: usize,
    is_last: bool,
    has_ended: bool,
    is_running: bool,
    wrong: Option<Error>,
    found: VecDeque<(Option<usize>, Event)>,
    /// Where what was said last stands, and what is being looked at.
    event: Option<usize>,
    mark: Option<usize>,
    /// Lines and columns up to here.
    counted: usize,
    place: (u32, u32),
    phase: Phase,
    stage: Stage,
    declares: declare::Declares,
    dtd: Dtd,
    /// The namespaces of each prefix, the last one counts.
    prefixes: BTreeMap<String, Vec<Option<String>>>,
    tags: Vec<Tag>,
    in_cdata: bool,
    open: Vec<Open>,
    /// Bytes of the document, and of what entities stand for.
    read: (u64, u64),
}

const XML: &str = "http://www.w3.org/XML/1998/namespace";
const XMLNS: &str = "http://www.w3.org/2000/xmlns/";

/// The character of an entity that each document has.
fn predefined(name: &str) -> Option<char> {
    Some(match name {
        "lt" => '<',
        "gt" => '>',
        "amp" => '&',
        "quot" => '"',
        "apos" => '\'',
        _ => return None,
    })
}

fn with_newlines(text: &str) -> String {
    text.replace("\r\n", "\n").replace('\r', "\n")
}

impl Parser {
    pub fn new(encoding: &str, has_namespaces: bool) -> Parser {
        let xml = ("xml".to_string(), vec![Some(XML.to_string())]);
        Parser {
            has_namespaces,
            encoding: Some(encoding.into()),
            is_child: false,
            coding: None,
            buffer: Shared::default(),
            at: 0,
            holds: (0, 0),
            asked: 0,
            partial: 0,
            is_last: false,
            has_ended: false,
            is_running: false,
            wrong: None,
            found: VecDeque::new(),
            event: None,
            mark: None,
            counted: 0,
            place: (0, 0),
            phase: Phase::Ahead,
            stage: Stage::Begin,
            declares: declare::Declares::default(),
            dtd: Dtd {
                entities: BTreeMap::new(),
                defaults: BTreeMap::new(),
                has_more: false,
                is_alone: false,
                counts: true,
            },
            prefixes: BTreeMap::from_iter(has_namespaces.then_some(xml)),
            tags: vec![],
            in_cdata: false,
            open: vec![],
            read: (0, 0),
        }
    }

    pub fn has_namespaces(&self) -> bool {
        self.has_namespaces
    }

    /// One for an entity that stands somewhere else, with the context that the event gave.
    pub fn child(&self, context: &str) -> Parser {
        let mut child = Parser::new("", self.has_namespaces);
        (child.encoding, child.is_child, child.phase) = (None, true, Phase::Within);
        (child.dtd, child.read) = (self.dtd.clone(), self.read);
        child.prefixes.clear();
        child.dtd.entities.values_mut().for_each(|e| e.is_open = false);
        for part in context.split('\u{c}') {
            if let Some((prefix, uri)) = part.split_once('=') {
                child.prefixes.insert(prefix.into(), vec![Some(uri.into())]);
            } else if let Some(e) = child.dtd.entities.get_mut(part) {
                e.is_open = true;
            }
        }
        child
    }

    /// What a child read counts for the whole document.
    pub fn counts(&mut self, child: &Parser) {
        self.read = child.read;
    }

    /// Gives it this much more, after which [`Parser::step`] says what is there until it is done or has failed.
    pub fn feed(&mut self, bytes: &[u8], is_last: bool) {
        self.is_running = true;
        if self.has_ended {
            self.wrong = Some(Error::Finished);
        }
        if self.wrong.is_some() {
            return;
        }
        let at = std::mem::take(&mut self.at);
        self.buffer.drain(..at);
        self.buffer.extend(bytes);
        (self.event, self.mark, self.counted) = (None, None, 0);
        (self.asked, self.is_last) = (bytes.len(), is_last);
        // As much of a buffer as Expat would have by now.
        const KEEPS: usize = 1024;
        let needs = self.buffer.len();
        let (size, kept) = &mut self.holds;
        if *size == 0 || *kept + needs > *size {
            *kept = (*kept).min(KEEPS);
            while *size < *kept + needs || *size == 0 {
                *size = if *size == 0 { 2 * KEEPS } else { 2 * *size };
            }
        }
        let free = *kept - (*kept).min(KEEPS) + *size - (*kept + needs);
        if !is_last && needs < 2 * self.partial && self.asked <= free {
            self.is_running = false;
        }
    }

    pub fn step(&mut self) -> Step {
        loop {
            if let Some((event, found)) = self.found.pop_front() {
                self.event = event;
                return Step::Event(found);
            }
            if !self.is_running {
                return Step::Done;
            }
            let wrong = match (self.wrong, self.has_ended) {
                (Some(wrong), _) => Err(wrong),
                _ => self.advance(),
            };
            match wrong {
                Ok(true) => {}
                Ok(false) => {
                    self.is_running = false;
                    self.partial = if self.at == 0 { self.buffer.len() } else { 0 };
                    self.holds.1 += self.at;
                    self.event = self.mark;
                    if self.is_last {
                        self.has_ended = true;
                    } else {
                        self.counts_to(self.at);
                    }
                }
                Err(wrong) => {
                    self.is_running = false;
                    if self.wrong.is_none() {
                        self.wrong = Some(wrong);
                    }
                    if !self.found.is_empty() {
                        self.is_running = true;
                        continue;
                    }
                    self.event = self.mark;
                    return Step::Failed(wrong);
                }
            }
        }
    }

    /// For the entity that it told of last: it couldn't be had.
    pub fn refuse(&mut self) {
        self.wrong = Some(Error::ExternalEntity);
    }

    fn counts_to(&mut self, to: usize) {
        if to > self.counted {
            let bytes = self.buffer.clone();
            let mut scan = self.scan(&bytes, self.counted, to);
            let mut place = self.place;
            scan.counts(&mut place);
            (self.place, self.counted) = (place, to);
        }
    }

    /// Of what it told of last: the line from 1 on, and the column from 0 on.
    pub fn place(&mut self) -> (u32, u32) {
        if let Some(event) = self.event {
            self.counts_to(event);
        }
        (self.place.0 + 1, self.place.1)
    }

    fn scan<'a>(&self, bytes: &'a [u8], at: usize, end: usize) -> Scan<'a> {
        let coding = self.coding.unwrap_or(Coding::Utf8);
        Scan { coding, has_namespaces: self.has_namespaces, bytes, at, end }
    }

    fn tells(&mut self, event: Event) {
        self.found.push_back((self.mark, event));
    }

    /// So many bytes more were read.
    fn reads(&mut self, bytes: usize, from: From) -> Result<(), Error> {
        let (direct, other) = &mut self.read;
        match from {
            From::Counted => return Ok(()),
            From::Document if !self.is_child => *direct += bytes as u64,
            From::Document | From::Entity => *other += bytes as u64,
        }
        let all = *direct + *other;
        let factor = if *direct > 0 { all as f32 / *direct as f32 } else { (22 + *other) as f32 / 22.0 };
        if all >= 8 << 20 && factor > 100.0 {
            Err(Error::Amplification)
        } else {
            Ok(())
        }
    }

    /// One token further; whether there may be another.
    fn advance(&mut self) -> Result<bool, Error> {
        if let Some(open) = self.open.last().cloned() {
            self.in_entity(open)?;
            return Ok(true);
        }
        let bytes = self.buffer.clone();
        if self.coding.is_none() && !self.begins(&bytes)? {
            return Ok(false);
        }
        let flow = match self.phase {
            Phase::Ahead => self.ahead(&bytes)?,
            Phase::Within => self.content(&bytes, From::Document, self.at, self.is_child.into())?,
            Phase::Behind => self.behind(&bytes)?,
        };
        let (Flow::On(at) | Flow::Into(at) | Flow::Until(at)) = flow;
        self.at = at;
        Ok(!matches!(flow, Flow::Until(_)))
    }

    /// Finds out how characters are written here. It is false as long as too little is there to tell.
    fn begins(&mut self, bytes: &[u8]) -> Result<bool, Error> {
        let given = match &self.encoding {
            None => Coding::Utf8,
            Some(name) => match name.to_ascii_uppercase().as_str() {
                "UTF-8" => Coding::Utf8,
                "US-ASCII" => Coding::Ascii,
                "ISO-8859-1" => Coding::Latin,
                "UTF-16" | "UTF-16BE" => Coding::Big,
                "UTF-16LE" => Coding::Little,
                _ => return Err(Error::UnknownEncoding),
            },
        };
        self.mark = Some(0);
        let is_partial = match bytes {
            [] => true,
            [_] if given.unit() == 2 => true,
            [0xfe | 0xff | 0xef | 0 | b'<'] => true,
            [0xef, 0xbb] => true,
            _ => false,
        };
        if is_partial {
            return match bytes.len() {
                _ if !self.is_last => Ok(false),
                0 if self.is_child => Ok(false),
                0 => Err(Error::NoElements),
                _ => Err(Error::UnclosedToken),
            };
        }
        let (coding, skips) = match bytes {
            [0xfe, 0xff, ..] => (Coding::Big, 2),
            [0xff, 0xfe, ..] => (Coding::Little, 2),
            [0xef, 0xbb, 0xbf, ..] => (Coding::Utf8, 3),
            [b'<', 0, ..] => (Coding::Little, 0),
            [0, _, ..] => (Coding::Big, 0),
            [_, 0, ..] if !self.is_child => (Coding::Little, 0),
            _ => (given, 0),
        };
        self.coding = Some(coding);
        self.at = skips;
        self.reads(skips, From::Document)?;
        Ok(true)
    }

    fn behind(&mut self, bytes: &[u8]) -> Result<Flow, Error> {
        let from = self.at;
        let mut scan = self.scan(bytes, from, bytes.len());
        let token = scan.outside();
        self.mark = Some(from);
        if matches!(token, Ok(_) | Err(Stop::Maybe(_))) {
            self.reads(scan.at - from, From::Document)?;
        }
        match token {
            Ok(Token::Space) => {}
            Ok(Token::Comment(text)) => self.tells(Event::Comment(with_newlines(&scan.text(text)))),
            Ok(Token::Instruction { target, data }) => self.instruction(&scan, target, data),
            Err(Stop::Maybe(Token::Space)) => return Ok(Flow::Until(scan.at)),
            Err(Stop::Nothing) => return Ok(Flow::Until(from)),
            Err(Stop::Partial | Stop::PartialCharacter) if !self.is_last => return Ok(Flow::Until(from)),
            Err(Stop::Partial) => return Err(Error::UnclosedToken),
            Err(Stop::PartialCharacter) => return Err(Error::PartialCharacter),
            Err(Stop::Invalid(at)) => {
                self.mark = Some(at);
                return Err(Error::InvalidToken);
            }
            _ => return Err(Error::JunkAfterElement),
        }
        self.mark = Some(scan.at);
        Ok(Flow::On(scan.at))
    }

    fn instruction(&mut self, scan: &Scan, target: Span, data: Span) {
        let data = with_newlines(&scan.text(data));
        self.tells(Event::Instruction { target: scan.text(target), data });
    }

    fn in_entity(&mut self, open: Open) -> Result<(), Error> {
        let last = self.open.len() - 1;
        if !open.has_more {
            self.open.pop();
            self.entity(&open.entity).is_open = false;
            return Ok(());
        }
        let text = self.entity(&open.entity).text.clone().expect("only such are opened");
        let outer = self.coding.replace(Coding::Kept);
        let flow = self.content(&text, From::Entity, open.at, open.level);
        self.coding = outer;
        let (at, has_more) = match flow? {
            Flow::On(at) => (at, true),
            Flow::Into(at) => (at, at < text.len()),
            Flow::Until(at) => (at, false),
        };
        (self.open[last].at, self.open[last].has_more) = (at, has_more);
        Ok(())
    }

    fn entity(&mut self, name: &str) -> &mut Entity {
        self.dtd.entities.get_mut(name).expect("one that was declared")
    }

    /// The level of the tag within which all of this has to stay.
    fn level(&self) -> usize {
        self.tags.len() + usize::from(self.is_child)
    }

    fn marks(&mut self, from: From, at: usize) {
        if from == From::Document {
            self.mark = Some(at);
        }
    }

    /// The token at this place of an element's content.
    fn content(&mut self, bytes: &[u8], from: From, at: usize, level: usize) -> Result<Flow, Error> {
        let waits = from == From::Document && !self.is_last;
        let mut scan = self.scan(bytes, at, bytes.len());
        let token = if self.in_cdata { scan.cdata() } else { scan.content() };
        self.marks(from, at);
        let next = scan.at;
        let is_at_end = matches!(token, Ok(Token::LastCr | Token::LastBracket));
        match &token {
            Ok(_) if is_at_end => self.reads(if waits { 0 } else { bytes.len() - at }, from)?,
            Ok(_) => self.reads(next - at, from)?,
            _ => {}
        }
        let token = match token {
            Ok(_) if is_at_end && waits => return Ok(Flow::Until(at)),
            Ok(token) => token,
            Err(Stop::Invalid(at)) => {
                self.marks(from, at);
                return Err(Error::InvalidToken);
            }
            Err(_) if waits => return Ok(Flow::Until(at)),
            Err(Stop::PartialCharacter) => return Err(Error::PartialCharacter),
            Err(_) if self.in_cdata => return Err(Error::UnclosedCdata),
            Err(Stop::Nothing) => return self.ends(at, level),
            Err(_) => return Err(Error::UnclosedToken),
        };
        match token {
            Token::LastCr => {
                self.tells(Event::Text("\n".into()));
                return self.ends(bytes.len(), level);
            }
            Token::LastBracket => {
                self.tells(Event::Text(scan.text((at, bytes.len()))));
                if level == 0 || self.level() != level {
                    self.marks(from, bytes.len());
                }
                return self.ends(bytes.len(), level);
            }
            Token::Newline => self.tells(Event::Text("\n".into())),
            Token::Text => {
                for (begins, text) in scan.pieces((at, next)) {
                    self.marks(from, begins);
                    self.tells(Event::Text(text));
                }
            }
            Token::Character(c) => self.tells(Event::Text(c.ok_or(Error::BadCharacter)?.into())),
            Token::Entity(name) => return self.refers(&scan.text(name), next),
            Token::OpensCdata => {
                self.in_cdata = true;
                self.tells(Event::StartCdata);
            }
            Token::ClosesCdata => {
                self.in_cdata = false;
                self.tells(Event::EndCdata);
            }
            Token::Comment(text) => self.tells(Event::Comment(with_newlines(&scan.text(text)))),
            Token::Instruction { target, data } => self.instruction(&scan, target, data),
            Token::Declaration => return Err(Error::MisplacedDeclaration),
            Token::Start { name, attributes, is_empty } => {
                let counts = if is_empty { From::Counted } else { from };
                let mut prefixes = vec![];
                let started = self.starts(&scan, name, &attributes, (from, counts), &mut prefixes);
                if started.is_err() && is_empty {
                    self.unbinds(&prefixes);
                }
                started?;
                if is_empty {
                    self.marks(from, next);
                    self.tells(Event::End);
                    self.unbinds(&prefixes);
                } else {
                    self.tags.push(Tag { name: bytes[name.0..name.1].to_vec(), prefixes });
                }
            }
            Token::End(name) => {
                if self.level() == level {
                    return Err(Error::AsyncEntity);
                }
                let tag = self.tags.pop().expect("one above that level");
                if tag.name != bytes[name.0..name.1] {
                    self.marks(from, name.0);
                    return Err(Error::TagMismatch);
                }
                self.tells(Event::End);
                self.unbinds(&tag.prefixes);
            }
            _ => unreachable!("only outside of an element"),
        }
        if self.level() == 0 {
            self.phase = Phase::Behind;
        }
        Ok(Flow::On(next))
    }

    /// At the end of a text within this level.
    fn ends(&self, at: usize, level: usize) -> Result<Flow, Error> {
        match level {
            0 => Err(Error::NoElements),
            _ if self.level() != level => Err(Error::AsyncEntity),
            _ => Ok(Flow::Until(at)),
        }
    }

    fn unbinds(&mut self, prefixes: &[String]) {
        for prefix in prefixes.iter().rev() {
            self.tells(Event::EndNamespace);
            self.prefixes.get_mut(prefix).expect("it was bound").pop();
        }
    }

    /// The entity with this name, if it isn't skipped.
    fn finds(&self, name: &str) -> Result<Option<&Entity>, Error> {
        match self.dtd.entities.get(name) {
            None if !self.dtd.has_more || self.dtd.is_alone => Err(Error::UndefinedEntity),
            None => Ok(None),
            Some(e) if e.is_open => Err(Error::RecursiveEntity),
            Some(e) if e.notation.is_some() => Err(Error::BinaryEntity),
            e => Ok(e),
        }
    }

    fn refers(&mut self, name: &str, next: usize) -> Result<Flow, Error> {
        if let Some(c) = predefined(name) {
            self.reads(1, From::Entity)?;
            self.tells(Event::Text(c.into()));
            return Ok(Flow::On(next));
        }
        let Some(entity) = self.finds(name)? else { return Ok(Flow::On(next)) };
        if entity.text.is_some() {
            self.entity(name).is_open = true;
            let level = self.level();
            self.open.push(Open { entity: name.into(), at: 0, level, has_more: true });
            return Ok(Flow::Into(next));
        }
        let (system, public) = (entity.system.clone(), entity.public.clone());
        let bound = self.prefixes.iter().filter_map(|(p, all)| Some(format!("{p}={}", all.last()?.as_ref()?)));
        let open = self.dtd.entities.iter().filter(|(n, e)| e.is_open || *n == name).map(|(n, _)| n.clone());
        let context = bound.chain(open).collect::<Vec<_>>().join("\u{c}");
        self.tells(Event::Entity { context, system, public });
        Ok(Flow::On(next))
    }

    /// Of a start tag: its events, and which prefixes it binds.
    fn starts(
        &mut self,
        scan: &Scan,
        name: Span,
        given: &[Attribute],
        (from, counts): (From, From),
        bound: &mut Vec<String>,
    ) -> Result<(), Error> {
        let name = scan.text(name);
        let defaults = self.dtd.defaults.get(&name).cloned().unwrap_or_default();
        let (mut seen, mut attributes) = (vec![], vec![]);
        for a in given {
            let name = scan.text(a.name);
            if seen.contains(&name) {
                self.marks(from, a.name.0);
                return Err(Error::DuplicateAttribute);
            }
            let value = if a.is_plain {
                scan.text(a.value)
            } else {
                let is_cdata = defaults.iter().find(|d| d.name == name).is_none_or(|d| d.is_cdata);
                self.value(scan, a.value, is_cdata, (from, counts))?
            };
            seen.push(name.clone());
            attributes.extend(self.binds(name, value, bound)?);
        }
        for d in defaults {
            if let Some(value) = d.value.filter(|_| !seen.contains(&d.name)) {
                attributes.extend(self.binds(d.name, value, bound)?);
            }
        }
        let mut whole: Vec<(Name, String)> = vec![];
        let mut prefixed = std::collections::BTreeSet::new();
        for (name, value) in attributes {
            let name = match name.split_once(':') {
                Some((prefix, local)) if self.has_namespaces => {
                    let uri = self.bound(prefix).ok_or(Error::UnboundPrefix)?;
                    if !prefixed.insert((uri.clone(), local.to_string())) {
                        return Err(Error::DuplicateAttribute);
                    }
                    Name { uri, local: local.into(), prefix: prefix.into() }
                }
                _ => Name { local: name, ..Name::default() },
            };
            whole.push((name, value));
        }
        let name = match name.split_once(':') {
            Some((prefix, local)) if self.has_namespaces => {
                let uri = self.bound(prefix).ok_or(Error::UnboundPrefix)?;
                Name { uri, local: local.into(), prefix: prefix.into() }
            }
            _ => Name { uri: self.bound("").unwrap_or_default(), local: name, prefix: String::new() },
        };
        self.tells(Event::Start { name, attributes: whole });
        Ok(())
    }

    fn bound(&self, prefix: &str) -> Option<String> {
        self.prefixes.get(prefix)?.last()?.clone()
    }

    /// The attribute, unless it is one that binds a prefix.
    fn binds(
        &mut self,
        name: String,
        value: String,
        bound: &mut Vec<String>,
    ) -> Result<Option<(String, String)>, Error> {
        let prefix = match name.strip_prefix("xmlns") {
            Some("") if self.has_namespaces => "",
            Some(rest) if self.has_namespaces && rest.starts_with(':') => &rest[1..],
            _ => return Ok(Some((name, value))),
        };
        let is_xml = prefix == "xml";
        match value.as_str() {
            "" if !prefix.is_empty() => return Err(Error::UndeclaringPrefix),
            _ if prefix == "xmlns" => return Err(Error::ReservedXmlns),
            uri if uri.contains('|') => return Err(Error::Syntax),
            uri if is_xml && uri != XML => return Err(Error::ReservedXml),
            XML if !is_xml => return Err(Error::ReservedUri),
            XMLNS => return Err(Error::ReservedUri),
            _ => {}
        }
        let uri = Some(value.clone()).filter(|u| !u.is_empty());
        self.prefixes.entry(prefix.into()).or_default().push(uri);
        bound.push(prefix.into());
        self.tells(Event::StartNamespace { prefix: prefix.into(), uri: value });
        Ok(None)
    }

    /// What an attribute's value stands for, with what its entities stand for.
    fn value(
        &mut self,
        scan: &Scan,
        (at, end): Span,
        is_cdata: bool,
        (from, counts): (From, From),
    ) -> Result<String, Error> {
        let mut text = String::new();
        let space = |text: &mut String| {
            if is_cdata || !(text.is_empty() || text.ends_with(' ')) {
                text.push(' ');
            }
        };
        let mut at = at;
        // Each with where to go on in it; what was opened last is at the end.
        let mut open: Vec<(String, Shared<Vec<u8>>, usize)> = vec![];
        loop {
            let inner = open.last().map(|o| (o.1.clone(), o.2));
            let (token, next, name) = {
                let mut part = match &inner {
                    Some((bytes, at)) => {
                        let (bytes, has_namespaces) = (bytes.as_slice(), self.has_namespaces);
                        Scan { coding: Coding::Kept, has_namespaces, bytes, at: *at, end: bytes.len() }
                    }
                    None => Scan { at, end, ..*scan },
                };
                let begins = part.at;
                let token = part.part(true);
                let (from, counts) = if inner.is_some() { (From::Entity, From::Entity) } else { (from, counts) };
                match &token {
                    Ok(_) => self.reads(part.at - begins, counts)?,
                    Err(Stop::Nothing) => {}
                    Err(Stop::Invalid(at)) => {
                        self.marks(from, *at);
                        return Err(Error::InvalidToken);
                    }
                    Err(_) => {
                        self.marks(from, begins);
                        return Err(Error::InvalidToken);
                    }
                }
                let wrong = |p: &mut Self, e: Error| {
                    p.marks(from, begins);
                    e
                };
                let mut name = None;
                match token.clone() {
                    Ok(Token::Text) => text += &part.text((begins, part.at)),
                    Ok(Token::Space | Token::Newline) => space(&mut text),
                    Ok(Token::Character(None)) => return Err(wrong(self, Error::BadCharacter)),
                    Ok(Token::Character(Some(' '))) => space(&mut text),
                    Ok(Token::Character(Some(c))) => text.push(c),
                    Ok(Token::Entity(span)) => {
                        let of = part.text(span);
                        if let Some(c) = predefined(&of) {
                            self.reads(1, From::Entity)?;
                            text.push(c);
                        } else {
                            match self.finds(&of) {
                                // That one alone doesn't say where.
                                Err(Error::UndefinedEntity) => return Err(Error::UndefinedEntity),
                                Err(e) => return Err(wrong(self, e)),
                                Ok(None) => {}
                                Ok(Some(e)) if e.text.is_none() => {
                                    return Err(wrong(self, Error::ExternalInAttribute));
                                }
                                Ok(Some(_)) => name = Some(of),
                            }
                        }
                    }
                    _ => {}
                }
                (token, part.at, name)
            };
            match open.last_mut() {
                None => at = next,
                Some(o) => o.2 = next,
            }
            if let Some(name) = name {
                let e = self.entity(&name);
                e.is_open = true;
                let inner = e.text.clone().expect("it was looked at");
                open.push((name, inner, 0));
            } else if token == Err(Stop::Nothing) {
                let Some((name, ..)) = open.pop() else { break };
                self.entity(&name).is_open = false;
            }
        }
        if !is_cdata && text.ends_with(' ') {
            text.pop();
        }
        Ok(text)
    }
}
