//! Calls that only one thread at a time may make: `poll` of a queue for one consumer, or any method of a class that wants its callers
//! to take turns. Such an object can keep every rule for its fields, all of them volatile, and still be used wrongly, and then
//! no data race shows it. So a call counts as a store of its own here: two on one object, from two threads, that nothing orders,
//! are a race. It is over when the method returns, so whoever learns of something that a call did halfway doesn't come after it.
//!
//! Simple: calls of the constructor don't count, and a thread that was in a method when this began isn't seen there.

use super::ledgers::Origin;
use super::point::{is_class, parted};
use super::races::{Access, Races};
use super::Who;
use crate::jvm::heap::Serial;
use crate::jvm::loaders::told;
use crate::os::{Body, Process};
use crate::world::World;
use std::collections::HashMap;

const STATIC: u16 = 0x8;

/// Whose calls take turns: of these methods, on one object.
#[derive(Clone, Debug, Default)]
pub(super) struct Exclusive {
    /// Each a method with its class, or a class for all of its methods. Two of one group take turns with one another too.
    groups: Vec<Vec<String>>,
    /// Which group a method is of, called on an object of this class.
    of: HashMap<((u32, u32), u32, u32), Option<usize>>,
    /// The last call by each thread.
    calls: HashMap<Key, Vec<Access>>,
    /// Those that a thread is in, the outermost first.
    open: HashMap<usize, Vec<Open>>,
}

#[derive(Clone, Copy, Debug)]
struct Open {
    /// How many frames there were with its own.
    deep: usize,
    /// It had the lock of a synchronized method, and is over once it lets it go.
    locked: bool,
    key: Key,
}

/// The process, the group, and the number of the object. 0: a static method.
type Key = ((u32, u32), usize, Option<Serial>);

impl Exclusive {
    pub(super) fn new(groups: Vec<Vec<String>>) -> Exclusive {
        Exclusive { groups, ..Exclusive::default() }
    }

    /// The thread at this place has ended, and another one gets it.
    pub(super) fn ends(&mut self, thread: usize) {
        self.open.remove(&thread);
    }

    /// Those of objects that no thread can come to go.
    pub(super) fn retain(&mut self, is_live: impl Fn(&(u32, u32), Option<Serial>) -> bool) {
        let open: Vec<Key> = self.open.values().flatten().map(|o| o.key).collect();
        self.calls.retain(|k, _| k.2.is_none() || is_live(&k.0, k.2) || open.contains(k));
    }

    fn group(&mut self, process: &Process, of: (u32, u32), method: u32, class: u32) -> Option<usize> {
        let groups = &self.groups;
        *self.of.entry((of, method, class)).or_insert_with(|| {
            let jvm = process.jvm()?;
            let m = &jvm.methods[method as usize];
            let (declared, name, descriptor) = parted(&m.name);
            if name.starts_with('<') || declared == "java/lang/Object" {
                return None;
            }
            let is_named = |c: u32, wanted: &str| is_the_class(&jvm.classes[c as usize].name, wanted);
            let is = |wanted: &String| {
                let wanted = wanted.replace('/', ".");
                // `shop.Till.pay` is a method unless there is a class of that name.
                let above = |name: &str| {
                    is_named(class, name) || jvm.classes[class as usize].all.iter().any(|&c| is_named(c, name))
                };
                let (c, n, d) = parted(&wanted);
                above(&wanted) || n == name && (d.is_empty() || d == descriptor.replace('/', ".")) && above(c)
            };
            groups.iter().position(|g| g.iter().any(is))
        })
    }
}

/// Whether a class, by the JVM's name for it, is the one that somebody wrote: `shop.Till.Drawer` is as good as `shop.Till$Drawer`.
pub(super) fn is_the_class(name: &str, wanted: &str) -> bool {
    let (class, wanted) = (told(name), wanted.replace('/', "."));
    let class = class.split(" of loader ").next().unwrap_or(&class);
    is_class(class, &wanted)
}

impl Exclusive {
    pub(super) fn afresh(&self) -> Exclusive {
        Exclusive::new(self.groups.clone())
    }
}

impl World {
    /// Also calls count from now on that only one thread at a time may make on an object: those of the methods of one group, each as
    /// `shop.Till.pay`, or as `shop.Till` for all methods of the class. After [`World::detect_races`], whose list they join.
    pub fn detect_races_of_calls(&mut self, groups: Vec<Vec<String>>) {
        if let Some(races) = self.runtime.notes.races.as_mut().map(std::sync::Arc::make_mut) {
            races.exclusive = Some(Exclusive::new(groups));
        }
    }

    /// The groups given to [`World::detect_races_of_calls`].
    pub fn exclusive_groups(&self) -> Vec<Vec<String>> {
        let all = self.runtime.notes.races.as_ref().and_then(|r| r.exclusive.as_ref());
        all.map_or(vec![], |e| e.groups.clone())
    }

    /// The methods and classes whose calls count.
    pub(super) fn exclusive_calls(&self) -> Vec<String> {
        self.exclusive_groups().concat()
    }

    pub(crate) fn counts_calls(&self) -> bool {
        self.runtime.notes.races.as_ref().is_some_and(|r| r.exclusive.is_some())
    }

    /// After a step of a thread, if such calls count.
    pub(crate) fn notes_calls(&mut self, (m, p, t): Who) {
        let step = self.runtime.steps;
        let Some(process) = self.machines.get(m as usize).and_then(|m| m.processes.get(p as usize)) else { return };
        let Some(races) = self.runtime.notes.races.as_mut().map(std::sync::Arc::make_mut) else { return };
        let Some(mut exclusive) = races.exclusive.take() else { return };
        races.notes_calls(&mut exclusive, process, (m, p, t), step);
        races.exclusive = Some(exclusive);
    }
}

impl Races {
    fn notes_calls(&mut self, all: &mut Exclusive, process: &Process, who: Who, step: u64) {
        let of = (who.0, who.1);
        let Some(Body::Jvm(b)) = process.threads.get(who.2).map(|t| &t.body) else { return };
        let thread = self.number(who);
        let clock = self.clock_of(thread);
        if let Some(open) = all.open.get_mut(&thread) {
            // What the thread does once a call is over isn't part of it, and letting go the method's own lock isn't either.
            open.retain(|o| b.frames.get(o.deep - 1).is_some_and(|f| !o.locked || f.has_its_monitor()));
            for Open { key, .. } in &*open {
                let mine = all.calls.get_mut(key).and_then(|c| c.iter_mut().find(|a| a.origin.who == who));
                mine.expect("a call that has begun").clock = clock;
            }
        }
        // A synchronized method has begun when it has its lock.
        let (Some(f), Some(jvm)) = (b.frames.last().filter(|f| f.is_at_its_beginning()), process.jvm()) else { return };
        let m = &jvm.methods[f.method as usize];
        let object = if m.flags & STATIC != 0 { 0 } else { b.slots.get(f.base as usize).copied().unwrap_or(0) };
        let class = jvm.object(object).map_or(m.class, |o| o.class);
        let Some(group) = all.group(process, of, f.method, class) else { return };
        let key = (of, group, jvm.serial(object));
        // Within a call of the same group, or at the beginning of it still.
        if all.open.get(&thread).is_some_and(|o| o.iter().any(|o| o.key == key)) {
            return;
        }
        let caller = b.frames.iter().rev().nth(1).map_or((f.method, 0), |c| (c.method, c.at.saturating_sub(1)));
        let origin = Origin { who, step, place: Some(caller), thread: process.thread_object(who.2) };
        let access = self.call(origin, thread, process.own_below(who.2, 1).or(Some(caller)));
        let calls = all.calls.entry(key).or_default();
        let (_, method, _) = parted(&m.name);
        let on = match object {
            0 => told(parted(&m.name).0),
            _ => process.place(jvm.object(object).map_or(0, |o| o.at)),
        };
        let name = format!("{on}.{method}()");
        let unordered = |c: &&Access| c.thread != thread && !self.is_before(c, thread);
        let unordered: Vec<Access> = calls.iter().filter(unordered).cloned().collect();
        unordered.into_iter().for_each(|first| self.finds_calls(of, &name, first, access.clone()));
        // One that has ended and had the same place in the clocks is before all that comes after this one.
        let is_same = |c: &Access| c.origin.who == who || c.thread == thread && c.origin.place == access.origin.place;
        calls.retain(|c| !is_same(c));
        calls.push(access);
        all.open.entry(thread).or_default().push(Open { deep: b.frames.len(), locked: f.has_its_monitor(), key });
    }
}
