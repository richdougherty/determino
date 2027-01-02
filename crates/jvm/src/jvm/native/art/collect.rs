//! What comes after a collection on Android. Its collector makes a ring of the references that it cleared, and the thread that had
//! it done hands the ring to `ReferenceQueue.add`. From there on the library's own threads go on, which `Daemons` starts. One of
//! them, for the heap's own work, waits here: it does the collections that the program only asks for, and hands on what those of
//! whoever drives have cleared.

use crate::jvm::collect::{ASKED, LIST};
use crate::jvm::link::{call, STATICALLY};
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Collects, Element, If, Ins, Jvm};
use crate::memory::Order;
use Ins::*;

const QUEUE: &str = "java/lang/ref/ReferenceQueue";

/// What the word at [`ASKED`] says.
const NOTHING: i64 = 0;
const WANTED: i64 = 1;
const STOPPED: i64 = 2;

/// The kinds of `NativeAllocationRegistry`: converters, patterns and matchers.
pub(crate) const FREED: [i64; 3] = [1, 2, 3];

fn list() -> Ins {
    GetStatic(LIST, Order::Plain, Element::Reference)
}

impl Jvm {
    /// Hands such a ring to the library, or does nothing with null.
    pub(crate) fn hands_over(&mut self) -> u32 {
        let name = "the hand-over of cleared references";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let add = self.refer(call(STATICALLY, QUEUE, "add(Ljava/lang/ref/Reference;)V"));
        let threads = self.collectors_threads();
        let mut code = Code::new(&[Local(0), If(self::If::Eq, label(0)), threads, Local(0), add]);
        let code = code.mark(0).add(&[Return]).end();
        self.made(name, 1, 1, code)
    }

    fn is_wanted(&mut self, what: i64) -> Vec<Ins> {
        self.tells(&[Const(what), PutStatic(ASKED, Order::Plain, Element::Int)])
    }

    /// The same collections as those of the others, and when there are none: see [`Collects`].
    pub(super) fn art_collector(&mut self, name: &str) -> Option<Vec<Ins>> {
        let never = self.collects == Collects::Never;
        Some(match name {
            "nativeGc" | "concurrentGC" | "requestConcurrentGC" | "finalizeAllEnqueued" if never => vec![Return],
            "nativeGc" | "concurrentGC" => {
                vec![self.collectors_threads(), Collect, Call(self.hands_over()), Return]
            }
            "requestConcurrentGC" => {
                let threads = self.collectors_threads();
                [vec![threads], self.is_wanted(WANTED)].concat()
            }
            "startHeapTaskProcessor" => self.is_wanted(NOTHING),
            "stopHeapTaskProcessor" => self.is_wanted(STOPPED),
            "runHeapTasks" => {
                let at = Const(LIST as i64);
                let asked = || GetStatic(ASKED, Order::Plain, Element::Int);
                let hands = Call(self.hands_over());
                // It waits for as long as it likes.
                let (waits, runs) = (self.status(0x91), self.status(5));
                let mut code = Code::new(&[ListLock(true)]);
                code.mark(0).add(&[asked(), Const(STOPPED), IfTwo(self::If::Eq, label(3))]);
                code.add(&[asked(), If(self::If::Ne, label(1)), list(), If(self::If::Ne, label(2))]);
                code.add(&waits).add(&[at, Wait(false), at, Const(0), Const(0), Woken(false), Pop(1), at, Again]);
                code.add(&runs).add(&[Goto(label(0))]);
                code.mark(1).add(&[Const(NOTHING), PutStatic(ASKED, Order::Plain, Element::Int), ListLock(false)]);
                code.add(&[Collect, hands, ListLock(true), Goto(label(0))]);
                code.mark(2).add(&[list(), Const(0), PutStatic(LIST, Order::Plain, Element::Reference)]);
                code.add(&[ListLock(false), hands, ListLock(true), Goto(label(0))]);
                code.mark(3).add(&[ListLock(false), Return]).end()
            }
            _ => return None,
        })
    }

    /// Of what lies outside the heap for an object that went: the library gives the number of its kind, where a real one has
    /// the address of a function, and its own.
    pub(super) fn frees_by_kind(&mut self) -> Vec<Ins> {
        let mut code = Code::new(&[]);
        let all = [Charsets(crate::jvm::native::charsets::Charsets::Close)].into_iter();
        let all = all.chain([false, true].map(|matcher| Regex(super::regex::Regex::Frees { matcher })));
        for (i, frees) in (0..).zip(all) {
            code.add(&[Local(0), Const(FREED[i as usize]), IfTwo(self::If::Ne, label(i)), Local(2), frees, Return]);
            code.mark(i);
        }
        code.add(&[self.unmodelled("what frees this native memory, on Android")]).end()
    }
}
