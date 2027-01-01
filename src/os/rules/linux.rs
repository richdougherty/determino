//! Linux.

use super::Rules;

pub(super) const RULES: Rules = Rules {
    begins: |_| {},
    grain_of_processor_time: 10_000_000,
    waits_end_at_ticks: false,

    children_are_reaped: true,
    exit_status: |status| status & 0xff,
    has_command_lines: false,
    signals_can_be_sent: true,
    killed: 128 + 9,
    ended_by_signal: |signal| 128 + signal,
    quiet_signals: &[17, 18, 23, 28],
    stopping_signals: &[19, 20, 21, 22],

    opens_are_shared: false,
    locks_are_of_handles: false,
    told_of_writes_at_close: false,
    offsets_have_a_sign: true,
    last_offset_is_the_end: false,
    flush_skips_the_drive: false,
    flushes_mapped_files_whole: false,
    splits_file_calls: true,
    files_are_done_whole: false,
    pipes_have_a_place: false,

    no_attribute: "ENODATA",
    name_is_taken: |_| Some("EEXIST"),
    looks_at_name_first: true,
    renames_dots: "EBUSY",
    renames_by_moving: false,
    links_the_target: false,
    links_know_directories: false,
    guards_removal: false,
    devices_can_be_made: false,
    makes_names_with_a_slash: false,
    hidden_files_stay: false,
    opens_sockets: Some("ENXIO"),
    watchers_hear_names: true,
    has_streams: false,

    close_wakes_all: false,
    tells_partial_sends: true,
    no_more_sockets: "EMFILE",
    no_name_is_refused: false,
    only_sockets_are_connected: false,
    ends_before_it_resets: false,
};
