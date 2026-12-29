//! OpenJ9's compiler, as far as it is here: it keeps a method's instructions as they are and in their order. What
//! changes is whose code runs the method: the processor then gets the instructions that OpenJ9's compiled code has
//! for a volatile access, a fence, a compare-and-swap or a monitor, where those differ from its interpreter's (see
//! `memory/openj9.rs`).
//!
//! The JDK's own ways to a field or an element stay calls, and run as a part of the compiled method that calls them.
//!
//! Not here: its optimisations; code for a loop that is entered while the method runs.

use crate::compiler::Compiled;
use crate::guest::{stop, Stop};
use crate::jvm::Jvm;
use std::collections::BTreeMap;

/// The JDK's classes whose methods OpenJ9's compiled code has as instructions of its own: see `Thread::runs`.
pub(crate) const WITHIN: [&str; 4] =
    ["java/lang/invoke/", "jdk/internal/misc/Unsafe.", "sun/misc/Unsafe.", "java/util/concurrent/atomic/"];

impl Jvm {
    /// OpenJ9 compiles the method. From now on whoever calls it runs that code.
    pub fn compile_straight(&mut self, method: u32, entry: u32, number: u64) -> Result<u32, Stop> {
        if entry != 0 {
            return stop("OpenJ9's compile from within a loop isn't modelled");
        }
        if number != 0 {
            return stop("OpenJ9's compiler has one way here: number 0");
        }
        self.can_compile(method, entry)?;
        let new = self.methods[method as usize].clone();
        let (choices, exits, thrown) = (vec![], vec![], BTreeMap::new());
        let how = Compiled { of: method, entry, is_quick: false, number, choices, exits, thrown, gone: false };
        Ok(self.is_compiled(new, how))
    }
}
