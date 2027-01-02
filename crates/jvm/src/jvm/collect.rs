//! The garbage collector: one step that finds what can still be reached, clears the references to the rest and puts them
//! on a list. What comes after, queues, cleaners and finalizers, is the JDK's own code on its own threads.
//!
//! The step is that of a collector that stops the program (HotSpot's Serial): every thread has stopped, and what it stored
//! before is seen by all after. It happens only when it is asked for: by the program with `System.gc()`, by whoever
//! drives, or by a thread that finds the heap full, if that has a limit (`jvm/limits.rs`). What nobody can reach any more is
//! given back: the JVM and its memory forget it (`Jvm::gives_back`). So no thread may read an older value of a field afterwards,
//! which could lead there: a collection settles memory first, as a real one does by stopping all threads.
//!
//! What a collection may do in more than one way, whoever drives can choose before it ([`GcPlan`]): which objects it
//! leaves though nobody can reach them, as one of a part of the heap does, and which references come first. And a thread
//! can forget what a local holds that nothing will read any more, as it does in compiled code ([`DeadLocal`]).
//!
//! The classes of a program's own loader go with it, all at once: whoever has one of them, an object of one, or a frame of
//! one's method, has the loader, and that has all its classes and what is in their static fields (`Homes`).

use crate::jvm::heap::{word_of, Number, Serial};
use crate::jvm::layout::OUTSIDE;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::loaders::told;
use crate::jvm::native::files::{label, Code};
use crate::jvm::safepoints::Safepoint;
use crate::jvm::{Class, Element, First, Flavour, If, Ins, Jvm, Kind, Numbering, Object, Ref, Thread};
use crate::memory::{Memory, Order};
use crate::pieces::{Numbered, Numbers, PIECE};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, VecDeque};
use Ins::*;

/// When there are collections.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Collects {
    /// Never: `System.gc()` does nothing, and no finalizer is written down.
    Never,
    /// At `System.gc()`. The JDK's threads that look after what was cleared begin with the first.
    Asked,
    /// Also when whoever drives says so. Those threads begin before `main`, as in a real JVM.
    Always,
}

/// Where the JVM's list of cleared references begins: a word of memory that no object has. It is also the lock of the list.
pub const LIST: u64 = 8;

/// Where its list of virtual threads begins that are to be told of a free monitor: another such word.
pub(crate) const TOLD: u64 = 12;

/// On macOS: the latest that `System.nanoTime` has said, a long that all threads share.
pub(crate) const TIME: u64 = 16;

/// On Android: what the thread for the heap's own work is asked for. Under the lock of the list.
pub(crate) const ASKED: u64 = 24;

/// How the next collection is to go.
#[derive(Clone, PartialEq, Eq, Debug, Default, Serialize, Deserialize)]
pub struct GcPlan {
    /// Objects that stay, by their numbers, and with each all that it leads to: else who has that could still come by one
    /// that was let go.
    pub kept: BTreeSet<Serial>,
    /// References that are the first on the list, in this order.
    pub first: Vec<Serial>,
}

/// A reference that a collection would clear, or a finalizer that it would have run; and the object. By their numbers.
#[derive(Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Debug)]
pub struct GcAction {
    pub object: Serial,
    pub reference: Serial,
}

/// A local that holds an object, and that nothing reads any more.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub struct DeadLocal {
    /// Counted from the outermost, 0.
    pub frame: u32,
    pub method: u32,
    pub local: u32,
    pub object: Serial,
    /// What could stop the thread here for a collection, on a real JVM with this method compiled if it is HotSpot.
    pub safepoint: Option<Safepoint>,
}

const REFERENCE: &str = "java/lang/ref/Reference";
const OBJECT: &str = "Ljava/lang/Object;";
const SOFT: &str = "java/lang/ref/SoftReference";
const WEAK: &str = "java/lang/ref/WeakReference";
const PHANTOM: &str = "java/lang/ref/PhantomReference";
const FINAL_ON_ANDROID: &str = "java/lang/ref/FinalizerReference";

/// The fields of a Reference that the collector knows.
struct Fields {
    referent: u64,
    next: u64,
    discovered: u64,
    /// Where Android's collector puts the object of a reference for a finalizer.
    zombie: Option<u64>,
}

/// With whom classes go: a loader of the program's, or, of a hidden class that isn't strong, its own Class object. They are
/// numbered: first the loaders, from 1 on, then those classes. 0: the JDK's own, which stay.
struct Homes {
    /// Of each class.
    of: Vec<u32>,
    /// The object that a home stands and falls with; at 0 none.
    objects: Vec<i64>,
    /// The homes by those objects' numbers.
    by_object: BTreeMap<Number, u32>,
    /// What the JVM holds for the classes of each.
    has: Vec<Vec<(How, i64)>>,
}

impl Homes {
    fn new(jvm: &Jvm, memory: &Memory) -> Homes {
        let mut objects = vec![0];
        objects.extend(&jvm.loaders);
        let mut has = vec![vec![]; objects.len()];
        let mut of = Vec::with_capacity(jvm.classes.len());
        for c in &jvm.classes {
            // An array is where its elements are. The name says that.
            let number = c.name.rsplit_once("//").and_then(|(_, n)| n.trim_end_matches(';').parse().ok()).unwrap_or(0);
            let is_apart = c.mirror != 0 && c.file.as_ref().is_some_and(|f| f.hidden && !f.strong);
            of.push(if is_apart { objects.len() as u32 } else { number });
            if is_apart {
                objects.push(c.mirror);
                has.push(vec![(How::ItsClass, objects[number as usize])]);
            }
        }
        let mut homes = Homes { of, objects, by_object: BTreeMap::new(), has };
        for (home, object) in (1..).zip(&homes.objects[1..]) {
            homes.by_object.extend(jvm.object_number(*object).map(|n| (n, home)));
        }
        for (home, v) in jvm.held_for_classes(&homes) {
            homes.has[home as usize].push((if home == 0 { How::Jvm } else { How::ItsLoader }, v));
        }
        for (c, home) in jvm.classes.iter().zip(&homes.of) {
            for f in c.statics.iter().filter(|f| Element::of(&f.descriptor) == Element::Reference) {
                let at = c.statics_at + f.at as u64;
                homes.has[*home as usize].push((How::At(at), Element::Reference.loaded(memory.at(at, 4))));
            }
        }
        homes
    }
}

/// How something holds an object.
#[derive(Clone, Copy)]
enum How {
    /// By the reference that is there: in a static field, a field or an element.
    At(u64),
    /// By a slot of this thread's stack.
    Slot(u32, u32),
    /// By a frame of this thread, that of a method of its class.
    Runs(u32, u32),
    /// An object holds its class, a Class object its loader.
    ItsClass,
    /// A loader holds its classes, with what the JVM has for them.
    ItsLoader,
    Captured,
    /// By the methods in an exception's trace.
    Trace,
    /// By the frames of a virtual thread or another continuation that has yielded.
    Yielded,
    /// The JVM itself, for one of the JDK's own classes among others.
    Jvm,
    Script,
}

/// What has been found.
struct Found<'a> {
    jvm: &'a Jvm,
    memory: &'a Memory,
    fields: Option<Fields>,
    reference: Option<u32>,
    seen: Vec<bool>,
    /// Found, and not yet looked into, the first found first: so whoever holds an object is the nearest to a root.
    left: VecDeque<Number>,
    /// If somebody wants to know: who held each when it was found (none: it is a root), and how.
    holders: Option<BTreeMap<Number, (Option<Number>, How)>>,
    /// The one that is being looked into.
    holder: Option<Number>,
    /// The references whose object isn't followed, while these are looked for.
    references: Vec<Number>,
    looks: bool,
    /// OpenJ9: the weak and soft ones that only the object of a finalizer led to. They are cleared at once, and not queued.
    late: Vec<Number>,
    /// Soft ones aren't among them: they hold their object like any other field.
    soft_hold: bool,
    homes: Homes,
}

impl Found<'_> {
    fn has(&self, value: i64) -> bool {
        self.jvm.object_number(value).is_some_and(|n| self.seen[n.index()])
    }

    /// Finds this, if it is an object, and all that can be reached from it. A slot of a frame doesn't say whether it
    /// holds a number or a reference: a number that is the place of an object keeps that. It errs only that way.
    fn from(&mut self, value: i64) {
        self.mark(value, How::Jvm);
        self.follow_all();
    }

    fn follow_all(&mut self) {
        while let Some(n) = self.left.pop_front() {
            self.holder = Some(n);
            self.follow(n);
        }
        self.holder = None;
    }

    fn mark(&mut self, value: i64, how: How) {
        if let Some(n) = self.jvm.object_number(value).filter(|n| !self.seen[n.index()]) {
            self.seen[n.index()] = true;
            self.left.push_back(n);
            if let Some(holders) = &mut self.holders {
                holders.insert(n, (self.holder, how));
            }
        }
    }

    /// Finds whom this class goes with.
    fn mark_home(&mut self, class: u32, how: How) {
        self.mark(self.homes.objects[self.homes.of[class as usize] as usize], how);
    }

    fn mark_method(&mut self, m: u32, how: How) {
        self.mark_home(self.jvm.methods[m as usize].class, how);
    }

    /// Finds what else has to stay in memory, though a collection counts it as gone: what somebody has the address of. If nothing is
    /// `cleared`, each reference still has its object.
    fn follow_leftovers(&mut self, threads: &[(u32, &Thread)], cleared: bool) {
        for (_, t) in threads {
            t.slots.iter().for_each(|v| self.mark(*v, How::Jvm));
        }
        self.jvm.compiled.values().for_each(|c| c.sites.iter().for_each(|v| self.mark(*v, How::Jvm)));
        for m in self.jvm.compiled.keys() {
            let constants = self.jvm.methods[*m as usize].code.iter().filter_map(|i| match i {
                Const(v) => Some(*v),
                _ => None,
            });
            constants.for_each(|v| self.mark(v, How::Jvm));
        }
        self.jvm.compiled.values().flat_map(|c| c.constants()).for_each(|v| self.mark(v, How::Jvm));
        self.follow_all();
        while let Some(n) = if cleared { None } else { self.references.pop().or_else(|| self.late.pop()) } {
            self.from(self.referent(n));
        }
    }

    /// Finds what is held from outside the heap, and all that it leads to.
    fn follow_roots(&mut self, threads: &[(u32, &Thread)], held: &[i64], kept: &BTreeSet<Serial>) {
        // What the JDK's own classes have. Simple: they stay, and so do all texts that are constants.
        for (how, v) in std::mem::take(&mut self.homes.has[0]) {
            self.mark(v, how);
        }
        for at in [LIST, TOLD] {
            self.mark(self.load(at), How::Jvm);
        }
        held.iter().for_each(|v| self.mark(*v, How::Jvm));
        self.jvm.kept_for_debugger.keys().for_each(|v| self.mark(*v, How::Jvm));
        self.jvm.stub_targets().for_each(|v| self.mark(v, How::Jvm));
        self.jvm.crypto.held().for_each(|v| self.mark(v, How::Jvm));
        for (n, t) in threads {
            // OpenJ9's interpreter knows what is read again as well as its compiled code does.
            let dead: Vec<DeadLocal> = match self.jvm.flavour {
                Flavour::HotSpot | Flavour::Art => t.left_behind(self.jvm),
                Flavour::OpenJ9 => t.idle(self.jvm).into_iter().filter(|i| i.safepoint.is_some()).collect(),
            };
            let dead: BTreeSet<u32> = dead.iter().map(|i| t.frames[i.frame as usize].base + i.local).collect();
            for (i, v) in (0..).zip(t.slots.iter()).filter(|s| !dead.contains(&s.0)) {
                self.mark(*v, How::Slot(*n, i));
            }
            t.values().for_each(|v| self.mark(v, How::Jvm));
            // A new String and its array, where neither has its bytes yet: the one doesn't lead to the other.
            if let Some(First::Fill { at, bytes, .. }) = &t.first {
                let (mut next, end) = (*at, *at + bytes.len() as i64);
                while let Some(o) = self.jvm.object_number(next).filter(|_| next < end).map(|n| self.jvm.object_of(n)) {
                    self.mark(next, How::Jvm);
                    next += 8 * o.words as i64;
                }
            }
            t.frames.iter().for_each(|f| self.mark_method(f.method, How::Runs(*n, f.method)));
        }
        let kept = kept.iter().filter_map(|n| self.jvm.place_of_object(*n));
        kept.for_each(|at| self.mark(at, How::Script));
        self.follow_all();
    }

    fn load(&self, at: u64) -> i64 {
        Element::Reference.loaded(self.memory.at(at, 4))
    }

    fn fields(&mut self, class: &Class, at: u64, except: Option<u64>) {
        for f in class.fields.iter().filter(|f| Element::of(&f.descriptor) == Element::Reference) {
            if Some(f.at as u64) != except {
                self.mark(self.load(at + f.at as u64), How::At(at + f.at as u64));
            }
        }
    }

    fn follow(&mut self, n: Number) {
        let jvm = self.jvm;
        let o = jvm.object_of(n);
        let class = &jvm.classes[o.class as usize];
        self.mark_home(o.class, How::ItsClass);
        if let Some(home) = self.homes.by_object.get(&n) {
            for (how, v) in std::mem::take(&mut self.homes.has[*home as usize]) {
                self.mark(v, how);
            }
        }
        if let Some(trace) = jvm.traces.get(&(o.at as i64)).filter(|_| jvm.flavour.traces_hold_classes) {
            trace.iter().for_each(|(m, _)| self.mark_method(*m, How::Trace));
        }
        match &o.kind {
            Kind::Instance => {
                let mut except = None;
                let is = |c: Option<u32>| c.is_some_and(|c| class.all.contains(&c));
                let holds = self.soft_hold && is(jvm.class_names.get("java/lang/ref/SoftReference").copied());
                if let (Some(f), true) = (&self.fields, is(self.reference)) {
                    // One that has been dealt with holds its object like any other field.
                    let is_new = self.load(o.at + f.next) == 0 && self.load(o.at + f.referent) != 0;
                    let among = |name: &str| is(jvm.class_names.get(name).copied());
                    let list = match (self.looks, jvm.flavour) {
                        (true, _) => (!holds).then_some(&mut self.references),
                        (false, Flavour::HotSpot) => None,
                        _ if among("java/lang/ref/FinalReference") => None,
                        _ if among("java/lang/ref/PhantomReference") => Some(&mut self.references),
                        _ => Some(&mut self.late),
                    };
                    if let Some(list) = list.filter(|_| is_new) {
                        except = Some(f.referent);
                        list.push(n);
                    }
                }
                self.fields(class, o.at, except);
                // What the JVM keeps for this object, and nobody can get at without it.
                if let Some(f) = jvm.frozen.get(&(o.at as i64)) {
                    f.values().for_each(|v| self.mark(v, How::Yielded));
                    f.methods().for_each(|m| self.mark_method(m, How::Yielded));
                }
            }
            Kind::Array(count) if class.each == Element::Reference => {
                let first = o.at + jvm.first(Element::Reference);
                (0..*count as u64).for_each(|i| self.mark(self.load(first + 4 * i), How::At(first + 4 * i)));
            }
            Kind::Lambda(values) => values.iter().for_each(|v| self.mark(*v, How::Captured)),
            // The fields of a Class object.
            Kind::Mirror(c) => {
                self.mark_home(*c, How::ItsClass);
                self.fields(class, o.at, None)
            }
            Kind::Array(_) | Kind::Statics | Kind::Raw | Kind::Bytes(_) => {}
        }
    }

    /// Those of the references that are of this class and whose object wasn't found.
    fn lost(&self, class: &str) -> Vec<Number> {
        let (Some(c), Some(f)) = (self.jvm.class_names.get(class), &self.fields) else { return vec![] };
        let is = |n: &&Number| {
            let o = self.jvm.object_of(**n);
            self.jvm.classes[o.class as usize].all.contains(c) && !self.has(self.load(o.at + f.referent))
        };
        self.references.iter().filter(is).copied().collect()
    }

    /// The classes whose home wasn't found.
    fn unloaded(&self) -> BTreeSet<u32> {
        let homes = &self.homes;
        let is_gone = |c: &u32| {
            let home = homes.of[*c as usize] as usize;
            home > 0 && !self.has(homes.objects[home])
        };
        (0..self.jvm.classes.len() as u32).filter(is_gone).collect()
    }

    fn referent(&self, n: Number) -> i64 {
        self.fields.as_ref().map_or(0, |f| self.load(self.jvm.object_of(n).at + f.referent))
    }
}

/// Whether nothing is at this address any more, where something was. What the JVM has at the lowest is no object.
fn was_let_go(owners: &Numbers, at: i64) -> bool {
    let word = word_of(at);
    at > TIME as i64 + 7 && word < owners.len() && owners.get(word) == 0
}

/// What a collection finds.
pub struct Collection {
    /// What it stores: where, and what, each a reference.
    pub stores: Vec<(u64, i64)>,
    /// On Android: one of the ring of those that were cleared, or null. On the others they are at [`LIST`].
    pub ring: i64,
    /// How many bytes the objects have that stay.
    pub used: u64,
    /// In the order of the list.
    pub goes: Vec<GcAction>,
    /// The classes that go or have gone before.
    pub unloaded: BTreeSet<u32>,
    /// By number: what memory still has to have. That is more than what is found, by what nobody will read, or nobody could tell
    /// from what will be read: a local that is dead, a constant in compiled code.
    pub stays: Vec<bool>,
}

impl Jvm {
    /// The number of the object that begins there.
    pub fn object_number(&self, value: i64) -> Option<Number> {
        let n = self.owners.get(usize::try_from(value).ok()? / 8).checked_sub(1)?;
        self.objects.get(n as usize).filter(|o| o.at == value as u64).map(|_| Number(n))
    }

    /// Which object a value is a reference to, if to any.
    pub fn object_serial(&self, value: i64) -> Option<Serial> {
        self.object_number(value).map(|n| self.serial_of(n))
    }

    /// One that is there, by its number.
    fn object_of(&self, n: Number) -> &Object {
        self.objects.get(n.index()).expect("what has a reference is there")
    }

    /// Where an object is: what a reference to it is.
    pub fn place_of_object(&self, object: Serial) -> Option<i64> {
        self.by_serial(object).map(|at| at as i64)
    }

    /// An object's class.
    pub fn class_of_object(&self, object: Serial) -> Option<&str> {
        let n = self.number_by_serial(object)?;
        self.objects.get(n.index()).map(|o| &*self.classes[o.class as usize].name)
    }

    fn found<'a>(&'a self, memory: &'a Memory, soft: bool) -> Found<'a> {
        let reference = self.class_names.get(REFERENCE).copied();
        let fields = reference.map(|r| {
            let at = |name: &str| {
                let f = self.classes[r as usize].fields.iter().find(|f| f.name == name);
                f.expect("each class library's Reference has it").at as u64
            };
            // Android's has one field for both.
            let (next, discovered) =
                if self.choices.reads_dex { ("pendingNext", "pendingNext") } else { ("next", "discovered") };
            let finalizer = self.class_names.get(FINAL_ON_ANDROID).map(|c| &self.classes[*c as usize]);
            let zombie = finalizer.and_then(|c| c.fields.iter().find(|f| f.name == "zombie"));
            let zombie = zombie.filter(|_| self.choices.reads_dex).map(|f| f.at as u64);
            Fields { referent: at("referent"), next: at(next), discovered: at(discovered), zombie }
        });
        Found {
            jvm: self,
            memory,
            fields,
            reference,
            seen: vec![false; self.objects.len()],
            left: VecDeque::new(),
            holders: None,
            holder: None,
            references: vec![],
            looks: true,
            late: vec![],
            soft_hold: !soft,
            homes: Homes::new(self, memory),
        }
    }

    /// What keeps this object from being collected: the shortest way to it from outside the heap, a line for each holder,
    /// with its own name last. Empty: nothing does.
    pub fn root_path(&self, object: Number, threads: &[(u32, &Thread)], held: &[i64], memory: &Memory) -> Vec<String> {
        let mut found = self.found(memory, false);
        found.holders = Some(BTreeMap::new());
        found.follow_roots(threads, held, &BTreeSet::new());
        let holders = found.holders.expect("just now");
        let mut out = vec![];
        let mut next = holders.contains_key(&object).then_some(object);
        out.extend(next.map(|n| self.object_shown(n)));
        while let Some((holder, how)) = next.and_then(|n| holders.get(&n)) {
            out.push(self.holder_shown(*holder, *how, threads));
            next = *holder;
        }
        out.reverse();
        out
    }

    /// Of a Class object: which class.
    fn object_shown(&self, n: Number) -> String {
        let o = self.object_of(n);
        match o.kind {
            Kind::Mirror(c) => format!("class {}", told(&self.classes[c as usize].name)),
            _ => self.place(o.at).unwrap_or_default(),
        }
    }

    fn holder_shown(&self, holder: Option<Number>, how: How, threads: &[(u32, &Thread)]) -> String {
        let thread = |n: u32| threads.iter().find(|t| t.0 == n).map(|t| t.1);
        let class_of = |m: u32| told(self.methods[m as usize].name.split('(').next().unwrap_or_default());
        let it = holder.map(|n| self.object_shown(n)).unwrap_or_default();
        match how {
            How::At(at) => self.place(at).unwrap_or(it),
            How::Slot(t, slot) => {
                let frame = thread(t).and_then(|t| t.frames.iter().rev().find(|f| f.base <= slot));
                let Some(f) = frame else { return format!("thread {t}: a value on its stack") };
                let (m, i) = (&self.methods[f.method as usize], slot - f.base);
                let what = if i < m.locals { format!("local {i}") } else { "a value on its stack".into() };
                format!("thread {t}: {what} of {}", class_of(f.method))
            }
            How::Runs(t, m) => format!("thread {t}: runs {}", class_of(m)),
            How::ItsClass => format!("{it}: its class"),
            How::ItsLoader => format!("{it}: a class of this loader"),
            How::Captured => format!("{it}: captured"),
            How::Trace => format!("{it}: a class in its stack trace"),
            How::Yielded => format!("{it}: the stack of a virtual thread"),
            How::Jvm => "the JVM".into(),
            How::Script => "kept by the script".into(),
        }
    }

    /// For each object, whether a thread can still come to it: also by a weak or a phantom reference.
    pub fn reachable(&self, threads: &[(u32, &Thread)], held: &[i64], memory: &Memory) -> Vec<bool> {
        let mut found = Found { fields: None, reference: None, ..self.found(memory, false) };
        found.follow_roots(threads, held, &BTreeSet::new());
        found.seen
    }

    /// For each object, whether a thread can still come to it without a weak or a phantom reference: a collection doesn't take it.
    pub fn strongly_reachable(&self, threads: &[(u32, &Thread)], held: &[i64], memory: &Memory) -> Vec<bool> {
        let mut found = self.found(memory, false);
        found.follow_roots(threads, held, &BTreeSet::new());
        found.seen
    }

    /// What a collection does, and changes nothing. These threads aren't gone. With `soft` the soft
    /// references go too; without, they all keep what they refer to. `held` are objects that the JVM holds besides.
    pub fn determine(
        &self,
        threads: &[(u32, &Thread)],
        held: &[i64],
        memory: &Memory,
        soft: bool,
        wishes: &GcPlan,
    ) -> Collection {
        let mut found = self.found(memory, soft);
        found.follow_roots(threads, held, &wishes.kept);
        if self.flavour == Flavour::Art {
            return self.determine_on_android(found, threads, wishes);
        }

        // From here on a reference that is only now found holds what it refers to in HotSpot.
        found.looks = false;
        let mut cleared = found.lost("java/lang/ref/SoftReference");
        cleared.extend(found.lost("java/lang/ref/WeakReference"));
        let finals = found.lost("java/lang/ref/FinalReference");
        finals.iter().for_each(|n| found.from(found.referent(*n)));
        cleared.extend(found.lost("java/lang/ref/PhantomReference"));

        let all = self.objects.range(0, self.objects.len());
        let stays = all.filter(|(n, o)| found.seen[*n] && o.kind.is_in_heap());
        let used = stays.map(|(_, o)| 8 * o.words as u64).sum();
        let Some(f) = found.fields.as_ref().filter(|_| self.collects != Collects::Never) else {
            found.follow_leftovers(threads, false);
            return Collection {
                stores: vec![],
                used,
                goes: vec![],
                ring: 0,
                unloaded: BTreeSet::new(),
                stays: found.seen,
            };
        };
        let at = |n: Number| self.object_of(n).at;
        let mut stores: Vec<_> = cleared.iter().chain(&found.late).map(|n| (at(*n) + f.referent, 0)).collect();
        // One for a finalizer keeps its object, and its next is itself: it has been dealt with.
        stores.extend(finals.iter().map(|n| (at(*n) + f.next, at(*n) as i64)));
        let mut all = [cleared, finals].concat();
        self.orders(&mut all, wishes);
        let mut first = found.load(LIST);
        for n in all.iter().rev() {
            stores.push((at(*n) + f.discovered, first));
            first = at(*n) as i64;
        }
        if !all.is_empty() {
            stores.push((LIST, first));
        }
        let object = |n: Number| self.object_serial(found.referent(n));
        let action = |n: &Number| Some(GcAction { object: object(*n)?, reference: self.serial_of(*n) });
        let goes = all.iter().filter_map(action).collect();
        let unloaded = found.unloaded();
        found.follow_leftovers(threads, true);
        Collection { stores, ring: 0, used, goes, unloaded, stays: found.seen }
    }

    /// The order on the list isn't promised: that in which they were made, or another by the seed.
    fn orders(&self, references: &mut [Number], wishes: &GcPlan) {
        references.sort_by_key(|n| {
            let made = self.serial_of(*n);
            let wished = wishes.first.iter().position(|f| *f == made).unwrap_or(usize::MAX);
            let usual = match self.flavour {
                // Android puts each that it finds before the others, and finds older ones first.
                Flavour::Art => u64::MAX - made.0,
                Flavour::HotSpot | Flavour::OpenJ9 => made.0,
            };
            (wished, if self.salt == 0 { usual } else { crate::random::mixed(self.salt, made.0) })
        });
    }

    /// Android's collector goes on looking for references while it follows the objects that finalizers still need. Those that it
    /// finds only then are cleared and told of like any other, the soft ones too.
    fn determine_on_android(&self, mut found: Found, threads: &[(u32, &Thread)], wishes: &GcPlan) -> Collection {
        let is_off = self.collects == Collects::Never;
        found.looks = !is_off;
        found.soft_hold = false;
        let mut cleared: BTreeSet<Number> = [SOFT, WEAK].iter().flat_map(|c| found.lost(c)).collect();
        let finals = found.lost(FINAL_ON_ANDROID);
        // All of these first: one that leads to another doesn't keep that from its finalizer.
        finals.iter().for_each(|n| found.mark(found.referent(*n), How::Jvm));
        found.follow_all();
        cleared.extend([SOFT, WEAK, PHANTOM].iter().flat_map(|c| found.lost(c)));

        let all = self.objects.range(0, self.objects.len());
        let stays = all.filter(|(n, o)| found.seen[*n] && o.kind.is_in_heap());
        let used = stays.map(|(_, o)| 8 * o.words as u64).sum();
        let Some(f) = found.fields.as_ref().filter(|_| !is_off) else {
            found.follow_leftovers(threads, false);
            return Collection {
                stores: vec![],
                ring: 0,
                used,
                goes: vec![],
                unloaded: BTreeSet::new(),
                stays: found.seen,
            };
        };
        let at = |n: Number| self.object_of(n).at;
        let mut stores = vec![];
        for n in &finals {
            stores.extend(f.zombie.map(|zombie| (at(*n) + zombie, found.referent(*n))));
        }
        let mut all: Vec<Number> = cleared.into_iter().chain(finals).collect();
        self.orders(&mut all, wishes);
        for (i, n) in all.iter().enumerate() {
            stores.push((at(*n) + f.referent, 0));
            stores.push((at(*n) + f.next, at(all[(i + 1) % all.len()]) as i64));
        }
        let ring = all.first().map_or(0, |n| at(*n) as i64);
        let object = |n: Number| self.object_serial(found.referent(n));
        let action = |n: &Number| Some(GcAction { object: object(*n)?, reference: self.serial_of(*n) });
        let goes = all.iter().filter_map(action).collect();
        let unloaded = found.unloaded();
        found.follow_leftovers(threads, true);
        Collection { stores, ring, used, goes, unloaded, stays: found.seen }
    }

    /// Two such rings as one, the first's before the second's: what has to be stored for it. `load` gives a reference in memory.
    pub fn joins_rings(&self, one: i64, other: i64, load: impl Fn(u64) -> i64) -> (i64, Vec<(u64, i64)>) {
        if one == 0 || other == 0 {
            return (one | other, vec![]);
        }
        let class = self.class_names.get(REFERENCE).map(|c| &self.classes[*c as usize]);
        let next = class.and_then(|c| c.fields.iter().find(|f| f.name == "pendingNext"));
        let next = next.expect("Android's Reference has it").at as u64;
        let last = |ring: i64| {
            let mut last = ring;
            while load(last as u64 + next) != ring {
                last = load(last as u64 + next);
            }
            last as u64 + next
        };
        (one, vec![(last(one), other), (last(other), one)])
    }

    /// Forgets what doesn't stay. What the JVM keeps by the address of such an object goes with it. Class objects stay, as their
    /// classes do, and so does what isn't in the heap. Gives the parts of memory that nothing is in any more, in whole pages.
    pub fn gives_back(&mut self, stays: &[bool]) -> Vec<(u64, u64)> {
        // Blocks outside the heap that were freed are known until their addresses are needed.
        let again = self.addresses.are_used_again && !self.reuses_native();
        // Of those, the older ones go before that: a program frees them for as long as it runs.
        let old = self.old_freed_blocks();
        let goes = |n: usize, o: &Object| match o.kind {
            Kind::Instance | Kind::Array(_) | Kind::Lambda(_) => !stays[n],
            Kind::Bytes(n) => n == 0 && (again || old.contains(&(o.at + OUTSIDE as u64))),
            _ => false,
        };
        let gone: Vec<(usize, usize)> = self
            .objects
            .range(0, stays.len())
            .filter(|(n, o)| goes(*n, o))
            .map(|(_, o)| (word_of(o.at as i64), o.words as usize))
            .collect();
        if gone.is_empty() && !self.addresses.are_used_again {
            return vec![];
        }
        for (at, words) in &gone {
            self.owners.set(*at, at + words, 0);
        }
        self.objects.retain(|n, o| n >= stays.len() || !goes(n, o));
        self.packs();
        // Those of its loaders that went, with all their classes.
        let loaders: Vec<i64> = self.loaders.iter().map(|l| if self.was_collected(*l) { 0 } else { *l }).collect();
        self.loaders = loaders;
        for i in 0..self.opened.len() {
            if self.was_collected(self.opened[i].loader) {
                self.opened[i].loader = 0;
            }
        }
        let owners = &self.owners;
        let is_there = |at: &i64| !was_let_go(owners, *at);
        self.frozen.retain(|at, _| is_there(at));
        self.walks.retain(|at, _| is_there(at));
        self.traces.retain(|at, _| is_there(at));
        self.reports.retain(|at, _| is_there(at));
        self.waits.retain(|at, _| is_there(at));
        self.threads.retain(|at| is_there(&at));
        self.kept_bytes.retain(|at, _| is_there(at));
        self.hidden_tops.retain(is_there);
        self.unregistered_files.retain(is_there);
        if self.interned_by_call.iter().any(|at| !is_there(at)) {
            let by_call = &mut self.interned_by_call;
            self.interned.retain(|_, at| is_there(at) || !by_call.contains(at));
            by_call.retain(is_there);
        }
        // So that a long run keeps no list of what its heap had long ago.
        self.owners.joins(0);
        // The first page has words of the JVM's own.
        let pages: Vec<(usize, usize)> = self.owners.pieces_of(0).filter(|(_, to)| *to > PIECE).collect();
        let pages = pages.into_iter().map(|(from, to)| (from.max(PIECE), to));
        if self.addresses.are_used_again {
            self.forgets_freed_blocks();
            self.addresses.are_free(pages.clone());
        }
        pages.map(|(from, to)| (8 * from as u64, 8 * to as u64)).collect()
    }

    /// Moves the objects to the front of their list, in their order, when most of it is of objects that have gone: so that
    /// neither the list nor what a collection needs for each place in it grows with all that a long run ever made. An
    /// object is still the one it was: see [`Serial`].
    fn packs(&mut self) {
        let stay = self.objects.iter().count();
        if self.objects.len() <= 2 * stay + self.numbering.floor as usize {
            return;
        }
        let next = self.next_serial();
        let mut packed = Numbered::default();
        let mut numbering = Numbering { runs: vec![], ..self.numbering.clone() };
        for (old, o) in self.objects.range(0, self.objects.len()) {
            let new = packed.len() as u32;
            numbering.has(new, self.numbering.serial_of(Number(old as u32)));
            let at = word_of(o.at as i64);
            // Its words, unless they aren't its own any more.
            if self.owners.get(at) == old as u32 + 1 {
                self.owners.set(at, at + o.words as usize, new + 1);
            }
            packed.push(o.clone());
        }
        numbering.has(packed.len() as u32, next);
        (self.objects, self.numbering) = (packed, numbering);
    }

    /// Whether there was an object that a collection has let go of.
    pub fn was_collected(&self, at: i64) -> bool {
        was_let_go(&self.owners, at)
    }

    /// What the JVM itself holds, each with the home that it is held for.
    fn held_for_classes(&self, homes: &Homes) -> Vec<(u32, i64)> {
        let home = |c: u32| homes.of[c as usize];
        let interned = self.interned.values().filter(|v| !self.interned_by_call.contains(v));
        let all = interned.chain(self.last_errors.values()).chain(self.reports.values().flatten());
        let mut out: Vec<_> = all.map(|v| (0, *v)).collect();
        // What the program has set: a number that is no address marks nothing.
        out.extend(self.settings.values().map(|v| (0, *v)));
        out.extend(self.finalizing.objects().map(|v| (0, v)));
        out.extend(self.expat.buffers().map(|v| (0, v)));
        out.push((0, self.class_paths_domain));
        out.extend(self.resolved.iter().map(|(k, v)| (home((k >> 16) as u32), *v)));
        out.extend(self.unresolved.iter().map(|((c, _), v)| (home(*c), v.0)));
        out.extend([&self.failures, &self.domains, &self.signers].into_iter().flatten().map(|(c, v)| (home(*c), *v)));
        for (module, loader) in self.modules.objects() {
            let at = homes.objects.iter().skip(1).position(|o| *o == loader && loader != 0);
            out.extend([(at.map_or(0, |at| at as u32 + 1), module), (0, if at.is_some() { 0 } else { loader })]);
        }
        for (site, (m, with)) in &self.linked {
            let of = match &self.refs[*site as usize] {
                Ref::Site { class, .. } | Ref::Constant { class, .. } | Ref::Lambda { site: (class, _), .. } => {
                    home(*class)
                }
                // Its types say which loader sees them.
                Ref::Method { name, .. } => crate::jvm::loaders::loader_in(name),
                _ => 0,
            };
            let made = homes.objects[home(self.methods[*m as usize].class) as usize];
            out.extend([(of, *with), (of, made)]);
        }
        // A lambda that captures nothing is made once, for the instruction.
        let is = |o: &&Object| matches!(&o.kind, Kind::Lambda(v) if v.is_empty());
        out.extend(self.objects.iter().filter(is).map(|o| (home(o.class), o.at as i64)));
        // What a loader has found elsewhere stays with it.
        for (name, c) in self.class_names.iter() {
            let by = crate::jvm::loaders::loader_in(name);
            if by != 0 && by != home(*c) {
                out.push((by, homes.objects[home(*c) as usize]));
            }
        }
        for (c, k) in (0..).zip(self.classes.iter()) {
            out.push((home(c), k.mirror));
        }
        out
    }

    /// A real JVM starts its threads for references and finalizers before the program. Here they start with the first
    /// collection that is asked for, or before there can be a security manager, which would be asked about them.
    pub(crate) fn collectors_threads(&mut self) -> Ins {
        let name = "the start of the collector's threads";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let mut code = Code::new(&[CollectorBegins, If(self::If::Ne, label(0)), Return]);
        code.mark(0);
        if self.flavour == Flavour::Art {
            let starts = self.refer(call(STATICALLY, "java/lang/Daemons", "start()V"));
            code.add(&[starts, Return]);
        } else if self.has_semerus_library() {
            let starts = self.starts_finalizer();
            code.add(&[starts, Return]);
        } else if !self.version.starts_reference_threads {
            let [of, by] = [REFERENCE, "java/lang/ref/Finalizer"].map(|c| self.refer(Ref::Mirror(c.into())));
            code.add(&[of, InitClass, by, InitClass, Return]);
        } else {
            let group = self.refer(call(VIRTUAL, "java/lang/Thread", "getThreadGroup()Ljava/lang/ThreadGroup;"));
            // The field, as the method would ask a SecurityManager.
            let above = self.get("java/lang/ThreadGroup", "parent", "Ljava/lang/ThreadGroup;");
            let handler = "startReferenceHandlerThread(Ljava/lang/ThreadGroup;)V";
            let handler = self.refer(call(STATICALLY, REFERENCE, handler));
            let finalizer = "startFinalizerThread(Ljava/lang/ThreadGroup;)V";
            let finalizer = self.refer(call(STATICALLY, "java/lang/ref/Finalizer", finalizer));
            code.add(&[CurrentCarrier, group]).mark(1).add(&[SetLocal(0), Local(0), above, Dup(1, 0)]);
            code.add(&[If(self::If::Ne, label(1)), Pop(1), Local(0), handler, Local(0), finalizer, Return]);
        }
        Call(self.made(name, 0, 1, code.end()))
    }

    /// Has the JDK's cleaner close the files that are open now, each once nobody can come to it: `FileCleanable.register` for
    /// those that it was left out for.
    fn registers_files(&mut self) -> Ins {
        let name = "the registration of files with the JDK's cleaner";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        const FILE: &str = "java/io/FileDescriptor";
        const CLEANABLE: &str = "java/io/FileCleanable";
        let [fd, handle] = [self.get(FILE, "fd", "I"), self.get(FILE, "handle", "J")];
        let cleaner = call(STATICALLY, "jdk/internal/ref/CleanerFactory", "cleaner()Ljava/lang/ref/Cleaner;");
        let init = call(SPECIAL, CLEANABLE, "<init>(Ljava/io/FileDescriptor;Ljava/lang/ref/Cleaner;IJ)V");
        let register = call(VIRTUAL, FILE, "registerCleanup(Ljdk/internal/ref/PhantomCleanable;)V");
        let [cleaner, init, register] = [cleaner, init, register].map(|m| self.refer(m));
        let make = self.refer(Ref::New(CLEANABLE.into()));
        let mut code = Code::new(&[]);
        code.mark(0).add(&[NotedFile, SetLocal(0), Local(0), If(self::If::Ne, label(1)), Return]);
        code.mark(1).add(&[Local(0), fd, Const(-1), IfTwo(self::If::Eq, label(0))]);
        code.add(&[Local(0), make, Dup(1, 0), Local(0), cleaner, Local(0), fd, Local(0), handle, init, register]);
        code.add(&[Goto(label(0))]);
        Call(self.made(name, 0, 1, code.end()))
    }

    pub(crate) fn collector_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let list = |store: bool| {
            if store {
                PutStatic(LIST, Order::Plain, Element::Reference)
            } else {
                GetStatic(LIST, Order::Plain, Element::Reference)
            }
        };
        let when = self.collects;
        Some(match (class, method) {
            ("java/lang/Runtime", "gc()V") if self.ignores_requests() => vec![Return],
            ("java/lang/Runtime", "gc()V") => match when {
                Collects::Never => vec![Return],
                Collects::Always if self.has_semerus_library() => vec![Collect, self.runs_finalizers(), Return],
                Collects::Always => vec![Collect, Return],
                Collects::Asked if self.has_semerus_library() => {
                    vec![self.collectors_threads(), self.registers_files(), Collect, self.runs_finalizers(), Return]
                }
                Collects::Asked => vec![self.collectors_threads(), self.registers_files(), Collect, Return],
            },
            // The first phase of the start would start those threads.
            ("java/lang/ref/Reference$1", "startThreads()V") if when != Collects::Always => vec![Return],
            // With the first one the JDK starts its cleaner's thread. Here it comes to know of them before a collection.
            ("java/io/FileCleanable", "register(Ljava/io/FileDescriptor;)V") if when != Collects::Always => {
                match when {
                    Collects::Never => vec![Return],
                    _ => Code::new(&[Local(0), If(self::If::Eq, label(0)), Local(0), NoteFile])
                        .mark(0)
                        .add(&[Return])
                        .end(),
                }
            }
            ("java/lang/ref/Finalizer", "isFinalizationEnabled()Z") => {
                vec![Const((when != Collects::Never && self.choices.finalization) as i64), ReturnValue]
            }
            ("java/lang/ref/Finalizer", "reportComplete(Ljava/lang/Object;)V") => vec![Return],
            ("java/lang/Object", "<init>()V") if when != Collects::Never && self.has_semerus_library() => {
                [&[UnlessFinalized][..], &self.keeps_finalizer(), &[Return]].concat()
            }
            ("java/lang/Object", "<init>()V") if when != Collects::Never => {
                let register = match self.flavour {
                    // Simple: it does this where it makes the object, ahead of the constructor.
                    Flavour::Art => call(STATICALLY, "java/lang/ref/FinalizerReference", "add(Ljava/lang/Object;)V"),
                    Flavour::HotSpot | Flavour::OpenJ9 => {
                        call(STATICALLY, "java/lang/ref/Finalizer", "register(Ljava/lang/Object;)V")
                    }
                };
                vec![UnlessFinalized, Local(0), self.refer(register), Return]
            }

            (REFERENCE, "getAndClearReferencePendingList()Ljava/lang/ref/Reference;") => {
                vec![ListLock(true), list(false), Const(0), list(true), ListLock(false), ReturnValue]
            }
            (REFERENCE, "hasReferencePendingList()Z") => {
                let mut code = Code::new(&[ListLock(true), list(false), ListLock(false)]);
                code.add(&[If(self::If::Eq, label(0)), Const(1), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            (REFERENCE, "waitForReferencePendingList()V") => {
                let at = Const(LIST as i64);
                let mut code = Code::new(&[ListLock(true)]);
                code.mark(0).add(&[list(false), If(self::If::Ne, label(1)), at, Wait(false), at]);
                code.add(&[Const(0), Const(0), Woken(false), Pop(1), at, Again, Goto(label(0))]);
                code.mark(1).add(&[ListLock(false), Return]).end()
            }
            (REFERENCE | "java/lang/ref/PhantomReference", "clear0()V") => {
                vec![Local(0), Const(0), self.put(REFERENCE, "referent", OBJECT), Return]
            }
            (REFERENCE, "get0()Ljava/lang/Object;") => {
                vec![Local(0), self.get(REFERENCE, "referent", OBJECT), ReturnValue]
            }
            (REFERENCE | "java/lang/ref/PhantomReference", "refersTo0(Ljava/lang/Object;)Z") => {
                let mut code = Code::new(&[Local(0), self.get(REFERENCE, "referent", OBJECT), Local(1)]);
                code.add(&[IfTwo(self::If::Ne, label(0)), Const(1), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            _ => return None,
        })
    }
}

impl Jvm {
    /// Whether the local is one that C1 added to the method's own.
    fn is_extra(&self, i: &DeadLocal) -> bool {
        let quick = self.compiled.get(&i.method).filter(|c| c.is_quick);
        quick.is_some_and(|c| i.local >= self.methods[c.of as usize].locals)
    }
}

/// The name of the method by which a debugger or a script has a thread call something.
pub const DEBUGGERS_CALL: &str = "debugger call";

impl Thread {
    /// Whether a debugger or a script has it call something now.
    pub fn is_in_a_debuggers_call(&self, jvm: &Jvm) -> bool {
        self.frames.iter().any(|f| *jvm.methods[f.method as usize].name == *DEBUGGERS_CALL)
    }

    /// The locals that hold an object and that nothing reads any more.
    pub fn idle(&self, jvm: &Jvm) -> Vec<DeadLocal> {
        self.unread(jvm).into_iter().filter(|i| !jvm.is_extra(i)).collect()
    }

    /// What C1's code has left where the locals of a method that it took in were. Its frame would be gone by now.
    fn left_behind(&self, jvm: &Jvm) -> Vec<DeadLocal> {
        if !self.frames.iter().any(|f| jvm.compiled.get(&f.method).is_some_and(|c| c.is_quick)) {
            return vec![];
        }
        self.unread(jvm).into_iter().filter(|i| jvm.is_extra(i)).collect()
    }

    fn unread(&self, jvm: &Jvm) -> Vec<DeadLocal> {
        let mut out = vec![];
        // A method that calls itself is looked at once.
        let mut known = std::collections::HashMap::new();
        for (i, f) in self.frames.iter().enumerate() {
            let m = &jvm.methods[f.method as usize];
            // Of the JVM's own code nobody knows what it reads.
            if m.member.is_none() || m.bytecode.is_empty() || f.again || f.enters {
                continue;
            }
            let live = known.entry(f.method).or_insert_with(|| {
                let also = jvm.compiled.get(&f.method).map(|c| c.read_by_exits(&m.code)).unwrap_or_default();
                crate::jvm::compiled::live_with(jvm, f.method, &also)
            });
            // Within a call: what is read after it, or by a handler.
            let from = if i + 1 < self.frames.len() { f.at.saturating_sub(1) } else { f.at };
            let mut safepoint = None;
            let is_read = |l: usize| (from..=f.at).any(|at| live.get(at as usize).is_some_and(|live| live[l]));
            for l in (0..m.locals as usize).filter(|l| !is_read(*l)) {
                let at = f.base as usize + l;
                if let Some(object) = (at < self.slots.len()).then(|| jvm.object_serial(self.slots[at])).flatten() {
                    let safepoint = *safepoint.get_or_insert_with(|| jvm.safepoint(self, i));
                    out.push(DeadLocal { frame: i as u32, method: f.method, local: l as u32, object, safepoint });
                }
            }
        }
        out
    }

    /// Those of them that a real JVM could collect here, as far as this thread goes: none of its frames still needs them.
    pub fn collectible_locals(&self, jvm: &Jvm) -> Vec<DeadLocal> {
        let idle = self.idle(jvm);
        let place = |i: &DeadLocal| (self.frames[i.frame as usize].base + i.local) as usize;
        let left = self.left_behind(jvm);
        let dead: BTreeSet<usize> = idle.iter().filter(|i| i.safepoint.is_some()).chain(&left).map(place).collect();
        let is_held = |object: Serial| {
            let at = jvm.place_of_object(object);
            (0..).zip(self.slots.iter()).any(|(i, v)| Some(*v) == at && !dead.contains(&i))
        };
        idle.into_iter().filter(|i| i.safepoint.is_some() && !is_held(i.object)).collect()
    }

    pub fn forgets(&mut self, jvm: &Jvm, frame: u32, local: u32) -> bool {
        let is = self.idle(jvm).iter().any(|i| (i.frame, i.local) == (frame, local));
        if is {
            self.slots.set(self.frames[frame as usize].base as usize + local as usize, 0);
        }
        is
    }

    /// What it holds beside the slots of its stack.
    fn values(&self) -> impl Iterator<Item = i64> + '_ {
        let first = match &self.first {
            Some(First::Unwind(e)) => *e,
            Some(First::Fill { at, .. }) => *at,
            Some(First::TellOfWide { flag, .. }) => *flag,
            Some(First::Halves(h)) => h.base,
            Some(First::Vector(v)) => v.array,
            _ => 0,
        };
        let second = match &self.first {
            Some(First::Vector(v)) => v.then.map_or(0, |t| t.0),
            _ => 0,
        };
        let own = [self.object, self.current, self.scoped, self.stops, first, second];
        let entries = self.entries.iter().flat_map(|e| [e.continuation, e.scope]);
        let monitors = self.frames.iter().map(|f| f.monitor).chain(self.locked.iter().map(|l| l.1));
        own.into_iter().chain(entries).chain(monitors)
    }
}
