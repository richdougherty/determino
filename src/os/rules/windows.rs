//! Windows. What it has beside what others have is in `os/windows.rs`.

use super::Rules;
use crate::os::windows::TEMPORARY;
use crate::os::Machine;
use determino_base::clock::Counter;

pub(super) const RULES: Rules = Rules {
    begins,
    grain_of_processor_time: 1,
    waits_end_at_ticks: true,

    children_are_reaped: false,
    exit_status: |status| status,
    has_command_lines: true,
    signals_can_be_sent: false,
    killed: 1,
    ended_by_signal: |_| 3,
    quiet_signals: &[17, 18, 23, 28],
    stopping_signals: &[],

    opens_are_shared: true,
    locks_are_of_handles: true,
    told_of_writes_at_close: true,
    offsets_have_a_sign: false,
    last_offset_is_the_end: true,
    flush_skips_the_drive: false,
    flushes_mapped_files_whole: true,
    splits_file_calls: false,
    files_are_done_whole: true,
    pipes_have_a_place: true,

    no_attribute: "ENODATA",
    name_is_taken: |_| None,
    looks_at_name_first: false,
    renames_dots: "EINVAL",
    renames_by_moving: true,
    links_the_target: false,
    links_know_directories: true,
    guards_removal: true,
    devices_can_be_made: true,
    makes_names_with_a_slash: true,
    hidden_files_stay: true,
    opens_sockets: None,
    watchers_hear_names: true,
    has_streams: true,

    close_wakes_all: true,
    tells_partial_sends: false,
    no_more_sockets: "WSAEMFILE",
    no_name_is_refused: true,
    only_sockets_are_connected: false,
    ends_before_it_resets: true,
};

/// The counter that programs are given goes at 10 million a second, whatever the processor's does.
fn begins(machine: &mut Machine) {
    machine.counter = Counter { cycles: 10_000_000, hertz: 10_000_000, ..machine.counter };
    machine.clocks.real_grain = 100;
    machine.disk.folder(TEMPORARY).expect("nothing is there yet");
    machine.disk.settle();
}
