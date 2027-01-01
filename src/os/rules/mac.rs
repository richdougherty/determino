//! macOS.

use super::Rules;
use crate::disk::system::MAC_TEMPORARY;
use crate::os::Machine;
use determino_base::clock::Counter;

pub(super) const RULES: Rules = Rules {
    begins,
    grain_of_processor_time: 1,
    waits_end_at_ticks: false,

    children_are_reaped: true,
    exit_status: |status| status & 0xff,
    has_command_lines: false,
    signals_can_be_sent: true,
    killed: 128 + 9,
    ended_by_signal: |signal| 128 + signal,
    quiet_signals: &[16, 19, 20, 23, 28, 29],
    stopping_signals: &[17, 18, 21, 22],

    opens_are_shared: false,
    locks_are_of_handles: false,
    told_of_writes_at_close: false,
    offsets_have_a_sign: true,
    last_offset_is_the_end: false,
    flush_skips_the_drive: true,
    flushes_mapped_files_whole: false,
    splits_file_calls: false,
    files_are_done_whole: false,
    pipes_have_a_place: false,

    no_attribute: "ENOATTR",
    name_is_taken: |is_root| Some(if is_root { "EISDIR" } else { "EEXIST" }),
    looks_at_name_first: true,
    renames_dots: "EINVAL",
    renames_by_moving: false,
    links_the_target: true,
    links_know_directories: false,
    guards_removal: false,
    devices_can_be_made: false,
    makes_names_with_a_slash: false,
    hidden_files_stay: false,
    opens_sockets: Some("EOPNOTSUPP"),
    watchers_hear_names: false,
    has_streams: false,

    close_wakes_all: false,
    tells_partial_sends: true,
    no_more_sockets: "EMFILE",
    no_name_is_refused: false,
    only_sockets_are_connected: true,
    ends_before_it_resets: false,
};

/// Apple's processors count 24 million a second, and the wall clock is told in whole microseconds.
fn begins(machine: &mut Machine) {
    machine.counter = Counter { cycles: 24_000_000, hertz: 24_000_000, ..machine.counter };
    machine.clocks.real_grain = 1_000;
    machine.disk.links_to_private();
    let temporary = machine.disk.folder(MAC_TEMPORARY).expect("nothing is there yet");
    machine.disk.set_owner(temporary, machine.disk.user);
    machine.disk.settle();
}
