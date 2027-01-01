//! Who chooses what comes next where nobody else does: in a plain run always, in a script or a debugger wherever they don't
//! steer. The world says which steps are possible, a [`Policy`] picks one, a part of it for each kind of choice.
//!
//! As text it is a word for each part that isn't as usual: `quantum=100 network=delayed`. `chaos=7` sets all parts to
//! chance, with that seed, and what follows it changes single ones: `chaos=7 threads=round-robin`.

use std::fmt;
use std::str::FromStr;

/// What a run does where nothing is said. See `docs/guides/run-policy.md`.
#[derive(Clone, PartialEq, Eq, Debug)]
pub struct Policy {
    /// Of all that is by chance.
    pub seed: u64,
    pub threads: Threads,
    /// So many steps a thread's turn lasts at most. `u64::MAX`: until it can't go on.
    pub quantum: u64,
    /// Threads whose name is like a shell's pattern, with a number: of those that can go, the ones with the highest go
    /// first, and `threads` says which of these. The first pattern counts that a name goes with. All others have 0.
    pub priorities: Vec<(String, i32)>,
    /// When stores and loads that wait are done.
    pub memory: Usual,
    /// When what was sent arrives.
    pub network: Network,
    /// When the disks do what waits.
    pub disk: Usual,
    /// How much of a read or a write is done at once.
    pub transfers: Usual,
    /// Whether a park or a wait ends for no reason.
    pub wakeups: Usual,
    /// Whether waits last longer than they are to, and time goes by while threads could go.
    pub time: Usual,
    /// Whether collections come by themselves, where a script may ask for them.
    pub gc: Usual,
}

/// Which thread has the next turn.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub enum Threads {
    /// The first that can go, then the next that can, and round again.
    #[default]
    RoundRobin,
    /// Each time any of those that can go, each as likely as another.
    Random,
    /// The same, but turns are of any length, mostly short, and now and then one thread has none for long.
    RandomQuantum,
    /// The first of an order by chance, in which each thread keeps its place, goes whenever it can. At steps by chance, a quantum
    /// apart on average, the one that goes becomes the last. Burckhardt, Kothari, Musuvathi and Nagarakatte's probabilistic
    /// concurrency testing (2010), but for its fixed number of such steps.
    RandomPriority,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub enum Network {
    /// What one socket sends to another arrives at once; a datagram when nothing else can happen, or after a turn that asked
    /// for it in vain.
    #[default]
    Immediate,
    /// Everything arrives when nothing else can happen, or after a turn that asked for it in vain.
    Delayed,
    /// Delayed, in pieces, and datagrams in another order.
    Random,
}

/// A part that has only its usual way, and one by chance.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Default)]
pub enum Usual {
    #[default]
    Default,
    Random,
}

impl Usual {
    pub(super) fn is_random(self) -> bool {
        self == Usual::Random
    }
}

impl Default for Policy {
    fn default() -> Policy {
        Policy {
            seed: 0,
            threads: Threads::RoundRobin,
            quantum: 10_000,
            priorities: vec![],
            memory: Usual::Default,
            network: Network::Immediate,
            disk: Usual::Default,
            transfers: Usual::Default,
            wakeups: Usual::Default,
            time: Usual::Default,
            gc: Usual::Default,
        }
    }
}

/// What the two ways of each part are called.
const WAYS: [(&str, [&str; 2]); 6] = [
    ("memory", ["per-round", "random"]),
    ("disk", ["on-idle", "random"]),
    ("transfers", ["full", "partial"]),
    ("wakeups", ["normal", "spurious"]),
    ("time", ["on-idle", "random"]),
    ("gc", ["on-demand", "random"]),
];

const PARTS: [&str; 8] = ["threads", "memory", "network", "disk", "transfers", "wakeups", "time", "gc"];

impl Policy {
    /// Legal but odd: all parts by chance.
    pub fn chaos(seed: u64) -> Policy {
        let mut p = Policy { seed, threads: Threads::RandomQuantum, network: Network::Random, ..Policy::default() };
        p.parts().into_iter().for_each(|(_, part)| *part = Usual::Random);
        p
    }

    /// The usual, with turns of so many steps at most.
    pub fn with_quantum(quantum: u64) -> Policy {
        Policy { quantum, ..Policy::default() }
    }

    /// Those with only two ways.
    fn parts(&mut self) -> [(&'static str, &mut Usual); 6] {
        [
            ("memory", &mut self.memory),
            ("disk", &mut self.disk),
            ("transfers", &mut self.transfers),
            ("wakeups", &mut self.wakeups),
            ("time", &mut self.time),
            ("gc", &mut self.gc),
        ]
    }

    /// Whether anything is by chance, and so has to do with the seed.
    pub(super) fn has_chance(&self) -> bool {
        let mut p = self.clone();
        self.threads != Threads::RoundRobin
            || self.network == Network::Random
            || p.parts().iter().any(|(_, part)| part.is_random())
    }

    /// Whether there is anything for chance to do between two turns.
    pub(super) fn has_chance_between(&self) -> bool {
        self.network == Network::Random || self.memory.is_random() || self.disk.is_random()
    }

    /// One more word of it, as `quantum=100`.
    pub fn set(&mut self, name: &str, value: &str) -> Result<(), String> {
        let wrong = |allowed: &str| format!("invalid policy {name}={value}: {name} is {allowed}");
        match name {
            "chaos" => *self = Policy::chaos(value.parse().map_err(|_| wrong("a seed, an integer from 0"))?),
            "seed" => self.seed = value.parse().map_err(|_| wrong("an integer from 0"))?,
            "quantum" if value == "none" => self.quantum = u64::MAX,
            "quantum" => {
                let n = value.parse().ok().filter(|n| *n > 0);
                self.quantum = n.ok_or_else(|| wrong("a number of steps from 1, or none"))?;
            }
            "priority" | "priorities" => {
                let (pattern, n) = value.rsplit_once(':').ok_or_else(|| wrong("NAME:NUMBER"))?;
                let n = n.parse().map_err(|_| wrong("NAME:NUMBER"))?;
                self.priorities.push((of_one_word(pattern).ok_or_else(|| wrong("NAME:NUMBER"))?, n));
            }
            "threads" => {
                self.threads = match value {
                    "round-robin" | "default" => Threads::RoundRobin,
                    "random" => Threads::Random,
                    "random-quantum" => Threads::RandomQuantum,
                    "random-priority" => Threads::RandomPriority,
                    _ => return Err(wrong("round-robin, random, random-quantum or random-priority")),
                }
            }
            "network" => {
                self.network = match value {
                    "immediate" | "default" => Network::Immediate,
                    "delayed" => Network::Delayed,
                    "random" => Network::Random,
                    _ => return Err(wrong("immediate, delayed or random")),
                }
            }
            _ => {
                let Some((_, part)) = self.parts().into_iter().find(|p| p.0 == name) else {
                    let parts = PARTS.join(", ");
                    return Err(format!("no policy is called {name}: it is {parts}, quantum, priority, seed or chaos"));
                };
                let [usual, random] = ways(name);
                *part = match value {
                    "default" => Usual::Default,
                    _ if value == usual => Usual::Default,
                    _ if value == random => Usual::Random,
                    _ => return Err(wrong(&format!("{usual} or {random}"))),
                }
            }
        }
        Ok(())
    }

    /// Of `quantum=100`, both sides.
    pub(super) fn word(word: &str) -> Option<(&str, &str)> {
        word.split_once('=')
    }
}

impl fmt::Display for Policy {
    fn fmt(&self, f: &mut fmt::Formatter) -> fmt::Result {
        let mut words = vec![];
        let (chaos, plain) = (Policy::chaos(self.seed), Policy::default());
        // By what it says less.
        let differs = |from: &Policy| {
            let (mut a, mut b) = (self.clone(), from.clone());
            let parts = a.parts().into_iter().zip(b.parts()).filter(|(a, b)| a.1 != b.1).count();
            parts + (self.threads != from.threads) as usize + (self.network != from.network) as usize
        };
        let from = if differs(&chaos) < differs(&plain) { &chaos } else { &plain };
        if from == &chaos {
            words.push(format!("chaos={}", self.seed));
        }
        if self.threads != from.threads {
            words.push(format!("threads={}", self.threads.name()));
        }
        if self.quantum != from.quantum {
            words.push(if self.quantum == u64::MAX {
                "quantum=none".into()
            } else {
                format!("quantum={}", self.quantum)
            });
        }
        words.extend(self.priorities.iter().map(|(name, n)| format!("priority={}:{n}", one_word(name))));
        if self.network != from.network {
            words.push(format!("network={}", self.network.name()));
        }
        let (mut now, mut usual) = (self.clone(), from.clone());
        for ((name, part), (_, usual)) in now.parts().into_iter().zip(usual.parts()) {
            if part != usual {
                words.push(format!("{name}={}", ways(name)[part.is_random() as usize]));
            }
        }
        if from != &chaos && self.seed != 0 {
            words.push(format!("seed={}", self.seed));
        }
        f.write_str(&words.join(" "))
    }
}

impl FromStr for Policy {
    type Err = String;

    fn from_str(s: &str) -> Result<Policy, String> {
        let mut policy = Policy::default();
        for word in s.split_whitespace() {
            let (name, value) = Policy::word(word)
                .ok_or_else(|| format!("invalid policy {word}: expected NAME=VALUE, such as quantum=100"))?;
            policy.set(name, value)?;
        }
        Ok(policy)
    }
}

fn ways(part: &str) -> [&'static str; 2] {
    WAYS.iter().find(|w| w.0 == part).expect("a part of two ways").1
}

impl Threads {
    fn name(self) -> &'static str {
        match self {
            Threads::RoundRobin => "round-robin",
            Threads::Random => "random",
            Threads::RandomQuantum => "random-quantum",
            Threads::RandomPriority => "random-priority",
        }
    }
}

impl Network {
    fn name(self) -> &'static str {
        match self {
            Network::Immediate => "immediate",
            Network::Delayed => "delayed",
            Network::Random => "random",
        }
    }
}

/// A pattern of names without what ends a word: `%20;` for a space, and `%` for one that is empty.
pub(super) fn one_word(name: &str) -> String {
    if name.is_empty() {
        return "%".into();
    }
    let word = |c: char| if c.is_whitespace() || c == '%' { format!("%{:x};", c as u32) } else { c.to_string() };
    name.chars().map(word).collect()
}

pub(super) fn of_one_word(word: &str) -> Option<String> {
    if word == "%" {
        return Some(String::new());
    }
    let mut parts = word.split('%');
    let mut name = parts.next()?.to_string();
    for part in parts {
        let (code, rest) = part.split_once(';')?;
        name.push(char::from_u32(u32::from_str_radix(code, 16).ok()?)?);
        name.push_str(rest);
    }
    Some(name)
}

#[cfg(test)]
mod tests {
    use super::Policy;

    #[test]
    fn a_policy_is_written_by_what_is_not_as_usual_and_read_back() {
        for (said, words) in [
            ("", ""),
            ("quantum=10000 threads=round-robin", ""),
            ("quantum=none network=delayed", "quantum=none network=delayed"),
            ("chaos=7", "chaos=7"),
            ("chaos=7 threads=round-robin quantum=5", "chaos=7 threads=round-robin quantum=5"),
            ("seed=3 threads=random", "threads=random seed=3"),
            ("seed=3 threads=random-priority quantum=none", "threads=random-priority quantum=none seed=3"),
            ("priority=my%20;pool-*:2 priority=*:-1", "priority=my%20;pool-*:2 priority=*:-1"),
            ("disk=random seed=9", "disk=random seed=9"),
            ("wakeups=spurious transfers=partial", "transfers=partial wakeups=spurious"),
            ("chaos=2 network=default gc=on-demand", "chaos=2 network=immediate gc=on-demand"),
            ("priorities=a:1 memory=per-round time=default", "priority=a:1"),
        ] {
            let policy: Policy = said.parse().unwrap();
            assert_eq!(policy.to_string(), words);
            assert_eq!(words.parse(), Ok(policy));
        }
    }

    #[test]
    fn what_a_policy_does_not_know_is_refused_by_name() {
        for (said, why) in [
            ("quantum=0", "invalid policy quantum=0: quantum is a number of steps from 1, or none"),
            ("network=slow", "invalid policy network=slow: network is immediate, delayed or random"),
            ("quick", "invalid policy quick: expected NAME=VALUE, such as quantum=100"),
            ("priority=a", "invalid policy priority=a: priority is NAME:NUMBER"),
        ] {
            assert_eq!(said.parse::<Policy>(), Err(why.to_string()));
        }
        assert!("stores=late"
            .parse::<Policy>()
            .unwrap_err()
            .starts_with("no policy is called stores: it is threads, "));
    }
}
