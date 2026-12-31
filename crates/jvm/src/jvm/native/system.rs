//! The code of `System`, `Runtime` and what else asks about the JVM and the machine that it runs on, and of processes.

use crate::disk::system::System;
use crate::guest::calls::{KILL, TERMINATE};
use crate::jvm::classfile::Const as Constant;
use crate::jvm::layout::Width;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::sys::Sys as Kernel;
use crate::jvm::native::*;
use crate::jvm::{Do, Element, If, Ins, Jvm, Now, Ref, Ty};
use crate::memory::width::ByteOrder;
use crate::memory::Order;
use determino_base::locales::Locale;
use determino_base::zones::Zone;
use std::collections::BTreeMap;
use Ins::*;

impl Jvm {
    /// What the variable `TZ` says, as the JDK looks for it among its zones.
    fn zone_named(&self) -> Option<String> {
        let name = self.environment.iter().find_map(|e| e.strip_prefix("TZ=")).filter(|z| !z.is_empty())?;
        let name = name.strip_prefix(':').unwrap_or(name);
        (!self.system.is_windows()).then(|| name.strip_prefix("posix/").unwrap_or(name).into())
    }

    /// What the variables say of the language and the letters. Without any it is as with `C.UTF-8`.
    fn locales(&self) -> Option<[Locale; 2]> {
        let value = |name: &str| {
            self.environment.iter().find_map(|e| e.strip_prefix(name)?.strip_prefix('=')).map(String::from)
        };
        Locale::of(value).filter(|_| self.system == System::Linux)
    }

    /// The system's name for the letters in which it is spoken to.
    pub(crate) fn letters(&self) -> String {
        let of_variables = self.locales().map(|l| l[1].letters.to_string());
        of_variables.or_else(|| self.here.get("native_encoding").cloned()).unwrap_or("UTF-8".into())
    }

    /// Those letters, if a String's `getBytes()` wouldn't use them.
    pub(super) fn other_letters(&self) -> Option<&'static str> {
        let letters = self.locales().map_or("UTF-8", |l| l[1].letters);
        let default = self.options.iter().any(|(name, _)| name == "file.encoding");
        (letters != "UTF-8" || default && !self.system.is_windows()).then_some(letters)
    }

    /// The zone that it spells out.
    pub(crate) fn zone(&self) -> Option<Zone> {
        Zone::read(&self.zone_named()?)
    }

    pub(super) fn system_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        Some(match (class, method) {
            ("java/lang/System", "nanoTime()J") if self.system.is_mac() => vec![Call(self.nanos_on_mac()), ReturnWide],
            ("java/lang/System", "nanoTime()J") => vec![Now(self::Now::Nanos), Const(0), ReturnWide],
            ("java/lang/System", "currentTimeMillis()J") => vec![Now(self::Now::Millis), Const(0), ReturnWide],
            ("jdk/internal/misc/VM", "getNanoTimeAdjustment(J)J") => {
                vec![Local(0), Now(self::Now::Since), Const(0), ReturnWide]
            }
            // The machine has no library of CUPS, and so no printers.
            ("sun/print/CUPSPrinter", "initIDs()Z") => vec![Const(0), ReturnValue],
            ("jdk/internal/misc/VM", "getuid()J" | "geteuid()J" | "getgid()J" | "getegid()J")
                if !self.system.is_windows() =>
            {
                let of = if method.ends_with("uid()J") { "user_id" } else { "group_id" };
                let number = self.here.get(of).and_then(|n| n.parse::<u32>().ok()).unwrap_or(0);
                vec![Const(number.into()), Const(0), ReturnWide]
            }
            ("java/lang/System", "identityHashCode(Ljava/lang/Object;)I") => self.hash_of_any(),
            // The machine has no /etc/localtime. Windows has zones of its own, whatever the variable says.
            ("java/util/TimeZone", "getSystemTimeZoneID(Ljava/lang/String;)Ljava/lang/String;") => {
                match self.zone_named().or(self.here.get("time_zone").cloned()) {
                    Some(zone) => vec![self.refer(Ref::Text(zone)), ReturnValue],
                    None => vec![Const(0), ReturnValue],
                }
            }
            ("java/util/TimeZone", "getSystemGMTOffsetID()Ljava/lang/String;") => {
                let shown = |seconds: i64| match seconds.abs() / 60 {
                    0 => "GMT".to_string(),
                    n => format!("GMT{}{:02}:{:02}", if seconds < 0 { '-' } else { '+' }, n / 60, n % 60),
                };
                let [usual, summer] = self.zone().map_or([0; 2], |z| z.offsets()).map(shown);
                let [usual, summer] = [usual, summer].map(|z| self.refer(Ref::Text(z)));
                let mut code = Code::new(&[Now(self::Now::Summer), If(self::If::Ne, label(0)), usual, ReturnValue]);
                code.mark(0).add(&[summer, ReturnValue]).end()
            }
            ("java/lang/System", "arraycopy(Ljava/lang/Object;ILjava/lang/Object;II)V") => self.array_copy(),
            ("java/lang/System", "setIn0(Ljava/io/InputStream;)V") => {
                vec![Local(0), self.field_of(0xb3, class, "in", "Ljava/io/InputStream;"), Return]
            }
            ("java/lang/System", "setOut0(Ljava/io/PrintStream;)V") => {
                vec![Local(0), self.field_of(0xb3, class, "out", "Ljava/io/PrintStream;"), Return]
            }
            ("java/lang/System", "setErr0(Ljava/io/PrintStream;)V") => {
                vec![Local(0), self.field_of(0xb3, class, "err", "Ljava/io/PrintStream;"), Return]
            }
            ("jdk/internal/util/SystemProps$Raw", "vmProperties()[Ljava/lang/String;") => {
                let (path, version) = (self.class_path.clone(), self.version.to_string());
                // What the JVM says of itself holds, whatever the command says. The JDK keeps its own library's words so.
                let mut options = self.options.clone();
                options.retain(|o| !self.flavour.keeps_property(&o.0));
                let there = |path: &str| path.split(':').map(|p| self.absolute(p)).collect::<Vec<_>>().join(";");
                let windows = [("java.home", there("/jdk")), ("sun.boot.library.path", there("/jdk/bin"))];
                let is_windows = self.system.is_windows();
                let path = if is_windows { there(&path) } else { path };
                let only_64 = |p: &&(&str, &str)| self.width == Width::Bits64 || p.0 != "java.vm.compressedOopsMode";
                let all = JVM_PROPERTIES.iter().filter(only_64).map(|p| {
                    match windows.iter().find(|w| is_windows && w.0 == p.0) {
                        Some(w) => (w.0, &*w.1),
                        None => *p,
                    }
                });
                let all = all.chain([("java.class.path", &*path)]);
                let all = all.chain([("java.vm.specification.version", &*version)]);
                // As HotSpot calls itself: programs look which JVM they are on.
                let bits = if self.width == Width::Bits64 { "64-Bit " } else { "" };
                let [whole_version, vendor] = self.build.clone();
                let own = [
                    ("java.library.path", self.library_path()),
                    ("java.vm.name", format!("OpenJDK {bits}Server VM")),
                    ("sun.management.compiler", format!("HotSpot {bits}Tiered Compilers")),
                    ("java.vm.version", whole_version),
                    ("java.vm.vendor", vendor),
                ];
                let of_flavour =
                    self.flavour.properties(&self.build[0], &self.released, &self.architecture, self.is_semeru);
                let is_not_said_again =
                    |p: &(&str, &str)| !of_flavour.iter().any(|o| o.0 == p.0) && !self.flavour.lacks(p.0);
                let all = all.chain(own.iter().map(|o| (o.0, &*o.1))).filter(is_not_said_again);
                let all = all.chain(of_flavour.iter().map(|o| (o.0, &*o.1)));
                let all = all.chain(options.iter().map(|o| (&*o.0, &*o.1)));
                // From the `java` command, as is `sun.java.command`, which comes later here.
                let all = all.chain([("sun.java.launcher", "SUN_STANDARD")]);
                let all = all.flat_map(|p| [p.0, p.1]).enumerate();
                let all: Vec<_> = all.map(|(i, t)| (i as i64, t)).collect();
                // A null after the last.
                self.texts(all.len() as i64 + 2, &all)
            }
            ("jdk/internal/util/SystemProps$Raw", "platformProperties()[Ljava/lang/String;") => {
                let architecture = self.architecture.clone();
                let bits = if self.width == Width::Bits32 { "32" } else { "64" };
                let own = match self.system {
                    System::Linux => &OF_LINUX[..],
                    System::Mac => &OF_MAC,
                    System::Windows => &OF_WINDOWS,
                };
                let all = PLATFORM_PROPERTIES.iter().copied().chain(own.iter().copied());
                let directory = self.directory.clone();
                let mut all: BTreeMap<_, _> =
                    all.chain([("os_arch", &*architecture), ("sun_arch_data_model", bits)]).collect();
                all.extend(match self.byte_order() {
                    ByteOrder::Little => [("sun_cpu_endian", "little"), ("sun_io_unicode_encoding", "UnicodeLittle")],
                    ByteOrder::Big => [("sun_cpu_endian", "big"), ("sun_io_unicode_encoding", "UnicodeBig")],
                });
                if !(self.system.is_windows() && directory == "/") {
                    all.insert("user_dir", &directory);
                }
                let locales = self.locales();
                if let Some([shown, of_letters]) = &locales {
                    for (kind, l) in [("display", shown), ("format", of_letters)] {
                        let [language, country, script] = match kind {
                            "display" => ["display_language", "display_country", "display_script"],
                            _ => ["format_language", "format_country", "format_script"],
                        };
                        all.insert(language, &l.language);
                        all.extend(l.country.iter().map(|c| (country, &**c)));
                        all.extend(l.script.map(|s| (script, s)));
                    }
                    const ENCODINGS: [&str; 6] = [
                        "native_encoding",
                        "file_encoding",
                        "stdin_encoding",
                        "stdout_encoding",
                        "stderr_encoding",
                        "sun_jnu_encoding",
                    ];
                    all.extend(ENCODINGS.map(|name| (name, of_letters.letters)));
                }
                let here = self.here.clone();
                all.extend(here.iter().map(|(name, says)| (&**name, &**says)));
                let raw = self.class_names.get(class).and_then(|c| self.classes[*c as usize].file.clone());
                let (mut texts, mut n) = (vec![], 0);
                for f in raw.iter().flat_map(|r| &r.fields) {
                    let Some(Ok(Constant::Int(at))) = f.constant.map(|k| raw.as_ref().expect("it has fields").get(k))
                    else {
                        continue;
                    };
                    if f.name == "FIXED_LENGTH" {
                        n = *at as i64;
                    }
                    let name = f.name.strip_prefix('_').and_then(|n| n.strip_suffix("_NDX"));
                    texts.extend(name.and_then(|n| all.get(n)).map(|t| (*at as i64, *t)));
                }
                self.texts(n, &texts)
            }
            // Counters that a tool outside the JVM could read: none does.
            ("jdk/internal/perf/Perf", "createLong(Ljava/lang/String;IIJ)Ljava/nio/ByteBuffer;") => {
                let make = "allocateDirect(I)Ljava/nio/ByteBuffer;";
                vec![Const(8), self.refer(call(STATICALLY, "java/nio/ByteBuffer", make)), ReturnValue]
            }
            // There are no hooks at the end but the JDK's own, and no logger to tell of it.
            ("java/lang/Shutdown", "beforeHalt()V" | "logRuntimeExit(I)V") => vec![Return],
            ("java/lang/Shutdown", "halt0(I)V") => vec![Local(0), Sys(crate::jvm::native::sys::Sys::End), Return],
            // HotSpot puts these there itself. The size of a page, and that numbers may lie across the ends of words.
            ("jdk/internal/misc/UnsafeConstants", "<clinit>()V") => {
                let (page, address) = (self.system.page(&self.architecture), self.width.address());
                let big = self.byte_order().is_big() as i64;
                let mut put = |name: &str, d: &str| self.field_of(0xb3, class, name, d);
                let sizes = [Const(address), put("ADDRESS_SIZE0", "I"), Const(page), put("PAGE_SIZE", "I")];
                let (across, end) = (put("UNALIGNED_ACCESS", "Z"), [Const(big), put("BIG_ENDIAN", "Z"), Return]);
                let mut hashes = vec![];
                if self.version.has_value_classes {
                    // A hash has 31 bits in an object's header, and 0 there says that it has none yet.
                    let mut put = |name: &str| self.field_of(0xb3, class, name, "I");
                    hashes = vec![Const(0x7fff_ffff), put("HASH_CODE_MASK"), Const(0), put("HASH_CODE_NO_HASH")];
                }
                [&sizes[..], &hashes, &[Const(1), across], &end].concat()
            }
            ("jdk/internal/misc/PreviewFeatures", "isPreviewEnabled()Z") => {
                vec![Const(self.choices.previews as i64), ReturnValue]
            }
            ("java/lang/ProcessImpl", "init()V") | ("java/net/DatagramPacket", "init()V") => vec![Return],
            ("java/lang/ProcessImpl", "forkAndExec(I[B[B[BI[BI[B[IZ)I") => self.forks(),
            ("java/lang/ProcessImpl", _) if self.system.is_windows() => return self.windows_process(method),
            ("java/lang/ProcessHandleImpl", "waitForProcessExit0(JZ)I") => self.waits_for_child(),
            ("java/lang/ProcessHandleImpl", "destroy0(JJZ)Z") => {
                // Windows has only the one that asks nobody.
                let ask = if self.system.is_windows() { KILL } else { TERMINATE };
                let (kill, terminate) = (Const(KILL as i64), Const(ask as i64));
                let mut code = Code::new(&[Local(0), Local(4), If(self::If::Ne, label(0)), terminate, Goto(label(1))]);
                code.mark(0).add(&[kill]).mark(1).add(&[Sys(Kernel::Signals), If(self::If::Lt, label(2))]);
                code.add(&[Const(1), ReturnValue]).mark(2).add(&[Const(0), ReturnValue]).end()
            }
            ("java/lang/ProcessHandleImpl", "initNative()V") => vec![Return],
            ("java/lang/ProcessHandleImpl", "getCurrentPid0()J") => vec![Sys(Kernel::Me), Const(0), ReturnWide],
            ("java/lang/ProcessHandleImpl", "isAlive0(J)J") => {
                vec![Local(0), Sys(Kernel::Since), Const(0), ReturnWide]
            }
            // Who was started by none has a parent of number 0, as in a container.
            ("java/lang/ProcessHandleImpl", "parent0(JJ)J") => {
                vec![Local(0), Sys(Kernel::Parent), Const(0), ReturnWide]
            }
            ("java/lang/ProcessHandleImpl", "getProcessPids0(J[J[J[J)I") => self.processes(),
            ("java/lang/ProcessHandleImpl$Info", "initIDs()V") => vec![Return],
            // There is no screen.
            ("sun/awt/PlatformGraphicsInfo", "isInAquaSession()Z") => vec![Const(0), ReturnValue],
            ("java/lang/ProcessHandleImpl$Info", "info0(J)V") => self.process_info(class),
            // Nobody sits before it.
            // Of 17: it has none.
            ("java/io/Console", "encoding()Ljava/lang/String;") => vec![Const(0), ReturnValue],
            // A bit for each of the three numbers.
            ("java/io/Console", "ttyStatus()I") => {
                let or = Do(Ty::Int, self::Do::Or);
                let bit = |n: i64| [Const(n), Sys(Kernel::IsTerminal), Const(n), Do(Ty::Int, self::Do::Shl)];
                [&bit(0)[..], &bit(1), &[or], &bit(2), &[or, ReturnValue]].concat()
            }
            ("java/io/Console", "istty()Z") => {
                let and = Do(Ty::Int, self::Do::And);
                vec![Const(0), Sys(Kernel::IsTerminal), Const(1), Sys(Kernel::IsTerminal), and, ReturnValue]
            }
            ("jdk/internal/io/JdkConsoleImpl", "echo(Z)Z") => {
                let io = self.throw_io("java/io/IOException");
                Code::new(&[Local(0), Sys(Kernel::Echo)]).or(io, &[]).add(&[ReturnValue]).end()
            }
            // No limits but the machine's own.
            ("jdk/internal/platform/CgroupMetrics", "isUseContainerSupport()Z") => vec![Const(0), ReturnValue],
            ("java/net/InetAddress" | "java/net/Inet4Address" | "java/net/Inet6Address", "init()V") => vec![Return],
            ("java/net/InetAddress", "isIPv4Available()Z") => vec![Const(1), ReturnValue],
            // Most kernels have IPv6 too, and this one may.
            ("java/net/InetAddress", "isIPv6Supported()Z") if self.ipv6 => {
                let property = self.refer(Ref::Text("java.net.preferIPv4Stack".into()));
                let is_set = self.refer(call(STATICALLY, "java/lang/Boolean", "getBoolean(Ljava/lang/String;)Z"));
                vec![property, is_set, Const(1), Do(Ty::Int, self::Do::Xor), ReturnValue]
            }
            ("java/net/InetAddress", "isIPv6Supported()Z") => vec![Const(0), ReturnValue],
            ("java/net/Inet4AddressImpl" | "java/net/Inet6AddressImpl", "getLocalHostName()Ljava/lang/String;") => {
                let init = self.refer(call(SPECIAL, "java/lang/String", "<init>([B)V"));
                let made = [self.refer(Ref::New("java/lang/String".into())), Dup(1, 0), Local(1), init, ReturnValue];
                [&[Sys(Kernel::Host), SetLocal(1)][..], &made].concat()
            }
            // As a JVM for a processor that the JDK has no linker for: `Linker.nativeLinker()` throws.
            ("jdk/internal/vm/ForeignLinkerSupport", "isSupported0()Z") => vec![Const(0), ReturnValue],
            ("java/lang/ProcessEnvironment", "environ()[[B") => self.environment_words(),
            // Random bytes are the kernel's: no provider of the JDK's comes in between. It keeps no algorithm's name.
            ("java/security/SecureRandom", "getDefaultPRNG(Z[B)V" | "setSeed([B)V") => vec![Return],
            ("java/security/SecureRandom", "nextBytes([B)V") => {
                vec![Local(1), Const(0), Local(1), Length, Sys(crate::jvm::native::sys::Sys::Random), Return]
            }
            ("jdk/internal/misc/Signal", "findSignal0(Ljava/lang/String;)I") => self.finds_signal(),
            ("jdk/internal/misc/Signal", "handle0(IJ)J") => {
                let mut code = Code::new(&[]);
                // The JVM's own, and one that nobody can say anything of. On macOS also a wrong address.
                let its_own: &[i64] =
                    if self.system.is_mac() { &[3, 4, 8, 9, 10, 11, 17] } else { &[3, 4, 8, 9, 11, 19] };
                for n in its_own {
                    code.add(&[Local(0), Const(*n), IfTwo(self::If::Eq, label(0))]);
                }
                code.add(&[Local(0), Local(1), Sys(Kernel::Heeds), Const(0), ReturnWide]).mark(0);
                code.add(&[ConstWide(-1), ReturnWide]).end()
            }
            ("jdk/internal/misc/Signal", "raise0(I)V") => {
                vec![Sys(Kernel::Me), Local(0), Sys(Kernel::Signals), Pop(1), Return]
            }
            ("java/lang/Runtime", "availableProcessors()I") => vec![Processors, ReturnValue],
            ("java/lang/Runtime", "maxMemory()J") if self.heap == 0 => {
                vec![ConstWide(self.heap_limit() as i64), ReturnWide]
            }
            // Simple: it has always as much more, also where the limit is near.
            ("java/lang/Runtime", "totalMemory()J") if self.heap == 0 => {
                vec![Used, ConstWide(SPARE), Do(Ty::Long, self::Do::Add), ReturnWide]
            }
            ("java/lang/Runtime", "freeMemory()J") if self.heap == 0 => vec![ConstWide(SPARE), ReturnWide],
            // Simple: the heap has its full size from the beginning.
            ("java/lang/Runtime", "maxMemory()J" | "totalMemory()J") if self.heap > 0 => {
                vec![ConstWide(self.heap as i64), ReturnWide]
            }
            ("java/lang/Runtime", "freeMemory()J") if self.heap > 0 => {
                vec![ConstWide(self.heap as i64), Used, Do(Ty::Long, self::Do::Sub), ReturnWide]
            }
            ("jdk/internal/misc/VM", "latestUserDefinedLoader0()Ljava/lang/ClassLoader;") => {
                let loader = "getClassLoader0()Ljava/lang/ClassLoader;";
                let loader = self.refer(call(VIRTUAL, "java/lang/Class", loader));
                vec![ProgramCalls, If(self::If::Ne, 4), Const(0), ReturnValue, ProgramCalls, loader, ReturnValue]
            }
            ("jdk/internal/misc/VM", "initialize()V") => vec![Return],
            ("jdk/internal/misc/VM", "getRuntimeArguments()[Ljava/lang/String;") => self.arguments_of_the_jvm(),
            ("jdk/internal/vm/vector/VectorSupport", "registerNatives()I") => vec![Const(0), ReturnValue],
            ("jdk/internal/vm/vector/VectorSupport", "getMaxLaneCount(Ljava/lang/Class;)I") => {
                vec![Local(0), Lanes, ReturnValue]
            }
            ("jdk/internal/vm/vector/VectorSupport", "getCPUFeatures()Ljava/lang/String;") => {
                let features = self.refer(Ref::Text(self.vector_features().into()));
                vec![features, ReturnValue]
            }
            // Ours: no JDK has it.
            ("Net", "send0(II[B)V") => vec![Local(0), Local(1), Local(2), Send, Return],
            ("Net", "receive0(I)[B") => vec![Local(0), Receive, ReturnValue],
            _ => return None,
        })
    }

    /// `System.nanoTime` as HotSpot has it on macOS: it never says less than it has said, to any thread. So whenever time
    /// has gone on it swaps in the new one, and that is a barrier.
    pub(super) fn nanos_on_mac(&mut self) -> u32 {
        let name = "the JVM's nanoTime";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let mut code = Code::new(&[Now(self::Now::Nanos), SetLocal(0)]);
        code.add(&[GetStatic(crate::jvm::collect::TIME, Order::Plain, Element::Wide), Pop(1), SetLocal(1)]);
        code.add(&[Local(0), Local(1), IfTwo(self::If::Gt, label(0)), Local(1), Const(0), ReturnWide]).mark(0);
        code.add(&[Local(1), Local(0), SwapTime, SetLocal(2), Local(2), Local(1), IfTwo(self::If::Eq, label(1))]);
        code.add(&[Local(2), Const(0), ReturnWide]).mark(1).add(&[Local(0), Const(0), ReturnWide]);
        self.made(name, 0, 3, code.end())
    }
}
