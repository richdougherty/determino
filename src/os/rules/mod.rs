//! What the three systems' calls about processes, files and names differ in. All else in `os` is the same on each, and asks
//! here. Every system says each thing, so that none has something only because another has it. What a disk does is in the
//! crate of the disk, and what sockets do in `net::sockets`; both have such tables too.

mod linux;
mod mac;
mod windows;

use super::Machine;
use crate::disk::system::System;
use crate::disk::Error;
use crate::guest::CreateKind;

/// A system's table.
pub(crate) fn rules(system: System) -> &'static Rules {
    match system {
        System::Linux => &linux::RULES,
        System::Mac => &mac::RULES,
        System::Windows => &windows::RULES,
    }
}

pub(crate) struct Rules {
    // The machine.
    /// What the machine has from the start, beside what every one has.
    pub begins: fn(&mut Machine),
    /// How finely it tells the time that a process ran, in nanoseconds.
    pub grain_of_processor_time: i64,
    /// Timed waits can be over up to one step of the kernel's coarse clock before their time.
    pub waits_end_at_ticks: bool,

    // Processes and signals.
    /// A process that has ended is known until the one that started it has waited for it, once, and only that one can.
    /// Else any process can wait for any other, as often as it likes.
    pub children_are_reaped: bool,
    /// What the parent hears of how it ended.
    pub exit_status: fn(i32) -> i32,
    /// A program is started by one line of text, and found by its name with or without an ending.
    pub has_command_lines: bool,
    /// From outside, by `Step::Signal`.
    pub signals_can_be_sent: bool,
    /// How one ended that was made to end, and one that heeds nothing by this signal.
    pub killed: i32,
    pub ended_by_signal: fn(i32) -> i32,
    /// Those that nobody minds, if nothing was said of them: a child's end, that it goes on, and what happens to a socket
    /// or a window.
    pub quiet_signals: &'static [i32],
    /// Those that stop one until it is told to go on, if nothing was said of them.
    pub stopping_signals: &'static [i32],

    // Open files.
    /// Who opens a file says what others may do with it meanwhile: see `windows.rs`.
    pub opens_are_shared: bool,
    /// A lock belongs to the open file, is given back whole, and keeps others from the bytes. Else it belongs to the
    /// process, and only who asks for one hears of it.
    pub locks_are_of_handles: bool,
    /// Who watches a directory hears of what was written when the file is closed; else of each write.
    pub told_of_writes_at_close: bool,
    /// A place in a file is a number with a sign, and none is below 0.
    pub offsets_have_a_sign: bool,
    /// A write to the last place of all is one to the end, and the file's own place goes along with it.
    pub last_offset_is_the_end: bool,
    /// `fsync` leaves what it wrote in the drive's own memory. The JDK then uses a call that doesn't, if it knows to.
    pub flush_skips_the_drive: bool,
    /// The JDK writes the part of a mapped file out, and then has all of the file flushed.
    pub flushes_mapped_files_whole: bool,
    /// Reads and writes of files are done in parts where another thread can come between.
    pub splits_file_calls: bool,
    /// No read or write of a file does less than it was asked for.
    pub files_are_done_whole: bool,
    /// It says where a pipe is, though it leads nowhere.
    pub pipes_have_a_place: bool,

    // Names.
    /// What it says of a file's attribute that isn't there.
    pub no_attribute: Error,
    /// What it says of a name to be made that is there, before it looks at the directory; `true`: it is the root.
    pub name_is_taken: fn(bool) -> Option<Error>,
    /// That there is no such name comes before that the directory may not be written to.
    pub looks_at_name_first: bool,
    /// What it says of a rename from or to `.` or `..`.
    pub renames_dots: Error,
    /// A process that a script plays renames as `MoveFileEx` does.
    pub renames_by_moving: bool,
    /// `link` gives what a symbolic link leads to another name, not the link itself.
    pub links_the_target: bool,
    /// A symbolic link is one to a directory or one to a file, and is copied as a link.
    pub links_know_directories: bool,
    /// A file that others don't allow to go, or that can only be read, isn't removed.
    pub guards_removal: bool,
    /// Who makes a new file with a device's name is given the device.
    pub devices_can_be_made: bool,
    /// A new file's name may end like a directory's.
    pub makes_names_with_a_slash: bool,
    /// None is made anew in place of a hidden one.
    pub hidden_files_stay: bool,
    /// What it says of `open` for a socket's name.
    pub opens_sockets: Option<Error>,
    /// Who watches a directory is told of names; else only that something changed.
    pub watchers_hear_names: bool,
    /// A file has others in it that are opened by its name and theirs.
    pub has_streams: bool,

    // Sockets, beside what `net::sockets` has.
    /// A socket that is closed is so for the threads that sleep in a call about it, too.
    pub close_wakes_all: bool,
    /// A write that is stopped by an error or a shutdown says how much it had sent.
    pub tells_partial_sends: bool,
    /// What it says when a process that asks for a socket has as much open as it may.
    pub no_more_sockets: Error,
    /// A connection to a path that isn't there is refused; else it says that there is none.
    pub no_name_is_refused: bool,
    /// A connection to a path of another kind of file says that it is no socket; else it is refused.
    pub only_sockets_are_connected: bool,
    /// It sends the end first, if it sends both that and a reset.
    pub ends_before_it_resets: bool,
}

impl Rules {
    /// What it says when a process that asks for one of these has as much open as it may.
    pub(crate) fn when_full(&self, kind: CreateKind) -> Error {
        match kind {
            CreateKind::Socket(_) | CreateKind::SocketOfIpv6(_) | CreateKind::Dead => self.no_more_sockets,
            _ => "EMFILE",
        }
    }
}

impl Machine {
    pub(crate) fn rules(&self) -> &'static Rules {
        rules(self.system)
    }
}
