//! determino's emulated world: machines on a network, as plain data. Begin with [`world`].
#![forbid(unsafe_code)]

pub mod change;
pub mod compiler;
pub mod debugger;
pub mod disk;
pub mod drive;
pub mod guest;
pub mod history;
pub mod jvm;
pub mod memory;
pub mod net;
pub mod os;
pub mod outside;
pub mod profile;
pub mod quirks;
pub mod script;
pub mod scripted;
pub mod session;
pub mod shared;
pub mod toy;
pub mod views;
pub mod world;
mod zip;
