//! What stands between a program and its machine. [`guest`] has every request that a program can make, and the answers. [`net`]
//! has the network and the sockets that some of them are about, and [`quirks`] the faults of real systems and JVMs that can
//! be switched on or off.
//!
//! It knows nothing of a JVM, nor of the machine that serves the requests. An inner part of
//! [determino](https://github.com/richdougherty/determino), without promises about its interface.
#![forbid(unsafe_code)]

pub mod guest;
pub mod net;
pub mod quirks;

use determino_disk as disk;
use determino_memory as memory;
