//! Threads that go round in a loop and change nothing: they wait for another thread to store something, and take steps while
//! they wait. A run with such a thread never rests; it ends at its limit.

use super::differs::shown;
use super::{Run, Told, Who};
use crate::guest::{Request, Stop};
use crate::jvm::heap::Serial;
use crate::os::{Body, Process};
use crate::world::{Step, World};
use std::collections::BTreeMap;

/// A shorter run may be one of many that a script does one after the other: nobody looks for loops after it, nor for
/// threads that wait for ever.
const LONG: u64 = 100_000;
/// So many steps are looked at for each thread. The loop is found if a turn has no more than about a quarter of them.
const MOST: u64 = 20_000;
/// So many of the values that the loop reads are named.
const NAMED: usize = 3;

/// Whether nothing that takes long is looked for after the run.
pub(super) fn is_short(told: &Told) -> bool {
    told.threads.iter().map(|t| t.1).sum::<u64>() < LONG
}

impl World {
    /// After a run that reached its limit: each of its busiest threads that goes round without any effect, where, and what it
    /// reads there each time.
    pub(super) fn spinning(&self, run: &Run, told: &Told) -> Vec<String> {
        let all: u64 = told.threads.iter().map(|t| t.1).sum();
        if is_short(told) {
            return vec![];
        }
        let busy = told.threads.iter().filter(|(who, n)| n * 10 >= all && !run.hold.contains(who));
        busy.filter_map(|(who, _)| self.clone().spins(*who).ok().flatten()).collect()
    }

    /// The thread goes on alone until it is at a moment that it was at before.
    fn spins(&mut self, who: Who) -> Result<Option<String>, Stop> {
        self.runtime = Default::default();
        // The moment that later ones are held against is replaced by a new one after twice as many steps each time.
        let (mut before, mut since, mut most) = (self.process(who).clone(), 0, 1);
        let objects = |w: &World| w.process(who).jvm().map_or(Serial::default(), |j| j.next_serial());
        let made = objects(self);
        for _ in 0..MOST {
            if !self.goes_alone(who)? {
                return Ok(None);
            }
            // With one more object memory is never again as it was.
            if objects(self) != made {
                return Ok(None);
            }
            since += 1;
            if self.process(who).is_as(&before, who.2) {
                return self.turn(who, since).map(Some);
            }
            if since == most {
                (before, since, most) = (self.process(who).clone(), 0, 2 * most);
            }
        }
        Ok(None)
    }

    /// Goes round once more and tells of it.
    fn turn(&mut self, who: Who, steps: u64) -> Result<String, Stop> {
        // Of each value: its name, and what it is.
        let mut read: BTreeMap<u64, (String, String)> = BTreeMap::new();
        let mut reads_clock = false;
        // The first instruction of the loop, in the method that it is in: the same wherever in the loop the run came to its limit.
        let (mut least, mut place) = ((usize::MAX, u32::MAX), String::new());
        for _ in 0..steps {
            let request = self.next_request(who)?;
            let process = self.process(who);
            let of = process.stands_in(who.2).map_or((usize::MAX, u32::MAX), |(_, at)| (process.depth(who.2), at));
            if of < least {
                let own = process.stands_in_own(who.2);
                (least, place) = (of, self.location_shown((who.0, who.1), process.stands_in(who.2), own));
            }
            self.goes_alone(who)?;
            reads_clock |= matches!(request, Some(Request::Clock(_)));
            let process = self.process(who);
            let Some(Request::Load { at, size, .. }) = request else { continue };
            let shown = || {
                let v = process.memory.latest_value(who.2, at, size);
                shown(process, at, process.jvm().map_or(v, |j| j.value_of(at, v)))
            };
            read.entry(at).or_insert_with(|| (process.place(at), shown()));
        }
        // A reference on the way to another value that it reads says nothing.
        let leads = |value: &str| {
            read.values().any(|(name, _)| name.strip_prefix(value).is_some_and(|n| n.starts_with(['.', '['])))
        };
        let all: Vec<String> =
            read.values().filter(|(_, is)| !leads(is)).map(|(name, is)| format!("{name} = {is}")).collect();
        let stands_still = reads_clock && self.machines[who.0 as usize].counter.pace == 0;
        let mut values = all[..all.len().min(NAMED)].join(", ");
        if all.len() > NAMED {
            values.push_str(&format!(" and {} more", all.len() - NAMED));
        }
        let name = self.own_name(who).unwrap_or_else(|| Step::Thread(who.0, who.1, who.2).to_string());
        let reading = if values.is_empty() { "" } else { ", reading " };
        let clock = if stands_still {
            ", and time does not advance while it runs: pace=1 advances it by 1 ns per step"
        } else {
            ""
        };
        Ok(format!("{name} is busy-waiting at {place}{reading}{values}{clock}"))
    }

    fn goes_alone(&mut self, who: Who) -> Result<bool, Stop> {
        self.step(Step::Thread(who.0, who.1, who.2))
    }
}

impl Process {
    /// How many methods the thread is in.
    fn depth(&self, t: u32) -> usize {
        match self.threads.get(t).map(|t| &t.body) {
            Some(Body::Jvm(t)) => t.frames.len(),
            _ => 0,
        }
    }

    /// Whether nothing that the thread can see differs from then.
    fn is_as(&self, then: &Process, t: u32) -> bool {
        let of = |p: &Process| p.threads.get(t).cloned();
        let near = |p: &Process| match p.threads.get(t).map(|t| &t.body) {
            Some(Body::Jvm(t)) => t.frames.last().map(|f| (t.frames.len(), f.at)),
            _ => None,
        };
        near(self).is_some()
            && near(self) == near(then)
            && of(self) == of(then)
            && self.memory == then.memory
            && self.monitors == then.monitors
    }
}
