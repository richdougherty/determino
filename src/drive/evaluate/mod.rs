//! An expression of Java's, for whoever looks at a thread that stands still: a debugger's watch, or a breakpoint's condition.
//!
//! Names, operators, conversions and calls are as in Java, with two differences. What a value is, is by the object that is there and
//! not by a declared type, so no cast is needed for a field or a method that only its own class has. And private members can be used.
//! A field is read as the thread's next load would give it: its own store that others can't see yet too, and the newest if there are
//! several.
//!
//! Only a call has the program do steps, and what makes a call: `new`, and the text of an object in a concatenation. The thread does
//! them where it stands, and all others stay where they are.

mod parse;

use crate::drive::change::Given;
use crate::drive::inspect::{read, Inspects};
use crate::drive::point::parted;
use crate::drive::{Invocation, Invoked, NotInvoked, On, Policy, Value, Who};
use crate::jvm::loaders::{shown, told};
use crate::jvm::{Element, Jvm};
use crate::memory::Order;
use crate::os::{Body, Process};
use crate::world::World;
use parse::{parse, Expression};

/// A value, and its type as Java has it: `int`, `java.lang.String`, `int[]`; of an object its class, and `void` of a call that
/// gives nothing.
#[derive(Clone, PartialEq, Debug)]
pub struct Evaluated {
    pub type_name: String,
    pub value: Value,
}

type Read<T> = Result<T, String>;

const STATIC: u16 = 0x8;
const BRIDGE: u16 = 0x40;
const VARARGS: u16 = 0x80;

#[derive(Clone, PartialEq, Debug)]
enum V {
    /// One of `ZBCSIJFD`, and its bits.
    Primitive(u8, i64),
    /// 0 is null.
    Object(i64),
    /// A constant, which is no object until it has to be one.
    Text(String),
    Void,
}

/// What stands before a dot.
enum Target {
    Value(V),
    Class(u32),
    /// The first part of a class's whole name, or a name that is nowhere.
    Package(String),
}

impl World {
    /// Evaluates an expression in a thread's call; the innermost is 0. `names` are more that it can use, and come first. If it can't be:
    /// why, and nothing has changed. If it can, what methods did stays: evaluate on a copy to leave the world as it is.
    pub fn evaluate(
        &mut self,
        who: Who,
        call: usize,
        text: &str,
        names: &[(String, Given)],
    ) -> Result<Evaluated, String> {
        let expression = parse(text)?;
        let (method, slots) = self.frame(who, call).ok_or("thread is not in that call")?;
        let before = self.clone();
        let mut e = Evaluator { world: self, who, call, method, this: None, names };
        let is_static = {
            let m = &e.jvm()?.methods[method as usize];
            m.flags & STATIC != 0 || m.member.is_none()
        };
        e.this = if is_static { None } else { slots };
        let done = e.value(&expression).and_then(|v| e.told(v));
        if done.is_err() {
            *self = before;
        }
        done
    }

    /// The method of a thread's call, and what its first local has.
    fn frame(&self, (m, p, t): Who, call: usize) -> Option<(u32, Option<i64>)> {
        let Body::Jvm(thread) = &self.process_of((m, p))?.threads.get(t as usize)?.body else { return None };
        let f = thread.frames.iter().rev().nth(call)?;
        Some((f.method, thread.slots.get(f.base as usize).copied()))
    }
}

struct Evaluator<'a> {
    world: &'a mut World,
    who: Who,
    call: usize,
    /// The method that it is evaluated in, and that one's object.
    method: u32,
    this: Option<i64>,
    names: &'a [(String, Given)],
}

/// The class that has a value of a primitive type, and the type.
const BOXES: [(&str, u8); 8] = [
    ("java/lang/Boolean", b'Z'),
    ("java/lang/Byte", b'B'),
    ("java/lang/Character", b'C'),
    ("java/lang/Short", b'S'),
    ("java/lang/Integer", b'I'),
    ("java/lang/Long", b'J'),
    ("java/lang/Float", b'F'),
    ("java/lang/Double", b'D'),
];

const TYPES: [(&str, u8); 8] = [
    ("boolean", b'Z'),
    ("byte", b'B'),
    ("char", b'C'),
    ("short", b'S'),
    ("int", b'I'),
    ("long", b'J'),
    ("float", b'F'),
    ("double", b'D'),
];

fn primitive_named(name: &str) -> Option<u8> {
    TYPES.iter().find(|t| t.0 == name).map(|t| t.1)
}

fn name_of(letter: u8) -> &'static str {
    TYPES.iter().find(|t| t.1 == letter).map_or("void", |t| t.0)
}

/// Whether a value of one primitive type is one of the other without a cast (JLS 5.1.2).
fn widens(from: u8, to: u8) -> bool {
    let place = |l| b"BSIJFD".iter().position(|x| *x == l);
    from == to
        || from == b'C' && matches!(to, b'I' | b'J' | b'F' | b'D')
        || place(from).zip(place(to)).is_some_and(|(a, b)| a < b)
}

/// The bits of a value as another type has it (JLS 5.1.3).
fn converted(from: u8, v: i64, to: u8) -> i64 {
    let float = match from {
        b'F' => Some(f32::from_bits(v as u32) as f64),
        b'D' => Some(f64::from_bits(v as u64)),
        _ => None,
    };
    match (float, to) {
        (Some(f), b'D') => f.to_bits() as i64,
        (Some(f), b'F') => (f as f32).to_bits() as i64,
        // Rust's goes to the nearest there is, and gives 0 for what is no number, as Java's does.
        (Some(f), b'J') => f as i64,
        (Some(f), _) => converted(b'I', f as i32 as i64, to),
        (None, b'D') => (v as f64).to_bits() as i64,
        (None, b'F') => (v as f32).to_bits() as i64,
        (None, b'I') => v as i32 as i64,
        (None, b'S') => v as i16 as i64,
        (None, b'B') => v as i8 as i64,
        (None, b'C') => v as u16 as i64,
        (None, _) => v,
    }
}

/// An operator on two numbers of one type: int, long, float or double.
fn calculated(sign: &str, l: u8, a: i64, b: i64) -> Read<V> {
    let truth = |v: bool| Ok(V::Primitive(b'Z', v as i64));
    if matches!(l, b'F' | b'D') {
        let of = |v: i64| if l == b'F' { f32::from_bits(v as u32) as f64 } else { f64::from_bits(v as u64) };
        let (x, y) = (of(a), of(b));
        let made = |d: f64, f: fn(f32, f32) -> f32| {
            Ok(V::Primitive(l, if l == b'F' { f(x as f32, y as f32).to_bits() as i64 } else { d.to_bits() as i64 }))
        };
        return match sign {
            "+" => made(x + y, |x, y| x + y),
            "-" => made(x - y, |x, y| x - y),
            "*" => made(x * y, |x, y| x * y),
            "/" => made(x / y, |x, y| x / y),
            "%" => made(x % y, |x, y| x % y),
            "==" => truth(x == y),
            "!=" => truth(x != y),
            "<" => truth(x < y),
            "<=" => truth(x <= y),
            ">" => truth(x > y),
            ">=" => truth(x >= y),
            _ => Err(format!("{sign} cannot be applied to {}", name_of(l))),
        };
    }
    if b == 0 && matches!(sign, "/" | "%") {
        return Err("java.lang.ArithmeticException: / by zero".into());
    }
    let v = match sign {
        "+" => a.wrapping_add(b),
        "-" => a.wrapping_sub(b),
        "*" => a.wrapping_mul(b),
        "/" => a.wrapping_div(b),
        "%" => a.wrapping_rem(b),
        "&" => a & b,
        "|" => a | b,
        "^" => a ^ b,
        "==" => return truth(a == b),
        "!=" => return truth(a != b),
        "<" => return truth(a < b),
        "<=" => return truth(a <= b),
        ">" => return truth(a > b),
        ">=" => return truth(a >= b),
        _ => return Err(format!("{sign} cannot be applied to numbers")),
    };
    Ok(V::Primitive(l, converted(b'J', v, l)))
}

impl Evaluator<'_> {
    fn process(&self) -> Read<&Process> {
        self.world.process_of((self.who.0, self.who.1)).ok_or_else(|| "no such process".into())
    }

    fn jvm(&self) -> Read<&Jvm> {
        self.process()?.jvm().ok_or_else(|| "there is no JVM".into())
    }

    fn class_of(&self, object: i64) -> Read<u32> {
        self.jvm()?.object(object).map(|o| o.class).map_err(|_| format!("no object at {object}"))
    }

    /// A value's type as it is told.
    fn type_of(&self, v: &V) -> String {
        match v {
            V::Primitive(l, _) => name_of(*l).into(),
            V::Object(0) => "null".into(),
            V::Object(o) => {
                self.class_of(*o).and_then(|c| Ok(told(&self.jvm()?.classes[c as usize].name))).unwrap_or_default()
            }
            V::Text(_) => "java.lang.String".into(),
            V::Void => "void".into(),
        }
    }

    fn told(&mut self, v: V) -> Read<Evaluated> {
        let type_name = self.type_of(&v);
        let value = match v {
            V::Primitive(l, v) => {
                let d = (l as char).to_string();
                read(Element::of(&d), &d, v)
            }
            V::Void => Value::Reference(0),
            v => Value::Reference(self.object(v)?),
        };
        Ok(Evaluated { type_name, value })
    }

    /// As a reference; a constant becomes an object.
    fn object(&mut self, v: V) -> Read<i64> {
        match v {
            V::Object(o) => Ok(o),
            V::Text(t) => match self.jvm()?.interned_text(&t) {
                Some(o) => Ok(o),
                None => self.world.makes_text((self.who.0, self.who.1), &t),
            },
            v => Err(format!("{} is not an object", self.type_of(&v))),
        }
    }

    /// What is in memory, by its type.
    fn loaded(&self, at: u64) -> Read<V> {
        let process = self.process()?;
        let place = self.jvm()?.typed(at).ok_or("no such field or element")?;
        let size = place.each.size();
        let order = if place.is_volatile { Order::Volatile } else { Order::Plain };
        let seen = process.memory.may_load(self.who.2, place.at, size, order, place.base);
        let v = place.each.loaded(seen.first().copied().unwrap_or_else(|| process.memory.at(place.at, size)));
        Ok(by_descriptor(&place.descriptor, v))
    }

    fn value(&mut self, e: &Expression) -> Read<V> {
        match e {
            Expression::Number(l, v) => Ok(V::Primitive(l.as_bytes()[0], *v)),
            Expression::Null => Ok(V::Object(0)),
            Expression::Text(t) => Ok(V::Text(t.clone())),
            Expression::Name(_) | Expression::Field(..) => match self.target(e)? {
                Target::Value(v) => Ok(v),
                Target::Class(c) => Err(format!("{} is a class", told(&self.jvm()?.classes[c as usize].name))),
                Target::Package(name) => Err(format!("cannot find symbol: {name}")),
            },
            Expression::Element(array, i) => {
                let array = self.value(array)?;
                let object = self.not_null(array, "an element")?;
                let i = self.value(i)?;
                let (l, i) = self.primitive(i)?;
                if !widens(l, b'I') {
                    return Err(format!("index must be an int, not {}", name_of(l)));
                }
                let jvm = self.jvm()?;
                let Some(&crate::jvm::Kind::Array(n)) = jvm.object(object).ok().map(|o| &o.kind) else {
                    return Err(format!("{} is not an array", self.type_of(&V::Object(object))));
                };
                if !(0..n as i64).contains(&i) {
                    let text = format!("Index {i} out of bounds for length {n}");
                    return Err(format!("java.lang.ArrayIndexOutOfBoundsException: {text}"));
                }
                let at = jvm.address_in(object, &i.to_string()).ok_or("no such element")?;
                self.loaded(at)
            }
            Expression::Call(on, name, given) => self.calls(on.as_deref(), name, given),
            Expression::New(name, given) => {
                let c = self.class(name)?.ok_or_else(|| format!("cannot find class {name}"))?;
                if self.jvm()?.classes[c as usize].flags & 0x600 != 0 {
                    return Err(format!("{name} is abstract"));
                }
                let given = self.all(given)?;
                self.invokes(On::New(c), &[c], "<init>", given)
            }
            Expression::Unary(sign, of) => self.unary(*sign, of),
            Expression::Binary(sign @ ("&&" | "||"), a, b) => {
                let first = self.truth(a)?;
                Ok(V::Primitive(b'Z', if first == (*sign == "||") { first } else { self.truth(b)? } as i64))
            }
            Expression::Binary(sign, a, b) => {
                let a = self.value(a)?;
                let b = self.value(b)?;
                self.binary(sign, a, b)
            }
            Expression::Choice(all) => {
                let [is, yes, no] = &**all;
                let which = if self.truth(is)? { yes } else { no };
                self.value(which)
            }
            Expression::Cast(name, of) => {
                let v = self.value(of)?;
                self.cast(name, v)
            }
            Expression::InstanceOf(of, name) => {
                let v = self.value(of)?;
                let o = self.object(v)?;
                let is = o != 0 && self.is_of(o, name)?;
                Ok(V::Primitive(b'Z', is as i64))
            }
        }
    }

    fn all(&mut self, given: &[Expression]) -> Read<Vec<V>> {
        given.iter().map(|e| self.value(e)).collect()
    }

    fn truth(&mut self, e: &Expression) -> Read<bool> {
        let v = self.value(e)?;
        match self.primitive(v)? {
            (b'Z', v) => Ok(v != 0),
            (l, _) => Err(format!("condition must be a boolean, not {}", name_of(l))),
        }
    }

    fn not_null(&mut self, v: V, what: &str) -> Read<i64> {
        match self.object(v)? {
            0 => Err(format!("java.lang.NullPointerException: {what} of null")),
            o => Ok(o),
        }
    }

    /// A value of a primitive type, or what is in its box.
    fn primitive(&self, v: V) -> Read<(u8, i64)> {
        match v {
            V::Primitive(l, v) => Ok((l, v)),
            V::Object(o) if o != 0 => {
                let class = self.class_of(o)?;
                let name = &self.jvm()?.classes[class as usize].name;
                let Some((_, l)) = BOXES.iter().find(|b| *b.0 == **name) else {
                    return Err(format!("{} is not a number or a boolean", told(name)));
                };
                let at = self.jvm()?.address_in(o, "value").ok_or("wrapper object has no value")?;
                match self.loaded(at)? {
                    V::Primitive(_, v) => Ok((*l, v)),
                    _ => Err("wrapper object has no value".into()),
                }
            }
            v => Err(format!("{} is not a number or a boolean", self.type_of(&v))),
        }
    }

    fn unary(&mut self, sign: char, of: &Expression) -> Read<V> {
        let v = self.value(of)?;
        let (l, v) = self.primitive(v)?;
        if sign == '!' {
            return match l {
                b'Z' => Ok(V::Primitive(l, (v == 0) as i64)),
                _ => Err(format!("! cannot be applied to {}", name_of(l))),
            };
        }
        let to = if matches!(l, b'B' | b'S' | b'C') { b'I' } else { l };
        match (sign, to) {
            (_, b'Z') | ('~', b'F' | b'D') => Err(format!("{sign} cannot be applied to {}", name_of(l))),
            ('+', _) => Ok(V::Primitive(to, v)),
            ('~', _) => Ok(V::Primitive(to, !v)),
            (_, b'F') => Ok(V::Primitive(to, (-f32::from_bits(v as u32)).to_bits() as i64)),
            (_, b'D') => Ok(V::Primitive(to, (-f64::from_bits(v as u64)).to_bits() as i64)),
            _ => Ok(V::Primitive(to, converted(b'J', v.wrapping_neg(), to))),
        }
    }

    fn binary(&mut self, sign: &str, a: V, b: V) -> Read<V> {
        let is_text = |e: &Self, v: &V| e.type_of(v) == "java.lang.String";
        if sign == "+" && (is_text(self, &a) || is_text(self, &b)) {
            return Ok(V::Text(self.text(a)? + &self.text(b)?));
        }
        if matches!(sign, "==" | "!=") && !matches!(a, V::Primitive(..)) && !matches!(b, V::Primitive(..)) {
            let same = match (&a, &b) {
                // Constants of the same text are one object.
                (V::Text(a), V::Text(b)) => a == b,
                _ => self.object(a)? == self.object(b)?,
            };
            return Ok(V::Primitive(b'Z', (same == (sign == "==")) as i64));
        }
        let ((la, a), (lb, b)) = (self.primitive(a)?, self.primitive(b)?);
        let wrong = || Err(format!("{sign} cannot be applied to {} and {}", name_of(la), name_of(lb)));
        if la == b'Z' || lb == b'Z' {
            return match sign {
                "&" | "|" | "^" | "==" | "!=" if la == lb => match calculated(sign, b'I', a, b)? {
                    V::Primitive(_, v) => Ok(V::Primitive(b'Z', v)),
                    v => Ok(v),
                },
                _ => wrong(),
            };
        }
        let promoted = |l| if matches!(l, b'J' | b'F' | b'D') { l } else { b'I' };
        if matches!(sign, "<<" | ">>" | ">>>") {
            // Each by itself: the type is that of the left one.
            let l = promoted(la);
            if matches!(l, b'F' | b'D') || matches!(lb, b'F' | b'D') {
                return wrong();
            }
            let n = b as u32 & if l == b'J' { 63 } else { 31 };
            let v = match (sign, l) {
                ("<<", _) => a << n,
                (">>", _) => a >> n,
                (_, b'J') => (a as u64 >> n) as i64,
                _ => (a as u32 >> n) as i64,
            };
            return Ok(V::Primitive(l, converted(b'J', v, l)));
        }
        let l = (*b"DFJ").into_iter().find(|l| la == *l || lb == *l).unwrap_or(b'I');
        calculated(sign, l, converted(la, a, l), converted(lb, b, l))
    }

    /// As in a concatenation: Java itself says how a number with a fraction and an object are written.
    fn text(&mut self, v: V) -> Read<String> {
        let (descriptor, v) = match v {
            V::Text(t) => return Ok(t),
            V::Object(0) => return Ok("null".into()),
            V::Primitive(b'Z', v) => return Ok((v != 0).to_string()),
            V::Primitive(b'C', v) => return Ok(String::from_utf16_lossy(&[v as u16])),
            V::Primitive(l, v) if !matches!(l, b'F' | b'D') => return Ok(v.to_string()),
            V::Object(o) => match self.java_text(o)? {
                Some(t) => return Ok(t),
                None => ("Ljava/lang/Object;".to_string(), V::Object(o)),
            },
            V::Primitive(l, v) => ((l as char).to_string(), V::Primitive(l, v)),
            V::Void => return Err("void has no string representation".into()),
        };
        let name = format!("java/lang/String.valueOf({descriptor})Ljava/lang/String;");
        let m = self.jvm()?.methods.iter().position(|m| *m.name == *name).ok_or("String.valueOf not found")?;
        match self.invoke(m as u32, On::Nothing, vec![v])? {
            V::Object(0) => Ok("null".into()),
            V::Object(o) => self.java_text(o)?.ok_or_else(|| "string representation is not a String".into()),
            v => Err(format!("string representation is a {}", self.type_of(&v))),
        }
    }

    fn java_text(&self, o: i64) -> Read<Option<String>> {
        let process = self.process()?;
        Ok(self.jvm()?.java_text(o, &process.memory))
    }

    fn cast(&mut self, name: &str, v: V) -> Read<V> {
        if let Some(to) = primitive_named(name) {
            let (l, v) = self.primitive(v)?;
            return match (l, to) {
                (b'Z', b'Z') => Ok(V::Primitive(to, v)),
                (b'Z', _) | (_, b'Z') => Err(format!("{} cannot be cast to {name}", name_of(l))),
                _ => Ok(V::Primitive(to, converted(l, v, to))),
            };
        }
        let v = if let V::Primitive(l, _) = v { self.boxed(l, v)? } else { v };
        let o = self.object(v)?;
        if o != 0 && !self.is_of(o, name)? {
            let class = self.type_of(&V::Object(o));
            return Err(format!("java.lang.ClassCastException: class {class} cannot be cast to class {name}"));
        }
        Ok(V::Object(o))
    }

    /// Whether an object is of a type as it is written.
    fn is_of(&mut self, o: i64, name: &str) -> Read<bool> {
        let c = self.class_of(o)?;
        let (inner, deep) = (name.trim_end_matches("[]"), name.matches("[]").count());
        if deep == 0 {
            // A class that isn't loaded has no objects.
            let wanted = self.class(name)?.ok_or_else(|| format!("cannot find class {name}"))?;
            return Ok(self.jvm()?.is_a(c, wanted));
        }
        let descriptor = match primitive_named(inner) {
            Some(l) => (l as char).to_string(),
            None => {
                let c = self.class(inner)?.ok_or_else(|| format!("cannot find class {inner}"))?;
                format!("L{};", self.jvm()?.classes[c as usize].name)
            }
        };
        self.is_by_descriptor(c, &("[".repeat(deep) + &descriptor))
    }

    fn is_by_descriptor(&self, class: u32, descriptor: &str) -> Read<bool> {
        let jvm = self.jvm()?;
        let name = descriptor.strip_prefix('L').and_then(|d| d.strip_suffix(';')).unwrap_or(descriptor);
        if &*jvm.classes[class as usize].name == name {
            return Ok(true);
        }
        // Each loader may have one of this name.
        let is = |a: &u32| shown(&jvm.classes[*a as usize].name) == shown(name);
        if jvm.classes[class as usize].all.iter().any(is) {
            return Ok(true);
        }
        Ok(jvm.class_names.get(name).is_some_and(|a| jvm.is_a(class, *a)))
    }

    fn boxed(&mut self, l: u8, v: V) -> Read<V> {
        let class = BOXES.iter().find(|b| b.1 == l).ok_or("void cannot be boxed")?.0;
        let name = format!("{class}.valueOf({})L{class};", l as char);
        self.loads(&shown(class))?;
        let m = self.jvm()?.methods.iter().position(|m| *m.name == *name);
        let m = m.ok_or_else(|| format!("{} is not loaded yet", shown(class)))?;
        self.invoke(m as u32, On::Nothing, vec![v])
    }

    // ---- names ----

    /// The class of the method that it is evaluated in, and those around that one.
    fn around(&self) -> Read<Vec<String>> {
        let jvm = self.jvm()?;
        let own = &jvm.classes[jvm.methods[self.method as usize].class as usize].name;
        let mut all = vec![own.to_string()];
        while let Some((outer, _)) =
            all[all.len() - 1].rsplit_once('$').filter(|o| !o.0.ends_with('/') && !o.0.is_empty())
        {
            all.push(outer.to_string());
        }
        Ok(all)
    }

    /// The object that the method is on, and those around that one if its class is an inner one.
    fn objects_around(&self) -> Read<Vec<i64>> {
        let mut all: Vec<i64> = self.this.into_iter().collect();
        while let Some(o) = all.last().copied().filter(|_| all.len() < 20) {
            let c = self.class_of(o)?;
            let fields = &self.jvm()?.classes[c as usize].fields;
            let Some(name) = fields.iter().rev().find(|f| f.name.starts_with("this$")).map(|f| f.name.clone()) else {
                break;
            };
            match self.field(o, &name)? {
                Some(V::Object(outer)) if outer != 0 => all.push(outer),
                _ => break,
            }
        }
        Ok(all)
    }

    fn field(&self, o: i64, name: &str) -> Read<Option<V>> {
        let jvm = self.jvm()?;
        let class = &jvm.classes[self.class_of(o)? as usize];
        if class.element.is_some() {
            return Ok(match jvm.object(o).map(|o| &o.kind) {
                Ok(&crate::jvm::Kind::Array(n)) if name == "length" => Some(V::Primitive(b'I', n as i64)),
                _ => None,
            });
        }
        match class.fields.iter().any(|f| f.name == name) {
            true => jvm.address_in(o, name).map(|at| self.loaded(at)).transpose(),
            false => self.static_field(self.class_of(o)?, name),
        }
    }

    /// Of a class, or of one above it.
    fn static_field(&self, class: u32, name: &str) -> Read<Option<V>> {
        let jvm = self.jvm()?;
        let c = &jvm.classes[class as usize];
        let above = c.above.into_iter().chain(c.interfaces.iter().copied());
        if let Some(f) = c.statics.iter().find(|f| f.name == name) {
            if c.statics_at == 0 {
                return Err(format!("{} is not initialized yet", told(&c.name)));
            }
            return self.loaded(c.statics_at + f.at as u64).map(Some);
        }
        for a in above {
            if let Some(v) = self.static_field(a, name)? {
                return Ok(Some(v));
            }
        }
        Ok(None)
    }

    /// A loaded class by its name as it is written: with its package, or without if it is one of `java.lang`, of the same package, or of
    /// one around, or else if there is only one of this name.
    fn class(&mut self, name: &str) -> Read<Option<u32>> {
        let around = self.around()?;
        let jvm = self.jvm()?;
        let slashed = name.replace('.', "/");
        let package = around[0].rsplit_once('/').map_or(String::new(), |p| format!("{}/", p.0));
        let nested = around.iter().map(|a| format!("{a}${slashed}"));
        let named = nested.chain([format!("{package}{slashed}"), format!("java/lang/{slashed}"), slashed.clone()]);
        for n in named {
            // `Map.Entry` is `Map$Entry`.
            let mut n = n;
            loop {
                if let Some(c) = jvm.class_names.get(&*n) {
                    return Ok(Some(*c));
                }
                match n.rfind('/') {
                    Some(at) => n.replace_range(at..=at, "$"),
                    None => break,
                }
            }
        }
        let is = |c: &crate::jvm::Class| {
            c.element.is_none() && !c.is_hidden() && super::point::is_class(&shown(&c.name), name)
        };
        let mut all = (0..).zip(&jvm.classes).filter(|(_, c)| is(c)).map(|(n, _)| n);
        if let Some(found) = all.next().filter(|_| all.next().is_none()) {
            return Ok(Some(found));
        }
        // One of the JDK's that the program hasn't used yet.
        let known = self.world.jdk_classes_named(self.who.0, name);
        let whole = [name.to_string(), format!("java.lang.{name}"), format!("java.util.{name}")];
        match whole.into_iter().find(|n| known.contains(n)) {
            Some(n) => self.loads(&n).map(Some),
            None => Ok(None),
        }
    }

    /// Has the thread load a class of the JDK's.
    fn loads(&mut self, name: &str) -> Read<u32> {
        let slashed = name.replace('.', "/");
        if let Some(c) = self.jvm()?.class_names.get(&*slashed) {
            return Ok(*c);
        }
        let by = "java/lang/Class.forName(Ljava/lang/String;)Ljava/lang/Class;";
        let m = self.jvm()?.methods.iter().position(|m| *m.name == *by).ok_or("Class.forName not found")?;
        self.invoke(m as u32, On::Nothing, vec![V::Text(name.into())])?;
        self.jvm()?.class_names.get(&*slashed).copied().ok_or_else(|| format!("{name} cannot be loaded"))
    }

    fn target(&mut self, e: &Expression) -> Read<Target> {
        match e {
            Expression::Name(name) => {
                if let Some(v) = self.named(name)? {
                    return Ok(Target::Value(v));
                }
                Ok(self.class(name)?.map_or_else(|| Target::Package(name.clone()), Target::Class))
            }
            Expression::Field(on, name) => match self.target(on)? {
                Target::Value(v) => {
                    let o = self.not_null(v, name)?;
                    let v = self.field(o, name)?;
                    let class = self.type_of(&V::Object(o));
                    v.map(Target::Value).ok_or_else(|| format!("{class} has no field {name}"))
                }
                Target::Class(c) => {
                    if name == "this" {
                        for o in self.objects_around()? {
                            if self.jvm()?.is_a(self.class_of(o)?, c) {
                                return Ok(Target::Value(V::Object(o)));
                            }
                        }
                    }
                    if let Some(v) = self.static_field(c, name)? {
                        return Ok(Target::Value(v));
                    }
                    let class = self.jvm()?.classes[c as usize].name.clone();
                    if name == "class" {
                        return Err(format!("{}.class: class literals aren't supported", told(&class)));
                    }
                    match self.jvm()?.class_names.get(&*format!("{class}${name}")) {
                        Some(c) => Ok(Target::Class(*c)),
                        None => Err(format!("{} has no static field {name}", told(&class))),
                    }
                }
                Target::Package(package) => {
                    let whole = format!("{package}.{name}");
                    Ok(self.class(&whole)?.map_or(Target::Package(whole), Target::Class))
                }
            },
            e => self.value(e).map(Target::Value),
        }
    }

    /// A name by itself: one that was given, a local, or a field of the objects and the classes around.
    fn named(&mut self, name: &str) -> Read<Option<V>> {
        if let Some((_, v)) = self.names.iter().find(|n| n.0 == name) {
            return Ok(Some(match v {
                Given::Text(t) => V::Text(t.clone()),
                Given::Bytes(_) => return Err(format!("{name}: bytes cannot be used in an expression")),
                Given::Value(Value::Truth(b)) => V::Primitive(b'Z', *b as i64),
                Given::Value(Value::Char(c)) => V::Primitive(b'C', *c as i64),
                Given::Value(Value::Whole(n)) => V::Primitive(if i32::try_from(*n).is_ok() { b'I' } else { b'J' }, *n),
                Given::Value(Value::Float(f)) => V::Primitive(b'D', f.to_bits() as i64),
                Given::Value(Value::Reference(r)) => V::Object(*r),
            }));
        }
        if name == "this" {
            return self.this.map(|o| Some(V::Object(o))).ok_or_else(|| "there is no this in a static method".into());
        }
        let calls = self.world.calls(self.who);
        let here = calls.get(self.call).ok_or("thread is not in that call")?;
        if let Some(i) = here.names.iter().position(|n| n.0 == name) {
            let v = here.locals.get(here.names[i].1 as usize).copied().unwrap_or(0);
            return Ok(Some(by_descriptor(&here.descriptors[i], v)));
        }
        for o in self.objects_around()? {
            if let Some(v) = self.field(o, name)? {
                return Ok(Some(v));
            }
        }
        for c in self.around()? {
            let Some(c) = self.jvm()?.class_names.get(&*c).copied() else { continue };
            if let Some(v) = self.static_field(c, name)? {
                return Ok(Some(v));
            }
        }
        Ok(None)
    }

    // ---- calls ----

    fn calls(&mut self, on: Option<&Expression>, name: &str, given: &[Expression]) -> Read<V> {
        let Some(on) = on else {
            let given = self.all(given)?;
            for o in self.objects_around()? {
                let c = self.class_of(o)?;
                if !self.methods(&self.above(c)?, name)?.is_empty() {
                    return self.invokes(On::Object(o), &self.above(c)?, name, given);
                }
            }
            for c in self.around()? {
                let Some(c) = self.jvm()?.class_names.get(&*c).copied() else { continue };
                if !self.methods(&self.above(c)?, name)?.is_empty() {
                    return self.invokes(On::Nothing, &self.above(c)?, name, given);
                }
            }
            return Err(format!("cannot find method {name}"));
        };
        match self.target(on)? {
            Target::Value(v) => {
                if let V::Primitive(l, _) = v {
                    return Err(format!("{} has no methods", name_of(l)));
                }
                let o = self.not_null(v, &format!("{name}()"))?;
                let given = self.all(given)?;
                let c = self.class_of(o)?;
                self.invokes(On::Object(o), &self.above(c)?, name, given)
            }
            Target::Class(c) => {
                let given = self.all(given)?;
                self.invokes(On::Nothing, &self.above(c)?, name, given)
            }
            Target::Package(name) => Err(format!("cannot find symbol: {name}")),
        }
    }

    /// A class, those above it from the nearest on, and then its interfaces.
    fn above(&self, class: u32) -> Read<Vec<u32>> {
        let jvm = self.jvm()?;
        let mut all: Vec<u32> = std::iter::successors(Some(class), |c| jvm.classes[*c as usize].above).collect();
        let others = jvm.classes[class as usize].all.iter().copied().filter(|c| !all.contains(c));
        all.extend(others.collect::<Vec<_>>());
        Ok(all)
    }

    /// The methods of this name in these classes: of those with the same parameters the first class's.
    fn methods(&self, classes: &[u32], name: &str) -> Read<Vec<u32>> {
        let jvm = self.jvm()?;
        let place = |c: u32| classes.iter().position(|x| *x == c);
        let mut all: Vec<(bool, usize, u32)> = (0..)
            .zip(&jvm.methods)
            // The class first: a large program has a hundred thousand methods, and most names are longer than a look at a number.
            .filter_map(|(n, m)| Some((place(m.class)?, n, m)))
            .filter(|(_, _, m)| m.member.is_some() && parted(&m.name).1 == name)
            .map(|(place, n, m)| (m.flags & BRIDGE != 0, place, n))
            .collect();
        all.sort();
        let mut takes: Vec<&str> = vec![];
        let mut out = vec![];
        for (_, _, n) in all {
            let d = parted(&jvm.methods[n as usize].name).2;
            let d = &d[..=d.find(')').unwrap_or(0)];
            if !takes.contains(&d) {
                takes.push(d);
                out.push(n);
            }
        }
        Ok(out)
    }

    /// Whether a value can be given for a parameter of this type, with a box made or opened if that is allowed.
    fn fits(&self, v: &V, descriptor: &str, boxes: bool) -> Read<bool> {
        let to = descriptor.as_bytes()[0];
        let is_primitive = !matches!(to, b'L' | b'[');
        Ok(match (v, is_primitive) {
            (V::Void, _) => false,
            (V::Primitive(l, _), true) => widens(*l, to),
            (V::Primitive(l, _), false) => {
                let class = BOXES.iter().find(|b| b.1 == *l).and_then(|b| self.jvm().ok()?.class_names.get(b.0));
                boxes && class.is_some_and(|c| self.is_by_descriptor(*c, descriptor).unwrap_or(false))
            }
            (V::Object(0), is_primitive) => !is_primitive,
            (V::Object(_), true) => boxes && self.primitive(v.clone()).is_ok_and(|(l, _)| widens(l, to)),
            (V::Object(o), false) => self.is_by_descriptor(self.class_of(*o)?, descriptor)?,
            (V::Text(_), true) => false,
            (V::Text(_), false) => {
                let c = self.jvm()?.class_names.get("java/lang/String").ok_or("String is not loaded")?;
                self.is_by_descriptor(*c, descriptor)?
            }
        })
    }

    /// Whether whatever fits the one type fits the other.
    fn is_narrower(&self, a: &str, b: &str) -> Read<bool> {
        let is_reference = |d: &str| matches!(d.as_bytes()[0], b'L' | b'[');
        Ok(match (is_reference(a), is_reference(b)) {
            (false, false) => widens(a.as_bytes()[0], b.as_bytes()[0]),
            (true, true) => {
                let name = a.strip_prefix('L').and_then(|d| d.strip_suffix(';')).unwrap_or(a);
                let c = self.jvm()?.class_names.get(name).copied();
                a == b || b == "Ljava/lang/Object;" || c.map_or(Ok(false), |c| self.is_by_descriptor(c, b))?
            }
            _ => false,
        })
    }

    /// Chooses one of the methods of this name by what is given (JLS 15.12.2), and calls it.
    fn invokes(&mut self, on: On, classes: &[u32], name: &str, given: Vec<V>) -> Read<V> {
        let all = self.methods(classes, name)?;
        let class = told(&self.jvm()?.classes[classes[0] as usize].name);
        let shown_name = if name == "<init>" { format!("new {class}") } else { format!("{class}.{name}") };
        if all.is_empty() {
            return Err(format!("cannot find method {shown_name}"));
        }
        let takes = |e: &Self, m: u32| -> Read<Vec<String>> {
            let descriptor = parted(&e.jvm()?.methods[m as usize].name).2.to_string();
            Ok(crate::jvm::link::types(&descriptor).0.into_iter().map(String::from).collect())
        };
        // By itself, then with boxes, and then with as many as somebody likes at the end.
        for phase in 0..3 {
            let mut fit: Vec<(u32, Vec<String>)> = vec![];
            for m in &all {
                let mut types = takes(self, *m)?;
                let flags = self.jvm()?.methods[*m as usize].flags;
                if phase == 2 {
                    if flags & VARARGS == 0 || given.len() + 1 < types.len() {
                        continue;
                    }
                    let each =
                        types.pop().and_then(|t| t.strip_prefix('[').map(String::from)).ok_or("no array is last")?;
                    types.resize(given.len(), each);
                }
                let mut is = types.len() == given.len();
                for (v, t) in given.iter().zip(&types) {
                    is = is && self.fits(v, t, phase > 0)?;
                }
                if is {
                    fit.push((*m, types));
                }
            }
            let mut best: Option<(u32, Vec<String>)> = None;
            for (m, types) in fit {
                let is_better = match &best {
                    None => true,
                    Some((_, b)) => {
                        let mut is = types != *b;
                        for (a, b) in types.iter().zip(b) {
                            is = is && self.is_narrower(a, b)?;
                        }
                        is
                    }
                };
                if is_better {
                    best = Some((m, types));
                }
            }
            let Some((m, types)) = best else { continue };
            let mut ready = vec![];
            for (v, t) in given.into_iter().zip(&types) {
                ready.push(self.converts(v, t)?);
            }
            if phase == 2 {
                let own = takes(self, m)?;
                let rest = ready.split_off(own.len() - 1);
                ready.push(self.array(&own[own.len() - 1], rest)?);
            }
            let is_static = self.jvm()?.methods[m as usize].flags & STATIC != 0;
            let on = match on {
                On::Nothing if !is_static => return Err(format!("{shown_name} isn't static")),
                On::Object(_) if is_static => On::Nothing,
                on => on,
            };
            return self.invoke(m, on, ready);
        }
        let types: Vec<_> = given.iter().map(|v| self.type_of(v)).collect();
        Err(format!("no overload of {shown_name} takes ({})", types.join(", ")))
    }

    /// The value as a parameter of this type has it: it fits.
    fn converts(&mut self, v: V, descriptor: &str) -> Read<V> {
        let to = descriptor.as_bytes()[0];
        match (v, matches!(to, b'L' | b'[')) {
            (V::Primitive(l, v), true) => self.boxed(l, V::Primitive(l, v)),
            (v, true) => self.object(v).map(V::Object),
            (v, false) => self.primitive(v).map(|(l, v)| V::Primitive(to, converted(l, v, to))),
        }
    }

    /// An array for the last parameter of a method that takes as many as somebody likes.
    fn array(&mut self, descriptor: &str, all: Vec<V>) -> Read<V> {
        let list = all.len() as i64;
        let of = (self.who.0, self.who.1);
        let made = "java/lang/reflect/Array.newInstance(Ljava/lang/Class;I)Ljava/lang/Object;";
        self.loads("java.lang.reflect.Array")?;
        let m = self
            .jvm()?
            .methods
            .iter()
            .position(|m| *m.name == *made)
            .ok_or("java.lang.reflect.Array isn't loaded yet")?;
        let each = &descriptor[1..];
        let name = each.strip_prefix('L').and_then(|d| d.strip_suffix(';')).unwrap_or(each);
        let c = *self.jvm()?.class_names.get(name).ok_or("primitive numeric arrays cannot be allocated here")?;
        let process = &mut self.world.machines[of.0 as usize].processes[of.1 as usize];
        let crate::os::Program::Jvm(jvm) = &mut process.program else { return Err("there is no JVM".into()) };
        let mirror = jvm.mirror(c);
        let V::Object(array) = self.invoke(m as u32, On::Nothing, vec![V::Object(mirror), V::Primitive(b'I', list)])?
        else {
            return Err("array allocation failed".into());
        };
        for (i, v) in all.into_iter().enumerate() {
            let V::Object(o) = v else { return Err("primitive numeric arrays cannot be allocated here".into()) };
            let at = self.jvm()?.address_in(array, &i.to_string()).ok_or("no such element")?;
            self.world.change(of, at, Given::Value(Value::Reference(o)))?;
        }
        Ok(V::Object(array))
    }

    fn invoke(&mut self, method: u32, on: On, given: Vec<V>) -> Read<V> {
        let mut arguments = vec![];
        for v in given {
            match v {
                V::Primitive(l, v) => {
                    arguments.push(v);
                    arguments.extend(matches!(l, b'J' | b'D').then_some(0));
                }
                v => arguments.push(self.object(v)?),
            }
        }
        let name = self.jvm()?.methods[method as usize].name.clone();
        let (class, called, descriptor) = parted(&name);
        let called =
            if called == "<init>" { format!("new {}", shown(class)) } else { format!("{}.{called}", shown(class)) };
        let is_virtual = !matches!(on, On::New(_));
        let call = Invocation { method, on, arguments, is_virtual, alone: true, policy: Policy::default() };
        match self.world.invoke(self.who, &call) {
            Ok((Invoked::Returned(v), _)) => Ok(match (on, &descriptor[descriptor.find(')').unwrap_or(0) + 1..]) {
                (On::New(_), _) => V::Object(v),
                (_, "V") => V::Void,
                (_, d) => by_descriptor(d, v),
            }),
            Ok((Invoked::Threw(e), _)) => {
                let message = match self.field(e, "detailMessage")? {
                    Some(V::Object(m)) if m != 0 => self.java_text(m)?.map(|m| format!(": {m}")),
                    _ => None,
                };
                Err(self.type_of(&V::Object(e)) + &message.unwrap_or_default())
            }
            Err(NotInvoked::Wrong) => Err(format!("{called} can't be called with this")),
            Err(NotInvoked::NotStopped) => {
                Err(format!("{called} can't be called while the thread is waiting or within an operation"))
            }
            Err(NotInvoked::Unfinished(why)) => Err(format!(
                "{called} did not return while other threads were suspended{}",
                why.map_or(String::new(), |w| format!(": {w}"))
            )),
        }
    }
}

fn by_descriptor(descriptor: &str, v: i64) -> V {
    match descriptor.as_bytes().first() {
        None | Some(b'L' | b'[') => V::Object(v),
        Some(l) => V::Primitive(*l, v),
    }
}
