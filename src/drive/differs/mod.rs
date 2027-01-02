//! What differs between a world and an earlier one: for showing what a run changed.
//!
//! Nothing is noted while a world runs. Whoever wants to know keeps the earlier world and asks afterwards.

mod resources;

use super::inspect::read;
use super::{Value, Who};
use crate::drive::inspect::Inspects;
use crate::jvm::{Kind, Object};
use crate::memory::pages::SIZE as PAGE;
use crate::os::{Process, Program};
use crate::world::World;
pub use resources::{Changed, FileThen, Owned, SocketThen};
use serde::Serialize;

/// A value in a process's memory that isn't what it was.
#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct Cell {
    /// Machine and process.
    pub of: (u32, u32),
    pub at: u64,
    pub size: u8,
    /// As `Till.balance` or `int[4]@179784[2]`.
    pub name: String,
    pub before: i64,
    pub after: i64,
    /// The two as a debugger writes them: `3`, `true`, `'x'`, `null`, `"closed"` or `shop.Till@179784`.
    pub before_shown: String,
    pub after_shown: String,
}

/// An object that wasn't there before.
#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct Made {
    pub of: (u32, u32),
    pub at: u64,
    /// As `shop.Till@179784`.
    pub name: String,
}

/// What became of a thread.
#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub enum Moved {
    Began,
    Ended,
    /// It went on: where it stood, and where it stands, each as `shop.Till.pay:15`. The two are the same if it is
    /// still in that line.
    Went(String, String),
}

#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize)]
pub struct Changes {
    /// At the most [`MOST`], by address.
    pub cells: Vec<Cell>,
    /// How many values differ in all.
    pub cells_in_all: usize,
    /// At the most [`MOST`], the oldest first.
    pub created: Vec<Made>,
    pub created_in_all: usize,
    pub threads: Vec<(Who, Moved)>,
    /// What each machine's console has more.
    pub console: Vec<(u32, String)>,
    /// Monitors that another thread owns now, or nobody, or that their owner has entered more or fewer times.
    pub monitors: Vec<Changed<Owned>>,
    /// Files that were made, written, resized, synced or removed, by path.
    pub files: Vec<Changed<FileThen>>,
    pub sockets: Vec<Changed<SocketThen>>,
}

/// So many cells and objects are named.
pub const MOST: usize = 1000;

impl World {
    /// What is different here from an earlier state of the same world: values in memory that changed, objects that were
    /// made, threads that began, ended or went on, what was printed, monitors, files and sockets. A value of an object that is new isn't among
    /// the cells. Stores that wait in a thread's buffer aren't in memory yet, and so aren't here.
    pub fn changes_since(&self, before: &World) -> Changes {
        let mut all = Changes::default();
        for (m, machine) in (0..).zip(&self.machines) {
            let was = before.machines.get(m as usize);
            for (p, process) in (0..).zip(&machine.processes) {
                match was.and_then(|w| w.processes.get(p as usize)) {
                    Some(old) => {
                        all.of_process((m, p), old, process);
                        all.monitors.extend(resources::monitors((m, p), old, process));
                    }
                    None => all.threads.extend(process.threads.numbers().map(|t| ((m, p, t), Moved::Began))),
                }
            }
            if was.is_some() {
                all.files.extend(resources::files(m, before, self));
            }
            let from = was.map_or(0, |w| w.console.len()).min(machine.console.len());
            if from < machine.console.len() {
                all.console.push((m, String::from_utf8_lossy(&machine.console[from..]).into_owned()));
            }
        }
        all.sockets = resources::sockets(before, self);
        all
    }
}

impl Changes {
    /// Something that was there before is different: not only are there new objects, or threads that went on.
    pub(super) fn changes_what_was(&self) -> bool {
        let of_systems = self.console.is_empty() && self.files.is_empty() && self.sockets.is_empty();
        self.cells_in_all > 0 || !self.monitors.is_empty() || !of_systems
    }

    fn of_process(&mut self, of: (u32, u32), old: &Process, new: &Process) {
        let objects = |p: &Process| match &p.program {
            Program::Jvm(j) => j.objects.len(),
            Program::Toy(_) | Program::Scripted(_) => 0,
        };
        let (were, are) = (objects(old), objects(new));
        if let Program::Jvm(j) = &new.program {
            // What a class's static fields are in, and the JVM's own words, are no objects of the program's.
            let is_one = |o: &&Object| !matches!(o.kind, Kind::Statics | Kind::Raw);
            let made = || j.objects.range(were.min(are), are).map(|(_, o)| o).filter(is_one);
            self.created_in_all += made().count();
            let room = MOST.saturating_sub(self.created.len());
            self.created.extend(made().take(room).map(|o| Made { of, at: o.at, name: new.place(o.at) }));
        }
        // Whose word this is: 0 for nobody's, else the object's number and one.
        let owner = |a: u64| match &new.program {
            Program::Jvm(j) => j.owners.get(crate::jvm::heap::word_of(a as i64)) as usize,
            Program::Toy(_) | Program::Scripted(_) => 0,
        };
        // A collection gave its memory back.
        let went = |a: u64| new.jvm().is_some_and(|j| j.was_collected(a as i64));
        let (a, b) = (&old.memory.space.own, &new.memory.space.own);
        let mut at = 0;
        let end = a.len().min(b.len());
        while at < end {
            // Far the most of it is the same.
            let far = ((at / PAGE as u64 + 1) * PAGE as u64).min(end);
            if a.is_same(b, at, far) {
                at = far;
                continue;
            }
            if a.byte(at) == b.byte(at) || owner(at) > were || went(at) {
                at += 1;
                continue;
            }
            let (name, from, size, after) = new.value(at);
            self.cells_in_all += 1;
            if self.cells.len() < MOST {
                let before = old.value(from).3;
                let (before_shown, after_shown) = (shown(old, from, before), shown(new, from, after));
                self.cells.push(Cell { of, at: from, size, name, before, after, before_shown, after_shown });
            }
            at = (from + size.max(1) as u64).max(at + 1);
        }
        for (t, is) in new.threads.numbered() {
            let who = (of.0, of.1, t);
            let all = |p: &Process| p.whereabouts(t).lines().next().unwrap_or("").trim().to_string();
            let moved = match (old.threads.get(t), is) {
                (None, _) => Moved::Began,
                (Some(was), is) if !was.gone && is.gone => Moved::Ended,
                (Some(was), is) if was.gone || is.gone => continue,
                _ if all(old) == all(new) => continue,
                _ => Moved::Went(old.stands_shown(t), new.stands_shown(t)),
            };
            self.threads.push((who, moved));
        }
        let has_ended = |t: &&u32| new.threads.get(**t).is_none();
        self.threads.extend(old.living.iter().filter(has_ended).map(|t| ((of.0, of.1, *t), Moved::Ended)));
    }

    /// All of it as JSON, for whoever reads it from another language.
    pub fn json(&self) -> String {
        serde_json::to_string(self).expect("it is plain data")
    }

    /// A line for each, in the words of a debugger.
    pub fn shown(&self) -> String {
        let mut out = String::new();
        for c in &self.cells {
            out += &format!("{} = {} (was {})\n", c.name, c.after_shown, c.before_shown);
        }
        if self.cells_in_all > self.cells.len() {
            out += &format!("and {} more values\n", self.cells_in_all - self.cells.len());
        }
        for m in &self.created {
            out += &format!("new {}\n", m.name);
        }
        if self.created_in_all > self.created.len() {
            out += &format!("and {} more objects\n", self.created_in_all - self.created.len());
        }
        for ((m, p, t), moved) in &self.threads {
            out += &match moved {
                Moved::Began => format!("thread {m}/{p}/{t} began\n"),
                Moved::Ended => format!("thread {m}/{p}/{t} ended\n"),
                Moved::Went(from, to) if from == to => format!("thread {m}/{p}/{t} continued in {to}\n"),
                Moved::Went(from, to) => format!("thread {m}/{p}/{t}: {from} -> {to}\n"),
            };
        }
        out.extend(self.monitors.iter().map(|c| format!("monitor {}\n", c.shown)));
        out.extend(self.files.iter().map(|c| format!("file {}:{}\n", c.machine, c.shown)));
        out.extend(self.sockets.iter().map(|c| format!("socket {}\n", c.shown)));
        for (m, text) in &self.console {
            out += &format!("console {m}: {text:?}\n");
        }
        out
    }
}

/// A value of a process's memory as a debugger writes it, by the kind of the field or the element that it is in.
pub(super) fn shown(process: &Process, at: u64, v: i64) -> String {
    let Some(place) = process.jvm().and_then(|j| j.typed(at)) else { return v.to_string() };
    shown_value(process, &read(place.each, &place.descriptor, v))
}

/// The same of a value whose type is known.
pub(super) fn shown_value(process: &Process, v: &Value) -> String {
    match *v {
        Value::Truth(b) => b.to_string(),
        Value::Char(c) => format!("{:?}", char::from_u32(c as u32).unwrap_or(char::REPLACEMENT_CHARACTER)),
        Value::Whole(n) => n.to_string(),
        Value::Float(f) => f.to_string(),
        Value::Reference(0) => "null".into(),
        Value::Reference(r) => match process.jvm().and_then(|j| j.java_text(r, &process.memory)) {
            Some(text) => format!("{:?}", text.chars().take(60).collect::<String>()),
            None => process.place(r as u64),
        },
    }
}
