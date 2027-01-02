//! What stands ahead of a document's element: the declaration of XML, and what the document type declares.

use super::scan::{Scan, Span, Stop, Token};
use super::{predefined, with_newlines, Default_, Entity, Error, Event, Flow, From, Parser, Phase};
use crate::shared::Shared;
use serde::{Deserialize, Serialize};

/// What may come next. Spaces may come everywhere.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) enum Stage {
    Begin,
    Ahead,
    /// Behind the document type.
    After,
    DoctypeName,
    DoctypeIds,
    DoctypePublic,
    DoctypeSystem,
    DoctypeSubset,
    DoctypeEnd,
    Subset,
    EntityName,
    ParameterName,
    EntityValue,
    EntityPublic,
    EntitySystem,
    /// A parameter entity has no notation.
    EntityEnd {
        is_parameter: bool,
    },
    EntityNotation,
    NotationName,
    NotationIds,
    NotationPublic,
    NotationSystem,
    NotationEnd,
    Attlist,
    AttributeName,
    AttributeType,
    Choice,
    ChoiceEnd,
    Notations,
    NotationChoice,
    NotationChoiceEnd,
    AttributeDefault,
    AttributeFixed,
    ElementName,
    ElementContent,
    GroupFirst,
    MixedEnd,
    MixedName,
    MixedNext,
    GroupItem,
    GroupNext,
    /// A `>`.
    Close,
}

/// What is being declared.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub(super) struct Declares {
    /// The document type, until it was told of.
    doctype: Option<String>,
    system: Option<String>,
    public: Option<String>,
    /// None for one that was declared before, or that nobody looks at any more.
    entity: Option<String>,
    is_parameter: bool,
    element: String,
    attribute: String,
    is_cdata: bool,
    notation: (String, Option<String>),
    /// What stands between the members of each group around this place.
    groups: Vec<Option<char>>,
}

fn without_spaces(public: &str) -> String {
    public.split([' ', '\r', '\n']).filter(|p| !p.is_empty()).collect::<Vec<_>>().join(" ")
}

impl Parser {
    pub(super) fn ahead(&mut self, bytes: &[u8]) -> Result<Flow, Error> {
        let (at, waits) = (self.at, !self.is_last);
        let mut scan = self.scan(bytes, at, bytes.len());
        let token = scan.outside();
        self.mark = Some(at);
        let (token, next) = match token {
            Ok(token) => (token, scan.at),
            Err(Stop::Invalid(at)) => {
                self.mark = Some(at);
                return Err(Error::InvalidToken);
            }
            Err(_) if waits => return Ok(Flow::Until(at)),
            Err(Stop::Maybe(token)) => (token, bytes.len()),
            Err(Stop::Nothing) => return Err(Error::NoElements),
            Err(Stop::Partial) => return Err(Error::UnclosedToken),
            Err(Stop::PartialCharacter) => return Err(Error::PartialCharacter),
        };
        if token == Token::Root && matches!(self.stage, Stage::Begin | Stage::Ahead | Stage::After) {
            self.phase = Phase::Within;
            return Ok(Flow::On(at));
        }
        self.reads(next - at, From::Document)?;
        self.declares_one(&scan, token, (at, next))?;
        Ok(Flow::On(next))
    }

    fn declares_one(&mut self, scan: &Scan, token: Token, all: Span) -> Result<(), Error> {
        let word = match &token {
            Token::Name(_) | Token::Word => scan.text(all),
            Token::Opens(span) | Token::Hash(span) => scan.text(*span),
            _ => String::new(),
        };
        let now = self.stage;
        self.stage = match (now, token) {
            (Stage::Begin, Token::Declaration) => {
                self.declaration(scan, all)?;
                Stage::Ahead
            }
            (_, Token::Space) if now == Stage::Begin => Stage::Ahead,
            (_, Token::Space) => now,
            (Stage::Begin | Stage::Ahead | Stage::After | Stage::Subset, Token::Comment(text)) => {
                self.tells(Event::Comment(with_newlines(&scan.text(text))));
                if now == Stage::Begin {
                    Stage::Ahead
                } else {
                    now
                }
            }
            (Stage::Begin | Stage::Ahead | Stage::After | Stage::Subset, Token::Instruction { target, data }) => {
                self.instruction(scan, target, data);
                if now == Stage::Begin {
                    Stage::Ahead
                } else {
                    now
                }
            }
            (Stage::Begin | Stage::Ahead, Token::Opens(_)) if word == "DOCTYPE" => Stage::DoctypeName,
            (Stage::DoctypeName, Token::Name(_)) => {
                self.declares.doctype = Some(word);
                Stage::DoctypeIds
            }
            (Stage::DoctypeIds, Token::Name(false)) if word == "SYSTEM" => Stage::DoctypeSystem,
            (Stage::DoctypeIds, Token::Name(false)) if word == "PUBLIC" => Stage::DoctypePublic,
            (Stage::DoctypePublic, Token::Literal(span)) => {
                self.dtd.has_more = true;
                self.declares.public = Some(self.public(scan, span)?);
                Stage::DoctypeSystem
            }
            (Stage::DoctypeSystem, Token::Literal(span)) => {
                self.dtd.has_more = true;
                self.declares.system = Some(scan.text(span));
                Stage::DoctypeSubset
            }
            (Stage::DoctypeIds | Stage::DoctypeSubset, Token::Bracket) => {
                self.tells_doctype();
                Stage::Subset
            }
            (Stage::DoctypeIds | Stage::DoctypeSubset | Stage::DoctypeEnd, Token::Closes) => {
                self.tells_doctype();
                self.tells(Event::EndDoctype);
                Stage::After
            }
            (Stage::Subset, Token::EndBracket) => Stage::DoctypeEnd,
            (Stage::Subset, Token::Parameter) => {
                self.dtd.has_more = true;
                self.dtd.counts = self.dtd.is_alone;
                now
            }
            (Stage::Subset, Token::Opens(_)) => match word.as_str() {
                "ENTITY" => Stage::EntityName,
                "ATTLIST" => Stage::Attlist,
                "ELEMENT" => Stage::ElementName,
                "NOTATION" => Stage::NotationName,
                _ => return Err(Error::Syntax),
            },
            (Stage::EntityName, Token::Percent) => Stage::ParameterName,
            (Stage::EntityName | Stage::ParameterName, Token::Name(false)) => {
                let is_parameter = now == Stage::ParameterName;
                let is_new = !is_parameter
                    && self.dtd.counts
                    && predefined(&word).is_none()
                    && !self.dtd.entities.contains_key(&word);
                if is_new {
                    self.dtd.entities.insert(word.clone(), Entity::default());
                }
                self.declares.entity = is_new.then_some(word);
                self.declares.is_parameter = is_parameter;
                Stage::EntityValue
            }
            (Stage::EntityValue, Token::Name(false)) if word == "SYSTEM" => Stage::EntitySystem,
            (Stage::EntityValue, Token::Name(false)) if word == "PUBLIC" => Stage::EntityPublic,
            (Stage::EntityValue, Token::Literal(span)) => {
                if self.dtd.counts {
                    let text = self.entity_value(scan, span)?;
                    if let Some(e) = self.declared() {
                        e.text = Some(Shared::from(text.into_bytes()));
                    }
                }
                Stage::Close
            }
            (Stage::EntityPublic, Token::Literal(span)) => {
                let public = self.public(scan, span)?;
                if let Some(e) = self.declared() {
                    e.public = Some(public);
                }
                Stage::EntitySystem
            }
            (Stage::EntitySystem, Token::Literal(span)) => {
                if let Some(e) = self.declared() {
                    e.system = scan.text(span);
                }
                Stage::EntityEnd { is_parameter: self.declares.is_parameter }
            }
            (Stage::EntityEnd { is_parameter: false }, Token::Name(false)) if word == "NDATA" => Stage::EntityNotation,
            (Stage::EntityNotation, Token::Name(false)) => {
                if let Some(e) = self.declared() {
                    e.notation = Some(word.clone());
                    let (system, public) = (e.system.clone(), e.public.clone());
                    let name = self.declares.entity.clone().expect("it is being declared");
                    self.tells(Event::Unparsed { name, system, public, notation: word });
                }
                Stage::Close
            }
            (Stage::EntityEnd { .. } | Stage::AttributeName | Stage::Close, Token::Closes) => Stage::Subset,
            (Stage::NotationName, Token::Name(false)) => {
                self.declares.notation = (word, None);
                Stage::NotationIds
            }
            (Stage::NotationIds, Token::Name(false)) if word == "SYSTEM" => Stage::NotationSystem,
            (Stage::NotationIds, Token::Name(false)) if word == "PUBLIC" => Stage::NotationPublic,
            (Stage::NotationPublic, Token::Literal(span)) => {
                self.declares.notation.1 = Some(self.public(scan, span)?);
                Stage::NotationEnd
            }
            (Stage::NotationSystem | Stage::NotationEnd, Token::Literal(span)) => {
                self.tells_notation(Some(scan.text(span)));
                Stage::Close
            }
            (Stage::NotationEnd, Token::Closes) => {
                self.tells_notation(None);
                Stage::Subset
            }
            (Stage::Attlist, Token::Name(_)) => {
                self.declares.element = word;
                Stage::AttributeName
            }
            (Stage::AttributeName, Token::Name(_)) => {
                (self.declares.attribute, self.declares.is_cdata) = (word, false);
                Stage::AttributeType
            }
            (Stage::AttributeType, Token::Name(false)) => match word.as_str() {
                "CDATA" => {
                    self.declares.is_cdata = true;
                    Stage::AttributeDefault
                }
                "ID" | "IDREF" | "IDREFS" | "ENTITY" | "ENTITIES" | "NMTOKEN" | "NMTOKENS" => Stage::AttributeDefault,
                "NOTATION" => Stage::Notations,
                _ => return Err(Error::Syntax),
            },
            (Stage::AttributeType, Token::Paren) => Stage::Choice,
            (Stage::Choice, Token::Word | Token::Name(_)) => Stage::ChoiceEnd,
            (Stage::ChoiceEnd, Token::Or) => Stage::Choice,
            (Stage::Notations, Token::Paren) => Stage::NotationChoice,
            (Stage::NotationChoice, Token::Name(false)) => Stage::NotationChoiceEnd,
            (Stage::NotationChoiceEnd, Token::Or) => Stage::NotationChoice,
            (Stage::ChoiceEnd | Stage::NotationChoiceEnd, Token::EndParen(0)) => Stage::AttributeDefault,
            (Stage::AttributeDefault, Token::Hash(_)) if word == "IMPLIED" || word == "REQUIRED" => {
                self.defaults(None);
                Stage::AttributeName
            }
            (Stage::AttributeDefault, Token::Hash(_)) if word == "FIXED" => Stage::AttributeFixed,
            (Stage::AttributeDefault | Stage::AttributeFixed, Token::Literal(span)) => {
                if self.dtd.counts {
                    let is_cdata = self.declares.is_cdata;
                    let value = self.value(scan, span, is_cdata, (From::Document, From::Counted))?;
                    self.defaults(Some(value));
                }
                Stage::AttributeName
            }
            (Stage::ElementName, Token::Name(_)) => Stage::ElementContent,
            (Stage::ElementContent, Token::Name(false)) if word == "EMPTY" || word == "ANY" => Stage::Close,
            (Stage::ElementContent, Token::Paren) => {
                self.declares.groups = vec![None];
                Stage::GroupFirst
            }
            (Stage::GroupFirst, Token::Hash(_)) if word == "PCDATA" => Stage::MixedEnd,
            (Stage::MixedEnd, Token::EndParen(0 | b'*')) | (Stage::MixedNext, Token::EndParen(b'*')) => Stage::Close,
            (Stage::MixedEnd | Stage::MixedNext, Token::Or) => Stage::MixedName,
            (Stage::MixedName, Token::Name(_)) => Stage::MixedNext,
            (Stage::GroupFirst | Stage::GroupItem, Token::Paren) => {
                self.declares.groups.push(None);
                Stage::GroupItem
            }
            (Stage::GroupFirst | Stage::GroupItem, Token::Name(_) | Token::Counted) => Stage::GroupNext,
            (Stage::GroupNext, Token::EndParen(_)) => {
                self.declares.groups.pop();
                if self.declares.groups.is_empty() {
                    Stage::Close
                } else {
                    now
                }
            }
            (Stage::GroupNext, sign @ (Token::Comma | Token::Or)) => {
                let sign = if sign == Token::Or { '|' } else { ',' };
                let group = self.declares.groups.last_mut().expect("within one");
                if group.is_some_and(|g| g != sign) {
                    return Err(Error::Syntax);
                }
                *group = Some(sign);
                Stage::GroupItem
            }
            (_, Token::Parameter) => return Err(Error::ParameterEntity),
            (_, Token::Declaration) => return Err(Error::MisplacedDeclaration),
            _ => return Err(Error::Syntax),
        };
        Ok(())
    }

    fn tells_doctype(&mut self) {
        if let Some(name) = self.declares.doctype.take() {
            let (system, public) = (self.declares.system.take(), self.declares.public.take());
            self.tells(Event::StartDoctype { name, system, public });
        }
    }

    fn tells_notation(&mut self, system: Option<String>) {
        let (name, public) = std::mem::take(&mut self.declares.notation);
        self.tells(Event::Notation { name, system, public });
    }

    fn declared(&mut self) -> Option<&mut Entity> {
        let name = self.declares.entity.as_ref().filter(|_| self.dtd.counts)?;
        self.dtd.entities.get_mut(name)
    }

    fn public(&mut self, scan: &Scan, span: Span) -> Result<String, Error> {
        if let Some(at) = scan.wrong_in_public(span) {
            self.mark = Some(at);
            return Err(Error::PublicId);
        }
        Ok(without_spaces(&scan.text(span)))
    }

    /// The attribute's default. The first one counts.
    fn defaults(&mut self, value: Option<String>) {
        if !self.dtd.counts {
            return;
        }
        let (name, is_cdata) = (self.declares.attribute.clone(), self.declares.is_cdata);
        let all = self.dtd.defaults.entry(self.declares.element.clone()).or_default();
        if value.is_none() || all.iter().all(|d| d.name != name) {
            all.push(Default_ { name, is_cdata, value });
        }
    }

    /// Its references to characters are looked at now, those to entities when it is used.
    fn entity_value(&mut self, scan: &Scan, (at, end): Span) -> Result<String, Error> {
        let (mut part, mut text) = (Scan { at, end, ..*scan }, String::new());
        loop {
            let begins = part.at;
            let token = part.part(false);
            self.mark = match token {
                Err(Stop::Invalid(at)) => Some(at),
                Ok(Token::Parameter | Token::Character(None)) | Err(Stop::Partial) => Some(begins),
                _ => self.mark,
            };
            match token {
                Ok(Token::Text | Token::Entity(_)) => text += &part.text((begins, part.at)),
                Ok(Token::Newline) => text.push('\n'),
                Ok(Token::Character(c)) => text.push(c.ok_or(Error::BadCharacter)?),
                Ok(Token::Parameter) => return Err(Error::ParameterEntity),
                Err(Stop::Nothing) => return Ok(text),
                _ => return Err(Error::InvalidToken),
            }
        }
    }

    fn declaration(&mut self, scan: &Scan, all: Span) -> Result<(), Error> {
        let found = Declaration::read(scan, all);
        let found = found.map_err(|at| {
            self.mark = Some(at);
            Error::Declaration
        })?;
        self.dtd.is_alone |= found.is_alone;
        Ok(())
    }
}

#[derive(Default)]
struct Declaration {
    /// And where it stands.
    encoding: Option<(String, usize)>,
    is_alone: bool,
}

/// What looks like an attribute there.
struct Said {
    name: String,
    at: usize,
    value: Span,
}

impl Declaration {
    /// What is wrong is told by where it stands.
    fn read(scan: &Scan, (at, next): Span) -> Result<Declaration, usize> {
        let unit = scan.coding.unit();
        let (from, end) = (at + 5 * unit, next - 2 * unit);
        let mut at = from;
        let mut found = Declaration::default();
        let mut said = next_said(scan, &mut at, end)?.ok_or(from)?;
        if said.name == "version" {
            match next_said(scan, &mut at, end)? {
                Some(next) => said = next,
                None => return Ok(found),
            }
        } else {
            return Err(said.at);
        }
        if said.name == "encoding" {
            if !scan.ascii(said.value.0, end).is_some_and(|c| c.is_ascii_alphabetic()) {
                return Err(said.value.0);
            }
            found.encoding = Some((scan.text(said.value), said.value.0));
            match next_said(scan, &mut at, end)? {
                Some(next) => said = next,
                None => return Ok(found),
            }
        }
        if said.name != "standalone" {
            return Err(said.at);
        }
        found.is_alone = match scan.text(said.value).as_str() {
            "yes" => true,
            "no" => false,
            _ => return Err(said.value.0),
        };
        spaces(scan, &mut at, end);
        if at == end {
            Ok(found)
        } else {
            Err(at)
        }
    }
}

fn spaces(scan: &Scan, at: &mut usize, end: usize) {
    while matches!(scan.ascii(*at, end), Some(b' ' | b'\t' | b'\r' | b'\n')) {
        *at += scan.coding.unit();
    }
}

fn next_said(scan: &Scan, at: &mut usize, end: usize) -> Result<Option<Said>, usize> {
    let (unit, before) = (scan.coding.unit(), *at);
    if before == end {
        return Ok(None);
    }
    spaces(scan, at, end);
    if *at == before {
        return Err(before);
    }
    if *at == end {
        return Ok(None);
    }
    let begins = *at;
    while !matches!(scan.ascii(*at, end).ok_or(*at)?, b'=' | b' ' | b'\t' | b'\r' | b'\n') {
        *at += unit;
    }
    let name = scan.text((begins, *at));
    spaces(scan, at, end);
    if scan.ascii(*at, end) != Some(b'=') || name.is_empty() {
        return Err(*at);
    }
    *at += unit;
    spaces(scan, at, end);
    let quote = scan.ascii(*at, end).filter(|c| matches!(c, b'"' | b'\'')).ok_or(*at)?;
    *at += unit;
    let from = *at;
    loop {
        match scan.ascii(*at, end) {
            Some(c) if c == quote => break,
            Some(c) if c.is_ascii_alphanumeric() || b".-_".contains(&c) => *at += unit,
            _ => return Err(*at),
        }
    }
    let value = (from, *at);
    *at += unit;
    Ok(Some(Said { name, at: begins, value }))
}
