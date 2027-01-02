//! Native methods of Android's class library beside the large groups, which have files of their own.

use super::members::Wants;
use crate::jvm::intrinsics::numbers::Calculation as Kind;
use crate::jvm::link::{call, types, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::files::{label, Code, DESCRIPTOR, IO_EXCEPTION};
use crate::jvm::native::sys::Sys as Call_;
use crate::jvm::{Do, Element, If, Ins, Jvm, Ref, Ty};
use crate::memory::Order;
use determino_base::strict_math::Function;
use Ins::*;

const AND: Ins = Do(Ty::Int, self::Do::And);
const ADD: Ins = Do(Ty::Int, self::Do::Add);
const PLAIN: Order = Order::Plain;

/// A number on top, with its bytes the other way around.
fn swaps(e: Element) -> Ins {
    Calculate(
        match e {
            Element::Char => Kind::ReverseBytesChar,
            Element::Short => Kind::ReverseBytesShort,
            Element::Int => Kind::ReverseBytesInt,
            _ => Kind::ReverseBytesLong,
        },
        false,
    )
}

/// Any number of it: how many slots it has.
fn is_wide(e: Element) -> bool {
    e == Element::Wide
}

/// Where the system's own libraries are.
const LIBRARIES: [&str; 5] = [
    "/apex/com.android.art/lib64/",
    "/apex/com.android.i18n/lib64/",
    "/apex/com.android.conscrypt/lib64/",
    "/system/lib64/",
    "/apex/com.android.runtime/lib64/",
];

impl Jvm {
    pub(crate) fn art_rest(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let (name, takes) = method.split_once('(')?;
        let mut code = Code::new(&[]);
        Some(match (class, name) {
            ("java/io/UnixFileSystem", "getBooleanAttributes0") => {
                let bytes = self.bytes_of_text();
                code.add(&[Local(1), bytes]);
                Jvm::kind_of_file(code)
            }
            // It follows links as it goes, and so does the one of OpenJDK's.
            ("java/io/UnixFileSystem", "canonicalize0") if takes.starts_with("Ljava/lang/String;Z") => {
                return self.native_of(class, "canonicalize0(Ljava/lang/String;)Ljava/lang/String;")
            }
            ("java/util/zip/CRC32", "updateBytes0" | "updateByteBuffer0") => {
                return self.art_zip(class, &method.replacen("0(", "(", 1))
            }
            ("java/lang/Character", "codePointOfImpl") => {
                // Simple: by ICU's Java classes.
                let of =
                    self.refer(call(STATICALLY, "android/icu/lang/UCharacter", "getCharFromName(Ljava/lang/String;)I"));
                vec![Local(0), of, ReturnValue]
            }
            ("java/lang/Math" | "java/lang/StrictMath", _) => {
                let f = match method {
                    "cbrt(D)D" => Function::Cbrt,
                    "exp(D)D" => Function::Exp,
                    "pow(DD)D" if class == "java/lang/Math" => Function::PowOfC,
                    "pow(DD)D" => Function::Pow,
                    "hypot(DD)D" => Function::Hypot,
                    _ => Function::named(method)?,
                };
                let first: &[Ins] = &[LocalWide(0), LocalWide(2)];
                [&first[..f.takes()], &[Exact(f), ReturnWide]].concat()
            }
            // Only for the system's log, which no program reads.
            ("java/lang/System", "log") | ("com/android/i18n/util/Log", "log") => vec![Return],
            ("java/lang/Object", "identityHashCodeNative") => vec![Local(0), IdentityHash, ReturnValue],
            // Also of the classes above it, if it is asked so.
            ("java/io/ObjectStreamClass", "hasStaticInitializer") => {
                code.add(&[Local(0), InitClass]).mark(0);
                code.add(&[Local(0), AboutClass(crate::jvm::About::HasInitializer), If(self::If::Eq, label(1))]);
                code.add(&[Const(1), ReturnValue]).mark(1);
                code.add(&[Local(1), If(self::If::Eq, label(2)), Local(0), Superclass, SetLocal(0), Local(0)]);
                code.add(&[If(self::If::Ne, label(0))]).mark(2).add(&[Const(0), ReturnValue]).end()
            }
            ("java/io/ObjectOutputStream", "floatsToBytes") => self.numbers_to_bytes(Element::Int),
            ("java/io/ObjectOutputStream", "doublesToBytes") => self.numbers_to_bytes(Element::Wide),
            ("java/io/ObjectInputStream", "bytesToFloats") => self.bytes_to_numbers(Element::Int),
            ("java/io/ObjectInputStream", "bytesToDoubles") => self.bytes_to_numbers(Element::Wide),
            ("java/lang/Class", "getEnclosingMethodNative" | "getEnclosingConstructorNative") => {
                // It asks for the class around it first.
                let constructor = name == "getEnclosingConstructorNative";
                vec![Local(0), AboutClass(crate::jvm::About::EnclosingMember { constructor }), ReturnValue]
            }
            ("java/lang/reflect/Constructor", "newInstanceFromSerialization") => {
                // The constructor of the one class, on an object of the other.
                code.add(&[Local(1), InitClass, Local(1), NewOfClass, SetLocal(2), Local(2), Local(0), Const(0)]);
                code.add(&[Wanted(Wants::Begins), Local(2), ReturnValue]).end()
            }
            ("java/lang/Runtime", "nativeExit") => vec![Local(0), Sys(Call_::End), Return],
            ("java/lang/Runtime", "maxMemory") => vec![ConstWide(self.heap_limit() as i64), ReturnWide],
            ("java/lang/Runtime", "totalMemory") => vec![Debugs(super::debug::Debugs::Heap), ReturnWide],
            ("java/lang/Runtime", "freeMemory") => {
                vec![Debugs(super::debug::Debugs::Heap), Used, Do(Ty::Long, self::Do::Sub), ReturnWide]
            }
            ("java/lang/Runtime", "nativeGc") => return self.art_collector(name),
            ("java/lang/Runtime", "nativeLoad") => {
                // The system's own count as loaded: their methods are here, or stop by name. No library of a program's own can
                // run; one that isn't there is told of as Android's linker does it.
                let bytes = self.bytes_of_text();
                let joins =
                    self.refer(call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;"));
                let [before, after] =
                    ["dlopen failed: library \"", "\" not found"].map(|t| self.refer(Ref::Text(t.into())));
                let there = self.unmodelled("a native library loaded on Android");
                for (i, folder) in LIBRARIES.iter().enumerate() {
                    let (next, folder) = (i as u32 + 1, self.refer(Ref::Text((*folder).into())));
                    code.add(&[folder, Local(0), joins, bytes, Sys(Call_::Stat { path: true })]);
                    code.add(&[If(self::If::Lt, label(next)), Const(0), ReturnValue]).mark(next);
                }
                code.add(&[Local(0), bytes, Sys(Call_::Stat { path: true }), If(self::If::Lt, label(0)), there])
                    .mark(0);
                code.add(&[before, Local(0), joins, after, joins, ReturnValue]).end()
            }
            ("java/lang/ref/FinalizerReference", "getReferent") => {
                return self.native_of("java/lang/ref/Reference", method);
            }
            ("java/lang/ref/FinalizerReference", "makeCircularListIfUnenqueued") => {
                let (get, put) = ("pendingNext", "Ljava/lang/ref/Reference;");
                let next = self.get("java/lang/ref/Reference", get, put);
                // Who waits for a finalizer needs the threads that run it.
                let threads = self.collectors_threads();
                code.add(&[threads, Local(0), next, If(self::If::Eq, label(0)), Const(0), ReturnValue]).mark(0);
                code.add(&[Local(0), Local(0), self.put("java/lang/ref/Reference", get, put), Const(1), ReturnValue]);
                code.end()
            }
            ("java/lang/StackStreamFactory", "nativeGetStackAnchor") => {
                code.add(&[self.refer(Ref::New("java/lang/Object".into())), SetLocal(0), Local(0), Trace, Pop(1)]);
                code.add(&[Local(0), ReturnValue]).end()
            }
            // The mode (a long), the trace, where in it, how many, and from which place of which array.
            ("java/lang/StackStreamFactory", "nativeFetchStackFrameInfo") => {
                const ONLY_CLASSES: i64 = 2;
                code.add(&[Local(5), Local(4), Local(0), Const(ONLY_CLASSES), Do(Ty::Int, self::Do::And), Local(6)]);
                code.add(&[Local(2), Local(3), WalkedFrames, ReturnValue]).end()
            }
            // The program, its arguments and how many, the environment and how many, the directory, the descriptors and
            // whether errors go where the output does.
            ("java/lang/UNIXProcess", "forkAndExec") => {
                let forks = self.as_elsewhere("java/lang/ProcessImpl", "forkAndExec(I[B[B[BI[BI[B[IZ)I", 11);
                vec![Local(0), Const(0), Const(0)]
                    .into_iter()
                    .chain((1..9).map(Local))
                    .chain([forks, ReturnValue])
                    .collect()
            }
            ("java/lang/UNIXProcess", "waitForProcessExit") => {
                code.add(&[Local(1), Const(1), Sys(Call_::WaitFor), SetLocal(2), Local(2)]);
                code.add(&[If(self::If::Ge, label(0)), Const(0), SetLocal(2)]).mark(0);
                code.add(&[Local(2), ReturnValue]).end()
            }
            ("java/lang/UNIXProcess", "destroyProcess") => {
                const TERMINATE: i64 = 15;
                vec![Local(0), Const(TERMINATE), Sys(Call_::Signals), Pop(1), Return]
            }
            ("java/lang/UNIXProcess", "initIDs") => vec![Return],
            ("dalvik/system/VMStack", "getThreadStackTrace") => {
                let trace = Call(self.trace_of_thread());
                vec![Local(0), Const(0), Const(0), trace, ReturnValue]
            }
            ("dalvik/system/VMStack", "fillStackTraceElements") => {
                // As many as there are and as have room.
                let trace = Call(self.trace_of_thread());
                code.add(&[Local(0), Const(0), Const(0), trace, SetLocal(2), Const(0), SetLocal(3)]);
                code.add(&[Local(2), If(self::If::Eq, label(1))]).mark(0);
                code.add(&[Local(3), Local(2), Length, IfTwo(self::If::Ge, label(1)), Local(3), Local(1), Length]);
                code.add(&[IfTwo(self::If::Ge, label(1)), Local(1), Local(3), Local(2), Local(3)]);
                code.add(&[GetElement(Element::Reference), PutElement(Element::Reference), Inc(3, 1)]);
                code.add(&[Goto(label(0))]).mark(1).add(&[Local(3), ReturnValue]).end()
            }
            ("dalvik/system/VMRuntime", _) => return self.art_heap(name).or_else(|| self.art_tools(class, method)),
            ("libcore/io/Memory" | "com/android/i18n/timezone/internal/Memory", _) => {
                return self.art_memory(name, takes)
            }
            ("libcore/icu/ICU", "getCldrVersion") | ("com/android/icu/util/Icu4cMetadata", "getCldrVersion") => {
                self.says("48.0")
            }
            ("libcore/icu/ICU", "getIcuVersion") | ("com/android/icu/util/Icu4cMetadata", "getIcuVersion") => {
                self.says("78.3")
            }
            ("com/android/icu/util/Icu4cMetadata" | "libcore/icu/ICU", "getUnicodeVersion") => self.says("17.0"),
            ("com/android/icu/util/Icu4cMetadata", "getTzdbVersion") => self.says("2026c"),
            ("java/nio/MappedByteBuffer", "force0") => {
                let after = " (msync with parameter MS_SYNC failed)";
                let io = self.throw_io_with(IO_EXCEPTION, after);
                code.add(&[LocalWide(2), LocalWide(4), Sys(Call_::SyncMapped)]).or(io, &[]).add(&[Return]).end()
            }
            ("java/nio/MappedByteBuffer", "load0") => vec![Return],
            ("java/nio/MappedByteBuffer", "isLoaded0") => vec![Const(1), ReturnValue],
            ("java/net/SocketInputStream", "socketRead0") => {
                let socket = "java/net/SocketException";
                let closed = Call(self.thrower(socket, Some("Socket closed".into())));
                let late = Call(self.thrower("java/net/SocketTimeoutException", Some("Read timed out".into())));
                let wrong = self.wrong_with_socket(true);
                let fd = self.get(DESCRIPTOR, "descriptor", "I");
                code.add(&[Local(1), If(self::If::Ne, label(0)), closed]).mark(0);
                code.add(&[Local(5), If(self::If::Eq, label(1)), Local(1), fd, Const(1), Local(5)]);
                code.add(&[Until(crate::jvm::instructions::Until::Poll), Sys(Call_::Poll)]).or(wrong, &[]);
                code.add(&[If(self::If::Ne, label(1)), late]).mark(1);
                code.add(&[Local(1), fd, Local(2), Local(3), Local(4), Sys(Call_::Read { at: false })]);
                code.or(wrong, &[]).add(&[ReturnValue]).end()
            }
            ("java/net/SocketOutputStream", "socketWrite0") => {
                // All of it, in as many calls as it takes.
                let closed = Call(self.thrower("java/net/SocketException", Some("Socket closed".into())));
                let wrong = self.wrong_with_socket(false);
                let fd = self.get(DESCRIPTOR, "descriptor", "I");
                code.add(&[Local(1), If(self::If::Ne, label(0)), closed]).mark(0);
                code.add(&[Local(4), If(self::If::Le, label(1))]);
                code.add(&[Local(1), fd, Local(2), Local(3), Local(4), Sys(Call_::Write { at: false })]).or(wrong, &[]);
                code.add(&[SetLocal(5), Local(3), Local(5), ADD, SetLocal(3), Local(4), Local(5)]);
                code.add(&[Do(Ty::Int, self::Do::Sub), SetLocal(4), Goto(label(0))]).mark(1).add(&[Return]).end()
            }
            _ => {
                return self
                    .art_locales(class, method)
                    .or_else(|| self.art_tools(class, method))
                    .or_else(|| self.nowhere_on_art(class, method))
            }
        })
    }

    /// Those that 17's library declares and none of its native libraries has.
    fn nowhere_on_art(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let name = method.split_once('(')?.0;
        matches!(
            (class, name),
            ("com/android/org/conscrypt/NativeCrypto", "SSL_marshal_ech_config" | "SSL_ECH_KEYS_marshal_retry_configs")
                | ("dalvik/system/NativeStart", "main" | "run")
                | ("java/lang/Package", "getSystemPackage0" | "getSystemPackages0")
                | ("java/util/TimeZone", "getSystemTimeZoneID")
                | ("sun/misc/Version", _)
        )
        .then(|| {
            let c = self.class_names[class];
            vec![Call(self.native_missing(c, &format!("{class}.{method}")))]
        })
    }

    /// Throws what a stream of a socket does for an error: that it was closed, for a number that leads nowhere or a wait that
    /// was ended; that the other end reset it; or the system's words.
    fn wrong_with_socket(&mut self, reads: bool) -> u32 {
        let name = format!("what a stream of a socket throws on Android, {reads}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let closed = Call(self.thrower("java/net/SocketException", Some("Socket closed".into())));
        let reset = Call(self.thrower("sun/net/ConnectionResetException", Some("Connection reset".into())));
        let text = Call(self.error_text(false));
        let number = crate::disk::system::number_of;
        let mut code = Code::new(&[]);
        // Who writes is told of a broken pipe as of any other error.
        let wrong = [("EBADF", closed), ("EINTR", closed), ("ECONNRESET", reset), ("EPIPE", reset)];
        for (i, (of, throws)) in wrong.into_iter().take(3 + reads as usize).enumerate() {
            code.add(&[Local(0), Const(-number(of)), IfTwo(self::If::Ne, label(i as u32)), throws]).mark(i as u32);
        }
        let class = "java/net/SocketException";
        code.add(&[self.refer(Ref::New(class.into())), Dup(1, 0), Local(0), text]);
        code.add(&[self.refer(call(SPECIAL, class, "<init>(Ljava/lang/String;)V")), Throw]);
        self.made(&name, 1, 1, code.end())
    }

    /// The other kinds of a NaN all become one; the first byte is the highest. Takes numbers, first, bytes, first, count.
    fn numbers_to_bytes(&mut self, e: Element) -> Vec<Ins> {
        let size = e.size() as i64;
        let (bits, load) = if is_wide(e) { (Kind::DoubleBits, LocalWide(5)) } else { (Kind::FloatBits, Local(5)) };
        let store = if is_wide(e) { SetLocalWide(5) } else { SetLocal(5) };
        let ty = if is_wide(e) { Ty::Long } else { Ty::Int };
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(4), If(self::If::Le, label(1)), Inc(4, -1), Local(0), Local(1)]);
        code.add(&[GetElement(e), Calculate(bits, false), store, Inc(1, 1)]);
        for i in 0..size {
            code.add(&[Local(2), Local(3), load, Const(8 * (size - 1 - i)), Do(ty, self::Do::Ushr)]);
            code.add(if is_wide(e) { &[Convert(Ty::Long, Ty::Int)] } else { &[] });
            code.add(&[PutElement(Element::Byte), Inc(3, 1)]);
        }
        code.add(&[Goto(label(0))]).mark(1).add(&[Return]).end()
    }

    /// The other way: bytes, first, numbers, first, count.
    fn bytes_to_numbers(&mut self, e: Element) -> Vec<Ins> {
        let (load, store) = if is_wide(e) { (LocalWide(5), SetLocalWide(5)) } else { (Local(5), SetLocal(5)) };
        let ty = if is_wide(e) { Ty::Long } else { Ty::Int };
        let mut code = Code::new(&[]);
        code.mark(0).add(&[Local(4), If(self::If::Le, label(1)), Inc(4, -1)]);
        code.add(if is_wide(e) { &[ConstWide(0), SetLocalWide(5)] } else { &[Const(0), SetLocal(5)] });
        for _ in 0..e.size() {
            code.add(&[load, Const(8), Do(ty, self::Do::Shl), Local(0), Local(1), GetElement(Element::Byte)]);
            code.add(&[Const(0xff), AND, Inc(1, 1)]);
            code.add(if is_wide(e) { &[Convert(Ty::Int, Ty::Long)] } else { &[] });
            code.add(&[Do(ty, self::Do::Or), store]);
        }
        code.add(&[Local(2), Local(3), load, PutElement(e), Inc(3, 1), Goto(label(0))]).mark(1).add(&[Return]).end()
    }

    /// What the runtime is told and asked beside the program. Simple: what only makes it faster or smaller does nothing.
    fn art_heap(&mut self, name: &str) -> Option<Vec<Ins>> {
        Some(match name {
            "addressOf" => {
                // Of an array, which doesn't move: that of its first element.
                let first = [Local(1), ClassOf, Scale { first: true }, Const(0), Do(Ty::Long, self::Do::Add)];
                [&[Local(1), Const(0)][..], &first, &[ReturnWide]].concat()
            }
            "getTargetHeapUtilization" => vec![Const(0.6f32.to_bits() as i32 as i64), ReturnValue],
            "getFinalizerTimeoutMs" => vec![ConstWide(10_000), ReturnWide],
            // Simple: nothing sets a property of the system, so each is what its asker says otherwise.
            "getSdkVersionNative" => vec![Local(0), ReturnValue],
            "getIntSystemProperty" => vec![Local(1), ReturnValue],
            "getSystemDaemonNiceness" => vec![Const(4), ReturnValue],
            "isArtTestRwFlagEnabled" => vec![Const(1), ReturnValue],
            "getFullGcCount" => vec![Debugs(super::debug::Debugs::Collections), Const(0), ReturnWide],
            "bootCompleted"
            | "clampGrowthLimit"
            | "clearGrowthLimit"
            | "notifyStartupCompleted"
            | "preloadDexCaches"
            | "registerAppInfo"
            | "registerSensitiveThread"
            | "requestHeapTrim"
            | "trimHeap"
            | "resetJitCounters"
            | "nativeSetTargetHeapUtilization"
            | "setDedupeHiddenApiWarnings"
            | "setDisabledCompatChangesNative"
            | "setHiddenApiAccessLogSamplingRate"
            | "setHiddenApiExemptions"
            | "setProcessDataDirectory"
            | "setProcessPackageName"
            | "setSystemDaemonThreadPriority"
            | "setTargetSdkVersionNative"
            | "updateProcessState" => vec![Return],
            _ => return self.art_collector(name),
        })
    }

    /// Memory outside the heap and arrays, one number after the other.
    fn art_memory(&mut self, name: &str, takes: &str) -> Option<Vec<Ins>> {
        let of = |d: &str| match d {
            "B" => Some(Element::Byte),
            "C" => Some(Element::Char),
            "S" => Some(Element::Short),
            "I" | "F" => Some(Element::Int),
            "J" | "D" => Some(Element::Wide),
            _ => None,
        };
        let all = format!("({takes}");
        let (takes, gives) = types(&all);
        let reads = name.starts_with("peek");
        // An access of this kind takes and gives one slot, and a number of two has a 0 above it elsewhere.
        let gets = |e: Element| [&[GetAt(e, PLAIN)][..], if is_wide(e) { &[Const(0)] } else { &[] }].concat();
        let puts = |e: Element| [if is_wide(e) { &[Pop(1)][..] } else { &[] }, &[PutAt(e, PLAIN)]].concat();
        let mut code = Code::new(&[]);
        let next = |local: u16, by: i64| {
            [LocalWide(local), Const(by), Const(0), Do(Ty::Long, self::Do::Add), SetLocalWide(local)]
        };
        Some(match name {
            // To an array or a buffer and an index, from others, and how many.
            "memmove" => {
                let copy = "copyMemory0(Ljava/lang/Object;JLjava/lang/Object;JJ)V";
                let copy = self.as_elsewhere("jdk/internal/misc/Unsafe", copy, 9);
                for (local, next) in [(0, 0), (2, 1)] {
                    self.place_of_bytes(&mut code, local, false);
                    // Within an array it is counted from where the object begins.
                    code.add(&[Local(local), If(self::If::Eq, label(next)), Local(local + 1)]);
                    code.add(&[
                        Const(self.first(Element::Byte) as i64),
                        Do(Ty::Int, self::Do::Add),
                        SetLocal(local + 1),
                    ]);
                    code.mark(next);
                }
                let places = [Local(2), Local(3), Const(0), Local(0), Local(1), Const(0), LocalWide(4)];
                code.add(&places).add(&[copy, Return]).end()
            }
            // An address, an array, the first there, how many, and whether the bytes are the other way around.
            _ if name.ends_with("Array") => {
                let e = of(takes.get(1)?.strip_prefix('[')?)?;
                let size = e.size() as i64;
                let swapped = e != Element::Byte;
                let at = [Const(0), Local(0)];
                code.mark(0).add(&[Local(4), If(self::If::Le, label(1)), Inc(4, -1)]);
                let put = if reads { [Local(2), Local(3)] } else { [at[0], at[1]] };
                code.add(&put);
                match reads {
                    true => code.add(&at).add(&gets(e)),
                    false => code.add(&[Local(2), Local(3), GetElement(e)]),
                };
                if swapped {
                    let after = label(if reads { 2 } else { 3 });
                    code.add(&[Local(5), If(self::If::Eq, after), swaps(e)]).mark(if reads { 2 } else { 3 });
                }
                code.add(&if reads { vec![PutElement(e)] } else { puts(e) }).add(&[Inc(3, 1)]).add(&next(0, size));
                code.add(&[Goto(label(0))]).mark(1).add(&[Return]).end()
            }
            _ if reads => {
                let e = of(gives)?;
                code.add(&[Const(0), Local(0)])
                    .add(&gets(e))
                    .add(&[if is_wide(e) { ReturnWide } else { ReturnValue }])
                    .end()
            }
            _ if name.starts_with("poke") => {
                let e = of(takes.get(1)?)?;
                vec![Const(0), Local(0), Local(2), PutAt(e, PLAIN), Return]
            }
            // An array of any numbers, its first and how many bytes; bytes, the first there; how large a number is, and
            // whether it is the other way around. Or the two arrays the other way.
            "unsafeBulkGet" | "unsafeBulkPut" => {
                let out = name == "unsafeBulkGet";
                let (bytes, first, numbers, index) = if out { (3, 4, 0, 1) } else { (0, 1, 3, 4) };
                for (n, e) in (0..).zip([Element::Byte, Element::Short, Element::Int, Element::Wide]) {
                    let (again, end, same) = (label(4 * n), label(4 * n + 1), label(4 * n + 2));
                    let size = e.size() as i64;
                    let offset = |array: u16, first: u16, scale: i64| {
                        [
                            Local(array),
                            Local(first),
                            Const(scale),
                            Do(Ty::Int, self::Do::Mul),
                            Local(array),
                            ClassOf,
                            Scale { first: true },
                            ADD,
                        ]
                    };
                    code.add(&[Local(5), Const(size), IfTwo(self::If::Ne, label(4 * n + 3))]).mark(4 * n);
                    code.add(&[Local(2), Const(size), IfTwo(self::If::Lt, end)]);
                    code.add(&[Local(2), Const(size), Do(Ty::Int, self::Do::Sub), SetLocal(2)]);
                    let (from, to) = (offset(bytes, first, 1), offset(numbers, index, size));
                    let (from, to) = if out { (from, to) } else { (to, from) };
                    code.add(&to).add(&from).add(&gets(e));
                    if size > 1 {
                        code.add(&[Local(6), If(self::If::Eq, same), swaps(e)]).mark(4 * n + 2);
                    }
                    code.add(&puts(e)).add(&[Inc(first, size as i16), Inc(index, 1), Goto(again)]);
                    code.mark(4 * n + 1).add(&[Return]).mark(4 * n + 3);
                }
                code.add(&[Return]).end()
            }
            _ => return None,
        })
    }
}
