//! Android's words for a null: what the instruction would have done with an object. It finds them when it throws, and looks
//! at that one instruction alone.

use crate::jvm::classfile::ClassFile;
use crate::jvm::link::types;
use crate::jvm::loaders::shown;
use crate::jvm::native::invoke::type_shown;
use crate::jvm::{Flavour, Jvm};
use determino_dex::{Insn, Invoke};

/// `int A.b(long)`.
fn method(class: &str, name: &str, descriptor: &str) -> String {
    let (takes, gives) = types(descriptor);
    let takes: Vec<_> = takes.iter().map(|t| type_shown(t)).collect();
    let class = if class.starts_with('[') { type_shown(class) } else { shown(class) };
    format!("{} {class}.{name}({})", type_shown(gives), takes.join(", "))
}

impl Jvm {
    /// What ART says of the null that stopped this method at this instruction. None: it says nothing, or this isn't Android.
    pub(crate) fn null_on_android(&self, at_method: u32, at: u32) -> Option<String> {
        if self.flavour != Flavour::Art {
            return None;
        }
        let m = &self.methods[at_method as usize];
        let file = self.classes[m.class as usize].file.as_ref()?;
        let own = &file.methods[m.member? as usize];
        let unit = *m.bytecode.get(at as usize)? as u32;
        let (_, insn) = own.code.as_ref()?.dalvik.as_ref()?.iter().find(|(at, _)| *at == unit)?;
        let field = |reads: bool, field: u32| {
            let (class, name, descriptor) = file.member(field as u16).ok()?;
            let of = self.class_names.get(class).and_then(|c| self.resolve_field(*c, name, descriptor));
            let of = of.map(|(k, i, is_static)| self.owner_of(k, i, is_static));
            let of = of.map_or(shown(class), |c| shown(&self.classes[c as usize].name));
            let does = if reads { "read from" } else { "write to" };
            let here = method(&file.name, &own.name, &own.descriptor);
            let what = format!("{} {of}.{name}", type_shown(descriptor));
            Some(format!("Attempt to {does} field '{what}' on a null object reference in method '{here}'"))
        };
        Some(match insn {
            Insn::Get { field: n, .. } => field(true, *n)?,
            Insn::Put { field: n, .. } => field(false, *n)?,
            Insn::ArrayGet { .. } => "Attempt to read from null array".into(),
            Insn::ArrayPut { .. } => "Attempt to write to null array".into(),
            Insn::ArrayLength { .. } => "Attempt to get length of null array".into(),
            Insn::FillArrayData { .. } => "null array in FILL_ARRAY_DATA".into(),
            Insn::MonitorEnter(_) => "Null reference used for synchronization (monitor-enter)".into(),
            Insn::MonitorExit(_) => "Null reference used for synchronization (monitor-exit)".into(),
            Insn::Invoke { how, method: n, .. } => self.call_on_null(file, *how, *n)?,
            Insn::InvokePolymorphic { method: n, .. } => self.call_on_null(file, Invoke::Virtual, *n)?,
            _ => return None,
        })
    }

    fn call_on_null(&self, file: &ClassFile, how: Invoke, n: u32) -> Option<String> {
        let (class, name, descriptor) = file.member(n as u16).ok()?;
        let how = match how {
            Invoke::Virtual => "virtual",
            Invoke::Super => "super",
            Invoke::Direct => "direct",
            Invoke::Interface => "interface",
            Invoke::Static => return None,
        };
        let what = method(class, name, descriptor);
        Some(format!("Attempt to invoke {how} method '{what}' on a null object reference"))
    }
}
