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
use crate::jvm::native::SPARE;
use crate::jvm::{Jvm, Thread, Trouble};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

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
    /// The bytes that all of them together made free.
    #[serde(default)]
    pub freed: u64,
    /// By the number of a pool, and whether it is compared after a collection.
    #[serde(with = "crate::memory::pairs")]
    pub limits: BTreeMap<(u32, bool), Limit>,
    last: Option<Notice>,
    /// What the JVM's thread for that has yet to tell the program.
    notices: VecDeque<Notice>,
    /// That thread is there.
    tells: bool,
    /// The managers whose work HotSpot tells of, by their places.
    told_of: BTreeSet<u32>,
    /// How many notices there were.
    order: u64,
}

/// Why there is a collection.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Cause {
    /// The program asked, or whoever drives.
    Asked,
    /// There was no room for a new object.
    NoRoom,
}

/// What a notice is about.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum Kind {
    Collected,
    /// More of a pool is used than the program's limit.
    Passed,
    /// That is so after a collection.
    PassedAfter,
    /// HotSpot's: it isn't so any more.
    Below,
    BelowAfter,
    /// The JVM ends.
    Ends,
}

impl Kind {
    fn below(after: bool) -> Kind {
        if after {
            Kind::BelowAfter
        } else {
            Kind::Below
        }
    }
}

/// Something to tell the program.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Notice {
    kind: Kind,
    /// The place of the manager or of the pool.
    subject: u32,
    /// How many times it has happened with this one.
    count: u64,
    order: u64,
    /// In milliseconds: since the JVM began, and by the clock on the wall.
    when: (i64, i64),
    cause: Cause,
    /// What was used of each pool before and after.
    used: Vec<(u64, u64)>,
}

/// The four numbers of a MemoryUsage.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Size {
    Begins,
    Used,
    Committed,
    Most,
}

impl Size {
    pub(crate) const ALL: [Size; 4] = [Size::Begins, Size::Used, Size::Committed, Size::Most];
}

/// What an instruction does about the notices. Those from `Subject` on read the one that the thread has taken.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Told {
    /// Whether there is one.
    IsThere,
    /// Takes it, and gives its kind.
    Takes,
    /// The JVM's thread for them is there from now on. Gives 1 if it wasn't.
    Begins,
    /// OpenJ9's: that thread is to end.
    Shuts,
    /// HotSpot's: whether the program wants to be told of this manager's work is in the operand.
    Tells(u32),
    /// HotSpot's: the operand is this pool's limit.
    Limits {
        pool: u32,
        after: bool,
    },
    /// Takes the last collection of this manager. Gives 0 if there was none.
    Looks(u32),
    /// The bytes that all collections made free.
    Freed,
    Subject,
    Count,
    Order,
    When,
    Wall,
    IsAfter,
    /// Of a pool, or of the one that it is about.
    Size {
        pool: Option<u32>,
        after: bool,
        size: Size,
    },
    Name,
    Action,
    Cause,
}

/// What a manager says it has done, the time that it says so for this time.
fn action(manager: &str, count: u64) -> &'static str {
    match manager {
        "Shenandoah Pauses" => {
            ["Final Update Refs", "Init Mark", "Final Mark", "Init Update Refs"][(count % 4) as usize]
        }
        _ if manager.ends_with("Pauses") => "end of GC pause",
        _ if manager.ends_with("Cycles") => "end of GC cycle",
        _ if manager.contains("MarkSweep") || manager.contains("Old") || manager.contains("global") => {
            "end of major GC"
        }
        _ => "end of minor GC",
    }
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

    /// OpenJ9's: whether it is passed now and wasn't before.
    fn sees(&mut self, used: u64) -> bool {
        let is = self.is_below(used);
        let is_new = is && !self.is_passed;
        self.times += is_new as u32;
        self.is_passed = is;
        is_new
    }

    /// HotSpot's, for which as much as the limit is enough: true if it is so now and wasn't before, or is so `each_time`;
    /// false if it was and no longer is.
    fn turns(&mut self, used: u64, each_time: bool) -> Option<bool> {
        if self.bytes == 0 {
            return None;
        }
        let is = self.bytes <= used;
        let was = std::mem::replace(&mut self.is_passed, is);
        (is != was || is && each_time).then_some(is)
    }
}

impl Jvm {
    /// The program's choice, or the one that the JVM makes for a machine like this.
    pub(crate) fn collector(&self) -> &'static Collector {
        let (all, usual): (&'static [Collector], _) = match self.flavour {
            Flavour::OpenJ9 => (&OPENJ9S, "gencon"),
            // HotSpot takes the simplest one if there is one processor. It doesn't look at how much memory is set.
            Flavour::HotSpot | Flavour::Art if self.counted_processors() < 2 => (&HOTSPOTS, "UseSerialGC"),
            Flavour::HotSpot | Flavour::Art => (&HOTSPOTS, "UseG1GC"),
        };
        let mut name = self.chosen_collector.as_deref().unwrap_or(usual);
        if name == "UseZGC" && (self.zgc_has_generations || self.version.zgc_always_has_generations) {
            name = "ZGenerational";
        }
        all.iter().find(|c| c.option == name).expect("it was looked for when it was chosen")
    }

    /// Its own and those beside the heap, in the order in which the JVM makes them: OpenJ9 its own first, HotSpot last.
    pub(crate) fn pools(&self) -> Vec<Pool> {
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        if is_openj9 {
            return self.collector().pools.iter().chain(&OPENJ9S_OTHERS).copied().collect();
        }
        let mut all: Vec<_> = HOTSPOTS_OTHERS.iter().chain(self.collector().pools).copied().collect();
        if self.version.lists_pools_anew {
            all.swap(0, 1);
        }
        all
    }

    pub(crate) fn managers(&self) -> Vec<Manager> {
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let others: &[Manager] = if is_openj9 { &OPENJ9S_KEEPERS } else { &HOTSPOTS_KEEPERS };
        let is_there = |m: &&Manager| m.name != CONCURRENT || self.version.has_a_concurrent_manager;
        let mut all: Vec<_> = others.iter().chain(self.collector().managers.iter().filter(is_there)).copied().collect();
        if self.version.lists_pools_anew {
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
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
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
        match self.flavour {
            Flavour::OpenJ9 => {
                return vec![];
            }
            Flavour::HotSpot | Flavour::Art => {}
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

    /// How many collections there were.
    pub fn collections(&self) -> u64 {
        self.collected.times as u64
    }

    /// A collection left so many bytes. `when` it was: in milliseconds since the JVM began, and by the clock on the wall.
    pub fn has_collected(&mut self, used: u64, cause: Cause, when: (i64, i64)) {
        let pools = self.pools();
        let each = |jvm: &Jvm| (0..pools.len() as u32).map(|p| jvm.used_of(&pools, p, false)).collect::<Vec<_>>();
        let before = each(self);
        let is_openj9 = match self.flavour {
            Flavour::OpenJ9 => true,
            Flavour::HotSpot | Flavour::Art => false,
        };
        let notice = |kind, used| Notice { kind, subject: 0, count: 0, order: 0, when, cause, used };
        if is_openj9 {
            self.compares(&pools, false, &notice(Kind::Passed, before.iter().map(|b| (*b, *b)).collect()));
        }
        self.collected.freed += self.used.saturating_sub(used);
        self.used = used;
        let c = &mut self.collected;
        (c.times, c.old, c.most_old) = (c.times + 1, used, c.most_old.max(used));
        let after = each(self);
        let now: Vec<_> = after.iter().map(|a| (*a, *a)).collect();
        if !is_openj9 {
            self.compares(&pools, false, &notice(Kind::Passed, now.clone()));
        }
        let passed = notice(Kind::PassedAfter, now);
        let done = notice(Kind::Collected, before.into_iter().zip(after).collect());
        self.collected.last = Some(done.clone());
        let managers = self.managers();
        // The pauses come before the end of their cycle, and Parallel's small collection before the whole one. What is left
        // is compared just before the last word.
        let mut its: Vec<_> = (0..managers.len()).filter(|m| managers[*m].counts.is_some_and(|n| n > 0)).collect();
        its.sort_by_key(|m| !managers[*m].name.ends_with("Pauses") && managers[*m].name != SCAVENGE);
        for (n, m) in its.iter().copied().enumerate() {
            if n + 1 == its.len() {
                self.compares(&pools, true, &passed);
            }
            let each = managers[m].counts.unwrap_or(0) as u64;
            let before = (self.collected.times as u64 - 1) * each;
            for count in before + 1..=before + each {
                if is_openj9 && count > before + 1 {
                    // It collects twice for a `System.gc()`, and compares as each begins.
                    self.compares(&pools, false, &Notice { kind: Kind::Passed, ..passed.clone() });
                }
                self.notices(Notice { subject: m as u32, count, ..done.clone() });
            }
        }
    }

    /// OpenJ9 looks at the limits when it collects: at those of what is used before, and at the others after it. It tells
    /// when one is passed that wasn't the last time. HotSpot looks at both after it, and tells of one that is for what a
    /// collection leaves each time.
    fn compares(&mut self, pools: &[Pool], after: bool, notice: &Notice) {
        let mut limits = std::mem::take(&mut self.collected.limits);
        for ((pool, is_after), limit) in limits.iter_mut().filter(|l| l.0 .1 == after) {
            let used = self.used_of(pools, *pool, *is_after);
            let turns = match self.flavour {
                Flavour::OpenJ9 => limit.sees(used).then_some(true),
                Flavour::HotSpot | Flavour::Art => limit.turns(used, after),
            };
            if let Some(is) = turns {
                let kind = if is { notice.kind } else { Kind::below(after) };
                self.notices(Notice { kind, subject: *pool, count: limit.times as u64, ..notice.clone() });
            }
        }
        self.collected.limits = limits;
    }

    /// Keeps it for the thread that tells the program, if the program wants to be told.
    fn notices(&mut self, notice: Notice) {
        let c = &mut self.collected;
        let is_wanted = match self.flavour {
            Flavour::OpenJ9 => c.tells,
            Flavour::HotSpot | Flavour::Art => notice.kind != Kind::Collected || c.told_of.contains(&notice.subject),
        };
        if is_wanted {
            c.notices.push_back(Notice { order: c.order, ..notice });
            c.order += 1;
        }
    }

    /// Whether there is something that the program is yet to be told.
    pub fn has_notices(&self) -> bool {
        !self.collected.notices.is_empty()
    }

    /// For HotSpot's library. HotSpot looks at once whether this limit is passed, unless it is for what a collection leaves.
    /// Simple: its G1, Shenandoah and Z look when a big object is made as well; here that waits for the next collection.
    fn has_hotspots_limit(&mut self, pool: u32, after: bool, bytes: u64) {
        match self.flavour {
            Flavour::OpenJ9 => {
                return self.has_limit(pool, after, bytes);
            }
            Flavour::HotSpot | Flavour::Art => {}
        }
        let pools = self.pools();
        let used = self.used_of(&pools, pool, false);
        let limit = self.collected.limits.entry((pool, after)).or_default();
        limit.bytes = bytes;
        if let Some(is) = if after { None } else { limit.turns(used, false) } {
            let used = (0..pools.len() as u32).map(|p| self.used_of(&pools, p, false)).map(|u| (u, u)).collect();
            let (kind, cause) = (if is { Kind::Passed } else { Kind::below(false) }, Cause::Asked);
            self.notices(Notice { kind, subject: pool, count: 0, order: 0, when: (0, 0), cause, used });
        }
    }

    /// What a MemoryUsage says of this pool, with so much used.
    fn usage_of(&self, pool: &Pool, used: u64, size: Size) -> i64 {
        let is_main = matches!(pool.holds, Some(Holds::All | Holds::Old));
        match size {
            Size::Begins => 0,
            Size::Used => used as i64,
            Size::Committed if is_main && self.heap > 0 => self.heap as i64,
            Size::Committed if matches!(pool.holds, Some(Holds::Nothing) | None) => used as i64,
            Size::Committed => used as i64 + SPARE,
            Size::Most if is_main => self.heap_limit() as i64,
            Size::Most => pool.most,
        }
    }

    fn why(&self, cause: Cause) -> &'static str {
        match (self.flavour, cause) {
            (Flavour::OpenJ9, Cause::Asked) => "Java code has requested a System.gc()",
            (Flavour::OpenJ9, Cause::NoRoom) => "collect due to normal GC activity",
            (Flavour::HotSpot | Flavour::Art, Cause::Asked) => "System.gc()",
            (Flavour::HotSpot | Flavour::Art, Cause::NoRoom) => match self.collector().option {
                "UseG1GC" => "G1 Compaction Pause",
                "UseZGC" | "ZGenerational" => "Allocation Stall",
                _ => "Allocation Failure",
            },
        }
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

impl Thread {
    pub(crate) fn notices(&mut self, jvm: &mut Jvm, told: Told) -> Result<(), Trouble> {
        let c = &mut jvm.collected;
        match told {
            Told::IsThere => self.push_of(false, !c.notices.is_empty() as i64),
            Told::Takes => {
                let notice = c.notices.pop_front().expect("somebody waited for it");
                self.push_of(false, notice.kind as i64);
                self.notice = Some(Box::new(notice));
            }
            Told::Begins => self.push_of(false, !std::mem::replace(&mut c.tells, true) as i64),
            Told::Shuts => {
                let (kind, cause) = (Kind::Ends, Cause::Asked);
                c.tells = false;
                let last = Notice { kind, subject: 0, count: 0, order: 0, when: (0, 0), cause, used: vec![] };
                c.notices = VecDeque::from([last]);
            }
            Told::Tells(manager) => {
                if self.pop() != 0 {
                    c.told_of.insert(manager);
                } else {
                    c.told_of.remove(&manager);
                }
            }
            Told::Limits { pool, after } => {
                self.pop();
                let bytes = self.pop();
                jvm.has_hotspots_limit(pool, after, bytes.max(0) as u64);
            }
            Told::Looks(manager) => {
                let each = jvm.managers()[manager as usize].counts.unwrap_or(0) as u64;
                let count = jvm.collected.times as u64 * each;
                self.notice = jvm
                    .collected
                    .last
                    .clone()
                    .filter(|_| count > 0)
                    .map(|last| Box::new(Notice { subject: manager, count, ..last }));
                self.push_of(false, self.notice.is_some() as i64);
            }
            Told::Freed => self.push_of(true, c.freed as i64),
            _ => self.reads_notice(jvm, told)?,
        }
        Ok(())
    }

    fn reads_notice(&mut self, jvm: &mut Jvm, told: Told) -> Result<(), Trouble> {
        let notice = self.notice.as_deref().expect("the thread has taken one");
        let is_pools = notice.kind != Kind::Collected;
        let name = |jvm: &Jvm| match is_pools {
            true => jvm.pools()[notice.subject as usize].name,
            false => jvm.managers()[notice.subject as usize].name,
        };
        let text = match told {
            Told::Name => name(jvm),
            Told::Action => action(name(jvm), notice.count),
            Told::Cause => jvm.why(notice.cause),
            _ => {
                let (is_wide, v) = match told {
                    Told::Subject => (false, notice.subject as i64),
                    Told::IsAfter => (false, (notice.kind == Kind::PassedAfter) as i64),
                    Told::Count => (true, notice.count as i64),
                    Told::Order => (true, notice.order as i64),
                    Told::When => (true, notice.when.0),
                    Told::Wall => (true, notice.when.1),
                    Told::Size { pool, after, size } => {
                        let pool = pool.unwrap_or(notice.subject) as usize;
                        let used = notice.used[pool];
                        (true, jvm.usage_of(&jvm.pools()[pool], if after { used.1 } else { used.0 }, size))
                    }
                    _ => unreachable!("it reads nothing"),
                };
                self.push_of(is_wide, v);
                return Ok(());
            }
        };
        if let Some(s) = self.text(jvm, text)? {
            self.push_of(false, s);
        }
        Ok(())
    }
}
