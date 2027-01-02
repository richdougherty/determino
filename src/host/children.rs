//! Processes that the program starts, as the real system runs them. For the machine each is a process that does nothing by itself.
//! What goes through the pipes between the two is carried.

use super::connection::{bytes_of, Reader, WAITS};
use super::files::{joined, Files};
use super::posix::{ChildStdio, Command, FileTarget, Number, Posix};
use crate::disk::Error;
use crate::guest::calls::Launch;
use crate::guest::{stop, Answer, Request, Stop};
use crate::os::{flags, Machine, Program, Thing};
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

const PIECE: usize = 1 << 16;
const DIRECTORY: u32 = 0o040000;

/// An end of a pipe of the machine's that a child has.
#[derive(Clone, Serialize, Deserialize)]
struct Pipe {
    of: u32,
    /// The open file that keeps it open.
    open: u32,
    goes: Goes,
}

#[derive(Clone, Serialize, Deserialize)]
enum Goes {
    /// What the program writes to the child: so much is on its way.
    In(usize),
    Out(Reader),
}

#[derive(Clone, Default, Serialize, Deserialize)]
pub(super) struct Children {
    pipes: BTreeMap<Number, Pipe>,
    /// Those that run: the machine's number for each, and the system's.
    run: BTreeMap<Number, (u32, i64)>,
}

fn words(bytes: &[u8]) -> Vec<&[u8]> {
    let mut all: Vec<_> = bytes.split(|b| *b == 0).collect();
    all.pop();
    all
}

/// Where the program is, as the JDK's own helper looks for it.
fn finds(os: &mut dyn Posix, program: &[u8], directory: &str, path: &str) -> Result<Vec<u8>, Error> {
    let mut can_run = |p: Vec<u8>| match os.stat(FileTarget::Path(&p)) {
        Ok(m) if m.mode & 0o170000 == 0o100000 && m.mode & 0o111 != 0 => Ok(p),
        Ok(_) => Err("EACCES"),
        Err(e) => Err(e),
    };
    if program.contains(&b'/') {
        return can_run(joined(directory, program));
    }
    let mut wrong = "ENOENT";
    for place in path.split(':') {
        let place = joined(directory, if place.is_empty() { b"." } else { place.as_bytes() });
        match can_run([&place, &b"/"[..], program].concat()) {
            Err("EACCES") => wrong = "EACCES",
            Err(_) => {}
            found => return found,
        }
    }
    Err(wrong)
}

impl Children {
    /// Whether this process of the machine's is one.
    pub(super) fn has(&self, p: u32) -> bool {
        self.run.values().any(|r| r.0 == p)
    }

    pub(super) fn reader(&mut self, n: Number) -> Option<&mut Reader> {
        match self.pipes.get_mut(&n)? {
            Pipe { goes: Goes::Out(r), .. } => Some(r),
            _ => None,
        }
    }

    pub(super) fn wrote(&mut self, n: Number, count: usize) {
        if let Some(Pipe { goes: Goes::In(waits), .. }) = self.pipes.get_mut(&n) {
            *waits -= count;
        }
    }

    pub(super) fn answers(
        &mut self,
        machine: &mut Machine,
        files: &Files,
        os: &mut dyn Posix,
        who: (u32, u32),
        r: &Request,
    ) -> Result<Option<Result<Answer, Error>>, Stop> {
        match r {
            Request::Launch(l) => Ok(Some(self.launches(machine, files, os, who, l)?.map(Answer::Word))),
            Request::Signals { process, signal } => {
                let child = self.run.values().find(|r| r.1 == *process);
                Ok(child.map(|c| os.signals(c.1, *signal).map(|()| Answer::Word(0))))
            }
            _ => Ok(None),
        }
    }

    fn launches(
        &mut self,
        machine: &mut Machine,
        files: &Files,
        os: &mut dyn Posix,
        (p, t): (u32, u32),
        l: &Launch,
    ) -> Result<Result<i64, Error>, Stop> {
        let by = &machine.processes[p as usize];
        let Program::Jvm(jvm) = &by.program else { return stop("not emulated: a process that no JVM starts") };
        // Without the 0 that ends it.
        let text = |b| bytes_of(machine, (p, t), b).split(|b| *b == 0).next().unwrap_or_default().to_vec();
        let program = text(&l.program);
        let directory = match &l.directory {
            Some(d) => joined(&by.directory, &files.to_host_path(&text(d))),
            None => by.directory.clone().into_bytes(),
        };
        let about = os.stat(FileTarget::Path(&directory));
        if let Err(e) = about.and_then(|m| if m.mode & 0o170000 == DIRECTORY { Ok(()) } else { Err("ENOTDIR") }) {
            return Ok(Err(e));
        }
        let shown = String::from_utf8_lossy(&directory).into_owned();
        let path = jvm.environment.iter().find_map(|e| e.strip_prefix("PATH=")).unwrap_or("/bin:/usr/bin");
        let found = match finds(os, &files.to_host_path(&program), &shown, path) {
            Ok(found) => found,
            Err(e) => return Ok(Err(e)),
        };
        let arguments = bytes_of(machine, (p, t), &l.words);
        let environment = match &l.environment {
            Some(e) => bytes_of(machine, (p, t), e),
            None => jvm.environment.iter().flat_map(|e| e.bytes().chain([0])).collect(),
        };
        let theirs = l.numbers.map(|fd| by.number(fd));
        let mut has = [ChildStdio::Nothing; 3];
        for (i, open) in theirs.iter().enumerate() {
            let Some(n) = open else { continue };
            let of = &machine.open[n];
            has[i] = match &of.thing {
                Thing::Console if i == 0 => ChildStdio::Ours(0),
                Thing::Console => ChildStdio::Ours(if of.flags & flags::ERRORS != 0 { 2 } else { 1 }),
                Thing::HostFile(f) => ChildStdio::File(*f),
                Thing::Pipe { writes: true, .. } if i == 2 && theirs[1] == *open => ChildStdio::Same,
                Thing::Pipe { writes, .. } if *writes == (i > 0) => ChildStdio::Pipe,
                other => {
                    return stop(format!("not emulated: a host process with {other:?} as its file descriptor {i}"))
                }
            };
        }
        let all = |bytes: &[u8]| words(bytes).into_iter().map(|w| files.to_host_path(w)).collect::<Vec<_>>();
        let environment = words(&environment).into_iter().map(|e| match e.iter().position(|b| *b == b'=') {
            Some(at) => [&e[..=at], &files.to_host_path(&e[at + 1..])].concat(),
            None => e.to_vec(),
        });
        let command = Command {
            path: found,
            words: [vec![files.to_host_path(&program)], all(&arguments)].concat(),
            environment: environment.collect(),
            directory,
            has,
        };
        let child = match os.starts(&command) {
            Ok(c) => c,
            Err(e) => return Ok(Err(e)),
        };
        let shown_words = words(&arguments).into_iter().map(|w| String::from_utf8_lossy(w).into_owned()).collect();
        let new = machine.add_scripted(&String::from_utf8_lossy(&program), shown_words);
        machine.pids.insert(new, child.process);
        let process = &mut machine.processes[new as usize];
        (process.parent, process.directory) = (Some(p), shown);
        for n in std::mem::take(&mut process.numbers).into_iter().flatten() {
            machine.closed(n);
        }
        for (i, n) in child.pipes.into_iter().enumerate() {
            let (Some(n), Some(open)) = (n, theirs[i]) else { continue };
            let held = machine.open.get_mut(&open).expect("it is open");
            let Thing::Pipe { of, .. } = held.thing else { continue };
            held.users += 1;
            let goes = if i == 0 { Goes::In(0) } else { Goes::Out(Reader::default()) };
            self.pipes.insert(n, Pipe { of, open, goes });
        }
        self.run.insert(child.number, (new, child.process));
        Ok(Ok(child.process))
    }

    pub(super) fn exited(&mut self, machine: &mut Machine, n: Number, status: i32) {
        if let Some((p, _)) = self.run.remove(&n) {
            machine.ends(p, status);
            machine.notice();
        }
    }

    /// The child reads no more.
    pub(super) fn broke(&mut self, machine: &mut Machine, os: &mut dyn Posix, n: Number) {
        if let Some(pipe) = self.pipes.remove(&n) {
            os.close(n);
            machine.closed(pipe.open);
            machine.notice();
        }
    }

    pub(super) fn moves(&mut self, machine: &mut Machine, os: &mut dyn Posix) {
        let mut moved = false;
        self.pipes.retain(|n, pipe| {
            let over = match &mut pipe.goes {
                Goes::In(waits) => loop {
                    if *waits >= WAITS {
                        break false;
                    }
                    match machine.sockets.pipe_reads(pipe.of, PIECE) {
                        Ok(Ok(bytes)) if bytes.is_empty() => break *waits == 0,
                        Ok(Ok(bytes)) => {
                            *waits += bytes.len();
                            os.sends(*n, bytes);
                            moved = true;
                        }
                        _ => break false,
                    }
                },
                Goes::Out(r) => loop {
                    if r.left.is_empty() {
                        r.goes_on(*n, os);
                        break r.end.is_some();
                    }
                    let count = match machine.sockets.pipe_writes(pipe.of, r.left.make_contiguous(), false) {
                        Ok(Ok(n)) => n,
                        Ok(Err(waits)) => waits.0,
                        // Nobody reads it. The child hears of that when it writes again.
                        Err(_) => break true,
                    };
                    r.left.drain(..count);
                    moved |= count > 0;
                    if count == 0 {
                        break false;
                    }
                },
            };
            if over {
                // What is on its way still goes.
                os.close(*n);
                machine.closed(pipe.open);
                moved = true;
            }
            !over
        });
        if moved {
            machine.notice();
        }
    }

    pub(super) fn can_come(&self) -> bool {
        !self.run.is_empty() || !self.pipes.is_empty()
    }

    /// What was written to a child and isn't there yet.
    pub(super) fn has_unsent(&self) -> bool {
        self.pipes.values().any(|p| matches!(p.goes, Goes::In(waits) if waits > 0))
    }
}
