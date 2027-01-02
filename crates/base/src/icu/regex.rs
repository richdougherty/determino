//! Regular expressions as ICU has them, which Android's `java.util.regex` asks: the syntax, and a search that goes back.

use crate::icu::{kind, plain, Characters};
use serde::{Deserialize, Serialize};
use std::sync::Arc;

pub mod flags {
    pub const UNIX_LINES: u32 = 1;
    pub const IGNORES_CASE: u32 = 2;
    pub const COMMENTS: u32 = 4;
    pub const LINES: u32 = 8;
    pub const DOT_IS_ALL: u32 = 32;
    /// Words as a dictionary has them.
    pub const WORDS: u32 = 256;
}

/// Ranges of characters, in order and apart, first and last.
#[derive(Clone, Default, PartialEq, Eq, Debug)]
struct Set(Vec<(u32, u32)>);

const LAST: u32 = 0x10_ffff;

impl Set {
    fn of(mut all: Vec<(u32, u32)>) -> Self {
        all.sort_unstable();
        let mut out: Vec<(u32, u32)> = Vec::with_capacity(all.len());
        for (from, to) in all {
            match out.last_mut() {
                Some(l) if from <= l.1.saturating_add(1) => l.1 = l.1.max(to),
                _ => out.push((from, to)),
            }
        }
        Set(out)
    }

    fn those(is: impl Fn(u32) -> bool) -> Self {
        let mut out: Vec<(u32, u32)> = vec![];
        for c in (0..=LAST).filter(|c| is(*c)) {
            match out.last_mut() {
                Some(l) if l.1 + 1 == c => l.1 = c,
                _ => out.push((c, c)),
            }
        }
        Set(out)
    }

    fn has(&self, c: u32) -> bool {
        let n = self.0.partition_point(|r| r.1 < c);
        self.0.get(n).is_some_and(|r| r.0 <= c)
    }

    fn others(&self) -> Self {
        let (mut out, mut from) = (vec![], 0);
        for (a, b) in &self.0 {
            if *a > from {
                out.push((from, a - 1));
            }
            from = b + 1;
        }
        if from <= LAST {
            out.push((from, LAST));
        }
        Set(out)
    }

    fn with(mut self, other: &Set) -> Self {
        self.0.extend(&other.0);
        Set::of(self.0)
    }

    fn only(self, other: &Set) -> Self {
        self.others().with(&other.others()).others()
    }

    fn without(self, other: &Set) -> Self {
        self.only(&other.others())
    }

    /// With the letters that fold to the same as one of its own.
    fn in_any_case(self, all: &Characters) -> Self {
        let mut folded: Vec<u32> = vec![];
        for (a, b) in &self.0 {
            folded.extend((*a..=*b).map(|c| all.folded(c)).filter(|f| !self.has(*f)));
        }
        let folded = Set::of(folded.into_iter().map(|c| (c, c)).collect());
        // Only letters have another case.
        let more = Set::those(|c| {
            let f = all.folded(c);
            f != c && (self.has(f) || folded.has(f)) || folded.has(c)
        });
        self.with(&more)
    }
}

/// What a place has to be like.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Place {
    /// `^`, or `\A`; and that of each line.
    Begin,
    LineBegins,
    /// `$`, or `\Z`; of each line; and `\z`.
    End,
    LineEnds,
    LastEnd,
    Word,
    NoWord,
    /// Where the last match ended.
    Goes,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum How {
    Greedy,
    Lazy,
    Possessive,
}

#[derive(Clone, Debug)]
enum Node {
    One(One),
    /// Letters that were folded, one or more: as many of the text's as fold to these.
    Folded(Vec<u32>),
    /// Any, and a CR with its LF as one.
    Dot,
    NewLine,
    Place(Place, bool),
    All(Vec<Node>),
    Any(Vec<Node>),
    Group(u32, Box<Node>),
    Repeat(Box<Node>, u32, Option<u32>, How),
    Atomic(Box<Node>),
    Look {
        behind: bool,
        not: bool,
        of: Box<Node>,
    },
    Same {
        group: u32,
        folds: bool,
    },
}

/// What matches one character.
#[derive(Clone, Debug)]
enum One {
    Char(u32),
    Folded(u32),
    /// One that folds to several, of which this is the first.
    Begins(u32),
    Of(Arc<Set>),
}

/// Where a search tries a pattern: what it leaves out shows in `hitEnd`.
#[derive(Clone, Debug)]
enum Starts {
    Anywhere,
    /// Only where the text begins.
    First,
    /// Where lines begin, and whether only LF ends them.
    Lines(bool),
    With(Vec<One>),
}

impl Starts {
    fn of(node: &Node) -> Self {
        let mut all = vec![];
        match node.begins_at() {
            Some((Place::Begin, _)) => Starts::First,
            Some((_, unix)) => Starts::Lines(unix),
            None if node.length().0 > 0 && node.begins_with(&mut all).is_some() => Starts::With(all),
            None => Starts::Anywhere,
        }
    }
}

#[derive(Clone, Debug)]
enum Op {
    One(One),
    Folded(Vec<u32>),
    Dot,
    NewLine,
    Place(Place, bool),
    Same {
        group: u32,
        folds: bool,
    },
    /// To the first, and if that fails to the second.
    Split(u32, u32),
    Jump(u32),
    /// Where it is, in this register.
    Mark(u32),
    /// The group's end: its begin was marked there.
    Closes {
        group: u32,
        mark: u32,
    },
    Zero(u32),
    /// The head of a loop: how often it went round, and where it was the last time.
    Loop {
        count: u32,
        mark: u32,
        min: u32,
        max: u32,
        lazy: bool,
        end: u32,
    },
    /// As many as there are, and back one by one.
    Many {
        one: One,
        min: u32,
        max: u32,
    },
    /// What stands behind it alone, up to an `Ends`, and then from there on.
    Alone {
        then: u32,
    },
    Look {
        behind: Option<(u32, u32)>,
        not: bool,
        then: u32,
    },
    Ends,
}

/// What is wrong with a pattern, and where.
#[derive(Clone, PartialEq, Eq, Debug)]
pub enum Wrong {
    Syntax {
        says: &'static str,
        at: i32,
    },
    /// Something that isn't here yet.
    Unmodelled(String),
}

const SYNTAX: &str = "Syntax error in regexp pattern";
const ESCAPE: &str = "Unrecognized backslash escape sequence in pattern";
const PROPERTY: &str = "Incorrect Unicode property";
const PARENTHESES: &str = "Incorrectly nested parentheses in regexp pattern";
const INTERVAL: &str = "Error in {min,max} interval";
const MAX_BELOW: &str = "In {min,max}, max is less than min";
const NO_GROUP: &str = "Back-reference to a non-existent capture group";
const FLAG: &str = "Invalid value for match mode flags";
const BEHIND: &str = "Look-behind pattern matches must have a bounded maximum length";
const BRACKET: &str = "Missing closing bracket in character class";
const RANGE: &str = "In a character range [x-y], x is greater than y";
const TOO_BIG: &str = "Decimal number is too large";

const NAME: &str = "U_REGEX_INVALID_CAPTURE_GROUP_NAME";
const ILLEGAL: &str = "U_ILLEGAL_ARGUMENT_ERROR";
const OPTION: &str = "Use of unimplemented feature";

/// All that a pattern may be wrong with.
pub const WRONGS: [&str; 15] = [
    ILLEGAL,
    OPTION,
    SYNTAX,
    ESCAPE,
    PROPERTY,
    PARENTHESES,
    INTERVAL,
    MAX_BELOW,
    NO_GROUP,
    FLAG,
    BEHIND,
    BRACKET,
    RANGE,
    TOO_BIG,
    NAME,
];

#[derive(Debug)]
pub struct Pattern {
    ops: Vec<Op>,
    registers: u32,
    pub groups: u32,
    names: Vec<(String, u32)>,
    /// Where a search tries it.
    starts: Starts,
    shortest: usize,
    characters: Arc<Characters>,
    words: Arc<Set>,
    joins: Arc<Set>,
}

struct Parser<'a> {
    text: Vec<u32>,
    at: usize,
    flags: u32,
    groups: u32,
    names: Vec<(String, u32)>,
    highest: u32,
    all: &'a Characters,
}

type Parsed<T> = Result<T, Wrong>;

fn is_white(c: u32) -> bool {
    matches!(c, 9..=13 | 32 | 0x85 | 0x200e | 0x200f | 0x2028 | 0x2029)
}

fn ends_line(c: u32, unix: bool) -> bool {
    if unix {
        c == 10
    } else {
        matches!(c, 10..=13 | 0x85 | 0x2028 | 0x2029)
    }
}

fn letter(c: char) -> u32 {
    c as u32
}

fn words(all: &Characters) -> Set {
    let kinds = 1 << 6 | 1 << 7 | 1 << 8 | 1 << kind::DIGIT | kind::CONNECTOR;
    Set::those(|c| all.is(c, crate::icu::ALPHABETIC) || all.is_of(c, kinds) || matches!(c, 0x200c | 0x200d))
}

impl Parser<'_> {
    fn wrong<T>(&self, says: &'static str) -> Parsed<T> {
        Err(Wrong::Syntax { says, at: self.at.min(self.text.len()) as i32 })
    }

    fn has(&self, flag: u32) -> bool {
        self.flags & flag != 0
    }

    /// Over what doesn't count: white space and comments, where they are allowed.
    fn skips(&mut self) {
        while self.has(flags::COMMENTS) {
            match self.text.get(self.at) {
                Some(c) if is_white(*c) => self.at += 1,
                Some(c) if *c == letter('#') => {
                    while self.text.get(self.at).is_some_and(|c| !ends_line(*c, false)) {
                        self.at += 1;
                    }
                }
                _ => break,
            }
        }
    }

    fn peek(&mut self) -> Option<char> {
        self.skips();
        self.text.get(self.at).map(|c| char::from_u32(*c).unwrap_or('\u{fffd}'))
    }

    fn next(&mut self) -> Option<u32> {
        self.skips();
        let c = self.text.get(self.at).copied();
        self.at += c.is_some() as usize;
        c
    }

    fn takes(&mut self, c: char) -> bool {
        let is = self.peek() == Some(c);
        self.at += is as usize;
        is
    }

    /// These, one behind the other.
    fn begins(&self, with: &str) -> bool {
        with.chars().enumerate().all(|(i, c)| self.text.get(self.at + i) == Some(&(c as u32)))
    }

    fn alternatives(&mut self) -> Parsed<Node> {
        let mut all = vec![self.sequence()?];
        while self.takes('|') {
            all.push(self.sequence()?);
        }
        Ok(if all.len() == 1 { all.remove(0) } else { Node::Any(all) })
    }

    fn sequence(&mut self) -> Parsed<Node> {
        let mut all: Vec<Node> = vec![];
        // Letters side by side are compared as one text: it counts for those that fold to several.
        fn adds(all: &mut Vec<Node>, node: Node) {
            match (all.last_mut(), node) {
                (Some(Node::Folded(before)), Node::Folded(more)) => before.extend(more),
                (_, node) => all.push(node),
            }
        }
        loop {
            match self.peek() {
                None | Some('|' | ')') => return Ok(Node::All(all)),
                // All to the end of the quotation, or of the pattern, as it stands.
                Some('\\') if self.begins("\\Q") => {
                    self.at += 2;
                    let mut last = None;
                    while self.at < self.text.len() && !self.begins("\\E") {
                        let c = self.literal(self.text[self.at]);
                        self.at += 1;
                        if let Some(before) = last.replace(c) {
                            adds(&mut all, before);
                        }
                    }
                    self.at = (self.at + 2).min(self.text.len());
                    if let Some(last) = last {
                        let last = self.repeated(last)?;
                        adds(&mut all, last);
                    }
                    continue;
                }
                _ => {}
            }
            // None: only flags for what follows.
            let is_escaped = self.peek() == Some('\\');
            match self.atom()? {
                None => {}
                // These can't be repeated.
                Some(atom @ Node::Look { .. }) => all.push(atom),
                Some(atom @ Node::Place(..)) if is_escaped => all.push(atom),
                Some(atom) => {
                    let atom = self.repeated(atom)?;
                    adds(&mut all, atom);
                }
            }
        }
    }

    fn literal(&self, c: u32) -> Node {
        match self.has(flags::IGNORES_CASE) {
            true => Node::Folded(self.all.folds(c)),
            false => Node::One(One::Char(c)),
        }
    }

    fn number(&mut self) -> Parsed<Option<u32>> {
        let mut n: Option<u32> = None;
        while let Some(d) = self.peek().and_then(|c| c.to_digit(10)) {
            self.at += 1;
            n = match n.unwrap_or(0).checked_mul(10).and_then(|n| n.checked_add(d)).filter(|n| *n <= i32::MAX as u32) {
                None => return self.wrong(TOO_BIG),
                n => n,
            };
        }
        Ok(n)
    }

    fn repeated(&mut self, mut of: Node) -> Parsed<Node> {
        let (min, max) = match self.peek() {
            Some('*') => (0, None),
            Some('+') => (1, None),
            Some('?') => (0, Some(1)),
            Some('{') => {
                self.at += 1;
                let Some(min) = self.number()? else {
                    self.at += 1;
                    return self.wrong(INTERVAL);
                };
                let max = if self.takes(',') { self.number()? } else { Some(min) };
                if !self.takes('}') {
                    self.at += 1;
                    return self.wrong(INTERVAL);
                }
                self.at -= 1;
                if max.is_some_and(|m| m < min) {
                    self.at += 1;
                    return self.wrong(MAX_BELOW);
                }
                if min.max(max.unwrap_or(0)) > 0xff_ffff {
                    self.at += 1;
                    return self.wrong(TOO_BIG);
                }
                (min, max)
            }
            _ => return Ok(of),
        };
        self.at += 1;
        let how = match self.peek() {
            Some('?') => How::Lazy,
            Some('+') => How::Possessive,
            _ => How::Greedy,
        };
        self.at += (how != How::Greedy) as usize;
        // One more behind it is none.
        if matches!(self.peek(), Some('*' | '+' | '?')) {
            self.at += 1;
            return self.wrong(SYNTAX);
        }
        of = Node::Repeat(Box::new(of), min, max, how);
        Ok(of)
    }

    fn group(&mut self, before: u32) -> Parsed<Node> {
        let of = self.alternatives()?;
        if !self.takes(')') {
            return self.wrong(PARENTHESES);
        }
        self.flags = before;
        Ok(of)
    }

    fn name(&mut self) -> Parsed<String> {
        let mut name = String::new();
        loop {
            match self.next().and_then(char::from_u32) {
                Some('>') if !name.is_empty() => return Ok(name),
                Some(c) if c.is_ascii_alphabetic() || c.is_ascii_digit() && !name.is_empty() => name.push(c),
                _ => return self.wrong(NAME),
            }
        }
    }

    fn captures(&mut self, before: u32) -> Parsed<Node> {
        self.groups += 1;
        let n = self.groups;
        Ok(Node::Group(n, Box::new(self.group(before)?)))
    }

    fn atom(&mut self) -> Parsed<Option<Node>> {
        let before = self.flags;
        let Some(c) = self.next() else { return self.wrong(SYNTAX) };
        let unix = self.has(flags::UNIX_LINES);
        Ok(Some(match char::from_u32(c).unwrap_or('\u{fffd}') {
            '(' if self.takes('?') => {
                let look = |behind, not, of| Node::Look { behind, not, of: Box::new(of) };
                let is_letter = |c: &u32| char::from_u32(*c).is_some_and(|c| c.is_ascii_alphabetic());
                match self.next().and_then(char::from_u32) {
                    Some(':') => self.group(before)?,
                    Some('>') => Node::Atomic(Box::new(self.group(before)?)),
                    Some('=') => look(false, false, self.group(before)?),
                    Some('!') => look(false, true, self.group(before)?),
                    Some('#') => {
                        while self.text.get(self.at).is_some_and(|c| *c != letter(')')) {
                            self.at += 1;
                        }
                        if self.at == self.text.len() {
                            return self.wrong(PARENTHESES);
                        }
                        self.at += 1;
                        return Ok(None);
                    }
                    Some('<') if self.begins("=") || self.begins("!") => {
                        let not = self.begins("!");
                        self.at += 1;
                        let of = self.group(before)?;
                        if of.length().1.is_none() {
                            return self.wrong(BEHIND);
                        }
                        look(true, not, of)
                    }
                    Some('<') if !self.text.get(self.at).is_some_and(is_letter) => {
                        self.at += 1;
                        return self.wrong(SYNTAX);
                    }
                    Some('<') => {
                        let name = self.name()?;
                        if self.names.iter().any(|n| n.0 == name) {
                            return self.wrong(NAME);
                        }
                        self.names.push((name, self.groups + 1));
                        self.captures(before)?
                    }
                    Some('i' | 's' | 'm' | 'w' | 'x' | 'd' | 'u' | '-') => {
                        self.at -= 1;
                        let mut on = true;
                        loop {
                            let flag = match self.text.get(self.at).copied().and_then(char::from_u32) {
                                Some('i') => flags::IGNORES_CASE,
                                Some('s') => flags::DOT_IS_ALL,
                                Some('m') => flags::LINES,
                                Some('x') => flags::COMMENTS,
                                Some('d') => flags::UNIX_LINES,
                                // Case is by Unicode always.
                                Some('u') => 0,
                                Some('w') => flags::WORDS,
                                Some('-') => {
                                    (on, self.at) = (false, self.at + 1);
                                    continue;
                                }
                                Some(')') => {
                                    self.at += 1;
                                    return Ok(None);
                                }
                                Some(':') => {
                                    self.at += 1;
                                    return self.group(before).map(Some);
                                }
                                _ => {
                                    self.at += 1;
                                    return self.wrong(FLAG);
                                }
                            };
                            self.at += 1;
                            self.flags = if on { self.flags | flag } else { self.flags & !flag };
                        }
                    }
                    Some('(') => return self.wrong(OPTION),
                    _ => return self.wrong(SYNTAX),
                }
            }
            '(' => self.captures(before)?,
            '[' => {
                let set = self.set()?;
                self.one_of(set)
            }
            '.' if self.has(flags::DOT_IS_ALL) => Node::Dot,
            '.' => Node::One(One::Of(Arc::new(Set::those(|c| !ends_line(c, unix))))),
            '^' if self.has(flags::LINES) => Node::Place(Place::LineBegins, unix),
            '^' => Node::Place(Place::Begin, unix),
            '$' if self.has(flags::LINES) => Node::Place(Place::LineEnds, unix),
            '$' => Node::Place(Place::End, unix),
            '\\' => return self.escaped().map(Some),
            '*' | '+' | '?' | '{' | '}' => return self.wrong(SYNTAX),
            _ => self.literal(c),
        }))
    }

    fn one_of(&self, set: Set) -> Node {
        let set = if self.has(flags::IGNORES_CASE) { set.in_any_case(self.all) } else { set };
        match set.0[..] {
            [(c, last)] if c == last => self.literal(c),
            _ => Node::One(One::Of(Arc::new(set))),
        }
    }

    fn escaped(&mut self) -> Parsed<Node> {
        let unix = self.has(flags::UNIX_LINES);
        let Some(c) = self.text.get(self.at).copied() else {
            return self.wrong(ESCAPE);
        };
        self.at += 1;
        let place = |p| Ok(Node::Place(p, unix));
        match char::from_u32(c).unwrap_or('\u{fffd}') {
            'A' => return place(Place::Begin),
            // Whatever ends a line, also where only LF should.
            'Z' => return Ok(Node::Place(Place::End, false)),
            'z' => return place(Place::LastEnd),
            'b' | 'B' if self.has(flags::WORDS) => {
                return Err(Wrong::Unmodelled("\\b with the flag w in a regular expression".into()));
            }
            'b' => return place(Place::Word),
            'B' => return place(Place::NoWord),
            'G' => return place(Place::Goes),
            'R' => return Ok(Node::NewLine),
            'X' => return Err(Wrong::Unmodelled("\\X in a regular expression".into())),
            'k' => {
                if self.next() != Some(letter('<')) {
                    return self.wrong(NAME);
                }
                let name = self.name()?;
                let Some((_, group)) = self.names.iter().find(|n| n.0 == name) else {
                    return self.wrong(NAME);
                };
                return Ok(Node::Same { group: *group, folds: self.has(flags::IGNORES_CASE) });
            }
            '1'..='9' => {
                let mut n = c - letter('0');
                while let Some(d) = self.text.get(self.at).filter(|c| (48..58).contains(*c)) {
                    if n * 10 + d - 48 > self.groups {
                        break;
                    }
                    n = n * 10 + d - 48;
                    self.at += 1;
                }
                self.highest = self.highest.max(n);
                return Ok(Node::Same { group: n, folds: self.has(flags::IGNORES_CASE) });
            }
            _ => {}
        }
        self.at -= 1;
        Ok(match self.either()? {
            Ok(c) => self.literal(c),
            Err(set) => Node::One(One::Of(Arc::new(set))),
        })
    }

    /// Behind a backslash, in a set or not: one character, or a set of them.
    fn either(&mut self) -> Parsed<Result<u32, Set>> {
        let Some(c) = self.text.get(self.at).copied() else {
            return self.wrong(ESCAPE);
        };
        self.at += 1;
        let all = self.all;
        let c_ = char::from_u32(c).unwrap_or('\u{fffd}');
        let set = match c_ {
            'd' | 'D' => Set::those(|c| all.kind(c) == kind::DIGIT),
            's' | 'S' => Set::those(|c| all.is(c, 0)),
            'w' | 'W' => words(all),
            'h' | 'H' => Set::those(|c| all.kind(c) == 12 || c == 9),
            'v' | 'V' => Set::of(vec![(10, 13), (0x85, 0x85), (0x2028, 0x2029)]),
            'p' | 'P' => return self.property(c_ == 'P').map(Err),
            _ => return self.character(c_).map(Ok),
        };
        Ok(Err(if c_.is_ascii_uppercase() { set.others() } else { set }))
    }

    /// So many digits at least and at most, to this radix.
    fn digits(&mut self, radix: u32, least: usize, most: usize) -> Parsed<u32> {
        let (mut n, mut count, from) = (0u32, 0, self.at);
        while count < most {
            let d = self.text.get(self.at).copied().and_then(char::from_u32).and_then(|c| c.to_digit(radix));
            let Some(d) = d else { break };
            (n, count, self.at) = (n.saturating_mul(radix).saturating_add(d), count + 1, self.at + 1);
        }
        if count < least || n > LAST {
            self.at = from;
            return self.wrong(ESCAPE);
        }
        Ok(n)
    }

    fn character(&mut self, c: char) -> Parsed<u32> {
        Ok(match c {
            'a' => 7,
            'e' => 27,
            'f' => 12,
            'n' => 10,
            'r' => 13,
            't' => 9,
            'c' => match self.text.get(self.at).copied() {
                Some(c) => {
                    self.at += 1;
                    c & 0x1f
                }
                None => letter('c'),
            },
            '0' => {
                if !self.text.get(self.at).is_some_and(|c| (48..56).contains(c)) {
                    self.at += 1;
                    return self.wrong(ESCAPE);
                }
                // A third digit that makes it too large isn't part of it.
                let mut n = 0;
                for _ in 0..3 {
                    match self.text.get(self.at) {
                        Some(c) if (48..56).contains(c) && 8 * n + (c & 7) <= 255 => n = 8 * n + (c & 7),
                        _ => break,
                    }
                    self.at += 1;
                }
                n
            }
            'x' if self.begins("{") => {
                let from = self.at;
                self.at += 1;
                let n = self.digits(16, 1, 6).unwrap_or(u32::MAX);
                if n > LAST || !self.begins("}") {
                    self.at = from;
                    return self.wrong(ESCAPE);
                }
                self.at += 1;
                n
            }
            'x' => self.digits(16, 1, 2)?,
            'u' => {
                let high = self.digits(16, 4, 4)?;
                if (0xd800..0xdc00).contains(&high) && self.begins("\\u") {
                    let back = self.at;
                    self.at += 2;
                    let low = self.digits(16, 4, 4)?;
                    if (0xdc00..0xe000).contains(&low) {
                        return Ok(0x1_0000 + ((high - 0xd800) << 10) + (low - 0xdc00));
                    }
                    self.at = back;
                }
                high
            }
            'U' => self.digits(16, 8, 8)?,
            'N' => return Err(Wrong::Unmodelled("\\N{..} in a regular expression".into())),
            c if c.is_ascii_alphabetic() => return self.wrong(ESCAPE),
            _ => self.text[self.at - 1],
        })
    }

    /// Behind `\p` or `\P`.
    fn property(&mut self, not: bool) -> Parsed<Set> {
        let mut name = String::new();
        if self.begins("{") {
            loop {
                self.at += 1;
                match self.text.get(self.at).copied().and_then(char::from_u32) {
                    Some('}') => break,
                    Some(c) => name.push(c),
                    None => return self.wrong(PROPERTY),
                }
            }
            self.at += 1;
        } else {
            self.at += 1;
            return self.wrong(PROPERTY);
        }
        let Some(set) = self.named(&name)? else {
            return self.wrong(PROPERTY);
        };
        let set = if self.has(flags::IGNORES_CASE) { set.in_any_case(self.all) } else { set };
        Ok(if not { set.others() } else { set })
    }

    fn named(&self, name: &str) -> Parsed<Option<Set>> {
        let all = self.all;
        if let Some(of) = name.strip_prefix("java") {
            let kinds = |k: u32| Some(Set::those(|c| all.is_of(c, k)));
            let word = kind::LETTERS | kind::LETTER_NUMBER;
            let set = match of {
                "Defined" => kinds(!1),
                "Digit" => kinds(1 << kind::DIGIT),
                "Letter" => kinds(kind::LETTERS),
                "LetterOrDigit" => kinds(kind::LETTERS | 1 << kind::DIGIT),
                "LowerCase" => kinds(1 << kind::LOWER),
                "UpperCase" => kinds(1 << kind::UPPER),
                "TitleCase" => kinds(1 << kind::TITLE),
                "SpaceChar" => kinds(kind::SPACES),
                "ISOControl" => Some(Set::of(vec![(0, 0x1f), (0x7f, 0x9f)])),
                "Mirrored" => Some(Set::those(|c| all.is_mirrored(c))),
                "UnicodeIdentifierStart" => kinds(word),
                "Whitespace" => Some(Set::those(|c| {
                    all.is_of(c, kind::SPACES) && !matches!(c, 0xa0 | 0x2007 | 0x202f)
                        || matches!(c, 9..=13 | 0x1c..=0x1f)
                })),
                "JavaIdentifierStart" => kinds(word | 1 << 25 | kind::CONNECTOR),
                _ => return Ok(None),
            };
            return Ok(set);
        }
        let unmodelled = || Err(Wrong::Unmodelled(format!("\\p{{{name}}} in a regular expression")));
        if let Some((of, value)) = name.split_once('=') {
            let value = plain(value);
            return match &*plain(of) {
                "gc" | "generalcategory" => Ok(self.category(&value)),
                "sc" | "script" => Ok(self.script(&value)),
                "blk" | "block" => Ok(self.block(&value)),
                of if all.property(of).is_some() => unmodelled(),
                _ => Ok(None),
            };
        }
        for (i, of) in [Some(name), name.strip_prefix("Is")].into_iter().flatten().enumerate() {
            let of = plain(of);
            if let Some(set) = self.category(&of).or_else(|| self.script(&of)).or_else(|| self.binary(&of)) {
                return Ok(Some(set));
            }
            if all.property(&of).is_some() {
                return unmodelled();
            }
            if i == 1 {
                return Err(Wrong::Syntax { says: ILLEGAL, at: -1 });
            }
        }
        if plain(name) == "word" {
            return Ok(Some(words(all)));
        }
        if name == "all" {
            return Ok(Some(Set(vec![(0, LAST)])));
        }
        if let Some(of) = name.strip_prefix("In") {
            let of = plain(of);
            return Ok(self.block(if of == "greek" { "greekandcoptic" } else { &of }));
        }
        Ok(None)
    }

    fn category(&self, name: &str) -> Option<Set> {
        let kinds = self.all.value(crate::icu::KINDS, name)?;
        Some(Set::those(|c| self.all.is_of(c, kinds)))
    }

    fn block(&self, name: &str) -> Option<Set> {
        let block = self.all.value(crate::icu::BLOCK, name)?;
        Some(Set::those(|c| self.all.block(c) == block))
    }

    fn script(&self, name: &str) -> Option<Set> {
        let script = self.all.value(crate::icu::SCRIPT, name)?;
        Some(Set::those(|c| self.all.script(c) == Some(script)))
    }

    fn binary(&self, name: &str) -> Option<Set> {
        let all = self.all;
        let kinds = |k: u32| Some(Set::those(|c| all.is_of(c, k)));
        match name {
            "any" => return Some(Set(vec![(0, LAST)])),
            "ascii" => return Some(Set(vec![(0, 127)])),
            "assigned" => return kinds(!1),
            "lower" | "lowercase" => return Some(Set::those(|c| all.is_lower(c))),
            "upper" | "uppercase" => return Some(Set::those(|c| all.is_upper(c))),
            "alnum" => return Some(Set::those(|c| all.is(c, crate::icu::ALPHABETIC) || all.kind(c) == kind::DIGIT)),
            "blank" => return Some(Set::those(|c| all.kind(c) == 12 || c == 9)),
            "xdigit" => {
                return Some(Set::those(|c| all.kind(c) == kind::DIGIT || all.digit(c, 16).is_some_and(|d| d > 9)))
            }
            // Neither white space nor a control, a surrogate or unassigned; and with the spaces.
            "graph" => {
                return Some(Set::those(|c| !all.is_of(c, 1 | 1 << 15 | 1 << 18 | kind::SPACES) && !all.is(c, 0)))
            }
            "print" => return Some(Set::those(|c| !all.is_of(c, 1 | 1 << 15 | 1 << 18 | 0b11 << 13))),
            _ => {}
        }
        let place = BINARY.iter().position(|b| b.split(' ').any(|b| b == name))?;
        Some(Set::those(|c| all.is(c, place as u32)))
    }

    /// As `\p`, but behind a bracket, as `:name:]`. None: it isn't that.
    fn named_in_colons(&mut self) -> Parsed<Option<Set>> {
        let end = (self.at + 1..self.text.len().saturating_sub(1)).find(|i| self.text[*i..*i + 2] == [58, 93]);
        let Some(end) = end.filter(|_| self.begins(":")) else { return Ok(None) };
        let name: String = self.text[self.at + 1..end].iter().filter_map(|c| char::from_u32(*c)).collect();
        let (name, not) = name.strip_prefix('^').map_or((&*name, false), |n| (n, true));
        self.at = end + 2;
        let Some(set) = self.named(name)? else { return self.wrong(PROPERTY) };
        Ok(Some(if not { set.others() } else { set }))
    }

    /// Behind the opening bracket.
    fn set(&mut self) -> Parsed<Set> {
        if let Some(set) = self.named_in_colons()? {
            return Ok(set);
        }
        let not = self.takes('^');
        // What is together so far, and what is to be done with it and what comes: `&&` and `--` bind less than the rest.
        let (mut whole, mut low): (Option<Set>, char) = (None, ' ');
        let (mut now, mut high, mut first) = (Set::default(), ' ', true);
        fn joins(a: Set, b: &Set, by: char) -> Set {
            match by {
                '&' => a.only(b),
                '-' => a.without(b),
                _ => a.with(b),
            }
        }
        let mut after_set = false;
        loop {
            self.skips();
            if self.at >= self.text.len() {
                return self.wrong(BRACKET);
            }
            if self.begins("]") && !first {
                self.at += 1;
                break;
            }
            let was_first = std::mem::take(&mut first);
            if was_first && (self.begins("&&") || self.begins("--")) {
                self.at += 2;
                return self.wrong(SYNTAX);
            }
            if !was_first && (self.begins("&&") || self.begins("--")) {
                let by = if self.begins("&&") { '&' } else { '-' };
                self.at += 2;
                if self.begins("]") {
                    self.at += 1;
                    return self.wrong(SYNTAX);
                }
                let done = std::mem::take(&mut now);
                whole = Some(match whole {
                    Some(w) => joins(w, &done, low),
                    None => done,
                });
                (low, high, after_set) = (by, ' ', false);
                continue;
            }
            if after_set && (self.begins("-[") || self.begins("&[")) {
                high = if self.begins("-") { '-' } else { '&' };
                self.at += 1;
            }
            let mut item = None;
            let c = self.next().expect("there is more");
            if c == letter('[') {
                item = Some(self.set()?);
            }
            let mut from = c;
            if c == letter('\\') && item.is_none() {
                if self.at == self.text.len() {
                    return self.wrong(BRACKET);
                }
                if self.begins("Q") {
                    self.at += 1;
                    let mut quoted = vec![];
                    while self.at < self.text.len() && !self.begins("\\E") {
                        quoted.push((self.text[self.at], self.text[self.at]));
                        self.at += 1;
                    }
                    self.at = (self.at + 2).min(self.text.len());
                    item = Some(Set::of(quoted));
                } else {
                    match self.either()? {
                        Ok(c) => from = c,
                        Err(set) => item = Some(set),
                    }
                }
            }
            after_set = item.is_some();
            let item = match item {
                Some(i) => i,
                // A range, unless the dash is the last, or one of two.
                None if self.begins("-") && !self.begins("-]") && !self.begins("--") && !self.begins("-[") => {
                    self.at += 1;
                    let to = self.next();
                    let to = match to {
                        None => return self.wrong(RANGE),
                        Some(c) if c == letter('\\') => match self.either()? {
                            Ok(c) => c,
                            Err(_) => return self.wrong(SYNTAX),
                        },
                        Some(c) => c,
                    };
                    if to < from {
                        return self.wrong(RANGE);
                    }
                    Set(vec![(from, to)])
                }
                None => Set(vec![(from, from)]),
            };
            now = joins(now, &item, high);
            high = ' ';
        }
        let set = match whole {
            Some(w) => joins(w, &now, low),
            None => now,
        };
        if !not {
            return Ok(set);
        }
        let set = if self.has(flags::IGNORES_CASE) { set.in_any_case(self.all) } else { set };
        Ok(set.others())
    }
}

/// Names of what a character is or isn't, by its place.
const BINARY: [&str; 31] = [
    "whitespace wspace space",
    "dash",
    "hyphen",
    "quotationmark qmark",
    "terminalpunctuation term",
    "math",
    "hexdigit hex",
    "asciihexdigit ahex",
    "alphabetic alpha",
    "ideographic ideo",
    "diacritic dia",
    "extender ext",
    "noncharactercodepoint nchar",
    "graphemeextend grext",
    "graphemelink grlink",
    "idsbinaryoperator idsb",
    "idstrinaryoperator idst",
    "radical",
    "unifiedideograph uideo",
    "defaultignorablecodepoint di",
    "deprecated dep",
    "logicalorderexception loe",
    "xidstart xids",
    "xidcontinue xidc",
    "idstart ids",
    "idcontinue idc",
    "graphemebase grbase",
    "sentenceterminal sterm",
    "variationselector vs",
    "patternsyntax patsyn",
    "patternwhitespace patws",
];

impl Node {
    /// The place that it begins with, if nothing can stand ahead of that.
    fn begins_at(&self) -> Option<(Place, bool)> {
        match self {
            Node::Place(p @ (Place::Begin | Place::LineBegins), unix) => Some((*p, *unix)),
            Node::All(all) => all.iter().find(|n| !matches!(n, Node::Look { .. }))?.begins_at(),
            Node::Group(_, of) | Node::Atomic(of) => of.begins_at(),
            _ => None,
        }
    }

    /// Adds what its first character may be, and says whether it can be empty. None: any character.
    fn begins_with(&self, all: &mut Vec<One>) -> Option<bool> {
        Some(match self {
            Node::One(one) => {
                all.push(one.clone());
                false
            }
            Node::Folded(of) => {
                all.push(One::Begins(of[0]));
                false
            }
            Node::NewLine => {
                all.push(One::Of(Arc::new(Set::of(vec![(10, 13), (0x85, 0x85), (0x2028, 0x2029)]))));
                false
            }
            Node::Dot | Node::Same { .. } => return None,
            Node::Place(..) | Node::Look { .. } => true,
            Node::All(nodes) => {
                for n in nodes {
                    if !n.begins_with(all)? {
                        return Some(false);
                    }
                }
                true
            }
            Node::Any(nodes) => {
                let mut empty = false;
                for n in nodes {
                    empty |= n.begins_with(all)?;
                }
                empty
            }
            Node::Group(_, of) | Node::Atomic(of) => of.begins_with(all)?,
            Node::Repeat(of, min, ..) => of.begins_with(all)? || *min == 0,
        })
    }

    /// How many units of text it takes at least and, if there is an end to it, at most.
    fn length(&self) -> (u32, Option<u32>) {
        let plus = |a: Option<u32>, b: Option<u32>| a.zip(b).and_then(|(a, b)| a.checked_add(b));
        match self {
            Node::One(One::Char(c)) => (1 + (*c > 0xffff) as u32, Some(1 + (*c > 0xffff) as u32)),
            Node::Folded(of) => (of.len().div_ceil(3) as u32, Some(2 * of.len() as u32)),
            Node::One(_) | Node::Dot => (1, Some(2)),
            Node::NewLine => (1, Some(2)),
            Node::Place(..) | Node::Look { .. } => (0, Some(0)),
            Node::All(all) => all.iter().map(Node::length).fold((0, Some(0)), |a, b| (a.0 + b.0, plus(a.1, b.1))),
            Node::Any(all) => {
                let each = all.iter().map(Node::length);
                each.reduce(|a, b| (a.0.min(b.0), a.1.zip(b.1).map(|(a, b)| a.max(b)))).expect("one at least")
            }
            Node::Group(_, of) | Node::Atomic(of) => of.length(),
            Node::Repeat(of, min, max, _) => {
                let (least, most) = of.length();
                let most = if most == Some(0) { Some(0) } else { most.zip(*max).and_then(|(a, b)| a.checked_mul(b)) };
                (least.saturating_mul(*min), most)
            }
            Node::Same { .. } => (0, None),
        }
    }
}

struct Compiler {
    ops: Vec<Op>,
    registers: u32,
}

impl Compiler {
    fn register(&mut self) -> u32 {
        self.registers += 1;
        self.registers - 1
    }

    fn here(&self) -> u32 {
        self.ops.len() as u32
    }

    fn add(&mut self, node: &Node) -> Parsed<()> {
        match node {
            Node::One(one) => self.ops.push(Op::One(one.clone())),
            Node::Folded(of) => self.ops.push(match of[..] {
                [c] => Op::One(One::Folded(c)),
                _ => Op::Folded(of.clone()),
            }),
            Node::Dot => self.ops.push(Op::Dot),
            Node::NewLine => self.ops.push(Op::NewLine),
            Node::Place(p, unix) => self.ops.push(Op::Place(*p, *unix)),
            Node::Same { group, folds } => self.ops.push(Op::Same { group: *group, folds: *folds }),
            Node::All(all) => all.iter().try_for_each(|n| self.add(n))?,
            Node::Any(all) => {
                let mut jumps = vec![];
                for (i, n) in all.iter().enumerate() {
                    let at = self.ops.len();
                    if i + 1 < all.len() {
                        self.ops.push(Op::Ends);
                    }
                    self.add(n)?;
                    if i + 1 < all.len() {
                        jumps.push(self.ops.len());
                        self.ops.push(Op::Ends);
                        self.ops[at] = Op::Split(at as u32 + 1, self.here());
                    }
                }
                for j in jumps {
                    self.ops[j] = Op::Jump(self.here());
                }
            }
            Node::Group(group, of) => {
                let mark = self.register();
                self.ops.push(Op::Mark(mark));
                self.add(of)?;
                self.ops.push(Op::Closes { group: *group, mark });
            }
            Node::Atomic(of) => self.alone(of, |then| Op::Alone { then })?,
            Node::Look { behind, not, of } => {
                let length = match (behind, of.length()) {
                    (false, _) => None,
                    (true, (least, Some(most))) => Some((least, most)),
                    (true, (_, None)) => return Err(Wrong::Syntax { says: BEHIND, at: -1 }),
                };
                self.alone(of, |then| Op::Look { behind: length, not: *not, then })?;
            }
            Node::Repeat(of, min, max, How::Possessive) => {
                let same = Node::Repeat(of.clone(), *min, *max, How::Greedy);
                self.alone(&same, |then| Op::Alone { then })?;
            }
            Node::Repeat(of, min, max, how) => match (&**of, how) {
                (Node::Folded(one), How::Greedy) if one.len() == 1 => {
                    self.ops.push(Op::Many { one: One::Folded(one[0]), min: *min, max: max.unwrap_or(u32::MAX) });
                }
                (Node::One(one), How::Greedy) => {
                    self.ops.push(Op::Many { one: one.clone(), min: *min, max: max.unwrap_or(u32::MAX) });
                }
                _ => {
                    let (count, mark) = (self.register(), self.register());
                    self.ops.push(Op::Zero(count));
                    let head = self.ops.len();
                    self.ops.push(Op::Ends);
                    self.add(of)?;
                    self.ops.push(Op::Jump(head as u32));
                    let (min, max, lazy, end) = (*min, max.unwrap_or(u32::MAX), *how == How::Lazy, self.here());
                    self.ops[head] = Op::Loop { count, mark, min, max, lazy, end };
                }
            },
        }
        Ok(())
    }

    fn alone(&mut self, of: &Node, op: impl FnOnce(u32) -> Op) -> Parsed<()> {
        let at = self.ops.len();
        self.ops.push(Op::Ends);
        self.add(of)?;
        self.ops.push(Op::Ends);
        self.ops[at] = op(self.here());
        Ok(())
    }
}

/// The characters of text in units of 16 bits; one of a pair without the other stays as it is.
fn characters(text: &[u16]) -> Vec<u32> {
    let all = char::decode_utf16(text.iter().copied());
    all.map(|c| c.map_or_else(|e| e.unpaired_surrogate() as u32, |c| c as u32)).collect()
}

impl Pattern {
    pub fn new(text: &[u16], flags: u32, all: &Arc<Characters>) -> Result<Self, Wrong> {
        let mut parser = Parser { text: characters(text), at: 0, flags, groups: 0, names: vec![], highest: 0, all };
        let node = parser.alternatives()?;
        if parser.at < parser.text.len() {
            parser.at += 1;
            return parser.wrong(PARENTHESES);
        }
        if parser.highest > parser.groups {
            return parser.wrong(NO_GROUP);
        }
        let mut compiler = Compiler { ops: vec![], registers: 2 * (parser.groups + 1) };
        compiler.add(&node)?;
        compiler.ops.push(Op::Ends);
        let joins = |c: u32| all.is(c, 13) || all.kind(c) == kind::FORMAT;
        let asks_words = compiler.ops.iter().any(|o| matches!(o, Op::Place(Place::Word | Place::NoWord, _)));
        let of = |set: Set| Arc::new(set);
        Ok(Pattern {
            registers: compiler.registers,
            ops: compiler.ops,
            groups: parser.groups,
            names: parser.names,
            starts: Starts::of(&node),
            shortest: node.length().0 as usize,
            characters: all.clone(),
            words: of(if asks_words { words(all) } else { Set::default() }),
            joins: of(if asks_words { Set::those(joins) } else { Set::default() }),
        })
    }

    pub fn named(&self, name: &str) -> Option<u32> {
        self.names.iter().find(|n| n.0 == name).map(|n| n.1)
    }
}

/// A search in one text. What it found stays, as the next goes on from there.
#[derive(Clone, Default, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Matcher {
    pub text: Arc<Vec<u16>>,
    /// The part of the text that is looked at, and whether its ends count as those of the text, for `^` and `$`, and for
    /// what looks ahead or behind.
    pub from: usize,
    pub to: usize,
    pub anchors: bool,
    pub sees_all: bool,
    found: bool,
    last: Option<(usize, usize)>,
    pub hit_end: bool,
    pub needs_end: bool,
    /// Begin and end of each group, or -1.
    pub groups: Vec<i32>,
}

enum Back {
    Branch {
        to: u32,
        at: usize,
    },
    /// One less than that many, each again by one character.
    Fewer {
        to: u32,
        least: usize,
        at: usize,
    },
    Register {
        of: u32,
        was: i64,
    },
}

struct Run<'a> {
    of: &'a Pattern,
    text: &'a [u16],
    limit: usize,
    anchors: (usize, usize),
    looks: (usize, usize),
    last_end: usize,
    to_end: bool,
    registers: Vec<i64>,
    back: Vec<Back>,
    hit_end: bool,
    needs_end: bool,
}

/// More than that to go back to: ICU gives up too.
const MOST: usize = 4_000_000;

impl Run<'_> {
    /// The character that begins here, and where the next does.
    fn at(&mut self, at: usize) -> Option<(u32, usize)> {
        if at >= self.limit {
            self.hit_end = true;
            return None;
        }
        Some(self.peek(at, self.limit))
    }

    fn peek(&self, at: usize, limit: usize) -> (u32, usize) {
        let a = self.text[at] as u32;
        if a & 0xfc00 == 0xd800 && at + 1 < limit {
            let b = self.text[at + 1] as u32;
            if b & 0xfc00 == 0xdc00 {
                return (0x1_0000 + ((a - 0xd800) << 10) + (b - 0xdc00), at + 2);
            }
        }
        (a, at + 1)
    }

    fn before(&self, at: usize, from: usize) -> Option<(u32, usize)> {
        if at <= from {
            return None;
        }
        let b = self.text[at - 1] as u32;
        if b & 0xfc00 == 0xdc00 && at - 1 > from && self.text[at - 2] & 0xfc00 == 0xd800 {
            return Some((self.peek(at - 2, at).0, at - 2));
        }
        Some((b, at - 1))
    }

    fn is(&self, one: &One, c: u32) -> bool {
        match one {
            One::Char(x) => c == *x,
            One::Folded(x) => c == *x || self.of.characters.folded(c) == *x,
            One::Begins(x) => c == *x || self.of.characters.folds(c)[0] == *x,
            One::Of(set) => set.has(c),
        }
    }

    fn sets(&mut self, register: u32, value: i64) {
        let was = std::mem::replace(&mut self.registers[register as usize], value);
        if was != value {
            self.back.push(Back::Register { of: register, was });
        }
    }

    fn is_word_edge(&mut self, at: usize) -> bool {
        let (from, to) = self.looks;
        let is = match at < to {
            // It asks for no end, though more text might change it.
            true => {
                let c = self.peek(at, to).0;
                if self.of.joins.has(c) {
                    return false;
                }
                self.of.words.has(c)
            }
            false => {
                self.hit_end = true;
                false
            }
        };
        let (mut at, mut was) = (at, false);
        while let Some((c, before)) = self.before(at, from) {
            at = before;
            if !self.of.joins.has(c) {
                was = self.of.words.has(c);
                break;
            }
        }
        is != was
    }

    fn is_place(&mut self, place: Place, unix: bool, at: usize) -> bool {
        let (from, to) = self.anchors;
        let unit = |t: &[u16], i: usize| t[i] as u32;
        let t = self.text;
        let in_pair = at > from && at < to && !unix && unit(t, at) == 10 && unit(t, at - 1) == 13;
        match place {
            Place::Begin => at == from,
            Place::LineBegins => at == from || at > from && (at < to || unix) && ends_line(unit(t, at - 1), unix),
            Place::LastEnd | Place::End | Place::LineEnds if at >= to => {
                (self.hit_end, self.needs_end) = (true, true);
                true
            }
            Place::LastEnd => false,
            Place::LineEnds => ends_line(unit(t, at), unix) && !in_pair,
            Place::End => {
                let rest = to - at;
                let ends = rest == 1 && ends_line(unit(t, at), unix) && !in_pair
                    || rest == 2 && !unix && unit(t, at) == 13 && unit(t, at + 1) == 10;
                if ends {
                    (self.hit_end, self.needs_end) = (true, true);
                }
                ends
            }
            Place::Word => self.is_word_edge(at),
            Place::NoWord => !self.is_word_edge(at),
            Place::Goes => at == self.last_end,
        }
    }

    /// From there to the next `Ends` that isn't another's. What it went by stays only for the registers.
    fn run(&mut self, pc: u32, at: usize, must_end: Option<usize>) -> Result<Option<usize>, Wrong> {
        let base = self.back.len();
        let (mut pc, mut at) = (pc, at);
        loop {
            let ops = &self.of.ops;
            let goes = match &ops[pc as usize] {
                // That of no character fails without a look at the text.
                Op::One(One::Of(set)) if set.0.is_empty() => false,
                Op::One(one) => match self.at(at) {
                    Some((c, next)) if self.is(one, c) => {
                        at = next;
                        true
                    }
                    _ => false,
                },
                Op::Folded(all) => {
                    let (mut left, mut same) = (&all[..], true);
                    while same && !left.is_empty() {
                        same = match self.at(at) {
                            Some((c, next)) => {
                                at = next;
                                let rest = left.strip_prefix(&self.of.characters.folds(c)[..]);
                                left = rest.unwrap_or(left);
                                rest.is_some()
                            }
                            None => false,
                        };
                    }
                    same
                }
                Op::Dot => match self.at(at) {
                    Some((c, next)) => {
                        at = next + (c == 13 && next < self.limit && self.text[next] == 10) as usize;
                        true
                    }
                    None => false,
                },
                Op::NewLine => match self.at(at) {
                    Some((c, next)) if ends_line(c, false) => {
                        at = next + (c == 13 && next < self.limit && self.text[next] == 10) as usize;
                        true
                    }
                    _ => false,
                },
                Op::Place(p, unix) => {
                    let (p, unix) = (*p, *unix);
                    self.is_place(p, unix, at)
                }
                Op::Same { group, folds } => {
                    let g = 2 * *group as usize;
                    let (from, to) = (self.registers[g], self.registers[g + 1]);
                    let (mut i, mut same, folds) = (from as usize, from >= 0, *folds);
                    while same && i < to as usize {
                        let (want, next) = self.peek(i, to as usize);
                        i = next;
                        same = match self.at(at) {
                            Some((c, next)) => {
                                at = next;
                                let all = &self.of.characters;
                                c == want || folds && all.folded(c) == all.folded(want)
                            }
                            None => false,
                        };
                    }
                    same
                }
                Op::Split(first, second) => {
                    self.back.push(Back::Branch { to: *second, at });
                    pc = *first;
                    continue;
                }
                Op::Jump(to) => {
                    pc = *to;
                    continue;
                }
                Op::Mark(r) => {
                    self.sets(*r, at as i64);
                    true
                }
                Op::Zero(r) => {
                    self.sets(*r, 0);
                    true
                }
                Op::Closes { group, mark } => {
                    let (g, from) = (2 * *group, self.registers[*mark as usize]);
                    self.sets(g, from);
                    self.sets(g + 1, at as i64);
                    true
                }
                &Op::Loop { count, mark, min, max, lazy, end } => {
                    let n = self.registers[count as usize] as u32;
                    let stays = n > min && self.registers[mark as usize] == at as i64;
                    if stays && lazy && min < 2 && max == u32::MAX {
                        let what = "a lazy loop of a regular expression whose part found nothing new";
                        return Err(Wrong::Unmodelled(what.into()));
                    }
                    if stays || n >= max {
                        pc = end;
                        continue;
                    }
                    if n >= min && lazy {
                        // Once more only if what follows fails: then it comes here with the mark of that.
                        self.back.push(Back::Branch { to: pc | AGAIN, at });
                        pc = end;
                        continue;
                    }
                    if n >= min {
                        self.back.push(Back::Branch { to: end, at });
                    }
                    self.sets(count, n as i64 + 1);
                    self.sets(mark, at as i64);
                    true
                }
                Op::Many { one, min, max } => {
                    let (mut n, mut least, from) = (0, at, at);
                    while n < *max {
                        match self.at(at) {
                            Some((c, next)) if self.is(one, c) => at = next,
                            _ => break,
                        }
                        n += 1;
                        if n == *min {
                            least = at;
                        }
                    }
                    if n > *min {
                        self.back.push(Back::Fewer { to: pc + 1, least: if *min == 0 { from } else { least }, at });
                    }
                    n >= *min
                }
                Op::Alone { then } => {
                    let then = *then;
                    match self.run(pc + 1, at, None)? {
                        Some(end) => {
                            (pc, at) = (then, end);
                            continue;
                        }
                        None => false,
                    }
                }
                Op::Look { behind, not, then } => {
                    let (behind, not, then) = (*behind, *not, *then);
                    let before = self.back.len();
                    let limit = self.limit;
                    let found = match behind {
                        None => {
                            self.limit = self.looks.1;
                            self.run(pc + 1, at, None)?
                        }
                        Some((least, most)) => {
                            self.limit = at;
                            let mut found = None;
                            for n in least as usize..=most as usize {
                                let Some(from) = at.checked_sub(n).filter(|f| *f >= self.looks.0) else { break };
                                // Not between the two of a pair.
                                let low = from < at && self.text[from] & 0xfc00 == 0xdc00;
                                if low && from > self.looks.0 && self.text[from - 1] & 0xfc00 == 0xd800 {
                                    continue;
                                }
                                found = self.run(pc + 1, from, Some(at))?;
                                if found.is_some() {
                                    break;
                                }
                            }
                            found
                        }
                    };
                    self.limit = limit;
                    if not && found.is_some() {
                        self.undoes(before);
                    }
                    if found.is_some() != not {
                        pc = then;
                        continue;
                    }
                    false
                }
                Op::Ends => {
                    let is_last = pc as usize + 1 == self.of.ops.len();
                    let well = must_end.is_none_or(|e| e == at) && !(is_last && self.to_end && at != self.limit);
                    if well {
                        let kept: Vec<Back> =
                            self.back.drain(base..).filter(|b| matches!(b, Back::Register { .. })).collect();
                        self.back.extend(kept);
                        return Ok(Some(at));
                    }
                    false
                }
            };
            if goes {
                pc += 1;
                continue;
            }
            if self.back.len() > MOST {
                return Err(Wrong::Unmodelled("a regular expression that goes back to millions of places".into()));
            }
            loop {
                if self.back.len() == base {
                    return Ok(None);
                }
                match self.back.pop().expect("more than the first") {
                    Back::Register { of, was } => self.registers[of as usize] = was,
                    Back::Branch { to, at: there } if to & AGAIN != 0 => {
                        let to = to & !AGAIN;
                        let Op::Loop { count, mark, .. } = self.of.ops[to as usize] else { unreachable!("a loop's") };
                        let n = self.registers[count as usize];
                        self.sets(count, n + 1);
                        self.sets(mark, there as i64);
                        (pc, at) = (to + 1, there);
                        break;
                    }
                    Back::Branch { to, at: there } => {
                        (pc, at) = (to, there);
                        break;
                    }
                    Back::Fewer { to, least, at: there } => {
                        let (_, there) = self.before(there, least).expect("one more than the least");
                        if there > least {
                            self.back.push(Back::Fewer { to, least, at: there });
                        }
                        (pc, at) = (to, there);
                        break;
                    }
                }
            }
        }
    }

    fn undoes(&mut self, to: usize) {
        while self.back.len() > to {
            if let Some(Back::Register { of, was }) = self.back.pop() {
                self.registers[of as usize] = was;
            }
        }
    }
}

/// To the head of a lazy loop, for one more.
const AGAIN: u32 = 1 << 31;

impl Matcher {
    /// One without a text, whose ends count as such.
    pub fn new() -> Self {
        Matcher { anchors: true, ..Default::default() }
    }

    pub fn set(&mut self, text: Vec<u16>, from: usize, to: usize) {
        *self = Matcher {
            text: Arc::new(text),
            from,
            to,
            anchors: self.anchors,
            sees_all: self.sees_all,
            ..Default::default()
        };
    }

    fn tries(
        &mut self,
        of: &Pattern,
        starts: std::ops::RangeInclusive<usize>,
        to_end: bool,
        finds: bool,
    ) -> Result<bool, Wrong> {
        let text = self.text.clone();
        let whole = (0, text.len());
        let mut run = Run {
            of,
            text: &text,
            limit: self.to,
            anchors: if self.anchors { (self.from, self.to) } else { whole },
            looks: if self.sees_all { whole } else { (self.from, self.to) },
            last_end: self.last.map_or(self.from, |l| l.1),
            to_end,
            registers: vec![-1; of.registers as usize],
            back: vec![],
            hit_end: false,
            needs_end: false,
        };
        let (mut found, mut at) = (None, *starts.start());
        loop {
            if finds && at + of.shortest > *starts.end() {
                run.hit_end = true;
                break;
            }
            let tries = !finds
                || match &of.starts {
                    Starts::Anywhere => true,
                    Starts::First if at > run.anchors.0 => {
                        // As it was: the text isn't looked at.
                        run.hit_end |= self.hit_end;
                        break;
                    }
                    Starts::First => true,
                    Starts::Lines(unix) => {
                        let begins = at == run.anchors.0 || ends_line(text[at - 1] as u32, *unix);
                        // A CR and its LF end one line.
                        at += (begins && at > 0 && !unix && at < self.to && text[at - 1] == 13 && text[at] == 10)
                            as usize;
                        begins
                    }
                    Starts::With(all) => {
                        at < self.to && {
                            let c = run.peek(at, self.to).0;
                            all.iter().any(|one| run.is(one, c))
                        }
                    }
                };
            if tries {
                if let Some(to) = run.run(0, at, None)? {
                    found = Some((at, to));
                    break;
                }
                run.back.clear();
                run.registers.fill(-1);
            }
            if !finds || matches!(of.starts, Starts::First) {
                break;
            }
            // Over both of a pair.
            at = if at < self.to { run.peek(at, self.to).1 } else { at + 1 };
        }
        (self.hit_end, self.needs_end) = (run.hit_end, run.needs_end && found.is_some());
        self.found = found.is_some();
        if let Some((from, to)) = found {
            self.last = Some((from, to));
            self.groups = run.registers[..2 * (of.groups as usize + 1)].iter().map(|r| *r as i32).collect();
            (self.groups[0], self.groups[1]) = (from as i32, to as i32);
        }
        Ok(self.found)
    }

    fn forgets(&mut self) {
        (self.found, self.last, self.hit_end, self.needs_end) = (false, None, false, false);
    }

    /// The whole part, or its begin.
    pub fn matches(&mut self, of: &Pattern, whole: bool) -> Result<bool, Wrong> {
        self.forgets();
        self.tries(of, self.from..=self.from, whole, false)
    }

    pub fn find(&mut self, of: &Pattern) -> Result<bool, Wrong> {
        let from = match self.last {
            None => self.from,
            Some(_) if !self.found => {
                self.hit_end = true;
                return Ok(false);
            }
            Some((from, to)) if from == to => {
                if to >= self.to {
                    (self.found, self.hit_end) = (false, true);
                    return Ok(false);
                }
                let pair = self.text[to] & 0xfc00 == 0xd800 && to + 1 < self.to && self.text[to + 1] & 0xfc00 == 0xdc00;
                to + 1 + pair as usize
            }
            Some((_, to)) => to,
        };
        self.tries(of, from..=self.to, false, true)
    }

    /// From there on, in the whole text.
    pub fn find_from(&mut self, of: &Pattern, from: usize) -> Result<bool, Wrong> {
        self.forgets();
        (self.from, self.to) = (0, self.text.len());
        self.tries(of, from..=self.to, false, true)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sets_join_and_part() {
        let of = |a, b| Set(vec![(a, b)]);
        assert_eq!(of(1, 5).with(&of(6, 9)), of(1, 9));
        assert_eq!(of(1, 9).without(&of(4, 5)), Set(vec![(1, 3), (6, 9)]));
        assert_eq!(of(1, 9).only(&of(4, 20)), of(4, 9));
        assert_eq!(Set::default().others().others(), Set::default());
    }
}
