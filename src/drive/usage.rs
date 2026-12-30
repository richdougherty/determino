//! Monitors, heap and clocks of a world, as data for scripts and views.

use super::Who;
use crate::os::monitors::Owner;
use crate::os::Program;
use crate::world::World;
use determino_base::clock::Clock;
use serde::Serialize;
use std::collections::BTreeMap;

/// A monitor that a thread owns, enters or waits on.
#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct MonitorState {
    pub machine: u32,
    pub process: u32,
    /// As `java.lang.Object@4711`.
    pub object: String,
    /// The platform thread that owns it.
    pub owner: Option<Who>,
    /// The virtual thread that owns it, where the JVM lets one keep it without its carrier.
    pub virtual_owner: Option<String>,
    /// How often the owner has entered it.
    pub entry_count: u32,
    /// Platform threads that are blocked entering it.
    pub blocked: Vec<Who>,
    /// Platform threads in `Object.wait`, the first the longest.
    pub waiting: Vec<Who>,
}

/// The heap of a process's JVM.
#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct HeapUsage {
    pub used: u64,
    pub peak: u64,
    /// None: no limit was set.
    pub limit: Option<u64>,
    /// Of each class: how many objects were allocated, and their bytes. Those that were collected count too.
    pub allocation_stats: BTreeMap<String, (u64, u64)>,
}

/// A machine's clocks.
#[derive(Clone, PartialEq, Eq, Debug, Serialize)]
pub struct ClockState {
    pub cycles: u64,
    pub hertz: u64,
    pub cycles_per_step: u64,
    /// In nanoseconds: of `System.nanoTime` and `System.currentTimeMillis`.
    pub monotonic: i64,
    pub wall_clock: i64,
}

impl World {
    /// The monitors that are owned, contended or waited on, by machine and process.
    pub fn monitors(&self) -> Vec<MonitorState> {
        let mut all = vec![];
        for (m, machine) in (0..).zip(&self.machines) {
            for (p, process) in (0..).zip(&machine.processes) {
                if !matches!(process.program, Program::Jvm(_)) {
                    continue;
                }
                let mut found: BTreeMap<u64, MonitorState> = BTreeMap::new();
                let new = |a: u64| MonitorState {
                    machine: m,
                    process: p,
                    object: process.place(a),
                    owner: None,
                    virtual_owner: None,
                    entry_count: 0,
                    blocked: vec![],
                    waiting: vec![],
                };
                let platform = |who: Owner| u32::try_from(who.0).ok().map(|t| (m, p, t));
                for (&a, &(who, times)) in &process.monitors.locks {
                    let one = found.entry(a).or_insert_with(|| new(a));
                    one.owner = platform(who);
                    one.virtual_owner = (who.0 < 0).then(|| process.place(who.0.unsigned_abs()));
                    one.entry_count = times;
                }
                for (&a, waiters) in process.monitors.waiting.iter().filter(|w| !w.1.is_empty()) {
                    let one = found.entry(a).or_insert_with(|| new(a));
                    one.waiting = waiters.iter().filter_map(|w| platform(w.who)).collect();
                }
                for (t, status, what, _) in process.threads_waits() {
                    if status & super::rests::BLOCKED != 0 && what != 0 {
                        found.entry(what as u64).or_insert_with(|| new(what as u64)).blocked.push((m, p, t));
                    }
                }
                all.extend(found.into_values());
            }
        }
        all
    }

    /// The heap of a process's JVM. None: it has none.
    pub fn heap_usage(&self, m: u32, p: u32) -> Option<HeapUsage> {
        let Program::Jvm(j) = &self.machines.get(m as usize)?.processes.get(p as usize)?.program else { return None };
        let (used, peak, limit) = j.heap_use();
        Some(HeapUsage { used, peak, limit: (limit != 0).then_some(limit), allocation_stats: j.allocated() })
    }

    /// The clocks of a machine that is there.
    pub fn clock(&self, m: u32) -> ClockState {
        let machine = &self.machines[m as usize];
        let (c, k) = (&machine.counter, &machine.clocks);
        ClockState {
            cycles: c.cycles,
            hertz: c.hertz,
            cycles_per_step: c.pace,
            monotonic: k.read(c, Clock::Monotonic),
            wall_clock: k.read(c, Clock::Real),
        }
    }
}
