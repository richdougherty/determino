//! Output that may say too much: a thread sends or prints something after it wrote to a file, and a power failure at that moment would
//! lose what it wrote. Whether the output promises anything of the file is for the reader to judge.
//!
//! As with [`super::access_log`], nothing has to be noted in advance: the history is done again
//! ([`crate::drive::History::unsynced_outputs`]).

use super::{Origin, Who};
use crate::guest::{Answer, NetCall, Request};
use crate::os::Thing;
use crate::world::World;
use std::collections::{BTreeMap, BTreeSet};

/// The first output of a thread, at this place in the code, after a write that wasn't durable by then.
#[derive(Clone, PartialEq, Debug)]
pub struct UnsyncedOutput {
    /// The thread's name.
    pub thread: String,
    /// The file.
    pub path: String,
    /// The last call by which the thread changed it: `write`, `create`, `rename` and so on.
    pub does: &'static str,
    pub written: Origin,
    pub written_at: String,
    /// `console`, or a socket's addresses, as `10.0.0.1:5000 -> 10.0.0.2:80`.
    pub to: String,
    pub sent: Origin,
    pub sent_at: String,
    /// How often this output came after that write.
    pub times: u64,
}

#[derive(Clone, Debug)]
struct Changed {
    does: &'static str,
    origin: Origin,
}

/// Where the program wrote, where it sent, and the file.
type Places = (Option<(u32, u32)>, Option<(u32, u32)>, String);

#[derive(Clone, Debug, Default)]
pub struct Unsynced {
    /// What each thread changed, by the file's path, unless it was found to be durable since.
    changed: BTreeMap<(Who, String), Changed>,
    found: Vec<UnsyncedOutput>,
    known: BTreeMap<((u32, u32), Places), usize>,
}

/// What a request does, seen before it is answered.
pub(crate) enum Sees {
    Changes { does: &'static str, path: String },
    Sends(String),
}

impl World {
    /// From now on it is noted which thread changes which file, and what it sends or prints. The world takes the same steps, more slowly.
    pub fn log_unsynced_outputs(&mut self) {
        self.outside.notes.unsynced = Some(Box::default());
    }

    /// Since [`World::log_unsynced_outputs`], in the order in which they came.
    pub fn unsynced_outputs(&self) -> &[UnsyncedOutput] {
        self.outside.notes.unsynced.as_ref().map_or(&[], |u| &u.found)
    }

    /// Before a request of a thread is answered.
    pub(crate) fn sees_output(&self, (m, p, t): Who, r: &Request) -> Option<Sees> {
        let machine = self.machines.get(m as usize)?;
        let process = machine.processes.get(p as usize)?;
        if let Some(change) = machine.file_change(p, t).ok()? {
            let path = change.to.unwrap_or(change.path);
            return Some(Sees::Changes { does: change.does, path });
        }
        let (Request::Write { fd, .. } | Request::Net { fd, call: NetCall::Send { .. } }) = r else { return None };
        // The JDK sends too, by itself: to wake a selector, say.
        process.stands_in_own(t)?;
        let open = process.number(*fd)?;
        match &machine.open.get(&open)?.thing {
            Thing::Console => Some(Sees::Sends("console".into())),
            Thing::Socket(_) => Some(Sees::Sends(self.open_shown(m, open)?.1)),
            _ => None,
        }
    }

    /// After it was answered, and before the thread goes on.
    pub(crate) fn notes_output(&mut self, who: Who, sees: Sees, answer: &Answer) {
        if matches!(answer, Answer::Error(_) | Answer::Asleep) || self.outside.notes.unsynced.is_none() {
            return;
        }
        let Some(process) = self.process_of((who.0, who.1)) else { return };
        let place = process.stands_in_own(who.2);
        let origin = Origin { who, step: self.outside.steps + 1, place, thread: process.thread_object(who.2) };
        match sees {
            // A directory's too: with that the names in it are safe.
            Sees::Changes { does: "sync", .. } => {
                let noted = self.outside.notes.unsynced.as_ref().expect("just now");
                let on_it = noted.changed.keys().filter(|(by, _)| by.0 == who.0).map(|(_, path)| path);
                let safe: BTreeSet<_> = on_it.filter(|path| self.is_durable(who.0, path)).cloned().collect();
                let noted = self.outside.notes.unsynced.as_mut().expect("just now");
                noted.changed.retain(|(by, path), _| by.0 != who.0 || !safe.contains(path));
            }
            // The JDK's own files are no business of the program's.
            Sees::Changes { does, path } if place.is_some() => {
                let noted = self.outside.notes.unsynced.as_mut().expect("just now");
                noted.changed.insert((who, path), Changed { does, origin });
            }
            Sees::Changes { .. } => {}
            Sees::Sends(to) => self.compares(who, to, origin),
        }
    }

    fn compares(&mut self, who: Who, to: String, sent: Origin) {
        let noted = self.outside.notes.unsynced.as_ref().expect("the caller looked");
        let mine = noted.changed.range((who, String::new())..).take_while(|((by, _), _)| *by == who);
        let mine: Vec<_> = mine.map(|((_, path), c)| (path.clone(), c.clone())).collect();
        let (safe, open): (Vec<_>, Vec<_>) = mine.into_iter().partition(|(path, _)| self.is_durable(who.0, path));
        let shown = |o: Origin| self.place_then(o).unwrap_or_default();
        let new = |(path, c): (String, Changed)| {
            let key = ((who.0, who.1), (c.origin.place, sent.place, path.clone()));
            let found = UnsyncedOutput {
                thread: self.name_then(sent).unwrap_or_default(),
                path,
                does: c.does,
                written: c.origin,
                written_at: shown(c.origin),
                to: to.clone(),
                sent,
                sent_at: shown(sent),
                times: 1,
            };
            (key, found)
        };
        let new: Vec<_> = open.into_iter().map(new).collect();
        let noted = self.outside.notes.unsynced.as_mut().expect("just now");
        safe.into_iter().for_each(|(path, _)| _ = noted.changed.remove(&(who, path)));
        for (key, found) in new {
            match noted.known.get(&key) {
                Some(&n) => noted.found[n].times += 1,
                None => {
                    noted.known.insert(key, noted.found.len());
                    noted.found.push(found);
                }
            }
        }
    }

    /// Whether the file is there after a power failure now, as it is. One that is gone, or has another name now, is nobody's concern.
    fn is_durable(&self, m: u32, path: &str) -> bool {
        let files = self.list_files(m, path).unwrap_or_default();
        files.iter().find(|f| f.path == path && !f.is_unlinked).is_none_or(|f| f.is_durable)
    }
}

#[cfg(test)]
mod tests {
    use crate::drive::history::History;
    use crate::drive::{java_machine, started, Run, Wanted};
    use crate::memory::Memory;
    use crate::world::World;

    fn ran(how: &str) -> History {
        let classes = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/guests/classes");
        let mut machine = java_machine("m0", Memory::named("plain").unwrap(), &classes, "SaysSaved").unwrap();
        machine.disk.with_ext4(4096);
        machine.set_arguments(&[how.into()]);
        let mut world = World::default();
        world.add(started(machine).unwrap());
        let mut h = History::new(world);
        h.run(&Run::default()).unwrap();
        h
    }

    #[test]
    fn output_after_a_write_that_is_not_durable_is_listed() {
        let mut h = ran("unsynced");
        let found = h.unsynced_outputs().unwrap();
        let shown: Vec<_> =
            found.iter().map(|f| (&*f.path, f.does, &*f.written_at, &*f.to, &*f.sent_at, f.times)).collect();
        assert_eq!(shown, [("/app/orders", "write", "SaysSaved.save:15", "console", "SaysSaved.main:31", 2)]);
        assert!(found[0].thread == "main" && found[0].written.step < found[0].sent.step);
        let mut a = h.analyze(&Wanted { unsynced_outputs: true, ..Wanted::default() }).unwrap();
        a.advance(u64::MAX).unwrap();
        assert_eq!(a.result().unsynced_outputs().unwrap(), found);
    }

    #[test]
    fn output_after_force_and_of_a_thread_that_wrote_nothing_is_not() {
        assert_eq!(ran("synced").unsynced_outputs().unwrap(), []);
        assert_eq!(ran("other").unsynced_outputs().unwrap(), []);
    }
}
