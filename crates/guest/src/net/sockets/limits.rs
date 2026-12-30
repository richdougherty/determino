//! What holds for sockets on every system, and what each system keeps: see `rules` for the rest.

use super::rules::rules;
use crate::disk::system::System;

/// The longest datagram, and the longest over IPv6.
pub const LONGEST: usize = 65_507;
pub(super) const LONGEST_SIX: usize = 65_527;
/// In the place of the machine's number: that of a socket with a path is always the same.
pub(super) const HERE: u32 = u32::MAX;
/// How long bytes are sent again without an answer: the least that Linux keeps to. Simple: macOS too.
pub const REPEATS: i64 = 924_600_000_000;

/// What a new socket keeps that nobody has read.
pub fn holds(system: System) -> usize {
    rules(system).stream_holds
}
