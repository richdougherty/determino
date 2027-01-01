//! What a program has left open: files, sockets and selectors that nothing of it can close any more, each with the calls that
//! opened it.
//!
//! As with [`super::access_log`], nothing has to be noted in advance: the history is done again
//! ([`crate::drive::History::leaked_files`]).

use super::{Call, Origin, Who};
use crate::disk;
use crate::guest::Request;
use crate::jvm::Jvm;
use crate::net::sockets::{Kind, State};
use crate::os::{Open, Thing};
use crate::world::World;
use std::collections::BTreeMap;

/// Something that a process has open, or had open when it ended.
#[derive(Clone, PartialEq, Debug)]
pub struct LeakedFile {
    /// The machine and the process.
    pub of: (u32, u32),
    /// The process's number for it.
    pub descriptor: u32,
    /// `file`, `socket`, `selector` or `pipe`.
    pub kind: &'static str,
    /// A file's path; a socket's addresses, as `10.0.0.1:5000 -> 10.0.0.2:80`, or what else there is to say.
    pub name: String,
    pub opened: Origin,
    /// Where the program's own code was, as `shop.Till.pay:15`, or else the innermost call.
    pub location: String,
    /// The thread's name then, and the calls it was in, the innermost first.
    pub thread: String,
    pub calls: Vec<Call>,
    /// The process has ended with it open.
    pub has_ended: bool,
    /// The program can come to the object that would close it: one that a static field refers to, say.
    pub is_reachable: bool,
    /// The JDK opened it for itself: no code of the program's was under way, or it is a file of the JDK or of the class path.
    pub is_jdks: bool,
}

/// The process and its descriptor.
type Place = ((u32, u32), u32);

impl LeakedFile {
    /// The program's calls as `shop.Till.pay:15`, the innermost first, without what the JVM does before the first.
    pub fn stack(&self) -> Vec<String> {
        self.calls.iter().filter(|c| !c.class.is_empty()).map(shown_call).collect()
    }
}

fn shown_call(c: &Call) -> String {
    format!("{}.{}{}", c.class, c.method, c.line.map_or(String::new(), |l| format!(":{l}")))
}

#[derive(Clone, Debug, Default)]
pub struct OpenFiles {
    /// By process and descriptor, with the number that the kernel has for it.
    open: BTreeMap<Place, (u32, LeakedFile)>,
    /// What processes had open when they ended.
    left: Vec<LeakedFile>,
}

impl World {
    /// From now on it is noted what each thing that is opened was opened by. The world takes the same steps, more slowly.
    pub fn log_open_files(&mut self) {
        self.outside.notes.files = Some(Box::default());
    }

    /// Of what was opened since [`World::log_open_files`]: first what processes left open when they ended, and then what is open now.
    pub fn open_files(&self) -> Vec<LeakedFile> {
        let Some(files) = &self.outside.notes.files else { return vec![] };
        let mut all = files.left.clone();
        for (m, machine) in (0..).zip(&self.machines) {
            for p in 0..machine.processes.len() as u32 {
                all.extend(self.open_in((m, p)));
            }
        }
        all
    }

    fn open_in(&self, of: (u32, u32)) -> Vec<LeakedFile> {
        let Some((files, process)) = self.outside.notes.files.as_ref().zip(self.process_of(of)) else { return vec![] };
        let mine: Vec<_> = files.open.range((of, 0)..=(of, u32::MAX)).collect();
        if mine.is_empty() {
            return vec![];
        }
        let held = process.descriptors_held();
        let now = |(at, (open, f)): (&Place, &(u32, LeakedFile))| {
            // A socket has come to its addresses since. A file may have no name any more.
            let name = self.open_shown(of.0, *open).map_or(f.name.clone(), |(_, name)| name);
            LeakedFile { name, is_reachable: held.contains(&at.1), ..f.clone() }
        };
        mine.into_iter().map(now).collect()
    }

    /// Before a request that a process ends with.
    pub(crate) fn before_an_end(&mut self, (m, p, t): Who, r: &Request) {
        let Some(process) = self.process_of((m, p)) else { return };
        let is_last = || (0..).zip(&process.threads).all(|(n, other)| other.gone || n == t);
        if !matches!(r, Request::End(_)) && !(matches!(r, Request::Exit) && is_last()) {
            return;
        }
        let left = self.open_in((m, p)).into_iter().map(|f| LeakedFile { has_ended: true, ..f }).collect::<Vec<_>>();
        self.outside.notes.files.as_mut().expect("the caller looked").left.extend(left);
    }

    /// After a thread's request was answered, and before the thread goes on.
    pub(crate) fn notes_open_files(&mut self, who: Who) {
        let of = (who.0, who.1);
        let Some((files, process)) = self.outside.notes.files.as_ref().zip(self.process_of(of)) else { return };
        let machine = &self.machines[who.0 as usize];
        let counts = |open: &u32| {
            use Thing::{File, Pipe, Queue, Socket};
            let thing = machine.open.get(open).map(|o| &o.thing);
            matches!(thing, Some(File(disk::Place::Node(_)) | Socket(_) | Queue(_) | Pipe { .. }))
        };
        let before = files.open.range((of, 0)..=(of, u32::MAX)).map(|((_, n), (open, _))| (*n, *open));
        let now = (0..).zip(&process.numbers).filter_map(|(n, open)| Some((n, (*open)?)));
        let now = now.filter(|(_, open)| counts(open));
        if before.eq(now.clone()) {
            return;
        }
        let new: Vec<_> = now
            .filter(|(n, open)| files.open.get(&(of, *n)).is_none_or(|was| was.0 != *open))
            .filter_map(|(n, open)| Some(((of, n), (open, self.opened(who, n, open)?))))
            .collect();
        let gone: Vec<_> = files.open.range((of, 0)..=(of, u32::MAX)).map(|(at, _)| *at).collect();
        let gone: Vec<_> =
            gone.into_iter().filter(|(_, n)| process.number(*n) != Some(files.open[&(of, *n)].0)).collect();
        let files = self.outside.notes.files.as_mut().expect("just now");
        gone.iter().for_each(|at| _ = files.open.remove(at));
        files.open.extend(new);
    }

    fn opened(&self, who: Who, descriptor: u32, open: u32) -> Option<LeakedFile> {
        let (kind, name) = self.open_shown(who.0, open)?;
        let process = self.process_of((who.0, who.1))?;
        let jvm = process.jvm();
        let own = process.stands_in_own(who.2);
        let calls = self.calls(who);
        // Such as the socket that the JDK puts in the place of one that is closed while threads use it.
        let is_own = |c: &Call| process.is_programs(&c.class);
        let is_once = calls.iter().take_while(|c| !is_own(c)).any(|c| c.method == "<clinit>");
        let is_of_the_path = |j: &Jvm| j.class_path.split([':', ';']).any(|at| at == name);
        let is_jdks_file = kind == "file" && (name.starts_with("/jdk/") || jvm.is_some_and(is_of_the_path));
        let thread = process.thread_object(who.2);
        let shown = own.and_then(|at| process.place_shown(at));
        let location = shown.unwrap_or_else(|| calls.first().map_or(String::new(), shown_call));
        let opened = Origin { who, step: self.outside.steps + 1, place: own, thread };
        Some(LeakedFile {
            of: (who.0, who.1),
            descriptor,
            kind,
            name,
            opened,
            location,
            thread: self.name_then(opened).unwrap_or_default(),
            calls,
            has_ended: false,
            is_reachable: true,
            is_jdks: own.is_none() || is_once || is_jdks_file,
        })
    }

    /// What it is and its name. None: nothing that a program opens by itself, such as the console or a counter of a selector's.
    pub(super) fn open_shown(&self, m: u32, open: u32) -> Option<(&'static str, String)> {
        let machine = self.machines.get(m as usize)?;
        let Open { thing, .. } = machine.open.get(&open)?;
        Some(match thing {
            Thing::File(disk::Place::Node(n)) => ("file", machine.disk.path_of(*n)?),
            Thing::Socket(s) => {
                let s = machine.sockets.sockets.get(s)?;
                let how = match (s.kind, s.state, s.remote) {
                    (Kind::Path, ..) => {
                        let path = [&s.path, &s.remote_path].into_iter().find(|p| !p.is_empty());
                        return Some((
                            "socket",
                            path.map_or(String::new(), |p| String::from_utf8_lossy(p).into_owned()),
                        ));
                    }
                    (_, _, Some(to)) => format!(" -> {to}"),
                    (Kind::Datagram, ..) => " (datagrams)".into(),
                    (_, State::Listening, _) => " (listening)".into(),
                    _ => String::new(),
                };
                ("socket", format!("{}{how}", s.local))
            }
            Thing::Queue(_) => ("selector", String::new()),
            Thing::Pipe { writes, .. } => {
                ("pipe", if *writes { "its end for writing" } else { "its end for reading" }.into())
            }
            _ => return None,
        })
    }
}

#[cfg(test)]
mod tests {
    use crate::drive::history::History;
    use crate::drive::{java_machine, started, LeakedFile, Point, Run, Wanted, Who};
    use crate::memory::Memory;
    use crate::world::World;

    fn left_open(how: &str) -> History {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let machine = java_machine("m0", Memory::named("plain").unwrap(), &classes, "LeftOpen");
        let mut world = World::default();
        let mut machine = machine.unwrap();
        machine.set_arguments(&[how.into()]);
        world.add(started(machine).unwrap());
        History::new(world)
    }

    fn at(method: &str) -> (Vec<Who>, Point) {
        (vec![(0, 0, 0)], Point::Method(format!("LeftOpen.{method}")))
    }

    fn said(all: &[LeakedFile]) -> Vec<String> {
        let own = |f: &LeakedFile| f.calls.iter().find(|c| c.class == "LeftOpen").map(|c| c.method.clone());
        all.iter().map(|f| format!("{} {} by {} in {}", f.kind, f.name, f.thread, own(f).unwrap_or_default())).collect()
    }

    #[test]
    fn what_is_left_open_is_found_with_who_opened_it() {
        let mut h = left_open("leaks");
        h.run(&Run { points: vec![at("leakyAsk")], ..Run::default() }).unwrap();
        let empty = "file /app/empty by main in leaky";
        assert_eq!(said(&h.leaked_files(false).unwrap()), [empty]);
        h.run(&Run::default()).unwrap();
        assert_eq!(h.console(0), "first nothing 42\n");
        let found = h.leaked_files(false).unwrap();
        assert_eq!(said(&found), [empty, "socket 127.0.0.1:32768 -> 127.0.0.1:7000 by main in leakyAsk"]);
        assert!(found.iter().all(|f| f.has_ended && f.opened.step < h.steps()));
        assert_eq!(found[0].location, "LeftOpen.leaky:30");
        assert_eq!(found[0].stack().last().unwrap(), "LeftOpen.main:21");
        // What a static field refers to is no leak, but it was open.
        let log = |f: &LeakedFile| f.name == "/app/log" && f.is_reachable && !f.is_jdks;
        assert!(h.leaked_files(true).unwrap().iter().any(log));
        let mut a = h.analyze(&Wanted { open_files: true, ..Wanted::default() }).unwrap();
        a.advance(u64::MAX).unwrap();
        assert_eq!(a.result().leaked_files(false).unwrap(), found);
    }

    #[test]
    fn what_is_closed_or_can_still_be_is_not_found() {
        let mut h = left_open("closes");
        h.run(&Run { points: vec![at("carefulAsk")], ..Run::default() }).unwrap();
        assert_eq!(said(&h.leaked_files(false).unwrap()), [""; 0]);
        h.run(&Run::default()).unwrap();
        assert_eq!(h.console(0), "first nothing 42\n");
        assert_eq!(said(&h.leaked_files(false).unwrap()), [""; 0]);
    }
}
