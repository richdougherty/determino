//! What a thread touches of its process's memory while it goes on alone: the values it loads and stores, and the monitors
//! it takes. Two such lists, of two threads from the same moment, say where the two can get in each other's way. Nothing is
//! kept of it in the world: the thread is taken step by step, and each step's request is looked at before it is done.

use super::point::touched;
use super::{Point, Who};
use crate::guest::Stop;
use crate::jvm::heap::Serial;
use crate::world::{Step, World};
use std::collections::{BTreeMap, BTreeSet};

/// One value, or one object as a monitor, and how often a thread touched it.
#[derive(Clone, PartialEq, Eq, Debug, Default)]
pub struct Touch {
    /// Where the value begins, or the object.
    pub at: u64,
    /// `Till@4096.balance`, as [`crate::os::Process::place`] names it.
    pub name: String,
    pub loads: u64,
    /// A compare-and-swap counts here, whether it stored or not, and as a load too.
    pub stores: u64,
    /// Whatever it did with the object's monitor: took it, let it go, waited, notified.
    pub monitor: u64,
    /// The method and instruction of the first touch.
    pub first: Option<(u32, u32)>,
}

impl World {
    /// The thread alone, until it stands at one of the points (which one is told), can't go on, or has done `most` steps:
    /// that, how many steps it did, and what it touched on the way, by address. What it touched of objects that were made
    /// on the way is left out: nobody else had them at the beginning.
    pub fn run_touching(
        &mut self,
        who: Who,
        points: &[Point],
        most: u64,
    ) -> Result<(Option<usize>, u64, Vec<Touch>), Stop> {
        let objects = |w: &World| {
            w.process_of((who.0, who.1)).and_then(|p| p.jvm()).map_or(Serial::default(), |j| j.next_serial())
        };
        let before = objects(self);
        let mut all: BTreeMap<u64, Touch> = BTreeMap::new();
        let (mut n, mut reached) = (0, None);
        while n < most {
            if n > 0 {
                reached = self.is_at(who, points)?;
                if reached.is_some() {
                    break;
                }
            }
            let request = self.next_request(who)?;
            let first = self.process(who).stands_in(who.2);
            if !self.step(Step::Thread(who.0, who.1, who.2))? {
                break;
            }
            n += 1;
            let Some((kind, a)) = request.as_ref().and_then(touched) else { continue };
            let process = self.process(who);
            // A value by where it begins, so that a load of one byte of it and a store of all of it meet.
            let begins = process.jvm().and_then(|j| j.value(a, &process.memory)).map_or(a, |v| v.1);
            let at = if matches!(kind, "load" | "store" | "swap") { begins } else { a };
            let touch =
                all.entry(at).or_insert_with(|| Touch { at, name: process.place(at), first, ..Touch::default() });
            match kind {
                "load" => touch.loads += 1,
                "store" => touch.stores += 1,
                "swap" => (touch.loads, touch.stores) = (touch.loads + 1, touch.stores + 1),
                _ => touch.monitor += 1,
            }
        }
        let new: BTreeSet<u64> = match self.process_of((who.0, who.1)).and_then(|p| p.jvm()) {
            Some(j) => j.made_since(before).map(|o| o.at).collect(),
            None => BTreeSet::new(),
        };
        let jvm = self.process_of((who.0, who.1)).and_then(|p| p.jvm());
        let is_old = |t: &Touch| !jvm.and_then(|j| j.object(t.at as i64).ok()).is_some_and(|o| new.contains(&o.at));
        Ok((reached, n, all.into_values().filter(is_old).collect()))
    }

    /// Where a touch was first done, in words: `shop.Till.pay:15`.
    pub fn touch_shown(&self, of: (u32, u32), touch: &Touch) -> Option<String> {
        self.process_of(of)?.place_shown(touch.first?)
    }
}
