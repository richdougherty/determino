//! Telling the program of collections and of limits that were passed. The JDK's own code makes the notifications and sends
//! them to who listens; the JVM has a thread that waits for something to tell, and calls that code. HotSpot's is there
//! from the beginning. Simple: here it begins when the program first wants to be told. A Semeru's library starts its own.

use crate::jvm::collect::LIST;
use crate::jvm::collectors::{Holds, Kind, Size, Told};
use crate::jvm::heap::Kind as Kinds;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Kernel;
use crate::jvm::{Do, Element, Handler, If, Ins, Jvm, Ref, Ty};
use Ins::*;

const THREAD: &str = "java/lang/Thread";
const USAGE: &str = "java/lang/management/MemoryUsage";
const INFO: &str = "com/sun/management/GcInfo";
const BUILDER: &str = "com/sun/management/internal/GcInfoBuilder";
const COLLECTOR: &str = "com/sun/management/internal/GarbageCollectorExtImpl";
const POOL: &str = "sun/management/MemoryPoolImpl";
const SEMERUS: &str = "com/ibm/lang/management/internal/MemoryNotificationThread";
const TEXT: &str = "Ljava/lang/String;";

/// What HotSpot adds to what it tells of a collection.
const THREADS: (&str, &str) = ("GcThreadCount", "Number of GC threads");

impl Jvm {
    /// An object whose `run()` is this method, which has it as its argument.
    fn runnable_of(&mut self, m: u32) -> i64 {
        const PUBLIC: u16 = 1;
        let [object, runnable] = ["java/lang/Object", "java/lang/Runnable"].map(|c| self.class_names[c]);
        let name = crate::jvm::loaders::lambda_in("sun/management/MemoryImpl", "", 0);
        let k = self.class(&name, 0, Some(object), vec![runnable], vec![], vec![], None);
        (self.methods[m as usize].class, self.methods[m as usize].flags) = (k, PUBLIC);
        let s = self.selector("run()V");
        self.declare(k, s, m);
        self.make(k, self.header() as u64, Kinds::Lambda(vec![]))
    }

    fn once(&mut self, name: &str, arguments: u32, locals: u32, code: impl FnOnce(&mut Jvm) -> Vec<Ins>) -> Ins {
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let code = code(self);
        Call(self.made(name, arguments, locals, code))
    }

    /// Waits until there is something to tell, and takes it: gives its [`Kind`]. The collector wakes who waits at its list.
    fn takes_notice(&mut self) -> Ins {
        self.once("the JVM's wait for something to tell", 0, 0, |_| {
            let at = Const(LIST as i64);
            let mut code = Code::new(&[ListLock(true)]);
            code.mark(0).add(&[Notice(Told::IsThere), If(self::If::Ne, label(1)), at, Wait(false), at]);
            code.add(&[Const(0), Const(0), Woken(false), Pop(1), at, Again, Goto(label(0))]);
            code.mark(1).add(&[Notice(Told::Takes), ListLock(false), ReturnValue]).end()
        })
    }

    /// Does `what` where nobody else is at the list, and wakes who waits there.
    pub(super) fn tells(&mut self, what: &[Ins]) -> Vec<Ins> {
        let at = Const(LIST as i64);
        let mut code = Code::new(&[ListLock(true)]);
        code.add(what).mark(0).add(&[at, Notify(false), If(self::If::Eq, label(1)), Pop(1), Goto(label(0))]);
        code.mark(1).add(&[ListLock(false), Return]).end()
    }

    /// A MemoryUsage of this pool, or of the one that is told of.
    fn told_usage(&mut self, pool: Option<u32>, after: bool) -> Vec<Ins> {
        let mut code = vec![self.refer(Ref::New(USAGE.into())), Dup(1, 0)];
        code.extend(Size::ALL.map(|size| Notice(Told::Size { pool, after, size })));
        code.push(self.refer(call(SPECIAL, USAGE, "<init>(JJJJ)V")));
        code
    }

    /// The GcInfo of the collection that is told of. Local 0 is the bean's builder.
    fn told_info(&mut self) -> Ins {
        self.once("the JVM's word of a collection", 1, 1, |jvm| {
            let mut code = vec![jvm.refer(Ref::New(INFO.into())), Dup(1, 0), Local(0)];
            code.extend([Told::Count, Told::When, Told::When].map(Notice));
            let pools = jvm.pools().len() as u32;
            for after in [false, true] {
                code.extend([Const(pools as i64), jvm.refer(Ref::NewArray(format!("[L{USAGE};")))]);
                for pool in 0..pools {
                    code.extend([Dup(1, 0), Const(pool as i64)]);
                    code.extend(jvm.told_usage(Some(pool), after));
                    code.push(PutElement(Element::Reference));
                }
            }
            let number = jvm.refer(call(STATICALLY, "java/lang/Integer", "valueOf(I)Ljava/lang/Integer;"));
            code.extend([Const(1), jvm.refer(Ref::NewArray("[Ljava/lang/Object;".into())), Dup(1, 0), Const(0)]);
            // It is one step here: one thread does it.
            code.extend([Const(1), number, PutElement(Element::Reference)]);
            let init = format!("<init>(L{BUILDER};JJJ[L{USAGE};[L{USAGE};[Ljava/lang/Object;)V");
            code.extend([jvm.refer(call(SPECIAL, INFO, &init)), ReturnValue]);
            code
        })
    }

    /// HotSpot's: tells of one thing after the other, as long as the JVM is there.
    fn hotspots_teller(&mut self) -> Vec<Ins> {
        let tells = self.once("the JVM's word to a bean", 0, 1, |jvm| {
            let all = |jvm: &mut Jvm, getter: &str, bean: &str| {
                let get = call(STATICALLY, "sun/management/MemoryImpl", &format!("{getter}()[L{bean};"));
                [jvm.refer(get), Notice(Told::Subject), GetElement(Element::Reference)]
            };
            let mut code = Code::new(&[jvm.takes_notice(), SetLocal(0)]);
            let pool = all(jvm, "getMemoryPools", "java/lang/management/MemoryPoolMXBean");
            let trigger = "trigger(ILjava/lang/management/MemoryUsage;)V";
            let trigger = jvm.refer(call(VIRTUAL, "sun/management/Sensor", trigger));
            let clear = jvm.refer(call(VIRTUAL, "sun/management/Sensor", "clear()V"));
            for (n, kind, sensor) in [(2, Kind::Below, "usageSensor"), (3, Kind::BelowAfter, "gcSensor")] {
                code.add(&[Local(0), Const(kind as i64), IfTwo(self::If::Ne, label(n))]).add(&pool);
                code.add(&[jvm.get(POOL, sensor, "Lsun/management/Sensor;"), clear, Return]).mark(n);
            }
            for (n, kind, sensor) in [(0, Kind::Passed, "usageSensor"), (1, Kind::PassedAfter, "gcSensor")] {
                code.add(&[Local(0), Const(kind as i64), IfTwo(self::If::Ne, label(n))]).add(&pool);
                code.add(&[jvm.get(POOL, sensor, "Lsun/management/Sensor;"), Const(1)]);
                code.add(&jvm.told_usage(None, true)).add(&[trigger, Return]).mark(n);
            }
            let builder = jvm.refer(call(SPECIAL, COLLECTOR, &format!("getGcInfoBuilder()L{BUILDER};")));
            let texts = format!("createGCNotification(J{TEXT}{TEXT}{TEXT}L{INFO};)V");
            let sends = jvm.refer(call(VIRTUAL, COLLECTOR, &texts));
            let info = jvm.told_info();
            code.add(&all(jvm, "getMemoryManagers", "java/lang/management/MemoryManagerMXBean"));
            code.add(&[SetLocal(0), Local(0)]).add(&[Told::Wall, Told::Name, Told::Action, Told::Cause].map(Notice));
            code.add(&[Local(0), builder, info, sends, Return]).end()
        });
        vec![tells, Goto(0), Pop(1), Goto(0)]
    }

    /// Starts HotSpot's thread that tells, if it isn't there yet.
    fn starts_teller(&mut self) -> Ins {
        self.once("the JVM's start of its thread that tells", 0, 2, |jvm| {
            let code = jvm.hotspots_teller();
            let m = jvm.made("the JVM's thread that tells", 1, 1, code);
            jvm.methods[m as usize].handlers.push(Handler { from: 0, to: 1, at: 2, class: None });
            let runs = jvm.runnable_of(m);
            let holder = jvm.holder();
            let group = jvm.get(jvm.holder_class(), "group", "Ljava/lang/ThreadGroup;");
            let parent = jvm.get("java/lang/ThreadGroup", "parent", "Ljava/lang/ThreadGroup;");
            let mut code = Code::new(&[Notice(Told::Begins), If(self::If::Eq, label(2))]);
            code.add(&[CurrentCarrier, holder, group, SetLocal(0)]).mark(0);
            code.add(&[Local(0), parent, If(self::If::Eq, label(1)), Local(0), parent, SetLocal(0), Goto(label(0))]);
            let init = format!("<init>(Ljava/lang/ThreadGroup;Ljava/lang/Runnable;{TEXT})V");
            code.mark(1).add(&[jvm.refer(Ref::New(THREAD.into())), SetLocal(1), Local(1), Local(0), Const(runs)]);
            code.add(&[jvm.refer(Ref::Text("Notification Thread".into())), jvm.refer(call(SPECIAL, THREAD, &init))]);
            code.add(&[Local(1), holder, Const(1), jvm.put(jvm.holder_class(), jvm.daemon(), "Z")]);
            code.add(&[Local(1), holder, Const(9), jvm.put(jvm.holder_class(), "priority", "I")]);
            code.add(&[Local(1), jvm.refer(call(VIRTUAL, THREAD, "start()V"))]).mark(2).add(&[Return]).end()
        })
    }

    /// What HotSpot's library asks of the JVM for this.
    pub(super) fn notices_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let pools = self.pools();
        let place = |pool: &str| pools.iter().position(|p| p.name == pool).expect("one of them") as u32;
        Some(match (class, method.split('(').next()?) {
            (COLLECTOR, "setNotificationEnabled") => {
                let starts = self.starts_teller();
                let managers = self.managers();
                let of = |name: &str| managers.iter().position(|m| m.name == name).expect("one of them") as u32;
                let tells = self.of_manager(|_, m| vec![Local(2), Notice(Told::Tells(of(m.name))), Return]);
                let tells = self.once("the JVM's choice of whom it tells of", 3, 3, |_| tells);
                vec![starts, Local(0), Local(1), Local(2), tells, Return]
            }
            (POOL, "setPoolUsageSensor" | "setPoolCollectionSensor") => vec![self.starts_teller(), Return],
            (POOL, m @ ("setUsageThreshold0" | "setCollectionThreshold0")) => {
                let after = m == "setCollectionThreshold0";
                let sets = self.of_pool(|_, pool| {
                    vec![LocalWide(3), Notice(Told::Limits { pool: place(pool.name), after }), Return]
                });
                let m = if after { "the JVM's limit after a collection" } else { "the JVM's limit" };
                let sets = self.once(m, 5, 5, |_| sets);
                self.tells(&[Local(0), ConstWide(0), LocalWide(3), sets])
            }
            (BUILDER, "getNumGcExtAttributes") => vec![Const(1), ReturnValue],
            // Locals 3 to 5: the arrays for the names, the types and what they are.
            (BUILDER, "fillGcAttributeInfo") => {
                let (name, about) = (self.refer(Ref::Text(THREADS.0.into())), self.refer(Ref::Text(THREADS.1.into())));
                let mut code = vec![Local(3), Const(0), name, PutElement(Element::Reference)];
                code.extend([Local(4), Const(0), Const('I' as i64), PutElement(Element::Char)]);
                code.extend([Local(5), Const(0), about, PutElement(Element::Reference), Return]);
                code
            }
            (BUILDER, "getLastGcInfo0") => {
                let managers = self.managers();
                let of = |name: &str| managers.iter().position(|m| m.name == name).expect("one of them") as u32;
                let looks = self.of_manager(|_, m| vec![Notice(Told::Looks(of(m.name))), ReturnValue]);
                let looks = self.once("the JVM's look for the last collection", 1, 1, |_| looks);
                let mut code = Code::new(&[Local(1), looks, If(self::If::Eq, label(0)), Local(0)]);
                code.add(&[self.told_info(), ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// The arrays of a Semeru's `buildGcInfo`: what each pool began with, and its three sizes before and after.
    fn semerus_sizes(&mut self) -> Vec<Ins> {
        let pools = self.pools().len() as u32;
        let array = self.refer(Ref::NewArray("[J".into()));
        let [begins, sizes @ ..] = Size::ALL;
        let all = [(false, begins)].into_iter().chain([false, true].into_iter().flat_map(|a| sizes.map(|s| (a, s))));
        let mut code = vec![];
        for (after, size) in all {
            code.extend([Const(pools as i64), array]);
            for pool in 0..pools {
                code.extend([Dup(1, 0), Const(pool as i64), Notice(Told::Size { pool: Some(pool), after, size })]);
                code.push(PutElement(Element::Wide));
            }
        }
        code
    }

    /// What a Semeru's library asks for: its own thread comes with `processNotificationLoop`, and stays there.
    pub(super) fn semerus_notices(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        const BUILDS: &str = "(JJJ[J[J[J[J[J[J[J)Lcom/sun/management/GcInfo;";
        Some(match (class, method) {
            ("MemoryNotificationThread", "processNotificationLoop") => {
                let takes = self.takes_notice();
                let limit = format!("dispatchMemoryNotificationHelper({TEXT}JJJJJJZ)V");
                let limit = self.refer(call(SPECIAL, SEMERUS, &limit));
                let done = format!("dispatchGCNotificationHelper({TEXT}{TEXT}{TEXT}JJJ[J[J[J[J[J[J[JJ)V");
                let done = self.refer(call(SPECIAL, SEMERUS, &done));
                let mut code = Code::new(&[Notice(Told::Begins), Pop(1)]);
                code.mark(0).add(&[takes, SetLocal(1)]);
                code.add(&[Local(1), Const(Kind::Ends as i64), IfTwo(self::If::Ne, label(1)), Return]).mark(1);
                code.add(&[Local(1), Const(Kind::Collected as i64), IfTwo(self::If::Eq, label(2))]);
                code.add(&[Local(0), Notice(Told::Name)]);
                code.add(&Size::ALL.map(|size| Notice(Told::Size { pool: None, after: true, size })));
                code.add(&[Notice(Told::Count), Notice(Told::Order), Notice(Told::IsAfter), limit, Goto(label(0))]);
                let texts = [Told::Name, Told::Action, Told::Cause, Told::Count, Told::When, Told::When];
                code.mark(2).add(&[Local(0)]).add(&texts.map(Notice)).add(&self.semerus_sizes());
                code.add(&[Notice(Told::Order), done, Goto(label(0))]).end()
            }
            ("MemoryNotificationThreadShutdown", "sendShutdownNotification") => self.tells(&[Notice(Told::Shuts)]),
            ("ExtendedGarbageCollectorMXBeanImpl", "getLastGcInfoImpl") => {
                let of = "com/ibm/lang/management/internal/ExtendedGarbageCollectorMXBeanImpl";
                let builds = self.refer(call(STATICALLY, of, &format!("buildGcInfo{BUILDS}")));
                let looks = self.semerus_look();
                let mut code = Code::new(&[Local(0), Local(1), looks, If(self::If::Eq, label(0))]);
                code.add(&[Told::Count, Told::When, Told::When].map(Notice)).add(&self.semerus_sizes());
                code.add(&[builds, ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            ("MemoryPoolMXBeanImpl", "getPreCollectionUsageImpl") => {
                let who = self.managers().iter().position(|m| m.counts.is_some_and(|n| n > 0));
                let looks = [Notice(Told::Looks(who.unwrap_or(0) as u32)), If(self::If::Eq, label(0))];
                let pools: Vec<_> = (0..).zip(self.pools()).collect();
                self.by_number(&pools, |jvm, (n, pool)| match pool.holds {
                    Some(_) => {
                        let usage = |jvm: &mut Jvm| {
                            let mut code = Code::new(&looks);
                            code.add(&jvm.told_usage(Some(*n), false)).add(&[ReturnValue]).mark(0);
                            code.add(&jvm.pool_usage(pool, Left)).end()
                        };
                        vec![
                            jvm.once(&format!("what pool {n} had before the last collection"), 0, 8, usage),
                            ReturnValue,
                        ]
                    }
                    None => vec![Const(0), ReturnValue],
                })
            }
            // One collection is one step here. Before the first, the time is that of the JVM's start.
            ("GarbageCollectorMXBeanImpl", "getLastCollectionStartTimeImpl" | "getLastCollectionEndTimeImpl") => {
                let begun = [Sys(Kernel::Me), Sys(Kernel::Since), Const(0)];
                let mut code = Code::new(&[Local(0), Local(1), self.semerus_look(), If(self::If::Eq, label(0))]);
                code.add(&[Notice(Told::When)]).add(&begun).add(&[Do(Ty::Long, self::Do::Add), ReturnWide]);
                code.mark(0).add(&begun).add(&[ReturnWide]).end()
            }
            ("GarbageCollectorMXBeanImpl", "getMemoryUsedImpl") => self.of_who_collects(&[Left(Holds::All)]),
            ("GarbageCollectorMXBeanImpl", "getTotalMemoryFreedImpl") => self.of_who_collects(&[Notice(Told::Freed)]),
            // Nothing is moved.
            ("GarbageCollectorMXBeanImpl", "getTotalCompactsImpl") => vec![ConstWide(0), ReturnWide],
            _ => return None,
        })
    }

    /// Takes the last collection of the manager with this number: 0 if there was none.
    fn semerus_look(&mut self) -> Ins {
        let managers = self.managers();
        let numbers: Vec<_> = (0..managers.len() as u32).collect();
        let looks = self.by_number(&numbers, |_, n| vec![Notice(Told::Looks(*n)), ReturnValue]);
        self.once("the JVM's look for the last collection", 2, 2, |_| looks)
    }

    /// This long of the managers whose number in local 1 is that of one that has collected, and 0 of the others.
    fn of_who_collects(&mut self, what: &[Ins]) -> Vec<Ins> {
        let mut code = Code::new(&[Local(0), Local(1), self.semerus_look(), If(self::If::Eq, label(0))]);
        code.add(what).add(&[ReturnWide]).mark(0).add(&[ConstWide(0), ReturnWide]).end()
    }
}
