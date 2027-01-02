//! determino's emulated world: machines on a network, as plain data, that change one step at a time.
//!
//! Begin with [`world`]: a [`World`](world::World) says which steps can happen now
//! ([`can`](world::World::can)) and does the one that it is asked for ([`step`](world::World::step)). It never chooses.
//! Whoever chooses is above it, in [`drive`], or in the Python and Java libraries.
//!
//! From the top down:
//!
//! - **Driving**: [`drive`] makes machines, runs to a point, looks at values and goes back; [`jdwp`] lets a Java debugger do so.
//! - **What runs on a machine**: [`jvm`] interprets class files, and [`compiler`] works out what a JIT compiler may reorder.
//! - **The boundary**: [`guest`] has every request that a program can make of its machine, and the answers. A guest never
//!   touches anything of a machine but by these, so another kind of guest (a toy, a scripted process) can take a JVM's place.
//! - **The machine**: [`os`] serves the requests, with [`memory`], [`disk`] and [`net`] below it. Each is plain data too.
//!   Memory and disk are crates of their own, which know nothing of what is above. So are the boundary with the network
//!   (`determino-guest`) and the JVMs with their compilers (`determino-jvm`).
//! - **Host**: [`host`] connects one machine to the host's files, network and clock, and records what came of it.
//!
//! What a real machine does and this one doesn't stops a run by name, as a [`Stop`](guest::Stop): no answer is better than a wrong
//! one. Where a comment says "Simple:", the model does less than a real one there, and says what.
#![forbid(unsafe_code)]

pub mod world;

pub mod step;

pub mod drive;
pub mod jdwp;

pub use determino_guest::{guest, net, quirks};
pub use determino_jvm::{compiler, jvm};

pub use determino_disk as disk;
pub use determino_memory as memory;
pub mod os;

pub mod host;
pub mod runtime;

use determino_base::random;
pub use determino_base::shared;
