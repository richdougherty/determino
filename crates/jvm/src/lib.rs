//! What runs Java programs: [`jvm`] interprets class files, one step at a time, and [`compiler`] works out what a JIT compiler
//! may reorder. A step that needs something of the machine makes a request of it (`determino_guest`), and is given the answer.
//!
//! It knows nothing of the machine that serves those requests. An inner part of
//! [determino](https://github.com/richdougherty/determino), without promises about its interface.
#![forbid(unsafe_code)]

pub mod compiler;
pub mod jvm;

use determino_base::{pieces, random, shared, zip};
use determino_disk as disk;
use determino_guest::{guest, net, quirks};
use determino_memory as memory;
