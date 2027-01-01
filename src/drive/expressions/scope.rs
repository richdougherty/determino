//! Where an expression stands: the classes around it, the variables that it can name, and the source that says so.

use super::compiled::{Extends, METHOD, RESULT};
use super::program::Program;
use super::stubs::{Opens, Stub, INTERFACE, PRIVATE, PROTECTED, PUBLIC, STATIC};
use super::types;
use crate::jvm::classfile::{ClassFile, Const, Member};
use crate::jvm::link::{descriptor_of, ABSTRACT};
use crate::jvm::loaders::plain;
use std::collections::BTreeSet;
use std::sync::Arc;

/// A class around the thread's call.
pub(super) struct Around {
    pub file: Arc<ClassFile>,
    pub name: String,
    /// The field with the object of the class around it.
    outer_field: Option<String>,
}

/// A variable that the expression can name.
pub(super) struct Variable {
    pub name: String,
    /// Its type as source, as the program declares it.
    pub declared: String,
    /// And by the object that it has now.
    pub actual: String,
    pub slots: Vec<i64>,
}

pub(super) struct Scope {
    /// From the outermost to the class of the method.
    pub around: Vec<Around>,
    /// The object, if there is one.
    pub this: Option<i64>,
    pub variables: Vec<Variable>,
    /// What the method declares between `<` and `>`, and the names of its type variables.
    pub parameters: (String, Vec<String>),
    /// The classes above those around that have hidden members of the names that are in `names`: those that members of the outer
    /// ones have.
    above: BTreeSet<String>,
    names: BTreeSet<String>,
}

/// What the source does with the expression.
#[derive(Clone, Copy, PartialEq, Debug)]
pub(super) enum Form {
    /// It has a type.
    Value,
    /// It is null.
    Null,
    /// It is a call of a method that gives nothing.
    Void,
}

/// Words that no variable of Java's has as its name, though one of another language may.
const WORDS: &str = " abstract assert boolean break byte case catch char class const continue default do double else enum extends \
    false final finally float for goto if implements import instanceof int interface long native new null package private protected \
    public return short static strictfp super switch synchronized this throw throws transient true try void volatile while _ ";

pub(super) fn is_name(name: &str) -> bool {
    let is_part = |c: char| c.is_alphanumeric() || c == '_' || c == '$';
    name.chars().all(is_part)
        && name.starts_with(|c: char| !c.is_ascii_digit())
        && !WORDS.contains(&format!(" {name} "))
}

/// The classes around a class, and itself last.
pub(super) fn around(program: &Program, class: &Arc<ClassFile>) -> Vec<Around> {
    let mut all = vec![];
    let mut next = Some(class.clone());
    while let Some(file) = next.take().filter(|_| all.len() < 30) {
        let outer = match (&file.outer, &file.enclosing) {
            (Some((Some(outer), _)), _) | (_, Some((outer, _))) => Some(plain(outer)),
            _ => None,
        };
        next = outer.and_then(|o| program.file(&o));
        let outer_field = file.fields.iter().find(|f| f.name.starts_with("this$")).map(|f| f.name.clone());
        all.push(Around { name: plain(&file.name), file, outer_field });
    }
    all.reverse();
    all
}

impl Around {
    /// The name that it has within the class around it, if it has one.
    fn simple(&self) -> Option<&str> {
        match &self.file.outer {
            Some((Some(_), Some(simple))) => Some(simple),
            _ => None,
        }
    }

    fn is_interface(&self) -> bool {
        self.file.flags & INTERFACE != 0
    }

    /// Its objects have none of the class around it.
    fn is_static(&self) -> bool {
        match self.file.inner_flags.filter(|_| self.simple().is_some()) {
            Some(flags) => flags & STATIC != 0 || self.is_interface(),
            None => self.outer_field.is_none(),
        }
    }

    fn parameters(&self, program: &Program) -> (String, Vec<String>) {
        let signature = self.file.text(self.file.signature).ok().filter(|_| self.file.signature != 0);
        signature.and_then(|s| types::parameters(s, &|n| program.named(n))).unwrap_or_default()
    }
}

impl Scope {
    pub fn new(program: &Program, around: Vec<Around>, this: Option<i64>, parameters: (String, Vec<String>)) -> Scope {
        let (mut above, mut names) = (vec![], BTreeSet::new());
        for (i, a) in around.iter().enumerate() {
            let mut next = Some(a.file.clone());
            let mut own = true;
            while let Some(f) = next {
                if i + 1 < around.len() {
                    // A private member isn't inherited.
                    let members = f.fields.iter().chain(&f.methods).filter(|m| own || m.flags & PRIVATE == 0);
                    names.extend(members.map(|m| m.name.clone()));
                }
                own = false;
                next = program.file(&plain(&f.super_name));
                above.extend(next.clone());
            }
        }
        names.remove("<init>");
        let hides = |f: &ClassFile| {
            let mut hidden = f.fields.iter().chain(&f.methods).filter(|m| m.flags & (PUBLIC | PROTECTED) == 0);
            hidden.any(|m| names.contains(&m.name))
        };
        let above = above.iter().filter(|f| hides(f)).map(|f| plain(&f.name)).collect();
        Scope { around, this, variables: vec![], parameters, above, names }
    }

    /// The class above the thread's own, if `super` has this method there: one with code, of it or of whatever is above it.
    pub fn above(&self, program: &Program, method: &str, descriptor: &str) -> Option<String> {
        let above = plain(&self.around.last()?.file.super_name);
        let (mut next, mut seen) = (vec![above.clone()], BTreeSet::new());
        while let Some(name) = next.pop() {
            let Some(file) = program.file(&name).filter(|_| seen.insert(name.clone())) else { continue };
            let is =
                |m: &&Member| m.name == method && m.descriptor == descriptor && m.flags & (PRIVATE | ABSTRACT) == 0;
            if file.methods.iter().any(|m| is(&m)) {
                return Some(above);
            }
            next.extend(
                [&file.super_name].into_iter().chain(&file.interfaces).filter(|n| !n.is_empty()).map(|n| plain(n)),
            );
        }
        None
    }

    /// What the source has instead of these classes. `name`: of the outermost, with its package.
    pub fn extends(&self, name: &str) -> Vec<Extends> {
        let mut own = name.to_string();
        let mut all = vec![];
        for (i, a) in self.around.iter().enumerate() {
            if i > 0 {
                own = format!("{own}${}", nested(name, i));
            }
            all.push(Extends { own: own.clone(), real: a.name.clone(), outer_field: a.outer_field.clone() });
        }
        all
    }

    /// The type variables that the source can name.
    pub fn type_variables(&self, program: &Program) -> Vec<String> {
        let mut all = self.parameters.1.clone();
        for a in self.around.iter().rev() {
            all.extend(a.parameters(program).1);
            if a.is_static() {
                break;
            }
        }
        all
    }

    /// The type of the thread's class within the source.
    fn own_type(&self, program: &Program, i: usize) -> String {
        let a = &self.around[i];
        let name = match a.simple().filter(|_| i > 0) {
            Some(simple) => simple.to_string(),
            None => program.named(&a.name),
        };
        let (_, variables) = a.parameters(program);
        if variables.is_empty() {
            name
        } else {
            format!("{name}<{}>", variables.join(", "))
        }
    }

    /// The source: a class that has the expression in a method. `name`: as for [`Scope::extends`].
    pub fn source(&self, program: &Program, name: &str, text: &str, form: Form, by_object: bool) -> String {
        let mut out = String::new();
        if let Some((package, _)) = name.rsplit_once('/') {
            out += &format!("package {};\n", package.replace('/', "."));
        }
        for i in self.imports(program, text) {
            out += &format!("import {i};\n");
        }
        let simple = name.rsplit('/').next().unwrap_or(name);
        let innermost = self.around.len() - 1;
        for (i, a) in self.around.iter().enumerate() {
            let own = if i == 0 { simple.to_string() } else { nested(name, i) };
            let (parameters, _) = a.parameters(program);
            let parameters = if parameters.is_empty() { String::new() } else { format!("<{parameters}>") };
            let extended = self.own_type(program, i);
            if i > 0 && a.is_static() {
                out += "static ";
            }
            if a.is_interface() {
                out += &format!("interface {own}{parameters} extends {extended} {{\n");
            } else {
                let given = vec![format!("({own}) null"); 4].join(", ");
                out +=
                    &format!("abstract class {own}{parameters} extends {extended} {{\n{own}() {{ super({given}); }}\n");
            }
        }
        out += match self.this {
            None => "static ",
            Some(_) if self.around[innermost].is_interface() => "default ",
            _ => "",
        };
        if !self.parameters.0.is_empty() {
            out += &format!("<{}> ", self.parameters.0);
        }
        let given = self.variables.iter().map(|v| {
            let of = if by_object { &v.actual } else { &v.declared };
            format!("{of} {}", v.name)
        });
        let given = given.collect::<Vec<_>>().join(", ");
        out += &format!("Object {METHOD}({given}) throws Throwable {{\n");
        let text = self.with_this(program, name, text);
        out += &match form {
            Form::Value => format!("var {RESULT} =\n{text}\n; return {RESULT};"),
            Form::Null => format!("return\n{text}\n;"),
            Form::Void => format!("{text}\n; return null;"),
        };
        out + &"}".repeat(self.around.len() + 1)
    }

    /// `this` is of the class that extends the thread's. For the compiler it is then none of any other class below that one, and
    /// `Till.this` is nothing at all.
    fn with_this(&self, program: &Program, name: &str, text: &str) -> String {
        let innermost = self.around.len() - 1;
        let words = words(text);
        // In a class within the expression it is another object.
        let has_class = words.iter().any(|w| matches!(w.1, "new" | "class" | "interface" | "enum" | "record"));
        if self.this.is_none() || has_class && text.contains('{') {
            return text.into();
        }
        let mut out = String::new();
        let mut done = 0;
        for (i, (at, word)) in words.iter().enumerate() {
            // `getClass()` is a class of `this` too.
            let implicit = *word == "getClass"
                && !text[..*at].trim_end().ends_with('.')
                && text[at + word.len()..].split_whitespace().collect::<String>().starts_with("()");
            // A method of `super` is found when the expression is compiled. A field is that of the same object as the class above has it.
            let rest = text[at + word.len()..].trim_start();
            let is_field = *word == "super"
                && rest.starts_with('.')
                && words.get(i + 1).is_some_and(|(n, w)| !text[n + w.len()..].trim_start().starts_with('('));
            if is_field && !text[..*at].trim_end().ends_with('.') {
                let above = program.named(&plain(&self.around[innermost].file.super_name));
                out += &text[done..*at];
                out += &format!("(({above}) (Object) this)");
                done = at + word.len();
                continue;
            }
            if *word != "this" && !implicit {
                continue;
            }
            let of = i.checked_sub(1).map(|i| words[i]).filter(|w| text[w.0 + w.1.len()..*at].trim() == ".");
            let (from, class) = match of {
                None => (*at, Some(innermost)),
                Some((from, of)) => {
                    let is = |a: &Around| a.name.rsplit(['/', '$']).next() == Some(of);
                    (from, self.around.iter().rposition(is))
                }
            };
            let Some(class) = class else { continue };
            let own = if class == 0 { name.rsplit('/').next().unwrap_or(name).into() } else { nested(name, class) };
            let object = if class == innermost { "this".into() } else { format!("{own}.this") };
            out += &text[done..from];
            out += &format!("(({}) (Object) {object})", self.own_type(program, class));
            out += if implicit { ".getClass" } else { "" };
            done = at + word.len();
        }
        out + &text[done..]
    }

    /// The classes that the source of the program imports aren't known. So of each name that begins no variable: one that the
    /// class names, or else of `java.util` and the like.
    fn imports(&self, program: &Program, text: &str) -> BTreeSet<String> {
        let mut found = BTreeSet::new();
        let words = words(text);
        for (at, word) in &words {
            let is_part = text[..*at].trim_end().ends_with('.') && !text[..*at].trim_end().ends_with("...");
            if is_part || !is_name(word) || self.variables.iter().any(|v| v.name == *word) {
                continue;
            }
            let is = |n: &str| n.rsplit(['/', '$']).next() == Some(word);
            let mut names = self.around.iter().rev().flat_map(|a| {
                a.file.consts.iter().filter_map(|c| match c {
                    Const::Text(7, n) => a.file.text(*n).ok().filter(|n| is(n)).map(plain),
                    _ => None,
                })
            });
            let named = names.find(|n| !n.starts_with('[') && !self.around.iter().any(|a| a.name == *n));
            let usual = || {
                let packages =
                    ["java/util", "java/util/concurrent", "java/util/function", "java/util/stream", "java/time"];
                let all = packages.iter().map(|p| format!("{p}/{word}"));
                all.chain([format!("java/util/concurrent/atomic/{word}")]).find(|n| program.of_the_jdk(n).is_some())
            };
            // One of no package can't be imported.
            let Some(name) = named.or_else(usual).filter(|n| n.contains('/')) else { continue };
            let name = program.named(&name);
            if is_importable(&name) {
                found.insert(name);
            }
        }
        found
    }

    /// The stub of a class around the expression, or of one that shares its private members.
    pub fn stub(&self, name: &str, unit: &str, all: bool) -> Option<Vec<u8>> {
        let extends = self.extends(unit);
        let i = self.around.iter().position(|a| a.name == name)?;
        let a = &self.around[i];
        let has_outer = a.simple().is_some() && !a.is_static();
        let outer = has_outer.then(|| i.checked_sub(1).map(|i| &*self.around[i].name)).flatten();
        let opens = if all { Opens::All } else { Opens::Private };
        Some(Stub { file: &a.file, opens, extended_by: Some(&extends[i].own), outer, hides: None }.bytes())
    }

    /// What stays hidden in a class of this name.
    pub fn hides(&self, name: &str) -> Option<&BTreeSet<String>> {
        self.above.contains(name).then_some(&self.names)
    }

    /// The outermost of the classes around.
    pub fn outermost(&self) -> &str {
        &self.around[0].name
    }

    /// The classes whose stubs depend on the place, each with those within it.
    pub fn of_the_place(&self) -> String {
        let all = std::iter::once(self.outermost()).chain(self.above.iter().map(|n| &**n));
        all.collect::<Vec<_>>().join(",")
    }

    /// Whether the thread's class can use the private members of another: both are within the same one.
    pub fn shares(&self, name: &str) -> bool {
        name.strip_prefix(self.outermost()).is_some_and(|n| n.is_empty() || n.starts_with('$'))
    }

    /// The compiler's messages name the source's classes, which nobody wrote.
    pub fn message(&self, program: &Program, name: &str, message: &str) -> String {
        let mut out = message.to_string();
        let simple = name.rsplit('/').next().unwrap_or(name);
        for (i, a) in self.around.iter().enumerate().rev() {
            let own = if i == 0 { simple.to_string() } else { nested(name, i) };
            let shown = program.named(&a.name);
            let shown = shown.rsplit('.').next().unwrap_or(&shown);
            if i > 0 {
                out = out.replace(&format!("{simple}.{own}"), shown);
            }
            out = out.replace(&own, shown);
        }
        out
    }
}

/// What is in `java.lang` is there already.
fn is_importable(name: &str) -> bool {
    !name.strip_prefix("java.lang.").is_some_and(|n| !n.contains('.')) && name.split('.').all(is_name)
}

/// The source's name for a class within the outermost.
fn nested(name: &str, i: usize) -> String {
    format!("{}_{i}", name.rsplit('/').next().unwrap_or(name))
}

/// The names and words of an expression, and where each is: not what stands in a text, a character or a comment.
fn words(text: &str) -> Vec<(usize, &str)> {
    let is_part = |c: char| c.is_alphanumeric() || c == '_' || c == '$';
    let (mut all, mut at) = (vec![], 0);
    while let Some(c) = text[at..].chars().next() {
        let left = &text[at..];
        let size = if left.starts_with("\"\"\"") {
            quoted(left, "\"\"\"")
        } else if c == '"' || c == '\'' {
            quoted(left, &left[..1])
        } else if left.starts_with("//") {
            left.find('\n').unwrap_or(left.len())
        } else if let Some(comment) = left.strip_prefix("/*") {
            comment.find("*/").map_or(left.len(), |n| n + 4)
        } else if is_part(c) {
            let size = left.find(|c| !is_part(c)).unwrap_or(left.len());
            if !c.is_ascii_digit() {
                all.push((at, &left[..size]));
            }
            size
        } else {
            c.len_utf8()
        };
        at += size;
    }
    all
}

/// How long a text or a character is, with its quotes.
fn quoted(text: &str, quote: &str) -> usize {
    let mut at = quote.len();
    while at < text.len() {
        if text[at..].starts_with(quote) {
            return at + quote.len();
        }
        let c = text[at..].chars().next().map_or(1, char::len_utf8);
        at += c;
        if text.as_bytes()[at - c] == b'\\' {
            at += text[at..].chars().next().map_or(0, char::len_utf8);
        }
    }
    text.len()
}

/// The type of an object, as a descriptor.
pub(super) fn type_of_object(class: &str) -> String {
    plain(&descriptor_of(class))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn words_are_not_what_is_in_quotes_or_comments() {
        let of = |text| words(text).into_iter().map(|w| w.1).collect::<Vec<_>>();
        assert_eq!(of(r#"a.this + "this \" b" + 'c' + '\'' + 0x1f + d /* e */ // f"#), ["a", "this", "d"]);
        assert_eq!(of("\"\"\"\n x \" y\"\"\" + z\n// u\n + é1"), ["z", "é1"]);
        assert_eq!(of("\"unfinished"), Vec::<&str>::new());
    }

    #[test]
    fn what_other_languages_call_variables_may_be_no_name_here() {
        assert!(["n", "$this", "é1", "ab_c"].into_iter().all(is_name));
        assert!(!["1n", "<set-?>", "class", "this", "a-b", ""].into_iter().any(is_name));
    }
}
