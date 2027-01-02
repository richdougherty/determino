//! What C2 makes of a method first: values, and for each field a chain of states of its own. An access is tied to the
//! others only by those chains and by the branches before it. From facts about HotSpot's sources, 21 and 25.
//!
//! The values of locals and operands are found as in Braun and others, "Simple and Efficient Construction of Static
//! Single Assignment Form": a block that not all ways to are known of yet gets a joined value for whatever is asked of it.

use crate::compiler::anywhere::{HEAP, NATIVE};
use crate::compiler::directly::Base;
use crate::compiler::flow::{Tree, B};
use crate::compiler::handles::{ahead, is_for_compilers, is_target};
use crate::compiler::j9;
use crate::compiler::leaf::is_leaf;
use crate::compiler::packed::{packed, Packed};
use crate::compiler::rewrite::{element, User};
use crate::guest::{stop, Stop};
use crate::jvm::classfile::ClassFile;
use crate::jvm::compiled::{live, next, WhyNot};
pub use crate::jvm::compiled::{About, Choice};
use crate::jvm::flavour::Flavour;
use crate::jvm::link::{ABSTRACT, FINAL, NATIVE as IS_NATIVE, STATIC, SYNCHRONIZED};
use crate::jvm::native::values::AboutValues;
use crate::jvm::{Check, Do, Element, Handler, If, Init, Ins, Jvm, Method, Narrow, Swapping, Thread, Ty};
use crate::memory::hotspot::Stays;
use crate::memory::{Memory, Order, Swaps};
use crate::quirks::Quirk;
use determino_dex::{Insn, Kind};
use std::collections::{BTreeMap, BTreeSet};

pub(crate) type N = usize;

/// Choices, each taken off a number: the lowest part of it is the first choice.
#[derive(Clone, Default)]
pub(crate) struct Draw {
    rest: u64,
    /// Or these, and then the first of each.
    given: Vec<u32>,
    pub choices: Vec<Choice>,
}

impl Draw {
    pub fn new(number: u64) -> Draw {
        Draw { rest: number, ..Draw::default() }
    }

    pub fn taking(given: Vec<u32>) -> Draw {
        Draw { given, ..Draw::default() }
    }

    pub fn pick(&mut self, about: About, of: usize, what: impl FnOnce() -> String) -> usize {
        if of < 2 {
            return 0;
        }
        // What is given is one of the ways there are: who gives them has them from an earlier reading of the same method.
        let given = self.given.get(self.choices.len()).map(|g| (*g).min(of as u32 - 1));
        let taken = given.unwrap_or((self.rest % of as u64) as u32);
        self.rest /= of as u64;
        self.choices.push(Choice { about, what: what(), taken, of: of as u32 });
        taken as usize
    }
}

/// Fields and elements that a store to one of may be a store to another of, as far as C2 looks.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Debug)]
pub(crate) struct Slice {
    pub place: Place,
    /// Final: nothing that others do changes it, so no fence or call holds a load of it.
    pub fixed: bool,
    /// Of an object that doesn't leave the method, which one, counted from 1; 0 for all others. No fence, lock or call has
    /// to do with it.
    pub own: u32,
}

impl Slice {
    /// Whether a fence or a call holds the loads before it.
    pub fn is_held(&self) -> bool {
        !self.fixed && self.own == 0
    }
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Debug)]
pub(crate) enum Place {
    Static(u64),
    /// Of the class that declares it.
    Field(u32, u32),
    /// By the bytecode that loads one.
    Array(u8),
    /// Between two that are wide, so that nobody asks what it is.
    Any,
    /// Outside the heap.
    Native,
    /// Any place of the heap, or outside it: see [`super::anywhere`].
    Heap,
}

#[derive(Clone, PartialEq, Eq, Debug)]
pub(crate) enum Op {
    Const(i64),
    /// What is in this local at the beginning.
    Param(u32),
    /// All states at the beginning.
    Start,
    /// Where ways meet; of a slice's states if there is one.
    Phi(Option<Slice>),
    /// Only calculates.
    Pure(Ins),
    Load(Ins, Slice),
    /// Its value comes last, in one slot or two.
    Store(Ins, Slice),
    /// Takes all states and gives new ones. Without an instruction: that of a volatile access, which is in the access.
    /// The one of a lock's exit stands before it, and `Free` is the exit.
    Wide(Option<Ins>),
    /// A lock is let go. It has to do with no field: a load that comes after it in the program finds the states that the
    /// wide one before it made, and may be done first. What stores, or is wide, stays behind it.
    Free,
    /// What the call at the end of its block gives back, and the states after it.
    Result,
    After,
    /// A new object that doesn't leave the method, of this class.
    Own(u32),
}

#[derive(Clone, Debug)]
pub(crate) struct Node {
    pub op: Op,
    pub of: Vec<N>,
    /// Of a joined value: the block that each comes from.
    pub from: Vec<B>,
    /// The state that a load or a store finds; of what is wide, one for each slice. A store can have the heap's behind it.
    pub states: Vec<N>,
    /// Where the program has it. A store isn't made before this block.
    pub block: B,
    /// The blocks behind the checks that a load or a calculation needs.
    pub guards: Vec<B>,
    /// Equal loads that it wasn't joined with: C2 would have, so it has no way to swap them.
    pub behind: Vec<N>,
    /// The instruction: which method taken in, and where in it.
    pub at: (usize, u32),
}

/// What the interpreter goes on with.
#[derive(Clone, Default, Debug)]
pub(crate) struct Exit {
    /// The outermost first.
    pub frames: Vec<Out>,
    /// The locks that are held there, by the nodes that took them.
    pub locks: Vec<N>,
    /// Of those, the ones that weren't taken after all: they are now.
    pub again: Vec<N>,
    /// If there is no code from here on, and not just a check that fails: why.
    pub why: Option<WhyNot>,
}

#[derive(Clone, Debug)]
pub(crate) struct Out {
    pub method: u32,
    pub at: u32,
    /// Its locals and then its operands.
    pub values: Vec<N>,
    /// Of a synchronized method that was taken in.
    pub monitor: Option<N>,
}

#[derive(Clone, Debug)]
pub(crate) enum End {
    /// Nothing comes to it.
    None,
    Goto(B),
    /// To the first if the instruction jumps.
    Branch(Ins, Vec<N>, B, B),
    Switch(Vec<N>, B, Vec<(i32, B)>),
    /// A call or a new object, how many slots it gives, and what is there if it throws.
    Call(Ins, Vec<N>, u8, B, Exit),
    Return(Ins, Vec<N>),
    Leaves(Exit),
}

impl End {
    pub fn next(&self) -> Vec<B> {
        match self {
            End::None | End::Return(..) | End::Leaves(_) => vec![],
            End::Goto(b) | End::Call(_, _, _, b, _) => vec![*b],
            End::Branch(_, _, a, b) => vec![*b, *a],
            End::Switch(_, other, cases) => [*other].into_iter().chain(cases.iter().map(|c| c.1)).collect(),
        }
    }

    /// What led to the one leads to the other.
    pub fn leads(&mut self, from: B, to: B) {
        let ways: Vec<&mut B> = match self {
            End::None | End::Return(..) | End::Leaves(_) => vec![],
            End::Goto(b) | End::Call(_, _, _, b, _) => vec![b],
            End::Branch(_, _, a, b) => vec![a, b],
            End::Switch(_, other, cases) => [other].into_iter().chain(cases.iter_mut().map(|c| &mut c.1)).collect(),
        };
        ways.into_iter().filter(|b| **b == from).for_each(|b| *b = to);
    }

    pub fn exit_mut(&mut self) -> Option<&mut Exit> {
        match self {
            End::Call(_, _, _, _, e) | End::Leaves(e) => Some(e),
            _ => None,
        }
    }

    /// The values it takes.
    pub fn values_mut(&mut self) -> Vec<&mut N> {
        let own: &mut [N] = match self {
            End::Branch(_, of, ..) | End::Switch(of, ..) | End::Return(_, of) => of,
            End::Call(_, of, _, _, e) => {
                let own = of.iter_mut();
                return own.chain(e.values_mut()).collect();
            }
            End::Leaves(e) => return e.values_mut().collect(),
            End::None | End::Goto(_) => &mut [],
        };
        own.iter_mut().collect()
    }
}

impl Exit {
    fn values_mut(&mut self) -> impl Iterator<Item = &mut N> {
        let frames = self.frames.iter_mut().flat_map(|f| f.values.iter_mut().chain(&mut f.monitor));
        frames.chain(&mut self.again)
    }
}

#[derive(Clone, Debug)]
pub(crate) struct Block {
    pub end: End,
    pub before: Vec<B>,
    /// The states that the end takes, one for each slice; empty if it takes none.
    pub states: Vec<N>,
    /// Which instruction the end is.
    pub at: (usize, u32),
}

/// The methods whose code is in it: number 0 is the one that is compiled.
#[derive(Clone, Debug)]
pub(crate) struct Part {
    pub method: u32,
    pub(super) code: Vec<Ins>,
    /// Which locals may still be read before each instruction, exceptions included.
    live: Vec<Vec<bool>>,
    /// Whether it catches anything.
    catches: bool,
    /// Where it was called: in which part, and what the caller goes on with.
    pub caller: Option<Out>,
    pub parent: usize,
    pub(super) monitor: Option<N>,
    /// What it was called with, if it was taken in.
    given: Vec<N>,
    /// It is of the JDK's code between a method handle and what that calls.
    pub(super) is_between: bool,
}

impl Part {
    /// The object that a constructor was called on, if it was taken in.
    pub(super) fn given_first(&self) -> Option<N> {
        self.given.first().copied()
    }
}

/// What [`Graph::at_guards`] goes by.
#[derive(Clone, Debug)]
enum Mark {
    /// Others can have their turn there. With the values in use.
    Yields(Vec<N>),
    /// Code of another method that was taken in.
    TakenIn,
}

#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug)]
pub(super) enum Var {
    Local(usize, u32),
    Stack(usize, usize),
    State(Slice),
}

/// A stretch of a method's instructions without jumps into it or out of it. A loop's may be there more than once.
#[derive(Clone, Debug)]
struct Piece {
    from: u32,
    to: u32,
    /// By the instruction that it goes on with, in which piece.
    next: Vec<(u32, usize)>,
    /// If it has the test of a loop whose turns come in groups.
    group: Option<Group>,
    /// Of a group that vectors make: all that its accesses ask was asked ahead of it.
    packed: bool,
}

/// What the test of a turn is in a group of turns of a counted loop.
#[derive(Clone, Copy, PartialEq, Debug)]
enum Group {
    /// The first turn's: it asks for the last turn of the group, too. If that one is not to be, it goes on where
    /// they come one by one.
    First(Counted),
    /// Those between have none, and no poll before them.
    Within,
}

#[derive(Clone)]
pub(crate) struct Graph<'m> {
    /// Where the constants are.
    pub memory: &'m Memory,
    pub nodes: Vec<Node>,
    pub blocks: Vec<Block>,
    /// All that any instruction in it loads or stores.
    pub slices: Vec<Slice>,
    pub parts: Vec<Part>,
    /// For each barrier behind a volatile load, that load, if it goes when nobody takes its value.
    pub loads: BTreeMap<N, N>,
    /// For each lock's node, those that let it go, and the locks that were held already.
    pub locks: BTreeMap<N, (Vec<N>, Vec<N>)>,
    /// Blocks that end with a monitor's enter or exit which was put there later. They don't become one with the next, as the
    /// numbers of the nodes in a block are in the program's order.
    pub apart: BTreeSet<B>,
    /// The object of each plain access by `Unsafe` and the block that comes to it, in the order in which they were read, and
    /// what a reading before this one found out about the object.
    pub bases: Vec<(N, B)>,
    pub classes: BTreeMap<usize, Base>,
    defs: BTreeMap<(B, Var), N>,
    wide: BTreeMap<B, N>,
    /// Blocks that not all ways to are known of yet, and what was asked of them.
    open: BTreeMap<B, Vec<(Var, N)>>,
    found: BTreeSet<Slice>,
    held: Vec<N>,
    /// The objects whose locks are held that nobody else can know of, so that they aren't taken.
    unseen: Vec<N>,
    /// Where it goes if an index is wrong and the interpreter gets all that it needs, whatever comes of it there.
    pub whole: BTreeSet<B>,
    /// The accesses to arrays that are parts of vectors, by their instructions.
    pub vectors: BTreeSet<(usize, u32)>,
    /// And those that were chosen not to be.
    pub alone: BTreeSet<(usize, u32)>,
    /// By a loop's test, what it becomes. Of OpenJ9's compiler only.
    packed: BTreeMap<(usize, u32), Packed>,
    /// Of each branch the way that it is never thought to go, and of each index whether what throws for a wrong one is
    /// compiled as well. That is chosen once for all copies of an instruction, as C2 goes by what it knows of the bytecode.
    nevers: BTreeMap<(usize, u32), usize>,
    /// The call sites whose target it takes for a constant.
    pub(super) sites: BTreeSet<i64>,
    throws: BTreeMap<(usize, u32), bool>,
    /// Each new object, and the object of each access, lock and end of a constructor, in the order in which they were read.
    pub objects: Vec<N>,
    /// Those of them that are to objects that don't leave the method, and which one.
    stay: BTreeMap<usize, u32>,
    /// By the blocks, in the order in which they were read. Of OpenJ9's compiler only.
    marks: Vec<(B, Mark)>,
    /// The objects that the method's own `synchronized` blocks have locked.
    locked: Vec<N>,
    /// See [`Graph::at_guards`].
    guarded: BTreeSet<N>,
    /// The method's calls of itself that go back to where it begins. See [`Graph::calls_itself_last`].
    again: BTreeSet<u32>,
    /// See [`Graph::goes_in_again`]: by the method with the call, its instruction, the method called, and how often that is
    /// there already.
    again_within: BTreeMap<(u32, u32, u32, usize), bool>,
    /// Not with the method, but where one of its loops does.
    pub begins_late: bool,
    /// See [`crate::jvm::flavour::Rules::compiles_statements`].
    pub by_statements: bool,
    /// Android's compiler, which shares what it can with the one that goes by statements. See [`super::art`].
    pub is_art: bool,
    /// The blocks that end with a new object behind which Android's compiler leaves out the barrier.
    pub bare: BTreeSet<B>,
}

/// How many of its choices are about objects that stay.
fn which_asked(draw: &Draw) -> usize {
    draw.choices.iter().filter(|c| c.about == About::Object).count()
}

/// The most instructions that a compile takes: the model's own bound, of neither JVM.
const MOST: usize = 4000;

/// How deep it takes calls in. C2 goes 15 deep. OpenJ9's inliner follows the calls of a method it may take in 30 deep,
/// when it estimates the size.
fn deepest(jvm: &Jvm) -> usize {
    if jvm.flavour.compiles_statements {
        30
    } else {
        15
    }
}

impl<'m> Graph<'m> {
    /// Of a method from this instruction on: 0, or where a loop begins.
    pub fn of(
        jvm: &mut Jvm,
        memory: &'m Memory,
        method: u32,
        entry: u32,
        new: Draw,
    ) -> Result<(Graph<'m>, Draw), Stop> {
        let none = BTreeMap::new();
        let (mut g, mut draw) = Graph::with(jvm, memory, method, entry, &new, BTreeMap::new(), &none)?;
        // Once all is read it is known which new objects stay. Then it is read once more.
        // OpenJ9's compiler looks for such objects too: one that stays has its fields as locals or is on the stack, and
        // its monitor isn't taken.
        let (mut stay, mut which) = (BTreeMap::new(), 0);
        let mut simple = g.clone();
        simple.tidy(jvm)?;
        // The same goes for what the objects are of that `Unsafe` is asked for. What is known of one can add a choice before
        // the next, and so another way through the rest: then what is known of that comes with one more reading.
        let known = |g: &Graph, jvm: &Jvm| match g.by_statements {
            _ if g.bases.is_empty() => Ok(BTreeMap::new()),
            true => Ok(g.classes_of_bases(jvm)),
            false => Ok(g.known_bases(jvm, &g.tree()?)),
        };
        let mut classes = none.clone();
        for turn in 0.. {
            let found = known(&simple, jvm)?;
            if found == classes {
                break;
            }
            if turn > simple.bases.len() + 1 {
                return stop("a compile that finds no end of what the objects of its accesses by Unsafe are");
            }
            classes = found;
            (g, draw) = Graph::with(jvm, memory, method, entry, &new, BTreeMap::new(), &classes)?;
            simple = g.clone();
            simple.tidy(jvm)?;
        }
        // With those known, what they were given is found again behind a volatile access too: then an object that only they
        // have stays as well, and so on.
        let mut asked = BTreeSet::new();
        loop {
            let new_ones: Vec<_> =
                simple.stay_here(jvm).into_iter().filter(|(n, _)| asked.insert(simple.nodes[*n].at)).collect();
            let before = which;
            for (n, accesses) in new_ones {
                // Android's leaves nothing open there.
                if g.is_art || draw.pick(About::Object, 2, || format!("{} doesn't leave", simple.named(jvm, n))) == 0 {
                    which += 1;
                    stay.extend(accesses.into_iter().map(|a| (a, which)));
                }
            }
            if which == before {
                return Ok((g, draw));
            }
            let (again, drawn) = Graph::with(jvm, memory, method, entry, &new, stay.clone(), &classes)?;
            // The draw that goes on is the first reading's: all have to have asked the same.
            let same = drawn.choices.iter().zip(&draw.choices).all(|(a, b)| (a.about, a.of) == (b.about, b.of));
            if !same || drawn.choices.len() + which_asked(&draw) != draw.choices.len() {
                return stop("a compile whose second reading asks other choices than its first");
            }
            simple = again.clone();
            simple.tidy(jvm)?;
            simple.takes_what_objects_were_given(jvm)?;
            g = again;
        }
    }

    fn with(
        jvm: &mut Jvm,
        memory: &'m Memory,
        method: u32,
        entry: u32,
        new: &Draw,
        stay: BTreeMap<usize, u32>,
        classes: &BTreeMap<usize, Base>,
    ) -> Result<(Graph<'m>, Draw), Stop> {
        let is_art = jvm.flavour == Flavour::Art;
        let mut slices = BTreeSet::new();
        // What is wide takes the states of all slices, so they have to be known before.
        loop {
            let mut draw = new.clone();
            let mut g = Graph {
                memory,
                nodes: vec![],
                blocks: vec![],
                slices: slices.iter().copied().collect(),
                parts: vec![],
                loads: BTreeMap::new(),
                locks: BTreeMap::new(),
                apart: BTreeSet::new(),
                bases: vec![],
                classes: classes.clone(),
                defs: BTreeMap::new(),
                wide: BTreeMap::new(),
                open: BTreeMap::new(),
                found: slices.clone(),
                held: vec![],
                unseen: vec![],
                whole: BTreeSet::new(),
                vectors: BTreeSet::new(),
                alone: BTreeSet::new(),
                packed: BTreeMap::new(),
                nevers: BTreeMap::new(),
                sites: BTreeSet::new(),
                throws: BTreeMap::new(),
                objects: vec![],
                stay: stay.clone(),
                marks: vec![],
                locked: vec![],
                guarded: BTreeSet::new(),
                again: BTreeSet::new(),
                again_within: BTreeMap::new(),
                begins_late: entry > 0,
                by_statements: jvm.flavour.compiles_statements || is_art,
                is_art,
                bare: BTreeSet::new(),
            };
            let start = g.block();
            g.part(jvm, method, None, 0, None, vec![])?;
            if entry == 0 && g.by_statements && !g.is_art {
                for i in g.calls_itself_last(jvm) {
                    let ins = g.parts[0].code[i as usize];
                    let what = || format!("{}:{i} {} by going back", jvm.methods[method as usize].name, jvm.named(ins));
                    if draw.pick(About::Recursion, 2, what) == 1 {
                        g.parts[0].code[i as usize] = Ins::Goto(0);
                        g.again.insert(i);
                    }
                }
            }
            g.method(jvm, &mut draw, 0, entry, start, None)?;
            if g.found.len() == slices.len() {
                g.guarded = g.at_guards();
                return Ok((g, draw));
            }
            slices = g.found;
        }
    }

    /// Which object the next access is to, if it is one that stays.
    pub(super) fn is_own(&mut self, object: N) -> u32 {
        self.objects.push(object);
        self.stay.get(&(self.objects.len() - 1)).copied().unwrap_or(0)
    }

    /// The new objects that nobody else can come by, and the accesses to each. Simple: if all that is ever
    /// done with one is to load from it, to store to it, to lock it, to look at what it is, and to store it in an object that
    /// is known to stay, from which nothing loads it any more; and if no call that isn't taken in comes while it is locked.
    ///
    /// OpenJ9's compiler does without the last, but one that is locked anywhere mustn't be in use [at a guard](Graph::at_guards).
    /// It has arrays of a known length too: here only their monitors go, as nobody can tell the rest.
    fn stay_here(&self, jvm: &Jvm) -> Vec<(N, Vec<usize>)> {
        let users = self.users();
        let there: BTreeSet<B> = self.blocks_there().into_iter().collect();
        let is_new = |n: &N| {
            let node = &self.nodes[*n];
            let is_made = match &self.blocks[node.block].end {
                _ if !there.contains(&node.block) => false,
                End::Call(Ins::New(c), ..) => jvm.classes[*c as usize].init == Init::Done,
                // Android's goes by the length alone.
                End::Call(Ins::NewArray(_), of, ..) if self.is_art => {
                    self.is_locked(*n) && self.number(of[0]).is_some_and(|l| l >= 0)
                }
                End::Call(Ins::NewArray(c), of, ..) if self.by_statements => {
                    self.is_locked(*n)
                        && self.number(of[0]).is_some_and(|l| self.fits_on_the_stack(jvm, *n, *c, l, &users))
                }
                _ => false,
            };
            node.op == Op::Result && is_made && !(self.guarded.contains(n) && self.is_locked(*n))
        };
        let loaded_from = |n: N| if let Op::Load(_, s) = self.nodes[n].op { Some(s) } else { None };
        let loaded: BTreeSet<Slice> = self.alive().into_iter().filter_map(loaded_from).collect();
        let is_kept = |s: &Slice| s.own != 0 && !loaded.contains(s);
        let stays = |n: &N| {
            users.get(n).into_iter().flatten().all(|u| match *u {
                User::Node(u) => match &self.nodes[u].op {
                    Op::Load(Ins::GetAt(..), _) | Op::Store(Ins::PutAt(..), _) => false,
                    Op::Load(..) | Op::Wide(_) | Op::Free | Op::Pure(_) => true,
                    // Into one of its own fields. What is stored in a field that is static anybody can find.
                    Op::Store(_, slice) => {
                        let of = &self.nodes[u].of;
                        of.len() > 1 && (!of[1..].contains(n) || is_kept(slice) && of[0] != *n)
                    }
                    _ => false,
                },
                User::Joins(..) => false,
                User::End(b) => match &self.blocks[b].end {
                    End::Branch(..) | End::Leaves(_) => true,
                    End::Call(.., e)
                        if !self.by_statements && e.locks.iter().any(|l| self.nodes[*l].of.contains(n)) =>
                    {
                        false
                    }
                    End::Call(_, of, ..) => !of.contains(n),
                    _ => false,
                },
            })
        };
        let of = |n: N| self.objects.iter().enumerate().filter(|o| *o.1 == n).map(|o| o.0).collect();
        (0..self.nodes.len()).filter(is_new).filter(stays).map(|n| (n, of(n))).collect()
    }

    fn is_locked(&self, object: N) -> bool {
        self.locks.keys().any(|l| self.nodes[*l].of[0] == object && self.nodes[*l].op == Op::Wide(Some(Ins::Enter)))
    }

    /// OpenJ9 has room for 2416 bytes, if an element is found by a number that isn't known. Otherwise each is a local.
    fn fits_on_the_stack(&self, jvm: &Jvm, n: N, class: u32, length: i64, users: &BTreeMap<N, Vec<User>>) -> bool {
        let is_known = |u: &User| match *u {
            User::Node(u) => match self.nodes[u].op {
                Op::Load(Ins::GetElement(_), _) | Op::Store(Ins::PutElement(_), _) => {
                    self.number(self.nodes[u].of[1]).is_some()
                }
                _ => true,
            },
            _ => true,
        };
        let is_small = || jvm.size_of_array(class, length as u32) <= 2416;
        (1..=u32::MAX as i64 / 16).contains(&length)
            && (users.get(&n).into_iter().flatten().all(is_known) || is_small())
    }

    /// Others can have their turn here: at a call that isn't taken in, behind a monitor's enter, where a loop goes back.
    /// If a method that was taken in can come before the next such place, OpenJ9's code has a check here.
    /// Which objects count as in use there: those of the method's own locals and operands, those that its own
    /// `synchronized` blocks have locked, and those that a method that was taken in was called with.
    fn yields(&mut self, b: B, part: usize, at: u32, depth: usize) {
        if !self.by_statements || self.is_art {
            return;
        }
        let live = self.parts[part].live[at as usize].clone();
        let mut used = self.exit(b, part, at, depth, &live).frames.swap_remove(0).values;
        let mut p = part;
        while p != 0 {
            used.extend(&self.parts[p].given);
            p = self.parts[p].parent;
        }
        used.extend(&self.locked);
        self.marks.push((b, Mark::Yields(used)));
    }

    /// The new objects that are in use at one of the checks that OpenJ9's code has. Such an object keeps its
    /// monitor. Simple: of an object that is one of two, or null on another way, nothing is said, and handlers aren't followed.
    fn at_guards(&self) -> BTreeSet<N> {
        let mut found = BTreeSet::new();
        for (i, (b, mark)) in self.marks.iter().enumerate() {
            let Mark::Yields(used) = mark else { continue };
            let (mut seen, mut to_do) = (BTreeSet::new(), vec![(*b, i + 1)]);
            let mut is_guarded = false;
            while let (false, Some((b, from))) = (is_guarded, to_do.pop()) {
                match self.marks[from..].iter().find(|m| m.0 == b) {
                    Some((_, Mark::TakenIn)) => is_guarded = true,
                    Some((_, Mark::Yields(_))) => {}
                    None => {
                        to_do.extend(self.blocks[b].end.next().into_iter().filter(|n| seen.insert(*n)).map(|n| (n, 0)))
                    }
                }
            }
            if is_guarded {
                found.extend(used.iter().filter_map(|n| self.what_it_is(*n)));
            }
        }
        // And what is stored in one of them.
        loop {
            let is_store = |n: &&Node| {
                matches!(n.op, Op::Store(..)) && self.what_it_is(n.of[0]).is_some_and(|o| found.contains(&o))
            };
            let stored = self.nodes.iter().filter(is_store).flat_map(|n| &n.of[1..]);
            let more: Vec<N> = stored.filter_map(|n| self.what_it_is(*n)).filter(|n| !found.contains(n)).collect();
            if more.is_empty() {
                return found;
            }
            found.extend(more);
        }
    }

    /// The one value that a joined one can only be.
    fn what_it_is(&self, n: N) -> Option<N> {
        let (mut seen, mut to_do, mut found) = (BTreeSet::new(), vec![n], None);
        while let Some(n) = to_do.pop() {
            if !seen.insert(n) {
                continue;
            }
            match self.nodes[n].op {
                Op::Phi(_) => to_do.extend(&self.nodes[n].of),
                _ if found.is_some() => return None,
                _ => found = Some(n),
            }
        }
        found
    }

    fn block(&mut self) -> B {
        self.blocks.push(Block { end: End::None, before: vec![], states: vec![], at: (0, 0) });
        self.blocks.len() - 1
    }

    pub(super) fn after(&mut self, b: B) -> B {
        let new = self.block();
        self.blocks[new].before.push(b);
        new
    }

    pub fn node(&mut self, op: Op, of: Vec<N>, block: B, at: (usize, u32)) -> N {
        self.nodes.push(Node { op, of, from: vec![], states: vec![], block, guards: vec![], behind: vec![], at });
        self.nodes.len() - 1
    }

    pub fn constant(&mut self, v: i64) -> N {
        self.node(Op::Const(v), vec![], 0, (0, 0))
    }

    fn part(
        &mut self,
        jvm: &Jvm,
        method: u32,
        caller: Option<Out>,
        parent: usize,
        monitor: Option<N>,
        given: Vec<N>,
    ) -> Result<usize, Stop> {
        let m = &jvm.methods[method as usize];
        if self.parts.iter().map(|p| p.code.len()).sum::<usize>() + m.code.len() > MOST {
            return stop(format!("{} isn't compiled: it is too long", m.name));
        }
        let (live, catches) = (live(jvm, method), !m.handlers.is_empty());
        let code = m.code.clone();
        self.parts.push(Part { method, code, live, catches, caller, parent, monitor, given, is_between: false });
        Ok(self.parts.len() - 1)
    }

    /// So many operands are below it, in this part's frame.
    pub(super) fn is_operand(&mut self, b: B, part: usize, depth: usize, n: N) {
        self.write(b, Var::Stack(part, depth), n);
    }

    fn write(&mut self, b: B, v: Var, n: N) {
        self.defs.insert((b, v), n);
    }

    pub(super) fn read(&mut self, b: B, v: Var) -> N {
        if let Some(n) = self.defs.get(&(b, v)) {
            return *n;
        }
        if let (Var::State(Slice { own: 0, .. }), Some(n)) = (v, self.wide.get(&b)) {
            return *n;
        }
        let slice = if let Var::State(s) = v { Some(s) } else { None };
        let n = if self.open.contains_key(&b) {
            let p = self.node(Op::Phi(slice), vec![], b, (0, 0));
            self.open.get_mut(&b).expect("just seen").push((v, p));
            p
        } else {
            match *self.blocks[b].before {
                [] => match v {
                    Var::Local(0, i) => self.node(Op::Param(i), vec![], 0, (0, 0)),
                    Var::Local(..) | Var::Stack(..) => self.constant(0),
                    Var::State(_) => self.node(Op::Start, vec![], 0, (0, 0)),
                },
                [one] => self.read(one, v),
                _ => {
                    let p = self.node(Op::Phi(slice), vec![], b, (0, 0));
                    self.write(b, v, p);
                    self.join(b, v, p);
                    p
                }
            }
        };
        self.write(b, v, n);
        n
    }

    fn join(&mut self, b: B, v: Var, p: N) {
        for from in self.blocks[b].before.clone() {
            let n = self.read(from, v);
            self.nodes[p].of.push(n);
            self.nodes[p].from.push(from);
        }
    }

    fn all_known(&mut self, b: B) {
        for (v, p) in self.open.remove(&b).unwrap_or_default() {
            self.join(b, v, p);
        }
    }

    fn states(&mut self, b: B) -> Vec<N> {
        self.slices.clone().into_iter().map(|s| self.read(b, Var::State(s))).collect()
    }

    pub(super) fn wide(&mut self, b: B, ins: Option<Ins>, of: Vec<N>, at: (usize, u32)) -> N {
        let (mut states, start) = (self.states(b), self.node(Op::Start, vec![], 0, (0, 0)));
        for (n, s) in states.iter_mut().zip(&self.slices) {
            *n = if s.own == 0 { *n } else { start };
        }
        let n = self.node(Op::Wide(ins), of, b, at);
        self.nodes[n].states = states;
        self.is_wide(b, n);
        n
    }

    pub(super) fn is_wide(&mut self, b: B, n: N) {
        for s in self.found.iter().filter(|s| s.own == 0) {
            self.defs.remove(&(b, Var::State(*s)));
        }
        self.wide.insert(b, n);
    }

    fn goes(&mut self, from: B, to: B) {
        self.blocks[from].end = End::Goto(to);
        self.blocks[to].before.push(from);
    }

    /// Where the method calls itself and has nothing left to do then but return. OpenJ9's compiler can have a loop there.
    /// It looks at the statement behind the call: that must return what the call gives, and nothing else may come to it with
    /// another value. A result that is cut to a small type is no such statement. Simple: OpenJ9 also makes a loop of
    /// `return n + f(n - 1)`, if the other way returns 0.
    fn calls_itself_last(&self, jvm: &Jvm) -> Vec<u32> {
        let (method, code) = (self.parts[0].method, &self.parts[0].code);
        let m = &jvm.methods[method as usize];
        if m.flags & SYNCHRONIZED != 0 || !m.handlers.is_empty() {
            return vec![];
        }
        let is_last = |i: u32| {
            let mut to = i + 1;
            let mut seen = BTreeSet::new();
            while let Ins::Goto(on) = code[to as usize] {
                if !seen.insert(to) {
                    return false;
                }
                to = on;
            }
            match code[to as usize] {
                Ins::Return => true,
                Ins::ReturnValue | Ins::ReturnWide => {
                    to == i + 1 && (0..).zip(code).all(|(j, ins)| j == i || !next(jvm, *ins, j).contains(&to))
                }
                _ => false,
            }
        };
        let is_own = |ins: Ins| self.only_method(jvm, ins) == Some(method);
        (0..).zip(code).filter(|(i, ins)| is_own(**ins) && is_last(*i)).map(|c| c.0).collect()
    }

    /// That call: with what it gives, the method begins once more.
    fn begins_again(&mut self, jvm: &Jvm, mut b: B, i: u32, depth: usize) -> B {
        let method = self.parts[0].method;
        let (ins, m) = (jvm.methods[method as usize].code[i as usize], &jvm.methods[method as usize]);
        let of: Vec<N> = (depth - m.arguments as usize..depth).map(|s| self.read(b, Var::Stack(0, s))).collect();
        if !matches!(ins, Ins::Call(_)) {
            self.not_null(&mut b, &of, (0, i), depth);
        }
        if let Ins::CallVirtual(s, _) | Ins::CallInterface(s, ..) = ins {
            if (m.flags | jvm.classes[m.class as usize].flags) & FINAL == 0 {
                b = self.check(b, Check::Has(s, method), vec![of[0]], (0, i), depth);
            }
        }
        for (l, n) in (0..).zip(of) {
            self.write(b, Var::Local(0, l), n);
        }
        b
    }

    fn slice(&mut self, jvm: &Jvm, at: (usize, u32), ins: Ins, own: u32) -> Result<Slice, Stop> {
        let (place, fixed) = place_of(jvm, self.parts[at.0].method, at.1, ins)?;
        Ok(Slice { place, fixed, own })
    }

    /// What the interpreter would have there: this part's frame, with so many operands, and those of its callers.
    fn exit(&mut self, b: B, part: usize, at: u32, depth: usize, live: &[bool]) -> Exit {
        let mut values = vec![];
        for (i, live) in live.iter().enumerate() {
            values.push(if *live { self.read(b, Var::Local(part, i as u32)) } else { self.constant(0) });
        }
        values.extend((0..depth).map(|i| self.read(b, Var::Stack(part, i))));
        let p = &self.parts[part];
        let mut frames = vec![Out { method: p.method, at, values, monitor: p.monitor }];
        let (mut out, mut p) = (p.caller.clone(), p.parent);
        while let Some(f) = out {
            frames.insert(0, f);
            (out, p) = (self.parts[p].caller.clone(), self.parts[p].parent);
        }
        Exit { frames, locks: self.held.clone(), again: self.unseen.clone(), why: None }
    }

    /// The same where the instruction is sure to throw. With no handler in its method nothing but its own operands is
    /// needed, so many; and so on with the callers, until one has a handler: from there on out all stays.
    fn exit_that_throws(&mut self, b: B, at: (usize, u32), depth: usize, own: usize) -> Exit {
        let live = self.parts[at.0].live[at.1 as usize].clone();
        let mut exit = self.exit(b, at.0, at.1, depth, &live);
        let (none, mut part, mut own) = (self.constant(0), at.0, own);
        for f in exit.frames.iter_mut().rev() {
            if self.parts[part].catches {
                break;
            }
            let kept = f.values.len() - own;
            f.values[..kept].fill(none);
            (part, own) = (self.parts[part].parent, 0);
        }
        exit
    }

    fn leaves(&mut self, b: B, exit: Exit, at: (usize, u32)) {
        (self.blocks[b].end, self.blocks[b].at) = (End::Leaves(exit), at);
        self.blocks[b].states = self.states(b);
    }

    /// Goes on in the block that it gives if the check holds; if not, in the interpreter, with the instruction again.
    pub(super) fn check(&mut self, b: B, c: Check, of: Vec<N>, at: (usize, u32), depth: usize) -> B {
        let live = self.parts[at.0].live[at.1 as usize].clone();
        self.check_at(b, c, of, at, at.1, depth, &live)
    }

    /// A check that the instruction makes itself: if it fails, the interpreter is sure to throw. It takes `own` operands.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn check_or_throw(
        &mut self,
        b: B,
        c: Check,
        of: Vec<N>,
        at: (usize, u32),
        depth: usize,
        own: usize,
    ) -> B {
        let (fails, on) = (self.after(b), self.after(b));
        (self.blocks[b].end, self.blocks[b].at) = (End::Branch(Ins::Unless(c, 0), of, fails, on), at);
        let exit = self.exit_that_throws(fails, at, depth, own);
        self.leaves(fails, exit, at);
        on
    }

    /// Goes on if this is null; if not, in the interpreter, as [`Graph::check`].
    pub(super) fn is_null(&mut self, b: B, n: N, at: (usize, u32), depth: usize) -> B {
        let on = self.check(b, Check::NotNull, vec![n], at, depth);
        let End::Branch(ins, _, _, _) = &mut self.blocks[b].end else { unreachable!("a check") };
        *ins = Ins::If(If::Ne, 0);
        on
    }

    /// What C2 has seen at an instruction, which it goes by for all copies of it.
    pub(super) fn has_seen(
        &mut self,
        draw: &mut Draw,
        at: (usize, u32),
        of: usize,
        what: impl FnOnce() -> String,
    ) -> usize {
        *self.nevers.entry(at).or_insert_with(|| draw.pick(About::Branch, of, what))
    }

    #[allow(clippy::too_many_arguments)]
    fn check_at(&mut self, b: B, c: Check, of: Vec<N>, at: (usize, u32), to: u32, depth: usize, live: &[bool]) -> B {
        let (fails, on) = (self.after(b), self.after(b));
        (self.blocks[b].end, self.blocks[b].at) = (End::Branch(Ins::Unless(c, 0), of, fails, on), at);
        let exit = self.exit(fails, at.0, to, depth, live);
        self.leaves(fails, exit, at);
        on
    }

    /// `back`: of a method that was taken in, the block after the call.
    fn method(
        &mut self,
        jvm: &mut Jvm,
        draw: &mut Draw,
        part: usize,
        entry: u32,
        start: B,
        back: Option<B>,
    ) -> Result<(), Stop> {
        let name = jvm.methods[self.parts[part].method as usize].name.clone();
        let code = self.parts[part].code.clone();
        let mut pieces = pieces(jvm, &code, entry);
        let is_call = |i| part == 0 && self.again.contains(&i);
        // OpenJ9 has no multiplication of longs in vectors there.
        let multiplies_longs = &*jvm.architecture != "s390x";
        let (turns, packed) = match self.is_art {
            true => (never_polls(&pieces)?, BTreeMap::new()),
            false => turns(&mut pieces, &code, draw, &name, (self.by_statements, multiplies_longs), is_call)?,
        };
        for (at, of) in packed {
            self.vectors.extend(of.accesses.iter().map(|i| (part, *i)));
            self.packed.insert((part, at), of);
        }
        let next: Vec<Vec<usize>> = pieces.iter().map(|p| p.next.iter().map(|n| n.1).collect()).collect();
        let tree = Tree::of(&next)?;
        let mut left = vec![0; pieces.len()];
        tree.order.iter().flat_map(|p| &next[*p]).for_each(|n| left[*n] += 1);
        let block: Vec<B> = pieces.iter().map(|_| self.block()).collect();
        left.iter().zip(&block).filter(|l| *l.0 > 0).for_each(|(_, b)| {
            self.open.insert(*b, vec![]);
        });
        let mut depths = vec![0; pieces.len()];
        let mut locks = vec![(vec![], vec![]); pieces.len()];
        locks[0] = (self.held.clone(), self.unseen.clone());
        self.goes(start, block[0]);
        for &p in &tree.order {
            if !self.blocks[block[p]].before.is_empty() {
                (self.held, self.unseen) = locks[p].clone();
                let piece = pieces[p].clone();
                let ends = self.piece(jvm, draw, part, &piece, block[p], depths[p], back)?;
                for (from, to, depth) in ends {
                    let n = piece.next.iter().find(|n| n.0 == to).expect("where it goes").1;
                    (depths[n], locks[n]) = (depth, (self.held.clone(), self.unseen.clone()));
                    let mut from = from;
                    let polls = turns.get(&(piece.to - 1, to)) == Some(&true);
                    if turns.contains_key(&(piece.to - 1, to)) {
                        self.yields(from, part, to, depth);
                    }
                    if polls && pieces[n].group != Some(Group::Within) {
                        let live = self.parts[part].live[to as usize].clone();
                        from = self.check_at(from, Check::Kept, vec![], (part, piece.to - 1), to, depth, &live);
                    }
                    self.goes(from, block[n]);
                }
            }
            for &n in &next[p] {
                left[n] -= 1;
                if left[n] == 0 {
                    self.all_known(block[n]);
                }
            }
        }
        Ok(())
    }

    /// One piece. Gives where it goes on: from which block, with which instruction, and how many operands.
    #[allow(clippy::too_many_arguments)]
    fn piece(
        &mut self,
        jvm: &mut Jvm,
        draw: &mut Draw,
        part: usize,
        piece: &Piece,
        mut b: B,
        mut depth: usize,
        back: Option<B>,
    ) -> Result<Vec<(B, u32, usize)>, Stop> {
        let code = self.parts[part].code.clone();
        let method = self.parts[part].method;
        macro_rules! push {
            ($n:expr) => {{
                let n = $n;
                self.write(b, Var::Stack(part, depth), n);
                depth += 1;
            }};
        }
        macro_rules! push_of {
            ($wide:expr, $n:expr) => {{
                push!($n);
                if $wide {
                    push!(self.constant(0));
                }
            }};
        }
        for i in piece.from..piece.to {
            let ins = code[i as usize];
            let at = (part, i);
            let named = |jvm: &Jvm| format!("{}:{i} {}", jvm.methods[method as usize].name, jvm.named(ins));
            // The n-th operand from the top, 0 is the top; and the last so many, in their order.
            macro_rules! top {
                ($n:expr) => {
                    self.read(b, Var::Stack(part, depth - 1 - $n))
                };
            }
            macro_rules! last {
                ($n:expr) => {{
                    let n = $n;
                    (depth - n..depth).map(|s| self.read(b, Var::Stack(part, s))).collect::<Vec<N>>()
                }};
            }
            if let Some((n, wide)) = Thread::calculates(ins) {
                let mut guards = vec![];
                if let Ins::Do(t @ (Ty::Int | Ty::Long), Do::Div | Do::Rem) = ins {
                    let by = last!(1 + t.wide() as usize);
                    b = self.check_or_throw(b, Check::NotZero(t.wide()), by, at, depth, n);
                    guards.push(b);
                }
                let of = last!(n);
                depth -= n;
                if let Some(v) = self.is_known_as(ins, &of) {
                    push_of!(wide, self.constant(v));
                    continue;
                }
                let n = self.node(Op::Pure(ins), of, b, at);
                self.nodes[n].guards = guards;
                push_of!(wide, n);
                continue;
            }
            match ins {
                Ins::Const(v) => push!(self.constant(v)),
                Ins::ConstWide(v) => push_of!(true, self.constant(v)),
                Ins::Local(l) => push!(self.read(b, Var::Local(part, l as u32))),
                Ins::LocalWide(l) => push_of!(true, self.read(b, Var::Local(part, l as u32))),
                Ins::SetLocal(l) => {
                    let n = top!(0);
                    depth -= 1;
                    self.write(b, Var::Local(part, l as u32), n);
                }
                Ins::SetLocalWide(l) => {
                    let n = top!(1);
                    depth -= 2;
                    self.write(b, Var::Local(part, l as u32), n);
                }
                Ins::Inc(l, by) => {
                    let of = vec![self.read(b, Var::Local(part, l as u32)), self.constant(by as i64)];
                    let n = self.node(Op::Pure(Ins::Do(Ty::Int, Do::Add)), of, b, at);
                    self.write(b, Var::Local(part, l as u32), n);
                }
                Ins::Pop(n) => depth -= n as usize,
                Ins::Dup(n, under) => {
                    let (n, under) = (n as usize, under as usize);
                    let all = last!(n + under);
                    depth -= n + under;
                    all[under..].iter().chain(&all).for_each(|n| push!(*n));
                }
                Ins::Swap => {
                    let all = last!(2);
                    depth -= 2;
                    push!(all[1]);
                    push!(all[0]);
                }
                Ins::InstanceOf(_) => {
                    let of = last!(1);
                    depth -= 1;
                    push!(self.node(Op::Pure(ins), of, b, at));
                }
                Ins::AreOfValues => {
                    let of = last!(2);
                    depth -= 2;
                    push!(self.node(Op::Pure(ins), of, b, at));
                }
                Ins::Cast(k) => {
                    let of = last!(1);
                    let known = self.number(of[0]);
                    if !known.is_some_and(|o| o == 0 || jvm.object(o).is_ok_and(|o| jvm.is_a(o.class, k))) {
                        b = self.check_or_throw(b, Check::Is(k), of, at, depth, 1);
                    }
                }
                Ins::Length => {
                    let of = last!(1);
                    b = self.check_or_throw(b, Check::NotNull, of.clone(), at, depth, 1);
                    depth -= 1;
                    let n = self.node(Op::Pure(ins), of, b, at);
                    self.nodes[n].guards = vec![b];
                    push!(n);
                }
                Ins::GetStatic(_, order, e) | Ins::GetField(_, order, e) => {
                    if let Ins::GetStatic(..) = ins {
                        let s = self.slice(jvm, at, ins, 0)?;
                        if let Some(v) = self.constant_static(jvm, s, e) {
                            push_of!(e.wide() > 0, self.constant(v));
                            continue;
                        }
                    }
                    let of = last!(matches!(ins, Ins::GetField(..)) as usize);
                    if let Some(object) = of.first().and_then(|o| self.number(*o)).filter(|o| *o != 0) {
                        let s = self.slice(jvm, at, ins, 0)?;
                        let is_target = matches!(s.place, Place::Field(k, at) if is_target(jvm, k, at));
                        let known = match is_target {
                            true => self.target_of(jvm, object),
                            false => self.constant_field(jvm, s, e, object),
                        };
                        if let Some(v) = known {
                            depth -= 1;
                            push_of!(e.wide() > 0, self.constant(v));
                            continue;
                        }
                    }
                    let guards = self.not_null(&mut b, &of, at, depth);
                    depth -= of.len();
                    let own = of.first().map_or(0, |o| self.is_own(*o));
                    let order = if own == 0 { order } else { Order::Plain };
                    if order == Order::Volatile && self.by_statements {
                        self.wide(b, None, vec![], at);
                    }
                    let n = self.load(jvm, b, with(ins, order), of, guards, at, own)?;
                    if order == Order::Volatile {
                        let may_go = self.by_statements || jvm.quirks.contains(&Quirk::C2UnusedVolatileLoad);
                        let barrier = self.wide(b, None, if may_go { vec![] } else { vec![n] }, at);
                        self.loads.insert(barrier, n);
                    }
                    push_of!(e.wide() > 0, n);
                }
                Ins::GetElement(e) => {
                    let of = last!(2);
                    let mut guards = vec![];
                    if !piece.packed {
                        guards = self.not_null(&mut b, &of, at, depth);
                        b = self.index(b, draw, &of, at, depth, || named(jvm));
                    }
                    guards.push(b);
                    depth -= 2;
                    let n = self.load(jvm, b, ins, of, guards, at, 0)?;
                    push_of!(e.wide() > 0, n);
                }
                Ins::PutStatic(_, order, e) | Ins::PutField(_, order, e) => {
                    let of = last!(1 + e.wide() + matches!(ins, Ins::PutField(..)) as usize);
                    if let Ins::PutField(..) = ins {
                        self.not_null(&mut b, &of, at, depth);
                    }
                    depth -= of.len();
                    let own = if let Ins::PutField(..) = ins { self.is_own(of[0]) } else { 0 };
                    let order = if own == 0 { order } else { Order::Plain };
                    if order == Order::Volatile {
                        self.wide(b, None, vec![], at);
                    }
                    self.store(jvm, b, with(ins, order), of, at, own)?;
                    if order == Order::Volatile {
                        self.wide(b, None, vec![], at);
                    }
                }
                Ins::PutElement(e) => {
                    let of = last!(3 + e.wide());
                    if !piece.packed {
                        self.not_null(&mut b, &of, at, depth);
                        b = self.index(b, draw, &of, at, depth, || named(jvm));
                    }
                    if matches!(e, Element::Reference | Element::Any) {
                        b = self.check_or_throw(b, Check::Takes, vec![of[0], of[2]], at, depth, 3);
                    }
                    depth -= of.len();
                    self.store(jvm, b, ins, of, at, 0)?;
                }
                Ins::StoreFence(Stays::Final) => {
                    let this = self.read(b, Var::Local(part, 0));
                    if self.is_own(this) == 0 {
                        self.wide(b, Some(ins), vec![], at);
                    }
                }
                Ins::Enter => {
                    let of = last!(1);
                    self.not_null(&mut b, &of, at, depth);
                    depth -= 1;
                    if part == 0 {
                        self.locked.push(of[0]);
                    }
                    self.enters(b, of[0], at);
                    self.yields(b, part, i + 1, depth);
                }
                Ins::Leave => {
                    let of = last!(1);
                    depth -= 1;
                    self.lets_go(b, of[0], at);
                }
                Ins::New(c) => b = self.makes(b, c, at, &mut depth),
                Ins::NewArray(_) => {
                    let of = last!(1);
                    b = self.check(b, Check::NotNegative, of.clone(), at, depth);
                    depth -= 1;
                    b = self.ends_in_call(b, ins, of, 1, false, at, &mut depth);
                }
                // The object of a lambda, with what it keeps.
                Ins::Lambda(_, n) => {
                    let of = last!(n as usize);
                    depth -= of.len();
                    b = self.ends_in_call(b, ins, of, 1, false, at, &mut depth);
                }
                Ins::Call(m)
                | Ins::CallDirect(m)
                | Ins::CallDirectIn(m, _)
                | Ins::CallVirtual(_, m)
                | Ins::CallInterface(_, m, _)
                | Ins::Linked(m, _)
                | Ins::LinkedOn(m, _) => {
                    let own = matches!(ins, Ins::Linked(_, w) | Ins::LinkedOn(_, w) if w != 0) as usize;
                    let given = jvm.methods[m as usize].arguments as usize - own;
                    let mut of = last!(given);
                    // What a method handle calls, if the compiler knows the handle.
                    let (mut ins, mut m) = (ins, m);
                    while let Some(to) = self.behind(jvm, ins, &of) {
                        (ins, m, of) = to;
                    }
                    if !matches!(ins, Ins::Call(_) | Ins::Linked(..)) {
                        self.not_null(&mut b, &of, at, depth);
                    }
                    let about = jvm.about_values(m);
                    match about {
                        Some(AboutValues::Monitor) => {
                            if self.can_be_of_values(jvm, of[0]) {
                                b = self.check(b, Check::HasIdentity, of, at, depth);
                            }
                            depth -= given;
                            continue;
                        }
                        // As long as one of them has identity it is a comparison of two references, and else a call may follow.
                        Some(AboutValues::Same)
                            if of[0] == of[1] || !of.iter().all(|n| self.can_be_of_values(jvm, *n)) =>
                        {
                            depth -= given;
                            push!(self.node(Op::Pure(Ins::IsSame), of, b, at));
                            continue;
                        }
                        _ => {}
                    }
                    if let Some(fence) = fence(&jvm.methods[m as usize].name) {
                        depth -= given;
                        self.wide(b, Some(fence), vec![], at);
                        continue;
                    }
                    // What the compiler has in place of the JDK's own ways to a field or an element.
                    let own = exchange_for(jvm, m, false);
                    if let Some(own) = own {
                        depth -= given;
                        b = self.exchanges(jvm, b, own, of, at, &mut depth)?;
                        continue;
                    }
                    if let Some(n) = self.instead_of(jvm, m, &of) {
                        depth -= given;
                        push!(n);
                        continue;
                    }
                    if let Some(c) = self.class_to_make(jvm, m, &of) {
                        depth -= given;
                        b = self.makes(b, c, at, &mut depth);
                        continue;
                    }
                    if &*jvm.methods[m as usize].name == CURRENT_THREAD {
                        push!(self.node(Op::Pure(Ins::CurrentThread), vec![], b, at));
                        continue;
                    }
                    // A cast to a class that the compiler knows is the same as one in bytecode.
                    if jvm.methods[m as usize].name.starts_with("java/lang/Class.cast(") {
                        let mirror = self.number(of[0]).filter(|c| *c != 0);
                        if let Some(k) = mirror.and_then(|c| jvm.classes.iter().position(|k| k.mirror == c)) {
                            b = self.check(b, Check::Is(k as u32), vec![of[1]], at, depth);
                            depth -= given;
                            push!(of[1]);
                            continue;
                        }
                    }
                    if self.is_passed(jvm, part, ins) {
                        if jvm.methods[m as usize].name.starts_with("java/lang/Class.isAssignableFrom(") {
                            b = self.check(b, Check::NotNull, vec![of[1]], at, depth);
                        }
                        depth -= given;
                        let gives = gives(jvm, m)?;
                        let next = self.ends_in_call(b, ins, of, gives, false, at, &mut depth);
                        // Nothing is thrown there, so nobody asks what the locals are.
                        let none = self.constant(0);
                        if let End::Call(.., exit) = &mut self.blocks[b].end {
                            exit.frames.iter_mut().for_each(|f| f.values.fill(none));
                        }
                        b = next;
                        continue;
                    }
                    let before = depth;
                    depth -= given;
                    if let Some(on) = self.of_the_jdk(jvm, draw, b, ins, &of, at, before, &mut depth)? {
                        b = on;
                        continue;
                    }
                    depth = before;
                    let mut others = Others::Leave;
                    // Only what is behind a handle: a form with the object that its call has been linked to.
                    let mut with = of.clone();
                    let form = self.form_for(jvm, ins, &mut with);
                    let is_sure = about.is_some()
                        || form.is_some()
                        || self.is_sure(jvm, part, m)
                        || self.is_reflection(jvm, m, &of);
                    let to = match (ins, form.or(self.only_method(jvm, ins))) {
                        // Simple: C2 can take that in too, where it knows the class. It loads only what never changes.
                        _ if jvm.about_values(self.parts[part].method).is_some() => None,
                        (_, Some(m)) if is_sure && self.count_of(part, m) == 0 => self.fits_in(jvm, m, part)?,
                        (Ins::CallVirtual(s, m) | Ins::CallInterface(s, m, _), None) => {
                            let all = each_one(jvm, s, m);
                            // OpenJ9's code has a call for the others.
                            let ways = if self.by_statements { 1 } else { 2 };
                            let what = || receivers(jvm, &named(jvm), &all, ways);
                            match draw.pick(About::Receiver, ways * all.len() + 1, what) {
                                0 => None,
                                n => {
                                    if self.by_statements || n > all.len() {
                                        others = Others::Call;
                                    }
                                    let m = all[(n - 1) % all.len()];
                                    let to = self.fits_in(jvm, m, part)?;
                                    let is_within = self.count_of(part, m) > 0;
                                    to.filter(|_| !is_within || self.goes_in_again(draw, at, m, || named(jvm)))
                                }
                            }
                        }
                        (_, Some(m)) => self.fits_in(jvm, m, part)?.filter(|to| match to.1 {
                            _ if self.is_art && self.is_caught(jvm, m, at) => false,
                            true if self.is_art && self.count_of(part, m) == 0 => {
                                draw.pick(About::Call, 2, || named(jvm)) == 0
                            }
                            false => draw.pick(About::Call, 2, || named(jvm)) == 0,
                            true if self.count_of(part, m) > 0 => self.goes_in_again(draw, at, m, || named(jvm)),
                            true => draw.pick(About::Nested, 2, || named(jvm)) == 1,
                        }),
                        _ => None,
                    };
                    let Some((m, _)) = to else {
                        let gives = gives(jvm, m)?;
                        depth -= given;
                        b = self.ends_in_call(b, ins, of, gives, true, at, &mut depth);
                        continue;
                    };
                    let is_only = |m: u32| {
                        let m = &jvm.methods[m as usize];
                        (m.flags | jvm.classes[m.class as usize].flags) & FINAL != 0
                    };
                    let mut miss = None;
                    match ins {
                        Ins::CallVirtual(s, _) | Ins::CallInterface(s, ..) if others == Others::Call => {
                            let (fails, on) = (self.after(b), self.after(b));
                            let is_it = Ins::Unless(Check::Has(s, m), 0);
                            (self.blocks[b].end, self.blocks[b].at) = (End::Branch(is_it, vec![of[0]], fails, on), at);
                            (miss, b) = (Some(fails), on);
                        }
                        // Where no class can have another method there is nothing to ask.
                        Ins::CallVirtual(_, named) if named == m && is_only(m) => {}
                        Ins::CallVirtual(s, _) | Ins::CallInterface(s, ..) => {
                            b = self.check(b, Check::Has(s, m), vec![of[0]], at, depth)
                        }
                        _ => {}
                    }
                    depth -= given;
                    let live = self.waits(part, i);
                    let caller = self.exit(b, part, i + 1, depth, &live).frames.pop();
                    let (flags, class) = (jvm.methods[m as usize].flags, jvm.methods[m as usize].class);
                    let monitor = (flags & SYNCHRONIZED != 0).then(|| match flags & STATIC != 0 {
                        true => self.constant(jvm.classes[class as usize].mirror),
                        false => of[0],
                    });
                    if self.by_statements {
                        self.marks.push((b, Mark::TakenIn));
                    }
                    let to = self.part(jvm, m, caller, part, monitor, with.clone())?;
                    if is_sure {
                        self.parts[to].is_between = true;
                        self.parts[to].code = ahead(jvm, m);
                    }
                    for l in 0..jvm.methods[m as usize].locals {
                        let n = if let Some(n) = with.get(l as usize) { *n } else { self.constant(0) };
                        self.write(b, Var::Local(to, l), n);
                    }
                    if let Some(on) = monitor {
                        self.enters(b, on, at);
                        self.yields(b, to, 0, 0);
                    }
                    let (held, unseen) = (self.held.clone(), self.unseen.clone());
                    let go_on = self.block();
                    self.open.insert(go_on, vec![]);
                    self.method(jvm, draw, to, 0, b, Some(go_on))?;
                    (self.held, self.unseen) = (held, unseen);
                    if let Some(on) = monitor {
                        // Its own code let it go, on each of its ways.
                        if self.unseen.last() == Some(&on) {
                            self.unseen.pop();
                        } else {
                            self.held.pop();
                        }
                    }
                    if let Some(miss) = miss {
                        let (gives, mut above) = (gives(jvm, m)?, depth);
                        let called = self.ends_in_call(miss, ins, of, gives, true, at, &mut above);
                        for s in 0..gives as usize {
                            let n = self.read(called, Var::Stack(part, depth + s));
                            self.write(called, Var::Stack(to, s), n);
                        }
                        self.goes(called, go_on);
                    }
                    self.all_known(go_on);
                    if self.blocks[go_on].before.is_empty() {
                        return Ok(vec![]);
                    }
                    b = go_on;
                    // What it gives is where its caller's operands go on.
                    for s in 0..gives(jvm, m)? as usize {
                        let n = self.read(b, Var::Stack(to, s));
                        push!(n);
                    }
                }
                Ins::If(..) | Ins::IfTwo(..) => {
                    let n = if let Ins::If(..) = ins { 1 } else { 2 };
                    let (Ins::If(_, to) | Ins::IfTwo(_, to)) = ins else { unreachable!() };
                    let (mut ins, mut of) = (ins, last!(n));
                    if let (Ins::If(how @ (If::Eq | If::Ne), to), Op::Pure(Ins::IsSame)) = (ins, &self.nodes[of[0]].op)
                    {
                        ins = Ins::IfTwo(if how == If::Eq { If::Ne } else { If::Eq }, to);
                        of = self.nodes[of[0]].of.clone();
                    }
                    if piece.group == Some(Group::Within) {
                        let to = piece.next[0].0;
                        return Ok(vec![(b, to, depth - n)]);
                    }
                    let known = self.is_known_way(ins, &of).filter(|_| piece.group.is_none());
                    if let Some(goes) = known {
                        return Ok(vec![(b, if goes { to } else { i + 1 }, depth - n)]);
                    }
                    let never = match self.by_statements || self.parts[part].is_between {
                        true => self.goes_now(jvm, ins, &of).map_or(0, |goes| if goes { 2 } else { 1 }),
                        false => self.has_seen(draw, at, 3, || named(jvm)),
                    };
                    let (yes, no) = (self.after(b), self.after(b));
                    (self.blocks[b].end, self.blocks[b].at) = (End::Branch(ins, of, yes, no), at);
                    let mut out = vec![];
                    for (arm, is, to) in [(no, 2, i + 1), (yes, 1, to)] {
                        if never == is {
                            let live = self.parts[part].live[i as usize].clone();
                            let mut exit = self.exit(arm, part, i, depth, &live);
                            exit.why = Some(WhyNot::NeverTaken);
                            self.leaves(arm, exit, at);
                        } else {
                            out.push((arm, to, depth - n));
                        }
                    }
                    if let Some(Group::First(c)) = piece.group {
                        let Some(on) = out.iter_mut().find(|o| o.1 == c.on) else { return Ok(out) };
                        // As a long, so that nothing goes over.
                        let pure = |g: &mut Graph, ins, of: Vec<N>| g.node(Op::Pure(ins), of, on.0, at);
                        let (none, by) = (self.constant(0), self.constant(c.by));
                        let local = self.read(on.0, Var::Local(part, c.local as u32));
                        let local = pure(self, Ins::Convert(Ty::Int, Ty::Long), vec![local]);
                        let last = pure(self, Ins::Do(Ty::Long, Do::Add), vec![local, none, by, none]);
                        let end = self.blocks[b].end.clone();
                        let to = if let End::Branch(_, of, ..) = end { of.get(1).copied() } else { None };
                        let to = pure(self, Ins::Convert(Ty::Int, Ty::Long), vec![to.unwrap_or(none)]);
                        let is = pure(self, Ins::Compare(Ty::Long, 0), vec![last, none, to, none]);
                        let (yes, no) = (self.after(on.0), self.after(on.0));
                        let end = End::Branch(Ins::If(c.how, 0), vec![is], yes, no);
                        (self.blocks[on.0].end, self.blocks[on.0].at) = (end, at);
                        on.0 = yes;
                        out.push((no, REST, depth - n));
                        if let (true, Some(of)) = (piece.packed, self.packed.get(&at).cloned()) {
                            let (on, to) = (yes, c.on);
                            let on = self.packs(on, part, at, &of, c, |no| out.push((no, REST, depth - n)));
                            out.iter_mut().find(|o| o.1 == to).expect("the way on").0 = on;
                        }
                    }
                    return Ok(out);
                }
                Ins::Switch(s) => {
                    let of = last!(1);
                    depth -= 1;
                    let s = jvm.switches[s as usize].clone();
                    let mut out = vec![];
                    let mut arm = |g: &mut Graph, to: u32| {
                        let arm = g.after(b);
                        out.push((arm, to, depth));
                        arm
                    };
                    let other = arm(self, s.other);
                    let cases = s.cases.iter().map(|c| (c.0, arm(self, c.1))).collect();
                    (self.blocks[b].end, self.blocks[b].at) = (End::Switch(of, other, cases), at);
                    return Ok(out);
                }
                Ins::Goto(to) if part == 0 && self.again.contains(&i) => {
                    return Ok(vec![(self.begins_again(jvm, b, i, depth), to, 0)]);
                }
                Ins::Goto(to) => return Ok(vec![(b, to, depth)]),
                Ins::Return | Ins::ReturnValue | Ins::ReturnWide | Ins::ReturnCut(_) | Ins::UnlessFinalized => {
                    let is_open = |l: &N| {
                        let (p, i) = self.nodes[*l].at;
                        p == part && self.parts[p].code[i as usize] == Ins::Enter
                    };
                    if self.held.iter().any(is_open) {
                        return stop(format!("{} isn't compiled: its monitors aren't balanced", named(jvm)));
                    }
                    if ins == Ins::UnlessFinalized {
                        let this = self.read(b, Var::Local(part, 0));
                        b = self.check(b, Check::NotFinalized, vec![this], at, depth);
                    }
                    let n = match ins {
                        Ins::Return | Ins::UnlessFinalized => 0,
                        Ins::ReturnWide => 2,
                        _ => 1,
                    };
                    let mut of = last!(n);
                    let Some(to) = back else {
                        (self.blocks[b].end, self.blocks[b].at) = (End::Return(ins, of), at);
                        self.blocks[b].states = self.states(b);
                        return Ok(vec![]);
                    };
                    if let Ins::ReturnCut(e) = ins {
                        of[0] = match self.number(of[0]).filter(|_| !self.by_statements) {
                            Some(v) => self.constant(e.cut(v)),
                            None => self.cut(e, of[0], at),
                        };
                    }
                    if let Some(on) = self.parts[part].monitor {
                        self.lets_go(b, on, at);
                    }
                    of.iter().enumerate().for_each(|(s, n)| self.write(b, Var::Stack(part, s), *n));
                    self.goes(b, to);
                    return Ok(vec![]);
                }
                Ins::Throw => {
                    let exit = self.exit_that_throws(b, at, depth, 1);
                    self.leaves(b, exit, at);
                    return Ok(vec![]);
                }
                Ins::Find(_) => {
                    let live = self.parts[part].live[i as usize].clone();
                    let mut exit = self.exit(b, part, i, depth, &live);
                    exit.why = Some(WhyNot::Unresolved);
                    self.leaves(b, exit, at);
                    return Ok(vec![]);
                }
                _ => return stop(format!("{} isn't compiled", named(jvm))),
            }
        }
        Ok(vec![(b, piece.to, depth)])
    }

    /// The locals that may be read after a call: by what comes next, or by a handler.
    fn waits(&self, part: usize, call: u32) -> Vec<bool> {
        let live = &self.parts[part].live;
        let next = live.get(call as usize + 1);
        live[call as usize].iter().enumerate().map(|(i, l)| *l || next.is_some_and(|n| n[i])).collect()
    }

    fn enters(&mut self, b: B, on: N, at: (usize, u32)) {
        if self.is_own(on) > 0 {
            self.unseen.push(on);
            return;
        }
        let n = self.wide(b, Some(Ins::Enter), vec![on], at);
        self.locks.insert(n, (vec![], self.held.clone()));
        self.held.push(n);
    }

    /// Javac has them as in brackets.
    fn lets_go(&mut self, b: B, on: N, at: (usize, u32)) {
        if self.is_own(on) > 0 {
            self.unseen.pop();
            return;
        }
        let n = self.wide(b, Some(Ins::Leave), vec![on], at);
        self.node(Op::Free, vec![on, n], b, at);
        if let Some(e) = self.held.pop() {
            self.locks.get_mut(&e).expect("it was entered").0.push(n);
        }
    }

    /// A value as it is after it was kept in this kind of field.
    pub fn cut(&mut self, e: Element, n: N, at: (usize, u32)) -> N {
        let ins = match e {
            Element::Byte => Ins::Narrow(Narrow::Byte),
            Element::Char => Ins::Narrow(Narrow::Char),
            Element::Short => Ins::Narrow(Narrow::Short),
            Element::Truth => {
                let one = self.constant(1);
                return self.node(Op::Pure(Ins::Do(Ty::Int, Do::And)), vec![n, one], 0, at);
            }
            _ => return n,
        };
        self.node(Op::Pure(ins), vec![n], 0, at)
    }

    fn not_null(&mut self, b: &mut B, of: &[N], at: (usize, u32), depth: usize) -> Vec<B> {
        if of.is_empty() {
            return vec![];
        }
        *b = self.check_or_throw(*b, Check::NotNull, of[..1].to_vec(), at, depth, of.len());
        vec![*b]
    }

    /// C2 may widen the test of an index to stand for others, too. Then it can fail where nothing throws, so all is kept
    /// for the interpreter. After it was wrong with that it compiles the method again without.
    fn index(
        &mut self,
        b: B,
        draw: &mut Draw,
        of: &[N],
        at: (usize, u32),
        depth: usize,
        what: impl FnOnce() -> String,
    ) -> B {
        let place = of[..2].to_vec();
        let live = &self.parts[at.0].live[at.1 as usize];
        let is_needed = !self.parts[at.0].catches && (live.contains(&true) || depth > of.len());
        let throws = |g: &mut Graph| *g.throws.entry(at).or_insert_with(|| draw.pick(About::Index, 2, what) == 1);
        if self.by_statements || is_needed && throws(self) {
            return self.check_or_throw(b, Check::Index, place, at, depth, of.len());
        }
        let on = self.check(b, Check::Index, place, at, depth);
        let End::Branch(_, _, fails, _) = self.blocks[b].end else { unreachable!("a check") };
        self.whole.insert(fails);
        on
    }

    #[allow(clippy::too_many_arguments)]
    fn load(
        &mut self,
        jvm: &Jvm,
        b: B,
        ins: Ins,
        of: Vec<N>,
        guards: Vec<B>,
        at: (usize, u32),
        own: u32,
    ) -> Result<N, Stop> {
        let s = self.slice(jvm, at, ins, own)?;
        Ok(self.load_of(b, ins, s, of, guards, at))
    }

    pub(super) fn load_of(&mut self, b: B, ins: Ins, s: Slice, of: Vec<N>, guards: Vec<B>, at: (usize, u32)) -> N {
        self.found.insert(s);
        let state = self.read(b, Var::State(s));
        let n = self.node(Op::Load(ins, s), of, b, at);
        (self.nodes[n].states, self.nodes[n].guards) = (vec![state], guards);
        n
    }

    #[allow(clippy::too_many_arguments)]
    fn store(&mut self, jvm: &Jvm, b: B, ins: Ins, of: Vec<N>, at: (usize, u32), own: u32) -> Result<(), Stop> {
        let s = self.slice(jvm, at, ins, own)?;
        self.store_of(b, ins, s, of, at);
        Ok(())
    }

    pub(super) fn store_of(&mut self, b: B, ins: Ins, s: Slice, of: Vec<N>, at: (usize, u32)) {
        self.found.insert(s);
        let state = self.read(b, Var::State(s));
        let n = self.node(Op::Store(ins, s), of, b, at);
        self.nodes[n].states = vec![state];
        self.write(b, Var::State(s), n);
        if self.is_in_the_heap(s) {
            let heap = self.read(b, Var::State(HEAP));
            self.nodes[n].states.push(heap);
            self.write(b, Var::State(HEAP), n);
        }
    }

    /// An atomic add or exchange of the compiler's own. No code is left behind it: it is an instruction.
    pub(super) fn exchanges(
        &mut self,
        jvm: &Jvm,
        b: B,
        own: u32,
        of: Vec<N>,
        at: (usize, u32),
        depth: &mut usize,
    ) -> Result<B, Stop> {
        let n = self.node(Op::After, vec![], b, at);
        let b = self.ends_in_call(b, Ins::Call(own), of, gives(jvm, own)?, false, at, depth);
        self.is_wide(b, n);
        Ok(b)
    }

    /// The block ends with what may take long, and throw. After a call the code may have been thrown away.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn ends_in_call(
        &mut self,
        b: B,
        ins: Ins,
        of: Vec<N>,
        gives: u8,
        wide: bool,
        at: (usize, u32),
        depth: &mut usize,
    ) -> B {
        let live = self.waits(at.0, at.1);
        let exit = self.exit(b, at.0, at.1 + 1, 0, &live);
        if wide {
            self.yields(b, at.0, at.1 + 1, *depth);
        }
        let next = self.after(b);
        self.blocks[b].states = self.states(b);
        (self.blocks[b].end, self.blocks[b].at) = (End::Call(ins, of, gives, next, exit), at);
        if wide {
            let n = self.node(Op::After, vec![], b, at);
            self.is_wide(next, n);
        }
        if self.changes_native(NATIVE, ins) && self.found.contains(&NATIVE) {
            let n = self.node(Op::After, vec![], b, at);
            self.write(next, Var::State(NATIVE), n);
        }
        if gives > 0 {
            let n = self.node(Op::Result, vec![], b, at);
            self.write(next, Var::Stack(at.0, *depth), n);
            if let Ins::New(_) = ins {
                self.objects.push(n);
            }
        }
        if gives > 1 {
            let n = self.constant(0);
            self.write(next, Var::Stack(at.0, *depth + 1), n);
        }
        *depth += gives as usize;
        if !wide {
            return next;
        }
        self.check_at(next, Check::Kept, vec![], at, at.1 + 1, *depth, &live)
    }

    /// A new object of this class: on the heap, or one that stays in this code.
    fn makes(&mut self, b: B, c: u32, at: (usize, u32), depth: &mut usize) -> B {
        if !self.stay.contains_key(&self.objects.len()) {
            return self.ends_in_call(b, Ins::New(c), vec![], 1, false, at, depth);
        }
        let n = self.node(Op::Own(c), vec![], b, at);
        self.objects.push(n);
        self.write(b, Var::Stack(at.0, *depth), n);
        *depth += 1;
        b
    }

    /// The method that a call comes to, if there is but one.
    fn only_method(&self, jvm: &Jvm, ins: Ins) -> Option<u32> {
        match ins {
            Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) => Some(m),
            Ins::CallVirtual(s, m) | Ins::CallInterface(s, m, _) => only_one(jvm, s, m),
            _ => None,
        }
    }

    /// How often the method is there from this part on out.
    fn count_of(&self, mut part: usize, m: u32) -> usize {
        let mut count = (self.parts[part].method == m) as usize;
        while part != 0 {
            part = self.parts[part].parent;
            count += (self.parts[part].method == m) as usize;
        }
        count
    }

    /// Whether a method is taken in that is there already. One answer goes for all copies of the call that are as deep, so
    /// that a few methods that call each other don't use up the number.
    fn goes_in_again(&mut self, draw: &mut Draw, at: (usize, u32), m: u32, what: impl FnOnce() -> String) -> bool {
        let key = (self.parts[at.0].method, at.1, m, self.count_of(at.0, m));
        *self.again_within.entry(key).or_insert_with(|| draw.pick(About::Recursion, 2, what) == 1)
    }

    /// Android's compiler doesn't take in what catches where the call is in a `try`, and nothing where it is in a handler.
    /// Simple: of the second only a call right in the handler's first block counts.
    fn is_caught(&self, jvm: &Jvm, m: u32, at: (usize, u32)) -> bool {
        let of = &jvm.methods[self.parts[at.0].method as usize];
        let catches = !jvm.methods[m as usize].handlers.is_empty();
        let is_first = |h: &Handler| {
            h.at <= at.1 && !of.code[h.at as usize..at.1 as usize].iter().any(|i| i.returns() || ends_a_block(*i))
        };
        catches && of.handlers.iter().any(|h| (h.from..h.to).contains(&at.1)) || of.handlers.iter().any(is_first)
    }

    /// The method, if its code can be taken in, and whether that still has calls of its own or makes objects.
    fn fits_in(&mut self, jvm: &mut Jvm, m: u32, part: usize) -> Result<Option<(u32, bool)>, Stop> {
        let mut callers = vec![self.parts[part].method];
        let mut p = part;
        while p != 0 {
            p = self.parts[p].parent;
            callers.push(self.parts[p].method);
        }
        let there = self.parts.iter().map(|p| p.code.len()).sum::<usize>();
        Ok(match fits(jvm, m, &mut callers)? {
            Fits::Not => None,
            Fits::Whole => Some((m, false)),
            Fits::WithCalls if jvm.methods[m as usize].code.len() + there > MOST => None,
            Fits::WithCalls => Some((m, true)),
        })
    }
}

/// What compiled code has for an object of another class than the one whose method it has taken in.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Others {
    Leave,
    Call,
}

/// The methods that the classes with objects have for a selector, in the order in which the classes were linked.
fn each_one(jvm: &Jvm, selector: u32, m: u32) -> Vec<u32> {
    let above = jvm.methods[m as usize].class;
    let mut found = vec![];
    for c in (0..jvm.classes.len() as u32).filter(|c| jvm.is_a(*c, above)) {
        let class = &jvm.classes[c as usize];
        if class.flags & ABSTRACT != 0 || class.init == Init::No || jvm.needs_check(c) {
            continue;
        }
        let Ok(i) = class.virtuals.binary_search_by_key(&selector, |v| v.0) else { continue };
        let m = class.virtuals[i].1;
        if !found.contains(&m) {
            found.push(m);
        }
    }
    found
}

/// The call, and which way is which class's: with a call for the others, or leaving the code.
fn receivers(jvm: &Jvm, call: &str, all: &[u32], ways: usize) -> String {
    let class = |m: &u32| jvm.classes[jvm.methods[*m as usize].class as usize].name.replace('/', ".");
    let each = all.iter().map(|m| if ways > 1 { class(m) } else { class(m) + " or a call" });
    let more = all.iter().filter(|_| ways > 1).map(|m| class(m) + " or a call");
    let each: Vec<_> = (1..).zip(each.chain(more)).map(|(n, of)| format!("{n} {of}")).collect();
    format!("{call}: {}", each.join(", "))
}

/// Whether a method's code can be taken in where it is called.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Fits {
    Not,
    /// With all that it calls.
    Whole,
    /// But calls are left in it, or it makes objects.
    WithCalls,
}

/// Methods that C2 knows and makes one barrier of.
fn fence(name: &str) -> Option<Ins> {
    let (class, method) = name.rsplit_once('.')?;
    if !matches!(class, "java/lang/invoke/VarHandle" | "jdk/internal/misc/Unsafe" | "sun/misc/Unsafe") {
        return None;
    }
    Some(match method {
        "fullFence()V" => Ins::Fence,
        "loadFence()V" | "loadLoadFence()V" | "acquireFence()V" => Ins::LoadFence,
        "storeFence()V" | "releaseFence()V" => Ins::StoreFence(Stays::All),
        "storeStoreFence()V" => Ins::StoreFence(Stays::Stores),
        _ => return None,
    })
}

/// The methods of `Unsafe`'s that C2 has one atomic instruction for.
const EXCHANGES: [&str; 5] = [
    "getAndAddInt(Ljava/lang/Object;JI)I",
    "getAndAddLong(Ljava/lang/Object;JJ)J",
    "getAndSetInt(Ljava/lang/Object;JI)I",
    "getAndSetLong(Ljava/lang/Object;JJ)J",
    "getAndSetReference(Ljava/lang/Object;JLjava/lang/Object;)Ljava/lang/Object;",
];
/// What stands before the names of ours; and before that if nobody takes what an add gives.
const OF_C2: &str = "C2's ";
const OF_OPENJ9: &str = "OpenJ9's ";
const UNUSED: &str = "unused ";

fn before_names(jvm: &Jvm) -> &'static str {
    if jvm.flavour.compiles_statements {
        OF_OPENJ9
    } else {
        OF_C2
    }
}

/// Whether the compiler has an atomic exchange, and an add if there is any, of a value with this descriptor. OpenJ9's has
/// none for a reference, nor on 32 bits for a `long`: those are loops in Java.
pub(super) fn has_exchange(jvm: &Jvm, kind: char) -> bool {
    match kind {
        _ if !jvm.flavour.compiles_statements => true,
        'I' => true,
        'J' => jvm.width != crate::jvm::layout::Width::Bits32,
        _ => false,
    }
}

/// The first letter of what it gives.
fn kind_of(name: &str) -> char {
    name.split_once(')').and_then(|n| n.1.chars().next()).expect("a method's descriptor")
}

/// Which of [`EXCHANGES`] a method is, if it is one: Java's, or one that [`exchange`] made. Simple: on Android it stays a
/// call.
fn exchange_named(jvm: &Jvm, m: u32) -> Option<&'static str> {
    if jvm.flavour == Flavour::Art {
        return None;
    }
    let name = &*jvm.methods[m as usize].name;
    let name = name.strip_prefix("jdk/internal/misc/Unsafe.").or(name.strip_prefix(before_names(jvm)))?;
    EXCHANGES.into_iter().find(|n| *n == name && has_exchange(jvm, kind_of(n)))
}

/// What the compiler has in this method's place, if it is such a one.
pub(super) fn exchange_for(jvm: &mut Jvm, m: u32, is_unused: bool) -> Option<u32> {
    exchange_named(jvm, m).and_then(|n| exchange(jvm, n, is_unused))
}

/// A compiler has instructions of its own in place of the loops that these are in Java. Here too it is a loop, but one that belongs to the
/// compiled code. Simple: as it ends in a branch, stores behind it wait for it.
pub(super) fn exchange(jvm: &mut Jvm, name: &str, is_unused: bool) -> Option<u32> {
    let name = *EXCHANGES.iter().find(|n| **n == name)?;
    let adds = name.starts_with("getAndAdd");
    let e = Element::of(crate::jvm::link::types(&name[name.find('(')?..]).1);
    // Only an add has another form then.
    let own = before_names(jvm);
    let (name, order) = match is_unused && adds {
        true => (format!("{UNUSED}{own}{name}"), Swaps::Unused),
        false => (format!("{own}{name}"), Swaps::Volatile),
    };
    if let Some(m) = jvm.method_named(&name) {
        return Some(m);
    }
    // Unsafe, the object, the place, the number; and what was there.
    let (arguments, was, wide) = (5 + e.wide() as u32, 7, e.wide() > 0);
    use Ins::*;
    let mut code = vec![Local(1), Local(2), GetAt(e, Order::Plain), SetLocal(was)];
    code.extend([Local(1), Local(2), Local(was)]);
    match (adds, wide) {
        (true, true) => {
            code.extend([Local(was), Const(0), Local(4), Const(0), Do(Ty::Long, self::Do::Add), Pop(1)]);
        }
        (true, false) => code.extend([Local(was), Local(4), Do(Ty::Int, self::Do::Add)]),
        _ => code.push(Local(4)),
    }
    code.extend([SwapAt(e, Swapping { tells: false, order, weak: false }), If(self::If::Eq, 0), Local(was)]);
    code.extend(if wide { vec![Const(0), ReturnWide] } else { vec![ReturnValue] });
    Some(jvm.made(&name, arguments, was as u32 + 1, code))
}

const CURRENT_THREAD: &str = "java/lang/Thread.currentThread()Ljava/lang/Thread;";

/// A call of it is none in compiled code: that has instructions in its place, or, by a `VarHandle`, as a rule. Or it is a
/// call that has to do with no memory.
fn is_an_instruction(jvm: &Jvm, ins: Ins) -> bool {
    let (Ins::Call(m) | Ins::CallDirect(m) | Ins::CallDirectIn(m, _) | Ins::CallVirtual(_, m) | Ins::LinkedOn(m, _)) =
        ins
    else {
        return false;
    };
    let name = &*jvm.methods[m as usize].name;
    match ins {
        Ins::LinkedOn(..) => name.starts_with("java/lang/invoke/VarHandleGuards."),
        _ => {
            let is_ordered = jvm.flavour != Flavour::Art
                && crate::compiler::access::is_ordered(name, jvm.flavour.compiles_statements);
            is_ordered
                || is_leaf(jvm, ins)
                || name == CURRENT_THREAD
                || is_for_compilers(name)
                || fence(name).is_some()
                || exchange_named(jvm, m).is_some()
        }
    }
}

/// The field, or the kind of array, that a method's instruction loads or stores, and whether the field is final.
pub(super) fn place_of(jvm: &Jvm, method: u32, at: u32, ins: Ins) -> Result<(Place, bool), Stop> {
    let m = &jvm.methods[method as usize];
    let c = &jvm.classes[m.class as usize];
    let (Some(file), Some(member)) = (&c.file, m.member) else { return stop("a field without a class file") };
    let code = file.methods[member as usize].code.as_ref().expect("it has instructions");
    let b = m.bytecode[at as usize] as usize;
    if let Some(all) = &code.dalvik {
        let insn = all.binary_search_by_key(&(b as u32), |i| i.0).map(|i| &all[i].1);
        let member = match (insn, element(ins)) {
            (Ok(Insn::ArrayGet { kind, .. } | Insn::ArrayPut { kind, .. }), _) => {
                return Ok((Place::Array(array_of(*kind)), false));
            }
            (Ok(Insn::FilledNewArray { .. } | Insn::FillArrayData { .. }), Some((e, _))) => {
                // Simple: of bytes and booleans, and of shorts and chars, it doesn't say which.
                let kind = match e {
                    Element::Wide => Kind::Wide,
                    Element::Reference => Kind::Object,
                    Element::Byte => Kind::Byte,
                    Element::Short => Kind::Short,
                    _ => Kind::Int,
                };
                return Ok((Place::Array(array_of(kind)), false));
            }
            (
                Ok(
                    Insn::Get { field, .. }
                    | Insn::Put { field, .. }
                    | Insn::StaticGet { field, .. }
                    | Insn::StaticPut { field, .. },
                ),
                _,
            ) => *field as u16,
            _ => return stop("an access that no instruction of a DEX file has"),
        };
        return field_of(jvm, m.class, file, member, ins);
    }
    if let Ins::GetElement(_) | Ins::PutElement(_) = ins {
        // The bytecodes that store are in the order of those that load.
        let op = code.bytes[b];
        return Ok((Place::Array(if op >= 0x4f { op - 0x4f + 0x2e } else { op }), false));
    }
    field_of(jvm, m.class, file, (code.bytes[b + 1] as u16) << 8 | code.bytes[b + 2] as u16, ins)
}

/// The kinds of arrays of a DEX file by the bytecodes that load from them. Of a byte and a boolean array it knows which.
fn array_of(kind: Kind) -> u8 {
    match kind {
        Kind::Int => 0x2e,
        Kind::Wide => 0x2f,
        Kind::Object => 0x32,
        Kind::Byte => 0x33,
        Kind::Char => 0x34,
        Kind::Short => 0x35,
        Kind::Boolean => 0x36,
    }
}

/// The field that this constant of a class names.
fn field_of(jvm: &Jvm, of: u32, file: &ClassFile, member: u16, ins: Ins) -> Result<(Place, bool), Stop> {
    let (class, name, descriptor) = file.member(member)?;
    let named = crate::jvm::loaders::seen_by(jvm.loader_of(of), class);
    let c = jvm.class_names.get(named.as_str()).copied();
    let Some((k, i, is_static)) = c.and_then(|c| jvm.resolve_field(c, name, descriptor)) else {
        return stop(format!("the field {class}.{name} isn't found by the compiler"));
    };
    let k_ = &jvm.classes[k as usize];
    let f = if is_static { &k_.statics[i] } else { &k_.fields[i] };
    let place = match ins {
        Ins::GetStatic(a, ..) | Ins::PutStatic(a, ..) => Place::Static(a),
        _ => Place::Field(k, f.at),
    };
    Ok((place, f.flags & FINAL != 0))
}

/// How many slots a method gives back.
pub(super) fn gives(jvm: &Jvm, m: u32) -> Result<u8, Stop> {
    let m = &jvm.methods[m as usize];
    let Some(from) = m.name.find('(') else {
        // One of our own, that a call site was linked to.
        if let Some(i) = m.code.iter().find(|i| matches!(i, Ins::Return | Ins::ReturnValue | Ins::ReturnWide)) {
            return Ok(match i {
                Ins::Return => 0,
                Ins::ReturnValue => 1,
                _ => 2,
            });
        }
        return stop(format!("a call of {} isn't compiled: what it gives isn't in its name", m.name));
    };
    // Behind the types some of our own say whose they are.
    let types = m.name[from..].split_once(' ').map_or(&m.name[from..], |t| t.0);
    Ok(match crate::jvm::link::types(types).1 {
        "V" => 0,
        "J" | "D" => 2,
        "" => return stop(format!("a call of {} isn't compiled: what it gives isn't in its name", m.name)),
        _ => 1,
    })
}

/// The one method that a call by a selector can come to. For HotSpot's compilers it is what all classes linked so far
/// have. One that was only loaded, to verify another, has no objects yet, and isn't counted.
pub(super) fn only_one(jvm: &Jvm, selector: u32, m: u32) -> Option<u32> {
    if jvm.flavour.compiles_statements {
        return j9::only_one(jvm, selector, m);
    }
    let above = jvm.methods[m as usize].class;
    let mut found = None;
    for c in (0..jvm.classes.len() as u32).filter(|c| jvm.is_a(*c, above)) {
        let class = &jvm.classes[c as usize];
        if class.flags & ABSTRACT != 0 || jvm.needs_check(c) {
            continue;
        }
        let Ok(i) = class.virtuals.binary_search_by_key(&selector, |v| v.0) else { continue };
        if found.replace(class.virtuals[i].1).is_some_and(|f| f != class.virtuals[i].1) {
            return None;
        }
    }
    found
}

/// What the JVM looks for on the stack to know who asks with which permissions.
const PRIVILEGED: [&str; 2] = ["/AccessController.executePrivileged(", "/AccessController.doPrivileged("];

/// So many bytes a method can have that C2 takes in where the call is hot (`FreqInlineSize`): on POWER, s390x and ARMv7, and elsewhere.
const LARGEST: [usize; 2] = [175, 325];
/// So many code units on Android.
const LARGEST_OF_ART: usize = 32;
/// And so many registers in all that are taken in round a call.
const REGISTERS_OF_ART: u32 = 32;

/// Whether C2 never takes the method in for its size. Simple: OpenJ9 weighs what the code does, and here it has no limit.
fn is_large(jvm: &Jvm, of: &Method) -> bool {
    let is_lower = ["ppc64", "ppc64le", "s390x", "arm"].contains(&&*jvm.architecture);
    if jvm.flavour == Flavour::Art {
        return jvm.member_of(of).and_then(|m| m.code.as_ref()).is_some_and(|c| c.units > LARGEST_OF_ART);
    }
    let most = LARGEST[!is_lower as usize];
    let is_forced = jvm.member_of(of).is_some_and(|m| m.forced);
    !jvm.flavour.compiles_statements && !is_forced && jvm.code_size(of) > most
}

fn fits(jvm: &mut Jvm, m: u32, callers: &mut Vec<u32>) -> Result<Fits, Stop> {
    let of = &jvm.methods[m as usize];
    let locks = of.flags & SYNCHRONIZED != 0;
    // How often a method is taken in within itself: C2 has `MaxRecursiveInlineLevel`, which is 1.
    let most_again = match jvm.flavour {
        Flavour::Art => 4,
        _ if jvm.flavour.compiles_statements => 2,
        _ => 1,
    };
    let registers = || callers.iter().map(|c| jvm.methods[*c as usize].locals).sum::<u32>();
    if jvm.flavour == Flavour::Art && registers() > REGISTERS_OF_ART {
        return Ok(Fits::Not);
    }
    if of.member.is_none() && jvm.about_values(m).is_none()
        || of.flags & (IS_NATIVE | ABSTRACT) != 0
        || callers.iter().filter(|c| **c == m).count() > most_again
        || callers.len() > deepest(jvm)
    {
        return Ok(Fits::Not);
    }
    if locks && of.flags & STATIC != 0 && jvm.classes[of.class as usize].mirror == 0 {
        return Ok(Fits::Not);
    }
    // Simple: the JVM looks for the frames of these.
    let looked_for = jvm.member_of(of).is_some_and(|m| m.reserved);
    if looked_for || PRIVILEGED.iter().chain(&[".runWith("]).any(|n| of.name.contains(n)) {
        return Ok(Fits::Not);
    }
    if is_large(jvm, of) {
        return Ok(Fits::Not);
    }
    if of.code.is_empty() {
        jvm.translate(m)?;
    }
    if jvm.call_stays(m) {
        return Ok(Fits::Not);
    }
    callers.push(m);
    let mut found = Fits::Whole;
    for i in jvm.methods[m as usize].code.clone() {
        let whole = match i {
            i if is_an_instruction(jvm, i) => true,
            Ins::Call(m)
            | Ins::CallDirect(m)
            | Ins::CallDirectIn(m, _)
            | Ins::CallVirtual(_, m)
            | Ins::CallInterface(_, m, _)
            | Ins::Linked(m, _)
            | Ins::LinkedOn(m, _) => {
                if gives(jvm, m).is_err() {
                    found = Fits::Not;
                    break;
                }
                // Once it has a call it doesn't matter how many.
                let is_plain = matches!(i, Ins::Call(_) | Ins::CallDirect(_) | Ins::CallDirectIn(..));
                is_plain && found == Fits::Whole && fits(jvm, m, callers)? == Fits::Whole
            }
            Ins::New(_) | Ins::NewArray(_) | Ins::Lambda(..) => false,
            i if is_known(i) => true,
            _ => {
                found = Fits::Not;
                break;
            }
        };
        if !whole {
            found = Fits::WithCalls;
        }
        if i == Ins::UnlessFinalized {
            break;
        }
    }
    callers.pop();
    Ok(found)
}

fn ends_a_block(ins: Ins) -> bool {
    matches!(ins, Ins::If(..) | Ins::IfTwo(..) | Ins::Goto(_) | Ins::Switch(_) | Ins::Throw)
}

/// The same access with this order.
fn with(ins: Ins, order: Order) -> Ins {
    match ins {
        Ins::GetField(f, _, e) => Ins::GetField(f, order, e),
        Ins::PutField(f, _, e) => Ins::PutField(f, order, e),
        i => i,
    }
}

/// Whether the compiler knows what to make of it.
fn is_known(ins: Ins) -> bool {
    use Ins::*;
    let moves = matches!(
        ins,
        Const(_)
            | ConstWide(_)
            | Local(_)
            | LocalWide(_)
            | SetLocal(_)
            | SetLocalWide(_)
            | Inc(..)
            | Pop(_)
            | Dup(..)
            | Swap
    );
    let goes = matches!(ins, If(..) | IfTwo(..) | Goto(_) | Switch(_) | Throw | Find(_) | UnlessFinalized)
        || matches!(ins, Return | ReturnValue | ReturnWide | ReturnCut(_));
    let looks =
        matches!(ins, InstanceOf(_) | AreOfValues | Cast(_) | Length | Enter | Leave | StoreFence(Stays::Final));
    moves || goes || looks || crate::compiler::rewrite::element(ins).is_some() || Thread::calculates(ins).is_some()
}

/// The first is the one with the entry.
fn pieces(jvm: &Jvm, code: &[Ins], entry: u32) -> Vec<Piece> {
    // Compiled code has nothing of what comes for an object with a finalizer.
    let goes = |at: u32| match code[at as usize] {
        Ins::UnlessFinalized => vec![],
        i => next(jvm, i, at),
    };
    let (mut seen, mut first, mut to_do) = (BTreeSet::new(), BTreeSet::from([entry]), vec![entry]);
    while let Some(at) = to_do.pop() {
        if !seen.insert(at) {
            continue;
        }
        let next = goes(at);
        // A jump to the next instruction is a jump too.
        if next.as_slice() != [at + 1] || matches!(code[at as usize], Ins::Goto(_) | Ins::Switch(_)) {
            first.extend(&next);
        }
        to_do.extend(next);
    }
    let from: Vec<u32> = [entry].into_iter().chain(first.iter().copied().filter(|f| *f != entry)).collect();
    let piece = |f: u32| {
        let mut to = f + 1;
        while !first.contains(&to) && goes(to - 1) == [to] {
            to += 1;
        }
        let mut all = vec![];
        for n in goes(to - 1) {
            if all.iter().all(|g: &(u32, usize)| g.0 != n) {
                all.push((n, from.iter().position(|f| *f == n).expect("a piece begins there")));
            }
        }
        Piece { from: f, to, next: all, group: None, packed: false }
    };
    from.iter().map(|f| piece(*f)).collect()
}

/// Whether there is a poll on the way back of a loop, by its last instruction and the loop's first.
type Polls = BTreeMap<(u32, u32), bool>;

/// Android's compiled code asks in each turn whether it has to wait for the collector, and never leaves there. So
/// nothing is to be seen of that.
fn never_polls(pieces: &[Piece]) -> Result<Polls, Stop> {
    let next: Vec<Vec<usize>> = pieces.iter().map(|p| p.next.iter().map(|n| n.1).collect()).collect();
    let mut polls = BTreeMap::new();
    for (first, all) in Tree::of(&next)?.loops {
        for p in all.iter().filter(|p| pieces[**p].next.iter().any(|n| n.1 == first)) {
            polls.insert((pieces[*p].to - 1, pieces[first].from), false);
        }
    }
    Ok(polls)
}

/// What is done with the loops as such. Gives the polls too, and by a loop's test what vectors make of it.
fn turns(
    pieces: &mut Vec<Piece>,
    code: &[Ins],
    draw: &mut Draw,
    name: &str,
    (by_statements, multiplies_longs): (bool, bool),
    is_call: impl Fn(u32) -> bool,
) -> Result<(Polls, BTreeMap<u32, Packed>), Stop> {
    let next: Vec<Vec<usize>> = pieces.iter().map(|p| p.next.iter().map(|n| n.1).collect()).collect();
    let mut loops = Tree::of(&next)?.loops;
    loops.sort_by_key(|l| (l.1.len(), l.0));
    let (mut polls, mut packed) = (BTreeMap::new(), BTreeMap::new());
    for i in 0..loops.len() {
        let (first, all) = loops[i].clone();
        let from = pieces[first].from;
        let now: Vec<Vec<usize>> = pieces.iter().map(|p| p.next.iter().map(|n| n.1).collect()).collect();
        let what = || format!("{name}:{from} the loop");
        // One that is a call sets all that the method was given.
        let is_plain = !all.iter().any(|p| is_call(pieces[*p].to - 1));
        let tree = Tree::of(&now)?;
        let counted = is_plain.then(|| is_counted(pieces, &tree, code, first, &all, by_statements)).flatten();
        // OpenJ9 too has no poll in a loop that it takes to end soon.
        let poll = counted.is_none() || draw.pick(About::Poll, 2, what) == 0;
        for p in all.iter().filter(|p| pieces[**p].next.iter().any(|n| n.1 == first)) {
            polls.insert((pieces[*p].to - 1, from), poll);
        }
        let leaves_first = all.len() > 1 && pieces[first].next.iter().any(|n| !all.contains(&n.1));
        let step = counted.filter(|c| c.ahead);
        // 1: the test is made once ahead of the loop, which then has it at its end. OpenJ9 gives its loops that shape too.
        // 2: one turn is made ahead of the loop. OpenJ9's unroller doesn't do that, so by statements it isn't a way.
        // 3, 4: two or three turns in one, each with its test. 5 to 7: groups of 2, 4 or 8 turns with one test, and a
        // loop for the turns left over. OpenJ9's unroller has both kinds, with up to 8 turns in one.
        let mut ways = vec![0];
        ways.extend((!by_statements).then_some(2));
        ways.extend(leaves_first.then_some(1));
        ways.extend(counted.is_some().then_some([3, 4]).into_iter().flatten());
        ways.extend(step.is_some().then_some([5, 6, 7]).into_iter().flatten());
        ways.sort();
        let way = ways[draw.pick(About::Loop, ways.len(), what)];
        if way == 0 {
            continue;
        }
        if let (5.., Some(step)) = (way, step) {
            let turns = [2, 4, 8][way - 5];
            // OpenJ9 has no vectors in a loop with a poll, nor for some of its accesses only.
            let is_one = by_statements && !poll;
            let of = is_one.then(|| packed_of(multiplies_longs, pieces, code, first, &all, step, turns)).flatten();
            let is_packed = of.is_some() && draw.pick(About::Vector, 2, what) == 1;
            if let (Some(of), true) = (of, is_packed) {
                packed.insert(pieces[first].to - 1, of);
            }
            let was = pieces.len();
            let copies: Vec<BTreeMap<usize, usize>> =
                (0..turns).map(|t| all.iter().copied().zip(was + t * all.len()..).collect()).collect();
            for (t, copy) in copies.iter().enumerate() {
                for p in &all {
                    let mut piece = pieces[*p].clone();
                    piece.packed = is_packed;
                    for (_, n) in &mut piece.next {
                        *n = if *n == first {
                            copies[(t + 1) % turns][&first]
                        } else {
                            copy.get(n).copied().unwrap_or(*n)
                        };
                    }
                    if *p == first {
                        let of_first = Counted { by: step.by * (turns as i64 - 1), ..step };
                        piece.group = Some(if t == 0 { Group::First(of_first) } else { Group::Within });
                        if t == 0 {
                            piece.next.push((REST, first));
                        } else {
                            piece.next.retain(|n| all.contains(&back(&copies, n.1)));
                        }
                    }
                    pieces.push(piece);
                }
            }
            for (p, piece) in pieces.iter_mut().enumerate().take(was) {
                if !all.contains(&p) {
                    piece.next.iter_mut().filter(|n| n.1 == first).for_each(|n| n.1 = copies[0][&first]);
                }
            }
            begins_with(pieces, &mut loops[i + 1..], first, copies[0][&first]);
            for l in &mut loops[i + 1..] {
                if l.1.contains(&first) || l.1.is_superset(&all) {
                    l.1.extend(was..pieces.len());
                }
            }
            continue;
        }
        let mut all = all;
        let was = pieces.len();
        for _ in 0..if way == 4 { 2 } else { 1 } {
            let these = if way == 1 { BTreeSet::from([first]) } else { all.clone() };
            let was = pieces.len();
            let copy: BTreeMap<usize, usize> = these.iter().copied().zip(was..).collect();
            let copies: Vec<Piece> = these.iter().map(|p| pieces[*p].clone()).collect();
            pieces.extend(copies);
            for (p, piece) in pieces.iter_mut().enumerate() {
                let is_copy = p >= was;
                for (_, n) in &mut piece.next {
                    *n = match (way, *n == first) {
                        // From outside to the copy, and from there on to the loop itself.
                        (1 | 2, true) if !is_copy && !all.contains(&p) => copy[&first],
                        (3 | 4, true) if all.contains(&p) => copy[&first],
                        (_, true) => first,
                        _ if is_copy => copy.get(n).copied().unwrap_or(*n),
                        _ => *n,
                    };
                }
            }
            if way < 3 {
                begins_with(pieces, &mut loops[i + 1..], first, copy[&first]);
            }
            all.extend(copy.values());
        }
        for l in &mut loops[i + 1..] {
            if l.1.contains(&first) || l.1.is_superset(&all) {
                l.1.extend(was..pieces.len());
            }
        }
    }
    Ok((polls, packed))
}

/// Stands for the instruction where the turns that are left over of a group go on.
const REST: u32 = u32::MAX;

/// What vectors make of the loop, if its turns go straight from the test to the way back.
fn packed_of(
    multiplies_longs: bool,
    pieces: &[Piece],
    code: &[Ins],
    first: usize,
    all: &BTreeSet<usize>,
    step: Counted,
    turns: usize,
) -> Option<Packed> {
    let asks = |i: u32| {
        matches!(
            code[i as usize],
            Ins::Local(_) | Ins::Const(_) | Ins::Length | Ins::Do(..) | Ins::If(..) | Ins::IfTwo(..)
        )
    };
    let is_product = |i: &u32| matches!(code[*i as usize], Ins::Do(Ty::Long, Do::Mul));
    if step.by != 1 || !(pieces[first].from..pieces[first].to).all(asks) {
        return None;
    }
    let mut p = pieces[first].next.iter().find(|n| n.0 == step.on)?.1;
    let (mut turn, mut count) = (vec![], 1);
    while p != first {
        turn.extend(pieces[p].from..pieces[p].to);
        count += 1;
        let [next] = pieces[p].next[..] else { return None };
        p = next.1;
    }
    (count == all.len() && (multiplies_longs || !turn.iter().any(is_product)))
        .then(|| packed(code, &turn, step.local, turns))
        .flatten()
}

/// Which piece of the loop this is a copy of; itself if it is none.
fn back(copies: &[BTreeMap<usize, usize>], p: usize) -> usize {
    copies.iter().flatten().find(|c| *c.1 == p).map_or(p, |c| *c.0)
}

/// If the method began with this piece, it now does with that one.
fn begins_with(pieces: &mut [Piece], loops: &mut [(usize, BTreeSet<usize>)], first: usize, new: usize) {
    if first != 0 {
        return;
    }
    pieces.swap(0, new);
    let other = |n: usize| match n {
        0 => new,
        n if n == new => 0,
        n => n,
    };
    for p in &mut *pieces {
        p.next.iter_mut().for_each(|n| n.1 = other(n.1));
    }
    for l in loops {
        if l.1.contains(&0) {
            l.1.insert(new);
        }
    }
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub(super) struct Counted {
    pub local: u16,
    /// In a turn; in a group's test, in all but one of its turns.
    pub by: i64,
    /// What the test asks of the local for a turn, and where that begins.
    how: If,
    on: u32,
    /// Its test comes first in a turn, so that a turn that it lets through is done as a whole.
    ahead: bool,
}

/// Whether C2 would count its turns: one local goes up or down by a fixed step in every turn, and a test of it leaves.
/// The test may ask for a field each time, if nothing in the loop could change what it gives; be for `!=`; and come before
/// the step, as in `n-- > 0`. Simple: with any call in the loop such a field is none, and nor is what a method taken in gives,
/// as in `i < list.size()`; a step is an `iinc`. By statements, as OpenJ9 compiles, these three shapes aren't looked for.
fn is_counted(
    pieces: &[Piece],
    tree: &Tree,
    code: &[Ins],
    first: usize,
    all: &BTreeSet<usize>,
    by_statements: bool,
) -> Option<Counted> {
    let ins = |p: &usize| pieces[*p].from..pieces[*p].to;
    let sets = |l: u16| all.iter().flat_map(ins).any(|i| matches!(code[i as usize], Ins::SetLocal(x) if x == l));
    let steps = |l: u16| {
        let all = all.iter().flat_map(|p| ins(p).map(|i| (*p, code[i as usize])));
        all.filter_map(|(p, i)| if let Ins::Inc(x, by) = i { Some((p, x, by)) } else { None })
            .filter(|i| i.1 == l)
            .map(|i| (i.0, i.2 as i64))
            .collect::<Vec<_>>()
    };
    // Whether a field that is read there is the same in every turn: nobody stores to it, and no other thread has to be heard.
    let stays = |read: Ins| {
        !by_statements
            && all.iter().flat_map(ins).map(|i| code[i as usize]).all(|i| match (i, read) {
                (Ins::PutField(f, ..), Ins::GetField(g, ..)) if f == g => false,
                (Ins::PutStatic(f, ..), Ins::GetStatic(g, ..)) if f == g => false,
                (Ins::Enter | Ins::Leave | Ins::StoreFence(_) | Ins::Find(_), _) => false,
                _ => is_known(i) && crate::compiler::rewrite::element(i).is_none_or(|e| e.1 == Order::Plain),
            })
    };
    let ways_back = || all.iter().filter(|p| pieces[**p].next.iter().any(|n| n.1 == first));
    all.iter().find_map(|p| {
        let piece = &pieces[*p];
        let fixed = |i: Ins| match i {
            Ins::Const(_) => true,
            Ins::Local(l) => !sets(l) && steps(l).is_empty(),
            _ => false,
        };
        // The local that is compared with what comes after it: a number that is the same in every turn.
        let against = |all: &[Ins]| {
            let mut count = 0;
            for i in all.iter().rev() {
                match *i {
                    Ins::Local(l) if count == 1 => return Some(l),
                    Ins::Do(Ty::Int, Do::Add | Do::Sub | Do::Mul) => count -= 1,
                    Ins::Length => {}
                    Ins::GetField(..) if stays(*i) => {}
                    Ins::GetStatic(..) if stays(*i) => count += 1,
                    Ins::Inc(..) if !by_statements => {}
                    i if fixed(i) => count += 1,
                    _ => return None,
                }
            }
            None
        };
        let (local, how, to) = match code[piece.from as usize..piece.to as usize] {
            [ref all @ .., Ins::IfTwo(how, to)] => (against(all)?, how, to),
            [.., Ins::Local(a), Ins::If(how, to)] => (a, how, to),
            [.., Ins::Local(a), Ins::Inc(..), Ins::If(how, to)] if !by_statements => (a, how, to),
            _ => return None,
        };
        let [(within, by)] = *steps(local) else { return None };
        let goes_on = |to: u32| piece.next.iter().any(|n| n.0 == to && all.contains(&n.1));
        // By the test that a turn passes to go on.
        let (how, on) = match (goes_on(to), goes_on(piece.to)) {
            (true, false) => (how, to),
            (false, true) => (how.opposite(), piece.to),
            _ => return None,
        };
        // With a step of 1 it is the same as the other two: C2 looks once, ahead of the loop, whether it starts on the right side.
        let how = match (how, by) {
            (If::Ne, 1) if !by_statements => If::Lt,
            (If::Ne, -1) if !by_statements => If::Gt,
            _ => how,
        };
        let is_right = by > 0 && matches!(how, If::Lt | If::Le) || by < 0 && matches!(how, If::Gt | If::Ge);
        let each = tree.turns[within] == tree.turns[first] && ways_back().all(|b| tree.is_above(within, *b));
        let ahead = *p == first && within != first;
        (!sets(local) && is_right && each).then_some(Counted { local, by, how, on, ahead })
    })
}
