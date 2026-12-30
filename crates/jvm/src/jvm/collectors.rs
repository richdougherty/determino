//! Which collector a JVM has, as its management beans tell of it: the parts of the heap, who looks after each, and how
//! many times each has worked. Whichever it is, a collection here is one step that finds all that nobody can reach: see
//! `collect.rs`.
//!
//! The names, and by how much one `System.gc()` raises each count, were seen on JDK 21 and 25 and on Semeru 21.0.13 and
//! 25.0.5.
//!
//! What is made after a collection is new, and a collection makes all that stays old. Simple: a real one lets some of it
//! get older by itself, when the new part is full.

use crate::jvm::collect::Collects;
use crate::jvm::flavour::Flavour;
use crate::jvm::version::Version;
use crate::jvm::Jvm;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;

/// Which objects of the heap are counted in a part of it.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Holds {
    All,
    /// Since the last collection.
    New,
    /// What the last one left.
    Old,
    /// Here nothing ever is.
    Nothing,
}

/// A part of the memory.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) struct Pool {
    pub name: &'static str,
    /// None: it isn't of the heap. Simple: nothing in it is counted.
    pub holds: Option<Holds>,
    /// Whether a program can ask to be told when more than so much is used, and when that is so after a collection.
    pub watched: (bool, bool),
    /// The most that a JVM gives it, or -1.
    pub most: i64,
}

/// Who looks after some of the parts.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) struct Manager {
    pub name: &'static str,
    /// By their names.
    pub pools: &'static [&'static str],
    /// By how much a collection of everything raises its count. None: it is no collector.
    pub counts: Option<u32>,
}

/// What the beans tell of one JVM.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub(crate) struct Collector {
    /// The places of the managers in the order in which a part of the heap names its own. Empty: as they are here.
    pub named: &'static [usize],
    /// The option that asks for it.
    pub option: &'static str,
    pub pools: &'static [Pool],
    pub managers: &'static [Manager],
}

const fn part(name: &'static str, holds: Holds, watched: (bool, bool)) -> Pool {
    Pool { name, holds: Some(holds), watched, most: -1 }
}

const fn beside(name: &'static str, most: i64, watched: bool) -> Pool {
    Pool { name, holds: None, watched: (watched, false), most }
}

const fn does(name: &'static str, pools: &'static [&'static str], counts: u32) -> Manager {
    Manager { name, pools, counts: Some(counts) }
}

const BOTH: (bool, bool) = (true, true);
const AFTER: (bool, bool) = (false, true);
const NONE: (bool, bool) = (false, false);

/// What isn't of the heap in HotSpot.
pub(crate) const HOTSPOTS_OTHERS: [Pool; 5] = [
    beside("CodeHeap 'non-nmethods'", 5_836_800, true),
    beside("CodeHeap 'profiled nmethods'", 122_912_768, true),
    beside("CodeHeap 'non-profiled nmethods'", 122_912_768, true),
    beside("Metaspace", -1, true),
    beside("Compressed Class Space", 1 << 30, true),
];

const HOTSPOTS_KEEPERS: [Manager; 2] = [
    Manager {
        name: "CodeCacheManager",
        pools: &["CodeHeap 'non-nmethods'", "CodeHeap 'profiled nmethods'", "CodeHeap 'non-profiled nmethods'"],
        counts: None,
    },
    Manager { name: "Metaspace Manager", pools: &["Metaspace", "Compressed Class Space"], counts: None },
];

pub(crate) const OPENJ9S_OTHERS: [Pool; 4] = [
    beside("class storage", -1, false),
    beside("miscellaneous non-heap storage", -1, false),
    beside("JIT code cache", 256 << 20, false),
    beside("JIT data cache", 384 << 20, false),
];

const OPENJ9S_KEEPERS: [Manager; 1] = [Manager {
    name: "J9 non-heap manager",
    pools: &["class storage", "miscellaneous non-heap storage", "JIT code cache", "JIT data cache"],
    counts: None,
}];

const G1: [&str; 3] = ["G1 Eden Space", "G1 Survivor Space", "G1 Old Gen"];
const GENERATIONS: [&str; 2] = ["ZGC Young Generation", "ZGC Old Generation"];
const BALANCED: [&str; 4] = ["balanced-old", "balanced-eden", "balanced-survivor", "balanced-reserved"];

const HOTSPOTS: [Collector; 7] = [
    Collector {
        option: "UseSerialGC",
        named: &[],
        pools: &[
            part("Eden Space", Holds::New, AFTER),
            part("Survivor Space", Holds::Nothing, AFTER),
            part("Tenured Gen", Holds::Old, BOTH),
        ],
        managers: &[
            does("Copy", &["Eden Space", "Survivor Space"], 0),
            does("MarkSweepCompact", &["Eden Space", "Survivor Space", "Tenured Gen"], 1),
        ],
    },
    Collector {
        option: "UseParallelGC",
        named: &[1, 0],
        pools: &[
            part("PS Eden Space", Holds::New, AFTER),
            part("PS Survivor Space", Holds::Nothing, AFTER),
            part("PS Old Gen", Holds::Old, BOTH),
        ],
        managers: &[
            does(SCAVENGE, &["PS Eden Space", "PS Survivor Space"], 1),
            does("PS MarkSweep", &["PS Eden Space", "PS Survivor Space", "PS Old Gen"], 1),
        ],
    },
    Collector {
        option: "UseG1GC",
        named: &[1, 2, 0],
        pools: &[part(G1[0], Holds::New, AFTER), part(G1[1], Holds::Nothing, AFTER), part(G1[2], Holds::Old, BOTH)],
        managers: &[
            does("G1 Young Generation", &G1, 0),
            does("G1 Old Generation", &G1, 1),
            does(CONCURRENT, &["G1 Old Gen"], 0),
        ],
    },
    Collector {
        option: "UseShenandoahGC",
        named: &[],
        pools: &[part("Shenandoah", Holds::All, BOTH)],
        managers: &[does("Shenandoah Cycles", &["Shenandoah"], 1), does("Shenandoah Pauses", &["Shenandoah"], 4)],
    },
    Collector {
        option: "UseEpsilonGC",
        named: &[],
        pools: &[part("Epsilon Heap", Holds::All, AFTER)],
        managers: &[does("Epsilon Heap", &["Epsilon Heap"], 0)],
    },
    Collector {
        option: "UseZGC",
        named: &[],
        pools: &[part("ZHeap", Holds::All, BOTH)],
        managers: &[does("ZGC Cycles", &["ZHeap"], 1), does("ZGC Pauses", &["ZHeap"], 3)],
    },
    Collector {
        option: "ZGenerational",
        named: &[],
        pools: &[part(GENERATIONS[0], Holds::New, AFTER), part(GENERATIONS[1], Holds::Old, BOTH)],
        managers: &[
            does("ZGC Minor Cycles", &GENERATIONS, 0),
            does("ZGC Major Cycles", &GENERATIONS, 1),
            does("ZGC Minor Pauses", &GENERATIONS, 0),
            does("ZGC Major Pauses", &GENERATIONS, 8),
        ],
    },
];

/// Up to JDK 21 it works before each collection of everything, and later it doesn't.
const SCAVENGE: &str = "PS Scavenge";
/// Not in JDK 17.
const CONCURRENT: &str = "G1 Concurrent GC";

const TENURED: [Pool; 2] = [part("tenured-SOA", Holds::Old, BOTH), part("tenured-LOA", Holds::Nothing, BOTH)];
const ALL_TENURED: [Pool; 2] = [part("tenured-SOA", Holds::All, BOTH), TENURED[1]];
const TENURED_ALONE: [Manager; 1] = [does("global", &["tenured-SOA", "tenured-LOA"], 2)];

const OPENJ9S: [Collector; 6] = [
    Collector {
        option: "gencon",
        named: &[],
        pools: &[
            TENURED[0],
            TENURED[1],
            part("nursery-allocate", Holds::New, AFTER),
            part("nursery-survivor", Holds::Nothing, NONE),
        ],
        managers: &[
            does("scavenge", &["nursery-allocate", "nursery-survivor"], 0),
            does("global", &["tenured-SOA", "tenured-LOA", "nursery-allocate", "nursery-survivor"], 2),
        ],
    },
    Collector { option: "optthruput", named: &[], pools: &ALL_TENURED, managers: &TENURED_ALONE },
    Collector { option: "optavgpause", named: &[], pools: &ALL_TENURED, managers: &TENURED_ALONE },
    Collector {
        option: "balanced",
        named: &[],
        pools: &[
            part(BALANCED[0], Holds::Old, BOTH),
            part(BALANCED[1], Holds::New, AFTER),
            part(BALANCED[2], Holds::Nothing, BOTH),
            part(BALANCED[3], Holds::Nothing, NONE),
        ],
        managers: &[does("partial gc", &BALANCED, 0), does("global garbage collect", &BALANCED, 2)],
    },
    Collector {
        option: "metronome",
        named: &[],
        pools: &[part("JavaHeap", Holds::All, BOTH)],
        managers: &[does("global", &["JavaHeap"], 2)],
    },
    Collector {
        option: "nogc",
        named: &[],
        pools: &[part("tenured", Holds::All, BOTH)],
        managers: &[does("Epsilon", &["tenured"], 0)],
    },
];

const POLICY: &str = "-Xgcpolicy:";

/// Whether an option chooses a collector.
pub(crate) fn is_collector(option: &str) -> bool {
    option.starts_with(POLICY)
        || option.starts_with("-XX:") && (is_hotspots(option) || option.ends_with("ZGenerational"))
}

fn is_hotspots(option: &str) -> bool {
    let use_of = option.strip_prefix("-XX:+").or(option.strip_prefix("-XX:-"));
    use_of.is_some_and(|o| o.starts_with("Use") && o.ends_with("GC"))
}

/// What the collections have done so far.
#[derive(Clone, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub(crate) struct Collected {
    pub times: u32,
    /// The bytes that the last one left.
    pub old: u64,
    /// The most there were, since the program last asked to begin anew.
    pub most_old: u64,
    pub most_new: u64,
    /// OpenJ9's: by the number of a pool, and whether it is compared after a collection.
    pub limits: BTreeMap<(u32, bool), Limit>,
}

/// How much of a pool may be used before it counts as passed.
#[derive(Clone, Copy, PartialEq, Eq, Default, Debug, Serialize, Deserialize)]
pub(crate) struct Limit {
    /// 0: there is none.
    pub bytes: u64,
    pub is_passed: bool,
    pub times: u32,
}

impl Limit {
    fn is_below(&self, used: u64) -> bool {
        self.bytes != 0 && self.bytes < used
    }

    fn sees(&mut self, used: u64) {
        let is = self.is_below(used);
        self.times += (is && !self.is_passed) as u32;
        self.is_passed = is;
    }
}

impl Jvm {
    /// The program's choice, or the one that the JVM makes for a machine like this.
    pub(crate) fn collector(&self) -> &'static Collector {
        let (all, usual): (&'static [Collector], _) = match self.flavour {
            Flavour::OpenJ9 => (&OPENJ9S, "gencon"),
            // HotSpot takes the simplest one if there is one processor. It doesn't look at how much memory is set.
            Flavour::HotSpot if self.processors < 2 => (&HOTSPOTS, "UseSerialGC"),
            Flavour::HotSpot => (&HOTSPOTS, "UseG1GC"),
        };
        let mut name = self.chosen_collector.as_deref().unwrap_or(usual);
        if name == "UseZGC" && (self.zgc_has_generations || self.version > Version(21)) {
            name = "ZGenerational";
        }
        all.iter().find(|c| c.option == name).expect("it was looked for when it was chosen")
    }

    /// Its own and those beside the heap, in the order in which the JVM makes them: OpenJ9 its own first, HotSpot last.
    pub(crate) fn pools(&self) -> Vec<Pool> {
        let is_openj9 = self.flavour == Flavour::OpenJ9;
        if is_openj9 {
            return self.collector().pools.iter().chain(&OPENJ9S_OTHERS).copied().collect();
        }
        let mut all: Vec<_> = HOTSPOTS_OTHERS.iter().chain(self.collector().pools).copied().collect();
        if self.version > Version(21) {
            all.swap(0, 1);
        }
        all
    }

    pub(crate) fn managers(&self) -> Vec<Manager> {
        let others: &[Manager] = if self.flavour == Flavour::OpenJ9 { &OPENJ9S_KEEPERS } else { &HOTSPOTS_KEEPERS };
        let is_there = |m: &&Manager| m.name != CONCURRENT || self.version >= Version(21);
        let mut all: Vec<_> = others.iter().chain(self.collector().managers.iter().filter(is_there)).copied().collect();
        if self.version > Version(21) {
            all.iter_mut().filter(|m| m.name == SCAVENGE).for_each(|m| m.counts = Some(0));
        }
        all
    }

    /// The places among [`Jvm::managers`] of those of a pool, as it names them.
    pub(crate) fn managers_of(&self, pool: &Pool) -> Vec<usize> {
        let all = self.managers();
        let named = self.collector().named;
        let mut its: Vec<_> = (0..all.len()).filter(|m| all[*m].pools.contains(&pool.name)).collect();
        let first = all.iter().position(|m| m.counts.is_some()).unwrap_or(0);
        its.sort_by_key(|m| named.iter().position(|n| first + n == *m));
        its
    }

    /// An option that chooses the collector. OpenJ9 heeds none of HotSpot's.
    pub(crate) fn collector_option(&mut self, text: &str) -> Result<(), String> {
        let unknown = || format!("Unrecognized VM option: {text}");
        let is_openj9 = self.flavour == Flavour::OpenJ9;
        if let Some(policy) = text.strip_prefix(POLICY) {
            let found = OPENJ9S.iter().find(|c| is_openj9 && c.option == policy).ok_or_else(unknown)?;
            self.chosen_collector = Some(found.option.into());
        } else if is_openj9 {
            return Ok(());
        } else if let Some(name) = text.strip_prefix("-XX:+") {
            if name == "ZGenerational" {
                self.zgc_has_generations = true;
                return Ok(());
            }
            let found = HOTSPOTS.iter().find(|c| c.option == name).ok_or_else(unknown)?;
            self.chosen_collector = Some(found.option.into());
        }
        // These two never collect anything.
        if ["UseEpsilonGC", "nogc"].contains(&self.collector().option) {
            self.collects = Collects::Never;
        }
        Ok(())
    }

    /// Those of HotSpot's options, and whether each is on.
    pub(crate) fn collector_options(&self) -> Vec<(&'static str, bool, &'static str)> {
        if self.flavour == Flavour::OpenJ9 {
            return vec![];
        }
        let has = self.collector().option;
        // An experimental one is there only once it is unlocked.
        let is_there = |name: &str| name != "ZGenerational" && (name != "UseEpsilonGC" || name == has);
        let is = |name: &str| name == has || name == "UseZGC" && has == "ZGenerational";
        let origin = |name: &str| match (is(name), &self.chosen_collector) {
            (false, _) => "DEFAULT",
            (true, None) => "ERGONOMIC",
            (true, Some(_)) => "VM_CREATION",
        };
        let all = HOTSPOTS.iter().map(|c| c.option).filter(|o| is_there(o));
        all.map(|name| (name, is(name), origin(name))).collect()
    }

    /// The bytes of a part of the heap: now, and the most.
    pub(crate) fn held(&self, holds: Holds) -> (u64, u64) {
        let c = &self.collected;
        match holds {
            Holds::All => (self.used, self.most_used),
            Holds::New => (self.used.saturating_sub(c.old), c.most_new),
            Holds::Old => (c.old.min(self.used), c.most_old),
            Holds::Nothing => (0, 0),
        }
    }

    /// What the last collection left there.
    pub(crate) fn left(&self, holds: Holds) -> u64 {
        if matches!(holds, Holds::All | Holds::Old) {
            self.collected.old
        } else {
            0
        }
    }

    /// A collection left so many bytes.
    pub fn has_collected(&mut self, used: u64) {
        let pools = self.pools();
        self.compares(&pools, false);
        self.used = used;
        let c = &mut self.collected;
        (c.times, c.old, c.most_old) = (c.times + 1, used, c.most_old.max(used));
        self.compares(&pools, true);
    }

    /// OpenJ9 looks at the limits when it collects: at those of what is used before, and at the others after it.
    fn compares(&mut self, pools: &[Pool], after: bool) {
        let mut limits = std::mem::take(&mut self.collected.limits);
        for ((pool, is_after), limit) in limits.iter_mut().filter(|l| l.0 .1 == after) {
            limit.sees(self.used_of(pools, *pool, *is_after));
        }
        self.collected.limits = limits;
    }

    fn used_of(&self, pools: &[Pool], pool: u32, after: bool) -> u64 {
        let holds = pools.get(pool as usize).and_then(|p| p.holds);
        holds.map_or(0, |holds| if after { self.left(holds) } else { self.held(holds).0 })
    }

    pub(crate) fn limit(&self, pool: u32, after: bool) -> Limit {
        self.collected.limits.get(&(pool, after)).copied().unwrap_or_default()
    }

    /// Its count begins anew.
    pub(crate) fn has_limit(&mut self, pool: u32, after: bool, bytes: u64) {
        self.collected.limits.insert((pool, after), Limit { bytes, ..Limit::default() });
    }

    pub(crate) fn passes(&self, pool: u32, after: bool) -> bool {
        self.limit(pool, after).is_below(self.used_of(&self.pools(), pool, after))
    }

    /// The most of this part is from now on what it has now.
    pub(crate) fn most_anew(&mut self, holds: Holds) {
        let now = self.held(holds).0;
        match holds {
            Holds::All => self.most_used = now,
            Holds::New => self.collected.most_new = now,
            Holds::Old => self.collected.most_old = now,
            Holds::Nothing => {}
        }
    }
}
