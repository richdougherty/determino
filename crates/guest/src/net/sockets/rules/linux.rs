//! Linux, as 6.18 was seen to do it.

use super::super::{options, Address, Kind, Socket, State, LONGEST, LONGEST_SIX};
use super::{Asks, PipeRules, Rules, Speaks, Urgent};
use crate::disk::Error;

use std::collections::VecDeque;

/// More room than this no socket is given.
const MOST: i32 = 4 << 20;
/// Of datagrams and of sockets with a path, counted with what each costs the kernel beside its bytes.
const KEEPS: usize = 212_992;
/// A write to a socket with a path goes in pieces of the most that lies in one block and pages beside it.
const BLOCK: usize = 3_776;
const PIECE: usize = BLOCK + 8 * PAGE;
/// A pipe's.
const PAGES: usize = 16;
pub(in crate::net::sockets) const PAGE: usize = 4096;

pub(super) const RULES: Rules = Rules {
    request_time: 131_000_000_000,
    answer_time: 63_000_000_000,
    rest_time: 60_000_000_000,
    linger_time: |seconds, _| seconds as i64 * 1_000_000_000,
    // It sets both as it goes along; together they are what it took from a writer whose reader never read.
    stream_sends: 3_781_280,
    stream_holds: 128_000,
    datagrams: KEEPS,
    by_path: KEEPS,
    asked_times: 2,

    has_one_loopback: false,
    // It lets a stream have such an address too, of IPv4.
    binds_to_group: |kind, ip| match ip {
        _ if ip.needs_scope() => Err("EINVAL"),
        determino_base::ip::Ip::Four(_) | determino_base::ip::Ip::Six(..) => {
            Ok(ip.is_group() && (kind == Kind::Datagram || ip.is_four()))
        }
    },
    low_ports_everywhere_only: false,
    rest_keeps_port: |before, asks| !(before && asks),
    rest_keeps_pair: false,
    // `tcp_tw_reuse` is 2 unless somebody changed it. As seen on Linux 6.18.
    connect_shares_ports: Some(1_000_000_000),
    no_port_to_connect: "EADDRNOTAVAIL",
    keeps_port,
    refuses_second_listener: true,

    most_ready: 4096,
    counts_coming: false,
    refuses_when_full: false,
    shares_connections: true,
    refuses_when_full_by_path: false,
    refuses_any: false,
    refuses_port_0: false,
    no_stream_to_group: "ENETUNREACH",
    no_way,
    says_no_way_later: false,
    connects_again: true,
    shuts_though_unconnected: true,
    forgets_remote,

    closes_listener_in_two: true,
    loses_what_has_no_room: false,
    resets_after_linger: false,
    refuses_to_linger: false,
    resets_by_path: true,
    shuts_other_by_path: true,
    deaf_once_shut: false,
    deaf_is_told: true,
    is_reset: |s| {
        s.ends_with(match s.state {
            State::Connecting => "ECONNREFUSED",
            _ if s.end && !s.shut_sending => "EPIPE",
            State::New | State::Listening | State::Connected | State::Over => "ECONNRESET",
        })
    },
    nobody_there: "ECONNREFUSED",

    takes_whole_writes: false,
    keeps_error: false,
    shut_before_error: false,
    write_when_shut: "EPIPE",
    write_when_new: "EPIPE",
    write_when_left: "EPIPE",
    piece_by_path: |keeps, _| PIECE.min(keeps / 2 - 64),
    cost_by_path,
    has_room_by_path: |used, keeps| used * 4 <= keeps,
    has_room: |used, sends| used * 3 <= sends * 2,
    new_is_ready: true,
    urgent: Urgent::Stays,

    longest: |to, _| if to.is_four() { LONGEST } else { LONGEST_SIX },
    sender_is_told: true,
    keeps_datagram,

    option: |_, _| None,
    sets,
    reuse_sets_port: false,

    pipe: PipeRules::Pages(PAGES),
};

fn sets(s: &Socket, option: u32, value: i32) -> Result<Option<i32>, Error> {
    let is_stream = s.kind == Kind::Stream;
    let within = |from: i32, to: i32| if (from..=to).contains(&value) { Ok(value) } else { Err("EINVAL") };
    Ok(Some(match (option >> 16, option & 0xffff) {
        // The two lowest bits are TCP's own.
        (0, 1) => value & if is_stream { 0xfc } else { 0xff },
        (41, 67) => within(-1, 255)?.max(0) & if is_stream { 0xfc } else { 0xff },
        (1, 7) => value.clamp(2_304, MOST),
        (1, 8) => value.clamp(1_152, MOST),
        (1, 1 | 2 | 5 | 6 | 9 | 10 | 15 | 16) | (0, 13 | 34) | (6, 1) | (41, 26 | 29 | 49 | 66) => (value != 0) as i32,
        (1, 18) => {
            if value == 0 {
                1
            } else {
                value
            }
        }
        // Nobody sets how much room makes it ready.
        (1, 19) => return Err("ENOPROTOOPT"),
        // A stream goes to no group; but by which way one would go, it takes.
        (0, 33) | (41, 17 | 18) if is_stream => {
            return Err(if option == options::GROUPS_HOPS { "EINVAL" } else { "ENOPROTOOPT" })
        }
        (0, 2) => match within(-1, 255)? {
            0 => return Err("EINVAL"),
            -1 => 64,
            n => n,
        },
        (0, 33) | (41, 18) => match within(-1, 255)? {
            -1 => 1,
            n => n,
        },
        (41, 16) => match within(-1, 255)? {
            -1 => 64,
            n => n,
        },
        (0, 49) | (41, 19) => within(0, 1)?,
        (6, 18) => within(0, i32::MAX)?,
        _ => value,
    }))
}

fn keeps_port(s: &Socket, asks: &Asks) -> bool {
    let shares = (asks.reuse && s.has(options::REUSE) && s.state != State::Listening)
        || (asks.reuse_port && s.has(options::REUSE_PORT));
    s.local.ip.meets(asks.ip) && !shares
}

fn no_way(s: &Speaks) -> Option<Error> {
    match s {
        _ if !s.has_way && s.is_stream && s.to.needs_scope() => Some("EINVAL"),
        _ if !s.has_way => Some("ENETUNREACH"),
        _ if s.is_other => Some(if s.own.is_four() { "EAFNOSUPPORT" } else { "ENETUNREACH" }),
        _ if s.leaves_loopback() => Some("EINVAL"),
        _ => None,
    }
}

fn forgets_remote(s: &mut Socket, was: bool) {
    if !s.bound {
        s.local = s.everywhere(s.six);
        return;
    }
    // An address that wasn't one goes, and a port that the system chose. The JDK then takes that port again.
    if was {
        s.local.ip = s.spoke_as;
    }
    if !s.chose_port {
        s.local.port = 0;
    }
}

/// The first always finds room.
fn keeps_datagram(there: &VecDeque<(Address, Vec<u8>)>, bytes: usize, most: usize) -> bool {
    there.is_empty() || there.iter().map(|d| cost(d.1.len())).sum::<usize>() + cost(bytes) <= most
}

/// What a datagram of so many bytes costs who keeps it: it lies in one block, or a long one in pages beside a small one.
/// As counted for all lengths; no program should rely on it.
fn cost(bytes: usize) -> usize {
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

/// The same of one piece of a write to a socket with a path. As counted for forty lengths.
fn cost_by_path(bytes: usize) -> usize {
    let paged = bytes.min(bytes.saturating_sub(BLOCK).next_multiple_of(PAGE));
    let block = match bytes - paged {
        0..=192 => 768,
        193..=704 => 1_280,
        705..=1_728 => 2_304,
        _ => 4_352,
    };
    block + paged.next_multiple_of(PAGE)
}
