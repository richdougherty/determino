//! The code behind `java.lang.management`.

use crate::jvm::limits::RAM;
use crate::jvm::link::{call, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Kernel;
use crate::jvm::{Do, Element, If, Ins, Jvm, Now, Ref, Ty};
use Ins::*;

impl Jvm {
    pub(super) fn management_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        if let Some(code) = self.notices_native(class, method) {
            return Some(code);
        }
        Some(match (class, method) {
            // The machine has this much; nothing here fills it.
            ("com/sun/management/internal/OperatingSystemImpl", "initialize0()V") => vec![Return],
            // Its heap may grow to its limit, and has addresses for all of it from the start; what is beside that is small.
            ("com/sun/management/internal/OperatingSystemImpl", "getCommittedVirtualMemorySize0()J") => {
                vec![ConstWide(self.heap_limit() as i64), ReturnWide]
            }
            ("com/sun/management/internal/OperatingSystemImpl", "getTotalMemorySize0()J") => {
                vec![ConstWide(RAM as i64), ReturnWide]
            }
            ("com/sun/management/internal/OperatingSystemImpl", "getFreeMemorySize0()J") => {
                vec![ConstWide(RAM as i64), Used, Do(Ty::Long, self::Do::Sub), ReturnWide]
            }
            // It has none.
            (
                "com/sun/management/internal/OperatingSystemImpl",
                "getTotalSwapSpaceSize0()J" | "getFreeSwapSpaceSize0()J",
            ) => vec![ConstWide(0), ReturnWide],
            // Nobody can ask it anything by `jcmd`.
            ("com/sun/management/internal/DiagnosticCommandImpl", "setNotificationEnabled(Z)V") => vec![Return],
            ("com/sun/management/internal/DiagnosticCommandImpl", "getDiagnosticCommands()[Ljava/lang/String;") => {
                vec![Const(0), self.refer(Ref::NewArray("[Ljava/lang/String;".into())), ReturnValue]
            }
            ("com/sun/management/internal/DiagnosticCommandImpl", m) if m.starts_with("getDiagnosticCommandInfo(") => {
                let infos = "[Lcom/sun/management/internal/DiagnosticCommandInfo;";
                vec![Const(0), self.refer(Ref::NewArray(infos.into())), ReturnValue]
            }
            ("sun/management/MemoryImpl", m) if m.starts_with("getMemoryPools0()") => self.memory_pools(),
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getUsage0()") => {
                self.of_pool(|jvm, pool| jvm.pool_usage(pool, Part))
            }
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getPeakUsage0()") => {
                self.of_pool(|jvm, pool| jvm.pool_usage(pool, MostOfPart))
            }
            ("sun/management/MemoryPoolImpl", "resetPeakUsage0()V") => self.of_pool(|_, pool| match pool.holds {
                Some(holds) => vec![MostAnew(holds), Return],
                None => vec![Return],
            }),
            // Null: nobody collects there.
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getCollectionUsage0()") => {
                self.of_pool(|jvm, pool| match pool.holds {
                    Some(_) => jvm.pool_usage(pool, Left),
                    None => vec![Const(0), ReturnValue],
                })
            }
            ("sun/management/MemoryPoolImpl", m) if m.starts_with("getMemoryManagers0()") => {
                self.of_pool(|jvm, pool| {
                    let its = jvm.managers_of(pool);
                    jvm.picks_beans("getMemoryManagers", "java/lang/management/MemoryManagerMXBean", &its)
                })
            }
            ("sun/management/MemoryManagerImpl", m) if m.starts_with("getMemoryPools0()") => {
                let all = self.pools();
                self.of_manager(|jvm, manager| {
                    let is_its = |p: &usize| manager.pools.contains(&all[*p].name);
                    let places: Vec<_> = (0..all.len()).filter(is_its).collect();
                    jvm.picks_beans("getMemoryPools", "java/lang/management/MemoryPoolMXBean", &places)
                })
            }
            ("sun/management/GarbageCollectorImpl", "getCollectionCount()J") => self.of_manager(|_, manager| {
                let each = manager.counts.unwrap_or(0) as i64;
                vec![Collections, ConstWide(each), Do(Ty::Long, self::Do::Mul), ReturnWide]
            }),
            // It is one step here, however much there is.
            ("sun/management/GarbageCollectorImpl", "getCollectionTime()J") => vec![ConstWide(0), ReturnWide],
            ("com/sun/management/internal/Flag", "initialize()V") => vec![Return],
            ("com/sun/management/internal/Flag", "getInternalFlagCount()I") => {
                vec![Const(self.how_many_options()), ReturnValue]
            }
            ("com/sun/management/internal/Flag", m) if m.starts_with("getFlags([Ljava/lang/String;[L") => {
                self.finds_options()
            }
            ("com/sun/management/internal/Flag", m) if m.starts_with("set") => {
                self.sets_option(m.split("Value(").next()?.strip_prefix("set")?)
            }
            ("sun/management/MemoryImpl", m) if m.starts_with("getMemoryManagers0()") => self.memory_managers(),
            ("sun/management/MemoryImpl", "getMemoryUsage0(Z)Ljava/lang/management/MemoryUsage;") => {
                self.memory_usage(&[], Used)
            }
            ("sun/management/ThreadImpl", "getThreads()[Ljava/lang/Thread;") => {
                self.native("java/lang/Thread.getThreads()[Ljava/lang/Thread;")?
            }
            ("jdk/internal/vm/ThreadSnapshot", m) if m.starts_with("create(") => self.thread_snapshot(),
            ("sun/management/ClassLoadingImpl", "setVerboseClass(Z)V") => self.sets_verbose(0),
            ("sun/management/MemoryImpl", "setVerboseGC(Z)V") => self.sets_verbose(1),
            ("sun/management/ThreadImpl", m) => return self.thread_native(m),
            // Those that the kernel lets a process have, and what it has.
            ("com/sun/management/internal/OperatingSystemImpl", "getMaxFileDescriptorCount0()J") => {
                vec![MostOpen, Const(0), ReturnWide]
            }
            ("com/sun/management/internal/OperatingSystemImpl", "getProcessCpuTime0()J") => {
                vec![ConstWide(-1), Spent { bytes: false }, ReturnWide]
            }
            // How busy it is isn't measured. The beans may say so by a number below zero.
            (
                "com/sun/management/internal/OperatingSystemImpl",
                "getProcessCpuLoad0()D" | "getCpuLoad0()D" | "getSingleCpuLoad0(I)D",
            ) => vec![ConstWide((-1f64).to_bits() as i64), ReturnWide],
            ("com/sun/management/internal/OperatingSystemImpl", "getOpenFileDescriptorCount0()J") => {
                vec![OpenNumbers, Const(0), ReturnWide]
            }
            // For how long, in milliseconds, nobody has looked for objects that can go: RMI asks, and then collects. Simple:
            // since the JVM began.
            ("sun/rmi/transport/GC", "maxObjectInspectionAge()J") => {
                self.native("sun/management/VMManagementImpl.getUptime0()J")?
            }
            ("sun/management/VMManagementImpl", m) => {
                let yes = |yes: bool| vec![Const(yes as i64), ReturnValue];
                match m {
                    "getVersion0()Ljava/lang/String;" => {
                        vec![self.refer(Ref::Text(self.version.management.into())), ReturnValue]
                    }
                    // HotSpot has all of them. What isn't here stops when it is asked for.
                    "initOptionalSupportFields()V" => {
                        let mut code = vec![];
                        for name in [
                            "compTimeMonitoringSupport",
                            "threadContentionMonitoringSupport",
                            "currentThreadCpuTimeSupport",
                            "otherThreadCpuTimeSupport",
                            "objectMonitorUsageSupport",
                            "synchronizerUsageSupport",
                            "threadAllocatedMemorySupport",
                            "remoteDiagnosticCommandsSupport",
                        ] {
                            code.extend([Const(1), self.field_of(0xb3, class, name, "Z")]);
                        }
                        code.push(Return);
                        code
                    }
                    "isThreadCpuTimeEnabled()Z" | "isThreadAllocatedMemoryEnabled()Z" => yes(true),
                    // It keeps no record of a run for the next one.
                    "endAOTRecording()Z" => yes(false),
                    "isThreadContentionMonitoringEnabled()Z" | "getVerboseClass()Z" | "getVerboseGC()Z" => yes(false),
                    "getProcessId()I" => vec![Sys(Kernel::Me), ReturnValue],
                    "getStartupTime()J" => vec![Sys(Kernel::Me), Sys(Kernel::Since), Const(0), ReturnWide],
                    "getUptime0()J" => {
                        let since = [Sys(Kernel::Me), Sys(Kernel::Since), Const(0), Do(Ty::Long, self::Do::Sub)];
                        [&[Now(self::Now::Millis), Const(0)][..], &since, &[ReturnWide]].concat()
                    }
                    // A compiler's work takes no time of its own here.
                    "getTotalCompileTime()J" | "getTotalGcCpuTime()J" => vec![ConstWide(0), ReturnWide],
                    "getTotalClassCount()J" => vec![ClassesLoaded(false), ReturnWide],
                    "getUnloadedClassCount()J" => vec![ClassesLoaded(true), ReturnWide],
                    // Those of the program and of the JDK's; HotSpot has some more of its own.
                    "getTotalThreadCount()J" => vec![ThreadsBegun, ReturnWide],
                    "getLiveThreadCount()I" => {
                        vec![self.all_threads(), Length, ReturnValue]
                    }
                    "getPeakThreadCount()I" => {
                        let live = [self.all_threads(), Length];
                        let mut code = Code::new(&live);
                        code.add(&[SetLocal(1), Peak, Local(1), IfTwo(self::If::Gt, label(0)), Local(1), ReturnValue]);
                        code.mark(0).add(&[Peak, ReturnValue]).end()
                    }
                    "getDaemonThreadCount()I" => {
                        let is = self.refer(call(VIRTUAL, "java/lang/Thread", "isDaemon()Z"));
                        let all = self.all_threads();
                        let mut code = Code::new(&[all, SetLocal(1), Const(0), SetLocal(2), Const(0), SetLocal(3)]);
                        code.mark(0).add(&[Local(2), Local(1), Length, IfTwo(self::If::Ge, label(1)), Local(3)]);
                        code.add(&[Local(1), Local(2), GetElement(Element::Reference), is]);
                        code.add(&[Do(Ty::Int, self::Do::Add), SetLocal(3), Inc(2, 1), Goto(label(0))]);
                        code.mark(1).add(&[Local(3), ReturnValue]).end()
                    }
                    "getAvailableProcessors()I" => self.native("java/lang/Runtime.availableProcessors()I")?,
                    // Null if there are none.
                    "getVmArguments0()[Ljava/lang/String;" => self.arguments_of_the_jvm(),
                    _ => return None,
                }
            }
            _ => return None,
        })
    }

    /// The options that it was started with. Null if there are none.
    pub(super) fn arguments_of_the_jvm(&mut self) -> Vec<Ins> {
        if self.given.is_empty() {
            return vec![Const(0), ReturnValue];
        }
        let all = self.given.clone();
        let all: Vec<_> = (0..).zip(all.iter().map(String::as_str)).collect();
        self.texts(all.len() as i64, &all)
    }
}
