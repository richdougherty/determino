//! What is OpenJ9's alone in a compile. Its compiler is the graph's with [`Graph::by_statements`]: stores stay in their
//! order and a load only goes down. The processor gets the instructions that OpenJ9's compiled code has for a volatile
//! access, a fence, a compare-and-swap or a monitor, where those differ from its interpreter's (see `memory/openj9.rs`).
//!
//! The JDK's own ways to a field or an element are instructions where OpenJ9's compiler has some: see `access.rs`. The
//! others stay calls, and run as a part of the compiled method that calls them.
//!
//! [`Graph::by_statements`]: crate::compiler::graph::Graph::by_statements

/// The JDK's classes whose methods OpenJ9's compiled code has as instructions of its own: see `Thread::runs`.
pub(crate) const WITHIN: [&str; 4] =
    ["java/lang/invoke/", "jdk/internal/misc/Unsafe.", "sun/misc/Unsafe.", "java/util/concurrent/atomic/"];
