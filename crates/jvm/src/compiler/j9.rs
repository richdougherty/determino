//! What is OpenJ9's alone in a compile. Its compiler is the graph's with [`Graph::by_statements`]: stores stay in their
//! order and a load only goes down. The processor gets the instructions that OpenJ9's compiled code has for a volatile
//! access, a fence, a compare-and-swap or a monitor, where those differ from its interpreter's (see `memory/openj9.rs`).
//!
//! The JDK's own ways to a field or an element are instructions where OpenJ9's compiler has some: see `access.rs`. The
//! others stay calls, and run as a part of the compiled method that calls them.
//!
//! [`Graph::by_statements`]: crate::compiler::graph::Graph::by_statements

use crate::jvm::link::{ABSTRACT, IS_INTERFACE};
use crate::jvm::{Init, Jvm};

/// The JDK's classes whose methods OpenJ9's compiled code has as instructions of its own: see `Thread::runs`.
pub(crate) const WITHIN: [&str; 4] =
    ["java/lang/invoke/", "jdk/internal/misc/Unsafe.", "sun/misc/Unsafe.", "java/util/concurrent/atomic/"];

/// So many classes that can have objects its inliner looks at for one call (`maxNumVisitedSubclasses`).
const LOOKED_AT: usize = 500;

/// The one method that a call by a selector can come to, by the table of classes that OpenJ9's compiler has. A method
/// with code is it if no class of the table overrides it, and that can be an abstract class too. For one without code, or
/// overridden in an abstract class, it is what all classes have that can have objects.
///
/// Simple: the class that a call names, or that is known of its object, can be below the one that has the method.
pub(super) fn only_one(jvm: &Jvm, selector: u32, m: u32) -> Option<u32> {
    let above = jvm.methods[m as usize].class;
    let of = &jvm.classes[above as usize];
    let method_of = |c: u32| {
        let virtuals = &jvm.classes[c as usize].virtuals;
        virtuals.binary_search_by_key(&selector, |v| v.0).ok().map(|i| virtuals[i].1)
    };
    let below = || (0..jvm.classes.len() as u32).filter(|c| is_in_table(jvm, *c, above));
    let is_interface = of.flags & IS_INTERFACE != 0;
    if !is_interface && jvm.methods[m as usize].flags & ABSTRACT == 0 && method_of(above) == Some(m) {
        if below().all(|c| method_of(c) == Some(m)) {
            return Some(m);
        }
        if of.flags & ABSTRACT == 0 {
            return None;
        }
    }
    let mut found = None;
    for (n, c) in below().filter(|c| jvm.classes[*c as usize].flags & ABSTRACT == 0).enumerate() {
        let one = method_of(c)?;
        if n == LOOKED_AT || found.replace(one).is_some_and(|f| f != one) {
            return None;
        }
    }
    // A class can have the method from one above it that isn't of the interface: then its test wouldn't say enough.
    found.filter(|one| !is_interface || jvm.is_a(jvm.methods[*one as usize].class, above))
}

/// Whether OpenJ9's table of classes has this one below the other, or it is that itself. A class comes to stand below its
/// superclass and its interfaces when its initialization begins, or when a class of arrays of it is made.
fn is_in_table(jvm: &Jvm, c: u32, above: u32) -> bool {
    let is_there = |c: u32| {
        let class = &jvm.classes[c as usize];
        class.init != Init::No || jvm.class_names.contains_key(format!("[L{};", class.name).as_str())
    };
    if c == above {
        return true;
    }
    if jvm.classes[c as usize].element.is_some() || !jvm.is_a(c, above) {
        return false;
    }
    if jvm.classes[above as usize].flags & IS_INTERFACE != 0 {
        return is_there(c);
    }
    let mut at = Some(c);
    while let Some(c) = at.filter(|c| *c != above) {
        if !is_there(c) {
            return false;
        }
        at = jvm.classes[c as usize].above;
    }
    true
}
