//! From Rust's values to plain ones of JavaScript, and back.

use determino::drive::change::Given;
use determino::drive::expressions::Named;
use determino::drive::{Value, Who};
use determino::guest::Stop;
use js_sys::{Array, BigInt, Error, Object, Reflect, Uint8Array};
use std::collections::BTreeMap;
use wasm_bindgen::prelude::*;

pub type Result<T> = std::result::Result<T, JsValue>;

pub fn wrong(s: impl AsRef<str>) -> JsValue {
    Error::new(s.as_ref()).into()
}

/// The program did what isn't modelled, or something wrong with native memory: told from other errors by its name.
pub fn stopped(s: Stop) -> JsValue {
    let e = Error::new(&s.0);
    e.set_name(if s.is_an_error_of_the_program() { "NativeMemoryError" } else { "NotModelled" });
    e.into()
}

/// A plain object with these fields.
pub fn object<const N: usize>(fields: [(&str, JsValue); N]) -> JsValue {
    let o = Object::new();
    for (name, v) in fields {
        Reflect::set(&o, &name.into(), &v).expect("a new object takes any field");
    }
    o.into()
}

pub fn list<T: Into<JsValue>>(all: impl IntoIterator<Item = T>) -> JsValue {
    all.into_iter().map(Into::into).collect::<Array>().into()
}

/// A number, if JavaScript's has room for it.
pub fn whole(n: i64) -> JsValue {
    const MOST: i64 = (1 << 53) - 1;
    if (-MOST..=MOST).contains(&n) {
        (n as f64).into()
    } else {
        BigInt::from(n).into()
    }
}

/// The same as JSON.parse of its text, but whole numbers that a double can't hold are BigInts, and not rounded.
pub fn json(v: &serde_json::Value) -> JsValue {
    use serde_json::Value;
    match v {
        Value::Null => JsValue::NULL,
        Value::Bool(b) => (*b).into(),
        Value::Number(n) => match (n.as_i64(), n.as_u64()) {
            (Some(n), _) => whole(n),
            (_, Some(n)) => BigInt::from(n).into(),
            _ => n.as_f64().into(),
        },
        Value::String(s) => s.into(),
        Value::Array(all) => all.iter().map(json).collect::<Array>().into(),
        Value::Object(all) => {
            let o = Object::new();
            for (name, v) in all {
                Reflect::set(&o, &name.into(), &json(v)).expect("a new object takes any field");
            }
            o.into()
        }
    }
}

/// A thread's number, `0/0/1`: machine, process, thread.
pub fn id((m, p, t): Who) -> JsValue {
    format!("{m}/{p}/{t}").into()
}

pub fn who(id: &str) -> Result<Who> {
    match id.parse() {
        Ok(determino::world::Step::Thread(m, p, t)) => Ok((m, p, t)),
        _ => Err(wrong(format!("no thread is written {id:?}: it is machine/process/thread, such as 0/0/1"))),
    }
}

/// `{kind, value}`; a reference's value is where the object is, and 0 is null.
pub fn value(v: Value) -> JsValue {
    let (kind, v) = match v {
        Value::Truth(b) => ("boolean", b.into()),
        Value::Char(c) => ("char", String::from_utf16_lossy(&[c]).into()),
        Value::Whole(n) => ("integer", whole(n)),
        Value::Float(f) => ("float", f.into()),
        Value::Reference(r) => ("reference", whole(r)),
    };
    object([("kind", kind.into()), ("value", v)])
}

pub fn given(v: &JsValue) -> Result<Given> {
    if let Some(b) = v.as_bool() {
        return Ok(Given::Value(Value::Truth(b)));
    }
    if let Some(s) = v.as_string() {
        return Ok(Given::Text(s));
    }
    if v.is_null() {
        return Ok(Given::Value(Value::Reference(0)));
    }
    if let Some(n) = v.as_f64() {
        let is_whole = n.fract() == 0.0 && n.abs() < 9e15;
        return Ok(Given::Value(if is_whole { Value::Whole(n as i64) } else { Value::Float(n) }));
    }
    let n = i64::try_from(v.clone()).map_err(|_| wrong("a value is a number, a text, true, false or null"))?;
    Ok(Given::Value(Value::Whole(n)))
}

/// What a name in an expression stands for: a value, an object of the program's, or `{slot, descriptor}` of the call.
pub fn named(v: &JsValue) -> Result<Named> {
    let number = |name| option(v, name).and_then(|n| n.as_f64());
    if let Some(slot) = number("slot") {
        if slot.fract() != 0.0 || !(0.0..=65535.0).contains(&slot) {
            return Err(wrong(format!("{slot} is not the number of a slot")));
        }
        return Ok(Named::Slot(slot as u16, text(v, "descriptor")?.unwrap_or_default()));
    }
    Ok(Named::Value(match number("address") {
        Some(at) => Given::Value(Value::Reference(at as i64)),
        None => given(v)?,
    }))
}

/// A field of an object of options; none if it is undefined or null.
pub fn option(of: &JsValue, name: &str) -> Option<JsValue> {
    if !of.is_object() {
        return None;
    }
    Reflect::get(of, &name.into()).ok().filter(|v| !v.is_undefined() && !v.is_null())
}

pub fn text(of: &JsValue, name: &str) -> Result<Option<String>> {
    let read = |v: JsValue| v.as_string().ok_or_else(|| wrong(format!("{name} is a text")));
    option(of, name).map(read).transpose()
}

pub fn truth(of: &JsValue, name: &str) -> Result<Option<bool>> {
    let read = |v: JsValue| v.as_bool().ok_or_else(|| wrong(format!("{name} is true or false")));
    option(of, name).map(read).transpose()
}

pub fn number(of: &JsValue, name: &str) -> Result<Option<f64>> {
    let read =
        |v: JsValue| v.as_f64().filter(|n| *n >= 0.0).ok_or_else(|| wrong(format!("{name} is a number from 0 on")));
    option(of, name).map(read).transpose()
}

pub fn texts(of: &JsValue, name: &str) -> Result<Vec<String>> {
    let Some(all) = option(of, name) else { return Ok(vec![]) };
    let is_not = || wrong(format!("{name} is a list of texts"));
    all.dyn_into::<Array>().map_err(|_| is_not())?.iter().map(|v| v.as_string().ok_or_else(is_not)).collect()
}

pub fn numbers(of: &JsValue, name: &str) -> Result<Vec<f64>> {
    let Some(all) = option(of, name) else { return Ok(vec![]) };
    let is_not = || wrong(format!("{name} is a list of numbers"));
    all.dyn_into::<Array>().map_err(|_| is_not())?.iter().map(|v| v.as_f64().ok_or_else(is_not)).collect()
}

/// The fields of an object and their values.
pub fn fields(of: &JsValue, name: &str) -> Vec<(String, JsValue)> {
    let Some(all) = option(of, name).and_then(|o| o.dyn_into::<Object>().ok()) else { return vec![] };
    let pair = |e: JsValue| {
        let e: Array = e.unchecked_into();
        (e.get(0).as_string().unwrap_or_default(), e.get(1))
    };
    Object::entries(&all).iter().map(pair).collect()
}

/// Files by their paths: `{"Till.class": Uint8Array}`.
pub fn files(of: &JsValue, name: &str) -> Result<BTreeMap<String, Vec<u8>>> {
    let bytes = |(path, v): (String, JsValue)| match v.dyn_into::<Uint8Array>() {
        Ok(b) => Ok((path, b.to_vec())),
        Err(v) => {
            v.as_string().map(|t| (path.clone(), t.into_bytes())).ok_or_else(|| wrong(format!("{path}: no bytes")))
        }
    };
    fields(of, name).into_iter().map(bytes).collect()
}
