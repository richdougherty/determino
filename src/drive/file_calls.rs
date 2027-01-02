//! The system calls that change files in a run, one after another, and one of them that fails: [`Run::calls`].

use crate::disk::Error;
use crate::drive::{FileChange, Run, Who};
use crate::guest::Stop;
use crate::world::{Step, World};
use std::fmt;
use std::str::FromStr;

/// How a call fails.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum SyscallFault {
    /// With this error, and nothing happens. The next calls go well.
    Error(Error),
    /// The disk is full from here on: there is room for all that this call needs but its last page.
    Full,
    /// It is no failure: a read or write that transfers only so many bytes. With this the calls that are counted are those
    /// that would transfer more, of files, connections and pipes.
    Short(u32),
}

impl fmt::Display for SyscallFault {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        match self {
            SyscallFault::Error(e) => f.write_str(e),
            SyscallFault::Full => f.write_str("disk_full"),
            SyscallFault::Short(n) => write!(f, "short {n}"),
        }
    }
}

impl FromStr for SyscallFault {
    type Err = String;

    fn from_str(word: &str) -> Result<SyscallFault, String> {
        if word == "disk_full" {
            return Ok(SyscallFault::Full);
        }
        if let Some(n) = word.strip_prefix("short ").and_then(|n| n.parse().ok()).filter(|n| *n > 0) {
            return Ok(SyscallFault::Short(n));
        }
        let known = crate::disk::system::error_named(word);
        known
            .map(SyscallFault::Error)
            .ok_or_else(|| format!("unknown error {word:?}; expected an errno such as \"EIO\" or \"disk_full\""))
    }
}

/// A call that changes files, as a thread stood before it.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct FileSyscall {
    pub who: Who,
    pub change: FileChange,
    /// Where the thread stood in the innermost method that isn't the JDK's own: `shop.Store.save:15`.
    pub place: Option<String>,
    /// The errors that it can well have, the likeliest first.
    pub errors: Vec<Error>,
}

/// What a run has seen of them.
#[derive(Clone)]
pub(super) struct Calls {
    fails: Option<(u64, SyscallFault)>,
    pub(super) found: Vec<FileSyscall>,
    /// This thread stands before one that is counted already.
    counted: Option<Who>,
}

impl Calls {
    pub(super) fn of(run: &Run) -> Option<Calls> {
        run.calls.then(|| Calls { fails: run.fails, found: vec![], counted: None })
    }

    /// The thread is about to do its next step. If that is such a call, it is counted. If it is the one that is to fail, the
    /// step that sees to it.
    pub(super) fn comes(&mut self, world: &World, who: Who) -> Result<Option<Step>, Stop> {
        let call = match self.fails {
            Some((_, SyscallFault::Short(n))) => world.long_transfer(who, n)?,
            _ => world.file_syscall(who)?,
        };
        let Some(call) = call else { return Ok(None) };
        if self.counted.take_if(|w| *w == who).is_some() {
            return Ok(None);
        }
        let pages = call.change.pages;
        self.found.push(call);
        let (m, p, t) = who;
        Ok(match self.fails {
            Some((n, fault)) if n == self.found.len() as u64 => match fault {
                SyscallFault::Error(e) => Some(Step::Refused(m, p, t, e)),
                SyscallFault::Short(count) => Some(Step::Short(m, p, t, count)),
                SyscallFault::Full => {
                    self.counted = Some(who);
                    let left = world.machines[m as usize].disk.space().0;
                    Some(Step::DiskSpace(m, left.min(pages.saturating_sub(1)) as i64))
                }
            },
            _ => None,
        })
    }
}

impl World {
    /// The call that a thread stands before, if it changes files.
    pub fn file_syscall(&self, who: Who) -> Result<Option<FileSyscall>, Stop> {
        let (m, p, t) = who;
        let Some(machine) = self.machines.get(m as usize) else { return Ok(None) };
        let Some(change) = machine.file_change(p, t)? else { return Ok(None) };
        Ok(Some(FileSyscall { who, change, place: self.own_place(who), errors: machine.possible_errors(p, t)? }))
    }

    /// The read or write that a thread stands before, if it would transfer more than `n` bytes now and could transfer `n`.
    pub fn long_transfer(&self, who: Who, n: u32) -> Result<Option<FileSyscall>, Stop> {
        let (m, p, t) = who;
        let Some(change) = self.machines.get(m as usize).map_or(Ok(None), |machine| machine.could_be_short(p, t, n))?
        else {
            return Ok(None);
        };
        Ok(Some(FileSyscall { who, change, place: self.own_place(who), errors: vec![] }))
    }

    /// Where a thread stands in the innermost method that isn't the JDK's own.
    fn own_place(&self, who: Who) -> Option<String> {
        let process = self.process(who);
        process.stands_in_own(who.2).and_then(|at| process.place_shown(at))
    }
}
