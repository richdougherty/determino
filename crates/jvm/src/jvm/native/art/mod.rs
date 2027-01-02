//! How Android's runtime starts, and the native methods of its own class library, as in Android 17. Those that it has under
//! the same name as OpenJDK's are where OpenJDK's are.

pub(crate) mod annotations;
pub mod bionic;
mod calls;
mod classes;
pub(crate) mod collect;
pub(crate) mod crypto;
pub(crate) mod debug;
pub(crate) mod expat;
mod handles;
pub(crate) mod letters;
mod linux;
mod loaders;
mod locales;
pub(crate) mod members;
pub(crate) mod method_handles;
mod mirrors;
mod nio;
pub(crate) mod proxies;
mod raw;
pub(crate) mod regex;
mod rest;
mod strings;
mod threads;
pub(crate) mod tools;

use crate::jvm::android::Letters as Of;
use crate::jvm::intrinsics::numbers::Calculation as Kind;
use crate::jvm::link::{call, SPECIAL, STATICALLY, VIRTUAL};
use crate::jvm::native::art::annotations::Whose;
use crate::jvm::native::files::{label, Code};
use crate::jvm::native::*;
use crate::jvm::{About, Do, Element, If, Ins, Jvm, Method, Ref, Ty};
use serde::{Deserialize, Serialize};
use Ins::*;

pub(super) const TEXT: &str = "java/lang/String";
const FACTORY: &str = "java/lang/StringFactory";
const RUNTIME: &str = "dalvik/system/VMRuntime";

/// What Linux on x86-64 and Android's C library have for the names in `OsConstants`. Simple: those of `sysconf`, and the
/// signals for real time, aren't here, and stay 0.
const CONSTANTS: &str = include_str!("constants.txt");
const OBJECT: &str = "Ljava/lang/Object;";
const ELEMENT: &str = "java/lang/StackTraceElement";
pub(super) const ERRNO: &str = "android/system/ErrnoException";
const LINUX: &str = "libcore/io/Linux";
const INNER: &str = "jdk/internal/misc/Unsafe";
const FIELD: &str = "java/lang/reflect/Field";
const EXECUTABLE: &str = "java/lang/reflect/Executable";

/// What a member of a class is asked, by its place in the class.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum Tell {
    FieldName,
    MethodName,
    Takes,
    Count,
    Gives,
    Throws,
    /// All of them; the one of a class that is asked for, or null; and whether there is that one.
    Annotations(Whose),
    Annotation(Whose),
    IsAnnotated(Whose),
    Signature(Whose),
    /// Of all arguments of a method, and of the one with this number.
    OfArguments,
    OfArgument,
    /// What a method of an annotation gives if nothing is said.
    Default,
    /// The names and flags of a method's arguments, if the file has them. Asks with the method.
    Parameters,
    /// Null, or the classes that its file tells of.
    Nest {
        host: bool,
    },
    Permitted,
    /// Of a record. Asks with the class of the array.
    OfRecord(OfRecord),
}

/// What a DEX file says of the parts of a record, each by the order of them.
#[derive(Clone, Copy, PartialEq, Eq, Debug, Serialize, Deserialize)]
pub enum OfRecord {
    Names,
    Types,
    Signatures,
    Visibilities,
    Annotations,
}

/// That somebody wanted to wake a thread before it was there.
const BEFORE: &str = "unparkedBeforeStart";
/// Has terminated, in what `status` has.
const TERMINATED: i64 = 2;

/// Methods that have Java code on Android, whose work the JVM does here all the same: they read what the runtime keeps in
/// fields of a Class or an object, which aren't filled here. No other may be replaced.
const IN_PLACE_OF_JAVAS: [&str; 22] = [
    "dalvik/system/DexFile.isBackedByOatFile()Z",
    "dalvik/system/DexFile.setTrusted()V",
    "java/lang/Class.getAccessFlags()I",
    "java/lang/Class.getClassLoader()Ljava/lang/ClassLoader;",
    "java/lang/Class.getComponentType()Ljava/lang/Class;",
    "java/lang/Class.getModifiers()I",
    "java/lang/Class.getSuperclass()Ljava/lang/Class;",
    "java/lang/Class.isArray()Z",
    "java/lang/Class.isAssignableFrom(Ljava/lang/Class;)Z",
    "java/lang/Class.isInstance(Ljava/lang/Object;)Z",
    "java/lang/Class.isInterface()Z",
    "java/lang/Class.isPrimitive()Z",
    "java/lang/Object.<init>()V",
    "java/lang/Object.getClass()Ljava/lang/Class;",
    "java/lang/Object.hashCode()I",
    "java/lang/Object.identityHashCode(Ljava/lang/Object;)I",
    "java/lang/System.identityHashCode(Ljava/lang/Object;)I",
    "java/lang/Throwable.fillInStackTrace()Ljava/lang/Throwable;",
    "java/lang/ref/FinalizerReference.finalizeAllEnqueued(J)V",
    "java/lang/reflect/Executable.getExceptionTypes()[Ljava/lang/Class;",
    "java/lang/Object.clone()Ljava/lang/Object;",
    "java/lang/SecurityManager.getClassContext()[Ljava/lang/Class;",
];

impl Jvm {
    /// On Android a method that has Java code runs that, whatever a native method of another class library by its name does.
    pub(crate) fn runs_itself(&self, m: &Method) -> bool {
        self.flavour == Flavour::Art
            && m.flags & 0x100 == 0
            && m.member.is_some()
            && !IN_PLACE_OF_JAVAS.contains(&&*m.name)
    }

    pub(crate) fn is_in_place_of_javas(name: &str) -> bool {
        IN_PLACE_OF_JAVAS.contains(&name)
    }

    /// A String's constructor is a static method of another class that makes the whole String.
    pub(crate) fn factory_of(descriptor: &str) -> String {
        let name = match descriptor {
            "()V" => "newEmptyString",
            d if d.starts_with("([B") => "newStringFromBytes",
            "([C)V" | "([CII)V" | "(II[C)V" => "newStringFromChars",
            "([III)V" => "newStringFromCodePoints",
            "(Ljava/lang/StringBuffer;)V" => "newStringFromStringBuffer",
            "(Ljava/lang/StringBuilder;)V" => "newStringFromStringBuilder",
            _ => "newStringFromString",
        };
        format!("{name}{}Ljava/lang/String;", descriptor.strip_suffix('V').unwrap_or(descriptor))
    }

    pub(crate) fn factory(&mut self, descriptor: &str) -> Ins {
        self.refer(call(STATICALLY, FACTORY, &Jvm::factory_of(descriptor)))
    }

    /// The methods that threads begin in, as `begin` makes them for the others.
    /// The runtime's own threads (`Daemons`) begin where the others' do: see [`Jvm::collectors_threads`].
    pub(crate) fn begin_art(&mut self) {
        let mut code = Code::new(&[]);
        code.add(&self.status(BLOCKED)).add(&Self::counts(false));
        code.add(&[Local(0), EnterBlocked]).add(&self.over()).add(&[Return]);
        self.blocked = self.made("the JVM's wait for a monitor", 1, 1, code.end());

        // Whoever joins it waits for a lock of its own.
        let group = self.get(THREAD, "group", "Ljava/lang/ThreadGroup;");
        let left = self.refer(call(VIRTUAL, GROUP, "threadTerminated(Ljava/lang/Thread;)V"));
        let lock = self.get(THREAD, "lock", "Ljava/lang/Object;");
        let mut code = Code::new(&[Local(0), group, If(self::If::Eq, label(0)), Local(0), group, Local(0), left]);
        code.mark(0).add(&[Local(0), Const(TERMINATED), self.put_status()]);
        code.add(&[Local(0), ConstWide(0), self.put(THREAD, "nativePeer", "J")]);
        code.add(&[Local(0), ConstWide(0), self.put(THREAD, self.handle(), "J")]);
        code.add(&[Local(0), lock, SetLocal(1), Local(1), Enter, Local(1), Call(self.notify(true))]);
        let end = code.add(&[Local(1), Leave, Return]).end();
        let end = self.made("the JVM's end of a thread", 1, 2, end);

        let takes = "dispatchUncaughtException(Ljava/lang/Throwable;)V";
        let code = vec![Local(0), Local(1), self.refer(call(VIRTUAL, THREAD, takes)), Return, Pop(1), Return];
        let uncaught_method = self.made("the JVM's call of a handler for what nothing took", 2, 2, code);
        self.methods[uncaught_method as usize].handlers.push(Handler { from: 0, to: 3, at: 4, class: None });
        let uncaught = Call(uncaught_method);

        let run = self.refer(call(VIRTUAL, THREAD, "run()V"));
        let code = vec![Local(0), run, Goto(7), SetLocal(1), Local(0), Local(1), uncaught, Local(0), Call(end), Return];
        let m = self.made("the JVM's call of a thread", 1, 2, code);
        self.methods[m as usize].handlers.push(Handler { from: 0, to: 2, at: 3, class: None });

        // Once no other thread is left that isn't a daemon. Hooks run only where the program itself ends it.
        let code = vec![Last, Local(1), Sys(crate::jvm::native::sys::Sys::End), Return];
        let last = self.made("the JVM's end", 2, 3, code);

        let mut code = self.starts_art();
        let from = code.len() as u32;
        code.extend([Const(0), self.refer(Ref::Arguments), self.refer(Ref::MainMethod)]);
        let to = code.len() as u32;
        let uncaught = self.refer(Ref::UncaughtOfMain { usual: uncaught_method });
        code.extend([Goto(to + 7), SetLocal(1), Const(1), SetLocal(3), Local(0), Local(1), uncaught]);
        code.extend([Local(0), Call(end), Local(2), Local(3), Call(last), Return]);
        let m = self.made(crate::jvm::STARTS, 0, 4, code);
        self.methods[m as usize].handlers.push(Handler { from, to, at: to + 1, class: None });
    }

    /// Then the Thread is in local 0, its group in 1 and 2, and 0 in 3.
    fn starts_art(&mut self) -> Vec<Ins> {
        // A monitor needs to know whose it is: so the Thread is there first, without having been constructed.
        let mut code = vec![self.refer(Ref::New(THREAD.into())), Dup(1, 0), SetLocal(0), SetCurrentThread];
        code.extend([self.refer(Ref::Mirror("java/lang/Class".into())), InitClass]);
        code.extend([self.refer(Ref::Mirror(TEXT.into())), InitClass]);
        code.extend([self.refer(Ref::Mirror("java/lang/reflect/Field".into())), InitClass]);
        code.push(self.field_of(0xb2, GROUP, "mainThreadGroup", "Ljava/lang/ThreadGroup;"));
        code.extend([Dup(1, 0), SetLocal(1), SetLocal(2), Const(0), SetLocal(3)]);
        let init = "<init>(Ljava/lang/ThreadGroup;Ljava/lang/String;IZ)V";
        code.extend([Local(0), Local(1), self.refer(Ref::Text("main".into())), Const(5), Const(0)]);
        code.push(self.refer(call(SPECIAL, THREAD, init)));
        for field in ["nativePeer", self.handle()] {
            code.extend([Local(0), ConstWide(1), self.put(THREAD, field, "J")]);
        }
        code.extend(self.runnable());
        code.push(self.refer(call(VIRTUAL, GROUP, "add(Ljava/lang/Thread;)V")));
        let at = code.len() - 1;
        code.splice(at..at, [Local(1), Local(0)]);
        code.extend([self.refer(Ref::Mirror("java/lang/System".into())), InitClass]);
        code.extend(self.prepares_errors());
        code.extend(self.makes_programs_loader());
        // Whoever drives may still say so once this code is there.
        let after = code.len() as u32 + 3;
        code.extend([
            Semeru(crate::jvm::native::semeru::Asks::Collects),
            If(self::If::Eq, after),
            self.collectors_threads(),
        ]);
        code
    }

    /// The same, but it throws first if one of its arguments is null that ART's own code looks at.
    pub(super) fn with_arguments(&mut self, class: &str, method: &str, code: Vec<Ins>) -> Vec<Ins> {
        let (local, says) = match (class, method.split('(').next().unwrap_or("")) {
            (TEXT, "compareTo") => (1, "rhs == null"),
            (TEXT, "concat") => (1, "string arg == null"),
            (FACTORY, "newStringFromString") => (0, "toCopy == null"),
            (FACTORY, "newStringFromBytes" | "newStringFromUtf16Bytes" | "newStringFromUtf8Bytes") => {
                (0, "data == null")
            }
            ("java/lang/Class", "getDeclaredField" | "getPublicFieldRecursive") => (1, "name == null"),
            _ => return code,
        };
        let throws = Call(self.thrower("java/lang/NullPointerException", Some(says.into())));
        let first = [Local(local), If(self::If::Ne, 3), throws];
        let further = |ins| match ins {
            If(how, to) => If(how, to + 3),
            IfTwo(how, to) => IfTwo(how, to + 3),
            Goto(to) => Goto(to + 3),
            ins => ins,
        };
        first.into_iter().chain(code.into_iter().map(further)).collect()
    }

    pub(super) fn art_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        Some(match (class, method) {
            (TEXT, _) => return self.art_text(method),
            ("java/lang/Class", "getAccessFlags()I") => vec![Local(0), AboutClass(About::Flags), ReturnValue],
            ("java/lang/invoke/MethodHandle" | "java/lang/invoke/VarHandle", _)
                if method.contains("([Ljava/lang/Object;)") =>
            {
                let class = class.rsplit('/').next()?;
                let text = format!("{class}.{} cannot be invoked reflectively.", method.split('(').next()?);
                vec![Call(self.thrower("java/lang/UnsupportedOperationException", Some(text)))]
            }
            ("java/lang/invoke/MethodHandle", "invokeExactWithFrame(Ldalvik/system/EmulatedStackFrame;)V") => {
                self.call_with_frame()
            }
            ("java/lang/invoke/MethodHandleImpl", _) => return self.art_member_of_handle(method),
            (c, m) if c.starts_with("org/apache/harmony/xml/") => return self.art_expat(c, m.split_once('(')?.0),
            (c, m) if c.starts_with("com/android/icu/util/regex/") => return self.art_regex(c, m.split_once('(')?.0),
            (FACTORY, "newStringFromBytes([BIII)Ljava/lang/String;") => {
                vec![Local(0), Local(2), Local(3), Local(1), Letters(Of::OfBytes), ReturnValue]
            }
            (FACTORY, "newStringFromChars(II[C)Ljava/lang/String;") => {
                vec![Local(2), Local(0), Local(1), Letters(Of::OfChars), ReturnValue]
            }
            (FACTORY, "newStringFromUtf16Bytes([BII)Ljava/lang/String;") => {
                vec![Local(0), Local(1), Local(2), Letters(Of::OfPairs), ReturnValue]
            }
            (FACTORY, "newStringFromUtf8Bytes([BII)Ljava/lang/String;") => {
                vec![Local(0), Local(1), Local(2), Letters(Of::OfUtf8), ReturnValue]
            }
            (FACTORY, "newStringFromString(Ljava/lang/String;)Ljava/lang/String;") => {
                let mut code = vec![Local(0), Const(0)];
                code.extend(self.letters_of(0));
                code.extend([Letters(Of::OfText), ReturnValue]);
                code
            }
            ("java/lang/Object", "identityHashCode(Ljava/lang/Object;)I") => {
                let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Const(0), ReturnValue]);
                code.mark(0).add(&[Local(0), IdentityHash, ReturnValue]).end()
            }
            ("java/lang/Object", "internalClone()Ljava/lang/Object;") => {
                return self.native_of("java/lang/Object", "clone()Ljava/lang/Object;")
            }
            ("java/lang/System", name) if name.starts_with("arraycopy") => self.array_copy(),
            ("java/lang/System", "specialProperties()[Ljava/lang/String;") => {
                let places = self.environment.iter().find_map(|e| e.strip_prefix("LD_LIBRARY_PATH="));
                let places = format!("java.library.path={}", places.unwrap_or_default());
                let all = [
                    "user.dir=/",
                    "android.zlib.version=1.3.2.1-motley",
                    "android.openssl.version=OpenSSL 1.1.1 (compatible; BoringSSL)",
                    &places,
                ];
                let all: Vec<_> = all.iter().enumerate().map(|(i, t)| (i as i64, *t)).collect();
                self.texts(all.len() as i64, &all)
            }
            (
                "java/lang/Class",
                "classForName(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;"
                | "getClassLoader()Ljava/lang/ClassLoader;",
            )
            | ("java/lang/VMClassLoader" | "dalvik/system/DexFile", _)
            | (
                "dalvik/system/VMStack",
                "getCallingClassLoader()Ljava/lang/ClassLoader;" | "getClosestUserClassLoader()Ljava/lang/ClassLoader;",
            ) => return self.art_loaders(class, method),
            (RUNTIME, _) => return self.art_runtime(method).or_else(|| self.art_rest(class, method)),
            (
                "java/util/zip/ZipFile"
                | "java/util/jar/JarFile"
                | "java/util/zip/CRC32"
                | "java/util/zip/Adler32"
                | "java/util/zip/Inflater"
                | "java/util/zip/Deflater",
                _,
            ) => return self.art_zip(class, method),
            ("libcore/math/NativeBN" | "com/android/org/conscrypt/NativeCrypto", _) => {
                return self.art_crypto(class, method);
            }
            ("com/android/icu/charset/NativeConverter", _) => {
                return self.charsets_native(method).or_else(|| self.art_locales(class, method))
            }
            ("libcore/util/NativeAllocationRegistry", "applyFreeFunction(JJ)V") => self.frees_by_kind(),
            (LINUX, _) => return self.art_linux(method),
            ("java/lang/reflect/Proxy", m) if m.starts_with("generateProxy(") => self.makes_proxies(),
            (INNER, "unpark(Ljava/lang/Object;)V") => self.art_unpark(),
            ("java/io/FileDescriptor", "getAppend(I)Z") => {
                let mut code = Code::new(&[Local(0), Sys(crate::jvm::native::sys::Sys::Appends), SetLocal(1)]);
                code.add(&[Local(1), If(self::If::Le, label(0)), Const(1), ReturnValue]).mark(0);
                code.add(&[Const(0), ReturnValue]).end()
            }
            ("java/io/FileDescriptor", "isSocket(I)Z") => {
                let mut code =
                    Code::new(&[Local(0), Ins::Sys(crate::jvm::native::sys::Sys::Stat { path: false }), SetLocal(1)]);
                code.add(&[Local(1), If(self::If::Lt, label(0)), SetLocal(1), Local(1), Const(0xf000)]);
                code.add(&[Do(Ty::Int, self::Do::And), Const(0xc000), IfTwo(self::If::Ne, label(0)), Const(1)]);
                code.add(&[ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            ("android/system/OsConstants" | "android/system/OsConstantsHolder", "initConstants()V") => {
                let mut code = vec![];
                // On 17 only some are set like this, in a class of their own, and the others are constants in the DEX file.
                let has: Vec<_> = self
                    .class_names
                    .get(class)
                    .map_or(vec![], |c| self.classes[*c as usize].statics.iter().map(|f| f.name.to_string()).collect());
                let all = CONSTANTS.split_whitespace().filter_map(|c| c.split_once('='));
                for (name, value) in all.filter(|(name, _)| has.iter().any(|h| h == name)) {
                    let value = value.parse::<i64>().expect("a number") as i32 as i64;
                    code.extend([Const(value), self.field_of(0xb3, class, name, "I")]);
                }
                code.push(Return);
                code
            }
            ("java/lang/Character", _) => return self.art_letters(method.split_once('(')?.0),
            ("java/lang/Class", _) => return self.art_class(method).or_else(|| self.art_rest(class, method)),
            ("libcore/util/CharsetUtils", _) => return self.art_bytes(method),
            ("java/lang/Object", "wait(JI)V") => self.art_wait(),
            ("java/lang/ref/Reference", "getReferent()Ljava/lang/Object;") => {
                return self.native_of("java/lang/ref/Reference", "get0()Ljava/lang/Object;")
            }
            ("java/lang/ref/Reference", "clearReferent()V") => {
                return self.native_of("java/lang/ref/Reference", "clear0()V")
            }
            // Simple: what the C library computes, like a sine, stops by name.
            ("java/lang/Math" | "java/lang/StrictMath", "sqrt(D)D") => {
                vec![LocalWide(0), Calculate(Kind::Sqrt, false), ReturnWide]
            }
            ("java/lang/Math" | "java/lang/StrictMath", "floor(D)D") => {
                vec![LocalWide(0), Calculate(Kind::Floor, false), ReturnWide]
            }
            ("java/lang/Math" | "java/lang/StrictMath", "ceil(D)D") => {
                vec![LocalWide(0), Calculate(Kind::Ceil, false), ReturnWide]
            }
            ("java/lang/Math" | "java/lang/StrictMath", "rint(D)D") => {
                vec![LocalWide(0), Calculate(Kind::Rint, false), ReturnWide]
            }
            ("java/lang/reflect/Array", "createObjectArray(Ljava/lang/Class;I)Ljava/lang/Object;") => {
                vec![Local(0), Local(1), ArrayOfClass, ReturnValue]
            }
            ("java/lang/reflect/Array", "createMultiArray(Ljava/lang/Class;[I)Ljava/lang/Object;") => {
                return self.native_of(class, "multiNewArray(Ljava/lang/Class;[I)Ljava/lang/Object;")
            }
            (
                FIELD
                | "java/lang/reflect/Parameter"
                | "java/lang/reflect/Executable"
                | "java/lang/reflect/Method"
                | "java/lang/reflect/Constructor",
                _,
            ) => return self.art_member(class, method).or_else(|| self.art_rest(class, method)),
            ("sun/misc/Unsafe", _) => return self.art_unsafe(method),
            // Its others are like OpenJDK's.
            ("jdk/internal/misc/Unsafe", m)
                if m.split_once('(').is_some_and(|(name, takes)| {
                    let own = ["addressSize", "pageSize", "allocateMemory", "freeMemory", "setMemory"];
                    let of_address = takes.starts_with('J') && (name.starts_with("get") || name.starts_with("put"));
                    own.contains(&name) && !takes.starts_with('L') || name.starts_with("getArray") || of_address
                }) =>
            {
                return self.art_unsafe(method)
            }
            // The JVM finds the trace by the exception, which the static method that Android has for this isn't told.
            ("java/lang/Throwable", "fillInStackTrace()Ljava/lang/Throwable;") => {
                let elements = format!("[L{ELEMENT};");
                let mut code =
                    Code::new(&[Local(0), self.get(class, "stackTrace", &elements), If(self::If::Ne, label(0))]);
                code.add(&[Local(0), self.get(class, "backtrace", OBJECT), If(self::If::Eq, label(1))]).mark(0);
                code.add(&[Local(0), Trace, Pop(1), Local(0), Local(0), self.put(class, "backtrace", OBJECT)]);
                let none = self.field_of(0xb2, "libcore/util/EmptyArray", "STACK_TRACE_ELEMENT", &elements);
                code.add(&[Local(0), none, self.put(class, "stackTrace", &elements)]);
                code.mark(1).add(&[Local(0), ReturnValue]).end()
            }
            ("java/lang/Throwable", "nativeGetStackTrace(Ljava/lang/Object;)[Ljava/lang/StackTraceElement;") => {
                let mut code = Code::new(&[Local(0), TraceLength, Dup(1, 0), SetLocal(1)]);
                code.add(&[self.refer(Ref::NewArray(format!("[L{ELEMENT};"))), SetLocal(2), Const(0), SetLocal(3)]);
                code.mark(0).add(&[Local(3), Local(1), IfTwo(self::If::Ge, label(1)), Local(2), Local(3)]);
                code.add(&[self.refer(Ref::New(ELEMENT.into())), PutElement(Element::Reference), Inc(3, 1)]);
                code.add(&[Goto(label(0))]).mark(1);
                code.add(&[Local(2), Local(0), TraceElements, Local(2), ReturnValue]).end()
            }
            ("dalvik/system/VMStack", "getStackClass2()Ljava/lang/Class;") => vec![Const(2), CallerAt, ReturnValue],
            ("libcore/icu/ICU", "getDefaultLocale()Ljava/lang/String;") => self.says("en-US"),
            (THREAD, "nativeCreate(Ljava/lang/Thread;JZ)V") => {
                let mut code = vec![Fails, Local(0), ConstWide(1), self.put(THREAD, "nativePeer", "J")];
                code.extend([Local(0), ConstWide(1), self.put(THREAD, self.handle(), "J")]);
                code.extend(self.runnable());
                code.extend([Local(0), Local(3), Local(0), Spawn, Local(0), self.get(THREAD, BEFORE, "Z")]);
                let end = code.len() as u32 + 3;
                code.extend([If(self::If::Eq, end), Local(0), Unpark, Return]);
                code
            }
            ("libcore/io/AsynchronousCloseMonitor", "signalBlockedThreads(Ljava/io/FileDescriptor;)V") => {
                let fd = self.get("java/io/FileDescriptor", "descriptor", "I");
                vec![Local(0), fd, Sys(crate::jvm::native::sys::Sys::SignalAll), Return]
            }
            (THREAD, _) => return self.art_thread(method),
            _ if class.starts_with("sun/nio/") => return self.art_nio(class, method),
            _ => return self.art_rest(class, method),
        })
    }

    /// Stops by name once a program gets here.
    pub(super) fn unmodelled(&mut self, what: &str) -> Ins {
        self.texts.push(what.into());
        Unmodelled(self.texts.len() as u32 - 1)
    }

    pub(super) fn says(&mut self, text: &str) -> Vec<Ins> {
        vec![self.refer(Ref::Text(text.into())), ReturnValue]
    }

    /// A new object of texts and numbers.
    pub(super) fn made_of(&mut self, class: &str, descriptor: &str, with: &[Result<&str, i64>]) -> Vec<Ins> {
        let mut code = vec![self.refer(Ref::New(class.into())), Dup(1, 0)];
        for w in with {
            code.push(match w {
                Ok(text) => self.refer(Ref::Text(text.to_string())),
                Err(n) => Const(*n),
            });
        }
        code.extend([self.refer(call(SPECIAL, class, &format!("<init>{descriptor}"))), ReturnValue]);
        code
    }

    fn art_runtime(&mut self, method: &str) -> Option<Vec<Ins>> {
        let mut says = |text: &str| self.says(text);
        Some(match method {
            "bootClassPath()Ljava/lang/String;" => says(&loaders::JARS.join(":")),
            "classPath()Ljava/lang/String;" => {
                let path = self.class_path.clone();
                vec![self.refer(Ref::Text(path)), ReturnValue]
            }
            "vmVersion()Ljava/lang/String;" => says("2.1.0"),
            "vmLibrary()Ljava/lang/String;" => says("libart.so"),
            "vmInstructionSet()Ljava/lang/String;" | "getCurrentInstructionSet()Ljava/lang/String;" => says("x86_64"),
            // What `-Dname=value` gave.
            "properties()[Ljava/lang/String;" => {
                let all: Vec<_> = self.options.iter().map(|(name, value)| format!("{name}={value}")).collect();
                let all: Vec<_> = all.iter().enumerate().map(|(i, t)| (i as i64, &**t)).collect();
                self.texts(all.len() as i64, &all)
            }
            "is64Bit()Z" => vec![Const(1), ReturnValue],
            "isCheckJniEnabled()Z" | "isNativeDebuggable()Z" | "isJavaDebuggable()Z" => vec![Const(0), ReturnValue],
            "getNotifyNativeInterval()I" => vec![Const(64), ReturnValue],
            "registerNativeAllocation(J)V" | "registerNativeFree(J)V" | "notifyNativeAllocationsInternal()V" => {
                vec![Return]
            }
            "newUnpaddedArray(Ljava/lang/Class;I)Ljava/lang/Object;"
            | "newNonMovableArray(Ljava/lang/Class;I)Ljava/lang/Object;" => {
                // As many as fit into a multiple of eight bytes.
                let new =
                    call(STATICALLY, "java/lang/reflect/Array", "newInstance(Ljava/lang/Class;I)Ljava/lang/Object;");
                let new = self.refer(new);
                if method.starts_with("newN") {
                    return Some(vec![Local(1), Local(2), new, ReturnValue]);
                }
                let count = self.made_to_fit();
                vec![Local(1), Local(1), Local(2), count, new, ReturnValue]
            }
            _ => return None,
        })
    }

    /// Of an element's class and a number of them: how many an array has that leaves no byte before the next object.
    fn made_to_fit(&mut self) -> Ins {
        let name = "how many elements leave no gap";
        if let Some(m) = self.method_names.get(name) {
            return Call(*m);
        }
        let mut code = Code::new(&[]);
        let end = label(9);
        // Behind 12 bytes of an array's own: 4 and then multiples of 8.
        for (i, (of, each)) in
            [("char", 2), ("short", 2), ("byte", 1), ("boolean", 1), ("long", 8), ("double", 8)].into_iter().enumerate()
        {
            let c = [self.refer(Ref::Text(of.into())), PrimitiveClass];
            let next = label(i as u32);
            code.add(&[Local(0)]).add(&c).add(&[IfTwo(self::If::Ne, next)]);
            if each == 8 {
                code.add(&[Local(1), ReturnValue]);
            } else {
                code.add(&[
                    Local(1),
                    Const(each),
                    Do(Ty::Int, self::Do::Mul),
                    SetLocal(2),
                    Const(each),
                    SetLocal(3),
                    Goto(end),
                ]);
            }
            code.mark(i as u32);
        }
        code.add(&[Local(1), Const(4), Do(Ty::Int, self::Do::Mul), SetLocal(2), Const(4), SetLocal(3)]).mark(9);
        // (bytes + 12, rounded up to 8, less 12) / each.
        code.add(&[Local(2), Const(12 + 7), Do(Ty::Int, self::Do::Add), Const(-8), Do(Ty::Int, self::Do::And)]);
        code.add(&[Const(12), Do(Ty::Int, self::Do::Sub), Local(3), Do(Ty::Int, self::Do::Div), ReturnValue]);
        let code = code.end();
        Call(self.made(name, 2, 4, code))
    }

    /// Local 0 the object, 1 and 2 the milliseconds, 3 the nanoseconds. Who is interrupted throws, though it was notified too.
    /// What it says of itself is over when it wakes, before it asks for the monitor.
    fn art_wait(&mut self) -> Vec<Ins> {
        // Then the nanoseconds don't matter, and together they would be too many.
        const LONG: i64 = 9_000_000_000_000;
        const MILLION: i64 = 1_000_000;
        let interrupted = self.get(THREAD, "interrupted", "Z");
        let clear = self.put(THREAD, "interrupted", "Z");
        let wrong = Call(self.no_such_time());
        let mut code = Code::new(&self.owner("wait", label(11)));
        code.mark(11).add(&[Local(1), If(self::If::Lt, label(10)), Local(3), If(self::If::Lt, label(10))]);
        code.add(&[Local(3), Const(999_999), IfTwo(self::If::Le, label(12))]);
        code.mark(10).add(&[LocalWide(1), Local(3), wrong]).mark(12);
        // Local 4: a long that says whether there is an end to it.
        code.add(&[LocalWide(1), Local(3), Convert(Ty::Int, Ty::Long), Do(Ty::Long, self::Do::Or), SetLocalWide(4)]);
        self.status_by(&mut code, 4, IN_WAIT, IN_TIMED_WAIT, 8);
        code.add(&Self::counts(true)).add(&[Local(0), Wait(false), Local(0)]);
        code.add(&[Local(3), If(self::If::Eq, label(0)), LocalWide(1), ConstWide(LONG), Compare(Ty::Long, 0)]);
        code.add(&[If(self::If::Ge, label(0)), Const(0), Const(0), LocalWide(1), ConstWide(MILLION)]);
        code.add(&[Do(Ty::Long, self::Do::Mul), Local(3), Convert(Ty::Int, Ty::Long), Do(Ty::Long, self::Do::Add)]);
        code.add(&[Pop(1), Ins::Until(crate::jvm::Until::Park), Goto(label(1))]);
        code.mark(0).add(&[Local(1), Ins::Until(crate::jvm::Until::Wait)]).mark(1).add(&[Woken(true), Pop(1)]);
        code.add(&[CurrentThread, interrupted, SetLocal(4)]).add(&self.over());
        code.add(&[Local(4), If(self::If::Eq, label(2)), CurrentThread, Const(0), clear, ClearInterrupt]).mark(2);
        code.add(&[Local(0), TryAgain(false), If(self::If::Ne, label(3))]).add(&self.status(BLOCKED));
        code.add(&[CurrentThread]).add(self.counts_after_wait());
        code.add(&[Local(0), Again]).add(&self.over()).mark(3);
        code.add(&[Local(4), If(self::If::Eq, label(4))]);
        code.add(&[Call(self.thrower("java/lang/InterruptedException", None))]).mark(4).add(&[Return]).end()
    }

    /// Of milliseconds and nanoseconds: throws that nobody can wait so long.
    fn no_such_time(&mut self) -> u32 {
        let name = "throw: no such time to wait";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        const CLASS: &str = "java/lang/IllegalArgumentException";
        const BUILDER: &str = "java/lang/StringBuilder";
        let on = |d: &str| call(VIRTUAL, BUILDER, &format!("append({d})Ljava/lang/StringBuilder;"));
        let (adds, long, int) = (self.refer(on("Ljava/lang/String;")), self.refer(on("J")), self.refer(on("I")));
        let text = |s: &str| Ref::Text(s.into());
        let code = vec![
            self.refer(Ref::New(CLASS.into())),
            Dup(1, 0),
            self.refer(Ref::New(BUILDER.into())),
            Dup(1, 0),
            self.refer(call(SPECIAL, BUILDER, "<init>()V")),
            self.refer(text("timeout arguments out of range: ms=")),
            adds,
            LocalWide(0),
            long,
            self.refer(text(" ns=")),
            adds,
            Local(2),
            int,
            self.refer(call(VIRTUAL, BUILDER, "toString()Ljava/lang/String;")),
            self.refer(call(SPECIAL, CLASS, "<init>(Ljava/lang/String;)V")),
            Throw,
        ];
        self.made(name, 3, 3, code)
    }

    /// One that hasn't started is told so as it starts.
    pub(super) fn art_unpark(&mut self) -> Vec<Ins> {
        let no =
            self.thrower("java/lang/IllegalArgumentException", Some("Argument to unpark() was not a Thread".into()));
        let (peer, before) = (self.get(THREAD, "nativePeer", "J"), self.put(THREAD, BEFORE, "Z"));
        let mut code = Code::new(&[Local(1), If(self::If::Ne, label(0)), Call(no)]);
        code.mark(0).add(&[Local(1), peer, ConstWide(0), Compare(Ty::Long, 0), If(self::If::Ne, label(1))]);
        code.add(&[Local(1), Const(1), before]).mark(1).add(&[Local(1), Unpark, Return]).end()
    }

    fn art_thread(&mut self, method: &str) -> Option<Vec<Ins>> {
        let flag = self.get(THREAD, "interrupted", "Z");
        let clear = self.put(THREAD, "interrupted", "Z");
        Some(match method {
            "sleep(Ljava/lang/Object;JI)V" => {
                // A wait with the lock that its caller took.
                return self.native_of("java/lang/Object", "wait(JI)V");
            }
            "interrupt0()V" => vec![Local(0), Const(1), clear, Local(0), Interrupt, Return],
            "isInterrupted()Z" => vec![Local(0), flag, ReturnValue],
            "interrupted()Z" => {
                let mut code = Code::new(&[CurrentThread, flag, If(self::If::Eq, label(0)), CurrentThread, Const(0)]);
                code.add(&[clear, ClearInterrupt, Const(1), ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "yield()V" => return self.native_of(THREAD, "yield0()V"),
            "nativeGetStatus(Z)I" => {
                // The bits of the status here, and the places in Java's `Thread.State`.
                let mut code = Code::new(&[]);
                for (n, (bit, state)) in (0..).zip([(4, 1), (0x400, 2), (0x10, 3), (0x20, 4)]) {
                    code.add(&[Local(0), self.get(THREAD, "threadStatus", "I"), Const(bit)]);
                    code.add(&[Do(Ty::Int, self::Do::And), If(self::If::Eq, label(n)), Const(state), ReturnValue]);
                    code.mark(n);
                }
                code.add(&[Local(1), Const(5), Do(Ty::Int, self::Do::Mul), ReturnValue]).end()
            }
            _ => return self.art_thread_17(method),
        })
    }
}
