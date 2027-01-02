//! What the JDK's native methods about files do, for JDK 21 on Linux: those of `java.io`, and those under
//! `java.nio.file` and `FileChannel`.

use crate::disk::system::System;
use crate::guest::calls::flags;
use crate::jvm::link::{call, SPECIAL, VIRTUAL};
use crate::jvm::native::foreign::Foreign::Opens;
use crate::jvm::native::sys::{Sys, What};
use crate::jvm::{Do, Element, Flavour, If, Ins, Jvm, Ref, Ty};
use crate::memory::Order;
use crate::net::sockets::events;
use crate::net::sockets::HEAD;
use Ins::*;

pub(crate) const DESCRIPTOR: &str = "java/io/FileDescriptor";
pub(crate) const IO_EXCEPTION: &str = "java/io/IOException";
const ATTRIBUTES: &str = "sun/nio/fs/UnixFileAttributes";
const KIND: i64 = 0o170000;
const DIRECTORY: i64 = 0o040000;
const REGULAR: i64 = 0o100000;
/// The bit of `commonattr` that says the time of the last change is among those to be set, on macOS.
const MODIFIED: i64 = 0x400;
/// A page on the disk.
pub(crate) const PAGE: i64 = 4096;

/// A list with labels: a jump to `label(n)` goes to where `mark(n)` was called.
pub struct Code {
    ins: Vec<Ins>,
    marks: Vec<(u32, u32)>,
}

pub const fn label(n: u32) -> u32 {
    1 << 30 | n
}

impl Code {
    pub fn new(ins: &[Ins]) -> Code {
        Code { ins: ins.to_vec(), marks: Vec::new() }
    }

    pub fn add(&mut self, ins: &[Ins]) -> &mut Code {
        self.ins.extend(ins);
        self
    }

    pub fn mark(&mut self, n: u32) -> &mut Code {
        self.marks.push((label(n), self.ins.len() as u32));
        self
    }

    pub(crate) fn len(&self) -> u32 {
        self.ins.len() as u32
    }

    /// If the answer on top is an error, this method is called with it and these, and throws.
    pub(crate) fn or(&mut self, thrower: u32, with: &[Ins]) -> &mut Code {
        let on = (self.ins.len() + 3 + with.len()) as u32;
        self.add(&[Dup(1, 0), If(self::If::Ge, on)]).add(with).add(&[Call(thrower)])
    }

    pub fn end(&mut self) -> Vec<Ins> {
        for i in &mut self.ins {
            if let If(_, to) | IfTwo(_, to) | Goto(to) | CopyNext(_, to) = i {
                if let Some(m) = self.marks.iter().find(|m| m.0 == *to) {
                    *to = m.1;
                }
            }
        }
        std::mem::take(&mut self.ins)
    }
}

/// Is this the file of a library of the JDK's, whose native methods are here, or stop by name?
pub(crate) fn built_in(file: &str, system: System) -> bool {
    const ALL: [&str; 23] = [
        "attach",
        "awt",
        "extnet",
        "fallbackLinker",
        // The C library's functions, for the linker's default lookup.
        "syslookup",
        "fontmanager",
        "freetype",
        "instrument",
        "jaas",
        "java",
        "javajpeg",
        "jimage",
        "lcms",
        "management",
        "management_agent",
        "management_ext",
        "mlib_image",
        "net",
        "nio",
        "prefs",
        "rmi",
        "verify",
        "zip",
    ];
    file.strip_prefix(system.library_begins())
        .and_then(|n| n.strip_suffix(system.library_ends()))
        .is_some_and(|n| ALL.contains(&n))
}

/// The array and the place for the kernel: what is behind so many bytes at this address, and how many that are of all.
fn rest(address: u16, all: u16, done: u16) -> Vec<Ins> {
    let at = [Local(address), Const(0), Local(done), Const(0), Do(Ty::Long, self::Do::Add), Pop(1)];
    [&[Const(0)][..], &at, &[Local(all), Local(done), Do(Ty::Int, self::Do::Sub)]].concat()
}

/// So many more are done.
fn counted(done: u16) -> [Ins; 3] {
    [Local(done), Do(Ty::Int, self::Do::Add), SetLocal(done)]
}

/// All of the file of the second number to that of the first, in the kernel, and 0; or it throws. Simple: a piece at a
/// time, for all to see, where Linux may do more at once.
fn copies(throw: u32) -> Vec<Ins> {
    const PIECE: i64 = 32768;
    let mut code = Code::new(&[Const(PIECE), Allocate, SetLocal(4)]);
    code.mark(0).add(&[Local(1), Const(0), Local(4), Const(PIECE), Sys(Sys::Read { at: false }), SetLocal(5)]);
    code.add(&[Local(5), If(self::If::Le, label(1)), Const(0), SetLocal(6)]).mark(2).add(&[Local(0)]);
    code.add(&rest(4, 5, 6)).add(&[Sys(Sys::Write { at: false }), Dup(1, 0), If(self::If::Lt, label(3))]);
    code.add(&counted(6)).add(&[Local(6), Local(5), IfTwo(self::If::Lt, label(2)), Goto(label(0))]);
    code.mark(3).add(&[SetLocal(5)]).mark(1).add(&[Local(4), Free, Local(5)]).or(throw, &[]);
    code.add(&[Pop(1), Const(0), ReturnValue]).end()
}

/// In the place of a directory's second number: it has only one.
const ONE_NUMBER: i64 = (1 << 20) - 1;

/// So many bits of the long that is the first argument, from this one on.
fn part(from: i64, bits: u32) -> [Ins; 6] {
    let long = |what| Do(Ty::Long, what);
    [LocalWide(0), Const(from), long(self::Do::Ushr), ConstWide((1 << bits) - 1), long(self::Do::And), Pop(1)]
}

impl Jvm {
    /// The words for an error: of an answer below zero.
    pub(super) fn error_text(&mut self, net: bool) -> u32 {
        let name = if net { "the text of an error of java.net" } else { "the text of an error" };
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        if self.flavour == Flavour::Art {
            let text = vec![Local(0), Neg(Ty::Int), Bionic(super::art::bionic::Bionic::Error), ReturnValue];
            return self.made(name, 1, 1, text);
        }
        let mut code = Code::new(&[]);
        let all: Vec<_> = if net { self.system.net_errors().collect() } else { self.system.errors().collect() };
        for (i, (number, _, text)) in (0..).zip(all) {
            let text = self.refer(Ref::Text(text.into()));
            code.add(&[Local(0), Const(-number), IfTwo(self::If::Ne, label(i)), text, ReturnValue]).mark(i);
        }
        let unknown = self.refuse("an error without a text".into());
        let code = code.add(&[unknown]).end();
        self.made(name, 1, 1, code)
    }

    /// Throws one of the IOExceptions with the error's words.
    pub(crate) fn throw_io(&mut self, class: &str) -> u32 {
        self.throw_io_with(class, "")
    }

    /// With these behind them.
    pub(crate) fn throw_io_with(&mut self, class: &str, after: &str) -> u32 {
        self.throw_words(class, after, false)
    }

    /// `net`: with the words of `java.net`.
    pub(crate) fn throw_words(&mut self, class: &str, after: &str, net: bool) -> u32 {
        let of = if net { " of java.net" } else { "" };
        let name = format!("throw {class} for an error{of}{after}");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let text = Call(self.error_text(net));
        let mut code = vec![self.refer(Ref::New(class.into())), Dup(1, 0), Local(0), text];
        if !after.is_empty() {
            let concat = call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;");
            code.extend([self.refer(Ref::Text(after.into())), self.refer(concat)]);
        }
        code.extend([self.refer(call(SPECIAL, class, "<init>(Ljava/lang/String;)V")), Throw]);
        self.made(&name, 1, 1, code)
    }

    /// The same with a path before the words: `/a (No such file or directory)`.
    pub(super) fn throw_not_found(&mut self) -> u32 {
        const CLASS: &str = "java/io/FileNotFoundException";
        let name = "throw FileNotFoundException for an error";
        if let Some(m) = self.method_names.get(name) {
            return *m;
        }
        let text = Call(self.error_text(false));
        let make = [self.refer(Ref::New(CLASS.into())), Dup(1, 0), Local(1), Local(0), text];
        let init = self.refer(call(SPECIAL, CLASS, "<init>(Ljava/lang/String;Ljava/lang/String;)V"));
        self.made(name, 2, 2, [&make[..], &[init, Throw]].concat())
    }

    fn throw_unix(&mut self) -> u32 {
        self.throw_numbered("sun/nio/fs/UnixException")
    }

    /// Throws one of the exceptions that hold an error's number.
    pub(crate) fn throw_numbered(&mut self, class: &str) -> u32 {
        let name = format!("throw {class} for an error's number");
        if let Some(m) = self.method_names.get(name.as_str()) {
            return *m;
        }
        let init = self.refer(call(SPECIAL, class, "<init>(I)V"));
        // `java.nio.file` hands on a number that nothing has, and the kernel says what it is.
        let bad = -crate::disk::system::number_of("EBADF");
        let mut code = Code::new(&[Local(0), Const(-crate::disk::system::CLOSED), IfTwo(self::If::Ne, label(0))]);
        code.add(&[Const(bad), SetLocal(0)]).mark(0).add(&[self.refer(Ref::New(class.into())), Dup(1, 0)]);
        code.add(&self.number_for_java(0)).add(&[init, Throw]);
        self.made(&name, 1, 1, code.end())
    }

    /// The number that Java knows the error by whose answer is in this local, or 0 of one that is no error.
    pub(crate) fn number_for_java(&mut self, answer: u16) -> Vec<Ins> {
        if self.system.renumbered().next().is_none() {
            return vec![Const(0), Local(answer), Do(Ty::Int, self::Do::Sub)];
        }
        let name = "the number that Java knows an error by";
        let known = self.method_names.get(name).copied();
        let m = known.unwrap_or_else(|| {
            let mut code = Code::new(&[]);
            for (i, (here, there)) in (0..).zip(self.system.renumbered()) {
                code.add(&[Local(0), Const(-here), IfTwo(self::If::Ne, label(i)), Const(there), ReturnValue]).mark(i);
            }
            code.add(&[Const(0), Local(0), Do(Ty::Int, self::Do::Sub), ReturnValue]);
            self.made(name, 1, 1, code.end())
        });
        vec![Local(answer), Call(m)]
    }

    /// Bytes to a String as macOS's C library gives a name: with each letter and its accent as one, if there is one.
    fn file_name(&mut self, bytes: u16) -> Vec<Ins> {
        let mut code =
            if self.system.is_mac() { vec![Local(bytes), Sys(Sys::Joined), SetLocal(bytes)] } else { vec![] };
        code.extend(self.text_of(bytes));
        code
    }

    /// The String whose bytes are in this local.
    pub(crate) fn text_of(&mut self, bytes: u16) -> Vec<Ins> {
        if self.flavour == Flavour::Art {
            return vec![Local(bytes), self.factory("([B)V")];
        }
        let new = [self.refer(Ref::New("java/lang/String".into())), Dup(1, 0), Local(bytes)];
        match self.other_letters() {
            None => [&new[..], &[self.refer(call(SPECIAL, "java/lang/String", "<init>([B)V"))]].concat(),
            Some(letters) => {
                let init = call(SPECIAL, "java/lang/String", "<init>([BLjava/lang/String;)V");
                [&new[..], &[self.refer(Ref::Text(letters.into())), self.refer(init)]].concat()
            }
        }
    }

    /// Makes the bytes of a String that the system is given, such as a file's name.
    pub(super) fn bytes_of_text(&mut self) -> Ins {
        let Some(letters) = self.other_letters() else {
            return self.refer(call(VIRTUAL, "java/lang/String", "getBytes()[B"));
        };
        let bytes = self.refer(call(VIRTUAL, "java/lang/String", "getBytes(Ljava/lang/String;)[B"));
        let code = vec![Local(0), self.refer(Ref::Text(letters.into())), bytes, ReturnValue];
        Call(self.made("a text's bytes for the system", 1, 1, code))
    }

    /// A method that looks whether there are so many bytes, local 2, from local 1 on in the array in local 0: else it throws.
    fn part_of_bytes(&mut self) -> u32 {
        let null = self.thrower("java/lang/NullPointerException", None);
        let outside = self.thrower("java/lang/IndexOutOfBoundsException", None);
        let mut code = Code::new(&[Local(0), If(self::If::Ne, label(0)), Call(null)]);
        code.mark(0).add(&[Local(1), If(self::If::Lt, label(1)), Local(2), If(self::If::Lt, label(1))]);
        code.add(&[Local(0), Length, Local(1), Do(Ty::Int, self::Do::Sub), Local(2)]);
        code.add(&[IfTwo(self::If::Lt, label(1)), Return]).mark(1).add(&[Call(outside)]);
        self.made("the look at a part of an array of bytes", 3, 3, code.end())
    }

    pub(crate) fn file_native(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        if self.system.is_windows() {
            if let Some(code) = self.windows_native(class, method) {
                return Some(code);
            }
        }
        match class {
            "java/io/FileInputStream" | "java/io/FileOutputStream" | "java/io/RandomAccessFile" => {
                self.stream(class, method)
            }
            "java/io/FileDescriptor" => self.descriptor(method),
            "java/io/FileCleanable" if method == "cleanupClose0(IJ)V" => {
                let io = self.throw_io(IO_EXCEPTION);
                Some(Code::new(&[Local(0), Sys(Sys::Close)]).or(io, &[]).add(&[Return]).end())
            }
            "java/io/UnixFileSystem" => self.file_system(method),
            "sun/nio/fs/UnixNativeDispatcher" => self.dispatcher(method),
            "sun/nio/fs/LinuxWatchService" => self.watch_service(method),
            "java/util/prefs/FileSystemPreferences" => self.preferences(method),
            "sun/nio/ch/UnixFileDispatcherImpl" | "sun/nio/ch/FileDispatcherImpl" => self.channel(method),
            _ => Some(match (class, method) {
                // Which file it is, for the JDK's own table of locks.
                ("sun/nio/ch/FileKey", "init(Ljava/io/FileDescriptor;)V") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    let number = self.get(DESCRIPTOR, "fd", "I");
                    let put = self.put(class, "st_ino", "J");
                    let mut code = Code::new(&[Local(1), number, Sys(Sys::Stat { path: false })]);
                    code.or(io, &[]).add(&[Pop(2), SetLocal(2), Local(0), Local(2), Const(0), put]);
                    let put = self.put(class, "st_dev", "J");
                    code.add(&[Pop(3), SetLocal(2), Local(0), Local(2), Const(0), put]);
                    code.add(&[Return]).end()
                }
                // The same, told in an array: its disk, and its number there.
                ("sun/nio/ch/FileKey", "init(Ljava/io/FileDescriptor;[J)V") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    let number = self.get(DESCRIPTOR, "fd", "I");
                    let mut code = Code::new(&[Local(0), number, Sys(Sys::Stat { path: false })]);
                    code.or(io, &[]).add(&[Pop(2), SetLocal(2), Local(1), Const(1), Local(2), Const(0)]);
                    code.add(&[PutElement(Element::Wide)]);
                    code.add(&[Pop(3), SetLocal(2), Local(1), Const(0), Local(2), Const(0)]);
                    code.add(&[PutElement(Element::Wide)]);
                    code.add(&[Return]).end()
                }
                // To a file, from one, through memory of a size. Simple: nobody can call it off.
                ("sun/nio/fs/UnixFileSystem", "bufferedCopy0(IIJIJ)V") => {
                    let throw = self.throw_unix();
                    let mut code = Code::new(&[]);
                    code.mark(0).add(&[Local(1), Const(0), Local(2), Local(4), Sys(Sys::Read { at: false })]);
                    code.or(throw, &[]).add(&[SetLocal(7), Local(7), If(self::If::Eq, label(1))]);
                    code.add(&[Const(0), SetLocal(8)]).mark(2).add(&[Local(0)]).add(&rest(2, 7, 8));
                    code.add(&[Sys(Sys::Write { at: false })]).or(throw, &[]).add(&counted(8));
                    code.add(&[Local(8), Local(7), IfTwo(self::If::Lt, label(2)), Goto(label(0))]);
                    code.mark(1).add(&[Return]).end()
                }
                // Of 17: its FileChannel has these itself.
                ("sun/nio/ch/FileChannelImpl", "initIDs()J") => return self.channel("allocationGranularity0()J"),
                ("sun/nio/ch/FileChannelImpl", "map0(IJJZ)J") => {
                    let map = "map0(Ljava/io/FileDescriptor;IJJZ)J";
                    let code = self.channel(map)?;
                    let map = self.made(&format!("the JVM's {map}"), 7, 8, code);
                    let file = self.get(class, "fd", "Ljava/io/FileDescriptor;");
                    vec![Local(0), file, Local(1), LocalWide(2), LocalWide(4), Local(6), Call(map), ReturnWide]
                }
                ("sun/nio/ch/FileChannelImpl", m) if m.starts_with("transferTo0(") => return self.channel(m),
                ("sun/nio/fs/UnixCopyFile", "transfer(IIJ)V") => {
                    let mut code = copies(self.throw_unix());
                    code.pop();
                    code.extend([Pop(1), Return]);
                    code
                }
                // There are no libraries: what is native is here.
                ("jdk/internal/loader/BootLoader", "loadLibrary(Ljava/lang/String;)V") => vec![Return],
                // Whoever asks by `System.loadLibrary` finds the JDK's own as if they were linked into the JVM.
                ("java/lang/System", "mapLibraryName(Ljava/lang/String;)Ljava/lang/String;") => {
                    let concat = call(VIRTUAL, "java/lang/String", "concat(Ljava/lang/String;)Ljava/lang/String;");
                    let (concat, end) = (self.refer(concat), self.refer(Ref::Text(self.system.library_ends().into())));
                    let is_openj9 = match self.flavour {
                        Flavour::OpenJ9 => true,
                        Flavour::HotSpot | Flavour::Art => false,
                    };
                    let says = is_openj9.then(String::new);
                    let null = Call(self.thrower("java/lang/NullPointerException", says));
                    vec![
                        Local(0),
                        If(self::If::Ne, 3),
                        null,
                        self.refer(Ref::Text(self.system.library_begins().into())),
                        Local(0),
                        concat,
                        end,
                        concat,
                        ReturnValue,
                    ]
                }
                ("jdk/internal/loader/NativeLibraries", "findBuiltinLib(Ljava/lang/String;)Ljava/lang/String;") => {
                    let hears = self.hearing();
                    let mut code = Code::new(&[Local(0), hears, BuiltIn, If(self::If::Eq, label(0)), Local(0)]);
                    code.add(&[ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
                }
                ("jdk/internal/loader/NativeLibraries", m) if m.starts_with("load(") => {
                    // What comes here: a library of the JVM's or of the script; and a file that is there, as when a program unpacks
                    // its library and loads it by its path. False for that one, and the JDK throws an UnsatisfiedLinkError.
                    // `SymbolLookup.loaderLookup` asks by the handle later.
                    let class = "jdk/internal/loader/NativeLibraries$NativeLibraryImpl";
                    let handle = self.put(class, "handle", "J");
                    let hears = self.hearing();
                    vec![Local(0), Local(1), hears, Foreign(Opens), Const(0), handle, Local(2), ReturnValue]
                }
                // What another program gave the JVM as its input, which is never a socket here.
                ("sun/nio/ch/InheritedChannel", "dup(I)I") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    Code::new(&[Local(0), Sys(Sys::Twin)]).or(io, &[]).add(&[ReturnValue]).end()
                }
                ("sun/nio/ch/InheritedChannel", "open0(Ljava/lang/String;I)I") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    let bytes = self.bytes_of_text();
                    let mut code = Code::new(&[Local(0), bytes, Local(1), Const(0), Sys(Sys::OpenFor)]);
                    code.or(io, &[]).add(&[ReturnValue]).end()
                }
                ("sun/nio/ch/InheritedChannel", "soType0(I)I") => vec![Const(-1), ReturnValue],
                ("sun/nio/ch/InheritedChannel", "close0(I)V") => {
                    let io = self.throw_io(IO_EXCEPTION);
                    Code::new(&[Local(0), Sys(Sys::Close)]).or(io, &[]).add(&[Return]).end()
                }
                ("sun/nio/ch/IOUtil", "iovMax()I") => {
                    vec![Const(if self.system.is_windows() { 16 } else { 1024 }), ReturnValue]
                }
                ("java/nio/MappedMemoryUtils", "force0(Ljava/io/FileDescriptor;JJ)V") => {
                    let after = if self.system.is_windows() { "" } else { " (msync with parameter MS_SYNC failed)" };
                    let io = self.throw_io_with(IO_EXCEPTION, after);
                    let mut code = Code::new(&[LocalWide(1), LocalWide(3), Sys(Sys::SyncMapped)]);
                    code.or(io, &[]).add(&[Return]).end()
                }
                // The kernel may be told what will be used soon; and which pages it has at hand is its own matter. All.
                ("java/nio/MappedMemoryUtils", "load0(JJ)V" | "unload0(JJ)V") => vec![Return],
                ("java/nio/MappedMemoryUtils", "isLoaded0(JJJ)Z") => {
                    // Windows's never knows.
                    vec![Const(!self.system.is_windows() as i64), ReturnValue]
                }
                ("jdk/internal/jimage/NativeImageBuffer", "getNativeMap(Ljava/lang/String;)Ljava/nio/ByteBuffer;") => {
                    let buffer = "java/nio/DirectByteBuffer";
                    let new = [self.refer(Ref::New(buffer.into())), Dup(1, 0)];
                    let is_short = self.version.has_short_buffers;
                    let begin = self.refer(call(SPECIAL, buffer, if is_short { "<init>(JI)V" } else { "<init>(JJ)V" }));
                    let count = if is_short { Local(3) } else { LocalWide(3) };
                    let mut code = Code::new(&[Sys(Sys::MapJdk), Dup(1, 0), If(self::If::Ge, label(0)), Const(0)]);
                    code.add(&[ReturnValue]).mark(0).add(&[SetLocalWide(3), SetLocalWide(1)]).add(&new);
                    code.add(&[LocalWide(1), count, begin, ReturnValue]).end()
                }
                ("sun/nio/ch/IOUtil", "writevMax()J") => vec![ConstWide(i32::MAX as i64), ReturnWide],
                ("sun/nio/ch/IOUtil", "fdVal(Ljava/io/FileDescriptor;)I") => {
                    vec![Local(0), self.get(DESCRIPTOR, "fd", "I"), ReturnValue]
                }
                ("sun/nio/ch/IOUtil", "setfdVal(Ljava/io/FileDescriptor;I)V") => {
                    vec![Local(0), Local(1), self.put(DESCRIPTOR, "fd", "I"), Return]
                }
                ("sun/nio/ch/NativeThread" | "sun/nio/fs/LinuxNativeDispatcher", "init()V") => vec![Return],
                ("sun/nio/ch/NativeThread", "supportPendingSignals0()Z") => vec![Const(0), ReturnValue],
                // Against its own declaration it throws an IOException, without the files' names: so on an ext4 without room.
                ("sun/nio/fs/LinuxNativeDispatcher", "directCopy0(IIJ)I") => {
                    let throw = self.throw_io(IO_EXCEPTION);
                    copies(throw)
                }
                ("sun/nio/fs/LinuxNativeDispatcher", "posix_fadvise(IJJI)I") => vec![Const(0), ReturnValue],
                _ if class.starts_with("sun/nio/fs/") || self.system.is_mac() => {
                    return self.of_one_system(class, method)
                }
                _ => return None,
            }),
        }
    }

    /// What tells a `WatchService` on Linux: see `os/inotify.rs`.
    fn watch_service(&mut self, method: &str) -> Option<Vec<Ins>> {
        let throw = self.throw_unix();
        let ints = self.refer(Ref::NewArray("[I".into()));
        let mut code = Code::new(&[]);
        Some(match method {
            "eventSize()I" => vec![Const(HEAD as i64), ReturnValue],
            // Where the watch's number stands, what, the rename's number, how long the name is, and the name.
            "eventOffsets()[I" => {
                code.add(&[Const(5), ints, SetLocal(0)]);
                for i in 0..5 {
                    code.add(&[Local(0), Const(i), Const(4 * i), PutElement(Element::Int)]);
                }
                code.add(&[Local(0), ReturnValue]).end()
            }
            "inotifyInit()I" => code.add(&[Sys(Sys::Make(What::Changes))]).or(throw, &[]).add(&[ReturnValue]).end(),
            "inotifyAddWatch(IJI)I" => {
                code.add(&[Local(0), Local(1), Local(3), Sys(Sys::WatchPath)]).or(throw, &[]).add(&[ReturnValue]).end()
            }
            "inotifyRmWatch(II)V" => {
                code.add(&[Local(0), Local(1), Sys(Sys::EndWatch)]).or(throw, &[]).add(&[Pop(1), Return]).end()
            }
            "configureBlocking(IZ)V" => {
                code.add(&[Local(0), Local(1), Sys(Sys::Waits)]).or(throw, &[]).add(&[Pop(1), Return]).end()
            }
            // Simple: a pipe, as only the first is read from and only the second written to.
            "socketpair([I)V" => {
                code.add(&[Sys(Sys::Make(What::Pipe))]).or(throw, &[]).add(&[SetLocal(1), SetLocal(2)]);
                for i in 0..2 {
                    code.add(&[Local(0), Const(i), Local(1 + i as u16), PutElement(Element::Int)]);
                }
                code.add(&[Return]).end()
            }
            // Waits for either of the two, and tells how many of them have something. Simple: by an epoll of its own, whose
            // number is taken for as long.
            "poll(II)I" => {
                const IN: i64 = events::IN as i64;
                code.add(&[Sys(Sys::Make(What::Watch))]).or(throw, &[]).add(&[SetLocal(2)]);
                for of in [0, 1] {
                    code.add(&[Local(2), Const(1), Local(of), Const(IN), Sys(Sys::Watch)])
                        .or(throw, &[])
                        .add(&[Pop(1)]);
                }
                code.add(&[Local(2), Const(IN), Const(0), Const(0), Sys(Sys::Poll), Pop(1), Const(0), SetLocal(3)]);
                code.add(&[Local(2), Sys(Sys::Close), Pop(1)]);
                for of in [0, 1] {
                    // Until a time that is over.
                    code.add(&[Local(of), Const(IN), Const(1), Const(0), Sys(Sys::Poll)]);
                    code.add(&[If(self::If::Le, label(of as u32)), Inc(3, 1)]).mark(of as u32);
                }
                code.add(&[Local(3), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// What a JDK for one system has beside those that all have: the list of disks; all else is macOS's. Its own finding
    /// of a file's type by what it is called, its keychain and the user's settings aren't here.
    fn of_one_system(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        const DISK: &str = "sun/nio/fs/UnixMountEntry";
        let throw = self.throw_unix();
        let bytes = self.bytes_of_text();
        let mut code = Code::new(&[]);
        Some(match (class, method) {
            ("sun/nio/fs/BsdNativeDispatcher", "initIDs()V") => vec![Return],
            ("sun/nio/fs/BsdFileSystem", "directCopy0(IIJ)I") => copies(throw),
            // To the form that has letters and accents as one, 2; the other is only for who asks with a property.
            ("sun/nio/fs/MacOSXNativeDispatcher", "normalizepath([CI)[C") => {
                const STRING: &str = "java/lang/String";
                let refuse = self.refuse("names of files with letters and accents apart".into());
                let init = self.refer(call(SPECIAL, STRING, "<init>([C)V"));
                let chars = self.refer(call(VIRTUAL, STRING, "toCharArray()[C"));
                code.add(&[Local(1), Const(2), IfTwo(self::If::Eq, label(0)), refuse]).mark(0);
                code.add(&[self.refer(Ref::New(STRING.into())), Dup(1, 0), Local(0), init, bytes, SetLocal(2)]);
                let text = self.file_name(2);
                code.add(&text).add(&[chars, ReturnValue]).end()
            }
            // The error's number is the answer.
            ("sun/nio/fs/BsdNativeDispatcher", "clonefile0(JJI)I") => {
                code.add(&[Local(0), Local(2), Sys(Sys::Clone), SetLocal(5)]).add(&self.number_for_java(5));
                code.add(&[ReturnValue]).end()
            }
            // The times are when it was made, changed or read, by the bits of what is asked for; one time is kept here.
            ("sun/nio/fs/BsdNativeDispatcher", "setattrlist0(JIJJJJ)V") => {
                code.add(&[Local(2), Const(MODIFIED), Do(Ty::Int, self::Do::And), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), LocalWide(3), Pop(1), Sys(Sys::Time)]).or(throw, &[]).mark(0).add(&[Return]).end()
            }
            ("sun/nio/fs/BsdNativeDispatcher", "fsetattrlist0(IIJJJJ)V") => {
                code.add(&[Local(1), Const(MODIFIED), Do(Ty::Int, self::Do::And), If(self::If::Eq, label(0))]);
                code.add(&[Local(0), LocalWide(2), Pop(1), Sys(Sys::TimeOf)])
                    .or(throw, &[])
                    .mark(0)
                    .add(&[Return])
                    .end()
            }
            // One disk. The list is an address that says how many have been told.
            ("sun/nio/fs/BsdNativeDispatcher", "getfsstat()J")
            | ("sun/nio/fs/LinuxNativeDispatcher", "setmntent0(JJ)J") => {
                code.add(&[Const(8), Allocate, SetLocal(0), Const(0), Local(0), Const(0)]);
                code.add(&[PutAt(Element::Wide, Order::Plain), Local(0), Const(0), ReturnWide]).end()
            }
            // Simple: Linux's says ext4 whatever the disk does.
            ("sun/nio/fs/BsdNativeDispatcher", "fsstatEntry(JLsun/nio/fs/UnixMountEntry;)I")
            | ("sun/nio/fs/LinuxNativeDispatcher", "getmntent0(JLsun/nio/fs/UnixMountEntry;JI)I") => {
                let (name, kind, opts) = match self.system {
                    System::Linux => ("/dev/vda", "ext4", "rw,relatime"),
                    System::Mac => ("/dev/disk3s5", "apfs", ""),
                    System::Windows => return None,
                };
                code.add(&[Const(0), Local(0), GetAt(Element::Wide, Order::Plain)]);
                code.add(&[If(self::If::Eq, label(0)), Const(-1), ReturnValue]).mark(0);
                code.add(&[Const(0), Local(0), Const(1), PutAt(Element::Wide, Order::Plain)]);
                for (field, text) in [("name", name), ("dir", "/"), ("fstype", kind), ("opts", opts)] {
                    let (text, put) = (self.refer(Ref::Text(text.into())), self.put(DISK, field, "[B"));
                    code.add(&[Local(2), text, bytes, put]);
                }
                code.add(&[Const(0), ReturnValue]).end()
            }
            ("sun/nio/fs/BsdNativeDispatcher", "endfsstat(J)V")
            | ("sun/nio/fs/LinuxNativeDispatcher", "endmntent(J)V") => vec![Local(0), Free, Return],
            ("sun/nio/fs/BsdNativeDispatcher", "getmntonname0(J)[B") => {
                vec![self.refer(Ref::Text("/".into())), bytes, ReturnValue]
            }
            _ => return None,
        })
    }

    /// Of the file whose path is on top: that it is there (1), a file (2), a directory (4).
    pub(super) fn kind_of_file(mut code: Code) -> Vec<Ins> {
        let and = Do(Ty::Int, self::Do::And);
        code.add(&[Sys(Sys::Stat { path: true }), If(self::If::Lt, label(0)), Const(KIND), and, SetLocal(2)]);
        for (kind, is) in [(REGULAR, 3), (DIRECTORY, 5)] {
            let to = label(is as u32);
            code.add(&[Local(2), Const(kind), IfTwo(self::If::Ne, to), Const(is), ReturnValue]).mark(is as u32);
        }
        code.add(&[Const(1), ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
    }

    /// The number of the file that the stream in local 0 has open.
    fn number_of(&mut self, class: &str) -> Vec<Ins> {
        let mut code = vec![Local(0), self.get(class, "fd", "Ljava/io/FileDescriptor;")];
        code.extend(self.descriptor_number());
        code
    }

    fn stream(&mut self, class: &str, method: &str) -> Option<Vec<Ins>> {
        let fd = self.number_of(class);
        let io = self.throw_io(IO_EXCEPTION);
        let not_found = self.throw_not_found();
        let bytes = self.bytes_of_text();
        let descriptor = self.get(class, "fd", "Ljava/io/FileDescriptor;");
        let (number, put, append) =
            (self.descriptor_number(), self.put_descriptor_number(), self.put(DESCRIPTOR, "append", "Z"));
        let seek = |to: Ins, from: i64| [&fd[..], &[to, Const(from), Sys(Sys::Seek)]].concat();
        let is_windows = self.system.is_windows();
        let mut code = Code::new(&[]);
        // The JDK opens, and then looks whether it is a directory; Windows's own call does that.
        let opened = |code: &mut Code, n: u16| {
            if is_windows {
                code.or(not_found, &[Local(1)]).add(&[SetLocal(n), Local(0), descriptor, Local(n)]).add(&put);
                return;
            }
            code.or(not_found, &[Local(1)]).add(&[SetLocal(n), Local(n), Sys(Sys::Stat { path: false })]);
            code.or(not_found, &[Local(1)]).add(&[
                Pop(1),
                Const(KIND),
                Do(Ty::Int, self::Do::And),
                Const(DIRECTORY),
                IfTwo(self::If::Ne, label(9)),
            ]);
            code.add(&[Local(n), Sys(Sys::Close), Pop(1), Const(-21), Local(1), Call(not_found)]).mark(9);
            code.add(&[Pop(4), Local(0), descriptor, Local(n)]).add(&put);
        };
        Some(match method {
            "open0(Ljava/lang/String;)V" => {
                code.add(&[Local(1), bytes, Const(0), Const(0), Sys(Sys::Open)]);
                opened(&mut code, 2);
                code.add(&[Return]).end()
            }
            "open0(Ljava/lang/String;Z)V" => {
                let flags = |more| Const((flags::WRITE | flags::MAKE | more) as i64);
                code.add(&[Local(1), bytes, Local(2), If(self::If::Ne, label(0)), flags(flags::CUT), Goto(label(1))]);
                code.mark(0).add(&[flags(flags::APPEND)]).mark(1).add(&[Const(0o666), Sys(Sys::Open)]);
                opened(&mut code, 3);
                code.add(&[Local(0), descriptor, Local(2), append, Return]).end()
            }
            "open0(Ljava/lang/String;I)V" => {
                code.add(&[Local(1), bytes, Local(2), Sys(Sys::OpenAs)]);
                opened(&mut code, 3);
                code.add(&[Return]).end()
            }
            "read0()I" => code.add(&fd).add(&[Sys(Sys::ReadOne)]).or(io, &[]).add(&[Pop(1), ReturnValue]).end(),
            "readBytes([BII)I" | "readBytes0([BII)I" => {
                // Nothing asked for: nobody looks whether it is open.
                let within = Call(self.part_of_bytes());
                code.add(&[Local(1), Local(2), Local(3), within]);
                code.add(&[Local(3), If(self::If::Ne, label(1)), Const(0), ReturnValue]).mark(1).add(&fd);
                code.add(&[Local(1), Local(2), Local(3), Sys(Sys::Read { at: false })]).or(io, &[]);
                code.add(&[Dup(1, 0), If(self::If::Ne, label(0)), Pop(1), Const(-1)]).mark(0);
                code.add(&[ReturnValue]).end()
            }
            "write(IZ)V" | "write0(I)V" => {
                code.add(&fd).add(&[Local(1), Sys(Sys::WriteOne)]).or(io, &[]).add(&[Return]).end()
            }
            "writeBytes([BIIZ)V" | "writeBytes0([BII)V" => {
                let within = Call(self.part_of_bytes());
                code.add(&[Local(1), Local(2), Local(3), within]);
                // What found no room is tried again, and then says so.
                code.mark(0).add(&[Local(3), If(self::If::Gt, label(1)), Return]).mark(1).add(&fd);
                code.add(&[Local(1), Local(2), Local(3), Sys(Sys::Write { at: false })]).or(io, &[]);
                code.add(&[SetLocal(5), Local(2), Local(5), Do(Ty::Int, self::Do::Add), SetLocal(2)]);
                code.add(&[Local(3), Local(5), Do(Ty::Int, self::Do::Sub), SetLocal(3), Goto(label(0))]).end()
            }
            "isRegularFile0(Ljava/io/FileDescriptor;)Z" => {
                code.add(&[Local(1)]).add(&number).add(&[Sys(Sys::Stat { path: false })]).or(io, &[]);
                code.add(&[Pop(1), Const(KIND), Do(Ty::Int, self::Do::And), Const(REGULAR)]);
                code.add(&[IfTwo(self::If::Eq, label(0)), Const(0), ReturnValue]).mark(0);
                code.add(&[Const(1), ReturnValue]).end()
            }
            "available0()I" => code.add(&fd).add(&[Sys(Sys::Left)]).or(io, &[]).add(&[ReturnValue]).end(),
            "position0()J" | "getFilePointer()J" => {
                code.add(&seek(Const(0), 1)).or(io, &[]).add(&[Const(0), ReturnWide]).end()
            }
            "skip0(J)J" => {
                code.add(&seek(Const(0), 1)).or(io, &[]).add(&[SetLocal(3)]).add(&seek(Local(1), 1)).or(io, &[]);
                code.add(&[Const(0), Local(3), Const(0), Do(Ty::Long, self::Do::Sub), ReturnWide]).end()
            }
            "length0()J" => {
                code.add(&fd).add(&[Sys(Sys::Stat { path: false })]).or(io, &[]);
                code.add(&[Pop(4), Const(0), ReturnWide]).end()
            }
            "seek0(J)V" => code.add(&seek(Local(1), 0)).or(io, &[]).add(&[Return]).end(),
            "setLength0(J)V" if is_windows => {
                code.add(&fd).add(&[Local(1), Sys(Sys::Resize)]).or(io, &[]).add(&[Return]).end()
            }
            // Where it is, the new length, and back there or to the end: three calls, and another thread between them.
            "setLength0(J)V" => {
                code.add(&seek(Const(0), 1)).or(io, &[]).add(&[SetLocal(3)]);
                code.add(&fd).add(&[Local(1), Sys(Sys::Resize)]).or(io, &[]).add(&[Pop(1)]);
                code.add(&[Local(3), Local(1), IfTwo(self::If::Gt, label(0))]);
                code.add(&seek(Local(3), 0)).or(io, &[]).add(&[Return]);
                code.mark(0).add(&seek(Const(0), 2)).or(io, &[]).add(&[Return]).end()
            }
            _ => return None,
        })
    }

    fn descriptor(&mut self, method: &str) -> Option<Vec<Ins>> {
        let (get, put) = (self.descriptor_number(), self.put_descriptor_number());
        Some(match method {
            "initIDs()V" => vec![Return],
            // The first three have the same handles here as numbers.
            "getHandle(I)J" if self.system.is_windows() => vec![Local(0), Const(0), ReturnWide],
            "getHandle(I)J" => vec![ConstWide(-1), ReturnWide],
            "getAppend(I)Z" => vec![Const(0), ReturnValue],
            // The number goes first, so that nobody closes twice. The JDK leads the first three to /dev/null; here
            // they stay as they are.
            "close0()V" => {
                let io = self.throw_io(IO_EXCEPTION);
                let mut code = Code::new(&[Local(0)]);
                code.add(&get).add(&[SetLocal(1), Local(0), Const(-1)]).add(&put).add(&[Local(1), Const(3)]);
                code.add(&[IfTwo(self::If::Lt, label(0)), Local(1), Sys(Sys::Close)]).or(io, &[]);
                code.mark(0).add(&[Return]).end()
            }
            "sync0()V" => {
                // It doesn't say why.
                const CLASS: &str = "java/io/SyncFailedException";
                let make = [self.refer(Ref::New(CLASS.into())), Dup(1, 0), self.refer(Ref::Text("sync failed".into()))];
                let init = self.refer(call(SPECIAL, CLASS, "<init>(Ljava/lang/String;)V"));
                let fails = self.made("throw SyncFailedException", 1, 1, [&make[..], &[init, Throw]].concat());
                let mut code = Code::new(&[Local(0)]);
                code.add(&get).add(&[Const(0), Sys(Sys::Sync)]).or(fails, &[]).add(&[Return]).end()
            }
            _ => return None,
        })
    }

    /// `java.io.File`'s. It hardly ever says why something went wrong.
    pub(crate) fn file_system(&mut self, method: &str) -> Option<Vec<Ins>> {
        let path = self.get("java/io/File", "path", "Ljava/lang/String;");
        let bytes = self.bytes_of_text();
        let io = self.throw_io(IO_EXCEPTION);
        let of = |n: u16| [Local(n), path, bytes];
        let file = of(1);
        let (stat, and) = (Sys(Sys::Stat { path: true }), Do(Ty::Int, self::Do::And));
        // One if it went well.
        let well = |code: &mut Code| {
            code.add(&[If(self::If::Lt, label(8)), Const(1), ReturnValue]).mark(8).add(&[Const(0), ReturnValue]).end()
        };
        let mut code = Code::new(&[]);
        Some(match method {
            // It is there (1), a file (2), a directory (4).
            "getBooleanAttributes0(Ljava/io/File;)I" => {
                code.add(&file);
                Self::kind_of_file(code)
            }
            "getLength0(Ljava/io/File;)J" => {
                code.add(&file).add(&[stat, If(self::If::Lt, label(0)), Pop(3), Const(0), ReturnWide]);
                code.mark(0).add(&[ConstWide(0), ReturnWide]).end()
            }
            "getLastModifiedTime0(Ljava/io/File;)J" => {
                code.add(&file).add(&[stat, If(self::If::Lt, label(0)), Pop(4), Const(0), ConstWide(1_000_000)]);
                code.add(&[Do(Ty::Long, self::Do::Div), ReturnWide]);
                code.mark(0).add(&[ConstWide(0), ReturnWide]).end()
            }
            "setLastModifiedTime0(Ljava/io/File;J)Z" => {
                code.add(&file).add(&[LocalWide(2), ConstWide(1_000_000), Do(Ty::Long, self::Do::Mul), Pop(1)]);
                well(code.add(&[Sys(Sys::Time)]))
            }
            "checkAccess0(Ljava/io/File;I)Z" => well(code.add(&file).add(&[Local(2), Sys(Sys::May)])),
            "createDirectory0(Ljava/io/File;)Z" => well(code.add(&file).add(&[Const(0o777), Sys(Sys::MakeDirectory)])),
            "rename0(Ljava/io/File;Ljava/io/File;)Z" => well(code.add(&file).add(&of(2)).add(&[Sys(Sys::Rename)])),
            // The C library's remove: as a file, and if it is a directory as that.
            "delete0(Ljava/io/File;)Z" => {
                code.add(&file).add(&[Sys(Sys::Remove { directory: false }), SetLocal(2), Local(2), Const(-21)]);
                code.add(&[IfTwo(self::If::Ne, label(0))]).add(&file).add(&[Sys(Sys::Remove { directory: true })]);
                well(code.add(&[SetLocal(2)]).mark(0).add(&[Local(2)]))
            }
            "setReadOnly0(Ljava/io/File;)Z" => {
                code.add(&file).add(&[stat, If(self::If::Lt, label(8)), Const(0o555), and, SetLocal(2)]);
                well(code.add(&file).add(&[Local(2), Sys(Sys::Mode)]))
            }
            // What for, on or off, and only for the owner.
            "setPermission0(Ljava/io/File;IZZ)Z" => {
                code.add(&[Local(2), Const(6), Do(Ty::Int, self::Do::Shl), SetLocal(5), Local(4)]);
                code.add(&[
                    If(self::If::Ne, label(0)),
                    Local(2),
                    Const(0o111),
                    Do(Ty::Int, self::Do::Mul),
                    SetLocal(5),
                ]);
                code.mark(0).add(&file).add(&[stat, If(self::If::Lt, label(8)), Local(5), Local(3)]);
                code.add(&[If(self::If::Eq, label(1)), Do(Ty::Int, self::Do::Or), Goto(label(2))]).mark(1);
                code.add(&[Const(-1), Do(Ty::Int, self::Do::Xor), and]).mark(2).add(&[SetLocal(6)]);
                well(code.add(&file).add(&[Local(6), Sys(Sys::Mode)]))
            }
            "createFileExclusively0(Ljava/lang/String;)Z" => {
                let flags = (flags::READ_AND_WRITE | flags::MAKE | flags::NEW) as i64;
                code.add(&[Local(1), bytes, Const(flags), Const(0o666), Sys(Sys::Open), Dup(1, 0), Const(-17)]);
                code.add(&[IfTwo(self::If::Eq, label(0))]).or(io, &[]).add(&[Sys(Sys::Close), Pop(1), Const(1)]);
                code.add(&[ReturnValue]).mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "canonicalize0(Ljava/lang/String;)Ljava/lang/String;" => {
                if self.flavour == Flavour::Art {
                    // Of a path that goes in circles, or is too long, it looks at no part.
                    code.add(&[Local(1), bytes, Sys(Sys::Real { must: true }), SetLocal(2)]);
                    for (i, error) in (10..).zip(["EINVAL", "ELOOP", "ENAMETOOLONG", "ENOMEM"]) {
                        let number = crate::disk::system::number_of(error);
                        code.add(&[Local(2), Const(-number), IfTwo(self::If::Ne, label(i)), Local(2), Call(io)])
                            .mark(i);
                    }
                }
                code.add(&[Local(1), bytes, Sys(Sys::Real { must: false })]).or(io, &[]).add(&[Pop(1), SetLocal(2)]);
                let text = self.file_name(2);
                code.add(&text).add(&[ReturnValue]).end()
            }
            "list0(Ljava/io/File;)[Ljava/lang/String;" => {
                code.add(&file).add(&[Sys(Sys::List), SetLocal(2), Local(2), If(self::If::Lt, label(1))]);
                let array = self.refer(Ref::NewArray("[Ljava/lang/String;".into()));
                code.add(&[Local(2), Sys(Sys::NamesLeft), array, SetLocal(3), Const(0), SetLocal(4)]).mark(0);
                code.add(&[Local(2), Sys(Sys::NextName), SetLocal(5), Local(5), If(self::If::Eq, label(2))]);
                let text = self.file_name(5);
                code.add(&[Local(3), Local(4)]).add(&text).add(&[PutElement(Element::Reference), Inc(4, 1)]);
                code.add(&[Goto(label(0))]).mark(1).add(&[Const(0), ReturnValue]);
                code.mark(2).add(&[Local(3), ReturnValue]).end()
            }
            // All of it (0), or what is free; nought if the file isn't there.
            "getSpace0(Ljava/io/File;I)J" => {
                code.add(&file).add(&[Sys(Sys::Space), If(self::If::Lt, label(0)), Local(2)]);
                code.add(&[If(self::If::Ne, label(1)), Pop(1)]).mark(1);
                code.add(&[Const(0), ConstWide(PAGE), Do(Ty::Long, self::Do::Mul), ReturnWide]);
                code.mark(0).add(&[ConstWide(0), ReturnWide]).end()
            }
            "getNameMax0(Ljava/lang/String;)J" => vec![ConstWide(255), ReturnWide],
            _ => return None,
        })
    }

    /// Linux keeps preferences in files, and those who read or write them hold a lock on another. Errors are told by number.
    fn preferences(&mut self, method: &str) -> Option<Vec<Ins>> {
        let bytes = self.bytes_of_text();
        let mut code = Code::new(&[]);
        Some(match method {
            "chmod(Ljava/lang/String;I)I" => {
                code.add(&[Const(0), Local(0), bytes, Local(1), Sys(Sys::Mode), Do(Ty::Int, self::Do::Sub)]);
                code.add(&[ReturnValue]).end()
            }
            // The number of the open file, or 0, and that of the error.
            "lockFile0(Ljava/lang/String;IZ)[I" => {
                let make = (flags::WRITE | flags::MAKE) as i64;
                code.add(&[Const(0), SetLocal(3), Local(2), If(self::If::Ne, label(0)), Const(make), SetLocal(3)]);
                code.mark(0).add(&[Local(0), bytes, Local(3), Local(1), Sys(Sys::Open), SetLocal(3), Const(0)]);
                code.add(&[SetLocal(4), Local(3), If(self::If::Lt, label(1))]);
                code.add(&[Local(3), Const(0), Const(i64::MAX), Local(2), Const(0), Sys(Sys::LockPart), SetLocal(4)]);
                code.add(&[Local(4), If(self::If::Ge, label(2)), Local(3), Sys(Sys::Close), Pop(1), Goto(label(3))]);
                code.mark(1).add(&[Local(3), SetLocal(4)]).mark(3).add(&[Const(0), SetLocal(3)]).mark(2);
                code.add(&[Const(2), self.refer(Ref::NewArray("[I".into())), SetLocal(5)]);
                code.add(&[Local(5), Const(0), Local(3), PutElement(Element::Int), Local(5), Const(1), Const(0)]);
                code.add(&[Local(4), Do(Ty::Int, self::Do::Sub), PutElement(Element::Int), Local(5), ReturnValue]).end()
            }
            // Closed, it has no lock any more.
            "unlockFile0(I)I" => {
                code.add(&[Const(0), Local(0), Sys(Sys::Close), Do(Ty::Int, self::Do::Sub), ReturnValue]).end()
            }
            _ => return None,
        })
    }

    /// `java.nio.file`'s: paths are addresses of bytes, and an error is a UnixException with its number.
    pub(super) fn dispatcher(&mut self, method: &str) -> Option<Vec<Ins>> {
        let throw = self.throw_unix();
        let mut code = Code::new(&[]);
        let mut simple = |ins: &[Ins]| Some(code.add(ins).or(throw, &[]).add(&[Return]).end());
        Some(match method {
            // What only some systems have. On macOS the JDK does not get as far as asking. Simple: when a file was made isn't
            // kept, so the JDK isn't told that it could ask. With host passthrough a link can be given times, and no more (16):
            // files aren't opened by the number of their directory there.
            "init()I" => {
                let can = match (self.system.is_mac(), self.uses_host()) {
                    _ if self.flavour == Flavour::Art => 2 | 4,
                    (true, _) => 0,
                    (_, true) => 16,
                    _ => self.version.file_calls,
                };
                vec![Const(can), ReturnValue]
            }
            "dup(I)I" => code.add(&[Local(0), Sys(Sys::Twin)]).or(throw, &[]).add(&[ReturnValue]).end(),
            "getpwnam0(J)I" | "getgrnam0(J)I" => {
                vec![Local(0), Sys(Sys::Known { group: method.starts_with("getgr") }), ReturnValue]
            }
            "getcwd()[B" => {
                let bytes = self.bytes_of_text();
                vec![self.refer(Ref::Text(self.directory.clone())), bytes, ReturnValue]
            }
            "getpwuid(I)[B" | "getgrgid(I)[B" => {
                let bytes = self.bytes_of_text();
                let is_group = method.starts_with("getgr");
                let name = self.name_of_user(is_group);
                let name = self.refer(Ref::Text(name));
                // Simple: others than the process's and root go by their numbers.
                let number = self.own_number(is_group) as i32 as i64;
                let root = self.refer(Ref::Text("root".into()));
                code.add(&[Local(0), Const(number), IfTwo(self::If::Ne, label(0)), name, bytes, ReturnValue]).mark(0);
                code.add(&[Local(0), If(self::If::Ne, label(1)), root, bytes, ReturnValue]).mark(1);
                // The JDK takes the number for a name then.
                code.add(&[Const(-crate::disk::system::number_of("ENOENT"))])
                    .or(throw, &[])
                    .add(&[Const(0), ReturnValue])
                    .end()
            }
            "strerror(I)[B" if self.flavour == Flavour::Art => {
                vec![Local(0), Bionic(super::art::bionic::Bionic::Error), self.bytes_of_text(), ReturnValue]
            }
            "strerror(I)[B" => {
                let bytes = self.bytes_of_text();
                for (i, (_, number, text)) in (0..).zip(self.system.errors()) {
                    let text = self.refer(Ref::Text(text.into()));
                    code.add(&[Local(0), Const(number), IfTwo(self::If::Ne, label(i)), text, bytes, ReturnValue]);
                    code.mark(i);
                }
                code.add(&[self.refuse("an error without a text".into())]).end()
            }
            "open0(JII)I" => {
                code.add(&[Local(0), Local(2), Local(3), Sys(Sys::OpenFor)]).or(throw, &[]).add(&[ReturnValue]).end()
            }
            // By the number of the directory that they are in.
            "openat0(IJII)I" => {
                code.add(&[Local(0), Local(1), Sys(Sys::Below), Local(3), Local(4), Sys(Sys::OpenFor)]).or(throw, &[]);
                code.add(&[ReturnValue]).end()
            }
            "unlinkat0(IJI)V" => {
                let gone = |directory| Sys(Sys::Remove { directory });
                code.add(&[Local(0), Local(1), Sys(Sys::Below), Local(3), If(self::If::Ne, label(0)), gone(false)]);
                code.or(throw, &[]).add(&[Return]).mark(0).add(&[gone(true)]).or(throw, &[]).add(&[Return]).end()
            }
            "renameat0(IJIJ)V" => {
                let [from, to] = [0, 3].map(|n| [Local(n), Local(n + 1), Sys(Sys::Below)]);
                return simple(&[&from[..], &to, &[Sys(Sys::Rename)]].concat());
            }
            "close0(I)V" => return simple(&[Local(0), Sys(Sys::Close)]),
            "link0(JJ)V" => return simple(&[Local(0), Local(2), Sys(Sys::Link)]),
            "symlink0(JJ)V" => return simple(&[Local(0), Local(2), Sys(Sys::MakeLink)]),
            "readlink0(J)[B" => {
                code.add(&[Local(0), Sys(Sys::LinkTo)]).or(throw, &[]).add(&[Pop(1), ReturnValue]).end()
            }
            "rename0(JJ)V" => return simple(&[Local(0), Local(2), Sys(Sys::Rename)]),
            "unlink0(J)V" => return simple(&[Local(0), Sys(Sys::Remove { directory: false })]),
            "rmdir0(J)V" => return simple(&[Local(0), Sys(Sys::Remove { directory: true })]),
            "mkdir0(JI)V" => return simple(&[Local(0), Local(2), Sys(Sys::MakeDirectory)]),
            "chown0(JII)V" | "lchown0(JII)V" => {
                let itself = method.starts_with('l');
                return simple(&[Local(0), Local(2), Local(3), Sys(Sys::Owner { itself })]);
            }
            "fchown0(III)V" => return simple(&[Local(0), Local(1), Local(2), Sys(Sys::OwnerOf)]),
            "chmod0(JI)V" => return simple(&[Local(0), Local(2), Sys(Sys::Mode)]),
            "fchmod0(II)V" => return simple(&[Local(0), Local(1), Sys(Sys::ModeOf)]),
            // Microseconds; when it was read isn't kept.
            "utimes0(JJJ)V" => {
                let nanos = [LocalWide(4), ConstWide(1000), Do(Ty::Long, self::Do::Mul), Pop(1)];
                return simple(&[&[Local(0)][..], &nanos, &[Sys(Sys::Time)]].concat());
            }
            "lutimes0(JJJ)V" => {
                let nanos = [LocalWide(4), ConstWide(1000), Do(Ty::Long, self::Do::Mul), Pop(1)];
                return simple(&[&[Local(0)][..], &nanos, &[Sys(Sys::TimeItself)]].concat());
            }
            // In nanoseconds. With a flag it is of a link itself.
            "utimensat0(IJJJI)V" => {
                code.add(&[Local(0), Local(1), Sys(Sys::Below), LocalWide(5), Pop(1), Local(7)]);
                code.add(&[If(self::If::Eq, label(0)), Sys(Sys::TimeItself)]).or(throw, &[]).add(&[Return]).mark(0);
                code.add(&[Sys(Sys::Time)]).or(throw, &[]).add(&[Return]).end()
            }
            "futimes0(IJJ)V" => {
                let nanos = [LocalWide(3), ConstWide(1000), Do(Ty::Long, self::Do::Mul), Pop(1)];
                return simple(&[&[Local(0)][..], &nanos, &[Sys(Sys::TimeOf)]].concat());
            }
            "futimens0(IJJ)V" => return simple(&[Local(0), LocalWide(3), Pop(1), Sys(Sys::TimeOf)]),
            "fchmodat0(IJII)V" => {
                return simple(&[Local(0), Local(1), Sys(Sys::Below), Local(3), Sys(Sys::Mode)]);
            }
            // Of the list of disks, whose lines are never long.
            "getlinelen(J)I" => vec![Const(-1), ReturnValue],
            "rewind(J)V" => vec![Return],
            "flistxattr(IJI)I" => {
                code.add(&[Local(0), Local(1), Local(3), Sys(Sys::AttributeNames)]).or(throw, &[]);
                code.add(&[ReturnValue]).end()
            }
            "fgetxattr0(IJJI)I" => {
                code.add(&[Local(0), Local(1), Local(3), Local(5), Sys(Sys::Attribute)]).or(throw, &[]);
                code.add(&[ReturnValue]).end()
            }
            "fsetxattr0(IJJI)V" => return simple(&[Local(0), Local(1), Local(3), Local(5), Sys(Sys::SetAttribute)]),
            "fremovexattr0(IJ)V" => return simple(&[Local(0), Local(1), Sys(Sys::RemoveAttribute)]),
            "fchmodatNoFollowSupported0()Z" => vec![Const(0), ReturnValue],
            "realpath0(J)[B" => {
                code.add(&[Local(0), Sys(Sys::Real { must: true })]).or(throw, &[]).add(&[Pop(1), ReturnValue]).end()
            }
            // Until it is closed the directory is open twice, as with the JDK's `open`, `dup` and `fdopendir`. What Java is
            // given holds the list's number in 24 bits, and above it the two of the directory in 20 each.
            "opendir0(J)J" => {
                let forget = [Local(2), Sys(Sys::Forget), Pop(1)];
                let closes = [&forget[..], &[Local(3), Sys(Sys::Close), Pop(1)]].concat();
                let up =
                    |fd, by| [Local(fd), Const(0), Const(by), Do(Ty::Long, self::Do::Shl), Do(Ty::Long, self::Do::Or)];
                code.add(&[Local(0), Sys(Sys::List)]).or(throw, &[]).add(&[SetLocal(2)]);
                code.add(&[Local(0), Const(0), Const(0), Sys(Sys::Open)]).or(throw, &forget).add(&[SetLocal(3)]);
                code.add(&[Local(3), Sys(Sys::Twin)]).or(throw, &closes).add(&[SetLocal(4), Local(2), Const(0)]);
                code.add(&up(3, 24)).add(&up(4, 44)).add(&[ReturnWide]).end()
            }
            // Whoever opened it has its other number, so there is only one here to be closed.
            "fdopendir(I)J" => {
                code.add(&[Local(0), Const(0), Sys(Sys::Below), Sys(Sys::List)]).or(throw, &[]);
                code.add(&[Const(0), Local(0), Const(0), Const(24), Do(Ty::Long, self::Do::Shl)]);
                code.add(&[Do(Ty::Long, self::Do::Or), ConstWide(ONE_NUMBER << 44), Do(Ty::Long, self::Do::Or)]);
                code.add(&[ReturnWide]).end()
            }
            "readdir0(J)[B" => code.add(&part(0, 24)).add(&[Sys(Sys::NextName), ReturnValue]).end(),
            "closedir(J)V" => {
                code.add(&part(0, 24)).add(&[Sys(Sys::Forget), Pop(1)]);
                code.add(&part(24, 20)).add(&[Sys(Sys::Close), Pop(1)]);
                code.add(&part(44, 20)).add(&[Const(ONE_NUMBER), IfTwo(self::If::Eq, label(0))]);
                code.add(&part(44, 20)).add(&[Sys(Sys::Close), Pop(1)]).mark(0).add(&[Return]).end()
            }
            "read0(IJI)I" | "write0(IJI)I" => {
                let what = if method.starts_with('r') { Sys::Read { at: false } } else { Sys::Write { at: false } };
                code.add(&[Local(0), Const(0), Local(1), Local(3), Sys(what)]).or(throw, &[]);
                code.add(&[ReturnValue]).end()
            }
            // The error's number is the answer.
            "access0(JI)I" => {
                code.add(&[Local(0), Local(2), Sys(Sys::May), SetLocal(3)]).add(&self.number_for_java(3));
                code.add(&[ReturnValue]).end()
            }
            "stat0(JLsun/nio/fs/UnixFileAttributes;)I" => {
                code.add(&[Local(0), Sys(Sys::Stat { path: true }), SetLocal(3), Local(3)]);
                code.add(&[If(self::If::Lt, label(0))]).add(&self.attributes(2)).add(&[Const(0), ReturnValue]).mark(0);
                code.add(&self.number_for_java(3)).add(&[ReturnValue]).end()
            }
            // The same, or of a link itself.
            "fstatat0(IJILsun/nio/fs/UnixFileAttributes;)I" => {
                code.add(&[Local(0), Local(1), Sys(Sys::Below), Local(3), If(self::If::Ne, label(2))]);
                code.add(&[Sys(Sys::Stat { path: true }), Goto(label(3))]).mark(2).add(&[Sys(Sys::StatItself)]).mark(3);
                code.add(&[SetLocal(5), Local(5), If(self::If::Lt, label(0))]).add(&self.attributes(4));
                code.add(&[Const(0), ReturnValue]).mark(0).add(&self.number_for_java(5)).add(&[ReturnValue]).end()
            }
            "fstatat0(IJILsun/nio/fs/UnixFileAttributes;)V" => {
                code.add(&[Local(0), Local(1), Sys(Sys::Below), Local(3), If(self::If::Ne, label(2))]);
                code.add(&[Sys(Sys::Stat { path: true }), Goto(label(3))]).mark(2).add(&[Sys(Sys::StatItself)]).mark(3);
                code.or(throw, &[]).add(&[Pop(1)]).add(&self.attributes(4)).add(&[Return]).end()
            }
            // Of 17, which throws, or says no more than yes or no.
            "access0(JI)V" => return simple(&[Local(0), Local(2), Sys(Sys::May)]),
            "exists0(J)Z" => {
                code.add(&[Local(0), Const(0), Sys(Sys::May), If(self::If::Lt, label(0)), Const(1), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "stat0(JLsun/nio/fs/UnixFileAttributes;)V" => {
                code.add(&[Local(0), Sys(Sys::Stat { path: true })]).or(throw, &[]).add(&[Pop(1)]);
                code.add(&self.attributes(2)).add(&[Return]).end()
            }
            // The mode, or 0.
            "stat1(J)I" => {
                code.add(&[Local(0), Sys(Sys::Stat { path: true }), If(self::If::Lt, label(0)), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "statvfs0(JLsun/nio/fs/UnixFileStoreAttributes;)V" => {
                code.add(&[Local(0), Sys(Sys::Space)]).or(throw, &[]).add(&[Pop(1), SetLocal(4), SetLocal(5)]);
                code.add(&[Const(PAGE), SetLocal(3)]);
                for (name, n) in [("f_frsize", 3), ("f_blocks", 5), ("f_bfree", 4), ("f_bavail", 4)] {
                    let put = self.put("sun/nio/fs/UnixFileStoreAttributes", name, "J");
                    code.add(&[Local(2), Local(n), Const(0), put]);
                }
                code.add(&[Return]).end()
            }
            "lstat0(JLsun/nio/fs/UnixFileAttributes;)V" => {
                code.add(&[Local(0), Sys(Sys::StatItself)]).or(throw, &[]).add(&[Pop(1)]);
                code.add(&self.attributes(2)).add(&[Return]).end()
            }
            "fstat0(ILsun/nio/fs/UnixFileAttributes;)V" => {
                code.add(&[Local(0), Sys(Sys::Stat { path: false })]).or(throw, &[]).add(&[Pop(1)]);
                code.add(&self.attributes(1)).add(&[Return]).end()
            }
            _ => return None,
        })
    }

    /// What Stat left on the stack goes into the object in this local. All times are the one that is kept.
    fn attributes(&mut self, object: u16) -> Vec<Ins> {
        let mut code = Vec::new();
        let scratch = object + 2;
        let wide = |j: &mut Jvm, name: &str| vec![Local(object), LocalWide(scratch), j.put(ATTRIBUTES, name, "J")];
        code.extend([SetLocal(scratch), Local(object), Local(scratch), self.put(ATTRIBUTES, "st_mode", "I")]);
        code.extend([Const(0), SetLocalWide(scratch)]);
        code.extend(wide(self, "st_ino"));
        code.extend([SetLocal(scratch), Local(object), Local(scratch), self.put(ATTRIBUTES, "st_nlink", "I")]);
        code.extend([Const(0), SetLocalWide(scratch)]);
        code.extend(wide(self, "st_size"));
        code.extend([Const(0), SetLocalWide(scratch)]);
        for (part, what) in [("sec", self::Do::Div), ("nsec", self::Do::Rem)] {
            // No JDK asks when it was made, see init(), and 17.0.9 has only the seconds of that.
            for time in ["atime", "mtime", "ctime"] {
                code.extend([Local(object), LocalWide(scratch), ConstWide(1_000_000_000), Do(Ty::Long, what)]);
                code.push(self.put(ATTRIBUTES, &format!("st_{time}_{part}"), "J"));
            }
        }
        code.extend([Const(0), SetLocalWide(scratch)]);
        code.extend(wide(self, "st_dev"));
        for whose in ["st_uid", "st_gid"] {
            code.extend([SetLocal(scratch), Local(object), Local(scratch), self.put(ATTRIBUTES, whose, "I")]);
        }
        code
    }

    /// `FileChannel`'s: the descriptor object, an address, how many, and from where.
    pub(crate) fn channel(&mut self, method: &str) -> Option<Vec<Ins>> {
        let io = self.throw_io(IO_EXCEPTION);
        // JDK 17 has pipes here too, which may have nothing now.
        let status = self.outcome(io, false);
        let fd = [&[Local(0)][..], &self.descriptor_number()].concat();
        let mut code = Code::new(&fd);
        Some(match method {
            "init0()V" => vec![Return],
            "canTransferToFromOverlappedMap0()Z" => vec![Const(1), ReturnValue],
            "maxDirectTransferSize0()I" => vec![Const(0x7fff_f000), ReturnValue],
            "allocationGranularity0()J" => vec![ConstWide(self.system.page(&self.architecture)), ReturnWide],
            // What the places in the file and in memory have to be divisible by. Simple: its bytes are in the kernel's memory
            // like others, so a power cut can lose no less than with a real one.
            "setDirect0(Ljava/io/FileDescriptor;)I" => vec![Const(PAGE), ReturnValue],
            "read0(Ljava/io/FileDescriptor;JI)I" | "pread0(Ljava/io/FileDescriptor;JIJ)I" => {
                let at = method.starts_with('p');
                code.add(&[Const(0), Local(1), Local(3)]);
                if at {
                    code.add(&[Local(4)]);
                }
                // The end is -1.
                code.add(&[Sys(Sys::Read { at })]).add(&[status]).add(&[
                    Dup(1, 0),
                    If(self::If::Ne, label(0)),
                    Local(3),
                ]);
                code.add(&[If(self::If::Eq, label(0)), Pop(1), Const(-1)]).mark(0).add(&[ReturnValue]).end()
            }
            "write0(Ljava/io/FileDescriptor;JI)I" => {
                code.add(&[Const(0), Local(1), Local(3), Sys(Sys::Write { at: false })]).add(&[status]);
                code.add(&[ReturnValue]).end()
            }
            // Simple: all at once, as for one buffer.
            "writev0(Ljava/io/FileDescriptor;JI)J" => {
                code.add(&[Local(1), Local(3), Sys(Sys::WriteParts)]).add(&[status]).add(&[Const(0), ReturnWide]).end()
            }
            // Nothing read is the end.
            "readv0(Ljava/io/FileDescriptor;JI)J" => {
                code.add(&[Local(1), Local(3), Sys(Sys::ReadParts)]).add(&[status]);
                code.add(&[Dup(1, 0), If(self::If::Ne, label(0)), Pop(1), Const(-1)]).mark(0);
                code.add(&[Const(0), ReturnWide]).end()
            }
            "pwrite0(Ljava/io/FileDescriptor;JIJ)I" => {
                code.add(&[Const(0), Local(1), Local(3), Local(4), Sys(Sys::Write { at: true })]).or(io, &[]);
                code.add(&[ReturnValue]).end()
            }
            "available0(Ljava/io/FileDescriptor;)I" => {
                code.add(&[Sys(Sys::Left)]).or(io, &[]).add(&[ReturnValue]).end()
            }
            // The mode is 0 to read, 1 to write too, and 2 for a copy of one's own.
            "map0(Ljava/io/FileDescriptor;IJJZ)J" => {
                let none = self.thrower("java/lang/OutOfMemoryError", Some("Map failed".into()));
                let sync = self.thrower(IO_EXCEPTION, Some("map with mode MAP_SYNC unsupported".into()));
                code = Code::new(&[Local(6), If(self::If::Eq, label(0)), Call(sync)]);
                code.mark(0).add(&fd).add(&[LocalWide(2), LocalWide(4), Local(1), Local(1), Const(2)]);
                code.add(&[IfTwo(self::If::Eq, label(1)), Const(0), Goto(label(2))]).mark(1).add(&[Const(1)]).mark(2);
                code.add(&[Sys(Sys::Map), Dup(1, 0), Const(-12), IfTwo(self::If::Ne, label(3)), Call(none)]);
                code.mark(3).or(io, &[]).add(&[Const(0), ReturnWide]).end()
            }
            "unmap0(JJ)I" => {
                Code::new(&[LocalWide(0), LocalWide(2), Sys(Sys::Unmap)]).or(io, &[]).add(&[ReturnValue]).end()
            }
            // A console, say: neither a file nor a directory.
            "isOther0(Ljava/io/FileDescriptor;)Z" => {
                code.add(&[Sys(Sys::Stat { path: false })]).or(io, &[]).add(&[Pop(1), Const(KIND)]);
                code.add(&[Do(Ty::Int, self::Do::And), SetLocal(1)]);
                code.add(&[Local(1), Const(REGULAR), IfTwo(self::If::Eq, label(0))]);
                code.add(&[Local(1), Const(DIRECTORY), IfTwo(self::If::Eq, label(0)), Const(1), ReturnValue]);
                code.mark(0).add(&[Const(0), ReturnValue]).end()
            }
            "force0(Ljava/io/FileDescriptor;Z)I" => {
                let what = match self.system {
                    System::Linux => vec![Const(1), Local(1), Do(Ty::Int, self::Do::Sub)],
                    System::Mac | System::Windows => vec![Const(2)],
                };
                code.add(&what).add(&[Sys(Sys::Sync)]).or(io, &[]);
                code.add(&[ReturnValue]).end()
            }
            // Below zero it only asks.
            "seek0(Ljava/io/FileDescriptor;J)J" => {
                code.add(&[Local(1), Const(0), IfTwo(self::If::Lt, label(0)), Local(1), Const(0), Goto(label(1))]);
                code.mark(0).add(&[Const(0), Const(1)]).mark(1).add(&[Sys(Sys::Seek)]).or(io, &[]);
                code.add(&[Const(0), ReturnWide]).end()
            }
            "truncate0(Ljava/io/FileDescriptor;J)I" => {
                code.add(&[Local(1), Sys(Sys::Resize)]).or(io, &[]).add(&[ReturnValue]).end()
            }
            "size0(Ljava/io/FileDescriptor;)J" => {
                code.add(&[Sys(Sys::Stat { path: false })]).or(io, &[]).add(&[Pop(4), Const(0), ReturnWide]).end()
            }
            "lock0(Ljava/io/FileDescriptor;ZJJZ)I" => {
                let (no, interrupted) = (label(0), label(1));
                code.add(&[Local(2), Local(4), Local(6), Local(1), Sys(Sys::LockPart), SetLocal(7)]);
                code.add(&[Local(7), Const(-crate::disk::system::number_of("EAGAIN")), IfTwo(self::If::Eq, no)]);
                code.add(&[
                    Local(7),
                    Const(-crate::disk::system::number_of("EINTR")),
                    IfTwo(self::If::Eq, interrupted),
                ]);
                code.add(&[Local(7)]).or(io, &[]).add(&[Pop(1), Const(0), ReturnValue]);
                code.mark(0).add(&[Const(-1), ReturnValue]).mark(1).add(&[Const(2), ReturnValue]).end()
            }
            // That it had none there is no error on Windows.
            "release0(Ljava/io/FileDescriptor;JJ)V" => {
                code.add(&[Local(1), Local(3), Sys(Sys::UnlockPart), SetLocal(5)]);
                code.add(&[Local(5), Const(-crate::disk::system::number_of("ENOLOCK")), IfTwo(self::If::Eq, label(0))]);
                code.add(&[Local(5)]).or(io, &[]).add(&[Return]).mark(0).add(&[Return]).end()
            }
            "closeIntFD(I)V" => Code::new(&[Local(0), Sys(Sys::Close)]).or(io, &[]).add(&[Return]).end(),
            // IOStatus.UNSUPPORTED_CASE: it goes through a buffer then.
            m if m.starts_with("transferTo0(") || m.starts_with("transferFrom0(") => vec![ConstWide(-6), ReturnWide],
            _ => return None,
        })
    }

    /// Unsafe's memory outside the heap, and many bytes at once.
    pub(crate) fn memory_method(&mut self, method: &str) -> Option<Vec<Ins>> {
        let plain = Order::Plain;
        let or = Do(Ty::Int, self::Do::Or);
        Some(match method {
            "allocateMemory0(J)J" => vec![Local(1), Allocate, Const(0), ReturnWide],
            "freeMemory0(J)V" => vec![Local(1), Free, Return],
            // Local 5 is the new address, 7 how many bytes the old block has.
            "reallocateMemory0(JJ)J" => {
                let copy = "jdk/internal/misc/Unsafe.copyMemory0(Ljava/lang/Object;JLjava/lang/Object;JJ)V";
                let copy = Call(*self.method_names.get(copy)?);
                let mut code = Code::new(&[Local(1), Local(3), Resize, If(self::If::Ne, label(0)), SetLocal(7)]);
                code.add(&[
                    Local(3),
                    Allocate,
                    SetLocal(5),
                    Local(0),
                    Const(0),
                    Local(1),
                    Const(0),
                    Const(0),
                    Local(5),
                ]);
                code.add(&[Const(0), Local(7), Const(0), copy, Local(1), Free, Local(5), Const(0), ReturnWide]);
                code.mark(0).add(&[Pop(1), Local(1), Const(0), ReturnWide]).end()
            }
            "setMemory0(Ljava/lang/Object;JJB)V" => {
                vec![Local(1), Local(2), Local(4), Local(6), StoreBytes, Return]
            }
            // As many at once as both places and the number of them are multiples of, as HotSpot has it. Downwards if it
            // is within one object, further up. Local 9 is how far it is, 10 the way to the next.
            "copyMemory0(Ljava/lang/Object;JLjava/lang/Object;JJ)V" => {
                let mut code = Code::new(&[]);
                for (n, e) in (0..).zip([Element::Wide, Element::Int, Element::Short, Element::Byte]) {
                    let (up, again, next) = (label(3 * n), label(3 * n + 1), label(3 * n + 2));
                    let size = e.size() as i64;
                    code.add(&[Local(2), Local(5), or, Local(7), or, Const(size - 1), Do(Ty::Int, self::Do::And)]);
                    code.add(&[If(self::If::Ne, next), Const(0), SetLocal(9), Const(size), SetLocal(10)]);
                    code.add(&[Local(1), Local(4), IfTwo(self::If::Ne, up), Local(5), Local(2)]);
                    code.add(&[IfTwo(self::If::Le, up), Local(7), Const(0), Const(size), Const(0)]);
                    code.add(&[Do(Ty::Long, self::Do::Sub), Pop(1)]);
                    code.add(&[SetLocal(9), Const(-size), SetLocal(10)]).mark(3 * n);
                    code.mark(3 * n + 1).add(&[Local(9), If(self::If::Lt, label(99)), Local(9), Local(7)]);
                    code.add(&[IfTwo(self::If::Ge, label(99))]);
                    for (object, offset) in [(4, 5), (1, 2)] {
                        code.add(&[Local(object), LocalWide(offset), Local(9), Const(0)]);
                        code.add(&[Do(Ty::Long, self::Do::Add), Pop(1)]);
                    }
                    code.add(&[GetAt(e, plain), PutAt(e, plain), Local(9), Const(0), Local(10), Const(0)]);
                    code.add(&[Do(Ty::Long, self::Do::Add), Pop(1)]);
                    code.add(&[SetLocal(9), Goto(again)]).mark(3 * n + 2);
                }
                code.mark(99).add(&[Return]).end()
            }
            // One element after the other, its bytes in the other order. Downwards if the place begins within what is copied.
            // Simple: an element that lies across others goes byte by byte, all of it loaded before it is stored; HotSpot's
            // own is one instruction then too. Local 11 is how far it is, 12 the way to the next, 13 the element.
            "copySwapMemory0(Ljava/lang/Object;JLjava/lang/Object;JJJ)V" => {
                let (and, long) = (Do(Ty::Long, self::Do::And), |d| Do(Ty::Long, d));
                let mut code = Code::new(&[]);
                for (n, e) in (0..).zip([Element::Wide, Element::Int, Element::Short]) {
                    let [up, again, bytes, on, next] = [0, 1, 2, 3, 4].map(|i| 5 * n + i);
                    let size = e.size() as i64;
                    // An object and a place in it, so many bytes from where the loop is.
                    let place = |object, offset, more| {
                        [Local(object), LocalWide(offset), Local(11), Const(0)]
                            .into_iter()
                            .chain([long(self::Do::Add), Const(more), Const(0), long(self::Do::Add), Pop(1)])
                            .collect::<Vec<_>>()
                    };
                    code.add(&[Local(9), Const(size), IfTwo(self::If::Ne, label(next))]);
                    code.add(&[Const(0), SetLocal(11), Const(size), SetLocal(12)]);
                    code.add(&[Local(1), Local(4), IfTwo(self::If::Ne, label(up))]);
                    // From the source to the place: above zero, and less than the bytes.
                    code.add(&[LocalWide(5), LocalWide(2), long(self::Do::Sub), Pop(1), SetLocal(13)]);
                    code.add(&[Local(13), If(self::If::Le, label(up))]);
                    code.add(&[Local(13), Local(7), IfTwo(self::If::Ge, label(up))]);
                    code.add(&[Local(7), Const(0), Const(size), Const(0), long(self::Do::Sub), Pop(1), SetLocal(11)]);
                    code.add(&[Const(-size), SetLocal(12)]).mark(up);
                    code.mark(again).add(&[Local(11), If(self::If::Lt, label(99)), Local(11), Local(7)]);
                    code.add(&[IfTwo(self::If::Ge, label(99))]);
                    code.add(&[Local(2), Local(5), or, Const(size - 1), Do(Ty::Int, self::Do::And)]);
                    code.add(&[If(self::If::Ne, label(bytes))]);
                    code.add(&place(4, 5, 0)).add(&place(1, 2, 0)).add(&[GetAt(e, plain), Const(0)]);
                    // Neighbours change places: single bytes, then pairs, then fours.
                    for (bits, those) in [(8, 0x00ff_00ff_00ff_00ff), (16, 0x0000_ffff_0000_ffff), (32, 0xffff_ffff)] {
                        if bits >= 8 * size {
                            break;
                        }
                        code.add(&[SetLocalWide(13), LocalWide(13), ConstWide(those), and, Const(bits)]);
                        code.add(&[long(self::Do::Shl), LocalWide(13), Const(bits), long(self::Do::Ushr)]);
                        code.add(&[ConstWide(those), and, long(self::Do::Or)]);
                    }
                    code.add(&[Pop(1), PutAt(e, plain), Goto(label(on))]).mark(bytes);
                    code.add(&[ConstWide(0), SetLocalWide(13)]);
                    for k in 0..size {
                        code.add(&place(1, 2, k)).add(&[GetAt(Element::Byte, plain), Const(0)]);
                        code.add(&[ConstWide(0xff), and, Const(8 * (size - 1 - k)), long(self::Do::Shl)]);
                        code.add(&[LocalWide(13), long(self::Do::Or), SetLocalWide(13)]);
                    }
                    for k in 0..size {
                        code.add(&place(4, 5, k)).add(&[LocalWide(13), Const(8 * k), long(self::Do::Ushr), Pop(1)]);
                        code.add(&[PutAt(Element::Byte, plain)]);
                    }
                    code.mark(on).add(&[Local(11), Const(0), Local(12), Const(0), long(self::Do::Add), Pop(1)]);
                    code.add(&[SetLocal(11), Goto(label(again))]).mark(next);
                }
                code.mark(99).add(&[Return]).end()
            }
            _ => return None,
        })
    }
}
