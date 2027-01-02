//! A method's compiled code as the JVM keeps it and runs it: which method it is of, what was chosen, and where the interpreter
//! goes on when it is left. `compiler/` makes it.

use crate::jvm::{Ins, Jvm};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};

/// What a compile is free to choose.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub enum About {
    /// As it is; its test made once ahead of it and then behind each turn; its first turn apart; two turns in one, or
    /// four; groups of two turns or of four with one test, as long as there are so many left.
    Loop,
    /// With a poll in each turn, or without.
    Poll,
    /// Both ways; or the jump, or going straight on, was never seen, and leaves the code.
    Branch,
    /// Whether the code of the method that is called is taken in, if it can be, or the call is left a call.
    Call,
    /// The same for a method that has calls left in it, or makes objects; as a rule its call is left a call.
    Nested,
    /// Of which class the objects were that a call was made on, where classes differ in the method: as a rule the call is
    /// left a call. Else that class's method is taken in behind a check, and any other object leaves the code, or gets a call.
    Receiver,
    /// Whether a load has the value that the thread itself stored, or an equal load gave; and whether that is looked at
    /// apart for each way that meets there.
    Load,
    /// Whether a store is left out that another writes over, or that changes nothing.
    Store,
    /// Whether a store in a loop is made ahead of it, or behind it.
    Leaves,
    /// Whether a lock is left out that the thread has anyway, or two regions become one.
    Lock,
    /// Whether a new object that nobody else can come by is treated as one.
    Object,
    /// Whether what goes on after a failed test of an index gets all that the method has, or, as it will throw, only that
    /// instruction's operands.
    Index,
    /// In which block a load or a store is.
    Place,
    /// What is next in a block.
    Next,
    /// Whether the accesses to an array in several turns of a loop become vectors.
    Vector,
    /// Whether a method is taken in within itself, or, by OpenJ9, goes back to where it begins if it calls itself last; as a
    /// rule the call is left a call.
    Recursion,
}

impl About {
    /// All, with their names.
    pub const NAMED: [(&'static str, About); 16] = [
        ("loop", About::Loop),
        ("poll", About::Poll),
        ("branch", About::Branch),
        ("call", About::Call),
        ("nested", About::Nested),
        ("receiver", About::Receiver),
        ("load", About::Load),
        ("store", About::Store),
        ("leaves", About::Leaves),
        ("lock", About::Lock),
        ("object", About::Object),
        ("index", About::Index),
        ("place", About::Place),
        ("next", About::Next),
        ("vector", About::Vector),
        ("recursion", About::Recursion),
    ];

    pub fn named(name: &str) -> Option<About> {
        About::NAMED.iter().find(|a| a.0 == name).map(|a| a.1)
    }
}

impl std::fmt::Display for About {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(About::NAMED.iter().find(|a| a.1 == *self).expect("all are there").0)
    }
}

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Choice {
    pub about: About,
    /// By the program's instruction that it is about.
    pub what: String,
    pub taken: u32,
    pub of: u32,
}

/// A method's code as it was compiled. It is one more method, with locals of its own.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub struct Compiled {
    /// The method, and the instruction that it begins with: 0, or the first of a loop.
    pub of: u32,
    pub entry: u32,
    /// By C1, which leaves nothing open: see `compiler/quick.rs`.
    pub is_quick: bool,
    pub number: u64,
    /// What that number chose.
    pub choices: Vec<Choice>,
    /// What the interpreter goes on with, by the numbers that [`Ins::Trap`] has for it.
    pub(crate) exits: Vec<Ready>,
    /// The same if what is called before this instruction throws.
    pub(crate) thrown: BTreeMap<u32, u32>,
    /// Where that needs monitors first that were left out: the instruction that begins with taking them.
    #[serde(default)]
    pub(crate) takes: BTreeMap<u32, u32>,
    /// The ways out that come behind those: they have on top what was thrown, which then goes on.
    #[serde(default)]
    pub(crate) rethrows: BTreeSet<u32>,
    /// What it has no code for.
    #[serde(default)]
    pub uncompiled: BTreeSet<Uncompiled>,
    /// It was thrown away: who is still in it leaves it.
    pub gone: bool,
    /// It touches the memory of sessions that can be closed.
    #[serde(default)]
    pub(crate) is_scoped: bool,
    /// The call sites whose target it takes for a constant: it is thrown away when one of them is set.
    #[serde(default)]
    pub(crate) sites: BTreeSet<i64>,
    /// The instructions that make an object without a barrier behind it, as another barrier comes before anybody can find
    /// the object. Of Android's compiler.
    #[serde(default)]
    pub(crate) bare: BTreeSet<u32>,
}

/// An instruction that the compiler has made no code for: whoever comes to it goes on in the interpreter, or looks up first
/// what it is about.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub struct Uncompiled {
    /// The method, or one that was taken in.
    pub method: u32,
    pub at: u32,
    pub why: WhyNot,
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug, Serialize, Deserialize)]
pub enum WhyNot {
    /// The class, field or method that it names isn't known: to C2 if nobody has done it yet, to C1 if the class isn't loaded.
    Unresolved,
    /// One side of a branch, which was taken for one that nobody takes.
    NeverTaken,
}

impl std::fmt::Display for WhyNot {
    fn fmt(&self, f: &mut std::fmt::Formatter) -> std::fmt::Result {
        f.write_str(match self {
            WhyNot::Unresolved => "unresolved",
            WhyNot::NeverTaken => "branch never taken",
        })
    }
}

/// The interpreter's frames, the outermost first.
#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct Ready(pub Vec<ReadyFrame>);

#[derive(Clone, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) struct ReadyFrame {
    pub method: u32,
    pub at: u32,
    pub values: Vec<From>,
    /// Of a synchronized method that was taken in.
    pub monitor: Option<From>,
}

#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub(crate) enum From {
    Const(i64),
    Local(u32),
}

impl Compiled {
    /// Those that its ways out give the interpreter: some are objects.
    pub(crate) fn constants(&self) -> impl Iterator<Item = i64> + '_ {
        let frames = self.exits.iter().flat_map(|e| &e.0);
        let all = frames.flat_map(|f| f.values.iter().chain(&f.monitor));
        all.filter_map(|v| if let From::Const(v) = v { Some(*v) } else { None })
    }

    /// The locals that its ways out read, by instruction.
    pub(crate) fn read_by_exits(&self, code: &[Ins]) -> BTreeMap<u32, Vec<u32>> {
        let traps = (0..).zip(code).filter_map(|(at, i)| if let Ins::Trap(e) = i { Some((at, *e)) } else { None });
        // What is called stands before.
        let all = traps.chain(self.thrown.iter().map(|(at, e)| (at - 1, *e)));
        let local = |f: &From| if let From::Local(i) = f { Some(*i) } else { None };
        let of = |e: u32| {
            let frames = self.exits[e as usize].0.iter();
            frames.flat_map(|f| f.values.iter().chain(&f.monitor)).filter_map(local).collect()
        };
        let mut read: BTreeMap<u32, Vec<u32>> = all.map(|(at, e)| (at, of(e))).collect();
        for (at, from) in &self.takes {
            let there = code[*from as usize..].iter().take_while(|i| !matches!(i, Ins::Trap(_)));
            let taken = there.filter_map(|i| if let Ins::Local(l) = i { Some(*l as u32) } else { None });
            read.entry(at - 1).or_default().extend(taken);
        }
        read
    }
}

/// Where an instruction can go on, but for what it throws.
pub(crate) fn next(jvm: &Jvm, ins: Ins, at: u32) -> Vec<u32> {
    match ins {
        Ins::If(_, to) | Ins::IfTwo(_, to) | Ins::Unless(_, to) => vec![at + 1, to],
        Ins::Trap(_) => vec![],
        Ins::Goto(to) => vec![to],
        Ins::Switch(s) => {
            let s = &jvm.switches[s as usize];
            [s.other].into_iter().chain(s.cases.iter().map(|c| c.1)).collect()
        }
        Ins::Return | Ins::ReturnValue | Ins::ReturnWide | Ins::ReturnCut(_) | Ins::Throw => vec![],
        _ => vec![at + 1],
    }
}

/// Before each instruction, whether a local may still be read. What the interpreter comes to after leaving the code
/// counts, handlers too.
pub(crate) fn live(jvm: &Jvm, method: u32) -> Vec<Vec<bool>> {
    live_with(jvm, method, &BTreeMap::new())
}

/// `also`: locals that these instructions read besides.
pub(crate) fn live_with(jvm: &Jvm, method: u32, also: &BTreeMap<u32, Vec<u32>>) -> Vec<Vec<bool>> {
    let m = &jvm.methods[method as usize];
    let mut live = vec![vec![false; m.locals as usize]; m.code.len()];
    let mut changes = true;
    while std::mem::take(&mut changes) {
        for at in (0..m.code.len()).rev() {
            let ins = m.code[at];
            let mut now = vec![false; m.locals as usize];
            let handlers = m.handlers.iter().filter(|h| h.from as usize <= at && at < h.to as usize).map(|h| h.at);
            let straight: Vec<_> = match ins {
                // It goes back to wherever it was called from.
                Ins::Ret(_) => (0..m.code.len() as u32).collect(),
                Ins::Jsr(to) => vec![to],
                _ => next(jvm, ins, at as u32),
            };
            for n in straight {
                live.get(n as usize).into_iter().flatten().zip(&mut now).for_each(|(l, n)| *n |= l);
            }
            if let Ins::SetLocal(i) | Ins::SetLocalWide(i) = ins {
                now[i as usize] = false;
            }
            for n in handlers {
                live[n as usize].iter().zip(&mut now).for_each(|(l, n)| *n |= l);
            }
            if let Ins::Local(i) | Ins::LocalWide(i) | Ins::Inc(i, _) | Ins::Ret(i) = ins {
                now[i as usize] = true;
            }
            also.get(&(at as u32)).into_iter().flatten().for_each(|i| now[*i as usize] = true);
            if now != live[at] {
                live[at] = now;
                changes = true;
            }
        }
    }
    live
}
