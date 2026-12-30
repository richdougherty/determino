//! How much sockets and pipes hold, and how long the kernel waits: Linux's numbers, and those of a Mac and of Windows.

use crate::disk::system::System;

/// So many bytes a sender keeps that haven't arrived, and so many a receiver that nobody has read. Linux sets both as it
/// goes along; together they are what a Linux 6.18 took from a writer whose reader never read.
pub(super) const SENDS: usize = 3_781_280;
pub(super) const HOLDS: usize = 128_000;
/// The same of a macOS 26, that takes from a fifth to a third of that in all: here the most that was seen.
pub(super) const MAC_SENDS: usize = 1_039_032;
pub(super) const MAC_HOLDS: usize = 408_300;
/// More room than this no socket is given, on Linux and on a Mac.
pub(super) const LINUX_MOST: i32 = 4 << 20;
pub(super) const MAC_MOST: i32 = 6_710_884;
/// The same of datagrams and of sockets with a path, counted with what each costs the kernel beside its bytes.
pub(super) const KEEPS: usize = 212_992;
/// A write to a socket with a path goes in pieces of the most that lies in one block and pages beside it.
pub(super) const BLOCK: usize = 3_776;
pub(super) const PIECE: usize = BLOCK + 8 * PAGE;
/// On macOS datagrams of so many bytes, with as many beside them for each. A socket with a path has less room there, and
/// counts nothing beside; and who waits to write is told of room when there is so much.
pub(super) const MAC_KEEPS: usize = 786_896;
pub(super) const MAC_BESIDE: usize = 48;
/// The longest datagram that needs little of the kernel's memory there, on Apple silicon. On Intel it is about 50.
pub(super) const MAC_SMALL: usize = 256;
/// What a datagram without any bytes counts on Windows.
pub(super) const WINDOWS_EMPTY: usize = 104;
pub(super) const MAC_PATH: usize = 8_192;
pub(super) const MAC_ROOM: usize = 2_048;
/// Windows: who sends may add a whole piece, however long, as long as less than this waits; and what a new socket of any
/// kind keeps that nobody has read. What a TCP socket can have there grows to the last. As seen on Windows 11; a
/// Server 2025 has twice as much.
pub(super) const WINDOWS_KEEPS: usize = 65_536;
pub(super) const WINDOWS_HOLDS: usize = 393_216;
/// The most that wait for a listener there, if the program doesn't ask in a special way for more.
pub(super) const WINDOWS_READY: u32 = 200;
/// Three requests: 3 seconds, 6, and 12.
pub(super) const WINDOWS_ASKS: i64 = 21_000_000_000;
/// A pipe there: so many bytes in all; and so few go in together or not at all.
pub(super) const MAC_PIPE: usize = 65_536;
pub(super) const MAC_WHOLE: usize = 512;
/// A pipe's pages.
pub(super) const PAGES: usize = 16;
pub(super) const PAGE: usize = 4096;
/// The longest datagram.
pub const LONGEST: usize = 65_507;
/// The same over IPv6, and on macOS.
pub(super) const LONGEST_SIX: usize = 65_527;
pub(super) const MAC_LONGEST_SIX: usize = 65_528;
/// The most that wait at a listener, whatever it asks for.
pub(super) const MOST_READY: u32 = 4096;
pub(super) const MAC_READY: u32 = 128;
/// In the place of the machine's number: that of a socket with a path is always the same.
pub(super) const HERE: u32 = u32::MAX;
/// How long a port rests after a connection that this side ended first, in nanoseconds.
pub(super) const RESTS: i64 = 60_000_000_000;
pub(super) const MAC_RESTS: i64 = 30_000_000_000;
/// How long a request for a connection is repeated without an answer.
pub(super) const ASKS: i64 = 131_000_000_000;
pub(super) const MAC_ASKS: i64 = 75_000_000_000;
/// How long bytes are sent again without an answer: the least that Linux keeps to. Simple: macOS too.
pub const REPEATS: i64 = 924_600_000_000;

/// What a new socket keeps that nobody has read.
pub fn holds(system: System) -> usize {
    match system {
        System::Linux => HOLDS,
        System::Mac => MAC_HOLDS,
        System::Windows => WINDOWS_HOLDS,
    }
}

/// What a datagram of so many bytes costs who keeps it: it lies in one block, or a long one in pages beside a small one.
/// As counted on Linux 6.18 for all lengths; no program should rely on it.
pub(super) fn cost(bytes: usize) -> usize {
    match bytes {
        0..=197 => 832,
        198..=645 => 1_280,
        646..=1_669 => 2_304,
        1_670..=3_717 => 4_352,
        3_718..=7_813 => 8_448,
        7_814..=16_004 => 16_640,
        n => n + 832,
    }
}

/// The same of one piece of a write to a socket with a path. As counted on Linux 6.18 for forty lengths.
pub(super) fn cost_by_path(bytes: usize) -> usize {
    let paged = bytes.min(bytes.saturating_sub(BLOCK).next_multiple_of(PAGE));
    let block = match bytes - paged {
        0..=192 => 768,
        193..=704 => 1_280,
        705..=1_728 => 2_304,
        _ => 4_352,
    };
    block + paged.next_multiple_of(PAGE)
}
