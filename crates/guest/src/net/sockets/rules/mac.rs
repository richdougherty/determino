//! macOS, as 26 was seen to do it.

use super::super::{options, Address, Kind, Socket, State, LONGEST, LONGEST_SIX};
use super::{Asks, PipeRules, Rules, Speaks, Urgent};
use crate::disk::Error;
use std::collections::VecDeque;

/// It takes from a fifth to a third of this in all: here the most that was seen.
const SENDS: usize = 1_039_032;
const HOLDS: usize = 408_300;
/// More room than this no socket is given.
const MOST: i32 = 6_710_884;
/// Datagrams of so many bytes, with as many beside them for each. A socket with a path has less room, and counts nothing
/// beside; and who waits to write is told of room when there is so much.
const DATAGRAMS: usize = 786_896;
const BESIDE: usize = 48;
const BY_PATH: usize = 8_192;
const ROOM: usize = 2_048;
/// The longest datagram that needs little of the kernel's memory, on Apple silicon. On Intel it is about 50.
const SMALL: usize = 256;

pub(super) const RULES: Rules = Rules {
    request_time: 75_000_000_000,
    answer_time: 75_000_000_000,
    rest_time: 30_000_000_000,
    // It takes the JDK's seconds for hundredths, in 16 bits, and doesn't let one wait who never does.
    linger_time: |seconds, waits| if waits { seconds as i16 as i64 * 10_000_000 } else { 0 },
    stream_sends: SENDS,
    stream_holds: HOLDS,
    datagrams: DATAGRAMS,
    by_path: BY_PATH,
    asked_times: 1,

    has_one_loopback: true,
    binds_to_group: |kind, ip| match kind {
        Kind::Stream if ip.is_group() => Err("EAFNOSUPPORT"),
        Kind::Stream | Kind::Datagram | Kind::Path => Ok(ip.is_group()),
    },
    low_ports_everywhere_only: true,
    rest_keeps_port: |_, asks| !asks,
    rest_keeps_pair: true,
    connect_shares_ports: None,
    no_port_to_connect: "EADDRINUSE",
    keeps_port,
    refuses_second_listener: false,

    most_ready: 128,
    counts_coming: true,
    refuses_when_full: false,
    shares_connections: false,
    refuses_when_full_by_path: true,
    refuses_any: false,
    refuses_port_0: true,
    no_stream_to_group: "EAFNOSUPPORT",
    no_way,
    says_no_way_later: false,
    connects_again: false,
    shuts_though_unconnected: false,
    forgets_remote: |s, _| {
        if !s.bound {
            s.local = s.everywhere(s.six);
        }
    },

    closes_listener_in_two: false,
    loses_what_has_no_room: false,
    resets_after_linger: false,
    refuses_to_linger: false,
    resets_by_path: false,
    // What is sent to who doesn't want it goes there all the same.
    shuts_other_by_path: false,
    deaf_once_shut: true,
    deaf_is_told: false,
    is_reset: |s| s.ends_with(if s.state == State::Connecting { "ECONNREFUSED" } else { "ECONNRESET" }),
    nobody_there: "ECONNREFUSED",

    takes_whole_writes: false,
    keeps_error: false,
    shut_before_error: true,
    write_when_shut: "EPIPE",
    write_when_new: "EPIPE",
    write_when_left: "EPIPE",
    piece_by_path: |keeps, there| keeps - there,
    cost_by_path: |bytes| bytes,
    has_room_by_path: has_room,
    has_room,
    new_is_ready: false,
    urgent: Urgent::TakenOut,

    // One has to have room in what the sender asked for.
    longest: |to, asked| match asked {
        Some(most) => most.min(if to.is_four() { LONGEST } else { LONGEST_SIX + 1 }),
        None if to.is_four() => LONGEST,
        None => LONGEST_SIX,
    },
    sender_is_told: true,
    keeps_datagram,

    option,
    sets: |s, option, value| {
        Ok(Some(match (option, s.kind) {
            (options::RECEIVES, Kind::Stream) => value.clamp(1_024, MOST),
            (options::SENDS | options::RECEIVES, _) => value.min(MOST),
            _ => value,
        }))
    },
    // The JDK asks for both, so that several sockets can have a group's port.
    reuse_sets_port: true,

    pipe: PipeRules::Bytes { most: 65_536, whole: 512 },
};

/// Who allows it only keeps away from who has the very same address, whatever that one allows.
fn keeps_port(s: &Socket, asks: &Asks) -> bool {
    let is_exact = asks.reuse || asks.reuse_port;
    let meets = s.local.ip == asks.ip || (!is_exact && s.local.ip.meets(asks.ip));
    meets && !(asks.reuse_port && s.has(options::REUSE_PORT))
}

fn no_way(s: &Speaks) -> Option<Error> {
    match s {
        _ if s.is_other && s.is_stream => Some("EAFNOSUPPORT"),
        _ if s.is_other && s.to.is_four() => Some("EADDRNOTAVAIL"),
        _ if s.is_other || !s.has_way => Some("EHOSTUNREACH"),
        _ if s.leaves_loopback() => Some("EADDRNOTAVAIL"),
        _ => None,
    }
}

fn has_room(used: usize, keeps: usize) -> bool {
    used + ROOM.min(keeps) <= keeps
}

/// Many small ones fill the memory first. Only what is there already counts for that.
fn keeps_datagram(there: &VecDeque<(Address, Vec<u8>)>, bytes: usize, most: usize) -> bool {
    let blocks = |d: &(Address, Vec<u8>)| match d.1.len() {
        0 => 2_048,
        1..=SMALL => 1_536,
        _ => 3_584,
    };
    let kept: usize = there.iter().map(|d| d.1.len() + BESIDE).sum();
    kept + bytes + BESIDE <= most && there.iter().map(blocks).sum::<usize>() < 8 * most
}

fn option(s: &Socket, option: u32) -> Option<i32> {
    let is_new = matches!(s.state, State::New | State::Listening);
    Some(match (option, s.kind) {
        (options::SENDS, Kind::Stream) => {
            if is_new {
                131_072
            } else {
                146_988
            }
        }
        (options::RECEIVES, Kind::Stream) => {
            if is_new {
                131_072
            } else {
                HOLDS as i32
            }
        }
        (options::SENDS | options::RECEIVES, Kind::Path) => BY_PATH as i32,
        (options::SENDS, _) => 65_527,
        (options::RECEIVES, _) => DATAGRAMS as i32,
        (options::ASKED, Kind::Stream) => 8,
        _ => return None,
    })
}
