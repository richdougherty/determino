//! A method's instructions as text.

use crate::{Cond, Dex, Insn, Kind, Registers, Wrong};
use std::fmt::Write;

/// As the names of instructions have it.
fn suffix(kind: Kind) -> &'static str {
    match kind {
        Kind::Int => "",
        Kind::Wide => "-wide",
        Kind::Object => "-object",
        Kind::Boolean => "-boolean",
        Kind::Byte => "-byte",
        Kind::Char => "-char",
        Kind::Short => "-short",
    }
}

fn cond(c: Cond) -> &'static str {
    match c {
        Cond::Eq => "eq",
        Cond::Ne => "ne",
        Cond::Lt => "lt",
        Cond::Ge => "ge",
        Cond::Gt => "gt",
        Cond::Le => "le",
    }
}

/// `AddInt` is `add-int`, and `IntToLong` is `int-to-long`.
fn dashed(name: impl std::fmt::Debug) -> String {
    let mut out = String::new();
    for c in format!("{name:?}").chars() {
        if c.is_uppercase() && !out.is_empty() {
            out.push('-');
        }
        out.extend(c.to_lowercase());
    }
    out.replace("from-int", "rsub-int")
}

fn braced(with: Registers) -> String {
    let all: Vec<String> = with.all().iter().map(|r| format!("v{r}")).collect();
    format!("{{{}}}", all.join(", "))
}

impl Dex {
    /// `LT;.p:I`, and `LT;.m:(I)V` for a method.
    pub fn field_text(&self, field: u32) -> Result<String, Wrong> {
        let Some(f) = self.fields.get(field as usize) else {
            return crate::wrong(format!("no field {field} in a DEX file"));
        };
        Ok(format!("{}.{}:{}", self.descriptor(f.class as u32)?, self.name(f.name)?, self.descriptor(f.ty as u32)?))
    }

    pub fn method_text(&self, method: u32) -> Result<String, Wrong> {
        let Some(m) = self.methods.get(method as usize) else {
            return crate::wrong(format!("no method {method} in a DEX file"));
        };
        Ok(format!("{}.{}:{}", self.descriptor(m.class as u32)?, self.name(m.name)?, self.method_type(m.proto as u32)?))
    }

    /// One instruction: its name without what only says how it is written, its registers, and the names of what it names.
    pub fn text(&self, insn: &Insn) -> Result<String, Wrong> {
        use Insn::*;
        Ok(match insn {
            Nop => "nop".into(),
            Data => "data".into(),
            Move { kind, to, from } => format!("move{} v{to}, v{from}", suffix(*kind)),
            MoveResult { kind, to } => format!("move-result{} v{to}", suffix(*kind)),
            MoveException { to } => format!("move-exception v{to}"),
            ReturnVoid => "return-void".into(),
            Return { kind, from } => format!("return{} v{from}", suffix(*kind)),
            Const { to, value } => format!("const v{to}, {value}"),
            ConstWide { to, value } => format!("const-wide v{to}, {value}"),
            ConstString { to, string } => {
                let mut text = String::new();
                for c in char::decode_utf16(self.units(*string)?) {
                    match c {
                        Ok(c) if (' '..='~').contains(&c) => text.push(c),
                        Ok(c) => write!(text, "<{:x}>", c as u32).unwrap(),
                        Err(half) => write!(text, "<{:x}>", half.unpaired_surrogate()).unwrap(),
                    }
                }
                format!("const-string v{to}, \"{text}\"")
            }
            ConstClass { to, ty } => format!("const-class v{to}, {}", self.descriptor(*ty)?),
            ConstMethodHandle { to, handle } => format!("const-method-handle v{to}, {handle}"),
            ConstMethodType { to, proto } => format!("const-method-type v{to}, {}", self.method_type(*proto)?),
            MonitorEnter(r) => format!("monitor-enter v{r}"),
            MonitorExit(r) => format!("monitor-exit v{r}"),
            CheckCast { of, ty } => format!("check-cast v{of}, {}", self.descriptor(*ty)?),
            InstanceOf { to, of, ty } => format!("instance-of v{to}, v{of}, {}", self.descriptor(*ty)?),
            ArrayLength { to, array } => format!("array-length v{to}, v{array}"),
            NewInstance { to, ty } => format!("new-instance v{to}, {}", self.descriptor(*ty)?),
            NewArray { to, length, ty } => format!("new-array v{to}, v{length}, {}", self.descriptor(*ty)?),
            FilledNewArray { ty, with } => format!("filled-new-array {}, {}", braced(*with), self.descriptor(*ty)?),
            FillArrayData { array, size, data } => {
                format!("fill-array-data v{array}, {} of {size}", data.len() / (*size).max(1) as usize)
            }
            Throw(r) => format!("throw v{r}"),
            Goto(to) => format!("goto {to:04x}"),
            Switch { of, cases } => {
                let cases: Vec<String> = cases.iter().map(|(key, to)| format!("{key}: {to:04x}")).collect();
                format!("switch v{of}, {{{}}}", cases.join(", "))
            }
            If { cond: c, a, b, to } => format!("if-{} v{a}, v{b}, {to:04x}", cond(*c)),
            IfZero { cond: c, a, to } => format!("if-{}z v{a}, {to:04x}", cond(*c)),
            ArrayGet { kind, to, array, index } => format!("aget{} v{to}, v{array}, v{index}", suffix(*kind)),
            ArrayPut { kind, from, array, index } => format!("aput{} v{from}, v{array}, v{index}", suffix(*kind)),
            Get { kind, to, object, field } => {
                format!("iget{} v{to}, v{object}, {}", suffix(*kind), self.field_text(*field)?)
            }
            Put { kind, from, object, field } => {
                format!("iput{} v{from}, v{object}, {}", suffix(*kind), self.field_text(*field)?)
            }
            StaticGet { kind, to, field } => format!("sget{} v{to}, {}", suffix(*kind), self.field_text(*field)?),
            StaticPut { kind, from, field } => format!("sput{} v{from}, {}", suffix(*kind), self.field_text(*field)?),
            Insn::Invoke { how, method, with } => {
                let how = match how {
                    crate::Invoke::Virtual => "virtual",
                    crate::Invoke::Super => "super",
                    crate::Invoke::Direct => "direct",
                    crate::Invoke::Static => "static",
                    crate::Invoke::Interface => "interface",
                };
                format!("invoke-{how} {}, {}", braced(*with), self.method_text(*method)?)
            }
            InvokePolymorphic { method, proto, with } => {
                format!(
                    "invoke-polymorphic {}, {}, {}",
                    braced(*with),
                    self.method_text(*method)?,
                    self.method_type(*proto)?
                )
            }
            InvokeCustom { site, with } => format!("invoke-custom {}, {site}", braced(*with)),
            Insn::Unary { what, to, from } => format!("{} v{to}, v{from}", dashed(what)),
            Insn::Binary { what, to, a, b } => format!("{} v{to}, v{a}, v{b}", dashed(what)),
            BinaryNumber { what, to, a, b } => format!("{} v{to}, v{a}, {b}", dashed(what)),
        })
    }
}

/// Each class with its members and their instructions, a line each.
pub fn list(dex: &Dex, out: &mut String) -> Result<(), Wrong> {
    for c in &dex.classes {
        line(out, format!("class {} {:#06x}", dex.descriptor(c.ty)?, c.flags));
        for f in c.statics.iter().chain(&c.fields) {
            line(out, format!(" field {} {:#06x}", dex.field_text(f.id)?, f.flags));
        }
        for m in c.direct.iter().chain(&c.virtuals) {
            line(out, format!(" method {} {:#06x}", dex.method_text(m.id)?, m.flags));
            let Some(code) = &m.code else { continue };
            line(out, format!("  registers {} {} {}", code.registers, code.arguments, code.out));
            for (at, insn) in crate::decode(&code.units)? {
                line(out, format!("  {at:04x} {}", dex.text(&insn)?));
            }
            for t in &code.tries {
                let mut all = vec![];
                for h in &t.handlers {
                    let ty = h.ty.map_or(Ok("<any>".into()), |t| dex.descriptor(t))?;
                    all.push(format!("{ty} {:04x}", h.at));
                }
                line(out, format!("  try {:04x} {:04x} {}", t.from, t.from + t.count as u32, all.join(", ")));
            }
            for (at, n) in &code.lines {
                line(out, format!("  line {at:04x} {n}"));
            }
        }
    }
    Ok(())
}

fn line(out: &mut String, text: String) {
    out.push_str(&text);
    out.push('\n');
}
