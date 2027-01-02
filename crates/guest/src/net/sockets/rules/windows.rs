//! Windows, as 11 was seen to do it.

use super::super::{options, Socket, State, LONGEST, LONGEST_SIX};
use super::{Asks, PipeRules, Rules, Speaks, Urgent};
use crate::disk::Error;

/// Who sends may add a whole piece, however long, as long as less than this waits; and what a new socket of any kind keeps
/// that nobody has read. What a TCP socket can have there grows to `HOLDS`. A Server 2025 has twice as much.
const KEEPS: usize = 65_536;
const HOLDS: usize = 393_216;
/// What a datagram without any bytes counts.
const EMPTY: usize = 104;

pub(super) const RULES: Rules = Rules {
    // Three requests: 3 seconds, 6, and 12.
    request_time: 21_000_000_000,
    answer_time: 21_000_000_000,
    rest_time: 120_000_000_000,
    linger_time: |seconds, waits| if waits { seconds as i64 * 1_000_000_000 } else { 0 },
    stream_sends: KEEPS,
    stream_holds: HOLDS,
    datagrams: KEEPS,
    by_path: KEEPS,
    asked_times: 1,

    has_one_loopback: false,
    binds_to_group: |_, _| Ok(false),
    low_ports_everywhere_only: false,
    rest_keeps_port: |_, _| false,
    rest_keeps_pair: true,
    connect_shares_ports: None,
    no_port_to_connect: "EADDRINUSE",
    keeps_port,
    refuses_second_listener: false,

    // If the program doesn't ask in a special way for more.
    most_ready: 200,
    counts_coming: true,
    refuses_when_full: true,
    shares_connections: false,
    refuses_when_full_by_path: true,
    refuses_any: true,
    refuses_port_0: false,
    no_stream_to_group: "EADDRNOTAVAIL",
    no_way,
    says_no_way_later: true,
    connects_again: false,
    shuts_though_unconnected: false,
    forgets_remote: |s, was| {
        if was {
            s.local.ip = s.spoke_as;
        }
    },

    closes_listener_in_two: false,
    loses_what_has_no_room: true,
    resets_after_linger: true,
    refuses_to_linger: true,
    resets_by_path: false,
    shuts_other_by_path: true,
    deaf_once_shut: false,
    deaf_is_told: true,
    is_reset,
    nobody_there: "ECONNRESET",

    takes_whole_writes: true,
    keeps_error: true,
    shut_before_error: false,
    write_when_shut: "ESHUTDOWN",
    write_when_new: "ENOTCONN",
    write_when_left: "ECONNABORTED",
    piece_by_path: |_, _| usize::MAX,
    cost_by_path: |bytes| bytes,
    has_room_by_path: |used, keeps| used < keeps,
    has_room: |used, sends| used < sends,
    new_is_ready: false,
    urgent: Urgent::Unmarked,

    longest: |to, _| if to.is_four() { LONGEST } else { LONGEST_SIX },
    // Only who receives hears of it.
    sender_is_told: false,
    // It looks only at what is there already.
    keeps_datagram: |there, _, most| {
        there.iter().map(|d| if d.1.is_empty() { EMPTY } else { d.1.len() }).sum::<usize>() < most
    },

    option: |s, option| match option {
        options::WINDOWS_CLASS => Some(0),
        options::ASKS_EVERY if s.kind == super::Kind::Stream => Some(1),
        options::ASKED if s.kind == super::Kind::Stream => Some(10),
        options::SENDS | options::RECEIVES => Some(KEEPS as i32),
        _ => None,
    },
    sets: |_, option, value| Ok((option != options::WINDOWS_CLASS).then_some(value)),
    reuse_sets_port: false,

    pipe: PipeRules::Pages(16),
};

/// Java always asks to have a port alone, unless it allows others.
fn keeps_port(s: &Socket, asks: &Asks) -> bool {
    s.local.ip.meets(asks.ip) && !(asks.reuse && s.has(options::REUSE)) && !s.orphan
}

fn no_way(s: &Speaks) -> Option<Error> {
    match s {
        _ if s.is_other => Some(if s.is_stream && s.own.is_four() { "ENETUNREACH" } else { "EADDRNOTAVAIL" }),
        _ if !s.has_way => Some("ENETUNREACH"),
        _ if s.leaves_loopback() => Some("EADDRNOTAVAIL"),
        _ => None,
    }
}

/// What had arrived is lost, unless the end had come too: then only who writes is told.
fn is_reset(s: &mut Socket) {
    if s.state == State::Connecting {
        return s.ends_with("ECONNREFUSED");
    }
    if !s.end {
        s.forgets_arrived();
    }
    s.ends_with(if s.end { "ECONNABORTED" } else { "ECONNRESET" });
}
