//! XML's text cut into tokens, as Expat cuts it: what it takes for a whole token, for the beginning of one, and where it says
//! that something wrong stands.

use super::letters::in_name;
use serde::{Deserialize, Serialize};

/// How characters are bytes.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(super) enum Coding {
    Utf8,
    /// UTF-8 as what an entity stands for is kept: a CR in it came from a reference, and is a space like others.
    Kept,
    Ascii,
    Latin,
    Big,
    Little,
}

impl Coding {
    pub(super) fn unit(self) -> usize {
        if matches!(self, Coding::Big | Coding::Little) {
            2
        } else {
            1
        }
    }
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Kind {
    Wrong,
    /// One that isn't alone: of so many bytes.
    Lead(usize),
    /// Of two bytes, and not of ASCII.
    Wide,
    Space,
    Cr,
    Lf,
    /// A letter that a name may begin with.
    Letter,
    Hex,
    Digit,
    /// A dot, or another that stands in names only.
    Dot,
    Other,
    /// What has a meaning of its own.
    Sign(u8),
}

/// Why there is no token.
#[derive(Clone, PartialEq, Debug)]
pub(super) enum Stop {
    Nothing,
    Partial,
    PartialCharacter,
    /// From here on it is wrong.
    Invalid(usize),
    /// One that reaches to the end, and that may go on behind it.
    Maybe(Token),
}

pub(super) type Span = (usize, usize);

#[derive(Clone, PartialEq, Debug)]
pub(super) struct Attribute {
    pub(super) name: Span,
    pub(super) value: Span,
    /// That it stands for itself.
    pub(super) is_plain: bool,
}

#[derive(Clone, PartialEq, Debug)]
pub(super) enum Token {
    Start {
        name: Span,
        attributes: Vec<Attribute>,
        is_empty: bool,
    },
    End(Span),
    Entity(Span),
    /// None for a number that is no character.
    Character(Option<char>),
    Declaration,
    Instruction {
        target: Span,
        data: Span,
    },
    Comment(Span),
    Newline,
    OpensCdata,
    ClosesCdata,
    Text,
    LastCr,
    LastBracket,
    // Ahead of the document's element.
    Space,
    Root,
    Opens(Span),
    Closes,
    Literal(Span),
    /// A name, with a prefix or not.
    Name(bool),
    /// What is no name, with letters of one.
    Word,
    /// A name and the sign behind it.
    Counted,
    Hash(Span),
    Percent,
    Parameter,
    Comma,
    Or,
    Bracket,
    EndBracket,
    Paren,
    /// With the sign behind it, or 0.
    EndParen(u8),
    Conditional,
    EndConditional,
}

type Found<T> = Result<T, Stop>;

pub(super) struct Scan<'a> {
    pub(super) coding: Coding,
    /// Whether a colon stands for itself, and not for a letter.
    pub(super) has_namespaces: bool,
    pub(super) bytes: &'a [u8],
    pub(super) at: usize,
    pub(super) end: usize,
}

const QUOTE: Kind = Kind::Sign(b'"');
const APOSTROPHE: Kind = Kind::Sign(b'\'');

impl Scan<'_> {
    fn has(&self, count: usize) -> bool {
        self.at + count * self.coding.unit() <= self.end
    }

    fn step(&mut self) {
        self.at += self.coding.unit();
    }

    /// The character here, if it is of one unit.
    fn unit_at(&self, at: usize) -> u32 {
        let b = &self.bytes[at..];
        match self.coding {
            Coding::Big => u32::from(b[0]) << 8 | u32::from(b[1]),
            Coding::Little => u32::from(b[1]) << 8 | u32::from(b[0]),
            Coding::Utf8 | Coding::Kept | Coding::Ascii | Coding::Latin => b[0].into(),
        }
    }

    fn kind_at(&self, at: usize) -> Kind {
        let c = self.unit_at(at);
        match (c, self.coding) {
            (0x80.., Coding::Ascii) => Kind::Wrong,
            (0xc0..=0xdf, Coding::Utf8 | Coding::Kept) => Kind::Lead(2),
            (0xe0..=0xef, Coding::Utf8 | Coding::Kept) => Kind::Lead(3),
            (0xf0..=0xf4, Coding::Utf8 | Coding::Kept) => Kind::Lead(4),
            (0x80.., Coding::Utf8 | Coding::Kept) | (0xdc00..=0xdfff | 0xfffe | 0xffff, _) => Kind::Wrong,
            (0xd800..=0xdbff, _) => Kind::Lead(4),
            (0x100.., _) => Kind::Wide,
            // Those below 0x100 are looked up elsewhere if they aren't of UTF-8: three more are letters there.
            (0xaa | 0xb5 | 0xba, _) => Kind::Letter,
            (0x80.., _) if in_name(c, true) => Kind::Letter,
            (0x80.., _) if in_name(c, false) => Kind::Dot,
            (0x80.., _) => Kind::Other,
            _ => match c as u8 {
                b'\t' | b' ' => Kind::Space,
                b'\r' if self.coding == Coding::Kept => Kind::Space,
                b'\r' => Kind::Cr,
                b'\n' => Kind::Lf,
                0..=0x1f => Kind::Wrong,
                b'0'..=b'9' => Kind::Digit,
                b'a'..=b'f' | b'A'..=b'F' => Kind::Hex,
                b'a'..=b'z' | b'A'..=b'Z' | b'_' => Kind::Letter,
                b':' if !self.has_namespaces => Kind::Letter,
                b'.' => Kind::Dot,
                b'$' | b'@' | b'\\' | b'^' | b'`' | b'{' | b'}' | b'~' | 0x7f => Kind::Other,
                sign => Kind::Sign(sign),
            },
        }
    }

    fn kind(&self) -> Found<Kind> {
        if self.has(1) {
            Ok(self.kind_at(self.at))
        } else {
            Err(Stop::Partial)
        }
    }

    fn is(&self, sign: u8) -> Found<bool> {
        if self.has(1) {
            Ok(self.unit_at(self.at) == u32::from(sign))
        } else {
            Err(Stop::Partial)
        }
    }

    fn wrong<T>(&self) -> Found<T> {
        Err(Stop::Invalid(self.at))
    }

    /// Past this sign, or wrong.
    fn needs(&mut self, sign: u8) -> Found<()> {
        if !self.is(sign)? {
            return self.wrong();
        }
        self.step();
        Ok(())
    }

    fn is_right(&self, length: usize) -> bool {
        self.coding.unit() == 2
            || std::str::from_utf8(&self.bytes[self.at..self.at + length])
                .is_ok_and(|s| !matches!(s, "\u{fffe}" | "\u{ffff}"))
    }

    /// How many bytes the character has; those of more than one unit are looked at.
    fn length(&self) -> Found<usize> {
        match self.kind()? {
            Kind::Wrong => self.wrong(),
            Kind::Lead(n) if self.at + n > self.end => Err(Stop::PartialCharacter),
            Kind::Lead(n) if !self.is_right(n) => self.wrong(),
            Kind::Lead(n) => Ok(n),
            _ => Ok(self.coding.unit()),
        }
    }

    /// Past any one character that XML has.
    fn any(&mut self) -> Found<()> {
        self.at += self.length()?;
        Ok(())
    }

    /// Past one of a name's, if there is one here.
    fn letter(&mut self, first: bool) -> Found<bool> {
        match self.kind()? {
            Kind::Letter | Kind::Hex => self.step(),
            Kind::Digit | Kind::Dot | Kind::Sign(b'-') if !first => self.step(),
            Kind::Wide | Kind::Lead(_) => {
                let length = self.length()?;
                let text = self.text((self.at, self.at + length));
                if !text.chars().next().is_some_and(|c| in_name(c.into(), first)) {
                    return self.wrong();
                }
                self.at += length;
            }
            _ => return Ok(false),
        }
        Ok(true)
    }

    /// A name's first letter, which has to be here.
    fn first(&mut self) -> Found<()> {
        if self.letter(true)? {
            Ok(())
        } else {
            self.wrong()
        }
    }

    fn letters(&mut self) -> Found<()> {
        while self.letter(false)? {}
        Ok(())
    }

    /// A name with a prefix or without.
    fn name(&mut self) -> Found<Span> {
        let from = self.at;
        self.first()?;
        self.letters()?;
        if self.has_namespaces && self.is(b':')? {
            self.step();
            self.first()?;
            self.letters()?;
        }
        Ok((from, self.at))
    }

    fn is_space(&self) -> Found<bool> {
        Ok(matches!(self.kind()?, Kind::Space | Kind::Cr | Kind::Lf))
    }

    /// Whether there were any.
    fn spaces(&mut self) -> Found<bool> {
        let from = self.at;
        while self.is_space()? {
            self.step();
        }
        Ok(self.at > from)
    }

    /// Of a token: there may be nothing, or a half of a unit.
    fn begins(&mut self) -> Found<()> {
        if self.at >= self.end {
            return Err(Stop::Nothing);
        }
        self.end -= (self.end - self.at) % self.coding.unit();
        if self.at == self.end {
            Err(Stop::Partial)
        } else {
            Ok(())
        }
    }

    fn newline(&mut self) -> Token {
        let is_cr = self.kind_at(self.at) == Kind::Cr;
        self.step();
        if is_cr && self.has(1) && self.kind_at(self.at) == Kind::Lf {
            self.step();
        }
        Token::Newline
    }

    /// The token here, within an element.
    pub(super) fn content(&mut self) -> Found<Token> {
        self.begins()?;
        let from = self.at;
        match self.kind()? {
            Kind::Sign(b'<') => {
                self.step();
                return self.tag();
            }
            Kind::Sign(b'&') => {
                self.step();
                return self.reference();
            }
            Kind::Cr if !self.has(2) => return Ok(Token::LastCr),
            Kind::Cr | Kind::Lf => return Ok(self.newline()),
            Kind::Sign(b']') => {}
            _ => self.any()?,
        }
        while self.has(1) {
            match self.kind()? {
                Kind::Sign(b']') => {
                    let after = |n: usize| self.unit_at(self.at + n * self.coding.unit());
                    let is_alone =
                        self.has(2) && after(1) != u32::from(b']') || self.has(3) && after(2) != u32::from(b'>');
                    match (is_alone, self.has(3)) {
                        (true, _) => self.step(),
                        // The end of a CDATA section that none began.
                        (_, true) => return Err(Stop::Invalid(self.at + 2 * self.coding.unit())),
                        _ if self.at == from => return Ok(Token::LastBracket),
                        _ => break,
                    }
                }
                Kind::Sign(b'<' | b'&') | Kind::Cr | Kind::Lf => break,
                _ if self.any().is_err() => break,
                _ => {}
            }
        }
        Ok(Token::Text)
    }

    pub(super) fn cdata(&mut self) -> Found<Token> {
        self.begins()?;
        match self.kind()? {
            Kind::Sign(b']') => {
                self.step();
                if self.is(b']')? {
                    let second = self.at;
                    self.step();
                    if self.is(b'>')? {
                        self.step();
                        return Ok(Token::ClosesCdata);
                    }
                    self.at = second;
                }
            }
            Kind::Cr if !self.has(2) => return Err(Stop::Partial),
            Kind::Cr | Kind::Lf => return Ok(self.newline()),
            _ => self.any()?,
        }
        while self.has(1) {
            match self.kind()? {
                Kind::Sign(b']') | Kind::Cr | Kind::Lf => break,
                _ if self.any().is_err() => break,
                _ => {}
            }
        }
        Ok(Token::Text)
    }

    /// Behind a `<` within an element.
    fn tag(&mut self) -> Found<Token> {
        match self.kind()? {
            Kind::Sign(b'!') => {
                self.step();
                if self.is(b'-')? {
                    return self.comment();
                }
                self.needs(b'[')?;
                if !self.has(6) {
                    return Err(Stop::Partial);
                }
                for c in b"CDATA[" {
                    self.needs(*c)?;
                }
                Ok(Token::OpensCdata)
            }
            Kind::Sign(b'?') => {
                self.step();
                self.instruction()
            }
            Kind::Sign(b'/') => {
                self.step();
                let from = self.at;
                self.first()?;
                self.letters()?;
                while self.has_namespaces && self.is(b':')? {
                    self.step();
                    self.letters()?;
                }
                let name = (from, self.at);
                self.spaces()?;
                self.needs(b'>')?;
                Ok(Token::End(name))
            }
            _ => self.start(),
        }
    }

    fn start(&mut self) -> Found<Token> {
        let name = self.name()?;
        let mut attributes = vec![];
        loop {
            let is_apart = self.spaces()?;
            match self.kind()? {
                end @ Kind::Sign(b'>' | b'/') => {
                    self.step();
                    let is_empty = end == Kind::Sign(b'/');
                    if is_empty {
                        self.needs(b'>')?;
                    }
                    return Ok(Token::Start { name, attributes, is_empty });
                }
                _ if !is_apart => return self.wrong(),
                _ => {
                    let name = self.name()?;
                    self.spaces()?;
                    self.needs(b'=')?;
                    self.spaces()?;
                    let (value, is_plain) = self.value()?;
                    attributes.push(Attribute { name, value, is_plain });
                }
            }
        }
    }

    /// An attribute's value with the quotes around it: where it is between them, and whether it stands for itself.
    fn value(&mut self) -> Found<(Span, bool)> {
        let quote = self.kind()?;
        if quote != QUOTE && quote != APOSTROPHE {
            return self.wrong();
        }
        self.step();
        let (from, mut is_plain, mut after_space) = (self.at, true, true);
        loop {
            let kind = self.kind()?;
            let is_space = self.is(b' ')?;
            match kind {
                _ if kind == quote => {
                    let value = (from, self.at);
                    self.step();
                    return Ok((value, is_plain && (!after_space || value.0 == value.1)));
                }
                Kind::Sign(b'&') => {
                    self.step();
                    self.reference()?;
                    is_plain = false;
                }
                Kind::Sign(b'<') => return self.wrong(),
                Kind::Space | Kind::Cr | Kind::Lf => {
                    is_plain &= is_space && !after_space;
                    self.step();
                }
                _ => self.any()?,
            }
            after_space = is_space;
        }
    }

    /// Behind a `&`.
    pub(super) fn reference(&mut self) -> Found<Token> {
        if !self.is(b'#')? {
            let from = self.at;
            self.first()?;
            self.letters()?;
            let name = (from, self.at);
            self.needs(b';')?;
            return Ok(Token::Entity(name));
        }
        self.step();
        let is_hex = self.is(b'x')?;
        if is_hex {
            self.step();
        }
        let from = self.at;
        let mut number = Some(0u32);
        loop {
            let digit = match self.kind()? {
                Kind::Digit => true,
                Kind::Hex => is_hex,
                _ => false,
            };
            if !digit {
                break;
            }
            let base = if is_hex { 16 } else { 10 };
            let digit = char::from(self.unit_at(self.at) as u8).to_digit(base).expect("a digit");
            number = number.map(|n| n * base + digit).filter(|n| *n < 0x11_0000);
            self.step();
        }
        if self.at == from {
            return self.wrong();
        }
        self.needs(b';')?;
        let is_one =
            |c: &char| !matches!(c, '\u{fffe}' | '\u{ffff}' | '\0'..='\x1f') || matches!(c, '\t' | '\n' | '\r');
        Ok(Token::Character(number.and_then(char::from_u32).filter(is_one)))
    }

    /// At the first `-` of it.
    fn comment(&mut self) -> Found<Token> {
        self.step();
        self.needs(b'-')?;
        let from = self.at;
        loop {
            if !self.is(b'-')? {
                self.any()?;
                continue;
            }
            let to = self.at;
            self.step();
            if self.is(b'-')? {
                self.step();
                self.needs(b'>')?;
                return Ok(Token::Comment((from, to)));
            }
        }
    }

    /// Behind a `<?`.
    fn instruction(&mut self) -> Found<Token> {
        let from = self.at;
        self.first()?;
        self.letters()?;
        let target = (from, self.at);
        let is_end = self.is(b'?')?;
        if !is_end && !self.is_space()? {
            return self.wrong();
        }
        let name = self.text(target);
        if name != "xml" && name.eq_ignore_ascii_case("xml") {
            return self.wrong();
        }
        let token = |data| if name == "xml" { Token::Declaration } else { Token::Instruction { target, data } };
        if is_end {
            self.step();
            self.needs(b'>')?;
            return Ok(token((target.1, target.1)));
        }
        let mut data = None;
        loop {
            let to = self.at;
            if data.is_none() && !self.is_space()? {
                data = Some(to);
            }
            if !self.is(b'?')? {
                self.any()?;
                continue;
            }
            self.step();
            if self.is(b'>')? {
                self.step();
                return Ok(token((data.expect("it ends with a sign"), to)));
            }
        }
    }

    /// One that the end of what is there ends, if more could follow it.
    fn may_go_on(&self, token: Token) -> Found<Token> {
        if self.has(1) {
            Ok(token)
        } else {
            Err(Stop::Maybe(token))
        }
    }

    /// The token here, ahead of the document's element or behind it.
    pub(super) fn outside(&mut self) -> Found<Token> {
        self.begins()?;
        let from = self.at;
        let kind = self.kind()?;
        let Kind::Sign(sign) = kind else {
            return match kind {
                Kind::Space | Kind::Cr | Kind::Lf => {
                    let is_last_cr = |s: &Self| s.is(b'\r') == Ok(true) && !s.has(2);
                    if is_last_cr(self) {
                        self.step();
                        return Err(Stop::Maybe(Token::Space));
                    }
                    // A CR at the end may have an LF behind it.
                    while self.is_space() == Ok(true) && !is_last_cr(self) {
                        self.step();
                    }
                    Ok(Token::Space)
                }
                _ => self.word(),
            };
        };
        if sign == b'-' || sign == b':' {
            return self.word();
        }
        self.step();
        Ok(match sign {
            b'"' | b'\'' => {
                while self.kind()? != kind {
                    self.any()?;
                }
                let literal = Token::Literal((from + self.coding.unit(), self.at));
                self.step();
                self.may_go_on(literal.clone())?;
                if !self.is_space()? && !matches!(self.kind()?, Kind::Sign(b'>' | b'%' | b'[')) {
                    return self.wrong();
                }
                literal
            }
            b'<' => match self.kind()? {
                Kind::Sign(b'!') => {
                    self.step();
                    return self.declaration();
                }
                Kind::Sign(b'?') => {
                    self.step();
                    return self.instruction();
                }
                Kind::Letter | Kind::Hex | Kind::Wide | Kind::Lead(_) => {
                    self.at = from;
                    Token::Root
                }
                _ => return self.wrong(),
            },
            b'%' => {
                if self.is_space()? || self.is(b'%')? {
                    return Ok(Token::Percent);
                }
                self.first()?;
                self.letters()?;
                self.needs(b';')?;
                Token::Parameter
            }
            b',' => Token::Comma,
            b'|' => Token::Or,
            b'>' => Token::Closes,
            b'[' => Token::Bracket,
            b']' => {
                self.may_go_on(Token::EndBracket)?;
                if self.is(b']')? {
                    if !self.has(2) {
                        return Err(Stop::Partial);
                    }
                    if self.unit_at(self.at + self.coding.unit()) == u32::from(b'>') {
                        self.at += 2 * self.coding.unit();
                        return Ok(Token::EndConditional);
                    }
                }
                Token::EndBracket
            }
            b'(' => Token::Paren,
            b')' => {
                self.may_go_on(Token::EndParen(0))?;
                match self.kind()? {
                    Kind::Sign(counts @ (b'*' | b'?' | b'+')) => {
                        self.step();
                        Token::EndParen(counts)
                    }
                    Kind::Space | Kind::Cr | Kind::Lf | Kind::Sign(b'>' | b',' | b'|' | b')') => Token::EndParen(0),
                    _ => return self.wrong(),
                }
            }
            b'#' => {
                let from = self.at;
                self.first()?;
                while self.has(1) && self.letter(false)? {}
                let hash = Token::Hash((from, self.at));
                self.may_go_on(hash.clone())?;
                if !self.is_space()? && !matches!(self.kind()?, Kind::Sign(b')' | b'>' | b'%' | b'|')) {
                    return self.wrong();
                }
                hash
            }
            _ => {
                self.at = from;
                return self.wrong();
            }
        })
    }

    /// Behind a `<!`.
    fn declaration(&mut self) -> Found<Token> {
        if self.is(b'-')? {
            return self.comment();
        }
        if self.is(b'[')? {
            self.step();
            return Ok(Token::Conditional);
        }
        let from = self.at;
        while matches!(self.kind()?, Kind::Letter | Kind::Hex) {
            self.step();
        }
        let is_parameter = self.at > from && self.is(b'%')?;
        if is_parameter && !self.has(2) {
            return Err(Stop::Partial);
        }
        let after = || self.kind_at(self.at + self.coding.unit());
        let is_sign = is_parameter && matches!(after(), Kind::Space | Kind::Cr | Kind::Lf | Kind::Sign(b'%'));
        if self.at == from || is_sign || !is_parameter && !self.is_space()? {
            return self.wrong();
        }
        Ok(Token::Opens((from, self.at)))
    }

    fn word(&mut self) -> Found<Token> {
        let mut token = Token::Name(false);
        if self.length().is_ok() && !matches!(self.kind()?, Kind::Wide | Kind::Lead(_)) {
            if !self.letter(true)? {
                let is_sign = self.has_namespaces && self.is(b':')?;
                if !is_sign && !self.letter(false)? {
                    return self.wrong();
                }
                if is_sign {
                    self.step();
                }
                token = Token::Word;
            }
        } else {
            let length = self.length()?;
            let c = self.text((self.at, self.at + length)).chars().next().map_or(0, u32::from);
            if !in_name(c, false) {
                return self.wrong();
            }
            if !in_name(c, true) {
                token = Token::Word;
            }
            self.at += length;
        }
        while self.has(1) {
            if self.letter(false)? {
                continue;
            }
            match self.kind()? {
                Kind::Space | Kind::Cr | Kind::Lf | Kind::Sign(b'>' | b')' | b',' | b'|' | b'[' | b'%') => {
                    return Ok(token);
                }
                Kind::Sign(b':') => {
                    self.step();
                    let goes_on = token == Token::Name(false) && self.letter(false)?;
                    token = if goes_on { Token::Name(true) } else { Token::Word };
                }
                Kind::Sign(b'+' | b'*' | b'?') if token != Token::Word => {
                    self.step();
                    return Ok(Token::Counted);
                }
                _ => return self.wrong(),
            }
        }
        Err(Stop::Maybe(token))
    }

    /// Ahead of what ends a part of a value: a reference, a space, or a new line.
    pub(super) fn part(&mut self, of_attribute: bool) -> Found<Token> {
        let from = self.at;
        while self.has(1) {
            let kind = self.kind()?;
            let ends = match kind {
                Kind::Cr | Kind::Lf | Kind::Sign(b'&') => true,
                Kind::Space | Kind::Sign(b'<') => of_attribute,
                Kind::Sign(b'%') => !of_attribute,
                _ => false,
            };
            match kind {
                Kind::Sign(b'<') if ends => return self.wrong(),
                _ if !ends => self.any()?,
                _ if self.at > from => break,
                Kind::Cr | Kind::Lf => return Ok(self.newline()),
                Kind::Space => {
                    self.step();
                    return Ok(Token::Space);
                }
                Kind::Sign(b'&') => {
                    self.step();
                    return self.reference();
                }
                _ => {
                    self.step();
                    self.first()?;
                    self.letters()?;
                    self.needs(b';')?;
                    return Ok(Token::Parameter);
                }
            }
        }
        if self.at == from {
            Err(Stop::Nothing)
        } else {
            Ok(Token::Text)
        }
    }

    pub(super) fn text(&self, (from, to): Span) -> String {
        let bytes = &self.bytes[from..to];
        match self.coding {
            Coding::Utf8 | Coding::Kept | Coding::Ascii => String::from_utf8_lossy(bytes).into_owned(),
            Coding::Latin => bytes.iter().map(|b| char::from(*b)).collect(),
            Coding::Big | Coding::Little => {
                let mut units = (from..to.max(1) - 1).step_by(2).map(|at| self.unit_at(at));
                let mut text = String::new();
                while let Some(c) = units.next() {
                    // What follows the first half of a pair is taken for the second.
                    let c = match c {
                        0xd800..=0xdbff => 0x1_0000 + ((c & 0x3ff) << 10) + (units.next().unwrap_or(0) & 0x3ff),
                        _ => c,
                    };
                    text.extend(char::from_u32(c));
                }
                text
            }
        }
    }

    /// A run of text as the pieces that it is handed over in, each with where it begins: all of it, or what fits in 1024
    /// bytes of UTF-8 if it has to be converted.
    pub(super) fn pieces(&self, (from, to): Span) -> Vec<(usize, String)> {
        let text = self.text((from, to));
        if matches!(self.coding, Coding::Utf8 | Coding::Kept | Coding::Ascii) {
            return vec![(from, text)];
        }
        let (mut all, mut at) = (vec![(from, String::new())], from);
        for c in text.chars() {
            if all.last().expect("one at least").1.len() + c.len_utf8() > 1024 {
                all.push((at, String::new()));
            }
            all.last_mut().expect("one at least").1.push(c);
            at += if self.coding.unit() == 2 { 2 * c.len_utf16() } else { 1 };
        }
        all
    }

    /// The line and the column after this, which is counted on from those before it.
    pub(super) fn counts(&mut self, place: &mut (u32, u32)) {
        while self.has(1) {
            let kind = self.kind_at(self.at);
            if matches!(kind, Kind::Cr | Kind::Lf) {
                self.newline();
                *place = (place.0 + 1, 0);
                continue;
            }
            self.at += if let Kind::Lead(n) = kind { n } else { self.coding.unit() };
            place.1 += 1;
        }
    }

    /// Of a public identifier: where a character stands that it can't have.
    pub(super) fn wrong_in_public(&self, (from, to): Span) -> Option<usize> {
        let is_right = |at: &usize| match self.unit_at(*at) {
            c @ 0..0x80 => match c as u8 {
                b'\r' | b'\n' | b' ' => true,
                c => c.is_ascii_alphanumeric() || b"-'()+,./:=?;!*#@$_%".contains(&c),
            },
            _ => false,
        };
        (from..to).step_by(self.coding.unit()).find(|at| !is_right(at))
    }

    /// The character here if it is one of ASCII's, and before `to`.
    pub(super) fn ascii(&self, at: usize, to: usize) -> Option<u8> {
        if at >= to {
            return None;
        }
        u8::try_from(self.unit_at(at)).ok().filter(u8::is_ascii)
    }
}
