//! Reads DEX files: what Android's tools make of class files, and what its runtime runs. An inner part of
//! [determino](https://github.com/richdougherty/determino), without promises about its interface. It knows nothing of a JVM.
//!
//! The format is described at <https://source.android.com/docs/core/runtime/dex-format>.
#![forbid(unsafe_code)]

mod file;
mod instructions;
mod listing;

pub use file::{Annotation, Class, HandleKind, MethodHandle};
pub use file::{Code, Dex, Field, FieldId, Handler, Method, MethodId, Proto, Try, Value, Visible};
pub use instructions::{decode, Binary, Cond, Insn, Invoke, Kind, Registers, Unary};
pub use listing::list;

/// What is wrong with a file.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Wrong(pub String);

impl std::fmt::Display for Wrong {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for Wrong {}

fn wrong<T>(what: impl Into<String>) -> Result<T, Wrong> {
    Err(Wrong(what.into()))
}
