//! What the management beans of OpenJ9's library ask of its JVM. They are other classes than HotSpot's, with the same numbers
//! behind them: those of this machine.

use crate::jvm::collectors::{Manager, Pool};
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::semeru::Asks;
use crate::jvm::native::sys::Sys as Kernel;
use crate::jvm::native::*;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use Ins::*;

const TEXT: &str = "Ljava/lang/String;";
const FRAMES: &str = "[Ljava/lang/StackTraceElement;";
const INFO: &str = "openj9/management/internal/ThreadInfoBase";
const LOCK: &str = "openj9/management/internal/LockInfoBase";
const MONITOR: &str = "openj9/management/internal/MonitorInfoBase";
const HOTSPOTS: &str = "sun/management/VMManagementImpl";
const SYSTEM: &str = "com/sun/management/internal/OperatingSystemImpl";
/// Whether it is the heap or what is beside it that is asked for.
const HEAP: i64 = 1;
const CLASSES: i64 = 0;

impl Jvm {
    pub(super) fn semeru_bean(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (package, name) = class.rsplit_once('/')?;
        if !package.contains("/management") {
            return None;
        }
        let short = method.split_once('(')?.0;
        if let Some(code) = self.semerus_notices(name, short) {
            return Some(code);
        }
        match name {
            "MemoryMXBeanImpl" => self.semeru_memory(class, short),
            "MemoryPoolMXBeanImpl" => self.semeru_pool(short),
            "MemoryManagerMXBeanImpl" | "GarbageCollectorMXBeanImpl" => self.semeru_manager(short),
            "ThreadMXBeanImpl" | "ExtendedThreadMXBeanImpl" => self.semeru_threads(short),
            "ExtendedOperatingSystemMXBeanImpl" | "UnixExtendedOperatingSystem" | "OperatingSystemMXBeanImpl" => {
                self.semeru_system(short)
            }
            _ => self.semeru_bean_else(name, short),
        }
    }

    fn semeru_bean_else(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let hotspots = |method: &str| (HOTSPOTS, method.to_string());
        let (class, method) = match (class, method) {
            // This computer is no guest of another.
            ("HypervisorMXBeanImpl", _) => return Some(vec![Const(0), ReturnValue]),
            ("IDCacheInitializer", "initIDCache") => return Some(vec![Return]),
            // Nothing says here how long a compiler has worked, so there is no bean of it, as without one.
            ("CompilationMXBeanImpl", "isJITEnabled") => return Some(vec![Const(0), ReturnValue]),
            ("RuntimeMXBeanImpl", "isBootClassPathSupportedImpl") => return Some(vec![Const(0), ReturnValue]),
            ("RuntimeMXBeanImpl", "getNameImpl") => {
                const STRING: &str = "java/lang/String";
                let number = self.refer(call(STATICALLY, "java/lang/Integer", &format!("toString(I){TEXT}")));
                let concat = self.refer(call(VIRTUAL, STRING, &format!("concat({TEXT}){TEXT}")));
                let init = self.refer(call(SPECIAL, STRING, "<init>([B)V"));
                let mut code = vec![Sys(Kernel::Host), SetLocal(1), Sys(Kernel::Me), number];
                code.extend([self.refer(Ref::Text("@".into())), concat, self.refer(Ref::New(STRING.into()))]);
                code.extend([Dup(1, 0), Local(1), init, concat, ReturnValue]);
                return Some(code);
            }
            ("RuntimeMXBeanImpl", "getStartTimeImpl") => hotspots("getStartupTime()J"),
            ("RuntimeMXBeanImpl", "getUptimeImpl") => hotspots("getUptime0()J"),
            ("ClassLoadingMXBeanImpl", "getTotalLoadedClassCountImpl") => hotspots("getTotalClassCount()J"),
            ("ClassLoaderInfoBaseImpl", "getUnloadedClassCountImpl") => hotspots("getUnloadedClassCount()J"),
            ("ClassLoaderInfoBaseImpl", "getLoadedClassCountImpl") => {
                return Some(vec![ClassesLoaded(false), ClassesLoaded(true), Do(Ty::Long, self::Do::Sub), ReturnWide]);
            }
            ("ClassLoadingMXBeanImpl", "isVerboseImpl") => return Some(vec![Const(0), ReturnValue]),
            _ => return None,
        };
        self.management_native(class, &method)
    }

    fn semeru_memory(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let most = self.heap_limit() as i64;
        Some(match method {
            "createMemoryPools" => {
                let make = self.refer(call(SPECIAL, class, &format!("createMemoryPoolHelper({TEXT}IZ)V")));
                let mut code = vec![];
                for (n, pool) in (0..).zip(self.pools()) {
                    let is_heap = Const(pool.holds.is_some() as i64);
                    code.extend([Local(0), self.refer(Ref::Text(pool.name.into())), Const(n), is_heap, make]);
                }
                code.push(Return);
                code
            }
            "createMemoryManagers" => {
                let make = self.refer(call(SPECIAL, class, &format!("createMemoryManagerHelper({TEXT}IZ)V")));
                let mut code = vec![];
                for (n, manager) in (0..).zip(self.managers()) {
                    let is_collector = Const(manager.counts.is_some() as i64);
                    code.extend([Local(0), self.refer(Ref::Text(manager.name.into())), Const(n), is_collector, make]);
                }
                code.push(Return);
                code
            }
            "getHeapMemoryUsageImpl" => self.memory_usage(&[Const(HEAP), SetLocal(1)], Used),
            "getNonHeapMemoryUsageImpl" => self.memory_usage(&[Const(CLASSES), SetLocal(1)], Used),
            "getObjectPendingFinalizationCountImpl" | "isVerboseImpl" => vec![Const(0), ReturnValue],
            "getMaxHeapSizeLimitImpl" | "getMaxHeapSizeImpl" => vec![ConstWide(most), ReturnWide],
            "getMinHeapSizeImpl" => vec![ConstWide(0), ReturnWide],
            // The size stays what it was at the start.
            "isSetMaxHeapSizeSupportedImpl" => vec![Const(0), ReturnValue],
            _ => return None,
        })
    }

    /// What `of` makes for each of these, whichever it is that local 1 has the number of.
    pub(super) fn by_number<T>(&mut self, all: &[T], of: impl Fn(&mut Jvm, &T) -> Vec<Ins>) -> Vec<Ins> {
        let mut code = Code::new(&[]);
        for (n, one) in (0..).zip(all) {
            code.add(&[Local(1), Const(n as i64), IfTwo(self::If::Ne, label(n))]).add(&of(self, one)).mark(n);
        }
        // There is no other.
        code.add(&[Const(0), ReturnValue]).end()
    }

    /// Its number is in local 1.
    fn semeru_pool(&mut self, method: &str) -> Option<Vec<Ins>> {
        let pools = self.pools();
        Some(match method {
            "getUsageImpl" => self.by_number(&pools, |jvm, pool| jvm.pool_usage(pool, Part)),
            "getPeakUsageImpl" => self.by_number(&pools, |jvm, pool| jvm.pool_usage(pool, MostOfPart)),
            "getCollectionUsageImpl" => self.by_number(&pools, |jvm, pool| match pool.holds {
                Some(_) => jvm.pool_usage(pool, Left),
                None => vec![Const(0), ReturnValue],
            }),
            "getPreCollectionUsageImpl" => vec![Const(0), ReturnValue],
            "isUsageThresholdSupportedImpl" => {
                self.by_number(&pools, |_, pool| vec![Const(pool.watched.0 as i64), ReturnValue])
            }
            "isCollectionUsageThresholdSupportedImpl" => {
                self.by_number(&pools, |_, pool| vec![Const(pool.watched.1 as i64), ReturnValue])
            }
            "getUsageThresholdImpl" => vec![Local(1), Semeru(Asks::Limit(false)), ReturnWide],
            "getCollectionUsageThresholdImpl" => vec![Local(1), Semeru(Asks::Limit(true)), ReturnWide],
            "isUsageThresholdExceededImpl" => vec![Local(1), Semeru(Asks::IsPassed(false)), ReturnValue],
            "isCollectionUsageThresholdExceededImpl" => vec![Local(1), Semeru(Asks::IsPassed(true)), ReturnValue],
            "getUsageThresholdCountImpl" => vec![Local(1), Semeru(Asks::TimesPassed(false)), ReturnWide],
            "getCollectionUsageThresholdCountImpl" => vec![Local(1), Semeru(Asks::TimesPassed(true)), ReturnWide],
            "setUsageThresholdImpl" => vec![Local(1), LocalWide(2), Semeru(Asks::Limits(false)), Return],
            "setCollectionUsageThresholdImpl" => vec![Local(1), LocalWide(2), Semeru(Asks::Limits(true)), Return],
            "resetPeakUsageImpl" => self.by_number(&pools, |_, pool| match pool.holds {
                Some(holds) => vec![MostAnew(holds), Return],
                None => vec![Return],
            }),
            _ => return None,
        })
    }

    /// Its number is in local 1.
    fn semeru_manager(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (pools, managers) = (self.pools(), self.managers());
        Some(match method {
            "isManagedPoolImpl" => {
                let has = |m: &Manager, p: &Pool| m.pools.contains(&p.name);
                let all = (0..).zip(&managers).flat_map(|m| (0..).zip(&pools).map(move |p| (m, p)));
                let mut code = Code::new(&[]);
                for (n, ((manager, _), (pool, _))) in (0..).zip(all.filter(|((_, m), (_, p))| has(m, p))) {
                    code.add(&[Local(1), Const(manager), IfTwo(self::If::Ne, label(n))]);
                    code.add(&[Local(2), Const(pool), IfTwo(self::If::Ne, label(n)), Const(1), ReturnValue]).mark(n);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            "getCollectionCountImpl" => self.by_number(&managers, |_, manager| {
                let each = manager.counts.unwrap_or(0) as i64;
                vec![Collections, ConstWide(each), Do(Ty::Long, self::Do::Mul), ReturnWide]
            }),
            // It is one step here, however much there is.
            "getCollectionTimeImpl" => vec![ConstWide(0), ReturnWide],
            _ => return None,
        })
    }

    fn semeru_system(&mut self, method: &str) -> Option<Vec<Ins>> {
        const HUNDREDS: i64 = 100;
        let elsewhere = match method {
            "getTotalPhysicalMemoryImpl" => "getTotalMemorySize0()J",
            "getFreePhysicalMemorySizeImpl" => "getFreeMemorySize0()J",
            "getProcessVirtualMemorySizeImpl" => "getCommittedVirtualMemorySize0()J",
            "getMaxFileDescriptorCountImpl" => "getMaxFileDescriptorCount0()J",
            "getOpenFileDescriptorCountImpl" => "getOpenFileDescriptorCount0()J",
            "getSystemCpuLoadImpl" => "getCpuLoad0()D",
            // Its bean counts in hundreds of nanoseconds.
            "getProcessCpuTimeImpl" => {
                let time = [ConstWide(-1), Spent { bytes: false }, ConstWide(HUNDREDS), Do(Ty::Long, self::Do::Div)];
                return Some([&time[..], &[ReturnWide]].concat());
            }
            "getSystemLoadAverageImpl" => return Some(vec![ConstWide((-1f64).to_bits() as i64), ReturnWide]),
            "isDLPAREnabled" | "hasCpuLoadCompatibilityFlag" => return Some(vec![Const(0), ReturnValue]),
            "getOnlineProcessorsImpl" => return self.native_of("java/lang/Runtime", "availableProcessors()I"),
            _ => return None,
        };
        self.management_native(SYSTEM, elsewhere)
    }

    fn semeru_threads(&mut self, method: &str) -> Option<Vec<Ins>> {
        let yes = |yes: bool| Some(vec![Const(yes as i64), ReturnValue]);
        let elsewhere = match method {
            "isThreadContentionMonitoringEnabledImpl" => return Some(vec![Semeru(Asks::TimesWaits), ReturnValue]),
            "isCurrentThreadCpuTimeSupportedImpl"
            | "isThreadContentionMonitoringSupportedImpl"
            | "isThreadCpuTimeEnabledImpl"
            | "isThreadCpuTimeSupportedImpl"
            | "isObjectMonitorUsageSupportedImpl"
            | "isSynchronizerUsageSupportedImpl" => return yes(true),
            // Whoever waits by then hasn't begun to.
            "setThreadContentionMonitoringEnabledImpl" => {
                let mut code = Code::new(&[Local(1), TimesWaits, Local(1), If(self::If::Eq, label(0)), ForgetsTimes]);
                return Some(code.mark(0).add(&[Return]).end());
            }
            // The bean itself remembers it, and answers -1 when it is off.
            "setThreadCpuTimeEnabledImpl" => return Some(vec![Return]),
            "getThreadCpuTimeImpl" | "getThreadUserTimeImpl" => {
                return Some(vec![LocalWide(1), Spent { bytes: false }, ReturnWide]);
            }
            "getThreadAllocatedBytesImpl" => return Some(vec![LocalWide(0), Spent { bytes: true }, ReturnWide]),
            "getAllThreadIdsImpl" => {
                let all = self.all_threads();
                return Some(self.numbers_of_threads(all));
            }
            "findDeadlockedThreadsImpl" => {
                let find =
                    self.as_elsewhere("sun/management/ThreadImpl", "findDeadlockedThreads0()[Ljava/lang/Thread;", 0);
                return Some(self.numbers_of_threads(find));
            }
            "findMonitorDeadlockedThreadsImpl" => {
                let find = "findMonitorDeadlockedThreads0()[Ljava/lang/Thread;";
                let find = self.as_elsewhere("sun/management/ThreadImpl", find, 0);
                return Some(self.numbers_of_threads(find));
            }
            "getThreadInfoImpl" => return Some(self.one_thread_info()),
            "getMultiThreadInfoImpl" => return Some(self.thread_infos(Local(1), [Local(3), Local(4)], Local(2))),
            "dumpAllThreadsImpl" => return Some(self.thread_infos(Const(0), [Local(1), Local(2)], Local(3))),
            "getDaemonThreadCountImpl" => "getDaemonThreadCount()I",
            "getPeakThreadCountImpl" => "getPeakThreadCount()I",
            "getThreadCountImpl" => "getLiveThreadCount()I",
            "getTotalStartedThreadCountImpl" => "getTotalThreadCount()J",
            "resetPeakThreadCountImpl" => return self.thread_native("resetPeakThreadCount0()V"),
            _ => return None,
        };
        self.management_native(HOTSPOTS, elsewhere)
    }

    /// Returns the numbers of the threads in the array that this gives, or null for null.
    fn numbers_of_threads(&mut self, all: Ins) -> Vec<Ins> {
        let mut code = Code::new(&[all, SetLocal(1), Local(1), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
        code.mark(0).add(&[
            Local(1),
            Length,
            self.refer(Ref::NewArray("[J".into())),
            SetLocal(2),
            Const(0),
            SetLocal(3),
        ]);
        code.mark(1).add(&[Local(3), Local(1), Length, IfTwo(self::If::Ge, label(2)), Local(2), Local(3)]);
        code.add(&[Local(1), Local(3), GetElement(Element::Reference), self.get(THREAD, "tid", "J")]);
        code.add(&[PutElement(Element::Wide), Inc(3, 1), Goto(label(1))]).mark(2).add(&[Local(2), ReturnValue]).end()
    }

    /// Of the thread whose number is in local 1, with so many frames as local 3 says.
    fn one_thread_info(&mut self) -> Vec<Ins> {
        let key = self.refer(Ref::New("java/lang/Object".into()));
        let mut code = vec![Const(1), self.refer(Ref::NewArray("[J".into())), SetLocal(5)];
        code.extend([Local(5), Const(0), LocalWide(1), PutElement(Element::Wide), key, SetLocal(4), Local(4)]);
        code.extend([Local(5), Const(-1), Const(0), Const(0), Report, Local(4), NextTold, Pop(1)]);
        code.extend([Local(4), Local(3), self.semeru_info(), ReturnValue]);
        code
    }

    /// Of these threads, or all if that is null: with their monitors, with their locks, and with so many frames.
    fn thread_infos(&mut self, ids: Ins, with: [Ins; 2], most: Ins) -> Vec<Ins> {
        let (new, info) = (self.refer(Ref::NewArray(format!("[L{INFO};"))), self.semeru_info());
        let mut code = Code::new(&[self.refer(Ref::New("java/lang/Object".into())), SetLocal(5), Local(5), ids]);
        code.add(&[Const(-1)]).add(&with).add(&[Report, Local(5), NextTold, SetLocal(6)]);
        code.add(&[Local(6), new, SetLocal(7), Const(0), SetLocal(8)]).mark(0);
        code.add(&[Local(8), Local(6), IfTwo(self::If::Ge, label(1)), Local(7), Local(8), Local(5), most, info]);
        code.add(&[PutElement(Element::Reference), Inc(8, 1), Goto(label(0))]);
        code.mark(1).add(&[Local(7), ReturnValue]).end()
    }

    /// Calls the method that makes one of what the first operand keeps, with so many frames as the second says; or null if
    /// there is no such thread.
    fn semeru_info(&mut self) -> Ins {
        let name = "OpenJ9's word of a thread";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        const NATIVE: u16 = 16;
        const MOST: u16 = 17;
        const STATE: u16 = 18;
        const N: u16 = 19;
        const MONITORS: u16 = 20;
        const LOCKS: u16 = 21;
        const AT: u16 = 22;
        let reference = GetElement(Element::Reference);
        let mut code = Code::new(&[Local(1), SetLocal(MOST)]);
        self.reads_thread_info(&mut code);
        // In the order of `Thread.State`, by the first of JVMTI's bits that is there.
        code.add(&[Const(1), SetLocal(STATE)]);
        for (n, (bit, state)) in (20..).zip([(4, 1), (0x400, 2), (0x10, 3), (0x20, 4), (2, 5)]) {
            code.add(&[Local(2), Const(bit), Do(Ty::Int, self::Do::And), If(self::If::Eq, label(n))]);
            code.add(&[Const(state), SetLocal(STATE), Goto(label(30))]).mark(n);
        }
        code.add(&[Local(2), Const(1), Do(Ty::Int, self::Do::And), If(self::If::Ne, label(30))]);
        code.add(&[Const(0), SetLocal(STATE)]).mark(30);
        let frame = "java/lang/StackTraceElement";
        code.add(&[Local(8), If(self::If::Ne, label(31)), Const(0), self.refer(Ref::NewArray(FRAMES.into()))]);
        code.add(&[SetLocal(8)]).mark(31).add(&[Const(0), SetLocal(NATIVE), Local(8), Length]);
        code.add(&[If(self::If::Eq, label(32)), Local(8), Const(0), reference]);
        code.add(&[self.refer(call(VIRTUAL, frame, "isNativeMethod()Z")), SetLocal(NATIVE)]).mark(32);

        code.add(&[Local(10), Length, self.refer(Ref::NewArray(format!("[L{MONITOR};")))]);
        code.add(&[SetLocal(MONITORS), Const(0), SetLocal(N)]).mark(33);
        code.add(&[Local(N), Local(10), Length, IfTwo(self::If::Ge, label(36)), Local(11), Local(N)]);
        code.add(&[GetElement(Element::Int), SetLocal(AT), Local(MONITORS), Local(N)]);
        code.add(&[self.refer(Ref::New(MONITOR.into())), Dup(1, 0), Local(10), Local(N), reference]);
        code.add(&[self.refer(call(VIRTUAL, "java/lang/Object", "getClass()Ljava/lang/Class;"))]);
        code.add(&[self.refer(call(VIRTUAL, "java/lang/Class", &format!("getName(){TEXT}")))]);
        code.add(&[Local(10), Local(N), reference, IdentityHash, Local(AT)]);
        code.add(&[Local(AT), If(self::If::Lt, label(34)), Local(8), Local(AT), reference, Goto(label(35))]).mark(34);
        code.add(&[Const(0)]).mark(35);
        code.add(&[self.refer(call(SPECIAL, MONITOR, &format!("<init>({TEXT}IIL{frame};)V")))]);
        code.add(&[PutElement(Element::Reference), Inc(N, 1), Goto(label(33))]).mark(36);

        code.add(&[Local(13), Length, self.refer(Ref::NewArray(format!("[L{LOCK};"))), SetLocal(LOCKS)]);
        code.add(&[Const(0), SetLocal(N)]).mark(37);
        code.add(&[Local(N), Local(13), Length, IfTwo(self::If::Ge, label(38)), Local(LOCKS), Local(N)]);
        code.add(&[self.refer(Ref::New(LOCK.into())), Dup(1, 0), Local(13), Local(N), reference]);
        code.add(&[self.refer(call(SPECIAL, LOCK, "<init>(Ljava/lang/Object;)V"))]);
        code.add(&[PutElement(Element::Reference), Inc(N, 1), Goto(label(37))]).mark(38);

        code.add(&[Local(8), Length, Local(MOST), IfTwo(self::If::Le, label(39)), Local(8), Local(MOST)]);
        let copy = "copyOf([Ljava/lang/Object;I)[Ljava/lang/Object;";
        code.add(&[self.refer(call(STATICALLY, "java/util/Arrays", copy)), self.refer(Ref::Cast(FRAMES.into()))]);
        code.add(&[SetLocal(8)]).mark(39);
        let init = format!("<init>(L{THREAD};JIZZJJJJ{FRAMES}Ljava/lang/Object;L{THREAD};[L{MONITOR};[L{LOCK};)V");
        code.add(&[self.refer(Ref::New(INFO.into())), Dup(1, 0), Local(1)]);
        // Simple: the kernel's number of it isn't told. The library has -1 for that.
        code.add(&[ConstWide(-1), Local(STATE), Const(0), Local(NATIVE)]);
        for count in [5, 14, 6, 15] {
            code.add(&[Local(count), Convert(Ty::Int, Ty::Long)]);
        }
        code.add(&[Local(8), Local(3), Local(4), Local(MONITORS), Local(LOCKS)]);
        code.add(&[self.refer(call(SPECIAL, INFO, &init)), ReturnValue]);
        Call(self.made(name, 2, 23, code.end()))
    }
}
