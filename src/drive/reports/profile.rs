//! Where the steps of a history went, by thread and method.

use super::is_jdks;
use crate::drive::history::History;
use crate::drive::profile::{Steps, EVERY};
use crate::guest::Stop;
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// So many methods of a group are given.
const MOST: usize = 200;
/// In a shorter history each step is looked at.
const SHORT: u64 = 200_000;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Options {
    every: Option<u64>,
}

#[derive(Serialize)]
pub(super) struct Profile {
    every: u64,
    /// The first is of all threads, and has no name. If there is only one thread, no other follows.
    groups: Vec<Group>,
}

#[derive(Serialize)]
struct Group {
    name: Option<String>,
    steps: u64,
    kinds: BTreeMap<&'static str, u64>,
    methods: Vec<Method>,
}

#[derive(Serialize)]
struct Method {
    method: String,
    /// With those of the methods that it called.
    total: u64,
    #[serde(rename = "self")]
    own: u64,
    is_jdk: bool,
}

impl History {
    pub(super) fn profile_report(&mut self, options: &Options) -> Result<Profile, Stop> {
        let every = options.every.unwrap_or(if self.steps() < SHORT { 1 } else { EVERY }).max(1);
        let all = self.profile(every)?.steps();
        let threads: BTreeSet<&str> = all.iter().map(|s| &*s.thread).collect();
        let mut groups = vec![group(None, all.iter())];
        if threads.len() > 1 {
            groups.extend(threads.iter().map(|t| group(Some(t), all.iter().filter(|s| s.thread == *t))));
            groups[1..].sort_by_key(|g| std::cmp::Reverse(g.steps));
        }
        Ok(Profile { every, groups })
    }
}

fn group<'a>(name: Option<&str>, all: impl Iterator<Item = &'a Steps>) -> Group {
    let (mut steps, mut kinds) = (0, BTreeMap::new());
    let mut methods: BTreeMap<&str, (u64, u64)> = BTreeMap::new();
    for s in all {
        steps += s.steps;
        *kinds.entry(s.kind).or_default() += s.steps;
        // One that calls itself counts once.
        for method in s.calls.iter().collect::<BTreeSet<_>>() {
            methods.entry(method).or_default().0 += s.steps;
        }
        if let Some(last) = s.calls.last() {
            methods.entry(last).or_default().1 += s.steps;
        }
    }
    let method = |(name, (total, own)): (&str, (u64, u64))| Method {
        method: name.into(),
        total,
        own,
        is_jdk: is_jdks(name) || name.contains("$$Lambda") || name.contains(' '),
    };
    let mut methods: Vec<Method> = methods.into_iter().map(method).collect();
    let most_first = |m: &Method| std::cmp::Reverse((m.own, m.total));
    methods.sort_by_key(|m| (m.is_jdk, most_first(m)));
    methods.truncate(MOST);
    methods.sort_by_key(most_first);
    Group { name: name.map(String::from), steps, kinds, methods }
}
