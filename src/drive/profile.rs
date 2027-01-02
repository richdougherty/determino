//! Where the steps of a run go: every n-th with the calls that its thread was in. It is no part of a world and only looks,
//! so a run goes the same way with it and without. The same run has the same profile each time: what differs between two is
//! never chance.

use crate::drive::Who;
use crate::guest::Request;
use crate::jvm::loaders::told;
use crate::os::{Body, Program};
use crate::world::World;
use std::collections::{BTreeMap, HashMap};

/// Of so many steps one is looked at if nobody says otherwise. A prime: a loop seldom has a length that goes into it.
pub const EVERY: u64 = 1009;

/// What was looked at: the thread, what it was about to do, and the methods it was in, by the process's numbers.
pub(crate) type Seen = (Who, &'static str, Vec<u32>);

#[derive(Clone, Debug)]
pub struct Profile {
    every: u64,
    /// So many steps until the next look.
    left: u64,
    seen: HashMap<Seen, u64>,
    names: BTreeMap<(u32, u32, u32), String>,
    threads: BTreeMap<Who, String>,
}

/// One place where steps went, and how many, as far as one can say from one of every n.
#[derive(Clone, PartialEq, Eq, PartialOrd, Ord, Debug)]
pub struct Steps {
    pub thread: String,
    /// "own", or in the words of a point at a place: "load", "store", "lock"; "system" for what the kernel is asked for.
    pub kind: &'static str,
    /// The outermost first.
    pub calls: Vec<String>,
    pub steps: u64,
}

fn kind(r: &Request) -> &'static str {
    match r {
        Request::Own => "own",
        Request::Load { .. } | Request::Loaded(_) => "load",
        Request::Store { .. } | Request::Fill { .. } | Request::Put { .. } => "store",
        Request::Swap(_) => "swap",
        Request::Fence | Request::LoadFence | Request::StoreFence(_) | Request::AfterVolatile => "fence",
        r if r.is_of_a_monitor() => "lock",
        _ => "system",
    }
}

impl Default for Profile {
    fn default() -> Profile {
        Profile::new(EVERY)
    }
}

impl Profile {
    /// One of so many steps is looked at; each, if it is 1.
    pub fn new(every: u64) -> Profile {
        let every = every.max(1);
        Profile { every, left: every, seen: HashMap::new(), names: BTreeMap::new(), threads: BTreeMap::new() }
    }

    /// So many steps at most may be done at once now, so that the one to look at next is the first of others.
    pub(crate) fn most(&self) -> u64 {
        if self.is_due() {
            self.every
        } else {
            self.left - 1
        }
    }

    pub(crate) fn is_due(&self) -> bool {
        self.left <= 1
    }

    /// What the thread is about to do.
    pub(crate) fn looks(&mut self, world: &World, who: Who) -> Option<Seen> {
        let r = world.next_request(who).ok()??;
        let process = &world.machines[who.0 as usize].processes[who.1 as usize];
        let methods = match (&process.program, process.threads.get(who.2).map(|t| &t.body)) {
            (Program::Jvm(jvm), Some(Body::Jvm(t))) => {
                let methods: Vec<u32> = t.frames.iter().map(|f| f.method).collect();
                for m in &methods {
                    let name = || {
                        let name = &jvm.methods[*m as usize].name;
                        told(name.split('(').next().unwrap_or(name))
                    };
                    self.names.entry((who.0, who.1, *m)).or_insert_with(name);
                }
                methods
            }
            _ => vec![],
        };
        // It may be given another name on the way: the last one counts, but for the one that the JVM gives `main` when
        // that has ended. At its very end it has none.
        match world.thread_name(who) {
            Some(name) if name != "DestroyJavaVM" || !self.threads.contains_key(&who) => {
                drop(self.threads.insert(who, name))
            }
            Some(_) => {}
            None => drop(self.threads.entry(who).or_insert_with(|| who.2.to_string())),
        }
        Some((who, kind(&r), methods))
    }

    /// So many steps were done, and the first of them is the one that was looked at, if one was. A thread that only
    /// tried to go on did none.
    pub(crate) fn passes(&mut self, steps: u64, seen: Option<Seen>) {
        if let Some(seen) = seen {
            *self.seen.entry(seen).or_default() += 1;
            self.left = self.every;
            self.left -= (steps - 1).min(self.left - 1);
        } else {
            self.left -= steps.min(self.left - 1);
        }
    }

    /// All that was seen, each of the same calls once, the most steps first.
    pub fn steps(&self) -> Vec<Steps> {
        let mut all: BTreeMap<(&str, &'static str, Vec<&str>), u64> = BTreeMap::new();
        #[allow(clippy::iter_over_hash_type)] // `all` is sorted
        for ((who, kind, methods), n) in &self.seen {
            let calls = methods.iter().map(|m| self.names[&(who.0, who.1, *m)].as_str()).collect();
            *all.entry((&self.threads[who], kind, calls)).or_default() += n * self.every;
        }
        let one = |((thread, kind, calls), steps): ((&str, _, Vec<&str>), _)| Steps {
            thread: thread.into(),
            kind,
            calls: calls.into_iter().map(String::from).collect(),
            steps,
        };
        let mut all: Vec<Steps> = all.into_iter().map(one).collect();
        all.sort_by_key(|s| std::cmp::Reverse(s.steps));
        all
    }
}
