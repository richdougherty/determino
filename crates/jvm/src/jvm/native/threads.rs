//! The code of `Thread`, and of what threads do to each other: monitors, sleep, interrupts.

use crate::disk::system::System;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::*;
use crate::jvm::{Do, Element, Flavour, If, Ins, Jvm, Ty, Until};
use crate::memory::Order;
use Ins::*;

impl Jvm {
    /// What 21's native method does, for that of 17.
    fn sleeps_for_nanos(&mut self) -> u32 {
        const NAME: &str = "a sleep of so many nanoseconds";
        if let Some(m) = self.method_names.get(NAME) {
            return *m;
        }
        let code = self.threads_native(THREAD, "sleep0(J)V").expect("it is here");
        self.made(NAME, 2, 2, code)
    }

    pub(super) fn threads_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        Some(match (class, method) {
            // 17's: in milliseconds, and nobody has looked at them. HotSpot takes as many as a long has nanoseconds for.
            (THREAD, "sleep(J)V") if self.version.sleeps_in_milliseconds => {
                const MOST: i64 = i64::MAX / 1_000_000;
                let negative = Some("timeout value is negative".into());
                let negative = Call(self.thrower("java/lang/IllegalArgumentException", negative));
                let sleeps = Call(self.sleeps_for_nanos());
                let mut code =
                    Code::new(&[LocalWide(0), ConstWide(0), Compare(Ty::Long, 0), If(self::If::Ge, label(0))]);
                code.add(&[negative]).mark(0).add(&[LocalWide(0), ConstWide(MOST), Compare(Ty::Long, 0)]);
                code.add(&[If(self::If::Le, label(1)), ConstWide(MOST), SetLocalWide(0)]).mark(1);
                code.add(&[LocalWide(0), ConstWide(1_000_000), Do(Ty::Long, self::Do::Mul), sleeps, Return]).end()
            }
            (THREAD, "sleep0(J)V" | "sleepNanos0(J)V") => {
                let mut code = self.throw_if_interrupted(0, self.flavour.sleep_interrupted());
                code.extend(self.status(SLEEPING));
                code.extend(Self::counts(true));
                code.extend(match self.system {
                    System::Linux => [Local(0), Until(self::Until::Sleep), Sleep],
                    System::Windows => [Local(0), Until(self::Until::Sleep), Sleep],
                    System::Mac => [Local(0), Const(0), Call(self.sleeps_on_mac())],
                });
                code.extend(self.over());
                code.extend(self.throw_if_interrupted(code.len() as u32, self.flavour.sleep_interrupted()));
                code.push(Return);
                code
            }
            (THREAD, "currentThread()Ljava/lang/Thread;") => vec![CurrentThread, ReturnValue],
            (THREAD, "currentCarrierThread()Ljava/lang/Thread;") => vec![CurrentCarrier, ReturnValue],
            (THREAD, "setCurrentThread(Ljava/lang/Thread;)V") => vec![Local(1), CarriesThread, Return],
            (THREAD, "start0()V") => {
                let mut code = vec![Fails, Local(0), ConstWide(1), self.put(THREAD, self.handle(), "J")];
                code.extend(self.runnable());
                let holder = self.holder();
                code.extend([
                    Local(0),
                    holder,
                    self.get(self.holder_class(), self.daemon(), "Z"),
                    Local(0),
                    Spawn,
                    Return,
                ]);
                code
            }
            (THREAD, "interrupt0()V") => vec![Local(0), Interrupt, Return],
            (THREAD, "stop0(Ljava/lang/Object;)V") => {
                let mut code = Code::new(&[Local(0), CurrentCarrier, IfTwo(self::If::Ne, label(0)), Local(1), Throw]);
                code.mark(0).add(&[Local(0), Local(1), ThrowInto, If(self::If::Ne, label(1))]);
                code.add(&[Local(0), Const(1), self.put(THREAD, "stillborn", "Z")]).mark(1).add(&[Return]).end()
            }
            (THREAD, "suspend0()V") => vec![Local(0), Suspend(true), Return],
            (THREAD, "resume0()V") => vec![Local(0), Suspend(false), Return],
            (THREAD, "clearInterruptEvent()V") => vec![ClearInterrupt, Return],
            // Whoever drives decides who goes on.
            (THREAD, "yield0()V" | "setPriority0(I)V" | "setNativeName(Ljava/lang/String;)V") => vec![Return],
            (THREAD, "ensureMaterializedForStackWalk(Ljava/lang/Object;)V") => vec![Return],
            (THREAD, "scopedValueCache()[Ljava/lang/Object;") => vec![ScopedCache, ReturnValue],
            (THREAD, "setScopedValueCache([Ljava/lang/Object;)V") => vec![Local(0), SetScopedCache, Return],
            (THREAD, "findScopedValueBindings()Ljava/lang/Object;") => vec![Bindings, ReturnValue],
            (THREAD, "getNextThreadIdOffset()J") => {
                // A word outside every object. The first three numbers are the JVM's own.
                let first = self.flavour.thread_ids().map_or(self.version.next_thread_id, |i| i.1);
                let set = [RawWord, SetLocal(0), Const(0), Local(0), Const(first), PutAt(Element::Wide, Order::Plain)];
                [&set[..], &[Local(0), Const(0), ReturnWide]].concat()
            }
            // It asks for the class's module and loader, which aren't there; the format is written with the rest.
            (THREAD, "holdsLock(Ljava/lang/Object;)Z") => vec![Local(0), Holds, ReturnValue],
            _ => return None,
        })
    }

    /// Between a deadline and the wait for it.
    pub(super) fn waits_by_length(&self) -> &'static [Ins] {
        match self.system {
            System::Linux => &[],
            System::Mac => &[AsLength],
            System::Windows => &[],
        }
    }

    /// Sleeps so many nanoseconds, a long, by the wall clock, and looks afterwards whether it was long enough.
    fn sleeps_on_mac(&mut self) -> u32 {
        let name = "the JVM's sleep";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let (nanos, less) = (Call(self.nanos_on_mac()), Do(Ty::Long, self::Do::Sub));
        let interrupted = self.get(THREAD, "interrupted", "Z");
        let mut code = Code::new(&[nanos, SetLocalWide(2)]);
        code.mark(0).add(&[Local(0), If(self::If::Le, label(1)), CurrentCarrier, interrupted]);
        code.add(&[If(self::If::Ne, label(1)), Local(0), Until(self::Until::Sleep), AsLength, Sleep]);
        code.add(&[nanos, SetLocalWide(4), LocalWide(0), LocalWide(4), LocalWide(2), less, less, SetLocalWide(0)]);
        code.add(&[LocalWide(4), SetLocalWide(2), Goto(label(0))]).mark(1).add(&[Return]);
        self.made(name, 2, 6, code.end())
    }

    /// The thread in the first local is alive and runs, as its status says it.
    pub(super) fn runnable(&mut self) -> Vec<Ins> {
        let holder = self.holder();
        vec![Local(0), holder, Const(self.as_status(RUNNABLE)), self.put_status()]
    }

    /// The current thread says of itself what it does, for `Thread.getState()`. It is a store like any other.
    pub(super) fn status(&mut self, status: i64) -> Vec<Ins> {
        let holder = self.holder();
        vec![CurrentCarrier, holder, Const(self.as_status(status)), self.put_status()]
    }

    /// Counts that the current thread waits, or is blocked, for `ThreadInfo`.
    pub(super) fn counts(waits: bool) -> [Ins; 2] {
        [CurrentCarrier, Counts { waits }]
    }

    /// Counts that it is blocked after a wait, which it was notified of or which took too long. OpenJ9 doesn't: with it the
    /// wait lasts until the thread has the monitor again.
    pub(super) fn counts_after_wait(&self) -> &'static [Ins] {
        match self.flavour {
            Flavour::HotSpot | Flavour::Art => &[Counts { waits: false }],
            Flavour::OpenJ9 => &[Pop(1)],
        }
    }

    /// What runs a thread of this version: not one that was stopped before it started.
    pub(super) fn runs_if_it_may(&mut self, asks: &str) -> Ins {
        let run = self.refer(call(VIRTUAL, THREAD, "run()V"));
        if !self.version.can_stop_threads {
            return run;
        }
        let name = "the JVM's run of a thread that may have been stopped";
        let asks = self.get(THREAD, asks, "Z");
        let mut code = Code::new(&[Local(0), asks, If(self::If::Ne, label(0)), Local(0), run]);
        let code = code.mark(0).add(&[Return]).end();
        Call(self.made(name, 1, 1, code))
    }

    /// The current thread neither waits nor is blocked any more, and runs.
    pub(super) fn over(&mut self) -> Vec<Ins> {
        [vec![CurrentCarrier, Waited], self.status(RUNNABLE)].concat()
    }

    /// Adds: the one status if the long in this local is 0, the other if it isn't. Uses this label and the next.
    pub(super) fn status_by(&mut self, code: &mut Code, local: u16, none: i64, some: i64, n: u32) {
        code.add(&[Local(local), If(self::If::Ne, label(n))]).add(&self.status(none)).add(&[Goto(label(n + 1))]);
        code.mark(n).add(&self.status(some)).mark(n + 1);
    }

    /// Throws unless the current thread has the monitor of the first local; if it has, goes on there.
    pub(super) fn owner(&mut self, before: &str, on: u32) -> Vec<Ins> {
        let message = self.flavour.not_owner(before);
        let throw = Call(self.thrower("java/lang/IllegalMonitorStateException", message));
        vec![Local(0), Holds, If(self::If::Ne, on), throw]
    }

    /// Who is notified still needs the monitor. The notifying thread says that of it, as HotSpot has it.
    pub(super) fn notify(&mut self, all: bool) -> u32 {
        let name = if all { "the JVM's notice to all" } else { "the JVM's notice" };
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let holder = self.holder();
        let mut code = Code::new(&self.owner("notify", label(0)));
        if self.flavour == Flavour::Art {
            // They wait on until the monitor is free.
            let code = code.mark(0).add(&[Local(0), Notify(all), Pop(1), Return]).end();
            return self.made(name, 1, 1, code);
        }
        // One after the other: until its turn comes, a thread can still be interrupted or be out of time.
        code.mark(0).add(&[Local(0), Notify(false), If(self::If::Eq, label(1))]);
        if self.version.threads_own_monitors {
            code.add(&[NotifiedVirtual, If(self::If::Ne, label(2))]);
        }
        code.add(&[Dup(1, 0)]).add(self.counts_after_wait());
        code.add(&[holder, Const(self.as_status(BLOCKED)), self.put_status()]).mark(2);
        if all {
            code.add(&[Goto(label(0))]);
        }
        let code = code.mark(1).add(&[Return]).end();
        self.made(name, 1, 1, code)
    }

    /// The same to all who wait for a class, by the place of its lock. What they wait for is over: each says BLOCKED until
    /// it has had the lock.
    pub(crate) fn tells_the_initialized(&mut self) -> u32 {
        let name = "the JVM's notice that an initialization is over";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let holder = self.holder();
        let mut code = Code::new(&[Local(0), Notify(true), SetLocal(1)]);
        code.mark(0).add(&[Local(1), If(self::If::Eq, label(1)), holder]);
        code.add(&[Const(self.as_status(BLOCKED))]);
        code.add(&[self.put_status(), Inc(1, -1), Goto(label(0))]);
        let code = code.mark(1).add(&[Return]).end();
        self.made(name, 1, 2, code)
    }

    pub(crate) fn says_runnable(&mut self) -> Vec<Ins> {
        self.status(RUNNABLE)
    }

    /// If the current thread is interrupted: takes that back and throws, from this place in a list.
    fn throw_if_interrupted(&mut self, at: u32, message: Option<&str>) -> Vec<Ins> {
        let flag = self.get(THREAD, "interrupted", "Z");
        let clear = self.put(THREAD, "interrupted", "Z");
        let throw = Call(self.thrower("java/lang/InterruptedException", message.map(String::from)));
        vec![CurrentCarrier, flag, If(self::If::Eq, at + 8), CurrentCarrier, Const(0), clear, ClearInterrupt, throw]
    }
}
