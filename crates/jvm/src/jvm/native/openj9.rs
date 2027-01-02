//! What OpenJ9 has in place of some Java code of HotSpot's JDK: one thread that puts references into their queues and runs the
//! finalizers, and queues that give the oldest first.

use crate::jvm::flavour::Flavour;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::{Do, If, Ins, Jvm, Ref, Ty};
use crate::quirks::Quirk;
use Ins::*;

const REFERENCE: &str = "java/lang/ref/Reference";
const VIRTUAL_THREAD: &str = "java/lang/VirtualThread";
const QUEUE: &str = "java/lang/ref/ReferenceQueue";
const FINALIZER: &str = "java/lang/ref/Finalizer";
const OF_QUEUE: &str = "Ljava/lang/ref/ReferenceQueue;";
const TO_REFERENCE: &str = "Ljava/lang/ref/Reference;";

impl Jvm {
    pub(crate) fn openj9_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        match self.flavour {
            Flavour::HotSpot | Flavour::Art => {
                return None;
            }
            Flavour::OpenJ9 => {}
        }
        Some(match (class, method) {
            (REFERENCE, "startReferenceHandlerThread(Ljava/lang/ThreadGroup;)V") => vec![Return],
            ("java/lang/ref/Finalizer$FinalizerThread", "<init>(Ljava/lang/ThreadGroup;)V") => {
                let init = "<init>(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;Ljava/lang/String;JZ)V";
                let init = self.refer(call(SPECIAL, "java/lang/Thread", init));
                let name = self.refer(Ref::Text("Finalizer thread".into()));
                vec![Local(0), Local(1), Const(0), name, ConstWide(0), Const(0), init, Return]
            }
            ("java/lang/ref/Finalizer$FinalizerThread", "run()V") => self.references_first(),
            (QUEUE, "poll0()Ljava/lang/ref/Reference;") => self.takes_the_oldest(),
            (QUEUE, "remove0()Ljava/lang/ref/Reference;") if self.quirks.contains(&Quirk::Openj9RemoveNull) => {
                let poll = self.refer(call(VIRTUAL, QUEUE, "poll0()Ljava/lang/ref/Reference;"));
                let mut code = Code::new(&[Local(0), poll, Dup(1, 0), If(self::If::Ne, label(0)), Pop(1), Local(0)]);
                if self.version.may_lock_queues_by_conditions {
                    code.add(&[self.refer(call(VIRTUAL, QUEUE, "await()V"))]);
                } else {
                    code.add(&[self.get(QUEUE, "lock", "Ljava/lang/ref/ReferenceQueue$Lock;")]);
                    code.add(&[self.refer(call(VIRTUAL, "java/lang/Object", "wait()V"))]);
                }
                code.add(&[Local(0), poll]).mark(0).add(&[ReturnValue]).end()
            }
            (VIRTUAL_THREAD, "takeVirtualThreadListToUnblock()Ljava/lang/VirtualThread;") => self.all_that_were_freed(),
            _ => return None,
        })
    }

    /// The JDK's thread that has virtual threads run again takes all whose monitor is free, and they try for it. They hang on
    /// each other, who has waited longest first.
    fn all_that_were_freed(&mut self) -> Vec<Ins> {
        let is_on_list = self.put(VIRTUAL_THREAD, "onWaitingList", "Z");
        let next = self.put(VIRTUAL_THREAD, "next", "Ljava/lang/VirtualThread;");
        let mut code = Code::new(&[TakeFreed, SetLocal(0), Const(0), SetLocal(1)]);
        code.mark(0).add(&[Local(0), If(self::If::Eq, label(1)), SetLocal(2), Local(2), Const(1), is_on_list]);
        code.add(&[Local(2), Local(1), next, Local(2), SetLocal(1), Inc(0, -1), Goto(label(0))]);
        code.mark(1).add(&[Local(1), ReturnValue]).end()
    }

    /// All references that the collector has handed over, then one finalizer, and again. While that runs, nothing else does.
    fn references_first(&mut self) -> Vec<Ins> {
        const ACCESS: &str = "()Ljdk/internal/access/JavaLangAccess;";
        let access =
            self.refer(call(STATICALLY, "jdk/internal/access/SharedSecrets", &format!("getJavaLangAccess{ACCESS}")));
        let is_any = self.refer(call(STATICALLY, REFERENCE, "hasReferencePendingList()Z"));
        // Waits until there is one.
        let hands_out = self.refer(call(STATICALLY, REFERENCE, "processPendingReferences()V"));
        let of_finalizers = self.field_of(0xb2, FINALIZER, "queue", OF_QUEUE);
        let poll = self.refer(call(VIRTUAL, QUEUE, "poll()Ljava/lang/ref/Reference;"));
        let is_one = self.refer(Ref::Cast(FINALIZER.into()));
        let run = self.refer(call(SPECIAL, FINALIZER, "runFinalizer(Ljdk/internal/access/JavaLangAccess;)V"));
        let mut code = Code::new(&[access, SetLocal(1)]);
        code.mark(0).add(&[is_any, If(self::If::Ne, label(1))]);
        code.add(&[of_finalizers, poll, is_one, SetLocal(2), Local(2), If(self::If::Eq, label(1))]);
        code.add(&[Local(2), Local(1), run, Const(0), SetLocal(2), Goto(label(0))]);
        code.mark(1).add(&[hands_out, Goto(label(0))]).end()
    }

    /// From the end of the list, that new ones come to the beginning of.
    fn takes_the_oldest(&mut self) -> Vec<Ins> {
        let head = self.get(QUEUE, "head", TO_REFERENCE);
        let next = self.get(REFERENCE, "next", TO_REFERENCE);
        let (set_head, set_next) = (self.put(QUEUE, "head", TO_REFERENCE), self.put(REFERENCE, "next", TO_REFERENCE));
        let (length, set_length) = (self.get(QUEUE, "queueLength", "J"), self.put(QUEUE, "queueLength", "J"));
        let gone = if self.version.may_lock_queues_by_conditions { "NULL" } else { "NULL_QUEUE" };
        let gone = self.field_of(0xb2, QUEUE, gone, OF_QUEUE);
        let set_queue = self.put(REFERENCE, "queue", OF_QUEUE);
        let is_final = self.refer(Ref::InstanceOf("java/lang/ref/FinalReference".into()));
        let count = self.refer(call(STATICALLY, "jdk/internal/misc/VM", "addFinalRefCount(I)V"));
        let mut code = Code::new(&[Const(0), SetLocal(2), Local(0), head, SetLocal(1)]);
        code.add(&[Local(1), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
        // The last leads to itself.
        code.mark(0).add(&[Local(1), next, SetLocal(3), Local(3), Local(1), IfTwo(self::If::Eq, label(1))]);
        code.add(&[Local(1), SetLocal(2), Local(3), SetLocal(1), Goto(label(0))]);
        code.mark(1).add(&[Local(1), gone, set_queue, Local(2), If(self::If::Ne, label(2))]);
        code.add(&[Local(0), Const(0), set_head, Goto(label(3))]);
        code.mark(2).add(&[Local(2), Local(2), set_next]);
        code.mark(3).add(&[Local(0), Local(0), length, ConstWide(-1), Do(Ty::Long, self::Do::Add), set_length]);
        // As in HotSpot's JDK, that counts them.
        code.add(&[Local(1), is_final, If(self::If::Eq, label(4)), Const(-1), count]).mark(4);
        code.add(&[Local(1), ReturnValue]).end()
    }
}
