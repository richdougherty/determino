//! The file: its tables of names, and its classes.

use crate::{wrong, Wrong};

/// No number, where there could be one.
const NONE: u32 = u32::MAX;

/// A place in the file's bytes.
struct In<'a> {
    all: &'a [u8],
    at: usize,
}

impl<'a> In<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8], Wrong> {
        let bytes = self.at.checked_add(n).and_then(|end| self.all.get(self.at..end));
        let Some(bytes) = bytes else { return wrong(format!("a DEX file that ends before {} + {n}", self.at)) };
        self.at += n;
        Ok(bytes)
    }

    fn u1(&mut self) -> Result<u8, Wrong> {
        Ok(self.take(1)?[0])
    }

    fn u2(&mut self) -> Result<u16, Wrong> {
        self.take(2).map(|b| u16::from_le_bytes([b[0], b[1]]))
    }

    fn u4(&mut self) -> Result<u32, Wrong> {
        self.take(4).map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    /// Seven bits in each byte, the lowest first.
    fn leb(&mut self) -> Result<u32, Wrong> {
        let mut value = 0;
        for shift in (0..35).step_by(7) {
            let b = self.u1()?;
            value |= ((b & 0x7f) as u32) << shift;
            if b < 0x80 {
                return Ok(value);
            }
        }
        wrong("a number in a DEX file that has more than five bytes")
    }

    fn signed_leb(&mut self) -> Result<i32, Wrong> {
        let mut value = 0;
        for shift in (0..35).step_by(7) {
            let b = self.u1()?;
            value |= ((b & 0x7f) as i32) << shift;
            if b < 0x80 {
                return Ok(if b & 0x40 != 0 && shift < 25 { value | -1 << (shift + 7) } else { value });
            }
        }
        wrong("a number in a DEX file that has more than five bytes")
    }

    /// One more than the number, so that 0 is none.
    fn leb_or_none(&mut self) -> Result<Option<u32>, Wrong> {
        Ok(self.leb()?.checked_sub(1))
    }

    /// So many bytes of a number, the lowest first, and the others as its sign says, if it has one.
    fn number(&mut self, size: usize, is_signed: bool) -> Result<i64, Wrong> {
        let bytes = self.take(size)?;
        let value = bytes.iter().rev().fold(0u64, |n, b| n << 8 | *b as u64);
        let above = 64 - 8 * size as u32;
        Ok(if is_signed { (value << above) as i64 >> above } else { value as i64 })
    }
}

/// What a method takes and gives.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Proto {
    /// One letter for each, where all references have an L, the result first.
    pub shorty: u32,
    pub result: u32,
    pub arguments: Vec<u16>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct FieldId {
    pub class: u16,
    pub ty: u16,
    pub name: u32,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct MethodId {
    pub class: u16,
    pub proto: u16,
    pub name: u32,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum HandleKind {
    StaticPut,
    StaticGet,
    InstancePut,
    InstanceGet,
    InvokeStatic,
    InvokeInstance,
    InvokeConstructor,
    InvokeDirect,
    InvokeInterface,
}

/// Of a field or a method, by its number.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct MethodHandle {
    pub kind: HandleKind,
    pub member: u16,
}

/// What a static field begins with, what an annotation says, or what an `invoke-custom` is given.
#[derive(Clone, PartialEq, Debug)]
pub enum Value {
    Byte(i8),
    Short(i16),
    Char(u16),
    Int(i32),
    Long(i64),
    Float(f32),
    Double(f64),
    MethodType(u32),
    MethodHandle(u32),
    String(u32),
    Type(u32),
    Field(u32),
    Method(u32),
    Enum(u32),
    Array(Vec<Value>),
    /// Its type, and each name with what it says.
    Annotation(u32, Vec<(u32, Value)>),
    Null,
    Boolean(bool),
}

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Visible {
    AtBuild,
    AtRuntime,
    /// To the runtime alone, which reads what class files have attributes for: `dalvik/annotation`.
    System,
}

#[derive(Clone, PartialEq, Debug)]
pub struct Annotation {
    pub visible: Visible,
    pub ty: u32,
    pub says: Vec<(u32, Value)>,
}

#[derive(Clone, PartialEq, Debug)]
pub struct Field {
    /// Which of [`Dex::fields`].
    pub id: u32,
    pub flags: u32,
    pub annotations: Vec<Annotation>,
}

#[derive(Clone, PartialEq, Debug)]
pub struct Method {
    /// Which of [`Dex::methods`].
    pub id: u32,
    pub flags: u32,
    /// None if it is native or abstract.
    pub code: Option<Code>,
    pub annotations: Vec<Annotation>,
    /// Of each argument, if any has one.
    pub of_arguments: Vec<Vec<Annotation>>,
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Code {
    pub registers: u16,
    /// The last of them have the arguments.
    pub arguments: u16,
    /// Of the calls in it, the most that one has.
    pub out: u16,
    pub units: Vec<u16>,
    pub tries: Vec<Try>,
    /// Where a source line begins: the unit, and the line.
    pub lines: Vec<(u32, u32)>,
    /// The arguments' names, if they are kept.
    pub names: Vec<Option<u32>>,
}

/// So many units from that one on.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Try {
    pub from: u32,
    pub count: u16,
    /// The first that fits is taken.
    pub handlers: Vec<Handler>,
}

/// The type is none if it takes all.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct Handler {
    pub ty: Option<u32>,
    pub at: u32,
}

#[derive(Clone, PartialEq, Debug)]
pub struct Class {
    pub ty: u32,
    pub flags: u32,
    pub above: Option<u32>,
    pub interfaces: Vec<u16>,
    pub source: Option<u32>,
    pub annotations: Vec<Annotation>,
    pub statics: Vec<Field>,
    /// What the first of the static fields begin with; the others are 0.
    pub values: Vec<Value>,
    pub fields: Vec<Field>,
    /// Static ones, private ones and constructors.
    pub direct: Vec<Method>,
    pub virtuals: Vec<Method>,
}

impl Class {
    /// All in the order of their numbers, which is that of ART 17.
    pub fn methods(&self) -> Vec<&Method> {
        let mut all: Vec<_> = self.direct.iter().chain(&self.virtuals).collect();
        all.sort_by_key(|m| m.id);
        all
    }
}

/// A whole file. Everything names everything else by numbers in these tables.
pub struct Dex {
    /// 35 to 41.
    pub version: u32,
    /// The file that it was in. Nothing if nobody said.
    pub place: String,
    bytes: Vec<u8>,
    /// Where each begins.
    strings: Vec<u32>,
    /// The string that is its descriptor.
    pub types: Vec<u32>,
    pub protos: Vec<Proto>,
    pub fields: Vec<FieldId>,
    pub methods: Vec<MethodId>,
    pub classes: Vec<Class>,
    pub handles: Vec<MethodHandle>,
    /// What each `invoke-custom` is linked by: the bootstrap method's handle, the name, the type, and what else it is given.
    pub call_sites: Vec<Vec<Value>>,
}

/// How many it has, and where.
type Table = (u32, u32);

struct Header {
    strings: Table,
    types: Table,
    protos: Table,
    fields: Table,
    methods: Table,
    classes: Table,
    map: u32,
}

impl Dex {
    pub fn read(bytes: &[u8]) -> Result<Dex, Wrong> {
        let version = match bytes {
            [b'd', b'e', b'x', b'\n', digits @ .., 0] | [b'd', b'e', b'x', b'\n', digits @ ..] if digits.len() > 3 => {
                let digits = std::str::from_utf8(&digits[..3]).ok();
                digits.and_then(|d| d.parse().ok())
            }
            _ => None,
        };
        let Some(version) = version else { return wrong("a file that isn't a DEX file") };
        if !(35..=41).contains(&version) {
            return wrong(format!("a DEX file of version {version}: read are 35 to 41"));
        }
        if version == 41 {
            // Several can be in one file, with offsets from the first one's beginning; alone it is like the earlier ones.
            let mut r = In { all: bytes, at: 112 };
            let (all, at) = (r.u4()?, r.u4()?);
            if (all as usize, at) != (bytes.len(), 0) {
                return wrong("several DEX files in one");
            }
        }
        let mut dex = Dex {
            place: String::new(),
            version,
            bytes: bytes.to_vec(),
            strings: vec![],
            types: vec![],
            protos: vec![],
            fields: vec![],
            methods: vec![],
            classes: vec![],
            handles: vec![],
            call_sites: vec![],
        };
        let header = dex.header()?;
        dex.strings = dex.table(header.strings, |r| r.u4())?;
        dex.types = dex.table(header.types, |r| r.u4())?;
        dex.protos = dex.table(header.protos, |r| {
            let (shorty, result, at) = (r.u4()?, r.u4()?, r.u4()?);
            Ok(Proto { shorty, result, arguments: types_at(r.all, at)? })
        })?;
        dex.fields = dex.table(header.fields, |r| Ok(FieldId { class: r.u2()?, ty: r.u2()?, name: r.u4()? }))?;
        dex.methods = dex.table(header.methods, |r| Ok(MethodId { class: r.u2()?, proto: r.u2()?, name: r.u4()? }))?;
        for (kind, table) in dex.table_at(header.map)? {
            match kind {
                CALL_SITES => {
                    dex.call_sites = dex.table(table, |r| {
                        let at = r.u4()? as usize;
                        values(&mut In { all: r.all, at })
                    })?
                }
                METHOD_HANDLES => dex.handles = dex.table(table, handle)?,
                _ => {}
            }
        }
        dex.classes = dex.table(header.classes, class)?;
        Ok(dex)
    }

    /// The Adler-32 that the file says it has.
    /// The SHA-1 that stands in its head, as hexadecimal digits.
    pub fn from_file(self, place: String) -> Dex {
        Dex { place, ..self }
    }

    pub fn signature(&self) -> String {
        self.bytes.get(12..32).unwrap_or(&[]).iter().map(|b| format!("{b:02x}")).collect()
    }

    pub fn checksum(&self) -> u32 {
        self.bytes.get(8..12).map_or(0, |b| u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }

    fn header(&self) -> Result<Header, Wrong> {
        let mut r = In { all: &self.bytes, at: 40 };
        if r.u4()? != 0x1234_5678 {
            return wrong("a DEX file whose numbers have their highest bytes first");
        }
        r.take(8)?;
        let map = r.u4()?;
        let mut two = || Ok((r.u4()?, r.u4()?));
        let [strings, types, protos, fields, methods, classes] = [two()?, two()?, two()?, two()?, two()?, two()?];
        Ok(Header { strings, types, protos, fields, methods, classes, map })
    }

    fn table<T>(&self, of: Table, one: impl Fn(&mut In) -> Result<T, Wrong>) -> Result<Vec<T>, Wrong> {
        let mut r = In { all: &self.bytes, at: of.1 as usize };
        (0..of.0).map(|_| one(&mut r)).collect()
    }

    /// The map of the file: each kind of thing that it has, and its table.
    fn table_at(&self, at: u32) -> Result<Vec<(u16, Table)>, Wrong> {
        let mut r = In { all: &self.bytes, at: at as usize };
        let count = r.u4()?;
        let one = |r: &mut In| {
            let kind = r.u2()?;
            r.u2()?;
            Ok((kind, (r.u4()?, r.u4()?)))
        };
        (0..count).map(|_| one(&mut r)).collect()
    }

    pub fn strings(&self) -> u32 {
        self.strings.len() as u32
    }

    /// A String as Java has it, which may hold half of a pair of surrogates.
    pub fn units(&self, string: u32) -> Result<Vec<u16>, Wrong> {
        let Some(at) = self.strings.get(string as usize) else {
            return wrong(format!("no string {string} in a DEX file"));
        };
        let mut r = In { all: &self.bytes, at: *at as usize };
        let count = r.leb()?;
        let mut out = Vec::new();
        loop {
            let a = r.u1()? as u16;
            let mut low = || Ok(r.u1()? as u16 & 0x3f);
            out.push(match a >> 4 {
                0 if a == 0 => break,
                0..=7 => a,
                12 | 13 => (a & 0x1f) << 6 | low()?,
                14 => (a & 0xf) << 12 | low()? << 6 | low()?,
                _ => return wrong(format!("string {string} of a DEX file has a byte {a:#x}")),
            });
        }
        if out.len() != count as usize {
            return wrong(format!("string {string} of a DEX file has {} characters and says {count}", out.len()));
        }
        Ok(out)
    }

    /// As [`Dex::units`], for a name: those have no halves.
    pub fn name(&self, string: u32) -> Result<String, Wrong> {
        self.units(string).map(|u| String::from_utf16_lossy(&u))
    }

    /// A type's descriptor.
    pub fn descriptor(&self, ty: u32) -> Result<String, Wrong> {
        match self.types.get(ty as usize) {
            Some(s) => self.name(*s),
            None => wrong(format!("no type {ty} in a DEX file")),
        }
    }

    /// As class files have it: `(ILjava/lang/String;)V`.
    pub fn method_type(&self, proto: u32) -> Result<String, Wrong> {
        let Some(p) = self.protos.get(proto as usize) else {
            return wrong(format!("no method type {proto} in a DEX file"));
        };
        let mut out = String::from("(");
        for a in &p.arguments {
            out += &self.descriptor(*a as u32)?;
        }
        Ok(out + ")" + &self.descriptor(p.result)?)
    }
}

const CALL_SITES: u16 = 7;
const METHOD_HANDLES: u16 = 8;

fn types_at(all: &[u8], at: u32) -> Result<Vec<u16>, Wrong> {
    if at == 0 {
        return Ok(vec![]);
    }
    let mut r = In { all, at: at as usize };
    let count = r.u4()?;
    (0..count).map(|_| r.u2()).collect()
}

fn handle(r: &mut In) -> Result<MethodHandle, Wrong> {
    let kind = match r.u2()? {
        0 => HandleKind::StaticPut,
        1 => HandleKind::StaticGet,
        2 => HandleKind::InstancePut,
        3 => HandleKind::InstanceGet,
        4 => HandleKind::InvokeStatic,
        5 => HandleKind::InvokeInstance,
        6 => HandleKind::InvokeConstructor,
        7 => HandleKind::InvokeDirect,
        8 => HandleKind::InvokeInterface,
        other => return wrong(format!("a method handle of the kind {other}")),
    };
    r.u2()?;
    let member = r.u2()?;
    r.u2()?;
    Ok(MethodHandle { kind, member })
}

fn values(r: &mut In) -> Result<Vec<Value>, Wrong> {
    let count = r.leb()?;
    (0..count).map(|_| value(r)).collect()
}

fn value(r: &mut In) -> Result<Value, Wrong> {
    let first = r.u1()?;
    let (kind, more) = (first & 0x1f, first >> 5);
    let size = more as usize + 1;
    let fits = |most: usize| {
        if size <= most {
            Ok(())
        } else {
            wrong(format!("a value of {size} bytes of the kind {kind:#x}"))
        }
    };
    Ok(match kind {
        0x00 => fits(1).and(r.number(size, true)).map(|n| Value::Byte(n as i8))?,
        0x02 => fits(2).and(r.number(size, true)).map(|n| Value::Short(n as i16))?,
        0x03 => fits(2).and(r.number(size, false)).map(|n| Value::Char(n as u16))?,
        0x04 => fits(4).and(r.number(size, true)).map(|n| Value::Int(n as i32))?,
        0x06 => r.number(size, true).map(Value::Long)?,
        // The bytes that are left out are the lowest ones.
        0x10 => {
            fits(4)?;
            Value::Float(f32::from_bits((r.number(size, false)? as u32) << (32 - 8 * size)))
        }
        0x11 => Value::Double(f64::from_bits((r.number(size, false)? as u64) << (64 - 8 * size))),
        0x15..=0x1b => {
            fits(4)?;
            let n = r.number(size, false)? as u32;
            match kind {
                0x15 => Value::MethodType(n),
                0x16 => Value::MethodHandle(n),
                0x17 => Value::String(n),
                0x18 => Value::Type(n),
                0x19 => Value::Field(n),
                0x1a => Value::Method(n),
                _ => Value::Enum(n),
            }
        }
        0x1c => Value::Array(values(r)?),
        0x1d => {
            let (ty, says) = said(r)?;
            Value::Annotation(ty, says)
        }
        0x1e => Value::Null,
        0x1f => Value::Boolean(more != 0),
        other => return wrong(format!("a value of the kind {other:#x}")),
    })
}

fn said(r: &mut In) -> Result<(u32, Vec<(u32, Value)>), Wrong> {
    let (ty, count) = (r.leb()?, r.leb()?);
    Ok((ty, (0..count).map(|_| Ok((r.leb()?, value(r)?))).collect::<Result<_, Wrong>>()?))
}

/// A set of them: a list of where each is.
fn annotations(all: &[u8], at: u32) -> Result<Vec<Annotation>, Wrong> {
    if at == 0 {
        return Ok(vec![]);
    }
    let mut r = In { all, at: at as usize };
    let count = r.u4()?;
    let mut out = vec![];
    for _ in 0..count {
        let mut r = In { all, at: r.u4()? as usize };
        let visible = match r.u1()? {
            0 => Visible::AtBuild,
            1 => Visible::AtRuntime,
            2 => Visible::System,
            other => return wrong(format!("an annotation with the visibility {other}")),
        };
        let (ty, says) = said(&mut r)?;
        out.push(Annotation { visible, ty, says });
    }
    Ok(out)
}

fn class(r: &mut In) -> Result<Class, Wrong> {
    let (ty, flags, above, interfaces) = (r.u4()?, r.u4()?, r.u4()?, r.u4()?);
    let (source, annotated, data, values_at) = (r.u4()?, r.u4()?, r.u4()?, r.u4()?);
    let all = r.all;
    let some = |n: u32| (n != NONE).then_some(n);
    let mut class = Class {
        ty,
        flags,
        above: some(above),
        interfaces: types_at(all, interfaces)?,
        source: some(source),
        annotations: vec![],
        statics: vec![],
        values: if values_at == 0 { vec![] } else { values(&mut In { all, at: values_at as usize })? },
        fields: vec![],
        direct: vec![],
        virtuals: vec![],
    };
    if data != 0 {
        let mut r = In { all, at: data as usize };
        let counts = [r.leb()?, r.leb()?, r.leb()?, r.leb()?];
        class.statics = fields(&mut r, counts[0])?;
        class.fields = fields(&mut r, counts[1])?;
        class.direct = methods(&mut r, counts[2])?;
        class.virtuals = methods(&mut r, counts[3])?;
    }
    if annotated != 0 {
        annotate(&mut class, &mut In { all, at: annotated as usize })?;
    }
    Ok(class)
}

/// Each number but the first is given by how much higher it is than the one before.
fn fields(r: &mut In, count: u32) -> Result<Vec<Field>, Wrong> {
    let mut id = 0u32;
    let mut one = || {
        id = id.wrapping_add(r.leb()?);
        Ok(Field { id, flags: r.leb()?, annotations: vec![] })
    };
    (0..count).map(|_| one()).collect()
}

fn methods(r: &mut In, count: u32) -> Result<Vec<Method>, Wrong> {
    let mut id = 0u32;
    let mut one = || {
        id = id.wrapping_add(r.leb()?);
        let (flags, at) = (r.leb()?, r.leb()? as usize);
        let code = if at == 0 { None } else { Some(code(&mut In { all: r.all, at })?) };
        Ok(Method { id, flags, code, annotations: vec![], of_arguments: vec![] })
    };
    (0..count).map(|_| one()).collect()
}

fn annotate(class: &mut Class, r: &mut In) -> Result<(), Wrong> {
    let all = r.all;
    class.annotations = annotations(all, r.u4()?)?;
    let [of_fields, of_methods, of_arguments] = [r.u4()?, r.u4()?, r.u4()?];
    for _ in 0..of_fields {
        let (id, at) = (r.u4()?, r.u4()?);
        if let Some(f) = class.statics.iter_mut().chain(&mut class.fields).find(|f| f.id == id) {
            f.annotations = annotations(all, at)?;
        }
    }
    for n in 0..of_methods as u64 + of_arguments as u64 {
        let (id, at) = (r.u4()?, r.u4()?);
        let Some(m) = class.direct.iter_mut().chain(&mut class.virtuals).find(|m| m.id == id) else { continue };
        if n < of_methods as u64 {
            m.annotations = annotations(all, at)?;
        } else {
            let mut r = In { all, at: at as usize };
            let count = r.u4()?;
            m.of_arguments = (0..count).map(|_| annotations(all, r.u4()?)).collect::<Result<_, _>>()?;
        }
    }
    Ok(())
}

fn code(r: &mut In) -> Result<Code, Wrong> {
    let [registers, arguments, out, tries] = [r.u2()?, r.u2()?, r.u2()?, r.u2()?];
    let (told, count) = (r.u4()?, r.u4()? as usize);
    let units = r.take(2 * count)?.chunks_exact(2).map(|b| u16::from_le_bytes([b[0], b[1]])).collect();
    if tries > 0 && count % 2 == 1 {
        r.u2()?;
    }
    let of = (0..tries).map(|_| Ok((r.u4()?, r.u2()?, r.u2()?))).collect::<Result<Vec<_>, Wrong>>()?;
    let lists = r.at;
    let handlers = |offset: u16| {
        let mut r = In { all: r.all, at: lists + offset as usize };
        let count = r.signed_leb()?;
        let mut out = vec![];
        for _ in 0..count.unsigned_abs() {
            out.push(Handler { ty: Some(r.leb()?), at: r.leb()? });
        }
        // None or fewer: and one for all.
        if count <= 0 {
            out.push(Handler { ty: None, at: r.leb()? });
        }
        Ok(out)
    };
    let one = |(from, count, offset)| Ok(Try { from, count, handlers: handlers(offset)? });
    let tries = of.into_iter().map(one).collect::<Result<_, Wrong>>()?;
    let (lines, names) =
        if told == 0 { (vec![], vec![]) } else { told_lines(&mut In { all: r.all, at: told as usize })? };
    Ok(Code { registers, arguments, out, units, tries, lines, names })
}

type Told = (Vec<(u32, u32)>, Vec<Option<u32>>);

/// A program of its own says where the lines begin. What it tells of local variables is left out.
fn told_lines(r: &mut In) -> Result<Told, Wrong> {
    let mut line = r.leb()?;
    let count = r.leb()?;
    let names = (0..count).map(|_| r.leb_or_none()).collect::<Result<_, _>>()?;
    let (mut at, mut lines) = (0u32, vec![]);
    loop {
        match r.u1()? {
            0 => return Ok((lines, names)),
            1 => at = at.wrapping_add(r.leb()?),
            2 => line = line.wrapping_add_signed(r.signed_leb()?),
            // A local begins, with its generic type or without, ends, or begins again.
            op @ (3 | 4) => {
                for _ in 0..op {
                    r.leb()?;
                }
            }
            5 | 6 => {
                r.leb()?;
            }
            // The end of what the method begins with, and the beginning of what it ends with.
            7 | 8 => {}
            9 => {
                r.leb()?;
            }
            op => {
                let n = op as u32 - 10;
                at = at.wrapping_add(n / 15);
                line = line.wrapping_add_signed((n % 15) as i32 - 4);
                lines.push((at, line));
            }
        }
    }
}
