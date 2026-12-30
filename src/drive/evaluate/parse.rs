//! An expression of Java's as a tree. What it means is told by [`super`].

/// Types in it are names as they are written: `int`, `java.util.List`, `String[]`.
#[derive(Clone, PartialEq, Debug)]
pub(super) enum Expression {
    /// Its descriptor, and its bits.
    Number(&'static str, i64),
    Null,
    Text(String),
    Name(String),
    Field(Box<Expression>, String),
    Element(Box<Expression>, Box<Expression>),
    /// On what if anything is said, which, and with what.
    Call(Option<Box<Expression>>, String, Vec<Expression>),
    New(String, Vec<Expression>),
    Unary(char, Box<Expression>),
    Binary(&'static str, Box<Expression>, Box<Expression>),
    Choice(Box<[Expression; 3]>),
    Cast(String, Box<Expression>),
    InstanceOf(Box<Expression>, String),
}

use Expression::*;

#[derive(Clone, PartialEq, Debug)]
enum Token {
    Word(String),
    Value(Expression),
    Sign(&'static str),
}

/// The longer first, where one begins another.
const SIGNS: [&str; 48] = [
    ">>>=", ">>>", "<<=", ">>=", "...", "->", "::", "++", "--", "&&", "||", "==", "!=", "<=", ">=", "<<", ">>", "+=",
    "-=", "*=", "/=", "%=", "&=", "|=", "^=", "(", ")", "[", "]", "{", "}", ".", ",", "?", ":", "+", "-", "*", "/",
    "%", "&", "|", "^", "!", "~", "<", ">", "=",
];

/// From those that bind least to those that bind most.
const LEVELS: [&[&str]; 10] = [
    &["||"],
    &["&&"],
    &["|"],
    &["^"],
    &["&"],
    &["==", "!="],
    &["<", ">", "<=", ">="],
    &["<<", ">>", ">>>"],
    &["+", "-"],
    &["*", "/", "%"],
];
const COMPARES: usize = 6;

const PRIMITIVES: [&str; 8] = ["boolean", "byte", "char", "short", "int", "long", "float", "double"];

/// An expression may be nested so deep: each level takes some of the stack.
const DEEPEST: usize = 100;

type Read<T> = Result<T, String>;

pub(super) fn parse(text: &str) -> Read<Expression> {
    let mut all = Parser { tokens: tokens(text)?, at: 0, deep: 0 };
    if all.tokens.is_empty() {
        return Err("there is no expression".into());
    }
    let e = all.expression()?;
    match all.tokens.get(all.at) {
        None => Ok(e),
        Some(t) => Err(unexpected(Some(t))),
    }
}

fn unexpected(t: Option<&Token>) -> String {
    match t {
        None => "the expression ends too early".into(),
        Some(Token::Sign(
            s @ ("=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" | ">>>=" | "++" | "--"),
        )) => {
            format!("{s}: assignments aren't supported")
        }
        Some(Token::Sign("->" | "::")) => "lambdas and method references aren't supported".into(),
        Some(Token::Sign(s)) => format!("unexpected {s}"),
        Some(Token::Word(w)) => format!("unexpected {w}"),
        Some(Token::Value(_)) => "unexpected literal".into(),
    }
}

fn tokens(text: &str) -> Read<Vec<Token>> {
    let mut all = vec![];
    let mut rest = text.trim_start();
    while let Some(c) = rest.chars().next() {
        let after = if c == '"' || c == '\'' {
            let (words, after) = quoted(rest, c)?;
            all.push(Token::Value(if c == '"' {
                Text(words)
            } else {
                let mut one = words.encode_utf16();
                match (one.next(), one.next()) {
                    (Some(c), None) => Number("C", c as i64),
                    _ => return Err(format!("'{words}' isn't one character")),
                }
            }));
            after
        } else if c.is_ascii_digit() || c == '.' && rest[1..].starts_with(|c: char| c.is_ascii_digit()) {
            let (n, after) = number(rest)?;
            all.push(Token::Value(n));
            after
        } else if c.is_alphabetic() || c == '_' || c == '$' {
            let n = rest.find(|c: char| !(c.is_alphanumeric() || c == '_' || c == '$')).unwrap_or(rest.len());
            all.push(Token::Word(rest[..n].into()));
            &rest[n..]
        } else {
            let sign = SIGNS.iter().find(|s| rest.starts_with(**s)).ok_or_else(|| format!("unexpected {c}"))?;
            all.push(Token::Sign(sign));
            &rest[sign.len()..]
        };
        rest = after.trim_start();
    }
    Ok(all)
}

/// What is between the quotes, and what is behind them.
fn quoted(text: &str, quote: char) -> Read<(String, &str)> {
    let mut out = String::new();
    let mut all = text.char_indices().skip(1).peekable();
    while let Some((i, c)) = all.next() {
        match c {
            _ if c == quote => return Ok((out, &text[i + 1..])),
            '\\' => {
                let Some((at, c)) = all.next() else { break };
                out.push(match c {
                    'n' => '\n',
                    't' => '\t',
                    'r' => '\r',
                    'b' => '\u{8}',
                    'f' => '\u{c}',
                    's' => ' ',
                    '0' => '\0',
                    '\\' | '"' | '\'' => c,
                    'u' => {
                        let code = text.get(at + 1..at + 5).and_then(|h| u32::from_str_radix(h, 16).ok());
                        let _ = all.nth(3);
                        code.and_then(char::from_u32).ok_or("\\u needs the four digits of a character")?
                    }
                    _ => return Err(format!("unknown escape \\{c}")),
                })
            }
            _ => out.push(c),
        }
    }
    Err(format!("{quote} isn't closed"))
}

fn number(text: &str) -> Read<(Expression, &str)> {
    let lower = text.to_ascii_lowercase();
    let radix = match lower.get(..2) {
        Some("0x") => 16,
        Some("0b") => 2,
        _ => 10,
    };
    let bytes = lower.as_bytes();
    let is_part = |i: usize| match bytes[i] {
        b'.' => {
            radix == 10
                && !lower[..i].contains('.')
                && bytes.get(i + 1).is_none_or(|c| !c.is_ascii_alphabetic() || matches!(c, b'e' | b'f' | b'd'))
        }
        b'+' | b'-' => radix == 10 && bytes[i - 1] == b'e',
        c => c.is_ascii_alphanumeric() || c == b'_',
    };
    let n = (0..bytes.len()).find(|i| !is_part(*i)).unwrap_or(bytes.len());
    let (said, rest) = (lower[..n].replace('_', ""), &text[n..]);
    let wrong = || format!("{} isn't a number", &text[..n]);
    let is_float = radix == 10 && said.contains(['.', 'e', 'f', 'd']);
    if is_float {
        let plain = said.trim_end_matches(['f', 'd']);
        return Ok(match said.ends_with('f') {
            true => (Number("F", plain.parse::<f32>().map_err(|_| wrong())?.to_bits() as i64), rest),
            false => (Number("D", plain.parse::<f64>().map_err(|_| wrong())?.to_bits() as i64), rest),
        });
    }
    let (digits, is_long) = said.strip_suffix('l').map_or((&*said, false), |d| (d, true));
    let is_octal = radix == 10 && digits.len() > 1 && digits.starts_with('0');
    let (digits, radix) = match radix {
        10 if is_octal => (&digits[1..], 8),
        10 => (digits, 10),
        _ => (&digits[2..], radix),
    };
    let v = u64::from_str_radix(digits, radix).map_err(|_| wrong())?;
    // The lowest number is written with a minus before one that is too large by one.
    let fits = match (is_long, radix) {
        (true, 10) => v <= 1 << 63,
        (true, _) => true,
        (false, 10) => v <= 1 << 31,
        (false, _) => v <= u32::MAX as u64,
    };
    if !fits {
        return Err(format!(
            "{} is too large{}",
            &text[..n],
            if is_long { "" } else { " for an int: add L for a long" }
        ));
    }
    Ok((if is_long { Number("J", v as i64) } else { Number("I", v as i32 as i64) }, rest))
}

struct Parser {
    tokens: Vec<Token>,
    at: usize,
    deep: usize,
}

impl Parser {
    fn is(&self, sign: &str) -> bool {
        matches!(self.tokens.get(self.at), Some(Token::Sign(s)) if *s == sign)
    }

    fn takes(&mut self, sign: &str) -> bool {
        let is = self.is(sign);
        self.at += is as usize;
        is
    }

    fn needs(&mut self, sign: &str) -> Read<()> {
        match self.takes(sign) {
            true => Ok(()),
            false => Err(self.tokens.get(self.at).map_or(format!("missing {sign}"), |t| unexpected(Some(t)))),
        }
    }

    fn word(&mut self) -> Read<String> {
        match self.tokens.get(self.at) {
            Some(Token::Word(w)) => {
                self.at += 1;
                Ok(w.clone())
            }
            t => Err(unexpected(t)),
        }
    }

    fn expression(&mut self) -> Read<Expression> {
        self.deep += 1;
        if self.deep > DEEPEST {
            return Err("the expression is nested too deeply".into());
        }
        let first = self.binary(0)?;
        let all = if self.takes("?") {
            let yes = self.expression()?;
            self.needs(":")?;
            Choice(Box::new([first, yes, self.expression()?]))
        } else {
            first
        };
        self.deep -= 1;
        Ok(all)
    }

    fn binary(&mut self, level: usize) -> Read<Expression> {
        let Some(signs) = LEVELS.get(level) else { return self.unary() };
        let mut left = self.binary(level + 1)?;
        loop {
            let sign = match self.tokens.get(self.at) {
                Some(Token::Sign(s)) if signs.contains(s) => *s,
                Some(Token::Word(w)) if level == COMPARES && w == "instanceof" => {
                    self.at += 1;
                    left = InstanceOf(Box::new(left), self.type_name()?);
                    continue;
                }
                _ => return Ok(left),
            };
            self.at += 1;
            left = Binary(sign, Box::new(left), Box::new(self.binary(level + 1)?));
        }
    }

    fn unary(&mut self) -> Read<Expression> {
        self.deep += 1;
        if self.deep > DEEPEST {
            return Err("the expression is nested too deeply".into());
        }
        let all = self.unary_here()?;
        self.deep -= 1;
        Ok(all)
    }

    fn unary_here(&mut self) -> Read<Expression> {
        for sign in ["-", "+", "!", "~"] {
            if self.takes(sign) {
                return Ok(Unary(sign.chars().next().expect("it is one"), Box::new(self.unary()?)));
            }
        }
        if self.is("(") {
            let start = self.at;
            self.at += 1;
            if let Ok(name) = self.type_name() {
                if self.takes(")") {
                    let is_primitive = PRIMITIVES.contains(&&*name);
                    // `(a) + b` adds, `(int) + b` casts.
                    let begins = match self.tokens.get(self.at) {
                        Some(Token::Word(w)) => w != "instanceof",
                        Some(Token::Value(_)) | Some(Token::Sign("(" | "!" | "~")) => true,
                        _ => false,
                    };
                    if is_primitive || begins {
                        return Ok(Cast(name, Box::new(self.unary()?)));
                    }
                }
            }
            self.at = start;
        }
        self.postfix()
    }

    /// `java.util.List`, `int[]`.
    fn type_name(&mut self) -> Read<String> {
        let mut name = self.word()?;
        while self.is(".") {
            self.at += 1;
            name = format!("{name}.{}", self.word()?);
        }
        while self.is("[") && matches!(self.tokens.get(self.at + 1), Some(Token::Sign("]"))) {
            self.at += 2;
            name += "[]";
        }
        Ok(name)
    }

    fn arguments(&mut self) -> Read<Vec<Expression>> {
        self.needs("(")?;
        let mut all = vec![];
        if self.takes(")") {
            return Ok(all);
        }
        loop {
            all.push(self.expression()?);
            if self.takes(")") {
                return Ok(all);
            }
            self.needs(",")?;
        }
    }

    fn postfix(&mut self) -> Read<Expression> {
        let mut left = match self.tokens.get(self.at).cloned() {
            Some(Token::Value(v)) => {
                self.at += 1;
                v
            }
            Some(Token::Sign("(")) => {
                self.at += 1;
                let e = self.expression()?;
                self.needs(")")?;
                e
            }
            Some(Token::Word(w)) => {
                self.at += 1;
                match &*w {
                    "true" => Number("Z", 1),
                    "false" => Number("Z", 0),
                    "null" => Null,
                    "new" => {
                        let name = self.type_name()?;
                        if self.is("[") || self.is("{") || name.ends_with("[]") {
                            return Err("new arrays aren't supported".into());
                        }
                        New(name, self.arguments()?)
                    }
                    _ if self.is("(") => Call(None, w, self.arguments()?),
                    _ => Name(w),
                }
            }
            t => return Err(unexpected(t.as_ref())),
        };
        loop {
            if self.takes(".") {
                let name = self.word()?;
                left = match self.is("(") {
                    true => Call(Some(Box::new(left)), name, self.arguments()?),
                    false => Field(Box::new(left), name),
                };
            } else if self.takes("[") {
                let i = self.expression()?;
                self.needs("]")?;
                left = Element(Box::new(left), Box::new(i));
            } else {
                return Ok(left);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wrong(text: &str) -> String {
        parse(text).unwrap_err()
    }

    #[test]
    fn what_binds_more_is_deeper() {
        let n = |n| Box::new(Number("I", n));
        assert_eq!(parse("1 + 2 * 3").unwrap(), Binary("+", n(1), Box::new(Binary("*", n(2), n(3)))));
        assert_eq!(parse("1 - 2 - 3").unwrap(), Binary("-", Box::new(Binary("-", n(1), n(2))), n(3)));
        let a = || Box::new(Name("a".into()));
        assert_eq!(parse("(a) + 1").unwrap(), Binary("+", a(), n(1)));
        assert_eq!(parse("(long) +1").unwrap(), Cast("long".into(), Box::new(Unary('+', n(1)))));
        assert_eq!(parse("(int[]) a").unwrap(), Cast("int[]".into(), a()));
        let call = Call(Some(Box::new(Field(a(), "b".into()))), "c".into(), vec![*n(1), *a()]);
        assert_eq!(parse("a.b.c(1, a)[2]").unwrap(), Element(Box::new(call), n(2)));
    }

    #[test]
    fn numbers_have_their_types() {
        let read = |t: &str| parse(t).unwrap();
        assert_eq!(read("0xffffffff"), Number("I", -1));
        assert_eq!(read("1_000L"), Number("J", 1000));
        assert_eq!(read("017"), Number("I", 15));
        assert_eq!(read("1.5f"), Number("F", 1.5f32.to_bits() as i64));
        assert_eq!(read("1e-3"), Number("D", 1e-3f64.to_bits() as i64));
        assert_eq!(read("1d"), Number("D", 1f64.to_bits() as i64));
        assert_eq!(read("'\\u0041'"), Number("C", 65));
        assert_eq!(read(r#""a\"b\n""#), Text("a\"b\n".into()));
        assert_eq!(wrong("3000000000"), "3000000000 is too large for an int: add L for a long");
    }

    #[test]
    fn what_is_no_expression_is_told() {
        assert_eq!(wrong("a = 1"), "=: assignments aren't supported");
        assert_eq!(wrong("a +"), "the expression ends too early");
        assert_eq!(wrong("(a"), "missing )");
        assert_eq!(wrong("a b"), "unexpected b");
        assert_eq!(wrong("\"a"), "\" isn't closed");
        assert_eq!(wrong(" "), "there is no expression");
        assert_eq!(wrong(&"(".repeat(5000)), "the expression is nested too deeply");
    }
}
